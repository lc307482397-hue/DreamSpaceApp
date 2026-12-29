package com.dreamspace.app

import android.graphics.Color
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.imageview.ShapeableImageView
import java.util.Locale

/**
 * 影库卡片：与网页版分类页一致
 * - 海报底部渐变层：评分 + 火焰热度 + 状态
 * - 右上角竖排资源角标：磁力 / 网盘 / 在线 / 画质
 */
class LibCardAdapter(
    private val items: List<Site.Item>,
    private val onClick: (Site.Item) -> Unit
) : RecyclerView.Adapter<LibCardAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val poster: ShapeableImageView = v.findViewById(R.id.lcPoster)
        val score: TextView = v.findViewById(R.id.lcScore)
        val hot: TextView = v.findViewById(R.id.lcHot)
        val status: TextView = v.findViewById(R.id.lcStatus)
        val badges: LinearLayout = v.findViewById(R.id.lcBadges)
        val title: TextView = v.findViewById(R.id.lcTitle)
        val meta: TextView = v.findViewById(R.id.lcMeta)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val v = LayoutInflater.from(ctx).inflate(R.layout.item_card_lib, parent, false)
        // 三列等宽，海报比例 2:3（与网页 article 的 aspect-ratio 一致）
        val w = (ctx.resources.displayMetrics.widthPixels - dp(ctx, 24)) / 3 - dp(ctx, 8)
        v.findViewById<View>(R.id.lcPosterBox).layoutParams =
            v.findViewById<View>(R.id.lcPosterBox).layoutParams.apply {
                height = (w * 1.5f).toInt()
            }
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        val m = items[pos]

        val ph = PosterPlaceholder(h.itemView.context, m.title)
        Glide.with(h.poster).load(Site.img(m.ty, m.id, 384))
            .placeholder(ph).error(ph).centerCrop().into(h.poster)

        h.score.text = if (m.score > 0) String.format(Locale.US, "%.1f", m.score) else "--"
        h.hot.text = m.hot
        h.hot.visibility = if (m.hot.isEmpty()) View.GONE else View.VISIBLE
        h.status.text = m.status
        h.status.visibility = if (m.status.isEmpty()) View.GONE else View.VISIBLE

        h.title.text = m.title
        h.meta.text = buildString {
            if (m.year > 0) append(m.year)
            if (m.meta.isNotEmpty()) {
                if (isNotEmpty()) append(" / ")
                append(m.meta)
            }
        }

        h.badges.removeAllViews()
        if (m.magnets > 0) addBadge(h.badges, m.magnets.toString(), R.drawable.bg_badge_blue, R.drawable.ic_magnet)
        if (m.pans > 0) addBadge(h.badges, m.pans.toString(), R.drawable.bg_badge_sky, R.drawable.ic_cloud)
        if (m.plays > 0) addBadge(h.badges, m.plays.toString(), R.drawable.bg_badge_green, R.drawable.ic_play)
        if (m.quality.isNotEmpty()) addBadge(h.badges, m.quality, R.drawable.bg_badge_purple, 0)

        h.itemView.setOnClickListener { onClick(m) }
    }

    private fun addBadge(parent: LinearLayout, text: String, bg: Int, icon: Int = 0) {
        val ctx = parent.context
        val tv = TextView(ctx).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 9.5f
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(bg)
            setPadding(dp(ctx, 4), 0, dp(ctx, 4), 0)
            includeFontPadding = false
            if (icon != 0) {
                setCompoundDrawablesWithIntrinsicBounds(0, 0, icon, 0)
                compoundDrawablePadding = dp(ctx, 2)
            }
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(ctx, 16)
        )
        lp.bottomMargin = dp(ctx, 3)
        parent.addView(tv, lp)
    }

    private fun dp(c: android.content.Context, v: Int): Int =
        (v * c.resources.displayMetrics.density).toInt()
}
