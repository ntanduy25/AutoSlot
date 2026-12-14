package com.autoregistershift.automation.agents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPoliciesTest {
    @Test fun exactLabelsRejectSubstringAndNormalizeWhitespaceAndCase() {
        assertTrue(NavigationLabelPolicy.exact("  LỊCH   NHẬN CUỐC ", "Lịch nhận cuốc"))
        assertFalse(NavigationLabelPolicy.exact("Mở Lịch nhận cuốc", "Lịch nhận cuốc"))
        assertFalse(NavigationLabelPolicy.exact("", ""))
        assertFalse(NavigationLabelPolicy.exact(null, "Giờ vàng"))
    }

    @Test fun unicodeCombiningMarksMatchEquivalentVietnameseLabels() {
        val decomposed = java.text.Normalizer.normalize("Giờ vàng", java.text.Normalizer.Form.NFD)
        assertTrue(NavigationLabelPolicy.exact(decomposed, "Giờ vàng"))
    }

    @Test fun headingIsRequiredToIdentifyZoneCatalogue() {
        assertTrue(NavigationLabelPolicy.isZoneList(listOf("Khu vực giờ vàng", "Quận 1")))
        assertFalse(NavigationLabelPolicy.isZoneList(listOf("Giờ vàng", "Quận 1")))
        assertFalse(NavigationLabelPolicy.isZoneList(listOf("Khu vực giờ vàng: Quận 1")))
    }

    @Test fun taggedRowPreservesActualZoneWithoutInventingOne() {
        assertEquals("Quận 1", ZoneExtractionPolicy.extract(ZoneRowEvidence(
            "Khu vực giờ vàng: Quận 1", listOf("Quận 1", "3 khung giờ"))))
        assertEquals("Thủ Đức", ZoneExtractionPolicy.extract(ZoneRowEvidence(
            "KHU VỰC GIỜ VÀNG: Thủ Đức", emptyList())))
        assertNull(ZoneExtractionPolicy.extract(ZoneRowEvidence("Khu vực giờ vàng:", emptyList())))
    }

    @Test fun untaggedRowNeedsOneUnambiguousLeafLabel() {
        assertEquals("Bình Thạnh", ZoneExtractionPolicy.extract(ZoneRowEvidence(null, listOf("Bình Thạnh"))))
        assertEquals("Quận 1", ZoneExtractionPolicy.extract(ZoneRowEvidence(null, listOf("Quận 1", "QUẬN 1"))))
        assertNull(ZoneExtractionPolicy.extract(ZoneRowEvidence(null, listOf("Quận 1", "Quận 3"))))
        assertNull(ZoneExtractionPolicy.extract(ZoneRowEvidence(null, listOf("Quận 1", "Còn 2 chỗ"))))
    }

    @Test fun nonClickableAndDisabledRowsAreNotSelectable() {
        assertNull(ZoneExtractionPolicy.extract(ZoneRowEvidence("Khu vực giờ vàng: Quận 1", emptyList(), enabled = false)))
        assertNull(ZoneExtractionPolicy.extract(ZoneRowEvidence(null, listOf("Quận 1"), clickable = false)))
    }

    @Test fun navigationStatusDatesAndTimesCannotBecomeZoneNames() {
        listOf("Lịch nhận cuốc", "Giờ vàng", "Quay lại", "Đăng ký", "Chi tiết", "Không có khu vực",
            "07:00 - 10:00", "Ca 07h00 - 10h00", "Ngày 15/11/2026", "Đã đăng ký", "123",
            "Quận 1\nQuận 2", "Khu vực: Quận 1", "Thu nhập 500.000 vnđ").forEach { candidate ->
            assertFalse(candidate, ZoneExtractionPolicy.plausibleZoneLabel(candidate))
        }
    }

    @Test fun geographicLabelsMayContainNumbersOrPunctuation() {
        listOf("Quận 1", "TP. Thủ Đức", "Bình Thạnh", "Huyện Bình Chánh", "Khu Nam - A").forEach {
            assertTrue(it, ZoneExtractionPolicy.plausibleZoneLabel(it))
        }
    }

    @Test fun detailWithTheSameZoneMarkerIsNeverSchedule() {
        val markers = listOf("Chi tiết", "Thời gian làm việc")
        val register = listOf("Đăng ký", "Đăng ký giờ làm")
        assertTrue(NavigationLabelPolicy.isZoneSchedule(listOf("Giờ vàng", "Khu vực: Quận 1"), "Quận 1", markers, register))
        assertFalse(NavigationLabelPolicy.isZoneSchedule(listOf("Giờ vàng", "Khu vực: Quận 10"), "Quận 1", markers, register))
        assertFalse(NavigationLabelPolicy.isZoneSchedule(listOf("Khu vực: Quận 1", "Chi tiết"), "Quận 1", markers, register))
        assertFalse(NavigationLabelPolicy.isZoneSchedule(listOf("Khu vực: Quận 1", "Đăng ký giờ làm"), "Quận 1", markers, register))
        assertFalse(NavigationLabelPolicy.isZoneSchedule(listOf("Khu vực: Quận 1", "Thời gian làm việc"), "Quận 1", markers, register))
    }

    @Test fun contextCanIdentifyZoneInDetailWithoutClaimingSchedule() {
        assertTrue(NavigationLabelPolicy.hasZoneContext(listOf("Chi tiết", "Khu vực: Quận 1"), "Quận 1"))
        assertTrue(NavigationLabelPolicy.hasZoneContext(listOf("Chi tiết", "Quận 1"), "Quận 1"))
        assertFalse(NavigationLabelPolicy.hasZoneContext(listOf("Quận 10"), "Quận 1"))
        assertFalse(NavigationLabelPolicy.hasZoneContext(listOf("Khu vực:"), ""))
    }

    @Test fun completeScanDeduplicatesOverlappingPagesWithoutLosingOrder() {
        val scan = ZoneScanProgress()
        scan.addPage("top", listOf("Quận 1", "Quận 3"))
        scan.addPage("bottom", listOf("quận 3", "Bình Thạnh"))
        assertEquals(listOf("Quận 1", "Quận 3", "Bình Thạnh"), scan.completed(true))
        assertEquals(2, scan.pageCount)
    }

    @Test fun partialScanCannotBePublishedAsComplete() {
        val scan = ZoneScanProgress()
        scan.addPage("top", listOf("Quận 1"))
        assertThrows(IllegalStateException::class.java) { scan.completed(false) }
    }

    @Test fun emptyUnknownCatalogueCannotClearSavedZones() {
        val scan = ZoneScanProgress()
        scan.addPage("empty", emptyList())
        assertThrows(IllegalStateException::class.java) { scan.completed(true) }
    }

    @Test fun repeatedPageAndScrollCycleAbortInsteadOfPublishingPartialList() {
        val scan = ZoneScanProgress()
        scan.addPage("A", listOf("Quận 1"))
        scan.addPage("B", listOf("Quận 3"))
        assertThrows(IllegalStateException::class.java) { scan.addPage("A", listOf("Quận 1")) }
    }

    @Test fun unboundedListsStopAtThePageBudget() {
        val scan = ZoneScanProgress(maxPages = 2)
        scan.addPage("A", listOf("Quận 1"))
        scan.addPage("B", listOf("Quận 3"))
        assertThrows(IllegalStateException::class.java) { scan.addPage("C", listOf("Quận 5")) }
    }
}
