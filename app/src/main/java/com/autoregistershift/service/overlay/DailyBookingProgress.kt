package com.autoregistershift.service.overlay

import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.BookingSuccessRecord
import java.time.LocalDate

internal fun dailyBookingProgress(
    settings: AppSettings,
    date: LocalDate,
    records: List<BookingSuccessRecord>,
    zones: Set<String>,
    activeZone: String? = null
): String = bookingProgressForDay(date, settings, records, zones, activeZone).label
