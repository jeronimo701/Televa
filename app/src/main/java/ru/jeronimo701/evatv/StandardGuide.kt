package ru.jeronimo701.evatv

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Best-effort programme guide from fixed public Mail.ru and IPTVX channel pages.
 * Call on a worker thread. Never sends a user's playlist URL, credentials or channel name.
 */
object StandardGuide {
    private const val MAX_BYTES = 700_000
    private const val MAX_EVENTS = 300
    private const val CACHE_TTL = 20 * 60 * 1000L
    private const val RETRY_TTL = 90 * 1000L
    private const val CACHE_SIZE = 60
    private val mailId = Regex("[0-9]{1,10}")
    private val iptvxId = Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,95}")
    private val iptvxTokens = Regex(
        """<h3\b[^>]*>([^<]{1,120})</h3\s*>|<span\b[^>]*\bclass\s*=\s*["']prog_time["'][^>]*>\s*(\d{1,2}):(\d{2})\s*</span\s*>|<span\b[^>]*\bclass\s*=\s*["']prog_title[^"']*["'][^>]*>(.{0,600}?)</span\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val guideDay = Regex("""(\d{1,2})\s+(\p{L}+)\s+(\d{4})""")
    private val jsonLd = Regex(
        """<script\b(?=[^>]*\btype\s*=\s*(?:"application/ld\+json"|'application/ld\+json'))[^>]*>(.*?)</script\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val iso = Regex(
        """\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?(?:Z|[+-]\d{2}:\d{2})"""
    )
    private data class Slot(val start: Long, val end: Long, val title: String)
    private data class Entry(val checked: Long, val slots: List<Slot>, val retry: Boolean = false)
    private val cache = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private val inFlight = HashSet<String>()

    fun fetch(channel: TvChannel): List<TvProgramme> {
        val mail = channel.mailId?.takeIf(mailId::matches)
        val week = channel.weekId?.takeIf(iptvxId::matches)
        if (mail == null && week == null) return emptyList()
        val id = (mail ?: "") + "|" + (week ?: "")
        val key = channel.tvgId?.takeIf { it.isNotBlank() } ?: channel.name
        fun result(slots: List<Slot>) = slots.map {
            TvProgramme(channelId = key, startMs = it.start, stopMs = it.end, title = it.title)
        }
        synchronized(cache) {
            val hit = cache[id]
            if (hit != null) {
                val ttl = if (hit.retry || hit.slots.isEmpty()) RETRY_TTL else CACHE_TTL
                if (System.currentTimeMillis() - hit.checked in 0 until ttl) return result(hit.slots)
            }
            if (!inFlight.add(id)) return result(hit?.slots.orEmpty())
        }
        val slots = try {
            val now = System.nanoTime()
            val local = mail?.let { fetchPage(URL("https://tv.mail.ru/moskva/channel/$it/"), now + 3_000_000_000L) }
                ?.let(::parseSlots).orEmpty()
            if (local.any { it.end > System.currentTimeMillis() } || week == null) local
            else fetchPage(URL("https://epg.iptvx.one/id/$week"), now + 6_000_000_000L)
                ?.let(::parseIptvxSlots).orEmpty().ifEmpty { local }
        } catch (e: Error) {
            synchronized(cache) { inFlight.remove(id) }
            throw e
        }
        return synchronized(cache) {
            val now = System.currentTimeMillis()
            val available = slots.ifEmpty {
                cache[id]?.slots.orEmpty().takeIf { it.any { slot -> slot.end > now } }.orEmpty()
            }
            if (!Thread.currentThread().isInterrupted) {
                cache[id] = Entry(now, available, retry = slots.isEmpty())
                if (cache.size > CACHE_SIZE) cache.entries.iterator().run { next(); remove() }
            }
            inFlight.remove(id)
            result(available)
        }
    }

    private fun fetchPage(address: URL, deadline: Long): String? {
        val remaining = (deadline - System.nanoTime()) / 1_000_000L
        if (remaining <= 0L || Thread.currentThread().isInterrupted) return null
        return try {
            val connection = address.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = remaining.coerceAtMost(2_500L).toInt()
                connection.readTimeout = remaining.coerceAtMost(2_500L).toInt()
                connection.setRequestProperty("Accept", "text/html")
                connection.setRequestProperty("User-Agent", "EvaTV/0.1")
                if (connection.responseCode != HttpURLConnection.HTTP_OK ||
                    connection.contentLength > MAX_BYTES) null
                else connection.inputStream.use { readPage(it, deadline) }
            } finally { connection.disconnect() }
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun readPage(input: InputStream, deadlineNs: Long): String? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            if (System.nanoTime() - deadlineNs >= 0L || Thread.currentThread().isInterrupted) return null
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > MAX_BYTES) return null
            out.write(buffer, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    internal fun parseHtml(html: String, channelId: String): List<TvProgramme> =
        parseSlots(html).map {
            TvProgramme(channelId = channelId, startMs = it.start, stopMs = it.end, title = it.title)
        }

    private fun parseSlots(html: String): List<Slot> {
        if (html.length > MAX_BYTES) return emptyList()
        val out = ArrayList<Slot>()
        fun walk(value: Any?, depth: Int) {
            if (depth > 4 || out.size >= MAX_EVENTS) return
            when (value) {
                is JSONArray -> {
                    for (i in 0 until minOf(value.length(), MAX_EVENTS)) walk(value.opt(i), depth + 1)
                }
                is JSONObject -> {
                    if (value.optString("@type") == "Event") {
                        val title = value.optString("name").trim().take(240)
                        val start = utcMillis(value.optString("startDate"))
                        val end = utcMillis(value.optString("endDate"))
                        if (title.isNotBlank() && start != null && end != null &&
                            end - start in 1..172_800_000L) out.add(Slot(start, end, title))
                    } else {
                        walk(value.opt("@graph"), depth + 1)
                    }
                }
            }
        }
        for (match in jsonLd.findAll(html).take(16)) {
            try { walk(JSONTokener(match.groupValues[1].trim()).nextValue(), 0) }
            catch (_: org.json.JSONException) { continue }
        }
        return out.distinctBy { it.start }.sortedBy { it.start }
    }

    internal fun parseIptvxHtml(html: String, channelId: String): List<TvProgramme> =
        parseIptvxSlots(html).map { TvProgramme(channelId, it.start, it.end, it.title) }

    private val moscow = TimeZone.getTimeZone("Europe/Moscow")
    private val monthNames = listOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря"
    )
    private val htmlTags = Regex("<[^>]*>")
    private val htmlEntities = Regex("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|amp|quot|apos|lt|gt|nbsp);")

    private fun parseIptvxSlots(html: String): List<Slot> {
        if (html.length > MAX_BYTES) return emptyList()
        val starts = sortedMapOf<Long, String>()
        var day: Calendar? = null
        var pendingStart: Long? = null
        var lastMinute = -1
        for (token in iptvxTokens.findAll(html).take(MAX_EVENTS * 4)) {
            if (token.groups[1] != null) {
                val parts = guideDay.find(token.groupValues[1])?.groupValues
                val month = parts?.get(2)?.lowercase(Locale.ROOT)?.let(monthNames::indexOf) ?: -1
                day = if (parts != null && month >= 0) {
                    val y = parts[3].toInt()
                    val d = parts[1].toInt()
                    runCatching {
                        Calendar.getInstance(moscow).apply {
                            clear()
                            isLenient = false
                            set(y, month, d)
                            timeInMillis
                        }
                    }.getOrNull()
                } else null
                lastMinute = -1
                pendingStart = null
                continue
            }
            if (token.groups[2] != null) {
                pendingStart = null
                val hh = token.groupValues[2].toInt()
                val mm = token.groupValues[3].toInt()
                val date = day ?: continue
                if (hh !in 0..23 || mm !in 0..59) continue
                val minute = hh * 60 + mm
                if (lastMinute > minute) date.add(Calendar.DAY_OF_MONTH, 1)
                lastMinute = minute
                pendingStart = date.timeInMillis + minute * 60_000L
                continue
            }
            val time = pendingStart ?: continue
            pendingStart = null
            val title = htmlEntities.replace(token.groupValues[4].replace(htmlTags, "")) { match ->
                when (val entity = match.groupValues[1]) {
                    "amp" -> "&"; "apos" -> "'"; "quot" -> 34.toChar().toString(); "lt" -> "<"; "gt" -> ">"; "nbsp" -> " "
                    else -> {
                        val point = if (entity.startsWith("#x")) entity.drop(2).toIntOrNull(16)
                            else entity.drop(1).toIntOrNull()
                        point?.takeIf { Character.isValidCodePoint(it) && it !in 0xD800..0xDFFF }
                            ?.let { String(Character.toChars(it)) } ?: match.value
                    }
                }
            }.trim().take(240)
            if (title.isNotEmpty()) starts.putIfAbsent(time, title)
            if (starts.size >= MAX_EVENTS) break
        }
        val programmes = starts.entries.toList()
        return programmes.mapIndexed { index, item ->
            val next = programmes.getOrNull(index + 1)?.key
            Slot(item.key, next?.takeIf { it - item.key in 1..10_800_000L } ?: (item.key + 3_600_000L), item.value)
        }
    }

    private fun utcMillis(s: String): Long? {
        if (!iso.matches(s)) return null
        // Drop sub-second digits when present; both dates still use their explicit timezone offsets.
        val normalized = if (s.length > 19 && s[19] == '.') {
            s.take(19) + s.drop(20).dropWhile(Char::isDigit)
        } else s
        return try {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
            format.isLenient = false
            format.timeZone = TimeZone.getTimeZone("UTC")
            val pos = ParsePosition(0)
            format.parse(normalized, pos)?.takeIf { pos.index == normalized.length }?.time
        } catch (_: IllegalArgumentException) { null }
    }
}
