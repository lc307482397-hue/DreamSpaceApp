package com.dreamspace.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 检查更新页（v5.20）
 * - 进来先自动查一次；有新版可直接下载安装（私有目录 + FileProvider，无需存储权限）
 * - 更新源可自定义，默认走站点约定路径
 * - 支持「从本地安装包升级」：已有 APK 文件时不用再下
 */
class UpdateActivity : BaseActivity() {

    private var result: Update.CheckResult? = null
    private var checking = false
    private var downloading = false

    /** 等用户去开「未知来源」权限的安装包，授权回来后装一次，之后清空 */
    private var pendingInstall: File? = null

    private lateinit var tvCurrent: TextView
    private lateinit var tvLatest: TextView
    private lateinit var tvState: TextView
    private lateinit var tvLog: TextView
    private lateinit var tvLogTitle: TextView
    private lateinit var tvAction: TextView
    private lateinit var tvSourceHint: TextView
    private lateinit var progBox: View
    private lateinit var progress: ProgressBar
    private lateinit var tvPct: TextView

    private val pickApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        handlePickedApk(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_update)
        findViewById<View>(R.id.upRoot).setPadding(0, statusBarHeightPx(), 0, 0)

        tvCurrent = findViewById(R.id.upCurrent)
        tvLatest = findViewById(R.id.upLatest)
        tvState = findViewById(R.id.upState)
        tvLog = findViewById(R.id.upLog)
        tvLogTitle = findViewById(R.id.upLogTitle)
        tvAction = findViewById(R.id.upAction)
        tvSourceHint = findViewById(R.id.upSourceHint)
        progBox = findViewById(R.id.upProgBox)
        progress = findViewById(R.id.upProgress)
        tvPct = findViewById(R.id.upPct)

        tvCurrent.text = "v${Update.currentName}（${Update.currentCode}）"

        findViewById<View>(R.id.upBack).setOnClickListener { finish() }
        tvAction.setOnClickListener { onAction() }
        findViewById<View>(R.id.upLocal).setOnClickListener { pickLocal() }
        findViewById<View>(R.id.upSourceBtn).setOnClickListener { showSourceDialog() }
        tvSourceHint.setOnClickListener { showSourceDialog() }

        renderSource()
        doCheck()
    }

    override fun onResume() {
        super.onResume()
        // 从「未知来源」授权页回来：只补一次安装，取消安装器后不会反复弹
        val pend = pendingInstall ?: return
        if (Update.canInstall(this)) {
            pendingInstall = null
            doInstall(pend)
        }
    }

    // ---------------- 检查 ----------------

    private fun doCheck() {
        if (checking || downloading) return
        checking = true
        result = null
        tvLatest.text = "—"
        tvState.text = "正在检查更新…"
        tvState.setTextColor(getColor(R.color.text_dim))
        tvLog.visibility = View.GONE
        tvLogTitle.visibility = View.GONE
        renderAction()
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { Update.check(this@UpdateActivity) }
            checking = false
            result = r
            renderResult(r)
        }
    }

    private fun renderResult(r: Update.CheckResult) {
        val info = r.info
        tvLatest.text = when {
            info == null && r.state == Update.State.NO_SOURCE -> "未检查"
            info == null -> "—"
            info.name.isNotBlank() -> {
                val n = info.name.removePrefix("v")
                if (n.firstOrNull()?.isDigit() == true) "v$n" else n
            }
            info.code > 0 -> info.code.toString()
            else -> "—"
        }
        when (r.state) {
            Update.State.NEW -> {
                val share = Update.isShareLink(info?.url.orEmpty())
                tvState.text = if (share) "发现新版本，需在夸克网盘里下载安装包" else "发现新版本，建议升级"
                tvState.setTextColor(getColor(R.color.suc))
                val log = info?.changelog.orEmpty().ifBlank {
                    if (share) "点「去夸克下载」打开分享页，在夸克 App 里下载安装包；\n下完回到这里点「从本地安装包升级」选中它即可。"
                    else "本次更新未提供说明。"
                }
                tvLog.text = log
                tvLog.visibility = View.VISIBLE
                tvLogTitle.visibility = View.VISIBLE
            }
            Update.State.LATEST -> {
                val remote = info?.name.orEmpty().removePrefix("v")
                val same = remote.isEmpty() || remote == Update.currentName
                tvState.text = if (same)
                    "已是最新版本（v${Update.currentName}）"
                else
                    "已是最新：本地 v${Update.currentName}，更新源里还是 v$remote（旧于本地，无需更新）"
                tvState.setTextColor(getColor(R.color.suc))
            }
            Update.State.HINT -> {
                tvState.text = r.message
                tvState.setTextColor(getColor(R.color.text_dim))
            }
            Update.State.NO_SOURCE -> {
                tvState.text = "当前已是最新版本 v${Update.currentName}（${Update.currentCode}）\n" +
                    "还没有配置更新源，本次未联网比对。点「更新源设置」填蓝奏云分享或清单地址即可自动检查；" +
                    "也可以直接下载安装包，用「从本地安装包升级」。"
                tvState.setTextColor(getColor(R.color.text_dim))
            }
            Update.State.ERROR -> {
                tvState.text = "检查失败：${r.message.ifBlank { "网络异常" }}"
                tvState.setTextColor(getColor(R.color.error))
            }
        }
        renderAction()
        renderSource()
    }

    private fun renderAction() {
        val r = result
        val share = Update.isShareLink(r?.info?.url.orEmpty())
        tvAction.text = when {
            downloading -> "下载中…"
            checking -> "检查中…"
            r == null -> "重新检查"
            r.state == Update.State.NEW && share -> "去夸克下载"
            r.state == Update.State.NEW -> "立即更新"
            r.state == Update.State.NO_SOURCE -> "设置更新源"
            else -> "重新检查"
        }
    }

    private fun renderSource() {
        val s = Update.source(this)
        tvSourceHint.text = if (s.isEmpty())
            "更新源：内置蓝奏云分享（可在「更新源设置」里更换）"
        else
            "更新源：$s"
    }

    private fun onAction() {
        if (downloading || checking) return
        when (result?.state) {
            Update.State.NEW -> startUpdate()
            Update.State.NO_SOURCE -> showSourceDialog()
            else -> doCheck()
        }
    }

    // ---------------- 下载安装 ----------------

    private fun startUpdate() {
        val info = result?.info ?: return
        // 夸克分享：先跳去下载，回来再用本地安装
        if (Update.isShareLink(info.url)) {
            openShare(info)
            return
        }
        val cached = Update.cachedApk(this, info)
        if (cached != null) {
            doInstall(cached)
            return
        }
        if (!Update.canInstall(this)) {
            AlertDialog.Builder(this)
                .setTitle("需要安装权限")
                .setMessage("下载完成后需要通过系统安装器安装新版本。\n\n请在下一页允许「影梦」安装未知应用，返回后会自动继续。")
                .setPositiveButton("去授权") { _, _ -> Update.openInstallPermission(this) }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        downloading = true
        progBox.visibility = View.VISIBLE
        progress.progress = 0
        tvPct.text = "0%"
        renderAction()
        lifecycleScope.launch {
            try {
                val f = Update.download(
                    this@UpdateActivity, info,
                    onStage = { stage ->
                        if (isFinishing || isDestroyed) return@download
                        progress.isIndeterminate = true
                        tvPct.text = stage
                    }
                ) { pct, done, total ->
                    if (isFinishing || isDestroyed) return@download
                    progress.isIndeterminate = false
                    if (pct >= 0) progress.progress = pct
                    val totalText = Update.humanSize(total)
                    tvPct.text = buildString {
                        append(if (pct >= 0) "$pct%" else "下载中")
                        append("  ")
                        append(Update.humanSize(done))
                        if (totalText.isNotEmpty()) append(" / ").append(totalText)
                    }
                }
                downloading = false
                if (isFinishing || isDestroyed) return@launch
                progBox.visibility = View.GONE
                renderAction()
                doInstall(f)
            } catch (e: Exception) {
                downloading = false
                if (isFinishing || isDestroyed) return@launch
                progBox.visibility = View.GONE
                renderAction()
                AlertDialog.Builder(this@UpdateActivity)
                    .setTitle("下载失败")
                    .setMessage((e.message ?: "网络异常") + "\n\n可以稍后重试，或用「从本地安装包升级」。")
                    .setPositiveButton("重试") { _, _ -> startUpdate() }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }

    /** 夸克分享页：匿名下载会被拦，交给浏览器/夸克 App，下完回来本地安装 */
    private fun openShare(info: Update.Info) {
        AlertDialog.Builder(this)
            .setTitle("去夸克网盘下载")
            .setMessage(
                "夸克不允许未登录直接下载，会用浏览器打开分享页。\n\n" +
                    "1. 在打开页面的右上角点「下载」（或存到夸克 App 里再下）\n" +
                    "2. 下载完成后回到影梦\n" +
                    "3. 点「从本地安装包升级」，选中刚下好的安装包"
            )
            .setPositiveButton("打开分享页") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.url)))
                } catch (e: Exception) {
                    Toast.makeText(this, "没有可打开的应用", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doInstall(f: File) {
        if (!Update.canInstall(this)) {
            pendingInstall = f
            AlertDialog.Builder(this)
                .setTitle("需要安装权限")
                .setMessage("请在下一页允许「影梦」安装未知应用，返回后会自动继续安装。")
                .setPositiveButton("去授权") { _, _ -> Update.openInstallPermission(this) }
                .setNegativeButton("取消") { _, _ -> pendingInstall = null }
                .setOnCancelListener { pendingInstall = null }
                .show()
            return
        }
        pendingInstall = null
        try {
            Update.install(this, f)
        } catch (e: Exception) {
            Toast.makeText(this, "无法拉起安装器：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ---------------- 本地安装包 ----------------

    private fun pickLocal() {
        try {
            pickApk.launch(arrayOf("*/*"))
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handlePickedApk(uri: android.net.Uri) {
        lifecycleScope.launch {
            val f = withContext(Dispatchers.IO) {
                try {
                    val tmp = File(cacheDir, "picked.apk")
                    contentResolver.openInputStream(uri)?.use { input ->
                        tmp.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
                    }
                    tmp
                } catch (e: Exception) {
                    null
                }
            }
            if (f == null || !f.isFile || f.length() < 1024) {
                Toast.makeText(this@UpdateActivity, "读取文件失败", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val apk = withContext(Dispatchers.IO) { Update.readApk(this@UpdateActivity, f) }
            if (apk == null) {
                AlertDialog.Builder(this@UpdateActivity)
                    .setTitle("不是影梦的安装包")
                    .setMessage("选中的文件包名不匹配，请确认下载的是影梦 App。")
                    .setPositiveButton("好的", null)
                    .show()
                return@launch
            }
            if (apk.code <= Update.currentCode) {
                AlertDialog.Builder(this@UpdateActivity)
                    .setTitle("无需升级")
                    .setMessage("这个安装包是 v${apk.name}（${apk.code}），不比当前版本 v${Update.currentName}（${Update.currentCode}）新。")
                    .setPositiveButton("好的", null)
                    .show()
                return@launch
            }
            AlertDialog.Builder(this@UpdateActivity)
                .setTitle("安装 v${apk.name}")
                .setMessage("将覆盖安装当前版本，登录状态和收藏都会保留。")
                .setPositiveButton("安装") { _, _ -> doInstall(f) }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    // ---------------- 更新源 ----------------

    private fun showSourceDialog() {
        val ctx = this
        val pad = (resources.displayMetrics.density * 20).toInt()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (resources.displayMetrics.density * 6).toInt(), pad, 0)
        }
        val tip = TextView(ctx).apply {
            text = "推荐填蓝奏云分享（能在应用内直接下载安装）：\n" +
                "https://xxx.lanzout.com/b01i61boxg 1111\n" +
                "地址后面空一格写提取码即可。\n\n" +
                "也支持夸克分享（pan.quark.cn/s/…，只能检测、下载要跳转）\n" +
                "或版本清单地址（JSON / 纯文本）。\n" +
                "留空则用内置的蓝奏云分享。"
            textSize = 12f
            setTextColor(getColor(R.color.text_dim))
            setLineSpacing(0f, 1.25f)
        }
        val et = EditText(ctx).apply {
            setText(Update.source(ctx))
            hint = "https://xxx.lanzout.com/b01i61boxg 1111"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setTextSize(13f)
            setSingleLine(false)
        }
        val pasteRow = TextView(ctx).apply {
            text = "从剪贴板粘贴"
            textSize = 13f
            setTextColor(getColor(R.color.accent))
            setPadding(0, (resources.displayMetrics.density * 10).toInt(), 0, 0)
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val t = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                if (t.isNotBlank()) et.setText(t.trim())
            }
        }
        box.addView(tip)
        box.addView(et, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (resources.displayMetrics.density * 8).toInt() })
        box.addView(pasteRow)

        AlertDialog.Builder(ctx)
            .setTitle("更新源")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                Update.setSource(ctx, et.text.toString().trim())
                renderSource()
                doCheck()
            }
            .setNeutralButton("清空") { _, _ ->
                Update.setSource(ctx, "")
                renderSource()
                doCheck()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    companion object {
        fun intent(ctx: Context) = Intent(ctx, UpdateActivity::class.java)
    }
}
