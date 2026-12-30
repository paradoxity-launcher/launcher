# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md

# Makes one pack of our own sample game, Coin Run, with its look: to try the launcher without anybody else's game.
#   powershell -ExecutionPolicy Bypass -File tools\pack_sample.ps1 -Out coin_run.paradox [-Key publisher.key]
# Without -Key only a developer build of the launcher runs it.
param([Parameter(Mandatory = $true)][string]$Out, [string]$Key = '', [string]$Ndk = $env:ANDROID_NDK_HOME)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. "$PSScriptRoot\ndk.ps1"
$build = "$root\sample-port\build\phone"
$game = "$root\sample-port\build\coin_run"
Invoke-PhoneBuild "$root\sample-port" $build

if (Test-Path $game) { Remove-Item $game -Recurse -Force }
New-Item -ItemType Directory -Force "$game\lib\arm64-v8a", "$game\look" | Out-Null
$strip = Get-ChildItem "$Ndk\toolchains\llvm\prebuilt" -Recurse -Filter 'llvm-strip.exe' | Select-Object -First 1
Invoke-Tool $strip.FullName @('-o', "$game\lib\arm64-v8a\libdemo_game.so", "$build\libdemo_game.so")
Copy-Item "$root\sample-port\demo-game.port.json" "$game\port.json"
Copy-Item "$root\tools\skin\samples\lighthouse\*" "$game\look"

$paradox = @('run', '-q', '--release', '--manifest-path', "$root\paradox\Cargo.toml", '--bin', 'paradox', '--')
Invoke-Tool 'cargo' ($paradox + @('pack', $game, '-o', $Out))
if ($Key) { Invoke-Tool 'cargo' ($paradox + @('feed', 'sign', $Out, '--key', $Key)) }
