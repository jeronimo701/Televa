package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class GuideProbePresentationTest {
    @Test fun reachingTheLimitAndValidShortFilesAreSuccesses() {
        val full = GuideProbePresentation.describe(GuideProbe.Result(GuideProbe.State.BYTES, 206, GuideProbe.BYTE_LIMIT))
        assertEquals(GuideProbePresentation.SUCCESS, full.color)
        assertEquals("Проверка завершена · получен 1 МБ", full.text)
        val short = GuideProbePresentation.describe(GuideProbe.Result(GuideProbe.State.BYTES, 200, 80, true))
        assertEquals(GuideProbePresentation.SUCCESS, short.color)
        assertTrue(short.text.contains("80 Б"))
    }
    @Test fun interruptedOrUnconfirmedTransfersAreFailureAndKeepTheReason() {
        val stopped = GuideProbePresentation.describe(GuideProbe.Result(GuideProbe.State.TIMEOUT, 200, 30 * 1024))
        assertEquals(GuideProbePresentation.FAILURE, stopped.color)
        assertTrue(stopped.text.contains("Тайм-аут"))
        assertTrue(stopped.text.contains("КБ"))
        val completedButUnconfirmed = GuideProbePresentation.describe(GuideProbe.Result(GuideProbe.State.UNCONFIRMED, 200, GuideProbe.BYTE_LIMIT))
        assertEquals(GuideProbePresentation.FAILURE, completedButUnconfirmed.color)
        assertNull(GuideProbePresentation.describe(null).color)
    }
}
