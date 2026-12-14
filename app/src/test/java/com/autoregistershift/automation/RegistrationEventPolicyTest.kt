package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class RegistrationEventPolicyTest {
    private val settings = AppSettings()

    @Test fun grabReceiptIsRecognizedOnlyAsAnExplicitTransientResult() {
        val grab = settings.copy(targetPackage = "com.grabtaxi.driver2")
        assertEquals(RegistrationResult.SUCCESS,
            RegistrationEventPolicy.latestResult(listOf("Đang tải…", "Đã đăng ký giờ làm"), grab))
        for (label in listOf("Đã đăng ký", "Chưa đăng ký giờ làm", "Hủy đăng ký giờ làm", "Nếu đã đăng ký giờ làm")) {
            assertEquals(RegistrationResult.UNKNOWN, RegistrationEventPolicy.latestResult(listOf(label), grab))
        }
        assertEquals(RegistrationResult.UNKNOWN, RegistrationTextPolicy.detect("Đã đăng ký giờ làm", grab))
        assertEquals(RegistrationResult.FULL,
            RegistrationEventPolicy.latestResult(listOf("Đã đăng ký giờ làm", "Các khung giờ đã được đặt hết."), grab))
    }

    @Test
    fun successAfterNetworkFailureWinsInsteadOfTriggeringAnotherRetry() {
        assertEquals(
            RegistrationResult.SUCCESS,
            RegistrationEventPolicy.latestResult(
                listOf("Không thể kết nối", "Đăng ký thành công"), settings
            )
        )
    }

    @Test
    fun newerFailureReplacesAnOlderSuccess() {
        assertEquals(
            RegistrationResult.NETWORK_ERROR,
            RegistrationEventPolicy.latestResult(
                listOf("Đăng ký thành công", "Không thể kết nối"), settings
            )
        )
    }

    @Test
    fun unrelatedContentUpdatesDoNotEraseARecognizedResponse() {
        assertEquals(
            RegistrationResult.SUCCESS,
            RegistrationEventPolicy.latestResult(
                listOf("Không thể kết nối", "Đăng ký thành công", "Chi tiết"), settings
            )
        )
    }

    @Test
    fun capacityFailureAfterNetworkFailureIsTerminal() {
        assertEquals(
            RegistrationResult.FULL,
            RegistrationEventPolicy.latestResult(
                listOf("Không thể kết nối", "Ca đã đầy"), settings
            )
        )
    }

    @Test
    fun emptyOrUnrecognizedEventsStayUnknown() {
        assertEquals(RegistrationResult.UNKNOWN, RegistrationEventPolicy.latestResult(emptyList(), settings))
        assertEquals(
            RegistrationResult.UNKNOWN,
            RegistrationEventPolicy.latestResult(listOf("Chi tiết", "Đăng ký"), settings)
        )
    }
}
