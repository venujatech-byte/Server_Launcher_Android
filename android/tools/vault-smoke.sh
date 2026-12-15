#!/bin/sh
# GRADLE_LIB must contain the JVM Kotlin compiler, stdlib, coroutines and plugins/jna.
set -eu
cd "$(dirname "$0")/../.."
lib=${GRADLE_LIB:?Set GRADLE_LIB to a Gradle installation lib directory}
classpath=android/app/build/tmp/kotlin-classes/debug
for jar in "$lib"/kotlin-stdlib-[0-9]*.jar "$lib"/kotlinx-coroutines-core-jvm-*.jar "$lib"/plugins/jna-5.17.0.jar; do
    test -f "$jar" || { echo "Missing $jar" >&2; exit 1; }
    classpath="$classpath:$jar"
done
cargo build --manifest-path crates/android_core/Cargo.toml --locked --lib
native="${CARGO_TARGET_DIR:-$PWD/crates/android_core/target}/debug"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
java -Xmx360m -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
    -classpath "$classpath" -d "$out" android/tools/VaultSmoke.kt android/tools/ProtectionSmoke.kt
for phase in create reopen; do
    java -Xmx128m -cp "$out:$classpath" -Djava.library.path="$native" -Djna.library.path="$native" \
        dev.serverlauncher.data.VaultSmokeKt "$out" "$phase"
done
for phase in create reopen; do
    java -Xmx128m -cp "$out:$classpath" -Djava.library.path="$native" -Djna.library.path="$native" \
        dev.serverlauncher.data.ProtectionSmokeKt "$out" "$phase"
done
