# Where the divider of the split screen stands in every frame of data/app/<clip>: python3 -I tools/teiler.py split-try  ->  data/<clip>_x.json {n, fps, d: [u of the divider's middle | null], l: [right edge of the left page], r: [left edge of the right page]}
import sys, json, glob, os
from PIL import Image
n = sys.argv[1]; J = json.load(open(f'data/app/{n}/clip.json')) if os.path.exists(f'data/app/{n}/clip.json') else {'n': len(glob.glob(f'data/app/{n}/[0-9]*.jpg')), 'fps': 5}; out = {'n': J['n'], 'fps': J['fps'], 'd': [], 'l': [], 'r': []}
for f in sorted(glob.glob(f'data/app/{n}/[0-9]*.jpg')):
    m = Image.open(f).convert('RGB'); w, h = m.size; k = w / 1280; px = m.load(); y = round(400 * k); d = None
    # the divider: warm grey all the way down, between two panes; looked for on several rows
    def run(y):
        a = None
        for x in range(round(300 * k), w - 2):
            r, g, b = px[x, y]
            if 205 < r < 232 and r - b > 3 and r - b < 22: a = a or x
            elif a:
                if x - a > 6 * k: return (a + x) / 2
                a = None
    hits = [v for v in (run(round(q * k)) for q in (330, 520, 700)) if v]
    if len(hits) >= 2 and max(hits) - min(hits) < 4 * k: d = sorted(hits)[len(hits) // 2]
    if d is None: out['d'].append(None); out['l'].append(None); out['r'].append(None); continue
    x = round(d)
    while x > 0 and px[x, round(600 * k)][0] < 251: x -= 1
    l = x; x = round(d)
    while x < w - 1 and px[x, round(520 * k)][0] > 90: x += 1
    out['d'].append(round(d / w, 5)); out['l'].append(round(l / w, 5)); out['r'].append(round(x / w, 5))
# one lost picture is filled in; both edges lie at a fixed distance from the middle (measured while it stands still), so a stroke of ink beside them cannot fool us
D = out['d']
for i in range(1, len(D) - 1):
    if D[i] is None and D[i - 1] and D[i + 1]: D[i] = round((D[i - 1] + D[i + 1]) / 2, 5)
med = lambda a: sorted(a)[len(a) // 2]
for k_ in 'lr':
    o = med([v - d for v, d in zip(out[k_], D) if v is not None and d is not None]); out[k_] = [None if d is None else round(d + o, 5) for d in D]
json.dump(out, open(f'data/{n}_x.json', 'w')); print(n, len(D), 'pictures, narrowest', min(d for d in D if d))
