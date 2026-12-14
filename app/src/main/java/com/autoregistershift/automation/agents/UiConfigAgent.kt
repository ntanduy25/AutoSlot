package com.autoregistershift.automation.agents

import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.TargetShift
import kotlinx.coroutines.flow.first

/**
 * User settings have one source of truth; effective dry-run target is never the live package.
 * Empty shift, day, and zone sets are intentionally valid ("any shift", "current day", "current zone").
 */
class UiConfigAgent(private val settingsRepository: SettingsRepository) {
    suspend fun load(): AppSettings = effective(settingsRepository.settings.first())

    companion object {
        const val SIMULATOR_PACKAGE = com.autoregistershift.model.SIMULATOR_PACKAGE
        fun effective(settings: AppSettings): AppSettings =
            settings.copy(targetPackage = settings.effectiveTargetPackage)

        fun validate(settings: AppSettings, zones: List<PeakHourZone>) {
            require(settings.targetPackage.isNotBlank()) { "Chưa chọn ứng dụng mục tiêu" }
            require(settings.selectedShiftIds.all { TargetShift.fromId(it) != null }) {
                "Khung giờ đã chọn không hợp lệ"
            }
            require(settings.selectedShiftIdsByDay.all { (day, ids) ->
                day in 1..7 && ids.all { TargetShift.fromId(it) != null }
            }) { "Lịch theo thứ không hợp lệ" }
            if (settings.selectedZoneIds.isNotEmpty()) {
                require(zones.isNotEmpty() && zones.all {
                    it.targetPackage == settings.targetPackage && it.isAvailable
                } && zones.map { it.id }.toSet() == settings.selectedZoneIds) {
                    "Khu vực đã chọn chưa có trong dữ liệu hiện tại. Hãy đồng bộ và chọn lại."
                }
            }
        }
    }
}
