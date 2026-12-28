package ru.jeronimo701.evatv

/** Manual relative steps only. Never infer a missing schedule, cross a time gap,
 * use an unknown retention period, or hop over more than one programme. */
internal object ArchiveBoundaryPolicy {
    data class Move(val programme:TvProgramme,val offset:Long,val sources:List<Pair<String,Int>>)

    fun adjacent(rows:List<TvProgramme>,current:TvProgramme,direction:Int):TvProgramme? {
        val contiguous=rows.filter {
            it.stopMs>it.startMs && if(direction<0) it.stopMs==current.startMs else it.startMs==current.stopMs
        }.distinctBy{Triple(it.startMs,it.stopMs,it.catchupId)}
        return contiguous.singleOrNull()
    }

    fun resolve(channel:TvChannel,current:TvProgramme,wanted:Long,previous:TvProgramme?,next:TvProgramme?,
                now:Long,preferredIndex:Int,timeArchive:Boolean):Move? {
        val length=ArchiveTimelineRules.availableLength(current.startMs,current.stopMs,now)
        if(length<=0L||wanted in 0 until length)return null
        val candidate=if(wanted<0L)previous else next
        candidate?:return null
        if(candidate.stopMs<=candidate.startMs)return null
        if(wanted<0L&&candidate.stopMs!=current.startMs || wanted>=length&&candidate.startMs!=current.stopMs)return null
        val absolute=current.startMs+wanted
        val offset=absolute-candidate.startMs
        val available=ArchiveTimelineRules.availableLength(candidate.startMs,candidate.stopMs,now)
        if(offset !in 0 until available)return null
        val viable=if(timeArchive)TimeArchivePolicy.sources(channel,candidate,now)
            else IptvData.archiveSources(channel,candidate,now,allowInProgress=true)
        val eligible=viable.filter{(_,index)->
            val live=channel.urls.getOrNull(index)?:return@filter false
            val days=(channel.streamMetadata[live]?.let{it.catchupDays} ?: if(channel.streamMetadata[live]==null)channel.catchupDays else null)
                ?:return@filter false
            if(days !in 1..365 || now-candidate.startMs>days*86_400_000L)return@filter false
            if(offset==0L)return@filter true // Exact, provider-supplied opaque catchup-id is legal at its start only.
            // A nonzero residual needs a genuinely position-addressable request, not an invented ID.
            val probe=(available-1000L).coerceIn(0L,30_000L)
            if(probe<=0L)return@filter false
            val fresh=IptvData.archiveUrl(channel,candidate,now,index,allowScheduleAlias=true,allowInProgress=true)
            val moved=IptvData.archiveUrl(channel,candidate,now,index,allowScheduleAlias=true,positionMs=probe,allowInProgress=true)
            val aligned=offset/1000L*1000L
            val positioned=IptvData.archiveUrl(channel,candidate,now,index,allowScheduleAlias=true,positionMs=aligned,allowInProgress=true)
            fresh!=null&&moved!=null&&moved!=fresh&&positioned!=null
        }.sortedBy{if(it.second==preferredIndex)0 else 1}
        return if(eligible.isEmpty())null else Move(candidate,offset,eligible)
    }
}
