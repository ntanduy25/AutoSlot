package com.autoregistershift

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.autoregistershift.automation.NodeFinder
import com.autoregistershift.model.AppSettings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@Suppress("DEPRECATION")
class NodeFinderDeviceTest {
    private val finder = NodeFinder()
    private fun node(label: String, enabled: Boolean = true) = AccessibilityNodeInfo.obtain().apply {
        text = label
        isEnabled = enabled
        isClickable = true
        isVisibleToUser = true
        setBoundsInScreen(Rect(50, 200, 900, 600))
    }

    @Test fun duplicatedTextAndDescriptionStillIdentifyRegisterAction() {
        val node = node("Đăng ký").apply { contentDescription = "Đăng ký" }
        assertSame(node, finder.findRegisterAction(node, AppSettings().registerButtonTexts))
    }

    @Test fun disabledAndCancellationActionsAreNeverRegisterActions() {
        for (label in listOf("Hủy đăng ký", "Đã đăng ký", "Không thể đăng ký")) {
            assertNull(label, finder.findRegisterAction(node(label), AppSettings().registerButtonTexts))
        }
        assertNull(finder.findRegisterAction(node("Đăng ký", enabled = false), AppSettings().registerButtonTexts))
    }

    @Test fun calendarDateAndFullAreaNameIdentifyTheActualShift() {
        val text = "17/11/2026 • 17:00–21:00 • Khu vực trung tâm thành phố rất dài Hải Châu"
        val detected = finder.detectShifts(node(text), 2_400).single().shift
        assertEquals("2026-11-17", detected.date)
        assertEquals("17:00", detected.startTime)
        assertEquals("21:00", detected.endTime)
        assertTrue(detected.content.endsWith("Hải Châu"))
    }

    @Test fun invalidExplicitCalendarDateNeverSilentlyBecomesToday() {
        assertTrue(finder.detectShifts(node("31/02/2026 17:00–21:00 Khu 1"), 2_400).isEmpty())
    }

    @Test fun passwordContentIsNotReadAsShiftText() {
        val password = node("17:00–21:00 secret").apply { isPassword = true }
        assertEquals("", finder.nodeText(password))
        assertTrue(finder.detectShifts(password, 2_400).isEmpty())
    }
    @Test fun broadContainerWithMultipleRangesIsNotAnArbitraryShift() {
        assertTrue(finder.detectShifts(node("17:00–21:00 18:00–22:00"), 2_400).isEmpty())
    }
}

