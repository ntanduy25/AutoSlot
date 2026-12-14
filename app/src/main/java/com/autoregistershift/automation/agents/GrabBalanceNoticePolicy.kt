package com.autoregistershift.automation.agents

/** Only the informational credit-wallet notice shown by Grab may be acknowledged automatically. */
object GrabBalanceNoticePolicy {
    private val dismissLabels = setOf("ok", "đã hiểu", "đóng", "close", "dismiss")
    private val prohibited = listOf("captcha", "mã otp", "nhập otp", "verification code", "xác minh danh tính")

    fun isDismissAction(label: String?): Boolean = label?.let(NavigationLabelPolicy::normalize) in dismissLabels

    fun matches(targetPackage: String, actualPackage: String?, labels: Collection<String>): Boolean {
        if (targetPackage.isBlank() || actualPackage != targetPackage) return false
        val text = NavigationLabelPolicy.normalize(labels.joinToString(" "))
        if (prohibited.any(text::contains)) return false
        val english = text.contains("your current balance of") &&
            text.contains("is insufficient for one of your registered service types") &&
            text.contains("please top up your credit wallet") && text.contains("minimum balance")
        val vietnamese = (text.contains("số dư hiện tại") || text.contains("số dư trong ví")) &&
            text.contains("không đủ") && text.contains("ví tín dụng") &&
            (text.contains("số dư tối thiểu") || text.contains("nạp thêm"))
        return english || vietnamese
    }
}
