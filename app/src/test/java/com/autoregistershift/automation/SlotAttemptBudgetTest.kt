package com.autoregistershift.automation
import org.junit.Assert.*
import org.junit.Test
class SlotAttemptBudgetTest {
 @Test fun deadlinesNeverResetByRetryOrProgress() {
  var now=0L; val b=SlotAttemptBudget(0L,{now})
  b.progress("open"); now=1000;b.progress("detail");now=2000;b.markSubmitted()
  now=3900;b.progress("network");assertEquals(100L,b.remainingWorkMs())
  now=4000;assertTrue(b.workExpired());assertEquals(1000L,b.remainingTotalMs())
  now=5000;assertEquals(0L,b.remainingTotalMs())
 }
 @Test fun repeatedSpinnerIsNotProgressAndPendingRequiresVerification() {
  var now=0L;val b=SlotAttemptBudget(0L,{now});b.progress("spinner")
  now=1199;b.progress("spinner");assertFalse(b.stalled());now=1200;assertTrue(b.stalled())
  b.markSubmitted();assertTrue(b.needsReconciliation());b.markResponseKnown();assertFalse(b.needsReconciliation())
 }
}
