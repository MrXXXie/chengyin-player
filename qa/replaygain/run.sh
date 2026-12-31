#!/usr/bin/env bash
# Compile the actual metadata/container sources and synthetic fixtures; no device or network.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${GRADLE_LIB:?point this at the Gradle distribution lib directory}"
android="${ANDROID_JAR:-${ANDROID_HOME:?set ANDROID_HOME or ANDROID_JAR}/platforms/android-36/android.jar}"
out="${OUT_DIR:-build/qa/replaygain}"
std=("$GRADLE_LIB"/kotlin-stdlib-[0-9]*.jar)
base=app/src/main/java/dev/localaudio/player
mkdir -p "$out"
java -Xmx512m -cp "$GRADLE_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -cp "${std[0]}:$android" -d "$out/check.jar" \
  "$base/data/LocalTagReader.kt" "$base/data/LosslessHeaders.kt" \
  "$base/audio/WavLayout.kt" "$base/audio/AiffLayout.kt" "$base/audio/DsdFiles.kt" \
  qa/replaygain/ReplayGainTagsCheck.kt
java -Xmx128m -cp "$out/check.jar:${std[0]}:$android" dev.localaudio.player.qa.ReplayGainTagsCheckKt "$out"
