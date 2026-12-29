package com.dreamspace.app

import android.app.Application
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 应用入口：初始化网络层（加载持久化 Cookie + 导入 WebView 旧会话） */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 全 App 只保留日间配色，彻底关掉深色模式（含跟随系统）
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        installCrashLogger()
        Net.init(this)
        WatchHistory.init(this)
    }

    /**
     * 崩溃现场记录：主线程异常时把堆栈落到私有目录，下次启动可在「验证诊断」页看到。
     * 之前闪退只能靠猜，有了这个文件可以直接定位到具体类与行号。
     */
    private fun installCrashLogger() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val head = StringBuilder()
                    .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date()))
                    .append("  ").append(t.name).append('\n')
                    .append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL)
                    .append("  Android ").append(android.os.Build.VERSION.RELEASE)
                    .append("  v").append(BuildConfig.VERSION_NAME)
                    .append('\n').append(Log.getStackTraceString(e))
                File(filesDir, "last_crash.txt").writeText(head.toString())
            } catch (_: Throwable) {
                // 记录失败不能影响原有崩溃流程
            }
            prev?.uncaughtException(t, e)
        }
    }

    companion object {
        /** 读取上次崩溃现场（没有则返回空串） */
        fun lastCrash(app: Application): String = try {
            val f = File(app.filesDir, "last_crash.txt")
            if (f.exists()) f.readText().take(4000) else ""
        } catch (e: Exception) {
            ""
        }
    }
}
