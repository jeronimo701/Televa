package ru.jeronimo701.evatv

internal object GuideResumePolicy {
    const val CHUNK=10_000
    const val MAX_AGE=2*60*60*1000L
    const val VERSION="xmltv-stage-v1"
    fun usable(created:Long,now:Long,count:Int,limit:Int,budget:Int):Boolean =
        now-created in 0..MAX_AGE && count in 0..limit && count%CHUNK==0 && budget in 0..32*1024*1024
    fun stageKey(source:String):String = "pending-"+source
}
