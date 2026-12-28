package ru.jeronimo701.evatv

/** Presentation-only option. Never part of the durable source or spool identity. */
internal object GuideProgrammePreviewPreference {
    const val KEY="guide_programme_preview"
    const val DEFAULT_ENABLED=true
    fun normalized(values:Map<String,Any>):Map<String,Any> = values.toMutableMap().apply{
        put(KEY,(values[KEY] as? Boolean)?:DEFAULT_ENABLED)
    }
    fun collector(enabled:Boolean,now:Long):GuideProgrammePreview.Collector? =
        if(enabled)GuideProgrammePreview.Collector(now)else null
}
