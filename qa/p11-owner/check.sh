#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
cache=${GRADLE_USER_HOME:-$HOME/.gradle}
lib=$(dirname "$(find "$cache/wrapper" -name 'kotlin-compiler-embeddable*.jar' -print -quit)")
std=$(find "$lib" -maxdepth 1 -name 'kotlin-stdlib-[0-9]*.jar' -print -quit)
cor=$(find "$lib" -maxdepth 1 -name 'kotlinx-coroutines-core-jvm*.jar' -print -quit)
out=$(mktemp -d); trap 'rm -rf -- "$out"' EXIT
base=app/src/main/java/dev/localaudio/player
java -XX:ActiveProcessorCount=2 -Xmx480m -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp "$std:$cor" -d "$out" "$base/audio/SystemOutputGate.kt" qa/p11-owner/OwnerCheck.kt
java -cp "$out:$std:$cor" dev.localaudio.player.playback.OwnerCheckKt
