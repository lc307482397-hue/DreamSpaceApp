package com.dreamspace.app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 我的：昵称、收藏入口、线路切换、网页模式、退出登录 */
class MineFragment : Fragment() {

    private lateinit var nickText: TextView
    private var firstResume = true

    override fun onResume() {
        super.onResume()
        // 从网页登录/退出返回时刷新昵称（Tab 用 hide/show，切 Tab 不会触发这里）
        if (firstResume) { firstResume = false; return }
        if (::nickText.isInitialized) loadNick()
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_mine, container, false)

    override fun onViewCreated(v: View, savedInstanceState: Bundle?) {
        // 顶部让出状态栏高度（container 不再统一加 padding，避免切 Tab 时内容跳动）
        v.setPadding(0, (activity as? MainActivity)?.statusBarHeight ?: 0, 0, 0)
        nickText = v.findViewById(R.id.mineNick)
        loadNick()

        v.findViewById<View>(R.id.rowFavorite).setOnClickListener {
            activity?.let { it.startActivity(android.content.Intent(it, FavoriteActivity::class.java)) }
        }
        v.findViewById<View>(R.id.rowHistory).setOnClickListener {
            activity?.let { it.startActivity(android.content.Intent(it, HistoryActivity::class.java)) }
        }
        v.findViewById<View>(R.id.rowWeb).setOnClickListener {
            activity?.let { it.startActivity(WebActivity.intent(it, Net.base)) }
        }
        v.findViewById<View>(R.id.rowMirror).setOnClickListener {
            (activity as? MainActivity)?.showMirrorMenu(v.findViewById(R.id.rowMirror))
        }
        v.findViewById<View>(R.id.rowRelogin).setOnClickListener {
            MainActivity.relogin(requireContext())
        }
        v.findViewById<View>(R.id.rowDiag).setOnClickListener {
            activity?.let { it.startActivity(android.content.Intent(it, DiagActivity::class.java)) }
        }
        v.findViewById<View>(R.id.rowUpdate).setOnClickListener {
            activity?.let { it.startActivity(UpdateActivity.intent(it)) }
        }
        v.findViewById<View>(R.id.rowLogout).setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("退出登录")
                .setMessage("确定退出当前账号吗？")
                .setPositiveButton("退出") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) { Net.logout() }
                        Toast.makeText(context, "已退出登录", Toast.LENGTH_SHORT).show()
                        activity?.recreate()
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }
        v.findViewById<View>(R.id.rowAbout).setOnClickListener {
            GlassDialog.info(
                requireContext(),
                "关于",
                "影梦 App v${BuildConfig.VERSION_NAME}（纯原生版）\n\n" +
                "原生实现：安全验证、登录、首页、影库分类筛选、搜索（结果+联想+历史）、详情（磁力/网盘/在线）、ExoPlayer 原生播放（左半屏上下滑调亮度、右半屏调音量）、收藏管理、4 线路切换、检查更新。\n\n" +
                "「网页模式」可访问全部未原生化的功能（解析/科学/发帖/账号设置等）。"
            ).show()
        }
    }

    private fun loadNick() {
        val cached = activity?.getPreferences(android.content.Context.MODE_PRIVATE)?.getString("nick", "")
        nickText.text = cached?.takeIf { it.isNotEmpty() } ?: "加载中…"
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val n = withContext(Dispatchers.IO) { Site.nickname() }
                nickText.text = n.ifEmpty { "未登录" }
                if (n.isNotEmpty()) {
                    activity?.getPreferences(android.content.Context.MODE_PRIVATE)
                        ?.edit()?.putString("nick", n)?.apply()
                }
            } catch (e: Exception) {
                nickText.text = "未登录"
            }
        }
    }
}
