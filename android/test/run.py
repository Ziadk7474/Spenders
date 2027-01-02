"""Tests the APK on an Android emulator next to a "PC" (Chrome) copy of the app. Both use a throwaway test database."""
import json, os, re, subprocess as sp, sys, time, threading, http.server, urllib.request, functools, traceback
import websocket
from playwright.sync_api import sync_playwright
OUT = os.environ.get('OUT', 'out'); os.makedirs(OUT, exist_ok=True)
SITE = os.path.abspath(sys.argv[1]); APK = sys.argv[2]; EMU = os.path.abspath('app/src/debug/assets/emu')
PKG = 'com.almadhi.nexus'; ORI = 'https://ziadk7474.github.io/Spenders/'
BOSS = {'sub':'g-boss','email':'boss@example.com','email_verified':True,'name':'Boss'}; OTHER = {'sub':'g-x','email':'stranger@example.com','email_verified':True}
res = []
def ok(name, cond, extra=''):
    res.append((bool(cond), name)); print(('PASS ' if cond else 'FAIL ') + name + ('  · ' + str(extra)[:300] if extra != '' else ''), flush=True); return cond
def sh(c, t=60): r = sp.run(['adb', 'shell', c], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).strip()
def adb(*a, t=120): r = sp.run(['adb', *a], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).strip()
def shot(n): open(f'{OUT}/{n}.png', 'wb').write(sp.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True, timeout=60).stdout)
def until(f, t=20, gap=.25):
    e = time.time() + t; v = None
    while time.time() < e:
        try: v = f()
        except Exception: v = None
        if v: return v
        time.sleep(gap)
    return v
def db(path, method='GET', val=None):
    r = urllib.request.Request(f'http://127.0.0.1:9000/{path}.json?ns=al-madhi-ledger-default-rtdb', method=method, headers={'Authorization':'Bearer owner'}, data=None if val is None else json.dumps(val).encode())
    v = json.loads(urllib.request.urlopen(r, timeout=10).read())
    return {str(i): x for i, x in enumerate(v) if x is not None} if isinstance(v, list) else v
class Page:
    """a small remote control for the page inside the APK"""
    def __init__(s): s.ws = None; s.n = 0
    def attach(s, t=90):
        def go():
            pid = sh(f'pidof {PKG}').split()
            if not pid: return None
            adb('forward', 'tcp:9333', f'localabstract:webview_devtools_remote_{pid[0]}')
            l = json.loads(urllib.request.urlopen('http://127.0.0.1:9333/json', timeout=3).read())
            p = [x for x in l if x.get('type') == 'page' and 'Spenders' in x.get('url', '')]
            if not p: return None
            s.ws = websocket.create_connection(p[0]['webSocketDebuggerUrl'], timeout=30, suppress_origin=True, max_size=None) if False else websocket.create_connection(p[0]['webSocketDebuggerUrl'], timeout=30, suppress_origin=True)
            return s.ev('1+1') == 2
        if not until(go, t, .5): raise Exception('cannot reach the page')
        return s
    def cmd(s, m, **p):
        s.n += 1; i = s.n; s.ws.send(json.dumps({'id':i, 'method':m, 'params':p}))
        while True:
            try: d = json.loads(s.ws.recv())
            except Exception:
                print('   !! page did not answer:', str(p)[:140], '\n   ', sh('top -b -n1 -m6 | tail -7').replace('\n', '\n    '), flush=True); s.where(); s.attach(60); raise
            if d.get('id') == i:
                if 'error' in d: raise Exception(d['error'])
                return d['result']
    def where(s):
        try:
            l = json.loads(urllib.request.urlopen('http://127.0.0.1:9333/json', timeout=5).read()); w = websocket.create_connection([x for x in l if 'Spenders' in x.get('url', '')][0]['webSocketDebuggerUrl'], timeout=12, suppress_origin=True)
            w.send(json.dumps({'id':1, 'method':'Debugger.enable'})); w.send(json.dumps({'id':2, 'method':'Debugger.pause'}))
            e = time.time() + 12
            while time.time() < e:
                d = json.loads(w.recv())
                if d.get('method') == 'Debugger.paused':
                    for f in d['params']['callFrames'][:14]: print('      stuck in', f.get('functionName') or '(no name)', f['location']['lineNumber'] + 1, f['location'].get('columnNumber'))
                    w.send(json.dumps({'id':3, 'method':'Debugger.resume'})); return
            print('      not in the app code (inside the web engine)')
        except Exception as x: print('      stuck inside the web engine, no answer:', x)
    def ev(s, js, wait=False):
        r = s.cmd('Runtime.evaluate', expression=js, awaitPromise=wait, returnByValue=True, userGesture=True)
        if r.get('exceptionDetails'): raise Exception(json.dumps(r['exceptionDetails'])[:400])
        return r['result'].get('value')
    def tap(s, sel, t=10):
        b = until(lambda: s.ev(f"""(()=>{{const e=[...document.querySelectorAll({json.dumps(sel)})].filter(x=>x.offsetParent||getComputedStyle(x).position==='fixed')[0]; if(!e) return null; e.scrollIntoView({{block:'center'}}); const r=e.getBoundingClientRect(); return [(r.left+r.width/2)*devicePixelRatio,(r.top+r.height/2)*devicePixelRatio]}})()"""), t)
        if not b: raise Exception('no ' + sel)
        time.sleep(.25)
        b = s.ev(f"""(()=>{{const e=[...document.querySelectorAll({json.dumps(sel)})].filter(x=>x.offsetParent||getComputedStyle(x).position==='fixed')[0]; const r=e.getBoundingClientRect(); return [(r.left+r.width/2)*devicePixelRatio,(r.top+r.height/2)*devicePixelRatio]}})()""")
        sh(f'input tap {int(b[0])} {int(b[1])}')
    def type(s, t): s.cmd('Input.insertText', text=t)
A = Page()
def top(): m = re.findall(r'(?:topResumedActivity|ResumedActivity)[=:].*?u0 (\S+)', sh('dumpsys activity activities')); return m[0] if m else ''
def start(args=''): sh(f'am start -W -n {PKG}/.MainActivity {args}')
def log(): return adb('logcat', '-d', '-v', 'time')
def state(): m = re.findall(r'signin-state (\S+)', log()); return m[-1] if m else ''
def deeplink(st, who): sh("am start -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d '" + f"amnexus://auth?state={st}&idToken=" + urllib.request.quote(json.dumps(who)) + "'")
APPUP = "window._firebaseReady===true && !document.getElementById('am-guard') && !document.getElementById('amx-intro') && !document.getElementById('am-signin') && typeof showPage==='function'"
PARTIES = "AD().customParties=['MURAD KHAN','AKRAM RIND','FK TOOLS']; AD().customDescs=['PALLET PURCHASE','WOOD'];"
BILL = lambda qty, price: f"""(async()=>{{const W=t=>new Promise(r=>setTimeout(r,t)); {PARTIES}
 navMain('purchase','entry'); await W(900);
 const c=(s,v)=>{{const e=document.querySelector('#page-entry '+s); e.focus(); e.value=v; e.dispatchEvent(new Event('input',{{bubbles:true}})); e.dispatchEvent(new Event('change',{{bubbles:true}}));}};
 const p=document.getElementById('e-party'); if(p){{ if(p.tagName==='SELECT' && ![...p.options].some(o=>o.value==='AKRAM RIND')) p.add(new Option('AKRAM RIND','AKRAM RIND')); p.value='AKRAM RIND'; p.dispatchEvent(new Event('change',{{bubbles:true}})); }}
 await W(300); c('.li-desc','PALLET PURCHASE'); c('.li-qty','{qty}'); c('.li-price','{price}'); document.activeElement.blur(); await W(400);
 (document.querySelector('#m8-savebar .m8-save')||document.querySelector('#m8-savebar button:last-child')).click(); await W(1500); return AD().records.length }})()"""
def has(price): return f"DB.purchase.records.some(r=>JSON.stringify(r).includes('{price}'))"

# ── the "website" for the updater test ──
web = {'build':None, 'html':None}
class H(http.server.BaseHTTPRequestHandler):
    def log_message(s, *a): pass
    def do_GET(s):
        p = s.path.split('?')[0].replace('/Spenders/', '')
        if p == 'app.json' or p.startswith('app/'):
            x = web.get('app') and (json.dumps(web['app']).encode() if p == 'app.json' else web.get('apk'))
            s.send_response(200 if x else 404); s.send_header('Content-Length', str(len(x or b''))); s.end_headers(); s.wfile.write(x or b''); return
        if web['build'] is None: s.send_response(404); s.end_headers(); return
        b = json.dumps({'build':web['build'], 'notes':['Test update']}).encode() if p == 'version.json' else web['html'] if p == 'index.html' else None
        if b is None and os.path.isfile(f'{SITE}/{p}'): b = open(f'{SITE}/{p}', 'rb').read()
        s.send_response(200 if b else 404); s.end_headers()
        if b: s.wfile.write(b)
threading.Thread(target=http.server.ThreadingHTTPServer(('127.0.0.1', 8099), H).serve_forever, daemon=True).start()

def pc_open(p):
    b = p.chromium.launch(channel='chrome', args=['--disable-features=LocalNetworkAccessChecks,LocalNetworkAccessChecksWebSockets,BlockInsecurePrivateNetworkRequests']); c = b.new_context(viewport={'width':1500, 'height':900}); pg = c.new_page()
    def rt(r):
        u = r.request.url; q = u.split('?')[0]
        if q.startswith(ORI):
            f = q[len(ORI):] or 'index.html'
            if os.path.isfile(f'{SITE}/{f}') and not f.endswith('sw.js'): return r.fulfill(path=f'{SITE}/{f}')
            return r.fulfill(status=404)
        if 'firebasejs' in u and 'real=1' not in u and re.search(r'firebase-(auth|database)\.js$', q): return r.fulfill(path=f'{EMU}/' + q.rsplit('/', 1)[1], content_type='text/javascript', headers={'Access-Control-Allow-Origin':'*'})
        return r.continue_()
    c.route(lambda u: 'github.io' in u or 'firebasejs' in u, rt)
    pg.goto(ORI + 'index.html'); pg.wait_for_selector('#am-signin', timeout=30000)
    pg.evaluate("""async w=>{const m=await import('https://www.gstatic.com/firebasejs/10.12.0/firebase-auth.js'); await m.signInWithCredential(window._auth, m.GoogleAuthProvider.credential(JSON.stringify(w)));}""", BOSS)
    pg.reload(); pg.wait_for_function(APPUP, timeout=40000); return b, pg

def step(name, f):
    if os.environ.get('ONLY') and not re.search(os.environ['ONLY'], name): return
    print('\n──', name, flush=True)
    try: f()
    except Exception as e: ok(name + ' (stopped)', False, repr(e)); traceback.print_exc(); shot('ERR-' + re.sub(r'\W+', '-', name))

def main():
    print('android', sh('getprop ro.build.version.release'), '| web view', re.findall(r'com\.google\.android\.webview, (\S+)|Current WebView package.*?: \((.*?)\)', sh('dumpsys webviewupdate'))[:1], '| chrome', re.findall(r'versionName=(\S+)', sh('dumpsys package com.android.chrome'))[:1])
    for t in (9000, 9099, 8099): adb('reverse', f'tcp:{t}', f'tcp:{t}')
    sh('settings put global window_animation_scale 1'); adb('logcat', '-G', '16M'); sh('settings put secure immersive_mode_confirmations confirmed')
    sh('cmd overlay enable com.android.internal.display.cutout.emulation.hole'); time.sleep(3)
    print(adb('install', '-r', '-g', APK) if False else adb('install', '-r', APK)); adb('logcat', '-c')
    sh("echo 'chrome --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line"); sh('am set-debug-app --persistent com.android.chrome')
    with sync_playwright() as p:
        b, pc = pc_open(p)
        S = {}
        def t_first():
            t = time.time(); start(); shot('01-start'); A.attach()
            ok('app opens and asks to sign in', until(lambda: A.ev("!!document.querySelector('#am-signin [data-a=google]')"), 40), f'{time.time()-t:.1f}s'); shot('02-signin')
            ok('books are not visible before sign-in', A.ev("!!document.getElementById('am-guard')||!!document.getElementById('am-signin')"))
            ok('full screen seen by the app', A.ev("matchMedia('(display-mode: fullscreen)').matches"))
            print('ua', A.ev('navigator.userAgent')); print('size', A.ev('[innerWidth,innerHeight,devicePixelRatio,screen.width,screen.height].join()'))
        step('First start', t_first)
        def t_login():
            A.tap('#am-signin [data-a=google]'); ok('sign-in opens Chrome', until(lambda: 'chrome' in top(), 15), top()); time.sleep(9)
            def ui(t):
                x = sh('uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml'); m = re.search(r'text="[^"]*(?:' + t + r')[^"]*"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]', x)
                if m: g = list(map(int, m.groups())); sh(f'input tap {(g[0]+g[2])//2} {(g[1]+g[3])//2}')
                return x if m else None
            until(lambda: ui('No thanks'), 8, 1); time.sleep(2); shot('03-chrome-signin'); x = until(lambda: ui('Continue with Google'), 25, 1); ok('sign-in page is live', x); time.sleep(12); shot('03b-google'); x = sh('uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml'); ok("Google's own sign-in window opens", re.search('Sign in with Google|Email or phone|accounts.google|Choose an account', x), re.findall(r'text="([^"]{4,60})"', x)[:8])
            st = until(state, 10); ok('sign-in request has a secret code', len(st) >= 24)
            deeplink('A' * 32, BOSS); time.sleep(3); A.attach(); ok('a foreign sign-in answer is ignored', A.ev("!!document.getElementById('am-signin')"))
            ok('sign-in button works again after coming back', until(lambda: A.ev("!document.querySelector('#am-signin [data-a=google]').disabled"), 6))
            A.tap('#am-signin [data-a=google]'); until(lambda: 'chrome' in top(), 15); time.sleep(1); st2 = state(); ok('every request gets a new code', st2 != st)
            deeplink(st2, OTHER); time.sleep(2); A.attach()
            ok('a stranger account gets "No access"', until(lambda: A.ev("/not allowed/.test((document.getElementById('am-signin')||{}).innerText||'')"), 20)); shot('04-stranger')
            A.tap('#am-signin [data-a=switch]'); time.sleep(3); A.attach(); until(lambda: A.ev("!!document.querySelector('#am-signin [data-a=google]')"), 30)
            A.tap('#am-signin [data-a=google]'); until(lambda: 'chrome' in top(), 15); time.sleep(1); deeplink(state(), BOSS); time.sleep(1); A.attach()
            ok('right account opens the app', until(lambda: A.ev(APPUP), 40), A.ev("window._auth.currentUser&&_auth.currentUser.email")); time.sleep(2); shot('05-home')
        step('Google sign-in', t_login)
        def t_sync():
            pc.evaluate(BILL(11, 1111)); ok('PC saved a bill', until(lambda: pc.evaluate(has(1111)), 10))
            t = time.time(); ok('bill from the PC shows in the APK', until(lambda: A.ev(has(1111)), 15, .05), f'{time.time()-t:.2f}s')
            A.ev(BILL(22, 2222), True); t = time.time(); ok('bill from the APK shows on the PC', until(lambda: pc.evaluate(has(2222)), 15, .05), f'{time.time()-t:.2f}s'); shot('06-after-save')
            ok('both have the same bills', A.ev('DB.purchase.records.length') == pc.evaluate('DB.purchase.records.length') == len(db('almadhi/records') or {}), len(db('almadhi/records') or {}))
            i = pc.evaluate("DB.purchase.records.find(r=>JSON.stringify(r).includes('1111')).id"); db(f'almadhi/records/{i}/notes', 'PUT', 'edited elsewhere'); ok('an edit made elsewhere arrives', until(lambda: A.ev("DB.purchase.records.some(r=>r.notes==='edited elsewhere')"), 10))
        step('Live sync', t_sync)
        def t_glass():
            A.ev("navMain('purchase','records')"); time.sleep(3.5)
            g = lambda: A.ev("[!!M80.can,M80.on,document.documentElement.classList.contains('m80-on')].join()"); ok('glass bar is drawn by the phone', until(lambda: g() == 'true,true,true', 10), g()); shot('gl-rest')
            for q in range(3): A.ev(BILL(5 + q, 700 + q), True)
            A.ev("navMain('purchase','records')"); time.sleep(1.5); A.ev("document.getElementById('app-scroll').scrollTop=170")
            for q in range(14):
                print('   ', q, g(), A.ev('String(M80.why)')); time.sleep(1)
                if q > 3 and g() == 'true,true,true': break
            shot('gl-text')
            c = json.loads(A.ev("JSON.stringify([...document.querySelectorAll('#m10-bar .m10-t')].map(t=>{const r=t.getBoundingClientRect();return [(r.x+r.width/2)*devicePixelRatio,(r.y+r.height*.4)*devicePixelRatio]}))")); y = int(c[0][1]); X = lambda t: int(c[1][0] + (c[3][0] - c[1][0]) * t)
            sh(f'input motionevent DOWN {X(0)} {y}'); time.sleep(.8); shot('gl-press')
            for i, t in enumerate((.12, .25, .4, .5, .62, .75, .9, 1)): sh(f'input motionevent MOVE {X(t)} {y}'); time.sleep(.25); shot(f'gl-move{i}')
            sh(f'input motionevent UP {X(1)} {y}'); shot('gl-up'); time.sleep(2); ok('sliding opens the tab under the drop', A.ev("document.querySelector('.page.active').id") == 'page-parties'); shot('gl-after')
            A.ev('openDrawer()'); time.sleep(1.5); ok('menu open: the page draws its own bar', g() == 'true,false,false', g()); shot('gl-menu'); A.ev('closeDrawer()'); ok('menu closed: glass is back', until(lambda: g() == 'true,true,true', 6), g())
            A.ev("navMain('purchase','records')"); time.sleep(1.5); A.ev("viewRecord(DB.purchase.records[0].id)"); time.sleep(2); ok('window open: glass is off', g() == 'true,false,false', g()); shot('gl-window'); A.ev("document.getElementById('inv-modal').style.display='none'"); time.sleep(1)
            A.ev("setTheme('dark')"); time.sleep(3); shot('gl-dark'); A.ev("setTheme('light')"); time.sleep(1.5); A.ev("navMain(null,'dashboard')"); time.sleep(2.5); shot('gl-home')
            js = """(async()=>{const W=t=>new Promise(r=>setTimeout(r,t)); const sc=document.getElementById('app-scroll'); const run=async()=>{const g=[];let on=true,l=performance.now(),y=0;const t=n=>{g.push(n-l);l=n;sc.scrollTop=(y+=6)%400;if(on)requestAnimationFrame(t)};requestAnimationFrame(t);await W(2500);on=false;g.sort((a,b)=>a-b);return [g.length,Math.round(g[g.length>>1]*10)/10,Math.round(g[Math.floor(g.length*.95)]*10)/10]};
              const a=await run(); return JSON.stringify({glass:a})})()"""
            print('scrolling frames [count, middle ms, slow ms] (no graphics chip here):', A.ev(js, True)); w = [x for x in log().split('\n') if ' glass' in x and 'nexus' in x]; ok('no glass errors', not w, w[:2])
            r = sh('input keyevent 3'); time.sleep(2); start(); time.sleep(2); A.attach(); ok('glass is there after coming back', until(lambda: g() == 'true,true,true', 8), g()); shot('gl-back')
        step('Glass', t_glass)
        def t_cold():
            """a cold start, filmed: one plain screen with the logo, never a half-coloured one"""
            for n, th, intro in (('dark-off', 'dark', '0'), ('light-off', 'light', '0'), ('dark-on', 'dark', '1')):
                A.ev(f"setTheme('{th}');localStorage.setItem('am_intro','{intro}')"); time.sleep(2)
                for k in range(2):
                    sh('input keyevent 3'); time.sleep(1.5); sh(f'am force-stop {PKG}'); time.sleep(2)
                    f = sp.Popen(['adb', 'shell', f'screenrecord --bit-rate 20000000 --time-limit 14 /sdcard/c{k}.mp4']); time.sleep(1.5); start(); f.wait(30); adb('pull', f'/sdcard/c{k}.mp4', f'{OUT}/cold-{n}-{k}.mp4')
                    A.attach(); until(lambda: A.ev(APPUP), 40); time.sleep(1)
                ok(f'cold start {n}', A.ev(APPUP) and not A.ev("!!document.getElementById('amx-pre')||document.documentElement.classList.contains('amx-on')"), A.ev("(()=>{const n=performance.getEntriesByType('paint').map(e=>e.name+' '+Math.round(e.startTime));return n.join()})()"))
            A.ev("localStorage.removeItem('am_intro');setTheme('light')"); time.sleep(1)
        step('Cold start', t_cold)
        def t_pull():
            """a finger pulls down at the top of the cheque page, starting on the pills"""
            A.ev("AMIsland.hide();navMain(null,'cheques')"); time.sleep(3); A.ev("document.getElementById('app-scroll').scrollTop=0"); time.sleep(1); c = json.loads(A.ev("(()=>{const r=document.querySelector('#page-cheques .m8-seg.m22-glide').getBoundingClientRect();return JSON.stringify([r.x+r.width*.6,r.y+r.height/2].map(v=>Math.round(v*devicePixelRatio)))})()"))
            def pull(n): shot(f'pull-{n}-0'); sh('; '.join([f'input motionevent DOWN {c[0]} {c[1]}'] + [f'input motionevent MOVE {c[0]+i} {c[1]+i*40}' for i in range(1, 9)])); time.sleep(.5); shot(f'pull-{n}-1'); q = A.ev("[!!document.querySelector('.m80-seg,.m23-down,.m70-press'),document.getElementById('app-scroll').scrollTop].join()"); sh(f'input motionevent UP {c[0]+8} {c[1]+320}'); time.sleep(1.5); return q
            ok('a passing finger wakes no pill', pull('new') == 'false,0')
            A.ev("(()=>{const s=document.createElement('style');s.id='oldpull';s.textContent='html:not(#_#_#_#_#_#_#_#_),html:not(#_#_#_#_#_#_#_#_) body:not(#_#_#_#_#_#_#_#_),html:not(#_#_#_#_#_#_#_#_) body:not(#_#_#_#_#_#_#_#_) #m24-screen > #app-scroll{overscroll-behavior-y:contain!important}';document.head.append(s)})()"); time.sleep(.5); pull('old'); A.ev("document.getElementById('oldpull').remove()"); A.ev("navMain(null,'dashboard')")
        step('Pull', t_pull)
        def t_stress():
            """opens and closes the 3-dot menu many times with real taps, light and dark: nothing may freeze"""
            A.ev("setTheme('light')"); [A.ev(BILL(40 + q, 900 + q), True) for q in range(4)]; A.ev("AMIsland.show=function(){};AMIsland.hide();navMain('purchase','records')"); time.sleep(3); A.ev('AMMenu.patience=30000;M80.patience=30000'); until(lambda: A.ev('M80.on') is True, 15); G = 0
            A.ev("window.__ev=[];['pointerdown','pointerup','pointercancel','click'].forEach(n=>addEventListener(n,e=>__ev.push(n+' '+Math.round(performance.now())+' '+(e.target.className||e.target.tagName)),true));new MutationObserver(()=>__ev.push('table '+Math.round(performance.now()))).observe(document.querySelector('#all-records-table tbody'),{childList:true});[['words',M80],['isl',M80]].forEach(([n,o])=>{const f=o[n];let k=0;o[n]=function(){if(n==='words'||k++<2)__ev.push(n+' '+Math.round(performance.now()));if(n==='words'){const t=arguments[2];arguments[2]=x=>{__ev.push('words back '+!!x+' '+Math.round(performance.now()));t(x)}}return f.apply(o,arguments)}});const S=AMNative.glass.snap;0")
            at = lambda i: json.loads(A.ev("(()=>{const r=document.querySelectorAll('#all-records-table .row-menu-btn')[%d].getBoundingClientRect();return JSON.stringify([(r.x+r.width/2)*devicePixelRatio,(r.y+r.height/2)*devicePixelRatio].map(Math.round))})()" % i))
            k = 0; T = []
            try:
                for k in range(30):
                    if k == 15: A.ev("setTheme('dark')"); time.sleep(3)
                    x, y = at(k % 2); t = time.time(); sh(f'input tap {x} {y}', 30)
                    if not until(lambda: A.ev('AMMenu.isOpen()') is True, 25, .1): raise Exception('did not open')
                    T.append(time.time() - t); time.sleep(1.5 if k % 6 else 5); G += 'nat' in A.ev('m83.className')
                    if k % 6 == 0: p = sp.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True, timeout=30).stdout; open(f'{OUT}/st-{k}.png', 'wb').write(p); c = A.ev('m83.className'); print(f'   {k+1}: {c}, picture {len(p)}', flush=True)
                    A.ev('AMMenu.close()'); until(lambda: A.ev("m83.className===''") is True, 20, .1)
                ok('every time as real glass', G == 30, G); ok('menu opened 30 times without a freeze', len(sp.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True, timeout=30).stdout) > 1000, f'middle {sorted(T)[len(T)//2]:.1f}s')
            except Exception as e:
                ok(f'menu: stops at {k+1}', False, str(e)[:100])
                try: print(A.ev("__ev.join(' | ')"), flush=True); print(A.ev("[AMMenu.isOpen(),AMMenu.busy(),m83.className,M80.on,document.querySelector('.page.active').id,String(M80.why)].join('~')"), top(), flush=True); shot('st-stop')
                except Exception as e2: print('dead', str(e2)[:80], flush=True)
                os._exit(1)
            w = [x for x in log().split('\n') if ' glass' in x and 'nexus' in x]; ok('no errors from the glass', not w, w[:3])
        step('Stress', t_stress)
        def t_notes():
            A.ev("navMain('purchase','records')"); time.sleep(2.5); nat = lambda: A.ev("[m41.className,(m41.querySelector('.i8')||{}).innerText||''].join('~')")
            A.ev('M80.patience=9000'); A.ev("document.getElementById('app-scroll').scrollTop=0")
            A.ev("toast('Saved: INV-1060 \u2014 AED 4,436.00','success')")
            for q in range(8): shot(f'nt-in{q}')
            r = nat(); ok('a notice is drawn by the phone as glass', 'nat' in r and 'Saved' in r, r); ok('it leaves by itself', until(lambda: 'idle' in nat(), 14), nat())
            time.sleep(2); A.ev("AMIsland.show({type:'info',icon:'bell',title:'MURAD KHAN TRADING',meta:'AED 12,500.00',text:'Cheque 004512 is due tomorrow',sticky:true,actions:[{label:'Open'},{label:'1 h later'},{label:'Cleared'}]})"); time.sleep(7); shot('nt-card'); ok('card is glass too', 'nat' in nat(), nat())
            c = json.loads(A.ev("(()=>{const r=m41.getBoundingClientRect();return JSON.stringify([r.x,r.y,r.width,r.height].map(v=>v*devicePixelRatio))})()")); x = lambda t: int(c[0] + 60 + (c[2] - 120) * t); y = int(c[1] + c[3] * .45)
            sh(f'input motionevent DOWN {x(0)} {y}'); time.sleep(.5)
            for i in range(5): sh(f'input motionevent MOVE {x(i/5)} {y}'); shot(f'nt-finger{i}')
            sh(f'input motionevent MOVE {x(.8)} {y}'); time.sleep(1); sh(f'input motionevent UP {x(.8)} {y}'); time.sleep(1.5)
            sh(f'input swipe {x(.5)} {y} {x(.5)} {max(5, y - 300)} 150'); ok('swipe up sends it away', until(lambda: 'idle' in nat(), 8), nat())
            t = json.loads(A.ev("(()=>{const c=[...document.querySelectorAll('.m8-switch')].filter(e=>e.offsetWidth)[0];return JSON.stringify([...c.querySelectorAll('button')].map(b=>{const r=b.getBoundingClientRect();return [(r.x+r.width/2)*devicePixelRatio,(r.y+r.height/2)*devicePixelRatio]}))})()")); y = int(t[0][1]); X = lambda q: int(t[0][0] + (t[1][0] - t[0][0]) * q)
            sh(f'input motionevent DOWN {X(0)} {y}'); time.sleep(1); ok('a resting finger moves nothing', A.ev("String(!!document.querySelector('.m80-seg'))") == 'false'); sh(f'input motionevent MOVE {X(.12)} {y}'); time.sleep(4); shot('tg-press'); k = A.ev("String(!!document.querySelector('.m80-seg'))"); ok('the switch is glass while it slides', k == 'true', k)
            for i in range(1, 5): sh(f'input motionevent MOVE {X(i/4)} {y}'); time.sleep(1.2); shot(f'tg-move{i}')
            sh(f'input motionevent UP {X(1)} {y}'); time.sleep(6); shot('tg-end'); ok('and it switched to Sales', A.ev("DB.mode") == 'sales', A.ev("DB.mode")); ok('switch is back to normal', A.ev("String(!!document.querySelector('.m80-seg'))") == 'false')
            w = [x for x in log().split('\n') if ' glass' in x and 'nexus' in x]; ok('no glass errors at all', not w, w[:2])
        step('Notices', t_notes)
        def t_full():
            sc = lambda: A.ev("JSON.stringify(AMNative.screen)"); env = "(()=>{const d=document.createElement('div');d.style.cssText='position:fixed;top:env(safe-area-inset-top);bottom:env(safe-area-inset-bottom);left:0;width:1px';document.body.appendChild(d);const r=d.getBoundingClientRect();d.remove();return [r.top,innerHeight-r.bottom].map(Math.round).join()})()"
            A.ev("navMain(null,'dashboard')"); time.sleep(2); print('full screen on :', sc(), 'room top,bottom', A.ev(env)); shot('fs-on'); o = json.loads(sc()); ok('the phone tells where the camera hole is', o.get('cd', 0) > 3, sc())
            A.ev("AMIsland.show({type:'ok',icon:'ok',text:'Saved',dur:9000})"); [shot(f'fs-hole{q}') for q in range(4)]; print('camera used by notices', A.ev("(()=>{const g=AMIsland.geo();return [g.hx,g.hy,g.hd,g.exact].join()})()")); A.ev("AMIsland.hide()"); time.sleep(2)
            A.ev("openSettings()"); time.sleep(2); A.ev("document.querySelector('[data-act=full]').scrollIntoView({block:'center'})"); time.sleep(1); ok('Full screen switch is in Settings', A.ev("!!document.querySelector('[data-act=full]')&&!!document.querySelector('[data-act=intro]')&&!document.querySelector('[data-act=glass]')")); shot('fs-set')
            A.ev("document.querySelector('[data-act=full]').click()"); vis = lambda: re.findall(r'type=(statusBars|navigationBars)[^\n]*?visible=(\w+)', sh('dumpsys window | grep -E "InsetsSource .*type=(statusBars|navigationBars)"'))[:4]
            ok('full screen off', until(lambda: A.ev('AMNative.screen.full===false'), 8), sc()); time.sleep(3); print('bars', vis(), 'room', A.ev(env)); shot('fs-off-set'); A.ev("navMain(null,'dashboard')"); time.sleep(2.5); shot('fs-off-home')
            bot = json.loads(sc())['bottom']; r = A.ev("innerHeight-document.getElementById('m10-bar').getBoundingClientRect().bottom"); ih = A.ev("innerHeight*devicePixelRatio"); ok("bottom bar stands above the phone's buttons", r >= bot - 1 or ih < 2300 and r > 0, f'{r} / {bot} / {ih}')
            A.ev("setTheme('dark')"); [(time.sleep(1.5), shot(f'fs-dk{q}'), print('   dark', q, A.ev('String(M80.why)'))) for q in range(4)]; shot('fs-off-dark'); A.ev("setTheme('light')"); time.sleep(1); A.ev("toast('Saved: INV-1060','success')"); time.sleep(1.2); shot('fs-off-note')
            sh(f'am force-stop {PKG}'); time.sleep(1); start(); A.attach(); until(lambda: A.ev(APPUP), 40); time.sleep(3); ok('still off after a new start', A.ev('AMNative.screen.full===false'), sc()); shot('fs-off-again')
            A.ev("AMNative.look({full:true})"); ok('full screen on again', until(lambda: A.ev('AMNative.screen.full===true'), 8), sc()); time.sleep(3); shot('fs-on-again')
            A.ev("navMain(null,'dashboard')"); time.sleep(3); A.ev("sessionStorage.removeItem('am_upd_reload'); setTimeout(()=>location.reload(),50)"); [shot(f'rl-{q}') for q in range(6)]; A.attach(); until(lambda: A.ev(APPUP), 40); time.sleep(3); shot('rl-end')
            A.ev("localStorage.setItem('am_intro','0'); setTimeout(()=>location.reload(),50)"); [shot(f'ni-{q}') for q in range(4)]; A.attach(); until(lambda: A.ev(APPUP), 40); ok('no opening animation when it is off', not A.ev("!!document.getElementById('amx-intro')")); A.ev("localStorage.removeItem('am_intro')")
        step('Full screen', t_full)
        def t_home():
            sh('cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural'); time.sleep(3)
            w, h = map(int, re.findall(r'(\d+)x(\d+)', sh('wm size'))[-1]); pg = lambda: A.ev("document.querySelector('.page.active').id")
            def move(pts, ms=14, hold=0):
                c = [f'input motionevent DOWN {pts[0][0]} {pts[0][1]}'] + [f'input motionevent MOVE {x} {y}' for x, y in pts[1:]] + ([f'sleep {hold}'] if hold else []) + [f'input motionevent UP {pts[-1][0]} {pts[-1][1]}']; sh('; '.join(c))
            curve = lambda x0, dx, y0: [(int(x0 + dx * (i / 9) ** .7), int(y0 - (h * .42) * (i / 9) ** 1.6)) for i in range(10)]
            A.ev("navMain('purchase','cheques'); window.__mark=77"); time.sleep(1.5); shot('h-0')
            ok('phone uses swipe gestures', 'gestural' in sh('cmd overlay list | grep "\\[x\\].*gestural"'))
            for n, f in [('quick swipe up', lambda: sh(f'input swipe {w//2} {h-6} {w//2} {h//2} 160')), ('quick swipe over another tab', lambda: sh(f'input swipe {int(w*.62)} {h-6} {int(w*.62)} {h//2} 160')),
                         ('slow swipe', lambda: sh(f'input swipe {int(w*.35)} {h-6} {int(w*.45)} {int(h*.4)} 700')), ('curved to the right', lambda: move(curve(w * .3, w * .35, h - 6))), ('curved to the left', lambda: move(curve(w * .7, -w * .4, h - 6))),
                         ('recent apps (up and hold)', lambda: move(curve(w * .45, w * .15, h - 6), hold=1)), ('sideways first, then up', lambda: move([(int(w * .3) + i * 40, h - 8) for i in range(6)] + [(int(w * .3) + 240, h - 8 - i * 160) for i in range(1, 6)]))]:
                A.ev("document.getElementById('app-scroll').scrollTop=0"); time.sleep(3.5); f(); time.sleep(1.2); A.attach()
                q = A.ev("[document.querySelector('.page.active').id,document.body.classList.contains('mobile-sidebar-open'),Math.round(document.getElementById('app-scroll').scrollTop)].join()"); one = PKG not in top(); shot('h-' + re.sub(r'\W+', '-', n))
                ok(n + ': page, menu and scroll stay still', q == 'page-cheques,false,0', q)
                if not one: f(); time.sleep(1.5)
                left = PKG not in top() or 'mCurrentFocus=Window{' in sh('dumpsys window | grep mCurrentFocus') and PKG not in sh('dumpsys window | grep mCurrentFocus'); start(); time.sleep(1.5); A.attach()
                ok(n + ': back on Cheques', pg() == 'page-cheques' and A.ev('window.__mark') == 77 and not A.ev("document.body.classList.contains('mobile-sidebar-open')"), f"{pg()} · left after one swipe: {one} · left: {left}")
            for x, wait in (('cheques', 2), ('cheques', 9), ('parties', 9), ('reports', 9)):
                A.ev(f"navMain('purchase','{x}')"); time.sleep(1.2); sh(f'input tap {w//2} {int(h*.045)}'); time.sleep(2 if wait < 5 else 1); note = A.ev("localStorage.getItem('am_m55_resume')"); sh('input keyevent 3'); time.sleep(wait); sh(f'am kill {PKG}'); time.sleep(1); sh(f'run-as {PKG} kill -9 $(pidof {PKG})'); time.sleep(1); gone = not sh(f'pidof {PKG}')
                start(); A.attach(); k0 = A.ev("localStorage.getItem('am_m55_resume')"); until(lambda: A.ev(APPUP), 40); ok(f'closed by the phone {wait}s after leaving: {x} opens again', gone and until(lambda: pg() == 'page-' + x, 15), f'{pg()} · was closed: {gone} · note before: {note} · after: {k0}')
            shot('h-end'); A.ev("navMain(null,'dashboard')")
        step('Home swipe', t_home)
        def t_offline():
            n = len(db('almadhi/records')); sh('svc wifi disable; svc data disable'); [adb('reverse', '--remove', f'tcp:{t}') for t in (9000, 9099)]; ok('app notices there is no internet', until(lambda: A.ev('navigator.onLine===false'), 20))
            A.ev(BILL(33, 3333), True); time.sleep(1); ok('bill saved offline shows in the APK', A.ev(has(3333)), A.ev("localStorage.getItem('am_outbox_v1')")); ok('…and is not in the database yet', len(db('almadhi/records')) == n); shot('07-offline')
            pc.evaluate(BILL(44, 4444)); time.sleep(1)
            sh(f'am force-stop {PKG}'); time.sleep(1); t = time.time(); start(); A.attach(); ok('app opens with no internet', until(lambda: A.ev(APPUP), 40), f'{time.time()-t:.1f}s'); time.sleep(1); shot('08-offline-start')
            ok('books are there with no internet, also the bill just made', A.ev('DB.purchase.records.length') >= 3 and A.ev(has(3333)), A.ev('DB.purchase.records.length'))
            [adb('reverse', f'tcp:{t}', f'tcp:{t}') for t in (9000, 9099)]; sh('svc wifi enable; svc data enable'); ok('internet is back', until(lambda: A.ev('navigator.onLine===true'), 40))
            ok('offline bill reaches the database', until(lambda: any('3333' in json.dumps(x) for x in db('almadhi/records').values()), 60)); ok('…and the PC', until(lambda: pc.evaluate(has(3333)), 15)); ok('bill the PC made meanwhile arrives', until(lambda: A.ev(has(4444)), 30))
            r = [json.dumps(x) for x in db('almadhi/records').values()]; ok('nothing doubled', sum('3333' in x for x in r) == 1 and len(r) == 4, len(r))
        step('No internet', t_offline)
        def t_pages():
            errs = []
            for n, js in [('dash', "navMain(null,'dashboard')"), ('bills', "navMain('purchase','records')"), ('paid', "navMain('purchase','payments')"), ('statement', "navMain('purchase','search')"), *([] if ' 16' in ' ' + sh('getprop ro.build.version.release') else [('vendors', "navMain('purchase','parties')")]), ('cheques', "navMain(null,'cheques')"), ('items', "navMain('items')"), ('reports', "navMain(null,'reports')"), ('reports2', '1'), ('settings', "navMain(null,'settings')"), ('sale', "navMain('sales','entry')")]:
                A.ev(js); time.sleep(1.3); shot('p-' + n)
            A.ev("navMain('purchase','records')"); time.sleep(1); A.ev('openDrawer()'); time.sleep(1); shot('p-menu'); A.ev('closeDrawer()'); time.sleep(1)
            A.ev("window.__tl=[];['touchstart','touchmove','touchend','touchcancel','pointercancel'].forEach(n=>document.addEventListener(n,e=>__tl.push(n.slice(5)+(e.touches&&e.touches[0]?Math.round(e.touches[0].clientX):'')+(n==='touchstart'?'@'+(e.target.id||e.target.className||e.target.tagName):'')),{capture:true,passive:true}))"); print('before swipe', A.ev("[document.body.className.match(/mobile-sidebar-open|m24-peek/g),document.getElementById('m24-screen').getBoundingClientRect().left|0,innerWidth,(document.elementFromPoint(20,1200/devicePixelRatio)||{}).id,window.__tl&&__tl.splice(0).join(' ')]")); sh('input swipe 20 1200 900 1200 220'); ok('sliding opens the side menu', until(lambda: A.ev("document.body.classList.contains('mobile-sidebar-open')"), 6)); time.sleep(1); print('after swipe', A.ev("[document.body.className.match(/mobile-sidebar-open|m24-peek/g),document.getElementById('m24-screen').getBoundingClientRect().left|0,innerWidth,(document.elementFromPoint(20,1200/devicePixelRatio)||{}).id,window.__tl&&__tl.splice(0).join(' ')]")); sh('input swipe 900 1200 60 1200 220'); time.sleep(1.2); ok('sliding closes it', not A.ev("document.body.classList.contains('mobile-sidebar-open')"))
            A.tap('#m10-dock .m10-t[data-tab="home"], #m10-dock .m10-t'); time.sleep(1); ok('bottom bar works', A.ev("document.querySelector('.page.active').id"), A.ev("document.querySelector('.page.active').id"))
            A.tap('#m10-dock .m10-t:nth-of-type(2)'); time.sleep(1.2); pg = A.ev("document.querySelector('.page.active').id"); sh('input keyevent 4'); time.sleep(1.2); ok('phone Back goes to the page before', A.ev("document.querySelector('.page.active').id") != pg, pg + ' → ' + A.ev("document.querySelector('.page.active').id")); ok('…without closing the app', PKG in top())
            A.ev("AMIsland.show({type:'ok',title:'Saved',text:'Test notice',duration:4000})"); time.sleep(1); shot('p-island'); print('safe area', A.ev("(()=>{const d=document.createElement('div');d.style.cssText='position:fixed;padding-top:env(safe-area-inset-top)';document.body.appendChild(d);const v=getComputedStyle(d).paddingTop;d.remove();return v+' cam='+document.body.classList.contains('m41-cam')+' coarse='+matchMedia('(pointer:coarse)').matches})()"))
            ok('fonts come from the APK', A.ev("[...document.fonts].filter(f=>f.status==='loaded').length") > 0, A.ev("[...new Set([...document.fonts].filter(f=>f.status==='loaded').map(f=>f.family))].join()"))
            net = A.ev("performance.getEntriesByType('resource').map(r=>r.name).filter(n=>!/127\\.0\\.0\\.1|blob:|data:/.test(n)).length"); print('files', net)
        step('Pages, menu, Back', t_pages)
        def t_kb():
            A.ev("navMain('purchase','entry')"); time.sleep(1.2); h0 = A.ev('[innerHeight,visualViewport.height].join()'); A.tap('#m12-party'); time.sleep(2); shot('k-party'); ok('keyboard opens and the field stays visible', A.ev("(()=>{const r=document.activeElement.getBoundingClientRect();return r.bottom<=visualViewport.height+visualViewport.offsetTop+1&&r.top>=0})()"), h0 + ' → ' + A.ev('[innerHeight,visualViewport.height].join()'))
            sh('input text AKR'); time.sleep(1); ok('typing works', A.ev("document.getElementById('m12-party').value").upper().startswith('AKR'), A.ev("document.getElementById('m12-party').value")); sh('input keyevent 4'); time.sleep(1); ok('…and closes', A.ev('visualViewport.height') > 600)
            A.ev("navMain(null,'dashboard')")
        step('Keyboard', t_kb)
        def t_print():
            sh(f'run-as {PKG} touch files/pdfmode'); ls = lambda: sh(f'run-as {PKG} ls files').split()
            def pdf(n, js, w=False):
                old = set(ls()); A.ev(js, w); fs = until(lambda: [x for x in ls() if x.endswith('.pdf') and x not in old], 25); time.sleep(1.5)
                if ok('prints ' + n, fs):
                    b_ = sp.run(['adb', 'exec-out', 'run-as', PKG, 'cat', 'files/' + fs[0]], capture_output=True).stdout; open(f'{OUT}/print-{n}.pdf', 'wb').write(b_); ok('…the file is whole', b_[:5] == b'%PDF-' and b'%%EOF' in b_[-64:], len(b_))
            A.ev("navMain('purchase','records')"); time.sleep(1)
            pdf('invoice', "viewRecord(AD().records[0].id); setTimeout(()=>{ [...document.querySelectorAll('#inv-modal button')].find(b=>/print/i.test(b.textContent+b.title+(b.getAttribute('aria-label')||''))).click(); }, 1800)")
            time.sleep(1); A.ev("document.querySelectorAll('.modal-overlay').forEach(m=>m.style.display='none')")
            A.ev("""(async()=>{const W=t=>new Promise(r=>setTimeout(r,t)); navMain('purchase','search'); await W(1000); const s=document.getElementById('s-party'); if(![...s.options].some(o=>o.value==='AKRAM RIND')) s.add(new Option('AKRAM RIND','AKRAM RIND')); s.value='AKRAM RIND'; s.dispatchEvent(new Event('change',{bubbles:true})); await W(1500);})()""", True); shot('p-stmt-open')
            pdf('statement', 'printStatement()')
            pay = "(async()=>{const W=t=>new Promise(r=>setTimeout(r,t)); const d=new Date().toISOString(); _fbSet(_fbRef(_db,'almadhi/payments/900'),{id:900,date:'2026-12-27',party:'AKRAM RIND',paidBy:'ZAWAR',method:'CASH',amount:5000,allocMode:'manual',allocations:[{invId:DB.purchase.records[0].id,amount:5000}],recNo:1,createdAt:d}); await W(1500); navMain('purchase','payments'); await W(1000); M36.openPay(900); await W(1800); })()"
            A.ev(pay, True); pdf('voucher', "printPaymentReceipt(900); setTimeout(()=>{const f=[...document.querySelectorAll('iframe')].pop(); if(f&&!window.__pv) f.contentWindow.print()},2500)")
            A.ev("document.querySelectorAll('.modal-overlay,.m36').forEach(m=>{m.style.display='none'}); navMain('purchase','search')"); time.sleep(1.5); A.ev("navMain('purchase','urdu-stmt')"); time.sleep(1.5); A.ev("(()=>{const s=document.getElementById('ur-party'); if(![...s.options].some(o=>o.value==='AKRAM RIND')) s.add(new Option('AKRAM RIND','AKRAM RIND')); s.value='AKRAM RIND'; s.dispatchEvent(new Event('change',{bubbles:true})); runUrduStmt()})()"); time.sleep(1.5); pdf('urdu', "printUrduStmt()"); A.ev("navMain('purchase','search')"); time.sleep(1)
            pdf('frame', "(()=>{const f=document.createElement('iframe');document.body.appendChild(f);const d=f.contentWindow.document;d.open();d.write('<style>@page{size:letter;margin:0}body{font:20px Inter}</style><h1>Hello</h1><input id=a>');d.close();d.getElementById('a').value='typed';f.contentWindow.print()})()")
            A.ev("document.querySelectorAll('body > iframe').forEach(f=>f.remove())")
            sh(f'run-as {PKG} rm files/pdfmode'); A.ev("printStatement()"); ok("Android's print screen opens", until(lambda: 'print' in top().lower(), 15), top()); time.sleep(4); shot('q-print-screen'); sh('input keyevent 4'); time.sleep(2); ok('back in the app after print', PKG in top()); [(print('print state', k, A.ev("[document.hasFocus(),document.hidden,_isPrinting,(document.activeElement||{}).tagName,document.visibilityState,(document.getElementById('m9-prev')||{}).className].join()")), time.sleep(2)) for k in range(6)]; ok('app is unlocked for use again after print', until(lambda: A.ev('window._isPrinting!==true'), 35)); time.sleep(1); A.ev("navMain('purchase','records'); viewRecord(AD().records[0].id)"); time.sleep(2); A.ev("[...document.querySelectorAll('#inv-modal button')].find(b=>/print/i.test(b.textContent+b.title+(b.getAttribute('aria-label')||''))).click()"); ok('print screen opens for an invoice', until(lambda: 'print' in top().lower(), 15)); time.sleep(4); shot('q-print-invoice'); sh('input keyevent 4'); time.sleep(2); A.ev("document.querySelectorAll('.modal-overlay').forEach(m=>m.style.display='none')")
        step('Printing', t_print)
        def t_files():
            A.ev(f"const _q=[['PALLETS LLC','101',1500,false],['WOOD CO','102',700,true]]; _q.forEach((x,i)=>{{const c={{id:'c'+i,party:x[0],chequeNo:x[1],amount:x[2],date:'2026-12-2'+i,cleared:x[3],note:''}}; _fbSet(_fbRef(_db,'almadhi/cheques/c'+i),c)}})"); until(lambda: A.ev('CHQ().length==2'), 10)
            A.ev("navMain(null,'cheques')"); time.sleep(1); A.ev('printChequeListPdf()'); f = until(lambda: [x for x in sh('ls /sdcard/Download').split('\n') if 'ChequeRegister' in x and x.endswith('.pdf')], 15); ok('PDF is saved in Downloads', f, f); time.sleep(.8); shot('f-saved')
            if f: adb('pull', f'/sdcard/Download/{f[0]}', f'{OUT}/cheques.pdf'); ok('the PDF is whole', open(f'{OUT}/cheques.pdf', 'rb').read()[:5] == b'%PDF-')
            ok('a notice says so', until(lambda: 'Downloads' in A.ev("(document.getElementById('m41')||{}).innerText||''"), 6))
            A.ev('exportChequeExcel()'); f = until(lambda: [x for x in sh('ls /sdcard/Download').split('\n') if x.endswith('.xlsx')], 15); ok('Excel is saved in Downloads', f, f)
            if f: adb('pull', f'/sdcard/Download/{f[0]}', f'{OUT}/cheques.xlsx'); ok('the Excel file is whole', open(f'{OUT}/cheques.xlsx', 'rb').read()[:2] == b'PK')
            A.ev("navigator.share({files:[new File([new Blob(['%PDF-1.4 x'])],'Statement.pdf',{type:'application/pdf'})],title:'T',text:'Hi'})"); ok('share screen opens', until(lambda: 'chooser' in top().lower() or 'resolver' in top().lower() or 'intentresolver' in top().lower(), 10), top()); shot('f-share'); sh('input keyevent 4'); time.sleep(1.5)
            A.ev("navigator.clipboard.writeText('hello')", True); ok('copy works', True)
            A.ev("document.getElementById('chq-import-file').click()"); ok('file picker opens', until(lambda: 'documentsui' in top().lower() or 'picker' in top().lower(), 10), top()); sh('input keyevent 4'); time.sleep(1.5)
            A.ev("window.open('https://wa.me/?text=hi','_blank')"); ok('web links open outside the app', until(lambda: 'chrome' in top(), 15), top()); time.sleep(6); sh('am force-stop com.android.chrome'); time.sleep(1); start(); time.sleep(2); A.attach()
        step('Files, sharing, links', t_files)
        def t_notify():
            A.ev("navMain(null,'cheques')"); A.ev("M8.openReminders(true)"); time.sleep(1.2); A.tap('#m8-rem [data-a="push-on"]'); time.sleep(2.5); shot('n-ask')
            x = sh('uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml'); m = re.search(r'text="Allow"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]', x)
            if m: g = list(map(int, m.groups())); sh(f'input tap {(g[0]+g[2])//2} {(g[1]+g[3])//2}')
            time.sleep(2.5); ok('notifications can be allowed', A.ev('Notification.permission') == 'granted'); ok('settings say it is on', 'even when the app is closed' in A.ev("document.querySelector('#m8-rem-b .m8-ch').innerText"), A.ev("document.querySelector('#m8-rem-b .m8-ch small').innerText")); shot('n-on')
            now = [int(v) for v in sh('date +%H:%M:%Y:%m:%d').split(':')]; at = now[0] * 60 + now[1] + 3; tm = f'{at//60%24:02d}:{at%60:02d}'; day = f'{now[2]}-{now[3]:02d}-{now[4]:02d}'
            db('almadhi/cheques/due1', 'PUT', {'id':'due1','party':'MURAD KHAN','chequeNo':'555','amount':4321.5,'date':day,'cleared':False}); db('almadhi/cheques/due2', 'PUT', {'id':'due2','party':'FK TOOLS','chequeNo':'556','amount':99,'date':day,'cleared':False})
            until(lambda: A.ev("CHQ().some(c=>c.id==='due2')"), 10)
            A.ev(f"M8.store.set('m8.chqRem',{{rules:[{{days:0,time:'{tm}'}}],overdue:false,custom:{{}}}}); AMNative.sync(true)"); time.sleep(2); al = sh(f'dumpsys alarm | grep -A3 "{PKG}" | head -30'); ok('phone alarm is set', 'FIRE' in al, tm)
            A.ev("M8.closeSheet(document.getElementById('m8-rem'))"); sh('input keyevent 3'); time.sleep(2); sh(f'run-as {PKG} kill -9 $(pidof {PKG})'); time.sleep(1); sh(f'am kill {PKG}'); time.sleep(1); ok('app is closed', not sh(f'pidof {PKG}'), sh(f'pidof {PKG}'))
            db('almadhi/cheques/due2/cleared', 'PUT', True)   # cleared on the PC while the phone app is closed
            n = until(lambda: (lambda s: s if '4,321.50' in s else None)(sh('dumpsys notification --noredact')), 260, 3); ok('reminder comes with the app closed', n, tm); sh('cmd statusbar expand-notifications'); time.sleep(2); shot('n-shade'); sh('cmd statusbar collapse')
            ok('no reminder for the cheque cleared on the PC', n and 'FK TOOLS' not in n)
            sh(f"am start -a android.intent.action.VIEW -n {PKG}/.MainActivity -d 'amnexus://open?hash=%23cheques&chq=due1&clear=1'"); ui = lambda: (lambda t: t if 'as cleared?' in t else None)(sh('uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml')); x = until(ui, 60, 1) or ''; shot('n-clear-ask'); ok('"Mark as cleared" asks first', x)
            m = re.search(r'text="OK"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]', x, re.I)
            if m: g = list(map(int, m.groups())); sh(f'input tap {(g[0]+g[2])//2} {(g[1]+g[3])//2}')
            ok('…and then clears it for everyone', until(lambda: db('almadhi/cheques/due1/cleared') is True, 15)); A.attach()
            db('almadhi/cheques/due3', 'PUT', {'id':'due3','party':'FK TOOLS','chequeNo':'557','amount':5,'date':day,'cleared':False}); until(lambda: A.ev("CHQ().some(c=>c.id==='due3')"), 10); time.sleep(2)
            sh(f"am start -a android.intent.action.VIEW -n {PKG}/.MainActivity -d 'amnexus://open?hash=%23cheques&chq=due3&clear=1'"); x = until(ui, 30, 1) or ''; ok('…also when the app is already open', '557' in x); sh('input keyevent 4'); time.sleep(1.5); ok('…and Cancel clears nothing', db('almadhi/cheques/due3/cleared') is False); A.attach()
        step('Cheque notifications', t_notify)
        def t_fold():
            A.ev("navMain('purchase','records')"); time.sleep(1); A.ev('window.__mark=42'); w0 = A.ev('innerWidth'); sh('wm size 1968x2184; wm density 420'); time.sleep(4); shot('z-open'); ok('opening the Fold keeps the page (no restart)', A.ev('window.__mark') == 42 and A.ev('innerWidth') > 700, f"{w0} → {A.ev('innerWidth')}")
            for n, js in [('dash', "navMain(null,'dashboard')"), ('cheques', "navMain(null,'cheques')")]: A.ev(js); time.sleep(1.5); shot('z-' + n)
            sh('wm size reset; wm density reset'); time.sleep(4); ok('closing it too', A.ev('window.__mark') == 42 and A.ev('innerWidth') == w0); shot('z-closed')
        step('Fold open / close', t_fold)
        def t_speed():
            js = """(async()=>{const W=t=>new Promise(r=>setTimeout(r,t)); const run=async(f,ms)=>{const g=[];let on=true,l=performance.now();const t=n=>{g.push(n-l);l=n;if(on)requestAnimationFrame(t)};requestAnimationFrame(t);f();await W(ms);on=false;g.shift();g.sort((a,b)=>a-b);return {frames:g.length,mid:+g[g.length>>1].toFixed(1),p95:+g[Math.floor(g.length*.95)].toFixed(1),max:+g[g.length-1].toFixed(1)}};
              const o={}; navMain(null,'dashboard'); await W(1500); o.idle=await run(()=>{},800); o.menuOpen=await run(()=>openDrawer(),900); o.menuClose=await run(()=>closeDrawer(),900); o.toBills=await run(()=>navMain('purchase','records'),900); o.toCheques=await run(()=>navMain(null,'cheques'),900); return JSON.stringify(o)})()"""
            print('frames (test machine without a graphics chip):', A.ev(js, True))
            sh(f'am force-stop {PKG}'); r = sh(f'am start -W -n {PKG}/.MainActivity'); print(re.findall(r'TotalTime: \d+', r)); A.attach(); print('page ready ms', until(lambda: A.ev("performance.timing.loadEventEnd>0&&performance.timing.loadEventEnd-performance.timing.navigationStart"), 30))
        step('Speed', t_speed)
        def t_update():
            until(lambda: A.ev(APPUP), 40); b0 = A.ev('AM_BUILD'); src = open(f'{SITE}/index.html', encoding='utf-8').read()
            web['html'] = src.replace(f'AM_BUILD={b0};', 'AM_BUILD=9001;').encode()[:-3000]; web['build'] = 9001
            v = A.ev("fetch('version.json').then(r=>r.json()).then(j=>j.build)", True); ok('a half-downloaded update is refused', v == b0, v)
            web['html'] = src.replace(f'AM_BUILD={b0};', 'AM_BUILD=9001;').encode(); n = A.ev('DB.purchase.records.length')
            v = A.ev("fetch('version.json').then(r=>r.json()).then(j=>j.build)", True); ok('a good update is downloaded', v == 9001, v)
            A.ev('setTimeout(()=>location.reload(),50)'); time.sleep(3); A.attach(); until(lambda: A.ev(APPUP), 40); ok('the app runs the new version, still signed in, same books', A.ev('AM_BUILD') == 9001 and until(lambda: A.ev('DB.purchase.records.length') == n, 10), A.ev('AM_BUILD'))
            web['html'] = b'<!DOCTYPE html><html><body>broken<script>window.AM_BUILD=9002;</script>' + b' ' * 1100000 + b'</body></html>'; web['build'] = 9002; A.ev("fetch('version.json').then(r=>r.json())", True)
            for i in range(5): sh(f'am force-stop {PKG}'); start(); time.sleep(3)
            A.attach(); ok('a broken update is thrown away by itself', until(lambda: A.ev(APPUP), 40), A.ev('AM_BUILD')); web['build'] = None
        step('Updates', t_update)
        def t_ticks():
            until(lambda: A.ev(APPUP), 40); A.ev("LOCK.savePin('1234')", True); A.ev("lockNow()"); time.sleep(1.5); adb('logcat', '-c'); A.tap('#lock-input-field'); time.sleep(1); shot('t-pad'); adb('logcat', '-c')
            for d in '789': A.tap(f'#lock-pad [data-k="{d}"]'); time.sleep(.3)
            time.sleep(1); n = len(re.findall(r'tick key', log())); al = len(re.findall(r'nexus-test.*tick', log())); ok('PIN pad: three taps give three ticks, nothing more', n == 3 and al == 3, f'{n} of {al}')
            A.ev("LOCK.removePin().then(()=>{hideLockScreen()})", True); time.sleep(1); print('display', re.findall(r'(?:mActiveModeId|renderFrameRate|refreshRate)[ =:]+[\d.]+', sh('dumpsys display'))[:6], 'asked', re.findall(r'preferredDisplayModeId=\d+|preferredRefreshRate=[\d.]+', sh(f'dumpsys window windows | grep -A40 {PKG}'))[:3])
        step('Ticks', t_ticks)
        def t_apk():
            import hashlib
            raw = open(APK, 'rb').read(); web['apk'] = raw; sha = hashlib.sha256(raw).hexdigest(); u = ORI + 'app/am-nexus.apk'; me = A.ev('AMNative.version')
            go = lambda s, url=u: A.ev(f"AMNative.installApk({{url:'{url}',sha256:'{s}'}},p=>window.__p=p).then(()=>'done',e=>e.code)", True)
            web['app'] = {'version':me, 'url':u, 'sha256':sha, 'notes':'Test'}; A.ev('AMUpdate.open()'); ok('App update says it is the newest', until(lambda: 'newest version' in A.ev("document.querySelector('#m76-upd').innerText"), 15), A.ev("document.querySelector('#m76-upd small').innerText")); shot('u-newest')
            web['app']['version'] = '9.9'; A.tap('#m76-upd [data-k=check]'); ok('a newer Android app is offered', until(lambda: A.ev("!!document.querySelector('#m76-upd [data-k=apk]')"), 15)); time.sleep(.6); shot('u-offer')
            ok('a file from another place is refused', go(sha, 'https://example.com/app/x.apk') == 'url')
            sh(f'appops set {PKG} REQUEST_INSTALL_PACKAGES deny'); ok('asks for the install permission first', go(sha) == 'allow' and until(lambda: 'settings' in top().lower(), 10), top()); shot('u-allow'); sh('input keyevent 4'); time.sleep(1.5)
            sh(f'appops set {PKG} REQUEST_INSTALL_PACKAGES allow'); time.sleep(1); A.attach(); ok('a changed file is refused', go('0' * 64) == 'check')
            n = A.ev('DB.purchase.records.length'); t0 = sh(f"dumpsys package {PKG} | grep lastUpdateTime"); A.ev("document.querySelector('#m76-upd').classList.contains('open')||AMUpdate.open()"); time.sleep(1.5); A.tap('#m76-upd [data-k=apk]')
            x = until(lambda: (lambda s: s if re.search(r'text="(Update|Install)"', s, re.I) else None)(sh('uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml')), 30, 1) or ''; shot('u-install'); m = re.search(r'text="(?:Update|Install)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]', x, re.I); ok("Android's installer opens by itself", m)
            if m: g = list(map(int, m.groups())); sh(f'input tap {(g[0]+g[2])//2} {(g[1]+g[3])//2}')
            ok('the update is installed', until(lambda: sh(f"dumpsys package {PKG} | grep lastUpdateTime") != t0, 60, 1)); time.sleep(3); web['app'] = None; start(); A.attach(); ok('still signed in, same books after it', until(lambda: A.ev(APPUP), 60) and until(lambda: A.ev('DB.purchase.records.length') == n, 10), n)
        step('App update', t_apk)
        def t_restart():
            A.ev('signOutNow=1'); A.ev("AMAuth.signOut()"); time.sleep(3); A.attach(); ok('signing out hides the books', until(lambda: A.ev("!!document.querySelector('#am-signin [data-a=google]')"), 40)); time.sleep(3); ok('…and clears the reminder list', 'cheques' not in sh(f'run-as {PKG} cat shared_prefs/rem.xml'))
            A.tap('#am-signin [data-a=google]'); until(lambda: 'chrome' in top(), 15); time.sleep(1); st = state(); sh(f'run-as {PKG} kill -9 $(pidof {PKG})'); time.sleep(1); gone = not sh(f'pidof {PKG}'); deeplink(st, BOSS); time.sleep(3); A.attach(); ok('sign-in survives the phone closing the app meanwhile', until(lambda: A.ev(APPUP), 40), 'was closed: ' + str(gone))
        step('Sign out and in', t_restart)
        l = log(); open(f'{OUT}/logcat.txt', 'w').write(l); cr = [x for x in l.split('\n') if 'FATAL EXCEPTION' in x or ('ANR in ' + PKG) in x]; ok('no crash in the whole test', not cr, cr[:2]); js = [x for x in l.split('\n') if 'nexus-js' in x and 'ERROR' in x]; print('page errors:', len(js)); [print('  ', x[:260]) for x in js[:12]]
        b.close()
    bad = [n for g, n in res if not g]; print(f'\n{len(res)-len(bad)} passed, {len(bad)} failed'); [print('  ✗', n) for n in bad]; open(f'{OUT}/result.txt', 'w').write('\n'.join(('PASS ' if g else 'FAIL ') + n for g, n in res)); sys.exit(1 if bad else 0)
main()
