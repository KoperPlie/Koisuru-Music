package com.ai.assistance.koisuru.musicdemo

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.ai.assistance.koisuru.musicdemo.ui.MusicApp
import com.ai.assistance.koisuru.musicdemo.diagnostics.MusicCrashReporter
import java.util.UUID

/** A separate host entry keeps the launcher activity's navigation and playback unchanged. */
class MusicPluginActivity : ComponentActivity() {
    private var navigationSession: String? = null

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
        if (MusicCrashReporter.pendingCrash(this) || MusicCrashReporter.findNewSystemExit(this) != null) {
            if (MusicCrashReporter.openRecovery(this)) {
                finish()
                return
            }
        }
        MusicCrashReporter.phase(this, "music_plugin_initializing")
        setResult(
            RESULT_OK,
            Intent().putExtra(MusicPluginContract.EXTRA_PROTOCOL_VERSION, MusicPluginContract.PROTOCOL_VERSION),
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val session = savedInstanceState?.getString(MusicPluginContract.EXTRA_NAVIGATION_SESSION)
            ?: UUID.randomUUID().toString()
        navigationSession = session
        MusicPluginNavigation.register(this, session)
        val controller = MusicController.get(this)
        val invitation = intent.getStringExtra(MusicInvitationContract.EXTRA_INVITATION)?.let { payload ->
            try {
                MusicInvitationJsonCodec.decode(payload).takeIf { it.companionId.isNotBlank() }
            } catch (_: Exception) {
                Toast.makeText(this, "邀请中的歌曲信息无效", Toast.LENGTH_SHORT).show()
                null
            }
        }
        setContent { MusicApp(controller, initialInvitation = invitation) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (MusicPluginContract.acceptsReturn(
                intent.action,
                intent.getStringExtra(MusicPluginContract.EXTRA_NAVIGATION_SESSION),
                navigationSession,
            )) {
            MusicController.get(this).setPlatform(MusicPlatform.QQ)
        }
        // Keep the original host intent so recreation still verifies the original plugin request.
    }

    internal fun returnFromQq(session: String): Boolean {
        if (isFinishing || isDestroyed || session != navigationSession) return false
        return try {
            // This activity's token places the request in its existing host task.
            startActivity(Intent(this, MusicPluginActivity::class.java)
                .setAction(MusicPluginContract.ACTION_RETURN_FROM_QQ)
                .putExtra(MusicPluginContract.EXTRA_NAVIGATION_SESSION, session)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(MusicPluginContract.EXTRA_NAVIGATION_SESSION, navigationSession)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        navigationSession?.let { MusicPluginNavigation.unregister(this, it) }
        super.onDestroy()
    }
}
