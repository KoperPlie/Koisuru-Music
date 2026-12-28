package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import coil.compose.AsyncImage

/** The placeholder follows the album palette and stays vector-sharp at any avatar size. */
@Composable
internal fun ListeningTogetherAvatar(image: String?, description: String, accent: Color, modifier: Modifier = Modifier) {
    Box(modifier.clip(CircleShape).semantics { contentDescription = description }) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(lerp(Color(0xff34363a), accent, .32f))
            val silhouette = lerp(Color.White, accent, .12f).copy(alpha = .85f)
            drawCircle(silhouette, radius = size.minDimension * .197f, center = Offset(size.width * .5f, size.height * .392f))
            drawOval(silhouette, topLeft = Offset(size.width * .074f, size.height * .65f),
                size = Size(size.width * .852f, size.height * .852f))
        }
        if (!image.isNullOrBlank()) {
            AsyncImage(image, null, Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
        }
    }
}
