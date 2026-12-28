package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class GuideLogoPreviewTest {
    private val one=GuideLogoChannel("a",listOf("News"),"https://example.invalid/a.png")
    private fun channel(id:String?=null,name:String="News")=TvChannel(name,tvgId=id,urls=listOf("https://example.invalid/test.m3u8"))
    @Test fun validatedChannelsPublishedBeforeFirstProgrammeFromGzip(){
        val xml="""<tv><channel id="a"><display-name>News</display-name><icon src="https://example.invalid/a.png"/></channel>
            <programme channel="a" start="20261226000000 +0000" stop="20261226010000 +0000"><title>First</title></programme>
            <programme channel="a" start="20261226010000 +0000" stop="20261226020000 +0000"><title>Second</title></programme></tv>"""
        val bytes=ByteArrayOutputStream().apply{GZIPOutputStream(this).use{it.write(xml.toByteArray())}}.toByteArray()
        val events=mutableListOf<String>()
        IptvData.parseGuide(bytes.inputStream(),channelIds=setOf("a"),onChannels={entries->
            assertEquals(listOf(one),entries);events+="logos"
        },onProgramme={p->assertEquals(one.logo,p.channelLogo);events+=p.title})
        assertEquals(listOf("logos","First","Second"),events)
    }
    @Test fun lateChannelPublishedAtNextProgrammeAndMalformedCannotCommit(){
        val events=mutableListOf<String>()
        val xml="""<tv><channel id="a"><display-name>News</display-name><icon src="https://example.invalid/a.png"/></channel>
          <programme channel="a" start="20261226000000 +0000" stop="20261226010000 +0000"><title>First</title></programme>
          <channel id="b"><display-name>Sports</display-name><icon src="https://example.invalid/b.png"/></channel>
          <programme channel="b" start="20261226000000 +0000" stop="20261226010000 +0000"><title>Second</title></programme>"""
        val preview=GuideLogoPreview();val token=GuideLogoPreview.Token("p",1,"f")
        try {
            IptvData.parseGuide(xml.byteInputStream(),onChannels={entries->
                preview.publish(token,1,entries);events+="logos"+entries.size
            },onProgramme={events+=it.title})
            fail("malformed XML cannot finish")
        }catch(_:org.xml.sax.SAXException){preview.clear(token)}
        assertEquals(listOf("logos1","First","logos2","Second"),events)
        assertNull(preview.find("p",1,channel("a")))
    }
    @Test fun previewScopedByProfileEpochAndFeedCleanup(){
        val p=GuideLogoPreview();val a=GuideLogoPreview.Token("one",1,"old");val b=GuideLogoPreview.Token("two",2,"new")
        assertTrue(p.publish(a,1,listOf(one)))
        assertEquals(one.logo,p.find("one",1,channel("a")));assertTrue(p.revision("one",1)>0)
        assertNull(p.find("two",1,channel("a")));assertNull(p.find("one",2,channel("a")))
        assertTrue(p.publish(b,2,listOf(one)))
        assertFalse(p.publish(a,2,listOf(one)));assertFalse(p.clear(a))
        assertEquals(one.logo,p.find("two",2,channel("a")))
        assertTrue(p.clear(b));assertEquals(0L,p.revision("two",2));assertNull(p.find("two",2,channel("a")))
    }
    @Test fun previewMatchesExactIdAndRejectsAmbiguousNamesOrUnsafeIcons(){
        val p=GuideLogoPreview();val t=GuideLogoPreview.Token("p",1,"f")
        p.publish(t,1,listOf(one,GuideLogoChannel("b",listOf("News"),"https://example.invalid/b.png"),GuideLogoChannel("c",listOf("Unsafe"),"file:///secret")))
        assertEquals(one.logo,p.find("p",1,channel("a")))
        assertNull(p.find("p",1,channel()))
        assertNull(p.find("p",1,channel("c","Unsafe")))
    }
    @Test fun existingArtworkAndProgrammeTransactionRemainFirst(){
        val relative="src/main/java/ru/jeronimo701/evatv/"
        val root=java.io.File(relative).takeIf(java.io.File::isDirectory)?:java.io.File("app/$relative")
        val jobs=java.io.File(root,"GuideJobs.kt").readText()
        assertTrue(jobs.contains("return committed?:logoPreview.find"))
        assertTrue(jobs.contains("clearLogoPreview(ctx,previewToken)"))
        assertTrue(jobs.contains("programmePreview.clear(previewToken)"))
        assertTrue(jobs.contains("if(progressEpoch.get()!=epoch||options!=settings(ctx)||Thread.currentThread().isInterrupted)return"))
        val match=jobs.substringAfter("private fun replaceSource(").substringBefore("private fun checkedUri")
        assertTrue(match.contains("db.beginTransactionNonExclusive()")&&match.contains("if (!stillCurrent()) return false")&&match.contains("db.setTransactionSuccessful()"))
        val grid=java.io.File(root,"ChannelGrid.kt").readText()
        assertTrue(grid.contains("if (primary == null) secondary()"))
        assertTrue(grid.contains("if (image != null) finish(image) else secondary()"))
    }
    @Test fun actualPublishedDayLitePreviewPrecedesProgrammes(){
        val f=System.getenv("TELEVA_DAY_LITE")?.let{java.io.File(it)}?:return
        val start=System.nanoTime()
        var rows=0;var channelCount=0;var logoCount=0;var beforeRows=-1;var previewMillis=0.0
        f.inputStream().use{input->
            IptvData.parseGuide(input,onChannels={entries->
                if(beforeRows<0){beforeRows=rows;channelCount=entries.size;logoCount=entries.count{it.logo!=null};previewMillis=(System.nanoTime()-start)/1_000_000.0}
            },onProgramme={rows++})
        }
        assertEquals(0,beforeRows)
        assertTrue(channelCount>0);assertTrue(logoCount>0);assertTrue(rows>50_000)
        println("Actual day Lite staged channel metadata: channels=$channelCount, icons=$logoCount, beforeRows=$beforeRows, previewMs=$previewMillis, allProgrammes=$rows, totalMs="+(System.nanoTime()-start)/1_000_000.0)
    }
}
