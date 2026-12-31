#!/usr/bin/env bash
# Offline Linux/WSL, JDK 17+, gcc, cmake. Run AFTER building the debug app.
# APP_CP = current debug Java/Kotlin classes and their runtime classpath (Android SDK included).
# TEST_ROOT = writable scratch directory in the approved project QA workspace; no phone access.
set -euo pipefail
: "${APP_CP:?set debug application classpath}" "${TEST_ROOT:?set project QA scratch path}"
repo="$(cd "$(dirname "$0")/../../.." && pwd)"
tmp="$(mktemp -d -p "$TEST_ROOT" wv-integrity-XXXXXX)"
mkdir -p "$tmp"/{classes,cache,inputs}
printf 'Synthetic evidence: %s\n' "$tmp"
bundle="$repo/third_party/usbdac-0.2.6-source.tar.gz"
tar -xOf "$bundle" usbdac-0.2.6/native/wavpack/vendor/wavpack-5.9.0.tar.xz > "$tmp/wavpack-src.tar.xz"
echo "b5291bc4e6d69ebbd3da3800c5bf4a70f19bb92679b23e09b3b612c1e648d1ff  $tmp/wavpack-src.tar.xz" | sha256sum -c -
tar -xJf "$tmp/wavpack-src.tar.xz" -C "$tmp"
cmake -S "$tmp/wavpack-5.9.0" -B "$tmp/build" -DWAVPACK_BUILD_PROGRAMS=ON -DWAVPACK_ENABLE_THREADS=OFF -DWAVPACK_ENABLE_ASM=OFF -DWAVPACK_ENABLE_LEGACY=OFF -DWAVPACK_ENABLE_DSD=OFF -DBUILD_SHARED_LIBS=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DCMAKE_BUILD_TYPE=Release
cmake --build "$tmp/build" --parallel 2
tar -xOf "$bundle" usbdac-0.2.6/native/wavpack/tools/generate_corpus.py > "$tmp/generate.py"
python3 "$tmp/generate.py" --encoder "$tmp/build/wavpack" --output "$tmp/inputs"
for b in 16 24 32; do
    "$tmp/build/wavpack" --no-threads -q -y -m --blocksize=512 -b4 -c "$tmp/inputs/i$b.wav" -o "$tmp/inputs/i$b-tag.wv"
    "$tmp/build/wavpack" --no-threads -q -y -m --blocksize=512 -b4 -c "$tmp/inputs/i$b-alternate.wav" -o "$tmp/inputs/i$b-alt-tag.wv"
done
jh="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
gcc -O2 -fPIC -shared -I"$jh/include" -I"$jh/include/linux" -I"$tmp/wavpack-5.9.0/include" "$repo/app/src/main/cpp/wavpack_direct.c" "$tmp/build/libwavpack.a" -lm -o "$tmp/libcywv.so"
javac -cp "$APP_CP" -d "$tmp/classes" "$repo/tools/qa/wavpack-pair/ProductWvGate.java"
java --add-opens java.base/java.io=ALL-UNNAMED -cp "$tmp/classes:$APP_CP" ProductWvGate "$tmp/libcywv.so" "$tmp/inputs" "$tmp/cache" | tee "$tmp/product.log"
