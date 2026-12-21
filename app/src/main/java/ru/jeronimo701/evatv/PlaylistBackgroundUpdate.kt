package ru.jeronimo701.evatv

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal object PlaylistBackgroundUpdate {
    private const val ID = 17024
    private const val PREFS = "playlist_periodic_target_v1"
    val cacheLock = Any()
    internal data class Target(val key:String,val url:String,val custom:Boolean,val hours:Int)

    fun configure(context:Context,key:String,url:String?,custom:Boolean,hours:Int){
        val scheduler=context.getSystemService(JobScheduler::class.java)?:return
        val preferences=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        if(url==null||hours<PlaylistRefreshPolicy.DEFAULT){
            if(preferences.contains("key"))preferences.edit().clear().apply()
            if(scheduler.getPendingJob(ID)!=null)scheduler.cancel(ID)
            return
        }
        val next=Target(key,url,custom,hours)
        if(target(context)!=next)preferences.edit().putString("key",key).putString("url",url)
            .putBoolean("custom",custom).putInt("hours",hours).apply()
        val interval=PlaylistRefreshPolicy.intervalMs(hours)
        if(scheduler.getPendingJob(ID)?.intervalMillis==interval)return
        scheduler.schedule(JobInfo.Builder(ID,ComponentName(context,PlaylistRefreshJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setPeriodic(interval)
            .build())
    }

    fun target(context:Context):Target?{
        val p=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        val key=p.getString("key",null)?:return null
        val url=p.getString("url",null)?:return null
        val hours=p.getInt("hours",0)
        if(hours<6||hours !in PlaylistRefreshPolicy.options||
            !key.matches(Regex("standard|upstream|custom-[a-f0-9]{32,64}")))return null
        val address=runCatching{URI(url)}.getOrNull()?:return null
        if(url.length>4096||address.host==null||address.scheme?.lowercase() !in setOf("https","http"))return null
        return Target(key,url,p.getBoolean("custom",false),hours)
    }

    fun run(context:Context,target:Target){
        val file=File(context.filesDir,"playlist-"+target.key+".m3u")
        val atomic=AtomicFile(file)
        val stamp=file.lastModified()
        if(stamp>0L&&System.currentTimeMillis()-stamp in 0 until PlaylistRefreshPolicy.intervalMs(target.hours))return
        fun count(body:String)=IptvData.mergeChannels(IptvData.parsePlaylist(body,target.url).channels).size
        val previous=synchronized(cacheLock){runCatching{atomic.openRead().use{count(it.reader(Charsets.UTF_8).readText())}}.getOrNull()}
        val connection=URI(target.url).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout=8500
        connection.readTimeout=16000
        connection.setRequestProperty("Accept","application/vnd.apple.mpegurl, application/x-mpegURL, text/plain, */*")
        connection.setRequestProperty("Accept-Encoding","identity")
        val body=try {
            require(connection.responseCode in 200..299)
            connection.inputStream.use{input->
                val out=ByteArrayOutputStream()
                val chunk=ByteArray(16384)
                while(!Thread.currentThread().isInterrupted){
                    val n=input.read(chunk)
                    if(n<0)break
                    require(out.size()+n<=6_000_000)
                    out.write(chunk,0,n)
                }
                out.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF")
            }
        }finally{connection.disconnect()}
        if(Thread.currentThread().isInterrupted||!PlaylistRefreshPolicy.acceptReplacement(target.custom,previous,count(body)))return
        synchronized(cacheLock){
            if(Thread.currentThread().isInterrupted||PlaylistBackgroundUpdate.target(context)!=target||file.lastModified()!=stamp)return
            val stream=atomic.startWrite()
            try {stream.write(body.toByteArray(Charsets.UTF_8));atomic.finishWrite(stream)}
            catch(e:Exception){atomic.failWrite(stream);throw e}
        }
    }
}

class PlaylistRefreshJob:JobService(){
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val jobs=mutableMapOf<Int,Pair<Any,Future<*>>>()
    override fun onStartJob(params:JobParameters):Boolean{
        val target=PlaylistBackgroundUpdate.target(this)?:return false
        val token=Any()
        val task=worker.submit{
            val failed=runCatching{PlaylistBackgroundUpdate.run(applicationContext,target)}.isFailure
            main.post{
                if(jobs[params.jobId]?.first===token){
                    jobs.remove(params.jobId)
                    jobFinished(params,failed)
                }
            }
        }
        jobs.put(params.jobId,token to task)?.second?.cancel(true)
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        jobs.remove(params.jobId)?.second?.cancel(true)
        return true
    }
    override fun onDestroy(){
        worker.shutdownNow()
        jobs.clear()
        super.onDestroy()
    }
}
