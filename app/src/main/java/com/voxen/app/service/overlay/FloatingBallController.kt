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
 * 管理 Voxen 全部悬浮层窗口（主悬浮球、上方恢复/重试浮层、长按模式快切浮层）：
 * - 精准跟随系统键盘高度，自动悬浮于键盘上方边缘，绝不遮挡键位或被键盘盖住。
 * - 静置 3 秒自动柔和半隐，触摸即刻唤醒。
 * - 窗口预先扩容、动画结束后再收窄，杜绝变形裁切与 Android 14+ 位移拖尾。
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
    private val edgeMarginPx = (10 * density).roundToInt()
    private val keyboardGapPx = (14 * density).roundToInt()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lifecycleOwner = OverlayLifecycleOwner()

    private var dockedRight by mutableStateOf(prefs.getBoolean(KEY_DOCKED_RIGHT, true))
    private var dimmed by mutableStateOf(false)
    private var preferredYFraction: Float = prefs.getFloat(KEY_Y_FRACTION, 0.52f)
    private var lastKeyboardTopPx: Int = InputFocusSnapshot.NO_KEYBOARD_TOP

    private var orbRoot: DraggableOverlayContainer? = null
    private var orbAttached = false
    private var bannerView: ComposeView? = null
    private var modeMenuView: ComposeView? = null

    private var dragStartX = 0
    private var dragStartY = 0
    private var snapAnimator: ValueAnimator? = null
    private var dimTimerJob: Job? = null
    private var menuDismissJob: Job? = null
    private var menuClosedAtMs = 0L
    private var observersJob: Job? = null

    private val orbParams = createBaseParams().apply {
        width = windowWidthPx(OrbPhase.IDLE)
        height = windowHeightPx(OrbPhase.IDLE)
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
                    dimmed = dimmed,
                    dockedRight = dockedRight,
                    onTap = {
                        wakeFromDim()
                        if (SystemClock.uptimeMillis() - menuClosedAtMs > OUTSIDE_TAP_GRACE_MS) {
                            onTapOrb()
                        }
                    },
                    onLongPress = {
                        wakeFromDim()
                        showModeMenu()
                    },
                    onCancelRecording = {
                        wakeFromDim()
                        onCancelRecording()
                    },
                )
            }
        }

        orbRoot = DraggableOverlayContainer(
            context = context,
            onInteraction = ::wakeFromDim,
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
                    adjustWindowForPhase(phase)
                    updateScreenAwakeFlag(phase == OrbPhase.RECORDING && keepScreenOnWhileRecording.value)
                    if (phase == OrbPhase.IDLE) {
                        scheduleDim()
                    } else {
                        cancelDim()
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
        orbParams.x = dockedMarginX()
        orbParams.y = computeTargetY(orbParams.height)
        if (!orbAttached) {
            runCatching {
                windowManager.addView(root, orbParams)
                orbAttached = true
            }
        } else {
            updateLayoutSafely(root, orbParams)
        }
        wakeFromDim()
        pipelineState.value.banner?.let { showOrUpdateBanner(it) }
    }

    fun updateKeyboardTop(keyboardTopPx: Int) {
        if (lastKeyboardTopPx == keyboardTopPx) return
        lastKeyboardTopPx = keyboardTopPx
        val root = orbRoot ?: return
        if (!orbAttached) return
        orbParams.y = computeTargetY(orbParams.height)
        updateLayoutSafely(root, orbParams)
        repositionAuxOverlays()
    }

    fun hide() {
        dismissModeMenu()
        hideBanner()
        cancelDim()
        val root = orbRoot ?: return
        if (!orbAttached) return
        removeSafely(root)
        orbAttached = false
    }

    fun onConfigurationChanged() {
        dismissModeMenu()
        val root = orbRoot ?: return
        if (!orbAttached) return
        snapAnimator?.cancel()
        orbParams.x = dockedMarginX()
        orbParams.y = computeTargetY(orbParams.height)
        updateLayoutSafely(root, orbParams)
        repositionAuxOverlays()
    }

    fun destroy() {
        observersJob?.cancel()
        snapAnimator?.cancel()
        hide()
        lifecycleOwner.destroy()
        orbRoot = null
    }

    private suspend fun adjustWindowForPhase(phase: OrbPhase) {
        val root = orbRoot ?: return
        val targetW = windowWidthPx(phase)
        val targetH = windowHeightPx(phase)
        val shrinking = targetW < orbParams.width || targetH < orbParams.height
        val oldH = orbParams.height
        orbParams.width = maxOf(targetW, orbParams.width)
        orbParams.height = maxOf(targetH, orbParams.height)
        if (orbParams.height != oldH) {
            orbParams.y = clampY(orbParams.y - (orbParams.height - oldH) / 2, orbParams.height)
        }
        if (orbAttached) updateLayoutSafely(root, orbParams)

        if (shrinking) {
            delay(SHRINK_DELAY_MS)
            val prevH = orbParams.height
            orbParams.width = targetW
            orbParams.height = targetH
            orbParams.y = clampY(orbParams.y + (prevH - targetH) / 2, targetH)
            if (orbAttached) updateLayoutSafely(root, orbParams)
        }
        repositionAuxOverlays()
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

    private fun wakeFromDim() {
        dimmed = false
        if (pipelineState.value.phase == OrbPhase.IDLE && orbAttached) {
            scheduleDim()
        }
    }

    private fun scheduleDim() {
        dimTimerJob?.cancel()
        dimTimerJob = scope.launch {
            delay(IDLE_DIM_DELAY_MS)
            if (pipelineState.value.phase == OrbPhase.IDLE && modeMenuView == null) {
                dimmed = true
            }
        }
    }

    private fun cancelDim() {
        dimTimerJob?.cancel()
        dimTimerJob = null
        dimmed = false
    }

    private fun handleDragStart() {
        snapAnimator?.cancel()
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

    private fun handleDragEnd() {
        val root = orbRoot ?: return
        val sw = screenWidth()
        val w = root.width.takeIf { it > 0 } ?: orbParams.width
        val snapRight = (orbParams.x + w / 2) >= (sw / 2)
        val targetX = if (snapRight) sw - w - edgeMarginPx - endInset() else edgeMarginPx + startInset()
        snapAnimator = ValueAnimator.ofInt(orbParams.x, targetX).apply {
            duration = 260L
            interpolator = OvershootInterpolator(0.9f)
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
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                FloatingRecoveryBannerCard(
                    banner = banner,
                    onCopy = onCopyText,
                    onRetry = onRetryRecord,
                    onDismiss = onDismissBanner,
                )
            }
        }
        lifecycleOwner.attachTo(view)
        val params = createBaseParams().apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (orbParams.y - (74 * density).roundToInt()).coerceAtLeast(topInset())
            alpha = 0f
        }
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (v.height <= 0) return
                v.removeOnLayoutChangeListener(this)
                params.y = (orbParams.y - v.height - (8 * density).roundToInt()).coerceAtLeast(topInset())
                params.alpha = 1f
                updateLayoutSafely(v, params)
            }
        })
        runCatching {
            windowManager.addView(view, params)
            bannerView = view
        }
    }

    private fun hideBanner() {
        bannerView?.let(::removeSafely)
        bannerView = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showModeMenu() {
        if (modeMenuView != null || !orbAttached) return
        hideBanner()
        cancelDim()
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
        view.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                menuClosedAtMs = SystemClock.uptimeMillis()
                dismissModeMenu()
            }
            false
        }
        val params = createBaseParams(watchOutside = true).apply {
            gravity = Gravity.TOP or if (dockedRight) Gravity.END else Gravity.START
            x = dockedMarginX()
            y = orbParams.y
            alpha = 0f
        }
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (v.height <= 0) return
                v.removeOnLayoutChangeListener(this)
                val above = orbParams.y - v.height - (8 * density).roundToInt()
                params.y = if (above > topInset()) above else orbParams.y + orbParams.height + (8 * density).roundToInt()
                params.alpha = 1f
                updateLayoutSafely(v, params)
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
            scheduleDim()
        }
    }

    private fun repositionAuxOverlays() {
        bannerView?.let { v ->
            val lp = v.layoutParams as? WindowManager.LayoutParams ?: return@let
            val h = v.height.takeIf { it > 0 } ?: (62 * density).roundToInt()
            lp.y = (orbParams.y - h - (8 * density).roundToInt()).coerceAtLeast(topInset())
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

    private fun windowWidthPx(phase: OrbPhase): Int = when (phase) {
        OrbPhase.IDLE, OrbPhase.INSERTED_FLASH -> (62 * density).roundToInt()
        OrbPhase.RECORDING -> (118 * density).roundToInt()
        OrbPhase.TRANSCRIBING, OrbPhase.THINKING -> (150 * density).roundToInt()
    }

    private fun windowHeightPx(phase: OrbPhase): Int = when (phase) {
        OrbPhase.IDLE, OrbPhase.INSERTED_FLASH -> (62 * density).roundToInt()
        OrbPhase.RECORDING -> (82 * density).roundToInt()
        OrbPhase.TRANSCRIBING, OrbPhase.THINKING -> (60 * density).roundToInt()
    }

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
        runCatching {
            if (view.isAttachedToWindow) windowManager.removeView(view)
        }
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
        private const val IDLE_DIM_DELAY_MS = 3_000L
        private const val MENU_AUTO_CLOSE_MS = 6_500L
        private const val OUTSIDE_TAP_GRACE_MS = 350L
        private const val SHRINK_DELAY_MS = 360L
    }
}
