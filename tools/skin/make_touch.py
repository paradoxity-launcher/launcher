# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Packs the touch buttons of a game, made for this game, into one sheet and writes touch.webp and touch.json.
#   python tools/skin/make_touch.py FOLDER SCREENS.json PICTURES [--scale 3] [--margin 8] [--size 853x480]
# SCREENS.json   what each screen of the game needs, word for word what the game sends to the launcher later (set_touch_layout in the SDK):
#                {"play": {"controls": [{"x": 709, "y": 372, "w": 88, "h": 88, "bits": 4096, "picture": "disc_lamp", "label": "Lamp"}, ...], "stick": {...}}, "menu": {...}}
#                "play" has to be there. Places are in dp on a screen of --size and keep their distance to the edges they are close to. One button has "guide": true: it opens the menu.
# PICTURES       a folder with one .png for every name used there, and NAME_held.png for the pressed one. Each is (its box + 2 x margin) x scale dots big:
#                the margin is room for an outline and a glow. A stick needs stick_base and stick_knob.
import sys, json, os, glob
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__))); import skinfile, check
def pack(d, screens, pictures, scale=3, margin=8, size=(853, 480), wide=1024):
    """pictures: {name: image}. Takes the ones the screens name, with their pressed twins, highest first"""
    def named(o): return set().union(*[named(v) for v in o.values()], {o['picture']} if o.get('picture') else set()) if isinstance(o, dict) else set().union(*[named(v) for v in o], set()) if isinstance(o, list) else set()
    pressed = named([[s.get('controls', []), (s.get('page') or {}).get('done')] for s in screens.values()]) | ({'stick_base', 'stick_knob'} if any(s.get('stick') or s.get('aim') for s in screens.values()) else set())
    names = [n for n in pictures if n in pressed | named(screens) or n.endswith('_held') and n[:-5] in pressed]; x = y = row = 0; at = {}
    for n in sorted(names, key=lambda n: -pictures[n].height):
        w, h = pictures[n].size
        if x + w > wide: x, y, row = 0, y + row + 2, 0
        at[n] = [x, y, w, h]; x += w + 2; row = max(row, h)
    sheet = Image.new('RGBA', (wide, y + row)); [sheet.paste(pictures[n], tuple(at[n][:2])) for n in names]; d = d.rstrip('/\\') + '/'
    sheet.save(d + 'touch.webp', quality=88, alpha_quality=95, method=6); t = {'size': list(size), 'skin': {'file': 'touch.webp', 'scale': scale, 'margin': margin, 'pictures': {n: at[n] for n in names}}, 'screens': screens}; skinfile.write(d + 'touch.json', t)
    print(f'{len(names)} pictures, {sheet.width} x {sheet.height}, {os.path.getsize(d + "touch.webp") // 1024} KB'); bad, hint = check.buttons(d, t); [print('  WRONG  ' + b) for b in bad]; [print('  hint   ' + h) for h in hint]; return not bad
if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf8'); a = sys.argv[1:]; opt = lambda n, d: a.pop(a.index(n) + 1) if n in a else d; scale, margin, size = float(opt('--scale', 3)), float(opt('--margin', 8)), opt('--size', '853x480'); a = [x for x in a if not x.startswith('--')]
    if len(a) != 3: sys.exit('\n'.join(l[2:] for l in open(os.path.abspath(__file__), encoding='utf8') .read().split('\n') if l.startswith('# ')))
    whole = lambda v: int(v) if v == int(v) else v
    sys.exit(0 if pack(a[0], json.load(open(a[1], encoding='utf8')), {os.path.basename(f)[:-4]: Image.open(f).convert('RGBA') for f in sorted(glob.glob(a[2].rstrip('/\\') + '/*.png'))}, whole(scale), whole(margin), [int(v) for v in size.split('x')]) else 1)
