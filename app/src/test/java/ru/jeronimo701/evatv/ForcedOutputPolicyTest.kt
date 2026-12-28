package ru.jeronimo701.evatv

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ForcedOutputPolicyTest {
    @Test fun autoAlwaysOriginalAndForcedOnlyWhenUsable(){
        for(hardware in listOf(false,true))for(attached in listOf(false,true))for(command in listOf(false,true))
            assertEquals(ForcedOutput.ORIGINAL,ForcedOutputPolicy.choose(ChannelAspectMode.AUTO,true,attached,hardware,command,false))
        for(mode in listOf(ChannelAspectMode.WIDE,ChannelAspectMode.STANDARD)){
            assertEquals(ForcedOutput.ORIGINAL,ForcedOutputPolicy.choose(mode,false,true,true,true,false))
            assertEquals(ForcedOutput.WAIT,ForcedOutputPolicy.choose(mode,true,false,true,true,false))
            assertEquals(ForcedOutput.TEXTURE,ForcedOutputPolicy.choose(mode,true,true,true,true,false))
            assertEquals(ForcedOutput.FALLBACK,ForcedOutputPolicy.choose(mode,true,true,false,true,false))
            assertEquals(ForcedOutput.FALLBACK,ForcedOutputPolicy.choose(mode,true,true,true,false,false))
            assertEquals(ForcedOutput.FALLBACK,ForcedOutputPolicy.choose(mode,true,true,true,true,true))
        }
    }
    @Test fun actualSurfaceRoutingPreservesOriginalAndNoMediaReload(){
        val root=File("app/src/main/java/ru/jeronimo701/evatv").takeIf{it.isDirectory}?:File("src/main/java/ru/jeronimo701/evatv")
        val view=File(root,"TelevaAspectPlayerView.kt").readText().replace("\r\n","\n")
        assertTrue(view.contains("override fun setPlayer(player:Player?)"))
        assertTrue(view.contains("owner?.clearVideoTextureView(texture)"))
        assertTrue(view.contains("owner.setVideoSurfaceView(original)"))
        assertTrue(view.contains("p.setVideoTextureView(texture)"))
        assertTrue(view.contains("existing!=null&&textureOwner===p"))
        assertTrue(view.contains("frame.addView(texture,1,FrameLayout.LayoutParams(-1,-1))"))
        assertTrue(view.contains("setTransform(Matrix())"))
        assertTrue(view.contains("!texture.isAvailable"))
        assertFalse(view.contains("setMediaItem("));assertFalse(view.contains(".prepare("))
        assertFalse(view.contains("setMediaCodecSelector"))
        assertTrue(view.contains("onContentAspectRatioChanged"))
        assertTrue(view.contains("onAttachedToWindow"))
        val main=File(root,"MainActivity.kt").readText()
        assertTrue(main.contains("video.outputDiagnostics(playerFullscreen)"))
        assertTrue(main.contains("onVideoDecoderInitialized"))
        assertTrue(main.contains("fallbackAfterDecoderError(ex)"))
    }
    @Test fun lateAspectChangesDoNotChangeOutputChoice(){
        for(mode in listOf(ChannelAspectMode.WIDE,ChannelAspectMode.STANDARD)){
            // Forced texture stays attached across reported DAR changes; selected frame never follows late SAR.
            for(aspect in listOf(0f,16f/9f,4f/3f,1.25f,16f/9f)){
                assertEquals(ForcedOutput.TEXTURE,ForcedOutputPolicy.choose(mode,true,true,true,true,false))
                assertEquals(mode.ratio!!,mode.effective(aspect),0.0001f)
            }
            assertEquals(ForcedOutput.WAIT,ForcedOutputPolicy.choose(mode,true,false,true,true,false))
            assertEquals(ForcedOutput.TEXTURE,ForcedOutputPolicy.choose(mode,true,true,true,true,false))
        }
    }
}
