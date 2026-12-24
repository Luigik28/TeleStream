package org.telegram.tv.update;

import android.app.Activity;
import android.app.Application;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.tv.Problems;
import org.telegram.tv.activity.TvSettingsActivity;
import org.telegram.tv.webapp.TvMatchesActivity;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Updates without Android's confirmation. From Android 12 an app may update itself that way,
 * once the user has allowed it to install apps; Android can still ask, and then (or on older
 * versions, or without that permission) the update goes through {@link UpdateDialog} and
 * Android's installer.
 *
 * Installing closes the app. So an update found by itself is downloaded and handed to Android
 * ({@link #prepare}), then installed when the user leaves the app from the list or the settings:
 * never over a match, nor while they fetch a login code from another app.
 */
public final class SilentUpdate {

    private static final String TAG = "Updater";
    /** The version of the app that Android didn't let update by itself: that one asks. */
    private static final String KEY_REFUSED_BY = "silent_refused_by";

    /** How an installation the user is waiting for went (when it works, the app is closed). */
    public interface Listener {
        /** Android wants a confirmation: its window is opening. */
        void onConfirmationNeeded();

        void onFailed();
    }

    /** Main thread only. */
    @Nullable private static Listener listener;
    /** The session to install when the user leaves, or -1. Main thread only. */
    private static int preparedSession = -1;
    private static boolean preparing;
    private static int startedActivities;

    private SilentUpdate() {}

    /** From the Application: notices when the user leaves the app. */
    public static void register(Application app) {
        if (Build.VERSION.SDK_INT < 31) return;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityStarted(@NonNull Activity activity) {
                startedActivities++;
            }

            @Override
            public void onActivityStopped(@NonNull Activity activity) {
                startedActivities = Math.max(0, startedActivities - 1);
                if (startedActivities > 0 || activity.isChangingConfigurations() || preparedSession == -1) return;
                boolean idle = activity instanceof TvMatchesActivity ? ((TvMatchesActivity) activity).isShowingList()
                    : activity instanceof TvSettingsActivity;
                if (!idle) return;
                int session = preparedSession;
                preparedSession = -1;
                Log.d(TAG, "the user left: installing the update");
                try {
                    commit(app, session);
                } catch (Exception e) {
                    Log.w(TAG, "silent install failed: " + e);
                    Problems.add(app, "Aggiornamento non installato: " + e.getClass().getSimpleName());
                    refused(app);
                }
            }

            @Override public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) {}
            @Override public void onActivityResumed(@NonNull Activity activity) {}
            @Override public void onActivityPaused(@NonNull Activity activity) {}
            @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) {}
            @Override public void onActivityDestroyed(@NonNull Activity activity) {}
        });
    }

    /** True if Android should let this app update itself without asking. */
    public static boolean possible(Context context) {
        return Build.VERSION.SDK_INT >= 31
            && context.getPackageManager().canRequestPackageInstalls()
            && !Updater.VERSION.equals(Updater.prefs(context).getString(KEY_REFUSED_BY, null));
    }

    /** The same, in words, for "Info problemi". */
    public static String describe(Context context) {
        if (Build.VERSION.SDK_INT < 31) return "no, serve Android 12";
        if (!context.getPackageManager().canRequestPackageInstalls()) return "no, manca il permesso di installare app";
        return possible(context) ? "sì" : "no, Android chiede la conferma";
    }

    /** Downloads the update and gets it ready; it's installed when the user leaves the app. */
    public static void prepare(Context context, Updater.Release release) {
        if (Build.VERSION.SDK_INT < 31 || preparing || preparedSession != -1) return;
        preparing = true;
        Context app = context.getApplicationContext();
        Updater.download(app, release, new Updater.DownloadListener() {
            @Override
            public void onProgress(long done, long total) {}

            @Override
            public void onDone(File apk) {
                Updater.executor.execute(() -> {
                    int session = -1;
                    try {
                        session = write(app, apk);
                        Log.d(TAG, release.version + " is ready: installed when the user leaves");
                    } catch (Exception e) {
                        Log.w(TAG, "can't prepare the update: " + e);
                        Problems.add(app, "Aggiornamento non preparato: " + e.getClass().getSimpleName());
                    }
                    int ready = session;
                    AndroidUtilities.runOnUIThread(() -> {
                        preparing = false;
                        preparedSession = ready;
                    });
                });
            }

            @Override
            public void onFailed(String why) {
                preparing = false; // again the next time the app opens
                Log.w(TAG, "silent update: " + why);
            }
        });
    }

    /** Installs now, for a user who asked for it: the app closes. Only if {@link #possible}. */
    public static void installNow(Context context, File apk, Listener waiting) {
        if (Build.VERSION.SDK_INT < 31) {
            waiting.onFailed();
            return;
        }
        Context app = context.getApplicationContext();
        listener = waiting;
        preparedSession = -1; // write() drops it
        Updater.executor.execute(() -> {
            try {
                commit(app, write(app, apk));
            } catch (Exception e) {
                Log.w(TAG, "silent install failed: " + e);
                Problems.add(app, "Aggiornamento non installato: " + e.getClass().getSimpleName());
                AndroidUtilities.runOnUIThread(() -> failed(app));
            }
        });
    }

    /** Copies the APK into a session of Android's installer; this app's earlier ones are dropped. */
    @RequiresApi(31)
    private static int write(Context app, File apk) throws Exception {
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
            try {
                installer.abandonSession(old.getSessionId());
            } catch (Exception ignore) {
                // already over
            }
        }
        PackageInstaller.SessionParams params =
            new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        params.setSize(apk.length());
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                session.fsync(out);
            }
        } catch (Exception e) {
            installer.abandonSession(id);
            throw e;
        }
        return id;
    }

    @RequiresApi(31)
    private static void commit(Context app, int id) throws Exception {
        // Mutable: Android adds the result to it. It can only reach our own receiver
        PendingIntent result = PendingIntent.getBroadcast(app, id, new Intent(app, ResultReceiver.class),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        try (PackageInstaller.Session session = app.getPackageManager().getPackageInstaller().openSession(id)) {
            session.commit(result.getIntentSender());
        }
    }

    private static void refused(Context context) {
        Updater.prefs(context).edit().putString(KEY_REFUSED_BY, Updater.VERSION).apply();
    }

    private static void failed(Context context) {
        refused(context);
        Listener waiting = listener;
        listener = null;
        if (waiting != null) waiting.onFailed();
    }

    /** What Android's installer answers. After a success it's the new version that gets it. */
    public static final class ResultReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            Log.d(TAG, "installer: status " + status + " " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            if (status == PackageInstaller.STATUS_SUCCESS) return;
            if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Problems.add(context, "Aggiornamento rifiutato da Android (codice " + status + ")");
                failed(context);
                return;
            }
            // Android wants to ask after all: this version doesn't try again by itself
            Problems.add(context, "Aggiornamento: Android ha chiesto la conferma");
            Listener waiting = listener;
            Intent confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (waiting == null || confirmation == null) {
                int id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
                try {
                    context.getPackageManager().getPackageInstaller().abandonSession(id);
                } catch (Exception ignore) {
                    // already over
                }
                failed(context);
                return;
            }
            refused(context);
            try {
                context.getApplicationContext().startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                waiting.onConfirmationNeeded();
            } catch (Exception e) {
                Log.w(TAG, "no confirmation window: " + e);
                failed(context);
            }
        }
    }
}
