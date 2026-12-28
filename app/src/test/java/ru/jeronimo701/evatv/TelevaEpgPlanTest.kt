package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class TelevaEpgPlanTest {
 @Test fun stableIdsShapesAndNoDuplicate(){
    val files=listOf("day-square.xml.gz","day-rect.xml.gz","day-square-lite.xml.gz","day-rect-lite.xml.gz",
        "week-square.xml.gz","week-rect.xml.gz","week-square-lite.xml.gz","week-rect-lite.xml.gz")
    for((i,file) in files.withIndex()){
        val selected=TelevaEpgPlan.BASE+file
        assertEquals(selected,TelevaEpgPlan.url(17+i))
        val quick=TelevaEpgPlan.BASE+if("square" in file)"day-square-lite.xml.gz" else "day-rect-lite.xml.gz"
        assertEquals(if(quick==selected)listOf(selected)else listOf(quick,selected),TelevaEpgPlan.order(selected,false,false))
        assertEquals(listOf(selected),TelevaEpgPlan.order(selected,true,false))
        assertEquals(listOf(selected),TelevaEpgPlan.order(selected,false,true))
        assertEquals(listOf(selected),TelevaEpgPlan.order(selected,true,true))
    }
    assertNull(TelevaEpgPlan.quick("https://example.invalid/day-square.xml.gz"))
    assertNull(TelevaEpgPlan.url(4))
 }
 @Test fun freshNeedsCurrentCoverageAndRecentUpdate(){
    val now=100_000_000L
    assertTrue(TelevaEpgPlan.fresh(now-1000,true,now))
    assertFalse(TelevaEpgPlan.fresh(now-1000,false,now))
    assertFalse(TelevaEpgPlan.fresh(now-TelevaEpgPlan.FRESH_MS,true,now))
    assertFalse(TelevaEpgPlan.fresh(now+1000,true,now))
    assertFalse(TelevaEpgPlan.fresh(0,true,now))
 }
 @Test fun selectedPriorityAfterSuccessAndTemporaryLite(){
    val selected=TelevaEpgPlan.url(22)!!
    val quick=TelevaEpgPlan.quick(selected)!!
    assertEquals(listOf(quick,selected),TelevaEpgPlan.selectedOrder(selected,quick,true))
    assertEquals(listOf(selected,quick),TelevaEpgPlan.selectedOrder(selected,quick,false))
    assertEquals(listOf(selected),TelevaEpgPlan.selectedOrder(selected,null,true))
    assertEquals(listOf("local",quick,selected),GuideUiPolicy.selectedFeedHashes(listOf(quick,selected),"local"))
 }
 @Test fun strictlyScopedGitHubRedirects(){
    val own=URI(TelevaEpgPlan.url(20)!!)
    val versioned="https://github.com/jeronimo701/Televa-EPG/releases/download/current/day-rect-lite.xml.gz"
    val asset="https://release-assets.githubusercontent.com/github-production-release-asset/123/abc?sig=synthetic"
    assertEquals(URI(versioned),GuideHttpPolicy.redirect(own,versioned))
    assertEquals(URI(asset),GuideHttpPolicy.redirect(own,asset))
    assertEquals(URI(asset),GuideHttpPolicy.redirect(URI(versioned),asset))
    for(bad in listOf(asset.replace("https:","http:"),asset.replace("release-assets.githubusercontent.com","evil.invalid"),
      asset.replace("release-assets.githubusercontent.com","release-assets.githubusercontent.com:8443"),
      asset.replace("release-assets.githubusercontent.com","user:pass@release-assets.githubusercontent.com"),
      versioned.replace("day-rect-lite","week-rect-lite"),versioned.replace("jeronimo701","another"),
      "https://github.com/jeronimo701/Televa-EPG/releases/download/current/day-rect-lite.xml.gz?token=fixture"))
      assertNull(GuideHttpPolicy.redirect(own,bad))
    assertNull(GuideHttpPolicy.redirect(URI("https://github.com/another/repo/releases/latest/download/day-rect-lite.xml.gz"),asset))
    assertNull(GuideHttpPolicy.redirect(URI(own.toString()+"?token=fixture"),asset))
 }
 @Test fun telemetryProbeOnlyOwnMode(){
    val ordinary=GuideProbePlan.targets("",emptyList(),emptyList())
    assertFalse(ordinary.any{TelevaEpgPlan.isOwn(it.address)})
    val own=GuideProbePlan.targets("",emptyList(),emptyList(),includeTeleva=true)
    assertEquals(8,own.count{TelevaEpgPlan.isOwn(it.address)})
 }
 @Test fun stageCompletionDoesNotConflateLiteWithSelected(){
    val kinds=listOf(GuideJobs.FeedKind.TELEVA_PRELOAD,GuideJobs.FeedKind.TELEVA_SELECTED)
    val feeds=listOf(GuideJobs.FeedResult.UPDATED,GuideJobs.FeedResult.FAILED)
    val status=GuideJobs.decodeFinished(GuideJobs.encodeFinished(false,42,false,feeds,kinds))!!
    assertEquals(GuideJobs.Phase.FAILED,status.phase)
    assertTrue(status.partial);assertEquals(kinds,status.kinds)
 }
 @Test fun actualOwnDayLiteWithLoganetMetadata(){
    val guide=System.getenv("TELEVA_DAY_LITE")?.let{java.io.File(it)}?:return
    val list=System.getenv("TELEVA_LOGANET_METADATA")?.let{java.io.File(it)}?:return
    var all=0
    guide.inputStream().use{IptvData.parseGuide(it,onProgramme={all++})}
    val channels=IptvData.mergeChannels(IptvData.parsePlaylist(list.readText(),"https://raw.githubusercontent.com/loganettv/playlists/main/all.m3u").channels)
    val ids=channels.flatMap{listOfNotNull(it.tvgId,it.weekId)}.toSet()
    val names=channels.flatMap{listOfNotNull(it.tvgName,it.name)}.toSet()
    val matched=HashSet<String>();var rows=0
    guide.inputStream().use{IptvData.parseGuide(it,ids,channelNames=names,onProgramme={p->matched+=p.channelId;rows++})}
    assertTrue(all>1000&&rows>0&&matched.isNotEmpty())
    assertTrue(rows<=all)
    println("Actual own day Lite: bytes=${guide.length()}, all=$all, matched=$rows, IDs=${matched.size}, grouped=${channels.size}")
 }
}
