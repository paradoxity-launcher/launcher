# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
"""Everyone whose work is inside: every open library of the app and of the PC tools, with its maker and its licence text.

    python tools/licences.py            collect them anew (after a library came, went or changed)
    python tools/licences.py --check    say whether the lists still fit. Ends with 1 when they don't
    python tools/licences.py --port FOLDER NOTICES.txt    the same for a port written in Rust: FOLDER has its Cargo.toml, the file goes onto its page

Writes the list and the texts into the app (assets/licenses, shown under Settings > About), one text for the PC tools
(paradox/paradox-cli/src/licences.txt) and THIRD_PARTY.md for the public projects. Needs cargo, and Gradle with the app's libraries loaded once.
Nothing is made up: names, versions and texts come out of the libraries. One that comes without a text gets the standard one with its makers' names.
"""
import glob, io, json, os, re, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RUST, APP = os.path.join(ROOT, 'paradox'), os.path.join(ROOT, 'android-app')
OUT = os.path.join(APP, 'app', 'src', 'main', 'assets', 'licenses')
CARGO = os.path.join(os.path.expanduser('~'), '.cargo', 'bin', 'cargo')
PHONE, PC = 'aarch64-linux-android', 'x86_64-pc-windows-msvc'
sys.stdout.reconfigure(encoding='utf8')

# Of several licences to choose from, the first of these.
CHOICE = ['Apache-2.0', 'MIT', 'BSD-3-Clause', 'BSD-2-Clause', 'Zlib', 'BSL-1.0', 'Unicode-3.0', 'CC0-1.0', '0BSD']
AOSP = 'The Android Open Source Project'
# Libraries for Android: what their names begin with, and how to name all of them together.
FAMILIES = [('androidx.compose', 'Jetpack Compose', AOSP, 'https://developer.android.com/jetpack/compose'), ('androidx.', 'AndroidX', AOSP, 'https://developer.android.com/jetpack/androidx'),
            ('org.jetbrains.kotlinx:kotlinx-coroutines', 'Kotlin coroutines', 'JetBrains', 'https://github.com/Kotlin/kotlinx.coroutines'), ('org.jetbrains.kotlin:', 'Kotlin', 'JetBrains', 'https://kotlinlang.org'),
            ('org.jetbrains:annotations', 'JetBrains annotations', 'JetBrains', 'https://github.com/JetBrains/java-annotations'), ('com.google.guava', 'Guava (ListenableFuture)', 'Google', 'https://github.com/google/guava')]
# What no list names: they were taken into the project, or belong to the compiler.
OURS = [dict(name='libadrenotools', by='Billy Laws', version='', link='https://github.com/bylaws/libadrenotools', license='BSD-2-Clause', text='BSD2-libadrenotools.txt'),
        dict(name='Archivo', by='Omnibus-Type', version='', link='https://github.com/Omnibus-Type/Archivo', license='OFL-1.1', text='OFL-Archivo.txt')]


# Our own licence. Whoever gets the app gets the text with it, that is what the GPL asks for.
GPL = next((f for f in (os.path.join(ROOT, 'public', 'launcher', 'LICENSE'), os.path.join(ROOT, 'LICENSE')) if os.path.isfile(f)), '')
HOME = 'https://github.com/paradoxity-launcher'
ME = dict(name='Paradoxity Launcher', by='Paradoxity and contributors', version='', link=f'{HOME}/launcher', license='GPL-3.0-or-later', text='Paradoxity-Launcher.txt')
WORDS = ('Copyright 2026 Paradoxity and contributors.\n\nThis is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, '
         'either version 3 of the License, or (at your option) any later version. It is distributed in the hope that it will be useful, but without any warranty, without even the implied warranty of merchantability or fitness for a particular purpose.\n\n')


def run(*what, cwd=ROOT):
    r = subprocess.run(what, cwd=cwd, capture_output=True, encoding='utf8', errors='replace')
    if r.returncode:
        sys.exit(f'{what[0]} stopped: {r.stderr[-600:]}')
    return r.stdout


def crates(package, target, cwd=RUST):
    """name and version of everything Rust puts into [package], macros and build scripts left out: they only run while it is built."""
    out = set()
    for l in run(CARGO, 'tree', '--offline', '--locked', '-p', package, '--target', target, '-e', 'normal,no-proc-macro', '--prefix', 'none', '--format', '{p}', cwd=cwd).splitlines():
        m = re.match(r'(\S+) v(\S+)', l)
        if m and m.group(1) != package and not m.group(1).startswith(('paradox', 'gpack')):
            out.add(m.groups())
    return sorted(out)


def chosen(expression):
    """The licences this library is used under: of every choice the first we know, and all that are asked for together."""
    out = []
    for part in re.split(r'\s+AND\s+', re.sub(r'[()]', '', expression.replace('/', ' OR '))):
        kinds = [k.replace(' WITH LLVM-exception', '') for k in re.split(r'\s+OR\s+', part)]
        k = next((c for c in CHOICE if c in kinds), None)
        if not k:
            sys.exit(f'"{expression}" is a licence nobody has looked at yet. Read it, then add it to CHOICE or leave the library out.')
        if k not in out:
            out.append(k)
    return out


def own_texts(folder, kinds):
    """The licence files in a library's folder that fit what we chose, and its notices."""
    word = {'Apache-2.0': 'apache', 'MIT': 'mit', 'BSD-3-Clause': r'bsd(?!\W?2)|whatwg', 'BSD-2-Clause': r'bsd(?!\W?3)', 'Zlib': 'zlib', 'BSL-1.0': 'boost', 'Unicode-3.0': 'unicode'}
    files = [f for f in glob.glob(os.path.join(folder, '*')) if os.path.isfile(f) and re.match(r'(?i)(licen[cs]e|copying|notice|unlicense)', os.path.basename(f))]
    named = {k: [f for f in files if re.search(word.get(k, k.lower()), os.path.basename(f).lower())] for k in kinds}
    plain = [f for f in files if re.fullmatch(r'(?i)(licen[cs]e|copying)(\.(md|txt))?', os.path.basename(f))]
    return {k: (named[k] or (plain if len(kinds) == 1 or k != 'Apache-2.0' else []))[:1] for k in kinds}, [f for f in files if 'notice' in os.path.basename(f).lower()]


def read(f):
    return io.open(f, encoding='utf8', errors='replace').read().replace('\r\n', '\n').replace('\t', '    ').strip() + '\n'


def flowing(text):
    """The same words without the breaks in the middle of a sentence, so that they fill a screen of any width."""
    out = []
    for l in text.split('\n'):
        l, last = l.strip(), out[-1] if out else ''
        if len(last) > 48 and l and not re.match(r'([-*\u2022]|\(?\w{1,2}[.)]\s|Copyright\b|=+$|-+$)', l):
            out[-1] = f'{last} {l}'
        else:
            out.append(l)
    return re.sub(r'\n{3,}', '\n\n', '\n'.join(out)).strip() + '\n'


MIT = '''MIT License

Copyright (c) {by}

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
'''


class Texts:
    """Every text once."""
    def __init__(self):
        self.files, self.apache = {}, None

    def put(self, name, text):
        same = next((n for n, t in self.files.items() if t == text), None)
        if same:
            return same
        self.files[name] = text
        return name

    def of(self, p, kinds, by):
        """The file name with everything somebody has to read about the library [p]."""
        folder = os.path.dirname(p['manifest_path'])
        found, notices = own_texts(folder, kinds)
        parts = []
        for k in kinds:
            text = read(found[k][0]) if found[k] else ''
            if k == 'Apache-2.0':
                if self.apache is None and 'Apache License' in text and 'APPENDIX' in text:
                    self.apache = text[:text.index('APPENDIX')].rstrip() + '\n'
                parts.append('APACHE')
            elif text:
                parts.append(text)
            elif k == 'MIT':
                parts.append(MIT.format(by=by or f'the makers of {p["name"]}'))
            else:
                sys.exit(f'{p["name"]} comes without its {k} text: look at {folder}')
        if p['name'] == 'zstd-sys':
            parts.append('Zstandard, which is inside:\n\n' + read(os.path.join(folder, 'zstd', 'LICENSE')))
        parts += [read(n) for n in notices]
        if parts == ['APACHE']:
            return 'Apache-2.0.txt'
        return self.put(p['name'] + '.txt', '\n----\n\n'.join('Apache License 2.0: its text stands beside this one, under "Apache-2.0".\n' if x == 'APACHE' else x for x in parts))


def makers(p, folder):
    by = ', '.join(re.sub(r'\s*[<(][^>)]*[>)]|\s*\S+@\S+', '', a).strip() for a in p['authors'])
    if not by:
        for f in glob.glob(os.path.join(folder, '*')):
            if os.path.isfile(f) and re.match(r'(?i)(licen[cs]e|copyright)', os.path.basename(f)) and 'apache' not in f.lower():
                m = re.search(r'(?im)^\s*(?:portions )?copyright\s*(?:\(c\)|\u00a9)?\s*(?:\(c\)\s*)?(?:[\d,\s-]+(?:present)?)?\s*(?:by )?(.+?)\.?\s*$', read(f))
                if m and len(m.group(1)) < 90 and '[' not in m.group(1):
                    return re.sub(r'\s*[<(][^>)]*[>)]', '', m.group(1)).strip(' ,.')
    # Some name nobody. Then it is the one it is at home with.
    home = re.match(r'https://git(?:hub|lab)\.com/([^/]+)/', p.get('repository') or '')
    return by or (home.group(1) if home else '')


def rust(packages, texts, cwd=RUST):
    known = {(p['name'], p['version']): p for t in (PHONE, PC) for p in json.loads(run(CARGO, 'metadata', '--offline', '--locked', '--format-version', '1', '--filter-platform', t, cwd=cwd))['packages']}
    out = []
    for n, v in packages:
        p = known[(n, v)]; by = makers(p, os.path.dirname(p['manifest_path'])); kinds = chosen(p['license'])
        link = p.get('repository') or p.get('homepage') or f'https://crates.io/crates/{n}'
        out.append(dict(name=n, by=by, version=v, link=link if link.startswith('https://') else f'https://crates.io/crates/{n}', license=' and '.join(kinds), text=texts.of(p, kinds, by)))
    out.append(dict(name='Rust standard library', by='The Rust Project Developers', version=run(os.path.join(os.path.dirname(CARGO), 'rustc'), '--version', cwd=RUST).split()[1], link='https://www.rust-lang.org', license='Apache-2.0', text='Apache-2.0.txt'))
    return out


def android():
    """What Gradle puts into the app, families together."""
    bat = glob.glob(os.path.join(os.path.expanduser('~'), '.gradle', 'wrapper', 'dists', 'gradle-*-bin', '*', 'gradle-*', 'bin', 'gradle.bat' if os.name == 'nt' else 'gradle'))
    tree = run(bat[0] if bat else os.path.join(APP, 'gradlew.bat' if os.name == 'nt' else 'gradlew'), '--offline', '-q', '-p', APP, ':app:dependencies', '--configuration', 'releaseRuntimeClasspath')
    out = {}
    for m in re.finditer(r'([\w.-]+:[\w.-]+):(?:\{strictly )?([\w.-]+)\}?(?: -> ([\w.-]+))?', tree):
        name, version = m.group(1), m.group(3) or m.group(2)
        f = next((f for f in FAMILIES if name.startswith(f[0])), None)
        if name.endswith('compose-bom'):
            continue
        if not f:
            sys.exit(f'{name} is new: look up its maker and licence, then add it to FAMILIES.')
        e = out.setdefault(f[1], dict(name=f[1], by=f[2], version=set(), link=f[3], license='Apache-2.0', text='Apache-2.0.txt'))
        e['version'].add(version)
    for e in out.values():
        e['version'] = next(iter(e['version'])) if len(e['version']) == 1 else ''
    return list(out.values())


def table(title, things):
    rows = '\n'.join(f'| [{t["name"]}]({t["link"]}) | {t["version"]} | {t["by"].replace("|", "/") or "not named"} | {t["license"]} |' for t in things)
    return f'## {title}\n\n| What | Version | By | Used under |\n|---|---|---|---|\n{rows}\n'


def everything():
    """path: content of all files this makes."""
    order = lambda l: sorted(l, key=lambda t: t['name'].lower())
    texts = Texts()
    app = order(android() + rust(crates('paradox-core', PHONE), texts) + OURS)
    tools_texts = Texts()
    tools = order(rust(sorted(set(crates('paradox-cli', PC) + crates('paradox-packer', PC))), tools_texts))
    things = [dict(id=re.sub(r'[^a-z0-9]+', '-', t['name'].lower()).strip('-') + ('-' + t['version'] if sum(o['name'] == t['name'] for o in app) > 1 else ''), **t) for t in [ME] + app]
    out = {os.path.join(OUT, 'list.json'): json.dumps({'v': 1, 'things': things}, ensure_ascii=False, separators=(',', ':')) + '\n', os.path.join(OUT, 'Apache-2.0.txt'): flowing(texts.apache)}
    out |= {os.path.join(OUT, n): flowing(t) for n, t in texts.files.items()}
    out[os.path.join(OUT, ME['text'])] = 'Paradoxity Launcher\n\n' + WORDS + f'Games, mods and looks that run in it keep their own licence. That permission, and all of the source: {HOME}/launcher\n\n----\n\n' + flowing(read(GPL))
    whole = 'Paradoxity Kit: paradox and Paradox Packer\n\n' + WORDS + f'What you pack with them stays yours. All of the source: {HOME}/kit. The text of the licence stands at the end.\n\n\nThe open libraries inside these tools, and their licences.\n\n' + '\n'.join(f'{t["name"]} {t["version"]}, {t["by"] or "not named"}: {t["license"]}, {t["link"]}' for t in tools)
    whole += f'\n\n\n==== Apache-2.0\n\n{tools_texts.apache}' + ''.join(f'\n\n==== {n[:-4]}\n\n{t}' for n, t in sorted(tools_texts.files.items())) + f'\n\n==== GPL-3.0-or-later, the licence of these tools\n\n{read(GPL)}'
    out[os.path.join(RUST, 'paradox-cli', 'src', 'licences.txt')] = whole
    top = '# What we use from others\n\nThank you. Made by `tools/licences.py` out of the libraries themselves, so change nothing here by hand. '
    pages = os.path.join(ROOT, 'public')   # in the public project the page lies in front, and the kit is a project of its own
    out[os.path.join(pages, 'launcher', 'THIRD_PARTY.md') if os.path.isdir(pages) else os.path.join(ROOT, 'THIRD_PARTY.md')] = top + 'The full texts are in the app under **Settings › About › Open source**, and in `android-app/app/src/main/assets/licenses`.\n\n' + table('In the app', app) + '\n' + table('In the PC tools', tools)
    if os.path.isdir(pages):
        out[os.path.join(pages, 'kit', 'THIRD_PARTY.md')] = top + '`paradox licences` prints the full texts.\n\n' + table('In the PC tools', tools)
    return out


def port(folder, out):
    """What is inside a port that isn't one of these projects. Whoever gets its file has to find the texts beside it."""
    name = next(p['name'] for p in json.loads(run(CARGO, 'metadata', '--offline', '--locked', '--no-deps', '--format-version', '1', cwd=folder))['packages'])
    texts = Texts(); inside = sorted(rust(crates(name, PHONE, folder), texts, folder), key=lambda t: t['name'].lower())
    whole = 'The open libraries inside the program of this port, and their licences.\n\n' + '\n'.join(f'{t["name"]} {t["version"]}, {t["by"] or "not named"}: {t["license"]}, {t["link"]}' for t in inside)
    whole += f'\n\n\n==== Apache-2.0\n\n{texts.apache}' + ''.join(f'\n\n==== {n[:-4]}\n\n{t}' for n, t in sorted(texts.files.items()))
    io.open(out, 'w', encoding='utf8', newline='\n').write(whole)
    print(f'{len(inside)} libraries, {len(whole) >> 10} KB: {out}')


def main():
    if '--port' in sys.argv:
        return port(*sys.argv[sys.argv.index('--port') + 1:][:2])
    check, bad = '--check' in sys.argv, []
    new = everything()
    kept = {os.path.join(OUT, t['text']) for t in OURS}
    for f in sorted(set(glob.glob(os.path.join(OUT, '*'))) - set(new) - kept):
        bad.append(f'{os.path.relpath(f, ROOT)} belongs to nothing any more')
        if not check:
            os.remove(f)
    for f, text in new.items():
        old = read(f) if os.path.isfile(f) else ''
        if old.strip() != text.strip():
            bad.append(f'{os.path.relpath(f, ROOT)} {"changed" if old else "is new"}')
            if not check:
                os.makedirs(os.path.dirname(f), exist_ok=True); io.open(f, 'w', encoding='utf8', newline='\n').write(text)
    print('\n'.join(bad[:12]) + (f'\nand {len(bad) - 12} more' if len(bad) > 12 else ''))
    print(f'{len(json.loads(new[os.path.join(OUT, "list.json")])["things"])} things in the app, {sum(len(t) for f, t in new.items() if f.startswith(OUT)) >> 10} KB. ' + ('The lists fit.' if not bad else 'Run it without --check.' if check else 'Written.'))
    sys.exit(1 if bad and check else 0)


if __name__ == '__main__':
    main()
