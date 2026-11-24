#!/usr/bin/env bash
# Android 编译回归；--connected 额外在一台专用测试设备上运行仪器测试（AndroidX Test / JUnit 4）。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GRADLE_BIN="${GRADLE_BIN:-$ROOT/gradlew}"
TASKS=(:core:coreCheck :app:assembleDebug :sandbox:assembleDebug :app:assembleDebugAndroidTest)
if [[ "${1:-}" == "--connected" ]]; then
  # connectedAndroidTest 默认会在所有已连接设备上安装并运行；必须明确指定一台专用测试设备（模拟器或测试机）。
  : "${ANDROID_SERIAL:?请设置 ANDROID_SERIAL，明确选择专用测试设备}"
  export ANDROID_SERIAL
elif [[ $# -ne 0 ]]; then
  echo "Usage: $0 [--connected]" >&2
  exit 2
fi
cd "$ROOT"
"$GRADLE_BIN" "${TASKS[@]}" --console=plain --no-daemon
if [[ "${1:-}" == "--connected" ]]; then
  # 部分测试以离线沙盒为目标应用；不授予运行时权限、不开启无障碍服务。
  adb -s "$ANDROID_SERIAL" install -r "$ROOT/sandbox/build/outputs/apk/debug/sandbox-debug.apk"
  # Gradle 根据测试结果决定退出码；报告在 app/build/reports/androidTests/connected/。
  "$GRADLE_BIN" :app:connectedDebugAndroidTest --console=plain --no-daemon
fi
