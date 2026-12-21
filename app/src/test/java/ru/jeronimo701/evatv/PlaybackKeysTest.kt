package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class PlaybackKeysTest {
    @Test fun liveArrowsDependOnSelectedScheme() {
        assertEquals(PlaybackArrow.CHANNELS_START,PlaybackKeys.action(PlaybackDirection.LEFT,0,false))
        assertEquals(PlaybackArrow.NEXT,PlaybackKeys.action(PlaybackDirection.UP,0,false))
        assertEquals(PlaybackArrow.INFO_TOP,PlaybackKeys.action(PlaybackDirection.UP,1,false))
        assertEquals(PlaybackArrow.NEXT,PlaybackKeys.action(PlaybackDirection.RIGHT,1,false))
    }
    @Test fun archiveArrowsNeverSwitchChannelDirectly() {
        assertEquals(PlaybackArrow.SEEK_FORWARD,PlaybackKeys.action(PlaybackDirection.UP,0,true))
        assertEquals(PlaybackArrow.SEEK_BACK,PlaybackKeys.action(PlaybackDirection.LEFT,1,true))
        assertEquals(PlaybackArrow.CHANNELS_BOTTOM,PlaybackKeys.action(PlaybackDirection.DOWN,1,true))
        for(scheme in 0..2) for(dir in PlaybackDirection.values()){
            assertTrue(PlaybackKeys.action(dir,scheme,true) !in setOf(PlaybackArrow.NEXT,PlaybackArrow.PREVIOUS))
        }
    }
    @org.junit.Test fun reversesVerticalLiveOnly(){
        org.junit.Assert.assertEquals(PlaybackArrow.PREVIOUS, PlaybackKeys.action(PlaybackDirection.UP,0,false,true))
        org.junit.Assert.assertEquals(PlaybackArrow.NEXT, PlaybackKeys.action(PlaybackDirection.DOWN,0,false,true))
        org.junit.Assert.assertEquals(PlaybackArrow.SEEK_FORWARD, PlaybackKeys.action(PlaybackDirection.UP,0,true,true))
        org.junit.Assert.assertEquals(PlaybackArrow.SEEK_BACK, PlaybackKeys.action(PlaybackDirection.DOWN,0,true,true))
        org.junit.Assert.assertEquals(PlaybackArrow.INFO_TOP, PlaybackKeys.action(PlaybackDirection.UP,1,false,true))
        org.junit.Assert.assertEquals(PlaybackArrow.CHANNELS_BOTTOM, PlaybackKeys.action(PlaybackDirection.DOWN,1,false,true))
    }
}
