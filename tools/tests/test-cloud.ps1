$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$jdk = Get-ChildItem 'C:\Users\Admin\android-build\jdk' -Directory | Select-Object -First 1
$out = Join-Path $repo 'build/test-cloud'
New-Item -ItemType Directory -Force $out | Out-Null
$json = Join-Path $repo 'build/json-test.jar'
if (!(Test-Path $json)) {
    Invoke-WebRequest -UseBasicParsing 'https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar' -OutFile $json
}
if ((Get-FileHash $json).Hash -ne '3CF6CD6892E32E2B4C1C39E0F52F5248A2F5B37646FDFBB79A66B46B618414ED') { throw 'Unexpected org.json jar' }
$src = Join-Path $repo 'src/com/chargewatch'
& "$($jdk.FullName)\bin\javac.exe" --release 8 -encoding UTF-8 -cp $json -d $out "$src/CloudReader.java" "$src/CloudControl.java" "$src/CloudSchedule.java" "$src/TelemetrySnapshot.java" "$src/CurrentDrop.java" "$src/PowerWatch.java" "$src/UpdateLogic.java" "$src/ConstantPower.java" "$src/Taper.java" "$src/NightVolume.java" "$PSScriptRoot/CloudReaderTest.java" "$PSScriptRoot/PowerWatchTest.java" "$PSScriptRoot/UpdaterTest.java" "$PSScriptRoot/CloudControlTest.java" "$PSScriptRoot/ConstantPowerTest.java" "$PSScriptRoot/NightVolumeTest.java"
if ($LASTEXITCODE) { throw 'Cloud test compilation failed' }
& "$($jdk.FullName)\bin\java.exe" -cp "$out;$json" com.chargewatch.CloudReaderTest
if ($LASTEXITCODE) { throw 'Cloud tests failed' }
& "$($jdk.FullName)\bin\java.exe" -cp "$out;$json" com.chargewatch.PowerWatchTest
if ($LASTEXITCODE) { throw 'Power watch tests failed' }
& "$($jdk.FullName)\bin\java.exe" -cp "$out;$json" com.chargewatch.UpdaterTest
if ($LASTEXITCODE) { throw 'Update tests failed' }
& "$($jdk.FullName)\bin\java.exe" -cp "$out;$json" com.chargewatch.CloudControlTest
if ($LASTEXITCODE) { throw 'Cloud control tests failed' }
& "$($jdk.FullName)\bin\java.exe" -cp "$out;$json" com.chargewatch.ConstantPowerTest
& "$($jdk.FullName)\bin\java.exe" -cp "$out;$json" com.chargewatch.NightVolumeTest
if ($LASTEXITCODE) { throw 'Constant power tests failed' }
