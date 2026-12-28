package ru.jeronimo701.evatv
import org.junit.Assert.*
import org.junit.Test

class GuideProcessingBudgetTest {
    @Test fun slowButAdvancingCanExceedOldEightMinuteCeiling(){
        val b=GuideProcessingBudget(0,GuideProcessingBudget.SOURCE_HARD_MS)
        for(i in 1..12)assertTrue(b.progress(i*60_000L))
        assertTrue(b.active(780_000L))
    }
    @Test fun stalledProgressCannotExtendOrReviveTimeout(){
        val b=GuideProcessingBudget(1_000,500_000,10_000)
        assertTrue(b.progress(9_000))
        assertTrue(b.active(19_000))
        assertFalse(b.active(19_001))
        assertFalse(b.progress(19_001))
        assertFalse(b.active(20_000))
    }
    @Test fun progressNeverMovesHardCapAndClockCannotGoBack(){
        val b=GuideProcessingBudget(0,30_000,10_000)
        assertFalse(b.active(-1))
        assertTrue(b.progress(10_000));assertTrue(b.progress(20_000));assertTrue(b.progress(30_000))
        assertFalse(b.progress(30_001))
    }
    @Test fun processingAndNetworkBudgetsAreIndependentAndLastGoodIsFenced(){
        val root=java.io.File("app/src/main/java/ru/jeronimo701/evatv")
        val jobs=java.io.File(root,"GuideJobs.kt").readText()
        val body=jobs.substringAfter("private fun replaceNetworkSource(").substringBefore("private fun downloadOnce(")
        assertTrue(body.contains("downloadSpool(ctx,raw,minOf(jobHardDeadline,downloadStart+downloadAllowance)"))
        assertTrue(body.contains("checkProcessing(processing)")&&body.contains("processingProgress(processing)"))
        assertTrue(body.contains("endChunk(false)")&&body.contains("if(e !is InterruptedIOException||!stillCurrent())"))
        assertTrue(body.indexOf("IptvData.parseGuide")<body.indexOf("clearSource(db,source)"))
        assertTrue(body.indexOf("UPDATE resume SET records=")<body.indexOf("clearSource(db,source)"))
        assertTrue(jobs.contains("networkRemaining=(networkRemaining-spent).coerceAtLeast(0L)"))
    }
}
