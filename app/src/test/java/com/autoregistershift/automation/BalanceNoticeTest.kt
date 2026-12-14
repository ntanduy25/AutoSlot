package com.autoregistershift.automation
import com.autoregistershift.automation.agents.GrabBalanceNoticePolicy
import org.junit.Assert.*
import org.junit.Test
class BalanceNoticeTest {
 @Test fun onlyExactNoticeAndCorrectSourceMayClose() {
  val msg="Your current balance of VND 0.00 is insufficient for one of your registered service types. However, please top up your credit wallet. Minimum balance"
  assertTrue(GrabBalanceNoticePolicy.matches("com.grabtaxi.driver2","com.grabtaxi.driver2",listOf(msg,"OK")))
  assertFalse(GrabBalanceNoticePolicy.matches("com.grabtaxi.driver2","other.app",listOf(msg,"OK")))
  assertFalse(GrabBalanceNoticePolicy.matches("com.grabtaxi.driver2","com.grabtaxi.driver2",listOf("Confirm payment", "OK")))
  assertFalse(GrabBalanceNoticePolicy.matches("com.grabtaxi.driver2","com.grabtaxi.driver2",listOf(msg,"Mã OTP")))
  assertFalse(GrabBalanceNoticePolicy.isDismissAction("Nạp tiền"))
 }
}
