# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Reads and writes skin.json and game.json so that people can read them too: one line for each part.
import json
def read(f): return json.load(open(f, encoding='utf8'))
def write(f, o):
    j = lambda v: json.dumps(v, ensure_ascii=False); lines = []
    for k, v in o.items():
        if k == 'signs':
            at = list(v['at'].items()); rows = ',\n    '.join(', '.join(f'{j(a)}: {j(b)}' for a, b in at[i:i + 6]) for i in range(0, len(at), 6)); lines.append(f'  "signs": {{"file": {j(v["file"])}, "high": {v["high"]}, "at": {{\n    {rows}}}}}')
        elif isinstance(v, dict) and any(isinstance(x, dict) for x in v.values()): lines.append(f'  {j(k)}: {{\n' + ',\n'.join(f'    {j(a)}: {j(b)}' for a, b in v.items()) + '}')
        elif isinstance(v, list) and v and isinstance(v[0], list): lines.append(f'  {j(k)}: [\n' + ',\n'.join('    ' + j(x) for x in v) + ']')
        else: lines.append(f'  {j(k)}: {j(v)}')
    t = '{\n' + ',\n'.join(lines) + '\n}\n'; assert json.loads(t) == o; open(f, 'w', encoding='utf8', newline='\n').write(t)
