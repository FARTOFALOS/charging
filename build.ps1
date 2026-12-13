# Builds ChargeWatch.apk without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
param([switch]$Preview)
$ErrorActionPreference = 'Continue'
$B   = 'C:\Users\Admin\android-build'
$env:JAVA_HOME = (Get-ChildItem "$B\jdk" -Directory | Select-Object -First 1).FullName
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$SDK = "$B\sdk"
$BT  = "$SDK\build-tools\34.0.0"
$AJ  = "$SDK\platforms\android-34\android.jar"
$P   = $PSScriptRoot
$O   = "$P\build"
$W   = Join-Path $O ('apk-' + [guid]::NewGuid().ToString('N'))

New-Item -ItemType Directory -Force "$W\classes", "$W\dex" | Out-Null

# 1. manifest + resources (launcher icon)
$manifest = Join-Path $P 'AndroidManifest.xml'
$outputApk = Join-Path $O 'ChargeWatch.apk'
if ($Preview) {
    $xml = Get-Content -LiteralPath $manifest -Raw -Encoding utf8
    $xml = $xml.Replace('package="com.chargewatch"', 'package="com.chargewatch.preview"')
    $xml = $xml.Replace('android:name=".MainActivity"', 'android:name="com.chargewatch.MainActivity"')
    $xml = $xml.Replace('android:name=".MonitorService"', 'android:name="com.chargewatch.MonitorService"')
    # the two packages may be installed side by side, so their update providers need different authorities
    $xml = $xml.Replace('android:authorities="com.chargewatch.updates"', 'android:authorities="com.chargewatch.preview.updates"')
    $xml = $xml.Replace('android:allowBackup="false"', 'android:allowBackup="false" android:debuggable="true"')
    $xml = $xml.Replace('android:label="Tesla Cat"', 'android:label="Tesla Cat · Preview"')
    $xml = $xml.Replace('<uses-permission android:name="android.permission.INTERNET" />', '')
    $manifest = Join-Path $W 'AndroidManifest.xml'
    Set-Content -LiteralPath $manifest -Value $xml -Encoding utf8
    $outputApk = Join-Path $O 'ChargeWatch-preview.apk'
}
& "$BT\aapt2.exe" compile --dir "$P\res" -o "$W\res.zip"
if ($LASTEXITCODE) { throw 'aapt2 compile failed' }
# versionCode: $env:VERSION_CODE, like tools/build.sh (default 1). Android refuses a lower one over release build-N,
# so set N itself to reinstall over it; a higher value blocks every release numbered below it.
$versionCode = if ($env:VERSION_CODE) { $env:VERSION_CODE } else { '1' }
& "$BT\aapt2.exe" link --manifest $manifest -I $AJ --version-code $versionCode --replace-version -o "$W\base.apk" "$W\res.zip"
if ($LASTEXITCODE) { throw 'aapt2 failed' }

# 2. compile Java
$src = Get-ChildItem "$P\src" -Recurse -Filter *.java | ForEach-Object FullName
& javac -nowarn -encoding UTF-8 --release 8 -classpath $AJ -d "$W\classes" @src 2>&1 |
    Where-Object { $_ -notmatch 'warning: \[options\]|^1 warning|^\d+ warnings' }
if ($LASTEXITCODE) { throw 'javac failed' }

# 3. dex
& jar --create --file "$W\classes.jar" -C "$W\classes" .
if ($LASTEXITCODE) { throw 'jar failed' }
& "$BT\d8.bat" --release --min-api 26 --lib $AJ --output "$W\dex" "$W\classes.jar"
if ($LASTEXITCODE) { throw 'd8 failed' }

# 4. add classes.dex to the APK
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$W\base.apk", 'Update')
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$W\dex\classes.dex", 'classes.dex') | Out-Null
$zip.Dispose()

# 5. align + sign (debug key, created once)
& "$BT\zipalign.exe" -p -f 4 "$W\base.apk" "$W\aligned.apk"
if ($LASTEXITCODE) { throw 'zipalign failed' }
$ks = "$B\debug.keystore"
if (-not (Test-Path $ks)) {
    & keytool -genkeypair -keystore $ks -storepass android -keypass android -alias debug `
        -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=ChargeWatch Debug' | Out-Null
}
& "$BT\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --out $outputApk "$W\aligned.apk"
if ($LASTEXITCODE) { throw 'apksigner failed' }
"BUILT: $outputApk"
