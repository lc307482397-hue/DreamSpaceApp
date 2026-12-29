package com.dreamspace.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * 浮·玻璃浮岛（floating-bottom-nav Basic Tab Bar）：选中项玻璃胶囊高亮。
 * 本体只负责绘制，位置由 MainActivity 用 translationX 追踪选中 Tab；
 * 动效性格 Smooth：300ms ease-out 滑动（motion-design 参数表）。
 */
class GlassPillView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#B7D0FA")
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillRect = RectF()
    private val highlightRect = RectF()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val density = resources.displayMetrics.density
        pillRect.set(3f * density, 6f * density, w - 3f * density, h - 6f * density)
        bodyPaint.shader = LinearGradient(
            0f, pillRect.top, 0f, pillRect.bottom,
            Color.parseColor("#F2EAF3FF"),
            Color.parseColor("#D9C9DEFF"),
            Shader.TileMode.CLAMP
        )
        highlightRect.set(
            pillRect.left + pillRect.width() * 0.16f,
            pillRect.top + 2f * density,
            pillRect.right - pillRect.width() * 0.16f,
            pillRect.top + pillRect.height() * 0.40f
        )
        highlightPaint.shader = RadialGradient(
            highlightRect.centerX(), highlightRect.top,
            highlightRect.width() * 0.55f,
            Color.parseColor("#B3FFFFFF"),
            Color.parseColor("#00FFFFFF"),
            Shader.TileMode.CLAMP
        )
        rimPaint.strokeWidth = 1f * density
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = pillRect.height() / 2f
        canvas.drawRoundRect(pillRect, radius, radius, bodyPaint)
        canvas.drawOval(highlightRect, highlightPaint)
        canvas.drawRoundRect(pillRect, radius, radius, rimPaint)
    }
}
