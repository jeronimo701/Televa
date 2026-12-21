package ru.jeronimo701.evatv

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Bounded streaming GET; never stores the probe body or touches the guide updater. */
internal object GuideProbe {
    const val BYTE_LIMIT = 1024 * 1024
    enum class State { BYTES, UNCONFIRMED, WRONG_FORMAT, HTTP_ERROR, TIMEOUT, NO_BYTES, INCOMPLETE, REDIRECT_BLOCKED, NETWORK_ERROR, INVALID_URL }
    data class Result(val state: State, val httpCode: Int? = null, val bytesRead: Int = 0, val ended: Boolean = false)

    fun check(raw: String, open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection }): Result {
        var uri = GuideHttpPolicy.checkedUri(raw) ?: return Result(State.INVALID_URL)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        fun millis(): Int = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtMost(7_000).toInt()
        val buffer = ByteArray(8 * 1024)
        val prefix = ByteArray(256)
        repeat(4) {
            if (Thread.currentThread().isInterrupted || millis() <= 0) return Result(State.TIMEOUT)
            val conn = try { open(uri) } catch (_: IOException) {
                return Result(State.NETWORK_ERROR)
            } catch (_: RuntimeException) {
                return Result(State.NETWORK_ERROR)
            }
            var stream: InputStream? = null
            var status: Int? = null
            var received = 0
            var expected: Long? = null
            try {
                val allowed = millis()
                if (allowed <= 0) return Result(State.TIMEOUT)
                conn.connectTimeout = allowed
                conn.readTimeout = allowed
                conn.useCaches = false
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.setRequestProperty("Range", "bytes=0-${BYTE_LIMIT-1}")
                conn.setRequestProperty("Cache-Control", "no-store")
                conn.setRequestProperty("Accept-Encoding", "identity")
                conn.setRequestProperty("Accept", GuideHttpPolicy.ACCEPT)
                conn.setRequestProperty("Connection", "close")
                conn.setRequestProperty("User-Agent", "Televa XMLTV")
                val code = conn.responseCode
                status = code
                if (code in GuideHttpPolicy.redirects) {
                    uri = GuideHttpPolicy.redirect(uri,conn.getHeaderField("Location"))
                        ?: return Result(State.REDIRECT_BLOCKED,code)
                    return@repeat
                }
                if (code == 204 || code == 205) return Result(State.NO_BYTES,code)
                if (code != 200 && code != 206) return Result(State.HTTP_ERROR,code)
                val media = conn.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (media in setOf("text/html","application/xhtml+xml","application/json","text/json") ||
                    media.endsWith("+json")) return Result(State.WRONG_FORMAT,code)
                val range = conn.getHeaderField("Content-Range")?.let { contentRange.matchEntire(it.trim()) }
                if (code == 206 && range != null && range.groupValues[1] != "0") return Result(State.INCOMPLETE,code)
                expected = if(code==206) range?.groupValues?.get(2)?.toLongOrNull()
                    ?: conn.getHeaderField("Content-Length")?.toLongOrNull()
                    else conn.getHeaderField("Content-Length")?.toLongOrNull()
                val bodyTime = millis()
                if (bodyTime <= 0) return Result(State.TIMEOUT,code)
                conn.readTimeout = bodyTime
                stream = conn.inputStream
                var prefixCount=0
                var eof=false
                var format=State.UNCONFIRMED
                while (received < BYTE_LIMIT) {
                    if (Thread.currentThread().isInterrupted || millis() <= 0)
                        return Result(State.TIMEOUT,code,received)
                    val n=stream.read(buffer,0,minOf(buffer.size,BYTE_LIMIT-received))
                    if(n<0){eof=true;break}
                    if(n==0)continue
                    received+=n
                    if(prefixCount<prefix.size&&format!=State.BYTES){
                        val copy=minOf(prefix.size-prefixCount,n)
                        buffer.copyInto(prefix,prefixCount,0,copy)
                        prefixCount+=copy
                        format=classify(prefix,prefixCount)
                        if(format==State.WRONG_FORMAT)return Result(format,code,received)
                    }
                }
                if(received==0)return Result(State.NO_BYTES,code)
                val declared=expected
                if(eof&&declared!=null&&declared>received.toLong())
                    return Result(State.INCOMPLETE,code,received)
                return Result(format,code,received,ended=eof ||
                    (declared!=null&&declared<=received.toLong()))
            } catch (_: SocketTimeoutException) {
                return Result(State.TIMEOUT,status,received)
            } catch (_: IOException) {
                return Result(if(received>0)State.INCOMPLETE else State.NETWORK_ERROR,status,received)
            } catch (_: RuntimeException) {
                return Result(State.NETWORK_ERROR,status,received)
            } finally {
                conn.disconnect()
                runCatching { stream?.close() }
            }
        }
        return Result(State.REDIRECT_BLOCKED)
    }
    private val contentRange = Regex("""bytes\s+(\d+)-\d+/(\d+|\*)""",RegexOption.IGNORE_CASE)
    private val tvTag = Regex("""<tv(?=[\s>/])""")

    private fun classify(sample:ByteArray,count:Int):State {
        val first=sample[0].toInt() and 255
        if (first==0x1f) return when {
            count==1 -> State.UNCONFIRMED
            sample[1].toInt() and 255 == 0x8b -> State.BYTES
            else -> State.WRONG_FORMAT
        }
        if (first==0xfe || first==0xff) return State.UNCONFIRMED // possible UTF-16 XML
        val prefix=String(sample,0,count,Charsets.UTF_8).trimStart('\uFEFF',' ','\t','\r','\n').lowercase(Locale.ROOT)
        return when {
            prefix.startsWith("<html") || prefix.startsWith("<!doctype html") ||
                prefix.startsWith("{") || prefix.startsWith("[") -> State.WRONG_FORMAT
            tvTag.containsMatchIn(prefix) -> State.BYTES
            prefix.isEmpty() || prefix.startsWith("<") || first==0xef -> State.UNCONFIRMED
            else -> State.WRONG_FORMAT
        }
    }
}
