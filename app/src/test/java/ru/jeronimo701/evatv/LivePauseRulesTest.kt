package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class LivePauseRulesTest {
    @Test fun finiteVodsStayOnSamePlayer() {
        assertFalse(LivePauseRules.isLive(false,false,true,120_000L))
        assertFalse(LivePauseRules.isLive(false,false,false,120_000L))
        assertTrue(LivePauseRules.isLive(true,false,true,120_000L))
        assertTrue(LivePauseRules.isLive(false,true,true,120_000L))
        assertTrue(LivePauseRules.isLive(false,false,false,Long.MIN_VALUE))
    }
    @Test fun liveDeclarationDoesNotRequireArchiveUrl() {
        assertTrue(LivePauseRules.isLive(false,false,true,120_000L,true))
        assertTrue(LivePauseRules.declaredLive("append",null,7))
        assertTrue(LivePauseRules.declaredLive(null,"?utc={utc}",null))
        assertFalse(LivePauseRules.declaredLive("append","?utc={utc}",0))
        assertFalse(LivePauseRules.declaredLive(null,null,null))
    }
    @Test fun sameDirectSourceEvenWhenListIsReordered(){
        assertEquals(1,LivePauseRules.resumeIndex(listOf(2,1,0),1,0))
        assertEquals(0,LivePauseRules.resumeIndex(listOf(1),1,0))
        assertEquals(1,LivePauseRules.resumeIndex(listOf(2,0),1,1))
        assertEquals(0,LivePauseRules.resumeIndex(listOf(2,0),1,99))
        assertNull(LivePauseRules.resumeIndex(emptyList(),1,0))
    }
}
