package ru.jeronimo701.evatv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Programme metadata only. Provider URLs, tokens, artwork and media are never persisted here. */
internal data class SavedTvProgramme(
    val profile:String,
    val channelKey:String,
    val channelName:String,
    val programmeChannel:String,
    val title:String,
    val start:Long,
    val stop:Long,
) {
    fun sameSlot(other:SavedTvProgramme):Boolean =
        profile==other.profile && channelKey==other.channelKey && start==other.start
}

internal enum class WatchLaterTiming { LIVE, UPCOMING, PAST }

internal fun watchLaterTiming(saved:SavedTvProgramme, now:Long):WatchLaterTiming =
    when {
        now < saved.start -> WatchLaterTiming.UPCOMING
        now < saved.stop -> WatchLaterTiming.LIVE
        else -> WatchLaterTiming.PAST
    }

internal fun watchLaterOrdered(items:List<SavedTvProgramme>, profile:String, now:Long):List<SavedTvProgramme> =
    items.sortedWith(
        compareBy<SavedTvProgramme> { it.profile != profile }
            .thenBy { watchLaterTiming(it,now).ordinal }
            .thenBy { if (it.stop<=now) -it.start else it.start }
            .thenBy { it.title }
    )

internal class WatchLaterStore(context: Context) {
    enum class AddResult { ADDED, ALREADY, FULL }

    private val prefs=context.getSharedPreferences("eva_watch_later_v1",Context.MODE_PRIVATE)
    private companion object {
        const val KEY="programmes"
        const val LIMIT=120
    }

    fun items():List<SavedTvProgramme> = runCatching {
        val stored=JSONArray(prefs.getString(KEY,null) ?: "[]")
        buildList {
            for(i in 0 until minOf(stored.length(),LIMIT)){
                val row=stored.optJSONObject(i) ?: continue
                val profile=row.optString("profile")
                val key=row.optString("channel")
                val channelName=row.optString("channel_name")
                val title=row.optString("title")
                val start=row.optLong("start")
                val stop=row.optLong("stop")
                if(profile.isBlank()||key.isBlank()||channelName.isBlank()||title.isBlank()||start<=0||stop<=start)continue
                add(SavedTvProgramme(profile.take(80),key.take(80),channelName.take(160),
                    row.optString("programme_channel").take(240),title.take(300),start,stop))
            }
        }
    }.getOrDefault(emptyList())

    fun add(item:SavedTvProgramme):AddResult {
        val rows=items()
        if(rows.any(item::sameSlot))return AddResult.ALREADY
        if(rows.size>=LIMIT)return AddResult.FULL
        write(rows+item)
        return AddResult.ADDED
    }

    fun remove(item:SavedTvProgramme) {
        write(items().filterNot(item::sameSlot))
    }

    private fun write(items:List<SavedTvProgramme>){
        val out=JSONArray()
        items.forEach{ item ->
            out.put(JSONObject().put("profile",item.profile).put("channel",item.channelKey)
                .put("channel_name",item.channelName).put("programme_channel",item.programmeChannel)
                .put("title",item.title).put("start",item.start).put("stop",item.stop))
        }
        prefs.edit().putString(KEY,out.toString()).apply()
    }
}
