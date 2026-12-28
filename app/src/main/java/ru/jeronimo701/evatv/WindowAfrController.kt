package ru.jeronimo701.evatv

import android.app.Activity
import android.os.Handler
import java.util.Locale

/** Window-local preferred mode, never changes system display settings. All control methods run on main;
 * only frame(ptsUs) runs on Media3's playback thread. */
internal class WindowAfrController(private val activity:Activity,private val handler:Handler,private val permitted:()->Boolean){
    private val sampler=AfrFrameSampler()
    private val lock=Any()
    @Volatile private var capture=false
    private var generation=0L
    private var stableConfirmed=false
    private val preference=AfrWindowPreference()
    private var measured:Double?=null
    private var requestedHz:Double?=null
    private var noMode=false
    private var timeout:Runnable?=null
    private fun clearSample(enabled:Boolean){ synchronized(lock){generation++;sampler.reset();capture=enabled};stableConfirmed=false;measured=null;noMode=false }
    private fun stopTimeout(){timeout?.let(handler::removeCallbacks);timeout=null}
    private fun waitForCadence(){
        stopTimeout();val token=synchronized(lock){generation}
        val task=Runnable{if(token==synchronized(lock){generation}&&!stableConfirmed){restorePreference();requestedHz=null}}
        timeout=task;handler.postDelayed(task,8000)
    }
    fun sourceChanged(){clearSample(false);if(permitted())waitForCadence() else release()}
    fun refresh(frameAvailable:Boolean){
        if(!permitted()){release();return}
        if(frameAvailable&&!capture){clearSample(true);waitForCadence()}
    }
    fun frame(ptsUs:Long){
        if(!capture)return
        val result=synchronized(lock){
            if(!capture)null else sampler.frame(ptsUs)?.let{generation to it}
        }?:return
        handler.post{if(result.first==synchronized(lock){generation}&&capture&&permitted())apply(result.second)}
    }
    @Suppress("DEPRECATION")
    private fun display()=if(android.os.Build.VERSION.SDK_INT>=30)activity.display else activity.windowManager.defaultDisplay
    private fun modeOf(m:android.view.Display.Mode)=AfrMode(m.modeId,m.physicalWidth,m.physicalHeight,m.refreshRate.toDouble())
    private fun apply(fps:Double){
        stableConfirmed=true;stopTimeout();measured=fps
        runCatching{
            val d=display()?:run{noMode=true;restorePreference();return}
            val current=modeOf(d.mode)
            val modes=d.supportedModes.map(::modeOf)
            val desired=AfrPolicy.choose(fps,current,modes)
            if(desired==null){noMode=true;restorePreference();requestedHz=null;return}
            noMode=false
            if(desired.id==current.id){requestedHz=null;return}
            val w=activity.window;val attrs=w.attributes
            preference.request(attrs.preferredDisplayModeId,desired.id)?.let{attrs.preferredDisplayModeId=it;w.attributes=attrs}
            requestedHz=desired.hz
        }.onFailure{noMode=true;restorePreference();requestedHz=null}
    }
    private fun restorePreference(){
        runCatching{val w=activity.window;val attrs=w.attributes;preference.restore(attrs.preferredDisplayModeId)?.let{attrs.preferredDisplayModeId=it;w.attributes=attrs}}
    }
    fun release(){stopTimeout();clearSample(false);restorePreference();requestedHz=null}
    private fun hz(v:Double)=String.format(Locale.ROOT,"%.3f",v).trimEnd('0').trimEnd('.')
    fun status():String{
        val actual=runCatching{display()?.mode?.refreshRate?.toDouble()}.getOrNull()
        val fps=measured?:return "AFR: ожидание устойчивой частоты кадров"+(actual?.let{" · дисплей ${hz(it)} Гц"}?:"")
        val a=actual?.let{" · дисплей ${hz(it)} Гц"}?:""
        return when{
            noMode->"AFR: ${hz(fps)} кадр/с · совместимый режим недоступен$a"
            requestedHz!=null && actual!=null && AfrPolicy.multiple(actual,fps)==null ->"AFR: ${hz(fps)} кадр/с · запрошено ${hz(requestedHz!!)} Гц$a"
            else->"AFR: ${hz(fps)} кадр/с$a"
        }
    }
}