#!/bin/sh
set -eu
cd "$(dirname "$0")/../crates/android_core"
out="../../android/app/build/$1"
case "$1" in
    debug) set -- ;;
    release) set -- --release ;;
    *) exit 2 ;;
esac
cargo ndk -t arm64-v8a -t x86_64 -P 26 -o "$out/jniLibs" build --locked "$@"
cargo run --locked --features cli --bin bindgen -- generate \
    "$out/jniLibs/arm64-v8a/libserver_launcher_core.so" \
    --language kotlin --out-dir "$out/uniffi" --no-format
