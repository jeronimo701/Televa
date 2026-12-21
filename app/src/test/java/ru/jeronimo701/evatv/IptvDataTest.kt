package ru.jeronimo701.evatv

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class IptvDataTest {
    @Test fun xmltvChannelIconsAcceptOnlyFirstValidExactUrl() {
        val text = """
            <tv>
                <channel id="sport"><display-name>Sport</display-name>
                    <icon src="javascript:alert(1)" />
                    <icon src="https://login:password@icons.example/reject.png"/>
                    <icon src="logos/relative.png"/>
                    <icon src="https://icons.example/wide.png?x=1&amp;y=2"/>
                    <icon src="https://icons.example/square.png"/>
                </channel>
                <channel id="news"><display-name>News</display-name><icon src="file:///not-an-image"/></channel>
                <programme channel="sport" start="20261218000000 +0000" stop="20261218003000 +0000">
                    <title>Sports</title><icon src="https://icons.example/programme.png"/>
                </programme>
                <programme channel="news" start="20261218000000 +0000" stop="20261218003000 +0000">
                    <title>Headlines</title>
                </programme>
            </tv>
        """.trimIndent()
        val logos = IptvData.parseGuide(text.byteInputStream()).associate { it.channelId to it.channelLogo }
        assertEquals("https://icons.example/wide.png?x=1&y=2", logos["sport"])
        assertNull(logos["news"])
        val streamed = mutableListOf<TvProgramme>()
        IptvData.parseGuide(text.byteInputStream(), channelNames = setOf("Sport"), onProgramme = streamed::add)
        assertEquals(listOf("sport"), streamed.map { it.channelId })
        assertEquals(logos["sport"], streamed.single().channelLogo)
    }


    @Test fun parsesCatalogWithRelativePathsAndAppAttributes() {
        val catalog = """
            #EXTM3U x-tvg-url="guide.xml.gz,https://guide.example/another.xml" url-tvg="https://guide.example/another.xml"
            #EXTINF:-1 tvg-id="news" group-title="Новости, HD" tvg-name="News" tvg-logo="img/news.png",Новости, Москва
            https://cdn.example/live/news.m3u8
            #EXTVLCOPT:http-user-agent=TEST
            backup/news.m3u8
            backup/news.m3u8
            #EXTINF:-1 x-logo="one" x-mailru="12" x-epg="first" x-hls="1",Первый
            #EXTGRP:Федеральные
            okru:provider-reference
            https://cdn.example/live/one
            #EXTINF:-1,Unsupported
            file:///tmp/secrets
        """.trimIndent()
        val p = IptvData.parsePlaylist("\uFEFF" + catalog, "https://list.example/a/channels.m3u8")
        assertEquals(listOf("https://list.example/a/guide.xml.gz", "https://guide.example/another.xml"), p.guideUrls)
        assertEquals(2, p.channels.size)
        val first = p.channels[0]
        assertEquals("Новости, Москва", first.name)
        assertEquals("Новости, HD", first.group)
        assertEquals("news", first.tvgId)
        assertEquals("https://list.example/a/img/news.png", first.logo)
        assertEquals(listOf("https://cdn.example/live/news.m3u8", "https://list.example/a/backup/news.m3u8"), first.urls)
        val other = p.channels[1]
        assertEquals("Федеральные", other.group)
        assertEquals("https://list.example/a/logos/one.png", other.logo)
        assertEquals("12", other.mailId)
        assertEquals("first", other.weekId)
        assertTrue(other.hls)
        assertEquals(listOf("https://cdn.example/live/one"), other.urls)
    }

    @Test fun rejectsSingleMediaAndMasterHls() {
        for (manifest in listOf(
            "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:4.0,\nseg-012.ts",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\n1080p.m3u8",
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                IptvData.parsePlaylist(manifest, "https://cdn.example/live.m3u8")
            }
        }
    }

    @Test fun resolvesAdvertisedArchiveAndRespectsRetention() {
        val source = "https://archive.example/ch.m3u8?from={utc}&until=${'$'}{end}&min={duration:60}"
        val ch = IptvData.parsePlaylist(
            "#EXTM3U\n#EXTINF:-1 tvg-id=\"ch\" catchup=\"default\" catchup-days=\"2\" catchup-source=\"$source\",Channel\nhttps://live.example/ch",
        ).channels.single()
        val t = TvProgramme("ch", 100_000, 3_700_000, "News")
        assertEquals("https://archive.example/ch.m3u8?from=100&until=3700&min=60", IptvData.archiveUrl(ch, t, 3_701_000))
        assertNull(IptvData.archiveUrl(ch, t, 3_699_000))
        assertNull(IptvData.archiveUrl(ch, t, 190_000_000))
        assertNull(IptvData.archiveUrl(ch, t.copy(channelId = "other"), 3_701_000))
        assertNull(IptvData.archiveUrl(ch.copy(catchupMode = "flussonic"), t, 3_701_000))
        assertNull(IptvData.archiveUrl(ch.copy(catchupSource = "https://archive.example/{wrong}"), t, 3_701_000))
        assertNull(IptvData.archiveUrl(ch.copy(catchupSource = "https://archive.example/current"), t, 3_701_000))
        assertNull(IptvData.archiveUrl(ch.copy(catchupSource = "file:///payload/{utc}"), t, 3_701_000))
    }

    @Test fun supportsAdvertisedLegacyShiftWithoutReplacingExistingQuery() {
        val ch = IptvData.parsePlaylist(
            "#EXTM3U\n#EXTINF:-1 timeshift=\"3\",Channel\nhttps://live.example/ch?demo=1",
        ).channels.single()
        val t = TvProgramme("ch", 100_000, 3_700_000, "News")
        assertEquals("https://live.example/ch?demo=1&utc=100&lutc=3701", IptvData.archiveUrl(ch, t, 3_701_000))
        assertNull(IptvData.archiveUrl(ch.copy(catchupMode = null), t, 3_701_000))
    }

    @Test fun parsesXmltvFromGzipWithTimezoneNamesAndCatchupId() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE tv SYSTEM "https://guide.example/absent.dtd">
            <tv>
              <programme channel="n" start="20270103100000 +03:00" stop="20270103110000 +0300" catchup-id="ep 13">
                <title>Новости &amp; погода</title>
                <title lang="en">News</title>
              </programme>
              <programme channel="n" start="20270103060000 +0000" stop="20270103070000 +0000"><title>До новостей</title></programme>
              <programme channel="n" start="20270103999900 +0000" stop="20270103070000 +0000"><title>Invalid</title></programme>
              <channel id="n"><display-name>Новости-Москва</display-name></channel>
            </tv>
        """.trimIndent()
        val buffer = ByteArrayOutputStream()
        GZIPOutputStream(buffer).use { it.write(xml.toByteArray(Charsets.UTF_8)) }
        val listing = IptvData.parseGuide(ByteArrayInputStream(buffer.toByteArray()))
        assertEquals(2, listing.size)
        val withId = TvChannel(name = "News", tvgId = "n", urls = emptyList())
        val byName = TvChannel(name = "Новости Москва", urls = emptyList())
        assertEquals(listOf("До новостей", "Новости & погода"), IptvData.programmesFor(withId, listing).map { it.title })
        assertEquals(IptvData.programmesFor(withId, listing), IptvData.programmesFor(byName, listing))
        assertEquals(IptvData.programmesFor(withId, listing), IptvData.programmesFor(byName.copy(tvgId = "other-provider-id"), listing))
        assertTrue(IptvData.programmesFor(byName, listing + listing[0].copy(channelId = "other")).isEmpty())
        assertEquals(3_600_000L, listing.first().stopMs - listing.first().startMs)
        assertEquals(listing[1].stopMs, listing.first().startMs)
        assertEquals("ep 13", listing.first().catchupId)
    }

    @Test fun rejectsXmlEntityDeclarationsRatherThanExpanding() {
        val xml = """<!DOCTYPE tv [<!ENTITY external SYSTEM "file:///not-a-real-external-entity">]>
            <tv><channel id="n"><display-name>&external;</display-name></channel></tv>"""
        assertThrows(org.xml.sax.SAXException::class.java) {
            IptvData.parseGuide(xml.byteInputStream())
        }
    }

    @Test fun advertisesArchiveOnlyFromSupportedTagAndUsesProgrammeIdentifierSafely() {
        val c = TvChannel(name = "Channel", urls = listOf("https://live.example/a"))
        val t = TvProgramme("other", 100_000, 102_000, "News", catchupId = "x&pin=1")
        assertNull(IptvData.archiveUrl(c, t, 102_001))
        assertEquals(
            "https://archive.example/a?id=x%26pin%3D1",
            IptvData.archiveUrl(c.copy(catchupMode = "default", catchupSource = "https://archive.example/a?id={catchup-id}"), t, 102_001),
        )
    }

    @Test fun guideRetainsExactChannelsAndOverlappingTimeWindow() {
        val xml = """<tv>
          <channel id="keep"><display-name>Kept</display-name></channel>
          <programme channel="keep" start="20261218080000 +0000" stop="20261218090000 +0000"><title>Before</title></programme>
          <programme channel="keep" start="20261218083000 +0000" stop="20261218093000 +0000"><title>Overlap</title></programme>
          <programme channel="KEEP" start="20261218090000 +0000" stop="20261218100000 +0000"><title>Other channel</title></programme>
          <programme channel="keep" start="20261218100000 +0000" stop="20261218103000 +0000"><title>After</title></programme>
        </tv>"""
        val from = java.time.Instant.parse("2026-12-18T09:00:00Z").toEpochMilli()
        val to = java.time.Instant.parse("2026-12-18T10:00:00Z").toEpochMilli()
        val matched = IptvData.parseGuide(xml.byteInputStream(), setOf("keep"), from, to)
        assertEquals(listOf("Overlap"), matched.map { it.title })
        assertEquals(listOf("Kept"), matched.single().channelNames)
        assertEquals(listOf("Overlap", "Other channel"), IptvData.parseGuide(xml.byteInputStream(), fromMs = from, toMs = to).map { it.title })
        assertEquals(matched, IptvData.programmesFor(TvChannel(name = "Other name", urls = emptyList(), weekId = "keep"), matched))
    }

    @Test fun mergesVariantsWithinGroupAndPreservesStreamArchiveMetadata() {
        val n = TvChannel(name = "News", group = "Main", tvgId = "news", urls = listOf("https://hd.example/news"))
        val hd = n.copy(name = "News HD", urls = listOf("https://hd.example/news", "https://second.example/news"),
            catchupMode = "append", catchupSource = "?start={utc}")
        val shift = n.copy(name = "News +2")
        val region = n.copy(name = "News Moscow")
        val wrongId = hd.copy(tvgId = "other")
        val rig = hd.copy(name = "News RIG", urls = listOf("https://third.example/news"))
        val wrongGroup = n.copy(group = "Local")
        val merged = IptvData.mergeChannels(listOf(n, hd, shift, wrongGroup, wrongId, rig, region))
        val first = merged.first()
        assertEquals(listOf("News", "News +2", "News", "News HD", "News Moscow"), merged.map { it.name })
        assertEquals(listOf("https://hd.example/news", "https://second.example/news", "https://third.example/news"), first.urls)
        val p = TvProgramme("news", 1_000L, 2_000L, "Test")
        assertEquals("https://hd.example/news?start=1", IptvData.archiveUrl(first, p, 3_000L))
        assertEquals("https://second.example/news?start=1", IptvData.archiveUrl(first, p, 3_000L, 1))
    }

    @Test fun fallsBackToTvgRecOnlyForLegacyStreams() {
        val listing = """
            #EXTM3U
            #EXTINF:-1 tvg-rec="0",News
            https://one.example/news
            #EXTINF:-1 tvg-rec="3" timeshift="bad",News HD
            https://two.example/news?token=xyz
            #EXTINF:-1 tvg-rec="7" timeshift="1",Timeshift
            https://timeshift.example/news
            #EXTINF:-1 tvg-rec="7" catchup="none",Disabled
            https://disabled.example/news
            #EXTINF:-1 tvg-rec="7" catchup-source="https://archive.example/news?at={utc}",Explicit
            https://explicit.example/news
        """.trimIndent()
        val channels = IptvData.mergeChannels(IptvData.parsePlaylist(listing).channels)
        val p = TvProgramme("test", 100_000, 110_000, "News")
        val twoDays = p.startMs + 172_800_000L
        assertNull(IptvData.archiveUrl(channels[0], p, twoDays))
        assertEquals(3, channels[0].streamMetadata.getValue(channels[0].urls[1]).catchupDays)
        assertEquals(
            "https://two.example/news?token=xyz&utc=100&lutc=172900",
            IptvData.archiveUrl(channels[0], p, twoDays, streamIndex = 1),
        )
        assertNull(IptvData.archiveUrl(channels[0], p, p.startMs + 4 * 86_400_000L, streamIndex = 1))
        assertEquals(1, channels[1].catchupDays)
        assertNull(IptvData.archiveUrl(channels[1], p, twoDays))
        assertNull(IptvData.archiveUrl(channels[2], p, twoDays))
        assertNull(channels[3].catchupDays)
        assertEquals("https://archive.example/news?at=100", IptvData.archiveUrl(channels[3], p, twoDays))
    }

    @Test fun guideRetainsRequestedDisplayNamesWithoutGuessing() {
        val xml = """<tv>
          <channel id="exact"><display-name>Exact</display-name></channel>
          <channel id="by-name"><display-name>  News HD </display-name></channel>
          <channel id="unmatched"><display-name>Unmatched</display-name></channel>
          <programme channel="exact" start="20261218080000 +0000" stop="20261218090000 +0000"><title>One</title></programme>
          <programme channel="by-name" start="20261218080000 +0000" stop="20261218090000 +0000"><title>Two</title></programme>
          <programme channel="unmatched" start="20261218080000 +0000" stop="20261218090000 +0000"><title>Three</title></programme>
        </tv>"""
        val listing = IptvData.parseGuide(xml.byteInputStream(), setOf("exact"), channelNames = setOf("NEWS-HD"))
        assertEquals(listOf("One", "Two"), listing.map { it.title })
        assertEquals(listOf("Two"), IptvData.programmesFor(TvChannel(name = "News HD", urls = emptyList()), listing).map { it.title })
        assertEquals(listOf("Two"), IptvData.parseGuide(xml.byteInputStream(), channelNames = setOf("News")).map { it.title })
    }

    @Test fun streamsAcceptedProgrammesToCallbackWithoutReturningAList() {
        val xml = """<tv>
          <channel id="matching"><display-name>News HD</display-name></channel>
          <programme channel="matching" start="20261218080000 +0000" stop="20261218090000 +0000"><title>One</title></programme>
          <programme channel="other" start="20261218080000 +0000" stop="20261218090000 +0000"><title>Other</title></programme>
        </tv>"""
        val emitted = ArrayList<TvProgramme>()
        val returned = IptvData.parseGuide(xml.byteInputStream(), channelNames = setOf("News HD")) { emitted += it }
        assertTrue(returned.isEmpty())
        assertEquals(listOf("One"), emitted.map { it.title })
        assertEquals(listOf("News HD"), emitted.single().channelNames)
    }

    @Test fun mergesArchiveSuffixButPreservesTimeZonesAndExplicitCatchup() {
        val listing = """
            #EXTM3U
            #EXTINF:-1 tvg-rec="3" tvg-id="world",Мир
            https://one.example/world
            #EXTINF:-1 tvg-id="world" catchup="default" catchup-source="https://archive.example/world?at={utc}",Мир (Архив)
            https://one.example/world
            #EXTINF:-1 tvg-id="world",Мир +7
            https://seven.example/world
            #EXTINF:-1 tvg-id="world" catchup="append" catchup-source="?at={utc}",Мир +7 [Архив]
            https://seven.example/world
            #EXTINF:-1 tvg-id="other",Мир (Архив)
            https://other.example/world
        """.trimIndent()
        val channels = IptvData.mergeChannels(IptvData.parsePlaylist(listing).channels)
        assertEquals(listOf("Мир", "Мир +7", "Мир (Архив)"), channels.map { it.name })
        assertEquals(listOf("https://one.example/world"), channels[0].urls)
        val p = TvProgramme("world", 100_000, 110_000, "News")
        assertEquals("https://archive.example/world?at=100", IptvData.archiveUrl(channels[0], p, 130_000))
        assertEquals("https://seven.example/world?at=100", IptvData.archiveUrl(channels[1], p, 130_000))
    }
    @Test fun resolvesStarVariantsWithoutBorrowingOtherTimezones() {
        val standard=TvProgramme("zvezda", 100, 200, "Standard", listOf("Звезда"))
        fun c(name:String,id:String?=null)=TvChannel(name=name,tvgId=id,urls=emptyList())
        for(name in listOf("Звезда HD","Звезда Архив","Звезда (Архив)","Звезда HD (Архив)")) {
            assertEquals(listOf(standard),IptvData.programmesFor(c(name),listOf(standard)))
            assertEquals(listOf(standard),IptvData.programmesFor(c(name,"other-provider-id"),listOf(standard)))
        }
        for(name in listOf("Звезда +2","Звезда +3 HD","Звезда +5 (Архив)","Звезда Регион")) {
            assertTrue(IptvData.programmesFor(c(name),listOf(standard)).isEmpty())
        }
        val hd=standard.copy(channelId="zvezda-hd",title="HD",channelNames=listOf("Звезда HD"))
        val second=hd.copy(channelId="duplicate",title="Duplicate")
        assertEquals(listOf(hd),IptvData.programmesFor(c("Звезда HD"),listOf(standard,hd)))
        assertEquals(listOf(standard),IptvData.programmesFor(c("Звезда HD","zvezda"),listOf(standard,hd)))
        assertTrue(IptvData.programmesFor(c("Звезда Архив"),listOf(hd,second)).isEmpty())
        assertEquals(listOf(hd),IptvData.programmesFor(c("Звезда Архив"),listOf(hd)))
        val xml="""
            <tv>
              <channel id="provider-star"><display-name>Звезда</display-name></channel>
              <programme channel="provider-star" start="20261218040000 +0000" stop="20261218050000 +0000"><title>Star</title></programme>
            </tv>
        """.trimIndent()
        assertEquals("Star",IptvData.parseGuide(xml.byteInputStream(),channelNames=setOf("Звезда (Архив)")).single().title)
        assertTrue(IptvData.parseGuide(xml.byteInputStream(),channelNames=setOf("Звезда +2")).isEmpty())
    }

    @Test fun archiveUsesVerifiedAliasTimesButNeverForeignEventIds() {
        val p=TvProgramme("epgx-demo",100_000,160_000,"Past",listOf("Звезда"),"foreign-id")
        val channel=TvChannel(name="Звезда (Архив)",tvgId="provider-zvezda",urls=listOf("https://example.test/live.m3u8"),
            catchupMode="append",catchupSource="?utc={utc}",catchupDays=3)
        assertNull(IptvData.archiveUrl(channel,p,180_000))
        assertEquals("https://example.test/live.m3u8?utc=100",IptvData.archiveUrl(channel,p,180_000,allowScheduleAlias=true))
        assertNull(IptvData.archiveUrl(channel.copy(name="Звезда +2"),p,180_000,allowScheduleAlias=true))
        assertNull(IptvData.archiveUrl(channel.copy(catchupSource="?id={catchup-id}"),p,180_000,allowScheduleAlias=true))
    }

}
