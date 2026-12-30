#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"

SRC_DIR="$ROOT_DIR/app/src/main"
BUILD_DIR="$ROOT_DIR/build"
DIST_DIR="$ROOT_DIR/dist"
KEYSTORE="$ROOT_DIR/debug.keystore"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/compiled_res" "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$DIST_DIR"

echo "[1/6] Compiling resources with aapt2..."
"$BT/aapt2" compile --dir "$SRC_DIR/res" -o "$BUILD_DIR/compiled_res.zip"

echo "[2/6] Linking resources and generating R.java..."
"$BT/aapt2" link \
  -I "$PLATFORM" \
  --manifest "$SRC_DIR/AndroidManifest.xml" \
  --java "$BUILD_DIR/gen" \
  -o "$BUILD_DIR/unsigned_base.apk" \
  "$BUILD_DIR/compiled_res.zip" \
  --auto-add-overlay \
  -A "$SRC_DIR/assets"

echo "[3/6] Compiling Java sources..."
javac -source 8 -target 8 -encoding UTF-8 \
  -bootclasspath "$PLATFORM:$BT/core-lambda-stubs.jar" \
  -d "$BUILD_DIR/classes" \
  "$BUILD_DIR/gen/com/smarttrader/micro10/R.java" \
  "$SRC_DIR/java/com/smarttrader/micro10/MainActivity.java"

echo "[4/6] Converting bytecode to DEX with d8..."
"$BT/d8" \
  --lib "$PLATFORM" \
  --min-api 24 \
  --output "$BUILD_DIR/dex" \
  $(find "$BUILD_DIR/classes" -name "*.class")

echo "[5/6] Adding classes.dex and aligning APK..."
cp "$BUILD_DIR/unsigned_base.apk" "$BUILD_DIR/unsigned.apk"
(cd "$BUILD_DIR/dex" && zip -q "$BUILD_DIR/unsigned.apk" classes.dex)
"$BT/zipalign" -f -p 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

if [ ! -f "$KEYSTORE" ]; then
  echo "[*] Generating local debug signing keystore..."
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android \
    -alias androiddebugkey \
    -keypass android \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=SmartTrader10USD,O=Android,C=MA"
fi

echo "[6/6] Signing APK with apksigner..."
FINAL_APK="$DIST_DIR/SmartTrader10USD.apk"
"$BT/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --ks-key-alias androiddebugkey \
  --key-pass pass:android \
  --out "$FINAL_APK" \
  "$BUILD_DIR/aligned.apk"

"$BT/apksigner" verify --verbose "$FINAL_APK"
ls -lh "$FINAL_APK"
echo "DONE: $FINAL_APK"
