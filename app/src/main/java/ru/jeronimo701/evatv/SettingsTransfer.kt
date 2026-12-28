package ru.jeronimo701.evatv

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.URI
import java.security.MessageDigest

/** Only explicit user settings and their referenced M3Us leave the device, encrypted. */
internal object SettingsTransfer {
    private const val VERSION=1
    private const val MAX_M3U=6_000_000
    private const val PREFS="private_tv_settings"
    private const val WATCH="eva_watch_later_v1"
    private const val BOOKMARKS="eva_archive_bookmarks_v1"
    private const val JOURNAL="televa-restore-v1"
    private const val COMMITTED="televa-restore-completed-v1"
    private fun prefs(ctx:Context,name:String)=ctx.getSharedPreferences(name,Context.MODE_PRIVATE)
    private fun snapshot(ctx:Context,name:String,allow:(String,Any)->Boolean):Map<String,Any> =
        prefs(ctx,name).all.mapNotNull{(k,v)->if(v!=null&&allow(k,v))k to v else null}.toMap()
    private fun watched(key:String,value:Any)=key=="programmes"&&value is String&&runCatching{
        val rows=JSONArray(value);require(rows.length()<=120)
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            require(row.getString("profile").isNotBlank()&&row.getString("channel").isNotBlank()&&
                row.getString("channel_name").isNotBlank()&&row.getString("title").isNotBlank()&&
                row.getLong("start")>0&&row.getLong("stop")>row.getLong("start"))
        }
        true
    }.getOrDefault(false)
    private fun bookmark(key:String,value:Any)=key.matches(Regex("[a-f0-9]{32}"))&&value is String&&
        value.matches(Regex("[0-9]{1,12}:[0-9]{1,16}"))
    private fun digest(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .take(16).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun url(raw:String):Boolean=runCatching{
        val u=URI(raw)
        raw.length<=4096&&u.host!=null&&u.scheme.lowercase() in setOf("http","https")
    }.getOrDefault(false)
    private fun catalogue(map:Map<String,Any>):List<NamedTvPlaylist>{
        val json=JSONArray(map["named_playlists"] as? String?:"[]")
        require(json.length()<=NamedTvPlaylist.LIMIT)
        val entries=List(json.length()){i->
            val row=json.getJSONObject(i);val id=row.getString("id");val name=row.getString("name");val address=row.getString("url")
            require(NamedTvPlaylist.validId(id)&&name.isNotBlank()&&name.length<=NamedTvPlaylist.NAME_LIMIT&&(address.isBlank()||url(address)))
            NamedTvPlaylist(id,name,address)
        }
        require(entries.map{it.id}.distinct().size==entries.size)
        val selected=map["named_playlist_id"] as? String
        val active=map["custom"]==true
        val legacy=map["playlist"] as? String?:""
        if(active){val entry=entries.singleOrNull{it.id==selected}?:error("Invalid selected playlist");require(entry.url==legacy)}
        else require(selected.isNullOrBlank()&&legacy.isBlank())
        val guide=map["epg"] as? String?:"";require(guide.isBlank()||GuideHttpPolicy.checkedUri(guide)!=null)
        val extra=(map["epg_extra_urls"] as? String?:"").lineSequence().filter(String::isNotBlank).toList()
        require(extra.size<=LanGuideInputs.EXTRA_COUNT&&extra.all{GuideHttpPolicy.checkedUri(it)!=null})
        for(k in listOf("guide_choice","guide_last_manual","guide_last_televa"))(map[k] as? Int)?.let{require(it in GuideSourceOptions.options.indices)}
        return entries
    }
    private fun files(entries:List<NamedTvPlaylist>):Map<String,String?> = buildMap{
        put("playlist-standard.m3u",null);put("playlist-upstream.m3u",null)
        for(e in entries)if(e.imported)put(if(e.id==NamedTvPlaylist.LEGACY_FILE)"imported.m3u" else "imported-${e.id}.m3u",null)
        else put("playlist-custom-${digest(e.url)}.m3u",e.url)
    }
    private fun mandatory(entries:List<NamedTvPlaylist>)=entries.filter{it.imported}.map{
        if(it.id==NamedTvPlaylist.LEGACY_FILE)"imported.m3u" else "imported-${it.id}.m3u"
    }.toSet()
    private fun copyBounded(input:InputStream,out:OutputStream,limit:Long):Long{
        val buffer=ByteArray(64*1024);var total=0L
        while(true){val n=input.read(buffer);if(n<0)break;if(n==0)continue;total+=n;require(total<=limit);out.write(buffer,0,n)}
        return total
    }
    private fun copyExactly(input:DataInputStream,out:OutputStream,size:Int){
        val buffer=ByteArray(64*1024);var remaining=size
        while(remaining>0){val n=minOf(buffer.size,remaining);input.readFully(buffer,0,n);out.write(buffer,0,n);remaining-=n}
    }
    private fun atomicCopy(file:File,input:InputStream){
        val atomic=AtomicFile(file);val out=atomic.startWrite()
        try{copyBounded(input,out,MAX_M3U.toLong());atomic.finishWrite(out)}
        catch(e:Throwable){atomic.failWrite(out);throw e}
    }
    private fun putPrefs(ctx:Context,name:String,values:Map<String,Any>,allowed:(String,Any)->Boolean){
        val pref=prefs(ctx,name);val edit=pref.edit()
        // Leave unrelated/unknown future keys alone; restore all currently known preferences.
        pref.all.forEach{(k,v)->if(v!=null&&allowed(k,v))edit.remove(k)}
        for((k,v) in values){
            require(allowed(k,v))
            when(v){is Boolean->edit.putBoolean(k,v);is Int->edit.putInt(k,v);is String->edit.putString(k,v)
                is Set<*>->edit.putStringSet(k,v.map{it as String}.toSet());else->error("Invalid preference")}
        }
        check(edit.commit()){"Cannot save preferences"}
    }
    private data class State(val settings:Map<String,Any>,val watched:Map<String,Any>,val bookmarks:Map<String,Any>)
    private fun writeState(out:DataOutputStream,state:State){
        SettingsBackupWire.putMap(out,state.settings,SettingsBackupWire::allowed)
        SettingsBackupWire.putMap(out,state.watched,::watched)
        SettingsBackupWire.putMap(out,state.bookmarks,::bookmark)
    }
    private fun readState(input:DataInputStream)=State(
        SettingsBackupWire.getMap(input,SettingsBackupWire::allowed),
        SettingsBackupWire.getMap(input,::watched),
        SettingsBackupWire.getMap(input,::bookmark))
    private fun state(ctx:Context)=State(snapshot(ctx,PREFS,SettingsBackupWire::allowed),snapshot(ctx,WATCH,::watched),snapshot(ctx,BOOKMARKS,::bookmark))
    private fun applyState(ctx:Context,state:State){
        putPrefs(ctx,PREFS,state.settings,SettingsBackupWire::allowed)
        putPrefs(ctx,WATCH,state.watched,::watched)
        putPrefs(ctx,BOOKMARKS,state.bookmarks,::bookmark)
    }
    fun export(ctx:Context,settings:LocalTvSettings,output:OutputStream,password:CharArray):Int=synchronized(PlaylistBackgroundUpdate.cacheLock){
        val before=state(ctx)
        val normalized=GuideProgrammePreviewPreference.normalized(SubtitlePreference.normalized(GuideUiPolicy.normalRestoredSettings(before.settings))).toMutableMap()
        val json=JSONArray();settings.namedPlaylists.forEach{json.put(JSONObject().put("id",it.id).put("name",it.name).put("url",it.url))}
        normalized["named_playlists"]=json.toString();normalized["custom"]=settings.custom;normalized["playlist_fork"]=settings.fork
        normalized["playlist"]=settings.playlistUrl
        if(settings.selectedPlaylistId!=null)normalized["named_playlist_id"]=settings.selectedPlaylistId else normalized.remove("named_playlist_id")
        val entries=catalogue(normalized)
        val names=files(entries).keys.filter{val f=File(ctx.filesDir,it);f.isFile||File(f.path+".bak").isFile}
        require(names.containsAll(mandatory(entries))){"Imported M3U missing"}
        DataOutputStream(TransferEnvelope.writer(output,TransferEnvelope.Kind.SETTINGS,password).buffered()).use{out->
            out.writeInt(VERSION);writeState(out,before.copy(settings=normalized))
            out.writeInt(names.size)
            for(name in names){
                val b=AtomicFile(File(ctx.filesDir,name)).openRead().use{input->
                    val result=ByteArrayOutputStream();copyBounded(input,result,MAX_M3U.toLong());result.toByteArray()
                }
                require(b.isNotEmpty())
                TransferEnvelope.putString(out,name,128);out.writeInt(b.size);out.write(b);b.fill(0)
            }
        }
        names.size
    }
    class Prepared internal constructor(internal val staging:File,internal val settings:Map<String,Any>,
        internal val watched:Map<String,Any>,internal val bookmarks:Map<String,Any>,internal val files:List<String>,val playlists:Int):Closeable{
        override fun close(){staging.deleteRecursively()}
    }
    fun prepare(ctx:Context,input:InputStream,password:CharArray):Prepared{
        val staging=File(ctx.noBackupFilesDir,"televa-import-"+java.util.UUID.randomUUID())
        check(staging.mkdir())
        try{
            DataInputStream(TransferEnvelope.reader(input,TransferEnvelope.Kind.SETTINGS,password).buffered()).use{incoming->
                require(incoming.readInt()==VERSION){"Unsupported backup version"}
                val state=readState(incoming)
                val entries=catalogue(state.settings)
                val allowed=files(entries)
                val count=incoming.readInt();require(count in 0..32)
                val seen=LinkedHashSet<String>()
                repeat(count){
                    val name=TransferEnvelope.getString(incoming,128)
                    require(SettingsBackupWire.safeFile(name)&&name in allowed&&seen.add(name))
                    val size=incoming.readInt();require(size in 1..MAX_M3U)
                    val file=File(staging,name)
                    file.outputStream().use{copyExactly(incoming,it,size)}
                    require(IptvData.parsePlaylist(file.readText(Charsets.UTF_8),allowed[name]).channels.isNotEmpty())
                }
                require(seen.containsAll(mandatory(entries)))
                require(incoming.read()==-1){"Trailing backup payload"}
                return Prepared(staging,state.settings,state.watched,state.bookmarks,seen.toList(),entries.size)
            }
        }catch(e:Throwable){staging.deleteRecursively();throw e}
    }
    private fun rollback(ctx:Context,journal:File){
        DataInputStream(File(journal,"state").inputStream().buffered()).use{input->
            val old=readState(input)
            val count=input.readInt();require(count in 0..32)
            repeat(count){
                val name=TransferEnvelope.getString(input,128);require(SettingsBackupWire.safeFile(name))
                val existed=input.readBoolean()
                val dest=File(ctx.filesDir,name)
                if(existed)File(journal,name).inputStream().use{atomicCopy(dest,it)}
                else AtomicFile(dest).delete()
            }
            require(input.read()==-1)
            applyState(ctx,old)
        }
    }
    /** Recover interrupted local commit before reading preferences at startup. */
    fun recover(ctx:Context)=synchronized(PlaylistBackgroundUpdate.cacheLock){
        val journal=File(ctx.noBackupFilesDir,JOURNAL)
        val completed=File(ctx.noBackupFilesDir,COMMITTED)
        completed.deleteRecursively()
        if(journal.isDirectory){rollback(ctx,journal);journal.deleteRecursively()}
        // Only owned staging folders, no unrelated user files.
        ctx.noBackupFilesDir.listFiles()?.filter{it.isDirectory&&System.currentTimeMillis()-it.lastModified()>86_400_000L&&it.name.matches(Regex("televa-import-[a-f0-9-]{36}|televa-journal-stage-[a-f0-9-]{36}"))}
            ?.forEach{it.deleteRecursively()}
    }
    /** Validated stage first, then journal the old state before any local mutation. */
    fun commit(ctx:Context,prepared:Prepared)=synchronized(PlaylistBackgroundUpdate.cacheLock){
        val base=ctx.noBackupFilesDir
        val journal=File(base,JOURNAL)
        val completed=File(base,COMMITTED)
        check(!journal.exists())
        completed.deleteRecursively()
        val temporary=File(base,"televa-journal-stage-"+java.util.UUID.randomUUID())
        check(temporary.mkdir())
        try{
            val old=state(ctx)
            FileOutputStream(File(temporary,"state")).use{stream->
                val output=DataOutputStream(stream)
                writeState(output,old);output.writeInt(prepared.files.size)
                for(name in prepared.files){
                    val dest=File(ctx.filesDir,name)
                    val exists=dest.isFile||File(dest.path+".bak").isFile
                    TransferEnvelope.putString(output,name,128);output.writeBoolean(exists)
                    if(exists)AtomicFile(dest).openRead().use{input->
                        FileOutputStream(File(temporary,name)).use{backup->copyBounded(input,backup,MAX_M3U.toLong());backup.fd.sync()}
                    }
                }
                output.flush();stream.fd.sync()
            }
            check(temporary.renameTo(journal)){"Cannot stage restore"}
            try{
                for(name in prepared.files)File(prepared.staging,name).inputStream().use{atomicCopy(File(ctx.filesDir,name),it)}
                applyState(ctx,State(GuideProgrammePreviewPreference.normalized(SubtitlePreference.normalized(SettingsBackupWire.preserveMissingPanel(GuideUiPolicy.normalRestoredSettings(prepared.settings),old.settings))),prepared.watched,prepared.bookmarks))
                check(journal.renameTo(completed)){"Cannot commit restore"}
                completed.deleteRecursively()
            }catch(e:Throwable){rollback(ctx,journal);journal.deleteRecursively();throw e}
        }finally{temporary.deleteRecursively()}
    }
}
