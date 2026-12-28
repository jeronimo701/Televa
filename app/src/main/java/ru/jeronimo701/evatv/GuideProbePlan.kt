package ru.jeronimo701.evatv

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Availability checks intentionally do not reuse the updater's mirror dedup/fallback policy. */
internal object GuideProbePlan {
    class Target(val label:String,val address:String) {
        override fun toString():String=label // do not include private query parameters in diagnostics
    }

    fun targets(entered:String,active:List<String>,saved:List<List<String>>,
                extras:List<String> = emptyList(),includeTeleva:Boolean=false):List<Target> {
        val result=ArrayList<Target>()
        val exact=HashSet<String>()
        fun add(label:String,raw:String,allowInvalid:Boolean=false) {
            val address=raw.trim()
            if(address.isNotEmpty()&&(allowInvalid||GuideHttpPolicy.checkedUri(address)!=null)&&exact.add(address))
                result.add(Target(label,address))
        }
        for(id in GuideSourceOptions.displayIds){
            if(!includeTeleva&&id in GuideSourceOptions.televaIds)continue
            when(id){
                2 -> add("EPGX",GuideJobs.FALLBACK)
                5 -> add("Loganet / IPTVX",GuideJobs.LOGANET)
                else -> GuideSourceOptions.manualUrl(id)?.let { add(GuideSourceOptions.labels[id],it) }
            }
        }
        add("Свой XMLTV",entered,allowInvalid=true)
        extras.forEachIndexed { index,url -> add("Свой XMLTV · дополнительный "+(index+1),url) }
        active.forEachIndexed{ index,url -> add("Активный плейлист · EPG "+(index+1),url) }
        saved.forEachIndexed{ index,urls ->
            urls.forEachIndexed{ number,url -> add("Сохранённый плейлист "+(index+1)+" · EPG "+(number+1),url) }
        }
        return result
    }

    /** Only a bounded local header; never traverse stream URLs or fetch a playlist. */
    fun localHeader(input:InputStream,base:String?):List<String> {
        val line=ByteArrayOutputStream()
        var bytes=0
        while(bytes<64*1024){
            val next=input.read()
            if(next>=0)bytes++
            if(next==-1||next==10){
                val value=line.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF").trim()
                if(value.startsWith("#EXTM3U",true))
                    return IptvData.parsePlaylist(value,base).guideUrls
                if(next==-1||value.startsWith("#EXTINF",true)||value.startsWith("#EXT-X-",true)||
                    (value.isNotEmpty()&&!value.startsWith("#")))return emptyList()
                line.reset()
            } else line.write(next)
        }
        return emptyList()
    }
}
