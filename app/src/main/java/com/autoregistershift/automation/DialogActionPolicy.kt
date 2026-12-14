package com.autoregistershift.automation

/** Only explicit close/navigation labels are safe while recovering a failed request. */
object DialogActionPolicy {
    private val whitespace = Regex("""\s+""")
    private val dismissLabels = setOf(
        "đã hiểu", "đóng", "quay lại", "chọn ca khác", "chọn khung giờ khác",
        "got it", "dismiss", "close"
    )

    fun isCloseOnlyAction(text: String): Boolean =
        whitespace.replace(text, " ").trim().lowercase() in setOf("đã hiểu", "đóng", "got it", "dismiss", "close")

    fun isDismissAction(text: String): Boolean =
        whitespace.replace(text, " ").trim().lowercase() in dismissLabels
}
