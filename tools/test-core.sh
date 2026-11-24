#!/usr/bin/env bash
# 核心层检查（纯 Kotlin，不需要 Android SDK）。有 kotlinc 时直接编译运行；没有时用 Gradle 的 :core:coreCheck（同一套检查）。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if command -v kotlinc >/dev/null; then
  mkdir -p "$ROOT/core/build"
  SOURCES=()
  while IFS= read -r file; do SOURCES+=("$file"); done < <(find "$ROOT/core/src" -name '*.kt' -type f | sort)
  kotlinc "${SOURCES[@]}" -jvm-target 17 -include-runtime -d "$ROOT/core/build/core-checks.jar"
  java -jar "$ROOT/core/build/core-checks.jar"
else
  echo "kotlinc not found; running :core:coreCheck through Gradle" >&2
  "${GRADLE_BIN:-$ROOT/gradlew}" :core:coreCheck --console=plain --no-daemon -q
fi
