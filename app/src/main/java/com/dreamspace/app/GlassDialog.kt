package com.dreamspace.app

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 统一玻璃卡片弹窗：全 App 的信息/选择类弹窗共用这一套外观，
 * 替换掉系统白框 AlertDialog 与半透明 PopupMenu（后者会和背景列表文字重叠）。
 */
object GlassDialog {

    /** 统一的弹窗外壳：透明窗口 + 玻璃卡片 + 约 82% 屏宽 */
    private fun shell(ctx: Context): Pair<Dialog, View> {
        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LayoutInflater.from(ctx).inflate(R.layout.dialog_glass, null)
        dlg.setContentView(box)
        dlg.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            val dm = ctx.resources.displayMetrics
            val w = (dm.widthPixels * 0.84f).toInt().coerceAtMost((420 * dm.density).toInt())
            setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        return dlg to box
    }

    /**
     * 信息弹窗（如「关于」）：标题 + 正文 + 单个「好的」按钮。
     */
    fun info(
        ctx: Context,
        title: String,
        message: String,
        positive: String = "好的"
    ): Dialog {
        val (dlg, box) = shell(ctx)
        box.findViewById<TextView>(R.id.gTitle).text = title
        box.findViewById<TextView>(R.id.gMessage).apply {
            text = message
            visibility = View.VISIBLE
        }
        box.findViewById<TextView>(R.id.gPositive).apply {
            text = positive
            setOnClickListener { dlg.dismiss() }
        }
        return dlg
    }

    /**
     * 单选弹窗（如「线路切换」）：标题 + 选项列表（单选圆点）+ 取消按钮。
     * 点选项即回调并关闭。
     */
    fun singleChoice(
        ctx: Context,
        title: String,
        items: List<String>,
        checkedIndex: Int,
        onPick: (Int) -> Unit
    ): Dialog {
        val (dlg, box) = shell(ctx)
        box.findViewById<TextView>(R.id.gTitle).text = title
        val listBox = box.findViewById<LinearLayout>(R.id.gOptions).apply { visibility = View.VISIBLE }

        items.forEachIndexed { idx, label ->
            val row = LayoutInflater.from(ctx).inflate(R.layout.item_dialog_option, listBox, false)
            val dot = row.findViewById<View>(R.id.optDot)
            row.findViewById<TextView>(R.id.optText).text = label
            dot.setBackgroundResource(
                if (idx == checkedIndex) R.drawable.radio_on else R.drawable.radio_off
            )
            row.setOnClickListener {
                dlg.dismiss()
                onPick(idx)
            }
            listBox.addView(row)
        }

        box.findViewById<TextView>(R.id.gNegative).apply {
            visibility = View.VISIBLE
            setOnClickListener { dlg.dismiss() }
        }
        box.findViewById<TextView>(R.id.gPositive).visibility = View.GONE
        return dlg
    }
}
