package org.telegram.tv;

import android.content.Context;
import android.content.SharedPreferences;

/** The choices made in the settings: they are the device's, whatever the account in use. */
public final class Preferences {

    private static final String PREFS = "telestream_settings";
    private static final String KEY_HIDE_SCORES = "hide_scores";

    private Preferences() {}

    /** The score comes from a sports site and can be ahead of the video, giving a goal away. */
    public static boolean hideScores(Context context) {
        return prefs(context).getBoolean(KEY_HIDE_SCORES, false);
    }

    public static void setHideScores(Context context, boolean hide) {
        prefs(context).edit().putBoolean(KEY_HIDE_SCORES, hide).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
