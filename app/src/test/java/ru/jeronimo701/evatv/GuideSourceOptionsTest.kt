package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class GuideSourceOptionsTest {
    @Test fun persistedIdsAndShapeMigrationStayStable() {
        assertEquals((0..24).toSet(),GuideSourceOptions.displayIds.toSet())
        for(id in 0..24){
            assertEquals(id,GuideSourceOptions.choiceAt(GuideSourceOptions.displayPosition(id)))
            assertEquals(id,GuideSourceOptions.migrateLegacyChoice(id,false))
            assertEquals(mapOf(1 to 10,6 to 11,7 to 12)[id]?:id,GuideSourceOptions.migrateLegacyChoice(id,true))
        }
        for(id in listOf(0,2,3,4,5)) assertNull(GuideSourceOptions.manualUrl(id))
    }

    @Test fun explicitProfilesUseOriginAndKeepArtworkAddress() {
        val expected=mapOf(1 to "epg2.xml.gz",10 to "epg.xml.gz",6 to "ru2.xml.gz",
            11 to "ru.xml.gz",7 to "epg2.xml",12 to "epg.xml")
        expected.forEach { (id,path) ->
            assertEquals("https://epg.one/$path",GuideSourceOptions.manualUrl(id))
            assertEquals(id,GuideSourceOptions.manualChoiceFor("https://epg.one/$path"))
            assertEquals(id,GuideSourceOptions.manualChoiceFor("https://cdn.epg.one/$path"))
        }
        assertEquals("https://epg.one/epg2.xml.gz",GuideSourceOptions.automaticUrl(false))
        assertEquals("https://epg.one/epg.xml.gz",GuideSourceOptions.automaticUrl(true))
        assertEquals("https://gabbarit.drm-play.com/epg_lite.xml.gz",GuideSourceOptions.manualUrl(8))
        assertEquals("https://veranzo.ru/other/epg.xml.gz",GuideSourceOptions.manualUrl(9))
    }
    @Test fun statusRecognizesVettedEndpointsButNotArbitraryUrls() {
        assertEquals("AnZo",GuideJobs.kindFor(GuideSourceOptions.manualUrl(9)!!).publicName)
        assertEquals("Gabbarit Lite",GuideJobs.kindFor(GuideSourceOptions.manualUrl(8)!!).publicName)
        assertEquals(GuideJobs.FeedKind.EPG_ONE_RU,GuideJobs.kindFor(GuideSourceOptions.manualUrl(11)!!))
        assertEquals(GuideJobs.FeedKind.EPG_ONE_TODAY,GuideJobs.kindFor(GuideSourceOptions.manualUrl(12)!!))
        assertNull(GuideJobs.kindFor("https://veranzo.ru/other/epg.xml.gz?secret=fixture").publicName)
    }
}
