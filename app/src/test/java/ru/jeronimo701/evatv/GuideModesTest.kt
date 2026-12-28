package ru.jeronimo701.evatv
import org.junit.Assert.*
import org.junit.Test
class GuideModesTest {
    @Test fun eightOwnVariantsResolveOnlyPublishedNetworkSource(){
        assertEquals(8,GuideSourceOptions.televaIds.size)
        for(id in GuideSourceOptions.televaIds){
            assertEquals(GuideSourceOptions.TELEVA_MODE,GuideSourceOptions.mode(id))
            assertFalse(GuideSourceOptions.labels[id].contains("готовится"))
            assertEquals(TelevaEpgPlan.url(id),GuideSourceOptions.manualUrl(id))
            assertEquals(listOf(TelevaEpgPlan.url(id)),GuideSourceOptions.sources(id,true,true,listOf("https://valid.example/epg"),"https://valid.example/custom",listOf("https://valid.example/extra")))
            assertEquals(GuideSourceOptions.Selection(id,"https://valid.example/custom"),GuideSourceOptions.selection(id,"https://ignored.example/", "https://valid.example/custom"))
            assertEquals(id,LanGuideInputs.chooseSource(4,id,true,false,true))
        }
    }
    @Test fun autoUsesPlaylistMetadataAndOldUserArtwork(){
        val urls=listOf("https://example.invalid/programme.xml")
        assertEquals(urls,GuideSourceOptions.sources(0,false,true,urls,"",emptyList()))
        assertEquals(listOf("https://epg.one/epg.xml.gz")+urls,GuideSourceOptions.sources(0,true,true,urls,"",emptyList()))
        assertEquals(listOf("https://epg.one/epg2.xml.gz")+urls,GuideSourceOptions.sources(0,true,false,urls,"",emptyList()))
        assertEquals(urls,GuideSourceOptions.sources(3,false,false,urls,"",emptyList()))
    }
    @Test fun manualPresetsRemainEditableButDoNotOverwriteStoredCustom(){
        val saved="https://example.invalid/original.xml"
        val edited="https://example.invalid/edited.xml"
        for(id in GuideSourceOptions.manualIds.filter{it!=4&&it!=3}){
            assertEquals(GuideSourceOptions.MANUAL_MODE,GuideSourceOptions.mode(id))
            val prefill=GuideSourceOptions.editableUrl(id,saved)
            assertTrue(prefill.startsWith("https://"))
            assertEquals(GuideSourceOptions.Selection(id,saved),GuideSourceOptions.selection(id,prefill,saved))
            assertEquals(GuideSourceOptions.Selection(4,edited),GuideSourceOptions.selection(id,edited,saved))
        }
        assertNull(GuideSourceOptions.selection(4,"not a link",saved))
        assertEquals(GuideSourceOptions.Selection(4,edited),GuideSourceOptions.selection(4,edited,saved))
        assertEquals(GuideSourceOptions.Selection(3,saved),GuideSourceOptions.selection(3,"",saved))
        assertEquals(GuideSourceOptions.Selection(0,saved),GuideSourceOptions.selection(0,"",saved))
    }
    @Test fun loraxExactVerifiedPresetUrls(){
        assertEquals(listOf("epg2.xml.gz","epg.xml.gz","epg.xml","EPG_LITE.xml.gz").map{"https://raw.githubusercontent.com/Lorax121/epg_v2/main/data/"+it}, (13..16).map{GuideSourceOptions.manualUrl(it)})
    }
    @Test fun builtInDisplayOrderPreservesSourceKeys(){
        assertEquals("fork",BuiltInPlaylists.sourceAt(0))
        assertEquals("default",BuiltInPlaylists.sourceAt(1))
        assertEquals(0,BuiltInPlaylists.position("fork"))
        assertEquals(1,BuiltInPlaylists.position("default"))
        assertTrue(BuiltInPlaylists.defaultFork(null,false,false,false))
        assertFalse(BuiltInPlaylists.defaultFork(null,false,false,true))
        assertTrue(BuiltInPlaylists.defaultFork(null,false,true,false))
        assertFalse(BuiltInPlaylists.defaultFork(false,true,true,true))
        assertTrue(BuiltInPlaylists.defaultFork(true,false,false,true))
        assertEquals("default",LocalTvSettings(fork=false).sourceId())
        assertEquals("fork",LocalTvSettings(fork=true).sourceId())
        val custom=NamedTvPlaylist("legacy-url","Мой","https://example.invalid/test.m3u")
        val active=LocalTvSettings(namedPlaylists=listOf(custom)).withSource(custom.id)
        assertTrue(active.custom)
        assertEquals(custom.id,active.sourceId())
        assertEquals(custom.url,active.playlistUrl)
    }
}
