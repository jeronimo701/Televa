package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class PlaylistRefreshOptionsTest {
    @Test fun hourlyAndWeeklyThresholds() {
        val hour=3_600_000L
        assertFalse(PlaylistRefreshPolicy.shouldRefresh(false,true,6*hour,6))
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false,true,6*hour+1,6))
        assertFalse(PlaylistRefreshPolicy.shouldRefresh(false,true,6*hour+1,168))
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false,true,168*hour+1,168))
    }

    @Test fun openingModeAndOffDoNotBlockFirstLoadOrExplicitRefresh() {
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false,true,0,0,coldLaunch=true))
        assertFalse(PlaylistRefreshPolicy.shouldRefresh(false,true,0,0,coldLaunch=false))
        assertFalse(PlaylistRefreshPolicy.shouldRefresh(false,true,Long.MAX_VALUE,-1))
        assertFalse(PlaylistRefreshPolicy.shouldRefresh(false,false,-1,-1,hasUsable=true))
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false,false,-1,-1,hasUsable=false))
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(true,true,0,-1))
    }
}
