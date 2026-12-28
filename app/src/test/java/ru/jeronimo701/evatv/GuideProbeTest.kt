package ru.jeronimo701.evatv

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class GuideProbeTest {
    companion object {
        private const val LIMIT = GuideProbe.BYTE_LIMIT
        private const val RANGE = "bytes=0-1048575"
    }

    private class Fixture(
        private val status:Int=200, private val length:Int=0,
        private val location:String?=null, private val failAfter:Int?=null,
        private val timeout:Boolean=true, private val mime:String?=null,
        private val body:ByteArray?=null, private val advertised:Int?=null,
        private val contentRange:String?=null,
    ):HttpURLConnection(URL("http://fixture.invalid/")) {
        var reads=0
        var closed=false
        var disconnected=false
        override fun disconnect(){disconnected=true}
        override fun usingProxy()=false
        override fun connect()=Unit
        override fun getResponseCode()=status
        override fun getHeaderField(name:String)=when(name.lowercase()){
            "location" -> location
            "content-type" -> mime
            "content-length" -> advertised?.toString()
            "content-range" -> contentRange
            else -> null
        }
        override fun getInputStream()=object:InputStream(){
            override fun read():Int {
                if(failAfter==reads) {
                    if(timeout)throw SocketTimeoutException()
                    else throw IOException("fixture connection reset")
                }
                if(reads>=(body?.size?:length))return -1
                return (body?.get(reads)?.toInt()?.and(255)?:when(reads){0->0x1f;1->0x8b;else->0}).also{reads++}
            }
        override fun close(){closed=true}
        }
    }

    @Test fun ignoredRangeStillStopsExactlyAtLimitAndDisconnects(){
        val reply=Fixture(length=LIMIT+500,advertised=LIMIT+500)
        val result=GuideProbe.check("https://fixture.invalid/guide"){reply}
        assertEquals(GuideProbe.Result(GuideProbe.State.BYTES,200,LIMIT),result)
        assertEquals("GET",reply.requestMethod)
        assertEquals(RANGE,reply.getRequestProperty("Range"))
        assertEquals("close",reply.getRequestProperty("Connection"))
        assertEquals("no-store",reply.getRequestProperty("Cache-Control"))
        assertFalse(reply.useCaches)
        assertEquals(LIMIT,reply.reads)
        assertTrue(reply.closed&&reply.disconnected)
    }

    @Test fun emptyHttpAndTimeoutAreDistinct(){
        assertEquals(GuideProbe.State.NO_BYTES,GuideProbe.check("https://fixture.invalid/guide"){Fixture()}.state)
        assertEquals(GuideProbe.State.TIMEOUT,GuideProbe.check("https://fixture.invalid/guide"){Fixture(failAfter=0)}.state)
        val error=Fixture(status=503)
        assertEquals(GuideProbe.Result(GuideProbe.State.HTTP_ERROR,503),
            GuideProbe.check("https://fixture.invalid/guide"){error})
        assertEquals(0,error.reads)
    }

    @Test fun timeoutAndBrokenTransferKeepPartialCountButShortEofDoesNotFail(){
        val short=GuideProbe.check("https://fixture.invalid/guide"){Fixture(length=198,advertised=198)}
        assertEquals(GuideProbe.Result(GuideProbe.State.BYTES,200,198,ended=true),short)
        val timeout=GuideProbe.check("https://fixture.invalid/guide"){Fixture(length=1024,failAfter=108)}
        assertEquals(GuideProbe.Result(GuideProbe.State.TIMEOUT,200,108),timeout)
        val broken=GuideProbe.check("https://fixture.invalid/guide"){Fixture(length=1024,failAfter=108,timeout=false)}
        assertEquals(GuideProbe.Result(GuideProbe.State.INCOMPLETE,200,108),broken)
        val truncated=GuideProbe.check("https://fixture.invalid/guide"){Fixture(length=198,advertised=300)}
        assertEquals(GuideProbe.Result(GuideProbe.State.INCOMPLETE,200,198),truncated)
        val shortRange=GuideProbe.check("https://fixture.invalid/guide"){
            Fixture(status=206,length=198,advertised=198,contentRange="bytes 0-197/5000")
        }
        assertEquals(GuideProbe.Result(GuideProbe.State.INCOMPLETE,206,198),shortRange)
    }

    @Test fun privateCrossHostRedirectIsNeverOpenedButDocumentedPublicOneIs(){
        val visited=mutableListOf<URI>()
        val rejected=GuideProbe.check("https://example.invalid/guide?token=fixture"){
            visited+=it
            Fixture(status=302,location="https://wrong.invalid/")
        }
        assertEquals(GuideProbe.State.REDIRECT_BLOCKED,rejected.state)
        assertEquals(1,visited.size)
        visited.clear()
        val allowed=GuideProbe.check(GuideHttpPolicy.LOGANET){
            visited+=it
            if(visited.size==1)Fixture(status=302,location=GuideHttpPolicy.IPTVX_DOWNLOAD)
            else Fixture(status=206,body=byteArrayOf(0x1f,0x8b.toByte()))
        }
        assertEquals(GuideProbe.Result(GuideProbe.State.BYTES,206,2,ended=true),allowed)
        assertEquals(listOf(GuideHttpPolicy.LOGANET,GuideHttpPolicy.IPTVX_DOWNLOAD),visited.map(URI::toString))
    }

    @Test fun followsPublicEpgOneRegionalRedirectButNotPrivateOrUnrelatedTargets(){
        val official = "http://epg.one/epg.xml.gz"
        val mirror = "http://ru.epg.one/epg.xml.gz"
        val visited = mutableListOf<String>()
        val result = GuideProbe.check(official) {
            visited += it.toString()
            if (visited.size == 1) Fixture(status=302,location=mirror)
            else Fixture(status=206,body=byteArrayOf(0x1f,0x8b.toByte()))
        }
        assertEquals(GuideProbe.State.BYTES,result.state)
        assertEquals(listOf(official, mirror),visited)
        assertEquals(URI(mirror),GuideHttpPolicy.redirect(URI("https://epg.one/epg.xml.gz"),mirror))
        assertEquals(null,GuideHttpPolicy.redirect(URI(official+"?token=fixture"),mirror))
        assertEquals(null,GuideHttpPolicy.redirect(URI(official),mirror+"?token=fixture"))
        assertEquals(null,GuideHttpPolicy.redirect(URI(official),"http://ru.epg.one:8000/epg.xml.gz"))
        assertEquals(null,GuideHttpPolicy.redirect(URI(official),"http://ru.epg.one/not-guide"))
        assertEquals(null,GuideHttpPolicy.redirect(URI(official),"http://ru.epg.one.example/epg.xml.gz"))
    }

    @Test fun returnsAfterOneMiBBeforeServerReleasesRemainderOfIgnoredRange(){
        val release=CountDownLatch(1)
        val range=AtomicReference<String>()
        val server=ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))
        val worker=Executors.newFixedThreadPool(2)
        worker.submit {
            server.accept().use { socket ->
                val input=socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                while (true) {
                    val line=input.readLine() ?: break
                    if(line.isEmpty())break
                    if(line.startsWith("Range:",true))range.set(line.substringAfter(':').trim())
                }
                val out=socket.getOutputStream()
                out.write(("HTTP/1.1 200 OK\r\nContent-Length: 2000000\r\n"+
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                out.write(ByteArray(8192).also{it[0]=0x1f;it[1]=0x8b.toByte()})
                val zeros=ByteArray(8192)
                repeat(LIMIT / zeros.size - 1){out.write(zeros)}
                out.flush()
                release.await(8,TimeUnit.SECONDS)
            }
        }
        try {
            val call=worker.submit<GuideProbe.Result>{
                GuideProbe.check("http://127.0.0.1:"+server.localPort+"/feed")
            }
            assertEquals(GuideProbe.Result(GuideProbe.State.BYTES,200,LIMIT),call.get(5,TimeUnit.SECONDS))
            assertEquals(1L,release.count)
            assertEquals(RANGE,range.get())
        } finally {
            release.countDown()
            server.close()
            worker.shutdownNow()
        }
    }

    @Test fun htmlAndJsonNotMistakenForGuideButXmlTvPrefaceIsRecognized(){
        val html=Fixture(mime="text/html; charset=utf-8",body="<html>Not a guide".toByteArray())
        assertEquals(GuideProbe.State.WRONG_FORMAT,GuideProbe.check("http://fixture.invalid/"){html}.state)
        assertEquals(0,html.reads)
        assertEquals(GuideProbe.State.WRONG_FORMAT,GuideProbe.check("http://fixture.invalid/"){
            Fixture(body="{}".toByteArray())
        }.state)
        assertEquals(GuideProbe.State.BYTES,GuideProbe.check("http://fixture.invalid/"){
            Fixture(body="<?xml version='1.0'?><tv>".toByteArray())
        }.state)
    }
    @Test fun ownGitHubRedirectTraversesExactReleaseAndHttpsAssetWithoutCredentials(){
        val own=TelevaEpgPlan.url(20)!!
        val release="https://github.com/jeronimo701/Televa-EPG/releases/download/current/day-rect-lite.xml.gz"
        val asset="https://release-assets.githubusercontent.com/github-production-release-asset/123/uuid?sig=fixture"
        val visited=mutableListOf<String>()
        val replies=mutableListOf<Fixture>()
        val result=GuideProbe.check(own){ uri->
            visited+=uri.toString()
            val fixture=when(visited.size){1->Fixture(status=302,location=release);2->Fixture(status=302,location=asset);else->Fixture(body=byteArrayOf(0x1f,0x8b.toByte()))}
            replies+=fixture;fixture
        }
        assertEquals(GuideProbe.State.BYTES,result.state)
        assertEquals(listOf(own,release,asset),visited)
        assertTrue(replies.all{it.disconnected})
        assertTrue(replies.all{it.getRequestProperty("Authorization")==null&&it.getRequestProperty("Cookie")==null})
        val blocked=GuideProbe.check(own){Fixture(status=302,location=asset.replace("https:","http:"))}
        assertEquals(GuideProbe.State.REDIRECT_BLOCKED,blocked.state)
    }
}