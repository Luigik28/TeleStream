package org.telegram.tv.ui;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/**
 * The same app runs on TVs and on phones. On a TV the screens are as they always were: full
 * screen, landscape, driven by the remote. On a phone (or a tablet) they are touched: the system
 * bars stay visible, the screens are drawn under them (Android 15+ always does it) and keep clear
 * of them with padding, and the simple screens stay in portrait.
 */
public final class Device {

    private static Boolean tv;

    private Device() {}

    /** True on a TV (leanback): the remote drives the app. */
    public static boolean isTv(Context context) {
        if (tv == null) {
            UiModeManager uiMode = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
            tv = uiMode != null && uiMode.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION
                || context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK);
        }
        return tv;
    }

    /** "questa TV", "questo telefono" or "questo tablet", for the texts that name the device. */
    public static String thisDevice(Context context) {
        if (isTv(context)) return "questa TV";
        return context.getResources().getConfiguration().smallestScreenWidthDp >= 600
            ? "questo tablet" : "questo telefono";
    }

    /** As {@link #thisDevice}, after "a"/"su": "alla TV", "al telefono", "al tablet". */
    public static String toThisDevice(Context context) {
        if (isTv(context)) return "alla TV";
        return context.getResources().getConfiguration().smallestScreenWidthDp >= 600
            ? "al tablet" : "al telefono";
    }

    /**
     * On a phone: system bars visible, the content kept clear of them and of the keyboard, and,
     * with {@code portrait}, the screen in portrait. Call it after setContentView. Nothing on a TV.
     */
    public static void setUpScreen(Activity activity, boolean portrait) {
        if (isTv(activity)) return;
        if (portrait) activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        Window window = activity.getWindow();
        // The theme is full screen, for the TV
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT < 30) return; // older phones: the system keeps the content clear of the bars
        window.setDecorFitsSystemWindows(false);
        if (Build.VERSION.SDK_INT < 35) {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
        }
        WindowInsetsController controller = window.getInsetsController();
        if (controller != null) {
            // Light icons: the screens are dark
            controller.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
        ViewGroup content = activity.findViewById(android.R.id.content);
        View root = content != null && content.getChildCount() > 0 ? content.getChildAt(0) : null;
        if (root != null) padForSystemBars(root);
    }

    /** The view's background goes under the bars; what it holds stays clear of them. */
    private static void padForSystemBars(View root) {
        if (Build.VERSION.SDK_INT < 30) return;
        final int left = root.getPaddingLeft(), top = root.getPaddingTop();
        final int right = root.getPaddingRight(), bottom = root.getPaddingBottom();
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom);
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();
    }

    /**
     * Phone only, for the video: system bars hidden (a swipe from the edge shows them for a
     * moment), or visible again.
     */
    public static void setImmersive(Activity activity, boolean immersive) {
        if (isTv(activity) || Build.VERSION.SDK_INT < 30) return;
        WindowInsetsController controller = activity.getWindow().getInsetsController();
        if (controller == null) return;
        if (immersive) {
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsets.Type.systemBars());
        } else {
            controller.show(WindowInsets.Type.systemBars());
        }
    }
}
