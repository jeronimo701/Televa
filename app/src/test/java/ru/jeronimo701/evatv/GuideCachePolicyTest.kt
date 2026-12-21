package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class GuideCachePolicyTest {
    @Test fun cachedSourcesStayAvailableUntilBoundedLimit() {
        assertEquals(listOf("older"), GuideCachePolicy.evictFeeds(
            listOf("main"), listOf("newer", "main", "older"), 2))
        assertEquals(emptyList<String>(), GuideCachePolicy.evictFeeds(
            listOf("main"), listOf("backup"), 2))
    }

    @Test fun resolutionVariantsCanShareScheduleButOffsetsCannot() {
        val base = TvChannel("Звезда HD", urls = emptyList())
        val plus = base.copy(name = "Звезда (+2) HD")
        val minus = base.copy(name = "Звезда -2 HD")
        assertTrue(GuideCachePolicy.sameOffset(base, listOf("Звезда")))
        assertTrue(GuideCachePolicy.sameOffset(plus, listOf("Звезда +2")))
        assertFalse(GuideCachePolicy.sameOffset(plus, listOf("Звезда")))
        assertFalse(GuideCachePolicy.sameOffset(minus, listOf("Звезда +2")))
        assertFalse(GuideCachePolicy.sameOffset(base, listOf("Звезда +2")))
        assertFalse(GuideCachePolicy.sameOffset(base, listOf("Звезда", "Звезда +2")))
    }
}
