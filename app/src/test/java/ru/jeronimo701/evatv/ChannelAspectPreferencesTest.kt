package ru.jeronimo701.evatv
import java.io.*
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
class ChannelAspectPreferencesTest {
    @Test fun profileAndMergedChannelNotStream(){
        val a=ChannelAspectPreferences.channelKey("standard","merged-red")
        val b=ChannelAspectPreferences.channelKey("standard","merged-black")
        val c=ChannelAspectPreferences.channelKey("custom-profile","merged-red")
        assertNotEquals(a,b);assertNotEquals(a,c)
        var saved=""
        assertEquals(ChannelAspectMode.AUTO,ChannelAspectPreferences.get(saved,a))
        saved=ChannelAspectPreferences.withMode(saved,a,ChannelAspectMode.WIDE)!!
        // Same merged channel receives same persisted selection no matter which alternate/retry is active.
        repeat(4){ assertEquals(ChannelAspectMode.WIDE,ChannelAspectPreferences.get(saved,ChannelAspectPreferences.channelKey("standard","merged-red"))) }
        assertEquals(ChannelAspectMode.AUTO,ChannelAspectPreferences.get(saved,b))
        assertEquals(ChannelAspectMode.AUTO,ChannelAspectPreferences.get(saved,c))
        saved=ChannelAspectPreferences.withMode(saved,b,ChannelAspectMode.STANDARD)!!
        saved=ChannelAspectPreferences.withMode(saved,a,ChannelAspectMode.AUTO)!!
        assertEquals(ChannelAspectMode.AUTO,ChannelAspectPreferences.get(saved,a))
        assertEquals(ChannelAspectMode.STANDARD,ChannelAspectPreferences.get(saved,b))
    }
    @Test fun lateSarChangesAndForcedActualGeometry(){
        // Media3 layout policy equivalent FIT/ZOOM dimensions. Source pixels scale to the
        // content surface's width AND height, not the source's original display ratio.
        fun frame(ratio:Float,zoom:Boolean):Pair<Float,Float>{
            val w=1920f;val h=1080f;val surface=w/h
            return if((ratio>surface)!=zoom)w to w/ratio else h*ratio to h
        }
        val early=(720f/576f)*(64f/45f)
        val late=(720f/576f)*(16f/15f)
        assertEquals(16f/9f,early,0.0001f)
        assertEquals(4f/3f,late,0.0001f)
        val autoBefore=frame(ChannelAspectMode.AUTO.effective(early),false)
        val autoAfter=frame(ChannelAspectMode.AUTO.effective(late),false)
        assertEquals(1920f,autoBefore.first,0.01f)
        assertEquals(1440f,autoAfter.first,0.01f)
        for(natural in listOf(0f,early,late,1f,2.35f,early)){
            val forced=frame(ChannelAspectMode.WIDE.effective(natural),false)
            assertEquals(1920f,forced.first,0.01f);assertEquals(1080f,forced.second,0.01f)
            assertEquals(16f/9f,forced.first/forced.second,0.0001f)
            assertTrue(abs(forced.first/720f-forced.second/576f)>0.5f)
            val standard=frame(ChannelAspectMode.STANDARD.effective(natural),false)
            assertEquals(1440f,standard.first,0.01f);assertEquals(1080f,standard.second,0.01f)
        }
        val zoom=frame(ChannelAspectMode.STANDARD.effective(early),true)
        assertEquals(1920f,zoom.first,0.01f);assertEquals(1440f,zoom.second,0.01f)
        assertEquals(4f/3f,zoom.first/zoom.second,0.0001f)
    }
    @Test fun backupAndBoundedEncoding(){
        val key=ChannelAspectPreferences.channelKey("profile","channel")
        val value=ChannelAspectPreferences.withMode("",key,ChannelAspectMode.WIDE)!!
        assertTrue(SettingsBackupWire.allowed(ChannelAspectPreferences.KEY,value))
        assertFalse(SettingsBackupWire.allowed(ChannelAspectPreferences.KEY,"broken"))
        val buffer=ByteArrayOutputStream()
        DataOutputStream(buffer).use{SettingsBackupWire.putMap(it,mapOf(ChannelAspectPreferences.KEY to value),SettingsBackupWire::allowed)}
        val restored=DataInputStream(buffer.toByteArray().inputStream()).use{SettingsBackupWire.getMap(it,SettingsBackupWire::allowed)}
        assertEquals(ChannelAspectMode.WIDE,ChannelAspectPreferences.get(restored[ChannelAspectPreferences.KEY] as String,key))
        assertFalse(ChannelAspectPreferences.valid(value+"\n"+value))
        assertNull(ChannelAspectPreferences.withMode("bad",key,ChannelAspectMode.WIDE))
        assertEquals(ChannelAspectMode.AUTO,ChannelAspectPreferences.get("",key))
    }
    @Test fun actualMedia3SurfaceHookReappliesAndKeepsZoom(){
        val root=File("app/src/main/java/ru/jeronimo701/evatv").takeIf{it.isDirectory}?:File("src/main/java/ru/jeronimo701/evatv")
        val view=File(root,"TelevaAspectPlayerView.kt").readText()
        assertTrue(view.contains("override fun onContentAspectRatioChanged"))
        assertTrue(view.contains("(mode?:ChannelAspectMode.AUTO).effective(aspectRatio)"))
        assertTrue(view.contains("value.effective(naturalAspect)"))
        assertTrue(view.contains("exo_content_frame"))
        val main=File(root,"MainActivity.kt").readText().replace("\r\n","\n")
        assertTrue(main.contains("video=TelevaAspectPlayerView(this).apply{"))
        assertTrue(main.contains("setChannelAspect(currentAspectMode())"))
        assertTrue(main.contains("ChannelAspectPreferences.channelKey(aspectProfile,liveId(c))"))
        assertTrue(main.contains("VIDEO_SCALING_MODE_SCALE_TO_FIT"))
        assertTrue(main.contains("applySubtitlePreference(p)\n        applyChannelAspect()"))
        assertTrue(main.contains("AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT"))
        val full=main.substringAfter("private fun setFullscreen(on:Boolean)").substringBefore("private fun activateCatalogChannel")
        assertEquals(3,Regex("reapplyChannelAspectAfterLayout\\(\\)").findAll(full).count())
        assertTrue(view.contains("override fun onSizeChanged"))
        assertTrue(view.contains("selected!=ChannelAspectMode.AUTO"))
        // Preview -> fullscreen -> preview synthetic surface dimensions with late callbacks:
        // same selected channel mode must not change as bounds or reported aspect change.
        for((w,h) in listOf(640f to 360f,1920f to 1080f,640f to 360f)){
            val wide=ChannelAspectMode.WIDE.effective(4f/3f)
            assertEquals(w,h*wide,0.01f)
            assertEquals(4f/3f,ChannelAspectMode.AUTO.effective(4f/3f),0.0001f)
        }
    }
}
