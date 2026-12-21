package ru.jeronimo701.evatv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchLaterRulesTest {
    private fun entry(profile:String="standard", channel:String="ch1", start:Long, stop:Long, title:String="Передача") =
        SavedTvProgramme(profile,channel,"Канал","guide",title,start,stop)

    @Test fun startIsInclusiveAndEndIsExclusive(){
        val p=entry(start=100,stop=200)
        assertEquals(WatchLaterTiming.UPCOMING,watchLaterTiming(p,99))
        assertEquals(WatchLaterTiming.LIVE,watchLaterTiming(p,100))
        assertEquals(WatchLaterTiming.LIVE,watchLaterTiming(p,199))
        assertEquals(WatchLaterTiming.PAST,watchLaterTiming(p,200))
    }

    @Test fun currentPlaylistFirstThenLiveFutureChronologicalAndRecentPast(){
        val old=entry(start=10,stop=20)
        val past=entry(start=60,stop=90)
        val next=entry(start=180,stop=230)
        val afterNext=entry(start=300,stop=400)
        val live=entry(start=80,stop=120)
        val other=entry(profile="upstream",start=95,stop=220)
        assertEquals(listOf(live,next,afterNext,past,old,other),
            watchLaterOrdered(listOf(old,next,past,live,other,afterNext),"standard",100))
    }

    @Test fun duplicateSlotIsBoundToPlaylistAndChannel(){
        val p=entry(start=100,stop=200)
        assertTrue(p.sameSlot(p.copy(title="Исправленное название",stop=220)))
        assertFalse(p.sameSlot(p.copy(channelKey="ch2")))
        assertFalse(p.sameSlot(p.copy(profile="imported")))
        assertFalse(p.sameSlot(p.copy(start=150)))
    }
}
