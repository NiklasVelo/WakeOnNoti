<#
.SYNOPSIS
    Build, sign and publish a WakeOnNoti release.

.DESCRIPTION
    Releases only a clean, tested state. Before the version is written and the APK built:
    "git fetch --tags origin" (release tags are made on GitHub), then the branch
    must be main, the working tree clean, main == origin/main (commit AND push
    first), the version not tagged yet, the unit tests green and lint without
    errors. After that:

    1. Optionally bumps VERSION (-Bump patch|minor|major, or -Version x.y.z).
    2. Builds the signed release APK (key from %APPDATA%\Secrets\WakeOnNoti\.env)
       and checks again that branch, tree and origin/main are still as tested.
    3. Commits it as release/WakeOnNoti.apk - the always-current download link -
       with CHANGELOG.md, where what stood under "Unreleased" now stands under
       the version, pushes, and creates the GitHub release vX.Y.Z with the APK
       attached.
    4. Only then writes release/version.json and pushes it. That manifest is
       what installed apps poll (Updater.kt), so it goes live last: no app can
       ever be offered a version whose APK is not downloadable yet.

    Refuses to run without the release key: a debug-signed APK cannot update
    existing installs, and users would have to uninstall - losing their rules.

    Every release needs a note, shown on GitHub and in the app's update panel:
    -Notes, or else the "## Unreleased" section of CHANGELOG.md (or a "## x.y.z"
    section written for this version already). Without one the script stops
    before the tests, and nothing is built or uploaded.

.PARAMETER Notes
    The release note, plain text. Left out: taken from CHANGELOG.md.

.PARAMETER DryRun
    Runs the checks and stops: VERSION stays, no release APK, nothing published.

.PARAMETER NoPush
    Checks and builds, uploads nothing. Leaves VERSION and release/ changed.

.PARAMETER SkipTestsAndLint
    Emergencies only: releases without running unit tests and lint, with a loud
    warning. The git checks cannot be skipped.

.EXAMPLE
    powershell -File scripts\publish.ps1 -Bump patch -Notes "Fixes the cooldown field"

.EXAMPLE
    powershell -File scripts\publish.ps1 -Bump minor
    # the note is what CHANGELOG.md has under "Unreleased"

.EXAMPLE
    powershell -File scripts\publish.ps1 -Bump patch -DryRun
#>
# CmdletBinding: a mistyped switch (say --dry-run) must stop the script, not be
# ignored and publish for real
[CmdletBinding(PositionalBinding = $false)]
param(
    [ValidateSet("none", "patch", "minor", "major")][string]$Bump = "none",
    [string]$Version,
    [string]$Notes = "",
    [switch]$DryRun,
    [switch]$NoPush,
    [switch]$SkipTestsAndLint
)
$ErrorActionPreference = "Stop"
$repo = Split-Path $PSScriptRoot -Parent
Set-Location $repo
$utf8 = New-Object System.Text.UTF8Encoding($false)  # no BOM: org.json rejects one

function Run([string]$exe, [string[]]$argv) {
    & $exe @argv
    if ($LASTEXITCODE -ne 0) { throw "$exe $($argv -join ' ') failed ($LASTEXITCODE)" }
}

# Releases come from main only, with nothing uncommitted, and level with origin/main.
# $allowed: files this script has changed itself by then.
function Assert-ReleaseState([string[]]$allowed = @()) {
    $branch = & git symbolic-ref --quiet --short HEAD
    if ($branch -cne "main") {
        $on = if ($branch) { "branch '$branch'" } else { "a detached HEAD" }
        throw "Releases are made from main only, this is $on."
    }
    $dirty = @(Run git @("status", "--porcelain", "--untracked-files=normal") |
        Where-Object { $allowed -cnotcontains $_.Substring(3) })
    if ($dirty) { throw "The working tree is not clean. Commit or stash first, the APK must match committed source:`n$($dirty -join "`n")" }
    $behind, $ahead = (Run git @("rev-list", "--left-right", "--count", "refs/remotes/origin/main...HEAD")) -split '\s+'
    if ($behind -ne "0" -or $ahead -ne "0") {
        throw "main and origin/main differ: main is $ahead commit(s) ahead and $behind behind. Push or pull first."
    }
}

# The text under the "## $name ..." heading of CHANGELOG.md ($text with LF line ends),
# up to the next "## ". Nothing ($null) if there is no such heading.
function Get-ChangelogSection([string]$text, [string]$name) {
    $m = [regex]::Match($text, "(?ms)^## $([regex]::Escape($name))(?![\w.-])[^\n]*(.*?)(?=^## |\z)")
    if ($m.Success) { $m.Groups[1].Value.Trim() }
}

function Write-SkipWarning {
    Write-Host ("!" * 78) -ForegroundColor Red
    Write-Warning "-SkipTestsAndLint: unit tests and lint did NOT run. This build is UNTESTED."
    Write-Warning "For emergencies only. Catch up: gradlew :app:testDebugUnitTest :app:lintDebug"
    Write-Host ("!" * 78) -ForegroundColor Red
}

# --- preconditions
$envFile = Join-Path $env:APPDATA "Secrets\WakeOnNoti\.env"
if (-not (Test-Path $envFile) -or -not (Select-String -Path $envFile -Pattern "^WAKEONNOTI_KEYSTORE=" -Quiet)) {
    throw "No release key in $envFile - see README 'Building'."
}
if (-not $env:JAVA_HOME) {
    $jdk = Get-ChildItem "C:\Program Files\Microsoft\jdk-17*" -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
}
# first, so that the checks below see the real origin/main and every released tag
Run git @("fetch", "--tags", "origin")
Assert-ReleaseState
$tested = Run git @("rev-parse", "HEAD")

# --- version
$v = (Get-Content VERSION -Raw).Trim()
if ($Version) { $v = $Version }
elseif ($Bump -ne "none") {
    $p = $v.Split(".") | ForEach-Object { [int]$_ }
    # parentheses required: in PowerShell "," binds tighter than "+", so
    # `$p[0], $p[1], $p[2] + 1` appends a fourth part (0.1.0.1) instead of adding
    switch ($Bump) {
        "major" { $p = @(($p[0] + 1), 0, 0) }
        "minor" { $p = @($p[0], ($p[1] + 1), 0) }
        "patch" { $p = @($p[0], $p[1], ($p[2] + 1)) }
    }
    $v = $p -join "."
}
if ($v -notmatch '^\d+\.\d+\.\d+$') { throw "version '$v' is not x.y.z" }
& git rev-parse -q --verify "refs/tags/v$v" *> $null
if ($LASTEXITCODE -eq 0) { throw "v$v is already released - bump the version" }
Write-Host "== WakeOnNoti $v" -ForegroundColor Cyan

# --- release note: -Notes, else CHANGELOG.md. Before the tests, which take minutes.
$changelogFile = Join-Path $repo "CHANGELOG.md"
$changelog = [IO.File]::ReadAllText($changelogFile)  # UTF-8; Get-Content would read it as ANSI
$eol = if ($changelog.Contains("`r`n")) { "`r`n" } else { "`n" }
$changelog = $changelog.Replace("`r`n", "`n")
$unreleased = Get-ChangelogSection $changelog "Unreleased"
$section = Get-ChangelogSection $changelog $v
if ($section -and $unreleased) {
    throw "CHANGELOG.md has a section for $v and entries under 'Unreleased', nothing was built or published. Put them into one."
}
if ([string]::IsNullOrWhiteSpace($Notes)) {
    $Notes = if ($section) { $section } else { $unreleased }
    # the app shows the note as plain text: a wrapped bullet becomes one line again
    $Notes = $Notes -replace '\n[ \t]+(?![ \t]|[-*] )', ' '
}
$Notes = $Notes.Replace("`r`n", "`n").Trim()
if (-not $Notes) {
    throw "No release note for $v, nothing was built or published. Pass -Notes `"what changed`", or write it into CHANGELOG.md under '## Unreleased' (commit and push first)."
}
if ($null -eq $section -and $null -eq $unreleased) {
    throw "CHANGELOG.md has no '## Unreleased' heading, nothing was built or published. Add it above the newest version."
}
Write-Host "== release note" -ForegroundColor Cyan
Write-Host $Notes

# --- unit tests + lint
if ($SkipTestsAndLint) {
    Write-SkipWarning
} else {
    Write-Host "== unit tests" -ForegroundColor Cyan
    # --rerun: really run them, do not accept "up to date" from an earlier build
    & .\gradlew.bat ":app:testDebugUnitTest" "--rerun" "--console=plain"
    if ($LASTEXITCODE -ne 0) { throw "Unit tests failed, nothing was built or published. Report: app\build\reports\tests\testDebugUnitTest\index.html" }
    Write-Host "== lint" -ForegroundColor Cyan
    & .\gradlew.bat ":app:lintDebug" "--console=plain"
    if ($LASTEXITCODE -ne 0) { throw "Lint failed, nothing was built or published. Report: app\build\reports\lint-results-debug.html" }
}

if ($DryRun) {
    if ($SkipTestsAndLint) { Write-SkipWarning }
    Write-Host "== dry run: v$v passed the checks that ran - VERSION untouched, no release APK, nothing published" -ForegroundColor Yellow
    exit 0
}

# --- build + verify the signature
# VERSION is written only now. If anything fails up to the commit it is put back, so
# the tree stays clean and the same command can simply run again.
$versionFile = Join-Path $repo "VERSION"
$versionBefore = [IO.File]::ReadAllText($versionFile)
$readyToCommit = $false
try {
    [IO.File]::WriteAllText($versionFile, "$v`n", $utf8)
    Run ".\gradlew.bat" @(":app:assembleRelease", "--console=plain", "-q")
    $built = "app\build\outputs\apk\release\app-release.apk"
    $sdkLine = Get-Content local.properties | Where-Object { $_ -match '^sdk\.dir=' }
    $sdk = ($sdkLine -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\'
    $apksigner = Get-ChildItem (Join-Path $sdk "build-tools") -Directory | Sort-Object Name -Descending |
        ForEach-Object { Join-Path $_.FullName "apksigner.bat" } | Where-Object { Test-Path $_ } | Select-Object -First 1
    $certs = & $apksigner verify --print-certs $built
    if ($LASTEXITCODE -ne 0 -or -not ($certs -match "CN=WakeOnNoti")) { throw "APK is not signed with the WakeOnNoti release key:`n$certs" }

    # tests and build take minutes: still the same commit, still clean, origin not moved?
    Run git @("fetch", "--tags", "origin")
    Assert-ReleaseState @("VERSION")
    if ((Run git @("rev-parse", "HEAD")) -ne $tested) { throw "main moved while checking and building, run again." }
    $readyToCommit = $true
} finally {
    if (-not $readyToCommit) { [IO.File]::WriteAllText($versionFile, $versionBefore, $utf8) }
}

New-Item -ItemType Directory -Force release | Out-Null
Copy-Item $built release\WakeOnNoti.apk -Force
$asset = "app\build\outputs\apk\release\WakeOnNoti-$v.apk"
Copy-Item $built $asset -Force
$sha = (Get-FileHash release\WakeOnNoti.apk -Algorithm SHA256).Hash.ToLower()
$size = (Get-Item release\WakeOnNoti.apk).Length
Write-Host "   $([math]::Round($size / 1MB, 2)) MB  sha256 $sha"

if ($NoPush) {
    if ($SkipTestsAndLint) { Write-SkipWarning }
    Write-Host "== built only (-NoPush): release\WakeOnNoti.apk" -ForegroundColor Yellow
    exit 0
}

# --- 1: the APK, then the GitHub release that hosts it
# What stood under "Unreleased" is this version's from now on, so that the next release
# cannot take it for its own note. Nothing there: the -Notes go in instead.
if ($null -eq $section) {
    $head = "## Unreleased`n`n## $v - $((Get-Date).ToUniversalTime().ToString('yyyy-MM-dd'))"
    if (-not $unreleased) { $head += "`n`n$Notes" }
    # a script block as the replacement: "$1" and the like in a note stay as they are
    $changelog = ([regex]'(?m)^## Unreleased(?![\w.-])[^\n]*').Replace($changelog, { $head }, 1)
    [IO.File]::WriteAllText($changelogFile, $changelog.Replace("`n", $eol), $utf8)
}
Run git @("add", "VERSION", "release/WakeOnNoti.apk", "CHANGELOG.md")
Run git @("commit", "-q", "-m", "Release $v")
$commit = (& git rev-parse HEAD).Trim()
Run git @("push", "-q")
$body = "$Notes`n`nInstall: download **WakeOnNoti-$v.apk** below. Already installed? The app offers this update itself - your rules and settings are kept."
# from a file: Windows PowerShell breaks an argument that has double quotes in it
$bodyFile = Join-Path $repo "app\build\outputs\apk\release\release-notes.md"
[IO.File]::WriteAllText($bodyFile, $body, $utf8)
Run gh @("release", "create", "v$v", $asset, "--title", "WakeOnNoti $v", "--notes-file", $bodyFile, "--target", "main")

# --- 2: the manifest goes live last
# Download URLs, tried in order by the app. raw.githubusercontent.com comes first and is
# pinned to the release commit (immutable, no CDN staleness): github.com and its release
# assets have no IPv6 address, so on IPv6-only mobile data they do not resolve at all
# ("Unable to resolve host github.com"), while the manifest host does. "url" is what
# 0.1.0/0.1.1 clients read; newer ones read "urls".
$raw = "https://raw.githubusercontent.com/NiklasVelo/WakeOnNoti/$commit/release/WakeOnNoti.apk"
$manifest = [ordered]@{
    version     = $v
    file        = "WakeOnNoti.apk"
    url         = $raw
    urls        = @($raw, "https://github.com/NiklasVelo/WakeOnNoti/releases/download/v$v/WakeOnNoti-$v.apk")
    sha256      = $sha
    size        = $size
    notes       = $Notes
    released_at = (Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ")
}
[IO.File]::WriteAllText((Join-Path $repo "release\version.json"), ($manifest | ConvertTo-Json) + "`n", $utf8)
Run git @("add", "release/version.json")
Run git @("commit", "-q", "-m", "Publish $v to the update channel")
Run git @("push", "-q")
if ($SkipTestsAndLint) { Write-SkipWarning }
Write-Host "== published $v - installed apps will offer it within a few hours (or on 'Check for updates')" -ForegroundColor Green
