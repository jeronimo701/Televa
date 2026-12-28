package ru.jeronimo701.evatv

/** Compact view of the same existing guide job progress; no timer/network/collector. */
internal object GuideHeaderStatus {
    fun label(status:GuideJobs.Progress?,compact:Boolean=false):String?{
        if(status==null||!GuideUiPolicy.active(status.phase))return null
        val stage=when(status.phase){
            GuideJobs.Phase.PREPARING->"Подготовка"
            GuideJobs.Phase.QUEUED->"В очереди"
            GuideJobs.Phase.CONNECTING->"Подключение"
            GuideJobs.Phase.DOWNLOAD->"Загрузка"
            GuideJobs.Phase.MATCH->if(compact)"Разбор" else "Разбор/сопоставление"
            GuideJobs.Phase.SAVING->"Сохранение"
            else->return null
        }
        val percentage=status.takeIf{it.total>0&&(it.phase==GuideJobs.Phase.DOWNLOAD||it.phase==GuideJobs.Phase.MATCH)}
            ?.let{(it.bytes*100L/it.total).toInt().coerceIn(0,99)}
        val first=stage+(percentage?.let{" $it%"}?:"")
        return if(status.phase==GuideJobs.Phase.MATCH||status.phase==GuideJobs.Phase.SAVING)
            "$first\nНайдено: ${status.records.coerceAtLeast(0)}" else first
    }
}
