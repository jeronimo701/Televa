package ru.jeronimo701.evatv
import java.io.*
import org.junit.Assert.*
import org.junit.Test
class SettingsBackupWireTest {
    @Test fun typedMapAndStablePathValidation(){
        val map=mapOf("custom" to true,"guide_choice" to 1,"playlist" to "https://example.test/private?token=synthetic",
            "favorites" to setOf("Channel"),"startup_resume_custom-"+"a".repeat(32) to false)
        val out=ByteArrayOutputStream()
        DataOutputStream(out).use{SettingsBackupWire.putMap(it,map,SettingsBackupWire::allowed)}
        val back=DataInputStream(ByteArrayInputStream(out.toByteArray())).use{SettingsBackupWire.getMap(it,SettingsBackupWire::allowed)}
        assertEquals(map,back)
        assertTrue(SettingsBackupWire.safeFile("playlist-custom-"+"a".repeat(32)+".m3u"))
        assertTrue(SettingsBackupWire.safeFile("imported.m3u"))
        for(bad in listOf("../secret","/storage/secret.m3u","playlist-custom-a.m3u","imported-a.m3u","playlist-standard.m3u.bak"))
            assertFalse(SettingsBackupWire.safeFile(bad))
        assertFalse(SettingsBackupWire.allowed("guide_choice","1"))
        assertFalse(SettingsBackupWire.allowed("unknown",true))
    }
    @Test fun rejectsUnknownTypesAndDuplicateKeys(){
        val out=ByteArrayOutputStream()
        assertThrows(Exception::class.java){DataOutputStream(out).use{SettingsBackupWire.putMap(it,mapOf("custom" to "wrong"),SettingsBackupWire::allowed)}}
        val dup=ByteArrayOutputStream()
        DataOutputStream(dup).use{d->
            d.writeInt(2)
            repeat(2){TransferEnvelope.putString(d,"custom",256);d.writeByte(1);d.writeBoolean(true)}
        }
        assertThrows(Exception::class.java){DataInputStream(ByteArrayInputStream(dup.toByteArray())).use{SettingsBackupWire.getMap(it,SettingsBackupWire::allowed)}}
    }
    @Test fun restorePanelPreferenceFromExplicitAndLegacyBackup(){
        val current=mapOf("playback_panel_style" to "DOCK","playback_panel_dock_size" to 135,
            "playback_panel_dock_gap" to 7,"playback_panel_dock_outline" to false,
            "playback_panel_opacity" to 60,"guide_choice" to 1)
        val backup=mapOf("playback_panel_style" to "SPLIT","playback_panel_split_left" to 4,"guide_choice" to 5)
        val out=ByteArrayOutputStream()
        DataOutputStream(out).use{SettingsBackupWire.putMap(it,backup,SettingsBackupWire::allowed)}
        val restored=DataInputStream(out.toByteArray().inputStream()).use{SettingsBackupWire.getMap(it,SettingsBackupWire::allowed)}
        assertEquals(backup,SettingsBackupWire.preserveMissingPanel(restored,current))
        val legacy=mapOf("guide_choice" to 10)
        val result=SettingsBackupWire.preserveMissingPanel(legacy,current)
        assertEquals("DOCK",result["playback_panel_style"])
        assertEquals(135,result["playback_panel_dock_size"])
        assertEquals(60,result["playback_panel_opacity"])
        assertEquals(10,result["guide_choice"])
        assertEquals("DOCK",SettingsBackupWire.preserveMissingPanel(legacy,emptyMap())["playback_panel_style"])
        assertEquals("STANDARD",SettingsBackupWire.preserveMissingPanel(mapOf("playback_panel_style" to "STANDARD"),current)["playback_panel_style"])
    }
    @Test fun everyUserPreferenceKeyRoundTripsIncludingDynamicProfileAndPanel(){
        val root=File("app/src/main/java/ru/jeronimo701/evatv/MainActivity.kt").takeIf{it.isFile}?:File("src/main/java/ru/jeronimo701/evatv/MainActivity.kt")
        val text=root.readText()
        val keys=Regex("""(?:getBoolean|getInt|getString|getStringSet|putBoolean|putInt|putString|putStringSet)\("([^"]+)"""").findAll(text).map{it.groupValues[1]}.toMutableSet()
        keys+=listOf("palette_grid","palette_shelves","show_favorites","show_recent","numbers","compact_channel_numbers","control_mode","show_screen_remote","channel_fullscreen","minimize_instead_of_exit","archive_resume","reverse_live_vertical","card_density")
        val profiles=listOf("standard","upstream","custom-"+"a".repeat(32),"imported","imported-legacy","imported-aabbccdd-1234-4567-89ab-123456789abc")
        for(profile in profiles){keys+="startup_resume_"+profile;keys+="last_live_"+profile}
        keys+="hidden_"+"b".repeat(32)
        for(style in listOf("standard","split","dock"))for(field in listOf("size","left","right","gap","outline"))keys+="playback_panel_"+style+"_"+field
        val map=keys.associateWith{key->
            when(SettingsBackupWire.expected(key)){1->true;2->42;3->"synthetic";4->setOf("synthetic");else->error("Uncovered user preference: "+key)}
        }
        val out=ByteArrayOutputStream()
        DataOutputStream(out).use{SettingsBackupWire.putMap(it,map,SettingsBackupWire::allowed)}
        val restored=DataInputStream(out.toByteArray().inputStream()).use{SettingsBackupWire.getMap(it,SettingsBackupWire::allowed)}
        assertEquals(map,restored)
        assertTrue(text.contains("settingsRow(appearanceCard,45){addView(button(\"Панель плеера\""))
        assertFalse(text.contains("settingsRow(playbackCard,10){addView(button(\"Панель плеера\""))
        println("Roundtrip persisted UI keys="+keys.size)
    }
}
