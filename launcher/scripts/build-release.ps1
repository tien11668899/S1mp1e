# Build a release of the S1mp1e launcher, from checks to a signed installer. Nothing is committed, pushed or uploaded.
#
#   $env:S1MP1E_MSA_CLIENT_ID = '<S1mp1e Azure app id>'   # Microsoft sign-in as S1mp1e's own app (required)
#   powershell -File launcher\scripts\build-release.ps1
#
#   ... -Personal   builds without S1mp1e's own app id (PrismLauncher's public one, as the old launcher used) for a
#                   test install on this PC: the installer is NOT signed, so no S1mp1e launcher would auto-update to
#                   it. Never publish it.
#
# Steps: version from Cargo.toml -> glass-mods matches its signed manifest -> tests -> release exe (warnings are
# errors) -> THIRD-PARTY-NOTICES.txt -> worldconv.jar -> installer (Inno Setup) -> <installer>.sig with the
# developer's key (s1mp1e-sign update). Output: launcher\target-release\installer\.
# Keep this file ASCII: Windows PowerShell reads scripts as ANSI.

param([switch]$Personal)

$ErrorActionPreference = 'Stop'
$crate = Split-Path -Parent $PSScriptRoot
$repo = Split-Path -Parent $crate
$target = Join-Path $crate 'target-release'
$outDir = Join-Path $target 'installer'

function Step($text) { Write-Host ''; Write-Host "== $text" -ForegroundColor Cyan }
function Run($what, [scriptblock]$cmd) {
    & $cmd
    if ($LASTEXITCODE -ne 0) { throw "$what failed (exit $LASTEXITCODE)" }
}

# --- version (Cargo.toml is the one source)
$cargoToml = Get-Content (Join-Path $crate 'Cargo.toml') -Raw
$version = ([regex]'(?m)^version\s*=\s*"([^"]+)"').Match($cargoToml).Groups[1].Value
if (-not $version) { throw 'no version in Cargo.toml' }
Write-Host "S1mp1e launcher $version" -ForegroundColor Green

# --- the sign-in app
if (-not $env:S1MP1E_MSA_CLIENT_ID) {
    if (-not $Personal) {
        throw 'S1MP1E_MSA_CLIENT_ID is not set. A public release signs players in as S1mp1e''s own Azure app (see launcher\docs\release.md). Use -Personal only for a test build on this PC.'
    }
    Write-Warning 'personal build: Microsoft sign-in runs as PrismLauncher''s public app id; the installer will not be signed'
} elseif ($env:S1MP1E_MSA_CLIENT_ID -notmatch '^[0-9a-fA-F]{8}-([0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}$') {
    throw "S1MP1E_MSA_CLIENT_ID is not an Azure application id (a GUID): $env:S1MP1E_MSA_CLIENT_ID"
}

$env:CARGO_TARGET_DIR = $target
Push-Location $crate
try {
    # --- the signing tool, then the glass manifest the release relies on
    Step 'glass-mods matches its signed manifest'
    Run 'building s1mp1e-sign' { cargo build --release --bin s1mp1e-sign }
    $sign = Join-Path $target 'release\s1mp1e-sign.exe'
    Run 'glass manifest check' { & $sign verify (Join-Path $repo 'glass-mods') }
    $dirty = git -C $repo status --porcelain -- glass-mods
    $tracked = git -C $repo ls-files -- glass-mods/manifest.json glass-mods/manifest.json.sig
    if ($dirty -or -not $tracked) {
        Write-Warning 'glass-mods (manifest.json, manifest.json.sig, jars) is not committed: commit and push it to main BEFORE publishing, or players get no liquid glass'
    }

    # --- tests and lints
    Step 'tests'
    Run 'cargo test' { cargo test --release }
    Step 'clippy'
    # probed through cmd: in Windows PowerShell a redirected native error line would stop the script
    cmd /c "cargo clippy --version >nul 2>&1"
    if ($LASTEXITCODE -eq 0) {
        Run 'cargo clippy' { cargo clippy --release --all-targets -- -D warnings }
    } else {
        Write-Warning 'clippy is not installed for this toolchain (rustup component add clippy): lints not checked'
    }

    # --- the release exe: no devtools, warnings are errors
    Step 'release build'
    $env:RUSTFLAGS = '-D warnings'
    try { Run 'cargo build' { cargo build --release --bin s1mp1e } } finally { Remove-Item Env:RUSTFLAGS }
    $exe = Join-Path $target 'release\s1mp1e.exe'
    if (-not (Test-Path $exe)) { throw "no $exe" }
} finally {
    Pop-Location
}

# --- licence notices
Step 'third-party notices'
$notices = Join-Path $target 'THIRD-PARTY-NOTICES.txt'
& (Join-Path $PSScriptRoot 'third-party-notices.ps1') -Out $notices

# --- the world converter
Step 'world converter'
$worldconv = Join-Path $repo 'tools\worldconv\build\worldconv.jar'
if (-not (Test-Path $worldconv)) {
    $wc = Join-Path $repo 'tools\worldconv\build.ps1'
    if (-not (Test-Path $wc)) { throw 'tools\worldconv\build.ps1 not found' }
    & $wc
    if (-not (Test-Path $worldconv)) { throw 'the world converter build produced no worldconv.jar' }
}
Write-Host $worldconv

# --- installer
Step 'installer'
$iscc = @("$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe", "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe", "$env:ProgramFiles\Inno Setup 6\ISCC.exe") |
    Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $iscc) { throw 'ISCC.exe (Inno Setup 6) not found' }
New-Item -ItemType Directory -Force $outDir | Out-Null
$iss = Join-Path $crate 'installer\S1mp1e.iss'
Run 'ISCC' { & $iscc /Q "/DVersion=$version" "/DExe=$exe" "/DNotices=$notices" "/DWorldconv=$worldconv" "/DOutDir=$outDir" $iss }
$setup = Join-Path $outDir "S1mp1e-Setup-$version.exe"
if (-not (Test-Path $setup)) { throw "no installer at $setup" }

# --- the developer's signature (the launcher's updater runs an installer only with it)
if ($Personal) {
    Write-Warning 'personal build: not signed'
} else {
    Step 'signature'
    Run 's1mp1e-sign update' { & $sign update $setup $version }
}

$hash = (Get-FileHash $setup -Algorithm SHA256).Hash.ToLower()
Write-Host ''
Write-Host "OK  $setup  ($([math]::Round((Get-Item $setup).Length / 1MB, 1)) MB)" -ForegroundColor Green
Write-Host "    sha256 $hash"
if (-not $Personal) {
    Write-Host ''
    Write-Host 'To publish (launcher\docs\release.md): push glass-mods to main first, then a GitHub release tagged'
    Write-Host "v$version with BOTH files: S1mp1e-Setup-$version.exe and S1mp1e-Setup-$version.exe.sig"
}
