package com.dreamspace.app

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 安全验证诊断日志（环形缓冲，最多保留 80 条）。
 *
 * 目的：站点改规则导致进不去时，用户截图「我的 → 验证诊断」即可定位，
 * 不用再在电脑上反复抓包比对。记录的是每次过验的档位、耗时、HTTP 状态、
 * 服务端返回摘要，以及是否走了 WebView 兜底。
 */
object PowLog {

    private const val MAX = 80
    private const val PREFS = "pow_diag"

    private val items = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        prefs = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs?.getString("lines", "") ?: ""
        synchronized(items) {
            raw.lineSequence().forEach { if (it.isNotBlank()) items.addLast(it) }
        }
    }

    fun add(msg: String) {
        val line = fmt.format(Date()) + "  " + msg
        synchronized(items) {
            items.addLast(line)
            while (items.size > MAX) items.removeFirst()
            prefs?.edit()?.putString("lines", items.joinToString("\n"))?.apply()
        }
    }

    fun dump(): String = synchronized(items) {
        if (items.isEmpty()) "暂无记录。\n\n下次启动或刷新时会自动记录安全验证过程。" else items.joinToString("\n")
    }

    fun clear() {
        synchronized(items) {
            items.clear()
            prefs?.edit()?.putString("lines", "")?.apply()
        }
    }
}
