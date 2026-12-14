package com.autoregistershift.simulator

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.lang.ref.WeakReference
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Native Android fixture screens exercised through the same Accessibility API as a live app. */
class SimulatorActivity : Activity() {
    private enum class Screen { HOME, SCHEDULE, ZONES, SLOTS, DETAIL }
    private data class Zone(val name: String, val viewId: Int)
    private data class Shift(val id: String, val viewId: Int) {
        val label: String get() = id.replace("-", "–")
    }

    private lateinit var store: SimulatorStore
    private lateinit var content: LinearLayout
    private val uiHandler = Handler(Looper.getMainLooper())
    private var screen = Screen.HOME
    private var selectedZone: String? = null
    private var selectedDate: LocalDate = LocalDate.now()
    private var selectedShift: String? = null
    private var confirmationVisible = false
    private var cancelNoticeVisible = false
    private var generation = 0L
    private var resultDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SimulatorStore.get(this)
        if (savedInstanceState == null) {
            try { store.configure(intent) } catch (error: IllegalArgumentException) {
                showConfigurationError(error.message.orEmpty())
                return
            }
        } else {
            screen = runCatching { Screen.valueOf(savedInstanceState.getString("screen").orEmpty()) }.getOrDefault(Screen.HOME)
            selectedZone = savedInstanceState.getString("zone")
            selectedDate = savedInstanceState.getString("date")
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: LocalDate.now()
            selectedShift = savedInstanceState.getString("shift")
            confirmationVisible = savedInstanceState.getBoolean("confirmation")
            cancelNoticeVisible = savedInstanceState.getBoolean("cancel_notice")
            rateLimitReloaded = savedInstanceState.getBoolean("rate_limit_reloaded")
        }
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        try { store.configure(intent) } catch (error: IllegalArgumentException) {
            showConfigurationError(error.message.orEmpty())
            return
        }
        if (intent.getBooleanExtra("reset", false)) {
            rateLimitReloaded = false
            resultDialog?.dismiss()
            selectedZone = null
            selectedDate = LocalDate.now()
            selectedShift = null
            confirmationVisible = false
            cancelNoticeVisible = false
            screen = Screen.HOME
        }
        // Reopening the simulator preserves the current screen, just like a real app.
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("rate_limit_reloaded", rateLimitReloaded)
        outState.putString("screen", screen.name)
        outState.putString("zone", selectedZone)
        outState.putString("date", selectedDate.toString())
        outState.putString("shift", selectedShift)
        outState.putBoolean("confirmation", confirmationVisible)
        outState.putBoolean("cancel_notice", cancelNoticeVisible)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        resultDialog?.dismiss()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private var balanceNoticeShown = false
    private var rateLimitReloaded = false
    private var touchStartY = 0f
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) touchStartY = event.y
        if (event.actionMasked == android.view.MotionEvent.ACTION_UP && screen == Screen.SLOTS &&
            event.y - touchStartY > dp(80)) {
            rateLimitReloaded = true
            render()
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onBackPressed() = goBack()

    private fun navigate(destination: Screen) {
        confirmationVisible = false
        cancelNoticeVisible = false
        screen = destination
        render()
    }

    private fun goBack() {
        if (screen == Screen.DETAIL && store.config().scenario == "blocked_return") return
        when (screen) {
            Screen.HOME -> finish()
            Screen.SCHEDULE -> navigate(Screen.HOME)
            Screen.ZONES -> navigate(Screen.SCHEDULE)
            Screen.SLOTS -> { selectedShift = null; navigate(Screen.ZONES) }
            Screen.DETAIL -> { selectedShift = null; navigate(Screen.SLOTS) }
        }
    }

    private fun render() {
        uiHandler.removeCallbacksAndMessages(null)
        val version = ++generation
        store.visit(screen.name, selectedZone, selectedShift)
        content = LinearLayout(this).apply {
            id = R.id.simulator_root
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setBackgroundColor(Color.rgb(246, 248, 251))
            fitsSystemWindows = true
            setOnApplyWindowInsetsListener { view, insets ->
                @Suppress("DEPRECATION")
                view.setPadding(dp(20), dp(12) + insets.systemWindowInsetTop, dp(20), dp(12) + insets.systemWindowInsetBottom)
                insets
            }
        }
        setContentView(content)
        content.addView(text("SIMULATOR • DỮ LIỆU GIẢ", R.id.fixture_notice, 13f).apply {
            setTextColor(Color.rgb(112, 62, 20))
        })
        content.addView(button("Quay lại", R.id.back_button) { goBack() }, rowParams())
        content.addView(text(when (screen) {
            Screen.HOME -> "Mô phỏng cục bộ"
            Screen.SCHEDULE, Screen.SLOTS -> "Lịch nhận cuốc"
            Screen.ZONES -> "Khu vực giờ vàng"
            Screen.DETAIL -> "Chi tiết"
        }, R.id.screen_title, 25f))
        if (screen in setOf(Screen.SLOTS, Screen.DETAIL)) {
            val visibleZone = if (screen == Screen.DETAIL && store.config().scenario == "preconfirm_wrong_zone") "Sơn Trà" else selectedZone.orEmpty()
            content.addView(text("Khu vực: $visibleZone", R.id.selected_zone, 18f))
            content.addView(text(selectedDate.format(FULL_DATE_FORMAT), View.NO_ID, 15f).apply {
                isSelected = true
            })
        }
        when (screen) {
            Screen.HOME -> {
                if (store.config().scenario == "balance_notice" && !balanceNoticeShown) {
                    balanceNoticeShown = true
                    uiHandler.post {
                        resultDialog = AlertDialog.Builder(this)
                            .setMessage("Your current balance of VND 0.00 is insufficient for one of your registered service types. Please top up your credit wallet. Minimum balance VND 10000.")
                            .setPositiveButton("OK") { _,_ -> resultDialog = null }
                            .setCancelable(false).show()
                    }
                }
                content.addView(text("Bộ dữ liệu giả cố định. Mọi thao tác chỉ ghi vào thiết bị này.", View.NO_ID, 16f))
                content.addView(button("Lịch nhận cuốc", R.id.schedule_button) { navigate(Screen.SCHEDULE) }, rowParams())
                content.addView(metrics(), rowParams())
            }
            Screen.SCHEDULE -> {
                content.addView(button("Giờ vàng", R.id.peak_hours_button) { navigate(Screen.ZONES) }, rowParams())
            }
            Screen.ZONES -> loadContent(version) { drawZones() }
            Screen.SLOTS -> loadContent(version) { drawShifts() }
            Screen.DETAIL -> if (store.config().scenario in setOf("hang_detail", "blocked_return")) {
                content.addView(loading(), rowParams())
            } else drawDetail(version)
        }
    }

    private fun loadContent(version: Long, draw: () -> Unit) {
        val delay = store.config().loadDelayMs
        if (delay == 0L) { draw(); return }
        val loading = loading()
        content.addView(loading, rowParams())
        uiHandler.postDelayed({
            if (generation == version && !isDestroyed && !isFinishing) {
                content.removeView(loading)
                draw()
            }
        }, delay)
    }

    private fun drawZones() {
        val list = verticalList()
        ZONES.forEach { zone ->
            list.addView(button(zone.name, zone.viewId) {
                selectedZone = zone.name
                selectedShift = null
                navigate(Screen.SLOTS)
            }.apply { contentDescription = "Khu vực giờ vàng: ${zone.name}" }, rowParams(76))
        }
        addScroll(list, R.id.zones_scroll)
    }

    private fun drawShifts() {
        val zone = selectedZone ?: return navigate(Screen.ZONES)
        drawDayTabs()
        if (store.config().scenario == "rate_limited_once" && !rateLimitReloaded) {
            content.addView(text("kiểm tra cuốc xe quá thường xuyên", R.id.rate_limit_notice, 20f))
            content.addView(text("Chỉ tải lại thật mới hiện danh sách ca.", View.NO_ID, 16f))
            return
        }
        when (store.config().scenario) {
            "rate_limited" -> {
                // A persistent inline notice: no cards, request dispatch, automatic dismissal or settings mutation.
                content.addView(text("kiểm tra cuốc xe quá thường xuyên", R.id.rate_limit_notice, 20f))
                content.addView(text("Thông báo mô phỏng cố định; không có ca để đăng ký.", View.NO_ID, 16f))
                return
            }
            "load_error" -> {
                content.addView(text("Không thể tải lịch nhận cuốc", View.NO_ID, 19f).apply {
                    setTextColor(Color.rgb(180, 35, 24))
                })
                content.addView(text("Lỗi mạng giả lập. Bấm Thử lại để tải lại danh sách ca.", View.NO_ID, 15f))
                content.addView(button("Thử lại", R.id.retry_load_button) {
                    store.recoverLoadError()
                    render()
                }, rowParams())
                return
            }
        }
        val dateIso = selectedDate.toString()
        val list = verticalList()
        SHIFTS.forEach { shift ->
            val booked = store.isBooked(zone, dateIso, shift.id)
            val label = "${shift.label}\n${if (booked) "Đã đăng ký" else "Còn chỗ"}"
            list.addView(button(label, shift.viewId) {
                selectedShift = shift.id
                navigate(Screen.DETAIL)
            }, rowParams(78))
        }
        addScroll(list, R.id.slots_scroll)
    }

    private fun drawDayTabs() {
        val today = LocalDate.now()
        val row = LinearLayout(this).apply {
            id = R.id.day_tabs_container
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(6))
        }
        (0L..6L).forEach { offset ->
            val date = today.plusDays(offset)
            val active = date == selectedDate
            val weekday = shortWeekday(date)
            val dayMonth = date.format(DAY_MONTH_FORMAT)
            val tab = Button(this).apply {
                text = "$weekday\n$dayMonth"
                contentDescription = date.format(FULL_DATE_FORMAT)
                textSize = 12f
                isAllCaps = false
                isSelected = active
                setPadding(dp(2), dp(6), dp(2), dp(6))
                setBackgroundColor(if (active) Color.rgb(0, 177, 79) else Color.rgb(232, 236, 241))
                setTextColor(if (active) Color.WHITE else Color.rgb(29, 41, 57))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                setOnClickListener {
                    selectedDate = date
                    selectedShift = null
                    render()
                }
            }
            val params = LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                val margin = dp(2)
                setMargins(margin, 0, margin, 0)
            }
            row.addView(tab, params)
        }
        content.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun drawDetail(version: Long) {
        val zone = selectedZone ?: return navigate(Screen.ZONES)
        val shift = SHIFTS.firstOrNull { it.id == selectedShift } ?: return navigate(Screen.SLOTS)
        val dateIso = selectedDate.toString()
        content.addView(text(shift.label, R.id.shift_time, 26f))
        val booked = store.isBooked(zone, dateIso, shift.id)
        val pending = store.isPending(zone, dateIso, shift.id)
        if (confirmationVisible && booked) {
            content.addView(text("Đăng ký thành công", R.id.registration_status, 22f).apply {
                setTextColor(Color.rgb(20, 110, 60))
            })
        } else if (cancelNoticeVisible && !booked) {
            content.addView(text("Đã hủy ca thành công", R.id.registration_status, 20f).apply {
                setTextColor(Color.rgb(180, 83, 9))
            })
        }
        content.addView(button(when {
            booked -> "Đã đăng ký"
            pending -> "Đang tải"
            else -> "Đăng ký"
        }, R.id.registration_button) { submit(zone, dateIso, shift.id) }.apply {
            isEnabled = !booked && !pending
        }, rowParams())
        if (booked && !pending) {
            content.addView(button("Hủy ca", R.id.cancel_shift_button) {
                showCancelConfirmDialog(zone, dateIso, shift)
            }, rowParams())
        }
        if (pending) {
            content.addView(loading(), rowParams())
            // An Activity recreation may occur while the simulated response is in flight.
            uiHandler.postDelayed({
                if (version == generation && !isDestroyed && !isFinishing) {
                    if (!store.isPending(zone, dateIso, shift.id)) {
                        confirmationVisible = store.isBooked(zone, dateIso, shift.id)
                        render()
                    } else drawPendingAgain(version, zone, dateIso, shift.id)
                }
            }, 100L)
        }
    }

    private fun drawPendingAgain(version: Long, zone: String, dateIso: String, shift: String) {
        uiHandler.postDelayed({
            if (version == generation && !isDestroyed && !isFinishing) {
                if (!store.isPending(zone, dateIso, shift)) {
                    confirmationVisible = store.isBooked(zone, dateIso, shift)
                    render()
                } else drawPendingAgain(version, zone, dateIso, shift)
            }
        }, 100L)
    }

    private fun showCancelConfirmDialog(zone: String, dateIso: String, shift: Shift) {
        resultDialog?.dismiss()
        resultDialog = AlertDialog.Builder(this)
            .setTitle("Hủy ca")
            .setMessage("Xác nhận hủy ca ${shift.label} ngày ${selectedDate.format(FULL_DATE_FORMAT)}?")
            .setPositiveButton("Xác nhận") { _, _ ->
                resultDialog = null
                if (store.cancelBooking(zone, dateIso, shift.id)) {
                    confirmationVisible = false
                    cancelNoticeVisible = true
                    render()
                }
            }
            .setNegativeButton("Đóng") { _, _ -> resultDialog = null }
            .setCancelable(false)
            .show()
    }

    private fun submit(zone: String, dateIso: String, shift: String) {
        if (store.isPending(zone, dateIso, shift)) return
        val attempt = store.beginAttempt(zone, dateIso, shift)
        if (attempt == null) { render(); return }
        confirmationVisible = false
        cancelNoticeVisible = false
        val observer = WeakReference(this)
        val fixtureStore = store
        val delay = if (store.config().scenario == "hang_submit") 30000L else store.config().bookingDelayMs
        // Backend state continues through Activity recreation; callbacks hold no Activity strongly.
        backendHandler.postDelayed({
            val outcome = fixtureStore.finishAttempt(attempt)
            val committed = fixtureStore.committedAttempt(attempt)
            observer.get()?.onResult(zone, dateIso, shift, outcome, committed)
        }, delay)
        render()
    }

    private fun onResult(zone: String, dateIso: String, shift: String, outcome: String, committed: SimulatorStore.Attempt) {
        if (outcome == "cancelled" || isDestroyed || isFinishing) return
        if (screen != Screen.DETAIL || selectedZone != zone || selectedDate.toString() != dateIso || selectedShift != shift) return
        if (outcome == "booked") {
            selectedZone = committed.zone
            selectedDate = LocalDate.parse(committed.dateIso)
            selectedShift = committed.shiftId
        }
        confirmationVisible = outcome == "booked"
        render()
        if (outcome != "booked") {
            resultDialog?.dismiss()
            val (title, message) = when (outcome) {
                "stolen" -> "Đã có người nhận ca" to "Ca làm việc này đã có người nhận hoặc không còn khả dụng."
                "full" -> "Ca đã đầy" to "Tình huống ca đầy trong dữ liệu giả."
                else -> "Không thể kết nối" to "Lỗi mạng giả lập một lần. Đóng để thử lại."
            }
            resultDialog = AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton("Đóng") { _, _ -> resultDialog = null }
                .setCancelable(false)
                .show()
        }
    }

    private fun loading(): LinearLayout = verticalList().apply {
        gravity = Gravity.CENTER
        addView(ProgressBar(this@SimulatorActivity).apply { id = R.id.loading_indicator }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(text("Đang tải", R.id.loading_text, 16f))
    }

    private fun metrics(): TextView {
        val summary = store.stats().use { cursor ->
            cursor.moveToFirst()
            fun value(name: String) = cursor.getString(cursor.getColumnIndexOrThrow(name))
            "Gửi: ${value("submissions")} • Thành công: ${value("successes")} • Trùng: ${value("duplicates")}\n" +
                "Kịch bản: ${value("scenario")} • Độ trễ gần nhất: ${value("last_latency_ms")} ms"
        }
        return text(summary, R.id.metrics_text, 15f)
    }

    private fun showConfigurationError(message: String) {
        setContentView(text("Cấu hình simulator không hợp lệ: $message", R.id.screen_title, 20f))
    }

    private fun text(label: String, viewId: Int, size: Float): TextView = TextView(this).apply {
        id = viewId
        text = label
        textSize = size
        setTextColor(Color.rgb(29, 41, 57))
        setPadding(0, dp(10), 0, dp(10))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun button(label: String, viewId: Int, action: () -> Unit): Button = Button(this).apply {
        id = viewId
        text = label
        textSize = 17f
        isAllCaps = false
        minHeight = dp(54)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        setOnClickListener { action() }
    }

    private fun verticalList() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun rowParams(height: Int = 62) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(height)).apply {
        topMargin = dp(6)
        bottomMargin = dp(6)
    }

    private fun addScroll(list: LinearLayout, viewId: Int) {
        content.addView(ScrollView(this).apply {
            id = viewId
            isFillViewport = false
            addView(list)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).toInt()

    private fun shortWeekday(date: LocalDate): String = when (date.dayOfWeek.value) {
        1 -> "T2"
        2 -> "T3"
        3 -> "T4"
        4 -> "T5"
        5 -> "T6"
        6 -> "T7"
        else -> "CN"
    }

    companion object {
        private val backendHandler = Handler(Looper.getMainLooper())
        private val DAY_MONTH_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM", Locale.ROOT)
        private val FULL_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT)
        private val ZONES = listOf(
            Zone("Hải Châu", R.id.zone_hai_chau),
            Zone("Sơn Trà", R.id.zone_son_tra),
            Zone("Thanh Khê", R.id.zone_thanh_khe)
        )
        private val SHIFTS = listOf(
            Shift("06:00-08:00", R.id.shift_0600_0800),
            Shift("08:00-10:00", R.id.shift_0800_1000),
            Shift("10:00-12:00", R.id.shift_1000_1200),
            Shift("12:00-14:00", R.id.shift_1200_1400),
            Shift("14:00-16:00", R.id.shift_1400_1600),
            Shift("16:00-18:00", R.id.shift_1600_1800),
            Shift("18:00-20:00", R.id.shift_1800_2000),
            Shift("20:00-22:00", R.id.shift_2000_2200),
            Shift("22:00-24:00", R.id.shift_2200_2400)
        )
    }
}
