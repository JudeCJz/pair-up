# Installs the Pair Up desktop companion for the current user.
#   - copies PairUp.exe to %LOCALAPPDATA%\Programs\PairUp
#   - adds a Start menu shortcut
#   - adds firewall rules (asks for admin once): UDP + TCP 47800, every network profile (also
#     Public, which is what a phone's USB tethering link is) but only from the local subnet;
#     removes Windows-made Block rules for the exe (left behind by Cancel on the firewall prompt)
#   - if lock screen control is set up, updates its Program Files copy too (same admin prompt)
#   - starts it (it also starts with Windows; toggle that in its tray menu). With lock screen
#     control set up it then runs as administrator, started by the service without a prompt.
param([string]$Exe = (Join-Path $PSScriptRoot 'target\release\PairUp.exe'))

$ErrorActionPreference = 'Stop'
if (-not (Test-Path $Exe)) { throw "Build first: cargo build --release  (missing $Exe)" }

$dir = Join-Path $env:LOCALAPPDATA 'Programs\PairUp'
$dest = Join-Path $dir 'PairUp.exe'

Get-Process PairUp -ErrorAction SilentlyContinue | Stop-Process -Force
Start-Sleep -Milliseconds 300
New-Item -ItemType Directory -Force $dir | Out-Null
Copy-Item $Exe $dest -Force

$lnk = Join-Path ([Environment]::GetFolderPath('Programs')) 'Pair Up.lnk'
$sh = New-Object -ComObject WScript.Shell
$s = $sh.CreateShortcut($lnk)
$s.TargetPath = $dest
$s.WorkingDirectory = $dir
$s.Description = 'Pair Up: control this PC from your phone'
$s.Save()

$sendTo = Join-Path ([Environment]::GetFolderPath('SendTo')) 'Pair Up.lnk'
$st = $sh.CreateShortcut($sendTo)
$st.TargetPath = $dest
$st.Arguments = '--send'
$st.WorkingDirectory = $dir
$st.Description = 'Send selected files to your phone with Pair Up'
$st.Save()

$fw = @"
Get-NetFirewallRule -DisplayName 'Pair Up*' -ErrorAction SilentlyContinue | Remove-NetFirewallRule
Get-NetFirewallApplicationFilter | Where-Object { `$_.Program -like '*pairup\desktop\target*' -or `$_.Program -eq '$dest' } | Get-NetFirewallRule | Where-Object { `$_.Direction -eq 'Inbound' } | Remove-NetFirewallRule
foreach (`$p in 'UDP','TCP') {
  New-NetFirewallRule -DisplayName "Pair Up (`$p)" -Description 'Lets the Pair Up phone app reach this PC (port 47800, local network only).' ``
    -Direction Inbound -Program '$dest' -Protocol `$p -LocalPort 47800 -RemoteAddress LocalSubnet ``
    -Profile Any -Action Allow | Out-Null
}
# Lock screen control already set up: bring its Program Files copy (which also runs Pair Up as
# administrator) up to this version too.
if (Get-Service PairUpUnlock -ErrorAction SilentlyContinue) {
  Start-Process -FilePath '$dest' -ArgumentList '--lockscreen-install' -Wait
}
"@
$encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($fw))
Start-Process powershell -Verb RunAs -Wait -WindowStyle Hidden -ArgumentList '-NoProfile', '-EncodedCommand', $encoded

Start-Process $dest
Write-Output "Installed to $dest"
