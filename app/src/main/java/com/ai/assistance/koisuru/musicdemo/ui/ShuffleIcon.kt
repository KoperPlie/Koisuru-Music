package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Two flowing paths with a small break where the lower path passes under the upper one. */
internal val ShuffleIcon: ImageVector by lazy {
    ImageVector.Builder("Shuffle", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.1f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(2.2f, 17.2f)
            horizontalLineTo(4.1f)
            curveTo(9.9f, 17.2f, 10.6f, 6.8f, 16.6f, 6.8f)
            horizontalLineTo(21.3f)
            moveTo(18.5f, 4f)
            lineTo(21.5f, 6.8f)
            lineTo(18.5f, 9.6f)
            moveTo(2.2f, 6.8f)
            horizontalLineTo(4.1f)
            curveTo(6.25f, 6.8f, 7.55f, 8.1f, 8.7f, 9.65f)
            moveTo(12.05f, 14.4f)
            curveTo(13.3f, 16.1f, 14.6f, 17.2f, 16.6f, 17.2f)
            horizontalLineTo(21.3f)
            moveTo(18.5f, 14.4f)
            lineTo(21.5f, 17.2f)
            lineTo(18.5f, 20f)
        }
    }.build()
}
