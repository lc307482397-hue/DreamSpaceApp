package com.dreamspace.app

import android.graphics.Bitmap
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import java.security.MessageDigest

/**
 * 横幅背景：取海报顶部一条 → 等比 centerCrop 到卡片比例 → 方框模糊。
 *
 * 为什么取顶部：海报的主视觉（人脸、天空、火光）都在上半部，整图居中裁成横条
 * 只会剩下身体/暗部，背景既没氛围又像「被放大的局部」，看着像变形。
 *
 * 为什么自己 centerCrop：这里输出的尺寸必须与卡片比例严格一致，任何强行
 * createScaledBitmap 到目标宽高都会把图拉扁。
 *
 * 模糊做法：先降到 1/6 大小，在缩略图上跑两遍可分离方框模糊（等价高斯），
 * 再放大回目标尺寸。384px 的海报约 2~4ms，不需要 RenderScript
 * （那套 API 在 Android 12 起已废弃，且部分 ROM 缺 libRS）。
 */
class BlurTransform(
    /** 保留源图顶部多少比例作为取景，1f = 不裁 */
    private val topKeep: Float = 0.62f
) : BitmapTransformation() {

    override fun transform(
        pool: BitmapPool,
        toTransform: Bitmap,
        outWidth: Int,
        outHeight: Int
    ): Bitmap {
        val target = outWidth.toFloat() / outHeight.coerceAtLeast(1)

        // 1) 顶部取景
        var x0 = 0
        var y0 = 0
        var cw = toTransform.width
        var ch = (toTransform.height * topKeep).toInt().coerceIn(1, toTransform.height)

        // 2) 等比 centerCrop 到目标比例（只裁不拉）
        if (cw.toFloat() / ch > target) {
            val nw = (ch * target).toInt().coerceIn(1, cw)
            x0 = (cw - nw) / 2
            cw = nw
        } else {
            val nh = (cw / target).toInt().coerceIn(1, ch)
            y0 = (ch - nh) / 2
            ch = nh
        }
        val crop = Bitmap.createBitmap(toTransform, x0, y0, cw, ch)

        // 3) 降采样 + 模糊
        val w = (cw / 6).coerceAtLeast(16)
        val h = (ch / 6).coerceAtLeast(16)
        // 半径按缩略图宽度算，保证无论 Glide 解码成多大，观感上的模糊程度一致
        val r = (w / 18).coerceIn(3, 14)

        val small = Bitmap.createScaledBitmap(crop, w, h, true)
        if (crop !== toTransform && crop !== small) crop.recycle()

        val src = IntArray(w * h)
        small.getPixels(src, 0, w, 0, 0, w, h)
        if (small !== toTransform) small.recycle()

        val a = IntArray(w * h)
        val b = IntArray(w * h)
        // 横竖各两遍，边缘拉丝会明显减弱
        blurPass(src, a, w, h, r, true)
        blurPass(a, b, w, h, r, false)
        blurPass(b, a, w, h, r, true)
        blurPass(a, b, w, h, r, false)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(b, 0, w, 0, 0, w, h)
        // 这里宽高比已与目标一致，放大不会变形
        val scaled = Bitmap.createScaledBitmap(
            out, outWidth.coerceAtLeast(1), outHeight.coerceAtLeast(1), true
        )
        if (scaled !== out) out.recycle()
        return scaled
    }

    /** 单方向方框模糊，越界按边缘像素延展，避免四周发黑 */
    private fun blurPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val div = 2 * r + 1
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sa = 0; var sr = 0; var sg = 0; var sb = 0
                for (k in -r..r) {
                    val xx = if (horizontal) (x + k).coerceIn(0, w - 1) else x
                    val yy = if (horizontal) y else (y + k).coerceIn(0, h - 1)
                    val c = src[yy * w + xx]
                    sa += (c ushr 24) and 0xFF
                    sr += (c ushr 16) and 0xFF
                    sg += (c ushr 8) and 0xFF
                    sb += c and 0xFF
                }
                dst[y * w + x] = ((sa / div) shl 24) or ((sr / div) shl 16) or
                    ((sg / div) shl 8) or (sb / div)
            }
        }
    }

    override fun updateDiskCacheKey(digest: MessageDigest) {
        digest.update("dreamspace-blur-v4-$topKeep".toByteArray(Charsets.UTF_8))
    }

    override fun equals(other: Any?): Boolean = other is BlurTransform && other.topKeep == topKeep

    override fun hashCode(): Int = "dreamspace-blur-v4-$topKeep".hashCode()
}
