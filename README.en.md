# Lingshou AI · 灵手 AI

**Describe a task for an Android app you authorize. The model suggests the next action; the phone decides whether it can run.**

[Download preview APKs](https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1) · [Watch the offline demo](https://github.com/YangPei1993/lingshou-ai-open/releases/download/v5.3.0-preview.1/lingshou-offline-demo.mp4) · [简体中文](README.md) · [MIT license](LICENSE)

[![An actual Lingshou AI preview running in the offline sandbox, with its stop controls visible](docs/media/launch-cover.webp)](https://github.com/YangPei1993/lingshou-ai-open/releases/download/v5.3.0-preview.1/lingshou-offline-demo.mp4)

*Recorded on an isolated emulator using the signed preview. This shows offline exploration, not cloud Agent inference.*

<details>
<summary>Play the 23-second demo here</summary>

![Lingshou AI starts the sandbox, explores it, then pauses and stops from the overlay](docs/media/offline-demo.gif)

</details>

Lingshou AI is an open-source Android agent for navigating apps, reading information, and automating bounded workflows. It prefers Android accessibility controls over fixed screen coordinates. An optional vision model and on-device OCR can help with screens that expose few controls.

Try this in the included sandbox: **“Open ‘查看详情’ (View details), tell me the current level, and stop.”** The sandbox needs no network, account, or real payment. You can try on-device exploration without a model key; running the natural-language example requires a tool-calling model.

| Mode | What it is for |
| --- | --- |
| **Agent** | Navigate across screens toward a goal and report the result in chat |
| **Rules** | Follow explicit conditions and, by default, act only on exact allowlisted controls |
| **Continuous / scheduled** | Keep observing within one bounded session, or start visible runs at configured times |
| **Assistant tools** | Search local notes, reuse skills, and call user-configured MCP tools |

## Quick start

Install both APKs from the [preview release](https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1) on a spare ARM device or ARM64 emulator. The app supports **Android 8.0+**; screenshot-based perception requires **Android 14+**. If you already have a build signed with another key, use another test device instead of removing your existing installation.

1. Manually enable the Lingshou AI accessibility service and allow notifications on your test device. The app UI is primarily Chinese.
2. Open **测试工具** (Test tools) via the chat menu. Select the offline sandbox, leave the model disabled and the rule field empty, and set a one-minute limit. The default allowlist covers the sandbox buttons. Confirm authorization, start the test, then try stopping it from the overlay.
3. For Agent mode, configure a tool-calling model and your own API key in **设置 → 模型** (Settings → Model). Keep expanded access and coordinate taps off, choose text-only perception, then select the sandbox in chat and review consent before starting.

### Build from source

You'll need **JDK 17, Android SDK Platform 35, and adb**. Add `-PextraAbi=x86_64` to the build command for an x86_64 emulator.

```bash
git clone https://github.com/YangPei1993/lingshou-ai-open.git
cd lingshou-ai-open
./gradlew :app:assembleDebug :sandbox:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r sandbox/build/outputs/apk/debug/sandbox-debug.apk
```

## Safety and privacy

- Cloud screenshots require explicit consent. They can include the keyboard and are not saved to disk by the app. Text-only mode still shares task-relevant UI text and context with the configured provider.
- Visual coordinate taps default to off. The device checks the target app and revalidates the screen before dispatch; model output does not grant permission.
- Expanded access is off by default. Recognized outgoing-money controls still require confirmation on the device. Sensitive credential input is refused.
- API keys are encrypted through Android Keystore and bound to the service origin. The local knowledge base sends only passages retrieved by the assistant.

UI detection is heuristic, not a guarantee. Start on a dedicated test device without sensitive data.

## Contribute

See [architecture](docs/ARCHITECTURE.md), [validation and limits](docs/VALIDATION.md), or [device acceptance](docs/DEVICE_ACCEPTANCE.md). [Issues](https://github.com/YangPei1993/lingshou-ai-open/issues) are welcome: include the Android version, mode, and the shortest reproduction. Please omit credentials, personal data, and unredacted screenshots.
