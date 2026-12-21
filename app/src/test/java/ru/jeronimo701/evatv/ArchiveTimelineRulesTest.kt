package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class ArchiveTimelineRulesTest {
    @Test fun windowAndProgrammeCoordinatesAreDifferent() {
        val programme=5_700_000L
        assertEquals(1_830_000L, ArchiveTimelineRules.position(1_800_000L,30_000L,programme))
        assertEquals(30_000L, ArchiveTimelineRules.inWindow(1_830_000L,1_800_000L,60_000L))
        assertNull(ArchiveTimelineRules.inWindow(3_000_000L,1_800_000L,60_000L))
        assertNull(ArchiveTimelineRules.inWindow(5_000L,1_800_000L,60_000L))
        assertEquals(programme,ArchiveTimelineRules.position(programme,1_000L,programme))
        assertEquals(programme-1,ArchiveTimelineRules.target(programme,programme))
        assertEquals(60_000L,ArchiveTimelineRules.localLength(60_000L,programme))
    }

    @Test fun timeAddressedArchiveReopensAtOffsetWithoutChangingProgrammeEnd() {
        val channel=IptvData.parsePlaylist("""
            #EXTM3U
            #EXTINF:-1 tvg-id="qa" catchup="append" catchup-days="7" catchup-source="?offset=-{offset}&utcstart={timestamp}&end={end}&duration={duration}",QA
            https://example.test/q.m3u8
        """.trimIndent()).channels.single()
        val p=TvProgramme("qa",100_000L,7_300_000L,"QA")
        val actual=IptvData.archiveUrl(channel,p,10_000_000L,positionMs=1_800_000L)
        assertEquals("https://example.test/q.m3u8?offset=-8100&utcstart=10000&end=7300&duration=5400",actual)
        assertNull(IptvData.archiveUrl(channel,p,10_000_000L,positionMs=7_200_000L))
    }

    @Test fun opaqueRecordingIdDoesNotPretendToSupportReopening() {
        val channel=IptvData.parsePlaylist("""
            #EXTM3U
            #EXTINF:-1 tvg-id="qa" catchup="default" catchup-source="https://example.test/{catchup-id}?start={start}",QA
            https://example.test/q.m3u8
        """.trimIndent()).channels.single()
        val p=TvProgramme("qa",100_000L,7_300_000L,"QA",catchupId="video")
        assertNotNull(IptvData.archiveUrl(channel,p,10_000_000L))
        assertNull(IptvData.archiveUrl(channel,p,10_000_000L,positionMs=60_000L))
    }

    @Test fun activeProgrammeUsesOnlyAlreadyAiredMinutesAndOnlyArchiveCapableSource() {
        val noArchive="https://live.example/noarchive.m3u8"
        val restart="https://live.example/archive.m3u8"
        val channel=TvChannel("Новости",urls=listOf(noArchive,restart),tvgId="news",
            streamMetadata=mapOf(restart to TvStreamMetadata(tvgId="news",weekId=null,mailId=null,catchupMode="append",catchupDays=7,hls=true,
                catchupSource="?utc={utc}&end={end}&duration={duration}")))
        val programme=TvProgramme("news",100_000,900_000,"Новости")
        assertTrue(IptvData.archiveSources(channel,programme,260_000).isEmpty())
        assertEquals(listOf("https://live.example/archive.m3u8?utc=100&end=260&duration=160" to 1),
            IptvData.archiveSources(channel,programme,260_000,allowInProgress=true))
        assertEquals("https://live.example/archive.m3u8?utc=140&end=260&duration=120",
            IptvData.archiveUrl(channel,programme,260_000,1,positionMs=40_000,allowInProgress=true))
        assertNull(IptvData.archiveUrl(channel,programme,260_000,1,positionMs=160_000,allowInProgress=true))
        assertTrue(IptvData.archiveSources(channel,programme,90_000,allowInProgress=true).isEmpty())
        assertEquals(160_000L,ArchiveTimelineRules.availableLength(100_000,900_000,260_000))
        assertEquals(800_000L,ArchiveTimelineRules.availableLength(100_000,900_000,950_000))
    }

    @Test fun currentOpaqueCatchupIdIsNotAssumedToBeAnAvailableRecording() {
        val source="https://live.example/ch.m3u8"
        val channel=TvChannel("Новости",urls=listOf(source),tvgId="news",catchupMode="default",
            catchupSource="https://archive.example/programme/{catchup-id}")
        val programme=TvProgramme("news",100_000,900_000,"Новости",catchupId="entry")
        assertNull(IptvData.archiveUrl(channel,programme,260_000,allowInProgress=true))
        assertEquals("https://archive.example/programme/entry",IptvData.archiveUrl(channel,programme,950_000))
    }
}
