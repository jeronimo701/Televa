package ru.jeronimo701.evatv

import java.net.URI
import java.util.Locale

/** Logo references from the public IPTVX guide declared by Loganet. No logos or streams are embedded. */
internal class PlaylistPicons(lines:Sequence<String>) {
    private val byId = HashMap<String,String>()
    private val exact = HashMap<String,MutableSet<String>>()
    private val base = HashMap<String,MutableSet<String>>()

    init {
        for(line in lines) {
            val parts=line.split('\t')
            val id=parts.getOrNull(0)?.takeIf(idPattern::matches)?:continue
            val file=parts.getOrNull(1)?.takeIf(filePattern::matches)?:continue
            val url="https://abc.doas.top/picons/$file"
            byId[id]=url
            for(name in parts.drop(2)) {
                IptvData.guideNameKey(name).takeIf{it.isNotEmpty()}?.let{exact.getOrPut(it){HashSet()}.add(url)}
                IptvData.guideBaseNameKey(name).takeIf{it.isNotEmpty()}?.let{base.getOrPut(it){HashSet()}.add(url)}
            }
        }
    }

    fun bind(list:TvPlaylist):TvPlaylist {
        if(!applicable(list))return list
        return list.copy(channels=list.channels.map{channel->
            if(!channel.logo.isNullOrBlank())channel else {
                val url=channel.tvgId?.let(byId::get)?:findName(channel,exact,IptvData::guideNameKey)
                    ?:findName(channel,base,IptvData::guideBaseNameKey)
                if(url==null)channel else channel.copy(logo=url)
            }
        })
    }

    private fun findName(channel:TvChannel, index:Map<String,Set<String>>, key:(String)->String):String? {
        val hits=listOfNotNull(channel.tvgName,channel.name).map(key).distinct()
            .flatMap{index[it].orEmpty()}.distinct()
        return hits.singleOrNull()
    }

    companion object {
        private val idPattern=Regex("[a-zA-Z0-9_.-]{1,125}")
        private val filePattern=Regex("[a-zA-Z0-9_.-]{1,125}[.]png")

        fun applicable(list:TvPlaylist):Boolean=list.guideUrls.any{ raw->
            runCatching{
                val uri=URI(raw)
                uri.scheme?.lowercase(Locale.ROOT) in setOf("http","https")&&
                    uri.host?.lowercase(Locale.ROOT)=="iptvx.one"&&
                    uri.rawUserInfo==null&&(uri.port==-1||uri.port==443||uri.port==80)&&
                    uri.rawQuery==null&&uri.rawFragment==null&&uri.rawPath in setOf("/EPG","/EPG/")
            }.getOrDefault(false)
        }
    }
}
