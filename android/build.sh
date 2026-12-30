#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -z "${JAVA_HOME:-}" && -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]]; then
    export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
fi
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bt="$ANDROID_HOME/build-tools/35.0.0"
case "${1:-}" in
    --test) ./gradlew --console=plain testReleaseUnitTest ;;
    "") ./gradlew --console=plain testReleaseUnitTest assembleRelease ;;
    *) echo "用法：$0 [--test]" >&2; exit 2 ;;
esac
bash ../scripts/probe/ir-remote/build.sh --test
if [[ "${1:-}" == "--test" ]]; then exit 0; fi

out="${OUT_DIR:-$PWD/build}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
unsigned="$PWD/build/outputs/apk/release/DeskBaton-release-unsigned.apk"
key="${DESKBATON_ANDROID_KEYSTORE:-$out/probe.jks}"
if [[ ! -f "$key" ]]; then
    if [[ -n "${DESKBATON_ANDROID_KEYSTORE:-}" ]]; then echo "找不到指定的签名文件" >&2; exit 1; fi
    (umask 077; keytool -genkeypair -alias probe -keyalg RSA -keysize 2048 -validity 3650 \
        -keystore "$key" -storepass android -keypass android -dname "CN=Local DeskBaton")
fi
apk="$out/DeskBaton.apk"
"$bt/apksigner" sign --ks "$key" --ks-pass pass:android --out "$apk" "$unsigned"
"$bt/apksigner" verify --verbose "$apk"
"$bt/aapt" dump permissions "$apk"
echo "$apk"
