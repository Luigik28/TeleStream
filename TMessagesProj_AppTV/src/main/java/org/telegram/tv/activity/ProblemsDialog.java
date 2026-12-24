package org.telegram.tv.activity;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.webkit.WebViewCompat;

import org.telegram.tv.Problems;
import org.telegram.tv.ui.Device;
import org.telegram.tv.ui.TvStyle;
import org.telegram.tv.update.SilentUpdate;
import org.telegram.tv.update.Updater;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * "Info problemi": version, device and the last problems (see Problems), to take a photo of and
 * send. Nothing about the account: from the settings, and from the bot's screen when it's stuck
 * (without the matches there's no way to the settings).
 */
public class ProblemsDialog extends Dialog {

    private final boolean tv;

    public ProblemsDialog(Activity activity) {
        super(activity, android.R.style.Theme_Translucent_NoTitleBar);
        Context ctx = getContext();
        tv = Device.isTv(ctx);
        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setWindowAnimations(android.R.style.Animation_Dialog);
        }

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        if (tv) card.setPadding(dp(40), dp(28), dp(40), dp(28)); else card.setPadding(dp(24), dp(28), dp(24), dp(24));
        card.setBackground(TvStyle.rounded(TvStyle.CARD, dp(24), dp(1), TvStyle.CARD_BORDER));

        TextView title = text("Info problemi", tv ? 26f : 22f, Color.WHITE);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        card.addView(title);
        card.addView(text("Se qualcosa non va, manda una foto di questa schermata.", 15f, TvStyle.TEXT_2), below(4));

        addRow(card, "TeleStream", Updater.VERSION, 14);
        addRow(card, "Dispositivo", Build.MANUFACTURER + " " + Build.MODEL, 4);
        addRow(card, "Android", Build.VERSION.RELEASE, 4);
        PackageInfo webView = WebViewCompat.getCurrentWebViewPackage(ctx);
        addRow(card, "WebView", webView != null ? webView.versionName : "non trovata", 4);
        addRow(card, "Spazio libero", String.format(Locale.ITALY, "%.1f GB", ctx.getFilesDir().getUsableSpace() / 1e9), 4);
        addRow(card, "Si aggiorna da solo", SilentUpdate.describe(ctx), 4);

        TextView label = text("ULTIMI PROBLEMI", 13f, TvStyle.TEXT_2);
        label.setLetterSpacing(0.14f);
        label.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        card.addView(label, below(16));
        List<Problems.Problem> problems = Problems.list(ctx);
        if (problems.isEmpty()) card.addView(text("Nessuno", 15f, Color.WHITE), below(6));
        SimpleDateFormat when = new SimpleDateFormat("dd/MM HH:mm", Locale.ITALY);
        for (Problems.Problem p : problems) {
            card.addView(text(when.format(new Date(p.at)) + "  " + p.what + (p.times > 1 ? " (" + p.times + " volte)" : ""),
                tv ? 15f : 14f, Color.WHITE), below(6));
        }

        Button close = TvStyle.pill(ctx, "Chiudi", 0, false);
        close.setOnClickListener(v -> dismiss());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
            tv ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        closeLp.topMargin = dp(20);
        card.addView(close, closeLp);

        // Scrolls when it doesn't fit: a phone in landscape
        FrameLayout page = new FrameLayout(ctx);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
            tv ? dp(800) : ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        cardLp.topMargin = cardLp.bottomMargin = dp(16);
        if (!tv) cardLp.leftMargin = cardLp.rightMargin = dp(16);
        page.addView(card, cardLp);
        ScrollView scroll = new ScrollView(ctx);
        scroll.setBackgroundColor(TvStyle.BACKGROUND); // opaque: the account is underneath
        scroll.setFillViewport(true);
        scroll.addView(page, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        close.requestFocus();
    }

    private void addRow(LinearLayout card, String name, String value, int topMargin) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(text(name, tv ? 16f : 14f, TvStyle.TEXT_2),
            new LinearLayout.LayoutParams(dp(tv ? 200 : 140), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(text(value, tv ? 16f : 14f, Color.WHITE),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, below(topMargin));
    }

    private TextView text(String text, float size, int color) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private LinearLayout.LayoutParams below(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMargin);
        return lp;
    }

    private int dp(int value) {
        return TvStyle.dp(getContext(), value);
    }
}
