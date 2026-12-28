package ru.jeronimo701.evatv

import kotlin.math.abs
import kotlin.math.roundToInt

internal object AfrPreference { const val KEY="auto_frame_rate";const val DEFAULT=false }
internal data class AfrMode(val id:Int,val width:Int,val height:Int,val hz:Double)
internal object AfrPolicy {
    val rates=listOf(24000.0/1001,24.0,25.0,30000.0/1001,30.0,50.0,60000.0/1001,60.0)
    fun canonical(fps:Double):Double? {
        if(!fps.isFinite()||fps<=0)return null
        val nearest=rates.minByOrNull{abs(it-fps)}?:return null
        return nearest.takeIf{abs(it-fps)<=maxOf(.012,nearest*.0004)}
    }
    fun multiple(hz:Double,fps:Double):Int? {
        if(!hz.isFinite()||hz<=0||fps !in rates)return null
        val n=(hz/fps).roundToInt();if(n !in 1..5)return null
        return n.takeIf{abs(hz-fps*n)<=maxOf(.020,hz*.00035)}
    }
    fun choose(fps:Double,current:AfrMode,modes:List<AfrMode>):AfrMode? {
        if(multiple(current.hz,fps)!=null)return current
        return modes.asSequence().filter{it.id>0&&it.width==current.width&&it.height==current.height&&multiple(it.hz,fps)!=null}
            .minWithOrNull(compareBy<AfrMode>{multiple(it.hz,fps)?:99}.thenBy{abs(it.hz-fps*(multiple(it.hz,fps)?:1))}.thenBy{it.id})
    }
}

/** This measures presentation timestamps, not frame render wall time (refresh/vsync would bias the latter).
 * Two independent coherent windows of 60 frame intervals before reporting a canonical cadence. */
internal class AfrFrameSampler {
    private var last=Long.MIN_VALUE;private var count=0;private var sum=0L;private var min=Long.MAX_VALUE;private var max=0L
    private var prior:Double?=null;private var lastReport:Double?=null
    fun reset(){last=Long.MIN_VALUE;clearWindow();prior=null;lastReport=null}
    private fun clearWindow(){count=0;sum=0;min=Long.MAX_VALUE;max=0}
    fun frame(ptsUs:Long):Double?{
        val old=last;last=ptsUs
        if(old==Long.MIN_VALUE)return null
        val delta=ptsUs-old
        if(delta !in 8_000L..55_000L){clearWindow();prior=null;return null}
        sum+=delta;count++;min=minOf(min,delta);max=maxOf(max,delta)
        if(count<60)return null
        val mean=sum.toDouble()/count
        // At most 2ms spread for a coherent cadence (millisecond timebases still pass).
        val rate=if(max-min<=2_000L)AfrPolicy.canonical(1_000_000.0/mean)else null
        clearWindow()
        val stable=rate!=null&&rate==prior;prior=rate
        if(!stable||rate==lastReport)return null
        lastReport=rate;return rate
    }
}
/** Pure ownership rules used by the real window adapter: only restore what Televa itself requested. */
internal class AfrWindowPreference {
    private var original:Int?=null
    var owned:Int?=null;private set
    fun request(current:Int,desired:Int):Int? {
        if(owned!=null&&owned!=current){owned=null;original=null}
        if(current==desired)return null
        if(original==null)original=current
        owned=desired;return desired
    }
    fun restore(current:Int):Int? {
        val result=original.takeIf{owned==current};original=null;owned=null;return result
    }
}