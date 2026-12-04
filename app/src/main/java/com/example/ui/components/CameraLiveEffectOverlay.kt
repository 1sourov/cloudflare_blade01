package com.example.ui.components

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import com.example.core.camera.EffectShaderCode
import com.example.core.camera.VideoFilterCatalog
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shared real-time lightweight visual overlay rendered over both `PreviewView` (when GPU CameraEffect
 * fallback is active) and `VideoPlayerBox` (post-recording preview & fallback clips).
 *
 * Supplies spatial effects (Vignette, Film Grain, Light Leak, Lens Flare, Glow, Neon Edge,
 * Sparkle/Glitter, Bokeh Orbs, VHS Scanlines, Glitch/RGB Shift, Rainbow/Prism, Particles/Dust,
 * Trails/Echo, Speed Lines, Freeze Frame) plus graceful API < 31 tone fallbacks.
 */
private fun overlayUsesAnimatedTime(effectCode: Int): Boolean = when (effectCode) {
    EffectShaderCode.FLASH,
    EffectShaderCode.STROBE,
    EffectShaderCode.LIGHT_LEAK,
    EffectShaderCode.LENS_FLARE,
    EffectShaderCode.NEON_GLOW,
    EffectShaderCode.SPARKLE,
    EffectShaderCode.GLITTER,
    EffectShaderCode.FILM_GRAIN,
    EffectShaderCode.RETRO_FILM,
    EffectShaderCode.VIS_VINTAGE,
    EffectShaderCode.VHS,
    EffectShaderCode.GLITCH,
    EffectShaderCode.RGB_SHIFT,
    EffectShaderCode.CHROMATIC_ABERRATION,
    EffectShaderCode.RAINBOW,
    EffectShaderCode.PRISM,
    EffectShaderCode.COLOR_FLICKER,
    EffectShaderCode.SCREEN_FLICKER,
    EffectShaderCode.LIGHT_FLICKER,
    EffectShaderCode.KALEIDOSCOPE,
    EffectShaderCode.FREEZE_FRAME,
    EffectShaderCode.PARTICLE_EFFECT,
    EffectShaderCode.DUST,
    EffectShaderCode.MOTION_BLUR,
    EffectShaderCode.BLUR_MOTION,
    EffectShaderCode.DIR_MOTION_BLUR,
    EffectShaderCode.RADIAL_MOTION_BLUR,
    EffectShaderCode.FAST_MOTION,
    EffectShaderCode.SPEED_UP,
    EffectShaderCode.SPEED_RAMP,
    EffectShaderCode.SPEED_TRANSITION,
    EffectShaderCode.MOTION_TRAIL,
    EffectShaderCode.AFTERIMAGE,
    EffectShaderCode.GHOST_TRAIL,
    EffectShaderCode.ECHO,
    EffectShaderCode.DOUBLE_VISION -> true
    else -> false
}

private fun overlayHasVisualPass(effectCode: Int): Boolean = when (effectCode) {
    EffectShaderCode.GLOW,
    EffectShaderCode.SOFT_GLOW,
    EffectShaderCode.DREAM,
    EffectShaderCode.BOKEH,
    EffectShaderCode.BACKGROUND_BLUR,
    EffectShaderCode.FOCUS_BLUR,
    EffectShaderCode.VIGNETTE,
    EffectShaderCode.VIS_CINEMATIC,
    EffectShaderCode.THERMAL,
    EffectShaderCode.NEGATIVE,
    EffectShaderCode.MIRROR -> true
    else -> overlayUsesAnimatedTime(effectCode)
}

@Composable
fun LiveCameraAndPlayerEffectOverlay(
    filterName: String,
    filterIntensity: Float,
    effectCode: Int,
    effectIntensity: Float,
    timeSec: Float = 0f,
    extraBrightness: Float = 0f,
    extraContrast: Float = 1f,
    extraSaturation: Float = 1f,
    extraWarmth: Float = 0f,
    applyLegacyColorFallback: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S,
    modifier: Modifier = Modifier,
    timeSecProvider: (() -> Float)? = null
) {
    val preset = VideoFilterCatalog.findByName(filterName)
    val fInt = filterIntensity.coerceIn(0f, 1f)
    val eInt = effectIntensity.coerceIn(0f, 1f)
    val hasFilter = preset.id != "original" && fInt > 0.01f
    val hasEffect = effectCode != EffectShaderCode.NONE && eInt > 0.01f && overlayHasVisualPass(effectCode)
    val hasExtras = abs(extraBrightness) > 0.02f ||
        abs(extraContrast - 1f) > 0.02f ||
        abs(extraSaturation - 1f) > 0.02f ||
        abs(extraWarmth) > 0.02f

    if (!hasFilter && !hasEffect && !hasExtras) return

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val minDim = minOf(w, h)
        if (w <= 1f || h <= 1f) return@Canvas
        val activeTimeSec = if (hasEffect && overlayUsesAnimatedTime(effectCode)) {
            timeSecProvider?.invoke() ?: timeSec
        } else {
            0f
        }

        // 1. Composited Canvas filter tone grading (used for live VideoPlayerBox without RenderEffect and API < 31 fallback)
        if (applyLegacyColorFallback && hasFilter) {
            if (preset.isGrayscale) {
                drawRect(
                    color = Color(0xFF808080).copy(alpha = fInt.coerceIn(0f, 1f)),
                    blendMode = BlendMode.Saturation
                )
            } else if (preset.saturation < 0.90f) {
                drawRect(
                    color = Color(0xFF808080).copy(alpha = ((1f - preset.saturation) * 0.95f * fInt).coerceIn(0f, 0.55f)),
                    blendMode = BlendMode.Saturation
                )
            }
            if (preset.isSepia || preset.sepiaAmount > 0.05f) {
                val sepAmt = if (preset.sepiaAmount > 0.05f) preset.sepiaAmount else 0.72f
                drawRect(
                    color = Color(0xFFB45309).copy(alpha = (sepAmt * 0.42f * fInt).coerceIn(0f, 0.45f)),
                    blendMode = BlendMode.Color
                )
            }
            if (preset.tintArgb != 0x00000000L) {
                val base = Color(preset.tintArgb)
                drawRect(color = base.copy(alpha = (base.alpha * 1.4f * fInt).coerceIn(0f, 0.45f)))
            }
            if (preset.brightness > 0.04f) {
                drawRect(
                    color = Color.White.copy(alpha = (preset.brightness * 0.68f * fInt).coerceIn(0f, 0.26f)),
                    blendMode = BlendMode.Screen
                )
            } else if (preset.brightness < -0.04f) {
                drawRect(color = Color.Black.copy(alpha = (-preset.brightness * 0.72f * fInt).coerceIn(0f, 0.32f)))
            }
            if (preset.fadeLift > 0.01f) {
                drawRect(
                    color = Color(0xFF2E2A32).copy(alpha = (preset.fadeLift * 1.85f * fInt).coerceIn(0f, 0.24f)),
                    blendMode = BlendMode.Screen
                )
            }
            if (preset.warmth > 0.05f) {
                drawRect(color = Color(0xFFFF9800).copy(alpha = (preset.warmth * 0.44f * fInt).coerceIn(0f, 0.24f)))
            } else if (preset.warmth < -0.05f) {
                drawRect(color = Color(0xFF38BDF8).copy(alpha = (-preset.warmth * 0.44f * fInt).coerceIn(0f, 0.24f)))
            }
            if (preset.contrast > 1.10f) {
                drawRect(
                    color = Color(0xFF808080).copy(alpha = ((preset.contrast - 1f) * 0.45f * fInt).coerceIn(0f, 0.25f)),
                    blendMode = BlendMode.Overlay
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = (0.28f * fInt).coerceIn(0f, 0.35f))),
                        center = center,
                        radius = minDim * 0.85f
                    )
                )
            } else if (preset.contrast < 0.94f) {
                drawRect(
                    color = Color(0xFF808080).copy(alpha = ((1f - preset.contrast) * 0.65f * fInt).coerceIn(0f, 0.22f)),
                    blendMode = BlendMode.Screen
                )
            }
            if (preset.saturation > 1.15f) {
                drawRect(
                    color = Color(0xFFFF4081).copy(alpha = ((preset.saturation - 1f) * 0.26f * fInt).coerceIn(0f, 0.18f)),
                    blendMode = BlendMode.Softlight
                )
            }
        }

        // Filter vignette / soft glow on all API levels when in fallback
        if (hasFilter && preset.vignetteAlpha > 0.01f) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.Black.copy(alpha = (preset.vignetteAlpha * 1.55f * fInt).coerceIn(0f, 0.72f))
                    ),
                    center = center,
                    radius = maxOf(w, h) * 0.68f
                )
            )
        }
        if (hasFilter && (preset.softGlow > 0.05f || preset.beautyGlow > 0.20f)) {
            val gAlpha = ((preset.softGlow * 0.24f + preset.beautyGlow * 0.12f) * fInt).coerceIn(0f, 0.22f)
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFFFF5E6).copy(alpha = gAlpha), Color.Transparent),
                    center = Offset(w * 0.5f, h * 0.42f),
                    radius = minDim * 0.72f
                ),
                blendMode = BlendMode.Screen
            )
        }

        // Color correction adjustments from Adjust Clips (brightness, contrast, saturation, warmth)
        if (applyLegacyColorFallback && abs(extraBrightness) > 0.02f) {
            if (extraBrightness > 0f) {
                drawRect(
                    color = Color.White.copy(alpha = (extraBrightness * 0.28f).coerceIn(0f, 0.30f)),
                    blendMode = BlendMode.Screen
                )
            } else {
                drawRect(
                    color = Color.Black.copy(alpha = (-extraBrightness * 0.36f).coerceIn(0f, 0.38f))
                )
            }
        }
        if (applyLegacyColorFallback && abs(extraContrast - 1f) > 0.03f) {
            if (extraContrast > 1f) {
                drawRect(
                    color = Color(0xFF808080).copy(alpha = ((extraContrast - 1f) * 0.45f).coerceIn(0f, 0.28f)),
                    blendMode = BlendMode.Overlay
                )
            } else {
                drawRect(
                    color = Color(0xFF808080).copy(alpha = ((1f - extraContrast) * 0.45f).coerceIn(0f, 0.24f)),
                    blendMode = BlendMode.Screen
                )
            }
        }
        if (applyLegacyColorFallback && abs(extraSaturation - 1f) > 0.05f) {
            if (extraSaturation < 1f) {
                drawRect(
                    color = Color(0xFF808080).copy(alpha = ((1f - extraSaturation) * 0.95f).coerceIn(0f, 0.92f)),
                    blendMode = BlendMode.Saturation
                )
            } else {
                drawRect(
                    color = Color(0xFFFF4081).copy(alpha = ((extraSaturation - 1f) * 0.22f).coerceIn(0f, 0.22f)),
                    blendMode = BlendMode.Softlight
                )
            }
        }
        if (applyLegacyColorFallback && abs(extraWarmth) > 0.02f) {
            val warmColor = if (extraWarmth > 0f) {
                Color(0xFFFF9800).copy(alpha = (extraWarmth * 0.28f).coerceIn(0f, 0.26f))
            } else {
                Color(0xFF38BDF8).copy(alpha = (-extraWarmth * 0.28f).coerceIn(0f, 0.26f))
            }
            drawRect(color = warmColor)
        }

        if (!hasEffect) return@Canvas

        // 2. Live Camera & Player Spatial/Visual Effects
        when (effectCode) {
            EffectShaderCode.FLASH -> {
                val p = (1f - ((activeTimeSec * 1.25f) % 1f) * 3f).coerceAtLeast(0f)
                val alpha = (p * p * 0.72f * eInt).coerceIn(0f, 0.85f)
                if (alpha > 0.01f) {
                    drawRect(color = Color.White.copy(alpha = alpha))
                }
            }
            EffectShaderCode.STROBE -> {
                val on = ((activeTimeSec * 8f) % 1f) >= 0.5f
                if (on) {
                    drawRect(color = Color.White.copy(alpha = (0.34f * eInt).coerceIn(0f, 0.45f)))
                } else {
                    drawRect(color = Color.Black.copy(alpha = (0.16f * eInt).coerceIn(0f, 0.25f)))
                }
            }
            EffectShaderCode.LIGHT_LEAK -> {
                val sweep = 0.5f + 0.5f * sin(activeTimeSec * 1.4f)
                val cx = w * (0.15f + 0.7f * sweep)
                val cy = h * 0.25f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFFF8C24).copy(alpha = (0.58f * eInt).coerceIn(0f, 0.65f)),
                            Color(0xFFFFD54F).copy(alpha = (0.30f * eInt).coerceIn(0f, 0.35f)),
                            Color.Transparent
                        ),
                        center = Offset(cx, cy),
                        radius = minDim * 0.88f
                    ),
                    blendMode = BlendMode.Screen
                )
            }
            EffectShaderCode.LENS_FLARE -> {
                val sx = w * (0.25f + 0.25f * sin(activeTimeSec * 0.9f))
                val sy = h * 0.22f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFFFFF8DC).copy(alpha = (0.85f * eInt).coerceIn(0f, 0.9f)),
                            Color(0xFFFFD54F).copy(alpha = (0.35f * eInt).coerceIn(0f, 0.45f)),
                            Color.Transparent
                        ),
                        center = Offset(sx, sy),
                        radius = minDim * 0.28f
                    ),
                    radius = minDim * 0.28f,
                    center = Offset(sx, sy),
                    blendMode = BlendMode.Screen
                )
                // Anamorphic horizontal streak
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color(0xFFFFF3C4).copy(alpha = (0.55f * eInt).coerceIn(0f, 0.65f)),
                            Color.Transparent
                        )
                    ),
                    topLeft = Offset(0f, sy - minDim * 0.025f),
                    size = Size(w, minDim * 0.05f),
                    blendMode = BlendMode.Screen
                )
                // Secondary lens ghost ring
                val gx = w - sx
                val gy = h - sy
                drawCircle(
                    color = Color(0xFF67E8F9).copy(alpha = (0.35f * eInt).coerceIn(0f, 0.45f)),
                    radius = minDim * 0.09f,
                    center = Offset(gx, gy),
                    style = Stroke(width = minDim * 0.015f)
                )
            }
            EffectShaderCode.GLOW,
            EffectShaderCode.SOFT_GLOW,
            EffectShaderCode.DREAM -> {
                val isDream = effectCode == EffectShaderCode.DREAM
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            (if (isDream) Color(0xFFE9D5FF) else Color(0xFFFFF3E0)).copy(
                                alpha = ((if (isDream) 0.34f else 0.28f) * eInt).coerceIn(0f, 0.42f)
                            ),
                            (if (isDream) Color(0xFFC084FC) else Color(0xFFFBCFE8)).copy(
                                alpha = (0.14f * eInt).coerceIn(0f, 0.22f)
                            ),
                            Color.Transparent
                        ),
                        center = center,
                        radius = maxOf(w, h) * 0.68f
                    ),
                    blendMode = BlendMode.Screen
                )
            }
            EffectShaderCode.NEON_GLOW -> {
                val shift = 0.5f + 0.5f * sin(activeTimeSec * 2.2f)
                val edgeCol = Color(
                    red = 0.15f + 0.80f * shift,
                    green = 0.88f - 0.35f * shift,
                    blue = 1.0f,
                    alpha = (0.72f * eInt).coerceIn(0f, 0.85f)
                )
                drawRoundRect(
                    color = edgeCol,
                    topLeft = Offset(8f, 8f),
                    size = Size((w - 16f).coerceAtLeast(1f), (h - 16f).coerceAtLeast(1f)),
                    cornerRadius = CornerRadius(24f, 24f),
                    style = Stroke(width = (minDim * 0.022f).coerceIn(4f, 16f))
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.Transparent, edgeCol.copy(alpha = 0.22f * eInt)),
                        center = center,
                        radius = maxOf(w, h) * 0.62f
                    ),
                    blendMode = BlendMode.Screen
                )
            }
            EffectShaderCode.SPARKLE,
            EffectShaderCode.GLITTER -> {
                val count = if (effectCode == EffectShaderCode.GLITTER) 22 else 12
                for (i in 0 until count) {
                    val rx = ((sin(i * 19.31f + 0.7f) * 437.5f) % 1f).let { if (it < 0f) it + 1f else it }
                    val ry = ((cos(i * 41.73f + 1.3f) * 291.3f) % 1f).let { if (it < 0f) it + 1f else it }
                    val tw = abs(sin(activeTimeSec * (2.6f + (i % 4) * 0.9f) + i * 1.1f))
                    val alpha = (tw * tw * 0.92f * eInt).coerceIn(0f, 0.95f)
                    if (alpha > 0.06f) {
                        val cx = w * (0.08f + rx * 0.84f)
                        val cy = h * (0.08f + ry * 0.84f)
                        val arm = minDim * (if (effectCode == EffectShaderCode.GLITTER) 0.022f else 0.036f) * (0.6f + tw * 0.6f)
                        val starCol = Color(0xFFFFF8DC).copy(alpha = alpha)
                        drawLine(starCol, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = 2.4f)
                        drawLine(starCol, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = 2.4f)
                        drawCircle(Color.White.copy(alpha = alpha), radius = arm * 0.24f, center = Offset(cx, cy))
                    }
                }
            }
            EffectShaderCode.BOKEH -> {
                val colors = listOf(Color(0xFFFDE68A), Color(0xFFF9A8D4), Color(0xFF93C5FD), Color(0xFFFDBA74))
                for (i in 0 until 10) {
                    val rx = ((sin(i * 23.1f) * 193.7f) % 1f).let { if (it < 0f) it + 1f else it }
                    val ry = ((cos(i * 37.9f) * 311.2f) % 1f).let { if (it < 0f) it + 1f else it }
                    val rad = minDim * (0.045f + (i % 3) * 0.022f)
                    val col = colors[i % colors.size].copy(alpha = (0.28f * eInt).coerceIn(0f, 0.35f))
                    drawCircle(
                        color = col,
                        radius = rad,
                        center = Offset(w * (0.10f + rx * 0.80f), h * (0.12f + ry * 0.76f)),
                        blendMode = BlendMode.Screen
                    )
                }
            }
            EffectShaderCode.BACKGROUND_BLUR,
            EffectShaderCode.FOCUS_BLUR -> {
                // Soft edge frame reinforcing blurred background/depth-of-field look
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Transparent,
                            Color(0xFF0F172A).copy(alpha = (0.34f * eInt).coerceIn(0f, 0.42f))
                        ),
                        center = center,
                        radius = maxOf(w, h) * 0.56f
                    )
                )
            }
            EffectShaderCode.VIGNETTE -> {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = (0.25f * eInt).coerceIn(0f, 0.35f)),
                            Color.Black.copy(alpha = (0.82f * eInt).coerceIn(0f, 0.88f))
                        ),
                        center = center,
                        radius = maxOf(w, h) * 0.62f
                    )
                )
            }
            EffectShaderCode.FILM_GRAIN,
            EffectShaderCode.RETRO_FILM,
            EffectShaderCode.VIS_VINTAGE -> {
                val frameSeed = (activeTimeSec * 18f).toInt()
                for (i in 0 until 72) {
                    val rx = ((sin((i + frameSeed) * 12.9898f) * 4375.5f) % 1f).let { if (it < 0f) it + 1f else it }
                    val ry = ((cos((i + frameSeed) * 78.233f) * 2846.1f) % 1f).let { if (it < 0f) it + 1f else it }
                    val isLight = i % 2 == 0
                    drawCircle(
                        color = (if (isLight) Color.White else Color.Black).copy(alpha = (0.22f * eInt).coerceIn(0f, 0.28f)),
                        radius = (1.5f + (i % 3)),
                        center = Offset(rx * w, ry * h)
                    )
                }
                if (effectCode != EffectShaderCode.FILM_GRAIN) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(Color.Transparent, Color(0xFF3E2723).copy(alpha = (0.36f * eInt).coerceIn(0f, 0.45f))),
                            center = center,
                            radius = maxOf(w, h) * 0.66f
                        )
                    )
                }
            }
            EffectShaderCode.VHS -> {
                // Scanlines
                val step = (h / 56f).coerceAtLeast(6f)
                var y = 0f
                while (y < h) {
                    drawLine(
                        color = Color.Black.copy(alpha = (0.22f * eInt).coerceIn(0f, 0.28f)),
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1.5f
                    )
                    y += step
                }
                // Tracking bar
                val barY = ((activeTimeSec * 0.35f) % 1f) * h
                drawRect(
                    color = Color.White.copy(alpha = (0.18f * eInt).coerceIn(0f, 0.24f)),
                    topLeft = Offset(0f, barY),
                    size = Size(w, minDim * 0.035f)
                )
                // Chroma edge tint
                drawRect(color = Color(0xFFEC4899).copy(alpha = (0.09f * eInt).coerceIn(0f, 0.14f)))
            }
            EffectShaderCode.GLITCH,
            EffectShaderCode.RGB_SHIFT,
            EffectShaderCode.CHROMATIC_ABERRATION -> {
                val bandCount = if (effectCode == EffectShaderCode.GLITCH) 7 else 4
                val step = (activeTimeSec * 14f).toInt()
                for (i in 0 until bandCount) {
                    val posFrac = ((sin((i + step) * 31.7f) * 991.3f) % 1f).let { if (it < 0f) it + 1f else it }
                    val bandY = posFrac * (h * 0.85f)
                    val bandH = minDim * (if (effectCode == EffectShaderCode.GLITCH) 0.032f else 0.018f)
                    val col = if (i % 2 == 0) Color(0xFF22D3EE) else Color(0xFFF43F5E)
                    drawRect(
                        color = col.copy(alpha = (0.26f * eInt).coerceIn(0f, 0.34f)),
                        topLeft = Offset(0f, bandY),
                        size = Size(w, bandH),
                        blendMode = BlendMode.Screen
                    )
                }
                // Subtle RGB left/right fringe
                drawRect(
                    color = Color(0xFFFF1744).copy(alpha = (0.22f * eInt).coerceIn(0f, 0.28f)),
                    topLeft = Offset(0f, 0f),
                    size = Size(w * 0.025f, h),
                    blendMode = BlendMode.Screen
                )
                drawRect(
                    color = Color(0xFF00E5FF).copy(alpha = (0.22f * eInt).coerceIn(0f, 0.28f)),
                    topLeft = Offset(w * 0.975f, 0f),
                    size = Size(w * 0.025f, h),
                    blendMode = BlendMode.Screen
                )
            }
            EffectShaderCode.RAINBOW,
            EffectShaderCode.PRISM -> {
                val shift = (activeTimeSec * 0.25f) % 1f
                val alpha = (if (effectCode == EffectShaderCode.RAINBOW) 0.34f else 0.24f) * eInt
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFFFF3B30).copy(alpha = alpha),
                            Color(0xFFFFCC00).copy(alpha = alpha),
                            Color(0xFF34C759).copy(alpha = alpha),
                            Color(0xFF00C7BE).copy(alpha = alpha),
                            Color(0xFF5856D6).copy(alpha = alpha),
                            Color(0xFFFF2D55).copy(alpha = alpha)
                        ),
                        start = Offset(w * (shift - 0.5f), 0f),
                        end = Offset(w * (shift + 1.0f), h)
                    ),
                    blendMode = BlendMode.Screen
                )
            }
            EffectShaderCode.VIS_CINEMATIC -> {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF0E7490).copy(alpha = (0.18f * eInt).coerceIn(0f, 0.24f)),
                            Color.Transparent,
                            Color(0xFFF97316).copy(alpha = (0.14f * eInt).coerceIn(0f, 0.20f))
                        )
                    )
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = (0.45f * eInt).coerceIn(0f, 0.55f))),
                        center = center,
                        radius = maxOf(w, h) * 0.68f
                    )
                )
            }
            EffectShaderCode.THERMAL -> {
                if (applyLegacyColorFallback) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0xFFFFEA00).copy(alpha = (0.34f * eInt).coerceIn(0f, 0.40f)),
                                Color(0xFFFF5722).copy(alpha = (0.32f * eInt).coerceIn(0f, 0.38f)),
                                Color(0xFF311B92).copy(alpha = (0.48f * eInt).coerceIn(0f, 0.55f))
                            ),
                            center = center,
                            radius = maxOf(w, h) * 0.68f
                        ),
                        blendMode = BlendMode.Hardlight
                    )
                } else {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xFF4A148C).copy(alpha = (0.28f * eInt).coerceIn(0f, 0.35f))
                            ),
                            center = center,
                            radius = maxOf(w, h) * 0.65f
                        )
                    )
                }
            }
            EffectShaderCode.NEGATIVE -> {
                if (applyLegacyColorFallback) {
                    drawRect(
                        color = Color.White.copy(alpha = (0.92f * eInt).coerceIn(0f, 0.95f)),
                        blendMode = BlendMode.Difference
                    )
                }
            }
            EffectShaderCode.COLOR_FLICKER -> {
                if (applyLegacyColorFallback) {
                    val p = activeTimeSec * 14f
                    val col = Color(
                        red = (0.5f + 0.5f * sin(p)).coerceIn(0f, 1f),
                        green = (0.5f + 0.5f * sin(p + 2.094f)).coerceIn(0f, 1f),
                        blue = (0.5f + 0.5f * sin(p + 4.188f)).coerceIn(0f, 1f),
                        alpha = (0.28f * eInt).coerceIn(0f, 0.35f)
                    )
                    drawRect(color = col)
                }
            }
            EffectShaderCode.SCREEN_FLICKER,
            EffectShaderCode.LIGHT_FLICKER -> {
                if (applyLegacyColorFallback) {
                    val fl = sin(activeTimeSec * 38f) * 0.22f * eInt
                    if (fl > 0f) {
                        drawRect(color = Color.White.copy(alpha = fl.coerceIn(0f, 0.3f)))
                    } else {
                        drawRect(color = Color.Black.copy(alpha = (-fl).coerceIn(0f, 0.3f)))
                    }
                }
            }
            EffectShaderCode.MIRROR -> {
                drawLine(
                    color = Color.White.copy(alpha = (0.24f * eInt).coerceIn(0f, 0.30f)),
                    start = Offset(w * 0.5f, 0f),
                    end = Offset(w * 0.5f, h),
                    strokeWidth = 2f
                )
            }
            EffectShaderCode.KALEIDOSCOPE -> {
                val col = Color(0xFFD946EF).copy(alpha = (0.28f * eInt).coerceIn(0f, 0.34f))
                for (i in 0 until 6) {
                    val a = (i * PI / 3.0).toFloat() + activeTimeSec * 0.45f * eInt
                    drawLine(
                        color = col,
                        start = center,
                        end = Offset(center.x + cos(a) * maxOf(w, h), center.y + sin(a) * maxOf(w, h)),
                        strokeWidth = 2.5f
                    )
                }
            }
            EffectShaderCode.FREEZE_FRAME -> {
                val frozen = ((activeTimeSec % 2.2f) > 0.75f)
                if (frozen) {
                    drawRect(
                        color = Color(0xFF38BDF8).copy(alpha = (0.45f * eInt).coerceIn(0f, 0.55f)),
                        style = Stroke(width = (minDim * 0.018f).coerceIn(4f, 12f))
                    )
                }
            }
            EffectShaderCode.PARTICLE_EFFECT,
            EffectShaderCode.DUST -> {
                val isDust = effectCode == EffectShaderCode.DUST
                val col = if (isDust) Color(0xFFF5F5F4) else Color(0xFFFDE047)
                val count = if (isDust) 28 else 20
                for (i in 0 until count) {
                    val rx = ((sin(i * 17.3f) * 412.9f) % 1f).let { if (it < 0f) it + 1f else it }
                    val ry = ((cos(i * 29.7f) * 613.1f) % 1f).let { if (it < 0f) it + 1f else it }
                    val px = ((rx + activeTimeSec * (0.04f + (i % 3) * 0.015f)) % 1f) * w
                    val py = ((ry - activeTimeSec * (0.06f + (i % 4) * 0.02f)).let { if (it < 0f) it + 1f else it % 1f }) * h
                    val r = minDim * (if (isDust) 0.005f else 0.010f) * (0.7f + (i % 3) * 0.35f)
                    drawCircle(
                        color = col.copy(alpha = (0.65f * eInt).coerceIn(0f, 0.75f)),
                        radius = r,
                        center = Offset(px, py),
                        blendMode = BlendMode.Screen
                    )
                }
            }
            EffectShaderCode.MOTION_BLUR,
            EffectShaderCode.BLUR_MOTION,
            EffectShaderCode.DIR_MOTION_BLUR,
            EffectShaderCode.RADIAL_MOTION_BLUR,
            EffectShaderCode.FAST_MOTION,
            EffectShaderCode.SPEED_UP,
            EffectShaderCode.SPEED_RAMP,
            EffectShaderCode.SPEED_TRANSITION -> {
                val speedLines = effectCode in setOf(
                    EffectShaderCode.FAST_MOTION,
                    EffectShaderCode.SPEED_UP,
                    EffectShaderCode.SPEED_RAMP,
                    EffectShaderCode.SPEED_TRANSITION,
                    EffectShaderCode.RADIAL_MOTION_BLUR
                )
                if (speedLines) {
                    val rayCol = Color.White.copy(alpha = (0.28f * eInt).coerceIn(0f, 0.34f))
                    val innerR = minDim * 0.38f
                    val outerR = maxOf(w, h) * 0.78f
                    for (i in 0 until 16) {
                        val ang = (i * (2.0 * PI / 16.0)).toFloat() + activeTimeSec * 1.8f
                        drawLine(
                            color = rayCol,
                            start = Offset(center.x + cos(ang) * innerR, center.y + sin(ang) * innerR),
                            end = Offset(center.x + cos(ang) * outerR, center.y + sin(ang) * outerR),
                            strokeWidth = 2.5f
                        )
                    }
                } else {
                    // Directional motion blur streaks
                    val streakCol = Color.White.copy(alpha = (0.16f * eInt).coerceIn(0f, 0.22f))
                    for (i in 0 until 6) {
                        val y = h * (0.12f + i * 0.15f)
                        val offset = sin(activeTimeSec * 5f + i) * w * 0.12f
                        drawLine(
                            color = streakCol,
                            start = Offset(w * 0.10f + offset, y),
                            end = Offset(w * 0.90f + offset, y),
                            strokeWidth = 3f
                        )
                    }
                }
            }
            EffectShaderCode.MOTION_TRAIL,
            EffectShaderCode.AFTERIMAGE,
            EffectShaderCode.GHOST_TRAIL,
            EffectShaderCode.ECHO,
            EffectShaderCode.DOUBLE_VISION -> {
                val shift = sin(activeTimeSec * 3.2f) * minDim * 0.032f * eInt + minDim * 0.015f * eInt
                val c1 = if (effectCode == EffectShaderCode.AFTERIMAGE) Color(0xFFF472B6) else Color(0xFF22D3EE)
                val c2 = if (effectCode == EffectShaderCode.ECHO) Color(0xFF2DD4BF) else Color(0xFFC084FC)
                val p1 = Path().apply {
                    moveTo(shift, 0f)
                    lineTo(w + shift, 0f)
                    lineTo(w + shift, h)
                    lineTo(shift, h)
                    close()
                }
                drawPath(
                    path = p1,
                    color = c1.copy(alpha = (0.28f * eInt).coerceIn(0f, 0.35f)),
                    style = Stroke(width = 6f)
                )
                drawRect(
                    color = c2.copy(alpha = (0.22f * eInt).coerceIn(0f, 0.30f)),
                    topLeft = Offset(-shift * 0.6f, -shift * 0.4f),
                    size = size,
                    style = Stroke(width = 4f)
                )
            }
            else -> Unit
        }
    }
}
