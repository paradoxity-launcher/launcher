# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Draws a small game of our own, "Lighthouse", and dresses it exactly by the steps in docs/SKINS.md of the kit. It proves that the recipe works,
# and it is free of anyone else's art: tests and public pictures may use it.
#   python tools/skin/make_sample.py LETTERS.ttf        any freely licensed font (brand/fonts has one)
import sys, os, subprocess, wave, shutil, numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageFilter
W = os.path.dirname(os.path.abspath(__file__)).replace('\\', '/'); sys.path.insert(0, W); import skinfile
D, R, FONT = W + '/samples/lighthouse/', W + '/out/lighthouse/', sys.argv[1]
def run(*a): r = subprocess.run([sys.executable, *a], capture_output=True, text=True, encoding='utf8', cwd=W); print((r.stdout + r.stderr).strip()); r.returncode and sys.exit(1)
os.makedirs(R, exist_ok=True); rng = np.random.default_rng(7); NIGHT, LINE, WARM = (9, 16, 28), (96, 130, 168), (255, 206, 138)
if os.path.isdir(D): [os.remove(D + f) for f in os.listdir(D)]; os.rmdir(D)
# ---------- 1. the folder
run('new.py', 'samples/lighthouse', 'Lighthouse')
# ---------- 2. the pictures
def mix(a, b, t): return np.array(a) * (1 - t) + np.array(b) * t
def scene(w=1920, h=1080, x=.735, night=1.0):
    y = np.linspace(0, 1, h)[:, None]; sky = mix((6, 10, 20), (38, 62, 88), np.clip(y / .64, 0, 1) ** 1.7)[:, None].reshape(h, 1, 3); sea = mix((20, 38, 56), (4, 8, 15), np.clip((y - .64) / .36, 0, 1) ** .6).reshape(h, 1, 3); im = np.where((y < .64)[:, :, None], sky, sea).repeat(w, 1) * night
    for _ in range(420): sx, sy = int(rng.random() * w), int(rng.random() ** 1.6 * h * .52); im[sy:sy + 2, sx:sx + 2] += 60 + 110 * rng.random()
    rows = np.arange(int(h * .645), h); waves = np.repeat(rng.random((len(rows), w // 48 + 2)), 48, 1)[:, :w]; im[rows] += ((waves > .86) * 13 * (1 - (rows - rows[0]) / len(rows) * .5)[:, None])[:, :, None]
    base = Image.fromarray(np.clip(im, 0, 255).astype('uint8')).convert('RGB'); lamp = (int(w * x), int(h * .235))
    def glow(shape, blur, colour, power):
        m = Image.new('L', (w // 2, h // 2)); shape(ImageDraw.Draw(m)); m = np.asarray(m.filter(ImageFilter.GaussianBlur(blur / 2)).resize((w, h), Image.BICUBIC)).astype(float)[:, :, None] / 255 * power; return m * np.array(colour)
    a = np.asarray(base).astype(float); q = lambda *p: [(px // 2, py // 2) for px, py in p]; lx, ly = lamp
    a += glow(lambda d: d.polygon(q((lx, ly - 5), (lx, ly + 5), (int(w * .02), int(h * .43)), (int(w * .02), int(h * .20))), fill=255), 26, WARM, .30); a += glow(lambda d: d.polygon(q((lx, ly - 4), (lx, ly + 4), (w, int(h * .17)), (w, int(h * .25))), fill=255), 18, WARM, .34); a += glow(lambda d: d.ellipse((lx // 2 - 46, ly // 2 - 46, lx // 2 + 46, ly // 2 + 46), fill=255), 60, WARM, .85)
    a += glow(lambda d: d.polygon(q((lx - 26, int(h * .70)), (lx + 26, int(h * .70)), (lx + 90, h), (lx - 90, h)), fill=255), 40, WARM, .16)
    im = Image.fromarray(np.clip(a, 0, 255).astype('uint8')); big = im.resize((w * 2, h * 2)); d = ImageDraw.Draw(big); P = lambda *p, f: d.polygon([((lx + px) * 2, (h * py) * 2) for px, py in p], fill=f); dark, mid = (7, 11, 18), (17, 26, 38)
    P((-330, .70), (-210, .655), (-90, .628), (60, .622), (190, .65), (330, .70), (420, .74), (-420, .74), f=dark); P((-34, .285), (34, .285), (58, .635), (-58, .635), f=mid); P((6, .285), (34, .285), (58, .635), (10, .635), f=dark)
    P((-52, .272), (52, .272), (46, .29), (-46, .29), f=dark); P((-26, .205), (26, .205), (26, .272), (-26, .272), f=(255, 232, 190)); P((-34, .205), (34, .205), (0, .165), f=dark); [d.rectangle(((lx + v) * 2 - 2, h * .41, (lx + v) * 2 + 2, h * .544), fill=dark) for v in (-26, 0, 26)]; [P((-8, y0), (8, y0), (8, y0 + .02), (-8, y0 + .02), f=(255, 214, 150)) for y0 in (.37, .47)]
    return big.resize((w, h), Image.LANCZOS)
scene().save(D + 'back.webp', quality=88, method=6); scene(1280, 720, .5).crop((320, 90, 960, 450)).save(D + 'p1.webp', quality=86); scene(1280, 720, .3, 1.5).save(D + 'play.webp', quality=86)
def logo(w=900, h=180):
    im = Image.new('RGBA', (w * 2, h * 2)); d = ImageDraw.Draw(im); f = ImageFont.truetype(FONT, 196); t = 'LIGHTHOUSE'; x = 30; step = (w * 2 - 60 - d.textlength(t[-1], font=f)) / (len(t) - 1)
    for c in t: d.text((x, 30), c, font=f, fill=(255, 240, 214, 255)); x += step
    d.rectangle((30, 300, w * 2 - 30, 307), fill=WARM + (255,)); d.ellipse((w - 26, 278, w + 26, 330), fill=(255, 240, 214, 255)); return im.resize((w, h), Image.LANCZOS)
logo().save(D + 'logo.webp', quality=92)
def frame(n, fill, line, accent, r=0):   # a plate with a thin line and four strong corners: it is cut into nine parts
    k = 4; im = Image.new('RGBA', (n * k, n * k)); d = ImageDraw.Draw(im); m = 5 * k; d.rectangle((m, m, n * k - m, n * k - m), fill=fill, outline=line, width=int(1.6 * k)); e = 15 * k
    for x in (m, n * k - m):
        for y in (m, n * k - m): sx, sy = (1 if x == m else -1), (1 if y == m else -1); d.line([(x, y + sy * e), (x, y), (x + sx * e, y)], fill=accent, width=int(3.4 * k), joint='curve')
    return im.resize((n, n), Image.LANCZOS)
frame(72, (8, 15, 26, 214), LINE + (150,), LINE + (255,)).save(D + 'plate.webp', quality=95); frame(72, (150, 84, 24, 255), (255, 226, 176, 255), (255, 240, 214, 255)).save(D + 'plate_on.webp', quality=95)
def goals():
    k = 2; s = 128 * k; im = Image.new('RGBA', (s * 5, s * 3)); d = ImageDraw.Draw(im)
    for r, (bg, ink) in enumerate((((15, 24, 37, 255), (86, 106, 130, 255)), ((40, 34, 30, 255), WARM + (255,)), ((0, 0, 0, 0), (255, 240, 214, 255)))):
        for c in range(5):
            x, y = c * s, r * s; bg[3] and d.rectangle((x + 4, y + 4, x + s - 5, y + s - 5), fill=bg); q = lambda *p: [(x + a * s, y + b * s) for a, b in p]; L = lambda *p, w=.05: d.line(q(*p), fill=ink, width=int(w * s), joint='curve')
            if c == 0: d.ellipse((*q((.36, .36))[0], *q((.64, .64))[0]), fill=ink); [L((.5 + .22 * np.cos(v), .5 + .22 * np.sin(v)), (.5 + .33 * np.cos(v), .5 + .33 * np.sin(v))) for v in np.arange(8) * np.pi / 4]
            if c == 1: d.polygon(q((.42, .24), (.58, .24), (.64, .78), (.36, .78)), fill=ink); L((.34, .24), (.66, .24))
            if c == 2: d.polygon(q((.22, .60), (.78, .60), (.68, .75), (.32, .75)), fill=ink); d.polygon(q((.47, .22), (.47, .55), (.26, .55)), fill=ink); d.polygon(q((.53, .30), (.53, .55), (.71, .55)), fill=ink)
            if c == 3: [L(*[(v, .38 + .13 * n + .045 * np.sin(v * 21)) for v in np.linspace(.2, .8, 30)]) for n in range(3)]
            if c == 4: d.polygon(q(*[(.5 + (.32 if n % 2 == 0 else .14) * np.sin(n * np.pi / 5), .5 - (.32 if n % 2 == 0 else .14) * np.cos(n * np.pi / 5)) for n in range(10)]), fill=ink)
    return im.resize((640, 384), Image.LANCZOS)
goals().save(D + 'goals.webp', quality=92)
lens = Image.new('RGBA', (400, 400)); d = ImageDraw.Draw(lens); [d.polygon([(200, 200), (200 + 190 * np.cos(v - .16), 200 + 190 * np.sin(v - .16)), (200 + 190 * np.cos(v + .16), 200 + 190 * np.sin(v + .16))], fill=WARM + (210,)) for v in (0, np.pi)]; lens = lens.filter(ImageFilter.GaussianBlur(5)); d = ImageDraw.Draw(lens); d.ellipse((150, 150, 250, 250), fill=(255, 240, 214, 255), outline=NIGHT + (255,), width=8); lens.save(D + 'lens.webp', quality=92)
from fontTools.ttLib import TTFont; from fontTools import subset
f = TTFont(FONT); s = subset.Subsetter(subset.Options(ignore_missing_glyphs=True, drop_tables=['meta', 'DSIG'])); s.populate(unicodes=[*range(32, 0x250), 0x2019, 0x2026, 0x2013]); s.subset(f); f.flavor = 'woff'; f.save(D + 'letters.woff')
# ---------- 3. what the skin says
s = skinfile.read(D + 'skin.json'); on = {'file': 'plate_on.webp', 'cut': 26, 'edge': 26, 'ink': '#ffffff'}; plate = {'file': 'plate.webp', 'cut': 26, 'edge': 26}
s.update({'word': 'challenges', 'colours': {'ink': '#fff0d6', 'dim': '#c2cfdd', 'mark': '#ffce8a', 'floor': '#070c14', 'next': '#ffce8a'}, 'letters': {'text': 'letters.woff', 'size': 21, 'big': 26}, 'home': {'back': 'back.webp', 'logo': 'logo.webp'}, 'button': {'plain': {**plate, 'out': 1}, 'on': {**on, 'out': 1}}, 'row': {'plain': {'fill': '#0a1422d9', 'under': '#6082a866'}, 'on': on}, 'tab': {'on': {'under': '#ffce8a'}}, 'panel': plate, 'cell': {'on': {'outline': '#ffce8a'}}, 'photo': {'line': '#6082a8'},
  'slider': {'track': {'fill': '#6082a866', 'high': 4}, 'fill': {'fill': '#ffce8a'}, 'knob': {'fill': '#fff0d6', 'size': [6, 22]}}, 'popup': {**plate, 'note': '#ffce8a', 'pad': [18, 30]}, 'loading': {'shade': '#05080ed9', 'turn': {'file': 'lens.webp', 'size': 260, 'steps': 24, 'seconds': 3.2}}, 'goals': {'file': 'goals.webp', 'columns': 5, 'rows': 3, 'states': 3}}); skinfile.write(D + 'skin.json', s)
a = skinfile.read(D + 'game.json'); a.update({'order': 1, 'about': 'Keep the light on, night after night. Drawn for this workshop, free to use.', 'developer': 'Paradox', 'year': 2026, 'size': 12582912, 'speed': 60, 'offer': {'version': '1.1', 'size': 3145728, 'news': [['1.1', ['The beam reaches further.', 'A new night, with fog.']], ['1.0.1', ['Small fixes.']]]},
  'disc': {'text': 'Needs your own copy once.', 'size': 52428800, 'small': 31457280}, 'links': [['How to play', 'example.org']], 'mods': [{'name': 'Red beam', 'version': '1.0', 'by': 'somebody else', 'files': 2, 'size': 204800, 'shares': 'Long nights', 'same': 1}, {'name': 'Long nights', 'version': '0.4', 'by': 'somebody else', 'files': 5, 'size': 1048576}],
  'settings': {'Picture': [{'k': 'Resolution', 'v': 'Auto', 'd': 'Higher is sharper and costs the most GPU.', 'o': [['Auto', 'Matches your screen.'], '720p', '1080p'], 'num': {}, 'cost': {'Auto': [2, 0, 2], '720p': [1, 0, 1], '1080p': [3, 0, 3]}}, {'k': 'Waves', 'v': 'High', 'd': 'How finely the sea is drawn.', 'o': ['Low', 'High'], 'live': True}], 'Game': [{'k': 'Fog', 'v': True, 'd': 'Some nights the fog comes in.', 'live': True}, {'k': 'Game speed', 'v': 'Normal speed', 'd': 'Normal, or as fast as your phone can.', 'o': ['Normal speed', 'As fast as it runs']}]},
  'played': '2 h 05 m', 'players': 4, 'playing': 'play.webp', 'pictures': [['p1.webp', 'First night']], 'first': 'first_light', 'goals': [['first_light', 'First light', 'Light the lamp for the first time.', 10], ['keeper', 'Keeper', 'Climb to the top without a stop.', 20], ['harbour', 'Safe harbour', 'Bring 12 boats home.', 30, 12], ['storm', 'Through the storm', 'Keep the light on for a whole storm.', 40], ['all_nights', 'Every night', 'Finish all nights.', 100]]}); skinfile.write(D + 'game.json', a)
# ---------- 4. the signs of all controllers
run('make_signs.py', 'samples/lighthouse', '--font', FONT, '--fill', '#0c1726', '--line', '#8fb0d2', '--yesfill', '#96541c', '--ink', '#fff0d6', '--size', '.9')
run('make_clouds.py', 'samples/lighthouse', '--rings', '3.2 #8fb0d2', '--yes', '#96541c', '--no', '#0c1726', '--call', '#8a2a20', '--ink', '#fff0d6')
# ---------- 5. the sounds: struck glass and wood, with silence before them as in many games
T = lambda s: np.arange(int(s * 48000)) / 48000
def struck(parts, s, noise=0): t = T(s); a = sum(v * np.sin(2 * np.pi * f * t) * np.exp(-t / d) for f, v, d in parts) + noise * rng.standard_normal(len(t)) * np.exp(-t / .004); return a * np.minimum(1, t / .0008)
def wav(n, a, quiet=.05): a = np.concatenate([np.zeros(int(quiet * 48000)), a]); a = a / abs(a).max() * .5; w = wave.open(R + n + '.wav', 'wb'); w.setnchannels(1); w.setsampwidth(2); w.setframerate(48000); w.writeframes((a * 32767).astype('<i2').tobytes()); w.close(); return n + '=' + R + n + '.wav'
three = lambda f, d: struck([(f, 1, d), (f * 2.76, .4, d * .5), (f * 5.4, .2, d * .25)], d * 5, .15); later = lambda a, b, s: np.concatenate([a, np.zeros(int(s * 48000) + len(b))])[:int(s * 48000) + len(b)] + np.concatenate([np.zeros(int(s * 48000)), b])
t = T(26); pad = sum(np.sin(2 * np.pi * f * t + n) * np.clip(np.minimum((t - n0) / 2.5, (n0 + 8 - t) / 3), 0, 1) * .1 for n0, chord in ((0, (110, 164.8, 220, 261.6)), (6, (98, 146.8, 196, 246.9)), (12, (87.3, 130.8, 220, 261.6)), (18, (82.4, 123.5, 196, 246.9))) for n, f in enumerate(chord))
run('make_sounds.py', 'samples/lighthouse', wav('move', struck([(1250, 1, .012), (2900, .4, .006)], .06, .3)), wav('ok', later(three(660, .09), three(990, .12), .055)), wav('back', later(three(880, .07), three(587, .1), .055)), wav('tab', struck([(900, 1, .02), (1800, .4, .012)], .12, .8)), wav('no', struck([(180, 1, .05), (270, .5, .03)], .2, .2)), wav('start', later(three(440, .2), three(660, .3), .12)), wav('popup', later(later(three(784, .18), three(988, .2), .1), three(1318, .34), .2)), wav('music', pad, 0))
# ---------- 6. the buttons on the screen, made for this game: dark glass and a thin line, and the light of the lamp under the finger
def button(n, icon, held=False, full=1):
    k, m = 6, 8; s = (n + 2 * m) * k; im = Image.new('RGBA', (s, s)); r = n / 2 * k * full; box = (s / 2 - r, s / 2 - r, s / 2 + r, s / 2 + r)
    if held: g = Image.new('L', (s, s)); ImageDraw.Draw(g).ellipse(box, fill=255); g = g.filter(ImageFilter.GaussianBlur(5 * k)); im = Image.merge('RGBA', [Image.new('L', (s, s), v) for v in WARM] + [g])
    p = Image.new('RGBA', (s, s)); d = ImageDraw.Draw(p); d.ellipse(box, fill=(150, 84, 24, 255) if held else NIGHT + (205,), outline=(255, 226, 176, 255) if held else LINE + (255,), width=int(1.8 * k)); ink = (255, 255, 255, 255) if held else (255, 240, 214, 255); at = lambda q: [(m * k + x * n * k, m * k + y * n * k) for x, y in q]
    for kind, *q in icon: d.line(at(q), fill=ink, width=int(.055 * n * k), joint='curve') if kind == 'line' else d.polygon(at(q), fill=ink) if kind == 'area' else d.ellipse((*at(q)[0], *at(q)[1]), fill=ink)
    im.alpha_composite(p); return im.resize((s // 2, s // 2), Image.LANCZOS)
way = lambda a: [('line', *[(.5 + .2 * (x * np.cos(a) - y * np.sin(a)), .5 + .2 * (x * np.sin(a) + y * np.cos(a))) for x, y in ((-.4, -.8), (.45, 0), (-.4, .8))])]; bow = lambda r: ('line', *[(.52 + r * np.cos(v), .5 + r * np.sin(v)) for v in np.linspace(-.8, .8, 12)])
ICON = {'disc_lamp': (88, [('dot', (.38, .38), (.62, .62))] + [('line', (.5 + .19 * np.cos(v), .5 + .19 * np.sin(v)), (.5 + .29 * np.cos(v), .5 + .29 * np.sin(v))) for v in np.arange(8) * np.pi / 4]), 'disc_climb': (60, [('line', (.39, .24), (.39, .76)), ('line', (.61, .24), (.61, .76)), *[('line', (.39, y), (.61, y)) for y in (.36, .5, .64)]]),
  'disc_horn': (60, [('area', (.26, .42), (.38, .42), (.5, .3), (.5, .7), (.38, .58), (.26, .58)), bow(.14), bow(.24)]), 'disc_pause': (48, [('area', (.36, .3), (.45, .3), (.45, .7), (.36, .7)), ('area', (.55, .3), (.64, .3), (.64, .7), (.55, .7))]), 'disc_yes': (64, [('line', (.3, .52), (.45, .66), (.71, .35))]), 'disc_back': (64, [('line', (.71, .5), (.3, .5)), ('line', (.46, .34), (.3, .5), (.46, .66))]),
  'pad_right': (48, way(0)), 'pad_down': (48, way(np.pi / 2)), 'pad_left': (48, way(np.pi)), 'pad_up': (48, way(-np.pi / 2)), 'stick_base': (136, [q for a in np.arange(4) * np.pi / 2 for q in [('line', (.5 + .4 * np.cos(a), .5 + .4 * np.sin(a)), (.5 + .44 * np.cos(a), .5 + .44 * np.sin(a)))]]), 'stick_knob': (56, [])}
B = lambda pic, label, x, y, bits, **more: {'x': x, 'y': y, 'w': ICON[pic][0], 'h': ICON[pic][0], 'bits': bits, 'picture': pic, 'label': label, **more}; menu = B('disc_pause', 'Pause', 793, 12, 0, guide=True); play = {'controls': [menu, B('disc_lamp', 'Lamp', 741, 368, 4096), B('disc_climb', 'Climb', 653, 396, 16384), B('disc_horn', 'Horn', 769, 292, 32768)], 'stick': {'x': 28, 'y': 320, 'w': 136, 'h': 136, 'knob': 56}}
row = lambda pic, title, text, pad: {'picture': pic, 'title': title, 'text': text, 'pad_text': pad}
import make_touch; make_touch.pack(D, {'play': play, 'menu': {'controls': [menu, B('disc_yes', 'Yes', 765, 392, 4096), B('disc_back', 'Back', 685, 392, 8192), B('pad_left', '<', 20, 356, 4), B('pad_up', '^', 76, 300, 1), B('pad_right', '>', 132, 356, 8), B('pad_down', 'v', 76, 412, 2)]},
  'prompt': {**play, 'cue': {'x': 260, 'y': 424, 'w': 333, 'h': 40, 'text': 'Sound the horn', 'pad_text': 'Horn: the top button'}}, 'guide': {'controls': [], 'page': {'title': 'Controls', 'tab': -1, 'focus': -1, 'tabs': [{'label': 'Touch', 'bits': 4}, {'label': 'Controller', 'bits': 8}], 'done': {'label': 'Done', 'bits': 4096, 'picture': 'disc_yes'}, 'sections': [{'title': 'In the tower', 'rows': [
    row('stick_base', 'Walk', 'Drag the stick. Lift your thumb to stop.', 'Use the left stick.'), row('disc_lamp', 'Lamp', 'Tap it to light the lamp. Hold it to turn the beam.', 'Press {BOTTOM}. Hold it to turn the beam.'), row('disc_climb', 'Climb', 'Tap it beside a ladder.', 'Press {LEFT} beside a ladder.'), row('disc_horn', 'Horn', 'Tap it when a boat is close.', 'Press {TOP} when a boat is close.')]}], 'footer': 'Settings, Controls moves the touch buttons.'}}},
  {n + h: button(*ICON[n], held=bool(h)) for n in ICON for h in ('', '_held')})
# ---------- 7. is it right?
run('check.py', 'samples/lighthouse')
