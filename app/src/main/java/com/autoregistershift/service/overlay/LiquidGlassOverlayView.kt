package com.autoregistershift.service.overlay

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.autoregistershift.model.AppSettings
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

internal enum class OverlayStatusTone {
    IDLE,
    SCHEDULED_WAIT,
    NAVIGATING,
    RUNNING,
    CANCELING,
    PAUSED,
    ERROR_RETRYING,
    ERROR
}

internal enum class OverlayTab {
    SCHEDULE,
    ZONES,
    TIMER,
    BOOKED
}

internal data class DayChipUiModel(
    val dayOfWeekIso: Int,
    val shortLabel: String,
    val dayMonthLabel: String,
    val selected: Boolean
)

internal data class ShiftChipUiModel(
    val id: String,
    val shortLabel: String,
    val contentDescription: String,
    val selected: Boolean
)

internal data class ZoneChipUiModel(
    val id: String,
    val label: String,
    val selected: Boolean,
    val available: Boolean
)

internal data class BookedRecordUiModel(
    val id: String,
    val displayLine: String,
    val cancelConfirmPending: Boolean,
    val canCancel: Boolean = true
)

internal data class WrongShiftBannerUiModel(
    val summaryText: String,
    val canCancel: Boolean = false
)

internal data class OverlayUiModel(
    val expanded: Boolean = false,
    val activeTab: OverlayTab? = null,
    val statusTone: OverlayStatusTone = OverlayStatusTone.IDLE,
    val statusLine: String = "Sẵn sàng",
    val dailyProgress: String = "0/∞",
    val rapidRefreshEnabled: Boolean = false,
    val rapidRefreshIntervalMs: Long = 800L,
    val contextLine: String? = null,
    val canStart: Boolean = true,
    val canStartNow: Boolean = false,
    val canPause: Boolean = false,
    val canStop: Boolean = false,
    val canManualRefresh: Boolean = false,
    val isPaused: Boolean = false,
    val isErrorRetrying: Boolean = false,
    val isSyncing: Boolean = false,
    val isCanceling: Boolean = false,
    val wrongShiftBanner: WrongShiftBannerUiModel? = null,
    val upcomingDays: List<DayChipUiModel> = emptyList(),
    val anyDaySelected: Boolean = true,
    val editingDayIso: Int = LocalDate.now().dayOfWeek.value,
    val inheritedSchedule: Boolean = true,
    val editingDayEnabled: Boolean = true,
    val shifts: List<ShiftChipUiModel> = emptyList(),
    val anyShiftSelected: Boolean = true,
    val zones: List<ZoneChipUiModel> = emptyList(),
    val anyZoneSelected: Boolean = true,
    val selectedZoneCount: Int = 0,
    val scheduledStartEnabled: Boolean = false,
    val scheduledDateOptions: List<DayChipUiModel> = emptyList(),
    val selectedScheduledDateIso: LocalDate = LocalDate.now(),
    val scheduledHour: Int = 6,
    val scheduledMinute: Int = 0,
    val minRefreshMinutes: Int = 2,
    val maxRefreshMinutes: Int = 5,
    val minAllowedMinutes: Int = 2,
    val maxAllowedMinutes: Int = 5,
    val autoCancelWrongShift: Boolean = false,
    val dryRunMode: Boolean = false,
    val bankingConfirmPending: Boolean = false,
    val bookedRecords: List<BookedRecordUiModel> = emptyList(),
    val recentEvents: List<String> = emptyList()
)

internal interface OverlayViewCallbacks {
    fun readWindowPosition(): Pair<Int, Int>?
    fun onDragTo(x: Int, y: Int)
    fun onDragFinished()
    fun onPlayPauseClick()
    fun onStartNowClick()
    fun onStopClick()
    fun onManualRefreshClick()
    fun onToggleExpanded(expand: Boolean)
    fun onSelectTab(tab: OverlayTab)
    fun onOpenAppClick()
    fun onHideOverlayClick()
    fun onCancelWrongShiftClick()
    fun onDismissWrongShiftClick()
    fun onToggleDay(dayOfWeekIso: Int, selected: Boolean)
    fun onClearDays()
    fun onSelectAllDays()
    fun onTapCalendarDay(dayOfWeekIso: Int)
    fun onEditDay(dayOfWeekIso: Int)
    fun onInheritDaySchedule()
    fun onCopyDaySchedule()
    fun onToggleShift(shiftId: String, selected: Boolean)
    fun onSelectAnyShift()
    fun onToggleAllShifts()
    fun onToggleZone(zoneId: String, selected: Boolean)
    fun onClearZones()
    fun onSyncZonesClick()
    fun onToggleScheduledStart(enabled: Boolean)
    fun onSelectScheduledDate(date: LocalDate)
    fun onAdjustScheduledTime(deltaMinutes: Int)
    fun onRapidRefreshToggle(enabled: Boolean)
    fun onEditRapidRefresh()
    fun onRefreshRangeChange(minMinutes: Int, maxMinutes: Int)
    fun onToggleAutoCancelWrongShift(enabled: Boolean)
    fun onToggleDryRun(enabled: Boolean)
    fun onBankingModeClick()
    fun onCancelBookedRecordClick(recordId: String)
}

/**
 * Collapsible & expandable ultra-clear Apple-style Liquid Glass popup.
 * Uses a pinned status + primary bar and a 4-tab collapsible drawer (`Lịch | Vùng | Hẹn | Đã đặt`)
 * so controls stay uncluttered and diff-update smoothly without stealing window focus.
 */
@SuppressLint("SetTextI18n")
internal class LiquidGlassOverlayView(
    private val context: Context,
    private val callbacks: OverlayViewCallbacks
) {
    private val density = context.resources.displayMetrics.density
    private val shadowMarginPx = dp(6)

    val root: FrameLayout = FrameLayout(context).apply {
        setPadding(shadowMarginPx, shadowMarginPx, shadowMarginPx, shadowMarginPx)
        clipChildren = false
        clipToPadding = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val collapsedCapsule: LinearLayout
    private val expandedSheet: LinearLayout
    private val scrollView: MaxHeightScrollView
    private var activeSurface: View

    // Status dots shared with subtle pulse animation.
    private val collapsedDotDrawable = GlassStatusDotDrawable(density)
    private val expandedDotDrawable = GlassStatusDotDrawable(density)
    private var pulseAnimator: ValueAnimator? = null
    private var currentPulseDurationMs: Long = 0L
    private var currentPulsePrimaryColor: Int = 0
    private var currentPulseSecondaryColor: Int? = null
    private val argbEvaluator = ArgbEvaluator()

    // Collapsed controls.
    private val collapsedPlayPause: CircleGlassButton
    private val collapsedStop: CircleGlassButton
    private val collapsedExpand: CircleGlassButton

    // Expanded pinned header & controls.
    private val dryRunBadge: TextView
    private val statusLineView: TextView
    private val contextLineView: TextView

    private val wrongShiftBar: LinearLayout
    private val wrongShiftTextView: TextView
    private val wrongShiftCancelPill: SelectablePillHolder
    private val wrongShiftDismissPill: SelectablePillHolder

    private val primaryPlayPause: PillGlassButton
    private val primaryStartNow: PillGlassButton
    private val primaryStop: CircleGlassButton
    private val primaryRefresh: CircleGlassButton

    // 4-tab segmented bar.
    private val tabButtons = linkedMapOf<OverlayTab, SelectablePillHolder>()
    private val tabDivider: View
    private val paneSchedule: LinearLayout
    private val paneZones: LinearLayout
    private val paneTimer: LinearLayout
    private val paneBooked: LinearLayout

    // Tab 1: Lịch (Standard 7-day calendar + 9 two-hour slots).
    private val dayTitleView: TextView
    private val daySummaryView: TextView
    private val dayAllTogglePill: SelectablePillHolder
    private val dayGridContainer: LinearLayout
    private val dayHelperView: TextView
    private val dayHolders = mutableListOf<DayPillHolder>()
    private var lastDayKeys: List<String> = emptyList()

    private val editingDayEnablePill: SelectablePillHolder
    private val inheritDayPill: SelectablePillHolder
    private val shiftTitleView: TextView
    private val shiftSummaryView: TextView
    private val shiftAnyPill: SelectablePillHolder
    private val shiftAllPill: SelectablePillHolder
    private val shiftGridContainer: LinearLayout
    private val shiftHolders = linkedMapOf<String, SelectablePillHolder>()
    private var lastShiftIds: List<String> = emptyList()

    // Tab 2: Vùng.
    private val zoneSummaryView: TextView
    private val zoneDefaultPill: SelectablePillHolder
    private val zoneSyncButton: PillGlassButton
    private val zoneEmptyHintView: TextView
    private val zoneChipFlow: FlowChipLayout
    private var lastRenderedZones: List<ZoneChipUiModel>? = null

    // Tab 3: Hẹn & Nhịp.
    private val scheduleSwitchPill: SelectablePillHolder
    private val scheduleDateRow: LinearLayout
    private val scheduleDateHolders = mutableListOf<SelectablePillHolder>()
    private var lastScheduleDateKeys: List<String> = emptyList()
    private val scheduleTimeSummaryView: TextView
    private val hourValueView: TextView
    private val minuteValueView: TextView
    private val scheduleHintView: TextView

    private val cadenceSummaryView: TextView
    private val presetHolders: List<Pair<Pair<Int, Int>, SelectablePillHolder>>
    private val minMinusBtn: TextView
    private val minValueView: TextView
    private val minPlusBtn: TextView
    private val maxMinusBtn: TextView
    private val maxValueView: TextView
    private val maxPlusBtn: TextView

    private val autoCancelPill: SelectablePillHolder
    private val dryRunPill: SelectablePillHolder
    private val timerSyncPill: PillGlassButton
    private val bankingPill: PillGlassButton

    // Tab 4: Đã đặt.
    private val bookedEmptyView: TextView
    private val bookedListContainer: LinearLayout
    private var lastRenderedBooked: List<BookedRecordUiModel>? = null
    private val eventLogView: TextView
    private var lastRenderedEvents: List<String>? = null

    private lateinit var dailyProgressView: TextView
    private lateinit var rapidToggle: SelectablePillHolder
    private lateinit var rapidInterval: SelectablePillHolder
    private var currentModel = OverlayUiModel()
    private var lastExpanded = false
    private var hasRenderedOnce = false

    init {
        // --- Collapsed floating capsule ---
        collapsedCapsule = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(7), dp(6))
            background = LiquidGlassDrawable(
                LiquidGlassSpec(
                    density = density,
                    cornerRadiusDp = 0f,
                    tint = LiquidGlassTint.CLEAR,
                    chromaticRim = true,
                    chromaticIntensity = 0.88f,
                    borderWidthDp = 1.15f
                )
            )
            applyGlassElevation(elevationDp = 8f, cornerRadiusPx = 0f, shadowAlpha = 0.25f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        dailyProgressView = TextView(context).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            applyGlassInk()
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = readingFrost(10f)
        }
        collapsedCapsule.addView(dailyProgressView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)))
        val collapsedDot = View(context).apply {
            background = collapsedDotDrawable
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        collapsedCapsule.addView(collapsedDot, LinearLayout.LayoutParams(dp(14), dp(14)).apply {
            marginEnd = dp(6)
        })

        collapsedPlayPause = createCircleButton(40, GlassIcon.PLAY, "Chạy") {
            callbacks.onPlayPauseClick()
        }
        collapsedStop = createCircleButton(40, GlassIcon.STOP, "Dừng") {
            callbacks.onStopClick()
        }
        collapsedExpand = createCircleButton(40, GlassIcon.EXPAND_PLUS, "Mở rộng bảng điều khiển") {
            callbacks.onToggleExpanded(true)
        }

        listOf(collapsedPlayPause, collapsedStop, collapsedExpand).forEachIndexed { index, button ->
            collapsedCapsule.addView(button.container, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                if (index > 0) marginStart = dp(6)
            })
            button.container.attachOverlayDrag(
                isClickableTarget = true,
                readCurrentPosition = callbacks::readWindowPosition,
                onDragTo = callbacks::onDragTo,
                onDragFinished = callbacks::onDragFinished
            )
        }
        collapsedCapsule.attachOverlayDrag(
            isClickableTarget = false,
            readCurrentPosition = callbacks::readWindowPosition,
            onDragTo = callbacks::onDragTo,
            onDragFinished = callbacks::onDragFinished
        )

        // --- Expanded floating sheet ---
        val sheetRadiusDp = 28f
        expandedSheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = LiquidGlassDrawable(
                LiquidGlassSpec(
                    density = density,
                    cornerRadiusDp = sheetRadiusDp,
                    tint = LiquidGlassTint.CLEAR,
                    isSheetSurface = true,
                    chromaticRim = true,
                    chromaticIntensity = 0.90f,
                    borderWidthDp = 1.2f
                )
            )
            applyGlassElevation(elevationDp = 12f, cornerRadiusPx = dpF(sheetRadiusDp), shadowAlpha = 0.26f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        // Pinned header bar.
        val headerContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(7), dp(10), dp(8))
            background = readingFrost(22f)
        }
        val grabHandle = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(2.5f)
                setColor(LiquidGlassPalette.HANDLE_PILL)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        headerContainer.addView(grabHandle, LinearLayout.LayoutParams(dp(34), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(6)
        })

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val expandedDot = View(context).apply {
            background = expandedDotDrawable
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        headerRow.addView(expandedDot, LinearLayout.LayoutParams(dp(14), dp(14)).apply {
            marginEnd = dp(8)
        })

        val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val titleLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleText = TextView(context).apply {
            text = "AutoDkCa"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            applyGlassInk(LiquidGlassPalette.INK_PRIMARY)
        }
        dryRunBadge = TextView(context).apply {
            text = "Test"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(6), dp(1), dp(6), dp(1))
            background = LiquidGlassDrawable(
                LiquidGlassSpec(
                    density = density,
                    cornerRadiusDp = 0f,
                    tint = LiquidGlassTint.BLUE,
                    borderWidthDp = 0.8f,
                    insetPaddingDp = 1f
                )
            )
            applyGlassInk(LiquidGlassPalette.INK_ON_JEWEL, onJewel = true)
            visibility = View.GONE
        }
        titleLine.addView(titleText)
        titleLine.addView(dryRunBadge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })

        statusLineView = TextView(context).apply {
            text = "Sẵn sàng"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            applyGlassInk(LiquidGlassPalette.INK_SECONDARY)
        }
        contextLineView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            applyGlassInk(LiquidGlassPalette.INK_MUTED)
            visibility = View.GONE
        }
        titleCol.addView(titleLine)
        titleCol.addView(statusLineView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(1) })
        titleCol.addView(contextLineView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(1) })

        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })

        val collapseButton = createCircleButton(40, GlassIcon.COLLAPSE_MINUS, "Thu gọn", iconPaddingDp = 8) {
            callbacks.onToggleExpanded(false)
        }
        val closeButton = createCircleButton(40, GlassIcon.CLOSE, "Ẩn nút nổi", iconPaddingDp = 9) {
            callbacks.onHideOverlayClick()
        }
        headerRow.addView(collapseButton.container, LinearLayout.LayoutParams(dp(40), dp(40)))
        headerRow.addView(closeButton.container, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            marginStart = dp(5)
        })
        headerContainer.addView(headerRow)
        headerContainer.attachOverlayDrag(
            isClickableTarget = false,
            readCurrentPosition = callbacks::readWindowPosition,
            onDragTo = callbacks::onDragTo,
            onDragFinished = callbacks::onDragFinished
        )
        expandedSheet.addView(headerContainer, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(4), dp(4), dp(4), dp(3))
        })

        // Pinned inline WrongShiftAlert bar (visible only when wrongShiftAlert != null).
        wrongShiftBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(8), dp(6))
            background = LiquidGlassDrawable(
                LiquidGlassSpec(
                    density = density,
                    cornerRadiusDp = 15f,
                    tint = LiquidGlassTint.ROSE,
                    borderWidthDp = 0.9f,
                    insetPaddingDp = 1.2f
                )
            )
            visibility = View.GONE
        }
        wrongShiftTextView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            applyGlassInk(LiquidGlassPalette.INK_ON_JEWEL, onJewel = true)
        }
        wrongShiftCancelPill = createSelectablePill(
            label = "Hủy ca",
            cornerRadiusDp = 0f,
            heightDp = 28,
            textSizeSp = 10.5f,
            activeTint = LiquidGlassTint.CLEAR,
            horizontalPaddingDp = 8,
            onDarkBackdrop = true
        ) {
            callbacks.onCancelWrongShiftClick()
        }
        wrongShiftDismissPill = createSelectablePill(
            label = "Bỏ qua",
            cornerRadiusDp = 0f,
            heightDp = 28,
            textSizeSp = 10.5f,
            activeTint = LiquidGlassTint.WELL,
            horizontalPaddingDp = 8,
            onDarkBackdrop = true
        ) {
            callbacks.onDismissWrongShiftClick()
        }
        wrongShiftBar.addView(wrongShiftTextView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        wrongShiftBar.addView(wrongShiftCancelPill.view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        wrongShiftBar.addView(wrongShiftDismissPill.view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(4) })
        expandedSheet.addView(wrongShiftBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
            bottomMargin = dp(6)
        })

        // Pinned single compact primary control row.
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(5), dp(11), dp(8))
            background = readingFrost(18f)
        }
        primaryPlayPause = createPillButton(GlassIcon.PLAY, "Bắt đầu", LiquidGlassTint.EMERALD) {
            callbacks.onPlayPauseClick()
        }
        primaryStartNow = createPillButton(
            GlassIcon.PLAY,
            "Chạy ngay",
            LiquidGlassTint.BLUE,
            textSizeSp = 11.2f,
            horizontalPaddingDp = 10,
            iconSizeDp = 13
        ) {
            callbacks.onStartNowClick()
        }.apply { container.visibility = View.GONE }
        primaryStop = createCircleButton(40, GlassIcon.STOP, "Dừng") {
            callbacks.onStopClick()
        }
        primaryRefresh = createCircleButton(40, GlassIcon.REFRESH, "Tải lại lịch", iconPaddingDp = 9) {
            callbacks.onManualRefreshClick()
        }
        val openAppButton = createCircleButton(40, GlassIcon.OPEN_APP, "Mở ứng dụng", iconPaddingDp = 9) {
            callbacks.onOpenAppClick()
        }
        controlsRow.addView(primaryPlayPause.container, LinearLayout.LayoutParams(0, dp(40), 1f))
        controlsRow.addView(primaryStartNow.container, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(40)
        ).apply { marginStart = dp(6) })
        controlsRow.addView(primaryStop.container, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            marginStart = dp(6)
        })
        controlsRow.addView(primaryRefresh.container, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            marginStart = dp(6)
        })
        controlsRow.addView(openAppButton.container, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            marginStart = dp(6)
        })
        expandedSheet.addView(controlsRow, LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(4)
            rightMargin = dp(4)
        })

        // Slim 4-tab segmented glass window bar.
        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = LiquidGlassDrawable(
                LiquidGlassSpec(density = density, cornerRadiusDp = 0f, tint = LiquidGlassTint.WELL, readabilityFrost = true, borderWidthDp = 0.9f)
            )
        }
        val tabDefs = listOf(
            OverlayTab.SCHEDULE to "Lịch",
            OverlayTab.ZONES to "Vùng",
            OverlayTab.TIMER to "Hẹn",
            OverlayTab.BOOKED to "Nhật ký"
        )
        tabDefs.forEachIndexed { index, (tab, title) ->
            val holder = createSelectablePill(
                label = title,
                cornerRadiusDp = 0f,
                heightDp = 30,
                textSizeSp = 11.2f,
                activeTint = LiquidGlassTint.BLUE,
                horizontalPaddingDp = 4
            ) {
                callbacks.onSelectTab(tab)
            }
            tabButtons[tab] = holder
            tabBar.addView(holder.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = dp(4)
            })
        }
        expandedSheet.addView(tabBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            leftMargin = dp(11)
            rightMargin = dp(11)
            bottomMargin = dp(8)
        })

        tabDivider = createDivider()
        expandedSheet.addView(tabDivider)

        // --- Tab Panes inside MaxHeightScrollView ---
        val panesRoot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), dp(8), dp(11), dp(11))
            background = readingFrost(22f)
            clipChildren = false
            clipToPadding = false
        }

        // Pane 1: Lịch (Standard 7-day calendar + 9 two-hour slots).
        paneSchedule = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val dayHeader = createSectionHeader("Ngày đăng ký")
        dayTitleView = dayHeader.row.getChildAt(0) as TextView
        daySummaryView = dayHeader.trailing
        daySummaryView.visibility = View.GONE
        dayAllTogglePill = createSelectablePill(
            label = "Chọn 7 ngày",
            cornerRadiusDp = 0f,
            heightDp = 28,
            textSizeSp = 11f,
            activeTint = LiquidGlassTint.EMERALD,
            horizontalPaddingDp = 9
        ) {
            callbacks.onSelectAllDays()
        }
        dayHeader.row.addView(dayAllTogglePill.view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })
        paneSchedule.addView(dayHeader.row)

        dayGridContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        paneSchedule.addView(dayGridContainer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        dayHelperView = TextView(context).apply {
            text = "Ô sáng: tool tự nhảy theo thứ tự lịch & đặt đủ ca mới qua ngày sau."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(5), 0, 0)
            applyGlassInk(LiquidGlassPalette.INK_MUTED)
        }
        paneSchedule.addView(dayHelperView)

        val shiftHeader = createSectionHeader("Khung giờ")
        shiftTitleView = shiftHeader.row.getChildAt(0) as TextView
        shiftSummaryView = shiftHeader.trailing
        shiftSummaryView.visibility = View.GONE
        editingDayEnablePill = createSelectablePill("✓ Đang bật", 0f, 30, 11f, LiquidGlassTint.EMERALD, horizontalPaddingDp = 9) {
            callbacks.onToggleDay(currentModel.editingDayIso, !currentModel.editingDayEnabled)
        }
        shiftHeader.row.addView(editingDayEnablePill.view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })
        paneSchedule.addView(shiftHeader.row, sectionHeaderMargins())

        val shiftQuickRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        shiftAnyPill = createSelectablePill(
            label = "Mọi ca",
            cornerRadiusDp = 0f,
            heightDp = 30,
            textSizeSp = 11.2f,
            activeTint = LiquidGlassTint.BLUE,
            horizontalPaddingDp = 8
        ) {
            callbacks.onSelectAnyShift()
        }
        shiftAllPill = createSelectablePill(
            label = "Tất cả",
            cornerRadiusDp = 0f,
            heightDp = 30,
            textSizeSp = 11.2f,
            activeTint = LiquidGlassTint.EMERALD,
            horizontalPaddingDp = 8
        ) {
            callbacks.onToggleAllShifts()
        }
        shiftQuickRow.addView(shiftAnyPill.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        shiftQuickRow.addView(shiftAllPill.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(6)
        })
        paneSchedule.addView(shiftQuickRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        shiftGridContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        paneSchedule.addView(shiftGridContainer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        val scheduleActions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        inheritDayPill = createSelectablePill("Dùng giờ chung", 0f, 40, 12f, LiquidGlassTint.BLUE) {
            callbacks.onInheritDaySchedule()
        }
        val copyDayPill = createSelectablePill("Sao chép lịch", 0f, 40, 12f, LiquidGlassTint.BLUE) {
            callbacks.onCopyDaySchedule()
        }
        scheduleActions.addView(inheritDayPill.view, LinearLayout.LayoutParams(0, -2, 1f))
        scheduleActions.addView(copyDayPill.view, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        paneSchedule.addView(scheduleActions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        paneSchedule.addView(TextView(context).apply {
            text = "Sao chép khung giờ này sang các ngày đang bật sáng."
            textSize = 11f
            setPadding(0, dp(5), 0, 0)
            applyGlassInk(LiquidGlassPalette.INK_MUTED)
        })

        // Pane 2: Vùng.
        paneZones = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val zoneHeader = createSectionHeader("Khu vực Giờ vàng")
        zoneSummaryView = zoneHeader.trailing
        zoneDefaultPill = createSelectablePill(
            label = "Mặc định",
            cornerRadiusDp = 0f,
            heightDp = 25,
            textSizeSp = 10.4f,
            activeTint = LiquidGlassTint.BLUE,
            horizontalPaddingDp = 8
        ) {
            callbacks.onClearZones()
        }
        zoneHeader.row.addView(zoneDefaultPill.view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })
        paneZones.addView(zoneHeader.row)

        zoneChipFlow = FlowChipLayout(context, horizontalGapPx = dp(6), verticalGapPx = dp(6)).apply {
            visibility = View.GONE
        }
        paneZones.addView(zoneChipFlow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(7) })

        zoneEmptyHintView = TextView(context).apply {
            text = "Chưa có khu vực đã đồng bộ. Bỏ trống sẽ giữ nguyên khu vực hiện tại."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            applyGlassInk(LiquidGlassPalette.INK_MUTED)
        }
        paneZones.addView(zoneEmptyHintView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        zoneSyncButton = createPillButton(
            GlassIcon.SYNC,
            "Đồng bộ",
            LiquidGlassTint.BLUE,
            textSizeSp = 11.2f,
            horizontalPaddingDp = 11,
            iconSizeDp = 13
        ) {
            callbacks.onSyncZonesClick()
        }
        paneZones.addView(zoneSyncButton.container, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(34)
        ).apply { topMargin = dp(8) })

        // Pane 3: Hẹn & Nhịp.
        paneTimer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(12))
        }
        val scheduleHeader = createSectionHeader("Hẹn giờ tự chạy")
        scheduleTimeSummaryView = scheduleHeader.trailing
        scheduleSwitchPill = createSelectablePill(
            label = "Tắt",
            cornerRadiusDp = 0f,
            heightDp = 25,
            textSizeSp = 10.5f,
            activeTint = LiquidGlassTint.AMBER,
            horizontalPaddingDp = 9
        ) {
            callbacks.onToggleScheduledStart(!currentModel.scheduledStartEnabled)
        }
        scheduleHeader.row.addView(scheduleSwitchPill.view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) })
        paneTimer.addView(scheduleHeader.row)

        scheduleDateRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        paneTimer.addView(scheduleDateRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        val timeSteppersRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val hourStepper = createMinuteStepper("Giờ") { delta ->
            callbacks.onAdjustScheduledTime(delta * 60)
        }
        val minuteStepper = createMinuteStepper("Phút") { delta ->
            callbacks.onAdjustScheduledTime(delta)
        }
        hourValueView = hourStepper.value
        minuteValueView = minuteStepper.value
        timeSteppersRow.addView(hourStepper.container, LinearLayout.LayoutParams(0, dp(32), 1f))
        timeSteppersRow.addView(minuteStepper.container, LinearLayout.LayoutParams(0, dp(32), 1f).apply {
            marginStart = dp(6)
        })
        paneTimer.addView(timeSteppersRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        val quickMinuteRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        listOf(-5 to "−5p", -1 to "−1p", 1 to "+1p", 5 to "+5p").forEachIndexed { idx, (delta, label) ->
            val chip = createSelectablePill(
                label = label,
                cornerRadiusDp = 12f,
                heightDp = 27,
                textSizeSp = 10.6f,
                activeTint = LiquidGlassTint.WELL
            ) {
                callbacks.onAdjustScheduledTime(delta)
            }
            chip.update(selected = false, enabled = true)
            quickMinuteRow.addView(chip.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = dp(5)
            })
        }
        paneTimer.addView(quickMinuteRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(5) })

        scheduleHintView = TextView(context).apply {
            text = "Bấm Bắt đầu để đếm ngược tới giờ hẹn"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            applyGlassInk(LiquidGlassPalette.INK_MUTED)
        }
        paneTimer.addView(scheduleHintView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        rapidToggle = createSelectablePill("Tải nhanh", 0f, 40, 12f, LiquidGlassTint.BLUE) {
            callbacks.onRapidRefreshToggle(!currentModel.rapidRefreshEnabled)
        }
        rapidInterval = createSelectablePill("800 ms", 0f, 40, 12f, LiquidGlassTint.WELL) { callbacks.onEditRapidRefresh() }
        val rapidRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        rapidRow.addView(rapidToggle.view, LinearLayout.LayoutParams(0, dp(40), 1f))
        rapidRow.addView(rapidInterval.view, LinearLayout.LayoutParams(0, dp(40), 1f))
        paneTimer.addView(rapidRow, sectionHeaderMargins())
        val cadenceHeader = createSectionHeader("Nhịp cũ (khi tắt tải nhanh)")
        cadenceSummaryView = cadenceHeader.trailing
        paneTimer.addView(cadenceHeader.row, sectionHeaderMargins())

        val presetRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val presets = AppSettings.HEALTHY_REFRESH_PRESETS
        presetHolders = presets.mapIndexed { index, (minM, maxM) ->
            val holder = createSelectablePill(
                label = "$minM–${maxM}p",
                cornerRadiusDp = 14f,
                heightDp = 30,
                textSizeSp = 11.2f,
                activeTint = LiquidGlassTint.BLUE
            ) {
                callbacks.onRefreshRangeChange(minM, maxM)
            }
            presetRow.addView(holder.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = dp(6)
            })
            (minM to maxM) to holder
        }
        paneTimer.addView(presetRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        val stepperRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val minStepper = createMinuteStepper("Từ") { delta ->
            val lo = currentModel.minAllowedMinutes
            val hi = currentModel.maxAllowedMinutes
            val nextMin = (currentModel.minRefreshMinutes + delta).coerceIn(lo, hi)
            val nextMax = maxOf(nextMin, currentModel.maxRefreshMinutes).coerceIn(lo, hi)
            callbacks.onRefreshRangeChange(nextMin, nextMax)
        }
        val maxStepper = createMinuteStepper("Đến") { delta ->
            val lo = currentModel.minAllowedMinutes
            val hi = currentModel.maxAllowedMinutes
            val nextMax = (currentModel.maxRefreshMinutes + delta).coerceIn(lo, hi)
            val nextMin = minOf(currentModel.minRefreshMinutes, nextMax).coerceIn(lo, hi)
            callbacks.onRefreshRangeChange(nextMin, nextMax)
        }
        minMinusBtn = minStepper.minus
        minValueView = minStepper.value
        minPlusBtn = minStepper.plus
        maxMinusBtn = maxStepper.minus
        maxValueView = maxStepper.value
        maxPlusBtn = maxStepper.plus
        stepperRow.addView(minStepper.container, LinearLayout.LayoutParams(0, dp(31), 1f))
        stepperRow.addView(maxStepper.container, LinearLayout.LayoutParams(0, dp(31), 1f).apply {
            marginStart = dp(6)
        })
        paneTimer.addView(stepperRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        val cadenceHint = TextView(context).apply {
            text = "Lỗi tải sẽ tự nạp lại tới khi hết lỗi"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            applyGlassInk(LiquidGlassPalette.INK_MUTED)
        }
        paneTimer.addView(cadenceHint, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        val safetyRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        autoCancelPill = createSelectablePill(
            label = "Tự hủy sai giờ/vùng",
            cornerRadiusDp = 0f,
            heightDp = 32,
            textSizeSp = 10.6f,
            activeTint = LiquidGlassTint.ROSE,
            horizontalPaddingDp = 6
        ) {
            callbacks.onToggleAutoCancelWrongShift(!currentModel.autoCancelWrongShift)
        }
        dryRunPill = createSelectablePill(
            label = "Mô phỏng",
            cornerRadiusDp = 0f,
            heightDp = 32,
            textSizeSp = 10.6f,
            activeTint = LiquidGlassTint.BLUE,
            horizontalPaddingDp = 6
        ) {
            callbacks.onToggleDryRun(!currentModel.dryRunMode)
        }
        safetyRow.addView(autoCancelPill.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f))
        safetyRow.addView(dryRunPill.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f).apply {
            marginStart = dp(6)
        })
        paneTimer.addView(safetyRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(9) })

        val utilityRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        timerSyncPill = createPillButton(
            GlassIcon.SYNC,
            "Đồng bộ",
            LiquidGlassTint.WELL,
            textSizeSp = 10.6f,
            horizontalPaddingDp = 8,
            iconSizeDp = 13
        ) {
            callbacks.onSyncZonesClick()
        }
        bankingPill = createPillButton(
            GlassIcon.SHIELD,
            "Ngân hàng",
            LiquidGlassTint.WELL,
            textSizeSp = 10.6f,
            horizontalPaddingDp = 8,
            iconSizeDp = 13
        ) {
            callbacks.onBankingModeClick()
        }
        utilityRow.addView(timerSyncPill.container, LinearLayout.LayoutParams(0, dp(32), 0.95f))
        utilityRow.addView(bankingPill.container, LinearLayout.LayoutParams(0, dp(32), 1.05f).apply {
            marginStart = dp(6)
        })
        paneTimer.addView(utilityRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        // Pane 4: Đã đặt (strictly `T2 • dd/MM • HH:mm–HH:mm` + two-tap `Hủy`).
        paneBooked = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        bookedEmptyView = TextView(context).apply {
            text = "Chưa có ca đã đăng ký"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(14), dp(10), dp(14))
            background = LiquidGlassDrawable(
                LiquidGlassSpec(density = density, cornerRadiusDp = 16f, tint = LiquidGlassTint.WELL, borderWidthDp = 0.9f)
            )
            applyGlassInk(LiquidGlassPalette.INK_MUTED)
        }
        bookedListContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        paneBooked.addView(bookedEmptyView)
        paneBooked.addView(bookedListContainer)
        paneBooked.addView(createSectionHeader("Sự kiện gần đây").row, sectionHeaderMargins())
        eventLogView = TextView(context).apply {
            text = "Chưa có sự kiện"
            textSize = 12f
            setLineSpacing(dpF(3f), 1f)
            applyGlassInk(LiquidGlassPalette.INK_SECONDARY)
            setPadding(dp(8), dp(5), dp(8), dp(8))
        }
        paneBooked.addView(eventLogView)

        panesRoot.addView(paneSchedule)
        panesRoot.addView(paneZones)
        panesRoot.addView(paneTimer)
        panesRoot.addView(paneBooked)

        scrollView = MaxHeightScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isFillViewport = false
            addView(panesRoot, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        expandedSheet.addView(scrollView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(4); rightMargin = dp(4); bottomMargin = dp(4) })

        root.addView(collapsedCapsule, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(expandedSheet, FrameLayout.LayoutParams(
            dp(320),
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        activeSurface = collapsedCapsule
    }

    private fun readingFrost(radiusDp: Float) = LiquidGlassDrawable(LiquidGlassSpec(
        density = density, cornerRadiusDp = radiusDp, tint = LiquidGlassTint.WELL,
        readabilityFrost = true, borderWidthDp = 0.65f, insetPaddingDp = 1f
    ))

    fun visibleSurfaceView(): View = activeSurface

    fun updateViewport(viewport: UsableViewport) {
        val targetSheetWidth = (viewport.widthPx - dp(24)).coerceIn(dp(264), dp(330))
        val sheetParams = expandedSheet.layoutParams
        if (sheetParams != null && sheetParams.width != targetSheetWidth) {
            sheetParams.width = targetSheetWidth
            expandedSheet.layoutParams = sheetParams
        }
        val reservedHeaderAndMargin = dp(138) + shadowMarginPx * 2
        val maxBodyHeight = ((viewport.heightPx * 0.62f).toInt() - reservedHeaderAndMargin).coerceAtLeast(dp(120))
        scrollView.maxHeightPx = maxBodyHeight
    }

    fun estimateSurfaceSize(expanded: Boolean, viewport: UsableViewport): Pair<Int, Int> {
        updateViewport(viewport)
        val widthSpec = if (expanded) {
            View.MeasureSpec.makeMeasureSpec(expandedSheet.layoutParams.width, View.MeasureSpec.EXACTLY)
        } else {
            View.MeasureSpec.makeMeasureSpec(viewport.widthPx, View.MeasureSpec.AT_MOST)
        }
        val heightSpec = View.MeasureSpec.makeMeasureSpec(viewport.heightPx, View.MeasureSpec.AT_MOST)
        val target = if (expanded) expandedSheet else collapsedCapsule
        target.measure(widthSpec, heightSpec)
        return (target.measuredWidth + shadowMarginPx * 2) to (target.measuredHeight + shadowMarginPx * 2)
    }

    fun render(model: OverlayUiModel, anchorRightEdge: Boolean = false) {
        val expandedChanged = !hasRenderedOnce || model.expanded != lastExpanded
        currentModel = model
        lastExpanded = model.expanded

        if (expandedChanged) {
            applyExpandedVisibility(model.expanded, animate = hasRenderedOnce, anchorRightEdge = anchorRightEdge)
        }
        hasRenderedOnce = true

        renderStatusChrome(model)
        renderWrongShiftBanner(model.wrongShiftBanner)
        renderPrimaryControls(model)
        renderTabBar(model)
        renderActivePane(model)
    }

    fun destroy() {
        collapsedCapsule.animate().cancel()
        expandedSheet.animate().cancel()
        stopPulse()
        lastRenderedZones = null
        lastRenderedBooked = null
        lastShiftIds = emptyList()
        lastDayKeys = emptyList()
        lastScheduleDateKeys = emptyList()
        shiftHolders.clear()
        dayHolders.clear()
        scheduleDateHolders.clear()
    }

    private fun applyExpandedVisibility(expanded: Boolean, animate: Boolean, anchorRightEdge: Boolean) {
        collapsedCapsule.animate().cancel()
        expandedSheet.animate().cancel()
        val incoming = if (expanded) expandedSheet else collapsedCapsule
        val outgoing = if (expanded) collapsedCapsule else expandedSheet
        outgoing.visibility = View.GONE
        incoming.visibility = View.VISIBLE
        activeSurface = incoming

        if (!animate) {
            incoming.alpha = 1f
            incoming.scaleX = 1f
            incoming.scaleY = 1f
            return
        }
        incoming.alpha = 0f
        incoming.scaleX = if (expanded) 0.91f else 0.94f
        incoming.scaleY = if (expanded) 0.88f else 0.94f
        incoming.post {
            if (activeSurface !== incoming || !incoming.isAttachedToWindow) return@post
            incoming.pivotX = if (anchorRightEdge) incoming.width.toFloat() else incoming.width * 0.18f
            incoming.pivotY = 0f
            incoming.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180L)
                .setInterpolator(DecelerateInterpolator(1.8f))
                .start()
        }
    }

    private fun renderStatusChrome(model: OverlayUiModel) {
        dailyProgressView.text = model.dailyProgress
        dailyProgressView.contentDescription = "Tiến độ ca trong ngày: ${model.dailyProgress}"
        val dotColor = when (model.statusTone) {
            OverlayStatusTone.RUNNING -> LiquidGlassPalette.STATUS_RUNNING
            OverlayStatusTone.SCHEDULED_WAIT -> LiquidGlassPalette.STATUS_SCHEDULED
            OverlayStatusTone.NAVIGATING -> LiquidGlassPalette.STATUS_NAVIGATING
            OverlayStatusTone.CANCELING -> LiquidGlassPalette.STATUS_ERROR
            OverlayStatusTone.PAUSED -> LiquidGlassPalette.STATUS_PAUSED
            OverlayStatusTone.ERROR_RETRYING, OverlayStatusTone.ERROR -> LiquidGlassPalette.STATUS_ERROR
            OverlayStatusTone.IDLE -> LiquidGlassPalette.STATUS_IDLE
        }
        val pulseDuration = when (model.statusTone) {
            OverlayStatusTone.ERROR_RETRYING -> 620L
            OverlayStatusTone.CANCELING -> 760L
            OverlayStatusTone.SCHEDULED_WAIT -> 1_350L
            OverlayStatusTone.NAVIGATING -> 1_050L
            OverlayStatusTone.RUNNING -> 1_650L
            OverlayStatusTone.IDLE, OverlayStatusTone.PAUSED, OverlayStatusTone.ERROR -> 0L
        }
        val secondaryPulseColor = if (model.statusTone == OverlayStatusTone.ERROR_RETRYING) {
            LiquidGlassPalette.STATUS_PAUSED
        } else {
            null
        }
        updatePulse(pulseDuration, dotColor, secondaryPulseColor)

        dryRunBadge.visibility = if (model.dryRunMode) View.VISIBLE else View.GONE
        statusLineView.text = model.statusLine
        val statusTextColor = when (model.statusTone) {
            OverlayStatusTone.ERROR_RETRYING, OverlayStatusTone.ERROR, OverlayStatusTone.CANCELING -> 0xFFB91C1C.toInt()
            OverlayStatusTone.SCHEDULED_WAIT -> 0xFF6D28D9.toInt()
            OverlayStatusTone.PAUSED -> 0xFFB45309.toInt()
            else -> LiquidGlassPalette.INK_SECONDARY
        }
        statusLineView.applyGlassInk(statusTextColor)

        val ctx = model.contextLine?.takeIf(String::isNotBlank)
        contextLineView.visibility = if (ctx != null) View.VISIBLE else View.GONE
        if (ctx != null) {
            contextLineView.text = ctx
        }
    }

    private fun renderWrongShiftBanner(banner: WrongShiftBannerUiModel?) {
        if (banner == null) {
            wrongShiftBar.visibility = View.GONE
            return
        }
        wrongShiftBar.visibility = View.VISIBLE
        wrongShiftTextView.text = banner.summaryText
        wrongShiftCancelPill.update(selected = true, enabled = banner.canCancel && !currentModel.isCanceling)
        wrongShiftDismissPill.update(selected = false, enabled = !currentModel.isCanceling)
    }

    private fun renderPrimaryControls(model: OverlayUiModel) {
        when {
            model.canPause && model.isErrorRetrying -> {
                collapsedPlayPause.update(
                    icon = GlassIcon.PAUSE,
                    tint = LiquidGlassTint.ROSE,
                    iconColor = LiquidGlassPalette.INK_ON_JEWEL,
                    haloColor = Color.TRANSPARENT,
                    enabled = true,
                    description = "Tạm dừng"
                )
                primaryPlayPause.update(
                    icon = GlassIcon.PAUSE,
                    label = "Tạm dừng",
                    tint = LiquidGlassTint.ROSE,
                    enabled = true
                )
            }
            model.canPause && model.canStartNow -> {
                collapsedPlayPause.update(
                    icon = GlassIcon.PAUSE,
                    tint = LiquidGlassTint.AMBER,
                    iconColor = LiquidGlassPalette.INK_ON_JEWEL,
                    haloColor = Color.TRANSPARENT,
                    enabled = true,
                    description = "Tạm dừng"
                )
                primaryPlayPause.update(
                    icon = GlassIcon.PAUSE,
                    label = "Tạm dừng",
                    tint = LiquidGlassTint.AMBER,
                    enabled = true
                )
            }
            model.canPause -> {
                collapsedPlayPause.update(
                    icon = GlassIcon.PAUSE,
                    tint = LiquidGlassTint.EMERALD,
                    iconColor = LiquidGlassPalette.INK_ON_JEWEL,
                    haloColor = Color.TRANSPARENT,
                    enabled = true,
                    description = "Tạm dừng"
                )
                primaryPlayPause.update(
                    icon = GlassIcon.PAUSE,
                    label = "Tạm dừng",
                    tint = LiquidGlassTint.ROSE,
                    enabled = true
                )
            }
            model.isPaused -> {
                collapsedPlayPause.update(
                    icon = GlassIcon.PLAY,
                    tint = LiquidGlassTint.AMBER,
                    iconColor = LiquidGlassPalette.INK_ON_JEWEL,
                    haloColor = Color.TRANSPARENT,
                    enabled = model.canStart,
                    description = "Tiếp tục"
                )
                primaryPlayPause.update(
                    icon = GlassIcon.PLAY,
                    label = "Tiếp tục",
                    tint = LiquidGlassTint.AMBER,
                    enabled = model.canStart
                )
            }
            else -> {
                collapsedPlayPause.update(
                    icon = GlassIcon.PLAY,
                    tint = LiquidGlassTint.CLEAR,
                    iconColor = if (model.canStart) 0xFF15803D.toInt() else LiquidGlassPalette.INK_DISABLED,
                    haloColor = LiquidGlassPalette.INK_HALO_LIGHT,
                    enabled = model.canStart,
                    description = "Chạy"
                )
                primaryPlayPause.update(
                    icon = GlassIcon.PLAY,
                    label = "Bắt đầu",
                    tint = LiquidGlassTint.EMERALD,
                    enabled = model.canStart
                )
            }
        }

        primaryStartNow.container.visibility = if (model.canStartNow) View.VISIBLE else View.GONE
        primaryStartNow.update(
            icon = GlassIcon.PLAY,
            label = "Chạy ngay",
            tint = LiquidGlassTint.BLUE,
            enabled = model.canStartNow
        )

        collapsedStop.update(
            icon = GlassIcon.STOP,
            tint = LiquidGlassTint.CLEAR,
            iconColor = if (model.canStop) 0xFFDC2626.toInt() else LiquidGlassPalette.INK_DISABLED,
            haloColor = if (model.canStop) LiquidGlassPalette.INK_HALO_LIGHT else Color.TRANSPARENT,
            enabled = model.canStop,
            description = "Dừng"
        )
        primaryStop.update(
            icon = GlassIcon.STOP,
            tint = if (model.canStop) LiquidGlassTint.ROSE else LiquidGlassTint.WELL,
            iconColor = if (model.canStop) LiquidGlassPalette.INK_ON_JEWEL else LiquidGlassPalette.INK_DISABLED,
            haloColor = Color.TRANSPARENT,
            enabled = model.canStop,
            description = "Dừng"
        )

        val refreshTint = when {
            model.isErrorRetrying && model.canManualRefresh -> LiquidGlassTint.ROSE
            model.canManualRefresh -> LiquidGlassTint.BLUE
            else -> LiquidGlassTint.WELL
        }
        val refreshIconColor = if (refreshTint == LiquidGlassTint.WELL) {
            LiquidGlassPalette.INK_DISABLED
        } else {
            LiquidGlassPalette.INK_ON_JEWEL
        }
        primaryRefresh.update(
            icon = GlassIcon.REFRESH,
            tint = refreshTint,
            iconColor = refreshIconColor,
            haloColor = Color.TRANSPARENT,
            enabled = model.canManualRefresh,
            description = if (model.isErrorRetrying) "Thử lại tải lịch" else "Tải lại lịch"
        )
    }

    private fun renderTabBar(model: OverlayUiModel) {
        val bookedBadge = "Nhật ký"
        tabButtons[OverlayTab.SCHEDULE]?.update(label = "Lịch", selected = model.activeTab == OverlayTab.SCHEDULE, enabled = true)
        tabButtons[OverlayTab.ZONES]?.update(label = "Vùng", selected = model.activeTab == OverlayTab.ZONES, enabled = true)
        tabButtons[OverlayTab.TIMER]?.update(label = "Hẹn", selected = model.activeTab == OverlayTab.TIMER, enabled = true)
        tabButtons[OverlayTab.BOOKED]?.update(label = bookedBadge, selected = model.activeTab == OverlayTab.BOOKED, enabled = true)

        val hasOpenTab = model.activeTab != null
        tabDivider.visibility = if (hasOpenTab) View.VISIBLE else View.GONE
        scrollView.visibility = if (hasOpenTab) View.VISIBLE else View.GONE
        paneSchedule.visibility = if (model.activeTab == OverlayTab.SCHEDULE) View.VISIBLE else View.GONE
        paneZones.visibility = if (model.activeTab == OverlayTab.ZONES) View.VISIBLE else View.GONE
        paneTimer.visibility = if (model.activeTab == OverlayTab.TIMER) View.VISIBLE else View.GONE
        paneBooked.visibility = if (model.activeTab == OverlayTab.BOOKED) View.VISIBLE else View.GONE
    }

    private fun renderActivePane(model: OverlayUiModel) {
        renderDays(model.upcomingDays, model.anyDaySelected)
        val activeDay = model.upcomingDays.firstOrNull { it.dayOfWeekIso == model.editingDayIso }
        val dayLabel = activeDay?.let { "${it.shortLabel} (${it.dayMonthLabel})" } ?: "Ngày"
        dayTitleView.text = if (model.anyDaySelected) "Ngày đăng ký" else "Ngày đăng ký (${model.upcomingDays.count { it.selected }}/7)"
        shiftTitleView.text = "Khung giờ • $dayLabel"
        editingDayEnablePill.update(
            label = if (model.editingDayEnabled) "✓ Đang bật" else "Đang tắt",
            selected = model.editingDayEnabled,
            enabled = true
        )
        editingDayEnablePill.view.contentDescription = "Bật tắt $dayLabel"
        inheritDayPill.update(label = if (model.inheritedSchedule) "✓ Giờ chung" else "Dùng giờ chung", selected = model.inheritedSchedule, enabled = true)
        renderShifts(model.shifts, model.anyShiftSelected)
        renderZones(model.zones, model.anyZoneSelected, model.selectedZoneCount, model.isSyncing)
        renderTimerAndUtilities(model)
        renderBookedRecords(model.bookedRecords, model.isCanceling)
        if (model.recentEvents != lastRenderedEvents) {
            lastRenderedEvents = model.recentEvents
            eventLogView.text = if (model.recentEvents.isEmpty()) "Chưa có sự kiện" else model.recentEvents.joinToString("\n\n")
        }
    }

    private fun renderDays(days: List<DayChipUiModel>, anyDaySelected: Boolean) {
        val keys = days.map { "${it.dayOfWeekIso}:${it.dayMonthLabel}" }
        if (keys != lastDayKeys) {
            lastDayKeys = keys
            dayHolders.clear()
            dayGridContainer.removeAllViews()
            days.chunked(4).forEachIndexed { rowIndex, rowItems ->
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                for (colIndex in 0 until 4) {
                    val item = rowItems.getOrNull(colIndex)
                    val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIndex > 0) marginStart = dp(5)
                    }
                    if (item != null) {
                        val globalIndex = rowIndex * 4 + colIndex
                        val holder = createDayPill(item.shortLabel, item.dayMonthLabel) {
                            val latest = currentModel.upcomingDays.getOrNull(globalIndex) ?: item
                            callbacks.onTapCalendarDay(latest.dayOfWeekIso)
                        }
                        dayHolders += holder
                        row.addView(holder.container, params)
                    } else {
                        row.addView(View(context), params)
                    }
                }
                dayGridContainer.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIndex > 0) topMargin = dp(5)
                })
            }
        }
        days.forEachIndexed { index, day ->
            dayHolders.getOrNull(index)?.update(
                day = day,
                editing = day.dayOfWeekIso == currentModel.editingDayIso,
                isToday = index == 0
            )
        }
        val selectedCount = days.count { it.selected }
        val allSevenSelected = days.isNotEmpty() && selectedCount == days.size
        dayAllTogglePill.update(
            label = if (allSevenSelected) "Bỏ chọn ngày" else "Chọn 7 ngày",
            selected = allSevenSelected,
            enabled = true
        )
        dayHelperView.text = if (anyDaySelected) {
            "Chưa bật ngày nào: tool canh ngay ngày đang mở trên Grab."
        } else {
            "Ô sáng: tool tự nhảy theo thứ tự lịch & đặt đủ ca mới qua ngày sau."
        }
    }

    private fun renderShifts(shifts: List<ShiftChipUiModel>, anyShiftSelected: Boolean) {
        val ids = shifts.map { it.id }
        if (ids != lastShiftIds) {
            lastShiftIds = ids
            shiftHolders.clear()
            shiftGridContainer.removeAllViews()
            shifts.chunked(3).forEachIndexed { rowIndex, rowItems ->
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                for (colIndex in 0 until 3) {
                    val item = rowItems.getOrNull(colIndex)
                    val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIndex > 0) marginStart = dp(6)
                    }
                    if (item != null) {
                        val holder = createSelectablePill(
                            label = item.shortLabel,
                            cornerRadiusDp = 14f,
                            heightDp = 31,
                            textSizeSp = 11.4f,
                            activeTint = LiquidGlassTint.EMERALD
                        ) {
                            val latest = currentModel.shifts.firstOrNull { it.id == item.id }
                            callbacks.onToggleShift(item.id, !(latest?.selected ?: false))
                        }
                        holder.view.contentDescription = item.contentDescription
                        shiftHolders[item.id] = holder
                        row.addView(holder.view, params)
                    } else {
                        row.addView(View(context), params)
                    }
                }
                shiftGridContainer.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIndex > 0) topMargin = dp(5)
                })
            }
        }
        var selectedCount = 0
        shifts.forEach { shift ->
            if (shift.selected) selectedCount++
            shiftHolders[shift.id]?.update(label = shift.shortLabel, selected = shift.selected, enabled = true)
        }
        shiftSummaryView.text = ""
        shiftAnyPill.update(selected = anyShiftSelected, enabled = true)
        val allSelected = shifts.isNotEmpty() && selectedCount == shifts.size
        shiftAllPill.update(label = if (allSelected) "Bỏ hết" else "Tất cả", selected = allSelected, enabled = true)
    }

    private fun renderZones(
        zones: List<ZoneChipUiModel>,
        anyZoneSelected: Boolean,
        selectedZoneCount: Int,
        isSyncing: Boolean
    ) {
        zoneSyncButton.update(
            icon = GlassIcon.SYNC,
            label = if (isSyncing) "Đang đồng bộ…" else "Đồng bộ",
            tint = LiquidGlassTint.BLUE,
            enabled = !isSyncing
        )
        zoneSummaryView.text = if (anyZoneSelected) "Mặc định" else "$selectedZoneCount đã chọn"
        zoneDefaultPill.update(selected = anyZoneSelected, enabled = true)

        if (zones == lastRenderedZones) return
        lastRenderedZones = zones

        if (zones.isEmpty()) {
            zoneEmptyHintView.visibility = View.VISIBLE
            zoneChipFlow.visibility = View.GONE
            zoneChipFlow.removeAllViews()
            return
        }
        zoneEmptyHintView.visibility = View.GONE
        zoneChipFlow.visibility = View.VISIBLE
        zoneChipFlow.removeAllViews()

        zones.forEach { zone ->
            val enabled = zone.available || zone.selected
            val display = if (zone.available) zone.label else "${zone.label} (ẩn)"
            val holder = createSelectablePill(
                label = display,
                cornerRadiusDp = 0f,
                heightDp = 30,
                textSizeSp = 11f,
                activeTint = LiquidGlassTint.EMERALD,
                horizontalPaddingDp = 10
            ) {
                callbacks.onToggleZone(zone.id, !zone.selected)
            }
            holder.view.maxWidth = dp(264)
            holder.update(label = display, selected = zone.selected, enabled = enabled)
            zoneChipFlow.addView(holder.view)
        }
    }

    private fun renderTimerAndUtilities(model: OverlayUiModel) {
        rapidToggle.update(label = if (model.rapidRefreshEnabled) "✓ Tải nhanh" else "Tải nhanh", selected = model.rapidRefreshEnabled, enabled = true)
        rapidInterval.update(label = "${model.rapidRefreshIntervalMs} ms", selected = false, enabled = true)
        scheduleSwitchPill.update(
            label = if (model.scheduledStartEnabled) "Bật" else "Tắt",
            selected = model.scheduledStartEnabled,
            enabled = true
        )
        val hhmm = String.format(Locale.ROOT, "%02d:%02d", model.scheduledHour, model.scheduledMinute)
        val today = LocalDate.now()
        val dateText = when (model.selectedScheduledDateIso) {
            today -> "Hôm nay"
            today.plusDays(1) -> "Ngày mai"
            else -> model.scheduledDateOptions.firstOrNull {
                parseUpcomingDate(it, today) == model.selectedScheduledDateIso
            }?.let { "${it.shortLabel} ${it.dayMonthLabel}" } ?: model.selectedScheduledDateIso.toString()
        }
        scheduleTimeSummaryView.text = if (model.scheduledStartEnabled) "$hhmm • $dateText" else "Chạy ngay"
        hourValueView.text = String.format(Locale.ROOT, "%02d", model.scheduledHour)
        minuteValueView.text = String.format(Locale.ROOT, "%02d", model.scheduledMinute)

        val dateKeys = model.scheduledDateOptions.map { "${it.dayOfWeekIso}:${it.dayMonthLabel}" }
        if (dateKeys != lastScheduleDateKeys) {
            lastScheduleDateKeys = dateKeys
            scheduleDateHolders.clear()
            scheduleDateRow.removeAllViews()
            model.scheduledDateOptions.forEachIndexed { idx, option ->
                val optionDate = today.plusDays(idx.toLong())
                val caption = when (idx) {
                    0 -> "Hôm nay"
                    1 -> "Ngày mai"
                    else -> "${option.shortLabel} ${option.dayMonthLabel}"
                }
                val holder = createSelectablePill(
                    label = caption,
                    cornerRadiusDp = 12f,
                    heightDp = 28,
                    textSizeSp = 10.6f,
                    activeTint = LiquidGlassTint.AMBER,
                    horizontalPaddingDp = 4
                ) {
                    callbacks.onSelectScheduledDate(optionDate)
                }
                scheduleDateHolders += holder
                scheduleDateRow.addView(holder.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(5)
                })
            }
        }
        model.scheduledDateOptions.forEachIndexed { idx, _ ->
            val optionDate = today.plusDays(idx.toLong())
            scheduleDateHolders.getOrNull(idx)?.update(
                selected = optionDate == model.selectedScheduledDateIso,
                enabled = true
            )
        }

        val targetInstant = model.selectedScheduledDateIso
            .atTime(LocalTime.of(model.scheduledHour, model.scheduledMinute))
            .atZone(ZoneId.systemDefault())
            .toInstant()
        val isPastTime = targetInstant.isBefore(Instant.now())
        scheduleHintView.text = when {
            model.scheduledStartEnabled && isPastTime -> "Giờ hẹn đã qua • chạm + để chỉnh tương lai"
            model.scheduledStartEnabled -> "Đếm ngược tới $hhmm ($dateText) khi bấm Bắt đầu"
            else -> "Tắt: Bắt đầu sẽ mở Grab ngay lập tức"
        }

        cadenceSummaryView.text = if (model.minRefreshMinutes == model.maxRefreshMinutes) {
            "${model.minRefreshMinutes} phút"
        } else {
            "${model.minRefreshMinutes}–${model.maxRefreshMinutes} phút"
        }
        presetHolders.forEach { (range, holder) ->
            val active = model.minRefreshMinutes == range.first && model.maxRefreshMinutes == range.second
            holder.update(selected = active, enabled = true)
        }
        minValueView.text = "${model.minRefreshMinutes}p"
        maxValueView.text = "${model.maxRefreshMinutes}p"
        updateStepperButton(minMinusBtn, model.minRefreshMinutes > model.minAllowedMinutes)
        updateStepperButton(minPlusBtn, model.minRefreshMinutes < model.maxAllowedMinutes)
        updateStepperButton(maxMinusBtn, model.maxRefreshMinutes > model.minAllowedMinutes)
        updateStepperButton(maxPlusBtn, model.maxRefreshMinutes < model.maxAllowedMinutes)

        autoCancelPill.update(selected = model.autoCancelWrongShift, enabled = true)
        dryRunPill.update(selected = model.dryRunMode, enabled = true)
        timerSyncPill.update(
            icon = GlassIcon.SYNC,
            label = if (model.isSyncing) "Đang bộ…" else "Đồng bộ",
            tint = LiquidGlassTint.WELL,
            enabled = !model.isSyncing
        )
        bankingPill.update(
            icon = GlassIcon.SHIELD,
            label = if (model.bankingConfirmPending) "Xác nhận tắt" else "Ngân hàng",
            tint = if (model.bankingConfirmPending) LiquidGlassTint.ROSE else LiquidGlassTint.WELL,
            enabled = true
        )
    }

    private fun renderBookedRecords(records: List<BookedRecordUiModel>, isCanceling: Boolean) {
        val signature = records
        if (signature == lastRenderedBooked && bookedListContainer.childCount == records.size) {
            for (i in 0 until bookedListContainer.childCount) {
                val row = bookedListContainer.getChildAt(i) as? LinearLayout ?: continue
                val btn = row.getChildAt(1) as? TextView ?: continue
                btn.isEnabled = records.getOrNull(i)?.canCancel == true && !isCanceling
            }
            return
        }
        lastRenderedBooked = signature

        if (records.isEmpty()) {
            bookedEmptyView.visibility = View.VISIBLE
            bookedListContainer.visibility = View.GONE
            bookedListContainer.removeAllViews()
            return
        }
        bookedEmptyView.visibility = View.GONE
        bookedListContainer.visibility = View.VISIBLE
        bookedListContainer.removeAllViews()

        records.forEachIndexed { index, record ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(7), dp(6))
                background = LiquidGlassDrawable(
                    LiquidGlassSpec(density = density, cornerRadiusDp = 14f, tint = LiquidGlassTint.WELL, borderWidthDp = 0.85f)
                )
            }
            val lineView = TextView(context).apply {
                text = record.displayLine
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                applyGlassInk(LiquidGlassPalette.INK_PRIMARY)
            }
            val cancelBtn = createSelectablePill(
                label = if (record.cancelConfirmPending) "Xác nhận" else "Hủy",
                cornerRadiusDp = 0f,
                heightDp = 26,
                textSizeSp = 10.5f,
                activeTint = LiquidGlassTint.ROSE,
                horizontalPaddingDp = 9
            ) {
                callbacks.onCancelBookedRecordClick(record.id)
            }
            cancelBtn.update(
                label = if (record.cancelConfirmPending) "Xác nhận" else "Hủy",
                selected = record.cancelConfirmPending,
                enabled = record.canCancel && !isCanceling
            )
            row.addView(lineView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })
            row.addView(cancelBtn.view, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            bookedListContainer.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index > 0) topMargin = dp(5)
            })
        }
    }

    private fun parseUpcomingDate(option: DayChipUiModel, today: LocalDate): LocalDate {
        val offset = currentModel.scheduledDateOptions.indexOf(option).takeIf { it >= 0 } ?: 0
        return today.plusDays(offset.toLong())
    }

    private fun updatePulse(durationMs: Long, primaryColor: Int, secondaryColor: Int?) {
        if (durationMs <= 0L) {
            stopPulse()
            collapsedDotDrawable.setStatusColor(primaryColor)
            expandedDotDrawable.setStatusColor(primaryColor)
            collapsedDotDrawable.setPulseFraction(0f)
            expandedDotDrawable.setPulseFraction(0f)
            return
        }
        if (pulseAnimator?.isRunning == true &&
            currentPulseDurationMs == durationMs &&
            currentPulsePrimaryColor == primaryColor &&
            currentPulseSecondaryColor == secondaryColor
        ) {
            return
        }
        stopPulse()
        currentPulseDurationMs = durationMs
        currentPulsePrimaryColor = primaryColor
        currentPulseSecondaryColor = secondaryColor
        collapsedDotDrawable.setStatusColor(primaryColor)
        expandedDotDrawable.setStatusColor(primaryColor)
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { animator ->
                val value = animator.animatedValue as Float
                if (secondaryColor != null) {
                    val blended = argbEvaluator.evaluate(value, primaryColor, secondaryColor) as Int
                    collapsedDotDrawable.setStatusColor(blended)
                    expandedDotDrawable.setStatusColor(blended)
                }
                collapsedDotDrawable.setPulseFraction(value)
                expandedDotDrawable.setPulseFraction(value)
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        currentPulseDurationMs = 0L
        currentPulsePrimaryColor = 0
        currentPulseSecondaryColor = null
    }

    private fun createDayPill(shortLabel: String, dayMonthLabel: String, onClick: () -> Unit): DayPillHolder {
        val bgSpec = LiquidGlassSpec(
            density = density,
            cornerRadiusDp = 12f,
            tint = LiquidGlassTint.WELL,
            readabilityFrost = true,
            borderWidthDp = 0.95f,
            insetPaddingDp = 1.4f
        )
        val bg = LiquidGlassDrawable(bgSpec)
        val title = TextView(context).apply {
            text = shortLabel
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            isSingleLine = true
        }
        val subtitle = TextView(context).apply {
            text = dayMonthLabel
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            isSingleLine = true
        }
        val focusIndicator = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(2f)
                setColor(LiquidGlassPalette.BLUE_TOP)
            }
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(5), dp(3), dp(4))
            minimumHeight = dp(48)
            background = bg
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(title)
            addView(subtitle)
            addView(focusIndicator, LinearLayout.LayoutParams(dp(22), dp(3)).apply {
                topMargin = dp(2)
            })
        }
        return DayPillHolder(container, bg, bgSpec, title, subtitle, focusIndicator)
    }

    private fun createCircleButton(
        sizeDp: Int,
        icon: GlassIcon,
        description: String,
        iconPaddingDp: Int = 11,
        onClick: () -> Unit
    ): CircleGlassButton {
        val bgSpec = LiquidGlassSpec(
            density = density,
            cornerRadiusDp = 0f,
            tint = LiquidGlassTint.CLEAR,
            readabilityFrost = true,
            isCircular = true,
            borderWidthDp = 1.05f,
            insetPaddingDp = 1.8f
        )
        val bg = LiquidGlassDrawable(bgSpec)
        val glyph = GlassIconDrawable(icon, LiquidGlassPalette.INK_PRIMARY, LiquidGlassPalette.INK_HALO_LIGHT)
        val image = ImageView(context).apply {
            setImageDrawable(glyph)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp(iconPaddingDp)
            setPadding(pad, pad, pad, pad)
            background = bg
            applyGlassElevation(elevationDp = if (sizeDp >= 40) 3.5f else 2f, cornerRadiusPx = 0f, shadowAlpha = 0.22f)
            contentDescription = description
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        return CircleGlassButton(image, bg, bgSpec, glyph)
    }

    private fun createPillButton(
        icon: GlassIcon,
        label: String,
        initialTint: LiquidGlassTint,
        textSizeSp: Float = 12f,
        horizontalPaddingDp: Int = 11,
        iconSizeDp: Int = 15,
        onClick: () -> Unit
    ): PillGlassButton {
        val bgSpec = LiquidGlassSpec(
            density = density,
            cornerRadiusDp = 0f,
            tint = initialTint,
            borderWidthDp = 1.0f,
            insetPaddingDp = 1.6f
        )
        val bg = LiquidGlassDrawable(bgSpec)
        val glyph = GlassIconDrawable(icon, LiquidGlassPalette.INK_PRIMARY)
        val iconView = ImageView(context).apply {
            setImageDrawable(glyph)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val textView = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp.coerceAtLeast(12f))
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(horizontalPaddingDp), 0, dp(horizontalPaddingDp), 0)
            background = bg
            applyGlassElevation(elevationDp = 2.5f, cornerRadiusPx = 0f, shadowAlpha = 0.20f)
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener { onClick() }
            addView(iconView, LinearLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp)))
            addView(textView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(5) })
        }
        return PillGlassButton(container, bg, bgSpec, glyph, textView).apply {
            update(icon, label, initialTint, enabled = true)
        }
    }

    private fun createSelectablePill(
        label: String,
        cornerRadiusDp: Float,
        heightDp: Int,
        textSizeSp: Float,
        activeTint: LiquidGlassTint,
        horizontalPaddingDp: Int = 6,
        onDarkBackdrop: Boolean = false,
        onClick: () -> Unit
    ): SelectablePillHolder {
        val bgSpec = LiquidGlassSpec(
            density = density,
            cornerRadiusDp = cornerRadiusDp,
            tint = LiquidGlassTint.WELL,
            readabilityFrost = true,
            borderWidthDp = 0.95f,
            insetPaddingDp = 1.5f
        )
        val bg = LiquidGlassDrawable(bgSpec)
        val textView = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp.coerceAtLeast(12f))
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(heightDp.coerceAtLeast(40))
            setPadding(dp(horizontalPaddingDp), dp(3), dp(horizontalPaddingDp), dp(3))
            background = bg
            applyGlassInk(LiquidGlassPalette.INK_PRIMARY)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        return SelectablePillHolder(textView, bg, bgSpec, activeTint, onDarkBackdrop)
    }

    private fun createMinuteStepper(prefix: String, onStep: (Int) -> Unit): StepperHolder {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
            background = LiquidGlassDrawable(
                LiquidGlassSpec(density = density, cornerRadiusDp = 0f, tint = LiquidGlassTint.WELL, readabilityFrost = true, borderWidthDp = 0.9f)
            )
        }
        val prefixView = TextView(context).apply {
            text = prefix
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            applyGlassInk(LiquidGlassPalette.INK_MUTED)
        }
        val minus = createStepButton("−", "Giảm $prefix") { onStep(-1) }
        val value = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            applyGlassInk(LiquidGlassPalette.INK_PRIMARY)
        }
        val plus = createStepButton("+", "Tăng $prefix") { onStep(1) }

        container.addView(prefixView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(minus, LinearLayout.LayoutParams(dp(26), dp(24)))
        container.addView(value, LinearLayout.LayoutParams(dp(28), LinearLayout.LayoutParams.WRAP_CONTENT))
        container.addView(plus, LinearLayout.LayoutParams(dp(26), dp(24)))
        return StepperHolder(container, minus, value, plus)
    }

    private fun createStepButton(symbol: String, description: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = symbol
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            contentDescription = description
            background = LiquidGlassDrawable(
                LiquidGlassSpec(density = density, cornerRadiusDp = 0f, tint = LiquidGlassTint.CLEAR, borderWidthDp = 0.8f)
            )
            applyGlassInk(LiquidGlassPalette.INK_PRIMARY)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun updateStepperButton(button: TextView, enabled: Boolean) {
        button.isEnabled = enabled
        button.applyGlassInk(if (enabled) LiquidGlassPalette.INK_PRIMARY else LiquidGlassPalette.INK_DISABLED)
    }

    private fun createSectionHeader(title: String): SectionHeaderHolder {
        val titleView = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            applyGlassInk(LiquidGlassPalette.INK_PRIMARY)
        }
        val trailing = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            applyGlassInk(LiquidGlassPalette.INK_SECONDARY)
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(trailing)
        }
        return SectionHeaderHolder(row, trailing)
    }

    private fun sectionHeaderMargins() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(9) }

    private fun createDivider(): View = View(context).apply {
        setBackgroundColor(LiquidGlassPalette.DIVIDER)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dpF(0.75f).toInt().coerceAtLeast(1)
        )
    }

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dpF(value: Float): Float = value * density

    private class CircleGlassButton(
        val container: ImageView,
        private val bg: LiquidGlassDrawable,
        private val baseSpec: LiquidGlassSpec,
        private val glyph: GlassIconDrawable
    ) {
        fun update(
            icon: GlassIcon,
            tint: LiquidGlassTint,
            iconColor: Int,
            haloColor: Int,
            enabled: Boolean,
            description: String
        ) {
            container.isEnabled = enabled
            container.isClickable = enabled
            container.contentDescription = description
            bg.updateSpec(baseSpec.copy(tint = tint))
            glyph.update(newIcon = icon, tint = iconColor, halo = haloColor)
        }
    }

    private class PillGlassButton(
        val container: LinearLayout,
        private val bg: LiquidGlassDrawable,
        private val baseSpec: LiquidGlassSpec,
        private val glyph: GlassIconDrawable,
        private val labelView: TextView
    ) {
        fun update(icon: GlassIcon, label: String, tint: LiquidGlassTint, enabled: Boolean) {
            val onJewel = tint != LiquidGlassTint.CLEAR && tint != LiquidGlassTint.WELL
            container.isEnabled = enabled
            container.isClickable = enabled
            container.contentDescription = label
            bg.updateSpec(baseSpec.copy(tint = tint))
            val ink = when {
                onJewel -> LiquidGlassPalette.INK_ON_JEWEL
                enabled -> LiquidGlassPalette.INK_PRIMARY
                else -> LiquidGlassPalette.INK_DISABLED
            }
            val halo = if (!onJewel && enabled) LiquidGlassPalette.INK_HALO_LIGHT else Color.TRANSPARENT
            glyph.update(newIcon = icon, tint = ink, halo = halo)
            labelView.text = label
            labelView.applyGlassInk(ink, onJewel = onJewel)
        }
    }

    private class DayPillHolder(
        val container: LinearLayout,
        private val bg: LiquidGlassDrawable,
        private val baseSpec: LiquidGlassSpec,
        private val titleView: TextView,
        private val subtitleView: TextView,
        private val focusIndicator: View
    ) {
        fun update(day: DayChipUiModel, editing: Boolean = false, isToday: Boolean = false) {
            titleView.text = if (isToday) "${day.shortLabel} • Nay" else day.shortLabel
            subtitleView.text = day.dayMonthLabel
            container.isSelected = day.selected
            container.contentDescription = "Chọn ngày ${day.shortLabel} ${day.dayMonthLabel}"
            val tint = if (day.selected) LiquidGlassTint.EMERALD else LiquidGlassTint.WELL
            bg.updateSpec(baseSpec.copy(tint = tint, borderWidthDp = if (editing) 1.7f else 0.95f))
            val titleInk = if (day.selected) LiquidGlassPalette.INK_ON_JEWEL else LiquidGlassPalette.INK_PRIMARY
            val subInk = if (day.selected) 0xF2FFFFFF.toInt() else LiquidGlassPalette.INK_MUTED
            titleView.applyGlassInk(titleInk, onJewel = day.selected)
            subtitleView.applyGlassInk(subInk, onJewel = day.selected)
            focusIndicator.visibility = if (editing) View.VISIBLE else View.INVISIBLE
            (focusIndicator.background as? GradientDrawable)?.setColor(
                if (day.selected) Color.WHITE else LiquidGlassPalette.BLUE_TOP
            )
        }
    }

    private class SelectablePillHolder(
        val view: TextView,
        private val bg: LiquidGlassDrawable,
        private val baseSpec: LiquidGlassSpec,
        private val activeTint: LiquidGlassTint,
        private val onDarkBackdrop: Boolean = false
    ) {
        fun update(label: String? = null, selected: Boolean, enabled: Boolean) {
            if (label != null && view.text.toString() != label) {
                view.text = label
            }
            view.isSelected = selected
            view.isEnabled = enabled
            val tint = if (selected) activeTint else LiquidGlassTint.WELL
            bg.updateSpec(baseSpec.copy(tint = tint))
            val onJewel = (tint != LiquidGlassTint.CLEAR && tint != LiquidGlassTint.WELL) || onDarkBackdrop
            val ink = when {
                onJewel && enabled -> LiquidGlassPalette.INK_ON_JEWEL
                onJewel -> 0xB3FFFFFF.toInt()
                enabled -> LiquidGlassPalette.INK_PRIMARY
                else -> LiquidGlassPalette.INK_DISABLED
            }
            view.applyGlassInk(ink, onJewel = onJewel)
        }
    }

    private class StepperHolder(
        val container: LinearLayout,
        val minus: TextView,
        val value: TextView,
        val plus: TextView
    )

    private class SectionHeaderHolder(
        val row: LinearLayout,
        val trailing: TextView
    )
}
