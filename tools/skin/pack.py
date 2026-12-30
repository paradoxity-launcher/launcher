# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Makes one file of a game's look. It lies beside the game or in its mods folder, and the launcher wears it.
#   python tools/skin/pack.py FOLDER GAME OUT.look.paradox [--key publisher.key]       GAME is the id from the game's port.json
# Without --key only developer builds take it. Sign it later: paradox feed sign FILE --key KEY.
# A look with official pictures is for your own devices. Publishing it is a decision of its own (docs/SKINS.md of the kit).
import argparse, os, shutil, subprocess, sys, tempfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding='utf8')
import check

p = argparse.ArgumentParser(description="Makes one file of a game's look.")
p.add_argument('folder'); p.add_argument('game'); p.add_argument('out'); p.add_argument('--key')
a = p.parse_args()
root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
exe = os.path.join(root, 'paradox', 'target', 'release', 'paradox' + ('.exe' if os.name == 'nt' else ''))
if not os.path.isfile(exe): sys.exit('paradox was not built yet: tools\\build_cli.ps1')

def run(*what):
    done = subprocess.run([exe, *what], capture_output=True, text=True, encoding='utf8', errors='replace')
    if done.returncode: sys.exit((done.stdout + done.stderr).strip())

d = a.folder.rstrip('/\\') + '/'
names = check.whole(d)
with tempfile.TemporaryDirectory() as t:
    # Only what the look names. Drafts and what belongs to the preview stay here.
    look = os.path.join(t, os.path.basename(d.rstrip('/')) + '_look'); os.mkdir(look)
    for n in names: shutil.copy(d + n, look)
    run('mod', 'pack', look, '--look', '--game', a.game, '-o', a.out)
if a.key: run('feed', 'sign', a.out, '--key', a.key)
print(f'{os.path.basename(a.out)}: {len(names)} files, {os.path.getsize(a.out) / 2**20:.1f} MB, for {a.game}, {"signed" if a.key else "not signed: only for developer builds"}')
