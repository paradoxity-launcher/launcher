# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Measures sounds, for somebody who can't hear them:   python tools/skin/hear.py - FILE FILE ...      with a picture: PICTURE.png instead of -
import sys, subprocess, os, numpy as np; import cv2
def load(f): return np.frombuffer(subprocess.run(['ffmpeg', '-v', 'error', '-i', f, '-ac', '1', '-ar', '48000', '-f', 'f32le', '-'], capture_output=True).stdout, 'f4').astype(float)
rows = []; W = 700
print(f"{'sound':22}{'ms to -40':>10}{'start ms':>9}{'peak dB':>9}{'loud dB':>9}{'main Hz':>9}{'<300Hz %':>9}{'>6kHz %':>9}")
for f in sys.argv[2:]:
    a = load(f); p = abs(a).max(); env = np.convolve(abs(a), np.ones(96) / 96, 'same'); on = np.argmax(abs(a) > p * .1) / 48; last = (len(env) - np.argmax(env[::-1] > env.max() * .01)) / 48
    win = max(np.sqrt(np.mean(a[i:i + 2400] ** 2)) for i in range(0, max(1, len(a) - 1200), 480)); sp = abs(np.fft.rfft(a, 1 << 17)) ** 2; hz = np.fft.rfftfreq(1 << 17, 1 / 48000); w = sp / sp.sum()
    # what the ear makes of it: A weighting
    A = (12194 ** 2 * hz ** 4) / ((hz ** 2 + 20.6 ** 2) * np.sqrt((hz ** 2 + 107.7 ** 2) * (hz ** 2 + 737.9 ** 2)) * (hz ** 2 + 12194 ** 2) + 1e-9) * 1.2589; wa = np.sqrt((sp * A ** 2).sum() / sp.sum()); 
    print(f"{os.path.basename(f)[:21]:22}{last:10.0f}{on:9.1f}{20*np.log10(p):9.1f}{20*np.log10(win*wa+1e-9):9.1f}{hz[np.argmax(sp)]:9.0f}{w[hz<300].sum()*100:9.0f}{w[hz>6000].sum()*100:9.1f}")
    n = 512; pad = np.pad(a, (0, max(0, 48000 // 2 - len(a)))); s = np.array([20 * np.log10(abs(np.fft.rfft(pad[i:i + n] * np.hanning(n), 2048))[:400] + 1e-5) for i in range(0, len(pad) - n, 96)]).T[::-1]; s = np.clip((s + 60) / 80, 0, 1); im = cv2.applyColorMap((cv2.resize(s, (min(W, s.shape[1] * 2), 150)) * 255).astype('uint8'), cv2.COLORMAP_INFERNO); im = cv2.copyMakeBorder(im, 20, 0, 0, max(0, W - im.shape[1]), cv2.BORDER_CONSTANT); cv2.putText(im, os.path.basename(f), (4, 14), 0, .45, (255, 255, 255), 1); rows.append(im)
if sys.argv[1] != '-': g = [np.hstack(rows[i:i + 2] + [np.zeros_like(rows[0])] * (2 - len(rows[i:i + 2]))) for i in range(0, len(rows), 2)]; cv2.imwrite(sys.argv[1], np.vstack(g))
