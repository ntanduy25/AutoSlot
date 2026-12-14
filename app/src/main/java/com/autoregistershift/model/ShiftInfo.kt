package com.autoregistershift.model

import com.autoregistershift.util.ShiftTextNormalizer
import com.autoregistershift.util.TimeRegex

data class ShiftInfo(
    val date: String,
    val startTime: String,
    val endTime: String,
    val area: String = "",
    val content: String
) {
    /** Canonical zero-padded range with end-of-day 00:00 normalized to 24:00 when start > 00:00. */
    val canonicalRange: Pair<String, String>?
        get() = TimeRegex.normalizeRange(startTime, endTime)

    /** Canonical "HH:mm-HH:mm" key when parseable, falling back to raw start/end. */
    val canonicalRangeId: String
        get() = canonicalRange?.let { (start, end) -> "$start-$end" } ?: "$startTime-$endTime"

    /** Matching canonical two-hour [TargetShift], or null when outside the 9 defined slots. */
    val targetShift: TargetShift?
        get() = TargetShift.fromRange(startTime, endTime)

    /**
     * Khóa nhận diện phải ổn định qua mỗi lần làm mới. Nội dung như "còn 3 chỗ"
     * hay "còn 1 chỗ" thay đổi liên tục, nếu đưa nguyên văn vào khóa thì ca sẽ
     * bị coi là mới ở mọi vòng quét và có thể bị bỏ sót hoặc click lặp.
     */
    val identifier: String
        get() {
            val (normalizedStart, normalizedEnd) = canonicalRange ?: (startTime to endTime)
            return listOf(
                date,
                normalizedStart,
                normalizedEnd,
                area.ifBlank {
                    ShiftTextNormalizer.areaKey(
                        content,
                        listOf(startTime, endTime, normalizedStart, normalizedEnd)
                    )
                }
            ).joinToString("|")
        }
}

enum class ShiftAttemptStatus {
    ATTEMPTED, SUCCESS, FULL, ERROR, SKIPPED
}

data class ShiftHistoryEntry(
    val identifier: String,
    val status: ShiftAttemptStatus,
    val timestampMs: Long
)
