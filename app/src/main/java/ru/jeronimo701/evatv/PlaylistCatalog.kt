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
