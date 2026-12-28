package ru.jeronimo701.evatv

internal object LanGuideInputs {
    const val EXTRA_COUNT = 3
    const val EXTRA_LIMIT = 4096

    fun extraUrls(previous:List<String>, submitted:String?, clear:String?, validate:(String)->String):List<String> {
        val raw=submitted.orEmpty().trim()
        require(clear!="1"||raw.isEmpty()) { "Выберите замену либо удаление дополнительных ссылок." }
        if(clear=="1")return emptyList()
        if(raw.isEmpty())return previous
        require(raw.length<=EXTRA_LIMIT) { "Дополнительные ссылки слишком длинные." }
        val entries=raw.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
        require(entries.size<=EXTRA_COUNT) { "Можно указать до трёх дополнительных ссылок XMLTV." }
        return entries.map(validate)
    }

    fun chooseSource(old:Int,requested:Int?,pasted:Boolean,cleared:Boolean,hasPrimary:Boolean):Int {
        if(requested in GuideSourceOptions.televaIds)return requested!!
        if(pasted)return 4
        val chosen=requested?:old
        return if(cleared&&!hasPrimary&&chosen==4)0 else chosen
    }
}
