package com.autoregistershift

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.autoregistershift.data.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun multilineDraftSurvivesConcurrentSettingsChangeAndPersistsOnSave() {
        val repository = SettingsRepository(compose.activity.applicationContext)
        compose.onNodeWithText("Cài đặt").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Màn hình danh sách").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction() and hasText("Màn hình danh sách"))
            .performScrollTo().performTextReplacement("Schedule A\nSchedule B\n")
        runBlocking { repository.update { it.copy(refreshIntervalMs = 1_200) } }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasText("Màn hình danh sách"))
            .assertTextContains("Schedule A\nSchedule B\n")
        compose.onNodeWithText("Lưu").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Điều khiển nhanh").fetchSemanticsNodes().isNotEmpty() }
        val saved = runBlocking { repository.settings.first() }
        assertEquals(listOf("Schedule A", "Schedule B"), saved.scheduleScreenTexts)
        assertEquals(1_200L, saved.refreshIntervalMs)
    }

    @Test fun numericFieldCanBeClearedAndReplaced() {
        val repository = SettingsRepository(compose.activity.applicationContext)
        compose.onNodeWithText("Cài đặt").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Chu kỳ quét (ms)").fetchSemanticsNodes().isNotEmpty() }
        val interval = compose.onNode(hasSetTextAction() and hasText("Chu kỳ quét (ms)"))
        interval.performScrollTo().performTextClearance()
        interval.performTextInput("800")
        interval.assertTextContains("800")
        compose.onNodeWithText("Lưu").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Điều khiển nhanh").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(800L, runBlocking { repository.settings.first().refreshIntervalMs })
    }
    @Test fun draftAndConcurrentMergeBaselineSurviveActivityRecreation() {
        var repository = SettingsRepository(compose.activity.applicationContext)
        compose.onNodeWithText("Cài đặt").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Màn hình danh sách").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction() and hasText("Màn hình danh sách"))
            .performScrollTo().performTextReplacement("Before rotation\nAfter rotation\n")
        runBlocking { repository.update { it.copy(refreshIntervalMs = 1_200) } }
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Màn hình danh sách").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction() and hasText("Màn hình danh sách"))
            .performScrollTo().assertTextContains("Before rotation\nAfter rotation\n")
        compose.onNodeWithText("Lưu").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Điều khiển nhanh").fetchSemanticsNodes().isNotEmpty() }
        repository = SettingsRepository(compose.activity.applicationContext)
        val saved = runBlocking { repository.settings.first() }
        assertEquals(listOf("Before rotation", "After rotation"), saved.scheduleScreenTexts)
        assertEquals(1_200L, saved.refreshIntervalMs)
    }

}
