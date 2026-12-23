package com.ai.assistance.koisuru.musicdemo.data

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.security.SecureRandom

/** Stable Android device fields used by QQ Music's mobile JSON endpoints. */
internal class QqDeviceContext(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("qq_music_device_context_v1", Context.MODE_PRIVATE)
    private val app = context.applicationContext

    data class Device(
        val guid: String,
        val androidId: String,
        val model: String,
        val brand: String,
        val sdk: Int,
    )

    fun load(): Device {
        val androidId = prefs.getString("android_id", null)
            ?: Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID).orEmpty().ifBlank { randomHex(16) }
        val device = Device(
            guid = prefs.getString("guid", null) ?: randomDigits(10),
            androidId = androidId,
            model = prefs.getString("model", null) ?: Build.MODEL.orEmpty().ifBlank { "Android" },
            brand = prefs.getString("brand", null) ?: Build.BRAND.orEmpty().ifBlank { "Android" },
            sdk = prefs.getInt("sdk", Build.VERSION.SDK_INT),
        )
        prefs.edit().putString("guid", device.guid).putString("android_id", device.androidId)
            .putString("model", device.model).putString("brand", device.brand).putInt("sdk", device.sdk).apply()
        return device
    }

    fun userAgent(device: Device): String = "QQMusic 14090008(android ${Build.VERSION.RELEASE.orEmpty()})"

    fun androidComm(device: Device, credential: JSONObject?): JSONObject = JSONObject()
        .put("ct", 11).put("cv", 14090008).put("v", 14090008)
        .put("chid", "10003505").put("tmeAppID", "qqmusic")
        .put("QIMEI", "").put("QIMEI36", "")
        .put("OpenUDID", device.androidId).put("udid", device.androidId).put("OpenUDID2", device.androidId)
        .put("aid", device.androidId).put("os_ver", Build.VERSION.RELEASE.orEmpty())
        .put("phonetype", device.model).put("devicelevel", device.sdk.toString())
        .put("newdevicelevel", device.sdk.toString()).put("rom", Build.FINGERPRINT.orEmpty())
        .apply {
            if (credential != null) {
                put("qq", credential.optString("str_musicid", credential.optString("musicid")))
                put("authst", credential.optString("musickey"))
                put("tmeLoginType", credential.optInt("loginType", 2))
            }
        }

    private fun randomDigits(length: Int): String {
        val random = SecureRandom()
        return buildString { repeat(length) { append(random.nextInt(10)) } }.let { value ->
            if (value.firstOrNull() == '0') (random.nextInt(9) + 1).toString() + value.drop(1) else value
        }
    }

    private fun randomHex(bytes: Int): String = ByteArray(bytes).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }
}
