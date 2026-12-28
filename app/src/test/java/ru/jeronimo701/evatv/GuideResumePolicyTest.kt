package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class GuideResumePolicyTest {
    private val at=1_800_000_000_000L
    @Test fun checkpointAgeAndBoundary(){
        val c=GuideResumePolicy.CHUNK
        assertEquals(10_000,c)
        assertTrue(GuideResumePolicy.usable(at,at,50_000,650_000,0))
        assertTrue(GuideResumePolicy.usable(at,at,100_000,650_000,0))
        assertEquals("xmltv-stage-v1",GuideResumePolicy.VERSION)
        assertTrue(GuideResumePolicy.usable(at,at+GuideResumePolicy.MAX_AGE,c,650_000,0))
        assertTrue(GuideResumePolicy.usable(at,at,0,650_000,32*1024*1024))
        assertFalse(GuideResumePolicy.usable(at,at-1,c,650_000,0))
        assertFalse(GuideResumePolicy.usable(at,at+GuideResumePolicy.MAX_AGE+1,c,650_000,0))
        assertFalse(GuideResumePolicy.usable(at,at,c-1,650_000,0))
        assertFalse(GuideResumePolicy.usable(at,at,c,c-1,0))
        assertFalse(GuideResumePolicy.usable(at,at,c,650_000,-1))
        assertFalse(GuideResumePolicy.stageKey("a".repeat(64)).matches(Regex("[0-9a-f]{64}")))
    }
    @Test fun transientPreviewExactIdAndAmbiguousNamesAndCleanup(){
        val p=GuideProgrammePreview()
        val token=GuideLogoPreview.Token("profile",7,"source")
        val collector=GuideProgrammePreview.Collector(at)
        collector.add(TvProgramme("a",at-50,at-1,"old"))
        collector.add(TvProgramme("a",at+100,at+200,"next later"))
        collector.add(TvProgramme("a",at-20,at+20,"current",catchupId="private-id",description="private-description"))
        collector.add(TvProgramme("a",at+20,at+100,"next"))
        collector.add(TvProgramme("a",at+20,at+100,"duplicate"))
        val channels=listOf(GuideLogoChannel("a",listOf("News"),null),GuideLogoChannel("b",listOf("News"),null))
        assertTrue(p.publish(token,7,collector.snapshot(),channels))
        fun c(id:String?)=TvChannel("News",tvgId=id,urls=listOf("https://example.invalid/live"))
        val found=p.find("profile",7,c("a"))
        assertEquals(listOf("current","next"),found.map{it.title})
        assertTrue(found.all{it.catchupId==null&&it.description==null})
        assertTrue(p.find("profile",7,c(null)).isEmpty())
        assertTrue(p.find("profile",8,c("a")).isEmpty())
        assertTrue(p.find("other",7,c("a")).isEmpty())
        assertFalse(p.publish(token,8,collector.snapshot(),channels))
        assertTrue(p.clear(token));assertEquals(0L,p.revision("profile",7))
    }
    @Test fun actualSaxReplay250kMatchesPrefixAt10kAnd20k(){
        val xml=ByteArrayOutputStream().apply{GZIPOutputStream(this).bufferedWriter().use{out->
            out.write("<tv><channel id=\"a\"><display-name>Test</display-name></channel>")
            repeat(250_000){i->out.write("<programme channel=\"a\" start=\"20261226000000 +0000\" stop=\"20261226010000 +0000\"><title>Synthetic $i</title></programme>")}
            out.write("</tv>")
        }}.toByteArray()
        fun scan(digest:MessageDigest,skip:Int,stop:Int):Int{
            var n=0
            try{
                IptvData.parseGuide(xml.inputStream(),channelIds=setOf("a")){p->
                    n++
                    if(n>skip)digest.update(p.title.toByteArray())
                    if(n==stop)throw InterruptedIOException("synthetic interruption")
                }
            }catch(e:InterruptedIOException){assertEquals(stop,n)}
            return n
        }
        val uninterrupted=MessageDigest.getInstance("SHA-256")
        assertEquals(250_000,scan(uninterrupted,0,Int.MAX_VALUE))
        val resumed=MessageDigest.getInstance("SHA-256")
        assertEquals(10_000,scan(resumed,0,10_000))
        assertEquals(20_000,scan(resumed,10_000,20_000))
        assertEquals(250_000,scan(resumed,20_000,Int.MAX_VALUE))
        assertArrayEquals(uninterrupted.digest(),resumed.digest())
        println("Actual SAX synthetic 250000 matched callbacks: interruptions at 10000/20000 and resumed stream digest identical")
    }
    @Test fun publicMetadataMatchingIfAvailable(){
        val dir=System.getenv("TELEVA_PUBLIC_FIXTURES")?.let{java.io.File(it)}?:return
        val m=java.io.File(dir,"loganet.m3u")
        if(!m.isFile)return
        val list=IptvData.parsePlaylist(m.readText()).channels
        val ids=list.flatMap{listOfNotNull(it.tvgId,it.weekId)}.toSet()
        val names=list.flatMap{listOfNotNull(it.tvgName,it.name)}.toSet()
        assertTrue(list.isNotEmpty())
        for(file in listOf("iptvx.xml.gz","epg2.xml.gz","day-rect-lite.xml.gz")){
            val f=java.io.File(dir,file);if(!f.isFile)continue
            val at=System.nanoTime();var count=0
            IptvData.parseGuide(f.inputStream(),ids,channelNames=names){count++}
            assertTrue("$file no programme matches",count>0)
            println("Public Loganet metadata matching: $file, entries="+list.size+", matched="+count+", ms="+(System.nanoTime()-at)/1_000_000)
        }
    }
    @Test fun reclaimPendingBeforeAdmissionAndVisibleOverlayFenced(){
        val root=java.io.File("app/src/main/java/ru/jeronimo701/evatv").takeIf{it.isDirectory}
            ?:java.io.File("src/main/java/ru/jeronimo701/evatv")
        val jobs=java.io.File(root,"GuideJobs.kt").readText()
        val refresh=jobs.substringAfter("internal fun refresh(").substringBefore("private inline fun")
        assertTrue(refresh.indexOf("reapExpiredStages(ctx,options.key,now)") in 0 until refresh.indexOf("if (!admitGuideRefresh"))
        val cleanup=jobs.substringAfter("private fun reapExpiredStages(").substringBefore("private fun purgeCheckpoints(")
        assertTrue(cleanup.contains("validHash.matches(source)")&&cleanup.contains("!spoolFile(ctx,hash,source).isFile"))
        assertTrue(cleanup.contains("removeCheckpoint(ctx,db,hash,it)")&&!cleanup.contains("DELETE FROM feeds"))
        val ui=java.io.File(root,"MainActivity.kt").readText()
        val overlay=ui.substringAfter("private fun showNowNext(){").substringBefore("private fun showRecentPlaybackChannels")
        assertTrue(overlay.contains("refreshNowNext=::update")&&overlay.contains("revision!=GuideJobs.programmePreviewRevision(mode)"))
        assertTrue(overlay.contains("current(cached)?:current(staged)")&&overlay.contains("next(cached)?:next(staged)"))
        assertTrue(ui.contains("refreshNowNext=null")&&ui.contains("if(committed||(guideProgrammePreviewEnabled()&&previewChanged))refreshNowNext?.invoke()"))
    }
}
