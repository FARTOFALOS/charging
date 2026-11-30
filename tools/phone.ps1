# Connects adb to the phone over Wi-Fi (no cable needed) and prints the device id to use.
#
#   powershell -ExecutionPolicy Bypass -File tools\phone.ps1          # connect
#   powershell -ExecutionPolicy Bypass -File tools\phone.ps1 -Enable  # once after a phone reboot, with USB plugged in
#
# How it works: the phone shares its Wi-Fi hotspot with the charger and the laptop, so the phone is
# the laptop's Wi-Fi default gateway. adb on the phone listens on TCP 5555 after "adb tcpip 5555",
# which lasts until the phone reboots. Pass -Ip to override the address.
param([switch]$Enable, [string]$Ip = '', [int]$Port = 5555)
$ErrorActionPreference = 'Continue'

$adb = Join-Path $env:LOCALAPPDATA 'Android\platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'C:\Users\Admin\android-build\sdk\platform-tools\adb.exe' }
if (-not (Test-Path $adb)) { Write-Output 'adb.exe not found'; exit 1 }

if ($Ip -eq '') {
    $route = Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue |
        Where-Object { $_.InterfaceAlias -match 'Wi-?Fi|Wireless|WLAN' } | Select-Object -First 1
    if ($route) { $Ip = $route.NextHop }
}
if ($Ip -eq '') { Write-Output 'No Wi-Fi gateway found: is the laptop on the phone hotspot? Pass -Ip.'; exit 1 }
$target = "${Ip}:$Port"

if ($Enable) {
    $usb = & $adb devices | Select-String -Pattern '^\S+\s+device$' | Where-Object { $_ -notmatch ':' } | Select-Object -First 1
    if (-not $usb) { Write-Output 'Plug the phone in by USB first (and allow USB debugging).'; exit 1 }
    $serial = ($usb -split '\s+')[0]
    & $adb -s $serial tcpip $Port | Out-Null
    Start-Sleep -Seconds 3
}

& $adb connect $target | Out-Null
$state = & $adb -s $target get-state 2>$null
if ($state -eq 'device') {
    Write-Output "CONNECTED $target"
    Write-Output "Use: adb -s $target <command>"
    exit 0
}
Write-Output "NOT CONNECTED $target. If the phone rebooted, plug in USB and run: tools\phone.ps1 -Enable"
exit 2
