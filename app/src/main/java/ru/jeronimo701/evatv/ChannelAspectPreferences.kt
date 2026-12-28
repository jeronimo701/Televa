package ru.jeronimo701.evatv

import java.security.MessageDigest

internal enum class ChannelAspectMode(val label:String,val ratio:Float?) {
    AUTO("Авто",null), WIDE("16:9",16f/9f), STANDARD("4:3",4f/3f);
    fun effective(natural:Float):Float=ratio?:natural
}

/** One preference for the merged TV channel in its stable playlist profile, never a stream URL. */
internal object ChannelAspectPreferences {
    const val KEY="channel_aspects"
    private const val MAX=4096
    private val keyPattern=Regex("[a-f0-9]{64}")
    fun channelKey(profile:String,channelId:String):String =
        MessageDigest.getInstance("SHA-256").digest((profile+"\u0000"+channelId).toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it)}
    private fun decode(text:String):Map<String,ChannelAspectMode>?{
        if(text.length>MAX*68)return null
        if(text.isEmpty())return emptyMap()
        val result=linkedMapOf<String,ChannelAspectMode>()
        for(line in text.lineSequence()){
            if(line.length!=66||line[64]!='=')return null
            val key=line.substring(0,64)
            val mode=when(line[65]){'W'->ChannelAspectMode.WIDE;'S'->ChannelAspectMode.STANDARD;else->return null}
            if(!keyPattern.matches(key)||result.put(key,mode)!=null||result.size>MAX)return null
        }
        return result
    }
    fun valid(text:String)=decode(text)!=null
    fun get(text:String,key:String?):ChannelAspectMode=key?.let{decode(text)?.get(it)}?:ChannelAspectMode.AUTO
    fun withMode(text:String,key:String,mode:ChannelAspectMode):String?{
        if(!keyPattern.matches(key))return null
        val values=decode(text)?.toMutableMap()?:return null
        if(mode==ChannelAspectMode.AUTO)values.remove(key)else values[key]=mode
        if(values.size>MAX)return null
        return values.toSortedMap().entries.joinToString("\n"){(k,v)->k+"="+if(v==ChannelAspectMode.WIDE)"W" else "S"}
    }
}
