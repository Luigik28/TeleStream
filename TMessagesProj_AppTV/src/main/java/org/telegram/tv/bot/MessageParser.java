package org.telegram.tv.bot;

import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_keyboard;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure-static message detection and parsing. No Android UI dependencies, no network calls. */
public final class MessageParser {

    private MessageParser() {}

    // ─── Link helpers ──────────────────────────────────────────────────────────

    public static boolean isInviteLink(String url) {
        return url != null && (url.startsWith("https://t.me/+") || url.startsWith("t.me/+")
            || url.startsWith("https://t.me/joinchat/") || url.startsWith("t.me/joinchat/"));
    }

    public static String extractInviteHash(String url) {
        if (url == null) return null;
        if (url.contains("/+")) return url.substring(url.lastIndexOf("/+") + 2);
        if (url.contains("/joinchat/")) return url.substring(url.lastIndexOf("/joinchat/") + 10);
        return null;
    }

    // ─── Message type detection ────────────────────────────────────────────────

    /**
     * An "access required" message has inline keyboard buttons (callbacks or invite URL buttons)
     * that the user must act on before getting the events list.
     */
    public static boolean isAccessRequiredMessage(TLRPC.Message msg) {
        if (!(msg.reply_markup instanceof TLRPC.TL_replyInlineMarkup)) return false;
        TLRPC.TL_replyInlineMarkup markup = (TLRPC.TL_replyInlineMarkup) msg.reply_markup;
        for (TL_keyboard.KeyboardInlineButtonRow row : markup.rows) {
            for (TL_keyboard.KeyboardInlineButton btn : row.buttons) {
                if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeCallback) return true;
                if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeUrl
                        && isInviteLink(((TL_keyboard.TL_inlineButtonTypeUrl) btn.type).url)) return true;
            }
        }
        return false;
    }

    /**
     * The "events" message the bot sends once access is unlocked ("📌 EVENTI IN PROGRAMMA"): its
     * text links each event to a channel (invite links as text-url entities), and its keyboard
     * has the matches mini app. Access-required messages carry their links as buttons instead.
     */
    public static boolean isEventsMessage(TLRPC.Message msg) {
        if (msg.entities == null) return false;
        for (TLRPC.MessageEntity e : msg.entities) {
            if (e instanceof TLRPC.TL_messageEntityTextUrl
                    && isInviteLink(((TLRPC.TL_messageEntityTextUrl) e).url)) return true;
        }
        return false;
    }

    // ─── Bot actions (buttons the TV shows to the user) ─────────────────────────

    /** A button of the bot's message that needs the user: mini apps, callbacks, links. */
    public static final class BotAction {
        public enum Kind {
            /** Inline web_app button: mini app opened via messages.requestWebView. */
            WEB_APP,
            /** t.me/<bot>/<app>?startapp=… or t.me/<bot>?startapp=… link button. */
            MINI_APP_LINK,
            /** Callback button (e.g. "🔄 Aggiorna"): messages.getBotCallbackAnswer. */
            CALLBACK,
            /** Any other link, shown but not openable on the TV. */
            URL
        }

        public final Kind kind;
        public final String text;
        public final String url;       // WEB_APP, MINI_APP_LINK, URL
        public final byte[] data;      // CALLBACK
        public final String botUsername, appName, startParam; // MINI_APP_LINK (appName null = main app)

        BotAction(Kind kind, String text, String url, byte[] data,
                  String botUsername, String appName, String startParam) {
            this.kind = kind;
            this.text = text;
            this.url = url;
            this.data = data;
            this.botUsername = botUsername;
            this.appName = appName;
            this.startParam = startParam;
        }

        /** Looks like the bot's "check again" button (refresh/verify), by its label. */
        public boolean isRefresh() {
            if (kind != Kind.CALLBACK || text == null) return false;
            String t = text.toLowerCase(java.util.Locale.ROOT);
            return t.contains("🔄") || t.contains("↻") || t.contains("🔃") || t.contains("aggiorn")
                || t.contains("refresh") || t.contains("verific") || t.contains("controll")
                || t.contains("check") || t.contains("sblocc") || t.contains("unlock")
                || t.contains("🔒") || t.contains("🔓");
        }

        public boolean isMiniApp() {
            return kind == Kind.WEB_APP || kind == Kind.MINI_APP_LINK;
        }
    }

    /** First mini app button (WEB_APP or MINI_APP_LINK), or null. */
    public static BotAction findMiniApp(List<BotAction> actions) {
        for (BotAction a : actions) if (a.isMiniApp()) return a;
        return null;
    }

    /**
     * The button that makes the bot check again (e.g. "🔒 SBLOCCA 🔒", "🔄 AGGIORNA"): the last
     * callback whose label says so, else the last callback of the keyboard. Null if none.
     */
    public static BotAction findRefresh(List<BotAction> actions) {
        BotAction lastCallback = null;
        for (int i = actions.size() - 1; i >= 0; i--) {
            BotAction a = actions.get(i);
            if (a.kind != BotAction.Kind.CALLBACK) continue;
            if (a.isRefresh()) return a;
            if (lastCallback == null) lastCallback = a;
        }
        return lastCallback;
    }

    private static final Pattern MINI_APP_LINK = Pattern.compile(
        "^(?:https?://)?(?:t|telegram)\\.me/([A-Za-z][A-Za-z0-9_]{3,31})(?:/([A-Za-z0-9_]+))?/?\\?(?:.*&)?startapp(?:=([^&#]*))?",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern MINI_APP_PATH_LINK = Pattern.compile(
        "^(?:https?://)?(?:t|telegram)\\.me/([A-Za-z][A-Za-z0-9_]{3,31})/([A-Za-z0-9_]+)/?(?:[?#].*)?$",
        Pattern.CASE_INSENSITIVE);

    /**
     * The buttons of {@code msg} the user has to act on, in keyboard order. Channel invite
     * links are left out: {@link BotSession} joins those by itself.
     */
    public static List<BotAction> extractActions(TLRPC.Message msg) {
        List<BotAction> actions = new ArrayList<>();
        if (msg == null
                || !(msg.reply_markup instanceof TLRPC.TL_replyInlineMarkup)) return actions;
        for (TL_keyboard.KeyboardInlineButtonRow row : ((TLRPC.TL_replyInlineMarkup) msg.reply_markup).rows) {
            for (TL_keyboard.KeyboardInlineButton btn : row.buttons) {
                BotAction a = toAction(btn);
                if (a != null) actions.add(a);
            }
        }
        return actions;
    }

    private static BotAction toAction(TL_keyboard.KeyboardInlineButton btn) {
        if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeWebView) {
            String url = ((TL_keyboard.TL_inlineButtonTypeWebView) btn.type).url;
            return new BotAction(BotAction.Kind.WEB_APP, btn.text, url, null, null, null, null);
        }
        if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeCallback) {
            byte[] data = ((TL_keyboard.TL_inlineButtonTypeCallback) btn.type).data;
            return new BotAction(BotAction.Kind.CALLBACK, btn.text, null, data, null, null, null);
        }
        String url = null;
        if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeUrl) {
            url = ((TL_keyboard.TL_inlineButtonTypeUrl) btn.type).url;
        } else if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeUrlAuth) {
            url = ((TL_keyboard.TL_inlineButtonTypeUrlAuth) btn.type).url;
        }
        if (url == null || isInviteLink(url)) return null;
        Matcher m = MINI_APP_LINK.matcher(url);
        if (m.find()) {
            return new BotAction(BotAction.Kind.MINI_APP_LINK, btn.text, url, null,
                m.group(1), m.group(2), m.group(3) != null ? decode(m.group(3)) : null);
        }
        m = MINI_APP_PATH_LINK.matcher(url);
        if (m.find()) {
            return new BotAction(BotAction.Kind.MINI_APP_LINK, btn.text, url, null,
                m.group(1), m.group(2), null);
        }
        return new BotAction(BotAction.Kind.URL, btn.text, url, null, null, null, null);
    }

    /** Percent-decoded ("+" stays); as it is if it can't be. */
    private static String decode(String s) {
        try {
            return java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** Every button of the message with its type and target, for logcat. */
    public static String describeMarkup(TLRPC.Message msg) {
        if (!(msg.reply_markup instanceof TLRPC.TL_replyInlineMarkup)) {
            return "(no inline keyboard)";
        }
        StringBuilder sb = new StringBuilder();
        for (TL_keyboard.KeyboardInlineButtonRow row : ((TLRPC.TL_replyInlineMarkup) msg.reply_markup).rows) {
            for (TL_keyboard.KeyboardInlineButton btn : row.buttons) {
                sb.append("\n  [").append(btn.type == null ? "null" : btn.type.getClass().getSimpleName())
                  .append("] \"").append(btn.text).append('"');
                if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeUrl) {
                    sb.append(" -> ").append(((TL_keyboard.TL_inlineButtonTypeUrl) btn.type).url);
                } else if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeWebView) {
                    sb.append(" -> ").append(((TL_keyboard.TL_inlineButtonTypeWebView) btn.type).url);
                } else if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeUrlAuth) {
                    sb.append(" -> ").append(((TL_keyboard.TL_inlineButtonTypeUrlAuth) btn.type).url);
                } else if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeCallback) {
                    byte[] d = ((TL_keyboard.TL_inlineButtonTypeCallback) btn.type).data;
                    sb.append(" data=").append(d == null ? "null" : new String(d, java.nio.charset.StandardCharsets.UTF_8));
                }
            }
        }
        return sb.toString();
    }

    // ─── Content extraction ────────────────────────────────────────────────────

    /**
     * Returns the invite links from the inline keyboard of an access-required message, also
     * the ones the bot marks ✅ (already joined): the mark can be old (channel left since) or
     * the channel joined without being muted and archived (join request accepted later).
     */
    public static List<String> extractChannelUrlsFromMarkup(TLRPC.Message msg) {
        List<String> urls = new ArrayList<>();
        if (!(msg.reply_markup instanceof TLRPC.TL_replyInlineMarkup)) return urls;
        for (TL_keyboard.KeyboardInlineButtonRow row : ((TLRPC.TL_replyInlineMarkup) msg.reply_markup).rows) {
            for (TL_keyboard.KeyboardInlineButton btn : row.buttons) {
                if (btn.type instanceof TL_keyboard.TL_inlineButtonTypeUrl) {
                    String url = ((TL_keyboard.TL_inlineButtonTypeUrl) btn.type).url;
                    if (isInviteLink(url)) {
                        urls.add(url);
                    }
                }
            }
        }
        return urls;
    }
}
