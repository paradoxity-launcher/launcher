# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Puts a game's own sounds into its folder: cuts the silence before them (or a press feels late), brings all to one loudness, writes skin.json.
#   python tools/skin/make_sounds.py FOLDER move=FILE ok=FILE back=FILE tab=FILE no=FILE start=FILE popup=FILE [popup_gone=FILE] [music=FILE]
#   FILE@0.2-0.6    only this part of the file, in seconds (@0.2- means from there to the end)
# Any file ffmpeg can read. Formats of a game (AT9, DSP, pck, ...) first have to become wav.
import sys, os, re, subprocess, wave, numpy as np
sys.stdout.reconfigure(encoding='utf8'); W = os.path.dirname(os.path.abspath(__file__)).replace('\\', '/'); sys.path.insert(0, W); import skinfile
# how loud each one is, in dB as the ear hears it (loudest 50 ms, A weighted). Measured on the first three games
LOUD = {'move': -21, 'ok': -20, 'back': -20, 'tab': -21, 'no': -21, 'start': -21, 'popup': -19, 'popup_gone': -23}; SR = 48000
arg = sys.argv[1:]
if len(arg) < 2 or any('=' not in a for a in arg[1:]): sys.exit(open(__file__, encoding='utf8').read().split('\nimport')[0])
D = arg[0].rstrip('/\\') + '/'; what = dict(a.split('=', 1) for a in arg[1:]); s = skinfile.read(D + 'skin.json'); bad = [k for k in what if k not in LOUD and k != 'music']
if bad: sys.exit(f'unknown: {", ".join(bad)}. There are: {", ".join(LOUD)}, music')
def part(f):
    m = re.search(r'@([\d.]*)-([\d.]*)$', f); f = f[:m.start()] if m else f
    if not os.path.exists(f): sys.exit(f'not there: {f}')
    return f, float(m[1] or 0) if m else 0, float(m[2]) if m and m[2] else None
def load(f): return np.frombuffer(subprocess.run(['ffmpeg', '-v', 'error', '-i', f, '-ac', '1', '-ar', str(SR), '-f', 'f32le', '-'], capture_output=True).stdout, 'f4').astype(float)
def ear(a):
    sp = abs(np.fft.rfft(a, 1 << 18)) ** 2; hz = np.fft.rfftfreq(1 << 18, 1 / SR); w = (12194 ** 2 * hz ** 4) / ((hz ** 2 + 20.6 ** 2) * np.sqrt((hz ** 2 + 107.7 ** 2) * (hz ** 2 + 737.9 ** 2)) * (hz ** 2 + 12194 ** 2) + 1e-9) * 1.2589
    return 20 * np.log10(max(np.sqrt(np.mean(a[i:i + 2400] ** 2)) for i in range(0, max(1, len(a) - 1200), 480)) * np.sqrt((sp * w ** 2).sum() / sp.sum()) + 1e-9)
def save(a, name):
    raw = D + name + '.wav'; w = wave.open(raw, 'wb'); w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR); w.writeframes((np.clip(a, -1, 1) * 32767).astype('<i2').tobytes()); w.close()
    if len(a) < 1.5 * SR: return name + '.wav'
    subprocess.run(['ffmpeg', '-v', 'error', '-y', '-i', raw, '-b:a', '112k', D + name + '.mp3'], check=True); os.remove(raw); return name + '.mp3'
sounds, seen = s.get('sounds', {}), {}
for k, f in what.items():
    if k == 'music': continue
    if f in seen: sounds[k] = seen[f]; print(f'{k:11} the same as {seen[f]}'); continue
    src, a0, a1 = part(f); a = load(src)[int(a0 * SR):int(a1 * SR) if a1 else None]; p = abs(a).max()
    if not len(a) or p < 1e-4: sys.exit(f'{k}: nothing to hear in {src}')
    i = max(0, int(np.argmax(abs(a) > p * .02)) - 48); a = a[i:]; a = a[:len(a) - int(np.argmax(abs(a[::-1]) > p * .0016))].copy(); a = a[:5 * SR]
    n = 48; a[:n] *= np.linspace(0, 1, n); m = min(len(a) // 2, int((.03 if a1 else .006) * SR)); a[-m:] *= np.linspace(1, 0, m)
    was = ear(a); want = LOUD[k] - was; most = -1 - 20 * np.log10(abs(a).max()); gain = min(want, most); a *= 10 ** (gain / 20)
    seen[f] = sounds[k] = save(a, k); print(f'{k:11}{len(a) / SR * 1000:6.0f} ms  silence cut {i / SR * 1000:4.0f} ms  loudness {was:6.1f} -> {was + gain:6.1f} dB' + (f'   (wanted {LOUD[k]}, its peaks allow no more)' if want > most + .5 else ''))
if sounds: s['sounds'] = {k: sounds[k] for k in LOUD if k in sounds}
if 'music' in what:   # quiet behind the menu: every game the same, -23 LUFS, with one plain gain so that nothing pumps
    src, a0, a1 = part(what['music']); cut = ['-ss', str(a0)] + (['-to', str(a1)] if a1 else [])
    long = float(subprocess.run(['ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', src], capture_output=True, text=True).stdout); long = min(a1 or long, long) - a0; keep = min(long, 180)
    r = subprocess.run(['ffmpeg', '-hide_banner', '-nostats', *cut, '-i', src, '-t', str(keep), '-af', 'ebur128=peak=true', '-f', 'null', '-'], capture_output=True, text=True, encoding='utf8', errors='replace').stderr; i, pk = float(re.findall(r'I:\s+(-?[\d.]+) LUFS', r)[-1]), float(re.findall(r'Peak:\s+(-?[\d.]+) dBFS', r)[-1]); gain = min(-23 - i, -1 - pk)
    fade = f',afade=t=out:st={keep - 4}:d=4' if keep < long or a1 else ''; subprocess.run(['ffmpeg', '-v', 'error', '-y', *cut, '-i', src, '-t', str(keep), '-af', f'volume={gain:.2f}dB{fade}', '-map', '0:a', '-map_metadata', '-1', '-b:a', '80k', '-ar', '44100', D + 'music.mp3'], check=True)
    s.setdefault('home', {})['music'] = 'music.mp3'; print(f'music      {keep:6.0f} s   {i:.1f} -> {i + gain:.1f} LUFS, {os.path.getsize(D + "music.mp3") // 1024} KB')
skinfile.write(D + 'skin.json', s)
