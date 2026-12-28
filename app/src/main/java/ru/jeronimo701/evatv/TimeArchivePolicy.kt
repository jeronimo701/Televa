package ru.jeronimo701.evatv

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Lightweight date/hour playback descriptors only. Never persisted as EPG rows. */
internal object TimeArchivePolicy {
    private const val HOUR=3_600_000L
    private const val DAY=86_400_000L
    data class Day(val startMs:Long,val stopMs:Long)
    data class Block(val startMs:Long,val stopMs:Long,val nominalStartMs:Long,val nominalStopMs:Long)

    private fun calendar(at:Long,zone:TimeZone)=Calendar.getInstance(zone).apply{timeInMillis=at}
    private fun dayStart(at:Long,zone:TimeZone):Long{
        val c=calendar(at,zone)
        val y=c.get(Calendar.YEAR);val m=c.get(Calendar.MONTH);val d=c.get(Calendar.DAY_OF_MONTH)
        return Calendar.getInstance(zone).apply{clear();set(y,m,d,0,0,0)}.timeInMillis
    }
    private fun adjacentDay(at:Long,delta:Int,zone:TimeZone):Long =
        dayStart(calendar(at,zone).apply{add(Calendar.DATE,delta)}.timeInMillis,zone)
    private fun floorSecond(at:Long)=at/1000*1000
    private fun ceilSecond(at:Long)=(at+999)/1000*1000
    private fun retention(c:TvChannel):Int?=c.urls.indices.mapNotNull{IptvData.timeArchiveRetentionDays(c,it)}.maxOrNull()
    private fun oldest(c:TvChannel,now:Long):Long?=retention(c)?.let{now-it*DAY}

    fun sources(c:TvChannel,p:TvProgramme,now:Long):List<Pair<String,Int>> =
        c.urls.indices.mapNotNull{i->
            if(IptvData.timeArchiveRetentionDays(c,i)==null)null
            else IptvData.archiveUrl(c,p,now,i,allowScheduleAlias=true,allowInProgress=true)?.let{it to i}
        }.distinctBy{it.first}

    private fun descriptor(c:TvChannel,start:Long,stop:Long,title:String):TvProgramme=
        TvProgramme(c.tvgId?.takeIf{it.isNotBlank()}?:c.name,start,stop,title,channelNames=listOf(c.name))
    fun programme(c:TvChannel,block:Block,zone:TimeZone,locale:Locale=Locale.getDefault()):TvProgramme =
        descriptor(c,block.startMs,block.stopMs,"Архив по времени · "+dateLabel(block.startMs,zone,locale)+" "+blockLabel(block,zone,locale))

    private fun buildBlock(c:TvChannel,a:Long,b:Long,now:Long):Block?{
        val floor=oldest(c,now)?:return null
        val start=ceilSecond(maxOf(a,floor))
        val end=floorSecond(minOf(b,now))
        if(end-start<1000L)return null
        if(sources(c,descriptor(c,start,end,""),now).isEmpty())return null
        return Block(start,end,a,b)
    }
    fun refreshBlock(c:TvChannel,b:Block,now:Long):Block?=buildBlock(c,b.nominalStartMs,b.nominalStopMs,now)

    /** Newest date first; one calendar day at a time avoids thousands of UI rows. */
    fun days(c:TvChannel,now:Long,zone:TimeZone):List<Day>{
        val floor=oldest(c,now)?:return emptyList()
        if(now<=0||floor<0)return emptyList()
        val earliest=dayStart(floor,zone)
        var at=dayStart(now,zone)
        val out=mutableListOf<Day>()
        repeat(367){
            if(at<earliest)return out
            val end=adjacentDay(at,1,zone)
            if(end<=at)return out
            // A compatible template must actually expand within that day's retained interval.
            val a=maxOf(at,floor)
            if(buildBlock(c,a,minOf(end,a+HOUR),now)!=null)out.add(Day(at,end))
            val previous=adjacentDay(at,-1,zone)
            if(previous>=at)return out
            at=previous
        }
        return out
    }

    /** Advance on the actual clock, respecting shortened/repeated hours at DST.
     * Non-hour offset changes can create an adjacent partial interval; wall clock labels
     * include offsets whenever a repeated/changed offset makes them ambiguous.
     */
    fun blocks(c:TvChannel,day:Day,now:Long,zone:TimeZone):List<Block>{
        val out=mutableListOf<Block>();var at=day.startMs
        repeat(30){
            if(at>=day.stopMs||at>=now)return out
            val cal=calendar(at,zone)
            val inside=cal.get(Calendar.MINUTE)*60_000L+cal.get(Calendar.SECOND)*1000L+cal.get(Calendar.MILLISECOND)
            val end=minOf(day.stopMs,at+(HOUR-inside).coerceAtLeast(1000L))
            buildBlock(c,at,end,now)?.let(out::add)
            if(end<=at)return out
            at=end
        }
        return out
    }
    fun next(c:TvChannel,current:TvProgramme,now:Long,zone:TimeZone):TvProgramme?{
        if(current.stopMs>=now)return null
        val start=dayStart(current.stopMs,zone)
        val day=Day(start,adjacentDay(start,1,zone))
        // No invented continuation after a partial live-edge request.
        val next=blocks(c,day,now,zone).firstOrNull{it.nominalStartMs==current.stopMs&&it.startMs==current.stopMs}?:return null
        return programme(c,next,zone)
    }
    /** Exact predecessor including local midnight and DST transitions. */
    fun previous(c:TvChannel,current:TvProgramme,now:Long,zone:TimeZone):TvProgramme?{
        if(current.startMs<=0L)return null
        val start=dayStart(current.startMs-1L,zone)
        val day=Day(start,adjacentDay(start,1,zone))
        val previous=blocks(c,day,now,zone).lastOrNull{it.nominalStopMs==current.startMs&&it.stopMs==current.startMs}?:return null
        return programme(c,previous,zone)
    }
    private fun format(pattern:String,at:Long,zone:TimeZone,locale:Locale)=
        SimpleDateFormat(pattern,locale).apply{timeZone=zone}.format(Date(at))
    fun dateLabel(at:Long,zone:TimeZone,locale:Locale=Locale.getDefault())=format("dd.MM.yyyy EEE",at,zone,locale)
    fun blockLabel(block:Block,zone:TimeZone,locale:Locale=Locale.getDefault()):String{
        val a=block.startMs;val b=block.stopMs
        val offsetA=zone.getOffset(a);val offsetB=zone.getOffset(b)
        val overlap=zone.getOffset(a-HOUR)!=offsetA||zone.getOffset(a+HOUR)!=offsetA||offsetA!=offsetB
        val p=if(overlap)"HH:mm Z" else "HH:mm"
        return format(p,a,zone,locale)+"–"+format(p,b,zone,locale)
    }
}
