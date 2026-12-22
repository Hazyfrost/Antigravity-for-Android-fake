/*
 * shell_ui.js — Dual-frame native shell bridge for Antigravity Remote App.
 * Runs in BOTH:
 *   1) Outer frame: https://antigravity.google.com (OneBar profile + lobby fallback)
 *   2) App iframe:  https://antigravity.static.usercontent.goog (Antigravity SPA UI)
 *
 * Uses exact verified data-testid selectors + bidirectional WebViewCompat agShellPort.
 */
(function () {
  try {
    if (window.__agShellInjected) return;
    var HOST = (location.hostname || '').toLowerCase();
    var IS_OUTER = location.protocol === 'https:' && (HOST === 'antigravity.google.com' || HOST.endsWith('.antigravity.google.com'));
    var IS_IFRAME = location.protocol === 'https:' && HOST === 'antigravity.static.usercontent.goog';
    if (!IS_OUTER && !IS_IFRAME) return;
    window.__agShellInjected = true;

    var LOGO_DATA_URI = 'data:image/png;base64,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';
    var VALID_MODES = { plain: 1, newchat: 1, conversation: 1, settings: 1, automations: 1, plugins: 1 };
    var TIME_TOKEN_RE = /^(?:now|just now|yesterday|\d+\s*(?:s|m|h|d|w|mo|y|sec|min|hr|day|wk)s?(?:\s*ago)?)$/i;
    var JUNK_TITLE_RE = /^(?:load(?:ing)? older messages\.{0,3}|loading\.{0,3}|conversation log|automations?|plugins?|remote control|settings?|all computers|all conversations|pinned(?: conversations)?|idle|new chat|show \d+ more)$/i;

    var currentMode = (typeof window.__agShellMode === 'string' && VALID_MODES[window.__agShellMode]) ? window.__agShellMode : 'newchat';
    var userFirstName = '';
    var lastConvSig = '';
    var lastProfileSig = '';
    var lastStateSig = '';
    var lastSwipeLock = false;
    var pendingAction = null; // { type: 'conversation'|'tab'|'settings'|'newchat', id?, title?, tab?, ts }

    function normText(v) {
      return String(v || '').replace(/\s+/g, ' ').trim();
    }

    function visible(el) {
      if (!el || el.nodeType !== 1) return false;
      try {
        var st = window.getComputedStyle(el);
        if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) === 0) return false;
        var r = el.getBoundingClientRect();
        return r && r.width > 0 && r.height > 0;
      } catch (e) { return false; }
    }

    function hasChildAppIframe() {
      return IS_OUTER && !!document.querySelector('iframe[src*="antigravity.static.usercontent.goog"]');
    }

    function isUiOwnerFrame() {
      return IS_IFRAME || !hasChildAppIframe();
    }

    function sendPort(obj) {
      try {
        if (window.agShellPort && typeof window.agShellPort.postMessage === 'function') {
          window.agShellPort.postMessage(JSON.stringify(obj));
          return true;
        }
      } catch (e) {}
      return false;
    }

    function legacyBridge(name) {
      try {
        var b = window.AndroidBridge;
        if (b && typeof b[name] === 'function') {
          var args = Array.prototype.slice.call(arguments, 1);
          return b[name].apply(b, args);
        }
      } catch (e) {}
      return undefined;
    }

    function getComposer() {
      try {
        var sel = '[data-testid="agent-input-box"], .no-focus-agent-input, [role="combobox"][contenteditable="true"]';
        var el = document.querySelector(sel);
        return (el && visible(el)) ? el : null;
      } catch (e) { return null; }
    }

    function isDarkTheme() {
      try {
        var root = document.documentElement;
        if (root.classList.contains('dark') || root.getAttribute('data-theme') === 'dark') return true;
        var bg = window.getComputedStyle(document.body || root).backgroundColor || '';
        var m = bg.match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/i);
        if (m) {
          var lum = 0.2126 * Number(m[1]) + 0.7152 * Number(m[2]) + 0.0722 * Number(m[3]);
          return lum < 128;
        }
        return !!(window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches);
      } catch (e) { return false; }
    }

    function getRouteInfo() {
      var path = location.pathname || '/';
      var search = location.search || '';
      var cid = '';
      var m = path.match(/\/c\/([a-zA-Z0-9_~-]{6,})/);
      if (m) cid = m[1];
      if (!cid && search) {
        try {
          var sp = new URLSearchParams(search);
          var pVal = sp.get('p') || '';
          var pm = pVal.match(/(?:^|\/)c\/([a-zA-Z0-9_~-]{6,})/);
          if (pm) cid = pm[1];
          if (!cid) cid = sp.get('conversationId') || sp.get('cascadeId') || sp.get('conversation_id') || sp.get('cascade_id') || '';
        } catch (e) {}
      }
      var hasConvView = !!document.querySelector('[data-testid="conversation-view"]');
      var hasSettingsSheet = !!(document.querySelector('[data-testid="bottom-sheet"]') &&
        /settings|preferences|permissions|notifications/i.test(normText((document.querySelector('[data-testid="bottom-sheet"]') || {}).innerText || '')));
      var isPlugins = /\/customizations\b|\/plugins\b/i.test(path) ||
        (!!document.querySelector('[data-testid="customizations_search_input"]') || !!document.querySelector('[data-testid="customizations_tab_toggle_button"]'));
      var isAutomations = /\/automations\b|\/sidecars\b/i.test(path);
      var isSettings = hasSettingsSheet || /\/settings\b/i.test(path);
      return {
        path: path,
        conversationId: cid,
        hasConversationView: hasConvView,
        isSettings: isSettings,
        isPlugins: isPlugins,
        isAutomations: isAutomations
      };
    }

    // ---- Welcome overlay (#ag-shell-welcome) --------------------------------
    function greetingText() {
      return userFirstName
        ? ('Hey ' + userFirstName + ', what should we build today?')
        : 'Hey, what should we build today?';
    }

    function ensureWelcome() {
      if (!document.body) return null;
      var el = document.getElementById('ag-shell-welcome');
      if (!el) {
        el = document.createElement('div');
        el.id = 'ag-shell-welcome';
        el.style.cssText = 'position:fixed;top:0;left:0;right:0;bottom:140px;z-index:2147481500;display:none;flex-direction:column;align-items:center;justify-content:center;pointer-events:auto;text-align:center;box-sizing:border-box;padding:24px;background:#FFFFFF;';
        var img = document.createElement('img');
        img.id = 'ag-shell-welcome-logo';
        img.src = LOGO_DATA_URI;
        img.alt = '';
        img.style.cssText = 'width:68px;height:auto;display:block;margin-bottom:14px;';
        var greet = document.createElement('div');
        greet.id = 'ag-shell-greeting';
        greet.style.cssText = 'font-size:22px;line-height:1.35;font-weight:500;';
        el.appendChild(img);
        el.appendChild(greet);
        document.body.appendChild(el);
      }
      var g = document.getElementById('ag-shell-greeting');
      if (g) {
        var txt = greetingText();
        if (g.textContent !== txt) g.textContent = txt;
      }
      return el;
    }

    function applyWelcome() {
      try {
        var existing = document.getElementById('ag-shell-welcome');
        if (!isUiOwnerFrame()) {
          if (existing) existing.style.display = 'none';
          return;
        }
        var route = getRouteInfo();
        if (currentMode !== 'newchat' || route.hasConversationView || route.isPlugins || route.isAutomations || route.isSettings) {
          if (existing) existing.style.display = 'none';
          return;
        }
        var overlay = ensureWelcome();
        if (!overlay) return;
        var dark = isDarkTheme();
        overlay.style.background = dark ? '#131314' : '#FFFFFF';
        overlay.style.color = dark ? '#E3E3E3' : '#1F1F1F';
        var composer = getComposer();
        if (!composer) {
          overlay.style.bottom = '0px';
          overlay.style.display = 'flex';
          return;
        }
        var rect = composer.getBoundingClientRect();
        var top = (rect && isFinite(rect.top) && rect.top > 40) ? rect.top : (window.innerHeight - 130);
        var bottomGap = Math.max(0, window.innerHeight - top + 6);
        overlay.style.bottom = Math.round(bottomGap) + 'px';
        overlay.style.paddingBottom = '12px';
        overlay.style.display = 'flex';
      } catch (e) {}
    }

    // ---- Chrome tagging (surgical, zero damage to iframe or composer) -------
    function tagChrome() {
      try {
        var prev = document.querySelectorAll('[data-ag-shell-hide="1"]');
        for (var i = 0; i < prev.length; i++) prev[i].removeAttribute('data-ag-shell-hide');
        if (currentMode === 'plain') return;

        if (IS_OUTER) {
          // Hide ONLY Google OneBar feedback & account avatar buttons (never hide the app iframe!)
          var outerHide = document.querySelectorAll(
            'button[aria-label*="feedback" i], a[aria-label*="Google Account" i], .boqOnegoogleliteOgbOneGoogleBar, .gb_5'
          );
          for (var o = 0; o < outerHide.length; o++) {
            var oe = outerHide[o];
            if (oe.querySelector && oe.querySelector('iframe')) continue;
            oe.setAttribute('data-ag-shell-hide', '1');
          }
          if (hasChildAppIframe()) return;
        }

        // Inside the Antigravity app iframe or /remote:
        var prevMoved = document.querySelectorAll('[data-ag-moved-to-topbar="1"]');
        for (var pm = 0; pm < prevMoved.length; pm++) prevMoved[pm].removeAttribute('data-ag-moved-to-topbar');

        if (currentMode === 'conversation' || currentMode === 'newchat') {
          var backBtn = document.querySelector('[data-testid="mobile-back-to-home"]');
          if (backBtn) backBtn.setAttribute('data-ag-shell-hide', '1');
          var spacer = document.querySelector('[data-testid="mobile-avatar-spacer"]');
          if (spacer) spacer.setAttribute('data-ag-shell-hide', '1');
          var tbChat = document.querySelector('[data-testid="mobile-title-bar"]');
          if (tbChat) tbChat.setAttribute('data-ag-shell-hide', '1');
          // Move model selector & permissions shield visually to the native top bar.
          var modelBtn = document.querySelector('[data-testid="model-selector-trigger"]');
          if (modelBtn) modelBtn.setAttribute('data-ag-moved-to-topbar', '1');
          var permBtn = findPermissionsButton();
          if (permBtn) permBtn.setAttribute('data-ag-moved-to-topbar', '1');
          applyCustomPlaceholder();
        } else if (currentMode === 'plugins' || currentMode === 'automations') {
          var titleBar = document.querySelector('[data-testid="mobile-title-bar"]');
          if (titleBar) titleBar.setAttribute('data-ag-shell-hide', '1');
          var pBack = document.querySelector('[data-testid="mobile-back-to-home"]');
          if (pBack) pBack.setAttribute('data-ag-shell-hide', '1');
        }
      } catch (e) {}
    }

    function detectConnectingState() {
      try {
        if (currentMode === 'plain') return false;
        var r = getRouteInfo();
        // Mounted app UI (conversation, composer, plugins, automations, settings) must NEVER be
        // hidden as "connecting": /remote/r/<instance>/c/<id> renders directly without an iframe.
        if (r.hasConversationView || r.isPlugins || r.isAutomations || r.isSettings || getComposer()) {
          return false;
        }
        var path = location.pathname || '';
        var txt = normText(document.body ? document.body.innerText : '').slice(0, 400);
        if (/connecting to instance|connecting to your computer|reconnecting/i.test(txt)) {
          return true;
        }
        // Only the bare legacy instance landing page (/r/<id>) needs the pre-mount cover.
        if (IS_OUTER && /^\/r\/[^/]+\/?$/i.test(path) && !hasChildAppIframe()) {
          return true;
        }
        return false;
      } catch (e) { return false; }
    }

    function applyMode() {
      try {
        var root = document.documentElement;
        if (!root) return;
        if (currentMode === 'plain') {
          root.removeAttribute('data-ag-shell');
          root.removeAttribute('data-ag-tab');
          root.removeAttribute('data-ag-connecting');
        } else {
          root.setAttribute('data-ag-shell', '1');
          root.setAttribute('data-ag-tab', currentMode);
          if (detectConnectingState()) {
            root.setAttribute('data-ag-connecting', '1');
          } else {
            root.removeAttribute('data-ag-connecting');
          }
        }
        tagChrome();
        applyWelcome();
      } catch (e) {}
    }

    function setMode(mode) {
      var next = (typeof mode === 'string' && VALID_MODES[mode.trim().toLowerCase()]) ? mode.trim().toLowerCase() : 'plain';
      currentMode = next;
      window.__agShellMode = next;
      lastStateSig = '';
      applyMode();
      reportShellState();
      return true;
    }

    function setUser(info) {
      try {
        var obj = typeof info === 'string' ? JSON.parse(info) : info;
        var raw = obj && obj.name ? normText(obj.name) : '';
        if (raw && !/^google account$/i.test(raw)) {
          userFirstName = raw.split(/\s+/)[0] || '';
        }
        applyWelcome();
      } catch (e) {}
    }

    // ---- Exact Conversations Scraper ----------------------------------------
    function readActiveComputerName() {
      try {
        var el = document.querySelector('[data-testid="instance-selector-trigger"]');
        if (!el) return '';
        var txt = normText(el.innerText || el.textContent || el.getAttribute('aria-label') || '');
        if (!txt || /^all\s+c/i.test(txt) || /^select/i.test(txt)) return '';
        return txt.slice(0, 80);
      } catch (e) { return ''; }
    }

    function parseRowText(row) {
      var raw = '';
      try { raw = row.innerText || ''; } catch (e) {}
      var lines = String(raw).split(/\r?\n/).map(normText).filter(Boolean);
      // Fallback for display:none / detached rows where innerText collapses newlines: walk leaf text nodes.
      if (lines.length <= 1 && row && row.querySelectorAll) {
        var leafLines = [];
        try {
          var walker = document.createTreeWalker(row, NodeFilter.SHOW_TEXT, null, false);
          var node;
          while ((node = walker.nextNode())) {
            var p = node.parentElement;
            if (p && p.closest && p.closest('button, [data-testid="conversation-kebab"]')) continue;
            var t = normText(node.nodeValue);
            if (t && leafLines.indexOf(t) === -1) leafLines.push(t);
          }
        } catch (e) {}
        if (leafLines.length > lines.length) lines = leafLines;
      }
      var timeText = '';
      var kept = [];
      for (var i = 0; i < lines.length; i++) {
        if (!timeText && TIME_TOKEN_RE.test(lines[i])) {
          timeText = lines[i];
        } else {
          kept.push(lines[i]);
        }
      }
      var title = kept.length ? kept[0] : '';
      var preview = kept.length > 1 ? kept[1] : '';
      if (!preview) {
        var sub = normText(row.getAttribute && row.getAttribute('data-subtext'));
        if (sub) preview = sub;
      }
      if (!preview) {
        preview = readActiveComputerName();
      }
      return { title: title.slice(0, 200), preview: preview.slice(0, 200), timeText: timeText.slice(0, 32) };
    }

    var expandedMoreOnce = false;
    var mergedById = {};
    var mergedOrder = [];
    var virtualScrollPos = 0;
    var virtualHarvestRunning = false;
    var initialHarvestDone = false;

    function findSidebarScroller(sidebarRoot) {
      if (!sidebarRoot) return null;
      var cur = sidebarRoot;
      for (var d = 0; d < 8 && cur && cur !== document.body; d++) {
        try {
          var cs = window.getComputedStyle(cur);
          if ((cs.overflowY === 'auto' || cs.overflowY === 'scroll') && cur.scrollHeight > cur.clientHeight + 8) {
            return cur;
          }
        } catch (e) {}
        cur = cur.parentElement;
      }
      if (sidebarRoot.scrollHeight > sidebarRoot.clientHeight + 8) return sidebarRoot;
      return sidebarRoot.parentElement || sidebarRoot;
    }

    function expandSidebarMoreButtons(maxClicks) {
      var sidebarRoot = document.querySelector('[data-testid="conversation-list-sidebar"]');
      if (!sidebarRoot) return 0;
      var clicked = 0;
      var limit = maxClicks || 3;
      try {
        var btns = sidebarRoot.querySelectorAll('button, [role="button"]');
        for (var b = 0; b < btns.length && clicked < limit; b++) {
          var btn = btns[b];
          if (btn.closest && btn.closest('[data-testid="conversation-row-sidebar"]')) continue;
          var bt = normText(btn.innerText || btn.textContent || btn.getAttribute('aria-label') || '');
          var isShowMore = /^(?:show\s+\d+\s+more|show\s+more|load\s+more|see\s+all|view\s+all)$/i.test(bt);
          var isCollapsedSection = btn.getAttribute('aria-expanded') === 'false' &&
            /^(?:idle|recent|all\s+conversations|pinned|today|yesterday|previous|older)/i.test(bt);
          if (isShowMore || isCollapsedSection) {
            try { btn.click(); clicked++; } catch (e) {}
          }
        }
      } catch (e) {}
      return clicked;
    }

    function harvestSidebarSteps(steps, startFromTop, onDone) {
      var sidebarRoot = document.querySelector('[data-testid="conversation-list-sidebar"]');
      var scroller = findSidebarScroller(sidebarRoot);
      if (!sidebarRoot || !scroller) {
        if (onDone) onDone(false);
        return;
      }
      if (virtualHarvestRunning) {
        if (onDone) onDone(false);
        return;
      }
      virtualHarvestRunning = true;
      if (startFromTop) virtualScrollPos = 0;
      var remaining = steps || 3;
      var stepSize = Math.max(420, Math.round((scroller.clientHeight || 600) * 0.72));

      function tick() {
        try {
          if (!document.querySelector('[data-testid="conversation-list-sidebar"]')) {
            virtualHarvestRunning = false;
            if (onDone) onDone(false);
            return;
          }
          expandSidebarMoreButtons(2);
          collectVisibleConversations();
          if (remaining <= 0 || virtualScrollPos >= scroller.scrollHeight) {
            virtualHarvestRunning = false;
            flushConversations(false);
            if (onDone) onDone(true);
            return;
          }
          remaining--;
          virtualScrollPos = Math.min(scroller.scrollHeight, virtualScrollPos + stepSize);
          scroller.scrollTop = virtualScrollPos;
          scroller.dispatchEvent(new Event('scroll', { bubbles: true }));
          setTimeout(tick, 130);
        } catch (e) {
          virtualHarvestRunning = false;
          if (onDone) onDone(false);
        }
      }
      tick();
    }

    function detectRowUnread(row) {
      try {
        if (!row) return false;
        if (row.getAttribute('data-unread') === 'true' || row.getAttribute('data-has-unread') === 'true') return true;
        if (row.querySelector('[data-testid*="unread"], [aria-label*="unread" i], [title*="unread" i]')) return true;
        var dots = row.querySelectorAll('span, div');
        for (var i = 0; i < dots.length; i++) {
          var d = dots[i];
          if (d.childElementCount > 0 || (d.textContent && d.textContent.trim().length > 0)) continue;
          var r = d.getBoundingClientRect();
          if (r.width >= 4 && r.width <= 12 && r.height >= 4 && r.height <= 12 && Math.abs(r.width - r.height) <= 2) {
            var bg = window.getComputedStyle(d).backgroundColor || '';
            var m = bg.match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/);
            if (m) {
              var red = parseInt(m[1], 10), grn = parseInt(m[2], 10), blu = parseInt(m[3], 10);
              if (blu > 140 && blu > red + 40 && blu >= grn) return true;
            }
          }
        }
      } catch (e) {}
      return false;
    }

    function collectVisibleConversations() {
      var rows = document.querySelectorAll('[data-testid="conversation-row-sidebar"]');
      var items = [];
      var seen = {};
      for (var i = 0; i < rows.length && items.length < 1000; i++) {
        var row = rows[i];
        var id = normText(row.getAttribute('data-cascade-id'));
        var a = row.querySelector('a[href*="/c/"]');
        var href = a ? (a.getAttribute('href') || '') : '';
        if (!id && href) {
          var hm = href.match(/\/c\/([a-zA-Z0-9_~-]{6,})/);
          if (hm) id = hm[1];
        }
        if (!id || seen[id]) continue;
        seen[id] = 1;
        var parsed = parseRowText(row);
        if (!parsed.title || JUNK_TITLE_RE.test(parsed.title)) continue;
        var pinned = row.getAttribute('data-pinned') === 'true';
        var unread = detectRowUnread(row);
        var url = '';
        if (href) {
          try { url = new URL(href, location.href).href; } catch (e) { url = href; }
        }
        items.push({
          id: id,
          title: parsed.title,
          preview: parsed.preview,
          url: url,
          pinned: pinned,
          unread: unread,
          updatedAt: 0,
          timeText: parsed.timeText
        });
      }
      if (!items.length && IS_OUTER && !hasChildAppIframe()) {
        var lobbyLinks = document.querySelectorAll('a[href*="/c/"], a[href*="?p=c"]');
        for (var j = 0; j < lobbyLinks.length && items.length < 1000; j++) {
          var el = lobbyLinks[j];
          if (el.closest && el.closest('#ag-shell-welcome')) continue;
          var lh = el.getAttribute('href') || '';
          var lm = lh.match(/\/c\/([a-zA-Z0-9_~-]{6,})/) || lh.match(/p=c(?:%2F|\/)([a-zA-Z0-9_~-]{6,})/i);
          var lid = lm ? lm[1] : '';
          if (!lid || seen[lid]) continue;
          seen[lid] = 1;
          var lp = parseRowText(el);
          if (!lp.title || JUNK_TITLE_RE.test(lp.title)) continue;
          var lurl = '';
          try { lurl = new URL(lh, location.href).href; } catch (e) { lurl = lh; }
          items.push({ id: lid, title: lp.title, preview: lp.preview, url: lurl, pinned: false, updatedAt: 0, timeText: lp.timeText });
        }
      }
      for (var k = 0; k < items.length; k++) {
        var it = items[k];
        if (!mergedById[it.id]) mergedOrder.push(it.id);
        mergedById[it.id] = it;
      }
      return items.length;
    }

    function flushConversations(force) {
      var out = [];
      for (var m = 0; m < mergedOrder.length && out.length < 1000; m++) {
        var entry = mergedById[mergedOrder[m]];
        if (entry) out.push(entry);
      }
      if (!out.length) return;
      // Stable sort: pinned first, preserving exact top-to-bottom PC order within pinned & unpinned groups.
      out.sort(function (a, b) {
        if (a.pinned !== b.pinned) return a.pinned ? -1 : 1;
        return 0;
      });
      var json = JSON.stringify(out);
      if (!force && json === lastConvSig) return;
      lastConvSig = json;
      if (!sendPort({ type: 'conversations', data: json })) {
        legacyBridge('syncConversations', json);
      }
    }

    function syncConversations(forceFlush) {
      try {
        if (!isUiOwnerFrame() || !document.body) return;
        var count = collectVisibleConversations();
        if (!count) return;
        flushConversations(!!forceFlush);
        // On first sidebar mount, automatically walk down 4 viewport pages so both pinned AND
        // unpinned chats populate immediately (making the native list scrollable for infinite scroll).
        if (!initialHarvestDone && document.querySelector('[data-testid="conversation-list-sidebar"]')) {
          initialHarvestDone = true;
          setTimeout(function () {
            harvestSidebarSteps(4, true, null);
          }, 220);
        }
      } catch (e) {}
    }

    function loadMoreConversations(retried) {
      try {
        var sidebarRoot = document.querySelector('[data-testid="conversation-list-sidebar"]');
        if (!sidebarRoot) {
          if (!retried && clickBackToHome()) {
            setTimeout(function () { loadMoreConversations(true); }, 450);
          }
          return false;
        }
        harvestSidebarSteps(4, false, null);
        return true;
      } catch (e) { return false; }
    }

    function scrollToFindRow(id, cb) {
      var immediate = findRowById(id);
      if (immediate) { cb(immediate); return; }
      var sidebarRoot = document.querySelector('[data-testid="conversation-list-sidebar"]');
      var scroller = findSidebarScroller(sidebarRoot);
      if (!sidebarRoot || !scroller) { cb(null); return; }
      var stepSize = Math.max(400, Math.round((scroller.clientHeight || 600) * 0.7));
      var pos = 0;
      var maxSteps = 20;
      function scan() {
        var found = findRowById(id);
        if (found) { cb(found); return; }
        if (maxSteps <= 0 || pos > scroller.scrollHeight + stepSize) { cb(null); return; }
        maxSteps--;
        scroller.scrollTop = pos;
        scroller.dispatchEvent(new Event('scroll', { bubbles: true }));
        pos += stepSize;
        setTimeout(scan, 90);
      }
      scan();
    }

    function findRowById(id) {
      if (!id) return null;
      var row = document.querySelector('[data-testid="conversation-row-sidebar"][data-cascade-id="' + id + '"]');
      if (row) return row;
      var shortId = id.indexOf('~') !== -1 ? id.split('~').pop() : id;
      var rows = document.querySelectorAll('[data-testid="conversation-row-sidebar"]');
      for (var i = 0; i < rows.length; i++) {
        var cid = normText(rows[i].getAttribute('data-cascade-id'));
        if (cid === id || (shortId && cid.indexOf(shortId) !== -1)) return rows[i];
        var a = rows[i].querySelector('a[href*="/c/"]');
        if (a && shortId && (a.getAttribute('href') || '').indexOf(shortId) !== -1) return rows[i];
      }
      return null;
    }

    function findMenuItemByRegex(re) {
      var containers = document.querySelectorAll('[role="menu"], [data-radix-popper-content-wrapper], [role="listbox"], [data-testid*="menu"]');
      for (var c = 0; c < containers.length; c++) {
        var items = containers[c].querySelectorAll('[role="menuitem"], button, [tabindex], li');
        for (var i = 0; i < items.length; i++) {
          var el = items[i];
          var txt = normText(el.innerText || el.textContent || el.getAttribute('aria-label') || '');
          if (txt && re.test(txt)) return el;
        }
      }
      var globalItems = document.querySelectorAll('[role="menuitem"]');
      for (var g = 0; g < globalItems.length; g++) {
        var gt = normText(globalItems[g].innerText || globalItems[g].textContent || '');
        if (gt && re.test(gt)) return globalItems[g];
      }
      return null;
    }

    function setReactInputValue(input, val) {
      try {
        var proto = input.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
        var setter = Object.getOwnPropertyDescriptor(proto, 'value');
        if (setter && setter.set) setter.set.call(input, val);
        else input.value = val;
        input.dispatchEvent(new Event('input', { bubbles: true }));
        input.dispatchEvent(new Event('change', { bubbles: true }));
      } catch (e) {}
    }

    function removeCachedConversation(id) {
      if (!id) return;
      delete mergedById[id];
      mergedOrder = mergedOrder.filter(function (x) { return x !== id; });
      lastConvSig = '';
    }

    function runConversationAction(payload, retried) {
      try {
        var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
        var id = normText(data.id);
        var action = normText(data.action).toLowerCase();
        var newTitle = typeof data.newTitle === 'string' ? data.newTitle.trim() : '';
        if (!id || !action) return false;

        var row = findRowById(id);
        if (!row) {
          if (!document.querySelector('[data-testid="conversation-list-sidebar"]')) {
            if (!retried && clickBackToHome()) {
              setTimeout(function () { runConversationAction(data, true); }, 450);
            }
            return false;
          }
          if (!retried) {
            scrollToFindRow(id, function (found) {
              if (found) runConversationAction(data, true);
            });
          }
          return false;
        }
        try { row.scrollIntoView({ block: 'center' }); } catch (e) {}

        // Fast path for direct pin / archive buttons if present on the row.
        if (action === 'pin' || action === 'unpin') {
          var pinBtn = row.querySelector('[data-testid="conversation-pin-button"]');
          if (pinBtn) {
            try { pinBtn.click(); } catch (e) {}
            setTimeout(function () { lastConvSig = ''; syncConversations(true); }, 350);
            return true;
          }
        }
        if (action === 'archive') {
          var archBtn = row.querySelector('[data-testid="conversation-archive-button"]');
          if (archBtn) {
            try { archBtn.click(); } catch (e) {}
            removeCachedConversation(id);
            setTimeout(function () { syncConversations(true); }, 350);
            return true;
          }
        }

        // Open row kebab menu (or fallback contextmenu).
        var kebab = row.querySelector('[data-testid="conversation-kebab"], button[aria-label*="More" i], button[aria-haspopup="menu"]');
        if (kebab) {
          try { kebab.click(); } catch (e) {}
        } else {
          try { row.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true })); } catch (e) {}
        }

        var regexMap = {
          rename: /^rename$/i,
          pin: /^(?:pin|pin conversation|unpin|unpin conversation)$/i,
          unpin: /^(?:unpin|unpin conversation|pin|pin conversation)$/i,
          mark_unread: /mark.*unread|^unread$/i,
          fork: /^fork/i,
          archive: /^archive/i,
          'delete': /^delete/i
        };
        var targetRe = regexMap[action];
        if (!targetRe) return false;

        setTimeout(function () {
          var item = findMenuItemByRegex(targetRe);
          if (!item) {
            try { document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', keyCode: 27, bubbles: true })); } catch (e) {}
            return;
          }
          try { item.click(); } catch (e) {}

          if (action === 'rename' && newTitle) {
            setTimeout(function () {
              var input = row.querySelector('input[type="text"], input:not([type]), textarea') ||
                document.querySelector('[role="dialog"] input, [role="alertdialog"] input, input:focus');
              if (input) {
                input.focus();
                setReactInputValue(input, newTitle);
                setTimeout(function () {
                  try {
                    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                    input.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                  } catch (e) {}
                  var dlg = input.closest && input.closest('[role="dialog"], [role="alertdialog"], form');
                  if (dlg) {
                    var saveBtn = Array.prototype.find.call(dlg.querySelectorAll('button'), function (b) {
                      return /^(?:save|rename|confirm|ok)$/i.test(normText(b.innerText || b.textContent || ''));
                    });
                    if (saveBtn) try { saveBtn.click(); } catch (e) {}
                  }
                  setTimeout(function () { lastConvSig = ''; syncConversations(true); }, 450);
                }, 80);
              }
            }, 180);
          } else if (action === 'delete') {
            setTimeout(function () {
              var dialogs = document.querySelectorAll('[role="dialog"], [role="alertdialog"]');
              for (var d = 0; d < dialogs.length; d++) {
                var btns = dialogs[d].querySelectorAll('button');
                for (var b = 0; b < btns.length; b++) {
                  var t = normText(btns[b].innerText || btns[b].textContent || '');
                  if (/^(?:delete|confirm|remove|yes)$/i.test(t)) {
                    try { btns[b].click(); } catch (e) {}
                    break;
                  }
                }
              }
              removeCachedConversation(id);
              setTimeout(function () { syncConversations(true); }, 450);
            }, 180);
          } else if (action === 'archive') {
            removeCachedConversation(id);
            setTimeout(function () { syncConversations(true); }, 400);
          } else {
            setTimeout(function () { lastConvSig = ''; syncConversations(true); }, 400);
          }
        }, 140);
        return true;
      } catch (e) { return false; }
    }

    // ---- Profile Scraper (Outer Google OneBar) ------------------------------
    function syncProfile() {
      try {
        if (!IS_OUTER || !document.body) return;
        var acc = document.querySelector('a[aria-label*="Google Account" i]');
        var aria = acc ? String(acc.getAttribute('aria-label') || '') : '';
        var gbText = '';
        var gb = document.querySelector('.gb_5');
        if (gb) gbText = normText(gb.innerText || gb.textContent || '');
        var combined = aria + ' ' + gbText;
        var emailMatch = combined.match(/[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/i);
        var email = emailMatch ? emailMatch[0] : '';
        var name = '';
        if (aria) {
          var nm = aria.replace(/^Google Account:\s*/i, '').split(/[\r\n(]/)[0];
          name = normText(nm);
        }
        if (!name && email) name = email.split('@')[0];
        var plan = '';
        var pm = combined.match(/\b(Ultra|Pro|Plus|Enterprise|Team|Free)\b/i);
        if (pm) plan = pm[1].charAt(0).toUpperCase() + pm[1].slice(1).toLowerCase();
        var avatarUrl = '';
        var img = document.querySelector('img[src*="googleusercontent"]');
        if (img && img.src) {
          avatarUrl = img.src.replace(/=s\d+-c\b/i, '=s96-c');
        }
        if (!name && !email && !avatarUrl) return;
        if (name) {
          var fn = name.split(/\s+/)[0] || '';
          if (fn && fn !== userFirstName) userFirstName = fn;
        }
        var payload = JSON.stringify({ name: name, email: email, plan: plan, avatarUrl: avatarUrl, signedOut: false });
        if (payload === lastProfileSig) return;
        lastProfileSig = payload;
        if (!sendPort({ type: 'profile', data: payload })) {
          legacyBridge('syncProfile', payload);
        }
      } catch (e) {}
    }

    // ---- Exact Settings Sheet Row Injection (TrustedHTML-safe SVG DOM) ------
    function createSvgIcon(paths) {
      var ns = 'http://www.w3.org/2000/svg';
      var svg = document.createElementNS(ns, 'svg');
      svg.setAttribute('viewBox', '0 0 24 24');
      svg.setAttribute('width', '20');
      svg.setAttribute('height', '20');
      svg.setAttribute('fill', 'none');
      svg.setAttribute('stroke', 'currentColor');
      svg.setAttribute('stroke-width', '2');
      svg.setAttribute('stroke-linecap', 'round');
      svg.setAttribute('stroke-linejoin', 'round');
      for (var i = 0; i < paths.length; i++) {
        var p = document.createElementNS(ns, 'path');
        p.setAttribute('d', paths[i]);
        svg.appendChild(p);
      }
      return svg;
    }

    var LINK_PATHS = [
      'M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71',
      'M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71'
    ];
    var BELL_PATHS = [
      'M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9',
      'M13.73 21a2 2 0 0 1-3.46 0'
    ];

    function isSettingsRootSheet(sheet) {
      if (!sheet) return false;
      var txt = normText(sheet.innerText || '');
      return /preferences/i.test(txt) && (/general/i.test(txt) || /appearance/i.test(txt)) &&
        (/give feedback/i.test(txt) || /environments/i.test(txt) || /permissions/i.test(txt));
    }

    function findSettingsSubpageBackButton(sheet) {
      if (!sheet || isSettingsRootSheet(sheet)) return null;
      var direct = sheet.querySelector('button[aria-label*="Back" i], button[title*="Back" i], [data-testid*="back"]');
      if (direct && visible(direct)) return direct;
      var btns = sheet.querySelectorAll('button, [role="button"]');
      var sRect = sheet.getBoundingClientRect();
      for (var i = 0; i < btns.length; i++) {
        var b = btns[i];
        if (!visible(b) || b.getAttribute('data-ag-shell-injected') === '1') continue;
        var r = b.getBoundingClientRect();
        if (r.width > 16 && r.width <= 96 && r.height > 16 && r.height <= 72 &&
            (r.top - sRect.top) < 120 && (r.left - sRect.left) < 120 && b.querySelector('svg')) {
          return b;
        }
      }
      return null;
    }

    function injectSettingsRows() {
      try {
        if (!isUiOwnerFrame()) return false;
        var sheet = document.querySelector('[data-testid="bottom-sheet"]');
        if (!sheet || !visible(sheet)) return false;
        if (!isSettingsRootSheet(sheet)) return false;
        if (sheet.querySelector('[data-ag-shell-injected="1"]')) return true;

        var dark = isDarkTheme();
        // Hide bottom account footer row inside official Settings sheet (Image 2 -> Image 3).
        try {
          var acctCandidates = sheet.querySelectorAll('a, button, div');
          for (var ai = 0; ai < acctCandidates.length; ai++) {
            var ac = acctCandidates[ai];
            if (ac.getAttribute('data-ag-shell-injected') === '1') continue;
            var at = normText(ac.innerText || '');
            if (at.length > 0 && at.length < 140 && /@[a-z0-9.-]+\.[a-z]{2,}/i.test(at)) {
              var acRect = ac.getBoundingClientRect();
              if (acRect && acRect.height > 28 && acRect.height < 130 && acRect.top > window.innerHeight * 0.55) {
                ac.setAttribute('data-ag-shell-hide', '1');
              }
            }
          }
        } catch (e) {}

        var wrap = document.createElement('div');
        wrap.setAttribute('data-ag-shell-injected', '1');
        wrap.style.cssText = 'padding:12px 20px 32px;border-top:1px solid ' + (dark ? 'rgba(255,255,255,0.12)' : 'rgba(0,0,0,0.08)') + ';margin-top:8px;';

        var hdr = document.createElement('div');
        hdr.textContent = 'App';
        hdr.style.cssText = 'font-size:13px;font-weight:500;color:' + (dark ? '#9AA0A6' : '#5F6368') + ';margin-bottom:8px;';
        wrap.appendChild(hdr);

        function makeRow(key, label, svgPaths, msgType, legacyFn) {
          var btn = document.createElement('button');
          btn.type = 'button';
          btn.setAttribute('data-ag-shell-injected', '1');
          btn.setAttribute('data-ag-row', key);
          btn.style.cssText = 'display:flex;align-items:center;justify-content:space-between;width:100%;padding:14px 0;background:transparent;border:0;color:inherit;font-size:16px;font-family:inherit;cursor:pointer;text-align:left;';
          var left = document.createElement('span');
          left.style.cssText = 'display:inline-flex;align-items:center;gap:12px;';
          left.appendChild(createSvgIcon(svgPaths));
          var span = document.createElement('span');
          span.textContent = label;
          left.appendChild(span);
          var chev = document.createElement('span');
          chev.textContent = '\u203A';
          chev.style.cssText = 'font-size:20px;opacity:0.6;';
          btn.appendChild(left);
          btn.appendChild(chev);
          btn.addEventListener('click', function (ev) {
            ev.preventDefault();
            ev.stopPropagation();
            if (!sendPort({ type: msgType })) legacyBridge(legacyFn);
          }, true);
          return btn;
        }

        wrap.appendChild(makeRow('connection', 'Connection', LINK_PATHS, 'openConnectionSettings', 'openConnectionSettings'));
        wrap.appendChild(makeRow('notifications', 'Notifications', BELL_PATHS, 'openNotificationSettings', 'openNotificationSettings'));

        // Append Connection & Notifications at the BOTTOM of the Settings list.
        var scrollHost = sheet.querySelector('[class*="overflow-y-auto"], [class*="scroll"]') || sheet;
        scrollHost.appendChild(wrap);
        return true;
      } catch (e) { return false; }
    }

    function clickSettingsSectionRow(sheet, sectionName) {
      if (!sheet || !sectionName) return false;
      var target = normText(sectionName).toLowerCase();
      var candidates = sheet.querySelectorAll('button, a, [role="button"], [role="menuitem"], li, div');
      var best = null;
      for (var i = 0; i < candidates.length; i++) {
        var el = candidates[i];
        if (!visible(el) || el.getAttribute('data-ag-shell-injected') === '1') continue;
        var t = normText(el.innerText || el.textContent || '');
        if (!t || t.length > 60) continue;
        var low = t.toLowerCase();
        if (low === target) {
          best = el;
          break;
        }
        if (!best && (low.indexOf(target) === 0 || target.indexOf(low) === 0)) {
          best = el;
        }
      }
      if (best) {
        try { best.click(); return true; } catch (e) {}
      }
      return false;
    }

    function openSettingsSection(sectionName, attempt) {
      try {
        var tries = attempt || 0;
        var sheet = document.querySelector('[data-testid="bottom-sheet"]');
        if (!sheet || !visible(sheet)) {
          if (tries === 0) {
            openSettings();
          }
          if (tries < 6) {
            setTimeout(function () { openSettingsSection(sectionName, tries + 1); }, 260);
          }
          return false;
        }
        if (!isSettingsRootSheet(sheet)) {
          var subBack = findSettingsSubpageBackButton(sheet);
          if (subBack && tries < 6) {
            try { subBack.click(); } catch (e) {}
            setTimeout(function () { openSettingsSection(sectionName, tries + 1); }, 240);
            return false;
          }
        }
        if (clickSettingsSectionRow(sheet, sectionName)) {
          sendPort({ type: 'actionResult', action: 'openSettingsSection', ok: true });
          return true;
        }
        if (tries < 5) {
          setTimeout(function () { openSettingsSection(sectionName, tries + 1); }, 240);
        } else {
          sendPort({ type: 'actionResult', action: 'openSettingsSection', ok: false });
        }
        return false;
      } catch (e) { return false; }
    }

    function settingsBack() {
      try {
        var sheet = document.querySelector('[data-testid="bottom-sheet"]');
        if (sheet && visible(sheet)) {
          var backBtn = findSettingsSubpageBackButton(sheet);
          if (backBtn) {
            try { backBtn.click(); } catch (e) {}
            setTimeout(injectSettingsRows, 180);
            setTimeout(injectSettingsRows, 450);
            sendPort({ type: 'actionResult', action: 'settingsBack', ok: true });
            return true;
          }
        }
        sendPort({ type: 'actionResult', action: 'settingsBack', ok: false });
        return false;
      } catch (e) {
        sendPort({ type: 'actionResult', action: 'settingsBack', ok: false });
        return false;
      }
    }

    // ---- Navigation Actions (Exact data-testid + Back-to-home Chaining) -----
    function closeSettingsSheet() {
      try {
        var closed = false;
        var sheet = document.querySelector('[data-testid="bottom-sheet"]');
        if (sheet && visible(sheet)) {
          var subBack = findSettingsSubpageBackButton(sheet);
          if (subBack) {
            try { subBack.click(); } catch (e) {}
          }
        }
        var backdrop = document.querySelector('[data-testid="bottom-sheet-backdrop"]');
        if (backdrop) {
          try { backdrop.click(); closed = true; } catch (e) {}
        }
        if (document.querySelector('[data-testid="bottom-sheet"]')) {
          try {
            document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true }));
            closed = true;
          } catch (e) {}
        }
        return closed;
      } catch (e) { return false; }
    }

    function clickBackToHome() {
      // Do NOT check visible(back): tagChrome() hides mobile-title-bar (which contains
      // mobile-back-to-home) via display:none, yet React's click handler still fires cleanly!
      var back = document.querySelector('[data-testid="mobile-back-to-home"]');
      if (back) {
        try { back.click(); return true; } catch (e) {}
      }
      return false;
    }

    function clickConversationRow(id, title) {
      if (id) {
        var row = document.querySelector('[data-testid="conversation-row-sidebar"][data-cascade-id="' + id + '"]');
        if (row) {
          var a = row.querySelector('a[href]') || row;
          try { a.click(); return true; } catch (e) {}
        }
        var link = document.querySelector('a[href*="/c/' + id + '"]');
        if (link) {
          try { link.click(); return true; } catch (e) {}
        }
      }
      if (title) {
        var target = normText(title).toLowerCase();
        var rows = document.querySelectorAll('[data-testid="conversation-row-sidebar"]');
        for (var i = 0; i < rows.length; i++) {
          var p = parseRowText(rows[i]);
          if (p.title.toLowerCase() === target) {
            var ra = rows[i].querySelector('a[href]') || rows[i];
            try { ra.click(); return true; } catch (e) {}
          }
        }
      }
      return false;
    }

    function resolveDirectConversationUrl(data, id) {
      try {
        var raw = normText((data && data.url) || '');
        var cid = normText(id || (data && data.id) || '');
        if (!raw && /^rc~[A-Za-z0-9._-]+~[A-Za-z0-9._-]+$/.test(cid)) {
          raw = '/remote/c/' + cid;
        }
        if (!raw) return '';
        var u = new URL(raw, location.href);
        if (!/(^|\.)antigravity\.google\.com$/i.test(u.hostname) && u.hostname !== location.hostname) return '';
        if (!/^\/(?:remote\/)?(?:c|r)\//i.test(u.pathname || '')) return '';
        return u.href;
      } catch (e) {}
      return '';
    }

    function openConversation(payload) {
      try {
        closeSettingsSheet();
        var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
        var id = normText(data.id || data.conversationId || data.cascadeId);
        var title = normText(data.title);
        var directUrl = resolveDirectConversationUrl(data, id);
        var route = getRouteInfo();
        var shortId = id.indexOf('~') !== -1 ? id.split('~').pop() : id;
        if (route.hasConversationView && shortId && (route.conversationId === id || route.conversationId === shortId || route.conversationId.endsWith(shortId) || location.href.indexOf(shortId) !== -1)) {
          pendingAction = null;
          sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
          return true;
        }
        if (clickConversationRow(id, title)) {
          pendingAction = null;
          sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
          return true;
        }
        if (document.querySelector('[data-testid="conversation-list-sidebar"]')) {
          scrollToFindRow(id, function (found) {
            if (found) {
              var a = found.querySelector('a[href]') || found;
              try { a.click(); } catch (e) {}
              pendingAction = null;
              sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
            } else if (directUrl) {
              pendingAction = null;
              location.href = directUrl;
              sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
            } else {
              sendPort({ type: 'actionResult', action: 'openConversation', ok: false });
            }
          });
          return true;
        }
        // Inside another conversation or Plugins: go home first, then click the row!
        pendingAction = { type: 'conversation', id: id, title: title, url: directUrl, ts: Date.now() };
        if (clickBackToHome()) {
          setTimeout(flushPendingAction, 200);
          setTimeout(flushPendingAction, 600);
          setTimeout(flushPendingAction, 1200);
          return true;
        }
        if (directUrl) {
          pendingAction = null;
          location.href = directUrl;
          sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
          return true;
        }
        sendPort({ type: 'actionResult', action: 'openConversation', ok: false });
        return false;
      } catch (e) { return false; }
    }

    function openNewChat() {
      try {
        closeSettingsSheet();
        pendingAction = null;
        var route = getRouteInfo();
        if (route.hasConversationView || route.isPlugins || route.isAutomations || route.isSettings) {
          if (clickBackToHome()) {
            setTimeout(applyMode, 200);
            setTimeout(applyMode, 600);
            return true;
          }
        }
        applyMode();
        return true;
      } catch (e) { return false; }
    }

    function clickPluginsDirect() {
      var btn = document.querySelector('[data-testid="plugins-button"], a[href*="/customizations"]');
      if (btn) {
        try { btn.click(); return true; } catch (e) {}
      }
      var all = document.querySelectorAll('a, button, [role="button"], [role="link"]');
      for (var i = 0; i < all.length; i++) {
        if (all[i].closest && all[i].closest('#ag-shell-welcome')) continue;
        if (/^plugins?$/i.test(normText(all[i].innerText || all[i].textContent))) {
          try { all[i].click(); return true; } catch (e) {}
        }
      }
      return false;
    }

    function clickAutomationsDirect() {
      var btn = document.querySelector('[data-testid="automations-button"], a[href*="/automations"]');
      if (btn) {
        try { btn.click(); return true; } catch (e) {}
      }
      var all = document.querySelectorAll('a, button, [role="button"], [role="link"], [role="menuitem"]');
      for (var i = 0; i < all.length; i++) {
        if (all[i].closest && all[i].closest('#ag-shell-welcome')) continue;
        if (/^automations?$/i.test(normText(all[i].innerText || all[i].textContent))) {
          try { all[i].click(); return true; } catch (e) {}
        }
      }
      return false;
    }

    function openTab(tab) {
      try {
        closeSettingsSheet();
        var name = normText(tab).toLowerCase();
        var route = getRouteInfo();
        if (name === 'plugins') {
          if (route.isPlugins) { pendingAction = null; sendPort({ type: 'actionResult', action: 'openTab:plugins', ok: true }); return true; }
          if (clickPluginsDirect()) { pendingAction = null; sendPort({ type: 'actionResult', action: 'openTab:plugins', ok: true }); return true; }
          pendingAction = { type: 'tab', tab: 'plugins', ts: Date.now() };
          if (clickBackToHome()) {
            setTimeout(flushPendingAction, 200);
            setTimeout(flushPendingAction, 600);
            setTimeout(flushPendingAction, 1200);
            return true;
          }
          sendPort({ type: 'actionResult', action: 'openTab:plugins', ok: false });
          return false;
        }
        if (name === 'automations') {
          if (route.isAutomations) { pendingAction = null; sendPort({ type: 'actionResult', action: 'openTab:automations', ok: true }); return true; }
          if (clickAutomationsDirect()) { pendingAction = null; sendPort({ type: 'actionResult', action: 'openTab:automations', ok: true }); return true; }
          pendingAction = { type: 'tab', tab: 'automations', ts: Date.now() };
          if (clickBackToHome()) {
            setTimeout(flushPendingAction, 250);
            setTimeout(flushPendingAction, 700);
          }
          // Notify native if automations isn't present in this PC iframe so native can switch to All Computers lobby if needed.
          setTimeout(function () {
            if (pendingAction && pendingAction.type === 'tab' && pendingAction.tab === 'automations') {
              if (!clickAutomationsDirect()) {
                sendPort({ type: 'actionResult', action: 'openTab:automations', ok: false });
              }
            }
          }, 900);
          return false;
        }
        return false;
      } catch (e) { return false; }
    }

    function openSettings() {
      try {
        var existingSheet = document.querySelector('[data-testid="bottom-sheet"]');
        if (existingSheet && visible(existingSheet)) {
          var subBack = findSettingsSubpageBackButton(existingSheet);
          if (subBack) {
            try { subBack.click(); } catch (e) {}
            setTimeout(injectSettingsRows, 180);
            setTimeout(injectSettingsRows, 450);
          } else {
            injectSettingsRows();
          }
          pendingAction = null;
          sendPort({ type: 'actionResult', action: 'openSettings', ok: true });
          return true;
        }
        var btn = document.querySelector('[data-testid="mobile-open-settings"]');
        if (btn) {
          try {
            btn.click();
            pendingAction = null;
            setTimeout(function () {
              var sh = document.querySelector('[data-testid="bottom-sheet"]');
              var sb = findSettingsSubpageBackButton(sh);
              if (sb) try { sb.click(); } catch (e) {}
              injectSettingsRows();
            }, 180);
            setTimeout(injectSettingsRows, 480);
            sendPort({ type: 'actionResult', action: 'openSettings', ok: true });
            return true;
          } catch (e) {}
        }
        pendingAction = { type: 'settings', ts: Date.now() };
        if (clickBackToHome()) {
          setTimeout(flushPendingAction, 200);
          setTimeout(flushPendingAction, 600);
          setTimeout(flushPendingAction, 1200);
          return true;
        }
        sendPort({ type: 'actionResult', action: 'openSettings', ok: false });
        return false;
      } catch (e) { return false; }
    }

    function flushPendingAction() {
      if (!pendingAction) return;
      if (Date.now() - pendingAction.ts > 8000) {
        pendingAction = null;
        return;
      }
      var act = pendingAction;
      if (act.type === 'conversation') {
        if (clickConversationRow(act.id, act.title)) {
          pendingAction = null;
          sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
        } else if (act.url && Date.now() - act.ts > 800) {
          var direct = resolveDirectConversationUrl({ url: act.url }, act.id);
          pendingAction = null;
          if (direct) {
            location.href = direct;
            sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
          } else {
            sendPort({ type: 'actionResult', action: 'openConversation', ok: false });
          }
        }
      } else if (act.type === 'tab' && act.tab === 'plugins') {
        if (clickPluginsDirect()) {
          pendingAction = null;
          sendPort({ type: 'actionResult', action: 'openTab:plugins', ok: true });
        }
      } else if (act.type === 'tab' && act.tab === 'automations') {
        if (clickAutomationsDirect()) {
          pendingAction = null;
          sendPort({ type: 'actionResult', action: 'openTab:automations', ok: true });
        }
      } else if (act.type === 'settings') {
        var btn = document.querySelector('[data-testid="mobile-open-settings"]');
        if (btn) {
          try {
            btn.click();
            pendingAction = null;
            setTimeout(injectSettingsRows, 150);
            setTimeout(injectSettingsRows, 450);
            sendPort({ type: 'actionResult', action: 'openSettings', ok: true });
          } catch (e) {}
        }
      }
    }

    // ---- Shell State & Theme Sync -------------------------------------------
    function detectSignedOut() {
      try {
        if (!IS_OUTER || hasChildAppIframe()) return false;
        if (getComposer() || document.querySelector('[data-testid="conversation-row-sidebar"]')) return false;
        if (document.querySelector('a[aria-label*="Google Account" i]')) return false;
        var txt = normText((document.body && document.body.innerText) || '');
        return /\bsign in\b/i.test(txt);
      } catch (e) { return false; }
    }

    function findPermissionsButton() {
      try {
        var box = document.querySelector('[data-testid="agent-input-box"]');
        if (!box) return null;
        var btns = box.querySelectorAll('button, [role="button"]');
        for (var i = 0; i < btns.length; i++) {
          var b = btns[i];
          if (b.classList && b.classList.contains('ag-context-pill')) continue;
          if (b.hasAttribute && b.hasAttribute('data-agy-context-ring')) continue;
          var tid = (b.getAttribute('data-testid') || '').toLowerCase();
          if (tid === 'add-context-button' || tid === 'model-selector-trigger' || tid === 'send-button' || tid === 'chat-composer-mic') continue;
          var lbl = normText((b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('title') || '') + ' ' + tid);
          if (/permission|approval|policy|review|shield|safety|auto.?run|terminal|\bmode\b/i.test(lbl)) return b;
        }
        // Fallback: small icon-only button immediately before mic/send inside agent-input-box
        var iconOnly = [];
        for (var j = 0; j < btns.length; j++) {
          var bj = btns[j];
          if (bj.classList && bj.classList.contains('ag-context-pill')) continue;
          if (bj.hasAttribute && bj.hasAttribute('data-agy-context-ring')) continue;
          var tidj = (bj.getAttribute('data-testid') || '').toLowerCase();
          if (tidj === 'add-context-button' || tidj === 'model-selector-trigger' || tidj === 'send-button') continue;
          var a = (bj.getAttribute('aria-label') || '').toLowerCase();
          if (a.indexOf('voice') !== -1 || a.indexOf('mic') !== -1 || a.indexOf('record') !== -1 || a.indexOf('send') !== -1 || a.indexOf('add') !== -1 || a.indexOf('model') !== -1) continue;
          if (!normText(bj.innerText || '') && bj.querySelector('svg')) iconOnly.push(bj);
        }
        return iconOnly.length ? iconOnly[0] : null;
      } catch (e) { return null; }
    }

    var CUSTOM_PLACEHOLDER = 'What is thy will, my Queen? ';
    function applyCustomPlaceholder() {
      try {
        var box = document.querySelector('[data-testid="agent-input-box"]');
        if (!box) return;
        var inputs = box.querySelectorAll('textarea, input[type="text"], [contenteditable="true"], [data-placeholder]');
        for (var i = 0; i < inputs.length; i++) {
          var inp = inputs[i];
          if (inp.hasAttribute && inp.hasAttribute('placeholder') && inp.getAttribute('placeholder') !== CUSTOM_PLACEHOLDER) {
            inp.setAttribute('placeholder', CUSTOM_PLACEHOLDER);
          }
          if (inp.hasAttribute && inp.hasAttribute('data-placeholder') && inp.getAttribute('data-placeholder') !== CUSTOM_PLACEHOLDER) {
            inp.setAttribute('data-placeholder', CUSTOM_PLACEHOLDER);
          }
        }
        // Also replace Lexical/React sibling placeholder spans containing "Ask anything"
        var spans = box.querySelectorAll('span, div, p');
        for (var s = 0; s < spans.length; s++) {
          var sp = spans[s];
          if (sp.children && sp.children.length > 0) continue;
          var t = normText(sp.textContent || '');
          if (t && /^ask anything/i.test(t) && sp.textContent !== CUSTOM_PLACEHOLDER) {
            sp.textContent = CUSTOM_PLACEHOLDER;
          }
        }
      } catch (e) {}
    }

    function readCurrentModelName() {
      try {
        var el = document.querySelector('[data-testid="model-selector-trigger-label"], [data-testid="model-selector-trigger"]');
        return el ? normText(el.innerText || el.textContent || '') : '';
      } catch (e) { return ''; }
    }

    function clickModelSelector() {
      try {
        var el = document.querySelector('[data-testid="model-selector-trigger"]');
        if (el) { el.click(); return true; }
      } catch (e) {}
      return false;
    }

    function clickPermissionsButton() {
      try {
        var el = findPermissionsButton();
        if (el) { el.click(); return true; }
      } catch (e) {}
      return false;
    }

    function reportShellState() {
      try {
        var r = getRouteInfo();
        var connecting = detectConnectingState();
        var rootEl = document.documentElement;
        if (rootEl) {
          if (connecting && currentMode !== 'plain') rootEl.setAttribute('data-ag-connecting', '1');
          else rootEl.removeAttribute('data-ag-connecting');
        }
        var state = {
          type: 'shellState',
          route: r.path,
          conversationId: r.conversationId,
          hasConversationView: r.hasConversationView,
          isSettings: r.isSettings,
          isPlugins: r.isPlugins,
          isAutomations: r.isAutomations,
          isSignedOut: detectSignedOut(),
          isConnecting: connecting,
          welcomeVisible: !!(document.getElementById('ag-shell-welcome') && document.getElementById('ag-shell-welcome').style.display === 'flex'),
          settingsInjected: !!document.querySelector('[data-ag-shell-injected="1"]'),
          mode: currentMode,
          modelName: readCurrentModelName(),
          hasPermissionsBtn: !!findPermissionsButton(),
          hasComposer: !!getComposer(),
          url: location.href
        };
        var sig = JSON.stringify(state);
        if (sig === lastStateSig) return;
        lastStateSig = sig;
        if (!sendPort(state)) legacyBridge('syncShellState', sig);
      } catch (e) {}
    }

    var lastThemeSig = '';
    function syncTheme() {
      try {
        if (!isUiOwnerFrame()) return;
        var dark = isDarkTheme();
        var bg = dark ? '#131314' : '#FFFFFF';
        var sig = dark + ':' + bg;
        if (sig === lastThemeSig) return;
        lastThemeSig = sig;
        if (!sendPort({ type: 'theme', isDark: dark, backgroundColor: bg })) {
          legacyBridge('updateTheme', dark, bg);
        }
      } catch (e) {}
    }

    // ---- Swipe Lock for Horizontal Scrollables ------------------------------
    function setSwipeLock(locked) {
      var next = !!locked;
      if (next === lastSwipeLock) return;
      lastSwipeLock = next;
      if (!sendPort({ type: 'swipeLock', locked: next })) {
        legacyBridge('setSwipeLock', next);
      }
    }

    function isHorizScrollable(el) {
      var cur = el;
      for (var d = 0; d < 8 && cur && cur !== document.body && cur !== document.documentElement; d++) {
        if (cur.matches && cur.matches('pre, code, table, [data-ag-swipe-scroll], .ag-context-pill')) return true;
        try {
          if (cur.scrollWidth > cur.clientWidth + 8) {
            var ox = window.getComputedStyle(cur).overflowX;
            if (ox === 'auto' || ox === 'scroll') return true;
          }
        } catch (e) {}
        cur = cur.parentElement;
      }
      return false;
    }

    function sendQueuedMessage(payload) {
      try {
        var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
        var msgId = normText(data.id);
        var text = typeof data.text === 'string' ? data.text.trim() : '';
        if (!msgId || !text) return false;
        var composer = getComposer();
        if (!composer) {
          sendPort({ type: 'actionResult', action: 'outboxSent:' + msgId, ok: false });
          return false;
        }
        var editor = composer.querySelector('textarea, [contenteditable="true"], [role="textbox"]');
        if (!editor) {
          sendPort({ type: 'actionResult', action: 'outboxSent:' + msgId, ok: false });
          return false;
        }
        editor.focus();
        if (editor.tagName === 'TEXTAREA' || editor.tagName === 'INPUT') {
          setReactInputValue(editor, text);
        } else {
          try {
            var sel = window.getSelection();
            var range = document.createRange();
            range.selectNodeContents(editor);
            sel.removeAllRanges();
            sel.addRange(range);
            if (!document.execCommand('insertText', false, text)) {
              editor.textContent = text;
              editor.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: text }));
            }
          } catch (e) {
            editor.textContent = text;
            editor.dispatchEvent(new Event('input', { bubbles: true }));
          }
        }
        setTimeout(function () {
          var sendBtn = composer.querySelector('[data-testid="send-button"], button[aria-label*="Send" i], button[type="submit"]');
          if (sendBtn && !sendBtn.disabled && sendBtn.getAttribute('aria-disabled') !== 'true') {
            try { sendBtn.click(); } catch (e) {}
            sendPort({ type: 'actionResult', action: 'outboxSent:' + msgId, ok: true });
          } else {
            sendPort({ type: 'actionResult', action: 'outboxSent:' + msgId, ok: false });
          }
        }, 180);
        return true;
      } catch (e) {
        return false;
      }
    }

    // ---- Incoming Commands from Native via agShellPort ----------------------
    function handlePortCommand(raw) {
      try {
        var msg = typeof raw === 'string' ? JSON.parse(raw) : raw;
        if (!msg || !msg.cmd) return;
        switch (msg.cmd) {
          case 'setMode': setMode(msg.mode); break;
          case 'setUser': setUser(msg); break;
          case 'openConversation': if (isUiOwnerFrame()) openConversation(msg); break;
          case 'openNewChat': if (isUiOwnerFrame()) openNewChat(); break;
          case 'openTab': if (isUiOwnerFrame()) openTab(msg.tab); break;
          case 'openSettings': if (isUiOwnerFrame()) openSettings(); break;
          case 'openSettingsSection': if (isUiOwnerFrame()) openSettingsSection(msg.section, 0); break;
          case 'closeSettings': if (isUiOwnerFrame()) closeSettingsSheet(); break;
          case 'settingsBack': if (isUiOwnerFrame()) settingsBack(); break;
          case 'clickModelSelector': if (isUiOwnerFrame()) clickModelSelector(); break;
          case 'clickPermissions': if (isUiOwnerFrame()) clickPermissionsButton(); break;
          case 'loadMoreConversations': if (isUiOwnerFrame()) loadMoreConversations(false); break;
          case 'conversationAction': if (isUiOwnerFrame()) runConversationAction(msg, false); break;
          case 'sendQueuedMessage': if (isUiOwnerFrame()) sendQueuedMessage(msg); break;
          case 'contextUsage':
            if (typeof window.__agOnContextUsage === 'function') {
              window.__agOnContextUsage(msg.requestId, msg.data);
            }
            break;
        }
      } catch (e) {}
    }

    if (window.agShellPort) {
      window.agShellPort.onmessage = function (ev) {
        handlePortCommand(ev && ev.data);
      };
    }

    // ---- Local Notification Bridge (Web Notification API + DOM Transitions) -
    var lastNotifyAt = { choice: 0, done: 0 };
    var wasAgentWorking = false;
    var agentWorkStartedAt = 0;
    var hadChoicePrompt = false;

    function classifyNotifyKind(title, body) {
      var combined = ((title || '') + ' ' + (body || '')).toLowerCase();
      if (/approv|confirm|permission|choice|question|input|allow|accept|proceed|review|waiting|select|选择|确认|授权/.test(combined)) {
        return 'choice';
      }
      return 'done';
    }

    function emitLocalNotify(kind, title, body) {
      try {
        var k = kind === 'choice' ? 'choice' : 'done';
        var now = Date.now();
        if (now - (lastNotifyAt[k] || 0) < 12000) return;
        lastNotifyAt[k] = now;
        var route = getRouteInfo();
        sendPort({
          type: 'localNotify',
          kind: k,
          title: normText(title) || (k === 'choice' ? 'Antigravity needs your input' : 'Antigravity finished task'),
          body: normText(body) || (k === 'choice' ? 'Agent is waiting for your choice or approval.' : 'Agent has completed the current task.'),
          conversationId: route.conversationId || '',
          url: location.href
        });
      } catch (e) {}
    }

    function installLocalNotificationBridge() {
      try {
        if (window.__agNotifyShimInstalled) return;
        window.__agNotifyShimInstalled = true;
        var NativeNotification = window.Notification;
        function AgNotification(title, options) {
          var opts = options || {};
          var body = typeof opts.body === 'string' ? opts.body : '';
          var kind = classifyNotifyKind(title, body);
          emitLocalNotify(kind, title, body);
          this.title = title;
          this.body = body;
          this.close = function () {};
        }
        AgNotification.permission = 'granted';
        AgNotification.requestPermission = function (cb) {
          if (typeof cb === 'function') {
            try { cb('granted'); } catch (e) {}
          }
          return Promise.resolve('granted');
        };
        try {
          Object.defineProperty(window, 'Notification', {
            configurable: true,
            writable: true,
            value: AgNotification
          });
        } catch (e) {
          window.Notification = AgNotification;
        }
      } catch (e) {}
    }

    function extractLatestAssistantSnippet(conv) {
      try {
        if (!conv) return '';
        var viewport = conv.querySelector('[data-testid="autoscroll-viewport"]') || conv;
        var blocks = viewport.querySelectorAll('article, [data-testid*="message"], [data-testid*="response"], .prose, p');
        for (var i = blocks.length - 1; i >= 0; i--) {
          var b = blocks[i];
          if (b.closest && (b.closest('[data-testid="agent-input-box"]') || b.closest('[data-testid="user-message-content"]'))) continue;
          var txt = normText(b.innerText || b.textContent || '');
          if (txt.length >= 4 && !/^(?:copy|good response|bad response|fork|load older|scroll)/i.test(txt)) {
            return txt.length > 140 ? (txt.slice(0, 139) + '\u2026') : txt;
          }
        }
      } catch (e) {}
      return '';
    }

    function checkAgentActivityNotifications() {
      try {
        if (!isUiOwnerFrame()) return;
        var conv = document.querySelector('[data-testid="conversation-view"]');
        if (!conv) {
          wasAgentWorking = false;
          hadChoicePrompt = false;
          return;
        }
        // Detect choice/approval prompt buttons inside the conversation view (not the composer).
        var hasChoice = false;
        var convBtns = conv.querySelectorAll('button');
        for (var i = 0; i < convBtns.length; i++) {
          var b = convBtns[i];
          if (b.closest && b.closest('[data-testid="agent-input-box"]')) continue;
          if (!visible(b)) continue;
          var bt = normText(b.innerText || b.textContent || b.getAttribute('aria-label') || '');
          if (/^(?:approve|accept|allow|allow once|allow always|proceed|run command|submit answer|deny|reject)$/i.test(bt)) {
            hasChoice = true;
            break;
          }
        }
        if (hasChoice && !hadChoicePrompt) {
          hadChoicePrompt = true;
          emitLocalNotify('choice', 'Antigravity needs your input', 'Agent is waiting for your approval or choice.');
        } else if (!hasChoice) {
          hadChoicePrompt = false;
        }

        // Detect Stop/Cancel generating button in composer -> transition from working to idle.
        var working = false;
        var composer = getComposer();
        if (composer) {
          var cBtns = composer.querySelectorAll('button');
          for (var j = 0; j < cBtns.length; j++) {
            var cb = cBtns[j];
            if (!visible(cb)) continue;
            var ct = normText(cb.getAttribute('aria-label') || cb.getAttribute('title') || cb.innerText || '');
            var ctid = normText(cb.getAttribute('data-testid') || '');
            if (/stop|cancel/i.test(ct) || /stop|cancel/i.test(ctid)) {
              working = true;
              break;
            }
          }
        }
        var now = Date.now();
        if (working && !wasAgentWorking) {
          wasAgentWorking = true;
          agentWorkStartedAt = now;
        } else if (!working && wasAgentWorking) {
          wasAgentWorking = false;
          if (!hasChoice && (now - agentWorkStartedAt) >= 1500) {
            var snippet = extractLatestAssistantSnippet(conv);
            emitLocalNotify('done', 'Antigravity finished task', snippet || 'Your agent has finished responding.');
          }
        }
      } catch (e) {}
    }

    // ---- Real-Time Composer Draft Cache (Auto-Restore + Clear on Send) ------
    var draftSaveTimer = null;
    var lastRestoredDraftKey = '';

    function currentDraftKey() {
      var r = getRouteInfo();
      return 'ag_draft_v1:' + (r.conversationId || 'newchat');
    }

    function readEditorText(editor) {
      if (!editor) return '';
      if (editor.tagName === 'TEXTAREA' || editor.tagName === 'INPUT') return editor.value || '';
      return (editor.innerText || editor.textContent || '').replace(/\u200B/g, '');
    }

    function writeEditorText(editor, text) {
      if (!editor) return;
      if (editor.tagName === 'TEXTAREA' || editor.tagName === 'INPUT') {
        setReactInputValue(editor, text);
      } else {
        try {
          editor.focus();
          var sel = window.getSelection();
          var range = document.createRange();
          range.selectNodeContents(editor);
          sel.removeAllRanges();
          sel.addRange(range);
          if (!document.execCommand('insertText', false, text)) {
            editor.textContent = text;
            editor.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: text }));
          }
        } catch (e) {
          editor.textContent = text;
          editor.dispatchEvent(new Event('input', { bubbles: true }));
        }
      }
    }

    function clearCurrentDraft() {
      try {
        var key = currentDraftKey();
        localStorage.removeItem(key);
        lastRestoredDraftKey = key;
      } catch (e) {}
    }

    function saveCurrentDraft(composer, editor) {
      try {
        var key = currentDraftKey();
        var txt = readEditorText(editor);
        var files = [];
        if (composer) {
          var chips = composer.querySelectorAll('[data-testid*="attachment"], [data-testid*="file"], [data-testid*="chip"]');
          for (var i = 0; i < chips.length && files.length < 10; i++) {
            var fn = normText(chips[i].innerText || chips[i].textContent || '');
            if (fn) files.push(fn.slice(0, 80));
          }
        }
        if (!txt.trim() && !files.length) {
          localStorage.removeItem(key);
          return;
        }
        localStorage.setItem(key, JSON.stringify({ text: txt.slice(0, 8000), files: files, updatedAt: Date.now() }));
      } catch (e) {}
    }

    function syncComposerDraftCache() {
      try {
        if (!isUiOwnerFrame()) return;
        var composer = getComposer();
        if (!composer) return;
        var editor = composer.querySelector('textarea, [contenteditable="true"], [role="textbox"]');
        if (!editor) return;

        if (!editor.__agDraftBound) {
          editor.__agDraftBound = true;
          var scheduleSave = function () {
            if (draftSaveTimer) clearTimeout(draftSaveTimer);
            draftSaveTimer = setTimeout(function () {
              draftSaveTimer = null;
              saveCurrentDraft(composer, editor);
            }, 220);
          };
          editor.addEventListener('input', scheduleSave, true);
          editor.addEventListener('keyup', scheduleSave, true);
          editor.addEventListener('paste', scheduleSave, true);
          editor.addEventListener('keydown', function (ev) {
            if (ev && ev.key === 'Enter' && !ev.shiftKey && !ev.isComposing) {
              setTimeout(clearCurrentDraft, 80);
            }
          }, true);
        }

        var sendBtn = composer.querySelector('[data-testid="send-button"], button[aria-label*="Send" i], button[type="submit"]');
        if (sendBtn && !sendBtn.__agDraftSendBound) {
          sendBtn.__agDraftSendBound = true;
          sendBtn.addEventListener('click', function () {
            setTimeout(clearCurrentDraft, 60);
          }, true);
        }

        var key = currentDraftKey();
        if (lastRestoredDraftKey !== key) {
          lastRestoredDraftKey = key;
          var cur = readEditorText(editor).trim();
          if (!cur) {
            var raw = localStorage.getItem(key);
            if (raw) {
              var parsed = JSON.parse(raw);
              if (parsed && typeof parsed.text === 'string' && parsed.text.trim()) {
                writeEditorText(editor, parsed.text);
              }
            }
          }
        }
      } catch (e) {}
    }

    installLocalNotificationBridge();

    // ---- Tick / Observers / Backwards-compatible Globals --------------------
    function tick() {
      try {
        flushPendingAction();
        applyMode();
        injectSettingsRows();
        syncConversations();
        syncProfile();
        syncTheme();
        reportShellState();
        checkAgentActivityNotifications();
        syncComposerDraftCache();
      } catch (e) {}
    }

    window.__agShellSetMode = setMode;
    window.__agShellSetUser = setUser;
    window.__agShellOpenConversation = openConversation;
    window.__agShellOpenNewChat = openNewChat;
    window.__agShellOpenTab = openTab;
    window.__agShellOpenSettings = openSettings;
    window.__agShellSyncConversations = syncConversations;
    window.__agShellSyncProfile = syncProfile;

    var sheetTouchStartY = 0;
    document.addEventListener('touchstart', function (ev) {
      setSwipeLock(isHorizScrollable(ev && ev.target));
      if (currentMode === 'settings' && ev && ev.touches && ev.touches.length === 1) {
        sheetTouchStartY = ev.touches[0].clientY;
      }
    }, { passive: true, capture: true });
    document.addEventListener('touchmove', function (ev) {
      if (currentMode !== 'settings' || !ev || !ev.touches || ev.touches.length !== 1) return;
      var sheet = document.querySelector('[data-testid="bottom-sheet"]');
      if (!sheet || !sheet.contains(ev.target)) return;
      var dy = ev.touches[0].clientY - sheetTouchStartY;
      if (dy > 4) {
        var scrollHost = sheet.querySelector('[class*="overflow-y-auto"], [class*="scroll"]') || sheet;
        if ((scrollHost.scrollTop || 0) <= 1 && (sheet.scrollTop || 0) <= 1) {
          ev.stopPropagation();
          ev.preventDefault();
        }
      }
    }, { passive: false, capture: true });
    document.addEventListener('touchend', function () { setSwipeLock(false); }, { passive: true, capture: true });
    document.addEventListener('touchcancel', function () { setSwipeLock(false); }, { passive: true, capture: true });
    window.addEventListener('popstate', tick);
    window.addEventListener('hashchange', tick);

    if (typeof MutationObserver === 'function') {
      var moTimer = null;
      var mo = new MutationObserver(function () {
        if (moTimer) clearTimeout(moTimer);
        moTimer = setTimeout(function () { moTimer = null; tick(); }, 250);
      });
      mo.observe(document.documentElement || document.body, { childList: true, subtree: true });
    }

    try {
      if (document.documentElement) {
        document.documentElement.setAttribute('data-ag-shell', '1');
      }
    } catch (e) {}
    sendPort({ type: 'hello', url: location.href, isIframe: IS_IFRAME });
    tick();
    setTimeout(tick, 400);
    setTimeout(tick, 1200);
    window.setInterval(tick, 2000);
  } catch (e) {}
})();
