package ru.jeronimo701.evatv

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class LocalTransferFallbackTest {
    private fun pack(kind:TransferEnvelope.Kind,password:CharArray?):ByteArray=ByteArrayOutputStream().apply{
        TransferEnvelope.writer(this,kind,password).use{it.write(byteArrayOf(1,2,3))}
    }.toByteArray()
    @Test fun generatedOwnNamesAndMediaUrisAreStrict(){
        val settings=LocalTransferPolicy.basename(402,"20261227-030000","1122aabb")
        val guide=LocalTransferPolicy.basename(404,"20261227-030000","1122aabb")
        assertTrue(LocalTransferPolicy.validName(settings,403))
        assertTrue(LocalTransferPolicy.validName(guide,405))
        assertFalse(LocalTransferPolicy.validName(settings,405))
        assertFalse(LocalTransferPolicy.validName("../"+settings,403))
        assertFalse(LocalTransferPolicy.validName(settings+"/file",403))
        assertTrue(LocalTransferPolicy.validMediaUri("content://media/external/downloads/123"))
        assertTrue(LocalTransferPolicy.validMediaUri("content://media/external_primary/downloads/45"))
        for(uri in listOf("file:///sdcard/Download/a","content://evil/downloads/123","content://media/external/images/2",
                "content://media/external/downloads/123?x=1","content://media/external/downloads/0","content://media/external/downloads/../5"))
            assertFalse(LocalTransferPolicy.validMediaUri(uri))
    }
    @Test fun externalRoutingByActualEnvelopeOrXmlAndRejectUnknown(){
        val password="synthetic-password".toCharArray()
        val settings=pack(TransferEnvelope.Kind.SETTINGS,password)
        val epg=pack(TransferEnvelope.Kind.GUIDE,password)
        val plain=pack(TransferEnvelope.Kind.GUIDE,null)
        fun classify(bytes:ByteArray)=IncomingTransferKind.detect(bytes.inputStream().buffered())
        assertEquals(403,classify(settings))
        assertEquals(405,classify(epg));assertEquals(405,classify(plain))
        val xml="<tv><channel id=\"a\"><display-name>A</display-name></channel></tv>".toByteArray()
        assertEquals(405,classify(xml))
        val gz=ByteArrayOutputStream().apply{GZIPOutputStream(this).use{it.write(xml)}}.toByteArray()
        assertEquals(405,classify(gz))
        assertThrows(Exception::class.java){classify("not-a-backup".toByteArray())}
        assertThrows(Exception::class.java){classify(settings.copyOf(17))}
        val unprotected=settings.clone().also{it["TELEVA-XFER-1".length+1]=0}
        assertThrows(Exception::class.java){classify(unprotected)}
    }
    @Test fun fallbackUsesPendingUniqueFilesAndOnlyOwnedRegistry(){
        val root=File("src/main/java/ru/jeronimo701/evatv").takeIf(File::isDirectory)?:File("app/src/main/java/ru/jeronimo701/evatv")
        val store=File(root,"LocalTransferStore.kt").readText()
        assertTrue(store.contains("put(MediaStore.Downloads.IS_PENDING,1)"))
        assertTrue(store.contains("put(MediaStore.Downloads.IS_PENDING,0)"))
        assertTrue(store.contains("if(!success)runCatching{resolver.delete(uri,null,null)}"))
        assertTrue(store.contains("registered(ctx).contains(row)&&validRow"))
        assertTrue(store.contains("file.canonicalFile.parentFile==root"))
        assertFalse(store.contains("MANAGE_EXTERNAL_STORAGE"))
    }
    @Test fun entryPointsKeepSafAndRequireContentConfirmationAndExistingHandlers(){
        val root=File("src/main/java/ru/jeronimo701/evatv").takeIf(File::isDirectory)?:File("app/src/main/java/ru/jeronimo701/evatv")
        val main=File(root,"MainActivity.kt").readText()
        assertTrue(main.contains("Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT"))
        assertTrue(main.contains("Intent.ACTION_GET_CONTENT"))
        assertTrue(main.contains("LocalTransferStore.save(applicationContext,code,write)"))
        assertTrue(main.contains("LocalTransferStore.open(applicationContext,saved,code)"))
        val bridge=File(root,"TransferImportActivity.kt").readText()
        assertTrue(bridge.contains("candidate?.scheme==\"content\""))
        assertTrue(bridge.contains("Intent.FLAG_GRANT_READ_URI_PERMISSION"))
        assertTrue(bridge.contains("clip.itemCount==1"))
        val incoming=main.substringAfter("private fun offerIncomingTransfer").substringBefore("private fun transferPassword")
        assertTrue(incoming.contains("setPositiveButton(\"Проверить\")"))
        assertTrue(incoming.contains("IncomingTransferKind.detect"))
        assertTrue(main.contains("SettingsTransfer.prepare(context,it,password)"))
        assertTrue(main.contains("SettingsTransfer.commit(context,it)"))
        assertTrue(main.contains("GuideImportFormat.detect(stream)==kind"))
    }
}
