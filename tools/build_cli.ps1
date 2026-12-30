# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md

<#
.SYNOPSIS
  Build paradox.exe and ParadoxPacker.exe without your user name in them: Rust compiles source paths into panic
  messages, so the home folder is remapped to ~.
#>
$ErrorActionPreference = "Stop"
$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"
$oldFlags = $env:CARGO_ENCODED_RUSTFLAGS
Push-Location (Join-Path $PSScriptRoot "..\paradox")
try {
    $env:CARGO_ENCODED_RUSTFLAGS = "--remap-path-prefix=$env:USERPROFILE=~"
    cargo build --locked --release -p paradox-cli -p paradox-packer -j 6
    if ($LASTEXITCODE -ne 0) { throw "Could not build the tools." }
    $check = Join-Path $PSScriptRoot "private_check.py"   # only the owner has it
    if (Test-Path -LiteralPath $check) {
        python $check --files target\release\paradox.exe target\release\ParadoxPacker.exe
        if ($LASTEXITCODE -ne 0) { throw "Something private is in them." }
    }
} finally {
    $env:CARGO_ENCODED_RUSTFLAGS = $oldFlags
    Pop-Location
}
