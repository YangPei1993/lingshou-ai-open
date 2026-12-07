<div align="center">

# Lingshou AI · 灵手 AI

**Open-Source, Consent-First Android AI Agent (No Root) · Autonomous Mobile App Automation**

Automate Android apps you explicitly authorize (such as WeChat, Xiaohongshu / RedNote, Feishu, shopping, or notes apps) with natural language: the model only **proposes** the next action, while the phone **enforces** what can actually run.<br/>
Built with **Accessibility + Vision / On-Device OCR**, **Cross-App Workflows**, **Optional Shizuku Virtual Display**, and **MCP / Skills / Local RAG**.

[![GitHub Release](https://img.shields.io/github/v/release/YangPei1993/lingshou-ai-open?include_prereleases&label=Preview%20APK&color=2563eb)](https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white)](#quick-start)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](#architecture)
[![Protocol](https://img.shields.io/badge/Model-OpenAI%20%2F%20Anthropic%20BYOK-10b981)](docs/GUIDE.md)
[![MCP](https://img.shields.io/badge/Extensible-MCP%20%7C%20Skills%20%7C%20RAG-f59e0b)](docs/GUIDE.md)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

<h3>
  <a href="https://yangpei1993.github.io/lingshou-ai-open/demo/">▶ 30s Interactive Demo</a>
  &nbsp;·&nbsp;
  <a href="https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1">⬇ Download Preview APKs</a>
  &nbsp;·&nbsp;
  <a href="docs/ARCHITECTURE.md">📐 Architecture</a>
  &nbsp;·&nbsp;
  <a href="README.md">简体中文</a>
</h3>

</div>

---

<div align="center">
  <a href="https://yangpei1993.github.io/lingshou-ai-open/demo/">
    <img src="docs/media/canvas-demo.gif" alt="Lingshou AI walkthrough from chat goal and consent to browsing mock camping notes and returning a checklist" width="880" />
  </a>
  <br/>
  <sub>
    Click above for the <a href="https://yangpei1993.github.io/lingshou-ai-open/demo/">interactive web walkthrough</a> (illustrative flow with fictional mock notes, not a real third-party app or model recording) |
    Watch actual preview-build footage: <a href="https://github.com/YangPei1993/lingshou-ai-open/releases/download/v5.3.0-preview.1/lingshou-offline-demo.mp4">23s Offline Sandbox Recording</a>
  </sub>
</div>

<br/>

## Why Lingshou AI?

Giving an AI agent control over a smartphone usually hits two hard walls: **brittle coordinate macros break across screens, while unconstrained GUI agents risk accidental payments, rogue messages, or silent screenshot leaks.**

Lingshou AI is designed **consent-first** from the ground up:

```mermaid
flowchart LR
    U["Natural-Language Goal"] --> A["Hybrid Perception<br/>Accessibility Tree / Vision / On-Device OCR"]
    A --> M["Cloud LLM (BYOK)<br/>Proposes Next Action Only"]
    M --> G{"On-Device Safety Gate<br/>App Scope · Screen Freshness<br/>Allowlist · Money & Credential Floors"}
    G -- "Allow / User Overlay Confirm" --> E["Accessibility Action / Shizuku Virtual Display"]
    G -- "Deny" --> S["Block Dispatch & Log Reason"]
    E --> R["Live Chat Progress · Pause / Stop Anytime"]
```

### How It Compares

| Dimension | Fixed-Coordinate Macros | Unconstrained GUI Agents | **Lingshou AI** |
| --- | --- | --- | --- |
| **UI Grounding** | Static coordinates | Continuous cloud screenshots | **Accessibility nodes first**, optional Vision + on-device OCR when needed |
| **Root Required** | Often required | Often needs ADB / Root | **No Root** (standard Accessibility; optional Shizuku for virtual display) |
| **Safety Enforcement** | None | Model output executes directly | **Independent on-device checks**: allowlists, pre-dispatch revalidation, money/credential floors |
| **Foreground Usage** | Locks main screen | Locks main screen | Optional **Shizuku virtual display** to keep runs off your main screen |
| **Extensibility** | Static scripts only | Screen clicks only | Built-in **Local BM25 Knowledge Base + `SKILL.md` Skills + Task Memory + Remote MCP** |
| **First-Run Friction** | Script authoring | API key required upfront | **Included offline sandbox APK** — test exploration and controls with zero keys |

---

## Key Capabilities

- **Hybrid Perception without Root**: Prefers Android accessibility controls (runs in text-only mode without sending screenshots); optionally combines a vision model and **on-device OCR (ML Kit)** for canvas-heavy screens.
- **Five Bounded Execution Modes**:
  - **Agent**: Navigate authorized apps toward a natural-language goal and report structured results in chat.
  - **Rules**: Follow explicit natural-language conditions while defaulting to exact button allowlists.
  - **Cross-App Workflows**: Follow only apps explicitly authorized for the current task (installed app lists are never sent to the model).
  - **Continuous & Scheduled Runs**: Observe within a bounded session (1–1440 min) or trigger visible runs on a schedule (only when screen is on and unlocked; never unlocks the device silently).
  - **Assistant Tools**: Combine screen tasks with **local BM25 knowledge search**, user-reviewed **`SKILL.md` skills**, **experience memory / task journals**, and **user-configured HTTPS MCP servers**.
- **Optional Shizuku Background Virtual Display**: On devices where you install and authorize Shizuku, target apps can run on an isolated virtual display with every safety gate intact (falls back to foreground when unavailable).
- **BYOK Model Support**: Works with **OpenAI-compatible (`chat/completions`)** and **Anthropic (`/v1/messages`)** endpoints. API keys are encrypted via **Android Keystore** and bound to the service origin.

### Example Personal Automation Workflows

Works across standard Android apps you authorize (e.g., **WeChat**, **Xiaohongshu / RedNote**, **Feishu / DingTalk**, **e-commerce**, **notes**, or **browsers**) without private app APIs or root:

| Natural-Language Request | How Lingshou AI Runs It |
| --- | --- |
| *"Browse my saved Xiaohongshu camping notes and compile a gear checklist"* | **Agent**: Navigates pages, extracts key details, and returns a structured summary in chat |
| *"Collect schedule/order details from WeChat and organize them into my notes app"* | **Cross-App**: Matches only the apps explicitly authorized for the task on device |
| *"Compare specs and prices across a few listings in my shopping app"* | **Hybrid Perception + Safety Floors**: Summarizes info while blocking any payment/checkout tap unless you confirm on the overlay |
| *"Watch this page for 30 minutes and act on matching updates, or run every Monday at 9 AM"* | **Continuous / Scheduled + Skills & Knowledge**: Bounded runs with pause/stop always visible |

---

## Quick Start

> [!TIP]
> **Zero-risk first run**: Install both **Lingshou AI** and the **Offline Sandbox** APKs to test on-device exploration, overlay pause/stop controls, and safety guards without any network, account, or API key. (Note: the app UI is currently primarily in Chinese.)

### 1. Install Preview APKs

Download both APKs from the [**Preview Release**](https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1):
1. `lingshou-ai-5.3.0-preview.1.apk` (controller app)
2. `lingshou-sandbox-1.0.apk` (offline sandbox with mock navigation and mock risk dialogs)

> Requirements: **Android 8.0+ (API 26)**; screenshot-based perception requires **Android 14+**. Use a spare ARM device or ARM64 emulator.

<details>
<summary>⚠️ Signing & Verification Notes</summary>

- Preview builds use a dedicated release key; if you already have a build signed with another key, use another test device rather than deleting existing data.
- Verify checksums with `SHA256SUMS.txt`: `shasum -a 256 -c SHA256SUMS.txt`.

</details>

### 2. Try Offline Exploration (No API Key)

1. Manually enable the Lingshou AI accessibility service and allow notifications on your test device.
2. Open **测试工具** (Test tools) from the top-left chat menu and select the offline sandbox.
3. Leave the model disabled and the rule field empty, set a `1-minute` limit (default allowlist covers sandbox buttons), confirm authorization, and start — then test pausing or stopping from the floating overlay.

### 3. Connect Your Model for Agent Mode

1. Configure a tool-calling model and your own API key in **设置 → 模型** (Settings → Model) and test the connection.
2. Start with **仅文本** (Text-only) perception, keeping expanded access and visual coordinate taps off.
3. Select the sandbox in chat, send:
   > *“Open ‘查看详情’ (View details), tell me the current level, and stop.”*
4. Review the outbound data consent dialog and watch each verified step in chat.

<details>
<summary>🛠️ Build from Source (JDK 17, Android SDK Platform 35, adb)</summary>

```bash
git clone https://github.com/YangPei1993/lingshou-ai-open.git
cd lingshou-ai-open
./gradlew :app:assembleDebug :sandbox:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r sandbox/build/outputs/apk/debug/sandbox-debug.apk
```

Add `-PextraAbi=x86_64` for an `x86_64` emulator.

</details>

---

## Safety & Privacy Floors

Lingshou AI defaults to conservative permissions, and **two safety floors remain enforced even in expanded access ("Full Access") mode**:

- **Explicit, Origin-Bound Consent**: Cloud screenshots require visible user consent, are sent only to your confirmed endpoint, and are never saved to disk, chat logs, or reports. Changing the model endpoint revokes expanded access and scheduled outbound consent. Text-only mode still sends task-relevant UI text and context.
- **Pre-Dispatch On-Device Revalidation**: Visual coordinate taps default to off. Before dispatching an action, the device rechecks the target package, screen state, and screenshot freshness. Model text or coordinates never grant permission.
- **Hard Floors**:
  1. **Outgoing Money**: Recognized payment, transfer, top-up, purchase, order, withdrawal, or password-free payment controls always require a manual confirmation tap on the overlay (invalidated if the screen changes).
  2. **Sensitive Inputs & System Boundaries**: Password, OTP/verification-code, card/ID fields, and long digit strings are refused. Installers, permission settings, and screen unlocking are never actively triggered.
- **Local Control**: API keys live only in Android Keystore (AES-GCM); local knowledge is searched on device and only retrieved passages are sent when called; experience memory and task journals can be inspected, deleted, or turned off.

> [!NOTE]
> UI risk detection is heuristic, not a guarantee. Evaluate on a dedicated test device without sensitive data, and avoid enabling cloud screenshots on pages showing sensitive inputs or keyboards.

---

## Architecture

Pure Kotlin policy and state-machine logic (`core/`) is decoupled from the Android host (`app/`) for fast JVM regression testing:

| Module | Responsibility |
| --- | --- |
| `core/` | Pure Kotlin engine: task state machine, allowlists, safety policies, request budgets, checkpoints, knowledge/memory/skills/MCP policies |
| `app/` | Jetpack Compose chat UI, Android Accessibility execution, on-device ML Kit OCR, Shizuku virtual display adapter, model clients |
| `sandbox/` | Offline, network-free sandbox APK with mock risk scenarios for safe verification |

```bash
./tools/test-core.sh
python3 tools/check-project.py
python3 tools/test-report.py
```

See [Architecture](docs/ARCHITECTURE.md) · [Validation & Limits](docs/VALIDATION.md) · [Device Acceptance](docs/DEVICE_ACCEPTANCE.md) · [CI Runs](https://github.com/YangPei1993/lingshou-ai-open/actions) · [Changelog](CHANGELOG.md).

---

## Contribute

- **Share a workflow**: Open an [Issue](https://github.com/YangPei1993/lingshou-ai-open/issues) describing an Android workflow you want automated.
- **Report bugs**: Include Android version, mode, shortest reproduction, and expected behavior (never attach API keys, personal data, or unredacted screenshots).
- **Submit PRs**: Sandbox reproductions, model compatibility fixes, accessibility improvements, and denial-path regression tests for any permission/dispatch changes are especially welcome.

If a consent-first, open-source Android agent resonates with you, consider giving the repo a **⭐ Star**!

---

<div align="center">
  Licensed under the <a href="LICENSE">MIT License</a>. Third-party dependencies retain their respective licenses.
</div>
