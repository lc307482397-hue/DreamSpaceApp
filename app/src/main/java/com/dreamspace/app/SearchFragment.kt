package com.dreamspace.app

import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 搜索：实时联想 + 历史 + 分类结果（影片网格 / 磁力 / 网盘） */
class SearchFragment : Fragment() {

    private lateinit var input: EditText
    private lateinit var typeRow: LinearLayout
    private lateinit var suggestRv: RecyclerView
    private lateinit var suggestAdapter: SuggestAdapter
    private lateinit var historyBox: LinearLayout
    private lateinit var historyRow: ViewGroup
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var resultRv: RecyclerView
    private lateinit var resultGridAdapter: LibCardAdapter
    private lateinit var magnetAdapter: MagnetAdapter
    private lateinit var panAdapter: PanAdapter
    private lateinit var emptyTip: TextView

    private var typeIdx = 0
    private val typeDirs = listOf("0", "1", "2", "3", "4", "5")
    private val typeNames = listOf("全部", "电影", "剧集", "动漫", "磁力", "网盘")

    private val items = ArrayList<Site.Item>()
    private val magnets = ArrayList<Site.MagnetRow>()
    private val pans = ArrayList<Site.PanRow>()
    private var page = 1
    private var pages = 1
    private var loading = false
    private var keyword = ""
    private var suggestJob: Job? = null
    private var searchJob: Job? = null
    private lateinit var prefs: SharedPreferences

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_search, container, false)

    override fun onViewCreated(v: View, savedInstanceState: Bundle?) {
        // 顶部让出状态栏高度（container 不再统一加 padding，避免切 Tab 时内容跳动）
        v.setPadding(0, (activity as? MainActivity)?.statusBarHeight ?: 0, 0, 0)
        prefs = requireContext().getSharedPreferences("search", android.content.Context.MODE_PRIVATE)
        input = v.findViewById(R.id.searchInput)
        typeRow = v.findViewById(R.id.typeRow)
        suggestRv = v.findViewById(R.id.suggestRv)
        historyBox = v.findViewById(R.id.historyBox)
        historyRow = v.findViewById(R.id.historyRow)
        swipe = v.findViewById(R.id.searchSwipe)
        resultRv = v.findViewById(R.id.searchRv)
        emptyTip = v.findViewById(R.id.searchEmpty)

        suggestAdapter = SuggestAdapter(emptyList()) { s ->
            input.setText(s.title)
            input.setSelection(s.title.length)
            suggestRv.visibility = View.GONE
            doSearch(s.title)
        }
        suggestRv.layoutManager = LinearLayoutManager(context)
        suggestRv.adapter = suggestAdapter

        resultGridAdapter = LibCardAdapter(items) { item ->
            activity?.let { DetailActivity.start(it, item.ty, item.id) }
        }
        magnetAdapter = MagnetAdapter(magnets)
        panAdapter = PanAdapter(pans)
        resultRv.layoutManager = GridLayoutManager(context, 3)
        resultRv.adapter = resultGridAdapter
        resultRv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv2: RecyclerView, dx: Int, dy: Int) {
                val lm = rv2.layoutManager as? RecyclerView.LayoutManager ?: return
                val last = when (lm) {
                    is GridLayoutManager -> lm.findLastVisibleItemPosition()
                    is LinearLayoutManager -> lm.findLastVisibleItemPosition()
                    else -> 0
                }
                val count = when (typeIdx) {
                    4 -> magnets.size
                    5 -> pans.size
                    else -> items.size
                }
                if (!loading && page < pages && last >= count - 6) doSearch(keyword, page + 1, false)
            }
        })
        swipe.setOnRefreshListener { if (keyword.isNotEmpty()) doSearch(keyword, 1, true) else swipe.isRefreshing = false }
        swipe.setColorSchemeColors(requireContext().getColor(R.color.accent))

        // 类型 chips
        val ctx = context ?: return
        typeNames.forEachIndexed { i, name ->
            val chip = LayoutInflater.from(ctx).inflate(R.layout.item_filter_chip, typeRow, false) as TextView
            chip.text = name
            chip.setOnClickListener {
                typeIdx = i
                highlightTypes()
                if (keyword.isNotEmpty()) doSearch(keyword, 1, true)
            }
            typeRow.addView(chip)
        }
        highlightTypes()

        // 输入联想（300ms 防抖）
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                doSearch(input.text.toString().trim())
                true
            } else false
        }
        input.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                suggestRv.visibility = View.GONE
                if (input.text.isNullOrBlank()) showHistory()
            }
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                if (q.isEmpty()) {
                    suggestRv.visibility = View.GONE
                    showHistory()
                    return
                }
                suggestJob?.cancel()
                suggestJob = viewLifecycleOwner.lifecycleScope.launch {
                    delay(300)
                    val list = withContext(Dispatchers.IO) { Site.suggest(q, typeDirs[typeIdx]) }
                    if (!isAdded || q != input.text.toString().trim()) return@launch
                    suggestAdapter = SuggestAdapter(list) { sg ->
                        input.setText(sg.title)
                        input.setSelection(sg.title.length)
                        suggestRv.visibility = View.GONE
                        doSearch(sg.title)
                    }
                    suggestRv.adapter = suggestAdapter
                    suggestRv.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
                    historyBox.visibility = View.GONE
                }
            }
        })
        v.findViewById<TextView>(R.id.searchBtn).setOnClickListener {
            doSearch(input.text.toString().trim())
        }

        showHistory()
    }

    private fun highlightTypes() {
        for (i in 0 until typeRow.childCount) {
            val chip = typeRow.getChildAt(i) as TextView
            val on = i == typeIdx
            chip.setBackgroundResource(if (on) R.drawable.bg_chip_on else R.drawable.bg_chip)
            chip.setTextColor(requireContext().getColor(if (on) R.color.bg else R.color.text_dim))
        }
        // 切换布局管理器
        resultRv.layoutManager = if (typeIdx in 0..3) GridLayoutManager(context, 3) else LinearLayoutManager(context)
    }

    private fun showHistory() {
        val ctx = context ?: return
        historyBox.visibility = View.VISIBLE
        historyRow.removeAllViews()
        val raw = prefs.getString("search_history", "") ?: ""
        val list = raw.split("\n").filter { it.isNotBlank() }.take(12)
        if (list.isEmpty()) {
            historyBox.findViewById<TextView>(R.id.historyEmpty).visibility = View.VISIBLE
        } else {
            historyBox.findViewById<TextView>(R.id.historyEmpty).visibility = View.GONE
            for (h in list) {
                val chip = LayoutInflater.from(ctx).inflate(R.layout.item_filter_chip, historyRow, false) as TextView
                chip.text = h
                chip.setOnClickListener { doSearch(h) }
                chip.setOnLongClickListener {
                    val remain = list.filter { it != h }
                    prefs.edit().putString("search_history", remain.joinToString("\n")).apply()
                    showHistory()
                    true
                }
                historyRow.addView(chip)
            }
        }
    }

    private fun saveHistory(q: String) {
        val raw = prefs.getString("search_history", "") ?: ""
        val list = raw.split("\n").filter { it.isNotBlank() && it != q }.toMutableList()
        list.add(0, q)
        prefs.edit().putString("search_history", list.take(20).joinToString("\n")).apply()
    }

    private fun doSearch(q: String, p: Int = 1, replace: Boolean = true) {
        if (q.isBlank()) return
        if (replace) {
            keyword = q
            saveHistory(q)
            historyBox.visibility = View.GONE
            suggestRv.visibility = View.GONE
            hideKeyboard()
            resultRv.scrollToPosition(0)
            resultGridAdapter.notifyDataSetChanged()
        }
        if (!replace && loading) return
        searchJob?.cancel()
        loading = true
        searchJob = viewLifecycleOwner.lifecycleScope.launch {
            if (replace) swipe.isRefreshing = true
            try {
                val r = withContext(Dispatchers.IO) { Site.search(q, typeDirs[typeIdx], p) }
                if (replace) {
                    items.clear(); magnets.clear(); pans.clear()
                }
                items.addAll(r.items)
                magnets.addAll(r.magnets)
                pans.addAll(r.pans)
                page = p
                pages = r.pages
                when (typeIdx) {
                    4 -> { resultRv.adapter = magnetAdapter; magnetAdapter.notifyDataSetChanged() }
                    5 -> { resultRv.adapter = panAdapter; panAdapter.notifyDataSetChanged() }
                    else -> { resultRv.adapter = resultGridAdapter; resultGridAdapter.notifyDataSetChanged() }
                }
                val empty = items.isEmpty() && magnets.isEmpty() && pans.isEmpty()
                if (r.needsLogin) {
                    // 站点的搜索要求登录，这里展示的是免登录联想兜底结果
                    if (empty) {
                        emptyTip.text = "搜索需要登录后才能使用\n点此去登录"
                        emptyTip.setOnClickListener { MainActivity.relogin(requireContext()) }
                        emptyTip.visibility = View.VISIBLE
                    } else {
                        emptyTip.visibility = View.GONE
                        if (replace) {
                            Toast.makeText(context, "当前为联想结果，登录后可搜索全部内容", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    emptyTip.setOnClickListener(null)
                    emptyTip.text = "没有找到与「$q」相关的内容"
                    emptyTip.visibility = if (empty) View.VISIBLE else View.GONE
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, "搜索失败：${e.message}", Toast.LENGTH_SHORT).show()
            } finally {
                loading = false
                swipe.isRefreshing = false
            }
        }
    }

    private fun hideKeyboard() {
        try {
            val imm = requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
            imm?.hideSoftInputFromWindow(input.windowToken, 0)
            input.clearFocus()
        } catch (e: Exception) { }
    }
}
