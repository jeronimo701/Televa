package ru.jeronimo701.evatv
import org.junit.Assert.*
import org.junit.Test

class ArchivePanelFocusPolicyTest {
    @Test fun archiveOnlyChangesLegendsAndDescriptions(){
        assertTrue(ArchivePanelFocusPolicy.legacyHints(false))
        assertFalse(ArchivePanelFocusPolicy.legacyHints(true))
        assertNull(ArchivePanelFocusPolicy.focusedDescription(false,false,"Пауза"))
        assertEquals("Пауза",ArchivePanelFocusPolicy.focusedDescription(true,false,"Пауза"))
        assertEquals("Перемотка",ArchivePanelFocusPolicy.focusedDescription(true,true,"Пауза"))
        assertNull(ArchivePanelFocusPolicy.focusedDescription(true,false,null))
    }
    @Test fun amberTrackAndThumbBecomeThickerOnlyOnFocus(){
        assertEquals(4,ArchivePanelFocusPolicy.trackDp(false))
        assertEquals(8,ArchivePanelFocusPolicy.trackDp(true))
        assertEquals(14,ArchivePanelFocusPolicy.thumbDp(false))
        assertEquals(38,ArchivePanelFocusPolicy.thumbDp(true))
        assertEquals(28,ArchivePanelFocusPolicy.thumbHeightDp(true))
        assertEquals(14,ArchivePanelFocusPolicy.thumbHeightDp(false))
    }
    @Test fun bubbleFollowsActualPositionWithoutClipping(){
        fun left(f:Float,rtl:Boolean=false)=ArchivePanelFocusPolicy.bubbleLeft(300,60,8,8,f,rtl)
        assertEquals(0f,left(0f),.01f)
        assertEquals(120f,left(.5f),.01f)
        assertEquals(240f,left(1f),.01f)
        assertEquals(left(1f),left(0f,true),.01f)
        assertEquals(left(0f),left(1f,true),.01f)
        assertEquals(0f,ArchivePanelFocusPolicy.bubbleLeft(20,60,0,0,0.5f,false),.01f)
        assertEquals(0f,left(Float.NaN),.01f)
    }
    @Test fun classicTouchRetainsBothShortcutsWithoutTVText(){
        assertTrue(ArchivePanelFocusPolicy.touchShortcuts(true,true,true))
        assertFalse(ArchivePanelFocusPolicy.touchShortcuts(true,false,true))
        assertFalse(ArchivePanelFocusPolicy.touchShortcuts(true,true,false))
        assertFalse(ArchivePanelFocusPolicy.touchShortcuts(false,true,true))
    }
    @Test fun captionTracksButtonCenterAndClampsToAvailableRail(){
        assertEquals(170f,ArchivePanelFocusPolicy.captionLeft(500,100,220f),.01f)
        assertEquals(0f,ArchivePanelFocusPolicy.captionLeft(500,100,12f),.01f)
        assertEquals(400f,ArchivePanelFocusPolicy.captionLeft(500,100,490f),.01f)
        assertEquals(0f,ArchivePanelFocusPolicy.captionLeft(40,100,20f),.01f)
        assertEquals(200f,ArchivePanelFocusPolicy.captionLeft(500,60,230f),.01f)
    }
    @Test fun elapsedAndRemainderStayIndependentAtAllLevels(){
        assertEquals(0,ArchivePanelFocusPolicy.progressLevel(0,1000))
        assertEquals(2500,ArchivePanelFocusPolicy.progressLevel(250,1000))
        assertEquals(10000,ArchivePanelFocusPolicy.progressLevel(1000,1000))
        assertEquals(0,ArchivePanelFocusPolicy.progressLevel(1,0))
        assertEquals(0f,ArchivePanelFocusPolicy.elapsedWidth(200f,0),.01f)
        assertEquals(50f,ArchivePanelFocusPolicy.elapsedWidth(200f,2500),.01f)
        assertEquals(200f,ArchivePanelFocusPolicy.elapsedWidth(200f,10000),.01f)
        assertEquals(0x53D5D6CC,ArchivePanelFocusPolicy.REMAINDER_COLOR)
    }
    @Test fun exactPaletteAndSoftShadowGeometryDoNotShiftRailEndpoints(){
        assertEquals(0xFFFFB660.toInt(),ArchivePanelFocusPolicy.elapsedColor(0xFFFFB660.toInt()))
        assertEquals(0xFF00AABB.toInt(),ArchivePanelFocusPolicy.elapsedColor(0xFF00AABB.toInt()))
        assertEquals(0xFF18120D.toInt(),ArchivePanelFocusPolicy.chevronColor(0xFFFFB660.toInt()))
        assertEquals(0xFFFFFFFF.toInt(),ArchivePanelFocusPolicy.chevronColor(0xFF161616.toInt()))
        assertEquals(0x53D5D6CC,ArchivePanelFocusPolicy.REMAINDER_COLOR)
        assertEquals(44,ArchivePanelFocusPolicy.FOCUSED_HALO_WIDTH_DP)
        assertEquals(34,ArchivePanelFocusPolicy.FOCUSED_HALO_HEIGHT_DP)
        assertEquals(22,ArchivePanelFocusPolicy.THUMB_EDGE_DP)
        assertEquals(18f,ArchivePanelFocusPolicy.BUBBLE_SP,.01f)
        assertEquals(36,ArchivePanelFocusPolicy.BUBBLE_RAIL_DP)
    }
    @Test fun enlargedTimeTextFitsNarrowRailWithoutChangingNormalSize(){
        assertEquals(18f,ArchivePanelFocusPolicy.bubbleTextPx(18f,72f,100),.01f)
        assertEquals(12f,ArchivePanelFocusPolicy.bubbleTextPx(18f,72f,48),.01f)
        assertEquals(1f,ArchivePanelFocusPolicy.bubbleTextPx(18f,72f,0),.01f)
    }
    @Test fun morphReversesFromCurrentFractionAndKeepsStableEndpoints(){
        assertEquals(14f,ArchivePanelFocusPolicy.morphSize(14,38,0f),.01f)
        assertEquals(26f,ArchivePanelFocusPolicy.morphSize(14,38,.5f),.01f)
        assertEquals(38f,ArchivePanelFocusPolicy.morphSize(14,38,1f),.01f)
        assertEquals(21f,ArchivePanelFocusPolicy.morphSize(14,28,.5f),.01f)
        assertEquals(180L,ArchivePanelFocusPolicy.morphDuration(0f,1f))
        assertEquals(90L,ArchivePanelFocusPolicy.morphDuration(.5f,0f))
        assertEquals(90L,ArchivePanelFocusPolicy.morphDuration(.5f,1f))
        assertEquals(0,ArchivePanelFocusPolicy.morphAlpha(255,0f))
        assertEquals(127,ArchivePanelFocusPolicy.morphAlpha(255,.5f))
        assertEquals(255,ArchivePanelFocusPolicy.morphAlpha(255,1f))
        val panel=java.io.File("app/src/main/java/ru/jeronimo701/evatv/TvPlaybackPanel.kt").readText()
        assertTrue(panel.contains("ValueAnimator.areAnimatorsEnabled()")&&panel.contains("thumbAnimator?.cancel()")&&panel.contains("ValueAnimator.ofFloat(from,target)"))
        assertEquals(1,Regex("timeline\\.thumb=it").findAll(panel).count())
    }
    @Test fun clickSpringIsOneShotAndRestartsFromCurrentVisualScale(){
        assertEquals(180L,ArchivePanelFocusPolicy.CLICK_DURATION_MS)
        assertEquals(1f,ArchivePanelFocusPolicy.clickScale(1f,0f),.001f)
        assertEquals(.95f,ArchivePanelFocusPolicy.clickScale(1f,1f/3f),.001f)
        assertEquals(1f,ArchivePanelFocusPolicy.clickScale(1f,1f),.001f)
        assertEquals(.97f,ArchivePanelFocusPolicy.clickScale(.97f,0f),.001f)
        assertTrue((0..100).all{ArchivePanelFocusPolicy.clickScale(1f,it/100f) in .949f..1.001f})
        val panel=java.io.File("app/src/main/java/ru/jeronimo701/evatv/TvPlaybackPanel.kt").readText()
        assertTrue(panel.contains("playClickSpring();onAction(action)")&&panel.contains("onDetachedFromWindow(){resetClickSpring()"))
        assertTrue(panel.contains("canvas.scale(clickScale,clickScale,width/2f,height/2f)"))
    }
    @Test fun manualVisualSeekNeverChangesLogicalSeekDispatchOrTouch(){
        assertTrue(ArchivePanelFocusPolicy.smoothSeek(true,false,true,true))
        assertFalse(ArchivePanelFocusPolicy.smoothSeek(false,false,true,true))
        assertFalse(ArchivePanelFocusPolicy.smoothSeek(true,true,true,true))
        assertFalse(ArchivePanelFocusPolicy.smoothSeek(true,false,false,true))
        assertFalse(ArchivePanelFocusPolicy.smoothSeek(true,false,true,false))
        val root=java.io.File("app/src/main/java/ru/jeronimo701/evatv")
        val panel=java.io.File(root,"TvPlaybackPanel.kt").readText()
        val main=java.io.File(root,"MainActivity.kt").readText()
        assertTrue(panel.contains("timeline.setProgress(value,animate)")&&panel.contains("if(!visualSeekUpdate)syncArchiveTrack()"))
        assertTrue(panel.contains("placeSeekBubbleAt(level/10000f)")&&panel.contains("remotePreview=at"))
        assertTrue(main.contains("jumpArchive(target,animateVisual=relative!=0L,manualBoundary=relative!=0L)")&&main.contains("if(animateVisual)playbackPanel?.animateManualSeek(target)"))
    }
    @Test fun largerPillChevronsKeepVisibleGapAndGenerousMargins(){
        val glyph=ArchivePanelFocusPolicy.chevronGeometry(38f,28f)
        assertEquals(7f,2f*glyph.halfWidth+glyph.stroke,.01f)
        assertEquals(8f,glyph.innerGap,.01f)
        assertEquals(8f,glyph.edgeMargin(38f),.01f)
        assertEquals(11.2f,2f*glyph.halfHeight+glyph.stroke,.01f)
        for(scale in listOf(1f,1.5f,2f,3f))for(frame in 0..10){
            val w=ArchivePanelFocusPolicy.morphSize(14,38,frame/10f)*scale
            val h=ArchivePanelFocusPolicy.morphSize(14,28,frame/10f)*scale
            val g=ArchivePanelFocusPolicy.chevronGeometry(w,h)
            assertTrue(g.innerGap>0f&&g.edgeMargin(w)>0f)
            assertTrue(2f*g.halfHeight+g.stroke<h)
        }
        assertTrue(ArchivePanelFocusPolicy.FOCUSED_HALO_WIDTH_DP<=2*ArchivePanelFocusPolicy.THUMB_EDGE_DP)
        assertTrue(ArchivePanelFocusPolicy.FOCUSED_HALO_HEIGHT_DP<ArchivePanelFocusPolicy.DOCK_TRACK_ROW_DP)
    }
    @Test fun nativeSeekAndFocusRoutesUnchanged(){
        val root=java.io.File("app/src/main/java/ru/jeronimo701/evatv")
        val panel=java.io.File(root,"TvPlaybackPanel.kt").readText()
        val main=java.io.File(root,"MainActivity.kt").readText()
        assertTrue(panel.contains("nowShortcut.visibility=legacy")&&panel.contains("recentShortcut.visibility=legacy"))
        assertTrue(panel.contains("ArchivePanelFocusPolicy.focusedDescription")&&panel.contains("focus.action"))
        assertTrue(panel.contains("timeline.background=null")&&panel.contains("ArchivePanelFocusPolicy.trackDp(focused)"))
        assertTrue(panel.contains("remotePreview=at")&&panel.contains("refreshSeekBubble()"))
        assertTrue(panel.contains("beginRemoteSeek(direction,event.repeatCount>0,false)")&&panel.contains("finishRemoteSeek(direction,event.isCanceled)"))
        assertTrue(panel.contains("onSeek(timeFor(seekBar.progress))"))
        assertTrue(main.contains("if(key==KeyEvent.KEYCODE_DPAD_DOWN)showRecentPlaybackChannels() else showNowNext()"))
    }
}
