package com.autoregistershift.service.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable

internal data class LiquidGlassSpec(
    val density: Float,
    val cornerRadiusDp: Float = 0f, // <= 0f creates a full capsule or circle.
    val tint: LiquidGlassTint = LiquidGlassTint.CLEAR,
    val isSheetSurface: Boolean = false,
    val isCircular: Boolean = false,
    val chromaticRim: Boolean = false,
    val chromaticIntensity: Float = 0.85f,
    val borderWidthDp: Float = 1.1f,
    val readabilityFrost: Boolean = false,
    val insetPaddingDp: Float = 1.8f
)

/**
 * Custom hardware-accelerated optical Liquid Glass drawable modeled for very high clarity:
 * - Translucent diagonal white glass wash (~9%–24% opacity)
 * - Optional vibrant inset jewel pill nested beneath the refractive outer flange
 * - Upper curved meniscus highlight & subtle convex radial catchlight
 * - Crisp bright white specular rim + restrained cyan/violet/magenta corner dispersion hairline
 * - Delicate low-alpha outer dark-cool contour so clear controls stay crisp over white apps
 */
internal class LiquidGlassDrawable(
    initialSpec: LiquidGlassSpec
) : Drawable() {

    private var spec: LiquidGlassSpec = initialSpec
    private var isPressedState = false
    private var isEnabledState = true
    private var drawableAlpha = 255

    private val outerRect = RectF()
    private val rimRect = RectF()
    private val hairlineRect = RectF()
    private val bleedRect = RectF()
    private val jewelRect = RectF()
    private val sheenRect = RectF()
    private val bottomBevelRect = RectF()
    private val arcRect = RectF()

    private val outerPath = Path()
    private val jewelPath = Path()
    private var resolvedRadius = 0f
    private var jewelRadius = 0f
    private var cachedWidth = 0
    private var cachedHeight = 0

    private val baseFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val convexPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val jewelFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val jewelSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val jewelRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bottomBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val specularRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val circleGlintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val chromaticRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rimBleedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val outerHairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = LiquidGlassPalette.OUTER_HAIRLINE
    }

    fun updateSpec(newSpec: LiquidGlassSpec) {
        if (spec == newSpec) return
        spec = newSpec
        rebuildShaders()
        invalidateSelf()
    }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val pressed = android.R.attr.state_pressed in state
        val enabled = android.R.attr.state_enabled in state
        if (pressed == isPressedState && enabled == isEnabledState) return false
        isPressedState = pressed
        isEnabledState = enabled
        rebuildShaders()
        invalidateSelf()
        return true
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        cachedWidth = bounds.width()
        cachedHeight = bounds.height()
        rebuildShaders()
    }

    private fun isJewelTint(tint: LiquidGlassTint): Boolean = when (tint) {
        LiquidGlassTint.EMERALD,
        LiquidGlassTint.BLUE,
        LiquidGlassTint.AMBER,
        LiquidGlassTint.ROSE -> true
        LiquidGlassTint.CLEAR,
        LiquidGlassTint.WELL -> false
    }

    private fun dp(value: Float): Float = value * spec.density

    private fun rebuildShaders() {
        val w = cachedWidth.toFloat()
        val h = cachedHeight.toFloat()
        if (w <= 1f || h <= 1f) return

        val halfMin = minOf(w, h) * 0.5f
        val hairlineWidth = dp(0.6f).coerceAtLeast(1f)
        val borderWidth = dp(spec.borderWidthDp).coerceAtLeast(1f)
        val jewel = isJewelTint(spec.tint)

        outerRect.set(0f, 0f, w, h)
        resolvedRadius = if (spec.isCircular || spec.cornerRadiusDp <= 0f) {
            halfMin
        } else {
            dp(spec.cornerRadiusDp).coerceAtMost(halfMin)
        }
        outerPath.reset()
        outerPath.addRoundRect(outerRect, resolvedRadius, resolvedRadius, Path.Direction.CW)

        val rimInset = hairlineWidth * 0.65f + borderWidth * 0.5f
        rimRect.set(rimInset, rimInset, (w - rimInset).coerceAtLeast(rimInset), (h - rimInset).coerceAtLeast(rimInset))

        val hairlineInset = hairlineWidth * 0.5f
        hairlineRect.set(
            hairlineInset,
            hairlineInset,
            (w - hairlineInset).coerceAtLeast(hairlineInset),
            (h - hairlineInset).coerceAtLeast(hairlineInset)
        )
        outerHairlinePaint.strokeWidth = hairlineWidth

        val baseColors = when {
            spec.readabilityFrost && !jewel -> intArrayOf(0xFBFFFFFF.toInt(), 0xF5F4F7FC.toInt(), 0xF9FFFFFF.toInt())
            jewel -> intArrayOf(
                LiquidGlassPalette.FLANGE_TOP_LEFT,
                LiquidGlassPalette.FLANGE_MID,
                LiquidGlassPalette.FLANGE_BOTTOM_RIGHT
            )
            spec.tint == LiquidGlassTint.WELL && isPressedState -> intArrayOf(
                LiquidGlassPalette.WELL_PRESSED_TOP_LEFT,
                LiquidGlassPalette.WELL_PRESSED_MID,
                LiquidGlassPalette.WELL_PRESSED_BOTTOM_RIGHT
            )
            spec.tint == LiquidGlassTint.WELL -> intArrayOf(
                LiquidGlassPalette.WELL_TOP_LEFT,
                LiquidGlassPalette.WELL_MID,
                LiquidGlassPalette.WELL_BOTTOM_RIGHT
            )
            isPressedState -> intArrayOf(
                LiquidGlassPalette.GLASS_PRESSED_TOP_LEFT,
                LiquidGlassPalette.GLASS_PRESSED_MID,
                LiquidGlassPalette.GLASS_PRESSED_BOTTOM_RIGHT
            )
            spec.isSheetSurface -> intArrayOf(
                LiquidGlassPalette.SHEET_TOP_LEFT,
                LiquidGlassPalette.SHEET_MID,
                LiquidGlassPalette.SHEET_BOTTOM_RIGHT
            )
            else -> intArrayOf(
                LiquidGlassPalette.GLASS_TOP_LEFT,
                LiquidGlassPalette.GLASS_MID,
                LiquidGlassPalette.GLASS_BOTTOM_RIGHT
            )
        }
        baseFillPaint.shader = LinearGradient(
            0f, 0f, w, h,
            baseColors,
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )

        if (!jewel && (spec.isCircular || spec.tint == LiquidGlassTint.CLEAR)) {
            val glowRadius = (maxOf(w, h) * if (spec.isCircular) 0.72f else 0.62f).coerceAtLeast(1f)
            val intensity = if (spec.isSheetSurface) 0.62f else 1f
            convexPaint.shader = RadialGradient(
                w * 0.34f,
                h * 0.22f,
                glowRadius,
                intArrayOf(
                    LiquidGlassPalette.withAlphaScale(LiquidGlassPalette.CONVEX_GLOW_CENTER, intensity),
                    LiquidGlassPalette.withAlphaScale(LiquidGlassPalette.CONVEX_GLOW_MID, intensity),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            convexPaint.shader = null
        }

        if (jewel) {
            val inset = dp(spec.insetPaddingDp).coerceAtMost(halfMin * 0.35f)
            jewelRect.set(inset, inset, (w - inset).coerceAtLeast(inset), (h - inset).coerceAtLeast(inset))
            jewelRadius = (resolvedRadius - inset).coerceAtLeast(0f)
            jewelPath.reset()
            jewelPath.addRoundRect(jewelRect, jewelRadius, jewelRadius, Path.Direction.CW)

            val (topColor, bottomColor, bleedColor) = when (spec.tint) {
                LiquidGlassTint.EMERALD -> Triple(
                    LiquidGlassPalette.EMERALD_TOP,
                    LiquidGlassPalette.EMERALD_BOTTOM,
                    LiquidGlassPalette.EMERALD_RIM_BLEED
                )
                LiquidGlassTint.BLUE -> Triple(
                    LiquidGlassPalette.BLUE_TOP,
                    LiquidGlassPalette.BLUE_BOTTOM,
                    LiquidGlassPalette.BLUE_RIM_BLEED
                )
                LiquidGlassTint.AMBER -> Triple(
                    LiquidGlassPalette.AMBER_TOP,
                    LiquidGlassPalette.AMBER_BOTTOM,
                    LiquidGlassPalette.AMBER_RIM_BLEED
                )
                LiquidGlassTint.ROSE -> Triple(
                    LiquidGlassPalette.ROSE_TOP,
                    LiquidGlassPalette.ROSE_BOTTOM,
                    LiquidGlassPalette.ROSE_RIM_BLEED
                )
                else -> Triple(Color.TRANSPARENT, Color.TRANSPARENT, Color.TRANSPARENT)
            }
            val pressScale = if (isPressedState) 1f else 0.94f
            jewelFillPaint.shader = LinearGradient(
                jewelRect.left,
                jewelRect.top,
                jewelRect.left,
                jewelRect.bottom.coerceAtLeast(jewelRect.top + 1f),
                LiquidGlassPalette.withAlphaScale(topColor, pressScale),
                LiquidGlassPalette.withAlphaScale(bottomColor, pressScale),
                Shader.TileMode.CLAMP
            )

            val jewelSheenBottom = jewelRect.top + (jewelRect.height() * 0.50f).coerceAtLeast(1f)
            jewelSheenPaint.shader = LinearGradient(
                0f, jewelRect.top, 0f, jewelSheenBottom,
                intArrayOf(0x66FFFFFF, 0x1AFFFFFF, Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )

            jewelRimPaint.strokeWidth = dp(0.75f).coerceAtLeast(1f)
            jewelRimPaint.shader = LinearGradient(
                0f, jewelRect.top, 0f, jewelRect.bottom.coerceAtLeast(jewelRect.top + 1f),
                intArrayOf(0xA6FFFFFF.toInt(), 0x1AFFFFFF, 0x4DFFFFFF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )

            val bleedInset = dp(0.85f)
            bleedRect.set(
                bleedInset,
                bleedInset,
                (w - bleedInset).coerceAtLeast(bleedInset),
                (h - bleedInset).coerceAtLeast(bleedInset)
            )
            rimBleedPaint.strokeWidth = dp(1.05f).coerceAtLeast(1f)
            rimBleedPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(
                    bleedColor,
                    LiquidGlassPalette.withAlphaScale(bleedColor, 0.14f),
                    LiquidGlassPalette.withAlphaScale(bleedColor, 0.14f),
                    bleedColor
                ),
                floatArrayOf(0f, 0.34f, 0.66f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            jewelFillPaint.shader = null
            rimBleedPaint.shader = null
        }

        val sheenHeight = minOf(h * 0.42f, dp(if (spec.isSheetSurface) 28f else 18f)).coerceAtLeast(1f)
        sheenRect.set(0f, 0f, w, sheenHeight)
        val sheenTop = when {
            jewel -> LiquidGlassPalette.SHEEN_TOP_JEWEL
            spec.tint == LiquidGlassTint.WELL -> LiquidGlassPalette.SHEEN_TOP_WELL
            else -> LiquidGlassPalette.SHEEN_TOP_CLEAR
        }
        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, sheenHeight,
            intArrayOf(sheenTop, LiquidGlassPalette.SHEEN_MID, Color.TRANSPARENT),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )

        val bevelHeight = minOf(h * 0.22f, dp(10f)).coerceAtLeast(1f)
        bottomBevelRect.set(0f, h - bevelHeight, w, h)
        bottomBevelPaint.shader = LinearGradient(
            0f, h - bevelHeight, 0f, h,
            intArrayOf(Color.TRANSPARENT, LiquidGlassPalette.BOTTOM_BEVEL_SHADOW, LiquidGlassPalette.BOTTOM_BEVEL_GLINT),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )

        specularRimPaint.strokeWidth = borderWidth
        specularRimPaint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(
                LiquidGlassPalette.RIM_BRIGHT,
                LiquidGlassPalette.RIM_SOFT,
                LiquidGlassPalette.RIM_FAINT,
                LiquidGlassPalette.RIM_MID_RETURN,
                LiquidGlassPalette.RIM_COUNTER
            ),
            floatArrayOf(0f, 0.22f, 0.50f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )

        if (spec.isCircular) {
            val glintInset = rimInset + dp(0.15f)
            arcRect.set(
                glintInset,
                glintInset,
                (w - glintInset).coerceAtLeast(glintInset),
                (h - glintInset).coerceAtLeast(glintInset)
            )
            circleGlintPaint.strokeWidth = dp(1.3f).coerceAtLeast(1f)
            circleGlintPaint.shader = SweepGradient(
                w * 0.5f,
                h * 0.5f,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    0xB8FFFFFF.toInt(),
                    0xFAFFFFFF.toInt(),
                    0x9EFFFFFF.toInt(),
                    Color.TRANSPARENT,
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.53f, 0.61f, 0.69f, 0.78f, 0.86f, 1f)
            )
        } else {
            circleGlintPaint.shader = null
        }

        if (spec.chromaticRim && spec.chromaticIntensity > 0.01f) {
            val scale = spec.chromaticIntensity * if (jewel) 0.45f else 1f
            val cyan = LiquidGlassPalette.withAlphaScale(LiquidGlassPalette.CHROMA_CYAN, scale)
            val violet = LiquidGlassPalette.withAlphaScale(LiquidGlassPalette.CHROMA_VIOLET, scale)
            val magenta = LiquidGlassPalette.withAlphaScale(LiquidGlassPalette.CHROMA_MAGENTA, scale)
            val warm = LiquidGlassPalette.withAlphaScale(LiquidGlassPalette.CHROMA_WARM, scale)
            chromaticRimPaint.strokeWidth = dp(1.2f).coerceAtLeast(1f)
            // Keep most of the edge optically colorless; illuminate only subtle opposite corner arcs.
            chromaticRimPaint.shader = SweepGradient(
                w * 0.5f,
                h * 0.5f,
                intArrayOf(
                    Color.TRANSPARENT,
                    cyan,
                    violet,
                    magenta,
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    cyan,
                    violet,
                    magenta,
                    Color.TRANSPARENT,
                    warm,
                    Color.TRANSPARENT
                ),
                floatArrayOf(
                    0.00f,
                    0.06f,
                    0.12f,
                    0.18f,
                    0.26f,
                    0.51f,
                    0.57f,
                    0.63f,
                    0.69f,
                    0.77f,
                    0.83f,
                    1.00f
                )
            )
        } else {
            chromaticRimPaint.shader = null
        }
    }

    override fun draw(canvas: Canvas) {
        if (cachedWidth <= 1 || cachedHeight <= 1) return
        val enabledScale = if (isEnabledState) 1f else 0.54f
        val effectiveAlpha = (drawableAlpha * enabledScale).toInt().coerceIn(0, 255)
        if (effectiveAlpha == 0) return

        val needsAlphaLayer = effectiveAlpha < 255
        val saveCount = if (needsAlphaLayer) {
            canvas.saveLayerAlpha(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.right.toFloat(),
                bounds.bottom.toFloat(),
                effectiveAlpha
            )
        } else {
            canvas.save()
        }
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())

        // 1. Translucent optical glass body.
        canvas.drawRoundRect(outerRect, resolvedRadius, resolvedRadius, baseFillPaint)

        // 2. Soft internal spherical catchlight on clear lenses.
        if (convexPaint.shader != null) {
            canvas.drawRoundRect(outerRect, resolvedRadius, resolvedRadius, convexPaint)
        }

        // 3. Vibrant inset jewel fill sitting slightly inside the refractive glass rim.
        if (jewelFillPaint.shader != null) {
            canvas.drawRoundRect(jewelRect, jewelRadius, jewelRadius, jewelFillPaint)
            val jewelClip = canvas.save()
            canvas.clipPath(jewelPath)
            canvas.drawRect(jewelRect.left, jewelRect.top, jewelRect.right, jewelRect.top + jewelRect.height() * 0.50f, jewelSheenPaint)
            canvas.restoreToCount(jewelClip)
            val jewelStrokeInset = jewelRimPaint.strokeWidth * 0.5f
            canvas.drawRoundRect(
                jewelRect.left + jewelStrokeInset,
                jewelRect.top + jewelStrokeInset,
                jewelRect.right - jewelStrokeInset,
                jewelRect.bottom - jewelStrokeInset,
                (jewelRadius - jewelStrokeInset).coerceAtLeast(0f),
                (jewelRadius - jewelStrokeInset).coerceAtLeast(0f),
                jewelRimPaint
            )
        }

        // 4. Clipped upper curved meniscus reflection & bottom bounce edge.
        val clipSave = canvas.save()
        canvas.clipPath(outerPath)
        canvas.drawRect(sheenRect, sheenPaint)
        canvas.drawRect(bottomBevelRect, bottomBevelPaint)
        canvas.restoreToCount(clipSave)

        // 5. Internal refractive jewel tint bleed along upper/lower rim arcs.
        if (rimBleedPaint.shader != null) {
            val bleedRadius = (resolvedRadius - dp(0.85f)).coerceAtLeast(0f)
            canvas.drawRoundRect(bleedRect, bleedRadius, bleedRadius, rimBleedPaint)
        }

        // 6. Bright specular optical border rim.
        val rimRadius = (resolvedRadius - (outerRect.width() - rimRect.width()) * 0.5f).coerceAtLeast(0f)
        canvas.drawRoundRect(rimRect, rimRadius, rimRadius, specularRimPaint)

        // 7. Crisp top-left glass reflection glint on circular controls.
        if (circleGlintPaint.shader != null) {
            canvas.drawArc(arcRect, 194f, 108f, false, circleGlintPaint)
        }

        // 8. Tasteful chromatic prism corner edge accents.
        if (chromaticRimPaint.shader != null) {
            canvas.drawRoundRect(rimRect, rimRadius, rimRadius, chromaticRimPaint)
        }

        // 9. Hairline dark-cool outer contour for legibility over pure white backgrounds.
        val hairlineRadius = (resolvedRadius - outerHairlinePaint.strokeWidth * 0.5f).coerceAtLeast(0f)
        canvas.drawRoundRect(hairlineRect, hairlineRadius, hairlineRadius, outerHairlinePaint)

        canvas.restoreToCount(saveCount)
    }

    override fun setAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(0, 255)
        if (drawableAlpha == clamped) return
        drawableAlpha = clamped
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        baseFillPaint.colorFilter = colorFilter
        jewelFillPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
