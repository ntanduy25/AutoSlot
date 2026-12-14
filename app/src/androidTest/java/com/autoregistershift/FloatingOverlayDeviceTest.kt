package com.autoregistershift

import android.app.UiAutomation
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.ViewConfiguration
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityServiceInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.service.FloatingOverlayService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Device coverage: grant this test app the overlay permission before running these tests. */
@RunWith(AndroidJUnit4::class)
class FloatingOverlayDeviceTest {
    private lateinit var context: Context
    private var scenario: ActivityScenario<MainActivity>? = null
    private var automation: UiAutomation? = null
    private var previousFlags = 0
    private var previousInterval: Long? = null
    private var overlayWasShowing = false
    private var previousX: Float? = null
    private var previousY: Float? = null

    @Before fun openOverlay() {
        context = ApplicationProvider.getApplicationContext()
        assumeTrue("Grant overlay permission to run floating control interaction tests", Settings.canDrawOverlays(context))
        previousInterval = runBlocking { SettingsRepository(context).settings.first().refreshIntervalMs }
        overlayWasShowing = FloatingOverlayService.isRunning
        val position = context.getSharedPreferences("floating_overlay_position", Context.MODE_PRIVATE)
        previousX = if (position.contains("x_ratio")) position.getFloat("x_ratio", 0f) else null
        previousY = if (position.contains("y_ratio")) position.getFloat("y_ratio", 0f) else null
        AutomationController.stop()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        automation = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val serviceInfo = automation!!.serviceInfo
        previousFlags = serviceInfo.flags
        serviceInfo.flags = serviceInfo.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation!!.serviceInfo = serviceInfo
        FloatingOverlayService.show(context)
        awaitNode("Chạy")
    }

    @After fun cleanup() {
        previousInterval?.let { interval ->
            FloatingOverlayService.hide(context)
            runBlocking { SettingsRepository(context).update { it.copy(refreshIntervalMs = interval) } }
            context.getSharedPreferences("floating_overlay_position", Context.MODE_PRIVATE).edit().apply {
                previousX?.let { putFloat("x_ratio", it) } ?: remove("x_ratio")
                previousY?.let { putFloat("y_ratio", it) } ?: remove("y_ratio")
            }.apply()
            if (overlayWasShowing) FloatingOverlayService.show(context)
        }
        automation?.let { bridge ->
            runCatching {
                val info = bridge.serviceInfo
                info.flags = previousFlags
                bridge.serviceInfo = info
            }
        }
        scenario?.close()
    }

    @Test fun fourIconControlsFitCompactBarAndTimeTapOpensKeyboardEditor() {
        val descriptions = listOf("Chạy", "Tạm dừng", "Dừng")
        val bounds = descriptions.map { description -> awaitNode(description).screenBounds() }
        val clock = awaitNode(prefix = "Tốc độ tải ca:")
        bounds.plus(clock.screenBounds()).forEach { rect ->
            val density = context.resources.displayMetrics.density
            assertTrue("Touch width must be at least 40dp", rect.width() >= density * 40)
            assertTrue("Touch height must be at least 40dp", rect.height() >= density * 40)
        }
        val barWidth = clock.screenBounds().right - bounds.first().left
        assertTrue("The four controls should fit a compact horizontal bar", barWidth <= context.resources.displayMetrics.density * 208)
        assertTrue("Icon buttons must have no visible label", clock.text.isNullOrEmpty())
        tap(clock)
        awaitNode("Chu kỳ tải ca, mili giây, từ 150 đến 5000")
        awaitNode("Áp dụng tốc độ")
    }

    @Test fun emptyIntervalCannotApplyAndCustomIntervalPersistsFromPopup() {
        tap(awaitNode(prefix = "Tốc độ tải ca:"))
        val inputDescription = "Chu kỳ tải ca, mili giây, từ 150 đến 5000"
        setText(awaitNode(inputDescription), "")
        tap(awaitNode("Áp dụng tốc độ"))
        assertNotNull(findNode(inputDescription))
        assertEquals(previousInterval, runBlocking { SettingsRepository(context).settings.first().refreshIntervalMs })
        setText(awaitNode(inputDescription), "850")
        tap(awaitNode("Áp dụng tốc độ"))
        awaitCondition { runBlocking { SettingsRepository(context).settings.first().refreshIntervalMs == 850L } }
        awaitCondition { findNode(inputDescription) == null }
        tap(awaitNode(prefix = "Tốc độ tải ca:"))
        tap(awaitNode("Áp dụng chu kỳ 200 mili giây"))
        awaitCondition { runBlocking { SettingsRepository(context).settings.first().refreshIntervalMs == 200L } }
    }

    @Test fun holdingAndDraggingTimeMovesBarWithoutOpeningEditor() {
        val before = awaitNode(prefix = "Tốc độ tải ca:").screenBounds()
        val density = context.resources.displayMetrics.density
        val dx = if (before.right + 80 * density < context.resources.displayMetrics.widthPixels) 70 * density else -70 * density
        val started = SystemClock.uptimeMillis()
        fun inject(action: Int, x: Float) {
            val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action, x, before.centerY().toFloat(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(automation!!.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        inject(MotionEvent.ACTION_DOWN, before.centerX().toFloat())
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 100L)
        inject(MotionEvent.ACTION_MOVE, before.centerX() + dx)
        inject(MotionEvent.ACTION_UP, before.centerX() + dx)
        awaitCondition {
            findNode(prefix = "Tốc độ tải ca:")?.screenBounds()?.centerX() != before.centerX()
        }
        assertNull(findNode("Chu kỳ tải ca, mili giây, từ 150 đến 5000"))
        assertTrue(context.getSharedPreferences("floating_overlay_position", Context.MODE_PRIVATE).contains("x_ratio"))
    }
    private fun awaitNode(description: String? = null, prefix: String? = null): AccessibilityNodeInfo {
        var found: AccessibilityNodeInfo? = null
        awaitCondition { findNode(description, prefix).also { found = it } != null }
        return requireNotNull(found)
    }

    private fun findNode(description: String? = null, prefix: String? = null): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        automation?.windows?.mapNotNullTo(queue) { it.root }
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < 2000) {
            val node = queue.removeFirst()
            val label = node.contentDescription?.toString()
            if (node.isVisibleToUser && ((description != null && label == description) ||
                    (prefix != null && label?.startsWith(prefix) == true))) return node
            repeat(node.childCount) { node.getChild(it)?.let(queue::addLast) }
        }
        return null
    }

    private fun AccessibilityNodeInfo.screenBounds() = Rect().also(::getBoundsInScreen)

    private fun tap(node: AccessibilityNodeInfo) {
        val bounds = node.screenBounds()
        val down = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEachIndexed { index, action ->
            val event = MotionEvent.obtain(down, down + index * 40L, action,
                bounds.centerX().toFloat(), bounds.centerY().toFloat(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(automation!!.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }

    private fun setText(node: AccessibilityNodeInfo, value: String) {
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
    }

    private fun awaitCondition(predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (!predicate()) {
            if (SystemClock.uptimeMillis() >= deadline) fail("Timed out waiting for floating overlay")
            SystemClock.sleep(50)
        }
    }
}
