# 灵手 AI · Lingshou AI

**用自然语言操作你授权的 Android 应用。能暂停、能停止，第一次试用不用 API Key。**

[下载预览版 APK](https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1) · [看实录](https://github.com/YangPei1993/lingshou-ai-open/releases/download/v5.3.0-preview.1/lingshou-offline-demo.mp4) · [English](README.en.md) · [MIT](LICENSE)

[![灵手 AI：隔离模拟器中的离线沙盒与运行控制条实录](docs/media/launch-cover.webp)](https://github.com/YangPei1993/lingshou-ai-open/releases/download/v5.3.0-preview.1/lingshou-offline-demo.mp4)

*上图和视频来自签名预览版的离线沙盒。演示的是本机探索、暂停和停止入口，不是云端 Agent 推理。*

<details>
<summary>在 GitHub 内展开 23 秒演示（无需下载）</summary>

![灵手 AI 离线试跑：启动沙盒、自动探索、暂停与停止控件](docs/media/offline-demo.gif)

</details>

**先离线试用，再接入模型。** 比如，完成试跑后可以在会话页发给 Agent：「打开沙盒的『查看详情』，告诉我当前关卡，然后停止。」模型提出下一步，手机核对目标应用、界面和安全限制，执行过程会显示在会话里。

## 能做什么

| 你想做的事 | 用哪种方式 |
| --- | --- |
| 「打开详情，读出当前关卡，然后停」 | **Agent**：按目标浏览界面，完成后在会话中回答 |
| 「看见『下一关』就点一下；没有就等待」 | **规则模式**：按你写的条件执行，默认只点精确白名单里的控件 |
| 「把一个应用里的信息整理到另一个应用」 | **跨应用任务**：只跟随本次任务授权的应用，不把已安装应用列表发给模型 |
| 「接下来 30 分钟持续检查」或「每周一 9 点跑一次」 | **持续任务 / 定时任务**：前者在同一轮内继续观察，后者在指定时间启动可见会话 |
| 「按我的笔记和步骤完成任务」 | **助手工具**：本机知识库检索、可编辑技能、任务记忆，以及由用户配置的 MCP 服务 |

**不是固定坐标宏，也不是无限权限的手机遥控器。** 有可读控件时优先使用 Android 无障碍节点；需要图像时可启用视觉模型和本机 OCR。暂停、停止、请求预算、应用范围和执行前校验由设备端控制。

## 快速开始

在 [预览版下载页](https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1) 下载并安装**灵手 AI**和**离线沙盒**两个 APK。建议用 ARM 备用机或 ARM64 模拟器；系统需 **Android 8.0+（API 26）**，截图感知需 **Android 14+**。预览包用专用证书签名；如果手机已有不同签名的版本，不能直接覆盖，请优先使用备用设备，不要为试用删除已有数据。

1. **先离线跑一次。** 在测试设备上手动开启「灵手 AI」无障碍服务，并允许通知，以便运行时随时停止。从会话页左上角菜单进入「测试工具」，目标选「内置离线沙盒」。保持模型关闭、规则留空，建议时长设为 1 分钟；默认白名单已包含沙盒按钮。勾选授权后点「开始测试」，再试着展开悬浮条、暂停或停止。
2. **再试 Agent。** 在「设置 → 模型」保存自己的 API Key 并测试连接。感知选**仅文本**，保持「完全放开」和视觉坐标点击关闭。回到会话页选沙盒，发送上面的示例目标，查看并确认外发范围。Agent 需要支持工具调用的模型。

> 离线试用不联网，也不会理解自然语言目标。Agent 和规则模式需要模型服务；仅文本模式不发截图，但会发送完成任务所需的界面文字和上下文。

### 从源码构建

准备 **JDK 17、Android SDK Platform 35、adb**。若用 x86_64 模拟器，在构建命令末尾加 `-PextraAbi=x86_64`。

```bash
git clone https://github.com/YangPei1993/lingshou-ai-open.git
cd lingshou-ai-open
./gradlew :app:assembleDebug :sandbox:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r sandbox/build/outputs/apk/debug/sandbox-debug.apk
```

首次构建会下载依赖和 Gradle。如果找不到 SDK，请设置 `ANDROID_HOME`，或在本机 `local.properties` 中配置 `sdk.dir`。若连接了多台设备，请用 `adb -s <序列号> install ...` 明确指定测试设备。

## 隐私与安全

- **云端截图须明确同意。** 仅发送到你确认的模型地址，应用不将截图写入磁盘、聊天或报告。使用图像模式时，画面可能包含键盘；不要在有敏感内容的页面开启图像传输。
- **默认不点视觉坐标。** 严格模式对按钮使用精确白名单；派发前再次核对目标应用、页面或截图时效。模型返回的文字或坐标本身不授予权限。
- **高权限仍有限制。** 「完全放开」默认关闭，开启须二次确认。已识别的出款控件仍须在悬浮条逐次确认；凭据、验证码及卡号等敏感输入仍被拒绝。不会主动打开安装器、系统设置或自动解锁手机。
- **密钥和本机数据可控。** API Key 由 Android Keystore 加密并绑定服务来源；知识库在本机搜索，仅在助手检索时发送命中的片段。经验记忆可查看、删除或关闭。

界面识别是启发式判断，不保证识别所有风险。请在测试设备或无敏感数据的环境中先试用。

## 工程与验证

| 模块 | 职责 |
| --- | --- |
| `app/` | Compose 会话、Android 无障碍执行、模型接入和设备侧存储 |
| `core/` | 任务状态机、白名单、安全门禁、请求预算与检查点 |
| `sandbox/` | 可复现的离线导航页面，包含用于测试的模拟风险场景 |

```bash
./tools/test-core.sh
python3 tools/check-project.py
python3 tools/test-report.py
```

[架构](docs/ARCHITECTURE.md) · [验证结果与限制](docs/VALIDATION.md) · [设备验收](docs/DEVICE_ACCEPTANCE.md) · [CI 记录](https://github.com/YangPei1993/lingshou-ai-open/actions) · [更新记录](CHANGELOG.md)

## 一起改进

欢迎通过 [Issue](https://github.com/YangPei1993/lingshou-ai-open/issues) 分享一个希望自动化的场景，或附上 **Android 版本、运行模式、最短复现步骤和预期结果**。请不要贴 API Key、个人账号信息或未经脱敏的截图。

想贡献代码？从沙盒复现、模型兼容性或无障碍回归测试入手。涉及权限或派发的改动，请附上拒绝路径的回归测试。觉得有用，可以点 ⭐ 收藏。

源码采用 [MIT 许可证](LICENSE)，第三方依赖保留各自的许可证。
