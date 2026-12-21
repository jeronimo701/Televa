package ru.jeronimo701.evatv

internal object ArchiveTimelineRules {
    fun isAiring(start:Long,stop:Long,now:Long)=start>=0&&start<=now&&now<stop
    fun availableLength(start:Long,stop:Long,now:Long):Long =
        if(start>=0&&stop>start&&now>start)minOf(stop,now)-start else 0L
    fun localLength(window:Long,programme:Long) =
        if(window<=0L)0L else if(programme>0L)minOf(window,programme)else window
    fun position(windowStart:Long,playerPosition:Long,programme:Long):Long {
        val absolute=(windowStart+playerPosition).coerceAtLeast(0L)
        return if(programme>0L)absolute.coerceAtMost(programme) else absolute
    }
    fun target(wanted:Long,length:Long)=wanted.coerceIn(0L,(length-1L).coerceAtLeast(0L))
    fun inWindow(target:Long,windowStart:Long,windowDuration:Long):Long? {
        val local=target-windowStart
        return local.takeIf{it>=0L&&it<windowDuration}
    }
}
