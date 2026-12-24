package org.telegram.tv.activity;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.PhoneFormat.PhoneFormat;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.tv.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.tv.Preferences;
import org.telegram.tv.login.Accounts;
import org.telegram.tv.login.TvLaunchActivity;
import org.telegram.tv.login.TvLoginActivity;
import org.telegram.tv.ui.Device;
import org.telegram.tv.ui.TvStyle;
import org.telegram.tv.update.UpdateDialog;
import org.telegram.tv.update.Updater;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;

import java.util.ArrayList;

/**
 * Settings, in the style of the matches screen. At the top the Telegram accounts on this TV, as
 * tiles with their photo: OK on the one in use opens its card (AccountInfoDialog), OK on another
 * makes it the one in use (the bot and the matches start again with it), and "Aggiungi account"
 * logs one more in, while Telegram allows it (see Accounts). Below: the card of the account in
 * use, the check for a new version on GitHub (see Updater), and the logout, which leaves the
 * other accounts on the TV and goes to the next one. At the top right whether the matches show
 * their score, and what went wrong lately (ProblemsDialog). At the bottom the version of the app.
 *
 * On a phone (see Device) the same screen is touched: it scrolls, the tiles are smaller and
 * scroll sideways, the buttons are one under the other and there are no key hints.
 */
public class TvSettingsActivity extends Activity {

    private static final String TAG = "TvSettings";

    private final int account = UserConfig.selectedAccount;
    private boolean tv;
    private int photoDp;
    private int tileWidthDp;
    private LinearLayout tiles;
    private TextView countView;
    private boolean checkingUpdates;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Accounts.loadAll();
        tv = Device.isTv(this);
        photoDp = tv ? 96 : 76;
        tileWidthDp = tv ? 184 : 150;

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundResource(R.drawable.splash_background);
        root.setClipChildren(false);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        if (tv) {
            content.setPadding(dp(64), dp(40), dp(64), 0);
            root.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            content.setPadding(dp(20), dp(28), dp(20), dp(28));
            ScrollView scroll = new ScrollView(this);
            scroll.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        // "● Impostazioni", as "● Eventi" in the matches screen
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        dot.setBackground(TvStyle.oval(TvStyle.ACCENT, 0, 0));
        titleRow.addView(dot, new LinearLayout.LayoutParams(dp(14), dp(14)));
        TextView title = new TextView(this);
        title.setText("Impostazioni");
        title.setTextColor(Color.WHITE);
        title.setTextSize(tv ? 34f : 28f);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = dp(16);
        titleRow.addView(title, titleLp);
        content.addView(titleRow);

        TextView subtitle = new TextView(this);
        subtitle.setText("Scegli l'account Telegram da usare su " + Device.thisDevice(this));
        subtitle.setTextColor(TvStyle.TEXT_2);
        subtitle.setTextSize(tv ? 17f : 15f);
        LinearLayout.LayoutParams subtitleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subtitleLp.topMargin = dp(4);
        content.addView(subtitle, subtitleLp);

        // "ACCOUNT  1 di 3", as "IN DIRETTA  4"
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.HORIZONTAL);
        section.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setText("ACCOUNT");
        label.setTextColor(TvStyle.TEXT_2);
        label.setTextSize(15f);
        label.setLetterSpacing(0.14f);
        label.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        section.addView(label);
        countView = new TextView(this);
        countView.setTextColor(Color.WHITE);
        countView.setTextSize(14f);
        countView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        countView.setPadding(dp(10), dp(3), dp(10), dp(3));
        countView.setBackground(TvStyle.rounded(TvStyle.TILE, dp(8), 0, 0));
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        countLp.leftMargin = dp(12);
        section.addView(countView, countLp);
        LinearLayout.LayoutParams sectionLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sectionLp.topMargin = dp(28);
        content.addView(section, sectionLp);

        tiles = new LinearLayout(this);
        tiles.setOrientation(LinearLayout.HORIZONTAL);
        tiles.setClipChildren(false);
        tiles.setClipToPadding(false);
        LinearLayout.LayoutParams tilesLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tilesLp.topMargin = dp(12);
        tilesLp.leftMargin = -dp(12); // the tiles' padding: the photos line up with the title
        if (tv) {
            content.addView(tiles, tilesLp);
        } else {
            // On a phone up to four tiles don't fit: they scroll sideways
            HorizontalScrollView tilesScroll = new HorizontalScrollView(this);
            tilesScroll.setHorizontalScrollBarEnabled(false);
            tilesScroll.setClipToPadding(false);
            tilesScroll.addView(tiles);
            tilesLp.rightMargin = -dp(20); // to the edge of the screen
            content.addView(tilesScroll, tilesLp);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(tv ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        Button info = TvStyle.pill(this, "Info account", R.drawable.ic_info, false);
        info.setOnClickListener(v -> showAccountInfo());
        actions.addView(info, new LinearLayout.LayoutParams(
            tv ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        Button update = TvStyle.pill(this, "Cerca aggiornamenti", R.drawable.ic_update, false);
        update.setOnClickListener(v -> checkUpdates(update));
        LinearLayout.LayoutParams updateLp = new LinearLayout.LayoutParams(
            tv ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        if (tv) updateLp.leftMargin = dp(16); else updateLp.topMargin = dp(12);
        actions.addView(update, updateLp);
        Button logout = TvStyle.pill(this, "Esci da questo account", R.drawable.ic_logout, true);
        logout.setOnClickListener(v -> confirmLogout());
        LinearLayout.LayoutParams logoutLp = new LinearLayout.LayoutParams(
            tv ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        if (tv) logoutLp.leftMargin = dp(16); else logoutLp.topMargin = dp(12);
        actions.addView(logout, logoutLp);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
            tv ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = dp(tv ? 20 : 28);
        content.addView(actions, actionsLp);

        Button problems = TvStyle.pill(this, "Info problemi", R.drawable.ic_info, false);
        problems.setOnClickListener(v -> new ProblemsDialog(this).show());
        FrameLayout scores = scoresToggle();
        if (tv) {
            // At the top right: the row of buttons has no room left
            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.addView(scores, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52)));
            LinearLayout.LayoutParams problemsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52));
            problemsLp.leftMargin = dp(16);
            top.addView(problems, problemsLp);
            FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(52), Gravity.TOP | Gravity.END);
            topLp.topMargin = dp(40);
            topLp.rightMargin = dp(64);
            root.addView(top, topLp);
        } else {
            LinearLayout.LayoutParams scoresLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
            scoresLp.topMargin = dp(12);
            actions.addView(scores, 1, scoresLp); // after the account's info
            LinearLayout.LayoutParams problemsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
            problemsLp.topMargin = dp(12);
            actions.addView(problems, 3, problemsLp); // before the logout
        }

        TextView version = new TextView(this);
        version.setText("TeleStream " + Updater.VERSION);
        version.setTextColor(TvStyle.TEXT_3);
        version.setTextSize(14f);
        if (tv) {
            FrameLayout.LayoutParams versionLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
            versionLp.rightMargin = dp(64);
            versionLp.bottomMargin = dp(28);
            root.addView(version, versionLp);
        } else {
            LinearLayout.LayoutParams versionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            versionLp.gravity = Gravity.CENTER_HORIZONTAL;
            versionLp.topMargin = dp(24);
            content.addView(version, versionLp);
        }

        // Keys, as at the bottom of the matches screen
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        addKeyHint(footer, "OK", "Seleziona");
        addKeyHint(footer, "BACK", "Indietro");
        FrameLayout.LayoutParams footerLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        footerLp.leftMargin = dp(64);
        footerLp.bottomMargin = dp(24);
        if (tv) root.addView(footer, footerLp); // a phone has no remote

        setContentView(root);
        Device.setUpScreen(this, true);
        buildTiles();

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            backInvokedCallback = BackInvokedRegistration.register(this, this::closeWithTransition);
        }
    }

    /**
     * "Nascondi risultati" or "Mostra risultati": two buttons in the same place, one at a time,
     * as each has its own icon. The matches screen reads the choice when it's back (onResume).
     */
    private FrameLayout scoresToggle() {
        FrameLayout box = new FrameLayout(this);
        Button hide = TvStyle.pill(this, "Nascondi risultati", R.drawable.ic_hide, false);
        Button show = TvStyle.pill(this, "Mostra risultati", R.drawable.ic_show, false);
        boolean hidden = Preferences.hideScores(this);
        hide.setVisibility(hidden ? View.GONE : View.VISIBLE);
        show.setVisibility(hidden ? View.VISIBLE : View.GONE);
        hide.setOnClickListener(v -> setScoresHidden(true, hide, show));
        show.setOnClickListener(v -> setScoresHidden(false, show, hide));
        for (Button button : new Button[]{hide, show}) {
            box.addView(button, new FrameLayout.LayoutParams(
                tv ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT, dp(52), Gravity.END));
        }
        return box;
    }

    private void setScoresHidden(boolean hidden, Button pressed, Button other) {
        Preferences.setHideScores(this, hidden);
        other.setVisibility(View.VISIBLE);
        if (pressed.isFocused()) other.requestFocus(); // before the pressed one goes away with it
        pressed.setVisibility(View.GONE);
        Toast.makeText(this, hidden ? "I risultati non si vedono più, i minuti sì"
            : "I risultati si vedono di nuovo", Toast.LENGTH_SHORT).show();
    }

    /** Asked by the user: also in a debug build, which the published APK would replace. */
    private void checkUpdates(Button button) {
        if (checkingUpdates) return;
        checkingUpdates = true;
        CharSequence text = button.getText();
        button.setText("Controllo in corso…");
        Updater.check((newer, failed) -> {
            checkingUpdates = false;
            if (isFinishing() || isDestroyed()) return;
            button.setText(text);
            if (failed) {
                Toast.makeText(this, "Non riesco a controllare gli aggiornamenti: controlla la connessione", Toast.LENGTH_LONG).show();
                return;
            }
            Updater.markChecked(this);
            if (newer != null) {
                new UpdateDialog(this, newer).show();
            } else {
                Toast.makeText(this, "Hai già l'ultima versione (" + Updater.VERSION + ")", Toast.LENGTH_LONG).show();
            }
        });
    }

    private void buildTiles() {
        tiles.removeAllViews();
        ArrayList<Integer> accounts = Accounts.loggedIn();
        View inUse = null;
        for (int a : accounts) {
            View tile = accountTile(a);
            if (a == account) inUse = tile;
            tiles.addView(tile, tileParams());
        }
        int free = Accounts.freeSlot();
        if (free >= 0) tiles.addView(addTile(free), tileParams());
        countView.setText(accounts.size() + " di " + Accounts.maxCount());
        if (inUse != null) inUse.requestFocus();
    }

    private LinearLayout.LayoutParams tileParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(tileWidthDp), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(tv ? 16 : 4);
        return lp;
    }

    private View accountTile(int a) {
        boolean current = a == account;
        // The user known to MessagesController is the most recent; the saved one is the fallback
        UserConfig config = UserConfig.getInstance(a);
        TLRPC.User user = current ? MessagesController.getInstance(a).getUser(config.getClientUserId()) : null;
        if (user == null) user = config.getCurrentUser();

        LinearLayout tile = newTile();
        FrameLayout photoBox = new FrameLayout(this);
        View ring = new View(this);
        ring.setBackground(TvStyle.oval(Color.TRANSPARENT, dp(current ? 3 : 2), current ? TvStyle.ACCENT : 0x33FFFFFF));
        photoBox.addView(ring, new FrameLayout.LayoutParams(dp(photoDp + 10), dp(photoDp + 10), Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        BackupImageView photo = new BackupImageView(this);
        photo.setRoundRadius(dp(photoDp / 2));
        // The photo is downloaded with the connection of its own account
        photo.getImageReceiver().setCurrentAccount(a);
        AvatarDrawable avatar = new AvatarDrawable();
        avatar.setTextSize(dp(tv ? 34 : 28));
        if (user != null) {
            avatar.setInfo(a, user);
            photo.setImage(
                ImageLocation.getForUserOrChat(user, ImageLocation.TYPE_BIG), photoDp + "_" + photoDp,
                ImageLocation.getForUserOrChat(user, ImageLocation.TYPE_SMALL), "50_50",
                avatar, null, null, 0, user);
        }
        FrameLayout.LayoutParams photoLp = new FrameLayout.LayoutParams(dp(photoDp), dp(photoDp), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        photoLp.topMargin = dp(5);
        photoBox.addView(photo, photoLp);

        if (current) {
            TextView badge = new TextView(this);
            badge.setText("IN USO");
            badge.setTextColor(Color.WHITE);
            badge.setTextSize(11f);
            badge.setLetterSpacing(0.08f);
            badge.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            badge.setPadding(dp(10), dp(3), dp(10), dp(3));
            badge.setBackground(TvStyle.rounded(TvStyle.ACCENT, dp(100), dp(2), TvStyle.BACKGROUND));
            photoBox.addView(badge, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        }
        tile.addView(photoBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(photoDp + 22)));

        String name = user == null ? "" : ((user.first_name != null ? user.first_name : "") + " "
            + (user.last_name != null ? user.last_name : "")).trim();
        String phone = user != null && !TextUtils.isEmpty(user.phone)
            ? PhoneFormat.getInstance().format("+" + user.phone) : "";
        addTileTexts(tile, name.isEmpty() ? "Account Telegram" : name, phone);

        tile.setOnClickListener(v -> {
            if (current) {
                showAccountInfo();
            } else {
                Accounts.switchTo(this, a);
            }
        });
        return tile;
    }

    private View addTile(int slot) {
        LinearLayout tile = newTile();
        FrameLayout photoBox = new FrameLayout(this);
        GradientDrawable circle = TvStyle.oval(0x0AFFFFFF, 0, 0);
        circle.setStroke(dp(2), 0x4DFFFFFF, dp(6), dp(5));
        ImageView plus = new ImageView(this);
        plus.setImageResource(R.drawable.ic_add);
        plus.setImageTintList(ColorStateList.valueOf(TvStyle.TEXT_2));
        plus.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int inset = dp(tv ? 31 : 25);
        plus.setPadding(inset, inset, inset, inset);
        plus.setBackground(circle);
        photoBox.addView(plus, new FrameLayout.LayoutParams(dp(photoDp + 10), dp(photoDp + 10), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        tile.addView(photoBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(photoDp + 22)));
        addTileTexts(tile, "Aggiungi account", "Con il QR o il numero");
        tile.setOnClickListener(v -> {
            Log.d(TAG, "adding an account in slot " + slot);
            startActivity(new Intent(this, TvLoginActivity.class).putExtra(TvLoginActivity.EXTRA_ACCOUNT, slot));
        });
        return tile;
    }

    /** A tile: framed in the accent color and a bit larger when focused, as the match cards. */
    private LinearLayout newTile() {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        tile.setPadding(dp(12), dp(14), dp(12), dp(14));
        tile.setFocusable(true);
        tile.setClickable(true);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_pressed},
            TvStyle.rounded(TvStyle.TILE_FOCUSED, dp(22), dp(3), TvStyle.ACCENT));
        background.addState(new int[]{android.R.attr.state_focused},
            TvStyle.rounded(TvStyle.TILE_FOCUSED, dp(22), dp(3), TvStyle.ACCENT));
        background.addState(new int[]{}, TvStyle.rounded(Color.TRANSPARENT, dp(22), 0, 0));
        tile.setBackground(background);
        tile.setOnFocusChangeListener((v, hasFocus) -> {
            float scale = hasFocus ? 1.05f : 1f;
            v.animate().scaleX(scale).scaleY(scale).setDuration(120).start();
        });
        return tile;
    }

    private void addTileTexts(LinearLayout tile, String title, String detail) {
        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(tv ? 18f : 14f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setGravity(Gravity.CENTER);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(8);
        tile.addView(titleView, titleLp);

        TextView detailView = new TextView(this);
        detailView.setText(detail);
        detailView.setTextColor(TvStyle.TEXT_3);
        detailView.setTextSize(tv ? 14f : 12f);
        detailView.setGravity(Gravity.CENTER);
        detailView.setSingleLine(true);
        detailView.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(detailView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addKeyHint(LinearLayout footer, String key, String action) {
        TextView keyView = new TextView(this);
        keyView.setText(key);
        keyView.setTextColor(Color.WHITE);
        keyView.setTextSize(13f);
        keyView.setPadding(dp(8), dp(2), dp(8), dp(2));
        keyView.setBackground(TvStyle.rounded(Color.TRANSPARENT, dp(6), dp(1), 0x66FFFFFF));
        LinearLayout.LayoutParams keyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        keyLp.leftMargin = footer.getChildCount() > 0 ? dp(28) : 0;
        footer.addView(keyView, keyLp);
        TextView actionView = new TextView(this);
        actionView.setText(action);
        actionView.setTextColor(TvStyle.TEXT_2);
        actionView.setTextSize(15f);
        LinearLayout.LayoutParams actionLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionLp.leftMargin = dp(10);
        footer.addView(actionView, actionLp);
    }

    private TLRPC.User currentUser() {
        UserConfig config = UserConfig.getInstance(account);
        TLRPC.User user = MessagesController.getInstance(account).getUser(config.getClientUserId());
        return user != null ? user : config.getCurrentUser();
    }

    private void showAccountInfo() {
        TLRPC.User user = currentUser();
        if (user == null) return;
        new AccountInfoDialog(this, account, user).show();
    }

    private void confirmLogout() {
        TLRPC.User user = currentUser();
        String name = user == null ? "" : ((user.first_name != null ? user.first_name : "") + " "
            + (user.last_name != null ? user.last_name : "")).trim();
        boolean others = Accounts.loggedIn().size() > 1;
        new ConfirmDialog(this,
            name.isEmpty() ? "Uscire dall'account?" : "Uscire da " + name + "?",
            others
                ? "L'account viene scollegato da " + Device.thisDevice(this) + ". Gli altri restano collegati: passi al prossimo."
                : "L'account viene scollegato da " + Device.thisDevice(this) + ". Per rientrare serviranno di nuovo il codice QR o il numero di telefono.",
            "Esci",
            this::doLogout).show();
    }

    /**
     * Only the account in use. The library then selects another logged-in account, if any, and
     * TvLaunchActivity goes on with it (or to the login).
     */
    private void doLogout() {
        Log.d(TAG, "logout of account " + account);
        MessagesController.getInstance(account).performLogout(1);
        Intent intent = new Intent(this, TvLaunchActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            closeWithTransition();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // Both of these are needed: TMessagesProj's manifest enables the Android 13+ predictive-back
    // dispatcher app-wide (android:enableOnBackInvokedCallback), which bypasses
    // onKeyDown(KEYCODE_BACK) above on some TVs/OS versions. Without a callback here, the system
    // still finishes the Activity by default (same end result), but skips our slide-out transition.
    @Override
    public void onBackPressed() {
        closeWithTransition();
    }

    private void closeWithTransition() {
        finish();
        overridePendingTransition(0, R.anim.tv_slide_out_right);
    }

    private Object backInvokedCallback; // android.window.OnBackInvokedCallback (API 33+ only)

    @androidx.annotation.RequiresApi(33)
    private static final class BackInvokedRegistration {
        static Object register(Activity activity, Runnable action) {
            android.window.OnBackInvokedCallback callback = action::run;
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            return callback;
        }

        static void unregister(Activity activity, Object callback) {
            activity.getOnBackInvokedDispatcher()
                .unregisterOnBackInvokedCallback((android.window.OnBackInvokedCallback) callback);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (android.os.Build.VERSION.SDK_INT >= 33 && backInvokedCallback != null) {
            BackInvokedRegistration.unregister(this, backInvokedCallback);
        }
    }

    private int dp(int value) {
        return TvStyle.dp(this, value);
    }
}
