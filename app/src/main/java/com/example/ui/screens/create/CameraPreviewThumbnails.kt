package com.example.ui.screens.create

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.camera.EffectPreviewKind
import com.example.core.camera.VideoFilterCatalog
import com.example.core.camera.VideoFilterPreset
import com.example.ui.viewmodel.CameraEffect

/**
 * Renders the circular female portrait preview thumbnail with [preset]'s actual
 * color grading, tint, glow, and vignette applied so every filter icon reflects its live effect.
 */
@Composable
fun FilterPreviewThumbnail(
    preset: VideoFilterPreset,
    modifier: Modifier = Modifier
) {
    val portraitPainter = painterResource(id = R.drawable.img_filter_portrait)
    val colorMatrix = remember(preset.id) {
        ColorMatrix(VideoFilterCatalog.computeColorMatrix(preset.name, filterIntensity = 1f).array)
    }
    val tintColor = remember(preset.id) {
        VideoFilterCatalog.swatchOverlayColor(preset.name)
    }

    Box(modifier = modifier.clip(CircleShape)) {
        Image(
            painter = portraitPainter,
            contentDescription = preset.name,
            contentScale = ContentScale.Crop,
            colorFilter = ColorFilter.colorMatrix(colorMatrix),
            modifier = Modifier.fillMaxSize()
        )

        if (tintColor.alpha > 0f || preset.softGlow > 0.05f || preset.beautyGlow > 0.1f || preset.vignetteAlpha > 0.05f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                if (tintColor.alpha > 0f) {
                    drawRect(color = tintColor.copy(alpha = (tintColor.alpha * 1.25f).coerceAtMost(0.36f)))
                }
                if (preset.softGlow > 0.05f || preset.beautyGlow > 0.1f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(
                                    alpha = (preset.softGlow * 0.40f + preset.beautyGlow * 0.18f).coerceAtMost(0.34f)
                                ),
                                Color.Transparent
                            ),
                            center = Offset(w * 0.5f, h * 0.42f),
                            radius = w * 0.52f
                        )
                    )
                }
                if (preset.vignetteAlpha > 0.05f) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = (preset.vignetteAlpha * 1.15f).coerceAtMost(0.45f))
                            ),
                            center = Offset(w * 0.5f, h * 0.5f),
                            radius = w * 0.68f
                        )
                    )
                }
            }
        }
    }
}

/**
 * Renders a circular preview thumbnail demonstrating what [effect] actually does
 * visually or dynamically on a female portrait — no empty icons or black panels.
 */
@Composable
fun EffectPreviewThumbnail(
    effect: CameraEffect,
    modifier: Modifier = Modifier
) {
    val portraitPainter = painterResource(id = R.drawable.img_filter_portrait)
    val accent = Color(effect.tintArgb).copy(alpha = 1f)

    val portraitColorFilter = remember(effect.id, effect.previewKind) {
        when (effect.previewKind) {
            EffectPreviewKind.THERMAL -> ColorFilter.colorMatrix(
                ColorMatrix(
                    floatArrayOf(
                        1.45f, -0.35f, -0.25f, 0f, 35f,
                        -0.25f, 0.95f, 0.40f, 0f, -18f,
                        0.45f, -0.60f, 1.55f, 0f, 20f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            EffectPreviewKind.NEGATIVE -> ColorFilter.colorMatrix(
                ColorMatrix(
                    floatArrayOf(
                        -1f, 0f, 0f, 0f, 255f,
                        0f, -1f, 0f, 0f, 255f,
                        0f, 0f, -1f, 0f, 255f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            EffectPreviewKind.GRAIN_FILM -> ColorFilter.colorMatrix(
                ColorMatrix(VideoFilterCatalog.computeColorMatrix("Vintage", 1f).array)
            )
            EffectPreviewKind.FLASH_STROBE -> ColorFilter.colorMatrix(
                ColorMatrix(VideoFilterCatalog.computeColorMatrix("Bright", 1f).array)
            )
            EffectPreviewKind.SPEED_SLOW -> ColorFilter.colorMatrix(
                ColorMatrix(VideoFilterCatalog.computeColorMatrix("Cool", 0.7f).array)
            )
            EffectPreviewKind.SPEED_FAST -> ColorFilter.colorMatrix(
                ColorMatrix(VideoFilterCatalog.computeColorMatrix("Vivid", 0.85f).array)
            )
            else -> null
        }
    }

    Box(modifier = modifier.clip(CircleShape)) {
        when (effect.previewKind) {
            EffectPreviewKind.TRAIL_ECHO -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { translationX = -10f; alpha = 0.40f }
                )
                Image(
                    painter = portraitPainter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { translationX = 8f; alpha = 0.45f }
                )
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            EffectPreviewKind.SHAKE -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { translationX = -7f; translationY = 3f; alpha = 0.48f }
                )
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { translationX = 5f; translationY = -3f; rotationZ = -4f }
                )
            }
            EffectPreviewKind.GLITCH_RGB -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    colorFilter = ColorFilter.tint(Color(0xFF00E5FF), BlendMode.Screen),
                    modifier = Modifier.fillMaxSize().graphicsLayer { translationX = -8f; alpha = 0.65f }
                )
                Image(
                    painter = portraitPainter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    colorFilter = ColorFilter.tint(Color(0xFFFF1744), BlendMode.Screen),
                    modifier = Modifier.fillMaxSize().graphicsLayer { translationX = 8f; alpha = 0.65f }
                )
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.72f }
                )
            }
            EffectPreviewKind.BLUR_DIR, EffectPreviewKind.BLUR_RADIAL, EffectPreviewKind.BOKEH_BLUR -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Image(
                    painter = portraitPainter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        translationX = if (effect.previewKind == EffectPreviewKind.BLUR_DIR) 9f else 0f
                        scaleX = if (effect.previewKind == EffectPreviewKind.BLUR_RADIAL) 1.12f else 1.04f
                        scaleY = if (effect.previewKind == EffectPreviewKind.BLUR_RADIAL) 1.12f else 1.04f
                        alpha = 0.46f
                    }
                )
            }
            EffectPreviewKind.MIRROR -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    Image(
                        painter = portraitPainter,
                        contentDescription = effect.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth(0.5f).fillMaxHeight().align(Alignment.CenterStart)
                    )
                    Image(
                        painter = portraitPainter,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth(0.5f).fillMaxHeight().align(Alignment.CenterEnd)
                            .graphicsLayer { scaleX = -1f }
                    )
                }
            }
            EffectPreviewKind.ZOOM_IN -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.38f; scaleY = 1.38f }
                )
            }
            EffectPreviewKind.ZOOM_OUT -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 0.88f; scaleY = 0.88f }
                )
            }
            EffectPreviewKind.ROTATE -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.15f; scaleY = 1.15f; rotationZ = 18f }
                )
            }
            EffectPreviewKind.TILT_3D -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        rotationY = 26f
                        rotationZ = -6f
                        scaleX = 1.1f
                        scaleY = 1.1f
                    }
                )
            }
            EffectPreviewKind.PAN_H -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.18f; scaleY = 1.18f; translationX = 10f }
                )
            }
            EffectPreviewKind.PAN_V -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.18f; scaleY = 1.18f; translationY = -10f }
                )
            }
            else -> {
                Image(
                    painter = portraitPainter,
                    contentDescription = effect.name,
                    contentScale = ContentScale.Crop,
                    colorFilter = portraitColorFilter,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Visual optical cues & lightweight graphics matching each effect category
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            when (effect.previewKind) {
                EffectPreviewKind.LIGHT_LEAK -> {
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(Color(0xAAFF7A18), Color(0x55FFD200), Color.Transparent),
                            start = Offset(0f, 0f),
                            end = Offset(w * 0.85f, h * 0.85f)
                        )
                    )
                }
                EffectPreviewKind.FLARE -> {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0xEEFFFDE7), Color(0x77FDE047), Color.Transparent),
                            center = Offset(w * 0.26f, h * 0.28f),
                            radius = w * 0.42f
                        )
                    )
                    drawLine(
                        brush = Brush.horizontalGradient(listOf(Color.Transparent, Color(0xBBFEF08A), Color.Transparent)),
                        start = Offset(0f, h * 0.28f),
                        end = Offset(w, h * 0.28f),
                        strokeWidth = 3f
                    )
                }
                EffectPreviewKind.GLOW -> {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0x55FFFFFF), Color.Transparent),
                            center = Offset(w * 0.5f, h * 0.45f),
                            radius = w * 0.5f
                        )
                    )
                }
                EffectPreviewKind.NEON -> {
                    drawCircle(
                        color = Color(0xFF22D3EE),
                        radius = w * 0.42f,
                        style = Stroke(width = 3.2f)
                    )
                }
                EffectPreviewKind.SPARKLE -> {
                    val pts = listOf(Offset(w * 0.25f, h * 0.25f), Offset(w * 0.76f, h * 0.30f), Offset(w * 0.70f, h * 0.74f))
                    pts.forEachIndexed { idx, p ->
                        val arm = if (idx == 0) w * 0.12f else w * 0.09f
                        drawLine(Color.White, Offset(p.x - arm, p.y), Offset(p.x + arm, p.y), strokeWidth = 2.2f)
                        drawLine(Color.White, Offset(p.x, p.y - arm), Offset(p.x, p.y + arm), strokeWidth = 2.2f)
                    }
                }
                EffectPreviewKind.BOKEH_BLUR -> {
                    drawCircle(Color(0x55FDE68A), radius = w * 0.14f, center = Offset(w * 0.22f, h * 0.24f))
                    drawCircle(Color(0x5593C5FD), radius = w * 0.16f, center = Offset(w * 0.78f, h * 0.30f))
                    drawCircle(Color(0x44F9A8D4), radius = w * 0.12f, center = Offset(w * 0.26f, h * 0.78f))
                }
                EffectPreviewKind.VIGNETTE -> {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.52f)),
                            center = Offset(w * 0.5f, h * 0.5f),
                            radius = w * 0.62f
                        )
                    )
                }
                EffectPreviewKind.VHS -> {
                    for (i in 1..6) {
                        val y = h * (i / 7f)
                        drawLine(Color.White.copy(alpha = 0.28f), Offset(0f, y), Offset(w, y), strokeWidth = 1.2f)
                    }
                    drawRect(color = Color(0x33EC4899))
                }
                EffectPreviewKind.FLICKER -> {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color(0x55A855F7), Color.Transparent, Color(0x5522D3EE))
                        )
                    )
                }
                EffectPreviewKind.RAINBOW_PRISM -> {
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0x44EF4444),
                                Color(0x44FACC15),
                                Color(0x4422C55E),
                                Color(0x443B82F6),
                                Color(0x44A855F7)
                            )
                        )
                    )
                }
                EffectPreviewKind.KALEIDOSCOPE -> {
                    drawLine(Color.White.copy(alpha = 0.45f), Offset(w * 0.5f, 0f), Offset(w * 0.5f, h), strokeWidth = 1.5f)
                    drawLine(Color.White.copy(alpha = 0.45f), Offset(0f, h * 0.25f), Offset(w, h * 0.75f), strokeWidth = 1.5f)
                    drawLine(Color.White.copy(alpha = 0.45f), Offset(0f, h * 0.75f), Offset(w, h * 0.25f), strokeWidth = 1.5f)
                }
                EffectPreviewKind.PARTICLES -> {
                    listOf(
                        Offset(w * 0.20f, h * 0.30f) to 3.2f,
                        Offset(w * 0.78f, h * 0.24f) to 2.6f,
                        Offset(w * 0.30f, h * 0.72f) to 2.4f,
                        Offset(w * 0.74f, h * 0.68f) to 3.4f,
                        Offset(w * 0.52f, h * 0.18f) to 2.2f
                    ).forEach { (pt, r) ->
                        drawCircle(Color(0xDDFEF08A), radius = r, center = pt)
                    }
                }
                EffectPreviewKind.WAVE -> {
                    val path = Path().apply {
                        moveTo(0f, h * 0.74f)
                        cubicTo(w * 0.3f, h * 0.62f, w * 0.7f, h * 0.86f, w, h * 0.72f)
                    }
                    drawPath(path, color = accent.copy(alpha = 0.85f), style = Stroke(width = 2.6f))
                }
                EffectPreviewKind.FREEZE -> {
                    val m = w * 0.26f
                    val b = w * 0.30f
                    drawLine(Color.White.copy(alpha = 0.9f), Offset(m, m), Offset(m, h - m), strokeWidth = 4f)
                    drawLine(Color.White.copy(alpha = 0.9f), Offset(w - b, m), Offset(w - b, h - m), strokeWidth = 4f)
                }
                EffectPreviewKind.SPEED_SLOW, EffectPreviewKind.SPEED_FAST -> {
                    drawArc(
                        color = accent.copy(alpha = 0.9f),
                        startAngle = -140f,
                        sweepAngle = if (effect.previewKind == EffectPreviewKind.SPEED_SLOW) 120f else 240f,
                        useCenter = false,
                        style = Stroke(width = 3.2f)
                    )
                }
                else -> Unit
            }
        }

        if (effect.previewKind == EffectPreviewKind.AR_FACE && effect.badge.isNotBlank()) {
            Text(
                text = effect.badge,
                fontSize = 18.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp)
            )
        }
    }
}
