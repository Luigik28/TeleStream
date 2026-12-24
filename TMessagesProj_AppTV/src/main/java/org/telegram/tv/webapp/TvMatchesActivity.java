package org.telegram.tv.webapp;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.tv.R;
import org.telegram.tv.activity.TvMainActivity;
import org.telegram.tv.activity.TvSettingsActivity;
import org.telegram.tv.ui.Device;
import org.telegram.tv.ui.MatchInfoLoader;
import org.telegram.tv.ui.TeamLogoLoader;
import org.telegram.tv.Preferences;
import org.telegram.tv.Problems;
import org.telegram.tv.update.SilentUpdate;
import org.telegram.tv.update.UpdateDialog;
import org.telegram.tv.update.Updater;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/**
 * The app's main screen: the bot's matches mini app ("📺 WEB APP":
 * t.me/CherryStreaming_cbot/webapp_demo?startapp=…), opened by {@link TvMainActivity} once
 * the bot has unlocked it.
 *
 * The page fills the TV, and a script of ours (assets/webapp/matches_tv.js) draws a
 * remote-friendly interface on top of it: a grid of the events, a refresh button, and
 * full-screen playback with channel-style switching between live events. The remote's keys go
 * to that script; when it steps aside ("pointer" mode: the original page, or a page it doesn't
 * understand) they drive the pointer instead.
 *
 * On a phone the same interface is touched (the script's touch mode): the list turns with the
 * phone, the video plays in landscape and full screen, and BACK still goes to the script.
 */
public class TvMatchesActivity extends TvWebAppActivity {

    private static final String TV_UI_SCRIPT = "webapp/matches_tv.js";

    /** The script's interface is showing and takes the remote's keys. */
    private boolean tvKeys;
    /** The script is running on the current page (it may be in pointer mode). */
    private boolean tvUiSeen;
    private TeamLogoLoader logos;
    private MatchInfoLoader matchInfo;
    /** On a phone: the video is on screen (landscape, no system bars, screen kept on). */
    private boolean phonePlayer;
    /** The script's last state (boot, list, starting, player, error). */
    private String scriptState = "";
    private boolean updateCheckStarted;
    /** A new version found while a match was playing: offered when the list is back. */
    private Updater.Release pendingUpdate;
    private boolean decoderCheckRunning;

    public static Intent forLink(Context context, String botUsername, @Nullable String appName,
                                 @Nullable String startParam, String title) {
        return linkIntent(context, TvMatchesActivity.class, botUsername, appName, startParam, title);
    }

    public static Intent forButton(Context context, long botId, String url, String title) {
        return buttonIntent(context, TvMatchesActivity.class, botId, url, title);
    }

    /** If the script never shows up (page not loaded, WebView too old…), the pointer drives the page. */
    private static final long POINTER_FALLBACK_MS = 15_000;
    private final Runnable pointerFallback = () -> {
        if (!tvUiSeen) {
            Problems.add(this, "La schermata degli eventi non è partita");
            setPointerEnabled(true);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setPointerEnabled(false); // the script's interface takes the remote
        getWindow().getDecorView().postDelayed(pointerFallback, POINTER_FALLBACK_MS);
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyHideScores(); // maybe just changed in the settings
    }

    private void applyHideScores() {
        runJs("window.__tvHideScores&&__tvHideScores(" + Preferences.hideScores(this) + ")", null);
    }

    @Override
    protected boolean isTvLayout() {
        return true;
    }

    @Override
    protected String loadingText() {
        return "Caricamento eventi…";
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        getWindow().getDecorView().removeCallbacks(pointerFallback);
        if (logos != null) logos.shutdown();
        if (matchInfo != null) matchInfo.shutdown();
    }

    @Override
    protected void configureWebView(WebView webView) {
        String script = readAsset(TV_UI_SCRIPT);
        if (script == null || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            android.util.Log.w(TAG, "TV interface unavailable: the pointer drives the page");
            return;
        }
        // Before the script, which reads it: touched, not driven by the remote
        if (isPhone()) WebViewCompat.addDocumentStartJavaScript(webView, "window.__tsTouch=true;", Collections.singleton("*"));
        WebViewCompat.addDocumentStartJavaScript(webView, script, Collections.singleton("*"));
    }

    // ─── Messages from the script ─────────────────────────────────────────────

    @Override
    protected void onTvEvent(String type, @Nullable String data) {
        if (isDestroyed()) return;
        JSONObject json;
        try {
            json = data != null ? new JSONObject(data) : new JSONObject();
        } catch (Exception e) {
            json = new JSONObject();
        }
        switch (type) {
            case "tv_mode":
                tvUiSeen = true;
                applyHideScores(); // the script has just started, or the page was loaded again
                tvKeys = "tv".equals(json.optString("mode"));
                setPointerEnabled(!tvKeys);
                break;
            case "tv_logo":
                resolveLogo(json.optString("team"));
                break;
            case "tv_games":
                lookUpMatches(json.optJSONArray("matches"));
                break;
            case "tv_toast":
                Toast.makeText(this, json.optString("text"), Toast.LENGTH_LONG).show();
                break;
            case "tv_settings":
                startActivity(new Intent(this, TvSettingsActivity.class));
                overridePendingTransition(R.anim.tv_slide_in_right, 0);
                break;
            case "tv_reopen":
                reopen(json.optBoolean("restart_bot"));
                break;
            case "tv_state":
                scriptState = json.optString("state");
                if (isPhone()) setPhonePlayer("player".equals(scriptState) && "tv".equals(json.optString("mode")));
                if ("list".equals(scriptState)) onListShown();
                break;
            case "tv_play":
                allowMediaPlayback();
                break;
            case "tv_problem":
                Problems.add(this, json.optString("text"));
                break;
            case "tv_access_error":
                Problems.add(this, "Accesso agli eventi rifiutato: " + json.optString("code"));
                break;
            case "tv_decode_error":
                checkDecoder();
                break;
            default:
                break; // tv_log: logged by the bridge
        }
    }

    /**
     * New versions on GitHub (release builds, at most every 12 hours: see Updater): looked for
     * when the list shows up. Where Android allows it they install by themselves when the user
     * leaves the app (SilentUpdate); otherwise they are offered on the list, never over a match.
     */
    private void onListShown() {
        if (Updater.takeJustUpdated(this)) {
            Toast.makeText(this, "TeleStream è stato aggiornato alla " + Updater.VERSION, Toast.LENGTH_LONG).show();
        }
        if (pendingUpdate != null) {
            offerUpdate();
            return;
        }
        if (updateCheckStarted || !Updater.autoCheckDue(this)) return;
        updateCheckStarted = true;
        Updater.check((newer, failed) -> {
            if (failed) return; // offline: next time the app opens
            if (newer != null && SilentUpdate.possible(this)) {
                // Not marked as checked: until it's installed, every opening gets it ready again
                SilentUpdate.prepare(this, newer);
                return;
            }
            Updater.markChecked(this);
            if (newer == null || isFinishing() || isDestroyed()) return;
            pendingUpdate = newer;
            if ("list".equals(scriptState)) offerUpdate();
        });
    }

    /** The list is on screen: no match playing or starting, not the original page. */
    public boolean isShowingList() {
        return tvKeys && "list".equals(scriptState);
    }

    private void offerUpdate() {
        Updater.Release release = pendingUpdate;
        pendingUpdate = null;
        if (release != null && !isFinishing() && !isDestroyed()) new UpdateDialog(this, release).show();
    }

    /** On a phone the video plays in landscape and full screen, with the screen kept on. */
    private void setPhonePlayer(boolean player) {
        if (player == phonePlayer) return;
        phonePlayer = player;
        setRequestedOrientation(player ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        Device.setImmersive(this, player);
        if (player) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /**
     * The page's player couldn't decode the stream: is it the stream, or the device's decoder?
     * {@link DecoderCheck} answers the script ({@code __tvDecoderCheck}: works, failed, unsure).
     */
    private void checkDecoder() {
        if (decoderCheckRunning) return;
        decoderCheckRunning = true;
        getWindow().getDecorView().postDelayed(() -> DecoderCheck.run(result -> {
            decoderCheckRunning = false;
            if (isDestroyed()) return;
            String name = result.name().toLowerCase(java.util.Locale.ROOT);
            runJs("window.__tvDecoderCheck&&__tvDecoderCheck('" + name + "')", null);
        }), DecoderCheck.RELEASE_DELAY_MS);
    }

    /**
     * The mini app refused access: back to the bot. With {@code restartBot} it starts over
     * (/start, verification, unlock), otherwise it just reopens today's matches (new session).
     */
    private void reopen(boolean restartBot) {
        android.util.Log.d(TAG, "reopening the matches, restartBot=" + restartBot);
        startActivity(new Intent(this, TvMainActivity.class)
            .putExtra(TvMainActivity.EXTRA_RESTART_BOT, restartBot));
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    private void resolveLogo(String team) {
        if (team == null || team.isEmpty()) return;
        if (logos == null) logos = new TeamLogoLoader();
        logos.resolveBadgeUrl(team, url -> {
            if (url == null || isDestroyed()) return;
            runJs("window.__tvLogo&&__tvLogo(" + JSONObject.quote(team) + "," + JSONObject.quote(url) + ")", null);
        });
    }

    /** The teams' logos and, live, score and match time; the script asks every 30 s. */
    private void lookUpMatches(@Nullable JSONArray matches) {
        if (matches == null || matches.length() == 0) return;
        if (matchInfo == null) matchInfo = new MatchInfoLoader();
        matchInfo.lookUp(matches, result -> {
            if (!isDestroyed()) runJs("window.__tvGames&&__tvGames(" + result + ")", null);
        });
    }

    // ─── Remote ───────────────────────────────────────────────────────────────

    @Override
    protected boolean onRemoteKey(KeyEvent event) {
        if (!tvKeys) return false;
        String name = keyName(event.getKeyCode());
        if (name == null) return false; // volume, home…: as usual
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            allowMediaPlayback();
            runJs("window.__tvKey&&__tvKey('" + name + "'," + event.getRepeatCount() + ")", null);
        }
        return true;
    }

    /**
     * BACK goes to the script first (player → list, list → close). In pointer mode it brings
     * the script's interface back. If the script doesn't answer (page without it), as usual.
     */
    @Override
    protected void handleBack() {
        if (tvKeys) {
            runJs("window.__tvKey?__tvKey('back',0):false", result -> {
                if (!"true".equals(result) && !isFinishing()) super.handleBack();
            });
        } else if (tvUiSeen) {
            runJs("window.__tvSetMode?__tvSetMode('tv'):false", result -> {
                if (!"true".equals(result) && !isFinishing()) super.handleBack();
            });
        } else {
            super.handleBack();
        }
    }

    /**
     * Telegram's container lets a page play media with sound only after the user has touched
     * it (it re-locks on every page load). On the TV the user presses keys instead: a key is
     * that interaction.
     */
    private void allowMediaPlayback() {
        WebView webView = getWebView();
        if (webView != null && webView.getSettings().getMediaPlaybackRequiresUserGesture()) {
            webView.getSettings().setMediaPlaybackRequiresUserGesture(false);
        }
    }

    @Nullable
    private static String keyName(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "down";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                return "ok";
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                return "chup";
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                return "chdown";
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                return "playpause";
            case KeyEvent.KEYCODE_MEDIA_PLAY: return "play";
            case KeyEvent.KEYCODE_MEDIA_PAUSE: return "pause";
            case KeyEvent.KEYCODE_MEDIA_STOP: return "stop";
            case KeyEvent.KEYCODE_MENU: return "menu";
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_GUIDE:
                return "info";
            default:
                break;
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return "d" + (keyCode - KeyEvent.KEYCODE_0);
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return "d" + (keyCode - KeyEvent.KEYCODE_NUMPAD_0);
        }
        return null;
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    @Nullable
    private String readAsset(String path) {
        try (InputStream in = getAssets().open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            android.util.Log.e(TAG, "can't read " + path, e);
            return null;
        }
    }
}
