package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenAnalyzerTest {
    private val analyzer = ScreenAnalyzer()
    private val settings = AppSettings()

    @Test
    fun noSlots() {
        val result = analyze(node("Lịch nhận cuốc", children = listOf(node("Không có ca"))))
        assertTrue(result.noSlots)
        assertTrue(result.slotRanges.isEmpty())
    }

    @Test
    fun oneSlot() {
        val result = analyze(node("Lịch nhận cuốc", children = listOf(node("17:00 – 21:00", true))))
        assertEquals(listOf("17:00" to "21:00"), result.slotRanges)
    }

    @Test
    fun multipleSlots() {
        val result = analyze(
            node(
                "Khung giờ",
                children = listOf(node("07:00-11:00", true), node("13:30-17:30", true))
            )
        )
        assertEquals(2, result.slotRanges.size)
    }

    @Test
    fun slotWinsEvenWhenEndOfListAlsoSaysNoSlots() {
        val result = analyze(
            node(
                "Lịch nhận cuốc",
                children = listOf(
                    node("Giờ vàng 17:00 - 21:00 Đà Nẵng_Khu 1", true),
                    node("Các khung giờ đã được đặt hết.")
                )
            )
        )
        assertTrue(result.noSlots)
        assertEquals(1, result.slotRanges.size)
        assertEquals(
            SlotSelection.ACCESSIBILITY_NODE,
            SlotSelectionPolicy.choose(
                hasDetectedSlot = result.slotRanges.isNotEmpty(),
                hasTimeRangeSignal = result.slotRanges.isNotEmpty(),
                fallbackEnabled = true
            )
        )
    }

    @Test
    fun emptyRealScreenNeverUsesBlindCoordinate() {
        val result = analyze(
            node(
                "Lịch nhận cuốc",
                children = listOf(
                    node("Hiện chưa có cuốc xe nào"),
                    node("Vui lòng thử lại hoặc chuyển sang ngày khác.")
                )
            )
        )
        assertTrue(result.noSlots)
        assertEquals(
            SlotSelection.WAIT_FOR_NEXT_REFRESH,
            SlotSelectionPolicy.choose(
                hasDetectedSlot = false,
                hasTimeRangeSignal = false,
                fallbackEnabled = true
            )
        )
    }

    @Test
    fun coordinateFallbackRequiresVisibleTimeRange() {
        assertEquals(
            SlotSelection.SEMANTIC_COORDINATE_FALLBACK,
            SlotSelectionPolicy.choose(
                hasDetectedSlot = false,
                hasTimeRangeSignal = true,
                fallbackEnabled = true
            )
        )
    }

    @Test
    fun visibleSlotIsUsedBeforeAnotherRefresh() {
        assertEquals(
            PreRefreshDecision.USE_VISIBLE_SLOT,
            PreRefreshDecisionPolicy.choose(
                loading = false,
                detectedSlot = true,
                visibleTimeRange = true,
                fallbackEnabled = true
            )
        )
        assertEquals(
            PreRefreshDecision.WAIT_FOR_CURRENT_LOADING,
            PreRefreshDecisionPolicy.choose(
                loading = true,
                detectedSlot = true,
                visibleTimeRange = true,
                fallbackEnabled = true
            )
        )
    }

    @Test
    fun processedVisibleSlotForcesRefreshInsteadOfCoordinateFallback() {
        assertEquals(
            PreRefreshDecision.REFRESH,
            PreRefreshDecisionPolicy.choose(
                loading = false,
                detectedSlot = false,
                visibleTimeRange = true,
                fallbackEnabled = true,
                allDetectedSlotsProcessed = true
            )
        )
    }

    @Test
    fun completedRegistrationForcesOneRefreshBeforeSelectingAnotherVisibleSlot() {
        assertEquals(
            PreRefreshDecision.REFRESH,
            PreRefreshDecisionPolicy.choose(
                loading = false,
                detectedSlot = true,
                visibleTimeRange = true,
                fallbackEnabled = true,
                forceRefresh = true
            )
        )
    }

    @Test
    fun registerButton() {
        assertTrue(analyze(node("Chi tiết", children = listOf(node("Đăng ký giờ làm", true)))).hasRegisterButton)
    }

    @Test
    fun detailScreenNeverBecomesScheduleWhenRegisterButtonDisappears() {
        assertFalse(
            ScreenKindPolicy.isSchedule(
                hasScheduleMarker = true,
                hasNoSlotMarker = false,
                hasDetailMarker = true,
                hasRegisterButton = false
            )
        )
        assertTrue(ScreenKindPolicy.isDetail(hasDetailMarker = true, hasRegisterButton = false))
    }

    @Test
    fun realScheduleScreenIsRecognizedWithoutDetailMarkers() {
        assertTrue(
            ScreenKindPolicy.isSchedule(
                hasScheduleMarker = true,
                hasNoSlotMarker = true,
                hasDetailMarker = false,
                hasRegisterButton = false
            )
        )
    }

    @Test
    fun fullShift() {
        assertTrue(analyze(node("Ca đã đầy")).full)
    }

    @Test
    fun fullShiftToastTextIsDetectedOutsideTheNodeTree() {
        assertEquals(
            RegistrationResult.FULL,
            RegistrationResultDetector().detectText(
                "Các khung giờ đã được đặt hết.",
                settings
            )
        )
    }

    @Test
    fun shiftTakenBySomeoneElseIsDetectedImmediatelyAsFull() {
        val detector = RegistrationResultDetector()
        val variants = listOf(
            "Ca này đã bị người khác đăng ký rồi",
            "Khung giờ đã có người đăng ký",
            "Rất tiếc, ca làm việc đã hết chỗ",
            "Không thể đăng ký ca này do đã đủ người",
            "Đăng ký không thành công, khung giờ không còn khả dụng"
        )
        for (msg in variants) {
            assertTrue("Expected FULL for: $msg", analyze(node(msg)).full)
            assertEquals(
                "Expected FULL detector result for: $msg",
                RegistrationResult.FULL,
                detector.detectText(msg, settings)
            )
        }
    }

    @Test
    fun registrationSuccess() {
        assertTrue(analyze(node("Đăng ký thành công")).success)
    }

    @Test
    fun networkError() {
        assertTrue(analyze(node("Không thể kết nối. Vui lòng thử lại")).networkError)
    }

    @Test
    fun targetAppRefreshRateLimitIsDetected() {
        assertTrue(
            analyze(
                node(
                    "Bạn đang kiểm tra cuốc xe quá thường xuyên. " +
                        "Vui lòng thao tác chậm hơn và thử lại sau ít phút."
                )
            ).refreshRateLimited
        )
    }

    @Test
    fun prolongedLoadingRemainsNonClickable() {
        val result = analyze(node("Lịch nhận cuốc", loading = true))
        assertTrue(result.loading)
        assertTrue(result.slotRanges.isEmpty())
    }

    @Test
    fun changedPackageCannotInteract() {
        assertFalse(AutomationSafetyGate.canInteract("com.other", "com.target", true, false))
        assertTrue(AutomationSafetyGate.canInteract("com.target", "com.target", true, false))
        assertFalse(AutomationSafetyGate.canInteract("com.target", "com.target", true, true))
    }

    private fun analyze(node: FakeAccessibilityNode) = analyzer.analyze(node, settings)
    private fun node(
        text: String,
        clickable: Boolean = false,
        loading: Boolean = false,
        children: List<FakeAccessibilityNode> = emptyList()
    ) = FakeAccessibilityNode(text, clickable, loading, children)
}

private data class FakeAccessibilityNode(
    override val text: String,
    override val clickable: Boolean = false,
    override val loading: Boolean = false,
    override val children: List<FakeAccessibilityNode> = emptyList()
) : UiNodeSnapshot
