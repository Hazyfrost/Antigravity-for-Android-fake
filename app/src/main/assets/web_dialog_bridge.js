/**
 * web_dialog_bridge.js — P0 generic web dialog / approval / ask-question native bridge.
 * Detects awkward web modals & interactive blocking cards inside visible WebView tabs
 * (conversation / newchat / plugins), mirrors them to Android native ShellDialog via
 * AndroidBridge.onWebDialog / onWebDialogClosed, and dispatches native clicks back to DOM.
 */
(function () {
  if (window.__agWebDialogBridgeLoaded) return;
  // Prefer the origin-checked agShellPort (Android reports sourceOrigin/isMainFrame);
  // AndroidBridge is only a fallback for WebViews without WEB_MESSAGE_LISTENER.
  function __agPortSend(type, data) {
    try {
      if (window.agShellPort && typeof window.agShellPort.postMessage === 'function') {
        window.agShellPort.postMessage(JSON.stringify({ type: type, data: data }));
        return true;
      }
    } catch (e) {}
    return false;
  }

  window.__agWebDialogBridgeLoaded = true;

  var dialogSeq = 0;
  var activeId = '';
  var activeSig = '';
  var activeEl = null;
  var activeIsModal = false;
  var actionEls = [];
  var checkboxEls = [];
  var optionEls = [];
  var writeInEl = null;
  var dismissEl = null;

  function normText(v) {
    return String(v == null ? '' : v).replace(/\s+/g, ' ').trim();
  }

  function isVisible(el) {
    if (!el || !el.isConnected) return false;
    try {
      var cs = window.getComputedStyle(el);
      if (!cs || cs.display === 'none' || cs.visibility === 'hidden') return false;
      var r = el.getBoundingClientRect();
      return r.width > 1 && r.height > 1;
    } catch (e) {
      return false;
    }
  }

  function currentTab() {
    try {
      return (document.documentElement && document.documentElement.getAttribute('data-ag-tab')) || '';
    } catch (e) {
      return '';
    }
  }

  function isBridgeableTab() {
    var t = currentTab();
    return t === 'conversation' || t === 'newchat' || t === 'plugins';
  }

  function clearActiveIfAny(notify) {
    var prevId = activeId;
    if (activeEl && activeIsModal) {
      try { activeEl.removeAttribute('data-ag-native-dialog-hidden'); } catch (e) {}
    }
    activeId = '';
    activeSig = '';
    activeEl = null;
    activeIsModal = false;
    actionEls = [];
    checkboxEls = [];
    optionEls = [];
    writeInEl = null;
    dismissEl = null;
    if (notify && prevId) {
      try {
        var closedJson = JSON.stringify({ id: prevId });
        if (!__agPortSend('webDialogClosed', closedJson) &&
            window.AndroidBridge && typeof window.AndroidBridge.onWebDialogClosed === 'function') {
          window.AndroidBridge.onWebDialogClosed(closedJson);
        }
      } catch (e) {}
    }
  }

  function visibleButtonsIn(root) {
    var out = [];
    var btns = root.querySelectorAll('button, [role="button"]');
    for (var i = 0; i < btns.length; i++) {
      var b = btns[i];
      if (!isVisible(b)) continue;
      if (b.disabled || b.getAttribute('aria-disabled') === 'true') continue;
      var label = normText(b.innerText || b.textContent || b.getAttribute('aria-label') || '');
      if (!label || label.length > 64) continue;
      out.push({ el: b, label: label });
    }
    return out;
  }

  function classifyModal(el) {
    if (!el) return null;
    var tid = el.getAttribute('data-testid') || '';
    if (tid === 'bottom-sheet' || tid === 'new-sidecar-modal') return null;
    if (el.querySelector('[data-testid="location-cloud"], [data-testid="location-local"], [data-testid="location-this"], [data-testid="location-remote"], [data-testid="location-this-computer"]')) {
      return null;
    }
    var inputs = el.querySelectorAll('input[type="text"], input[type="search"], input[type="url"], input:not([type]), textarea');
    var visInputs = 0;
    for (var i = 0; i < inputs.length; i++) {
      if (isVisible(inputs[i])) visInputs++;
    }
    if (visInputs > 2) return null;

    var btns = visibleButtonsIn(el);
    if (btns.length === 0 || btns.length > 6) return null;

    if (el.querySelector('[data-testid="revert-workspace-checkbox"]')) return 'revert';
    if (el.querySelector('[data-testid="subagent-approve"], [data-testid="computer-confirmation-card"], [data-testid="computer-permissions-card"], [data-testid="tool-permissions-row"], [data-testid="permission-download-details"], [data-testid="permission-upload-details"]')) {
      return 'approval';
    }
    if (el.querySelector('[data-testid="plugin-install-conflict-modal"], [data-testid="plugin-source-caution-modal"], [data-testid="plugin-permission-revoke-all-modal"], [data-testid="replace-skill-modal"]') ||
        /plugin-install-conflict-modal|plugin-source-caution-modal|plugin-permission-revoke-all-modal|replace-skill-modal/.test(tid)) {
      return 'plugin_confirm';
    }
    if (tid === 'workspace-trust-modal' || el.querySelector('[data-testid="workspace-trust-modal"], [data-testid="workspace-trust-confirm-btn"]')) {
      return 'workspace_trust';
    }
    if (el.querySelector('[data-testid="upload-limit-modal-dismiss"], [data-testid="upload-limit-modal-drive-cta"]')) {
      return 'upload_limit';
    }
    if (el.querySelector('[data-testid="update-confirm-modal-confirm"], [data-testid="update-confirm-modal-cancel"]')) {
      return 'update_confirm';
    }
    for (var bi = 0; bi < btns.length; bi++) {
      if (/^(?:revert(?:\s+\w+)?|undo)$/i.test(btns[bi].label)) return 'revert';
    }
    return 'generic_dialog';
  }

  function extractTitle(el) {
    var h = el.querySelector('h1, h2, h3, [role="heading"], [data-testid="permission-title"]');
    if (h) {
      var ht = normText(h.innerText || h.textContent);
      if (ht) return ht.slice(0, 120);
    }
    var aria = normText(el.getAttribute('aria-label') || '');
    if (aria) return aria.slice(0, 120);
    return 'Confirm';
  }

  function extractBody(el, title, btnLabels) {
    var raw = normText(el.innerText || el.textContent || '');
    if (title && raw.indexOf(title) === 0) {
      raw = raw.slice(title.length).trim();
    }
    for (var i = 0; i < btnLabels.length; i++) {
      var lbl = btnLabels[i];
      if (lbl && raw.length >= lbl.length && raw.slice(-lbl.length) === lbl) {
        raw = raw.slice(0, -lbl.length).trim();
      }
    }
    return raw.slice(0, 600);
  }

  function extractCheckboxes(el) {
    var list = [];
    var els = [];
    var nodes = el.querySelectorAll('input[type="checkbox"], [role="checkbox"]');
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (!isVisible(n)) continue;
      var checked = n.tagName === 'INPUT' ? !!n.checked : (n.getAttribute('aria-checked') === 'true');
      var labelEl = n.closest && n.closest('label');
      var label = normText(
        (labelEl && (labelEl.innerText || labelEl.textContent)) ||
        n.getAttribute('aria-label') ||
        (n.parentElement && (n.parentElement.innerText || n.parentElement.textContent)) ||
        'Option'
      ).slice(0, 140);
      list.push({ index: els.length, label: label, checked: checked });
      els.push(n);
    }
    return { list: list, els: els };
  }

  function scanAskQuestion() {
    if (currentTab() !== 'conversation') return null;
    var optNodes = document.querySelectorAll('[data-testid="ask-question-option"]');
    var visibleOpts = [];
    for (var i = 0; i < optNodes.length; i++) {
      var o = optNodes[i];
      if (!isVisible(o)) continue;
      if (o.closest && o.closest('[data-testid="ask-question-entry-readonly"]')) continue;
      visibleOpts.push(o);
    }
    if (!visibleOpts.length) return null;
    var container = visibleOpts[0].parentElement;
    var depth = 0;
    while (container && depth < 8) {
      if (container.querySelector('[data-testid="ask-question-header-text"]') ||
          container.querySelector('[data-testid="ask-question-dismiss-button"]')) {
        break;
      }
      container = container.parentElement;
      depth++;
    }
    container = container || visibleOpts[0].parentElement;
    var headerEl = container && container.querySelector('[data-testid="ask-question-header-text"]');
    var progEl = container && container.querySelector('[data-testid="ask-question-progress"]');
    var title = normText((headerEl && headerEl.innerText) || 'Question');
    var progress = normText(progEl && progEl.innerText);
    var opts = [];
    var optEls = [];
    for (var j = 0; j < visibleOpts.length; j++) {
      var txtEl = visibleOpts[j].querySelector('[data-testid="ask-question-option-text"]') || visibleOpts[j];
      var lbl = normText(txtEl.innerText || txtEl.textContent);
      if (!lbl) continue;
      opts.push({ index: optEls.length, label: lbl.slice(0, 180) });
      optEls.push(visibleOpts[j]);
    }
    if (!opts.length) return null;
    var writeEl = container && container.querySelector('[data-testid="ask-question-writein"] input, [data-testid="ask-question-writein"] textarea, [data-testid="ask-question-writein"]');
    var disEl = container && container.querySelector('[data-testid="ask-question-dismiss-button"]');
    return {
      el: container,
      isModal: false,
      kind: 'ask_question',
      title: title,
      body: progress,
      checkboxes: [],
      checkboxEls: [],
      options: opts,
      optionEls: optEls,
      hasWriteIn: !!(writeEl && isVisible(writeEl)),
      writeInEl: writeEl || null,
      actions: [],
      actionEls: [],
      dismissEl: disEl || null
    };
  }

  function scanWebDialogs(force) {
    try {
      if (!isBridgeableTab()) {
        clearActiveIfAny(true);
        return false;
      }
      var found = null;
      var dlgs = document.querySelectorAll('[role="dialog"], [role="alertdialog"]');
      for (var d = 0; d < dlgs.length; d++) {
        var el = dlgs[d];
        if (!isVisible(el)) continue;
        var kind = classifyModal(el);
        if (!kind) continue;
        var btns = visibleButtonsIn(el);
        var title = extractTitle(el);
        var btnLabels = [];
        var actions = [];
        var aEls = [];
        var disBtn = null;
        for (var bi = 0; bi < btns.length; bi++) {
          var bl = btns[bi].label;
          btnLabels.push(bl);
          if (/^(?:close|cancel|dismiss|no|stay restricted)$/i.test(bl) && !disBtn) {
            disBtn = btns[bi].el;
          }
          actions.push({
            index: aEls.length,
            label: bl,
            destructive: /\b(?:delete|remove|revoke|discard|reject|deny|stop)\b/i.test(bl),
            primary: /\b(?:confirm|approve|allow|trust|revert|undo|install|update|continue|ok|yes|proceed|save|replace)\b/i.test(bl)
          });
          aEls.push(btns[bi].el);
        }
        var cb = extractCheckboxes(el);
        found = {
          el: el,
          isModal: true,
          kind: kind,
          title: title,
          body: extractBody(el, title, btnLabels),
          checkboxes: cb.list,
          checkboxEls: cb.els,
          options: [],
          optionEls: [],
          hasWriteIn: false,
          writeInEl: null,
          actions: actions,
          actionEls: aEls,
          dismissEl: disBtn
        };
        break;
      }

      if (!found) {
        found = scanAskQuestion();
      }

      if (!found) {
        clearActiveIfAny(true);
        return false;
      }

      var sig = found.kind + '|' + found.title + '|' + found.body.slice(0, 120) + '|' +
        found.actions.map(function (a) { return a.label; }).join(',') + '|' +
        found.options.map(function (o) { return o.label; }).join(',');

      if (sig === activeSig && !force && activeEl === found.el) {
        return true;
      }

      if (activeEl && activeEl !== found.el && activeIsModal) {
        try { activeEl.removeAttribute('data-ag-native-dialog-hidden'); } catch (e) {}
      }

      activeId = 'wd_' + (++dialogSeq);
      activeSig = sig;
      activeEl = found.el;
      activeIsModal = found.isModal;
      actionEls = found.actionEls;
      checkboxEls = found.checkboxEls;
      optionEls = found.optionEls;
      writeInEl = found.writeInEl;
      dismissEl = found.dismissEl;

      if (activeIsModal && activeEl) {
        try { activeEl.setAttribute('data-ag-native-dialog-hidden', '1'); } catch (e) {}
      }

      var payload = {
        id: activeId,
        kind: found.kind,
        title: found.title,
        body: found.body,
        checkboxes: found.checkboxes,
        options: found.options,
        hasWriteIn: found.hasWriteIn,
        actions: found.actions
      };
      var dialogJson = JSON.stringify(payload);
      if (!__agPortSend('webDialog', dialogJson) &&
          window.AndroidBridge && typeof window.AndroidBridge.onWebDialog === 'function') {
        window.AndroidBridge.onWebDialog(dialogJson);
      }
      return true;
    } catch (e) {
      return false;
    }
  }

  function applyCheckboxStates(checkboxStatesJson) {
    if (!checkboxStatesJson) return;
    try {
      var states = typeof checkboxStatesJson === 'string' ? JSON.parse(checkboxStatesJson) : checkboxStatesJson;
      if (!Array.isArray(states)) return;
      for (var i = 0; i < states.length && i < checkboxEls.length; i++) {
        var el = checkboxEls[i];
        if (!el || !el.isConnected) continue;
        var cur = el.tagName === 'INPUT' ? !!el.checked : (el.getAttribute('aria-checked') === 'true');
        if (cur !== !!states[i]) {
          try { el.click(); } catch (e) {}
        }
      }
    } catch (e) {}
  }

  window.__agWebDialogScan = scanWebDialogs;

  window.__agWebDialogAction = function (dialogId, actionIndex, checkboxStatesJson) {
    if (!activeId || (dialogId && dialogId !== activeId)) return false;
    applyCheckboxStates(checkboxStatesJson);
    var idx = Number(actionIndex) | 0;
    var btn = actionEls[idx];
    if (activeEl && activeIsModal) {
      try { activeEl.removeAttribute('data-ag-native-dialog-hidden'); } catch (e) {}
    }
    var clicked = false;
    if (btn && btn.isConnected) {
      try { btn.click(); clicked = true; } catch (e) {}
    }
    clearActiveIfAny(false);
    setTimeout(function () { scanWebDialogs(false); }, 320);
    return clicked;
  };

  window.__agWebDialogSelectOption = function (dialogId, optionIndex, writeInText) {
    if (!activeId || (dialogId && dialogId !== activeId)) return false;
    var ok = false;
    var text = typeof writeInText === 'string' ? writeInText.trim() : '';
    if (text && writeInEl && writeInEl.isConnected) {
      try {
        writeInEl.focus();
        var proto = writeInEl.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
        var setter = Object.getOwnPropertyDescriptor(proto, 'value');
        if (setter && setter.set) setter.set.call(writeInEl, text);
        else writeInEl.value = text;
        writeInEl.dispatchEvent(new Event('input', { bubbles: true }));
        writeInEl.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', bubbles: true }));
        ok = true;
      } catch (e) {}
    } else {
      var idx = Number(optionIndex) | 0;
      var opt = optionEls[idx];
      if (opt && opt.isConnected) {
        try { opt.click(); ok = true; } catch (e) {}
      }
    }
    clearActiveIfAny(false);
    setTimeout(function () { scanWebDialogs(false); }, 320);
    return ok;
  };

  window.__agWebDialogDismiss = function (dialogId) {
    if (!activeId || (dialogId && dialogId !== activeId)) return false;
    if (activeEl && activeIsModal) {
      try { activeEl.removeAttribute('data-ag-native-dialog-hidden'); } catch (e) {}
    }
    if (dismissEl && dismissEl.isConnected) {
      try { dismissEl.click(); } catch (e) {}
    } else {
      try {
        var target = activeEl || document;
        target.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', bubbles: true }));
      } catch (e) {}
    }
    clearActiveIfAny(false);
    setTimeout(function () { scanWebDialogs(false); }, 250);
    return true;
  };

  if (typeof MutationObserver === 'function') {
    var moTimer = null;
    var mo = new MutationObserver(function () {
      if (moTimer) clearTimeout(moTimer);
      moTimer = setTimeout(function () {
        moTimer = null;
        scanWebDialogs(false);
      }, 180);
    });
    try {
      mo.observe(document.documentElement || document.body, { childList: true, subtree: true });
    } catch (e) {}
  }
  window.setInterval(function () { scanWebDialogs(false); }, 1500);
})();
