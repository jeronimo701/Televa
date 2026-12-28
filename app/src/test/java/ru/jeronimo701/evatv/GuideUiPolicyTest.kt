package ru.jeronimo701.evatv
import org.junit.Assert.*
import org.junit.Test
import ru.jeronimo701.evatv.GuideJobs.Phase
import ru.jeronimo701.evatv.GuideJobs.Progress
class GuideUiPolicyTest {
    @Test fun oldTest7RestoreFlagsRemovedWhileAutoAndManualSettingsPreserved(){
        for(choice in listOf(0,4)){
            val old=mapOf<String,Any>("backup_offline_restore" to true,"guide_restore_offline" to true,
                "guide_choice" to choice,"guide_days" to 3,"playlist_refresh_hours" to 6,
                "playlist" to "https://example.test/synthetic.m3u","epg" to "https://example.test/synthetic.xml",
                "favorites" to setOf("channel"))
            val restored=GuideUiPolicy.normalRestoredSettings(old)
            assertEquals(old-GuideUiPolicy.legacyRestoreFlags,restored)
            assertFalse(restored.containsKey("backup_offline_restore"))
            assertFalse(restored.containsKey("guide_restore_offline"))
        }
    }
    @Test fun logosAllowedNormallyEvenWithLocalGuideOnlyPauseForCommit(){
        assertFalse(GuideUiPolicy.logosAllowed(true)) // actual atomic mutation
        assertTrue(GuideUiPolicy.logosAllowed(false)) // after restore/import, normal UI
    }
    @Test fun localGuideRemainsPreferredWhileNormalOnlineSourcesCanRefresh(){
        assertEquals(listOf("local","remote1","remote2"),GuideUiPolicy.selectedFeedHashes(listOf("remote1","remote2"),"local"))
        assertEquals(listOf("local"),GuideUiPolicy.selectedFeedHashes(emptyList(),"local"))
        assertEquals(listOf("remote1","remote2"),GuideUiPolicy.selectedFeedHashes(listOf("remote1","remote2"),null))
        assertEquals(listOf("local","remote"),GuideUiPolicy.selectedFeedHashes(listOf("remote","local"),"local"))
    }
    @Test fun restoredCatalogueUsesOriginalLaunchRefreshPreferences(){
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false,true,0,PlaylistRefreshPolicy.EVERY_LAUNCH,coldLaunch=true))
        assertFalse(PlaylistRefreshPolicy.shouldRefresh(false,true,0,PlaylistRefreshPolicy.OFF,coldLaunch=true))
        assertFalse(PlaylistRefreshPolicy.shouldRefresh(false,true,0,6,coldLaunch=true))
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false,true,7*3_600_000L,6,coldLaunch=true))
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false,false,0,PlaylistRefreshPolicy.OFF,coldLaunch=true,hasUsable=false))
    }
    @Test fun freshExplicitRefreshShowsPreparationWhileExistingActualWorkSurvives(){
        for(old in listOf(null,Progress(Phase.DONE),Progress(Phase.FAILED),Progress(Phase.NO_SOURCE))){
            val next=GuideUiPolicy.prepare(old,40)
            assertEquals(Phase.PREPARING,next.phase);assertEquals(40L,next.preparationId)
            assertEquals(0L,next.bytes)
        }
        for(phase in listOf(Phase.QUEUED,Phase.CONNECTING,Phase.DOWNLOAD,Phase.MATCH,Phase.SAVING)){
            val old=Progress(phase,bytes=123)
            assertSame(old,GuideUiPolicy.prepare(old,41))
        }
    }
    @Test fun acceptedSchedulerQueueNeverOverwritesNewerConnectedOrCompletedWork(){
        val before=Progress(Phase.PREPARING,preparationId=40)
        assertEquals(Phase.QUEUED,GuideUiPolicy.acceptedQueue(before,before)?.phase)
        assertEquals(Phase.QUEUED,GuideUiPolicy.acceptedQueue(null,null)?.phase)
        for(phase in listOf(Phase.CONNECTING,Phase.DOWNLOAD,Phase.MATCH,Phase.SAVING,Phase.DONE,Phase.FAILED,Phase.NO_SOURCE)){
            val newer=Progress(phase,bytes=123)
            assertSame(newer,GuideUiPolicy.acceptedQueue(before,newer))
        }
    }
    @Test fun cancellationOrWorkerFailureAffectsOnlyMatchingPreparation(){
        val first=GuideUiPolicy.prepare(null,40)
        val second=GuideUiPolicy.prepare(first,41)
        assertSame(second,GuideUiPolicy.cancelPreparation(second,40,false,100))
        assertNull(GuideUiPolicy.cancelPreparation(second,41,false,100))
        val failed=GuideUiPolicy.cancelPreparation(second,41,true,100)
        assertEquals(Phase.FAILED,failed?.phase);assertEquals(100L,failed?.finishedAt)
        val actual=Progress(Phase.CONNECTING)
        assertSame(actual,GuideUiPolicy.cancelPreparation(actual,41,true,100))
        assertSame(actual,GuideUiPolicy.cancelPreparation(actual,null,false,100))
    }
    @Test fun sourceChangeResetsOldNoSourceOrActiveStateButKeepsNewPreparation(){
        for(phase in listOf(Phase.NO_SOURCE,Phase.QUEUED,Phase.CONNECTING,Phase.DOWNLOAD,Phase.MATCH,Phase.SAVING))
            assertNull(GuideUiPolicy.sourceChanged(Progress(phase)))
        val preparation=Progress(Phase.PREPARING,preparationId=8)
        val done=Progress(Phase.DONE,finishedAt=3)
        assertSame(preparation,GuideUiPolicy.sourceChanged(preparation))
        assertSame(done,GuideUiPolicy.sourceChanged(done))
    }
    @Test fun onlyRealActivePhasesHaveIndeterminateOrByteProgress(){
        val expected=setOf(Phase.PREPARING,Phase.QUEUED,Phase.CONNECTING,Phase.DOWNLOAD,Phase.MATCH,Phase.SAVING)
        assertEquals(expected,Phase.entries.filter(GuideUiPolicy::active).toSet())
        assertFalse(GuideUiPolicy.active(Phase.NO_SOURCE))
    }
}
