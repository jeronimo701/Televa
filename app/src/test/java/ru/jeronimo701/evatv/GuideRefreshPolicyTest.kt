package ru.jeronimo701.evatv

import org.junit.Assert.assertEquals
import org.junit.Test

class GuideRefreshPolicyTest {
    @Test fun stalledFirstSourceLeavesTimeForSecond() {
        val budget = 480_000L
        val first = GuideJobs.sourceDeadline(0L, budget, 2)
        assertEquals(240_000L, first)
        assertEquals(480_000L, GuideJobs.sourceDeadline(first + 8_000L, budget, 1))
    }

    @Test fun sourceEndingQuicklyGivesUnusedTimeToRemainingSources() {
        assertEquals(120_000L, GuideJobs.sourceDeadline(0L, 480_000L, 4))
        assertEquals(166_000L, GuideJobs.sourceDeadline(9_000L, 480_000L, 3))
        assertEquals(490_000L, GuideJobs.sourceDeadline(490_000L, 480_000L, 1))
    }

    @Test fun currentScheduleOutranksFutureAndExpiredEvenAtBoundary() {
        fun slots(start: Long, stop: Long) = listOf(TvProgramme("sample", start, stop, "Sample"))
        val now = 100L
        assertEquals(3, GuideJobs.programmeCoverage(slots(100L, 150L), now))
        assertEquals(2, GuideJobs.programmeCoverage(slots(101L, 120L), now))
        assertEquals(1, GuideJobs.programmeCoverage(slots(80L, 100L), now))
        assertEquals(0, GuideJobs.programmeCoverage(emptyList(), now))
    }
    @Test fun iptvxSmallGuideUsesMoscowTimeAndHandlesMidnight() {
        val day = "\u0031\u0038 \u0434\u0435\u043a\u0430\u0431\u0440\u044f 2026"
        val html = """<h3>$day</h3><span class="prog_time">23:45</span>
             <span class="prog_title :">Family &amp; Friends</span>
             <span class='prog_time'>00:15</span><span class='prog_title'>Next</span>"""
        val result = StandardGuide.parseIptvxHtml(html, "fixture")
        assertEquals(listOf("Family & Friends", "Next"), result.map { it.title })
        assertEquals(30 * 60 * 1000L, result[1].startMs - result[0].startMs)
        assertEquals(result[1].startMs, result[0].stopMs)
        assertEquals("fixture", result[0].channelId)
    }
}
