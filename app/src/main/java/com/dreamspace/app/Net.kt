package com.dreamspace.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.util.concurrent.TimeUnit

/**
 * 网络层（v3）
 * - Cookie 由本类自持（内存 + 本地持久化），不再依赖 WebView CookieManager，
 *   避免 WebView 尚未初始化时取不到 cookie 导致 PoW/登录会话丢失；
 *   同时双向同步给 WebView，网页模式仍共享登录态。
 * - PoW 安全验证原生求解：GET /res/pow → y=x^(2^t) mod N → POST，
 *   校验 success，失败自动重试；通过后 10 分钟内复用，避免每次请求重算 40 万次模幂。
 * - fetchHtml / fetchJson 遇挑战自动过验重试。
 */
object Net {

    const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Mobile Safari/537.36"

    /**
     * 安全验证「下发挑战 → 提交结果」的最短间隔阶梯。
     * 站点这条反爬规则调整过（1 秒 → 3 秒），写死任何数字都会在它下次调整时整体失效，
     * 所以按 1.2s → 2.5s → 4s → 6s 逐档试探：规则落在哪个区间，就在哪一档通过。
     */
    private val POW_WAIT_STEPS = longArrayOf(1_500L, 2_500L, 4_000L, 6_000L)

    /** 原生验证 10 分钟内复用结果，避免每页都重算模幂 */
    private const val POW_CACHE_MILLIS = 10 * 60_000L

    val MIRROR_NAMES = listOf("盗梦空间.com", "肖申克的救赎.com", "阿甘正传.com", "星际穿越.com")
    val MIRRORS = listOf(
        "www.xn--10vr61a3xc5x3b.com",
        "www.xn--74qz10cqsltibh40akss.com",
        "www.xn--dpqv20e8ug6r8a.com",
        "www.xn--kivn76b41nnhi.com"
    )

    fun cm(): CookieManager = CookieManager.getInstance()

    // ---------------- Cookie 存储 ----------------

    private var prefs: SharedPreferences? = null
    private val cookieMap = LinkedHashMap<String, Cookie>() // key = domain|name

    /** Application 启动时调用（主线程）：加载本地 cookie，并把 WebView 里的旧会话导入 */
    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        PowLog.init(ctx)
        if (prefs != null) return
        prefs = ctx.applicationContext.getSharedPreferences("net_cookies", Context.MODE_PRIVATE)
        loadCookies()
        dedupeCookies()
        importCookiesFromWebView()
    }

    /** 清掉历史遗留的重复 cookie（同一站点同名，hostOnly 与 .domain 两份），保留过期更晚的 */
    private fun dedupeCookies() {
        synchronized(cookieMap) {
            val keep = HashMap<String, String>() // site|name -> key
            val drop = ArrayList<String>()
            cookieMap.forEach { (k, c) ->
                val sig = c.domain.removePrefix(".") + "|" + c.name
                val prevKey = keep[sig]
                if (prevKey == null) {
                    keep[sig] = k
                } else {
                    val prev = cookieMap[prevKey]
                    if (prev != null && prev.expiresAt >= c.expiresAt) drop.add(k)
                    else { drop.add(prevKey); keep[sig] = k }
                }
            }
            drop.forEach { cookieMap.remove(it) }
        }
    }

    private fun loadCookies() {
        val p = prefs ?: return
        val raw = p.getString("cookies", "") ?: return
        synchronized(cookieMap) {
            raw.lineSequence().forEach { line ->
                if (line.isBlank()) return@forEach
                val f = line.split('\t')
                if (f.size < 6) return@forEach
                try {
                    val b = Cookie.Builder()
                        .name(f[1]).value(f[2]).path(f[3])
                        // 空值 = 会话 cookie，兜成「不过期」，别让一条脏数据把登录态整条丢掉
                        .expiresAt(f[4].toLongOrNull()?.takeIf { it > 0L } ?: Long.MAX_VALUE)
                    if (f[5] == "1") b.domain(f[0]) else b.hostOnlyDomain(f[0])
                    val c = b.build()
                    cookieMap["${c.domain}|${c.name}"] = c
                } catch (e: Exception) { }
            }
        }
    }

    private fun persist() {
        val p = prefs ?: return
        val sb = StringBuilder()
        synchronized(cookieMap) {
            cookieMap.values.forEach { c ->
                sb.append(c.domain).append('\t')
                    .append(c.name).append('\t')
                    .append(c.value).append('\t')
                    .append(c.path).append('\t')
                    .append(c.expiresAt).append('\t')
                    .append(if (c.hostOnly) "0" else "1").append('\n')
            }
        }
        p.edit().putString("cookies", sb.toString()).apply()
    }

    /** 把 WebView 里已有的登录态导入，保证升级后不用重新登录 */
    fun importCookiesFromWebView(override: Boolean = false) {
        try {
            val cm = cm()
            MIRRORS.forEach { host ->
                val raw = cm.getCookie("https://$host/") ?: return@forEach
                raw.split(";").forEach { part ->
                    val i = part.indexOf('=')
                    if (i <= 0) return@forEach
                    val name = part.substring(0, i).trim()
                    val value = part.substring(i + 1).trim()
                    if (name.isEmpty() || value.isEmpty()) return@forEach
                    val key = "$host|$name"
                    // 同一站点已有同名 cookie（hostOnly 或 .domain 两种形态算同一个）时不要再来一条，
                    // 否则请求会带两个同名 cookie，服务端取哪个全看顺序 —— 表现就是随机掉登录
                    val sameKeys = cookieMap.keys.filter { k ->
                        k.endsWith("|$name") && k.removeSuffix("|$name").removePrefix(".") == host
                    }
                    if (override) sameKeys.forEach { cookieMap.remove(it) }
                    if (override || sameKeys.isEmpty()) {
                        try {
                            cookieMap[key] = Cookie.Builder()
                                .name(name).value(value).hostOnlyDomain(host).path("/").build()
                        } catch (e: Exception) { }
                    }
                }
            }
            persist()
        } catch (e: Exception) { }
    }

    /** 把自持 cookie 写回 WebView（网页模式 / 播放器需要） */
    fun syncToWebView() {
        try {
            val cm = cm()
            synchronized(cookieMap) {
                cookieMap.values.forEach { c ->
                    try {
                        val host = c.domain.removePrefix(".")
                        cm.setCookie("https://$host/", c.toString())
                    } catch (e: Exception) { }
                }
            }
            cm.flush()
        } catch (e: Exception) { }
    }

    /**
     * 登录 cookie 摘要（诊断页用）：把「几天掉一次」变成能看见的东西。
     *
     * 站点对「记住登录」下发的过期时间是 9999-12-31 23:59:59 UTC（等于永不过期），
     * 换算到东八区会显示成 10000-01-01 07:59、还剩 2912117 天 —— 看着像 bug，其实是长期有效。
     * 所以这里不再打印原始天数，改成说人话。
     *
     * 另外登录一般只靠 uid + token 两个 cookie，数量少是正常的，
     * 能不能用要看「服务端实测」（见 [liveSession]），不能靠 cookie 数量猜。
     */
    fun sessionSummary(): String {
        val now = System.currentTimeMillis()
        class Row(val name: String, val exp: Long)
        val rows = ArrayList<Row>()
        synchronized(cookieMap) {
            cookieMap.values.forEach { c ->
                if (c.name == "browser_pow" || c.name == "browser_verified") return@forEach
                if (c.expiresAt <= now) return@forEach
                rows.add(Row(c.name, c.expiresAt))
            }
        }
        if (rows.isEmpty()) return "登录态：没有有效 cookie（未登录，或只剩验证凭证）"
        val auth = rows.filter { isAuthCookie(it.name) }
        val sb = StringBuilder("登录态：")
        if (auth.isEmpty()) {
            sb.append("${rows.size} 个 cookie（未识别到常见登录凭证名）")
        } else {
            sb.append("已登录（${auth.size} 个登录凭证")
            if (rows.size > auth.size) sb.append(" + ${rows.size - auth.size} 个辅助 cookie")
            sb.append("）")
        }
        (if (auth.isEmpty()) rows else auth).take(4).forEach {
            sb.append("\n  · ").append(it.name).append("：").append(expiryText(it.exp))
        }
        return sb.toString()
    }

    /**
     * 站点可能改 cookie 名，用关键词兜住常见命名。
     * Xiuno 是 *_uid / *_user_token，Discuz 是 *_auth / *_saltkey，都落在下面几条里。
     */
    private fun isAuthCookie(name: String): Boolean {
        val n = name.lowercase()
        if (n == "phpsessid" || n.startsWith("browser_")) return false
        return n.contains("uid") || n.contains("token") || n.contains("auth") || n.contains("saltkey")
    }

    private fun expiryText(exp: Long): String = when {
        exp >= Long.MAX_VALUE - 1000 -> "会话级（彻底关掉 App 后可能失效）"
        // 2100 年以后一律视为站点设的「永不过期」
        exp >= 4_102_444_800_000L -> "长期有效（站点设为不过期）"
        else -> java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
            .format(java.util.Date(exp)) + " 到期"
    }

    /**
     * 服务端实测：首页头部带昵称就说明这个会话服务端还认。
     * 返回昵称；空串 = 未登录 / 没验成（区分不了时不当成掉线，避免误报）。
     */
    suspend fun liveSession(): String = try {
        val html = fetchHtml("/", notifyLogin = false)
        if (isHtmlChallenge(html)) "" else
            (parseInline(html)["header"] as? JSONObject)?.optString("n", "").orEmpty()
    } catch (e: Exception) { "" }

    // ---------- 掉线现场记录 ----------

    private const val KEY_LAST_LOSS = "last_loss"

    /** 记录掉线瞬间：什么时候、走哪条线路、当时还剩哪些 cookie。下次掉线直接看这行。 */
    private fun recordLoss(reason: String) {
        try {
            val names = synchronized(cookieMap) {
                cookieMap.values.filter { it.expiresAt > System.currentTimeMillis() }
                    .joinToString("、") { it.name }
            }
            val ts = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                .format(java.util.Date())
            val line = "$ts ｜$reason ｜线路 ${base.removePrefix("https://")} ｜当时 cookie：${names.ifEmpty { "无" }}"
            prefs?.edit()?.putString(KEY_LAST_LOSS, line)?.apply()
        } catch (e: Exception) { }
    }

    fun lastLoss(): String = prefs?.getString(KEY_LAST_LOSS, "").orEmpty()

    /** 重新登录成功后清掉旧记录，别让过时信息误导排查 */
    private fun clearLoss() {
        try { prefs?.edit()?.remove(KEY_LAST_LOSS)?.apply() } catch (e: Exception) { }
    }

    /** 清掉安全验证凭证（仅「强制测试兜底」用），不影响登录态 */
    fun clearVerifyCookie() {
        synchronized(cookieMap) {
            cookieMap.keys.removeAll { k ->
                k.endsWith("|browser_verified") || k.endsWith("|browser_pow")
            }
        }
        persist()
        try {
            val cm = cm()
            MIRRORS.forEach { host ->
                cm.setCookie("https://$host/", "browser_verified=; Max-Age=0; path=/")
                cm.setCookie("https://$host/", "browser_pow=; Max-Age=0; path=/")
            }
            cm.flush()
        } catch (e: Exception) { }
        verifiedBase = null
        verifiedAt = 0L
    }

    private fun clearCookies() {
        synchronized(cookieMap) { cookieMap.clear() }
        persist()
        try {
            cm().removeAllCookies { }
            cm().flush()
        } catch (e: Exception) { }
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(object : CookieJar {
                override fun loadForRequest(url: HttpUrl): List<Cookie> {
                    val now = System.currentTimeMillis()
                    val out = ArrayList<Cookie>()
                    synchronized(cookieMap) {
                        cookieMap.values.forEach { c ->
                            if (c.expiresAt > now && c.matches(url)) out.add(c)
                        }
                    }
                    return out
                }

                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                    if (cookies.isEmpty()) return
                    synchronized(cookieMap) {
                        cookies.forEach { c ->
                            // 同站同名只保留一条：先清掉 hostOnly / .domain 的另一个变体
                            val dropKeys = cookieMap.keys.filter { k ->
                                val old = cookieMap[k] ?: return@filter false
                                old.name == c.name &&
                                    old.domain.removePrefix(".") == c.domain.removePrefix(".") &&
                                    k != "${c.domain}|${c.name}"
                            }
                            dropKeys.forEach { cookieMap.remove(it) }
                            cookieMap["${c.domain}|${c.name}"] = c
                        }
                    }
                    persist()
                    try {
                        val cm = cm()
                        cookies.forEach { c ->
                            try { cm.setCookie(url.toString(), c.toString()) } catch (e: Exception) { }
                        }
                        cm.flush()
                    } catch (e: Exception) { }
                }
            })
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private suspend fun rawGet(url: String, referer: String?, xhr: Boolean): String =
        withContext(Dispatchers.IO) {
            val b = Request.Builder().url(url).header("User-Agent", UA)
            if (referer != null) b.header("Referer", referer)
            if (xhr) b.header("X-Requested-With", "XMLHttpRequest")
            client.newCall(b.build()).execute().use { r: Response ->
                r.body?.string() ?: ""
            }
        }

    fun isHtmlChallenge(html: String) =
        html.contains("pow-scope") || html.contains("浏览器安全验证")

    fun isNologinHtml(html: String) =
        html.contains("js/nologin-") || html.contains("登录后访问受限") || html.contains("未登录，访问受限")

    // ---------- 会话失效回调（UI 层弹回登录页用） ----------
    var onSessionExpired: (() -> Unit)? = null
    private var expiredNotified = false

    fun resetExpiredFlag() { expiredNotified = false }

    private fun notifyExpired() {
        if (expiredNotified) return
        expiredNotified = true
        recordLoss("服务端返回未登录页")
        val cb = onSessionExpired ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post { cb() }
    }

    private fun isRefreshJson(obj: JSONObject) =
        obj.optInt("refresh", 0) == 1 && obj.optInt("code", 0) != 200

    // ---------------- PoW 安全验证 ----------------

    @Volatile private var verifiedBase: String? = null
    @Volatile private var verifiedAt = 0L

    /** 单次过验结果：成功 / 服务端拒绝（值得换更长等待再试）/ 网络或协议异常（重试无意义） */
    private enum class PowResult { OK, REJECTED, ERROR }

    /**
     * 过安全验证。
     * 先用原生 BigInteger 算，按 [POW_WAIT_STEPS] 逐档加长「挑战→提交」间隔；
     * 四档全失败则转 WebView 让站点自己的 JS 跑一遍（见 [webFallbackVerify]）。
     */
    suspend fun solvePow(base: String, referer: String = "$base/", force: Boolean = false): Boolean {
        if (!force && verifiedBase == base && System.currentTimeMillis() - verifiedAt < POW_CACHE_MILLIS) {
            return true
        }
        val host = base.removePrefix("https://").removePrefix("http://").trimEnd('/')
        PowLog.add("==== 验证 $host ====")
        var rejected = false
        for (i in POW_WAIT_STEPS.indices) {
            when (doPow(base, referer, POW_WAIT_STEPS[i], i + 1)) {
                PowResult.OK -> {
                    verifiedBase = base
                    verifiedAt = System.currentTimeMillis()
                    syncToWebView()
                    return true
                }
                PowResult.ERROR -> {
                    // 网络断了、或挑战连格式都读不出来：加等待没意义，兜底也打不开网页，
                    // 直接失败让上层提示重试，别让用户干等 6 秒 + 45 秒
                    PowLog.add("第 ${i + 1} 档异常，判定为网络问题")
                    verifiedBase = null
                    return false
                }
                PowResult.REJECTED -> rejected = true // 服务端明确拒绝 → 换更长间隔再试
            }
        }
        if (!rejected) return false
        // 原生全档失败：站点多半改了协议（换算法 / 加参数 / 上前端挑战）。
        // 站点改协议必然同步改自家前端 JS，所以让 WebView 跑一遍是最可靠的适配方式，
        // 效果等同于「自带热更新」，不必等 App 发新版。
        PowLog.add("原生验证未通过，转 WebView 兜底")
        val ok = webFallbackVerify(base)
        verifiedBase = if (ok) base else null
        verifiedAt = if (ok) System.currentTimeMillis() else 0L
        PowLog.add(if (ok) "兜底通过，已接管会话" else "兜底未通过")
        return ok
    }

    private suspend fun doPow(base: String, referer: String, minSpent: Long, step: Int): PowResult =
        withContext(Dispatchers.IO) {
            val startedAt = System.currentTimeMillis()
            val chBody = try {
                rawGet("$base/res/pow", referer, true)
            } catch (e: Exception) {
                PowLog.add("[$step] 取挑战失败 ${e.javaClass.simpleName}: ${e.message.orEmpty().take(50)}")
                return@withContext PowResult.ERROR
            }
            val ch = try {
                JSONObject(chBody.trimStart())
            } catch (e: Exception) {
                PowLog.add("[$step] 挑战非 JSON: ${chBody.take(70).replace('\n', ' ')}")
                return@withContext PowResult.ERROR
            }
            try {
                val n = BigInteger(ch.getString("N"), 16)
                val x = BigInteger(ch.getString("x"), 16)
                val t = ch.getInt("t")
                // challenge_id 与 browser_pow cookie 一致，提交时带上更稳妥
                val cid = ch.optString("challenge_id", "")
                val y = x.modPow(BigInteger.ONE.shiftLeft(t), n)
                val calcMs = System.currentTimeMillis() - startedAt
                // 站点要求「挑战下发 → 提交结果」有最小间隔（网页端 JS 也会补等），
                // 原生算得比浏览器快，必须补足，否则会被判机器提交
                val spent = System.currentTimeMillis() - startedAt
                if (spent < minSpent) delay(minSpent - spent)
                val gap = System.currentTimeMillis() - startedAt
                val fb = FormBody.Builder().add("y", y.toString(16))
                if (cid.isNotEmpty()) fb.add("id", cid)
                val req = Request.Builder().url("$base/res/pow")
                    .header("User-Agent", UA)
                    .header("Referer", referer)
                    .apply { if (cid.isNotEmpty()) header("X-Pow-Id", cid) }
                    .post(fb.build())
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val brief = body.trim().replace('\n', ' ').take(70)
                    if (!resp.isSuccessful) {
                        PowLog.add("[$step] t=$t 算=${calcMs}ms 间隔=${gap}ms HTTP ${resp.code} $brief")
                        return@use PowResult.ERROR
                    }
                    val success = try {
                        JSONObject(body.trimStart()).optBoolean("success", false)
                    } catch (e: Exception) {
                        false
                    }
                    PowLog.add(
                        "[$step] t=$t 算=${calcMs}ms 间隔=${gap}ms " +
                            if (success) "→ 通过" else "→ 拒绝 $brief"
                    )
                    if (success) PowResult.OK else PowResult.REJECTED
                }
            } catch (e: Exception) {
                PowLog.add("[$step] 提交异常 ${e.javaClass.simpleName}: ${e.message.orEmpty().take(50)}")
                PowResult.ERROR
            }
        }

    // ---------------- WebView 兜底（站点改协议时的自愈通道） ----------------

    @Volatile private var appCtx: Context? = null
    @Volatile private var fallbackDeferred: CompletableDeferred<Boolean>? = null

    /** 前台 Activity（用于确认能弹出兜底页；后台启动 Activity 会被系统拦截） */
    @Volatile private var foregroundRef: java.lang.ref.WeakReference<android.app.Activity>? = null

    internal fun attachForeground(a: android.app.Activity) {
        foregroundRef = java.lang.ref.WeakReference(a)
    }

    internal fun detachForeground(a: android.app.Activity) {
        if (foregroundRef?.get() === a) foregroundRef = null
    }

    /**
     * 起一个静默 WebView 打开站点首页，让站点自己的 JS 完成验证，再把 cookie 取回来。
     *
     * - 首页通常并发发起多个请求，这里保证只弹一个兜底页，其余请求等同一个结果；
     * - 没有前台页面时不启动（Android 10+ 会拦掉后台启动的 Activity，空等 50 秒没意义）。
     */
    suspend fun webFallbackVerify(base: String): Boolean {
        val ctx = appCtx ?: return false
        if (foregroundRef?.get() == null) {
            PowLog.add("当前无前台页面，跳过兜底")
            return false
        }
        var d: CompletableDeferred<Boolean>? = null
        var owner = false
        synchronized(this) {
            val cur = fallbackDeferred
            if (cur != null) {
                d = cur
            } else {
                val nd = CompletableDeferred<Boolean>()
                fallbackDeferred = nd
                d = nd
                owner = true
            }
        }
        val target = d ?: return false
        if (owner) {
            Handler(Looper.getMainLooper()).post {
                val act = foregroundRef?.get() ?: ctx
                try {
                    act.startActivity(SilentVerifyActivity.intent(ctx, base))
                } catch (e: Exception) {
                    PowLog.add("启动兜底页失败: ${e.javaClass.simpleName}")
                    target.complete(false)
                }
            }
        }
        val ok = withTimeoutOrNull(50_000L) { target.await() } ?: false
        if (owner) synchronized(this) { if (fallbackDeferred === target) fallbackDeferred = null }
        return ok
    }

    /** 兜底页结束时回调（主线程） */
    internal fun completeWebFallback(ok: Boolean) {
        fallbackDeferred?.complete(ok)
    }

    /** 抓 HTML 页面：被 PoW 拦截时自动过验重试；检测到未登录页时通知 UI 层 */
    suspend fun fetchHtml(path: String, referer: String? = null, notifyLogin: Boolean = true): String {
        val url = if (path.startsWith("http")) path else "$base$path"
        val ref = referer ?: "$base/"
        for (attempt in 0 until 3) {
            val html = rawGet(url, ref, false)
            if (isHtmlChallenge(html)) {
                solvePow(base, ref, force = true)
                continue
            }
            if (notifyLogin && isNologinHtml(html)) notifyExpired()
            return html
        }
        val last = rawGet(url, ref, false)
        if (notifyLogin && isNologinHtml(last)) notifyExpired()
        return last
    }

    /** 请求 JSON 数据：refresh==1（无感刷新挑战）时自动过验重试 */
    suspend fun fetchJson(path: String, referer: String? = null): JSONObject {
        val url = if (path.startsWith("http")) path else "$base$path"
        val ref = referer ?: "$base/"
        repeat(4) { attempt ->
            val body = rawGet(url, ref, true)
            val trimmed = body.trimStart()
            // 未登录：不必反复过验证，直接返回空让上层用免登录兜底
            if (isNologinHtml(body)) return JSONObject()
            val obj = if (trimmed.startsWith("{")) {
                try { JSONObject(trimmed) } catch (e: Exception) { null }
            } else null
            if (obj != null && !isRefreshJson(obj)) return obj
            solvePow(base, ref, force = true)
            if (attempt < 3) delay(120L + attempt * 80L)
        }
        val last = rawGet(url, ref, true).trimStart()
        return if (last.startsWith("{")) {
            try { JSONObject(last) } catch (e: Exception) { JSONObject() }
        } else JSONObject()
    }

    // ---------- 会话与登录 ----------

    const val STATE_OK = "ok"
    const val STATE_NOLOGIN = "nologin"
    const val STATE_FAIL = "fail"

    suspend fun checkSession(base: String): String {
        return try {
            val html = fetchHtml("/")
            if (isHtmlChallenge(html)) return STATE_FAIL
            if (isNologinHtml(html)) STATE_NOLOGIN else STATE_OK
        } catch (e: Exception) { STATE_FAIL }
    }

    sealed class LoginResult {
        object Success : LoginResult()
        data class Failed(val msg: String) : LoginResult()
        object NeedWebLogin : LoginResult()
    }

    private suspend fun postLogin(
        base: String, username: String, password: String, remember: Boolean
    ): JSONObject? = withContext(Dispatchers.IO) {
        try {
            val form = FormBody.Builder()
                .add("username", username)
                .add("password", password)
                // 站点前端提交的是秒数而不是布尔：勾选「记住登录」时 obj.cookietime=10506240
                //（10506240 秒 ≈ 121.6 天 ≈ 4 个月），不勾选传空串。
                // 早期版本传 "true"/"false" 会被 intval() 解析成 0，等于没记住，
                // 服务端只给短期会话 cookie —— 这就是 App 几天掉一次登录、网页却能撑几个月的原因。
                .add("cookietime", if (remember) "10506240" else "")
                .add("code", "")
                .add("siteid", "1")
                .add("dosubmit", "1")
                .build()
            val req = Request.Builder().url("$base/user/login")
                .header("User-Agent", UA)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", "$base/user/login")
                .header("Origin", base)
                .post(form)
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                if (!body.trimStart().startsWith("{")) null
                else try { JSONObject(body.trimStart()) } catch (e: Exception) { null }
            }
        } catch (e: Exception) { null }
    }

    suspend fun login(base: String, username: String, password: String, remember: Boolean): LoginResult =
        withContext(Dispatchers.IO) {
            try {
                // 预热登录页：拿到初始会话 cookie，并确保页面本身不被挑战拦截
                try { fetchHtml("/user/login") } catch (e: Exception) { }
                // 已在有效期内会直接复用，不重复计算
                solvePow(base, "$base/user/login")

                var json = postLogin(base, username, password, remember)
                // 419 / refresh=1：安全验证过期或被拦截，强制重新过验再试
                if (json != null && (json.optInt("code", 0) == 419 || json.optInt("refresh", 0) == 1)) {
                    solvePow(base, "$base/user/login", force = true)
                    json = postLogin(base, username, password, remember)
                }
                if (json == null) {
                    // 返回了挑战页而不是 JSON，同样强制过验再试一次
                    solvePow(base, "$base/user/login", force = true)
                    json = postLogin(base, username, password, remember)
                }
                when {
                    json == null -> LoginResult.NeedWebLogin
                    json.optInt("code", 0) == 200 -> {
                        clearLoss()
                        syncToWebView()
                        LoginResult.Success
                    }
                    json.optInt("captcha", 0) != 0 -> LoginResult.NeedWebLogin
                    json.optInt("code", 0) == 419 -> LoginResult.Failed("安全验证超时，请再点一次登录")
                    else -> LoginResult.Failed(json.optString("msg", "登录失败，请检查账号密码"))
                }
            } catch (e: Exception) {
                LoginResult.Failed("网络错误：${e.message}")
            }
        }

    suspend fun logout() {
        try { fetchHtml("/user/logout") } catch (e: Exception) { }
        clearCookies()
        verifiedBase = null
        verifiedAt = 0L
        resetExpiredFlag()
    }

    // ---------- 内嵌数据解析 ----------

    /** 提取页面内嵌 _obj.key=value（支持对象/数组/标量） */
    fun parseInline(html: String): Map<String, Any> {
        val out = HashMap<String, Any>()
        var idx = html.indexOf("_obj.")
        var guard = 0
        while (idx >= 0 && guard < 50) {
            guard++
            val eq = html.indexOf('=', idx)
            if (eq < 0) break
            val key = html.substring(idx + 5, eq).trim()
                .takeWhile { it.isLetterOrDigit() || it == '_' }
            if (key.isEmpty()) { idx = html.indexOf("_obj.", eq); continue }
            var p = eq + 1
            while (p < html.length && (html[p] == ' ' || html[p] == '\t')) p++
            if (p >= html.length) break
            val c = html[p]
            val value: Any = if (c == '{' || c == '[') {
                val block = readBalanced(html, p)
                if (block == null) {
                    idx = html.indexOf("_obj.", p)
                    if (idx <= p) break
                    continue
                }
                lenientJson(block) ?: run {
                    idx = html.indexOf("_obj.", p + block.length)
                    if (idx <= p) break
                    continue
                }
            } else {
                val end0 = html.indexOf(';', p)
                val end = if (end0 < 0) html.length else end0
                val raw = html.substring(p, end).trim().trimEnd(',')
                val trimmed = raw.trim('"', '\'')
                trimmed.toLongOrNull() ?: trimmed.toDoubleOrNull() ?: trimmed
            }
            out[key] = value
            val next = html.indexOf("_obj.", p)
            if (next <= idx) break
            idx = next
        }
        return out
    }

    /** 从 start 起读取配对的花括号/方括号块（含字符串转义处理） */
    private fun readBalanced(s: String, start: Int): String? {
        val open = s[start]
        val close = if (open == '{') '}' else if (open == '[') ']' else return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until s.length) {
            val c = s[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true
                    open -> depth++
                    close -> {
                        depth--
                        if (depth == 0) return s.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    /** 严格 JSON 失败时做 JS→JSON 宽松转换（站点 footer={t:''} 等 JS 字面量） */
    private fun lenientJson(block: String): Any? {
        return try {
            if (block.trimStart().startsWith("{")) JSONObject(block) else JSONArray(block)
        } catch (e: Exception) {
            var s = block.replace(
                Regex("([\\{\\[,\\[])(\\s*)([A-Za-z_][A-Za-z0-9_]*)(\\s*):"),
                "$1$2\"$3\"$4:"
            )
            s = s.replace(Regex("'((?:[^'\\\\]|\\\\.)*)'"), "\"$1\"")
            try {
                if (s.trimStart().startsWith("{")) JSONObject(s) else JSONArray(s)
            } catch (e2: Exception) { null }
        }
    }

    @Volatile
    var base: String = "https://" + MIRRORS[0]

    fun setMirror(idx: Int): String {
        base = "https://" + MIRRORS[idx]
        return base
    }
}
