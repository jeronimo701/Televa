package ru.jeronimo701.evatv

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class ArchiveAndLogosRegressionTest {
    @Test fun epgOneLogoCanFollowItsOfficialRedirectButNotUnrelatedHosts() {
        val epg=URI("http://epg.one/img2/50.png")
        val target = URI("http://ru.epg.one/img2/50.png")
        assertTrue(LogoRedirectRules.permitted(epg,target))
        assertTrue(LogoRedirectRules.permitted(URI("https://epg.one/img2/50.png"),target))
        assertFalse(LogoRedirectRules.permitted(epg,URI("http://ru.epg.one/img2/50.png?token=abc")))
        assertFalse(LogoRedirectRules.permitted(epg, URI("https://epg.one.example/img2/50.png")))
        assertFalse(LogoRedirectRules.permitted(epg, URI("http://127.0.0.1/private")))
        assertFalse(LogoRedirectRules.permitted(URI("https://epg.one/a"), URI("http://epg.one/b")))
    }

    @Test fun archiveUsesOnlyTheArchiveVariantAndPreservesItsOriginalLabel() {
        val input = """
            #EXTM3U
            #EXTINF:-1 tvg-id="zvezda",Звезда
            https://example.test/zvezda.m3u8
            #EXTINF:-1 tvg-id="zvezda",Звезда HD
            https://example.test/zvezda-hd.m3u8
            #EXTINF:-1 tvg-id="zvezda" catchup="append" catchup-days="7" catchup-source="?offset=-${'$'}{offset}&utcstart=${'$'}{timestamp}",Звезда (Архив)
            https://example.test/zvezda-archive.m3u8
            #EXTINF:-1 tvg-id="zvezda2",Звезда +2
            https://example.test/zvezda2.m3u8
        """.trimIndent()
        val channels = IptvData.mergeChannels(IptvData.parsePlaylist(input).channels)
        assertEquals(2, channels.size)
        val c = channels.first()
        assertEquals(listOf("Звезда","Звезда HD","Звезда (Архив)"), c.urls.indices.map { IptvData.streamLabel(c,it) })
        val p = TvProgramme("126",100_000L,160_000L,"Запись",listOf("Звезда HD"))
        assertEquals(listOf("https://example.test/zvezda-archive.m3u8?offset=-80&utcstart=180" to 2),
            IptvData.archiveSources(c,p,180_000L))
        assertTrue(IptvData.archiveSources(c,p,159_000L).isEmpty())
        assertTrue(IptvData.archiveSources(c,p.copy(channelNames=listOf("Звезда +2")),180_000L).isEmpty())
    }

    @Test fun knownArchivePlaceholderIsNotTreatedAsPlayback() {
        assertTrue(ArchivePlaybackRules.isArchivePlaceholder("zabava-block-htvod.cdn.ngenix.net"))
        assertFalse(ArchivePlaybackRules.isArchivePlaceholder("zabava-htlive.cdn.ngenix.net"))
        assertFalse(ArchivePlaybackRules.isArchivePlaceholder("zabava-block-htvod.cdn.ngenix.net.example"))
    }
}
