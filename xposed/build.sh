#!/usr/bin/env bash
# Build the LSPosed module APK without Gradle.
#   aapt2 (resources+manifest) -> javac -> d8 -> zip -> zipalign -> apksigner
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TOOLS="$HERE/../tools"
BT="$TOOLS/android-14"
ANDROID_JAR="$TOOLS/android-35.jar"
XPOSED_JAR="$HERE/libs/xposed-api-82.jar"
SRC="$HERE/src/main"
OUT="$HERE/build"

rm -rf "$OUT"
mkdir -p "$OUT/compiled" "$OUT/classes" "$OUT/dex"

echo "==> aapt2 compile"
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/compiled/res.zip"

echo "==> aapt2 link"
"$BT/aapt2" link \
  -I "$ANDROID_JAR" \
  --manifest "$SRC/AndroidManifest.xml" \
  -A "$SRC/assets" \
  --java "$OUT/gen" \
  --min-sdk-version 29 \
  --target-sdk-version 34 \
  -o "$OUT/base.apk" \
  "$OUT/compiled/res.zip"

echo "==> javac"
mkdir -p "$OUT/gen"
find "$SRC/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -Xlint:-options -nowarn \
  -source 8 -target 8 \
  -bootclasspath "$ANDROID_JAR" \
  -classpath "$ANDROID_JAR:$XPOSED_JAR" \
  -d "$OUT/classes" \
  @"$OUT/sources.txt"

echo "==> d8"
# The Xposed API is provided by the framework at runtime, so it is a compile-time
# classpath entry only and must NOT be dexed into the APK.
"$BT/d8" --min-api 29 --lib "$ANDROID_JAR" --classpath "$XPOSED_JAR" \
  --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

echo "==> package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -X "$OUT/unsigned.apk" classes.dex)

echo "==> zipalign"
"$BT/zipalign" -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "==> sign"
KS="$HERE/gvfilter.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass gvfilter -keypass gvfilter \
    -alias gvfilter -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=GV Call Filter" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:gvfilter --key-pass pass:gvfilter \
  --out "$OUT/gvfilter.apk" "$OUT/aligned.apk"

"$BT/apksigner" verify --print-certs "$OUT/gvfilter.apk" | head -2
echo "==> built: $OUT/gvfilter.apk"
ls -lh "$OUT/gvfilter.apk"
