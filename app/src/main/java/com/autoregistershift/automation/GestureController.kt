package com.autoregistershift.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityNodeInfo
import com.autoregistershift.service.AutoRegisterAccessibilityService
import com.autoregistershift.service.FloatingOverlayService
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class GestureController(
    private val service: AutoRegisterAccessibilityService,
    private val actionAllowed: () -> Boolean
) {
    suspend fun clickNode(node: AccessibilityNodeInfo, onDispatch: () -> Unit = {}): Boolean =
        service.withGestureLock(actionAllowed) {
            val target = NodeFinder().clickable(node) ?: return@withGestureLock false
            if (!target.refresh() || !target.isVisibleToUser || !target.isEnabled || !actionAllowed()) {
                return@withGestureLock false
            }
            onDispatch()
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

    suspend fun click(x: Float, y: Float, durationMs: Long = DEFAULT_TAP_DURATION_MS): Boolean =
        clickPrepared(durationMs) { PreparedTap(x, y) }

    internal data class PreparedTap(
        val x: Float,
        val y: Float,
        val button: AccessibilityNodeInfo? = null,
        val allowTouch: Boolean = true
    )

    internal suspend fun clickPrepared(
        durationMs: Long = DEFAULT_TAP_DURATION_MS,
        onDispatch: (direct: Boolean) -> Unit = {},
        touchAllowed: () -> Boolean = { true },
        prepare: () -> PreparedTap?
    ): Boolean =
        service.withGestureLock(actionAllowed) {
            val (x, y, button, allowTouch) = prepare() ?: return@withGestureLock false
            if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return@withGestureLock false
            if (!actionAllowed()) return@withGestureLock false
            if (button != null) {
                onDispatch(true)
                if (button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@withGestureLock true
            }
            // Only injected touches can hit the overlay. A direct node action addresses the
            // verified app control even when the overlay thread is busy rendering.
            if (!allowTouch || FloatingOverlayService.isPointCovered(x, y) || !touchAllowed()) {
                return@withGestureLock false
            }
            val path = Path().apply { moveTo(x, y) }
            dispatch(path, 0, durationMs.coerceIn(15L, 120L)) { onDispatch(false) }
        }

    companion object {
        const val DEFAULT_TAP_DURATION_MS = 30L
    }

    /**
     * `curvePx` cho phép thêm độ cong nhỏ quanh đường vuốt thẳng. Giá trị 0
     * giữ nguyên hành vi cũ; engine chỉ truyền giá trị khác 0 khi bật chế độ
     * biến thiên thao tác.
     */
    suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
        curvePx: Float = 0f
    ): Boolean = service.withGestureLock(actionAllowed) {
        if (FloatingOverlayService.isPointCovered(startX, startY)) return@withGestureLock false
        val path = Path().apply {
            moveTo(startX, startY)
            if (kotlin.math.abs(curvePx) > .5f) {
                quadTo((startX + endX) / 2 + curvePx, (startY + endY) / 2, endX, endY)
            } else {
                lineTo(endX, endY)
            }
        }
        dispatch(path, 0, durationMs.coerceIn(60, 2_000))
    }

    suspend fun back(): Boolean = service.withGestureLock(actionAllowed) {
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    private suspend fun dispatch(
        path: Path,
        delayMs: Long,
        durationMs: Long,
        onDispatch: () -> Unit = {}
    ): Boolean =
        suspendCancellableCoroutine { continuation ->
            if (!continuation.isActive) return@suspendCancellableCoroutine
            if (!actionAllowed()) {
                continuation.resume(false)
                return@suspendCancellableCoroutine
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, delayMs, durationMs))
                .build()
            onDispatch()
            val accepted = service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                },
                null
            )
            if (!accepted && continuation.isActive) continuation.resume(false)
        }
}
