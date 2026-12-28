package ru.jeronimo701.evatv

/** Explicit opt-in; missing/legacy backup values are OFF, never inherit a live choice. */
internal object SubtitlePreference {
    const val KEY="subtitles_enabled"
    const val DEFAULT_ENABLED=false
    fun disableTextTracks(enabled:Boolean)=!enabled
    fun normalized(values:Map<String,Any>):Map<String,Any> = values.toMutableMap().apply {
        put(KEY,(values[KEY] as? Boolean)?:DEFAULT_ENABLED)
    }
}
