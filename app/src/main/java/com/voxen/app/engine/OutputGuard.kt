package com.voxen.app.engine

import com.voxen.app.core.model.BuiltInModes
import com.voxen.app.core.model.ReplacementRule

/**
 * AI 文本处理输出安全护栏：
 * 1. 剥离推理模型（DeepSeek-R1 / Qwen3 等）可能输出的 <think>…</think> 思维链块。
 * 2. 拦截复读内部提示词标签或意外把口述当成对话去长篇作答的异常输出（在轻度纠错/忠实模式自动退回原文）。
 * 3. 执行用户配置的确定性错词替换表。
 */
object OutputGuard {

    private val THINK_BLOCK_REGEX = Regex("""(?is)<think>.*?</think>\s*""")
    private val UNCLOSED_THINK_REGEX = Regex("""(?is)^\s*<think>.*$""")
    private val TRANSCRIPT_TAG_REGEX = Regex("""(?i)</?transcript>""")
    private val LEAKED_APP_HEADER_REGEX = Regex("""(?m)^\s*目标应用\s*[:：][^\n]*(?:\n|$)""")
    private val INTERNAL_LABEL_MARKERS = listOf(
        "RAW_TRANSCRIPTION",
        "CUSTOM_VOCABULARY",
        "VOXEN_TRANSCRIPT_INPUT",
        "OUTPUT_BOUNDARY",
    )

    fun sanitize(
        modelOutput: String,
        rawTranscript: String,
        modeId: String,
        replacements: List<ReplacementRule>,
    ): String {
        var text = modelOutput
            .replace(THINK_BLOCK_REGEX, "")
            .replace(UNCLOSED_THINK_REGEX, "")
            .replace(TRANSCRIPT_TAG_REGEX, "")
            .trim()

        // 兜底清除模型偶发复读的「目标应用：xxx」元信息行（仅当原文确实未说这几个字时）
        if (!rawTranscript.contains("目标应用")) {
            text = LEAKED_APP_HEADER_REGEX.replace(text, "").trim()
        }

        // 剥离模型偶发包在外层的单层引号或代码块围栏
        if (text.startsWith("```") && text.endsWith("```") && text.length > 6) {
            text = text.removePrefix("```").substringAfter('\n', "").removeSuffix("```").trim()
        }
        if (text.length >= 2 &&
            ((text.startsWith("“") && text.endsWith("”")) || (text.startsWith("\"") && text.endsWith("\""))) &&
            !(rawTranscript.startsWith("“") || rawTranscript.startsWith("\""))
        ) {
            text = text.substring(1, text.length - 1).trim()
        }

        // 哨兵空输出
        if (text.equals("EMPTY", ignoreCase = true)) return ""

        // 标签泄露检测 → 安全回退原文
        if (INTERNAL_LABEL_MARKERS.any { text.contains(it, ignoreCase = true) }) {
            return applyReplacements(rawTranscript.trim(), replacements)
        }

        // 在忠实转写 / 轻度纠错模式下防止模型越权扩写或直接“回答”用户口述的问题
        // 中文每字信息密度高，正常轻度纠错与补标点长度增幅通常在 1.3x 以内
        if (modeId == BuiltInModes.FAITHFUL_ID || modeId == BuiltInModes.LIGHT_EDIT_ID) {
            val rawLen = rawTranscript.trim().length
            val outLen = text.length
            if (rawLen >= 4 && outLen > maxOf(rawLen * 2 + 16, 36)) {
                return applyReplacements(rawTranscript.trim(), replacements)
            }
        }

        val finalCandidate = text.ifBlank { rawTranscript.trim() }
        // 数字/否定事实护栏：AI 若改动了数值、数字先后顺序或否定关系，宁可回退识别原文也不改原意
        if (modeId != BuiltInModes.PROMPT_ORGANIZER_ID &&
            TranscriptRefiner.violatesFacts(rawTranscript.trim(), finalCandidate)
        ) {
            return applyReplacements(rawTranscript.trim(), replacements)
        }
        return applyReplacements(finalCandidate, replacements)
    }

    fun applyReplacements(text: String, rules: List<ReplacementRule>): String {
        if (text.isEmpty() || rules.isEmpty()) return text
        var current = text
        for (rule in rules) {
            val wrong = rule.wrong.trim()
            if (wrong.isEmpty()) continue
            current = current.replace(wrong, rule.right, ignoreCase = isAsciiWord(wrong))
        }
        return current
    }

    private fun isAsciiWord(s: String): Boolean = s.all { it.code < 128 }
}
