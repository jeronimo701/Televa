package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class GuideProgrammePreviewPreferenceTest {
    @Test fun defaultOnExplicitOffAndTypedBackup(){
        val key=GuideProgrammePreviewPreference.KEY
        assertEquals(true,GuideProgrammePreviewPreference.normalized(emptyMap())[key])
        assertEquals(false,GuideProgrammePreviewPreference.normalized(mapOf(key to false))[key])
        assertTrue(SettingsBackupWire.allowed(key,true));assertTrue(SettingsBackupWire.allowed(key,false))
        assertFalse(SettingsBackupWire.allowed(key,"false"))
        val buffer=ByteArrayOutputStream()
        DataOutputStream(buffer).use{SettingsBackupWire.putMap(it,mapOf(key to false),SettingsBackupWire::allowed)}
        val restored=DataInputStream(buffer.toByteArray().inputStream()).use{SettingsBackupWire.getMap(it,SettingsBackupWire::allowed)}
        assertEquals(false,GuideProgrammePreviewPreference.normalized(restored)[key])
    }
    @Test fun disabledDoesNotAllocateCollector(){
        assertNull(GuideProgrammePreviewPreference.collector(false,0))
        assertNotNull(GuideProgrammePreviewPreference.collector(true,0))
    }
    @Test fun previewOnAndOffProduceSameDigestAfter10k20kReplay(){
        val xml=ByteArrayOutputStream().apply{
            GZIPOutputStream(this).bufferedWriter().use{out->
                out.write("<tv><channel id=\"x\"><display-name>X</display-name></channel>")
                repeat(31_111){i->out.write("<programme channel=\"x\" start=\"20261227000000 +0000\" stop=\"20261227010000 +0000\"><title>Synthetic $i</title></programme>")}
                out.write("</tv>")
            }
        }.toByteArray()
        fun replay(enabled:Boolean,cuts:List<Int>):ByteArray{
            val digest=MessageDigest.getInstance("SHA-256")
            var prefix=0
            for(cut in cuts+Int.MAX_VALUE){
                val collector=GuideProgrammePreviewPreference.collector(enabled,0)
                var count=0
                try{IptvData.parseGuide(xml.inputStream(),setOf("x")){p->
                    count++;collector?.add(p)
                    if(count>prefix)digest.update(p.title.toByteArray())
                    if(count==cut)throw InterruptedIOException("synthetic interruption")
                }}catch(_:InterruptedIOException){assertEquals(cut,count)}
                prefix=count
            }
            assertEquals(31_111,prefix)
            return digest.digest()
        }
        val full=replay(false,emptyList())
        assertArrayEquals(full,replay(true,emptyList()))
        assertArrayEquals(full,replay(false,listOf(10_000,20_000)))
        assertArrayEquals(full,replay(true,listOf(10_000,20_000)))
    }
    @Test fun jobGateAndLogoPathRemainSeparate(){
        val root=java.io.File("app/src/main/java/ru/jeronimo701/evatv")
        val jobs=java.io.File(root,"GuideJobs.kt").readText()
        val ui=java.io.File(root,"MainActivity.kt").readText()
        assertTrue(jobs.contains("GuideProgrammePreviewPreference.collector(previewEnabled,now)"))
        assertTrue(jobs.contains("if(collector!=null){collector.add(p);publishProgrammes()}"))
        assertTrue(jobs.contains("onChannels=::preview")&&jobs.contains("logoPreview.publish"))
        assertTrue(ui.contains("changedKey!=\"programme_preview_signal\"||guideProgrammePreviewEnabled()"))
        assertTrue(ui.contains("if(previewEnabled)GuideJobs.previewProgrammes(mode,c)else emptyList()"))
        assertFalse(jobs.substringAfter("val identity=keyHash(").substringBefore("val stage=").contains("previewEnabled"))
    }
}
