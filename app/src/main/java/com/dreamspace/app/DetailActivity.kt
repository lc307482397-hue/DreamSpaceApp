package com.dreamspace.app

import android.app.Dialog
import android.os.Bundle
import android.view.MenuItem
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 详情页：元数据 + 评分 + 简介 + 磁力/网盘/在线播放 + 相关推荐 + 收藏 */
class DetailActivity : BaseActivity() {

    /** 详情页：内容延伸到状态栏下，状态栏用页面底色 + 深色图标 */
    override val immersiveStatusBar: Boolean = false

    private lateinit var poster: ImageView
    private lateinit var titleView: TextView
    private lateinit var subView: TextView
    private lateinit var scoreRow: LinearLayout
    private lateinit var metaBox: LinearLayout
    private lateinit var summary: TextView
    private lateinit var summaryToggle: TextView
    private lateinit var tabs: TabLayout
    private lateinit var tabOnline: LinearLayout
    private lateinit var tabMagnet: RecyclerView
    private lateinit var tabPan: LinearLayout
    private lateinit var cbRow: RecyclerView
    private lateinit var favBtn: TextView
    private lateinit var loading: android.widget.ProgressBar

    private var dir = "mv"
    private var id = ""
    private var data: Site.DetailData? = null
    private var down: Site.Downurl? = null
    private var loadedDown = false

    companion object {
        fun start(ctx: android.content.Context, dir: String, id: String) {
            ctx.startActivity(
                android.content.Intent(ctx, DetailActivity::class.java)
                    .putExtra("dir", dir).putExtra("id", id)
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_detail)
        dir = intent.getStringExtra("dir") ?: "mv"
        id = intent.getStringExtra("id") ?: ""
        poster = findViewById(R.id.dPoster)
        val posterSh = poster as? com.google.android.material.imageview.ShapeableImageView
        if (posterSh != null) {
            posterSh.shapeAppearanceModel = posterSh.shapeAppearanceModel.toBuilder()
                .setAllCornerSizes(8f * resources.displayMetrics.density).build()
        }
        titleView = findViewById(R.id.dTitle)
        subView = findViewById(R.id.dSub)
        scoreRow = findViewById(R.id.dScores)
        metaBox = findViewById(R.id.dMeta)
        summary = findViewById(R.id.dSummary)
        summaryToggle = findViewById(R.id.dSummaryToggle)
        tabs = findViewById(R.id.dTabs)
        tabOnline = findViewById(R.id.dTabOnline)
        tabMagnet = findViewById(R.id.dTabMagnet)
        tabPan = findViewById(R.id.dTabPan)
        cbRow = findViewById(R.id.dCbRow)
        favBtn = findViewById(R.id.dFav)
        loading = findViewById(R.id.dLoading)

        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.dToolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "详情"

        // 沉浸式：工具栏顶部补状态栏高度（背景是上深下透的渐变，白色图标清晰）
        val baseToolbarH = toolbar.layoutParams.height
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
            findViewById(R.id.dRoot)
        ) { _, insets ->
            val sb = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
            toolbar.layoutParams = toolbar.layoutParams.apply { height = baseToolbarH + sb }
            toolbar.setPadding(toolbar.paddingLeft, sb, toolbar.paddingRight, toolbar.paddingBottom)
            insets
        }

        summaryToggle.setOnClickListener {
            if (summary.maxLines == 4) {
                summary.maxLines = Int.MAX_VALUE
                summaryToggle.text = "收起"
            } else {
                summary.maxLines = 4
                summaryToggle.text = "展开"
            }
        }
        favBtn.setOnClickListener { toggleFav() }

        tabs.addTab(tabs.newTab().setText("在线播放"))
        tabs.addTab(tabs.newTab().setText("磁力资源"))
        tabs.addTab(tabs.newTab().setText("网盘资源"))
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) { showTab(t.position) }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {}
        })

        load()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    private fun load() {
        lifecycleScope.launch {
            try {
                val d = withContext(Dispatchers.IO) { Site.detail(dir, id) }
                data = d
                bindDetail(d)
                loadedDown = false
                loadDown()
            } catch (e: Exception) {
                Toast.makeText(this@DetailActivity, "加载失败：${e.message}", Toast.LENGTH_SHORT).show()
            }
            loading.visibility = View.GONE
        }
    }

    private fun loadDown() {
        if (loadedDown) return
        loadedDown = true
        lifecycleScope.launch {
            try {
                val du = withContext(Dispatchers.IO) { Site.downurl(dir, id) }
                down = du
                bindDown(du)
            } catch (e: Exception) {
                Toast.makeText(this@DetailActivity, "资源加载失败：${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun bindDetail(d: Site.DetailData) {
        val ph = PosterPlaceholder(this, d.title)
        Glide.with(poster).load(Site.img(d.dir, d.id, 384))
            .placeholder(ph).error(ph).centerCrop().into(poster)
        titleView.text = d.title
        subView.text = buildString {
            if (d.ename.isNotEmpty()) append(d.ename)
            if (d.year > 0) append(if (d.ename.isEmpty()) "${d.year}" else " (${d.year})")
        }
        // 评分（三卡等宽）
        scoreRow.removeAllViews()
        val (db, dbR) = d.pfDb()
        val (im, imR) = d.pfIm()
        val (ro, roR) = d.pfRotten()
        addScore("豆瓣 $db", "#FFB14E", "$dbR 人评")
        if (im != "--") addScore("IMDb $im", "#F5C518", "$imR 人评")
        if (ro.isNotEmpty()) addScore("新鲜度 $ro%", "#FF6B6B", if (roR.isNotEmpty()) "$roR 人评" else "烂番茄")
        // 元数据（label 金色、行距紧凑；主演折叠两行可展开）
        metaBox.removeAllViews()
        fun anyToStr(key: String): String {
            val v = d.d.opt(key)
            return when (v) {
                is String -> stripHtml(v)
                is org.json.JSONArray -> arrJoin(v)
                is Number -> v.toString()
                null -> ""
                else -> stripHtml(v.toString())
            }
        }
        fun metaLine(label: String, v: String, fold: Boolean = false): TextView? {
            if (v.isEmpty()) return null
            val box = LinearLayout(this)
            box.orientation = LinearLayout.HORIZONTAL
            box.setPadding(0, dp(3), 0, dp(3))
            val lv = TextView(this)
            lv.text = "$label "
            lv.textSize = 13f
            lv.setTextColor(getColor(R.color.gold))
            val vv = TextView(this)
            vv.text = v
            vv.textSize = 13f
            vv.setTextColor(getColor(R.color.text_main))
            vv.setLineSpacing(dp(2).toFloat(), 1f)
            box.addView(lv)
            box.addView(vv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            metaBox.addView(box)
            if (fold) {
                vv.maxLines = 2
                vv.ellipsize = android.text.TextUtils.TruncateAt.END
                var open = false
                box.setOnClickListener {
                    open = !open
                    vv.maxLines = if (open) Int.MAX_VALUE else 2
                }
            }
            return vv
        }
        metaLine("主演", anyToStr("zhuyan"), fold = true)
        metaLine("类型", anyToStr("leixing"))
        metaLine("地区", anyToStr("diqu"))
        metaLine("语言", anyToStr("y"))
        metaLine("上映", stripHtml(d.d.optString("stime", "")))
        metaLine("片长", stripHtml(d.d.optString("times", "")))
        metaLine("状态", anyToStr("status"))
        summary.text = d.summary
        summaryToggle.visibility = if (d.summary.length > 90) View.VISIBLE else View.GONE
        updateFav(d.favState)
        // 相关推荐
        val cb = d.cblist
        if (cb != null) {
            val ids = cb.optJSONArray("u") ?: JSONArray()
            val titles = cb.optJSONArray("t") ?: JSONArray()
            val items = ArrayList<Site.Item>()
            for (i in 0 until ids.length()) {
                items.add(
                    Site.Item(dir, ids.optString(i), titles.optString(i),
                        0.0, 0.0, "", "", "", 0, 0, 0, "", 0)
                )
            }
            cbRow.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
            cbRow.adapter = CardAdapter(items, onClick = { item ->
                DetailActivity.start(this, item.ty, item.id)
            })
        }
    }

    private fun arrJoin(a: JSONArray?): String {
        if (a == null) return ""
        return (0 until a.length()).joinToString(" / ") { a.optString(it) }
    }

    private fun stripHtml(s: String): String =
        s.replace(Regex("<[^>]*>"), "").trim()

    private fun addScore(text: String, color: String, sub: String) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = android.view.Gravity.CENTER
        box.setPadding(dp(6), dp(10), dp(6), dp(10))
        box.setBackgroundResource(R.drawable.bg_dialog)
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        if (scoreRow.childCount > 0) lp.marginStart = dp(8)
        box.layoutParams = lp
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 15f
        tv.text = text
        tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
        tv.setTextColor(android.graphics.Color.parseColor(color))
        val tv2 = TextView(this)
        tv2.text = sub
        tv2.textSize = 10f
        tv2.setTextColor(getColor(R.color.text_dim))
        box.addView(tv)
        box.addView(tv2)
        scoreRow.addView(box)
    }

    private fun updateFav(state: Int) {
        favBtn.text = if (state == 2) "已收藏" else "收藏"
        favBtn.setTextColor(getColor(if (state == 2) R.color.accent else R.color.text_dim))
    }

    private fun toggleFav() {
        val d = data ?: return
        val add = d.favState != 2
        favBtn.isEnabled = false
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { Site.favoriteToggle(dir, id, add) }
            favBtn.isEnabled = true
            if (ok) {
                d.d.put("fa", if (add) 2 else 1)
                updateFav(if (add) 2 else 1)
                Toast.makeText(this@DetailActivity, if (add) "已加入收藏" else "已取消收藏", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@DetailActivity, "操作失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showTab(pos: Int) {
        tabOnline.visibility = if (pos == 0) View.VISIBLE else View.GONE
        tabMagnet.visibility = if (pos == 1) View.VISIBLE else View.GONE
        tabPan.visibility = if (pos == 2) View.VISIBLE else View.GONE
        if (pos != 0) loadDown()
    }

    /** 在线播放线路：三列小胶囊（字号同「在线播放」标签，单集直接播，多集点开选集弹层） */
    private data class Line(val name: String, val id: String, val eps: List<String>)

    private fun bindDown(du: Site.Downurl) {
        tabOnline.removeAllViews()
        val pl = du.playlist
        if (pl == null || pl.length() == 0) {
            val tv = TextView(this)
            tv.text = "暂无在线播放线路"
            tv.setTextColor(getColor(R.color.text_dim))
            tv.setPadding(dp(8), dp(12), dp(8), dp(12))
            tabOnline.addView(tv)
        } else {
            val lines = (0 until pl.length()).map { k ->
                val line = pl.getJSONObject(k)
                val eps = line.optJSONArray("list") ?: JSONArray()
                Line(
                    line.optString("t", "线路${k + 1}"),
                    line.optString("i"),
                    (0 until eps.length()).map { eps.optString(it) }
                )
            }
            var i = 0
            val perRow = 3
            while (i < lines.size) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                for (c in 0 until perRow) {
                    val lp = LinearLayout.LayoutParams(0, dp(38), 1f)
                    lp.marginEnd = if (c < perRow - 1) dp(7) else 0
                    val item = lines.getOrNull(i + c)
                    if (item == null) {
                        // 最后一行不满时补等宽占位，保证已有个数宽度一致
                        row.addView(View(this), lp)
                    } else {
                        row.addView(buildLineChip(item), lp)
                    }
                }
                tabOnline.addView(row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = if (tabOnline.childCount > 0) dp(7) else dp(10) })
                i += perRow
            }
        }
        // 磁力：list 的字段是 m=hash / t=标题 / s=大小 / e=做种 / n=时间
        val dl = du.downlist
        val magnetRows = ArrayList<Site.MagnetRow>()
        if (dl != null) {
            val list = dl.optJSONObject("list") ?: JSONObject()
            val hashes = list.optJSONArray("m") ?: JSONArray()
            val titles = list.optJSONArray("t") ?: JSONArray()
            val sizes = list.optJSONArray("s") ?: JSONArray()
            val seeds = list.optJSONArray("e") ?: JSONArray()
            val times = list.optJSONArray("n") ?: JSONArray()
            for (i in 0 until hashes.length()) {
                val seed = seeds.optInt(i, -1)
                magnetRows.add(
                    Site.MagnetRow(
                        titles.optString(i), hashes.optString(i),
                        if (seed > 0) seed.toString() else "--",
                        sizes.optString(i, "--"), times.optString(i, ""), "", ""
                    )
                )
            }
        }
        tabMagnet.layoutManager = LinearLayoutManager(this)
        tabMagnet.adapter = MagnetAdapter(magnetRows)
        // 网盘：panlist.type 是类型索引，tname 是类型名字典，必须 tname[type] 才是这一条的平台名
        val panRows = Site.parsePanlist(du.panlist)
        // Tab 数量
        tabs.getTabAt(0)?.text = "在线播放(${pl?.length() ?: 0})"
        tabs.getTabAt(1)?.text = "磁力资源(${magnetRows.size})"
        tabs.getTabAt(2)?.text = "网盘资源(${panRows.size})"
        buildPanTab(panRows)
    }

    /** 网盘区：搜索框 + 按网盘类型分类 chips + 列表 */
    private fun buildPanTab(panRows: List<Site.PanRow>) {
        tabPan.removeAllViews()
        if (panRows.isEmpty()) {
            val tv = TextView(this)
            tv.text = "暂无网盘资源"
            tv.setTextColor(getColor(R.color.text_dim))
            tv.setPadding(dp(8), dp(12), dp(8), dp(12))
            tabPan.addView(tv)
            return
        }

        // 搜索框
        val search = TextView(this).apply {
            hint = "🔍 搜索网盘资源"
            textSize = 12f
            setHintTextColor(getColor(R.color.text_dim))
            setBackgroundResource(R.drawable.bg_search)
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        tabPan.addView(search)

        // 分类 chips（全部 + 各网盘类型，带数量）
        val chipBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val hsv = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(10), dp(10), dp(10), dp(2))
            addView(chipBox, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        tabPan.addView(hsv)

        // 列表：按网盘类型排序（迅雷→百度→夸克→移动→阿里→光鸭），与网页版分组顺序一致
        val sorted = panRows.sortedBy { it.type }
        val listRv = RecyclerView(this)
        listRv.layoutManager = LinearLayoutManager(this)
        listRv.isNestedScrollingEnabled = false
        tabPan.addView(listRv)
        val adapter = PanAdapter(sorted, groupHeaders = true)
        listRv.adapter = adapter

        // 条目可能几百条，先渲染 50 条，点按再全量展开，避免进页面就卡
        val moreBtn = TextView(this).apply {
            textSize = 12f
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.accent))
            setBackgroundResource(R.drawable.bg_chip)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            visibility = View.GONE
        }
        tabPan.addView(moreBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val groups = sorted.groupBy { it.tname.ifEmpty { "其他网盘" } }
        var current = "全部"
        var keyword = ""
        var expanded = false

        fun applyFilter() {
            val all = if (current == "全部") sorted else sorted.filter { it.tname == current }
            val kw = keyword.trim()
            val rows = if (kw.isEmpty()) all else all.filter { it.title.contains(kw, true) }
            val limit = 50
            if (!expanded && rows.size > limit) {
                adapter.replaceData(rows.take(limit))
                moreBtn.visibility = View.VISIBLE
                moreBtn.text = "显示全部 ${rows.size} 条"
            } else {
                adapter.replaceData(rows)
                moreBtn.visibility = View.GONE
            }
        }
        moreBtn.setOnClickListener {
            expanded = true
            applyFilter()
        }
        applyFilter()

        fun addChip(label: String, count: Int, key: String) {
            val tv = LayoutInflater.from(this).inflate(R.layout.item_filter_chip, chipBox, false) as TextView
            tv.text = "$label $count"
            tv.tag = key
            tv.setOnClickListener {
                current = key
                expanded = false
                for (i in 0 until chipBox.childCount) {
                    val c = chipBox.getChildAt(i) as TextView
                    val on = c.tag == key
                    c.setBackgroundResource(if (on) R.drawable.bg_chip_on else R.drawable.bg_chip)
                    c.setTextColor(getColor(if (on) R.color.bg else R.color.text_main))
                }
                applyFilter()
            }
            chipBox.addView(tv)
        }
        addChip("全部", panRows.size, "全部")
        for ((name, rows) in groups) addChip(name, rows.size, name)
        // 默认高亮第一个 chip
        if (chipBox.childCount > 0) {
            val first = chipBox.getChildAt(0) as TextView
            first.setBackgroundResource(R.drawable.bg_chip_on)
            first.setTextColor(getColor(R.color.bg))
        }

        // 点击搜索框弹居中输入弹窗（简单可靠）
        search.setOnClickListener {
            val input = android.widget.EditText(this).apply {
                hint = "输入关键词"
                setSingleLine()
                setText(keyword)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val box = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_dialog)
                setPadding(dp(16), dp(16), dp(16), dp(8))
            }
            val title = TextView(this).apply {
                text = "搜索网盘资源"
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(getColor(R.color.text_main))
            }
            box.addView(title)
            box.addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) })
            val dlg = Dialog(this)
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dlg.setContentView(box)
            dlg.window?.apply {
                setBackgroundDrawableResource(android.R.color.transparent)
                setLayout((resources.displayMetrics.widthPixels * 0.8f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            input.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    keyword = s?.toString() ?: ""
                    expanded = false
                    search.hint = if (keyword.isBlank()) "🔍 搜索网盘资源" else "🔍 $keyword"
                    applyFilter()
                }
            })
            dlg.show()
        }
    }

    /** 线路小胶囊：字号与「在线播放」标签一致，一行一个名字，多集走选集弹层 */
    private fun buildLineChip(line: Line): View {
        val chip = TextView(this).apply {
            text = line.name
            textSize = 14f
            setTextColor(getColor(R.color.text_main))
            gravity = android.view.Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setBackgroundResource(R.drawable.bg_line_chip_ripple)
            isClickable = true
            setPadding(dp(6), 0, dp(6), 0)
        }
        chip.setOnClickListener {
            if (line.eps.size <= 1) PlayerActivity.start(this, line.id, 1)
            else showEpisodePicker(line)
        }
        return chip
    }

    /** 多集线路：两列卡片放不下流式胶囊，改为居中弹层选集（与播放页同款） */
    private fun showEpisodePicker(line: Line) {
        if (line.eps.isEmpty()) {
            Toast.makeText(this, "该线路无集数信息", Toast.LENGTH_SHORT).show()
            return
        }
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = layoutInflater.inflate(R.layout.dialog_center, null)
        box.findViewById<TextView>(R.id.dialogTitle).text = "${line.name} · 选集"
        val rv = box.findViewById<RecyclerView>(R.id.epGrid)
        rv.layoutManager = GridLayoutManager(this, 4)
        val dm = resources.displayMetrics
        val rows = (line.eps.size + 3) / 4
        val contentH = (rows * 46 * dm.density + 16 * dm.density).toInt()
        rv.layoutParams = rv.layoutParams.apply {
            height = contentH.coerceAtMost((dm.heightPixels * 0.52f).toInt())
        }
        rv.adapter = EpAdapter(line.eps, -1) { idx ->
            dlg.dismiss()
            PlayerActivity.start(this, line.id, idx + 1)
        }
        dlg.setContentView(box)
        dlg.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            val wpx = ((dm.widthPixels * 0.72f).toInt()).coerceAtMost((430 * dm.density).toInt())
            setLayout(wpx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dlg.show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
