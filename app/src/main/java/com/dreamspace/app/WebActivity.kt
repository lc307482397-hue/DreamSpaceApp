package com.dreamspace.app

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.MenuItem
import android.view.View
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.math.BigInteger

/**
 * 网页模式：浏览未做原生的页面（解析/科学/资源广场/账号设置等）
 */
class WebActivity : BaseActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var toolbar: Toolbar
    private lateinit var webProgress: LinearProgressIndicator
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var web: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private lateinit var fileChooserLauncher: ActivityResultLauncher<Intent>
    private var returned = false

    companion object {
        fun intent(ctx: Context, url: String): Intent =
            Intent(ctx, WebActivity::class.java).putExtra("url", url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_web)
        toolbar = findViewById(R.id.webToolbar)
        webProgress = findViewById(R.id.webProgress2)
        swipe = findViewById(R.id.swipe2)
        web = findViewById(R.id.web2)
        // 顶栏让出状态栏高度（状态栏底色由基类垫片绘制，与页面同色）
        val baseBarH = toolbar.layoutParams.height
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(toolbar) { _, insets ->
            val sb = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
            if (sb > 0 && toolbar.layoutParams.height != baseBarH + sb) {
                toolbar.layoutParams = toolbar.layoutParams.apply { height = baseBarH + sb }
                toolbar.setPadding(toolbar.paddingLeft, sb, toolbar.paddingRight, toolbar.paddingBottom)
            }
            // 边到边后软键盘不再自动顶起窗口，手动让位
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            if (swipe.paddingBottom != ime) swipe.setPadding(0, 0, 0, ime)
            insets
        }
        webProgress.setIndicatorColor(getColor(R.color.accent))
        webProgress.setTrackColor(getColor(R.color.stroke))
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "网页模式"
        fileChooserLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            fileChooserCallback?.onReceiveValue(uris ?: arrayOf())
            fileChooserCallback = null
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = Net.UA
        }
        cm.setAcceptThirdPartyCookies(web, true)
        // 旧版本缓存过站点的安全验证脚本，升级后清一次缓存，确保走原生加速版
        val cp = getSharedPreferences("web_cache", MODE_PRIVATE)
        if (cp.getInt("ver", 0) < 57) {
            web.clearCache(true)
            cp.edit().putInt("ver", 57).apply()
        }
        // 安全验证的算力交给原生：WebView 里跑 40 万次大数平方会退回主线程，进度卡在 0~1%
        web.addJavascriptInterface(PowBridge(), "NativePow")
        swipe.setOnRefreshListener { web.reload() }
        web.viewTreeObserver.addOnScrollChangedListener { swipe.isEnabled = web.scrollY == 0 }

        web.webViewClient = object : WebViewClient() {
            // 用原生加速版脚本替换站点的安全验证脚本（同一份 powSolve-*.js 在所有页面通用）
            override fun shouldInterceptRequest(
                view: WebView, request: WebResourceRequest
            ): WebResourceResponse? {
                val path = request.url?.path ?: return null
                if (path.contains("/js/powSolve") && path.endsWith(".js")) {
                    return try {
                        val js = assets.open("pow_native.js").bufferedReader().use { it.readText() }
                        WebResourceResponse(
                            "application/javascript", "UTF-8", 200, "OK",
                            mapOf(
                                "Cache-Control" to "no-store",
                                "Access-Control-Allow-Origin" to "*"
                            ),
                            ByteArrayInputStream(js.toByteArray(Charsets.UTF_8))
                        )
                    } catch (e: Exception) { null }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                val host = url.host ?: return false
                return if (Net.MIRRORS.contains(host) || host.endsWith("1234cdn.com")) false
                else {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                        Toast.makeText(this@WebActivity, "无法打开外部链接", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                webProgress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView, url: String) {
                swipe.isRefreshing = false
                webProgress.visibility = View.GONE
                // 网页里登录/退出后立刻把会话同步回原生网络层，返回后不用手动点重登
                try { Net.importCookiesFromWebView(override = true) } catch (e: Exception) { }
                // 从登录页成功跳回首页 = 登录完成，自动回到 App
                val fromLogin = intent.getStringExtra("url")?.contains("/user/login") == true
                if (fromLogin && isLoginHome(url) && !returned) {
                    returned = true
                    Toast.makeText(this@WebActivity, "登录成功", Toast.LENGTH_SHORT).show()
                    view.postDelayed({ if (!isFinishing) finish() }, 400)
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (newProgress >= 100) webProgress.visibility = View.GONE
                else {
                    webProgress.visibility = View.VISIBLE
                    webProgress.setProgressCompat(newProgress, true)
                }
            }

            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileChooserCallback?.onReceiveValue(arrayOf())
                fileChooserCallback = callback
                return try {
                    fileChooserLauncher.launch(params.createIntent())
                    true
                } catch (e: Exception) {
                    fileChooserCallback = null
                    false
                }
            }
        }
        web.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            try {
                val name = URLUtil.guessFileName(url, contentDisposition, mimetype)
                val req = DownloadManager.Request(Uri.parse(url))
                req.addRequestHeader("User-Agent", userAgent ?: Net.UA)
                val cookie = CookieManager.getInstance().getCookie(url)
                if (!cookie.isNullOrBlank()) req.addRequestHeader("Cookie", cookie)
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                Toast.makeText(this, "已开始下载：$name", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e2: Exception) {
                    Toast.makeText(this, "下载失败", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val url = intent.getStringExtra("url") ?: Net.base
        web.loadUrl(url)
    }

    /**
     * 网页模式顶栏是页面底色，状态栏区域显式填同色：部分 ROM 会把"透明状态栏"
     * 画成深色，显式给不透明色更稳（这里不存在切 Tab，不会闪）。
     */
    override fun applySystemBarsAppearance() {
        super.applySystemBarsAppearance()
        val bg = getColor(R.color.bg)
        if (window.statusBarColor != bg) window.statusBarColor = bg
        setStatusIcons(light = isLightBackground())
    }

    private fun isLoginHome(url: String): Boolean {
        val u = Uri.parse(url)
        val path = u.path.orEmpty()
        return (path.isEmpty() || path == "/") && Net.MIRRORS.contains(u.host.orEmpty())
    }

    /**
     * 给网页里的安全验证提供原生算力：y = x^(2^t) mod N。
     * 结果通过 window.__powDone(id, y) 回传，页面继续走它自己的提交流程。
     */
    private inner class PowBridge {
        @JavascriptInterface
        fun solve(n: String, x: String, t: Int, id: String) {
            scope.launch {
                val y = withContext(Dispatchers.IO) {
                    try {
                        val bn = BigInteger(n, 16)
                        val bx = BigInteger(x, 16)
                        bx.modPow(BigInteger.ONE.shiftLeft(t), bn).toString(16)
                    } catch (e: Exception) { "" }
                }
                if (y.isEmpty() || isFinishing || isDestroyed) return@launch
                try {
                    web.evaluateJavascript(
                        "window.__powDone && window.__powDone('$id','$y')", null
                    )
                } catch (e: Exception) { }
            }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    override fun onDestroy() {
        scope.cancel()
        try {
            (swipe.parent as? android.view.ViewGroup)?.removeView(web)
            web.destroy()
        } catch (e: Exception) { }
        CookieManager.getInstance().flush()
        // 网页里登录/退出后，把会话同步回原生网络层
        try { Net.importCookiesFromWebView(override = true) } catch (e: Exception) { }
        super.onDestroy()
    }
}
