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
