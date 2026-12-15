package org.telegram.tv.login;

import android.app.Activity;
import android.content.Intent;
import android.text.TextUtils;
import android.util.Log;

import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;
import org.telegram.tv.activity.TvMainActivity;

import java.util.ArrayList;

/**
 * The Telegram accounts on this TV. The library keeps each account in its own slot
 * (UserConfig.MAX_ACCOUNT_COUNT of them, with its own config and connection) and remembers the
 * one in use in UserConfig.selectedAccount, saved with slot 0. Telegram allows 3 accounts on a
 * device, 4 with a Premium one here (the library has 4 slots).
 *
 * Upstream loads every slot in ApplicationLoader.postInitApplication(), which the TV does not run
 * (see TvLaunchActivity): loadAll() does it, and it only reads the saved preferences.
 */
public final class Accounts {

    private static final String TAG = "TvAccounts";

    private Accounts() {}

    /** Loads the saved state of every slot. Slot 0 first: it holds the selected account. */
    public static void loadAll() {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            UserConfig.getInstance(a).loadConfig();
        }
    }

    public static boolean isLoggedIn(int account) {
        return account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT
            && UserConfig.getInstance(account).isClientActivated();
    }

    /** The slots with an account, in order. */
    public static ArrayList<Integer> loggedIn() {
        ArrayList<Integer> accounts = new ArrayList<>();
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (isLoggedIn(a)) accounts.add(a);
        }
        return accounts;
    }

    public static int maxCount() {
        return Math.min(UserConfig.getMaxAccountCount(), UserConfig.MAX_ACCOUNT_COUNT);
    }

    /** A slot for one more account, or -1 when Telegram allows no more. */
    public static int freeSlot() {
        if (loggedIn().size() >= maxCount()) return -1;
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (!isLoggedIn(a)) return a;
        }
        return -1;
    }

    /**
     * The account in use: the selected one, or the first logged in if that one is not (after a
     * logout), which becomes the selected one. -1 when there is none.
     */
    public static int current() {
        loadAll();
        if (isLoggedIn(UserConfig.selectedAccount)) return UserConfig.selectedAccount;
        for (int a : loggedIn()) {
            Log.d(TAG, "account " + UserConfig.selectedAccount + " is not logged in: using " + a);
            select(a);
            return a;
        }
        return -1;
    }

    public static void select(int account) {
        UserConfig.selectedAccount = account;
        UserConfig.getInstance(0).saveConfig(false);
    }

    /** Makes the account the one in use and starts again from the bot, in a new task. */
    public static void switchTo(Activity from, int account) {
        Log.d(TAG, "switching to account " + account);
        select(account);
        from.startActivity(new Intent(from, TvMainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        from.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    /** Another slot logged in with this user, or -1. */
    public static int findUser(long userId, int exceptAccount) {
        for (int a : loggedIn()) {
            if (a != exceptAccount && UserConfig.getInstance(a).getClientUserId() == userId) return a;
        }
        return -1;
    }

    /** Another slot logged in with this phone number (digits with the country code), or -1. */
    public static int findPhone(String digits, int exceptAccount) {
        for (int a : loggedIn()) {
            TLRPC.User user = UserConfig.getInstance(a).getCurrentUser();
            if (a != exceptAccount && user != null && !TextUtils.isEmpty(user.phone)
                    && user.phone.replaceAll("[^0-9]", "").equals(digits)) {
                return a;
            }
        }
        return -1;
    }

    /** The users of the other slots: the QR must not log any of them in again (except_ids). */
    public static ArrayList<Long> otherUserIds(int exceptAccount) {
        ArrayList<Long> ids = new ArrayList<>();
        for (int a : loggedIn()) {
            if (a != exceptAccount) ids.add(UserConfig.getInstance(a).getClientUserId());
        }
        return ids;
    }
}
