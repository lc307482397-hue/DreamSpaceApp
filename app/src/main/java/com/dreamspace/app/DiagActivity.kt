package com.dreamspace.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 验证诊断：展示 PowLog 记录，支持一键复制、当场验证、强制测试兜底通道 */
class DiagActivity : BaseActivity() {

    private var running = false

    /** 服务端实测结论（点「立即验证」后更新） */
    private var liveLine = "服务端实测：点「立即验证」检查是否真的登录着"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_diag)
        findViewById<View>(R.id.diagRoot).setPadding(0, statusBarHeightPx(), 0, 0)
        render()
        findViewById<View>(R.id.diagBack).setOnClickListener { finish() }
        findViewById<View>(R.id.diagCopy).setOnClickListener { copyAll() }
        findViewById<View>(R.id.diagClear).setOnClickListener {
            PowLog.clear()
            render()
            Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.diagVerify).setOnClickListener { runVerify() }
        findViewById<View>(R.id.diagForce).setOnClickListener { confirmForceFallback() }
    }

    override fun onResume() {
        super.onResume()
        if (!running) render()
    }

    private fun dump(): String {
        val sb = StringBuilder(Net.sessionSummary())
        sb.append('\n').append(liveLine)
        val loss = Net.lastLoss()
        if (loss.isNotEmpty()) sb.append("\n最近掉线：").append(loss)
        sb.append('\n').append("─".repeat(24)).append("\n\n").append(PowLog.dump())
        // 崩溃现场：有就附在最后，复制时一并带走
        val crash = App.lastCrash(application)
        if (crash.isNotEmpty()) {
            sb.append("\n\n").append("─".repeat(24)).append("\n【最近一次崩溃】\n").append(crash)
        }
        return sb.toString()
    }

    private fun render() {
        findViewById<TextView>(R.id.diagText).text = dump()
    }

    private fun copyAll() {
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("验证诊断", dump()))
        Toast.makeText(this, "已复制，直接发给我即可", Toast.LENGTH_SHORT).show()
    }

    /**
     * 完整链路验证：按真实使用路径拉一次首页。
     * 会话有效时只花一次请求；首页是挑战页则自动走「原生阶梯 → 兜底」全套。
     */
    private fun runVerify() {
        if (running) return
        running = true
        val btn = findViewById<TextView>(R.id.diagVerify)
        btn.text = "验证中…"
        lifecycleScope.launch {
            val t0 = System.currentTimeMillis()
            val res = try {
                withContext(Dispatchers.IO) {
                    val html = Net.fetchHtml("/", notifyLogin = false)
                    val challenged = Net.isHtmlChallenge(html)
                    val nick = if (challenged) "" else
                        (Net.parseInline(html)["header"] as? org.json.JSONObject)
                            ?.optString("n", "").orEmpty()
                    Pair(challenged, nick)
                }
            } catch (e: Exception) {
                PowLog.add("手动验证异常: ${e.javaClass.simpleName}")
                Pair(true, "")
            }
            val ms = System.currentTimeMillis() - t0
            val challenged = res.first
            val nick = res.second
            running = false
            btn.text = "立即验证"
            liveLine = when {
                challenged -> "服务端实测：安全验证未通过（详见下方日志）"
                nick.isNotEmpty() -> "服务端实测：已登录（$nick）"
                else -> "服务端实测：未登录（服务端不认当前会话，需重新登录）"
            }
            render()
            Toast.makeText(
                this@DiagActivity,
                when {
                    challenged -> "验证未通过（${ms}ms），详情见下方日志"
                    nick.isNotEmpty() -> "验证通过，已登录：$nick（${ms}ms）"
                    else -> "验证通过，但服务端不认登录态（${ms}ms）"
                },
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** 清掉验证凭证后强制走兜底页，用来确认兜底通道本身是否可用 */
    private fun confirmForceFallback() {
        AlertDialog.Builder(this)
            .setTitle("强制测试兜底页")
            .setMessage(
                "会先清除当前的安全验证凭证，再让站点重新验证一次。\n\n" +
                    "只是测试：失败不影响登录，重启 App 会自动重新验证。"
            )
            .setPositiveButton("开始测试") { _, _ ->
                Net.clearVerifyCookie()
                PowLog.add("—— 手动强制兜底测试 ——")
                startActivity(SilentVerifyActivity.intent(this, Net.base, test = true))
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
