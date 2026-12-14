package com.autoregistershift.automation

/**
 * Biến thiên nhỏ, có giới hạn cho nhịp và thao tác để chuỗi hành vi không trùng
 * khớp tuyệt đối giữa các vòng quét. Mọi biến thiên chỉ rút ngắn thời gian đã
 * chọn hoặc nằm trong vùng cho phép, không vượt ngân sách quét của người dùng.
 *
 * Tool không vượt CAPTCHA/OTP, không đổi dấu vết thiết bị và không làm giả
 * hành vi người dùng ở cấp hệ thống.
 */
object AntiDetectionPolicy {
    const val DEFAULT_JITTER_PERCENT = 12
    private const val DURATION_SPREAD = .12
    private const val MAX_OFFSET_RATIO = .012f
    private const val MAX_CURVE_RATIO = .05f
    private const val MIN_BACKOFF_MS = 4_000L
    private const val MAX_BACKOFF_MS = 20_000L

    fun offsetPx(maxPx: Float, sample: Double): Float {
        if (maxPx <= 0f) return 0f
        val normalized = (sample.coerceIn(0.0, 1.0) * 2 - 1).toFloat()
        return normalized * maxPx
    }

    fun swipeOffsetPx(screenWidthPx: Int, sample: Double): Float =
        offsetPx(screenWidthPx * MAX_OFFSET_RATIO, sample)

    fun swipeCurvePx(screenWidthPx: Int, sample: Double): Float =
        offsetPx(screenWidthPx * MAX_CURVE_RATIO, sample)

    fun tapOffsetPx(maxPx: Float, sample: Double): Float = offsetPx(maxPx, sample)

    /** Chỉ rút ngắn thời lượng gesture, không bao giờ dài hơn ngân sách. */
    fun durationMs(baseMs: Long, sample: Double): Long {
        val spread = (baseMs * DURATION_SPREAD).toLong()
        val reduction = (spread * sample.coerceIn(0.0, 1.0)).toLong()
        return (baseMs - reduction).coerceAtLeast(1)
    }

    /** Nghỉ dài hơn nhịp thường khi ứng dụng mục tiêu báo thao tác quá nhanh. */
    fun backoffMs(intervalMs: Long): Long =
        (intervalMs * 8).coerceIn(MIN_BACKOFF_MS, MAX_BACKOFF_MS)
}
