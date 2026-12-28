package ru.jeronimo701.evatv

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink

/** Preference shared by all streams of the same merged channel, scoped by the existing stable profile/channel hash. */
internal object ChannelGainPreferences {
    const val KEY="channel_gain_db"
    const val MAX=4096
    val options=listOf(-20,-15,-12,-9,-6,-3,0,3,6,9,12,15,20)
    private val keyPattern=Regex("[a-f0-9]{64}")
    private fun decode(text:String):Map<String,Int>? {
        if(text.length>MAX*70)return null
        if(text.isEmpty())return emptyMap()
        val out=linkedMapOf<String,Int>()
        for(line in text.lineSequence()) {
            if(line.length !in 66..68||line[64]!='=')return null
            val key=line.substring(0,64);val raw=line.substring(65)
            val db=raw.toIntOrNull()?:return null
            if(!keyPattern.matches(key)||db==0||db !in options||raw!=db.toString()||out.put(key,db)!=null||out.size>MAX)return null
        }
        return out
    }
    fun valid(text:String)=decode(text)!=null
    fun get(text:String,key:String?)=key?.let{decode(text)?.get(it)}?:0
    fun withGain(text:String,key:String,db:Int):String? {
        if(!keyPattern.matches(key)||db !in options)return null
        val values=decode(text)?.toMutableMap()?:return null
        if(db==0)values.remove(key)else values[key]=db
        if(values.size>MAX)return null
        return values.toSortedMap().entries.joinToString("\n"){(k,v)->"$k=$v"}
    }
    fun label(db:Int)=if(db>0)"+$db дБ" else "$db дБ"
    fun strongBoost(db:Int)=db>=15
}

/** Linked peak limiter. No look-ahead, no buffer delay, no independent-channel stereo shifts.
 * Unity is exact once settled; prominent boosts necessarily change dynamics even without digital clipping.
 */
internal class PcmGainKernel {
    companion object {const val PEAK=32112;private const val UNITY_EPS=0.000001}
    private var sampleRate=48000
    private var channels=2
    private var targetDb=0
    private var target=1.0
    private var gain=1.0
    private var limiter=1.0
    private var ramp=0.0
    private var release=0.0
    fun configure(rate:Int,count:Int){require(rate>0&&count in 1..32);sampleRate=rate;channels=count;ramp=1-exp(-1.0/(rate*0.020));release=1-exp(-1.0/(rate*0.080))}
    fun reset(db:Int){targetDb=db.takeIf{it in ChannelGainPreferences.options}?:0;target=10.0.pow(targetDb/20.0);gain=minOf(1.0,target);limiter=1.0}
    fun setGain(db:Int){val safe=db.takeIf{it in ChannelGainPreferences.options}?:0;if(safe!=targetDb){targetDb=safe;target=10.0.pow(safe/20.0)}}
    fun process(input:ByteBuffer,output:ByteBuffer) {
        input.order(ByteOrder.nativeOrder());output.order(ByteOrder.nativeOrder())
        val frameBytes=channels*2
        if(targetDb==0&&gain==1.0&&limiter==1.0){output.put(input);return}
        while(input.remaining()>=frameBytes){
            gain+=(target-gain)*ramp
            if(abs(gain-target)<UNITY_EPS)gain=target
            val start=input.position();var peak=0
            for(c in 0 until channels)peak=maxOf(peak,abs(input.getShort(start+c*2).toInt()))
            val unityReturn=targetDb==0&&gain<=1.0
            val allowed=if(peak==0||unityReturn)1.0 else minOf(1.0,PEAK/(peak*gain))
            if(allowed<limiter)limiter=allowed else limiter=minOf(allowed,limiter+(1.0-limiter)*release)
            if(abs(1.0-limiter)<UNITY_EPS)limiter=1.0
            val scale=gain*limiter
            for(c in 0 until channels){ val x=input.short.toInt();val y=(x*scale).roundToInt();output.putShort((if(unityReturn)y.coerceIn(-32768,32767)else y.coerceIn(-PEAK,PEAK)).toShort()) }
            if(targetDb==0&&gain==1.0&&limiter==1.0){output.put(input);return}
        }
        // Media3 sends complete PCM frames. Do not reinterpret unexpected trailing bytes.
        output.put(input)
    }
}

internal class ChannelGainAudioProcessor:BaseAudioProcessor(){
    private data class Command(val db:Int,val source:Int)
    @Volatile private var command=Command(0,0)
    private var seenSource=-1
    private val kernel=PcmGainKernel()
    @Volatile var pcmSeen=false;private set
    fun selectSource(db:Int){val before=command;command=Command(db,before.source+1);pcmSeen=false}
    fun setGain(db:Int){val before=command;command=Command(db,before.source)}
    override fun onConfigure(inputAudioFormat:AudioProcessor.AudioFormat):AudioProcessor.AudioFormat =
        if(inputAudioFormat.encoding==C.ENCODING_PCM_16BIT&&inputAudioFormat.channelCount in 1..32&&inputAudioFormat.sampleRate>0)inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    override fun onFlush(){
        pcmSeen=false;val c=command;seenSource=c.source
        if(inputAudioFormat.sampleRate>0&&inputAudioFormat.channelCount in 1..32)kernel.configure(inputAudioFormat.sampleRate,inputAudioFormat.channelCount)
        kernel.reset(c.db)
    }
    override fun onReset(){pcmSeen=false;seenSource=-1}
    override fun queueInput(inputBuffer:ByteBuffer){
        val c=command
        if(seenSource!=c.source){seenSource=c.source;kernel.reset(c.db)}else kernel.setGain(c.db)
        if(!inputBuffer.hasRemaining())return
        val out=replaceOutputBuffer(inputBuffer.remaining());kernel.process(inputBuffer,out);out.flip();pcmSeen=true
    }
}

/** Identical stock Media3 sink configuration, with one PCM-only processor added to its normal chain.
 * Passthrough/offload/float path is not forcibly decoded or rerouted. */
internal class TelevaGainRenderers(context:android.content.Context,private val gain:ChannelGainAudioProcessor):DefaultRenderersFactory(context){
    override fun buildAudioSink(context:android.content.Context,enableFloatOutput:Boolean,enableAudioTrackPlaybackParams:Boolean):AudioSink =
        DefaultAudioSink.Builder(context).setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).setAudioProcessors(arrayOf(gain)).build()
}