package ru.jeronimo701.evatv
import org.junit.Assert.*
import org.junit.Test
class LiveRecoveryTest {
 @Test fun singleRetriesForeverWithBoundedBackoff(){
  val r=LiveRecovery()
  assertEquals(LiveRecovery.Retry(0,1600),r.failure(0,1))
  assertEquals(1600,r.failure(0,1).delayMs)
  assertEquals(10000,r.failure(0,1).delayMs)
  assertEquals(20000,r.failure(0,1).delayMs)
  repeat(100){assertEquals(30000,r.failure(0,1).delayMs)}
 }
 @Test fun multipleRotatesAllSourcesAndWraps(){
  for(n in 2..3){
   val r=LiveRecovery();var index=0
   repeat(n*2){val next=r.failure(index,n);assertEquals((index+1)%n,next.index);assertTrue(next.delayMs in 250..1600);index=next.index}
   repeat(n){val next=r.failure(index,n);assertEquals(10000,next.delayMs);index=next.index}
   assertEquals(20000,r.failure(index,n).delayMs)
  }
 }
 @Test fun resetOnlyAfterStableProgress(){
  val r=LiveRecovery();repeat(7){r.failure(0,1)};r.begin(1000)
  for(t in 1..7)assertFalse(r.observe(1000+t*2000L,t*2000L,true,true,true))
  assertEquals(1600,r.failure(0,1).delayMs)
 }
 @Test fun readyPositionStallAndNoInitialVideoFrame(){
  val r=LiveRecovery();r.begin(1000)
  assertFalse(r.observe(2000,0,true,true,true))
  assertTrue(r.observe(24000,0,true,true,true))
  r.begin(30000)
  for(i in 1..12)assertFalse(r.observe(30000+i*2000L,i*2000L,true,true,false))
  assertTrue(r.observe(56000,26000,true,true,false))
 }
 @Test fun audioOnlyAndStaticPixelsWithAdvancingTimeDoNotFail(){
  for(video in listOf(true,false)){
   val r=LiveRecovery();r.begin(1000)
   for(i in 1..1000)assertFalse(r.observe(1000+i*2000L,i*2000L,true,video,video))
  }
 }
 @Test fun permanentSourcesFailOverWithoutForeverLoop(){
  val r=LiveRecovery()
  assertTrue(r.markPermanent(0,3))
  assertEquals(1,r.failure(0,3).index)
  assertTrue(r.markPermanent(1,3))
  assertEquals(2,r.failure(1,3).index)
  assertFalse(r.markPermanent(2,3))
  r.reset()
  assertEquals(0,r.failure(2,3).index)
 }
}
