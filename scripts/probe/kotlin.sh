#!/usr/bin/env bash
# 独立试验不加载应用的 Gradle 工程。复用已安装的 Kotlin 或 wrapper 自带的编译器。
if [[ -z "${JAVA_HOME:-}" && -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]]; then
    export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
fi
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi

probe_kotlin_setup() {
    local lib
    if [[ -n "${KOTLIN_HOME:-}" ]]; then
        kotlin_lib="$KOTLIN_HOME/lib"
        kotlin_stdlib="$kotlin_lib/kotlin-stdlib.jar"
    else
        for lib in "${GRADLE_USER_HOME:-$HOME/.gradle}"/wrapper/dists/gradle-8.13-bin/*/gradle-8.13/lib; do
            if [[ -f "$lib/kotlin-compiler-embeddable-2.0.21.jar" ]]; then
                kotlin_lib="$lib"
                kotlin_stdlib="$lib/kotlin-stdlib-2.0.21.jar"
                break
            fi
        done
        if [[ -z "${kotlin_lib:-}" ]]; then
            kotlin_lib="/Applications/Android Studio.app/Contents/plugins/Kotlin/kotlinc/lib"
            kotlin_stdlib="$kotlin_lib/kotlin-stdlib.jar"
        fi
    fi
    if [[ ! -f "$kotlin_stdlib" ]]; then
        echo "未找到 Kotlin 编译器。请在仓库根目录执行 android/gradlew --version，或指定 KOTLIN_HOME。" >&2
        return 1
    fi
}
probe_kotlin_setup

probe_compile() {
    local output="$1" classpath="$2"
    shift 2
    java -cp "$kotlin_lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
        -no-stdlib -no-reflect -jvm-target 1.8 -Werror -cp "$kotlin_stdlib${classpath:+:$classpath}" -d "$output" "$@"
}

probe_dex() {
    local dir="$1" min_api="$2"
    shift 2
    "$bt/d8" --min-api "$min_api" --lib "$jar" --output "$dir/dex" "$kotlin_stdlib" "$@"
    (cd "$dir/dex" && zip -q ../base.apk classes*.dex)
}
