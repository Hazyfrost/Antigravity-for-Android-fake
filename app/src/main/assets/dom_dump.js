/*
 * dom_dump.js — DEBUG ONLY. Read-only export of the official page structure so native
 * pages (Automations, Plugins, composer menus) can be matched to the real 2.43.x DOM.
 *
 * Runs in both the outer page and the app iframe (installed via DocumentStartJavaScript).
 * Trigger: Android evaluates `window.__agDomDump()` in the outer page; the outer page
 * forwards a marker message to every iframe, and each frame posts its own dump over the
 * origin-checked agShellPort as {type:'domDump', data}.
 *
 * Exported per element: tag, data-testid, role, aria-*, id, type, href path, disabled,
 * visibility, bounding box, and visible own text truncated to 60 chars. No values of
 * inputs, no cookies, no storage.
 */
(function () {
  if (window.__agDomDumpInstalled) return;
  window.__agDomDumpInstalled = true;

  var MAX_NODES = 8000;
  var TEXT_MAX = 60;
  var MARKER = '__agDomDumpRequest';

  function ownText(el) {
    var t = '';
    for (var c = el.firstChild; c; c = c.nextSibling) {
      if (c.nodeType === 3) t += c.nodeValue;
      if (t.length > TEXT_MAX * 2) break;
    }
    t = t.replace(/\s+/g, ' ').trim();
    return t.length > TEXT_MAX ? t.slice(0, TEXT_MAX) + '…' : t;
  }

  function attr(el, name) {
    var v = el.getAttribute && el.getAttribute(name);
    if (v == null) return undefined;
    v = String(v);
    return v.length > 120 ? v.slice(0, 120) + '…' : v;
  }

  function hrefPath(el) {
    var h = el.getAttribute && el.getAttribute('href');
    if (!h) return undefined;
    try { var u = new URL(h, location.href); return u.pathname + (u.search ? u.search.slice(0, 80) : ''); } catch (e) { return undefined; }
  }

  function walk(root) {
    var out = [];
    var stack = [{ el: root, depth: 0 }];
    while (stack.length && out.length < MAX_NODES) {
      var item = stack.pop();
      var el = item.el;
      if (!el || el.nodeType !== 1) continue;
      var tag = el.tagName.toLowerCase();
      if (tag === 'script' || tag === 'style' || tag === 'noscript' || tag === 'link' || tag === 'meta') continue;
      var r = null;
      try { r = el.getBoundingClientRect(); } catch (e) {}
      var cs = null;
      try { cs = getComputedStyle(el); } catch (e) {}
      var hidden = !!(cs && (cs.display === 'none' || cs.visibility === 'hidden' || +cs.opacity === 0));
      var node = { d: item.depth, t: tag };
      var tid = attr(el, 'data-testid'); if (tid) node.tid = tid;
      var role = attr(el, 'role'); if (role) node.role = role;
      var al = attr(el, 'aria-label'); if (al) node.al = al;
      var ae = attr(el, 'aria-expanded'); if (ae) node.ae = ae;
      var as = attr(el, 'aria-selected'); if (as) node.as = as;
      var ah = attr(el, 'aria-haspopup'); if (ah) node.ah = ah;
      if (el.id) node.id = String(el.id).slice(0, 80);
      var ty = attr(el, 'type'); if (ty) node.type = ty;
      var ph = attr(el, 'placeholder'); if (ph) node.ph = ph;
      var hp = hrefPath(el); if (hp) node.href = hp;
      if (el.disabled) node.dis = 1;
      if (el.isContentEditable && (!el.parentElement || !el.parentElement.isContentEditable)) node.ce = 1;
      if (hidden) node.hid = 1;
      if (r) node.r = [Math.round(r.left), Math.round(r.top), Math.round(r.width), Math.round(r.height)];
      if (cs && /(auto|scroll)/.test(cs.overflowY || '') && el.scrollHeight > el.clientHeight + 4) {
        node.scroll = [el.scrollTop, el.scrollHeight, el.clientHeight];
      }
      var tx = ownText(el); if (tx) node.tx = tx;
      out.push(node);
      if (hidden) continue;
      var kids = el.children;
      for (var i = kids.length - 1; i >= 0; i--) stack.push({ el: kids[i], depth: item.depth + 1 });
      if (el.shadowRoot) {
        var sk = el.shadowRoot.children;
        for (var j = sk.length - 1; j >= 0; j--) stack.push({ el: sk[j], depth: item.depth + 1 });
      }
    }
    return out;
  }

  function dumpSelf(reason) {
    try {
      var payload = {
        v: 1,
        reason: String(reason || ''),
        at: Date.now(),
        origin: location.origin,
        path: location.pathname + location.search.slice(0, 200),
        viewport: [window.innerWidth, window.innerHeight, window.devicePixelRatio || 1],
        title: String(document.title || '').slice(0, 80),
        truncated: false,
        nodes: walk(document.body || document.documentElement)
      };
      payload.truncated = payload.nodes.length >= MAX_NODES;
      var json = JSON.stringify(payload);
      if (window.agShellPort && typeof window.agShellPort.postMessage === 'function') {
        window.agShellPort.postMessage(JSON.stringify({ type: 'domDump', data: json }));
      }
    } catch (e) { /* noop */ }
  }

  var isTop = false;
  try { isTop = window.top === window; } catch (e) { isTop = false; }

  if (isTop) {
    window.__agDomDump = function (reason) {
      dumpSelf(reason);
      var frames = document.querySelectorAll('iframe');
      for (var i = 0; i < frames.length; i++) {
        try { frames[i].contentWindow.postMessage({ type: MARKER, reason: String(reason || '') }, '*'); } catch (e) {}
      }
      return frames.length;
    };
  } else {
    window.addEventListener('message', function (ev) {
      try {
        if (ev.source !== window.parent) return;
        if (!/^https:\/\/([a-z0-9-]+\.)*antigravity\.google\.com$/.test(ev.origin)) return;
        if (!ev.data || ev.data.type !== MARKER) return;
        dumpSelf(ev.data.reason);
      } catch (e) {}
    });
  }
})();
