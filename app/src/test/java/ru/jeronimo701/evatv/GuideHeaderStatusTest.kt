package ru.jeronimo701.evatv
import org.junit.Assert.*
import org.junit.Test

class GuideHeaderStatusTest {
    @Test fun matchShowsActualBytesPercentAndFoundCount(){
        val p=GuideJobs.Progress(GuideJobs.Phase.MATCH,bytes=45,total=100,records=10000)
        assertEquals("Разбор/сопоставление 45%\nНайдено: 10000",GuideHeaderStatus.label(p))
        assertEquals("Разбор 45%\nНайдено: 10000",GuideHeaderStatus.label(p,true))
        assertEquals("Разбор/сопоставление\nНайдено: 10",GuideHeaderStatus.label(p.copy(total=0,records=10)))
        assertTrue(GuideHeaderStatus.label(p.copy(bytes=100))!!.contains("99%"))
    }
    @Test fun noMisleadingCompletionOrFakeDownloadPercent(){
        assertNull(GuideHeaderStatus.label(null))
        assertNull(GuideHeaderStatus.label(GuideJobs.Progress(GuideJobs.Phase.DONE)))
        assertNull(GuideHeaderStatus.label(GuideJobs.Progress(GuideJobs.Phase.FAILED)))
        assertEquals("Загрузка",GuideHeaderStatus.label(GuideJobs.Progress(GuideJobs.Phase.DOWNLOAD)))
        assertEquals("В очереди",GuideHeaderStatus.label(GuideJobs.Progress(GuideJobs.Phase.QUEUED)))
    }
    @Test fun generalSettingsUsesExistingTickAndNonFocusableFooterLabel(){
        val root=java.io.File("app/src/main/java/ru/jeronimo701/evatv")
        val source=java.io.File(root,"MainActivity.kt").readText()
        assertTrue(source.contains("updateGuideHeader(status)"))
        assertTrue(source.contains("GuideHeaderStatus.label(status,compact)"))
        assertTrue(source.contains("isFocusable=false;isClickable=false"))
        assertTrue(source.contains("main.postDelayed(this,450L)")&&source.contains("main.removeCallbacks(progressTick)"))
        assertTrue(source.contains("getButton(AlertDialog.BUTTON_NEGATIVE)")&&source.contains("ordered.lastOrNull()===footer"))
    }
}
