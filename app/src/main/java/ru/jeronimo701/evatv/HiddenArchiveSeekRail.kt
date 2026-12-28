package ru.jeronimo701.evatv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** Display-only slim track; custom layers avoid OEM tinting the neutral remainder. */
internal class HiddenArchiveSeekRail(context:Context,private val accent:Int):View(context){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    var progress:Int=0
        set(value){
            val next=value.coerceIn(0,1000)
            if(field!=next){field=next;invalidate()}
        }
    init{
        isFocusable=false;isClickable=false;importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    override fun onDraw(canvas:Canvas){
        val w=width.toFloat();val h=height.toFloat()
        if(w<=0f||h<=0f)return
        val r=h/2f
        paint.color=0x53D5D6CC
        canvas.drawRoundRect(0f,0f,w,h,r,r,paint)
        val played=w*progress/1000f
        if(played>0f){
            paint.color=accent
            canvas.drawRoundRect(0f,0f,played,h,minOf(r,played/2f),r,paint)
        }
    }
}