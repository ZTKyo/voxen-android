package com.voxen.app.service.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voxen.app.core.model.ProcessingMode
import com.voxen.app.engine.OrbPhase
import com.voxen.app.engine.PipelineUiState
import com.voxen.app.engine.RecoveryBanner
import com.voxen.app.service.InputFocusSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 悬浮球窗口总控（零跳动定心几何）：
 * - 固定垂直高度 78dp 居中绘制，34dp 缩回 ↔ 44dp 弹出 ↔ 46dp 暖橘点阵扩散光晕 ↔ 46dp 等大转圈 全程圆心纹丝不动！
 * - 静置 2.5 秒平滑缩回至 34dp（严格对标 Typeless 缩回比例），触碰立刻舒展。
 */
class FloatingBallController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val scope: CoroutineScope,
    private val pipelineState: StateFlow<PipelineUiState>,
    private val modes: StateFlow<List<ProcessingMode>>,
    private val lastSuccessText: StateFlow<String>,
    private val keepScreenOnWhileRecording: StateFlow<Boolean>,
    private val onTapOrb: () -> Unit,
    private val onCancelRecording: () -> Unit,
    private val onSelectMode: (ProcessingMode) -> Unit,
    private val onCopyText: (String) -> Unit,
    private val onCopyLast: () -> Unit,
    private val onRetryRecord: (Long) -> Unit,
    private val onDismissBanner: () -> Unit,
) {
    private val density = context.resources.displayMetrics.density
    private val edgeMarginPx = 0 // 78dp 宿主在 46dp 球外自带 16dp 径向点阵光晕画布，缩回态由 edgeTuckDp 贴边 ~12dp
    private val keyboardGapPx = (8 * density).roundToInt()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lifecycleOwner = OverlayLifecycleOwner()

    private var dockedRight by mutableStateOf(prefs.getBoolean(KEY_DOCKED_RIGHT, true))
    private var shrunk by mutableStateOf(false)
    private var preferredYFraction: Float = prefs.getFloat(KEY_Y_FRACTION, 0.54f)
    private var lastKeyboardTopPx: Int = InputFocusSnapshot.NO_KEYBOARD_TOP

    private var orbRoot: DraggableOverlayContainer? = null
    private var orbAttached = false
    private var bannerView: ComposeView? = null
    private var activeBanner: RecoveryBanner? = null
    private var modeMenuView: ComposeView? = null

    private var dragStartX = 0
    private var dragStartY = 0
    private var snapAnimator: ValueAnimator? = null
    private var ySlideAnimator: ValueAnimator? = null
    private var shrinkTimerJob: Job? = null
    private var menuDismissJob: Job? = null
    private var menuClosedAtMs = 0L
    private var observersJob: Job? = null

    private val orbParams = createBaseParams().apply {
        width = windowWidthPx(OrbPhase.IDLE)
        height = windowHeightPx()
        gravity = Gravity.TOP or if (dockedRight) Gravity.END else Gravity.START
        x = edgeMarginPx
        y = computeTargetY(height)
    }

    fun create() {
        lifecycleOwner.start()
        val compose = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                val state by pipelineState.collectAsStateWithLifecycle()
                FloatingOrbContent(
                    state = state,
                    shrunk = shrunk,
                    dockedRight = dockedRight,
                    onTap = {
                        wakeFromShrink()
                        if (SystemClock.uptimeMillis() - menuClosedAtMs > OUTSIDE_TAP_GRACE_MS) {
                            onTapOrb()
                        }
                    },
                    onLongPress = {
                        wakeFromShrink()
                        showModeMenu()
                    },
                    onCancelRecording = {
                        wakeFromShrink()
                        onCancelRecording()
                    },
                )
            }
        }

        orbRoot = DraggableOverlayContainer(
            context = context,
            onInteraction = ::wakeFromShrink,
            onDragStart = ::handleDragStart,
            onDragMove = ::handleDragMove,
            onDragEnd = ::handleDragEnd,
        ).apply {
            lifecycleOwner.attachTo(this)
            addView(compose)
        }

        observersJob = scope.launch {
            launch {
                pipelineState.map { it.phase }.distinctUntilChanged().collectLatest { phase ->
                    adjustWindowWidthForPhase(phase)
                    updateScreenAwakeFlag(phase == OrbPhase.RECORDING && keepScreenOnWhileRecording.value)
                    if (phase == OrbPhase.IDLE) {
                        scheduleShrink()
                    } else {
                        cancelShrink()
                        dismissModeMenu()
                    }
                }
            }
            launch {
                pipelineState.map { it.banner }.distinctUntilChanged().collectLatest { banner ->
                    if (banner != null && orbAttached) {
                        showOrUpdateBanner(banner)
                    } else {
                        hideBanner()
                    }
                }
            }
        }
    }

    fun show(keyboardTopPx: Int) {
        lastKeyboardTopPx = keyboardTopPx
        val root = orbRoot ?: return
        val targetY = computeTargetY(orbParams.height)
        if (!orbAttached) {
            snapAnimator?.cancel()
            ySlideAnimator?.cancel()
            orbParams.x = dockedMarginX()
            orbParams.y = targetY
            root.alpha = 0f
            root.scaleX = 0.84f
            root.scaleY = 0.84f
            runCatching {
                windowManager.addView(root, orbParams)
                orbAttached = true
                root.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(190L)
                    .setInterpolator(OvershootInterpolator(1.05f))
                    .start()
            }
            // 仅在悬浮球从隐藏首次弹出时舒展至 44dp，避免后续输入焦点刷新反复惊醒已缩回的小球
            wakeFromShrink()
        } else {
            // 已挂载状态下：仅当软键盘位置变化导致 Y 偏移时才平滑滑移避让，绝不瞬移或惊醒缩回态
            val targetX = dockedMarginX()
            if (snapAnimator?.isRunning != true && orbParams.x != targetX) {
                orbParams.x = targetX
                updateLayoutSafely(root, orbParams)
            }
            if (kotlin.math.abs(orbParams.y - targetY) > 2) {
                animateVerticalPosition(root, targetY)
            }
        }
        val currentBanner = pipelineState.value.banner
        if (currentBanner != null) {
            if (bannerView == null || activeBanner != currentBanner) {
                showOrUpdateBanner(currentBanner)
            } else {
                repositionAuxOverlays()
            }
        } else {
            hideBanner()
        }
    }

    private fun animateVerticalPosition(root: View, targetY: Int) {
        ySlideAnimator?.cancel()
        val startY = orbParams.y
        if (kotlin.math.abs(targetY - startY) <= 2) return
        ySlideAnimator = ValueAnimator.ofInt(startY, targetY).apply {
            duration = 210L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                orbParams.y = anim.animatedValue as Int
                updateLayoutSafely(root, orbParams)
                repositionAuxOverlays()
            }
            start()
        }
    }

    fun hide() {
        dismissModeMenu()
        hideBanner()
        cancelShrink()
        snapAnimator?.cancel()
        ySlideAnimator?.cancel()
        val root = orbRoot ?: return
        root.animate().cancel()
        if (!orbAttached) return
        removeSafely(root)
        orbAttached = false
    }

    fun onConfigurationChanged() {
        dismissModeMenu()
        val root = orbRoot ?: return
        if (!orbAttached) return
        snapAnimator?.cancel()
        ySlideAnimator?.cancel()
        orbParams.x = dockedMarginX()
        orbParams.y = computeTargetY(orbParams.height)
        updateLayoutSafely(root, orbParams)
        repositionAuxOverlays()
    }

    fun destroy() {
        observersJob?.cancel()
        snapAnimator?.cancel()
        ySlideAnimator?.cancel()
        hide()
        lifecycleOwner.destroy()
        orbRoot = null
    }

    private suspend fun adjustWindowWidthForPhase(phase: OrbPhase) {
        val root = orbRoot ?: return
        val targetW = windowWidthPx(phase)
        if (targetW == orbParams.width) return
        val shrinking = targetW < orbParams.width
        if (!shrinking) {
            orbParams.width = targetW
            if (orbAttached) updateLayoutSafely(root, orbParams)
        } else {
            delay(SHRINK_WINDOW_DELAY_MS)
            orbParams.width = targetW
            if (orbAttached) updateLayoutSafely(root, orbParams)
        }
    }

    private fun updateScreenAwakeFlag(keepOn: Boolean) {
        val root = orbRoot ?: return
        val hadFlag = (orbParams.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        if (hadFlag == keepOn) return
        orbParams.flags = if (keepOn) {
            orbParams.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            orbParams.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
        if (orbAttached) updateLayoutSafely(root, orbParams)
    }

    private fun wakeFromShrink() {
        shrunk = false
        if (pipelineState.value.phase == OrbPhase.IDLE && orbAttached) {
            scheduleShrink()
        }
    }

    private fun scheduleShrink() {
        shrinkTimerJob?.cancel()
        shrinkTimerJob = scope.launch {
            delay(IDLE_SHRINK_DELAY_MS)
            if (pipelineState.value.phase == OrbPhase.IDLE && modeMenuView == null) {
                shrunk = true
            }
        }
    }

    private fun cancelShrink() {
        shrinkTimerJob?.cancel()
        shrinkTimerJob = null
        shrunk = false
    }

    private fun handleDragStart() {
        snapAnimator?.cancel()
        ySlideAnimator?.cancel()
        dismissModeMenu()
        val root = orbRoot ?: return
        if (dockedRight) {
            val w = root.width.takeIf { it > 0 } ?: orbParams.width
            orbParams.x = (screenWidth() - w - orbParams.x).coerceAtLeast(0)
            orbParams.gravity = Gravity.TOP or Gravity.START
            dockedRight = false
            updateLayoutSafely(root, orbParams)
        }
        dragStartX = orbParams.x
        dragStartY = orbParams.y
    }

    private fun handleDragMove(dx: Float, dy: Float) {
        val root = orbRoot ?: return
        val h = root.height.takeIf { it > 0 } ?: orbParams.height
        orbParams.x = (dragStartX + dx.roundToInt()).coerceIn(0, (screenWidth() - orbParams.width).coerceAtLeast(0))
        orbParams.y = clampY(dragStartY + dy.roundToInt(), h)
        updateLayoutSafely(root, orbParams)
        repositionAuxOverlays()
    }

    private fun handleDragEnd(velocityX: Float) {
        val root = orbRoot ?: return
        val sw = screenWidth()
        val w = root.width.takeIf { it > 0 } ?: orbParams.width
        // 支持轻甩惯性跨屏贴边：横向甩动速度超过阈值即顺应甩动方向吸附，否则按中线就近吸附
        val flingThreshold = FLING_VELOCITY_DP * density
        val snapRight = when {
            velocityX > flingThreshold -> true
            velocityX < -flingThreshold -> false
            else -> (orbParams.x + w / 2) >= (sw / 2)
        }
        val targetX = if (snapRight) sw - w - edgeMarginPx - endInset() else edgeMarginPx + startInset()
        val distanceRatio = (kotlin.math.abs(targetX - orbParams.x).toFloat() / sw.coerceAtLeast(1)).coerceIn(0.15f, 1f)
        val durationMs = (190L + (130L * distanceRatio).toLong()).coerceIn(190L, 320L)
        snapAnimator = ValueAnimator.ofInt(orbParams.x, targetX).apply {
            duration = durationMs
            interpolator = OvershootInterpolator(0.75f)
            addUpdateListener { anim ->
                orbParams.x = anim.animatedValue as Int
                updateLayoutSafely(root, orbParams)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    dockedRight = snapRight
                    orbParams.gravity = Gravity.TOP or if (snapRight) Gravity.END else Gravity.START
                    orbParams.x = dockedMarginX()
                    updateLayoutSafely(root, orbParams)
                    preferredYFraction = (orbParams.y.toFloat() / screenHeight().coerceAtLeast(1)).coerceIn(0.12f, 0.85f)
                    prefs.edit()
                        .putBoolean(KEY_DOCKED_RIGHT, snapRight)
                        .putFloat(KEY_Y_FRACTION, preferredYFraction)
                        .apply()
                    repositionAuxOverlays()
                }
            })
            start()
        }
    }

    private fun showOrUpdateBanner(banner: RecoveryBanner) {
        hideBanner()
        lateinit var view: ComposeView
        view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                FloatingRecoveryBannerCard(
                    banner = banner,
                    onCopy = { text ->
                        removeBannerInstance(view)
                        onCopyText(text)
                    },
                    onRetry = { id ->
                        removeBannerInstance(view)
                        onRetryRecord(id)
                    },
                    onDismiss = {
                        removeBannerInstance(view)
                        onDismissBanner()
                    },
                )
            }
        }
        lifecycleOwner.attachTo(view)
        view.alpha = 0f
        view.scaleX = 0.94f
        view.scaleY = 0.94f
        val params = createBaseParams().apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (orbParams.y - (68 * density).roundToInt()).coerceAtLeast(topInset())
        }
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (v.height <= 0) return
                v.removeOnLayoutChangeListener(this)
                if (v !== bannerView) return
                params.y = (orbParams.y - v.height - (4 * density).roundToInt()).coerceAtLeast(topInset())
                updateLayoutSafely(v, params)
                v.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(165L)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()
            }
        })
        runCatching {
            windowManager.addView(view, params)
            bannerView = view
            activeBanner = banner
        }
    }

    private fun removeBannerInstance(target: View) {
        removeSafely(target)
        if (bannerView === target) {
            bannerView = null
            activeBanner = null
        }
    }

    private fun hideBanner() {
        bannerView?.let(::removeSafely)
        bannerView = null
        activeBanner = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showModeMenu() {
        if (modeMenuView != null || !orbAttached) return
        hideBanner()
        cancelShrink()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                val modeList by modes.collectAsStateWithLifecycle()
                val pState by pipelineState.collectAsStateWithLifecycle()
                val lastText by lastSuccessText.collectAsStateWithLifecycle()
                FloatingModeQuickMenu(
                    modes = modeList,
                    activeModeId = pState.activeModeId,
                    hasLastTranscript = lastText.isNotBlank(),
                    onSelectMode = { mode ->
                        dismissModeMenu()
                        onSelectMode(mode)
                    },
                    onCopyLast = {
                        dismissModeMenu()
                        onCopyLast()
                    },
                )
            }
        }
        lifecycleOwner.attachTo(view)
        view.alpha = 0f
        view.scaleX = 0.93f
        view.scaleY = 0.93f
        view.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                menuClosedAtMs = SystemClock.uptimeMillis()
                dismissModeMenu()
            }
            false
        }
        val params = createBaseParams(watchOutside = true).apply {
            gravity = Gravity.TOP or if (dockedRight) Gravity.END else Gravity.START
            x = dockedMarginX() + (12 * density).roundToInt()
            y = orbParams.y
        }
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (v.height <= 0) return
                v.removeOnLayoutChangeListener(this)
                if (v !== modeMenuView) return
                val above = orbParams.y - v.height - (4 * density).roundToInt()
                params.y = if (above > topInset()) above else orbParams.y + orbParams.height
                updateLayoutSafely(v, params)
                v.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(165L)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()
            }
        })
        runCatching {
            windowManager.addView(view, params)
            modeMenuView = view
            menuDismissJob?.cancel()
            menuDismissJob = scope.launch {
                delay(MENU_AUTO_CLOSE_MS)
                dismissModeMenu()
            }
        }
    }

    private fun dismissModeMenu() {
        menuDismissJob?.cancel()
        menuDismissJob = null
        modeMenuView?.let(::removeSafely)
        modeMenuView = null
        if (pipelineState.value.phase == OrbPhase.IDLE && orbAttached) {
            scheduleShrink()
        }
    }

    private fun repositionAuxOverlays() {
        bannerView?.let { v ->
            val lp = v.layoutParams as? WindowManager.LayoutParams ?: return@let
            val h = v.height.takeIf { it > 0 } ?: (58 * density).roundToInt()
            lp.y = (orbParams.y - h - (4 * density).roundToInt()).coerceAtLeast(topInset())
            updateLayoutSafely(v, lp)
        }
    }

    private fun computeTargetY(windowHeight: Int): Int {
        val prefY = (screenHeight() * preferredYFraction).roundToInt()
        val maxAboveKb = if (lastKeyboardTopPx != InputFocusSnapshot.NO_KEYBOARD_TOP && lastKeyboardTopPx > topInset()) {
            lastKeyboardTopPx - windowHeight - keyboardGapPx
        } else {
            screenHeight() - bottomInset() - windowHeight
        }
        return minOf(prefY, maxAboveKb).coerceIn(topInset(), maxAboveKb.coerceAtLeast(topInset()))
    }

    private fun clampY(y: Int, height: Int): Int {
        val minY = topInset()
        val maxY = (screenHeight() - bottomInset() - height).coerceAtLeast(minY)
        return y.coerceIn(minY, maxY)
    }

    private fun dockedMarginX(): Int = edgeMarginPx + if (dockedRight) endInset() else startInset()

    // 整理态不再拉成长条，只有录音态因内侧 28dp 取消钮略扩宽至 118dp（匹配 78dp 点阵光晕宿主）
    private fun windowWidthPx(phase: OrbPhase): Int = when (phase) {
        OrbPhase.RECORDING -> (118 * density).roundToInt()
        else -> (78 * density).roundToInt()
    }

    // 恒定 78dp 高度，确保 34dp ↔ 44dp ↔ 46dp 全部围绕同一圆心缩放，点阵光晕零裁切、零垂直抖动
    private fun windowHeightPx(): Int = (78 * density).roundToInt()

    private fun createBaseParams(watchOutside: Boolean = false): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                (if (watchOutside) WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0),
            PixelFormat.TRANSLUCENT,
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) setCanPlayMoveAnimation(false)
        }

    private fun updateLayoutSafely(view: View, params: WindowManager.LayoutParams) {
        if (!view.isAttachedToWindow) return
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun removeSafely(view: View) {
        // 绝不能用 isAttachedToWindow 拦截删除！刚 addView 尚未完成首帧挂载时 isAttachedToWindow 仍为 false，
        // 若跳过会导致横条变成永远关不掉的幽灵悬浮窗；直接 removeViewImmediate 彻底销毁。
        runCatching { windowManager.removeViewImmediate(view) }
            .onFailure { runCatching { windowManager.removeView(view) } }
    }

    private fun screenWidth(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        windowManager.currentWindowMetrics.bounds.width()
    } else {
        context.resources.displayMetrics.widthPixels
    }

    private fun screenHeight(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        windowManager.currentWindowMetrics.bounds.height()
    } else {
        context.resources.displayMetrics.heightPixels
    }

    private fun topInset(): Int = systemInsets()?.top ?: (28 * density).roundToInt()
    private fun bottomInset(): Int = systemInsets()?.bottom ?: (40 * density).roundToInt()
    private fun startInset(): Int = systemInsets()?.left ?: 0
    private fun endInset(): Int = systemInsets()?.right ?: 0

    private fun systemInsets(): android.graphics.Insets? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        } else {
            null
        }

    companion object {
        private const val PREFS_NAME = "voxen_orb_layout"
        private const val KEY_DOCKED_RIGHT = "docked_right"
        private const val KEY_Y_FRACTION = "y_fraction"
        private const val IDLE_SHRINK_DELAY_MS = 2_500L
        private const val MENU_AUTO_CLOSE_MS = 6_500L
        private const val OUTSIDE_TAP_GRACE_MS = 350L
        private const val SHRINK_WINDOW_DELAY_MS = 220L
        private const val FLING_VELOCITY_DP = 520f
    }
}
