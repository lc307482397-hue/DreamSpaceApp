package com.dreamspace.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.imageview.ShapeableImageView

/** 海报卡片（首页板块 / 分类网格 / 收藏 / 相关推荐 共用；spanCount>0 时按网格自适应宽度） */
class CardAdapter(
    private val items: List<Site.Item>,
    private val onClick: (Site.Item) -> Unit,
    private val onLongClick: ((Site.Item) -> Unit)? = null,
    private val spanCount: Int = 0
) : RecyclerView.Adapter<CardAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val poster: ShapeableImageView = v.findViewById(R.id.cardPoster)
        val score: TextView = v.findViewById(R.id.cardScore)
        val status: TextView = v.findViewById(R.id.cardStatus)
        val title: TextView = v.findViewById(R.id.cardTitle)
        val meta: TextView = v.findViewById(R.id.cardMeta)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_card, parent, false)
        val poster = v.findViewById<ShapeableImageView>(R.id.cardPoster)
        val r = 8f * v.resources.displayMetrics.density
        poster.shapeAppearanceModel = poster.shapeAppearanceModel.toBuilder()
            .setAllCornerSizes(r).build()
        if (spanCount > 0) {
            val ctx = parent.context
            fun dp(v2: Int) = (v2 * ctx.resources.displayMetrics.density).toInt()
            val w = (ctx.resources.displayMetrics.widthPixels - dp(16)) / spanCount
            v.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            val box = v.findViewById<View>(R.id.cardPosterBox)
            box.layoutParams = box.layoutParams.apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                height = (w * 1.5).toInt()
            }
            listOf(R.id.cardTitle, R.id.cardMeta).forEach { id ->
                val t = v.findViewById<TextView>(id)
                t.layoutParams = (t.layoutParams as LinearLayout.LayoutParams).apply {
                    width = ViewGroup.LayoutParams.MATCH_PARENT
                }
            }
            if (spanCount >= 3) {
                v.findViewById<TextView>(R.id.cardTitle).setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                v.findViewById<TextView>(R.id.cardMeta).setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9f)
            }
        }
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        val m = items[pos]
        val ph = PosterPlaceholder(h.itemView.context, m.title)
        Glide.with(h.poster).load(Site.img(m.ty, m.id, 256))
            .placeholder(ph).error(ph).centerCrop().into(h.poster)
        h.score.text = if (m.score > 0) m.score.toString() else (if (m.imdb > 0) m.imdb.toString() else "暂无")
        h.score.setTextColor(
            if (m.score >= 8 || m.imdb >= 8) h.itemView.context.getColor(R.color.suc)
            else h.itemView.context.getColor(R.color.scoreOrange)
        )
        h.status.visibility = if (m.status.isEmpty()) View.GONE else View.VISIBLE
        h.status.text = m.status
        h.title.text = m.title
        h.meta.text = buildString {
            if (m.year > 0) append(m.year)
            if (m.meta.isNotEmpty()) { if (isNotEmpty()) append(" · "); append(m.meta) }
        }
        h.itemView.setOnClickListener { onClick(m) }
        onLongClick?.let { cb -> h.itemView.setOnLongClickListener { cb(m); true } }
    }
}

/** 首页 Banner */
class BannerAdapter(
    val data: MutableList<BannerItem>,
    private val onClick: (BannerItem) -> Unit
) : RecyclerView.Adapter<BannerAdapter.VH>() {

    class BannerItem(val ty: String, val id: String, val title: String, val intro: String)

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val img: ImageView = v.findViewById(R.id.bannerImg)
        val bg: ImageView = v.findViewById(R.id.bannerBg)
        val slideTitle: TextView = v.findViewById(R.id.bannerSlideTitle)
        val intro: TextView = v.findViewById(R.id.bannerIntro)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_banner, parent, false))

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        val b = data[pos]
        val url = Site.imgBanner(b.ty, b.id, 384)
        val ph = PosterPlaceholder(h.itemView.context, b.title)
        // 背景：同一张海报，BlurTransform 内部完成「顶部取景 + 等比裁切 + 模糊」，
        // 再叠 item_banner.xml 的压暗蒙版。
        // 注意：请求上不要再调 .centerCrop()/bitmapTransform()，前者会替换掉这里的
        // transformation，背景就变回一张「放大 4 倍、只剩局部」的清晰海报，看着像被拉伸。
        Glide.with(h.bg).load(url)
            .apply(BG_BLUR)
            .error(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            .into(h.bg)
        // 前景是完整竖版海报：108x162dp 恰为 2:3，与源图同比，centerCrop 不会裁掉任何内容
        Glide.with(h.img).load(url).placeholder(ph).error(ph).centerCrop().into(h.img)
        h.slideTitle.text = b.title
        h.intro.text = b.intro
        h.itemView.setOnClickListener { onClick(b) }
    }

    companion object {
        // 520x310 与卡片 389x232dp 同比（约 1.68:1），模糊后放大到屏幕尺寸也够用
        private val BG_BLUR = com.bumptech.glide.request.RequestOptions()
            .downsample(com.bumptech.glide.load.resource.bitmap.DownsampleStrategy.CENTER_OUTSIDE)
            .override(520, 310)
            .transform(BlurTransform())
    }
}

/** 搜索联想 */
class SuggestAdapter(
    private val items: List<Site.Suggest>,
    private val onClick: (Site.Suggest) -> Unit
) : RecyclerView.Adapter<SuggestAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.sugTitle)
        val sub: TextView = v.findViewById(R.id.sugSub)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_suggest, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        val s = items[pos]
        h.title.text = s.title
        h.sub.text = buildString {
            if (s.year > 0) append(s.year)
            if (s.type.isNotEmpty()) { if (isNotEmpty()) append(" · "); append(s.type) }
            if (s.score.isNotEmpty() && s.score != "0") { if (isNotEmpty()) append(" · "); append("评分 ${s.score}") }
        }
        h.itemView.setOnClickListener { onClick(s) }
    }
}

/** 播放页集数 */
class EpAdapter(
    private val names: List<String>,
    private val current: Int,
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<EpAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tv: TextView = v.findViewById(R.id.epName)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_ep, parent, false))

    override fun getItemCount(): Int = names.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        h.tv.text = names[pos]
        val on = pos == current
        h.tv.setBackgroundResource(if (on) R.drawable.bg_ep_on else R.drawable.bg_ep)
        h.tv.setTextColor(h.itemView.context.getColor(if (on) R.color.bg else R.color.text_main))
        h.itemView.setOnClickListener { onClick(pos) }
    }
}

/** 播放页线路 */
class LineAdapter(
    private val names: List<String>,
    private val current: Int,
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<EpAdapter.VH>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EpAdapter.VH =
        EpAdapter.VH(LayoutInflater.from(parent.context).inflate(R.layout.item_ep, parent, false))

    override fun getItemCount(): Int = names.size

    override fun onBindViewHolder(h: EpAdapter.VH, pos: Int) {
        h.tv.text = names[pos]
        val on = pos == current
        h.tv.setBackgroundResource(if (on) R.drawable.bg_ep_on else R.drawable.bg_ep)
        h.tv.setTextColor(h.itemView.context.getColor(if (on) R.color.bg else R.color.text_main))
        h.itemView.setOnClickListener { onClick(pos) }
    }
}

/** 磁力资源行 */
class MagnetAdapter(private val rows: List<Site.MagnetRow>) :
    RecyclerView.Adapter<MagnetAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.mTitle)
        val meta: TextView = v.findViewById(R.id.mMeta)
        val copy: View = v.findViewById(R.id.mCopy)
        val detail: View = v.findViewById(R.id.mDetail)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_magnet, parent, false))

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        val r = rows[pos]
        h.title.text = r.title
        h.meta.text = buildString {
            if (r.seeds.isNotEmpty() && r.seeds != "--") append("做种:${r.seeds}  ")
            if (r.size.isNotEmpty() && r.size != "--") {
                append("大小:")
                append(if (r.size.last().isDigit()) "${r.size}B" else r.size)
                append("  ")
            }
            if (r.time.isNotEmpty()) append(r.time)
        }.trim()
        val magnet = if (r.hash.isNotEmpty())
            "magnet:?xt=urn:btih:${r.hash}&dn=${java.net.URLEncoder.encode(r.title, "UTF-8")}" else ""
        h.copy.visibility = if (magnet.isEmpty()) View.GONE else View.VISIBLE
        h.copy.setOnClickListener { v ->
            val cb = v.context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cb.setPrimaryClip(android.content.ClipData.newPlainText("magnet", magnet))
            Toast.makeText(v.context, "磁力链接已复制", Toast.LENGTH_SHORT).show()
        }
        h.detail.visibility = if (r.refDir.isNotEmpty() && r.refId.isNotEmpty()) View.VISIBLE else View.GONE
        h.detail.setOnClickListener { v ->
            DetailActivity.start(v.context, r.refDir, r.refId)
        }
    }
}

/**
 * 网盘资源列表。
 * groupHeaders=true 时按网盘类型自动插入分组标题（迅雷网盘 / 百度网盘 / 夸克网盘 …），
 * 与网页版网盘区「分组标题 + 条目」的排版一致。
 */
class PanAdapter(
    private var source: List<Site.PanRow>,
    private val groupHeaders: Boolean = false
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private class Header(val name: String, val count: Int)

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tname: TextView = v.findViewById(R.id.pTname)
        val title: TextView = v.findViewById(R.id.pTitle)
        val meta: TextView = v.findViewById(R.id.pMeta)
        val open: View = v.findViewById(R.id.pOpen)
        val copy: View = v.findViewById(R.id.pCopy)
    }

    class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.pgTitle)
    }

    private var display: List<Any> = build()

    private fun build(): List<Any> {
        if (!groupHeaders) return source
        val out = ArrayList<Any>(source.size + 8)
        var last: String? = null
        for (r in source) {
            if (r.tname != last) {
                out.add(Header(r.tname, source.count { it.tname == r.tname }))
                last = r.tname
            }
            out.add(r)
        }
        return out
    }

    override fun getItemCount(): Int = display.size

    override fun getItemViewType(position: Int): Int = if (display[position] is Header) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        if (viewType == 0) HeaderVH(LayoutInflater.from(parent.context).inflate(R.layout.item_pan_group, parent, false))
        else VH(LayoutInflater.from(parent.context).inflate(R.layout.item_pan, parent, false))

    fun replaceData(newRows: List<Site.PanRow>) {
        source = newRows
        display = build()
        notifyDataSetChanged()
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, pos: Int) {
        if (holder is HeaderVH) {
            val hd = display[pos] as Header
            holder.title.text = "${hd.name}  ${hd.count}"
            return
        }
        val h = holder as VH
        val r = display[pos] as Site.PanRow
        h.tname.text = r.tname
        // 分组模式下组标题已经写明网盘类型，行内不再重复标签
        h.tname.visibility =
            if (!groupHeaders && r.tname.isNotEmpty()) View.VISIBLE else View.GONE
        h.title.text = r.title
        h.title.paintFlags = if (r.dead)
            h.title.paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
        else h.title.paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()
        h.itemView.alpha = if (r.dead) 0.5f else 1f

        val bits = ArrayList<String>(3)
        if (r.user.isNotEmpty()) bits.add(r.user)
        if (r.time.isNotEmpty()) bits.add(r.time)
        when {
            r.pending -> bits.add("待审核")
            r.dead -> bits.add("已失效")
        }
        if (r.pw.isNotEmpty()) bits.add("提取码 ${r.pw}")
        h.meta.text = bits.joinToString("  ")

        h.open.visibility = if (r.url.isEmpty()) View.GONE else View.VISIBLE
        h.open.setOnClickListener { v ->
            if (r.url.isEmpty()) {
                Toast.makeText(v.context, "该资源待审核", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            try {
                v.context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(r.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
                Toast.makeText(v.context, "无法打开链接", Toast.LENGTH_SHORT).show()
            }
        }
        h.copy.setOnClickListener { v ->
            val text = if (r.pw.isNotEmpty() && !r.url.contains("pwd=")) "${r.url}  提取码:${r.pw}" else r.url
            val cb = v.context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cb.setPrimaryClip(android.content.ClipData.newPlainText("pan", text))
            Toast.makeText(
                v.context,
                if (r.pw.isNotEmpty()) "已复制链接和提取码" else "已复制链接",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
