package com.dreamspace.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 安全验证兜底页（静默 WebView）。
 *
 * 只有原生 PoW 四档全部失败时才会启动，意味着站点把验证协议改了。
 * 这里**不注入任何脚本**，完全让站点自己的前端 JS 跑一遍 —— 站点改协议必然同步改自家 JS，
 * 所以这是天然「免发版」的适配通道。检测到 browser_verified 后把 cookie 取回网络层并自动关闭。
 */
class SilentVerifyActivity : BaseActivity() {

    companion object {
        private const val EXTRA_BASE = "base"
        private const val EXTRA_TEST = "test"
        private const val TIMEOUT_MS = 45_000L

        fun intent(ctx: Context, base: String, test: Boolean = false): Intent =
            Intent(ctx, SilentVerifyActivity::class.java)
                .putExtra(EXTRA_BASE, base)
                .putExtra(EXTRA_TEST, test)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }

    private lateinit var base: String
    private lateinit var status: TextView
    private var web: WebView? = null
    private var done = false
    private var elapsed = 0
    private var testMode = false
    private val handler = Handler(Looper.getMainLooper())

    /** 整页铺满，不需要状态栏垫片 */
    override fun statusFillColor(): Int? = null
    override fun statusFillRes(): Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_silent_verify)
        base = intent.getStringExtra(EXTRA_BASE)?.takeIf { it.isNotBlank() } ?: Net.base
        testMode = intent.getBooleanExtra(EXTRA_TEST, false)
        status = findViewById(R.id.svStatus)
        findViewById<View>(R.id.svCancel).setOnClickListener {
            PowLog.add("用户取消兜底")
            finishWith(false)
        }
        startWeb()
        handler.postDelayed(tick, 1_000L)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startWeb() {
        val w = WebView(this)
        w.setBackgroundColor(Color.WHITE)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = Net.UA
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, req: WebResourceRequest?): Boolean = false
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!done) check("页面就绪")
            }
        }
        findViewById<FrameLayout>(R.id.svHost).addView(
            w,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        web = w
        // 把已登录的 cookie 交给 WebView，兜底时不会退成未登录
        try { Net.syncToWebView() } catch (e: Exception) { }
        w.loadUrl(base)
        PowLog.add("兜底页启动 ${base.removePrefix("https://").trimEnd('/')}")
    }

    private val tick = object : Runnable {
        override fun run() {
            if (done) return
            elapsed += 1
            if (elapsed >= 4) status.text = "站点验证规则有更新，正在自动适配（${elapsed}s）"
            check("轮询")
            if (elapsed >= (TIMEOUT_MS / 1000)) {
                PowLog.add("兜底超时 ${elapsed}s")
                finishWith(false)
                return
            }
            handler.postDelayed(this, 1_000L)
        }
    }

    private fun check(tag: String) {
        if (done) return
        val cookie = try {
            CookieManager.getInstance().getCookie(base)
        } catch (e: Exception) {
            null
        }
        if (cookie != null && cookie.contains("browser_verified")) {
            PowLog.add("兜底检测到 browser_verified（$tag）")
            finishWith(true)
        }
    }

    private fun finishWith(ok: Boolean) {
        if (done) return
        done = true
        handler.removeCallbacksAndMessages(null)
        if (ok) {
            try { Net.importCookiesFromWebView(override = true) } catch (e: Exception) { }
            if (testMode) {
                Toast.makeText(applicationContext, "兜底验证通过，通道可用", Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(
                applicationContext,
                if (testMode) "兜底验证失败，站点可能要人工验证" 
                else "自动验证未通过，可到「我的 → 网页模式」手动完成一次",
                Toast.LENGTH_LONG
            ).show()
        }
        Net.completeWebFallback(ok)
        releaseWeb()
        finish()
    }

    private fun releaseWeb() {
        web?.let {
            it.stopLoading()
            (it.parent as? FrameLayout)?.removeView(it)
            it.destroy()
        }
        web = null
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (!done) {
            done = true
            Net.completeWebFallback(false)
        }
        releaseWeb()
        super.onDestroy()
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }
}
