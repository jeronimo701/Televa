package ru.jeronimo701.evatv

/** Validated complete XMLTV channel metadata; independent of uncommitted programme rows. */
data class GuideLogoChannel(val id:String,val names:List<String>,val logo:String?)

/** A single transient source-scoped snapshot; never persisted, never shared across profiles. */
internal class GuideLogoPreview {
    data class Token(val profile:String,val epoch:Long,val feed:String)
    private data class Snapshot(val token:Token,val serial:Long,val rows:Map<String,String>,val aliases:Map<String,Set<String>>)
    @Volatile private var active:Snapshot?=null
    private var serial=0L
    @Synchronized fun publish(token:Token,currentEpoch:Long,entries:List<GuideLogoChannel>):Boolean{
        if(token.epoch!=currentEpoch)return false
        val rows=HashMap<String,String>()
        val names=HashMap<String,MutableSet<String>>()
        for(c in entries){
            c.logo?.takeIf { GuideHttpPolicy.checkedUri(it)!=null }?.let{rows.putIfAbsent(c.id,it)}
            for(name in (c.names+c.id).distinct()){
                val exact=IptvData.guideNameKey(name)
                val base=IptvData.guideBaseNameKey(name)
                if(exact.isNotBlank())names.getOrPut(exact){HashSet()}.add(c.id)
                if(base.isNotBlank())names.getOrPut(":"+base){HashSet()}.add(c.id)
            }
        }
        active=Snapshot(token,++serial,rows,names)
        return true
    }
    @Synchronized fun clear(token:Token):Boolean {
        if(active?.token!=token)return false
        active=null
        return true
    }
    fun revision(profile:String,epoch:Long):Long=active?.takeIf{it.token.profile==profile&&it.token.epoch==epoch}?.serial?:0L
    fun find(profile:String,epoch:Long,channel:TvChannel):String?{
        val data=active?.takeIf{it.token.profile==profile&&it.token.epoch==epoch}?:return null
        for(id in listOfNotNull(channel.tvgId,channel.weekId))data.rows[id]?.let{return it}
        val labels=listOfNotNull(channel.name,channel.tvgName)
        val exact=labels.map(IptvData::guideNameKey).filter(String::isNotEmpty).distinct()
        val base=labels.map(IptvData::guideBaseNameKey).filter(String::isNotEmpty).distinct()
        fun matches(keys:List<String>)=keys.flatMap{data.aliases[it].orEmpty()}.distinct().take(2)
        val ids=matches(exact)
        if(ids.size>1)return null
        val alternate=if(ids.isEmpty()&&exact!=base)matches(base)else emptyList()
        if(alternate.size>1)return null
        val fallback=if(ids.isEmpty()&&alternate.isEmpty())matches(base.map{":"+it})else emptyList()
        val id=ids.singleOrNull()?:alternate.singleOrNull()?:fallback.singleOrNull()?:return null
        return data.rows[id]
    }
}
