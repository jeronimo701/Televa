package ru.jeronimo701.evatv

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.TimeUnit

data class LocalTvSettings(
    val custom: Boolean = false,
    val playlistUrl: String = "",
    val epgUrl: String = "",
    val layoutGrid: Boolean? = null,
    val guideDays: Int? = null,
    val guideFallback: Boolean? = null,
    val fork: Boolean = false,
    val namedPlaylists: List<NamedTvPlaylist> = emptyList(),
    val selectedPlaylistId:String?=null,
    val guideSource: Int? = null,
    val extraGuideUrls: List<String> = emptyList(),
) {
    fun sourceId():String=when{
        custom->selectedPlaylistId?:"default"
        fork->"fork"
        else->"default"
    }

    fun withoutPlaylist(id:String):LocalTvSettings? {
        if(id=="default"||id=="fork"||namedPlaylists.none{it.id==id})return null
        val selected=sourceId()
        return copy(namedPlaylists=namedPlaylists.filterNot{it.id==id})
            .withSource(if(selected==id)"default" else selected)
    }

    fun withSource(id:String):LocalTvSettings{
        val entry=namedPlaylists.firstOrNull{it.id==id}
        return copy(custom=entry!=null,fork=id=="fork",playlistUrl=entry?.url.orEmpty(),selectedPlaylistId=entry?.id)
    }
}
data class LanSession(val url: String, val pin: String)

/**
 * Temporary settings portal on an IPv4 LAN. Uses plain HTTP: only enable it on a trusted
 * private Wi-Fi/Ethernet network. The owner can explicitly close it; the session always expires.
 * The callbacks run on the server thread; do not perform downloads in them.
 */
class LanPanel(
    private val read: () -> LocalTvSettings,
    private val save: (LocalTvSettings) -> Unit
) : Closeable {
    // On Android use elapsed realtime so sleeping never extends the session.
    internal var timeSource: () -> Long = System::nanoTime
    private fun now(): Long = timeSource()
    @Synchronized internal fun isOpen() = running?.let { now()<it.expiry && !it.server.isClosed } == true
    private val rng = SecureRandom()
    private var running: Listener? = null

    private class Listener(
        val server: ServerSocket,
        val prefix: Int,
        val address: Inet4Address,
        val pin: String,
        val nonce: String,
        val authority: String,
        val expiry: Long
    ) {
        var client: Socket? = null
        val failures = ArrayDeque<Long>()
        val posts = ArrayDeque<Long>()
    }

    private class Rejected(val status: String, val messageText: String) : IOException()
    private data class Request(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    @Synchronized
    fun start(address: Inet4Address): LanSession {
        require(address.isSiteLocalAddress) { "A private IPv4 address is required" }
        val host = address.hostAddress ?: throw IllegalArgumentException("Invalid address")
        val prefix = NetworkInterface.getByInetAddress(address)?.interfaceAddresses
            ?.firstOrNull { it.address == address }?.networkPrefixLength?.toInt()
            ?.takeIf { it in 1..32 }?.coerceAtLeast(24) ?: 24
        close()
        // Bind to exactly the selected LAN interface, never the wildcard or loopback address.
        val server = ServerSocket()
        try {
            server.bind(InetSocketAddress(address, 0), 4)
            server.soTimeout = 1000
        } catch (e: Exception) {
            quietly(server)
            throw e
        }
        val pin = String.format(Locale.ROOT, "%06d", rng.nextInt(1_000_000))
        val nonce = ByteArray(24).also { rng.nextBytes(it) }
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
        val authority = host + ":" + server.localPort
        val listener = Listener(server, prefix, address, pin, nonce, authority, now() + SESSION_NS)
        running = listener
        Thread({ serve(listener) }, "tv-lan-settings").apply { isDaemon = true; start() }
        return LanSession("http://" + authority + "/", pin)
    }

    @Synchronized
    override fun close() {
        val l = running ?: return
        running = null
        quietly(l.server)
        l.client?.let(::quietly)
        l.client = null
    }

    private fun serve(l: Listener) {
        try {
            while (now() < l.expiry && !l.server.isClosed) {
                val client = try { l.server.accept() } catch (_: SocketTimeoutException) {
                    continue
                }
                client.use { socket ->
                    if (!permittedPeer(l, socket)) return@use
                    synchronized(this) {
                        if (running !== l || now() >= l.expiry) return@use
                        l.client = socket
                    }
                    try {
                        socket.soTimeout = 2000
                        handleRequest(l, socket)
                    } catch (_: SocketTimeoutException) {
                        // A stalled client does not extend an existing session.
                    } catch (_: IOException) {
                        // Never log a request body or a user's URL.
                    } finally {
                        synchronized(this) { if (l.client === socket) l.client = null }
                    }
                }
            }
        } catch (_: SocketException) {
            // Expected when the owner leaves settings.
        } catch (_: IOException) {
            // Stop the small server on a listener failure.
        } finally {
            synchronized(this) {
                if (running === l) close() else quietly(l.server)
            }
        }
    }

    private fun permittedPeer(l: Listener, socket: Socket): Boolean {
        val peer = socket.inetAddress as? Inet4Address ?: return false
        if (!peer.isSiteLocalAddress) return false
        val first = ipv4Bits(l.address)
        val second = ipv4Bits(peer)
        val shift = 32 - l.prefix
        return (first ushr shift) == (second ushr shift)
    }

    private fun handleRequest(l: Listener, socket: Socket) {
        val deadline = minOf(now() + REQUEST_NS, l.expiry)
        try {
            val request = readRequest(BufferedInputStream(socket.getInputStream()), deadline)
            if (request.headers["host"] != l.authority) {
                throw Rejected("400 Bad Request", "Неверный адрес страницы.")
            }
            if (request.path != "/") {
                throw Rejected("404 Not Found", "Страница не найдена.")
            }
            when (request.method) {
                "GET" -> reply(socket, "200 OK", form(read(), l.nonce))
                "POST" -> post(l, socket, request)
                else -> throw Rejected("405 Method Not Allowed", "Способ запроса не поддерживается.")
            }
        } catch (e: Rejected) {
            reply(socket, e.status, page("<p>" + e.messageText + "</p><p><a href=\"/\">Вернуться</a></p>"))
        } catch (_: RuntimeException) {
            reply(socket, "500 Internal Server Error", page("<p>Не удалось сохранить или открыть настройки.</p>"))
        }
    }

    private fun post(l: Listener, socket: Socket, request: Request) {
        if (request.headers["origin"] != "http://" + l.authority) {
            throw Rejected("403 Forbidden", "Откройте настройки по адресу с телевизора.")
        }
        val type = request.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (type != "application/x-www-form-urlencoded") {
            throw Rejected("415 Unsupported Media Type", "Неверный формат формы.")
        }
        val at = now()
        if (at >= l.expiry) throw Rejected("410 Gone", "Сеанс истёк. Откройте настройки на ТВ снова.")
        prune(l.posts, at)
        prune(l.failures, at)
        if (l.posts.size >= 12 || l.failures.size >= 5) {
            throw Rejected("429 Too Many Requests", "Слишком много попыток. Подождите минуту.")
        }
        l.posts.addLast(at)
        val fields = parseForm(request.body)
        if (!secretMatches(fields["csrf"], l.nonce) || !secretMatches(fields["pin"], l.pin)) {
            l.failures.addLast(at)
            throw Rejected("403 Forbidden", "Неверный PIN или устаревшая форма.")
        }
        val remove=fields["removePlaylist"]
        if(!remove.isNullOrBlank()){
            if(fields["confirmRemoval"]!="1"||fields.keys.any{it !in REMOVE_FIELDS})
                throw Rejected("400 Bad Request", "Подтвердите удаление отдельной формой.")
            synchronized(this){
                if(running!==l||now()>=l.expiry)
                    throw Rejected("410 Gone", "Сеанс истёк. Откройте настройки на ТВ снова.")
                val updated=read().withoutPlaylist(remove)
                    ?:throw Rejected("400 Bad Request", "Этот плейлист нельзя удалить.")
                save(updated)
            }
            reply(socket,"200 OK",page("<p>Плейлист удалён.</p><p><a href=\"/\">Настройки</a></p>"))
            return
        }
        val mode=fields["mode"]?:throw Rejected("400 Bad Request", "Выберите режим плейлиста.")
        val layoutGrid = when (fields["layout"]) {
            null -> null
            "shelves" -> false
            "grid" -> true
            else -> throw Rejected("400 Bad Request", "Выбери вид списка каналов.")
        }
        val guideDays = when (fields["guideDays"]) {
            null -> null
            "0" -> 0
            "3" -> 3
            "7" -> 7
            else -> throw Rejected("400 Bad Request", "Выбери период обновления телепрограммы.")
        }
        val guideFallback = when (fields["guideFallback"]) {
            null -> null
            "0" -> false
            "1" -> true
            else -> throw Rejected("400 Bad Request", "Выбери, использовать ли запасной источник.")
        }
        // Verify current session at the moment of committing; close() cannot race
        // a completed approval into the app after the owner has left settings.
        synchronized(this) {
            if (running !== l || now() >= l.expiry) {
                throw Rejected("410 Gone", "Сеанс истёк. Откройте настройки на ТВ снова.")
            }
            val old = read()
            val epg = editUrl(old.epgUrl, fields["epg"], fields["clearEpg"])
            val requested=fields["guideSource"]?.let { raw ->
                raw.toIntOrNull()?.takeIf { it in GuideSourceOptions.options.indices }
                    ?: throw Rejected("400 Bad Request", "Выберите источник телепрограммы из списка.")
            }
            val extraGuideUrls = try {
                LanGuideInputs.extraUrls(old.extraGuideUrls,fields["extraEpg"],fields["clearExtraEpg"]) { editUrl("",it,null) }
            } catch (e:IllegalArgumentException) {
                throw Rejected("400 Bad Request", e.message ?: "Проверьте дополнительные ссылки XMLTV.")
            }
            val guideSource=LanGuideInputs.chooseSource(
                old.guideSource ?: if(old.epgUrl.isBlank())0 else 4,requested,
                !fields["epg"].isNullOrBlank(), fields["clearEpg"]=="1",epg.isNotBlank())
            if(guideSource==4&&epg.isBlank())
                throw Rejected("400 Bad Request", "Для «Свой XMLTV» укажите основную ссылку.")
            val named=old.namedPlaylists.toMutableList()
            if(mode!="default"&&mode!="fork"&&named.none{it.id==mode})
                throw Rejected("400 Bad Request", "Выберите режим плейлиста.")
            var selected=mode
            val edit=fields["editPlaylist"].orEmpty()
            val label=fields["playlistName"].orEmpty().trim()
            val replacement=fields["playlist"].orEmpty().trim()
            if(label.length>NamedTvPlaylist.NAME_LIMIT)
                throw Rejected("400 Bad Request", "Слишком длинное название.")
            if(edit=="new"){
                if(named.size>=NamedTvPlaylist.LIMIT)
                    throw Rejected("400 Bad Request", "Достигнут предел количества плейлистов.")
                if(label.isBlank()||replacement.isBlank())
                    throw Rejected("400 Bad Request", "Введите название и ссылку нового плейлиста.")
                val link=editUrl("",replacement,null)
                if(named.any{it.url==link})
                    throw Rejected("400 Bad Request", "Этот плейлист уже добавлен.")
                val entry=NamedTvPlaylist(NamedTvPlaylist.newId(),label,link)
                named.add(entry)
                selected=entry.id
            }else if(edit.isNotBlank()){
                val index=named.indexOfFirst{it.id==edit}
                if(index<0)throw Rejected("400 Bad Request", "Выберите плейлист для изменения.")
                val entry=named[index]
                if(entry.imported&&replacement.isNotBlank())
                    throw Rejected("400 Bad Request", "У импортированного файла можно изменить только название.")
                val link=editUrl(entry.url,replacement,null)
                if(link.isNotBlank()&&named.any{it.id!=entry.id&&it.url==link})
                    throw Rejected("400 Bad Request", "Этот плейлист уже добавлен.")
                named[index]=entry.copy(name=label.ifBlank{entry.name},url=link)
            }else if(label.isNotBlank()||replacement.isNotBlank()){
                throw Rejected("400 Bad Request", "Выберите плейлист для добавления или изменения.")
            }
            save(old.copy(namedPlaylists=named).withSource(selected).copy(
                epgUrl = epg,
                layoutGrid = layoutGrid ?: old.layoutGrid,
                guideDays = guideDays ?: old.guideDays,
                guideFallback = guideFallback ?: old.guideFallback,
                guideSource = guideSource,
                extraGuideUrls = extraGuideUrls,
            ))
        }
        reply(socket, "200 OK", page("<section class=\"card result\"><span class=\"eyebrow\">Готово</span><h2>Настройки сохранены</h2><p>Телевизор получил изменения. Если вы выбрали новый источник, загрузка начнётся в приложении.</p><a class=\"button\" href=\"/\">Вернуться к настройкам</a></section>"))
    }

    private fun readRequest(input: InputStream, deadline: Long): Request {
        val first = readLine(input, 512, deadline).split(' ')
        if (first.size != 3 || first[2] != "HTTP/1.1") {
            throw Rejected("400 Bad Request", "Не удалось прочитать запрос.")
        }
        val headers = linkedMapOf<String, String>()
        var bytes = 0
        while (true) {
            val line = readLine(input, 1024, deadline)
            bytes += line.length + 2
            if (bytes > 8192 || headers.size > 40) {
                throw Rejected("431 Request Header Fields Too Large", "Заголовки слишком велики.")
            }
            if (line.isEmpty()) break
            val split = line.indexOf(':')
            if (split <= 0) throw Rejected("400 Bad Request", "Некорректный заголовок.")
            val key = line.substring(0, split).lowercase(Locale.ROOT)
            if (!key.matches(HEADER_NAME) || headers.put(key, line.substring(split + 1).trim()) != null) {
                throw Rejected("400 Bad Request", "Некорректный заголовок.")
            }
        }
        if ("transfer-encoding" in headers || "expect" in headers) {
            throw Rejected("400 Bad Request", "Тип запроса не поддерживается.")
        }
        val lengthText = headers["content-length"]
        if (lengthText != null && !lengthText.matches(CONTENT_LENGTH)) {
            throw Rejected("400 Bad Request", "Неверный размер запроса.")
        }
        val length = lengthText?.toIntOrNull() ?: 0
        if (length > MAX_BODY || (first[0] != "POST" && length != 0)) {
            throw Rejected("413 Payload Too Large", "Слишком большой запрос.")
        }
        if (first[0] == "POST" && lengthText == null) {
            throw Rejected("411 Length Required", "Не указан размер запроса.")
        }
        val body = ByteArray(length)
        var used = 0
        while (used < body.size) {
            if (now() >= deadline) throw SocketTimeoutException()
            val count = input.read(body, used, body.size - used)
            if (count < 0) throw IOException("Incomplete request")
            used += count
        }
        // Browser URL-encoded fields are ASCII and percent-encode all other bytes.
        if (body.any { it.toInt() !in 0x20..0x7e }) {
            throw Rejected("400 Bad Request", "Некорректная форма.")
        }
        return Request(first[0], first[1], headers, body.toString(Charsets.US_ASCII))
    }

    private fun readLine(input: InputStream, limit: Int, deadline: Long): String {
        val line = StringBuilder()
        while (line.length <= limit) {
            if (now() >= deadline) throw SocketTimeoutException()
            when (val c = input.read()) {
                -1 -> throw IOException("Incomplete request")
                13 -> {
                    if (input.read() != 10) throw IOException("Invalid line ending")
                    return line.toString()
                }
                in 32..126 -> line.append(c.toChar())
                9 -> line.append('\t')
                else -> throw IOException("Invalid HTTP character")
            }
        }
        throw Rejected("431 Request Header Fields Too Large", "Заголовок слишком велик.")
    }

    private fun parseForm(body: String): Map<String, String> {
        val form = body.split('&', limit = FORM_FIELDS.size + 1)
        if (form.size > FORM_FIELDS.size) throw Rejected("400 Bad Request", "Слишком много полей.")
        val parsed = linkedMapOf<String, String>()
        try {
            for (field in form) {
                val i = field.indexOf('=')
                if (i <= 0) throw IllegalArgumentException()
                val name = URLDecoder.decode(field.substring(0, i), "UTF-8")
                val value = URLDecoder.decode(field.substring(i + 1), "UTF-8")
                if (name !in FORM_FIELDS || parsed.put(name, value) != null) {
                    throw IllegalArgumentException()
                }
            }
        } catch (_: IllegalArgumentException) {
            throw Rejected("400 Bad Request", "Некорректная форма.")
        }
        return parsed
    }

    private fun editUrl(old: String, entered: String?, clear: String?): String {
        val url = entered?.trim().orEmpty()
        if (clear == "1") {
            if (url.isNotEmpty()) throw Rejected("400 Bad Request", "Выберите очистку или новую ссылку, но не оба действия.")
            return ""
        }
        if (url.isEmpty()) return old
        val parsed = try { URI(url) } catch (_: Exception) { null }
        if (url.length > MAX_URL || parsed == null ||
            !("https".equals(parsed.scheme, true) || "http".equals(parsed.scheme, true)) ||
            parsed.host.isNullOrEmpty() || parsed.userInfo != null || parsed.fragment != null ||
            parsed.port > 65535 || parsed.port == 0
        ) throw Rejected("400 Bad Request", "Поддерживаются только обычные ссылки HTTP и HTTPS без логина в адресе.")
        return url
    }

    private fun form(settings: LocalTvSettings, nonce: String): String {
        fun chosen(value: Boolean) = if (value) " selected" else ""
        fun placeholder(value: Any?) = if (value == null) {
            """<option value="" selected disabled>Не менять</option>"""
        } else ""
        fun escaped(value:String)=value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
            .replace("\"","&quot;").replace("'","&#39;")
        val active=settings.sourceId()
        val namedSources=settings.namedPlaylists.joinToString(""){entry ->
            "<option value=\""+escaped(entry.id)+"\""+chosen(entry.id==active)+">"+escaped(entry.name)+"</option>"
        }
        val editable=settings.namedPlaylists.joinToString(""){entry ->
            "<option value=\""+escaped(entry.id)+"\">"+escaped(entry.name)+"</option>"
        }
        val hasEpg = if (settings.epgUrl.isEmpty()) "Нет сохранённой ссылки" else "Основная ссылка сохранена"
        val currentGuide = settings.guideSource ?: if(settings.epgUrl.isBlank())0 else 4
        val currentSource = when(active){
            "default" -> "Стандартный список"
            "fork" -> "Резервный список"
            else -> escaped(settings.namedPlaylists.firstOrNull{ it.id==active }?.name ?: "Свой плейлист")
        }
        val guideChoices=GuideSourceOptions.labels.mapIndexed { i,label ->
            "<option value=\""+i+"\""+chosen(i==currentGuide)+">"+escaped(label)+"</option>"
        }.joinToString("")
        val extraCount=settings.extraGuideUrls.size
        return page(
            """
            <div class="summary"><span class="eyebrow">Сейчас выбран</span><strong>$currentSource</strong>
              <small>Это действующий список каналов на телевизоре.</small></div>
            <nav aria-label="Разделы настроек"><a href="#playlists">Плейлисты</a><a href="#guide">Телепрограмма</a><a href="#view">Оформление</a></nav>
            <form method="post" action="/" autocomplete="off" class="stack">
              <input type="hidden" name="csrf" value="$nonce">
              <section class="card" id="playlists">
                <header class="section"><span class="step">01</span><div><h2>Плейлисты</h2><p>Выберите, откуда «Телева» берёт каналы.</p></div></header>
                <label>Активный плейлист <select name="mode">
                  <option value="default"${chosen(active=="default")}>Стандартный список</option>
                  <option value="fork"${chosen(active=="fork")}>Резервный список</option>
                  $namedSources
                </select></label>
                <details><summary>Добавить или изменить плейлист</summary>
                  <label>Действие <select name="editPlaylist">
                    <option value="">Не изменять</option>
                    <option value="new">Добавить и выбрать новый</option>
                    $editable
                  </select></label>
                  <label>Название <input type="text" name="playlistName" maxlength="${NamedTvPlaylist.NAME_LIMIT}" placeholder="Например, Домашние каналы"></label>
                  <label>Ссылка на M3U/M3U8 <input type="url" name="playlist" maxlength="$MAX_URL" placeholder="https://…" spellcheck="false"></label>
                  <p class="hint">Пустые поля не меняют сохранённые значения. У импортированного файла можно изменить только название.</p>
                </details>
              </section>
              <section class="card" id="guide">
                <header class="section"><span class="step">02</span><div><h2>Телепрограмма</h2><p>EPG показывает, что идёт на каналах. Список каналов при этом не меняется.</p></div></header>
                <label>Основной источник <select name="guideSource">$guideChoices</select></label>
                <div class="paired">
                  <label>Проверять обновления <select name="guideDays">${placeholder(settings.guideDays)}
                    <option value="0"${chosen(settings.guideDays == 0)}>Только вручную</option>
                    <option value="3"${chosen(settings.guideDays == 3)}>Раз в 3 дня</option>
                    <option value="7"${chosen(settings.guideDays == 7)}>Раз в неделю</option>
                  </select></label>
                  <label>Если для канала нет программы <select name="guideFallback">${placeholder(settings.guideFallback)}
                    <option value="0"${chosen(settings.guideFallback == false)}>Не искать резерв</option>
                    <option value="1"${chosen(settings.guideFallback == true)}>Искать в скачанных EPG</option>
                  </select></label>
                </div>
                <details${if(currentGuide==4)" open" else ""}><summary>Свои ссылки XMLTV <span class="tag">$extraCount доп.</span></summary>
                  <p class="hint">$hasEpg. Если вставить новую, будет выбран источник «Свой XMLTV».</p>
                  <label>Основная ссылка <input type="url" name="epg" maxlength="$MAX_URL" placeholder="https://…/epg.xml.gz" spellcheck="false"></label>
                  <label class="check"><input type="checkbox" name="clearEpg" value="1"> Удалить сохранённую основную ссылку</label>
                  <label>Дополнительные ссылки <textarea name="extraEpg" maxlength="${LanGuideInputs.EXTRA_LIMIT}" rows="3" placeholder="По одной ссылке в строке" spellcheck="false"></textarea></label>
                  <p class="hint">До трёх дополнительных EPG для режима «Свой XMLTV». Вставленный список заменит предыдущий. Пустое поле оставит сохранённые ссылки.</p>
                  <label class="check"><input type="checkbox" name="clearExtraEpg" value="1"> Удалить дополнительные ссылки</label>
                </details>
              </section>
              <section class="card" id="view">
                <header class="section"><span class="step">03</span><div><h2>Оформление</h2><p>Настройте, как каналы выглядят на телевизоре.</p></div></header>
                <label>Вид списка каналов <select name="layout">${placeholder(settings.layoutGrid)}
                  <option value="shelves"${chosen(settings.layoutGrid == false)}>Полки</option>
                  <option value="grid"${chosen(settings.layoutGrid == true)}>Витрина</option>
                </select></label>
              </section>
              <section class="card apply" aria-label="Применение настроек">
                <label>Шесть цифр с экрана ТВ
                <input type="password" name="pin" inputmode="numeric" pattern="[0-9]{6}" maxlength="6" required placeholder="PIN"></label>
                <button type="submit">Сохранить на телевизоре</button>
              </section>
            </form>
            ${if(editable.isNotEmpty())"""
            <details class="card danger"><summary>Удалить свой плейлист</summary>
              <p class="hint">Если удалить активный плейлист, откроется стандартный список. Исходные файлы не удаляются.</p>
              <form method="post" action="/" autocomplete="off">
                <input type="hidden" name="csrf" value="$nonce">
                <label>Плейлист <select name="removePlaylist" required>
                  <option value="" selected disabled>Выберите плейлист</option>
                  $editable
                </select></label>
                <label class="check"><input type="checkbox" name="confirmRemoval" value="1" required> Подтверждаю удаление</label>
                <label>PIN с экрана ТВ <input type="password" name="pin" inputmode="numeric" pattern="[0-9]{6}" maxlength="6" required></label>
                <button class="remove" type="submit">Удалить плейлист</button>
              </form>
            </details>
            """.trimIndent() else ""}
            <footer>Сеанс локальный и действует 10 минут. Открывайте страницу только в своей Wi‑Fi или Ethernet-сети. Сохранённые ссылки здесь не показываются.</footer>
            """.trimIndent()
        )
    }

    private fun page(body: String): String =
        """
        <!doctype html>
        <html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
        <meta name="color-scheme" content="dark"><title>Телева · Настройки ТВ</title><style>
          :root{color-scheme:dark;--bg:#111318;--card:#1b2029;--raised:#252c37;--line:#3a4655;--text:#f7f8fb;--muted:#c0c9d6;--accent:#ffd55e;--ink:#221a06;--danger:#ffadb1}
          *{box-sizing:border-box}html{scroll-padding-top:1rem}body{margin:0;padding:clamp(.65rem,3vw,2rem);font:1rem/1.53 system-ui,sans-serif;color:var(--text);background:radial-gradient(ellipse at 50% 0,#2c3038,var(--bg) 37rem);min-height:100vh}
          main{max-width:48rem;margin:auto;min-width:0}.hero{padding:.1rem .25rem .8rem}.eyebrow{display:block;color:var(--accent);font-weight:750;font-size:.76rem;letter-spacing:.095em;text-transform:uppercase}
          h1{font-size:clamp(1.75rem,6vw,2.7rem);line-height:1.12;margin:.25rem 0}.hero p,.section p,.hint,.summary small,footer{color:var(--muted);margin:0}.hero p{margin:.45rem 0}
          .summary{border:1px solid #6c592c;background:linear-gradient(115deg,#353023,#242a34);padding:.8rem 1rem;border-radius:1rem;overflow-wrap:anywhere}
          .summary strong{display:block;font-size:1.25rem}.summary small{display:block}nav{display:flex;flex-wrap:wrap;gap:.45rem;margin:.75rem 0 1rem}
          nav a{background:#242a34;color:#f5f7fb;text-decoration:none;padding:.55rem .8rem;border:1px solid var(--line);border-radius:.7rem;font-weight:650;font-size:.9rem}
          .stack{display:grid;gap:.85rem}.card{background:var(--card);border:1px solid var(--line);border-radius:1rem;padding:clamp(.8rem,3vw,1.3rem);min-width:0}
          .section{display:flex;gap:.75rem;align-items:flex-start;margin-bottom:.75rem}.section h2,.result h2{margin:0;font-size:1.24rem;line-height:1.25}.section p{font-size:.9rem;margin-top:.17rem}
          .step{color:var(--accent);font-size:.85rem;font-weight:800;line-height:1;background:#393224;border-radius:.65rem;min-width:2.4rem;padding:.7rem .4rem;text-align:center}
          label{display:block;font-weight:650;font-size:.93rem;margin:.65rem 0;min-width:0}
          input:not([type=hidden]):not([type=checkbox]),textarea,select{width:100%;display:block;margin-top:.32rem;padding:.68rem .75rem;min-height:2.85rem;border:1px solid #516174;border-radius:.6rem;font:inherit;font-size:1rem;font-weight:450;background:#111720;color:var(--text);max-width:100%}
          input::placeholder,textarea::placeholder{color:#aab7c8;opacity:1}textarea{resize:vertical}.paired{display:grid;gap:.15rem .75rem;grid-template-columns:repeat(2,minmax(0,1fr))}
          details:not(.card){margin-top:.7rem;padding:.55rem .65rem;border:1px solid var(--line);border-radius:.7rem;background:var(--raised)}
          summary{cursor:pointer;padding:.35rem 0;font-weight:700;color:var(--text)}.tag{display:inline-block;margin-left:.35rem;border:1px solid #736330;border-radius:.5rem;padding:.06rem .35rem;font-size:.75rem;color:#ffe29a}.hint{font-size:.83rem;margin:.42rem 0}
          .check{display:flex;align-items:flex-start;gap:.5rem;font-weight:500}.check input{flex:none;width:1.12rem;height:1.12rem;margin:.2rem 0 0;accent-color:var(--accent)}
          button,.button{font:inherit;font-weight:800;min-height:2.8rem;border:1px solid transparent;border-radius:.65rem;padding:.66rem .9rem;background:var(--accent);color:var(--ink);cursor:pointer;text-decoration:none;text-align:center;display:inline-block}
          .apply{display:grid;align-items:end;grid-template-columns:1fr 1fr;gap:.65rem;border-color:#857039}.apply label{margin:0}.danger{margin-top:.85rem}.danger summary{color:var(--danger)}.remove{background:#47292f;border-color:#905360;color:#ffe8e8}.result p{margin:.5rem 0 1rem}footer{margin:1rem .35rem .25rem;font-size:.8rem}
          a{color:var(--accent)}:focus-visible{outline:2px solid var(--accent);outline-offset:3px}
          @media(max-width:34rem){.paired,.apply{grid-template-columns:1fr}.apply button{width:100%}}
        </style></head>
        <body><main><header class="hero"><span class="eyebrow">Локальная настройка</span><h1>Телева</h1><p>Настройте телевизор с телефона или компьютера.</p></header>$body</main></body></html>
        """.trimIndent()

    private fun reply(socket: Socket, status: String, html: String) {
        val body = html.toByteArray(Charsets.UTF_8)
        val headers = listOf(
            "HTTP/1.1 " + status,
            "Content-Type: text/html; charset=utf-8",
            "Content-Length: " + body.size,
            "Connection: close",
            "Cache-Control: no-store",
            "Referrer-Policy: same-origin",
            "X-Content-Type-Options: nosniff",
            "X-Frame-Options: DENY",
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"
        ).joinToString("\r\n") + "\r\n\r\n"
        socket.getOutputStream().apply {
            write(headers.toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    private fun prune(queue: ArrayDeque<Long>, at: Long) {
        while (!queue.isEmpty() && at - queue.peekFirst() >= WINDOW_NS) queue.removeFirst()
    }

    private fun secretMatches(value: String?, expected: String): Boolean =
        value != null && value.length == expected.length &&
            MessageDigest.isEqual(value.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))

    private fun ipv4Bits(address: Inet4Address): Int =
        address.address.fold(0) { result, byte -> (result shl 8) or (byte.toInt() and 0xff) }

    private fun quietly(c: Closeable) { try { c.close() } catch (_: IOException) {} }

    companion object {
        private val SESSION_NS = TimeUnit.MINUTES.toNanos(10)
        private val REQUEST_NS = TimeUnit.SECONDS.toNanos(6)
        private val WINDOW_NS = TimeUnit.MINUTES.toNanos(1)
        private const val MAX_URL = 4096
        private const val MAX_BODY = 32 * 1024
        private val HEADER_NAME = Regex("[A-Za-z0-9-]+")
        private val CONTENT_LENGTH = Regex("[0-9]{1,6}")
        private val REMOVE_FIELDS=setOf("csrf","pin","removePlaylist","confirmRemoval")
        private val FORM_FIELDS = REMOVE_FIELDS + setOf("csrf", "pin", "mode", "playlist", "epg", "editPlaylist", "playlistName", "clearEpg", "layout", "guideDays", "guideFallback", "guideSource", "extraEpg", "clearExtraEpg")
    }
}
