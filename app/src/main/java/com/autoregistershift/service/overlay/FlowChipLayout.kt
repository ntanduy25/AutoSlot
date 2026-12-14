package com.autoregistershift.service.overlay

import android.content.Context
import android.view.View
import android.view.ViewGroup

/** Lightweight wrapping flow container for compact zone pill chips inside the overlay. */
internal class FlowChipLayout(
    context: Context,
    private val horizontalGapPx: Int,
    private val verticalGapPx: Int
) : ViewGroup(context) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        }
        val childWidthSpec = if (maxWidth == Int.MAX_VALUE) {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        } else {
            MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST)
        }
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        var lineWidth = 0
        var lineHeight = 0
        var totalHeight = 0
        var maxLineWidth = 0

        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            child.measure(childWidthSpec, childHeightSpec)
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (lineWidth > 0 && lineWidth + horizontalGapPx + cw > maxWidth) {
                totalHeight += lineHeight + verticalGapPx
                maxLineWidth = maxOf(maxLineWidth, lineWidth)
                lineWidth = cw
                lineHeight = ch
            } else {
                lineWidth = if (lineWidth == 0) cw else lineWidth + horizontalGapPx + cw
                lineHeight = maxOf(lineHeight, ch)
            }
        }
        if (lineHeight > 0) {
            totalHeight += lineHeight
            maxLineWidth = maxOf(maxLineWidth, lineWidth)
        }

        val desiredWidth = maxLineWidth + paddingLeft + paddingRight
        val desiredHeight = totalHeight + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val contentRight = (right - left - paddingRight).coerceAtLeast(paddingLeft)
        var x = paddingLeft
        var y = paddingTop
        var lineHeight = 0

        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (x > paddingLeft && x + cw > contentRight) {
                x = paddingLeft
                y += lineHeight + verticalGapPx
                lineHeight = 0
            }
            child.layout(x, y, x + cw, y + ch)
            x += cw + horizontalGapPx
            lineHeight = maxOf(lineHeight, ch)
        }
    }
}
