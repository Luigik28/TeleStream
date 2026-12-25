# TeleStream

App Android TV per guardare le partite in streaming offerte dal bot Telegram
`@CherryStreaming_cbot` (Cherry Sport). È un fork di DrKLO/Telegram ridotto
al solo modulo TV: della libreria Telegram si usano login, MTProto e il
contenitore delle mini app; l'interfaccia è tutta nostra. La stessa APK
gira anche sui telefoni, con le schermate adattate al tocco (vedi "Sul
telefono").

I testi della UI sono in italiano, scritti direttamente nel codice.

## Moduli
- `TMessagesProj` — libreria Telegram (Java + nativo via CMake/NDK). Il
  codice è identico all'upstream tranne `messenger/BuildVars.java` (`APP_ID`
  e `APP_HASH` nostri): non modificarla per esigenze della TV, se si può fare
  nell'app. Della libreria la TV usa poco: il resto lo toglie la build, da
  fuori (vedi "Libreria ridotta")
- `TMessagesProj_Modules/` — moduli di terze parti della libreria: `webrtc`,
  `jlatexmath` e `media` (fork di media3, build inclusa)
- `TMessagesProj_AppTV` — l'app TV, unico modulo applicativo

L'obiettivo è tenere repo e app più leggeri possibile: dall'upstream si
prende solo quello che serve a compilare l'app TV (vedi "Aggiornamenti da
upstream"). Gli altri moduli (App, AppStandalone, AppHuawei, AppHockeyApp,
AppTests) sono stati rimossi.

## Come funziona l'app
Il bot non ha un'API: si comporta come con un utente sul telefono, e l'app
fa al posto suo quello che farebbe l'utente.

1. **Avvio e login** — `login/TvLaunchActivity` (LEANBACK_LAUNCHER) mostra
   la splash e va a `activity/TvMainActivity` se l'account è attivo,
   altrimenti a `login/TvLoginActivity` (login con QR code:
   `exportLoginToken` + zxing).
   - metodo secondario, dal pulsante "Accedi con il numero di telefono":
     numero (`auth.sendCode`), codice (`auth.signIn`), e la password della
     verifica in due passaggi se l'account ce l'ha (`account.getPassword`,
     poi `auth.checkPassword` con `SRPHelper`). La password la chiede anche
     dopo il QR (`SESSION_PASSWORD_NEEDED`). Prende il posto della schermata
     del QR, che intanto si ferma; BACK torna indietro di un passo. Come
     upstream: `cleanup(false)` prima di `sendCode` e nel codice i token
     salvati degli accessi e delle uscite precedenti (`logout_tokens`), così
     lo stesso account può rientrare senza codice. Lasciando la password le
     chiavi si rifanno (`cleanup(true)`): il server terrebbe la connessione in
     attesa della password
   - prima di decidere carica gli account (`login/Accounts.loadAll()`, cioè
     `UserConfig.loadConfig()` di ognuno): la libreria lo fa solo quando crea
     `ConnectionsManager`, qualche secondo dopo l'avvio, perché
     `ApplicationLoader.postInitApplication()` nella TV non parte (upstream
     lo chiama `LaunchActivity`; chiamarlo avvierebbe push, sincronizzazione
     account, widget e dettatura, che la TV non ha)
   - più account: la libreria tiene ogni account in uno spazio suo (4, con
     configurazione e connessione separate) e quello in uso in
     `UserConfig.selectedAccount`, salvato con lo spazio 0. Telegram ne
     permette 3, 4 con un account Premium. `login/Accounts` li carica, trova
     lo spazio libero e cambia account (`switchTo`: `selectedAccount`, poi
     `TvMainActivity` in un task nuovo, quindi bot e partite ripartono con
     l'account scelto; le schermate leggono `selectedAccount` quando nascono).
     `TvLoginActivity` lavora sullo spazio di `EXTRA_ACCOUNT`; un account già
     sulla TV non si collega due volte (QR: `except_ids`; numero: confronto
     con gli altri account prima di `sendCode`) e la TV passa a quello.
     L'uscita (`performLogout`) toglie solo l'account in uso: la libreria
     sceglie da sola il prossimo, e `TvLaunchActivity` continua con quello o
     va al login
   - `TvLoginActivity` non chiede mai il token del QR se l'account è attivo:
     da una sessione autorizzata Telegram risponde `AUTH_RESTART` e chiude la
     sessione (`AUTH_KEY_UNREGISTERED`), e la TV va riconnessa col telefono
   - splash, icona (`drawable/ic_telestream.xml`, con le sfumature in
     `drawable-v24/`: i gradienti nei vector vogliono l'API 24) e banner
     (`drawable-xhdpi/tv_banner.png`, 640x360) hanno i colori delle partite:
     sfondo `#080B13` con l'alone rosso in alto a destra e quello blu in basso
     a sinistra, accento `#FF4D67`. L'aeroplanino della splash vola fin sopra
     quello dell'icona (stessa misura e posizione); con le animazioni
     disattivate (opzioni sviluppatore) si vede subito l'ultimo fotogramma
   - sotto il nome, nella splash e nel banner, "powered by" con il logo di
     Cherry Sports (`drawable-nodpi/cherry_sports_logo.png`, 247x112):
     ritagliato da un fotogramma della diretta, dove compare in alto a destra
2. **Connessione al bot** — `TvMainActivity` con `bot/BotSession`:
   - risolve il bot e legge l'ultimo messaggio: se è il messaggio degli
     eventi di oggi apre subito le partite, altrimenti manda `/start` (anche
     se la chat con il bot non c'è: un account che non l'ha mai usato, o che
     l'ha eliminata)
   - prima di `/start` controlla che il bot non sia bloccato sull'account
     (`users.getFullUser`): eliminando la chat del bot, Telegram propone
     anche di bloccarlo, e allora `/start` non arriva (`YOU_BLOCKED_USER`,
     che `SendMessagesHelper` non segnala). Lo sblocca (`contacts.unblock`),
     come il pulsante "Riavvia" di Telegram, poi manda `/start`
   - messaggio "accesso richiesto" con i link dei canali come pulsanti: per
     ognuno, anche con ✅, l'app controlla il link (`checkChatInvite`). Se
     l'account c'è già silenzia e archivia il canale, altrimenti si iscrive e
     poi silenzia e archivia. Il ✅ del bot non basta: resta anche dopo che il
     canale è stato lasciato, e compare già quando la richiesta d'iscrizione
     è partita. Ogni link si controlla una volta per sessione, mai due volte
     insieme: il bot manda più versioni del messaggio in pochi secondi, con
     gli stessi canali, e Telegram fa aspettare (anche minuti) i controlli e
     le richieste ripetute dello stesso link
   - canali che vogliono l'approvazione (`INVITE_REQUEST_SENT`) e chat dei
     loro admin: `bot/JoinRequests`, uno per account, che continua anche dopo
     la chiusura di `TvMainActivity`. Le richieste restano salvate finché
     sono accettate (dimenticate dopo una settimana): controllate per circa 5
     minuti dopo l'invio e poi a ogni avvio; appena accettate il canale viene
     silenziato e archiviato. Nelle 24 ore dopo l'invio non si rimandano
   - gli admin di quei canali possono scrivere a chi chiede di entrare, e lo
     fanno per spam. Telegram segna quelle chat con il titolo del canale
     (`request_chat_title` di `messages.getPeerSettings`: la barra "amministra
     X, un canale a cui hai richiesto l'accesso"). L'app le silenzia e le
     archivia: quelle che scrivono nei 10 minuti dopo un'iscrizione, con l'app
     aperta, e, agli avvii nella settimana dopo un'iscrizione, i bot tra le
     ultime 100 chat. Le chat con le persone le guarda solo in quei 10
     minuti, quando arriva un messaggio
   - verifica: il bot chiede di aprire una mini app che vuole un telefono, poi
     di premere "🔒 SBLOCCA 🔒". L'app apre la mini app da sola in modalità
     auto-close (`webapp/TvWebAppActivity`, che si finge un telefono), la
     chiude appena caricata e preme il pulsante callback. Tutto da sola: il
     messaggio della verifica non si mostra mai all'utente. Il bot manda più
     versioni del messaggio in pochi secondi, anche fuori ordine: le più
     vecchie si ignorano, quelle che arrivano con la mini app aperta (o in
     apertura) non la riaprono, e alla chiusura si preme il pulsante della
     più recente. La verifica di una versione aspetta che i suoi canali siano
     a posto. Se dopo lo sblocco il bot in 10 s non passa agli eventi né
     manda una versione nuova, la verifica si ripete. Al massimo 4 aperture
     per sessione; oltre, "Verifica non riuscita" con "Riprova", che riparte
     da capo. Le risposte del bot ai pulsanti premuti dall'app (per esempio
     "Prima devi unirti ai canali") vanno solo nel log
   - il bot modifica il messaggio in "📌 EVENTI IN PROGRAMMA" con il pulsante
     "📺 WEB APP": `TvMainActivity` apre `webapp/TvMatchesActivity` e si
     chiude, così BACK dalle partite esce dall'app
   - i messaggi arrivano da `NotificationCenter` (`didReceiveNewMessages`,
     `replaceMessagesObjects` per le modifiche), con un polling ogni 3 s di
     riserva; dopo 90 s senza risposta compare "Riprova"
   - l'extra `EXTRA_RESTART_BOT` manda `/start` anche se gli eventi di oggi
     ci sono già (serve quando l'accesso della mini app scade)
   - `bot/MessageParser` riconosce i tipi di messaggio ed estrae i pulsanti
     (`BotAction`: web app, link a mini app, callback, URL)
3. **Partite** — `TvMatchesActivity` è la schermata principale: la mini app
   delle partite a tutto schermo con sopra l'interfaccia TV disegnata da
   `assets/webapp/matches_tv.js` (vedi sotto). Il pulsante ⚙ apre
   `activity/TvSettingsActivity`: in alto gli account della TV come schede
   con la foto (OK su quello in uso apre l'info, su un altro lo rende in uso,
   "Aggiungi account" finché Telegram lo permette), sotto "Info account" ed
   "Esci da questo account" (conferma in `activity/ConfirmDialog`). "Nascondi
   risultati" / "Mostra risultati" toglie i punteggi da schede e banner, non i
   minuti (`Preferences`, vale per il dispositivo; allo script arriva con
   `__tvHideScores` in `onResume` e quando parte). Colori e
   pulsanti in comune in `ui/TvStyle`, come la schermata delle partite (i
   pulsanti diventano bianchi col focus). Le foto degli altri account si
   scaricano con la loro connessione (`ImageReceiver.setCurrentAccount`).
   L'info account è una scheda (`activity/AccountInfoDialog`), con la
   foto del profilo caricata dalla libreria (`BackupImageView`: `ImageLoader`
   prepara da solo le sue cartelle, anche senza `postInitApplication()`) e il
   profilo riletto da Telegram all'apertura (`users.getUsers` con
   `inputUserSelf`)

**Niente avvisi dei messaggi** (`MessageAlerts`): la libreria notificherebbe i
messaggi dell'account e ne metterebbe il numero sull'icona (visto su un POCO
con Android 12; da 13 in su manca il permesso delle notifiche). All'avvio e in
`TvMainActivity`, per ogni spazio: `dismissDate` al massimo, storie e
`badgeNumber` spenti nelle preferenze `Notifications<n>`, solo su quel
dispositivo; e via quello che era già comparso.

**Info problemi** (`activity/ProblemsDialog`, dati in `Problems`): versione,
dispositivo, Android, WebView, spazio libero, se si aggiorna da sola e gli
ultimi 4 problemi con l'ora (i ripetuti contati), da fotografare e mandare.
Si apre dalle Impostazioni e, quando il bot non risponde o la verifica non
riesce, da un pulsante sotto "Riprova": lì alle Impostazioni non si arriva.
Resta tutto sul dispositivo. Ci vanno solo frasi fisse, codici e nomi di
classi: mai il messaggio di un'eccezione, account, link o titoli delle
partite. Registra crash (`watchCrashes`: tipo dell'errore e punto del codice,
per questo `proguard-tv.pro` tiene leggibili le nostre classi), bot e
verifica, accesso alle partite rifiutato, streaming che non parte o si ferma
(`tv_problem` dallo script), decoder bloccato, aggiornamenti non riusciti.

Package `org.telegram.tv` in `TMessagesProj_AppTV/src/main/java`; inoltre
`org.telegram.messenger.ApplicationLoaderImpl` (application id per la libreria,
e all'avvio `LogCleanup`).

## Sul telefono
Una sola APK: `ui/Device.isTv()` (modalità TV di `UiModeManager` o
`FEATURE_LEANBACK`) decide. Sulla TV non cambia niente; su telefono e tablet:
- avvio: `TvLaunchActivity` ha anche la categoria `LAUNCHER`; icona
  adattiva `drawable-anydpi-v26/ic_launcher.xml` (sfondo e TV di
  `ic_telestream`, rimpicciolita per la maschera del launcher); sotto
  Android 8 resta `ic_telestream`
- `Device.setUpScreen()` dopo `setContentView`: barre di sistema visibili
  (il tema è a tutto schermo per la TV), contenuto sotto le barre (da
  Android 15 è obbligatorio) con il padding di barre, notch e tastiera
  sulla vista radice; login, bot, impostazioni e mini app in verticale.
  `Device.thisDevice()` per i testi che nominano il dispositivo ("questa TV",
  "questo telefono")
- login (`layout/activity_tv_login_phone.xml`, stesse viste): prima il
  numero (il codice arriva in Telegram sullo stesso telefono), il QR è il
  secondo metodo (va inquadrato con un altro dispositivo). BACK sul numero
  esce, sul QR torna al numero
- mini app: tutto schermo, senza `PhoneSpoof` (è già un telefono) né
  puntatore; i link si aprono (browser o app Telegram), ma solo entro 10 s
  da un tocco, come fa Telegram. I link del bot in `TvMainActivity` pure
- partite: `TvMatchesActivity` mette `window.__tsTouch` prima di
  `matches_tv.js`, che passa alla modalità touch (vedi sotto); con
  `tv_state` in `player` il telefono va in orizzontale, senza barre e con lo
  schermo acceso, altrimenti gira libero. BACK (gesto) arriva sempre allo
  script con `__tvKey('back')`
- impostazioni e schede: in colonna, schede degli account più piccole e
  scorrevoli di lato, pulsanti a tutta larghezza, niente suggerimenti dei
  tasti. I pulsanti hanno anche lo stato premuto
- Android 16+ con targetSdk 36 non manda più `KEYCODE_BACK` né
  `onBackPressed` per il gesto indietro: serve l'`OnBackInvokedCallback`, che
  le schermate registrano già

## Aggiornamenti (`update/`)
L'app si aggiorna dalle release di GitHub (`Luigik28/TeleStream`): gli APK
pubblicati sono firmati con la stessa chiave, quindi Android li installa
sopra e account e impostazioni restano.
- la versione dell'app è `versionName` in `TMessagesProj_AppTV/build.gradle`
  (nel codice `Updater.VERSION`), il tag della release senza la "v".
  `versionCode` resta quello della libreria (7421), uguale in ogni build. La
  libreria manda `versionName` a Telegram, che lo mostra tra i dispositivi;
  al sito del bot arriva invece la versione di Telegram (`PhoneSpoof`).
  **Prima di pubblicare una release va alzata**, il tag è "v" + `VERSION` e l'APK va tra gli asset. Con un
  suffisso ("1.1.0-beta2") è una versione di prova e riceve anche le
  pre-release; senza, solo le release stabili. Una versione con il
  suffisso vale come prova anche se la release è stata pubblicata senza
  segnarla come pre-release (`findNewer`): per errore si installerebbe da
  sola su tutti i dispositivi. Confronto: prima i numeri,
  poi una versione senza suffisso viene dopo la stessa con il suffisso, e
  nei suffissi i numeri contano come numeri (`beta10` > `beta9` > `beta`)
- **prima la beta, poi la stabile**, perché gli aggiornamenti si installano
  da soli. La Sharp tiene una versione con il suffisso, quindi riceve anche
  le pre-release; la Sony e i telefoni solo le stabili:
  1. `VERSION` "X.Y.Z-beta1", test (vedi "Test"), release con `gh release
     create vX.Y.Z-beta1 --prerelease -R Luigik28/TeleStream`
  2. la Sharp si aggiorna da sola: lista, una partita, impostazioni, e
     "Info problemi" senza voci nuove. Se qualcosa non va, `beta2`
  3. `VERSION` "X.Y.Z", nient'altro di diverso, e release normale. La
     riceve anche la Sharp, che resta sulla stabile: alla prova successiva la
     beta le va installata con adb, poi riceve le altre da sola
- controllo: `api.github.com/repos/Luigik28/TeleStream/releases`, senza
  chiave (60 richieste l'ora per IP). La release lo fa da sola in
  `TvMatchesActivity` quando compare la lista, al massimo ogni 12 ore dopo
  un controllo riuscito, e propone l'aggiornamento solo sulla lista, mai
  durante una partita. In Impostazioni "Cerca aggiornamenti" (anche nella
  debug, che verrebbe sostituita dall'APK pubblicato) e la versione in basso
- `SilentUpdate`: da Android 12, se TeleStream può installare app, l'app si
  aggiorna senza la conferma di Android (`USER_ACTION_NOT_REQUIRED`). Quella
  trovata da sola si scarica in silenzio e si installa quando l'utente lascia
  l'app dalla lista o dalle impostazioni (HOME, BACK, TV spenta): mai durante
  una partita o un accesso, perché installare chiude l'app. Alla riapertura
  un messaggio dice la versione. Da "Cerca aggiornamenti" la domanda resta e
  l'installazione è immediata. Se manca il permesso, Android è più vecchio, o
  Android chiede comunque la conferma (`silent_refused_by`: quella versione
  non riprova), si passa da `UpdateDialog` e dall'installazione di Android
- `UpdateDialog`: la domanda ("Più tardi" / "Aggiorna"), il download con la
  barra (in `cache/update/`; controlla dimensione, SHA-256 del `digest` che
  GitHub dà per ogni asset e nome del pacchetto), poi l'installazione di
  Android: `ACTION_VIEW` con `UpdateFileProvider` e il permesso
  `REQUEST_INSTALL_PACKAGES`, che il manifest prima toglieva. L'Intent parte
  dall'application context, perché `TvWebAppActivity.startActivity()`
  fermerebbe gli Intent verso altre app
- la prima volta Android chiede di consentire a TeleStream di installare
  app. Sulla Sharp "Impostazioni" apre l'elenco di tutte le app (TeleStream
  va cercata e attivata) e, tornando indietro, l'installazione si chiude:
  per questo il dialogo resta aperto con "Installa". A installazione finita
  la schermata di Android mostra `org.telegram.messenger.ApplicationLoaderImpl`
  con l'icona generica al posto di TeleStream

## Mini app sulla TV (`webapp/`)
`TvWebAppActivity` ospita il `BotWebViewContainer` della libreria
(`ui/web`) e ne implementa il `Delegate`: se upstream cambia quell'interfaccia
o il comportamento del contenitore, qui va adeguato.
- `PhoneSpoof`: la verifica del bot accetta solo telefoni. User agent con
  "Mobile Safari" e Samsung SM-S911B (Android 14), client hints mobile, e uno
  script a document start con touch, `pointer: coarse` e schermo 360x640
- `DpadCursor`: puntatore mosso con il D-PAD, OK tocca, ai bordi scorre
- `TvDarkTheme`: palette scura passata come `theme_params` alla mini app
- modalità normale: pagina dentro un "telefono" scalato con testo di aiuto a
  lato. `isTvLayout()` (usato da `TvMatchesActivity`): tutto schermo, senza
  cornice né puntatore
- auto-close (verifica): indipendente dal contenuto, perché la pagina può
  cambiare. Dopo `web_app_ready` resta aperta almeno 4 s e finché finisce il
  caricamento, al massimo 15 s; se non è mai pronta chiude dopo 25 s, se la
  richiesta fallisce subito. La pagina non si vede: è coperta da una
  schermata "Verifica in corso…" uguale a quella di `TvMainActivity`, senza
  animazioni nel passaggio. Coperta, non nascosta: per Android e per la
  pagina resta visibile (un WebView invisibile può smettere di disegnare e la
  pagina può accorgersene). Oggi la pagina di verifica rimanda a una pagina
  pubblicitaria esterna
- i link che la mini app chiede di aprire non vengono seguiti (sulla TV non
  c'è dove aprirli; sul telefono sì, vedi "Sul telefono"). Oltre a quelli del
  bridge, il contenitore apre da sé con un Intent (`Browser.openUrl`) le
  pagine che la mini app apre in una nuova finestra (`window.open`,
  `target=_blank`) e i link `tel:`: `TvWebAppActivity.startActivity()` li
  ferma tutti tranne le nostre schermate. Senza, la pubblicità della pagina
  di verifica faceva comparire sulla TV "Apri con" (browser, Mediaset
  Infinity) sopra "Verifica in corso…"
- bridge "TeleStreamTvBridge": uno script a document start avvolge
  `TelegramWebviewProxy.postEvent`; gli eventi `tv_*` arrivano a
  `onTvEvent()` della sottoclasse
- `getSettings().setMediaPlaybackRequiresUserGesture`: il contenitore lo
  mette a true a ogni pagina e lo toglie solo con un tocco. Sulla TV lo
  toglie `TvMatchesActivity` alla pressione di un tasto, se no il video
  resta in pausa
- in debug `SharedConfig.debugWebView` abilita il debug remoto del WebView
- non loggare mai initData: gli URL si loggano senza fragment (`stripFragment`).
  Lo stesso per il token del login con QR e per numero, codice e password del
  login col telefono (`TvLoginActivity`). Ma nella debug la libreria
  (`FileLog.dumpResponseAndRequest`, tag `MTProto`) scrive ogni richiesta per
  intero, con initData, numero e codice: i log della debug non vanno
  condivisi. Nella release no (`DEBUG_PRIVATE_VERSION` è false)
- i file di log della libreria (`logs/` nella cartella esterna dell'app:
  due a ogni avvio della debug, più i dump della memoria) la libreria non
  li cancella mai: sulla Sharp erano arrivati a 178 MB in tre settimane.
  `LogCleanup`, all'avvio, nella debug tiene gli ultimi 3 giorni e nella
  release, che non scrive log, cancella quelli lasciati da una debug. I dump
  della memoria (`*_heap.hprof`, 43 MB) li cancella sempre: nella debug li
  scrive l'`ANRDetector` della libreria quando il thread principale resta
  fermo 5 s, e sulla Sharp, al primo avvio dopo un'installazione, il dump
  stesso blocca l'app per 17 s e Android la chiude per ANR

### Interfaccia delle partite (`assets/webapp/matches_tv.js`)
La mini app è di terzi (cherrytelegram.app/telegram-app/app-free) e può
cambiare in qualsiasi momento: lo script non legge l'HTML per i dati, ma
osserva le risposte JSON di `fetch`/XHR della pagina e la pilota cliccando i
suoi pulsanti, con alternative per testo quando gli id non ci sono.
- API viste finora: `/telegram-app/bootstrap` (POST, `Authorization: tma
  <initData>`), `/telegram-app/eventi-free` (lista: `canale`, `competizione`
  con emoji dello sport, `data`, `live`, `titolo`),
  `/telegram-app/stream-free?canale=` (link HLS; `&metadata_only=1` per
  aggiornare), `/telegram-app/viewers-count?canale=`
- player JW Player 8 (`jwplayer('jw-container')`); a tutto schermo con
  `setFullscreen(true)`, altrimenti con una classe CSS nostra
- elementi della pagina usati: `#open-event-list-btn` ("Eventi"),
  `#refresh-events-btn`, `#event-panel-refresh`, `#restart-stream-btn`,
  `.event-play-btn` con aria-label "Riproduci <titolo>"
- UI in uno shadow root chiuso su `<tv-ui>`. Stati: boot, list (griglia "In
  diretta" / "Più tardi", filtri per sport, Aggiorna, Pagina originale, ⚙),
  starting, player (banner, cambio partita con CH+/CH−, striscia con OK,
  ripresa automatica se il video si blocca), error
- modalità `tv` (tasti allo script) o `pointer` (pagina originale col
  puntatore: MENU o "Pagina originale"; ci va da sola se dopo 20 s non ha
  visto eventi, e lato nativo se lo script non si fa vivo in 15 s)
- modalità touch (telefono, `window.__tsTouch`): classe `touch` sulla radice
  e CSS per lo schermo stretto (griglia a una colonna in verticale,
  pulsanti in alto solo icona sotto i 600 px, niente numeri né
  suggerimenti dei tasti), scorrimento nativo invece delle trasformazioni,
  nessun focus. I tocchi passano da `onTap`: scheda → `activate`, nel player
  un tocco mostra o nasconde il banner con Pausa, l'audio (solo icona, per
  non allungare il banner: silenzia e riattiva), Cambia evento (striscia
  scorrevole) e Tutti gli eventi; "Annulla" all'avvio, "Riprova" sull'errore.
  Il silenzio vale per la sessione e si rimette a ogni streaming
  (`setMuted`, con `setMute` di JW Player): JW Player da solo se lo
  ricorderebbe anche nei giorni dopo. Sulla TV c'è il tasto del telecomando
  Tirando giù la lista dall'inizio si aggiorna, come con Aggiorna (`setUpPull`:
  scende un cerchio come in Android, che gira finché arriva la lista o
  scadono i 15 s). `<tv-ui>` prende i tocchi solo qui (sulla TV ha
  `pointer-events:none`). Striscia, banner e toast nascosti (opacità 0) hanno
  `pointer-events:none`: la striscia chiusa copriva metà del video e i
  pulsanti del banner
- errore di decodifica all'avvio (`MEDIA_ERR_DECODE` sul video della
  pagina): può essere lo streaming (una partita, magari per poco) o il
  decoder video del dispositivo bloccato fino a un riavvio. Sulla Sharp,
  accesa da 8 giorni, il driver non partiva più (`MI_VIDEO_Start Failed`
  nel log di sistema) con nessuna partita, anche riaprendo l'app; il
  riavvio l'ha sistemata. Dalla pagina i due casi sono uguali, quindi lo
  script ferma la pagina e manda `tv_decode_error`; dopo 3,5 s (il tempo
  di rilasciare il decoder) `webapp/DecoderCheck` avvia da solo il decoder
  H.264 con un fotogramma generato nel codice (grigio, 1280x720, come gli
  streaming) e risponde con `__tvDecoderCheck`:
  - `failed` (errore del decoder due volte di fila): schermata "La TV (Il
    telefono) non riesce più a riprodurre video" con l'invito a staccarla
    dalla corrente, perché lo standby del telecomando non la riavvia (la
    Sharp era accesa da 8 giorni). OK torna alla lista
  - `works` o `unsure` (decoder occupato, nessun fotogramma in tempo): la
    partita si riprova una volta; al secondo errore "Questo evento non si
    riesce a riprodurre"
  - circa 8 s invece dei 30 di "Lo streaming non parte", che resta per gli
    altri casi (rete, canale spento); senza risposta in 20 s, quello
- protocollo:
  - JS → nativo: `tv_mode`, `tv_state` (stato e modalità, a ogni
    `setState`), `tv_logo`, `tv_games`, `tv_toast`, `tv_settings`,
    `tv_reopen`, `tv_access_error`, `tv_play`, `tv_decode_error`, `tv_problem`,
    `tv_log`
  - nativo → JS: `window.__tvKey(nome, repeat)` (true se il tasto è stato
    usato), `__tvSetMode(m)`, `__tvLogo(squadra, url)`, `__tvGames(dati)`,
    `__tvDecoderCheck(risultato)`
  - i nomi dei tasti li assegna `TvMatchesActivity.keyName()`
- accesso rifiutato (`START_PARAM_EXPIRED`, `INITDATA_EXPIRED`,
  `INITDATA_MISSING`…): `tv_reopen` torna a `TvMainActivity`, con
  `restart_bot` per i codici `START_PARAM_*`. Lo fa da solo al massimo una
  volta ogni 3 minuti, poi aspetta OK
- loghi, risultato e minuto: la mini app non li dà. Lo script manda
  `tv_games` con le partite di calcio e basket (quelle in diretta ogni 30 s,
  le altre una volta, per i loghi) e `ui/MatchInfoLoader` le cerca sugli
  scoreboard JSON pubblici di ESPN
  (`site.api.espn.com/apis/site/v2/sports/<sport>/<lega>/scoreboard?dates=`,
  giorno di New York; senza chiave ma non documentati: se cambiano, le
  partite restano con le iniziali e senza risultato). Calcio: la lega se
  `LEAGUES` riconosce la competizione, poi `soccer/all`; basket: solo NBA (e
  WNBA). Una partita è quella giusta se coincidono entrambe le squadre, o una
  e l'orario. I nomi italiani ("Inter", "Bayern Monaco", "Germania")
  diventano inglesi con la tabella di `ui/TeamNames`
  - loghi: la versione ESPN per sfondi scuri (il logo nero della Juventus
    diventa bianco), ridimensionata da `a.espncdn.com/combiner`; lo script
    prova gli URL in ordine. Per le squadre che ESPN non ha resta
    `ui/TeamLogoLoader` (TheSportsDB v1), che dalla TV risponde 403
  - risultato e minuto nelle schede (lista e striscia) e nel banner del
    player; dopo 3 minuti senza aggiornamenti spariscono. Il video può
    essere in ritardo sul risultato
- localStorage della pagina: `tv_team_logos` (cache dei loghi),
  `tv_last_watched` (ultima partita vista), `tv_auto_reopen` (ultima
  riapertura automatica)

## Problemi noti
- TheSportsDB risponde HTTP 403 a ogni richiesta dalla TV, quindi le squadre
  che ESPN non ha (sport diversi da calcio e NBA) restano con le iniziali.
  Causa non ancora trovata.
- Il login col numero di telefono è provato sulla Sharp con un account senza
  verifica in due passaggi: numero, codice arrivato nell'app Telegram, poi
  bot e partite; e un numero non valido (`PHONE_NUMBER_INVALID`). Non ancora:
  la password (anche dopo il QR), il codice per SMS o chiamata, l'accesso
  senza codice con i token salvati.
- Più account: provati sulla Sharp con un solo account vero (schede, aggiunta
  fino al QR dello spazio 1, numero già sulla TV che riporta a quell'account,
  conferma d'uscita annullata). Non ancora: un secondo account, il cambio tra
  due account, l'uscita con più account collegati.
- La ripartenza con `restart_bot` (accesso della mini app scaduto) non è
  ancora stata provata. La verifica completa sì (bot appena resettato:
  `/start`, iscrizione ai canali, verifica, sblocco, partite), con la debug
  sulla Sharp. Da zero, con la chat del bot eliminata e il bot bloccato:
  sblocco, `/start`, canali, verifica e partite in 20 s, sulla Sharp. Non
  ancora: un account che non ha mai usato il bot. Canali, provati sulla Sharp dopo averli lasciati tutti: tutti
  e 5 vogliono l'approvazione. Il bot ne ha accettati 4 in pochi secondi e la
  1.1.0 li ha silenziati e archiviati (stesso controllo, ora in
  `JoinRequests`); con la debug i canali già con ✅ silenziati e archiviati,
  la richiesta del quinto salvata, e la chat dell'admin di un canale trovata
  all'avvio tra le ultime chat e archiviata. Non ancora: una chat di admin
  che scrive con l'app aperta, una richiesta accettata a un avvio successivo.
  Verifica senza il messaggio del bot: provata con due `/start` di fila
  (due versioni, una fuori ordine): una sola apertura, la versione vecchia
  ignorata, sblocco e partite. Quel giorno, dopo molte prove, Telegram ha
  fatto aspettare i controlli dei link fino a 26 s. Non ancora: la verifica
  ripetuta dopo lo sblocco senza risposta, "Verifica non riuscita"
- Della libreria ridotta, sulla Sharp sono provati avvio, lista partite,
  riproduzione, impostazioni, logout, login con QR, uscita (con la release)
  e la verifica col bot (con la debug). Non ancora: chiamata in arrivo.
- Telefono: provati sul Galaxy A55 (debug) avvio dal launcher, splash, login
  col numero e codice, QR, BACK nel login, bot fino alle partite, lista
  (filtri, scorrimento, scheda non ancora iniziata, orizzontale a due
  colonne), pagina originale e ritorno, impostazioni, info account,
  conferma d'uscita, aggiornamento tirando giù la lista, player (avvio,
  orizzontale senza barre e con lo schermo acceso, tocco che mostra e
  nasconde il banner, Pausa e Riprendi, "Tutti gli eventi", audio: silenzio,
  cambio partita ancora in silenzio, audio riattivato). Non ancora: la
  striscia "Cambia evento" (serve più di una partita in diretta), la
  verifica del bot sul telefono, l'errore d'accesso, un tablet.
- Aggiornamento senza conferme: provato sulla Sharp con una release che si
  credeva la 1.1.9: uscita dalla lista con HOME e con BACK, uscita durante
  una partita (non installa), "Cerca aggiornamenti", permesso tolto (torna il
  popup). Non ancora: un telefono, la Sony, Android che chiede comunque
- Aggiornamenti: provati sulla Sharp con una debug che si credeva più
  vecchia: controllo automatico sulla lista, dialogo, download, permesso
  per le app sconosciute, installazione della 1.1.0-beta pubblicata sopra,
  app riaperta con l'account ancora collegato; "Cerca aggiornamenti" con
  l'ultima versione. Con la release (R8): dalla 1.1.0 alla 1.2.0 pubblicata.
  Non ancora: un telefono, un download interrotto o non valido.
- Errore di decodifica: provato sulla Sharp con errori finti lanciati dalla
  pagina (DevTools): la prova del decoder decodifica il fotogramma sul chip
  della TV (`OMX.MS.AVC.Decoder`), la partita riprovata parte; due errori
  danno il messaggio sulla partita; la risposta `failed` (finta) mostra la
  schermata del riavvio e OK torna alla lista. Non ancora: la prova del
  decoder con il decoder davvero bloccato (non si riproduce a comando: si
  vedrà dal log `DecoderCheck` la prossima volta), un telefono, la Sony.

## Test
`TMessagesProj_AppTV/src/test`, sul computer e senza dispositivi (circa mezzo
minuto da zero): vanno eseguiti prima di ogni release.
```
./gradlew :TMessagesProj_AppTV:testDebugUnitTest --max-workers=2
```
- `UpdaterTest`: confronto delle versioni e quale release riceve chi
- `MessageParserTest`: messaggi del bot (eventi, accesso richiesto, link). Se
  il bot cambia formato, aggiungere qui il messaggio nuovo, con link inventati
- `MatchInfoLoaderTest`: abbinamento delle partite con quelle di ESPN
- `ProblemsTest`: elenco dei problemi, crash senza il messaggio
Android qui è finto (`returnDefaultValues`): `MessageParser` riceve
`TLRPC.Message` e non `MessageObject` proprio per potersi provare così.
Interfaccia, bot vero e video si provano sulla Sharp.

## Libreria ridotta (`TMessagesProj_AppTV/slim/`)
Quello che la TV non usa della libreria lo togliamo dalla build senza
modificare `TMessagesProj`, così i merge da upstream non danno conflitti.
- codice nativo: `slim/library.gradle`, applicato a `:TMessagesProj` dal
  `build.gradle` principale, non costruisce `libtwidget.so` e passa a CMake
  `CMAKE_PROJECT_INCLUDE=slim/native.cmake`. Quel file parte al primo
  `project()` (quello di libyuv, all'inizio di `jni/CMakeLists.txt`) e, con
  `cmake_language(DEFER)`, alla fine del file toglie da `tmessages` sorgenti e
  librerie di questi gruppi: chiamate (WebRTC, tgcalls, tde2e), widget HTML,
  dettatura, evidenziazione del codice, wallet, media (GIF e video con FFmpeg,
  VPX, dav1d, messaggi vocali, sticker animati, intro, OCR del passaporto).
  Il resto si compila come upstream
- `slim/stubs.c`: versioni weak delle funzioni che `JNI_OnLoad` (`jni.c`)
  chiama nei sorgenti tolti
- un gruppo si rimette togliendolo da `TELESTREAM_SLIM_GROUPS`. Se dopo un
  merge un sorgente o una libreria delle liste non c'è più, CMake si ferma e
  dice quale
- i metodi `native` dei gruppi tolti restano in Java: chiamarli dà
  `UnsatisfiedLinkError`. Va bene finché la TV non apre quelle funzioni;
  quelle che partono comunque (dettatura all'avvio, indirizzi del wallet nei
  testi) upstream le protegge già con `try/catch`
- manifest: i componenti della libreria che la TV non usa (chiamate, servizi
  in background, widget, sincronizzazione account…) si tolgono con
  `tools:node="remove"` e il nome completo. Con `.Nome` il manifest della TV
  legge `org.telegram.messenger.tv.Nome` e non toglie niente. Togliere
  `VoIPService` è necessario: senza il codice delle chiamate una chiamata in
  arrivo farebbe crashare l'app, mentre un servizio non dichiarato Android
  semplicemente non lo avvia
- asset e librerie: in `TMessagesProj_AppTV/build.gradle`
  `ignoreAssetsPattern` scarta gli asset delle funzioni tolte (widget,
  grammatiche, OCR, modelli 3D, font LaTeX, modello di ML Kit) e `packaging`
  la libreria nativa di ML Kit (`liblanguage_id_l2c_jni.so`). `emoji.pack`
  resta: se manca, `EmojiPack` lancia un errore che `Emoji.loadEmoji` non
  intercetta
- Java: lo riduce R8 nella release, con le regole di upstream. Le schermate di
  Telegram restano in parte, perché le classi centrali (`MessagesController`,
  `MediaController`, `ConnectionsManager`) le richiamano: tagliarle vorrebbe
  dire modificare la libreria
- dimensioni: APK release 29 MB (installata sulla TV circa 31 MB), debug
  circa 55 MB. Con la libreria intera la debug era 98 MB (143 MB installata)

## Aggiornamenti da upstream
Il remote `upstream` punta a https://github.com/DrKLO/Telegram.git e serve
per gli aggiornamenti di `TMessagesProj` (fix di sicurezza, novità
Telegram). Sync manuale, solo se chiesto esplicitamente, su un branch
separato. Ultimo merge: 13.4.6 (7421).

Si importa solo quello che serve a compilare l'app TV. Al merge vanno tolti
(i conflitti "modify/delete" su queste cose si risolvono con la cancellazione):
- i moduli rimossi e il `Dockerfile`
- i test: `TMessagesProj/src/test`, `TMessagesProj/jni/voip/tests`, e
  `jni/voip/tools`
- in `TMessagesProj/jni/prebuild` (librerie native già compilate, che la
  build linka) le versioni x86/x86_64 di `lib/` e `include/`, e gli script e
  i metadati per ricompilare quello che non teniamo in sorgente
  (`build_rust_bundle.sh`, `build_sqlite.sh`, `build_twidget_rust.sh`,
  `RUST_BUNDLE_COMMITS`, `twidget_rust/COMMITS`)
- i sorgenti Rust: `jni/rust-bundle`, `jni/twidget/rust`, e
  `jni/twidget/client` tranne `client/include/twidget_client.h`, che serve
  alla build
- i submodule che servono solo a ricompilare `prebuild/`: `mtproto-engine`,
  `tinyasr`, `third_party/sqlite`, `twidget/twidget`,
  `twidget/widget-sandbox`, `twidget/nova-safe`, `wallet-engine`

Prima di togliere un submodule o una cartella nuova, controllare che nessun
`CMakeLists.txt`/`*.cmake` di `TMessagesProj/jni` la usi (per esempio
`tinylid/include`, `tlottie/include` e `libsrtp`/`sframe` di voip servono).

Il resto:
- `BuildVars.java`: tenere `APP_ID` e `APP_HASH` nostri
- `build.gradle` principale: limita le ABI della libreria ad ARM
  (`project(':TMessagesProj') { … abiFilters … }`), perché `prebuild/` ha solo
  le librerie ARM; così `TMessagesProj/build.gradle` resta come upstream
- `buildSrc/.../TelegramBuildAppPlugin.kt` ha un adattamento nostro
  (commenti "TeleStream"): senza flavor "minApi" non disattiva la variante
  debug e non tocca il version code. Va mantenuto
- Git considera `TMessagesProj_AppTV/build.gradle` derivato da quello di
  AppStandalone, quindi le modifiche di upstream lì arrivano come conflitti:
  vanno portate a mano, tenendo le parti della TV (niente flavor, ABI solo
  ARM, `applicationId`, dipendenze leanback/zxing/webkit)
- `androidx.webkit` nell'app deve avere la stessa versione della libreria
  (la libreria lo dichiara `implementation`, quindi l'app lo ridichiara)
- dopo il merge, controllare che `webapp/` compili e che la mini app si apra
  ancora (vedi `BotWebViewContainer` sopra)
- dopo il merge, la build dice se le liste di `slim/native.cmake` sono da
  aggiornare. Controllare anche se il manifest della libreria ha componenti
  nuovi da togliere (vedi "Libreria ridotta")

## Ambiente di sviluppo
In locale su Mac mini (Apple Silicon M6, 12 core, 16 GB RAM, SSD 228 GB,
macOS 27). IDE: Android Studio con il plugin Claude Code (si usa anche
VS Code).

### Toolchain
Fornita da Android Studio, non ci sono JDK o SDK installati a parte:
- JDK: per Gradle si usa il JBR 21 in
  `~/Library/Java/JavaVirtualMachines/jbr-21.0.11` (in Android Studio:
  Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK).
  Il JBR incluso in Android Studio è un JDK 25
- Android SDK: `~/Library/Android/sdk` (path in `local.properties`, ignorato
  da git)
- componenti SDK: `platforms;android-36`, `build-tools;36.0.0`,
  `ndk;27.2.12479018`, `cmake;3.22.1`, `platform-tools`

### Versioni fissate
Allineate all'upstream (Telegram 13.4.6): non aggiornarle senza chiedere, e
non accettare l'AGP Upgrade Assistant che Android Studio propone all'apertura.
- Gradle 9.9.2 (wrapper), Android Gradle Plugin 9.5.2, Kotlin plugin 2.2.10
- Java 17 (source/target), con desugaring
- compileSdk / targetSdk 36, minSdk 23, build-tools 36.0.0
- NDK 27.2.12479018, CMake 3.22.1, ABI solo `arm64-v8a` e `armeabi-v7a`

### Stringhe e risorse
Dalla 13.x upstream non usa più le stringhe come risorse Android: il plugin
`org.telegram.build-app-plugin` (in `buildSrc`) impacchetta i
`values*/strings.xml` della libreria e dell'app come asset `.pack` letti da
`LocaleController`, e in release li scarta dalle risorse. Quindi:
- i testi sono scritti direttamente nel codice (oggi l'app non ha
  `strings.xml`); se se ne aggiungono, si leggono solo con `LocaleController.getString(...)`,
  mai con `getString()`/`setText(R.string...)` di Android o
  `android:text="@string/..."` nei layout (lì solo `tools:text`)
- R non transitivo: stringhe della libreria in `org.telegram.messenger.R`,
  quelle TV in `org.telegram.messenger.tv.R`
- `app_name` (usata dal manifest) sta in `res/values/app_name.xml`
- le schermate sono quasi tutte costruite in codice; layout XML solo per
  splash e login
- tema `TvTheme` (parent `Theme.Leanback`, l'unico uso di leanback);
  `TvTheme.Matches` (sfondo `#080B13`) per splash, bot e partite, così il
  passaggio dall'una all'altra non lampeggia

### Primo setup
I submodule vanno inizializzati prima di aprire il progetto: senza, il sync
Gradle fallisce (`settings.gradle` include `TMessagesProj_Modules/jlatexmath`
e `TMessagesProj_Modules/media`) e mancano i sorgenti nativi (webrtc,
tgcalls, td, gli header di ffmpeg e boringssl, ecc.).

    git submodule update --init --recursive --depth=1

In Android Studio si apre la cartella radice del repo (Open, non Import).

## Comandi
Nel terminale, anche in quello di Android Studio, `JAVA_HOME` non è
impostato e `adb` non è nel PATH:

    export JAVA_HOME="$HOME/Library/Java/JavaVirtualMachines/jbr-21.0.11/Contents/Home"
    export PATH="$HOME/Library/Android/sdk/platform-tools:$PATH"
    ./gradlew :TMessagesProj_AppTV:assembleDebug

Il `gradle.properties` di upstream dà a Gradle 8 GB e build parallele: su
questo Mac (16 GB, con altre cose accese) la compilazione nativa può finire
la memoria. In quel caso:

    ./gradlew :TMessagesProj_AppTV:assembleDebug --max-workers=4 -Dorg.gradle.jvmargs="-Xmx4g -XX:MaxMetaspaceSize=1g"

La release passa da R8, che vuole più memoria:

    ./gradlew :TMessagesProj_AppTV:assembleRelease --max-workers=2 -Dorg.gradle.jvmargs="-Xmx6g -XX:MaxMetaspaceSize=1g"

Varianti: debug, release, nessun product flavor. APK in
`TMessagesProj_AppTV/build/outputs/apk/<variante>/`. Entrambe firmano con
`TMessagesProj/config/release.keystore`, credenziali `RELEASE_*` in
`gradle.properties`.

Dopo modifiche a `matches_tv.js`: `node --check` sul file prima della build.

## Test sulla TV e sul telefono
TV di test, in rete locale con il debug di rete attivo nelle opzioni
sviluppatore (IP attuali, possono cambiare):

| TV | IP | Android |
|---|---|---|
| Sony BRAVIA (BRAVIA_BF1) | 192.168.1.74 | 12 (API 31) |
| Sharp AQUOS (AQUOS_TVE21F) | 192.168.1.191 | 14 (API 34) |

In comune: WebView 158 (la Sharp 159 dal 18/12/2026), solo armeabi-v7a
(32 bit), schermo 4K ma 1920x1080 a densità 320 per le app (la pagina della
mini app vede 960x540 px CSS).
Quindi la variante arm64-v8a delle librerie native non è provata su
nessuna TV di test.

Telefono di test: Samsung Galaxy A55 (SM-A556B), Android 17 (API 37), solo
arm64-v8a (qui si prova quella variante), 1080x2340 a densità 480 (360x780
dp), collegato via USB (con `adb -s` il seriale che dà `adb devices`). Lì
`adb exec-out screencap` funziona; per toccare: `adb shell input tap x y` (pixel veri, 1080x2340) e
`adb shell uiautomator dump` per le coordinate dei pulsanti. Per provare
l'orizzontale senza girarlo: `adb shell wm user-rotation lock 1`, poi
`wm user-rotation free` e `settings put system user_rotation 0` (rotazione
automatica di nuovo attiva).

Con più TV collegate, ogni comando adb vuole `-s <ip>:5555`:

    adb connect <ip-tv>:5555
    adb -s <ip-tv>:5555 install -r TMessagesProj_AppTV/build/outputs/apk/debug/TMessagesProj_AppTV-debug.apk
    adb -s <ip-tv>:5555 shell am start -W --user 0 -n org.telegram.messenger.tv/org.telegram.tv.login.TvLaunchActivity

Al primo `adb connect` da un Mac nuovo la TV chiede di autorizzare il debug
("Consentire il debug USB?"): finché non si conferma sul televisore adb la
vede come `unauthorized`. Dopo l'install il primo `am start` a volte non
porta l'app in primo piano: ripeterlo. Dopo l'`adb connect` la TV compare
anche nel selettore dei dispositivi di Android Studio.

- log: `adb logcat -s TvMain BotSession JoinRequests TvWebApp DecoderCheck TeamLogoLoader MatchInfoLoader`
- tasti: `adb shell input keyevent DPAD_UP|DPAD_CENTER|BACK|MENU|…`
- schermate: `adb exec-out screencap -p > file.png`. Sulla Sharp questo dà un
  file non valido (il sistema scrive una riga di testo prima del PNG): lì
  `adb shell screencap -p /sdcard/shot.png`, poi `adb pull` e `adb shell rm`
- sulla Sharp `screencap` impiega circa 5 s e rallenta l'app, e
  `screenrecord` perde fotogrammi: per un'animazione non sono affidabili.
  Lì le animazioni sono disattivate (`settings get global
  animator_duration_scale` dà 0)
- senza tasti né video, dopo circa 2 minuti la TV va nel salvaschermo
  (`dumpsys power`: `mWakefulness=Dreaming`) e le schermate mostrano quello:
  `adb shell input keyevent KEYCODE_WAKEUP`. Anche `install -r` ferma il
  video
- stack delle activity: `adb shell dumpsys activity activities`; su
  Android 12 si legge dalle righe `Hist #`, su Android 14 da
  `topResumedActivity`
- pagina della mini app (solo debug):
  `adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>` (pid
  da `adb shell pidof org.telegram.messenger.tv`), poi `chrome://inspect`
  sul Mac o un client CDP su `localhost:9222`
- in debug, MENU sulla schermata di connessione rimanda `/start` al bot
  (rifà tutta la verifica). Anche durante "Connessione…": parte appena il
  bot è trovato, quindi basta premerlo subito dopo l'avvio
