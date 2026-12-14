package com.autoregistershift.model
import org.junit.Assert.*
import org.junit.Test
import com.autoregistershift.ui.*
class RapidRefreshSettingsTest {
 @Test fun defaultsPreserveOldCadenceAndDraftRoundTrips() {
  val defaults=AppSettings();assertFalse(defaults.rapidRefreshEnabled);assertEquals(800L,defaults.rapidRefreshIntervalMs)
  val custom=defaults.copy(rapidRefreshEnabled=true,rapidRefreshIntervalMs=1250L)
  assertEquals(custom,restoreSettingsDraft(saveSettingsDraft(custom)))
  assertEquals(100L,custom.copy(rapidRefreshIntervalMs=1).normalized().rapidRefreshIntervalMs)
  assertEquals(60000L,custom.copy(rapidRefreshIntervalMs=999999).normalized().rapidRefreshIntervalMs)
 }
}
