/* am. nexus Android app — runs before the app's own code on every start.
   Gives the app the phone features a plain Android web view does not have: printing, sharing, saving files,
   notifications, fingerprint, Google sign-in. The app itself is not changed. */
(function(){
  'use strict';
  /* print windows inside the app (hidden frames): hand printing to the main page */
  if(window.top !== window){ try{ var T = window.top; if(T.AMNative) window.print = function(){ T.AMNative.printFrame(window); }; }catch(e){} return; }
  if(window.AMNative) return;
  var INIT = __AMN_INIT__;
  var D = document, seq = 0, wait = {}, apkCb = null;

  /* ── talking to the phone side ── */
  function call(m, a){
    return new Promise(function(res, rej){
      var id = ++seq; wait[id] = [res, rej];
      try{ window.AMBridge.postMessage(JSON.stringify({ id:id, m:m, a:a || {} })); }catch(e){ delete wait[id]; rej(e); }
    });
  }
  function onmsg(ev){
    var d; try{ d = JSON.parse(ev.data); }catch(e){ return; }
    if(d.ev){ if(EV[d.ev]) EV[d.ev](d.d || {}); return; }
    var w = wait[d.id]; if(!w) return; delete wait[d.id];
    if(d.ok) w[0](d.r); else { var er = new Error(d.msg || d.code || 'error'); er.code = d.code || 'error'; er.name = d.name || 'Error'; w[1](er); }
  }
  if(window.AMBridge) window.AMBridge.onmessage = onmsg;

  var EV = {
    printed: function(){ window.dispatchEvent(new Event('amprinted')); setTimeout(function(){ window._isPrinting = false; }, 1200); },
    afterprint: function(){ window.dispatchEvent(new Event('afterprint')); window.dispatchEvent(new Event('amprinted')); setTimeout(function(){ window._isPrinting = false; }, 1200); },   /* always ends, so the app's own lock works again */
    perm: function(d){ INIT.perm = d.perm; },
    open: function(){ takeOpen(); },
    screen: function(d){ INIT.screen = d; if(window.AMNative) window.AMNative.screen = d; window.dispatchEvent(new Event('amscreen')); },
    apk: function(d){ if(apkCb) apkCb(+d.pct || 0); }
  };

  /* ── opened from a notification or a long-press shortcut while the app is already running ── */
  function takeOpen(){ call('takeOpen').then(function(d){ if(d) openAt(d); }).catch(function(){}); }
  function openAt(d){
    var GO = { '#new-bill':['purchase','entry'], '#new-sale':['sales','entry'], '#statement':[null,'search'], '#cheques':[null,'cheques'] }, g = GO[d.hash || ''];
    var n = 0, t = setInterval(function(){
      /* wait until the app is really open: signed in, opening finished, connected */
      if(++n > 400){ clearInterval(t); return; }
      if(!(window._firebaseReady && typeof window.navMain === 'function' && D.querySelector('.page.active')) || D.getElementById('am-guard') || D.getElementById('amx-intro') || D.getElementById('am-signin')) return;
      var c = null;
      if(d.clear && d.chq){
        c = (typeof CHQ === 'function' ? CHQ() : []).filter(function(x){ return String(x.id) === String(d.chq); })[0];
        if(!c && n < 100) return;                       /* the cheque list is still loading */
      }
      clearInterval(t);
      try{ if(g) window.navMain(g[0], g[1]); }catch(e){}
      if(c && !c.cleared) setTimeout(function(){
        if(confirm('Mark cheque ' + (c.chequeNo ? '#' + c.chequeNo + ' ' : '') + 'from ' + (c.party || '') + ' as cleared?')) toggleChequeCleared(c.id);
      }, 700);
    }, 200);
  }
  window.addEventListener('DOMContentLoaded', takeOpen);

  /* ── the app is full screen, like the home-screen web app was ── */
  var mm = window.matchMedia.bind(window);
  function fixedMQ(q, v){ return { matches:v, media:q, onchange:null, addListener:function(){}, removeListener:function(){}, addEventListener:function(){}, removeEventListener:function(){}, dispatchEvent:function(){ return true; } }; }
  window.matchMedia = function(q){ var s = String(q); return /display-mode/.test(s) ? fixedMQ(s, /display-mode\s*:\s*fullscreen/.test(s)) : mm(q); };

  /* ── the web service worker is not needed: the whole app is stored in the APK ── */
  try{ delete Navigator.prototype.serviceWorker; }catch(e){}

  /* ── notifications ── */
  function Notif(title, o){
    o = o || {}; this.title = String(title); this.body = o.body || ''; this.tag = o.tag || ''; this.onclick = null;
    /* cheque reminders come from the phone's own alarms (they also work when the app is closed) — not twice */
    if(/^almadhi-chq/.test(this.tag) && remOn()) return;
    call('notify', { title:this.title, body:String(this.body), tag:this.tag, chq:(o.data && o.data.chq) || '' }).catch(function(){});
  }
  Notif.prototype.close = function(){ if(this.tag) call('cancelNotify', { tag:this.tag }).catch(function(){}); };
  Object.defineProperty(Notif, 'permission', { get:function(){ return INIT.perm; } });
  Notif.requestPermission = function(cb){ return call('askNotify').then(function(p){ INIT.perm = p; if(cb) cb(p); return p; }); };
  Object.defineProperty(window, 'Notification', { value:Notif, configurable:true, writable:true });

  /* ── fingerprint: the phone's own fingerprint / face sheet ── */
  function rnd(n){ return crypto.getRandomValues(new Uint8Array(n)); }
  function b64u(u){ return btoa(String.fromCharCode.apply(null, u)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, ''); }
  function bio(o){
    var sig = o && o.signal, p = call('bio');
    if(sig) sig.addEventListener('abort', function(){ call('bioCancel').catch(function(){}); });
    return p.catch(function(e){ throw new DOMException(e.message, sig && sig.aborted ? 'AbortError' : 'NotAllowedError'); });
  }
  if(INIT.bio){
    var PKC = function(){}; PKC.isUserVerifyingPlatformAuthenticatorAvailable = function(){ return Promise.resolve(true); };
    PKC.isConditionalMediationAvailable = function(){ return Promise.resolve(false); };
    Object.defineProperty(window, 'PublicKeyCredential', { value:PKC, configurable:true, writable:true });
    Object.defineProperty(navigator, 'credentials', { configurable:true, value:{
      create:function(o){ return bio(o).then(function(){ var id = rnd(16); return { id:b64u(id), rawId:id.buffer, type:'public-key', response:{} }; }); },
      get:function(o){ return bio(o).then(function(){ var a = o && o.publicKey && o.publicKey.allowCredentials, id = a && a[0] ? new Uint8Array(a[0].id) : rnd(16); return { id:b64u(id), rawId:id.buffer, type:'public-key', response:{} }; }); }
    } });
  }

  /* ── copy, share ── */
  function b64of(blob){ return new Promise(function(res, rej){ var r = new FileReader(); r.onload = function(){ var s = String(r.result); res(s.slice(s.indexOf(',') + 1)); }; r.onerror = function(){ rej(r.error); }; r.readAsDataURL(blob); }); }
  function setNav(k, v){ try{ Object.defineProperty(navigator, k, { value:v, configurable:true, writable:true }); }catch(e){} }
  setNav('canShare', function(d){ return !!d && (!!(d.files && d.files.length) || !!d.text || !!d.url || !!d.title); });
  setNav('share', function(d){
    d = d || {}; var fs = [].slice.call(d.files || []);
    return Promise.all(fs.map(function(f){ return b64of(f).then(function(b){ return { name:f.name || 'file', type:f.type || 'application/octet-stream', data:b }; }); }))
      .then(function(files){ return call('share', { title:d.title || '', text:[d.text, d.url].filter(Boolean).join('\n'), files:files }); }).then(function(){});
  });
  try{ if(navigator.clipboard) navigator.clipboard.writeText = function(t){ return call('copy', { text:String(t) }).then(function(){}); }; }catch(e){}

  /* ── saving files (PDF, Excel, backup, calendar): into the phone's Downloads folder ── */
  var blobs = {}, mk = URL.createObjectURL.bind(URL), rv = URL.revokeObjectURL.bind(URL);
  URL.createObjectURL = function(b){ var u = mk(b); if(b instanceof Blob) blobs[u] = b; return u; };
  URL.revokeObjectURL = function(u){ rv(u); setTimeout(function(){ delete blobs[u]; }, 30000); };
  function isDl(a){ return !!a && a.hasAttribute && a.hasAttribute('download') && /^(blob:|data:)/.test(a.href || ''); }
  function save(a){
    var u = a.href, name = a.getAttribute('download') || 'file';
    Promise.resolve(blobs[u] || fetch(u).then(function(r){ return r.blob(); })).then(function(b){
      return b64of(b).then(function(d){ return call('save', { name:name, type:(b.type || '').split(';')[0], data:d }); });
    }).then(function(r){
      var o = { type:'ok', icon:'down', title:'Saved to Downloads', text:r.name, duration:6500, tag:'amn-save', actions:[
        { label:'Open', onClick:function(){ call('openFile', { uri:r.uri, type:r.type }).catch(function(){ if(typeof toast === 'function') toast('No app on this phone can open this file', 'error'); }); } },
        { label:'Share', onClick:function(){ call('shareFile', { uri:r.uri, type:r.type, name:r.name }).catch(function(){}); } } ] };
      if(window.AMIsland) AMIsland.show(o);
    }).catch(function(e){ if(typeof toast === 'function') toast('Could not save the file: ' + (e.message || e), 'error'); });
  }
  var AP = HTMLAnchorElement.prototype, clk = AP.click, dsp = EventTarget.prototype.dispatchEvent;
  AP.click = function(){ if(isDl(this)){ save(this); return; } return clk.apply(this, arguments); };
  AP.dispatchEvent = function(e){ if(e && e.type === 'click' && isDl(this)){ save(this); return true; } return dsp.apply(this, arguments); };
  D.addEventListener('click', function(e){ var a = e.isTrusted && e.target && e.target.closest && e.target.closest('a[download]'); if(isDl(a)){ e.preventDefault(); save(a); } }, true);

  /* ── printing ── */
  function pageSize(doc){
    var out = { size:'A4', land:false, own:false };   /* own: the page sets its own margin; otherwise the usual 1 cm of Chrome */
    function rd(txt){
      var m = /@page\s*(?::\w+\s*)?\{([^}]*)\}/gi, x;
      while((x = m.exec(txt))){ var b = x[1].toLowerCase(); if(/margin/.test(b)) out.own = true; var z = /size\s*:\s*([^;]+)/.exec(b);
        if(z){ if(/letter/.test(z[1])) out.size = 'LETTER'; else if(/legal/.test(z[1])) out.size = 'LEGAL'; else if(/a5/.test(z[1])) out.size = 'A5'; else if(/a4/.test(z[1])) out.size = 'A4'; out.land = /landscape/.test(z[1]); } }
    }
    [].forEach.call(doc.querySelectorAll('style'), function(s){ if(/@page/.test(s.textContent)) rd(s.textContent); });
    return out;
  }
  function printFrame(w){
    var doc = w.document, c = doc.documentElement.cloneNode(true);
    [].forEach.call(c.querySelectorAll('script'), function(s){ s.remove(); });
    /* what is typed in fields, and drawings, are part of the page */
    var a = doc.querySelectorAll('input,textarea,canvas'), b = c.querySelectorAll('input,textarea,canvas');
    [].forEach.call(a, function(el, i){ var t = b[i]; if(!t) return;
      if(el.tagName === 'CANVAS'){ try{ var im = doc.createElement('img'); im.src = el.toDataURL(); im.style.cssText = el.style.cssText; im.width = el.clientWidth || el.width; t.replaceWith(im); }catch(e){} }
      else if(el.tagName === 'TEXTAREA') t.textContent = el.value; else t.setAttribute('value', el.value); });
    var ps = pageSize(doc);
    if(!ps.own){ var st = doc.createElement('style'); st.textContent = '@page{margin:10mm}'; (c.querySelector('head') || c).appendChild(st); }   /* Chrome's usual 1 cm */
    return call('printHtml', { html:'<!DOCTYPE html>' + c.outerHTML, title:doc.title || D.title || 'am. nexus', page:ps }).then(function(){ try{ w.dispatchEvent(new Event('afterprint')); }catch(e){} }, function(e){ if(typeof toast === 'function') toast('Could not open print: ' + (e.message || e), 'error'); });
  }
  /* whatever happens with the print screen: once you are back in the app, printing counts as finished */
  window.addEventListener('focus', function(){ setTimeout(function(){ if(window._isPrinting && D.hasFocus()) window._isPrinting = false; }, 4000); });
  window.print = function(){
    window.dispatchEvent(new Event('beforeprint'));
    call('printPage', { title:D.title || 'am. nexus', page:pageSize(D) }).catch(function(e){ window.dispatchEvent(new Event('afterprint')); if(typeof toast === 'function') toast('Could not open print: ' + (e.message || e), 'error'); });
  };
  var cw = Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype, 'contentWindow');
  Object.defineProperty(HTMLIFrameElement.prototype, 'contentWindow', { configurable:true, enumerable:true, get:function(){
    var w = cw.get.call(this);
    try{ if(w && w.document && !(w.print && w.print.__amn)){ var f = function(){ printFrame(w); }; f.__amn = 1; w.print = f; } }catch(e){}
    return w;
  } });
  /* document.open() can leave the frame with the browser's own print again: put ours back whenever it is written */
  var cd = Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype, 'contentDocument');
  Object.defineProperty(HTMLIFrameElement.prototype, 'contentDocument', { configurable:true, enumerable:true, get:function(){ void this.contentWindow; return cd.get.call(this); } });

  /* ── new windows: web links go to the phone's own apps; an empty window (old print pages) becomes a hidden frame ── */
  window.open = function(u){
    u = u == null ? '' : String(u);
    if(u && u !== 'about:blank'){ call('openUrl', { url:new URL(u, location.href).href }).catch(function(){}); return { closed:false, close:function(){}, focus:function(){} }; }
    var f = D.createElement('iframe'); f.setAttribute('aria-hidden', 'true');
    f.style.cssText = 'position:fixed;left:-10000px;top:0;width:816px;height:1056px;border:0;visibility:hidden';
    D.body.appendChild(f); setTimeout(function(){ f.remove(); }, 120000);
    var w = f.contentWindow; try{ w.close = function(){}; }catch(e){} return w;
  };

  /* ── cheque reminders: the phone keeps its own list, so alarms ring with the app closed ── */
  function lsj(k, d){ try{ var v = localStorage.getItem(k); return v == null ? d : JSON.parse(v); }catch(e){ return d; } }
  function remCfg(){ var c = window.M8 && M8.store ? M8.store.get('m8.chqRem', null) : lsj('m8.chqRem', null); if(!c || !Array.isArray(c.rules)) c = { rules:[{ days:1, time:'09:00' }, { days:0, time:'08:30' }], overdue:true, custom:{} }; return c; }
  function remOn(){ if(INIT.perm !== 'granted') return false; return !(window.M8 && M8.store && M8.store.get('m8.pushWant', null) === false); }
  var sT = 0, last = '';
  function doSync(){
    sT = 0;
    try{
      if(!window._firebaseReady || typeof CHQ !== 'function') return;
      var u = window._auth && window._auth.currentUser; if(!u) return;
      var list = CHQ();
      if(!loaded){ if(list && list.length) loaded = true; else if(Date.now() - T0 < 20000) return; }
      var c = remCfg(), o = { on:remOn(), rules:c.rules, overdue:!!c.overdue, custom:c.custom || {},
        cheques:(list || []).filter(function(q){ return q && q.date && !q.cleared; }).map(function(q){ return { id:String(q.id), party:q.party || '', chequeNo:String(q.chequeNo || ''), amount:+q.amount || 0, date:q.date }; }),
        auth:{ rt:u.refreshToken || '', key:window._auth.app.options.apiKey, db:window._auth.app.options.databaseURL } };
      var s = JSON.stringify(o); if(s === last) return; last = s;
      call('reminders', o).catch(function(){ last = ''; });
    }catch(e){}
  }
  var loaded = false, T0 = Date.now();
  function sync(now){ if(sT && !now) return; clearTimeout(sT); sT = setTimeout(doSync, now ? 60 : 1500); }

  /* ── Google sign-in: opens Chrome, the token comes back ── */
  function googleToken(){ return call('signIn').then(function(r){ return r; }, function(e){ throw e; }); }

  window.AMNative = { version:INIT.version, call:call, printFrame:printFrame, sync:sync, googleToken:googleToken,
    testReminder:function(){ return call('testReminder'); },
    /* a newer Android app: downloaded, checked and installed over this one (books and sign-in stay) */
    installApk:function(a, prog){ apkCb = prog || null; return call('installApk', { url:a.url, sha256:a.sha256 }); } };
  /* full screen on / off, the camera hole's exact place, and where a slide is not Android's "back" (app 1.3+) */
  if(INIT.screen){ window.AMNative.screen = INIT.screen;
    window.AMNative.look = function(o){ return call('look', o).then(function(d){ EV.screen(d); return d; }); };
    window.AMNative.edges = function(r){ return call('edges', { r:r }); }; }
  /* the liquid glass bottom bar, drawn by the phone (Android 13+) */
  if(INIT.glass) window.AMNative.glass = {
    set:function(o){ return call('glass', o); },
    frame:function(csv){ window.AMBridge.postMessage('G' + csv); },
    end:function(){ window.AMBridge.postMessage('G'); }
  };
  /* (1.4) a small soft photo of the screen, for the menu's glass */
  if(INIT.glass2) window.AMNative.glass.snap = function(r){ return call('glassSnap', { r:r }); };
  /* a layer of its own for the menu: only for tests */
  if(INIT.glass2) window.AMNative.glass.menu = {
    set:function(o){ return call('glassMenu', o); },
    snap:function(r, b){ return call('glassSnap', { r:r, b:b || null }); },
    frame:function(csv){ window.AMBridge.postMessage('M' + csv); },
    end:function(){ window.AMBridge.postMessage('M'); }
  };
  /* the phone's own short ticks */
  if(INIT.tick) window.AMNative.haptic = function(k, lv){ call('haptic', { k:k, l:lv }).catch(function(){}); };

  /* the phone was busy and restarted the app while Chrome was open for the sign-in: carry on by itself */
  if(INIT.token) (function(){ var n = 0, t = setInterval(function(){ var b = D.querySelector('#am-signin [data-a="google"]'); if(b){ clearInterval(t); b.click(); } else if(++n > 100) clearInterval(t); }, 150); })();

  /* signed out: the phone forgets its reminder list too */
  window.addEventListener('firebaseReady', function(){
    sync();
    setInterval(function(){ sync(); }, 60000);
  });
  var gn = 0, gone = setInterval(function(){ if(++gn > 40){ clearInterval(gone); return; } if(D.getElementById('am-signin')){ clearInterval(gone); last = ''; call('signedOut').catch(function(){}); } }, 1500);

  /* tells the phone side this version starts fine (three failed starts in a row → it goes back to the built-in one) */
  window.addEventListener('load', function(){ setTimeout(function(){ if(typeof window.showPage === 'function' && window.M8) call('ready', { build:+window.AM_BUILD || 0 }).catch(function(){}); }, 300); });
})();
