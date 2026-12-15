package com.voxen.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import com.voxen.app.VoxenApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class InputFocusSnapshot(
    val serviceConnected: Boolean = false,
    val imeVisible: Boolean = false,
    val keyboardTopPx: Int = NO_KEYBOARD_TOP,
    val editorActive: Boolean = false,
    val sensitiveField: Boolean = false,
    val blockedSelfField: Boolean = false,
    val targetPackage: String = "",
    val fieldHint: String = "",
) {
    /** 仅在软键盘处于输入态、且非密码/受限字段时展示悬浮球 */
    val shouldShowOrb: Boolean
        get() = serviceConnected && imeVisible && !sensitiveField && !blockedSelfField

    companion object {
        const val NO_KEYBOARD_TOP = -1
    }
}

data class SurroundingContext(
    val packageName: String = "",
    val appLabel: String = "",
    val textBeforeCursor: String = "",
    val textAfterCursor: String = "",
    val fieldHint: String = "",
)

/**
 * 最小权限无障碍服务：
 * 1. 不监听 typeViewTextChanged / typeWindowContentChanged，零日常打字窃听与低电量消耗。
 * 2. 在 Android 13–16（小米 14 HyperOS 3）上覆写 onCreateInputMethod()，
 *    通过官方 InputMethod 会话回调精准感知输入框状态、密码字段与实时光标 InputConnection。
 * 3. 提供零剪贴板的 commitTextAtCursor() 直填能力。
 */
class InputAccessibilityService : AccessibilityService() {

    private var customInputMethod: VoxenAccessibilityInputMethod? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        refreshImeWindowState()
        publishState()
        // 系统重启或应用更新后，无障碍服务由系统自动重连；顺带恢复用户开启的悬浮助手
        FloatingAssistantService.restoreIfWanted(this)
    }

    override fun onCreateInputMethod(): InputMethod {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            VoxenAccessibilityInputMethod(this).also { customInputMethod = it }
        } else {
            super.onCreateInputMethod()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try {
            val pkg = event.packageName?.toString().orEmpty()
            if (pkg.isNotBlank() && pkg != packageName) {
                lastExternalPackage = pkg
            }
            when (event.eventType) {
                AccessibilityEvent.TYPE_WINDOWS_CHANGED,
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    refreshImeWindowState()
                    publishState()
                }
                AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                    event.source?.let { source ->
                        viewFocusedPassword = source.isPassword || isSensitiveInputType(source.inputType)
                        if (pkg == packageName) {
                            focusedInsideOwnApp = true
                        } else if (pkg.isNotBlank()) {
                            focusedInsideOwnApp = false
                        }
                        @Suppress("DEPRECATION")
                        source.recycle()
                    }
                    refreshImeWindowState()
                    publishState()
                }
            }
        } catch (_: RuntimeException) {
            // 无障碍回调异常会直接拖垮整个应用进程，统一兜底吞掉非致命跨进程异常
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        instance = null
        customInputMethod = null
        imeVisible = false
        keyboardTopPx = InputFocusSnapshot.NO_KEYBOARD_TOP
        editorActive = false
        editorSensitive = false
        viewFocusedPassword = false
        focusedInsideOwnApp = false
        _focusState.value = InputFocusSnapshot(serviceConnected = false)
        super.onDestroy()
    }

    private fun refreshImeWindowState() {
        val bounds = Rect()
        var visible = false
        var top = InputFocusSnapshot.NO_KEYBOARD_TOP
        val list = try {
            windows ?: emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }
        for (window in list) {
            if (window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            window.getBoundsInScreen(bounds)
            if (bounds.height() > 0) {
                visible = true
                top = bounds.top
            }
            break
        }
        imeVisible = visible
        keyboardTopPx = top
    }

    private fun handleStartInput(info: EditorInfo?) {
        if (info == null || info.inputType == InputType.TYPE_NULL) {
            editorActive = false
            editorSensitive = false
            publishState()
            return
        }
        val pkg = info.packageName.orEmpty()
        editorActive = true
        editorPackage = pkg
        editorHint = info.hintText?.toString().orEmpty()
        focusedInsideOwnApp = (pkg == packageName)
        viewFocusedPassword = false
        val blockSensitive = VoxenApp.instanceOrNull?.container?.settingsRepository?.settings?.value?.blockSensitiveApps ?: true
        editorSensitive = isSensitiveInputType(info.inputType) || (blockSensitive && isSensitivePackage(pkg))
        refreshImeWindowState()
        publishState()
    }

    private fun handleFinishInput() {
        editorActive = false
        editorSensitive = false
        viewFocusedPassword = false
        editorHint = ""
        refreshImeWindowState()
        publishState()
    }

    private fun publishState() {
        val inAppTest = VoxenApp.inAppTestBoxFocused
        val blockedSelf = focusedInsideOwnApp && !inAppTest
        val blockSensitive = VoxenApp.instanceOrNull?.container?.settingsRepository?.settings?.value?.blockSensitiveApps ?: true
        val effectivePkg = editorPackage.ifBlank { lastExternalPackage }
        val pkgSensitive = blockSensitive && isSensitivePackage(effectivePkg)
        val isSensitive = editorSensitive || viewFocusedPassword || pkgSensitive

        _focusState.value = InputFocusSnapshot(
            serviceConnected = instance != null,
            imeVisible = imeVisible,
            keyboardTopPx = keyboardTopPx,
            editorActive = editorActive,
            sensitiveField = isSensitive,
            blockedSelfField = blockedSelf,
            targetPackage = effectivePkg,
            fieldHint = editorHint,
        )
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class VoxenAccessibilityInputMethod(
        private val owner: InputAccessibilityService,
    ) : InputMethod(owner) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            owner.handleStartInput(attribute)
        }

        override fun onFinishInput() {
            super.onFinishInput()
            owner.handleFinishInput()
        }
    }

    companion object {
        @Volatile
        private var instance: InputAccessibilityService? = null

        @Volatile
        private var imeVisible: Boolean = false

        @Volatile
        private var keyboardTopPx: Int = InputFocusSnapshot.NO_KEYBOARD_TOP

        @Volatile
        private var editorActive: Boolean = false

        @Volatile
        private var editorSensitive: Boolean = false

        @Volatile
        private var viewFocusedPassword: Boolean = false

        @Volatile
        private var focusedInsideOwnApp: Boolean = false

        @Volatile
        private var editorPackage: String = ""

        @Volatile
        private var editorHint: String = ""

        @Volatile
        private var lastExternalPackage: String = ""

        private val _focusState = MutableStateFlow(InputFocusSnapshot())
        val focusState: StateFlow<InputFocusSnapshot> = _focusState.asStateFlow()

        fun isConnected(): Boolean = instance != null

        fun notifyInAppTestFocusChanged() {
            instance?.publishState()
        }

        fun isCurrentFieldSensitive(): Boolean {
            val snap = _focusState.value
            if (snap.sensitiveField) return true
            val svc = instance ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val info = runCatching { svc.inputMethod?.currentInputEditorInfo }.getOrNull()
                if (info != null && isSensitiveInputType(info.inputType)) return true
            }
            val focused = findFocusedEditable()
            val sensitive = focused?.let { it.isPassword || isSensitiveInputType(it.inputType) } ?: false
            @Suppress("DEPRECATION")
            focused?.recycle()
            return sensitive
        }

        /**
         * 读取当前输入框上下文（来源 App 名称 + 光标前后极短片段），仅用于中英智能间距拼接。
         * 不读取完整屏幕，也不在密码框下调用。
         */
        fun captureSurroundingContext(): SurroundingContext {
            val svc = instance ?: return SurroundingContext()
            if (isCurrentFieldSensitive()) return SurroundingContext()

            var pkg = editorPackage.ifBlank { lastExternalPackage }
            var before = ""
            var after = ""
            var hint = editorHint

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching {
                    val im = svc.inputMethod
                    if (im != null && im.currentInputStarted) {
                        im.currentInputEditorInfo?.let { info ->
                            if (!info.packageName.isNullOrBlank()) pkg = info.packageName
                            if (!info.hintText.isNullOrBlank()) hint = info.hintText.toString()
                        }
                        im.currentInputConnection?.getSurroundingText(24, 12, 0)?.let { sur ->
                            val raw = sur.text?.toString().orEmpty()
                            val start = sur.selectionStart.coerceIn(0, raw.length)
                            val end = sur.selectionEnd.coerceIn(start, raw.length)
                            before = raw.substring(0, start)
                            after = raw.substring(end)
                        }
                    }
                }
            }

            if (before.isEmpty()) {
                val node = findFocusedEditable()
                if (node != null) {
                    if (pkg.isBlank()) pkg = node.packageName?.toString().orEmpty()
                    if (hint.isBlank()) hint = node.hintText?.toString().orEmpty()
                    val text = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
                    val selStart = node.textSelectionStart
                    if (text.isNotEmpty() && selStart in 0..text.length) {
                        before = text.substring(maxOf(0, selStart - 24), selStart)
                    }
                    @Suppress("DEPRECATION")
                    node.recycle()
                }
            }

            val label = resolveAppLabel(svc, pkg)
            return SurroundingContext(
                packageName = pkg,
                appLabel = label,
                textBeforeCursor = before,
                textAfterCursor = after,
                fieldHint = hint,
            )
        }

        /**
         * Tier 1 主力通道（Android 13–16 原生零剪贴板直填）：
         * 像系统输入法一样直接在当前光标处提交文本（有选区自动替换），不污染剪贴板。
         */
        fun commitTextAtCursor(text: String): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
            val svc = instance ?: return false
            return runCatching {
                val im = svc.inputMethod ?: return false
                if (!im.currentInputStarted) return false
                val info = im.currentInputEditorInfo ?: return false
                if (isSensitiveInputType(info.inputType)) return false
                if (info.packageName == svc.packageName && !VoxenApp.inAppTestBoxFocused) return false
                val conn = im.currentInputConnection ?: return false
                conn.commitText(text, 1, null)
                true
            }.getOrDefault(false)
        }

        /**
         * 方案 A 实时流式差量更新（Android 13–16 原生零剪贴板原地修改）：
         * 仅在删除前校验光标紧邻文本与待删草稿尾段一致，绝不误删用户原有文字！
         */
        fun applyLiveDiffAtCursor(
            deleteBeforeCursor: Int,
            expectedTailToDelete: String,
            appendText: String,
        ): Boolean {
            if (deleteBeforeCursor == 0 && appendText.isEmpty()) return true
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
            val svc = instance ?: return false
            return runCatching {
                val im = svc.inputMethod ?: return false
                if (!im.currentInputStarted) return false
                val info = im.currentInputEditorInfo ?: return false
                if (isSensitiveInputType(info.inputType)) return false
                if (info.packageName == svc.packageName && !VoxenApp.inAppTestBoxFocused) return false
                val conn = im.currentInputConnection ?: return false

                if (deleteBeforeCursor > 0) {
                    // 安全守卫：核对光标前尾段确实是 Voxen 刚刚吐出的草稿；若用户手动挪动了光标则安全停更
                    val sur = runCatching { conn.getSurroundingText(deleteBeforeCursor + 4, 0, 0) }.getOrNull()
                    if (sur != null) {
                        val raw = sur.text?.toString().orEmpty()
                        val selStart = sur.selectionStart.coerceIn(0, raw.length)
                        val before = raw.substring(0, selStart)
                        if (expectedTailToDelete.isNotEmpty() && !before.endsWith(expectedTailToDelete)) {
                            return false
                        }
                    }
                    conn.deleteSurroundingText(deleteBeforeCursor, 0)
                }
                if (appendText.isNotEmpty()) {
                    conn.commitText(appendText, 1, null)
                }
                true
            }.getOrDefault(false)
        }

        /**
         * 查找当前可编辑焦点节点（三级兼容：标准 FOCUS_INPUT → 活跃窗口焦点子树 → 富文本兜底）。
         * 调用方负责 recycle。
         */
        fun findFocusedEditable(): AccessibilityNodeInfo? {
            val svc = instance ?: return null

            svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { node ->
                if (looksLikeTextInput(node) && allowPackage(svc, node.packageName?.toString())) {
                    return node
                }
                @Suppress("DEPRECATION")
                node.recycle()
            }

            val winList = runCatching { svc.windows ?: emptyList() }.getOrDefault(emptyList())
            val appWindows = winList
                .filter { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                .sortedByDescending { it.isActive }

            // Tier 2: 寻找明确聚焦的文本输入节点（适配 Chrome WebView / Compose 输入框）
            for (win in appWindows) {
                val root = win.root ?: continue
                if (!allowPackage(svc, root.packageName?.toString())) {
                    @Suppress("DEPRECATION")
                    root.recycle()
                    continue
                }
                val match = findNode(root) { it.isFocused && looksLikeTextInput(it) }
                if (match != null) {
                    if (match !== root) {
                        @Suppress("DEPRECATION")
                        root.recycle()
                    }
                    return match
                }
                @Suppress("DEPRECATION")
                root.recycle()
            }

            // Tier 3: 富文本编辑器兜底（部分编辑器不把 isFocused 标在叶子节点上）
            for (win in appWindows) {
                val root = win.root ?: continue
                if (!allowPackage(svc, root.packageName?.toString())) {
                    @Suppress("DEPRECATION")
                    root.recycle()
                    continue
                }
                val match = findNode(root) { hasTextAction(it) }
                    ?: findNode(root) { looksLikeTextInput(it) }
                if (match != null) {
                    if (match !== root) {
                        @Suppress("DEPRECATION")
                        root.recycle()
                    }
                    return match
                }
                @Suppress("DEPRECATION")
                root.recycle()
            }

            return null
        }

        private fun allowPackage(svc: AccessibilityService, pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return true
            if (pkg == svc.packageName) return VoxenApp.inAppTestBoxFocused
            return true
        }

        private fun findNode(
            node: AccessibilityNodeInfo,
            predicate: (AccessibilityNodeInfo) -> Boolean,
        ): AccessibilityNodeInfo? {
            if (predicate(node)) return node
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                val found = findNode(child, predicate)
                if (found != null) {
                    if (found !== child) {
                        @Suppress("DEPRECATION")
                        child.recycle()
                    }
                    return found
                }
                @Suppress("DEPRECATION")
                child.recycle()
            }
            return null
        }

        private fun looksLikeTextInput(node: AccessibilityNodeInfo): Boolean {
            if (node.isEditable) return true
            val cls = node.className?.toString().orEmpty()
            if (cls.endsWith("EditText") || cls.contains("TextField") || cls.contains("TextInput")) {
                return true
            }
            return hasTextAction(node)
        }

        private fun hasTextAction(node: AccessibilityNodeInfo): Boolean =
            node.actionList.any {
                it.id == AccessibilityNodeInfo.ACTION_SET_TEXT || it.id == AccessibilityNodeInfo.ACTION_PASTE
            }

        private fun resolveAppLabel(svc: AccessibilityService, pkg: String): String {
            if (pkg.isBlank()) return ""
            return runCatching {
                val info = svc.packageManager.getApplicationInfo(pkg, 0)
                svc.packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(pkg.substringAfterLast('.'))
        }

        internal fun isSensitiveInputType(inputType: Int): Boolean {
            val klass = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            return when (klass) {
                InputType.TYPE_CLASS_TEXT ->
                    variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                        variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                InputType.TYPE_CLASS_NUMBER ->
                    variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
        }

        internal fun isSensitivePackage(pkg: String): Boolean {
            if (pkg.isBlank()) return false
            val lower = pkg.lowercase()
            return SENSITIVE_PACKAGE_TOKENS.any { lower.contains(it) }
        }

        private val SENSITIVE_PACKAGE_TOKENS = listOf(
            "bank",
            "icbc",
            "cmbchina",
            "ccb.",
            "abchina",
            "chinamworld",
            "bitwarden",
            "1password",
            "keepass",
            "authenticator",
        )
    }
}
