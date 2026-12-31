# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md

param(
    # R8-minified, resource-shrunk build, signed for players.
    [switch]$Release,
    # A second app beside the installed launcher, for trying and measuring (com.paradox.launcher.trial). With -Release: as fast as the
    # players' one, but signed with the developer key. It wears looks nobody signed, and starts only games that are signed.
    [switch]$Trial,
    # Leaves out the looks of real games that lie in app\src\looksPrivate (official art, docs\design\SKINS.md section 9).
    [switch]$WithoutLooks,
    # Your own build: with -Release as fast as the players' one, and it also starts games and mods that nobody signed yet. For your devices
    # only: publishing refuses it, and it never updates itself.
    [switch]$Own,
    # Only with -Trial: the copy looks into this folder instead of ParadoxGames. With one that does not exist you see a start without any game.
    [string]$Games = "",
    # Run the JVM unit tests instead of building an APK.
    [switch]$Test,
    # Draw screens of the launcher on this computer, without a phone. The pictures go to app\build\look.
    [switch]$Look,
    # Only some of the tests or screens, for example "*PartsLook*".
    [string]$Only
)
$ErrorActionPreference = "Stop"

$gradleBat = Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists\gradle-9.6.1-bin" -Recurse -Filter "gradle.bat" -ErrorAction SilentlyContinue |
    Select-Object -First 1 -ExpandProperty FullName

# It gets the right Gradle by itself, and compares its checksum.
if (-not $gradleBat) { $gradleBat = Join-Path $PSScriptRoot "gradlew.bat" }

if (-not $env:JAVA_HOME) {
    foreach ($candidate in @(
        "C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot",
        "C:\Program Files\Android\Android Studio\jbr"
    )) {
        if (Test-Path $candidate) {
            $env:JAVA_HOME = $candidate
            break
        }
    }
}

if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA "Android\Sdk" }

$looks = Join-Path $PSScriptRoot "app\src\looksPrivate\assets\looks\index.json"
if (-not $WithoutLooks -and -not $Test -and -not $Look -and (Test-Path -LiteralPath $looks)) {
    # A look changed by hand keeps its old number. Devices that wear it already would never see the change.
    & python (Join-Path $PSScriptRoot "..\tools\skin\inside.py") --check
    if ($LASTEXITCODE -ne 0) { throw "The looks inside the app need their tool first (tools\skin\inside.py)." }
}

$variant = if ($Release) { "release" } else { "debug" }
$task = if ($Test -or $Look) { "testDebugUnitTest" } elseif ($Release) { "assembleRelease" } else { "assembleDebug" }
Write-Host "Running $task with $gradleBat (JAVA_HOME=$env:JAVA_HOME)..."
$more = @()
if ($Look) { $more += "-Pparadox.look=true" }
if ($Trial) { $more += "-Pparadox.app.id=com.paradox.launcher.trial" }
if ($Trial -and $Games) { $more += "-Pparadox.games=$Games" }
if ($WithoutLooks) { $more += "-Pparadox.looks=false" }
if ($Own) { $more += "-Pparadox.own=true" }
if ($Only) { $more += @("--tests", $Only) }
& $gradleBat --project-dir $PSScriptRoot $task @more "-Dorg.gradle.jvmargs=-Xmx2048m -Djavax.net.ssl.trustStore=NONE -Djavax.net.ssl.trustStoreType=Windows-ROOT"
if ($LASTEXITCODE -ne 0) { throw "Gradle $task failed with exit code $LASTEXITCODE." }
if ($Test) { Write-Host "`nUnit tests passed." -ForegroundColor Green; return }
if ($Look) { Write-Host "`nNothing is cut off, hidden, too small or hard to read. Now look at the pictures: $PSScriptRoot\app\build\look" -ForegroundColor Green; return }

$apk = Join-Path $PSScriptRoot "app\build\outputs\apk\$variant\app-$variant.apk"
if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) { throw "Gradle did not produce $apk." }
$signing = Join-Path $PSScriptRoot "..\tools\launcher_signing.ps1"   # only the owner has it, a build of yours is signed by Gradle alone
if ($Release -and -not $Trial -and (Test-Path -LiteralPath $signing)) {
    . $signing
    if (Add-NewSigner $apk) { Write-Host "Signed with the new launcher key." }
}
if (-not $WithoutLooks -and (Test-Path -LiteralPath $looks)) {
    $names = ((Get-Content -LiteralPath $looks -Raw -Encoding UTF8 | ConvertFrom-Json).looks | ForEach-Object { $_.title }) -join ", "
    Write-Host "`nThe looks of real games are in it, with official pictures, letters, sounds and music: $names.`nDecide that before you publish it. Without them: -WithoutLooks" -ForegroundColor Yellow
}
if ($Own) { Write-Host "`nYour own build: it also starts what nobody signed. Never give it to other people." -ForegroundColor Yellow }
Write-Host "`nSUCCESS! Built APK: $apk" -ForegroundColor Green
