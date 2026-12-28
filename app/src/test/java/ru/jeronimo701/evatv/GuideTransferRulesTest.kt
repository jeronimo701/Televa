package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class GuideTransferRulesTest {
    @Test fun onlyTheKnownPublicFilesUseRangeRetry() {
        assertTrue(GuideTransferRules.isEpgOne("https://cdn.epg.one/epg2.xml.gz"))
        assertTrue(GuideTransferRules.isEpgOne("https://cdn.epg.one/epg.xml"))
        assertTrue(GuideTransferRules.isEpgOne("https://epg.one/epg2.xml.gz"))
        assertTrue(GuideTransferRules.isEpgOne("https://epg.one/ru.xml.gz"))
        assertFalse(GuideTransferRules.isEpgOne("https://epg.one/epg.xml?key=private"))
        assertFalse(GuideTransferRules.isEpgOne("https://cdn.epg.one/epg.xml?key=private"))
        assertFalse(GuideTransferRules.isEpgOne("https://example.org/epg.xml"))
    }
    @Test fun validatesCompleteResponseBoundaries() {
        assertEquals(11_164_536L, GuideTransferRules.completeRange("bytes 0-11164535/11164536",11_164_536))
        assertEquals(11_164_536L, GuideTransferRules.completeRange("bytes 0-11164535/11164536",0))
        assertNull(GuideTransferRules.completeRange("bytes 0-1048575/11164536",1_048_576))
        assertNull(GuideTransferRules.completeRange("bytes 1-11164535/11164536",11_164_535))
        assertNull(GuideTransferRules.completeRange("bytes 0-11164535/11164536",3))
    }
}
