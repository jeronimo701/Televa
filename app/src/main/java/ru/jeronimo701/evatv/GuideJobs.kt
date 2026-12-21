package ru.jeronimo701.evatv

import android.app.ActivityManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Network
import android.os.Build
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InterruptedIOException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock

/** Local XMLTV storage. Read the cache on a worker; configure only schedules work. */
object GuideJobs {
    // Official free endpoint documented at https://epgx.net/channels.
    // The caller must explicitly include it if the user has selected this source.
    const val FALLBACK = "https://epgx.net/epg.xml.gz"
    const val LOGANET = GuideHttpPolicy.LOGANET
    private const val IPTVX_DOWNLOAD = GuideHttpPolicy.IPTVX_DOWNLOAD
    private const val PERIODIC = 0x45504701
    private const val IMMEDIATE = 0x45504702
    private const val DAY = 86_400_000L
    private const val INITIAL_RETRY = 6 * 60 * 60 * 1000L
    private const val MAGIC = 0x45504732
    private const val MAX_RECORDS = 150_000
    private const val MiB = 1024L * 1024L
    private const val MAX_TRANSFER = 80L * MiB
    private const val INDEX_LIMIT = 384L * MiB
    private const val MAX_CACHED_FEEDS = 6
    private const val MAX_OTHER_INDICES = 8
    private val ownedIndex = Regex("guide-v3-([0-9a-f]{64})[.]db")
    private const val EPG_WORKING_BUDGET = 2048L * MiB
    private const val FREE_FLOOR = 128L * MiB
    private const val LOW_FREE = 512L * MiB
    private const val KEEP_DAYS = 30
    private const val LOW_SPACE_KEEP_DAYS = 14
    private const val MIN_LATER_SUCCESSES = 3
    private const val REGISTERED = "managed_custom_guide_hashes_v1"
    private const val SUCCESS_COUNT = "successful_guide_refreshes_v1"
    private val customMode = Regex("custom-[0-9a-f]{32}")
    private val validHash = Regex("[0-9a-f]{64}")
    private val ownedDb = Regex("guide-v3-[0-9a-f]{64}[.]db(?:-(?:wal|shm|journal))?")
    private val ownedLegacy = Regex("guide-[0-9a-f]{64}[.]cache(?:[.](?:bak|new))?")
    private val ownedSpool = Regex("epg-stage-[0-9A-Za-z-]+[.]tmp")
    private val cacheLock = Any()
    private val policyLock = Any()
    private val indexGate = ReentrantReadWriteLock()
    private val permanentModes by lazy { setOf("standard", "upstream", "imported").map(::keyHash).toSet() }
    private class NoProgrammeMatch : IOException()
    private class GuideResponseRejected : IOException()
    private class IncompleteGuideTransfer(cause: Throwable? = null) : IOException(cause)
    private class InvalidGuideDocument(cause: Throwable) : IOException(cause)
    private class GuideDeadlineExceeded : InterruptedIOException()

    internal fun reportFailure(error: Throwable) {
        val chain = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(6).toList()
        val internal = chain.asSequence().flatMap { it.stackTrace.asSequence() }.firstOrNull {
            it.className.startsWith("ru.jeronimo701.evatv.GuideJobs") ||
                it.className.startsWith("ru.jeronimo701.evatv.IptvData")
        }
        // Never attach the exception or include its message: either may contain a private provider URL or metadata.
        android.util.Log.w("EvaTvGuide", chain.last().javaClass.simpleName + " @" + (internal?.lineNumber ?: 0))
    }
    enum class Phase { QUEUED, DOWNLOAD, MATCH, SAVING, DONE, FAILED }
    enum class FeedResult { UPDATED, KEPT_CACHE, NO_MATCH, TIMEOUT, INCOMPLETE, RESPONSE, FORMAT, NETWORK, FAILED, NOT_CHECKED }
    enum class FeedKind(val publicName: String?) {
        EPG_ONE("EPG.One"), EPGX("EPGX"), IPTVX("IPTVX"), LOGANET("Loganet / IPTVX"), OTHER(null),
        EPG_ONE_RU("EPG.One RU"), EPG_ONE_TODAY("EPG.One · сегодня"), GABBARIT_LITE("Gabbarit Lite"), ANZO("AnZo"),
    }
    internal fun kindFor(raw: String): FeedKind {
        if (raw == LOGANET) return FeedKind.LOGANET
        when(GuideSourceOptions.manualChoiceFor(raw)){
            6 -> return FeedKind.EPG_ONE_RU
            7 -> return FeedKind.EPG_ONE_TODAY
            8 -> return FeedKind.GABBARIT_LITE
            9 -> return FeedKind.ANZO
        }
        return when (checkedUri(raw)?.host?.lowercase(java.util.Locale.ROOT)) {
            "cdn.epg.one", "epg.one" -> FeedKind.EPG_ONE
            "epgx.net" -> FeedKind.EPGX
            "epg.iptvx.one", "iptvx.one", "doas.top" -> FeedKind.IPTVX
            else -> FeedKind.OTHER
        }
    }

    // These exact public endpoints serve the same snapshot. Never conflate arbitrary
    // sources on the same domain or normalize signed/private links.
    internal fun uniqueFeeds(urls: List<String>): List<String> =
        urls.distinctBy { if (it == LOGANET || it == IPTVX_DOWNLOAD) FALLBACK else it }

    internal fun transferTargets(raw: String): List<String> = when (raw) {
        FALLBACK -> listOf(FALLBACK, IPTVX_DOWNLOAD)
        LOGANET, IPTVX_DOWNLOAD -> listOf(raw, FALLBACK)
        else -> listOf(raw, raw)
    }

    data class Progress(
        val phase: Phase, val source: Int = 0, val sources: Int = 0,
        val bytes: Long = 0, val total: Long = 0, val records: Int = 0,
        val etaSeconds: Long? = null, val finishedAt: Long = 0, val storageLimited: Boolean = false,
        val feeds: List<FeedResult> = emptyList(),
        val kinds: List<FeedKind> = emptyList(),
    ) {
        val partial: Boolean get() = feeds.any { it == FeedResult.UPDATED } &&
            feeds.any { it != FeedResult.UPDATED }
    }
    private val progress = java.util.concurrent.ConcurrentHashMap<String, Progress>()
    private fun statusPrefs(ctx: Context) = ctx.getSharedPreferences("eva_guide_status_v1", Context.MODE_PRIVATE)

    fun addProgressListener(ctx: Context, listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) {
        statusPrefs(ctx).registerOnSharedPreferenceChangeListener(listener)
    }
    fun removeProgressListener(ctx: Context, listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) {
        statusPrefs(ctx).unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun progress(ctx: Context, key: String): Progress? {
        val hash = keyHash(key)
        progress[hash]?.let { return it }
        return statusPrefs(ctx).getString(hash, null)?.let(::decodeFinished)
    }

    internal fun decodeFinished(encoded: String): Progress? {
        val parts = encoded.split(':', limit = 3)
        val marker = parts.firstOrNull() ?: return null
        val time = parts.getOrNull(1)?.toLongOrNull() ?: return null
        if (marker !in setOf("ok", "storage", "failed")) return null
        val entries = parts.getOrNull(2).orEmpty().split(',').filter(String::isNotEmpty).take(6)
        val feeds = entries.map { item ->
            FeedResult.entries.firstOrNull { it.name == item.substringAfter('~') } ?: FeedResult.NOT_CHECKED
        }
        val kinds = entries.map { item ->
            FeedKind.entries.firstOrNull { it.name == item.substringBefore('~', "") } ?: FeedKind.OTHER
        }
        return Progress(if (marker == "ok") Phase.DONE else Phase.FAILED, sources = feeds.size,
            finishedAt = time, storageLimited = marker == "storage", feeds = feeds,kinds=kinds)
    }

    internal fun encodeFinished(
        ok: Boolean, time: Long, storageLimited: Boolean, feeds: List<FeedResult>,
        kinds: List<FeedKind> = emptyList(),
    ): String {
        val marker = if (ok) "ok" else if (storageLimited) "storage" else "failed"
        return "$marker:$time:" + feeds.mapIndexed { index, result ->
            (kinds.getOrNull(index) ?: FeedKind.OTHER).name + "~" + result.name
        }.joinToString(",")
    }

    private fun revisionKey(hash: String) = "index_revision_" + hash

    fun indexRevision(ctx: Context, key: String): Long =
        statusPrefs(ctx).getLong(revisionKey(keyHash(key)), 0L)

    private fun finish(
        ctx: Context, hash: String, ok: Boolean, records: Int, storageLimited:Boolean = false,
        feeds: List<FeedResult> = emptyList(), kinds: List<FeedKind> = emptyList(),
    ) {
        val time = System.currentTimeMillis()
        progress[hash] = Progress(if (ok) Phase.DONE else Phase.FAILED, sources = feeds.size, records = records,
            finishedAt = time, storageLimited = storageLimited, feeds = feeds, kinds = kinds)
        statusPrefs(ctx).edit().putString(hash, encodeFinished(ok,time,storageLimited,feeds,kinds)).apply()
    }

    private data class Settings(
        val key: String, val urls: List<String>, val ids: Set<String>, val days: Int, val names: Set<String>,
    ) {
        fun encode(): String = JSONObject().put("key", key)
            .put("urls", JSONArray(urls)).put("ids", JSONArray(ids.sorted()))
            .put("names", JSONArray(names.sorted())).put("days", days).toString()
    }

    private fun selectionKey(hash: String) = "selected_feeds_v2_" + hash

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("eva_guide_private_v1", Context.MODE_PRIVATE)

    private fun settings(ctx: Context): Settings? = runCatching {
        val json = JSONObject(prefs(ctx).getString("active", "")!!)
        fun array(name: String): List<String> = json.optJSONArray(name)?.let { values ->
            List(values.length()) { values.getString(it) }
        }.orEmpty()
        Settings(json.getString("key"), array("urls"), array("ids").toSet(), json.getInt("days"), array("names").toSet())
    }.getOrNull()

    fun configure(
        ctx: Context, key: String, urls: List<String>, ids: Set<String>, days: Int, force: Boolean = false,
        channelNames: Set<String> = emptySet(), queueInitial: Boolean = true,
    ) {
        val options = Settings(keyHash(key), uniqueFeeds(urls.asSequence().map(String::trim)
            .filter { checkedUri(it) != null }.take(12).toList()).take(6),
            ids.asSequence().map(String::trim).filter { it.isNotEmpty() && it.length <= 512 }.distinct()
                .take(12_000).toSet(), if (days == 0) 0 else if (days <= 3) 3 else 7,
            channelNames.asSequence().filter { it.length <= 512 }.flatMap { IptvData.guideAliases(it).asSequence() }
                .distinct().take(12_000).toSet())
        val scheduler = ctx.getSystemService(JobScheduler::class.java) ?: return
        val old = synchronized(policyLock) {
            val previous = settings(ctx)
            val preferences = prefs(ctx)
            val registered = preferences.getStringSet(REGISTERED, emptySet()).orEmpty().toMutableSet()
            val editor = preferences.edit()
            val now = System.currentTimeMillis()
            val counted = preferences.getLong(SUCCESS_COUNT, 0L)
            val selected = options.urls.joinToString(",") { keyHash(it) }
            var changed = preferences.getString(selectionKey(options.key), null) != selected
            if (changed) editor.putString(selectionKey(options.key), selected)
            if (previous != options) {
                // Periodic boot recovery requires the private spec before scheduling.
                // Job extras contain an opaque hash only; never put the provider URL there.
                editor.putString("active", options.encode())
                changed = true
                if (previous != null && previous.key != options.key && previous.key in registered) {
                    editor.putLong(activeAtKey(previous.key),now).putLong(activeCountKey(previous.key),counted)
                }
            }
            if (customMode.matches(key) && (registered.add(options.key) || previous?.key != options.key)) {
                editor.putStringSet(REGISTERED,registered)
                    .putLong(activeAtKey(options.key),now).putLong(activeCountKey(options.key),counted)
                changed = true
            }
            if (changed && !editor.commit()) return
            previous
        }
        if (options.urls.isEmpty()) {
            scheduler.cancel(PERIODIC)
            scheduler.cancel(IMMEDIATE)
            return
        }
        val component = ComponentName(ctx, GuideRefreshJob::class.java)
        // Do not touch the request's age if only the channel list changed.
        if (options.days == 0) scheduler.cancel(PERIODIC)
        else if (old?.days != options.days || old.key != options.key || scheduler.getPendingJob(PERIODIC) == null) {
            val info = JobInfo.Builder(PERIODIC, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setPeriodic(options.days * DAY)
                .build()
            scheduler.schedule(info)
        }
        // Replacing a pending immediate job makes sure it sees new URLs/IDs after a settings change.
        if (old != options) scheduler.cancel(IMMEDIATE)
        val missing = if (force || (queueInitial && options.days != 0)) unindexedSources(ctx, options)
            else emptyList()
        val now = System.currentTimeMillis()
        val preference = prefs(ctx)
        fun attemptKey(hash: String) = "initial_" + options.key + "_" + hash
        if ((force || missing.any { now - preference.getLong(attemptKey(it), 0L) >= INITIAL_RETRY }) &&
            scheduler.getPendingJob(IMMEDIATE) == null) {
            progress[options.key] = Progress(Phase.QUEUED)
            try {
                if (scheduler.schedule(JobInfo.Builder(IMMEDIATE, component)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .apply { if (!force) setMinimumLatency(2_000L) }
                        .build()) != JobScheduler.RESULT_SUCCESS) {
                    finish(ctx, options.key, false, 0)
                } else if (missing.isNotEmpty()) {
                    preference.edit().apply { missing.forEach { putLong(attemptKey(it), now) } }.apply()
                }
            } catch (_: IllegalStateException) {
                finish(ctx, options.key, false, 0)
            }
        }
    }

    private fun unindexedSources(ctx: Context, options: Settings): List<String> = withIndexLease {
        val hashes = options.urls.map(::keyHash)
        val indexed = runCatching {
            openIndex(ctx, options.key)?.use { db ->
                db.rawQuery("SELECT source FROM feeds", null).use { cursor ->
                    buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }
            }.orEmpty()
        }.getOrDefault(emptySet())
        hashes.filterNot(indexed::contains)
    }

    /** Compatibility only. A complete catalog should use [readFor] per channel. */
    fun read(ctx: Context, key: String): List<TvProgramme> = withIndexLease { runCatching {
        val hash = keyHash(key)
        openIndex(ctx, hash)?.use { db ->
            db.rawQuery("""SELECT p.channel,p.start,p.stop,p.title,p.catchup,c.names,${detailColumn(db)}
                FROM programmes p JOIN feeds f ON f.source=p.source
                JOIN channels c ON c.source=p.source AND c.channel=p.channel
                ORDER BY f.rank,p.start LIMIT 8000""".trimIndent(), null).use(::rows)
        } ?: load(ctx, hash).second
    }.getOrElse { emptyList() } }

    fun readFor(ctx: Context, key: String, channel: TvChannel): List<TvProgramme> = withIndexLease { runCatching {
        if (key.isBlank()) return@runCatching emptyList()
        CachedGuides(ctx, key, System.currentTimeMillis()).use { it.programmeFor(channel) }
    }.getOrElse { emptyList() } }

    /** Search only downloaded guide data; open a single snapshot for the entire query. */
    internal fun searchDownloaded(ctx:Context,key:String,channels:List<TvChannel>,query:String,
                                  filter:ProgrammeFilter,now:Long,stopped:()->Boolean):Pair<List<ProgrammeSearchHit>,Boolean>{
        val search=ProgrammeSearch(query,filter,now)
        withIndexLease {
            CachedGuides(ctx,key,now).use { guides ->
                for(c in channels){
                    if(stopped())break
                    search.channel(c)
                    val programmes=runCatching { guides.programmeFor(c) }.getOrDefault(emptyList())
                    for(p in programmes){
                        if(stopped())break
                        search.programme(c,p)
                    }
                }
            }
        }
        return search.result() to search.truncated()
    }

    /** Local index lookup only; call off the UI thread and resolve playlist priority at the caller. */
    fun logoFor(ctx: Context, key: String, channel: TvChannel): String? = withIndexLease { runCatching {
        openIndex(ctx, keyHash(key))?.use { db ->
            if (db.version < 3) return@use null
            indexedFor(db, channel) { source, id ->
                db.rawQuery("SELECT logo FROM channels WHERE source=? AND channel=? AND logo IS NOT NULL LIMIT 1",
                    arrayOf(source, id)).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { checkedUri(it) != null } else null
                }
            }
        }
    }.getOrNull() }

    private fun <T : Any> indexedFor(
        db: SQLiteDatabase, channel: TvChannel, sources: List<String>? = null,
        namesOnly: Boolean = false, valueFor: (String, String) -> T?,
    ): T? {
            val labels = listOfNotNull(channel.name, channel.tvgName)
            val aliases = labels.map(IptvData::guideNameKey).filter(String::isNotEmpty).distinct()
            val base = labels.map(IptvData::guideBaseNameKey).filter(String::isNotEmpty).distinct()
            val candidateIds = if (namesOnly) emptyList() else
                listOfNotNull(channel.tvgId, channel.weekId).filter(String::isNotBlank).distinct()
            fun matches(source: String, names: List<String>): List<String> {
                if (names.isEmpty()) return emptyList()
                val marks = names.joinToString(",") { "?" }
                return db.rawQuery(
                    "SELECT DISTINCT channel FROM aliases WHERE source=? AND name IN (" + marks + ") LIMIT 2",
                    (listOf(source) + names).toTypedArray()
                ).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }
            }
            val ordered = sources ?: db.rawQuery("SELECT source FROM feeds ORDER BY rank,source", null).use { feeds ->
                buildList { while (feeds.moveToNext()) add(feeds.getString(0)) }
            }
            for (source in ordered) {
                    for (id in candidateIds) {
                        val found = valueFor(source, id)
                        if (found != null) return found
                    }
                    val exact = matches(source, aliases)
                    if (exact.size > 1) continue
                    val baseExact = if (exact.isEmpty() && aliases != base) matches(source, base) else emptyList()
                    if (baseExact.size > 1) continue
                    val fallback = if (exact.isEmpty() && baseExact.isEmpty()) matches(source, base.map { ":" + it }) else emptyList()
                    val match = exact.singleOrNull() ?: baseExact.singleOrNull() ?: fallback.singleOrNull()
                    if (match != null) {
                        val found = valueFor(source, match)
                        if (found != null) return found
                    }
            }
        return null
    }

    fun lastSuccess(ctx: Context, key: String): Long = withIndexLease { runCatching {
        val hash = keyHash(key)
        openIndex(ctx, hash)?.use { db ->
            db.rawQuery("SELECT MAX(updated) FROM feeds", null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        } ?: synchronized(cacheLock) {
            DataInputStream(cache(ctx, hash).openRead()).use { input ->
                if (input.readInt() == MAGIC) input.readLong() else 0L
            }
        }
    }.getOrDefault(0L) }

    /**
     * Active source order is independent of historical database rank. Extra snapshots
     * are local only, lazily opened, and reused across an entire programme search.
     */
    private class CachedGuides(val ctx: Context, key: String, val now: Long) : java.io.Closeable {
        private val hash = keyHash(key)
        private val enabled = key.isNotBlank() &&
            ctx.getSharedPreferences("private_tv_settings", Context.MODE_PRIVATE).getBoolean("guide_fallback", true)
        private val primary = prefs(ctx).getString(selectionKey(hash), null)
            ?.split(',')?.filter(validHash::matches)
        private val active = if (key.isBlank()) null else runCatching { openIndex(ctx, hash) }.getOrNull()
        private val sameIndexBackup by lazy {
            if (primary == null) emptyList() else active?.let(::recentSources).orEmpty().filterNot(primary::contains)
        }
        private val other = lazy {
            ownedFiles(ctx.noBackupFilesDir, ownedIndex).asSequence()
                .mapNotNull { f -> ownedIndex.matchEntire(f.name)?.groupValues?.get(1)?.let { f to it } }
                .filter { (_, id) -> id != hash }
                .sortedByDescending { (f, _) -> f.lastModified() }
                .take(MAX_OTHER_INDICES)
                .mapNotNull { (_, id) ->
                    val db = runCatching { openIndex(ctx, id) }.getOrNull() ?: return@mapNotNull null
                    val sources = runCatching { recentSources(db) }.getOrDefault(emptyList())
                    if (sources.isEmpty()) { db.close(); null } else db to sources
                }.toList()
        }
        private val legacy = lazy { if (active == null && key.isNotBlank()) load(ctx, hash).second else emptyList() }

        private fun recentSources(db: SQLiteDatabase) = db.rawQuery(
            "SELECT source FROM feeds WHERE updated>=? ORDER BY updated DESC,rank,source",
            arrayOf((now - 7 * DAY).toString()),
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

        fun programmeFor(channel: TvChannel): List<TvProgramme> {
            var best = emptyList<TvProgramme>()
            var quality = 0
            fun offer(list: List<TvProgramme>, backup: Boolean): List<TvProgramme>? {
                val coverage = programmeCoverage(list, now)
                if (coverage > quality) {
                    quality = coverage
                    best = if (backup) list.map { it.copy(catchupId = null, channelLogo = null) } else list
                }
                return best.takeIf { quality == 3 }
            }
            fun scan(db: SQLiteDatabase, sources: List<String>?, backup: Boolean) =
                indexedFor(db, channel, sources, namesOnly = backup) { source, id ->
                    val list = queryChannel(db, source, id)
                    if (backup && !GuideCachePolicy.sameOffset(channel, list.firstOrNull()?.channelNames.orEmpty()))
                        null
                    else offer(list, backup)
                }
            if (active != null) {
                scan(active, primary ?: if (enabled) null else recentSources(active).take(1), false)?.let { return it }
            } else if (primary == null || enabled) {
                val old = IptvData.programmesFor(channel, legacy.value)
                offer(old, backup = primary != null)?.let { return it }
            }
            if (!enabled) return best
            if (active != null) scan(active, sameIndexBackup, true)?.let { return it }
            for ((db, sources) in other.value) {
                runCatching { scan(db, sources, true) }.getOrNull()?.let { return it }
            }
            return best
        }

        override fun close() {
            if (other.isInitialized()) other.value.forEach { (db, _) -> db.close() }
            active?.close()
        }
    }

    internal fun programmeCoverage(items: List<TvProgramme>, now: Long): Int {
        if (items.any { it.startMs <= now && it.stopMs > now }) return 3
        if (items.any { it.startMs > now && it.stopMs > it.startMs }) return 2
        return if (items.isEmpty()) 0 else 1
    }

    /** Reserve equal time for subsequent sources; a stalled earlier feed cannot spend their budget. */
    internal fun sourceDeadline(now: Long, overallDeadline: Long, sourcesLeft: Int): Long =
        now + ((overallDeadline - now).coerceAtLeast(0L) / sourcesLeft.coerceAtLeast(1))

    private fun queryChannel(db: SQLiteDatabase, source: String, id: String): List<TvProgramme> =
        db.rawQuery("""SELECT p.channel,p.start,p.stop,p.title,p.catchup,c.names,${detailColumn(db)}
            FROM programmes p JOIN channels c ON c.source=p.source AND c.channel=p.channel
            WHERE p.source=? AND p.channel=? ORDER BY p.start LIMIT 7000""".trimIndent(),
            arrayOf(source, id)).use(::rows)

    private fun detailColumn(db: SQLiteDatabase) = if (db.version >= 2) "p.details" else "NULL"

    private fun rows(cursor: android.database.Cursor): List<TvProgramme> = buildList {
        val titles = HashMap<String, List<String>>()
        while (cursor.moveToNext()) {
            val namesJson = cursor.getString(5)
            val names = titles.getOrPut(namesJson) {
                val json = JSONArray(namesJson)
                List(json.length()) { json.getString(it) }
            }
            add(TvProgramme(cursor.getString(0), cursor.getLong(1), cursor.getLong(2),
                cursor.getString(3), names, if (cursor.isNull(4)) null else cursor.getString(4),
                if (cursor.isNull(6)) null else cursor.getString(6)))
        }
    }

    private fun indexFile(ctx: Context, hash: String) = File(ctx.noBackupFilesDir, "guide-v3-" + hash + ".db")

    private fun openIndex(ctx: Context, hash: String, create: Boolean = false): SQLiteDatabase? {
        val path = indexFile(ctx, hash)
        if (!create && !path.isFile) return null
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING or
            (if (create) SQLiteDatabase.CREATE_IF_NECESSARY else 0)
        val db = SQLiteDatabase.openDatabase(path.path, null, flags)
        try {
            if (create) {
                db.setMaximumSize(INDEX_LIMIT)
                db.beginTransactionNonExclusive()
                try {
                    db.execSQL("CREATE TABLE IF NOT EXISTS feeds (source TEXT PRIMARY KEY,rank INTEGER NOT NULL,updated INTEGER NOT NULL) WITHOUT ROWID")
                    db.execSQL("CREATE TABLE IF NOT EXISTS channels (source TEXT NOT NULL,channel TEXT NOT NULL,names TEXT NOT NULL,PRIMARY KEY(source,channel)) WITHOUT ROWID")
                    db.execSQL("CREATE TABLE IF NOT EXISTS aliases (source TEXT NOT NULL,name TEXT NOT NULL,channel TEXT NOT NULL,PRIMARY KEY(source,name,channel)) WITHOUT ROWID")
                    db.execSQL("""CREATE TABLE IF NOT EXISTS programmes (source TEXT NOT NULL,channel TEXT NOT NULL,
                        start INTEGER NOT NULL,stop INTEGER NOT NULL,title TEXT NOT NULL,catchup TEXT,
                        PRIMARY KEY(source,channel,start,stop)) WITHOUT ROWID""".trimIndent())
                    if (db.version < 2) {
                        db.execSQL("ALTER TABLE programmes ADD COLUMN details TEXT")
                        db.version = 2
                    }
                    if (db.version < 3) {
                        db.execSQL("ALTER TABLE channels ADD COLUMN logo TEXT")
                        db.version = 3
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            val ready = db.rawQuery("SELECT 1 FROM feeds LIMIT 1", null).use { it.moveToFirst() }
            if (!create && !ready) { db.close(); return null }
            return db
        } catch (e: Exception) {
            db.close()
            if (!create) return null
            throw e
        }
    }

    internal fun refresh(ctx: Context, timeoutAt: Long, network: Network?) {
        val options = settings(ctx) ?: return
        val now = System.currentTimeMillis()
        // Remove only temp XMLTV transfers left by process death; normal transfers close in finally.
        ownedFiles(ctx.cacheDir, ownedSpool).filter { now - it.lastModified() > 60 * 60 * 1000L }
            .forEach { it.delete() }
        pruneUnusedIndices(ctx, options.key, now)
        if (!admitGuideRefresh(ctx, options.key)) {
            if (options == settings(ctx)) finish(ctx, options.key, false, 0, storageLimited = true,
                feeds = List(options.urls.size) { FeedResult.NOT_CHECKED }, kinds = options.urls.map(::kindFor))
            return
        }
        val from = now - 7 * DAY
        val to = now + 7 * DAY
        val priority = options.urls
        val ranks = priority.map(::keyHash)
        val kinds = priority.map(::kindFor)
        var published = false
        var committedRecords = 0
        val outcomes = MutableList(priority.size) { FeedResult.NOT_CHECKED }
        try {
        withIndexLease {
        openIndex(ctx, options.key, create = true)?.use { db ->
            val cached = db.rawQuery("SELECT source FROM feeds", null).use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            for ((rank, src) in priority.withIndex()) {
                checkBudget(timeoutAt)
                if (options != settings(ctx)) return
                val deadline = sourceDeadline(android.os.SystemClock.elapsedRealtime(), timeoutAt, priority.size - rank)
                try {
                    var parsedRecords = 0
                    val committed = replaceSource(db, ranks[rank], rank, now, deadline,
                        { options == settings(ctx) }) { append ->
                        fetch(ctx, src, options.ids, options.names, from, to, deadline, network,
                            { phase, bytes, total, eta ->
                                progress[options.key] = Progress(phase, rank + 1, priority.size,
                                    bytes, total, committedRecords + parsedRecords, eta, feeds = outcomes.toList(), kinds = kinds)
                            }
                        ) { p -> append(p); parsedRecords++ }
                    }
                    if (committed) {
                        outcomes[rank] = FeedResult.UPDATED
                        committedRecords += parsedRecords
                        published = true
                        val revision = revisionKey(options.key)
                        val status = statusPrefs(ctx)
                        status.edit().putLong(revision, status.getLong(revision, 0L) + 1L).apply()
                    }
                } catch (e: Exception) {
                    if (Thread.currentThread().isInterrupted) throw e
                    outcomes[rank] = when {
                        ranks[rank] in cached -> FeedResult.KEPT_CACHE
                        e is NoProgrammeMatch -> FeedResult.NO_MATCH
                        e is SocketTimeoutException || e is GuideDeadlineExceeded -> FeedResult.TIMEOUT
                        e is IncompleteGuideTransfer -> FeedResult.INCOMPLETE
                        e is GuideResponseRejected -> FeedResult.RESPONSE
                        e is InvalidGuideDocument -> FeedResult.FORMAT
                        e is IOException -> FeedResult.NETWORK
                        else -> FeedResult.FAILED
                    }
                    reportFailure(e)
                    // Invalid or interrupted feed: transaction rolls back to its last good version.
                }
            }
            if (published && options == settings(ctx)) {
                db.beginTransactionNonExclusive()
                try {
                    for ((rank, source) in ranks.withIndex()) db.execSQL(
                        "UPDATE feeds SET rank=? WHERE source=?", arrayOf(rank, source))
                    val stored = db.rawQuery("SELECT source FROM feeds ORDER BY updated DESC,rank,source", null).use {
                        buildList { while (it.moveToNext()) add(it.getString(0)) }
                    }
                    val removed = GuideCachePolicy.evictFeeds(ranks, stored, MAX_CACHED_FEEDS)
                    removed.forEach { clearSource(db, it) }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
        }
        }
        } finally {
            if (options == settings(ctx) && !Thread.currentThread().isInterrupted) {
                finish(ctx, options.key, published, committedRecords, feeds = outcomes.toList(), kinds = kinds)
                if (published && noteSuccessfulRefresh(ctx,options)) {
                    pruneUnusedIndices(ctx, options.key, System.currentTimeMillis())
                }
            } else progress.remove(options.key)
        }
    }

    private inline fun <T> withIndexLease(block:()->T):T {
        val lease=indexGate.readLock()
        lease.lock()
        return try { block() } finally { lease.unlock() }
    }

    private fun activeAtKey(hash:String)="last_active_v1_"+hash
    private fun activeCountKey(hash:String)="last_active_count_v1_"+hash

    private fun chosenUiGuide(ctx:Context):String? {
        val ui=ctx.getSharedPreferences("private_tv_settings",Context.MODE_PRIVATE)
        if (!ui.getBoolean("custom",false)) return null // all built-ins are protected independently
        val playlist=ui.getString("playlist","").orEmpty()
        return if(playlist.isBlank())keyHash("imported") else keyHash("custom-"+keyHash(playlist).take(32))
    }

    private fun noteSuccessfulRefresh(ctx:Context,options:Settings):Boolean=synchronized(policyLock) {
        if (options != settings(ctx)) return@synchronized false
        val chosen=chosenUiGuide(ctx)
        if (chosen!=null && chosen!=options.key || chosen==null && options.key !in permanentModes)
            return@synchronized false
        val p=prefs(ctx)
        val prior=p.getLong(SUCCESS_COUNT,0L)
        val next=if(prior==Long.MAX_VALUE)prior else prior+1L
        val editor=p.edit().putLong(SUCCESS_COUNT,next)
        if(options.key in p.getStringSet(REGISTERED,emptySet()).orEmpty()){
            editor.putLong(activeAtKey(options.key),System.currentTimeMillis())
                .putLong(activeCountKey(options.key),next)
        }
        editor.commit()
    }

    private fun ownedFiles(directory:File, pattern:Regex):List<File> {
        val root=directory.canonicalFile
        return root.listFiles()?.filter{
            pattern.matches(it.name) && it.isFile && it.canonicalFile == it.absoluteFile
        }.orEmpty()
    }

    private fun epgBytes(ctx:Context):Long =
        (ownedFiles(ctx.noBackupFilesDir,ownedDb) + ownedFiles(ctx.noBackupFilesDir,ownedLegacy) +
            ownedFiles(ctx.cacheDir,ownedSpool)).sumOf{it.length()}

    private fun refreshHeadroom(ctx:Context, hash:String):Long {
        val current=indexFile(ctx,hash).length().coerceAtLeast(0L)
        val databaseGrowth=(INDEX_LIMIT-current).coerceAtLeast(0L)
        // SQLite's WAL is transient and can exceed an estimate. Count a full index's
        // worth of journal writes plus transfer and slack before admitting a refresh.
        return databaseGrowth + INDEX_LIMIT + MAX_TRANSFER + 32L*MiB
    }

    private fun admitGuideRefresh(ctx:Context,hash:String):Boolean=runCatching {
        val headroom=refreshHeadroom(ctx,hash)
        val free=minOf(ctx.noBackupFilesDir.usableSpace,ctx.cacheDir.usableSpace)
        epgBytes(ctx) + headroom <= EPG_WORKING_BUDGET && free >= headroom + FREE_FLOOR
    }.getOrDefault(false)

    private fun pruneUnusedIndices(ctx:Context,refreshHash:String,now:Long) {
        runCatching {
            // Do not delete when a visible Activity could be changing playlists.
            val state=ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(state)
            if (state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) return
            val exclusive=indexGate.writeLock()
            if(!exclusive.tryLock()) return // never wait on a reader or an active SQLite connection
            try {
                synchronized(policyLock) {
                    val configured=settings(ctx)?.key ?: return@synchronized
                    if(configured!=refreshHash)return@synchronized
                    val protected=permanentModes + setOfNotNull(configured,chosenUiGuide(ctx))
                    val p=prefs(ctx)
                    val registered=p.getStringSet(REGISTERED,emptySet()).orEmpty().toMutableSet()
                    val done=p.getLong(SUCCESS_COUNT,0L)
                    val low=minOf(ctx.noBackupFilesDir.usableSpace,ctx.cacheDir.usableSpace)<LOW_FREE ||
                        epgBytes(ctx)+refreshHeadroom(ctx,configured)>EPG_WORKING_BUDGET
                    val days=if(low)LOW_SPACE_KEEP_DAYS else KEEP_DAYS
                    val candidates=registered.asSequence().filter{validHash.matches(it)&&it !in protected}
                        .map{it to p.getLong(activeAtKey(it),0L)}
                        .filter{(hash,at)->
                            val checkpoint=p.getLong(activeCountKey(hash),-1L)
                            at>0L && at<=now && now-at>=days*DAY &&
                                checkpoint>=0L && checkpoint<=done && done-checkpoint>=MIN_LATER_SUCCESSES
                        }.sortedBy{it.second}.take(2).toList()
                    val root=ctx.noBackupFilesDir.canonicalFile
                    val editor=p.edit()
                    for((hash,_) in candidates){
                        if(hash==settings(ctx)?.key || hash==chosenUiGuide(ctx))continue
                        val db="guide-v3-${hash}.db"
                        val legacy="guide-${hash}.cache"
                        val names=listOf(db,db+"-wal",db+"-shm",db+"-journal",legacy,legacy+".new",legacy+".bak")
                        val artifacts=names.map{File(root,it)}
                        // Exact schema members only; refuse paths resolving outside the sandbox or via symlinks.
                        if(artifacts.any{it.canonicalFile!=it.absoluteFile || it.exists()&&!it.isFile})continue
                        if(artifacts.all{!it.exists()||it.delete()}){
                            registered.remove(hash)
                            editor.remove(activeAtKey(hash)).remove(activeCountKey(hash)).remove(selectionKey(hash))
                        }
                    }
                    editor.putStringSet(REGISTERED,registered).apply()
                }
            } finally { exclusive.unlock() }
        }.onFailure(::reportFailure)
    }

    private fun clearSource(db: SQLiteDatabase, source: String) {
        for (table in listOf("programmes", "channels", "aliases", "feeds"))
            db.delete(table, "source=?", arrayOf(source))
    }

    // An uncommitted WAL transaction is the disk-backed staging area. Other connections
    // can still read the old guide while this source downloads, parses and inserts.
    private fun replaceSource(
        db: SQLiteDatabase, source: String, rank: Int, now: Long, timeoutAt: Long,
        stillCurrent: () -> Boolean, produce: ((TvProgramme) -> Unit) -> Unit,
    ): Boolean {
        val channels = HashSet<String>()
        var count = 0
        var descriptionBudget = 32 * 1024 * 1024
        db.beginTransactionNonExclusive()
        try {
            clearSource(db, source)
            db.compileStatement("INSERT OR REPLACE INTO programmes(source,channel,start,stop,title,catchup,details) VALUES(?,?,?,?,?,?,?)").use { item ->
                db.compileStatement("INSERT OR IGNORE INTO aliases VALUES(?,?,?)").use { alias ->
                    db.compileStatement("INSERT INTO channels(source,channel,names,logo) VALUES(?,?,?,?)").use { channel ->
                        produce { p ->
                            if (++count > 650_000) throw InterruptedIOException("Guide record limit")
                            if (count % 512 == 0) checkBudget(timeoutAt)
                            if (channels.add(p.channelId)) {
                                val names = p.channelNames.take(24)
                                channel.bindString(1, source)
                                channel.bindString(2, p.channelId)
                                channel.bindString(3, JSONArray(names).toString())
                                if (p.channelLogo != null) channel.bindString(4, p.channelLogo) else channel.bindNull(4)
                                channel.execute()
                                val observed = names + p.channelId
                                val matches = observed.map(IptvData::guideNameKey).filter(String::isNotEmpty).distinct()
                                val derived = observed.map(IptvData::guideBaseNameKey).filter(String::isNotEmpty).distinct()
                                for (name in matches + derived.map { ":" + it }) {
                                    alias.bindString(1, source)
                                    alias.bindString(2, name)
                                    alias.bindString(3, p.channelId)
                                    alias.execute()
                                }
                            }
                            item.bindString(1, source)
                            item.bindString(2, p.channelId)
                            item.bindLong(3, p.startMs)
                            item.bindLong(4, p.stopMs)
                            item.bindString(5, p.title)
                            if (p.catchupId != null) item.bindString(6, p.catchupId) else item.bindNull(6)
                            val details = p.description?.take(900)?.takeIf { it.length * 3 <= descriptionBudget }
                            if (details != null) {
                                descriptionBudget -= details.length * 3
                                item.bindString(7, details)
                            } else item.bindNull(7)
                            item.execute()
                        }
                    }
                }
            }
            checkBudget(timeoutAt)
            if (!stillCurrent()) return false
            if (count == 0) throw NoProgrammeMatch()
            db.execSQL("INSERT INTO feeds VALUES(?,?,?)", arrayOf(source, rank, now))
            db.setTransactionSuccessful()
            return true
        } finally { db.endTransaction() }
    }

    private fun checkedUri(raw: String): URI? = GuideHttpPolicy.checkedUri(raw)

    private fun fetch(
        ctx: Context, raw: String, ids: Set<String>, names: Set<String>, from: Long, to: Long,
        timeoutAt: Long, network: Network?,
        report: (Phase, Long, Long, Long?) -> Unit, append: (TvProgramme) -> Unit,
    ) {
        val attempts = transferTargets(raw)
        for ((attempt, target) in attempts.withIndex()) {
            try {
                val rangeRetry = attempt > 0 && GuideTransferRules.isEpgOne(raw)
                fetchOnce(ctx,target,ids,names,from,to,timeoutAt,network,report,append,rangeRetry)
                return
            } catch (error: IOException) {
                val transient = error is SocketTimeoutException || error is IncompleteGuideTransfer ||
                    (GuideTransferRules.isEpgOne(raw) && error is java.net.SocketException) ||
                    (target != attempts.last() && error is GuideResponseRejected)
                if (!transient || attempt == attempts.lastIndex || Thread.currentThread().isInterrupted ||
                    timeoutAt - android.os.SystemClock.elapsedRealtime() < 25_000L) throw error
            }
        }
    }

    private fun fetchOnce(
        ctx: Context, raw: String, ids: Set<String>, names: Set<String>, from: Long, to: Long,
        timeoutAt: Long, network: Network?,
        report: (Phase, Long, Long, Long?) -> Unit, append: (TvProgramme) -> Unit, rangeRetry:Boolean,
    ) {
        var url = checkedUri(raw) ?: return
        report(Phase.DOWNLOAD, 0, 0, null)
        repeat(4) {
            checkBudget(timeoutAt)
            val endpoint = url.toURL()
            val conn = (network?.openConnection(endpoint) ?: endpoint.openConnection()) as HttpURLConnection
            try {
                fun remainingTimeout(max: Int): Int =
                    (timeoutAt - android.os.SystemClock.elapsedRealtime()).coerceIn(1L, max.toLong()).toInt()
                conn.connectTimeout = remainingTimeout(12_000)
                conn.readTimeout = remainingTimeout(24_000)
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.setRequestProperty("Accept-Encoding", "identity")
                conn.setRequestProperty("Accept", GuideHttpPolicy.ACCEPT)
                conn.setRequestProperty("User-Agent", "Televa XMLTV")
                if(rangeRetry){
                    conn.setRequestProperty("Range","bytes=0-")
                    conn.setRequestProperty("Connection","close")
                }
                val status = conn.responseCode
                if (status in GuideHttpPolicy.redirects) {
                    url = GuideHttpPolicy.redirect(url,conn.getHeaderField("Location"))
                        ?: throw GuideResponseRejected()
                    return@repeat
                }
                val declared = conn.getHeaderField("Content-Length")?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
                val length = when {
                    status == 200 -> declared
                    status == 206 && rangeRetry -> GuideTransferRules.completeRange(
                        conn.getHeaderField("Content-Range"), declared) ?: throw GuideResponseRejected()
                    else -> throw GuideResponseRejected()
                }
                if (length > MAX_TRANSFER) throw GuideResponseRejected()
                val spool = File.createTempFile("epg-stage-", ".tmp", ctx.cacheDir)
                try {
                    val down = Meter(Phase.DOWNLOAD, length, report)
                    conn.inputStream.use { input ->
                        spool.outputStream().buffered().use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                checkBudget(timeoutAt)
                                val n = try { input.read(buffer) }
                                catch (e: java.net.ProtocolException) { throw IncompleteGuideTransfer(e) }
                                catch (e: java.io.EOFException) { throw IncompleteGuideTransfer(e) }
                                catch (e: java.net.SocketException) {
                                    if(down.bytes>0)throw IncompleteGuideTransfer(e) else throw e
                                }
                                if (n < 0) break
                                down.add(n)
                                if (down.bytes > MAX_TRANSFER) throw InterruptedIOException("Guide transfer limit")
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                    if (down.bytes == 0L || (length > 0 && down.bytes != length)) throw IncompleteGuideTransfer()
                    val meter = Meter(Phase.MATCH, down.bytes, report)
                    val input = object : FilterInputStream(spool.inputStream()) {
                        override fun read(): Int {
                            checkBudget(timeoutAt)
                            return `in`.read().also { if (it >= 0) meter.add(1) }
                        }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            checkBudget(timeoutAt)
                            return `in`.read(b, off, len).also { if (it > 0) meter.add(it) }
                        }
                    }
                    try { IptvData.parseGuide(input, ids, from, to, channelNames = names, onProgramme = append) }
                    catch(e: InterruptedIOException){ throw e }
                    catch(e: org.xml.sax.SAXException){
                        val interrupted=generateSequence<Throwable>(e){it.cause?.takeUnless{c->c===it}}.take(8)
                            .filterIsInstance<InterruptedIOException>().firstOrNull()
                        if(interrupted!=null)throw interrupted
                        throw InvalidGuideDocument(e)
                    }
                    catch(e: IOException){ throw InvalidGuideDocument(e) }
                    report(Phase.SAVING, 0, 0, null)
                } finally { spool.delete() }
                return
            } finally {
                conn.disconnect()
            }
        }
        return
    }

    /** Measure actual bytes of this phase, not a guessed whole-job percentage. */
    private class Meter(
        val phase: Phase, val total: Long, val report: (Phase, Long, Long, Long?) -> Unit,
    ) {
        var bytes = 0L
            private set
        private val started = android.os.SystemClock.elapsedRealtime()
        private var last = started
        init { report(phase, 0, total, null) }

        fun add(n: Int) {
            bytes += n
            val now = android.os.SystemClock.elapsedRealtime()
            if (bytes != n.toLong() && now - last < 240L) return
            last = now
            val elapsed = now - started
            val eta = if (phase == Phase.DOWNLOAD && total > bytes && elapsed >= 3500L && bytes >= 1024 * 1024L) {
                ((total - bytes) * elapsed / bytes / 1000L).takeIf { it in 2..3600 }
            } else null
            report(phase, bytes, total, eta)
        }
    }

    private fun checkBudget(until: Long) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Guide refresh interrupted")
        if (android.os.SystemClock.elapsedRealtime() > until) throw GuideDeadlineExceeded()
    }

    private fun cache(ctx: Context, hash: String): AtomicFile =
        AtomicFile(File(ctx.noBackupFilesDir, "guide-" + hash + ".cache"))

    private fun keyHash(key: String) = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun load(ctx: Context, hash: String): Pair<Long, List<TvProgramme>> = synchronized(cacheLock) { runCatching {
        DataInputStream(BufferedInputStream(cache(ctx, hash).openRead())).use { input ->
            require(input.readInt() == MAGIC)
            val timestamp = input.readLong()
            val n = input.readInt()
            require(n in 1..MAX_RECORDS)
            timestamp to List(n) {
                val id = input.readUTF()
                val start = input.readLong()
                val stop = input.readLong()
                val title = input.readUTF()
                val names = input.readUnsignedByte()
                require(names <= 24)
                val display = List(names) { input.readUTF() }
                val catchup = input.readUTF().ifEmpty { null }
                TvProgramme(id, start, stop, title, display, catchup)
            }
        }
    }.getOrElse { 0L to emptyList() } }


}

class GuideRefreshJob : JobService() {
    private val worker = Executors.newSingleThreadExecutor()
    private val jobs = mutableMapOf<Int, Future<*>>()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onStartJob(params: JobParameters): Boolean {
        jobs[params.jobId]?.cancel(true)
        lateinit var task: Future<*>
        task = worker.submit {
            // Background guide parsing yields CPU to the player without modifying its quality.
            runCatching { android.os.Process.setThreadPriority(4) }
            val until = android.os.SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(8)
            val network = if (Build.VERSION.SDK_INT >= 28) params.network else null
            runCatching { GuideJobs.refresh(applicationContext, until, network) }.onFailure(GuideJobs::reportFailure)
            handler.post {
                if (jobs[params.jobId] === task) {
                    jobs.remove(params.jobId)
                    jobFinished(params, false)
                }
            }
        }
        jobs[params.jobId] = task
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel(true)
        return true
    }

    override fun onDestroy() {
        jobs.clear()
        worker.shutdownNow()
        super.onDestroy()
    }
}
