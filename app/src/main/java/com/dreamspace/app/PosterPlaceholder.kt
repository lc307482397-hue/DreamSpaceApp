package com.dreamspace.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils

/**
 * 无封面占位：浅灰底 + 相框图标 + 片名。
 *
 * 注意：故意不提供 intrinsic size（返回 -1），这样 ImageView 会直接把 bounds
 * 当作绘制区域、不再套 centerCrop 矩阵，图标和文字不会被放大裁切。
 */
class PosterPlaceholder(ctx: Context, private val label: String) : Drawable() {

    private val density = ctx.resources.displayMetrics.density
    private val bgPaint = Paint().apply { color = Color.parseColor("#EFF2F7") }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.7f * density
        color = Color.parseColor("#C4CCD9")
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B95A7")
        textSize = 11f * ctx.resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        canvas.drawRect(b, bgPaint)

        val cx = b.exactCenterX()
        val cy = b.top + b.height() * 0.42f
        val s = minOf(b.width(), b.height()) * 0.16f
        val frame = RectF(cx - s, cy - s * 1.12f, cx + s, cy + s * 1.12f)

        // 相框
        canvas.drawRoundRect(frame, 3f * density, 3f * density, iconPaint)
        // 太阳
        canvas.drawCircle(cx + s * 0.42f, cy - s * 0.48f, s * 0.19f, iconPaint)
        // 远山（裁在相框内）
        val mountain = Path().apply {
            moveTo(cx - s * 0.76f, cy + s * 0.85f)
            lineTo(cx - s * 0.16f, cy - s * 0.12f)
            lineTo(cx + s * 0.24f, cy + s * 0.44f)
            lineTo(cx + s * 0.5f, cy + s * 0.08f)
            lineTo(cx + s * 0.78f, cy + s * 0.85f)
        }
        canvas.save()
        canvas.clipRect(frame)
        canvas.drawPath(mountain, iconPaint)
        canvas.restore()

        // 片名
        if (label.isNotBlank() && b.height() > 64 * density) {
            val text = TextUtils.ellipsize(
                label, textPaint, b.width() * 0.86f, TextUtils.TruncateAt.END
            )
            canvas.drawText(text.toString(), cx, b.top + b.height() * 0.68f, textPaint)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}

    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
