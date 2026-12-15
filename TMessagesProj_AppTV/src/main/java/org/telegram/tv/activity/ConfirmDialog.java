package org.telegram.tv.activity;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.tv.R;
import org.telegram.tv.ui.Device;
import org.telegram.tv.ui.TvStyle;

/**
 * A question before something that cannot be undone (log out), in the style of the matches
 * screen. The focus starts on "Annulla".
 */
public class ConfirmDialog extends Dialog {

    public ConfirmDialog(Activity activity, String title, String message, String confirmText, Runnable onConfirm) {
        super(activity, android.R.style.Theme_Translucent_NoTitleBar);
        Context ctx = getContext();
        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setWindowAnimations(android.R.style.Animation_Dialog);
        }

        FrameLayout root = new FrameLayout(ctx);
        root.setBackgroundColor(TvStyle.SCRIM);

        boolean tv = Device.isTv(ctx);
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        if (tv) card.setPadding(dp(44), dp(40), dp(44), dp(40)); else card.setPadding(dp(24), dp(28), dp(24), dp(24));
        card.setBackground(TvStyle.rounded(TvStyle.CARD, dp(24), dp(1), TvStyle.CARD_BORDER));
        // On a phone: the screen's width, and the two buttons share it
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
            tv ? dp(620) : ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        if (!tv) cardLp.leftMargin = cardLp.rightMargin = dp(16);
        root.addView(card, cardLp);

        TextView titleView = new TextView(ctx);
        titleView.setText(title);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(tv ? 26f : 22f);
        titleView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        card.addView(titleView);

        TextView messageView = new TextView(ctx);
        messageView.setText(message);
        messageView.setTextColor(TvStyle.TEXT_2);
        messageView.setTextSize(tv ? 17f : 15f);
        messageView.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams messageLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        messageLp.topMargin = dp(12);
        card.addView(messageView, messageLp);

        LinearLayout buttons = new LinearLayout(ctx);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(
            tv ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonsLp.topMargin = dp(tv ? 32 : 24);
        card.addView(buttons, buttonsLp);

        Button cancel = TvStyle.pill(ctx, "Annulla", 0, false);
        cancel.setOnClickListener(v -> dismiss());
        buttons.addView(cancel, tv ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52))
            : new LinearLayout.LayoutParams(0, dp(52), 1f));

        Button confirm = TvStyle.pill(ctx, confirmText, R.drawable.ic_logout, true);
        confirm.setOnClickListener(v -> {
            dismiss();
            onConfirm.run();
        });
        LinearLayout.LayoutParams confirmLp = tv ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52))
            : new LinearLayout.LayoutParams(0, dp(52), 1f);
        confirmLp.leftMargin = dp(tv ? 16 : 12);
        buttons.addView(confirm, confirmLp);

        setContentView(root);
        cancel.requestFocus();
    }

    private int dp(int value) {
        return TvStyle.dp(getContext(), value);
    }
}
