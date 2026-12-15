package org.telegram.tv.login;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.AuthTokensHelper;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.ContactsController;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaDataController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.SRPHelper;
import org.telegram.messenger.TelegramQRCodeWriter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.tv.R;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tv.activity.TvMainActivity;
import org.telegram.tv.ui.Device;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;

/**
 * TV QR login screen.
 *
 * Protocol:
 *  - TV calls exportLoginToken once to get a token (valid ~30s server-side), shows it as QR,
 *    and leaves that QR untouched on screen for its whole validity window.
 *  - Phone scans QR, calls importLoginToken (phone side) to confirm.
 *  - While the QR is shown, the TV checks confirmation status every POLL_INTERVAL_MS by calling
 *    exportLoginToken again, but only acts on the response if it's loginTokenSuccess/migrateTo —
 *    a still-pending response never changes what's on screen.
 *  - Once the token's own `expires` timestamp passes, the TV stops polling and shows a manual
 *    Refresh button instead of silently fetching/showing a new QR.
 *
 * importLoginToken is intentionally NOT called by the TV — that is the phone's method.
 *
 * Second method: the phone number (auth.sendCode, then auth.signIn with the code that Telegram
 * sends to the account's other devices or by SMS). It takes the place of the QR screen, and the
 * QR stops meanwhile. Both methods end with the two-step password if the account has one
 * (SESSION_PASSWORD_NEEDED: account.getPassword, then auth.checkPassword with SRP). The phone
 * number, the code and the password are never logged.
 *
 * On a phone (see Device) the number comes first and the QR is the second method: the QR has to
 * be scanned with another device, and Telegram's code arrives on this one.
 */
public class TvLoginActivity extends Activity implements NotificationCenter.NotificationCenterDelegate {

    /** The slot to log in (see Accounts); without it, the selected one. */
    public static final String EXTRA_ACCOUNT = "account";
    private static final String TAG = "TvLogin";
    /** How often we check whether the phone has confirmed the currently displayed QR. */
    private static final long POLL_INTERVAL_MS = 2000L;

    private int account;
    /** Another account is already on the TV: this one is added (BACK goes back to the settings). */
    private boolean addingAccount;
    private ImageView qrImageView;
    private TextView statusText;
    private Button refreshButton;

    /** Token currently shown as QR, and the second (epoch) it expires at. */
    private byte[] currentToken;
    private int tokenExpires = 0;

    /** A token fetched by a confirmation check that differs from currentToken — kept so
     *  pressing Refresh can show it immediately instead of doing another round trip. */
    private byte[] pendingToken;
    private int pendingTokenExpires = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean destroyed = false;
    private boolean loginCompleted = false;
    private int pollCount = 0;

    /** Fetches a brand-new token and displays it (initial load / after Refresh / retry-on-error). */
    private final Runnable fetchRunnable = this::pollExportToken;

    /** Fires every POLL_INTERVAL_MS while a QR is on screen, to check for confirmation. */
    private final Runnable confirmCheckRunnable = this::checkConfirmation;

    // Login with the phone number: the screen that takes the QR's place, and its step.
    private static final int STEP_NONE = 0;     // the QR is on screen
    private static final int STEP_PHONE = 1;
    private static final int STEP_CODE = 2;
    private static final int STEP_PASSWORD = 3; // also after the QR, if the account has one
    private int phoneStep = STEP_NONE;
    private View qrScreen;
    private View phoneScreen;
    private TextView phoneTitle;
    private TextView phoneText;
    private TextView phoneMessage;
    private EditText phoneInput;
    private Button phoneNext;
    private Button phoneResend;
    private Button phoneBack;
    private boolean phoneBusy;
    /** Digits only, with the country code. */
    private String phoneNumber;
    private String phoneCodeHash;
    private TLRPC.auth_SentCodeType codeType;
    private TLRPC.auth_CodeType nextCodeType;
    private TL_account.Password password;
    /** The password is asked after the QR (going back returns to it) rather than after the code. */
    private boolean passwordAfterQr;
    private Object backCallback; // android.window.OnBackInvokedCallback on API 33+
    /** On a phone: the login starts from the number, and BACK there leaves (see Device). */
    private boolean phoneFirst;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Never ask for a login token from a session that is already logged in: Telegram answers
        // AUTH_RESTART and ends the session (AUTH_KEY_UNREGISTERED). The account is loaded first
        // (the library does it only when it creates ConnectionsManager): until then it looks
        // logged out.
        Accounts.loadAll();
        account = getIntent().getIntExtra(EXTRA_ACCOUNT, UserConfig.selectedAccount);
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) account = UserConfig.selectedAccount;
        if (Accounts.isLoggedIn(account)) {
            Log.w(TAG, "account " + account + " already logged in: no login token, going to the bot");
            Accounts.select(account);
            navigateToMain();
            return;
        }
        addingAccount = !Accounts.loggedIn().isEmpty();
        Log.d(TAG, "login of account " + account + (addingAccount ? " (adding one)" : ""));
        phoneFirst = !Device.isTv(this);
        setContentView(phoneFirst ? R.layout.activity_tv_login_phone : R.layout.activity_tv_login);
        Device.setUpScreen(this, true);
        qrImageView = findViewById(R.id.qr_image);
        statusText = findViewById(R.id.status_text);
        refreshButton = findViewById(R.id.refresh_button);
        refreshButton.setOnClickListener(v -> onRefreshPressed());

        // Strings come from LocaleController, not from Android resources (see the layout).
        this.<TextView>findViewById(R.id.tv_title).setText(addingAccount
            ? "Aggiungi un account" : LocaleController.getString(org.telegram.messenger.R.string.AuthAnotherClient));
        this.<TextView>findViewById(R.id.login_steps).setText((phoneFirst
                ? "1. Apri Telegram su un altro telefono o tablet\n" : "1. Apri Telegram sul telefono\n")
            + "2. Vai in Impostazioni → Dispositivi\n"
            + "3. Tocca «Collega dispositivo desktop»\n"
            + "4. Inquadra questo codice QR");
        refreshButton.setText(LocaleController.getString(org.telegram.messenger.R.string.Refresh));

        setUpPhoneLogin();

        // Fallback: if the session is authorized via a server push we may have missed
        NotificationCenter.getInstance(account).addObserver(this, NotificationCenter.mainUserInfoChanged);

        if (phoneFirst) {
            showStep(STEP_PHONE);
        } else {
            statusText.setText(LocaleController.getString(org.telegram.messenger.R.string.Loading));
            pollExportToken();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Keep the (pre-login) connection active while this screen is visible — otherwise
        // ConnectionsManager treats it as backgrounded and throttles/pauses the connection,
        // delaying our confirmation polling by many seconds. Same call the official
        // LoginActivity makes for its own not-yet-authenticated account.
        ConnectionsManager.getInstance(account).setAppPaused(false, false);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ConnectionsManager.getInstance(account).setAppPaused(true, false);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.mainUserInfoChanged && !loginCompleted) {
            if (account == this.account && UserConfig.getInstance(account).isClientActivated()) {
                Log.d(TAG, "mainUserInfoChanged: session active, navigating");
                Accounts.select(account);
                AndroidUtilities.runOnUIThread(this::navigateToMain);
            }
        }
    }

    /**
     * Fetches a fresh token via exportLoginToken and shows it as QR right away.
     * Used for the initial load, for a manual Refresh with no usable pending token, and to
     * retry after a transient error.
     */
    private void pollExportToken() {
        if (destroyed || loginCompleted) return;
        handler.removeCallbacks(fetchRunnable);
        handler.removeCallbacks(confirmCheckRunnable);

        TLRPC.TL_auth_exportLoginToken req = new TLRPC.TL_auth_exportLoginToken();
        req.api_id = BuildVars.APP_ID;
        req.api_hash = BuildVars.APP_HASH;
        req.except_ids = Accounts.otherUserIds(account);

        pollCount++;
        Log.d(TAG, "exportLoginToken call #" + pollCount);

        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (destroyed || loginCompleted) return;
                if (phoneStep != STEP_NONE && !(response instanceof TLRPC.TL_auth_loginTokenSuccess)) return;

                String rt = response != null
                    ? response.getClass().getSimpleName()
                    : ("error=" + (error != null ? error.text : "null"));
                Log.d(TAG, "exportLoginToken #" + pollCount + " → " + rt);

                if (response instanceof TLRPC.TL_auth_loginTokenSuccess) {
                    statusText.setText("Login rilevato! Completamento…");
                    onAuthSuccess((TLRPC.TL_auth_loginTokenSuccess) response);

                } else if (response instanceof TLRPC.TL_auth_loginToken) {
                    TLRPC.TL_auth_loginToken t = (TLRPC.TL_auth_loginToken) response;
                    pendingToken = null;
                    currentToken = t.token;
                    tokenExpires = t.expires;
                    showQr(currentToken);
                    startConfirmationLoop();

                } else if (response instanceof TLRPC.TL_auth_loginTokenMigrateTo) {
                    onMigrateTo((TLRPC.TL_auth_loginTokenMigrateTo) response);

                } else if (isPasswordNeeded(error)) {
                    askPassword(true);

                } else {
                    int floodWaitSec = parseFloodWaitSeconds(error);
                    if (floodWaitSec > 0) {
                        Log.w(TAG, "exportLoginToken → FLOOD_WAIT_" + floodWaitSec + ", backing off");
                        statusText.setText("Troppi tentativi, riprovo tra " + floodWaitSec + "s…");
                        handler.postDelayed(fetchRunnable, (floodWaitSec + 1) * 1000L);
                    } else {
                        statusText.setText("Connessione in corso… (riprovare tra 5s)");
                        handler.postDelayed(fetchRunnable, 5000L);
                    }
                }
            }),
            ConnectionsManager.RequestFlagWithoutLogin | ConnectionsManager.RequestFlagFailOnServerErrors
        );
    }

    /** Called when user presses the Refresh button after QR expiry. */
    private void onRefreshPressed() {
        refreshButton.setVisibility(View.GONE);
        long nowSec = System.currentTimeMillis() / 1000L;
        if (pendingToken != null && pendingTokenExpires > nowSec + 3) {
            // We already have a newer token from a background confirmation check: show it
            // instead of doing another round trip.
            currentToken = pendingToken;
            tokenExpires = pendingTokenExpires;
            pendingToken = null;
            showQr(currentToken);
            startConfirmationLoop();
        } else {
            pendingToken = null;
            statusText.setText(LocaleController.getString(org.telegram.messenger.R.string.Loading));
            pollExportToken();
        }
    }

    private void startConfirmationLoop() {
        handler.removeCallbacks(confirmCheckRunnable);
        handler.postDelayed(confirmCheckRunnable, POLL_INTERVAL_MS);
    }

    /**
     * Runs every POLL_INTERVAL_MS while a QR is on screen. Calls exportLoginToken purely to read
     * confirmation status: a still-pending result never changes the displayed QR — only
     * loginTokenSuccess (→ proceed) or loginTokenMigrateTo (→ DC migration) act on it. If the
     * server hands back a token different from the one on screen, or the local expiry timestamp
     * has passed, we stop polling and show the Refresh button instead of auto-refreshing.
     */
    private void checkConfirmation() {
        if (destroyed || loginCompleted || currentToken == null) return;
        long nowSec = System.currentTimeMillis() / 1000L;
        if (nowSec >= tokenExpires) {
            Log.d(TAG, "token expired locally, requiring manual refresh");
            markExpired();
            return;
        }

        Log.d(TAG, "confirmation check (token has " + (tokenExpires - nowSec) + "s left)");

        TLRPC.TL_auth_exportLoginToken req = new TLRPC.TL_auth_exportLoginToken();
        req.api_id = BuildVars.APP_ID;
        req.api_hash = BuildVars.APP_HASH;
        req.except_ids = Accounts.otherUserIds(account);

        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (destroyed || loginCompleted) return;
                if (phoneStep != STEP_NONE && !(response instanceof TLRPC.TL_auth_loginTokenSuccess)) return;
                if (response instanceof TLRPC.TL_auth_loginTokenSuccess) {
                    Log.d(TAG, "confirmation check → loginTokenSuccess!");
                    statusText.setText("Login rilevato! Completamento…");
                    onAuthSuccess((TLRPC.TL_auth_loginTokenSuccess) response);

                } else if (response instanceof TLRPC.TL_auth_loginTokenMigrateTo) {
                    Log.d(TAG, "confirmation check → loginTokenMigrateTo");
                    onMigrateTo((TLRPC.TL_auth_loginTokenMigrateTo) response);

                } else if (response instanceof TLRPC.TL_auth_loginToken) {
                    TLRPC.TL_auth_loginToken t = (TLRPC.TL_auth_loginToken) response;
                    if (Arrays.equals(t.token, currentToken)) {
                        // Still the same token: nothing to do, keep the QR as-is.
                        handler.postDelayed(confirmCheckRunnable, POLL_INTERVAL_MS);
                    } else {
                        // Server gave us a different token than the one on screen. We must not
                        // silently swap the visible QR, so treat it as expired; stash the new
                        // token so Refresh can use it without another round trip.
                        Log.d(TAG, "confirmation check → token changed, requiring manual refresh");
                        pendingToken = t.token;
                        pendingTokenExpires = t.expires;
                        markExpired();
                    }

                } else if (isPasswordNeeded(error)) {
                    Log.d(TAG, "confirmation check → two-step password needed");
                    askPassword(true);

                } else {
                    int floodWaitSec = parseFloodWaitSeconds(error);
                    if (floodWaitSec > 0) {
                        Log.w(TAG, "confirmation check → FLOOD_WAIT_" + floodWaitSec + ", backing off");
                        handler.postDelayed(confirmCheckRunnable, (floodWaitSec + 1) * 1000L);
                    } else {
                        Log.d(TAG, "confirmation check → error/null, retry");
                        handler.postDelayed(confirmCheckRunnable, POLL_INTERVAL_MS);
                    }
                }
            }),
            ConnectionsManager.RequestFlagWithoutLogin | ConnectionsManager.RequestFlagFailOnServerErrors
        );
    }

    /** Stops polling and shows the manual Refresh button; no automatic QR refresh. */
    private void markExpired() {
        handler.removeCallbacks(confirmCheckRunnable);
        qrImageView.setVisibility(View.INVISIBLE);
        statusText.setText(LocaleController.getString(org.telegram.messenger.R.string.Expired));
        refreshButton.setVisibility(View.VISIBLE);
        refreshButton.requestFocus();
    }

    /** Returns the FLOOD_WAIT_X seconds if the error is a flood-wait, -1 otherwise. */
    private static int parseFloodWaitSeconds(TLRPC.TL_error error) {
        if (error != null && error.text != null && error.text.startsWith("FLOOD_WAIT_")) {
            try {
                return Integer.parseInt(error.text.substring("FLOOD_WAIT_".length()));
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    /** Called when exportLoginToken/importLoginToken returns loginTokenSuccess — finalize session. */
    private void onAuthSuccess(TLRPC.TL_auth_loginTokenSuccess success) {
        if (loginCompleted) return;
        Log.d(TAG, "onAuthSuccess START, auth type: "
            + (success.authorization != null ? success.authorization.getClass().getSimpleName() : "null"));

        if (!(success.authorization instanceof TLRPC.TL_auth_authorization)) {
            Log.w(TAG, "Unexpected auth type, retrying");
            statusText.setText("Tipo autorizzazione inatteso, riprovare.");
            handler.postDelayed(fetchRunnable, 3000L);
            return;
        }

        completeLogin((TLRPC.TL_auth_authorization) success.authorization);
    }

    /** Saves the account and goes to the bot: the end of both the QR and the phone number. */
    private void completeLogin(TLRPC.TL_auth_authorization auth) {
        if (loginCompleted) return;
        loginCompleted = true;
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        if (phoneInput != null) hideKeyboard();

        int existing = Accounts.findUser(auth.user.id, account);
        if (existing >= 0) {
            // The account is already on the TV (except_ids should have prevented it): this new
            // session is closed, and the TV uses the one it had.
            Log.w(TAG, "account already on the TV, in slot " + existing + ": closing the new session");
            final int slot = account;
            ConnectionsManager.getInstance(slot).sendRequest(new TLRPC.TL_auth_logOut(),
                (response, error) -> ConnectionsManager.getInstance(slot).cleanup(false),
                ConnectionsManager.RequestFlagWithoutLogin);
            useExistingAccount(existing);
            return;
        }

        Log.d(TAG, "onAuthSuccess: userId=" + auth.user.id
            + ", dcId=" + ConnectionsManager.getInstance(account).getCurrentDatacenterId());

        // Save user FIRST so the session survives process death.
        // Do NOT call clearConfig() here — it wipes SharedPreferences synchronously
        // and the async re-save via doOnIdle may never fire before the process ends.
        UserConfig.getInstance(account).setCurrentUser(auth.user);
        UserConfig.getInstance(account).saveConfig(true);

        // Then reset runtime state for the new account
        ConnectionsManager.getInstance(account).setUserId(auth.user.id);
        MessagesController.getInstance(account).cleanup();
        MessagesStorage.getInstance(account).cleanup(true);

        ArrayList<TLRPC.User> users = new ArrayList<>();
        users.add(auth.user);
        MessagesStorage.getInstance(account).putUsersAndChats(users, null, true, true);
        MessagesController.getInstance(account).putUser(auth.user, false);
        ContactsController.getInstance(account).checkAppAccount();
        ConnectionsManager.getInstance(account).updateDcSettings();
        MessagesController.getInstance(account).checkPromoInfo(true);
        MessagesController.getInstance(account).loadAppConfig();
        MediaDataController.getInstance(account).loadStickersByEmojiOrName(
            AndroidUtilities.STICKERS_PLACEHOLDER_PACK_NAME, false, true);
        // As upstream: a later login with the phone number on this TV can then skip the code
        if (auth.future_auth_token != null) {
            AuthTokensHelper.saveLogInToken(auth);
        }

        Accounts.select(account);
        Log.d(TAG, "onAuthSuccess: calling navigateToMain");
        navigateToMain();
    }

    /** The account is already on this TV: it becomes the one in use. */
    private void useExistingAccount(int existing) {
        Log.d(TAG, "account already on the TV, in slot " + existing);
        Toast.makeText(this, "Questo account è già collegato " + Device.toThisDevice(this) + ": ora è quello in uso",
            Toast.LENGTH_LONG).show();
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        Accounts.switchTo(this, existing);
        finish();
    }

    private void navigateToMain() {
        Log.d(TAG, "navigateToMain: isFinishing=" + isFinishing() + " isDestroyed=" + isDestroyed());
        if (isFinishing() || isDestroyed()) return;
        Log.d(TAG, "navigating to TvMainActivity");
        startActivity(new Intent(this, TvMainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        finish();
    }

    /**
     * DC migration: exportLoginToken said the user's account is on a different DC.
     * We move the whole ConnectionsManager to the target DC, wait for the MTProto
     * handshake to complete, then send importLoginToken normally.
     * Using a DC-specific sendRequest doesn't work because CM hasn't established
     * an auth key with the target DC yet and the callback is never invoked.
     */
    private void onMigrateTo(TLRPC.TL_auth_loginTokenMigrateTo migrate) {
        Log.d(TAG, "migrating to DC " + migrate.dc_id + " — moving default DC");
        handler.removeCallbacks(confirmCheckRunnable);

        // Move the entire connection to the target DC. CM queues the subsequent
        // importLoginToken automatically until the DH key exchange completes.
        ConnectionsManager.getInstance(account).setDefaultDatacenterId(migrate.dc_id);
        sendImportLoginToken(migrate);
    }

    private void sendImportLoginToken(TLRPC.TL_auth_loginTokenMigrateTo migrate) {
        if (destroyed || loginCompleted) return;
        Log.d(TAG, "sending importLoginToken to DC" + migrate.dc_id);

        TLRPC.TL_auth_importLoginToken req = new TLRPC.TL_auth_importLoginToken();
        req.token = migrate.token;

        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) ->
            AndroidUtilities.runOnUIThread(() -> {
                if (destroyed || loginCompleted) return;
                if (phoneStep != STEP_NONE && !(response instanceof TLRPC.TL_auth_loginTokenSuccess)) return;
                String rt = response != null ? response.getClass().getSimpleName()
                    : ("error=" + (error != null ? error.text : "null"));
                Log.d(TAG, "importLoginToken DC" + migrate.dc_id + " → " + rt);
                if (response instanceof TLRPC.TL_auth_loginTokenSuccess) {
                    onAuthSuccess((TLRPC.TL_auth_loginTokenSuccess) response);
                } else if (response instanceof TLRPC.TL_auth_loginTokenMigrateTo) {
                    onMigrateTo((TLRPC.TL_auth_loginTokenMigrateTo) response);
                } else if (isPasswordNeeded(error)) {
                    askPassword(true);
                } else {
                    // No response or error: retry exportLoginToken from scratch
                    Log.w(TAG, "importLoginToken failed, retrying exportLoginToken");
                    handler.postDelayed(fetchRunnable, 3000L);
                }
            }),
            ConnectionsManager.RequestFlagWithoutLogin
        );
    }

    // ─── Login with the phone number ──────────────────────────────────────────

    private void setUpPhoneLogin() {
        qrScreen = findViewById(R.id.qr_screen);
        phoneScreen = findViewById(R.id.phone_screen);
        phoneTitle = findViewById(R.id.phone_title);
        phoneText = findViewById(R.id.phone_text);
        phoneMessage = findViewById(R.id.phone_message);
        phoneInput = findViewById(R.id.phone_input);
        phoneNext = findViewById(R.id.phone_next);
        phoneResend = findViewById(R.id.phone_resend);
        phoneBack = findViewById(R.id.phone_back);

        Button start = findViewById(R.id.phone_login_button);
        start.setText("Accedi con il numero di telefono");
        start.setOnClickListener(v -> startPhoneLogin());
        phoneNext.setOnClickListener(v -> onPhoneNext());
        phoneResend.setOnClickListener(v -> resendCode());
        // "Usa il codice QR" on the number; "Cambia numero" or the QR on the code and the password
        phoneBack.setOnClickListener(v -> {
            if (phoneStep == STEP_PHONE) showQrScreen(); else phoneGoBack();
        });
        phoneInput.setOnEditorActionListener((v, actionId, event) -> {
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) onPhoneNext();
            return true;
        });
        // The code goes by itself once it has all its digits
        phoneInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (phoneStep == STEP_CODE && !phoneBusy && codeType != null && codeType.length > 0
                        && !isWordCode() && s.toString().replaceAll("[^0-9]", "").length() == codeType.length) {
                    onPhoneNext();
                }
            }
        });
    }

    private void startPhoneLogin() {
        Log.d(TAG, "phone login");
        stopQr();
        showStep(STEP_PHONE);
    }

    /** Back to the QR, with a new token: the one on screen may have expired meanwhile. */
    private void showQrScreen() {
        Log.d(TAG, "back to the QR");
        showStep(STEP_NONE);
        hideKeyboard();
        currentToken = null;
        pendingToken = null;
        qrImageView.setVisibility(View.INVISIBLE);
        refreshButton.setVisibility(View.GONE);
        statusText.setText(LocaleController.getString(org.telegram.messenger.R.string.Loading));
        findViewById(R.id.phone_login_button).requestFocus();
        pollExportToken();
    }

    private void stopQr() {
        handler.removeCallbacks(fetchRunnable);
        handler.removeCallbacks(confirmCheckRunnable);
    }

    private void showStep(int step) {
        phoneStep = step;
        boolean phone = step != STEP_NONE;
        qrScreen.setVisibility(phone ? View.GONE : View.VISIBLE);
        phoneScreen.setVisibility(phone ? View.VISIBLE : View.GONE);
        updateBackCallback(handlesBack(step));
        if (!phone) return;

        setBusy(false);
        setMessage(null, false);
        phoneResend.setVisibility(View.GONE);
        switch (step) {
            case STEP_PHONE:
                phoneTitle.setText(!phoneFirst ? "Accedi con il numero di telefono"
                    : addingAccount ? "Aggiungi un account" : "Accedi con Telegram");
                phoneText.setText("Scrivi il numero del tuo account Telegram con il prefisso: +39 per "
                    + "l'Italia c'è già. Telegram ti manda un codice per entrare.");
                setInputType(InputType.TYPE_CLASS_PHONE);
                phoneInput.setHint("+39 333 123 4567");
                phoneInput.setText(phoneNumber != null ? "+" + phoneNumber : "+39 ");
                phoneNext.setText("Invia il codice");
                phoneBack.setText("Usa il codice QR");
                break;
            case STEP_CODE:
                phoneTitle.setText("Inserisci il codice");
                phoneText.setText(codeDescription());
                setInputType(isWordCode() ? InputType.TYPE_CLASS_TEXT : InputType.TYPE_CLASS_NUMBER);
                phoneInput.setHint(codeType != null && codeType.length > 0 && !isWordCode()
                    ? "Codice di " + codeType.length + " cifre" : "Codice");
                phoneInput.setText("");
                phoneNext.setText("Accedi");
                phoneBack.setText("Cambia numero");
                if (nextCodeType != null) {
                    phoneResend.setText(resendLabel());
                    phoneResend.setVisibility(View.VISIBLE);
                }
                break;
            case STEP_PASSWORD:
                phoneTitle.setText("Verifica in due passaggi");
                phoneText.setText(passwordDescription());
                setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                phoneInput.setHint("Password");
                phoneInput.setText("");
                phoneNext.setText("Accedi");
                phoneBack.setText(passwordAfterQr ? "Usa il codice QR" : "Cambia numero");
                break;
        }
        phoneInput.setSelection(phoneInput.length());
        phoneInput.requestFocus();
        showKeyboard();
    }

    private void setInputType(int type) {
        phoneInput.setInputType(type);
        phoneInput.setTypeface(android.graphics.Typeface.DEFAULT); // passwords switch to monospace
    }

    private void onPhoneNext() {
        if (phoneBusy || loginCompleted) return;
        switch (phoneStep) {
            case STEP_PHONE: sendCode(); break;
            case STEP_CODE: signIn(); break;
            case STEP_PASSWORD: checkPassword(false); break;
        }
    }

    /** BACK and the "Cambia numero" / "Usa il codice QR" button. */
    private void phoneGoBack() {
        switch (phoneStep) {
            case STEP_CODE:
                cancelCode();
                showStep(STEP_PHONE);
                break;
            case STEP_PASSWORD:
                // The server keeps this connection waiting for the password, whatever is asked
                // next: new keys drop the half-done login.
                Log.d(TAG, "two-step password abandoned: new keys");
                password = null;
                phoneCodeHash = null;
                ConnectionsManager.getInstance(account).cleanup(true);
                if (passwordAfterQr) showQrScreen(); else showStep(STEP_PHONE);
                break;
            case STEP_PHONE:
                if (phoneFirst) finish(); else showQrScreen();
                break;
            default: // the QR, on a phone: back to the number
                startPhoneLogin();
                break;
        }
    }

    /** Step 1: the number, and Telegram sends the code. */
    private void sendCode() {
        String digits = phoneDigits(phoneInput.getText().toString());
        if (digits.length() < 8) {
            setMessage("Il numero è troppo corto: scrivilo con il prefisso, per esempio +39 333 123 4567.", true);
            return;
        }
        int existing = Accounts.findPhone(digits, account);
        if (existing >= 0) {
            useExistingAccount(existing);
            return;
        }
        phoneNumber = digits;
        setBusy(true);
        setMessage("Invio del codice…", false);
        hideKeyboard();

        TLRPC.TL_codeSettings settings = new TLRPC.TL_codeSettings();
        addSavedTokens(settings);
        TLRPC.TL_auth_sendCode req = new TLRPC.TL_auth_sendCode();
        req.api_id = BuildVars.APP_ID;
        req.api_hash = BuildVars.APP_HASH;
        req.phone_number = digits;
        req.settings = settings;
        // As upstream's LoginActivity: a clean connection, without what the QR left pending
        ConnectionsManager.getInstance(account).cleanup(false);
        Log.d(TAG, "sendCode");
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (destroyed || loginCompleted || phoneStep != STEP_PHONE) return;
            Log.d(TAG, "sendCode → " + describe(response, error));
            setBusy(false);
            if (response instanceof TLRPC.TL_auth_sentCodeSuccess) {
                onAuthorization(((TLRPC.TL_auth_sentCodeSuccess) response).authorization);
            } else if (response instanceof TLRPC.TL_auth_sentCode) {
                onCodeSent((TLRPC.TL_auth_sentCode) response);
            } else if (response instanceof TLRPC.TL_auth_sentCodePaymentRequired) {
                setMessage("Per mandare il codice a questo numero Telegram chiede un pagamento: "
                    + "entra con il codice QR.", true);
            } else if (isPasswordNeeded(error)) {
                askPassword(false);
            } else {
                setMessage(errorText(error), true);
            }
        }), ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin
            | ConnectionsManager.RequestFlagTryDifferentDc | ConnectionsManager.RequestFlagEnableUnauthorized);
    }

    /**
     * As upstream: the tokens of earlier logins and logouts on this TV, so that Telegram can let
     * the same account in again without a code (auth.sentCodeSuccess).
     */
    private static void addSavedTokens(TLRPC.TL_codeSettings settings) {
        ArrayList<byte[]> tokens = new ArrayList<>();
        ArrayList<TLRPC.TL_auth_authorization> logins = AuthTokensHelper.getSavedLogInTokens();
        if (logins != null) {
            for (TLRPC.TL_auth_authorization t : logins) {
                if (t.future_auth_token != null && tokens.size() < 20) tokens.add(t.future_auth_token);
            }
        }
        ArrayList<TLRPC.TL_auth_loggedOut> logouts = AuthTokensHelper.getSavedLogOutTokens();
        if (logouts != null) {
            for (TLRPC.TL_auth_loggedOut t : logouts) {
                if (t.future_auth_token != null && tokens.size() < 20) tokens.add(t.future_auth_token);
            }
            AuthTokensHelper.saveLogOutTokens(logouts);
        }
        if (!tokens.isEmpty()) {
            settings.logout_tokens = tokens;
            settings.flags |= 64;
        }
    }

    private void onCodeSent(TLRPC.TL_auth_sentCode sent) {
        if (sent.type instanceof TLRPC.TL_auth_sentCodeTypeSetUpEmailRequired
                || sent.type instanceof TLRPC.TL_auth_sentCodeTypeFirebaseSms) {
            // Telegram wants an email set up, or a check this app can't do
            setMessage("Telegram non può mandare il codice a " + Device.thisDevice(this) + ": entra con il codice QR.", true);
            return;
        }
        phoneCodeHash = sent.phone_code_hash;
        codeType = sent.type;
        nextCodeType = sent.next_type;
        Log.d(TAG, "code sent: " + (codeType != null ? codeType.getClass().getSimpleName() : "?")
            + (nextCodeType != null ? ", next " + nextCodeType.getClass().getSimpleName() : ""));
        showStep(STEP_CODE);
    }

    private String codeDescription() {
        if (codeType instanceof TLRPC.TL_auth_sentCodeTypeApp) {
            return "Telegram ti ha mandato il codice nell'app, sui dispositivi dove hai già l'account: "
                + "lo trovi nella chat «Telegram».";
        }
        if (codeType instanceof TLRPC.TL_auth_sentCodeTypeSmsWord) {
            return "Ti abbiamo mandato un SMS: scrivi la parola che contiene.";
        }
        if (codeType instanceof TLRPC.TL_auth_sentCodeTypeSmsPhrase) {
            return "Ti abbiamo mandato un SMS: scrivi la frase che contiene.";
        }
        if (codeType instanceof TLRPC.TL_auth_sentCodeTypeSms) {
            return "Ti abbiamo mandato il codice con un SMS.";
        }
        if (codeType instanceof TLRPC.TL_auth_sentCodeTypeCall) {
            return "Riceverai una chiamata che ti detta il codice.";
        }
        if (codeType instanceof TLRPC.TL_auth_sentCodeTypeMissedCall
                || codeType instanceof TLRPC.TL_auth_sentCodeTypeFlashCall) {
            return "Riceverai una chiamata: il codice sono le ultime cifre del numero che chiama.";
        }
        if (codeType instanceof TLRPC.TL_auth_sentCodeTypeEmailCode) {
            String pattern = codeType.email_pattern;
            return "Ti abbiamo mandato il codice per email"
                + (pattern != null && !pattern.isEmpty() ? " (" + pattern + ")" : "") + ".";
        }
        if (codeType instanceof TLRPC.TL_auth_sentCodeTypeFragmentSms) {
            return "Il codice è su Fragment (fragment.com), nei messaggi del tuo numero anonimo.";
        }
        return "Scrivi il codice che hai ricevuto.";
    }

    private boolean isWordCode() {
        return codeType instanceof TLRPC.TL_auth_sentCodeTypeSmsWord
            || codeType instanceof TLRPC.TL_auth_sentCodeTypeSmsPhrase;
    }

    private String resendLabel() {
        if (nextCodeType instanceof TLRPC.TL_auth_codeTypeSms) return "Mandalo con un SMS";
        if (nextCodeType instanceof TLRPC.TL_auth_codeTypeCall
                || nextCodeType instanceof TLRPC.TL_auth_codeTypeFlashCall
                || nextCodeType instanceof TLRPC.TL_auth_codeTypeMissedCall) return "Chiamami";
        if (nextCodeType instanceof TLRPC.TL_auth_codeTypeFragmentSms) return "Mandalo su Fragment";
        return "Mandalo di nuovo";
    }

    private void resendCode() {
        if (phoneBusy || phoneCodeHash == null) return;
        setBusy(true);
        setMessage("Invio del codice…", false);
        TLRPC.TL_auth_resendCode req = new TLRPC.TL_auth_resendCode();
        req.phone_number = phoneNumber;
        req.phone_code_hash = phoneCodeHash;
        Log.d(TAG, "resendCode");
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (destroyed || loginCompleted || phoneStep != STEP_CODE) return;
            Log.d(TAG, "resendCode → " + describe(response, error));
            setBusy(false);
            if (response instanceof TLRPC.TL_auth_sentCode) {
                onCodeSent((TLRPC.TL_auth_sentCode) response);
            } else if (error != null && error.text != null && error.text.contains("PHONE_CODE_EXPIRED")) {
                showStep(STEP_PHONE);
                setMessage(errorText(error), true);
            } else {
                setMessage(errorText(error), true);
            }
        }), ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin);
    }

    /** Leaving the code: Telegram stops sending it (SMS, calls). */
    private void cancelCode() {
        if (phoneCodeHash == null || phoneNumber == null) return;
        TLRPC.TL_auth_cancelCode req = new TLRPC.TL_auth_cancelCode();
        req.phone_number = phoneNumber;
        req.phone_code_hash = phoneCodeHash;
        phoneCodeHash = null;
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> {},
            ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin);
    }

    /** Step 2: the code. */
    private void signIn() {
        String code = phoneInput.getText().toString().trim();
        if (!isWordCode()) code = code.replaceAll("[^0-9]", "");
        if (code.isEmpty()) {
            setMessage("Scrivi il codice.", true);
            return;
        }
        setBusy(true);
        setMessage("Accesso in corso…", false);
        hideKeyboard();
        TLRPC.TL_auth_signIn req = new TLRPC.TL_auth_signIn();
        req.phone_number = phoneNumber;
        req.phone_code_hash = phoneCodeHash;
        if (codeType instanceof TLRPC.TL_auth_sentCodeTypeEmailCode) {
            TLRPC.TL_emailVerificationCode verification = new TLRPC.TL_emailVerificationCode();
            verification.code = code;
            req.email_verification = verification;
            req.flags |= 2;
        } else {
            req.phone_code = code;
            req.flags |= 1;
        }
        Log.d(TAG, "signIn");
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (destroyed || loginCompleted || phoneStep != STEP_CODE) return;
            Log.d(TAG, "signIn → " + describe(response, error));
            setBusy(false);
            if (response instanceof TLRPC.auth_Authorization) {
                onAuthorization((TLRPC.auth_Authorization) response);
            } else if (isPasswordNeeded(error)) {
                askPassword(false);
            } else if (error != null && error.text != null && error.text.contains("PHONE_CODE_EXPIRED")) {
                phoneCodeHash = null;
                showStep(STEP_PHONE);
                setMessage(errorText(error), true);
            } else {
                setMessage(errorText(error), true);
                phoneInput.setText("");
                showKeyboard();
            }
        }), ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin);
    }

    private void onAuthorization(TLRPC.auth_Authorization auth) {
        if (auth instanceof TLRPC.TL_auth_authorization) {
            Log.d(TAG, "phone login done");
            completeLogin((TLRPC.TL_auth_authorization) auth);
        } else {
            // TL_auth_authorizationSignUpRequired: no account with this number
            phoneCodeHash = null;
            showStep(STEP_PHONE);
            setMessage("Questo numero non ha un account Telegram: crealo dall'app sul telefono.", true);
        }
    }

    /** Step 3, after the code or after the QR: the account's two-step password. */
    private void askPassword(boolean afterQr) {
        Log.d(TAG, "two-step password needed" + (afterQr ? " (after the QR)" : ""));
        passwordAfterQr = afterQr;
        stopQr();
        password = null;
        showStep(STEP_PASSWORD);
        loadPassword(false);
    }

    /** account.getPassword; with retry, it then checks the password typed (SRP_ID_INVALID). */
    private void loadPassword(boolean thenCheck) {
        setBusy(true);
        setMessage(thenCheck ? "Controllo della password…" : "Un attimo…", false);
        ConnectionsManager.getInstance(account).sendRequest(new TL_account.getPassword(), (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (destroyed || loginCompleted || phoneStep != STEP_PASSWORD) return;
            setBusy(false);
            if (response instanceof TL_account.Password) {
                password = (TL_account.Password) response;
                phoneText.setText(passwordDescription());
                setMessage(null, false);
                if (thenCheck) checkPassword(true);
            } else {
                Log.d(TAG, "getPassword → " + describe(response, error));
                setMessage(errorText(error), true);
            }
        }), ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin);
    }

    private String passwordDescription() {
        String text = "Il tuo account è protetto da una password: scrivila per entrare.";
        if (password != null && password.hint != null && !password.hint.isEmpty()) {
            text += "\nSuggerimento: " + password.hint;
        }
        return text;
    }

    private void checkPassword(boolean retried) {
        String typed = phoneInput.getText().toString();
        if (typed.isEmpty()) {
            setMessage("Scrivi la password.", true);
            return;
        }
        if (password == null) {
            loadPassword(true);
            return;
        }
        if (!(password.current_algo instanceof TLRPC.TL_passwordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow)) {
            setMessage("Telegram usa per questa password un sistema che l'app non conosce: "
                + "entra dal telefono o aggiorna l'app.", true);
            return;
        }
        setBusy(true);
        setMessage("Controllo della password…", false);
        hideKeyboard();
        final TL_account.Password current = password;
        // SRP: a few hundred ms of hashing, off the main thread (as upstream)
        Utilities.globalQueue.postRunnable(() -> {
            TLRPC.TL_passwordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow algo =
                (TLRPC.TL_passwordKdfAlgoSHA256SHA256PBKDF2HMACSHA512iter100000SHA256ModPow) current.current_algo;
            byte[] x = SRPHelper.getX(AndroidUtilities.getStringBytes(typed), algo);
            TLRPC.TL_inputCheckPasswordSRP srp = SRPHelper.startCheck(x, current.srp_id, current.srp_B, algo);
            AndroidUtilities.runOnUIThread(() -> {
                if (destroyed || loginCompleted || phoneStep != STEP_PASSWORD) return;
                if (srp == null) {
                    setBusy(false);
                    setMessage("Password sbagliata.", true);
                    return;
                }
                TLRPC.TL_auth_checkPassword req = new TLRPC.TL_auth_checkPassword();
                req.password = srp;
                Log.d(TAG, "checkPassword");
                ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
                    if (destroyed || loginCompleted || phoneStep != STEP_PASSWORD) return;
                    Log.d(TAG, "checkPassword → " + describe(response, error));
                    setBusy(false);
                    if (response instanceof TLRPC.auth_Authorization) {
                        onAuthorization((TLRPC.auth_Authorization) response);
                    } else if (!retried && error != null && "SRP_ID_INVALID".equals(error.text)) {
                        password = null;
                        loadPassword(true); // the password data changed: once more with the new
                    } else {
                        setMessage(errorText(error), true);
                        phoneInput.setText("");
                        showKeyboard();
                    }
                }), ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagWithoutLogin);
            });
        });
    }

    private static boolean isPasswordNeeded(TLRPC.TL_error error) {
        return error != null && error.text != null && error.text.contains("SESSION_PASSWORD_NEEDED");
    }

    /**
     * The number typed, as digits with the country code. Without "+" or "00" it is taken as an
     * Italian number, unless it is long enough to have its own country code.
     */
    private static String phoneDigits(String typed) {
        String t = typed.trim();
        String digits = t.replaceAll("[^0-9]", "");
        if (t.startsWith("+")) return digits;
        if (digits.startsWith("00")) return digits.substring(2);
        return digits.length() <= 10 ? "39" + digits : digits;
    }

    /** What to tell the user about an error: never the number, the code or the password. */
    private static String errorText(TLRPC.TL_error error) {
        if (error == null || error.text == null || error.code == -1000) {
            return "Telegram non risponde: controlla la connessione e riprova.";
        }
        String t = error.text;
        if (t.contains("PHONE_NUMBER_INVALID")) return "Numero non valido: controlla il prefisso e il numero.";
        if (t.contains("PHONE_NUMBER_BANNED")) return "Questo numero è stato bloccato da Telegram.";
        if (t.contains("PHONE_NUMBER_FLOOD") || t.contains("PHONE_PASSWORD_FLOOD")) {
            return "Troppi tentativi con questo numero: riprova più tardi.";
        }
        if (t.contains("PHONE_CODE_EMPTY") || t.contains("PHONE_CODE_INVALID") || t.contains("EMAIL_CODE_INVALID")) {
            return "Codice sbagliato: controllalo e riprova.";
        }
        if (t.contains("PHONE_CODE_EXPIRED")) return "Il codice è scaduto: richiedine un altro.";
        if (t.contains("PASSWORD_HASH_INVALID")) return "Password sbagliata.";
        int wait = parseFloodWaitSeconds(error);
        if (wait > 0) {
            String time = wait < 60 ? wait + " secondi"
                : wait < 3600 ? (wait + 59) / 60 + " minuti"
                : (wait + 3599) / 3600 + " ore";
            return "Troppi tentativi: riprova tra " + time + ".";
        }
        return "Telegram ha risposto con un errore (" + t + "): riprova.";
    }

    /** For the log: the response's class or the error, nothing of what was typed. */
    private static String describe(TLObject response, TLRPC.TL_error error) {
        if (response != null) return response.getClass().getSimpleName();
        return "error " + (error != null ? error.code + " " + error.text : "null");
    }

    private void setBusy(boolean busy) {
        phoneBusy = busy;
        phoneNext.setEnabled(!busy);
        phoneResend.setEnabled(!busy);
        phoneNext.setAlpha(busy ? 0.5f : 1f);
    }

    private void setMessage(String text, boolean error) {
        phoneMessage.setText(text != null ? text : "");
        phoneMessage.setTextColor(error ? 0xFFFF6B6B : 0xFF99AABB);
    }

    private void showKeyboard() {
        phoneInput.postDelayed(() -> {
            if (destroyed || phoneStep == STEP_NONE || !phoneInput.hasFocus()) return;
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(phoneInput, InputMethodManager.SHOW_IMPLICIT);
        }, 150);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(phoneInput.getWindowToken(), 0);
    }

    // BACK goes one step back in the phone login; on the first screen (the QR on a TV, the number
    // on a phone) it leaves as usual.

    private boolean handlesBack(int step) {
        return phoneFirst ? step != STEP_PHONE : step != STEP_NONE;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && handlesBack(phoneStep)) {
            phoneGoBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    /**
     * Also needed: the library's manifest enables the Android 13+ back dispatcher, which on some
     * TVs skips onKeyDown(KEYCODE_BACK) (see TvSettingsActivity), and phones with Android 16+
     * never call it. Registered only away from the first screen, so that there BACK still leaves.
     */
    private void updateBackCallback(boolean handled) {
        if (Build.VERSION.SDK_INT < 33) return;
        if (handled && backCallback == null) {
            backCallback = BackInvokedRegistration.register(this, this::phoneGoBack);
        } else if (!handled && backCallback != null) {
            BackInvokedRegistration.unregister(this, backCallback);
            backCallback = null;
        }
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

    private void showQr(byte[] token) {
        String b64 = Base64.encodeToString(token, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        String url = "tg://login?token=" + b64;
        // not the URL: its token lets whoever reads the log ask for this login
        Log.d(TAG, "token length=" + token.length + " bytes, base64 length=" + b64.length() + " chars");
        Bitmap bitmap = renderQrBitmap(url);
        if (bitmap != null) {
            qrImageView.setImageBitmap(bitmap);
            qrImageView.setVisibility(View.VISIBLE);
        }
        statusText.setText(LocaleController.getString(org.telegram.messenger.R.string.AuthAnotherClientInfo3));
    }

    private Bitmap renderQrBitmap(String content) {
        try {
            HashMap<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            hints.put(EncodeHintType.MARGIN, 0);
            return new TelegramQRCodeWriter().encode(content, 512, 512, hints, null);
        } catch (Exception e) {
            Log.e(TAG, "QR render failed", e);
            return null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        if (backCallback != null && Build.VERSION.SDK_INT >= 33) {
            BackInvokedRegistration.unregister(this, backCallback);
            backCallback = null;
        }
        NotificationCenter.getInstance(account)
            .removeObserver(this, NotificationCenter.mainUserInfoChanged);
        Log.d(TAG, "onDestroy");
    }
}
