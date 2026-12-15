package com.voxen.app.service.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.hypot

/**
 * 悬浮球根容器（丝滑无首帧瞬跳 + 惯性甩边速度采集）：
 * - 单击与长按透明下传给内部 Compose；
 * - 一旦手指滑过 touchSlop 即在当下坐标重新锚定起点，彻底消除传统悬浮窗首帧 24px 突兀跳动；
 * - 松手时回传横向初速度（px/s），支持轻甩跨屏惯性吸附对侧边缘。
 */
@SuppressLint("ViewConstructor")
internal class DraggableOverlayContainer(
    context: Context,
    private val onInteraction: () -> Unit,
    private val onDragStart: () -> Unit,
    private val onDragMove: (dx: Float, dy: Float) -> Unit,
    private val onDragEnd: (velocityX: Float) -> Unit,
) : FrameLayout(context) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var anchorRawX = 0f
    private var anchorRawY = 0f
    private var dragging = false
    private var velocityTracker: VelocityTracker? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        trackRawVelocity(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onInteraction()
                downRawX = ev.rawX
                downRawY = ev.rawY
                anchorRawX = ev.rawX
                anchorRawY = ev.rawY
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(ev.rawX - downRawX, ev.rawY - downRawY) > touchSlop) {
                    dragging = true
                    anchorRawX = ev.rawX
                    anchorRawY = ev.rawY
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onDragStart()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                recycleVelocityTracker()
            }
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        trackRawVelocity(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onInteraction()
                downRawX = ev.rawX
                downRawY = ev.rawY
                anchorRawX = ev.rawX
                anchorRawY = ev.rawY
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(ev.rawX - downRawX, ev.rawY - downRawY) > touchSlop) {
                    dragging = true
                    anchorRawX = ev.rawX
                    anchorRawY = ev.rawY
                    onDragStart()
                }
                if (dragging) {
                    onDragMove(ev.rawX - anchorRawX, ev.rawY - anchorRawY)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vx = computeXVelocity()
                recycleVelocityTracker()
                if (dragging) {
                    onDragEnd(vx)
                }
                dragging = false
            }
        }
        return true
    }

    private fun trackRawVelocity(ev: MotionEvent) {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            recycleVelocityTracker()
            velocityTracker = VelocityTracker.obtain()
        }
        val tracker = velocityTracker ?: return
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        tracker.addMovement(copy)
        copy.recycle()
    }

    private fun computeXVelocity(): Float {
        val tracker = velocityTracker ?: return 0f
        tracker.computeCurrentVelocity(1000)
        return tracker.xVelocity
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
