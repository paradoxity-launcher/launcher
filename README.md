<p align="center"><img src="art/banner.svg" alt="Paradoxity Launcher" width="820"></p>

<p align="center">
  <b>A launcher for native game ports on Android handhelds, phones and televisions.</b><br>
  One game is the whole screen, in its own look, and everything works without putting the controller down.
</p>

<p align="center">
  <a href="https://github.com/paradoxity-launcher/launcher/actions/workflows/check.yml"><img alt="Checks" src="https://github.com/paradoxity-launcher/launcher/actions/workflows/check.yml/badge.svg"></a>
  <a href="LICENSE"><img alt="Licence: GPL 3.0" src="https://img.shields.io/badge/licence-GPL_3.0-7d828c"></a>
  <img alt="Android 9 and newer, arm64" src="https://img.shields.io/badge/Android-9%2B_arm64-7d828c">
</p>

<p align="center">
  <a href="https://github.com/paradoxity-launcher/launcher/releases/latest"><img src="https://raw.githubusercontent.com/paradoxity-launcher/.github/main/art/get.svg" alt="Get the launcher" height="46"></a>
</p>
<p align="center"><sub>Free, without ads. If you like it, a ⭐ at the top of this page helps others find it.</sub></p>


<p align="center"><img src="art/home.png" alt="A game's own menu, drawn by the launcher in the look of that game" width="820"></p>

<p align="center">
  <img src="art/challenges.png" alt="Achievements" width="270">
  <img src="art/keyboard.png" alt="The keyboard, made for a controller" width="270">
  <img src="art/together.png" alt="Playing together" width="270">
</p>

> **Alpha.** On real hardware it has been seen on one handheld so far (Snapdragon 865, Android 13). Everything else runs in tests on a computer. [Tell us how it does on yours.](https://github.com/paradoxity-launcher/launcher/issues/new/choose)

## What it does

| | |
|---|---|
| **Wears the game** | Background, logo, letters, buttons, sounds and music of the game in front. A push to the left or right goes to the next one. |
| **Plays from one file** | A game is one `.paradox` pack and is read straight from it. Nothing is unpacked but its libraries. |
| **Downloads only what changed** | An update fetches the pieces that are new and goes on where it stopped. |
| **Takes your own copy** | There is no game data here. Your disc image, or your own copy on a PC, becomes the game's data on your device. |
| **Keeps your saves** | Backups on the device, one file to take along, and a cloud that only ever gets them locked. The key stays with you. |
| **Finds the best graphics driver** | It tries the open drivers that fit the chip and shows which one did best. |
| **Plays together** | Friends by `@name`, invites that never interrupt. No e-mail, no chat, and other players never see your address. |
| **Runs nothing foreign** | Packs, mods and updates are signed. What isn't, doesn't start. |


## Install

1. You need Android 9 or newer on a 64-bit ARM device.
2. Get `Paradoxity-Launcher.apk` from the [newest release](https://github.com/paradoxity-launcher/launcher/releases/latest), open it on your device, and allow your browser to install apps. The same file is on our [download page](https://paradoxity-launcher.github.io/updates/). There is no third source.
3. Want to be sure it is ours? Compare the certificate with the one in the [updates project](https://github.com/paradoxity-launcher/updates#is-it-ours).

From then on it updates itself. Games are in projects of their own, the launcher finds them by itself.


## Build it

```powershell
git clone https://github.com/paradoxity-launcher/launcher
cd launcher
powershell -ExecutionPolicy Bypass -File tools\build_host.ps1   # the native part, once
cd android-app
.\gradlew assembleDebug
```

What has to be installed, how to run the tests and how to see every screen without a phone: [docs/BUILDING.md](docs/BUILDING.md).

## How it is put together

```mermaid
flowchart LR
  subgraph app["android-app · Kotlin, Compose"]
    ui["Launcher"] -- starts --> run["Game process"]
  end
  subgraph native["native-host · C++"]
    host["Host and SDK"]
  end
  subgraph core["paradox · Rust"]
    vfs["Packs, mods, saves"]
  end
  run --> host --> vfs
  game["Your game's library"] <--> host
  updates[("Signed list")] -. checks for news .-> ui
  server[("Our server")] -. friends, locked saves .-> ui
```

More in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Every part is a project of its own, so that none depends on another one being online:

| Project | What it is |
|---|---|
| [launcher](https://github.com/paradoxity-launcher/launcher) | You are here |
| [updates](https://github.com/paradoxity-launcher/updates) | The signed list, the launcher's files and the download page |
| [kit](https://github.com/paradoxity-launcher/kit) | The guide, the header and the tools for bringing a port |
| [Games](https://github.com/paradoxity-games) | One project for each game |

## Take part

- **You made a port, or want to make one:** anyone can bring one, and you don't have to ask first. [How it goes](https://github.com/paradoxity-launcher/.github/blob/main/CONTRIBUTING.md#bring-a-port).
- Something is broken or missing: [open an issue](https://github.com/paradoxity-launcher/launcher/issues/new/choose). In the launcher, **Settings › Advanced › Report on GitHub** fills in most of it.
- You want to change something: [Taking part](https://github.com/paradoxity-launcher/.github/blob/main/CONTRIBUTING.md).
- You found a way to get past the signatures or into somebody's saves: please [tell us in private](https://github.com/paradoxity-launcher/.github/blob/main/SECURITY.md).

What changed from version to version: [CHANGELOG.md](CHANGELOG.md).

## Licence

**[GPL-3.0-or-later](LICENSE).** Use it, look into it, change it, hand it on. Whoever hands it on, changed or not, offers all of its source with it, under the same licence.

- **Games keep the licence they have.** The GPL would ask every game that runs in it to be open as well. Ours has a [written permission](NOTICE.md#games-keep-their-own-licence) that it doesn't.
- **What a game takes along** (`native-host/include`, `sample-port`) is MIT.
- **Our server is not open source,** and only we run it. It carries friends, playing together and the locked saves in the cloud. Without it the launcher still starts every game, keeps your saves on the device, and updates itself.
- **The name Paradoxity and the sign** stay with us. A launcher you changed gets a name and a sign of its own.

All of it in one place: [NOTICE.md](NOTICE.md). What we use from others: [THIRD_PARTY.md](THIRD_PARTY.md).

Paradoxity is an independent project. It is not connected to any maker of games or consoles, and it contains no game but our own sample.
