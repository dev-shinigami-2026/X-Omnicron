// X Omnicron web viewer: shows a computer's screen in a browser (made for iPad, works in any
// modern browser) and turns touch into mouse input. It speaks the same session protocol as the
// apps: see BrowserChannel.kt (handshake) and ScreenShareService.kt / RemoteControlService.kt.
// Plain JavaScript, no libraries; everything comes from the computer that serves this page.
'use strict';

(() => {
  const MSG_CONTROL = 1, MSG_DATA = 2, SCREEN_CHANNEL = 4;
  const LONG_PRESS_MS = 500, SLOP = 12, SCROLL_STEP = 40, SCROLL_STEP_X = 52;
  const enc = new TextEncoder(), dec = new TextDecoder();
  const $ = (id) => document.getElementById(id);

  // ------------------------------------------------------------------ small helpers

  const b64 = (u8) => { let s = ''; for (let i = 0; i < u8.length; i++) s += String.fromCharCode(u8[i]); return btoa(s); };
  const unb64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
  const concat = (...parts) => {
    const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
    let o = 0; for (const p of parts) { out.set(p, o); o += p.length; }
    return out;
  };
  const sha256 = async (...parts) => new Uint8Array(await crypto.subtle.digest('SHA-256', concat(...parts)));

  function show(viewId) {
    for (const v of document.querySelectorAll('.view')) v.hidden = v.id !== viewId;
    $('panel').hidden = false;
    $('stage').hidden = true;
  }
  function setText(sel, text) { for (const el of document.querySelectorAll(sel)) el.textContent = text; }

  // ------------------------------------------------------------------ this browser's identity

  // An ECDSA P-256 key pair made here; the private key can't be read, only used to sign. It is the
  // device's identity: the computer recognises it, and asks to pair again if it is ever lost.
  function db() {
    return new Promise((resolve, reject) => {
      const r = indexedDB.open('xo-web', 1);
      r.onupgradeneeded = () => r.result.createObjectStore('kv');
      r.onsuccess = () => resolve(r.result);
      r.onerror = () => reject(r.error);
    });
  }
  async function kv(key, value) {
    const d = await db();
    return new Promise((resolve, reject) => {
      const tx = d.transaction('kv', value === undefined ? 'readonly' : 'readwrite');
      const r = value === undefined ? tx.objectStore('kv').get(key) : tx.objectStore('kv').put(value, key);
      r.onsuccess = () => resolve(value === undefined ? r.result : value);
      r.onerror = () => reject(r.error);
    });
  }
  async function identity() {
    let pair = await kv('key');
    if (!pair) {
      pair = await crypto.subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign', 'verify']);
      await kv('key', pair);
    }
    return { pair, spki: new Uint8Array(await crypto.subtle.exportKey('spki', pair.publicKey)) };
  }

  function guessDevice() {
    const ua = navigator.userAgent;
    const iPad = /iPad/.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
    if (iPad) return { name: 'iPad', os: 'iPadOS' };
    if (/iPhone/.test(ua)) return { name: 'iPhone', os: 'iOS' };
    if (/Android/.test(ua)) return { name: 'Android tablet', os: 'Android' };
    if (/Windows/.test(ua)) return { name: 'Web browser', os: 'Windows' };
    if (/Mac OS X/.test(ua)) return { name: 'Web browser', os: 'macOS' };
    if (/Linux|CrOS/.test(ua)) return { name: 'Web browser', os: /CrOS/.test(ua) ? 'ChromeOS' : 'Linux' };
    return { name: 'Web browser', os: 'Unknown' };
  }
  const device = guessDevice();
  const deviceName = () => (localStorage.getItem('xo.name') || device.name).slice(0, 64);

  // ------------------------------------------------------------------ connection state

  let ws = null, me = null;
  let pc = { id: '', name: 'the computer' };
  let phase = 'closed';           // closed | hello | session
  let nonce = null, binding = null, code = '';
  let connected = false;          // paired and connected (services are talking)
  let pairing = false, iAccepted = false;
  let ended = null;               // why the session ended, if it did
  let retryMs = 1000, retryTimer = 0;
  let screenState = null, controlState = null;
  let viewing = null;             // { id, name, virtual } while a screen is shown
  const pairedKey = () => 'xo.paired.' + pc.id;

  function connect() {
    clearTimeout(retryTimer);
    if (ws) { try { ws.close(); } catch (e) {} }
    phase = 'hello'; connected = false; pairing = false; iAccepted = false; ended = null;
    if (!viewing) { show('v-connecting'); setText('#connecting-text', 'Connecting to the computer…'); }
    ws = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
    ws.binaryType = 'arraybuffer';
    ws.onmessage = (e) => onMessage(new Uint8Array(e.data)).catch((err) => console.error(err));
    ws.onclose = () => onClosed();
  }

  function send(bytes) { if (ws && ws.readyState === 1) ws.send(bytes); }
  function sendJson(obj) { send(enc.encode(JSON.stringify(obj))); }
  function control(t, body) { send(concat(new Uint8Array([MSG_CONTROL]), enc.encode(JSON.stringify(Object.assign({ t }, body || {}))))); }

  function onClosed() {
    ws = null;
    const wasConnected = connected;
    connected = false;
    if (ended) return finish(ended.title, ended.text, ended.retry);
    if (wasConnected || viewing) {
      // A dropped link (sleep, Wi-Fi change): keep the picture and come back by ourselves.
      if (viewing) banner('Reconnecting…');
      retryTimer = setTimeout(connect, retryMs);
      retryMs = Math.min(retryMs * 2, 8000);
      return;
    }
    finish('Can\'t reach the computer', 'Check that X Omnicron is running on the computer, that the web viewer is turned on in its Settings, and that this device is on the same Wi-Fi or hotspot.', true);
  }

  function finish(title, text, retry) {
    stopViewing(false);
    $('msg-title').textContent = title;
    $('msg-text').textContent = text;
    $('msg-retry').hidden = !retry;
    show('v-message');
  }

  async function onMessage(m) {
    if (phase === 'hello') return onHandshake(JSON.parse(dec.decode(m)));
    if (m.length === 0) return;
    if (m[0] === MSG_CONTROL) return onControl(JSON.parse(dec.decode(m.subarray(1))));
    if (m[0] === MSG_DATA && m.length > 1 && m[1] === SCREEN_CHANNEL) return onFrameChunk(m.subarray(2));
  }

  // ------------------------------------------------------------------ handshake (BrowserChannel.kt)

  async function onHandshake(j) {
    if (j.t === 'web_hello') {
      pc = { id: String(j.id || ''), name: String(j.name || 'the computer') };
      setText('#pc-name', pc.name); setText('.pc', pc.name);
      nonce = unb64(j.nonce);
      const sig = new Uint8Array(await crypto.subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, me.pair.privateKey,
        concat(enc.encode('xo-web-auth-v1'), nonce, enc.encode(pc.id))));
      sendJson({ t: 'web_auth', pub: b64(me.spki), sig: b64(sig), name: deviceName(), os: device.os });
      const h = await sha256(enc.encode('xo-web-sas-v1'), nonce, me.spki);
      code = String((((h[0] << 24) >>> 0) + (h[1] << 16) + (h[2] << 8) + h[3]) % 1000000).padStart(6, '0');
      binding = await sha256(enc.encode('xo-web-binding-v1'), nonce, me.spki);
    } else if (j.t === 'web_ok') {
      phase = 'session';
      retryMs = 1000;
      control('status', { trusted: localStorage.getItem(pairedKey()) === '1', name: deviceName() });
    } else if (j.t === 'web_fail') {
      ended = { title: 'Connection refused', text: String(j.reason || 'The computer refused this browser.'), retry: true };
    }
  }

  // ------------------------------------------------------------------ session (OmnicronNode.Session)

  function onControl(j) {
    switch (j.t) {
      case 'ping': return control('pong', { ts: j.ts || 0 });
      case 'status':
        if (j.trusted === false && localStorage.getItem(pairedKey()) === '1') {
          // The computer forgot this device (removed, or reinstalled): pair again.
          localStorage.removeItem(pairedKey());
          control('status', { trusted: false, name: deviceName() });
        }
        if (j.trusted === false || localStorage.getItem(pairedKey()) !== '1') startPairing();
        return;
      case 'pair_accept': $('pair-status').textContent = 'Confirmed on the computer.' + (iAccepted ? '' : ' Now confirm here.'); return;
      case 'pair_reject':
        ended = j.reason === 'timeout'
          ? { title: 'Pairing timed out', text: 'Nobody confirmed in time. Try again.', retry: true }
          : { title: 'Pairing declined', text: pc.name + ' declined pairing with this device.', retry: true };
        return;
      case 'reject':
        ended = { title: 'Not accepting new devices', text: 'Turn on "Accept new pairings" in X Omnicron on ' + pc.name + ', then try again.', retry: true };
        return;
      case 'pw_req': case 'pw_bad': return askPassword(j);
      case 'pw_ok': $('pw-status').textContent = 'Password accepted.'; show('v-pair'); return;
      case 'pw_locked':
        ended = { title: 'Pairing paused', text: 'Too many wrong passwords. Try again in ' + Math.max(1, Math.round((j.ms || 0) / 1000)) + ' s.', retry: true };
        return;
      case 'revoke':
        localStorage.removeItem(pairedKey());
        ended = { title: 'Removed', text: pc.name + ' removed this device from its trusted devices. Pair again to use it.', retry: true };
        return;
      case 'bye':
        ended = { title: 'Disconnected', text: pc.name + ' ended the connection.', retry: true };
        return;
      case 'devinfo': return becomeConnected();
      case 'sd_state': becomeConnected(); screenState = j; return renderScreens();
      case 'rc_state': becomeConnected(); controlState = j; return renderScreens();
      case 'sd_end': return onStreamEnded(String(j.reason || 'ended by the computer'));
      case 'sd_cur': return onPointer(j);
      case 'sd_cimg': return onPointerShape(j);
      case 'sd_stat': return onStats(j);
    }
  }

  function startPairing() {
    if (pairing || connected) return;
    pairing = true; iAccepted = false;
    $('pair-code').textContent = code.slice(0, 3) + ' ' + code.slice(3);
    $('device-name').value = deviceName();
    $('pair-status').textContent = 'Then confirm on the computer too.';
    $('pair-yes').disabled = false;
    show('v-pair');
  }

  function becomeConnected() {
    if (connected) return;
    connected = true; pairing = false;
    localStorage.setItem(pairedKey(), '1');
    retryMs = 1000;
    if (viewing) { startStream(viewing); banner(null); } else renderScreens();
  }

  async function askPassword(j) {
    show('v-password');
    $('pw-status').textContent = j.t === 'pw_bad'
      ? 'Wrong password.' + (j.left != null ? ' ' + j.left + ' attempts left before a pause.' : '')
      : '';
    $('pw-input').value = '';
    $('pw-input').focus();
    $('pw-form').onsubmit = async (e) => {
      e.preventDefault();
      $('pw-go').disabled = true;
      $('pw-status').textContent = 'Checking…';
      try {
        // The password never leaves this device: only a one-time proof does (ConnectionPassword.kt).
        const base = await crypto.subtle.importKey('raw', enc.encode($('pw-input').value), 'PBKDF2', false, ['deriveBits']);
        const bits = new Uint8Array(await crypto.subtle.deriveBits(
          { name: 'PBKDF2', hash: 'SHA-256', salt: unb64(j.salt), iterations: Math.min(Math.max(j.iter | 0, 10000), 5000000) }, base, 256));
        const mac = await crypto.subtle.importKey('raw', bits, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
        const proof = new Uint8Array(await crypto.subtle.sign('HMAC', mac, concat(enc.encode('xo-pw-v1'), unb64(j.nonce), binding)));
        $('pw-input').value = '';
        control('pw_proof', { proof: b64(proof) });
      } finally {
        $('pw-go').disabled = false;
      }
    };
  }

  $('pair-yes').onclick = () => {
    const name = $('device-name').value.trim().slice(0, 64);
    if (name) { localStorage.setItem('xo.name', name); control('info', { name }); }
    iAccepted = true;
    $('pair-yes').disabled = true;
    $('pair-status').textContent = 'Waiting for ' + pc.name + ' to confirm…';
    control('pair_accept');
  };
  $('pair-no').onclick = () => {
    control('pair_reject');
    ended = { title: 'Pairing cancelled', text: 'Nothing was paired.', retry: true };
    if (ws) ws.close();
  };
  $('msg-retry').onclick = () => connect();
  $('screens-refresh').onclick = () => control('sd_list');

  // ------------------------------------------------------------------ choosing a screen

  function renderScreens() {
    if (!connected || viewing) return;
    show('v-screens');
    const list = $('screen-list');
    list.textContent = '';
    const s = screenState;
    const hint = $('screens-hint');
    if (!s) { hint.textContent = 'Asking ' + pc.name + ' for its screens…'; return; }
    if (s.unavailable) { hint.textContent = pc.name + ' can\'t share its screen: ' + s.unavailable; return; }
    if (!s.allowed) {
      hint.textContent = 'On ' + pc.name + ', allow "See this screen" for ' + deviceName() +
        ' (X Omnicron → Devices → ' + deviceName() + ' → Permissions). This page updates by itself.';
      return;
    }
    const canTouch = controlState && controlState.allowed && !controlState.unavailable;
    hint.textContent = canTouch
      ? 'Touch works as the mouse: tap to click, drag to drag, hold for a right click, two fingers to scroll.'
      : 'View only. To use touch as the mouse, allow "Control the mouse" for ' + deviceName() + ' on ' + pc.name + '.';
    for (const d of s.displays || []) {
      const b = document.createElement('button');
      if (d.virtual) b.className = 'virtual';
      const title = document.createElement('span');
      title.textContent = d.virtual ? 'Extend: use as a second screen' : 'Show ' + d.name;
      const small = document.createElement('small');
      small.textContent = d.name + ' · ' + d.w + ' × ' + d.h + (d.hz ? ' · ' + d.hz + ' Hz' : '');
      b.append(title, small);
      b.onclick = () => startViewing({ id: d.id, name: d.name, virtual: !!d.virtual });
      list.append(b);
    }
    if (!(s.displays || []).length) hint.textContent = pc.name + ' reported no screens.';
  }

  // ------------------------------------------------------------------ the picture

  const canvas = $('picture'), ctx = canvas.getContext('2d', { alpha: false });
  const pointerImg = $('pointer');
  let rect = { x: 0, y: 0, w: 1, h: 1 };
  let paint = Promise.resolve();
  const shapes = new Map();
  let pointer = { x: 0.5, y: 0.5, visible: false, shape: 0 };
  let wakeLock = null;

  function startViewing(d) {
    viewing = d;
    $('panel').hidden = true;
    $('stage').hidden = false;
    $('t-title').textContent = d.name + ' · ' + pc.name;
    canvas.width = 1; canvas.height = 1;
    layout();
    showToolbar();
    startStream(d);
    keepAwake();
  }

  function startStream(d) {
    const dpr = Math.min(window.devicePixelRatio || 1, 3);
    const w = Math.round(Math.max(screen.width, screen.height) * dpr);
    const h = Math.round(Math.min(screen.width, screen.height) * dpr);
    paint = Promise.resolve();
    control('sd_start', { d: d.id, w, h, fps: 60, mode: 'balanced', res: 'auto', adapt: true, autoFps: true });
  }

  function stopViewing(tell) {
    if (!viewing) return;
    if (tell) control('sd_stop');
    viewing = null;
    pointerImg.hidden = true;
    if (wakeLock) { wakeLock.release().catch(() => {}); wakeLock = null; }
    if (document.fullscreenElement && document.exitFullscreen) document.exitFullscreen().catch(() => {});
  }

  function onStreamEnded(reason) {
    if (!viewing) return;
    stopViewing(false);
    renderScreens();
    $('screens-hint').textContent = 'The screen stopped: ' + reason + '.';
  }

  // Wire form (ScreenShareService.kt): [seq i32][flags u8][w u16][h u16][n u16] then per tile
  // [x u16][y u16][w u16][h u16][len i32][jpeg]. Chunks are drawn strictly in order.
  function onFrameChunk(buf) {
    if (!viewing) return;
    let c;
    try {
      const v = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
      let o = 0;
      c = { seq: v.getInt32(o), last: (v.getUint8(o + 4) & 1) === 1, w: v.getUint16(o + 5), h: v.getUint16(o + 7), tiles: [] };
      const n = v.getUint16(o + 9); o = 11;
      for (let i = 0; i < n; i++) {
        const t = { x: v.getUint16(o), y: v.getUint16(o + 2), w: v.getUint16(o + 4), h: v.getUint16(o + 6) };
        const len = v.getInt32(o + 8); o += 12;
        if (len <= 0 || o + len > buf.length || t.x + t.w > c.w || t.y + t.h > c.h) throw new Error('bad tile');
        t.jpeg = buf.slice(o, o + len); o += len;
        c.tiles.push(t);
      }
    } catch (e) {
      control('sd_full');
      return;
    }
    const decoded = c.tiles.map((t) => createImageBitmap(new Blob([t.jpeg], { type: 'image/jpeg' })).catch(() => null));
    paint = paint.then(async () => {
      const images = await Promise.all(decoded);
      if (!viewing) return;
      if (canvas.width !== c.w || canvas.height !== c.h) { canvas.width = c.w; canvas.height = c.h; layout(); }
      let broken = false;
      c.tiles.forEach((t, i) => {
        const img = images[i];
        if (!img) { broken = true; return; }
        ctx.drawImage(img, t.x, t.y, t.w, t.h);
        if (img.close) img.close();
      });
      if (broken) control('sd_full');
      if (c.last) control('sd_ack', { seq: c.seq });
    });
  }

  // Letterbox the picture into the window, keeping the computer's aspect ratio.
  function layout() {
    const vw = window.innerWidth, vh = window.innerHeight;
    const s = Math.min(vw / canvas.width, vh / canvas.height);
    const w = canvas.width * s, h = canvas.height * s;
    rect = { x: (vw - w) / 2, y: (vh - h) / 2, w, h };
    Object.assign(canvas.style, { left: rect.x + 'px', top: rect.y + 'px', width: w + 'px', height: h + 'px' });
    drawPointer();
  }
  window.addEventListener('resize', layout);

  function onPointer(j) {
    pointer = { x: +j.x, y: +j.y, visible: !!j.v, shape: j.s || 0 };
    drawPointer();
  }
  function onPointerShape(j) {
    if (typeof j.png !== 'string' || j.png.length > 400000) return;
    shapes.set(j.s, { src: 'data:image/png;base64,' + j.png, w: j.w, h: j.h, hx: j.hx || 0, hy: j.hy || 0, dw: j.dw || 1920 });
    drawPointer();
  }
  function drawPointer() {
    const sh = shapes.get(pointer.shape);
    if (!viewing || !pointer.visible || !sh) { pointerImg.hidden = true; return; }
    const k = rect.w / sh.dw;
    if (pointerImg.getAttribute('src') !== sh.src) pointerImg.src = sh.src;
    Object.assign(pointerImg.style, {
      width: sh.w * k + 'px', height: sh.h * k + 'px',
      left: rect.x + pointer.x * rect.w - sh.hx * k + 'px', top: rect.y + pointer.y * rect.h - sh.hy * k + 'px',
    });
    pointerImg.hidden = false;
  }

  function onStats(j) {
    $('t-stats').textContent = j.fps + ' fps · ' + j.lat + ' ms · ' + (j.kbps / 1000).toFixed(1) + ' Mb/s · ' + j.q + '%';
  }

  async function keepAwake() {
    try { if (navigator.wakeLock && viewing && !wakeLock) wakeLock = await navigator.wakeLock.request('screen'); } catch (e) {}
  }
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState !== 'visible') { wakeLock = null; return; }
    keepAwake();
    if (!ws && (viewing || connected)) connect();
  });

  // ------------------------------------------------------------------ toolbar and messages

  let toolbarTimer = 0;
  function showToolbar() {
    $('toolbar').classList.remove('hidden');
    clearTimeout(toolbarTimer);
    toolbarTimer = setTimeout(() => $('toolbar').classList.add('hidden'), 4000);
  }
  function toggleToolbar() {
    if ($('toolbar').classList.contains('hidden')) showToolbar(); else $('toolbar').classList.add('hidden');
  }
  function banner(text) { const b = $('banner'); b.hidden = !text; if (text) b.textContent = text; }

  $('t-back').onclick = () => { stopViewing(true); renderScreens(); };
  $('t-info').onclick = () => { $('t-stats').hidden = !$('t-stats').hidden; showToolbar(); };
  const fsTarget = document.documentElement;
  const canFull = !!(fsTarget.requestFullscreen || fsTarget.webkitRequestFullscreen);
  $('t-full').hidden = !canFull;
  $('t-full').onclick = () => {
    if (document.fullscreenElement || document.webkitFullscreenElement) (document.exitFullscreen || document.webkitExitFullscreen).call(document);
    else (fsTarget.requestFullscreen || fsTarget.webkitRequestFullscreen).call(fsTarget);
    showToolbar();
  };

  // ------------------------------------------------------------------ touch as the mouse

  const canTouch = () => !!(viewing && controlState && controlState.allowed && !controlState.unavailable);
  const toScreen = (cx, cy) => {
    if (cx < rect.x || cy < rect.y || cx > rect.x + rect.w || cy > rect.y + rect.h) return null;
    return { x: Math.min(1, Math.max(0, (cx - rect.x) / rect.w)), y: Math.min(1, Math.max(0, (cy - rect.y) / rect.h)) };
  };
  // Pointer moves are sent at most once per frame; the latest one wins.
  let pendingPoint = null, pointScheduled = false;
  function pointAt(p) {
    pointer = Object.assign({}, pointer, { x: p.x, y: p.y });
    drawPointer();
    pendingPoint = p;
    if (pointScheduled) return;
    pointScheduled = true;
    requestAnimationFrame(() => {
      pointScheduled = false;
      if (pendingPoint && viewing) control('rc_a', { d: viewing.id, x: +pendingPoint.x.toFixed(5), y: +pendingPoint.y.toFixed(5) });
      pendingPoint = null;
    });
  }
  function flushPoint() {
    if (pendingPoint && viewing) control('rc_a', { d: viewing.id, x: +pendingPoint.x.toFixed(5), y: +pendingPoint.y.toFixed(5) });
    pendingPoint = null;
  }

  const stage = $('stage');
  const touches = new Map();
  let g = null; // the gesture in progress

  stage.addEventListener('pointerdown', (e) => {
    if (e.target.closest('.toolbar')) return;
    e.preventDefault();
    // Capture keeps moves coming when a finger leaves the picture; it can throw for a pointer the
    // browser no longer tracks, which must not lose the touch.
    try { stage.setPointerCapture(e.pointerId); } catch (err) { /* keep going without capture */ }
    touches.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (!g) {
      g = { start: { x: e.clientX, y: e.clientY }, at: performance.now(), max: 1, travel: 0, dragging: false, long: false,
        scroll: 0, scrollX: 0, timer: 0, mouse: e.pointerType === 'mouse', button: e.button };
      if (g.mouse) {
        // A real mouse (a browser on a computer): pass it straight through.
        const p = toScreen(e.clientX, e.clientY);
        if (p && canTouch()) { pointAt(p); flushPoint(); control('rc_b', { b: e.button === 2 ? 'RIGHT' : e.button === 1 ? 'MIDDLE' : 'LEFT', down: true }); }
        return;
      }
      g.timer = setTimeout(() => {
        if (g && canTouch() && !g.dragging && g.max === 1 && g.travel < SLOP) {
          const p = toScreen(g.start.x, g.start.y);
          if (p) { g.long = true; pointAt(p); flushPoint(); control('rc_c', { b: 'RIGHT', n: 1 }); }
        }
      }, LONG_PRESS_MS);
    } else {
      g.max = Math.max(g.max, touches.size);
    }
  }, { passive: false });

  stage.addEventListener('pointermove', (e) => {
    const prev = touches.get(e.pointerId);
    if (!g) {
      if (e.pointerType === 'mouse') {
        // A mouse at the top edge brings the toolbar back; elsewhere it moves the computer's pointer.
        if (e.clientY < 48) showToolbar();
        if (canTouch()) { const p = toScreen(e.clientX, e.clientY); if (p) pointAt(p); }
      }
      return;
    }
    if (!prev) return;
    e.preventDefault();
    const dx = e.clientX - prev.x, dy = e.clientY - prev.y;
    touches.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (g.mouse) { const p = toScreen(e.clientX, e.clientY); if (p && canTouch()) pointAt(p); return; }
    g.travel += Math.abs(dx) + Math.abs(dy);
    if (!canTouch()) return;
    if (touches.size >= 2 && !g.dragging) {
      // Two fingers: scroll, following the fingers like on the iPad itself.
      g.scroll += dy / touches.size; g.scrollX += dx / touches.size;
      const n = Math.trunc(g.scroll / SCROLL_STEP);
      if (n) { control('rc_s', { dy: n, dx: 0 }); g.scroll -= n * SCROLL_STEP; }
      const nx = Math.trunc(g.scrollX / SCROLL_STEP_X);
      if (nx) { control('rc_s', { dy: 0, dx: -nx }); g.scrollX -= nx * SCROLL_STEP_X; }
    } else if (g.max === 1 && !g.long) {
      if (!g.dragging && g.travel > SLOP) {
        const p = toScreen(g.start.x, g.start.y);
        if (p) { g.dragging = true; pointAt(p); flushPoint(); control('rc_b', { b: 'LEFT', down: true }); }
      }
      if (g.dragging) { const p = toScreen(e.clientX, e.clientY); if (p) pointAt(p); }
    }
  }, { passive: false });

  function pointerEnd(e) {
    if (!touches.has(e.pointerId)) return;
    touches.delete(e.pointerId);
    if (!g || touches.size > 0) return;
    const done = g; g = null;
    clearTimeout(done.timer);
    if (done.mouse) {
      if (canTouch()) { flushPoint(); control('rc_b', { b: done.button === 2 ? 'RIGHT' : done.button === 1 ? 'MIDDLE' : 'LEFT', down: false }); }
      return;
    }
    const quick = performance.now() - done.at < LONG_PRESS_MS;
    if (done.dragging) { flushPoint(); control('rc_b', { b: 'LEFT', down: false }); }
    else if (done.long) { /* already right-clicked */ }
    else if (done.travel < SLOP * 1.5 && quick) {
      if (!canTouch() || done.max >= 2) toggleToolbar(); // Two-finger tap (or any tap when view only).
      else { const p = toScreen(done.start.x, done.start.y); if (p) { pointAt(p); flushPoint(); control('rc_c', { b: 'LEFT', n: 1 }); } else toggleToolbar(); }
    }
  }
  stage.addEventListener('pointerup', pointerEnd);
  stage.addEventListener('pointercancel', pointerEnd);
  stage.addEventListener('contextmenu', (e) => e.preventDefault());
  // A mouse wheel notch (about 100 px in browsers) is one notch on the computer; trackpads, which
  // send many small deltas, add up until they make one.
  let wheelY = 0, wheelX = 0;
  stage.addEventListener('wheel', (e) => {
    if (!canTouch()) return;
    e.preventDefault();
    const k = e.deltaMode === 1 ? 33 : e.deltaMode === 2 ? 800 : 1;
    wheelY -= e.deltaY * k; wheelX -= e.deltaX * k;
    const n = Math.trunc(wheelY / 100), nx = Math.trunc(wheelX / 100);
    if (n) { control('rc_s', { dy: n, dx: 0 }); wheelY -= n * 100; }
    if (nx) { control('rc_s', { dy: 0, dx: -nx }); wheelX -= nx * 100; }
  }, { passive: false });

  // ------------------------------------------------------------------ keyboard

  const keysInput = $('keys');
  const named = {
    Enter: 'enter', Backspace: 'backspace', Tab: 'tab', Escape: 'esc', Delete: 'delete', Insert: 'insert',
    ArrowLeft: 'left', ArrowRight: 'right', ArrowUp: 'up', ArrowDown: 'down', Home: 'home', End: 'end',
    PageUp: 'pageup', PageDown: 'pagedown',
  };
  for (let i = 1; i <= 12; i++) named['F' + i] = 'f' + i;

  const keyboardAllowed = () => canTouch();
  $('t-keys').onclick = () => {
    if (!keyboardAllowed()) { banner('Allow "Control the mouse" and "Type on the keyboard" for this device on the computer.'); setTimeout(() => banner(null), 4000); return; }
    keysInput.value = '';
    keysInput.focus();
  };
  // Text from the on-screen keyboard (and dictation) arrives as input events.
  keysInput.addEventListener('beforeinput', (e) => {
    e.preventDefault();
    if (!keyboardAllowed()) return;
    if ((e.inputType === 'insertText' || e.inputType === 'insertReplacementText') && e.data) control('rc_t', { text: e.data });
    else if (e.inputType === 'insertLineBreak' || e.inputType === 'insertParagraph') control('rc_k', { keys: ['enter'] });
    else if (e.inputType === 'deleteContentBackward') control('rc_k', { keys: ['backspace'] });
    else if (e.inputType === 'deleteContentForward') control('rc_k', { keys: ['delete'] });
  });
  // Special keys and shortcuts from a hardware keyboard. Cmd works as Ctrl, as iPad users expect.
  document.addEventListener('keydown', (e) => {
    if (!viewing || !keyboardAllowed()) return;
    const mods = [];
    if (e.ctrlKey || e.metaKey) mods.push('ctrl');
    if (e.altKey) mods.push('alt');
    if (e.shiftKey) mods.push('shift');
    let key = named[e.key];
    if (!key && mods.some((m) => m !== 'shift') && /^[a-z0-9]$/i.test(e.key)) key = e.key.toLowerCase();
    if (key) {
      e.preventDefault();
      control('rc_k', { keys: mods.concat([key]) });
      return;
    }
    if (document.activeElement !== keysInput && e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey) {
      e.preventDefault();
      control('rc_t', { text: e.key });
    }
  });

  // ------------------------------------------------------------------ start

  async function main() {
    if (!window.isSecureContext || !window.crypto || !crypto.subtle || !window.indexedDB) { show('v-insecure'); return; }
    try {
      me = await identity();
    } catch (e) {
      finish('This browser can\'t keep a device key', 'Private browsing can block it. Open this page in a normal Safari tab.', true);
      return;
    }
    connect();
  }
  main();
})();
