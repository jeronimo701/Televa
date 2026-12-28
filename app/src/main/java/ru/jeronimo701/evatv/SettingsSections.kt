package ru.jeronimo701.evatv

internal enum class SettingsSection(val label:String) {
    PLAYLISTS("Плейлисты и каналы"),
    EPG("Телепрограмма (EPG)"),
    PLAYBACK("Воспроизведение и архив"),
    INTERFACE("Интерфейс"),
    CONTROL("Управление"),
    LAN("Настройка с телефона"),
    BACKUP("Резервные копии"),
    ABOUT("О приложении")
}

/** Accordion and ordered remote traversal, independent of Android for regression testing. */
internal object SettingsSections {
    fun toggle(open:SettingsSection?,clicked:SettingsSection):SettingsSection? =
        if(open==clicked)null else clicked
    fun header(section:SettingsSection,open:Boolean):String =
        (if(open)"▾  " else "▸  ")+section.label
    fun nextFocus(index:Int,size:Int,down:Boolean,repeats:Int,hasFooter:Boolean):Int {
        if(size<=0)return -1
        if(index !in 0 until size)return 0
        if(down&&hasFooter&&index==size-2&&repeats>0)return index
        return (index+if(down)1 else -1).coerceIn(0,size-1)
    }
}
