# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
"""Checks the list of open graphics drivers (android-app/app/src/main/assets/drivers.json) and pins its files.

  python tools/drivers.py [--into FOLDER] [--only ID]

A new one needs id, name, version, by, page, url, gpu, state, note and which chips: "from"/"to" (the number in the
chip's name) or "only" (its words). This tool downloads each file, looks into it without running anything, and
writes its size and SHA-256 down. The launcher never installs a file that is not exactly this one.

What belongs on the list: open drivers whose page shows the source, with at least a thousand downloads or a maker who
has others here. "LOOK" means: read why before it goes on the list. RADV asks for popen and system only to print
shader code with the program clrxdisasm while somebody debugs it (read in its code on 2026-12-30). No drivers of Qualcomm, Arm or Samsung: they may not be passed on. Players can add those themselves.
"""
import argparse, hashlib, io, json, os, re, struct, sys, time, urllib.request, zipfile

LIST = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'android-app', 'app', 'src', 'main', 'assets', 'drivers.json')
KINDS = {'adreno', 'mali', 'immortalis', 'xclipse', 'powervr'}
STATES = {'Stable', 'Beta', 'Experimental'}
ORDER = ['id', 'name', 'version', 'by', 'page', 'url', 'size', 'sha256', 'gpu', 'from', 'to', 'only', 'makers', 'mapper', 'api', 'state', 'note']


def imports(so):
    """The functions a library asks the system for, and the libraries it needs. ELF64 for Arm only."""
    if so[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<H', so, 18)[0] != 183:
        raise ValueError('not a library for 64-bit phones')
    shoff, = struct.unpack_from('<Q', so, 40)
    size, count = struct.unpack_from('<HH', so, 58)
    parts = [struct.unpack_from('<IIQQQQIIQQ', so, shoff + i * size) for i in range(count)]
    words = lambda part, at: so[part[4] + at:so.index(b'\0', part[4] + at)].decode('ascii', 'replace')
    asks, gives, needs = set(), set(), []
    for p in parts:
        if p[1] == 11:                                     # the names it shares with others
            text = parts[p[6]]
            for at in range(p[4], p[4] + p[5], 24):
                name, info, other, where = struct.unpack_from('<IBBH', so, at)
                if name: (asks if where == 0 else gives).add(words(text, name))
        if p[1] == 6:                                      # what has to be there before it
            text = parts[p[6]]
            for at in range(p[4], p[4] + p[5], 16):
                tag, value = struct.unpack_from('<QQ', so, at)
                if tag == 1: needs.append(words(text, value))
    return asks, gives, needs


def look(data):
    """What is in the package: the library's name, its Mesa version, and what stands out."""
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        names = [n for n in z.namelist() if not n.endswith('/')]
        if any(n.startswith('/') or '..' in n for n in names): raise ValueError('names that lead out of the package')
        meta = json.loads(z.read(next(n for n in names if n.split('/')[-1] == 'meta.json')))
        lib = meta.get('libraryName') or next(n for n in names if n.endswith('.so'))
        so = z.read(next(n for n in names if n.split('/')[-1] == lib))
        asks, gives, needs = imports(so)
        if not gives & {'HMI', 'vk_icdGetInstanceProcAddr'}: raise ValueError(f'{lib} is no Vulkan driver')
        mesa = re.search(rb'Mesa (\d+\.\d+\.\d+[\w.-]*)', so)
        odd = sorted(asks & {'connect', 'getaddrinfo', 'gethostbyname', 'execve', 'execv', 'execvp', 'execl', 'system', 'fork', 'popen', 'posix_spawn', 'ptrace'})
        extra = [n for n in names if not n.endswith(('.so', 'meta.json')) and not re.search(r'(?i)(licen|readme|notice|copying|\.txt$|\.md$)', n)]
        return lib, mesa.group(1).decode() if mesa else '?', odd, extra, needs, meta.get('minApi')


def main():
    a = argparse.ArgumentParser(); a.add_argument('--into', default=None); a.add_argument('--only')
    a = a.parse_args()
    before = io.open(LIST, encoding='utf8').read(); text = json.loads(before); bad = 0; seen = set()
    for d in text['drivers']:
        if a.only and d['id'] != a.only: continue
        try:
            for key in ('id', 'name', 'version', 'by', 'page', 'url', 'gpu', 'state', 'note'):
                if not d.get(key): raise ValueError(f'"{key}" is missing')
            if d['id'] in seen or not re.fullmatch(r'[a-z0-9_.-]{3,40}', d['id']) or d['id'].startswith('own'): raise ValueError('its id is taken or not allowed')
            seen.add(d['id'])
            if not set(d['gpu']) <= KINDS or d['state'] not in STATES: raise ValueError('unknown chip or state')
            if not ('from' in d and 'to' in d) and not d.get('only') and not d.get('mapper'): raise ValueError('for which chips?')
            if not d['url'].startswith('https://'): raise ValueError('its address is not https')
            kept = a.into and os.path.join(a.into, d['id'] + '.zip')
            if kept and os.path.isfile(kept): data = open(kept, 'rb').read()
            else:
                data = urllib.request.urlopen(urllib.request.Request(d['url'], headers={'User-Agent': 'driver-list'}), timeout=60).read()
                if kept: open(kept, 'wb').write(data)
            lib, mesa, odd, extra, needs, api = look(data)
            digest = hashlib.sha256(data).hexdigest()
            if d.get('sha256') and d['sha256'] != digest: raise ValueError('THE FILE WAS CHANGED since it was put on the list')
            d['size'], d['sha256'] = len(data), digest
            if api: d['api'] = int(api)                    # the oldest Android it runs on
            print(f"{d['id']:24} {len(data) / 1e6:5.1f} MB  Mesa {mesa:14} {lib:28} from Android API {api}"
                  + (f'  LOOK: asks for {odd}' if odd else '') + (f'  LOOK: also has {extra[:4]}' if extra else ''))
        except Exception as e:
            bad += 1; print(f"{d.get('id', '?'):24} NOT GOOD: {e}")
    # A launcher takes the list with the higher number: its own, or the one of the signed feed.
    of = int(text.get('of', 0)); now = int(time.strftime('%Y%m%d')) * 100
    text['drivers'] = [{k: d[k] for k in ORDER if k in d} for d in text['drivers']]
    written = [json.dumps(d, ensure_ascii=False) for d in text['drivers']]
    if any(w not in before for w in written) or len(written) != before.count('"id":') or not of: of = max(now, of + 1)
    io.open(LIST, 'w', encoding='utf8', newline='\n').write(f'{{"v": 1, "of": {of}, "drivers": [\n' + ',\n'.join('  ' + json.dumps(d, ensure_ascii=False) for d in text['drivers']) + '\n]}\n')
    print('All fine.' if not bad else f'{bad} not good.'); return 1 if bad else 0


if __name__ == '__main__': sys.exit(main())
