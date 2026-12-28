package ru.jeronimo701.evatv

/** Transient settings-restore flags from TEST7 are not user preferences.
 *  Keep ordinary networking normal; block logo requests only during the actual
 *  atomic restore transaction, not after it or for a local EPG snapshot. */
internal object GuideUiPolicy {
    val legacyRestoreFlags=setOf("backup_offline_restore","guide_restore_offline")
    fun <T> normalRestoredSettings(settings:Map<String,T>):Map<String,T> = settings-legacyRestoreFlags
    fun logosAllowed(restoreInProgress:Boolean):Boolean=!restoreInProgress
    // A local snapshot is primary until an online refresh successfully commits.
    fun selectedFeedHashes(remote:List<String>,localHash:String?):List<String> =
        (listOfNotNull(localHash)+remote).distinct()

    fun active(phase:GuideJobs.Phase):Boolean=phase in setOf(
        GuideJobs.Phase.PREPARING,GuideJobs.Phase.QUEUED,GuideJobs.Phase.CONNECTING,
        GuideJobs.Phase.DOWNLOAD,GuideJobs.Phase.MATCH,GuideJobs.Phase.SAVING)

    fun prepare(current:GuideJobs.Progress?,id:Long):GuideJobs.Progress=
        if(current!=null&&active(current.phase)&&current.phase!=GuideJobs.Phase.PREPARING)current
        else GuideJobs.Progress(GuideJobs.Phase.PREPARING,preparationId=id)

    fun cancelPreparation(current:GuideJobs.Progress?,id:Long?,failed:Boolean,now:Long):GuideJobs.Progress?=
        if(id!=null&&current?.phase==GuideJobs.Phase.PREPARING&&current.preparationId==id)
            if(failed)GuideJobs.Progress(GuideJobs.Phase.FAILED,finishedAt=now) else null
        else current

    /** Changing feed configuration clears transient/no-source status from the old
     *  source, but retains new explicit preparation and the last completed cache status. */
    fun sourceChanged(current:GuideJobs.Progress?):GuideJobs.Progress?=
        if(current!=null&&(current.phase==GuideJobs.Phase.NO_SOURCE||
            active(current.phase)&&current.phase!=GuideJobs.Phase.PREPARING))null else current

    /** Scheduler may start/finish before schedule() returns. Never overwrite a newer phase. */
    fun acceptedQueue(before:GuideJobs.Progress?,current:GuideJobs.Progress?):GuideJobs.Progress?=
        if(current===before||current?.phase==GuideJobs.Phase.PREPARING)GuideJobs.Progress(GuideJobs.Phase.QUEUED)
        else current
}
