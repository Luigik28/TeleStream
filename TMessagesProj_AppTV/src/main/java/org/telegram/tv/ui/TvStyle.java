package org.telegram.tv.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.widget.Button;

/**
 * Colors and pieces shared by the native screens (settings, account card, dialogs), so that they
 * look like the matches screen drawn by matches_tv.js: dark background with red and blue glows,
 * accent #FF4D67, buttons that turn white when focused.
 */
public final class TvStyle {

    public static final int BACKGROUND = 0xFF080B13;
    public static final int CARD = 0xFF111726;
    public static final int CARD_BORDER = 0xFF232C42;
    public static final int PANEL = 0xFF0B0F1A;
    public static final int TILE = 0xFF1A2236;
    public static final int TILE_FOCUSED = 0xFF1C2438;
    public static final int ACCENT = 0xFFFF4D67;
    public static final int TEXT_2 = 0xFF9AA6BD;
    public static final int TEXT_3 = 0xFF6B7690;
    public static final int CONNECTED = 0xFF3DDC84;
    public static final int DANGER_TEXT = 0xFFFF6B81;
    public static final int SCRIM = 0xE6040609;

    private TvStyle() {}

    public static int dp(Context context, float value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable rounded(int color, int radius, int strokeWidth, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        if (strokeWidth > 0) d.setStroke(strokeWidth, strokeColor);
        return d;
    }

    public static GradientDrawable oval(int color, int strokeWidth, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        if (strokeWidth > 0) d.setStroke(strokeWidth, strokeColor);
        return d;
    }

    /**
     * A pill button as in the matches screen: translucent, white when focused (or pressed, on a
     * phone). A dangerous one (log out) has red text, and turns red when focused.
     */
    public static Button pill(Context context, String text, int icon, boolean danger) {
        Button button = new Button(context);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(17f);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setStateListAnimator(null);
        int padding = dp(context, 24);
        button.setPadding(padding, 0, padding, 0);
        int[][] states = {new int[]{android.R.attr.state_pressed}, new int[]{android.R.attr.state_focused}, new int[]{}};
        ColorStateList textColors = new ColorStateList(states, new int[]{
            danger ? Color.WHITE : BACKGROUND,
            danger ? Color.WHITE : BACKGROUND,
            danger ? DANGER_TEXT : Color.WHITE});
        button.setTextColor(textColors);
        if (icon != 0) {
            Drawable drawable = context.getDrawable(icon);
            if (drawable != null) {
                int size = dp(context, 22);
                drawable.setBounds(0, 0, size, size);
                button.setCompoundDrawables(drawable, null, null, null);
                button.setCompoundDrawablePadding(dp(context, 10));
                button.setCompoundDrawableTintList(textColors);
            }
        }
        int radius = dp(context, 100);
        StateListDrawable background = new StateListDrawable();
        background.addState(states[0], rounded(danger ? ACCENT : Color.WHITE, radius, 0, 0));
        background.addState(states[1], rounded(danger ? ACCENT : Color.WHITE, radius, 0, 0));
        background.addState(states[2], rounded(0x14FFFFFF, radius, dp(context, 1), 0x1FFFFFFF));
        button.setBackground(background);
        if (icon != 0) centerIconAndText(button, padding);
        return button;
    }

    /**
     * A button wider than its content (full width, on a phone): the icon stays with the text in
     * the middle, instead of at the left edge. Its side padding grows to what is left over.
     */
    private static void centerIconAndText(Button button, int minPadding) {
        button.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            Drawable icon = button.getCompoundDrawables()[0];
            int content = (icon != null ? icon.getBounds().width() + button.getCompoundDrawablePadding() : 0)
                + (int) Math.ceil(button.getPaint().measureText(button.getText().toString()));
            int side = Math.max(minPadding, (r - l - content) / 2);
            if (side != button.getPaddingLeft()) {
                button.post(() -> button.setPadding(side, 0, side, 0));
            }
        });
    }
}
