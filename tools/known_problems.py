# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
# Does a library in the launcher have a known problem?   python tools/known_problems.py [launcher.apk]
# Compares what is really in the APK with two public lists: RustSec for the Rust core, OSV for the Android libraries.
# Both lists are downloaded and read here, so nobody learns what we use. Run it before each release.
# A hit "IN THE APP" is repaired first. A note ("unmaintained") and the tools that stay on the PC can wait.
# Needs git, cargo and Python 3.11 or newer.
import io, json, os, re, subprocess, sys, time, tomllib, urllib.request, zipfile
from glob import glob

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LISTS = os.path.join(ROOT, 'paradox', 'target', 'known-problems')
RUST, MAVEN = os.path.join(LISTS, 'rustsec'), os.path.join(LISTS, 'maven.zip')
APK = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, 'android-app', 'app', 'build', 'outputs', 'apk', 'release', 'app-release.apk')
# Looked at, and no danger here. With the reason, or the next one has to look again. Take a line out when its library is repaired.
ACCEPTED = {
    'RUSTSEC-2026-0387': 'timing can only give away a secret key. The app has none, it only checks signatures, and the PC signs offline. Goes with p256 0.14',
}
os.environ['PATH'] = os.path.join(os.path.expanduser('~'), '.cargo', 'bin') + os.pathsep + os.environ['PATH']


def run(*a, cwd=ROOT):
    return subprocess.run(a, cwd=cwd, check=True, capture_output=True, text=True, encoding='utf8').stdout


# ---------- Rust
def number(version):
    core, _, early = version.split('+')[0].partition('-')
    n = [int(x) for x in core.split('.')]
    return tuple(n + [0] * (3 - len(n))), (0, early) if early else (1, '')


def fits(version, rule):
    """Is this version inside a rule such as ">= 1.2.3, < 2" or "^0.4"? None: the rule can't be read"""
    v = number(version)
    for part in rule.split(','):
        m = re.fullmatch(r'\s*(>=|<=|>|<|=|\^|~)?\s*([0-9]\S*)\s*', part)
        if not m:
            return None
        op, w, given = m[1] or '^', number(m[2]), len(m[2].split('-')[0].split('.'))
        a, b, c = w[0]
        if op == '~':
            end = (a, b + 1, 0) if given > 1 else (a + 1, 0, 0)
        elif a or given == 1:
            end = (a + 1, 0, 0)
        else:
            end = (0, b + 1, 0) if b or given == 2 else (0, 0, c + 1)
        if not {'>=': v >= w, '<=': v <= w, '>': v > w, '<': v < w, '=': v == w}.get(op, v >= w and v[0] < end):
            return False
    return True


def rust_problems(name, version):
    for f in glob(os.path.join(RUST, 'crates', name, 'RUSTSEC-*.md')):
        text = open(f, encoding='utf8').read()
        head = re.search(r'```toml\n(.*?)```', text, re.S)
        d = tomllib.loads(head[1])
        a, v = d['advisory'], d.get('versions', {})
        inside = [fits(version, r) for r in v.get('patched', []) + v.get('unaffected', [])]
        if None in inside:
            sys.exit(f'A rule in {os.path.basename(f)} can not be read. Look at it by hand: {v}')
        if not a.get('withdrawn') and not any(inside):
            title = re.search(r'^# (.+)$', text[head.end():], re.M)
            yield a['id'], a.get('informational'), title[1] if title else '', ', '.join(v.get('patched', [])) or 'nothing yet'


# ---------- Android
def order(version):
    """1.10 comes after 1.9, and 1.0-alpha01 before 1.0"""
    core, _, early = version.partition('-')
    rank = {'alpha': -5, 'beta': -4, 'm': -3, 'milestone': -3, 'rc': -2, 'snapshot': -1}
    word = re.match(r'([a-z]*)\D*(\d*)', early.lower())
    n = [int(x) for x in re.findall(r'\d+', core)]
    return n + [0] * (4 - len(n)), rank.get(word[1], 0) if early else 0, int(word[2] or 0)


def android_problems(name, version):
    for p in maven.get(name, []):
        for a in p['affected']:
            if a['package']['name'] != name:
                continue
            hit, repaired = version in a.get('versions', []), []
            for r in a.get('ranges', []):
                start = None
                for e in r['events']:
                    if 'introduced' in e:
                        start = e['introduced']
                    end = e.get('fixed') or e.get('last_affected')
                    if end and start is not None:
                        repaired += [e['fixed']] if 'fixed' in e else []
                        after = start == '0' or order(version) >= order(start)
                        hit |= after and (order(version) < order(end) if 'fixed' in e else order(version) <= order(end))
                        start = None
                if start is not None:
                    hit |= start == '0' or order(version) >= order(start)
            if hit:
                yield p['id'], None, p.get('summary', ''), ', '.join(repaired) or 'nothing yet'


def android_libraries(apk):
    """The libraries write their name and version into the app: META-INF/androidx.core_core.version"""
    z = zipfile.ZipFile(apk)
    for n in sorted(z.namelist()):
        if n.startswith('META-INF/') and n.endswith('.version'):
            name, version = n[9:-8], z.read(n).decode('utf8').strip()
            name = 'org.jetbrains.kotlinx:' + name.replace('_', '-') if name.startswith('kotlinx_') else name.replace('_', ':', 1)
            yield name, version if re.match(r'\d', version) else ''
    text = open(os.path.join(ROOT, 'android-app', 'build.gradle.kts'), encoding='utf8').read()
    yield 'org.jetbrains.kotlin:kotlin-stdlib', (re.search(r'org\.jetbrains\.kotlin\.[a-z.]+"\) version "([^"]+)"', text) or ['', ''])[1]


# ---------- the lists, fresh
if os.path.isdir(RUST):
    run('git', 'fetch', '-q', '--depth', '1', 'origin', 'HEAD', cwd=RUST)
    run('git', 'reset', '-q', '--hard', 'FETCH_HEAD', cwd=RUST)
else:
    run('git', 'clone', '-q', '--depth', '1', 'https://github.com/rustsec/advisory-db.git', RUST)
if not os.path.isfile(MAVEN) or time.time() - os.path.getmtime(MAVEN) > 86400:
    data = urllib.request.urlopen('https://osv-vulnerabilities.storage.googleapis.com/Maven/all.zip', timeout=60).read()
    zipfile.ZipFile(io.BytesIO(data)).testzip()
    open(MAVEN, 'wb').write(data)
maven, z = {}, zipfile.ZipFile(MAVEN)
for n in z.namelist():
    p = json.loads(z.read(n))
    if not p.get('withdrawn'):
        for name in {a['package']['name'] for a in p.get('affected', []) if 'package' in a}:
            maven.setdefault(name, []).append(p)
if not list(rust_problems('tokio', '1.7.0')) or not list(android_problems('com.squareup.okio:okio', '3.3.0')):
    sys.exit('The comparison itself is broken: old libraries with known problems were not found.')

# ---------- the comparison
rust = [(p['name'], p['version']) for p in tomllib.load(open(os.path.join(ROOT, 'paradox', 'Cargo.lock'), 'rb'))['package'] if 'registry' in p.get('source', '')]
tree = run('cargo', 'tree', '-p', 'paradox-core', '-e', 'normal,build', '--prefix', 'none', '--target', 'aarch64-linux-android', '--locked', cwd=os.path.join(ROOT, 'paradox'))
in_app = {(l.split()[0], l.split()[1].lstrip('v')) for l in tree.splitlines() if l.strip()} & set(rust)
android = list(android_libraries(APK))
bad, seen = 0, set()
print(f'{len(rust)} Rust libraries, {len(in_app)} of them in the app, and {len(android)} Android libraries in {os.path.basename(APK)}.')
for name, version in android:
    if not version and name in maven:
        print(f'  {name} does not say its version. Look at it by hand.')
for lib, kind, found in [(l, 'IN THE APP' if l in in_app else '', rust_problems(*l)) for l in sorted(rust)] + [(l, 'IN THE APP', android_problems(*l)) for l in android if l[1]]:
    for i, note, title, repaired in found:
        seen.add(i)
        bad += bool(kind) and not note and i not in ACCEPTED
        print(f'  {i}  {lib[0]} {lib[1]}{f"  (note: {note})" if note else ""}{"  <- " + kind if kind else "  (only in the tools on the PC)"}\n      {title}. Repaired in: {repaired}' + (f'\n      Accepted: {ACCEPTED[i]}' if i in ACCEPTED else ''))
for i in set(ACCEPTED) - seen:
    print(f'  {i} is accepted in this file, but nothing has it any longer. Take the line out.')
print(f'{bad} in the app with a known problem. Repair that before a release.' if bad else 'Nothing in the app has to be repaired.')
sys.exit(1 if bad else 0)
