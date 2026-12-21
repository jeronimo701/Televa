package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class PlaybackPanelGeometryTest {
    private fun keys(vararg ids:String)=ids.map{PlaybackPanelGeometry.Button(it,if(it=="play")48 else 44)}
    private val left=keys("prev","play","next")
    private val right=keys("channels","guide","info","fit","settings")
    private fun plan(w:Int,split:Boolean,groups:List<List<PlaybackPanelGeometry.Button<String>>>)=
        PlaybackPanelGeometry.layout(w,44,48,10,2,groups,split)

    private fun verify(w:Int,p:PlaybackPanelGeometry.Plan<String>,minWidth:Int=44) {
        assertTrue(p.buttons.all{it.x>=0&&it.y>=0&&it.width>=minWidth&&it.x+it.width<=w})
        p.buttons.forEachIndexed{i,a->
            for(b in p.buttons.drop(i+1))
                assertFalse(a.key+" overlaps "+b.key,a.x<b.x+b.width&&b.x<a.x+a.width&&a.y<b.y+b.height&&b.y<a.y+a.height)
            assertTrue(p.plates.any{g->a.x>=g.x&&a.x+a.width<=g.x+g.width&&a.y>=g.y&&a.y+a.height<=g.y+g.height})
        }
    }

    @Test fun splitUsesTwoCompactPlatesAndLeavesTheMiddleUnpainted() {
        val p=plan(720,true,listOf(left,right))
        verify(720,p)
        val (l,r)=p.plates
        assertEquals(0,l.x)
        assertEquals(720,r.x+r.width)
        assertTrue(r.x-l.x-l.width>=10)
        assertTrue(p.plates.all{it.height<=52})
        assertEquals(listOf("prev","play","next","channels","guide","info","fit","settings"),p.buttons.map{it.key})
    }

    @Test fun narrowLayoutsKeepButtonWidthWithWrappingAndStableOrder() {
        for(w in listOf(328,360,408)){
            val p=plan(w,true,listOf(left,right))
            verify(w,p)
            assertEquals(2,p.plates.size)
            assertTrue(p.plates.maxOf{it.y+it.height}<=106)
        }
        val narrow=plan(184,true,listOf(left,right))
        verify(184,narrow)
        assertTrue(narrow.plates[0].y+narrow.plates[0].height<=narrow.plates[1].y)
    }

    @Test fun splitUsesSamePadOnBothPlatesAndSlightlyWiderPlay() {
        val b=fun(key:String)=PlaybackPanelGeometry.Button(key,if(key=="play")54 else 44)
        val groups=listOf(listOf(b("prev"),b("play"),b("next")),
            listOf(b("channels"),b("guide"),b("info"),b("fit"),b("settings"),b("streams")))
        val plan=PlaybackPanelGeometry.layout(900,44,54,10,5,groups,true)
        verify(900,plan)
        assertEquals(listOf(64,64),plan.plates.map{it.height})
        assertEquals(listOf(0,0),plan.plates.map{it.y})
        for(plate in plan.plates){
            val children=plan.buttons.filter { it.x>=plate.x&&it.x+it.width<=plate.x+plate.width }
            assertEquals(5,children.minOf{it.x}-plate.x)
            assertEquals(5,plate.x+plate.width-children.maxOf{it.x+it.width})
            for (button in children) {
                val side = if (button.key=="play") 54 else 44
                assertEquals(side,button.width)
                assertEquals(side,button.height)
                assertEquals(2*plate.y+plate.height,2*button.y+button.height)
                assertEquals(if (button.key=="play") 5 else 10,button.y-plate.y)
            }
        }
        assertEquals(54,plan.buttons.first{it.key=="play"}.width)
    }

    @Test fun splitGroupsMoveIndependentlyAndNeverOverlap() {
        val groups=listOf(left,right)
        val straight=PlaybackPanelGeometry.layout(720,44,48,10,5,groups,true)
        val moved=PlaybackPanelGeometry.layout(720,44,48,10,5,groups,true,55,90)
        assertEquals(straight.plates[0].x+55,moved.plates[0].x)
        assertEquals(straight.plates[1].x-90,moved.plates[1].x)
        for(w in listOf(330,460,720)){
            val constrained=PlaybackPanelGeometry.layout(w,60,74,14,7,
                groups.map{row->row.map{it.copy(width=if(it.key=="play")74 else 60)}},true,190,190)
            verify(w,constrained,minWidth=60)
            val (l,r)=constrained.plates
            assertTrue(l.y+l.height<=r.y||r.y+r.height<=l.y||l.x+l.width<=r.x)
            assertTrue(constrained.buttons.all{it.width==it.height})
        }
    }

    @Test fun seekableLiveWindowNeverShowsArchiveTimeline() {
        assertFalse(PlaybackPanelGeometry.showTimeline(false,true,30_000))
        assertTrue(PlaybackPanelGeometry.showTimeline(true,true,30_000))
        assertFalse(PlaybackPanelGeometry.showTimeline(true,false,30_000))
        assertFalse(PlaybackPanelGeometry.showTimeline(true,true,0))
    }
    @Test fun labelsWithDifferentWidthsCenterOnTheSameCompactPod() {
        assertEquals(94,PlaybackPanelGeometry.legendLeft(94,110,8,1000)+55)
        assertEquals(94,PlaybackPanelGeometry.legendLeft(94,128,8,1000)+64)
        assertEquals(8,PlaybackPanelGeometry.legendLeft(54,170,8,1000))
    }

    @Test fun dockIsRightAlignedAndPrimaryArrivesFirstWithArchiveExtras() {
        val controls=keys("play","rewind","forward","channels","guide","info","fit","settings","start","live")
        for(w in listOf(320,400,950)){
            val p=plan(w,false,listOf(controls))
            verify(w,p)
            assertEquals(1,p.plates.size)
            assertEquals(w,p.plates.single().run{x+width})
            assertEquals("play",p.buttons.first().key)
            assertEquals(controls.map{it.key},p.buttons.map{it.key})
        }
    }

    @Test fun classicPrimaryButtonIsCenteredIndependentlyOfOverflow() {
        for(scale in listOf(.85,1.0,1.4,1.5,2.0)){
            val primary=kotlin.math.round(62*scale).toInt()
            val cell=kotlin.math.round(44*scale).toInt()
            val padding=kotlin.math.round(6*scale).toInt()
            val gap=kotlin.math.round(3*scale).toInt()
            for(width in listOf(304,360,640,1280))for(rows in listOf(0,1,2)){
                val bands=PlaybackPanelGeometry.standardBands(width,primary,cell*rows,padding,gap)
                assertEquals(width,bands.primary.width)
                assertEquals(bands.primary.y*2+bands.primary.height,bands.primaryTop*2+primary)
                assertEquals(padding,bands.primaryTop-bands.primary.y)
                assertEquals(padding,bands.primary.y+bands.primary.height-bands.primaryTop-primary)
                if(rows==0)assertNull(bands.overflow) else {
                    val tray=requireNotNull(bands.overflow)
                    assertEquals(bands.primary.height+gap,tray.y)
                    assertEquals(padding,bands.overflowTop-tray.y)
                    assertEquals(tray.y+tray.height-padding,bands.overflowTop+cell*rows)
                }
            }
        }
    }

    @Test fun panelKeepsThePreferredScaleUnlessContentWillClip() {
        assertEquals(200,PlaybackPanelGeometry.fitScale(215,500){it*2})
        assertEquals(140,PlaybackPanelGeometry.fitScale(140,280){it*2})
        assertEquals(175,PlaybackPanelGeometry.fitScale(200,356){it*2})
        assertEquals(85,PlaybackPanelGeometry.fitScale(200,130){it*2})
    }

    @Test fun rightDockFitsAndPaintsSquareButtonsAtLargeSizes() {
        for(scale in listOf(1.4,1.6,1.8,2.0)){
            val cell=kotlin.math.round(44*scale).toInt()
            val primary=kotlin.math.round(48*scale).toInt()
            val keys=keys("play","rewind","forward","guide","fit","settings","streams","start","live")
                .map{it.copy(width=if(it.key=="play")primary else cell)}
            for(width in listOf(304,360,464,640,1080,1920)){
                val plan=PlaybackPanelGeometry.layout(width,cell,primary,10,4,listOf(keys),false,buttonGap=5)
                verify(width,plan,cell)
                for(slot in plan.buttons){
                    assertEquals(slot.width,slot.height)
                    val face=PlaybackPanelGeometry.squareFace(slot.width,slot.height,3)
                    assertEquals(face.width,face.height)
                    assertEquals(face.x,face.y)
                }
                assertEquals(keys.map{it.key},plan.buttons.map{it.key})
                for((a,b) in plan.buttons.zipWithNext())
                    if(a.y<b.y+b.height&&b.y<a.y+a.height)assertEquals(5,b.x-a.x-a.width)
            }
        }
        assertEquals(PlaybackPanelGeometry.Rect(3,13,44,44),PlaybackPanelGeometry.squareFace(50,70,3))
    }

    @Test fun rightDockAndMetadataMoveTowardEachOtherWithMatchingInsets() {
        val wide=PlaybackPanelGeometry.dockPlacement(1080,620,true,96,118,10,160)
        assertFalse(wide.stacked)
        assertEquals(96,wide.shift)
        assertEquals(10,1080-wide.shift-wide.actionWidth-(wide.shift+wide.titleWidth))
        val limited=PlaybackPanelGeometry.dockPlacement(820,620,true,200,118,10,160)
        assertEquals(36,limited.shift)
        assertEquals(118,limited.titleWidth)
        val narrow=PlaybackPanelGeometry.dockPlacement(320,620,true,72,118,10,160)
        assertTrue(narrow.stacked)
        assertEquals(72,narrow.shift)
        assertEquals(248,narrow.titleWidth)
        assertEquals(248,narrow.actionWidth)
    }

    @Test fun cleanInstallInferenceDoesNotTreatAnUpgradeOrUnknownTimestampsAsNew() {
        assertTrue(PlaybackPanelGeometry.isFirstInstall(1_000L,1_000L))
        assertFalse(PlaybackPanelGeometry.isFirstInstall(1_000L,2_000L))
        assertFalse(PlaybackPanelGeometry.isFirstInstall(0L,0L))
        assertFalse(PlaybackPanelGeometry.isFirstInstall(1_000L,999L))
    }

    @Test fun rightDockGapCanBeZeroOrLargeAndPreservesWrapping() {
        val buttons=keys("play","channels","guide","settings","fit","streams")
        assertEquals(4,PlaybackPanelGeometry.DEFAULT_DOCK_GAP_DP)
        assertEquals(0,PlaybackPanelGeometry.clampDockGap(-5))
        assertEquals(10,PlaybackPanelGeometry.clampDockGap(25))
        for(gap in listOf(0,4,10,20)){
            val wide=PlaybackPanelGeometry.layout(900,44,48,10,2,listOf(buttons),false,buttonGap=gap)
            assertEquals(gap,wide.buttons[1].x-wide.buttons[0].x-wide.buttons[0].width)
            val narrow=PlaybackPanelGeometry.layout(156,44,48,10,2,listOf(buttons),false,buttonGap=gap)
            verify(156,narrow)
            assertEquals(buttons.map{it.key},narrow.buttons.map{it.key})
        }
    }
}
