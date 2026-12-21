#!/usr/bin/env bash
# Fast local build without Gradle dependency downloads:
# javac -> d8 -> aapt2 link -> zipalign -> apksigner (debug key).
# GitHub Actions uses the standard Gradle build instead.
set -euo pipefail
cd "$(dirname "$0")"

TOOLCHAIN="${ANDROID_TOOLCHAIN:-$HOME/workspace/android-toolchain}"
SDK="${ANDROID_SDK_ROOT:-$TOOLCHAIN/sdk}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME="$(ls -d "$TOOLCHAIN"/jdk-17* 2>/dev/null | head -1)"
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
JAVAC="$JAVA_HOME/bin/javac"
KEYTOOL="$JAVA_HOME/bin/keytool"

OUT=app/build/outputs/apk/debug
WORK=app/build/manual
rm -rf "$WORK"
mkdir -p "$WORK/classes" "$WORK/dex" "$OUT"

find app/src/main/java -name '*.java' > "$WORK/sources.txt"
"$JAVAC" --release 11 -encoding UTF-8 -cp "$ANDROID_JAR" -d "$WORK/classes" @"$WORK/sources.txt"
# shellcheck disable=SC2046
"$BT/d8" --min-api 26 --lib "$ANDROID_JAR" --output "$WORK/dex" $(find "$WORK/classes" -name '*.class')

"$BT/aapt2" compile --dir app/src/main/res -o "$WORK/res.zip"
"$BT/aapt2" link -I "$ANDROID_JAR" \
  "$WORK/res.zip" \
  --manifest app/src/main/AndroidManifest.xml \
  -A app/src/main/assets \
  --min-sdk-version 26 --target-sdk-version 34 \
  -o "$WORK/unsigned.apk"
(cd "$WORK/dex" && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

KEYSTORE="$WORK/debug.keystore"
if [ ! -f "$HOME/.android/debug.keystore" ]; then
  mkdir -p "$HOME/.android"
  "$KEYTOOL" -genkeypair -keystore "$HOME/.android/debug.keystore" \
    -storepass android -keypass android -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$HOME/.android/debug.keystore" \
  --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/app-debug.apk" "$WORK/aligned.apk"
"$BT/apksigner" verify "$OUT/app-debug.apk"
ls -lh "$OUT/app-debug.apk"
