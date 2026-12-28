package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

class ArchiveBoundaryPolicyTest {
    private val start=Instant.parse("2026-12-27T10:00:00Z").toEpochMilli()
    private val hour=3_600_000L
    private val now=start+3*hour
    private val current=TvProgramme("channel",start,start+hour,"current",listOf("Example"))
    private val prev=current.copy(startMs=start-hour,stopMs=start,title="prev")
    private val next=current.copy(startMs=start+hour,stopMs=start+2*hour,title="next")
    private fun channel(days:Int?=3,template:String="?utc={utc}&duration={duration}")=TvChannel("Example",tvgId="channel",urls=listOf("https://example.invalid/live"),catchupMode="append",catchupSource=template,catchupDays=days)
    @Test fun backwardAndForwardCarryExactResidual(){
        val c=channel()
        val b=ArchiveBoundaryPolicy.resolve(c,current,-10_000,prev,next,now,0,false)!!
        assertEquals(prev,b.programme);assertEquals(hour-10_000,b.offset)
        val f=ArchiveBoundaryPolicy.resolve(c,current,hour+25_000,prev,next,now,0,false)!!
        assertEquals(next,f.programme);assertEquals(25_000L,f.offset)
        assertTrue(IptvData.archiveUrl(c,b.programme,now,0,true,b.offset,true)!!.contains("utc="+(start-10_000)/1000))
    }
    @Test fun noGapNoOverlapNoMultiProgramNoUnknownRetention(){
        val c=channel()
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,-10_000,prev.copy(stopMs=start-1),next,now,0,false))
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,-10_000,prev.copy(stopMs=start+1),next,now,0,false))
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,-hour-1,prev,next,now,0,false))
        assertNull(ArchiveBoundaryPolicy.resolve(channel(null),current,-10_000,prev,next,now,0,false))
        assertNull(ArchiveBoundaryPolicy.resolve(channel(1),current,-10_000,prev,next,now+86400000,0,false))
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,1000,prev,next,now,0,false))
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,-1000,null,next,now,0,false))
    }
    @Test fun currentPartialAndFutureForbidden(){
        val c=channel()
        val partialNow=start+hour+15_000L
        val valid=ArchiveBoundaryPolicy.resolve(c,current,hour+10_000,prev,next,partialNow,0,false)!!
        assertEquals(10_000L,valid.offset)
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,hour+15_000,prev,next,partialNow,0,false))
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,hour,prev,next,start+hour-1000,0,false))
    }
    @Test fun opaqueIdIsNotInventedOrUsedForResidual(){
        val c=channel(3,"?id={catchup-id}")
        val opaque=next.copy(catchupId="next-id")
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,-10_000,prev.copy(catchupId="prev-id"),opaque,now,0,false))
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,hour+1,prev,opaque,now,0,false))
        assertNull(ArchiveBoundaryPolicy.resolve(c,current,hour,prev,next,now,0,false))
        val valid=ArchiveBoundaryPolicy.resolve(c,current,hour,prev,opaque,now,0,false)!!
        assertEquals(0L,valid.offset);assertTrue(valid.sources.single().first.endsWith("id=next-id"))
    }
    @Test fun preferredMergedSourceAndFallback(){
        val a="https://example.invalid/a";val b="https://example.invalid/b"
        val c=channel().copy(urls=listOf(a,b),streamMetadata=mapOf(
            a to TvStreamMetadata("channel",null,null,"append","?utc={utc}&duration={duration}",3,false),
            b to TvStreamMetadata("channel",null,null,"append","?utc={utc}&duration={duration}",3,false)))
        val move=ArchiveBoundaryPolicy.resolve(c,current,-10_000,prev,next,now,1,false)!!
        assertEquals(listOf(1,0),move.sources.map{it.second})
        val liveOnly=c.copy(streamMetadata=c.streamMetadata+(b to TvStreamMetadata("channel",null,null,null,null,0,false)))
        assertEquals(listOf(0),ArchiveBoundaryPolicy.resolve(liveOnly,current,-1000,prev,next,now,1,false)!!.sources.map{it.second})
    }
    @Test fun ambiguousAdjacentRowsRejected(){
        assertEquals(prev,ArchiveBoundaryPolicy.adjacent(listOf(prev,prev),current,-1))
        assertNull(ArchiveBoundaryPolicy.adjacent(listOf(prev,prev.copy(startMs=prev.startMs-1000)),current,-1))
        assertEquals(next,ArchiveBoundaryPolicy.adjacent(listOf(next),current,1))
    }
    @Test fun hourlyPreviousAcrossMidnightAndNoExpiredBlock(){
        val c=channel();val zone=TimeZone.getTimeZone("UTC")
        val midnight=Instant.parse("2026-12-27T00:00:00Z").toEpochMilli()
        val first=current.copy(startMs=midnight,stopMs=midnight+hour)
        val previous=TimeArchivePolicy.previous(c,first,now,zone)!!
        assertEquals(midnight-hour,previous.startMs);assertEquals(midnight,previous.stopMs)
        assertEquals(hour-30_000,ArchiveBoundaryPolicy.resolve(c,first,-30_000,previous,null,now,0,true)!!.offset)
        assertNull(TimeArchivePolicy.previous(channel(null),first,now,zone))
    }
    @Test fun remoteTapCanCrossButHoldRemainsClampedAndOneCommit(){
        val h=ArchiveSeekHold()
        assertEquals(0L,h.down(-1,0,hour,0))
        assertEquals(-30_000L,h.release(-1,false,100,hour,true))
        assertNull(h.release(-1,false,101,hour,true))
        assertEquals(hour-1,h.down(1,hour-5_000,hour,1000))
        assertEquals(hour+25_000,h.release(1,false,1100,hour,true))
        h.down(-1,hour-1,hour,2000);h.tick(8500,hour)
        assertEquals(0L,h.release(-1,false,8500,hour,true))
        h.down(-1,0,hour,9000);assertNull(h.release(-1,true,9100,hour,true))
    }
}