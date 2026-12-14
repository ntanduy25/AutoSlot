package com.autoregistershift.automation.agents

import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class GrabZoneFilterPolicyTest {
    @Test fun nativeResourceSelectorsNeverMatchAnotherPackageOrPartialId() {
        assertTrue(GrabZoneFilterPolicy.isResource("com.grabtaxi.driver2", "com.grabtaxi.driver2:id/rv_zone_filters", GrabZoneFilterPolicy.LIST))
        assertFalse(GrabZoneFilterPolicy.isResource("com.autoregistershift.simulator", "com.grabtaxi.driver2:id/rv_zone_filters", GrabZoneFilterPolicy.LIST))
        assertFalse(GrabZoneFilterPolicy.isResource("com.grabtaxi.driver2", "other:id/rv_zone_filters", GrabZoneFilterPolicy.LIST))
        assertFalse(GrabZoneFilterPolicy.isResource("com.grabtaxi.driver2", "com.grabtaxi.driver2:id/rv_zone_filters_extra", GrabZoneFilterPolicy.LIST))
    }

    @Test fun actualGrabRowsExtractOnlyAddressWithoutDistanceOrScreenTitle() {
        val factory = DocumentBuilderFactory.newInstance().apply { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        val document = factory.newDocumentBuilder().parse(checkNotNull(javaClass.getResourceAsStream("/grab-zone-filter.xml")))
        val nodes = document.getElementsByTagName("node")
        val rows = (0 until nodes.length).map { nodes.item(it) as Element }.filter {
            it.getAttribute("resource-id") == "com.grabtaxi.driver2:id/job_board_filter_layout"
        }
        val labels = rows.map { row ->
            val children = row.getElementsByTagName("node")
            val addresses = (0 until children.length).map { children.item(it) as Element }
                .filter { it.getAttribute("resource-id") == "com.grabtaxi.driver2:id/job_board_filter_address" }
                .map { it.getAttribute("text") }
            checkNotNull(GrabZoneFilterPolicy.extractLabel(addresses))
        }
        assertEquals(9, labels.size)
        assertEquals("DANANG_GIOVANGTANBINH", labels.first())
        assertTrue(labels.contains("Đà Nẵng_Khu 1"))
        assertTrue(labels.contains("Khu Vực_TP.Hội An"))
        assertTrue(labels.none { it.contains("km") })
    }

    @Test fun rowAddressIsStrictAndAmbiguityIsRejected() {
        assertEquals("Huế_Khu 1", GrabZoneFilterPolicy.extractLabel(listOf("Huế_Khu 1")))
        assertNull(GrabZoneFilterPolicy.extractLabel(emptyList()))
        assertNull(GrabZoneFilterPolicy.extractLabel(listOf("Quận 1", "Quận 3")))
        assertNull(GrabZoneFilterPolicy.extractLabel(listOf("07:00 - 10:00")))
    }

    @Test fun onlyExactRequestedRegionMayRemainChecked() {
        assertTrue(GrabZoneFilterPolicy.shouldBeChecked("Huế_Khu 1", "huế_khu 1"))
        assertFalse(GrabZoneFilterPolicy.shouldBeChecked("Huế_Khu 10", "Huế_Khu 1"))
        assertTrue(GrabZoneFilterPolicy.verifySingleton(listOf("Quận 1" to true, "Quận 3" to false, "Quận 1" to true), "Quận 1"))
        assertFalse(GrabZoneFilterPolicy.verifySingleton(listOf("Quận 1" to true, "Quận 3" to true), "Quận 1"))
        assertFalse(GrabZoneFilterPolicy.verifySingleton(listOf("Quận 1" to false, "Quận 3" to false), "Quận 1"))
        assertFalse(GrabZoneFilterPolicy.verifySingleton(listOf("Quận 1" to true, "Quận 1" to false), "Quận 1"))
    }

    @Test fun scheduleNeedsActualHeaderResourcesAndNoFilterOrDetail() {
        val ids = listOf("com.grabtaxi.driver2:id/quick_filter_rv", "com.grabtaxi.driver2:id/jobs_rv")
        assertTrue(GrabZoneFilterPolicy.isScheduleEvidence(GrabZoneFilterPolicy.PACKAGE, ids, listOf("Lịch nhận cuốc"), false))
        assertFalse(GrabZoneFilterPolicy.isScheduleEvidence(GrabZoneFilterPolicy.PACKAGE, ids, listOf("Giờ vàng"), false))
        assertFalse(GrabZoneFilterPolicy.isScheduleEvidence(GrabZoneFilterPolicy.PACKAGE, ids, listOf("Lịch nhận cuốc"), true))
        assertFalse(GrabZoneFilterPolicy.isScheduleEvidence(GrabZoneFilterPolicy.PACKAGE, ids + "com.grabtaxi.driver2:id/rv_zone_filters", listOf("Lịch nhận cuốc"), false))
        assertFalse(GrabZoneFilterPolicy.isScheduleEvidence("other.app", ids, listOf("Lịch nhận cuốc"), false))
    }

    @Test fun noCachedRegionBecomesVerifiedWithoutApplyAndScheduleConfirmation() {
        val proof = VerifiedZoneFilter()
        assertFalse(proof.matches("Quận 1"))
        assertThrows(IllegalStateException::class.java) { proof.confirm(listOf("Quận 1" to true), "Quận 1", false, true) }
        assertThrows(IllegalStateException::class.java) { proof.confirm(listOf("Quận 1" to true), "Quận 1", true, false) }
        assertThrows(IllegalStateException::class.java) { proof.confirm(listOf("Quận 1" to true, "Quận 3" to true), "Quận 1", true, true) }
        assertFalse(proof.matches("Quận 1"))
        proof.confirm(listOf("Quận 1" to true, "Quận 3" to false), "Quận 1", true, true)
        assertTrue(proof.matches("Quận 1"))
        assertFalse(proof.matches("Quận 3"))
        proof.invalidate()
        assertNull(proof.label)
        assertFalse(proof.matches("Quận 1"))
    }
}
