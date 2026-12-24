package org.telegram.tv.webapp;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.tv.BuildConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tv.ui.Device;
import org.telegram.ui.web.BotWebViewContainer;

import java.util.Collections;
import java.util.List;

/**
 * Opens a Telegram mini app (bot web app) on the TV.
 *
 * The page runs in Telegram's own {@link BotWebViewContainer} (same bridge, events and
 * initData as the phone client), rendered inside a portrait "virtual phone" and disguised as
 * Telegram for Android on a smartphone ({@link PhoneSpoof}). The remote drives an on-screen
 * pointer ({@link DpadCursor}); the mini app's main/secondary buttons are drawn natively
 * below the page, as on a phone. Subclasses with their own TV interface on top of the page
 * ({@link TvMatchesActivity}) use the whole screen instead ({@link #isTvLayout}).
 *
 * Links the mini app asks to open are not followed: there's nowhere to open them on the TV.
 *
 * On a phone (see {@link Device}) the page is simply full screen and touched: no virtual phone,
 * no disguise (it is a phone), no pointer; links open as in Telegram, after a touch.
 *
 * In auto-close mode (the bot's verification) the page isn't shown: it loads and runs as usual,
 * under a loading screen that looks like {@link org.telegram.tv.activity.TvMainActivity}'s.
 */
public class TvWebAppActivity extends Activity implements BotWebViewContainer.Delegate {

    static final String TAG = "TvWebApp";

    /** Result extra (auto-close mode): true if the page loaded before it was closed. */
    public static final String RESULT_LOADED = "loaded";

    private static final String EXTRA_AUTO_CLOSE = "auto_close";

    /**
     * Auto-close mode, for the bot's verification mini app: what matters is that the page
     * opens and runs for a moment (whatever it shows), so close it once it's loaded.
     */
    private static final long AUTO_MIN_DWELL_MS = 4_000;   // open at least this long after it's ready
    private static final long AUTO_MAX_DWELL_MS = 15_000;  // …and no longer, even if still loading
    private static final long AUTO_GIVE_UP_MS   = 25_000;  // never got ready: close anyway

    private static final String EXTRA_MODE = "mode";
    private static final String EXTRA_BOT_ID = "bot_id";
    private static final String EXTRA_BOT_USERNAME = "bot_username";
    private static final String EXTRA_URL = "url";
    private static final String EXTRA_APP_NAME = "app_name";
    private static final String EXTRA_START_PARAM = "start_param";
    private static final String EXTRA_TITLE = "title";

    private static final int MODE_BUTTON = 0; // inline keyboard web_app button
    private static final int MODE_APP = 1;    // t.me/<bot>/<app>?startapp=...
    private static final int MODE_MAIN = 2;   // t.me/<bot>?startapp=... (bot's main mini app)

    private static final String TV_BRIDGE = "TeleStreamTvBridge";

    // ─── Launchers ────────────────────────────────────────────────────────────

    /** Inline keyboard button of type web_app sent by {@code botId}. */
    public static Intent forButton(Context context, long botId, String url, String title) {
        return buttonIntent(context, TvWebAppActivity.class, botId, url, title);
    }

    static Intent buttonIntent(Context context, Class<? extends TvWebAppActivity> activity,
                               long botId, String url, String title) {
        return new Intent(context, activity)
            .putExtra(EXTRA_MODE, MODE_BUTTON)
            .putExtra(EXTRA_BOT_ID, botId)
            .putExtra(EXTRA_URL, url)
            .putExtra(EXTRA_TITLE, title);
    }

    /**
     * Direct link mini app: t.me/<botUsername>/<appName>?startapp=<startParam>, or the bot's
     * main mini app when {@code appName} is null.
     */
    public static Intent forLink(Context context, String botUsername, @Nullable String appName,
                                 @Nullable String startParam, String title) {
        return linkIntent(context, TvWebAppActivity.class, botUsername, appName, startParam, title);
    }

    static Intent linkIntent(Context context, Class<? extends TvWebAppActivity> activity,
                             String botUsername, @Nullable String appName,
                             @Nullable String startParam, String title) {
        return new Intent(context, activity)
            .putExtra(EXTRA_MODE, appName != null ? MODE_APP : MODE_MAIN)
            .putExtra(EXTRA_BOT_USERNAME, botUsername)
            .putExtra(EXTRA_APP_NAME, appName)
            .putExtra(EXTRA_START_PARAM, startParam)
            .putExtra(EXTRA_TITLE, title);
    }

    /** Opens the mini app, lets it load for a moment, then closes it by itself. */
    public static Intent withAutoClose(Intent intent) {
        return intent.putExtra(EXTRA_AUTO_CLOSE, true);
    }

    // ─── State ────────────────────────────────────────────────────────────────

    private final int account = UserConfig.selectedAccount;
    private final TvDarkTheme theme = new TvDarkTheme();

    private FrameLayout root;
    private View side;
    private boolean fullscreen;
    private LinearLayout phone;
    private BotWebViewContainer container;
    private LinearLayout bottomBar;
    private TextView mainButton;
    private TextView secondaryButton;
    private TextView statusText;
    private DpadCursor cursor;
    private boolean pointerEnabled = true;
    /** Not a TV: the page fills the screen and is touched (see Device). */
    private boolean onPhone;
    private long lastTouchMs;
    /** When a link was last stopped: the library tries twice in a row (an app, then a browser). */
    private long linkStoppedMs;

    private Object backInvokedCallback; // android.window.OnBackInvokedCallback on API 33+
    private int lastViewportHeight;

    private boolean autoClose;
    private TextView coverStatus;
    private Runnable coverDots;
    private long openedAt;
    private long readyAt;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable autoCloseCheck = new Runnable() {
        @Override public void run() { checkAutoClose(); }
    };

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        autoClose = getIntent().getBooleanExtra(EXTRA_AUTO_CLOSE, false);
        openedAt = android.os.SystemClock.elapsedRealtime();
        onPhone = !Device.isTv(this);
        buildUi();

        if (!PhoneSpoof.isWebViewSupported()) {
            android.util.Log.w(TAG, "WebView not supported");
            if (autoClose) { finishAuto(false); return; }
            showStatus("Il WebView di " + Device.thisDevice(this) + " non supporta le mini app di Telegram.\n"
                + "Aggiorna \"Android System WebView\" dal Play Store.");
            return;
        }
        if (BuildConfig.DEBUG) {
            // Lets chrome://inspect (via adb) attach to the mini app's page.
            SharedConfig.debugWebView = true;
        }
        createContainer();
        showStatus(loadingText());
        requestUrl();
        if (autoClose) handler.postDelayed(autoCloseCheck, 500);

        if (Build.VERSION.SDK_INT >= 33) {
            backInvokedCallback = BackInvokedRegistration.register(this, this::handleBack);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ConnectionsManager.getInstance(account).setAppPaused(false, false);
        if (container != null && container.getWebView() != null) container.getWebView().onResume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        ConnectionsManager.getInstance(account).setAppPaused(true, false);
        if (container != null && container.getWebView() != null) container.getWebView().onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(autoCloseCheck);
        if (coverDots != null) handler.removeCallbacks(coverDots);
        if (Build.VERSION.SDK_INT >= 33 && backInvokedCallback != null) {
            BackInvokedRegistration.unregister(this, backInvokedCallback);
        }
        if (container != null) {
            container.setDelegate(null);
            container.destroyWebView();
        }
    }

    // ─── UI ───────────────────────────────────────────────────────────────────

    /** Behind the page in the TV layout: the same color as the TV interfaces. */
    static final int TV_BACKGROUND = 0xFF080B13;

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(isTvLayout() ? TV_BACKGROUND : 0xFF06090D);

        // Left: title + remote control hints.
        LinearLayout side = new LinearLayout(this);
        this.side = side;
        side.setOrientation(LinearLayout.VERTICAL);
        side.setPadding(dp(40), 0, dp(16), 0);
        TextView title = new TextView(this);
        String t = getIntent().getStringExtra(EXTRA_TITLE);
        title.setText(TextUtils.isEmpty(t) ? "Mini app" : t);
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(22f);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        side.addView(title);
        TextView hints = new TextView(this);
        hints.setText(sideHints());
        hints.setTextColor(0xFF8FA6B8);
        hints.setTextSize(15f);
        hints.setLineSpacing(0, 1.4f);
        hints.setPadding(0, dp(16), 0, 0);
        side.addView(hints);
        root.addView(side, new FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.START | Gravity.CENTER_VERTICAL));

        // Center: the virtual phone (or the whole screen, for pages with their own TV interface
        // and on a phone).
        boolean tv = fullLayout();
        if (tv) side.setVisibility(View.GONE);
        phone = new LinearLayout(this);
        phone.setOrientation(LinearLayout.VERTICAL);
        phone.setBackgroundColor(tv ? TV_BACKGROUND : TvDarkTheme.BACKGROUND);
        root.addView(phone, new FrameLayout.LayoutParams(
            tv ? ViewGroup.LayoutParams.MATCH_PARENT : dp(PhoneSpoof.PHONE_WIDTH_DP),
            tv ? ViewGroup.LayoutParams.MATCH_PARENT : dp(PhoneSpoof.PHONE_HEIGHT_DP), Gravity.CENTER));

        statusText = new TextView(this);
        statusText.setTextColor(0xFFC8D3DD);
        statusText.setTextSize(16f);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(dp(24), 0, dp(24), 0);
        root.addView(statusText, new FrameLayout.LayoutParams(
            tv ? ViewGroup.LayoutParams.MATCH_PARENT : dp(PhoneSpoof.PHONE_WIDTH_DP),
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        cursor = new DpadCursor(this, root);
        root.addView(cursor, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (autoClose) {
            addVerificationCover();
            setPointerEnabled(false); // nothing to touch: the page works by itself
        }

        setContentView(root);
        // On a phone: the matches turn with the phone (the video in landscape), the rest in portrait
        Device.setUpScreen(this, !isTvLayout());

        // Scale the phone to fit the TV's height and keep the pointer inside it.
        root.addOnLayoutChangeListener((v, l, top, r, b, ol, ot, or, ob) -> fitPhone());
    }

    /**
     * Auto-close mode: a loading screen over the page, as on the connection screen. The page
     * stays visible to Android and to itself (an invisible WebView may stop drawing, and the
     * page can tell): it's only covered, so it loads and runs as it would on a phone.
     */
    private void addVerificationCover() {
        FrameLayout cover = new FrameLayout(this);
        cover.setBackgroundColor(TV_BACKGROUND);
        cover.setClickable(true);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        if (onPhone) column.setPadding(dp(24), 0, dp(24), 0);
        cover.addView(column, new FrameLayout.LayoutParams(onPhone ? ViewGroup.LayoutParams.MATCH_PARENT : dp(560),
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        android.widget.ProgressBar spinner = new android.widget.ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        column.addView(spinner, new LinearLayout.LayoutParams(dp(48), dp(48)));

        coverStatus = new TextView(this);
        coverStatus.setTextColor(0xFFFFFFFF);
        coverStatus.setTextSize(22f);
        coverStatus.setGravity(Gravity.CENTER);
        coverStatus.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(20);
        column.addView(coverStatus, statusLp);

        TextView detail = new TextView(this);
        detail.setText("Il bot sta controllando l'accesso, ci vuole qualche secondo");
        detail.setTextColor(0xFFA9B3C7);
        detail.setTextSize(16f);
        detail.setGravity(Gravity.CENTER);
        detail.setLineSpacing(0, 1.3f);
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detailLp.topMargin = dp(10);
        column.addView(detail, detailLp);

        root.addView(cover, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final String base = "Verifica in corso";
        final String[] frames = {base, base + ".", base + "..", base + "..."};
        final int[] i = {0};
        coverDots = new Runnable() {
            @Override public void run() {
                coverStatus.setText(frames[i[0]++ % frames.length]);
                handler.postDelayed(this, 500);
            }
        };
        handler.post(coverDots);
    }

    /** The connection screen's accent ({@link org.telegram.tv.activity.TvMainActivity}). */
    private static final int ACCENT = 0xFFFF4D67;

    /**
     * True for pages that draw their own full-screen TV interface (see {@link TvMatchesActivity}):
     * no virtual phone, the page fills the TV.
     */
    protected boolean isTvLayout() {
        return false;
    }

    /** The page fills the screen: its own TV interface, or a phone. */
    private boolean fullLayout() {
        return isTvLayout() || onPhone;
    }

    /** Not a TV: touched, full screen (see Device). */
    protected boolean isPhone() {
        return onPhone;
    }

    /** Shown while the mini app is being opened. */
    protected String loadingText() {
        return "Apertura mini app…";
    }

    /** Text under the title, left of the phone. */
    protected String sideHints() {
        return getIntent().getBooleanExtra(EXTRA_AUTO_CLOSE, false)
            ? "Verifica automatica in corso…\nsi chiude da sola appena caricata.\n\nBACK  chiudi subito"
            : "▲▼◀▶  muovi il puntatore\nOK  tocca\nCH+ / CH−  scorri\nBACK  indietro / chiudi";
    }

    private void fitPhone() {
        if (fullscreen || fullLayout()) {
            phone.setScaleX(1f);
            phone.setScaleY(1f);
            cursor.setBounds(new Rect(0, 0, root.getWidth(), root.getHeight()));
            return;
        }
        int availH = root.getHeight() - dp(24);
        if (availH <= 0 || phone.getHeight() <= 0) return;
        float scale = Math.min(1f, availH / (float) phone.getHeight());
        phone.setPivotX(phone.getWidth() / 2f);
        phone.setPivotY(phone.getHeight() / 2f);
        phone.setScaleX(scale);
        phone.setScaleY(scale);
        statusText.setScaleX(scale);
        statusText.setScaleY(scale);

        float w = phone.getWidth() * scale, h = phone.getHeight() * scale;
        float cx = phone.getLeft() + phone.getWidth() / 2f, cy = phone.getTop() + phone.getHeight() / 2f;
        cursor.setBounds(new Rect((int) (cx - w / 2), (int) (cy - h / 2), (int) (cx + w / 2), (int) (cy + h / 2)));
    }

    private void createContainer() {
        container = new BotWebViewContainer(this, theme, TvDarkTheme.BACKGROUND, true) {
            @Override
            public void onWebViewCreated(MyWebView webView) {
                super.onWebViewCreated(webView);
                // Crisp rendering when the phone is scaled down (a hardware layer would be
                // rasterized at full size, then filtered).
                webView.setLayerType(View.LAYER_TYPE_NONE, null);
                PhoneSpoof.useTelegramVersion(webView);
                if (!onPhone) PhoneSpoof.apply(webView); // on a phone the page sees a phone already
                installTvBridge(webView);
                configureWebView(webView);
            }
        };
        container.setDelegate(this);
        phone.addView(container, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(12), dp(8), dp(12), dp(12));
        bottomBar.setBackgroundColor(TvDarkTheme.BACKGROUND);
        bottomBar.setVisibility(View.GONE);
        secondaryButton = makeBottomButton(v -> container.onSecondaryButtonPressed());
        mainButton = makeBottomButton(v -> container.onMainButtonPressed());
        bottomBar.addView(secondaryButton);
        bottomBar.addView(mainButton);
        phone.addView(bottomBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        container.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> reportViewport());
    }

    /** Subclasses add their own scripts here (after the phone disguise and the TV bridge). */
    protected void configureWebView(WebView webView) {}

    @Nullable
    protected WebView getWebView() {
        return container != null ? container.getWebView() : null;
    }

    protected void runJs(String script, @Nullable ValueCallback<String> callback) {
        WebView webView = getWebView();
        if (webView != null) webView.evaluateJavascript(script, callback);
        else if (callback != null) callback.onReceiveValue(null);
    }

    /** The remote-driven pointer: off while the page itself handles the remote. */
    protected void setPointerEnabled(boolean enabled) {
        pointerEnabled = enabled && !onPhone; // a phone is touched
        if (cursor == null) return;
        cursor.animate().cancel();
        cursor.setAlpha(1f);
        cursor.setVisibility(pointerEnabled ? View.VISIBLE : View.GONE);
    }

    private TextView makeBottomButton(View.OnClickListener onClick) {
        TextView b = new TextView(this);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(15f);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        b.setVisibility(View.GONE);
        b.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private void setupBottomButton(TextView b, boolean visible, boolean active, String text,
                                   int color, int textColor, boolean progress) {
        b.setVisibility(visible ? View.VISIBLE : View.GONE);
        b.setText(progress ? "…" : text);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(color != 0 ? color : 0xFF5288C1);
        b.setBackground(bg);
        b.setTextColor(textColor != 0 ? textColor : Color.WHITE);
        b.setAlpha(active ? 1f : 0.5f);
        b.setEnabled(active);
        bottomBar.setVisibility(mainButton.getVisibility() == View.VISIBLE
            || secondaryButton.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
    }

    private void showStatus(String text) {
        statusText.setVisibility(text == null ? View.GONE : View.VISIBLE);
        statusText.setText(text);
    }

    /** The container only reports viewport changes inside Telegram's swipe sheet: do it here. */
    private void reportViewport() {
        if (container == null || container.getHeight() <= 0) return;
        int h = container.getHeight();
        if (h == lastViewportHeight) return;
        lastViewportHeight = h;
        try {
            JSONObject data = new JSONObject();
            data.put("height", h / getResources().getDisplayMetrics().density);
            data.put("is_state_stable", true);
            data.put("is_expanded", true);
            container.notifyEvent("viewport_changed", data);
        } catch (Exception ignore) {}
    }

    // ─── Remote control ───────────────────────────────────────────────────────

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK) {
            if (onRemoteKey(event)) return true;
            if (pointerEnabled && cursor != null && cursor.onKey(event)) return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** Remote keys (except BACK, see {@link #handleBack}) before the pointer gets them. */
    protected boolean onRemoteKey(KeyEvent event) {
        return false;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) lastTouchMs = android.os.SystemClock.elapsedRealtime();
        return super.dispatchTouchEvent(event);
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    protected void handleBack() {
        if (fullscreen && !fullLayout()) {
            setFullscreen(false);
            try {
                container.notifyEvent("fullscreen_changed", new JSONObject().put("is_fullscreen", false));
            } catch (Exception ignore) {}
            return;
        }
        if (container != null && container.onBackPressed()) return; // mini app's own back button
        finish();
    }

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

    // ─── Opening the mini app ─────────────────────────────────────────────────

    private void requestUrl() {
        int mode = getIntent().getIntExtra(EXTRA_MODE, MODE_BUTTON);
        if (mode == MODE_BUTTON) {
            long botId = getIntent().getLongExtra(EXTRA_BOT_ID, 0);
            TLRPC.User bot = MessagesController.getInstance(account).getUser(botId);
            if (bot == null) { fail("Bot sconosciuto"); return; }
            requestButtonWebView(bot, getIntent().getStringExtra(EXTRA_URL));
        } else {
            resolveBot(getIntent().getStringExtra(EXTRA_BOT_USERNAME), bot -> {
                if (mode == MODE_APP) requestAppWebView(bot);
                else requestMainWebView(bot);
            });
        }
    }

    private void resolveBot(String username, Callback<TLRPC.User> onResolved) {
        TLRPC.User cached = MessagesController.getInstance(account).getUser(username);
        if (cached != null) { onResolved.run(cached); return; }
        TLRPC.TL_contacts_resolveUsername req = new TLRPC.TL_contacts_resolveUsername();
        req.username = username;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (!(response instanceof TLRPC.TL_contacts_resolvedPeer)) {
                    fail("Bot @" + username + " non trovato"); return;
                }
                TLRPC.TL_contacts_resolvedPeer resolved = (TLRPC.TL_contacts_resolvedPeer) response;
                MessagesController.getInstance(account).putUsers(resolved.users, false);
                MessagesController.getInstance(account).putChats(resolved.chats, false);
                TLRPC.User bot = null;
                for (TLRPC.User u : resolved.users) {
                    if (resolved.peer != null && u.id == resolved.peer.user_id) bot = u;
                }
                if (bot == null) { fail("@" + username + " non è un bot"); return; }
                onResolved.run(bot);
            }));
    }

    private TLRPC.TL_dataJSON themeParams() {
        JSONObject json = org.telegram.ui.bots.BotWebViewSheet.makeThemeParams(theme);
        if (json == null) return null;
        TLRPC.TL_dataJSON data = new TLRPC.TL_dataJSON();
        data.data = json.toString();
        return data;
    }

    private void requestButtonWebView(TLRPC.User bot, String url) {
        TLRPC.TL_messages_requestWebView req = new TLRPC.TL_messages_requestWebView();
        req.peer = MessagesController.getInputPeer(bot);
        req.bot = MessagesController.getInstance(account).getInputUser(bot);
        req.platform = "android";
        if (url != null) { req.url = url; req.flags |= 2; }
        TLRPC.TL_dataJSON tp = themeParams();
        if (tp != null) { req.theme_params = tp; req.flags |= 4; }
        send(req, bot);
    }

    private void requestMainWebView(TLRPC.User bot) {
        TLRPC.TL_messages_requestMainWebView req = new TLRPC.TL_messages_requestMainWebView();
        req.peer = MessagesController.getInputPeer(bot);
        req.bot = MessagesController.getInstance(account).getInputUser(bot);
        req.platform = "android";
        String startParam = getIntent().getStringExtra(EXTRA_START_PARAM);
        if (!TextUtils.isEmpty(startParam)) { req.start_param = startParam; req.flags |= 2; }
        TLRPC.TL_dataJSON tp = themeParams();
        if (tp != null) { req.theme_params = tp; req.flags |= 1; }
        send(req, bot);
    }

    private void requestAppWebView(TLRPC.User bot) {
        TLRPC.TL_messages_getBotApp getApp = new TLRPC.TL_messages_getBotApp();
        TLRPC.TL_inputBotAppShortName shortName = new TLRPC.TL_inputBotAppShortName();
        shortName.bot_id = MessagesController.getInstance(account).getInputUser(bot);
        shortName.short_name = getIntent().getStringExtra(EXTRA_APP_NAME);
        getApp.app = shortName;
        ConnectionsManager.getInstance(account).sendRequest(getApp, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (!(response instanceof TLRPC.TL_messages_botApp)) {
                    fail("Mini app non trovata" + (error != null ? ": " + error.text : "")); return;
                }
                TLRPC.BotApp app = ((TLRPC.TL_messages_botApp) response).app;
                TLRPC.TL_messages_requestAppWebView req = new TLRPC.TL_messages_requestAppWebView();
                TLRPC.TL_inputBotAppID appId = new TLRPC.TL_inputBotAppID();
                appId.id = app.id;
                appId.access_hash = app.access_hash;
                req.app = appId;
                req.peer = MessagesController.getInputPeer(bot);
                req.platform = "android";
                String startParam = getIntent().getStringExtra(EXTRA_START_PARAM);
                if (!TextUtils.isEmpty(startParam)) { req.start_param = startParam; req.flags |= 2; }
                TLRPC.TL_dataJSON tp = themeParams();
                if (tp != null) { req.theme_params = tp; req.flags |= 4; }
                send(req, bot);
            }));
    }

    private void send(TLObject req, TLRPC.User bot) {
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (isFinishing() || container == null) return;
                if (!(response instanceof TLRPC.TL_webViewResultUrl)) {
                    fail("Impossibile aprire la mini app" + (error != null ? ": " + error.text : ""));
                    return;
                }
                TLRPC.TL_webViewResultUrl result = (TLRPC.TL_webViewResultUrl) response;
                android.util.Log.d(TAG, "web view url: " + stripFragment(result.url)
                    + " same_origin=" + result.same_origin + " fullscreen=" + result.fullscreen);
                container.setBotUser(bot);
                container.loadUrl(account, result.url, result.same_origin);
            }), ConnectionsManager.RequestFlagInvokeAfter | ConnectionsManager.RequestFlagFailOnServerErrors);
    }

    /** The fragment carries the signed initData: never log it. */
    private static String stripFragment(String url) {
        if (url == null) return null;
        int i = url.indexOf('#');
        return i >= 0 ? url.substring(0, i) : url;
    }

    private void fail(String message) {
        android.util.Log.w(TAG, message);
        if (autoClose) { finishAuto(false); return; } // under the cover nobody would see it
        showStatus("❌ " + message + (onPhone ? "\n\nTorna indietro per chiudere" : "\n\nPremi BACK per tornare indietro"));
    }

    // ─── Auto-close ───────────────────────────────────────────────────────────

    /**
     * Content-agnostic: the page may change at any time (redirects, different HTML). Once it
     * has reported ready (web_app_ready or end of load), keep it open for a minimum time and
     * until whatever it's loading at that moment has finished, within a maximum.
     */
    private void checkAutoClose() {
        if (isFinishing()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        WebView webView = container != null ? container.getWebView() : null;
        int progress = webView != null ? webView.getProgress() : 0;
        if (readyAt > 0) {
            long sinceReady = now - readyAt;
            if (sinceReady >= AUTO_MIN_DWELL_MS && progress >= 100 || sinceReady >= AUTO_MAX_DWELL_MS) {
                android.util.Log.d(TAG, "auto-close: loaded, " + sinceReady + " ms after ready (progress "
                    + progress + ", url " + (webView != null ? stripFragment(webView.getUrl()) : null) + ")");
                finishAuto(true);
                return;
            }
        } else if (now - openedAt >= AUTO_GIVE_UP_MS) {
            android.util.Log.w(TAG, "auto-close: never got ready, giving up");
            finishAuto(false);
            return;
        }
        handler.postDelayed(autoCloseCheck, 500);
    }

    private void finishAuto(boolean loaded) {
        if (isFinishing()) return;
        setResult(RESULT_OK, new Intent().putExtra(RESULT_LOADED, loaded));
        finish();
    }

    @Override
    public void finish() {
        super.finish();
        // auto-close: back to the connection screen, which looks the same, without animation
        if (autoClose) overridePendingTransition(0, 0);
    }

    // ─── Links opened by the mini app ─────────────────────────────────────────

    /**
     * Telegram's bridge would send these links to LaunchActivity, which this TV app doesn't
     * have. A document-start script (registered after Telegram's own bridge shim, so it runs
     * after it) wraps TelegramWebviewProxy.postEvent: link events come here instead, every
     * other event goes on to Telegram's handler and is only logged.
     */
    private void installTvBridge(WebView webView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
                || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return;
        }
        WebViewCompat.addWebMessageListener(webView, TV_BRIDGE, Collections.singleton("*"),
            (view, message, sourceOrigin, isMainFrame, replyProxy) -> {
                try {
                    JSONObject json = new JSONObject(message.getData());
                    onBridgeEvent(json.optString("eventType"), json.optString("eventData", null),
                        json.optBoolean("intercepted"));
                } catch (Exception e) {
                    android.util.Log.w(TAG, "bridge message", e);
                }
            });
        WebViewCompat.addDocumentStartJavaScript(webView, "(function(){"
            + "var p=window.TelegramWebviewProxy;if(!p||!p.postEvent)return;"
            + "var orig=p.postEvent,b=window." + TV_BRIDGE + ";"
            + "p.postEvent=function(t,d){"
            + "var link=(t==='web_app_open_tg_link'||t==='web_app_open_link');"
            + "try{b.postMessage(JSON.stringify({eventType:t,eventData:d,intercepted:link}));}catch(e){link=false;}"
            + "if(!link)return orig.apply(this,arguments);};"
            + "})();", Collections.singleton("*"));
    }

    private void onBridgeEvent(String type, String data, boolean intercepted) {
        android.util.Log.d(TAG, "event " + type + (data != null && data.length() < 300 ? " " + data : ""));
        if (type != null && type.startsWith("tv_")) {
            onTvEvent(type, data);
            return;
        }
        if (!intercepted) return;
        String link = null;
        try {
            JSONObject json = new JSONObject(data);
            if ("web_app_open_tg_link".equals(type)) {
                String path = json.optString("path_full");
                link = "https://t.me" + (path.startsWith("/") ? "" : "/") + path;
            } else {
                link = json.optString("url");
            }
        } catch (Exception ignore) {}
        if (link == null || autoClose) return;
        if (mayOpenLinks()) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
                return;
            } catch (Exception e) {
                android.util.Log.w(TAG, "can't open the link", e);
            }
        }
        Toast.makeText(this, "Link non apribile su " + Device.thisDevice(this) + ":\n" + link, Toast.LENGTH_LONG).show();
    }

    /**
     * Only on a phone, outside the verification, and as in Telegram only right after a touch: a
     * page can't open links by itself.
     */
    private boolean mayOpenLinks() {
        return onPhone && !autoClose && android.os.SystemClock.elapsedRealtime() - lastTouchMs < 10_000;
    }

    /**
     * The library's container opens some links past the bridge, with an Intent of its own
     * (Browser.openUrl): the pages a mini app opens in a new window (window.open, target=_blank),
     * and tel: links. The verification page does it with its ad, and the TV asked "Apri con"
     * over the verification. Those links are stopped here, as the others: only the app's own
     * screens open from this activity.
     */
    @Override
    public void startActivity(Intent intent, @Nullable Bundle options) {
        android.content.ComponentName component = intent.getComponent();
        boolean ours = component != null && getPackageName().equals(component.getPackageName());
        if (!ours && !mayOpenLinks()) {
            Uri data = intent.getData();
            String where = data == null ? intent.getAction() : data.getScheme() + "://" + data.getHost();
            android.util.Log.w(TAG, "external link not opened: " + where); // the host only: no paths or tokens in the log
            long now = android.os.SystemClock.elapsedRealtime();
            boolean again = now - linkStoppedMs < 2_000;
            linkStoppedMs = now;
            if (!autoClose && !again && data != null && data.getHost() != null) {
                Toast.makeText(this, "Link non apribile su " + Device.thisDevice(this) + ":\n" + data.getHost(),
                    Toast.LENGTH_LONG).show();
            }
            return;
        }
        super.startActivity(intent, options);
    }

    /** Messages from scripts added by subclasses ("tv_" events sent through the TV bridge). */
    protected void onTvEvent(String type, @Nullable String data) {}

    // ─── BotWebViewContainer.Delegate ─────────────────────────────────────────

    @Override
    public void onCloseRequested(@Nullable Runnable callback) {
        finish();
        if (callback != null) callback.run();
    }

    @Override
    public void onWebAppSetupClosingBehavior(boolean needConfirmation) {}

    @Override
    public void onWebAppSwipingBehavior(boolean allowSwiping) {}

    @Override
    public void onWebAppSetActionBarColor(int colorKey, int color, boolean isOverrideColor) {}

    @Override
    public void onWebAppSetBackgroundColor(int color) {
        if (isTvLayout()) return; // the page is under our own TV interface
        phone.setBackgroundColor(color | 0xFF000000);
        bottomBar.setBackgroundColor(color | 0xFF000000);
    }

    @Override
    public void onWebAppSetNavigationBarColor(int color) {
        bottomBar.setBackgroundColor(color | 0xFF000000);
    }

    @Override
    public void onWebAppExpand() {}

    @Override
    public void onWebAppSwitchInlineQuery(TLRPC.User botUser, String query, List<String> chatTypes) {}

    @Override
    public void onWebAppOpenInvoice(TLRPC.InputInvoice inputInvoice, String slug, TLObject response) {
        Toast.makeText(this, "Pagamenti non supportati su " + Device.thisDevice(this), Toast.LENGTH_LONG).show();
    }

    @Override
    public void onSetupMainButton(boolean isVisible, boolean isActive, String text, long emojiId,
                                  int color, int textColor, boolean isProgressVisible, boolean hasShineEffect) {
        setupBottomButton(mainButton, isVisible, isActive, text, color, textColor, isProgressVisible);
    }

    @Override
    public void onSetupSecondaryButton(boolean isVisible, boolean isActive, String text, long emojiId,
                                       int color, int textColor, boolean isProgressVisible,
                                       boolean hasShineEffect, String position) {
        setupBottomButton(secondaryButton, isVisible, isActive, text, color, textColor, isProgressVisible);
    }

    @Override
    public void onSetBackButtonVisible(boolean visible) {}

    @Override
    public void onSetSettingsButtonVisible(boolean visible) {}

    @Override
    public void onWebAppReady() {
        if (readyAt == 0) {
            readyAt = android.os.SystemClock.elapsedRealtime();
            android.util.Log.d(TAG, "ready after " + (readyAt - openedAt) + " ms");
        }
        showStatus(null);
        lastViewportHeight = 0;
        reportViewport();
    }

    /**
     * Telegram.WebApp.requestFullscreen() (the matches mini app's video button): the page takes
     * the whole TV, in landscape and unscaled. Returning null reports success to the page.
     */
    @Override
    public String onFullscreenRequested(boolean fullscreen, boolean blur) {
        android.util.Log.d(TAG, "fullscreen " + fullscreen);
        setFullscreen(fullscreen);
        return null;
    }

    private void setFullscreen(boolean fs) {
        if (fullscreen == fs) return;
        fullscreen = fs;
        if (fullLayout()) return; // already full screen
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) phone.getLayoutParams();
        lp.width = fs ? ViewGroup.LayoutParams.MATCH_PARENT : dp(PhoneSpoof.PHONE_WIDTH_DP);
        lp.height = fs ? ViewGroup.LayoutParams.MATCH_PARENT : dp(PhoneSpoof.PHONE_HEIGHT_DP);
        phone.setLayoutParams(lp); // fitPhone() runs again on the next layout of root
        side.setVisibility(fs ? View.GONE : View.VISIBLE);
    }

    @Override
    public String getWebAppName() {
        return getIntent().getStringExtra(EXTRA_TITLE);
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private interface Callback<T> { void run(T value); }

    protected int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
