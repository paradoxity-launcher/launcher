# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Looks at a game's folder and says what is wrong with it, in words. The launcher will ask the same questions.
#   python tools/skin/check.py FOLDER
import sys, json, os, re, subprocess
sys.stdout.reconfigure(encoding='utf8')
from PIL import Image
PARTS = {'format', 'word', 'pixel', 'colours', 'letters', 'home', 'pages', 'button', 'square', 'row', 'tab', 'panel', 'cell', 'photo', 'slider', 'popup', 'loading', 'goals', 'sounds', 'signs', 'counter', 'partial'}
PIECE = {'file', 'cut', 'edge', 'size', 'fill', 'across', 'line', 'outline', 'corner', 'under', 'out', 'ink', 'note', 'pad', 'dot', 'inside'}
FIELDS = {'colours': {'ink', 'dim', 'mark', 'floor', 'next'}, 'letters': {'text', 'title', 'size', 'big', 'line', 'shadow', 'glow', 'down'}, 'home': {'back', 'keep', 'shade', 'figure', 'logo', 'logo_in_back', 'music'}, 'pages': {'achievements', 'settings', 'shade', 'blur', 'line'},
          'button': {'plain', 'on', 'align'}, 'square': {'plain', 'on'}, 'row': {'plain', 'on'}, 'tab': {'plain', 'on'}, 'cell': {'plain', 'on'}, 'panel': PIECE, 'photo': PIECE | {'hole', 'shape', 'columns', 'words'}, 'slider': {'track', 'fill', 'knob'}, 'popup': PIECE | {'at', 'high', 'wide', 'gap', 'picture'},
          'loading': {'back', 'shade', 'strip', 'turn', 'bar', 'flash'}, 'goals': {'file', 'columns', 'rows', 'states', 'room', 'full'}, 'sounds': {'move', 'ok', 'back', 'tab', 'no', 'start', 'popup', 'popup_gone'}, 'signs': {'file', 'high', 'at'}}
DEEP = {'home.figure': {'file', 'at'}, 'photo.words': {'at', 'fill', 'ink'}, 'loading.strip': {'file', 'pictures', 'seconds', 'size'}, 'loading.turn': {'file', 'size', 'steps', 'seconds'}}
# game.json: what the launcher knows about a game. In the app it comes from port.json and from playing
GAME = {'order', 'name', 'short', 'about', 'developer', 'year', 'version', 'size', 'speed', 'offer', 'disc', 'links', 'mods', 'played', 'players', 'cover', 'playing', 'pictures', 'goals', 'first', 'not_next', 'hidden', 'versions', 'settings'}
GAME_DEEP = {'offer': {'version', 'size', 'news'}, 'disc': {'text', 'size', 'small'}}; TABS = ['Picture', 'Controls', 'Sound', 'Game', 'Advanced']; LINE = {'k', 'v', 'd', 'o', 't', 'num', 'cost', 'sets', 'live', 'head'}
# touch.json: the buttons on the screen, made for this game. The names are those of the launcher (touch_skin in port.json, set_touch_layout)
SCREEN = {'controls': {'x', 'y', 'w', 'h', 'bits', 'picture', 'label', 'guide'}, 'stick': {'x', 'y', 'w', 'h', 'knob'}, 'aim': {'x', 'y', 'w', 'h', 'knob'}, 'cue': {'x', 'y', 'w', 'h', 'text', 'pad_text'}, 'pointer': {'aspect', 'scale'}, 'page': {'title', 'tabs', 'tab', 'done', 'sections', 'footer', 'focus'}}
MORE = ['UP', 'DOWN', 'LEFT', 'RIGHT', 'CROSS', 'START_SHAPE', 'SELECT_SHAPE']   # for games that write buttons into their own texts, and handhelds with a triangle and a square
CLOUDS = [f'cloud_{m}' for m in ('NOTHING', 'HERE', 'SAVED', 'MOVING', 'WAITS', 'ASKS')]
PLACES = ['BOTTOM', 'RIGHT', 'LEFT', 'TOP', 'L1', 'R1', 'L2', 'R2', 'SELECT', 'START', 'L3', 'R3']; NEED = [f'{s}_{p}' for s in 'xpn' for p in PLACES] + ['SIDE', 'UPDOWN'] + ['k_' + k for k in ('Enter', 'Back', 'G', 'E', 'Q', 'X', 'SIDE')]
PICTURE, SOUND, LETTERS = ('.webp', '.png', '.jpg'), ('.wav', '.mp3', '.ogg'), ('.woff', '.woff2', '.ttf', '.otf'); FILE = re.compile(r'^[\w-]+\.(webp|png|jpg|wav|mp3|ogg|woff2?|ttf|otf)$')
def files(o):
    """every file name that is mentioned anywhere"""
    if isinstance(o, dict): return set().union(*[files(v) for v in o.values()], set())
    if isinstance(o, list): return set().union(*[files(v) for v in o], set())
    return {o} if isinstance(o, str) and re.search(r'\.(webp|png|jpe?g|wav|mp3|ogg|woff2?|ttf|otf)$', o) else set()
def touch(d):
    """touch.json, the buttons this game brings for playing without a controller"""
    return json.load(open(d + 'touch.json', encoding='utf8')) if os.path.exists(d + 'touch.json') else None
def about(a):
    """game.json: fields that do not exist, lines that say too little, goals that are not there"""
    bad = [f'game.json has no field "{k}"' for k in sorted(a.keys() - GAME)] + [f'"{k}" has no field "{f}"' for k, ok in GAME_DEEP.items() for f in sorted(a.get(k, {}).keys() - ok)]
    if not a.get('name'): bad.append('game.json: the name is missing')
    for tab, rows in a.get('settings', {}).items():
        if tab not in TABS: bad.append(f'settings: no page "{tab}", only {", ".join(TABS)}')
        for r in rows:
            bad += [f'settings, {tab}: a line has no field "{f}"' for f in sorted(r.keys() - LINE)]
            if r.get('head') == tab: bad.append(f'settings, {tab}: a group must not be called like its page, use "Details"')
            if 'head' not in r and not {'k', 'v', 'd'} <= r.keys(): bad.append(f'settings, {tab}: every line needs k, v and d: {json.dumps(r, ensure_ascii=False)[:60]}')
    goals = {g[0] for g in a.get('goals', [])}; return bad + [f'"{n}" is not one of its goals' for n in [a.get('first')] + a.get('not_next', []) + a.get('hidden', []) if n and n not in goals]
def buttons(d, t):
    """touch.json: is every picture there and inside its sheet, is every button on the screen, is there one for the menu"""
    bad, hint, small, flat = [], [], {}, set(); W, H = (t.get('size') or [0, 0])[:2]; s = t.get('skin', {}); pics = s.get('pictures', {}); say = lambda x: bad.append('touch.json: ' + x)
    if not W or not H: say('"size" is missing, the screen in dp for which the places are meant')
    if not s.get('scale'): say('"skin.scale" is missing, how many dots of the sheet are one dp')
    try: w, h = Image.open(d + s['file']).size
    except Exception: say('the sheet with its pictures is not there'); w = h = 0
    if max(w, h) > 4096: say(f'the sheet is {w} x {h}, at most 4096 are allowed')
    if w: [say(f'picture "{n}" lies outside the sheet') for n, (x, y, a, b) in pics.items() if x < 0 or y < 0 or a < 1 or b < 1 or x + a > w or y + b > h]
    if 'play' not in t.get('screens', {}): say('no screen "play": what is there while you play')
    for n, q in t.get('screens', {}).items():
        for k in q.keys() - SCREEN.keys(): say(f'{n} has no field "{k}"')
        for k, ok in SCREEN.items():
            for c in (q.get(k) or []) if k == 'controls' else [q[k]] if q.get(k) else []:
                name = c.get('label') or c.get('picture') or k; [say(f'{n}, {name}: no field "{f}"') for f in c.keys() - ok]
                if 'w' in ok and not (c.get('w', 0) > 0 and c.get('h', c.get('w', 0)) > 0 and c.get('x', -1) >= 0 and c.get('y', -1) >= 0 and c['x'] + c['w'] <= W and c['y'] + c.get('h', c['w']) <= H): say(f'{n}, {name}: not on the screen')
                if k == 'controls':
                    if not c.get('label'): say(f'{n}: a button without a label, nobody could say what it is')
                    if c.get('picture') and c['picture'] not in pics: say(f'{n}, {name}: picture "{c["picture"]}" is not there')
                    if c.get('picture') and c['picture'] + '_held' not in pics and not c.get('guide'): flat.add(name)
                    if min(c.get('w', 0), c.get('h', 0)) < 48: small[name] = min(c['w'], c['h'])
        if (q.get('stick') or q.get('aim')) and not {'stick_base', 'stick_knob'} <= pics.keys(): say(f'{n} has a stick, but "stick_base" and "stick_knob" are not both there')
    if not any(c.get('guide') for c in t.get('screens', {}).get('play', {}).get('controls', [])): hint.append('touch.json: no button opens the menu ("guide": true), so the handle at the edge stays')
    if flat: hint.append(f'touch.json: no pressed picture ("..._held") for {", ".join(sorted(flat))}')
    if small: hint.append(f'touch.json: smaller than the 48 dp a finger needs: {", ".join(f"{n} {v:g}" for n, v in sorted(small.items()))}')
    return bad, hint
def seconds(f): return float(subprocess.run(['ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', f], capture_output=True, text=True).stdout or 0)
def look(d):
    """two lists: mistakes that must be mended, and hints"""
    d = d.rstrip('/\\') + '/'; bad, hint = [], []; both = []
    for n in ('skin.json', 'game.json'):
        # A partial look lies in the game's own pack, where port.json says all of that.
        if n == 'game.json' and both and both[0].get('partial') and not os.path.exists(d + n): both.append(None); continue
        try: both.append(json.load(open(d + n, encoding='utf8')))
        except FileNotFoundError: bad.append(f'{n} is missing')
        except ValueError as e: bad.append(f'{n} can not be read: {e}')
    if bad: return bad, hint
    s, a = both; bad += about(a) if a else []; t = None
    try: t = touch(d)
    except ValueError as e: bad.append(f'touch.json can not be read: {e}')
    if t: b, q = buttons(d, t); bad += b; hint += q
    elif a: hint.append('no "touch.json": it has no buttons on the screen. Every game needs its own set before players get it, the launcher has none')
    id = os.path.basename(d.rstrip('/'))
    if not re.fullmatch(r'[a-z][a-z0-9]{1,15}', id) or id == 'px': bad.append('the folder name must be 2 to 16 small letters or digits, and not px')
    for k in s.keys() - PARTS: bad.append(f'"{k}" is not a part of a skin')
    for k, ok in FIELDS.items():
        if not isinstance(s.get(k, {}), dict): bad.append(f'"{k}" must be {{ }}'); continue
        for f in s.get(k, {}).keys() - ok: bad.append(f'"{k}" has no field "{f}"')
        for n in ('plain', 'on', 'track', 'fill', 'knob', 'bar'):
            p = s.get(k, {}).get(n)
            if isinstance(p, dict):
                for f in p.keys() - PIECE - {'high'}: bad.append(f'"{k}.{n}" has no field "{f}"')
                if p.get('cut') and not s.get('pixel') and 'edge' not in p: bad.append(f'"{k}.{n}" has cut but no edge')
    for k, ok in DEEP.items():
        p = s.get(k.split('.')[0], {}); p = p.get(k.split('.')[1], {}) if isinstance(p, dict) else {}
        for f in (p.keys() if isinstance(p, dict) else set()) - ok: bad.append(f'"{k}" has no field "{f}"')
    if s.get('word', 'achievements') not in ('achievements', 'trophies', 'advancements', 'challenges'): bad.append('word must be achievements, trophies, advancements or challenges')
    if s.get('counter', 'left') not in ('left', 'right'): bad.append('counter must be left or right. Without it the FPS counter stands in the middle of the top edge')
    sizes, names = {}, {}
    for f in sorted(files(s) | files(a) | files(t)):
        if t and f == t.get('skin', {}).get('file') and FILE.match(f): continue   # looked at in buttons()
        if not FILE.match(f): bad.append(f'"{f}": only letters, digits, _ and - in file names, no folders'); continue
        if not os.path.exists(d + f): bad.append(f'"{f}" is named but not there'); continue
        k = os.path.splitext(f)[0], f.endswith(PICTURE), f.endswith(SOUND)   # a picture and a sound may share a name, two pictures may not
        if k in names: bad.append(f'"{f}" and "{names[k]}" have the same name before the dot')
        names[k] = f
        try:
            if f.endswith(PICTURE):
                sizes[f] = Image.open(d + f).size
                if max(sizes[f]) > 2048 and f != s.get('loading', {}).get('strip', {}).get('file'): bad.append(f'"{f}" is {sizes[f][0]} x {sizes[f][1]}, at most 2048 are allowed')
            if f.endswith(SOUND):
                n, most = seconds(d + f), 180 if f == s.get('home', {}).get('music') else 5
                if n > most: bad.append(f'"{f}" is {n:.1f} s long, at most {most} are allowed')
        except Exception as e: bad.append(f'"{f}" can not be read: {e}')
    mine = [f for f in files(s) if os.path.exists(d + f)]; size = sum(os.path.getsize(d + f) for f in mine)
    if len(mine) > 64 or size > 16e6: bad.append(f'{len(mine)} files and {size / 1e6:.1f} MB, at most 64 and 16 are allowed')
    def cuts(o, way=''):
        if not isinstance(o, dict): return
        if o.get('cut') and o.get('file') in sizes:
            c = o['cut'] if isinstance(o['cut'], list) else [o['cut']] * 4; w, h = sizes[o['file']]
            if len(c) != 4 or c[1] + c[3] >= w or c[0] + c[2] >= h: bad.append(f'"{way}": cut {o["cut"]} leaves nothing in the middle of {w} x {h}')
        for k, v in o.items(): cuts(v, (way + '.' + k).strip('.'))
    cuts(s); sg = s.get('signs')
    if sg:
        lack = [n for n in NEED if n not in sg['at']]
        if lack: bad.append(f'signs: {len(lack)} of {len(NEED)} are missing ({", ".join(lack[:8])}{" ..." if len(lack) > 8 else ""}). A set is whole or not there at all')
        more = [n for n in MORE if n not in sg['at']]
        if more: hint.append(f'signs: no {", ".join(more)}: a game that writes the buttons into its own texts gets those of the house then. make_signs.py makes them, with --add DIR onto the sheet that is there')
        clouds = [n for n in CLOUDS if n not in sg['at']]
        if clouds: hint.append(f'signs: no {", ".join(clouds)}: the plain cloud of the house stands there. make_clouds.py makes them out of what the signs are made of')
        w, h = sizes.get(sg['file'], (1e9, 1e9)); [bad.append(f'signs: {n} lies outside the sheet') for n, (x, y, b) in sg['at'].items() if x + b > w or y + sg['high'] > h]
    g = s.get('goals'); n = len((a or {}).get('goals', []))
    if g and g['columns'] * g['rows'] // g.get('states', 1) < n: bad.append(f'goals: room for {g["columns"] * g["rows"] // g.get("states", 1)} pictures, but there are {n} goals')
    for k, why in (('home', 'the house background'), ('letters', 'the house letters'), ('button', 'the house buttons'), ('row', 'the house lines'), ('panel', 'the house panels'), ('sounds', 'the voice of the launcher'), ('signs', 'the house signs')):
        if k not in s: hint.append(f'no "{k}": {why} will be used')
    for k in ('back', 'logo', 'music'):
        if s.get('home') and k not in s['home']: hint.append(f'home has no "{k}"')
    if s.get('sounds'): [hint.append(f'no sound for "{k}": it stays silent') for k in ('move', 'ok', 'back', 'tab', 'start', 'popup') if k not in s['sounds']]
    # letters the launcher needs
    try:
        from fontTools.ttLib import TTFont
        for f in {s.get('letters', {}).get('text'), s.get('letters', {}).get('title')} - {None}:
            have = TTFont(d + f).getBestCmap(); no = [c for c in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789.,:;!?'’%/@+-_()&" + 'äöüßéèñç' if ord(c) not in have]
            if no: hint.append(f'"{f}" lacks {"".join(no)}: words with these letters are drawn in the house letters')
    except Exception as e: hint.append(f'letters not looked at: {e}')
    return bad, hint
def whole(d):
    """The files a look consists of, or the reasons why it is none."""
    bad, hints = look(d)
    for t in hints: print('  hint   ' + t)
    if bad: sys.exit('\n'.join('  WRONG  ' + t for t in bad) + '\nNothing was copied.')
    names = sorted({'skin.json'} | files(json.load(open(d + 'skin.json', encoding='utf8'))))
    size = sum(os.path.getsize(d + n) for n in names)
    if len(names) > 64 or size > 16 << 20: sys.exit(f'{len(names)} files with {size / 2**20:.1f} MB. At most 64 files and 16 MB are allowed.')
    return names

if __name__ == '__main__':
    code = 0
    for d in sys.argv[1:]:
        bad, hint = look(d); code |= bool(bad); print(f'{os.path.basename(d.rstrip("/"))}: ' + (f'{len(bad)} mistakes' if bad else 'fine')); [print('  WRONG  ' + t) for t in bad]; [print('  hint   ' + t) for t in hint]
    sys.exit(code)
