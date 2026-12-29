package com.dreamspace.app

import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 我的收藏：网格 + 长按取消收藏 + 分页 */
class FavoriteActivity : BaseActivity() {

    /** 收藏页：内容延伸到状态栏下，但状态栏用页面底色 + 深色图标 */
    override val immersiveStatusBar: Boolean = false

    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var rv: RecyclerView
    private lateinit var emptyTip: TextView

    private val items = ArrayList<Site.Item>()
    private lateinit var adapter: CardAdapter
    private var page = 1
    private var pages = 1
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_favorite)
        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.favToolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "我的收藏"
        val baseToolbarH = toolbar.layoutParams.height
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
            findViewById(R.id.favRoot)
        ) { _, insets ->
            val sb = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
            toolbar.layoutParams = toolbar.layoutParams.apply { height = baseToolbarH + sb }
            toolbar.setPadding(toolbar.paddingLeft, sb, toolbar.paddingRight, toolbar.paddingBottom)
            insets
        }
        swipe = findViewById(R.id.favSwipe)
        rv = findViewById(R.id.favRv)
        emptyTip = findViewById(R.id.favEmpty)

        adapter = CardAdapter(items,
            onClick = { item -> DetailActivity.start(this, item.ty, item.id) },
            onLongClick = { item -> confirmRemove(item) },
            spanCount = 3
        )
        rv.layoutManager = GridLayoutManager(this, 3)
        rv.adapter = adapter
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv2: RecyclerView, dx: Int, dy: Int) {
                val lm = rv2.layoutManager as? GridLayoutManager ?: return
                if (!loading && page < pages && lm.findLastVisibleItemPosition() >= items.size - 6) {
                    load(page + 1, false)
                }
            }
        })
        swipe.setOnRefreshListener { load(1, true) }
        swipe.setColorSchemeColors(getColor(R.color.accent))
        load(1, true)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    private fun confirmRemove(item: Site.Item) {
        AlertDialog.Builder(this)
            .setTitle("取消收藏")
            .setMessage("将「${item.title}」从收藏中移除？")
            .setPositiveButton("移除") { _, _ ->
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { Site.favoriteToggle(item.ty, item.id, false) }
                    if (ok) {
                        Toast.makeText(this@FavoriteActivity, "已移除", Toast.LENGTH_SHORT).show()
                        load(1, true)
                    } else {
                        Toast.makeText(this@FavoriteActivity, "操作失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun load(p: Int, replace: Boolean) {
        if (loading) return
        loading = true
        lifecycleScope.launch {
            if (replace) swipe.isRefreshing = true
            try {
                val r = withContext(Dispatchers.IO) { Site.favorites(p) }
                if (replace) items.clear()
                items.addAll(r.section.items())
                page = p
                pages = r.pages
                adapter.notifyDataSetChanged()
                emptyTip.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: Exception) {
                Toast.makeText(this@FavoriteActivity, "加载失败：${e.message}", Toast.LENGTH_SHORT).show()
            }
            loading = false
            swipe.isRefreshing = false
        }
    }
}
