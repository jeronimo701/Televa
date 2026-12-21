package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class LiveStartProbeTest {
    private fun match(type:String,data:String)=data.toByteArray().let{LiveStartProbe.looksLikeMedia(type,it,it.size)}
    @Test fun recognizesWorkingMediaSignaturesWithoutAcceptingErrorPages(){
        assertTrue(match("application/octet-stream","#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\nvariant.m3u8"))
        assertTrue(match("application/vnd.apple.mpegurl","#EXTM3U\n#EXTINF:6.0,\nsegment.ts"))
        assertTrue(match("audio/wav","RIFFabcdWAVEfmt"))
        assertFalse(match("text/html","<body>not found</body>"))
        assertFalse(match("video/mp2t","{\"error\":\"provider denied the stream\"}"))
        assertFalse(match("application/x-mpegurl","#EXTM3U\n#EXT-X-VERSION:3\n"))
    }

    @Test fun backgroundRacingIsLimitedToKnownPublicLoganetLinks(){
        assertTrue(LiveStartProbe.isPublicLoganet("https://raw.githubusercontent.com/loganettv/playlists/main/all.m3u"))
        assertTrue(LiveStartProbe.isPublicLoganet("https://raw.githubusercontent.com/loganettv/playlists/refs/heads/main/all.m3u"))
        assertFalse(LiveStartProbe.isPublicLoganet("https://raw.githubusercontent.com/example/private/main/all.m3u"))
        assertFalse(LiveStartProbe.isPublicLoganet("https://raw.githubusercontent.com.example.test/loganettv/playlists/main/all.m3u"))
        assertFalse(LiveStartProbe.isPublicLoganet("https://raw.githubusercontent.com/loganettv/playlists/main/all.m3u?credential=test"))
    }
}
