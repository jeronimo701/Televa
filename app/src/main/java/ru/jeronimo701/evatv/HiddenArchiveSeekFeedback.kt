package ru.jeronimo701.evatv

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Display-only programme-relative preview. Absolute delta is measured from the
 * key-down position, even if a valid adjacent programme is selected. */
internal object HiddenArchiveSeekFeedback {
    data class Snapshot(val start:Long,val position:Long,val length:Long)
    data class Display(val delta:Long,val position:Long,val length:Long,val crossed:Boolean) {
        val progress:Int get()=if(length<=0)0 else (position*1000.0/length).roundToInt().coerceIn(0,1000)
        val label:String get()=deltaLabel(delta)+"  ·  "+clock(position)
    }
    fun direction(direction:PlaybackDirection,scheme:Int):Int=when(PlaybackKeys.action(direction,scheme,true)){
        PlaybackArrow.SEEK_BACK -> -1
        PlaybackArrow.SEEK_FORWARD -> 1
        else -> 0
    }
    fun display(origin:Snapshot,start:Long,target:Long,length:Long):Display{
        val position=ArchiveTimelineRules.target(target,length)
        return Display(start+position-origin.start-origin.position,position,length,start!=origin.start)
    }
    private fun clock(ms:Long):String{
        val seconds=ms.coerceAtLeast(0L)/1000L
        return if(seconds>=3600L)String.format(Locale.ROOT,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
            else String.format(Locale.ROOT,"%02d:%02d",seconds/60,seconds%60)
    }
    private fun deltaLabel(ms:Long):String{
        val seconds=((abs(ms)+500L)/1000L)
        val sign=if(seconds==0L)"" else if(ms<0L)"−" else "+"
        return sign+if(seconds<60L) "$seconds с" else clock(seconds*1000L)
    }
}
