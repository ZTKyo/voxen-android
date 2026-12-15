package com.voxen.app.core.model

import kotlinx.serialization.Serializable

/**
 * 语音识别传输协议：
 * 覆盖端侧离线极速（sherpa-onnx SenseVoice）、云端真流式（豆包 2.0 / 阿里百炼 / OpenAI Realtime）及通用兼容 HTTP。
 */
@Serializable
enum class AsrProtocol(val label: String, val badge: String, val summary: String) {
    LOCAL_SENSEVOICE_ONNX(
        label = "本机离线极速（SenseVoice）",
        badge = "本地 · 免费",
        summary = "小米 14 骁龙 8 Gen 3 本地离线推理 · 0 排队、0 上传、停说约 100–250ms 出字，永久免费",
    ),
    DOUBAO_STREAMING_WS(
        label = "火山豆包流式 ASR 2.0",
        badge = "真流式 + 顺滑",
        summary = "边说边传二进制 WebSocket · 内置口语顺滑去口头禅（enable_ddc），停说约 150–350ms 出字",
    ),
    DASHSCOPE_REALTIME_WS(
        label = "阿里百炼真流式",
        badge = "流式 WS",
        summary = "边说边传 16kHz PCM · 适配 qwen3-asr-flash-realtime，中文中英混说极准，停说约 200–400ms",
    ),
    OPENAI_REALTIME_WS(
        label = "OpenAI Realtime 真流式",
        badge = "流式 WS",
        summary = "标准 OpenAI Realtime Transcription · 适配 gpt-4o-mini-transcribe 及自建 Speaches",
    ),
    OPENAI_COMPAT_HTTP(
        label = "OpenAI 兼容 HTTP",
        badge = "通用 HTTP",
        summary = "POST /audio/transcriptions · 兼容硅基流动 SenseVoice、Groq Whisper、阶跃、OpenAI（自动 AAC 压缩）",
    ),
}

@Serializable
enum class LocalModelTier(
    val title: String,
    val badge: String,
    val sizeLabel: String,
    val summary: String,
) {
    X_ASR_STREAMING_480MS(
        title = "X-ASR 真流式（中英 + 标点）",
        badge = "推荐 · 逐字流式",
        sizeLabel = "约 128MB",
        summary = "真正逐字平滑上屏不乱跳，中英混说、自然大小写与中文术语显著强于 SenseVoice，停说秒出稿",
    ),
    SENSEVOICE_INT8(
        title = "SenseVoiceSmall INT8（多语种）",
        badge = "兼容 · 含粤日韩",
        sizeLabel = "约 228MB",
        summary = "支持中/英/粤/日/韩 5 语种的经典整句模型（适合需要粤语或日韩识别的场景）",
    ),
}

@Serializable
data class AsrConfig(
    val protocol: AsrProtocol = AsrProtocol.OPENAI_COMPAT_HTTP,
    val providerLabel: String = "硅基流动（免费 SenseVoice）",
    val baseUrl: String = "https://api.siliconflow.cn/v1",
    val model: String = "FunAudioLLM/SenseVoiceSmall",
    /** 本地离线模型档位：默认推荐新一代 X-ASR 480ms 真流式 */
    val localModelTier: LocalModelTier = LocalModelTier.X_ASR_STREAMING_480MS,
    /** 留空表示自动检测语言；中英混说建议填 "zh" 或 "auto" */
    val language: String = "zh",
    /** 批处理 HTTP 上传前硬件压缩为 32kbps AAC(.m4a)，体积缩小 ~88%，显著降低上传耗时 */
    val compressBatchAudio: Boolean = true,
    /** 火山豆包流式 ASR 2.0 开启原生口语顺滑（自动去“嗯/呃/重复”），轻度纠错下可零等待直出 */
    val enableDoubaoSmoothDdc: Boolean = true,
    /** 流式异常时是否自动使用本地缓存音频走 HTTP 兜底 */
    val autoFallbackToHttp: Boolean = true,
    /** 非持久化：运行期由 SecretVault 硬件加密仓库注入 */
    @kotlinx.serialization.Transient
    val apiKey: String = "",
    /** 火山豆包等需要 AppKey / AppID 的服务商标识（硬件加密保存） */
    @kotlinx.serialization.Transient
    val appId: String = "",
) {
    val isConfigured: Boolean
        get() = when (protocol) {
            AsrProtocol.LOCAL_SENSEVOICE_ONNX -> true
            AsrProtocol.DOUBAO_STREAMING_WS -> appId.isNotBlank() && apiKey.isNotBlank()
            else -> baseUrl.isNotBlank() && model.isNotBlank() && (apiKey.isNotBlank() || isLocalEndpoint(baseUrl))
        }
}

@Serializable
data class LlmConfig(
    val enabled: Boolean = true,
    val providerLabel: String = "DeepSeek",
    val baseUrl: String = "https://api.deepseek.com/v1",
    val model: String = "deepseek-chat",
    /** 可选：为「轻度纠错」单独指定更快的模型（留空则沿用主模型），例如需求整理用 deepseek-chat、轻度纠错用更快小模型 */
    val lightEditFastModel: String = "",
    val temperature: Float = 0.1f,
    /** 自动对推理思考模型（Qwen3 / GPT-OSS 等）关闭隐藏思考链 */
    val disableThinking: Boolean = true,
    val timeoutSeconds: Int = 12,
    /** 短句极速直出阈值：当「轻度纠错」下语音原文不超过该字数且无明显口头禅时，直接跳过大模型秒速上屏（0 表示关闭） */
    val shortUtteranceFastBypassChars: Int = 8,
    /** 使用自带顺滑的豆包流式 ASR 时，轻度纠错自动跳过二次大模型，追求网易叭哥说级瞬时上屏 */
    val bypassLlmForSmoothAsr: Boolean = true,
    /** LLM 超时或网络失败时是否直接回退填入原始语音转写 */
    val fallbackToRawOnFailure: Boolean = true,
    @kotlinx.serialization.Transient
    val apiKey: String = "",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank() && (apiKey.isNotBlank() || isLocalEndpoint(baseUrl))

    fun effectiveModelFor(modeId: String): String =
        if (modeId == BuiltInModes.LIGHT_EDIT_ID && lightEditFastModel.isNotBlank()) {
            lightEditFastModel.trim()
        } else {
            model.trim()
        }
}

@Serializable
data class ProcessingMode(
    val id: String,
    val name: String,
    val shortLabel: String,
    val description: String,
    val systemPrompt: String,
    val builtIn: Boolean = false,
    /** 开启后该模式直接输出语音识别结果（加词典替换），0ms 大模型耗时 */
    val bypassLlm: Boolean = false,
)

@Serializable
data class ReplacementRule(
    val wrong: String,
    val right: String,
)

@Serializable
enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色纸白"),
    DARK("深色墨黑"),
}

@Serializable
data class AppSettings(
    val asr: AsrConfig = AsrConfig(),
    val llm: LlmConfig = LlmConfig(),
    val activeModeId: String = BuiltInModes.LIGHT_EDIT_ID,
    val modes: List<ProcessingMode> = BuiltInModes.defaults(),
    val vocabulary: List<String> = emptyList(),
    val replacements: List<ReplacementRule> = emptyList(),
    val assistantEnabled: Boolean = false,
    val showOnlyWhenInputFocused: Boolean = true,
    /** 方案 A：边说边在当前输入框光标处实时差量上字（支持豆包/百炼/OpenAI 流式及本地离线 SenseVoice） */
    val liveStreamingInput: Boolean = true,
    val hapticFeedback: Boolean = true,
    val keepScreenOnWhileRecording: Boolean = true,
    val neverUseClipboard: Boolean = false,
    val blockSensitiveApps: Boolean = true,
    val saveHistory: Boolean = true,
    val maxHistoryItems: Int = 100,
    val onboardingCompleted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** 已应用的内置提示词版本，低于 BuiltInModes.PROMPT_VERSION 时自动刷新内置模式提示词 */
    val builtInPromptVersion: Int = 0,
) {
    fun activeMode(): ProcessingMode =
        modes.firstOrNull { it.id == activeModeId }
            ?: modes.firstOrNull { it.id == BuiltInModes.LIGHT_EDIT_ID }
            ?: BuiltInModes.defaults().first()
}

data class AsrPreset(
    val id: String,
    val title: String,
    val tag: String,
    val protocol: AsrProtocol,
    val baseUrl: String,
    val model: String,
    val language: String,
    val note: String,
)

data class LlmPreset(
    val id: String,
    val title: String,
    val tag: String,
    val baseUrl: String,
    val model: String,
    val note: String,
)

object ProviderPresets {
    val asrPresets = listOf(
        AsrPreset(
            id = "local_sensevoice_int8",
            title = "本机离线 · SenseVoice（极速推荐）",
            tag = "永久免费 · ~150ms",
            protocol = AsrProtocol.LOCAL_SENSEVOICE_ONNX,
            baseUrl = "local://sensevoice-int8",
            model = "sense-voice-zh-en-int8",
            language = "auto",
            note = "小米 14 本地跑阿里 SenseVoiceSmall INT8：0 网络延迟、不受 VPN 影响、永久免费",
        ),
        AsrPreset(
            id = "doubao_streaming_v3",
            title = "火山豆包 · 流式 ASR 2.0",
            tag = "真流式 + 顺滑",
            protocol = AsrProtocol.DOUBAO_STREAMING_WS,
            baseUrl = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel",
            model = "volc.bigasr.sauc.duration",
            language = "zh",
            note = "边说边传 + 原生去口头禅顺滑，停说约 200ms 直出成稿，约 ¥0.8/小时（新号送额度）",
        ),
        AsrPreset(
            id = "dashscope_qwen_realtime",
            title = "阿里百炼 · Qwen3-ASR 真流式",
            tag = "真流式 · 10h 免费",
            protocol = AsrProtocol.DASHSCOPE_REALTIME_WS,
            baseUrl = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime",
            model = "qwen3-asr-flash-realtime",
            language = "zh",
            note = "边说边传 WebSocket，中英混说与抗噪顶尖，新账号通常含 10 小时免费体验",
        ),
        AsrPreset(
            id = "siliconflow_sensevoice",
            title = "硅基流动 · SenseVoiceSmall",
            tag = "免费云端 · 国内直连",
            protocol = AsrProtocol.OPENAI_COMPAT_HTTP,
            baseUrl = "https://api.siliconflow.cn/v1",
            model = "FunAudioLLM/SenseVoiceSmall",
            language = "zh",
            note = "免下载直接用（已修复 400 双传并启用 AAC 压缩），晚高峰可能存在共享算力排队",
        ),
        AsrPreset(
            id = "groq_whisper",
            title = "Groq · Whisper Large V3 Turbo",
            tag = "免费额度 · 海外极速",
            protocol = AsrProtocol.OPENAI_COMPAT_HTTP,
            baseUrl = "https://api.groq.com/openai/v1",
            model = "whisper-large-v3-turbo",
            language = "zh",
            note = "推理速度极快，适合国际网络通畅环境",
        ),
        AsrPreset(
            id = "openai_realtime",
            title = "OpenAI · Realtime 真流式",
            tag = "真流式 WS",
            protocol = AsrProtocol.OPENAI_REALTIME_WS,
            baseUrl = "wss://api.openai.com/v1/realtime",
            model = "gpt-4o-mini-transcribe",
            language = "zh",
            note = "标准 OpenAI Realtime Transcription 协议，兼容自建 Speaches",
        ),
    )

    val llmPresets = listOf(
        LlmPreset(
            id = "dashscope_qwen_turbo",
            title = "阿里百炼 · qwen-turbo（低延迟推荐）",
            tag = "极速 ~350ms",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            model = "qwen-turbo",
            note = "国内直连延迟极低，轻度纠错手感接近瞬出",
        ),
        LlmPreset(
            id = "zhipu_flash",
            title = "智谱 · GLM-4-Flash",
            tag = "免费 · 国内直连",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            model = "glm-4-flash",
            note = "官方免费且国内直连快，适合搭配本地/云端 ASR 做轻度纠错",
        ),
        LlmPreset(
            id = "deepseek_chat",
            title = "DeepSeek · deepseek-chat",
            tag = "中文质量顶尖",
            baseUrl = "https://api.deepseek.com/v1",
            model = "deepseek-chat",
            note = "需求整理与复杂纠错质量极佳（晚高峰耗时约 1–2.5s，建议搭配短句直出使用）",
        ),
        LlmPreset(
            id = "volcengine_doubao_flash",
            title = "火山方舟 · Doubao Flash",
            tag = "极速 · 国内直连",
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            model = "doubao-1-5-lite-32k-250115",
            note = "字节高并发低延迟模型，响应稳定",
        ),
        LlmPreset(
            id = "siliconflow_qwen_free",
            title = "硅基流动 · Qwen2.5-7B（免费）",
            tag = "免费 · 同账号复用",
            baseUrl = "https://api.siliconflow.cn/v1",
            model = "Qwen/Qwen2.5-7B-Instruct",
            note = "可与硅基流动 SenseVoice 共用 Key",
        ),
        LlmPreset(
            id = "groq_llm",
            title = "Groq · Llama 3.1 8B Instant",
            tag = "免费 · LPU 毫秒级",
            baseUrl = "https://api.groq.com/openai/v1",
            model = "llama-3.1-8b-instant",
            note = "LPU 推理仅百毫秒（需国际网络）",
        ),
    )
}

fun isLocalEndpoint(url: String): Boolean {
    val host = runCatching { java.net.URI(url.trim()).host?.lowercase().orEmpty() }.getOrDefault("")
    return host == "localhost" ||
        host == "127.0.0.1" ||
        host == "10.0.2.2" ||
        host.startsWith("192.168.") ||
        host.startsWith("10.") ||
        host.endsWith(".local") ||
        host.endsWith(".ts.net")
}
