# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md

<#
Remakes resources/feed-fixture (the feed UpdateTest reads) with the publisher tool and the
Android SDK's own build tools, so the launcher's Kotlin readers are tested against real output:

- a new fixture feed key signs site/feed.json; only its public half is kept (fixture.pub);
- fixture_game: the two packs already in the fixture are published again (1.0, then 1.1);
- the launcher: three small APKs built with aapt2, aapt, zipalign and apksigner, signed with
  throwaway keystores:
    launcher-v1.apk          versionCode 1, signed with key A (v2 only, like a Gradle build)
    v2 (in site/launcher/)   versionCode 2, new classes.dex, key A (v2 + v3)
    launcher-other-cert.apk  versionCode 3, key B

Keys and keystores live in a temp folder that is deleted at the end: nothing private is kept.

    .\make_feed_fixture.ps1 [-Paradox <paradox.exe>]
#>
param([string]$Paradox)
$ErrorActionPreference = "Stop"

$fixture = Join-Path $PSScriptRoot "resources\feed-fixture"
$repo = (Resolve-Path (Join-Path $PSScriptRoot "..\..\..\..")).Path
if (-not $Paradox) {
    # The newer of the release and debug builds.
    $Paradox = @("paradox\target\release\paradox.exe", "paradox\target\debug\paradox.exe") |
        ForEach-Object { Join-Path $repo $_ } | Where-Object { Test-Path -LiteralPath $_ } |
        Sort-Object { (Get-Item -LiteralPath $_).LastWriteTime } | Select-Object -Last 1
}
if (-not $Paradox) { throw "paradox.exe not found: cargo build -p paradox-cli in paradox\, or pass -Paradox." }

$sdk = $env:ANDROID_HOME
$localProps = Join-Path $repo "android-app\local.properties"
if (-not $sdk -and (Test-Path -LiteralPath $localProps)) {
    $line = Get-Content -LiteralPath $localProps | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
    if ($line) { $sdk = ($line -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\' }
}
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$bt = Get-ChildItem (Join-Path $sdk "build-tools") -Directory | Sort-Object { [version]$_.Name } | Select-Object -Last 1 -ExpandProperty FullName
$androidJar = Get-ChildItem (Join-Path $sdk "platforms") -Directory | Where-Object { Test-Path (Join-Path $_.FullName "android.jar") } |
    Sort-Object { [int]($_.Name -replace '\D', '') } | Select-Object -Last 1 | ForEach-Object { Join-Path $_.FullName "android.jar" }
$keytool = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\keytool.exe" } else { (Get-Command keytool).Source }

# Native tools write notes to stderr; only the exit code counts.
function Invoke-Native([string]$Exe, [string[]]$ToolArgs) {
    $old = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $Exe @ToolArgs | Out-Host
    $code = $LASTEXITCODE
    $ErrorActionPreference = $old
    if ($code -ne 0) { throw "$Exe failed ($code): $($ToolArgs -join ' ')" }
}

function Write-Noise([string]$Path, [int]$Seed, [int]$Length) {
    $bytes = New-Object byte[] $Length
    (New-Object System.Random $Seed).NextBytes($bytes)
    New-Item -ItemType Directory -Force (Split-Path $Path) | Out-Null
    [System.IO.File]::WriteAllBytes($Path, $bytes)
}

# A launcher APK: manifest (aapt2), classes.dex stored and a native library deflated (aapt add),
# aligned and signed like the Gradle build.
function New-LauncherApk([string]$Out, [int]$Code, [int]$DexSeed, [int]$DexLength, [string]$Keystore, [bool]$V3, [bool]$WithLib) {
    $dir = Join-Path $work "apk$Code-$DexSeed"
    New-Item -ItemType Directory -Force $dir | Out-Null
    $manifest = Join-Path $dir "AndroidManifest.xml"
    Set-Content -LiteralPath $manifest -Encoding ASCII -Value @"
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.paradox.launcher">
    <application android:label="Paradoxity Launcher fixture" />
</manifest>
"@
    $base = Join-Path $dir "base.apk"
    Invoke-Native (Join-Path $bt "aapt2.exe") @("link", "-o", $base, "-I", $androidJar, "--manifest", $manifest,
        "--version-code", "$Code", "--version-name", "1.$($Code - 1)-fixture", "--min-sdk-version", "28", "--target-sdk-version", "34")
    $files = Join-Path $dir "files"
    Write-Noise (Join-Path $files "classes.dex") $DexSeed $DexLength
    $add = @("classes.dex")
    if ($WithLib) {
        Write-Noise (Join-Path $files "lib\arm64-v8a\libfixture.so") 4242 96000
        New-Item -ItemType Directory -Force (Join-Path $files "assets") | Out-Null
        Set-Content -LiteralPath (Join-Path $files "assets\notes.txt") -Encoding ASCII -Value ("Fixture assets, the same in every build.`n" * 40)
        $add += @("lib/arm64-v8a/libfixture.so", "assets/notes.txt")
    }
    Push-Location $files
    try { Invoke-Native (Join-Path $bt "aapt.exe") (@("add", "-0", "dex", $base) + $add) } finally { Pop-Location }
    $aligned = Join-Path $dir "aligned.apk"
    Invoke-Native (Join-Path $bt "zipalign.exe") @("-p", "-f", "4", $base, $aligned)
    Invoke-Native (Join-Path $bt "apksigner.bat") @("sign", "--ks", $Keystore, "--ks-pass", "pass:fixture", "--key-pass", "pass:fixture",
        "--ks-key-alias", "fixture", "--min-sdk-version", "28", "--v3-signing-enabled", "$($V3.ToString().ToLower())", "--out", $Out, $aligned)
}

$work = Join-Path ([System.IO.Path]::GetTempPath()) ("paradox-fixture-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force $work | Out-Null
try {
    $oldSite = Join-Path $fixture "site"
    $v1Pack = Join-Path $fixture "installed-v1.paradox"
    $v2Pack = Get-ChildItem (Join-Path $oldSite "games\fixture_game") -Filter "*.paradox" | Select-Object -First 1 -ExpandProperty FullName
    Copy-Item -LiteralPath $v2Pack (Join-Path $work "fixture-1.1.paradox")

    foreach ($k in @("a", "b")) {
        Invoke-Native $keytool @("-genkeypair", "-keystore", (Join-Path $work "$k.jks"), "-storetype", "PKCS12", "-storepass", "fixture",
            "-keypass", "fixture", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048", "-validity", "3650", "-dname", "CN=Paradox Fixture $k")
    }
    $v1Apk = Join-Path $work "launcher-v1.apk"
    $v2Apk = Join-Path $work "launcher-v2.apk"
    $otherApk = Join-Path $work "launcher-other-cert.apk"
    New-LauncherApk $v1Apk 1 1 40000 (Join-Path $work "a.jks") $false $true
    New-LauncherApk $v2Apk 2 2 44000 (Join-Path $work "a.jks") $true $true
    New-LauncherApk $otherApk 3 3 4000 (Join-Path $work "b.jks") $false $false

    $key = Join-Path $work "fixture.key"
    $site = Join-Path $work "site"
    Invoke-Native $Paradox @("feed", "keygen", "-o", $key)
    Invoke-Native $Paradox @("feed", "publish", $v1Pack, "--site", $site, "--key", $key)
    Invoke-Native $Paradox @("feed", "publish", (Join-Path $work "fixture-1.1.paradox"), "--site", $site, "--key", $key, "--notes", "New code", "--keep-packs", "0")
    Invoke-Native $Paradox @("feed", "publish-apk", $v1Apk, "--site", $site, "--key", $key)
    Invoke-Native $Paradox @("feed", "publish-apk", $v2Apk, "--site", $site, "--key", $key, "--notes", "Faster start", "--keep-packs", "0")

    Remove-Item -Recurse -Force $oldSite
    Copy-Item -Recurse $site $oldSite
    Copy-Item -LiteralPath (Join-Path $work "fixture.pub") (Join-Path $fixture "fixture.pub") -Force
    Copy-Item -LiteralPath $v1Apk (Join-Path $fixture "launcher-v1.apk") -Force
    Copy-Item -LiteralPath $otherApk (Join-Path $fixture "launcher-other-cert.apk") -Force
    Write-Host "Fixture remade in $fixture (the feed key and keystores were deleted)." -ForegroundColor Green
} finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
