package org.telegram.tv.bot;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * What comes after joining the bot's channels, per account, beyond the screen that joined
 * them (it closes as soon as the matches open):
 * <ul>
 * <li>join requests (channels that want approval): remembered until accepted, checked for
 *     about 5 minutes after sending and again at every start. Once accepted the channel is
 *     muted and archived.</li>
 * <li>chats opened by the admins of those channels: Telegram lets them write to whoever asked
 *     to join, and the bot's channels use it for spam. Telegram marks those chats in the peer
 *     settings with the channel's title ({@code request_chat_title}: the bar "manages X, a
 *     channel you asked to join"). They're muted and archived too: the ones that write while
 *     the app is open after a request and, at the starts in the week after joining a
 *     channel, the bots among the recent chats (the ones that wrote with the app closed).</li>
 * </ul>
 * Main thread only.
 */
public final class JoinRequests implements NotificationCenter.NotificationCenterDelegate {

    private static final String TAG = "JoinRequests";
    private static final String PREFS = "telestream_join_requests";
    /** Waits before each check of a new join request: about 5 minutes in all. */
    private static final int[] CHECKS_MS =
        {2_000, 3_000, 5_000, 10_000, 20_000, 30_000, 60_000, 60_000, 60_000, 60_000};
    /** A request sent less than this ago isn't sent again (Telegram would make it wait). */
    private static final long RESEND_AFTER_MS = 24L * 60 * 60 * 1000;
    /** A request not accepted in a week is forgotten. */
    private static final long FORGET_AFTER_MS = 7L * 24 * 60 * 60 * 1000;
    /** Admins can write for 5 minutes after a request: watched a bit longer. */
    private static final long ADMIN_CHATS_WINDOW_MS = 10 * 60 * 1000;
    /** Recent chats looked at, at the starts in the week after joining a channel. */
    private static final int RECENT_CHATS = 100;
    private static final long SCAN_AFTER_JOIN_MS = 7L * 24 * 60 * 60 * 1000;

    private static final JoinRequests[] instances = new JoinRequests[UserConfig.MAX_ACCOUNT_COUNT];

    public static JoinRequests get(int account) {
        if (instances[account] == null) instances[account] = new JoinRequests(account);
        return instances[account];
    }

    private final int account;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Invite hashes being checked after sending, so each is watched once. */
    private final Set<String> watched = new HashSet<>();
    /** User chats already looked at, so each costs one request per process. */
    private final Set<Long> checkedChats = new HashSet<>();
    private final Runnable stopWatchingChats = this::stopWatchingChats;
    private long botDialogId;
    private boolean watchingChats;

    private JoinRequests(int account) {
        this.account = account;
    }

    // ─── Called by BotSession ──────────────────────────────────────────────────

    /** At every start of the bot flow: checks the pending requests and the recent chats. */
    public void onSessionStart(long botDialogId) {
        this.botDialogId = botDialogId;
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> e : pending().entrySet()) {
            String hash = e.getKey();
            if (now - e.getValue() > FORGET_AFTER_MS) {
                Log.d(TAG, "join request not accepted in a week: forgotten");
                forget(hash);
            } else if (!watched.contains(hash)) {
                check(hash, accepted -> {});
            }
        }
        if (now - prefs().getLong("last_join_" + account, 0) < SCAN_AFTER_JOIN_MS) scanRecentChats();
    }

    /** True if a join request for this invite went out recently and isn't accepted yet. */
    public boolean recentlyRequested(String hash) {
        Long sent = pending().get(hash);
        return sent != null && System.currentTimeMillis() - sent < RESEND_AFTER_MS;
    }

    /** Right before importChatInvite: if the channel wants approval, its admins may write. */
    public void expectAdminChats() {
        prefs().edit().putLong("last_join_" + account, System.currentTimeMillis()).apply();
        if (!watchingChats) {
            watchingChats = true;
            NotificationCenter.getInstance(account).addObserver(this, NotificationCenter.didReceiveNewMessages);
        }
        handler.removeCallbacks(stopWatchingChats);
        handler.postDelayed(stopWatchingChats, ADMIN_CHATS_WINDOW_MS);
    }

    /** importChatInvite answered INVITE_REQUEST_SENT. */
    public void requestSent(String hash) {
        SharedPreferences.Editor ed = prefs().edit();
        Map<String, Long> p = pending();
        p.put(hash, System.currentTimeMillis());
        ed.putStringSet(key(), encode(p)).apply();
        watch(hash, 0);
    }

    /** The account is in the channel of this invite. */
    public void joined(String hash) {
        forget(hash);
    }

    /** Mutes forever and archives a chat, channel or user. {@code label} is for the log. */
    public static void muteAndArchive(int account, TLRPC.InputPeer peer, String label, Runnable onDone) {
        TL_account.updateNotifySettings muteReq = new TL_account.updateNotifySettings();
        TLRPC.TL_inputNotifyPeer inp = new TLRPC.TL_inputNotifyPeer();
        inp.peer = peer;
        muteReq.peer = inp;
        TLRPC.TL_inputPeerNotifySettings ns = new TLRPC.TL_inputPeerNotifySettings();
        ns.flags |= 4; // mute_until field is present
        ns.mute_until = Integer.MAX_VALUE;
        muteReq.settings = ns;

        ConnectionsManager.getInstance(account).sendRequest(muteReq, (r, muteError) -> {
            TLRPC.TL_folders_editPeerFolders archiveReq = new TLRPC.TL_folders_editPeerFolders();
            TLRPC.TL_inputFolderPeer fp = new TLRPC.TL_inputFolderPeer();
            fp.peer = peer;
            fp.folder_id = 1;
            archiveReq.folder_peers.add(fp);
            ConnectionsManager.getInstance(account).sendRequest(archiveReq, (response, error) ->
                AndroidUtilities.runOnUIThread(() -> {
                    Log.d(TAG, label + " — mute: " + (muteError != null ? muteError.text : "OK")
                        + ", archive: " + (error != null ? error.text : "OK"));
                    if (onDone != null) onDone.run();
                })
            );
        });
    }

    public static TLRPC.InputPeer inputPeer(TLRPC.Chat chat) {
        if (chat instanceof TLRPC.TL_channel || chat instanceof TLRPC.TL_channelForbidden) {
            TLRPC.TL_inputPeerChannel p = new TLRPC.TL_inputPeerChannel();
            p.channel_id  = chat.id;
            p.access_hash = chat.access_hash;
            return p;
        }
        TLRPC.TL_inputPeerChat p = new TLRPC.TL_inputPeerChat();
        p.chat_id = chat.id;
        return p;
    }

    // ─── Join requests ─────────────────────────────────────────────────────────

    private void watch(String hash, int attempt) {
        if (attempt == 0 && !watched.add(hash)) return;
        if (attempt >= CHECKS_MS.length) {
            watched.remove(hash);
            Log.d(TAG, "join request not accepted yet: checked again at the next start");
            return;
        }
        handler.postDelayed(() -> check(hash, accepted -> {
            if (Boolean.FALSE.equals(accepted)) watch(hash, attempt + 1);
            else watched.remove(hash);
        }), CHECKS_MS[attempt]);
    }

    /**
     * Checks an invite. {@code done} gets true if the account is in (the channel is then muted
     * and archived), false if the request is still waiting, null if checking stopped (link
     * gone, flood wait, no network: a request still remembered is checked at the next start).
     */
    private void check(String hash, Consumer<Boolean> done) {
        TLRPC.TL_messages_checkChatInvite req = new TLRPC.TL_messages_checkChatInvite();
        req.hash = hash;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (response instanceof TLRPC.TL_chatInviteAlready) {
                    TLRPC.Chat chat = ((TLRPC.TL_chatInviteAlready) response).chat;
                    MessagesController.getInstance(account).putChat(chat, false);
                    forget(hash);
                    muteAndArchive(account, inputPeer(chat), "join request accepted: " + chat.title, null);
                    done.accept(true);
                } else if (response != null) {
                    done.accept(false);
                } else {
                    String err = error != null ? error.text : "no response";
                    if (err != null && err.startsWith("INVITE_HASH")) forget(hash); // expired or invalid
                    Log.w(TAG, "join request check: " + err);
                    done.accept(null);
                }
            })
        );
    }

    private SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private String key() {
        return "pending_" + account;
    }

    /** Pending requests: invite hash → when it was sent. Stored as "millis:hash". */
    private Map<String, Long> pending() {
        Map<String, Long> p = new LinkedHashMap<>();
        Set<String> stored = prefs().getStringSet(key(), null);
        if (stored == null) return p;
        for (String s : stored) {
            int i = s.indexOf(':');
            if (i <= 0) continue;
            try {
                p.put(s.substring(i + 1), Long.parseLong(s.substring(0, i)));
            } catch (NumberFormatException ignored) {
            }
        }
        return p;
    }

    private static Set<String> encode(Map<String, Long> p) {
        Set<String> out = new HashSet<>();
        for (Map.Entry<String, Long> e : p.entrySet()) out.add(e.getValue() + ":" + e.getKey());
        return out;
    }

    private void forget(String hash) {
        Map<String, Long> p = pending();
        if (p.remove(hash) != null) prefs().edit().putStringSet(key(), encode(p)).apply();
    }

    // ─── Chats opened by the admins ────────────────────────────────────────────

    private void stopWatchingChats() {
        if (!watchingChats) return;
        watchingChats = false;
        NotificationCenter.getInstance(account).removeObserver(this, NotificationCenter.didReceiveNewMessages);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void didReceivedNotification(int id, int acc, Object... args) {
        if (id != NotificationCenter.didReceiveNewMessages || acc != account) return;
        long dialogId = (Long) args[0];
        if (!DialogObject.isUserDialog(dialogId) || dialogId == botDialogId) return;
        if (args.length > 2 && Boolean.TRUE.equals(args[2])) return; // scheduled messages
        boolean incoming = false;
        for (MessageObject m : (ArrayList<MessageObject>) args[1]) {
            if (!m.isOut()) { incoming = true; break; }
        }
        if (!incoming || !checkedChats.add(dialogId)) return;
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(dialogId);
        if (!(peer instanceof TLRPC.TL_inputPeerSelf)) checkAdminChat(peer);
    }

    /**
     * The bots among the recent chats of the main list: catches admin chats that arrived while
     * no one was watching (app closed right after a request). Only bots, to leave the user's
     * chats with people alone: those are looked at only while watching after a request.
     */
    private void scanRecentChats() {
        TLRPC.TL_messages_getDialogs req = new TLRPC.TL_messages_getDialogs();
        req.limit = RECENT_CHATS;
        req.offset_peer = new TLRPC.TL_inputPeerEmpty();
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (!(response instanceof TLRPC.messages_Dialogs)) {
                    Log.w(TAG, "recent chats: " + (error != null ? error.text : "no response"));
                    return;
                }
                TLRPC.messages_Dialogs res = (TLRPC.messages_Dialogs) response;
                int bots = 0;
                for (TLRPC.Dialog d : res.dialogs) {
                    if (!(d.peer instanceof TLRPC.TL_peerUser)) continue;
                    long userId = d.peer.user_id;
                    if (userId == botDialogId || checkedChats.contains(userId)) continue;
                    TLRPC.User user = null;
                    for (TLRPC.User u : res.users) {
                        if (u.id == userId) { user = u; break; }
                    }
                    if (user == null || !user.bot) continue;
                    checkedChats.add(userId);
                    bots++;
                    TLRPC.TL_inputPeerUser peer = new TLRPC.TL_inputPeerUser();
                    peer.user_id = userId;
                    peer.access_hash = user.access_hash;
                    checkAdminChat(peer);
                }
                Log.d(TAG, "recent chats: " + res.dialogs.size() + ", bots checked: " + bots);
            })
        );
    }

    /** Mutes and archives the chat if it's one opened by the admin of a channel we asked to join. */
    private void checkAdminChat(TLRPC.InputPeer peer) {
        TLRPC.TL_messages_getPeerSettings req = new TLRPC.TL_messages_getPeerSettings();
        req.peer = peer;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (!(response instanceof TLRPC.TL_messages_peerSettings)) {
                    Log.w(TAG, "peer settings: " + (error != null ? error.text : "no response"));
                    return;
                }
                TLRPC.PeerSettings s = ((TLRPC.TL_messages_peerSettings) response).settings;
                if (s == null || s.request_chat_title == null) return;
                muteAndArchive(account, peer, "chat of an admin of " + s.request_chat_title, null);
            })
        );
    }
}
