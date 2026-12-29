package com.dreamspace.app

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.app.Dialog
import android.media.AudioManager
import android.provider.Settings
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.ui.DefaultTimeBar

/** 原生播放器：ExoPlayer + HLS（m3u8 直链），支持集数/线路切换 */
class PlayerActivity : BaseActivity() {

    // 播放器页面锁定纯黑，状态栏始终浅色图标
    override val forceDarkSystemBars: Boolean = true

    /** 全屏播放：状态栏区域不铺色块，避免遮住画面顶部 */
    override fun statusFillColor(): Int? = null

    /** 播放页全屏：把状态栏/导航栏整体隐藏，退出时由基类恢复 */
    override fun applySystemBarsAppearance() {
        // 不调用 super：播放器不需要窗口内垫色，也不希望它把系统栏 show 回来
        val v = window.decorView
        @Suppress("DEPRECATION")
        v.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        val c = androidx.core.view.WindowCompat.getInsetsController(window, v)
        c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private var player: ExoPlayer? = null
    private lateinit var playerView: androidx.media3.ui.PlayerView
    private lateinit var topBar: View
    private lateinit var titleView: TextView
    private lateinit var lineBtn: TextView
    private lateinit var epBtn: TextView
    private lateinit var loading: ProgressBar
    private lateinit var errorBox: View
    private lateinit var errorText: TextView

    private var data: Site.PlayerData? = null
    private var lineIdx = 0
    private var epIdx = 0
    private var pid = ""

    // ---- 观看历史 / 断点续播 ----
    /** 首次播放要跳到的位置（毫秒），0 表示从头 */
    private var pendingSeek = 0L
    private var histTitle = ""
    private var histCover = ""
    private val saveHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val saveTick = object : Runnable {
        override fun run() {
            saveProgress()
            saveHandler.postDelayed(this, 5_000L)
        }
    }

    // ---- 手势调节：左半屏亮度 / 右半屏音量 ----
    private lateinit var hud: View
    private lateinit var hudLabel: TextView
    private lateinit var hudBar: ProgressBar
    private lateinit var hudValue: TextView
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    private var gestureMode = 0        // 0 未判定，1 亮度，2 音量
    private var gestureLocked = false  // 本次手势已判定交给控制层（横向或进度条区域）
    private var downX = 0f
    private var downY = 0f
    private var startBrightness = 0.5f
    private var startVolume = 0
    private var maxVolume = 1

    /** 全屏播放时 decorView 可能还没测量完，兜底用屏幕高度 */
    private val screenW: Int
        get() = window.decorView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    private val screenH: Int
        get() = window.decorView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

    companion object {
        fun start(ctx: android.content.Context, pid: String, ep: Int, startMs: Long = 0L) {
            ctx.startActivity(
                android.content.Intent(ctx, PlayerActivity::class.java)
                    .putExtra("pid", pid).putExtra("ep", ep).putExtra("startMs", startMs)
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playerView = findViewById(R.id.playerView)
        topBar = findViewById(R.id.playerTopBar)
        titleView = findViewById(R.id.playerTitle)
        lineBtn = findViewById(R.id.playerLine)
        epBtn = findViewById(R.id.playerEps)
        loading = findViewById(R.id.playerLoading)
        errorBox = findViewById(R.id.playerError)
        errorText = findViewById(R.id.playerErrorText)
        hud = findViewById(R.id.playerHud)
        hudLabel = findViewById(R.id.playerHudLabel)
        hudBar = findViewById(R.id.playerHudBar)
        hudValue = findViewById(R.id.playerHudValue)
        findViewById<View>(R.id.playerBack).setOnClickListener { finish() }
        lineBtn.setOnClickListener { showLineDialog() }
        epBtn.setOnClickListener { showEpDialog() }
        findViewById<View>(R.id.playerRetry).setOnClickListener {
            errorBox.visibility = View.GONE
            load()
        }

        pid = intent.getStringExtra("pid") ?: ""
        epIdx = (intent.getIntExtra("ep", 1) - 1).coerceAtLeast(0)
        pendingSeek = intent.getLongExtra("startMs", 0L).coerceAtLeast(0L)

        val factory = DefaultHttpDataSource.Factory()
            .setUserAgent(Net.UA)
            .setAllowCrossProtocolRedirects(true)
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(factory))
            .build()
        player = p
        playerView.player = p

        // 控制层样式与行为
        playerView.controllerShowTimeoutMs = 3500
        playerView.controllerHideOnTouch = true
        playerView.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.apply {
            setPlayedColor(0xFFF0C97E.toInt())
            setScrubberColor(0xFFFFE9C2.toInt())
            setBufferedColor(0x55FFFFFF)
            setUnplayedColor(0x33FFFFFF)
        }
        playerView.setControllerVisibilityListener(
            object : androidx.media3.ui.PlayerView.ControllerVisibilityListener {
                override fun onVisibilityChanged(visibility: Int) {
                    topBar.visibility = visibility
                }
            }
        )

        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                loading.visibility =
                    if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY) errorBox.visibility = View.GONE
            }

            override fun onPlayerError(error: PlaybackException) {
                loading.visibility = View.GONE
                errorText.text = "播放失败（${error.errorCodeName}）"
                errorBox.visibility = View.VISIBLE
            }
        })
        load()
    }

    /**
     * 手势：左半屏上下滑调亮度、右半屏上下滑调音量。
     * 只有明确判定为竖向滑动才接管，其余触摸原样交给控制层（点击显隐、拖动进度）。
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                gestureMode = 0
                gestureLocked = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (gestureMode == 0 && !gestureLocked) {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dy > touchSlop && dy > dx * 1.4f) {
                        // 控制层可见时，底部进度条区域的手势留给拖动进度
                        if (topBar.visibility == View.VISIBLE && downY > screenH - dp(110)) {
                            gestureLocked = true
                        } else {
                            beginGesture(ev)
                        }
                    } else if (dx > touchSlop && dx > dy * 1.4f) {
                        gestureLocked = true
                    }
                }
                if (gestureMode != 0) {
                    updateGesture(ev)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (gestureMode != 0) {
                    endGesture()
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun beginGesture(ev: MotionEvent) {
        // 给控制层补一个 CANCEL，避免它把这次滑动当成点击/拖动
        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
        super.dispatchTouchEvent(cancel)
        cancel.recycle()

        gestureMode = if (downX < screenW / 2f) 1 else 2
        if (gestureMode == 1) {
            startBrightness = currentBrightness()
            hudBar.max = 100
            hudBar.progress = (startBrightness * 100).roundToInt()
            hudLabel.text = "亮度"
            hudValue.text = "${(startBrightness * 100).roundToInt()}%"
        } else {
            maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            hudBar.max = maxVolume
            hudBar.progress = startVolume
            hudLabel.text = "音量"
            hudValue.text = "${(startVolume * 100f / maxVolume).roundToInt()}%"
        }
        hud.animate().cancel()
        hud.alpha = 1f
        hud.visibility = View.VISIBLE
    }

    private fun updateGesture(ev: MotionEvent) {
        // 上滑为正：滑过约 0.85 个屏幕高度即从 0 到满
        val ratio = (downY - ev.y) / (screenH * 0.85f)
        if (gestureMode == 1) {
            val b = (startBrightness + ratio).coerceIn(0.03f, 1f)
            val lp = window.attributes
            lp.screenBrightness = b
            window.attributes = lp
            val p = (b * 100).roundToInt()
            hudBar.progress = p
            hudValue.text = "$p%"
        } else {
            val v = (startVolume + ratio * maxVolume).roundToInt().coerceIn(0, maxVolume)
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
            } catch (e: Exception) {
            }
            hudBar.progress = v
            hudValue.text = "${(v * 100f / maxVolume).roundToInt()}%"
        }
    }

    private fun endGesture() {
        gestureMode = 0
        hud.animate().alpha(0f).setDuration(180).withEndAction {
            hud.visibility = View.GONE
            hud.alpha = 1f
        }.start()
    }

    /** 当前亮度：优先窗口覆盖值，否则读系统亮度（0~255） */
    private fun currentBrightness(): Float {
        val w = window.attributes.screenBrightness
        if (w > 0f) return w
        val sys = try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (e: Exception) {
            -1
        }
        return if (sys in 1..255) sys / 255f else 0.5f
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun load() {
        if (pid.isEmpty()) { Toast.makeText(this, "缺少播放参数", Toast.LENGTH_SHORT).show(); finish(); return }
        loading.visibility = View.VISIBLE
        titleView.text = "加载中…"
        lifecycleScope.launch {
            try {
                val pd = withContext(Dispatchers.IO) { Site.play(pid, epIdx + 1) }
                data = pd
                // 当前线路
                val pls = pd.playlist
                lineIdx = 0
                for (k in 0 until pls.length()) {
                    if (pls.getJSONObject(k).optString("i") == pid) { lineIdx = k; break }
                }
                epIdx = pd.page.coerceIn(0, (pd.epCount(lineIdx) - 1).coerceAtLeast(0))
                titleView.text = pd.title
                histTitle = pd.title
                histCover = if (pd.bid.isNotEmpty()) Site.img(pd.dir, pd.bid, 384) else ""
                lineBtn.text = pd.lineName(lineIdx).ifEmpty { "线路" }
                epBtn.text = if (pd.epCount(lineIdx) > 1) "第${epIdx + 1}集" else "全一集"
                play(pd.url)
            } catch (e: Exception) {
                loading.visibility = View.GONE
                errorText.text = "加载失败：${e.message}"
                errorBox.visibility = View.VISIBLE
            }
        }
    }

    private fun play(url: String) {
        val p = player ?: return
        if (url.isEmpty()) {
            loading.visibility = View.GONE
            errorText.text = "没有可播放的视频地址"
            errorBox.visibility = View.VISIBLE
            return
        }
        val mediaSource = HlsMediaSource.Factory(DefaultHttpDataSource.Factory()
            .setUserAgent(Net.UA).setAllowCrossProtocolRedirects(true))
            .createMediaSource(MediaItem.fromUri(url))
        // 带起始位置交给 ExoPlayer：历史进来直接落到上次看到的地方，切集时 pendingSeek 已归零
        p.setMediaSource(mediaSource, pendingSeek)
        pendingSeek = 0L
        p.prepare()
        p.playWhenReady = true
    }

    /**
     * 把当前进度写进观看历史。
     * 刚开头（<5 秒）不覆盖旧断点；临近结尾（最后 15 秒）记为「已看完」，下次从头播。
     */
    private fun saveProgress() {
        val p = player ?: return
        if (histTitle.isEmpty()) return
        val pos = p.currentPosition
        val dur = p.duration
        if (pos <= 0 || dur <= 0) return
        if (pos < 5_000) return
        val ep = epIdx + 1
        val finalPos = if (pos > dur - 15_000) 0L else pos
        WatchHistory.save(
            WatchHistory.Entry(
                pid = pid,
                ep = ep,
                title = histTitle,
                cover = histCover,
                pos = finalPos,
                dur = dur,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /** 居中卡片式弹窗（横屏完整显示，内容超高自动滚动） */
    private fun openCenterDialog(title: String, cols: Int, count: Int): Pair<Dialog, RecyclerView> {
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = layoutInflater.inflate(R.layout.dialog_center, null)
        box.findViewById<TextView>(R.id.dialogTitle).text = title
        val rv = box.findViewById<RecyclerView>(R.id.epGrid)
        rv.layoutManager = GridLayoutManager(this, cols)
        val dm = resources.displayMetrics
        // 行高约 46dp（item 高 + 间距），限制在屏幕高度一半以内
        val rows = (count + cols - 1) / cols
        val contentH = (rows * 46 * dm.density + (16 * dm.density)).toInt()
        rv.layoutParams = rv.layoutParams.apply {
            height = contentH.coerceAtMost((dm.heightPixels * 0.52f).toInt())
        }
        dlg.setContentView(box)
        dlg.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            val wpx = ((dm.widthPixels * 0.72f).toInt())
                .coerceAtMost((430 * dm.density).toInt())
            setLayout(wpx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        return dlg to rv
    }

    private fun showEpDialog() {
        val pd = data ?: return
        val names = (0 until pd.epCount(lineIdx)).map { pd.epName(lineIdx, it) }
        if (names.isEmpty()) { Toast.makeText(this, "该线路无集数信息", Toast.LENGTH_SHORT).show(); return }
        val (dlg, rv) = openCenterDialog("选集（${pd.lineName(lineIdx)}）", 4, names.size)
        rv.adapter = EpAdapter(names, epIdx) { idx ->
            dlg.dismiss()
            if (idx != epIdx) {
                pid = pd.lineId(lineIdx)
                epIdx = idx
                playEp(pid, idx + 1)
            }
        }
        dlg.show()
    }

    private fun showLineDialog() {
        val pd = data ?: return
        val names = (0 until pd.playlist.length()).map { pd.lineName(it) }
        if (names.isEmpty()) return
        val (dlg, rv) = openCenterDialog("选择线路", 2, names.size)
        rv.adapter = LineAdapter(names, lineIdx) { idx ->
            dlg.dismiss()
            if (idx != lineIdx) {
                lineIdx = idx
                pid = pd.lineId(idx)
                epIdx = epIdx.coerceAtMost(pd.epCount(idx) - 1)
                lineBtn.text = pd.lineName(idx)
                playEp(pid, epIdx + 1)
            }
        }
        dlg.show()
    }

    private fun playEp(newPid: String, ep1based: Int) {
        pendingSeek = 0L
        epBtn.text = if (ep1based > 1) "第${ep1based}集" else "全一集"
        loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val pd = withContext(Dispatchers.IO) { Site.play(newPid, ep1based) }
                data = pd
                if (pd.title.isNotEmpty()) histTitle = pd.title
                if (pd.bid.isNotEmpty()) histCover = Site.img(pd.dir, pd.bid, 384)
                epIdx = pd.page.coerceIn(0, (pd.epCount(lineIdx) - 1).coerceAtLeast(0))
                play(pd.url)
            } catch (e: Exception) {
                loading.visibility = View.GONE
                Toast.makeText(this@PlayerActivity, "切集失败：${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // 播放中每 5 秒落一次进度，退出/被杀最多丢 5 秒
        saveHandler.removeCallbacks(saveTick)
        saveHandler.postDelayed(saveTick, 5_000L)
    }

    override fun onStop() {
        saveHandler.removeCallbacks(saveTick)
        saveProgress()
        super.onStop()
        player?.playWhenReady = false
    }

    override fun onDestroy() {
        saveHandler.removeCallbacks(saveTick)
        saveProgress()
        playerView.player = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
