# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
"""Makes the launcher's three Archivo files out of the original variable font.

    python brand/fonts/archivo.py Archivo[wdth,wght].ttf

The original: https://github.com/google/fonts/tree/main/ofl/archivo (SIL OFL 1.1, OFL-Archivo.txt beside this file).
Android shows plain font files on every version in the same way, a variable one not. So each strength is a file of its own.
Needs fontTools (pip install fonttools).
"""
import sys
from pathlib import Path

from fontTools.subset import Options, Subsetter
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

HERE = Path(__file__).resolve().parent
# regular: running text. medium: small words beside a button. semibold: titles, buttons, names.
CUTS = {"regular": 400, "medium": 500, "semibold": 650}
# Latin with every accent, punctuation, arrows, a few signs. Other alphabets come from Android itself.
LETTERS = [*range(0x20, 0x250), *range(0x1E00, 0x1F00), *range(0x2000, 0x2070), *range(0x2070, 0x20D0), *range(0x2100, 0x2215)]


def main() -> None:
    for name, weight in CUTS.items():
        font = instantiateVariableFont(TTFont(sys.argv[1]), {"wght": weight, "wdth": 100})
        opt = Options()
        opt.layout_features = ["kern", "mark", "mkmk", "ccmp", "locl", "liga", "tnum", "case"]
        opt.hinting = False
        opt.name_IDs = [0, 1, 2, 3, 4, 5, 6, 13, 14]
        cut = Subsetter(opt)
        cut.populate(unicodes=LETTERS)
        cut.subset(font)
        for record in font["name"].names:
            if record.nameID in (1, 4, 6):
                record.string = {1: "Archivo", 4: f"Archivo {name}", 6: f"Archivo-{name}"}[record.nameID]
        font["OS/2"].usWeightClass = weight
        out = HERE / f"Archivo-{name}.ttf"
        font.save(out)
        print(out.name, out.stat().st_size // 1024, "KB,", len(font.getBestCmap()), "letters")


if __name__ == "__main__":
    main()
