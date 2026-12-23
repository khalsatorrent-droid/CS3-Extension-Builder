package com.khalsatorrent.cs3builder.network

/** JavaScript injected into pages. Kept in raw strings so it reads as plain JS. */
object CaptureScripts {

    /**
     * Hooks fetch, XMLHttpRequest, WebSocket and <video>/<audio> src so request + response bodies,
     * response headers and media URLs reach the app. Runs in every frame (iframes / embed players
     * included) when document-start injection is supported. Idempotent.
     */
    val HOOK = """
(function () {
  if (window.__cs3Hooked) return;
  var B = window.CS3Bridge;
  if (!B) return;
  window.__cs3Hooked = true;
  // Whole bodies, not the first 60 KB: the part that matters when reverse engineering a site
  // (the player config, the sources array) is usually far past the start of the response.
  var MAX = 8000000;

  function send(o) {
    try { o.page = location.href; B.onRequestComplete(JSON.stringify(o)); } catch (e) {}
  }
  function abs(u) {
    try { return new URL(String(u), location.href).href; } catch (e) { return String(u); }
  }
  function bodyStr(b) {
    if (b == null) return null;
    try {
      if (typeof b === 'string') return b.substring(0, MAX);
      if (typeof URLSearchParams !== 'undefined' && b instanceof URLSearchParams) return b.toString().substring(0, MAX);
      if (typeof FormData !== 'undefined' && b instanceof FormData) {
        var p = [];
        b.forEach(function (v, k) { p.push(encodeURIComponent(k) + '=' + encodeURIComponent(typeof v === 'string' ? v : '[file]')); });
        return p.join('&');
      }
      if (typeof Blob !== 'undefined' && b instanceof Blob) return '[blob ' + b.size + ' bytes]';
      if (b instanceof ArrayBuffer || ArrayBuffer.isView(b)) return '[binary ' + (b.byteLength || 0) + ' bytes]';
      return JSON.stringify(b).substring(0, MAX);
    } catch (e) { return '[body]'; }
  }
  function hdrs(h) {
    var o = {};
    if (!h) return o;
    try {
      if (typeof Headers !== 'undefined' && h instanceof Headers) h.forEach(function (v, k) { o[k] = v; });
      else if (Array.isArray(h)) h.forEach(function (p) { o[p[0]] = String(p[1]); });
      else for (var k in h) if (Object.prototype.hasOwnProperty.call(h, k)) o[k] = String(h[k]);
    } catch (e) {}
    return o;
  }
  // Playlists are often labelled audio/x-mpegurl, and svg/xml "images" are text: those are kept.
  function skipBody(ct) {
    ct = ct || '';
    if (/mpegurl|dash\+xml|json|svg/i.test(ct)) return false;
    return /video|audio|image|font|zip|pdf|wasm|iso\.segment|mp4|webm/i.test(ct) || isBin(ct);
  }
  // "Some bytes" - says nothing about the content, and sites do send playlists and JSON like this.
  function isBin(ct) { return /octet-stream|application\/binary|binary\/|x-binary/i.test(ct || ''); }
  var SNIFF_MAX = 3000000;
  // Text of a buffer when it really is text (JSON, a playlist, subtitles, HTML), otherwise null.
  function textOf(buf) {
    try {
      var u8 = buf instanceof ArrayBuffer ? new Uint8Array(buf) : new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength);
      if (!u8.length || u8.length > MAX) return null;
      var n = Math.min(u8.length, 512), odd = 0;
      for (var i = 0; i < n; i++) { var c = u8[i]; if (c === 0) return null; if (c < 9 || (c > 13 && c < 32)) odd++; }
      if (odd > n / 50) return null;
      var t = new TextDecoder('utf-8').decode(u8);
      return t.substring(0, 2000).indexOf('\uFFFD') >= 0 ? null : t;
    } catch (e) { return null; }
  }
  function sizeOk(len) { len = parseInt(len || '0', 10); return !(len > SNIFF_MAX); }

  /* ---- fetch ---- */
  var _fetch = window.fetch;
  if (_fetch) {
    window.fetch = function (input, init) {
      var t0 = Date.now(), url = '', method = 'GET', headers = {}, body = null;
      try {
        if (typeof input === 'string' || (typeof URL !== 'undefined' && input instanceof URL)) url = abs(input);
        else if (input && input.url) { url = input.url; method = input.method || 'GET'; headers = hdrs(input.headers); }
        if (init) {
          if (init.method) method = init.method;
          if (init.headers) { var extra = hdrs(init.headers); for (var k in extra) headers[k] = extra[k]; }
          if (init.body != null) body = bodyStr(init.body);
        }
      } catch (e) {}
      method = String(method).toUpperCase();
      // fetch(new Request(url, { body })): the body is a stream inside the Request, so it has to be
      // copied before the real fetch uses it up.
      var late = null;
      try {
        if (body == null && input && typeof input === 'object' && typeof input.clone === 'function' &&
            method !== 'GET' && method !== 'HEAD' && !input.bodyUsed && !(init && init.body != null)) {
          late = input.clone().text().then(function (t) { if (t) body = t.substring(0, MAX); }, function () {});
        }
      } catch (e) { late = null; }
      function done(o) {
        if (!late) { o.body = body; send(o); return; }
        late.then(function () { o.body = body; send(o); });
      }
      var p = _fetch.apply(this, arguments);
      p.then(function (res) {
        var ct = '', len = '';
        try { ct = res.headers.get('content-type') || ''; len = res.headers.get('content-length') || ''; } catch (e) {}
        var o = { url: url, method: method, headers: headers, type: 'fetch',
                  responseCode: res.status, responseHeaders: hdrs(res.headers), contentType: ct,
                  duration: Date.now() - t0 };
        if (res.redirected && res.url) o.finalUrl = res.url;
        function text(t) { if (t != null) { o.responseBody = t.substring(0, MAX); o.size = t.length; } done(o); }
        try {
          if (isBin(ct) && sizeOk(len)) {
            // Only read small ones: a movie sent as octet-stream must not be buffered twice
            if (!len && !/\.(m3u8?|mpd|json|txt|vtt|srt)([?#]|${'$'})/i.test(url)) { done(o); return; }
            res.clone().arrayBuffer().then(function (b) { text(textOf(b)); }, function () { done(o); });
          } else if (skipBody(ct)) {
            done(o);
          } else if (/event-stream/i.test(ct) && res.body) {
            // Never ends on its own: report what arrived in the first moments instead of nothing
            var rd = res.clone().body.getReader(), dec = new TextDecoder('utf-8'), acc = '', fin = false;
            var end = function () { if (fin) return; fin = true; try { rd.cancel(); } catch (e) {} text(acc); };
            setTimeout(end, 4000);
            (function pump() {
              rd.read().then(function (r) {
                if (r.done || fin) { end(); return; }
                acc += dec.decode(r.value, { stream: true });
                if (acc.length > 400000) end(); else pump();
              }, end);
            })();
          } else {
            res.clone().text().then(text, function () { done(o); });
          }
        } catch (e) { done(o); }
      }, function (err) {
        done({ url: url, method: method, headers: headers, type: 'fetch', responseCode: 0,
               error: String(err), duration: Date.now() - t0 });
      });
      return p;
    };
  }

  /* ---- XMLHttpRequest ---- */
  var XP = XMLHttpRequest.prototype, _open = XP.open, _send = XP.send, _set = XP.setRequestHeader;
  XP.open = function (m, u) {
    this.__cs3 = { m: String(m || 'GET').toUpperCase(), u: abs(u), h: {} };
    return _open.apply(this, arguments);
  };
  XP.setRequestHeader = function (n, v) {
    if (this.__cs3) this.__cs3.h[n] = String(v);
    return _set.apply(this, arguments);
  };
  XP.send = function (data) {
    var x = this, c = this.__cs3, t0 = Date.now();
    if (c) {
      this.addEventListener('loadend', function () {
        var rh = {}, ct = '', text = null;
        try {
          (x.getAllResponseHeaders() || '').trim().split(/[\r\n]+/).forEach(function (line) {
            var i = line.indexOf(':');
            if (i > 0) rh[line.substring(0, i).trim()] = line.substring(i + 1).trim();
          });
          ct = x.getResponseHeader('content-type') || '';
        } catch (e) {}
        var o = { url: c.u, method: c.m, headers: c.h, body: bodyStr(data), type: 'xhr',
                  responseCode: x.status, responseHeaders: rh, contentType: ct, duration: Date.now() - t0 };
        function done(t) {
          o.responseBody = t ? String(t).substring(0, MAX) : null;
          o.size = t ? String(t).length : -1;
          send(o);
        }
        try {
          var fu = x.responseURL;
          if (fu && fu !== c.u.split('#')[0]) o.finalUrl = fu;
          var rt = x.responseType, bin = isBin(ct);
          if (!skipBody(ct) || bin) {
            if (!rt || rt === 'text') { text = x.responseText; if (bin && /[\u0000\uFFFD]/.test(text.substring(0, 2000))) text = null; }
            else if (rt === 'json') text = x.response == null ? null : JSON.stringify(x.response);
            else if (rt === 'document' && x.response) text = x.response.documentElement.outerHTML;
            else if (rt === 'arraybuffer' && x.response && x.response.byteLength <= SNIFF_MAX) text = textOf(x.response);
            else if (rt === 'blob' && x.response && x.response.size <= SNIFF_MAX && x.response.arrayBuffer) {
              x.response.arrayBuffer().then(function (b) { done(textOf(b)); }, function () { done(null); });
              return;
            }
          }
        } catch (e) {}
        done(text);
      });
    }
    return _send.apply(this, arguments);
  };

  /* ---- WebSocket ---- */
  var _WS = window.WebSocket;
  if (_WS) {
    var W = function (u, p) {
      send({ url: abs(u).replace(/^http/i, 'ws'), method: 'WS', type: 'websocket', responseCode: 0 });
      // new.target keeps "class Socket extends WebSocket" working: the methods of the subclass survive
      return Reflect.construct(_WS, p === undefined ? [u] : [u, p], new.target || _WS);
    };
    W.prototype = _WS.prototype;
    try { Object.setPrototypeOf(W, _WS); W.prototype.constructor = W; } catch (e) {}
    ['CONNECTING', 'OPEN', 'CLOSING', 'CLOSED'].forEach(function (k) { try { W[k] = _WS[k]; } catch (e) {} });
    window.WebSocket = W;
  }

  /* ---- forms ---- */
  // A search box that posts a form loads a new page; the app sees that request without its body.
  function form(f, by) {
    try {
      if (String(f.getAttribute('method') || '').toLowerCase() !== 'post') return;
      var fd = new FormData(f);
      if (by && by.name) fd.append(by.name, by.value || '');
      send({ url: abs(f.getAttribute('action') || location.href), method: 'POST', type: 'form', top: window.top === window, responseCode: 0,
             headers: { 'Content-Type': f.getAttribute('enctype') || 'application/x-www-form-urlencoded' }, body: bodyStr(fd) });
    } catch (e) {}
  }
  window.addEventListener('submit', function (e) { if (!e.defaultPrevented) form(e.target, e.submitter); });
  try {
    var _submit = HTMLFormElement.prototype.submit;
    HTMLFormElement.prototype.submit = function () { form(this, null); return _submit.apply(this, arguments); };
  } catch (e) {}

  /* ---- <video>/<audio> src ---- */
  var seenMedia = {};
  function media(v) {
    if (!v || /^(blob|data|about):/i.test(String(v))) return;
    var u = abs(v);
    if (seenMedia[u]) return;
    seenMedia[u] = 1;
    send({ url: u, method: 'GET', type: 'media', responseCode: 0 });
  }
  try {
    var MP = HTMLMediaElement.prototype, d = Object.getOwnPropertyDescriptor(MP, 'src');
    if (d && d.set) {
      Object.defineProperty(MP, 'src', {
        configurable: true, enumerable: d.enumerable, get: d.get,
        set: function (v) { try { media(v); } catch (e) {} return d.set.call(this, v); }
      });
    }
    // <source src>, setAttribute('src') and players written straight into the page's HTML
    var onMedia = function (e) { var t = e.target; if (t && t.tagName && /^(VIDEO|AUDIO)${'$'}/.test(t.tagName)) media(t.currentSrc || t.src); };
    document.addEventListener('loadstart', onMedia, true);
    document.addEventListener('loadedmetadata', onMedia, true);
  } catch (e) {}

  /* ---- rendered HTML of embedded frames ---- */
  // The app can only read the top page itself. An embed player builds its page inside an iframe,
  // so each real-sized frame reports its own finished HTML.
  if (window.top !== window) {
    var lastDom = '';
    var frameDom = function () {
      try {
        if (window.innerWidth < 120 || window.innerHeight < 70 || !/^https?:/.test(location.href)) return;
        var h = document.documentElement.outerHTML;
        if (h.length < 200 || h === lastDom) return;
        lastDom = h;
        send({ url: location.href, method: 'DOM', type: 'framedom', responseCode: 0, contentType: 'text/html', responseBody: h.substring(0, 2000000), size: h.length });
      } catch (e) {}
    };
    var plan = function () { setTimeout(frameDom, 1200); setTimeout(frameDom, 6000); };
    if (document.readyState === 'complete') plan(); else window.addEventListener('load', plan);
  }
})();
""".trimIndent()

    /** Returns the rendered DOM of the current frame (capped). */
    const val DOM_SNAPSHOT =
        "(function(){try{return document.documentElement.outerHTML.substring(0, 8000000);}catch(e){return '';}})()"

    /**
     * Un-clips pages that cannot be scrolled. Sign-in and landing pages often lock the page with
     * `overflow:hidden` on html/body (or a viewport-sized wrapper) and assume the content fits, so
     * on a short screen the bottom - a "I accept the Terms" checkbox, the submit button - is cut
     * off and cannot be reached.
     *
     * It stays on for the life of the page: a MutationObserver re-checks whenever the page changes,
     * so a login card that is rendered late (SPA, after an auth check) is still unlocked. It makes
     * html/body scrollable when the content is taller than the screen, and makes only the
     * containers that really clip a below-the-fold control scrollable. Pages that already scroll
     * are left alone. Safe to inject repeatedly; `__cs3ScrollFix.stop()` switches it off.
     *
     * Set `window.__cs3ScrollForce = true` (menu: "Force scroll") for stubborn pages: it also
     * drops fixed heights on html/body and ignores page scripts that cancel touch/wheel scrolling.
     * (No plain dollar signs in here - this is a Kotlin raw string.)
     */
    val SCROLL_FIX = """
(function () {
  if (window.top !== window) return;
  if (window.__cs3ScrollFix) { window.__cs3ScrollFix.start(); return; }
  var SEL = 'input,button,a,label,select,textarea,img,svg,p,h1,h2,h3,h4,h5,h6,li,[role="button"],[role="checkbox"]';
  var timer = 0, idle = 0, stopped = false, observing = false, obs = null;

  // Pages that lock scrolling usually cancel touchmove/wheel; honour that only when not forcing.
  try {
    var pd = Event.prototype.preventDefault;
    Event.prototype.preventDefault = function () {
      if (window.__cs3ScrollForce && (this.type === 'touchmove' || this.type === 'wheel')) return;
      return pd.apply(this, arguments);
    };
  } catch (e) {}

  function clips(v) { return v === 'hidden' || v === 'clip'; }
  function open(el) {
    el.style.setProperty('overflow-y', 'auto', 'important');
    el.style.setProperty('-webkit-overflow-scrolling', 'touch', 'important');
  }
  function touchOk(el, cs) {
    if (cs.touchAction === 'none' || cs.touchAction === 'pan-x') {
      el.style.setProperty('touch-action', 'auto', 'important');
      return true;
    }
    return false;
  }

  function fix() {
    var changed = false;
    var body = document.body, root = document.documentElement;
    if (!body || !root) return false;
    var force = !!window.__cs3ScrollForce;
    var H = window.innerHeight || root.clientHeight;

    // 1. The page itself
    var rc = getComputedStyle(root), bc = getComputedStyle(body);
    var tall = Math.max(root.scrollHeight, body.scrollHeight) > H + 4;
    if (tall || force) {
      [[root, rc], [body, bc]].forEach(function (p) {
        var el = p[0], cs = p[1];
        if (clips(cs.overflowY) || (force && cs.overflowY !== 'auto' && cs.overflowY !== 'scroll')) { open(el); changed = true; }
        if (touchOk(el, cs)) changed = true;
        if (force && el.style.getPropertyValue('height') !== 'auto') {
          el.style.setProperty('height', 'auto', 'important');
          el.style.setProperty('max-height', 'none', 'important');
          changed = true;
        }
      });
    }

    // 2. Containers that clip a visible control below the fold
    var nodes = body.querySelectorAll(SEL), seen = new WeakSet(), n = Math.min(nodes.length, 3000);
    for (var i = 0; i < n; i++) {
      var el = nodes[i], r = el.getBoundingClientRect();
      if (r.width < 2 || r.height < 2 || r.bottom <= H + 4) continue;
      var cs = getComputedStyle(el);
      if (cs.display === 'none' || cs.visibility === 'hidden' || parseFloat(cs.opacity) === 0) continue;
      for (var a = el.parentElement; a && a !== body && a !== root; a = a.parentElement) {
        if (seen.has(a)) break;
        seen.add(a);
        var ac = getComputedStyle(a);
        // A page lock is about as tall as the screen; small clipped boxes are carousels and
        // collapsed menus, which are meant to hide things.
        if (clips(ac.overflowY) && a.clientHeight > (force ? 40 : H * 0.5) && (force || a.scrollHeight > a.clientHeight + 4)) {
          open(a); changed = true;
        }
        if (touchOk(a, ac)) changed = true;
      }
    }
    return changed;
  }

  function run() {
    timer = 0;
    if (stopped) return;
    var c = false;
    try { c = fix(); } catch (e) {}
    idle = c ? 0 : idle + 1;
  }
  function schedule() {
    if (stopped || timer) return;
    timer = setTimeout(run, idle > 20 ? 3000 : 500);
  }

  function start() {
    stopped = false; idle = 0;
    if (!observing && document.documentElement) {
      try {
        obs = new MutationObserver(schedule);
        obs.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['style', 'class'] });
        observing = true;
      } catch (e) {}
    }
    if (timer) clearTimeout(timer);
    timer = setTimeout(run, 0);
  }
  function stop() {
    stopped = true;
    if (timer) { clearTimeout(timer); timer = 0; }
    if (obs) { obs.disconnect(); observing = false; }
  }

  window.addEventListener('resize', function () { idle = 0; schedule(); });
  window.addEventListener('orientationchange', function () { idle = 0; schedule(); });
  window.__cs3ScrollFix = { start: start, stop: stop };
  start();
})();
""".trimIndent()

    /** Same fix, but aggressive - for the menu's "Force scroll" on a page that is still stuck. */
    val SCROLL_FORCE = "window.__cs3ScrollForce = true;\n" + SCROLL_FIX

    /** Switches the scroll fix off for the current page (menu toggle). */
    const val SCROLL_FIX_STOP =
        "(function(){window.__cs3ScrollForce=false;try{window.__cs3ScrollFix&&window.__cs3ScrollFix.stop();}catch(e){}})()"

    /** Ad / popup suppression. Re-injected on every page while the blocker is on. */
    val AD_BLOCK = """
(function () {
  if (window.__cs3AdBlock) return;
  window.__cs3AdBlock = true;
  var AD = /doubleclick|googlesyndication|popads|popcash|propellerads|exoclick|adsterra|outbrain|taboola|hilltopads|juicyads|onclick|clkads|onclkds|adcash|trafficjunky|realsrv|a-ads|bidgear/i;
  // Pages call methods on what window.open returns, or refuse to play when it is null ("disable
  // your popup blocker"), so blocked popups get a stand-in window that does nothing.
  function noop() {}
  function fakeWindow() {
    var w = { closed: false, opener: null, name: '', length: 0, focus: noop, blur: noop, postMessage: noop, moveTo: noop, resizeTo: noop,
              addEventListener: noop, removeEventListener: noop, print: noop, stop: noop,
              location: { href: 'about:blank', assign: noop, replace: noop, reload: noop },
              document: { write: noop, writeln: noop, open: noop, close: noop, body: null, title: '' } };
    w.close = function () { w.closed = true; };
    w.window = w; w.self = w;
    return w;
  }
  var _open = window.open;
  window.open = function (u) {
    // The site opening one of its own pages (a server button, a player) is not a popup ad
    try {
      if (u && !AD.test(String(u))) {
        var t = new URL(String(u), location.href);
        if (/^https?:${'$'}/.test(t.protocol) && t.host === location.host && t.pathname !== location.pathname) return _open.apply(window, arguments) || fakeWindow();
      }
    } catch (e) {}
    return fakeWindow();
  };
  var _st = window.setTimeout;
  window.setTimeout = function (fn) {
    if (typeof fn === 'string' && /window\.open/.test(fn)) return 0;
    return _st.apply(this, arguments);
  };
  document.addEventListener('click', function (e) {
    try {
      var a = e.target && e.target.closest ? e.target.closest('a') : null;
      var href = a ? String(a.href && a.href.baseVal !== undefined ? a.href.baseVal : a.href || '') : '';
      if (!/^https?:/i.test(href)) return;
      if (AD.test(href) || a.target === '_blank' && new URL(href).host !== location.host && !a.textContent.trim() && !a.getAttribute('aria-label')) {
        e.preventDefault(); e.stopPropagation();
      }
    } catch (err) {}
  }, true);
  // Whole words only: "ads" is also inside /uploads/, /heads/ and "threads"
  var F = ['doubleclick', 'googlesyndication', 'googleads', '//ads.', '.ads.', '/ads/', '/ads.', '/ad/', 'adserver', 'exoclick', 'adsterra', 'popads', 'juicyads', 'magsrv', 'a-ads.com']
    .map(function (x) { return 'iframe[src*="' + x + '"]'; }).join(',');
  var style = document.createElement('style');
  style.textContent = F + ',iframe[id^="google_ads"],ins.adsbygoogle,[id^="div-gpt-ad"],[class*="popunder"],[class^="ad-overlay"],[class*=" ad-overlay"]{display:none!important}';
  (document.head || document.documentElement).appendChild(style);
})();
""".trimIndent()
}
