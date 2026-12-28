package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class SettingsSectionsTest {
    @Test fun categoriesFirst(){
        assertEquals(listOf(SettingsSection.PLAYLISTS,SettingsSection.EPG),SettingsSection.entries.take(2))
        assertEquals(8,SettingsSection.entries.size)
        assertEquals("Интерфейс",SettingsSection.INTERFACE.label)
        assertEquals("Управление",SettingsSection.CONTROL.label)
    }
    @Test fun toggleOnlyOneOrNone(){
        for(clicked in SettingsSection.entries){
            assertEquals(clicked,SettingsSections.toggle(null,clicked))
            assertNull(SettingsSections.toggle(clicked,clicked))
            for(old in SettingsSection.entries.filter{it!=clicked})
                assertEquals(clicked,SettingsSections.toggle(old,clicked))
        }
    }
    @Test fun headerVisibleState(){
        for(section in SettingsSection.entries){
            assertTrue(SettingsSections.header(section,false).startsWith("▸"))
            assertTrue(SettingsSections.header(section,true).startsWith("▾"))
            assertTrue(SettingsSections.header(section,true).endsWith(section.label))
        }
    }
    @Test fun orderedRemoteFocusWithCollapsedOrExpandedRows(){
        for(size in 8..40){
            assertEquals(0,SettingsSections.nextFocus(-1,size,true,0,true))
            assertEquals(0,SettingsSections.nextFocus(0,size,false,0,true))
            for(i in 0 until size-2){
                assertEquals(i+1,SettingsSections.nextFocus(i,size,true,0,true))
                assertEquals(i+1,SettingsSections.nextFocus(i,size,true,5,true))
            }
            assertEquals(size-2,SettingsSections.nextFocus(size-2,size,true,5,true))
            assertEquals(size-1,SettingsSections.nextFocus(size-2,size,true,0,true))
            assertEquals(size-2,SettingsSections.nextFocus(size-1,size,false,0,true))
        }
    }
}
