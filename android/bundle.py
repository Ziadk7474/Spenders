"""Puts everything the app needs inside the APK: the app itself, the PDF/Excel tools, the Firebase code and the fonts."""
import re, os, sys, shutil, urllib.request
SRC, OUT = sys.argv[1], 'app/src/main/assets'
www, ext = f'{OUT}/www', f'{OUT}/ext'
for d in (www, ext): shutil.rmtree(d, ignore_errors=True); os.makedirs(d)
for f in sorted(os.listdir(SRC)):
    if f.endswith('.png') or f in ('index.html', 'version.json', 'manifest.json', 'manifest-phone.json'): shutil.copy(f'{SRC}/{f}', f'{www}/{f}')
os.makedirs(f'{www}/lib')
for f in os.listdir(f'{SRC}/lib'):
    if f.endswith('.js'): shutil.copy(f'{SRC}/lib/{f}', f'{www}/lib/{f}')
html = open(f'{SRC}/index.html', encoding='utf-8').read()
UA = 'Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Mobile Safari/537.36'
def get(u): return urllib.request.urlopen(urllib.request.Request(u, headers={'User-Agent': UA}), timeout=60).read()
def put(p, b): os.makedirs(os.path.dirname(p), exist_ok=True); open(p, 'wb').write(b)
for u in sorted(set(re.findall(r'https://www\.gstatic\.com/firebasejs/[\w./-]+\.js', html))): put(ext + '/firebase' + u.split('/firebasejs')[1], get(u)); print('firebase', u)
def key(s):
    h = 5381
    for c in s: h = ((h << 5) + h + ord(c)) & 0xffffffff
    d = '0123456789abcdefghijklmnopqrstuvwxyz'; o = ''
    while h: o = d[h % 36] + o; h //= 36
    return o
KEEP = {'latin', 'latin-ext', 'arabic'}; n = 0
for u in sorted(set(re.findall(r'https://fonts\.googleapis\.com/css2\?[^"\'\s<>)\\]+', html))):
    u = u.replace('&amp;', '&'); css = get(u).decode(); put(f'{ext}/css/{key(u)}.css', css.encode()); print('css', key(u), u)
    for sub, face in re.findall(r'/\* ([\w-]+) \*/\s*@font-face \{(.*?)\}', css, re.S):
        if sub not in KEEP: continue
        f = re.search(r'url\((https://fonts\.gstatic\.com/[^)]+)\)', face).group(1); p = ext + '/fonts' + f.split('fonts.gstatic.com')[1]
        if not os.path.exists(p): put(p, get(f)); n += 1
print('fonts', n)
print('total MB', round(sum(os.path.getsize(os.path.join(r, f)) for r, _, fs in os.walk(OUT) for f in fs) / 1e6, 1))
