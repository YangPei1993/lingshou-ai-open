# Android 官方参考资料

本版查阅日期：2026-11-02。固定保留V3使用的AGP8.7.3 / Kotlin2.0.21工具链，不声称它们是最新版本。

- 单调时间、深睡眠和Handler调度时钟：
  https://developer.android.com/reference/android/os/SystemClock
- Android14+前台服务类型与specialUse声明：
  https://developer.android.com/develop/background-work/services/fgs/service-types
- 用户可以停止正在运行的前台服务App；系统可能不发送回调：
  https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping
- Activity的FLAG_KEEP_SCREEN_ON与后台行为：
  https://developer.android.com/develop/background-work/background-tasks/awake/screen-on
- PARTIAL_WAKE_LOCK只保持CPU，不保证屏幕常亮：
  https://developer.android.com/reference/android/os/PowerManager
- AccessibilityService截图API30、canTakeScreenshot能力声明：
  https://developer.android.com/reference/android/accessibilityservice/AccessibilityService
- AtomicFile原子文件替换：
  https://developer.android.com/reference/android/util/AtomicFile
- AGP8.7兼容性：Gradle8.9、JDK17、最高API35：
  https://developer.android.com/build/releases/agp-8-7-0-release-notes

这些资料描述平台接口和约束，不证明本项目已完成编译、真机运行或应用商店审核。
