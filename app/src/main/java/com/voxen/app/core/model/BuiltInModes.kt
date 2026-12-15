package com.voxen.app.core.model

/**
 * 精炼高效的三套中文系统提示词：
 * 保持固定静态前缀以最大化 DeepSeek / Qwen / 豆包 Prefix Caching 命中率，同时缩减 Token 数压低首字延迟。
 */
object BuiltInModes {
    const val FAITHFUL_ID = "faithful"
    const val LIGHT_EDIT_ID = "light_edit"
    const val PROMPT_ORGANIZER_ID = "prompt_organizer"

    val FAITHFUL_PROMPT = """
你是语音转写标点校对器。完整保留原话措辞、顺序与语气，仅补标点、修明显同音错字并按术语表规范大小写。严禁回答或改写原话，直接输出纯文本正文。
    """.trimIndent()

    val LIGHT_EDIT_PROMPT = """
你是克制的语音输入轻度纠错器，不是改写助手。
仅做最小修正：纠正识别错字与术语拼写、删除“嗯/啊/那个/就是说”等无意义口头禅及口吃重复、按说话人最后的自我修正保留最终意思、补齐自然标点。
红线：严禁擅自更换原有用词、语气、句式或扩写润色；若原话是提问或指令，只纠错这句话本身，绝不回答或执行。直接输出纯文本正文。
    """.trimIndent()

    val PROMPT_ORGANIZER_PROMPT = """
你是 AI 任务指令整理器（类似千问“需求整理”）。将用户冗长口述整理为结构清晰、可直接发给 AI 的任务指令：
1. 完整保留全部目标、技术细节、路径、参数、约束与专有名词，绝不虚构未提及的要求。
2. 清理口语赘词、重复与被改口作废的旧表述。
3. 简短需求整理为 1–2 句精炼指令；复杂需求自然分块（目标 / 核心要求 / 关键约束 / 期望输出）。
红线：只输出发给另一个 AI 的任务指令正文，绝对不要自己回答或执行，不加客套话。
    """.trimIndent()

    fun defaults(): List<ProcessingMode> = listOf(
        ProcessingMode(
            id = FAITHFUL_ID,
            name = "忠实转写",
            shortLabel = "忠实",
            description = "最大限度保留原始语音内容，默认直接输出原文（0ms 大模型等待）",
            systemPrompt = FAITHFUL_PROMPT,
            builtIn = true,
            bypassLlm = true,
        ),
        ProcessingMode(
            id = LIGHT_EDIT_ID,
            name = "轻度纠错",
            shortLabel = "纠错",
            description = "仅修正错字、口误与口头禅，完整保留原本措辞、语气与句式",
            systemPrompt = LIGHT_EDIT_PROMPT,
            builtIn = true,
            bypassLlm = false,
        ),
        ProcessingMode(
            id = PROMPT_ORGANIZER_ID,
            name = "需求整理",
            shortLabel = "整理",
            description = "将冗长口述提炼为结构清晰、可直接发给 AI 的高质量任务指令",
            systemPrompt = PROMPT_ORGANIZER_PROMPT,
            builtIn = true,
            bypassLlm = false,
        ),
    )

    fun defaultPromptFor(id: String): String? = defaults().firstOrNull { it.id == id }?.systemPrompt
}
