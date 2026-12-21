package ru.jeronimo701.evatv

internal object PlaylistRefreshPolicy {
    const val BACKGROUND_DELAY_MS = 800L
    const val DEFAULT = 6
    const val OFF = -1
    const val EVERY_LAUNCH = 0
    val options = listOf(6,12,24,48,72,96,120,144,168,EVERY_LAUNCH,OFF)

    fun intervalMs(option:Int)=(option.takeIf{it>=6&&it in options}?:DEFAULT)*3_600_000L
    fun shouldRefresh(force:Boolean,parsedCache:Boolean,cacheAgeMs:Long,option:Int=DEFAULT,
        coldLaunch:Boolean=true,hasUsable:Boolean=parsedCache):Boolean {
        if(force||!hasUsable)return true
        if(option==OFF)return false
        if(option==EVERY_LAUNCH)return coldLaunch||!parsedCache
        return !parsedCache||cacheAgeMs !in 0..intervalMs(option)
    }

    fun acceptReplacement(custom: Boolean, previousCount: Int?, newCount: Int): Boolean =
        newCount > 0 && (custom || previousCount == null || newCount.toLong() * 10 >= previousCount.toLong() * 7)
}
