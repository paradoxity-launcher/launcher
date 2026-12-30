# How it is put together

A game is a native library in a pack. The launcher finds packs, shows them, and starts one in a process of its own. A small native host gives the game everything it needs: files, controllers, saves, drivers, friends. The same SDK works for every game, and no game's code is in this project.

```mermaid
flowchart TB
  subgraph phone["On the device"]
    direction TB
    subgraph main["Process: launcher"]
      ui["Screens (Compose)"] --> state["State, settings, updates, saves, friends"]
    end
    subgraph play["Process: game"]
      act["Game activity<br/>menu, keyboard, touch"] --> host["Host (C++)"]
      host <-->|"SDK: a table of functions"| game["The game's library"]
      host --> vfs["Packs, mods, saves (Rust)"]
    end
    try["Process: driver test"]
    state -- "starts it, hands over the settings" --> act
    state -- "asks which driver is best" --> try
  end
  vfs --- pack[("game.paradox")]
  state -. "signed list, pieces" .- updates[("Updates")]
  state -. "names, invites, locked saves" .- hub[("Hub")]
```

## The folders

| Folder | What is in it |
|---|---|
| `android-app` | The app: screens, settings, updates, saves, friends, and the activity a game runs in |
| `native-host` | The host inside the game's process, and `include/paradox_port.h`, the SDK a game is built against |
| `paradox/paradox-core` | Packs: reading, checking, writing. Mods and saves over them. The player's disc or own copy made into game data |
| `paradox/paradox-cli` | `paradox`, the command line tool: pack, check, sign, publish |
| `paradox/paradox-packer` | A small program for the PC that turns the player's own copy of a game into one file for the phone |
| `sample-port` | Coin Run, a tiny game of our own, and ports that each test one thing |
| `brand` | Colours, letters and the sign. Constants for the app are generated from here |
| `tools` | Building, checking, and making a game's look |

## Inside the app

| Package | Does |
|---|---|
| `shell` | The stage: which place is in front, units, moving between places |
| `home`, `places` | Home, and every page that opens over it |
| `parts` | The pieces everything is built from: buttons, lines, windows, tabs, words |
| `skin` | A game's look: pictures, colours, letters, sounds, signs of the controllers |
| `feel` | Sounds and rumble. One action, one sound |
| `input`, `keyboard` | Controllers, touch and typing. The top layer gets a button first |
| `settings`, `sheet` | One list of settings for the launcher and the menu over a game |
| `library`, `gpack` | Finding packs and reading what they say about themselves |
| `bring`, `data` | Taking in what a player brings: a pack, a disc, a copy from a PC |
| `update` | The signed list, downloads in pieces, installing |
| `saves` | Backups, one file to take along, the cloud |
| `account`, `social` | `@name`, friends, invites, playing together |
| `driver` | Graphics drivers and finding the best one |
| `runner`, `ingame` | The process a game runs in, and what lies over it |

## The choices behind it

**A game has a process of its own.** When it falls over, the launcher is still there and says what happened. When it is left, everything it held is gone.

**The host hands the game a table of functions.** The table only ever grows at its end, and the game asks how long it is. So an old game runs in a new launcher, and a new game can see what an old launcher can't do.

**A game reads its files as if they were unpacked.** The host answers the usual calls (`open`, `read`, `stat`) out of the pack. Files a game writes land in a layer above it. That keeps the pack untouched and the save separate, and it lets a mod lie in between.

**A pack is cut where its contents are cut.** Each file is a row of pieces, equal ones are stored once, and each has a hash. An update is the difference between two lists of pieces.

**The look is data.** A skin is a folder with pictures, letters, sounds and one `skin.json`. The screens know nothing about any game: they ask the look in front. Without one, the launcher wears its own.

**One settings list.** Launcher and in-game menu show the same list, drawn from what the game says it can change. What a game can't change isn't shown.

**Two servers that know little.** The list of updates is a static page with a signature. Our server passes on names, invites and packets, and keeps saves it can't open. Games work without either of them.

## Where to look first

| You want to | Start in |
|---|---|
| Change a screen | `places`, `parts`, then the picture tests in `src/test/.../look` |
| Add a setting | `settings/TuningSections.kt` |
| Bring a port | the [kit](https://github.com/paradoxity-launcher/kit) |
| Understand packs | `paradox-core/src/format.rs`, then `vfs.rs` |
| Follow a game's start | `runner/PortRunnerActivity.kt`, then `native-host/src/port_host_jni.cpp` |
