package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings
import org.junit.Assert.*
import org.junit.Test

class ActionSafetyPolicyTest {
    private val settings = AppSettings()

    @Test fun anInlineReloadNoticeDoesNotTreatScheduleNavigationAsClose() {
        assertFalse(DialogActionPolicy.isCloseOnlyAction("Quay lại"))
        assertFalse(DialogActionPolicy.isCloseOnlyAction("Chọn ca khác"))
        assertTrue(DialogActionPolicy.isCloseOnlyAction("Đóng"))
        assertTrue(DialogActionPolicy.isCloseOnlyAction("Đã hiểu"))
    }

    @Test fun cleanupNeverRetriesOrConfirmsAnotherRequest() {
        for (label in listOf(
            "Thử lại", "Xác nhận", "Đồng ý", "OK", "Xác nhận đăng ký", "Đồng ý đăng ký",
            "Hủy đăng ký", "Retry", "Confirm", "Cancel registration"
        )) assertFalse(label, DialogActionPolicy.isDismissAction(label))
    }

    @Test fun dismissLabelsMustMatchEntireControlText() {
        assertTrue(DialogActionPolicy.isDismissAction("  ĐÓNG  "))
        assertTrue(DialogActionPolicy.isDismissAction("Đã\nhiểu"))
        assertTrue(DialogActionPolicy.isDismissAction("Close"))
        for (label in listOf("Booking", "Đóng tài khoản", "Đóng và thử lại", "Close account", "")) {
            assertFalse(label, DialogActionPolicy.isDismissAction(label))
        }
    }

    @Test fun selectedSemanticShiftNeverFallsBackToAnUnrelatedFirstCard() {
        // The first displayed card may already be registered/cooling down while
        // the selected card is the second one. Its identity must stay attached
        // to only its node and bounds when those actions fail.
        assertTrue(SlotSelectionPolicy.coordinateFallbackIds(hasDetectedSlot = true).isEmpty())
        assertEquals(listOf("first_slot", "slot_fallback"),
            SlotSelectionPolicy.coordinateFallbackIds(hasDetectedSlot = false))
    }

    @Test fun negatedCapacityDoesNotPermanentlySuppressAShift() {
        for (text in listOf(
            "Ca chưa hết chỗ", "Không phải ca đã đầy", "Ca không hết chỗ",
            "Khung giờ này chưa bị người khác đăng ký"
        )) assertEquals(text, RegistrationResult.UNKNOWN, RegistrationTextPolicy.detect(text, settings))
    }

    @Test fun instructionalTextIsNotATerminalRegistrationResponse() {
        for (text in listOf(
            "Nếu ca đã đầy, hãy chọn khung giờ khác",
            "Khi đăng ký thành công, bạn sẽ nhận được thông báo",
            "Trường hợp ca đã hết chỗ, chọn ca khác",
            "Giả sử ca đã đầy thì quay lại"
        )) assertEquals(text, RegistrationResult.UNKNOWN, RegistrationTextPolicy.detect(text, settings))
    }

    @Test fun explicitFullResponseStillWinsOverRetryAdvice() {
        for (text in listOf("Không còn chỗ", "Ca đã đầy", "Đăng ký không thành công, ca đã hết chỗ. Vui lòng thử lại")) {
            assertEquals(text, RegistrationResult.FULL, RegistrationTextPolicy.detect(text, settings))
        }
    }

    @Test fun failedActionDoesNotNegateItsExplicitCapacityCause() {
        for (connector in listOf("do", "vì", "bởi", "bởi vì")) {
            val text = "Không thể đăng ký ca này $connector đã đủ người"
            assertEquals(text, RegistrationResult.FULL, RegistrationTextPolicy.detect(text, settings))
        }
    }

    @Test fun negatedAndConditionalCausesStillDoNotProveCapacity() {
        for (text in listOf(
            "Không phải do ca đã đầy", "Không phải vì ca đã hết chỗ",
            "Không phải bởi vì ca đã đầy", "Không thể đăng ký do ca chưa hết chỗ",
            "Nếu không thể đăng ký vì ca đã đầy thì chọn ca khác"
        )) assertEquals(text, RegistrationResult.UNKNOWN, RegistrationTextPolicy.detect(text, settings))
    }

    @Test fun negationInAnotherSentenceDoesNotHideAnExplicitOutcome() {
        assertEquals(RegistrationResult.FULL,
            RegistrationTextPolicy.detect("Ca trước chưa hết chỗ. Ca đã đầy", settings))
        assertEquals(RegistrationResult.SUCCESS,
            RegistrationTextPolicy.detect("Nếu ca đã đầy thì chọn ca khác. Đăng ký thành công", settings))
    }
}
