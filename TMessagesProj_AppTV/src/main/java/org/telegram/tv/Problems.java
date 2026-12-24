package org.telegram.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The last things that went wrong, for "Info problemi" (ProblemsDialog): who has a problem sends
 * a photo of it. They stay on the device, and it's a screen meant to be shown around: only fixed
 * sentences, codes and class names go in, never an exception's message, an account, a link or
 * the title of a match.
 */
public final class Problems {

    /** As many as fit on a TV with the rest: the screen is for a photo. */
    static final int MAX = 4;
    static final int MAX_LENGTH = 140;

    private static final String TAG = "Problems";
    private static final String PREFS = "telestream_problems";
    private static final String KEY_LIST = "list";

    private Problems() {}

    public static final class Problem {
        public final long at;
        public final String what;
        /** How many times in a row. */
        public final int times;

        Problem(long at, String what, int times) {
            this.at = at;
            this.what = what;
            this.times = times;
        }
    }

    public static void add(Context context, String what) {
        save(context, what, false);
    }

    /** From the Application: notes a crash, then leaves it to whoever handled it before. */
    public static void watchCrashes(Context context) {
        Context app = context.getApplicationContext();
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                save(app, describeCrash(error), true); // now: the process is about to end
            } catch (Throwable ignore) {
                // the crash itself matters more
            }
            if (before != null) before.uncaughtException(thread, error);
        });
    }

    public static List<Problem> list(Context context) {
        return read(prefs(context).getString(KEY_LIST, null));
    }

    private static synchronized void save(Context context, String what, boolean now) {
        Log.w(TAG, what);
        SharedPreferences prefs = prefs(context);
        SharedPreferences.Editor editor = prefs.edit()
            .putString(KEY_LIST, with(prefs.getString(KEY_LIST, null), what, System.currentTimeMillis()));
        if (now) editor.commit(); else editor.apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ─── The saved list ───────────────────────────────────────────────────────

    /** The saved list with one more; the same as the last one is counted, not repeated. */
    static String with(String saved, String what, long at) {
        String text = what.replaceAll("\\s+", " ").trim();
        if (text.length() > MAX_LENGTH) text = text.substring(0, MAX_LENGTH - 1) + "…";
        List<Problem> problems = read(saved);
        int times = 1;
        if (!problems.isEmpty() && problems.get(0).what.equals(text)) times += problems.remove(0).times;
        problems.add(0, new Problem(at, text, times));
        JSONArray array = new JSONArray();
        try {
            for (Problem p : problems.subList(0, Math.min(MAX, problems.size()))) {
                array.put(new JSONObject().put("at", p.at).put("what", p.what).put("times", p.times));
            }
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e); // only for numbers that aren't finite
        }
        return array.toString();
    }

    static List<Problem> read(String saved) {
        List<Problem> problems = new ArrayList<>();
        if (saved == null) return problems;
        try {
            JSONArray array = new JSONArray(saved);
            for (int i = 0; i < array.length(); i++) {
                JSONObject p = array.getJSONObject(i);
                problems.add(new Problem(p.getLong("at"), p.getString("what"), p.optInt("times", 1)));
            }
        } catch (org.json.JSONException e) {
            problems.clear(); // unreadable: start again
        }
        return problems;
    }

    /** The error's type and where in Telegram's or our code, without its message. */
    static String describeCrash(Throwable error) {
        Throwable cause = error;
        for (int i = 0; i < 10 && cause.getCause() != null; i++) cause = cause.getCause();
        String text = "Chiusura imprevista: " + cause.getClass().getSimpleName();
        for (StackTraceElement at : cause.getStackTrace()) {
            if (!at.getClassName().startsWith("org.telegram.")) continue;
            String name = at.getClassName();
            return text + " in " + name.substring(name.lastIndexOf('.') + 1) + "." + at.getMethodName() + ":" + at.getLineNumber();
        }
        return text;
    }
}
