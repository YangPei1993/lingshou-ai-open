# 开源版本验证

首个公开快照：核心测试 196 项全部通过；项目检查、报告测试、Android Debug/Release 构建和 Lint 通过。Android 36.1 离线模拟器上，仪器测试 168 项通过、0 项失败，另有 3 项按需测试未启用（真实模型连接、显示器截图、系统权限弹窗）。

上述为本地结果。首轮 [GitHub Actions](https://github.com/YangPei1993/lingshou-ai-open/actions/runs/45331379389) 的构建检查通过，但 Android 14 模拟器的一项模型选择 UI 测试未找到预期控件，不能据此宣称所有 CI 测试均通过。

使用 JDK 17 和 Android SDK，在仓库根目录运行：

```bash
./tools/test-core.sh
python3 tools/check-project.py
python3 tools/test-report.py
./gradlew :app:assembleDebug :sandbox:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :app:assembleRelease
```

在专用模拟器执行仪器测试。测试脚本会安装沙盒和调试包，不要选择日常使用的手机：

```bash
ANDROID_SERIAL=emulator-5554 ./tools/test-android.sh --connected
```

回归覆盖支付按钮确认与确认失效、严格模式的危险场景、已识别风险点击的拦截、系统设置启动限制，以及图像动作派发前的新鲜度验证。模型输出不能替代用户确认或设备侧复核。

默认仪器测试不要求真实模型密钥。虚拟时钟测试不等于真机两小时耐久，设备验收步骤见 [DEVICE_ACCEPTANCE.md](DEVICE_ACCEPTANCE.md)。
