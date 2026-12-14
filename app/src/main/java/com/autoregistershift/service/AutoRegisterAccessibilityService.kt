package com.autoregistershift.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.os.PowerManager
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.automation.GestureActionGate
import com.autoregistershift.automation.GestureController
import com.autoregistershift.automation.agents.GrabZoneFilterPolicy
import com.autoregistershift.automation.agents.NavigatorScraperAgent
import com.autoregistershift.util.CoordinateConverter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class AutoRegisterAccessibilityService : AccessibilityService() {
    private val gestureGate = GestureActionGate()
    private var lastEventAt = 0L
    private val connected = AtomicBoolean(false)
    private val contentSequences = ConcurrentHashMap<String, AtomicLong>()
    private val lastContentEventAt = ConcurrentHashMap<String, Long>()
    private val recentTextEvents = ConcurrentHashMap<String, ArrayDeque<TimedAccessibilityText>>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (Build.VERSION.SDK_INT >= 33) clearCache()
        connected.set(true)
        NavigatorScraperAgent.clearVerifiedContexts()
        instance = this
        _connectionState.value = true
        AutomationController.onAccessibilityConnectionChanged(true)
        AutomationController.restoreIfNeeded(applicationContext)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            handleAccessibilityEvent(event)
        } catch (error: RuntimeException) {
            android.util.Log.w("AutoDkCaAccessibility", "Accessibility window changed while reading an event", error)
            NavigatorScraperAgent.clearVerifiedContexts()
        }
    }

    private fun handleAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && Build.VERSION.SDK_INT >= 33) clearCache()
        val eventPackage = event.packageName?.toString().orEmpty()
        val automationState = AutomationController.state.value
        val bookingRoundTrip = automationState.watchPhase == com.autoregistershift.automation.WatchPhase.REGISTERING ||
            automationState.state == com.autoregistershift.automation.AutomationState.RETURNING_TO_LIST
        val isGrab = eventPackage == GrabZoneFilterPolicy.PACKAGE
        val observeAfterWake = isGrab && bookingRoundTrip && type in monitoredEvents &&
            eventPackage == AutomationController.activeTargetPackage
        if (isGrab && !observeAfterWake) observeGrabUi(event, bookingRoundTrip)
        if (type !in monitoredEvents) return
        val now = SystemClock.elapsedRealtime()
        // Other packages still emit window-state wake-up signals so leaving the target app
        // is noticed immediately, while their content never enters automation result buffers.
        // Skip routine content ticks from our own overlay window (e.g. countdown redraws).
        if (eventPackage != AutomationController.activeTargetPackage) {
            if (eventPackage != packageName || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                AutomationController.onUiEvent(eventPackage)
            }
            return
        }
        val source = event.source
        val eventText = if (event.isPassword || source?.isPassword == true) "" else buildList {
            event.text.mapNotNullTo(this) { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
            event.contentDescription?.toString()?.trim()?.takeIf(String::isNotBlank)?.let(::add)
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                type == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
            ) {
                extractSourceText(source).takeIf(String::isNotBlank)?.let(::add)
            }
        }.distinct().joinToString(" ")
        if (eventPackage.isNotBlank() && eventText.isNotBlank()) {
            recordEventText(eventPackage, eventText, now)
        }
        if (eventPackage.isNotBlank() && type in contentChangeEvents) {
            contentSequences.computeIfAbsent(eventPackage) { AtomicLong() }.incrementAndGet()
            lastContentEventAt[eventPackage] = now
        }
        val immediateSignal = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
        // Zero-lag coalesced wake for active target events so back-to-back layout frames
        // never drop the real slot-appearance event behind an artificial debounce timer.
        lastEventAt = now
        if (immediateSignal || type in contentChangeEvents || type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            AutomationController.onUiEvent(eventPackage)
        }
        if (observeAfterWake) observeGrabUi(event, bookingRoundTrip)
    }

    private fun observeGrabUi(event: AccessibilityEvent, bookingRoundTrip: Boolean) =
        NavigatorScraperAgent.observeTargetUi(
            GrabZoneFilterPolicy.PACKAGE,
            currentRoot(),
            event.eventType,
            event.source?.viewIdResourceName,
            bookingRoundTrip
        )

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    private fun disconnect() {
        connected.set(false)
        NavigatorScraperAgent.clearVerifiedContexts()
        clearObservedContent()
        if (instance === this) {
            instance = null
            _connectionState.value = false
            AutomationController.onAccessibilityConnectionChanged(false)
        }
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    /**
     * Returns the active application window root while ignoring transient reports of our own
     * non-focusable floating overlay window on some OEM Android builds. Switching to our own
     * MainActivity (a focused TYPE_APPLICATION window) or any third-party app is still reported
     * truthfully so wrong-app safety halts interaction immediately.
     */
    fun currentRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null && !isOwnUnfocusedOverlay(active)) return active
        val focusedAppRoot = runCatching {
            windows?.firstOrNull { window ->
                window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    window.isFocused &&
                    window.root != null
            }?.root
        }.getOrNull()
        return focusedAppRoot ?: active
    }

    fun currentPackage(): String? =
        currentRoot()?.packageName?.toString()

    private fun isOwnUnfocusedOverlay(root: AccessibilityNodeInfo): Boolean {
        if (root.packageName?.toString() != packageName) return false
        val activeWindowId = root.windowId
        val matchingWindow = runCatching {
            windows?.firstOrNull { it.id == activeWindowId }
        }.getOrNull() ?: return false
        return !matchingWindow.isFocused || matchingWindow.type != AccessibilityWindowInfo.TYPE_APPLICATION
    }

    fun displaySize(): Pair<Int, Int> {
        val metrics: DisplayMetrics = resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    fun contentChangeSequence(packageName: String): Long =
        contentSequences[packageName]?.get() ?: 0L

    fun lastContentEventAtMs(packageName: String): Long =
        lastContentEventAt[packageName] ?: 0L

    fun recentEventTexts(packageName: String, sinceMs: Long): List<String> {
        val queue = recentTextEvents[packageName] ?: return emptyList()
        val now = SystemClock.elapsedRealtime()
        return synchronized(queue) {
            while (queue.isNotEmpty() && now - queue.first().timestampMs > EVENT_TEXT_RETENTION_MS) {
                queue.removeFirst()
            }
            queue.asSequence()
                .filter { it.timestampMs >= sinceMs }
                .map { it.text }.toList()
        }
    }

    fun clearRecentEventTexts(packageName: String) {
        recentTextEvents.remove(packageName)
    }

    fun clearObservedContent() {
        recentTextEvents.clear()
        contentSequences.clear()
        lastContentEventAt.clear()
    }

    fun disableForBankingMode() {
        clearObservedContent()
        disableSelf()
    }

    suspend fun clickRatio(
        xRatio: Float,
        yRatio: Float,
        requiredPackage: String,
        actionAllowed: () -> Boolean = { true }
    ): Boolean {
        if (!xRatio.isFinite() || !yRatio.isFinite() || xRatio !in 0f..1f || yRatio !in 0f..1f) return false
        if (requiredPackage.isBlank() || currentPackage() != requiredPackage) return false
        val (width, height) = displaySize()
        return GestureController(this) {
            connected.get() && currentPackage() == requiredPackage &&
                getSystemService(PowerManager::class.java).isInteractive &&
                !getSystemService(KeyguardManager::class.java).isKeyguardLocked && actionAllowed()
        }.click(
            CoordinateConverter.toReal(xRatio, width).toFloat(),
            CoordinateConverter.toReal(yRatio, height).toFloat()
        )
    }

    suspend fun withGestureLock(allowed: () -> Boolean, block: suspend () -> Boolean): Boolean =
        gestureGate.perform({ connected.get() && allowed() }, block)

    private fun recordEventText(packageName: String, text: String, timestampMs: Long) {
        val queue = recentTextEvents.computeIfAbsent(packageName) { ArrayDeque() }
        synchronized(queue) {
            queue.addLast(TimedAccessibilityText(timestampMs, text.take(MAX_EVENT_TEXT_LENGTH)))
            while (queue.size > MAX_EVENT_TEXT_EVENTS) queue.removeFirst()
        }
    }

    private fun extractSourceText(source: AccessibilityNodeInfo?): String {
        if (source == null) return ""
        val result = mutableListOf<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(source)
        var visited = 0
        while (queue.isNotEmpty() && visited < 20) {
            val node = queue.removeFirst()
            visited++
            if (node.isPassword) continue
            node.text?.toString()?.trim()?.takeIf(String::isNotBlank)?.let(result::add)
            node.contentDescription?.toString()?.trim()?.takeIf(String::isNotBlank)?.let(result::add)
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }
        return result.distinct().joinToString(" ")
    }

    private data class TimedAccessibilityText(val timestampMs: Long, val text: String)

    companion object {
        private val _connectionState = MutableStateFlow(false)
        val connectionState = _connectionState.asStateFlow()
        @Volatile
        var instance: AutoRegisterAccessibilityService? = null
            private set

        private const val EVENT_TEXT_RETENTION_MS = 15_000L
        private const val MAX_EVENT_TEXT_EVENTS = 24
        private const val MAX_EVENT_TEXT_LENGTH = 500
        private val monitoredEvents = setOf(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
        )
        private val contentChangeEvents = setOf(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        )

        fun isEnabled(): Boolean = instance != null
    }
}
