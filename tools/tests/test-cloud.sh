#!/bin/sh
# Cloud, power-outage and update tests on Linux or macOS with a JDK. Usage: tools/tests/test-cloud.sh
set -e
repo=$(cd "$(dirname "$0")/../.." && pwd)
out="$repo/build/test-cloud"; json="$repo/build/json-test.jar"
mkdir -p "$out"
[ -f "$json" ] || curl -sSf --retry 6 --retry-delay 5 --retry-all-errors -o "$json" https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar
echo "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed  $json" | sha256sum -c - >/dev/null
src="$repo/src/com/chargewatch"
javac -nowarn --release 8 -encoding UTF-8 -cp "$json" -d "$out" "$src/CloudReader.java" "$src/CloudControl.java" "$src/CloudSchedule.java" \
  "$src/TelemetrySnapshot.java" "$src/CurrentDrop.java" "$src/PowerWatch.java" "$src/UpdateLogic.java" "$src/NightVolume.java" \
  "$src/ConstantPower.java" "$src/Taper.java" \
  "$repo/tools/tests/CloudReaderTest.java" "$repo/tools/tests/PowerWatchTest.java" "$repo/tools/tests/UpdaterTest.java" "$repo/tools/tests/CloudControlTest.java" "$repo/tools/tests/NightVolumeTest.java" \
  "$repo/tools/tests/ConstantPowerTest.java"
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$out:$json" com.chargewatch.CloudReaderTest
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$out:$json" com.chargewatch.PowerWatchTest
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$out:$json" com.chargewatch.UpdaterTest
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$out:$json" com.chargewatch.CloudControlTest
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$out:$json" com.chargewatch.ConstantPowerTest
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$out:$json" com.chargewatch.NightVolumeTest
