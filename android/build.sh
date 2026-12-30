#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -z "${JAVA_HOME:-}" && -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]]; then
    export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
fi
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
base="../scripts/probe/ir-remote"
out="${OUT_DIR:-$PWD/build}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
work="$(mktemp -d "$out/compile.XXXXXXXX")"
mkdir -p "$work"/{classes,tests,dex}
javac --release 8 -Xlint:-options -encoding UTF-8 -d "$work/tests" "$base"/src/{Nec,Remote}.java src/{Wire,Scenes,WakePacket,ReturnPlan,Feedback}.java tests/{SceneTest,ReturnTest}.java
java -cp "$work/tests" org.deskbaton.irprobe.SceneTest
bash "$base/build.sh" --test
if [[ "${1:-}" == "--test" ]]; then exit 0; fi
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bt="$sdk/build-tools/35.0.0"
jar="$sdk/platforms/android-35/android.jar"
"$bt/aapt2" compile --dir res -o "$work/app.zip"
"$bt/aapt2" compile --dir "$base/res" -o "$work/remote.zip"
"$bt/aapt2" link -I "$jar" --java "$work" --manifest AndroidManifest.xml -A "$base/assets" -o "$work/base.apk" "$work/app.zip" "$work/remote.zip"
javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$jar" -d "$work/classes" src/*.java "$base"/src/{Nec,Remote,StereoView}.java "$work/org/deskbaton/irprobe/R.java"
"$bt/d8" --min-api 29 --lib "$jar" --output "$work/dex" "$work"/classes/org/deskbaton/irprobe/*.class
(cd "$work/dex" && zip -q ../base.apk classes.dex)
"$bt/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
key="${DESKBATON_ANDROID_KEYSTORE:-$out/probe.jks}"
if [[ ! -f "$key" ]]; then
    if [[ -n "${DESKBATON_ANDROID_KEYSTORE:-}" ]]; then echo "找不到指定的签名文件" >&2; exit 1; fi
    (umask 077; keytool -genkeypair -alias probe -keyalg RSA -keysize 2048 -validity 3650 \
        -keystore "$key" -storepass android -keypass android -dname "CN=Local DeskBaton")
fi
apk="$out/DeskBaton.apk"
"$bt/apksigner" sign --ks "$key" --ks-pass pass:android --out "$apk" "$work/aligned.apk"
"$bt/apksigner" verify --verbose "$apk"
"$bt/aapt" dump permissions "$apk"
echo "$apk"
