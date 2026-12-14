package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.ShiftInfo
import com.autoregistershift.util.ShiftTextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdversarialPolicyTest {
    private val detector = RegistrationResultDetector()
    private val settings = AppSettings()

    @Test
    fun negatedAndCancelledRegistrationsAreNeverReportedAsSuccess() {
        for (text in listOf(
            "Bạn chưa đăng ký thành công",
            "Không thể đăng ký thành công. Vui lòng thử lại",
            "Hủy đăng ký thành công",
            "Huỷ đăng ký thành công",
            "Chưa có ca nào đã đăng ký"
        )) {
            assertNotEquals(text, RegistrationResult.SUCCESS, detector.detectText(text, settings))
        }
    }

    @Test
    fun temporaryRegistrationFailureDoesNotPermanentlyMarkShiftFull() {
        for (text in listOf("Không thể đăng ký ca này", "Đăng ký không thành công", "Đăng ký thất bại")) {
            assertEquals(text, RegistrationResult.UNKNOWN, detector.detectText(text, settings))
        }
    }

    @Test
    fun oldSavedGenericFullMarkersCannotMisclassifyNetworkFailures() {
        val legacySettings = settings.copy(fullTexts = settings.fullTexts + "không thể đăng ký")
        assertEquals(
            RegistrationResult.NETWORK_ERROR,
            detector.detectText("Không thể đăng ký ca này. Không thể kết nối", legacySettings)
        )
        assertEquals(RegistrationResult.UNKNOWN, detector.detectText("Không thể đăng ký ca này", legacySettings))
    }

    @Test
    fun explicitFullEvidenceWinsOverGenericRetryAdvice() {
        assertEquals(
            RegistrationResult.FULL,
            detector.detectText("Đăng ký không thành công, ca đã hết chỗ. Vui lòng thử lại", settings)
        )
    }

    @Test
    fun successCanSpanWhitespaceInAccessibilityText() {
        assertEquals(RegistrationResult.SUCCESS, detector.detectText("Đăng ký\nthành công", settings))
    }

    @Test
    fun blankMarkersCannotMakeEveryScreenMatchEveryState() {
        val emptyMarkers = settings.copy(
            noSlotTexts = listOf(""), registerButtonTexts = listOf(" "),
            successTexts = listOf(""), fullTexts = listOf(""),
            networkErrorTexts = listOf(""), refreshRateLimitTexts = listOf(""),
            loadingTexts = listOf("")
        )
        val result = ScreenAnalyzer().analyze(TestNode("Lịch nhận cuốc"), emptyMarkers)
        assertFalse(result.noSlots)
        assertFalse(result.hasRegisterButton)
        assertFalse(result.success)
        assertFalse(result.full)
        assertFalse(result.networkError)
        assertFalse(result.refreshRateLimited)
        assertFalse(result.loading)
    }

    @Test
    fun analyzerUsesSameResultRulesAsProductionDetector() {
        val text = "Không thể đăng ký ca này. Không thể kết nối"
        val result = ScreenAnalyzer().analyze(TestNode(text), settings)
        assertFalse(result.success)
        assertFalse(result.full)
        assertTrue(result.networkError)
    }

    @Test
    fun registrationStatusAndCancelActionsAreNotRegisterButtons() {
        for (text in listOf("Đã đăng ký", "Hủy đăng ký", "Không thể đăng ký", "Lịch nhận cuốc Đăng ký")) {
            val result = ScreenAnalyzer().analyze(TestNode(text, clickable = true), settings)
            assertFalse(text, result.hasRegisterButton)
        }
    }
    @Test
    fun longAreaNamesDoNotCollapseIntoSameShift() {
        val common = "Giờ vàng khu vực trung tâm thành phố Đà Nẵng - "
        val first = ShiftInfo("2026-11-15", "17:00", "21:00", content = common + "Hải Châu")
        val second = first.copy(content = common + "Sơn Trà")
        assertNotEquals(first.identifier, second.identifier)
    }

    @Test
    fun displayedCalendarDatesRemainPartOfShiftIdentity() {
        val first = ShiftInfo("2026-11-15", "17:00", "21:00", content = "16/11/2026 Khu 1")
        val second = first.copy(content = "17/11/2026 Khu 1")
        assertNotEquals(first.identifier, second.identifier)
    }

    @Test
    fun capacityCountersCanChangeWithoutChangingShiftIdentity() {
        assertEquals(
            ShiftTextNormalizer.areaKey("Khu 1 • 3/20 chỗ"),
            ShiftTextNormalizer.areaKey("Khu 1 • 10/20 chỗ")
        )
        assertEquals(
            ShiftTextNormalizer.areaKey("Khu 1 • còn 3 chỗ"),
            ShiftTextNormalizer.areaKey("Khu 1 • còn 1 chỗ")
        )
    }

    @Test
    fun refreshLimitAllowsTheConfiguredFastestCycleForAFullMinute() {
        for (interval in listOf(150L, 151L, 300L, 500L, 5_000L)) {
            val shortest = ScanBudgetPolicy.jitteredIntervalMs(interval, 1.0)
            assertTrue("interval=$interval",
                ScanBudgetPolicy.refreshesPerMinute(interval) >= (60_000L / shortest).toInt())
        }
    }

    @Test
    fun registerActionRequiresAnExactNormalizedLabel() {
        assertTrue(RegistrationTextPolicy.isRegisterAction("  ĐĂNG KÝ \n giờ làm  ", settings.registerButtonTexts))
        assertFalse(RegistrationTextPolicy.isRegisterAction("Đã đăng ký", settings.registerButtonTexts))
        assertFalse(RegistrationTextPolicy.isRegisterAction("Hủy đăng ký", settings.registerButtonTexts))
        assertFalse(RegistrationTextPolicy.isRegisterAction("Lịch nhận cuốc Đăng ký", settings.registerButtonTexts))
        assertFalse(RegistrationTextPolicy.isRegisterAction("Đăng ký", listOf("")))
    }
    @Test
    fun existingRegisteredStatusDoesNotProveCurrentAttemptSucceeded() {
        val legacySettings = settings.copy(successTexts = settings.successTexts + "Đã đăng ký")
        assertEquals(
            RegistrationResult.UNKNOWN,
            detector.detectText("Lịch nhận cuốc 17:00-21:00 Đã đăng ký", legacySettings)
        )
    }
    @Test
    fun registeredAndCancelLabelsBlockCoordinateFallback() {
        for (text in listOf("Đã đăng ký", "Bạn đã được đăng ký ca này", "HỦY\nĐĂNG KÝ", "Huỷ đăng ký")) {
            assertTrue(text, RegistrationTextPolicy.blocksRegistrationAction(text))
        }
        assertFalse(RegistrationTextPolicy.blocksRegistrationAction("Đăng ký giờ làm"))
        assertFalse(RegistrationTextPolicy.blocksRegistrationAction("Thông tin ca làm việc"))
    }
    @Test
    fun unrelatedCancelButtonDoesNotHideExplicitRegistrationSuccess() {
        assertEquals(
            RegistrationResult.SUCCESS,
            detector.detectText("Đăng ký thành công. Hủy đăng ký", settings)
        )
        assertEquals(
            RegistrationResult.SUCCESS,
            detector.detectText("Hủy đăng ký. Đăng ký thành công", settings)
        )
    }
    @Test
    fun unicodeCapacityLabelsStayStableAcrossCountsAndCase() {
        for (label in listOf("chỗ", "người", "suất", "CHỖ", "NGƯỜI", "SUẤT")) {
            assertEquals(label,
                ShiftTextNormalizer.areaKey("Khu 1 • 3/20 $label"),
                ShiftTextNormalizer.areaKey("Khu 1 • 10/20 $label"))
        }
        assertEquals(ShiftTextNormalizer.areaKey("Khu 1 • CÒN 3 CHỖ"),
            ShiftTextNormalizer.areaKey("Khu 1 • CÒN 1 CHỖ"))
    }

    @Test
    fun ownAcceptedRegistrationIsNotMisclassifiedAsFull() {
        val legacy = settings.copy(fullTexts = settings.fullTexts + listOf("đã được đăng ký", "đã được nhận"))
        assertEquals(RegistrationResult.SUCCESS,
            detector.detectText("Ca đã được đăng ký thành công", legacy))
        assertEquals(RegistrationResult.UNKNOWN, detector.detectText("Ca đã được đăng ký", legacy))
        assertEquals(RegistrationResult.UNKNOWN, detector.detectText("Ca đã được nhận", legacy))
    }
    @Test
    fun broadClickableListDoesNotBecomeOneArbitraryShift() {
        val list = TestNode(
            "Lịch nhận cuốc", clickable = true,
            children = listOf(TestNode("07:00-11:00 Khu A"), TestNode("17:00-21:00 Khu B"))
        )
        assertTrue(ScreenAnalyzer().analyze(list, settings).slotRanges.isEmpty())
    }
    private data class TestNode(
        override val text: String,
        override val clickable: Boolean = false,
        override val loading: Boolean = false,
        override val children: List<UiNodeSnapshot> = emptyList()
    ) : UiNodeSnapshot
}
