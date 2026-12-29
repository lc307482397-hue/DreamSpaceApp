package com.dreamspace.app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 观看历史：点一条就直接进播放器，并从上次看到的位置接着播。
 *
 * 进度由 [PlayerActivity] 每 5 秒写一次；这里只负责展示和跳转，
 * 播放地址每次重新解析，所以隔多久点进来都能放。
 */
class HistoryActivity : BaseActivity() {

    override val immersiveStatusBar: Boolean = false

    private lateinit var rv: RecyclerView
    private lateinit var emptyTip: TextView
    private val items = ArrayList<WatchHistory.Entry>()
    private val adapter = HistoryAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_history)

        val toolbar = findViewById<Toolbar>(R.id.histToolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "观看历史"
        val baseH = toolbar.layoutParams.height
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.histRoot)) { _, insets ->
            val sb = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            toolbar.layoutParams = toolbar.layoutParams.apply { height = baseH + sb }
            toolbar.setPadding(toolbar.paddingLeft, sb, toolbar.paddingRight, toolbar.paddingBottom)
            insets
        }

        rv = findViewById(R.id.histRv)
        emptyTip = findViewById(R.id.histEmpty)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter

        findViewById<View>(R.id.histClear).setOnClickListener { confirmClear() }
        reload()
    }

    override fun onResume() {
        super.onResume()
        // 从播放器回来，进度已经变了
        reload()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    private fun reload() {
        items.clear()
        items.addAll(WatchHistory.all())
        adapter.notifyDataSetChanged()
        emptyTip.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        rv.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun confirmClear() {
        if (items.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("清空观看历史")
            .setMessage("将删除全部 ${items.size} 条记录，不影响收藏。")
            .setPositiveButton("清空") { _, _ ->
                WatchHistory.clear()
                reload()
                Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(e: WatchHistory.Entry) {
        AlertDialog.Builder(this)
            .setTitle("删除这条记录")
            .setMessage("「${e.title.ifEmpty { "未命名" }}」")
            .setPositiveButton("删除") { _, _ ->
                WatchHistory.remove(e.pid, e.ep)
                reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private inner class HistoryAdapter : RecyclerView.Adapter<HistoryAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.histCover)
            val title: TextView = v.findViewById(R.id.histTitle)
            val sub: TextView = v.findViewById(R.id.histSub)
            val bar: ProgressBar = v.findViewById(R.id.histProgress)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(this@HistoryActivity)
                .inflate(R.layout.item_history, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val e = items[position]
            val name = e.title.ifEmpty { "未命名" }
            h.title.text = name
            h.sub.text = subtitle(e)
            h.bar.progress = (e.progress * 1000).toInt()

            val ph = PosterPlaceholder(this@HistoryActivity, name)
            if (e.cover.isNotEmpty()) {
                // 旧记录里存的是换域名前的 s.tutu.pm 地址，原地改写
                val url = e.cover.replace("https://s.tutu.pm", Site.IMGHOST)
                Glide.with(this@HistoryActivity).load(url)
                    .placeholder(ph).error(ph).centerCrop().into(h.cover)
            } else {
                Glide.with(this@HistoryActivity).clear(h.cover)
                h.cover.setImageDrawable(ph)
            }

            h.itemView.setOnClickListener {
                // 直接播，带上次进度（0 = 从头）
                PlayerActivity.start(this@HistoryActivity, e.pid, e.ep, e.pos)
            }
            h.itemView.setOnLongClickListener {
                confirmDelete(e)
                true
            }
        }
    }

    /** 副标题要短：「第12集 · 18:05/45:30」，太长了在 180dp 里会被截断 */
    private fun subtitle(e: WatchHistory.Entry): String {
        val parts = ArrayList<String>()
        if (e.ep > 1) parts.add("第${e.ep}集")
        when {
            e.dur > 0 && e.pos <= 0 -> parts.add("已看完 · ${ago(e.updatedAt)}")
            e.dur > 0 -> parts.add("${clock(e.pos)}/${clock(e.dur)}")
            else -> parts.add(ago(e.updatedAt))
        }
        return parts.joinToString(" · ")
    }

    private fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.CHINA, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.CHINA, "%d:%02d", m, sec)
    }

    private fun ago(t: Long): String {
        val d = System.currentTimeMillis() - t
        return when {
            d < 60_000L -> "刚刚"
            d < 3_600_000L -> "${d / 60_000L} 分钟前"
            d < 86_400_000L -> "${d / 3_600_000L} 小时前"
            d < 7 * 86_400_000L -> "${d / 86_400_000L} 天前"
            else -> SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(t))
        }
    }
}
