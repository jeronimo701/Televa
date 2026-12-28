package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class ArchiveSeekHoldTest {
    private val duration=3_600_000L
    @Test fun shortTapPreviewsThirtySecondsAndCommitsOnlyOnceOnRelease(){
        val h=ArchiveSeekHold()
        assertEquals(130_000L,h.down(1,100_000,duration,0))
        assertNull(h.tick(100,duration).preview)
        assertEquals(130_000L,h.release(1,false,150,duration))
        assertNull(h.release(1,false));assertFalse(h.active)
    }
    @Test fun physicalOsRepeatsRefreshSignalButNeverDuplicateTimerStep(){
        val h=ArchiveSeekHold();val noRepeat=ArchiveSeekHold()
        h.down(1,100_000,duration,0);noRepeat.down(1,100_000,duration,0)
        assertNull(h.down(1,100_000,duration,400,repeat=true))
        assertNull(h.down(1,100_000,duration,450,repeat=true))
        assertEquals(noRepeat.tick(500,duration).preview,h.tick(500,duration).preview)
        assertEquals(noRepeat.tick(750,duration).preview,h.tick(750,duration).preview)
        assertEquals(noRepeat.release(1,false,800,duration),h.release(1,false,800,duration))
    }
    @Test fun sameElapsedTimeProducesSameContinuousPreviewRegardlessOfFrameCadence(){
        val a=ArchiveSeekHold();val b=ArchiveSeekHold()
        a.down(1,0,duration,0,virtual=true);b.down(1,0,duration,0)
        for(t in 16L..2000L step 16L)a.tick(t,duration)
        b.tick(2000L,duration)
        assertEquals(a.preview,b.preview)
        val early=ArchiveSeekHold();early.down(1,0,duration,0)
        early.tick(400,duration);val at400=early.preview!!
        early.tick(500,duration);val at500=early.preview!!
        early.tick(600,duration);val at600=early.preview!!
        assertTrue(at600-at500>at500-at400)
        assertEquals(a.release(1,false,2100,duration),b.release(1,false,2100,duration))
    }
    @Test fun missingUpCancelsWithoutCommitAndStaleRepeatsIgnored(){
        val h=ArchiveSeekHold()
        h.down(1,100_000,duration,0)
        assertFalse(h.tick(900,duration).cancelled)
        assertTrue(h.tick(15_001,duration).cancelled)
        assertFalse(h.active);assertNull(h.release(1,false))
        assertNull(h.down(1,100_000,duration,15_002,repeat=true))
    }
    @Test fun boundsCancellationAndOppositeDirection(){
        val h=ArchiveSeekHold()
        assertEquals(duration-1,h.down(1,duration-10,duration,0,virtual=true))
        h.tick(900,duration);assertEquals(duration-1,h.preview)
        assertNull(h.release(1,true))
        assertEquals(0L,h.down(-1,20_000,duration,0,virtual=true))
        h.tick(400,duration);assertEquals(0L,h.preview)
        h.cancel();assertNull(h.tick(1000,duration).preview);assertNull(h.release(-1,false))
        h.down(1,100_000,duration,0,virtual=true)
        assertEquals(70_000L,h.down(-1,100_000,duration,100,virtual=true))
        assertNull(h.release(1,false));assertEquals(70_000L,h.release(-1,false))
    }
    @Test fun fullRangeAtDifferentLengthsReachesOppositeEdgeInSixToSevenSeconds(){
        for(length in listOf(120_000L,300_000L,1_800_000L,3_600_000L,7_200_000L))for(direction in listOf(-1,1)){
            val h=ArchiveSeekHold();val start=if(direction>0)0L else length-1
            val edge=if(direction>0)length-1 else 0L
            h.down(direction,start,length,0)
            var reached=0L
            for(t in 16L..7000L step 16L){h.tick(t,length);if(h.preview==edge){reached=t;break}}
            assertTrue("length=$length direction=$direction elapsed=$reached",reached in 6000L..7000L)
            assertEquals(edge,h.release(direction,false,reached,length));assertNull(h.release(direction,false))
        }
    }
    @Test fun reversalUsesCurrentPreviewWithoutJumpAndDoesNotCommitOlderKey(){
        val h=ArchiveSeekHold();h.down(1,500_000,duration,0);h.tick(2300,duration)
        val prior=h.preview!!
        assertEquals(prior,h.down(-1,500_000,duration,2300))
        assertNull(h.release(1,false,2400,duration))
        h.tick(2800,duration);assertTrue(h.preview!!<prior)
        val final=h.release(-1,false,2900,duration)!!;assertTrue(final<prior)
        assertNull(h.release(-1,false))
    }
    @Test fun invalidDurationAndCancelledReleaseNeverCommit(){
        val h=ArchiveSeekHold();assertNull(h.down(1,0,0,0));h.down(1,0,duration,0)
        assertTrue(h.tick(500,0).cancelled);assertNull(h.release(1,false))
        h.down(1,0,duration,0);h.tick(1000,duration);assertNull(h.release(1,true,1100,duration))
    }
}
