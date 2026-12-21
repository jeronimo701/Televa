package ru.jeronimo701.evatv

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal object PlaybackStreamInfo {
    fun lines(
        source:String?, width:Int, height:Int, pixelRatio:Float, videoMime:String?,
        frameRate:Float, bitrate:Int, audioMime:String?, audioChannels:Int,
        sampleRate:Int, tracksReady:Boolean, bufferMs:Long?,
        declaredAudio:String?=null, audioDeclared:Boolean=false, audioSupported:Boolean=false
    ):List<String> = buildList {
        add("Источник: "+(source?.takeIf{it.isNotBlank()}?:"определяется"))
        val video=buildList {
            frame(width,height,pixelRatio)?.let(::add)
            codec(videoMime)?.let(::add)
            if(frameRate.isFinite()&&frameRate>0)add("${frameRate.roundToInt()} кадр/с")
            if(bitrate>0)add("${bitrate/1_000} кбит/с")
        }
        add("Видео: "+if(video.isEmpty())"нет данных" else video.joinToString(" · "))
        val audio=buildList {
            codec(audioMime)?.let(::add)
            when(audioChannels){
                1 -> add("моно")
                2 -> add("стерео")
                in 3..Int.MAX_VALUE -> add("$audioChannels кан.")
            }
            if(sampleRate>0){
                val khz=sampleRate/1_000f
                val value=if(sampleRate%1_000==0)(sampleRate/1_000).toString() else String.format(Locale.ROOT,"%.1f",khz)
                add("$value кГц")
            }
        }
        add("Аудио: "+when{
            audio.isNotEmpty()->audio.joinToString(" · ")
            audioDeclared&&!audioSupported->(codec(declaredAudio)?.let{"$it · "}.orEmpty())+"не поддерживается устройством"
            audioDeclared->(codec(declaredAudio)?.let{"$it · "}.orEmpty())+"дорожка не выбрана"
            tracksReady->"дорожка не обнаружена"
            else->"определяется"
        })
        if(bufferMs!=null)add("Буфер: ${bufferMs.coerceAtLeast(0L)/1_000L} с")
    }

    private fun frame(width:Int,height:Int,pixelRatio:Float):String? {
        if(width<=0||height<=0)return null
        val ratio=width.toDouble()/height*(pixelRatio.takeIf{it.isFinite()&&it>0}?:1f)
        val aspect=when{
            abs(ratio-16.0/9)<.035->"16:9"
            abs(ratio-4.0/3)<.03->"4:3"
            abs(ratio-1.0)<.025->"1:1"
            else->null
        }
        return "$width×$height"+(aspect?.let{" ($it)"}.orEmpty())
    }

    private fun codec(mime:String?):String?=when(mime){
        "video/avc"->"H.264"
        "video/hevc"->"HEVC"
        "video/av01"->"AV1"
        "video/x-vnd.on2.vp9"->"VP9"
        "video/mpeg2"->"MPEG-2"
        "audio/mp4a-latm"->"AAC"
        "audio/mpeg"->"MP3"
        "audio/mpeg-L2"->"MP2"
        "audio/ac3"->"AC-3"
        "audio/eac3"->"E-AC-3"
        "audio/opus"->"Opus"
        null->null
        else->mime.substringAfter('/').uppercase(Locale.ROOT).takeIf{it.isNotBlank()}
    }
}