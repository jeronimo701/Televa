package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class PlaylistRemovalTest {
    private val ordinary=NamedTvPlaylist("fixture-a","QA URL","https://example.invalid/qa.m3u")
    private val imported=NamedTvPlaylist("fixture-b","QA Import","")
    private val initial=LocalTvSettings(namedPlaylists=listOf(ordinary,imported),
        epgUrl="https://example.invalid/guide.xml", layoutGrid=true, guideDays=7, guideFallback=false)

    @Test fun activeRemovalReturnsToStandardWithoutResettingPreferences() {
        val updated=initial.withSource(ordinary.id).withoutPlaylist(ordinary.id)!!
        assertEquals("default",updated.sourceId())
        assertFalse(updated.custom)
        assertFalse(updated.fork)
        assertEquals("",updated.playlistUrl)
        assertEquals(listOf(imported),updated.namedPlaylists)
        assertEquals(initial.epgUrl,updated.epgUrl)
        assertEquals(initial.layoutGrid,updated.layoutGrid)
        assertEquals(initial.guideDays,updated.guideDays)
        assertEquals(initial.guideFallback,updated.guideFallback)
    }

    @Test fun inactiveRemovalLeavesActiveSourceIncludingAnImportedFile() {
        val updated=initial.withSource(imported.id).withoutPlaylist(ordinary.id)!!
        assertEquals(imported.id,updated.sourceId())
        assertTrue(updated.custom)
        assertTrue(updated.playlistUrl.isBlank())
        assertEquals(listOf(imported),updated.namedPlaylists)
        val fork=initial.withSource("fork").withoutPlaylist(imported.id)!!
        assertEquals("fork",fork.sourceId())
        assertEquals(listOf(ordinary),fork.namedPlaylists)
    }

    @Test fun builtInAndUnknownSourcesAreIneligible() {
        assertNull(initial.withoutPlaylist("default"))
        assertNull(initial.withoutPlaylist("fork"))
        assertNull(initial.withoutPlaylist("missing"))
    }
}
