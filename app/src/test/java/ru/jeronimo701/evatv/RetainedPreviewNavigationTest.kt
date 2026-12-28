package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RetainedPreviewNavigationTest {
    private val root=File("src/main/java/ru/jeronimo701/evatv").takeIf(File::isDirectory)?:File("app/src/main/java/ru/jeronimo701/evatv")
    @Test fun resumeIsOnlyRetainedFullscreenAndNotStreamOpen(){
        val main=File(root,"MainActivity.kt").readText()
        val component=main.substringAfter("private fun continueRetainedPreview()").substringBefore("private fun routeRetainedPreview")
        assertTrue(component.contains("if(retainedPreviewAvailable())setFullscreen(true)"))
        assertFalse(component.contains("open("));assertFalse(component.contains("playSource("));assertFalse(component.contains("seek"))
        assertTrue(main.contains("playing!=null&&player!=null"))
        assertTrue(main.contains("focusRetainedPlayback=::focusRetainedPreview"))
    }
    @Test fun drawerSecondLeftAndReturnKeepHighlightedCategory(){
        val grid=File(root,"ChannelGrid.kt").readText()
        assertTrue(grid.contains("if(!focusRetainedPlayback())resumeDrawerKey=null"))
        val returner=grid.substringAfter("fun focusOpenDrawer()").substringBefore("override fun dispatchKeyEvent")
        assertTrue(returner.contains("resumeDrawerKey?:selection")&&returner.contains("drawerList.setSelection(pos)"))
        assertFalse(returner.contains("applyCategory("));assertFalse(returner.contains("closeMenu("))
        val main=File(root,"MainActivity.kt").readText()
        assertTrue(main.contains("grid?.focusOpenDrawer()!=true"))
        assertTrue(main.contains("grid==null&&key==KeyEvent.KEYCODE_DPAD_LEFT"))
    }
}
