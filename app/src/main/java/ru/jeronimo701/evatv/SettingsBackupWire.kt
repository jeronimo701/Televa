package ru.jeronimo701.evatv

import java.io.DataInputStream
import java.io.DataOutputStream

/** Strict typed fields, no Java serialization or arbitrary file paths. */
internal object SettingsBackupWire {
    private val bools=setOf("archive_resume","channel_fullscreen","compact_channel_numbers","custom","epg_square",
        "grid_layout","guide_fallback","guide_source_shape_v2","minimize_instead_of_exit","playlist_fork","remote_channels",
        "reverse_live_vertical",AfrPreference.KEY,SubtitlePreference.KEY,GuideProgrammePreviewPreference.KEY,"backup_offline_restore","guide_restore_offline","show_favorites","show_recent","show_screen_remote","zoom_video")
    private val ints=setOf("card_density","control_mode","guide_choice","guide_days","guide_last_manual","guide_last_televa",
        "launcher_icon","launcher_name","numbers","playback_panel_opacity","playlist_refresh_hours","remote_scheme")
    private val strings=setOf(ChannelAspectPreferences.KEY,ChannelGainPreferences.KEY,"channel_merge_suffixes","epg","epg_extra_urls","imported_content_id","named_playlist_id",
        "named_playlists","playback_panel_style","playlist","recents","palette_grid","palette_shelves")
    private val profile=Regex("(?:standard|upstream|custom-[a-f0-9]{32}|imported(?:-[a-zA-Z0-9-]{1,80})?)")
    private val panel=Regex("playback_panel_(standard|split|dock)_(size|left|right|gap|outline)")
    private val hash=Regex("[a-f0-9]{32,64}")
    fun expected(key:String):Int?=when{
        key in bools -> 1
        key in ints -> 2
        key in strings -> 3
        key=="favorites" || key.startsWith("hidden_")&&hash.matches(key.removePrefix("hidden_")) -> 4
        key.startsWith("startup_resume_")&&profile.matches(key.removePrefix("startup_resume_")) -> 1
        key.startsWith("last_live_")&&profile.matches(key.removePrefix("last_live_")) -> 3
        panel.matches(key) -> if(key.endsWith("_outline"))1 else 2
        else -> null
    }
    // Old archives may omit panel style. Restore explicit choices verbatim; otherwise
    // retain the current valid style (and absent tuning) instead of falling into STANDARD.
    private val panelStyles=setOf("STANDARD","SPLIT","DOCK")
    fun preserveMissingPanel(backup:Map<String,Any>,current:Map<String,Any>):Map<String,Any>{
        if(backup["playback_panel_style"] in panelStyles)return backup
        val style=(current["playback_panel_style"] as? String)?.takeIf{it in panelStyles}?:"DOCK"
        return backup.toMutableMap().apply{
            put("playback_panel_style",style)
            for((key,value) in current)
                if((panel.matches(key)||key=="playback_panel_opacity")&&key !in this&&allowed(key,value))put(key,value)
        }
    }
    fun tag(value:Any)=when(value){is Boolean->1;is Int->2;is String->3;is Set<*>->4;else->0}
    fun allowed(key:String,value:Any):Boolean=expected(key)==tag(value)&&(key!=ChannelAspectPreferences.KEY||ChannelAspectPreferences.valid(value as String))&&(key!=ChannelGainPreferences.KEY||ChannelGainPreferences.valid(value as String))
    private fun sizeOf(key:String,value:Any):Long=key.length.toLong()*3+when(value){
        is String->value.length.toLong()*3
        is Set<*>->value.sumOf{(it as String).length.toLong()*3+4}
        else->8L
    }
    fun putMap(out:DataOutputStream,values:Map<String,Any>,validate:(String,Any)->Boolean){
        require(values.size<=1024&&values.entries.sumOf{sizeOf(it.key,it.value)}<=12L*1024*1024)
        out.writeInt(values.size)
        for((key,value) in values.toSortedMap()){
            require(validate(key,value))
            TransferEnvelope.putString(out,key,256)
            out.writeByte(tag(value))
            when(value){
                is Boolean->out.writeBoolean(value)
                is Int->out.writeInt(value)
                is String->TransferEnvelope.putString(out,value)
                is Set<*>->{require(value.size<=15_000);out.writeInt(value.size);value.forEach{TransferEnvelope.putString(out,it as String,1024)}}
                else->error("Unsupported preference")
            }
        }
    }
    fun getMap(input:DataInputStream,validate:(String,Any)->Boolean):Map<String,Any>{
        val count=input.readInt();require(count in 0..1024)
        val result=LinkedHashMap<String,Any>();var bytes=0L
        repeat(count){
            val key=TransferEnvelope.getString(input,256)
            val value:Any=when(input.readUnsignedByte()){
                1->input.readBoolean()
                2->input.readInt()
                3->TransferEnvelope.getString(input)
                4->{val size=input.readInt();require(size in 0..15_000);List(size){TransferEnvelope.getString(input,1024)}.toSet()}
                else->error("Unsupported preference")
            }
            bytes+=sizeOf(key,value);require(bytes<=12L*1024*1024&&key !in result&&validate(key,value));result[key]=value
        }
        return result
    }
    private val fileName=Regex("(?:playlist-(?:standard|upstream|custom-[a-f0-9]{32})|imported(?:-(?:legacy-file|[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}))?)[.]m3u")
    fun safeFile(name:String)=fileName.matches(name)
}
