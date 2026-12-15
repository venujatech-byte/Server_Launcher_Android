#!/bin/sh
# Compile the generated bindings against the JVM JNA jar, not Android's AAR
# or a Gradle distribution's bundled Kotlin metadata version.
set -eu
cd "$(dirname "$0")/../.."
variant=${1:-debug}
case "$variant" in debug|release) ;; *) echo 'Use debug or release' >&2; exit 2 ;; esac
bindings="android/app/build/$variant/uniffi/uniffi/server_launcher_core/server_launcher_core.kt"
test -s "$bindings" || { echo "Build the $variant app first" >&2; exit 1; }
if [ -z "${GRADLE_LIB:-}" ]; then
    set -- "${GRADLE_USER_HOME:-$HOME/.gradle}"/wrapper/dists/gradle-8.13-bin/*/gradle-8.13/lib
    GRADLE_LIB=$1
fi
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
if [ -z "${JNA_JAR:-}" ]; then
    JNA_JAR="$out/jna.jar"
    curl -fsSL --retry 3 -o "$JNA_JAR" https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/5.17.0/jna-5.17.0.jar
fi
echo "b3a9408e7c51e08ef0e3bfcc08f443f6ec0f6191ba8cd7c18d53d2b22e5bdbc0  $JNA_JAR" | sha256sum -c -
classpath="$JNA_JAR"
for jar in "$GRADLE_LIB"/kotlin-stdlib-[0-9]*.jar "$GRADLE_LIB"/kotlinx-coroutines-core-jvm-*.jar; do
    test -f "$jar" || { echo "Set GRADLE_LIB to the Gradle 8.13 lib directory" >&2; exit 1; }
    classpath="$classpath:$jar"
done
cargo build --manifest-path crates/android_core/Cargo.toml --locked --lib
native="${CARGO_TARGET_DIR:-$PWD/crates/android_core/target}/debug"
java -Xmx680m -cp "$GRADLE_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -jvm-target 17 -no-stdlib -no-reflect -classpath "$classpath" -d "$out" \
    "$bindings" android/tools/VaultSmoke.kt android/tools/ProtectionSmoke.kt
for test in VaultSmoke ProtectionSmoke; do
    for phase in create reopen; do
        java -Xmx128m -cp "$out:$classpath" -Djava.library.path="$native" -Djna.library.path="$native" \
            "dev.serverlauncher.data.${test}Kt" "$out" "$phase"
    done
done
