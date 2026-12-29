package com.dreamspace.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 蓝奏云分享解析。
 *
 * 站点（2026 改版后）真实链路，逐跳实测可得 APK 字节流：
 *  1. GET  https://{host}/{shareId}          密码页，取 fid / uid / puid / t / k
 *  2. POST https://{host}/filemoreajax.php   文件列表（name_all / id / size / time）
 *  3. GET  https://{host}/{id}?webpage=…     文件页，取 link.href = /tp/…
 *  4. GET  https://{host}/tp/{id}?webtp=…    中转页，取 hyggid 与 vkjxld
 *  5. GET  {vkjxld}{hyggid}                  跳转页，取真实直链（含 .apk）
 *  6. GET  真实直链                           application/octet-stream
 *
 * 直链是临时地址（带日期与过期参数），所以每次下载都必须现场重解析。
 */
object Lanzou {

    /** 分享地址：host 是用户自己的二级域名（wwbih.lanzout.com 这种，会变） */
    data class Share(val host: String, val shareId: String, val pwd: String) {
        val page: String get() = "https://$host/$shareId"
        val isFolder: Boolean get() = shareId.startsWith("b", true)
    }

    data class Item(val id: String, val name: String, val size: Long, val time: String) {
        /** id 形如 iwp6S4gzwu0d?webpage=xxx，取前面真正的文件号 */
        val shortId: String get() = id.substringBefore('?')
    }

    class NeedPassword : Exception("这个分享需要密码")
    class ParseError(msg: String) : Exception(msg)

    // ---------------- 识别 ----------------

    private val HOST_RE = Regex("""(?i)(?:https?://)?([a-z0-9-]+\.lanzou[a-z]?)\.com/([bi][0-9a-zA-Z]{5,})""")
    private val PWD_RE = Regex("""(?i)[?&]pwd=([0-9a-zA-Z]+)""")
    private val TAIL_PWD_RE = Regex("""(?:密码|pwd|提取码)?\s*[:：]?\s*([0-9a-zA-Z]{4,8})\s*$""")

    /**
     * 支持这些写法：
     *  https://wwbih.lanzout.com/b01i61boxg          （无密码）
     *  https://wwbih.lanzout.com/b01i61boxg?pwd=1111
     *  https://wwbih.lanzout.com/b01i61boxg 1111     （空格后密码）
     *  https://wwbih.lanzout.com/b01i61boxg密码1111
     */
    fun parse(src: String): Share? {
        val s = src.trim()
        val m = HOST_RE.find(s) ?: return null
        val host = m.groupValues[1].lowercase() + ".com"
        val id = m.groupValues[2]
        var pwd = PWD_RE.find(s)?.groupValues?.get(1).orEmpty()
        if (pwd.isEmpty()) {
            val tail = s.substring(m.range.last + 1).trim()
            if (tail.isNotEmpty()) {
                pwd = TAIL_PWD_RE.find(tail)?.groupValues?.get(1).orEmpty()
            }
        }
        return Share(host, id, pwd)
    }

    fun isShare(src: String) = parse(src) != null

    /** 内存 Cookie：同一会话内保持 lan 的登录态/校验态 */
    private val cookies = ConcurrentHashMap<String, MutableList<Cookie>>()

    private val jar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, list: List<Cookie>) {
            val k = url.host
            val cur = cookies.getOrPut(k) { ArrayList() }
            list.forEach { c ->
                cur.removeAll { it.name == c.name }
                cur.add(c)
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookies[url.host]?.filter { it.matches(url) } ?: emptyList()
    }

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(jar)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun ua(mobile: Boolean) = if (mobile)
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    else
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private fun get(url: String, referer: String? = null): String {
        val b = Request.Builder().url(url).header("User-Agent", ua(true))
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            // 页面里的 t/k 是一次性的，不能被 CDN 缓存成旧值
            .header("Cache-Control", "no-cache")
            .header("Pragma", "no-cache")
        if (referer != null) b.header("Referer", referer)
        http.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw ParseError("HTTP ${r.code}")
            return r.body?.string().orEmpty()
        }
    }

    // ---------------- 步骤 1-2：目录列表 ----------------

    suspend fun list(share: Share): List<Item> = withContext(Dispatchers.IO) {
        var lastErr = "读取分享失败"
        // 蓝奏的 t/k 是一次性的，偶尔会回「请刷新重试」，这时候换一份新 token 再来一次就好
        for (attempt in 0..1) {
            val home = get(share.page, "https://${share.host}/")
            // 单文件分享（/i 开头）直接就是文件页，交给 resolve 处理
            if (!share.isFolder) {
                val name = Regex("""<title>([^<]*)</title>""").find(home)
                    ?.groupValues?.get(1)?.removeSuffix(" - 蓝奏云网盘").orEmpty()
                return@withContext listOf(Item(share.shareId, name, 0L, ""))
            }
            // 密码页：有 #pwd 输入框说明要密码
            if (home.contains("id=\"pwd\"") && share.pwd.isEmpty()) throw NeedPassword()

            val fid = Regex("""/filemoreajax\.php\?file=(\d+)""").find(home)?.groupValues?.get(1)
                ?: throw ParseError("页面结构变了，没找到文件列表接口")
            val uid = field(home, "'uid'\\s*:\\s*'([^']*)'")
            val puid = field(home, "'puid'\\s*:\\s*'([^']*)'")
            val (t, k) = tokenPair(home)

            val form = FormBody.Builder()
                .add("lx", "2").add("fid", fid).add("uid", uid).add("puid", puid)
                .add("pg", "1").add("rep", "0").add("t", t).add("k", k)
                .add("up", "1").add("ls", "1").add("pwd", share.pwd)
                .build()
            val req = Request.Builder()
                .url("https://${share.host}/filemoreajax.php?file=$fid")
                .header("User-Agent", ua(true))
                .header("Referer", share.page)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(form)
                .build()
            val text = http.newCall(req).execute().use { it.body?.string().orEmpty() }
            val o = try {
                JSONObject(text)
            } catch (e: Exception) {
                throw ParseError("文件列表返回异常")
            }
            if (o.optInt("zt", 0) != 1) {
                val info = o.optString("info", "")
                lastErr = when {
                    info.contains("密码") -> "提取码不对（$info）"
                    info.isBlank() -> "读取分享失败"
                    else -> info
                }
                // 「请刷新，重试」→ 重新取页面里的 token 再试一次
                if (attempt == 0 && (info.contains("刷新") || info.contains("重试"))) continue
                throw ParseError(lastErr)
            }
            val arr = o.optJSONArray("text") ?: return@withContext emptyList()
            val out = ArrayList<Item>(arr.length())
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val id = it.optString("id")
                val name = it.optString("name_all")
                if (id.isEmpty() || name.isEmpty()) continue
                out.add(Item(id, name, sizeOf(it.optString("size")), it.optString("time")))
            }
            return@withContext out
        }
        throw ParseError(lastErr)
    }

    private fun field(html: String, pattern: String): String =
        Regex(pattern).find(html)?.groupValues?.get(1).orEmpty()

    /**
     * 蓝奏云每次刷新都会把 t/k 的变量名换成随机名（如 ibd9ez/_hblgs，下次可能叫 ibfekr/_hdqmk），
     * 所以不能写死。先从 $.ajax 的请求体里读出「't': 变量名」，再取该变量的值；
     * 读不到就按特征兜底：t 是 10 位秒级时间戳，k 是 32 位十六进制。
     */
    private fun tokenPair(home: String): Pair<String, String> {
        val at = home.indexOf("$.ajax(")
        val block = if (at >= 0)
            home.substring(at, minOf(home.length, at + 1500)) else home

        fun varName(key: String): String =
            Regex("""'$key'\s*:\s*([A-Za-z_]\w*)""").find(block)?.groupValues?.get(1).orEmpty()

        fun varValue(name: String): String =
            if (name.isEmpty()) "" else
                field(home, "var\\s+${Regex.escape(name)}\\s*=\\s*'([^']*)'")

        var t = varValue(varName("t"))
        var k = varValue(varName("k"))

        if (t.isEmpty() || k.isEmpty()) {
            for (m in Regex("""var\s+\w+\s*=\s*'([^']*)'""").findAll(home)) {
                val v = m.groupValues[1]
                if (t.isEmpty() && v.matches(Regex("""\d{9,12}"""))) t = v
                else if (k.isEmpty() && v.matches(Regex("""[0-9a-fA-F]{32}"""))) k = v
                if (t.isNotEmpty() && k.isNotEmpty()) break
            }
        }
        return t to k
    }

    /** "8.8 M" / "1.2 G" / "536 K" → 字节 */
    fun sizeOf(s: String): Long {
        val txt = s.trim()
        if (txt.isEmpty()) return 0L
        val m = Regex("""([0-9]+(?:\.[0-9]+)?)\s*([kKmMgGtT]?)""").find(txt) ?: return 0L
        val n = m.groupValues[1].toDoubleOrNull() ?: return 0L
        return when (m.groupValues[2].uppercase()) {
            "K" -> (n * 1024).toLong()
            "M" -> (n * 1024 * 1024).toLong()
            "G" -> (n * 1024 * 1024 * 1024).toLong()
            "T" -> (n * 1024 * 1024 * 1024 * 1024).toLong()
            else -> n.toLong()
        }
    }

    // ---------------- 步骤 3-5：换临时直链 ----------------

    /**
     * 拿可下载的临时直链。
     * @param idWithParams 列表里给的 id（形如 iwp6S4gzwu0d?webpage=xxxx）
     */
    suspend fun direct(share: Share, idWithParams: String): String = withContext(Dispatchers.IO) {
        // 3. 文件页
        val filePage = get("https://${share.host}/$idWithParams", share.page)
        val tp = Regex("""link\.href\s*=\s*'([^']+)'""").find(filePage)?.groupValues?.get(1)
            ?: Regex("""href="(/tp/[^"]+)"""").find(filePage)?.groupValues?.get(1)
            ?: throw ParseError(passwordHint(filePage))

        // 4. 中转页
        val mid = get("https://${share.host}$tp", "https://${share.host}/$idWithParams")
        val hyggid = Regex("""var\s+hyggid\s*=\s*'([^']*)'""").find(mid)?.groupValues?.get(1)
            ?: throw ParseError("中转页结构变了")
        val host1 = Regex("""var\s+vkjxld\s*=\s*'([^']*)'""").find(mid)?.groupValues?.get(1)
            ?: "https://slssba.dmpdmp.com/file/"

        // 5. 跳转页。站点会按 CDN 存活情况切换两种拼法，都试一遍
        val candidates = listOf(
            host1.trimEnd('/') + "/" + hyggid,
            "https://developer2oss.lanzouc.com:661/file/" + hyggid,
            host1.trimEnd('/') + "/" + hyggid + "&lanosso2"
        )
        var lastErr = ""
        for (c in candidates) {
            try {
                val page = get(c, "https://${share.host}/")
                val real = Regex("""window\.location\.href\s*=\s*"([^"]+)"""")
                    .find(page)?.groupValues?.get(1)
                    ?: Regex("""href="(https?://[^"]+\.(?:apk|zip|rar|7z)[^"]*)"""")
                        .find(page)?.groupValues?.get(1)
                if (!real.isNullOrEmpty()) return@withContext real
                lastErr = "跳转页没有直链"
            } catch (e: Exception) {
                lastErr = e.message ?: e.javaClass.simpleName
            }
        }
        throw ParseError(lastErr.ifEmpty { "没能换到下载直链" })
    }

    private fun passwordHint(html: String): String = when {
        html.contains("id=\"pwd\"") -> "这个文件还需要密码"
        html.contains("文件无法识别") -> "文件无法识别，可能刚上传还在处理"
        html.contains("已删除") || html.contains("不存在") -> "文件已被删除或取消分享"
        else -> "文件页打不开，链接可能失效了"
    }

    /**
     * 解析出可下载直链：先用列表里记的 id，失败就重新拉一次列表（取最新那个 APK）。
     * 列表 id 里的 webpage 参数是一次性的，放久了会失效。
     */
    suspend fun resolve(share: Share, knownId: String = ""): String {
        if (knownId.isNotEmpty()) {
            try {
                return direct(share, knownId)
            } catch (e: Exception) {
                // 掉到下面重新取
            }
        }
        val items = list(share)
        val hit = items.filter { it.name.endsWith(".apk", true) }.firstOrNull()
            ?: throw ParseError("分享里没有安装包")
        return direct(share, hit.id)
    }
}
