package ru.jeronimo701.evatv

import org.junit.Assert.*
import org.junit.Test

class PlaybackStreamInfoTest {
    @Test fun reflectsNonSquarePixelsAndSelectedAudio() {
        val lines=PlaybackStreamInfo.lines("2/3 · Крым HD",720,576,64f/45,"video/avc",
            25f,2_048_000,"audio/mp4a-latm",2,48_000,true,5_300)
        assertEquals("Источник: 2/3 · Крым HD",lines[0])
        assertEquals("Видео: 720×576 (16:9) · H.264 · 25 кадр/с · 2048 кбит/с",lines[1])
        assertEquals("Аудио: AAC · стерео · 48 кГц",lines[2])
        assertEquals("Буфер: 5 с",lines[3])
    }

    @Test fun doesNotClaimNoAudioWhileStartingAndReflectsFourByThree() {
        fun details(ready:Boolean)=PlaybackStreamInfo.lines(null,640,480,1f,null,-1f,-1,null,-1,-1,ready,null)
        assertEquals("Аудио: определяется",details(false)[2])
        assertEquals("Аудио: дорожка не обнаружена",details(true)[2])
        assertEquals("Видео: 640×480 (4:3)",details(true)[1])
    }

    @Test fun distinguishesUnsupportedAudioFromUnselectedAudio() {
        fun details(supported:Boolean)=PlaybackStreamInfo.lines(null,0,0,1f,null,-1f,-1,null,-1,-1,true,null,
            "audio/mpeg-L2",true,supported)
        assertEquals("Аудио: MP2 · не поддерживается устройством",details(false)[2])
        assertEquals("Аудио: MP2 · дорожка не выбрана",details(true)[2])
    }
}