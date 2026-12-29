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
 * 10 墨滴相连 LIQUID + 浮·基础胶囊（一号技能组合）：
 * 选中底色像墨滴一样拉伸成液桥再收拢，宽度/位置由 MainActivity 两段动画驱动；
 * 活泼性格：ease-out-back 过冲 + 拉伸时压扁（squash-stretch）。
 */
class LiquidPillView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#8FB8F5")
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
        pillRect.set(2f * density, 6f * density, w - 2f * density, h - 6f * density)
        bodyPaint.shader = LinearGradient(
            0f, pillRect.top, 0f, pillRect.bottom,
            Color.parseColor("#FFD6E7FF"),
            Color.parseColor("#FFA9CCF5"),
            Shader.TileMode.CLAMP
        )
        highlightRect.set(
            pillRect.left + pillRect.width() * 0.18f,
            pillRect.top + 2f * density,
            pillRect.right - pillRect.width() * 0.18f,
            pillRect.top + pillRect.height() * 0.42f
        )
        highlightPaint.shader = RadialGradient(
            highlightRect.centerX(), highlightRect.top,
            highlightRect.width() * 0.55f,
            Color.parseColor("#CCFFFFFF"),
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
