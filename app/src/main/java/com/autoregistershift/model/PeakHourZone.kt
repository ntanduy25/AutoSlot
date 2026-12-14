package com.autoregistershift.model

data class PeakHourZone(
    val id: String,
    val targetPackage: String,
    val label: String,
    val lastSeenAtMs: Long,
    val isAvailable: Boolean = true
)
