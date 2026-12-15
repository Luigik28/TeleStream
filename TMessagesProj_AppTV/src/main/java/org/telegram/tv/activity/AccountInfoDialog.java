package org.telegram.tv.activity;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.PhoneFormat.PhoneFormat;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.tv.R;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.Vector;
import org.telegram.tv.ui.Device;
import org.telegram.tv.ui.TvStyle;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;

/**
 * The account card of the settings, in the colors of the matches screen: the Telegram profile
 * photo, the name, the phone number and the username. The photo is loaded by the library
 * (ImageLoader, as in the Telegram app), with the initials until it arrives or when the account
 * has none. The profile is read again from Telegram when the card opens, so a photo changed in
 * the meantime shows too.
 */
public class AccountInfoDialog extends Dialog {

    private static final int SCRIM = TvStyle.SCRIM;
    private static final int CARD = TvStyle.CARD;
    private static final int CARD_BORDER = TvStyle.CARD_BORDER;
    private static final int PANEL = TvStyle.PANEL;
    private static final int TILE = TvStyle.TILE;
    private static final int ACCENT = TvStyle.ACCENT;
    private static final int TEXT_2 = TvStyle.TEXT_2;
    private static final int TEXT_3 = TvStyle.TEXT_3;
    private static final int CONNECTED = TvStyle.CONNECTED;
    private static final int CARD_WIDTH_DP = 820;

    private final int account;
    /** A TV: the card is wide, photo on the left. On a phone it is a column (see Device). */
    private final boolean tv;
    private final int photoDp;
    private final AvatarDrawable avatarDrawable = new AvatarDrawable();
    private BackupImageView photoView;
    private TextView nameView;
    private LinearLayout detailRows;

    public AccountInfoDialog(Activity activity, int account, TLRPC.User user) {
        // Full screen and transparent: the card and its scrim are drawn here, not by the theme
        super(activity, android.R.style.Theme_Translucent_NoTitleBar);
        this.account = account;
        this.tv = Device.isTv(activity);
        this.photoDp = tv ? 160 : 112;
        build();
        showUser(user);
        reloadUser();
    }

    private void build() {
        Context ctx = getContext();
        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setWindowAnimations(android.R.style.Animation_Dialog);
        }

        FrameLayout root = new FrameLayout(ctx);
        root.setBackgroundColor(SCRIM);

        // Wide, as the screen: the photo on the left, the rest on the right. A column on a phone.
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(tv ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        card.setGravity(tv ? Gravity.CENTER_VERTICAL : Gravity.CENTER_HORIZONTAL);
        if (tv) card.setPadding(dp(48), dp(40), dp(52), dp(40)); else card.setPadding(dp(24), dp(28), dp(24), dp(24));
        card.setBackground(cardBackground());
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
            tv ? dp(CARD_WIDTH_DP) : ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        if (!tv) cardLp.leftMargin = cardLp.rightMargin = dp(16);
        root.addView(card, cardLp);

        // Photo, in a ring of the accent color
        FrameLayout ring = new FrameLayout(ctx);
        GradientDrawable ringBg = new GradientDrawable();
        ringBg.setShape(GradientDrawable.OVAL);
        ringBg.setStroke(dp(3), ACCENT);
        ring.setBackground(ringBg);
        photoView = new BackupImageView(ctx);
        photoView.setRoundRadius(dp(photoDp / 2));
        photoView.getImageReceiver().setCurrentAccount(account);
        ring.addView(photoView, new FrameLayout.LayoutParams(dp(photoDp), dp(photoDp), Gravity.CENTER));
        card.addView(ring, new LinearLayout.LayoutParams(dp(photoDp + 20), dp(photoDp + 20)));
        avatarDrawable.setTextSize(dp(tv ? 56 : 40));

        LinearLayout column = new LinearLayout(ctx);
        column.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams columnLp;
        if (tv) {
            columnLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            columnLp.leftMargin = dp(44);
        } else {
            column.setGravity(Gravity.CENTER_HORIZONTAL);
            columnLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            columnLp.topMargin = dp(18);
        }
        card.addView(column, columnLp);

        nameView = new TextView(ctx);
        nameView.setTextColor(Color.WHITE);
        nameView.setTextSize(tv ? 30f : 24f);
        if (!tv) nameView.setGravity(Gravity.CENTER);
        nameView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        nameView.setMaxLines(2);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(nameView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // "In uso su questa TV" (or on this phone), with a green dot
        LinearLayout chip = new LinearLayout(ctx);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(14), dp(6), dp(16), dp(6));
        chip.setBackground(TvStyle.rounded(TILE, dp(100), 0, 0));
        View dot = new View(ctx);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(CONNECTED);
        dot.setBackground(dotBg);
        chip.addView(dot, new LinearLayout.LayoutParams(dp(8), dp(8)));
        TextView chipText = new TextView(ctx);
        chipText.setText("In uso su " + Device.thisDevice(ctx));
        chipText.setTextColor(TEXT_2);
        chipText.setTextSize(14f);
        LinearLayout.LayoutParams chipTextLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipTextLp.leftMargin = dp(8);
        chip.addView(chipText, chipTextLp);
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.topMargin = dp(10);
        column.addView(chip, chipLp);

        // Phone and username
        detailRows = new LinearLayout(ctx);
        detailRows.setOrientation(LinearLayout.VERTICAL);
        detailRows.setBackground(TvStyle.rounded(PANEL, dp(16), dp(1), CARD_BORDER));
        LinearLayout.LayoutParams rowsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowsLp.topMargin = dp(24);
        column.addView(detailRows, rowsLp);

        Button close = TvStyle.pill(ctx, "Chiudi", 0, false);
        close.setOnClickListener(v -> dismiss());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
            tv ? dp(180) : ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        closeLp.topMargin = dp(24);
        column.addView(close, closeLp);

        setContentView(root);
        close.requestFocus();
    }

    private void showUser(TLRPC.User user) {
        if (user == null) return;
        String name = ((user.first_name != null ? user.first_name : "") + " "
            + (user.last_name != null ? user.last_name : "")).trim();
        nameView.setText(name.isEmpty() ? "Account Telegram" : name);

        avatarDrawable.setInfo(account, user);
        // The big photo, the small one until it arrives, the initials until then or without a photo
        photoView.setImage(
            ImageLocation.getForUserOrChat(user, ImageLocation.TYPE_BIG), photoDp + "_" + photoDp,
            ImageLocation.getForUserOrChat(user, ImageLocation.TYPE_SMALL), "50_50",
            avatarDrawable, null, null, 0, user);

        detailRows.removeAllViews();
        if (!TextUtils.isEmpty(user.phone)) {
            addRow(R.drawable.ic_account_phone, "Telefono", PhoneFormat.getInstance().format("+" + user.phone));
        }
        String username = UserObject.getPublicUsername(user);
        if (!TextUtils.isEmpty(username)) {
            addRow(R.drawable.ic_account_username, "Nome utente", "@" + username);
        }
        detailRows.setVisibility(detailRows.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private void addRow(int icon, String label, String value) {
        Context ctx = getContext();
        if (detailRows.getChildCount() > 0) {
            View divider = new View(ctx);
            divider.setBackgroundColor(CARD_BORDER);
            LinearLayout.LayoutParams dividerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
            dividerLp.leftMargin = dp(76);
            detailRows.addView(divider, dividerLp);
        }

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(18), dp(12), dp(18), dp(12));

        ImageView iconView = new ImageView(ctx);
        iconView.setImageResource(icon);
        iconView.setImageTintList(ColorStateList.valueOf(TEXT_2));
        iconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iconView.setPadding(dp(10), dp(10), dp(10), dp(10));
        iconView.setBackground(TvStyle.rounded(TILE, dp(12), 0, 0));
        row.addView(iconView, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView labelView = new TextView(ctx);
        labelView.setText(label.toUpperCase());
        labelView.setTextColor(TEXT_3);
        labelView.setTextSize(12f);
        labelView.setLetterSpacing(0.08f);
        labelView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(labelView);
        TextView valueView = new TextView(ctx);
        valueView.setText(value);
        valueView.setTextColor(Color.WHITE);
        valueView.setTextSize(tv ? 20f : 17f);
        valueView.setSingleLine(true);
        valueView.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(valueView);
        LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textsLp.leftMargin = dp(16);
        row.addView(texts, textsLp);

        detailRows.addView(row);
    }

    /** users.getUsers(self): the saved profile may be older than the photo or name on Telegram. */
    private void reloadUser() {
        TLRPC.TL_users_getUsers req = new TLRPC.TL_users_getUsers();
        req.id.add(new TLRPC.TL_inputUserSelf());
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> {
            if (!(response instanceof Vector)) return;
            for (Object object : ((Vector) response).objects) {
                if (object instanceof TLRPC.User) {
                    TLRPC.User user = (TLRPC.User) object;
                    AndroidUtilities.runOnUIThread(() -> {
                        MessagesController.getInstance(account).putUser(user, false);
                        if (isShowing()) showUser(user);
                    });
                    return;
                }
            }
        });
    }

    /** The card, with the red glow of the matches screen behind the photo. */
    private Drawable cardBackground() {
        GradientDrawable base = TvStyle.rounded(CARD, dp(24), dp(1), CARD_BORDER);
        GradientDrawable glow = new GradientDrawable();
        glow.setShape(GradientDrawable.RECTANGLE);
        glow.setCornerRadius(dp(24));
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        if (tv) {
            glow.setGradientCenter((48 + (photoDp + 20) / 2f) / CARD_WIDTH_DP, 0.5f);
            glow.setGradientRadius(dp(300));
        } else {
            glow.setGradientCenter(0.5f, 0.2f); // the photo, at the top of the column
            glow.setGradientRadius(dp(220));
        }
        glow.setColors(new int[]{0x38FF4D67, 0x00FF4D67});
        return new LayerDrawable(new Drawable[]{base, glow});
    }

    private int dp(int value) {
        return (int) (value * getContext().getResources().getDisplayMetrics().density + 0.5f);
    }
}
