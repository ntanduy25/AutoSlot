package com.autoregistershift.ui

import com.autoregistershift.model.PeakHourZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Includes the requested package so a recomposition never reuses another app's catalog. */
internal data class ZoneCatalogUiState(
    val packageName: String,
    val zones: List<PeakHourZone> = emptyList(),
    val isLoading: Boolean = true,
    val errorMessage: String? = null
)

internal fun Flow<List<PeakHourZone>>.asZoneCatalogUiState(packageName: String): Flow<ZoneCatalogUiState> =
    map { zones ->
        ZoneCatalogUiState(packageName, zones.filter { it.targetPackage == packageName }, isLoading = false)
    }.onStart {
        emit(ZoneCatalogUiState(packageName))
    }.catch { error ->
        if (error is CancellationException) throw error
        emit(ZoneCatalogUiState(
            packageName = packageName,
            isLoading = false,
            errorMessage = "Không thể đọc danh sách khu vực đã lưu. Bấm Tải lại để thử lại."
        ))
    }
