package com.autoregistershift.service.overlay
import com.autoregistershift.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
class DailyBookingProgressTest {
 @Test fun changesByDayAndExcludesOtherSourceOrRegion() {
  val mon=LocalDate.of(2026,12,14);val tue=mon.plusDays(1)
  val s=AppSettings(dryRunMode=true,selectedZoneIds=setOf("one"),selectedShiftIdsByDay=mapOf(1 to setOf("06:00-08:00","08:00-10:00"),2 to setOf("08:00-10:00")))
  fun row(date:LocalDate,zone:String,source:String)=BookingSuccessRecord("id",date.toString(),date.dayOfWeek.value,"06:00","08:00",zone,targetPackage=source)
  val rows=listOf(row(mon,"Hải Châu",SIMULATOR_PACKAGE),row(mon,"Sơn Trà",SIMULATOR_PACKAGE),row(mon,"Hải Châu","foreign"))
  assertEquals("1/2",dailyBookingProgress(s,mon,rows,setOf("Hải Châu")))
  assertEquals("0/0",dailyBookingProgress(s.copy(selectedDaysOfWeek=setOf(2)),mon,rows,setOf("Hải Châu")))
  assertEquals("0/∞",dailyBookingProgress(s.copy(selectedZoneIds=emptySet(),selectedShiftIdsByDay=emptyMap()),mon,rows,emptySet(),"Thanh Khê"))
  assertEquals("0/1",dailyBookingProgress(s,tue,rows,setOf("Hải Châu")))
  assertEquals("1/∞",dailyBookingProgress(s.copy(selectedShiftIdsByDay=emptyMap()),mon,rows,setOf("Hải Châu")))
 }
}
