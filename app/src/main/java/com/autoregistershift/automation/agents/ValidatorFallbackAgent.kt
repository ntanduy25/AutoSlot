package com.autoregistershift.automation.agents

import android.view.accessibility.AccessibilityNodeInfo
import com.autoregistershift.automation.NodeFinder
import com.autoregistershift.automation.RegistrationResult
import com.autoregistershift.automation.RegistrationResultDetector
import com.autoregistershift.model.AppSettings

/** Validation is separate from selecting/clicking a shift and never dispatches an action itself. */
class ValidatorFallbackAgent(nodeFinder: NodeFinder = NodeFinder()) {
    private val detector = RegistrationResultDetector(nodeFinder)
    fun detect(root: AccessibilityNodeInfo?, settings: AppSettings, text: String = "") =
        detector.detect(root, settings, text)
    fun detectRecent(root: AccessibilityNodeInfo?, settings: AppSettings, texts: List<String>) =
        detector.detectRecent(root, settings, texts)
    fun detectText(text: String, settings: AppSettings): RegistrationResult = detector.detectText(text, settings)

    fun recordResult(session: BookingSession, result: RegistrationResult, latencyMs: Long) {
        session.publish(AgentRole.VALIDATOR_FALLBACK, BookingPhase.POLLING, "Kết quả: $result") {
            it.copy(confirmedBookings = it.confirmedBookings + if (result == RegistrationResult.SUCCESS) 1 else 0,
                lastBookingLatencyMs = latencyMs.coerceAtLeast(0))
        }
    }
}
