package ru.jeronimo701.evatv

/** A separate monotonic, progress-aware local processing budget.
 * Positive reads or matched-record progress move only the idle deadline; the
 * hard cap never moves. Wall-clock changes cannot affect it.
 */
internal class GuideProcessingBudget(
    private val start:Long,
    private val hardUntil:Long,
    private val idleMs:Long=IDLE_MS
){
    companion object {
        const val IDLE_MS=120_000L
        const val SOURCE_HARD_MS=30*60_000L
        const val JOB_HARD_MS=45*60_000L
    }
    private var lastProgress=start
    fun active(now:Long):Boolean =
        now>=start&&now<=hardUntil&&now-lastProgress in 0..idleMs
    fun progress(now:Long):Boolean{
        if(!active(now))return false
        lastProgress=now
        return true
    }
}
