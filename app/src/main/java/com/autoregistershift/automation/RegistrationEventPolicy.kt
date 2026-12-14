package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings

/** Events are oldest first. A later recognized response replaces an earlier one. */
object RegistrationEventPolicy {
    fun latestResult(texts: List<String>, settings: AppSettings): RegistrationResult =
        texts.asReversed().asSequence()
            .map {
                if (settings.effectiveTargetPackage == "com.grabtaxi.driver2" && isGrabBookingConfirmed(it)) {
                    RegistrationResult.SUCCESS
                } else RegistrationTextPolicy.detect(it, settings)
            }
            .firstOrNull { it != RegistrationResult.UNKNOWN }
            ?: RegistrationResult.UNKNOWN

    fun isGrabBookingConfirmed(text: String): Boolean =
        RegistrationTextPolicy.normalize(text) == "đã đăng ký giờ làm"
}
