package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class HiddenArchiveSeekFeedbackTest {
    @Test fun onlyMappedHiddenArchiveDirectionsSeek(){
        for(scheme in listOf(0,2)){
            assertEquals(1,HiddenArchiveSeekFeedback.direction(PlaybackDirection.UP,scheme))
            assertEquals(-1,HiddenArchiveSeekFeedback.direction(PlaybackDirection.DOWN,scheme))
            assertEquals(0,HiddenArchiveSeekFeedback.direction(PlaybackDirection.LEFT,scheme))
            assertEquals(0,HiddenArchiveSeekFeedback.direction(PlaybackDirection.RIGHT,scheme))
        }
        assertEquals(-1,HiddenArchiveSeekFeedback.direction(PlaybackDirection.LEFT,1))
        assertEquals(1,HiddenArchiveSeekFeedback.direction(PlaybackDirection.RIGHT,1))
        assertEquals(0,HiddenArchiveSeekFeedback.direction(PlaybackDirection.UP,1))
        assertEquals(0,HiddenArchiveSeekFeedback.direction(PlaybackDirection.DOWN,1))
    }
    @Test fun actualHiddenTapAndVisibleTapDifferentOnlyByConfiguredAmount(){
        val length=3600000L
        val hidden=ArchiveSeekHold(30_000,10_000)
        assertEquals(90_000L,hidden.down(-1,100_000,length,0))
        assertEquals(90_000L,hidden.release(-1,false,100,length,true))
        assertEquals(130_000L,hidden.down(1,100_000,length,200))
        assertEquals(130_000L,hidden.release(1,false,300,length,true))
        val existing=ArchiveSeekHold()
        assertEquals(70_000L,existing.down(-1,100_000,length,0))
        assertEquals(70_000L,existing.release(-1,false,100,length,true))
    }
    @Test fun seamRawTapHasCorrectDeltaAndNewProgrammePosition(){
        val length=3600000L
        val h=ArchiveSeekHold(30_000,10_000)
        assertEquals(0L,h.down(-1,0,length,0))
        assertEquals(-10_000L,h.tapTarget())
        assertEquals(-10_000L,h.release(-1,false,100,length,true))
        val origin=HiddenArchiveSeekFeedback.Snapshot(10*length,0,length)
        val display=HiddenArchiveSeekFeedback.display(origin,9*length,length-10_000,length)
        assertEquals(-10_000L,display.delta);assertEquals(3590000L,display.position)
        assertTrue(display.crossed);assertEquals(997,display.progress)
        assertTrue(display.label.contains("−10 с")&&display.label.endsWith("59:50"))
    }
    @Test fun actualClampedDeltaAndPositionNotImpossibleTarget(){
        val origin=HiddenArchiveSeekFeedback.Snapshot(100_000L,5_000L,60_000L)
        val d=HiddenArchiveSeekFeedback.display(origin,origin.start,-30_000,origin.length)
        assertEquals(-5000L,d.delta);assertEquals(0L,d.position);assertEquals(0,d.progress)
        assertEquals("−5 с  ·  00:00",d.label)
        val now=HiddenArchiveSeekFeedback.display(origin,origin.start,90_000,origin.length)
        assertEquals(59_999L,now.position);assertEquals(1000,now.progress);assertFalse(now.crossed)
    }
    @Test fun holdUsesSameElapsedAccelerationEvenWithAsymmetricTap(){
        for(length in listOf(120000L,3600000L,7200000L))for(direction in listOf(-1,1)){
            val h=ArchiveSeekHold(30_000,10_000); val start=if(direction<0)length-1 else 0L
            val end=if(direction<0)0L else length-1
            h.down(direction,start,length,0)
            var reached=0L
            for(at in 16L..7000L step 16L){
                h.tick(at,length)
                if(h.preview==end){reached=at;break}
            }
            assertTrue(reached in 6000L..7000L)
            assertEquals(end,h.release(direction,false,reached,length,true))
            assertNull(h.release(direction,false,reached+1,length,true))
        }
    }
    @Test fun cancelledLostAndReversedHoldDoesNotCommitTwice(){
        val h=ArchiveSeekHold(30_000,10_000)
        h.down(1,100000,3600000,0);h.tick(500,3600000)
        assertNull(h.release(1,true,600,3600000,true))
        h.down(-1,100000,3600000,1000)
        assertTrue(h.tick(16_001,3600000).cancelled);assertNull(h.release(-1,false,16002,3600000,true))
        h.down(1,100000,3600000,17000);h.tick(18000,3600000)
        h.down(-1,100000,3600000,18000);assertNull(h.release(1,false,18001,3600000,true))
        assertNotNull(h.release(-1,false,18100,3600000,true));assertNull(h.release(-1,false,18101,3600000,true))
    }
    @Test fun hiddenHudIsBottomCenterNonInteractiveAndReleaseOnlyCommit(){
        val file=java.io.File("app/src/main/java/ru/jeronimo701/evatv/MainActivity.kt")
        val ui=file.readText()
        val show=ui.substringAfter("private fun showHiddenSeek(").substringBefore("private fun hiddenSeekDisplay(")
        assertTrue(show.contains("Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL"))
        assertTrue(show.contains("isFocusable=false;isClickable=false"))
        assertTrue(show.contains("HiddenArchiveSeekRail(this,colors.accent)"))
        assertFalse(show.contains("SeekBar(")||show.contains("showCustomControls()"))
        val preview=ui.substringAfter("private val hiddenSeekTick=").substringBefore("private fun finishHiddenSeek(")
        assertFalse(preview.contains("jumpArchive(")||preview.contains(".seekTo(")||preview.contains("playSource("))
        val release=ui.substringAfter("private fun finishHiddenSeek(").substringBefore("private fun routeHiddenArchiveKey(")
        assertEquals(1,Regex("jumpArchive\\(").findAll(release).count())
        assertTrue(release.contains("manualBoundary=true"))
        assertTrue(ui.contains("if(!hasFocus)cancelHiddenSeek()"))
        assertTrue(ui.contains("if(routeHiddenArchiveKey(event))return true"))
    }
}