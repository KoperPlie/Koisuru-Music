package com.ai.assistance.koisuru.musicdemo

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.ai.assistance.koisuru.musicdemo.ui.MusicApp

/** A separate host entry keeps the launcher activity's navigation and playback unchanged. */
class MusicPluginActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val supported = MusicPluginContract.accepts(
            action = intent.action,
            protocolVersion = intent.getIntExtra(MusicPluginContract.EXTRA_PROTOCOL_VERSION, -1),
            callingPackage = callingPackage,
        )
        if (!supported) {
            Toast.makeText(this, "请从 Koisuru 聊天页打开音乐插件", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        setResult(
            RESULT_OK,
            Intent().putExtra(MusicPluginContract.EXTRA_PROTOCOL_VERSION, MusicPluginContract.PROTOCOL_VERSION),
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val controller = MusicController.get(this)
        setContent { MusicApp(controller, onReturnToHost = ::finish) }
    }
}
