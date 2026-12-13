package org.telegram.tv.webapp;

import android.util.SparseIntArray;

import org.telegram.ui.ActionBar.Theme;

/**
 * Telegram's dark palette for the colors that end up in a mini app's theme_params (and in the
 * container's loading placeholder and popups), so mini apps open in dark mode like the rest of
 * the TV UI. Anything not listed falls back to the app's current theme.
 */
final class TvDarkTheme implements Theme.ResourcesProvider {

    static final int BACKGROUND = 0xFF17212B;

    private final SparseIntArray colors = new SparseIntArray();

    TvDarkTheme() {
        colors.put(Theme.key_dialogBackground, BACKGROUND);
        colors.put(Theme.key_windowBackgroundWhite, BACKGROUND);
        colors.put(Theme.key_windowBackgroundGray, 0xFF232E3C);
        colors.put(Theme.key_windowBackgroundWhiteBlackText, 0xFFF5F5F5);
        colors.put(Theme.key_windowBackgroundWhiteHintText, 0xFF708499);
        colors.put(Theme.key_windowBackgroundWhiteLinkText, 0xFF6AB3F3);
        colors.put(Theme.key_featuredStickers_addButton, 0xFF5288C1);
        colors.put(Theme.key_featuredStickers_buttonText, 0xFFFFFFFF);
        colors.put(Theme.key_actionBarDefault, BACKGROUND);
        colors.put(Theme.key_windowBackgroundWhiteBlueText4, 0xFF6AB2F2);
        colors.put(Theme.key_windowBackgroundWhiteBlueHeader, 0xFF6AB3F3);
        colors.put(Theme.key_windowBackgroundWhiteGrayText, 0xFF708499);
        colors.put(Theme.key_windowBackgroundWhiteGrayText2, 0xFF708499);
        colors.put(Theme.key_text_RedRegular, 0xFFEC3942);
        colors.put(Theme.key_text_RedBold, 0xFFEC3942);
        colors.put(Theme.key_divider, 0xFF111921);
        colors.put(Theme.key_bot_loadingIcon, 0xFF3A4A5C);
        colors.put(Theme.key_dialogTextBlack, 0xFFF5F5F5);
        colors.put(Theme.key_dialogTextGray3, 0xFF708499);
        colors.put(Theme.key_dialogButton, 0xFF6AB3F3);
    }

    @Override
    public int getColor(int key) {
        int i = colors.indexOfKey(key);
        return i >= 0 ? colors.valueAt(i) : Theme.getColor(key);
    }
}
