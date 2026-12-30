# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Starts the folder of a new game. It works at once, in the house look; every part you add replaces a piece of that.
#   python tools/skin/new.py FOLDER "Name of the game"
# The last part of FOLDER is the ID of the game. Never inside this project: official pictures don't belong here (docs/SKINS.md section 9 of the kit).
import sys, os, re
sys.stdout.reconfigure(encoding='utf8'); W = os.path.dirname(os.path.abspath(__file__)).replace('\\', '/'); sys.path.insert(0, W); import skinfile
if len(sys.argv) != 3: sys.exit('python tools/skin/new.py FOLDER "Name of the game"')
d, name = os.path.abspath(sys.argv[1]).replace('\\', '/') + '/', sys.argv[2]; id = d.split('/')[-2]; project = os.path.dirname(os.path.dirname(W)) + '/'
if not re.fullmatch(r'[a-z][a-z0-9]{1,15}', id) or id == 'px': sys.exit('ID: 2 to 16 small letters or digits, a letter first, and not px')
if d.lower().startswith(project.lower()) and not d.lower().startswith((W + '/samples/').lower()): sys.exit('This folder is inside the project. Choose one outside, official pictures must never get in here')
if os.path.exists(d): sys.exit(f'{d} is already there')
os.makedirs(d); skinfile.write(d + 'skin.json', {'format': 1, 'word': 'achievements', 'colours': {'ink': '#f3f4f6', 'dim': '#b3b7c0', 'mark': '#ffffff', 'floor': '#060709'}})
skinfile.write(d + 'game.json', {'order': 50, 'name': name, 'short': id, 'version': '1.0', 'size': 10485760, 'goals': []})
print(f'{d} is there. Next: docs/SKINS.md of the kit, "The steps". What is wrong with it: python tools/skin/check.py {d}')
