#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

source ../kotlin.sh
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bt="$sdk/build-tools/35.0.0"
jar="$sdk/platforms/android-35/android.jar"
out="${OUT_DIR:-$PWD/build}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
work="$(mktemp -d "$out/compile.XXXXXXXX")"
mkdir -p "$work"/{classes,tests,dex}

probe_compile "$work/tests" "" src/{Nec,Remote,Trial}.kt Test.kt
java -cp "$work/tests:$kotlin_stdlib" org.deskbaton.irprobe.Test
if [[ "${1:-}" == "--test" ]]; then exit 0; fi

"$bt/aapt2" compile --dir res -o "$work/res.zip"
"$bt/aapt2" link -I "$jar" --java "$work" --custom-package org.deskbaton.irprobe \
    --manifest AndroidManifest.xml -A assets -A probe-assets -o "$work/base.apk" "$work/res.zip"
javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$jar" -d "$work/classes" "$work/org/deskbaton/irprobe/R.java"
probe_compile "$work/classes" "$jar:$work/classes" src/*.kt
probe_dex "$work" 26 "$work"/classes/org/deskbaton/irprobe/*.class
"$bt/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"

if [[ ! -f "$out/probe.jks" ]]; then
    (umask 077; keytool -genkeypair -alias probe -keyalg RSA -keysize 2048 -validity 3650 \
        -keystore "$out/probe.jks" -storepass android -keypass android -dname "CN=Local IR Probe")
fi
apk="$out/DeskBaton-IR.apk"
"$bt/apksigner" sign --ks "$out/probe.jks" --ks-pass pass:android --out "$apk" "$work/aligned.apk"
"$bt/apksigner" verify --verbose "$apk"
permissions="$("$bt/aapt" dump permissions "$apk")"
echo "$permissions"
if [[ "$permissions" != "package: org.deskbaton.speakerprobe
uses-permission: name='android.permission.TRANSMIT_IR'" ]]; then
    echo "独立测试包的应用 ID 或权限异常" >&2
    exit 1
fi
echo "$apk"
