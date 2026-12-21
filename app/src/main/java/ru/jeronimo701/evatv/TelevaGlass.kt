package ru.jeronimo701.evatv

import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/** Cheap compositing: no capture of the video surface, blur, or refraction. */
internal fun tvGlass(density:Float,colors:TvColors,radius:Int,alpha:Int,focused:Boolean=false,pressed:Boolean=false):GradientDrawable {
    fun tinted(c:Int,opacity:Int)=Color.argb(opacity,Color.red(c),Color.green(c),Color.blue(c))
    fun blend(c:Int,d:Int,weight:Float)=Color.rgb(
        (Color.red(c)*(1-weight)+Color.red(d)*weight).toInt(),
        (Color.green(c)*(1-weight)+Color.green(d)*weight).toInt(),
        (Color.blue(c)*(1-weight)+Color.blue(d)*weight).toInt()
    )
    val base=blend(colors.surface,colors.accent,if(focused).20f else if(pressed).13f else .035f)
    return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(
        tinted(blend(base,Color.WHITE,if(focused).13f else .09f),alpha),
        tinted(base,alpha),
        tinted(blend(base,Color.BLACK,.18f),alpha)
    )).apply{
        cornerRadius=density*radius
        setStroke((density*(if(focused)2f else 1f)+.5f).toInt().coerceAtLeast(1),
            if(focused)colors.accent else 0x38ffffff)
    }
}
