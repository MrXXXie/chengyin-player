package dev.localaudio.player.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Local outcome history only. No paths, tags, raw responses or lyrics. */
internal object MatchHistory {
    data class Entry(val time: Long, val id: Long, val result: String) {
        fun label() = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))
    }

    private fun prefs(context: Context) = context.getSharedPreferences("match_history", 0)

    @Synchronized fun read(context: Context): List<Entry> {
        val cutoff = System.currentTimeMillis() - 90L * 86400000L
        val rows = runCatching { JSONArray(prefs(context).getString("rows", "[]")) }.getOrElse { JSONArray() }
        val result = (0 until minOf(500, rows.length())).mapNotNull { i ->
            val o = rows.optJSONObject(i) ?: return@mapNotNull null
            Entry(o.optLong("time"),o.optLong("id"),o.optString("result")).takeIf { it.time >= cutoff }
        }
        if (result.size != rows.length()) write(context, result)
        return result
    }

    private fun write(context: Context, rows: List<Entry>) {
        val json = JSONArray()
        rows.forEach { json.put(JSONObject().put("time", it.time).put("id", it.id).put("result", it.result)) }
        prefs(context).edit().putString("rows", json.toString()).apply()
    }

    @Synchronized fun add(context: Context, id: Long, result: String) {
        write(context, listOf(Entry(System.currentTimeMillis(), id, result)) + read(context).take(499))
    }

    @Synchronized fun clear(context: Context) { prefs(context).edit().remove("rows").apply() }
}
