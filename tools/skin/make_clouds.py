# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Makes the six clouds of the saves in the art of one game and puts them onto its sheet of signs, so make the signs first (make_signs.py).
# A cloud is built like the round signs of the game: the same edge, the same rings, the same middle, the same kind of letters.
#
#   python tools/skin/make_clouds.py FOLDER --rings "4.5 #060808, 8 #c3c9ce>#363b40, 1.8 #6fd24a" --yes "#a5f078>#2c8a18" --no "#46554d>#1c2622" --call "#ffc04a>#c25a00"
#          [--glow "7 #cfdaf0"] [--shine "#ffffff80"] --ink "#ffffff" [--edge "3.4 #080e08"] [--hand bold|fine] [--font letters.ttf]
# Pixel art: drawn dot by dot, with the eight colours of make_signs.py, and one more for the ground of a cloud that asks
#   python tools/skin/make_clouds.py FOLDER --dots "#181313 #fec172 #ec9a61 #d7734e #b85e3d #85422c #5b261e #fff3d6 #a5271c"
#
#   rings   from the edge inwards, in 96ths of the height: how wide and which colour. A>B: A where light falls on it from above, B below
#   yes     the middle while the saves are in the cloud or on their way, no: while they are not, call: when the player has to choose
#   hand    how the signs are written: bold (cut and slanted) or fine (thick and thin, like a pen)
#
# Our own sample look was made with
#   Lighthouse         --rings "3.2 #8fb0d2" --yes "#96541c" --no "#0c1726" --call "#8a2a20" --ink "#fff0d6"
import sys, os, numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy.ndimage import distance_transform_edt as edt, gaussian_filter as soft
sys.stdout.reconfigure(encoding='utf8'); sys.path.insert(0, os.path.dirname(os.path.abspath(__file__))); import skinfile
arg = sys.argv[1:]; opt = {}
while any(a.startswith('--') for a in arg): i = next(i for i, a in enumerate(arg) if a.startswith('--')); opt[arg[i][2:]] = arg[i + 1]; del arg[i:i + 2]
if len(arg) != 1 or not ('dots' in opt or 'rings' in opt): sys.exit(open(__file__, encoding='utf8').read().split('\nimport')[0])
D = arg[0].rstrip('/\\') + '/'; S = skinfile.read(D + 'skin.json'); H = S['signs']['high']; NAMES = ['NOTHING', 'HERE', 'SAVED', 'MOVING', 'WAITS', 'ASKS']
def col(c): c = c.strip().lstrip('#'); return np.array([int(c[i:i + 2], 16) / 255 for i in range(0, len(c), 2)] + ([1.0] if len(c) == 6 else []))
def tone(t): a = [col(c) for c in t.split('>')]; return a[0], a[-1]
# Circles and one bar: x, y and radius with the height as 1. Flat below, one big top, one small one before it.
ROUND = [(.77, .405, .405), (.40, .50, .225), (.275, .725, .275), (1.165, .69, .31)]; BAR = (.275, .60, 1.165, 1.0); WIDE = 1.475

def smooth():
    K = 6; q = H / 96; rings = [(float(a.split()[0]) * q, tone(a.split()[1])) for a in opt['rings'].split(',')]
    glow = (float(opt['glow'].split()[0]) * q, col(opt['glow'].split()[1])) if 'glow' in opt else None; room = (glow[0] * 1.5 if glow else 0) + 1
    tall = H - 2 * room; W = round(tall * WIDE + 2 * room); Y, X = np.mgrid[0:H * K, 0:W * K]; X = ((X + .5) / K - room) / tall; Y = ((Y + .5) / K - room) / tall
    body = np.zeros(X.shape, bool)
    for x, y, r in ROUND: body |= (X - x) ** 2 + (Y - y) ** 2 < r * r
    body |= (X > BAR[0]) & (X < BAR[2]) & (Y > BAR[1]) & (Y < BAR[3])
    deep = edt(body) / K; far = edt(~body) / K; edge_at = deep - far; gy, gx = np.gradient(soft(deep, 2.0 * K * q)); n = np.hypot(gx, gy) + 1e-9; down = (1 - gy / n) / 2   # 0: light falls on it, 1: it looks down
    def over(im, c, a): a = (a * c[..., 3:] if c.ndim == 3 else a * c[3]); im[..., :3] = c[..., :3] * a + im[..., :3] * (1 - a); im[..., 3:] = a + im[..., 3:] * (1 - a)
    def step(d, at): return np.clip((d - at) * K + .5, 0, 1)[..., None]
    font = opt.get('font'); fine = opt.get('hand') == 'fine'; ink = col(opt['ink']); edge = (float(opt['edge'].split()[0]) * q, col(opt['edge'].split()[1])) if 'edge' in opt else None
    U = tall * K; ox = room * K; cx, cy = .765, .575   # the middle of the signs, where the cloud has the most room
    def pen(draw):   # one sign, as a mask
        m = Image.new('L', (W * K, H * K)); d = ImageDraw.Draw(m); draw(d); return np.asarray(m) > 127
    def poly(d, pts, slant=0.0): d.polygon([(ox + (cx + x - slant * y) * U, ox + (cy + y) * U) for x, y in pts], fill=255)
    def stroke(d, a, b, wa, wb):   # from a to b, as wide as wa there and wb here
        (x0, y0), (x1, y1) = a, b; l = np.hypot(x1 - x0, y1 - y0); px, py = -(y1 - y0) / l, (x1 - x0) / l; poly(d, [(x0 + px * wa / 2, y0 + py * wa / 2), (x1 + px * wb / 2, y1 + py * wb / 2), (x1 - px * wb / 2, y1 - py * wb / 2), (x0 - px * wa / 2, y0 - py * wa / 2)])
    def ball(d, x, y, r): d.ellipse((ox + (cx + x - r) * U, ox + (cy + y - r) * U, ox + (cx + x + r) * U, ox + (cy + y + r) * U), fill=255)
    def tick(d):
        if fine: stroke(d, (-.225, .005), (-.055, .190), .050, .125); stroke(d, (-.080, .215), (.270, -.235), .110, .034); ball(d, -.066, .186, .056)
        else: poly(d, [(-.30, .03), (-.155, -.055), (-.075, .06), (.195, -.255), (.315, -.185), (-.055, .27)])
    def arrow(d):
        if fine: stroke(d, (0, .22), (0, -.10), .055, .075); poly(d, [(0, -.29), (.185, -.01), (0, -.10), (-.185, -.01)]); stroke(d, (-.09, .215), (.09, .215), .040, .040)
        else: poly(d, [(0, -.29), (.25, -.015), (.095, -.015), (.095, .235), (-.095, .235), (-.095, -.015), (-.25, -.015)], .10)
    def wait(d):
        for x in (-.21, 0, .21): poly(d, [(x, .015), (x + .068, .10), (x, .185), (x - .068, .10)]) if fine else poly(d, [(x - .07, .015), (x + .07, .015), (x + .07, .165), (x - .07, .165)], .14)
    def call(d):
        if font: 
            f = ImageFont.truetype(font, round(U * .62)); a, b, c, e = d.textbbox((0, 0), '!', font=f); k = .56 * U / (e - b); f = ImageFont.truetype(font, round(U * .62 * k)); a, b, c, e = d.textbbox((0, 0), '!', font=f); d.text((ox + cx * U - (a + c) / 2, ox + (cy - .01) * U - (b + e) / 2), '!', font=f, fill=255)
        else: poly(d, [(-.085, -.27), (.085, -.27), (.055, .075), (-.055, .075)], .12); poly(d, [(-.07, .125), (.07, .125), (.07, .255), (-.07, .255)], .12)
    def off(d): stroke(d, (-.50, -.42), (.50, .40), .05 if fine else .085, .05 if fine else .085)
    signs = {'SAVED': tick, 'MOVING': arrow, 'WAITS': wait, 'ASKS': call, 'HERE': off}; pics = {}
    for name in NAMES:
        im = np.zeros((H * K, W * K, 4)); kind = 'yes' if name in ('SAVED', 'MOVING') else 'call' if name == 'ASKS' else 'no'; dim = name in ('NOTHING', 'HERE', 'WAITS')
        if glow: over(im, glow[1], (np.exp(-(far / glow[0] * 1.5) ** 2) * ~body * (.55 if dim else 1))[..., None])
        at = 0
        for w, (a, b) in rings:
            if name == 'ASKS' and w < 3 * q and at > 0: a = b = np.append(tone(opt['call'])[0][:3], 1)   # the thin line has the colour of the middle
            over(im, a + (b - a) * down[..., None], step(edge_at, at)); at += w
        a, b = tone(opt[kind]); t = np.clip((Y - .12) / .80, 0, 1)[..., None]; heart = np.exp(-(((X - cx) / .52) ** 2 + ((Y - .62) / .40) ** 2))[..., None]
        c = a + (b - a) * (t if fine else np.clip(.25 + heart * .95, 0, 1)); over(im, c, step(edge_at, at))
        if 'shine' in opt:   # a streak along the upper left edge, as on glass
            band = (np.abs(deep - at - 3.2 * q) < 1.7 * q) & (X > .47) & (X < .70) & (Y < .40); over(im, col(opt['shine']), soft(band.astype(float), .5 * K)[..., None])
        if name in signs:
            m = pen(signs[name]); d_out = edt(~m) / K; d_in = edt(m) / K
            if edge: over(im, edge[1], np.clip((edge[0] - d_out) * K + .5, 0, 1)[..., None])
            low = ink.copy(); low[:3] *= .90; over(im, ink + (low - ink) * np.clip((Y - cy + .25) / .5, 0, 1)[..., None], np.clip((d_in - d_out) * K + .5, 0, 1)[..., None])
        if name == 'NOTHING': im[..., :] *= .72
        small = im.reshape(H, K, W, K, 4).mean((1, 3)); small[..., :3] /= np.maximum(small[..., 3:], 1e-6); pics[name] = Image.fromarray((np.clip(small, 0, 1) * 255 + .5).astype('uint8'), 'RGBA')
    return pics

SHAPE = '''
...........ooooo.......
.........oo#####oo.....
........o#########o....
...ooo.o###########o...
..o###o############o...
.o##################oo.
.o####################o
o#####################o
o#####################o
o#####################o
o#####################o
.o###################o.
..o#################o..
...ooooooooooooooooo...
'''.split()
GLYPH = {'SAVED': '......## .....### ##..###. ######.. .####... ..##....', 'MOVING': '...##... ..####.. .######. ...##... ...##... ...##...', 'WAITS': '##.##.## ##.##.##', 'ASKS': '## ## ## ## .. ##'}
def dots():
    C = [tuple(int(round(v * 255)) for v in col(c)) for c in opt['dots'].split()]; o, h, l, m, s, d, k, w, c = C; pics = {}; tall, wide = len(SHAPE), len(SHAPE[0]); body = lambda x, y: 0 <= y < tall and 0 <= x < wide and SHAPE[y][x] == '#'
    for name in NAMES:
        im = Image.new('RGBA', (wide, H)); up = (H - tall) // 2; lit = name in ('SAVED', 'MOVING'); ground = c if name == 'ASKS' else d if lit else k
        for y in range(tall):
            for x in range(wide):
                if SHAPE[y][x] == 'o': im.putpixel((x, y + up), o)
                if not body(x, y): continue
                top, left, right, low = (not body(x + a, y + b) for a, b in ((0, -1), (-1, 0), (1, 0), (0, 1))); t2, l2, r2, b2 = (not body(x + a, y + b) for a, b in ((0, -2), (-2, 0), (2, 0), (0, 2)))
                p = (w if lit else h) if top or left and not low else s if low else m if right else (h if lit else l) if t2 or l2 else m if b2 or r2 else ground
                im.putpixel((x, y + up), p)
        if name in GLYPH:
            g = GLYPH[name].split(); x0 = 12 - len(g[0]) // 2; y0 = up + (6 if name != 'WAITS' else 8) - (1 if len(g) > 5 else 0)
            for sh, q in ((1, o), (0, w)): [im.putpixel((x0 + i + sh, y0 + j + sh), q) for j, r in enumerate(g) for i, z in enumerate(r) if z == '#']
        if name == 'HERE':
            for j in range(H): 
                x = 3 + round(j * 16 / (H - 1))
                for i, q in ((-1, o), (0, w), (1, w), (2, o)): 0 <= x + i < wide and im.putpixel((x + i, j), q)
        if name == 'NOTHING': im.putalpha(im.getchannel('A').point(lambda v: round(v * .72)))
        pics[name] = im
    return pics

pics = dots() if 'dots' in opt else smooth(); at = {k: v for k, v in S['signs']['at'].items() if not k.startswith('cloud_')}; sheet = Image.open(D + S['signs']['file']).convert('RGBA')
y = max(v[1] for v in at.values()) + H + 2; x = 0; rows = [y]; put = {}
for n in NAMES:
    if x + pics[n].width > sheet.width: x = 0; y += H + 2
    put[n] = (x, y); x += pics[n].width + 2
new = Image.new('RGBA', (sheet.width, y + H)); new.paste(sheet.crop((0, 0, sheet.width, min(sheet.height, rows[0] - 2))), (0, 0))
for n in NAMES: new.paste(pics[n], put[n]); at['cloud_' + n] = [*put[n], pics[n].width]
f = S['signs']['file']; new.save(D + f, **({'optimize': True} if f.endswith('.png') else {'quality': 90, 'method': 6})); S['signs']['at'] = at; skinfile.write(D + 'skin.json', S)
print(f'{D}{f}: six clouds, {new.width} x {new.height}, {os.path.getsize(D + f) // 1024} KB')
