package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class HiddenArchiveOpacityTest {
    @Test fun explicitSliderHasExactExistingBlackAlphaAndBorder(){
        for(p in 0..100){
            val (top,bottom,edge)=PlaybackPanelEdge.glassColors(p,0,0,0)
            assertEquals(239*p/100,top ushr 24)
            assertEquals(top,bottom)
            assertEquals(64*p/100,edge ushr 24)
            assertEquals(0x0a0a0a,top and 0xFFFFFF)
            assertEquals(0xB3B3A8,edge and 0xFFFFFF)
        }
        assertEquals(PlaybackPanelEdge.glassColors(0,1,2,3),PlaybackPanelEdge.glassColors(-5,1,2,3))
        assertEquals(PlaybackPanelEdge.glassColors(100,1,2,3),PlaybackPanelEdge.glassColors(150,1,2,3))
    }
    @Test fun unsetUsesExactStyleDefaults(){
        val standard=Triple(0x9B32342C.toInt(),0xBE1D201B.toInt(),0x42E4E0C7)
        val other=Triple(0xBF151812.toInt(),0xCC10120F.toInt(),0x4BE4E0C7)
        assertEquals(standard,PlaybackPanelEdge.glassColors(null,standard.first,standard.second,standard.third))
        assertEquals(other,PlaybackPanelEdge.glassColors(null,other.first,other.second,other.third))
    }
    @Test fun bothActualUiPathsSharePolicyAndOnlyBackgroundChanges(){
        val root=java.io.File("app/src/main/java/ru/jeronimo701/evatv")
        val main=java.io.File(root,"MainActivity.kt").readText()
        val panel=java.io.File(root,"TvPlaybackPanel.kt").readText()
        val hud=main.substringAfter("private fun showHiddenSeek(").substringBefore("private fun hiddenSeekDisplay(")
        assertTrue(hud.contains("PlaybackPanelEdge.glassColors(playbackPanelOpacity()"))
        assertTrue(panel.contains("PlaybackPanelEdge.glassColors(userOpacity"))
        assertTrue(hud.contains("background=GradientDrawable")&&hud.contains("setTextColor(Color.WHITE)")&&hud.contains("setShadowLayer("))
        assertTrue(hud.contains("HiddenArchiveSeekRail(this,colors.accent)"))
        assertFalse(hud.contains("background=glass(12,210)")||hud.contains("plate.alpha="))
    }
}
