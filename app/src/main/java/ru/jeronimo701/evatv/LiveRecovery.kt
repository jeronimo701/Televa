package ru.jeronimo701.evatv

/** Pure, bounded live episode policy. No player, timers, networking or Android references. */
internal class LiveRecovery {
    data class Retry(val index:Int,val delayMs:Long)
    private var failures=0
    private val permanent=HashSet<Int>()
    private var openedAt=0L
    private var lastAt=0L
    private var lastPosition=-1L
    private var advancingSince=0L
    fun reset(){failures=0;permanent.clear()}
    fun markPermanent(index:Int,count:Int):Boolean {permanent.add(index);return (0 until count).any{it !in permanent}}
    fun begin(now:Long){openedAt=now;lastAt=now;lastPosition=-1;advancingSince=0}
    fun failure(current:Int,count:Int):Retry {
        require(count>0)
        failures=(failures+1).coerceAtMost(10_000)
        val delay=when {
            failures<=count -> if(count==1||current==count-1)1600L else 250L
            failures<=2*count -> 1600L
            else -> (10_000L+10_000L*((failures-2*count-1)/count)).coerceAtMost(30_000L)
        }
        val index=(1..count).map{(current+it).mod(count)}.first{it !in permanent}
        return Retry(index,delay)
    }
    /** Position progression, not pixel changes: still scenes and audio-only are normal. */
    fun observe(now:Long,position:Long,ready:Boolean,videoExpected:Boolean,frame:Boolean):Boolean {
        if(lastPosition<0||kotlin.math.abs(position-lastPosition)>=150L){
            lastPosition=position;lastAt=now
            if(ready&&(!videoExpected||frame)){
                if(advancingSince==0L)advancingSince=now
                if(now-advancingSince>=10_000L)reset()
            }else advancingSince=0
        }else if(now-lastAt>3_500L)advancingSince=0
        if(!ready)advancingSince=0
        return (ready&&videoExpected&&!frame&&now-openedAt>=25_000L)||now-lastAt>=22_000L
    }
}
