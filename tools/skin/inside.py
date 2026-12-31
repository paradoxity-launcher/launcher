# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Puts the look of a game into the app itself, so that it is dressed from the first start on, whatever the game's pack brings.
#   python tools/skin/inside.py FOLDER "Title of the game" GAME [GAME ...]     GAME: ids or groups from port.json. The first one names it
#   python tools/skin/inside.py --out GAME                                     takes it out again
#   python tools/skin/inside.py --check                                        says whether a look in the app was changed by hand. The build asks it
# They go to android-app/app/src/looksPrivate, which Git leaves out: they have official pictures, letters, sounds and music in them.
# An app with them is for your own devices. Publishing one is a decision of its own (docs/SKINS.md of the kit). Without them: build_apk.ps1 -WithoutLooks
import hashlib, json, os, re, shutil, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding='utf8')
import check

root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
home = os.path.join(root, 'android-app', 'app', 'src', 'looksPrivate', 'assets', 'looks')
index = os.path.join(home, 'index.json')

def number(d, names):
    """The number of a look comes from everything in it. A device that has this number already copies nothing again."""
    seen = hashlib.sha256()
    for n in names: seen.update(n.encode() + b'\0' + hashlib.sha256(open(os.path.join(d, n), 'rb').read()).digest())
    return seen.hexdigest()[:16]

def main(a):
    if a == ['--check']:
        looks = json.load(open(index, encoding='utf8'))['looks'] if os.path.isfile(index) else []
        old = [l['title'] for l in looks if set(l['files']) != set(os.listdir(os.path.join(home, l['name']))) or number(os.path.join(home, l['name']), l['files']) != l['build']]
        if old: sys.exit(f'Changed by hand inside the app: {", ".join(old)}. Devices that wear it already would never see that. Change the look in its own folder and put it in again with this tool.')
        return print(f'{len(looks)} looks in the app, each with the number of what is in it.')
    if len(a) < 2 or (a[0] != '--out' and len(a) < 3): sys.exit('python tools/skin/inside.py FOLDER "Title" GAME [GAME ...]   or   --out GAME')
    looks = json.load(open(index, encoding='utf8'))['looks'] if os.path.isfile(index) else []
    name = a[1] if a[0] == '--out' else a[2]
    if not re.fullmatch(r'[A-Za-z0-9_-]+', name): sys.exit(f'{name} is no id of a game.')
    place = os.path.join(home, name)
    if a[0] == '--out':
        if not any(l['name'] == name for l in looks): sys.exit(f'{name} is not in it.')
        looks = [l for l in looks if l['name'] != name]
        shutil.rmtree(place, ignore_errors=True)
    else:
        d = a[0].rstrip('/\\') + '/'
        names = check.whole(d)
        shutil.rmtree(place, ignore_errors=True); os.makedirs(place)
        # Only what the look names. Drafts stay where they are.
        for n in names: shutil.copyfile(d + n, os.path.join(place, n))
        one = {'name': name, 'title': a[1], 'games': a[2:], 'build': number(place, names), 'files': names}
        at = next((i for i, l in enumerate(looks) if l['name'] == name), len(looks))
        looks[at:at + 1] = [one]
    os.makedirs(home, exist_ok=True)
    json.dump({'format': 1, 'looks': looks}, open(index, 'w', encoding='utf8'), ensure_ascii=False, indent=1)
    for l in looks:
        size = sum(os.path.getsize(os.path.join(home, l['name'], n)) for n in l['files'])
        print(f'{l["title"]}: {len(l["files"])} files, {size / 2**20:.1f} MB, for {", ".join(l["games"])}')

main(sys.argv[1:])
