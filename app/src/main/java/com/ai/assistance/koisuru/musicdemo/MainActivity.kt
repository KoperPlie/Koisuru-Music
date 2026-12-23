package com.ai.assistance.koisuru.musicdemo

import android.os.Bundle
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.ai.assistance.koisuru.musicdemo.ui.QqOAuthActivity
import com.ai.assistance.koisuru.musicdemo.ui.MusicApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val controller = MusicController.get(this)
        if (intent.getBooleanExtra(QqOAuthActivity.EXTRA_OPEN_QQ_PLATFORM, false)) {
            controller.setPlatform(MusicPlatform.QQ)
        }
        setContent { MusicApp(controller) }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(QqOAuthActivity.EXTRA_OPEN_QQ_PLATFORM, false)) {
            MusicController.get(this).setPlatform(MusicPlatform.QQ)
        }
    }
}
