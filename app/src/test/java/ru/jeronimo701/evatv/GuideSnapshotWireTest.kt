package ru.jeronimo701.evatv
import java.io.*
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test
class GuideSnapshotWireTest {
    @Test fun portableSnapshotSanitizesProviderDataAndPreservesSchedule(){
        val p=TvProgramme("channel",1000,2000,"Title",listOf("Name"),"private-catchup-id","Description","https://secret.test/?token=abc")
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use{GuideSnapshotWire.header(it,1234,1);GuideSnapshotWire.write(it,p)}
        assertFalse(bytes.toString(Charsets.ISO_8859_1.name()).contains("private-catchup-id"))
        assertFalse(bytes.toString(Charsets.ISO_8859_1.name()).contains("secret.test"))
        val read=DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use{
            assertEquals(GuideSnapshotWire.Info(1234,1),GuideSnapshotWire.readHeader(it));val result=GuideSnapshotWire.read(it);assertEquals(-1,it.read());result
        }
        assertEquals(p.copy(catchupId=null,channelLogo=null),read)
    }
    @Test fun invalidCountAndImpossibleIntervalRejected(){
        assertThrows(Exception::class.java){GuideSnapshotWire.header(DataOutputStream(ByteArrayOutputStream()),1,650001)}
        assertThrows(Exception::class.java){GuideSnapshotWire.write(DataOutputStream(ByteArrayOutputStream()),TvProgramme("c",2000,1000,"Title"))}
    }
    @Test fun plainAndGzipLocalXmltvMatchSelectedChannel(){
        val xml="""<?xml version="1.0"?><tv><channel id="a"><display-name>A</display-name></channel><channel id="b"><display-name>B</display-name></channel><programme channel="a" start="20261226120000 +0000" stop="20261226130000 +0000"><title>One</title></programme><programme channel="b" start="20261226120000 +0000" stop="20261226130000 +0000"><title>Two</title></programme></tv>""".toByteArray()
        val gz=ByteArrayOutputStream();GZIPOutputStream(gz).use{it.write(xml)}
        for(raw in listOf(xml,gz.toByteArray())){
            val matched=IptvData.parseGuide(ByteArrayInputStream(raw),setOf("a"))
            assertEquals(listOf("One"),matched.map{it.title})
        }
    }
}
