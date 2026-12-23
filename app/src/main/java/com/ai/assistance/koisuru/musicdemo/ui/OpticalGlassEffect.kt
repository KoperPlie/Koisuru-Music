package com.ai.assistance.koisuru.musicdemo.ui

import android.graphics.RenderEffect
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.effects.effect

/*
 * Rounded-box lens optics adapted from Liquid-Glass-Android / GlassLensRenderer.
 * Copyright (c) 2025-2026 pandadog. MIT License.
 * Full license is bundled at assets/licenses/Liquid-Glass-Android-MIT.txt.
 * This Compose implementation uses the existing GPU backdrop and shader cache.
 */
private const val OPTICAL_LENS_SHADER = """
    uniform shader content;
    uniform float2 viewSize;
    uniform float4 cornerRadii;
    uniform float margin;
    uniform float bevel;
    uniform float refraction;
    uniform float dispersion;
    uniform float rimWidth;
    uniform float specularStrength;
    uniform float darkTheme;

    float roundedBoxDistance(float2 p) {
        float radius = p.x > 0.0
            ? (p.y > 0.0 ? cornerRadii.z : cornerRadii.y)
            : (p.y > 0.0 ? cornerRadii.w : cornerRadii.x);
        float2 q = abs(p) - viewSize * 0.5 + radius;
        return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;
    }

    half4 main(float2 coord) {
        float2 p = coord - float2(margin) - viewSize * 0.5;
        float distance = roundedBoxDistance(p);
        float2 gradient = float2(
            roundedBoxDistance(p + float2(1.0, 0.0)) - roundedBoxDistance(p - float2(1.0, 0.0)),
            roundedBoxDistance(p + float2(0.0, 1.0)) - roundedBoxDistance(p - float2(0.0, 1.0))
        );
        float gradientLength = length(gradient);
        float2 normal = gradientLength > 0.001 ? gradient / gradientLength : float2(0.0, -1.0);
        float t = clamp(-distance / max(bevel, 1.0), 0.0, 1.0);
        // Inverse-square profile concentrates refraction near the rim, with a smooth interior.
        float inverseProfile = 1.0 / (1.0 + 4.0 * t);
        float slope = (inverseProfile * inverseProfile - 0.04) / 0.96;
        float2 offset = -normal * slope * refraction;
        float2 lower = float2(margin + 0.5);
        float2 upper = float2(margin) + viewSize - 0.5;
        half4 red = content.eval(clamp(coord + offset * (1.0 - dispersion * slope), lower, upper));
        half4 green = content.eval(clamp(coord + offset, lower, upper));
        half4 blue = content.eval(clamp(coord + offset * (1.0 + dispersion * slope), lower, upper));
        float alpha = float(green.a);
        float3 color = float3(red.r, green.g, blue.b) / max(alpha, 0.001);

        // Regular glass uses the luminance of each blurred sample. Keep the edge clearer.
        float lum = dot(color, float3(0.2126, 0.7152, 0.0722));
        float lightness = smoothstep(0.22, 0.82, lum);
        float veil = mix(0.64 - 0.50 * lightness, 0.13 + 0.55 * lightness, darkTheme);
        color = mix(color, float3(1.0 - darkTheme), veil * (1.0 - 0.62 * slope));

        // Two opposing specular lobes, with a soft glow only on the lit side.
        float facing = dot(normal, float2(-0.664364, -0.747409));
        float front = pow(max(facing, 0.0), 4.5);
        float rear = pow(max(-facing, 0.0), 4.5);
        float rim = 1.0 - smoothstep(0.0, rimWidth, max(-distance, 0.0));
        float glow = pow(1.0 - t, 3.0) * (1.0 - rim);
        color += float3(((front + rear) * rim + 0.22 * front * glow) * specularStrength);
        return half4(half3(clamp(color, 0.0, 1.0) * alpha), half(alpha));
    }
"""

// A device rejecting this optional shader keeps its blur/highlight fallback for this process.
@Volatile
internal var opticalShaderUnavailable = false
    private set

@RequiresApi(33)
internal fun BackdropEffectScope.opticalLens(strength: Float, dark: Boolean) {
    // Backdrop nodes can briefly attach before their lazy item receives a measured size.
    // NaN passes ordinary `< 2f` checks and CornerBasedShape then throws while drawing.
    if (opticalShaderUnavailable || !size.width.isFinite() || !size.height.isFinite() ||
        size.width < 2f || size.height < 2f || !strength.isFinite()) return
    val outline = try {
        shape.createOutline(size, layoutDirection, this)
    } catch (error: IllegalArgumentException) {
        android.util.Log.w("MusicGlass", "Skipping optical lens for an invalid transient shape", error)
        return
    }
    val radii = when (outline) {
        is Outline.Rounded -> outline.roundRect.let {
            floatArrayOf(
                it.topLeftCornerRadius.x,
                it.topRightCornerRadius.x,
                it.bottomRightCornerRadius.x,
                it.bottomLeftCornerRadius.x,
            )
        }
        is Outline.Rectangle -> floatArrayOf(0f, 0f, 0f, 0f)
        is Outline.Generic -> return
    }
    if (radii.any { !it.isFinite() }) return
    val shortestSide = minOf(size.width, size.height)
    val bevel = minOf((16.dp + 8.dp * strength).toPx(), shortestSide * 0.35f).coerceAtLeast(1f)
    try {
        val shader = obtainRuntimeShader("KoisuruOpticalLens", OPTICAL_LENS_SHADER)
        shader.setFloatUniform("viewSize", size.width, size.height)
        shader.setFloatUniform("darkTheme", if (dark) 1f else 0f)
        shader.setFloatUniform("cornerRadii", radii.map { it.coerceIn(0f, shortestSide * 0.5f) }.toFloatArray())
        shader.setFloatUniform("margin", padding)
        shader.setFloatUniform("bevel", bevel)
        shader.setFloatUniform("refraction", minOf((9.dp + 6.dp * strength).toPx(), bevel * 0.9f))
        shader.setFloatUniform("dispersion", 0.18f + 0.10f * strength)
        shader.setFloatUniform("rimWidth", (1.4.dp + 0.8.dp * strength).toPx())
        shader.setFloatUniform("specularStrength", 0.46f + 0.15f * strength)
        effect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
    } catch (error: RuntimeException) {
        opticalShaderUnavailable = true
        android.util.Log.w("MusicGlass", "Using backdrop blur without the optical lens", error)
    }
}
