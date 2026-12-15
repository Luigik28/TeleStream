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
    private static final int PHOTO_DP = 160;
    private static final int CARD_WIDTH_DP = 820;

    private final int account;
    private final AvatarDrawable avatarDrawable = new AvatarDrawable();
    private BackupImageView photoView;
    private TextView nameView;
    private LinearLayout detailRows;

    public AccountInfoDialog(Activity activity, int account, TLRPC.User user) {
        // Full screen and transparent: the card and its scrim are drawn here, not by the theme
        super(activity, android.R.style.Theme_Translucent_NoTitleBar);
        this.account = account;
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

        // Wide, as the screen: the photo on the left, the rest on the right
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(48), dp(40), dp(52), dp(40));
        card.setBackground(cardBackground());
        root.addView(card, new FrameLayout.LayoutParams(dp(CARD_WIDTH_DP), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Photo, in a ring of the accent color
        FrameLayout ring = new FrameLayout(ctx);
        GradientDrawable ringBg = new GradientDrawable();
        ringBg.setShape(GradientDrawable.OVAL);
        ringBg.setStroke(dp(3), ACCENT);
        ring.setBackground(ringBg);
        photoView = new BackupImageView(ctx);
        photoView.setRoundRadius(dp(PHOTO_DP / 2));
        photoView.getImageReceiver().setCurrentAccount(account);
        ring.addView(photoView, new FrameLayout.LayoutParams(dp(PHOTO_DP), dp(PHOTO_DP), Gravity.CENTER));
        card.addView(ring, new LinearLayout.LayoutParams(dp(PHOTO_DP + 20), dp(PHOTO_DP + 20)));
        avatarDrawable.setTextSize(dp(56));

        LinearLayout column = new LinearLayout(ctx);
        column.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams columnLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        columnLp.leftMargin = dp(44);
        card.addView(column, columnLp);

        nameView = new TextView(ctx);
        nameView.setTextColor(Color.WHITE);
        nameView.setTextSize(30f);
        nameView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        nameView.setMaxLines(2);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(nameView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // "In uso su questa TV", with a green dot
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
        chipText.setText("In uso su questa TV");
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
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(180), dp(52));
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
            ImageLocation.getForUserOrChat(user, ImageLocation.TYPE_BIG), PHOTO_DP + "_" + PHOTO_DP,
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
        valueView.setTextSize(20f);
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
        glow.setGradientCenter((48 + (PHOTO_DP + 20) / 2f) / CARD_WIDTH_DP, 0.5f);
        glow.setGradientRadius(dp(300));
        glow.setColors(new int[]{0x38FF4D67, 0x00FF4D67});
        return new LayerDrawable(new Drawable[]{base, glow});
    }

    private int dp(int value) {
        return (int) (value * getContext().getResources().getDisplayMetrics().density + 0.5f);
    }
}
