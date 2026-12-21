package ru.jeronimo701.evatv

import java.text.Normalizer
import java.util.Locale
import java.util.PriorityQueue
import kotlin.math.abs

internal enum class ProgrammeFilter(val label:String){
    ALL("Все"), LIVE("Сейчас"), NEXT("Будет"), PAST("Прошло"), ARCHIVE("Есть архив")
}
internal enum class ProgrammeAction(val label:String){
    CHANNEL("Открыть канал"), LIVE("Смотреть эфир"), LATER("Смотреть позже"),
    ARCHIVE("Смотреть запись"), UNAVAILABLE("Записи нет")
}
internal data class ProgrammeSearchHit(val channel:TvChannel,val item:TvProgramme?,val action:ProgrammeAction)

internal fun programmeAction(c:TvChannel,p:TvProgramme,now:Long)=when {
    p.startMs>now -> ProgrammeAction.LATER
    p.stopMs>now -> ProgrammeAction.LIVE
    IptvData.archiveSources(c,p,now).isNotEmpty() -> ProgrammeAction.ARCHIVE
    else -> ProgrammeAction.UNAVAILABLE
}

internal class ProgrammeSearch(raw:String,private val filter:ProgrammeFilter,private val now:Long){
    private data class Ranked(val hit:ProgrammeSearchHit,val category:Int,val distance:Long,val sequence:Long)
    private val order=compareBy<Ranked>({it.category},{it.distance},{it.sequence})
    private val best=PriorityQueue<Ranked>(order.reversed())
    private val tokens=key(raw).split(space).filter{it.isNotBlank()}.take(10)
    private var matches=0L
    private var channelName=""
    private var channelMatches=false
    private fun key(s:String)=Normalizer.normalize(s,Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('ё','е')
    fun channel(c:TvChannel){
        channelName=key(c.name)
        channelMatches=tokens.isNotEmpty()&&tokens.all{it in channelName}
        if(channelMatches&&filter==ProgrammeFilter.ALL)
            consider(ProgrammeSearchHit(c,null,ProgrammeAction.CHANNEL),0,0)
    }
    fun programme(c:TvChannel,p:TvProgramme){
        if(!channelMatches){
            val programme=key(p.title)
            if(!tokens.all{it in channelName||it in programme})return
        }
        if(filter==ProgrammeFilter.LIVE&&!(p.startMs<=now&&p.stopMs>now))return
        if(filter==ProgrammeFilter.NEXT&&p.startMs<=now)return
        if((filter==ProgrammeFilter.PAST||filter==ProgrammeFilter.ARCHIVE)&&p.stopMs>now)return
        val action=programmeAction(c,p,now)
        if(filter==ProgrammeFilter.ARCHIVE&&action!=ProgrammeAction.ARCHIVE)return
        val category=when(action){
            ProgrammeAction.LIVE->1
            ProgrammeAction.LATER->2
            ProgrammeAction.ARCHIVE->3
            else->4
        }
        val distance=abs((if(action==ProgrammeAction.LATER)p.startMs else p.stopMs)-now)
        consider(ProgrammeSearchHit(c,p,action),if(filter==ProgrammeFilter.PAST)1 else category,distance)
    }
    private fun consider(hit:ProgrammeSearchHit,category:Int,distance:Long){
        val item=Ranked(hit,category,distance,matches++)
        if(best.size<LIMIT)best.add(item)
        else if(order.compare(item,best.peek()!!)<0){best.poll();best.add(item)}
    }
    fun result()=best.sortedWith(order).map{it.hit}
    fun truncated()=matches>LIMIT
    companion object {
        const val LIMIT=160
        private val space=Regex("\\s+")
    }
}
