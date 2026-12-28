package ru.jeronimo701.evatv

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

class PlaybackEnhancementsTest {
    private val k1=ChannelAspectPreferences.channelKey("profile1","channel")
    private val k2=ChannelAspectPreferences.channelKey("profile2","channel")
    private fun buffer(samples:ShortArray)=ByteBuffer.allocateDirect(samples.size*2).order(ByteOrder.nativeOrder()).apply{samples.forEach{putShort(it)};flip()}
    private fun process(k:PcmGainKernel,input:ShortArray):ShortArray{
        val out=ByteBuffer.allocateDirect(input.size*2).order(ByteOrder.nativeOrder());val src=buffer(input);k.process(src,out);assertFalse(src.hasRemaining());assertEquals(input.size*2,out.position());out.flip();return ShortArray(input.size){out.short}
    }
    private fun tone(amplitude:Int,frames:Int=48000)=ShortArray(frames*2){i->(sin((i/2)*2*Math.PI*440/48000)*amplitude*(if(i%2==0)1.0 else .5)).toInt().toShort()}
    private fun rms(x:ShortArray,start:Int=0)=sqrt(x.drop(start).map{it.toDouble()*it}.average())
    @Test fun gainPreferenceIsProfileChannelScopedAndStrict(){
        assertEquals(0,ChannelGainPreferences.get("",k1));assertNotEquals(k1,k2)
        var s=ChannelGainPreferences.withGain("",k1,12)!!;s=ChannelGainPreferences.withGain(s,k2,-6)!!
        assertEquals(12,ChannelGainPreferences.get(s,k1));assertEquals(-6,ChannelGainPreferences.get(s,k2));assertTrue(ChannelGainPreferences.valid(s))
        assertNull(ChannelGainPreferences.withGain(s,k1,11));assertNull(ChannelGainPreferences.withGain(s,"not-a-key",6));assertFalse(ChannelGainPreferences.valid("$k1=999"));assertFalse(ChannelGainPreferences.valid("$k1=06"));assertFalse(ChannelGainPreferences.valid("$k1=3\n$k1=6"))
        s=ChannelGainPreferences.withGain(s,k1,0)!!;assertEquals(0,ChannelGainPreferences.get(s,k1));assertEquals(-6,ChannelGainPreferences.get(s,k2))
        assertTrue(ChannelGainPreferences.strongBoost(15));assertTrue(ChannelGainPreferences.strongBoost(20));assertFalse(ChannelGainPreferences.strongBoost(12))
    }
    @Test fun backupAllowsStrictNewKeysAndDefaults(){
        assertEquals(2+1,SettingsBackupWire.expected(ChannelGainPreferences.KEY));assertEquals(1,SettingsBackupWire.expected(AfrPreference.KEY));assertFalse(AfrPreference.DEFAULT)
        val map=ChannelGainPreferences.withGain("",k1,20)!!;assertTrue(SettingsBackupWire.allowed(ChannelGainPreferences.KEY,map));assertFalse(SettingsBackupWire.allowed(ChannelGainPreferences.KEY,"$k1=99"));assertTrue(SettingsBackupWire.allowed(AfrPreference.KEY,true));assertFalse(SettingsBackupWire.allowed(AfrPreference.KEY,"true"))
        val bytes=java.io.ByteArrayOutputStream();java.io.DataOutputStream(bytes).use{SettingsBackupWire.putMap(it,mapOf(ChannelGainPreferences.KEY to map,AfrPreference.KEY to true),SettingsBackupWire::allowed)}
        val restored=java.io.DataInputStream(java.io.ByteArrayInputStream(bytes.toByteArray())).use{SettingsBackupWire.getMap(it,SettingsBackupWire::allowed)};assertEquals(map,restored[ChannelGainPreferences.KEY]);assertEquals(true,restored[AfrPreference.KEY])
    }
    @Test fun unityByteIdenticalIncludingFullScale(){
        val k=PcmGainKernel();k.configure(48000,2);k.reset(0);val input=shortArrayOf(Short.MIN_VALUE,Short.MAX_VALUE,-1,0,1,999,-333,123)
        assertArrayEquals(input,process(k,input))
    }
    @Test fun gainAndAttenuationMeasuredOnQuietSyntheticTone(){
        val input=tone(700);val k=PcmGainKernel();k.configure(48000,2)
        for(db in ChannelGainPreferences.options){k.reset(db);val out=process(k,input);val ratio=rms(out,48000)/rms(input,48000);val expected=Math.pow(10.0,db/20.0);assertEquals("db=$db",expected,ratio,.02*expected+.004)}
    }
    @Test fun limiterNeverClipsAndLinksChannels(){
        val input=ShortArray(96000){i->val pair=(sin((i/2)*2*Math.PI*440/48000)*16000).toInt();(if(i%2==0)pair*2 else pair).toShort()};val k=PcmGainKernel();k.configure(48000,2);k.reset(20)
        val out=process(k,input);assertTrue(out.all{abs(it.toInt())<=PcmGainKernel.PEAK})
        for(i in 0 until out.size step 2)assertTrue(abs(out[i].toInt()-2*out[i+1].toInt())<=4)
        assertTrue(out.any{abs(it.toInt())>30000})
    }
    @Test fun abruptPeakAndSourceSwitchAreBounded(){
        val k=PcmGainKernel();k.configure(48000,2);k.reset(20);process(k,tone(300));val burst=ShortArray(2000){if(it%2==0)Short.MIN_VALUE else Short.MAX_VALUE};val out=process(k,burst);assertTrue(out.all{abs(it.toInt())<=PcmGainKernel.PEAK});assertTrue(abs(out[0].toInt())<=PcmGainKernel.PEAK)
        k.reset(0);assertArrayEquals(burst,process(k,burst));k.reset(-20);assertTrue(abs(process(k,burst).first().toInt())<3400)
    }
    @Test fun returnToUnitySettlesEvenAtContinuousFullScale(){
        val k=PcmGainKernel();k.configure(48000,2);k.reset(20);process(k,tone(30000));k.setGain(0)
        val burst=ShortArray(96000){if(it%2==0)Short.MIN_VALUE else Short.MAX_VALUE};repeat(3){process(k,burst)};assertArrayEquals(burst,process(k,burst))
    }
    @Test fun media3ProcessorLifecycleAndUnsupportedEncoding(){
        val p=ChannelGainAudioProcessor();val pcm=AudioProcessor.AudioFormat(48000,2,C.ENCODING_PCM_16BIT)
        assertEquals(pcm,p.configure(pcm));p.selectSource(0);p.flush();val input=shortArrayOf(Short.MIN_VALUE,Short.MAX_VALUE,17,19);p.queueInput(buffer(input));val o=p.output.order(ByteOrder.nativeOrder());assertArrayEquals(input,ShortArray(input.size){o.short});assertTrue(p.pcmSeen);p.reset();assertFalse(p.pcmSeen)
        val passthrough=AudioProcessor.AudioFormat(48000,2,C.ENCODING_AC3);assertEquals(AudioProcessor.AudioFormat.NOT_SET,p.configure(passthrough));assertFalse(p.isActive)
    }
    private fun sample(s:AfrFrameSampler,fps:Double,start:Long=0L,count:Int=125):List<Double>{return (0..count).mapNotNull{i->s.frame(start+(i*1_000_000.0/fps).roundToLong())}}
    @Test fun afrCanonicalFractionalAndIntegerRates(){
        for(fps in AfrPolicy.rates){val s=AfrFrameSampler();assertEquals(listOf(fps),sample(s,fps))};assertNull(AfrPolicy.canonical(24.4));assertNull(AfrPolicy.canonical(Double.NaN))
    }
    @Test fun afrDoesNotSwitchOnShortOrJitteryCadence(){
        val s=AfrFrameSampler();assertTrue(sample(s,25.0,count=59).isEmpty());s.reset();var at=0L;repeat(180){at+=if(it%2==0)28000 else 52000;assertNull(s.frame(at))};s.reset();assertEquals(listOf(25.0),sample(s,25.0))
    }
    @Test fun afrDetectsChangeAndDiscontinuityWithoutPrematureSwitch(){
        val s=AfrFrameSampler();assertEquals(listOf(25.0),sample(s,25.0));var start=10_000_000L;assertTrue(sample(s,50.0,start,59).isEmpty());s.reset();assertEquals(listOf(50.0),sample(s,50.0,start));assertTrue(sample(s,50.0,start+4_000_000L).isEmpty())
    }
    @Test fun afrModeSameResolutionAndNoUnnecessarySwitch(){
        val m60=AfrMode(1,1920,1080,60.0);val m50=AfrMode(2,1920,1080,50.0);val m24=AfrMode(3,1920,1080,24.0);val m23976=AfrMode(4,1920,1080,24000.0/1001);val m5994=AfrMode(5,1920,1080,60000.0/1001);val wrong=AfrMode(6,3840,2160,25.0);val list=listOf(m60,m50,m24,m23976,m5994,wrong)
        assertEquals(m60,AfrPolicy.choose(30.0,m60,list));assertEquals(m50,AfrPolicy.choose(25.0,m60,list));assertEquals(m24,AfrPolicy.choose(24.0,m60,list));assertEquals(m23976,AfrPolicy.choose(AfrPolicy.rates[0],m60,list));assertEquals(m5994,AfrPolicy.choose(30000.0/1001,m60,list));assertNull(AfrPolicy.choose(25.0,m60,listOf(m60,wrong)));assertNull(AfrPolicy.multiple(24.0,24000.0/1001));assertNull(AfrPolicy.multiple(60.0,60000.0/1001))
    }
    @Test fun afrWindowOwnershipRestoresExactlyAndNeverOverwritesForeignChange(){
        val p=AfrWindowPreference();assertNull(p.request(0,0));assertEquals(5,p.request(2,5));assertNull(p.request(5,5));assertEquals(7,p.request(5,7));assertEquals(2,p.restore(7));assertNull(p.restore(7));assertEquals(5,p.request(0,5));assertNull(p.restore(9));assertNull(p.owned);assertEquals(4,p.request(9,4));assertEquals(9,p.restore(4))
    }
}