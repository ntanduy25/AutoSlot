package com.autoregistershift.service.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

internal enum class GlassIcon {
    PLAY,
    PAUSE,
    STOP,
    EXPAND_PLUS,
    COLLAPSE_MINUS,
    REFRESH,
    OPEN_APP,
    CLOSE,
    SYNC,
    SHIELD
}

/** Sharp rounded vector glyphs scaled on a 24x24 grid with optional light halo for clear glass. */
internal class GlassIconDrawable(
    private var icon: GlassIcon,
    tint: Int,
    private var haloColor: Int = Color.TRANSPARENT
) : Drawable() {

    private var iconColor: Int = tint
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        strokeWidth = 2.25f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        strokeWidth = 3.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rectF = RectF()

    fun update(newIcon: GlassIcon = icon, tint: Int = iconColor, halo: Int = haloColor) {
        if (icon == newIcon && iconColor == tint && haloColor == halo) return
        icon = newIcon
        iconColor = tint
        haloColor = halo
        paint.color = tint
        haloPaint.color = halo
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) return
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(w / 24f, h / 24f)

        if (Color.alpha(haloColor) > 0) {
            drawGlyph(canvas, haloPaint, isHalo = true)
        }
        drawGlyph(canvas, paint, isHalo = false)
        canvas.restoreToCount(saved)
    }

    private fun drawGlyph(canvas: Canvas, activePaint: Paint, isHalo: Boolean) {
        when (icon) {
            GlassIcon.PLAY -> {
                activePaint.style = if (isHalo) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
                path.reset()
                path.moveTo(8f, 5.2f)
                path.lineTo(19.2f, 12f)
                path.lineTo(8f, 18.8f)
                path.close()
                canvas.drawPath(path, activePaint)
            }
            GlassIcon.PAUSE -> {
                activePaint.style = if (isHalo) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
                rectF.set(6.4f, 5.2f, 10.4f, 18.8f)
                canvas.drawRoundRect(rectF, 1.4f, 1.4f, activePaint)
                rectF.set(13.6f, 5.2f, 17.6f, 18.8f)
                canvas.drawRoundRect(rectF, 1.4f, 1.4f, activePaint)
            }
            GlassIcon.STOP -> {
                activePaint.style = if (isHalo) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
                rectF.set(6.2f, 6.2f, 17.8f, 17.8f)
                canvas.drawRoundRect(rectF, 2.6f, 2.6f, activePaint)
            }
            GlassIcon.EXPAND_PLUS -> {
                activePaint.style = Paint.Style.STROKE
                canvas.drawLine(12f, 5.2f, 12f, 18.8f, activePaint)
                canvas.drawLine(5.2f, 12f, 18.8f, 12f, activePaint)
            }
            GlassIcon.COLLAPSE_MINUS -> {
                activePaint.style = Paint.Style.STROKE
                canvas.drawLine(5.5f, 12f, 18.5f, 12f, activePaint)
            }
            GlassIcon.REFRESH -> {
                activePaint.style = Paint.Style.STROKE
                rectF.set(4.8f, 4.8f, 19.2f, 19.2f)
                canvas.drawArc(rectF, 35f, 285f, false, activePaint)
                path.reset()
                path.moveTo(15.3f, 4.2f)
                path.lineTo(19.6f, 4.8f)
                path.lineTo(18.7f, 9.0f)
                canvas.drawPath(path, activePaint)
            }
            GlassIcon.OPEN_APP -> {
                activePaint.style = Paint.Style.STROKE
                path.reset()
                path.moveTo(13.5f, 5.2f)
                path.lineTo(18.8f, 5.2f)
                path.lineTo(18.8f, 10.5f)
                canvas.drawPath(path, activePaint)
                canvas.drawLine(10.8f, 13.2f, 18.6f, 5.4f, activePaint)
                path.reset()
                path.moveTo(18.2f, 14.0f)
                path.lineTo(18.2f, 17.4f)
                path.quadTo(18.2f, 18.8f, 16.8f, 18.8f)
                path.lineTo(6.6f, 18.8f)
                path.quadTo(5.2f, 18.8f, 5.2f, 17.4f)
                path.lineTo(5.2f, 7.2f)
                path.quadTo(5.2f, 5.8f, 6.6f, 5.8f)
                path.lineTo(10.0f, 5.8f)
                canvas.drawPath(path, activePaint)
            }
            GlassIcon.CLOSE -> {
                activePaint.style = Paint.Style.STROKE
                canvas.drawLine(6.4f, 6.4f, 17.6f, 17.6f, activePaint)
                canvas.drawLine(17.6f, 6.4f, 6.4f, 17.6f, activePaint)
            }
            GlassIcon.SYNC -> {
                activePaint.style = Paint.Style.STROKE
                rectF.set(5f, 5f, 19f, 19f)
                canvas.drawArc(rectF, -145f, 125f, false, activePaint)
                path.reset()
                path.moveTo(15.2f, 4.6f)
                path.lineTo(18.8f, 6.5f)
                path.lineTo(17.0f, 10.0f)
                canvas.drawPath(path, activePaint)
                canvas.drawArc(rectF, 35f, 125f, false, activePaint)
                path.reset()
                path.moveTo(8.8f, 19.4f)
                path.lineTo(5.2f, 17.5f)
                path.lineTo(7.0f, 14.0f)
                canvas.drawPath(path, activePaint)
            }
            GlassIcon.SHIELD -> {
                activePaint.style = Paint.Style.STROKE
                path.reset()
                path.moveTo(12f, 3.8f)
                path.lineTo(18.6f, 6.6f)
                path.lineTo(18.6f, 11.7f)
                path.quadTo(18.6f, 16.7f, 12f, 20.1f)
                path.quadTo(5.4f, 16.7f, 5.4f, 11.7f)
                path.lineTo(5.4f, 6.6f)
                path.close()
                canvas.drawPath(path, activePaint)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        haloPaint.alpha = (Color.alpha(haloColor) * (alpha / 255f)).toInt()
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = 24
    override fun getIntrinsicHeight(): Int = 24
}

/** Luminous jewel status dot seated inside a crisp thin refractive glass bezel. */
internal class GlassStatusDotDrawable(private val density: Float) : Drawable() {
    private var coreColor: Int = LiquidGlassPalette.STATUS_IDLE
    private var pulseFraction: Float = 0f
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt() }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xD9FFFFFF.toInt()
        strokeWidth = 0.9f * density
    }

    fun setStatusColor(color: Int) {
        if (coreColor == color) return
        coreColor = color
        rebuildGlow()
        invalidateSelf()
    }

    fun setPulseFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (pulseFraction == clamped) return
        pulseFraction = clamped
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildGlow()
    }

    private fun rebuildGlow() {
        val cx = bounds.width() * 0.5f
        val cy = bounds.height() * 0.5f
        val radius = (minOf(cx, cy)).coerceAtLeast(1f)
        corePaint.color = coreColor
        glowPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(
                LiquidGlassPalette.withAlphaScale(coreColor, 0.58f),
                LiquidGlassPalette.withAlphaScale(coreColor, 0.16f),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.25f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 1f || h <= 1f) return
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        val cx = w * 0.5f
        val cy = h * 0.5f
        val maxR = minOf(cx, cy)
        val glowScale = 0.80f + pulseFraction * 0.20f
        glowPaint.alpha = (165 + (pulseFraction * 90f).toInt()).coerceIn(0, 255)
        canvas.drawCircle(cx, cy, maxR * glowScale, glowPaint)

        val coreR = maxR * 0.50f
        canvas.drawCircle(cx, cy, coreR, corePaint)
        canvas.drawCircle(cx - coreR * 0.28f, cy - coreR * 0.28f, coreR * 0.28f, glintPaint)
        canvas.drawCircle(cx, cy, coreR, rimPaint)
        canvas.restoreToCount(saved)
    }

    override fun setAlpha(alpha: Int) {
        corePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        corePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
