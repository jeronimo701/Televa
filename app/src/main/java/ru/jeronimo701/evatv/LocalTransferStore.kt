package ru.jeronimo701.evatv

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Only application-owned exported archives; no scanning of user storage. */
internal object LocalTransferPolicy {
    const val SUBFOLDER="Televa"
    const val RELATIVE="Download/Televa/"
    const val LIMIT=100
    fun extension(code:Int)=when(code){402,403->"tbackup";404,405->"tepg";else->error("Unsupported transfer")}
    fun basename(code:Int,stamp:String,suffix:String):String {
        require(stamp.matches(Regex("[0-9]{8}-[0-9]{6}"))&&suffix.matches(Regex("[a-f0-9]{8}")))
        return "Televa-"+(if(extension(code)=="tbackup")"settings" else "epg")+"-"+stamp+"-"+suffix+"."+extension(code)
    }
    fun validName(name:String,code:Int)=name.matches(Regex("Televa-"+(if(extension(code)=="tbackup")"settings"else"epg")+"-[0-9]{8}-[0-9]{6}-[a-f0-9]{8}[.]"+extension(code)))
    fun validMediaUri(raw:String):Boolean=runCatching{
        val u=java.net.URI(raw)
        u.scheme=="content"&&u.host=="media"&&u.userInfo==null&&u.query==null&&u.fragment==null&&
            u.path.matches(Regex("/external(?:_primary)?/downloads/[1-9][0-9]*"))
    }.getOrDefault(false)
}
internal object LocalTransferStore {
    data class Saved(val name:String,val uri:String?,val timestamp:Long)
    data class Receipt(val records:Int,val path:String?)
    private fun preferences(ctx:Context)=ctx.getSharedPreferences("televa_owned_transfers",Context.MODE_PRIVATE)
    private fun olderDir(ctx:Context)=File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?:File(ctx.filesDir,"Downloads"),LocalTransferPolicy.SUBFOLDER)
    fun destination(ctx:Context):String=if(Build.VERSION.SDK_INT>=29)LocalTransferPolicy.RELATIVE else olderDir(ctx).absolutePath
    private fun fileFor(ctx:Context,name:String,code:Int):File {
        require(LocalTransferPolicy.validName(name,code))
        val root=olderDir(ctx).canonicalFile
        val file=File(root,name)
        require(file.canonicalFile.parentFile==root&&file.canonicalFile==file.absoluteFile)
        return file
    }
    private fun registered(ctx:Context)=runCatching {
        val rows=JSONArray(preferences(ctx).getString("files","[]"))
        (0 until minOf(rows.length(),LocalTransferPolicy.LIMIT)).mapNotNull{i->
            rows.optJSONObject(i)?.let { v->
                val name=v.optString("name");val uri=v.optString("uri").takeIf(String::isNotBlank)
                val timestamp=v.optLong("timestamp")
                if(uri!=null&&!LocalTransferPolicy.validMediaUri(uri))null else Saved(name,uri,timestamp)
            }
        }
    }.getOrDefault(emptyList())
    @Synchronized private fun register(ctx:Context,saved:Saved){
        val rows=(listOf(saved)+registered(ctx).filterNot{it.name==saved.name}).take(LocalTransferPolicy.LIMIT)
        val json=JSONArray()
        rows.forEach{json.put(JSONObject().put("name",it.name).put("uri",it.uri.orEmpty()).put("timestamp",it.timestamp))}
        check(preferences(ctx).edit().putString("files",json.toString()).commit())
    }
    private fun validRow(ctx:Context,row:Saved,code:Int):Boolean=runCatching{
        if(!LocalTransferPolicy.validName(row.name,code))return@runCatching false
        if(row.uri==null)return@runCatching fileFor(ctx,row.name,code).isFile
        if(Build.VERSION.SDK_INT<29||!LocalTransferPolicy.validMediaUri(row.uri))return@runCatching false
        ctx.contentResolver.query(Uri.parse(row.uri),arrayOf(MediaStore.Downloads.DISPLAY_NAME,MediaStore.Downloads.RELATIVE_PATH,MediaStore.Downloads.IS_PENDING),null,null,null)?.use{
            it.moveToFirst()&&it.getString(0)==row.name&&it.getString(1)==LocalTransferPolicy.RELATIVE&&it.getInt(2)==0
        }==true
    }.getOrDefault(false)
    fun list(ctx:Context,code:Int):List<Saved> = registered(ctx).filter{validRow(ctx,it,code)}.sortedByDescending{it.timestamp}
    fun open(ctx:Context,row:Saved,code:Int):InputStream{
        require(registered(ctx).contains(row)&&validRow(ctx,row,code))
        return if(row.uri!=null)ctx.contentResolver.openInputStream(Uri.parse(row.uri))?:error("Missing archive")
        else fileFor(ctx,row.name,code).inputStream()
    }
    fun save(ctx:Context,code:Int,write:(OutputStream)->Int):Receipt{
        require(code==402||code==404)
        val now=System.currentTimeMillis()
        val name=LocalTransferPolicy.basename(code,SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(Date(now)),UUID.randomUUID().toString().take(8))
        return if(Build.VERSION.SDK_INT>=29){
            val resolver=ctx.contentResolver
            val values=ContentValues().apply{
                put(MediaStore.Downloads.DISPLAY_NAME,name)
                put(MediaStore.Downloads.MIME_TYPE,if(code==402)"application/vnd.televa.backup" else "application/vnd.televa.epg")
                put(MediaStore.Downloads.RELATIVE_PATH,LocalTransferPolicy.RELATIVE)
                put(MediaStore.Downloads.IS_PENDING,1)
            }
            val uri=resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)?:error("Cannot create download")
            var success=false
            try{
                require(LocalTransferPolicy.validMediaUri(uri.toString()))
                val records=(resolver.openOutputStream(uri,"w")?:error("Cannot open download")).use(write)
                check(resolver.update(uri,ContentValues().apply{put(MediaStore.Downloads.IS_PENDING,0)},null,null)==1)
                register(ctx,Saved(name,uri.toString(),now))
                success=true
                Receipt(records,LocalTransferPolicy.RELATIVE+name)
            }finally{if(!success)runCatching{resolver.delete(uri,null,null)}}
        }else{
            val folder=olderDir(ctx);check(folder.isDirectory||folder.mkdirs())
            val target=fileFor(ctx,name,code);check(!target.exists())
            val temporary=File.createTempFile(".televa-",".part",folder)
            var renamed=false
            var success=false
            try{
                val records=temporary.outputStream().use{out->val n=write(out);out.fd.sync();n}
                check(temporary.renameTo(target));renamed=true
                register(ctx,Saved(name,null,now))
                success=true
                Receipt(records,target.absolutePath)
            }finally{temporary.delete();if(renamed&&!success)target.delete()}
        }
    }
}
