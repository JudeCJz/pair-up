# Installs the PC Remote desktop companion for the current user.
#   - copies PCRemote.exe to %LOCALAPPDATA%\Programs\PCRemote
#   - adds a Start menu shortcut
#   - adds one firewall rule (asks for admin once): UDP 47800, local subnet only
#   - starts it (it also starts with Windows; toggle that in its tray menu)
param([string]$Exe = (Join-Path $PSScriptRoot 'target\release\PCRemote.exe'))

$ErrorActionPreference = 'Stop'
if (-not (Test-Path $Exe)) { throw "Build first: cargo build --release  (missing $Exe)" }

$dir = Join-Path $env:LOCALAPPDATA 'Programs\PCRemote'
$dest = Join-Path $dir 'PCRemote.exe'

Get-Process PCRemote -ErrorAction SilentlyContinue | Stop-Process -Force
Start-Sleep -Milliseconds 300
New-Item -ItemType Directory -Force $dir | Out-Null
Copy-Item $Exe $dest -Force

$lnk = Join-Path ([Environment]::GetFolderPath('Programs')) 'PC Remote.lnk'
$sh = New-Object -ComObject WScript.Shell
$s = $sh.CreateShortcut($lnk)
$s.TargetPath = $dest
$s.WorkingDirectory = $dir
$s.Description = 'PC Remote: control this PC from your phone'
$s.Save()

$fw = @"
Get-NetFirewallRule -DisplayName 'PC Remote*' -ErrorAction SilentlyContinue | Remove-NetFirewallRule
Get-NetFirewallApplicationFilter | Where-Object { `$_.Program -like '*pcremote\desktop\target*' } | Get-NetFirewallRule | Remove-NetFirewallRule
foreach (`$p in 'UDP','TCP') {
  New-NetFirewallRule -DisplayName "PC Remote (`$p)" -Description 'Lets the PC Remote phone app reach this PC (port 47800, local network only).' ``
    -Direction Inbound -Program '$dest' -Protocol `$p -LocalPort 47800 -RemoteAddress LocalSubnet ``
    -Profile Any -Action Allow | Out-Null
}
"@
$encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($fw))
Start-Process powershell -Verb RunAs -Wait -WindowStyle Hidden -ArgumentList '-NoProfile', '-EncodedCommand', $encoded

Start-Process $dest
Write-Output "Installed to $dest"
