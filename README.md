# Voxen

<p align="center">
  <strong>独立于输入法的 Android 全局悬浮 AI 语音输入助手</strong><br/>
  Standalone Floating AI Voice Input Assistant for Android — Local True-Streaming ASR + Decoupled LLM Refinement
</p>

<p align="center">
  <a href="https://github.com/ZTKyo/voxen-android/releases"><img src="https://img.shields.io/github/v/release/ZTKyo/voxen-android?style=flat-square&color=141418" alt="Release"/></a>
  <a href="https://github.com/ZTKyo/voxen-android/actions"><img src="https://img.shields.io/github/actions/workflow/status/ZTKyo/voxen-android/android-ci.yml?style=flat-square" alt="Android CI"/></a>
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-MITNC--1.0-red?style=flat-square" alt="License: MITNC-1.0"/></a>
  <img src="https://img.shields.io/badge/Android-9%2B%20(API%2028–36)-3DDC84?style=flat-square" alt="Android 9+"/>
  <img src="https://img.shields.io/badge/Kotlin-2.1%20%7C%20Jetpack%20Compose-7F52FF?style=flat-square" alt="Kotlin & Compose"/>
</p>

---

**Voxen** 不是传统键盘输入法，而是一个独立于任何键盘运行的全局悬浮式 AI 语音助手。你无需放弃习惯的输入法：点击任意应用的输入框时悬浮球自动浮现，收起键盘自动隐藏；单击开说、再点即落字，支持**端侧真流式离线识别（永久免费）**、**云端真流式 WebSocket**、**输入框原地边说边出字**以及**可解耦的 AI 文本纠错与需求整理**。

> 重点针对 **Android 13–16** 及 **小米 HyperOS 3** 做了深度交互、权限与后台保活适配。

---

## 核心特性

### 1. 极简五态悬浮球与零打扰交互
- **智能显隐**：借助最小权限无障碍服务，仅在输入框聚焦时弹出（44dp），静置 2.5 秒后优雅缩回为 34dp 半透明轻贴屏边小球，收起键盘自动隐藏。
- **录音态**：46dp 墨黑圆球内呈现丝滑 5 柱声波律动条，球缘环绕低饱和流彩渐变呼吸光晕，支持旁侧一键取消并自动擦除草稿。
- **整理态**：不拉成长进度条，在等大 46dp 圆内渲染「流光彗星圆环」转圈动效，填入完成轻闪对勾回弹。
- **原地流式上字（方案 A）**：利用 Android 13–16 原生 `AccessibilityInputConnection`，说话同时在光标处零剪贴板差量实时上字；若开启 AI 润色，停说后原地差量替换为最终成稿。
- **长按快切模式**：长按悬浮球即可在任意应用中秒切处理模式或一键复制上一段转录内容。

### 2. 语音识别（ASR）与 AI 文本处理（LLM）彻底解耦
支持完全独立配置 ASR 与 LLM 的协议、Base URL、API Key、模型名与提示词：

| 语音识别引擎（ASR） | 类型 | 延迟与特点 | 费用 |
|---|---|---|---|
| **X-ASR 480ms 真流式**（推荐） | 本机离线（`sherpa-onnx`） | ~128MB 一键下载；**原生逐字真流式不乱跳**，自带中文标点与自然大小写，中英混说及术语准确率优秀，0 排队无视 VPN | 永久免费 |
| **SenseVoiceSmall INT8** | 本机离线（`sherpa-onnx`） | ~228MB；支持中/英/粤/日/韩 5 语种 | 永久免费 |
| **火山豆包流式 ASR 2.0** | 云端二进制 WebSocket | 边说边传 + 原生口语顺滑（`enable_ddc`），可开启免二次大模型实现 200ms 级上屏 | 按量极低 |
| **阿里百炼 Qwen3-ASR** | 云端真流式 WebSocket | 16kHz PCM 直连，中英混说与抗噪优秀 | 新号含免费额度 |
| **OpenAI 兼容 HTTP / Realtime** | 通用兼容协议 | 兼容硅基流动、Groq、OpenAI、阶跃、自建 Speaches；批处理自动硬件压缩 32kbps AAC（体积直降 ~88%）并预热 TLS 连接池 | 视服务商 |

### 3. 三种内置文字处理模式 + 零延迟精修与事实护栏
- **忠实转写**：最大限度保留原话措辞与语气，默认 0ms 直出。
- **轻度纠错（默认）**：清理口头禅与口吃重复、纠正同音错字并补全自然标点，严格禁止擅自改写原意或近义词替换（`temperature = 0`），支持**短句极速直出**（≤8/12 字无口头禅直接跳过大模型）。
- **需求整理**：将冗长口述整理为结构清晰的 AI 任务指令（类似千问输入法需求整理模式），可搭配 DeepSeek 等强推理/强写作模型。
- **微秒级确定性精修（`TranscriptRefiner`）**：
  - 英文全大写转自然大小写、自动合并 `J S O N → JSON`、版本号口语 `v four → V4` 归一；
  - 带单位汉字数字纯代码规整（如「三百六十五点八兆」→ `365.8兆`），杜绝大模型猜错小数点；
  - 调用 Android 10+ 内置 ICU 拼音对**专业术语词典**做微秒级同音/近音吸附（如 `硅迹流动 → 硅基流动`、`消耗剂 → 消泡剂`）；
  - **数字与否定事实护栏（`OutputGuard`）**：拦截大模型篡改数值、反转数字顺序（如 `23毫秒不是32毫秒`）或增删否定词，异常时自动回退原文。

### 4. 隐私安全、低耗电与可观测性
- **硬件密钥加密**：API Key 与 AppID 均通过 `AndroidKeyStore`（硬件级 AES-256-GCM）加密存储于应用私有目录，`allowBackup="false"`，无中转服务器、无埋点。
- **敏感输入框自动回避**：密码框、支付/银行/验证码场景自动隐藏并拦截填入。
- **最小权限无障碍 & 按需提权麦克风**：待机仅声明 `specialUse` 前台服务（不触发绿色麦克风圆点），仅在录音瞬间动态提升为 `specialUse|microphone` 并随即降级。
- **6 阶段耗时面板 & 零丢音重试**：每条记录均展示 `停麦 / AAC压缩 / 识别 / AI整理 / 上屏 / 总等待` 毫秒级拆解；识别或网络异常时本地保留录音，支持一键重试。

---

## 系统架构

```mermaid
flowchart LR
    A["AudioCaptureEngine<br/>16kHz PCM16 采集 + 内存镜像"] --> B["流式 / 离线 / 批处理 ASR<br/>X-ASR 真流式 · 豆包 2.0 · 百炼 · SenseVoice"]
    B --> C["TranscriptRefiner<br/>英文大小写 · 数字规整 · ICU 拼音术语吸附"]
    C -->|实时部分文本| F["StreamingTextDiff<br/>输入框光标原地零剪贴板差量上字"]
    C -->|停说最终稿| D{"快速旁路判断<br/>忠实 / 豆包顺滑 / 短句直出"}
    D -->|跳过 LLM 0ms| G["OutputGuard & 词典替换"]
    D -->|进入 LLM| E["LlmPostProcessor<br/>轻度纠错 / 需求整理"]
    E --> G["OutputGuard<br/>数字与否定事实护栏 + 替换表"]
    G --> H["TextInsertionEngine<br/>原地差量定稿 / 四级兜底填入"]
    H -.异步后置.-> I["HistoryRepository<br/>SQLite WAL + 6 阶段耗时"]
```

---

## 快速开始

### 方式一：直接下载安装包（推荐）
前往 [GitHub Releases](https://github.com/ZTKyo/voxen-android/releases) 下载最新 `arm64-v8a` APK 直接安装（支持 Android 9+，推荐 Android 13–16 体验完整零剪贴板流式直填）。

### 方式二：从源码编译

**环境要求**
- **JDK 17**（注意：AGP 8.9 + Gradle 8.11.1 兼容 JDK 17）
- **Android SDK 36**（`compileSdk = 36`，`buildToolsVersion = "36.0.0"`）
- 项目已内置 `app/libs/sherpa-onnx-2.0.4.aar`，克隆后无需手动下载 native 依赖即可直接编译。

```bash
git clone https://github.com/ZTKyo/voxen-android.git
cd voxen-android

# Windows PowerShell
.\gradlew.bat testDebugUnitTest assembleDebug

# Linux / macOS（若使用系统 Gradle 8.11.1+）
gradle testDebugUnitTest assembleDebug
```

编译产物位于：`app/build/outputs/apk/debug/app-debug.apk`。

---

## 小米 / HyperOS 3（Android 16）权限与保活指引

Android 13–16 对侧载 APK 的无障碍权限有系统级保护，按应用内引导 20 秒即可完成：

1. **解锁受限设置**：先在「设置 → 无障碍 → 已下载的应用」点一次 Voxen → 前往「应用信息」点右上角 `⋮`（或底部）选择 **「允许受限设置」** 并验证指纹 → 返回即可打开无障碍开关。
2. **后台稳态设置**：在应用信息中开启 **「自启动」**、**「后台弹出界面」**、将省电策略设为 **「无限制」**，并可在多任务界面长按 Voxen 卡片加锁（🔒）。
3. **VPN 分流建议**：若手机常开代理，建议将 Voxen（或国内 API 域名）设为直连，可大幅降低云端接口延迟；使用**本机离线 X-ASR / SenseVoice** 则完全不受 VPN 影响。

---

## 推荐引擎搭配

- **永久 0 元 / 极速稳态**：`本机离线 X-ASR 480ms 真流式` + `智谱 glm-4-flash`（免费）或 `DeepSeek`（配合短句直出 `≤12字`）
- **云端速度与质量双天花板**：`火山豆包流式 ASR 2.0`（开 `enable_ddc` + 跳过二次大模型）+ `DeepSeek`（仅「需求整理」触发）

---

## 目录结构

```text
app/src/main/java/com/voxen/app/
├── audio/            # 16kHz PCM 采集、VAD 能量检测、硬件 AAC 压缩、WAV 编解码
├── core/
│   ├── crypto/       # AndroidKeyStore 硬件级 AES-256-GCM 密钥仓库
│   ├── diag/         # 独立 :crash 进程零依赖崩溃诊断页
│   ├── model/        # 配置模型、三套内置模式与提示词、6 阶段耗时记录
│   └── storage/      # DataStore 设置仓库、SQLite WAL 历史库、失败音频保留
├── engine/           # X-ASR/SenseVoice 端侧引擎、豆包/百炼/OpenAI 流式与批处理、TranscriptRefiner、LlmPostProcessor、OutputGuard
├── service/          # 最小权限无障碍、四级填字与流式差量引擎、前台服务、五态悬浮球 UI
└── ui/               # Jetpack Compose 极简纸白/墨黑界面、HyperOS 引导、原创 3×3 声阵图标
```

---

## 致谢

- [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（Apache-2.0）：强大的端侧语音推理运行时
- [X-ASR](https://github.com/Gilgamesh-J/X-ASR) & [FunAudioLLM/SenseVoice](https://github.com/FunAudioLLM/SenseVoice)：优秀的开源中英语音识别模型
- [PrashikshitSaini/voicey](https://github.com/PrashikshitSaini/voicey)（MIT）：Android 悬浮语音交互早期架构参考
- [OkHttp](https://github.com/square/okhttp) & [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/)（Apache-2.0）

---

## 开源协议

本项目基于 [MITNC-1.0（MIT + NO CLAUDE）](./LICENSE) 开源，欢迎提 Issue、PR 与二次定制。
