package com.ai.assistance.koisuru.musicdemo

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import com.ai.assistance.koisuru.musicdemo.ui.ListeningTogetherState
import com.ai.assistance.koisuru.musicdemo.ui.PlayerScreen

class PlayerPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = AndroidColor.TRANSPARENT
        window.navigationBarColor = AndroidColor.TRANSPARENT

        val albumArt = "android.resource://$packageName/${R.drawable.preview_album_art}"
        val first = Track(701L, "Superstar", "Jamelia", "Superstar", albumArt, 222_000L)
        val second = Track(702L, "夜航", "Koisuru", "夜色", albumArt, 198_000L)
        val state = MusicState(
            current = first,
            queue = listOf(first, second),
            queueIndex = 0,
            playing = true,
            playWhenReady = true,
            durationMs = first.durationMs,
            positionMs = 84_000L,
            likedIds = setOf(first.id),
            actualQuality = "无损",
            lyrics = listOf(
                LyricLine(0, 12_000, "月光落在安静的海面"),
                LyricLine(12_000, 26_000, "远处的灯火慢慢靠近"),
                LyricLine(26_000, 40_000, "风把心事带向云端"),
                LyricLine(40_000, 54_000, "今夜有你陪我听完"),
                LyricLine(54_000, 68_000, "星光沿着旋律闪烁"),
                LyricLine(68_000, 82_000, "两段旅程在此相逢"),
                LyricLine(82_000, 96_000, "让歌声停留在此刻"),
                LyricLine(96_000, 110_000, "沿着微光继续远行"),
            ),
        )
        val controller = MusicController.get(this)

        setContent {
            var lyricsVisible by rememberSaveable { mutableStateOf(true) }
            var connected by rememberSaveable { mutableStateOf(true) }
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xffffb3d3),
                background = Color(0xff282437),
                surface = Color(0xff282437),
                onSurface = Color.White,
            )) {
                PlayerScreen(
                    state = state,
                    controller = controller,
                    lyricsVisible = lyricsVisible,
                    onLyricsVisibleChange = { lyricsVisible = it },
                    onClose = { finish() },
                    onLogin = {},
                    onAddToPlaylist = {},
                    onTrackDetails = {},
                    onArtistDetails = {},
                    listeningTogether = ListeningTogetherState(
                        currentAvatar = "android.resource://$packageName/${R.drawable.preview_avatar_you}",
                        partnerAvatar = "android.resource://$packageName/${R.drawable.preview_avatar_partner}",
                        playing = state.playWhenReady,
                        accentColor = Color(0xffffb3d3),
                        connected = connected,
                    ),
                    onToggleListeningTogether = { connected = !connected },
                )
            }
        }
    }
}
