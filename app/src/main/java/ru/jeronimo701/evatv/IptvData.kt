package ru.jeronimo701.evatv

import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.text.Normalizer
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

data class TvPlaylist(val channels: List<TvChannel>, val guideUrls: List<String> = emptyList())

data class TvChannel(
    val name: String,
    val group: String = "Другие",
    val tvgId: String? = null,
    val logo: String? = null,
    val urls: List<String>,
    val tvgName: String? = null,
    val catchupMode: String? = null,
    val catchupSource: String? = null,
    val catchupDays: Int? = null,
    val hls: Boolean = false,
    val mailId: String? = null,
    val weekId: String? = null,
    val streamMetadata: Map<String, TvStreamMetadata> = emptyMap(),
)

data class TvStreamMetadata(
    val tvgId: String?,
    val weekId: String?,
    val mailId: String?,
    val catchupMode: String?,
    val catchupSource: String?,
    val catchupDays: Int?,
    val hls: Boolean,
    val title: String? = null,
)

data class TvProgramme(
    val channelId: String,
    val startMs: Long,
    val stopMs: Long,
    val title: String,
    val channelNames: List<String> = emptyList(),
    val catchupId: String? = null,
    val description: String? = null,
    val channelLogo: String? = null,
)

object IptvData {
    private const val MAX_PLAYLIST_CHARS = 12 * 1024 * 1024
    private const val MAX_PLAYLIST_CHANNELS = 15_000
    private const val MAX_URLS_PER_CHANNEL = 12
    private const val MAX_M3U_LINE = 32_768
    private const val MAX_GUIDE_COMPRESSED = 64L * 1024 * 1024
    private const val MAX_GUIDE_BYTES = 512L * 1024 * 1024
    private const val MAX_PROGRAMMES = 150_000
    private const val MAX_RETAINED_GUIDE_CHARS = 8_000_000
    private const val MAX_GUIDE_CHANNELS = 20_000
    private const val MAX_XML_TEXT = 2_000
    private const val PROLOG_BYTES = 16_384
    private const val DAY_MS = 86_400_000L
    private val attr = Regex("""(?:^|\s)([A-Za-z0-9_-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))""")
    private val idForBundledLogo = Regex("""[\p{L}\p{N}_.-]{1,120}""")
    private val safeDoctype = Regex("""<!DOCTYPE\s+tv(?:\s+(?:SYSTEM\s+(?:"[^"\r\n<>\[\]]*"|'[^'\r\n<>\[\]]*')|PUBLIC\s+(?:"[^"\r\n<>\[\]]*"|'[^'\r\n<>\[\]]*')\s+(?:"[^"\r\n<>\[\]]*"|'[^'\r\n<>\[\]]*')))?\s*>""")
    private val xmltvDate = Regex("""^(\d{12}(?:\d{2})?)(?:\s*(Z|UTC|GMT|[+-]\d{2}:?\d{2}))?$""", RegexOption.IGNORE_CASE)
    private val placeholder = Regex("""\$?\{([^\{\}]{1,60})\}""")
    private val utc = TimeZone.getTimeZone("UTC")

    private fun attributes(value: String): Map<String, String> = attr.findAll(value).associate {
        it.groupValues[1].lowercase(Locale.ROOT) to (it.groups[2]?.value ?: it.groups[3]?.value ?: it.groupValues[4])
    }

    private fun unquotedComma(text: String): Int {
        var quote: Char? = null
        var preceding = '\u0000'
        for (i in text.indices) {
            val c = text[i]
            if (c == quote) quote = null
            else if (quote == null) {
                if (c == ',') return i
                // Quotes only start attribute values, not apostrophes in free text.
                if ((c == '"' || c == '\'') && preceding == '=') quote = c
            }
            if (!c.isWhitespace()) preceding = c
        }
        return -1
    }

    private fun httpUrl(raw: String?, base: String? = null): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 8192 } ?: return null
        if (value.any { it <= ' ' || it == '\\' || it == '|' }) return null
        return try {
            val incoming = URI(value)
            val uri = if (incoming.isAbsolute) incoming else base?.let { URI(it).resolve(incoming) } ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            if ((scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty() &&
                uri.rawUserInfo == null && (uri.port == -1 || uri.port in 1..65535)
            ) uri.toASCIIString() else null
        } catch (_: Exception) {
            null
        }
    }

    fun parsePlaylist(text: String, base: String? = null): TvPlaylist {
        require(text.length <= MAX_PLAYLIST_CHARS) { "Плейлист слишком большой" }
        val origin = httpUrl(base)
        val channels = ArrayList<TvChannel>()
        val guides = linkedSetOf<String>()
        val urls = linkedSetOf<String>()
        var headerSeen = false
        var info: Map<String, String>? = null
        var title = ""
        var group: String? = null
        fun emit() {
            val a = info ?: return
            if (title.isBlank() || urls.isEmpty()) return
            require(channels.size < MAX_PLAYLIST_CHANNELS) { "Слишком много каналов" }
            val explicitMode = (a["catchup"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: a["catchup-type"]?.trim()?.takeIf { it.isNotEmpty() })?.lowercase(Locale.ROOT)?.take(24)
            val explicitSource = a["catchup-source"]?.trim()?.takeIf { it.isNotEmpty() }
            val legacyDays = if (explicitMode == null && explicitSource == null) {
                a["timeshift"]?.trim()?.toIntOrNull()?.takeIf { it in 1..365 }
                    ?: a["tvg-rec"]?.trim()?.toIntOrNull()?.takeIf { it in 1..365 }
            } else null
            val logo = httpUrl(a["tvg-logo"], origin) ?: a["x-logo"]
                ?.takeIf { it.matches(idForBundledLogo) && it != "." && it != ".." }
                ?.let { id -> httpUrl("logos/$id.png", origin) }
            val days = a["catchup-days"]?.toIntOrNull()?.takeIf { it in 0..365 } ?: legacyDays
            channels += TvChannel(
                name = title.take(256),
                group = (a["group-title"]?.trim()?.takeIf { it.isNotEmpty() } ?: group ?: "Другие").take(160),
                tvgId = a["tvg-id"]?.trim()?.takeIf { it.isNotEmpty() }?.take(256),
                logo = logo,
                urls = urls.toList(),
                tvgName = a["tvg-name"]?.trim()?.takeIf { it.isNotEmpty() }?.take(256),
                catchupMode = explicitMode ?: if (legacyDays != null) "shift" else null,
                catchupSource = explicitSource?.takeIf { it.length <= 8192 },
                catchupDays = days,
                hls = a["x-hls"] == "1",
                mailId = a["x-mailru"]?.trim()?.takeIf { it.isNotEmpty() }?.take(256),
                weekId = a["x-epg"]?.trim()?.takeIf { it.isNotEmpty() }?.take(256),
            )
        }
        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            require(raw.length <= MAX_M3U_LINE) { "Слишком длинная строка плейлиста" }
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-", ignoreCase = true) ->
                    throw IllegalArgumentException("Это поток HLS, а не список телеканалов")
                !headerSeen && line.startsWith("#EXTM3U", ignoreCase = true) -> {
                    headerSeen = true
                    val a = attributes(line)
                    for (key in listOf("x-tvg-url", "url-tvg", "tvg-url")) {
                        a[key]?.split(',')?.take(12)?.mapNotNull { httpUrl(it, origin) }?.let(guides::addAll)
                    }
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    emit()
                    urls.clear()
                    group = null
                    val comma = unquotedComma(line)
                    info = if (comma >= 0) attributes(line.substring(0, comma)) else null
                    title = if (comma >= 0) line.substring(comma + 1).trim() else ""
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) && info != null ->
                    group = line.substringAfter(':').trim().takeIf { it.isNotEmpty() }
                line.isEmpty() || line[0] == '#' || info == null -> Unit
                urls.size < MAX_URLS_PER_CHANNEL -> httpUrl(line, origin)?.let(urls::add)
            }
        }
        emit()
        return TvPlaylist(channels.toList(), guides.toList())
    }

    private class Limited(input: InputStream, private val max: Long) : FilterInputStream(input) {
        private var readCount = 0L
        private fun add(count: Long) {
            if (count > 0) readCount += count
            if (readCount > max) throw IOException("Телепрограмма слишком большая")
        }
        override fun read(): Int = super.read().also { if (it >= 0) add(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { add(it.toLong()) }
        override fun skip(n: Long): Long = super.skip(n).also { add(it) }
        override fun markSupported() = false
        override fun reset(): Unit = throw IOException("Reset not supported")
    }

    /**
     * XMLTV providers commonly include <!DOCTYPE tv SYSTEM "xmltv.dtd">.
     * Drop an ordinary declaration without loading it. Reject all other DTDs in SAX.
     * We use a one-to-one byte view, so XML text encoding/BOM remains unchanged.
     */
    private fun withoutOrdinaryDoctype(stream: InputStream): PushbackInputStream {
        val wrapped = PushbackInputStream(stream, PROLOG_BYTES)
        val prefix = ByteArray(PROLOG_BYTES)
        var used = 0
        while (used < prefix.size) {
            val count = wrapped.read(prefix, used, prefix.size - used)
            if (count <= 0) break
            used += count
        }
        val prefixText = String(prefix, 0, used, StandardCharsets.ISO_8859_1)
        val changed = safeDoctype.replace(prefixText, "")
        wrapped.unread(changed.toByteArray(StandardCharsets.ISO_8859_1))
        return wrapped
    }

    /** Read XMLTV or XMLTV.gz; consumes/closes the supplied stream. */
    /** Keep ID or display-name matches overlapping [fromMs, toMs). Empty filters mean all channels. */
    fun parseGuide(
        input: InputStream,
        channelIds: Set<String> = emptySet(),
        fromMs: Long = Long.MIN_VALUE,
        toMs: Long = Long.MAX_VALUE,
        channelNames: Set<String> = emptySet(),
        onChannels: ((List<GuideLogoChannel>) -> Unit)? = null,
        onProgramme: ((TvProgramme) -> Unit)? = null,
    ): List<TvProgramme> = input.use { original ->
        require(fromMs < toMs) { "Invalid TV guide time window" }
        val packed = BufferedInputStream(original)
        packed.mark(2)
        val gzip = packed.read() == 0x1f && packed.read() == 0x8b
        packed.reset()
        val decoded = if (gzip) GZIPInputStream(Limited(packed, MAX_GUIDE_COMPRESSED)) else packed
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        }
        val reader = factory.newSAXParser().xmlReader
        for (feature in listOf(
            "http://xml.org/sax/features/external-general-entities",
            "http://xml.org/sax/features/external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd",
        )) runCatching { reader.setFeature(feature, false) }
        val handler = GuideHandler(channelIds, fromMs, toMs, channelNames, onChannels, onProgramme)
        val dtdDisabled = runCatching {
            reader.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            reader.getFeature("http://apache.org/xml/features/disallow-doctype-decl")
        }.getOrDefault(false)
        val observesDtd = runCatching {
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
        }.isSuccess
        check(dtdDisabled || observesDtd) { "XML parser does not provide safe DTD handling" }
        reader.entityResolver = handler
        reader.contentHandler = handler
        reader.errorHandler = handler
        withoutOrdinaryDoctype(Limited(decoded, MAX_GUIDE_BYTES)).use { safe ->
            reader.parse(InputSource(safe))
        }
        handler.completeChannels()
        handler.finish()
    }

    private class GuideHandler(
        private val channelIds: Set<String>,
        private val fromMs: Long,
        private val toMs: Long,
        channelNames: Set<String>,
        private val onChannels: ((List<GuideLogoChannel>) -> Unit)?,
        private val onProgramme: ((TvProgramme) -> Unit)?,
    ) : DefaultHandler2() {
        private var retainedChars = 0

        private fun retainChars(count: Int) {
            retainedChars += count
            if (retainedChars > MAX_RETAINED_GUIDE_CHARS) {
                throw SAXException("Too much TV guide data retained; narrow the channel or time filter")
            }
        }

        private val wantedNames = channelNames.flatMap(::guideAliases).toHashSet()
        private val noChannelFilter = channelIds.isEmpty() && channelNames.isEmpty()
        private val entryAliases = ArrayList<String>(12)
        private var entryMatches = false

        private fun validId(value: String?): String? =
            value?.takeIf { it.isNotBlank() && it.length <= 256 }

        private fun matchedId(value: String?): String? =
            validId(value)?.takeIf { noChannelFilter || it in channelIds || it in names }
        private val listing = ArrayList<TvProgramme>()
        private val names = HashMap<String, MutableList<String>>()
        private val logos = HashMap<String, String>()
        private var dirtyChannels=false
        // XMLTV normally lists channel elements before programme elements.
        // Publish only complete validated metadata, once per section, not every channel.
        fun completeChannels(){publishChannels()}
        private fun publishChannels(){
            if(!dirtyChannels||onChannels==null)return
            dirtyChannels=false
            val all=(names.keys+logos.keys).distinct()
            // Bound the preview independently of the persistent guide parser.
            if(all.size>12_000)return
            val items=all.map{id->GuideLogoChannel(id,names[id]?.toList().orEmpty(),logos[id])}
            if(items.sumOf{it.id.length+(it.logo?.length?:0)+it.names.sumOf(String::length)}<=2_000_000)
                onChannels.invoke(items)
        }
        private val dateParser = SimpleDateFormat("yyyyMMddHHmmssZ", Locale.ROOT).apply {
            isLenient = false
            timeZone = utc
        }
        private var depth = 0
        private var sawTv = false
        private var entryChannel: String? = null
        private var entryLogo: String? = null
        private var programmeChannel: String? = null
        private var start: Long? = null
        private var stop: Long? = null
        private var archiveId: String? = null
        private var title: String? = null
        private var description: String? = null
        private var capture: StringBuilder? = null
        private var captureTag = ""

        private fun date(value: String?): Long? {
            val parts = xmltvDate.matchEntire(value?.trim() ?: return null) ?: return null
            val raw = parts.groupValues[1].padEnd(14, '0')
            val zone = parts.groupValues[2].uppercase(Locale.ROOT).replace(":", "")
            val fixed = raw + if (zone.isEmpty() || zone in setOf("Z", "UTC", "GMT")) "+0000" else zone
            val pos = ParsePosition(0)
            return dateParser.parse(fixed, pos)?.takeIf { pos.index == fixed.length }?.time
        }

        private fun tag(localName: String?, qualifiedName: String?) =
            localName?.takeIf { it.isNotEmpty() } ?: qualifiedName.orEmpty()

        override fun startDTD(name: String?, publicId: String?, systemId: String?) {
            throw SAXException("DTD not allowed in TV guide")
        }

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
            throw SAXException("External entities not allowed in TV guide")
        }

        override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource {
            throw SAXException("External entities not allowed in TV guide")
        }

        override fun getExternalSubset(name: String?, baseURI: String?): InputSource? = null

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val tag = tag(localName, qName)
            depth++
            if (depth > 48 || attributes.length > 64) throw SAXException("Malformed TV guide")
            if (depth == 1) {
                if (tag != "tv") throw SAXException("Expected XMLTV root element")
                sawTv = true
            } else if (depth == 2) {
                when (tag) {
                    "channel" -> {
                        val id = validId(attributes.getValue("id"))
                        entryChannel = id?.takeIf { noChannelFilter || it in channelIds || wantedNames.isNotEmpty() }
                        entryMatches = noChannelFilter || entryChannel in channelIds
                        entryLogo = null
                        entryAliases.clear()
                    }
                    "programme" -> {
                        publishChannels()
                        programmeChannel = matchedId(attributes.getValue("channel"))
                        if (programmeChannel != null) {
                            val begins = date(attributes.getValue("start"))
                            val ends = if (begins != null && begins < toMs) date(attributes.getValue("stop")) else null
                            if (begins == null || ends == null || ends <= begins || ends <= fromMs) {
                                programmeChannel = null
                            } else {
                                start = begins
                                stop = ends
                                archiveId = attributes.getValue("catchup-id")?.takeIf { it.isNotBlank() && it.length <= 256 }
                            }
                        }
                    }
                }
            } else if (depth == 3 && tag == "icon" && entryChannel != null && entryLogo == null) {
                val url = attributes.getValue("src")
                if (url != null && url.length <= 2048) {
                    entryLogo = runCatching { URI(url.trim()) }.getOrNull()?.takeIf {
                        (it.scheme.equals("https", true) || it.scheme.equals("http", true)) &&
                            !it.host.isNullOrBlank() && it.userInfo == null && it.fragment == null
                    }?.toString()
                }
            } else if (depth == 3 && (
                    (tag == "display-name" && entryChannel != null) ||
                    (tag == "title" && programmeChannel != null && title == null) ||
                    (tag == "desc" && programmeChannel != null && description == null)
                )
            ) {
                captureTag = tag
                capture = StringBuilder()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            val out = capture ?: return
            val cap = if (captureTag == "desc") 900 else MAX_XML_TEXT
            val keep = minOf(length, cap - out.length)
            if (keep > 0) out.append(ch, start, keep)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val tag = tag(localName, qName)
            if (depth == 3 && tag == captureTag) {
                val value = capture?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                if (value != null && tag == "display-name") {
                    if (entryChannel != null) {
                        val matchesName = wantedNames.isNotEmpty() && guideAliases(value).any { it in wantedNames }
                        if (matchesName) entryMatches = true
                        if (value !in entryAliases) {
                            if (entryAliases.size < 12) entryAliases.add(value)
                            else if (matchesName && entryAliases.none { alias -> guideAliases(alias).any { it in wantedNames } }) {
                                entryAliases[entryAliases.lastIndex] = value
                            }
                        }
                    }
                } else if (value != null && tag == "title") title = value
                else if (value != null && tag == "desc") description = value
                capture = null
                captureTag = ""
            }
            if (depth == 2 && tag == "channel") {
                val id = entryChannel
                if (id != null && entryMatches && entryAliases.isNotEmpty()) {
                    if (!names.containsKey(id) && names.size >= MAX_GUIDE_CHANNELS) {
                        throw SAXException("Too many TV guide channels")
                    }
                    val aliases = names.getOrPut(id) { ArrayList() }
                    for (value in entryAliases) {
                        if (aliases.size == 12) break
                        if (value !in aliases) {
                            retainChars(value.length + if (aliases.isEmpty()) id.length else 0)
                            aliases.add(value)
                        }
                    }
                }
                val icon = entryLogo
                if (id != null && entryMatches && icon != null && id !in logos) {
                    if (logos.size >= MAX_GUIDE_CHANNELS) throw SAXException("Too many TV guide channel logos")
                    retainChars(id.length + icon.length)
                    logos[id] = icon
                }
                if(id!=null&&entryMatches&&(id in names||id in logos))dirtyChannels=true
                entryChannel = null
                entryLogo = null
                entryAliases.clear()
            }
            if (depth == 2 && tag == "programme") {
                val id = programmeChannel
                val from = start
                val to = stop
                val itemTitle = title
                if (id != null && from != null && to != null && to > from && itemTitle != null) {
                    if (onProgramme != null) {
                        onProgramme(TvProgramme(id, from, to, itemTitle, names[id]?.toList().orEmpty(), archiveId, description, logos[id]))
                    } else {
                        if (listing.size >= MAX_PROGRAMMES) {
                            throw SAXException("Too many TV programmes retained; narrow the channel or time filter")
                        }
                        retainChars(id.length + itemTitle.length + (archiveId?.length ?: 0) + (description?.length ?: 0))
                        listing += TvProgramme(id, from, to, itemTitle, catchupId = archiveId, description = description)
                    }
                }
                programmeChannel = null
                start = null
                stop = null
                title = null
                description = null
                archiveId = null
            }
            depth--
        }

        fun finish(): List<TvProgramme> {
            check(sawTv) { "Not an XMLTV document" }
            if (onProgramme != null) return emptyList()
            val immutableNames = names.mapValues { it.value.toList() }
            for (i in listing.indices) {
                val programme = listing[i]
                val aliases = immutableNames[programme.channelId]
                val logo = logos[programme.channelId]
                if (aliases != null || logo != null) listing[i] = programme.copy(channelNames = aliases.orEmpty(), channelLogo = logo)
            }
            return listing
        }
    }

    fun guideNameKey(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .replace(Regex("""[^\p{L}\p{N}]"""), "")


    private val qualitySuffix = Regex(
        """(?i)(?:[\s._-]+(?:4k|uhd|fhd|hd|sd|[0-9]{3,4}p)|\s*[\[(](?:4k|uhd|fhd|hd|sd|[0-9]{3,4}p)[\])])$"""
    )
    private val guideArchiveSuffix = Regex("""(?:\s*\(\s*архив\s*\)|\s*\[\s*архив\s*\]|\s+архив)$""")

    fun guideBaseNameKey(name: String): String {
        var current = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()
        while (true) {
            val stripped = qualitySuffix.replace(guideArchiveSuffix.replace(current, "").trimEnd(), "").trimEnd()
            if (stripped.isEmpty() || stripped == current) return guideNameKey(current)
            current = stripped
        }
    }

    fun guideAliases(name: String): List<String> =
        listOf(guideNameKey(name), guideBaseNameKey(name)).filter(String::isNotEmpty).distinct()

    private val rigSuffix = Regex("""(?i)[\s._-]+rig$""")
    private val channelNameWhitespace = Regex("""\s+""")

    val DEFAULT_EXTRA_MERGE_SUFFIXES: Set<String> get() = setOf("hd", "orig")
    private const val MAX_MERGE_SUFFIX_CHARS = 512
    private const val MAX_MERGE_SUFFIXES = 24
    private val mergeSuffixSeparator = Regex("""[,;\s]+""")
    private val validMergeSuffix = Regex("""\p{L}[\p{L}\p{N}-]{0,23}""")
    private val remainingQualitySuffix = Regex(
        """(?:[\s._-]+(?:4k|uhd|fhd|sd|[0-9]{3,4}p)|\s*[\[(](?:4k|uhd|fhd|sd|[0-9]{3,4}p)[\])])$"""
    )
    private val trailingMergeToken = Regex("""(?:\s+([\p{L}\p{N}-]+)|\s*\(([\p{L}\p{N}-]+)\)|\s*\[([\p{L}\p{N}-]+)\])$""")

    fun parseMergeSuffixes(text: String): Set<String> {
        val bounded = if (text.length <= MAX_MERGE_SUFFIX_CHARS) text
            else text.take(MAX_MERGE_SUFFIX_CHARS).substringBeforeLastMergeSeparator()
        return mergeSuffixSeparator.splitToSequence(bounded).mapNotNull(::safeMergeSuffix)
            .distinct().take(MAX_MERGE_SUFFIXES).toCollection(linkedSetOf())
    }

    private fun String.substringBeforeLastMergeSeparator(): String =
        take((indexOfLast { it == ',' || it == ';' || it.isWhitespace() }).coerceAtLeast(0))

    private fun safeMergeSuffix(value: String): String? {
        if (value.length > 24) return null
        return Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .takeIf { validMergeSuffix.matches(it) }
    }

    private data class MergeName(val base: String, val explicitlyTagged: Boolean)

    /**
     * Combine named stream variants without conflating groups, regions or time shifts.
     * Quality-only suffixes and legacy RIG remain conservative about conflicting IDs.
     * Explicit tags can cross IDs only when there is one exact base/group candidate.
     */
    fun mergeChannels(
        channels: List<TvChannel>,
        extraSuffixes: Set<String> = DEFAULT_EXTRA_MERGE_SUFFIXES,
    ): List<TvChannel> {
        fun key(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .trim().lowercase(Locale.ROOT).replace(channelNameWhitespace, " ")
        val suffixes = extraSuffixes.asSequence().take(MAX_MERGE_SUFFIXES)
            .mapNotNull(::safeMergeSuffix).toSet()
        val quality = if ("hd" in suffixes) qualitySuffix else remainingQualitySuffix
        fun mergeName(normalized: String): MergeName {
            var result = normalized
            var explicitlyTagged = false
            while (true) {
                val conventional = quality.replace(guideArchiveSuffix.replace(result, "").trimEnd(), "").trimEnd()
                if (conventional.isNotEmpty() && conventional != result) {
                    result = conventional
                    continue
                }
                val trailing = trailingMergeToken.find(result) ?: return MergeName(result, explicitlyTagged)
                val token = trailing.groupValues.drop(1).firstOrNull(String::isNotEmpty)
                val stripped = result.take(trailing.range.first).trimEnd()
                if (token !in suffixes || stripped.isEmpty()) return MergeName(result, explicitlyTagged)
                explicitlyTagged = true
                result = stripped
            }
        }
        fun archiveRank(stream: TvStreamMetadata): Int {
            if (stream.catchupDays == 0) return 0
            return when {
                stream.catchupMode in setOf(null, "default", "append", "shift", "siptv") &&
                    !stream.catchupSource.isNullOrBlank() -> 2
                stream.catchupMode in setOf("shift", "siptv") -> 1
                else -> 0
            }
        }
        fun id(c: TvChannel) = c.tvgId?.takeIf(String::isNotBlank) ?: c.weekId?.takeIf(String::isNotBlank)
        fun conflict(a: String?, b: String?) = !a.isNullOrBlank() && !b.isNullOrBlank() && a != b
        fun metadata(c: TvChannel, url: String) = c.streamMetadata[url]
            ?: TvStreamMetadata(c.tvgId, c.weekId, c.mailId, c.catchupMode, c.catchupSource, c.catchupDays, c.hls, c.name)

        val result = ArrayList<TvChannel>()
        val firstPositions = ArrayList<Int>()
        val byName = HashMap<Pair<String, String>, MutableList<Int>>()
        val byId = HashMap<Triple<String, String, String>, MutableList<Int>>()
        val fullNames = channels.map { key(it.name) }
        val names = fullNames.map(::mergeName)
        val ambiguousTaggedNames = channels.indices.asSequence().filter { names[it].explicitlyTagged }
            .groupBy { key(channels[it].group) to fullNames[it] }.filterValues { indices ->
                indices.mapNotNull { channels[it].tvgId?.takeIf(String::isNotBlank) }.distinct().size > 1 ||
                    indices.mapNotNull { channels[it].weekId?.takeIf(String::isNotBlank) }.distinct().size > 1
            }.keys
        // Bucket ordinary names first. A tagged stream cannot become a bridge between
        // channels with conflicting IDs or override the ordinary channel's identity.
        val inputOrder = channels.indices.partition { !names[it].explicitlyTagged }
        for (position in inputOrder.first + inputOrder.second) {
            val incoming = channels[position]
            val group = key(incoming.group)
            val (bare, tagged) = names[position]
            val rigless = rigSuffix.replace(bare, "")
            val id = id(incoming)
            val exactCandidates = byName[group to bare].orEmpty()
            val exactIndices = exactCandidates.toHashSet()
            val candidates = (exactCandidates +
                (id?.let { byId[Triple(group, rigless, it)] }.orEmpty())).distinct().sorted()
            val matches = candidates.filter { i ->
                val old = result[i]
                !conflict(old.tvgId, incoming.tvgId) && !conflict(old.weekId, incoming.weekId) &&
                    (i in exactIndices || (id != null && id(old) == id))
            }
            val strict = matches.firstOrNull().takeUnless {
                val ids = matches.mapNotNull { id(result[it]) }.distinct()
                (id == null && ids.size > 1) || (tagged && matches.size > 1)
            }
            val index = strict ?: exactCandidates.singleOrNull()?.takeIf { i ->
                tagged && (group to fullNames[position]) !in ambiguousTaggedNames &&
                    key(result[i].name) != fullNames[position]
            }
            if (index == null) {
                val n = result.size
                result += incoming.copy(urls = incoming.urls.distinct())
                firstPositions += position
                byName.getOrPut(group to bare) { ArrayList() }.add(n)
                if (id != null) byId.getOrPut(Triple(group, rigless, id)) { ArrayList() }.add(n)
            } else {
                firstPositions[index] = minOf(firstPositions[index], position)
                val old = result[index]
                val streams = LinkedHashMap<String, TvStreamMetadata>()
                for (url in old.urls) streams[url] = metadata(old, url)
                for (url in incoming.urls) {
                    val candidate = metadata(incoming, url)
                    val current = streams[url]
                    if (current == null || archiveRank(candidate) > archiveRank(current)) {
                        streams[url] = if (current == null) candidate else candidate.copy(
                            tvgId = candidate.tvgId ?: current.tvgId,
                            weekId = candidate.weekId ?: current.weekId,
                            mailId = candidate.mailId ?: current.mailId,
                            hls = candidate.hls || current.hls,
                            title = candidate.title ?: current.title,
                        )
                    }
                }
                result[index] = old.copy(
                    tvgId = old.tvgId ?: incoming.tvgId,
                    weekId = old.weekId ?: incoming.weekId,
                    mailId = old.mailId ?: incoming.mailId,
                    tvgName = old.tvgName ?: incoming.tvgName,
                    logo = old.logo ?: incoming.logo,
                    urls = streams.keys.toList(),
                    streamMetadata = streams,
                )
                id(result[index])?.let {
                    val indices = byId.getOrPut(Triple(group, rigless, it)) { ArrayList() }
                    if (index !in indices) indices.add(index)
                }
                val indices = byName.getOrPut(group to bare) { ArrayList() }
                if (index !in indices) indices.add(index)
            }
        }
        return result.indices.sortedBy { firstPositions[it] }.map(result::get)
    }


    fun programmesFor(channel: TvChannel, guide: List<TvProgramme>): List<TvProgramme> {
        val names = listOfNotNull(channel.name, channel.tvgName)
        val exact = names.map(::guideNameKey).filter(String::isNotEmpty).toSet()
        val base = names.map(::guideBaseNameKey).filter(String::isNotEmpty).toSet()
        val ids = listOfNotNull(channel.tvgId, channel.weekId).filter(String::isNotBlank)
        fun matchingIds(keys: Set<String>, canonical: Boolean): List<String> {
            val byId = linkedSetOf<String>()
            for (p in guide) {
                val aliases = p.channelNames + p.channelId
                if (aliases.any { (if (canonical) guideBaseNameKey(it) else guideNameKey(it)) in keys }) byId.add(p.channelId)
                if (byId.size > 1) break
            }
            return byId.toList()
        }
        val direct = ids.firstOrNull { id -> guide.any { it.channelId == id } }
        val chosen = direct ?: when (val exactHits = matchingIds(exact, false)) {
            emptyList<String>() -> {
                // Prefer an ordinary channel over an unlabelled choice between multiple variants.
                val baseExact = matchingIds(base, false)
                if (baseExact.isEmpty()) matchingIds(base, true).singleOrNull() else baseExact.singleOrNull()
            }
            else -> exactHits.singleOrNull()
        }
        val matched = if (chosen == null) emptyList() else guide.filter { it.channelId == chosen }
        return matched.distinctBy { Triple(it.startMs, it.stopMs, it.title) }.sortedBy { it.startMs }
    }

    /**
     * Create an archive URI only for an already aired programme and an explicitly supported mode.
     * Plain HLS, legacy specs without timeshift/metadata, and arbitrary resolver types do not imply archive.
     */
    fun streamLabel(c: TvChannel, i: Int): String {
        val title = c.urls.getOrNull(i)?.let { c.streamMetadata[it]?.title }?.takeIf { it.isNotBlank() }
            ?: c.name.takeIf { c.urls.size == 1 }
            ?: "Поток ${i + 1}"
        return if (c.urls.count { c.streamMetadata[it]?.title == title } > 1) "$title · ${i + 1}" else title
    }

    /** Build a local sample only: the badge reflects a compatible archive declaration, not a network probe. */
    fun advertisesArchive(c:TvChannel,now:Long):Boolean {
        if(now<3_600_000L)return false
        return c.urls.indices.any { index ->
            val meta=c.streamMetadata[c.urls[index]]
            val id=(if(meta!=null)meta.tvgId else c.tvgId).orEmpty()
            val sample=TvProgramme(id,now-3_600_000L,now-1_800_000L,"",catchupId="example")
            archiveUrl(c,sample,now,index)!=null
        }
    }

    /** Hour blocks are safe only for explicitly retained, time-addressable streams.
     * Do not invent programme ID values or unknown archive depth. */
    fun timeArchiveRetentionDays(c:TvChannel,index:Int):Int?{
        if(c.urls.getOrNull(index)?.let(::httpUrl)==null)return null
        val stream=c.streamMetadata[c.urls[index]]
        val days=(if(stream!=null)stream.catchupDays else c.catchupDays)?.takeIf{it in 1..365}?:return null
        val mode=(if(stream!=null)stream.catchupMode else c.catchupMode)?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if(mode !in setOf("","default","append","shift","siptv"))return null
        val template=(if(stream!=null)stream.catchupSource else c.catchupSource)
            ?:if(mode in setOf("shift","siptv"))"?utc={utc}&lutc={lutc}" else return null
        val tokens=placeholder.findAll(template).map{it.groupValues[1].substringBefore(':')}.toSet()
        if("catchup-id" in tokens||tokens.none{it in setOf("utc","start","offset","Y","m","d","H","M","S")})return null
        return days
    }

    fun archiveSources(c: TvChannel, p: TvProgramme, now: Long, allowInProgress: Boolean = false): List<Pair<String, Int>> =
        c.urls.indices.mapNotNull { i -> archiveUrl(c, p, now, i, allowScheduleAlias = true, allowInProgress = allowInProgress)?.let { it to i } }
            .distinctBy { it.first }

    fun archiveUrl(
        channel: TvChannel, programme: TvProgramme, nowMs: Long = System.currentTimeMillis(),
        streamIndex: Int = 0, allowScheduleAlias: Boolean = false, positionMs: Long = 0L, allowInProgress: Boolean = false,
    ): String? {
        val inProgress = programme.stopMs > nowMs
        if (inProgress && !allowInProgress) return null
        val available = ArchiveTimelineRules.availableLength(programme.startMs,programme.stopMs,nowMs)
        if (available <= 0L) return null
        val live = channel.urls.getOrNull(streamIndex)?.let { httpUrl(it) } ?: return null
        val stream = channel.streamMetadata[channel.urls[streamIndex]]
        val streamId = if (stream != null) stream.tvgId else channel.tvgId
        val idDiffers = !streamId.isNullOrBlank() && streamId != programme.channelId
        val days = if (stream != null) stream.catchupDays else channel.catchupDays
        if (days != null && (days !in 1..365 || nowMs - programme.startMs > days * DAY_MS)) return null
        val mode = (if (stream != null) stream.catchupMode else channel.catchupMode)?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (mode !in setOf("", "default", "append", "shift", "siptv")) return null
        val template = (if (stream != null) stream.catchupSource else channel.catchupSource) ?: if (mode in setOf("shift", "siptv")) {
            "?utc={utc}&lutc={lutc}"
        } else return null
        if (idDiffers) {
            // Different EPG providers use different IDs for the same channel.
            // Only reuse its verified times; an opaque catchup ID belongs to its original provider.
            val sameName = (programme.channelNames + programme.channelId).any {
                guideBaseNameKey(it) == guideBaseNameKey(channel.name)
            }
            if (!allowScheduleAlias || !sameName ||
                placeholder.findAll(template).any { it.groupValues[1].substringBefore(':') == "catchup-id" }) return null
        }
        if (positionMs < 0 || (positionMs > 0 && positionMs >= available)) return null
        if (inProgress) {
            // Opaque programme IDs may be published only once a recording is complete.
            // Live restart needs a template that explicitly addresses an already aired start.
            val tokens=placeholder.findAll(template).map{it.groupValues[1].substringBefore(':')}.toSet()
            if ("catchup-id" in tokens || tokens.none{it in setOf("utc","start","offset","Y","m","d","H","M","S")}) return null
        }
        if (positionMs > 0 && placeholder.findAll(template).none {
                it.groupValues[1].substringBefore(':') in setOf("utc", "start", "offset", "Y", "m", "d", "H", "M", "S")
            }) return null
        if (positionMs > 0 && placeholder.findAll(template).any {
                it.groupValues[1].substringBefore(':') == "catchup-id"
            }) return null
        val start = (programme.startMs + positionMs) / 1000
        val end = minOf(programme.stopMs,nowMs) / 1000
        val now = nowMs / 1000
        val duration = end - start
        if (duration <= 0) return null
        var programmeReferenced = false
        var unknown = false
        val expanded = placeholder.replace(template) {
            val token = it.groupValues[1]
            val key = token.substringBefore(':')
            val format = token.substringAfter(':', "")
            val number: Long? = when (key) {
                "utc", "start" -> start
                "utcend", "end" -> end
                "lutc", "now", "timestamp" -> now
                "duration" -> duration
                "offset" -> now - start
                else -> null
            }
            val result = when {
                key == "catchup-id" && format.isEmpty() -> programme.catchupId?.let { value ->
                    URLEncoder.encode(value, "UTF-8").replace("+", "%20")
                }
                key.length == 1 && key[0] in "YmdHMS" && format.isEmpty() -> formattedUtc(start, key)
                number == null -> null
                format.isEmpty() -> number.toString()
                key in setOf("duration", "offset") -> format.toLongOrNull()?.takeIf { d -> d > 0 }?.let { d -> (number / d).toString() }
                else -> formattedUtc(number, format)
            }
            if (result == null) unknown = true
            if (key in setOf("utc", "start", "utcend", "end", "offset", "catchup-id", "Y", "m", "d", "H", "M", "S")) {
                programmeReferenced = true
            }
            result.orEmpty()
        }
        if (unknown || !programmeReferenced || '{' in expanded || '}' in expanded) return null
        return if (expanded.startsWith('?') || expanded.startsWith('&')) {
            val fixed = live.substringBefore('#')
            val sep = if ('?' in fixed) (if (fixed.endsWith('?') || fixed.endsWith('&')) "" else "&") else "?"
            httpUrl(fixed + sep + expanded.drop(1))
        } else if (mode == "append") {
            // Generic non-query append semantics vary by provider; avoid guessing.
            null
        } else {
            httpUrl(expanded, live)
        }
    }

    private fun formattedUtc(seconds: Long, format: String): String? {
        if (format.length !in 1..40 || format.any { it !in "YmdHMS-_:." }) return null
        val pattern = buildString {
            format.forEach {
                append(when (it) {
                    'Y' -> "yyyy"
                    'm' -> "MM"
                    'd' -> "dd"
                    'H' -> "HH"
                    'M' -> "mm"
                    'S' -> "ss"
                    else -> it.toString()
                })
            }
        }
        return runCatching {
            SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = utc }.format(Date(seconds * 1000))
        }.getOrNull()
    }
}

