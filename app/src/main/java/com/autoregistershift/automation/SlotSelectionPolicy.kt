package com.autoregistershift.automation

enum class SlotSelection {
    ACCESSIBILITY_NODE,
    SEMANTIC_COORDINATE_FALLBACK,
    WAIT_FOR_NEXT_REFRESH
}

object SlotSelectionPolicy {
    /** A selected semantic shift must never fall back to a different card's coordinates. */
    fun coordinateFallbackIds(hasDetectedSlot: Boolean): List<String> =
        if (hasDetectedSlot) emptyList() else listOf("first_slot", "slot_fallback")

    fun choose(
        hasDetectedSlot: Boolean,
        hasTimeRangeSignal: Boolean,
        fallbackEnabled: Boolean
    ): SlotSelection = when {
        hasDetectedSlot -> SlotSelection.ACCESSIBILITY_NODE
        hasTimeRangeSignal && fallbackEnabled -> SlotSelection.SEMANTIC_COORDINATE_FALLBACK
        else -> SlotSelection.WAIT_FOR_NEXT_REFRESH
    }
}
