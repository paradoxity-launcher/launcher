# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md

# Builds the native host with libparadox_core for phones and puts it into the app (jniLibs).
#   powershell -ExecutionPolicy Bypass -File tools\build_host.ps1 [-HostOnly]
# -HostOnly keeps the Rust library as it is: enough when only native-host changed.
# Nothing is put into the app when a library names this computer's user, home folder or computer.
param([switch]$HostOnly, [string]$Ndk = $env:ANDROID_NDK_HOME)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. "$PSScriptRoot\ndk.ps1"

if (-not $HostOnly) {
    # Rust writes the folders of its crates into panic messages: without this they name the user.
    $env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = "--remap-path-prefix=$env:USERPROFILE=~"
    Push-Location "$root\paradox"
    try { Invoke-Tool 'cargo' @('ndk', '-t', 'arm64-v8a', '--platform', '28', 'build', '--locked', '--release', '-p', 'paradox-core') } finally { Pop-Location }
}

$core = "$root\paradox\target\aarch64-linux-android\release\libparadox_core.a"
$staged = "$root\native-host\build-phone\staged"
Invoke-PhoneBuild "$root\native-host" "$root\native-host\build-phone" @("-DPARADOX_CORE_LIB=$core", "-DAURORA_JNILIBS_DIR=$staged")

# Names as bytes and as UTF-16, whatever their case.
$latin = [Text.Encoding]::GetEncoding(28591)
$names = $env:USERNAME, $env:COMPUTERNAME, (Split-Path -Leaf $env:USERPROFILE) | Where-Object { $_ -and $_.Length -ge 3 } | Select-Object -Unique
$libs = Get-ChildItem $staged -Filter '*.so'
foreach ($lib in $libs) {
    $text = $latin.GetString([IO.File]::ReadAllBytes($lib.FullName))
    foreach ($name in $names) {
        $wide = $latin.GetString([Text.Encoding]::Unicode.GetBytes($name))
        if ($text.IndexOf($name, [StringComparison]::OrdinalIgnoreCase) -ge 0 -or $text.IndexOf($wide, [StringComparison]::OrdinalIgnoreCase) -ge 0) {
            throw "$($lib.Name) names this computer or its user. It was not put into the app. Run this without -HostOnly."
        }
    }
}
$place = "$root\android-app\app\src\main\jniLibs\arm64-v8a"
New-Item -ItemType Directory -Force $place | Out-Null
Copy-Item $libs.FullName $place -Force
"Done: $($libs.Count) libraries are in the app, and none names you."
