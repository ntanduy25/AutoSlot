package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafetyAdversarialTest {
    @Test fun ambiguousWholeListNeverProvidesAnArbitraryFirstPair() {
        assertNull(SlotRangePolicy.singleRange("07:00-11:00 Khu A 17:00-21:00 Khu B"))
        assertNull(SlotRangePolicy.singleRange("07:00-11:00 Khu A 11:00-15:00 Khu B"))
        assertNull(SlotRangePolicy.singleRange("07:00"))
    }

    @Test fun nestedClickableRowsRemainAvailableWhenTheirParentIsAmbiguous() {
        val root = Node("Danh sách", clickable = true, children = listOf(
            Node("07:00-11:00 Khu A", clickable = true),
            Node("17:00-21:00 Khu B", clickable = true)
        ))
        assertEquals(listOf("07:00" to "11:00", "17:00" to "21:00"),
            ScreenAnalyzer().analyze(root, AppSettings()).slotRanges)
    }

    @Test fun splitTimeLabelsInOneCardStillFormASingleRange() {
        val root = Node("Khu A", clickable = true, children = listOf(
            Node("17:00"), Node("21:00"), Node("Còn 3 chỗ")
        ))
        assertEquals(listOf("17:00" to "21:00"),
            ScreenAnalyzer().analyze(root, AppSettings()).slotRanges)
    }

    @Test fun repeatedAccessibilityDescriptionsDoNotCreateAdditionalTimes() {
        assertEquals("17:00" to "21:00",
            SlotRangePolicy.singleRange("17:00-21:00 17:00-21:00 Khu A"))
    }

    private data class Node(
        override val text: String,
        override val clickable: Boolean = false,
        override val loading: Boolean = false,
        override val children: List<UiNodeSnapshot> = emptyList()
    ) : UiNodeSnapshot
}
