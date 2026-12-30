# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
"""Turns native-host/shaders into native-host/src/driver_try_shaders.h. Run it after changing one of them.

  python tools/shaders.py          (needs the NDK, which has the compiler)
"""
import glob, os, struct, subprocess, sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'native-host')
found = sorted(glob.glob(os.path.join(os.environ.get('LOCALAPPDATA', ''), 'Android', 'Sdk', 'ndk', '*', 'shader-tools', '*', 'glslc*')))
if not found: sys.exit('No NDK with a shader compiler found.')
out = ['// Made by tools/shaders.py out of native-host/shaders. Change those, not this.', '#pragma once', '#include <cstdint>', '']
for name in ('known.vert', 'known.frag', 'work.vert', 'work.frag', 'post.vert', 'post.frag'):
    code = subprocess.run([found[-1], '--target-env=vulkan1.0', '-O', '-o', '-', os.path.join(ROOT, 'shaders', name)], check=True, stdout=subprocess.PIPE).stdout
    words = struct.unpack(f'<{len(code) // 4}I', code)
    out.append(f'static const uint32_t k_{name.replace(".", "_")}[] = {{')
    out += ['    ' + ', '.join(f'0x{w:08x}' for w in words[i:i + 10]) + ',' for i in range(0, len(words), 10)]
    out += ['};', '']
    print(name, len(code), 'bytes')
open(os.path.join(ROOT, 'src', 'driver_try_shaders.h'), 'w', newline='\n').write('\n'.join(out))
