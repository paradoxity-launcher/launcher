# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md

# What the other scripts here need to build for phones: . "$PSScriptRoot\ndk.ps1"
if (-not $Ndk) { $Ndk = (Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\ndk" -Directory | Where-Object Name -Match '^[0-9]+(\.[0-9]+)+$' | Sort-Object { [version]$_.Name } | Select-Object -Last 1).FullName }
if (-not $Ndk -or -not (Test-Path $Ndk)) { throw 'No NDK found. Install it in the Android Studio SDK Manager, or pass -Ndk.' }
$env:ANDROID_NDK_HOME = $Ndk
$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"

function Find-Tool([string]$name) {
    $found = Get-Command $name -ErrorAction SilentlyContinue
    if ($found) { return $found.Source }
    $places = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\2022", "$env:ProgramFiles\Microsoft Visual Studio\2022", "$env:LOCALAPPDATA\Android\Sdk\cmake"
    $file = $places | Where-Object { Test-Path $_ } | ForEach-Object { Get-ChildItem $_ -Recurse -Filter "$name.exe" -ErrorAction SilentlyContinue } | Select-Object -First 1
    if (-not $file) { throw "$name was not found. Install CMake and Ninja." }
    $file.FullName
}

function Invoke-Tool([string]$tool, [string[]]$with) {
    & $tool $with
    if ($LASTEXITCODE -ne 0) { throw "$(Split-Path -Leaf $tool) stopped with $LASTEXITCODE" }
}

# Builds the folder $from into $into for arm64 phones, with these extra definitions.
function Invoke-PhoneBuild([string]$from, [string]$into, [string[]]$with = @()) {
    $cmake = Find-Tool 'cmake'
    Invoke-Tool $cmake (@('-S', $from, '-B', $into, '-G', 'Ninja', "-DCMAKE_MAKE_PROGRAM=$(Find-Tool 'ninja')",
        "-DCMAKE_TOOLCHAIN_FILE=$Ndk\build\cmake\android.toolchain.cmake", '-DANDROID_ABI=arm64-v8a', '-DANDROID_PLATFORM=28', '-DCMAKE_BUILD_TYPE=Release') + $with)
    Invoke-Tool $cmake @('--build', $into)
}
