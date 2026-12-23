# Builds PairUp.exe (and with -Cam also the camera DLL) for a release: without the path of the
# user folder, which the compiler otherwise writes into the file.
param([switch]$Cam)
$ErrorActionPreference = 'Stop'
$cargo = if ($env:CARGO_HOME) { $env:CARGO_HOME } else { Join-Path $env:USERPROFILE '.cargo' }
# The unit separator keeps folders with spaces in one piece.
$env:CARGO_ENCODED_RUSTFLAGS = "--remap-path-prefix=$cargo=cargo", "--remap-path-prefix=$env:USERPROFILE=home" -join [char]0x1f
if ($Cam) { & (Join-Path $PSScriptRoot 'build-cam.ps1') }
$env:CARGO_TARGET_DIR = Join-Path $PSScriptRoot 'target'
Push-Location $PSScriptRoot
try { cargo build --release; if ($LASTEXITCODE) { throw 'Build failed' } } finally { Pop-Location }
$exe = Join-Path $PSScriptRoot 'target\release\PairUp.exe'
if ([Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes($exe)).Contains($env:USERPROFILE)) { throw 'The user folder is still in the exe' }
Write-Output "Built $exe"
