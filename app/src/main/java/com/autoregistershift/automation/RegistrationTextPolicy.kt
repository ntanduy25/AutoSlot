package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings

/** Shared text interpretation for accessibility nodes, transient messages and tests. */
object RegistrationTextPolicy {
    private val whitespace = Regex("""\s+""")

    // Older settings included these generic failures as FULL. They do not prove
    // that capacity is exhausted and must not permanently suppress a shift.
    private val ambiguousFullMarkers = setOf(
        "không thể đăng ký", "đăng ký không thành công", "đăng ký thất bại",
        "đã được đăng ký", "đã được nhận"
    )

    private val builtInFullMarkers = listOf(
        "hết chỗ",
        "đã đầy",
        "đã đủ",
        "đã có người",
        "đã có người nhận",
        "được người khác nhận",
        "đã bị người khác nhận",
        "không còn khả dụng",
        "ca không còn",
        "đã bị lấy",
        "rất tiếc",
        "đã đóng",
        "no longer available",
        "sold out",
        "unavailable",
        "taken",
        "full"
    )

    private val shortWordMarkers = setOf("full", "taken")

    private val negatedRegistration = Regex(
        """(?:không(?:\s+thể)?|chưa|chẳng|hủy|huỷ)\s+(?:[\p{L}]+\s+){0,6}đăng\s+ký|đăng\s+ký\s+(?:không|chưa|chẳng)\s+thành\s+công"""
    )

    private val negativePrefix = Regex(
        """(?<![\p{L}\p{N}])(?:không(?:\s+thể)?|chưa|chẳng|hủy|huỷ)\s+(?:[\p{L}]+\s+){0,6}$"""
    )

    // A failed registration can be caused by a positive capacity fact:
    // "không thể đăng ký ... do đã đủ người". The negation belongs to the
    // failed action, unless the causal relationship itself is negated.
    private val causalBoundary = Regex(
        """(?<![\p{L}\p{N}])(?:do|vì|bởi)(?![\p{L}\p{N}])\s+"""
    )
    private val negatedCausePrefix = Regex(
        """(?<![\p{L}\p{N}])(?:không|chưa|chẳng)\s+(?:phải\s+)?(?:do|vì|bởi(?:\s+vì)?)\s+(?:[\p{L}]+\s+){0,6}$"""
    )

    private val conditionalPrefix = Regex(
        """(?<![\p{L}\p{N}])(?:nếu|khi|trường\s+hợp|giả\s+sử)\s+(?:[\p{L}]+\s+){0,12}$"""
    )

    fun containsAny(text: String, candidates: List<String>): Boolean {
        val normalized = normalize(text)
        return candidates.any { marker ->
            val needle = normalize(marker)
            needle.isNotEmpty() && containsMarker(normalized, needle)
        }
    }

    /** Require the configured action label, rather than a status containing it. */
    fun isRegisterAction(text: String, candidates: List<String>): Boolean {
        val normalized = normalize(text)
        if (normalized.isEmpty() || negatedRegistration.containsMatchIn(normalized) || blocksRegistrationAction(normalized)) return false
        return candidates.any { normalize(it).takeIf(String::isNotEmpty) == normalized }
    }

    /** A registered/cancel label makes a blind register coordinate ambiguous. */
    fun blocksRegistrationAction(text: String): Boolean = containsAny(
        text,
        listOf("đã đăng ký", "đã được đăng ký", "hủy đăng ký", "huỷ đăng ký")
    )

    fun detect(text: String, settings: AppSettings): RegistrationResult {
        val normalized = normalize(text)
        val configuredFullMarkers = settings.fullTexts
            .map(::normalize)
            .filter { it.isNotEmpty() && it !in ambiguousFullMarkers }
        val allFullMarkers = if (configuredFullMarkers.isEmpty()) {
            emptyList()
        } else {
            (configuredFullMarkers + builtInFullMarkers).distinct()
        }
        val successMarkers = settings.successTexts.filter { normalize(it) != "đã đăng ký" }
        return when {
            allFullMarkers.any { hasPositiveOccurrence(normalized, it) } -> RegistrationResult.FULL
            containsAny(normalized, settings.networkErrorTexts) -> RegistrationResult.NETWORK_ERROR
            successMarkers.any { hasPositiveOccurrence(normalized, normalize(it)) } -> RegistrationResult.SUCCESS
            else -> RegistrationResult.UNKNOWN
        }
    }

    private fun hasPositiveOccurrence(text: String, marker: String): Boolean {
        if (marker.isEmpty()) return false
        var index = findMarkerIndex(text, marker, 0)
        while (index >= 0) {
            val prefix = text.substring(0, index)
            val clauseStart = causalBoundary.findAll(prefix).lastOrNull()?.range?.last?.plus(1) ?: 0
            val clausePrefix = prefix.substring(clauseStart)
            if (!negativePrefix.containsMatchIn(clausePrefix) &&
                !negatedCausePrefix.containsMatchIn(prefix) &&
                !conditionalPrefix.containsMatchIn(prefix)
            ) return true
            index = findMarkerIndex(text, marker, index + 1)
        }
        return false
    }

    private fun containsMarker(text: String, marker: String): Boolean =
        findMarkerIndex(text, marker, 0) >= 0

    private fun findMarkerIndex(text: String, marker: String, startIndex: Int): Int {
        if (marker !in shortWordMarkers) return text.indexOf(marker, startIndex)
        var idx = text.indexOf(marker, startIndex)
        while (idx >= 0) {
            val leftOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
            val rightIdx = idx + marker.length
            val rightOk = rightIdx >= text.length || !text[rightIdx].isLetterOrDigit()
            if (leftOk && rightOk) return idx
            idx = text.indexOf(marker, idx + 1)
        }
        return -1
    }

    internal fun normalize(text: String): String = whitespace.replace(text, " ").trim().lowercase()
}
