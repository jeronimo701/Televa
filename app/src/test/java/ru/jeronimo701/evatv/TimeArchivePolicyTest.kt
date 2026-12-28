package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.TimeZone
import java.util.Locale

class TimeArchivePolicyTest {
    private fun ts(value:String)=Instant.parse(value).toEpochMilli()
    private fun channel(days:Int?=3,template:String="?utc={utc}&duration={duration}")=TvChannel("Example",tvgId="channel-x",urls=listOf("https://example.invalid/live"),catchupMode="append",catchupSource=template,catchupDays=days)
    private val moscow=TimeZone.getTimeZone("Europe/Moscow")
    private val now=ts("2026-12-27T13:18:35Z")
    @Test fun actualRetainedDatesAndLocalHourlyCurrentPartial(){
        val c=channel(2);val dates=TimeArchivePolicy.days(c,now,moscow)
        assertEquals(3,dates.size)
        val today=TimeArchivePolicy.blocks(c,dates[0],now,moscow)
        assertEquals(17,today.size)
        assertEquals("00:00–01:00",TimeArchivePolicy.blockLabel(today.first(),moscow,Locale.ROOT))
        assertEquals("16:00–16:18",TimeArchivePolicy.blockLabel(today.last(),moscow,Locale.ROOT))
        assertEquals(now,today.last().stopMs)
        assertEquals(24,TimeArchivePolicy.blocks(c,dates[1],now,moscow).size)
        val earliest=TimeArchivePolicy.blocks(c,dates.last(),now,moscow).first()
        assertEquals(now-2*86_400_000L,earliest.startMs)
        assertEquals("16:18–17:00",TimeArchivePolicy.blockLabel(earliest,moscow,Locale.ROOT))
        val all=dates.flatMap{TimeArchivePolicy.blocks(c,it,now,moscow)}
        assertTrue(all.all{it.startMs>=now-2*86_400_000L&&it.stopMs<=now&&it.startMs<it.stopMs})
        assertTrue(all.all{TimeArchivePolicy.sources(c,TimeArchivePolicy.programme(c,it,moscow),now).isNotEmpty()})
    }
    @Test fun declaredRetentionAndTimeAddressRequired(){
        for(c in listOf(channel(null),channel(0),channel(366),channel(2,"?id={catchup-id}"),channel(2,"?utcend={utcend}"),channel(2,"?fixed=1"),channel(2,"?utc={utc}&unknown={unknown}"),TvChannel("Example",urls=listOf("https://example.invalid/live")))){
            assertTrue(TimeArchivePolicy.days(c,now,moscow).isEmpty())
        }
    }
    @Test fun alternateMergedStreamOnlyAndExactPlaybackOffset(){
        val live="https://example.invalid/main";val other="https://example.invalid/alt"
        val c=TvChannel("Example",tvgId="main-id",urls=listOf(live,other),streamMetadata=mapOf(
            live to TvStreamMetadata("main-id",null,null,null,null,0,false),
            other to TvStreamMetadata("other-id",null,null,"append","?start={utc}&end={utcend}&offset={offset}",2,false)))
        val day=TimeArchivePolicy.days(c,now,moscow).first()
        val block=TimeArchivePolicy.blocks(c,day,now,moscow).first()
        val p=TimeArchivePolicy.programme(c,block,moscow)
        assertNull(p.catchupId);assertNull(p.description)
        val viable=TimeArchivePolicy.sources(c,p,now)
        assertEquals(listOf(1),viable.map{it.second})
        assertTrue(viable[0].first.contains("start=${p.startMs/1000}"))
        val seek=IptvData.archiveUrl(c,p,now,1,allowScheduleAlias=true,positionMs=30000,allowInProgress=true)!!
        assertTrue(seek.contains("start=${p.startMs/1000+30}"))
        assertTrue(seek.contains("end=${p.stopMs/1000}"))
    }
    @Test fun springAndFallDstUseRealTimeAndDistinguishRepeatedHour(){
        val zone=TimeZone.getTimeZone("America/New_York");val c=channel(7)
        for((instant,hours,date) in listOf(Triple("2026-03-09T18:00:00Z",23,"08.03.2026"),Triple("2026-11-02T18:00:00Z",25,"01.11.2026"))){
            val at=ts(instant)
            val day=TimeArchivePolicy.days(c,at,zone).single{TimeArchivePolicy.dateLabel(it.startMs,zone,Locale.ROOT).startsWith(date)}
            val blocks=TimeArchivePolicy.blocks(c,day,at,zone)
            assertEquals(hours,blocks.size)
            assertEquals(hours*3600000L,blocks.sumOf{it.stopMs-it.startMs})
            assertTrue(blocks.zipWithNext().all{(a,b)->a.stopMs==b.startMs})
            val labels=blocks.map{TimeArchivePolicy.blockLabel(it,zone,Locale.ROOT)}
            assertEquals(labels.size,labels.distinct().size)
            if(hours==25)assertTrue(labels.any{it.contains("-0400")&&it.contains("-0500")})
        }
    }
    @Test fun clickRevalidatesRetentionAndCurrentEnd(){
        val c=channel(1)
        val dates=TimeArchivePolicy.days(c,now,moscow)
        val oldest=TimeArchivePolicy.blocks(c,dates.last(),now,moscow).first()
        val changed=TimeArchivePolicy.refreshBlock(c,oldest,now+5000L)!!
        assertEquals(oldest.startMs+5000L,changed.startMs)
        val current=TimeArchivePolicy.blocks(c,dates.first(),now,moscow).last()
        val fresh=TimeArchivePolicy.refreshBlock(c,current,now+5000L)!!
        assertEquals(now+5000L,fresh.stopMs)
        assertNull(TimeArchivePolicy.refreshBlock(c,oldest,now+86_400_000L))
    }
    @Test fun nextFullHourAndNoInventedContinuationPastPartialLiveEdge(){
        val c=channel(1);val day=TimeArchivePolicy.days(c,now,moscow).first()
        val blocks=TimeArchivePolicy.blocks(c,day,now,moscow)
        val full=TimeArchivePolicy.programme(c,blocks[0],moscow)
        val next=TimeArchivePolicy.next(c,full,now,moscow)!!
        assertEquals(full.stopMs,next.startMs)
        val partial=TimeArchivePolicy.programme(c,blocks.last(),moscow)
        assertNull(TimeArchivePolicy.next(c,partial,now+6000L,moscow))
    }
    @Test fun actualGuideFallbackOnlyAndNoSyntheticPersistence(){
        val root=java.io.File("app/src/main/java/ru/jeronimo701/evatv")
        val ui=java.io.File(root,"MainActivity.kt").readText().replace("\r\n","\n")
        val fallback=ui.substringAfter("private fun showTimeArchive(").substringBefore("private fun showGuide(")
        assertTrue(fallback.contains("open(c,p,allowInProgressArchive=true,timeArchive=true)"))
        assertTrue(fallback.contains("Архив по времени (нет телепрограммы)"))
        assertFalse(fallback.contains("addWatchLater")||fallback.contains("GuideJobs.")||fallback.contains("showProgrammeDetails"))
        assertTrue(ui.contains("if(rows.isEmpty()){\n                    if(showTimeArchive"))
        assertTrue(ui.contains("if(timeArchive) TimeArchivePolicy.sources"))
        assertTrue(ui.contains("timeArchive=archiveByTime"))
    }
}
