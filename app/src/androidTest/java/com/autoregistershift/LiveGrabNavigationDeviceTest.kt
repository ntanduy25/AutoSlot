package com.autoregistershift
import android.app.UiAutomation
import android.content.Intent
import android.provider.Settings
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.AccessibilityService
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.autoregistershift.automation.*
import com.autoregistershift.data.*
import com.autoregistershift.service.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Test
import org.junit.Assert.*
import org.junit.After
import org.junit.runner.RunWith
import java.io.FileInputStream
/** Explicit opt-in live test. User authorized booking only according to saved selections. */
@RunWith(AndroidJUnit4::class)
class LiveGrabNavigationDeviceTest {
 private val instrumentation=InstrumentationRegistry.getInstrumentation()
 private val context get()=instrumentation.targetContext
 private lateinit var automation:UiAutomation
 @After fun stop() { writeDiagnostics(); AutomationController.stop() }
 private fun writeDiagnostics() {
  val logs=runBlocking { LogRepository(context).logs.first() }
  val settings=runBlocking { SettingsRepository(context).settings.first() }
  java.io.File(context.getExternalFilesDir(null),"live-grab-diagnostics.txt").writeText(
   "STATE ${AutomationController.state.value}\nSELECTION days=${settings.selectedDaysOfWeek} shifts=${settings.selectedShiftIds} perDay=${settings.selectedShiftIdsByDay} zones=${settings.selectedZoneIds} dryRun=${settings.dryRunMode}\n"+
   logs.takeLast(50).joinToString("\n"){it.message})
 }
 @Test fun diagnosticsOnly() { writeDiagnostics() }

 @Test fun importPreviouslyVerifiedGrabBooking() = runBlocking {
  automation=instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
  if(AutoRegisterAccessibilityService.instance==null)reconnectService()
  waitFor("accessibility",15000){AutoRegisterAccessibilityService.instance!=null}
  val service=checkNotNull(AutoRegisterAccessibilityService.instance)
  shell("monkey -p com.grabtaxi.driver2 -c android.intent.category.LAUNCHER 1")
  waitFor("Grab foreground",15000){service.currentPackage()=="com.grabtaxi.driver2"}
  val root=checkNotNull(service.currentRoot())
  assertEquals("com.grabtaxi.driver2",root.packageName.toString())
  val finder=NodeFinder()
  val labels=finder.visibleNodes(root).map(finder::nodeText)
  assertTrue(labels.any{it=="Cuốc xe của tôi"})
  val date=java.time.LocalDate.of(2026,12,11)
  val dates=labels.mapNotNull{com.autoregistershift.util.ShiftDateParser.parse(it)}.distinct()
  assertEquals(listOf(date),dates)
  val card=checkNotNull(finder.findBookedShiftCard(root,service.displaySize().second,date,"10:00-12:00"))
  val cardLabels=finder.visibleNodes(card.node).map(finder::nodeText)
  assertTrue(cardLabels.any{it=="Đã đăng ký"})
  val zone=checkNotNull(WrongShiftGuardPolicy.actualZone(cardLabels,listOf("Đà Nẵng_Khu 1")))
  assertEquals("Đà Nẵng_Khu 1",zone)
  val settings=SettingsRepository(context).settings.first()
  assertTrue(settings.matchesShiftForDate(date,"10:00","12:00"))
  val record=BookingSuccessLogRepository(context).recordSuccess(date,"10:00","12:00",zone,
   targetPackage="com.grabtaxi.driver2")
  assertNotNull(record)
  val savedZone=ZoneRepository(context).getZones("com.grabtaxi.driver2").single{it.label==zone}
  assertTrue(savedZone.id in settings.selectedZoneIds)
  val qualified=card.shift.copy(area="com.grabtaxi.driver2:${savedZone.id}")
  PendingRegistrationRepository(context).resolve("com.grabtaxi.driver2",qualified)
  LogRepository(context).add("Đã đối chiếu Grab • 11/12 10:00–12:00 • $zone")
 }
 /** Opt-in recovery of one old pending request using its captured, explicit Grab reply. */
 @Test fun reconcilePreviouslyRejectedSubmission() = runBlocking {
  AutomationController.stop()
  val args = InstrumentationRegistry.getArguments()
  val submittedAt = requireNotNull(args.getString("submittedAt")?.toLongOrNull())
  val date = requireNotNull(args.getString("shiftDate"))
  val range = requireNotNull(args.getString("shiftRange"))
  val source = "com.grabtaxi.driver2"
  val settings = SettingsRepository(context).settings.first()
  assertEquals(source, settings.effectiveTargetPackage)
  val logs = LogRepository(context)
  val entries = logs.logs.first()
  val submissionPrefix = "Đã gửi đăng ký • $date $range • khu vực đọc từ thẻ: "
  val submission = entries.single { it.timestampMs == submittedAt && it.message.startsWith(submissionPrefix) }
  val zone = submission.message.removePrefix(submissionPrefix)
  assertTrue(entries.none { it.timestampMs > submittedAt && it.message.startsWith(submissionPrefix) })
  val pendingPrefix = "Chờ xác minh • $date • $range • "
  val pending = entries.single { it.timestampMs in submittedAt..(submittedAt + 5_000) && it.message.startsWith(pendingPrefix) }
  val area = pending.message.removePrefix(pendingPrefix)
  assertTrue(settings.selectedZoneIds.any { "$source:$it" == area })
  val trace = java.io.File(context.getExternalFilesDir(null), "live-monitor/trace.ndjson")
  val explicitFullReply = trace.useLines { lines ->
   lines.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.any {
    it.optLong("at") in submittedAt..(submittedAt + 5_000) &&
      it.optString("kind") == "grab_events" &&
      it.optString("value").contains("Các khung giờ đã được đặt hết.")
   }
  }
  assertTrue("Grab must have explicitly rejected that request", explicitFullReply)
  val booked = BookingSuccessLogRepository(context).getRecords()
  assertTrue(booked.none { it.targetPackage == source && it.shiftDateIso == date && it.canonicalRangeId == range && it.zoneName == zone })
  val (start, end) = requireNotNull(com.autoregistershift.util.TimeRegex.parseRange(range))
  val shift = com.autoregistershift.model.ShiftInfo(date, start, end, area, "")
  val repository = PendingRegistrationRepository(context)
  assertTrue("Only the exact pending shift may be removed", shift.identifier in repository.identities(source))
  repository.resolve(source, shift)
  logs.add("Đã đối chiếu log Grab: ca $date $range • $zone hết chỗ. Đã bỏ trạng thái chờ xác minh của lần gửi đó.")
 }
 @Test fun monitorSavedSelectionUntilConfirmedBooking() {
  automation=instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
  AutomationController.stop()
  if(AutoRegisterAccessibilityService.instance==null)reconnectService()
  waitFor("accessibility",15000){AutoRegisterAccessibilityService.instance!=null}
  val settings=runBlocking{SettingsRepository(context).settings.first()}
  assertFalse(settings.dryRunMode)
  assertEquals("com.grabtaxi.driver2",settings.effectiveTargetPackage)
  val dir=java.io.File(context.getExternalFilesDir(null),"live-monitor").apply{mkdirs()}
  val runId=System.currentTimeMillis()
  val trace=java.io.File(dir,"trace.ndjson")
  val lock=Any()
  fun record(kind:String,value:Any) { synchronized(lock) {
   trace.appendText(JSONObject().put("at",System.currentTimeMillis()).put("kind",kind).put("value",value.toString()).toString()+"\n")
  } }
  val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
  scope.launch { AutomationController.bookingEvents.collect { record("engine_event",it) } }
  scope.launch { AutomationController.state.collect { record("engine_state",it) } }
  scope.launch { AutomationController.bookingState.collect { record("booking_state",it) } }
  scope.launch { LogRepository(context).logs.collect { entries ->
   java.io.File(dir,"application-log.txt").writeText(entries.joinToString("\n"){"${it.timestampMs} ${it.message}"})
  } }
  record("selection","days=${settings.selectedDaysOfWeek}; shifts=${settings.selectedShiftIds}; perDay=${settings.selectedShiftIdsByDay}; zones=${settings.selectedZoneIds}")
  val started=SystemClock.elapsedRealtime()
  val maxMs=(InstrumentationRegistry.getArguments().getString("monitorMinutes")?.toLongOrNull()?:60L)*60000L
  val finder=NodeFinder()
  var lastScreen="";var lastEvents:List<String> = emptyList();var lastHeartbeat=0L;var screenIndex=0
  var observedRunning=false
  try {
   shell("am start -W -n ${context.packageName}/com.autoregistershift.MainActivity")
   instrumentation.runOnMainSync{AutomationController.startOrResume(context)}
   while(SystemClock.elapsedRealtime()-started<maxMs) {
    val state=AutomationController.state.value
    val service=AutoRegisterAccessibilityService.instance
    val root=service?.currentRoot()
    if(root?.packageName?.toString()=="com.grabtaxi.driver2") {
     val events=service.recentEventTexts("com.grabtaxi.driver2",SystemClock.elapsedRealtime()-2000)
     if(events!=lastEvents) { record("grab_events",events);lastEvents=events }
     val nodes=finder.visibleNodes(root).filterNot{it.isPassword}
     val screen="windowId=${root.windowId} display=${service.displaySize()}\n"+nodes.joinToString("\n") { n ->
      val b=android.graphics.Rect().also(n::getBoundsInScreen)
      "${n.viewIdResourceName}|${n.text}|${n.contentDescription}|selected=${n.isSelected}|click=${n.isClickable}|enabled=${n.isEnabled}|$b"
     }
     if(screen!=lastScreen) {
      lastScreen=screen
      val name="$runId-screen-${++screenIndex}.txt"
      java.io.File(dir,name).writeText(screen)
      val date=state.activeDayDateIso?.let{runCatching{java.time.LocalDate.parse(it)}.getOrNull()}
      val candidates=finder.detectShifts(root,service.displaySize().second,date)
      record("screen",JSONObject().put("file",name).put("state",state.toString())
       .put("candidates",JSONArray(candidates.map{it.shift.toString()})))
      if(candidates.isNotEmpty() || state.watchPhase==WatchPhase.REGISTERING) {
       automation.takeScreenshot()?.let{bitmap ->java.io.File(dir,"$runId-screen-$screenIndex.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}
      }
     }
    }
    if(SystemClock.elapsedRealtime()-lastHeartbeat>30000L) {
     record("heartbeat","${state}; ${AutomationController.bookingState.value}")
     java.io.File(dir,"latest-state.txt").writeText("${state}\n${AutomationController.bookingState.value}")
     lastHeartbeat=SystemClock.elapsedRealtime()
    }
    if(state.state !in setOf(AutomationState.IDLE,AutomationState.STOPPED))observedRunning=true
    if(state.successCount>0) {
     val records=runBlocking{BookingSuccessLogRepository(context).getRecords()}
      .filter{it.targetPackage==settings.effectiveTargetPackage && it.bookedAtEpochMs>=System.currentTimeMillis()-(SystemClock.elapsedRealtime()-started)-5000}
     if(records.isNotEmpty()) {record("confirmed_success",records);return}
    }
    if(observedRunning && state.state==AutomationState.STOPPED) {record("stopped","Stop respected; monitoring ended");return}
    if(state.state==AutomationState.ERROR) {record("error",state);fail("Live automation error: $state")}
    SystemClock.sleep(250)
   }
   record("window_ended","No confirmed booking during observation window")
  } finally { scope.cancel();writeDiagnostics() }
 }
 @Test fun savedSelectionStartupRecoveryAndPopupStop() {
  automation=instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
  val info=automation.serviceInfo;info.flags=info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;automation.serviceInfo=info
  AutomationController.stop()
  if(AutoRegisterAccessibilityService.instance==null)reconnectService()
  waitFor("accessibility",15000){AutoRegisterAccessibilityService.instance!=null}
  val settings=runBlocking{SettingsRepository(context).settings.first()}
  assertFalse("Live mode must already be selected by user",settings.dryRunMode)
  assertEquals("com.grabtaxi.driver2",settings.effectiveTargetPackage)
  println("LIVE_GRAB_SELECTION days=${settings.selectedDaysOfWeek} shifts=${settings.selectedShiftIds} perDay=${settings.selectedShiftIdsByDay} zones=${settings.selectedZoneIds}")
  shell("am start -W -n ${context.packageName}/com.autoregistershift.MainActivity")
  val started=SystemClock.elapsedRealtime()
  instrumentation.runOnMainSync{AutomationController.startOrResume(context)}
  waitFor("live schedule and selected region",45000){watching()}
  assertTrue(FloatingOverlayService.isRunning)
  println("LIVE_GRAB_START elapsedMs=${SystemClock.elapsedRealtime()-started} state=${AutomationController.state.value}")
  AutoRegisterAccessibilityService.instance!!.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
  SystemClock.sleep(300)
  val kicked=SystemClock.elapsedRealtime()
  waitFor("automatic lobby reentry",30000){watching()}
  println("LIVE_GRAB_RECOVERY elapsedMs=${SystemClock.elapsedRealtime()-kicked} state=${AutomationController.state.value}")
  var stopNode:AccessibilityNodeInfo?=null
  for(window in automation.windows){
   fun find(n:AccessibilityNodeInfo?){if(n==null)return;if(n.contentDescription?.toString()=="Dừng"&&n.isEnabled)stopNode=n;for(i in 0 until n.childCount)find(n.getChild(i))}
   find(window.root)
  }
  val button=requireNotNull(stopNode){"Popup Stop must be accessible"}
  var clickable:AccessibilityNodeInfo?=button
  while(clickable!=null&&!clickable.isClickable)clickable=clickable.parent
  assertTrue(clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK)==true)
  waitFor("popup stop",3000){AutomationController.state.value.state==AutomationState.STOPPED}
  shell("am start -W -n ${context.packageName}/com.autoregistershift.MainActivity")
  SystemClock.sleep(1800)
  assertEquals(AutomationState.STOPPED,AutomationController.state.value.state)
  println("LIVE_GRAB_STOP respected; successes=${AutomationController.state.value.successCount}")
 }
 private fun watching():Boolean {
  val s=AutomationController.state.value
  val root=AutoRegisterAccessibilityService.instance?.currentRoot()?:return false
  fun scheduleVisible(n:AccessibilityNodeInfo?):Boolean {
   if(n==null)return false
   if(n.text?.toString()=="Lịch nhận cuốc")return true
   for(i in 0 until n.childCount)if(scheduleVisible(n.getChild(i)))return true
   return false
  }
  return root.packageName?.toString()=="com.grabtaxi.driver2" && scheduleVisible(root) && s.watchPhase in setOf(WatchPhase.WATCHING,WatchPhase.REFRESHING)
 }
 private fun waitFor(label:String,timeout:Long,ready:()->Boolean){
  val until=SystemClock.elapsedRealtime()+timeout
  while(SystemClock.elapsedRealtime()<until){if(ready())return;assertNotEquals("$label: ${AutomationController.state.value}",AutomationState.ERROR,AutomationController.state.value.state);SystemClock.sleep(100)}
  fail("$label: ${AutomationController.state.value}")
 }
    private fun reconnectService() {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(1_000)
        fun nodes(): List<AccessibilityNodeInfo> {
            val out = mutableListOf<AccessibilityNodeInfo>()
            fun visit(n: AccessibilityNodeInfo?) {
                if (n == null) return
                out.add(n)
                for (i in 0 until n.childCount) visit(n.getChild(i))
            }
            visit(automation.rootInActiveWindow)
            return out
        }
        repeat(16) {
            if (AutoRegisterAccessibilityService.instance != null) return
            val all = nodes()
            println("ACCESSIBILITY_SETUP " + all.mapNotNull { it.text?.toString() })
            val consent = all.firstOrNull { it.text?.toString() in setOf("Cho phép", "Allow", "Dừng", "Tắt", "OK") && it.isClickable }
            val toggle = if (all.any { it.text?.toString() == "Giới thiệu về chức năng này" })
                all.firstOrNull { it.isCheckable && it.isClickable } else null
            val navigation = all.firstOrNull { it.text?.toString() == "AutoDkCa – Trợ năng" }
                ?: all.firstOrNull { it.text?.toString() == "Ứng dụng đã tải xuống" }
            var target = consent ?: toggle ?: navigation
            while (target != null && !target.isClickable) target = target.parent
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (target == null) context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            SystemClock.sleep(1_000)
        }
    }
    private fun shell(command:String):String=automation.executeShellCommand(command).use{FileInputStream(it.fileDescriptor).bufferedReader().use{r->r.readText()}}
}
