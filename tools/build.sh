#!/bin/sh
# Builds ChargeWatch.apk on Linux without Gradle, like build.ps1: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Needs ANDROID_HOME with build-tools 34.0.0 and platforms;android-34, and a JDK.
# Signing: KEYSTORE (path), KEYSTORE_PASS (default android), KEY_ALIAS (default debug), KEY_PASS (default KEYSTORE_PASS).
# Without KEYSTORE a throwaway key is made, and the APK will not install over one signed with another key.
# VERSION_CODE sets android:versionCode (default 1).
set -e
repo=$(cd "$(dirname "$0")/.." && pwd)
sdk=${ANDROID_HOME:-$ANDROID_SDK_ROOT}
bt="$sdk/build-tools/34.0.0"; aj="$sdk/platforms/android-34/android.jar"
out="$repo/build"; w="$out/apk-linux"
rm -rf "$w"; mkdir -p "$w/classes" "$w/dex"
"$bt/aapt2" compile --dir "$repo/res" -o "$w/res.zip"
"$bt/aapt2" link --manifest "$repo/AndroidManifest.xml" -I "$aj" --version-code "${VERSION_CODE:-1}" --replace-version \
  -o "$w/base.apk" "$w/res.zip"
find "$repo/src" -name '*.java' > "$w/sources.txt"
javac -nowarn -encoding UTF-8 --release 8 -classpath "$aj" -d "$w/classes" @"$w/sources.txt"
jar --create --file "$w/classes.jar" -C "$w/classes" .
"$bt/d8" --release --min-api 26 --lib "$aj" --output "$w/dex" "$w/classes.jar"
(cd "$w/dex" && zip -q "$w/base.apk" classes.dex)
"$bt/zipalign" -p -f 4 "$w/base.apk" "$w/aligned.apk"
ks=${KEYSTORE:-}
if [ -z "$ks" ]; then
  ks="$w/throwaway.keystore"
  keytool -genkeypair -keystore "$ks" -storepass android -keypass android -alias debug \
    -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=ChargeWatch CI' >/dev/null 2>&1
fi
"$bt/apksigner" sign --ks "$ks" --ks-pass "pass:${KEYSTORE_PASS:-android}" --key-pass "pass:${KEY_PASS:-${KEYSTORE_PASS:-android}}" \
  --ks-key-alias "${KEY_ALIAS:-debug}" --out "$out/ChargeWatch.apk" "$w/aligned.apk"
"$bt/apksigner" verify --print-certs "$out/ChargeWatch.apk" | grep -i "SHA-256 digest" | head -1
# The manifest carries versionCode="1"; without --replace-version aapt2 keeps it and the updater
# then refuses every release as "not newer". Fail the build if the code did not land.
"$bt/aapt2" dump badging "$out/ChargeWatch.apk" | grep -q "versionCode='${VERSION_CODE:-1}'" \
  || { echo "versionCode in the APK is not ${VERSION_CODE:-1}" >&2; exit 1; }
echo "BUILT: $out/ChargeWatch.apk"
