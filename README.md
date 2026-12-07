<div align="center">

# 灵手 AI · Lingshou AI

**零 Root · 权限可控的开源 Android AI Agent · 微信 / 小红书等手机 App 自然语言自动操作**

用自然语言全自动操作你授权的手机应用（支持微信、小红书、飞书、钉钉、淘宝、备忘录等任意 Android App）：模型只负责「提建议」，设备端本地裁决「能不能执行」。<br/>
支持 **无障碍 + 视觉/离线 OCR 混合感知**、**跨应用协作**、**Shizuku 后台虚拟屏** 与 **MCP / Skills / 本地知识库**。

[![GitHub Release](https://img.shields.io/github/v/release/YangPei1993/lingshou-ai-open?include_prereleases&label=Preview%20APK&color=2563eb)](https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white)](#快速开始)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](#工程与架构)
[![Protocol](https://img.shields.io/badge/Model-OpenAI%20%2F%20Anthropic%20BYOK-10b981)](docs/GUIDE.md#模型与感知)
[![MCP](https://img.shields.io/badge/Extensible-MCP%20%7C%20Skills%20%7C%20RAG-f59e0b)](docs/GUIDE.md#高级选项)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

<h3>
  <a href="https://yangpei1993.github.io/lingshou-ai-open/demo/">▶ 30 秒在线交互演示</a>
  &nbsp;·&nbsp;
  <a href="https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1">⬇ 下载预览版 APK</a>
  &nbsp;·&nbsp;
  <a href="docs/GUIDE.md">📖 使用指南</a>
  &nbsp;·&nbsp;
  <a href="README.en.md">English</a>
</h3>

</div>

---

<div align="center">
  <a href="https://yangpei1993.github.io/lingshou-ai-open/demo/">
    <img src="docs/media/canvas-demo.gif" alt="灵手 AI：从对话下达目标、确认授权范围、浏览界面到返回结构化结果" width="880" />
  </a>
  <br/>
  <sub>
    点击上方动图体验 <a href="https://yangpei1993.github.io/lingshou-ai-open/demo/">Web 交互式演示</a>（流程示意，采用原创虚构笔记页面，非真实第三方应用或模型实录）｜
    查看真机/模拟器安装实录：<a href="https://github.com/YangPei1993/lingshou-ai-open/releases/download/v5.3.0-preview.1/lingshou-offline-demo.mp4">23 秒离线沙盒运行视频</a>
  </sub>
</div>

<br/>

## 为什么做「灵手 AI」？

给 AI 手机控制权，大家最怕两件事：**一怕写死坐标换台手机就失效，二怕 AI 失控乱点付款、乱发消息或外传隐私截图。**

灵手 AI 的核心设计理念是 **Consent-First（先授权，再执行）**：

```mermaid
flowchart LR
    U["用户下达自然语言目标"] --> A["规划与感知<br/>无障碍树 / 视觉模型 / 本机 OCR"]
    A --> M["云端模型（BYOK）<br/>仅返回「下一步建议」"]
    M --> G{"设备端安全门禁<br/>目标应用 · 页面/截图时效<br/>白名单 · 资金/敏感输入底线"}
    G -- "放行 / 用户悬浮确认" --> E["无障碍执行 / Shizuku 虚拟屏"]
    G -- "拦截" --> S["拒绝派发并记录原因"]
    E --> R["会话实时反馈 · 随时暂停/急停"]
```

### 与常见手机自动化方案的差异

| 维度 | 传统坐标脚本 / 按键精灵 | 裸奔式 GUI Agent | **灵手 AI（Lingshou AI）** |
| --- | --- | --- | --- |
| **元素定位** | 死坐标，换分辨率即失效 | 强依赖持续云端截图 | **无障碍控件树优先**，必要时按需结合视觉模型 + 本机离线 OCR |
| **Root 要求** | 部分能力需 Root | 部分需 ADB / Root | **零 Root**（仅标准无障碍；后台虚拟屏可选 Shizuku） |
| **安全边界** | 无语义风控 | 模型输出即执行 | **设备端独立裁决**：白名单、派发前复核、出款确认、敏感输入硬拒绝 |
| **前台占用** | 独占屏幕 | 独占屏幕 | 支持可选 **Shizuku 后台虚拟屏**，不打断前台使用 |
| **生态扩展** | 纯本地脚本 | 单一屏幕操作 | 内置 **本地 BM25 知识库 + `SKILL.md` 技能 + 任务记忆 + 远程 MCP** |
| **首次体验门槛** | 需写脚本 | 必须先配模型 Key | **自带离线沙盒 APK**，无需联网与 API Key 即可验证全流程 |

---

## 核心能力一览

- **多模态混合感知（零 Root）**：优先读取 Android 无障碍控件树（纯文本模式即可运行，省 Token 且不传图）；遇到自绘界面或复杂页面，可切换**自动 / 混合感知**，结合视觉模型与**本机离线中文 OCR（ML Kit）**定位并二次校验。
- **五种任务形态，覆盖轻量到长周期自动化**：
  - **Agent 模式**：自然语言下达目标，自主跨页探索并在会话中汇总结果。
  - **规则模式**：用自然语言编写条件规则，默认仅点击精确白名单控件，确定性极高。
  - **跨应用任务**：按任务显式声明允许的应用范围（不上传已安装应用列表），在授权应用间搬运与整理信息。
  - **持续观察 & 定时任务**：支持单轮 1–1440 分钟持续巡检，或按日/周/间隔定时启动可见会话（仅亮屏解锁时运行，绝不静默解锁）。
  - **助手工作流**：将手机屏幕操作与**本机知识库检索（BM25）**、**可编辑技能（`SKILL.md`）**、**跨运行任务日志 / 经验记忆**及**用户自配的 HTTPS MCP 工具**组合编排。
- **可选 Shizuku 后台虚拟屏**：在已安装并授权 Shizuku 的设备上，可将目标应用放到隔离虚拟显示器中执行，安全门禁照常生效；设备不支持时自动平滑回退前台。
- **BYOK 自由接入主流模型**：支持 **OpenAI 兼容（`chat/completions`）** 与 **Anthropic（`/v1/messages`）** 协议，API Key 使用 **Android Keystore** 硬件加密并绑定服务源地址。

---

## 典型场景示例

支持在你显式授权的 **微信、小红书、飞书、钉钉、淘宝、备忘录、浏览器等各类手机 App** 中按目标自动浏览、信息提取、整理回复与跨应用流转：

| 你对灵手 AI 说 | 背后的执行方式 |
| --- | --- |
| *「帮我刷一下小红书收藏的露营笔记，整理出一份装备清单发给我」* | **Agent 模式**：在授权应用内自主翻页浏览、提取要点，完成后在聊天页输出结构化结论 |
| *「把微信里的订单或日程信息核对后，整理记录到备忘录 / 飞书里」* | **跨应用任务**：本地匹配本次授权的多个 App，杜绝越权读取无关软件 |
| *「帮我对比一下淘宝 / 电商 App 里这几款产品的参数和价格」* | **混合感知 + 安全底线**：自动检索汇总信息；若触及下单/支付按钮，设备端强制暂停交由用户手动确认 |
| *「接下来 30 分钟盯着指定 App 页面，有新动态就按规则处理」* | **持续任务 / 规则模式**：在请求预算和时长上限内自动值守，悬浮条随时暂停/急停 |
| *「每周一早 9 点按我知识库里的步骤巡检一遍常用 App 并汇总」* | **定时任务 + 本地知识库 + Skills**：到点拉起可见会话，命中片段按需检索 |

> [!NOTE]
> 以上为通用 Android 应用自动化示例，灵手 AI 不内置针对任何特定商业 App 的私有接口或破解逻辑，均通过系统无障碍与你授权的感知方式运行；请仅用于个人效率场景并遵守目标应用的服务条款。

---

## 快速开始

> [!TIP]
> **零成本 3 分钟体验路径**：先装 **灵手 AI + 离线沙盒** 两个 APK，**不配 API Key、不联网、不涉及真实账号与资金**，即可验证完整交互、悬浮急停与安全拦截。

### 第 1 步：下载并安装预览包

前往 [**Preview Release 页面**](https://github.com/YangPei1993/lingshou-ai-open/releases/tag/v5.3.0-preview.1) 下载并安装：
1. `lingshou-ai-5.3.0-preview.1.apk`（主程序）
2. `lingshou-sandbox-1.0.apk`（内置离线沙盒，含模拟导航与模拟风险弹窗）

> 系统要求：**Android 8.0+（API 26）**；图像/截图感知需 **Android 14+**。建议优先使用 ARM 备用机或 ARM64 模拟器。

<details>
<summary>⚠️ 安装与签名注意事项（点击展开）</summary>

- 预览包使用独立发布证书签名；如果设备上已有其他签名的同包名构建，无法直接覆盖安装，请优先使用备用设备，不要为试用删除已有数据。
- 可使用 Release 中的 `SHA256SUMS.txt` 校验安装包完整性：`shasum -a 256 -c SHA256SUMS.txt`。

</details>

### 第 2 步：免 API Key 离线试跑

1. 在测试设备上手动开启「灵手 AI」无障碍服务，并允许通知权限（用于随时急停）。
2. 打开灵手 AI，从会话页左上角菜单进入 **「测试工具」**，目标选择 **「内置离线沙盒」**。
3. 保持模型关闭、规则留空，建议时长设为 `1 分钟`（默认白名单已包含沙盒按钮）。
4. 勾选授权后点击 **「开始测试」**，体验自动探索，并尝试展开悬浮条进行**暂停 / 停止**。

### 第 3 步：接入自己的大模型（体验完整 Agent）

1. 打开 **「设置 → 模型」**，填写你的 OpenAI 兼容或 Anthropic 接口地址与 API Key，点击 **「测试连接」**（Agent 模式需要支持工具调用的模型）。
2. 首次体验建议将感知设为 **「仅文本」**，保持「完全放开」与「视觉坐标点击」关闭。
3. 回到会话页选中沙盒，发送示例目标：
   > *「打开沙盒的『查看详情』，告诉我当前关卡，然后停止。」*
4. 查看并确认外发范围后，即可在会话页实时观察推理步骤、安全核对与最终回答。

> 离线试用不联网，也不会理解自然语言目标；Agent 和规则模式需要模型服务，仅文本模式不发截图，但会发送完成任务所需的界面文字与上下文。

<details>
<summary>🛠️ 开发者从源码构建（JDK 17 + Android SDK Platform 35 + adb）</summary>

```bash
git clone https://github.com/YangPei1993/lingshou-ai-open.git
cd lingshou-ai-open
./gradlew :app:assembleDebug :sandbox:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r sandbox/build/outputs/apk/debug/sandbox-debug.apk
```

- 若使用 `x86_64` 模拟器，请在构建命令末尾追加 `-PextraAbi=x86_64`。
- 首次构建会下载依赖与 Gradle；如未检测到 SDK，请设置 `ANDROID_HOME` 或在本机 `local.properties` 配置 `sdk.dir`。
- 若连接多台设备，请使用 `adb -s <设备序列号> install ...` 明确指定测试机。
- 更多模式与高级选项配置，请查阅 [完整使用指南](docs/GUIDE.md)。

</details>

---

## 隐私与安全底线

灵手 AI 默认以保守安全策略运行，且**即使开启「完全放开」模式，仍有不可绕过的设备端底线**：

- **外发可见且绑定端点**：云端截图必须经过显式同意，仅发往你确认的模型地址，应用本身**不将截图写入磁盘、聊天或报告**；修改模型地址后，高权限与定时外发授权自动失效。使用图像模式时画面可能包含键盘，请勿在敏感页面开启图像传输。
- **派发前设备端二次复核**：默认关闭视觉坐标点击；严格模式对按钮使用精确白名单；每次派发前本机复核目标应用、页面状态与截图时效，模型输出本身不授予任何权限。
- **两条不可逾越的底线**：
  1. **出款资金底线**：已识别的支付、转账、发红包、充值、提现、免密支付等出款控件，必须由用户在悬浮条逐次手动确认（页面变化则旧确认立即失效）。
  2. **敏感输入底线**：自动拒绝向密码、验证码、卡号、支付及证件字段输入内容，拒绝长数字串输入；绝不主动打开安装器、系统设置或自动解锁屏幕。
- **本机数据完全可控**：API Key 经 Android Keystore 加密并绑定服务来源；本地知识库在设备端检索，仅发送助手命中的片段；经验记忆与任务日志可随时查看、删除或关闭。

> [!NOTE]
> 界面识别属于启发式判断，不保证识别所有风险。请在测试设备或无敏感数据的环境中先行试用。

---

## 工程与架构

项目采用纯 Kotlin 核心引擎与 Android 宿主解耦的设计，核心状态机与安全策略可在 JVM 上独立回归验证：

| 模块 | 职责说明 |
| --- | --- |
| `core/` | 纯 Kotlin 核心：任务状态机、精确白名单、安全门禁、请求预算、检查点、知识库/记忆/技能/MCP 策略 |
| `app/` | Jetpack Compose 会话 UI、无障碍执行服务、ML Kit 离线 OCR、Shizuku 虚拟屏适配、模型协议接入 |
| `sandbox/` | 无网络、无广告 SDK、无真实支付的离线沙盒 App，内置模拟风控弹窗，用于安全复现与验收 |

### 本地验证

```bash
./tools/test-core.sh
python3 tools/check-project.py
python3 tools/test-report.py
```

详细设计、测试边界与真机验收清单见：[架构文档](docs/ARCHITECTURE.md) · [使用指南](docs/GUIDE.md) · [验证结果与限制](docs/VALIDATION.md) · [设备验收](docs/DEVICE_ACCEPTANCE.md) · [CI 记录](https://github.com/YangPei1993/lingshou-ai-open/actions) · [更新记录](CHANGELOG.md)

---

## 参与共建

欢迎通过 [Issues](https://github.com/YangPei1993/lingshou-ai-open/issues) 参与改进：

- **分享自动化场景**：说说你最想让 AI 在手机上自动完成的任务，将优先作为迭代与内置 Skill 的参考。
- **反馈问题**：请附上 **Android 版本、运行模式、最短复现步骤和预期结果**，请勿贴出 API Key、个人账号信息或未经脱敏的截图。
- **提交代码**：欢迎从沙盒复现、模型兼容性或无障碍回归测试入手；涉及权限或派发的改动，请附上拒绝路径的回归测试。

如果「安全可控的开源 Android Agent」对你有帮助，欢迎点一个 **⭐ Star** 收藏支持！

---

<div align="center">
  源码采用 <a href="LICENSE">MIT 许可证</a> 开源，第三方依赖保留各自的许可证。
</div>
