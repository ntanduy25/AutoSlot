package com.autoregistershift.service.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.os.Build
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.RequiresApi
import java.util.function.Consumer

internal enum class LiquidGlassTint {
    CLEAR,
    WELL,
    EMERALD,
    BLUE,
    AMBER,
    ROSE
}

internal object LiquidGlassPalette {
    // Ultra-clear optical white washes (~9%–24% alpha) so underlying Grab content stays visible.
    const val GLASS_TOP_LEFT = 0x3DFFFFFF
    const val GLASS_MID = 0x17FFFFFF
    const val GLASS_BOTTOM_RIGHT = 0x2BFFFFFF

    const val GLASS_PRESSED_TOP_LEFT = 0x57FFFFFF
    const val GLASS_PRESSED_MID = 0x29FFFFFF
    const val GLASS_PRESSED_BOTTOM_RIGHT = 0x40FFFFFF

    const val SHEET_TOP_LEFT = 0x78FFFFFF
    const val SHEET_MID = 0x5CFFFFFF
    const val SHEET_BOTTOM_RIGHT = 0x6EFFFFFF

    const val WELL_TOP_LEFT = 0x29FFFFFF
    const val WELL_MID = 0x11FFFFFF
    const val WELL_BOTTOM_RIGHT = 0x1FFFFFFF

    const val WELL_PRESSED_TOP_LEFT = 0x42FFFFFF
    const val WELL_PRESSED_MID = 0x21FFFFFF
    const val WELL_PRESSED_BOTTOM_RIGHT = 0x33FFFFFF

    // Outer glass flange wrapping jewel-tinted inset pills.
    const val FLANGE_TOP_LEFT = 0x4DFFFFFF
    const val FLANGE_MID = 0x1CFFFFFF
    const val FLANGE_BOTTOM_RIGHT = 0x33FFFFFF

    // Specular edge & meniscus reflections.
    const val RIM_BRIGHT = 0xF2FFFFFF.toInt()
    const val RIM_SOFT = 0x7AFFFFFF
    const val RIM_FAINT = 0x2BFFFFFF
    const val RIM_MID_RETURN = 0x61FFFFFF
    const val RIM_COUNTER = 0xCCFFFFFF.toInt()
    const val OUTER_HAIRLINE = 0x1D0F172A

    const val SHEEN_TOP_CLEAR = 0x6BFFFFFF
    const val SHEEN_TOP_WELL = 0x47FFFFFF
    const val SHEEN_TOP_JEWEL = 0x52FFFFFF
    const val SHEEN_MID = 0x14FFFFFF

    const val BOTTOM_BEVEL_SHADOW = 0x100F172A
    const val BOTTOM_BEVEL_GLINT = 0x3BFFFFFF

    const val CONVEX_GLOW_CENTER = 0x40FFFFFF
    const val CONVEX_GLOW_MID = 0x0FFFFFFF

    // Restrained optical dispersion accents along curved corners (cyan -> violet -> magenta).
    const val CHROMA_CYAN = 0x660EA5E9
    const val CHROMA_VIOLET = 0x557C3AED
    const val CHROMA_MAGENTA = 0x66EC4899
    const val CHROMA_WARM = 0x2BF59E0B

    // Inset translucent jewel tints nestled inside the refractive clear glass rim.
    const val EMERALD_TOP = 0xF006632D.toInt()
    const val EMERALD_BOTTOM = 0xF0045023.toInt()
    const val EMERALD_RIM_BLEED = 0x7834C759

    const val BLUE_TOP = 0xF01D4ED8.toInt()
    const val BLUE_BOTTOM = 0xF01E40AF.toInt()
    const val BLUE_RIM_BLEED = 0x6B2563EB

    const val AMBER_TOP = 0xF078350F.toInt()
    const val AMBER_BOTTOM = 0xF0652B0C.toInt()
    const val AMBER_RIM_BLEED = 0x6BF59E0B

    const val ROSE_TOP = 0xF0B91C1C.toInt()
    const val ROSE_BOTTOM = 0xF0991B1B.toInt()
    const val ROSE_RIM_BLEED = 0x70EF4444

    // Status indicator jewel cores.
    const val STATUS_IDLE = 0xB864748B.toInt()
    const val STATUS_RUNNING = 0xEB22C55E.toInt()
    const val STATUS_NAVIGATING = 0xEB2563EB.toInt()
    const val STATUS_SCHEDULED = 0xEB7C3AED.toInt()
    const val STATUS_PAUSED = 0xEBF59E0B.toInt()
    const val STATUS_ERROR = 0xEBEF4444.toInt()

    // High-contrast ink tokens paired with subtle halo shadows for mixed light/dark backdrops.
    const val INK_PRIMARY = 0xFF0F172A.toInt()
    const val INK_SECONDARY = 0xFF253247.toInt()
    const val INK_MUTED = 0xFF475569.toInt()
    const val INK_DISABLED = 0x66334155
    const val INK_HALO_LIGHT = 0xBDFFFFFF.toInt()

    const val INK_ON_JEWEL = 0xFCFFFFFF.toInt()
    const val INK_HALO_DARK = 0x520F172A

    const val HANDLE_PILL = 0x5C0F172A
    const val DIVIDER = 0x1A0F172A
    const val SHADOW_AMBIENT = 0x3B0F172A
    const val SHADOW_SPOT = 0x4D0F172A

    fun withAlphaScale(color: Int, scale: Float): Int {
        val clamped = scale.coerceIn(0f, 1f)
        val alpha = (Color.alpha(color) * clamped).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }
}

internal fun TextView.applyGlassInk(
    color: Int = LiquidGlassPalette.INK_PRIMARY,
    onJewel: Boolean = false
) {
    val density = resources.displayMetrics.density
    setTextColor(color)
    if (onJewel) {
        setShadowLayer(0.35f * density, 0f, 0f, LiquidGlassPalette.INK_HALO_DARK)
    } else {
        setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
    }
}

internal fun View.applyGlassElevation(
    elevationDp: Float,
    cornerRadiusPx: Float,
    shadowAlpha: Float = 0.28f
) {
    elevation = elevationDp * resources.displayMetrics.density
    outlineProvider = LiquidGlassOutlineProvider(cornerRadiusPx, shadowAlpha)
    clipToOutline = true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        outlineAmbientShadowColor = LiquidGlassPalette.SHADOW_AMBIENT
        outlineSpotShadowColor = LiquidGlassPalette.SHADOW_SPOT
    }
}

internal class LiquidGlassOutlineProvider(
    private val cornerRadiusPx: Float,
    private val shadowAlpha: Float
) : ViewOutlineProvider() {
    override fun getOutline(view: View, outline: Outline) {
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0) {
            outline.setEmpty()
            return
        }
        val radius = if (cornerRadiusPx <= 0f) {
            minOf(width, height) / 2f
        } else {
            cornerRadiusPx.coerceAtMost(minOf(width, height) / 2f)
        }
        outline.setRoundRect(0, 0, width, height, radius)
        outline.alpha = shadowAlpha.coerceIn(0f, 1f)
    }
}

/**
 * Applies ultra-light cross-window blur strictly on API 31+ when the system enables it.
 *
 * `WindowManager.LayoutParams.blurBehindRadius` blurs the layer behind the whole window,
 * so blur is applied only when the floating sheet is expanded (radius 5 px, no dim scrim)
 * and disabled while collapsed so the live Grab schedule screen stays tack-sharp.
 * On API 26–30 or when cross-window blur is disabled (e.g. battery saver), the custom
 * [LiquidGlassDrawable] renders standalone crisp optical glass with a hairline rim.
 */
internal class LiquidGlassBlurController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onBlurAvailabilityChanged: () -> Unit
) {
    private var api31Listener: Any? = null

    fun register() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            registerApi31()
        }
    }

    fun unregister() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            unregisterApi31()
        }
    }

    fun applyTo(params: WindowManager.LayoutParams, expanded: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            applyApi31(params, expanded)
        } else {
            clearLegacyFlags(params)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerApi31() {
        if (api31Listener != null) return
        val listener = Consumer<Boolean> { onBlurAvailabilityChanged() }
        api31Listener = listener
        runCatching {
            windowManager.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun unregisterApi31() {
        @Suppress("UNCHECKED_CAST")
        val listener = api31Listener as? Consumer<Boolean> ?: return
        api31Listener = null
        runCatching {
            windowManager.removeCrossWindowBlurEnabledListener(listener)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun applyApi31(params: WindowManager.LayoutParams, expanded: Boolean) {
        val blurEnabled = expanded && runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)
        if (blurEnabled) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            params.blurBehindRadius = EXPANDED_BLUR_RADIUS_PX
        } else {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
            params.blurBehindRadius = 0
        }
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
    }

    @Suppress("DEPRECATION")
    private fun clearLegacyFlags(params: WindowManager.LayoutParams) {
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
    }

    companion object {
        private const val EXPANDED_BLUR_RADIUS_PX = 18
    }
}
