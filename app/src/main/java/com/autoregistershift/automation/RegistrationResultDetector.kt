package com.autoregistershift.automation

import android.view.accessibility.AccessibilityNodeInfo
import com.autoregistershift.model.AppSettings

enum class RegistrationResult { SUCCESS, FULL, NETWORK_ERROR, UNKNOWN }

class RegistrationResultDetector(private val nodeFinder: NodeFinder = NodeFinder()) {
    fun detect(
        root: AccessibilityNodeInfo?,
        settings: AppSettings,
        transientEventText: String = ""
    ): RegistrationResult {
        // A current toast/dialog is stronger evidence than old status labels
        // still visible behind it on the screen.
        val eventResult = detectText(transientEventText, settings)
        if (eventResult != RegistrationResult.UNKNOWN) return eventResult
        val text = nodeFinder.visibleNodes(root).joinToString("\n") { nodeFinder.nodeText(it) }
        return detectText(text, settings)
    }

    fun detectRecent(
        root: AccessibilityNodeInfo?,
        settings: AppSettings,
        transientEventTexts: List<String>
    ): RegistrationResult {
        val eventResult = RegistrationEventPolicy.latestResult(transientEventTexts, settings)
        return if (eventResult != RegistrationResult.UNKNOWN) eventResult else detect(root, settings)
    }

    fun detectText(text: String, settings: AppSettings): RegistrationResult =
        RegistrationTextPolicy.detect(text, settings)
}
