package org.telegram.tv;

import android.app.NotificationManager;
import android.content.Context;

import org.telegram.messenger.NotificationsController;
import org.telegram.messenger.UserConfig;

/**
 * No alerts for the account's Telegram messages: the library would notify them and put how many
 * are unread on the app's icon, but here nobody reads messages. From Android 13 the missing
 * POST_NOTIFICATIONS permission already stops the notifications; before (Android 12 on a phone)
 * nothing does.
 *
 * Only this device's settings change, nothing is sent to Telegram: its own app keeps notifying.
 */
public final class MessageAlerts {

    private MessageAlerts() {}

    /**
     * Before the library reads them: every message counts as already dismissed, stories are off,
     * no number on the icon. For every slot, as an account's logout clears its settings.
     */
    public static void turnOff(Context context) {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            // MessagesController's file: asking it would create the slot's whole controller
            context.getSharedPreferences("Notifications" + (a == 0 ? "" : a), Context.MODE_PRIVATE).edit()
                .putInt("dismissDate", Integer.MAX_VALUE)
                .putBoolean("EnableAllStories", false)
                .putBoolean("badgeNumber", false)
                .apply();
        }
    }

    /** Also takes away what an older version left: notifications and the number on the icon. */
    public static void clear(Context context, int account) {
        turnOff(context);
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            // Already created ones have read their settings
            if (UserConfig.getInstance(a).isClientActivated()) NotificationsController.getInstance(a).showBadgeNumber = false;
        }
        NotificationsController.getInstance(account).updateBadge();
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) manager.cancelAll(); // TeleStream has none of its own
    }
}
