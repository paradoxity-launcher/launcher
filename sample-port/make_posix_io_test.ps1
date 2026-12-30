# SPDX-License-Identifier: MIT
# Copyright 2026 Paradoxity and contributors

# Stages and packs the plain-libc file access test port (posix_io_test.cpp).
# Writes the same deterministic data the port regenerates to check every byte it reads.
param(
    [Parameter(Mandatory = $true)][string]$Library,   # built libposix_io_test_port.so
    [string]$StageDirectory = (Join-Path $PSScriptRoot "build\device-fixtures\posix_io_test"),
    [string]$OutputFile = (Join-Path $PSScriptRoot "build\device-fixtures\posix_io_test.paradox"),
    [string]$Profile = "lossless"
)

$ErrorActionPreference = "Stop"

Add-Type -TypeDefinition @'
using System;
using System.Globalization;
using System.Text;

public static class PosixIoTestData {
    static ulong Next(ref ulong state) {
        unchecked {
            ulong z = (state += 0x9E3779B97F4A7C15UL);
            z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9UL;
            z = (z ^ (z >> 27)) * 0x94D049BB133111EBUL;
            return z ^ (z >> 31);
        }
    }

    public static byte[] Noise(int size) {
        var output = new byte[size];
        ulong state = 1;
        for (int i = 0; i < size; i += 8) {
            ulong v = Next(ref state);
            for (int b = 0; b < 8 && i + b < size; b++) output[i + b] = (byte)(v >> (8 * b));
        }
        return output;
    }

    public static string Script(int lines) {
        var text = new StringBuilder();
        ulong state = 2;
        for (int i = 0; i < lines; i++) {
            ulong value = Next(ref state) % 100000UL;
            text.Append("entry ").Append(i.ToString("D6", CultureInfo.InvariantCulture))
                .Append(" = ").Append(value.ToString(CultureInfo.InvariantCulture)).Append('\n');
        }
        return text.ToString();
    }
}
'@

if (Test-Path -LiteralPath $StageDirectory) { Remove-Item -LiteralPath $StageDirectory -Recurse -Force }
$libDir = Join-Path $StageDirectory "lib\arm64-v8a"
New-Item -ItemType Directory -Force -Path $libDir, (Join-Path $StageDirectory "data\text"), (Join-Path $StageDirectory "data\sub\deeper") | Out-Null

$ascii = New-Object System.Text.ASCIIEncoding
[IO.File]::WriteAllBytes((Join-Path $StageDirectory "data\noise.bin"), [PosixIoTestData]::Noise(3000000))
[IO.File]::WriteAllText((Join-Path $StageDirectory "data\text\script.txt"), [PosixIoTestData]::Script(60000), $ascii)
[IO.File]::WriteAllText((Join-Path $StageDirectory "data\sub\a.cfg"), "alpha=1`n", $ascii)
[IO.File]::WriteAllText((Join-Path $StageDirectory "data\sub\deeper\b.cfg"), "beta=2`n", $ascii)
Copy-Item -LiteralPath $Library -Destination (Join-Path $libDir "libposix_io_test_port.so")
Copy-Item -LiteralPath (Join-Path $PSScriptRoot "posix-io-test.port.json") -Destination (Join-Path $StageDirectory "port.json")

$gpackExe = Join-Path $PSScriptRoot "..\paradox\target\release\paradox.exe"
& $gpackExe pack $StageDirectory -o $OutputFile --profile $Profile
if ($LASTEXITCODE -ne 0) { throw "Could not pack the test port." }
& $gpackExe inspect $OutputFile
if ($LASTEXITCODE -ne 0) { throw "Could not inspect the test port." }
