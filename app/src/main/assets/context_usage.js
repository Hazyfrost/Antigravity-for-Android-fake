/*
 * context_usage.js — per-conversation context usage UI for the mobile WebView.
 *
 * Injected by MainActivity.onPageFinished (hot-swappable asset, idempotent).
 *
 * Data flow:
 *   1. Detect each visible composer, its selected model name and exact conversationId
 *      (DOM attributes, named React props, sole-composer route). Never guesses an arbitrary
 *      UUID and never uses "most recently active conversation".
 *   2. Ask native AndroidBridge.requestContextUsage(conversationId, modelName, requestId),
 *      which queries the optional PC bridge (same transcript estimation as the desktop app
 *      plus configured custom-model contextWindow limits).
 *   3. Also best-effort observe official JSON responses from the same origin that explicitly
 *      carry a conversationId plus context usage numbers; if present, prefer that data so an
 *      official value that the mobile page does not render is still displayed.
 *   4. Render a compact estimated pill beside the model selector (or a fixed fallback chip)
 *      showing tokens / limit / percent / remaining / compaction, strictly bound to the
 *      current conversationId + model key. Switching conversations clears old values at once.
 */
(function () {
  'use strict';

  if (window.__agContextUsageInjected) { return; }
  try { window.__agContextUsageInjected = true; } catch (e) { /* noop */ }

  var UUID = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;
  var composerSelector = '[data-testid="agent-input-box"], .no-focus-agent-input, ' +
    '[role="combobox"][contenteditable="true"][aria-label="Message input"]';
  var editorSelector = 'textarea, [role="combobox"][contenteditable="true"]';
  var triggerSelector = '[data-testid="model-selector-trigger"], button[aria-label*="Select model" i], ' +
    'button[aria-label*="Choose model" i], button[aria-label*="Switch model" i]';
  var panelSelector = '[data-testid="conversation-view"], [data-testid="cascade-view"], ' +
    '[data-conversation-id], [data-cascade-id]';
  var ignoredSelector = '[data-ag-context-ring], [data-ag-context-fallback], [data-agy-context-toolbar], .ag-context-pill';

  var states = new Map();
  var pending = new Map();
  var observedByConversation = new Map();
  var reqSeq = 0;
  var fallbackRing = null;
  var fallbackState = null;
  var stopped = false;
  var scheduled = false;
  var pendingScan = false;
  var lastScanAt = 0;
  var OBSERVED_TTL_MS = 60000;

  // ---- DOM helpers --------------------------------------------------------

  function visible(element) {
    try {
      for (var current = element; current; current = current.parentElement) {
        if (current.hidden || current.getAttribute('aria-hidden') === 'true') { return false; }
        var style = window.getComputedStyle(current);
        if (style.display === 'none' || style.visibility === 'hidden') { return false; }
      }
      return true;
    } catch (e) { return false; }
  }

  function nodeText(element) {
    try {
      return String((element && element.textContent) || '')
        .replace(/[▾▲▼◂▸◀▶]/g, '')
        .replace(/\s+/g, ' ')
        .trim();
    } catch (e) { return ''; }
  }

  function idFrom(value) {
    if (typeof value !== 'string') { return undefined; }
    var trimmed = value.trim();
    return UUID.test(trimmed) ? trimmed : undefined;
  }

  function isIgnored(node) {
    try { return !!(node && node.closest && node.closest(ignoredSelector)); }
    catch (e) { return false; }
  }

  function composers() {
    try {
      var candidates = Array.from(document.querySelectorAll(composerSelector)).filter(function (candidate) {
        return visible(candidate) &&
          (candidate.matches(editorSelector) || !!candidate.querySelector(editorSelector));
      });
      return candidates
        .filter(function (candidate) {
          return !candidates.some(function (other) {
            return other !== candidate && candidate.contains(other);
          });
        })
        .sort(function (a, b) {
          return Number(b.matches(editorSelector)) - Number(a.matches(editorSelector));
        });
    } catch (e) { return []; }
  }

  function conversationIdentity(element) {
    if (!element) { return undefined; }
    try {
      var attrs = ['data-conversation-id', 'data-cascade-id'];
      for (var a = 0; a < attrs.length; a++) {
        var id = idFrom(element.getAttribute(attrs[a]));
        if (id) { return id; }
      }
    } catch (e) { /* noop */ }
    try {
      var key = Object.keys(element).find(function (name) {
        return name.indexOf('__reactFiber') === 0 || name.indexOf('__reactInternalInstance') === 0;
      });
      var fiber = key ? element[key] : undefined;
      for (var depth = 0; fiber && depth < 80; depth++, fiber = fiber.return) {
        var props = fiber.memoizedProps;
        if (!props || typeof props !== 'object') { continue; }
        var values = [
          props.conversationId, props.cascadeId, props.activeConversationId, props.currentConversationId,
          props.conversation && props.conversation.id, props.cascade && props.cascade.id
        ];
        for (var i = 0; i < values.length; i++) {
          var found = idFrom(values[i]);
          if (found) { return found; }
        }
      }
    } catch (e) { /* Unknown React layout: leave identity unavailable. */ }
    return undefined;
  }

  function routeConversationId() {
    try {
      var rawSearch = window.location.search || '';
      var decodedSearch = rawSearch;
      try { decodedSearch = decodeURIComponent(rawSearch); } catch (e) {}
      var route = window.location.pathname + ' ' + rawSearch + ' ' + decodedSearch + ' ' + window.location.hash;
      var match = route.match(/(?:\/c\/|\/conversation\/|[?&#]p=c\/)([a-f0-9-]{36})(?:[/?#&\s]|$)/i);
      if (match) { return idFrom(match[1]); }
      var queryMatch = route.match(/(?:[?&#](?:conversationId|cascadeId|conversation_id|cascade_id)=)([a-f0-9-]{36})/i);
      if (queryMatch) { return idFrom(queryMatch[1]); }
    } catch (e) { /* noop */ }
    return undefined;
  }

  function isTriggerUsable(el) {
    if (!el || !el.isConnected) { return false; }
    return visible(el) || el.getAttribute('data-ag-moved-to-topbar') === '1';
  }

  function inferModelWindow(modelName) {
    var m = String(modelName || '').toLowerCase();
    if (/claude|sonnet|opus|haiku/.test(m)) { return 200000; }
    if (/deepseek|gpt-4|gpt-5|o1|o3|o4/.test(m)) { return 128000; }
    return 1000000;
  }

  function estimateDomUsage(conversationId, modelName) {
    try {
      var conv = document.querySelector('[data-testid="conversation-view"]') || document.querySelector('main');
      if (!conv) { return null; }
      var text = (conv.innerText || conv.textContent || '').trim();
      if (!text) { return null; }
      var cjk = 0;
      for (var i = 0; i < text.length; i++) {
        var code = text.charCodeAt(i);
        if (code >= 0x2E80 && code <= 0x9FFF) { cjk++; }
      }
      var other = text.length - cjk;
      var tokens = Math.max(1, Math.round(cjk * 1.45 + other * 0.28));
      var limit = inferModelWindow(modelName);
      return {
        ok: true,
        source: 'estimated',
        conversationId: conversationId || '',
        currentTokens: tokens,
        maxTokens: limit,
        contextWindow: limit,
        limitSource: 'model_default'
      };
    } catch (e) { return null; }
  }

  function readTarget(composer, soleComposer) {
    if (!composer || !composer.isConnected || !visible(composer)) { return undefined; }
    var trigger = composer.querySelector(triggerSelector);
    // Standalone Lexical editor layouts place the model toolbar beside the editor.
    if (!trigger && composer.matches('[data-lexical-editor], [contenteditable="true"]')) {
      var scope = composer;
      for (var depth = 0; !trigger && depth < 6 && scope.parentElement && scope.parentElement !== document.body; depth++) {
        scope = scope.parentElement;
        var controls = Array.from(scope.querySelectorAll(triggerSelector)).filter(isTriggerUsable);
        if (controls.length > 1) { break; }
        if (controls.length === 1) { trigger = controls[0]; }
      }
    }
    var boxScope = (composer.closest && composer.closest('[data-testid="agent-input-box"]')) || composer;
    var plusBtn = boxScope.querySelector('[data-testid="add-context-button"]');
    if (!plusBtn && trigger && trigger.parentElement) {
      plusBtn = trigger.parentElement.querySelector('[data-testid="add-context-button"]');
    }
    var anchor = (plusBtn && visible(plusBtn)) ? plusBtn : (trigger && visible(trigger) ? trigger : null);
    if (!anchor) { return undefined; }
    var modelName = trigger ? nodeText(trigger) : '';
    if (!modelName && trigger) {
      modelName = String(trigger.getAttribute('data-model') || '').trim();
    }
    if (modelName && modelName.length > 160) { modelName = ''; }
    var conversationId = conversationIdentity(composer) || (trigger ? conversationIdentity(trigger) : undefined);
    try {
      var panel = composer.closest(panelSelector);
      if (!conversationId && panel) { conversationId = conversationIdentity(panel); }
    } catch (e) { /* noop */ }
    if (!conversationId && soleComposer) { conversationId = routeConversationId(); }
    if (!conversationId && !soleComposer) { return undefined; }
    return {
      trigger: anchor,
      modelTrigger: trigger || anchor,
      modelName: modelName || 'Gemini',
      conversationId: conversationId || '',
      key: (conversationId || '') + '\n' + (modelName || 'Gemini'),
      fixed: false
    };
  }

  function readFallbackTarget() {
    var list = composers();
    if (list.length !== 1) { return undefined; }
    var composer = list[0];
    var conversationId = conversationIdentity(composer);
    if (!conversationId) {
      try {
        var panel = composer.closest(panelSelector);
        if (panel) { conversationId = conversationIdentity(panel); }
      } catch (e) { /* noop */ }
    }
    if (!conversationId) { conversationId = routeConversationId(); }
    if (!conversationId) { return undefined; }
    return {
      trigger: ensureFallbackRing(),
      modelName: '',
      conversationId: conversationId,
      key: conversationId + '\n',
      fixed: true
    };
  }

  // ---- Observed official usage (best effort) ------------------------------

  function isPositiveInt(value) {
    return typeof value === 'number' && isFinite(value) &&
      value > 0 && Math.floor(value) === value;
  }

  function pickNumber(obj, keys) {
    if (!obj || typeof obj !== 'object') { return undefined; }
    for (var i = 0; i < keys.length; i++) {
      var value = obj[keys[i]];
      if (typeof value === 'number' && isFinite(value) && value >= 0) {
        return value;
      }
    }
    return undefined;
  }

  function scanJsonForContext(obj, depth, seen, inherited, results) {
    if (!obj || typeof obj !== 'object' || depth > 6 || seen.count > 2500) { return; }
    seen.count++;
    if (Array.isArray(obj)) {
      for (var i = 0; i < obj.length; i++) {
        scanJsonForContext(obj[i], depth + 1, seen, inherited, results);
      }
      return;
    }
    var conversationId = idFrom(obj.conversationId) || idFrom(obj.cascadeId) ||
      idFrom(obj.conversation_id) || idFrom(obj.cascade_id) || inherited.conversationId;
    var modelName = typeof obj.modelName === 'string' ? obj.modelName.trim() : inherited.modelName;
    var next = { conversationId: conversationId, modelName: modelName };

    var currentTokens = pickNumber(obj, [
      'currentTokens', 'usedTokens', 'contextUsedTokens', 'contextTokens', 'tokensUsed'
    ]);
    var maxTokens = pickNumber(obj, [
      'maxTokens', 'contextWindow', 'contextLimit', 'maxContextTokens', 'maxInputTokens',
      'contextWindowSize', 'windowSize'
    ]);
    if (currentTokens !== undefined && conversationId) {
      results.push({
        conversationId: conversationId,
        modelName: modelName || '',
        currentTokens: Math.round(currentTokens),
        maxTokens: isPositiveInt(maxTokens) ? maxTokens : 0,
        compacted: !!(obj.compacted || obj.isCompacted || obj.hasCompacted || obj.checkpoint || obj.checkpoints > 0)
      });
    }
    var keys = Object.keys(obj);
    for (var k = 0; k < keys.length; k++) {
      var value = obj[keys[k]];
      if (value && typeof value === 'object') {
        scanJsonForContext(value, depth + 1, seen, next, results);
      }
    }
  }

  function ingestObservedJson(json) {
    try {
      var results = [];
      scanJsonForContext(json, 0, { count: 0 }, { conversationId: '', modelName: '' }, results);
      if (!results.length) { return; }
      var now = Date.now();
      var changed = false;
      for (var i = 0; i < results.length; i++) {
        var r = results[i];
        if (!r.conversationId) { continue; }
        var existing = observedByConversation.get(r.conversationId);
        if (existing && existing.usage && existing.usage.currentTokens === r.currentTokens &&
            existing.usage.maxTokens === r.maxTokens && existing.usage.compacted === r.compacted) {
          existing.at = now;
          continue;
        }
        var usage = {
          ok: true,
          conversationId: r.conversationId,
          source: 'official',
          currentTokens: r.currentTokens,
          compacted: r.compacted
        };
        if (r.maxTokens > 0) {
          usage.maxTokens = r.maxTokens;
          usage.contextWindow = r.maxTokens;
          usage.limitSource = 'configured';
        }
        observedByConversation.set(r.conversationId, {
          modelName: r.modelName,
          usage: usage,
          at: now
        });
        changed = true;
      }
      if (changed) { schedule(true); }
    } catch (e) { /* noop */ }
  }

  function getObserved(conversationId, modelName) {
    if (!conversationId) { return null; }
    var entry = observedByConversation.get(conversationId);
    if (!entry) { return null; }
    if (Date.now() - entry.at > OBSERVED_TTL_MS) {
      observedByConversation.delete(conversationId);
      return null;
    }
    if (entry.modelName && modelName && entry.modelName !== modelName) {
      return null;
    }
    return entry.usage;
  }

  function hookFetch() {
    try {
      if (typeof window.fetch !== 'function' || window.fetch.__agContextHooked) { return; }
      var origFetch = window.fetch;
      var wrapped = function (input) {
        var promise = origFetch.apply(this, arguments);
        try {
          var url = typeof input === 'string' ? input : ((input && input.url) || '');
          if (url && promise && typeof promise.then === 'function') {
            promise.then(function (response) {
              try {
                if (!response || !response.ok || response.type === 'opaque') { return; }
                var absolute;
                try { absolute = new URL(url, window.location.href); } catch (e) { return; }
                if (absolute.origin !== window.location.origin) { return; }
                var contentType = response.headers && response.headers.get
                  ? String(response.headers.get('content-type') || '') : '';
                if (contentType && contentType.toLowerCase().indexOf('json') < 0) { return; }
                var contentLength = response.headers && response.headers.get
                  ? parseInt(response.headers.get('content-length') || '0', 10) : 0;
                if (contentLength > 2 * 1024 * 1024) { return; }
                if (typeof response.clone !== 'function') { return; }
                var copy = response.clone();
                copy.text().then(function (text) {
                  try {
                    if (!text || text.length > 2 * 1024 * 1024) { return; }
                    ingestObservedJson(JSON.parse(text));
                  } catch (e) { /* noop */ }
                }).catch(function () { /* noop */ });
              } catch (e) { /* noop */ }
            }).catch(function () { /* noop */ });
          }
        } catch (e) { /* noop */ }
        return promise;
      };
      wrapped.__agContextHooked = true;
      window.fetch = wrapped;
    } catch (e) { /* noop */ }
  }

  // ---- Rendering ----------------------------------------------------------

  function createRing(fixed) {
    var button = document.createElement('button');
    button.type = 'button';
    button.dataset.agyContextRing = '';
    button.className = 'ag-context-pill agy-context-usage' + (fixed ? ' ag-context-fallback' : '');
    if (fixed) { button.id = 'ag-context-fallback'; }
    button.hidden = !!fixed;
    button.setAttribute('aria-label', 'Context usage');
    button.title = 'Context usage';
    var svgNS = 'http://www.w3.org/2000/svg';
    var svg = document.createElementNS(svgNS, 'svg');
    svg.setAttribute('class', 'ag-ctx-ring');
    svg.setAttribute('width', '14');
    svg.setAttribute('height', '14');
    svg.setAttribute('viewBox', '0 0 20 20');
    svg.setAttribute('aria-hidden', 'true');
    var bgCircle = document.createElementNS(svgNS, 'circle');
    bgCircle.setAttribute('cx', '10');
    bgCircle.setAttribute('cy', '10');
    bgCircle.setAttribute('r', '7');
    bgCircle.setAttribute('fill', 'none');
    bgCircle.setAttribute('stroke', 'currentColor');
    bgCircle.setAttribute('opacity', '0.25');
    bgCircle.setAttribute('stroke-width', '2.5');
    var arc = document.createElementNS(svgNS, 'circle');
    arc.setAttribute('class', 'ag-ctx-arc');
    arc.setAttribute('cx', '10');
    arc.setAttribute('cy', '10');
    arc.setAttribute('r', '7');
    arc.setAttribute('fill', 'none');
    arc.setAttribute('stroke', 'currentColor');
    arc.setAttribute('stroke-width', '2.5');
    arc.setAttribute('stroke-linecap', 'round');
    arc.setAttribute('stroke-dasharray', '44');
    arc.setAttribute('stroke-dashoffset', '44');
    arc.setAttribute('transform', 'rotate(-90 10 10)');
    svg.appendChild(bgCircle);
    svg.appendChild(arc);
    var label = document.createElement('span');
    label.className = 'ag-ctx-text';
    label.textContent = '\u2026';
    button.appendChild(svg);
    button.appendChild(label);
    return button;
  }

  function ensureFallbackRing() {
    if (fallbackRing && fallbackRing.isConnected) { return fallbackRing; }
    fallbackRing = createRing(true);
    fallbackRing.addEventListener('click', function (event) {
      try {
        event.preventDefault();
        event.stopPropagation();
        if (fallbackState) {
          fallbackState.lastRequest = 0;
          request(fallbackState, true);
        }
      } catch (e) { /* noop */ }
    });
    fallbackRing.addEventListener('mousedown', function (event) { event.stopPropagation(); });
    try {
      (document.body || document.documentElement).appendChild(fallbackRing);
    } catch (e) { /* noop */ }
    return fallbackRing;
  }

  function ensureNormalRingElement(state) {
    var ring = state.ring;
    if (!state.textEl) {
      state.textEl = ring.querySelector('.ag-ctx-text');
      state.arcEl = ring.querySelector('.ag-ctx-arc');
    }
    if (!state.fixed && state.target && state.target.trigger && state.target.trigger.isConnected) {
      if (state.target.trigger.nextElementSibling !== ring) {
        try { state.target.trigger.insertAdjacentElement('afterend', ring); }
        catch (e) { /* noop */ }
      }
    }
    return ring;
  }

  function fullNumber(value) {
    try {
      return Number(value).toLocaleString('en-US');
    } catch (e) {
      return String(value).replace(/\B(?=(\d{3})+(?!\d))/g, ',');
    }
  }

  function compactNumber(value) {
    var n = Math.max(0, Math.round(Number(value) || 0));
    if (n >= 1000000) {
      return (n / 1000000).toFixed(n >= 10000000 ? 0 : 1).replace(/\.0$/, '') + 'M';
    }
    if (n >= 1000) {
      return (n / 1000).toFixed(n >= 100000 ? 0 : 1).replace(/\.0$/, '') + 'k';
    }
    return String(n);
  }

  function limitFromUsage(usage, fallbackModelName) {
    if (!usage) { return 0; }
    var max = pickNumber(usage, ['maxTokens', 'max_tokens', 'limit', 'contextWindow', 'context_window']);
    if (isPositiveInt(max)) { return max; }
    if (pickNumber(usage, ['currentTokens', 'current_tokens']) !== undefined) {
      return inferModelWindow(usage.modelName || window.innerModel || fallbackModelName || '');
    }
    return 0;
  }

  function postLiveUsage(state, usage, count, limit, pct, text) {
    if (!window.agShellPort || typeof window.agShellPort.postMessage !== 'function') { return; }
    try {
      window.agShellPort.postMessage(JSON.stringify({
        type: 'contextUsageLive',
        conversationId: (state.target && state.target.conversationId) || (usage && usage.conversationId) || '',
        modelName: (usage && usage.modelName) || window.innerModel ||
          (state.target && state.target.modelName) || state.modelName || '',
        currentTokens: count,
        maxTokens: limit,
        pct: pct,
        text: text
      }));
    } catch (e) { /* noop */ }
  }

  function render(state) {
    try {
      var target = state.target;
      var ring = ensureNormalRingElement(state);
      if (!ring) { return; }
      var usage = state.usage;
      var hasConversationId = !!target.conversationId;
      if (hasConversationId && (!usage || usage.ok === false || usage.source === 'unavailable')) {
        var domEst = estimateDomUsage(target.conversationId, target.modelName);
        if (domEst) { usage = domEst; }
      }
      var rawCurrent = usage && pickNumber(usage, ['currentTokens', 'current_tokens']);
      var hasCurrent = typeof rawCurrent === 'number' && isFinite(rawCurrent);
      var estimated = hasConversationId && !!(usage && usage.ok !== false && usage.source === 'estimated' && hasCurrent);
      var official = hasConversationId && !!(usage && usage.ok !== false && usage.source === 'official' && hasCurrent);
      var live = estimated || official;
      var count = live ? Math.max(0, Math.round(rawCurrent)) : 0;
      var limit = live ? limitFromUsage(usage, target.modelName) : (!hasConversationId ? inferModelWindow(target.modelName) : 0);
      var limitSource = usage && usage.limitSource ? usage.limitSource : (limit ? 'configured' : '');
      var pct = (live && limit) ? Math.round(Math.max(0, Math.min(100, count / limit * 100)) * 10) / 10 : (!hasConversationId ? 0 : null);
      var remaining = (live && limit) ? Math.max(0, limit - count) : null;
      var compacted = live && !!(usage && usage.compacted);
      var error = usage && usage.error ? String(usage.error) : '';

      var text;
      if (live) {
        text = (estimated ? '~' : '') + compactNumber(count);
        if (limit) {
          text += '/' + compactNumber(limit) + ' · ' + pct.toFixed(1) + '%';
        }
        if (compacted) { text += ' · compacted'; }
        postLiveUsage(state, usage, count, limit, pct, text);
      } else if (!hasConversationId) {
        text = '0%';
      } else {
        text = '…';
      }

      var parts = [];
      if (live) {
        parts.push((estimated ? 'Visible conversation estimate' : 'Official conversation data') +
          ': ~' + fullNumber(count) + ' tokens');
        if (limit) {
          parts.push('Context limit ' + fullNumber(limit) +
            (limitSource === 'configured' ? ' (configured model limit)' : ''));
          parts.push('Used ~' + (pct === null ? '?' : pct.toFixed(1)) + '%');
          parts.push('Remaining ~' + fullNumber(remaining) + ' tokens');
        } else {
          parts.push('Unknown model context limit');
        }
        if (compacted) { parts.push('Context compaction occurred (CHECKPOINT)'); }
        if (pct !== null && pct >= 85) { parts.push('Approaching context limit; compaction may trigger'); }
      } else {
        parts.push('Context usage temporarily unavailable');
        if (error) { parts.push('Reason: ' + error); }
      }
      if (!hasConversationId) {
        parts.push('Could not identify the current conversation ID yet; showing ? to avoid cross-conversation mix-up');
      } else {
        parts.push('Conversation ' + target.conversationId.slice(0, 8));
      }
      if (target.modelName) { parts.push('Model ' + target.modelName); }
      if (estimated) {
        parts.push('Estimated from PC bridge; excludes hidden system prompt, tool definitions and images; actual usage may be higher');
      }
      parts.push('Tap to force refresh');
      var tooltip = parts.join('; ');
      if (ring.title !== tooltip) {
        ring.title = tooltip;
        ring.setAttribute('aria-label', tooltip);
      }

      var cacheKey = text + '|' + (pct === null ? '' : pct.toFixed(1)) + '|' +
        (pct !== null && pct >= 85 ? 'warn' : '') + '|' + (live ? '1' : '0');
      if (state.lastRendered !== cacheKey) {
        state.lastRendered = cacheKey;
        if (state.textEl) { state.textEl.textContent = text; }
        if (state.arcEl) {
          var fraction = (live && limit && pct !== null) ? Math.max(0, Math.min(1, count / limit)) : 0;
          state.arcEl.setAttribute('stroke-dashoffset', (44 * (1 - fraction)).toFixed(2));
          state.arcEl.style.opacity = limit ? '1' : '0';
        }
        if (pct !== null && pct >= 85) { ring.classList.add('ag-ctx-warn'); }
        else { ring.classList.remove('ag-ctx-warn'); }
      }

      if (state.fixed) {
        ring.hidden = false;
      } else if (ring.parentNode !== (target.trigger && target.trigger.parentNode) ||
        (target.trigger && target.trigger.nextElementSibling !== ring)) {
        if (target.trigger && target.trigger.isConnected) {
          try { target.trigger.insertAdjacentElement('afterend', ring); }
          catch (e) { /* noop */ }
        }
      }
    } catch (e) { /* noop */ }
  }

  // ---- Request lifecycle --------------------------------------------------

  function request(state, force) {
    try {
      if (!state || !state.composer || !state.composer.isConnected) { return; }
      var target = state.target;
      if (!target) { return; }
      if (!target.conversationId) {
        state.usage = { ok: false, source: 'unavailable', error: 'unknown_conversation' };
        state.inFlight = false;
        state.queued = false;
        render(state);
        return;
      }
      var observed = getObserved(target.conversationId, target.modelName);
      if (observed && observed.maxTokens) {
        state.usage = observed;
        state.inFlight = false;
        render(state);
        return;
      }
      var hasPort = !!(window.agShellPort && typeof window.agShellPort.postMessage === 'function');
      var hasBridge = !!(window.AndroidBridge &&
        typeof window.AndroidBridge.requestContextUsage === 'function');
      if (!hasPort && !hasBridge) {
        state.usage = observed || { ok: false, source: 'unavailable', error: 'bridge_missing' };
        render(state);
        return;
      }
      if (state.inFlight) {
        if (force) { state.queued = true; }
        return;
      }
      if (!force && Date.now() - state.lastRequest < 3000) { return; }
      state.inFlight = true;
      state.lastRequest = Date.now();
      var reqId = 'ctx_' + (++reqSeq) + '_' + Date.now();
      var requestedKey = target.key;
      var requestedConversationId = target.conversationId;
      state.activeRequestId = reqId;
      pending.set(reqId, {
        state: state,
        key: requestedKey,
        conversationId: requestedConversationId
      });
      try {
        if (hasPort) {
          window.agShellPort.postMessage(JSON.stringify({
            type: 'contextUsageRequest',
            conversationId: requestedConversationId,
            modelName: target.modelName || '',
            requestId: reqId
          }));
        } else {
          window.AndroidBridge.requestContextUsage(
            requestedConversationId,
            target.modelName || '',
            reqId
          );
        }
      } catch (err) {
        pending.delete(reqId);
        state.inFlight = false;
        state.activeRequestId = null;
        state.usage = { ok: false, source: 'unavailable', error: 'bridge_exception' };
        render(state);
        return;
      }
      setTimeout(function () {
        var entry = pending.get(reqId);
        if (entry && entry.state === state && state.activeRequestId === reqId) {
          pending.delete(reqId);
          state.activeRequestId = null;
          if (state.inFlight) { state.inFlight = false; }
          if (!state.usage) {
            state.usage = {
              ok: false, source: 'unavailable',
              conversationId: requestedConversationId, error: 'timeout'
            };
            render(state);
          }
        }
      }, 9000);
    } catch (e) { /* noop */ }
  }

  function normalizeUsage(usage, fallbackConversationId) {
    if (!usage || typeof usage !== 'object') {
      return { ok: false, source: 'unavailable', conversationId: fallbackConversationId, error: 'invalid' };
    }
    if (usage.ok === false || usage.source === 'unavailable') {
      return {
        ok: false,
        source: 'unavailable',
        conversationId: usage.conversationId || fallbackConversationId,
        error: usage.error || 'unavailable'
      };
    }
    var count = Number(usage.currentTokens);
    if (!isFinite(count) || count < 0) {
      return {
        ok: false, source: 'unavailable',
        conversationId: usage.conversationId || fallbackConversationId,
        error: 'invalid_tokens'
      };
    }
    var out = {
      ok: true,
      conversationId: usage.conversationId || fallbackConversationId || '',
      source: usage.source === 'official' ? 'official' : 'estimated',
      currentTokens: Math.round(count),
      compacted: !!usage.compacted
    };
    var limit = limitFromUsage(usage);
    if (limit) {
      out.maxTokens = limit;
      out.contextWindow = limit;
      out.limitSource = usage.limitSource || 'configured';
    }
    if (typeof usage.checkpoints === 'number') { out.checkpoints = usage.checkpoints; }
    return out;
  }

  window.__agOnContextUsage = function (requestId, usage) {
    try {
      var entry = pending.get(requestId);
      if (!entry) { return; }
      pending.delete(requestId);
      var state = entry.state;
      if (!state || states.get(state.composer) !== state) { return; }
      if (state.activeRequestId !== requestId) { return; }
      state.activeRequestId = null;
      state.inFlight = false;
      var sole = composers().length <= 1;
      var current = state.fixed ? readFallbackTarget() : readTarget(state.composer, sole);
      if (!current || current.key !== entry.key) {
        if (current) { state.target = current; }
        state.usage = undefined;
        state.lastRequest = 0;
        state.queued = true;
        render(state);
        return;
      }
      state.target = current;
      var observed = getObserved(entry.conversationId, current.modelName);
      if (observed) {
        var bridgeLimit = limitFromUsage(usage);
        if (!observed.maxTokens && bridgeLimit) {
          observed.maxTokens = bridgeLimit;
          observed.contextWindow = bridgeLimit;
          observed.limitSource = (usage && usage.limitSource) || 'configured';
        }
        state.usage = observed;
      } else if (!usage || typeof usage !== 'object' || usage.ok === false ||
        usage.source === 'unavailable') {
        state.usage = {
          ok: false,
          source: 'unavailable',
          conversationId: entry.conversationId,
          error: (usage && usage.error) || 'unavailable'
        };
      } else if (usage.conversationId && usage.conversationId !== entry.conversationId) {
        // Strict binding: never apply a response for a different conversation.
        state.usage = {
          ok: false,
          source: 'unavailable',
          conversationId: entry.conversationId,
          error: 'conversation_mismatch'
        };
      } else {
        state.usage = normalizeUsage(usage, entry.conversationId);
      }
      render(state);
      if (state.queued) {
        state.queued = false;
        state.lastRequest = 0;
        request(state, true);
      }
    } catch (e) { /* noop */ }
  };

  // ---- Scan / refresh loop ------------------------------------------------

  function cleanupState(state) {
    try {
      if (state.fixed) {
        if (fallbackState === state) { fallbackState = null; }
        if (fallbackRing) { fallbackRing.hidden = true; }
      } else if (state.ring && state.ring.parentNode) {
        state.ring.parentNode.removeChild(state.ring);
      }
    } catch (e) { /* noop */ }
  }

  function refresh(force, scan) {
    if (stopped) { return; }
    try {
      var list = composers();
      var sole = list.length <= 1;
      var normalTargets = new Map();
      var usedTriggers = new Set();
      for (var i = 0; i < list.length; i++) {
        var composer = list[i];
        var target = readTarget(composer, sole);
        if (target && !usedTriggers.has(target.trigger)) {
          usedTriggers.add(target.trigger);
          normalTargets.set(composer, target);
        }
      }
      if (normalTargets.size === 0 && list.length === 1) {
        var fallbackTarget = readFallbackTarget();
        if (fallbackTarget) { normalTargets.set(list[0], fallbackTarget); }
      }

      var fixedPresent = false;
      normalTargets.forEach(function (t) { if (t.fixed) { fixedPresent = true; } });
      if (!fixedPresent && fallbackRing) { fallbackRing.hidden = true; }
      if (!fixedPresent && fallbackState && !normalTargets.has(fallbackState.composer)) {
        fallbackState = null;
      }

      // Remove states whose composer/target disappeared or switched fixed/normal mode.
      Array.from(states.keys()).forEach(function (composerKey) {
        var st = states.get(composerKey);
        var t = normalTargets.get(composerKey);
        if (!st || !t || !!t.fixed !== !!st.fixed) {
          if (st) { cleanupState(st); }
          states.delete(composerKey);
        }
      });

      normalTargets.forEach(function (t, composerKey) {
        var state = states.get(composerKey);
        var changed = false;
        if (!state) {
          var ring = t.fixed ? ensureFallbackRing() : createRing(false);
          state = {
            composer: composerKey,
            target: t,
            fixed: !!t.fixed,
            ring: ring,
            usage: undefined,
            inFlight: false,
            activeRequestId: null,
            queued: false,
            lastRequest: 0,
            lastRendered: ''
          };
          if (state.fixed) {
            fallbackState = state;
          } else {
            (function (ownState, ownComposer) {
              ring.addEventListener('click', function (event) {
                try {
                  event.preventDefault();
                  event.stopPropagation();
                  ownState.lastRequest = 0;
                  request(ownState, true);
                } catch (e) { /* noop */ }
              });
              ring.addEventListener('mousedown', function (event) { event.stopPropagation(); });
              ring.addEventListener('touchstart', function (event) { event.stopPropagation(); }, { passive: true });
            })(state, composerKey);
          }
          states.set(composerKey, state);
          changed = true;
        } else if (state.target.key !== t.key) {
          state.usage = undefined;
          state.lastRequest = 0;
          state.inFlight = false;
          state.activeRequestId = null;
          state.queued = false;
          changed = true;
        }
        state.target = t;
        if (t.fixed) { fallbackState = state; }
        var obs = getObserved(t.conversationId, t.modelName);
        if (changed) {
          if (obs) { state.usage = obs; }
        } else if (obs && state.usage && state.usage.source !== 'official') {
          state.usage = obs;
        }
        render(state);
        request(state, force || changed);
      });
    } catch (e) { /* noop */ }
  }

  function schedule(scan) {
    if (stopped) { return; }
    pendingScan = pendingScan || !!scan;
    if (scheduled) { return; }
    scheduled = true;
    var wait = 500;
    var elapsed = Date.now() - lastScanAt;
    if (lastScanAt > 0 && elapsed < 500) { wait = 500 - elapsed; }
    setTimeout(function () {
      scheduled = false;
      lastScanAt = Date.now();
      var shouldScan = pendingScan;
      pendingScan = false;
      refresh(false, shouldScan);
    }, wait);
  }

  function forceRefreshRoute() {
    if (stopped) { return; }
    refresh(true, true);
  }

  function installObservers() {
    try {
      var observer = new MutationObserver(function (records) {
        if (stopped) { return; }
        for (var i = 0; i < records.length; i++) {
          var record = records[i];
          if (isIgnored(record.target)) { continue; }
          if (record.type === 'childList') {
            var allIgnored = true;
            var added = record.addedNodes || [];
            for (var j = 0; j < added.length; j++) {
              if (!(added[j].nodeType === 1 && isIgnored(added[j]))) { allIgnored = false; break; }
            }
            if (allIgnored && added.length > 0) { continue; }
          }
          schedule(true);
          return;
        }
      });
      var target = document.body || document.documentElement;
      if (target) {
        observer.observe(target, {
          childList: true,
          subtree: true,
          attributes: true,
          attributeFilter: [
            'data-conversation-id', 'data-cascade-id', 'data-state',
            'hidden', 'aria-hidden', 'class', 'style'
          ]
        });
      }
    } catch (e) { /* noop */ }

    try {
      ['pushState', 'replaceState'].forEach(function (method) {
        var original = window.history && window.history[method];
        if (typeof original !== 'function') { return; }
        window.history[method] = function () {
          var result = original.apply(this, arguments);
          try { schedule(true); } catch (e) { /* noop */ }
          return result;
        };
      });
    } catch (e) { /* noop */ }

    try {
      window.addEventListener('popstate', forceRefreshRoute);
      window.addEventListener('hashchange', forceRefreshRoute);
      window.addEventListener('focus', function () { schedule(true); });
      window.addEventListener('online', forceRefreshRoute);
    } catch (e) { /* noop */ }
  }

  hookFetch();
  installObservers();
  function initialRefresh() {
    if (!stopped) { refresh(false, true); }
  }
  try { setTimeout(initialRefresh, 1000); } catch (e) { initialRefresh(); }
  try {
    setInterval(function () {
      if (!stopped && !document.hidden) { refresh(false, true); }
    }, 8000);
  } catch (e) { /* noop */ }
  try {
    window.addEventListener('pagehide', function () {
      stopped = true;
      states.forEach(function (state) { cleanupState(state); });
      states.clear();
      pending.clear();
    }, { once: true });
  } catch (e) { /* noop */ }
})();
