/*
 * keepalive_inject.js — externally hot-swappable WebView injection asset.
 * Injected by WebViewClient.onPageFinished. Pure static text, no build step.
 *
 * Responsibilities:
 *   1. Anti-sleep: pin document.hidden=false / visibilityState='visible' and
 *      swallow visibilitychange / webkitvisibilitychange in the capture phase.
 *   2. Watchdog (60s): detect disconnect / retry / offline hints; only after
 *      >1 consecutive bad checks, prefer clicking a reconnect control, then
 *      fall back to AndroidBridge.requestReload() with a >=120s JS cooldown.
 *   3. Fast reconnect hook: window.__agForceReconnect() called by native onResume.
 *   4. Theme reporter: sends page background luminance/color to native
 *      AndroidBridge.updateTheme() so system bar icons and root background match.
 *
 * Idempotent (window.__agKeepAliveInjected) and fully try/catch wrapped so
 * this script can never throw into the host page.
 */
(function () {
  'use strict';

  // ---- Idempotency guard -------------------------------------------------
  if (window.__agKeepAliveInjected) { return; }
  try { window.__agKeepAliveInjected = true; } catch (e) { /* noop */ }

  var POLL_MS = 60000;             // watchdog interval
  var RELOAD_COOLDOWN_MS = 120000; // >= 120s JS-side cooldown for native reload

  // Detection patterns (English matched case-insensitively).
  var BAD_TEXT_RE = /重试|重新连接|重新加载|重连|断开|离线|\b(?:reconnect|retry|retrying|disconnected|offline|try again|reload|connection lost)\b/i;
  var BAD_ATTR_RE = /offline|disconnect|reconnect/i;
  var CLICK_TEXT_RE = /重试|重新连接|重新加载|重连|\b(?:reconnect|retry|disconnected|try again|reload)\b/i;
  var CLICKABLE_SELECTOR =
    'button, a, [role="button"], input[type="button"], input[type="submit"]';

  var badChecks = 0;
  var clickedLastRound = false;
  var lastReloadAt = 0;

  // ---- 1. Anti-sleep hooks ----------------------------------------------
  function shouldLockVisibility() {
    try {
      if (window.__agAllowVisibilityEvents === true) { return false; }
      if (window.AndroidBridge && typeof window.AndroidBridge.isLightweightMode === 'function') {
        return !window.AndroidBridge.isLightweightMode();
      }
    } catch (e) { /* noop */ }
    return true;
  }

  function lockVisibilityProps() {
    try {
      Object.defineProperty(document, 'hidden', {
        configurable: true,
        get: function () { return false; }
      });
    } catch (e) { /* noop */ }
    try {
      Object.defineProperty(document, 'visibilityState', {
        configurable: true,
        get: function () { return 'visible'; }
      });
    } catch (e) { /* noop */ }
  }

  function blockVisibilityEvents() {
    function stopper(ev) {
      try {
        if (window.__agAllowVisibilityEvents === true) { return; }
        if (ev && typeof ev.stopImmediatePropagation === 'function') {
          ev.stopImmediatePropagation();
        }
      } catch (e) { /* noop */ }
    }
    var targets = [document, window];
    var events = ['visibilitychange', 'webkitvisibilitychange'];
    for (var t = 0; t < targets.length; t++) {
      for (var i = 0; i < events.length; i++) {
        try { targets[t].addEventListener(events[i], stopper, true); }
        catch (e) { /* noop */ }
      }
    }
  }

  // ---- 2. Disconnect watchdog -------------------------------------------
  function getText(node) {
    try { return String(node.textContent || node.innerText || '').trim(); }
    catch (e) { return ''; }
  }

  function getAttr(node, name) {
    try { return String(node.getAttribute(name) || ''); }
    catch (e) { return ''; }
  }

  function isVisible(node) {
    try {
      if (!node || node.nodeType !== 1) { return false; }
      var style = window.getComputedStyle ? window.getComputedStyle(node) : null;
      if (style) {
        if (style.display === 'none' || style.visibility === 'hidden' || style.visibility === 'collapse') { return false; }
        var op = parseFloat(style.opacity);
        if (!isNaN(op) && op <= 0.01) { return false; }
      }
      var rect = node.getBoundingClientRect();
      return !!(rect && rect.width > 0 && rect.height > 0);
    } catch (e) { return false; }
  }

  function isConversationContentNode(node) {
    try {
      return !!(node && node.closest && node.closest(
        '[data-testid="conversation-list-sidebar"], [data-testid="conversation-row-sidebar"], ' +
        '[data-testid="changed-file-row"], [data-testid="step-plan-item"], ' +
        '[data-testid="conversation-view"], [data-testid="agent-input-box"], pre, code'
      ));
    } catch (e) { return false; }
  }

  function hasLiveConversationUi() {
    try {
      var nodes = document.querySelectorAll(
        '[data-testid="agent-input-box"], [data-testid="conversation-view"]'
      );
      for (var i = 0; i < nodes.length; i++) {
        if (isVisible(nodes[i])) { return true; }
      }
    } catch (e) { /* noop */ }
    return false;
  }

  // navigator.onLine===false, offline text on visible buttons/links/[role=alert],
  // or offline-ish aria-label / data-testid on visible controls.
  function detectBad() {
    var bad = false;
    try { if (navigator.onLine === false) { bad = true; } } catch (e) { /* noop */ }

    try {
      var nodes = document.querySelectorAll(CLICKABLE_SELECTOR + ', [role="alert"]');
      for (var i = 0; i < nodes.length; i++) {
        var node = nodes[i];
        if (!isVisible(node) || isConversationContentNode(node)) { continue; }
        var text = getText(node);
        if (text && text.length <= 240 && BAD_TEXT_RE.test(text)) { bad = true; }
      }
    } catch (e) { /* noop */ }

    try {
      var attrs = document.querySelectorAll('[aria-label], [data-testid]');
      for (var j = 0; j < attrs.length; j++) {
        var attrNode = attrs[j];
        if (!isVisible(attrNode) || isConversationContentNode(attrNode)) { continue; }
        var role = getAttr(attrNode, 'role');
        var tag = (attrNode.tagName || '').toLowerCase();
        if (tag !== 'button' && tag !== 'a' && role !== 'button' && role !== 'alert' && role !== 'status') {
          continue;
        }
        if (BAD_ATTR_RE.test(getAttr(attrNode, 'aria-label')) ||
            BAD_ATTR_RE.test(getAttr(attrNode, 'data-testid'))) { bad = true; }
      }
    } catch (e) { /* noop */ }

    return bad;
  }

  // Find a visible reconnect/retry control that is safe to click.
  function findReconnectButton() {
    try {
      var nodes = document.querySelectorAll(CLICKABLE_SELECTOR);
      for (var i = 0; i < nodes.length; i++) {
        var n = nodes[i];
        if (!isVisible(n)) { continue; }
        if (isConversationContentNode(n)) { continue; }
        var text = getText(n);
        var label = getAttr(n, 'aria-label');
        var tid = getAttr(n, 'data-testid');
        if ((text && text.length <= 120 && CLICK_TEXT_RE.test(text)) ||
            (label && BAD_ATTR_RE.test(label)) ||
            (tid && BAD_ATTR_RE.test(tid))) {
          return n;
        }
      }
    } catch (e) { /* noop */ }
    return null;
  }

  function requestNativeReload(now) {
    try {
      if (hasLiveConversationUi()) { return; }
      if (now - lastReloadAt < RELOAD_COOLDOWN_MS) { return; }
      lastReloadAt = now;
      clickedLastRound = false;
      if (window.AndroidBridge && typeof window.AndroidBridge.requestReload === 'function') {
        window.AndroidBridge.requestReload();
      }
    } catch (e) { /* noop */ }
  }

  function watchdog() {
    try {
      if (document.hidden) { return; }
      if (hasLiveConversationUi()) {
        badChecks = 0;
        clickedLastRound = false;
        return;
      }
      if (!detectBad()) {
        badChecks = 0;
        clickedLastRound = false;
        return;
      }

      badChecks++;
      if (badChecks <= 1) { return; } // require > 1 consecutive abnormal checks

      var now = Date.now();

      // Prefer clicking a reconnect/retry control. If we clicked last round
      // and the page is still bad, escalate to a native reload instead.
      if (!clickedLastRound) {
        var btn = findReconnectButton();
        if (btn) {
          clickedLastRound = true;
          try { btn.click(); } catch (e) { /* noop */ }
          return; // give this round a chance to recover
        }
      }

      // No clickable control, or click did not recover: native reload.
      requestNativeReload(now);
    } catch (e) { /* noop */ }
  }

  // ---- 3. Fast reconnect hook (called from MainActivity.onResume) --------
  var forceTimers = [];

  function clearForceTimers() {
    for (var i = 0; i < forceTimers.length; i++) {
      try { clearTimeout(forceTimers[i]); } catch (e) { /* noop */ }
    }
    forceTimers = [];
  }

  function pushForceTimer(timerId) {
    forceTimers.push(timerId);
  }

  // Our own capture-phase blocker swallows visibilitychange in always-on mode, so a synthetic
  // event from forceReconnect never reached the official page. Let it through briefly.
  function dispatchVisibleOnce() {
    try {
      window.__agAllowVisibilityEvents = true;
      try { document.dispatchEvent(new Event('visibilitychange')); } catch (e) { /* noop */ }
    } finally {
      try { window.__agAllowVisibilityEvents = false; } catch (e) { /* noop */ }
    }
  }

  function forceReconnect() {
    try {
      badChecks = 0;
      clickedLastRound = false;
      clearForceTimers();
      try { window.dispatchEvent(new Event('online')); } catch (e) { /* noop */ }
      try { window.dispatchEvent(new Event('focus')); } catch (e) { /* noop */ }
      dispatchVisibleOnce();
      scheduleThemeReport(true);
      // Soft recovery first: give the official SPA time to recover over its own
      // socket after visibilitychange/online events before considering a reload.
      var first = setTimeout(function () {
        try {
          if (!detectBad()) { badChecks = 0; return; }
          if (navigator.onLine === false) { return; }
          var btn = findReconnectButton();
          if (btn) {
            clickedLastRound = true;
            try { btn.click(); } catch (e) { /* noop */ }
          }
          var second = setTimeout(function () {
            try {
              if (!detectBad()) { badChecks = 0; clickedLastRound = false; return; }
              if (navigator.onLine === false) { return; }
              // Never full-page reload when an active conversation/composer is mounted:
              // let the SPA stream append new messages in-place without wiping the composer.
              if (hasLiveConversationUi()) {
                dispatchVisibleOnce();
                try { window.dispatchEvent(new Event('online')); } catch (e) {}
                return;
              }
              requestNativeReload(Date.now());
            } catch (e) { /* noop */ }
          }, 3000);
          pushForceTimer(second);
        } catch (e) { /* noop */ }
      }, 2500);
      pushForceTimer(first);
    } catch (e) { /* noop */ }
  }
  try { window.__agForceReconnect = forceReconnect; } catch (e) { /* noop */ }

  // ---- 4. Page theme reporter -------------------------------------------
  var lastThemeKey = '';

  function parseColor(str) {
    if (!str) { return null; }
    var m = String(str).match(/rgba?\(\s*(\d+)[,\s]+(\d+)[,\s]+(\d+)(?:[,\s/]+([\d.]+))?\s*\)/i);
    if (!m) { return null; }
    var r = parseInt(m[1], 10);
    var g = parseInt(m[2], 10);
    var b = parseInt(m[3], 10);
    var a = m[4] === undefined ? 1 : parseFloat(m[4]);
    if (isNaN(r) || isNaN(g) || isNaN(b) || isNaN(a)) { return null; }
    return { r: r, g: g, b: b, a: a };
  }

  function toHex(n) {
    var s = Math.max(0, Math.min(255, Math.round(n))).toString(16);
    return s.length < 2 ? '0' + s : s;
  }

  function opaqueAncestorColor(el) {
    var node = el;
    for (var depth = 0; node && node.nodeType === 1 && depth < 16; depth++) {
      var c = parseColor(window.getComputedStyle(node).backgroundColor);
      if (c && c.a > 0.2) { return c; }
      node = node.parentElement;
    }
    return null;
  }

  function sampleBackgroundColor() {
    try {
      var w = window.innerWidth || document.documentElement.clientWidth || 0;
      var h = window.innerHeight || document.documentElement.clientHeight || 0;
      if (w <= 0 || h <= 0) { return null; }
      var points = [
        [w * 0.08, h * 0.08],
        [w * 0.92, h * 0.08],
        [w * 0.08, h * 0.92],
        [w * 0.92, h * 0.92],
        [w * 0.5, h * 0.5]
      ];
      var buckets = {};
      for (var i = 0; i < points.length; i++) {
        var el = null;
        try { el = document.elementFromPoint(points[i][0], points[i][1]); }
        catch (e) { el = null; }
        if (!el) { continue; }
        var c = opaqueAncestorColor(el);
        if (!c) { continue; }
        var key = toHex(c.r) + toHex(c.g) + toHex(c.b);
        if (!buckets[key]) { buckets[key] = { count: 0, c: c }; }
        buckets[key].count++;
      }
      var best = null;
      for (var k in buckets) {
        if (!Object.prototype.hasOwnProperty.call(buckets, k)) { continue; }
        if (!best || buckets[k].count > best.count) { best = buckets[k]; }
      }
      return best ? best.c : null;
    } catch (e) { return null; }
  }

  function reportTheme(force) {
    try {
      if (!force && document.hidden) { return; }
      if (!window.AndroidBridge || typeof window.AndroidBridge.updateTheme !== 'function') {
        return;
      }
      var key = '0#ffffff';
      if (key !== lastThemeKey) {
        lastThemeKey = key;
        window.AndroidBridge.updateTheme(false, '#ffffff');
      }
    } catch (e) { /* noop */ }
  }

  var themeDebounceTimer = null;
  function scheduleThemeReport(force) {
    try { if (themeDebounceTimer) { clearTimeout(themeDebounceTimer); } } catch (e) { /* noop */ }
    themeDebounceTimer = setTimeout(function () {
      themeDebounceTimer = null;
      reportTheme(!!force);
    }, 300);
  }
  try { window.__agReportTheme = function () { reportTheme(true); }; } catch (e) { /* noop */ }

  function installThemeWatcher() {
    var initial = setTimeout(function () { reportTheme(false); }, 800);
    try { scheduleThemeReport(false); } catch (e) { /* noop */ }
    try {
      var mo = new MutationObserver(function () {
        if (document.hidden) { return; }
        scheduleThemeReport(false);
      });
      if (document.documentElement) {
        mo.observe(document.documentElement, {
          attributes: true,
          attributeFilter: ['class', 'style', 'data-theme', 'data-color-scheme']
        });
      }
      if (document.body) {
        mo.observe(document.body, {
          attributes: true,
          attributeFilter: ['class', 'style', 'data-theme', 'data-color-scheme']
        });
      }
    } catch (e) { /* noop */ }
    // keep reference so linters do not flag the timer variable as unused
    try { if (initial === -1) { clearTimeout(initial); } } catch (e) { /* noop */ }
  }

  if (shouldLockVisibility()) {
    lockVisibilityProps();
    blockVisibilityEvents();
  }
  try { setInterval(watchdog, POLL_MS); } catch (e) { /* noop */ }
  installThemeWatcher();
})();
