# Builds the Windows Credential Provider DLL (PairUpCredProv.dll) used for
# NectarLink-style fingerprint unlock on the Windows lock screen.
$ErrorActionPreference = 'Stop'
$env:CARGO_TARGET_DIR = Join-Path $PSScriptRoot 'target\credprov'
Push-Location (Join-Path $PSScriptRoot 'credprov')
try { cargo build --release } finally { Pop-Location }
New-Item -ItemType Directory -Force (Join-Path $PSScriptRoot 'assets') | Out-Null
Copy-Item (Join-Path $env:CARGO_TARGET_DIR 'release\PairUpCredProv.dll') (Join-Path $PSScriptRoot 'assets\PairUpCredProv.dll') -Force
