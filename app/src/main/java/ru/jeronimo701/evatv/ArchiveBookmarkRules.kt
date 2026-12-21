package ru.jeronimo701.evatv

import java.util.Locale

internal object ArchiveBookmarkRules {
    private const val MIN_MS = 5_000L
    private const val MAX_MS = 12L * 60 * 60 * 1000
    private const val TTL_MS = 30L * 24 * 60 * 60 * 1000

    data class Saved(val position: Long, val savedAt: Long)

    fun keyFor(profile:String, channel:String, start:Long, stop:Long):String? {
        if(profile.isBlank()||channel.isBlank()||start<=0||stop<=start)return null
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest("$profile|$channel|$start|$stop".toByteArray(Charsets.UTF_8))
            .take(16).joinToString(""){ "%02x".format(it.toInt() and 0xff) }
    }

    fun canSave(position: Long, duration: Long): Boolean =
        position in MIN_MS..MAX_MS && duration > position &&
            duration - position > (duration / 50).coerceIn(5_000L,30_000L)

    fun encode(position: Long, time: Long) = "$position:$time"

    fun decode(encoded: String?, now: Long): Saved? {
        val parts = encoded?.split(':',limit=3) ?: return null
        if(parts.size!=2)return null
        val position=parts[0].toLongOrNull()?:return null
        val savedAt=parts[1].toLongOrNull()?:return null
        if(position !in MIN_MS..MAX_MS || savedAt<=0 || savedAt>now || now-savedAt>TTL_MS)return null
        return Saved(position,savedAt)
    }

    fun label(position: Long): String {
        val secs=position.coerceAtLeast(0)/1000L
        return if(secs<3600L)String.format(Locale.ROOT,"%02d:%02d",secs/60,secs%60)
            else String.format(Locale.ROOT,"%d:%02d:%02d",secs/3600,secs/60%60,secs%60)
    }
}