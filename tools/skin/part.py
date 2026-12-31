# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Makes a partial look out of a whole one: its colours and its button signs, and nothing that belongs to somebody else.
#   python tools/skin/part.py FOLDER OUT [signs.png]       another sheet with the same places, when the letters of the first one are the game's own
# The port brings it (docs/SKINS.md of the kit): the folder goes into the pack, and port.json says "skin": "its name".
import json, os, shutil, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding='utf8')

if len(sys.argv) not in (3, 4): sys.exit(__doc__ or open(__file__, encoding='utf8').read().split('import')[0])
d, out = sys.argv[1].rstrip('/\\'), sys.argv[2].rstrip('/\\')
s = json.load(open(os.path.join(d, 'skin.json'), encoding='utf8'))
new = {'format': s['format'], 'partial': True} | {k: s[k] for k in ('word', 'pixel', 'colours', 'counter', 'signs') if k in s}
if 'signs' not in new: sys.exit('it has no signs')
sheet = sys.argv[3] if len(sys.argv) == 4 else os.path.join(d, new['signs']['file'])
new['signs'] = dict(new['signs'], file='signs' + os.path.splitext(sheet)[1])
os.makedirs(out, exist_ok=True)
for n in os.listdir(out): os.remove(os.path.join(out, n))
shutil.copyfile(sheet, os.path.join(out, new['signs']['file']))
open(os.path.join(out, 'skin.json'), 'w', encoding='utf8', newline='\n').write(json.dumps(new, ensure_ascii=False, separators=(',', ':')) + '\n')
print(f'{out}: {sum(os.path.getsize(os.path.join(out, n)) for n in os.listdir(out)):,} bytes, {len(new["signs"]["at"])} signs')
