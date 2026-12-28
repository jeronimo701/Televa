package ru.jeronimo701.evatv

import java.io.*
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class GuideImportFormatTest {
    private val xml="""<?xml version="1.0"?><tv><channel id="c"><display-name>Channel</display-name></channel><programme channel="c" start="20261226120000 +0000" stop="20261226130000 +0000"><title>Episode</title></programme></tv>""".toByteArray()
    private fun detect(raw:ByteArray)=BufferedInputStream(ByteArrayInputStream(raw)).use{
        val kind=GuideImportFormat.detect(it)
        // Detector must not consume or close the actual selected stream.
        assertArrayEquals(raw,it.readBytes())
        kind
    }
    private fun gzip(raw:ByteArray)=ByteArrayOutputStream().also{out->GZIPOutputStream(out).use{it.write(raw)}}.toByteArray()
    private fun envelope(kind:TransferEnvelope.Kind,pass:CharArray?=null):ByteArray{
        val out=ByteArrayOutputStream()
        TransferEnvelope.writer(out,kind,pass).use{it.write(byteArrayOf(1,2,3))}
        return out.toByteArray()
    }
    @Test fun plainAndEncryptedSnapshotsNeedPasswordOnlyWhenProtected(){
        val plain=detect(envelope(TransferEnvelope.Kind.GUIDE))
        val encrypted=detect(envelope(TransferEnvelope.Kind.GUIDE,"test".toCharArray()))
        assertEquals(GuideImportFormat.Kind.SNAPSHOT,plain)
        assertEquals(GuideImportFormat.Kind.ENCRYPTED_SNAPSHOT,encrypted)
        assertFalse(plain.xml);assertFalse(plain.needsPassword)
        assertFalse(encrypted.xml);assertTrue(encrypted.needsPassword)
    }
    @Test fun actualXmlAndGzipNoFilenameNeededThenParseSameStream(){
        for((raw,expected) in listOf(xml to GuideImportFormat.Kind.XMLTV,gzip(xml) to GuideImportFormat.Kind.XMLTV_GZIP)){
            BufferedInputStream(ByteArrayInputStream(raw)).use{stream->
                val kind=GuideImportFormat.detect(stream)
                assertEquals(expected,kind);assertTrue(kind.xml);assertFalse(kind.needsPassword)
                val p=IptvData.parseGuide(stream,setOf("c"))
                assertEquals(listOf("Episode"),p.map{it.title})
            }
        }
    }
    @Test fun prologueBomCommentsOrdinaryDoctypeAndUtf16(){
        val prefix="""<?xml version="1.0"?>
<!-- generated locally -->
<!DOCTYPE tv SYSTEM "xmltv.dtd">
<tv>"""
        assertEquals(GuideImportFormat.Kind.XMLTV,detect(prefix.toByteArray()))
        assertEquals(GuideImportFormat.Kind.XMLTV,detect(byteArrayOf(0xef.toByte(),0xbb.toByte(),0xbf.toByte())+xml))
        val utf16=("<?xml version=\"1.0\" encoding=\"UTF-16\"?><tv/>").toByteArray(Charsets.UTF_16)
        assertEquals(GuideImportFormat.Kind.XMLTV,detect(utf16))
        assertEquals(GuideImportFormat.Kind.XMLTV_GZIP,detect(gzip(utf16)))
    }
    @Test fun rejectSettingsBackupUnknownRootNonXmlGzipAndBadHeaders(){
        val forbidden=listOf(
            envelope(TransferEnvelope.Kind.SETTINGS,"test".toCharArray()),
            byteArrayOf(), "not a guide".toByteArray(),"<html><tv/></html>".toByteArray(),
            "<tvother/>".toByteArray(),gzip("not XMLTV".toByteArray()),
            byteArrayOf(0x1f,0x8b.toByte(),0x08),"TELEVA-XFER-1".toByteArray(),
            "<!DOCTYPE tv [<!ENTITY x SYSTEM 'file:///invalid'>]><tv/>".toByteArray(),
            byteArrayOf(0x50,0x4b,0x03,0x04)
        )
        forbidden.forEach{raw->assertThrows(Exception::class.java){detect(raw)}}
    }
    @Test fun validHeaderIsNotAnIntegrityProofFullReaderRejectsTampering(){
        val raw=envelope(TransferEnvelope.Kind.GUIDE)
        val changed=raw.copyOf().also{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()}
        assertEquals(GuideImportFormat.Kind.SNAPSHOT,detect(changed))
        assertThrows(Exception::class.java){
            TransferEnvelope.reader(ByteArrayInputStream(changed),TransferEnvelope.Kind.GUIDE,null).use{it.readBytes()}
        }
    }
    @Test fun boundedProbeDoesNotInflateLongUntrustedInput(){
        val longBeforeRoot=("<!--"+"x".repeat(50_000)+"--><tv/>").toByteArray()
        assertThrows(Exception::class.java){detect(longBeforeRoot)}
        assertThrows(Exception::class.java){detect(gzip(longBeforeRoot))}
    }
}
