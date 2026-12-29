package com.dreamspace.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * 基类：全 App 只保留日间（浅色）配色，强制 UI_MODE_NIGHT_NO，
 * 不跟随系统深色模式，避免从播放页返回后页面变成深色。
 *
 * 系统栏（v6）：状态栏底色不再交给 window.statusBarColor —— 部分 ROM 会把它
 * 重置成半透明黑，切换页面时还会闪一下。改为在窗口内状态栏区域垫一块同色 View，
 * 系统栏本身始终透明，只负责图标明暗。视觉上永远与页面同色，也不会闪。
 */
abstract class BaseActivity : AppCompatActivity() {

    private var statusFill: View? = null

    /** 纯黑页面（播放器）始终用浅色状态栏图标 */
    protected open val forceDarkSystemBars: Boolean = false

    /** 沉浸式：状态栏透明，内容顶到屏幕最上方（首页 Banner） */
    protected open val immersiveStatusBar: Boolean = false

    override fun attachBaseContext(newBase: Context) {
        // 只保留日间模式：无论系统/历史偏好如何，一律按浅色资源加载
        val config = Configuration(newBase.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            Configuration.UI_MODE_NIGHT_NO
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBarsAppearance()
    }

    override fun setContentView(layoutResId: Int) {
        super.setContentView(layoutResId)
        installStatusFill()
    }

    override fun setContentView(view: View?) {
        super.setContentView(view)
        installStatusFill()
    }

    override fun setContentView(view: View?, params: ViewGroup.LayoutParams?) {
        super.setContentView(view, params)
        installStatusFill()
    }

    /** AppCompat 会在 onPostCreate 里按夜间模式重置系统栏图标，这里再压一次 */
    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        applySystemBarsAppearance()
        window.decorView.post { applySystemBarsAppearance() }
    }

    override fun onResume() {
        super.onResume()
        Net.attachForeground(this)
        applySystemBarsAppearance()
    }

    override fun onPause() {
        super.onPause()
        Net.detachForeground(this)
    }

    /** 部分 ROM 在窗口获得焦点后会重置系统栏图标模式，这里再兜一次 */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBarsAppearance()
    }

    /**
     * 状态栏垫片底色。默认 null = 垫片完全透明，让全屏 windowBackground 的
     * 四极柔光场（ambient_bg）从屏幕顶端连续铺下来，状态栏与页面连成一片，
     * 这才是真沉浸式 —— 不再额外盖一块颜色各异的 status_ambient 色带
     * （那会在状态栏底部留下一道明显的分界线）。
     *
     * 各页面的内容让位由自身 setPadding(statusBarHeight) 负责，与本垫片无关；
     * 垫片仅保留为「需要时可覆写成纯色」的扩展点，默认不绘制任何东西。
     */
    protected open fun statusFillRes(): Int? = null

    /** 兼容旧覆写：子类返回具体颜色时优先用颜色 */
    protected open fun statusFillColor(): Int? = null

    /** 在窗口内容顶部垫一块状态栏高度的光场（沉浸式） */
    private fun installStatusFill() {
        if (statusFill != null) return
        val root = findViewById<ViewGroup>(android.R.id.content) ?: return
        val v = View(this)
        v.isClickable = false
        v.isFocusable = false
        v.visibility = View.INVISIBLE
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, statusBarHeightPx())
        lp.gravity = Gravity.TOP
        root.addView(v, lp)
        statusFill = v

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sb = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            if (sb > 0) {
                val cur = v.layoutParams as? FrameLayout.LayoutParams
                if (cur != null && cur.height != sb) {
                    cur.height = sb
                    v.layoutParams = cur
                }
            }
            applyStatusFill()
            insets
        }
        v.post { applyStatusFill() }
    }

    private fun applyStatusFill() {
        val v = statusFill ?: return
        val color = statusFillColor()
        val res = statusFillRes()
        if (color == null && res == null) {
            if (v.visibility != View.INVISIBLE) v.visibility = View.INVISIBLE
            return
        }
        val key = color ?: res ?: 0
        if (v.tag != key) {
            if (color != null) {
                v.setBackgroundColor(color)
            } else {
                v.setBackgroundResource(res!!)
            }
            v.tag = key
        }
        if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
    }

    protected fun statusBarHeightPx(): Int {
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else 0
    }

    /**
     * 系统栏配色：
     * - 系统栏本身永远透明，视觉底色由状态栏垫片决定（见 installStatusFill）
     * - 图标明暗按页面底色亮度决定
     */
    protected open fun applySystemBarsAppearance() {
        // 必须先声明由窗口绘制系统栏底色并清掉半透明标志
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)

        // 从全屏播放器返回时，把被隐藏的系统栏恢复出来
        WindowCompat.getInsetsController(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())

        applyStatusFill()

        if (forceDarkSystemBars) {
            setStatusBarColorOnce(Color.TRANSPARENT)
            setNavBarColorOnce(Color.BLACK)
            setStatusIcons(light = false)
            setNavIcons(light = false)
            return
        }

        if (immersiveStatusBar) {
            setStatusBarColorOnce(Color.TRANSPARENT)
            setNavBarColorOnce(getColor(R.color.bg))
            setStatusIcons(light = false)
            setNavIcons(light = isLightBackground())
            return
        }

        setStatusBarColorOnce(Color.TRANSPARENT)
        setNavBarColorOnce(getColor(R.color.bg))
        val light = isLightBackground()
        setStatusIcons(light)
        setNavIcons(light)
    }

    /** 只在颜色变化时写系统栏，减少窗口重绘 */
    private fun setStatusBarColorOnce(c: Int) {
        if (window.statusBarColor != c) window.statusBarColor = c
    }

    private fun setNavBarColorOnce(c: Int) {
        if (window.navigationBarColor != c) window.navigationBarColor = c
    }

    /** 当前页面底色是否为浅色（决定系统栏图标用深色还是浅色） */
    protected fun isLightBackground(): Boolean {
        val c = getColor(R.color.bg)
        val lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0
        return lum > 0.6
    }

    /**
     * 同时用两套 API 设置图标明暗：
     * 新版 WindowInsetsController + 旧版 systemUiVisibility（部分 ROM 只认后者）
     */
    protected fun setStatusIcons(light: Boolean) {
        val v = window.decorView
        var flags = v.systemUiVisibility
        flags = if (light) {
            flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        } else {
            flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }
        if (v.systemUiVisibility != flags) v.systemUiVisibility = flags
        val c = WindowCompat.getInsetsController(window, v)
        if (c.isAppearanceLightStatusBars != light) c.isAppearanceLightStatusBars = light
    }

    protected fun setNavIcons(light: Boolean) {
        val v = window.decorView
        var flags = v.systemUiVisibility
        flags = if (light) {
            flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else {
            flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        }
        if (v.systemUiVisibility != flags) v.systemUiVisibility = flags
        val c = WindowCompat.getInsetsController(window, v)
        if (c.isAppearanceLightNavigationBars != light) c.isAppearanceLightNavigationBars = light
    }
}
