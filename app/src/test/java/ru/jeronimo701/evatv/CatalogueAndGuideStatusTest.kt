package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class CatalogueAndGuideStatusTest {
    @Test fun staleCacheAllowsBackgroundRefreshWithoutInvalidatingIt() {
        assertFalse(PlaylistRefreshPolicy.shouldRefresh(false, true, 1000L))
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false, true, 24L * 60 * 60_000))
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false, false, 10L))
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(true, true, 10L))
    }

    @Test fun brokenBuiltinDownloadCannotReplaceLastGoodSnapshot() {
        assertFalse(PlaylistRefreshPolicy.acceptReplacement(false, 100, 2))
        assertFalse(PlaylistRefreshPolicy.acceptReplacement(true, 100, 0))
        assertTrue(PlaylistRefreshPolicy.acceptReplacement(true, 100, 2))
        assertTrue(PlaylistRefreshPolicy.acceptReplacement(false, 100, 70))
    }

    @Test fun successfulAndFailedSourcesPersistAsPartialNotFailure() {
        val results=listOf(GuideJobs.FeedResult.FAILED,GuideJobs.FeedResult.UPDATED)
        val kinds=listOf(GuideJobs.kindFor("http://example.invalid/do-not-display?token=fixture"),
            GuideJobs.kindFor("https://cdn.epg.one/epg.xml.gz"))
        val encoded=GuideJobs.encodeFinished(true,99L,false,results,kinds)
        val decoded=GuideJobs.decodeFinished(encoded)!!
        assertTrue(decoded.partial)
        assertEquals(GuideJobs.Phase.DONE,decoded.phase)
        assertEquals(results,decoded.feeds)
        assertEquals(listOf(null,"EPG.One"),decoded.kinds.map { it.publicName })
        assertFalse(encoded.contains("fixture"))
        assertFalse(encoded.contains("example.invalid"))
        assertTrue(GuideJobs.decodeFinished("ok:100")!!.feeds.isEmpty())
    }
    @Test fun onlyExactPublicMirrorsAreDeduplicatedAndKeepSelectedLabel() {
        val custom = "https://epgx.net/epg.xml.gz?key=fixture"
        assertEquals(listOf(GuideJobs.LOGANET, custom),
            GuideJobs.uniqueFeeds(listOf(GuideJobs.LOGANET, GuideJobs.FALLBACK, custom)))
        assertEquals("Loganet / IPTVX", GuideJobs.kindFor(GuideJobs.LOGANET).publicName)
        assertEquals(listOf(custom, custom), GuideJobs.transferTargets(custom))
        assertEquals(listOf(GuideJobs.LOGANET, GuideJobs.FALLBACK), GuideJobs.transferTargets(GuideJobs.LOGANET))
    }
}
