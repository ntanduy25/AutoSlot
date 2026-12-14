package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.ShiftInfo
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class WrongZoneGuardTest {
    @Test fun explicitReceiptRetainsVerifiedDetailOnlyWhenCurrentEvidenceAgrees() {
        val verified = BookingIdentityEvidence(LocalDate.of(2026, 12, 11), "10:00" to "12:00", "Đà Nẵng_Khu 1")
        val empty = BookingIdentityEvidence(null, null, null)
        assertEquals(verified, WrongShiftGuardPolicy.confirmedIdentity(empty, verified, true))
        assertEquals(empty, WrongShiftGuardPolicy.confirmedIdentity(empty, verified, false))
        for (conflict in listOf(
            empty.copy(date = LocalDate.of(2026, 12, 12)),
            empty.copy(range = "12:00" to "14:00"),
            empty.copy(actualZone = "Sơn Trà")
        )) {
            assertEquals(conflict, WrongShiftGuardPolicy.confirmedIdentity(conflict, verified, true))
        }
    }
    private val day = LocalDate.of(2026, 12, 14)
    private val expected = ShiftInfo(day.toString(), "06:00", "08:00", content = "Đăng ký")
    private val settings = AppSettings(selectedDaysOfWeek = setOf(1), selectedShiftIds = setOf("06:00-08:00"), autoCancelWrongShift = true)
    private fun observed(zone: String?, time: String = "06:00–08:00", date: String = "14/12/2026"): BookingIdentityEvidence =
        WrongShiftGuardPolicy.observedIdentity(listOfNotNull("Chi tiết", time, date, zone?.let { "Khu vực: $it" }).joinToString("\n"), today = day)

    @Test fun preConfirmRejectsWrongAndUnknownZoneEvenWhenNoTimeFilter() {
        for (zone in listOf("Sơn Trà", null)) {
            val text = listOfNotNull("06:00–08:00 Ngày 14/12/2026", zone?.let { "Khu vực: $it" }).joinToString("\n")
            val result = WrongShiftGuardPolicy.evaluatePreConfirm(AppSettings(), expected, text, emptyList(), day,
                expectedZoneLabel = "Hải Châu", today = day)
            assertTrue(result is PreConfirmCheckResult.Mismatch)
        }
        assertEquals("Sơn Trà", observed("Sơn Trà").actualZone)
        assertNull(WrongShiftGuardPolicy.actualZone(listOf("Khu vực: Hải Châu", "Khu vực: Sơn Trà")))
        assertNull(WrongShiftGuardPolicy.actualZone(listOf("Đăng ký thành công"), listOf("Hải Châu")))
    }

    @Test fun confirmedWrongZoneAndTimeAlertsCarryActualIdentityAndMissingFactsCannotCancel() {
        val wrongZone = WrongShiftGuardPolicy.confirmedAlert(settings, observed("Sơn Trà"), expected, "Hải Châu")!!
        assertEquals("Sơn Trà", wrongZone.actualZone)
        assertEquals("Sai khu vực thực tế", wrongZone.reason)
        assertEquals("2026-12-14", wrongZone.dateIso)
        assertTrue(wrongZone.canCancel)
        val wrongTime = WrongShiftGuardPolicy.confirmedAlert(settings, observed("Hải Châu", "08:00–10:00"), expected, "Hải Châu")!!
        assertEquals("08:00", wrongTime.startTime)
        assertEquals("10:00", wrongTime.endTime)
        assertTrue(wrongTime.canCancel)
        for (incomplete in listOf(observed(null), observed("Hải Châu", "Không rõ"), observed("Hải Châu", date = ""),
                observed("Hải Châu", date = "14/12/2026 15/12/2026"))) {
            val alert = WrongShiftGuardPolicy.confirmedAlert(settings, incomplete, expected, "Hải Châu")!!
            assertFalse(alert.canCancel)
        }
        assertNull(WrongShiftGuardPolicy.confirmedAlert(settings, observed("Hải Châu"), expected, "Hải Châu"))
    }

    @Test fun cancellationMatchesAllThreeActualFieldsAndNeverSelectedZoneOrUnknownFacts() {
        fun matches(text: String, targetZone: String? = "Sơn Trà") = CancelShiftSafetyPolicy.detailMatchesTarget(
            text, day, "06:00-08:00", emptyList(), today = day, targetZone = targetZone)
        assertTrue(matches("06:00–08:00 14/12/2026\nKhu vực: Sơn Trà"))
        assertFalse(matches("06:00–08:00 14/12/2026\nKhu vực: Hải Châu"))
        assertFalse(matches("08:00–10:00 14/12/2026\nKhu vực: Sơn Trà"))
        assertFalse(matches("06:00–08:00 15/12/2026\nKhu vực: Sơn Trà"))
        assertFalse(matches("06:00–08:00\nKhu vực: Sơn Trà"))
        assertFalse(matches("06:00–08:00 14/12/2026"))
        assertFalse(matches("06:00–08:00 14/12/2026\nKhu vực: Sơn Trà", null))
        val alert = WrongShiftGuardPolicy.confirmedAlert(settings, observed("Sơn Trà"), expected, "Hải Châu")!!
        assertTrue(matches("06:00–08:00 14/12/2026\nKhu vực: Sơn Trà", alert.actualZone))
        assertFalse(CancelShiftSafetyPolicy.confirmationCompatible("Hủy 06:00–08:00 14/12/2026", listOf("Khu vực: Hải Châu"), day, "06:00-08:00", "Sơn Trà"))
    }

    @Test fun conflictingConfirmationsAndDisappearedCardsNeverVerifyCancellation() {
        for (text in listOf("Hủy ca 08:00–10:00 14/12/2026\nKhu vực: Sơn Trà",
                "Hủy ca 06:00–08:00 15/12/2026\nKhu vực: Sơn Trà",
                "Hủy ca 06:00–08:00 14/12/2026\nKhu vực: Hải Châu")) {
            assertFalse(CancelShiftSafetyPolicy.confirmationCompatible(text, text.lines(), day, "06:00-08:00", "Sơn Trà"))
        }
        for (text in listOf("Đang tải", "Không có khung giờ", "Lịch nhận cuốc\nKhu vực: Sơn Trà\n14/12/2026")) {
            assertFalse(CancelShiftSafetyPolicy.cancellationVerified(text, text.lines(), emptyList(), day,
                "06:00-08:00", "Sơn Trà", explicitSuccess = false, hasEnabledRegisterAction = false))
        }
        val exact = "06:00–08:00 14/12/2026\nKhu vực: Sơn Trà\nĐăng ký"
        assertTrue(CancelShiftSafetyPolicy.cancellationVerified(exact, exact.lines(), emptyList(), day,
            "06:00-08:00", "Sơn Trà", explicitSuccess = false, hasEnabledRegisterAction = true))
        assertFalse(CancelShiftSafetyPolicy.cancellationVerified(exact, exact.lines(), emptyList(), day,
            "08:00-10:00", "Sơn Trà", explicitSuccess = false, hasEnabledRegisterAction = true))
    }

    @Test fun simulatorCancellationSuccessWithActualZoneAndFullDateIsVerified() {
        val date = LocalDate.of(2026, 12, 10)
        val labels = listOf("SIMULATOR • DỮ LIỆU GIẢ", "Quay lại", "Chi tiết", "Khu vực: Sơn Trà",
            "10/12/2026", "06:00–08:00", "Đã hủy ca thành công", "Đăng ký")
        assertTrue(CancelShiftSafetyPolicy.cancellationVerified(labels.joinToString(" "), labels, listOf("10/12/2026"),
            date, "06:00-08:00", "Sơn Trà", explicitSuccess = true, hasEnabledRegisterAction = true))
    }

    @Test fun temporaryMissingWindowAfterConfirmWaitsButForeignAppBlocks() {
        val target = "com.autoregistershift.simulator"
        assertEquals(CancelShiftSafetyPolicy.SnapshotDisposition.WAIT_FOR_WINDOW,
            CancelShiftSafetyPolicy.snapshotDisposition(null, target))
        assertEquals(CancelShiftSafetyPolicy.SnapshotDisposition.WAIT_FOR_WINDOW,
            CancelShiftSafetyPolicy.snapshotDisposition("", target))
        assertEquals(CancelShiftSafetyPolicy.SnapshotDisposition.VERIFY,
            CancelShiftSafetyPolicy.snapshotDisposition(target, target))
        assertEquals(CancelShiftSafetyPolicy.SnapshotDisposition.BLOCK_FOREIGN_APP,
            CancelShiftSafetyPolicy.snapshotDisposition("com.example.foreign", target))
    }
}
