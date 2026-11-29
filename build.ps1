# Builds ChargeWatch.apk without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
$ErrorActionPreference = 'Continue'
$B   = 'C:\Users\Admin\android-build'
$env:JAVA_HOME = (Get-ChildItem "$B\jdk" -Directory | Select-Object -First 1).FullName
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$SDK = "$B\sdk"
$BT  = "$SDK\build-tools\34.0.0"
$AJ  = "$SDK\platforms\android-34\android.jar"
$P   = $PSScriptRoot
$O   = "$P\build"

if (Test-Path "$O\apk") { Remove-Item -Recurse -Force "$O\apk" }
New-Item -ItemType Directory -Force "$O\apk\classes", "$O\apk\dex" | Out-Null

# 1. manifest + (no) resources
& "$BT\aapt2.exe" link --manifest "$P\AndroidManifest.xml" -I $AJ -o "$O\apk\base.apk"
if ($LASTEXITCODE) { throw 'aapt2 failed' }

# 2. compile Java
$src = Get-ChildItem "$P\src" -Recurse -Filter *.java | ForEach-Object FullName
& javac -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath $AJ -d "$O\apk\classes" @src 2>&1 |
    Where-Object { $_ -notmatch 'warning: \[options\]|^1 warning|^\d+ warnings' }
if ($LASTEXITCODE) { throw 'javac failed' }

# 3. dex
$classes = Get-ChildItem "$O\apk\classes" -Recurse -Filter *.class | ForEach-Object FullName
& "$BT\d8.bat" --release --min-api 26 --lib $AJ --output "$O\apk\dex" @classes
if ($LASTEXITCODE) { throw 'd8 failed' }

# 4. add classes.dex to the APK
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$O\apk\base.apk", 'Update')
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$O\apk\dex\classes.dex", 'classes.dex') | Out-Null
$zip.Dispose()

# 5. align + sign (debug key, created once)
& "$BT\zipalign.exe" -p -f 4 "$O\apk\base.apk" "$O\apk\aligned.apk"
if ($LASTEXITCODE) { throw 'zipalign failed' }
$ks = "$B\debug.keystore"
if (-not (Test-Path $ks)) {
    & keytool -genkeypair -keystore $ks -storepass android -keypass android -alias debug `
        -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=ChargeWatch Debug' | Out-Null
}
& "$BT\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --out "$O\ChargeWatch.apk" "$O\apk\aligned.apk"
if ($LASTEXITCODE) { throw 'apksigner failed' }
"BUILT: $O\ChargeWatch.apk"
