#!/usr/bin/env bash
# Compile the actual receiver, contract, playlist store, and (from the companion playback fix)
# MediaEndPolicy against small synthetic host adapters. No Android device, database or audio.
set -euo pipefail
here="$(cd -- "$(dirname -- "$0")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
src="$root/app/src/main/java/dev/localaudio/player"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}"
shopt -s nullglob
libs=("$cache"/wrapper/dists/gradle-9.6.0-bin/*/gradle-9.6.0/lib)
cors=("$cache"/caches/modules-2/files-2.1/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.11.0/*/*.jar)
if (( ${#libs[@]} == 0 || ${#cors[@]} == 0 )); then echo "Gradle 9.6.0 + coroutines 1.11.0 cache required (set GRADLE_USER_HOME)." >&2; exit 2; fi
std=("${libs[0]}"/kotlin-stdlib-[0-9]*.jar)
evidence="$root/_work/qa/command-host"; mkdir -p -- "$evidence"; classes="$(mktemp -d "$evidence/run-XXXXXXXX")"
mkdir -p "$classes/META-INF/services"
echo g08.Factory > "$classes/META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory"
cp="${std[0]}:${cors[0]}"
java -Xmx480m -XX:ActiveProcessorCount=2 -cp "${libs[0]}/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -cp "$cp" -d "$classes" "$here"/Host*.kt "$src/playback/CommandReceiver.kt" "$src/audio/SystemOutputGate.kt" \
  "$src/playback/CommandContract.kt" "$src/playback/MediaEndPolicy.kt" "$src/data/playlist/"*.kt "$root/tools/CommandContractPropertyCheck.kt"
java -cp "$classes:$cp" g08.HostRunKt | tee "$classes/results.csv"
if grep -q ',FAIL' "$classes/results.csv"; then exit 1; fi
java -cp "$classes:$cp" dev.localaudio.player.playback.CommandContractPropertyCheckKt
