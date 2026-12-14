package com.autoregistershift

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.autoregistershift.automation.agents.BookingRuntimeState
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.ui.BookingPreferencesSection
import com.autoregistershift.ui.PollingSpeedSection
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookingPreferencesDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun invalidKeyboardInputCannotApplyButCustomAndPresetValuesCan() {
        val interval = mutableStateOf(500L)
        compose.setContent {
            MaterialTheme { PollingSpeedSection(interval.value) { interval.value = it } }
        }
        compose.onNodeWithTag("custom_polling_interval").performTextReplacement("-20")
        compose.onNodeWithTag("apply_polling_interval").assertIsNotEnabled()
        compose.onNodeWithTag("custom_polling_interval").performTextClearance()
        compose.onNodeWithTag("apply_polling_interval").assertIsNotEnabled()
        compose.onNodeWithTag("custom_polling_interval").performTextInput("800")
        compose.onNodeWithTag("apply_polling_interval").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(800L, interval.value) }
        compose.onNodeWithTag("interval_200").performClick()
        compose.runOnIdle { assertEquals(200L, interval.value) }
        compose.onNodeWithTag("custom_polling_interval").assertTextContains("200")
    }

    @Test fun multipleShiftSelectionAndZoneSelectionRemainIndependent() {
        val settings = mutableStateOf(AppSettings(selectedShiftIds = emptySet()))
        val zone = PeakHourZone("live:a", "live", "Quận 1", 1000)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BookingPreferencesSection(
                        settings.value, listOf(zone), BookingRuntimeState(), saving = false,
                        onShiftChanged = { id, selected -> settings.value = settings.value.copy(
                            selectedShiftIds = if (selected) settings.value.selectedShiftIds + id else settings.value.selectedShiftIds - id
                        ) },
                        onZoneChanged = { id, selected -> settings.value = settings.value.copy(
                            selectedZoneIds = if (selected) settings.value.selectedZoneIds + id else settings.value.selectedZoneIds - id
                        ) },
                        onDryRunChanged = {}, onSyncZones = {}, onIntervalChanged = {}
                    )
                }
            }
        }
        compose.onNodeWithTag("shift_07:00-10:00").performScrollTo().performClick()
        compose.onNodeWithTag("shift_17:00-21:00").performScrollTo().performClick()
        compose.onNodeWithTag("zone_live:a").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(setOf("07:00-10:00", "17:00-21:00"), settings.value.selectedShiftIds)
            assertEquals(setOf("live:a"), settings.value.selectedZoneIds)
        }
        compose.onNodeWithTag("shift_07:00-10:00").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(setOf("17:00-21:00"), settings.value.selectedShiftIds)
            assertEquals(setOf("live:a"), settings.value.selectedZoneIds)
        }
    }
    @Test fun catalogFailureShowsRetryWithoutOfferingStaleZoneSelection() {
        var retries = 0
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BookingPreferencesSection(
                        settings = AppSettings(),
                        zones = listOf(PeakHourZone("live:stale", "live", "Stale zone", 1000)),
                        runtime = BookingRuntimeState(),
                        saving = false,
                        onShiftChanged = { _, _ -> }, onZoneChanged = { _, _ -> },
                        onDryRunChanged = {}, onSyncZones = {}, onIntervalChanged = {},
                        catalogError = "Không thể đọc danh sách khu vực đã lưu.",
                        onRetryCatalog = { retries++ }
                    )
                }
            }
        }
        compose.onNodeWithTag("zone_catalog_error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("zone_live:stale").assertDoesNotExist()
        compose.onNodeWithTag("retry_zone_catalog").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }
}
