package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class GuideProbePlanTest {
    @Test fun checksManualChoicesBothMirrorsAndExactUniquePrivateUrls(){
        val entered="https://example.invalid/xml?key=a"
        val other="https://example.invalid/xml?key=b"
        val probes=GuideProbePlan.targets(true,entered,listOf(GuideJobs.LOGANET,entered,other),
            listOf(listOf(other,"https://example.invalid/other"),listOf(GuideJobs.FALLBACK)))
        assertEquals(10,probes.size)
        assertEquals(1,probes.count{it.address==GuideJobs.LOGANET})
        assertEquals(1,probes.count{it.address==GuideJobs.FALLBACK})
        assertEquals(1,probes.count{it.address==entered})
        assertEquals(1,probes.count{it.address==other})
        assertTrue(probes.any{it.address=="https://cdn.epg.one/ru.xml.gz"})
        assertTrue(probes.any{it.address=="https://cdn.epg.one/epg.xml"})
        assertTrue(probes.any{it.address=="https://cdn.epg.one/epg.xml.gz"})
        assertFalse(probes.any{it.toString().contains("example.invalid")||it.toString().contains("key=")})
    }

    @Test fun localMetadataIsReadFromOnlyTheHeader(){
        val bytes=("#EXTM3U url-tvg=\"./epg.xml,https://example.invalid/high.xml\"\n"+
            "#EXTINF:-1,Channel\nhttps://example.invalid/never-play.wav\n").byteInputStream()
        val links=GuideProbePlan.localHeader(bytes,"https://example.invalid/lists/all.m3u")
        assertEquals(listOf("https://example.invalid/lists/epg.xml","https://example.invalid/high.xml"),links)
        assertTrue(bytes.available()>0)
    }
}
