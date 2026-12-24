package com.ai.assistance.koisuru.musicdemo.diagnostics

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.AtomicFile
import android.view.ViewTreeObserver
import com.ai.assistance.koisuru.musicdemo.BuildConfig
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

internal data class MusicProcessExit(
    val timestampMillis: Long,
    val pid: Int,
    val processName: String,
    val reason: String,
    val description: String,
    val nativeTrace: Boolean,
    val trace: () -> InputStream?,
)

internal object MusicCrashReporter {
    const val RECOVERY_PROCESS_SUFFIX = ":crash_recovery"
    const val ACTION_SHOW_CRASH_LOGS = "com.ai.assistance.koisuru.musicdemo.SHOW_CRASH_LOGS"
    private val installed = AtomicBoolean(false)
    private val handlingCrash = AtomicBoolean(false)
    @Volatile private var phaseName = "application_attach"

    /** Installed before content providers or the ordinary application UI initialize. */
    fun install(context: Context) {
        if (isRecoveryProcess(context) || !installed.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (handlingCrash.compareAndSet(false, true)) {
                runCatching { writeCrash(context, thread, error) }
                openRecovery(context)
            }
            try {
                previous?.uncaughtException(thread, error)
            } finally {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
        }
        phase(context, "application_attached")
    }

    fun isRecoveryProcess(context: Context): Boolean =
        processName(context) == context.packageName + RECOVERY_PROCESS_SUFFIX

    fun phase(context: Context, name: String) {
        phaseName = name.take(120)
        runCatching {
            writeAtomic(context, "startup-phase.txt", "${System.currentTimeMillis()} pid=${Process.myPid()} phase=$phaseName\n")
        }
    }

    fun activityResumed(activity: Activity) {
        val view = activity.window.decorView
        val drawn = AtomicBoolean(false)
        val listener = object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                if (!drawn.compareAndSet(false, true)) return
                view.post {
                    if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnDrawListener(this)
                    phase(activity, "ui_ready")
                }
            }
        }
        view.viewTreeObserver.addOnDrawListener(listener)
        view.invalidate()
    }

    fun openRecovery(context: Context): Boolean = runCatching {
        context.startActivity(Intent(context, CrashRecoveryActivity::class.java).apply {
            action = ACTION_SHOW_CRASH_LOGS
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        })
        true
    }.getOrDefault(false)

    fun clearPending(context: Context) {
        AtomicFile(File(directory(context), "pending-crash")).delete()
        writeAtomic(context, "last-exit-seen", System.currentTimeMillis().toString())
    }

    fun pendingCrash(context: Context): Boolean =
        File(directory(context), "pending-crash").isFile

    fun prepareLaunch(context: Context) = phase(context, "launch_requested")

    fun contentReady(context: Context): Boolean =
        startupPhase(context).contains("phase=ui_ready")

    fun recordStartupFailure(context: Context, message: String) {
        writeAtomic(context, "last-crash.txt", environment(context) + "\n$message\n" + startupPhase(context))
        writeAtomic(context, "pending-crash", System.currentTimeMillis().toString())
    }

    fun systemExits(context: Context): List<MusicProcessExit> =
        if (Build.VERSION.SDK_INT >= 30) runCatching { Api30.systemExits(context) }.getOrDefault(emptyList())
        else emptyList()

    fun findNewSystemExit(context: Context): MusicProcessExit? {
        val marker = CrashReportText.read(File(directory(context), "last-exit-seen"), 128).trim().toLongOrNull() ?: 0L
        return systemExits(context).firstOrNull { it.timestampMillis > marker }
    }

    fun systemExitSummary(exits: List<MusicProcessExit>): String = buildString {
        if (exits.isEmpty()) append("系统暂未提供崩溃退出记录。\n")
        exits.forEach { exit ->
            append(exit.reason).append(" / ").append(CrashReportText.time(exit.timestampMillis)).append('\n')
            append("进程 ").append(exit.processName).append(" / PID ").append(exit.pid).append('\n')
            append(exit.description).append("\n\n")
        }
    }.let(CrashReportText::redact)

    fun crashText(context: Context): String = CrashReportText.read(File(directory(context), "last-crash.txt"), 100_000)

    fun environment(context: Context): String = buildString {
        append("Koisuru Music 崩溃报告\n")
        append("版本 ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
        append("时间 ").append(CrashReportText.time(System.currentTimeMillis())).append('\n')
        append("设备 ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" / Android ").append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT).append('\n')
        append("ABI ").append(Build.SUPPORTED_ABIS.joinToString()).append('\n')
        append("包名 ").append(context.packageName).append('\n')
    }

    fun startupPhase(context: Context): String = CrashReportText.read(File(directory(context), "startup-phase.txt"), 2_048)

    private fun writeCrash(context: Context, thread: Thread, error: Throwable) {
        val text = environment(context) + "线程 ${thread.name}\n阶段 $phaseName\n\n" + CrashReportText.throwable(error)
        writeAtomic(context, "last-crash.txt", CrashReportText.redact(text))
        writeAtomic(context, "pending-crash", System.currentTimeMillis().toString())
    }

    private fun directory(context: Context): File = File(context.noBackupFilesDir, "crash_reports")

    private fun writeAtomic(context: Context, name: String, text: String) {
        val directory = directory(context)
        check(directory.isDirectory || directory.mkdirs()) { "无法创建崩溃日志目录" }
        val file = AtomicFile(File(directory, name))
        val stream = file.startWrite()
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: Throwable) {
            file.failWrite(stream)
            throw error
        }
    }

    private fun processName(context: Context): String = runCatching {
        if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else File("/proc/self/cmdline").inputStream().use { input ->
            val bytes = ByteArray(256)
            val count = input.read(bytes).coerceAtLeast(0)
            String(bytes, 0, count, Charsets.UTF_8).substringBefore('\u0000')
        }
    }.getOrDefault(context.packageName)

    private object Api30 {
        fun systemExits(context: Context): List<MusicProcessExit> {
            val manager = context.getSystemService(ActivityManager::class.java)
            return manager.getHistoricalProcessExitReasons(context.packageName, 0, 20)
                .filter { it.processName == context.packageName && isFatal(it) }
                .sortedByDescending { it.timestamp }
                .take(6)
                .map { item ->
                    MusicProcessExit(
                        timestampMillis = item.timestamp,
                        pid = item.pid,
                        processName = item.processName,
                        reason = when (item.reason) {
                            ApplicationExitInfo.REASON_CRASH -> "Java 崩溃"
                            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native 崩溃"
                            ApplicationExitInfo.REASON_ANR -> "应用无响应（ANR）"
                            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "进程初始化失败"
                            else -> "异常信号 ${item.status}"
                        },
                        description = item.description.orEmpty().take(4_096),
                        nativeTrace = item.reason == ApplicationExitInfo.REASON_CRASH_NATIVE,
                        trace = { item.traceInputStream },
                    )
                }
        }

        private fun isFatal(exit: ApplicationExitInfo): Boolean = when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> true
            ApplicationExitInfo.REASON_SIGNALED -> exit.status in setOf(4, 6, 7, 8, 11)
            else -> false
        }
    }
}
