package com.voxen.app.service

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 纯逻辑光标拼接与中英智能间距计算（JVM 可单测）。
 */
object TextSplice {

    data class Spliced(val text: String, val caret: Int)

    /**
     * 针对中文 + 英文混排优化的插入间距拟合：
     * - 中文与中文之间不加额外空格
     * - 英文/数字紧邻英文/数字时自动补 1 个空格
     * - 标点符号前不加多余空格
     */
    fun fitSpacing(beforeCursor: String, insertion: String): String {
        if (insertion.isEmpty()) return ""
        if (beforeCursor.isEmpty()) return insertion
        val last = beforeCursor.last()
        val first = insertion.first()
        if (last.isWhitespace() || first.isWhitespace()) return insertion
        if (isClosingOrOpeningPunct(first) || isOpeningBracket(last)) return insertion

        val needSpace = isLatinOrDigit(last) && isLatinOrDigit(first)
        return if (needSpace) " $insertion" else insertion
    }

    fun spliceAtSelection(current: String, start: Int, end: Int, insertion: String): Spliced? {
        val s = minOf(start, end)
        val e = maxOf(start, end)
        if (s !in 0..current.length || e !in 0..current.length) return null
        val before = current.substring(0, s)
        val after = current.substring(e)
        val fitted = fitSpacing(before, insertion)
        val merged = buildString(before.length + fitted.length + after.length) {
            append(before)
            append(fitted)
            append(after)
        }
        return Spliced(merged, before.length + fitted.length)
    }

    private fun isLatinOrDigit(c: Char): Boolean =
        (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9')

    private fun isClosingOrOpeningPunct(c: Char): Boolean =
        c in "，。！？；：、,.!?;:)]}）】》」』"

    private fun isOpeningBracket(c: Char): Boolean =
        c in "([{（【《「『"
}

/**
 * 方案 A 实时流式差量计算器（纯函数，JVM 可单测）：
 * 计算「上次已上屏草稿」与「本次新识别/润色文本」的最长公共前缀，仅删除尾部变化字并追加新尾段，
 * 既丝滑无闪烁，又严格保证删除字数绝不超过 Voxen 自己写入的草稿长度。
 */
object StreamingTextDiff {
    data class EditOp(
        val deleteCount: Int,
        val expectedTail: String,
        val appendText: String,
    ) {
        val isNoOp: Boolean get() = deleteCount == 0 && appendText.isEmpty()
    }

    fun compute(previousCommitted: String, nextFullText: String): EditOp {
        val maxPrefix = minOf(previousCommitted.length, nextFullText.length)
        var lcp = 0
        while (lcp < maxPrefix && previousCommitted[lcp] == nextFullText[lcp]) {
            lcp++
        }
        // 避免切在 UTF-16 代理对（Emoji 等）中间
        if (lcp > 0 && Character.isHighSurrogate(previousCommitted[lcp - 1])) {
            lcp--
        }
        val deleteCount = previousCommitted.length - lcp
        val expectedTail = if (deleteCount > 0) previousCommitted.substring(lcp) else ""
        val appendText = if (lcp < nextFullText.length) nextFullText.substring(lcp) else ""
        return EditOp(
            deleteCount = deleteCount,
            expectedTail = expectedTail,
            appendText = appendText,
        )
    }
}

/**
 * 四级光标文本填入引擎：
 * 1. Android 13+ 无障碍 InputConnection.commitText（主力，零剪贴板、光标精确）
 * 2. 空原生输入框直接 ACTION_SET_TEXT（零剪贴板）
 * 3. 可选兼容模式：标记 EXTRA_IS_SENSITIVE 的瞬时剪贴板 ACTION_PASTE + 500ms 还原原剪贴板
 * 4. 节点拼接写入兜底
 */
class TextInsertionEngine(context: Context) {

    enum class Result {
        INSERTED,
        BLOCKED_SENSITIVE,
        NO_TARGET_FIELD,
        FAILED,
    }

    private val appContext = context.applicationContext
    private val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val mainHandler = Handler(Looper.getMainLooper())

    fun insert(
        text: String,
        surrounding: SurroundingContext,
        neverUseClipboard: Boolean,
    ): Result {
        if (text.isBlank()) return Result.INSERTED
        if (InputAccessibilityService.isCurrentFieldSensitive()) return Result.BLOCKED_SENSITIVE

        val fitted = TextSplice.fitSpacing(surrounding.textBeforeCursor, text)

        // Tier 1：Android 13–16 原生 InputConnection 零剪贴板直填
        if (InputAccessibilityService.commitTextAtCursor(fitted)) {
            return Result.INSERTED
        }

        val node = InputAccessibilityService.findFocusedEditable() ?: return Result.NO_TARGET_FIELD
        return try {
            if (node.isPassword || InputAccessibilityService.isSensitiveInputType(node.inputType)) {
                return Result.BLOCKED_SENSITIVE
            }

            // Tier 2：确认是空输入框时直接 SET_TEXT，不碰剪贴板
            if (isConfidentlyEmpty(node) && setTextDirectly(node, text)) {
                return Result.INSERTED
            }

            // 严格无剪贴板模式：尝试基于选区直接拼接写入
            if (neverUseClipboard) {
                return if (insertViaDirectSplice(node, text)) Result.INSERTED else Result.FAILED
            }

            // Tier 3：兼容模式瞬时敏感剪贴板粘贴（500ms 后还原用户原剪贴板）
            if (pasteViaTransientClipboard(node, fitted)) {
                return Result.INSERTED
            }

            // Tier 4：直接拼接/替换兜底
            if (insertViaDirectSplice(node, text) || setTextDirectly(node, text)) {
                Result.INSERTED
            } else {
                Result.FAILED
            }
        } finally {
            @Suppress("DEPRECATION")
            node.recycle()
        }
    }

    fun copyToClipboard(text: String) {
        clipboard.setPrimaryClip(ClipData.newPlainText("Voxen", text))
    }

    /**
     * 方案 A 录音中途原地差量上字：仅通过零剪贴板 AccessibilityInputConnection 更新，
     * 返回 true 表示应用成功（调用方更新 liveCommittedText），false 表示该输入框暂不支持实时差量。
     */
    fun applyLiveStreamingUpdate(
        previousCommitted: String,
        nextRawText: String,
        surrounding: SurroundingContext,
    ): String? {
        if (InputAccessibilityService.isCurrentFieldSensitive()) return null
        val target = if (nextRawText.isEmpty()) "" else TextSplice.fitSpacing(surrounding.textBeforeCursor, nextRawText)
        val op = StreamingTextDiff.compute(previousCommitted, target)
        if (op.isNoOp) return target
        val ok = InputAccessibilityService.applyLiveDiffAtCursor(
            deleteBeforeCursor = op.deleteCount,
            expectedTailToDelete = op.expectedTail,
            appendText = op.appendText,
        )
        return if (ok) target else null
    }

    /**
     * 方案 A 最终成稿落字：
     * - 若录音期间已有实时草稿在输入框中，优先差量替换为最终文本（若与草稿相同则 0ms 零闪烁直接完成！）；
     * - 若未曾上过草稿或差量失败（如用户中途切出输入框），自动回退到标准四级填入引擎。
     */
    fun finalizeAfterLiveStreaming(
        previousCommitted: String,
        finalText: String,
        surrounding: SurroundingContext,
        neverUseClipboard: Boolean,
    ): Result {
        if (finalText.isBlank()) {
            if (previousCommitted.isNotEmpty()) {
                InputAccessibilityService.applyLiveDiffAtCursor(
                    deleteBeforeCursor = previousCommitted.length,
                    expectedTailToDelete = previousCommitted,
                    appendText = "",
                )
            }
            return Result.INSERTED
        }
        if (InputAccessibilityService.isCurrentFieldSensitive()) return Result.BLOCKED_SENSITIVE

        if (previousCommitted.isNotEmpty()) {
            val target = TextSplice.fitSpacing(surrounding.textBeforeCursor, finalText)
            val op = StreamingTextDiff.compute(previousCommitted, target)
            if (op.isNoOp) return Result.INSERTED
            val replaced = InputAccessibilityService.applyLiveDiffAtCursor(
                deleteBeforeCursor = op.deleteCount,
                expectedTailToDelete = op.expectedTail,
                appendText = op.appendText,
            )
            if (replaced) return Result.INSERTED
        }

        return insert(
            text = finalText,
            surrounding = surrounding,
            neverUseClipboard = neverUseClipboard,
        )
    }

    private fun isConfidentlyEmpty(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEditable && !supportsSetText(node)) return false
        val current = node.text?.toString().orEmpty()
        if (current.isEmpty() || node.isShowingHintText) return true
        val hint = node.hintText?.toString().orEmpty()
        return hint.isNotEmpty() && hint.equals(current, ignoreCase = true)
    }

    private fun setTextDirectly(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        moveCaret(node, text.length)
        return true
    }

    private fun insertViaDirectSplice(node: AccessibilityNodeInfo, insertion: String): Boolean {
        if ((!node.isEditable && !supportsSetText(node)) || node.isShowingHintText) return false
        val current = node.text?.toString() ?: return false
        val hint = node.hintText?.toString().orEmpty()
        if (hint.isNotEmpty() && hint.equals(current, ignoreCase = true)) return false

        val start = node.textSelectionStart
        val end = node.textSelectionEnd
        val validSelection = start in 0..current.length && end in 0..current.length
        val effStart = if (validSelection) start else current.length
        val effEnd = if (validSelection) end else current.length
        // 避免将占位提示误当文本拼接到开头
        if (current.isNotEmpty() && effStart == 0 && effEnd == 0) return false

        val spliced = TextSplice.spliceAtSelection(current, effStart, effEnd, insertion) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, spliced.text)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        moveCaret(node, spliced.caret)
        return true
    }

    private fun pasteViaTransientClipboard(node: AccessibilityNodeInfo, text: String): Boolean {
        val previous = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) clipboard.primaryClip else null
        }.getOrNull()

        val transientClip = ClipData.newPlainText("voxen_transient", text).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
        }
        clipboard.setPrimaryClip(transientClip)
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        restoreClipboardLater(previous)
        return ok
    }

    private fun restoreClipboardLater(previous: ClipData?) {
        mainHandler.postDelayed({
            runCatching {
                when {
                    previous != null -> clipboard.setPrimaryClip(previous)
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> clipboard.clearPrimaryClip()
                }
            }
        }, CLIPBOARD_RESTORE_DELAY_MS)
    }

    private fun moveCaret(node: AccessibilityNodeInfo, pos: Int) {
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, pos)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, pos)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }

    private fun supportsSetText(node: AccessibilityNodeInfo): Boolean =
        node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }

    companion object {
        private const val CLIPBOARD_RESTORE_DELAY_MS = 500L
    }
}
