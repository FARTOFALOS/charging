$ErrorActionPreference = 'Stop'
$Repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$Jdk = Get-ChildItem 'C:\Users\Admin\android-build\jdk' -Directory | Select-Object -First 1
$Out = Join-Path $Repo 'build/test-logic'
New-Item -ItemType Directory -Force $Out | Out-Null
& "$($Jdk.FullName)\bin\javac.exe" --release 8 -encoding UTF-8 -d $Out `
    (Join-Path $Repo 'src/com/chargewatch/ChargeLogic.java') `
    (Join-Path $Repo 'src/com/chargewatch/ChargerCapabilities.java') `
    (Join-Path $Repo 'src/com/chargewatch/CurrentDrop.java') `
    (Join-Path $PSScriptRoot 'ChargeLogicTest.java')
if ($LASTEXITCODE) { throw 'Test compilation failed' }
& "$($Jdk.FullName)\bin\java.exe" -cp $Out com.chargewatch.ChargeLogicTest
if ($LASTEXITCODE) { throw 'Charge logic tests failed' }
