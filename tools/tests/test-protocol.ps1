$ErrorActionPreference = 'Stop'
$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$jdk = (Get-ChildItem 'C:\Users\Admin\android-build\jdk' -Directory | Select-Object -First 1).FullName
$out = Join-Path $repo 'build\protocol-tests'
New-Item -ItemType Directory -Force $out | Out-Null
& (Join-Path $jdk 'bin\javac.exe') -encoding UTF-8 -d $out (Join-Path $repo 'src\com\chargewatch\TuyaClient.java') (Join-Path $PSScriptRoot 'TuyaClientTest.java')
if ($LASTEXITCODE -ne 0) { throw 'Protocol test compilation failed' }
& (Join-Path $jdk 'bin\java.exe') -cp $out com.chargewatch.TuyaClientTest
if ($LASTEXITCODE -ne 0) { throw 'Protocol tests failed' }
