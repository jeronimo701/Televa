package ru.jeronimo701.evatv

/** Live pause reopens the same direct source; finite ordinary VOD stays paused in place. */
internal object LivePauseRules {
    fun isLive(live:Boolean,dynamic:Boolean,seekable:Boolean,duration:Long,declared:Boolean=false):Boolean =
        live||dynamic||declared||(!seekable&&duration<=0L)
    // A declaration merely distinguishes a progressive live channel from a finite VOD.
    // It never generates or searches for an archive URL.
    fun declaredLive(mode:String?,template:String?,days:Int?):Boolean=
        days!=0&&(!mode.isNullOrBlank()||!template.isNullOrBlank())
    fun resumeIndex(streamIndices:List<Int>,original:Int,current:Int):Int? {
        val exact=streamIndices.indexOf(original)
        return exact.takeIf{it>=0}?:current.takeIf{it in streamIndices.indices}?:streamIndices.indices.firstOrNull()
    }
}
