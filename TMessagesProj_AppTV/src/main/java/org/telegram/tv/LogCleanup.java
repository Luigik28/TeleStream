package org.telegram.tv;

import android.content.Context;

import org.telegram.messenger.BuildVars;
import org.telegram.messenger.Utilities;

import java.io.File;

/**
 * The library's log files: in the debug build it writes two at every start and never deletes
 * them. On the Sharp they had reached 178 MB in three weeks, and they hold every MTProto
 * request in full. At startup, the debug keeps the last {@link #KEEP_DAYS} days; the release,
 * which doesn't log, deletes the ones a debug left.
 *
 * Heap dumps go at every start: the debug's ANRDetector writes one (43 MB, the app's whole
 * memory) whenever the main thread stalls for 5 s, as on the Sharp's first start after an
 * install.
 */
public final class LogCleanup {

    private static final String TAG = "LogCleanup";
    private static final int KEEP_DAYS = 3;

    private LogCleanup() {}

    public static void run(Context context) {
        Utilities.globalQueue.postRunnable(() -> {
            long cutoff = BuildVars.LOGS_ENABLED
                ? System.currentTimeMillis() - KEEP_DAYS * 24 * 60 * 60 * 1000L
                : Long.MAX_VALUE;
            int deleted = 0;
            long bytes = 0;
            // The folders AndroidUtilities.getLogsDir() may use. Not created if missing.
            File external = context.getExternalFilesDir(null);
            File[] dirs = {
                external != null ? new File(external, "logs") : null,
                new File(context.getCacheDir(), "logs"),
                new File(context.getFilesDir(), "logs"),
            };
            for (File dir : dirs) {
                File[] files = dir != null ? dir.listFiles() : null;
                if (files == null) continue;
                for (File f : files) {
                    if (!f.isFile()) continue;
                    if (f.lastModified() >= cutoff && !f.getName().endsWith(".hprof")) continue;
                    long size = f.length();
                    if (f.delete()) { deleted++; bytes += size; }
                }
            }
            if (deleted > 0) {
                android.util.Log.d(TAG, "deleted " + deleted + " log files, " + (bytes / 1024) + " KB");
            }
        });
    }
}
