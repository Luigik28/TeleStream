package org.telegram.tv.bot;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_keyboard;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Encapsulates all Telegram API networking for the bot session:
 * username resolution, history check, /start, channel joining, mute+archive, callback buttons.
 *
 * All {@link Listener} callbacks are delivered on the main thread.
 */
public final class BotSession {

    public interface Listener {
        void onStatus(String message);
        /** /start sent (or today's message is being handled): waiting for the bot. */
        void onWaitingForBot();
        /** All access-required channels joined, muted and archived. */
        void onChannelsProcessed();
        /** Access unlocked: the bot's events message, with its matches mini app button. */
        void onMatchesReady(MessageObject msg, MessageParser.BotAction miniApp);
        /**
         * The bot's latest message has buttons for the user (mini apps, refresh callbacks,
         * links). May be called again for the same message, also after it's edited.
         */
        void onBotActions(MessageObject msg, List<MessageParser.BotAction> actions);
    }

    private static final String TAG = "BotSession";

    private final int account;
    private final String botUsername;
    private final Listener listener;
    private final android.os.Handler handler =
        new android.os.Handler(android.os.Looper.getMainLooper());

    private long dialogId = 0;
    private boolean startSent = false;
    private TLRPC.InputPeer botPeer = null;
    private int lastSeenMessageId = 0;
    /** Versions ("id:edit_date") of access messages whose channels were handled. */
    private final java.util.Set<String> processedAccessVersions = new java.util.HashSet<>();
    /** Versions whose channels are being handled right now. */
    private final java.util.Set<String> accessInProgress = new java.util.HashSet<>();
    /**
     * Invites already handled in this session (joined, or join request out): the bot's message
     * versions list the same channels, and Telegram makes repeated checks of a link wait.
     */
    private final java.util.Set<String> invitesHandled = new java.util.HashSet<>();
    private String lastLoggedVersion = null;
    /** Send /start as soon as the bot is resolved, even if today's events are there. */
    private boolean startOnResolve = false;
    /** Join requests and the chats of channel admins: they outlive this session. */
    private final JoinRequests joinRequests;
    /**
     * Invite hashes being checked or joined. The bot can send a new version of its message
     * while the channels of the previous one are still being joined: without this the same
     * invite would be sent again, and Telegram makes repeated requests wait minutes.
     */
    private final java.util.Set<String> invitesInFlight = new java.util.HashSet<>();

    public BotSession(int account, String botUsername, Listener listener) {
        this.account     = account;
        this.botUsername = botUsername;
        this.listener    = listener;
        this.joinRequests = JoinRequests.get(account);
    }

    // ─── Public API ────────────────────────────────────────────────────────────

    public void start() {
        start(false);
    }

    /**
     * @param sendStart send /start right away (restarts the bot's access flow, e.g. when the
     *                  matches mini app says the access expired) instead of reusing today's
     *                  messages.
     */
    public void start(boolean sendStart) {
        startOnResolve = sendStart;
        listener.onStatus("Connessione…");
        resolveBot();
    }

    public void restart() {
        startSent         = false;
        dialogId          = 0;
        botPeer           = null;
        lastSeenMessageId = 0;
        processedAccessVersions.clear();
        accessInProgress.clear();
        invitesHandled.clear();
        listener.onStatus("Connessione…");
        resolveBot();
    }

    /**
     * Sends /start again even if today's events are already there: restarts the bot flow.
     * Before the bot is resolved, sends it as soon as it is.
     */
    public void forceStart() {
        if (dialogId == 0) { startOnResolve = true; return; }
        startSent = false;
        processedAccessVersions.clear();
        accessInProgress.clear();
        invitesHandled.clear();
        sendStart();
        listener.onWaitingForBot();
    }

    /** The bot's dialog ID; 0 until {@link #start()} resolves the username. */
    public long getDialogId() {
        return dialogId;
    }

    /**
     * Called from the Activity's {@code didReceivedNotification} for messages from the bot dialog.
     * Must be called on the main thread.
     *
     * @return true if the message was recognized and acted on (stop processing the batch).
     */
    public boolean handleMessage(MessageObject msg) {
        // Track the highest processed message ID so polling skips already-handled messages.
        lastSeenMessageId = Math.max(lastSeenMessageId, msg.messageOwner.id);
        String logKey = msg.messageOwner.id + ":" + msg.messageOwner.edit_date;
        if (!logKey.equals(lastLoggedVersion)) { // polling re-reads the same message every few s
            lastLoggedVersion = logKey;
            android.util.Log.d(TAG, "handleMessage id=" + msg.messageOwner.id
                + " edit_date=" + msg.messageOwner.edit_date + " text=" +
                (msg.messageOwner.message != null
                    ? msg.messageOwner.message.substring(0, Math.min(80, msg.messageOwner.message.length()))
                    : "null")
                + MessageParser.describeMarkup(msg.messageOwner));
        }

        List<MessageParser.BotAction> actions = MessageParser.extractActions(msg.messageOwner);
        if (MessageParser.isEventsMessage(msg.messageOwner)) {
            MessageParser.BotAction miniApp = MessageParser.findMiniApp(actions);
            if (miniApp != null) {
                listener.onMatchesReady(msg, miniApp);
                return true;
            }
            // No mini app (the bot changed its message?): show its buttons, don't join the
            // channels it links to.
            if (actions.isEmpty()) return false;
            listener.onBotActions(msg, actions);
            return true;
        }
        if (MessageParser.isAccessRequiredMessage(msg.messageOwner)) {
            List<String> urls = MessageParser.extractChannelUrlsFromMarkup(msg.messageOwner);
            String version = msg.messageOwner.id + ":" + msg.messageOwner.edit_date;
            // Once per version: the bot's versions can arrive out of order, and polling
            // re-reads the latest one. While its channels are being handled, the verification
            // waits: the bot doesn't unlock before the joins.
            if (!urls.isEmpty() && accessInProgress.contains(version)) return true;
            if (!urls.isEmpty() && processedAccessVersions.add(version)) {
                android.util.Log.d(TAG, "access required — " + urls.size() + " canali");
                accessInProgress.add(version);
                processChannelsSequentially(urls, 0, () -> {
                    accessInProgress.remove(version);
                    listener.onChannelsProcessed();
                    if (!actions.isEmpty()) listener.onBotActions(msg, actions);
                });
                return true;
            }
        }
        if (!actions.isEmpty()) {
            listener.onBotActions(msg, actions);
            return true;
        }
        android.util.Log.d(TAG, "message not recognized");
        return false;
    }

    /**
     * Presses a callback button of {@code msg} (e.g. the bot's "refresh"). {@code onAnswer}
     * gets the bot's toast/alert text (or an error), possibly null. The bot usually reacts by
     * editing the message or sending a new one, so the chat is polled again shortly after.
     */
    public void pressCallback(MessageObject msg, byte[] data, java.util.function.Consumer<String> onAnswer) {
        if (botPeer == null) { onAnswer.accept("Bot non ancora pronto"); return; }
        TLRPC.TL_messages_getBotCallbackAnswer req = new TLRPC.TL_messages_getBotCallbackAnswer();
        req.peer = botPeer;
        req.msg_id = msg.getId();
        req.data = data;
        req.flags |= 1;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                String answer = null;
                if (response instanceof TLRPC.TL_messages_botCallbackAnswer) {
                    TLRPC.TL_messages_botCallbackAnswer a = (TLRPC.TL_messages_botCallbackAnswer) response;
                    android.util.Log.d(TAG, "callback answer: message=" + a.message + " alert=" + a.alert + " url=" + a.url);
                    answer = a.message;
                } else if (error != null) {
                    android.util.Log.w(TAG, "callback error: " + error.text);
                    // BOT_RESPONSE_TIMEOUT: the bot didn't answer the query in time, but it
                    // may still have acted on it (edited/sent a message).
                    if (!"BOT_RESPONSE_TIMEOUT".equals(error.text)) answer = "Errore: " + error.text;
                }
                onAnswer.accept(answer);
                handler.postDelayed(this::pollForNewMessage, 1200);
                handler.postDelayed(this::pollForNewMessage, 4000);
            })
        );
    }

    /** The resolved bot user, or null until {@link #start()} has resolved it. */
    public TLRPC.User getBotUser() {
        return dialogId == 0 ? null : MessagesController.getInstance(account).getUser(dialogId);
    }

    // ─── Bot resolution + history check ────────────────────────────────────────

    private void resolveBot() {
        TLRPC.TL_contacts_resolveUsername req = new TLRPC.TL_contacts_resolveUsername();
        req.username = botUsername;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (!(response instanceof TLRPC.TL_contacts_resolvedPeer)) {
                    listener.onStatus("Errore: bot non trovato");
                    return;
                }
                TLRPC.TL_contacts_resolvedPeer resolved = (TLRPC.TL_contacts_resolvedPeer) response;
                MessagesController.getInstance(account).putUsers(resolved.users, false);
                MessagesController.getInstance(account).putChats(resolved.chats, false);
                if (resolved.peer instanceof TLRPC.TL_peerUser) {
                    dialogId = resolved.peer.user_id;
                    android.util.Log.d(TAG, "resolved: dialogId=" + dialogId);
                    TLRPC.User botUser = null;
                    for (TLRPC.User u : resolved.users) {
                        if (u.id == dialogId) { botUser = u; break; }
                    }
                    TLRPC.TL_inputPeerUser peer = new TLRPC.TL_inputPeerUser();
                    peer.user_id     = dialogId;
                    peer.access_hash = botUser != null ? botUser.access_hash : 0;
                    botPeer = peer;
                    joinRequests.onSessionStart(dialogId);
                    if (startOnResolve) {
                        startOnResolve = false;
                        android.util.Log.d(TAG, "restarting the bot flow — sending /start");
                        forceStart();
                    } else {
                        checkLastMessageAndProceed(peer);
                    }
                }
            })
        );
    }

    private void checkLastMessageAndProceed(TLRPC.InputPeer peer) {
        listener.onStatus("Controllo ultimo messaggio…");

        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer = peer;
        req.limit = 1;

        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                TLRPC.Message lastMsg = null;
                if (response instanceof TLRPC.messages_Messages) {
                    ArrayList<TLRPC.Message> msgs = ((TLRPC.messages_Messages) response).messages;
                    if (!msgs.isEmpty()) lastMsg = msgs.get(0);
                }
                lastSeenMessageId = lastMsg != null ? lastMsg.id : 0;
                if (startSent) return; // /start went out meanwhile (debug MENU): wait for the bot

                if (lastMsg == null || !isToday(lastMsg.date)) {
                    android.util.Log.d(TAG, "no message today — sending /start");
                    sendStart();
                    listener.onWaitingForBot();
                    return;
                }

                MessageObject msgObj = new MessageObject(account, lastMsg, false, false);
                MessageParser.BotAction miniApp = MessageParser.findMiniApp(MessageParser.extractActions(msgObj.messageOwner));
                if (MessageParser.isEventsMessage(msgObj.messageOwner) && miniApp != null) {
                    android.util.Log.d(TAG, "today's events found — opening the matches");
                    listener.onMatchesReady(msgObj, miniApp);
                } else if (!lastMsg.out && !MessageParser.extractActions(msgObj.messageOwner).isEmpty()
                        && !MessageParser.isAccessRequiredMessage(msgObj.messageOwner)) {
                    // A message of today with buttons for the user.
                    android.util.Log.d(TAG, "today's message has bot actions — showing them");
                    listener.onWaitingForBot();
                    handleMessage(msgObj);
                } else {
                    android.util.Log.d(TAG, "message today but not events — sending /start");
                    sendStart();
                    listener.onWaitingForBot();
                }
            })
        );
    }

    /**
     * Sends /start, after making sure the bot isn't blocked on this account: deleting the bot's
     * chat in Telegram can also block it, and then /start never reaches the bot
     * (YOU_BLOCKED_USER, which SendMessagesHelper doesn't report). Unblocked first, as
     * Telegram's "Restart" button does.
     */
    private void sendStart() {
        if (startSent) return;
        startSent = true;
        listener.onStatus("Invio /start…");
        TLRPC.User bot = getBotUser();
        if (bot == null) {
            sendStartMessage();
            return;
        }
        TLRPC.TL_users_getFullUser req = new TLRPC.TL_users_getFullUser();
        req.id = MessagesController.getInstance(account).getInputUser(bot);
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (error != null) android.util.Log.w(TAG, "bot's profile: " + error.text + ", sending /start anyway");
                TLRPC.UserFull full = response instanceof TLRPC.TL_users_userFull
                    ? ((TLRPC.TL_users_userFull) response).full_user : null;
                if (full == null || !full.blocked) {
                    sendStartMessage();
                    return;
                }
                android.util.Log.d(TAG, "the bot is blocked on this account: unblocking it");
                listener.onStatus("Sblocco del bot…");
                TLRPC.TL_contacts_unblock unblock = new TLRPC.TL_contacts_unblock();
                unblock.id = botPeer;
                ConnectionsManager.getInstance(account).sendRequest(unblock, (r, e) ->
                    AndroidUtilities.runOnUIThread(() -> {
                        android.util.Log.d(TAG, "unblock: " + (e == null ? "OK" : e.text));
                        MessagesController.getInstance(account).blockePeers.delete(dialogId);
                        listener.onStatus("In attesa del bot…");
                        sendStartMessage();
                    }));
            }));
    }

    private void sendStartMessage() {
        SendMessagesHelper.getInstance(account).sendMessage(
            SendMessagesHelper.SendMessageParams.of(
                "/start", dialogId, null, null, null, false, null, null, null, true, 0, 0, null, false));
    }

    private static boolean isToday(int unixSeconds) {
        Calendar today  = Calendar.getInstance();
        Calendar msgCal = Calendar.getInstance();
        msgCal.setTimeInMillis(unixSeconds * 1000L);
        return today.get(Calendar.YEAR)        == msgCal.get(Calendar.YEAR)
            && today.get(Calendar.DAY_OF_YEAR) == msgCal.get(Calendar.DAY_OF_YEAR);
    }

    // ─── Channel joining: sequential, with per-channel timeouts ────────────────

    private void processChannelsSequentially(List<String> urls, int index, Runnable onAllDone) {
        if (index < urls.size()) listener.onStatus("Iscrizione ai canali (" + (index + 1) + "/" + urls.size() + ")…");
        if (index >= urls.size()) {
            onAllDone.run();
            return;
        }
        processOneChannel(urls.get(index),
            () -> processChannelsSequentially(urls, index + 1, onAllDone));
    }

    private void processOneChannel(String url, Runnable onDone) {
        String hash = MessageParser.extractInviteHash(url);
        if (hash == null) { onDone.run(); return; }
        if (invitesHandled.contains(hash)) {
            android.util.Log.d(TAG, "invite already handled in this session: skipped");
            onDone.run();
            return;
        }
        if (!invitesInFlight.add(hash)) {
            android.util.Log.d(TAG, "invite already being handled: skipped");
            onDone.run();
            return;
        }
        // Leaves the set when Telegram answers, not at the timeout: an answer can come
        // minutes later (flood wait), and until then the invite isn't sent again.
        Runnable answered = () -> invitesInFlight.remove(hash);

        AtomicBoolean done = new AtomicBoolean(false);
        Runnable once = () -> { if (done.compareAndSet(false, true)) onDone.run(); };
        handler.postDelayed(() -> {
            if (!done.get()) { android.util.Log.w(TAG, "channel: no answer in 15 s, going on"); once.run(); }
        }, 15000);

        TLRPC.TL_messages_checkChatInvite req = new TLRPC.TL_messages_checkChatInvite();
        req.hash = hash;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                try {
                    if (response instanceof TLRPC.TL_chatInviteAlready) {
                        answered.run();
                        invitesHandled.add(hash);
                        joinRequests.joined(hash);
                        TLRPC.Chat chat = ((TLRPC.TL_chatInviteAlready) response).chat;
                        MessagesController.getInstance(account).putChat(chat, false);
                        JoinRequests.muteAndArchive(account, JoinRequests.inputPeer(chat), "channel " + chat.title, once);
                    } else if (response != null && joinRequests.recentlyRequested(hash)) {
                        answered.run();
                        invitesHandled.add(hash);
                        android.util.Log.d(TAG, "join request already sent, still waiting for approval");
                        once.run();
                    } else if (response != null) {
                        joinChannel(hash, once, answered);
                    } else {
                        answered.run();
                        once.run();
                    }
                } catch (Exception e) {
                    android.util.Log.e(TAG, "checkChatInvite crash", e);
                    answered.run();
                    once.run();
                }
            })
        );
    }

    private void joinChannel(String hash, Runnable onDone, Runnable answered) {
        AtomicBoolean done = new AtomicBoolean(false);
        Runnable once = () -> { if (done.compareAndSet(false, true)) onDone.run(); };
        handler.postDelayed(() -> {
            if (!done.get()) { android.util.Log.w(TAG, "importChatInvite timeout"); once.run(); }
        }, 15000);

        joinRequests.expectAdminChats();
        TLRPC.TL_messages_importChatInvite req = new TLRPC.TL_messages_importChatInvite();
        req.hash = hash;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                answered.run();
                try {
                    if (error != null) {
                        android.util.Log.w(TAG, "importChatInvite error: " + error.text);
                        // The channel wants approval: the request is out, JoinRequests mutes
                        // and archives the channel once it's accepted.
                        if ("INVITE_REQUEST_SENT".equals(error.text)) {
                            invitesHandled.add(hash);
                            joinRequests.requestSent(hash);
                        }
                        once.run();
                        return;
                    }
                    invitesHandled.add(hash);
                    joinRequests.joined(hash);
                    TLRPC.Chat chat = extractChatFromUpdates((TLRPC.Updates) response);
                    if (chat != null) {
                        MessagesController.getInstance(account).putChat(chat, false);
                        JoinRequests.muteAndArchive(account, JoinRequests.inputPeer(chat), "channel " + chat.title, once);
                    } else {
                        once.run();
                    }
                } catch (Exception e) {
                    android.util.Log.e(TAG, "importChatInvite crash", e);
                    once.run();
                }
            })
        );
    }

    /**
     * Re-runs the same check as {@link #checkLastMessageAndProceed} (identical request params)
     * without the sendStart fallback. Used as a periodic fallback while waiting for the bot, in
     * case the push notification was missed or the MTProto connection wasn't ready when the bot
     * replied.
     */
    public void pollForNewMessage() {
        if (botPeer == null || dialogId == 0) return;

        // Use identical parameters to checkLastMessageAndProceed so the request
        // is treated the same way by both client and server.
        TLRPC.TL_messages_getHistory req = new TLRPC.TL_messages_getHistory();
        req.peer        = botPeer;
        req.limit       = 1;
        req.offset_id   = 0;
        req.offset_date = 0;
        req.add_offset  = 0;
        req.max_id      = 0;
        req.min_id      = 0;
        req.hash        = 0;

        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                try {
                    if (!(response instanceof TLRPC.messages_Messages)) return;
                    ArrayList<TLRPC.Message> msgs = ((TLRPC.messages_Messages) response).messages;
                    if (msgs.isEmpty()) return;
                    TLRPC.Message raw = msgs.get(0);
                    android.util.Log.d(TAG, "poll: id=" + raw.id + " out=" + raw.out
                        + " today=" + isToday(raw.date)
                        + " entities=" + (raw.entities != null ? raw.entities.size() : "null"));
                    if (raw.out) return;
                    MessagesController.getInstance(account).putUsers(((TLRPC.messages_Messages) response).users, false);
                    MessageObject msgObj = new MessageObject(account, raw, false, false);
                    // Events → matches; access-required → join channels (once per edit);
                    // other buttons (mini apps, refresh) → shown to the user.
                    handleMessage(msgObj);
                } catch (Exception e) {
                    android.util.Log.e(TAG, "poll", e);
                }
            })
        );
    }

    private static TLRPC.Chat extractChatFromUpdates(TLRPC.Updates updates) {
        if (updates instanceof TLRPC.TL_updates) {
            ArrayList<TLRPC.Chat> chats = ((TLRPC.TL_updates) updates).chats;
            if (chats != null && !chats.isEmpty()) return chats.get(0);
        } else if (updates instanceof TLRPC.TL_updatesCombined) {
            ArrayList<TLRPC.Chat> chats = ((TLRPC.TL_updatesCombined) updates).chats;
            if (chats != null && !chats.isEmpty()) return chats.get(0);
        }
        return null;
    }
}
