# Building it

The scripts are for Windows and PowerShell. Everything they call exists for Linux and macOS too, but nobody has tried it there yet. If you do, [tell us](https://github.com/paradoxity-launcher/launcher/issues/new/choose) what was missing.

## What you need

| | Version | For |
|---|---|---|
| JDK | 17 or newer | Gradle |
| Android SDK | Platform 34 | The app |
| Android NDK | 30, from the SDK Manager. Older ones were not tried | The native part |
| CMake and Ninja | from the SDK Manager or Visual Studio | The native part |
| Rust | stable, with `rustup target add aarch64-linux-android` | Packs, tools |
| cargo-ndk | `cargo install cargo-ndk` | The native part |

Gradle is fetched by the project itself, with a fixed version and checksum. Tell it where the SDK is: either open `android-app` in Android Studio once, or write `sdk.dir=C\:\\Users\\you\\AppData\\Local\\Android\\Sdk` into `android-app/local.properties`.

## The app

```powershell
powershell -ExecutionPolicy Bypass -File tools\build_host.ps1    # native libraries, into android-app\app\src\main\jniLibs
cd android-app
.\gradlew assembleDebug                                          # app\build\outputs\apk\debug
.\gradlew installDebug                                           # onto a connected device
```

Run the first line again after a change in `native-host` or `paradox/paradox-core`. `-HostOnly` skips the Rust part.

A build of yours looks for no updates and knows no server, so it is a launcher for the games you put on the device yourself. A debug build also starts packs without a signature, which is what you want while you work on a game. Keep such a build to yourself.

## A game to try it with

```powershell
powershell -ExecutionPolicy Bypass -File tools\pack_sample.ps1 -Out coin_run.paradox
adb push coin_run.paradox /sdcard/ParadoxGames/
```

Coin Run is ours. It uses controllers, touch, saves, achievements, music and playing together, so most of the launcher can be tried with it.

## Tests

```powershell
cd paradox;     cargo test --workspace                    # packs, tools
cd android-app; .\gradlew testDebugUnitTest               # the app
.\gradlew testDebugUnitTest "-Pparadox.look=true" --tests "*HomeLook*"
```

The last line draws screens and checks them: nothing cut off, nothing over something else, large enough to read and to press, on a television, a small phone, a square screen, and with the largest letters. The pictures are in `app/build/look`. Run the class that fits your change (`SettingsLook`, `LibraryLook`, `OverLook`…): all of them together need a lot of memory.

`python tools/look_sheet.py sheet.png 3 420 NAME NAME…` puts a few of these pictures on one sheet.

## Properties

In `android-app/local.properties`, or with `-P` in front of a Gradle task. All of them are optional.

| Property | What it does |
|---|---|
| `paradox.feed.url` | Addresses of a list of updates, with a space between |
| `paradox.feed.key` | The public key that list is signed with |
| `paradox.issues.repo` | Where "Report on GitHub" leads |
| `paradox.sign.store`, `.password`, `.alias` | Your key for release builds. Without it they are signed like debug builds |
| `paradox.app.id` | Another package name: a second copy beside the installed one, with its own data |

## Before you send a change

```powershell
python tools\licences.py --check    # every library is named, with its licence
```
