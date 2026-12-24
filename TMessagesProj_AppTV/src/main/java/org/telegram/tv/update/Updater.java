package org.telegram.tv.update;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.tv.BuildConfig;
import org.telegram.tv.Problems;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Updates from the releases of the repo on GitHub. Their APKs are signed with the same key as
 * this one, so Android installs them over it and accounts and settings stay.
 *
 * This build's version is {@link #VERSION}, the tag of its release without the "v": GitHub
 * knows nothing else about the APK (versionCode is the Telegram library's, the same in every
 * build). A version with a suffix ("1.1.0-beta2") is a test one: who has it
 * gets the pre-releases too, who has a stable one only the stable ones.
 *
 * Where Android allows it they install without its confirmation: see {@link SilentUpdate}.
 *
 * Release builds look by themselves ({@link #autoCheckDue}); from the settings anyone can, also
 * a debug build (that one would be replaced by the published APK).
 */
public final class Updater {

    /** This build's version: raise it in build.gradle, and tag its release with "v" + it, before publishing. */
    public static final String VERSION = BuildConfig.VERSION_NAME;

    private static final String TAG = "Updater";
    private static final String RELEASES_URL = "https://api.github.com/repos/Luigik28/TeleStream/releases?per_page=30";
    private static final String PREFS = "telestream_update";
    private static final String KEY_LAST_CHECK = "last_check";
    private static final String KEY_VERSION = "version";
    private static final String KEY_JUST_UPDATED = "just_updated";
    /** Release builds look for a new version at most this often (after a check that worked). */
    private static final long AUTO_CHECK_EVERY_MS = 12 * 60 * 60 * 1000L;
    private static final int TIMEOUT_MS = 15_000;
    private static final Pattern VERSION_PATTERN = Pattern.compile("\\d+(\\.\\d+)*(-[0-9A-Za-z.]+)?");

    /** One at a time: checks and downloads. */
    static final ExecutorService executor = Executors.newSingleThreadExecutor();

    private Updater() {}

    /** A published version newer than this one, with its APK. */
    public static final class Release {
        public final String version;
        public final boolean prerelease;
        final String apkUrl;
        final long apkSize;
        /** Hex SHA-256 of the APK, when GitHub gives it ("digest" of the asset). */
        @Nullable final String sha256;

        Release(String version, boolean prerelease, String apkUrl, long apkSize, @Nullable String sha256) {
            this.version = version;
            this.prerelease = prerelease;
            this.apkUrl = apkUrl;
            this.apkSize = apkSize;
            this.sha256 = sha256;
        }
    }

    public interface CheckCallback {
        /** On the main thread: {@code newer} is null when this is the latest, or the check failed. */
        void onResult(@Nullable Release newer, boolean failed);
    }

    public interface DownloadListener {
        /** On the main thread, as the APK arrives; {@code total} is 0 if unknown. */
        void onProgress(long done, long total);

        void onDone(File apk);

        /** Why, in a sentence for the user. */
        void onFailed(String why);
    }

    /** A running download. */
    public static final class Download {
        volatile boolean cancelled;

        public void cancel() {
            cancelled = true;
        }
    }

    // ─── New version ──────────────────────────────────────────────────────────

    /** From the Application: the first time a version runs, the APK it came from goes away. */
    public static void onAppStart(Context context) {
        String last = prefs(context).getString(KEY_VERSION, null);
        if (VERSION.equals(last)) return;
        prefs(context).edit().putString(KEY_VERSION, VERSION).putBoolean(KEY_JUST_UPDATED, last != null).apply();
        Context app = context.getApplicationContext();
        executor.execute(() -> {
            File[] old = updateDir(app).listFiles();
            if (old != null) for (File f : old) f.delete();
        });
    }

    /** True once after an update, which may have happened without the user noticing. */
    public static boolean takeJustUpdated(Context context) {
        if (!prefs(context).getBoolean(KEY_JUST_UPDATED, false)) return false;
        prefs(context).edit().remove(KEY_JUST_UPDATED).apply();
        return true;
    }

    // ─── Check ────────────────────────────────────────────────────────────────

    /** True when a release build should look for a new version: at most every 12 hours. */
    public static boolean autoCheckDue(Context context) {
        if (BuildConfig.DEBUG) return false;
        long last = prefs(context).getLong(KEY_LAST_CHECK, 0);
        long now = System.currentTimeMillis();
        return now - last >= AUTO_CHECK_EVERY_MS || now < last;
    }

    public static void markChecked(Context context) {
        prefs(context).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();
    }

    public static void check(CheckCallback callback) {
        executor.execute(() -> {
            Release newer = null;
            boolean failed = false;
            try {
                newer = findNewer(new JSONArray(fetchText(RELEASES_URL)), VERSION);
                Log.d(TAG, "this is " + VERSION + ", newer: " + (newer != null ? newer.version : "none"));
            } catch (Exception e) {
                Log.w(TAG, "check failed: " + e);
                failed = true;
            }
            Release result = newer;
            boolean resultFailed = failed;
            AndroidUtilities.runOnUIThread(() -> callback.onResult(result, resultFailed));
        });
    }

    /**
     * The newest of GitHub's releases that who has {@code current} should get. A version with a
     * suffix is a test one also if it was published without marking it as a pre-release: by
     * mistake it would install by itself on everyone's devices.
     */
    @Nullable
    static Release findNewer(JSONArray releases, String current) {
        boolean testVersion = current.contains("-");
        Release best = null;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject release = releases.optJSONObject(i);
            if (release == null || release.optBoolean("draft")) continue;
            String version = release.optString("tag_name").replaceFirst("^[vV]", "");
            boolean prerelease = release.optBoolean("prerelease") || version.contains("-");
            if (prerelease && !testVersion) continue;
            if (!VERSION_PATTERN.matcher(version).matches() || compare(version, current) <= 0) continue;
            if (best != null && compare(version, best.version) <= 0) continue;
            JSONObject apk = null;
            JSONArray assets = release.optJSONArray("assets");
            for (int a = 0; assets != null && a < assets.length(); a++) {
                JSONObject asset = assets.optJSONObject(a);
                if (asset != null && asset.optString("name").toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    apk = asset;
                    break;
                }
            }
            if (apk == null) continue;
            String digest = apk.optString("digest", "");
            best = new Release(version, prerelease, apk.optString("browser_download_url"), apk.optLong("size"),
                digest.startsWith("sha256:") ? digest.substring(7).toLowerCase(Locale.ROOT) : null);
        }
        return best;
    }

    /**
     * Compares two versions: the numbers first ("1.10.0" > "1.9.2"), then a version without suffix
     * comes after the same with one ("1.1.0" > "1.1.0-beta2"), and the suffixes compare their
     * numbers as numbers ("beta10" > "beta9" > "beta").
     */
    static int compare(String a, String b) {
        String[] partsA = a.split("-", 2), partsB = b.split("-", 2);
        String[] numbersA = partsA[0].split("\\."), numbersB = partsB[0].split("\\.");
        for (int i = 0; i < Math.max(numbersA.length, numbersB.length); i++) {
            long x = i < numbersA.length ? parseNumber(numbersA[i]) : 0;
            long y = i < numbersB.length ? parseNumber(numbersB[i]) : 0;
            if (x != y) return Long.compare(x, y);
        }
        String suffixA = partsA.length > 1 ? partsA[1] : null, suffixB = partsB.length > 1 ? partsB[1] : null;
        if (suffixA == null || suffixB == null) {
            return suffixA == null ? (suffixB == null ? 0 : 1) : -1;
        }
        List<String> runsA = runs(suffixA), runsB = runs(suffixB);
        for (int i = 0; i < Math.min(runsA.size(), runsB.size()); i++) {
            String x = runsA.get(i), y = runsB.get(i);
            boolean numbers = Character.isDigit(x.charAt(0)) && Character.isDigit(y.charAt(0));
            int c = numbers ? Long.compare(parseNumber(x), parseNumber(y)) : x.compareToIgnoreCase(y);
            if (c != 0) return c;
        }
        return Integer.compare(runsA.size(), runsB.size());
    }

    /** "beta12" → ["beta", "12"]. */
    private static List<String> runs(String s) {
        List<String> runs = new ArrayList<>();
        Matcher m = Pattern.compile("\\d+|\\D+").matcher(s);
        while (m.find()) runs.add(m.group());
        return runs;
    }

    private static long parseNumber(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ─── Download ─────────────────────────────────────────────────────────────

    public static Download download(Context context, Release release, DownloadListener listener) {
        Context app = context.getApplicationContext();
        Download download = new Download();
        executor.execute(() -> {
            String error;
            try {
                File apk = downloadApk(app, release, download, listener);
                if (apk != null) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (!download.cancelled) listener.onDone(apk);
                    });
                }
                return;
            } catch (UpdateException e) {
                error = e.getMessage();
            } catch (Exception e) {
                Log.w(TAG, "download failed: " + e);
                error = "Download interrotto: controlla la connessione e riprova.";
            }
            String why = error;
            if (!download.cancelled) Problems.add(app, "Aggiornamento " + release.version + ": " + why);
            AndroidUtilities.runOnUIThread(() -> {
                if (!download.cancelled) listener.onFailed(why);
            });
        });
        return download;
    }

    /** The APK, checked; null if cancelled. */
    @Nullable
    private static File downloadApk(Context context, Release release, Download download, DownloadListener listener) throws Exception {
        File dir = updateDir(context);
        File ready = new File(dir, "TeleStream-" + release.version + ".apk");
        if (release.sha256 != null && ready.isFile() && release.sha256.equals(sha256(ready))) return ready; // not installed yet
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete(); // earlier downloads
        if (!dir.isDirectory() && !dir.mkdirs()) throw new UpdateException("Non riesco a salvare l'aggiornamento.");
        File part = new File(dir, "TeleStream-" + release.version + ".apk.part");
        File apk = new File(dir, "TeleStream-" + release.version + ".apk");

        HttpURLConnection connection = open(release.apkUrl); // GitHub redirects to its file host
        try {
            if (connection.getResponseCode() != 200) throw new java.io.IOException("HTTP " + connection.getResponseCode());
            long total = connection.getContentLengthLong() > 0 ? connection.getContentLengthLong() : release.apkSize;
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            long done = 0;
            long lastReport = 0;
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (download.cancelled) {
                        part.delete();
                        return null;
                    }
                    out.write(buffer, 0, n);
                    sha256.update(buffer, 0, n);
                    done += n;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastReport >= 200) {
                        lastReport = now;
                        long doneNow = done;
                        AndroidUtilities.runOnUIThread(() -> {
                            if (!download.cancelled) listener.onProgress(doneNow, total);
                        });
                    }
                }
            }
            if (release.apkSize > 0 && done != release.apkSize) {
                part.delete();
                throw new UpdateException("Download incompleto: riprova.");
            }
            if (release.sha256 != null && !release.sha256.equals(hex(sha256.digest()))) {
                part.delete();
                throw new UpdateException("Il file scaricato non è quello pubblicato: riprova.");
            }
        } finally {
            connection.disconnect();
        }
        if (!part.renameTo(apk)) throw new UpdateException("Non riesco a salvare l'aggiornamento.");

        // Not something else under the same name: the same app (Android checks the signature)
        PackageInfo info = context.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
        if (info == null || !context.getPackageName().equals(info.packageName)) {
            apk.delete();
            throw new UpdateException("Il file scaricato non è un aggiornamento di TeleStream.");
        }
        if (Build.VERSION.SDK_INT < 24) apk.setReadable(true, false); // read by the installer as a file
        return apk;
    }

    /** Android 7+ gives the installer the file through UpdateFileProvider; before, as a file outside the app. */
    private static File updateDir(Context context) {
        File base = Build.VERSION.SDK_INT >= 24 ? context.getCacheDir() : context.getExternalCacheDir();
        return new File(base != null ? base : context.getCacheDir(), "update");
    }

    // ─── Install ──────────────────────────────────────────────────────────────

    /**
     * Hands the APK to Android's installer, which asks for confirmation (and, the first time, to
     * allow TeleStream to install apps). False if there's no installer to open.
     */
    public static boolean install(Context context, File apk) {
        Context app = context.getApplicationContext();
        Uri uri = Build.VERSION.SDK_INT >= 24
            ? FileProvider.getUriForFile(app, app.getPackageName() + ".update", apk)
            : Uri.fromFile(apk);
        Intent intent = new Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            // From the application, not the activity: TvWebAppActivity.startActivity() stops
            // the Intents to other apps
            app.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "no installer: " + e);
            return false;
        }
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("User-Agent", "TeleStream/" + VERSION);
        return connection;
    }

    private static String fetchText(String url) throws Exception {
        HttpURLConnection connection = open(url);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            if (connection.getResponseCode() != 200) throw new java.io.IOException("HTTP " + connection.getResponseCode());
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[16 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                    if (out.size() > 4 * 1024 * 1024) throw new java.io.IOException("response too large");
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        return hex(digest.digest());
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }

    /** A failure with its sentence for the user. */
    private static final class UpdateException extends Exception {
        UpdateException(String message) {
            super(message);
        }
    }
}
