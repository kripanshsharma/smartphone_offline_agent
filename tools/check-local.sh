#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/env.sh
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
src=app/src/main/java/com/personalassistant
compile_kotlin -classpath "$classpath" -d "$out" "$src"/{Assistant,Core,Models,NativeSession}.kt \
    "$src"/Replay.kt app/src/testDebug/java
java -cp "$out:$classpath" com.personalassistant.AssistantChecksKt
python3 -B tools/test-prepare.py
