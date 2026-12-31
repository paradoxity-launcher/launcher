# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Makes the signs of all controllers in the art of one game: 52 on one sheet. Writes the places into its skin.json.
#
# The game has a blank round button and a blank bar (take the letters off first), and letters:
#   python tools/skin/make_signs.py FOLDER --font letters.ttf --disc disc.png --bar bar.png [--yes disc_yes.png] [--small disc_small.png]
# It has no button to use: plain ones in its colours
#   python tools/skin/make_signs.py FOLDER --font letters.ttf --fill "#10141c" --line "#8fa0c8" [--yesfill "#c98b3a"]
# Pixel art: drawn dot by dot. Eight colours from the game's own buttons: edge, high light, light, middle, shade, deep, ground, letters
#   python tools/skin/make_signs.py FOLDER --dots "#181313 #fec172 #ec9a61 #d7734e #b85e3d #85422c #5b261e #fff3d6"
#
# Only some of them, onto the sheet that is there. Everything else stays: pictures named like the sign (UP.png, x_BOTTOM.png)
#   python tools/skin/make_signs.py FOLDER --add DIR
#
#   --originals DIR   the game's own signs go in unchanged: pictures named like the sign (x_BOTTOM.png, k_Enter.png). The rest is made.
#   --ink "#ffffff"   letters      --edge "#080e08"   a line around the letters      --size 1.1   bigger or smaller letters
import sys, os, json, numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageFilter
sys.stdout.reconfigure(encoding='utf8'); W = os.path.dirname(os.path.abspath(__file__)).replace('\\', '/'); sys.path.insert(0, W); import skinfile
arg = sys.argv[1:]; opt = {}
while any(a.startswith('--') for a in arg): i = next(i for i, a in enumerate(arg) if a.startswith('--')); opt[arg[i][2:]] = arg[i + 1]; del arg[i:i + 2]
if len(arg) != 1 or not ('add' in opt or 'dots' in opt or 'font' in opt and ('disc' in opt or 'fill' in opt)): sys.exit(open(__file__, encoding='utf8').read().split('\nimport')[0])
D = arg[0].rstrip('/\\') + '/'; PLACES = ['BOTTOM', 'RIGHT', 'LEFT', 'TOP', 'L1', 'R1', 'L2', 'R2', 'SELECT', 'START', 'L3', 'R3']; KEYS = {'Enter': 'ENTER', 'Back': 'BACK', 'G': 'G', 'E': 'E', 'Q': 'Q', 'X': 'X'}
WORD = {'x': ['A', 'B', 'X', 'Y', 'LB', 'RB', 'LT', 'RT', 'view', 'menu', 'LS', 'RS'], 'p': ['cross', 'circle', 'square', 'triangle', 'L1', 'R1', 'L2', 'R2', 'create', 'menu', 'L3', 'R3'], 'n': ['B', 'A', 'Y', 'X', 'L', 'R', 'ZL', 'ZR', '-', '+', 'LS', 'RS']}
yes = lambda s, i: PLACES[i] == ('RIGHT' if s == 'n' else 'BOTTOM')   # Nintendo says yes on the right
# The cross: SIDE and UPDOWN are for the launcher's own lines. A game that writes buttons into its texts asks for one direction (that arrow
# lit, the others dim) and for the whole cross. The last two are for handhelds that print a triangle and a square instead of Start and Select.
ARROWS = {'SIDE': 'LR', 'UPDOWN': 'UD', 'LEFT': 'L', 'RIGHT': 'R', 'UP': 'U', 'DOWN': 'D', 'CROSS': 'LRUD'}; MORE = ['UP', 'DOWN', 'LEFT', 'RIGHT', 'CROSS', 'START_SHAPE', 'SELECT_SHAPE']
def col(c): c = c.lstrip('#'); return tuple(int(c[i:i + 2], 16) for i in range(0, len(c), 2)) + ((255,) if len(c) == 6 else ())
# ---------- smooth signs: the game's blank button, its letters
def smooth():
    H = 96; K = 4; ink, edge, big = col(opt.get('ink', '#ffffff')), col(opt['edge']) if 'edge' in opt else None, float(opt.get('size', 1)); font = opt['font'] if os.path.exists(opt['font']) else D + opt['font']
    def load(k):
        im = Image.open(opt[k]).convert('RGBA'); return im.crop(im.getchannel('A').point(lambda v: 255 if v > 8 else 0).getbbox())
    def high(im, h): return im.resize((max(1, round(im.width * h / im.height)), h), Image.LANCZOS)
    def own(w, h, r, fill):   # a plain button in the colours of the game
        im = Image.new('RGBA', (w * K, h * K)); ImageDraw.Draw(im).rounded_rectangle((K, K, w * K - K, h * K - K), r * K, fill=col(fill), outline=col(opt.get('line', '#ffffff')), width=round(3.2 * K)); return im.resize((w, h), Image.LANCZOS)
    disc = lambda ok: high(load('yes' if ok and 'yes' in opt else 'disc'), H) if 'disc' in opt else own(H, H, H / 2, opt.get('yesfill', opt['fill']) if ok else opt['fill']); small = lambda: high(load('small'), 80) if 'small' in opt else high(disc(False), 80)
    def bar(w, h=66):   # the middle gets longer, the ends stay
        if 'bar' not in opt: return own(w, h, 16, opt.get('fill', '#10141c'))
        im = high(load('bar'), h); e = min(im.width // 2 - 1, round(h * .42)); r = Image.new('RGBA', (w, h)); r.paste(im.crop((0, 0, e, h)), (0, 0)); r.paste(im.crop((e, 0, im.width - e, h)).resize((w - 2 * e, h), Image.LANCZOS), (e, 0)); r.paste(im.crop((im.width - e, 0, im.width, h)), (w - e, 0)); return r
    def put(im, f, light=1.):
        l = Image.new('L', (im.width * K, im.height * K)); f(ImageDraw.Draw(l), l.width / 2, l.height / 2); l = l.resize(im.size, Image.LANCZOS); r = im.copy()
        if edge: e = l.filter(ImageFilter.MaxFilter(5)).filter(ImageFilter.GaussianBlur(.6)); r.paste(edge[:3] + (255,), (0, 0), Image.fromarray(np.minimum(np.asarray(e), np.asarray(im.getchannel('A')))))
        r.paste(ink[:3] + (255,), (0, 0), l.point(lambda v: round(v * light))); return r
    def arrows(im, which):
        four = len(ARROWS[which]) != 2
        for lit in (False, True):
            for w in 'LRUD':
                if (w in ARROWS[which]) != lit or not lit and not four: continue
                far, near, half = (.31, .14, .10) if four else (.29, .12, .14); p = [(-far, 0), (-near, -half), (-near, half)]; p = [(-x, y) if w == 'R' else (y, x) if w == 'U' else (y, -x) if w == 'D' else (x, y) for x, y in p]
                im = put(im, lambda d, cx, cy: d.polygon([(cx + a * 88 * K, cy + b * 88 * K) for a, b in p], fill=255), 1. if lit else .38)
        return im
    def text(t, tall, room):   # as high as asked, never wider than the room
        tall *= big
        def f(d, cx, cy):
            s = 100; box = d.textbbox((0, 0), t, font=ImageFont.truetype(font, s)); k = min(tall * K / max(1, ImageDraw.Draw(Image.new('L', (4, 4))).textbbox((0, 0), 'H', font=ImageFont.truetype(font, s))[3] - ImageDraw.Draw(Image.new('L', (4, 4))).textbbox((0, 0), 'H', font=ImageFont.truetype(font, s))[1]), room * K / max(1, box[2] - box[0]))
            ft = ImageFont.truetype(font, round(s * k)); a, b, c, e = d.textbbox((0, 0), t, font=ft); d.text((cx - (a + c) / 2, cy - (b + e) / 2), t, font=ft, fill=255)
        return f
    def shape(s, u):   # u: as if the button were this high
        def f(d, cx, cy):
            q = u * K * min(big, 1.25); r, t = q * .21, max(2, round(q * .072)); L = lambda *p, w=t: d.line([(cx + x * q, cy + y * q) for x, y in p], fill=255, width=w, joint='curve'); R = lambda x0, y0, x1, y1, **k: d.rounded_rectangle((cx + x0 * q, cy + y0 * q, cx + x1 * q, cy + y1 * q), q * .03, **k)
            if s == 'circle': d.ellipse((cx - r, cy - r, cx + r, cy + r), outline=255, width=t)
            if s == 'square': R(-.18, -.18, .18, .18, outline=255, width=t)
            if s == 'cross': L((-.17, -.17), (.17, .17)); L((.17, -.17), (-.17, .17))
            if s == 'triangle': L((0, -.23), (.215, .15), (-.215, .15), (0, -.23), (.215, .15))
            if s == 'menu': [R(-.17, y - .028, .17, y + .028, fill=255) for y in (-.11, 0, .11)]
            if s == 'view': R(-.17, -.15, .05, .04, outline=255, width=round(t * .62)); R(-.06, -.05, .18, .15, fill=0); R(-.05, -.04, .17, .15, outline=255, width=round(t * .62))
            if s == 'create': R(-.15, .05, .15, .16, fill=255); [L((z * .065, -.03), (z * .155, -.16), w=round(t * .62)) for z in (-1, 0, 1)]
            if s in '+-': R(-.17, -.038, .17, .038, fill=255); s == '+' and R(-.038, -.17, .038, .17, fill=255)
            if s == 'START_SHAPE': d.polygon([(cx - .15 * q, cy - .21 * q), (cx + .23 * q, cy), (cx - .15 * q, cy + .21 * q)], fill=255)
            if s == 'SELECT_SHAPE': R(-.17, -.17, .17, .17, fill=255)
            if s in ('SIDE', 'UPDOWN'): [d.polygon([(cx + a * q, cy + b * q) for a, b in ([(z * .29, 0), (z * .12, -.14), (z * .12, .14)] if s == 'SIDE' else [(0, z * .29), (-.14, z * .12), (.14, z * .12)])], fill=255) for z in (-1, 1)]
            if s == 'arrows': L((-.33, 0), (.33, 0), w=round(t * .7)); [d.polygon([(cx + z * .43 * q, cy), (cx + z * .25 * q, cy - .13 * q), (cx + z * .25 * q, cy + .13 * q)], fill=255) for z in (-1, 1)]
        return f
    def one(s, i):
        w = WORD[s][i]
        if i < 4: return put(disc(yes(s, i)), shape(w, H) if len(w) > 1 else text(w, H * .42, H * .5))
        if i < 8: return put(bar(96 if len(w) == 1 else 108), text(w, 33, 70))
        return put(small(), shape(w, 88) if len(w) > 2 or w in '+-' else text(w, 27, 46))
    pics = {f'{s}_{b}': one(s, i) for s in 'xpn' for i, b in enumerate(PLACES)}; pics['SIDE'], pics['UPDOWN'] = put(small(), shape('SIDE', 88)), put(small(), shape('UPDOWN', 88))
    for k in MORE: pics[k] = put(small(), shape(k, 88)) if k.endswith('_SHAPE') else arrows(small(), k)
    for k, t in KEYS.items(): pics['k_' + k] = put(bar(72 if len(t) == 1 else 46 + 25 * len(t)), text(t, 30, 25 * len(t) + 12))
    pics['k_SIDE'] = put(bar(120), shape('arrows', 110)); return pics, H, 1024
# ---------- pixel art
ROUND = ['....ooooooo....', '..oohhhhhhhoo..', '.ohhllllllllho.', '.ohlkkkkkkklmo.', 'ohlkkkkkkkkklmo', 'ohlkkkkkkkkklmo', 'ohlkkkkkkkkklmo', 'ohlkkkkkkkkklmo', 'ohlkkkkkkkkklmo', 'ohlkkkkkkkkklmo', 'ohlkkkkkkkkkmso', '.olmkkkkkkkmso.', '.olmmmmmmmmsso.', '..oosssssssoo..', '....ooooooo....']
SIGN = {'A': '.###. #...# ##### #...# #...# #...# #...#', 'B': '####. #...# ####. #...# #...# #...# ####.', 'X': '#...# .#.#. ..#.. .#.#. #...# #...# #...#', 'Y': '#...# .#.#. ..#.. ..#.. ..#.. ..#.. ..#..', 'L': '#.... #.... #.... #.... #.... #.... #####', 'R': '####. #...# ####. #...# #...# #...# #...#', 'Z': '##### ....# ...#. ..#.. .#... #.... #####', 'T': '##### ..#.. ..#.. ..#.. ..#.. ..#.. ..#..', 'S': '.#### #.... .###. ....# ....# #...# .###.', '1': '..#.. .##.. ..#.. ..#.. ..#.. ..#.. #####', '2': '.###. #...# ....# ..##. .#... #...# #####', '3': '.###. #...# ....# ..##. ....# #...# .###.', 'G': '.#### #.... #..## #...# #...# #...# .###.', 'E': '##### #.... ###.. #.... #.... #.... #####', 'Q': '.###. #...# #...# #...# #...# #..#. .##.#', 'K': '#...# #..#. ###.. #..#. #...# #...# #...#', 'C': '.###. #...# #.... #.... #.... #...# .###.', 'N': '#...# ##..# #.#.# #..## #...# #...# #...#',
        'cross': '#.....# .#...#. ..#.#.. ...#... ..#.#.. .#...#. #.....#', 'circle': '..###.. .#...#. #.....# #.....# #.....# .#...#. ..###..', 'square': '####### #.....# #.....# #.....# #.....# #.....# #######', 'triangle': '...#... ...#... ..#.#.. ..#.#.. .#...#. .#...#. #######', 'menu': '####### ....... ....... ####### ....... ....... #######', 'view': '#####.. #...#.. #.##### #.#...# ###...# ..#...# ..#####', 'create': '#..#..# .#.#.#. ...#... ....... .#####. ####### .#####.', '+': '...#... ...#... ...#... ####### ...#... ...#... ...#...', '-': '....... ....... ....... ####### ....... ....... .......', 'SIDE': '..#...#.. .##...##. ###...### .##...##. ..#...#..', 'UPDOWN': '..#.. .###. ##### ..... ..... ..... ##### .###. ..#..', 'START_SHAPE': '##..... ####... ######. ####### ######. ####... ##.....', 'SELECT_SHAPE': '###### ###### ###### ###### ###### ######',
        'arrows': '..#.......#.. .##.......##. ############# .##.......##. ..#.......#..'}
def dots():
    C = dict(zip('ohlmsdkw', map(col, opt['dots'].split()))); C['.'] = (0, 0, 0, 0); G = {k: v.split() for k, v in SIGN.items()}
    if len(C) != 9: sys.exit('--dots needs eight colours')
    def paint(rows, swap={}): im = Image.new('RGBA', (len(rows[0]), len(rows))); [im.putpixel((x, y), C[swap.get(c, c)]) for y, r in enumerate(rows) for x, c in enumerate(r)]; return im
    def bar(w, up=False):
        rows = ['o' * w, 'o' + 'h' * (w - 2) + 'o', 'oh' + 'l' * (w - 4) + 'mo'] + ['ohl' + 'k' * (w - 6) + 'lmo'] * 7 + ['olm' + 'm' * (w - 6) + 'mso', 'o' + 's' * (w - 2) + 'o', 'o' * w]
        if up: rows[0] = '..' + 'o' * (w - 4) + '..'; rows[1] = '.o' + 'h' * (w - 4) + 'o.'
        else: rows[0] = '.' + rows[0][2:] + '.'
        rows[-1] = '.' + 'o' * (w - 2) + '.'; return paint(rows)
    def write(im, signs):
        x = (im.width - sum(len(G[s][0]) for s in signs) - len(signs) + 2) // 2
        for s in signs:
            g = G[s]; y = (im.height - len(g)) // 2
            for sh, c in ((1, C['o']), (0, C['w'])): [im.putpixel((x + i + sh, y + j + sh), c) for j, r in enumerate(g) for i, q in enumerate(r) if q == '#' and x + i + sh < im.width and y + j + sh < im.height]
            x += len(g[0]) + 1
        r = Image.new('RGBA', (im.width, 15)); r.paste(im, (0, (15 - im.height) // 2)); return r
    FOUR = '....U.... ...UUU... ......... .L.....R. LL.....RR .L.....R. ......... ...DDD... ....D....'.split()
    def arrows(which):   # the lit ones like letters, the others in a dark tone of the button
        im = paint(ROUND); x0 = (im.width - 9 + 1) // 2; y0 = (im.height - 9) // 2
        for sh in (1, 0): [im.putpixel((x0 + i + sh, y0 + j + sh), C['o'] if sh else C['w' if q in ARROWS[which] else 'd']) for j, r in enumerate(FOUR) for i, q in enumerate(r) if q != '.']
        r = Image.new('RGBA', (im.width, 15)); r.paste(im, (0, (15 - im.height) // 2)); return r
    LIT = {'h': 'w', 'l': 'h', 'm': 'l', 's': 'm', 'k': 'd'}; wide = [r[:7] + r[7] * 5 + r[8:] for r in ROUND]
    def one(s, i):
        w = WORD[s][i]
        if i < 4: return write(paint(ROUND, LIT if yes(s, i) else {}), [w])
        if i < 8: return write(bar(len(w) * 6 + 9, True), list(w))
        return write(paint(ROUND), [w]) if w in G else write(paint(wide), list(w))
    pics = {f'{s}_{b}': one(s, i) for s in 'xpn' for i, b in enumerate(PLACES)}; pics['SIDE'], pics['UPDOWN'] = write(paint(ROUND), ['SIDE']), write(paint(ROUND), ['UPDOWN'])
    for k in MORE: pics[k] = write(paint(ROUND), [k]) if k.endswith('_SHAPE') else arrows(k)
    for k, t in KEYS.items(): pics['k_' + k] = write(bar(len(t) * 6 + 9), list(t))
    pics['k_SIDE'] = write(bar(23), ['arrows']); return pics, 15, 256
if 'add' in opt:
    s = skinfile.read(D + 'skin.json'); g = s['signs']; H = g['high']; sheet = Image.open(D + g['file']).convert('RGBA'); at = dict(g['at']); new = {}
    for f in sorted(os.listdir(opt['add'])):
        if not f.endswith('.png'): continue
        im = Image.open(os.path.join(opt['add'], f)).convert('RGBA'); k = min(1, H / im.height); im = im.resize((max(1, round(im.width * k)), max(1, round(im.height * k))), Image.LANCZOS) if k < 1 else im; new[f[:-4]] = im
    if not new: sys.exit('No pictures in ' + opt['add'])
    x, y = 0, max(v[1] for v in at.values()) + H + 2
    for n, im in new.items():   # one that was there with the same width keeps its place
        if n in at and at[n][2] == im.width: continue
        if x + im.width > sheet.width: x, y = 0, y + H + 2
        at[n] = [x, y, im.width]; x += im.width + 2
    out = Image.new('RGBA', (sheet.width, max(v[1] for v in at.values()) + H)); out.paste(sheet, (0, 0))
    for n, im in new.items(): out.paste((0, 0, 0, 0), (at[n][0], at[n][1], at[n][0] + im.width, at[n][1] + H)); out.paste(im, (at[n][0], at[n][1] + (H - im.height) // 2))
    f = g['file']; out.save(D + f, **({'optimize': True} if f.endswith('.png') else {'quality': 95, 'method': 6})); g['at'] = at; skinfile.write(D + 'skin.json', s); print(f'{D}{f}: {", ".join(new)} are on it, {out.width} x {out.height}, {os.path.getsize(D + f) // 1024} KB'); sys.exit()
pics, H, wide = dots() if 'dots' in opt else smooth(); mine = 0
for k in list(pics):
    f = os.path.join(opt.get('originals', '-'), k + '.png')
    if os.path.exists(f):
        im = Image.open(f).convert('RGBA'); im = im.crop(im.getchannel('A').point(lambda v: 255 if v > 8 else 0).getbbox()); s = min(1, H / im.height); im = im.resize((max(1, round(im.width * s)), max(1, round(im.height * s))), Image.LANCZOS) if s < 1 else im; pics[k] = im; mine += 1
x = y = 0; at = {}
for k, im in pics.items():
    if x + im.width > wide: x, y = 0, y + H + 2
    at[k] = [x, y, im.width]; x += im.width + 2
sheet = Image.new('RGBA', (wide, y + H)); [sheet.paste(im, (at[k][0], at[k][1] + (H - im.height) // 2)) for k, im in pics.items()]
f = 'signs.png' if 'dots' in opt else 'signs.webp'; sheet.save(D + f, **({'optimize': True} if 'dots' in opt else {'quality': 90, 'method': 6}))
s = skinfile.read(D + 'skin.json'); s['signs'] = {'file': f, 'high': H, 'at': at}; skinfile.write(D + 'skin.json', s); print(f'{D}{f}: {len(pics)} signs, {mine} of them originals, {os.path.getsize(D + f) // 1024} KB. Look at it, then run the test: it shows every set.')
