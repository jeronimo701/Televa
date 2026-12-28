package ru.jeronimo701.evatv

import java.util.UUID

data class NamedTvPlaylist(val id:String,val name:String,val url:String) {
    val imported:Boolean get()=url.isBlank()

    companion object {
        const val LIMIT=30
        const val NAME_LIMIT=80
        const val LEGACY_URL="legacy-url"
        const val LEGACY_FILE="legacy-file"
        fun newId()=UUID.randomUUID().toString()
        fun validId(id:String)=id==LEGACY_URL||id==LEGACY_FILE||
            id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
    }
}

/** Persisted IDs identify historical source/cache namespaces, not their displayed order. */
internal object BuiltInPlaylists {
    const val MAIN="fork"
    const val RESERVE="default"
    const val MAIN_LABEL="Стандартный · Jeronimo и Ева"
    const val RESERVE_LABEL="Резервный · Briaks01 (оригинал)"
    val displayIds=listOf(MAIN,RESERVE)
    val labels=listOf(MAIN_LABEL,RESERVE_LABEL)
    fun sourceAt(position:Int)=displayIds.getOrNull(position)
    fun position(id:String)=displayIds.indexOf(id)
    fun defaultFork(savedSelection:Boolean?,legacyCustomPresent:Boolean,mainCached:Boolean,reserveCached:Boolean):Boolean =
        savedSelection ?: if(legacyCustomPresent||mainCached||reserveCached) legacyCustomPresent||mainCached else true
}
