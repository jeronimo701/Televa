package ru.jeronimo701.evatv

internal data class GuideSourceOption(
    val label:String,
    val help:String,
    val url:String?=null,
)

// Stored IDs 0–9 remain stable; explicit square variants are appended.
// These entries are manual; never use this list to populate automatic fallback.
internal object GuideSourceOptions {
    private val legacy = listOf(
        GuideSourceOption("Авто · источники списка",
            "По умолчанию: источник стандартного списка или EPG.ONE для своего списка. Дополнение из скачанных EPG настраивается отдельно."),
        GuideSourceOption("EPG.ONE · прямоугольные логотипы",
            "Полная телепрограмма и широкие логотипы.", "https://epg.one/epg2.xml.gz"),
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
        GuideSourceOption("EPG.One RU · прямоугольные логотипы",
            "Программа для русскоязычных каналов.", "https://epg.one/ru2.xml.gz"),
        GuideSourceOption("EPG.One сегодня · прямоугольные логотипы",
            "Лёгкая программа на текущий день: названия без описаний.", "https://epg.one/epg2.xml"),
        GuideSourceOption("Gabbarit Lite · облегчённая",
            "Облегчённый XMLTV Gabbarit. Подбирает программу по совпадениям с плейлистом.",
            "https://gabbarit.drm-play.com/epg_lite.xml.gz"),
        GuideSourceOption("AnZo · каналы РФ",
            "Отдельный XMLTV для каналов РФ. Покрытие зависит от плейлиста.",
            "https://veranzo.ru/other/epg.xml.gz"),
        GuideSourceOption("EPG.ONE · квадратные логотипы",
            "Полная телепрограмма и квадратные логотипы.", "https://epg.one/epg.xml.gz"),
        GuideSourceOption("EPG.One RU · квадратные логотипы",
            "Программа для русскоязычных каналов.", "https://epg.one/ru.xml.gz"),
        GuideSourceOption("EPG.One сегодня · квадратные логотипы",
            "Лёгкая программа на текущий день: названия без описаний.", "https://epg.one/epg.xml"),
    )
    private val lorax = listOf(
        GuideSourceOption("Lorax · прямоугольные логотипы","Полная XMLTV-программа.","https://raw.githubusercontent.com/Lorax121/epg_v2/main/data/epg2.xml.gz"),
        GuideSourceOption("Lorax · квадратные логотипы","Полная XMLTV-программа.","https://raw.githubusercontent.com/Lorax121/epg_v2/main/data/epg.xml.gz"),
        GuideSourceOption("Lorax сегодня · квадратные логотипы","Программа на день.","https://raw.githubusercontent.com/Lorax121/epg_v2/main/data/epg.xml"),
        GuideSourceOption("Lorax Lite","Облегчённая XMLTV-программа.","https://raw.githubusercontent.com/Lorax121/epg_v2/main/data/EPG_LITE.xml.gz"),
    )
    private val own = listOf("День","Неделя").flatMap { period ->
        listOf("Полная","Lite").flatMap { detail ->
            listOf("Квадратные","Прямоугольные").map { shape ->
                Triple(period,detail,shape)
            }
        }
    }.mapIndexed { index,(period,detail,shape) ->
        GuideSourceOption("$period · $detail · $shape",
            if(index==2||index==3) "Быстрая программа на день из Televa-EPG (GitHub)."
            else "Televa-EPG (GitHub): при пустой или устаревшей программе сначала день Lite той же формы, затем выбранный вариант.",
            TelevaEpgPlan.url(index+17))
    }
    const val AUTO_MODE=0
    const val TELEVA_MODE=1
    const val MANUAL_MODE=2
    val options=legacy+vettedManual+lorax+own
    val labels=options.map(GuideSourceOption::label)
    val manualIds=listOf(1,10,6,11,7,12,2,5,8,9,13,14,15,16,3,4)
    val televaIds=(17..24).toList()
    val displayIds=listOf(0)+televaIds+manualIds
    val modeLabels=listOf("Авто","Televa-EPG (GitHub)","Ручная настройка")
    fun mode(choice:Int)=when(choice){0->AUTO_MODE; in televaIds->TELEVA_MODE;else->MANUAL_MODE}
    fun choices(mode:Int)=when(mode){AUTO_MODE->listOf(0); TELEVA_MODE->televaIds;else->manualIds}
    fun editableUrl(choice:Int,custom:String):String=when(choice){
        2->"https://epgx.net/epg.xml.gz"
        4->custom
        5->GuideHttpPolicy.LOGANET
        else->manualUrl(choice).orEmpty()
    }
    data class Selection(val choice:Int,val customUrl:String)
    fun selection(choice:Int,entered:String,storedCustom:String):Selection? {
        if(choice !in options.indices)return null
        if(mode(choice)!=MANUAL_MODE)return Selection(choice,storedCustom)
        val text=entered.trim()
        if(choice==3 && text.isEmpty())return Selection(choice,storedCustom)
        if(choice!=4 && text==editableUrl(choice,storedCustom))return Selection(choice,storedCustom)
        if(GuideHttpPolicy.checkedUri(text)==null)return null
        return Selection(4,text)
    }
    fun sources(choice:Int,custom:Boolean,square:Boolean,playlistUrls:List<String>,manual:String,extras:List<String>):List<String>{
        if(mode(choice)==TELEVA_MODE)return listOfNotNull(TelevaEpgPlan.url(choice))
        manualUrl(choice)?.let{return listOf(it)}
        return when(choice){
            0->if(custom)listOf(automaticUrl(square))+playlistUrls else playlistUrls
            2->listOf(editableUrl(2,manual))
            3->playlistUrls
            4->listOf(manual)+extras
            5->listOf(editableUrl(5,manual))
            else->emptyList()
        }
    }
    val displayLabels=displayIds.map(labels::get)
    fun displayPosition(id:Int):Int=displayIds.indexOf(id).coerceAtLeast(0)
    fun choiceAt(position:Int):Int?=displayIds.getOrNull(position)
    fun migrateLegacyChoice(id:Int,square:Boolean):Int=if(square) when(id){
        1->10; 6->11; 7->12; else->id
    } else id
    fun automaticUrl(square:Boolean):String=manualUrl(if(square)10 else 1)!!
    fun manualUrl(choice:Int):String?=options.getOrNull(choice)?.url
    fun manualChoiceFor(address:String):Int?=options.indexOfFirst {
        it.url==address || (it.url?.startsWith("https://epg.one/")==true &&
            it.url?.replace("https://epg.one/","https://cdn.epg.one/")==address)
    }.takeIf{it>=0}
}
