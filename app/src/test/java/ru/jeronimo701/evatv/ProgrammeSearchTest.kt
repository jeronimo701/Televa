package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class ProgrammeSearchTest {
    private val now=1700000000000L
    private val ch=TvChannel("Звезда","Общие","test",urls=listOf("http://example.test/live.m3u8"))
    private val archived=ch.copy(catchupMode="default",catchupSource="http://example.test/replay?start={utc}",catchupDays=3)
    private fun p(start:Long,stop:Long,title:String)=TvProgramme("test",now+start,now+stop,title)
    private val airing=p(-60000,60000,"Тёмное небо")
    private val upcoming=p(60000,120000,"Космос")
    private val past=p(-120000,-60000,"Документальный фильм")
    private fun run(c:TvChannel,q:String,f:ProgrammeFilter):List<ProgrammeSearchHit>{
        val engine=ProgrammeSearch(q,f,now)
        engine.channel(c)
        listOf(airing,upcoming,past).forEach{engine.programme(c,it)}
        return engine.result()
    }
    @Test fun russianTermsAcrossChannelAndProgramme(){
        assertEquals(listOf(airing),run(ch,"ЗВЕЗДА темное",ProgrammeFilter.ALL).map{it.item})
        assertEquals(ProgrammeAction.CHANNEL,run(ch,"зВеЗдА",ProgrammeFilter.ALL).first().action)
    }
    @Test fun timeFiltersAndArchiveAreSeparate(){
        assertEquals(ProgrammeAction.LIVE,run(ch,"",ProgrammeFilter.LIVE).single().action)
        assertEquals(ProgrammeAction.LATER,run(ch,"",ProgrammeFilter.NEXT).single().action)
        assertEquals(ProgrammeAction.UNAVAILABLE,run(ch,"",ProgrammeFilter.PAST).single().action)
        assertTrue(run(ch,"",ProgrammeFilter.ARCHIVE).isEmpty())
        assertEquals(ProgrammeAction.ARCHIVE,run(archived,"",ProgrammeFilter.ARCHIVE).single().action)
    }
    @Test fun bestAndBounded(){
        val engine=ProgrammeSearch("",ProgrammeFilter.NEXT,now)
        for(i in 1000 downTo 1)engine.programme(ch,p(i.toLong(),i.toLong()+1,"Test "+i))
        val data=engine.result()
        assertEquals(160,data.size)
        assertTrue(engine.truncated())
        assertEquals(now+1,data.first().item?.startMs)
    }
}
