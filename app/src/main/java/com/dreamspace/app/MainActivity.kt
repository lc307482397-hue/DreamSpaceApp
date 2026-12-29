package com.dreamspace.app

import android.content.Context
import android.content.SharedPreferences
import android.animation.LayoutTransition
import android.animation.ValueAnimator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 主入口：启动页（PoW 过验 + 会话检查）→ 原生登录 → 主界面（底部导航 4 Tab）
 */
class MainActivity : BaseActivity() {

    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var splashBox: LinearLayout
    private lateinit var splashStatus: TextView
    private lateinit var splashProgress: ProgressBar
    private lateinit var splashRetry: Button
    private lateinit var loginBox: View
    private lateinit var etUser: EditText
    private lateinit var etPass: EditText
    private lateinit var cbRemember: CheckBox
    private lateinit var btnLogin: Button
    private lateinit var loginTips: TextView
    private lateinit var loginMirror: TextView
    private lateinit var splashWeb: TextView
    private lateinit var mainBox: View
    private lateinit var bottomNav: LinearLayout
    private lateinit var navPill: View
    private var pillIdx = 0
    private var prevPillIdx = -1
    private var liquidAnimator: ValueAnimator? = null
    private var breathingAnimator: ValueAnimator? = null
    private lateinit var tabs: List<Triple<LinearLayout, ImageView, TextView>>
    private lateinit var container: android.widget.FrameLayout

    private var mirrorIdx = 0
    private var entered = false
    private var currentTab = 0

    // 启动超时兜底：迟迟进不去首页时给「网页模式」出口
    private val watchdog = Handler(Looper.getMainLooper())
    private var watchdogDone = false
    private var homeReady = false
    private var slowDialogShown = false

    /** 刚从网页登录返回：回到前台时重新检查会话 */
    private var webLoginPending = false

    /** 刚从网页模式返回：再拉一次首页（网页模式里可能已经过完验证） */
    private var retryHomeAfterWeb = false

    /** 开屏时并行查到的更新：先存着，等合适的时机再提示 */
    private var pendingUpdate: Update.Info? = null
    private var updateDialogShown = false
    private var splashAt = 0L

    /** 首页 Banner 沉浸到状态栏下方（由 applySystemBarsAppearance 按 Tab 动态切换） */
    override val immersiveStatusBar: Boolean = false

    companion object {
        const val EXTRA_SHOW_LOGIN = "show_login"

        /** 从「我的」页或会话失效处跳回登录界面 */
        fun relogin(ctx: android.content.Context) {
            ctx.startActivity(
                android.content.Intent(ctx, MainActivity::class.java)
                    .putExtra(EXTRA_SHOW_LOGIN, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 边到边：内容可以绘制到状态栏/导航栏下面（首页 Banner 沉浸式）
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        prefs = getPreferences(Context.MODE_PRIVATE)
        mirrorIdx = prefs.getInt("mirror", 0)
        bindViews()
        bindBackBehavior()
        splashRetry.setOnClickListener { bootstrap() }
        btnLogin.setOnClickListener { doLogin() }
        loginMirror.setOnClickListener { showMirrorMenu(loginMirror) }
        splashWeb.setOnClickListener { openWebMode() }
        if (intent.getBooleanExtra(EXTRA_SHOW_LOGIN, false)) {
            // 主动重新登录：直接显示登录界面
            showLogin()
        } else {
            bootstrap()
        }
        splashAt = System.currentTimeMillis()
        // 与开屏验证并行查版本：蓝奏云是独立域名，不受站点 PoW 影响，
        // 所以验证还没过也能先知道有没有新版
        checkUpdateEarly()
        startWatchdog()
        // 万一检查比 8 秒还早返回，到点再补一次提示判断
        watchdog.postDelayed({ maybePromptIfStuck() }, 10_500L)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SHOW_LOGIN, false)) {
            entered = false
            showLogin()
        }
    }

    override fun onResume() {
        super.onResume()
        // 从网页模式回来：网页里可能已经过完验证，把 cookie 取回来再拉一次首页
        if (retryHomeAfterWeb) {
            retryHomeAfterWeb = false
            if (!homeReady && ::mainBox.isInitialized && mainBox.visibility == View.VISIBLE) {
                try { Net.importCookiesFromWebView(override = true) } catch (e: Exception) { }
                watchdogDone = false
                startWatchdog()
                (tabFrags[0] as? HomeFragment)?.reload()
            }
        }
        // 网页登录可能已成功：导入 Cookie 后重新校验一次会话
        if (webLoginPending) {
            webLoginPending = false
            if (::loginBox.isInitialized && loginBox.visibility == View.VISIBLE) bootstrap()
        }
    }

    override fun onStart() {
        super.onStart()
        // 会话失效（服务端 cookie 过期）→ 自动弹回登录界面
        Net.onSessionExpired = {
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this, "登录已过期，请重新登录", Toast.LENGTH_LONG).show()
                entered = false
                showLogin()
            }
        }
    }

    override fun onDestroy() {
        watchdog.removeCallbacksAndMessages(null)
        if (Net.onSessionExpired != null) {
            Net.onSessionExpired = null
            Net.resetExpiredFlag()
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun bindViews() {
        splashBox = findViewById(R.id.splashBox)
        splashStatus = findViewById(R.id.splashStatus)
        splashProgress = findViewById(R.id.splashProgress)
        splashRetry = findViewById(R.id.splashRetry)
        loginBox = findViewById(R.id.loginBox)
        etUser = findViewById(R.id.etUser)
        etPass = findViewById(R.id.etPass)
        cbRemember = findViewById(R.id.cbRemember)
        btnLogin = findViewById(R.id.btnLogin)
        loginTips = findViewById(R.id.loginTips)
        loginMirror = findViewById(R.id.loginMirror)
        splashWeb = findViewById(R.id.splashWeb)
        mainBox = findViewById(R.id.mainBox)
        bottomNav = findViewById(R.id.bottomNav)
        navPill = findViewById(R.id.navPill)
        // 尺寸变化（首次显示/旋转）时把胶囊高亮对准当前 Tab，不做动画
        bottomNav.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) movePill(pillIdx, animate = false)
        }
        tabs = listOf(
            Triple(
                findViewById<LinearLayout>(R.id.tabHome),
                findViewById<ImageView>(R.id.tIconHome),
                findViewById<TextView>(R.id.tLabelHome)
            ),
            Triple(
                findViewById<LinearLayout>(R.id.tabLibrary),
                findViewById<ImageView>(R.id.tIconLibrary),
                findViewById<TextView>(R.id.tLabelLibrary)
            ),
            Triple(
                findViewById<LinearLayout>(R.id.tabSearch),
                findViewById<ImageView>(R.id.tIconSearch),
                findViewById<TextView>(R.id.tLabelSearch)
            ),
            Triple(
                findViewById<LinearLayout>(R.id.tabMine),
                findViewById<ImageView>(R.id.tIconMine),
                findViewById<TextView>(R.id.tLabelMine)
            )
        )
        tabs.forEachIndexed { idx, (root, _, _) ->
            root.setOnClickListener { switchTo(idx) }
            // 0.2s 原位缩放手感（App Craft Pro 规则 6）
            root.stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(this, R.animator.press_scale)
        }
        selectTab(0)
        // 入场 + 多元素编排：底栏上滑淡入，四入口 60ms 错峰（活泼性格）
        if (!(Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) {
            val wrap = findViewById<View>(R.id.bottomNavWrap)
            wrap.alpha = 0f
            wrap.translationY = 40f * resources.displayMetrics.density
            wrap.animate().alpha(1f).translationY(0f).setDuration(380L)
                .setInterpolator(android.view.animation.PathInterpolator(0.3f, 1.2f, 0.4f, 1f))
                .start()
            tabs.forEachIndexed { i, (rootView, _, _) ->
                rootView.alpha = 0f
                rootView.translationY = 16f * resources.displayMetrics.density
                rootView.animate().alpha(1f).translationY(0f)
                    .setStartDelay(80L + i * 60L).setDuration(280L)
                    .setInterpolator(android.view.animation.PathInterpolator(0.3f, 1.3f, 0.4f, 1f))
                    .start()
            }
        }
        // <1s 棱镜开屏：内容缩放入场，不再干等（规则 10）
        splashBox.startAnimation(android.view.animation.AnimationUtils.loadAnimation(this, R.anim.prism_enter))
        container = findViewById(R.id.container)

        // 边到边 insets：状态栏高度给 Banner / 其他页让位，导航栏高度给悬浮胶囊避让
        val rootView = findViewById<View>(R.id.mainRoot)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
            val sb = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
            val nb = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
            statusBarH = sb
            mainBox.setPadding(0, 0, 0, nb)
            splashBox.setPadding(0, sb, 0, nb)
            loginBox.setPadding(0, sb, 0, 0)
            updateChrome()
            insets
        }
        updateChrome()
    }

    /** 状态栏高度（边到边模式下由 insets 回填） */
    private var statusBarH = 0

    /** 供各 Fragment 取状态栏高度 */
    val statusBarHeight: Int
        get() {
            if (statusBarH > 0) return statusBarH
            val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
            return if (resId > 0) resources.getDimensionPixelSize(resId) else 0
        }

    /** 系统栏配色跟着当前 Tab 走（首页已改为白底卡片，不再需要透图） */
    private fun updateChrome() {
        applySystemBarsAppearance()
    }

    /**
     * 首页顶部从 v5.23.11 起是「白底 + 深色图标」的焦点图卡片，
     * 与其他页面一致，直接沿用基类逻辑：铺页面底色 + 深色图标。
     * 之前那套「状态栏透出 Banner、图标改浅色」的分支已经不需要了。
     */
    override fun statusFillColor(): Int? = null

    private fun isHomeShowing(): Boolean =
        ::mainBox.isInitialized && mainBox.visibility == View.VISIBLE && currentTab == 0

    private fun baseOf(idx: Int) = "https://" + Net.MIRRORS[idx]

    // ---------------- 启动超时兜底：给「网页模式」出口 ----------------

    private fun startWatchdog() {
        watchdog.removeCallbacksAndMessages(null)
        watchdog.postDelayed({ onSlow() }, 15_000L)
    }

    /**
     * 15 秒还没进首页：
     * - 还停在启动页：有新版本就弹窗（更新 / 网页模式二选一），否则只露出「先打开网页模式」文字链接；
     * - 已进主界面但首页空着 → 弹窗给选择。
     */
    private fun onSlow() {
        if (homeReady || watchdogDone || isFinishing || isDestroyed) return
        val onSplash = splashBox.visibility == View.VISIBLE
        val onHome = mainBox.visibility == View.VISIBLE && currentTab == 0
        if (onSplash) {
            watchdogDone = true
            if (pendingUpdate != null && !updateDialogShown) {
                // 验证卡住 + 有新版本：直接给三条路，别让人干等
                PowLog.add("启动超 15s 且有新版本，弹出「更新/网页模式」选择")
                showSlowDialog(timeout = true, onSplash = true)
            } else {
                // 已经提示过更新（或本来就没更新）：只露文字链接，不再打断
                splashWeb.visibility = View.VISIBLE
                PowLog.add("启动超过 15s 仍在验证，露出网页模式入口")
            }
        } else if (onHome) {
            watchdogDone = true
            showSlowDialog()
        }
    }

    /** 首页内容已上屏（HomeFragment 回调） */
    fun onHomeLoaded() {
        homeReady = true
        watchdog.removeCallbacksAndMessages(null)
    }

    // ---------------- 自动检查更新 ----------------

    private var updateChecked = false

    /**
     * 开屏就查，不等进首页。
     * 检查走蓝奏云（独立域名），所以站点卡在验证时也能拿到结果。
     * 查到只记下来，「卡住」时才提示；正常进首页一律不打扰。
     */
    private fun checkUpdateEarly() {
        if (updateChecked) return
        updateChecked = true
        scope.launch {
            delay(700) // 让启动页先画出来，别抢首帧
            if (isFinishing || isDestroyed) return@launch
            val r = try {
                Update.check(this@MainActivity)
            } catch (e: Exception) {
                return@launch
            }
            val info = r.info ?: return@launch
            if (r.state != Update.State.NEW) return@launch
            // 只对带版本号的包生效；「新文件」兜底没有版本号，忽略跳过设置
            if (info.code > 0 && Update.skipCode(this@MainActivity) == info.code) return@launch
            if (isFinishing || isDestroyed) return@launch
            pendingUpdate = info
            PowLog.add("开屏检测到新版本 v${info.name}（进首页前不提示）")
            // 只在已经卡在启动页时才可能弹，正常流程下这个调用什么都不做
            maybePromptIfStuck()
        }
    }

    /**
     * 唯一会主动弹更新的场景：**卡住了**。
     * 1. 启动页卡超过 10 秒 → 弹（附「网页模式」出口）；
     * 2. 15 秒 watchdog、首页加载失败 → 由 showSlowDialog 带出来。
     *
     * 正常进首页永远不弹，用户想看更新自己去「我的 → 检查更新」。
     */
    private fun maybePromptIfStuck() {
        val info = pendingUpdate ?: return
        if (updateDialogShown || isFinishing || isDestroyed) return
        val onSplash = ::splashBox.isInitialized && splashBox.visibility == View.VISIBLE
        val waited = System.currentTimeMillis() - splashAt
        if (onSplash && waited > 10_000L) {
            showStuckUpdateDialog(info, "安全验证已经卡了 10 秒")
        }
    }

    /**
     * 卡住时的更新提示：更新 / 网页模式 / 稍后。
     * 这是唯一一处会主动弹更新窗的地方。
     */
    private fun showStuckUpdateDialog(info: Update.Info, head: String, allowWeb: Boolean = true) {
        if (updateDialogShown || isFinishing || isDestroyed) return
        updateDialogShown = true
        val numName = info.name.removePrefix("v")
        val isVer = numName.firstOrNull()?.isDigit() == true
        val msg = buildString {
            append(head).append("，同时检测到有新版本")
            if (isVer) append(" v").append(numName)
            append("。\n\n")
            append("新版可能已经适配站点的验证改动，先更新往往能直接进去。\n")
            if (allowWeb) append("也可以先打开「网页模式」，那边一般不受影响。\n")
            append("\n当前 v").append(Update.currentName)
            if (isVer) append("  →  最新 v").append(numName)
            if (info.size > 0) append("（").append(Update.humanSize(info.size)).append("）")
        }
        val b = AlertDialog.Builder(this)
            .setTitle(if (isVer) "发现新版本 v$numName" else "分享里有新安装包")
            .setMessage(msg)
            .setPositiveButton("立即更新") { _, _ -> startActivity(UpdateActivity.intent(this)) }
        if (allowWeb) {
            b.setNeutralButton("网页模式") { _, _ -> openWebMode() }
                .setNegativeButton("稍后", null)
        } else {
            b.setNegativeButton("稍后", null)
        }
        b.show()
    }

    /** 首页加载异常：同样给出口，不用干等 15 秒 */
    fun onHomeLoadFailed() {
        if (homeReady || watchdogDone || isFinishing || isDestroyed) return
        if (mainBox.visibility != View.VISIBLE || currentTab != 0) return
        watchdogDone = true
        watchdog.removeCallbacksAndMessages(null)
        showSlowDialog(timeout = false)
    }

    private fun showSlowDialog(timeout: Boolean = true, onSplash: Boolean = false) {
        if (slowDialogShown) return
        slowDialogShown = true
        val head = if (timeout) "已经等了 15 秒还没进入首页" else "首页没能加载出来"
        // 卡住时如果已经探到新版，直接给「更新 / 网页模式」二选一
        val up = pendingUpdate
        if (up != null && !updateDialogShown) {
            if (onSplash) splashWeb.visibility = View.VISIBLE
            showStuckUpdateDialog(up, head)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("加载有点慢")
            .setMessage(
                "$head，站点可能正在调整安全验证。\n\n" +
                    "可以先打开「网页模式」，那边通常能正常访问，功能也更完整。\n" +
                    "想查原因可到「我的 → 验证诊断」。"
            )
            .setPositiveButton("打开网页模式") { _, _ -> openWebMode() }
            .setNegativeButton("继续等待", null)
            .show()
    }

    private fun openWebMode() {
        retryHomeAfterWeb = true
        try {
            startActivity(WebActivity.intent(this, Net.base))
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开网页模式", Toast.LENGTH_SHORT).show()
        }
    }

    private fun bootstrap() {
        Net.setMirror(mirrorIdx)
        loginMirror.text = "线路：${Net.MIRROR_NAMES[mirrorIdx]}（点击切换）"
        splashBox.visibility = View.VISIBLE
        splashRetry.visibility = View.GONE
        splashWeb.visibility = View.GONE
        splashProgress.visibility = View.VISIBLE
        splashStatus.text = getString(R.string.splash_pow)
        scope.launch {
            val state = Net.checkSession(Net.base)
            when (state) {
                Net.STATE_OK -> enterMain()
                Net.STATE_NOLOGIN -> showLogin()
                else -> {
                    splashStatus.text = getString(R.string.splash_fail)
                    splashProgress.visibility = View.GONE
                    splashRetry.visibility = View.VISIBLE
                    splashWeb.visibility = View.VISIBLE
                    PowLog.add("启动失败：会话检查未通过（$state）")
                }
            }
        }
    }

    private fun showLogin() {
        splashBox.visibility = View.GONE
        mainBox.visibility = View.GONE
        loginBox.visibility = View.VISIBLE
        loginTips.visibility = View.GONE
        btnLogin.isEnabled = true
        Net.resetExpiredFlag()
        updateChrome()
    }

    private fun enterMain() {
        splashBox.visibility = View.GONE
        loginBox.visibility = View.GONE
        mainBox.visibility = View.VISIBLE
        if (!entered) {
            entered = true
            switchTo(0)
        }
        // 过了验证不等于首页有内容：这里重新计时，避免首页空白时没有出口
        if (!homeReady) {
            watchdogDone = false
            startWatchdog()
        }
        updateChrome()
    }

    /** 各 Tab 的 Fragment 实例：切换用 hide/show，保留列表位置与已加载数据 */
    private val tabFrags = HashMap<Int, Fragment>()

    fun switchTo(idx: Int, libDir: String? = null, libQuery: String? = null) {
        currentTab = idx

        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        // Activity 重建后 FragmentManager 会恢复旧实例，这里清掉不在缓存表里的，避免叠加
        fm.fragments.filter { it.isAdded && it.id == R.id.container && tabFrags.values.none { t -> t === it } }
            .forEach { tx.remove(it) }
        tabFrags.forEach { (i, f) -> if (i != idx && f.isAdded && !f.isHidden) tx.hide(f) }

        // 影库的入口参数可能不同（底部 Tab / 首页「更多」），不同则换新页面
        if (idx == 1) {
            val old = tabFrags[1]
            if (old != null) {
                val a = old.arguments
                val same = a?.getString("dir") == libDir && a?.getString("query") == libQuery
                if (!same) {
                    tx.remove(old)
                    tabFrags.remove(1)
                }
            }
        }

        val cached = tabFrags[idx]
        if (cached != null && cached.isAdded) {
            tx.show(cached)
        } else {
            val f: Fragment = when (idx) {
                0 -> HomeFragment()
                1 -> LibraryFragment().apply {
                    arguments = Bundle().apply {
                        putString("dir", libDir)
                        putString("query", libQuery)
                    }
                }
                2 -> SearchFragment()
                else -> MineFragment()
            }
            tabFrags[idx] = f
            tx.add(R.id.container, f, "tab$idx")
        }
        // 同步提交：新页面与状态栏底色在同一帧上屏，切换时不会先白一下/黑一下
        tx.commitNowAllowingStateLoss()
        // 页面先上屏，再启动导航/内容动画，避免回首页时同步上屏挤掉动画帧
        selectTab(idx)
        updateChrome()
    }

    /** 返回键：非首页先回首页，首页才退出（避免在影库里直接退回桌面） */
    private fun bindBackBehavior() {
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val onMain = mainBox.visibility == View.VISIBLE
                // 影库里筛选面板展开时，先收起面板
                if (onMain && currentTab == 1) {
                    val lib = tabFrags[1]
                    if (lib is LibraryFragment && lib.isAdded && !lib.isHidden && lib.isFilterOpenNow()) {
                        lib.closeFilter()
                        return
                    }
                }
                if (onMain && currentTab != 0) {
                    switchTo(0)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    /**
     * 底部导航：一号技能组合（新设计 + 10 墨滴相连 + 浮·基础胶囊 + 活泼性格）。
     * 墨滴拉伸成液桥再收拢（两段 350ms ease-out-back 过冲），图标弹跳带旋转摆动；
     * 入场：底栏上滑 + 四入口 60ms 错峰；状态反馈：按压缩放 + 选中放大；
     * 环境氛围：墨滴 2.4s 轻微呼吸。减少动态效果时全部直接落位。
     */
    private fun selectTab(idx: Int) {
        pillIdx = idx
        movePill(idx, animate = true)
        tabs.forEachIndexed { i, (_, icon, label) ->
            val root = tabs[i].first
            val selected = i == idx
            val c = getColor(if (selected) R.color.accent else R.color.text_dim)
            icon.setColorFilter(c)
            label.setTextColor(c)
            label.setTypeface(label.typeface, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)

            // 墨滴相连：四项等宽不跳动，选中反馈交给液桥 + 图标标签
            val lp = root.layoutParams as? LinearLayout.LayoutParams
            if (lp != null && lp.weight != 1f) {
                lp.weight = 1f
                root.layoutParams = lp
            }
            root.setBackgroundResource(android.R.color.transparent)
            root.isSelected = selected
            root.contentDescription = if (selected) {
                "${label.text}，当前页面"
            } else {
                label.text.toString()
            }

            // 160–220ms 的低成本反馈：只动 transform / alpha，连续点击时自动接续到最终状态。
            val lift = if (selected) -1f * resources.displayMetrics.density else 0f
            val motionMs = if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) 0L else 200L
            root.animate().translationY(lift).setDuration(motionMs).start()
            icon.animate()
                .scaleX(if (selected) 1.08f else 1f)
                .scaleY(if (selected) 1.08f else 1f)
                .alpha(if (selected) 1f else 0.70f)
                .setDuration(motionMs)
                .start()
            // 活泼性格：新选中图标弹跳 + 旋转摆动，ease-out-back 过冲
            if (selected && idx != prevPillIdx && motionMs > 0L) {
                android.animation.ObjectAnimator.ofFloat(
                    icon, "translationY", 0f, -4f * resources.displayMetrics.density, 0f
                ).apply {
                    duration = 320L
                    interpolator = android.view.animation.PathInterpolator(0.3f, 1.3f, 0.4f, 1f)
                    start()
                }
                android.animation.ObjectAnimator.ofFloat(icon, "rotation", 0f, -5f, 4f, 0f).apply {
                    duration = 340L
                    start()
                }
            }
            label.animate()
                .alpha(if (selected) 1f else 0.70f)
                .scaleX(if (selected) 1.02f else 1f)
                .scaleY(if (selected) 1.02f else 1f)
                .setDuration(motionMs)
                .start()
        }
        prevPillIdx = idx
    }

    /** 墨滴相连：纯 transform 拉伸（scaleX），不改 layout 宽度，避免每帧布局重算卡顿。 */
    private fun movePill(idx: Int, animate: Boolean) {
        if (!::navPill.isInitialized || !::bottomNav.isInitialized) return
        val navWidth = bottomNav.width
        if (navWidth == 0 || !::tabs.isInitialized || tabs.isEmpty()) return
        val density = resources.displayMetrics.density
        val baseWidth = 68f * density
        val tabWidth = navWidth.toFloat() / tabs.size
        val targetCenter = tabWidth * idx + tabWidth / 2f
        val targetX = targetCenter - baseWidth / 2f
        val reduced = Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()
        liquidAnimator?.cancel()
        breathingAnimator?.cancel()
        navPill.animate().cancel()
        navPill.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        if (!animate || reduced || navPill.translationX == 0f) {
            navPill.translationX = targetX
            navPill.scaleX = 1f
            navPill.scaleY = 1f
        } else {
            val fromCenter = navPill.translationX + baseWidth / 2f
            val fromScale = navPill.scaleX.coerceAtLeast(1f)
            val bridgeLeft = minOf(fromCenter - baseWidth * fromScale / 2f, targetX)
            val bridgeRight = maxOf(fromCenter + baseWidth * fromScale / 2f, targetX + baseWidth)
            val bridgeCenter = (bridgeLeft + bridgeRight) / 2f
            val bridgeScale = (bridgeRight - bridgeLeft) / baseWidth
            navPill.postOnAnimation {
                liquidAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 420L
                    startDelay = if (idx == 0) 150L else 60L
                    interpolator = android.view.animation.PathInterpolator(0.3f, 1.3f, 0.4f, 1f)
                    addUpdateListener { va ->
                        val t = va.animatedValue as Float
                        if (t < 0.45f) {
                            val k = t / 0.45f
                            val center = fromCenter + (bridgeCenter - fromCenter) * k
                            navPill.translationX = center - baseWidth / 2f
                            navPill.scaleX = fromScale + (bridgeScale - fromScale) * k
                            navPill.scaleY = 1f - 0.10f * k
                        } else {
                            val k = (t - 0.45f) / 0.55f
                            val center = bridgeCenter + (targetCenter - bridgeCenter) * k
                            navPill.translationX = center - baseWidth / 2f
                            navPill.scaleX = bridgeScale + (1f - bridgeScale) * k
                            navPill.scaleY = 0.90f + 0.10f * k
                        }
                    }
                    start()
                }
            }
        }
        if (!reduced) {
            breathingAnimator = ValueAnimator.ofFloat(1f, 1.02f, 1f).apply {
                duration = 2400L
                repeatCount = ValueAnimator.INFINITE
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                var lastBreath = 0L
                addUpdateListener { va ->
                    val now = android.os.SystemClock.uptimeMillis()
                    if (liquidAnimator?.isRunning != true && now - lastBreath >= 66L) {
                        lastBreath = now
                        navPill.scaleX = va.animatedValue as Float
                    }
                }
                start()
            }
        }
    }

    private fun showTips(msg: String) {
        loginTips.text = msg
        loginTips.visibility = View.VISIBLE
    }

    private fun doLogin() {
        val u = etUser.text?.toString()?.trim().orEmpty()
        val p = etPass.text?.toString().orEmpty()
        if (u.length < 2) { showTips("请输入用户名或邮件地址"); return }
        if (p.length < 6) { showTips("密码长度需为 6-20 位"); return }
        btnLogin.isEnabled = false
        btnLogin.text = "登录中…（安全验证）"
        loginTips.visibility = View.GONE
        scope.launch {
            val r = Net.login(Net.base, u, p, cbRemember.isChecked)
            btnLogin.isEnabled = true
            btnLogin.text = getString(R.string.btn_login)
            when (r) {
                is Net.LoginResult.Success -> {
                    Toast.makeText(this@MainActivity, "登录成功", Toast.LENGTH_SHORT).show()
                    entered = false
                    enterMain()
                }
                is Net.LoginResult.Failed -> showTips(r.msg)
                is Net.LoginResult.NeedWebLogin -> {
                    // 需要图形验证码等只能在网页完成的场景，直接转到网页登录
                    // （安全验证已由 WebView 内的原生算力接管，不会再卡在 0%）
                    Toast.makeText(this@MainActivity, "已转到网页登录", Toast.LENGTH_SHORT).show()
                    webLoginPending = true
                    startActivity(WebActivity.intent(this@MainActivity, Net.base + "/user/login"))
                }
            }
        }
    }

    fun showMirrorMenu(anchor: View) {
        GlassDialog.singleChoice(
            this,
            "线路切换",
            Net.MIRROR_NAMES.toList(),
            mirrorIdx
        ) { idx ->
            if (idx != mirrorIdx) {
                mirrorIdx = idx
                prefs.edit().putInt("mirror", idx).apply()
                Net.setMirror(idx)
                loginMirror.text = "线路：${Net.MIRROR_NAMES[idx]}（点击切换）"
                Toast.makeText(this, "已切换线路：${Net.MIRROR_NAMES[idx]}", Toast.LENGTH_SHORT).show()
                entered = false
                bootstrap()
            }
        }.show()
    }
}
