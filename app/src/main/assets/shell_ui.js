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

    var LOGO_DATA_URI = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAHAAAABwCAYAAADG4PRLAAAMWUlEQVR42u2de/BVVRXHP2ffiyAigoShFjY5ao2GThNJ8Qx5pmImWSDhhFFiElmNaSnjjJZhPrCytw6MTmpqWVpNU0zUmDXWkNNkNr7pKSU1KQrJPef0x15r2HO6P373vB/3npkzKNzX2d/1+K6111rb23Tb3Qyu+l5msAT1vtoNex7PuXH+BAgj9wDACoGmlsTvEZyWvM+vO5jtBgDny63AHAkcC4wDxsrf7QJeAJ6Re1cEzKCuQNYVwJYD3AhgPnA6MAt4DTB6iPcFwLPAQ8B9wPeBHZHPHABYEHgG+CCwBnhDF6BCx/d5znuPAN4h93PA7cB1wHbndeGAheZrMmcCDwJfEvACoOMAZwSslgip/rcSGNXeVwBrgW3AR51/NwMAswdPNeuTwFbgZAc0I0CZCPMciqW6gHaAQ0UL7wcOk89sDQDMFrw2sBn4tMM42ymfwZPPUCBPBR4AjpPPbw0AzCauawPfBlYCex0tyvJ72gLiMcAW4Pg6gGgqDp5S/E3AaQLeiGHMZFpS15FQ5AfCaP0qr5OpONvsiMlc7oBXBDPvAJOBe4GDItmdAYAxwDtTSEtR4EVBPBH4apW10FT0NwXAUcDNJTLCtgjOOcCqqvpDU1HfFwJfBsaXHJe1RYA2ikkNqrZmpqJZlqXAYjFjrQoI08HA9ZGszgDAIRZrDHBthTIiKlRnYXOulTKlpmLaFwAXif+rGnEIgWuETFVGE02FtM8HJgLrZIFaFRSuk4BlVUq1mQpZghCbWJ4gC1TFuCsELgUOEIHzBgDaRQgEuAsqvBugWvg64N1VsRJVIQkhcL6A6Fc16+Fo4Uecra2+BlB932hgdQ324lTY3gjMrYIWmoosyBJhnkENdkgC+XPdgMTsW4zza1TGoPuHC4Cjyw53TAVynlOAGTWrEPCFia4s+3ebCmj/Sifb4VGvUpRzBMhOvwHoyUMfCJxdwwIrtR5HY0sZKYvMmJIF523Aq2tCXoby3yv7mcQsF0IQQC3rUwEWAYeU5QJMibHfIcDCHAqUysjflvYcpiSt94BTsIW1dSIvdMnKALyrrK4nU+KDn9WAVi/VuFOwxcGFC6MpyeyMk0C4ruYz+jzjgTllsFFTksTObID5jDaOvrOMxhhTks9Y0qBOWdenH1S0UJoSzM0ox3yahgAYAJOA6UWvqylB29+ELdELGzRkQePYt3fpzW+UBroP6UPjpn0sKDqvawrO4HvY0rymjTjRmp5jsV1NYdMA1Ad8LXb7iAawz24C2hIyU5h/NwUztTlUqKIrJxexuMj8rik4VloIjZ96NQ2bHy2kNNIUGD6MkQC+qSO+9DkPBt5aVFbGFBw+TKpw0W6WlmZBk8IIz6HY1HTvL66vn4stfsrd15sCw4d5fTAhUdn2MdgK7rDuAOoDTWbfNCWPZl/a+DK7iDUuAkCwhT+jGho+DHUtKsJlmIJ2H+bVbQZZBmt6MnZaYq6kzRRAq0c6pXf9MCFYu60mCoi5PrcpQBJPwg7MCfpoxHMQsTy11UCEUjc9fBju2f06Ahg4BT/0EXlx13UKNoGf296nyXmX+pXAm/twQr7nNMDMyfP5Tc4SOAObG/T7TAPda2GeDNzkHD4sKql4SbdzondYghmdQY7FTqYA81HE5qaOXPYj45mjtxd5bVhAOHEEMDWv9W7nOHHpBGz7VV4OPHRCExP5jn9gjxkInN80UnzyAZHX+j2Mak4jWAabyN+ax3e0cyQw850+wHZO5Qu63/Y74CfAL4FHgb8Bz0cAHAUcjs3LThOKPx3bo5gXkPpZ87FjM/06AJhniV3oJIs7wB3YeZ4PDhNnhsBLwJNy/xS4WizEcuzRBYdHtIYMK9FPxO5QPO4IeCV9oP64V+Vg9wOnl+I+CU/eix1SHjjHC5jIGUrubZyjCIyAeaUs8FXAnhzmv3Sw89Xm5sEHTI4bmgdmyLxUK3aLtiwBfhsxo0pMgi4HXYWO9vpdjiv4J3C5mNTfOxqepRldkkexk8mppGBJhrGP+qY/i2B8xSEtfkptUUaqU+u3CYj3OmOXs1rj6eRQ7GRy6rydnVFRj5KVJ+UzfyXmKMhYkkNnuOzz2Fnd38gIRHdd5mbdUmcybh3zsIMLsmgdU7KyXVjc084ca3Is/1DtXg18MyMQ1RKdlnViw+RgPs/MwHyqdr2APaTq6QxNWi/frTPQVkp40k5pqltOYdfYLLMyJmPzOdYpJTAZkJZzgYcLBC8qjD7wHuApZ9xkmvU5zMlOtaoEoJrP2fIj08wP08B/A/Ad8XmdEouTdmInMu1Naf70vUuzNKMmY4lNO61B47mHgMsypvNJfWJbyNP6lIdEqpAvJMMdGpOD+UxqHhT4XRKgdyrShu07FuFnKfyha0bnZWVGTYbmc7HEOUklS0OGK4DHnEM3qEi5fChJhP+mIGn6OSuyEk6T4QMuS/FgKuUPA1+o4Hm2+vsexabekhKallOlPimLWaMmAwHwsbnP+QmD99Dxf2uAlytaQ6oW4nPAHxKCqLszYyU8ogoAgh0ZOdpJSyVhe7cIWWhXtH9eBepl7NDzpELmRaYcBmUCqFJ5bsLP07zgTuBTWW+15KiFPwbuSmjqdU74NOzw9FSHiJiMpi5NSbiPpu+5EruLbmpQP6odR5cALzoVCEk6ts4rm8SE2LPck5gCJQaPYI+aMzUZPaJC9xRwQ8Lf3XJcT6oheSblxu1k4PSU5yd8TPyKV6PmFwVxA/BMAkLjOefYL0+zc2NS9v2tJlnJnPqS7wI/qmDY0KsZ3YWtdUkifJ5z5ELi5zcpMy9JTlvRh98DXFwzzesmhLdjyzrigqCm93jHirWLAFBZ1CpsmV5c8qLB60bJuLQa0PiyzsnZJhHGi5KGFCZhseoo4MIEPeBKmf+ErQozNZ+Zplq4DbuDH1cLVXhnYTfCY4cUJuERbCuwJXlBQvN5MbZ0wTSga1ddyGXAjgShkD7/+iQabBJo3xj5sjAhcfkhcGcFtorIuNxxp8SGcYVStXYOthUvlhaaBKHDh4h/WIc+0EviL7yG9curcG7CltAnZZVXx10bk6Df75IEplOlaj05VCdXLFe6Blu/GsccKuBTxT31rIUmZtx3FXbifBzzqdL5gGQuWg1tt9ZF/6NTTeAnaAr6jIRoPa2x6VE6OsBbsLm7ODZaJXAP8IFI1XQTLxXWG0Rg4+ysuG0JV/S6zqbHbMEIbL7SS/hAl2I3Q1t9MOxABfQ8ydTE8WkaVn0Y2/vRGQ5E06NtvhzbANKJYXY1WX2/BO3tPplUoZrzmBC2OLGu59TK3Iztadxvh5fpwXTOZF9vWyvmQ/xFJNGU0OJchRKMW4DNMetaFfAThJXud93NMPZ4AnCrU8vhxSyKXYbd5/P6bE6M6z7WsK84OY4/7GBTbGfsr0nW7EeNQwHvqJjFN2q31yZw5E30hbux9bL/ihE+eQ5f2AQcN5Q/NPvxexuxpYKdGKZTmxlvFNLTbki2Ja0/fAK7eRuHhasSjcNWqI/rpkimS8t1B7vJui5mf/teee2d2KKfVp9q3lD+cAvwPkezwhgB/uuxe6cjo9t3pgt4FwLXxtS8vaJ5WyST0G+kpdd+j1sjwh3GiMNnYWcCtNwg30TAuwBbWOs7xKVX8H6BbS3z+2g2aBIQbwQ+4YRVYY/DKDrYWtI73L5/4yC8FLgp5rgNBW8rcCq2n68fGWdcEK8BPu5oU68g7sWefPp1zUcbx8ZudrZGvB5bkkcAdwvZ+U9Dk9R5gXidMHXjlKkMd40QEFcB7wd8bSf+Grayupf6lsCp37hJ2NWeAXiJQPyiWL4XY+yPKgn6LHCkkQ+Y0WOmxU2lrRPCw8BspgLxHuxm7hOOrwt72BmaAKw1oo7D2eDQ+cLt2F7vzzuADwhLOhB/gz2u53vy/8OZVI0R5xnJtHSbXRJ2maNyF3aQ9xYnwzIALz2ILeywoTMkBt/thBrd1ljHrIwy2IqqlpO/9J1CXZ1k9HdxmmdjC3dafZ5hyet0GwNcLy7t584kKs95XeiMFbutLYgfyr7pEi7KjwDfEtq6w7G/gwwLueVOdWLUbAkZVrBvypO6rL8KgdzQBp6VMGAqdqLeaGzi9XEBMIikdQZX/iZVGf09co/HlnFOBJ7Dbo7vwnGYAL+Wu1sA6Q/Ao4xSRbV4/xai83950rbjIF1b6zb2D3xdeSbVj2zxeQ7AfnTg60DDqu8fSz2GfHDlcP0PPKV/g8qgBJ4AAAAASUVORK5CYII=';
    var VALID_MODES = { plain: 1, newchat: 1, conversation: 1, settings: 1, automations: 1, plugins: 1 };
    var TIME_TOKEN_RE = /^(?:now|just now|yesterday|\d+\s*(?:s|m|h|d|w|mo|y|sec|min|hr|day|wk)s?(?:\s*ago)?)$/i;
    var JUNK_TITLE_RE = /^(?:load(?:ing)? older messages\.{0,3}|loading\.{0,3}|conversation log|automations?|plugins?|remote control|settings?|all computers|all conversations|pinned(?: conversations)?|idle|new chat|show \d+ more)$/i;

    var currentMode = (typeof window.__agShellMode === 'string' && VALID_MODES[window.__agShellMode]) ? window.__agShellMode : 'newchat';
    var userFirstName = '';
    var lastConvSig = '';
    var lastProfileSig = '';
    var lastStateSig = '';
    var lastWebModelsSig = '';
    var webModelHarvestInFlight = false;
    var lastSwipeLock = false;
    var pendingAction = null; // { type: 'conversation'|'tab'|'settings'|'newchat', id?, title?, tab?, ts }
    var convNavGuardInstalled = false;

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

    function emitActionAck(payload) {
      try {
        var p = payload || {};
        var b = window.AndroidBridge;
        var ackJson = JSON.stringify({
            requestId: normText(p.requestId || p.id || ''),
            action: normText(p.action || ''),
            conversationKey: normText(p.conversationKey || ''),
            ok: !!p.ok,
            mode: normText(p.mode || ''),
            reason: normText(p.reason || ''),
            count: Number(p.count || 0)
          });
        if (sendPort({ type: 'webActionAck', data: ackJson })) { return; }
        if (b && typeof b.onWebActionAck === 'function') {
          b.onWebActionAck(JSON.stringify({
            requestId: normText(p.requestId || p.id || ''),
            action: normText(p.action || ''),
            conversationKey: normText(p.conversationKey || ''),
            ok: !!p.ok,
            mode: normText(p.mode || ''),
            reason: normText(p.reason || ''),
            count: Number(p.count || 0)
          }));
        }
      } catch (e) {}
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
        var sels = [
          '[data-testid="agent-input-box"]',
          '.no-focus-agent-input',
          '[role="combobox"][contenteditable="true"]',
          '[data-testid="composer"]',
          'textarea[placeholder*="Ask" i], textarea[placeholder*="message" i]',
          'textarea, [contenteditable="true"], [role="textbox"]'
        ];
        for (var i = 0; i < sels.length; i++) {
          var nodes = document.querySelectorAll(sels[i]);
          for (var j = 0; j < nodes.length; j++) {
            if (visible(nodes[j])) return nodes[j];
          }
        }
      } catch (e) {}
      return null;
    }

    function isDarkTheme() {
      return false;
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
      var sheetEl = document.querySelector('[data-testid="bottom-sheet"]');
      var hasSettingsSheet = !!(sheetEl && isElVisible(sheetEl) &&
        /settings|preferences|permissions|notifications/i.test(normText(sheetEl.innerText || '')));
      var isPlugins = /\/customizations\b|\/plugins\b/i.test(path) ||
        !!document.querySelector('[data-testid="workspace-customizations-view"], [data-testid="plugins-section"], [data-testid="plugins-section-header"], [data-testid="plugin-card-fallback"], [data-testid="plugin-grant-card"], [data-testid="customizations_search_input"], [data-testid="customizations_tab_toggle_button"]');
      var isAutomations = /\/automations\b|\/sidecars\b/i.test(path) ||
        !!document.querySelector('[data-testid="sidecars-view"][data-sidecar-type="automation"], [data-testid="new-sidecar-modal"], [data-testid="sidecar-list-empty"]');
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

    function markWebComposerHidden() {
      try {
        var keep = null;
        if (currentMode === 'conversation' || currentMode === 'newchat') {
          var comp = document.querySelector('[data-testid="agent-input-box"]');
          if (comp) {
            keep = comp;
            var node = comp;
            for (var lvl = 0; lvl < 2; lvl++) {
              var parent = node.parentElement;
              if (!parent || parent === document.body || parent === document.documentElement) break;
              var tn = (parent.tagName || '').toUpperCase();
              if (tn === 'MAIN' || tn === 'GA-REMOTE-AGENTS') break;
              if (parent.id === 'main-content') break;
              if (parent.querySelector && parent.querySelector('[data-testid="conversation-view"], [data-testid="autoscroll-viewport"]')) break;
              keep = parent;
              node = parent;
            }
          }
        }
        var marked = document.querySelectorAll('[data-ag-web-composer-root="1"]');
        for (var i = 0; i < marked.length; i++) {
          if (marked[i] !== keep) marked[i].removeAttribute('data-ag-web-composer-root');
        }
        if (keep && keep.getAttribute('data-ag-web-composer-root') !== '1') {
          keep.setAttribute('data-ag-web-composer-root', '1');
        }
      } catch (e) {}
    }

    function isWebComposerCovered() {
      try {
        markWebComposerHidden();
        var root = document.querySelector('[data-ag-web-composer-root="1"]');
        if (!root) {
          var box = document.querySelector('[data-testid="agent-input-box"]');
          if (!box) return false;
          root = box;
          for (var lvl = 0; lvl < 2; lvl++) {
            var parent = root.parentElement;
            if (!parent || parent === document.body || parent === document.documentElement) break;
            var tn = (parent.tagName || '').toUpperCase();
            if (tn === 'MAIN' || tn === 'GA-REMOTE-AGENTS') break;
            if (parent.id === 'main-content') break;
            root = parent;
          }
        }
        var st = window.getComputedStyle(root);
        var rect = root.getBoundingClientRect();
        if (!st || !rect) return false;
        var pointerEvents = String(st.pointerEvents || '');
        var visuallyHidden = st.visibility === 'hidden' || parseFloat(st.opacity) <= 0.01 ||
          rect.right <= 2 || rect.left >= (window.innerWidth || 0) - 2 || rect.width < 1;
        return pointerEvents === 'none' && !!visuallyHidden;
      } catch (e) { return false; }
    }

    function isWebSidebarHidden() {
      try {
        var root = document.querySelector('[data-testid="conversation-list-sidebar"]');
        if (!root) return true;
        var st = window.getComputedStyle(root);
        var rect = root.getBoundingClientRect();
        if (!st || !rect) return false;
        return st.visibility === 'hidden' || parseFloat(st.opacity) <= 0.01 ||
          rect.right <= 2 || rect.left >= (window.innerWidth || 0) - 2 || rect.width < 1;
      } catch (e) { return false; }
    }

    // ---- Chrome tagging (surgical, zero damage to iframe or composer) -------
    function tagChrome() {
      try {
        var prev = document.querySelectorAll('[data-ag-shell-hide="1"]');
        for (var i = 0; i < prev.length; i++) prev[i].removeAttribute('data-ag-shell-hide');
        markWebComposerHidden();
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
      lastConvViewSig = '';
      setTimeout(function () { syncConversationView(true); }, 60);
      setTimeout(function () { syncConversationView(true); }, 380);
      scheduleWebReadyReport();
      if (next === 'automations') {
        lastAutomationsSig = '';
        setTimeout(function () { harvestAutomations(true); }, 350);
        setTimeout(function () { harvestAutomations(true); }, 1000);
      } else {
        lastAutomationsSig = '';
      }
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
    function readPermissionPreset() {
      try {
        var el = document.querySelector('[data-testid="permissions-selector-trigger"]');
        if (!el) return '';
        var t = normText(el.innerText || el.textContent || '');
        var m = t.match(/\b(Local|Auto|Turbo)\b/i);
        if (m) return m[1];
        var a = normText(el.getAttribute('aria-label') || '');
        var am = a.match(/\b(Local|Auto|Turbo)\b/i);
        return am ? am[1] : t.slice(0, 20);
      } catch (e) { return ''; }
    }

    function readActiveComputerName() {
      try {
        var globalName = normText(window.__agActiveComputerName);
        if (globalName && !/^(remote|cloud|this\s+computer|local|all\s+computers?|select.*|none|ssh)$/i.test(globalName)) {
          return globalName.slice(0, 80);
        }
        var sels = [
          '[data-testid="location-selector-trigger"]',
          '[data-testid="instance-selector-trigger"]'
        ];
        for (var i = 0; i < sels.length; i++) {
          var el = document.querySelector(sels[i]);
          if (!el || !visible(el)) continue;
          var txt = normText(el.getAttribute('data-location-label') || selectorFirstLine(el) || el.getAttribute('aria-label') || '');
          txt = txt.replace(/^ssh(?::|\s+host)?\s*/i, '').trim();
          if (!txt || /^(all\s+computers?|select.*|this\s+computer|local|remote|cloud|none|ssh)$/i.test(txt)) continue;
          return txt.slice(0, 80);
        }
      } catch (e) {}
      return '';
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

    function isUnreadBlueNode(el) {
      try {
        if (!el || !window.getComputedStyle) return false;
        var bg = window.getComputedStyle(el).backgroundColor || '';
        var m = bg.match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/);
        if (!m) return false;
        var red = parseInt(m[1], 10), grn = parseInt(m[2], 10), blu = parseInt(m[3], 10);
        return blu > 140 && blu > red + 40 && blu >= grn;
      } catch (e) { return false; }
    }

    function isBlueUnreadIndicatorLike(el) {
      try {
        if (!el) return false;
        if (isUnreadBlueNode(el)) return true;
        var kids = el.querySelectorAll ? el.querySelectorAll('*') : [];
        if (!kids || kids.length > 3) return false;
        for (var i = 0; i < kids.length; i++) {
          var k = kids[i];
          if (isUnreadBlueNode(k)) return true;
          var cs = window.getComputedStyle(k);
          if (!cs) continue;
          var raw = (cs.borderColor || '') + ' ' + (cs.boxShadow || '') + ' ' + (cs.color || '');
          var colors = raw.match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/g);
          if (!colors) continue;
          for (var c = 0; c < colors.length; c++) {
            var cm = colors[c].match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/);
            if (!cm) continue;
            var r = parseInt(cm[1], 10), g = parseInt(cm[2], 10), b = parseInt(cm[3], 10);
            if (b > 140 && b > r + 40 && b >= g) return true;
          }
        }
      } catch (e) {}
      return false;
    }

    function detectRowRunning(row) {
      try {
        if (!row) return false;
        var flagAttrs = ['data-running', 'data-is-running', 'data-streaming', 'data-generating', 'data-working', 'data-busy'];
        for (var a = 0; a < flagAttrs.length; a++) {
          var av = (row.getAttribute(flagAttrs[a]) || '').toLowerCase();
          if (av === 'true' || av === '1' || av === 'yes') return true;
        }
        var stateAttrs = ['data-status', 'data-state', 'data-conversation-status', 'data-run-state', 'aria-busy'];
        for (var s = 0; s < stateAttrs.length; s++) {
          var sv = (row.getAttribute(stateAttrs[s]) || '').toLowerCase();
          if (sv === 'true' || sv === '1' || /(?:^|[\s_-])(running|streaming|working|generating|thinking|in[_-]?progress|busy)(?:$|[\s_-])/.test(sv)) return true;
        }
        var explicitSel = '[data-testid*="running" i], [data-testid*="spinner" i], [data-testid*="generating" i], [data-testid*="streaming" i], [data-testid*="typing" i], [data-testid*="activity" i], [data-testid*="progress" i], [data-testid*="loading" i], [role="progressbar"], [data-status*="running" i], [data-state*="running" i], [data-running="true"], [aria-busy="true"]';
        var explicit = row.querySelector(explicitSel);
        if (explicit) {
          try { if (visible(explicit)) return true; } catch (e) { return true; }
        }
        var candidateSel = [
          '[class*="animat" i]', '[class*="spin" i]', '[class*="puls" i]', '[class*="bounce" i]',
          '[class*="spinner" i]', '[class*="loading" i]', '[class*="running" i]', '[class*="progress" i]',
          '[class*="indeterminate" i]', '[class*="activity" i]', '[class*="typing" i]', '[class*="thinking" i]',
          'svg'
        ].join(', ');
        var cands = row.querySelectorAll(candidateSel);
        for (var i = 0; i < cands.length && i < 40; i++) {
          var el = cands[i];
          if (!el) continue;
          if (el.closest && el.closest('button, [data-testid="conversation-kebab"]')) continue;
          var r;
          try { r = el.getBoundingClientRect(); } catch (e) { continue; }
          if (!r || r.width < 1 || r.height < 1 || r.width > 48 || r.height > 48) continue;
          try { if (!visible(el)) continue; } catch (e) { continue; }
          if (isBlueUnreadIndicatorLike(el)) continue;
          if (el.tagName && el.tagName.toLowerCase() === 'svg') {
            if (el.querySelector('animate, animateTransform, animateMotion')) return true;
            var circles = el.querySelectorAll('circle');
            if (circles.length === 4) {
              var allTiny = true;
              for (var c = 0; c < circles.length; c++) {
                var cr = circles[c].getBoundingClientRect();
                if (!cr || cr.width < 1 || cr.width > 8 || cr.height < 1 || cr.height > 8) { allTiny = false; break; }
              }
              if (allTiny) return true;
            }
            try {
              var svgAnims = (typeof el.getAnimations === 'function') ? el.getAnimations({ subtree: true }) : [];
              if (svgAnims && svgAnims.length) return true;
            } catch (e) {}
            continue;
          }
          return true;
        }
        // Web Animations API catches hashed CSS-module / keyframe animations on any small row child.
        try {
          if (typeof row.getAnimations === 'function') {
            var anims = row.getAnimations({ subtree: true });
            for (var ai = 0; ai < anims.length; ai++) {
              var anim = anims[ai];
              var target = anim && anim.effect && anim.effect.target;
              if (!target || target.nodeType !== 1) continue;
              if (target.closest && target.closest('button, [data-testid="conversation-kebab"]')) continue;
              var tr = target.getBoundingClientRect();
              if (!tr || tr.width < 1 || tr.height < 1 || tr.width > 48 || tr.height > 48) continue;
              if (isBlueUnreadIndicatorLike(target)) continue;
              return true;
            }
          }
        } catch (e) {}
        // CSS 2x2 dot-grid fallback (four tiny children inside a compact container).
        var gridNodes = row.querySelectorAll('span, div');
        for (var g = 0; g < gridNodes.length && g < 80; g++) {
          var grp = gridNodes[g];
          if (!grp || grp.childElementCount !== 4) continue;
          var gr;
          try { gr = grp.getBoundingClientRect(); } catch (e) { continue; }
          if (!gr || gr.width < 4 || gr.height < 4 || gr.width > 40 || gr.height > 40) continue;
          try { if (!visible(grp)) continue; } catch (e) { continue; }
          if (isBlueUnreadIndicatorLike(grp)) continue;
          var tinyDots = 0;
          for (var d = 0; d < 4; d++) {
            var dot = grp.children[d];
            var dr = dot.getBoundingClientRect();
            if (dr && dr.width >= 1.5 && dr.width <= 8 && dr.height >= 1.5 && dr.height <= 8) tinyDots++;
          }
          if (tinyDots === 4) return true;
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
        var running = detectRowRunning(row);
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
          running: running,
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
        var MODEL_MARK = /opencode|localai|deepseek|iceman|contributor|claude|gpt[- ]?\d|gemini\s+\d|llama|qwen|mistral|model\s+selector/i;
        var ACCOUNT_MENU_HINT = /Google\s+Account|Google\s+One|Manage\s+your\s+Google\s+Account|Sign\s+out|Add\s+another\s+account|Switch\s+account|Your\s+profile/i;
        function inNonAccountArea(el) {
          if (!el || !el.closest) return false;
          return !!el.closest('[role="log"], [data-testid*="conversation" i], [data-testid*="model" i], [data-testid*="composer" i], main, [role="main"]');
        }
        function hasConvoBodyStyle(el) {
          if (!el) return false;
          var cls = String(el.className || '') + ' ' + String(el.id || '');
          if (/\b(?:chat|conversation|message|msg|bubble|markdown|prose|transcript|comment)\b/i.test(cls)) return true;
          try {
            var st = window.getComputedStyle(el);
            var fs = parseFloat(st.fontSize) || 0;
            var lh = st.lineHeight && st.lineHeight !== 'normal' ? parseFloat(st.lineHeight) : 0;
            var txt = normText(el.innerText || el.textContent || '');
            if (fs >= 13 && fs <= 20 && lh >= fs * 1.4 && lh <= fs * 2.4 && txt.length > 240) return true;
          } catch (e) {}
          return false;
        }
        function safeLines(raw, maxLen) {
          var out = [];
          var parts = String(raw || '').split(/\r?\n/);
          for (var i = 0; i < parts.length; i++) {
            var s = normText(parts[i]).slice(0, maxLen);
            if (s && !MODEL_MARK.test(s)) out.push(s);
          }
          return out;
        }
        var accountLines = [];
        var aria = '';
        if (acc && !inNonAccountArea(acc) && !hasConvoBodyStyle(acc)) {
          var accParts = safeLines([acc.getAttribute('aria-label'), acc.getAttribute('title'), acc.innerText || acc.textContent].join('\n'), 240);
          if (accParts.length) {
            aria = accParts.join(' ').slice(0, 240);
            accountLines = accountLines.concat(accParts);
          }
        }
        var gbText = '';
        var gb = document.querySelector('.gb_5');
        if (gb && !inNonAccountArea(gb) && !hasConvoBodyStyle(gb)) {
          var gbParts = safeLines(gb.innerText || gb.textContent || '', 240);
          if (gbParts.length) {
            gbText = gbParts.join(' ').slice(0, 240);
            accountLines = accountLines.concat(gbParts);
          }
        }

        var extraText = '';
        var extraSel = '[role="menuitem"], [role="dialog"], [aria-label*="Google One" i], [data-tooltip*="Google One" i], [data-testid*="google-one" i], [data-testid*="profile" i], .gb_5';
        try {
          var extraEls = document.querySelectorAll(extraSel);
          for (var ei = 0; ei < extraEls.length; ei++) {
            var el = extraEls[ei];
            if (!visible(el) || inNonAccountArea(el) || hasConvoBodyStyle(el)) continue;
            var raw = String((el.innerText || el.textContent || '') + '\n' + (el.getAttribute('aria-label') || '') + '\n' + (el.getAttribute('title') || ''));
            var rawNorm = normText(raw);
            if (!rawNorm || MODEL_MARK.test(rawNorm) || !ACCOUNT_MENU_HINT.test(rawNorm)) continue;
            var lines = raw.split(/\r?\n/);
            var tierLineCount = 0;
            for (var li = 0; li < lines.length; li++) {
              var ln = normText(lines[li]);
              if (ln && /\b(?:Free|Pro|Plus|Ultra|Premium|Standard|Basic|Included|Credits?|\$\d)\b/i.test(ln)) tierLineCount++;
            }
            if (tierLineCount > 3) continue;
            extraText += ' ' + rawNorm.slice(0, 200);
            accountLines = accountLines.concat(safeLines(raw, 200));
          }
        } catch (e) {}
        extraText = normText(extraText);
        var combined = normText(aria + ' ' + gbText + ' ' + extraText);

        var emailMatch = combined.match(/[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/i);
        var email = emailMatch ? emailMatch[0] : '';
        var name = '';
        if (aria) {
          var nm = aria.replace(/^Google Account:\s*/i, '').split(/[\r\n(]/)[0];
          name = normText(nm);
        }
        if (!name && email) name = email.split('@')[0];

        var plan = '';
        var tierSource = 'unknown';
        var pm = accountLines.join(' ').match(/\b(Ultra|Pro(?!ject)|Plus|Enterprise|Team)\b/i);
        if (pm) plan = pm[1].charAt(0).toUpperCase() + pm[1].slice(1).toLowerCase();
        if (!plan) {
          for (var fi = 0; fi < accountLines.length; fi++) {
            var fl = accountLines[fi];
            if (fl.length <= 60 && (/\bFree\s+(?:plan|tier)\b/i.test(fl) || /^(?:Free|Free\s+plan|Free\s+tier)$/i.test(fl))) {
              plan = 'Free';
              break;
            }
          }
        }
        // Google OneBar exposes an active Google membership as “Google membership” without the tier name.
        // Treat it as Google AI Pro when no explicit plan (including Free) was found so the avatar frame renders.
        if (!plan && /Google\s+(?:One\s+)?membership/i.test(combined)) {
          plan = 'Pro';
        }
        if (plan) tierSource = 'account_menu';

        var avatarUrl = '';
        function normalizeAvatar(src) {
          var raw = String(src || '');
          if (!raw.trim()) return '';
          var match = raw.match(/^([a-z][a-z0-9+.-]*):\/\/([^\/?#]*)([^?#]*)(\?[^#]*)?(#.*)?$/i);
          if (!match) return raw;
          var scheme = match[1].toLowerCase();
          if (scheme !== 'http' && scheme !== 'https') return raw;
          var authority = match[2];
          var hostPort = authority.replace(/^.*@/, '');
          var host = hostPort.replace(/:\d+$/, '').toLowerCase();
          if (host !== 'googleusercontent.com' && host.slice(-22) !== '.googleusercontent.com') return raw;
          var path = match[3] || '';
          var query = match[4] || '';
          var hash = match[5] || '';
          var sizeToken = /=s\d+(?:-[a-z0-9._-]+)*$/i;
          if (sizeToken.test(path)) {
            path = path.replace(sizeToken, '=s96-c');
          } else {
            path += '=s96-c';
          }
          if (query) {
            var kept = query.slice(1).split('&').filter(function (part) {
              return part && part.split('=')[0].toLowerCase() !== 'sz';
            });
            query = kept.length ? '?' + kept.join('&') : '';
          }
          return match[1] + '://' + authority + path + query + hash;
        }
        function pickAvatarImg(node, strict) {
          if (!node || !node.querySelectorAll) return null;
          var imgs = node.querySelectorAll('img');
          for (var i = 0; i < imgs.length; i++) {
            if (imgs[i].src && /googleusercontent/i.test(imgs[i].src)) return imgs[i];
          }
          for (var j = 0; j < imgs.length; j++) {
            if (imgs[j].src && /\b(?:profile|avatar)\b/i.test(String(imgs[j].alt || ''))) return imgs[j];
          }
          if (!strict) {
            for (var k = 0; k < imgs.length; k++) {
              if (imgs[k].src) return imgs[k];
            }
          }
          return null;
        }
        var img = null;
        if (acc) {
          img = pickAvatarImg(acc, false);
          if (!img && acc.parentElement) img = pickAvatarImg(acc.parentElement, true);
        }
        if (!img && gb) {
          img = pickAvatarImg(gb, false);
          if (!img && gb.parentElement) img = pickAvatarImg(gb.parentElement, true);
        }
        if (!img) img = document.querySelector('img[src*="googleusercontent"]');
        if (img && img.src) avatarUrl = normalizeAvatar(img.src);

        if (!name && !email && !avatarUrl) return;
        if (name) {
          var fn = name.split(/\s+/)[0] || '';
          if (fn && fn !== userFirstName) userFirstName = fn;
        }
        var payload = JSON.stringify({ name: name, email: email, plan: plan, tierSource: tierSource, avatarUrl: avatarUrl, signedOut: false });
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
          scheduleWebReadyReport();
          return true;
        }
        if (clickConversationRow(id, title)) {
          pendingAction = null;
          sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
          scheduleWebReadyReport();
          return true;
        }
        if (document.querySelector('[data-testid="conversation-list-sidebar"]')) {
          scrollToFindRow(id, function (found) {
            if (found) {
              var a = found.querySelector('a[href]') || found;
              try { a.click(); } catch (e) {}
              pendingAction = null;
              sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
              scheduleWebReadyReport();
            } else if (directUrl) {
              pendingAction = null;
              location.href = directUrl;
              sendPort({ type: 'actionResult', action: 'openConversation', ok: true });
              scheduleWebReadyReport();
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
          scheduleWebReadyReport();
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

    function ensureDefaultRemoteOnNewChat() { /* disabled: no automatic web selector clicks */ }

    function openNewChat() {
      try {
        closeSettingsSheet();
        pendingAction = null;
        var route = getRouteInfo();
        if (route.hasConversationView || route.isPlugins || route.isAutomations || route.isSettings) {
          if (clickBackToHome()) {
            setTimeout(applyMode, 200);
            setTimeout(applyMode, 600);
            scheduleWebReadyReport();
            return true;
          }
        }
        applyMode();
        scheduleWebReadyReport();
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
    function pageBlockSentence(raw, matchIndex, matchLength) {
      try {
        var s = String(raw || '');
        var start = Math.max(0, matchIndex | 0);
        while (start > 0 && !/[.!?。！？\n]/.test(s.charAt(start - 1))) start--;
        var end = Math.max(start, matchIndex | 0) + Math.max(0, matchLength | 0);
        while (end < s.length && !/[.!?。！？\n]/.test(s.charAt(end))) end++;
        if (end < s.length && /[.!?。！？]/.test(s.charAt(end))) end++;
        var sentence = normText(s.slice(start, end));
        if (!sentence) return '';
        return sentence.length > 260 ? sentence.slice(0, 259) + '…' : sentence;
      } catch (e) { return ''; }
    }

    function classifyPageBlockText(rawTitle, rawBody) {
      try {
        var title = String(rawTitle || '');
        var body = String(rawBody || '');
        var raw = title + '\n' + body;
        if (!raw) return null;
        if (raw.length > 20000) raw = raw.slice(0, 20000);
        var m;
        var i;
        var regionPatterns = [
          /not currently available in your (?:location|region|country|area)/i,
          /not available in your (?:location|region|country|area)/i,
          /(?:isn['’]?t|is not|are not) available in your (?:location|region|country|area)/i,
          /not eligible (?:for|to use) antigravity/i,
          /antigravity is (?:not|currently not) available in your/i,
          /unsupported (?:region|country|location)/i,
          /unavailable for legal reasons/i,
          /451\s+unavailable/i,
          /(?:当前|所在|该)地区.{0,12}不支持|暂不支持.{0,8}(?:地区|区域|国家)|此地区.{0,8}(?:不可用|不支持)/i
        ];
        for (i = 0; i < regionPatterns.length; i++) {
          m = raw.match(regionPatterns[i]);
          if (m) {
            var regionMsg = pageBlockSentence(raw, m.index, m[0].length);
            return { kind: 'region', message: regionMsg || normText(title) || '当前地区暂不支持访问 Antigravity' };
          }
        }
        var proxyErr = raw.match(/ERR_[A-Z0-9_]*(?:PROXY|TUNNEL)[A-Z0-9_]*/);
        if (proxyErr) {
          var proxyMsg = pageBlockSentence(raw, proxyErr.index, proxyErr[0].length);
          if (!proxyMsg || proxyMsg.indexOf(proxyErr[0]) === -1) {
            proxyMsg = normText((proxyMsg ? proxyMsg + ' ' : '') + '(' + proxyErr[0] + ')');
          }
          return { kind: 'proxy', message: proxyMsg };
        }
        var proxyPatterns = [
          /proxy (?:connection|server|error|authentication|auth|blocked|refused|failure|required|settings|configuration|access)/i,
          /blocked by (?:a |the )?proxy/i,
          /network proxy/i,
          /网络代理|代理服务器|代理连接失败|代理认证/
        ];
        for (i = 0; i < proxyPatterns.length; i++) {
          m = raw.match(proxyPatterns[i]);
          if (m) {
            var pMsg = pageBlockSentence(raw, m.index, m[0].length) || '网络代理连接失败，请检查系统代理/VPN 设置';
            return { kind: 'proxy', message: pMsg };
          }
        }
        var ratePatterns = [
          /429\s+too many requests/i,
          /too many requests/i,
          /rate limit exceeded/i,
          /your computer or network may be sending automated queries/i
        ];
        for (i = 0; i < ratePatterns.length; i++) {
          m = raw.match(ratePatterns[i]);
          if (m) {
            return { kind: 'rate_limit', message: pageBlockSentence(raw, m.index, m[0].length) || '请求过于频繁（HTTP 429），请稍后重试' };
          }
        }
        var deniedPatterns = [
          /403\s*[.:]?\s*that['’]?s an error/i,
          /error\s+403\b/i,
          /http\s+403\b/i,
          /access denied/i,
          /request blocked/i,
          /you have been blocked/i
        ];
        for (i = 0; i < deniedPatterns.length; i++) {
          m = raw.match(deniedPatterns[i]);
          if (m) {
            var deniedMsg = pageBlockSentence(raw, m.index, m[0].length);
            var deniedRegion = /access denied|request blocked|you have been blocked/i.test(m[0]) && /region|country|location|地区/i.test(raw);
            return { kind: deniedRegion ? 'region' : 'access_denied', message: deniedMsg || '访问被拒绝（HTTP 403）' };
          }
        }
        var serverPatterns = [
          /502\s+bad gateway/i,
          /503\s+service (?:temporarily )?unavailable/i,
          /504\s+gateway time-?out/i,
          /bad gateway/i,
          /gateway time-?out/i,
          /service temporarily unavailable/i
        ];
        for (i = 0; i < serverPatterns.length; i++) {
          m = raw.match(serverPatterns[i]);
          if (m) {
            return { kind: 'server', message: pageBlockSentence(raw, m.index, m[0].length) || '上游服务暂时不可用，请检查网络代理后重试' };
          }
        }
        var authPatterns = [
          /401\s+unauthorized/i,
          /your session has expired/i,
          /sign in to continue/i
        ];
        for (i = 0; i < authPatterns.length; i++) {
          m = raw.match(authPatterns[i]);
          if (m) {
            return { kind: 'auth', message: pageBlockSentence(raw, m.index, m[0].length) || '登录已过期，请重新登录' };
          }
        }
        return null;
      } catch (e) { return null; }
    }

    function detectPageBlock() {
      try {
        if (!IS_OUTER && !IS_IFRAME) return null;
        if (!document.body) return null;
        if (getComposer()) return null;
        if (isElVisible(document.querySelector('[data-testid="conversation-view"]'))) return null;
        if (document.querySelector('[data-testid="conversation-row-sidebar"]')) return null;
        var welcomeEl = document.getElementById('ag-shell-welcome');
        if (welcomeEl && isElVisible(welcomeEl)) return null;
        var rawTitle = document.title || '';
        var rawBody = '';
        try { rawBody = document.body.innerText || ''; } catch (e0) {}
        if (!rawBody) rawBody = document.body.textContent || '';
        return classifyPageBlockText(rawTitle, rawBody);
      } catch (e) { return null; }
    }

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

    function isPlaceholderNode(n) {
      if (!n || n.nodeType !== 1) return false;
      try {
        var tag = String(n.tagName || '');
        var editable = tag === 'TEXTAREA' || tag === 'INPUT' || !!n.isContentEditable;
        if (n.hasAttribute && n.hasAttribute('data-lexical-placeholder')) return true;
        if (!editable && n.hasAttribute && n.hasAttribute('data-placeholder')) return true;
        if (!editable) {
          var t = normText(n.innerText || n.textContent || '');
          if (t && (t === CUSTOM_PLACEHOLDER || /^ask anything/i.test(t))) return true;
        }
      } catch (e) {}
      return false;
    }

    function readEditorCleanText(editor) {
      if (!editor) return '';
      try {
        if (editor.tagName === 'TEXTAREA' || editor.tagName === 'INPUT') return stripInvis(editor.value || '');
        var out = '';
        function walk(node) {
          if (!node) return;
          if (node.nodeType === 3) {
            if (!isPlaceholderNode(node.parentElement)) out += String(node.nodeValue || '');
            return;
          }
          if (node.nodeType !== 1 || isPlaceholderNode(node)) return;
          try {
            var st = window.getComputedStyle(node);
            if (st && (st.display === 'none' || st.visibility === 'hidden')) return;
          } catch (e2) {}
          var kids = node.childNodes;
          for (var i = 0; i < kids.length; i++) walk(kids[i]);
        }
        walk(editor);
        return stripInvis(out);
      } catch (e) { return ''; }
    }

    function extractCanonicalConversationId(v) {
      try {
        var re = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i;
        var a = String(v || '').match(re);
        if (a) return a[0];
        var b = String(location.href || '').match(re);
        return b ? b[0] : '';
      } catch (e) { return ''; }
    }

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
      if (typeof window.__agNativeModelLabel === 'string' && normText(window.__agNativeModelLabel)) {
        return normText(window.__agNativeModelLabel);
      }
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

    function stripNewBadge(s) {
      return normText(s || '').replace(/\s+New$/i, '').trim();
    }

    function cleanWebModelText(el) {
      try {
        return stripNewBadge(selectorFirstLine(el));
      } catch (e) { return ''; }
    }

    function webModelScopes() {
      var scopes = [];
      var sels = ['[data-testid="model-selector-panel"]', '[data-testid="model-selector-scroll-container"]'];
      for (var s = 0; s < sels.length; s++) {
        var els = document.querySelectorAll(sels[s]);
        for (var i = 0; i < els.length; i++) scopes.push(els[i]);
      }
      return scopes;
    }

    function readWebModelEffort(el) {
      try {
        var grp = el.querySelector('[data-testid="model-selector-effort-group"]');
        if (!grp) return '';
        var sib = grp.nextElementSibling;
        if (!sib) {
          sib = grp.nextSibling;
          while (sib && sib.nodeType !== 1) sib = sib.nextSibling;
        }
        return stripNewBadge(sib && (sib.innerText || sib.textContent || '') || '');
      } catch (e) { return ''; }
    }

    function isExcludedWebModelEl(el) {
      var cur = el;
      while (cur && cur.nodeType === 1) {
        var tid = String(cur.getAttribute('data-testid') || '');
        if (tid === 'model-selector-trigger' || tid === 'model-selector-view-usage' ||
            tid === 'model-selector-plan-footer') return true;
        cur = cur.parentNode;
      }
      return false;
    }

    function webModelThinkingLevels(defaultLevel) {
      var levels = [
        { id: 'low', label: 'Low' },
        { id: 'medium', label: 'Medium' },
        { id: 'high', label: 'High' }
      ];
      if (defaultLevel && !/^(low|medium|high)$/i.test(defaultLevel)) {
        levels.push({ id: defaultLevel.toLowerCase(), label: defaultLevel });
      }
      return levels;
    }

    function collectWebModelItems() {
      var out = [];
      var seen = {};
      try {
        var scopes = webModelScopes();
        if (!scopes.length) return out;
        var trigger = document.querySelector('[data-testid="model-selector-trigger"]');
        var nodes = [];
        for (var s = 0; s < scopes.length; s++) {
          var extra = scopes[s].querySelectorAll('[data-testid="model-selector-orchestrator"]');
          var buttons = scopes[s].querySelectorAll('button');
          for (var e = 0; e < extra.length; e++) nodes.push(extra[e]);
          for (var b = 0; b < buttons.length; b++) nodes.push(buttons[b]);
        }
        for (var i = 0; i < nodes.length; i++) {
          var el = nodes[i];
          if (!el || el === trigger || el.disabled || !isElVisible(el)) continue;
          if (isExcludedWebModelEl(el)) continue;
          var tid = String(el.getAttribute('data-testid') || '');
          var isGroup = tid.indexOf('model-selector-effort-group-row') >= 0 ||
            (el.hasAttribute('data-model-base') && !el.hasAttribute('data-model-label'));
          var isOrch = tid === 'model-selector-orchestrator';
          var isItem = tid === 'model-selector-item';
          var hasModelAttr = el.hasAttribute('data-model-base') || el.hasAttribute('data-model-label');
          if (!isGroup && !isOrch && !isItem && !hasModelAttr) continue;
          var display = '';
          if (isGroup) {
            display = stripNewBadge(el.getAttribute('data-model-base'));
          } else if (el.hasAttribute('data-model-label')) {
            display = stripNewBadge(el.getAttribute('data-model-label'));
          } else if (isOrch) {
            display = stripNewBadge(el.getAttribute('data-model-label') || 'Orchestrator') || 'Orchestrator';
          }
          if (!display) display = cleanWebModelText(el);
          if (!display) continue;
          var key = display.toLowerCase();
          if (seen[key]) continue;
          seen[key] = true;
          var defaultLevel = isGroup ? readWebModelEffort(el) : '';
          var levels = isGroup ? webModelThinkingLevels(defaultLevel) : [];
          out.push({
            id: display,
            name: display,
            displayName: display,
            subtitle: '',
            supportsThinking: !!isGroup,
            thinkingLevels: levels,
            defaultThinkingLevel: isGroup ? (defaultLevel ? defaultLevel.toLowerCase() : 'medium') : ''
          });
        }
      } catch (e2) {}
      return out;
    }

    function findWebPanelModelRow(names) {
      try {
        var scopes = webModelScopes();
        if (!scopes.length) return null;
        var trigger = document.querySelector('[data-testid="model-selector-trigger"]');
        var wanted = [];
        for (var w = 0; w < names.length; w++) {
          var name = stripNewBadge(names[w]).toLowerCase();
          if (name) wanted.push(name);
        }
        var nodes = [];
        for (var s = 0; s < scopes.length; s++) {
          var found = scopes[s].querySelectorAll('[data-testid="model-selector-orchestrator"], button');
          for (var f = 0; f < found.length; f++) nodes.push(found[f]);
        }
        for (var pass = 0; pass < 2; pass++) {
          for (var i = 0; i < nodes.length; i++) {
            var el = nodes[i];
            if (!el || el === trigger || el.disabled || !isElVisible(el)) continue;
            if (isExcludedWebModelEl(el)) continue;
            var base = stripNewBadge(el.getAttribute('data-model-base') || '').toLowerCase();
            var label = stripNewBadge(el.getAttribute('data-model-label') || '').toLowerCase();
            var txt = pass === 0 ? (base || label) : cleanWebModelText(el).toLowerCase();
            if (!txt) continue;
            for (var n = 0; n < wanted.length; n++) {
              if (wanted[n] && (txt === wanted[n] || (pass === 0 && (base === wanted[n] || label === wanted[n])))) return el;
            }
          }
        }
      } catch (e) {}
      return null;
    }

    function reportWebModels(force) {
      try {
        if (!isUiOwnerFrame()) return;
        var models = collectWebModelItems();
        var trigger = document.querySelector('[data-testid="model-selector-trigger"]');
        var triggerText = trigger ? normText(selectorFirstLine(trigger)) : '';
        var sig = '';
        for (var i = 0; i < models.length; i++) {
          var lv = models[i].thinkingLevels || [];
          var lids = '';
          for (var k = 0; k < lv.length; k++) lids += lv[k].id + ',';
          sig += models[i].id + '|' + models[i].subtitle + '|' +
            (models[i].supportsThinking ? '1' : '0') + '|' +
            (models[i].defaultThinkingLevel || '') + '|' + lids + '\n';
        }
        if (!models.length) {
          if (!force) return;
          lastWebModelsSig = '';
          sendPort({ type: 'webModels', data: { ok: false, models: [], triggerText: triggerText } });
          return;
        }
        if (!force && sig === lastWebModelsSig) return;
        lastWebModelsSig = sig;
        sendPort({ type: 'webModels', data: { ok: true, models: models, triggerText: triggerText } });
      } catch (e) {}
    }

    function harvestWebModels(force) {
      try {
        if (!isUiOwnerFrame()) return;
        var panelSel = '[data-testid="model-selector-panel"], [data-testid="model-selector-scroll-container"]';
        var panel = document.querySelector(panelSel);
        if (panel && isElVisible(panel)) {
          reportWebModels(force);
          return;
        }
        if (webModelHarvestInFlight) return;
        webModelHarvestInFlight = true;
        if (!clickModelSelector()) {
          webModelHarvestInFlight = false;
          reportWebModels(force);
          return;
        }
        var attempts = 0;
        var poll = setInterval(function () {
          attempts++;
          var p = document.querySelector(panelSel);
          if (!(p && isElVisible(p)) && attempts < 20) return;
          try { clearInterval(poll); } catch (e1) {}
          try {
            reportWebModels(force);
          } finally {
            try { clickModelSelector(); } catch (e3) {}
            try {
              var p2 = document.querySelector(panelSel);
              if (p2 && isElVisible(p2)) closeOpenMenus();
            } catch (e4) {}
            webModelHarvestInFlight = false;
          }
        }, 25);
      } catch (e) {
        webModelHarvestInFlight = false;
      }
    }

    function selectNativeModel(payload) {
      var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
      var label = normText(data.displayName || data.name || data.id || '');
      var targetName = label.toLowerCase();
      var altName = normText(data.name || data.displayName || '').toLowerCase();
      var targetId = normText(data.id || '').toLowerCase();
      var thinkingId = normText(data.thinkingLevel || '').toLowerCase();
      var thinkingLabel = normText(data.thinkingLevelLabel || '').toLowerCase();
      if (label) window.__agNativeModelLabel = label;
      function cleanText(s) { return normText(s || '').toLowerCase(); }
      function itemText(el) { return cleanText(selectorFirstLine(el) || el.getAttribute('aria-label') || ''); }
      function sameItem(txt) {
        if (!txt) return false;
        return (targetName && txt === targetName) || (altName && txt === altName) || (targetId && txt === targetId);
      }
      function isNonModelButton(el) {
        if (!el || el.disabled || el === trigger || isExcludedWebModelEl(el)) return true;
        var tid = String(el.getAttribute('data-testid') || '');
        if (el.getAttribute('role') === 'menuitem' && tid !== 'model-selector-orchestrator' &&
            tid !== 'model-selector-item' &&
            !el.hasAttribute('data-model-base') && !el.hasAttribute('data-model-label') &&
            tid.indexOf('model-selector-effort-group-row') < 0) return true;
        return false;
      }
      function isExcludedEffortOption(el) {
        if (!el || el.disabled || el === trigger || isExcludedWebModelEl(el)) return true;
        var tid = String(el.getAttribute('data-testid') || '');
        if (tid.indexOf('model-selector-effort-group-row') >= 0 ||
            tid === 'model-selector-item' || tid === 'model-selector-orchestrator') return true;
        if (el.hasAttribute('data-model-base') || el.hasAttribute('data-model-label')) return true;
        return false;
      }
      var chosen = null;
      try {
        var trigger = document.querySelector('[data-testid="model-selector-trigger"]');
        if (!trigger) { closeOpenMenus(); return false; }
        trigger.click();
        setTimeout(function () {
          try {
            var webRow = findWebPanelModelRow([targetName, altName, targetId]);
            if (webRow) {
              chosen = webRow;
            } else {
              var menu = document.querySelector('[role="menu"], [role="listbox"], [data-radix-popper-content-wrapper], [data-floating-ui-portal], [data-testid*="model-menu"], [data-testid*="selector-menu"]');
              var scope = menu || document;
              var cands = scope.querySelectorAll('[role="menuitem"], [role="option"], [data-testid*="model-option"], [data-testid*="model-item"], button');
              for (var i = 0; i < cands.length; i++) {
                if (isNonModelButton(cands[i])) continue;
                if (!isElVisible(cands[i])) continue;
                if (sameItem(itemText(cands[i]))) { chosen = cands[i]; break; }
              }
              if (!chosen) {
                for (var j = 0; j < cands.length; j++) {
                  if (isNonModelButton(cands[j])) continue;
                  if (!isElVisible(cands[j])) continue;
                  var txt = itemText(cands[j]);
                  if (txt && ((targetName && txt.indexOf(targetName) >= 0) || (altName && txt.indexOf(altName) >= 0))) {
                    chosen = cands[j];
                    break;
                  }
                }
              }
            }
            if (chosen) { try { chosen.click(); } catch (e3) {} }
            if (chosen && (thinkingId || thinkingLabel)) {
              var attempts = 0;
              var effTimer = setInterval(function () {
                attempts++;
                var hit = null;
                try {
                  var tCands = document.querySelectorAll('[role="menuitem"], [role="option"], button');
                  for (var k = 0; k < tCands.length; k++) {
                    var c = tCands[k];
                    if (isExcludedEffortOption(c) || !isElVisible(c)) continue;
                    var ttxt = stripNewBadge(selectorFirstLine(c)).toLowerCase();
                    var aria = stripNewBadge(c.getAttribute('aria-label')).toLowerCase();
                    if ((thinkingId && (ttxt === thinkingId || aria === thinkingId)) ||
                        (thinkingLabel && (ttxt === thinkingLabel || aria === thinkingLabel ||
                          ttxt.indexOf(thinkingLabel) === 0 || aria.indexOf(thinkingLabel) === 0))) {
                      hit = c;
                      break;
                    }
                  }
                } catch (e5) {}
                if (hit || attempts >= 13) {
                  try { clearInterval(effTimer); } catch (e9) {}
                  try { if (hit) hit.click(); } catch (e4) {}
                  try { closeOpenMenus(); } catch (e10) {}
                }
              }, 40);
            }
          } catch (e6) {}
          finally {
            if ((!thinkingId && !thinkingLabel) || !chosen) closeOpenMenus();
          }
        }, 180);
      } catch (e7) {
        try { closeOpenMenus(); } catch (e8) {}
      }
      return true;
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
        var pageBlock = detectPageBlock();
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
          blockedKind: pageBlock ? pageBlock.kind : '',
          blockedMessage: pageBlock ? pageBlock.message : '',
          isConnecting: connecting,
          welcomeVisible: !!(document.getElementById('ag-shell-welcome') && document.getElementById('ag-shell-welcome').style.display === 'flex'),
          settingsInjected: !!document.querySelector('[data-ag-shell-injected="1"]'),
          mode: currentMode,
          modelName: readCurrentModelName(),
          permissionPreset: readPermissionPreset(),
          hasPermissionsBtn: !!findPermissionsButton(),
          hasComposer: !!getComposer(),
          activeComputerName: readActiveComputerName(),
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

    // ---- Native Conversation Overlay Snapshot (faithful DOM clone) -----------
    var ZWSP = String.fromCharCode(0x200B);
    var NBSP = String.fromCharCode(0xA0);
    var lastConvViewSig = '';
    var lastConvViewSentAt = 0;
    var lastConvViewPlaceholder = '';
    var lastWebReadySig = '', lastWebReadySentAt = 0, lastWebReadyRouteKey = '', webReadyRouteStableSince = Date.now();

    function stripInvis(s) {
      return String(s || '').split(ZWSP).join('').split(NBSP).join(' ');
    }

    function isElVisible(el) {
      if (!el || el.nodeType !== 1) return false;
      try {
        var st = window.getComputedStyle(el);
        if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) === 0) return false;
        var r = el.getBoundingClientRect();
        return !!(r && r.width > 0 && r.height > 0);
      } catch (e) { return false; }
    }

    function isSkippedInline(el) {
      if (!el || el.nodeType !== 1) return true;
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'script' || tag === 'style' || tag === 'button' || tag === 'svg' || tag === 'noscript') return true;
      if (el.hidden) return true;
      try {
        var st = window.getComputedStyle(el);
        if (st && (st.display === 'none' || st.visibility === 'hidden')) return true;
      } catch (e) {}
      if (/\bsr-only\b/.test(String(el.className || ''))) return true;
      return false;
    }

    function pushInlineRun(runs, flags, text) {
      if (!text) return;
      var norm = String(text).replace(/\r\n/g, '\n');
      if (norm.length > 8000) norm = norm.slice(0, 8000);
      if (!norm) return;
      if (!flags.b && !flags.i && !flags.code && !flags.s && !flags.link) {
        var last = runs.length ? runs[runs.length - 1] : null;
        if (last && !last.b && !last.i && !last.code && !last.s && !last.link) {
          last.t += norm;
          return;
        }
      }
      var run = { t: norm };
      if (flags.b) run.b = 1;
      if (flags.i) run.i = 1;
      if (flags.code) run.code = 1;
      if (flags.s) run.s = 1;
      if (flags.link) run.link = flags.link;
      runs.push(run);
    }

    function expandFlags(flags, patch) {
      return {
        b: patch.b || flags.b,
        i: patch.i || flags.i,
        code: patch.code || flags.code,
        s: patch.s || flags.s,
        link: patch.link || flags.link
      };
    }

    function collectInlineRuns(node, runs, flags, skipLists) {
      if (!node || !runs || runs.length > 220) return;
      if (node.nodeType === 3) {
        var txt = stripInvis(node.nodeValue || '');
        txt = txt.replace(/[\r\n\t]+/g, ' ');
        pushInlineRun(runs, flags, txt);
        return;
      }
      if (node.nodeType !== 1) return;
      if (isSkippedInline(node)) return;
      var tag = (node.tagName || '').toLowerCase();
      if (skipLists && (tag === 'ul' || tag === 'ol')) return;
      if (tag === 'br') {
        pushInlineRun(runs, flags, '\n');
        return;
      }
      var next = flags;
      if (tag === 'strong' || tag === 'b') next = expandFlags(flags, { b: true });
      else if (tag === 'em' || tag === 'i') next = expandFlags(flags, { i: true });
      else if (tag === 'del' || tag === 's' || tag === 'strike') next = expandFlags(flags, { s: true });
      else if (tag === 'code' && !flags.code) next = expandFlags(flags, { code: true });
      else if (tag === 'a') {
        var href = node.getAttribute('href') || '';
        if (href && href.length <= 2000 && !/^javascript:/i.test(href)) {
          var abs = href;
          try { abs = new URL(href, location.href).href; } catch (e) {}
          if (/^https?:/i.test(abs) || /^mailto:/i.test(abs)) next = expandFlags(flags, { link: abs });
        }
      }
      var children = node.childNodes || [];
      for (var i = 0; i < children.length; i++) collectInlineRuns(children[i], runs, next, skipLists);
    }

    function trimRuns(runs) {
      if (!runs || !runs.length) return [];
      var out = [];
      for (var i = 0; i < runs.length; i++) {
        var r = runs[i];
        if (r && r.t) out.push(r);
      }
      if (!out.length) return out;
      out[0].t = String(out[0].t).replace(/^\s+/, '');
      var last = out[out.length - 1];
      last.t = String(last.t).replace(/\s+$/, '');
      var cleaned = [];
      for (var j = 0; j < out.length; j++) if (out[j].t) cleaned.push(out[j]);
      return cleaned;
    }

    function collectBlockRuns(el, skipLists) {
      var flags = { b: false, i: false, code: false, s: false, link: '' };
      var runs = [];
      var nodes = el && el.childNodes ? el.childNodes : [];
      for (var i = 0; i < nodes.length; i++) collectInlineRuns(nodes[i], runs, flags, skipLists);
      return trimRuns(runs);
    }

    function parseMarkdownBlocks(container, out, depth) {
      if (!container || !out || out.length > 100 || depth > 6) return;
      var children = container.children || [];
      for (var i = 0; i < children.length && out.length < 110; i++) {
        var el = children[i];
        if (isSkippedInline(el)) continue;
        var tag = (el.tagName || '').toLowerCase();
        if (tag === 'p') {
          var pr = collectBlockRuns(el, false);
          if (pr.length) out.push({ k: 'p', runs: pr });
          continue;
        }
        if (/^h[1-6]$/.test(tag)) {
          var hr = collectBlockRuns(el, false);
          if (hr.length) out.push({ k: 'h', l: parseInt(tag.charAt(1), 10) || 2, runs: hr });
          continue;
        }
        if (tag === 'ul' || tag === 'ol') {
          parseListElement(el, tag === 'ol', depth, out);
          continue;
        }
        if (tag === 'pre') {
          var codeEl = el.querySelector('code') || el;
          var codeText = stripInvis(codeEl.textContent || '');
          codeText = codeText.replace(/\r\n/g, '\n').replace(/[ \t]+\n/g, '\n').replace(/\n+$/, '');
          if (codeText) {
            if (codeText.length > 12000) codeText = codeText.slice(0, 12000) + '...';
            var cls = String(codeEl.className || '') + ' ' + String(el.className || '') + ' ' + String(el.getAttribute('data-language') || '');
            var lm = cls.match(/(?:language-|lang-)([a-zA-Z0-9_+#.-]{1,24})/);
            out.push({ k: 'code', t: codeText, lang: lm ? lm[1] : '' });
          }
          continue;
        }
        if (tag === 'blockquote') {
          var qb = [];
          parseMarkdownBlocks(el, qb, depth + 1);
          if (!qb.length) {
            var qr = collectBlockRuns(el, true);
            if (qr.length) out.push({ k: 'quote', runs: qr });
          } else {
            for (var qi = 0; qi < qb.length && out.length < 110; qi++) {
              var q = qb[qi];
              if (q.k === 'p' || q.k === 'h' || q.k === 'li') out.push({ k: 'quote', runs: q.runs || [] });
              else if (q.k === 'quote') out.push(q);
              else if (q.k === 'code') out.push({ k: 'quote', runs: [{ t: q.t.slice(0, 600), code: 1 }] });
            }
          }
          continue;
        }
        if (tag === 'table') {
          var rows = [];
          var trs = el.querySelectorAll('tr');
          for (var r = 0; r < trs.length && rows.length < 30; r++) {
            var cells = [];
            var tds = trs[r].querySelectorAll('th,td');
            for (var c = 0; c < tds.length && cells.length < 8; c++) {
              cells.push(normText(tds[c].innerText || tds[c].textContent || '').slice(0, 120));
            }
            if (cells.length) rows.push(cells);
          }
          if (rows.length) out.push({ k: 'table', rows: rows });
          continue;
        }
        if (tag === 'hr') { out.push({ k: 'hr' }); continue; }
        if (tag === 'div' || tag === 'section' || tag === 'article' || tag === 'main' || tag === 'figure' || tag === 'details') {
          var hasBlocks = false;
          try { hasBlocks = !!el.querySelector('p,h1,h2,h3,h4,h5,h6,ul,ol,pre,blockquote,table,hr,div'); } catch (e) {}
          if (hasBlocks) parseMarkdownBlocks(el, out, depth + 1);
          else {
            var dr = collectBlockRuns(el, false);
            if (dr.length) out.push({ k: 'p', runs: dr });
          }
          continue;
        }
        if (tag === 'br') continue;
        var ir = collectBlockRuns(el, false);
        if (ir.length) out.push({ k: 'p', runs: ir });
      }
    }

    function parseListElement(listEl, ordered, level, out) {
      if (!listEl || level > 5) return;
      var items = [];
      var kids = listEl.children || [];
      for (var i = 0; i < kids.length; i++) if ((kids[i].tagName || '').toLowerCase() === 'li') items.push(kids[i]);
      var idx = 0;
      for (var j = 0; j < items.length && out.length < 120; j++) {
        var li = items[j];
        if (isSkippedInline(li)) continue;
        idx++;
        var runs = [];
        var flags = { b: false, i: false, code: false, s: false, link: '' };
        var liKids = li.childNodes || [];
        for (var k = 0; k < liKids.length; k++) {
          var kn = liKids[k];
          if (kn && kn.nodeType === 1 && /^(ul|ol)$/i.test(kn.tagName || '')) continue;
          collectInlineRuns(kn, runs, flags, true);
        }
        runs = trimRuns(runs);
        var task = null;
        var cb = li.querySelector ? li.querySelector('input[type="checkbox"]') : null;
        if (cb) task = !!cb.checked;
        else if (/\btask-list-item\b/.test(String(li.className || ''))) task = /\btask-list-item-checked\b/.test(String(li.className || ''));
        if (runs.length || task !== null) {
          var blk = { k: 'li', ord: ordered, lvl: level, idx: idx, runs: runs };
          if (task !== null) blk.task = task ? 1 : 0;
          out.push(blk);
        }
        for (var n = 0; n < liKids.length; n++) {
          var ln = liKids[n];
          if (ln && ln.nodeType === 1 && /^(ul|ol)$/i.test(ln.tagName || '')) {
            parseListElement(ln, (ln.tagName || '').toLowerCase() === 'ol', level + 1, out);
          }
        }
      }
    }

    function extractAgentBlocks(el) {
      var out = [];
      var roots = el.querySelectorAll('[data-markdown-root]');
      for (var i = 0; i < roots.length && out.length < 100; i++) {
        var root = roots[i];
        if (root.closest && root.closest('[data-testid="worked-for-collapsible"], [data-testid="tool-group-collapsible"], [data-testid="changed-files-card"]')) continue;
        if (!isElVisible(root)) continue;
        parseMarkdownBlocks(root, out, 0);
      }
      if (!out.length) {
        var cands = el.querySelectorAll('[class*="leading-relaxed"]');
        for (var j = 0; j < cands.length && out.length < 100; j++) {
          var cand = cands[j];
          if (cand.closest && cand.closest('[data-testid="worked-for-collapsible"], [data-testid="tool-group-collapsible"], [data-testid="changed-files-card"]')) continue;
          if (!isElVisible(cand)) continue;
          parseMarkdownBlocks(cand, out, 0);
          if (out.length) break;
        }
      }
      return out.slice(0, 100);
    }

    function extractTimestamp(el) {
      var spans = el.querySelectorAll('span');
      for (var i = spans.length - 1; i >= 0; i--) {
        var s = spans[i];
        if (s.closest && s.closest('[data-markdown-root], [data-testid="worked-for-collapsible"], [data-testid="tool-group-collapsible"], [data-testid="changed-files-card"]')) continue;
        if (!isElVisible(s)) continue;
        var t = normText(s.textContent || '');
        if (TIME_TOKEN_RE.test(t)) return t.slice(0, 24);
      }
      return '';
    }

    function cleanToolTitle(txt) {
      var lines = String(txt || '').split(/\r?\n/).map(function (x) { return normText(x); }).filter(Boolean);
      var cleaned = [];
      var elapsed = '';
      for (var i = 0; i < lines.length; i++) {
        var line = lines[i];
        if (i === 0 && /^(?:agent working|thinking|working)$/i.test(line)) continue;
        if (/^(?:\d+\s*[smhd]\s*)+$/i.test(line)) { elapsed = line; continue; }
        cleaned.push(line);
      }
      var title = cleaned.join(' · ').replace(/\s*(?:\d+\s*[smhd]\s*)+$/i, '').trim();
      return { title: title.slice(0, 160), elapsed: elapsed.slice(0, 20) };
    }

    function extractChangedCards(el) {
      var arr = [];
      var cards = el.querySelectorAll('[data-testid="changed-files-card"]');
      for (var i = 0; i < cards.length && arr.length < 8; i++) {
        var c = cards[i];
        if (!isElVisible(c)) continue;
        var header = c.querySelector('[data-testid="changed-files-card-header"]') || c;
        var raw = normText((header.innerText || header.textContent || '').replace(/\n+/g, ' '));
        if (!raw) continue;
        var filesLabel = '', added = '', removed = '';
        var fm = raw.match(/(\d+)\s+files?\s+changed/i);
        if (fm) filesLabel = fm[1] + ' file' + (fm[1] === '1' ? '' : 's') + ' changed';
        if (!filesLabel) filesLabel = raw.replace(/\s*(\+\d[\d,]*|-\d[\d,]*|Review).*$/i, '').trim().slice(0, 60) || raw.slice(0, 60);
        var am = raw.match(/\+\d[\d,]*/);
        if (am) added = am[0];
        var rm = raw.match(/(?:^|\s)-\d[\d,]*/);
        if (rm) removed = rm[0].trim();
        var review = c.querySelector('[data-testid="changed-files-card-review"]');
        arr.push({ files: filesLabel.slice(0, 70), added: added, removed: removed, hasReview: !!review });
      }
      return arr;
    }

    function parseUserMessage(el) {
      var content = el.querySelector('[data-testid="user-message-content"]') || el.querySelector('[data-testid="user-message-bubble"]') || el;
      var text = stripInvis(content.innerText || content.textContent || '').replace(/\r\n/g, '\n').trim();
      if (text.length > 6000) text = text.slice(0, 6000) + '…';
      var actions = el.querySelector('[data-testid="user-message-actions"]');
      var time = '';
      if (actions) {
        var spans = actions.querySelectorAll('span');
        for (var i = 0; i < spans.length; i++) {
          var t = normText(spans[i].textContent || '');
          if (TIME_TOKEN_RE.test(t)) { time = t.slice(0, 24); break; }
        }
      }
      var revertBtn = actions ? actions.querySelector('[data-testid="revert-button"]') : null;
      if (!revertBtn) {
        try { revertBtn = el.querySelector('[data-testid="revert-button"]'); } catch (e) {}
      }
      return { role: 'user', text: text, time: time, rv: revertBtn ? 1 : 0 };
    }

    var agStepsCache = typeof WeakMap === 'function' ? new WeakMap() : null;

    function getFiberForEl(el) {
      try {
        for (var k in el) {
          if (k.indexOf('__reactFiber$') === 0 || k.indexOf('__reactInternalInstance$') === 0) return el[k];
        }
      } catch (e) {}
      return null;
    }

    function stepsFromFiberProps(p) {
      if (!p || typeof p !== 'object') return null;
      try {
        if (p.container && Array.isArray(p.container.agentSteps) && p.container.agentSteps.length) return p.container.agentSteps;
        if (p.node && Array.isArray(p.node.groups)) {
          for (var i = 0; i < p.node.groups.length; i++) {
            var g = p.node.groups[i];
            if (g && Array.isArray(g.steps) && g.steps.length) return g.steps;
          }
        }
        if (Array.isArray(p.steps) && p.steps.length && p.steps[0] && p.steps[0].step) return p.steps;
        if (p.segment && Array.isArray(p.segment.steps) && p.segment.steps.length) return p.segment.steps;
      } catch (e) {}
      return null;
    }

    function findAgentSteps(el) {
      var fiber = getFiberForEl(el);
      if (!fiber) return [];
      var cur = fiber, depth = 0;
      while (cur && depth < 18) {
        var found = stepsFromFiberProps(cur.memoizedProps);
        if (found) return found;
        cur = cur.return; depth++;
      }
      var q = [];
      try { if (fiber.child) q.push(fiber.child); } catch (e) {}
      var seen = typeof Set === 'function' ? new Set() : null;
      var visited = 0;
      while (q.length && visited < 320) {
        var f = q.shift(); visited++;
        if (!f || (seen && seen.has(f))) continue;
        if (seen) seen.add(f);
        var found2 = stepsFromFiberProps(f.memoizedProps);
        if (found2) return found2;
        try { if (f.child) q.push(f.child); if (f.sibling) q.push(f.sibling); } catch (e) {}
      }
      return [];
    }

    function basenamePath(p) {
      var s = String(p || '').replace(/\\/g, '/').replace(/\/+$/, '');
      var i = s.lastIndexOf('/');
      return i >= 0 ? s.slice(i + 1) : s;
    }

    function formatStepPart(tp) {
      var part = tp && (tp.part || tp);
      if (!part) return { text: '', file: '' };
      var c = part.case || '';
      var v = part.value;
      if (c === 'text') return { text: String(v || ''), file: '' };
      if (c === 'file' || c === 'fileDiff' || c === 'file_diff') {
        var o = v && typeof v === 'object' ? v : null;
        var uri = o ? (o.uri || o.filePath || o.path || o.uriPath || '') : (typeof v === 'string' ? v : '');
        var nm = basenamePath(uri);
        var sl = o ? Number(o.startLine || 0) : 0;
        var el = o ? Number(o.endLine || 0) : 0;
        var lbl = nm || String(uri || '').slice(0, 80);
        if (lbl && sl > 0) lbl += '#L' + sl + (el > 0 && el !== sl ? '-' + el : '');
        return { text: lbl, file: String(uri || lbl) };
      }
      if (typeof v === 'string') return { text: v, file: '' };
      if (v && typeof v === 'object') {
        var u = v.uri || v.filePath || v.path || '';
        if (u) return { text: basenamePath(u), file: String(u) };
      }
      return { text: '', file: '' };
    }

    function joinStepTokens(tokens) {
      var out = '';
      for (var i = 0; i < tokens.length; i++) {
        var tk = String(tokens[i] || '').trim();
        if (!tk) continue;
        if (!out) out = tk;
        else if (/[\s\/\-_(\[:#]$/.test(out) || /^[\s.,:;)\]\-\/#]/.test(tk)) out += tk;
        else out += ' ' + tk;
      }
      return out.replace(/\s+/g, ' ').trim();
    }

    function clipWorkText(s, n) {
      s = String(s || '').replace(/\r\n/g, '\n').trim();
      if (s.length <= n) return s;
      return s.slice(0, n).replace(/\s+$/, '') + '…';
    }

    function clipWorkTail(s, n) {
      s = String(s || '').replace(/\r\n/g, '\n').trim();
      if (s.length <= n) return s;
      return '…\n' + s.slice(s.length - n).replace(/^\s+/, '');
    }

    function summarizeAggKeys(keys) {
      var parts = [];
      if (keys.files) parts.push('Explored files');
      if (keys.terminal) parts.push('ran commands');
      if (keys.edits) parts.push('edited files');
      if (keys.actions) parts.push('ran actions');
      if (keys.tasks) parts.push('checked tasks');
      if (!parts.length && keys.other) parts.push('ran operations');
      if (!parts.length) parts.push('completed operations');
      var s = parts.join(', ');
      return s.charAt(0).toUpperCase() + s.slice(1);
    }

    function extractWorkStep(step, maxDetail, budget) {
      var sr = null;
      try { sr = step && step.step && step.step.value && step.step.value.result && step.step.value.result.stepRenderInfo; } catch (e) {}
      if (!sr || sr.hidden) return null;
      var prefix = String(sr.titlePrefix || '').trim();
      var editKind = /creat|new|add/i.test(prefix) ? 'Created' : (/edit|modif|chang|updat|writ/i.test(prefix) ? 'Edited' : (prefix || 'Edited'));
      var tokens = [], files = [], edits = [], stepDiff = '';
      var parts = sr.titleParts || [];
      for (var i = 0; i < parts.length; i++) {
        var fp = formatStepPart(parts[i]);
        if (fp.text) tokens.push(fp.text);
        if (fp.file) files.push(fp.file);
        try {
          var partObj = parts[i] && (parts[i].part || parts[i]);
          var pc = String((partObj && partObj.case) || '');
          var pv = partObj && partObj.value;
          if ((pc === 'file' || pc === 'fileDiff' || pc === 'file_diff') && pv && typeof pv === 'object') {
            var puri = String(pv.uri || pv.filePath || pv.path || pv.uriPath || '').trim();
            if (puri) {
              var ds = pv.diffStats || pv.diff_stats || null;
              var pa = ds ? Number(ds.additions || ds.added || 0) : Number(pv.additions || pv.added || 0);
              var pd = ds ? Number(ds.deletions || ds.deleted || ds.removed || 0) : Number(pv.deletions || pv.deleted || pv.removed || 0);
              var pDiff = typeof pv.diff === 'string' ? pv.diff : (typeof pv.patch === 'string' ? pv.patch : '');
              edits.push({ p: puri, n: basenamePath(puri), a: isNaN(pa) ? 0 : pa, d: isNaN(pd) ? 0 : pd, k: editKind });
              if (pDiff && pDiff.length > stepDiff.length) stepDiff = pDiff;
            }
          }
        } catch (e) {}
      }
      var body = joinStepTokens(tokens);
      var label = '';
      if (prefix && body) {
        label = /[\s\/\-_(\[:#]$/.test(prefix) || /^[\s.,:;)\]\-#]/.test(body) ? prefix + body : prefix + ' ' + body;
      } else {
        label = prefix || body;
      }
      var tool = '';
      try {
        var tc = step.metadata && step.metadata.toolCall;
        if (tc && tc.name) tool = String(tc.name);
      } catch (e) {}
      if (!label) label = tool || 'Operation';
      var out = { l: clipWorkText(label, 140) };
      if (step.status === 2 || /^(?:Running|Executing|Working|Thinking)\b/i.test(prefix)) out.r = 1;
      var agg = String(sr.aggregationKey || '');
      if (agg) out.k = agg;
      if (tool) out.n = tool;
      var cmds = [], outs = [], cwd = '', exit = 0, mds = [];
      var srMd = typeof sr.markdown === 'string' ? sr.markdown.trim() : '';
      if (srMd) mds.push(srMd);
      var cbs = sr.contentBlocks || [];
      for (var j = 0; j < cbs.length; j++) {
        var blk = cbs[j] && (cbs[j].block || cbs[j]);
        if (!blk) continue;
        var bc = blk.case || '';
        var bv = blk.value;
        if (bc === 'terminal' && bv && typeof bv === 'object') {
          if (bv.command) cmds.push(String(bv.command).trim());
          if (bv.cwd) cwd = String(bv.cwd);
          if (typeof bv.output === 'string' && bv.output.trim()) outs.push(bv.output);
          var ec = Number(bv.exitCode || 0);
          if (!isNaN(ec) && ec !== 0) exit = ec;
        } else if (bc === 'markdown') {
          var mv = typeof bv === 'string' ? bv : (bv && typeof bv === 'object' ? (bv.markdown || bv.text || bv.content || '') : '');
          if (mv && String(mv).trim()) mds.push(String(mv).trim());
        } else if (bc === 'file' || bc === 'diff' || bc === 'fileDiff' || bc === 'file_diff') {
          if (bv && typeof bv === 'object') {
            var fu = String(bv.uri || bv.filePath || bv.path || '').trim();
            if (fu) {
              files.push(fu);
              var fds = bv.diffStats || bv.diff_stats || null;
              var fa = fds ? Number(fds.additions || fds.added || 0) : Number(bv.additions || bv.added || 0);
              var fd = fds ? Number(fds.deletions || fds.deleted || fds.removed || 0) : Number(bv.deletions || bv.deleted || bv.removed || 0);
              edits.push({ p: fu, n: basenamePath(fu), a: isNaN(fa) ? 0 : fa, d: isNaN(fd) ? 0 : fd, k: editKind });
            }
            var bDiff = typeof bv.diff === 'string' ? bv.diff : (typeof bv.patch === 'string' ? bv.patch : (typeof bv.content === 'string' ? bv.content : ''));
            if (bDiff && bDiff.length > stepDiff.length) stepDiff = bDiff;
          }
        }
      }
      if (cmds.length) out.c = clipWorkText(cmds.join('\n'), 240);
      if (outs.length && budget.v > 0) {
        var clipO = clipWorkText(outs.join('\n\n'), maxDetail);
        out.o = clipO;
        budget.v -= clipO.length;
      }
      if (cwd) out.w = clipWorkText(cwd, 160);
      if (exit) out.x = exit;
      if (files.length) {
        var uniq = [];
        for (var fi = 0; fi < files.length && uniq.length < 6; fi++) {
          if (files[fi] && uniq.indexOf(files[fi]) < 0) uniq.push(files[fi]);
        }
        if (uniq.length) out.f = clipWorkText(uniq.join('\n'), 280);
      }
      if (edits.length) {
        var dedupEdits = [];
        for (var ei = 0; ei < edits.length && dedupEdits.length < 6; ei++) {
          var ed = edits[ei];
          var dupEd = false;
          for (var ej = 0; ej < dedupEdits.length; ej++) {
            if (dedupEdits[ej].p === ed.p) {
              dedupEdits[ej].a = Math.max(dedupEdits[ej].a, ed.a);
              dedupEdits[ej].d = Math.max(dedupEdits[ej].d, ed.d);
              dupEd = true; break;
            }
          }
          if (!dupEd) dedupEdits.push(ed);
        }
        if (cwd) {
          for (var ew = 0; ew < dedupEdits.length; ew++) {
            if (!dedupEdits[ew].w) dedupEdits[ew].w = clipWorkText(cwd, 160);
          }
        }
        out.ed = dedupEdits;
      }
      if (stepDiff) out.df = clipWorkText(stepDiff, 2400);
      if (mds.length && budget.v > 0) {
        var uniqMd = [];
        for (var mi = 0; mi < mds.length; mi++) {
          var mdv = String(mds[mi] || '').trim();
          if (!mdv) continue;
          var dup = false;
          for (var uj = 0; uj < uniqMd.length; uj++) {
            if (uniqMd[uj] === mdv || uniqMd[uj].indexOf(mdv) >= 0 || mdv.indexOf(uniqMd[uj]) >= 0) { dup = true; break; }
          }
          if (!dup) uniqMd.push(mdv);
        }
        var joinedMd = uniqMd.join('\n\n');
        if (joinedMd) {
          var clipM = clipWorkText(joinedMd, Math.min(maxDetail, budget.v));
          out.m = clipM;
          budget.v -= clipM.length;
        }
      }
      return out;
    }

    function buildWorkFromSteps(steps, depthFromEnd) {
      if (!steps || !steps.length) return null;
      var detailed = depthFromEnd <= 3;
      var thinkLimit = depthFromEnd === 0 ? 4000 : (detailed ? 1400 : 450);
      var maxSteps = depthFromEnd === 0 ? 70 : (detailed ? 28 : 14);
      var maxDetail = depthFromEnd === 0 ? 800 : (detailed ? 380 : 160);
      var budget = { v: depthFromEnd === 0 ? 7000 : (detailed ? 2200 : 650) };
      var thunks = [], lastTh = '', thinkSec = 0, keys = {}, genericSteps = [];
      for (var i = 0; i < steps.length; i++) {
        var s = steps[i];
        var c = s && s.step && s.step.case;
        if (c === 'plannerResponse') {
          var v = s.step.value || {};
          var th = typeof v.thinking === 'string' ? v.thinking.trim() : '';
          if (th) {
            if (lastTh && th === lastTh) {
            } else if (lastTh && th.length > lastTh.length && th.indexOf(lastTh) >= 0) {
              thunks[thunks.length - 1] = th;
              lastTh = th;
            } else if (lastTh && lastTh.indexOf(th) >= 0) {
            } else {
              thunks.push(th);
              lastTh = th;
            }
          }
          var d = v.thinkingDuration;
          if (d) {
            var secs = Number(d.seconds || 0) + Number(d.nanos || 0) / 1e9;
            if (!isNaN(secs) && secs > 0) thinkSec += secs;
          }
        } else if (c === 'generic') {
          var sr = null;
          try { sr = s.step.value && s.step.value.result && s.step.value.result.stepRenderInfo; } catch (e) {}
          if (!sr || sr.hidden) continue;
          genericSteps.push(s);
          var ak = String(sr.aggregationKey || '');
          if (ak === 'files') keys.files = 1;
          else if (ak === 'terminal') keys.terminal = 1;
          else if (ak === 'edits') keys.edits = 1;
          else if (ak === 'actions') keys.actions = 1;
          else if (ak === 'tasks') keys.tasks = 1;
          else if (ak) keys.other = 1;
        }
      }
      var thinking = '';
      if (thunks.length) thinking = clipWorkTail(thunks.join('\n\n'), thinkLimit);
      var work = {};
      if (thinking) work.thinking = thinking;
      if (thinkSec > 0.5) work.thinkingSec = Math.round(thinkSec);
      if (genericSteps.length) {
        var outSteps = [];
        if (genericSteps.length <= maxSteps) {
          for (var gi = 0; gi < genericSteps.length; gi++) {
            var ex = extractWorkStep(genericSteps[gi], maxDetail, budget);
            if (ex) outSteps.push(ex);
          }
        } else {
          var head = Math.min(6, maxSteps - 1);
          var tail = maxSteps - head;
          var omitted = genericSteps.length - maxSteps;
          for (var hi = 0; hi < head; hi++) {
            var exh = extractWorkStep(genericSteps[hi], maxDetail, budget);
            if (exh) outSteps.push(exh);
          }
          outSteps.push({ sep: 1, l: '… ' + omitted + ' earlier operations' });
          for (var ti = genericSteps.length - tail; ti < genericSteps.length; ti++) {
            var ext = extractWorkStep(genericSteps[ti], maxDetail, budget);
            if (ext) outSteps.push(ext);
          }
        }
        work.groups = [{ title: summarizeAggKeys(keys), steps: outSteps }];
      }
      return (work.thinking || work.thinkingSec || work.groups) ? work : null;
    }

    function getWorkForResponse(el, depthFromEnd) {
      try {
        depthFromEnd = depthFromEnd || 0;
        var fiber = getFiberForEl(el);
        var cached = fiber && agStepsCache ? agStepsCache.get(fiber) : null;
        if (cached && depthFromEnd > 0 && cached.depth === depthFromEnd && cached.work) return cached.work;
        var steps = findAgentSteps(el);
        if (!steps.length) return cached && cached.work ? cached.work : null;
        var first = steps[0], last = steps[steps.length - 1];
        var sig = steps.length + ':' + (first && first.status) + ':' + (last && last.status);
        if (cached && depthFromEnd > 0 && cached.depth === depthFromEnd && cached.sig === sig && cached.work) return cached.work;
        var work = buildWorkFromSteps(steps, depthFromEnd);
        if (fiber && agStepsCache) agStepsCache.set(fiber, { sig: sig, depth: depthFromEnd, work: work });
        return work;
      } catch (e) { return null; }
    }

    function parseAgentResponse(el, depthFromEnd) {
      var msg = { role: 'assistant', blocks: [], cards: [], workedFor: '', time: '', tools: [] };
      var work = getWorkForResponse(el, depthFromEnd || 0);
      if (work) msg.work = work;
      var wf = el.querySelector('[data-testid="worked-for-collapsible"]');
      if (wf && isElVisible(wf)) {
        var sp = wf.querySelector('span');
        msg.workedFor = normText((sp && (sp.innerText || sp.textContent)) || wf.innerText || '').slice(0, 60);
      }
      var tgNodes = el.querySelectorAll('[data-testid="tool-group-collapsible"]');
      for (var ti = 0; ti < tgNodes.length && ti < 6; ti++) {
        var tg = tgNodes[ti];
        if (!isElVisible(tg)) continue;
        var info = cleanToolTitle(tg.innerText || tg.textContent || '');
        var elNode = tg.querySelector('[data-testid="tool-group-elapsed"]');
        if (elNode && isElVisible(elNode)) {
          var et = normText(elNode.innerText || elNode.textContent || '').slice(0, 20);
          if (et) info.elapsed = et;
        }
        if (info.title && !work) msg.tools.push(info.title);
        msg._tg = true;
        if (info.title) msg._workingTitle = info.title;
        if (info.elapsed) msg._workingElapsed = info.elapsed;
      }
      msg.blocks = extractAgentBlocks(el);
      msg.cards = extractChangedCards(el);
      msg.time = extractTimestamp(el);
      return msg;
    }

    function selectorFirstLine(el) {
      try {
        var raw = String(el && (el.innerText || el.textContent) || '');
        var lines = raw.split(/\r?\n/);
        for (var i = 0; i < lines.length; i++) {
          var ln = normText(lines[i]);
          if (ln) return ln;
        }
        return normText(el && el.getAttribute && el.getAttribute('aria-label') || '');
      } catch (e) { return ''; }
    }

    function findBranchTrigger() {
      try {
        var sels = [
          '[data-testid="branch-selector-trigger"]',
          '[data-testid*="branch-selector-trigger"]',
          '[data-testid*="branch-selector"] [data-testid*="trigger"]',
          '[data-testid="branch-trigger"]',
          '[data-testid*="branch-trigger"]',
          '[data-testid="branch-selector"]',
          'button[aria-label*="branch" i]',
          '[role="button"][aria-label*="branch" i]'
        ];
        for (var s = 0; s < sels.length; s++) {
          var list = document.querySelectorAll(sels[s]);
          for (var i = 0; i < list.length; i++) {
            var el = list[i];
            if (!isElVisible(el)) continue;
            if (el.closest && el.closest('[role="menu"], [role="listbox"]')) continue;
            if (el.getAttribute('role') === 'menu') continue;
            if (/item|option/i.test(String(el.getAttribute('data-testid') || ''))) continue;
            return el;
          }
        }
      } catch (e) {}
      return null;
    }

    function readNewChatSelectors(menusOpen) {
      try {
        var deviceName = readActiveComputerName();
        var loc = document.querySelector('[data-testid="location-selector-trigger"]');
        var proj = document.querySelector('[data-testid="project-selector-trigger"]');
        var br = findBranchTrigger();
        var out = {
          hasLocation: !!loc,
          hasProject: !!proj,
          hasBranch: !!br,
          machineKind: 'remote',
          machineLabel: 'Remote',
          projectLabel: 'No Project',
          selectedBranch: 'main',
          machines: [
            { id: 'remote', label: 'Remote', subtitle: 'Runs in a cloud environment', kind: 'remote' },
            { id: 'this', label: deviceName || 'This Computer', subtitle: 'Runs on this machine', kind: 'this' }
          ],
          sshHosts: [],
          projects: [{ id: '', label: 'No Project' }],
          branches: ['main']
        };
        if (loc) {
          var kind = normText(loc.getAttribute('data-location-kind') || '').toLowerCase();
          var rawLbl = selectorFirstLine(loc);
          var lbl = normText(loc.getAttribute('data-location-label') || rawLbl);
          var isRemote = kind === 'cloud' || kind === 'remote' || /^(cloud|remote)$/i.test(lbl) || /^remote\b/i.test(lbl);
          var isThis = kind === 'this' || kind === 'computer' || kind === 'local' || /^(this computer|this|computer|local)$/i.test(lbl) || (deviceName && lbl.toLowerCase() === deviceName.toLowerCase());
          if (isRemote) {
            out.machineKind = 'remote';
            out.machineLabel = 'Remote';
          } else if (isThis) {
            out.machineKind = 'this';
            out.machineLabel = deviceName || 'This Computer';
          } else if (kind === 'ssh' || /^ssh:/i.test(kind) || /^ssh\b/i.test(lbl)) {
            var sname = lbl.replace(/^ssh(?::|\s+host)?\s*/i, '').trim();
            out.machineKind = 'ssh';
            out.machineLabel = sname || lbl;
            if (sname && !out.sshHosts.some(function (x) { return x.label === sname; })) {
              out.sshHosts.push({ id: 'ssh:' + sname, label: sname, subtitle: 'Connect via SSH', kind: 'ssh' });
            }
          } else if (lbl) {
            out.machineKind = kind || 'machine';
            out.machineLabel = lbl;
            out.machines.push({ id: 'machine:' + lbl, label: lbl, kind: 'machine' });
          }
        }
        if (menusOpen) {
          var mEls = document.querySelectorAll('[data-testid="location-cloud"], [data-testid="location-remote"], [data-testid="location-this"], [data-testid="location-this-computer"], [data-testid="location-machine"], [data-testid="location-selector-peer-list"] button, [data-testid*="location-selector"] [role="menuitem"]');
          for (var mi = 0; mi < mEls.length; mi++) {
            var mel = mEls[mi];
            if (!isElVisible(mel)) continue;
            var tid = mel.getAttribute('data-testid') || '';
            var ml = selectorFirstLine(mel);
            var sub = normText(mel.getAttribute('data-subtitle') || '');
            if (!sub) {
              var rawM = String(mel.innerText || mel.textContent || '').split(/\r?\n/);
              for (var sl = 1; sl < rawM.length; sl++) {
                var candSub = normText(rawM[sl]);
                if (candSub) { sub = candSub; break; }
              }
            }
            var lowM = ml.toLowerCase();
            if (tid === 'location-cloud' || tid === 'location-remote' || /^(remote|cloud)$/.test(lowM)) {
              out.machines[0] = { id: 'remote', label: 'Remote', subtitle: sub || 'Runs in a cloud environment', kind: 'remote' };
              continue;
            }
            if (tid === 'location-this' || tid === 'location-this-computer' || /^(this computer|this|computer|local)$/.test(lowM) || (deviceName && lowM === deviceName.toLowerCase())) {
              out.machines[1] = { id: 'this', label: deviceName || 'This Computer', subtitle: sub || 'Runs on this machine', kind: 'this' };
              continue;
            }
            if (!ml) continue;
            var isSsh = /ssh/i.test(tid) || /^ssh\b/i.test(ml) || /^ssh:/i.test(ml);
            if (isSsh) {
              var sh = ml.replace(/^ssh(?:\s+host)?[:\s-]*/i, '').trim();
              if (sh && out.sshHosts.length < 12 && !out.sshHosts.some(function (x) { return x.label === sh; })) {
                out.sshHosts.push({ id: 'ssh:' + sh, label: sh, subtitle: sub || 'Connect via SSH', kind: 'ssh' });
              }
              continue;
            }
            if (/^(worktree|new project|clone from)/i.test(ml)) continue;
            if (deviceName && ml.toLowerCase() === deviceName.toLowerCase()) continue;
            if (out.machines.length < 12 && !out.machines.some(function (x) { return x.label === ml; })) {
              out.machines.push({ id: 'machine:' + ml, label: ml, subtitle: sub, kind: 'machine' });
            }
          }
          var sshEls = document.querySelectorAll('[data-testid*="ssh"] [role="menuitem"], [data-testid*="ssh-host"], [data-testid*="ssh"] button, [data-testid="location-ssh"], [data-testid="location-ssh-host"]');
          for (var si = 0; si < sshEls.length; si++) {
            var selEl = sshEls[si];
            if (!isElVisible(selEl)) continue;
            var stid = selEl.getAttribute('data-testid') || '';
            if (/^location-ssh$/i.test(stid)) continue;
            var slbl = selectorFirstLine(selEl);
            if (!slbl || /^(?:ssh(?:\s+host)?|connect via ssh)$/i.test(slbl)) continue;
            var sraw = String(selEl.innerText || selEl.textContent || '').split(/\r?\n/);
            var ssub = '';
            for (var s2 = 1; s2 < sraw.length; s2++) {
              var sline = normText(sraw[s2]);
              if (sline) { ssub = sline; break; }
            }
            if (out.sshHosts.length < 12 && !out.sshHosts.some(function (x) { return x.label === slbl; })) {
              out.sshHosts.push({ id: 'ssh:' + slbl, label: slbl, subtitle: ssub || 'Connect via SSH', kind: 'ssh' });
            }
          }
        }
        if (proj) {
          var ptxt = normText(proj.innerText || proj.textContent || '');
          var pa = normText(proj.getAttribute('aria-label') || '');
          var cur = ptxt;
          var cm = pa.match(/current:\s*(.+)$/i);
          if (cm) cur = normText(cm[1]) || cur;
          out.projectLabel = cur || 'No Project';
          if (!/^no project$/i.test(out.projectLabel)) {
            var curId = proj.getAttribute('data-project-selection') === 'standalone' ? '' : out.projectLabel;
            if (curId) {
              out.projects.push({ id: curId, label: out.projectLabel });
            } else {
              out.projectLabel = 'No Project';
            }
          }
        }
        if (menusOpen) {
          var pEls = document.querySelectorAll('[data-testid="project-selector-item"], [data-testid="project-selector-no-project"], [data-testid*="project-selector"] [role="menuitem"]');
          for (var pi = 0; pi < pEls.length && out.projects.length < 40; pi++) {
            if (!isElVisible(pEls[pi])) continue;
            var pl = selectorFirstLine(pEls[pi]);
            if (!pl) continue;
            if (/^(?:new project|clone from remote|project settings)/i.test(pl)) continue;
            var isNo = pEls[pi].getAttribute('data-testid') === 'project-selector-no-project' || /^no project$/i.test(pl);
            var pid = isNo ? '' : pl;
            var plbl = isNo ? 'No Project' : pl;
            if (!out.projects.some(function (x) { return x.id === pid && x.label === plbl; })) {
              out.projects.push({ id: pid, label: plbl });
            }
          }
        }
        if (br) {
          var braw = normText(br.getAttribute('data-branch-name') || br.getAttribute('data-branch') || selectorFirstLine(br));
          braw = braw.replace(/^branch[:\s]*/i, '').trim();
          if (braw && !/^select branch$/i.test(braw)) {
            out.selectedBranch = braw;
            if (out.branches.indexOf(braw) < 0) out.branches.push(braw);
          }
        }
        if (menusOpen) {
          var bEls = document.querySelectorAll('[data-testid="branch-selector-item"], [data-testid*="branch-selector-item"], [data-testid*="branch-item"], [data-testid*="branch-selector"] [role="menuitem"], [data-testid*="branch-menu"] [role="menuitem"]');
          for (var bi = 0; bi < bEls.length; bi++) {
            var bel = bEls[bi];
            if (!isElVisible(bel)) continue;
            var bl = selectorFirstLine(bel).replace(/^branch[:\s]*/i, '').trim();
            if (!bl || /worktree|new branch|create/i.test(bl)) continue;
            if (out.branches.length < 40 && out.branches.indexOf(bl) < 0) out.branches.push(bl);
          }
          if (out.branches.length <= 1) {
            var generic = document.querySelectorAll('[role="menuitem"]');
            for (var gi = 0; gi < generic.length; gi++) {
              var gel = generic[gi];
              if (!isElVisible(gel)) continue;
              var gl = selectorFirstLine(gel);
              if (!gl || /worktree|project|clone|settings|ssh/i.test(gl)) continue;
              if (gl === 'main' || gl.indexOf('/') >= 0) {
                if (out.branches.length < 40 && out.branches.indexOf(gl) < 0) out.branches.push(gl);
              }
            }
          }
        }
        return out;
      } catch (e) { return null; }
    }

    function collectConversationView() {
      try {
        if (!isUiOwnerFrame() || !document.body) return null;
        var r = getRouteInfo();
        var composer = getComposer();
        var conv = document.querySelector('[data-testid="conversation-view"]');
        var hasConvView = !!(conv && isElVisible(conv));
        var messages = [];
        var totalMessages = 0;
        var hasOlder = false;
        if (hasConvView) {
          var nodes = conv.querySelectorAll('[data-testid="user-message"], [data-testid="agent-response"]');
          var cleaned = [];
          for (var i = 0; i < nodes.length; i++) {
            var node = nodes[i];
            // Capture offscreen/virtualized DOM nodes too: cache must stay complete even when
            // a long conversation (Antigravity Remote) only mounts part of its scroll window.
            var p = node.parentElement, nested = false;
            while (p && p !== conv) {
              if (p.getAttribute && (p.getAttribute('data-testid') === 'user-message' || p.getAttribute('data-testid') === 'agent-response')) { nested = true; break; }
              p = p.parentElement;
            }
            if (nested) continue;
            cleaned.push(node);
          }
          totalMessages = cleaned.length;
          var assistantTotal = 0;
          for (var ci = 0; ci < cleaned.length; ci++) {
            if (cleaned[ci].getAttribute('data-testid') === 'agent-response') assistantTotal++;
          }
          var assistantSeen = 0;
          for (var cj = 0; cj < cleaned.length; cj++) {
            var cnode = cleaned[cj];
            var tid = cnode.getAttribute('data-testid');
            var parsed;
            if (tid === 'user-message') {
              parsed = parseUserMessage(cnode);
            } else {
              var depth = assistantTotal - assistantSeen - 1;
              assistantSeen++;
              parsed = parseAgentResponse(cnode, depth);
            }
            if (!parsed) continue;
            if (parsed.role === 'user') {
              if (parsed.text) messages.push(parsed);
            } else if (parsed.blocks.length || parsed.cards.length || parsed.workedFor || parsed._tg || parsed.tools.length || parsed.work) {
              messages.push(parsed);
            }
          }
          if (messages.length > 180) {
            messages = messages.slice(messages.length - 180);
            hasOlder = true;
          }
        }
        try {
          var loadOlderBtn = document.querySelector('[data-testid="load-older-messages-button"]');
          if (loadOlderBtn && isElVisible(loadOlderBtn)) hasOlder = true;
        } catch (e) {}
        var lastAssistant = null;
        for (var m = messages.length - 1; m >= 0; m--) if (messages[m].role === 'assistant') { lastAssistant = messages[m]; break; }
        var cancelBtn = composer ? composer.querySelector('[data-testid="input-cancel-button"]') : null;
        var cancelVisible = !!(cancelBtn && isElVisible(cancelBtn));
        for (var j = 0; j < messages.length; j++) {
          var am = messages[j];
          if (am.role !== 'assistant') continue;
          if (am === lastAssistant) {
            am.working = !!(cancelVisible || am._tg);
            if (am.working) {
              am.workingTitle = am._workingTitle || 'Working';
              am.workingElapsed = am._workingElapsed || '';
              if (!am.blocks.length) am.workedFor = '';
            }
          }
          delete am._tg; delete am._workingTitle; delete am._workingElapsed;
        }
        var working = cancelVisible || !!(lastAssistant && lastAssistant.working);
        var placeholder = '';
        if (composer) {
          var ph = composer.querySelector('[data-lexical-placeholder]');
          if (ph) placeholder = normText(ph.innerText || ph.textContent || '').slice(0, 120);
          if (!placeholder) {
            var ed = composer.querySelector('[contenteditable="true"]');
            if (ed) placeholder = normText(ed.getAttribute('data-placeholder') || '').slice(0, 120);
          }
        }
        if (placeholder) lastConvViewPlaceholder = placeholder;
        var phOut = placeholder || lastConvViewPlaceholder || '';
        var pill = document.querySelector('[data-testid="agent-input-box"] [data-agy-context-ring]') || document.querySelector('[data-agy-context-ring]');
        var contextText = '', contextPct = 0;
        if (pill && isElVisible(pill)) {
          var ptxt = pill.querySelector('.ag-ctx-text');
          contextText = normText((ptxt && (ptxt.innerText || ptxt.textContent)) || pill.innerText || pill.textContent || '').slice(0, 48);
          var aria = String(pill.getAttribute('aria-label') || '');
          var pm = aria.match(/Used\s*~?([\d.]+)\s*%/i) || contextText.match(/([\d.]+)\s*%/);
          if (pm) { var pv = parseFloat(pm[1]); if (!isNaN(pv)) contextPct = Math.max(0, Math.min(100, pv)); }
        }
        var welcomeEl = document.getElementById('ag-shell-welcome');
        var welcomeVisible = !!(welcomeEl && isElVisible(welcomeEl));
        var mode = hasConvView ? 'conversation' : (currentMode === 'newchat' ? 'newchat' : currentMode);
        if (currentMode && currentMode !== 'conversation' && currentMode !== 'newchat') mode = currentMode;
        return {
          mode: mode,
          hasConversationView: hasConvView,
          conversationId: r.conversationId || '',
          url: location.href,
          messages: messages,
          placeholder: phOut,
          contextText: contextText,
          contextPct: contextPct,
          working: working,
          totalMessages: totalMessages,
          hasOlder: hasOlder,
          selector: readNewChatSelectors(),
          permissionPreset: readPermissionPreset(),
          isConnecting: detectConnectingState(),
          isSignedOut: detectSignedOut(),
          welcomeVisible: welcomeVisible,
          composerPresent: !!composer,
          composerReady: !!(composer && findEditorIn(composer)),
          canonicalConversationId: extractCanonicalConversationId((r && r.conversationId) || location.href || ''),
          modelName: readCurrentModelName()
        };
      } catch (e) { return null; }
    }

    function syncConversationView(force) {
      try {
        if (!isUiOwnerFrame()) return;
        if (currentMode !== 'conversation' && currentMode !== 'newchat') return;
        var now = Date.now();
        if (!force && now - lastConvViewSentAt < 240) return;
        var payload = collectConversationView();
        if (!payload) return;
        try { window.__agLastConversationView = payload; } catch (e) {}
        var sig = JSON.stringify(payload);
        if (!force && sig === lastConvViewSig) return;
        lastConvViewSig = sig;
        lastConvViewSentAt = now;
        sendPort({ type: 'conversationView', data: payload });
      } catch (e) {}
    }

    function buildWebConversationReady() {
      try {
        if (!isUiOwnerFrame() || !document.body) return null;
        if (currentMode !== 'conversation' && currentMode !== 'newchat') return null;
        var r = getRouteInfo();
        var now = Date.now();
        var routeKey = r.path + '|' + r.conversationId + '|' + location.href;
        if (routeKey !== lastWebReadyRouteKey) {
          lastWebReadyRouteKey = routeKey;
          webReadyRouteStableSince = now;
        }
        var hasVisibleMessages = false;
        var conv = document.querySelector('[data-testid="conversation-view"]');
        if (conv && isElVisible(conv)) {
          var mNodes = conv.querySelectorAll('[data-testid="user-message"], [data-testid="agent-response"]');
          for (var mi = 0; mi < mNodes.length; mi++) {
            if (isElVisible(mNodes[mi])) { hasVisibleMessages = true; break; }
          }
        }
        var welcomeEl = document.getElementById('ag-shell-welcome');
        var welcomeVisible = !!(welcomeEl && isElVisible(welcomeEl));
        var composerCovered = isWebComposerCovered();
        var sidebarHidden = isWebSidebarHidden();
        var connecting = detectConnectingState();
        var signedOut = detectSignedOut();
        var chromeReady = composerCovered && sidebarHidden && !connecting && !signedOut;
        var readyConversation = currentMode === 'conversation' && (r.hasConversationView || !!r.conversationId) &&
          !r.isSettings && !r.isPlugins && !r.isAutomations && chromeReady &&
          (hasVisibleMessages || now - webReadyRouteStableSince >= 1600);
        var readyNewchat = currentMode === 'newchat' && !r.hasConversationView && !r.isSettings &&
          !r.isPlugins && !r.isAutomations && welcomeVisible && chromeReady;
        if (!readyConversation && !readyNewchat) return null;
        var mode = readyConversation ? 'conversation' : 'newchat';
        var sig = mode + '|' + (r.conversationId || '') + '|' + location.href;
        return {
          sig: sig,
          now: now,
          payload: {
            type: 'webConversationReady', ready: true, mode: mode,
            conversationId: r.conversationId || '', route: r.path || location.pathname || '',
            url: location.href, hasConversationView: !!r.hasConversationView,
            hasMessages: hasVisibleMessages, welcomeVisible: welcomeVisible,
            composerCovered: composerCovered, sidebarHidden: sidebarHidden, connecting: false
          }
        };
      } catch (e) { return null; }
    }

    function reportWebConversationReady() {
      try {
        var built = buildWebConversationReady();
        if (!built) { lastWebReadySig = ''; return; }
        if (built.sig === lastWebReadySig && built.now - lastWebReadySentAt < 1500) return;
        lastWebReadySig = built.sig;
        lastWebReadySentAt = built.now;
        sendPort(built.payload);
      } catch (e) {}
    }

    function buildWebBlockProbe() {
      try {
        if (!isUiOwnerFrame() || !document.body) return null;
        var block = detectPageBlock();
        var signedOut = !block && detectSignedOut();
        if (!block && !signedOut) return null;
        var r = getRouteInfo();
        return {
          type: 'webConversationDiagnostic', ready: false, mode: currentMode,
          conversationId: r.conversationId || '', route: r.path || location.pathname || '',
          url: location.href, hasConversationView: !!r.hasConversationView,
          composerPresent: false, composerReady: false, composerCovered: false,
          sidebarHidden: false, connecting: false,
          signedOut: !!signedOut,
          blockedKind: block ? block.kind : '',
          blockedMessage: block ? block.message : '',
          welcomeVisible: false
        };
      } catch (e) { return null; }
    }

    window.__agShellProbeReady = function () {
      try {
        var built = buildWebConversationReady();
        if (built && built.payload) return JSON.stringify(built.payload);
        var diag = buildWebBlockProbe();
        return diag ? JSON.stringify(diag) : '';
      } catch (e) { return ''; }
    };

    function scheduleWebReadyReport() {
      try {
        setTimeout(function () { try { reportWebConversationReady(); } catch (e) {} }, 90);
      } catch (e) {}
    }

    function isClickableVisible(el) {
      if (!el || el.nodeType !== 1) return false;
      try {
        var st = window.getComputedStyle(el);
        if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) === 0) return false;
        var r = el.getBoundingClientRect();
        return !!(r && r.width > 0 && r.height > 0);
      } catch (e) { return false; }
    }


    function findEditorIn(composer) {
      if (composer && composer.nodeType === 1 && (composer.isContentEditable || composer.tagName === 'TEXTAREA' || composer.tagName === 'INPUT' || composer.getAttribute('role') === 'textbox')) return composer;
      var root = composer || document;
      var selfSel = 'textarea, [contenteditable="true"], [role="textbox"], .no-focus-agent-input';
      if (root && root.matches && root.matches(selfSel)) return root;
      var sel = '[contenteditable="true"][data-lexical-editor="true"], [contenteditable="true"], textarea, [role="textbox"], .no-focus-agent-input';
      var list = root.querySelectorAll ? root.querySelectorAll(sel) : [];
      for (var i = 0; i < list.length; i++) if (isClickableVisible(list[i])) return list[i];
      return list.length ? list[0] : null;
    }
    function dispatchEnter(editor) {
      if (!editor) return false;
      try {
        editor.focus();
        var o = { bubbles: true, cancelable: true, key: 'Enter', code: 'Enter', keyCode: 13, which: 13 };
        editor.dispatchEvent(new KeyboardEvent('keydown', o));
        return true;
      } catch (e) { return false; }
    }
    function findSendButton(composer) {
      var roots = [], node = composer || document;
      for (var d = 0; node && d <= 4; d++) { roots.push(node); node = node.parentElement; }
      for (var r = 0; r < roots.length; r++) {
        var root = roots[r];
        if (!root.querySelector) continue;
        var pre = root.querySelector('[data-testid="send-button"]');
        if (pre && isClickableVisible(pre) && !pre.disabled && pre.getAttribute('aria-disabled') !== 'true') return pre;
        var all = root.querySelectorAll('button, [role="button"]'), fb = null;
        for (var i = 0; i < all.length; i++) {
          var el = all[i];
          if (!isClickableVisible(el) || el.disabled || el.getAttribute('aria-disabled') === 'true') continue;
          var tid = String(el.getAttribute('data-testid') || '');
          var aria = String(el.getAttribute('aria-label') || '');
          var title = String(el.getAttribute('title') || '');
          if (/^(add-context-button|input-cancel-button|model-selector-trigger|permissions-selector-trigger)$/.test(tid)) continue;
          if (el.hasAttribute('data-agy-context-ring') || (el.classList && el.classList.contains('ag-context-pill'))) continue;
          if (/voice|mic|record|cancel|stop|context|model|permission|attach|file/i.test(aria + ' ' + title + ' ' + tid)) continue;
          if (/send|submit/i.test(aria + ' ' + title + ' ' + tid)) return el;
          var txt = normText(el.innerText || el.textContent || '');
          if (txt && /\bsend\b/i.test(txt)) return el;
          if (!txt) fb = el;
        }
        if (fb) return fb;
      }
      return null;
    }
    function claimConversationSendId(msgId) {
      try {
        if (!msgId) return false;
        var locks = window.__agSendIdLocks || (window.__agSendIdLocks = {});
        var now = Date.now();
        for (var k in locks) { if (now - locks[k] > 20000) delete locks[k]; }
        if (locks[msgId]) return false;
        locks[msgId] = now;
        return true;
      } catch (e) { return true; }
    }
    function composerAttachmentCount() {
      try {
        var comp = getComposer() || document.querySelector('[data-testid="agent-input-box"]');
        var root = comp || document;
        var n = 0;
        var direct = root.querySelectorAll('[data-testid="input-attachment"], [data-testid="attachment-chip"], [data-testid="attachment-preview"]');
        for (var i = 0; i < direct.length; i++) {
          var el = direct[i];
          if (!el || el.tagName === 'INPUT') continue;
          if (el.closest && el.closest('[data-testid="agent-input-box"]') === null && comp) continue;
          n++;
        }
        if (!n) {
          var loose = document.querySelectorAll('[data-testid="input-attachment"]');
          for (var j = 0; j < loose.length; j++) if (loose[j] && loose[j].tagName !== 'INPUT') n++;
        }
        return n;
      } catch (e) { return 0; }
    }

    function clearComposerAttachments() {
      var removed = 0;
      try {
        var sel = '[data-testid="input-attachment-remove"], [data-testid*="attachment-remove"], [data-testid*="remove-attachment"], [aria-label*="Remove attachment" i], [aria-label*="Remove file" i]';
        var nodes = Array.prototype.slice.call(document.querySelectorAll(sel));
        for (var i = 0; i < nodes.length && removed < 12; i++) {
          var el = nodes[i];
          if (!el || el.disabled) continue;
          try { el.click(); removed++; } catch (e) {}
        }
      } catch (e) {}
      return removed;
    }

    function sendConversationMessage(payload) {
      var data;
      try { data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {}); }
      catch (e) { data = {}; }
      var requestId = normText(data.requestId || data.id);
      var msgId = requestId;
      var text = typeof data.text === 'string' ? data.text : '';
      var conversationKey = normText(data.conversationKey || '');
      var done = false;
      function ack(ok, mode, reason) {
        if (done) return;
        done = true;
        var res = { type: 'actionResult', action: 'conversationSent:' + msgId, ok: !!ok };
        if (reason) res.error = String(reason).slice(0, 80);
        sendPort(res);
        emitActionAck({
          requestId: msgId,
          action: 'conversationSent',
          conversationKey: conversationKey,
          ok: !!ok,
          mode: normText(mode || ''),
          reason: normText(reason || '')
        });
      }
      function notifySent() {
        setTimeout(function () { syncConversationView(true); }, 200);
        setTimeout(function () { syncConversationView(true); }, 750);
      }
      if (done) return;
      var hasText = !!text.trim();
      var baseAttach = composerAttachmentCount();
      if (!msgId || (!hasText && baseAttach <= 0 && !data.hasAttachment)) { ack(false, 'invalid_request', 'empty'); return false; }
      if (!claimConversationSendId(msgId)) return false;
      var editor = null;
      try {
        var composer = getComposer();
        if (!composer) { ack(false, 'composer_missing', 'composer missing'); return false; }
        editor = findEditorIn(composer);
        var ae = document.activeElement;
        if (!editor && ae && (ae.isContentEditable || ae.tagName === 'TEXTAREA' || ae.getAttribute('role') === 'textbox')) editor = ae;
        if (!editor) { ack(false, 'editor_missing', 'editor missing'); return false; }
        editor.focus();
      } catch (e) { ack(false, 'input_failed', 'input failed'); return false; }

      function ensureEditorFocus() {
        try {
          var c = getComposer();
          var e = c ? findEditorIn(c) : null;
          if (!e && editor && editor.isConnected !== false) e = editor;
          if (e) { editor = e; editor.focus(); return true; }
        } catch (e2) {}
        return false;
      }
      function readState() {
        var count = 0, cb;
        try {
          var cv = document.querySelector('[data-testid="conversation-view"]');
          if (cv) count = cv.querySelectorAll('[data-testid="user-message"], [data-testid="agent-response"]').length;
        } catch (e) {}
        cb = document.querySelector('[data-testid="input-cancel-button"]');
        return { count: count, working: !!(cb && isClickableVisible(cb)), attach: composerAttachmentCount() };
      }
      var base = readState();
      function confirmed() {
        var st = readState();
        if (hasText) {
          var cur = '';
          try { cur = readEditorCleanText(editor).trim(); } catch (e) {}
          return !cur || st.count > base.count || st.working !== base.working;
        }
        return st.count > base.count || st.working !== base.working || (base.attach > 0 && st.attach < base.attach);
      }
      function sentSignal() {
        var st = readState();
        return st.count > base.count || st.working !== base.working || (base.attach > 0 && st.attach < base.attach);
      }
      function clickSendIfAvailable() {
        var btn = findSendButton(getComposer());
        if (btn && !btn.disabled && btn.getAttribute('aria-disabled') !== 'true' && isClickableVisible(btn)) {
          try { btn.click(); return true; } catch (e) {}
        }
        return false;
      }
      function dispatchEscape(target) {
        try {
          var o = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true };
          target.dispatchEvent(new KeyboardEvent('keydown', o));
          target.dispatchEvent(new KeyboardEvent('keyup', o));
        } catch (e) {}
      }
      function collectMenuOptions() {
        var c = getComposer(), out = [], seen = [];
        if (!c) return out;
        var cb = c.getBoundingClientRect();
        var sels = ['[role="listbox"] [role="option"]', '[role="listbox"] [role="menuitem"]', '[role="option"]', '[role="menuitem"]'];
        for (var s = 0; s < sels.length; s++) {
          var list = document.querySelectorAll(sels[s]);
          for (var i = 0; i < list.length; i++) {
            var el = list[i];
            if (seen.indexOf(el) >= 0) continue;
            seen.push(el);
            if (!isClickableVisible(el)) continue;
            var r = el.getBoundingClientRect();
            if (cb && r && (r.bottom < cb.top - 520 || r.top > cb.bottom + 80)) continue;
            var t = normText(el.innerText || el.textContent || el.getAttribute('aria-label') || '');
            if (/^(gemini|claude|gpt|sonnet|opus|haiku|model selector|select model)\b/i.test(t)) continue;
            out.push(el);
          }
        }
        return out;
      }
      function cleanOptionLabel(s) {
        return normText(s).replace(/^[/@\s]+/, '').replace(/^\[|\]$/g, '').replace(/^[/@\s]+/, '').toLowerCase();
      }
      function pickOption(opts, trigger) {
        var q = cleanOptionLabel(trigger);
        if (!q) return null;
        var best = null, bestScore = 99;
        for (var i = 0; i < opts.length; i++) {
          var el = opts[i];
          var raw = normText(el.innerText || el.textContent || el.getAttribute('aria-label') || '');
          if (!raw) continue;
          var main = raw.split('\n')[0] || raw;
          var c = cleanOptionLabel(main);
          if (!c) continue;
          var score = -1;
          if (c === q) score = 0;
          else if (c.indexOf(q) === 0) score = 1;
          else if (c.indexOf(q) >= 0) score = 2;
          else if (q.indexOf(c) >= 0 && c.length >= 2) score = 3;
          if (score >= 0 && score < bestScore) { best = el; bestScore = score; }
        }
        return best;
      }
      function clickOption(el, withPointer) {
        try {
          if (withPointer) {
            var r = el.getBoundingClientRect();
            var o = { bubbles: true, cancelable: true, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, pointerId: 1, button: 0, buttons: 1 };
            if (typeof PointerEvent === 'function') {
              el.dispatchEvent(new PointerEvent('pointerdown', o));
              el.dispatchEvent(new PointerEvent('pointerup', o));
            }
            el.dispatchEvent(new MouseEvent('mousedown', o));
            el.dispatchEvent(new MouseEvent('mouseup', o));
          }
          el.click();
          return true;
        } catch (e) { return false; }
      }
      function clickSlashMenu(slashCmd) {
        var cmd = slashCmd.split(/\s+/)[0].replace(/^\//, '').toLowerCase();
        if (!cmd) return false;
        var items = collectMenuOptions();
        for (var i = 0; i < items.length; i++) {
          var el = items[i];
          var label = normText(el.innerText || el.textContent || '').replace(/^\//, '').toLowerCase();
          if (label && (label === cmd || label.indexOf(cmd + ' ') === 0)) return clickOption(el, false);
        }
        return false;
      }
      function parseTokens() {
        var raw = data.tokens;
        if (typeof raw === 'string') { try { raw = JSON.parse(raw); } catch (e) { raw = null; } }
        var out = [];
        if (Array.isArray(raw)) {
          for (var i = 0; i < raw.length; i++) {
            var t = raw[i];
            if (!t || typeof t !== 'object') continue;
            var kind = normText(t.kind || '').toLowerCase();
            if (kind !== 'command' && kind !== 'mention') continue;
            var value = typeof t.value === 'string' ? t.value : '';
            var label = typeof t.label === 'string' ? t.label : value;
            var start = Number(t.start), end = Number(t.end);
            if (!isFinite(start) || !isFinite(end) || start < 0 || end <= start) continue;
            out.push({ kind: kind, value: value, label: label, start: Math.min(start, text.length), end: Math.min(end, text.length) });
          }
        }
        if (!out.length) {
          var m = /^(\s*)([^\s]+)/.exec(text);
          if (m && /^[/@]/.test(m[2])) {
            var k = m[2].charAt(0) === '/' ? 'command' : 'mention';
            out.push({ kind: k, value: m[2], label: m[2], start: m[1].length, end: m[1].length + m[2].length });
          }
        }
        out.sort(function (a, b) { return a.start - b.start; });
        var clean = [];
        for (var j = 0; j < out.length; j++) {
          if (clean.length && out[j].start < clean[clean.length - 1].end) continue;
          clean.push(out[j]);
        }
        return clean;
      }
      function tokenTrigger(tok) {
        var src = (tok.kind === 'command' ? (tok.value || tok.label) : (tok.label || tok.value)) || '';
        src = normText(src).replace(/^[/@]+/, '').replace(/^\[|\]$/g, '').trim();
        var q = src.split(/\s+/)[0] || '';
        return q ? (tok.kind === 'command' ? '/' + q : '@' + q) : '';
      }
      function appendEditorText(str) {
        if (!str) return true;
        try {
          if (!ensureEditorFocus()) return false;
          if (editor.tagName === 'TEXTAREA' || editor.tagName === 'INPUT') {
            setReactInputValue(editor, (editor.value || '') + str);
            return true;
          }
          var sel = window.getSelection(), r = document.createRange();
          r.selectNodeContents(editor);
          r.collapse(false);
          sel.removeAllRanges();
          sel.addRange(r);
          var ok = false;
          try { ok = !!document.execCommand('insertText', false, str); } catch (e) {}
          if (!ok) {
            editor.appendChild(document.createTextNode(str));
            var E = typeof InputEvent === 'function' ? InputEvent : Event;
            editor.dispatchEvent(new E('input', { bubbles: true, inputType: 'insertText', data: str }));
          }
          return true;
        } catch (e) { return false; }
      }
      function editorChipCount() {
        try {
          return editor.querySelectorAll('[contenteditable="false"], [data-token], [data-chip], [data-mention], [data-testid*="chip"]').length;
        } catch (e) { return 0; }
      }
      function waitUntil(fn, timeoutMs) {
        return new Promise(function (resolve) {
          var start = Date.now(), timer = null;
          function tick() {
            if (done) { clearTimeout(timer); resolve(false); return; }
            var v = false;
            try { v = fn(); } catch (e) {}
            if (v) { clearTimeout(timer); resolve(v); return; }
            if (Date.now() - start >= timeoutMs) { clearTimeout(timer); resolve(false); return; }
            timer = setTimeout(tick, 70);
          }
          tick();
        });
      }

      var tokens = parseTokens();
      if (!tokens.length) {
        if (hasText) {
          try { writeEditorText(editor, ''); } catch (e) {}
          writeEditorText(editor, text);
          var written = '';
          try { written = readEditorCleanText(editor).trim(); } catch (e) {}
          if (!written) { ack(false, 'input_failed', 'editor empty after write'); return false; }
        }
        var attempts = 0, enterAttempt = 0, mode = '';
        var lastClickAt = 0;
        var poll = setInterval(function () {
          if (done) { clearInterval(poll); return; }
          attempts++;
          if (attempts === 1 || attempts - lastClickAt >= 6) {
            if (clickSendIfAvailable()) { lastClickAt = attempts; if (!mode) mode = 'send_click'; }
          }
          if (hasText && attempts === 14 && !enterAttempt && !confirmed()) {
            enterAttempt = attempts;
            mode = 'enter_fallback';
            dispatchEnter(editor);
          }
          if (confirmed()) {
            clearInterval(poll);
            ack(true, mode || 'send_click', '');
            notifySent();
            return;
          }
          if (attempts >= (hasText ? 50 : 80)) {
            clearInterval(poll);
            ack(false, mode || 'send_click', 'not_confirmed');
          }
        }, 80);
        return true;
      }

      (async function () {
        try {
          if (!ensureEditorFocus()) { ack(false, 'editor_missing', 'editor missing'); return; }
          try { writeEditorText(editor, ''); } catch (e) {}
          var cursor = 0;
          for (var i = 0; i < tokens.length; i++) {
            if (done) return;
            var tok = tokens[i];
            if (tok.start > cursor && !appendEditorText(text.slice(cursor, tok.start))) {
              ack(false, 'input_failed', 'append text failed'); return;
            }
            var trigger = tokenTrigger(tok);
            if (!trigger) { ack(false, 'invalid_token', 'empty token'); return; }
            var chipsBefore = editorChipCount();
            if (!appendEditorText(trigger)) { ack(false, 'input_failed', 'trigger input failed'); return; }
            var opts = await waitUntil(function () { var o = collectMenuOptions(); return o.length ? o : false; }, 2500);
            var pick = opts ? pickOption(opts, trigger) : null;
            if (!pick) { ack(false, 'token_option_missing', 'no menu option for ' + normText(tok.label || tok.value)); return; }
            var typedText = '';
            try { typedText = readEditorCleanText(editor) || ''; } catch (e) {}
            clickOption(pick, false);
            var appliedFn = function () {
              var menuGone = collectMenuOptions().length === 0;
              var cur = '';
              try { cur = readEditorCleanText(editor) || ''; } catch (e) {}
              return menuGone && (editorChipCount() > chipsBefore || cur !== typedText);
            };
            var applied = await waitUntil(appliedFn, 2000);
            if (!applied && !done) {
              var retryPick = pickOption(collectMenuOptions(), trigger);
              if (retryPick) clickOption(retryPick, true);
              applied = await waitUntil(appliedFn, 700);
            }
            if (!applied) { ack(false, 'token_apply_failed', 'token not applied'); return; }
            cursor = tok.end;
          }
          if (done) return;
          if (cursor < text.length && !appendEditorText(text.slice(cursor))) {
            ack(false, 'input_failed', 'append text failed'); return;
          }
          var auto = await waitUntil(function () {
            var cur = '';
            try { cur = readEditorCleanText(editor).trim(); } catch (e) {}
            return (!cur && sentSignal()) ? true : false;
          }, 420);
          if (!done && auto) { ack(true, 'token_action', ''); notifySent(); return; }
          var sent = await waitUntil(function () {
            clickSendIfAvailable();
            return sentSignal();
          }, 6000);
          if (done) return;
          if (sent) { ack(true, 'token_send', ''); notifySent(); }
          else ack(false, 'token_send_failed', 'message not confirmed');
        } catch (e) {
          ack(false, 'token_flow_failed', 'token flow error');
        }
      })();
      return true;
    }
function attachPickedFile(msg) {
  var id = normText((msg && (msg.requestId || msg.id)) || ('att' + Date.now()));
  var acked = false;
  function countNow() { try { return composerAttachmentCount(); } catch (e) { return 0; } }
  function ack(ok, reason, count) {
    if (acked) return;
    acked = true;
    var n = Math.max(0, Number(count || 0));
    var res = { type: 'actionResult', action: 'attachFile:' + id + ':' + n, ok: !!ok };
    if (reason) res.error = String(reason).slice(0, 80);
    sendPort(res);
    emitActionAck({ requestId: id, action: 'attachFile', ok: !!ok, reason: normText(reason || ''), count: n });
  }
  try {
    var rawItems = (msg && Array.isArray(msg.files) && msg.files.length) ? msg.files.slice(0, 8) : [msg || {}];
    var files = [];
    for (var fi = 0; fi < rawItems.length; fi++) {
      var it = rawItems[fi] || {};
      var b64 = String(it.base64 || '');
      if (!b64) continue;
      var bin = atob(b64);
      var arr = new Uint8Array(bin.length);
      for (var bi = 0; bi < bin.length; bi++) arr[bi] = bin.charCodeAt(bi);
      var fname = String(it.name || msg.name || 'file');
      var mime = String(it.mime || msg.mime || 'application/octet-stream');
      files.push(new File([arr], fname, { type: mime }));
    }
    if (!files.length) { ack(false, 'empty_file', countNow()); return; }
    if (typeof DataTransfer !== 'function') { ack(false, 'datatransfer_unsupported', countNow()); return; }
    var comp = getComposer() || document.querySelector('[data-testid="agent-input-box"]');
    var chain = [];
    for (var p = comp, d = 0; p && d < 5; d++) { chain.push(p); p = p.parentElement; }
    var all = Array.prototype.slice.call(document.querySelectorAll('input[type="file"]')).filter(function (el) { return el && !el.disabled; });
    var needImage = files.every(function (f) { return /^image\//i.test(f.type || ''); });
    var input = null, bestScore = -999;
    for (var ii = 0; ii < all.length; ii++) {
      var cand = all[ii];
      var score = 0;
      for (var ci = 0; ci < chain.length; ci++) { if (chain[ci] && chain[ci].contains && chain[ci].contains(cand)) { score += 20; break; } }
      if (cand.closest && cand.closest('[data-testid="agent-input-box"]')) score += 10;
      var acc = String(cand.getAttribute('accept') || '').toLowerCase();
      if (needImage) {
        if (!acc || acc.indexOf('image') >= 0 || acc.indexOf('*') >= 0) score += 4;
        else score -= 8;
      }
      if (cand.multiple) score += 1;
      if (score >= bestScore) { bestScore = score; input = cand; }
    }
    if (!input) { ack(false, 'file_input_missing', countNow()); return; }
    var before = countNow();
    var dt = new DataTransfer();
    for (var k = 0; k < files.length; k++) dt.items.add(files[k]);
    try {
      var desc = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'files');
      if (desc && typeof desc.set === 'function') desc.set.call(input, dt.files);
      else input.files = dt.files;
    } catch (e1) { try { input.files = dt.files; } catch (e2) {} }
    input.dispatchEvent(new Event('input', { bubbles: true }));
    input.dispatchEvent(new Event('change', { bubbles: true }));
    var attempts = 0;
    var poll = setInterval(function () {
      if (acked) { clearInterval(poll); return; }
      attempts++;
      var now = countNow();
      var hasName = false;
      try {
        var scope = getComposer() || comp || document;
        var txt = String(scope.innerText || scope.textContent || '');
        var nm = files[0].name.slice(0, Math.min(18, files[0].name.length));
        hasName = !!(nm && txt.indexOf(nm) >= 0);
      } catch (e) {}
      if (now > before || hasName) {
        clearInterval(poll);
        ack(true, '', Math.max(now, hasName ? before + files.length : now));
        return;
      }
      if (attempts >= 60) {
        clearInterval(poll);
        ack(false, 'attachment_timeout', now);
      }
    }, 80);
  } catch (e) {
    ack(false, 'attach_failed', countNow());
  }
}

function removePickedAttachments(msg) {
  var id = normText((msg && (msg.requestId || msg.id)) || ('clr' + Date.now()));
  var acked = false;
  function ack(ok, count) {
    if (acked) return;
    acked = true;
    var n = Math.max(0, Number(count || 0));
    sendPort({ type: 'actionResult', action: 'clearAttachments:' + id + ':' + n, ok: !!ok });
    emitActionAck({ requestId: id, action: 'clearAttachments', ok: !!ok, reason: '', count: n });
  }
  try {
    var removed = clearComposerAttachments();
    var tries = 0;
    var timer = setInterval(function () {
      tries++;
      var left = composerAttachmentCount();
      if (removed > 0 && left === 0) { clearInterval(timer); ack(true, left); return; }
      if (left > 0 && tries >= 8) {
        var more = clearComposerAttachments();
        if (more > 0) removed += more;
      }
      if (tries >= 24) { clearInterval(timer); ack(removed > 0 || left === 0, left); }
    }, 80);
  } catch (e) { ack(false, composerAttachmentCount()); }
}

    function insertComposerText(text, append) {
      try {
        var str = typeof text === 'string' ? text : '';
        if (!str) return false;
        var composer = getComposer();
        if (!composer) return false;
        var editor = findEditorIn(composer), ae = document.activeElement;
        if (!editor && ae && (ae.isContentEditable || ae.tagName === 'TEXTAREA' || ae.getAttribute('role') === 'textbox')) editor = ae;
        if (!editor) return false;
        var cur = stripInvis(editor.innerText || editor.textContent || (editor.value || '')).trim();
        var next = (append !== false && cur) ? (cur + ' ' + str) : str;
        editor.focus();
        writeEditorText(editor, next);
        return true;
      } catch (e) { return false; }
    }

    function stopConversation(payload) {
      var data;
      try { data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {}); }
      catch (e) { data = {}; }
      var requestId = normText(data.requestId || data.id);
      var id = requestId;
      var conversationKey = normText(data.conversationKey || '');
      var done = false;
      function ack(ok, mode, reason) {
        if (done) return;
        done = true;
        sendPort({ type: 'actionResult', action: 'conversationStopped:' + id, ok: !!ok });
        emitActionAck({
          requestId: id,
          action: 'conversationStopped',
          conversationKey: conversationKey,
          ok: !!ok,
          mode: normText(mode || ''),
          reason: normText(reason || '')
        });
      }
      function notifyStopped() {
        setTimeout(function () { syncConversationView(true); }, 260);
        setTimeout(function () { syncConversationView(true); }, 800);
      }
      function readWorkingAttr() {
        var c = getComposer();
        return c ? normText(c.getAttribute('data-working') || c.getAttribute('data-busy') || c.getAttribute('aria-busy') || '') : '';
      }
      function cancelActive() {
        var b = document.querySelector('[data-testid="input-cancel-button"]');
        return !!(b && isClickableVisible(b) && !b.disabled && b.getAttribute('aria-disabled') !== 'true');
      }
      if (!cancelActive()) { ack(true, 'already_idle', ''); return true; }
      var workingAttr = readWorkingAttr();
      try { document.querySelector('[data-testid="input-cancel-button"]').click(); } catch (e) {}
      var attempts = 0;
      var poll = setInterval(function () {
        if (done) { clearInterval(poll); return; }
        attempts++;
        var nowWorkingAttr = readWorkingAttr();
        if (!cancelActive() || (workingAttr && !nowWorkingAttr)) {
          clearInterval(poll);
          ack(true, 'stopped', '');
          notifyStopped();
          return;
        }
        if (attempts >= 17) {
          clearInterval(poll);
          ack(false, 'stop_timeout', 'not_confirmed');
        }
      }, 85);
      return true;
    }

    function clickChangedFilesReview() {
      var btn = document.querySelector('[data-testid="changed-files-card-review"]');
      if (!btn) {
        var cards = document.querySelectorAll('[data-testid="changed-files-card"]');
        for (var i = cards.length - 1; i >= 0; i--) {
          var b = cards[i].querySelector('button, [role="button"]');
          if (b && isClickableVisible(b)) { btn = b; break; }
        }
      }
      if (btn && isClickableVisible(btn)) {
        try { btn.click(); return true; } catch (e) {}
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

    function closeOpenMenus() {
      try {
        document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true }));
      } catch (e) {}
    }

    function findRevertButton(ordinal) {
      try {
        var conv = document.querySelector('[data-testid="conversation-view"]') || document;
        var btns = [];
        var msgNodes = conv.querySelectorAll('[data-testid="user-message"]');
        for (var i = 0; i < msgNodes.length; i++) {
          var rb = msgNodes[i].querySelector('[data-testid="revert-button"]');
          if (rb) btns.push(rb);
        }
        if (!btns.length) btns = Array.prototype.slice.call(conv.querySelectorAll('[data-testid="revert-button"]'));
        return btns[ordinal] || null;
      } catch (e) { return null; }
    }

    function autoConfirmRevertDialog() {
      try {
        var dlgs = document.querySelectorAll('[role="dialog"], [role="alertdialog"]');
        for (var d = 0; d < dlgs.length; d++) {
          if (!isElVisible(dlgs[d])) continue;
          var bs = dlgs[d].querySelectorAll('button');
          for (var bi = 0; bi < bs.length; bi++) {
            var bt = normText(bs[bi].innerText || bs[bi].textContent || '');
            if (/^(?:revert(?:\s+\w+)?|undo|confirm|yes|ok|continue)$/i.test(bt)) {
              try { bs[bi].click(); return true; } catch (e) {}
            }
          }
        }
      } catch (e) {}
      return false;
    }

    function revertConversationMessage(payload) {
      var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
      var ordinal = Math.max(0, Number(data.index || 0) | 0);
      var ok = false;
      var btn = findRevertButton(ordinal);
      if (btn) {
        try { btn.click(); ok = true; } catch (e) {}
      }
      if (ok) {
        if (data.autoConfirm === true) {
          setTimeout(function () {
            autoConfirmRevertDialog();
            setTimeout(function () { syncConversationView(true); }, 420);
            setTimeout(function () { syncConversationView(true); }, 1100);
          }, 280);
        } else {
          setTimeout(function () { if (typeof window.__agWebDialogScan === 'function') window.__agWebDialogScan(true); }, 260);
          setTimeout(function () { if (typeof window.__agWebDialogScan === 'function') window.__agWebDialogScan(true); }, 650);
          setTimeout(function () { syncConversationView(true); }, 420);
          setTimeout(function () { syncConversationView(true); }, 1100);
        }
      }
      sendPort({ type: 'actionResult', action: 'revertMessage', ok: ok });
      return ok;
    }

    function editConversationMessage(payload) {
      var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
      var msgId = normText(data.id);
      var ordinal = Math.max(0, Number(data.index || 0) | 0);
      var text = typeof data.text === 'string' ? data.text : '';
      var acked = false;
      function ack(ok, err) {
        if (acked) return;
        acked = true;
        if (!msgId) return;
        var res = { type: 'actionResult', action: 'conversationSent:' + msgId, ok: !!ok };
        if (err) res.error = String(err).slice(0, 80);
        sendPort(res);
      }
      if (!msgId || !text.trim()) { ack(false, 'empty'); return false; }
      if (!claimConversationSendId(msgId)) return false;
      var btn = findRevertButton(ordinal);
      if (!btn) { ack(false, 'revert button missing'); return false; }
      try { btn.click(); } catch (e) { ack(false, 'revert click failed'); return false; }
      setTimeout(function () {
        autoConfirmRevertDialog();
        setTimeout(function () {
          try {
            var composer = getComposer();
            if (!composer) { ack(false, 'composer missing'); return; }
            var editor = composer.querySelector('[contenteditable="true"][data-lexical-editor="true"], [contenteditable="true"], textarea, [role="textbox"]');
            if (!editor) { ack(false, 'editor missing'); return; }
            editor.focus();
            writeEditorText(editor, text);
          } catch (e) {
            ack(false, 'composer refill failed');
            return;
          }
          var attempts = 0;
          var poll = setInterval(function () {
            attempts++;
            try {
              var comp = getComposer();
              var sendBtn = comp ? findSendButton(comp) : null;
              if (sendBtn && !sendBtn.disabled && sendBtn.getAttribute('aria-disabled') !== 'true') {
                clearInterval(poll);
                try { sendBtn.click(); ack(true); } catch (e3) { ack(false, 'send click failed'); }
                setTimeout(function () { syncConversationView(true); }, 240);
                setTimeout(function () { syncConversationView(true); }, 820);
                setTimeout(function () { syncConversationView(true); }, 1500);
                return;
              }
            } catch (e4) {}
            if (attempts > 30) {
              clearInterval(poll);
              ack(false, 'send button unavailable');
            }
          }, 90);
        }, 470);
      }, 280);
      return true;
    }

    function loadOlderMessages() {
      var ok = false;
      try {
        var btn = document.querySelector('[data-testid="load-older-messages-button"]');
        var viewport = document.querySelector('[data-testid="autoscroll-viewport"]');
        if (viewport) { try { viewport.scrollTop = 0; } catch (e) {} }
        try { window.scrollTo(0, 0); } catch (e) {}
        if (btn && !btn.disabled && btn.getAttribute('aria-disabled') !== 'true') {
          try { btn.click(); ok = true; } catch (e) {}
        }
      } catch (e) {}
      setTimeout(function () { syncConversationView(true); }, 260);
      setTimeout(function () { syncConversationView(true); }, 700);
      setTimeout(function () { syncConversationView(true); }, 1400);
      setTimeout(function () { syncConversationView(true); }, 2100);
      sendPort({ type: 'actionResult', action: 'loadOlderMessages', ok: ok });
      return ok;
    }

    var selectorOptionsBusy = false;
    var selectorOptionsPending = false;
    function requestSelectorOptions() {
      try {
        var info = readNewChatSelectors(false) || {};
        function arr(v) { return Array.isArray(v) ? v : []; }
        var machines = arr(info.machines);
        if (!machines.length) machines = [
          { id: 'remote', label: 'Remote', subtitle: 'Runs in a cloud environment', kind: 'remote' },
          { id: 'this', label: 'This Computer', subtitle: 'Runs on this machine', kind: 'this' }
        ];
        var sshHosts = arr(info.sshHosts);
        var projects = arr(info.projects);
        if (!projects.length) projects = [{ id: '', label: 'No Project' }];
        var branches = arr(info.branches).slice();
        if (branches.indexOf('main') < 0) branches.unshift('main');
        var selB = normText(info.selectedBranch || 'main') || 'main';
        if (branches.indexOf(selB) < 0) branches.push(selB);
        sendPort({
          type: 'selectorOptions',
          data: {
            machines: machines,
            sshHosts: sshHosts,
            projects: projects,
            branches: branches,
            selectedBranch: selB,
            machineKind: info.machineKind || 'remote',
            machineLabel: info.machineLabel || 'Remote',
            projectLabel: info.projectLabel || 'No Project'
          }
        });
      } catch (e) {}
    }

    function selectNewChatMachine(payload, actionName) {
      var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
      var action = actionName || 'selectNewChatMachine';
      var isUser = data.user === true || data.user === 'true';
      if (typeof window.__agMachineSeq !== 'number') window.__agMachineSeq = 0;
      if (typeof window.__agMachinePickedAt !== 'number') window.__agMachinePickedAt = 0;
      if (isUser) {
        window.__agMachineSeq++;
        window.__agMachinePickedAt = Date.now();
      }
      var seq = window.__agMachineSeq;
      var id = normText(data.value || data.id || '');
      var label = normText(data.label || '');
      var lowId = id.toLowerCase(), lowLabel = label.toLowerCase();
      var deviceName = readActiveComputerName(), devLow = deviceName.toLowerCase();
      var mode = '';
      if (lowId === 'remote' || lowId === 'cloud' || lowLabel === 'remote' || lowLabel === 'cloud') mode = 'remote';
      else if (lowId === 'this' || lowId === 'computer' || lowLabel === 'this computer' || lowLabel === 'this') mode = 'this';
      else if (deviceName && (lowId === devLow || lowLabel === devLow || lowId === 'machine:' + devLow)) mode = 'this';
      var targetLabel = mode ? '' : (label || id.replace(/^(?:machine|ssh):\s*/i, '').trim());
      var ackSent = false;
      function ack(ok) {
        if (ackSent) return;
        ackSent = true;
        sendPort({ type: 'actionResult', action: action, ok: ok });
        if (ok) {
          setTimeout(function () { syncConversationView(true); }, 220);
          setTimeout(function () { syncConversationView(true); }, 760);
        }
      }
      function run(loc) {
        if (window.__agMachineSeq !== seq) return false;
        var kind = normText(loc.getAttribute('data-location-kind') || '').toLowerCase();
        var curLabel = normText(loc.getAttribute('data-location-label') || selectorFirstLine(loc));
        if (mode === 'remote' && (kind === 'remote' || kind === 'cloud' || /^(remote|cloud)$/i.test(curLabel))) { ack(true); return true; }
        if (mode === 'this' && (kind === 'this' || kind === 'computer' || kind === 'local' || /^(this computer|this|computer|local)$/i.test(curLabel) || (deviceName && curLabel.toLowerCase() === devLow))) { ack(true); return true; }
        if (targetLabel && curLabel.toLowerCase() === targetLabel.toLowerCase()) { ack(true); return true; }
        try { loc.click(); } catch (e) {}
        setTimeout(function () {
          if (window.__agMachineSeq !== seq) return;
          var target = null;
          try {
            if (mode === 'remote') {
              var rem = document.querySelectorAll('[data-testid="location-cloud"], [data-testid="location-remote"]');
              for (var r = 0; r < rem.length; r++) { if (isElVisible(rem[r])) { target = rem[r]; break; } }
            } else if (mode === 'this') {
              var ths = document.querySelectorAll('[data-testid="location-this"], [data-testid="location-this-computer"], [data-testid="location-computer"]');
              for (var t = 0; t < ths.length; t++) { if (isElVisible(ths[t])) { target = ths[t]; break; } }
            }
            if (!target) {
              var cands = document.querySelectorAll('[data-testid="location-cloud"], [data-testid="location-remote"], [data-testid="location-this"], [data-testid="location-this-computer"], [data-testid="location-computer"], [data-testid="location-machine"], [data-testid="location-selector-peer-list"] button, [data-testid*="ssh-host"], [data-testid*="location-selector"] [role="menuitem"], [role="menuitem"]');

              var want = mode === 'remote' ? 'remote' : (mode === 'this' ? (devLow || 'this computer') : targetLabel.toLowerCase());
              for (var i = 0; i < cands.length; i++) {
                var el = cands[i]; if (!isElVisible(el)) continue;
                var txt = selectorFirstLine(el).toLowerCase(); if (!txt) continue;
                if (mode === 'remote' && (txt === 'remote' || txt === 'cloud')) { target = el; break; }
                if (mode === 'this' && (txt === 'this computer' || txt === 'this' || txt === 'computer' || txt === 'local' || (devLow && txt === devLow))) { target = el; break; }
                if (!mode && txt === want) { target = el; break; }
              }
            }

            if (!target && (!mode || (mode === 'this' && devLow))) {
              var cands2 = document.querySelectorAll('[data-testid="location-machine"], [data-testid*="ssh-host"], [data-testid*="location-selector"] [role="menuitem"], [role="menuitem"]');
              var needle2 = mode === 'this' ? devLow : targetLabel.toLowerCase();
              for (var j = 0; j < cands2.length; j++) {
                var el2 = cands2[j]; if (!isElVisible(el2)) continue;
                var txt2 = selectorFirstLine(el2).toLowerCase();
                if (needle2 && txt2 && txt2.indexOf(needle2) >= 0) { target = el2; break; }
              }
            }
            if (target) target.click();
          } catch (e) {}
          if (target) {
            setTimeout(function () {
              if (window.__agMachineSeq !== seq) return;
              closeOpenMenus();
              ack(true);
            }, 180);
          } else {
            closeOpenMenus();
            ack(false);
          }
        }, 220);
        return true;
      }
      var loc = document.querySelector('[data-testid="location-selector-trigger"]');
      if (loc) return run(loc);
      var attempts = 0;
      var timer = setInterval(function () {
        if (window.__agMachineSeq !== seq) { clearInterval(timer); return; }
        attempts++;
        var found = document.querySelector('[data-testid="location-selector-trigger"]');
        if (found) { clearInterval(timer); run(found); }
        else if (attempts > 12) { clearInterval(timer); ack(false); }
      }, 140);
      return true;
    }

    function selectSshHost(payload) {
      return selectNewChatMachine(payload, 'selectSshHost');
    }

    function selectNewChatProject(payload) {
      var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
      var id = normText(data.value || data.id || '');
      var label = normText(data.label || '');
      var proj = document.querySelector('[data-testid="project-selector-trigger"]');
      function ack(ok) {
        sendPort({ type: 'actionResult', action: 'selectNewChatProject', ok: ok });
        if (ok) {
          setTimeout(function () { syncConversationView(true); }, 220);
          setTimeout(function () { syncConversationView(true); }, 760);
        }
      }
      if (!proj) { ack(false); return false; }
      try { proj.click(); } catch (e) {}
      setTimeout(function () {
        var target = null;
        try {
          if (!id || /^no project$/i.test(label)) {
            target = document.querySelector('[data-testid="project-selector-no-project"]');
          }
          if (!target) {
            var items = document.querySelectorAll('[data-testid="project-selector-item"]');
            for (var i = 0; i < items.length; i++) {
              if (!isElVisible(items[i])) continue;
              var it = normText(items[i].innerText || items[i].textContent || '');
              if (it === label || (id && it === id)) { target = items[i]; break; }
            }
          }
          if (target) target.click();
        } catch (e) {}
        if (target) {
          setTimeout(function () {
            closeOpenMenus();
            ack(true);
          }, 180);
        } else {
          closeOpenMenus();
          ack(false);
        }
      }, 220);
      return true;
    }

    function selectNewChatBranch(payload) {
      var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
      var branch = normText(data.value || data.branch || data.label || '').replace(/^branch[:\s]*/i, '').trim();
      var acked = false;
      function ack(ok) {
        if (acked) return;
        acked = true;
        sendPort({ type: 'actionResult', action: 'selectNewChatBranch', ok: ok });
        if (ok) {
          setTimeout(function () { syncConversationView(true); }, 220);
          setTimeout(function () { syncConversationView(true); }, 760);
        }
      }
      if (!branch) { ack(false); return false; }
      function run(trigger) {
        var cur = normText(trigger.getAttribute('data-branch-name') || trigger.getAttribute('data-branch') || selectorFirstLine(trigger)).replace(/^branch[:\s]*/i, '').trim();
        if (cur.toLowerCase() === branch.toLowerCase()) { ack(true); return true; }
        try { trigger.click(); } catch (e) {}
        setTimeout(function () {
          var target = null;
          try {
            var els = document.querySelectorAll('[data-testid*="branch-selector-item"], [data-testid*="branch-item"], [data-testid*="branch-selector"] [role="menuitem"], [data-testid*="branch-menu"] [role="menuitem"], [role="menuitem"]');
            for (var i = 0; i < els.length; i++) {
              var el = els[i];
              if (!isElVisible(el)) continue;
              var txt = selectorFirstLine(el).replace(/^branch[:\s]*/i, '').trim();
              if (!txt || /worktree/i.test(txt)) continue;
              if (txt.toLowerCase() === branch.toLowerCase()) { target = el; break; }
            }
            if (!target) {
              var els2 = document.querySelectorAll('[data-testid*="branch"] button, [data-testid*="branch"] [role="menuitem"], [data-testid*="branch"] li');
              for (var j = 0; j < els2.length; j++) {
                var el2 = els2[j];
                if (!isElVisible(el2)) continue;
                var txt2 = selectorFirstLine(el2).replace(/^branch[:\s]*/i, '').trim();
                if (txt2 && !/worktree/i.test(txt2) && txt2.toLowerCase() === branch.toLowerCase()) { target = el2; break; }
              }
            }
            if (target) target.click();
          } catch (e) {}
          if (target) {
            setTimeout(function () { closeOpenMenus(); ack(true); }, 180);
          } else {
            closeOpenMenus();
            ack(false);
          }
        }, 220);
        return true;
      }
      var trigger = findBranchTrigger();
      if (trigger) return run(trigger);
      var attempts = 0;
      var timer = setInterval(function () {
        attempts++;
        var found = findBranchTrigger();
        if (found) { clearInterval(timer); run(found); }
        else if (attempts > 12) { clearInterval(timer); ack(false); }
      }, 140);
      return true;
    }

    function runSelectorMenuAction(actionName, opts) {
      opts = opts || {};
      var ok = false;
      function ack(v) {
        sendPort({ type: 'actionResult', action: actionName, ok: !!v });
        if (v) {
          setTimeout(function () { syncConversationView(true); }, 260);
          setTimeout(function () { syncConversationView(true); }, 860);
        }
      }
      function findTarget() {
        var selectors = opts.selectors || [];
        for (var s = 0; s < selectors.length; s++) {
          var list = document.querySelectorAll(selectors[s]);
          for (var i = 0; i < list.length; i++) {
            if (isElVisible(list[i])) return list[i];
          }
        }
        var els = document.querySelectorAll('[role="menuitem"], [data-testid*="project"] button, [data-testid*="branch"] button');
        for (var j = 0; j < els.length; j++) {
          if (!isElVisible(els[j])) continue;
          var txt = selectorFirstLine(els[j]);
          var aria = normText(els[j].getAttribute('aria-label') || '');
          if ((txt && opts.pattern && opts.pattern.test(txt)) || (aria && opts.pattern && opts.pattern.test(aria))) return els[j];
        }
        return null;
      }
      var direct = findTarget();
      if (direct) {
        try { direct.click(); ok = true; } catch (e) {}
        ack(ok);
        return ok;
      }
      var trigger = opts.trigger ? opts.trigger() : null;
      if (!trigger) { ack(false); return false; }
      try { trigger.click(); } catch (e) {}
      setTimeout(function () {
        var target = findTarget();
        if (target) {
          try { target.click(); ok = true; } catch (e) {}
        }
        if (ok) {
          setTimeout(function () { ack(true); }, 160);
        } else {
          closeOpenMenus();
          ack(false);
        }
      }, 210);
      return true;
    }

    function newProject() {
      function ack(v) {
        sendPort({ type: 'actionResult', action: 'newProject', ok: !!v });
        if (v) {
          setTimeout(function () { syncConversationView(true); }, 260);
          setTimeout(function () { syncConversationView(true); }, 860);
        }
      }
      function findTrigger() {
        var t = document.querySelector('[data-testid="project-selector-trigger"]');
        if (t && isElVisible(t)) return t;
        var all = document.querySelectorAll('button, [role="button"], [role="combobox"], [data-testid*="project"]');
        var fb = null;
        for (var i = 0; i < all.length; i++) {
          var el = all[i];
          if (!isElVisible(el)) continue;
          var txt = normText((el.innerText || el.textContent || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || ''));
          if (!/project/i.test(txt) || /settings|new project|create project/i.test(txt)) continue;
          if (/no project/i.test(txt)) return el;
          if (!fb && txt.length <= 60) fb = el;
        }
        return fb || t || null;
      }
      function findTarget() {
        var tids = document.querySelectorAll('[data-testid="new-project"], [data-testid="project-selector-new-project"]');
        for (var s = 0; s < tids.length; s++) if (isElVisible(tids[s])) return tids[s];
        var items = document.querySelectorAll('[role="menuitem"], [role="option"], [role="menu"] button, [role="menu"] div, li, button');
        for (var i = 0; i < items.length; i++) {
          var el = items[i];
          if (!isElVisible(el)) continue;
          var label = normText(el.innerText || el.textContent || el.getAttribute('aria-label') || el.getAttribute('title') || '');
          if (label.length > 80) continue;
          if (/^(?:new project|create project|\u65b0\u5efa\u9879\u76ee)$/i.test(label) || /new project/i.test(label) || /\u65b0\u5efa\u9879\u76ee/.test(label)) return el;
        }
        return null;
      }
      function fireClick(el) {
        try { el.focus(); } catch (e) {}
        try {
          var o = { bubbles: true, cancelable: true, view: window, button: 0, buttons: 1, detail: 1 };
          var PE = window.PointerEvent || window.MouseEvent;
          el.dispatchEvent(new PE('pointerdown', o));
          el.dispatchEvent(new MouseEvent('mousedown', o));
          el.dispatchEvent(new MouseEvent('mouseup', { bubbles: true, cancelable: true, view: window, button: 0, buttons: 0, detail: 1 }));
          el.click();
        } catch (e) { try { el.click(); } catch (e2) {} }
      }
      var trigger = findTrigger();
      if (!trigger) { closeOpenMenus(); ack(false); return false; }
      var menus = document.querySelectorAll('[role="menu"], [data-testid*="location"]');
      var closed = false;
      for (var m = 0; m < menus.length; m++) {
        if (isElVisible(menus[m]) && !findTarget()) { closeOpenMenus(); closed = true; break; }
      }
      fireClick(trigger);
      if (closed) setTimeout(function () { fireClick(trigger); }, 80);
      var attempts = 0, timer = null;
      function poll() {
        attempts++;
        var target = findTarget();
        if (target) { if (timer) clearInterval(timer); fireClick(target); ack(true); return true; }
        if (attempts >= 20) { if (timer) clearInterval(timer); closeOpenMenus(); ack(false); return false; }
        return false;
      }
      if (poll()) return true;
      timer = setInterval(poll, 100);
      return true;
    }

    function cloneFromRemote() {
      return runSelectorMenuAction('cloneFromRemote', {
        trigger: function () { return document.querySelector('[data-testid="project-selector-trigger"]'); },
        selectors: ['[data-testid="clone-from-remote"]', '[data-testid="project-selector-clone"]'],
        pattern: /^clone from remote$/i
      });
    }

    function workInNewWorktree() {
      return runSelectorMenuAction('workInNewWorktree', {
        trigger: findBranchTrigger,
        selectors: ['[data-testid="work-in-new-worktree"]', '[data-testid="worktree-create"]'],
        pattern: /^work in a new worktree$/i
      });
    }

    function openProjectSettings() {
      return runSelectorMenuAction('openProjectSettings', {
        trigger: function () { return document.querySelector('[data-testid="project-selector-trigger"]'); },
        selectors: ['[data-testid="project-settings"]', '[data-testid="project-selector-settings"]', 'button[aria-label*="project settings" i]'],
        pattern: /^project settings$/i
      });
    }

    function setPermissionPreset(payload) {
      var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
      var val = normText(data.value || data.preset || '').toLowerCase();
      var trigger = document.querySelector('[data-testid="permissions-selector-trigger"]');
      if (!val || !trigger) {
        sendPort({ type: 'actionResult', action: 'setPermissionPreset:' + val, ok: false });
        return false;
      }
      var cur = readPermissionPreset().toLowerCase();
      if (cur === val) {
        sendPort({ type: 'actionResult', action: 'setPermissionPreset:' + val, ok: true });
        return true;
      }
      var aria = String(trigger.getAttribute('aria-label') || '');
      if (trigger.getAttribute('aria-disabled') === 'true' || /cannot be changed/i.test(aria) || /disabled/i.test(String(trigger.className || ''))) {
        sendPort({ type: 'actionResult', action: 'setPermissionPreset:' + val, ok: false });
        return false;
      }
      try { trigger.click(); } catch (e) {}
      setTimeout(function () {
        var optTid = val === 'auto' ? 'permissions-preset-option-auto'
          : (val === 'turbo' ? 'permissions-preset-option-turbo' : 'permissions-preset-option-default');
        var opt = document.querySelector('[data-testid="' + optTid + '"]');
        var ok = false;
        if (opt && isElVisible(opt)) {
          try { opt.click(); ok = true; } catch (e) {}
        }
        if (!ok) closeOpenMenus();
        sendPort({ type: 'actionResult', action: 'setPermissionPreset:' + val, ok: ok });
        setTimeout(function () { reportShellState(); }, 320);
        setTimeout(function () { reportShellState(); }, 1000);
      }, 190);
      return true;
    }

    function scrapeFilePreviewText() {
      var best = '';
      try {
        var pres = document.querySelectorAll('[role="dialog"] pre, [role="dialog"] code, [role="alertdialog"] pre, [data-testid*="file-preview"] pre, [data-testid*="diff"] pre, [data-testid*="editor"] pre, pre');
        for (var i = 0; i < pres.length; i++) {
          if (!isElVisible(pres[i])) continue;
          var t = String(pres[i].innerText || pres[i].textContent || '').replace(/\u200B/g, '').trim();
          if (t.length > best.length && t.length <= 70000) best = t;
        }
        if (!best) {
          var boxes = document.querySelectorAll('[role="dialog"], [role="alertdialog"], [data-testid*="file-preview"], [data-testid*="diff-view"], [data-testid*="code-viewer"]');
          for (var b = 0; b < boxes.length; b++) {
            if (!isElVisible(boxes[b])) continue;
            var bt = normText(boxes[b].innerText || boxes[b].textContent || '');
            if (bt.length > 30 && bt.length <= 70000) { best = String(boxes[b].innerText || '').replace(/\u200B/g, '').trim(); break; }
          }
        }
      } catch (e) {}
      return best.slice(0, 64000);
    }

    function openFilePreview(payload) {
      var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
      var reqId = normText(data.requestId || '');
      var uri = normText(data.uri || '');
      var name = normText(data.name || '') || basenamePath(uri);
      var added = Number(data.added || 0) | 0;
      var removed = Number(data.removed || 0) | 0;
      if (!name) name = uri;
      function reply(text, clicked) {
        sendPort({
          type: 'filePreview',
          data: { requestId: reqId, uri: uri, name: name, added: added, removed: removed, text: String(text || '').slice(0, 64000) }
        });
        sendPort({ type: 'actionResult', action: 'openFilePreview', ok: !!clicked });
      }
      var clicked = false;
      try {
        var conv = document.querySelector('[data-testid="conversation-view"]') || document.body;
        var candidates = conv.querySelectorAll('button, [role="button"], a, [data-testid*="file"], [data-testid*="edit"]');
        var best = null, bestScore = -1;
        for (var i = 0; i < candidates.length && i < 900; i++) {
          var el = candidates[i];
          if (!isElVisible(el)) continue;
          if (el.closest && el.closest('[data-testid="agent-input-box"]')) continue;
          var txt = normText(el.innerText || el.textContent || '');
          if (!txt || txt.length > name.length + 80) continue;
          if (txt.indexOf(name) === -1 && !(uri && txt.indexOf(basenamePath(uri)) !== -1)) continue;
          var score = 1000 - txt.length;
          if (/edit|file|diff/i.test(el.getAttribute('data-testid') || '')) score += 80;
          if (score > bestScore) { bestScore = score; best = el; }
        }
        if (best) {
          try { best.click(); clicked = true; } catch (e) {}
        }
      } catch (e) {}
      if (!clicked) {
        reply('', false);
        return false;
      }
      setTimeout(function () {
        var text = scrapeFilePreviewText();
        reply(text, true);
        setTimeout(function () { syncConversationView(true); }, 420);
      }, 760);
      return true;
    }

    var lastTabCacheSentAt = 0, lastTabCacheSig = '';
    function collectTabContent(tabHint) {
      try {
        if (!isUiOwnerFrame()) return null;
        var tab = (tabHint === 'plugins' || tabHint === 'automations') ? tabHint
          : (currentMode === 'plugins' ? 'plugins' : (currentMode === 'automations' ? 'automations' : ''));
        if (!tab) return null;
        var root = document.querySelector('main') || document.body;
        if (!root) return null;
        var title = tab === 'plugins' ? 'Plugins' : 'Automations';
        var headings = root.querySelectorAll('h1, h2, [role="heading"]');
        for (var h = 0; h < headings.length; h++) {
          if (!isElVisible(headings[h])) continue;
          var ht = normText(headings[h].innerText || headings[h].textContent || '');
          if (ht.length >= 2 && ht.length <= 70 && !/^(?:automations?|plugins?|settings|profile)$/i.test(ht)) {
            title = ht; break;
          }
          if (/^(?:automations?|plugins?)$/i.test(ht) && title.length <= 9) { title = ht; break; }
        }
        var subtitle = '';
        var ps = root.querySelectorAll('p');
        for (var p = 0; p < ps.length && p < 30; p++) {
          if (!isElVisible(ps[p])) continue;
          var pt = normText(ps[p].innerText || ps[p].textContent || '');
          if (pt.length >= 10 && pt.length <= 220 && pt !== title) { subtitle = pt; break; }
        }
        var items = [], seen = {};
        var cardSel = '[data-testid*="plugin"], [data-testid*="automation"], [data-testid*="customization"], [data-testid*="skill"], article, [role="listitem"]';
        var els = root.querySelectorAll(cardSel);
        for (var i = 0; i < els.length && items.length < 30; i++) {
          var el = els[i];
          if (!isElVisible(el)) continue;
          var tid = el.getAttribute('data-testid') || '';
          if (/page|container|list|grid|search/i.test(tid)) continue;
          try { if (el.parentElement && el.parentElement.closest(cardSel) && tid && /item|card|row/i.test(tid)) {} } catch (e) {}
          var lines = String(el.innerText || '').split(/\r?\n/).map(normText).filter(Boolean);
          if (!lines.length) continue;
          var itemTitle = lines[0].slice(0, 70);
          var itemSub = lines.slice(1).join(' ').slice(0, 180);
          if (!itemTitle || /^(?:automations?|plugins?|settings|loading|no results)/i.test(itemTitle)) continue;
          var key = itemTitle + '|' + itemSub;
          if (seen[key]) continue;
          seen[key] = 1;
          items.push({ title: itemTitle, subtitle: itemSub, badge: '' });
        }
        if (!items.length) {
          var hs2 = root.querySelectorAll('h3, h4, strong');
          for (var j = 0; j < hs2.length && items.length < 30; j++) {
            if (!isElVisible(hs2[j])) continue;
            var t2 = normText(hs2[j].innerText || hs2[j].textContent || '');
            if (t2.length < 2 || t2.length > 70 || seen[t2]) continue;
            seen[t2] = 1;
            var nxt = hs2[j].nextElementSibling;
            var sub2 = nxt && isElVisible(nxt) ? normText(nxt.innerText || nxt.textContent || '').slice(0, 180) : '';
            items.push({ title: t2, subtitle: sub2, badge: '' });
          }
        }
        if (!items.length) return null;
        return { tab: tab, title: title.slice(0, 80), subtitle: subtitle.slice(0, 220), items: items, updatedAt: Date.now(), live: true };
      } catch (e) { return null; }
    }

    function captureTabCache(payload) {
      var data = typeof payload === 'string' ? JSON.parse(payload) : (payload || {});
      var tab = normText(data.tab || currentMode);
      var out = collectTabContent(tab);
      if (!out) return false;
      lastTabCacheSig = JSON.stringify({ tab: out.tab, title: out.title, subtitle: out.subtitle, items: out.items });
      lastTabCacheSentAt = Date.now();
      sendPort({ type: 'tabCache', tab: out.tab, data: out });
      return true;
    }

    function syncTabCache() {
      try {
        if (currentMode !== 'plugins' && currentMode !== 'automations') return;
        var now = Date.now();
        if (now - lastTabCacheSentAt < 1600) return;
        var out = collectTabContent(currentMode);
        if (!out || !out.items.length) return;
        var sig = JSON.stringify({ tab: out.tab, title: out.title, subtitle: out.subtitle, items: out.items });
        if (sig === lastTabCacheSig) return;
        lastTabCacheSentAt = now;
        lastTabCacheSig = sig;
        sendPort({ type: 'tabCache', tab: out.tab, data: out });
      } catch (e) {}
    }

    // ---- Automations native harvest & action playback -----------------------
    var automationRefs = { controls: {}, fields: {}, dialogActions: {}, headerActions: {} };
    var lastAutomationsSig = '';
    var automationsSyncTimer = null;
    var automationsHarvesting = false;
    var AUTOMATION_CONTROL_SEL = 'button, [role="button"], [role="switch"], [role="checkbox"], input[type="checkbox"], input[type="radio"], select, [role="tab"]';
    var AUTOMATION_DLG_ACTION_SEL = 'button, [role="button"], input[type="submit"], input[type="button"], a[href]';
    var AUTOMATION_EXCLUDE_SEL = 'nav, aside, footer, script, style, noscript, #ag-shell-welcome, [data-testid*="sidebar" i], [data-testid*="conversation-list" i], [data-testid="model-selector-panel"]';

    function isAutomationsActive() {
      try {
        if (!isUiOwnerFrame()) return false;
        if (currentMode === 'automations') return true;
        var ri = getRouteInfo();
        if (ri && ri.isAutomations) return true;
        var path = (location && location.pathname) || '';
        return /(?:^|\/)(?:automations|sidecars)(?:\/|$)/i.test(path);
      } catch (e) { return false; }
    }

    function aTrunc(v, maxLen) {
      var s = normText(v || '');
      if (maxLen && s.length > maxLen) return s.slice(0, maxLen - 1) + '…';
      return s;
    }

    function aAttr(el, name) {
      try { return el && el.getAttribute ? (el.getAttribute(name) || '') : ''; } catch (e) { return ''; }
    }

    function aInExcluded(el, scope) {
      if (!el || el.nodeType !== 1) return true;
      try {
        if (el.closest && el.closest(AUTOMATION_EXCLUDE_SEL)) return true;
        if (el.closest) {
          var hdr = el.closest('header');
          if (hdr && scope && scope !== hdr && !scope.contains(hdr)) return true;
          if (hdr && hdr !== scope && hdr.querySelector && hdr.querySelector('nav, [role="navigation"]')) return true;
        }
        var role = aAttr(el, 'role').toLowerCase();
        if (role === 'navigation' || role === 'banner' || role === 'contentinfo') return true;
      } catch (e) {}
      return false;
    }

    function aElementShown(el) {
      if (!el || el.nodeType !== 1) return false;
      try { return !!visible(el); } catch (e) { return false; }
    }

    function aControlKind(el) {
      var tag = ((el && el.tagName) || '').toLowerCase();
      var role = aAttr(el, 'role').toLowerCase();
      var type = (((el && el.getAttribute) ? el.getAttribute('type') : '') || '').toLowerCase();
      if (tag === 'select') return 'select';
      if (role === 'switch') return 'switch';
      if (role === 'checkbox' || (tag === 'input' && (type === 'checkbox' || type === 'radio'))) return 'checkbox';
      if (tag === 'a') return 'link';
      return 'button';
    }

    function aControlDisabled(el) {
      try {
        if (el && el.disabled === true) return true;
        if (el && el.hasAttribute && el.hasAttribute('disabled')) return true;
        if (aAttr(el, 'aria-disabled').toLowerCase() === 'true') return true;
      } catch (e) {}
      return false;
    }

    function aControlChecked(el) {
      try {
        if (el && el.checked === true) return true;
        if (aAttr(el, 'aria-checked').toLowerCase() === 'true') return true;
        if (aAttr(el, 'aria-pressed').toLowerCase() === 'true') return true;
      } catch (e) {}
      return false;
    }

    function aReadOptions(el) {
      var out = [];
      try {
        var opts = el && el.options;
        if (opts && opts.length) {
          for (var i = 0; i < opts.length && out.length < 20; i++) {
            out.push({
              value: String(opts[i].value || ''),
              label: aTrunc(opts[i].textContent || opts[i].label || opts[i].value || '', 80)
            });
          }
        }
      } catch (e) {}
      return out;
    }

    function aControlLabel(el, kind) {
      var t = normText(aAttr(el, 'aria-label'));
      if (!t) t = normText(aAttr(el, 'title'));
      if (!t) t = normText((el && (el.innerText || el.textContent)) || '');
      if (!t && kind === 'checkbox') {
        try {
          if (el.labels && el.labels.length) t = normText(el.labels[0].innerText || el.labels[0].textContent || '');
          if (!t && el.closest) {
            var lbl = el.closest('label');
            if (lbl) t = normText(lbl.innerText || lbl.textContent || '');
          }
        } catch (e) {}
      }
      if (!t) t = normText(aAttr(el, 'placeholder'));
      if (!t) t = normText(aAttr(el, 'name'));
      if (!t && kind === 'select') {
        try {
          var opt = el.options && el.options[el.selectedIndex];
          if (opt) t = normText(opt.textContent || opt.label || opt.value || '');
        } catch (e) {}
      }
      if (!t) t = normText((el && el.value) || '');
      return aTrunc(t || 'Action', 80);
    }

    function aMakeAction(el, id) {
      var kind = aControlKind(el);
      var a = {
        id: id,
        label: aControlLabel(el, kind),
        kind: kind,
        checked: aControlChecked(el),
        disabled: aControlDisabled(el)
      };
      if (kind === 'select') {
        a.value = String((el && el.value) || '');
        a.options = aReadOptions(el);
      }
      return a;
    }

    function aIsControlEl(el) {
      try { return !!(el && el.nodeType === 1 && el.matches && el.matches(AUTOMATION_CONTROL_SEL)); } catch (e) { return false; }
    }

    function aFindDialog() {
      try {
        var list = document.querySelectorAll('[role="dialog"], [aria-modal="true"], dialog[open]');
        var best = null;
        for (var i = 0; i < list.length; i++) {
          var el = list[i];
          if (!aElementShown(el)) continue;
          if (aInExcluded(el, null)) continue;
          best = el;
        }
        return best;
      } catch (e) { return null; }
    }

    function aFieldLabel(el, idx) {
      var t = '';
      try {
        t = normText(aAttr(el, 'aria-label'));
        if (!t && el.labels && el.labels.length) t = normText(el.labels[0].innerText || el.labels[0].textContent || '');
        if (!t && el.closest) {
          var wrap = el.closest('label');
          if (wrap) t = normText(wrap.innerText || wrap.textContent || '');
        }
        if (!t) t = normText(aAttr(el, 'placeholder'));
        if (!t) t = normText(aAttr(el, 'name'));
      } catch (e) {}
      return aTrunc(t || ('Field ' + (idx + 1)), 80);
    }

    function aParseDialog(dlg, refs) {
      if (!dlg) return null;
      try {
        var title = '';
        var heading = dlg.querySelector('h1, h2, h3, h4, [role="heading"], [data-testid*="title" i]');
        if (heading && aElementShown(heading) && !aIsControlEl(heading)) title = aTrunc(heading.textContent, 120);
        var textParts = [];
        var paras = dlg.querySelectorAll('p, [data-testid*="description" i], [role="note"]');
        for (var p = 0; p < paras.length && textParts.length < 3; p++) {
          var pe = paras[p];
          if (!aElementShown(pe) || aIsControlEl(pe)) continue;
          if (pe.closest && pe.closest('button, [role="button"]')) continue;
          var pt = aTrunc(pe.innerText || pe.textContent, 300);
          if (pt && pt !== title && textParts.indexOf(pt) < 0) textParts.push(pt);
        }
        var fields = [];
        var fEls = dlg.querySelectorAll('input:not([type="hidden"]):not([type="submit"]):not([type="button"]):not([type="reset"]), textarea, select');
        for (var i = 0; i < fEls.length && fields.length < 16; i++) {
          var fe = fEls[i];
          if (!aElementShown(fe)) continue;
          var tag = (fe.tagName || '').toLowerCase();
          var type = (aAttr(fe, 'type') || '').toLowerCase();
          var id = 'field:' + fields.length;
          var ftype = 'text';
          if (tag === 'select') ftype = 'select';
          else if (tag === 'textarea') ftype = 'textarea';
          else if (type === 'checkbox' || type === 'radio') ftype = 'checkbox';
          var fo = {
            id: id,
            label: aFieldLabel(fe, fields.length),
            type: ftype,
            value: ftype === 'checkbox' ? (fe.checked ? 'true' : 'false') : String(fe.value || ''),
            checked: !!(fe && fe.checked),
            placeholder: aTrunc(aAttr(fe, 'placeholder'), 80)
          };
          if (ftype === 'select') {
            fo.options = aReadOptions(fe);
            fo.value = String(fe.value || '');
          }
          refs.fields[id] = fe;
          fields.push(fo);
        }
        var actions = [];
        var aEls = dlg.querySelectorAll(AUTOMATION_DLG_ACTION_SEL);
        for (var ai = 0; ai < aEls.length && actions.length < 8; ai++) {
          var ae = aEls[ai];
          if (!aElementShown(ae)) continue;
          if (aInExcluded(ae, null)) continue;
          var atag = (ae.tagName || '').toLowerCase();
          if (atag === 'input' && /^(checkbox|radio)$/i.test(aAttr(ae, 'type'))) continue;
          var aid = 'dlgAct:' + actions.length;
          refs.dialogActions[aid] = ae;
          actions.push(aMakeAction(ae, aid));
        }
        if (!title && !textParts.length && !fields.length && !actions.length) return null;
        return { title: title || 'Automation', text: aTrunc(textParts.join(' '), 400), fields: fields, actions: actions };
      } catch (e) { return null; }
    }

    function aCollectText(root, skipControls) {
      var chunks = [];
      function push(t) {
        t = normText(t || '');
        if (!t) return;
        if (chunks.length && chunks[chunks.length - 1] === t) return;
        for (var i = chunks.length - 1; i >= Math.max(0, chunks.length - 4); i--) {
          if (chunks[i] === t) return;
        }
        if (chunks.length < 40) chunks.push(t);
      }
      function walk(node) {
        if (!node) return;
        if (node.nodeType === 3) { push(node.nodeValue); return; }
        if (node.nodeType !== 1) return;
        var tag = (node.tagName || '').toLowerCase();
        if (tag === 'script' || tag === 'style' || tag === 'noscript' || tag === 'svg' || tag === 'option') return;
        if (skipControls && aIsControlEl(node)) return;
        if (aInExcluded(node, root)) return;
        if (!aElementShown(node)) return;
        var c = node.firstChild;
        while (c) { walk(c); c = c.nextSibling; }
      }
      walk(root);
      return chunks;
    }

    function aCompareDom(a, b) {
      try {
        if (a === b) return 0;
        var pos = a.compareDocumentPosition(b);
        if (pos & 4) return -1;
        if (pos & 2) return 1;
      } catch (e) {}
      return 0;
    }

    function aVisibleControlsIn(container, dialogEl) {
      var out = [];
      if (!container || !container.querySelectorAll) return out;
      var nodes;
      try { nodes = container.querySelectorAll(AUTOMATION_CONTROL_SEL); } catch (e) { return out; }
      for (var i = 0; i < nodes.length; i++) {
        var el = nodes[i];
        if (dialogEl && dialogEl.contains(el)) continue;
        if (!aElementShown(el)) continue;
        if (aInExcluded(el, container)) continue;
        out.push(el);
      }
      return out;
    }

    function aPageTitle(scope) {
      try {
        var hs = scope.querySelectorAll('h1');
        for (var i = 0; i < hs.length; i++) {
          if (!aElementShown(hs[i]) || aInExcluded(hs[i], scope)) continue;
          var t = aTrunc(hs[i].textContent, 120);
          if (t) return t;
        }
      } catch (e) {}
      return 'Automations';
    }

    function aHeadingText(card, pageTitle) {
      try {
        var hs = card.querySelectorAll('h1, h2, h3, h4, h5, h6, [role="heading"]');
        for (var i = 0; i < hs.length; i++) {
          var h = hs[i];
          if (!aElementShown(h) || aIsControlEl(h)) continue;
          var ht = normText(h.textContent);
          if (!ht) continue;
          if ((h.tagName || '').toLowerCase() === 'h1' && pageTitle && ht === pageTitle) continue;
          return aTrunc(ht, 120);
        }
      } catch (e) {}
      return '';
    }

    function aHasCardMarker(el, pageTitle) {
      if (!el || el.nodeType !== 1) return false;
      try {
        var tag = (el.tagName || '').toLowerCase();
        if (tag === 'li' || tag === 'article' || tag === 'tr') return true;
        var role = aAttr(el, 'role').toLowerCase();
        if (role === 'listitem' || role === 'article' || role === 'row') return true;
        var dt = aAttr(el, 'data-testid').toLowerCase();
        if (dt && /automation|schedule|card|row|item/.test(dt)) return true;
        if (el.querySelectorAll) {
          var hs = el.querySelectorAll('h1, h2, h3, h4, h5, h6, [role="heading"]');
          var meaningful = 0;
          for (var i = 0; i < hs.length; i++) {
            var h = hs[i];
            if (!aElementShown(h) || aIsControlEl(h)) continue;
            var ht = normText(h.textContent);
            if (!ht) continue;
            if ((h.tagName || '').toLowerCase() === 'h1' && pageTitle && ht === pageTitle) continue;
            meaningful++;
          }
          if (meaningful === 1) return true;
          if (meaningful > 1) return false;
        }
      } catch (e) {}
      return false;
    }

    function aOutsideControlText(container, dialogEl) {
      var chunks = aCollectText(container, true);
      return normText(chunks.join(' '));
    }

    function aFindCardContainer(el, scope, dialogEl, pageTitle) {
      var cur = el ? el.parentElement : null;
      var depth = 0;
      var heuristic = null;
      while (cur && cur !== scope.parentElement && depth < 8) {
        if (cur === scope || cur === document.body || cur === document.documentElement) break;
        if (dialogEl && (cur === dialogEl || dialogEl.contains(cur) || cur.contains(dialogEl))) break;
        if (aInExcluded(cur, scope)) break;
        if (aElementShown(cur)) {
          var ctrls = aVisibleControlsIn(cur, dialogEl);
          var txtLen = 0;
          try { txtLen = normText(cur.innerText || cur.textContent || '').length; } catch (e) {}
          if (ctrls.length > 8 || txtLen > 1400) break;
          if (aHasCardMarker(cur, pageTitle) && txtLen >= 8) return cur;
          if (!heuristic && depth >= 1 && ctrls.length <= 4) {
            var tag = (cur.tagName || '').toLowerCase();
            if (tag !== 'header' && tag !== 'html' && tag !== 'body') {
              var ot = aOutsideControlText(cur, dialogEl);
              if (ot && ot !== pageTitle && ot.length >= 3 && ot.length <= 350) heuristic = cur;
            }
          }
        }
        cur = cur.parentElement;
        depth++;
      }
      return heuristic;
    }

    function aFindTest(id, root) {
      try {
        var list = (root || document).querySelectorAll('[data-testid="' + id + '"]');
        var first = null;
        for (var i = 0; i < list.length; i++) {
          if (!first) first = list[i];
          if (aElementShown(list[i])) return list[i];
        }
        return first;
      } catch (e) { return null; }
    }

    function aVisibleIn(root, sel) {
      try {
        var list = (root || document).querySelectorAll(sel);
        for (var i = 0; i < list.length; i++) if (aElementShown(list[i])) return list[i];
      } catch (e) {}
      return null;
    }

    function aTextOf(el) {
      if (!el) return '';
      try { return aTrunc(el.innerText || el.textContent || el.getAttribute('aria-label') || '', 240); } catch (e) { return ''; }
    }

    function aWaitFor(fn, timeoutMs) {
      return new Promise(function (resolve) {
        var start = Date.now();
        (function check() {
          var v = false;
          try { v = fn(); } catch (e) {}
          if (v) { resolve(v); return; }
          if (Date.now() - start >= timeoutMs) { resolve(false); return; }
          setTimeout(check, 70);
        })();
      });
    }

    function aPointerClick(el) {
      if (!el) return false;
      try { if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (e) {}
      try {
        var r = el.getBoundingClientRect();
        var o = { bubbles: true, cancelable: true, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, pointerId: 1, button: 0, buttons: 1 };
        if (typeof PointerEvent === 'function') {
          el.dispatchEvent(new PointerEvent('pointerdown', o));
          el.dispatchEvent(new PointerEvent('pointerup', o));
        }
        el.dispatchEvent(new MouseEvent('mousedown', o));
        el.dispatchEvent(new MouseEvent('mouseup', o));
        el.click();
        return true;
      } catch (e) {
        try { el.click(); return true; } catch (e2) { return false; }
      }
    }

    function aFormAck(requestId, ok, reason) {
      emitActionAck({ requestId: requestId || '', action: 'automationsAction', ok: !!ok, reason: normText(reason || '') });
    }

    function aScheduleField(node) {
      if (!node) return null;
      var label = aTextOf(node);
      return {
        label: label,
        value: aAttr(node, 'data-value') || aAttr(node, 'data-selected') || '',
        testid: aAttr(node, 'data-testid'),
        role: aAttr(node, 'role'),
        tag: (node.tagName || '').toLowerCase(),
        valueText: String(node.value || '')
      };
    }

    function aParseNewForm(modal) {
      var out = {
        kind: 'cloud', helper: 'Runs even when your computer is off. Schedules only.',
        name: '', namePlaceholder: 'Untitled', nameRequired: false, nameExists: '',
        prompt: '', promptPlaceholder: '', promptRequired: false,
        modelLabel: 'Gemini Flash', projectLabel: 'Standalone', projectPlaceholder: '',
        projectError: '', canSubmit: false, submitLabel: 'Create', cancelLabel: 'Cancel',
        triggerRequired: false, trigger: { present: false, canAdd: true, addLabel: 'Add schedule', repeat: null, weekday: null, time: null, timezone: '', custom: [] },
        conversationModeLabel: '', error: ''
      };
      try {
        var kind = (aAttr(modal, 'data-kind') || '').toLowerCase();
        var kt = aFindTest('automation-kind-toggle', modal);
        if (!kind && kt) kind = /local/i.test(aTextOf(kt)) ? 'local' : 'cloud';
        out.kind = kind === 'local' ? 'local' : 'cloud';
        var nameEl = aFindTest('new-sidecar-name', modal);
        if (nameEl) {
          out.name = String(nameEl.value || '');
          out.namePlaceholder = aAttr(nameEl, 'placeholder') || 'Untitled';
        }
        out.nameRequired = !!aFindTest('new-sidecar-title-required', modal);
        var existsEl = aFindTest('new-sidecar-name-exists', modal);
        if (existsEl) out.nameExists = aTextOf(existsEl);
        var promptEl = aFindTest('new-sidecar-prompt', modal);
        if (promptEl) {
          out.prompt = String(promptEl.value || '');
          out.promptPlaceholder = aAttr(promptEl, 'placeholder') || '';
        }
        out.promptRequired = !!aFindTest('new-sidecar-instructions-required', modal);
        var modelEl = aFindTest('new-sidecar-model', modal);
        if (modelEl) out.modelLabel = aTextOf(modelEl).replace(/[\u2304\u25be\u25bc\u02c5]+$/g, '').trim() || out.modelLabel;
        var projWrap = aFindTest('new-sidecar-project', modal);
        if (projWrap) {
          var projTrig = projWrap.querySelector('[role="combobox"], button, [data-testid*="trigger"]') || projWrap;
          out.projectLabel = aTextOf(projTrig).replace(/[\u2304\u25be\u25bc\u02c5]+$/g, '').trim() || 'Standalone';
          var pe = aFindTest('new-sidecar-no-project', projWrap);
          if (pe) out.projectError = aTextOf(pe);
        }
        var cm = aFindTest('new-sidecar-conversation-mode', modal);
        if (cm) out.conversationModeLabel = aTextOf(cm).replace(/[\u2304\u25be\u25bc\u02c5]+$/g, '').trim();
        var submitEl = aFindTest('new-sidecar-submit', modal);
        if (submitEl) {
          out.submitLabel = aTextOf(submitEl) || 'Create';
          out.canSubmit = !aControlDisabled(submitEl);
        }
        var btns = modal.querySelectorAll('button, [role="button"]');
        for (var b = 0; b < btns.length; b++) {
          var bt = normText(btns[b].innerText || btns[b].textContent || '');
          if (/^cancel$/i.test(bt)) { out.cancelLabel = bt; break; }
        }
        var lines = String(modal.innerText || modal.textContent || '').split(/\r?\n/);
        for (var li = 0; li < lines.length; li++) {
          var ln = normText(lines[li]);
          if (/^Runs even when your computer is off/i.test(ln) || /^Uses your local files and tools/i.test(ln)) {
            out.helper = ln;
            break;
          }
        }
        if (out.kind === 'local' && /^Runs even when/i.test(out.helper)) out.helper = 'Uses your local files and tools. Schedules only.';
        out.triggerRequired = !!aFindTest('new-sidecar-trigger-required', modal);
        var addBtn = aFindTest('new-sidecar-add-trigger', modal);
        var rmBtn = aFindTest('new-sidecar-remove-trigger', modal);
        var sched = aFindTest('automation-schedule-editor', modal);
        var trig = out.trigger;
        if (addBtn) {
          trig.canAdd = !aControlDisabled(addBtn);
          trig.addLabel = aTextOf(addBtn) || 'Add schedule';
        }
        trig.present = !!(rmBtn || sched);
        if (trig.present) {
          trig.repeat = aScheduleField(aFindTest('schedule-repeat', modal));
          trig.weekday = aScheduleField(aFindTest('schedule-weekday', modal));
          trig.time = aScheduleField(aFindTest('schedule-time', modal));
          var tz = aFindTest('schedule-timezone', modal);
          trig.timezone = aTextOf(tz);
          var customRoot = aFindTest('schedule-custom', modal);
          if (customRoot) {
            var cfgs = ['schedule-every-hours', 'schedule-custom-unit', 'schedule-day-of-month'];
            for (var cf = 0; cf < cfgs.length; cf++) {
              var ce = aFindTest(cfgs[cf], customRoot);
              if (!ce) continue;
              var info = aScheduleField(ce);
              info.testid = cfgs[cf];
              info.label = aAttr(ce, 'aria-label') || aAttr(ce, 'placeholder') || info.label || cfgs[cf];
              info.tag = (ce.tagName || '').toLowerCase();
              info.inputType = aAttr(ce, 'type') || '';
              info.valueText = String(ce.value || '');
              trig.custom.push(info);
            }
          }
        }
        var alertEl = modal.querySelector('[role="alert"], [data-testid*="error" i]');
        if (alertEl && aElementShown(alertEl)) out.error = aTextOf(alertEl);
      } catch (e) {}
      return out;
    }

    function aDropdownConfig(field, msg) {
      var f = normText(field || '').toLowerCase();
      if (f.indexOf('testid:') === 0) {
        var tid = f.slice(7);
        return { triggerSel: '[data-testid="' + tid + '"]', triggerSel2: '', optionSel: '[data-testid="' + tid + '-option"], [role="option"]' };
      }
      switch (f) {
        case 'model': return { triggerSel: '[data-testid="new-sidecar-model"]', optionSel: '[data-testid="sidecar-model-option"], [data-testid="new-sidecar-model-option"], [role="option"]' };
        case 'kind': return { triggerSel: '[data-testid="automation-kind-toggle"]', optionSel: '[data-testid="automation-kind-toggle-option"], [role="option"], [role="menuitem"]' };
        case 'conversationmode': return { triggerSel: '[data-testid="new-sidecar-conversation-mode"]', optionSel: '[data-testid="new-sidecar-conversation-mode-option"], [role="option"]' };
        case 'project': return { triggerSel: '[data-testid="new-sidecar-project"] [role="combobox"], [data-testid="new-sidecar-project"] button, [data-testid="new-sidecar-project"]', optionSel: '[role="option"]' };
        case 'repeat': return { triggerSel: '[data-testid="schedule-repeat"]', optionSel: '[data-testid="schedule-repeat-option"], [role="option"]' };
        case 'weekday': return { triggerSel: '[data-testid="schedule-weekday"]', optionSel: '[data-testid="schedule-weekday-option"], [role="option"]' };
        case 'time': return { triggerSel: '[data-testid="schedule-time"]', optionSel: '[data-testid="schedule-time-option"], [role="option"]' };
        default: return null;
      }
    }

    var automationDropdownRefs = [];
    var automationDropdownField = '';

    function aCollectVisibleOptions(cfg, trigger, field) {
      var outs = [], nodes = [];
      try {
        var sels = String(cfg.optionSel || '').split(',');
        for (var s = 0; s < sels.length; s++) {
          var list = document.querySelectorAll(normText(sels[s]));
          for (var i = 0; i < list.length; i++) {
            var el = list[i];
            if (!aElementShown(el)) continue;
            if (trigger && el === trigger) continue;
            if (nodes.indexOf(el) >= 0) continue;
            var parent = el.parentElement;
            var isOpt = (aAttr(el, 'role').toLowerCase() === 'option') || /option/i.test(aAttr(el, 'data-testid')) || /model-option/i.test(aAttr(el, 'data-testid'));
            if (!isOpt && el.tagName !== 'OPTION') continue;
            nodes.push(el);
          }
        }
        var seen = {};
        for (var n = 0; n < nodes.length; n++) {
          var node = nodes[n];
          var label = aTextOf(node);
          if (!label) continue;
          var val = aAttr(node, 'data-value') || aAttr(node, 'data-model') || aAttr(node, 'data-location-id') || aAttr(node, 'value') || '';
          var key = (val || '') + '|' + label;
          if (seen[key]) continue;
          seen[key] = 1;
          node.setAttribute('data-ag-auto-opt', String(outs.length));
          outs.push({ index: outs.length, label: label, value: val, selected: !!(aControlChecked(node) || /selected/i.test(aAttr(node, 'data-state'))) });
          automationDropdownRefs[outs.length - 1] = node;
        }
      } catch (e) {}
      return outs;
    }

    async function openAutomationDropdown(msg) {
      var field = normText(msg && msg.field || '');
      var reqId = normText(msg && msg.requestId || '');
      try {
        var modal = aFindTest('new-sidecar-modal');
        if (!modal) return;
        var cfg = aDropdownConfig(field, msg);
        if (!cfg) { sendPort({ type: 'automationsDropdown', field: field, ok: false, reason: 'unknown_field' }); return; }
        var trigger = null;
        var sels = cfg.triggerSel.split(',');
        for (var s = 0; s < sels.length && !trigger; s++) trigger = aVisibleIn(modal, normText(sels[s])) || aVisibleIn(document, normText(sels[s]));
        if (!trigger) { sendPort({ type: 'automationsDropdown', field: field, ok: false, reason: 'trigger_missing' }); return; }
        automationDropdownRefs = [];
        automationDropdownField = field;
        aPointerClick(trigger);
        var options = await aWaitFor(function () {
          var o = aCollectVisibleOptions(cfg, trigger, field);
          return o.length ? o : false;
        }, 2400);
        sendPort({ type: 'automationsDropdown', field: field, ok: !!options, options: options || [], selected: aTextOf(trigger), requestId: reqId, reason: options ? '' : 'no_options' });
      } catch (e) {
        sendPort({ type: 'automationsDropdown', field: field, ok: false, options: [], reason: 'dropdown_failed', requestId: reqId });
      }
    }

    async function chooseAutomationOption(msg) {
      var field = normText(msg && msg.field || '');
      var reqId = normText(msg && msg.requestId || '');
      var wantVal = msg && msg.value != null ? String(msg.value) : '';
      var wantLabel = normText(msg && msg.label || '');
      var idx = msg && typeof msg.index === 'number' ? msg.index : -1;
      try {
        var modal = aFindTest('new-sidecar-modal');
        if (!modal) { aFormAck(reqId, false, 'automation_form_missing'); return; }
        var cfg = aDropdownConfig(field, msg);
        var picked = null;
        if (idx >= 0 && automationDropdownRefs[idx] && automationDropdownRefs[idx].isConnected !== false) picked = automationDropdownRefs[idx];
        if (!picked && cfg) {
          var opts = aCollectVisibleOptions(cfg, null, field);
          for (var i = 0; i < opts.length; i++) {
            if ((wantVal && opts[i].value === wantVal) || (wantLabel && opts[i].label === wantLabel)) { picked = automationDropdownRefs[i]; break; }
          }
          if (!picked && opts.length === 1) picked = automationDropdownRefs[0];
        }
        if (!picked) { aFormAck(reqId, false, 'automation_option_missing'); return; }
        aPointerClick(picked);
        await aWaitFor(function () { return !picked.isConnected || !aElementShown(picked); }, 1200);
        await new Promise(function (r) { setTimeout(r, 180); });
        harvestAutomations(true);
        aFormAck(reqId, true, '');
      } catch (e) { aFormAck(reqId, false, 'automation_option_failed'); }
    }

    function setAutomationField(msg) {
      var reqId = normText(msg && msg.requestId || '');
      try {
        var modal = aFindTest('new-sidecar-modal');
        if (!modal) { if (reqId) aFormAck(reqId, false, 'automation_form_missing'); return; }
        var field = normText(msg && msg.field || '').toLowerCase();
        var el = null;
        if (field === 'name') el = aFindTest('new-sidecar-name', modal);
        else if (field === 'prompt') el = aFindTest('new-sidecar-prompt', modal);
        else if (field.indexOf('testid:') === 0) el = aFindTest(field.slice(7), modal);
        if (!el) { if (reqId) aFormAck(reqId, false, 'automation_field_missing'); return; }
        aSetNativeValue(el, msg && msg.value != null ? String(msg.value) : '');
        setTimeout(function () { try { harvestAutomations(true); } catch (e) {} }, 40);
        if (reqId) setTimeout(function () { aFormAck(reqId, true, ''); }, 60);
      } catch (e) { if (reqId) aFormAck(reqId, false, 'automation_field_failed'); }
    }

    async function openAutomationNew(msg) {
      var reqId = normText(msg && msg.requestId || '');
      try {
        var btn = aFindTest('sidecar-new-button') || aVisibleIn(document, '[data-testid="sidecar-new-button"]');
        if (!btn) { aFormAck(reqId, false, 'automation_new_missing'); return; }
        aPointerClick(btn);
        var modal = await aWaitFor(function () { return aFindTest('new-sidecar-modal'); }, 2800);
        if (!modal) { aFormAck(reqId, false, 'automation_form_missing'); return; }
        await new Promise(function (r) { setTimeout(r, 140); });
        harvestAutomations(true);
        aFormAck(reqId, true, '');
      } catch (e) { aFormAck(reqId, false, 'automation_new_failed'); }
    }

    async function addAutomationTrigger(msg) {
      var reqId = normText(msg && msg.requestId || '');
      try {
        var modal = aFindTest('new-sidecar-modal');
        if (!modal) { aFormAck(reqId, false, 'automation_form_missing'); return; }
        var btn = aFindTest('new-sidecar-add-trigger', modal);
        if (!btn) { aFormAck(reqId, false, 'automation_add_trigger_missing'); return; }
        aPointerClick(btn);
        await aWaitFor(function () { return aFindTest('automation-schedule-editor', modal) || aFindTest('new-sidecar-remove-trigger', modal); }, 2400);
        await new Promise(function (r) { setTimeout(r, 120); });
        harvestAutomations(true);
        aFormAck(reqId, true, '');
      } catch (e) { aFormAck(reqId, false, 'automation_add_trigger_failed'); }
    }

    async function removeAutomationTrigger(msg) {
      var reqId = normText(msg && msg.requestId || '');
      try {
        var modal = aFindTest('new-sidecar-modal');
        if (!modal) { aFormAck(reqId, false, 'automation_form_missing'); return; }
        var btn = aFindTest('new-sidecar-remove-trigger', modal);
        if (!btn) { aFormAck(reqId, false, 'automation_remove_trigger_missing'); return; }
        aPointerClick(btn);
        await aWaitFor(function () { return !aFindTest('automation-schedule-editor', modal); }, 1600);
        await new Promise(function (r) { setTimeout(r, 100); });
        harvestAutomations(true);
        aFormAck(reqId, true, '');
      } catch (e) { aFormAck(reqId, false, 'automation_remove_trigger_failed'); }
    }

    async function submitAutomationNew(msg) {
      var reqId = normText(msg && msg.requestId || '');
      try {
        var modal = aFindTest('new-sidecar-modal');
        if (!modal) { aFormAck(reqId, false, 'automation_form_missing'); return; }
        if (msg && typeof msg.name === 'string') {
          var ne = aFindTest('new-sidecar-name', modal);
          if (ne) aSetNativeValue(ne, msg.name);
        }
        if (msg && typeof msg.prompt === 'string') {
          var pe = aFindTest('new-sidecar-prompt', modal);
          if (pe) aSetNativeValue(pe, msg.prompt);
        }
        await new Promise(function (r) { setTimeout(r, 160); });
        var btn = aFindTest('new-sidecar-submit', modal);
        if (!btn) { aFormAck(reqId, false, 'automation_submit_missing'); return; }
        if (aControlDisabled(btn)) { aFormAck(reqId, false, 'automation_submit_disabled'); return; }
        aPointerClick(btn);
        var gone = await aWaitFor(function () { return !aFindTest('new-sidecar-modal'); }, 7000);
        await new Promise(function (r) { setTimeout(r, 240); });
        harvestAutomations(true);
        if (gone) aFormAck(reqId, true, '');
        else {
          var errEl = modal.querySelector('[role="alert"], [data-testid*="error" i]');
          aFormAck(reqId, false, errEl ? aTrunc(aTextOf(errEl), 80) : 'automation_submit_unconfirmed');
        }
      } catch (e) { aFormAck(reqId, false, 'automation_submit_failed'); }
    }

    async function cancelAutomationNew(msg) {
      var reqId = normText(msg && msg.requestId || '');
      try {
        var modal = aFindTest('new-sidecar-modal');
        if (!modal) { aFormAck(reqId, true, ''); return; }
        var btns = modal.querySelectorAll('button, [role="button"]'), cancelBtn = null;
        for (var i = 0; i < btns.length; i++) {
          if (aElementShown(btns[i]) && /^cancel$/i.test(normText(btns[i].innerText || btns[i].textContent || ''))) { cancelBtn = btns[i]; break; }
        }
        if (cancelBtn) aPointerClick(cancelBtn);
        if (!cancelBtn || aFindTest('new-sidecar-modal')) {
          try {
            var o = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true };
            modal.dispatchEvent(new KeyboardEvent('keydown', o));
            document.dispatchEvent(new KeyboardEvent('keydown', o));
          } catch (e) {}
        }
        await aWaitFor(function () { return !aFindTest('new-sidecar-modal'); }, 1800);
        await new Promise(function (r) { setTimeout(r, 120); });
        harvestAutomations(true);
        aFormAck(reqId, true, '');
      } catch (e) { aFormAck(reqId, false, 'automation_cancel_failed'); }
    }

    function harvestAutomations(forceSync) {
      if (!isUiOwnerFrame()) return null;
      if (automationsHarvesting) return null;
      var active = false;
      try {
        if (!isAutomationsActive()) {
          var np = {
            ok: false,
            reason: 'not_on_automations_route',
            route: (location && location.pathname) || '',
            url: (location && location.href) || '',
            capturedAt: Date.now()
          };
          var nsig = 'off:' + np.route;
          if (forceSync || nsig !== lastAutomationsSig) {
            lastAutomationsSig = nsig;
            try { legacyBridge('syncAutomations', JSON.stringify(np)); } catch (e) {}
          }
          return np;
        }
        active = true;
        automationsHarvesting = true;
        var newModal = aFindTest('new-sidecar-modal');
        if (newModal) {
          var formOut = aParseNewForm(newModal);
          var np = {
            ok: true,
            screen: 'new',
            route: (location && location.pathname) || '',
            url: (location && location.href) || '',
            title: 'Automations',
            capturedAt: Date.now(),
            items: [],
            headerActions: [],
            dialog: null,
            form: formOut
          };
          var nsig = '';
          try { nsig = JSON.stringify(np); } catch (e) { nsig = 'new:' + Date.now(); }
          if (forceSync || nsig !== lastAutomationsSig) {
            lastAutomationsSig = nsig;
            try { legacyBridge('syncAutomations', JSON.stringify(np)); } catch (e) {}
          }
          return np;
        }
        var refs = { controls: {}, fields: {}, dialogActions: {}, headerActions: {} };
        automationRefs = refs;
        var scope = null;
        var cands = document.querySelectorAll('main, [role="main"], #main-content');
        for (var si = 0; si < cands.length; si++) {
          if (aElementShown(cands[si])) { scope = cands[si]; break; }
        }
        if (!scope) scope = document.body;
        if (!scope) return null;
        var pageTitle = aPageTitle(scope);
        var dialogEl = aFindDialog();
        var dialog = aParseDialog(dialogEl, refs);
        var controls = [];
        var allCtrls = scope.querySelectorAll(AUTOMATION_CONTROL_SEL);
        for (var ci = 0; ci < allCtrls.length && controls.length < 120; ci++) {
          var c = allCtrls[ci];
          if (dialogEl && dialogEl.contains(c)) continue;
          if (!aElementShown(c)) continue;
          if (aInExcluded(c, scope)) continue;
          controls.push(c);
        }
        var cardMap = [];
        var loose = [];
        for (var k = 0; k < controls.length; k++) {
          var ctrl = controls[k];
          var container = aFindCardContainer(ctrl, scope, dialogEl, pageTitle);
          if (container) {
            var existing = null;
            for (var m = 0; m < cardMap.length; m++) if (cardMap[m].el === container) { existing = cardMap[m]; break; }
            if (!existing) { existing = { el: container, controls: [] }; cardMap.push(existing); }
            existing.controls.push(ctrl);
          } else {
            loose.push(ctrl);
          }
        }
        if (loose.length && cardMap.length) {
          var stillLoose = [];
          for (var li = 0; li < loose.length; li++) {
            var lc = loose[li];
            var placed = false;
            for (var mi = 0; mi < cardMap.length; mi++) {
              if (cardMap[mi].el !== lc && cardMap[mi].el.contains(lc)) {
                if (cardMap[mi].controls.length < 8) cardMap[mi].controls.push(lc);
                placed = true;
                break;
              }
            }
            if (!placed) stillLoose.push(lc);
          }
          loose = stillLoose;
        }
        cardMap.sort(function (a, b) { return aCompareDom(a.el, b.el); });
        var items = [];
        for (var gi = 0; gi < cardMap.length && items.length < 30; gi++) {
          var g = cardMap[gi];
          if (!g.controls.length) continue;
          var seen = [];
          var actions = [];
          for (var aj = 0; aj < g.controls.length && actions.length < 8; aj++) {
            var ac = g.controls[aj];
            if (seen.indexOf(ac) >= 0) continue;
            seen.push(ac);
            var aid = 'act:' + gi + ':' + actions.length;
            refs.controls[aid] = ac;
            actions.push(aMakeAction(ac, aid));
          }
          if (!actions.length) continue;
          var chunks = aCollectText(g.el, true);
          var title = aHeadingText(g.el, pageTitle);
          var status = '';
          var metaParts = [];
          var remaining = [];
          try {
            var sels = g.el.querySelectorAll('[data-testid*="status" i], [data-testid*="badge" i], [class*="badge" i]');
            for (var bi = 0; bi < sels.length; bi++) {
              if (!aElementShown(sels[bi])) continue;
              var bt = aTrunc(sels[bi].textContent, 40);
              if (bt && !status) status = bt;
            }
          } catch (e) {}
          for (var ck = 0; ck < chunks.length; ck++) {
            var chunk = chunks[ck];
            if (!chunk) continue;
            if (title && chunk === title) continue;
            if (pageTitle && chunk === pageTitle) continue;
            if (!status && /^(active|paused|enabled|disabled|running|scheduled|failed|idle|draft|error|pending|success|completed|已启用|已暂停|运行中|已失败|待处理|已计划|已完成|草稿)$/i.test(chunk)) {
              status = aTrunc(chunk, 40);
              continue;
            }
            if (/^(every|daily|weekly|hourly|monthly|cron|next run|last run|schedule|scheduled|in \d+|\d+ (?:min|hour|day|week|month))|分钟|小时|每天|每周|每月|下次运行|上次运行|周期|频率/i.test(chunk) && chunk.length <= 100) {
              if (metaParts.length < 3 && metaParts.indexOf(chunk) < 0) metaParts.push(chunk);
              continue;
            }
            if (remaining.indexOf(chunk) < 0) remaining.push(chunk);
          }
          if (!title) {
            for (var rt = 0; rt < remaining.length; rt++) {
              if (remaining[rt].length <= 80) { title = remaining[rt]; remaining.splice(rt, 1); break; }
            }
          }
          if (!title) title = actions[0].label;
          items.push({
            id: 'card:' + gi,
            title: aTrunc(title, 120),
            subtitle: aTrunc(remaining.join(' · '), 240),
            status: aTrunc(status, 40),
            meta: aTrunc(metaParts.join(' · '), 80),
            actions: actions
          });
        }
        var headerActions = [];
        for (var hi = 0; hi < loose.length && headerActions.length < 8; hi++) {
          var he = loose[hi];
          var hid = 'head:' + headerActions.length;
          refs.headerActions[hid] = he;
          headerActions.push(aMakeAction(he, hid));
        }
        var subtitle = '';
        try {
          var pEl = scope.querySelector('h1 + p, header p, [data-testid*="page-description" i], [data-testid*="subtitle" i]');
          if (!pEl) pEl = scope.querySelector('p');
          if (pEl && aElementShown(pEl) && !aIsControlEl(pEl)) subtitle = aTrunc(pEl.textContent, 200);
        } catch (e) {}
        var payload = {
          ok: true,
          screen: 'list',
          route: (location && location.pathname) || '',
          url: (location && location.href) || '',
          title: pageTitle,
          subtitle: subtitle,
          empty: items.length === 0 && headerActions.length === 0,
          listEmpty: items.length === 0,
          emptyTitle: 'No automations yet',
          emptyBody: "Run a prompt on a schedule, like a morning summary of yesterday's changes. Runs show up here.",
          capturedAt: Date.now(),
          items: items,
          headerActions: headerActions,
          dialog: dialog
        };
        var sigObj = { ok: true, route: payload.route, title: payload.title, subtitle: payload.subtitle, empty: payload.empty, items: items, headerActions: headerActions, dialog: dialog };
        var sig = '';
        try { sig = JSON.stringify(sigObj); } catch (e) { sig = ''; }
        if (forceSync || sig !== lastAutomationsSig) {
          lastAutomationsSig = sig;
          try { legacyBridge('syncAutomations', JSON.stringify(payload)); } catch (e) {}
        }
        return payload;
      } catch (e) {
        return null;
      } finally {
        if (active) automationsHarvesting = false;
      }
    }

    function scheduleAutomationsSync(delayMs) {
      if (!isAutomationsActive()) return;
      if (automationsSyncTimer) clearTimeout(automationsSyncTimer);
      automationsSyncTimer = setTimeout(function () {
        automationsSyncTimer = null;
        harvestAutomations(false);
      }, typeof delayMs === 'number' ? delayMs : 180);
    }

    function aDispatch(el, name) {
      try { el.dispatchEvent(new Event(name, { bubbles: true })); }
      catch (e) { try { el.dispatchEvent(new Event(name)); } catch (e2) {} }
    }

    function aSetNativeValue(el, val) {
      var str = String(val == null ? '' : val);
      try {
        var tag = (el.tagName || '').toLowerCase();
        var proto = tag === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
        var desc = Object.getOwnPropertyDescriptor(proto, 'value');
        if (desc && typeof desc.set === 'function') desc.set.call(el, str);
        else el.value = str;
      } catch (e) { try { el.value = str; } catch (e2) {} }
      aDispatch(el, 'input');
      aDispatch(el, 'change');
    }

    function aSetSelectValue(el, val) {
      var str = String(val == null ? '' : val);
      try {
        var targetIndex = -1;
        if (el.options) {
          for (var i = 0; i < el.options.length; i++) {
            if (String(el.options[i].value) === str) { targetIndex = i; break; }
          }
          if (targetIndex < 0) {
            for (var j = 0; j < el.options.length; j++) {
              if (normText(el.options[j].textContent || el.options[j].label || '') === normText(str)) { targetIndex = j; break; }
            }
          }
        }
        if (targetIndex >= 0) {
          el.selectedIndex = targetIndex;
          var v = el.options[targetIndex].value;
          try {
            var desc = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value');
            if (desc && typeof desc.set === 'function') desc.set.call(el, v);
            else el.value = v;
          } catch (e) { try { el.value = v; } catch (e2) {} }
        }
      } catch (e) {}
      aDispatch(el, 'input');
      aDispatch(el, 'change');
    }

    function aApplyFields(fields) {
      if (!fields || typeof fields !== 'object') return;
      var count = 0;
      for (var key in fields) {
        if (!Object.prototype.hasOwnProperty.call(fields, key)) continue;
        if (++count > 20) break;
        var el = automationRefs.fields[key];
        if (!el || !aElementShown(el)) continue;
        var v = fields[key];
        var tag = (el.tagName || '').toLowerCase();
        var type = aAttr(el, 'type').toLowerCase();
        if (tag === 'select') { aSetSelectValue(el, v); continue; }
        if (tag === 'input' && (type === 'checkbox' || type === 'radio')) {
          var desired = v === true || v === 1 || /^(true|1|on|yes)$/i.test(String(v));
          if (type === 'radio') {
            if (desired && !el.checked) { try { el.click(); } catch (e) {} }
          } else if (!!el.checked !== desired) {
            try { el.checked = desired; } catch (e) {}
            aDispatch(el, 'input');
            aDispatch(el, 'change');
          }
          continue;
        }
        aSetNativeValue(el, v == null ? '' : v);
      }
    }

    function performAutomationAction(msg) {
      var requestId = normText((msg && msg.requestId) || '');
      var actionId = normText((msg && (msg.actionId || msg.id)) || '');
      var acked = false;
      function ack(ok, reason) {
        if (acked) return;
        acked = true;
        emitActionAck({ requestId: requestId, action: 'automationsAction', ok: !!ok, reason: normText(reason || '') });
      }
      try {
        if (!actionId) { ack(false, 'automation_action_missing'); return; }
        function findEl() {
          return automationRefs.controls[actionId] || automationRefs.dialogActions[actionId] || automationRefs.headerActions[actionId] || null;
        }
        var el = findEl();
        if (!el || el.isConnected === false) {
          harvestAutomations(false);
          el = findEl();
        }
        var fields = (msg && msg.fields) || null;
        if (typeof fields === 'string') { try { fields = JSON.parse(fields); } catch (e) { fields = null; } }
        var appliedFields = false;
        if (fields && typeof fields === 'object') {
          var needFieldsHarvest = false;
          for (var fk in fields) {
            if (Object.prototype.hasOwnProperty.call(fields, fk) && !automationRefs.fields[fk]) { needFieldsHarvest = true; break; }
          }
          if (needFieldsHarvest) {
            harvestAutomations(false);
            el = findEl();
          }
          aApplyFields(fields);
          appliedFields = true;
        }
        if (!el || el.isConnected === false) {
          harvestAutomations(false);
          el = findEl();
        }
        if (!el) { ack(false, 'automation_action_missing'); return; }
        if (aControlDisabled(el)) { ack(false, 'automation_action_disabled'); return; }
        function actuate() {
          try {
            var kind = aControlKind(el);
            var hasValue = !!(msg && Object.prototype.hasOwnProperty.call(msg, 'value') && msg.value !== null && typeof msg.value !== 'undefined');
            if (kind === 'select' && hasValue) {
              aSetSelectValue(el, msg.value);
            } else if (kind === 'switch' || kind === 'checkbox') {
              var shouldClick = !hasValue;
              if (hasValue) {
                var desired = msg.value === true || msg.value === 1 || /^(true|1|on|yes)$/i.test(String(msg.value));
                var isNativeInput = (el.tagName || '').toLowerCase() === 'input';
                var current = isNativeInput ? !!el.checked : (aAttr(el, 'aria-checked').toLowerCase() === 'true' || aAttr(el, 'aria-pressed').toLowerCase() === 'true');
                shouldClick = current !== desired;
              }
              if (shouldClick) {
                try { if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (e) {}
                el.click();
              }
            } else {
              try { if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (e) {}
              el.click();
            }
            setTimeout(function () {
              try { harvestAutomations(true); } catch (e) {}
              try { setTimeout(function () { if (isAutomationsActive()) harvestAutomations(false); }, 550); } catch (e) {}
              ack(true, '');
            }, 450);
          } catch (e) {
            ack(false, 'automation_click_failed');
          }
        }
        if (appliedFields) setTimeout(actuate, 40);
        else actuate();
      } catch (e) {
        ack(false, 'automation_click_failed');
      }
    }


    // ---- Plugins native location selector bridge ----------------------------
    var pluginsLocRefs = [];
    var pluginsLocTriggerRef = null;
    var pluginsLocProgrammatic = false;
    var pluginsLocGuardInstalled = false;

    function isPluginsActive() {
      try {
        if (currentMode === 'plugins') return true;
        return !!document.documentElement && document.documentElement.getAttribute('data-ag-tab') === 'plugins';
      } catch (e) { return false; }
    }

    function pluginsLocCleanup() {
      try {
        var marks = document.querySelectorAll('[data-ag-loc-idx]');
        for (var i = 0; i < marks.length; i++) marks[i].removeAttribute('data-ag-loc-idx');
      } catch (e) {}
      pluginsLocRefs = [];
      pluginsLocTriggerRef = null;
    }

    function pluginsLocRows(trigger) {
      var out = [];
      try {
        var sels = [
          '[data-testid="location-cloud"]',
          '[data-testid="location-remote"]',
          '[data-testid="location-this"]',
          '[data-testid="location-this-computer"]',
          '[data-testid="location-local"]',
          '[data-testid="location-machine"]',
          '[data-testid="location-ssh"]',
          '[role="menuitem"]',
          '[role="option"]',
          '[data-radix-popper-content-wrapper] button',
          '[data-radix-popper-content-wrapper] [role="button"]',
          '[data-testid*="location-selector"] button',
          '[data-testid*="location-selector"] [role="menuitem"]'
        ];
        for (var s = 0; s < sels.length; s++) {
          var nodes = document.querySelectorAll(sels[s]);
          for (var i = 0; i < nodes.length; i++) {
            var el = nodes[i];
            if (!el || el === trigger) continue;
            if (trigger && trigger.contains && trigger.contains(el)) continue;
            if (el.closest && el.closest('[data-testid="location-selector-trigger"], [data-testid="instance-selector-trigger"]')) continue;
            if (!aElementShown(el)) continue;
            var tid = aAttr(el, 'data-testid');
            var isRow = /^location-(?:cloud|remote|this|this-computer|local|machine|ssh)$/i.test(tid);
            if (!isRow) {
              var pop = el.closest && el.closest('[data-radix-popper-content-wrapper], [role="menu"], [role="dialog"], [role="listbox"], [data-testid*="location-selector-popover"], [data-testid*="location-selector-content"]');
              if (!pop) continue;
            }
            if (out.indexOf(el) < 0) out.push(el);
          }
        }
        // Prefer the deepest clickable row when a container and its button both match.
        out = out.filter(function (el, i) {
          for (var j = 0; j < out.length; j++) {
            if (i !== j && el.contains && el.contains(out[j])) return false;
          }
          return true;
        });
      } catch (e) {}
      return out;
    }

    function pluginsLocExtract(el, idx) {
      var raw = '';
      try { raw = String(el.innerText || el.textContent || ''); } catch (e) {}
      var lines = raw.split(/\n+/).map(normText).filter(function (x) { return !!x; });
      var label = normText(aAttr(el, 'data-location-label') || aAttr(el, 'data-label') || '');
      var subtitle = normText(aAttr(el, 'data-location-subtitle') || aAttr(el, 'data-subtitle') || '');
      if (!label) {
        if (lines.length >= 2) {
          label = lines[0];
          if (!subtitle) subtitle = lines.slice(1).join(' ');
        } else if (lines.length === 1) {
          label = lines[0];
        } else {
          label = normText(aAttr(el, 'aria-label') || '');
        }
      }
      var sel = /^true$/i.test(aAttr(el, 'aria-selected')) || /^true$/i.test(aAttr(el, 'aria-checked')) ||
        /checked|active|selected/i.test(aAttr(el, 'data-state'));
      if (!sel && el.parentElement) {
        sel = /checked|active|selected/i.test(aAttr(el.parentElement, 'data-state')) ||
          /^true$/i.test(aAttr(el.parentElement, 'aria-selected'));
      }
      if (!sel) {
        try {
          sel = !!el.querySelector('[data-testid*="check" i], [aria-label*="selected" i], svg[class*="check" i]');
        } catch (e) {}
      }
      var disabled = !!el.disabled || /^true$/i.test(aAttr(el, 'aria-disabled')) ||
        /disabled/i.test(aAttr(el, 'data-disabled')) || /disabled/i.test(aAttr(el, 'data-state'));
      var tid = aAttr(el, 'data-testid');
      var kind = '';
      if (/cloud|remote/i.test(tid)) kind = 'cloud';
      else if (/machine|local|this/i.test(tid)) kind = 'machine';
      else if (/ssh/i.test(tid) || /ssh/i.test(label)) kind = 'ssh';
      return {
        index: idx,
        label: aTrunc(label || ('Location ' + (idx + 1)), 120),
        subtitle: aTrunc(subtitle, 180),
        testid: tid,
        selected: !!sel,
        disabled: !!disabled,
        kind: kind
      };
    }

    async function openPluginsLocationPopup(trigger) {
      if (!trigger) return;
      try {
        pluginsLocCleanup();
        pluginsLocTriggerRef = trigger;
        pluginsLocProgrammatic = true;
        try { aPointerClick(trigger); } finally { pluginsLocProgrammatic = false; }
        var rows = await aWaitFor(function () {
          var r = pluginsLocRows(trigger);
          return r.length ? r : false;
        }, 2200);
        rows = rows || pluginsLocRows(trigger);
        var items = [];
        for (var i = 0; i < rows.length; i++) {
          rawSetAttribute(rows[i], 'data-ag-loc-idx', String(i));
          pluginsLocRefs[i] = rows[i];
          items.push(pluginsLocExtract(rows[i], i));
        }
        sendPort({
          type: 'locationPopup',
          triggerLabel: aTrunc(aTextOf(trigger), 120),
          ok: items.length > 0,
          reason: items.length ? '' : 'no_options',
          items: items
        });
      } catch (e) {
        sendPort({ type: 'locationPopup', triggerLabel: '', ok: false, reason: 'location_popup_failed', items: [] });
      }
    }

    function rawSetAttribute(el, k, v) {
      try { if (el && el.setAttribute) el.setAttribute(k, v); } catch (e) {}
    }

    function pluginsLocAck(reqId, ok, reason) {
      emitActionAck({ requestId: reqId || '', action: 'locationPopup', ok: !!ok, reason: normText(reason || '') });
    }

    async function selectPluginsLocationPopup(msg) {
      var reqId = normText(msg && msg.requestId || '');
      var idx = msg && msg.index != null ? Number(msg.index) : -1;
      try {
        var el = (idx >= 0 && pluginsLocRefs[idx] && pluginsLocRefs[idx].isConnected !== false)
          ? pluginsLocRefs[idx]
          : document.querySelector('[data-ag-loc-idx="' + idx + '"]');
        if (!el) { pluginsLocAck(reqId, false, 'location_option_missing'); return; }
        aPointerClick(el);
        await new Promise(function (r) { setTimeout(r, 180); });
        pluginsLocCleanup();
        pluginsLocAck(reqId, true, '');
      } catch (e) { pluginsLocAck(reqId, false, 'location_option_failed'); }
    }

    function closePluginsLocationPopup(msg) {
      var reqId = normText(msg && msg.requestId || '');
      try {
        var o = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true };
        document.dispatchEvent(new KeyboardEvent('keydown', o));
        if (pluginsLocRefs.length) {
          try {
            var b = document.body;
            if (b) b.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, cancelable: true, clientX: 2, clientY: 2 }));
          } catch (e2) {}
        }
      } catch (e) {}
      pluginsLocCleanup();
      pluginsLocAck(reqId, true, '');
    }

    function installPluginsLocationBridge() {
      if (pluginsLocGuardInstalled) return;
      pluginsLocGuardInstalled = true;
      document.addEventListener('click', function (ev) {
        if (!ev || !ev.isTrusted) return;
        if (pluginsLocProgrammatic) return;
        if (!isPluginsActive() || !isUiOwnerFrame()) return;
        var t = ev.target;
        if (t && t.closest && t.closest('[data-ag-loc-idx]')) return;
        var trig = t && t.closest ? t.closest('[data-testid="location-selector-trigger"], [data-testid="instance-selector-trigger"]') : null;
        if (!trig) return;
        ev.preventDefault();
        ev.stopPropagation();
        if (ev.stopImmediatePropagation) ev.stopImmediatePropagation();
        setTimeout(function () { openPluginsLocationPopup(trig); }, 0);
      }, { capture: true, passive: false });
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
          case 'selectNativeModel': if (isUiOwnerFrame()) selectNativeModel(msg); break;
          case 'clickPermissions': if (isUiOwnerFrame()) clickPermissionsButton(); break;
          case 'loadMoreConversations': if (isUiOwnerFrame()) loadMoreConversations(false); break;
          case 'conversationAction': if (isUiOwnerFrame()) runConversationAction(msg, false); break;
          case 'sendQueuedMessage': if (isUiOwnerFrame()) sendQueuedMessage(msg); break;
          case 'requestConversation': syncConversationView(true); break;
          case 'requestShellState': reportShellState(); break;
          case 'harvestModels': if (isUiOwnerFrame()) harvestWebModels(true); break;
          case 'sendConversationMessage': if (isUiOwnerFrame()) sendConversationMessage(msg); break;
          case 'insertComposerText': insertComposerText(msg.text, msg.append !== false); break;
          case 'appendComposerText': insertComposerText(msg.text, msg.append !== false); break;
          case 'attachPickedFile': attachPickedFile(msg); break;
          case 'removePickedAttachments': removePickedAttachments(msg); break;
          case 'openAutomationNew': if (isUiOwnerFrame()) openAutomationNew(msg); break;
          case 'setAutomationField': if (isUiOwnerFrame()) setAutomationField(msg); break;
          case 'addAutomationTrigger': if (isUiOwnerFrame()) addAutomationTrigger(msg); break;
          case 'removeAutomationTrigger': if (isUiOwnerFrame()) removeAutomationTrigger(msg); break;
          case 'openAutomationDropdown': if (isUiOwnerFrame()) openAutomationDropdown(msg); break;
          case 'chooseAutomationOption': if (isUiOwnerFrame()) chooseAutomationOption(msg); break;
          case 'submitAutomationNew': if (isUiOwnerFrame()) submitAutomationNew(msg); break;
          case 'cancelAutomationNew': if (isUiOwnerFrame()) cancelAutomationNew(msg); break;
          case 'selectLocationPopup': if (isUiOwnerFrame()) selectPluginsLocationPopup(msg); break;
          case 'closeLocationPopup': if (isUiOwnerFrame()) closePluginsLocationPopup(msg); break;
          case 'stopConversation': if (isUiOwnerFrame()) stopConversation(msg); break;
          case 'clickChangedFilesReview': if (isUiOwnerFrame()) clickChangedFilesReview(); break;
          case 'revertMessage': if (isUiOwnerFrame()) revertConversationMessage(msg); break;
          case 'webDialogAction':
            if (isUiOwnerFrame() && typeof window.__agWebDialogAction === 'function') {
              window.__agWebDialogAction(msg.dialogId, msg.actionIndex, msg.checkboxStatesJson != null ? msg.checkboxStatesJson : msg.checkboxStates);
            }
            break;
          case 'webDialogSelectOption':
            if (isUiOwnerFrame() && typeof window.__agWebDialogSelectOption === 'function') {
              window.__agWebDialogSelectOption(msg.dialogId, msg.optionIndex, msg.writeInText);
            }
            break;
          case 'webDialogDismiss':
            if (isUiOwnerFrame() && typeof window.__agWebDialogDismiss === 'function') {
              window.__agWebDialogDismiss(msg.dialogId);
            }
            break;
          case 'editConversationMessage': if (isUiOwnerFrame()) editConversationMessage(msg); break;
          case 'loadOlderMessages': if (isUiOwnerFrame()) loadOlderMessages(); break;
          case 'requestSelectorOptions': if (isUiOwnerFrame()) requestSelectorOptions(); break;
          case 'selectNewChatMachine': if (isUiOwnerFrame()) selectNewChatMachine(msg); break;
          case 'selectNewChatProject': if (isUiOwnerFrame()) selectNewChatProject(msg); break;
          case 'selectNewChatBranch': if (isUiOwnerFrame()) selectNewChatBranch(msg); break;
          case 'selectSshHost': if (isUiOwnerFrame()) selectSshHost(msg); break;
          case 'newProject': if (isUiOwnerFrame()) newProject(msg); break;
          case 'cloneFromRemote': if (isUiOwnerFrame()) cloneFromRemote(msg); break;
          case 'workInNewWorktree': if (isUiOwnerFrame()) workInNewWorktree(msg); break;
          case 'openProjectSettings': if (isUiOwnerFrame()) openProjectSettings(msg); break;
          case 'setPermissionPreset': if (isUiOwnerFrame()) setPermissionPreset(msg); break;
          case 'openFilePreview': if (isUiOwnerFrame()) openFilePreview(msg); break;
          case 'captureTabCache': if (isUiOwnerFrame()) captureTabCache(msg); break;
          case 'harvestAutomations': if (isUiOwnerFrame()) harvestAutomations(true); break;
          case 'performAutomationAction': if (isUiOwnerFrame()) performAutomationAction(msg); break;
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
      var clean = readEditorCleanText(editor);
      if (clean) return clean;
      return (editor.innerText || editor.textContent || '').replace(/\u200B/g, '');
    }


    function writeEditorText(editor, text) {
      if (!editor) return;
      if (editor.tagName === 'TEXTAREA' || editor.tagName === 'INPUT') { setReactInputValue(editor, text); return; }
      try { editor.focus(); } catch (e) {}
      var hasSelection = false;
      try {
        var sel = window.getSelection(), r = document.createRange();
        r.selectNodeContents(editor);
        sel.removeAllRanges();
        sel.addRange(r);
        hasSelection = true;
      } catch (e) {}
      var ok = false;
      try { ok = !!document.execCommand('insertText', false, text); } catch (e) {}
      if (!ok && !(hasSelection && normText(editor.innerText || editor.textContent || '') === normText(text))) {
        // Fallback only when native execCommand fails; never fire extra synthetic events before a working execCommand.
        try {
          editor.textContent = text;
          var s = window.getSelection();
          if (s && editor.firstChild) {
            var r2 = document.createRange();
            r2.selectNodeContents(editor);
            r2.collapse(false);
            s.removeAllRanges();
            s.addRange(r2);
          }
          var E = typeof InputEvent === 'function' ? InputEvent : Event;
          editor.dispatchEvent(new E('input', { bubbles: true, inputType: 'insertText', data: text }));
        } catch (e2) {}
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
      var steps = [
        flushPendingAction,
        applyMode,
        injectSettingsRows,
        syncConversations,
        syncProfile,
        syncTheme,
        reportShellState,
        reportWebModels,
        checkAgentActivityNotifications,
        syncComposerDraftCache,
        function () { syncConversationView(false); },
        syncTabCache,
        reportWebConversationReady,
        function () { if (isAutomationsActive()) scheduleAutomationsSync(160); },
        function () { if (typeof window.__agWebDialogScan === 'function') window.__agWebDialogScan(false); }
      ];
      for (var i = 0; i < steps.length; i++) {
        try { steps[i](); } catch (e) {}
      }
    }

    window.__agShellSetMode = setMode;
    window.__agShellSetUser = setUser;
    window.__agShellOpenConversation = openConversation;
    window.__agShellOpenNewChat = openNewChat;
    window.__agShellOpenTab = openTab;
    window.__agShellOpenSettings = openSettings;
    window.__agShellSyncConversations = syncConversations;
    window.__agShellSyncProfile = syncProfile;
    window.__agShellRequestConversation = function () { syncConversationView(true); };
    window.__agShellSendConversationMessage = sendConversationMessage;
    window.__agShellSendMessage = sendConversationMessage;
    window.__agShellHarvestAutomations = function () { harvestAutomations(true); };
    window.__agShellStopConversation = stopConversation;
    window.__agShellLoadOlderMessages = loadOlderMessages;
    window.__agShellCaptureTabCache = captureTabCache;

    function installConversationClickGuard() {
      if (convNavGuardInstalled) return;
      convNavGuardInstalled = true;

      function convIdFromUrl(u) {
        var cid = '';
        var m = (u.pathname || '').match(/\/c\/([a-zA-Z0-9_~-]{6,})/);
        if (m) cid = m[1];
        if (!cid && u.search) {
          try {
            var sp = new URLSearchParams(u.search);
            var pVal = sp.get('p') || '';
            var pm = pVal.match(/(?:^|\/)c\/([a-zA-Z0-9_~-]{6,})/);
            if (pm) cid = pm[1];
            if (!cid) cid = sp.get('conversationId') || sp.get('cascadeId') || sp.get('conversation_id') || sp.get('cascade_id') || '';
          } catch (e) {}
        }
        return cid;
      }

      function sameConversation(a, b) {
        if (!a || !b) return false;
        if (a === b) return true;
        var sa = a.indexOf('~') !== -1 ? a.split('~').pop() : a;
        var sb = b.indexOf('~') !== -1 ? b.split('~').pop() : b;
        return sa === sb || (sa.length >= 6 && sb.length >= 6 && (a.indexOf(sb) !== -1 || b.indexOf(sa) !== -1));
      }

      document.addEventListener('click', function (ev) {
        if (!ev || !ev.isTrusted) return;
        if (currentMode !== 'conversation' && currentMode !== 'newchat') return;
        var a = ev.target && ev.target.closest ? ev.target.closest('a[href]') : null;
        if (!a) return;
        var href = a.getAttribute('href');
        if (!href) return;
        var h = href.replace(/^\s+|\s+$/g, '');
        if (!h || h.charAt(0) === '#') return;
        if (/^(?:javascript|blob|data|mailto|tel|sms):/i.test(h)) return;
        var u;
        try { u = new URL(h, location.href); } catch (e) { return; }

        function block() {
          ev.preventDefault();
          ev.stopPropagation();
          if (ev.stopImmediatePropagation) ev.stopImmediatePropagation();
        }

        if (u.origin !== location.origin) { block(); return; }
        var targetId = convIdFromUrl(u);
        if (currentMode === 'conversation') {
          if (targetId && sameConversation(targetId, getRouteInfo().conversationId)) return;
          block();
          return;
        }
        if (targetId || /\/(?:settings|automations|sidecars|customizations|plugins)\b/i.test(u.pathname)) {
          block();
        }
      }, true);
    }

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
    installConversationClickGuard();
    installPluginsLocationBridge();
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
