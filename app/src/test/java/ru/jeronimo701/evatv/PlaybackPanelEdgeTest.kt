package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class PlaybackPanelEdgeTest {
    @Test fun classicIgnoresOutlinePreference() {
        assertTrue(PlaybackPanelEdge.outlined(false,false))
        assertTrue(PlaybackPanelEdge.outlined(true,true))
        assertFalse(PlaybackPanelEdge.outlined(true,false))
    }

    @Test fun featherRetainsCentreOpacityAndTransparentSetting() {
        assertArrayEquals(intArrayOf(0,0,0,0),PlaybackPanelEdge.layerAlphas(0))
        for(alpha in listOf(64,127,204,239,255)){
            var accumulated=0.0
            val layers=PlaybackPanelEdge.layerAlphas(alpha)
            assertTrue(layers[0] in 1 until alpha/4)
            for(layer in layers)accumulated+=(1.0-accumulated)*layer/255
            assertEquals(alpha.toDouble(),accumulated*255,1.0)
        }
    }
}