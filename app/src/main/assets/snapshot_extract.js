/*
 * snapshot_extract.js — export a small read-only plain-text snapshot of the currently
 * visible official conversation for fast cold-start preview (SnapshotOverlayView).
 *
 * - Official origin only; never sends data to any server.
 * - Stores at most the last 30 message texts (<=2000 chars each) via AndroidBridge.
 * - Debounces DOM changes by 15s; native onStop() also triggers an immediate export.
 * - Calls AndroidBridge.notifyPageInteractive() once the page looks usable so native
 *   can fade out the overlay (and never blocks OAuth pages).
 * - Idempotent and fully try/catch wrapped.
 */
(function () {
  'use strict';

  if (window.__agSnapshotInjected) { return; }
  function __agPortSend(type, data) {
    try {
      if (window.agShellPort && typeof window.agShellPort.postMessage === 'function') {
        window.agShellPort.postMessage(JSON.stringify({ type: type, data: data }));
        return true;
      }
    } catch (e) {}
    return false;
  }

  try { window.__agSnapshotInjected = true; } catch (e) { /* noop */ }

  var UUID = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;
  var ROUTE_UUID = /\/c\/([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})(?:[/?#]|$)/i;
  var MAX_MESSAGES = 30;
  var MAX_TEXT_CHARS = 2000;
  var MAX_SNAPSHOT_JSON_CHARS = 200000;
  var DEBOUNCE_MS = 15000;
  var IGNORED_SELECTOR =
    '[data-ag-context-ring], [data-ag-context-fallback], [data-agy-context-toolbar], .ag-context-pill';
  var COMPOSER_SELECTOR =
    '[data-testid="agent-input-box"], .no-focus-agent-input, ' +
    '[role="combobox"][contenteditable="true"], textarea';
  var MESSAGE_SELECTORS = [
    '[data-message-author-role]',
    '[data-message-role]',
    '[data-author-role]',
    '[data-message-id]',
    '[data-testid*="message"]',
    '[role="article"]',
    'article'
  ];
  var ACTION_LABEL_RE = /^(copy|复制|retry|重试|edit|编辑|more|更多|share|分享|save|保存|thumbs up|thumbs down|like|dislike|赞|踩|regenerate|重新生成|stop|停止)$/i;

  var exportTimer = null;
  var initialTimers = [];
  var notifySentFor = '';
  var lastExportAt = 0;
  var stopped = false;

  function isOfficialLocation() {
    try {
      if (location.protocol !== 'https:') { return false; }
      var host = String(location.hostname || '').toLowerCase();
      return host === 'antigravity.google.com' || host.slice(-23) === '.antigravity.google.com';
    } catch (e) { return false; }
  }

  function bridge() {
    try { return window.AndroidBridge || null; } catch (e) { return null; }
  }

  function isIgnoredNode(node) {
    try {
      if (!node) { return false; }
      var el = node.nodeType === 1 ? node : node.parentElement;
      return !!(el && el.closest && el.closest(IGNORED_SELECTOR));
    } catch (e) { return false; }
  }

  function isVisible(el) {
    try {
      if (!el) { return false; }
      if (el.hidden || el.getAttribute('aria-hidden') === 'true') { return false; }
      var rect = el.getBoundingClientRect();
      if (rect.width <= 0 && rect.height <= 0) { return false; }
      var style = window.getComputedStyle(el);
      return style.display !== 'none' && style.visibility !== 'hidden' && style.opacity !== '0';
    } catch (e) { return false; }
  }

  function normalizeId(value) {
    if (typeof value !== 'string') { return ''; }
    var trimmed = value.trim();
    return UUID.test(trimmed) ? trimmed : '';
  }

  function findConversationId() {
    try {
      var match = String(location.pathname || '').match(ROUTE_UUID);
      if (match && UUID.test(match[1])) { return match[1]; }
    } catch (e) { /* noop */ }
    try {
      var params = new URLSearchParams(location.search || '');
      var names = ['conversationId', 'conversation_id', 'cascadeId', 'id'];
      for (var p = 0; p < names.length; p++) {
        var id = normalizeId(params.get(names[p]) || '');
        if (id) { return id; }
      }
    } catch (e) { /* noop */ }
    try {
      var nodes = document.querySelectorAll('[data-conversation-id], [data-cascade-id]');
      for (var i = 0; i < nodes.length; i++) {
        var domId = normalizeId(nodes[i].getAttribute('data-conversation-id') || '') ||
          normalizeId(nodes[i].getAttribute('data-cascade-id') || '');
        if (domId) { return domId; }
      }
    } catch (e) { /* noop */ }
    try {
      var anchors = document.querySelectorAll('a[href*="/c/"]');
      for (var a = 0; a < anchors.length; a++) {
        var m = String(anchors[a].getAttribute('href') || '').match(ROUTE_UUID);
        if (m && UUID.test(m[1])) { return m[1]; }
      }
    } catch (e) { /* noop */ }
    try {
      var composer = document.querySelector(COMPOSER_SELECTOR);
      if (composer) {
        var key = Object.keys(composer).find(function (name) {
          return name.indexOf('__reactFiber') === 0 || name.indexOf('__reactInternalInstance') === 0;
        });
        var fiber = key ? composer[key] : null;
        for (var depth = 0; fiber && depth < 40; depth++, fiber = fiber.return) {
          var props = fiber.memoizedProps;
          if (!props || typeof props !== 'object') { continue; }
          var values = [
            props.conversationId, props.cascadeId, props.activeConversationId,
            props.currentConversationId,
            props.conversation && props.conversation.id,
            props.cascade && props.cascade.id
          ];
          for (var v = 0; v < values.length; v++) {
            var found = normalizeId(values[v]);
            if (found) { return found; }
          }
        }
      }
    } catch (e) { /* noop */ }
    return '';
  }

  function roleFromElement(el) {
    var attrs = ['data-message-author-role', 'data-message-role', 'data-author-role', 'data-role'];
    try {
      for (var a = 0; a < attrs.length; a++) {
        var val = String(el.getAttribute(attrs[a]) || '').trim().toLowerCase();
        if (!val) { continue; }
        if (val === 'user' || val === 'human' || val.indexOf('user') >= 0) { return 'user'; }
        if (val === 'assistant' || val === 'model' || val === 'agent' || val === 'bot' ||
            val.indexOf('assistant') >= 0 || val.indexOf('model') >= 0) {
          return 'assistant';
        }
      }
    } catch (e) { /* noop */ }
    try {
      for (var node = el, d = 0; node && node.nodeType === 1 && d < 4; node = node.parentElement, d++) {
        var combined = [
          node.getAttribute('class') || '',
          node.getAttribute('data-testid') || '',
          node.getAttribute('aria-label') || ''
        ].join(' ').toLowerCase();
        if (/(^|[\s_-])(user|human|prompt)([\s_-]|$)|user-message|human-message/.test(combined)) {
          return 'user';
        }
        if (/assistant|model-response|model-message|agent-message|bot-message|ai-message/.test(combined)) {
          return 'assistant';
        }
      }
    } catch (e) { /* noop */ }
    return '';
  }

  function cleanText(raw) {
    var text = String(raw || '')
      .replace(/\u200b|\u200c|\u200d|\ufeff/g, '')
      .replace(/\r\n/g, '\n')
      .replace(/\r/g, '\n');
    var lines = text.split('\n');
    var kept = [];
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].replace(/[ \t]+$/g, '');
      if (ACTION_LABEL_RE.test(line.trim())) { continue; }
      kept.push(line);
    }
    text = kept.join('\n').replace(/\n{4,}/g, '\n\n\n').trim();
    if (text.length > MAX_TEXT_CHARS) {
      text = text.slice(0, MAX_TEXT_CHARS - 1) + '…';
    }
    return text;
  }

  function textOf(el) {
    try {
      var raw = typeof el.innerText === 'string' && el.innerText.length > 0
        ? el.innerText
        : (el.textContent || '');
      return cleanText(raw);
    } catch (e) { return ''; }
  }

  function extractMessages() {
    var chosen = [];
    for (var s = 0; s < MESSAGE_SELECTORS.length && chosen.length === 0; s++) {
      var selector = MESSAGE_SELECTORS[s];
      var candidates;
      try { candidates = Array.prototype.slice.call(document.querySelectorAll(selector)); }
      catch (e) { continue; }
      candidates = candidates.filter(function (el) {
        if (!el || isIgnoredNode(el) || !isVisible(el)) { return false; }
        try {
          if (el.matches('button, textarea, input, select, option')) { return false; }
          if (el.closest && el.closest('[data-testid="agent-input-box"], .no-focus-agent-input')) { return false; }
        } catch (e) { /* noop */ }
        return true;
      });
      if (candidates.length === 0) { continue; }
      // Prefer leaf-most nodes so wrapper containers are not double-counted.
      var leafMost = candidates.filter(function (el) {
        for (var i = 0; i < candidates.length; i++) {
          if (candidates[i] !== el && el.contains(candidates[i])) { return false; }
        }
        return true;
      });
      var seenText = {};
      var items = [];
      for (var i = 0; i < leafMost.length; i++) {
        var el = leafMost[i];
        var text = textOf(el);
        if (!text || text.length > 12000) { continue; }
        if (seenText[text]) { continue; }
        seenText[text] = true;
        items.push({ el: el, text: text });
      }
      if (items.length > 0) { chosen = items; }
    }
    if (chosen.length === 0) { return []; }

    var recent = chosen.slice(-MAX_MESSAGES);
    var messages = [];
    var lastRole = '';
    for (var k = 0; k < recent.length; k++) {
      var role = roleFromElement(recent[k].el);
      if (!role) {
        role = lastRole === 'user' ? 'assistant' : 'user';
      }
      lastRole = role;
      messages.push({ role: role, text: recent[k].text });
    }
    return messages;
  }

  function buildPayload() {
    var url = String(location.href || '');
    return {
      url: url,
      conversationId: findConversationId(),
      title: String(document.title || '').slice(0, 200),
      updatedAt: Date.now(),
      messages: extractMessages()
    };
  }

  function trimPayloadToFit(payload, maxChars) {
    var json = JSON.stringify(payload);
    while (json.length > maxChars && payload.messages.length > 4) {
      payload.messages.shift();
      json = JSON.stringify(payload);
    }
    if (json.length > maxChars) {
      for (var i = 0; i < payload.messages.length; i++) {
        if (payload.messages[i].text.length > 400) {
          payload.messages[i].text = payload.messages[i].text.slice(0, 399) + '…';
        }
      }
      json = JSON.stringify(payload);
    }
    return json;
  }

  function exportSnapshot() {
    try {
      if (stopped || !isOfficialLocation()) { return false; }
      var api = bridge();
      var viaPort = !!(window.agShellPort && typeof window.agShellPort.postMessage === 'function');
      if (!viaPort && (!api || typeof api.saveChatSnapshot !== 'function')) { return false; }
      var payload = buildPayload();
      if (!payload.messages || payload.messages.length === 0) { return false; }
      var json = trimPayloadToFit(payload, MAX_SNAPSHOT_JSON_CHARS);
      if (json.length > MAX_SNAPSHOT_JSON_CHARS) { return false; }
      lastExportAt = Date.now();
      if (!__agPortSend('saveChatSnapshot', json)) { api.saveChatSnapshot(json); }
      return true;
    } catch (e) { return false; }
  }
  try { window.__agExportSnapshot = exportSnapshot; } catch (e) { /* noop */ }

  function scheduleExport() {
    try {
      if (stopped || document.hidden) { return; }
      if (exportTimer) { clearTimeout(exportTimer); }
      exportTimer = setTimeout(function () {
        exportTimer = null;
        exportSnapshot();
      }, DEBOUNCE_MS);
    } catch (e) { /* noop */ }
  }

  function maybeNotifyInteractive() {
    try {
      if (stopped || !isOfficialLocation()) { return false; }
      var api = bridge();
      var portOk = !!(window.agShellPort && typeof window.agShellPort.postMessage === 'function');
      if (!portOk && (!api || typeof api.notifyPageInteractive !== 'function')) { return false; }
      var payload = buildPayload();
      var hasComposer = false;
      try { hasComposer = !!document.querySelector(COMPOSER_SELECTOR); } catch (e) { hasComposer = false; }
      var key = (payload.conversationId || location.pathname || '') + '|' + (payload.messages.length > 0 ? 'm' : '') +
        '|' + (hasComposer ? 'c' : '');
      if (!hasComposer && payload.messages.length === 0) { return false; }
      if (notifySentFor === key) { return true; }
      notifySentFor = key;
      if (!__agPortSend('pageInteractive', payload.conversationId || '')) {
        api.notifyPageInteractive(payload.conversationId || '');
      }
      return true;
    } catch (e) { return false; }
  }

  function installObservers() {
    try {
      var observer = new MutationObserver(function (records) {
        if (stopped || document.hidden) { return; }
        for (var i = 0; i < records.length; i++) {
          var record = records[i];
          if (isIgnoredNode(record.target)) { continue; }
          if (record.type === 'childList') {
            var added = record.addedNodes || [];
            var allIgnored = added.length > 0;
            for (var j = 0; j < added.length; j++) {
              if (!(added[j].nodeType === 1 && isIgnoredNode(added[j]))) {
                allIgnored = false;
                break;
              }
            }
            if (allIgnored) { continue; }
          }
          scheduleExport();
          return;
        }
      });
      var target = document.body || document.documentElement;
      if (target) {
        observer.observe(target, { childList: true, subtree: true, characterData: true });
      }
    } catch (e) { /* noop */ }

    try {
      window.addEventListener('pagehide', function () {
        try { if (exportTimer) { clearTimeout(exportTimer); exportTimer = null; } } catch (e) { /* noop */ }
        exportSnapshot();
        stopped = true;
      }, { once: true });
      document.addEventListener('visibilitychange', function () {
        if (document.hidden) {
          try { if (exportTimer) { clearTimeout(exportTimer); exportTimer = null; } } catch (e) { /* noop */ }
          exportSnapshot();
        } else {
          scheduleExport();
        }
      });
    } catch (e) { /* noop */ }
  }

  if (!isOfficialLocation()) { return; }

  installObservers();
  // First-pass export after the SPA has had time to render, then periodic interactive probes
  // only while not yet notified (main also dismisses via hard timeout/skip button).
  try {
    initialTimers.push(setTimeout(function () { exportSnapshot(); }, 3000));
    initialTimers.push(setTimeout(function () { maybeNotifyInteractive(); }, 1200));
    initialTimers.push(setTimeout(function () { maybeNotifyInteractive(); }, 3000));
    initialTimers.push(setTimeout(function () { maybeNotifyInteractive(); }, 6000));
  } catch (e) { /* noop */ }
})();
