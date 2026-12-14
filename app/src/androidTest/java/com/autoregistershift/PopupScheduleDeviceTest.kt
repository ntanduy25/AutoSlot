package com.autoregistershift

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.data.BookingSuccessLogRepository
import com.autoregistershift.data.LogRepository
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.data.appDataStore
import com.autoregistershift.data.bookingSuccessDataStore
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.SIMULATOR_PACKAGE
import com.autoregistershift.service.FloatingOverlayService
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual focusless overlay controls, with persisted settings assertions rather than callback reflection. */
@RunWith(AndroidJUnit4::class)
class PopupScheduleDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var automation: UiAutomation
    private var savedSettings: Preferences? = null
    private var savedSuccess: Preferences? = null
    private var savedPosition: Map<String, *> = emptyMap<String, Any>()
    private var overlayWasShowing = false

    @Before fun prepare() = runBlocking {
        assertTrue("Enable AutoDkCa overlay permission before running popup acceptance", Settings.canDrawOverlays(context))
        automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = info
        savedSettings = context.appDataStore.data.first()
        savedSuccess = context.bookingSuccessDataStore.data.first()
        savedPosition = context.getSharedPreferences("floating_overlay_position", Context.MODE_PRIVATE).all
        overlayWasShowing = FloatingOverlayService.isRunning
        AutomationController.stop()
        instrumentation.runOnMainSync { FloatingOverlayService.hide(context) }
        await("overlay stopped") { !FloatingOverlayService.isRunning }
        SettingsRepository(context).update {
            AppSettings(targetPackage = SIMULATOR_PACKAGE, dryRunMode = true, showOverlay = true,
                selectedDaysOfWeek = setOf(1, 2), selectedShiftIds = emptySet(), selectedShiftIdsByDay = emptyMap())
        }
        context.bookingSuccessDataStore.updateData { emptyPreferences() }
        // Keep the overlay start in a foreground activity on Android 12+.
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        instrumentation.runOnMainSync { FloatingOverlayService.show(context) }
        tap(awaitNode(description = "Mở rộng bảng điều khiển"))
        awaitNode(description = "Ẩn nút nổi")
        Unit
    }

    @After fun restore() = runBlocking {
        AutomationController.stop()
        instrumentation.runOnMainSync { FloatingOverlayService.hide(context) }
        if (::automation.isInitialized) await("overlay hidden") { !FloatingOverlayService.isRunning }
        savedSettings?.let { backup -> context.appDataStore.updateData { backup } }
        savedSuccess?.let { backup -> context.bookingSuccessDataStore.updateData { backup } }
        context.getSharedPreferences("floating_overlay_position", Context.MODE_PRIVATE).edit().apply {
            clear()
            savedPosition.forEach { (key, value) ->
                when (value) {
                    is Float -> putFloat(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Boolean -> putBoolean(key, value)
                    is String -> putString(key, value)
                }
            }
        }.apply()
        if (overlayWasShowing) instrumentation.runOnMainSync { FloatingOverlayService.show(context) }
        Unit
    }

    @Test fun weekdaysEditSeparatePersistedSchedulesAndCopyDoesNotChangeEnabledDays() {
        tap(awaitNode(text = "Lịch"))
        capture("calendar-popup.png")
        tap(awaitNode(prefix = "Chọn ngày T2 "))
        tap(awaitNode(description = "Khung giờ 06:00 – 08:00", scroll = true))
        await("Monday saved") { settings().selectedShiftIdsByDay[1] == setOf("06:00-08:00") }
        scrollToTop()
        tap(awaitNode(prefix = "Chọn ngày T3 "))
        tap(awaitNode(description = "Khung giờ 08:00 – 10:00", scroll = true))
        await("Tuesday saved separately") {
            settings().selectedShiftIdsByDay[1] == setOf("06:00-08:00") &&
                settings().selectedShiftIdsByDay[2] == setOf("08:00-10:00")
        }
        assertEquals(setOf(1, 2), settings().selectedDaysOfWeek)
        tap(awaitNode(text = "Sao chép lịch", scroll = true))
        await("copy to enabled days") {
            settings().selectedShiftIdsByDay[1] == setOf("08:00-10:00") &&
                settings().selectedShiftIdsByDay[2] == setOf("08:00-10:00")
        }
        assertEquals(setOf(1, 2), settings().selectedDaysOfWeek)
        tap(awaitNode(text = "Dùng giờ chung", scroll = true))
        await("inherit removes only Tuesday override") {
            2 !in settings().selectedShiftIdsByDay && settings().selectedShiftIdsByDay[1] == setOf("08:00-10:00")
        }
        assertEquals(setOf(1, 2), settings().selectedDaysOfWeek)
        // Lit tile tapped again when focused turns it OFF; unlit tile tapped turns it ON immediately.
        scrollToTop()
        tap(awaitNode(prefix = "Chọn ngày T4 "))
        await("T4 enabled on tap") { 3 in settings().selectedDaysOfWeek }
        tap(awaitNode(prefix = "Chọn ngày T4 "))
        await("T4 disabled on second tap") { 3 !in settings().selectedDaysOfWeek }
        println("POPUP_ACCEPTANCE per-day edit/copy/inherit + standard calendar toggle persisted")
    }

    @Test fun journalShowsEventsAndActualZoneAndDisablesUnknownOrForeignCancellation() = runBlocking {
        val today = LocalDate.now()
        val log = BookingSuccessLogRepository(context)
        log.recordSuccess(today, "06:00", "08:00", "Hải Châu", targetPackage = SIMULATOR_PACKAGE)
        log.recordSuccess(today, "08:00", "10:00", "Sơn Trà", targetPackage = "")
        log.recordSuccess(today, "10:00", "12:00", "Thanh Khê", targetPackage = "com.example.foreign")
        val marker = "POPUP_ACCEPTANCE_EVENT_${SystemClock.elapsedRealtime()}"
        LogRepository(context).add(marker)
        tap(awaitNode(text = "Nhật ký"))
        val verified = awaitNode(contains = "Hải Châu · Mô phỏng", scroll = true)
        assertTrue("Verified current-source record should expose cancel", cancelFor(verified).isEnabled)
        val legacy = awaitNode(contains = "Sơn Trà · Chưa rõ nguồn", scroll = true)
        assertFalse("Legacy source must never allow cancellation", cancelFor(legacy).isEnabled)
        val foreign = awaitNode(contains = "Thanh Khê · Ứng dụng", scroll = true)
        assertFalse("Foreign-source record must never allow cancellation", cancelFor(foreign).isEnabled)
        assertTrue(awaitNode(contains = marker, scroll = true).text.toString().contains(marker))
        println("POPUP_ACCEPTANCE journal event/zone/origin shown; unknown and foreign cancellation disabled")
        Unit
    }

    @Test fun compactCounterAndRapidModeReflectSavedSettings() = runBlocking {
        val today=LocalDate.now()
        SettingsRepository(context).update { it.copy(selectedDaysOfWeek=emptySet(),selectedShiftIds=setOf("06:00-08:00","08:00-10:00")) }
        BookingSuccessLogRepository(context).recordSuccess(today,"06:00","08:00","Hải Châu",targetPackage=SIMULATOR_PACKAGE)
        tap(awaitNode(text="Hẹn"))
        tap(awaitNode(text="Tải nhanh",scroll=true))
        await("rapid toggle persisted") { settings().rapidRefreshEnabled && settings().rapidRefreshIntervalMs==800L }
        tap(awaitNode(description="Thu gọn"))
        assertEquals("1/2",awaitNode(description="Tiến độ ca trong ngày: 1/2").text.toString())
        Unit
    }

    @Test fun rapidIntervalEditsSecondsAndMillisOnActualPopup() {
        tap(awaitNode(text="Hẹn"))
        capture("rapid-popup.png")
        tap(awaitNode(text="800 ms",scroll=true))
        fun dialogNodes():List<AccessibilityNodeInfo> {
            val out=mutableListOf<AccessibilityNodeInfo>()
            fun visit(n:AccessibilityNodeInfo?) { if(n==null)return;out+=n;for(i in 0 until n.childCount)visit(n.getChild(i)) }
            automation.windows.forEach { visit(it.root) }
            return out
        }
        await("editable seconds and millis") { dialogNodes().count { it.isEditable }==2 }
        capture("rapid-editor.png")
        fun set(description:String,text:String) {
            val n=dialogNodes().single { it.contentDescription?.toString()==description }
            val args=android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text) }
            assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args))
        }
        set("Chu kỳ tải: giây","1")
        set("Chu kỳ tải: mili giây","250")
        tap(dialogNodes().single { it.text?.toString()=="Lưu" && it.isClickable })
        await("1250ms saved") { settings().rapidRefreshIntervalMs==1250L }
        assertFalse("Editing interval must preserve OFF mode",settings().rapidRefreshEnabled)
        tap(awaitNode(description="Thu gọn"))
        capture("rapid-compact.png")
    }
    private fun capture(name:String) {
        SystemClock.sleep(250)
        automation.takeScreenshot()?.let { bitmap ->
            java.io.File(context.getExternalFilesDir(null),name).outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
            bitmap.recycle()
        }
    }

    private fun settings() = runBlocking { SettingsRepository(context).settings.first() }

    private fun cancelFor(line: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var row: AccessibilityNodeInfo? = line.parent
        repeat(3) {
            val candidate = row ?: error("Missing booking row")
            (0 until candidate.childCount).mapNotNull { candidate.getChild(it) }
                .firstOrNull { it.text?.toString() == "Hủy" }?.let { return it }
            row = candidate.parent
        }
        error("No cancellation control in booking row")
    }

    private fun overlayNodes(): List<AccessibilityNodeInfo> {
        for (window in automation.windows) {
            val root = window.root ?: continue
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty() && nodes.size < 2500) {
                val node = queue.removeFirst()
                nodes.add(node)
                repeat(node.childCount) { node.getChild(it)?.let(queue::addLast) }
            }
            if (nodes.any { it.contentDescription?.toString() in setOf("Mở rộng bảng điều khiển", "Ẩn nút nổi") }) return nodes
        }
        return emptyList()
    }

    private fun awaitNode(description: String? = null, prefix: String? = null, text: String? = null,
                          contains: String? = null, scroll: Boolean = false): AccessibilityNodeInfo {
        val end = SystemClock.uptimeMillis() + 8_000
        var step = 0
        do {
            val nodes = overlayNodes()
            nodes.firstOrNull { node ->
                node.isVisibleToUser && ((description != null && node.contentDescription?.toString() == description) ||
                    (prefix != null && node.contentDescription?.toString()?.startsWith(prefix) == true) ||
                    (text != null && node.text?.toString() == text) ||
                    (contains != null && node.text?.toString()?.contains(contains) == true))
            }?.let { return it }
            if (scroll) {
                nodes.firstOrNull { it.isScrollable }?.performAction(
                    if (step++ < 6) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            }
            SystemClock.sleep(150)
        } while (SystemClock.uptimeMillis() < end)
        fail("Popup node missing desc=$description prefix=$prefix text=$text contains=$contains; visible=${overlayNodes().filter { it.isVisibleToUser }.map { it.text ?: it.contentDescription }}")
        error("Unreachable")
    }

    private fun scrollToTop() {
        repeat(8) {
            overlayNodes().firstOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            SystemClock.sleep(80)
        }
    }

    private fun tap(node: AccessibilityNodeInfo) {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        assertTrue("Popup control must be enabled", target?.isEnabled == true)
        assertTrue("Actual popup click must dispatch", target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }

    private fun await(label: String, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 8_000
        while (!ready()) {
            if (SystemClock.uptimeMillis() >= end) fail("Timeout: $label")
            SystemClock.sleep(80)
        }
    }
}
