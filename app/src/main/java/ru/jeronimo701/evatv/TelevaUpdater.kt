package ru.jeronimo701.evatv

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.Executors

internal class TelevaUpdater(
    private val owner:Activity,
    private val notice:(String)->Unit,
    private val dialog:(String,String,String?,(()->Unit)?)->Unit,
) {
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var busy=false
    private var resumed=false
    private var awaitingPermission=false
    private var pendingInstall=false

    private data class Release(val tag:String,val url:String,val size:Long,val digest:String,val notes:String,val sameVersion:Boolean)

    fun resume(){resumed=true;if(pendingInstall&&!awaitingPermission)offerInstaller()}
    fun pause(){resumed=false}
    fun close(){resumed=false;worker.shutdownNow()}

    fun check(){
        if(busy){notice("Проверка или загрузка уже выполняется");return}
        busy=true
        notice("Проверяю обновления на GitHub")
        worker.execute{
            val result=runCatching{
                val current=installed().versionName.orEmpty()
                readRelease(current)
            }
            main.post{
                busy=false
                if(owner.isDestroyed||owner.isFinishing)return@post
                result.onSuccess{update->
                    if(update==null)dialog("Обновления","На GitHub нет сборки не старше установленной версии.",null,null)
                    else {
                        val mb=String.format(java.util.Locale.getDefault(),"%.1f",update.size/(1024.0*1024))
                        val details="Телева "+update.tag.trimStart('v','V')+" · "+mb+" МБ\n\n"+update.notes
                        if(update.sameVersion)
                            dialog("Версии совпадают",details.trim(),"Скачать и переустановить"){download(update)}
                        else dialog("Доступно обновление",details.trim(),"Скачать"){download(update)}
                    }
                }.onFailure{
                    dialog("Не удалось проверить обновления","Не удалось получить подходящий релиз с GitHub. Проверь интернет и попробуй ещё раз.",null,null)
                }
            }
        }
    }

    private fun readRelease(current:String):Release?{
        val conn=open(URI(TelevaUpdateRules.API),metadata=true)
        val raw=try{
            if(conn.responseCode!=200)throw IOException("GitHub release metadata unavailable")
            conn.inputStream.use{input->
                val out=ByteArrayOutputStream()
                val b=ByteArray(8192)
                while(true){
                    val n=input.read(b)
                    if(n<0)break
                    if(out.size()+n>256*1024)throw IOException("Oversized metadata")
                    out.write(b,0,n)
                }
                out.toString(Charsets.UTF_8.name())
            }
        }finally{conn.disconnect()}
        val json=JSONObject(raw)
        val tag=json.getString("tag_name")
        if(json.optBoolean("draft")||json.optBoolean("prerelease"))return null
        if(TelevaUpdateRules.version(tag)==null||TelevaUpdateRules.version(current)==null)
            throw IOException("Unrecognized version")
        val same=TelevaUpdateRules.version(tag)==TelevaUpdateRules.version(current)
        if(!same&&!TelevaUpdateRules.newer(tag,current))return null
        val assets=json.getJSONArray("assets")
        val target=(0 until assets.length()).mapNotNull{assets.optJSONObject(it)}.singleOrNull{
            TelevaUpdateRules.assetUrl(tag,it.optString("name"),it.optString("browser_download_url"))
        }?:throw IOException("No unique Televa APK for this release")
        val size=target.optLong("size")
        if(size !in 1..TelevaUpdateRules.CAP)throw IOException("APK size not supported")
        val digest=TelevaUpdateRules.checksum(target.optString("digest"))?:throw IOException("Missing APK checksum")
        return Release(tag,target.getString("browser_download_url"),size,digest,json.optString("body").trim().take(360),same)
    }

    private fun download(update:Release){
        if(busy)return
        busy=true
        notice("Скачиваю обновление")
        worker.execute{
            val result=runCatching{
                val target=TelevaUpdateProvider.apk(owner)
                val dir=target.parentFile!!
                if(!dir.isDirectory&&!dir.mkdirs())throw IOException("No folder for update")
                val part=File.createTempFile("update-",".apk",dir)
                try{
                    downloadTo(update,part)
                    if(!verifiedApk(part,update.tag))throw IOException("Different package, version or signer")
                    if(target.exists()&&!target.delete())throw IOException("Old update is not writable")
                    if(!part.renameTo(target))throw IOException("Could not save checked update")
                }finally{if(part.exists())part.delete()}
            }
            main.post{
                busy=false
                if(owner.isDestroyed||owner.isFinishing)return@post
                result.onSuccess{
                    pendingInstall=true
                    if(resumed)offerInstaller()
                }.onFailure{
                    dialog("Обновление не установлено","Не удалось скачать или проверить APK. Текущая версия не изменена.",null,null)
                }
            }
        }
    }

    private fun downloadTo(update:Release,part:File){
        var uri=URI(update.url)
        val hash=MessageDigest.getInstance("SHA-256")
        val deadline=android.os.SystemClock.elapsedRealtime()+8*60_000
        repeat(5){
            if(!TelevaUpdateRules.allowedRedirect(uri))throw IOException("Unexpected asset host")
            val conn=open(uri,metadata=false)
            try{
                val status=conn.responseCode
                if(status in setOf(301,302,303,307,308)){
                    val next=conn.getHeaderField("Location")?.takeIf{it.length<=4096}?:throw IOException("Missing redirect")
                    uri=uri.resolve(next)
                }else{
                    if(status!=200)throw IOException("Asset unavailable")
                    val contentLength=conn.getHeaderField("Content-Length")?.toLongOrNull()
                    if(contentLength!=null&&contentLength!=update.size)throw IOException("Wrong APK size")
                    var size=0L
                    conn.inputStream.use{input->part.outputStream().use{output->
                        val b=ByteArray(32768)
                        while(true){
                            if(Thread.currentThread().isInterrupted||android.os.SystemClock.elapsedRealtime()>deadline)
                                throw IOException("Download cancelled")
                            val n=input.read(b)
                            if(n<0)break
                            size+=n
                            if(size>update.size)throw IOException("APK exceeded declared size")
                            hash.update(b,0,n)
                            output.write(b,0,n)
                        }
                    }}
                    val actual=hash.digest().joinToString(""){ "%02x".format(it.toInt() and 255) }
                    if(size!=update.size||actual!=update.digest)throw IOException("APK checksum mismatch")
                    return
                }
            }finally{conn.disconnect()}
        }
        throw IOException("Too many redirects")
    }

    private fun open(uri:URI,metadata:Boolean)=(uri.toURL().openConnection() as HttpURLConnection).apply{
        instanceFollowRedirects=false
        connectTimeout=8000
        readTimeout=16000
        setRequestProperty("User-Agent","Televa GitHub Updater")
        setRequestProperty("Accept-Encoding","identity")
        setRequestProperty("Accept",if(metadata)"application/vnd.github+json" else "application/octet-stream")
    }

    @Suppress("DEPRECATION")
    private fun installed()=owner.packageManager.getPackageInfo(owner.packageName,signatureFlag())
    private fun signatureFlag()=if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    @Suppress("DEPRECATION")
    private fun code(p:PackageInfo)=if(Build.VERSION.SDK_INT>=28)p.longVersionCode else p.versionCode.toLong()
    @Suppress("DEPRECATION")
    private fun signers(p:PackageInfo)=
        (if(Build.VERSION.SDK_INT>=28)p.signingInfo?.apkContentsSigners else p.signatures)
            ?.map{it.toCharsString()}?.toSet().orEmpty()

    @Suppress("DEPRECATION")
    private fun verifiedApk(file:File,tag:String):Boolean{
        val pm=owner.packageManager
        if(!file.isFile)return false
        val candidate=pm.getPackageArchiveInfo(file.absolutePath,signatureFlag())?:return false
        val current=installed()
        val expected=TelevaUpdateRules.version(tag)?:return false
        if(TelevaUpdateRules.version(candidate.versionName.orEmpty())!=expected)return false
        val same=TelevaUpdateRules.version(current.versionName.orEmpty())==expected
        if(!same&&!TelevaUpdateRules.newer(tag,current.versionName.orEmpty()))return false
        return TelevaUpdateRules.isUpdate(owner.packageName,candidate.packageName,
            code(current),code(candidate),signers(current),signers(candidate),allowSame=same)
    }

    @Suppress("DEPRECATION")
    private fun offerInstaller(){
        val file=TelevaUpdateProvider.apk(owner)
        if(!file.isFile){pendingInstall=false;return}
        if(Build.VERSION.SDK_INT>=26&&!owner.packageManager.canRequestPackageInstalls()){
            if(awaitingPermission)return
            awaitingPermission=true
            val intent=Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+owner.packageName))
            try {owner.startActivityForResult(intent,REQUEST_UNKNOWN_SOURCE)}
            catch(_:android.content.ActivityNotFoundException){
                awaitingPermission=false;pendingInstall=false
                dialog("Нужно разрешение","Разреши Телеве установку приложений в системных настройках и повтори загрузку.",null,null)
            }
            return
        }
        pendingInstall=false
        val uri=TelevaUpdateProvider.uri(owner)
        val intent=Intent(Intent.ACTION_VIEW).setDataAndType(uri,TelevaUpdateProvider.APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData=ClipData.newRawUri("Televa APK",uri)
        try{owner.startActivity(intent)}
        catch(_:android.content.ActivityNotFoundException){
            dialog("Установщик недоступен","На устройстве не удалось открыть системный установщик APK.",null,null)
        }
    }

    fun permissionReturned(){
        awaitingPermission=false
        if(Build.VERSION.SDK_INT>=26&&!owner.packageManager.canRequestPackageInstalls()){
            pendingInstall=false
            notice("Разрешение на установку не выдано. Текущая версия не изменена.")
        }else if(pendingInstall&&resumed)offerInstaller()
    }

    companion object { const val REQUEST_UNKNOWN_SOURCE=492 }
}
