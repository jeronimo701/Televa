package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class ShowcaseDrawerFocusTest {
    @Test fun middleCategoryStaysInListEvenJustAfterOpening() {
        assertFalse(ShowcaseDrawerFocus.upEntersSearch(5, 5))
        assertFalse(ShowcaseDrawerFocus.upEntersSearch(1, 0))
        assertFalse(ShowcaseDrawerFocus.upEntersSearch(-1, 5))
    }

    @Test fun onlyFirstCategoryCanMoveUpToSearch() {
        assertTrue(ShowcaseDrawerFocus.upEntersSearch(0, 5))
        assertTrue(ShowcaseDrawerFocus.upEntersSearch(-1, 0))
        assertFalse(ShowcaseDrawerFocus.upEntersSearch(-1, -1))
        assertEquals(0, ShowcaseDrawerFocus.firstCategory)
    }
}