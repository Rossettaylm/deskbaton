#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
case "${1:-}" in
    ""|--test) ;;
    *) echo "用法：$0 [--test]" >&2; exit 2 ;;
esac
source ../kotlin.sh
out="${OUT_DIR:-$PWD/build}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
work="$(mktemp -d "$out/compile.XXXXXXXX")"
mkdir -p "$work"/{classes,tests,dex}
probe_compile "$work/tests" "" src/{Profile,Check}.kt Test.kt
java -cp "$work/tests:$kotlin_stdlib" org.deskbaton.speakerble.Test
if [[ "${1:-}" == "--test" ]]; then exit 0; fi

sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bt="$sdk/build-tools/35.0.0"
jar="$sdk/platforms/android-35/android.jar"
"$bt/aapt2" compile --dir res -o "$work/res.zip"
"$bt/aapt2" link -I "$jar" --java "$work" --manifest AndroidManifest.xml -A assets \
    -o "$work/base.apk" "$work/res.zip"
javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$jar" -d "$work/classes" "$work/org/deskbaton/speakerble/R.java"
probe_compile "$work/classes" "$jar:$work/classes" src/*.kt
probe_dex "$work" 31 "$work"/classes/org/deskbaton/speakerble/*.class
for dex in "$work"/dex/classes*.dex; do
    "$bt/dexdump" -d "$dex" >> "$work/dex.txt"
done
sed -nE 's/^.*invoke-.*\}, Landroid\/bluetooth\/([^:]+):.*$/\1/p' "$work/dex.txt" \
    | LC_ALL=C sort -u > "$work/bluetooth-api.txt"
diff -u bluetooth-api.txt "$work/bluetooth-api.txt"
"$bt/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
key="$out/probe.jks"
if [[ ! -f "$key" ]]; then
    (umask 077; keytool -genkeypair -alias probe -keyalg RSA -keysize 2048 -validity 3650 \
        -keystore "$key" -storepass android -keypass android -dname "CN=Local DeskBaton BLE Check")
fi
apk="$work/DeskBaton-BLE.apk"
"$bt/apksigner" sign --ks "$key" --ks-pass pass:android --out "$apk" "$work/aligned.apk"
"$bt/apksigner" verify "$apk"
permissions="$("$bt/aapt" dump permissions "$apk")"
echo "$permissions"
if [[ "$permissions" != "package: org.deskbaton.speakerble
uses-permission: name='android.permission.BLUETOOTH_SCAN'
uses-permission: name='android.permission.BLUETOOTH_CONNECT'" ]]; then
    echo "蓝牙检查包的应用 ID 或权限异常" >&2
    exit 1
fi
"$bt/aapt" dump xmltree "$apk" AndroidManifest.xml > "$work/manifest.txt"
grep -Eq 'android:usesPermissionFlags.*0x10000$' "$work/manifest.txt"
cp "$apk" "$out/DeskBaton-BLE.apk"
shasum -a 256 "$out/DeskBaton-BLE.apk"
