package ru.jeronimo701.evatv

import java.io.File
import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class StarterCatalogueTest {
    @Test fun starterOnlyOnMainWithoutValidCache() {
        assertEquals("catalog/starter-main.m3u",StarterCatalogue.asset("standard",false,false))
        assertNull(StarterCatalogue.asset("standard",false,true))
        for(mode in listOf("upstream","custom-abc","imported","imported-abc"))
            assertNull(StarterCatalogue.asset(mode,mode.startsWith("custom"),false))
        assertNull(StarterCatalogue.asset("standard",true,false))
    }
    @Test fun networkSlowOrOfflineStillHasStarterAndBackgroundRefresh() {
        assertTrue(PlaylistRefreshPolicy.shouldRefresh(false,false,-1,6,true,true))
        assertFalse(PlaylistRefreshPolicy.shouldRefresh(false,false,-1,-1,true,true))
        assertEquals(800L,PlaylistRefreshPolicy.BACKGROUND_DELAY_MS)
        assertFalse(PlaylistRefreshPolicy.acceptReplacement(false,293,2))
        assertTrue(PlaylistRefreshPolicy.acceptReplacement(false,293,457))
    }
    @Test fun autoNeverDownloadsOwnQuickSource() {
        val sources=GuideSourceOptions.sources(0,false,false,emptyList(),"",emptyList())
        assertTrue(sources.isEmpty())
        assertFalse(GuideSourceOptions.mode(0)==GuideSourceOptions.TELEVA_MODE)
    }
    @Test fun actualBundledStarterParsesWithoutNetworkAndContainsNoSignedQuery() {
        val f=System.getenv("TELEVA_STARTER")?.let(::File)
            ?: File("src/main/assets/catalog/starter-main.m3u").takeIf(File::isFile)
            ?: File("app/src/main/assets/catalog/starter-main.m3u")
        assertTrue("Missing starter metadata fixture",f.isFile)
        val text=f.readText()
        val start=System.nanoTime()
        val parsed=IptvData.parsePlaylist(text,"https://raw.githubusercontent.com/jeronimo701/tv-channels-list/main/channels.m3u")
        val grouped=IptvData.mergeChannels(parsed.channels,IptvData.DEFAULT_EXTRA_MERGE_SUFFIXES)
        val ms=(System.nanoTime()-start)/1_000_000.0
        assertTrue(parsed.channels.size>=200)
        assertTrue(grouped.size>=100)
        assertTrue(parsed.guideUrls.isEmpty())
        for(line in text.lineSequence().filter{it.isNotBlank()&&!it.startsWith("#")}) {
            val u=URI(line)
            assertTrue(u.scheme=="https"||u.scheme=="http")
            assertTrue(u.rawUserInfo.isNullOrEmpty());assertTrue(u.rawQuery.isNullOrEmpty());assertTrue(u.rawFragment.isNullOrEmpty())
        }
        println("Actual starter local parse: bytes=${f.length()}, raw=${parsed.channels.size}, grouped=${grouped.size}, parse+mergeMs=$ms")
    }
    @Test fun entryPointRendersEmptyGridAndFooterBeforeStartingNetwork() {
        val relative="src/main/java/ru/jeronimo701/evatv/"
        val root=File(relative).takeIf(File::isDirectory)?:File("app/$relative")
        val main=File(root,"MainActivity.kt").readText()
        val create=main.substringAfter("override fun onCreate(state: Bundle?)").substringBefore("override fun onConfigurationChanged")
        assertTrue(create.indexOf("makeScreen()")<create.indexOf("redraw()"))
        assertTrue(create.indexOf("redraw()") in 1 until create.indexOf("refreshPlaylist(false"))
        val refresh=main.substringAfter("private fun refreshPlaylist(force").substringBefore("private fun install(")
        assertTrue(refresh.indexOf("StarterCatalogue.asset")<refresh.indexOf("playlistNetwork.execute"))
        assertTrue(refresh.indexOf("install(usable,key")<refresh.indexOf("playlistNetwork.execute"))
        assertTrue(refresh.contains("fresh!=null&&(force||usable==null)"))
        assertTrue(refresh.contains("ticket!=loadEpoch"))
        val grid=File(root,"ChannelGrid.kt").readText()
        assertTrue(grid.contains("Category(\"settings\", \"Настройки\", emptyList())"))
    }
}
