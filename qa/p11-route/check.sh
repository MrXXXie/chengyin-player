#!/usr/bin/env bash
# Read-only caches; no emulator, phone or DAC opens. Run from any directory.
set -eu -o pipefail
cd "$(dirname "$0")/../.."
G=${GRADLE_USER_HOME:-$HOME/.gradle}
S=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
: "${S:?set ANDROID_HOME to the SDK}"
OUT=$(mktemp -d "${TMPDIR:-/tmp}/p11-route.XXXXXXXX"); trap 'rm -rf -- "$OUT"' EXIT
LIB=$(dirname "$(find "$G/wrapper" -name 'kotlin-compiler-embeddable*.jar' | head -1)")
JARS=$(find "$G/caches" \( -name 'media3-*-1.11.2-runtime.jar' -o -name 'annotation-experimental-*-runtime.jar' \) | sort | paste -sd:)
STD=$(find "$LIB" -maxdepth 1 -name 'kotlin-stdlib-[0-9]*.jar' | head -1)
CORO=$(find "$LIB" -maxdepth 1 -name 'kotlinx-coroutines-core-jvm*.jar' | head -1)
CP="$JARS:$STD:$CORO:$S/platforms/android-36/android.jar"
BASE=app/src/main/java/dev/localaudio/player/audio
"$S/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android34-clang++" \
   -std=c++17 -Iapp/src/main/cpp/oboe/include -fsyntax-only app/src/main/cpp/oboe_engine.cpp
java -Xmx580m -cp "$LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-stdlib -no-reflect \
   -cp "$CP" -d "$OUT/classes" "$BASE"/{OboeNative,OboeAudioOutputProvider,RouteContract,SystemOutputGate}.kt qa/p11-route/*.kt
java -Xmx128m -cp "$OUT/classes:$CP" dev.localaudio.player.audio.RouteCheckKt
