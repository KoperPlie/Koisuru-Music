package com.ai.assistance.koisuru.musicdemo.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object BackgroundThemeColorExtractor {
    suspend fun extract(context: Context, source: Uri): Long =
        checkNotNull(BackgroundThemeColor.fromPixels(readPixels(context, source))) { "背景图没有可提取的可见颜色。" }

    suspend fun readPixels(context: Context, source: Uri): IntArray = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        checkNotNull(resolver.openInputStream(source)) { "无法读取当前背景图，请重新导入。" }.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "背景图格式无效，无法提取配色。" }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        val bitmap = checkNotNull(resolver.openInputStream(source)) { "无法读取当前背景图，请重新导入。" }.use { stream ->
            checkNotNull(BitmapFactory.decodeStream(stream, null, options)) { "背景图解码失败，请重新导入。" }
        }
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            pixels
        } finally {
            bitmap.recycle()
        }
    }

    internal fun sampleSize(width: Int, height: Int): Int {
        require(width > 0 && height > 0) { "图片尺寸无效" }
        var sample = 1
        while (maxOf(width, height).toLong() > sample.toLong() * 192) sample *= 2
        return sample
    }
}
