package com.ai.assistance.koisuru.musicdemo.ui

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal object BackgroundThemeColor {
    fun fromPixels(pixels: IntArray): Long? {
        val populations = DoubleArray(385)
        val redTotals = DoubleArray(populations.size)
        val greenTotals = DoubleArray(populations.size)
        val blueTotals = DoubleArray(populations.size)
        pixels.forEach { pixel ->
            val alpha = (pixel ushr 24) and 255
            if (alpha < 128) return@forEach
            val red = ((pixel ushr 16) and 255) / 255.0
            val green = ((pixel ushr 8) and 255) / 255.0
            val blue = (pixel and 255) / 255.0
            val maximum = maxOf(red, green, blue)
            val minimum = minOf(red, green, blue)
            val chroma = maximum - minimum
            val saturation = if (maximum == 0.0) 0.0 else chroma / maximum
            val hue = when {
                chroma == 0.0 -> 0.0
                maximum == red -> ((green - blue) / chroma + 6.0) % 6.0
                maximum == green -> (blue - red) / chroma + 2.0
                else -> (red - green) / chroma + 4.0
            } / 6.0
            val bucket = if (saturation < 0.08) 384 else
                (hue * 24).toInt().coerceIn(0, 23) * 16 +
                    (saturation * 4).toInt().coerceIn(0, 3) * 4 +
                    (maximum * 4).toInt().coerceIn(0, 3)
            val weight = alpha / 255.0
            populations[bucket] += weight
            redTotals[bucket] += red * weight
            greenTotals[bucket] += green * weight
            blueTotals[bucket] += blue * weight
        }
        val total = populations.sum()
        if (total == 0.0) return null
        val dominantPopulation = populations.maxOrNull()
        var chosen = -1
        var bestScore = -1.0
        populations.forEachIndexed { index, population ->
            if (population < total * 0.015 && population != dominantPopulation) return@forEachIndexed
            if (population <= 0.0) return@forEachIndexed
            val red = redTotals[index] / population
            val green = greenTotals[index] / population
            val blue = blueTotals[index] / population
            val maximum = maxOf(red, green, blue)
            val minimum = minOf(red, green, blue)
            val saturation = if (maximum == 0.0) 0.0 else (maximum - minimum) / maximum
            val midtone = 1.0 - abs((maximum + minimum) / 2.0 - 0.5)
            val score = sqrt(population / total) * (0.12 + saturation) * midtone
            if (score > bestScore) {
                bestScore = score
                chosen = index
            }
        }
        if (chosen < 0) return null
        val population = populations[chosen]
        val red = (redTotals[chosen] / population * 255).roundToInt().coerceIn(0, 255)
        val green = (greenTotals[chosen] / population * 255).roundToInt().coerceIn(0, 255)
        val blue = (blueTotals[chosen] / population * 255).roundToInt().coerceIn(0, 255)
        return 0xFF000000L or (red.toLong() shl 16) or (green.toLong() shl 8) or blue.toLong()
    }
}
