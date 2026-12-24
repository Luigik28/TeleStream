/*
 * TeleStream — TV interface for the matches mini app.
 *
 * Injected at document start by TvMatchesActivity. It draws its own remote-friendly screen
 * on top of the mini app's page (in a shadow root, so neither side's CSS leaks into the
 * other) and drives the page from the outside:
 *
 *  - the events are read from the page's own JSON requests (fetch/XHR are observed, never
 *    changed), whatever the endpoint is called;
 *  - an event is started by clicking the page's own play button for it, so the page keeps
 *    doing its access checks, player setup and viewer counting as usual;
 *  - once the video plays, the page's player is made fullscreen.
 *
 * Nothing here depends on how the page looks. If it can't find the events, or the page
 * changes in a way that breaks a step, it steps aside and the app falls back to the
 * remote-driven pointer over the original page.
 *
 * The app sends the remote's keys to window.__tvKey(name, repeat), which returns true when
 * the key was used. Messages to the app go through the TeleStreamTvBridge listener.
 *
 * On a phone the app sets window.__tsTouch before this script: the same screens are touched
 * instead (the list scrolls, pulled down from the top it refreshes, a tap plays, a tap on the
 * video shows its controls), and they fit a narrow screen. BACK still comes from the app, through
 * __tvKey.
 */
(function () {
  'use strict';
  if (window.top !== window || window.__tvUiInstalled) return;
  window.__tvUiInstalled = true;

  // ─── Bridge to the app ───────────────────────────────────────────────────────

  function post(type, data) {
    try {
      var b = window.TeleStreamTvBridge;
      if (b) b.postMessage(JSON.stringify({
        eventType: type, eventData: data == null ? null : JSON.stringify(data), intercepted: false
      }));
    } catch (e) {}
  }

  function log(msg) { post('tv_log', { msg: String(msg) }); }
  /** For "Info problemi": fixed sentences only, no titles or links. */
  function problem(text) { post('tv_problem', { text: text }); }

  // ─── Observing the page's requests ──────────────────────────────────────────

  var lastEventsRequest = null; // { url, init } of the request that returned the events

  var origFetch = window.fetch;
  if (typeof origFetch === 'function') {
    window.fetch = function (input, init) {
      var url = typeof input === 'string' ? input : (input && input.url) || String(input);
      var p = origFetch.apply(this, arguments);
      p.then(function (res) {
        try {
          var ct = (res.headers && res.headers.get('content-type')) || '';
          if (!/json/i.test(ct)) return;
          var copy = res.clone();
          copy.json().then(function (data) {
            onJson(url, init, res.status, res.ok, data);
          }, function () {});
        } catch (e) {}
      }, function () {});
      return p;
    };
  }

  var XHR = window.XMLHttpRequest;
  if (XHR && XHR.prototype) {
    var origOpen = XHR.prototype.open;
    XHR.prototype.open = function (method, url) {
      try {
        this.__tvUrl = String(url);
        this.addEventListener('load', function () {
          try {
            var data = this.responseType === 'json' ? this.response
              : (this.responseType === '' || this.responseType === 'text') ? JSON.parse(this.responseText) : null;
            if (data) onJson(this.__tvUrl, null, this.status, this.status >= 200 && this.status < 300, data);
          } catch (e) {}
        });
      } catch (e) {}
      return origOpen.apply(this, arguments);
    };
  }

  function pathOf(url) {
    try { return new URL(url, location.href).pathname; } catch (e) { return String(url); }
  }

  function onJson(url, init, status, ok, data) {
    if (!data || typeof data !== 'object') return;
    var path = pathOf(url);
    var events = ok ? extractEvents(data, path) : null;
    if (events) {
      lastEventsRequest = { url: url, init: init };
      setEvents(events);
      return;
    }
    if (/viewer/i.test(path)) {
      var n = Number(first(data, ['active_viewers', 'viewers', 'count', 'spettatori']));
      if (isFinite(n)) setViewers(n);
      return;
    }
    if (/stream/i.test(path)) {
      onStreamInfo(url, ok, data);
      return;
    }
    if (!ok && data.code) onAccessError(data);
  }

  function first(o, keys) {
    for (var i = 0; i < keys.length; i++) {
      var v = o[keys[i]];
      if (v !== undefined && v !== null && v !== '') return v;
    }
    return null;
  }

  var TITLE_KEYS = ['titolo', 'title', 'nome', 'name', 'evento', 'partita', 'match'];
  var COMP_KEYS = ['competizione', 'competition', 'campionato', 'league', 'torneo', 'categoria', 'category'];
  var DATE_KEYS = ['data', 'date', 'datetime', 'start', 'inizio', 'orario', 'ora', 'time'];
  var LIST_KEYS = ['eventi', 'events', 'partite', 'matches', 'items', 'data', 'results', 'result'];

  /** The events in a JSON response, or null if it doesn't look like a list of events. */
  function extractEvents(data, path) {
    var list = Array.isArray(data) ? data : null;
    if (!list) {
      for (var i = 0; i < LIST_KEYS.length && !list; i++) {
        if (Array.isArray(data[LIST_KEYS[i]])) list = data[LIST_KEYS[i]];
      }
    }
    if (!list) return null;
    var hinted = /event|partit|match|palinsest|schedule|live/i.test(path);
    var events = [];
    list.forEach(function (o) {
      if (o && typeof o === 'object') {
        var e = normalizeEvent(o);
        if (e) events.push(e);
      }
    });
    if (!list.length) return hinted ? [] : null;
    if (events.length < list.length / 2) return null;
    var datedOrLive = events.every(function (e) { return e.date || e.liveKnown; });
    return hinted || datedOrLive ? events : null;
  }

  function normalizeEvent(o) {
    var title = first(o, TITLE_KEYS);
    if (typeof title !== 'string' || !title.trim()) return null;
    var liveRaw = first(o, ['live', 'isLive', 'is_live', 'in_diretta']);
    var status = String(first(o, ['stato', 'status', 'state']) || '');
    var live = liveRaw === true || liveRaw === 1 || liveRaw === 'true' || /live|diretta|in corso/i.test(status);
    var comp = String(first(o, COMP_KEYS) || '').trim();
    var date = parseDate(first(o, DATE_KEYS));
    var sport = sportOf(comp);
    return {
      key: title.trim() + '|' + (date ? date.getTime() : ''),
      title: title.trim(),
      comp: sport ? comp.slice(sport.emoji.length).replace(/^[\s️]+/, '') : comp,
      sport: sport,
      date: date,
      live: live,
      liveKnown: liveRaw !== null || !!status,
      teams: splitTeams(title.trim())
    };
  }

  /** Same reading as the page: the server's date is wall-clock time, no time zone. */
  function parseDate(v) {
    if (v === null || v === undefined || v === '') return null;
    if (typeof v === 'number') return new Date(v < 1e12 ? v * 1000 : v);
    var s = String(v).trim(), m;
    if ((m = s.match(/^(\d{4})-(\d{2})-(\d{2})[T\s](\d{2}):(\d{2})(?::(\d{2}))?/))) {
      return new Date(+m[1], m[2] - 1, +m[3], +m[4], +m[5], +(m[6] || 0));
    }
    if ((m = s.match(/^(\d{4})-(\d{2})-(\d{2})$/))) return new Date(+m[1], m[2] - 1, +m[3]);
    if ((m = s.match(/^[A-Za-z]{3},\s+(\d{1,2})\s+([A-Za-z]{3})\s+(\d{4})\s+(\d{2}):(\d{2})(?::(\d{2}))?/))) {
      var mon = 'JanFebMarAprMayJunJulAugSepOctNovDec'.indexOf(m[2]);
      if (mon >= 0 && mon % 3 === 0) return new Date(+m[3], mon / 3, +m[1], +m[4], +m[5], +(m[6] || 0));
    }
    if ((m = s.match(/^(\d{1,2})\/(\d{1,2})\/(\d{4})\s+(\d{1,2}):(\d{2})/))) {
      return new Date(+m[3], m[2] - 1, +m[1], +m[4], +m[5]);
    }
    if ((m = s.match(/^(\d{1,2})[:.](\d{2})$/))) {
      var d = new Date();
      d.setHours(+m[1], +m[2], 0, 0);
      return d;
    }
    var parsed = new Date(s);
    return isNaN(parsed.getTime()) ? null : parsed;
  }

  var SPORTS = [
    ['⚽', 'Calcio'], ['🏀', 'Basket'], ['🎾', 'Tennis'], ['🏐', 'Volley'], ['🏎', 'Motori'],
    ['🏍', 'Moto'], ['🏈', 'Football'], ['⚾', 'Baseball'], ['🏒', 'Hockey'], ['🥊', 'Combattimento'],
    ['🥋', 'Combattimento'], ['🏉', 'Rugby'], ['🚴', 'Ciclismo'], ['⛳', 'Golf'], ['🏓', 'Ping pong'],
    ['🤾', 'Pallamano'], ['🏊', 'Nuoto'], ['🎯', 'Freccette'], ['🎱', 'Biliardo'], ['🏏', 'Cricket']
  ];

  function sportOf(comp) {
    for (var i = 0; i < SPORTS.length; i++) {
      if (comp.indexOf(SPORTS[i][0]) === 0) {
        var emoji = SPORTS[i][0];
        if (comp.charAt(emoji.length) === '️') emoji += '️';
        return { emoji: emoji, icon: SPORTS[i][0], name: SPORTS[i][1] };
      }
    }
    return null;
  }

  function splitTeams(title) {
    var parts = title.split(/\s+(?:-|–|—|vs\.?|v\.?)\s+/i);
    return parts.length === 2 && parts[0] && parts[1] ? parts : null;
  }

  // ─── State ───────────────────────────────────────────────────────────────────

  var LS_LAST = 'tv_last_watched';
  var LS_LOGOS = 'tv_team_logos';

  var events = null;       // all events, null until the page has loaded them
  var liveList = [];       // live events, in display order (their number = index + 1)
  var state = 'boot';      // boot | list | starting | player | error
  var mode = 'tv';         // tv | pointer (the app's pointer over the original page)
  var filter = 'all';
  var current = null;      // event being started / watched
  var viewers = null;
  var refreshing = false;
  var playToken = 0;
  var lastEventsAt = 0;
  var streamInfo = null;   // { at, unavailable }
  var userPaused = false;
  var touch = !!window.__tsTouch; // a phone: touched, not driven by the remote

  function storageGet(key) { try { return localStorage.getItem(key); } catch (e) { return null; } }
  function storageSet(key, value) { try { localStorage.setItem(key, value); } catch (e) {} }

  function setEvents(list) {
    events = list;
    lastEventsAt = Date.now();
    var live = list.filter(function (e) { return e.live; });
    live.sort(byDate);
    liveList = live;
    if (refreshing) {
      refreshing = false;
      toast(live.length ? 'Lista aggiornata · ' + live.length + ' in diretta' : 'Lista aggiornata');
    }
    endPull();
    if (state === 'boot') setState('list');
    else if (state === 'list') renderList();
    else if (state === 'player') renderStrip();
    requestGames();
  }

  function byDate(a, b) {
    var da = a.date ? a.date.getTime() : Infinity, db = b.date ? b.date.getTime() : Infinity;
    return da - db;
  }

  function setViewers(n) {
    viewers = n;
    if (ui) ui.querySelectorAll('[data-viewers]').forEach(function (el) { el.textContent = formatCount(n); });
  }

  /** The page asked for an event's stream (to start it, or to refresh what's playing). */
  function onStreamInfo(url, ok, data) {
    var live = first(data, ['isLive', 'is_live', 'live']);
    var link = first(data, ['link', 'url', 'file', 'hls', 'src']);
    var metadataOnly = /metadata/i.test(url);
    streamInfo = { at: Date.now(), unavailable: !ok || live === false || (!metadataOnly && !link) };
    if (!ok && data.code) { onAccessError(data); return; }
    if (state === 'player' && live === false) {
      setTimeout(function () { if (state === 'player') playbackLost('L\'evento non è più disponibile.'); }, 1500);
    }
  }

  // [title, text, restartBot]: with restartBot the bot's whole access flow starts over
  // (/start, verification, unlock); without it the matches are just reopened (new session).
  var ACCESS_MESSAGES = {
    START_PARAM_EXPIRED: ['Accesso scaduto', 'Serve una nuova verifica del bot.', true],
    START_PARAM_NOT_FOUND: ['Accesso non valido', 'Serve una nuova verifica del bot.', true],
    INITDATA_EXPIRED: ['Sessione scaduta', 'Gli eventi vanno riaperti.', false],
    SIGNATURE_INVALID: ['Accesso non valido', 'La verifica di Telegram non è valida.', false]
  };
  // Recovers by itself, but not in a loop: once in this long, then it waits for OK.
  var AUTO_REOPEN_EVERY_MS = 3 * 60 * 1000;
  var REOPEN_DELAY_MS = 2500;
  var errorInfo = null;
  var reopenTimer = 0;

  function onAccessError(data) {
    var code = String(data.code);
    if (!/EXPIRED|INVALID|MISSING|NOT_FOUND|DENIED|AUTH|SIGNATURE|FORBIDDEN/i.test(code)) return;
    if (state === 'error' && errorInfo && errorInfo.code === code) return;
    var msg = ACCESS_MESSAGES[code] || ['Accesso negato', data.message || 'Il servizio ha rifiutato l\'accesso.', false];
    post('tv_access_error', { code: code });
    var last = +storageGet('tv_auto_reopen') || 0;
    var auto = Date.now() - last > AUTO_REOPEN_EVERY_MS;
    errorInfo = { title: msg[0], text: msg[1], code: code, restartBot: !!msg[2], auto: auto };
    stopPage();
    setState('error');
    clearTimeout(reopenTimer);
    if (auto) {
      storageSet('tv_auto_reopen', String(Date.now()));
      reopenTimer = setTimeout(reopen, REOPEN_DELAY_MS);
    }
  }

  /** Back to the bot (TvMainActivity), which opens the matches again. */
  function reopen() {
    clearTimeout(reopenTimer);
    if (!errorInfo) return;
    post('tv_reopen', { restart_bot: errorInfo.restartBot, code: errorInfo.code });
  }

  // ─── Driving the page ────────────────────────────────────────────────────────

  function isOurs(el) { return host && (el === host || host.contains(el)); }

  function normText(s) { return String(s || '').replace(/\s+/g, ' ').trim().toLowerCase(); }

  /** The page's play control for an event: by its label first, else the smallest card with the title. */
  function findPlayButton(ev) {
    var title = normText(ev.title);
    var buttons = Array.prototype.slice.call(document.querySelectorAll('button, [role="button"], a'));
    buttons = buttons.filter(function (b) { return !isOurs(b) && !b.disabled; });
    for (var i = 0; i < buttons.length; i++) {
      var label = normText(buttons[i].getAttribute('aria-label') || buttons[i].getAttribute('title'));
      if (label && label.indexOf(title) >= 0) return buttons[i];
    }
    var best = null, bestLen = Infinity;
    buttons.forEach(function (b) {
      if (b.closest && b.closest('.jwplayer, video')) return;
      var el = b.parentElement, depth = 0;
      while (el && el !== document.body && depth < 6) {
        var text = normText(el.textContent);
        if (text.length > 400) break;
        if (text.indexOf(title) >= 0) {
          if (text.length < bestLen) { best = b; bestLen = text.length; }
          break;
        }
        el = el.parentElement;
        depth++;
      }
    });
    return best;
  }

  /** A page button, by id first, else by its text. */
  function findPageButton(ids, textRe) {
    for (var i = 0; i < ids.length; i++) {
      var el = document.getElementById(ids[i]);
      if (el) return el;
    }
    var buttons = document.querySelectorAll('button, [role="button"]');
    for (var j = 0; j < buttons.length; j++) {
      if (!isOurs(buttons[j]) && textRe.test(normText(buttons[j].textContent))) return buttons[j];
    }
    return null;
  }

  function pageRefresh() {
    var b = findPageButton(['refresh-events-btn', 'event-panel-refresh'], /^(refresh|aggiorna|ricarica)/);
    if (b && !b.disabled) { b.click(); return true; }
    if (lastEventsRequest) {
      var init = lastEventsRequest.init ? Object.assign({}, lastEventsRequest.init) : {};
      delete init.signal;
      window.fetch(lastEventsRequest.url, init).catch(function () {});
      return true;
    }
    return false;
  }

  function jw() {
    try {
      var p = window.jwplayer && window.jwplayer();
      return p && typeof p.getState === 'function' ? p : null;
    } catch (e) { return null; }
  }

  function videos() {
    return Array.prototype.slice.call(document.querySelectorAll('video')).filter(function (v) { return !isOurs(v); });
  }

  /** The video that is actually playing, if any. */
  function playingVideo() {
    var vs = videos();
    for (var i = 0; i < vs.length; i++) {
      var v = vs[i];
      if (!v.paused && !v.ended && v.readyState >= 2 && v.currentTime > 0) return v;
    }
    return null;
  }

  function mainVideo() {
    var vs = videos(), best = null, area = -1;
    vs.forEach(function (v) {
      var r = v.getBoundingClientRect(), a = r.width * r.height;
      if (a > area) { area = a; best = v; }
    });
    return best;
  }

  function enterFullscreen() {
    var p = jw();
    if (p && typeof p.setFullscreen === 'function') {
      try { if (!p.getFullscreen()) p.setFullscreen(true); return; } catch (e) {}
    }
    var v = mainVideo();
    if (v) { ensureFullscreenStyle(); v.classList.add('__tv_fullscreen'); }
  }

  function exitFullscreen() {
    var p = jw();
    try { if (p && p.getFullscreen && p.getFullscreen()) p.setFullscreen(false); } catch (e) {}
    videos().forEach(function (v) { v.classList.remove('__tv_fullscreen'); });
  }

  function ensureFullscreenStyle() {
    if (document.getElementById('__tv_fullscreen_style')) return;
    var s = document.createElement('style');
    s.id = '__tv_fullscreen_style';
    s.textContent = '.__tv_fullscreen{position:fixed!important;left:0!important;top:0!important;'
      + 'width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;'
      + 'z-index:2147483000!important;background:#000!important;object-fit:contain!important}';
    (document.head || document.documentElement).appendChild(s);
  }

  /** Stops the page's playback: its "Eventi" button resets it, else just pause. */
  function stopPage() {
    exitFullscreen();
    var b = findPageButton(['open-event-list-btn'], /^eventi$/);
    if (b && (playingVideo() || jw())) b.click();
    else videos().forEach(function (v) { try { v.pause(); } catch (e) {} });
  }

  function kickPlayback() {
    var p = jw();
    try {
      if (p) {
        var st = p.getState();
        if (st === 'paused' || st === 'idle' || st === 'complete') p.play();
        return;
      }
      var v = mainVideo();
      if (v && v.paused && v.readyState >= 1) v.play().catch(function () {});
    } catch (e) {}
  }

  // Sound on the phone: the speaker button of the banner. For this session only (the page's
  // player would remember it across days), and applied again to every new stream.
  var muted = false;

  function setMuted(m) {
    muted = m;
    var p = jw();
    try { if (p && typeof p.setMute === 'function') p.setMute(m); } catch (e) {}
    videos().forEach(function (v) { v.muted = m; });
  }

  function togglePause() {
    var p = jw();
    if (p) {
      var playing = p.getState() === 'playing' || p.getState() === 'buffering';
      if (playing) p.pause(); else p.play();
      userPaused = playing;
    } else {
      var v = mainVideo();
      if (!v) return;
      if (v.paused) v.play(); else v.pause();
      userPaused = !v.paused ? false : true;
    }
    renderPauseBadge();
  }

  // ─── Playback ────────────────────────────────────────────────────────────────

  /** @param retry tried again after a decode error (see onDecodeError) */
  function play(ev, retry) {
    if (!ev) return;
    if (!ev.live) {
      toast(ev.date ? 'Non è ancora iniziata: ' + startsText(ev) : 'Non è ancora iniziata');
      return;
    }
    decodeCheck = null;
    if (!retry) decodeRetried = null;
    var token = ++playToken;
    current = ev;
    userPaused = false;
    viewers = null;
    storageSet(LS_LAST, ev.title);
    post('tv_play', { title: ev.title });
    setState('starting');

    var btn = findPlayButton(ev);
    if (btn) { start(btn, token); return; }
    // The page's list may be older than ours: refresh it and look again.
    pageRefresh();
    setTimeout(function () {
      if (token !== playToken) return;
      var again = findPlayButton(ev);
      if (again) start(again, token);
      else startFailed('Non trovo questo evento nella pagina. Prova ad aggiornare la lista.');
    }, 3000);
  }

  function start(btn, token) {
    var before = playingVideo();
    var beforeSrc = before ? before.currentSrc : null;
    var clickedAt = Date.now(), lastKick = 0;
    btn.click();
    (function check() {
      if (token !== playToken || state !== 'starting') return;
      if (decodeCheck && decodeCheck.token === token) {
        // The app is checking its decoder (see onDecodeError): wait for it, within reason.
        if (Date.now() - decodeCheck.at > DECODER_CHECK_TIMEOUT_MS) {
          decodeCheck = null;
          startFailed('Lo streaming non parte. Riprova tra poco.');
          return;
        }
        setTimeout(check, 300);
        return;
      }
      var elapsed = Date.now() - clickedAt;
      var fresh = streamInfo && streamInfo.at >= clickedAt;
      if (fresh && streamInfo.unavailable) {
        startFailed('Questo evento non è più disponibile.');
        return;
      }
      var v = playingVideo();
      var isNew = v && (!before || v.currentSrc !== beforeSrc || elapsed > 8000);
      if (v && isNew && elapsed > 600) { enterPlayer(); return; }
      // Loaded but not playing (e.g. autoplay was refused): ask again, every few seconds.
      if (!v && elapsed > 2500 && elapsed - lastKick > 3000) {
        lastKick = elapsed;
        kickPlayback();
      }
      if (elapsed > 30000) { startFailed('Lo streaming non parte. Riprova tra poco.'); return; }
      setTimeout(check, 300);
    })();
  }

  function startFailed(message) {
    log('start failed: ' + message);
    problem(message);
    stopPage();
    current = null;
    setState('list');
    toast(message, 6000);
  }

  // ─── Decode errors ───────────────────────────────────────────────────────────
  // The page's player can't decode the stream. Either the stream (one match, maybe briefly) or
  // the device's video decoder, stuck until a restart (seen on the Sharp after days on: every
  // match failed, nothing else helped). The page can't tell them apart, so the app checks its
  // decoder on its own (tv_decode_error → __tvDecoderCheck): only if that fails too the
  // device is to be restarted; otherwise the match is tried once more.
  var DECODER_CHECK_TIMEOUT_MS = 20000;
  var decodeCheck = null;   // { token, ev, at }: the app is checking its decoder
  var decodeRetried = null; // key of the match already tried again after a decode error

  document.addEventListener('error', function (e) {
    var v = e.target;
    if (!v || v.tagName !== 'VIDEO' || isOurs(v) || !v.error || v.error.code !== 3) return; // 3: MEDIA_ERR_DECODE
    onDecodeError(v.error.message || '');
  }, true); // media errors don't bubble

  function onDecodeError(message) {
    if (state !== 'starting' || !current || decodeCheck) return;
    log('decode error (' + message + '): the app checks its decoder');
    decodeCheck = { token: playToken, ev: current, at: Date.now() };
    stopPage(); // frees the decoder for the check
    post('tv_decode_error', { message: message });
  }

  /** The app's answer: 'works', 'failed' (the device's decoder is stuck) or 'unsure'. */
  window.__tvDecoderCheck = function (result) {
    var c = decodeCheck;
    decodeCheck = null;
    if (!c || c.token !== playToken || state !== 'starting') return;
    if (result === 'failed') { decoderStuck(); return; }
    if (decodeRetried !== c.ev.key) {
      decodeRetried = c.ev.key;
      log('decoder check: ' + result + ', trying the match again');
      play(c.ev, true);
      return;
    }
    startFailed('Questo evento non si riesce a riprodurre. Riprova tra poco o scegli un altro evento.');
  };

  function decoderStuck() {
    log('decoder check failed: the device needs a restart');
    problem('Il decoder video è bloccato: serve un riavvio');
    playToken++;
    current = null;
    errorInfo = touch
      ? { kind: 'decoder', icon: '📱', title: 'Il telefono non riesce più a riprodurre video',
          text: 'Riavvialo e riprova.' }
      : { kind: 'decoder', icon: '📺', title: 'La TV non riesce più a riprodurre video',
          text: 'Riavviala: staccala dalla corrente per qualche secondo, poi riaccendila. Spegnerla con il telecomando non basta.' };
    setState('error');
  }

  /** From the decoder's error screen. */
  function backToList() {
    errorInfo = null;
    setState('list');
  }

  function enterPlayer() {
    if (touch) setMuted(muted);
    setState('player');
    enterFullscreen();
    // The player may still be laying itself out: make sure it ends up fullscreen.
    setTimeout(function () { if (state === 'player') enterFullscreen(); }, 1200);
    showBanner(6000);
  }

  function exitPlayer() {
    playToken++;
    stopPage();
    if (current) focusKey = current.key; // back on the list, on the match just watched
    current = null;
    hideStrip();
    setState('list');
  }

  function playbackLost(message) {
    exitPlayer();
    toast(message, 6000);
  }

  // Stalls: ask the page to restart the stream, give up if it doesn't come back.
  var stall = { seconds: 0, noVideo: 0, lastTime: -1, restarted: false };
  setInterval(function () {
    if (state !== 'player' || mode !== 'tv') { stall.seconds = stall.noVideo = 0; stall.restarted = false; return; }
    var v = mainVideo();
    if (!v) {
      if (++stall.noVideo >= 4) { problem('Lo streaming si è interrotto.'); playbackLost('Lo streaming si è interrotto.'); }
      return;
    }
    stall.noVideo = 0;
    if (userPaused) { stall.seconds = 0; return; }
    var stuck = v.paused || v.readyState < 3 || v.currentTime === stall.lastTime;
    stall.lastTime = v.currentTime;
    if (!stuck) { stall.seconds = 0; stall.restarted = false; return; }
    stall.seconds++;
    if (v.paused && stall.seconds % 3 === 2) kickPlayback(); // paused, but not by the user
    if (stall.seconds === 12 && !stall.restarted) {
      stall.restarted = true;
      toast('Riconnessione…');
      var b = findPageButton(['restart-stream-btn'], /^riavvia/);
      if (b) b.click();
      else if (current) { var p = findPlayButton(current); if (p) p.click(); }
      setTimeout(function () { if (state === 'player') enterFullscreen(); }, 4000);
    } else if (stall.seconds >= 45) {
      problem('Lo streaming non risponde.');
      playbackLost('Lo streaming non risponde. Riprova tra poco.');
    }
  }, 1000);

  // ─── Zapping ─────────────────────────────────────────────────────────────────

  var zap = { index: -1, timer: 0 };

  function zapBy(step) {
    if (!liveList.length) return;
    var base = zap.timer ? zap.index : indexOfCurrent();
    if (base < 0) base = step > 0 ? -1 : 0;
    var n = liveList.length;
    zap.index = ((base + step) % n + n) % n;
    showZap(liveList[zap.index]);
    clearTimeout(zap.timer);
    zap.timer = setTimeout(function () {
      zap.timer = 0;
      var target = liveList[zap.index];
      if (target && (!current || target.title !== current.title)) play(target);
      else showBanner(4000);
    }, 900);
  }

  function indexOfCurrent() {
    if (!current) return -1;
    for (var i = 0; i < liveList.length; i++) if (liveList[i].title === current.title) return i;
    return -1;
  }

  function playNumber(n) {
    var ev = liveList[n - 1];
    if (!ev) { toast('Nessun evento numero ' + n); return; }
    if (current && ev.title === current.title && state === 'player') { showBanner(4000); return; }
    play(ev);
  }

  // ─── Formatting ──────────────────────────────────────────────────────────────

  function pad(n) { return (n < 10 ? '0' : '') + n; }
  function hhmm(d) { return pad(d.getHours()) + ':' + pad(d.getMinutes()); }

  function dayPrefix(d) {
    var today = new Date(); today.setHours(0, 0, 0, 0);
    var day = new Date(d.getTime()); day.setHours(0, 0, 0, 0);
    var diff = Math.round((day - today) / 864e5);
    if (diff === 0) return '';
    if (diff === 1) return 'domani ';
    if (diff === -1) return 'ieri ';
    return ['dom', 'lun', 'mar', 'mer', 'gio', 'ven', 'sab'][d.getDay()] + ' ' + d.getDate() + ' ';
  }

  function startsText(ev) {
    if (!ev.date) return '';
    var mins = Math.round((ev.date.getTime() - Date.now()) / 60000);
    if (mins > 0 && mins < 60) return 'tra ' + mins + ' min';
    return dayPrefix(ev.date) + 'alle ' + hhmm(ev.date);
  }

  function liveText(ev) {
    if (!ev.date) return 'In diretta';
    if (ev.date.getTime() > Date.now()) return 'Inizia ' + startsText(ev); // the stream opens before kick-off
    var prefix = dayPrefix(ev.date);
    return 'Iniziata ' + (prefix ? prefix : '') + 'alle ' + hhmm(ev.date);
  }

  function formatCount(n) {
    return String(Math.round(n)).replace(/\B(?=(\d{3})+(?!\d))/g, '.');
  }

  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }

  function hue(s) {
    var h = 0;
    for (var i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) % 360;
    return h;
  }

  function initials(name) {
    var words = name.replace(/[^\p{L}\p{N}\s]/gu, ' ').trim().split(/\s+/);
    if (!words[0]) return '?';
    return (words.length > 1 ? words[0][0] + words[1][0] : words[0].slice(0, 2)).toUpperCase();
  }

  // ─── Team logos (resolved by the app, cached here) ──────────────────────────

  var logos = {};
  try { logos = JSON.parse(storageGet(LS_LOGOS) || '{}') || {}; } catch (e) { logos = {}; }
  var logoRequested = {};

  function logoHtml(team) {
    var url = logos[team];
    if (!url && !logoRequested[team]) {
      logoRequested[team] = true;
      post('tv_logo', { team: team });
    }
    var style = url
      ? 'background-image:url(&quot;' + esc(url) + '&quot;)'
      : 'background-color:hsl(' + hue(team) + ',45%,34%)';
    return '<span class="logo' + (url ? ' img' : '') + '" data-team="' + esc(team) + '" style="' + style + '">'
      + (url ? '' : esc(initials(team))) + '</span>';
  }

  /** A logo from the app's old lookup (TheSportsDB): only for a team that has none yet. */
  window.__tvLogo = function (team, url) {
    if (url && !logos[team]) setLogo(team, url);
  };

  function setLogo(team, url) {
    logos[team] = url;
    storageSet(LS_LOGOS, JSON.stringify(logos));
    if (!ui) return;
    ui.querySelectorAll('.logo').forEach(function (el) {
      if (el.getAttribute('data-team') !== team) return;
      el.classList.add('img');
      el.textContent = '';
      el.style.backgroundColor = '';
      el.style.backgroundImage = 'url("' + url.replace(/"/g, '%22') + '")';
    });
  }

  // ─── Logos, scores and match time (looked up by the app) ───────────────────

  // The app finds the match on a sports site by its teams: the teams' logos and, while it's live,
  // the score and the match time ("62' · 2° tempo").
  var GAMES_EVERY_MS = 30000;
  var SCORE_MAX_AGE_MS = 3 * 60 * 1000; // not updated for this long (no longer found): not shown
  var GAME_SPORTS = { Calcio: true, Basket: true };
  var scores = {};     // event key → { s1, s2, text, at }, s1 being the title's first team
  var gamesAsked = {}; // matches not live already asked about (they're only asked for their logos)
  var logoTrying = {};
  var hideScores = false; // the app's setting: the score can be ahead of the video

  /** Asks the app about the live matches, and once about the others without logos; it answers with __tvGames. */
  function requestGames() {
    if (mode !== 'tv' || (state !== 'list' && state !== 'player') || !events) return;
    var list = events.filter(function (e) {
      if (!e.teams || !e.sport || !GAME_SPORTS[e.sport.name]) return false;
      return e.live || (!gamesAsked[e.key] && !(logos[e.teams[0]] && logos[e.teams[1]]));
    });
    if (!list.length) return;
    list.forEach(function (e) { if (!e.live) gamesAsked[e.key] = true; });
    post('tv_games', { matches: list.map(function (e) {
      return { key: e.key, live: e.live, sport: e.sport.name, comp: e.comp, home: e.teams[0], away: e.teams[1],
        start: e.date ? e.date.getTime() : 0 };
    }) });
  }

  /** Uses the first of the logo's URLs that loads (the version for dark backgrounds first). */
  function tryLogo(team, urls) {
    if (!urls || !urls.length || logos[team] || logoTrying[team]) return;
    logoTrying[team] = true;
    (function attempt(i) {
      if (i >= urls.length) return;
      var img = new Image();
      img.onload = function () { setLogo(team, urls[i]); };
      img.onerror = function () { attempt(i + 1); };
      img.src = urls[i];
    })(0);
  }

  function scoreOf(ev) {
    var s = ev && ev.live ? scores[ev.key] : null;
    if (!s || Date.now() - s.at >= SCORE_MAX_AGE_MS) return null;
    return hideScores ? { s1: '', s2: '', text: s.text } : s;
  }

  /** "Nascondi risultati" in the app's settings: the match time stays. */
  window.__tvHideScores = function (hide) {
    if (hideScores === !!hide) return;
    hideScores = !!hide;
    showScores();
  };

  window.__tvGames = function (data) {
    if (!data || typeof data !== 'object') return;
    var changed = false, now = Date.now();
    Object.keys(data).forEach(function (key) {
      var s = data[key] || {}, old = scores[key], ev = eventByKey(key);
      if (ev && ev.teams) { tryLogo(ev.teams[0], s.l1); tryLogo(ev.teams[1], s.l2); }
      if (!s.text) return;
      var next = { s1: s.s1 == null ? '' : String(s.s1), s2: s.s2 == null ? '' : String(s.s2), text: String(s.text || ''), at: now };
      if (!old || old.s1 !== next.s1 || old.s2 !== next.s2 || old.text !== next.text
        || now - old.at >= SCORE_MAX_AGE_MS) changed = true;
      scores[key] = next;
    });
    if (changed) showScores();
  };

  /** Draws the scores again where they're on screen. */
  function showScores() {
    if (!ui) return;
    if (state === 'list') renderList();
    if (state !== 'player') return;
    if (stripOpen) renderStrip();
    if (bannerShown && els.banner.classList.contains('on')) els.banner.innerHTML = bannerHtml(bannerShown.ev, bannerShown.opts);
  }

  // ─── UI ──────────────────────────────────────────────────────────────────────

  var host = null, ui = null;
  var els = {};

  var CSS = [
    ':host{all:initial}',
    '*{box-sizing:border-box;margin:0;padding:0}',
    '.root{position:fixed;inset:0;font-family:Roboto,"Google Sans",system-ui,sans-serif;color:#fff;',
    '  -webkit-font-smoothing:antialiased;user-select:none;cursor:none}',
    '.screen{position:absolute;inset:0;display:none}',
    '.screen.on{display:flex}',
    '.bg{background:radial-gradient(900px 520px at 88% -12%,rgba(229,57,80,.28),transparent 62%),',
    '  radial-gradient(700px 420px at -10% 110%,rgba(64,110,255,.16),transparent 60%),#080b13}',

    /* boot / starting / error */
    '.center{flex-direction:column;align-items:center;justify-content:center;text-align:center;gap:14px;padding:0 80px}',
    '.spinner{width:44px;height:44px;border-radius:50%;border:4px solid rgba(255,255,255,.14);border-top-color:#ff4d67;animation:spin .9s linear infinite}',
    '@keyframes spin{to{transform:rotate(360deg)}}',
    '.big{font-size:34px;font-weight:800;letter-spacing:.2px;line-height:1.15}',
    '.sub{font-size:16px;color:#a9b3c7}',
    '.err-icon{font-size:44px}',

    /* list */
    '.list{flex-direction:column}',
    'header{display:flex;align-items:center;gap:12px;padding:22px 48px 10px}',
    '.brand{font-size:28px;font-weight:800;letter-spacing:.3px;display:flex;align-items:center;gap:10px}',
    '.brand .dot{width:12px;height:12px;border-radius:50%;background:#ff4d67;box-shadow:0 0 14px #ff4d67}',
    '.summary{font-size:14px;color:#9aa6bd;margin-left:4px;margin-top:6px}',
    '.spacer{flex:1}',
    '.clock{font-size:22px;font-weight:600;color:#e6ebf5;font-variant-numeric:tabular-nums;margin-left:10px}',
    '.btn{display:flex;align-items:center;gap:8px;padding:9px 18px;border-radius:999px;background:rgba(255,255,255,.08);',
    '  color:#e8edf6;font-size:15px;font-weight:600;transition:transform .15s,background .15s,color .15s;white-space:nowrap}',
    '.btn svg{width:18px;height:18px}',
    '.btn.icon{padding:9px 11px}',
    '.err-next{margin-top:22px;display:flex;align-items:center;justify-content:center;gap:4px}',
    '.err-next .sep{width:22px}',
    '.spinner.small{width:18px;height:18px;border-width:2px;margin:0 10px 0 0}',
    '.btn.busy svg{animation:spin .8s linear infinite}',
    '.chips{display:flex;gap:10px;padding:4px 48px 2px}',
    '.chip{padding:7px 16px;border-radius:999px;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.08);',
    '  font-size:14px;color:#c9d2e3;transition:transform .15s,background .15s,color .15s}',
    '.chip.sel{background:rgba(255,77,103,.18);border-color:rgba(255,77,103,.65);color:#fff}',
    '.focus.btn,.focus.chip{background:#fff;color:#0a0e18;transform:scale(1.07);border-color:#fff}',
    '.scroller{flex:1;overflow:hidden;position:relative}',
    // position: offsets of the cards always count from here, even before the first translateY
    '.content{position:relative;padding:6px 48px 70px;transition:transform .25s ease}',
    'h2{font-size:14px;text-transform:uppercase;letter-spacing:1.6px;color:#9aa6bd;margin:14px 4px 12px;',
    '  display:flex;align-items:center;gap:8px;font-weight:700}',
    'h2 .count{color:#fff;background:rgba(255,255,255,.1);border-radius:6px;padding:1px 7px;letter-spacing:0}',
    '.grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:18px}',
    '.card{position:relative;border-radius:16px;padding:14px 16px 12px;min-height:136px;display:flex;flex-direction:column;gap:10px;',
    '  background:linear-gradient(160deg,#1a2236,#111726);border:1px solid rgba(255,255,255,.07);',
    '  transition:transform .18s ease,box-shadow .18s ease,border-color .18s,opacity .18s}',
    '.card.focus{transform:scale(1.055);border-color:#ff4d67;background:linear-gradient(160deg,#27324d,#161d31);',
    '  box-shadow:0 0 0 3px rgba(255,77,103,.9),0 18px 44px rgba(0,0,0,.6);z-index:2}',
    '.card.later{opacity:.62}',
    '.card.later.focus{opacity:1}',
    '.top{display:flex;align-items:center;gap:8px;font-size:12px;color:#aab4c8;letter-spacing:.9px;text-transform:uppercase;font-weight:700;min-width:0}',
    '.top .comp{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}',
    '.num{flex:none;min-width:22px;height:22px;padding:0 5px;border-radius:6px;background:rgba(255,255,255,.12);display:inline-flex;',
    '  align-items:center;justify-content:center;font-size:12px;color:#fff;letter-spacing:0}',
    '.pill{margin-left:auto;flex:none;display:inline-flex;align-items:center;gap:6px;padding:3px 8px;border-radius:6px;',
    '  background:#e53950;color:#fff;font-size:11px;letter-spacing:1.2px;font-weight:800}',
    '.pill i{width:7px;height:7px;border-radius:50%;background:#fff;animation:pulse 1.4s ease-in-out infinite}',
    '@keyframes pulse{50%{opacity:.25}}',
    '.when{margin-left:auto;flex:none;color:#fff;font-size:13px;letter-spacing:.4px}',
    '.teams{display:flex;flex-direction:column;gap:8px;min-width:0}',
    '.team{display:flex;align-items:center;gap:10px;font-size:18px;font-weight:700;min-width:0}',
    '.team .name{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}',
    '.score{margin-left:auto;flex:none;padding-left:10px;font-size:22px;line-height:1;font-weight:800;',
    '  font-variant-numeric:tabular-nums;color:#fff}',
    '.score.behind{color:#7f8aa1}',
    '.status{color:#fff;font-weight:700}',
    '.logo{flex:none;width:28px;height:28px;border-radius:50%;display:inline-flex;align-items:center;justify-content:center;',
    '  font-size:11px;font-weight:800;color:#fff;background-size:contain;background-repeat:no-repeat;background-position:center}',
    '.logo.img{border-radius:0}',
    '.single{font-size:19px;font-weight:800;line-height:1.25;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}',
    '.foot{margin-top:auto;font-size:13px;color:#8f9ab0;display:flex;align-items:center;gap:8px}',
    '.foot .tag{color:#ffb3bf}',
    '.play{position:absolute;right:14px;bottom:12px;width:36px;height:36px;border-radius:50%;background:#fff;color:#0a0e18;',
    '  display:flex;align-items:center;justify-content:center;opacity:0;transform:scale(.6);transition:.18s}',
    '.play svg{width:18px;height:18px;margin-left:2px}',
    '.card.focus .play{opacity:1;transform:scale(1)}',
    '.card.scored .play{width:30px;height:30px;bottom:7px}', /* clear of the second team's score */
    '.empty{padding:26px 22px;border-radius:16px;background:rgba(255,255,255,.04);color:#a9b3c7;font-size:16px;text-align:center}',
    '.hints{position:absolute;left:0;right:0;bottom:0;padding:26px 48px 16px;display:flex;gap:26px;font-size:13px;color:#93a0b8;',
    '  background:linear-gradient(0deg,rgba(8,11,19,.97) 40%,rgba(8,11,19,0))}',
    '.key{display:inline-block;min-width:22px;padding:1px 7px;margin-right:7px;border:1px solid rgba(255,255,255,.28);border-radius:5px;',
    '  color:#e6ebf5;font-size:12px;text-align:center}',

    /* player overlay */
    '.player{pointer-events:none}',
    '.banner{position:absolute;left:0;right:0;bottom:0;padding:70px 48px 26px;display:flex;align-items:flex-end;gap:20px;',
    '  background:linear-gradient(0deg,rgba(0,0,0,.88),rgba(0,0,0,.55) 55%,rgba(0,0,0,0));opacity:0;transform:translateY(18px);',
    '  transition:opacity .25s,transform .25s}',
    '.banner.on{opacity:1;transform:none}',
    '.banner .info{flex:1;min-width:0;display:flex;flex-direction:column;gap:8px}',
    '.banner .title{font-size:32px;font-weight:800;line-height:1.1;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;display:flex;align-items:center;gap:12px}',
    '.banner .title .logo{width:36px;height:36px;font-size:13px}',
    '.banner .title .bscore{flex:none;padding:2px 14px;border-radius:10px;background:rgba(255,255,255,.14);',
    '  font-variant-numeric:tabular-nums}',
    '.banner .meta{font-size:15px;color:#c9d2e3;display:flex;gap:14px;align-items:center}',
    '.banner .side{display:flex;flex-direction:column;align-items:flex-end;gap:8px;font-size:15px;color:#c9d2e3}',
    '.banner .clock{margin:0}',
    '.banner .hintrow{font-size:13px;color:#93a0b8;display:flex;gap:22px;margin-top:6px}',
    '.zapnum{font-size:15px;color:#fff;background:rgba(255,77,103,.85);border-radius:6px;padding:2px 9px;font-weight:800}',
    '.paused{position:absolute;top:28px;left:48px;padding:8px 16px;border-radius:999px;background:rgba(0,0,0,.65);font-size:16px;',
    '  font-weight:700;display:none}',
    '.paused.on{display:block}',
    '.strip{position:absolute;left:0;right:0;bottom:0;padding:60px 48px 26px;background:linear-gradient(0deg,rgba(0,0,0,.92),rgba(0,0,0,0));',
    '  opacity:0;transform:translateY(24px);transition:opacity .22s,transform .22s}',
    '.strip.on{opacity:1;transform:none}',
    '.strip h3{font-size:14px;letter-spacing:1.5px;text-transform:uppercase;color:#c9d2e3;margin:0 4px 12px;font-weight:700}',
    '.row{display:flex;gap:14px;transition:transform .22s ease}',
    '.row .card{flex:none;width:250px;min-height:112px}',
    '.row .card.now{border-color:rgba(255,255,255,.45)}',

    /* toast */
    '.toast{position:absolute;top:22px;left:50%;transform:translate(-50%,-12px);padding:11px 22px;border-radius:12px;',
    '  background:rgba(20,26,40,.94);border:1px solid rgba(255,255,255,.12);font-size:16px;font-weight:600;opacity:0;',
    '  transition:opacity .2s,transform .2s;max-width:80%;text-align:center;box-shadow:0 10px 30px rgba(0,0,0,.5)}',
    '.toast.on{opacity:1;transform:translate(-50%,0)}',
    '.toast.low{top:auto;bottom:66px}',
    '.touch-only{display:none}',

    /* touch (a phone): native scrolling, taps, a narrow screen */
    '.touch{cursor:auto;-webkit-tap-highlight-color:transparent}',
    '.touch .touch-only{display:flex}',
    '.touch .player{pointer-events:auto}',
    // hidden (opacity 0) the strip, the banner and the toast would still take the taps: the strip
    // covers the lower half of the video, its buttons included
    '.touch .strip:not(.on),.touch .banner:not(.on),.touch .toast{pointer-events:none}',
    '.touch .center{padding:0 24px}',
    '.touch .big{font-size:26px}',
    '.touch header{padding:14px 16px 8px;gap:8px}',
    '.touch header>div:first-child{flex:1;min-width:0}',
    '.touch .spacer,.touch header .clock,.touch .hints,.touch .num{display:none}',
    '.touch .brand{font-size:24px}',
    '.touch .summary{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}',
    '.touch .chips{overflow-x:auto;padding:4px 16px 10px;scrollbar-width:none}',
    '.touch .chips::-webkit-scrollbar,.touch .row::-webkit-scrollbar{display:none}',
    '.touch .chip{flex:none}',
    '.touch .scroller{overflow-y:auto;overscroll-behavior:contain}',
    '.touch .content{padding:4px 16px 28px;transform:none!important;transition:none}',
    '.touch .grid{grid-template-columns:repeat(auto-fill,minmax(290px,1fr));gap:12px}',
    '.touch .card .play{opacity:1;transform:none}',
    '.touch .card:active{border-color:#ff4d67;transform:scale(.985)}',
    '.touch .btn:active,.touch .chip:active{background:#fff;color:#0a0e18}',
    '.touch .toast.low{bottom:24px}',
    /* pull to refresh: the circle comes down from the top of the list, as on Android */
    '.ptr{position:absolute;left:50%;top:0;width:42px;height:42px;margin-left:-21px;border-radius:50%;z-index:5;',
    '  background:#1a2236;border:1px solid rgba(255,255,255,.12);box-shadow:0 6px 18px rgba(0,0,0,.55);color:#ff4d67;',
    '  align-items:center;justify-content:center;opacity:0;transform:translateY(-50px);pointer-events:none}',
    '.ptr svg{width:22px;height:22px}',
    '.ptr.back{transition:transform .2s ease,opacity .2s ease}',
    '.ptr.busy svg{animation:spin .8s linear infinite}',
    '.touch .start-cancel{margin-top:18px}',
    '.touch .banner{padding:50px 20px 16px;gap:14px}',
    '.touch .banner .title{font-size:22px}',
    '.touch .banner .title .logo{width:28px;height:28px}',
    '.touch .hintrow{gap:10px;margin-top:10px;flex-wrap:wrap}',
    '.touch .strip{padding:40px 16px 16px}',
    '.touch .row{overflow-x:auto;transform:none!important;scrollbar-width:none;padding:4px}',
    '.touch .row .card{width:230px}',
    '@media (max-width:599px){.touch .btn .lbl{display:none}.touch header .btn{padding:10px 12px}.touch header .btn svg{width:20px;height:20px}}'
  ].join('\n');

  var ICON_REFRESH = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M21 12a9 9 0 1 1-2.64-6.36"/><path d="M21 4v5h-5"/></svg>';
  var ICON_SETTINGS = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/></svg>';
  var ICON_POINTER = '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M5 3l14 7.5-6.2 1.6L16 19l-2.6 1.3-3.2-6.9L5 18z"/></svg>';
  var ICON_PLAY = '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>';
  var ICON_PAUSE = '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M7 5h3.5v14H7zM13.5 5H17v14h-3.5z"/></svg>';
  var ICON_SOUND = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 9.5v5h3.5L12 18.5v-13L7.5 9.5z" fill="currentColor"/><path d="M15.5 9a4.5 4.5 0 0 1 0 6M18 6.5a8 8 0 0 1 0 11"/></svg>';
  var ICON_MUTED = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 9.5v5h3.5L12 18.5v-13L7.5 9.5z" fill="currentColor"/><path d="M16 9.5l5 5M21 9.5l-5 5"/></svg>';
  var ICON_LIST = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><path d="M4 6h16M4 12h16M4 18h16"/></svg>';
  var ICON_BACK = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M15 5l-7 7 7 7"/></svg>';

  function build() {
    if (host) return;
    host = document.createElement('tv-ui');
    // on a TV the page never sees a touch; on a phone this interface takes them
    host.style.cssText = 'position:fixed;inset:0;z-index:2147483647;display:block;pointer-events:' + (touch ? 'auto' : 'none');
    var shadow = host.attachShadow({ mode: 'closed' });
    shadow.innerHTML = '<style>' + CSS + '</style>'
      + '<div class="root' + (touch ? ' touch' : '') + '">'
      + '  <div class="screen bg center" data-screen="boot"><div class="spinner"></div><div class="sub" data-boot-text>Caricamento eventi…</div></div>'
      + '  <div class="screen bg list" data-screen="list">'
      + '    <header>'
      + '      <div><div class="brand"><span class="dot"></span>Eventi</div><div class="summary" data-summary></div></div>'
      + '      <div class="spacer"></div>'
      + '      <div class="btn" data-f data-action="refresh" data-refresh>' + ICON_REFRESH + '<span class="lbl">Aggiorna</span></div>'
      + '      <div class="btn" data-f data-action="pointer">' + ICON_POINTER + '<span class="lbl">Pagina originale</span></div>'
      + '      <div class="btn icon" data-f data-action="settings" title="Impostazioni">' + ICON_SETTINGS + '</div>'
      + '      <div class="clock" data-clock></div>'
      + '    </header>'
      + '    <div class="chips" data-chips></div>'
      + '    <div class="scroller" data-scroller><div class="content" data-content></div></div>'
      + '    <div class="ptr touch-only" data-ptr>' + ICON_REFRESH + '</div>'
      + '    <div class="hints"><span><span class="key">OK</span>Guarda</span><span><span class="key">1-9</span>Vai all\'evento</span>'
      + '      <span><span class="key">▲▼◀▶</span>Muoviti</span><span><span class="key">BACK</span>Esci</span></div>'
      + '  </div>'
      + '  <div class="screen bg center" data-screen="starting"><div class="spinner"></div><div class="big" data-start-title></div>'
      + '    <div class="sub" data-start-sub></div>'
      + '    <div class="btn touch-only start-cancel" data-action="cancel">Annulla</div></div>'
      + '  <div class="screen bg center" data-screen="error"><div class="err-icon" data-err-icon>🔒</div><div class="big" data-err-title></div>'
      + '    <div class="sub" data-err-text></div><div class="sub err-next" data-err-next></div></div>'
      + '  <div class="screen player" data-screen="player">'
      + '    <div class="paused" data-paused>⏸  In pausa</div>'
      + '    <div class="banner" data-banner></div>'
      + '    <div class="strip" data-strip><h3>Cambia evento</h3><div class="row" data-row></div></div>'
      + '  </div>'
      + '  <div class="toast" data-toast></div>'
      + '</div>';
    ui = shadow;
    ['boot-text', 'summary', 'chips', 'content', 'clock', 'start-title', 'start-sub', 'err-icon', 'err-title', 'err-text', 'err-next',
      'paused', 'banner', 'strip', 'row', 'toast', 'refresh', 'scroller', 'ptr'].forEach(function (k) {
      els[k] = shadow.querySelector('[data-' + k + ']');
    });
    document.documentElement.appendChild(host);
    if (touch) {
      shadow.querySelector('.root').addEventListener('click', onTap);
      // the strip stays open while it's being scrolled
      els.row.addEventListener('scroll', function () { if (stripOpen) bumpStrip(); }, { passive: true });
      setUpPull();
    }
    tickClock();
    setInterval(tickClock, 10000);
    setInterval(function () { if (state === 'list') renderList(); }, 60000);
    setInterval(requestGames, GAMES_EVERY_MS);
    setState(state);
    post('tv_mode', { mode: mode });
  }

  // The page could wipe nodes it doesn't know about: put the host back if so.
  setInterval(function () {
    if (host && !host.isConnected) document.documentElement.appendChild(host);
  }, 2000);

  function tickClock() {
    var t = hhmm(new Date());
    if (ui) ui.querySelectorAll('[data-clock]').forEach(function (el) { el.textContent = t; });
  }

  function setState(s) {
    state = s;
    post('tv_state', { state: s, mode: mode });
    if (s !== 'list') endPull();
    if (!ui) return;
    ui.querySelectorAll('[data-screen]').forEach(function (el) {
      el.classList.toggle('on', el.getAttribute('data-screen') === s);
    });
    host.style.display = mode === 'tv' ? 'block' : 'none';
    if (s === 'list') renderList();
    if (s === 'starting') renderStarting();
    if (s === 'error') renderError();
    if (s === 'player') renderPauseBadge();
  }

  function renderStarting() {
    if (!current) return;
    els['start-title'].textContent = current.title;
    els['start-sub'].textContent = (current.comp ? current.comp + ' · ' : '') + 'Avvio dello streaming…';
  }

  function renderError() {
    els['err-icon'].textContent = errorInfo && errorInfo.icon || '🔒';
    els['err-title'].textContent = errorInfo ? errorInfo.title : 'Errore';
    els['err-text'].textContent = errorInfo ? errorInfo.text : '';
    if (errorInfo && errorInfo.kind === 'decoder') {
      els['err-next'].innerHTML = touch ? '<div class="btn" data-action="list">Torna agli eventi</div>'
        : '<span class="key">OK</span>Torna agli eventi<span class="sep"></span><span class="key">BACK</span>Esci';
      return;
    }
    var what = errorInfo && errorInfo.restartBot ? 'Nuova verifica' : 'Riapri gli eventi';
    els['err-next'].innerHTML = errorInfo && errorInfo.auto
      ? '<div class="spinner small"></div>' + (errorInfo.restartBot ? 'Nuova verifica in corso…' : 'Riapertura in corso…')
      : touch ? '<div class="btn" data-action="reopen">' + what + '</div>'
      : '<span class="key">OK</span>' + what + '<span class="sep"></span><span class="key">BACK</span>Esci';
  }

  function renderPauseBadge() {
    if (els.paused) els.paused.classList.toggle('on', state === 'player' && userPaused);
  }

  // ─── List screen ─────────────────────────────────────────────────────────────

  var focused = null;     // focused element
  var focusKey = null;    // what it represents, to restore it after re-rendering

  function sportsPresent() {
    var seen = {}, list = [];
    (events || []).forEach(function (e) {
      var name = e.sport ? e.sport.name : 'Altro';
      if (!seen[name]) { seen[name] = true; list.push({ name: name, icon: e.sport ? e.sport.icon : '🏆' }); }
    });
    return list;
  }

  function matchesFilter(e) {
    return filter === 'all' || (e.sport ? e.sport.name : 'Altro') === filter;
  }

  function cardHtml(ev, number, extraClass) {
    var last = storageGet(LS_LAST);
    var watching = extraClass === ' now';
    var sc = scoreOf(ev);
    var top = (number ? '<span class="num">' + number + '</span>' : '')
      + '<span class="comp">' + esc((ev.sport ? ev.sport.icon + ' ' : '') + (ev.comp || '')) + '</span>'
      + (ev.live ? '<span class="pill"><i></i>LIVE</span>'
        : '<span class="when">' + esc(ev.date ? dayPrefix(ev.date) + hhmm(ev.date) : '') + '</span>');
    var body = ev.teams
      ? '<div class="teams">' + teamHtml(ev.teams[0], sc && sc.s1, sc && sc.s2)
        + teamHtml(ev.teams[1], sc && sc.s2, sc && sc.s1) + '</div>'
      : '<div class="single">' + esc(ev.title) + '</div>';
    var time = sc && sc.text ? '<span class="status">' + esc(sc.text) + '</span>' : '';
    var foot = '<div class="foot">' + (watching ? '<span class="tag">▶ In visione</span>' + (time ? ' · ' + time : '')
      : (time || esc(ev.live ? liveText(ev) : (ev.date ? 'Inizia ' + startsText(ev) : 'Prossimamente')))
        + (last === ev.title ? ' · <span class="tag">Ultima vista</span>' : '')) + '</div>';
    return '<div class="card' + (ev.live ? '' : ' later') + (sc && sc.s1 ? ' scored' : '') + (extraClass || '')
      + '" data-f data-key="' + esc(ev.key) + '">'
      + '<div class="top">' + top + '</div>' + body + foot
      + (ev.live && !watching ? '<div class="play">' + ICON_PLAY + '</div>' : '') + '</div>';
  }

  /** A team's row on a card, with its score when there is one (dimmed if it's behind). */
  function teamHtml(team, score, other) {
    var behind = score && other && +score < +other;
    return '<div class="team">' + logoHtml(team) + '<span class="name">' + esc(team) + '</span>'
      + (score ? '<span class="score' + (behind ? ' behind' : '') + '">' + esc(score) + '</span>' : '') + '</div>';
  }

  function renderList() {
    if (!ui || !events) return;
    var live = liveList.filter(matchesFilter);
    var later = events.filter(function (e) { return !e.live && matchesFilter(e); }).sort(byDate);
    var total = liveList.length;

    els.summary.textContent = (total ? total + (total === 1 ? ' evento in diretta' : ' eventi in diretta') : 'Nessun evento in diretta')
      + (lastEventsAt ? ' · aggiornato alle ' + hhmm(new Date(lastEventsAt)) : '');

    var sports = sportsPresent();
    if (sports.length > 1) {
      els.chips.style.display = '';
      els.chips.innerHTML = '<div class="chip' + (filter === 'all' ? ' sel' : '') + '" data-f data-key="chip:all">Tutti</div>'
        + sports.map(function (s) {
          return '<div class="chip' + (filter === s.name ? ' sel' : '') + '" data-f data-key="chip:' + esc(s.name) + '">'
            + s.icon + ' ' + esc(s.name) + '</div>';
        }).join('');
    } else {
      els.chips.style.display = 'none';
      els.chips.innerHTML = '';
      filter = 'all';
    }

    var html = '<h2>In diretta <span class="count">' + live.length + '</span></h2>';
    html += live.length
      ? '<div class="grid">' + live.map(function (e) { return cardHtml(e, liveList.indexOf(e) + 1); }).join('') + '</div>'
      : '<div class="empty">Nessun evento in diretta in questo momento.<br>'
        + (touch ? 'Tira giù la lista o tocca' : 'Premi') + ' <b>Aggiorna</b> per ricontrollare.</div>';
    if (later.length) {
      html += '<h2>Più tardi <span class="count">' + later.length + '</span></h2>'
        + '<div class="grid">' + later.map(function (e) { return cardHtml(e, 0); }).join('') + '</div>';
    }
    els.content.innerHTML = html;
    els.refresh.classList.toggle('busy', refreshing);

    // Restore the focus: same item if still there, else the last watched match, else the first live one.
    var target = focusKey ? findByKey(focusKey) : null;
    if (!target) {
      var last = storageGet(LS_LAST), lastEv = null;
      liveList.forEach(function (e) { if (e.title === last && matchesFilter(e)) lastEv = e; });
      target = (lastEv && findByKey(lastEv.key)) || els.content.querySelector('.card') || els.refresh;
    }
    setFocus(target, true);
  }

  function findByKey(key) {
    var all = ui.querySelectorAll('[data-screen="list"] [data-key]');
    for (var i = 0; i < all.length; i++) if (all[i].getAttribute('data-key') === key) return all[i];
    var headerButtons = ui.querySelectorAll('[data-screen="list"] [data-action]');
    for (var j = 0; j < headerButtons.length; j++) {
      if ('action:' + headerButtons[j].getAttribute('data-action') === key) return headerButtons[j];
    }
    return null;
  }

  var listScroll = 0;  // how far the cards are moved up (they're moved with a transform)
  var stripScroll = 0;

  function setFocus(el, instant) {
    if (!el) return;
    if (touch) { focused = el; return; } // touched: no focus to show, and the list scrolls by itself
    if (focused && focused !== el) focused.classList.remove('focus');
    focused = el;
    el.classList.add('focus');
    var zone = zoneOf(el);
    if (zone !== 'strip') focusKey = el.getAttribute('data-key') || ('action:' + el.getAttribute('data-action'));
    if (zone === 'cards') scrollToCard(el, instant);
    else if (zone === 'strip') scrollStrip(instant);
    else setListScroll(0, instant);
  }

  function zoneOf(el) {
    if (!el || !el.closest) return null;
    if (el.closest('.row')) return 'strip';
    if (el.closest('header')) return 'header';
    if (el.closest('[data-chips]')) return 'chips';
    return 'cards';
  }

  function visibleIn(scope, selector) {
    return Array.prototype.slice.call(scope.querySelectorAll(selector)).filter(function (el) {
      return el.offsetParent !== null;
    });
  }

  /** Layout box: offsets ignore the transforms used for scrolling and for the focus zoom. */
  function box(el) {
    return { left: el.offsetLeft, top: el.offsetTop, right: el.offsetLeft + el.offsetWidth,
      bottom: el.offsetTop + el.offsetHeight, cx: el.offsetLeft + el.offsetWidth / 2, cy: el.offsetTop + el.offsetHeight / 2 };
  }

  /** The nearest element in that direction, preferring the same row or column. */
  function nearestIn(dir, candidates, from) {
    var r = box(from), best = null, bestScore = Infinity;
    candidates.forEach(function (el) {
      if (el === from) return;
      var q = box(el), main, cross;
      if (dir === 'down') { if (q.cy <= r.cy + 4) return; main = q.top - r.bottom; cross = Math.abs(q.cx - r.cx); }
      else if (dir === 'up') { if (q.cy >= r.cy - 4) return; main = r.top - q.bottom; cross = Math.abs(q.cx - r.cx); }
      else if (dir === 'right') { if (q.cx <= r.cx + 4) return; main = q.left - r.right; cross = Math.abs(q.cy - r.cy); }
      else { if (q.cx >= r.cx - 4) return; main = r.left - q.right; cross = Math.abs(q.cy - r.cy); }
      var score = Math.max(main, 0) + cross * (dir === 'left' || dir === 'right' ? 4 : 1.5);
      if (score < bestScore) { bestScore = score; best = el; }
    });
    return best;
  }

  function screenCx(el) {
    var b = el.getBoundingClientRect();
    return b.left + b.width / 2;
  }

  function closestByX(candidates, x) {
    var best = null, dist = Infinity;
    candidates.forEach(function (el) {
      var d = Math.abs(screenCx(el) - x);
      if (d < dist) { dist = d; best = el; }
    });
    return best;
  }

  /** List screen: header buttons, then the sport filters, then the cards. */
  function listMove(dir) {
    var cards = visibleIn(els.content, '.card');
    var chips = visibleIn(els.chips, '.chip');
    var buttons = visibleIn(ui.querySelector('header'), '[data-f]');
    if (!focused || !focused.isConnected || zoneOf(focused) === 'strip') { setFocus(cards[0] || buttons[0]); return; }
    var zone = zoneOf(focused), x = screenCx(focused);
    if (zone === 'cards') {
      var next = nearestIn(dir, cards, focused);
      if (next) setFocus(next);
      else if (dir === 'up') setFocus(closestByX(chips.length ? chips : buttons, x));
      return;
    }
    var row = zone === 'chips' ? chips : buttons;
    if (dir === 'left' || dir === 'right') {
      var n = nearestIn(dir, row, focused);
      if (n) setFocus(n);
      return;
    }
    if (dir === 'down') {
      if (zone === 'header' && chips.length) { setFocus(closestByX(chips, x)); return; }
      var shown = cards.filter(function (c) { return c.offsetTop + c.offsetHeight > listScroll + 10; });
      var rowTop = shown.length ? shown[0].offsetTop : 0;
      setFocus(closestByX(shown.filter(function (c) { return Math.abs(c.offsetTop - rowTop) < 10; }), x) || cards[0]);
      return;
    }
    if (dir === 'up' && zone === 'chips') setFocus(closestByX(buttons, x));
  }

  /** Keeps the focused card in view, with its section title when it's in the section's first row. */
  function scrollToCard(card, instant) {
    // not offsetParent: once moved, .content has a transform and Chrome makes it the offsetParent,
    // so the whole list would count as visible
    var scroller = card.closest('.scroller');
    var viewH = (scroller ? scroller.clientHeight : 400) - 60; // the hints bar covers the bottom
    var grid = card.parentElement, heading = grid.previousElementSibling;
    var firstRow = grid.firstElementChild && Math.abs(card.offsetTop - grid.firstElementChild.offsetTop) < 10;
    var top = firstRow && heading ? heading.offsetTop - 8 : card.offsetTop - 20;
    var bottom = card.offsetTop + card.offsetHeight + 20;
    var next = listScroll;
    if (top < next) next = top;
    else if (bottom > next + viewH) next = bottom - viewH;
    if (firstRow && heading && !heading.previousElementSibling) next = 0;
    setListScroll(Math.max(0, next), instant);
  }

  function setListScroll(y, instant) {
    listScroll = y;
    var content = els.content;
    if (!content) return;
    if (instant) content.style.transition = 'none';
    content.style.transform = 'translateY(' + (-y) + 'px)';
    if (instant) { void content.offsetHeight; content.style.transition = ''; }
  }

  function activate(el) {
    if (!el) return;
    var action = el.getAttribute('data-action');
    if (action === 'refresh') { refresh(); return; }
    if (action === 'pointer') { setMode('pointer'); return; }
    if (action === 'settings') { post('tv_settings', {}); return; }
    var key = el.getAttribute('data-key') || '';
    if (key.indexOf('chip:') === 0) {
      filter = key.slice(5);
      focusKey = key;
      renderList();
      return;
    }
    var ev = eventByKey(key);
    if (ev) play(ev);
  }

  function eventByKey(key) {
    if (!events) return null;
    for (var i = 0; i < events.length; i++) if (events[i].key === key) return events[i];
    return null;
  }

  function refresh() {
    if (refreshing) return;
    refreshing = true;
    if (els.refresh) els.refresh.classList.add('busy');
    if (!pageRefresh()) { refreshing = false; endPull(); toast('Impossibile aggiornare: riapri gli eventi'); }
    setTimeout(function () {
      if (!refreshing) return;
      refreshing = false;
      if (els.refresh) els.refresh.classList.remove('busy');
      endPull();
      toast('Il server non risponde, riprova');
    }, 15000);
  }

  // ─── Pull to refresh (a phone) ───────────────────────────────────────────────

  var PULL_MAX = 110, PULL_GO = 70; // px of the circle's way down: the most, and enough to refresh
  var pull = null;                   // { y0, d } while a finger pulls the list down from its top
  var pullBusy = false;              // the circle stays and spins until the refresh ends

  function setUpPull() {
    var sc = els.scroller;
    sc.addEventListener('touchstart', function (e) {
      pull = null;
      if (state !== 'list' || refreshing || sc.scrollTop > 0 || e.touches.length !== 1) return;
      pull = { y0: e.touches[0].clientY, d: 0 };
    }, { passive: true });
    sc.addEventListener('touchmove', function (e) {
      if (!pull) return;
      var dy = e.touches[0].clientY - pull.y0;
      if (!pull.d) {
        // upwards, or the browser already scrolls: a scroll, not a pull
        if (dy < 0 || sc.scrollTop > 0 || !e.cancelable) { pull = null; return; }
        if (dy === 0) return;
      }
      e.preventDefault(); // no native overscroll while pulling
      pull.d = Math.max(0.1, Math.min(PULL_MAX, dy * 0.55));
      showPull(pull.d, false);
    }, { passive: false });
    var end = function () {
      if (!pull) return;
      var go = pull.d >= PULL_GO;
      pull = null;
      if (go && !refreshing) {
        pullBusy = true;
        showPull(PULL_GO, true);
        refresh();
      } else {
        showPull(0, true);
      }
    };
    sc.addEventListener('touchend', end);
    sc.addEventListener('touchcancel', end);
  }

  function showPull(d, animate) {
    var ptr = els.ptr;
    if (!ptr) return;
    ptr.style.top = els.scroller.offsetTop + 'px';
    ptr.classList.toggle('back', !!animate);
    ptr.classList.toggle('busy', pullBusy);
    ptr.style.transform = 'translateY(' + (d - 50) + 'px)';
    ptr.style.opacity = d > 0 ? String(Math.min(1, d / PULL_GO)) : '0';
    // the arrow turns with the pull; while refreshing the spin animation takes over
    ptr.firstChild.style.transform = 'rotate(' + Math.round(d * 3) + 'deg)';
  }

  // The refresh ended, failed or was left: the circle goes back up.
  function endPull() {
    if (!pullBusy) return;
    pullBusy = false;
    showPull(0, true);
  }

  // ─── Player overlay ──────────────────────────────────────────────────────────

  var bannerTimer = 0, stripOpen = false, stripTimer = 0;
  var bannerShown = null; // { ev, opts } of the banner, to redraw it when the score changes

  function bannerHtml(ev, opts) {
    opts = opts || {};
    var number = liveList.indexOf(ev) + 1;
    var logo = ev.teams ? logoHtml(ev.teams[0]) : '';
    var logo2 = ev.teams ? logoHtml(ev.teams[1]) : '';
    var meta = [];
    if (opts.zap) meta.push('<span class="zapnum">' + (number || '·') + '</span>');
    else meta.push('<span class="pill" style="margin:0"><i></i>LIVE</span>');
    if (ev.comp) meta.push('<span>' + esc((ev.sport ? ev.sport.icon + ' ' : '') + ev.comp) + '</span>');
    var sc = scoreOf(ev);
    if (sc && sc.text) meta.push('<span class="status">' + esc(sc.text) + '</span>');
    else if (ev.date) meta.push('<span>' + esc(liveText(ev)) + '</span>');
    var side = '<div class="side"><div class="clock" data-clock>' + hhmm(new Date()) + '</div>'
      + (!opts.zap && viewers != null ? '<div>👁 <span data-viewers>' + formatCount(viewers) + '</span> spettatori</div>'
        : (!opts.zap ? '<div style="display:none">👁 <span data-viewers></span></div>' : ''))
      + '</div>';
    return '<div class="info"><div class="meta">' + meta.join('') + '</div>'
      + '<div class="title">' + logo + (ev.teams && sc && sc.s1
        ? '<span>' + esc(ev.teams[0]) + '</span><span class="bscore">' + esc(sc.s1) + ' – ' + esc(sc.s2) + '</span>'
          + '<span>' + esc(ev.teams[1]) + '</span>'
        : '<span>' + esc(ev.title) + '</span>') + logo2 + '</div>'
      + '<div class="hintrow">'
      + (opts.zap ? '<span>Passo a questo evento…</span>'
        : touch ? '<div class="btn" data-action="pause">' + (userPaused ? ICON_PLAY + 'Riprendi' : ICON_PAUSE + 'Pausa') + '</div>'
          + '<div class="btn icon" data-action="mute" title="' + (muted ? 'Riattiva audio' : 'Silenzia') + '">'
          + (muted ? ICON_MUTED : ICON_SOUND) + '</div>'
          + (liveList.length > 1 ? '<div class="btn" data-action="strip">' + ICON_LIST + 'Cambia evento</div>' : '')
          + '<div class="btn" data-action="exit">' + ICON_BACK + 'Tutti gli eventi</div>'
        : '<span><span class="key">▲▼</span>Cambia evento</span><span><span class="key">OK</span>Elenco</span>'
          + '<span><span class="key">⏯</span>Pausa</span><span><span class="key">BACK</span>Tutti gli eventi</span>')
      + '</div></div>' + side;
  }

  function showBanner(ms) {
    if (!current || !els.banner) return;
    hideStrip();
    bannerShown = { ev: current, opts: null };
    els.banner.innerHTML = bannerHtml(current);
    els.banner.classList.add('on');
    clearTimeout(bannerTimer);
    bannerTimer = setTimeout(hideBanner, ms || 5000);
  }

  function showZap(ev) {
    hideStrip();
    bannerShown = { ev: ev, opts: { zap: true } };
    els.banner.innerHTML = bannerHtml(ev, bannerShown.opts);
    els.banner.classList.add('on');
    clearTimeout(bannerTimer);
    bannerTimer = setTimeout(hideBanner, 4000);
  }

  function hideBanner() {
    clearTimeout(bannerTimer);
    if (els.banner) els.banner.classList.remove('on');
  }

  function openStrip() {
    if (!liveList.length) return;
    hideBanner();
    stripOpen = true;
    renderStrip();
    els.strip.classList.add('on');
    bumpStrip();
  }

  function renderStrip() {
    if (!stripOpen || !els.row) return;
    var keep = focused && focused.closest && focused.closest('.row') ? focused.getAttribute('data-key') : null;
    els.row.innerHTML = liveList.map(function (e, i) {
      return cardHtml(e, i + 1, current && e.title === current.title ? ' now' : '');
    }).join('');
    var cards = els.row.querySelectorAll('.card'), target = null;
    for (var i = 0; i < cards.length; i++) {
      var k = cards[i].getAttribute('data-key'), ev = eventByKey(k);
      if (keep ? k === keep : (ev && current && ev.title === current.title)) target = cards[i];
    }
    setFocus(target || cards[0], true);
    if (touch && (target || cards[0])) els.row.scrollLeft = Math.max(0, (target || cards[0]).offsetLeft - 16);
  }

  function scrollStrip(instant) {
    if (!focused || zoneOf(focused) !== 'strip') return;
    var row = els.row, firstCard = row.firstElementChild;
    var viewW = row.parentElement.clientWidth - 96;
    var left = focused.offsetLeft - firstCard.offsetLeft, right = left + focused.offsetWidth;
    var next = stripScroll;
    if (left - 20 < next) next = left - 20;
    else if (right + 20 > next + viewW) next = right + 20 - viewW;
    stripScroll = Math.max(0, next);
    if (instant) row.style.transition = 'none';
    row.style.transform = 'translateX(' + (-stripScroll) + 'px)';
    if (instant) { void row.offsetHeight; row.style.transition = ''; }
  }

  function stripMove(dir) {
    var cards = visibleIn(els.row, '.card');
    var i = cards.indexOf(focused);
    var next = cards[i + (dir === 'right' ? 1 : -1)];
    if (next) setFocus(next);
  }

  function hideStrip() {
    stripOpen = false;
    clearTimeout(stripTimer);
    if (els.strip) els.strip.classList.remove('on');
  }

  function bumpStrip() {
    clearTimeout(stripTimer);
    stripTimer = setTimeout(hideStrip, 12000);
  }

  // ─── Toast ───────────────────────────────────────────────────────────────────

  var toastTimer = 0;
  function toast(text, ms) {
    if (mode !== 'tv' || !els.toast) { post('tv_toast', { text: text }); return; }
    els.toast.textContent = text;
    els.toast.classList.toggle('low', state === 'list'); // the header buttons are at the top
    els.toast.classList.add('on');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { els.toast.classList.remove('on'); }, ms || 3500);
  }

  // ─── Modes ───────────────────────────────────────────────────────────────────

  /** tv: this interface. pointer: the original page, with the app's pointer. */
  function setMode(m) {
    if (mode === m) return;
    mode = m;
    if (m === 'tv') {
      // While in pointer mode the user may have started or stopped a video on the page itself.
      if (playingVideo() && (state === 'list' || state === 'starting')) {
        if (!current) current = guessCurrent();
        if (current) { setState('player'); enterFullscreen(); showBanner(5000); post('tv_mode', { mode: m }); return; }
      }
      if (state === 'player' && !mainVideo()) state = 'list';
    } else {
      hideStrip();
      hideBanner();
    }
    if (host) host.style.display = m === 'tv' ? 'block' : 'none';
    setState(state);
    post('tv_mode', { mode: m });
    if (m === 'pointer') toast(touch ? 'Pagina originale: vai indietro per tornare agli eventi'
      : 'Pagina originale: BACK per tornare agli eventi');
  }

  function guessCurrent() {
    var text = normText(document.body ? document.body.innerText : '');
    for (var i = 0; i < liveList.length; i++) {
      if (text.indexOf('stai guardando') >= 0 && text.indexOf(normText(liveList[i].title)) >= 0) return liveList[i];
    }
    return null;
  }

  window.__tvSetMode = function (m) { setMode(m === 'pointer' ? 'pointer' : 'tv'); return true; };

  // ─── Taps (a phone) ──────────────────────────────────────────────────────────

  function onTap(e) {
    var t = e.target;
    var el = t && t.closest ? t.closest('[data-action],[data-f]') : null;
    var action = el ? el.getAttribute('data-action') : null;
    if (state === 'player') {
      if (action === 'pause') { togglePause(); showBanner(5000); return; }
      if (action === 'mute') { setMuted(!muted); showBanner(5000); return; }
      if (action === 'strip') { openStrip(); return; }
      if (action === 'exit') { exitPlayer(); return; }
      if (el && el.closest('.row')) { // a match of the strip
        var ev = eventByKey(el.getAttribute('data-key'));
        hideStrip();
        if (ev && (!current || ev.title !== current.title)) play(ev); else showBanner(4000);
        return;
      }
      if (t.closest && t.closest('.strip')) { bumpStrip(); return; }
      // on the video: shows the controls, or hides them
      if (stripOpen || els.banner.classList.contains('on')) { hideStrip(); hideBanner(); } else showBanner(5000);
      return;
    }
    if (action === 'reopen') { reopen(); return; }
    if (action === 'list') { backToList(); return; }
    if (action === 'cancel') { exitPlayer(); return; }
    if (el && state === 'list') activate(el);
  }

  // ─── Keys ────────────────────────────────────────────────────────────────────

  window.__tvKey = function (key, repeat) {
    try { return handleKey(key, repeat || 0); } catch (e) { log('key ' + key + ': ' + e); return key !== 'back'; }
  };

  function digit(key) {
    var m = /^d(\d)$/.exec(key);
    return m ? +m[1] : -1;
  }

  function handleKey(key, repeat) {
    if (mode !== 'tv') return false;
    var d = digit(key);

    if (state === 'boot') {
      if (key === 'menu') { setMode('pointer'); return true; }
      return key !== 'back';
    }
    if (state === 'error') {
      if (key === 'ok' && !repeat) {
        if (errorInfo && errorInfo.kind === 'decoder') backToList(); else reopen();
        return true;
      }
      if (key === 'menu') { clearTimeout(reopenTimer); setMode('pointer'); return true; }
      return key !== 'back';
    }
    if (state === 'starting') {
      if (key === 'back') { exitPlayer(); return true; }
      return true;
    }
    if (state === 'list') {
      switch (key) {
        case 'up': case 'down': case 'left': case 'right': listMove(key); return true;
        case 'chup': listMove('up'); listMove('up'); return true;
        case 'chdown': listMove('down'); listMove('down'); return true;
        case 'ok': if (!repeat) activate(focused); return true;
        case 'menu': setMode('pointer'); return true;
        case 'back':
          if (filter !== 'all') { filter = 'all'; focusKey = null; renderList(); return true; }
          return false;
      }
      if (d > 0 && !repeat) { playNumber(d); return true; }
      return true;
    }
    if (state === 'player') {
      if (stripOpen) {
        bumpStrip();
        switch (key) {
          case 'left': case 'right':
            stripMove(key); return true;
          case 'ok':
            if (repeat) return true;
            var ev = eventByKey(focused && focused.getAttribute('data-key'));
            hideStrip();
            if (ev && (!current || ev.title !== current.title)) play(ev); else showBanner(4000);
            return true;
          case 'back': case 'up': case 'down': case 'menu':
            hideStrip(); return true;
        }
      }
      switch (key) {
        case 'up': case 'chup': zapBy(-1); return true;
        case 'down': case 'chdown': zapBy(1); return true;
        case 'ok': if (!repeat) openStrip(); return true;
        case 'left': case 'right': case 'info': showBanner(5000); return true;
        case 'playpause': case 'play': case 'pause':
          if (!repeat) togglePause(); showBanner(3000); return true;
        case 'stop': exitPlayer(); return true;
        case 'menu': setMode('pointer'); return true;
        case 'back': exitPlayer(); return true;
      }
      if (d > 0 && !repeat) { playNumber(d); return true; }
      return true;
    }
    return false;
  }

  // ─── Boot ────────────────────────────────────────────────────────────────────

  function onReady() {
    build();
    // The page didn't load any events in time: it changed, or it's showing something else.
    setTimeout(function () {
      if (state === 'boot' && !events) {
        log('no events after 20 s: falling back to the pointer');
        setMode('pointer');
        toast(touch ? 'Vista degli eventi non disponibile: ecco la pagina originale'
          : 'Vista TV non disponibile: uso il puntatore sulla pagina');
      }
    }, 20000);
    setTimeout(function () {
      if (state === 'boot' && els['boot-text']) els['boot-text'].textContent = 'Verifica dell\'accesso in corso…';
    }, 5000);
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', onReady);
  else onReady();
})();
