# Rebuilds the webcam DLL that PCRemote.exe carries (only needed after changing vcam/).
$ErrorActionPreference = 'Stop'
$env:CARGO_TARGET_DIR = Join-Path $PSScriptRoot 'target\vcam'
Push-Location (Join-Path $PSScriptRoot 'vcam')
try { cargo build --release } finally { Pop-Location }
New-Item -ItemType Directory -Force (Join-Path $PSScriptRoot 'assets') | Out-Null
Copy-Item (Join-Path $env:CARGO_TARGET_DIR 'release\PCRemoteCam.dll') (Join-Path $PSScriptRoot 'assets\PCRemoteCam.dll') -Force
