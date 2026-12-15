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

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(44), dp(40), dp(44), dp(40));
        card.setBackground(TvStyle.rounded(TvStyle.CARD, dp(24), dp(1), TvStyle.CARD_BORDER));
        root.addView(card, new FrameLayout.LayoutParams(dp(620), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        TextView titleView = new TextView(ctx);
        titleView.setText(title);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(26f);
        titleView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        card.addView(titleView);

        TextView messageView = new TextView(ctx);
        messageView.setText(message);
        messageView.setTextColor(TvStyle.TEXT_2);
        messageView.setTextSize(17f);
        messageView.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams messageLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        messageLp.topMargin = dp(12);
        card.addView(messageView, messageLp);

        LinearLayout buttons = new LinearLayout(ctx);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonsLp.topMargin = dp(32);
        card.addView(buttons, buttonsLp);

        Button cancel = TvStyle.pill(ctx, "Annulla", 0, false);
        cancel.setOnClickListener(v -> dismiss());
        buttons.addView(cancel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52)));

        Button confirm = TvStyle.pill(ctx, confirmText, R.drawable.ic_logout, true);
        confirm.setOnClickListener(v -> {
            dismiss();
            onConfirm.run();
        });
        LinearLayout.LayoutParams confirmLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52));
        confirmLp.leftMargin = dp(16);
        buttons.addView(confirm, confirmLp);

        setContentView(root);
        cancel.requestFocus();
    }

    private int dp(int value) {
        return TvStyle.dp(getContext(), value);
    }
}
