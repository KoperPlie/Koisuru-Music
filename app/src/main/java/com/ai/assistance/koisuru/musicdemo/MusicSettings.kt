package com.ai.assistance.koisuru.musicdemo

import android.content.Context

enum class NotificationLyricPosition(val label: String) {
    TITLE("歌曲名位置"),
    ARTIST("歌手位置"),
    BILINGUAL("原文和翻译"),
}

enum class NotificationLyricMode {
    MAIN_ONLY,
    LYRICS_ONLY,
    MAIN_AND_LYRICS,
}

enum class NotificationLyricTranslationOrder(val label: String) {
    ORIGINAL_TITLE("歌名行显示原文，歌手行显示翻译"),
    TRANSLATION_TITLE("歌名行显示翻译，歌手行显示原文"),
}

internal const val INTERLUDE_NOTE = "♪"

/** The preview, Android media session and notification use the same two lines. */
internal fun notificationLines(
    title: String,
    artist: String,
    lyric: String?,
    translation: String? = null,
    position: NotificationLyricPosition = NotificationLyricPosition.TITLE,
    mode: NotificationLyricMode = NotificationLyricMode.MAIN_AND_LYRICS,
    translationOrder: NotificationLyricTranslationOrder = NotificationLyricTranslationOrder.ORIGINAL_TITLE,
): Pair<String, String> {
    if (lyric == null) return title to artist
    if (position == NotificationLyricPosition.BILINGUAL) {
        val original = lyric.trim()
        if (lyric != INTERLUDE_NOTE && !translation.isNullOrBlank()) {
            val translated = translation.trim()
            return if (translationOrder == NotificationLyricTranslationOrder.ORIGINAL_TITLE) {
                original to translated
            } else {
                translated to original
            }
        }
        return original to artist
    }
    if (mode == NotificationLyricMode.MAIN_ONLY) return title to artist
    val main = if (position == NotificationLyricPosition.TITLE) title else artist
    val line = if (mode == NotificationLyricMode.MAIN_AND_LYRICS && lyric != INTERLUDE_NOTE) {
        "$main · $lyric"
    } else {
        lyric
    }
    return if (position == NotificationLyricPosition.TITLE) line to artist else title to line
}

data class MusicSettings(
    val notificationLyricPosition: NotificationLyricPosition = NotificationLyricPosition.TITLE,
    val notificationLyricMode: NotificationLyricMode = NotificationLyricMode.MAIN_AND_LYRICS,
    val notificationLyricTranslationOrder: NotificationLyricTranslationOrder = NotificationLyricTranslationOrder.ORIGINAL_TITLE,
    val darkMode: Boolean = false,
    val backgroundUri: String? = null,
    val accentIndex: Int = 0,
    val followWallpaper: Boolean = false,
    val accentTone: Int = 0,
    val appDpiScale: Float = 1f,
    val lyricFontSizeSp: Float = 31f,
    val listeningChatFontSizeSp: Float = 15f,
    val listeningChatBubbleScale: Float = 1f,
    val allowOtherAppsAudio: Boolean = true,
    val gaplessPlayback: Boolean = true,
)

/** Small local-only preferences. A custom background URI is persisted by the document picker. */
class MusicSettingsStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("music_ui_settings", Context.MODE_PRIVATE)

    fun load(): MusicSettings = MusicSettings(
        notificationLyricPosition = NotificationLyricPosition.entries.getOrElse(
            preferences.getInt("lyric_position", 0),
        ) { NotificationLyricPosition.TITLE },
        notificationLyricMode = NotificationLyricMode.entries.getOrElse(preferences.getInt("lyric_mode", 2)) {
            NotificationLyricMode.MAIN_AND_LYRICS
        },
        notificationLyricTranslationOrder = NotificationLyricTranslationOrder.entries.getOrElse(
            preferences.getInt("lyric_translation_order", 0),
        ) { NotificationLyricTranslationOrder.ORIGINAL_TITLE },
        darkMode = preferences.getBoolean("dark_mode", false),
        backgroundUri = preferences.getString("background_uri", null),
        accentIndex = preferences.getInt("accent_index", 0).coerceIn(0, 4),
        followWallpaper = preferences.getBoolean("follow_wallpaper", false),
        accentTone = preferences.getInt("accent_tone", 0).coerceIn(-100, 100),
        appDpiScale = preferences.getFloat("app_dpi_scale", 1f).coerceIn(0.8f, 1.3f),
        lyricFontSizeSp = preferences.getFloat("lyric_font_size_sp", 31f).coerceIn(20f, 44f),
        listeningChatFontSizeSp = preferences.getFloat("listening_chat_font_size_sp", 15f).coerceIn(12f, 22f),
        listeningChatBubbleScale = preferences.getFloat("listening_chat_bubble_scale", 1f).coerceIn(0.8f, 1.3f),
        allowOtherAppsAudio = preferences.getBoolean("allow_other_apps_audio", true),
        gaplessPlayback = preferences.getBoolean("gapless_playback", true),
    )

    fun save(settings: MusicSettings) {
        preferences.edit()
            .putInt("lyric_position", settings.notificationLyricPosition.ordinal)
            .putInt("lyric_mode", settings.notificationLyricMode.ordinal)
            .putInt("lyric_translation_order", settings.notificationLyricTranslationOrder.ordinal)
            .putBoolean("dark_mode", settings.darkMode)
            .putString("background_uri", settings.backgroundUri)
            .putInt("accent_index", settings.accentIndex.coerceIn(0, 4))
            .putBoolean("follow_wallpaper", settings.followWallpaper)
            .putInt("accent_tone", settings.accentTone.coerceIn(-100, 100))
            .putFloat("app_dpi_scale", settings.appDpiScale.coerceIn(0.8f, 1.3f))
            .putFloat("lyric_font_size_sp", settings.lyricFontSizeSp.coerceIn(20f, 44f))
            .putFloat("listening_chat_font_size_sp", settings.listeningChatFontSizeSp.coerceIn(12f, 22f))
            .putFloat("listening_chat_bubble_scale", settings.listeningChatBubbleScale.coerceIn(0.8f, 1.3f))
            .putBoolean("allow_other_apps_audio", settings.allowOtherAppsAudio)
            .putBoolean("gapless_playback", settings.gaplessPlayback)
            .apply()
    }

    fun hasSeenSettingsGuide(): Boolean = preferences.getBoolean("settings_guide_seen", false)
    fun markSettingsGuideSeen() { preferences.edit().putBoolean("settings_guide_seen", true).apply() }
}

/** Keeps playback choices across process restarts and account sign-out. */
class MusicPlaybackPreferencesStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("music_playback_preferences", Context.MODE_PRIVATE)

    fun loadPlatform(): MusicPlatform = MusicPlatform.entries.firstOrNull {
        it.name == preferences.getString("platform", MusicPlatform.NETEASE.name)
    } ?: MusicPlatform.NETEASE

    fun loadQuality(): Quality = Quality.entries.firstOrNull {
        it.name == preferences.getString("quality", Quality.HIGH.name)
    } ?: Quality.HIGH

    fun savePlatform(platform: MusicPlatform) {
        preferences.edit().putString("platform", platform.name).apply()
    }

    fun saveQuality(quality: Quality) {
        preferences.edit().putString("quality", quality.name).apply()
    }
}
