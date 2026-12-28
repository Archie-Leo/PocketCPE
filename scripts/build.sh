#!/usr/bin/env bash
set -euo pipefail

# PocketCPE Linux/macOS build script (no Gradle required).
# Requires: JDK 17+ (javac/java/jar/keytool), Android SDK platform (API 33+) & build-tools (34+).
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD="$ROOT/build"
DEPS="$BUILD/deps"
CLASSES="$BUILD/classes"
APK_WORK="$BUILD/apk"
RELEASES="$BUILD/releases"
mkdir -p "$DEPS" "$CLASSES" "$APK_WORK/lib/arm64-v8a" "$RELEASES"

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "${SDK_JAR:-}" ]]; then
  for api in 33 34 35; do
    if [[ -f "$SDK_ROOT/platforms/android-$api/android.jar" ]]; then
      SDK_JAR="$SDK_ROOT/platforms/android-$api/android.jar"
      break
    fi
  done
fi
if [[ -z "${BUILD_TOOLS_DIR:-}" && -d "$SDK_ROOT/build-tools" ]]; then
  BUILD_TOOLS_DIR="$(find "$SDK_ROOT/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
fi
[[ -f "${SDK_JAR:-}" ]] || { echo "ERROR: android.jar not found. Set ANDROID_SDK_ROOT or SDK_JAR." >&2; exit 1; }
[[ -d "${BUILD_TOOLS_DIR:-}" ]] || { echo "ERROR: build-tools not found. Set ANDROID_SDK_ROOT or BUILD_TOOLS_DIR." >&2; exit 1; }

WEBRTC_VER="125.6422.07"
WEBRTC_SHA="a0ae793a4539f0da6fc9b71806ace876e50b008c30c66fd2ec5eee38ee030474"
WEBRTC_AAR="${WEBRTC_AAR:-$DEPS/webrtc-sdk-android-$WEBRTC_VER.aar}"
if [[ ! -f "$WEBRTC_AAR" ]]; then
  curl -fsSL -o "$WEBRTC_AAR" "https://repo1.maven.org/maven2/io/github/webrtc-sdk/android/$WEBRTC_VER/android-$WEBRTC_VER.aar"
fi
echo "$WEBRTC_SHA  $WEBRTC_AAR" | sha256sum -c -

unzip -oj "$WEBRTC_AAR" classes.jar -d "$DEPS" >/dev/null
mv -f "$DEPS/classes.jar" "$DEPS/webrtc-classes.jar"
unzip -oj "$WEBRTC_AAR" jni/arm64-v8a/libjingle_peerconnection_so.so -d "$APK_WORK/lib/arm64-v8a" >/dev/null

rm -rf "$CLASSES" "$BUILD/assets" && mkdir -p "$CLASSES" "$BUILD/assets"
cp -r "$ROOT/app/assets/"* "$BUILD/assets/"
cp -r "$ROOT/web/"* "$BUILD/assets/"

mapfile -t JAVA_FILES < <(find "$ROOT/app/src/core" "$ROOT/app/src/media" -name '*.java' | sort)
javac -parameters -encoding UTF-8 --release 8 -Xlint:-options -cp "$SDK_JAR:$DEPS/webrtc-classes.jar" -d "$CLASSES" "${JAVA_FILES[@]}"
jar cf "$BUILD/app.jar" -C "$CLASSES" local
java -cp "$BUILD_TOOLS_DIR/lib/d8.jar" com.android.tools.r8.D8 --min-api 26 --lib "$SDK_JAR" --output "$BUILD" "$BUILD/app.jar" "$DEPS/webrtc-classes.jar"

"$BUILD_TOOLS_DIR/aapt" package -A "$BUILD/assets" -S "$ROOT/app/res" -f -M "$ROOT/app/AndroidManifest.xml" -I "$SDK_JAR" -F "$BUILD/unsigned.apk"
cp "$BUILD/classes.dex" "$APK_WORK/classes.dex"
(cd "$APK_WORK" && "$BUILD_TOOLS_DIR/aapt" add ../unsigned.apk classes.dex lib/arm64-v8a/libjingle_peerconnection_so.so)
"$BUILD_TOOLS_DIR/zipalign" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

DEV_KS="$BUILD/dev-debug.keystore"
if [[ -z "${KEYSTORE:-}" ]]; then
  if [[ ! -f "$DEV_KS" ]]; then
    keytool -genkeypair -v -keystore "$DEV_KS" -storepass android -keypass android -alias pocketcpe-dev -keyalg RSA -keysize 2048 -validity 365 -dname "CN=PocketCPE Dev,O=Local,C=US"
  fi
  KEYSTORE="$DEV_KS"
  KEYSTORE_PASS="pass:android"
  KEY_ALIAS="pocketcpe-dev"
  OUT_APK="$RELEASES/PocketCPE-v${VERSION_NAME:-0.1.0-beta}-dev.apk"
else
  KEYSTORE_PASS="${KEYSTORE_PASS:-file:$KEYSTORE_PASS_FILE}"
  OUT_APK="$RELEASES/PocketCPE-v${VERSION_NAME:-0.1.0-beta}.apk"
fi

java -jar "$BUILD_TOOLS_DIR/lib/apksigner.jar" sign --ks "$KEYSTORE" --ks-pass "$KEYSTORE_PASS" ${KEY_ALIAS:+--ks-key-alias "$KEY_ALIAS"} --out "$OUT_APK" "$BUILD/aligned.apk"
java -jar "$BUILD_TOOLS_DIR/lib/apksigner.jar" verify "$OUT_APK"
sha256sum "$OUT_APK"
