package ru.jeronimo701.evatv

import kotlin.math.roundToInt

internal object PlaybackPanelEdge {
    /** Same slider palette for the standard controls and compact archive HUD.
     * Explicit 0 is fully transparent; explicit 100 retains the original 239/255
     * black surface alpha. No opacity is applied to the label or rail. */
    fun glassColors(percent:Int?,defaultTop:Int,defaultBottom:Int,defaultEdge:Int):Triple<Int,Int,Int>{
        if(percent==null)return Triple(defaultTop,defaultBottom,defaultEdge)
        val opacity=percent.coerceIn(0,100)
        val alpha=(239*opacity/100) shl 24
        val border=(64*opacity/100) shl 24
        return Triple(alpha or 0x0a0a0a,alpha or 0x0a0a0a,border or 0xB3B3A8)
    }
    fun outlined(supportsPreference:Boolean,preference:Boolean)=!supportsPreference||preference

    /** Four cached nested layers; source-over reproduces the selected centre opacity. */
    fun layerAlphas(alpha:Int):IntArray {
        var coverage=0.0
        return doubleArrayOf(.08,.27,.58,1.0).map{fraction->
            val target=alpha.coerceIn(0,255)*fraction/255
            val opacity=if(coverage>=1.0)0 else (((target-coverage)/(1.0-coverage))*255).roundToInt().coerceIn(0,255)
            coverage+=(1.0-coverage)*opacity/255
            opacity
        }.toIntArray()
    }
}