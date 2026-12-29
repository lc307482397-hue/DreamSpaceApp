package com.dreamspace.app

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * 影库 / 首页「更多」：完全对齐网页版分类页
 * 顶部频道文字导航 + (排序 / 资源类型 / IMDB / 进阶筛选) + 三列海报网格
 */
class LibraryFragment : Fragment() {

    private lateinit var tabMv: TextView
    private lateinit var tabTv: TextView
    private lateinit var tabAc: TextView
    private lateinit var sortBtn: TextView
    private lateinit var resBtn: TextView
    private lateinit var imdbCheck: TextView
    private lateinit var filterToggle: TextView
    private lateinit var filterScroll: MaxHeightScrollView
    private lateinit var filterPanel: LinearLayout
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var rv: RecyclerView
    private lateinit var emptyTip: TextView

    private var dir = "mv"
    private val items = ArrayList<Site.Item>()
    private lateinit var adapter: LibCardAdapter
    private var page = 1
    private var pages = 1
    private var loading = false
    private var loadJob: Job? = null
    private var reqId = 0

    // 筛选状态（与网页版参数一一对应）
    private var sort = ""      // 默认 = 更新时间
    private var res = ""       // 资源类型：在线/磁力/网盘
    private var imdb = false
    private var quality = ""
    private var status = ""
    private var genre = ""
    private var year = ""
    private var region = ""
    private var rrange = ""   // 评分区间，网页格式 6_10
    private var srange = ""   // 评分人数下限，如 5000

    private var filterOpen = false
    private val chipRows = ArrayList<Pair<String, MutableList<Pair<TextView, String>>>>()

    private data class Opt(val label: String, val value: String)

    private val sortOpts = listOf(
        Opt("更新时间", ""),
        Opt("上映时间", "date"),
        Opt("评分最高", "score"),
        Opt("评分人数", "number"),
        Opt("在线最多", "zx"),
        Opt("磁力最多", "bt"),
        Opt("网盘最多", "wp"),
        Opt("随机", "rand")
    )

    private val resOpts = listOf(
        Opt("全部", ""), Opt("在线", "在线"), Opt("磁力", "磁力"), Opt("网盘", "网盘")
    )

    private val qualityOpts = listOf(
        Opt("全部", ""), Opt("720P", "720P"), Opt("1080P", "1080P"), Opt("4K", "4K"),
        Opt("8K", "8K"), Opt("3D", "3D"), Opt("BD", "BD"), Opt("HDR", "HDR"),
        Opt("DV", "DV"), Opt("原盘", "原盘")
    )

    private val scoreOpts = listOf(
        Opt("不限", ""), Opt("9 分以上", "9_10"), Opt("8 分以上", "8_10"),
        Opt("7 分以上", "7_10"), Opt("6 分以上", "6_10"), Opt("5 分以上", "5_10")
    )

    private val votesOpts = listOf(
        Opt("不限", ""), Opt("1000 人以上", "1000"), Opt("5000 人以上", "5000"),
        Opt("1 万人以上", "10000"), Opt("5 万人以上", "50000")
    )

    private val regionOpts = listOf(
        Opt("全部", ""), Opt("海外", "海外"), Opt("欧美", "欧美"), Opt("亚洲", "亚洲"),
        Opt("美国", "美国"), Opt("日本", "日本"), Opt("韩国", "韩国"), Opt("英国", "英国"),
        Opt("法国", "法国"), Opt("德国", "德国"), Opt("印度", "印度"), Opt("泰国", "泰国"),
        Opt("瑞典", "瑞典"), Opt("巴西", "巴西"), Opt("大陆", "大陆"), Opt("中国香港", "香港"),
        Opt("中国台湾", "台湾"), Opt("加拿大", "加拿大"), Opt("俄罗斯", "俄罗斯"),
        Opt("意大利", "意大利"), Opt("西班牙", "西班牙"), Opt("澳大利亚", "澳大利亚")
    )

    private val yearOpts: List<Opt> by lazy {
        val cur = Calendar.getInstance().get(Calendar.YEAR)
        val l = ArrayList<Opt>()
        l.add(Opt("全部", ""))
        l.add(Opt("近三年", "3"))
        for (y in cur downTo cur - 9) l.add(Opt("$y", "$y"))
        l.add(Opt("20年代", "120"))
        l.add(Opt("10年代", "110"))
        l.add(Opt("00年代", "100"))
        l.add(Opt("90年代", "90"))
        l.add(Opt("80年代", "80"))
        l.add(Opt("70年代", "70"))
        l.add(Opt("60年代", "60"))
        l.add(Opt("更早", "1"))
        l
    }

    private fun statusOpts(): List<Opt> = listOf(Opt("全部", "")) + if (dir == "mv") {
        listOf(Opt("预告", "预告"), Opt("抢先版", "抢先版"))
    } else {
        listOf(Opt("连载", "连载"), Opt("完结", "完结"))
    }

    private fun genreOpts(): List<Opt> {
        val names = if (dir == "ac") {
            listOf(
                "剧情", "萌系", "科幻", "日常", "战斗", "战争", "热血", "机战", "游戏",
                "搞笑", "恋爱", "后宫", "百合", "基腐", "冒险", "儿童", "歌舞", "音乐",
                "奇幻", "恐怖", "惊悚", "犯罪", "悬疑", "西部", "灾难", "古装", "武侠",
                "泡面", "校园", "运动", "青春", "美食", "治愈", "致郁", "励志", "历史",
                "纪录", "异世界"
            )
        } else {
            listOf(
                "剧情", "科幻", "动作", "喜剧", "爱情", "冒险", "儿童", "歌舞", "音乐",
                "奇幻", "动画", "恐怖", "惊悚", "丧尸", "战争", "传记", "纪录", "犯罪",
                "悬疑", "西部", "灾难", "古装", "武侠", "家庭", "短片", "校园", "文艺",
                "运动", "青春", "同性", "励志", "人性", "美食", "女性", "治愈", "历史",
                "真人秀", "脱口秀"
            )
        }
        return listOf(Opt("全部", "")) + names.map { Opt(it, it) }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_library, container, false)

    override fun onViewCreated(v: View, savedInstanceState: Bundle?) {
        // 顶部让出状态栏高度（container 不再统一加 padding，避免切 Tab 时内容跳动）
        v.setPadding(0, (activity as? MainActivity)?.statusBarHeight ?: 0, 0, 0)
        tabMv = v.findViewById(R.id.libTabMv)
        tabTv = v.findViewById(R.id.libTabTv)
        tabAc = v.findViewById(R.id.libTabAc)
        v.findViewById<View>(R.id.libNavHome).setOnClickListener {
            (activity as? MainActivity)?.switchTo(0)
        }
        v.findViewById<View>(R.id.libNavSearch).setOnClickListener {
            (activity as? MainActivity)?.switchTo(2)
        }
        v.findViewById<View>(R.id.libNavMine).setOnClickListener {
            (activity as? MainActivity)?.switchTo(3)
        }
        sortBtn = v.findViewById(R.id.libSortBtn)
        resBtn = v.findViewById(R.id.libResBtn)
        imdbCheck = v.findViewById(R.id.libImdb)
        filterToggle = v.findViewById(R.id.libFilterToggle)
        filterScroll = v.findViewById(R.id.libFilterScroll)
        filterPanel = v.findViewById(R.id.libFilterPanel)
        swipe = v.findViewById(R.id.libSwipe)
        rv = v.findViewById(R.id.libRv)
        emptyTip = v.findViewById(R.id.libEmpty)

        adapter = LibCardAdapter(items) { item ->
            activity?.let { DetailActivity.start(it, item.ty, item.id) }
        }
        rv.layoutManager = GridLayoutManager(context, 3)
        rv.adapter = adapter
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv2: RecyclerView, dx: Int, dy: Int) {
                val lm = rv2.layoutManager as? GridLayoutManager ?: return
                val last = lm.findLastVisibleItemPosition()
                if (!loading && page < pages && last >= items.size - 6) load(page + 1, false)
            }
        })
        swipe.setOnRefreshListener { load(1, true) }
        swipe.setColorSchemeColors(requireContext().getColor(R.color.accent))

        dir = arguments?.getString("dir") ?: "mv"
        // 首页「更多」带过来的完整筛选（与网页链接一致：year=3&rrange=6_10&srange=5000）
        val rawQuery = arguments?.getString("query").orEmpty()
        if (rawQuery.isNotEmpty()) {
            rawQuery.split("&").forEach { kv ->
                val p2 = kv.split("=")
                if (p2.size == 2) {
                    val k = p2[0]
                    val v = try { java.net.URLDecoder.decode(p2[1], "UTF-8") } catch (e: Exception) { p2[1] }
                    when (k) {
                        "sort" -> sort = v
                        "year" -> year = v
                        "rrange" -> rrange = v
                        "srange" -> srange = v
                        "quality" -> quality = v
                        "status" -> status = v
                        "genre" -> genre = v
                        "region" -> region = v
                        "res" -> res = v
                        "imdb" -> imdb = v == "1"
                    }
                }
            }
        }
        tabMv.setOnClickListener { pickDir("mv") }
        tabTv.setOnClickListener { pickDir("tv") }
        tabAc.setOnClickListener { pickDir("ac") }
        renderTabs()

        sortBtn.setOnClickListener { pickSort() }
        resBtn.setOnClickListener { pickRes() }
        imdbCheck.setOnClickListener {
            imdb = !imdb
            imdbCheck.setCompoundDrawablesWithIntrinsicBounds(
                if (imdb) R.drawable.ic_check_on else R.drawable.ic_check_off, 0, 0, 0
            )
            load(1, true)
        }
        filterToggle.setOnClickListener { setFilterOpen(!filterOpen) }

        // 从「更多」带入条件时，勾选框与筛选面板直接反映当前状态
        imdbCheck.setCompoundDrawablesWithIntrinsicBounds(
            if (imdb) R.drawable.ic_check_on else R.drawable.ic_check_off, 0, 0, 0
        )
        filterScroll.maxHeight = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        buildFilterPanel()
        refreshTopLabels()
        setFilterOpen(false)   // 默认收起，需要时再点开
        load(1, true)
    }

    // ---------- 顶部频道 ----------

    private fun pickDir(nd: String) {
        if (nd == dir) return
        dir = nd
        // 类型/状态随频道变化，清空避免脏条件
        status = ""
        genre = ""
        updateFilterLabel()
        renderTabs()
        buildFilterPanel()
        load(1, true)
    }

    private fun renderTabs() {
        val ctx = context ?: return
        val onColor = ctx.getColor(R.color.accent)
        val offColor = ctx.getColor(R.color.text_main)
        listOf("mv" to tabMv, "tv" to tabTv, "ac" to tabAc).forEach { (d, t) ->
            val on = d == dir
            t.setTextColor(if (on) onColor else offColor)
            t.paint.isFakeBoldText = on
        }
    }

    // ---------- 顶部两个下拉 ----------

    private fun refreshTopLabels() {
        sortBtn.text = sortOpts.firstOrNull { it.value == sort }?.label ?: "更新时间"
        resBtn.text = res.ifEmpty { "资源类型" }
    }

    private fun pickSort() {
        val ctx = context ?: return
        val idx = sortOpts.indexOfFirst { it.value == sort }.coerceAtLeast(0)
        AlertDialog.Builder(ctx)
            .setTitle("排序方式")
            .setSingleChoiceItems(sortOpts.map { it.label }.toTypedArray(), idx) { d, i ->
                sort = sortOpts[i].value
                refreshTopLabels()
                load(1, true)
                d.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickRes() {
        val ctx = context ?: return
        val idx = resOpts.indexOfFirst { it.value == res }.coerceAtLeast(0)
        AlertDialog.Builder(ctx)
            .setTitle("资源类型")
            .setSingleChoiceItems(resOpts.map { it.label }.toTypedArray(), idx) { d, i ->
                res = resOpts[i].value
                refreshTopLabels()
                load(1, true)
                d.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------- 进阶筛选面板 ----------

    /** 供返回键判断：筛选面板是否展开 */
    fun isFilterOpenNow(): Boolean = filterOpen

    /** 返回键优先收起筛选面板 */
    fun closeFilter() {
        if (filterOpen) setFilterOpen(false)
    }

    private fun setFilterOpen(open: Boolean) {
        filterOpen = open
        filterScroll.visibility = if (open) View.VISIBLE else View.GONE
        filterToggle.setTextColor(
            requireContext().getColor(if (open) R.color.accent else R.color.text_main)
        )
        updateFilterLabel()
    }

    /** 筛选按钮：展开状态 + 已生效的进阶条件数量 */
    private fun updateFilterLabel() {
        val n = listOf(quality, status, genre, year, rrange, srange).count { it.isNotEmpty() }
        filterToggle.text = (if (filterOpen) "－ 筛选" else "＋ 筛选") + if (n > 0) " · $n" else ""
    }

    private fun buildFilterPanel() {
        val ctx = context ?: return
        filterPanel.removeAllViews()
        chipRows.clear()

        addRow("画质", qualityOpts, "quality")
        addRow("状态", statusOpts(), "status")
        addRow("类型", genreOpts(), "genre")
        addRow("年代", yearOpts, "year")
        addRow("评分", scoreOpts, "rrange")
        addRow("评分人数", votesOpts, "srange")
        addRow("地区", regionOpts, "region")

        val reset = TextView(ctx).apply {
            text = "重置进阶筛选"
            textSize = 12f
            setTextColor(ctx.getColor(R.color.accent))
            gravity = Gravity.END
            setPadding(0, dp(8), 0, dp(4))
        }
        reset.setOnClickListener {
            quality = ""; status = ""; genre = ""; year = ""; region = ""
            rrange = ""; srange = ""
            restyleChips()
            updateFilterLabel()
            load(1, true)
        }
        filterPanel.addView(reset)
    }

    private fun addRow(label: String, opts: List<Opt>, key: String) {
        val ctx = context ?: return
        val current = currentOf(key)

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        row.addView(TextView(ctx).apply {
            text = label
            textSize = 12f
            setTextColor(ctx.getColor(R.color.text_dim))
            layoutParams = LinearLayout.LayoutParams(dp(42), WRAP_CONTENT).apply { topMargin = dp(9) }
        })

        val flow = FlowLayout(ctx)
        row.addView(flow, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val chips = ArrayList<Pair<TextView, String>>()
        opts.forEach { o ->
            val on = o.value == current
            val tv = TextView(ctx).apply {
                text = o.label
                textSize = 12f
                setPadding(dp(8), dp(5), dp(8), dp(5))
                setTextColor(if (on) Color.WHITE else ctx.getColor(R.color.text_dim))
                setBackgroundResource(if (on) R.drawable.bg_filter_chip_on else R.drawable.bg_filter_chip)
                layoutParams = ViewGroup.MarginLayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    setMargins(dp(2), dp(3), dp(2), dp(3))
                }
                setOnClickListener {
                    applyChip(key, o.value)
                }
            }
            flow.addView(tv)
            chips.add(tv to o.value)
        }
        chipRows.add(key to chips)
        filterPanel.addView(row)
    }

    private fun applyChip(key: String, value: String) {
        when (key) {
            "quality" -> quality = value
            "status" -> status = value
            "genre" -> genre = value
            "year" -> year = value
            "region" -> region = value
            "rrange" -> rrange = value
            "srange" -> srange = value
        }
        restyleChips()
        updateFilterLabel()
        load(1, true)
    }

    private fun currentOf(key: String): String = when (key) {
        "quality" -> quality
        "status" -> status
        "genre" -> genre
        "year" -> year
        "region" -> region
        "rrange" -> rrange
        "srange" -> srange
        else -> ""
    }

    private fun restyleChips() {
        val ctx = context ?: return
        chipRows.forEach { (key, chips) ->
            val cur = currentOf(key)
            chips.forEach { (tv, value) ->
                val on = value == cur
                tv.setBackgroundResource(if (on) R.drawable.bg_filter_chip_on else R.drawable.bg_filter_chip)
                tv.setTextColor(if (on) Color.WHITE else ctx.getColor(R.color.text_dim))
            }
        }
    }

    // ---------- 数据 ----------

    private fun query(): String {
        val p = ArrayList<String>()
        if (sort.isNotEmpty()) p.add("sort=$sort")
        if (res.isNotEmpty()) p.add("res=${enc(res)}")
        if (imdb) p.add("imdb=1")
        if (quality.isNotEmpty()) p.add("quality=${enc(quality)}")
        if (status.isNotEmpty()) p.add("status=${enc(status)}")
        if (genre.isNotEmpty()) p.add("genre=${enc(genre)}")
        if (year.isNotEmpty()) p.add("year=$year")
        if (region.isNotEmpty()) p.add("region=${enc(region)}")
        if (rrange.isNotEmpty()) p.add("rrange=$rrange")
        if (srange.isNotEmpty()) p.add("srange=$srange")
        return p.joinToString("&")
    }

    private fun load(p: Int, replace: Boolean) {
        if (!replace && loading) return
        if (replace) loadJob?.cancel()
        loading = true
        val id = ++reqId
        // 首次进入用文字占位，不闪下拉圈
        swipe.isRefreshing = replace && items.isNotEmpty()
        if (items.isEmpty()) {
            emptyTip.text = "加载中…"
            emptyTip.visibility = View.VISIBLE
        }
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { Site.list(dir, p, query()) }
                if (id != reqId) return@launch
                if (replace) items.clear()
                items.addAll(r.section.items())
                page = p
                pages = r.pages
                adapter.notifyDataSetChanged()
                if (replace) rv.scrollToPosition(0)
                emptyTip.text = "没有找到符合条件的影片"
                emptyTip.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (id == reqId) {
                    emptyTip.text = "加载失败，下拉重试"
                    emptyTip.visibility = View.VISIBLE
                    Toast.makeText(context, "加载失败：${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (id == reqId) {
                    loading = false
                    swipe.isRefreshing = false
                }
            }
        }
    }

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
