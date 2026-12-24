package com.ai.assistance.koisuru.musicdemo

import android.os.Bundle
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.ai.assistance.koisuru.musicdemo.ui.QqOAuthActivity
import com.ai.assistance.koisuru.musicdemo.ui.MusicApp
import com.ai.assistance.koisuru.musicdemo.diagnostics.MusicCrashReporter

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val previousExit = MusicCrashReporter.findNewSystemExit(this)
        if (MusicCrashReporter.pendingCrash(this) || previousExit != null) {
            MusicCrashReporter.openRecovery(this)
            finish()
            return
        }
        MusicCrashReporter.phase(this, "main_activity_create")
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        MusicCrashReporter.phase(this, "music_controller_initializing")
        val controller = MusicController.get(this)
        if (intent.getBooleanExtra(QqOAuthActivity.EXTRA_OPEN_QQ_PLATFORM, false)) {
            controller.setPlatform(MusicPlatform.QQ)
        }
        MusicCrashReporter.phase(this, "music_ui_composing")
        setContent { MusicApp(controller) }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        MusicCrashReporter.activityResumed(this)
        if (intent.getBooleanExtra(QqOAuthActivity.EXTRA_OPEN_QQ_PLATFORM, false)) {
            MusicController.get(this).setPlatform(MusicPlatform.QQ)
        }
    }
}
