package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings

interface UiNodeSnapshot {
    val text: String
    val clickable: Boolean
    val loading: Boolean
    val children: List<UiNodeSnapshot>
}

data class ScreenAnalysis(
    val noSlots: Boolean,
    val slotRanges: List<Pair<String, String>>,
    val hasRegisterButton: Boolean,
    val success: Boolean,
    val full: Boolean,
    val networkError: Boolean,
    val refreshRateLimited: Boolean,
    val loading: Boolean,
    val loadError: Boolean = false
)

class ScreenAnalyzer {
    fun analyze(root: UiNodeSnapshot, settings: AppSettings): ScreenAnalysis {
        val nodes = flatten(root)
        val visibleTexts = nodes.map { it.text }.filter(String::isNotBlank)
        val allText = visibleTexts.joinToString(" ")
        val clickableLabels = nodes.filter { it.clickable }
            .flatMap { listOf(it.text) + it.children.map(UiNodeSnapshot::text) }
            .filter(String::isNotBlank)
            .distinct()
        val slots = nodes.filter { it.clickable }.mapNotNull { node ->
            SlotRangePolicy.singleRange(subtreeText(node))
        }.distinct()
        val result = RegistrationTextPolicy.detect(allText, settings)
        val loading = nodes.any { it.loading } ||
            RegistrationTextPolicy.containsAny(allText, settings.loadingTexts)
        val prohibited = RegistrationTextPolicy.containsAny(allText, settings.prohibitedTexts)
        val loadAssessment = LoadErrorPolicy.assess(
            visibleTexts = visibleTexts,
            clickableActionLabels = clickableLabels,
            configuredErrorMarkers = settings.networkErrorTexts,
            configuredNoSlotMarkers = settings.noSlotTexts,
            configuredRateLimitMarkers = settings.refreshRateLimitTexts,
            hasVisibleSlots = slots.isNotEmpty(),
            loading = loading,
            isProhibited = prohibited
        )
        return ScreenAnalysis(
            noSlots = RegistrationTextPolicy.containsAny(allText, settings.noSlotTexts),
            slotRanges = slots,
            hasRegisterButton = nodes.any {
                RegistrationTextPolicy.isRegisterAction(it.text, settings.registerButtonTexts)
            },
            success = result == RegistrationResult.SUCCESS,
            full = result == RegistrationResult.FULL,
            networkError = result == RegistrationResult.NETWORK_ERROR,
            refreshRateLimited =
                RegistrationTextPolicy.containsAny(allText, settings.refreshRateLimitTexts),
            loading = loading,
            loadError = loadAssessment.isLoadError
        )
    }

    private fun flatten(root: UiNodeSnapshot): List<UiNodeSnapshot> {
        val result = mutableListOf<UiNodeSnapshot>()
        val queue = ArrayDeque<UiNodeSnapshot>()
        queue += root
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            result += node
            node.children.forEach(queue::addLast)
        }
        return result
    }

    private fun subtreeText(root: UiNodeSnapshot): String =
        flatten(root).joinToString(" ") { it.text }
}
