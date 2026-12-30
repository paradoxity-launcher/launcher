# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
"""Do the native library and the app agree about the functions between them? If one is missing or differs, Android refuses all of them, and no game starts.

    python tools/native_check.py [FILE.apk]

Compares the table in native-host/src/port_host_jni.cpp with the `external fun` lines in NativePortBridge.kt. With an APK also with what is left in it after shrinking (needs the Android SDK).
"""
import glob, io, os, re, subprocess, sys, tempfile, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KOTLIN = {'String': 'Ljava/lang/String;', 'Long': 'J', 'Int': 'I', 'Boolean': 'Z', 'Float': 'F', 'Double': 'D', 'LongArray': '[J', 'IntArray': '[I', 'FloatArray': '[F', 'ByteArray': '[B', 'Surface': 'Landroid/view/Surface;', '': 'V'}


def read(*p):
    return io.open(os.path.join(ROOT, *p), encoding='utf8').read()


def native():
    table = {}
    for name, sig in re.findall(r'\{"(native\w+)",\s*((?:"[^"]*"\s*)+),', read('native-host', 'src', 'port_host_jni.cpp')):
        table[name] = ''.join(re.findall(r'"([^"]*)"', sig))
    return table


def kotlin():
    out = {}
    text = read('android-app', 'app', 'src', 'main', 'java', 'com', 'paradox', 'launcher', 'runner', 'NativePortBridge.kt')
    for name, args, back in re.findall(r'external fun (\w+)\(([^)]*)\)(?::\s*(\w+)\??)?', text):
        types = [KOTLIN[a.split(':')[1].strip().rstrip('?')] for a in args.split(',') if a.strip()]
        out[name] = '(' + ''.join(types) + ')' + KOTLIN[back]
    return out


def packed(apk):
    sdk = os.environ.get('ANDROID_HOME') or os.path.join(os.environ.get('LOCALAPPDATA', ''), 'Android', 'Sdk')
    tool = sorted(glob.glob(os.path.join(sdk, 'build-tools', '*', 'dexdump*')))[-1]
    with tempfile.TemporaryDirectory() as t, zipfile.ZipFile(apk) as z:
        text = ''.join(subprocess.run([tool, z.extract(n, t)], capture_output=True, text=True, encoding='utf8', errors='replace').stdout for n in z.namelist() if n.endswith('.dex'))
    k = text.index("Class descriptor  : 'Lcom/paradox/launcher/runner/NativePortBridge;'")
    e = text.find('Class descriptor', k + 20)
    return dict(re.findall(r"name\s+: '(native\w+)'\s+type\s+: '([^']+)'", text[k:e if e > 0 else None]))


def main(a):
    want = native(); bad = 0
    for where, have in [('NativePortBridge.kt', kotlin())] + [(os.path.basename(f), packed(f)) for f in a]:
        for n in sorted(want.keys() | have.keys()):
            if want.get(n) != have.get(n):
                bad += 1; print(f'{where}: {n} is {have.get(n, "missing")}, the library says {want.get(n, "nothing")}')
        print(f'{where}: {len(have)} functions compared with {len(want)} of the library')
    return 1 if bad or not want else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
