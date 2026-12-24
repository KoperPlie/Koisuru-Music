package com.ai.assistance.koisuru.musicdemo.diagnostics

import android.app.Activity
import android.app.ActivityManager
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import com.ai.assistance.koisuru.musicdemo.BuildConfig
import com.ai.assistance.koisuru.musicdemo.MainActivity
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A native, independent launcher and report page that survives failure of the music process. */
class CrashRecoveryActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "music-crash-recovery").apply { isDaemon = true }
    }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var share: Button
    private lateinit var retry: Button
    private var exits = emptyList<MusicProcessExit>()
    private var exporting = false
    private var generation = 0
    private var monitoring = false
    private var launchedAt = 0L

    private val poll = object : Runnable {
        override fun run() {
            if (!monitoring || isFinishing || isDestroyed) return
            val token = generation
            worker.execute {
                val failed = MusicCrashReporter.pendingCrash(this@CrashRecoveryActivity) ||
                    MusicCrashReporter.findNewSystemExit(this@CrashRecoveryActivity) != null
                val ready = MusicCrashReporter.contentReady(this@CrashRecoveryActivity)
                val timedOut = SystemClock.uptimeMillis() - launchedAt > 30_000L
                onUi(token) {
                    when {
                        failed -> MusicCrashReporter.openRecovery(this@CrashRecoveryActivity)
                        ready -> finishAndRemoveTask()
                        timedOut -> {
                            runCatching {
                                MusicCrashReporter.recordStartupFailure(this@CrashRecoveryActivity, "主界面在 30 秒内未完成首次绘制")
                            }
                            MusicCrashReporter.openRecovery(this@CrashRecoveryActivity)
                        }
                        else -> handler.postDelayed(this, 500)
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        if (savedInstanceState?.getBoolean("show_logs") == true) {
            intent.action = MusicCrashReporter.ACTION_SHOW_CRASH_LOGS
        }
        route()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        route()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("show_logs", intent.action == MusicCrashReporter.ACTION_SHOW_CRASH_LOGS)
        super.onSaveInstanceState(outState)
    }

    private fun route() {
        generation += 1
        monitoring = false
        handler.removeCallbacks(poll)
        if (intent.action == MusicCrashReporter.ACTION_SHOW_CRASH_LOGS) {
            showLogs()
            return
        }
        val token = generation
        worker.execute {
            val failed = MusicCrashReporter.pendingCrash(this) || MusicCrashReporter.findNewSystemExit(this) != null
            onUi(token) {
                if (failed) showLogs() else launchMain(restart = false)
            }
        }
    }

    private fun showLogs() {
        intent.action = MusicCrashReporter.ACTION_SHOW_CRASH_LOGS
        monitoring = false
        handler.removeCallbacks(poll)
        share.isEnabled = true
        status.text = "应用发生异常，可以将故障日志分享给开发者。"
        val token = generation
        worker.execute {
            exits = MusicCrashReporter.systemExits(this)
            val report = buildString {
                append(MusicCrashReporter.environment(this@CrashRecoveryActivity)).append('\n')
                append(MusicCrashReporter.crashText(this@CrashRecoveryActivity)).append('\n')
                append(MusicCrashReporter.startupPhase(this@CrashRecoveryActivity)).append('\n')
                append(MusicCrashReporter.systemExitSummary(exits))
            }
            onUi(token) { details.text = report }
        }
    }

    private fun launchMain(restart: Boolean) {
        generation += 1
        val token = generation
        status.text = "正在启动 Koisuru Music…"
        retry.isEnabled = false
        worker.execute {
            val result = runCatching {
                if (restart) {
                    val manager = getSystemService(ActivityManager::class.java)
                    manager.runningAppProcesses.orEmpty()
                        .filter { it.processName == packageName && it.uid == Process.myUid() }
                        .forEach { Process.killProcess(it.pid) }
                    MusicCrashReporter.clearPending(this)
                }
                MusicCrashReporter.prepareLaunch(this)
            }
            onUi(token) {
                retry.isEnabled = true
                result.onSuccess {
                    runCatching {
                        val mainIntent = if (BuildConfig.BUILD_TYPE == "preview") {
                            checkNotNull(packageManager.getLaunchIntentForPackage(packageName))
                        } else Intent(this, MainActivity::class.java)
                        startActivity(mainIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                        monitoring = true
                        launchedAt = SystemClock.uptimeMillis()
                        handler.postDelayed(poll, 500)
                    }.onFailure { error ->
                        details.text = CrashReportText.throwable(error)
                        status.text = "打开主界面失败，可分享故障日志。"
                        share.isEnabled = true
                    }
                }.onFailure { error ->
                    details.text = CrashReportText.throwable(error)
                    status.text = "重新启动失败，可分享现有故障日志。"
                    share.isEnabled = true
                }
            }
        }
    }

    private fun exportAndShare() {
        if (exporting) return
        exporting = true
        share.isEnabled = false
        retry.isEnabled = false
        status.text = "正在整理崩溃日志…"
        worker.execute {
            val result = runCatching { exportReport() }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                exporting = false
                share.isEnabled = true
                retry.isEnabled = true
                result.onSuccess { file ->
                    runCatching { shareReport(file) }.onFailure { error ->
                        status.text = "打开分享界面失败 ${error.message.orEmpty().take(180)}"
                    }
                }.onFailure { error ->
                    status.text = "日志整理失败 ${error.message.orEmpty().take(180)}"
                }
            }
        }
    }

    private fun exportReport(): File {
        val directory = File(cacheDir, "crash_reports")
        check(directory.isDirectory || directory.mkdirs()) { "无法创建日志导出目录" }
        directory.listFiles().orEmpty().filter {
            it.extension == "zip" && System.currentTimeMillis() - it.lastModified() > TimeUnit.DAYS.toMillis(7)
        }.forEach { it.delete() }
        val file = File.createTempFile("Koisuru-Music-crash-", ".zip", directory)
        try {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                addText(zip, "crash.txt", MusicCrashReporter.crashText(this))
                addText(zip, "device.txt", MusicCrashReporter.environment(this))
                addText(zip, "startup-phase.txt", MusicCrashReporter.startupPhase(this))
                val systemExits = MusicCrashReporter.systemExits(this)
                addText(zip, "system-exits.txt", MusicCrashReporter.systemExitSummary(systemExits))
                systemExits.take(3).forEachIndexed { index, exit ->
                    runCatching {
                        exit.trace()?.use { input ->
                            val bytes = ByteArray(1_048_576)
                            var length = 0
                            while (length < bytes.size) {
                                val count = input.read(bytes, length, bytes.size - length)
                                if (count < 0) break
                                length += count
                            }
                            val name = "exit-${index + 1}-${exit.pid}"
                            if (exit.nativeTrace) {
                                zip.putNextEntry(ZipEntry("$name.pb"))
                                zip.write(bytes, 0, length)
                                zip.closeEntry()
                            } else {
                                addText(zip, "$name.txt", String(bytes, 0, length, Charsets.UTF_8))
                            }
                        }
                    }.onFailure { error -> addText(zip, "exit-${index + 1}-read-error.txt", error.toString()) }
                }
                addText(zip, "logcat.txt", readLogcat(directory))
            }
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
        return file
    }

    private fun readLogcat(directory: File): String {
        val output = File.createTempFile("logcat-", ".txt", directory)
        return try {
            val process = ProcessBuilder("/system/bin/logcat", "-d", "-v", "threadtime",
                "--uid=${Process.myUid()}", "-b", "main", "-b", "system", "-b", "crash", "-t", "600")
                .redirectErrorStream(true).redirectOutput(output).start()
            try {
                if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
                CrashReportText.read(output, 180_000)
            } finally {
                process.destroy()
            }
        } catch (error: Exception) {
            "logcat 读取失败 ${error.javaClass.simpleName}"
        } finally {
            output.delete()
        }
    }

    private fun addText(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(CrashReportText.redact(content).toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun shareReport(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.crashlogs", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_SUBJECT, "Koisuru Music 崩溃日志 ${BuildConfig.VERSION_NAME}")
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("Koisuru Music 崩溃日志", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        status.text = "日志已整理，请选择分享目标。"
        startActivity(Intent.createChooser(intent, "分享崩溃日志到…"))
    }

    @Suppress("DEPRECATION")
    private fun buildScreen() {
        val background = Color.rgb(245, 247, 248)
        val primary = Color.rgb(45, 68, 78)
        window.statusBarColor = background
        window.navigationBarColor = background
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(background)
            setPadding(dp(20), dp(20), dp(20), dp(16))
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(dp(20) + insets.systemWindowInsetLeft, dp(16) + insets.systemWindowInsetTop,
                    dp(20) + insets.systemWindowInsetRight, dp(16) + insets.systemWindowInsetBottom)
                insets
            }
        }
        fun text(value: String, size: Float, bold: Boolean = false) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(primary)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(8))
        }
        fun button(value: String, action: () -> Unit) = Button(this).apply {
            text = value
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener { action() }
        }
        root.addView(text("Koisuru Music 崩溃日志", 24f, true))
        root.addView(text("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", 12f))
        status = text("正在检查启动状态…", 15f, true)
        root.addView(status)
        share = button("一键分享日志", ::exportAndShare).apply { isEnabled = false }
        root.addView(share)
        retry = button("重新启动 Koisuru Music") { launchMain(restart = true) }
        root.addView(retry)
        root.addView(text("日志保存在本机，点击分享后由你选择接收应用。", 12f))
        details = text("", 12f).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        root.addView(ScrollView(this).apply { addView(details) }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f,
        ))
        root.addView(button("关闭", ::finishAndRemoveTask))
        setContentView(root)
        root.requestApplyInsets()
    }

    private fun onUi(token: Int, action: () -> Unit) {
        handler.post { if (token == generation && !isFinishing && !isDestroyed) action() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onDestroy() {
        monitoring = false
        handler.removeCallbacksAndMessages(null)
        worker.shutdown()
        super.onDestroy()
    }
}
