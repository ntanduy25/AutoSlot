package com.autoregistershift.automation.agents

import java.text.Normalizer
import java.util.Locale

/** Exact accessible labels shared by the navigator and the local simulator. */
object NavigationLabelPolicy {
    const val SCHEDULE = "Lịch nhận cuốc"
    const val PEAK_HOURS = "Giờ vàng"
    const val ZONES = "Khu vực giờ vàng"
    const val BACK = "Quay lại"
    const val ZONE_ROW_PREFIX = "Khu vực giờ vàng:"
    const val ZONE_SCREEN_PREFIX = "Khu vực:"

    fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)
        .replace(Regex("\\s+"), " ").trim().lowercase(Locale.ROOT)

    fun exact(actual: String?, expected: String): Boolean =
        !actual.isNullOrBlank() && expected.isNotBlank() && normalize(actual) == normalize(expected)

    fun isZoneList(labels: Collection<String>): Boolean = labels.any { exact(it, ZONES) }

    fun isZoneSchedule(
        labels: Collection<String>,
        zoneLabel: String,
        detailMarkers: Collection<String>,
        registrationLabels: Collection<String>
    ): Boolean = labels.any { exact(it, "$ZONE_SCREEN_PREFIX $zoneLabel") } &&
        labels.none { label -> detailMarkers.any { exact(label, it) } || registrationLabels.any { exact(label, it) } }

    fun hasZoneContext(labels: Collection<String>, zoneLabel: String): Boolean = zoneLabel.isNotBlank() && labels.any {
        exact(it, "$ZONE_SCREEN_PREFIX $zoneLabel") || exact(it, zoneLabel)
    }

    fun hasZoneScreenMarker(labels: Collection<String>): Boolean = labels.any {
        normalize(it).startsWith(normalize(ZONE_SCREEN_PREFIX)) &&
            normalize(it).length > normalize(ZONE_SCREEN_PREFIX).length
    }
}

/** A row is eligible only when it names one zone and exposes a clickable action. */
data class ZoneRowEvidence(
    val contentDescription: String?,
    val leafLabels: List<String>,
    val enabled: Boolean = true,
    val clickable: Boolean = true
)

object ZoneExtractionPolicy {
    private val excludedLabels = setOf(
        "Lịch nhận cuốc", "Giờ vàng", "Khu vực giờ vàng", "Chọn khu vực", "Khu vực",
        "Quay lại", "Trở lại", "Đóng", "Trang chủ", "Thông báo", "Tài khoản", "Cài đặt",
        "Lịch sử", "Hôm nay", "Ngày mai", "Tuần này", "Tuần sau", "Xác nhận", "Tiếp tục",
        "Đăng ký", "Đăng ký giờ làm", "Đã đăng ký", "Đăng ký thành công", "Chi tiết",
        "Làm mới", "Tải lại", "Đang tải", "Vui lòng chờ", "Không có khu vực",
        "Không có dữ liệu", "Không có ca", "Không có khung giờ", "Thử lại", "Tất cả",
        "Chọn tất cả", "Bỏ chọn", "OK", "Hủy", "Bắt đầu", "Dừng", "Tạm dừng",
        "Mở lịch nhận cuốc", "Đồng bộ khu vực", "Thông tin", "Xem thêm"
    ).map(NavigationLabelPolicy::normalize).toSet()
    private val timeOrDate = Regex("(?i)(?:\\b\\d{1,2}[:h]\\d{2}\\b|\\b\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4}\\b)")
    private val statusPrefixes = listOf(
        "đang tải", "vui lòng", "không có", "không thể", "đã đăng ký", "đăng ký", "ca đã",
        "hết chỗ", "thu nhập", "thời gian", "loại dịch vụ", "captcha", "mã otp", "xác minh",
        "khu vực:", "các khung giờ", "số chỗ", "còn chỗ", "còn lại", "cách thức hoạt động"
    )

    fun plausibleZoneLabel(label: String): Boolean {
        val normalized = NavigationLabelPolicy.normalize(label)
        return normalized.length in 2..120 && normalized.any(Char::isLetter) &&
            normalized !in excludedLabels && !timeOrDate.containsMatchIn(normalized) &&
            statusPrefixes.none { normalized.startsWith(it) } &&
            !normalized.contains('₫') && !normalized.contains(" vnđ") &&
            !label.contains('\n') && !label.contains('\r')
    }

    fun extract(row: ZoneRowEvidence): String? {
        if (!row.enabled || !row.clickable) return null
        val description = row.contentDescription?.trim().orEmpty()
        val normalizedPrefix = NavigationLabelPolicy.normalize(NavigationLabelPolicy.ZONE_ROW_PREFIX)
        if (NavigationLabelPolicy.normalize(description).startsWith(normalizedPrefix)) {
            val label = description.substringAfter(':', "").trim()
            return label.takeIf(::plausibleZoneLabel)
        }
        // Never guess between multiple distinct leaf labels within a clickable container.
        val labels = row.leafLabels.map(String::trim).filter(String::isNotEmpty)
            .distinctBy(NavigationLabelPolicy::normalize)
        return labels.singleOrNull()?.takeIf(::plausibleZoneLabel)
    }
}

/** Prevents incomplete scans from being mistaken for authoritative database snapshots. */
class ZoneScanProgress(private val maxPages: Int = 40) {
    private val fingerprints = mutableSetOf<String>()
    private val labels = linkedMapOf<String, String>()
    var pageCount: Int = 0
        private set

    fun addPage(pageFingerprint: String, pageLabels: List<String>) {
        check(pageCount < maxPages) { "Danh sách khu vực vượt quá giới hạn $maxPages trang; chưa thể xác nhận đầy đủ." }
        check(fingerprints.add(pageFingerprint)) { "Danh sách khu vực lặp lại; quá trình đồng bộ chưa hoàn tất." }
        pageCount++
        pageLabels.forEach { label -> labels.putIfAbsent(NavigationLabelPolicy.normalize(label), label) }
    }

    fun completed(endConfirmed: Boolean): List<String> {
        check(endConfirmed) { "Chưa xác nhận điểm cuối danh sách khu vực." }
        check(labels.isNotEmpty()) { "Không nhận diện được khu vực có thể chọn; giữ nguyên dữ liệu đã lưu." }
        return labels.values.toList()
    }
}


/** Selectors observed on the physical Grab app; never applied to another package. */
object GrabZoneFilterPolicy {
    const val PACKAGE = "com.grabtaxi.driver2"
    const val GENERAL_ERROR_ROOT_ID = "$PACKAGE:id/job_board_general_error_root"
    const val GENERAL_ERROR_BUTTON_ID = "$PACKAGE:id/error_btn"
    const val HOME_ROOT = "fl_home_root"
    const val HOME_BOTTOM_NAV = "home_bottom_navigation"
    const val HOME_SCHEDULE = "Lịch"
    const val LIST = "rv_zone_filters"
    const val ROW = "job_board_filter_layout"
    const val ADDRESS = "job_board_filter_address"
    const val CHECKBOX = "job_board_filter_checkbox"
    const val APPLY = "job_board_filter_cta"
    const val QUICK_FILTERS = "quick_filter_rv"
    const val SEARCH_TAB = "Tìm kiếm"
    const val MY_JOBS = "Cuốc xe của tôi"
    const val JOB_BOARD_TABS = "job_board_tabs"
    val SCHEDULE_FALLBACK_LABELS = listOf("Lịch đăng ký", "Lịch làm việc", "Schedule", "Bookings")
    val PEAK_HOURS_FALLBACK_LABELS = listOf("Ca giờ vàng", "Peak hours", "Shift booking")
    val APPLY_LABELS = listOf("Áp dụng", "Apply")

    fun isResource(targetPackage: String, resource: String?, name: String): Boolean =
        targetPackage == PACKAGE && resource == "$PACKAGE:id/$name"

    fun isHomeEvidence(targetPackage: String, resourceIds: Collection<String>): Boolean =
        targetPackage == PACKAGE && resourceIds.any {
            isResource(targetPackage, it, HOME_ROOT) || isResource(targetPackage, it, HOME_BOTTOM_NAV)
        }

    fun isMyJobsTabEvidence(targetPackage: String, resourceIds: Collection<String>, labels: Collection<String>): Boolean =
        targetPackage == PACKAGE &&
            resourceIds.none {
                isResource(targetPackage, it, QUICK_FILTERS) ||
                    isResource(targetPackage, it, "jobs_rv") ||
                    isResource(targetPackage, it, "jobs_swipe_refresh")
            } &&
            labels.none { NavigationLabelPolicy.exact(it, NavigationLabelPolicy.SCHEDULE) } &&
            resourceIds.any { isResource(targetPackage, it, JOB_BOARD_TABS) } &&
            labels.any { NavigationLabelPolicy.exact(it, MY_JOBS) } &&
            labels.any { NavigationLabelPolicy.exact(it, SEARCH_TAB) }

    fun isScheduleEvidence(targetPackage: String, resourceIds: Collection<String>, labels: Collection<String>, hasDetail: Boolean): Boolean =
        targetPackage == PACKAGE && !hasDetail &&
            labels.any { NavigationLabelPolicy.exact(it, NavigationLabelPolicy.SCHEDULE) } &&
            resourceIds.any { isResource(targetPackage, it, QUICK_FILTERS) } &&
            resourceIds.any { isResource(targetPackage, it, "jobs_rv") || isResource(targetPackage, it, "duxton_jobs_list") || isResource(targetPackage, it, "jobs_disclaimer_banner") } &&
            resourceIds.none { isResource(targetPackage, it, LIST) }

    /**
     * Recognizes the Grab schedule shell even when a full-screen load error temporarily hides
     * `jobs_rv`, while still rejecting Home, zone filter sheets, and shift detail pages.
     */
    fun isErrorHostEvidence(
        targetPackage: String,
        resourceIds: Collection<String>,
        labels: Collection<String>,
        hasDetail: Boolean
    ): Boolean = targetPackage == PACKAGE && !hasDetail &&
        resourceIds.none {
            isResource(targetPackage, it, LIST) || isResource(targetPackage, it, "fl_home_root")
        } && (
            GENERAL_ERROR_ROOT_ID in resourceIds || labels.any { label ->
                NavigationLabelPolicy.exact(label, NavigationLabelPolicy.SCHEDULE) ||
                    SCHEDULE_FALLBACK_LABELS.any { NavigationLabelPolicy.exact(label, it) }
            } || resourceIds.any {
                isResource(targetPackage, it, QUICK_FILTERS) ||
                    isResource(targetPackage, it, "jobs_rv") ||
                    isResource(targetPackage, it, "jobs_disclaimer_banner")
            }
        )

    fun extractLabel(addresses: List<String>): String? = addresses.map(String::trim)
        .filter(String::isNotBlank).distinct().singleOrNull()?.takeIf(ZoneExtractionPolicy::plausibleZoneLabel)

    fun shouldBeChecked(actualLabel: String, requestedLabel: String): Boolean =
        NavigationLabelPolicy.exact(actualLabel, requestedLabel)

    fun verifySingleton(rows: List<Pair<String, Boolean>>, requestedLabel: String): Boolean {
        val grouped = rows.groupBy { NavigationLabelPolicy.normalize(it.first) }
        if (grouped.values.any { values -> values.map { it.second }.distinct().size != 1 }) return false
        val selected = grouped.values.filter { it.first().second }.map { it.first().first }
        return selected.size == 1 && NavigationLabelPolicy.exact(selected.single(), requestedLabel)
    }
}

/** A verified filter is a short-lived navigation fact, never a persisted zone assumption. */
class VerifiedZoneFilter {
    var label: String? = null
        private set

    fun confirm(rows: List<Pair<String, Boolean>>, requestedLabel: String, applied: Boolean, returnedToSchedule: Boolean) {
        check(applied && returnedToSchedule && GrabZoneFilterPolicy.verifySingleton(rows, requestedLabel)) {
            "Chưa xác nhận bộ lọc khu vực đã được áp dụng."
        }
        label = requestedLabel
    }

    fun matches(requestedLabel: String): Boolean = label?.let { NavigationLabelPolicy.exact(it, requestedLabel) } == true
    fun invalidate() { label = null }
}


/** Process-local evidence; ordinary Stop/Start and visits to the configuration app do not erase it. */
class VerifiedZoneFilterStore {
    data class Evidence(val targetPackage: String, val windowId: Int, val label: String, val fingerprint: String)
    private val entries = mutableMapOf<String, Evidence>()

    @Synchronized
    fun confirm(targetPackage: String, windowId: Int, rows: List<Pair<String, Boolean>>, requestedLabel: String,
        selectionVerified: Boolean, returnedToSchedule: Boolean) {
        require(windowId >= 0 && targetPackage.isNotBlank())
        check(selectionVerified && returnedToSchedule && GrabZoneFilterPolicy.verifySingleton(rows, requestedLabel)) {
            "Chưa xác nhận khu vực đang chọn."
        }
        val fingerprint = rows.distinct().sortedBy { NavigationLabelPolicy.normalize(it.first) }
            .joinToString("|") { "${NavigationLabelPolicy.normalize(it.first)}=${it.second}" }
        entries[targetPackage] = Evidence(targetPackage, windowId, requestedLabel, fingerprint)
    }

    @Synchronized
    fun current(targetPackage: String, windowId: Int): Evidence? = entries[targetPackage]?.takeIf { it.windowId == windowId }

    @Synchronized
    fun observe(targetPackage: String, windowId: Int, filterVisible: Boolean, homeVisible: Boolean,
        filterMutation: Boolean, transientBookingWindow: Boolean = false) {
        val evidence = entries[targetPackage] ?: return
        if (filterVisible || homeVisible || filterMutation ||
            (windowId != evidence.windowId && !transientBookingWindow)
        ) entries.remove(targetPackage)
    }

    @Synchronized fun invalidate(targetPackage: String) { entries.remove(targetPackage) }
    @Synchronized fun clear() { entries.clear() }
}
