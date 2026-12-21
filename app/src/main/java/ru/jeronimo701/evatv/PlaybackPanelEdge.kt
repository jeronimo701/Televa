package ru.jeronimo701.evatv

import kotlin.math.roundToInt

internal object PlaybackPanelEdge {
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