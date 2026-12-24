# Connects adb to the phone over Wi-Fi (no cable) and prints the device id to use.
#
#   powershell -ExecutionPolicy Bypass -File tools\phone.ps1          # connect
#   powershell -ExecutionPolicy Bypass -File tools\phone.ps1 -Enable  # legacy TCP 5555 mode, needs USB once
#
# Order of attempts (the first that works wins):
#   1. a device already listed by "adb devices" over the network
#   2. Wireless debugging (Android 11+): "adb mdns services" gives the phone's IP and its random port
#   3. legacy "adb tcpip 5555" on the Wi-Fi default gateway (phone hotspot case)
# Pass -Ip (and -Port) to force an address.
param([switch]$Enable, [string]$Ip = '', [int]$Port = 5555)
$ErrorActionPreference = 'Continue'

$adb = Join-Path $env:LOCALAPPDATA 'Android\platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'C:\Users\Admin\android-build\sdk\platform-tools\adb.exe' }
if (-not (Test-Path $adb)) { Write-Output 'adb.exe not found'; exit 1 }

function Test-Target($t) { (& $adb -s $t get-state 2>$null) -eq 'device' }
function Show-Ok($t) {
    Write-Output "CONNECTED $t"
    Write-Output "Use: adb -s $t <command>"
    exit 0
}

if ($Ip -eq '') {
    # 1. already connected over the network
    $known = & $adb devices | Select-String -Pattern '^(\d+\.\d+\.\d+\.\d+:\d+)\s+device$' | ForEach-Object { $_.Matches[0].Groups[1].Value }
    foreach ($t in $known) { if (Test-Target $t) { Show-Ok $t } }

    # 2. Wireless debugging announced over mDNS
    $svc = & $adb mdns services | Select-String -Pattern '_adb-tls-connect\._tcp\s+(\d+\.\d+\.\d+\.\d+:\d+)'
    foreach ($m in $svc) {
        $t = $m.Matches[0].Groups[1].Value
        & $adb connect $t | Out-Null
        if (Test-Target $t) { Show-Ok $t }
    }

    # 3. legacy: phone is the Wi-Fi default gateway
    $route = Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue |
        Where-Object { $_.InterfaceAlias -match 'Wi-?Fi|Wireless|WLAN' } | Select-Object -First 1
    if ($route) { $Ip = $route.NextHop }
}
if ($Ip -eq '') { Write-Output 'NOT CONNECTED: no mDNS service and no Wi-Fi gateway. Turn on Wireless debugging on the phone, or pass -Ip.'; exit 2 }
$target = "${Ip}:$Port"

if ($Enable) {
    $usb = & $adb devices | Select-String -Pattern '^\S+\s+device$' | Where-Object { $_ -notmatch ':' } | Select-Object -First 1
    if (-not $usb) { Write-Output 'Plug the phone in by USB first (and allow USB debugging).'; exit 1 }
    $serial = ($usb -split '\s+')[0]
    & $adb -s $serial tcpip $Port | Out-Null
    Start-Sleep -Seconds 3
}

& $adb connect $target | Out-Null
if (Test-Target $target) { Show-Ok $target }
Write-Output "NOT CONNECTED. Not found via mDNS; $target refused. Turn on Settings > Developer options > Wireless debugging (same Wi-Fi), then rerun. Legacy fallback: plug USB and run tools\phone.ps1 -Enable"
exit 2
