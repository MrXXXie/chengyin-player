#!/usr/bin/env bash
# Set GRADLE_LIB to a Gradle distribution's lib/ (Kotlin CLI + coroutines). No phone, emulator or downloads.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${GRADLE_LIB:?set GRADLE_LIB to Gradle lib directory}"
q=qa/p9-system-mix
out=$(mktemp -d "${TMPDIR:-/tmp}/chengyin-playback.XXXXXXXX"); trap 'rm -rf -- "$out"' EXIT
base=app/src/main/java/dev/localaudio/player
mkdir -p "$out/src"
for f in audio/AcceptedPcm.kt playback/MixerTransitions.kt playback/MediaEndPolicy.kt playback/SystemMixRate.kt; do
  if [[ -z "${SOURCE_REV:-}" ]]; then cp "$base/$f" "$out/src/"
  elif git cat-file -e "$SOURCE_REV:$base/$f" 2>/dev/null; then git show "$SOURCE_REV:$base/$f" > "$out/src/${f##*/}"; fi
done
stdlib=("$GRADLE_LIB"/kotlin-stdlib-[0-9]*.jar); coro=("$GRADLE_LIB"/kotlinx-coroutines-core-jvm-*.jar)
cp="${stdlib[0]}:${coro[0]}"
java -Xmx640m -cp "$GRADLE_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-stdlib -no-reflect -cp "$cp" -d "$out/classes" "$out"/src/*.kt "$q"/stubs/*.kt "$q"/*.kt
java -Xmx256m -cp "$out/classes:$cp" dev.localaudio.player.playback.PropertiesKt "$@"
