package ru.jeronimo701.evatv

import java.io.*
import org.junit.Assert.*
import org.junit.Test

class SubtitlePreferenceTest {
    @Test fun disabledByDefaultAndExplicitOptIn(){
        assertFalse(SubtitlePreference.DEFAULT_ENABLED)
        assertTrue(SubtitlePreference.disableTextTracks(false))
        assertFalse(SubtitlePreference.disableTextTracks(true))
    }
    @Test fun backupRoundTripAndLegacyRestore(){
        val key=SubtitlePreference.KEY
        assertEquals(false,SubtitlePreference.normalized(emptyMap())[key])
        assertEquals(false,SubtitlePreference.normalized(mapOf(key to "invalid"))[key])
        assertFalse(SettingsBackupWire.allowed(key,"true"))
        for(enabled in listOf(false,true)){
            val source=SubtitlePreference.normalized(mapOf(key to enabled,"guide_choice" to 2))
            val buffer=ByteArrayOutputStream()
            DataOutputStream(buffer).use{SettingsBackupWire.putMap(it,source,SettingsBackupWire::allowed)}
            val restored=DataInputStream(buffer.toByteArray().inputStream()).use{SettingsBackupWire.getMap(it,SettingsBackupWire::allowed)}
            assertEquals(source,SubtitlePreference.normalized(restored))
        }
    }
    @Test fun actualEntryPointsUseGlobalTrackDisable(){
        val root=File("app/src/main/java/ru/jeronimo701/evatv/MainActivity.kt").takeIf{it.isFile}?:File("src/main/java/ru/jeronimo701/evatv/MainActivity.kt")
        val code=root.readText().replace("\r\n","\n")
        assertTrue(code.contains("text=\"Субтитры\""))
        assertTrue(code.contains("settingsRow(playbackCard,40){addView(subtitles)}"))
        assertTrue(code.contains("watchBool(subtitles,\"subtitles_enabled\",SubtitlePreference.DEFAULT_ENABLED){applySubtitlePreference()}"))
        assertTrue(code.contains(".setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT,disableText)"))
        assertTrue(code.indexOf("applySubtitlePreference(ex)")<code.indexOf("player=ex;"))
        assertTrue(code.contains("applySubtitlePreference(p)"))
        val transfer=File(root.parentFile,"SettingsTransfer.kt").readText()
        assertEquals(2,Regex("SubtitlePreference\\.normalized\\(").findAll(transfer).count())
    }
}
