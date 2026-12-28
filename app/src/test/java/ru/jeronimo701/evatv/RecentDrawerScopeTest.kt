package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RecentDrawerScopeTest {
    @Test fun historyScopeDoesNotDisableOrdinaryDrawerNavigation(){
        val relative="src/main/java/ru/jeronimo701/evatv/MainActivity.kt"
        val f=File(relative).takeIf(File::isFile)?:File("app/$relative")
        val text=f.readText()
        val panel=text.substringAfter("private fun showRecentPlaybackChannels()").substringBefore("private fun showPlayerOptions")
        assertTrue(panel.contains("quickRecent=true"))
        assertEquals(1,Regex("quickRecent=true").findAll(text).count())
        val remote=text.substringAfter("private fun showRemoteChannels(").substringBefore("private fun showRemoteGroups(")
        assertTrue(remote.contains("quickRecent:Boolean=false"))
        assertTrue(remote.contains("val isRecent=quickRecent"))
        assertFalse(remote.contains("val isRecent=scopeKey==\"recent\""))
        assertTrue(remote.contains("keyAction=if(isRecent)null else"))
        assertTrue(remote.contains("KeyEvent.KEYCODE_DPAD_LEFT -> {groups();true}"))
        assertTrue(remote.contains("KeyEvent.KEYCODE_DPAD_RIGHT -> {openGuide();true}"))
    }
}
