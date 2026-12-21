package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class ArchiveBookmarkRulesTest {
    @Test fun bookmarkCannotCrossProfilesChannelsOrEpisodes() {
        val key=ArchiveBookmarkRules.keyFor("profileA","news",1000,2000)
        val variants=listOf(
            ArchiveBookmarkRules.keyFor("profileB","news",1000,2000),
            ArchiveBookmarkRules.keyFor("profileA","another",1000,2000),
            ArchiveBookmarkRules.keyFor("profileA","news",1001,2000),
            ArchiveBookmarkRules.keyFor("profileA","news",1000,2001),
        )
        assertEquals(32,key?.length)
        assertFalse(key in variants)
        assertEquals(4,variants.toSet().size)
        assertNull(ArchiveBookmarkRules.keyFor("profileA","news",2000,2000))
    }

    @Test fun savesOnlyBoundedPositionsAwayFromStartAndFinish() {
        assertTrue(ArchiveBookmarkRules.canSave(25_000,60_000))
        assertFalse(ArchiveBookmarkRules.canSave(4_999,60_000))
        assertFalse(ArchiveBookmarkRules.canSave(55_000,60_000))
        assertFalse(ArchiveBookmarkRules.canSave(60_000,60_000))
        assertFalse(ArchiveBookmarkRules.canSave(25_000,-1))
        assertFalse(ArchiveBookmarkRules.canSave(999_999_999,1_000_000_000))
    }

    @Test fun expiresOldPositionsAndRejectsFutureOrMalformedValues() {
        val now=1_800_000_000_000L
        val data=ArchiveBookmarkRules.encode(65_000,now-5000)
        assertEquals(65_000L,ArchiveBookmarkRules.decode(data,now)?.position)
        assertNull(ArchiveBookmarkRules.decode(data,now+31L*24*60*60*1000))
        assertNull(ArchiveBookmarkRules.decode(ArchiveBookmarkRules.encode(65_000,now+1),now))
        assertNull(ArchiveBookmarkRules.decode("oops",now))
        assertEquals("01:05",ArchiveBookmarkRules.label(65_000))
        assertEquals("1:01:05",ArchiveBookmarkRules.label(3_665_000))
    }
}