package com.dreamspace.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * 数据层：站点各页面的抓取与解析（数据来自页面内嵌 _obj 或 /res JSON 接口）
 */
object Site {

    /**
     * 图床域名。
     *
     * 站点前端 globals.js 里写的仍是 https://s.tutu.pm，但该域名的证书已被换成
     * CN=*.1234cdn.com（SAN 不含 s.tutu.pm），Android 做主机名校验会直接拒绝，
     * 表现为「网页能看图、App 全部占位图」。实测 img.1234cdn.com 与 s.tutu.pm
     * 指向同一台图床（同一 IPv6、同一文件、同一字节数），证书为 *.1234cdn.com
     * 的正规子域，故改用它。图片是公开资源，不需要 Referer / Cookie。
     */
    const val IMGHOST = "https://img.1234cdn.com"

    /** 海报 URL：https://img.1234cdn.com/img/{dir}/{id}/{size}.webp 实测可用尺寸 128/256/384 */
    fun img(dir: String, id: String, size: Int = 256): String =
        "$IMGHOST/img/$dir/$id/$size.webp"

    /** Banner 横版大图。站点模板用 {id}_i，但实测多数条目不存在，故走竖版大图裁切 */
    fun imgBanner(dir: String, id: String, size: Int = 384): String =
        img(dir, id, size)

    /** Banner 尝试的横版地址。实测（mv/tv 各 4 部）全部 404，站点未生成该规格，暂不使用 */
    fun imgBannerWide(dir: String, id: String, size: Int = 384): String =
        "$IMGHOST/img/$dir/${id}_i/$size.webp"

    /** 地区/类型码表（与站点前端 fun_.rea 一致，0 起始索引） */
    val REGION_TYPE = listOf(
        "美国", "大陆", "日本", "剧情", "科幻", "动作", "喜剧", "爱情", "冒险", "犯罪",
        "悬疑", "儿童", "歌舞", "音乐", "奇幻", "动画", "恐怖", "惊悚", "丧尸", "战争",
        "传记", "纪录", "西部", "灾难", "古装", "武侠", "家庭", "短片", "校园", "文艺",
        "运动", "青春", "同性", "励志", "人性", "美食", "女性", "治愈", "历史", "真人秀",
        "脱口秀", "萌系", "日常", "热血", "机战", "游戏", "情色", "搞笑", "恋爱", "后宫",
        "百合", "基腐", "致郁", "异世界", "泡面", "战斗", "加拿大", "香港", "台湾", "韩国",
        "印度", "德国", "法国", "英国", "意大利", "巴西", "泰国", "澳大利亚", "荷兰", "西班牙", "墨西哥"
    )

    fun decodeCode(v: Any): String {
        return if (v is Number) REGION_TYPE.getOrElse(v.toInt()) { v.toString() } else v.toString()
    }

    /** 状态字段解码：mv → 预告/高清/…；tv/ac → 负数=更至N集，正数=N集全 */
    fun decodeStatus(g: Any?, ty: String): String {
        if (g == null) return ""
        val s = when (g) {
            is Number -> g.toDouble()
            is String -> g.toDoubleOrNull() ?: return g
            else -> return g.toString()
        }
        return if (ty == "mv") {
            val names = listOf("预告", "高清", "标清", "低清", "抢先版")
            names.getOrElse(s.toInt()) { s.toString() }
        } else {
            if (s < 1) "更至${-s.toInt()}集" else "${s.toInt()}集全"
        }
    }

    /** 列表条目 */
    class Item(
        val ty: String,
        val id: String,
        val title: String,
        val score: Double,
        val imdb: Double,
        val hot: String,
        val status: String,
        val quality: String,
        val magnets: Int,
        val pans: Int,
        val plays: Int,
        val meta: String,
        val year: Int
    )

    /** 列表板块（首页多板块 / 列表页单个 / 收藏页单个） */
    class Section(val jo: JSONObject) {

        private fun arr(key: String): JSONArray = jo.optJSONArray(key) ?: JSONArray()
        val ty0: String get() = jo.optString("ty", "mv")
        val heading: String get() = jo.optString("ht", "")
        val showHeading: Boolean get() = jo.optInt("h2", 0) == 1
        val hasMore: Boolean get() = jo.optInt("cg", 0) == 1

        val size: Int get() = arr("i").length()

        private fun typeAt(n: Int): String {
            val t = jo.opt("ty")
            return if (t is JSONArray && n < t.length()) {
                val code = t.optInt(n, 1)
                listOf("mv", "tv", "ac").getOrElse(code - 1) { "mv" }
            } else ty0
        }

        fun item(n: Int): Item {
            val ty = typeAt(n)
            val a = arr("a").optJSONArray(n)
            var year = 0
            val metaParts = ArrayList<String>()
            if (a != null && a.length() > 0) {
                year = a.optInt(0, 0)
                for (i in 1 until a.length()) {
                    val d = decodeCode(a.opt(i))
                    if (d.isNotEmpty() && d != "0") metaParts.add(d)
                }
            }
            val q = arr("q").optJSONArray(n)
            val qstr = if (q != null) (0 until q.length()).joinToString(" ") { q.optString(it) } else ""
            val d = arr("d").optDouble(n, 0.0)
            val im = arr("im").optDouble(n, 0.0)
            val rRaw = arr("r").opt(n)
            val hot = when (rRaw) {
                is Number -> if (rRaw.toDouble() >= 10) "${rRaw.toInt()}万" else "${rRaw.toInt()}"
                else -> rRaw?.toString() ?: "--"
            }
            return Item(
                ty = ty,
                id = arr("i").optString(n),
                title = arr("t").optString(n),
                score = if (d.isNaN() || d == 0.0) 0.0 else d,
                imdb = if (im.isNaN()) 0.0 else im,
                hot = hot,
                status = decodeStatus(arr("g").opt(n), ty),
                quality = qstr,
                magnets = arr("b").optInt(n, 0),
                pans = arr("w").optInt(n, 0),
                plays = arr("z").optInt(n, 0),
                meta = metaParts.joinToString(" / "),
                year = year
            )
        }

        fun items(): List<Item> = (0 until size).map { item(it) }
    }

    /** 首页数据 */
    class HomeData(val banner: JSONObject?, val sections: List<Section>, val nickname: String)

    suspend fun home(): HomeData {
        val html = Net.fetchHtml("/")
        val objs = Net.parseInline(html)
        val banner = objs["banner"] as? JSONObject
        val inlist = objs["inlist"]
        val sections = when (inlist) {
            is JSONArray -> (0 until inlist.length()).map { Section(inlist.getJSONObject(it)) }
            is JSONObject -> listOf(Section(inlist))
            else -> emptyList()
        }
        val nick = (objs["header"] as? JSONObject)?.optString("n", "") ?: ""
        return HomeData(banner, sections, nick)
    }

    /** 列表页（影库）：返回板块与总页数 */
    class ListResult(val section: Section, val pages: Int)

    suspend fun list(dir: String, page: Int, query: String): ListResult {
        // 首选：分类页服务端直出的 _obj.inlist —— 与网页首屏完全同源同序
        val qs = if (query.isNotEmpty()) "?$query" else ""
        val path = if (page <= 1) "/$dir$qs" else "/$dir/$page$qs"
        val html = Net.fetchHtml(path, "${Net.base}/$dir")
        val objs = Net.parseInline(html)
        val inline = objs["inlist"] as? JSONObject
        val pages = (objs["page"] as? JSONObject)?.optInt("pages", 1) ?: 1
        if (inline != null && (inline.optJSONArray("i")?.length() ?: 0) > 0) {
            return ListResult(Section(inline), pages)
        }
        // 兜底：JSON 接口（?page= 形式，失败时至少不漏内容）
        val q = buildString {
            append("?page=$page")
            if (query.isNotEmpty()) append("&").append(query)
        }
        val json = Net.fetchJson("/res/$dir$q", "${Net.base}/$dir")
        val jl = json.optJSONObject("inlist") ?: JSONObject()
        val jp = json.optJSONObject("page")?.optInt("pages", pages) ?: pages
        return ListResult(Section(jl), jp)
    }

    /** 搜索联想 */
    class Suggest(val title: String, val id: String, val dir: String, val year: Int, val type: String, val score: String)

    suspend fun suggest(q: String, type: String): List<Suggest> {
        if (q.isBlank()) return emptyList()
        return try {
            val arr = Net.fetchJson("/res/search_suggest?q=${urlEnc(q)}&type=$type")
            if (arr is JSONArray) {
                (0 until arr.length()).map {
                    val o = arr.getJSONObject(it)
                    Suggest(
                        o.optString("title"), o.optString("id"), o.optString("dir", "mv"),
                        o.optInt("year", 0), o.optString("type", ""), o.optString("score", "")
                    )
                }
            } else emptyList()
        } catch (e: Exception) { emptyList() }
    }

    /** 搜索结果；needsLogin = 正式搜索接口需要登录，当前展示的是联想兜底结果 */
    class SearchResult(
        val items: List<Item>,
        val magnets: List<MagnetRow>,
        val pans: List<PanRow>,
        val pages: Int,
        val needsLogin: Boolean = false
    )

    class MagnetRow(val title: String, val hash: String, val seeds: String, val size: String, val time: String, val refDir: String, val refId: String)

    /**
     * 网盘资源一条。
     * @param type 网盘类型索引（0=迅雷 1=百度 2=夸克 3=移动 4=阿里 5=光鸭），用于排序分组
     * @param pending 站点侧还没审核通过（url 为空）
     * @param dead 站点标记失效（gid==6）
     */
    class PanRow(
        val title: String, val tname: String, val url: String, val pw: String,
        val user: String, val time: String, val refDir: String, val refId: String,
        val type: Int = -1, val pending: Boolean = false, val dead: Boolean = false
    )

    private fun arrAny(o: JSONObject, vararg names: String): JSONArray? {
        for (n in names) {
            val a = o.optJSONArray(n)
            if (a != null) return a
        }
        return null
    }

    /** 评分：SSR 页面在 l.pf.db.s，旧 JSON 接口在 l.ds */
    private fun scoreAt(l: JSONObject, i: Int): Double {
        val s = l.optJSONObject("pf")?.optJSONObject("db")?.optJSONArray("s")?.opt(i)
        val v = when (s) {
            is Number -> s.toDouble()
            is String -> s.toDoubleOrNull() ?: 0.0
            else -> 0.0
        }
        if (v > 0) return v
        return l.optJSONArray("ds")?.optDouble(i, 0.0) ?: 0.0
    }

    /**
     * 搜索结果：优先抓服务端直出的 /search 页面（与网页版同源同序，字段也更全），
     * 只有页面拿不到时才退回 /res/search JSON 接口。
     */
    suspend fun search(q: String, type: String, page: Int): SearchResult {
        val enc = urlEnc(q)
        // 第一页优先抓服务端直出的 /search 页面（与网页版同源同序，字段也更全）
        if (page <= 1) {
            val html = Net.fetchHtml("/search?q=$enc&type=$type", "${Net.base}/search", notifyLogin = false)
            if (!Net.isNologinHtml(html)) {
                val objs = Net.parseInline(html)
                val s = objs["search"] as? JSONObject
                if (s != null) {
                    val pages = (objs["page"] as? JSONObject)?.optInt("pages", 1) ?: 1
                    return parseSearch(s, pages)
                }
            }
        }

        // 后续页 / 兜底：JSON 接口
        val json = Net.fetchJson("/res/search?q=$enc&type=$type&mode=1&page=$page")
        val sObj = json.optJSONObject("search")
            ?: return if (page > 1) SearchResult(emptyList(), emptyList(), emptyList(), page - 1)
            else suggestFallback(q, type)
        val pages = json.optJSONObject("page")?.optInt("pages", 1) ?: 1
        return parseSearch(sObj, pages)
    }

    private fun parseSearch(s: JSONObject, pages: Int): SearchResult {
        val l = s.optJSONObject("l") ?: JSONObject()
        val ty = s.optInt("ty", 0)
        val titleArr = arrAny(l, "title") ?: JSONArray()
        val n = titleArr.length()

        if (ty == 4) {
            val ms = (0 until n).map {
                MagnetRow(
                    titleArr.optString(it, ""), l.optJSONArray("magnet")?.optString(it, "").orEmpty(),
                    l.optJSONArray("seeds")?.optString(it, "").orEmpty(),
                    l.optJSONArray("size")?.optString(it, "").orEmpty(),
                    l.optJSONArray("time")?.optString(it, "").orEmpty(),
                    l.optJSONArray("zd")?.optString(it, "").orEmpty(),
                    l.optJSONArray("zi")?.optString(it, "").orEmpty()
                )
            }
            return SearchResult(emptyList(), ms, emptyList(), pages)
        }
        if (ty == 5) {
            val tns = l.optJSONArray("tname")
            val tps = l.optJSONArray("type")
            // 搜索结果多数是逐行 tname，但少数接口同样给的是「类型名字典 + type 索引」，两种都兼容
            val dict = tns != null && tps != null && tns.length() < n
            val ps = (0 until n).map { i ->
                val tname = when {
                    dict -> tns!!.optString(tps!!.optInt(i, -1))
                    tns != null -> tns.optString(i)
                    else -> ""
                }
                PanRow(
                    titleArr.optString(i, ""), tname,
                    l.optJSONArray("url")?.optString(i, "").orEmpty(),
                    l.optJSONArray("pw")?.optString(i, "").orEmpty(),
                    l.optJSONArray("user")?.optString(i, "").orEmpty(),
                    l.optJSONArray("time")?.optString(i, "").orEmpty(),
                    l.optJSONArray("zd")?.optString(i, "").orEmpty(),
                    l.optJSONArray("zi")?.optString(i, "").orEmpty(),
                    type = if (tps != null) tps.optInt(i, -1) else -1
                )
            }
            return SearchResult(emptyList(), emptyList(), ps, pages)
        }

        val dirs = arrAny(l, "d", "zd")
        val ids = arrAny(l, "i", "zi")
        val years = arrAny(l, "year", "y")
        val infos = arrAny(l, "info")
        val items = (0 until n).mapNotNull { i ->
            val dir = dirs?.optString(i, "").orEmpty()
            val idv = ids?.optString(i, "").orEmpty()
            if (dir.isEmpty() || idv.isEmpty()) return@mapNotNull null
            Item(
                ty = dir, id = idv, title = titleArr.optString(i, ""),
                score = scoreAt(l, i), imdb = 0.0, hot = "", status = "", quality = "",
                magnets = 0, pans = 0, plays = 0,
                meta = infos?.optString(i, "").orEmpty(), year = years?.optInt(i, 0) ?: 0
            )
        }
        return SearchResult(items, emptyList(), emptyList(), pages)
    }

    /** 正式搜索需要登录时，用免登录的联想接口兜底，至少能列出匹配到的影片 */
    private suspend fun suggestFallback(q: String, type: String): SearchResult {
        val sg = suggest(q, type)
        val items = sg.map { g ->
            Item(
                ty = g.dir.ifEmpty { "mv" }, id = g.id, title = g.title,
                score = g.score.toDoubleOrNull() ?: 0.0, imdb = 0.0,
                hot = "", status = "", quality = "",
                magnets = 0, pans = 0, plays = 0,
                meta = g.type.takeIf { it.isNotEmpty() }.orEmpty(),
                year = g.year
            )
        }
        return SearchResult(items, emptyList(), emptyList(), 1, needsLogin = true)
    }

    /** 详情页 */
    class DetailData(val d: JSONObject, val cblist: JSONObject?, val nickname: String) {
        val dir: String get() = d.optString("dir", "mv")
        val id: String get() = d.optString("id", "")
        val title: String get() = d.optString("title", "")
        val ename: String get() = d.optString("name", "")
        val year: Int get() = d.optInt("year", 0)
        val summary: String get() = d.optString("summary", "")
        val favState: Int get() = d.optInt("fa", 0) // 1=未收藏可加 2=已收藏
        fun pfDb(): Pair<String, String> = d.optJSONObject("pf")?.optJSONObject("db")?.let { it.optString("s", "--") to it.optString("r", "0") } ?: "--" to "0"
        fun pfIm(): Pair<String, String> = d.optJSONObject("pf")?.optJSONObject("im")?.let { it.optString("s", "--") to it.optString("r", "0") } ?: "--" to "0"
        /**
         * 烂番茄：站点前端（tpl_content）取的是 ro.x1（新鲜度百分比）和 ro.r1（影评人数），
         * ro.s1 是另一项指标（约 7 分制），之前误用导致详情页显示「新鲜度 7.8%」。
         */
        fun pfRotten(): Pair<String, String> {
            val ro = d.optJSONObject("pf")?.optJSONObject("ro") ?: return "" to ""
            val x = ro.optString("x1", "")
            val r = ro.optString("r1", "")
            return if (x.isNotEmpty()) x to r else "" to ""
        }
    }

    suspend fun detail(dir: String, id: String): DetailData {
        val html = Net.fetchHtml("/$dir/$id")
        val objs = Net.parseInline(html)
        val d = objs["d"] as? JSONObject ?: JSONObject()
        val cb = objs["cblist"] as? JSONObject
        val nick = (objs["header"] as? JSONObject)?.optString("n", "") ?: ""
        return DetailData(d, cb, nick)
    }

    /** 资源接口：磁力 + 网盘 + 播放列表 */
    class Downurl(val downlist: JSONObject?, val panlist: JSONObject?, val playlist: JSONArray?)

    suspend fun downurl(dir: String, id: String): Downurl {
        val json = Net.fetchJson("/res/downurl/$dir/$id", referer = "${Net.base}/$dir/$id")
        return Downurl(json.optJSONObject("downlist"), json.optJSONObject("panlist"), json.optJSONArray("playlist"))
    }

    /**
     * 解析 /res/downurl 的 panlist。
     *
     * 站点结构（与网页端 tpl_content 的 _Panlist 一致）：
     *  - type[i] 是第 i 条的网盘类型索引；
     *  - tname 是「网盘类型名」字典（迅雷/百度/夸克/移动/阿里/光鸭），**不是逐行数组**，
     *    必须用 tname[type[i]] 取名，否则前 6 行会错位、其余行全部为空；
     *  - 提取码在 p 字段（网页端 copypw(panlist.p[i])），不是 pw；
     *  - url 为空表示待审核，gid==6 表示失效。
     */
    fun parsePanlist(p: JSONObject?): List<PanRow> {
        if (p == null) return emptyList()
        val urls = p.optJSONArray("url") ?: return emptyList()
        val n = urls.length()
        val names = p.optJSONArray("name") ?: JSONArray()
        val tnames = p.optJSONArray("tname")
        val types = p.optJSONArray("type")
        val pws = p.optJSONArray("p")
        val users = p.optJSONArray("user") ?: JSONArray()
        val times = p.optJSONArray("time") ?: JSONArray()
        val gids = p.optJSONArray("gid")
        // 字典模式：类型名数量明显少于条目数（本站固定 6 个）
        val dict = tnames != null && types != null && tnames.length() < n
        return (0 until n).map { i ->
            val url = urls.optString(i).trim()
            val type = if (types != null) types.optInt(i, -1) else -1
            val tname = when {
                dict -> tnames!!.optString(type).ifEmpty { "其他网盘" }
                tnames != null -> tnames.optString(i).ifEmpty { "其他网盘" }
                else -> "其他网盘"
            }
            val raw = pws?.optString(i).orEmpty().trim()
            // p 里偶尔被填成「未和谐」/emoji 之类，只有短字母数字才当提取码，否则回退到链接里的 pwd
            val pw = if (raw.matches(Regex("[A-Za-z0-9]{2,8}"))) raw else pwdOf(url)
            PanRow(
                stripTags(names.optString(i)), tname, url, pw,
                users.optString(i), times.optString(i), "", "",
                type = type, pending = url.isEmpty(), dead = gids?.optInt(i, 0) == 6
            )
        }
    }

    private fun pwdOf(url: String): String =
        Regex("[?&#]pwd=([A-Za-z0-9]{2,8})").find(url)?.groupValues?.get(1).orEmpty()

    private fun stripTags(s: String): String = s.replace(Regex("<[^>]*>"), "").trim()

    /** 播放页数据 */
    class PlayerData(val jo: JSONObject) {
        val title: String get() = jo.optString("title", "")
        val dir: String get() = jo.optString("dir", "mv")
        val bid: String get() = jo.optString("bid", "")
        val url: String get() = jo.optString("url", "")
        val page: Int get() = jo.optInt("page", 0)
        val playlist: JSONArray get() = jo.optJSONArray("playlist") ?: JSONArray()
        fun lineId(k: Int): String = playlist.optJSONObject(k)?.optString("i", "") ?: ""
        fun lineName(k: Int): String = playlist.optJSONObject(k)?.optString("t", "") ?: ""
        fun epCount(k: Int): Int = playlist.optJSONObject(k)?.optJSONArray("list")?.length() ?: 0
        fun epName(k: Int, n: Int): String = playlist.optJSONObject(k)?.optJSONArray("list")?.optString(n) ?: "${n + 1}"
    }

    suspend fun play(pid: String, ep: Int): PlayerData {
        val html = Net.fetchHtml("/py/$pid/$ep")
        val objs = Net.parseInline(html)
        val p = objs["player"] as? JSONObject ?: JSONObject()
        return PlayerData(p)
    }

    /** 我的收藏 */
    suspend fun favorites(page: Int): ListResult {
        val html = Net.fetchHtml("/user/favorite?page=$page")
        val objs = Net.parseInline(html)
        val inlist = objs["inlist"] as? JSONObject ?: JSONObject()
        val pages = (objs["page"] as? JSONObject)?.optInt("pages", 1) ?: 1
        return ListResult(Section(inlist), pages)
    }

    /** 收藏/取消收藏 */
    suspend fun favoriteToggle(dir: String, id: String, add: Boolean): Boolean {
        return try {
            val json = Net.fetchJson("/res/favorite/${if (add) "add" else "del"}/$dir/$id")
            json.optInt("code", 0) == 200
        } catch (e: Exception) { false }
    }

    suspend fun nickname(): String {
        return try {
            val html = Net.fetchHtml("/")
            (Net.parseInline(html)["header"] as? JSONObject)?.optString("n", "") ?: ""
        } catch (e: Exception) { "" }
    }

    private fun urlEnc(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8")
}
