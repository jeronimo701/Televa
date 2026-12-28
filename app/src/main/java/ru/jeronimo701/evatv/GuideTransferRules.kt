package ru.jeronimo701.evatv

internal object GuideTransferRules {
    private val exactEpgOne=listOf("epg.xml","epg2.xml","epg.xml.gz","epg2.xml.gz","ru.xml.gz","ru2.xml.gz")
        .flatMap { listOf("https://epg.one/$it","https://cdn.epg.one/$it") }.toSet()
    private val whole=Regex("""bytes 0-([0-9]{1,12})/([0-9]{1,12})""",RegexOption.IGNORE_CASE)

    fun isEpgOne(raw:String)=raw in exactEpgOne

    /** Do not commit a partial object even if a Range transfer has HTTP 206. */
    fun completeRange(contentRange:String?, contentLength:Long):Long? {
        val match=whole.matchEntire(contentRange?.trim().orEmpty()) ?: return null
        val end=match.groupValues[1].toLong()
        val total=match.groupValues[2].toLong()
        return total.takeIf{it>0 && end==total-1 && (contentLength==0L || contentLength==it)}
    }
}
