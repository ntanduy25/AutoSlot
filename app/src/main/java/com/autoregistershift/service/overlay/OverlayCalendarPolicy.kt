package com.autoregistershift.service.overlay

import java.time.LocalDate

/** The weekday editor is Mon–Sun, but a delayed start must offer dates from today forward. */
internal fun scheduledOverlayOptions(days: List<DayChipUiModel>, today: LocalDate): List<DayChipUiModel> =
    days.sortedBy { (it.dayOfWeekIso - today.dayOfWeek.value + 7) % 7 }.take(4)
