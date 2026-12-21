package ru.jeronimo701.evatv

internal data class GuideSourceOption(
    val label:String,
    val help:String,
    val url:String?=null,
    val squareUrl:String?=null,
) {
    fun address(square:Boolean):String?=if(square)squareUrl?:url else url
}

// IDs 0–5 are already stored on installations. New vetted choices must be appended.
// These entries are manual; never use this list to populate automatic fallback.
internal object GuideSourceOptions {
    private val legacy = listOf(
        GuideSourceOption("Авто · источники списка",
            "По умолчанию: источник стандартного списка или EPG.ONE для своего списка. Дополнение из скачанных EPG настраивается отдельно."),
        GuideSourceOption("EPG.ONE · XMLTV с логотипами",
            "Расписание и логотипы. Можно выбрать широкие или квадратные значки ниже."),
        GuideSourceOption("EPGX · XMLTV для русскоязычных каналов",
            "Отдельный источник расписания, который уже используется в стандартном списке."),
        GuideSourceOption("Из плейлиста · источник из M3U",
            "Берём XMLTV-ссылку из плейлиста. Если её нет, программа не загрузится."),
        GuideSourceOption("Свой XMLTV · по ссылке",
            "Введите адрес XMLTV или XMLTV.GZ. Он используется вместо готового источника."),
        GuideSourceOption("Loganet / IPTVX · телепрограмма из плейлиста Loganet",
            "Тот же источник XMLTV, который указан в публичном плейлисте Loganet."),
    )
    private val vettedManual = listOf<GuideSourceOption>(
        GuideSourceOption("EPG.One RU · русскоязычные каналы",
            "Программа для русскоязычных каналов. Можно выбрать форму логотипов.",
            "https://cdn.epg.one/ru2.xml.gz", "https://cdn.epg.one/ru.xml.gz"),
        GuideSourceOption("EPG.One · на сегодня",
            "Лёгкая программа на текущий день: названия без описаний.",
            "https://cdn.epg.one/epg2.xml", "https://cdn.epg.one/epg.xml"),
        GuideSourceOption("Gabbarit Lite · облегчённая",
            "Облегчённый XMLTV Gabbarit. Подбирает программу по совпадениям с плейлистом.",
            "https://gabbarit.drm-play.com/epg_lite.xml.gz"),
        GuideSourceOption("AnZo · каналы РФ",
            "Отдельный XMLTV для каналов РФ. Покрытие зависит от плейлиста.",
            "https://veranzo.ru/other/epg.xml.gz"),
    )
    val options=legacy+vettedManual
    val labels=options.map(GuideSourceOption::label)
    fun manualUrl(choice:Int,square:Boolean):String?=vettedManual.getOrNull(choice-legacy.size)?.address(square)
    fun manualChoiceFor(address:String):Int?=vettedManual.indexOfFirst{it.url==address||it.squareUrl==address}
        .takeIf{it>=0}?.plus(legacy.size)

}
