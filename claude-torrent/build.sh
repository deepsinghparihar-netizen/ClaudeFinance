#!/bin/bash
# Builds Claude Torrent without Gradle: aapt2, javac, d8, zipalign, apksigner.
# The tools are looked up under ~/android-toolchain (or $ANDROID_TOOLCHAIN): any folder that
# holds an Android build-tools folder and a platform android.jar will do.
set -euo pipefail
cd "$(dirname "$0")"

VERSION=1.2
APK="Claude-Torrent-$VERSION.apk"
TC="${ANDROID_TOOLCHAIN:-$HOME/android-toolchain}"
KEYSTORE=signing.keystore
KEYPASS=claudetorrent
ALIAS=claudetorrent

tool() { find -L "$TC" -type f -name "$1" 2>/dev/null | sort | tail -1; }
AAPT2=$(tool aapt2); D8=$(tool d8); ZIPALIGN=$(tool zipalign); APKSIGNER=$(tool apksigner); ANDROID_JAR=$(tool android.jar)
for t in "$AAPT2" "$D8" "$ZIPALIGN" "$APKSIGNER" "$ANDROID_JAR"; do
  [ -n "$t" ] || { echo "A build tool is missing under $TC (need aapt2, d8, zipalign, apksigner, android.jar)"; exit 1; }
done

# The keystore signs every version. Keep it: without it an update cannot install over the old app.
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KEYPASS" -keypass "$KEYPASS" -alias "$ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Claude Torrent" >/dev/null 2>&1
  echo "Created $KEYSTORE"
fi

rm -rf build && mkdir -p build/res build/gen build/classes build/dex

"$AAPT2" compile --dir res -o build/res/res.zip
"$AAPT2" link -o build/base.apk -I "$ANDROID_JAR" --manifest AndroidManifest.xml -A assets \
  --java build/gen --min-sdk-version 26 --target-sdk-version 34 --version-code 1 --version-name "$VERSION" build/res/res.zip

javac -source 8 -target 8 -Xlint:-options -nowarn -bootclasspath "$ANDROID_JAR" -classpath "$ANDROID_JAR" \
  -d build/classes $(find src build/gen -name '*.java')

"$D8" --release --min-api 26 --lib "$ANDROID_JAR" --output build/dex $(find build/classes -name '*.class')

cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q -j ../unsigned.apk classes.dex)
"$ZIPALIGN" -f -p 4 build/unsigned.apk build/aligned.apk
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass "pass:$KEYPASS" --key-pass "pass:$KEYPASS" --ks-key-alias "$ALIAS" \
  --out "$APK" build/aligned.apk
"$APKSIGNER" verify "$APK"
rm -f "$APK.idsig"
echo "Built $(pwd)/$APK"
