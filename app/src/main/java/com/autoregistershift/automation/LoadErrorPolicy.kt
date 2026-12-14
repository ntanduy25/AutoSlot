package com.autoregistershift.automation

import java.text.Normalizer
import java.util.Locale

data class LoadErrorAssessment(
    val isLoadError: Boolean,
    val hasStrongErrorText: Boolean,
    val hasRetryButton: Boolean,
    val hasHealthyEmptyText: Boolean,
    val hasRateLimitNotice: Boolean,
    val matchedRetryLabel: String? = null
)

/**
 * Classifies whether a schedule screen snapshot is experiencing a load/network error
 * versus a genuinely healthy empty shift list or a refresh rate-limit advisory.
 *
 * Benign empty-schedule guidance such as "Vui lòng thử lại hoặc chuyển sang ngày khác"
 * contains the substring "vui lòng thử lại" and must never trigger error-recovery reload loops.
 */
object LoadErrorPolicy {
    private val whitespace = Regex("""\s+""")

    private val strongErrorMarkers = listOf(
        // Vietnamese Grab / network / server failures
        "không thể tải",
        "không tải được",
        "tải dữ liệu thất bại",
        "tải danh sách thất bại",
        "tải thất bại",
        "lỗi tải",
        "lỗi mạng",
        "lỗi kết nối",
        "mất kết nối",
        "không có kết nối",
        "không có mạng",
        "không có internet",
        "không thể kết nối",
        "kết nối bị gián đoạn",
        "đường truyền không ổn định",
        "đã xảy ra lỗi",
        "có lỗi xảy ra",
        "lỗi hệ thống",
        "lỗi máy chủ",
        "sự cố kết nối",
        "sự cố mạng",
        "sự cố kỹ thuật",
        "hết thời gian chờ",
        "quá thời gian chờ",
        "hết thời gian kết nối",
        "yêu cầu hết hạn",
        "đang ngoại tuyến",
        "ngoại tuyến",
        // English Grab / network / server failures
        "unable to load",
        "failed to load",
        "couldn't load",
        "could not load",
        "cannot load",
        "loading failed",
        "load error",
        "something went wrong",
        "an error occurred",
        "unexpected error",
        "server error",
        "service unavailable",
        "network error",
        "connection error",
        "connection failed",
        "connection lost",
        "no connection",
        "no internet",
        "cannot connect",
        "unable to connect",
        "request timed out",
        "connection timed out",
        "timed out",
        "timeout",
        "you are offline",
        "you're offline",
        "offline"
    )

    private val softRetryPrompts = listOf(
        "vui lòng thử lại",
        "hãy thử lại",
        "chạm để thử lại",
        "nhấn để thử lại",
        "kéo để thử lại",
        "please try again",
        "tap to retry",
        "pull to refresh",
        "try again later"
    )

    private val benignEmptyAdviceMarkers = listOf(
        "chuyển sang ngày khác",
        "chọn ngày khác",
        "switch to another day",
        "check another day",
        "try another day"
    )

    private val genericConfiguredMarkers = setOf(
        "vui lòng thử lại",
        "thử lại",
        "please try again",
        "try again",
        "tải lại",
        "reload"
    )

    /** Exact normalized clickable button labels safe to press on an error screen. */
    private val explicitRetryButtonLabels = setOf(
        "thử lại",
        "tải lại",
        "thử kết nối lại",
        "kết nối lại",
        "retry",
        "try again",
        "reload"
    )

    /** Secondary reload labels clicked only when explicit error text is also visible. */
    private val secondaryRefreshButtonLabels = setOf(
        "làm mới",
        "refresh"
    )

    fun normalize(text: String): String =
        whitespace.replace(Normalizer.normalize(text, Normalizer.Form.NFC), " ")
            .trim()
            .lowercase(Locale.ROOT)

    /** Returns true for explicit recovery buttons on an error screen; never matches confirmation/cancel actions. */
    fun isRetryAction(label: String, allowGenericRefresh: Boolean = true): Boolean {
        val normalized = normalize(label)
        if (normalized in explicitRetryButtonLabels) return true
        return allowGenericRefresh && normalized in secondaryRefreshButtonLabels
    }

    fun isExplicitRetryAction(label: String): Boolean = isRetryAction(label, allowGenericRefresh = false)

    fun assess(
        visibleTexts: Collection<String>,
        clickableActionLabels: Collection<String>,
        configuredErrorMarkers: Collection<String>,
        configuredNoSlotMarkers: Collection<String>,
        configuredRateLimitMarkers: Collection<String>,
        hasVisibleSlots: Boolean,
        loading: Boolean,
        isProhibited: Boolean
    ): LoadErrorAssessment {
        val normalizedTexts = visibleTexts.map(::normalize).filter(String::isNotEmpty)
        val combinedText = normalizedTexts.joinToString("\n")
        val normalizedNoSlot = configuredNoSlotMarkers.map(::normalize).filter(String::isNotEmpty)
        val normalizedRateLimit = configuredRateLimitMarkers.map(::normalize).filter(String::isNotEmpty)
        val normalizedConfiguredErrors = configuredErrorMarkers.map(::normalize).filter(String::isNotEmpty)

        val hasRateLimitNotice = normalizedRateLimit.any { combinedText.contains(it) }
        val hasHealthyEmptyText = normalizedNoSlot.any { marker ->
            marker !in genericConfiguredMarkers && combinedText.contains(marker)
        }

        val explicitRetry = clickableActionLabels.firstOrNull { isExplicitRetryAction(it) }
        val secondaryRefresh = clickableActionLabels.firstOrNull { isRetryAction(it, allowGenericRefresh = true) }

        if (isProhibited || loading || hasRateLimitNotice) {
            return LoadErrorAssessment(
                isLoadError = false,
                hasStrongErrorText = false,
                hasRetryButton = explicitRetry != null,
                hasHealthyEmptyText = hasHealthyEmptyText,
                hasRateLimitNotice = hasRateLimitNotice,
                matchedRetryLabel = null
            )
        }

        val nonBenignTexts = normalizedTexts.filterNot { line ->
            benignEmptyAdviceMarkers.any { line.contains(it) }
        }
        val nonBenignCombined = nonBenignTexts.joinToString("\n")

        val hasBuiltInStrong = strongErrorMarkers.any { nonBenignCombined.contains(it) }
        val hasConfiguredStrong = normalizedConfiguredErrors.any { marker ->
            marker !in genericConfiguredMarkers && nonBenignCombined.contains(marker)
        }
        val hasStrongErrorText = hasBuiltInStrong || hasConfiguredStrong

        val hasSoftRetryPrompt = nonBenignCombined.isNotEmpty() && (
            softRetryPrompts.any { nonBenignCombined.contains(it) } ||
                normalizedConfiguredErrors.any { marker ->
                    marker in genericConfiguredMarkers && nonBenignCombined.contains(marker)
                }
            )

        val isLoadError = when {
            hasStrongErrorText -> true
            !hasVisibleSlots && explicitRetry != null && (!hasHealthyEmptyText || hasSoftRetryPrompt) -> true
            !hasVisibleSlots && !hasHealthyEmptyText && hasSoftRetryPrompt -> true
            else -> false
        }

        val matchedRetryLabel = if (isLoadError) {
            explicitRetry ?: if (hasStrongErrorText) secondaryRefresh else null
        } else {
            null
        }

        return LoadErrorAssessment(
            isLoadError = isLoadError,
            hasStrongErrorText = hasStrongErrorText,
            hasRetryButton = explicitRetry != null,
            hasHealthyEmptyText = hasHealthyEmptyText,
            hasRateLimitNotice = false,
            matchedRetryLabel = matchedRetryLabel
        )
    }
}
