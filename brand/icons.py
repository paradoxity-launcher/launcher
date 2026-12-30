# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
"""The launcher's sign for Android and for public pages, from the drawings in docs/design/overhaul/logo.

    python brand/icons.py

Writes the layers of the app icon and the banner for televisions into the app, and the PNG files in art/logo (needs Pillow).
"""
import io, os, re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LOGO = os.path.join(ROOT, 'docs', 'design', 'overhaul', 'logo')
APP = os.path.join(ROOT, 'android-app', 'app', 'src', 'main', 'res', 'drawable')
ROOM = '#0b0c0e'


def drawing(name):
    return io.open(os.path.join(LOGO, name), encoding='utf8').read()


def fills(svg):
    return re.findall(r'<path fill="(#\w{6})" d="([^"]+)"/>', svg)


def fill(colour, path):
    return f'<path android:fillColor="{colour.upper()}" android:pathData="{path}"/>'


def write(name, wide, high, what):
    text = ('<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by brand/icons.py from docs/design/overhaul/logo. Change it there. -->\n'
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{wide}dp" android:height="{high}dp" android:viewportWidth="{wide}" android:viewportHeight="{high}">\n')
    io.open(os.path.join(APP, name + '.xml'), 'w', encoding='utf8', newline='\n').write(text + ''.join(f'    {w}\n' for w in what) + '</vector>\n')


def banner():
    """The sign with the name, in the middle of a banner of 320 x 180."""
    svg = drawing('logo.svg')
    w, h = map(float, re.search(r'viewBox="0 0 ([\d.]+) ([\d.]+)"', svg).groups())
    k = 224 / w
    out = [fill(ROOM, 'M0,0h320v180h-320z'), f'<group android:translateX="{(320 - 224) / 2:g}" android:translateY="{(180 - h * k) / 2:.2f}" android:scaleX="{k:.4f}" android:scaleY="{k:.4f}">']
    out += ['    ' + fill(c, d) for c, d in fills(svg)]
    colour, thick = re.search(r'<g fill="none" stroke="(#\w{6})" stroke-width="?([\d.]+)', svg).groups()
    for d, x, y, s in re.findall(r'<path d="([^"]+)" transform="translate\(([\d.]+) ([\d.]+)\) scale\(([\d.]+)\)"/>', svg):
        out.append(f'    <group android:translateX="{x}" android:translateY="{y}" android:scaleX="{s}" android:scaleY="{s}">'
                   f'<path android:strokeColor="{colour.upper()}" android:strokeWidth="{float(thick):g}" android:strokeMiterLimit="8" android:pathData="{d}"/></group>')
    return out + ['</group>']


def corners(path):
    """The corners of a path that has only straight lines."""
    x = y = 0
    out = []
    for c, numbers in re.findall(r'([MLHV])([^MLHVZ]*)', path):
        n = [float(v) for v in re.findall(r'-?[\d.]+', numbers)]
        if c == 'H': x = n[0]
        elif c == 'V': y = n[0]
        else: x, y = n
        out.append((x, y))
    return out


def png(name, side):
    from PIL import Image, ImageDraw
    big = Image.new('RGB', (side * 4, side * 4), ROOM)
    pen = ImageDraw.Draw(big)
    # The icon's sign fills the middle of its 108 dots. On a page without a mask around it, it may be larger.
    k = side * 4 / 72
    for colour, path in fills(drawing('app-icon-front.svg')):
        pen.polygon([((x - 18) * k, (y - 18) * k) for x, y in corners(path)], fill=colour)
    big.resize((side, side), Image.LANCZOS).save(os.path.join(ROOT, 'art', 'logo', name), optimize=True)


if __name__ == '__main__':
    write('ic_launcher_background', 108, 108, [fill(ROOM, 'M0,0h108v108h-108z')])
    write('ic_launcher_foreground', 108, 108, [fill(*f) for f in fills(drawing('app-icon-front.svg'))])
    write('ic_launcher_monochrome', 108, 108, [fill(*f) for f in fills(drawing('app-icon-one-colour.svg'))])
    write('tv_banner', 320, 180, banner())
    for name, side in (('favicon.png', 48), ('paradox_icon_192.png', 192), ('paradox_icon_512.png', 512)): png(name, side)
    print('The icon, the banner and the pictures in art/logo are new.')
