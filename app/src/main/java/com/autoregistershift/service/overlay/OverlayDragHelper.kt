package com.autoregistershift.service.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ScrollView
import androidx.annotation.RequiresApi

/**
 * Distinguishes quick taps from drags using [ViewConfiguration.getScaledTouchSlop].
 * Allows smooth one-motion dragging on both header bars and compact capsule controls.
 */
@SuppressLint("ClickableViewAccessibility")
internal fun View.attachOverlayDrag(
    isClickableTarget: Boolean,
    readCurrentPosition: () -> Pair<Int, Int>?,
    onDragTo: (x: Int, y: Int) -> Unit,
    onDragFinished: () -> Unit
) {
    val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    val slopSquared = touchSlop * touchSlop
    var startX = 0
    var startY = 0
    var downRawX = 0f
    var downRawY = 0f
    var dragging = false
    var tracking = false

    setOnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val origin = readCurrentPosition() ?: return@setOnTouchListener false
                startX = origin.first
                startY = origin.second
                downRawX = event.rawX
                downRawY = event.rawY
                dragging = false
                tracking = true
                if (isClickableTarget && view.isEnabled) {
                    view.isPressed = true
                }
                true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return@setOnTouchListener false
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && (dx * dx + dy * dy) > slopSquared) {
                    dragging = true
                    view.isPressed = false
                }
                if (dragging) {
                    onDragTo(startX + dx.toInt(), startY + dy.toInt())
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                if (!tracking) return@setOnTouchListener false
                val wasDragging = dragging
                tracking = false
                dragging = false
                view.isPressed = false
                if (wasDragging) {
                    onDragFinished()
                } else if (isClickableTarget && view.isEnabled) {
                    view.performClick()
                }
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                val wasDragging = dragging
                tracking = false
                dragging = false
                view.isPressed = false
                if (wasDragging) {
                    onDragFinished()
                }
                true
            }
            else -> tracking
        }
    }
}

/** Vertical ScrollView capped to a fraction of the usable viewport height. */
internal class MaxHeightScrollView(context: Context) : ScrollView(context) {
    var maxHeightPx: Int = Int.MAX_VALUE
        set(value) {
            val sanitized = value.coerceAtLeast(1)
            if (field == sanitized) return
            field = sanitized
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cappedSpec = if (maxHeightPx in 1 until Int.MAX_VALUE) {
            val requestedMode = MeasureSpec.getMode(heightMeasureSpec)
            val requestedSize = MeasureSpec.getSize(heightMeasureSpec)
            val limit = when (requestedMode) {
                MeasureSpec.EXACTLY, MeasureSpec.AT_MOST -> minOf(requestedSize, maxHeightPx)
                else -> maxHeightPx
            }
            MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST)
        } else {
            heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, cappedSpec)
    }
}

internal data class UsableViewport(
    val widthPx: Int,
    val heightPx: Int
)

internal object OverlayBoundsHelper {
    fun usableViewport(context: Context, windowManager: WindowManager): UsableViewport =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            usableViewportApi30(windowManager)
        } else {
            usableViewportLegacy(context)
        }

    fun clampPosition(
        x: Int,
        y: Int,
        viewWidth: Int,
        viewHeight: Int,
        viewport: UsableViewport,
        edgeMarginPx: Int
    ): Pair<Int, Int> {
        val maxX = (viewport.widthPx - viewWidth - edgeMarginPx).coerceAtLeast(0)
        val maxY = (viewport.heightPx - viewHeight - edgeMarginPx).coerceAtLeast(0)
        val minX = edgeMarginPx.coerceAtMost(maxX)
        val minY = edgeMarginPx.coerceAtMost(maxY)
        return x.coerceIn(minX, maxX) to y.coerceIn(minY, maxY)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun usableViewportApi30(windowManager: WindowManager): UsableViewport {
        val metrics = windowManager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        val width = (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1)
        val height = (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
        return UsableViewport(width, height)
    }

    private fun usableViewportLegacy(context: Context): UsableViewport {
        val metrics = context.resources.displayMetrics
        val statusBarId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBarHeight = if (statusBarId > 0) {
            context.resources.getDimensionPixelSize(statusBarId)
        } else {
            0
        }
        return UsableViewport(
            widthPx = metrics.widthPixels.coerceAtLeast(1),
            heightPx = (metrics.heightPixels - statusBarHeight).coerceAtLeast(1)
        )
    }
}
