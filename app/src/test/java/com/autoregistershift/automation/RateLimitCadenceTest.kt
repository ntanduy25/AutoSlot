package com.autoregistershift.automation
import org.junit.Assert.*
import org.junit.Test
class RateLimitCadenceTest {
 @Test fun defaultRecoveryUsesTwoSecondsInsteadOfHealthyMinuteWindow() {
  assertEquals(2000L,PassiveWatchPolicy.rateLimitRefreshIntervalMs(false,800))
  assertEquals(2000L,PassiveWatchPolicy.rateLimitRefreshIntervalMs(false,30000))
 }
 @Test fun continuousModeKeepsTheUsersMilliseconds() {
  for(ms in listOf(100L,800L,2100L,5000L,60000L))assertEquals(ms,PassiveWatchPolicy.rateLimitRefreshIntervalMs(true,ms))
 }
}
