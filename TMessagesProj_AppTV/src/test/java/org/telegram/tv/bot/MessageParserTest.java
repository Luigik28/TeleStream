package org.telegram.tv.bot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_keyboard;
import org.telegram.tv.bot.MessageParser.BotAction;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The bot's messages, as it sends them today (channels and links are made up). */
public class MessageParserTest {

    @Test
    public void eventsMessage() {
        TLRPC.Message msg = message(webApp("📺 WEB APP", "https://example.com/app"));
        TLRPC.TL_messageEntityTextUrl link = new TLRPC.TL_messageEntityTextUrl();
        link.url = "https://t.me/+AbCdEf";
        msg.entities.add(link);
        assertTrue(MessageParser.isEventsMessage(msg));
        assertFalse(MessageParser.isAccessRequiredMessage(msg));
        BotAction app = MessageParser.findMiniApp(MessageParser.extractActions(msg));
        assertEquals(BotAction.Kind.WEB_APP, app.kind);
        assertEquals("https://example.com/app", app.url);
    }

    @Test
    public void accessRequiredMessage() {
        TLRPC.Message msg = message(
            url("Canale 1", "https://t.me/+AbCdEf"),
            url("✅ Canale 2", "t.me/joinchat/GhIjKl"),
            url("Verifica", "https://t.me/some_bot/verify?startapp=abc_123"),
            callback("🔒 SBLOCCA 🔒"),
            callback("Altro"));
        assertTrue(MessageParser.isAccessRequiredMessage(msg));
        assertFalse(MessageParser.isEventsMessage(msg));
        assertEquals(Arrays.asList("https://t.me/+AbCdEf", "t.me/joinchat/GhIjKl"),
            MessageParser.extractChannelUrlsFromMarkup(msg));

        List<BotAction> actions = MessageParser.extractActions(msg);
        assertEquals("the invites aren't actions", 3, actions.size());
        BotAction app = MessageParser.findMiniApp(actions);
        assertEquals("some_bot", app.botUsername);
        assertEquals("verify", app.appName);
        assertEquals("abc_123", app.startParam);
        assertEquals("🔒 SBLOCCA 🔒", MessageParser.findRefresh(actions).text);
    }

    @Test
    public void unlockButtonWithAnotherLabel() {
        List<BotAction> actions = MessageParser.extractActions(message(callback("Uno"), callback("Due")));
        assertEquals("the last callback", "Due", MessageParser.findRefresh(actions).text);
        assertNull(MessageParser.findRefresh(Collections.emptyList()));
    }

    @Test
    public void links() {
        BotAction main = action("https://t.me/some_bot?startapp=a%20b+c");
        assertEquals(BotAction.Kind.MINI_APP_LINK, main.kind);
        assertNull(main.appName);
        assertEquals("a b+c", main.startParam);
        assertEquals("100%", action("https://t.me/some_bot?startapp=100%").startParam);
        BotAction noParam = action("https://t.me/some_bot/verify");
        assertEquals("verify", noParam.appName);
        assertNull(noParam.startParam);
        assertEquals(BotAction.Kind.URL, action("https://t.me/some_channel").kind);
        assertEquals(BotAction.Kind.URL, action("https://example.com/t.me/some_bot/app").kind);
    }

    @Test
    public void inviteHash() {
        assertEquals("AbCdEf", MessageParser.extractInviteHash("https://t.me/+AbCdEf"));
        assertEquals("GhIjKl", MessageParser.extractInviteHash("t.me/joinchat/GhIjKl"));
        assertNull(MessageParser.extractInviteHash("https://t.me/some_channel"));
        assertNull(MessageParser.extractInviteHash(null));
    }

    @Test
    public void messageWithoutButtons() {
        TLRPC.Message msg = new TLRPC.TL_message();
        assertFalse(MessageParser.isAccessRequiredMessage(msg));
        assertFalse(MessageParser.isEventsMessage(msg));
        assertTrue(MessageParser.extractActions(msg).isEmpty());
        assertTrue(MessageParser.extractActions(null).isEmpty());
        assertTrue(MessageParser.extractChannelUrlsFromMarkup(msg).isEmpty());
    }

    private static BotAction action(String url) {
        return MessageParser.extractActions(message(url("Apri", url))).get(0);
    }

    /** One button a row. */
    private static TLRPC.Message message(TL_keyboard.KeyboardInlineButton... buttons) {
        TLRPC.TL_replyInlineMarkup markup = new TLRPC.TL_replyInlineMarkup();
        for (TL_keyboard.KeyboardInlineButton button : buttons) {
            TL_keyboard.KeyboardInlineButtonRow row = new TL_keyboard.TL_keyboardInlineButtonRow();
            row.buttons.add(button);
            markup.rows.add(row);
        }
        TLRPC.Message msg = new TLRPC.TL_message();
        msg.reply_markup = markup;
        return msg;
    }

    private static TL_keyboard.KeyboardInlineButton url(String text, String url) {
        TL_keyboard.TL_inlineButtonTypeUrl type = new TL_keyboard.TL_inlineButtonTypeUrl();
        type.url = url;
        return button(text, type);
    }

    private static TL_keyboard.KeyboardInlineButton webApp(String text, String url) {
        TL_keyboard.TL_inlineButtonTypeWebView type = new TL_keyboard.TL_inlineButtonTypeWebView();
        type.url = url;
        return button(text, type);
    }

    private static TL_keyboard.KeyboardInlineButton callback(String text) {
        return button(text, new TL_keyboard.TL_inlineButtonTypeCallback());
    }

    private static TL_keyboard.KeyboardInlineButton button(String text, TL_keyboard.InlineButtonType type) {
        TL_keyboard.KeyboardInlineButton button = new TL_keyboard.TL_keyboardInlineButton();
        button.text = text;
        button.type = type;
        return button;
    }
}
