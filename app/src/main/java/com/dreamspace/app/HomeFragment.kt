package com.dreamspace.app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** 首页：Banner 轮播 + 最近更新板块 + 热门/高分板块 */
class HomeFragment : Fragment() {

    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var bannerPager: ViewPager2
    private lateinit var bannerBox: View
    private lateinit var bannerIndicator: TextView
    private lateinit var sectionsBox: LinearLayout
    private lateinit var homeScroll: androidx.core.widget.NestedScrollView

    private val bannerAdapter = BannerAdapter(mutableListOf()) { b ->
        activity?.let { DetailActivity.start(it, b.ty, b.id) }
    }
    private var bannerList: List<BannerAdapter.BannerItem> = emptyList()
    private var hotLoaded = false
    private var statusBarH = 0

    /** Banner 为空时，内容区自己让出状态栏位置，避免标题贴到时间上 */
    private fun applyNoBannerInset() {
        if (statusBarH <= 0) return
        sectionsBox.setPadding(0, statusBarH + dp(12), 0, 0)
    }

    /** 「最近更新的电影」板块之后的位置（子 View 下标），热门电影插到这里 */
    private var recentMoviesEnd = -1

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(v: View, savedInstanceState: Bundle?) {
        swipe = v.findViewById(R.id.homeSwipe)
        bannerPager = v.findViewById(R.id.bannerPager)
        bannerBox = v.findViewById(R.id.bannerBox)
        bannerIndicator = v.findViewById(R.id.bannerIndicator)
        sectionsBox = v.findViewById(R.id.sectionsBox)
        homeScroll = v.findViewById(R.id.homeScroll)

        bannerPager.adapter = bannerAdapter
        bannerPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (bannerList.isEmpty()) return
                bannerIndicator.text = "${position + 1}/${bannerList.size}"
            }
        })

        swipe.setOnRefreshListener { hotLoaded = false; load() }
        swipe.setColorSchemeColors(requireContext().getColor(R.color.accent))
        // 焦点图卡片：顶部留出「状态栏 + 12dp」，下拉圈也跟着下移
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(v) { _, insets ->
            val sb = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.statusBars()
            ).top
            if (sb > 0) {
                statusBarH = sb
                (bannerBox.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    if (lp.topMargin != sb + dp(12)) {
                        lp.topMargin = sb + dp(12)
                        bannerBox.layoutParams = lp
                    }
                }
                swipe.setProgressViewOffset(false, sb + dp(12), sb + dp(60))
                if (bannerBox.visibility != View.VISIBLE) applyNoBannerInset()
            }
            insets
        }
        load()
    }

    /** 供 MainActivity 在从网页模式返回后重新拉取 */
    fun reload() {
        if (!isAdded || view == null) return
        hotLoaded = false
        load()
    }

    private fun load() {
        viewLifecycleOwner.lifecycleScope.launch {
            swipe.isRefreshing = true
            try {
                val d = withContext(Dispatchers.IO) { Site.home() }
                bind(d)
            } catch (e: Exception) {
                Toast.makeText(context, "加载失败：${e.message}", Toast.LENGTH_SHORT).show()
                (activity as? MainActivity)?.onHomeLoadFailed()
            }
            swipe.isRefreshing = false
        }
    }

    private fun bind(d: Site.HomeData) {
        val ctx = context ?: return
        (activity as? MainActivity)?.onHomeLoaded()
        // Banner
        val banners = ArrayList<BannerAdapter.BannerItem>()
        d.banner?.let { bo ->
            val ids = bo.optJSONArray("i") ?: return@let
            val titles = bo.optJSONArray("t") ?: JSONArray()
            val types = bo.optJSONArray("y") ?: JSONArray()
            val intros = bo.optJSONArray("j") ?: JSONArray()
            for (i in 0 until ids.length()) {
                banners.add(
                    BannerAdapter.BannerItem(
                        types.optString(i, "mv"), ids.optString(i),
                        titles.optString(i), intros.optString(i)
                    )
                )
            }
        }
        bannerList = banners
        bannerAdapter.data.clear()
        bannerAdapter.data.addAll(banners)
        bannerAdapter.notifyDataSetChanged()
        bannerBox.visibility = if (banners.isEmpty()) View.GONE else View.VISIBLE
        if (banners.isEmpty()) {
            applyNoBannerInset()
        } else {
            sectionsBox.setPadding(0, 0, 0, 0)
            bannerIndicator.text = "1/${banners.size}"
        }

        // 自动轮播
        viewLifecycleOwner.lifecycleScope.launch {
            while (banners.size > 1 && isAdded) {
                delay(5000)
                val next = (bannerPager.currentItem + 1) % banners.size
                if (isAdded) bannerPager.setCurrentItem(next, true)
            }
        }

        // 板块（最近更新 3 个）
        sectionsBox.removeAllViews()
        recentMoviesEnd = -1
        for (sec in d.sections) {
            if (sec.size == 0) continue
            addSection(sec, "")
            if (recentMoviesEnd < 0 &&
                (sec.heading.contains("电影") || sec.item(0).ty == "mv")
            ) {
                recentMoviesEnd = sectionsBox.childCount
            }
        }

        // 追加热门 / 高分板块（串行慢节奏，逐个上屏）
        if (!hotLoaded) {
            hotLoaded = true
            viewLifecycleOwner.lifecycleScope.launch {
                val extras = listOf(
                    Triple("mv", "sort=zx", "热门电影"),
                    Triple("tv", "sort=zx", "热门剧集"),
                    Triple("ac", "sort=zx", "热门动漫"),
                    Triple("mv", "sort=score", "高分电影")
                )
                for ((dir, q, heading) in extras) {
                    if (!isAdded) return@launch
                    try {
                        val r = withContext(Dispatchers.IO) { Site.list(dir, 1, q) }
                        if (isAdded && r.section.size > 0 && !sectionsLoaded(heading)) {
                            // 热门电影紧跟「最近更新的电影」，其余板块仍排在最后
                            val at = if (heading == "热门电影") recentMoviesEnd else -1
                            addSection(r.section, heading, at)
                        }
                    } catch (_: Exception) {
                    }
                    delay(500)
                }
            }
        }
    }

    private fun sectionsLoaded(heading: String): Boolean =
        (0 until sectionsBox.childCount).any {
            sectionsBox.getChildAt(it).findViewById<TextView>(R.id.sectionTitle)?.text == heading
        }

    private fun addSection(sec: Site.Section, fallbackHeading: String, insertIndex: Int = -1) {
        val ctx = context ?: return
        val heading = fallbackHeading.ifEmpty { sec.heading }
        val head = LayoutInflater.from(ctx).inflate(R.layout.view_section_head, sectionsBox, false)
        head.findViewById<TextView>(R.id.sectionTitle).text = heading
        val more = head.findViewById<TextView>(R.id.sectionMore)
        if (sec.hasMore || fallbackHeading.isNotEmpty()) {
            more.visibility = View.VISIBLE
            more.setOnClickListener {
                // 与网页版一致：跳到对应分类的完整列表页
                val d = if (sec.size > 0) sec.item(0).ty else "mv"
                // 原生板块：与网页版完全一致，固定带 year=3&rrange=6_10&srange=5000
                // 追加板块（热门/高分）没有网页对应入口，按排序进入
                val q = when {
                    fallbackHeading.contains("热门") -> "sort=zx"
                    fallbackHeading.contains("高分") -> "sort=score"
                    else -> "year=3&rrange=6_10&srange=5000"
                }
                (activity as? MainActivity)?.switchTo(1, d, q)
            }
        } else more.visibility = View.GONE

        val at = if (insertIndex in 0..sectionsBox.childCount) insertIndex else -1
        if (at >= 0) sectionsBox.addView(head, at) else sectionsBox.addView(head)

        // 与网页版一致：3 列网格，向下排列（不横向滚动）
        val rv = RecyclerView(ctx)
        rv.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rv.layoutManager = androidx.recyclerview.widget.GridLayoutManager(ctx, 3)
        rv.isNestedScrollingEnabled = false
        rv.setPadding(dp(6), 0, dp(6), dp(4))
        rv.clipToPadding = false
        rv.adapter = CardAdapter(sec.items(), onClick = { item ->
            activity?.let { DetailActivity.start(it, item.ty, item.id) }
        }, spanCount = 3)
        if (at >= 0) sectionsBox.addView(rv, at + 1) else sectionsBox.addView(rv)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
