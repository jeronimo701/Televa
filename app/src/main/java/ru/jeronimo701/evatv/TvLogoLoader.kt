package ru.jeronimo701.evatv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Exact playlist/guide URLs only; allows only trusted image redirects and never logs URLs. */
internal object TvLogoLoader {
    private const val maxBytes = 512 * 1024
    @Volatile private var networkAllowed=true
    /** Return true only on the offline→online transition, to re-request visible placeholders. */
    fun setNetworkAllowed(allowed:Boolean):Boolean{
        val unlocked=!networkAllowed&&allowed
        networkAllowed=allowed
        return unlocked
    }
    private val handler = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val failed = LruCache<String, Long>(128)
    private val pending = mutableMapOf<String, MutableList<(Bitmap?) -> Unit>>()
    private val queue = ThreadPoolExecutor(2, 2, 5, TimeUnit.SECONDS, ArrayBlockingQueue(48)).apply {
        allowCoreThreadTimeOut(true)
    }

    /** Callback is always posted to the main thread. A cache miss or unsupported asset yields null. */
    fun load(exact: String?, accept: (Bitmap?) -> Unit) {
        if (exact.isNullOrBlank() || exact.length > 4096) {
            handler.post { accept(null) }
            return
        }
        synchronized(pending) {
            cache.get(exact)?.let { image ->
                handler.post { accept(image) }
                return
            }
            if(!networkAllowed){handler.post{accept(null)};return}
            if ((failed.get(exact) ?: 0L) > SystemClock.elapsedRealtime()) {
                handler.post { accept(null) }
                return
            }
            val waiting = pending[exact]
            if (waiting != null) {
                if (waiting.size < 12) waiting.add(accept) else handler.post { accept(null) }
                return
            }
            pending[exact] = mutableListOf(accept)
        }
        try {
            queue.execute {
                val allowed=networkAllowed
                val bitmap = if(allowed)runCatching { fetch(exact) }.getOrNull() else null
                finish(exact, bitmap, retryLater = allowed)
            }
        } catch (_: RejectedExecutionException) {
            finish(exact, null, retryLater = false)
        }
    }

    private fun finish(exact: String, bitmap: Bitmap?, retryLater: Boolean) {
        val listeners = synchronized(pending) {
            if (bitmap != null) cache.put(exact, bitmap)
            else if (retryLater) failed.put(exact, SystemClock.elapsedRealtime() + 120_000L)
            pending.remove(exact)
        }
        if (listeners != null) handler.post { listeners.forEach { it(bitmap) } }
    }

    private fun fetch(exact: String, depth: Int = 0): Bitmap? {
        if(!networkAllowed)return null
        val uri = URI(exact)
        if (!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) return null
        if (uri.host == null || uri.userInfo != null || uri.fragment != null) return null
        val conn = uri.toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 2_500
        conn.readTimeout = 2_500
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.setRequestProperty("Accept", "image/png,image/webp,image/jpeg,image/gif,image/bmp,image/x-icon")
        try {
            val status = conn.responseCode
            if (status in setOf(301, 302, 303, 307, 308)) {
                if (depth >= 3) return null
                val dest = conn.getHeaderField("Location")?.takeIf { it.length <= 4096 }
                    ?.let { runCatching { uri.resolve(it) }.getOrNull() } ?: return null
                if (!LogoRedirectRules.permitted(uri,dest)) return null
                conn.disconnect()
                return fetch(dest.toString(),depth+1)
            }
            if (status != 200 || conn.contentLength > maxBytes) return null
            val mediaType = conn.contentType?.substringBefore(';')?.trim()
            if (mediaType != null && !mediaType.startsWith("image/", true) &&
                !mediaType.equals("application/octet-stream", true) &&
                !mediaType.equals("binary/octet-stream", true)) return null
            if (mediaType.equals("image/svg+xml", true)) return null
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buffer = ByteArray(4096)
                val deadline = SystemClock.elapsedRealtime() + 3_000
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (SystemClock.elapsedRealtime() >= deadline || out.size() + count > maxBytes) return null
                    out.write(buffer, 0, count)
                }
            }
            val bytes = out.toByteArray()
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            val width = options.outWidth
            val height = options.outHeight
            if (width !in 1..8192 || height !in 1..8192 ||
                options.outMimeType !in setOf("image/png", "image/webp", "image/jpeg", "image/gif", "image/bmp", "image/x-icon")) return null
            var sample = 1
            while (maxOf(width, height) / sample > 384) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } finally {
            conn.disconnect()
        }
    }
}

internal fun tvLogoInitials(name: String): String {
    val clean = name.trim().split(Regex("\\s+"), limit = 12)
        .mapNotNull { word -> word.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() }
        .take(2).joinToString("")
    return clean.ifEmpty { "ТВ" }
}

