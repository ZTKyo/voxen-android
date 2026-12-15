package com.voxen.app.core.model

import kotlinx.serialization.Serializable

/**
 * 语音识别传输协议：支持真流式 WebSocket 与通用 OpenAI 兼容 HTTP 批处理双轨。
 */
@Serializable
enum class AsrProtocol(val label: String, val badge: String, val summary: String) {
    OPENAI_COMPAT_HTTP(
        label = "OpenAI 兼容 HTTP",
        badge = "通用",
        summary = "POST /audio/transcriptions · 兼容硅基流动 SenseVoice、Groq Whisper、OpenAI、阶跃等",
    ),
    DASHSCOPE_REALTIME_WS(
        label = "阿里百炼真流式",
        badge = "流式 WS",
        summary = "边说边传 16kHz PCM · 适配 qwen3-asr-flash-realtime，停说后约 200–400ms 出字",
    ),
    OPENAI_REALTIME_WS(
        label = "OpenAI Realtime 真流式",
        badge = "流式 WS",
        summary = "标准 OpenAI Realtime Transcription 协议 · 适配 gpt-4o-mini-transcribe 及自建 Speaches",
    ),
}

@Serializable
data class AsrConfig(
    val protocol: AsrProtocol = AsrProtocol.OPENAI_COMPAT_HTTP,
    val providerLabel: String = "硅基流动（免费 SenseVoice）",
    val baseUrl: String = "https://api.siliconflow.cn/v1",
    val model: String = "FunAudioLLM/SenseVoiceSmall",
    /** 留空表示自动检测语言；中文+英文混说建议填 "zh" 或留空 */
    val language: String = "zh",
    /** 流式连接异常时是否自动使用本地缓存 WAV 走 HTTP 兜底（当填有兼容地址时） */
    val autoFallbackToHttp: Boolean = true,
    /** 非持久化：仅运行期由 SecretVault 注入内存 */
    @kotlinx.serialization.Transient
    val apiKey: String = "",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank() && (apiKey.isNotBlank() || isLocalEndpoint(baseUrl))
}

@Serializable
data class LlmConfig(
    val enabled: Boolean = true,
    val providerLabel: String = "DeepSeek",
    val baseUrl: String = "https://api.deepseek.com/v1",
    val model: String = "deepseek-chat",
    val temperature: Float = 0.15f,
    /** 自动尝试关闭推理模型思考链（enable_thinking=false / reasoning_effort），大幅降低延迟 */
    val disableThinking: Boolean = true,
    val timeoutSeconds: Int = 12,
    /** LLM 超时或网络失败时是否直接回退填入原始语音转写（避免丢失输入） */
    val fallbackToRawOnFailure: Boolean = false,
    @kotlinx.serialization.Transient
    val apiKey: String = "",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank() && (apiKey.isNotBlank() || isLocalEndpoint(baseUrl))
}

@Serializable
data class ProcessingMode(
    val id: String,
    val name: String,
    val shortLabel: String,
    val description: String,
    val systemPrompt: String,
    val builtIn: Boolean = false,
    /** 开启后该模式直接输出语音识别结果（加词典替换），跳过大模型调用以获得最低延迟 */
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
    val hapticFeedback: Boolean = true,
    val keepScreenOnWhileRecording: Boolean = true,
    val neverUseClipboard: Boolean = false,
    val blockSensitiveApps: Boolean = true,
    val saveHistory: Boolean = true,
    val maxHistoryItems: Int = 100,
    val onboardingCompleted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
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
            id = "siliconflow_sensevoice",
            title = "硅基流动 · SenseVoiceSmall",
            tag = "免费 · 国内直连",
            protocol = AsrProtocol.OPENAI_COMPAT_HTTP,
            baseUrl = "https://api.siliconflow.cn/v1",
            model = "FunAudioLLM/SenseVoiceSmall",
            language = "zh",
            note = "官方免费开源语音模型，国内免代理直连，中英混说速度快",
        ),
        AsrPreset(
            id = "dashscope_qwen_realtime",
            title = "阿里百炼 · Qwen3-ASR 真流式",
            tag = "真流式 · 国内直连",
            protocol = AsrProtocol.DASHSCOPE_REALTIME_WS,
            baseUrl = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime",
            model = "qwen3-asr-flash-realtime",
            language = "zh",
            note = "边说边传真流式 WebSocket，中文与专业词识别极准，新账号带免费额度",
        ),
        AsrPreset(
            id = "groq_whisper",
            title = "Groq · Whisper Large V3 Turbo",
            tag = "免费额度 · 极速",
            protocol = AsrProtocol.OPENAI_COMPAT_HTTP,
            baseUrl = "https://api.groq.com/openai/v1",
            model = "whisper-large-v3-turbo",
            language = "zh",
            note = "免费额度慷慨、推理极快（需国际网络环境）",
        ),
        AsrPreset(
            id = "openai_realtime",
            title = "OpenAI · Realtime 真流式",
            tag = "真流式 WS",
            protocol = AsrProtocol.OPENAI_REALTIME_WS,
            baseUrl = "wss://api.openai.com/v1/realtime",
            model = "gpt-4o-mini-transcribe",
            language = "zh",
            note = "标准 OpenAI Realtime Transcription 接口，亦适配自建 Speaches",
        ),
        AsrPreset(
            id = "stepfun_asr",
            title = "阶跃星辰 · Step ASR",
            tag = "国内直连",
            protocol = AsrProtocol.OPENAI_COMPAT_HTTP,
            baseUrl = "https://api.stepfun.com/v1",
            model = "step-asr",
            language = "zh",
            note = "中文口语识别稳健，兼容 OpenAI 转写格式",
        ),
    )

    val llmPresets = listOf(
        LlmPreset(
            id = "deepseek_chat",
            title = "DeepSeek · deepseek-chat",
            tag = "推荐 · 极低价",
            baseUrl = "https://api.deepseek.com/v1",
            model = "deepseek-chat",
            note = "中文纠错与需求整理效果顶尖，国内直连，个人使用几乎零成本",
        ),
        LlmPreset(
            id = "zhipu_flash",
            title = "智谱 · GLM-4-Flash",
            tag = "免费 · 国内直连",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            model = "glm-4-flash",
            note = "智谱官方免费大模型，国内直连免代理，适合轻度纠错",
        ),
        LlmPreset(
            id = "siliconflow_qwen_free",
            title = "硅基流动 · Qwen2.5-7B（免费）",
            tag = "免费 · 同账号复用",
            baseUrl = "https://api.siliconflow.cn/v1",
            model = "Qwen/Qwen2.5-7B-Instruct",
            note = "可与硅基流动 SenseVoice 共用同一个 API Key，零成本跑通全链路",
        ),
        LlmPreset(
            id = "groq_llm",
            title = "Groq · Llama 3.3 70B / Qwen3",
            tag = "免费 · 极速",
            baseUrl = "https://api.groq.com/openai/v1",
            model = "llama-3.3-70b-versatile",
            note = "百毫秒级响应，适合搭配 Groq Whisper 使用",
        ),
        LlmPreset(
            id = "dashscope_qwen",
            title = "阿里百炼 · Qwen-Turbo",
            tag = "国内直连 · 低延迟",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            model = "qwen-turbo",
            note = "可与阿里百炼 Qwen3-ASR 共用同一个 Key",
        ),
        LlmPreset(
            id = "openai_mini",
            title = "OpenAI · GPT-4o mini",
            tag = "标准兼容",
            baseUrl = "https://api.openai.com/v1",
            model = "gpt-4o-mini",
            note = "通用稳定，指令遵循度高",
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
