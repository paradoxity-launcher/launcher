# Vendored third-party code

## libadrenotools
- Source: https://github.com/bylaws/libadrenotools at commit `8fae8ce254dfc1344527e05301e43f37dea2df80`
- Submodule `lib/linkernsbypass`: https://github.com/bylaws/liblinkernsbypass at commit `aa3975893d83ef1bc84c321ec60c65fbf1287887`
- License: BSD 2-Clause (Copyright (c) 2021, Billy Laws), see `libadrenotools/LICENSE` and
  `libadrenotools/lib/linkernsbypass/LICENSE`. The APK ships the same text as
  `assets/licenses/BSD2-libadrenotools.txt`.
- Local changes: none to the sources. The upstream `tools/` folder (blob patcher, qtimapper shim,
  not part of the build) and the git metadata were left out.

To update, re-clone with `git clone --recursive`, drop `tools/` and `.git`, and update the commits above.
