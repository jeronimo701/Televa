package ru.jeronimo701.evatv

/** Main-only starter: a validated local cache always wins. */
internal object StarterCatalogue {
    fun asset(mode:String,custom:Boolean,hasCache:Boolean):String? =
        if(mode=="standard"&&!custom&&!hasCache)"catalog/starter-main.m3u" else null
}
