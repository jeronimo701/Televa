package ru.jeronimo701.evatv

/** Own published guide only. IDs 17–24 have always represented these same variants. */
internal object TelevaEpgPlan {
    const val BASE="https://github.com/jeronimo701/Televa-EPG/releases/latest/download/"
    const val FRESH_MS=6*60*60*1000L
    val files=listOf("day-square.xml.gz","day-rect.xml.gz","day-square-lite.xml.gz","day-rect-lite.xml.gz",
        "week-square.xml.gz","week-rect.xml.gz","week-square-lite.xml.gz","week-rect-lite.xml.gz")
    fun url(id:Int):String?=files.getOrNull(id-17)?.let{BASE+it}
    fun isOwn(raw:String):Boolean=files.any{raw==BASE+it}
    fun quick(selected:String):String? {
        if(!isOwn(selected))return null
        val file=selected.substringAfterLast('/')
        return (BASE+"day-"+(if("-square" in file)"square" else "rect")+"-lite.xml.gz").takeUnless{it==selected}
    }
    fun fresh(updated:Long,hasCurrent:Boolean,now:Long):Boolean=
        hasCurrent&&updated>0&&updated<=now&&now-updated<FRESH_MS
    fun order(selected:String,selectedFresh:Boolean,quickFresh:Boolean):List<String> =
        listOfNotNull(quick(selected)?.takeUnless{selectedFresh||quickFresh},selected)
    fun selectedOrder(selected:String,quick:String?,preferQuick:Boolean):List<String> =
        if(preferQuick&&quick!=null)listOf(quick,selected) else listOfNotNull(selected,quick)
}
