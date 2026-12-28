package ru.jeronimo701.evatv
import org.junit.Assert.*
import org.junit.Test
class ArchiveTimelineInputTest {
    @Test fun touchPositionClampedToPlayableInterval(){
        assertEquals(0L,ArchiveTimelineRules.fromProgress(-1,1000,180_000L))
        assertEquals(90_000L,ArchiveTimelineRules.fromProgress(500,1000,180_000L))
        assertEquals(179_999L,ArchiveTimelineRules.fromProgress(1000,1000,180_000L))
        assertEquals(179_999L,ArchiveTimelineRules.fromProgress(2000,1000,180_000L))
        assertEquals(0L,ArchiveTimelineRules.fromProgress(50,1000,0))
        assertEquals(0L,ArchiveTimelineRules.fromProgress(50,0,1000))
    }
    @Test fun remoteStepThirtySecondsWithBounds(){
        assertEquals(0L,ArchiveTimelineRules.step(5_000,-1,120_000))
        assertEquals(80_000L,ArchiveTimelineRules.step(50_000,1,120_000))
        assertEquals(20_000L,ArchiveTimelineRules.step(50_000,-1,120_000))
        assertEquals(119_999L,ArchiveTimelineRules.step(117_000,1,120_000))
        assertEquals(0L,ArchiveTimelineRules.step(0,1,0))
    }
    @Test fun heldForwardAndBackwardAcceleration(){
        assertEquals(160_000L,ArchiveTimelineRules.step(100_000,1,300_000,1600))
        assertEquals(190_000L,ArchiveTimelineRules.step(100_000,1,300_000,3200))
        assertEquals(55_000L,ArchiveTimelineRules.step(100_000,-1,300_000,1600))
        assertEquals(40_000L,ArchiveTimelineRules.step(100_000,-1,300_000,3200))
    }
}
