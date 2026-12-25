package org.telegram.tv.activity;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.tv.BuildConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tv.MessageAlerts;
import org.telegram.tv.Problems;
import org.telegram.tv.bot.BotSession;
import org.telegram.tv.bot.MessageParser;
import org.telegram.tv.ui.Device;
import org.telegram.tv.webapp.TvMatchesActivity;
import org.telegram.tv.webapp.TvWebAppActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * Talks to the bot until the matches are unlocked, then opens {@link TvMatchesActivity} and
 * goes away (BACK from the matches leaves the app).
 *
 * {@link BotSession} sends /start and joins, mutes and archives the channels the bot asks for.
 * The bot's verification mini app is opened and closed by itself ({@link TvWebAppActivity} in
 * auto-close mode), then its unlock button ("🔒 SBLOCCA 🔒") is pressed; the bot answers with
 * the events message, whose matches mini app is what the TV shows. The verification is never
 * left to the user: if it keeps failing, a "Riprova" restarts it. If the bot asks for something
 * else, its message and buttons are shown here for the user.
 */
public class TvMainActivity extends Activity
        implements NotificationCenter.NotificationCenterDelegate, BotSession.Listener {

    /** Extra: send /start again, e.g. because the matches mini app said the access expired. */
    public static final String EXTRA_RESTART_BOT = "restart_bot";

    private static final String TAG = "TvMain";
    private static final String BOT_USERNAME = "CherryStreaming_cbot";

    private static final int REQUEST_WEB_APP = 1001;
    /** Times the verification mini app is opened by itself, per session. */
    private static final int MAX_AUTO_VERIFY = 4;
    /** After pressing the unlock button: if the bot hasn't moved on by then, verify again. */
    private static final long UNLOCK_TIMEOUT_MS = 10_000;
    private static final long NO_ANSWER_TIMEOUT_MS = 90_000;
    private static final long POLL_INTERVAL_MS = 3_000;

    private static final int BACKGROUND = 0xFF080B13; // same as the matches screen
    private static final int ACCENT = 0xFFFF4D67;

    private final int account = UserConfig.selectedAccount;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private BotSession session;

    private ProgressBar spinner;
    private TextView statusText;
    private TextView detailText;
    private TextView retryButton;
    private TextView problemsButton;
    private LinearLayout botPanel;
    private TextView botPanelText;
    private LinearLayout botPanelButtons;

    private boolean waitingForBot;
    private Runnable dotsRunnable;
    private final Runnable noAnswerTimeout = this::showNoAnswer;
    private final Runnable pollRunnable = new Runnable() {
        @Override public void run() {
            session.pollForNewMessage();
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    private int autoVerifyCount;
    /** Verification mini app about to open (it waits a moment for newer message versions). */
    private Runnable pendingVerify;
    private final Runnable unlockTimeout = this::onUnlockTimeout;
    private String shownBotMessageKey;
    private MessageObject shownBotMessage;
    private List<MessageParser.BotAction> shownBotActions;
    /** Message whose mini app is open: its unlock button is pressed once the app closes. */
    private MessageObject webAppSourceMessage;
    /** Matches unlocked while a mini app was open: opened as soon as it closes. */
    private MessageParser.BotAction pendingMatches;
    private boolean matchesOpened;

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        MessageAlerts.clear(this, account);

        session = new BotSession(account, BOT_USERNAME, this);
        NotificationCenter.getInstance(account).addObserver(this, NotificationCenter.didReceiveNewMessages);
        NotificationCenter.getInstance(account).addObserver(this, NotificationCenter.replaceMessagesObjects);

        boolean restart = getIntent().getBooleanExtra(EXTRA_RESTART_BOT, false);
        android.util.Log.d(TAG, "onCreate account=" + account + " restartBot=" + restart);
        session.start(restart);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        NotificationCenter.getInstance(account).removeObserver(this, NotificationCenter.didReceiveNewMessages);
        NotificationCenter.getInstance(account).removeObserver(this, NotificationCenter.replaceMessagesObjects);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Without this ConnectionsManager keeps treating the account as backgrounded (set by
        // the previous screen's onPause, or by ours) and BotSession's requests stall silently.
        ConnectionsManager.getInstance(account).setAppPaused(false, false);
        if (waitingForBot) session.pollForNewMessage();
    }

    @Override
    protected void onPause() {
        super.onPause();
        ConnectionsManager.getInstance(account).setAppPaused(true, false);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (BuildConfig.DEBUG && keyCode == KeyEvent.KEYCODE_MENU) {
            // Debug only: send /start again to replay the whole bot flow (verification etc.).
            android.util.Log.d(TAG, "debug: forcing /start");
            autoVerifyCount = 0;
            shownBotMessageKey = null;
            session.forceStart();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ─── UI ───────────────────────────────────────────────────────────────────

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        boolean tv = Device.isTv(this);
        if (tv) {
            root.addView(column, new FrameLayout.LayoutParams(dp(560), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        } else {
            // A phone: the whole width, and the bot's message with its buttons may need scrolling
            ScrollView scroll = new ScrollView(this);
            scroll.setFillViewport(true);
            FrameLayout page = new FrameLayout(this);
            page.setPadding(dp(24), dp(24), dp(24), dp(24));
            page.addView(column, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            scroll.addView(page, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
            root.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        column.addView(spinner, new LinearLayout.LayoutParams(dp(48), dp(48)));

        statusText = new TextView(this);
        statusText.setTextColor(0xFFFFFFFF);
        statusText.setTextSize(22f);
        statusText.setGravity(Gravity.CENTER);
        statusText.setTypeface(null, android.graphics.Typeface.BOLD);
        column.addView(statusText, wrapWidthParams(dp(20)));

        detailText = new TextView(this);
        detailText.setTextColor(0xFFA9B3C7);
        detailText.setTextSize(16f);
        detailText.setGravity(Gravity.CENTER);
        detailText.setLineSpacing(0, 1.3f);
        detailText.setVisibility(View.GONE);
        column.addView(detailText, wrapWidthParams(dp(10)));

        retryButton = makeButton("Riprova");
        retryButton.setVisibility(View.GONE);
        retryButton.setOnClickListener(v -> {
            autoVerifyCount = 0;
            hideBotPanel();
            showProgress("Connessione…", null);
            session.restart();
        });
        LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(dp(240), LinearLayout.LayoutParams.WRAP_CONTENT);
        retryLp.topMargin = dp(24);
        column.addView(retryButton, retryLp);
        problemsButton = makeButton("Info problemi");
        problemsButton.setVisibility(View.GONE);
        problemsButton.setOnClickListener(v -> new ProblemsDialog(this).show());
        LinearLayout.LayoutParams problemsLp = new LinearLayout.LayoutParams(dp(240), LinearLayout.LayoutParams.WRAP_CONTENT);
        problemsLp.topMargin = dp(12);
        column.addView(problemsButton, problemsLp);

        botPanel = new LinearLayout(this);
        botPanel.setOrientation(LinearLayout.VERTICAL);
        botPanel.setVisibility(View.GONE);
        botPanelText = new TextView(this);
        botPanelText.setTextColor(0xFFC8D3DD);
        botPanelText.setTextSize(16f);
        botPanelText.setLineSpacing(0, 1.25f);
        botPanelText.setMaxLines(9);
        botPanelText.setEllipsize(TextUtils.TruncateAt.END);
        botPanel.addView(botPanelText);
        botPanelButtons = new LinearLayout(this);
        botPanelButtons.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        buttonsLp.topMargin = dp(16);
        botPanel.addView(botPanelButtons, buttonsLp);
        LinearLayout.LayoutParams panelLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        panelLp.topMargin = dp(8);
        column.addView(botPanel, panelLp);

        setContentView(root);
        Device.setUpScreen(this, true);
        showProgress("Connessione…", null);
    }

    private LinearLayout.LayoutParams wrapWidthParams(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        return lp;
    }

    private TextView makeButton(String text) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(18f);
        b.setGravity(Gravity.CENTER);
        b.setMaxLines(2);
        b.setPadding(dp(20), dp(12), dp(20), dp(12));
        b.setFocusable(true);
        b.setClickable(true);
        b.setBackground(buttonBackground(false));
        b.setOnFocusChangeListener((v, hasFocus) -> v.setBackground(buttonBackground(hasFocus)));
        return b;
    }

    private GradientDrawable buttonBackground(boolean focused) {
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(dp(12));
        gd.setColor(focused ? ACCENT : 0xFF1A2236);
        if (focused) gd.setStroke(dp(2), 0xFFFFFFFF);
        return gd;
    }

    /** Working: spinner, a status line (animated dots when it ends with "…") and a detail. */
    private void showProgress(String status, String detail) {
        cancelDots();
        spinner.setVisibility(View.VISIBLE);
        showRetry(false);
        botPanel.setVisibility(View.GONE);
        if (status != null && status.endsWith("…")) startDots(status.substring(0, status.length() - 1));
        else statusText.setText(status);
        detailText.setText(detail);
        detailText.setVisibility(TextUtils.isEmpty(detail) ? View.GONE : View.VISIBLE);
    }

    private void showRetry(boolean show) {
        retryButton.setVisibility(show ? View.VISIBLE : View.GONE);
        problemsButton.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void showNoAnswer() {
        if (!waitingForBot || botPanel.getVisibility() == View.VISIBLE) return;
        Problems.add(this, "Il bot non risponde");
        cancelDots();
        spinner.setVisibility(View.GONE);
        statusText.setText("Il bot non risponde");
        detailText.setText("Controlla la connessione e riprova.");
        detailText.setVisibility(View.VISIBLE);
        showRetry(true);
        retryButton.requestFocus();
    }

    private void startDots(String base) {
        final String[] frames = {base, base + ".", base + "..", base + "..."};
        final int[] i = {0};
        dotsRunnable = new Runnable() {
            @Override public void run() {
                statusText.setText(frames[i[0]++ % frames.length]);
                handler.postDelayed(this, 500);
            }
        };
        handler.post(dotsRunnable);
    }

    private void cancelDots() {
        if (dotsRunnable != null) handler.removeCallbacks(dotsRunnable);
        dotsRunnable = null;
    }

    private void startWaiting() {
        waitingForBot = true;
        handler.removeCallbacks(noAnswerTimeout);
        handler.postDelayed(noAnswerTimeout, NO_ANSWER_TIMEOUT_MS);
        handler.removeCallbacks(pollRunnable);
        handler.postDelayed(pollRunnable, 2_000);
    }

    // ─── NotificationCenter: messages from the bot ────────────────────────────

    @Override
    @SuppressWarnings("unchecked")
    public void didReceivedNotification(int id, int acc, Object... args) {
        if ((Long) args[0] != session.getDialogId()) return;
        ArrayList<MessageObject> msgs = (ArrayList<MessageObject>) args[1];
        if (id == NotificationCenter.replaceMessagesObjects) {
            // The bot edited a message (e.g. after "SBLOCCA"): re-read it if it's the one shown.
            for (MessageObject msg : msgs) {
                if (msg.isOut() || msg.messageOwner == null) continue;
                if (shownBotMessage != null && msg.getId() == shownBotMessage.getId()) {
                    session.handleMessage(msg);
                    return;
                }
            }
        } else if (id == NotificationCenter.didReceiveNewMessages) {
            for (MessageObject msg : msgs) {
                if (msg.isOut() || msg.messageOwner == null) continue;
                if (session.handleMessage(msg)) return;
            }
        }
    }

    // ─── BotSession.Listener ──────────────────────────────────────────────────

    @Override
    public void onStatus(String message) {
        android.util.Log.d(TAG, "status: " + message);
        if (botPanel.getVisibility() != View.VISIBLE) showProgress(message, detailText.getText().toString());
    }

    @Override
    public void onWaitingForBot() {
        hideBotPanel();
        showProgress("In attesa del bot…", null);
        startWaiting();
    }

    @Override
    public void onChannelsProcessed() {
        showProgress("In attesa del bot…", "✅ Canali a posto");
        // The bot may have answered while the channels were being joined.
        session.pollForNewMessage();
    }

    @Override
    public void onMatchesReady(MessageObject msg, MessageParser.BotAction miniApp) {
        if (webAppSourceMessage != null) {
            pendingMatches = miniApp; // a mini app is open: when it closes
            return;
        }
        openMatches(miniApp);
    }

    @Override
    public void onBotActions(MessageObject msg, List<MessageParser.BotAction> actions) {
        String key = msg.getId() + ":" + msg.messageOwner.edit_date;
        if (key.equals(shownBotMessageKey)) return; // polling re-delivers the same version
        if (shownBotMessage != null && msg.getId() < shownBotMessage.getId()) {
            // An older version whose channels took longer to check: the newer one counts.
            android.util.Log.d(TAG, "bot actions of an older message (" + key + "): ignored");
            return;
        }
        shownBotMessageKey = key;
        shownBotMessage = msg;
        shownBotActions = actions;
        handler.removeCallbacks(noAnswerTimeout);
        android.util.Log.d(TAG, "bot actions: " + actions.size() + " (msg " + key + ")");
        if (isVerification(msg, actions)) {
            verify();
        } else {
            showBotPanel(msg, actions);
        }
    }

    // ─── Matches ──────────────────────────────────────────────────────────────

    private void openMatches(MessageParser.BotAction app) {
        if (matchesOpened || isFinishing()) return;
        Intent intent;
        if (app.kind == MessageParser.BotAction.Kind.WEB_APP) {
            TLRPC.User bot = session.getBotUser();
            if (bot == null) return;
            intent = TvMatchesActivity.forButton(this, bot.id, app.url, app.text);
        } else {
            intent = TvMatchesActivity.forLink(this, app.botUsername, app.appName, app.startParam, app.text);
        }
        matchesOpened = true;
        android.util.Log.d(TAG, "opening the matches: \"" + app.text + "\" " + app.url);
        startActivity(intent);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    // ─── Verification ─────────────────────────────────────────────────────────

    /**
     * "Access required" message with a mini app (the bot's verification link) and a callback
     * ("🔒 SBLOCCA 🔒"). Handled by itself, never shown to the user: the mini app opens in
     * auto-close mode, and when it closes onActivityResult presses the callback.
     */
    private static boolean isVerification(MessageObject msg, List<MessageParser.BotAction> actions) {
        return MessageParser.isAccessRequiredMessage(msg.messageOwner) && !MessageParser.isEventsMessage(msg.messageOwner)
            && MessageParser.findMiniApp(actions) != null && MessageParser.findRefresh(actions) != null;
    }

    /** A verification message (or a new version of it) arrived. */
    private void verify() {
        if (webAppSourceMessage != null || pendingVerify != null) {
            // The bot sends several versions in a few seconds: the mini app is (about to be)
            // open, and its closing presses the unlock button of the newest one.
            android.util.Log.d(TAG, "new version while verifying: unlocked after the mini app");
            return;
        }
        startVerification();
    }

    /** Opens the verification mini app by itself, at most MAX_AUTO_VERIFY times per session. */
    private void startVerification() {
        handler.removeCallbacks(unlockTimeout);
        if (autoVerifyCount >= MAX_AUTO_VERIFY) {
            showVerificationFailed();
            return;
        }
        autoVerifyCount++;
        android.util.Log.d(TAG, "auto-verify #" + autoVerifyCount);
        showProgress("Verifica in corso…", "Apertura della pagina di verifica del bot");
        pendingVerify = () -> {
            pendingVerify = null;
            if (isFinishing() || webAppSourceMessage != null || shownBotActions == null) return;
            MessageParser.BotAction app = MessageParser.findMiniApp(shownBotActions);
            if (app == null) return;
            android.util.Log.d(TAG, "opening the verification: \"" + app.text + "\"");
            openMiniApp(shownBotMessage, app, true);
        };
        handler.postDelayed(pendingVerify, 800);
    }

    /** Unlock pressed, but the bot neither unlocked nor asked again: verify once more. */
    private void onUnlockTimeout() {
        if (matchesOpened || isFinishing() || webAppSourceMessage != null || pendingVerify != null) return;
        if (shownBotMessage == null || shownBotActions == null
                || !isVerification(shownBotMessage, shownBotActions)) return;
        android.util.Log.d(TAG, "the bot didn't unlock in " + UNLOCK_TIMEOUT_MS / 1000 + " s: verifying again");
        startVerification();
    }

    /** The bot never unlocked: "Riprova" starts over (bot, channels, verification). */
    private void showVerificationFailed() {
        android.util.Log.w(TAG, "auto-verify: the bot didn't unlock after " + autoVerifyCount + " tries");
        Problems.add(this, "Verifica del bot non riuscita");
        cancelDots();
        spinner.setVisibility(View.GONE);
        botPanel.setVisibility(View.GONE);
        statusText.setText("Verifica non riuscita");
        detailText.setText("Il bot non ha sbloccato gli eventi. Riprova tra qualche minuto.");
        detailText.setVisibility(View.VISIBLE);
        showRetry(true);
        retryButton.requestFocus();
    }

    private void openMiniApp(MessageObject msg, MessageParser.BotAction action, boolean autoClose) {
        Intent intent;
        if (action.kind == MessageParser.BotAction.Kind.WEB_APP) {
            TLRPC.User bot = session.getBotUser();
            if (bot == null) { toast("Bot non ancora pronto"); return; }
            intent = TvWebAppActivity.forButton(this, bot.id, action.url, action.text);
        } else {
            intent = TvWebAppActivity.forLink(this, action.botUsername, action.appName,
                action.startParam, action.text);
        }
        if (autoClose) TvWebAppActivity.withAutoClose(intent);
        webAppSourceMessage = msg;
        startActivityForResult(intent, REQUEST_WEB_APP);
        // auto-close: the mini app is covered by a loading screen like this one, so no animation
        if (autoClose) overridePendingTransition(0, 0);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_WEB_APP) return;
        MessageObject source = webAppSourceMessage;
        webAppSourceMessage = null;

        if (pendingMatches != null) {
            openMatches(pendingMatches);
            return;
        }
        // Mini app closed (by itself in auto mode, or with BACK): as the bot asks, check again
        // — press its unlock/refresh button ("🔒 SBLOCCA 🔒") once. On the message shown, also
        // if it isn't the one the mini app came from: the bot can send a new version of its
        // access request while the mini app is open (it does after a repeated /start), and the
        // verification counts for the account, not for the message.
        boolean sameRequest = source != null && shownBotMessage != null
            && (source.getId() == shownBotMessage.getId()
                || MessageParser.isAccessRequiredMessage(shownBotMessage.messageOwner));
        if (sameRequest && shownBotActions != null && MessageParser.findMiniApp(shownBotActions) != null) {
            MessageParser.BotAction refresh = MessageParser.findRefresh(shownBotActions);
            if (refresh != null) {
                android.util.Log.d(TAG, "mini app closed (loaded="
                    + (data != null && data.getBooleanExtra(TvWebAppActivity.RESULT_LOADED, true))
                    + ") → pressing \"" + refresh.text + "\"");
                showProgress("Sblocco in corso…", null);
                pressCallback(shownBotMessage, refresh, false);
                handler.removeCallbacks(unlockTimeout);
                handler.postDelayed(unlockTimeout, UNLOCK_TIMEOUT_MS);
                return;
            }
        }
        session.pollForNewMessage();
    }

    // ─── Bot message panel: the bot's message with its buttons ────────────────

    private void showBotPanel(MessageObject msg, List<MessageParser.BotAction> actions) {
        cancelDots();
        spinner.setVisibility(View.GONE);
        showRetry(false);
        statusText.setText("Il bot chiede:");
        detailText.setVisibility(View.GONE);

        String text = msg.messageOwner.message != null ? msg.messageOwner.message.trim() : "";
        botPanelText.setText(text);
        botPanelText.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        botPanelButtons.removeAllViews();
        View firstFocus = null;
        for (MessageParser.BotAction action : actions) {
            View b = makeActionButton(msg, action);
            botPanelButtons.addView(b);
            if (firstFocus == null && action.kind != MessageParser.BotAction.Kind.URL) firstFocus = b;
        }
        botPanel.setVisibility(View.VISIBLE);
        if (firstFocus != null) firstFocus.requestFocus();
    }

    private void hideBotPanel() {
        botPanel.setVisibility(View.GONE);
        botPanelButtons.removeAllViews();
        shownBotMessageKey = null;
    }

    private View makeActionButton(MessageObject msg, MessageParser.BotAction action) {
        String icon;
        switch (action.kind) {
            case WEB_APP:
            case MINI_APP_LINK: icon = "▶  "; break;
            case CALLBACK:      icon = ""; break;
            default:            icon = "🔗  "; break;
        }
        TextView b = makeButton(icon + action.text);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
        if (action.kind == MessageParser.BotAction.Kind.URL) b.setAlpha(0.6f);
        b.setOnClickListener(v -> onActionClicked(msg, action));
        return b;
    }

    private void onActionClicked(MessageObject msg, MessageParser.BotAction action) {
        android.util.Log.d(TAG, "bot action: " + action.kind + " \"" + action.text + "\" " + action.url);
        switch (action.kind) {
            case WEB_APP:
            case MINI_APP_LINK:
                openMiniApp(msg, action, false);
                break;
            case CALLBACK:
                pressCallback(msg, action, true);
                break;
            default:
                openUrl(action.url);
        }
    }

    /** A link of the bot: in the browser on a phone; a TV has nowhere to open it. */
    private void openUrl(String url) {
        if (!Device.isTv(this) && url != null) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                return;
            } catch (Exception e) {
                android.util.Log.w(TAG, "can't open the link", e);
            }
        }
        toast("Link non apribile su " + Device.thisDevice(this) + ":\n" + url);
    }

    /** @param showAnswer show the bot's answer (only when the user pressed the button) */
    private void pressCallback(MessageObject msg, MessageParser.BotAction action, boolean showAnswer) {
        session.pressCallback(msg, action.data, answer -> {
            if (showAnswer && answer != null && !answer.isEmpty()) toast(answer);
        });
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
