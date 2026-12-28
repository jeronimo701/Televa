package ru.jeronimo701.evatv

import kotlin.math.abs
import kotlin.math.roundToLong

/** Monotonic preview only; the explicit matching release is the sole commit. */
internal class ArchiveSeekHold(private val forwardTapMs:Long=30_000L,private val backTapMs:Long=30_000L) {
    companion object {
        const val HOLD_DELAY=300L
        const val FULL_MOTION_MS=6200L
        const val RAMP_MS=1000L
        const val LOST_UP_CANCEL_MS=15_000L
        const val BOUNDARY_POLL_MS=250L
    }
    data class Tick(val preview:Long?=null,val moving:Boolean=false,val cancelled:Boolean=false)
    var preview:Long?=null
        private set
    private var direction=0
    private var motionStart=0L
    private var lastSignal=0L
    private var anchor=0L
    private var tapDistance=0L
    private var rawTap:Long?=null
    val active get()=preview!=null
    fun tapTarget():Long?=rawTap
    fun delayUntilMotion(now:Long)=(motionStart-now).coerceAtLeast(0L)

    @Suppress("UNUSED_PARAMETER")
    fun down(direction:Int,position:Long,length:Long,now:Long,repeat:Boolean=false,virtual:Boolean=false):Long?{
        if(direction !in listOf(-1,1)||length<=0L)return null
        if(active&&this.direction==direction){lastSignal=now;return null}
        if(repeat)return null // stale repeats must not start another transaction or reverse it.
        val reversing=active&&now>=motionStart
        // Once moving, reverse from the current absolute preview without an extra discrete jump.
        val from=if(reversing)targetAt(now,length)?:preview!! else ArchiveTimelineRules.target(position,length)
        cancel()
        this.direction=direction;lastSignal=now
        motionStart=if(reversing)now else now+HOLD_DELAY
        rawTap=if(reversing)null else from+if(direction>0)forwardTapMs else -backTapMs
        anchor=if(reversing)from else ArchiveTimelineRules.target(rawTap!!,length)
        tapDistance=abs(anchor-from)
        preview=anchor
        return anchor
    }
    private fun targetAt(now:Long,length:Long):Long?{
        if(!active||length<=0L||now<motionStart)return null
        val t=(now-motionStart).coerceAtMost(FULL_MOTION_MS).toDouble()
        // Integrate a linear velocity ramp for the first second; then constant high speed.
        val ramp=minOf(t,RAMP_MS.toDouble())
        val effective=ramp*ramp/(2.0*RAMP_MS)+(t-RAMP_MS).coerceAtLeast(0.0)
        val full=FULL_MOTION_MS-RAMP_MS/2.0
        // Starting at either edge, account for the initial exact discrete tap in the full traversal time.
        val end=(length-1).coerceAtLeast(0L)
        val range=(end-tapDistance).coerceAtLeast(0L)
        val delta=(range*(effective/full).coerceIn(0.0,1.0)).roundToLong().coerceIn(0L,end)
        val start=anchor.coerceIn(0L,end)
        return if(direction>0)start+minOf(delta,end-start) else (start-delta).coerceAtLeast(0L)
    }
    fun tick(now:Long,length:Long):Tick{
        val previous=preview?:return Tick()
        // Missing key-up must never silently open an archive. Timeout cancels the preview.
        if(length<=0L||now-lastSignal>=LOST_UP_CANCEL_MS){cancel();return Tick(cancelled=true)}
        val at=targetAt(now,length)?:return Tick()
        preview=at
        val moving=if(direction>0)at<length-1L else at>0L
        return Tick(preview=at.takeIf{it!=previous},moving=moving)
    }
    fun release(direction:Int,cancelled:Boolean,now:Long?=null,length:Long=0L,allowBoundaryTap:Boolean=false):Long?{
        if(!active||direction!=this.direction)return null
        val expired=now!=null&&now-lastSignal>=LOST_UP_CANCEL_MS
        val result=if(allowBoundaryTap&&now!=null&&now<motionStart)rawTap?:preview
            else if(now!=null&&length>0L)targetAt(now,length)?:preview else preview
        cancel()
        return if(cancelled||expired)null else result
    }
    fun cancel(){preview=null;direction=0;motionStart=0;lastSignal=0;anchor=0;tapDistance=0;rawTap=null}
}
