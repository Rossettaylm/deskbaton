#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
case "${1:-}" in
    ""|--test|--shizuku) ;;
    *) echo "用法：$0 [--test|--shizuku]" >&2; exit 2 ;;
esac
if [[ -z "${JAVA_HOME:-}" && -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]]; then
    export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
fi
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
out="${OUT_DIR:-$PWD/build}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
work="$(mktemp -d "$out/compile.XXXXXXXX")"
mkdir -p "$work/tests"
package=org.deskbaton.clipboardprobe
javac --release 8 -Xlint:-options -encoding UTF-8 -d "$work/tests" common/Policy.java common/Events.java tests/*.java
java -cp "$work/tests" "$package.PolicyTest"
java -cp "$work/tests" "$package.EventsTest"
if [[ "${1:-}" == "--test" ]]; then exit 0; fi
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
bt="$sdk/build-tools/35.0.0"
jar="$sdk/platforms/android-35/android.jar"
key="$out/probe.jks"
if [[ ! -f "$key" ]]; then
    (umask 077; keytool -genkeypair -alias local -keyalg RSA -keysize 2048 -validity 3650 \
        -keystore "$key" -storepass android -keypass android -dname "CN=Offline clipboard trial")
fi

build_apk() {
    local name="$1" manifest="$2" dir="$work/$1"
    local classpath="$jar"
    local libs=()
    shift 2
    mkdir -p "$dir/classes" "$dir/dex"
    "$bt/aapt2" link -I "$jar" --manifest "$manifest" -o "$dir/base.apk"
    if [[ "$name" == ProbeShizuku ]]; then
        libs=("$work"/*.jar)
        classpath="$classpath:$work/*:$out/shizuku/annotation.jar"
        zip -q "$dir/base.apk" shizuku/LICENSE
    fi
    javac --release 8 -Werror -Xlint:-options -encoding UTF-8 -cp "$classpath" -d "$dir/classes" "$@"
    "$bt/d8" --min-api 33 --lib "$jar" --output "$dir/dex" "$dir"/classes/org/deskbaton/clipboardprobe/*.class ${libs[@]+"${libs[@]}"}
    (cd "$dir/dex" && zip -q ../base.apk classes.dex)
    "$bt/zipalign" -f 4 "$dir/base.apk" "$dir/aligned.apk"
    "$bt/apksigner" sign --ks "$key" --ks-pass pass:android --out "$dir/$name.apk" "$dir/aligned.apk"
    "$bt/apksigner" verify "$dir/$name.apk"
    bash tests/check-apk.sh "$bt/aapt" "$dir/$name.apk"
    cp "$dir/$name.apk" "$out/$name.apk"
    echo "$out/$name.apk"
}

if [[ "${1:-}" == "--shizuku" ]]; then
    mkdir -p "$out/shizuku"
    for name in api provider aidl shared; do
        file="$out/shizuku/$name.aar"
        if [[ ! -e "$file" ]]; then
            curl -fsSL --retry 2 "https://repo.maven.apache.org/maven2/dev/rikka/shizuku/$name/13.1.5/$name-13.1.5.aar" -o "$work/$name.aar"
            cp "$work/$name.aar" "$file"
        fi
    done
    if [[ ! -e "$out/shizuku/annotation.jar" ]]; then
        curl -fsSL --retry 2 "https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar" -o "$work/annotation.tmp"
        cp "$work/annotation.tmp" "$out/shizuku/annotation.jar"
    fi
    checks="$PWD/shizuku/dependencies.sha256"
    (cd "$out/shizuku" && shasum -a 256 -c "$checks")
    for name in api provider aidl shared; do
        unzip -p "$out/shizuku/$name.aar" classes.jar > "$work/$name.jar"
    done
    "$bt/aidl" shizuku/org/deskbaton/clipboardprobe/ITrial.aidl "$work/ITrial.java"
    sed -e '/<uses-sdk/r shizuku/permissions.xml' -e '/android:theme=/r shizuku/application.xml' \
        probe/AndroidManifest.xml > "$work/AndroidManifest.xml"
    build_apk ProbeShizuku "$work/AndroidManifest.xml" common/*.java probe/*.java shizuku/*.java "$work/ITrial.java"
else
    build_apk Probe probe/AndroidManifest.xml common/*.java probe/*.java plain/*.java
fi
build_apk Samples samples/AndroidManifest.xml common/{Clips,Policy}.java samples/*.java
