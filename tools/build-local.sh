#!/usr/bin/env bash
# SDK-only build for a machine with no network or Maven artifacts.
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/env.sh
sdk="${ANDROID_HOME:?Set ANDROID_HOME}"
android="$sdk/platforms/android-36/android.jar"
bin="$sdk/build-tools/36.0.0"
out="$PWD/build/local"
mkdir -p "$out"
src=app/src/main
sed 's|<manifest |<manifest package="com.personalassistant" android:versionCode="1" android:versionName="0.1-local" |; /<application /i\    <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="36"/>' "$src/AndroidManifest.xml" > "$out/AndroidManifest.xml"
"$bin/aapt2" compile --dir "$src/res" -o "$out/res.zip"
"$bin/aapt2" link -I "$android" --manifest "$out/AndroidManifest.xml" -o "$out/base.apk" "$out/res.zip"
compile_kotlin -classpath "$android:$classpath" -d "$out/code.jar" "$src/java" app/src/local/java
"$bin/d8" --lib "$android" --min-api 30 --output "$out" "$out/code.jar" "${jars[@]}"
(cd "$out" && zip -q base.apk classes.dex)
"$bin/zipalign" -f 4 "$out/base.apk" "$out/aligned.apk"
key="$PWD/build/debug.keystore"
if [[ ! -f "$key" ]]; then
    keytool -genkeypair -keystore "$key" -storepass android -keypass android -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Android,C=US'
fi
apk="$out/PocketLens-local.apk"
"$bin/apksigner" sign --ks "$key" --ks-pass pass:android --out "$apk" "$out/aligned.apk"
"$bin/apksigner" verify --verbose "$apk"
"$bin/aapt" dump badging "$apk" | grep -E '^package:|^launchable-activity:|^uses-permission:'
echo "$apk"
