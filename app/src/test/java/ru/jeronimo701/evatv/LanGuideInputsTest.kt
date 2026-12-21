package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class LanGuideInputsTest {
    @Test fun preservesReplacesAndClearsAdditionalGuides() {
        val existing=listOf("https://old.invalid/guide")
        assertEquals(existing,LanGuideInputs.extraUrls(existing,null,null){it})
        assertEquals(listOf("https://a.invalid/epg","https://b.invalid/epg"),
            LanGuideInputs.extraUrls(existing,"https://a.invalid/epg\r\n https://b.invalid/epg\nhttps://a.invalid/epg",null){it})
        assertTrue(LanGuideInputs.extraUrls(existing,null,"1"){it}.isEmpty())
        assertThrows(IllegalArgumentException::class.java){
            LanGuideInputs.extraUrls(existing,"a\nb\nc\nd",null){it}
        }
        assertThrows(IllegalArgumentException::class.java){
            LanGuideInputs.extraUrls(existing,"new","1"){it}
        }
    }

    @Test fun explicitSourceAndPastedCustomLinkKeepExpectedPriority() {
        assertEquals(5,LanGuideInputs.chooseSource(4,5,false,false,true))
        assertEquals(4,LanGuideInputs.chooseSource(0,5,true,false,true))
        assertEquals(0,LanGuideInputs.chooseSource(4,4,false,true,false))
        assertEquals(4,LanGuideInputs.chooseSource(4,null,false,false,true))
    }
}
