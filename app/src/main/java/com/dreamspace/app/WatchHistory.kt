package com.dreamspace.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 观看历史。
 *
 * 只存「恢复播放必需」的东西：线路 id + 集数 + 进度 + 标题封面。
 * 播放地址不存 —— 站点直链有时效，每次点进去都由 [Site.play] 重新解析，
 * 这样隔几天再点也不会因为直链过期而放不出来。
 */
object WatchHistory {

    data class Entry(
        val pid: String,
        val ep: Int,
        val title: String,
        val cover: String,
        val pos: Long,
        val dur: Long,
        val updatedAt: Long
    ) {
        val progress: Float
            get() = if (dur <= 0) 0f else (pos.toFloat() / dur).coerceIn(0f, 1f)
    }

    private const val PREF = "watch_history"
    private const val KEY = "list"
    private const val MAX = 100

    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs == null) {
            prefs = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        }
    }

    /** 全部记录，最近看的在前 */
    fun all(): List<Entry> {
        val raw = prefs?.getString(KEY, "") ?: return emptyList()
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<Entry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pid = o.optString("pid")
                if (pid.isEmpty()) continue
                out.add(
                    Entry(
                        pid = pid,
                        ep = o.optInt("ep", 1),
                        title = o.optString("title"),
                        cover = o.optString("cover"),
                        pos = o.optLong("pos"),
                        dur = o.optLong("dur"),
                        updatedAt = o.optLong("at")
                    )
                )
            }
        } catch (e: Exception) { }
        return out
    }

    /** 同一线路同一集只留一条，最近看的置顶 */
    fun save(e: Entry) {
        val list = all().filterNot { it.pid == e.pid && it.ep == e.ep }.toMutableList()
        list.add(0, e)
        while (list.size > MAX) list.removeAt(list.size - 1)
        write(list)
    }

    fun remove(pid: String, ep: Int) {
        write(all().filterNot { it.pid == pid && it.ep == ep })
    }

    fun clear() = write(emptyList())

    private fun write(list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject().apply {
                put("pid", e.pid)
                put("ep", e.ep)
                put("title", e.title)
                put("cover", e.cover)
                put("pos", e.pos)
                put("dur", e.dur)
                put("at", e.updatedAt)
            })
        }
        prefs?.edit()?.putString(KEY, arr.toString())?.apply()
    }
}
