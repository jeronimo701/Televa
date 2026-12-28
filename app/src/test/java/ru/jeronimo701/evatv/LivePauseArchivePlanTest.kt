package ru.jeronimo701.evatv

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Regression: paused live stays live, even with catchup on the current or alternate stream. */
class LivePauseArchivePlanTest {
    private val now=1_800_000_000_000L
    private val template="?offset=-\${offset}&utcstart=\${timestamp}"
    private fun s(i:Int)="https://example.test/live/$i?token=synthetic"
    private fun meta(i:Int,days:Int?=null,t:String?=null)=TvStreamMetadata("id$i",null,null,
        if(t!=null)"append" else null,t,days,false,"Stream $i")
    private fun c(vararg metadata:TvStreamMetadata)=TvChannel("Channel",tvgId="id0",urls=metadata.indices.map(::s),
        streamMetadata=metadata.mapIndexed{i,m->s(i) to m}.toMap())
    @Test fun directSingleWithCatchupRemainsOriginalLiveUrl(){
        val channel=c(meta(0,7,template))
        assertTrue(IptvData.advertisesArchive(channel,now))
        val index=LivePauseRules.resumeIndex(channel.urls.indices.toList(),0,0)!!
        assertEquals(s(0),channel.urls[index])
    }
    @Test fun directSecondDoesNotSwitchToThirdCatchup(){
        val channel=c(meta(0),meta(1),meta(2,7,template))
        assertTrue(IptvData.advertisesArchive(channel,now))
        val order=listOf(0,1,2)
        assertEquals(1,order[LivePauseRules.resumeIndex(order,1,1)!!])
        val manual=IptvData.archiveSources(channel,TvProgramme("id2",now-120000L,now-1000L,"Episode",listOf(channel.name)),now)
        assertEquals(listOf(2),manual.map{it.second})
        assertTrue(manual.single().first.contains("offset=-120"))
    }
    @Test fun explicitlySelectedCurrentArchiveStillSupportsTimestampSeek(){
        val channel=c(meta(0,7,template))
        val p=TvProgramme("id0",now-120000L,now+120000L,"Episode",listOf(channel.name))
        assertNotNull(IptvData.archiveUrl(channel,p,now,0,allowInProgress=true))
        assertTrue(IptvData.archiveUrl(channel,p,now,0,positionMs=60_000L,allowInProgress=true)!!.contains("offset=-60"))
    }
    @Test fun loganetMetadataOnlySameDirectSource(){
        val file=System.getenv("TELEVA_LOGANET_METADATA")?.let(::File)?:return
        val raw=IptvData.parsePlaylist(file.readText(),"https://raw.githubusercontent.com/loganettv/playlists/main/all.m3u")
        val merged=IptvData.mergeChannels(raw.channels)
        var archiveChannels=0;var checked=0;var alternates=0
        for(ch in merged){
            val p=TvProgramme(ch.tvgId.orEmpty(),now-120_000L,now-1_000L,"Episode",listOf(ch.name))
            val archiveSources=IptvData.archiveSources(ch,p,now)
            if(archiveSources.isNotEmpty())archiveChannels++
            for(index in ch.urls.indices){
                val order=ch.urls.indices.reversed().toList()
                assertEquals(index,order[LivePauseRules.resumeIndex(order,index,0)!!])
                checked++
                if(archiveSources.isNotEmpty()&&index !in archiveSources.map{it.second})alternates++
            }
        }
        println("Loganet metadata only: raw=${raw.channels.size}, grouped=${merged.size}, manualArchive=$archiveChannels, directChecks=$checked, alternateNotSelected=$alternates")
        assertTrue(archiveChannels>0&&alternates>0)
    }
}
