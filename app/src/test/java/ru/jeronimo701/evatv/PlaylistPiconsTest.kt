package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class PlaylistPiconsTest {
    private val catalog=PlaylistPicons(sequenceOf(
        "qa\tactual-file.png\tStation",
        "qa2\tshift.png\tStation +2",
        "dup1\tone.png\tSame",
        "dup2\ttwo.png\tSame"))
    private fun list(guide:String,id:String="",title:String="Station",logo:String="") =
        IptvData.parsePlaylist(
            "#EXTM3U url-tvg=\"$guide\"\n#EXTINF:-1 tvg-id=\"$id\" tvg-logo=\"$logo\",$title\nhttps://example.test/stream\n")
    @Test fun ownGuideLogosDoNotDependOnDownloadedGuide() {
        val source="https://iptvx.one/EPG"
        assertEquals("https://abc.doas.top/picons/actual-file.png",catalog.bind(list(source,"qa")).channels.single().logo)
        assertEquals("https://abc.doas.top/picons/actual-file.png",catalog.bind(list(source,title="Station HD")).channels.single().logo)
        assertEquals("https://abc.doas.top/picons/shift.png",catalog.bind(list(source,title="Station +2 HD")).channels.single().logo)
        assertNull(catalog.bind(list(source,title="Same")).channels.single().logo)
        assertNull(catalog.bind(list(source,title="Station +7")).channels.single().logo)
    }
    @Test fun explicitLogosWinAndUnrelatedSourcesAreUntouched() {
        val original="https://example.test/custom.png"
        assertEquals(original,catalog.bind(list("https://iptvx.one/EPG","qa",logo=original)).channels.single().logo)
        for(url in listOf("https://iptvx.one.example.test/EPG","https://iptvx.one/other","https://another.test/guide.xml")){
            assertNull(catalog.bind(list(url,"qa")).channels.single().logo)
        }
    }
}
