package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class MergeSuffixRulesTest {
    private fun channel(name: String, path: String, id: String? = "same", group: String = "Shows") =
        TvChannel(name = name, group = group, tvgId = id, urls = listOf("https://example.test/$path"))

    @Test fun combinesOrigVariantsWithConflictingIdsAndRetainsTheirOwnLabels() {
        val listing = """
            #EXTM3U
            #EXTINF:-1 tvg-id="red-hd-orig" group-title="Shows",.red HD orig
            https://example.test/red-hd-orig
            #EXTINF:-1 tvg-id="black" group-title="Shows",.black
            https://example.test/black
            #EXTINF:-1 tvg-id="red" group-title="Shows",.red
            https://example.test/red
            #EXTINF:-1 tvg-id="red-orig" group-title="Shows" catchup="append" catchup-source="?at={utc}",.red orig
            https://example.test/red-orig
            #EXTINF:-1 tvg-id="black-orig" group-title="Shows",.black orig
            https://example.test/black-orig
            #EXTINF:-1 tvg-id="scifi" group-title="Shows",.sci-fi
            https://example.test/scifi
            #EXTINF:-1 tvg-id="scifi-orig" group-title="Shows",.sci-fi HD orig
            https://example.test/scifi-orig
            #EXTINF:-1 tvg-id="two" group-title="Shows",2x2
            https://example.test/two
            #EXTINF:-1 tvg-id="two-orig" group-title="Shows",2x2 orig
            https://example.test/two-orig
        """.trimIndent()
        val cards = IptvData.mergeChannels(IptvData.parsePlaylist(listing).channels)
        assertEquals(listOf(".red", ".black", ".sci-fi", "2x2"), cards.map { it.name })
        val red = cards.first()
        assertEquals("red", red.tvgId)
        assertEquals(listOf(".red", ".red HD orig", ".red orig"), red.urls.indices.map { IptvData.streamLabel(red, it) })
        assertEquals(listOf("red", "red-hd-orig", "red-orig"), red.urls.map { red.streamMetadata[it]?.tvgId })
        val show = TvProgramme("red", 1_000L, 2_000L, "Show", channelNames = listOf(".red"))
        assertEquals(listOf("https://example.test/red-orig?at=1" to 2), IptvData.archiveSources(red, show, 3_000))
    }

    @Test fun optionalSettingsOnlyStripRecognizedTrailingTokens() {
        val channels = listOf(
            channel("News", "a"),
            channel("News HD", "b"),
            channel("News FHD", "c"),
            channel("News orig", "d"),
            channel("News [plus-tag]", "e", id = "alternate"),
            channel("News original", "f"),
            channel("News orig Special", "g"),
        )
        val defaults = IptvData.mergeChannels(channels)
        assertEquals(listOf("News", "News [plus-tag]", "News original", "News orig Special"), defaults.map { it.name })
        val off = IptvData.mergeChannels(channels, emptySet())
        assertEquals(listOf("News", "News HD", "News orig", "News [plus-tag]", "News original", "News orig Special"), off.map { it.name })
        assertEquals(2, off[0].urls.size)
        val enabled = IptvData.parseMergeSuffixes("PLUS-tag; plus-TAG,\t HD  orig [foo] +2 * .*")
        assertEquals(setOf("plus-tag", "hd", "orig"), enabled)
        assertEquals(5, IptvData.mergeChannels(channels, enabled).first().urls.size)
        assertEquals(24, IptvData.parseMergeSuffixes((1..80).joinToString(",") { "tag$it" }).size)
    }

    @Test fun doesNotMergeGroupsRegionsTimeShiftsOrAmbiguousStandardIds() {
        val channels = listOf(
            channel("News orig", "original", "orig"),
            channel("News", "normal", "normal"),
            channel("News HD", "hd-other", "hd-other"),
            channel("News orig", "local", "local", "Local"),
            channel("News Moscow orig", "moscow", "moscow"),
            channel("News +2 orig", "plus2", "plus2"),
            channel("News +3 orig", "plus3", "plus3"),
            channel("News +5 orig", "plus5", "plus5"),
        )
        assertEquals(channels.size, IptvData.mergeChannels(channels).size)
        val channelWithDuplicateTag = listOf(
            channel("News", "normal", "normal"),
            channel("News orig", "original-a", "orig-a"),
            channel("News orig", "original-b", "orig-b"),
        )
        assertEquals(3, IptvData.mergeChannels(channelWithDuplicateTag).size)
    }

    @Test fun inheritsLogoFromAnyParsedStreamRegardlessOfOrderOrRepresentative() {
        val listing = """
            #EXTM3U
            #EXTINF:-1 tvg-id="red-hd" tvg-logo="file:///not-a-logo",.red HD orig
            https://example.test/hd
            #EXTINF:-1 tvg-id="red-orig",.red orig
            https://example.test/orig
            #EXTINF:-1 tvg-id="red",.red
            https://example.test/normal
            #EXTINF:-1 tvg-id="red-sd" tvg-logo="https://example.test/red.png",.red SD orig
            https://example.test/sd
            #EXTINF:-1 tvg-id="red-fhd",.red FHD orig
            https://example.test/fhd
        """.trimIndent()
        val playlist = IptvData.parsePlaylist(listing)
        val variants = playlist.channels
        for (i in variants.indices) {
            val ordered = variants.drop(i) + variants.take(i)
            val card = IptvData.mergeChannels(ordered).single()
            assertEquals(".red", card.name)
            assertEquals("red", card.tvgId)
            assertEquals(5, card.urls.size)
            assertEquals("https://example.test/red.png", card.logo)

            val withoutPlain = IptvData.mergeChannels(ordered.filterNot { it.name == ".red" }).single()
            assertEquals(4, withoutPlain.urls.size)
            assertEquals("https://example.test/red.png", withoutPlain.logo)
        }
    }
}