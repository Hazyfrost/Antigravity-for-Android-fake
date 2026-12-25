/*
 * instances_tap.js — main frame (antigravity.google.com) only.
 * The official shell polls ApiService/ListInstances (~1/s). This passively reads those
 * responses (no extra requests) and forwards the computer list to Android over the
 * origin-checked agShellPort, so the native computer picker can offer /r/<instanceId>.
 *
 * Response shape seen on 2.43.1:
 *   [[ [id, [name, version, null, status], ?, [secs, nanos]], ... ], pollHint]
 */
(function () {
  if (window.__agInstancesTap) return;
  window.__agInstancesTap = true;
  if (!/(^|\.)antigravity\.google\.com$/.test(location.hostname)) return;

  var lastSent = '';

  function parse(text) {
    var root;
    try { root = JSON.parse(text); } catch (e) { return null; }
    if (!Array.isArray(root) || !Array.isArray(root[0])) return null;
    var out = [];
    for (var i = 0; i < root[0].length; i++) {
      var e = root[0][i];
      if (!Array.isArray(e) || typeof e[0] !== 'string') continue;
      var info = Array.isArray(e[1]) ? e[1] : [];
      out.push({
        id: e[0],
        name: typeof info[0] === 'string' ? info[0] : '',
        version: typeof info[1] === 'string' ? info[1] : '',
        status: typeof info[3] === 'number' ? info[3] : -1,
        lastSeenSec: Array.isArray(e[3]) ? String(e[3][0] || '') : ''
      });
    }
    return out;
  }

  function emit(text) {
    try {
      var list = parse(text);
      if (!list) return;
      var json = JSON.stringify(list);
      if (json === lastSent) return;
      lastSent = json;
      if (window.agShellPort && typeof window.agShellPort.postMessage === 'function') {
        window.agShellPort.postMessage(JSON.stringify({ type: 'instances', data: json }));
      }
    } catch (e) { /* noop */ }
  }

  function isTarget(url) {
    return typeof url === 'string' && url.indexOf('ApiService/ListInstances') >= 0;
  }

  try {
    var origOpen = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function (method, url) {
      try {
        if (isTarget(String(url))) {
          this.addEventListener('load', function () {
            try { if (this.status === 200) emit(String(this.responseText || '')); } catch (e) {}
          });
        }
      } catch (e) {}
      return origOpen.apply(this, arguments);
    };
  } catch (e) { /* noop */ }

  try {
    if (typeof window.fetch === 'function') {
      var origFetch = window.fetch;
      window.fetch = function (input) {
        var p = origFetch.apply(this, arguments);
        try {
          var url = typeof input === 'string' ? input : (input && input.url) || '';
          if (isTarget(url)) {
            p.then(function (res) {
              try { if (res && res.ok) res.clone().text().then(emit, function () {}); } catch (e) {}
            }, function () {});
          }
        } catch (e) {}
        return p;
      };
    }
  } catch (e) { /* noop */ }

  try { window.__agResendInstances = function () { lastSent = ''; }; } catch (e) {}
})();
