#!/bin/bash
# Build the Webcam Test app (no Gradle; the Android SDK's own tools).
#   ./webcam_test/build.sh   -> webcam_test/out/WebcamTest.apk
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
PLATFORM="$SDK/platforms/android-35/android.jar"
OUT=out; rm -rf "$OUT/build"; mkdir -p "$OUT/build/classes" "$OUT/build/res"

"$BT/aapt2" compile --dir res -o "$OUT/build/res/res.zip"
"$BT/aapt2" link -o "$OUT/build/unsigned.apk" -I "$PLATFORM" --manifest AndroidManifest.xml \
  --min-sdk-version 26 --target-sdk-version 35 "$OUT/build/res/res.zip"
javac --release 17 -Xlint:-options -classpath "$PLATFORM" -d "$OUT/build/classes" $(find src -name '*.java')
"$BT/d8" --release --min-api 26 --lib "$PLATFORM" --output "$OUT/build" $(find "$OUT/build/classes" -name '*.class')
(cd "$OUT/build" && zip -q -j unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 "$OUT/build/unsigned.apk" "$OUT/build/aligned.apk"
# local signing key, kept off GitHub (see .gitignore)
[ -f keystore/webcamtest.jks ] || { mkdir -p keystore; keytool -genkeypair -keystore keystore/webcamtest.jks -alias webcamtest \
  -keyalg RSA -keysize 2048 -validity 10000 -storepass webcamtest -keypass webcamtest \
  -dname "CN=Webcam Test, O=PH3042, C=LK" >/dev/null 2>&1; }
"$BT/apksigner" sign --ks keystore/webcamtest.jks --ks-pass pass:webcamtest --key-pass pass:webcamtest \
  --out "$OUT/WebcamTest.apk" "$OUT/build/aligned.apk"
"$BT/apksigner" verify "$OUT/WebcamTest.apk"
rm -rf "$OUT/build" "$OUT"/*.idsig
echo "built $(pwd)/$OUT/WebcamTest.apk ($(du -h "$OUT/WebcamTest.apk" | cut -f1))"
