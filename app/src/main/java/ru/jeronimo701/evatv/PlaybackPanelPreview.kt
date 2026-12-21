package ru.jeronimo701.evatv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import kotlin.math.roundToInt

/** Renders the real panel over a local demo frame, with no stream, jobs or focusable preview controls. */
internal class PlaybackPanelPreview(context:Context):ViewGroup(context){
    private val accentPaint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val ridge=Path()
    private var panel:TvPlaybackPanel?=null
    private var style:TvPlaybackPanel.Style?=null
    private var tint:Int?=null
    private var logicalWidth=1
    private var logicalHeight=1
    private var scale=1f

    init {
        setWillNotDraw(false)
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        descendantFocusability=FOCUS_BLOCK_DESCENDANTS
        isFocusable=false
        isClickable=false
    }

    fun show(mode:TvPlaybackPanel.Style,accent:Int,shade:Int?,archive:Boolean,tuning:PlaybackPanelTuning){
        if(panel==null||style!=mode||tint!=accent){
            removeAllViews()
            panel=TvPlaybackPanel(context,onAction={},onSeek={},accent=accent,style=mode,panelOpacity=shade,tuning=tuning).apply{
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                this@PlaybackPanelPreview.addView(this)
            }
            style=mode
            tint=accent
        }
        panel?.setPanelOpacity(shade)
        panel?.setTuning(tuning)
        panel?.update(playing=true,archive=archive,seekable=archive,positionMs=if(archive)16*60_000L else 0,
            durationMs=if(archive)46*60_000L else 0,streamInfo=if(archive)"1080p" else "Прямой эфир · HD · 1080p",
            channelTitle=if(archive)"Горы с высоты" else "Демо-канал")
        contentDescription=if(archive)"Предпросмотр панели: архив и шкала перемотки" else "Предпросмотр панели: прямой эфир"
    }

    override fun onInterceptTouchEvent(event:android.view.MotionEvent)=true

    override fun onMeasure(widthSpec:Int,heightSpec:Int){
        val width=MeasureSpec.getSize(widthSpec).coerceAtLeast(1)
        val height=resolveSize((width*9f/16).roundToInt(),heightSpec).coerceAtLeast(1)
        logicalWidth=width.coerceAtLeast((640*resources.displayMetrics.density).roundToInt())
        scale=width.toFloat()/logicalWidth
        logicalHeight=(height/scale).roundToInt()
        panel?.measure(MeasureSpec.makeMeasureSpec(logicalWidth,MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(logicalHeight,MeasureSpec.AT_MOST))
        setMeasuredDimension(width,height)
    }

    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int){
        panel?.let{
            val top=(logicalHeight-it.measuredHeight).coerceAtLeast(0)
            it.layout(0,top,logicalWidth,logicalHeight)
        }
    }

    override fun dispatchDraw(canvas:Canvas){
        val restore=canvas.save()
        canvas.clipRect(0,0,width,height)
        canvas.scale(scale,scale)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(restore)
    }

    override fun onDraw(canvas:Canvas){
        super.onDraw(canvas)
        val w=width.toFloat()
        val h=height.toFloat()
        if(w<=0||h<=0)return
        accentPaint.shader=LinearGradient(0f,0f,w,h,intArrayOf(0xff1e3659.toInt(),0xff7097ac.toInt(),0xffd3c0a4.toInt()),
            null,Shader.TileMode.CLAMP)
        canvas.drawRect(0f,0f,w,h,accentPaint)
        accentPaint.shader=null
        fun mountains(color:Int,bottom:Float,points:FloatArray){
            ridge.reset()
            ridge.moveTo(0f,bottom*h)
            for(i in points.indices step 2)ridge.lineTo(points[i]*w,points[i+1]*h)
            ridge.lineTo(w,bottom*h)
            ridge.close()
            accentPaint.color=color
            canvas.drawPath(ridge,accentPaint)
        }
        mountains(0xff7d9eae.toInt(),1f,floatArrayOf(0f,.62f,.17f,.28f,.29f,.42f,.41f,.31f,.58f,.54f,.74f,.35f,1f,.57f))
        mountains(0xff495d73.toInt(),1f,floatArrayOf(0f,.78f,.18f,.54f,.36f,.66f,.53f,.49f,.71f,.67f,.92f,.45f,1f,.51f))
        mountains(0xff333f55.toInt(),1f,floatArrayOf(0f,.85f,.32f,.74f,.6f,.82f,.84f,.69f,1f,.76f))
        accentPaint.color=Color.WHITE
        accentPaint.textSize=(w*.032f).coerceIn(10f,26f)
        accentPaint.setShadowLayer(2f,0f,1f,Color.BLACK)
        canvas.drawText("ПРЕДПРОСМОТР",w*.035f,h*.11f,accentPaint)
        accentPaint.clearShadowLayer()
    }
}
