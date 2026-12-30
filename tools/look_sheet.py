# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Puts several pictures of `build_apk.ps1 -Look` on one sheet, so that one look shows them all.
#   python tools/look_sheet.py OUT.png COLUMNS WIDTH NAME NAME ...      names without .png, * works: "parts_4x3_*"
import sys, os, glob
from PIL import Image
LOOK = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'android-app', 'app', 'build', 'look')
if len(sys.argv) < 5: sys.exit('python tools/look_sheet.py OUT.png COLUMNS WIDTH NAME NAME ...')
out, columns, wide = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
files = [f for n in sys.argv[4:] for f in sorted(glob.glob(os.path.join(LOOK, n + '.png')))]
if not files: sys.exit('no such picture in ' + LOOK)
pictures = [Image.open(f).convert('RGB') for f in files]; pictures = [p.resize((wide, round(p.height * wide / p.width)), Image.LANCZOS) for p in pictures]
rows = [pictures[i:i + columns] for i in range(0, len(pictures), columns)]
sheet = Image.new('RGB', (columns * (wide + 6), sum(max(p.height for p in r) + 6 for r in rows)), (200, 30, 120)); y = 0
for r in rows:
    for k, p in enumerate(r): sheet.paste(p, (k * (wide + 6), y))
    y += max(p.height for p in r) + 6
sheet.save(out); print(f'{len(pictures)} pictures, {sheet.size[0]} x {sheet.size[1]}: {os.path.abspath(out)}')
