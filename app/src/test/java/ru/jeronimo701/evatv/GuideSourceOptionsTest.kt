package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class GuideSourceOptionsTest {
    @Test fun persistedLegacyChoicesRemainInTheirOriginalSlots() {
        assertTrue(GuideSourceOptions.labels[0].startsWith("Авто"))
        assertTrue(GuideSourceOptions.labels[1].startsWith("EPG.ONE"))
        assertTrue(GuideSourceOptions.labels[2].startsWith("EPGX"))
        assertTrue(GuideSourceOptions.labels[4].startsWith("Свой"))
        assertTrue(GuideSourceOptions.labels[5].startsWith("Loganet"))
        for(id in 0..5) assertNull(GuideSourceOptions.manualUrl(id,false))
    }

    @Test fun manualOneProfilesSwitchArtworkEndpointsInTheSameOrder() {
        assertEquals("https://cdn.epg.one/ru2.xml.gz",GuideSourceOptions.manualUrl(6,false))
        assertEquals("https://cdn.epg.one/ru.xml.gz",GuideSourceOptions.manualUrl(6,true))
        assertEquals("https://cdn.epg.one/epg2.xml",GuideSourceOptions.manualUrl(7,false))
        assertEquals("https://cdn.epg.one/epg.xml",GuideSourceOptions.manualUrl(7,true))
        assertEquals(GuideSourceOptions.manualUrl(8,false),GuideSourceOptions.manualUrl(8,true))
        assertEquals(GuideSourceOptions.manualUrl(9,false),GuideSourceOptions.manualUrl(9,true))
    }

    @Test fun statusRecognizesVettedEndpointsButNotArbitraryUrls() {
        assertEquals("AnZo",GuideJobs.kindFor(GuideSourceOptions.manualUrl(9,false)!!).publicName)
        assertEquals("Gabbarit Lite",GuideJobs.kindFor(GuideSourceOptions.manualUrl(8,false)!!).publicName)
        assertNull(GuideJobs.kindFor("https://veranzo.ru/other/epg.xml.gz?secret=fixture").publicName)
    }
}
