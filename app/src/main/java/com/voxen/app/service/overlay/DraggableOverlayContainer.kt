package com.voxen.app.service.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.hypot

/**
 * 悬浮球根容器：
 * 单击与长按直接透传给内部 Compose 交互；一旦手指滑动超过系统 touchSlop 即平滑接管，
 * 使用全局 rawX / rawY 坐标驱动悬浮窗自由拖动，避免窗口位移引起的坐标反馈抖动。
 */
@SuppressLint("ViewConstructor")
internal class DraggableOverlayContainer(
    context: Context,
    private val onInteraction: () -> Unit,
    private val onDragStart: () -> Unit,
    private val onDragMove: (dx: Float, dy: Float) -> Unit,
    private val onDragEnd: () -> Unit,
) : FrameLayout(context) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var dragging = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onInteraction()
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(ev.rawX - downRawX, ev.rawY - downRawY) > touchSlop) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onDragStart()
                    return true
                }
            }
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onInteraction()
                downRawX = ev.rawX
                downRawY = ev.rawY
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(ev.rawX - downRawX, ev.rawY - downRawY) > touchSlop) {
                    dragging = true
                    onDragStart()
                }
                if (dragging) {
                    onDragMove(ev.rawX - downRawX, ev.rawY - downRawY)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    onDragEnd()
                }
                dragging = false
            }
        }
        return true
    }
}
