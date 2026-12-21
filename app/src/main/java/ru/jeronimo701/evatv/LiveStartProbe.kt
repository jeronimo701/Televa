package ru.jeronimo701.evatv

import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

/** Startup hint only: playback and its decoder still validate the selected stream. */
internal object LiveStartProbe {
    const val HEAD_START_MS=1_500L
    const val FAST_BUFFER_MS=6_000L
    const val MAX_ALTERNATES=2

    fun isPublicLoganet(url:String):Boolean=runCatching{
        val uri=URI(url)
        uri.scheme.equals("https",true)&&uri.userInfo==null&&uri.rawQuery==null&&
            uri.fragment==null&&(uri.port==-1||uri.port==443)&&
            uri.host.equals("raw.githubusercontent.com",true)&&
            uri.path in setOf("/loganettv/playlists/main/all.m3u","/loganettv/playlists/refs/heads/main/all.m3u")
    }.getOrDefault(false)

    fun available(url:String):Boolean {
        return runCatching{
        val uri=URI(url)
        if(uri.scheme?.lowercase(Locale.ROOT) !in setOf("http","https")||uri.host==null||uri.userInfo!=null)return false
        val c=uri.toURL().openConnection() as HttpURLConnection
        c.connectTimeout=2400
        c.readTimeout=1600
        c.setRequestProperty("Accept-Encoding","identity")
        c.setRequestProperty("Accept","application/vnd.apple.mpegurl, video/mp2t, video/*, audio/*, */*")
        c.useCaches=false
        try{
            if(c.responseCode !in 200..206)return false
            c.inputStream.use{stream->
                val type=c.contentType?.substringBefore(';').orEmpty().lowercase(Locale.ROOT)
                val bytes=ByteArray(768)
                var n=0
                val deadline=System.nanoTime()+1_300_000_000L
                while(n<bytes.size&&System.nanoTime()<deadline&&!Thread.currentThread().isInterrupted){
                    val k=stream.read(bytes,n,bytes.size-n)
                    if(k<0)break
                    n+=k
                    if(looksLikeMedia(type,bytes,n))return true
                    if(n>=96&&type in setOf("text/html","application/json"))return false
                }
                looksLikeMedia(type,bytes,n)
            }
        }finally{c.disconnect()}
        }.getOrDefault(false)
    }

    internal fun looksLikeMedia(type:String,bytes:ByteArray,count:Int):Boolean{
        if(count<4)return false
        val head=String(bytes,0,minOf(count,768),Charsets.UTF_8).trimStart('\uFEFF',' ','\r','\n')
        if(head.startsWith("#EXTM3U"))
            return head.contains("#EXT-X-STREAM-INF:")||head.contains("#EXTINF:")
        if(head.startsWith("<")||head.startsWith("{")||head.startsWith("["))return false
        if(count>=12&&head.startsWith("RIFF")&&String(bytes,8,4,Charsets.US_ASCII)=="WAVE")return true
        if(count>=377&&bytes[0]==0x47.toByte()&&bytes[188]==0x47.toByte()&&bytes[376]==0x47.toByte())return true
        return count>=48&&(type.startsWith("video/")||type.startsWith("audio/"))
    }
}
