package org.telegram.tv.update;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.telegram.messenger.tv.R;
import org.telegram.tv.ui.Device;
import org.telegram.tv.ui.TvStyle;

import java.io.File;
import java.util.Locale;

/**
 * A new version on GitHub (see {@link Updater}), in the style of the matches screen: the
 * question, then the download with its bar, then the installation: by itself where Android allows
 * it ({@link SilentUpdate}), otherwise with Android's installer. The focus starts on
 * "Aggiorna". Closing it (BACK, "Più tardi", "Annulla") stops the download.
 */
public class UpdateDialog extends Dialog {

    private final Activity activity;
    private final Updater.Release release;
    private final TextView titleView;
    private final TextView messageView;
    private final ProgressBar bar;
    private final Button secondary;
    private final Button primary;
    private Updater.Download download;

    public UpdateDialog(Activity activity, Updater.Release release) {
        super(activity, android.R.style.Theme_Translucent_NoTitleBar);
        this.activity = activity;
        this.release = release;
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
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
            tv ? dp(620) : ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        if (!tv) cardLp.leftMargin = cardLp.rightMargin = dp(16);
        root.addView(card, cardLp);

        titleView = new TextView(ctx);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(tv ? 26f : 22f);
        titleView.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        card.addView(titleView);

        messageView = new TextView(ctx);
        messageView.setTextColor(TvStyle.TEXT_2);
        messageView.setTextSize(tv ? 17f : 15f);
        messageView.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams messageLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        messageLp.topMargin = dp(12);
        card.addView(messageView, messageLp);

        // The download, as a red bar on a dark track
        bar = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        LayerDrawable track = new LayerDrawable(new Drawable[]{
            TvStyle.rounded(TvStyle.TILE, dp(4), 0, 0),
            new ClipDrawable(TvStyle.rounded(TvStyle.ACCENT, dp(4), 0, 0), Gravity.START, ClipDrawable.HORIZONTAL)});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        bar.setProgressDrawable(track);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        barLp.topMargin = dp(20);
        card.addView(bar, barLp);

        LinearLayout buttons = new LinearLayout(ctx);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(
            tv ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonsLp.topMargin = dp(tv ? 32 : 24);
        card.addView(buttons, buttonsLp);

        secondary = TvStyle.pill(ctx, "", 0, false);
        buttons.addView(secondary, tv ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52))
            : new LinearLayout.LayoutParams(0, dp(52), 1f));

        primary = TvStyle.pill(ctx, "", R.drawable.ic_update, false);
        LinearLayout.LayoutParams primaryLp = tv ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52))
            : new LinearLayout.LayoutParams(0, dp(52), 1f);
        primaryLp.leftMargin = dp(tv ? 16 : 12);
        buttons.addView(primary, primaryLp);

        setContentView(root);
        setOnDismissListener(d -> stopDownload());
        showQuestion();
    }

    private void showQuestion() {
        titleView.setText("Aggiornamento disponibile");
        messageView.setText("È disponibile TeleStream " + release.version
            + (release.prerelease ? " (versione di prova)" : "") + ". Ora hai la " + Updater.VERSION + ".\n\n"
            + "Vuoi scaricarla e installarla? Gli account e le impostazioni restano."
            + (SilentUpdate.possible(getContext()) ? " Alla fine TeleStream si chiude: riaprilo per usarla." : ""));
        bar.setVisibility(View.GONE);
        setButtons("Più tardi", "Aggiorna", this::startDownload);
    }

    private void startDownload() {
        titleView.setText("Download dell'aggiornamento");
        messageView.setText("Avvio del download…");
        bar.setProgress(0);
        bar.setVisibility(View.VISIBLE);
        setButtons("Annulla", null, null);
        download = Updater.download(activity, release, new Updater.DownloadListener() {
            @Override
            public void onProgress(long done, long total) {
                messageView.setText(total > 0 ? megabytes(done) + " di " + megabytes(total) : megabytes(done));
                if (total > 0) bar.setProgress((int) (done * 1000 / total));
            }

            @Override
            public void onDone(File apk) {
                download = null;
                bar.setProgress(1000);
                install(apk);
            }

            @Override
            public void onFailed(String why) {
                download = null;
                titleView.setText("Aggiornamento non riuscito");
                messageView.setText(why);
                bar.setVisibility(View.GONE);
                setButtons("Chiudi", "Riprova", UpdateDialog.this::startDownload);
            }
        });
    }

    /** Without Android's confirmation if it can be done, else through its installer. */
    private void install(File apk) {
        if (!SilentUpdate.possible(getContext())) {
            installWithAndroid(apk);
            return;
        }
        titleView.setText("Installazione");
        messageView.setText("TeleStream si chiude da solo: riaprilo tra circa mezzo minuto.");
        bar.setVisibility(View.GONE);
        setButtons("Chiudi", null, null);
        SilentUpdate.installNow(activity, apk, new SilentUpdate.Listener() {
            @Override
            public void onConfirmationNeeded() {
                titleView.setText("Pronto da installare");
                messageView.setText("Conferma l'aggiornamento nella finestra di Android.");
                setButtons("Chiudi", "Installa", () -> installWithAndroid(apk));
            }

            @Override
            public void onFailed() {
                if (isShowing()) installWithAndroid(apk);
            }
        });
    }

    /** The installer opens over the app; if it's closed without installing, "Installa" opens it again. */
    private void installWithAndroid(File apk) {
        titleView.setText("Pronto da installare");
        bar.setVisibility(View.GONE);
        if (Updater.install(activity, apk)) {
            // The first time Android asks to allow TeleStream (on the Sharp: in a list of all the
            // apps), and coming back from its settings may close the installer: hence "Installa"
            messageView.setText("Conferma l'aggiornamento nella finestra di Android.\n\n"
                + "La prima volta Android chiede il permesso: scegli Impostazioni, attiva TeleStream, "
                + "torna indietro e, se qui c'è ancora questa finestra, premi Installa.");
            setButtons("Chiudi", "Installa", () -> install(apk));
        } else {
            messageView.setText("Non riesco ad aprire l'installazione di Android su " + Device.thisDevice(getContext()) + ".");
            setButtons("Chiudi", null, null);
        }
    }

    /** {@code primaryText} null: only the secondary button, which closes. */
    private void setButtons(String secondaryText, String primaryText, Runnable onPrimary) {
        secondary.setText(secondaryText);
        secondary.setOnClickListener(v -> dismiss());
        if (primaryText != null) {
            primary.setText(primaryText);
            primary.setOnClickListener(v -> onPrimary.run());
            primary.setVisibility(View.VISIBLE);
            primary.requestFocus();
        } else {
            primary.setVisibility(View.GONE);
            secondary.requestFocus();
        }
    }

    private void stopDownload() {
        if (download != null) {
            download.cancel();
            download = null;
        }
    }

    private static String megabytes(long bytes) {
        return String.format(Locale.ITALY, "%.1f MB", bytes / 1048576.0);
    }

    private int dp(int value) {
        return TvStyle.dp(getContext(), value);
    }
}
