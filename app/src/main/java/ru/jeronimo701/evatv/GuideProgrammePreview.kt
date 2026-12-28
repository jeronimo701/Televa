package ru.jeronimo701.evatv

/** Transient current/next only, never used by archive, export or programme search. */
internal class GuideProgrammePreview {
    private data class Snapshot(val token:GuideLogoPreview.Token,val serial:Long,
        val rows:Map<String,List<TvProgramme>>,val names:Map<String,Set<String>>)
    @Volatile private var active:Snapshot?=null
    private var serial=0L
    class Collector(private val now:Long) {
        private val rows=HashMap<String,Pair<TvProgramme?,TvProgramme?>>()
        fun add(item:TvProgramme) {
            if(item.stopMs<=now||(!rows.containsKey(item.channelId)&&rows.size>=4_096))return
            val old=rows[item.channelId]?:Pair(null,null)
            val p=item.copy(title=item.title.take(240),channelNames=emptyList(),catchupId=null,description=null,channelLogo=null)
            val previous=if(item.startMs<=now)old.first else old.second
            if(previous!=null&&previous.startMs<=item.startMs)return
            rows[item.channelId]=if(item.startMs<=now)Pair(p,old.second) else Pair(old.first,p)
        }
        fun snapshot():Map<String,List<TvProgramme>> = rows.mapValues { (_,v)->listOfNotNull(v.first,v.second) }
    }
    @Synchronized fun publish(token:GuideLogoPreview.Token,epoch:Long,rows:Map<String,List<TvProgramme>>,
        channels:List<GuideLogoChannel>):Boolean {
        if(token.epoch!=epoch)return false
        val names=HashMap<String,MutableSet<String>>()
        for(c in channels)for(name in (c.names+c.id).distinct()){
            val exact=IptvData.guideNameKey(name);val base=IptvData.guideBaseNameKey(name)
            if(exact.isNotBlank())names.getOrPut(exact){HashSet()}.add(c.id)
            if(base.isNotBlank())names.getOrPut(":"+base){HashSet()}.add(c.id)
        }
        active=Snapshot(token,++serial,rows,names);return true
    }
    @Synchronized fun clear(token:GuideLogoPreview.Token):Boolean{
        if(active?.token!=token)return false
        active=null;return true
    }
    fun revision(profile:String,epoch:Long):Long=active?.takeIf{it.token.profile==profile&&it.token.epoch==epoch}?.serial?:0L
    fun find(profile:String,epoch:Long,c:TvChannel):List<TvProgramme>{
        val s=active?.takeIf{it.token.profile==profile&&it.token.epoch==epoch}?:return emptyList()
        for(id in listOfNotNull(c.tvgId,c.weekId))s.rows[id]?.let{return it}
        val labels=listOfNotNull(c.name,c.tvgName)
        val exact=labels.map(IptvData::guideNameKey).filter(String::isNotEmpty).distinct()
        val base=labels.map(IptvData::guideBaseNameKey).filter(String::isNotEmpty).distinct()
        fun matches(keys:List<String>)=keys.flatMap{s.names[it].orEmpty()}.distinct().take(2)
        val ids=matches(exact);if(ids.size>1)return emptyList()
        val alternate=if(ids.isEmpty()&&exact!=base)matches(base)else emptyList()
        if(alternate.size>1)return emptyList()
        val fallback=if(ids.isEmpty()&&alternate.isEmpty())matches(base.map{":"+it})else emptyList()
        val id=ids.singleOrNull()?:alternate.singleOrNull()?:fallback.singleOrNull()?:return emptyList()
        return s.rows[id].orEmpty()
    }
}
