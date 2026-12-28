package ru.jeronimo701.evatv

import android.content.Context
import android.graphics.Matrix
import android.os.Build
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.util.Locale

/** Keep the original SurfaceView for Auto; compose forced video into a TextureView.
 * No media reconnect, stream change, crop or decoder selection is requested by this view.
 */
internal class TelevaAspectPlayerView(context:Context):PlayerView(context){
    private var mode:ChannelAspectMode?=null
    private var naturalAspect=0f
    private var outputTexture:TextureView?=null
    private var textureOwner:Player?=null
    private var failedForPlayer:Player?=null
    private var outputNote:String?=null
    private var aspectCallbacks=0
    private var layouts=0
    private fun frame()=findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
    override fun onContentAspectRatioChanged(contentFrame:AspectRatioFrameLayout?,aspectRatio:Float){
        naturalAspect=aspectRatio
        aspectCallbacks++
        super.onContentAspectRatioChanged(contentFrame,(mode?:ChannelAspectMode.AUTO).effective(aspectRatio))
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){
        super.onSizeChanged(w,h,oldw,oldh)
        layouts++
        val selected=mode
        if(selected!=null&&selected!=ChannelAspectMode.AUTO){
            super.onContentAspectRatioChanged(frame(),selected.effective(naturalAspect))
            // Never add/remove children in onMeasure/onLayout.
            post{if(isAttachedToWindow)syncForcedOutput()}
        }
    }
    override fun onAttachedToWindow(){
        super.onAttachedToWindow()
        post{if(isAttachedToWindow)syncForcedOutput()}
    }
    override fun setPlayer(player:Player?){
        val previous=getPlayer()
        if(previous===player){super.setPlayer(player);syncForcedOutput();return}
        clearForcedOutput(restore=false)
        failedForPlayer=null;outputNote=null
        super.setPlayer(player)
        syncForcedOutput()
    }
    fun setChannelAspect(value:ChannelAspectMode){
        if(mode!=value){failedForPlayer=null;outputNote=null}
        mode=value
        super.onContentAspectRatioChanged(frame(),value.effective(naturalAspect))
        if(isInLayout)post{syncForcedOutput()}else syncForcedOutput()
    }
    private fun clearForcedOutput(restore:Boolean){
        val texture=outputTexture
        val owner=textureOwner
        val original=videoSurfaceView as? SurfaceView
        outputTexture=null;textureOwner=null
        if(texture!=null){
            runCatching{owner?.clearVideoTextureView(texture)}
            (texture.parent as? ViewGroup)?.removeView(texture)
        }
        original?.visibility=visibility
        if(restore&&owner!=null&&owner===getPlayer()&&original!=null&&owner.isCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE))
            runCatching{owner.setVideoSurfaceView(original)}
    }
    private fun fallback(owner:Player,reason:String){
        failedForPlayer=owner
        outputNote=reason
        clearForcedOutput(restore=true)
    }
    fun fallbackAfterDecoderError(owner:Player){
        if(owner===textureOwner&&outputTexture!=null)fallback(owner,"ошибка декодера")
    }
    private fun syncForcedOutput(){
        val p=getPlayer()
        val selected=mode?:ChannelAspectMode.AUTO
        val decision=ForcedOutputPolicy.choose(selected,p!=null,isAttachedToWindow,isHardwareAccelerated,
            p?.isCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)==true,p!=null&&failedForPlayer===p)
        when(decision){
            ForcedOutput.ORIGINAL -> {
                if(outputTexture!=null)clearForcedOutput(restore=true)
                if(selected==ChannelAspectMode.AUTO)outputNote=null
                return
            }
            ForcedOutput.WAIT -> return
            ForcedOutput.FALLBACK -> {
                if(outputNote==null)outputNote=if(!isHardwareAccelerated)"нет GPU-композиции" else "вывод недоступен"
                if(outputTexture!=null)clearForcedOutput(restore=true)
                return
            }
            ForcedOutput.TEXTURE -> Unit
        }
        if(p==null)return
        val existing=outputTexture
        if(existing!=null&&textureOwner===p){
            existing.setTransform(Matrix())
            (videoSurfaceView as? SurfaceView)?.visibility=View.INVISIBLE
            return
        }
        if(existing!=null)clearForcedOutput(restore=false)
        val frame=frame()
        val original=videoSurfaceView as? SurfaceView
        if(frame==null||original==null){failedForPlayer=p;outputNote="нет исходной поверхности";return}
        val texture=TextureView(context).apply{
            isOpaque=true
            isFocusable=false;isClickable=false
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // Identity maps the decoded texture to all target surface pixels.
            // The frame ratio determines width/height; never preserve a second source DAR here.
            setTransform(Matrix())
        }
        // Video beneath shutter, artwork, subtitles and overlays. Original surface stays
        // in its normal PlayerView slot for automatic mode and safe fallback.
        frame.addView(texture,1,FrameLayout.LayoutParams(-1,-1))
        outputTexture=texture;textureOwner=p
        try{
            p.setVideoTextureView(texture)
            original.visibility=View.INVISIBLE
            outputNote=null
        }catch(e:RuntimeException){
            fallback(p,"TextureView недоступен")
            return
        }
        // The actual texture is created asynchronously. Reparenting is allowed; no repeated
        // switch while owner is unchanged, and no fallback triggered merely by detachment.
        texture.postDelayed({
            if(texture===outputTexture&&p===getPlayer()&&isAttachedToWindow&&!texture.isAvailable)
                fallback(p,"TextureView не создался")
        },5000L)
    }
    fun outputDiagnostics(fullscreen:Boolean):List<String>{
        val view=outputTexture?:videoSurfaceView
        val frame=frame()
        val p=getPlayer()
        val sz=p?.videoSize
        val dar=if(sz!=null&&sz.height>0)sz.width.toFloat()/sz.height*sz.pixelWidthHeightRatio else 0f
        fun ratio(x:Float)=if(x.isFinite()&&x>0)String.format(Locale.ROOT,"%.3f",x)else "—"
        fun bounds(v:View?)=if(v==null)"—" else "${v.width}×${v.height}"
        val buffer=(view as? SurfaceView)?.holder?.surfaceFrame?.let{"${it.width()}×${it.height()}"}?:"—"
        val playerBuffer=p?.surfaceSize?.let{"${it.width}×${it.height}"}?:"—"
        val selected=mode?:ChannelAspectMode.AUTO
        val kind=if(outputTexture!=null)"TextureView" else "SurfaceView"+(outputNote?.let{" ($it)"}?:"")
        return listOf(
            "Вывод: $kind · ${selected.label} · ${if(fullscreen)"полный экран" else "предпросмотр"}",
            "Экран ${bounds(rootView)} · плеер ${bounds(this)} · кадр ${bounds(frame)}",
            "Поверхность ${bounds(view)} · буфер $buffer · Media3 $playerBuffer",
            "SAR ${ratio(sz?.pixelWidthHeightRatio?:0f)} · DAR ${ratio(dar)} · цель ${ratio(selected.effective(naturalAspect))} · callbacks $aspectCallbacks/$layouts"
        )
    }
}
