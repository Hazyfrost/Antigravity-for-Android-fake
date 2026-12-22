/*
 * headless_guard.js — early document-start guard for the headless WebView engine.
 *
 * Runs in both the outer page and the Antigravity app iframe. The native layer is the primary
 * enforcement point (WebSettings loadsImagesAutomatically/blockNetworkImage + WebViewClient
 * shouldInterceptRequest). This script adds defense-in-depth for media playback APIs, JS FontFace
 * loading and dynamically injected audio/video elements without altering chat DOM structure.
 */
(function () {
  try {
    if (window.__agHeadlessGuardInstalled) return;
    window.__agHeadlessGuardInstalled = true;

    // 1) Neutralize HTMLMediaElement playback/loading hooks.
    try {
      var HME = window.HTMLMediaElement && window.HTMLMediaElement.prototype;
      if (HME) {
        try {
          HME.load = function () {};
        } catch (e) {}
        try {
          HME.play = function () {
            try { this.pause(); } catch (e) {}
            try { return Promise.resolve(); } catch (e) { return undefined; }
          };
        } catch (e) {}
      }
    } catch (e) {}

    // 2) Ignore the src argument for `new Audio(src)` so it never starts a network fetch.
    try {
      var OrigAudio = window.Audio;
      if (typeof OrigAudio === 'function') {
        var GuardedAudio = function () {
          return document.createElement('audio');
        };
        GuardedAudio.prototype = OrigAudio.prototype;
        window.Audio = GuardedAudio;
      }
    } catch (e) {}

    // 3) Disable MediaSource / MSE streams where assignable (no feature side effects).
    try {
      if ('MediaSource' in window) window.MediaSource = undefined;
    } catch (e) {}
    try {
      if ('ManagedMediaSource' in window) window.ManagedMediaSource = undefined;
    } catch (e) {}
    try {
      if ('webkitMediaSource' in window) window.webkitMediaSource = undefined;
    } catch (e) {}

    // 4) Prevent JS-created FontFace objects from loading font resources.
    try {
      var FP = window.FontFace && window.FontFace.prototype;
      if (FP && typeof FP.load === 'function') {
        FP.load = function () {
          try { return Promise.reject(new Error('font loading disabled')); } catch (e) { return undefined; }
        };
      }
    } catch (e) {}
    try {
      var FontSet = window.FontFaceSet && window.FontFaceSet.prototype;
      if (FontSet && typeof FontSet.add === 'function') {
        FontSet.add = function (font) { return font; };
      }
    } catch (e) {}

    // 5) Force any dynamically created media elements to stay paused and preload nothing.
    function scrubNode(node) {
      if (!node || node.nodeType !== 1) return;
      var tag = (node.tagName || '').toUpperCase();
      if (tag === 'VIDEO' || tag === 'AUDIO') {
        try { node.setAttribute('preload', 'none'); } catch (e) {}
        try { node.removeAttribute('autoplay'); } catch (e) {}
        try { node.pause(); } catch (e) {}
      } else if (tag === 'EMBED' || tag === 'OBJECT') {
        // Native shouldInterceptRequest blocks embed/object resource loads; mark inert here.
        try { node.setAttribute('data-ag-headless-blocked', '1'); } catch (e) {}
      }
    }

    function scrubTree(root) {
      try {
        if (!root) return;
        scrubNode(root);
        if (root.querySelectorAll) {
          var list = root.querySelectorAll('video,audio,embed,object');
          for (var i = 0; i < list.length; i++) scrubNode(list[i]);
        }
      } catch (e) {}
    }

    function installObserver() {
      try {
        if (window.__agHeadlessObserverInstalled) return;
        var target = document.documentElement || document;
        if (!target) return;
        window.__agHeadlessObserverInstalled = true;
        scrubTree(target);
        var mo = new MutationObserver(function (records) {
          if (!records) return;
          for (var i = 0; i < records.length; i++) {
            var r = records[i];
            if (!r) continue;
            if (r.type === 'childList' && r.addedNodes) {
              for (var j = 0; j < r.addedNodes.length; j++) scrubTree(r.addedNodes[j]);
            } else if (r.type === 'attributes') {
              scrubNode(r.target);
            }
          }
        });
        mo.observe(target, {
          childList: true,
          subtree: true,
          attributes: true,
          attributeFilter: ['src', 'autoplay', 'data']
        });
      } catch (e) {}
    }

    if (document.readyState === 'loading') {
      try {
        document.addEventListener('DOMContentLoaded', function () { installObserver(); }, { once: true });
      } catch (e) {}
    }
    installObserver();
  } catch (e) {}
})();
