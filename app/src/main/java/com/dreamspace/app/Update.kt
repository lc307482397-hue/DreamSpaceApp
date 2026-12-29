package com.dreamspace.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 版本更新（v5.20）
 *
 * 检查顺序：
 *   1. 用户自定义清单地址（我的 → 检查更新 → 更新源）
 *   2. 站点约定路径 /app/version.json、/app/update.json、/res/version.json
 * 三个都不存在时只返回「暂无更新源」，静默不打扰。
 *
 * 清单支持三种写法（哪种方便用哪种）：
 *   A. JSON  { "versionCode": 43, "versionName": "5.20", "url": "https://…/app.apk",
 *              "size": 8123456, "force": false, "changelog": "1. xxx\n2. yyy" }
 *   B. 键值  versionCode=43 / versionName=5.20 / url=… / changelog=第一行|第二行
 *   C. 单行  43|5.20|https://…/app.apk|更新说明
 *
 * url 可以是绝对地址，也可以是 /xxx.apk 这种相对站点路径（自动补当前线路域名）。
 */
object Update {

    private const val PREFS = "app_update"
    private const val K_SOURCE = "source"
    private const val K_LAST = "last_check"
    private const val K_SKIP = "skip_code"

    /** 站点约定路径：站点哪天放了清单，无需改 App 就自动生效 */
    private val SITE_PATHS = listOf("/app/version.json", "/app/update.json", "/res/version.json")

    /** 默认更新源：用户的蓝奏云分享（可直链下载，无需跳转）。解析失败时静默走站点路径 */
    const val DEFAULT_LANZOU = "https://wwbih.lanzout.com/b01i61boxg 1111"

    /** 备选：夸克分享只做检测（下载需登录），蓝奏失效时兜底 */
    private const val DEFAULT_QUARK = "https://pan.quark.cn/s/8f679f38fc36"

    /** 夸克网盘分享源（读取目录用 PC 接口，匿名可读；下载需登录，故只做检测） */
    private const val QUARK_API = "https://drive-pc.quark.cn/1/clouddrive/share/sharepage"
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    val currentCode: Int get() = BuildConfig.VERSION_CODE
    val currentName: String get() = BuildConfig.VERSION_NAME

    data class Info(
        val code: Int,
        val name: String,
        val url: String,
        val size: Long,
        val changelog: String,
        val force: Boolean,
        /** 蓝奏云专用：分享里的文件 id（带一次性 webpage 参数），下载时优先用它 */
        val fileId: String = ""
    )

    data class QFile(val name: String, val size: Long, val updatedAt: Long)

    enum class State { NEW, LATEST, NO_SOURCE, HINT, ERROR }

    data class CheckResult(val state: State, val info: Info? = null, val message: String = "")

    private fun p(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------- 更新源 ----------------

    fun source(ctx: Context): String = p(ctx).getString(K_SOURCE, "").orEmpty()

    fun setSource(ctx: Context, url: String) {
        p(ctx).edit().putString(K_SOURCE, url.trim()).apply()
    }

    fun lastCheckAt(ctx: Context): Long = p(ctx).getLong(K_LAST, 0L)

    fun skipCode(ctx: Context): Int = p(ctx).getInt(K_SKIP, 0)

    fun skip(ctx: Context, code: Int) {
        p(ctx).edit().putInt(K_SKIP, code).apply()
    }

    private fun candidateUrls(ctx: Context): List<String> {
        val custom = source(ctx)
        if (custom.isNotEmpty()) return listOf(custom)
        val base = Net.base.trimEnd('/')
        return SITE_PATHS.map { base + it }
    }

    // ---------------- 检查 ----------------

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val dlHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    suspend fun check(ctx: Context): CheckResult = withContext(Dispatchers.IO) {
        val customUrl = source(ctx)
        // 1. 用户自定义的蓝奏云分享：能直接换直链下载，优先
        if (customUrl.isNotEmpty() && Lanzou.isShare(customUrl)) {
            return@withContext checkLanzou(ctx, customUrl)
        }
        // 2. 用户自定义的夸克分享
        if (customUrl.isNotEmpty() && quarkShare(customUrl) != null) {
            return@withContext checkQuark(ctx, customUrl)
        }
        // 3. 没配源：默认蓝奏 → 夸克兜底 → 站点路径，任一失败都静默往下走
        if (customUrl.isEmpty()) {
            val l = checkLanzou(ctx, DEFAULT_LANZOU)
            if (l.state != State.ERROR) return@withContext l
            val q = checkQuark(ctx, DEFAULT_QUARK)
            if (q.state != State.ERROR) return@withContext q
        }
        val urls = candidateUrls(ctx)
        val custom = customUrl.isNotEmpty()
        var lastErr = ""
        for (u in urls) {
            try {
                val req = Request.Builder()
                    .url(u)
                    .header("User-Agent", Net.UA)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Cache-Control", "no-cache")
                    .build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) {
                        lastErr = "HTTP ${r.code}"
                        return@use
                    }
                    val body = r.body?.string().orEmpty()
                    val info = parse(body, ctx)
                    if (info == null) {
                        lastErr = "清单内容无法识别"
                        return@use
                    }
                    p(ctx).edit().putLong(K_LAST, System.currentTimeMillis()).apply()
                    return@withContext if (isNewer(info)) CheckResult(State.NEW, info)
                    else CheckResult(State.LATEST, info)
                }
            } catch (e: Exception) {
                lastErr = e.javaClass.simpleName + (e.message?.let { m -> ": $m" } ?: "")
            }
        }
        p(ctx).edit().putLong(K_LAST, System.currentTimeMillis()).apply()
        if (custom) CheckResult(State.ERROR, message = lastErr.ifEmpty { "请求失败" })
        else CheckResult(State.NO_SOURCE, message = lastErr)
    }

    // ---------------- 蓝奏云分享源（可直链下载） ----------------

    /**
     * 蓝奏云：目录能直接读，直链也能现场换出来，所以支持「应用内下载 + 拉起安装」。
     * 直链是临时的，这里只做检测，真正下载时再解析一次。
     */
    private suspend fun checkLanzou(ctx: Context, src: String): CheckResult {
        val share = Lanzou.parse(src)
            ?: return CheckResult(State.ERROR, message = "蓝奏云链接格式不对，应形如 https://xxx.lanzout.com/b01i61boxg")
        val items = try {
            Lanzou.list(share)
        } catch (e: Lanzou.NeedPassword) {
            return CheckResult(
                State.HINT,
                message = "这个分享需要提取码。\n在更新源地址后面加上密码即可，例如：\n" +
                    "${share.page} 1234"
            )
        } catch (e: Exception) {
            return CheckResult(State.ERROR, message = e.message ?: "读取蓝奏云分享失败")
        }

        val apks = items.filter { it.name.endsWith(".apk", true) }
        if (apks.isEmpty()) {
            return CheckResult(State.HINT, message = "分享里没找到 APK 文件，把安装包放进去再试。")
        }
        // 文件名带版本号的，取版本最高的那个；都没版本号就取第一个（蓝奏按上传时间倒序）
        val latest = apks.map { it to versionFromName(it.name) }
            .filter { it.second.first.isNotEmpty() || it.second.second > 0 }
            .maxWithOrNull(
                compareBy<Pair<Lanzou.Item, Pair<String, Int>>> { it.second.second }
                    .thenComparator { x, y -> compareName(x.second.first, y.second.first) }
            )?.first ?: apks.first()

        val link = share.page + (if (share.pwd.isNotEmpty()) "?pwd=${share.pwd}" else "")
        val (ver, code) = versionFromName(latest.name)
        if (ver.isEmpty() && code <= 0) {
            val sig = "${latest.name}|${latest.size}"
            val last = p(ctx).getString("lz_sig", "").orEmpty()
            p(ctx).edit().putString("lz_sig", sig).apply()
            if (last.isNotEmpty() && last != sig) {
                return CheckResult(
                    State.NEW,
                    Info(
                        0, "新文件", link, latest.size,
                        "分享里的安装包换过了（${latest.name}，${humanSize(latest.size)}），" +
                            "下载后直接覆盖安装即可。",
                        false, latest.id
                    )
                )
            }
            return CheckResult(
                State.HINT,
                message = "分享里是「${latest.name}」，文件名没带版本号，暂时按文件指纹记录。\n" +
                    "建议改名成「影梦_v${currentName}.apk」这种格式，就能直接比出版本高低。"
            )
        }

        val info = Info(
            code = code,
            name = ver.ifEmpty { code.toString() },
            url = link,
            size = latest.size,
            changelog = "",
            force = false,
            fileId = latest.id
        )
        p(ctx).edit().putLong(K_LAST, System.currentTimeMillis()).apply()
        return if (isNewer(info)) CheckResult(State.NEW, info) else CheckResult(State.LATEST, info)
    }

    // ---------------- 夸克网盘分享源 ----------------

    /** 识别 pan.quark.cn/s/xxxx[?pwd=abcd]，返回 pwd_id 与提取码 */
    fun quarkShare(src: String): Pair<String, String>? {
        val m = Regex("""pan\.quark\.cn/s/([0-9a-zA-Z]+)""").find(src) ?: return null
        val pwd = Regex("""[?&]pwd=([0-9a-zA-Z]+)""").find(src)?.groupValues?.get(1).orEmpty()
        return m.groupValues[1] to pwd
    }

    fun isShareLink(url: String) = quarkShare(url) != null

    /**
     * 夸克分享只做「检测」：
     * 目录列表匿名可读，能拿到文件名/大小/修改时间；但下载必须登录，
     * 所以有新版时给的是分享页链接，由夸克 App 完成下载，回来再本地安装。
     */
    private fun checkQuark(ctx: Context, src: String): CheckResult {
        val (pwdId, passcode) = quarkShare(src)
            ?: return CheckResult(State.ERROR, message = "分享链接格式不正确")
        val st = try {
            quarkToken(pwdId, passcode)
        } catch (e: Exception) {
            null
        } ?: return CheckResult(State.ERROR, message = "分享已失效，或这个链接需要提取码")

        val files = ArrayList<QFile>()
        try {
            quarkWalk(pwdId, st, "0", 0, files)
        } catch (e: Exception) {
            return CheckResult(State.ERROR, message = "读取分享目录失败：${e.message ?: e.javaClass.simpleName}")
        }
        val apks = files.filter { it.name.endsWith(".apk", true) }
        if (apks.isEmpty()) {
            return CheckResult(State.HINT, message = "分享里没找到 APK 文件，把安装包放进去再试。")
        }
        val latest = apks.maxByOrNull { it.updatedAt } ?: apks[0]
        val link = "https://pan.quark.cn/s/$pwdId" +
            (if (passcode.isNotEmpty()) "?pwd=$passcode" else "")
        val (ver, code) = versionFromName(latest.name)
        if (ver.isEmpty() && code <= 0) {
            // 文件名没版本号：用「文件名+大小+修改时间」当指纹，变了就说明换过包
            val sig = "${latest.name}|${latest.size}|${latest.updatedAt}"
            val last = p(ctx).getString("quark_sig", "").orEmpty()
            p(ctx).edit().putString("quark_sig", sig).apply()
            if (last.isNotEmpty() && last != sig) {
                val info = Info(
                    0, "新文件", link, latest.size,
                    "分享里的安装包换过了（${latest.name}，${humanSize(latest.size)}）。\n" +
                        "下载后回到这里点「从本地安装包升级」即可。", false
                )
                return CheckResult(State.NEW, info)
            }
            return CheckResult(
                State.HINT,
                message = "分享里是「${latest.name}」，文件名没带版本号，暂时按文件指纹记录。\n" +
                    "建议改名成「影梦_v5.22.apk」这种格式，就能直接比出版本高低。"
            )
        }
        val info = Info(code, ver.ifEmpty { code.toString() }, link, latest.size, "", false)
        return if (isNewer(info)) CheckResult(State.NEW, info) else CheckResult(State.LATEST, info)
    }

    /** 文件名里的版本号：影梦_v5.21.apk / DreamSpace_v5.21_code44.apk */
    private fun versionFromName(fileName: String): Pair<String, Int> {
        val n = fileName.substringBeforeLast('.', fileName)
        val code = Regex("(?i)code[_\\- ]?(\\d{1,4})")
            .find(n)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val ver = Regex("(?i)(?:^|[^0-9.])v?(\\d{1,3}\\.\\d{1,3}(?:\\.\\d{1,3})?)")
            .find(n)?.groupValues?.get(1).orEmpty()
        return ver to code
    }

    private fun quarkToken(pwdId: String, passcode: String): String? {
        val body = JSONObject().apply {
            put("pwd_id", pwdId)
            put("passcode", passcode)
            put("support_visit_limit_private_share", true)
        }.toString()
        val req = Request.Builder()
            .url("$QUARK_API/token?pr=ucpro&fr=pc&uc_param_str=")
            .header("User-Agent", DESKTOP_UA)
            .header("Referer", "https://pan.quark.cn/")
            .header("Origin", "https://pan.quark.cn")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val text = http.newCall(req).execute().use { it.body?.string().orEmpty() }
        val o = try {
            JSONObject(text)
        } catch (e: Exception) {
            return null
        }
        if (o.optInt("status") != 200) return null
        return o.optJSONObject("data")?.optString("stoken")?.takeIf { it.isNotEmpty() }
    }

    private fun quarkWalk(
        pwdId: String, st: String, pdir: String, depth: Int, out: MutableList<QFile>
    ) {
        if (depth > 2 || out.size > 200) return
        val url = "$QUARK_API/detail".toHttpUrl().newBuilder()
            .addQueryParameter("pr", "ucpro")
            .addQueryParameter("fr", "pc")
            .addQueryParameter("uc_param_str", "")
            .addQueryParameter("pwd_id", pwdId)
            .addQueryParameter("stoken", st)
            .addQueryParameter("pdir_fid", pdir)
            .addQueryParameter("force", "0")
            .addQueryParameter("_page", "1")
            .addQueryParameter("_size", "100")
            .addQueryParameter("_fetch_share", "1")
            .addQueryParameter("_fetch_total", "1")
            .build()
        val req = Request.Builder().url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Referer", "https://pan.quark.cn/")
            .build()
        val text = try {
            http.newCall(req).execute().use { it.body?.string().orEmpty() }
        } catch (e: Exception) {
            return
        }
        val o = try {
            JSONObject(text)
        } catch (e: Exception) {
            return
        }
        val list = o.optJSONObject("data")?.optJSONArray("list") ?: return
        for (i in 0 until list.length()) {
            val it = list.optJSONObject(i) ?: continue
            val name = it.optString("file_name")
            if (it.optBoolean("dir", false)) {
                quarkWalk(pwdId, st, it.optString("fid"), depth + 1, out)
            } else if (name.isNotEmpty()) {
                out.add(QFile(name, it.optLong("size"), it.optLong("updated_at")))
            }
        }
    }

    fun isNewer(info: Info): Boolean {
        if (info.code > 0) return info.code > currentCode
        return compareName(info.name, currentName) > 0
    }

    private fun compareName(a: String, b: String): Int {
        val x = nums(a)
        val y = nums(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val v1 = x.getOrElse(i) { 0 }
            val v2 = y.getOrElse(i) { 0 }
            if (v1 != v2) return v1 - v2
        }
        return 0
    }

    private fun nums(s: String): List<Int> =
        s.trim().removePrefix("v").removePrefix("V")
            .split('.', '-', ' ')
            .mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }

    // ---------------- 清单解析 ----------------

    fun parse(text: String, ctx: Context? = null): Info? {
        val t = text.trim().removePrefix("\uFEFF").trim()
        if (t.isEmpty()) return null
        var info = if (t.startsWith("{")) parseJson(t) else parseText(t)
        // 普通网页 / 站内帖子：正文里写了 versionCode 也能认出来
        if (info == null) info = digFromHtml(t)
        if (info == null) return null
        // 相对下载地址补全成当前线路
        val fixed = if (info.url.startsWith("/") && ctx != null)
            Net.base.trimEnd('/') + info.url else info.url
        return info.copy(url = fixed)
    }

    /** 从网页正文里挖清单：优先找内嵌 JSON，再按 versionCode=xx 这种文本解析 */
    private fun digFromHtml(html: String): Info? {
        val jsonStart = html.indexOf("{\"versionCode")
            .let { if (it >= 0) it else html.indexOf("{\"version_code") }
        if (jsonStart >= 0) {
            val end = html.indexOf('}', jsonStart)
            if (end > jsonStart) {
                parseJson(html.substring(jsonStart, end + 1))?.let { return it }
            }
        }
        val plain = html
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("</(p|div|li|tr|h[1-6])>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&quot;", "\"").replace("&#34;", "\"")
            .replace("&amp;", "&").replace("&nbsp;", " ")
            .replace("&lt;", "<").replace("&gt;", ">")
        if (!Regex("(?i)versioncode|versionname").containsMatchIn(plain)) return null
        return parseText(plain)
    }

    private fun parseJson(t: String): Info? = try {
        val o = JSONObject(t)
        val code = o.optInt(
            "versionCode",
            o.optInt("version_code", o.optInt("code", o.optInt("build", 0)))
        )
        val name = o.optString(
            "versionName",
            o.optString("version_name", o.optString("name", o.optString("version", "")))
        ).trim()
        val url = o.optString("url", o.optString("apk", o.optString("download", ""))).trim()
        if (url.isEmpty() && code <= 0) null else Info(
            code = code,
            name = name.ifEmpty { code.toString() },
            url = url,
            size = o.optLong("size", 0L),
            changelog = o.optString("changelog", o.optString("log", o.optString("desc", ""))),
            force = o.optBoolean("force", o.optBoolean("mustUpdate", false))
        )
    } catch (e: Exception) {
        null
    }

    private val KV = Regex(
        "(?i)\\b(versioncode|versionname|code|version|url|apk|download|size|force)\\s*[=:]\\s*(\"[^\"]*\"|'[^']*'|\\S+)"
    )
    private val LOG_KV = Regex(
        "(?i)\\b(changelog|update_?log|desc|note)\\s*[=:]\\s*(\"[^\"]*\"|'[^']*'|.*)"
    )

    private fun parseText(t: String): Info? {
        val map = LinkedHashMap<String, String>()
        KV.findAll(t).forEach { m ->
            val k = m.groupValues[1].lowercase()
            if (!map.containsKey(k)) map[k] = m.groupValues[2].trim().trim('"', '\'')
        }
        LOG_KV.findAll(t).forEach { m ->
            val k = m.groupValues[1].lowercase().replace("_", "")
            val v = m.groupValues[2].trim().trim('"', '\'')
            if (!map.containsKey(k)) map[k] = v
        }
        if (map.isNotEmpty()) {
            val code = map["versioncode"]?.toIntOrNull() ?: map["code"]?.toIntOrNull() ?: 0
            val name = map["versionname"] ?: map["version"] ?: ""
            val url = map["url"] ?: map["apk"] ?: map["download"] ?: ""
            if (url.isEmpty() && code <= 0) return null
            return Info(
                code = code,
                name = name.ifEmpty { code.toString() },
                url = url,
                size = sizeBytes(map["size"]),
                changelog = (map["changelog"] ?: map["updatelog"] ?: map["desc"] ?: map["note"] ?: "")
                    .replace("|", "\n").take(1200),
                force = (map["force"] ?: "0").let { it == "1" || it.equals("true", true) }
            )
        }
        // 单行：43|5.20|https://…|说明
        val parts = t.split("|")
        if (parts.size >= 3) {
            val code = parts[0].trim().toIntOrNull() ?: 0
            val name = parts[1].trim()
            val url = parts[2].trim()
            if (url.startsWith("http") || url.startsWith("/")) {
                return Info(
                    code = code,
                    name = name.ifEmpty { code.toString() },
                    url = url,
                    size = 0L,
                    changelog = parts.drop(3).joinToString("\n").trim(),
                    force = false
                )
            }
        }
        return null
    }

    /** size 支持 8123456 / "8.5MB" / "8.5 MB" */
    private fun sizeBytes(s: String?): Long {
        if (s.isNullOrBlank()) return 0L
        s.trim().toLongOrNull()?.let { return it }
        val m = Regex("([0-9.]+)\\s*([kKmMgG]?)").find(s) ?: return 0L
        val num = m.groupValues[1].toDoubleOrNull() ?: return 0L
        return when (m.groupValues[2].lowercase()) {
            "k" -> (num * 1024).toLong()
            "m" -> (num * 1024 * 1024).toLong()
            "g" -> (num * 1024 * 1024 * 1024).toLong()
            else -> num.toLong()
        }
    }

    // ---------------- 下载与安装 ----------------

    fun apkDir(ctx: Context): File =
        (ctx.getExternalFilesDir("update") ?: File(ctx.filesDir, "update")).apply { mkdirs() }

    /** 已下载好、且版本对得上的安装包（重进页面时可直接装，不用再下） */
    fun cachedApk(ctx: Context, info: Info): File? {
        val f = File(apkDir(ctx), apkName(info))
        return if (f.isFile && f.length() > 1024) f else null
    }

    private fun apkName(info: Info): String =
        "dreamspace-${info.name.ifEmpty { info.code.toString() }}.apk"

    suspend fun download(
        ctx: Context,
        info: Info,
        onStage: (String) -> Unit = {},
        onProgress: (pct: Int, bytes: Long, total: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        if (info.url.isEmpty()) throw IllegalStateException("清单里没有下载地址")
        val dir = apkDir(ctx)
        // 清掉旧包，避免装到上一个版本
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, apkName(info))

        // 蓝奏云：现场换一次临时直链（地址有时效，不能提前存）
        var target = info.url
        val lz = Lanzou.parse(info.url)
        if (lz != null) {
            withContext(Dispatchers.Main) { onStage("正在解析蓝奏云直链…") }
            target = Lanzou.resolve(lz, info.fileId)
        }

        val req = Request.Builder()
            .url(target)
            .header("User-Agent", if (lz != null)
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            else Net.UA)
            .header("Referer", if (lz != null) lz.page else Net.base)
            .build()
        withContext(Dispatchers.Main) { onStage("正在下载…") }
        dlHttp.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("下载失败 HTTP ${r.code}")
            val body = r.body ?: throw IllegalStateException("下载响应为空")
            // 蓝奏直链返回 HTML 说明解析失败（不是真包）
            val ct = body.contentType()?.toString().orEmpty()
            if (ct.contains("text/html", true)) {
                throw IllegalStateException("蓝奏云返回了网页而不是安装包，分享可能已失效")
            }
            val total = body.contentLength().takeIf { it > 0 } ?: info.size
            var done = 0L
            var lastTick = 0L
            body.byteStream().use { input ->
                out.outputStream().use { os ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        os.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastTick > 120) {
                            lastTick = now
                            val pct = if (total > 0) (done * 100 / total).toInt() else -1
                            withContext(Dispatchers.Main) { onProgress(pct, done, total) }
                        }
                    }
                }
            }
            withContext(Dispatchers.Main) { onProgress(100, done, total) }
        }
        if (out.length() < 1024) {
            out.delete()
            throw IllegalStateException("下载内容异常，可能被拦截")
        }
        if (!isApk(out)) {
            out.delete()
            throw IllegalStateException("下载到的不是 APK，换源或换个网络再试")
        }
        // 读一次真实版本：防止分享里还是旧包（文件名改了但内容没换）
        val meta = readApk(ctx, out)
        if (meta == null) {
            out.delete()
            throw IllegalStateException("下载到的安装包不是影梦，可能分享被替换了")
        }
        if (meta.code > 0 && meta.code < currentCode) {
            out.delete()
            throw IllegalStateException(
                "下载到的是旧版本 v${meta.name}（${meta.code}），分享里的包还没换成新版。\n" +
                    "换好后再检查一次即可。"
            )
        }
        out
    }

    /** 校验 ZIP 头 PK\x03\x04，防着 CDN 返回错误页 */
    private fun isApk(f: File): Boolean = try {
        f.inputStream().use { s ->
            val b = ByteArray(4)
            s.read(b) == 4 && b[0] == 0x50.toByte() && b[1] == 0x4B.toByte()
        }
    } catch (e: Exception) {
        false
    }

    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            ctx.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${ctx.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) { }
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }

    /** 读外部 APK 的版本信息，用于「从本地安装包升级」 */
    fun readApk(ctx: Context, f: File): Info? {
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(f.absolutePath, 0) ?: return null
        if (info.packageName != ctx.packageName) return null
        val vc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
        val vn = info.versionName.orEmpty()
        return Info(vc, vn, "", f.length(), "", false)
    }

    fun humanSize(bytes: Long): String = when {
        bytes <= 0 -> ""
        bytes >= 1024 * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
        bytes >= 1024 -> String.format("%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
