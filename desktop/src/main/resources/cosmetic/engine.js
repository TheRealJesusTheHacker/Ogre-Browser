// Ogre Browser Desktop — cosmetic filtering engine (Desktop 1.5.0).
//
// Injected into every frame of a protected tab at load start by
// CefHost. The payload arrives in chunks through __ogreCosPush
// (kind 0 = stylesheet text, kind 1 = procedural rules JSON); when
// every chunk is in, applyAll() installs the stylesheet and starts
// the procedural engine. Tokens __NONCE__ / __CSSN__ are replaced
// by CosmeticRules.kt before injection.
//
// Honesty rules baked in here:
//  - an element is counted only when THIS engine hid or removed
//    it (stylesheet match + computed display:none, or a procedural
//    action), deduplicated in hiddenSet, and reported as one
//    cumulative per-frame total through cefQuery;
//  - any evaluation error drops the element from consideration —
//    the engine never hides what it could not evaluate.
//
// It never puts anything into a document that has no root element
// yet. At load start the parser may not have made <html>; a <style>
// added then BECOMES the root, the parser's own <html> has nowhere
// to go, and the tab stays white (every now and then in 1.5.0 to
// 1.6.1). whenRooted() waits for <html> instead: its observer
// runs before the page's first script and before the first paint.
(function () {
  var NONCE = __NONCE__;
  var CSSN = __CSSN__;
  if (window.__ogreCos && window.__ogreCos.nonce === NONCE) return;
  var st = {
    nonce: NONCE, cssChunks: [], proc: null, started: false,
    hidden: new Set(), obs: null, styleEl: null, wait: null
  };
  window.__ogreCos = st;

  window.__ogreCosPush = function (kind, s) {
    if (!window.__ogreCos || window.__ogreCos.nonce !== NONCE) return;
    if (kind === 0) st.cssChunks.push(s); else st.proc = s;
    if (!st.started && st.cssChunks.length >= CSSN && st.proc !== null) {
      st.started = true;
      whenRooted(applyAll);
    }
  };

  function whenRooted(run) {
    if (document.documentElement) { run(); return; }
    st.wait = new MutationObserver(function () {
      if (!document.documentElement) return;
      st.wait.disconnect(); st.wait = null;
      if (window.__ogreCos === st) run();
    });
    st.wait.observe(document, { childList: true });
  }

  window.__ogreCosDisable = function () {
    if (st.wait) { try { st.wait.disconnect(); } catch (e) {} st.wait = null; }
    if (st.obs) { try { st.obs.disconnect(); } catch (e) {} st.obs = null; }
    if (st.styleEl) { try { st.styleEl.remove(); } catch (e) {} st.styleEl = null; }
    if (window.__ogreCos === st) window.__ogreCos = null;
  };

  function report() {
    try {
      if (window.cefQuery) {
        window.cefQuery({
          request: 'ogre-cosmetic:' + NONCE + ':' + st.hidden.size,
          onSuccess: function () {}, onFailure: function () {}
        });
      }
    } catch (e) {}
  }

  function compilePattern(p) {
    if (p.length > 1 && p.charAt(0) === '/') {
      var last = p.lastIndexOf('/');
      if (last > 0) {
        try { return new RegExp(p.slice(1, last), p.slice(last + 1)); }
        catch (e) {}
      }
    }
    try { return new RegExp(p); } catch (e) { return null; }
  }

  function textMatches(text, p) {
    var re = compilePattern(p);
    if (re) return re.test(text);
    return text.indexOf(p) >= 0;
  }

  function valueMatches(value, p) {
    if (p.length > 1 && p.charAt(0) === '/') {
      var re = compilePattern(p);
      if (re) return re.test(value);
    }
    return value === p || value.indexOf(p) >= 0;
  }

  function dedupe(list) {
    var seen = new Set(), out = [];
    for (var i = 0; i < list.length; i++) {
      if (!seen.has(list[i])) { seen.add(list[i]); out.push(list[i]); }
    }
    return out;
  }

  function moveStep(current, step) {
    var sel = step.sel || '';
    var out = [], seen = new Set();
    function add(el) {
      if (el && el.nodeType === 1 && !seen.has(el)) { seen.add(el); out.push(el); }
    }
    var i, j, nl;
    if (step.c === 'root' || current === null) {
      if (!sel) {
        // Baseless step: the scope is every element (the lists
        // anchor a baseless operator at all elements; a following
        // combinator step narrows from there).
        nl = document.querySelectorAll('*');
        for (i = 0; i < nl.length; i++) add(nl[i]);
        return out;
      }
      nl = document.querySelectorAll(sel);
      for (i = 0; i < nl.length; i++) add(nl[i]);
      return out;
    }
    for (i = 0; i < current.length; i++) {
      var el = current[i];
      if (step.c === 'desc') {
        nl = sel ? el.querySelectorAll(sel) : el.querySelectorAll('*');
        for (j = 0; j < nl.length; j++) add(nl[j]);
      } else if (step.c === 'child') {
        var kids = el.children;
        for (j = 0; j < kids.length; j++) {
          if (!sel || kids[j].matches(sel)) add(kids[j]);
        }
      } else if (step.c === 'next') {
        var n = el.nextElementSibling;
        if (n && (!sel || n.matches(sel))) add(n);
      } else if (step.c === 'siblings') {
        var sib = el.nextElementSibling;
        while (sib) {
          if (!sel || sib.matches(sel)) add(sib);
          sib = sib.nextElementSibling;
        }
      }
    }
    return out;
  }

  function applyOp(set, name, arg) {
    var out = [], i, el;
    if (name === 'xpath') {
      for (i = 0; i < set.length; i++) {
        el = set[i];
        try {
          var res = document.evaluate(
            arg, el, null, XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null);
          for (var k = 0; k < res.snapshotLength; k++) {
            var node = res.snapshotItem(k);
            if (node && node.nodeType === 1) out.push(node);
          }
        } catch (e) {}
      }
      return dedupe(out);
    }
    if (name === 'upward') {
      var hops = parseInt(arg, 10);
      for (i = 0; i < set.length; i++) {
        el = set[i];
        try {
          if (!isNaN(hops)) {
            var t = el;
            for (var h = 0; h < hops && t; h++) t = t.parentElement;
            if (t) out.push(t);
          } else {
            var a = el.closest(arg);
            if (a) out.push(a);
          }
        } catch (e) {}
      }
      return dedupe(out);
    }
    for (i = 0; i < set.length; i++) {
      el = set[i];
      var keep = false;
      try {
        if (name === 'has-text' || name === 'contains') {
          keep = textMatches(el.textContent || '', arg);
        } else if (name === 'has') {
          keep = !!el.querySelector(arg);
        } else if (name === 'not') {
          keep = !el.matches(arg);
        } else if (name === 'is' || name === 'where' || name === 'matches') {
          keep = el.matches(arg);
        } else if (name === 'matches-css' || name === 'matches-css-before' ||
                   name === 'matches-css-after') {
          var cut = arg.indexOf(':');
          if (cut > 0) {
            var prop = arg.slice(0, cut).trim();
            var want = arg.slice(cut + 1).trim();
            var pseudo = name === 'matches-css' ? undefined
              : (name === 'matches-css-before' ? '::before' : '::after');
            var got = window.getComputedStyle(el, pseudo)
              .getPropertyValue(prop);
            keep = valueMatches(got, want);
          }
        } else if (name === 'matches-attr') {
          keep = matchesAttr(el, arg);
        }
      } catch (e) { keep = false; }
      if (keep) out.push(el);
    }
    return out;
  }

  function matchesAttr(el, arg) {
    var namePat, valuePat = null;
    if (arg.charAt(0) === '/') {
      // name pattern is a /regex/flags literal: find its true end
      // (escape and character-class aware), then an '=' separator.
      var i = 1, inClass = false, end = -1;
      while (i < arg.length) {
        var c = arg.charAt(i);
        if (c === '\\') { i += 2; continue; }
        if (c === '[') inClass = true;
        else if (c === ']') inClass = false;
        else if (c === '/' && !inClass) { end = i; break; }
        i++;
      }
      if (end < 0) return false;
      var j = end + 1;
      while (j < arg.length && /[a-z]/.test(arg.charAt(j))) j++;
      if (arg.charAt(j) === '=') {
        namePat = arg.slice(0, j);
        valuePat = arg.slice(j + 1);
      } else if (j === arg.length) {
        namePat = arg;
      } else {
        return false;
      }
    } else {
      var cut = arg.indexOf('=');
      if (cut < 0) { namePat = arg; }
      else { namePat = arg.slice(0, cut); valuePat = arg.slice(cut + 1); }
    }
    for (var k = 0; k < el.attributes.length; k++) {
      var at = el.attributes[k];
      if (!valueMatches(at.name, namePat.trim())) continue;
      if (valuePat === null) return true;
      if (valueMatches(at.value, valuePat.trim())) return true;
    }
    return false;
  }

  function evalRule(rule) {
    if (rule.g) {
      var path = location.pathname + location.search;
      for (var gi = 0; gi < rule.g.length; gi++) {
        if (!textMatches(path, rule.g[gi])) return [];
      }
    }
    var current = null;
    for (var s = 0; s < rule.steps.length; s++) {
      var step = rule.steps[s];
      current = moveStep(current, step);
      if (step.ops) {
        for (var o = 0; o < step.ops.length; o++) {
          current = applyOp(current, step.ops[o][0], step.ops[o][1]);
          if (!current.length) break;
        }
      }
      if (!current.length) break;
    }
    return current || [];
  }

  function applyDecls(el, decls) {
    var hid = false;
    var parts = decls.split(';');
    for (var i = 0; i < parts.length; i++) {
      var d = parts[i], cut = d.indexOf(':');
      if (cut < 0) continue;
      var prop = d.slice(0, cut).trim();
      var val = d.slice(cut + 1).trim();
      var prio = '';
      if (/!important\s*$/.test(val)) {
        prio = 'important';
        val = val.replace(/!important\s*$/, '').trim();
      }
      if (!prop) continue;
      try { el.style.setProperty(prop, val, prio); } catch (e) {}
      if (prop === 'display' && val === 'none') hid = true;
    }
    return hid;
  }

  function applyAction(els, rule) {
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      try {
        if (rule.a === 'remove') {
          if (!st.hidden.has(el)) { st.hidden.add(el); }
          el.remove();
        } else if (rule.a === 'style') {
          if (applyDecls(el, rule.s || '') && !st.hidden.has(el)) {
            st.hidden.add(el);
          }
        } else if (rule.a === 'remove-attr') {
          if (rule.s && el.hasAttribute(rule.s)) el.removeAttribute(rule.s);
        } else if (rule.a === 'remove-class') {
          if (rule.s && el.classList.contains(rule.s)) {
            el.classList.remove(rule.s);
          }
        } else {
          // hide
          if (!st.hidden.has(el)) {
            el.style.setProperty('display', 'none', 'important');
            st.hidden.add(el);
          }
        }
      } catch (e) {}
    }
  }

  function countCssHidden() {
    try {
      var el = st.styleEl;
      if (!el || !el.sheet) return;
      var sels = [], rules = el.sheet.cssRules;
      for (var i = 0; i < rules.length; i++) {
        if (rules[i].selectorText) sels.push(rules[i].selectorText);
      }
      if (!sels.length) return;
      var found = document.querySelectorAll(sels.join(','));
      var before = st.hidden.size;
      for (var j = 0; j < found.length; j++) {
        var node = found[j];
        if (st.hidden.has(node)) continue;
        if (window.getComputedStyle(node).display === 'none') {
          st.hidden.add(node);
        }
      }
      if (st.hidden.size !== before) report();
    } catch (e) {}
  }

  function applyAll() {
    var css = st.cssChunks.join('');
    if (css) {
      var el = document.createElement('style');
      el.id = '__ogre_cosmetic__';
      el.textContent = css;
      document.documentElement.appendChild(el);
      st.styleEl = el;
    }
    var rules = [];
    try { rules = JSON.parse(st.proc || '[]'); } catch (e) { rules = []; }
    if (rules.length) {
      var pass = function () {
        var before = st.hidden.size;
        for (var i = 0; i < rules.length; i++) {
          try { applyAction(evalRule(rules[i]), rules[i]); } catch (e) {}
        }
        if (st.hidden.size !== before) report();
      };
      pass();
      var timer = null;
      var obs = new MutationObserver(function () {
        if (timer) return;
        timer = setTimeout(function () { timer = null; pass(); }, 250);
      });
      obs.observe(document.documentElement, {
        childList: true, subtree: true, attributes: true,
        attributeFilter: ['class', 'id', 'style']
      });
      st.obs = obs;
    }
    var settle = function () { setTimeout(countCssHidden, 600); };
    if (document.readyState === 'complete') settle();
    else window.addEventListener('load', settle);
  }
})();
