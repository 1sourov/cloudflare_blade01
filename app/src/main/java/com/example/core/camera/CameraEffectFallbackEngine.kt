package com.example.core.camera

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin

data class LiveMotionTransform(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val translationXFraction: Float = 0f,
    val translationYFraction: Float = 0f,
    val rotationZDeg: Float = 0f,
    val rotationXDeg: Float = 0f,
    val rotationYDeg: Float = 0f
) {
    val isIdentity: Boolean
        get() = abs(scaleX - 1f) < 0.001f &&
            abs(scaleY - 1f) < 0.001f &&
            abs(translationXFraction) < 0.001f &&
            abs(translationYFraction) < 0.001f &&
            abs(rotationZDeg) < 0.01f &&
            abs(rotationXDeg) < 0.01f &&
            abs(rotationYDeg) < 0.01f
}

/**
 * Real-time lightweight fallback and post-capture rendering math for camera Filters,
 * Visual Effects, and Motion Effects. Ensures every button in the UI produces immediate,
 * visible real-time results on PreviewView/PlayerView even if hardware GL CameraEffect
 * cannot bind or compile on a device/emulator.
 */
object CameraEffectFallbackEngine {

    fun requiresContinuousAnimation(effectCode: Int): Boolean = when (effectCode) {
        EffectShaderCode.NONE -> false
        in 1..45 -> true // All motion effects animate smoothly
        EffectShaderCode.FLASH,
        EffectShaderCode.STROBE,
        EffectShaderCode.LIGHT_LEAK,
        EffectShaderCode.LENS_FLARE,
        EffectShaderCode.SPARKLE,
        EffectShaderCode.GLITTER,
        EffectShaderCode.VHS,
        EffectShaderCode.GLITCH,
        EffectShaderCode.COLOR_FLICKER,
        EffectShaderCode.SCREEN_FLICKER,
        EffectShaderCode.LIGHT_FLICKER,
        EffectShaderCode.RAINBOW,
        EffectShaderCode.PRISM,
        EffectShaderCode.KALEIDOSCOPE,
        EffectShaderCode.FREEZE_FRAME,
        EffectShaderCode.PARTICLE_EFFECT,
        EffectShaderCode.DUST,
        EffectShaderCode.NEON_GLOW,
        EffectShaderCode.FILM_GRAIN,
        EffectShaderCode.RETRO_FILM -> true
        else -> false
    }

    fun requiresTimeVaryingColorMatrix(effectCode: Int): Boolean = when (effectCode) {
        EffectShaderCode.FLASH,
        EffectShaderCode.STROBE,
        EffectShaderCode.COLOR_FLICKER,
        EffectShaderCode.SCREEN_FLICKER,
        EffectShaderCode.LIGHT_FLICKER -> true
        else -> false
    }

    fun computeMotionTransform(
        effectCode: Int,
        intensity: Float,
        timeSec: Float
    ): LiveMotionTransform {
        val amt = intensity.coerceIn(0f, 1f)
        if (effectCode == EffectShaderCode.NONE || amt <= 0.01f) {
            return LiveMotionTransform()
        }
        val t = timeSec.coerceAtLeast(0f)
        return when (effectCode) {
            EffectShaderCode.SMOOTH_MOTION -> LiveMotionTransform(
                scaleX = 1.05f,
                scaleY = 1.05f,
                translationXFraction = sin(t * 1.6f) * 0.020f * amt,
                translationYFraction = cos(t * 1.2f) * 0.020f * amt
            )
            EffectShaderCode.MOTION_BLUR,
            EffectShaderCode.BLUR_MOTION -> LiveMotionTransform(
                scaleX = 1.05f,
                scaleY = 1.05f,
                translationXFraction = sin(t * 6.0f) * 0.014f * amt,
                translationYFraction = cos(t * 5.0f) * 0.010f * amt
            )
            EffectShaderCode.DIR_MOTION_BLUR -> LiveMotionTransform(
                scaleX = 1.06f,
                scaleY = 1.06f,
                translationXFraction = sin(t * 7.5f) * 0.018f * amt
            )
            EffectShaderCode.RADIAL_MOTION_BLUR -> {
                val s = 1.06f + 0.05f * sin(t * 4.0f) * amt
                LiveMotionTransform(scaleX = s, scaleY = s)
            }
            EffectShaderCode.SLOW_MOTION -> {
                val s = 1.04f + 0.04f * sin(t * 1.4f) * amt
                LiveMotionTransform(scaleX = s, scaleY = s)
            }
            EffectShaderCode.FAST_MOTION,
            EffectShaderCode.SPEED_UP,
            EffectShaderCode.SPEED_RAMP,
            EffectShaderCode.SPEED_TRANSITION -> {
                val freq = if (effectCode == EffectShaderCode.SPEED_UP) 6.5f else 4.5f
                val s = 1.05f + 0.09f * abs(sin(t * freq)) * amt
                LiveMotionTransform(
                    scaleX = s,
                    scaleY = s,
                    translationXFraction = sin(t * 14f) * 0.008f * amt
                )
            }
            EffectShaderCode.CAMERA_SHAKE -> LiveMotionTransform(
                scaleX = 1.09f,
                scaleY = 1.09f,
                translationXFraction = sin(t * 28f) * 0.032f * amt,
                translationYFraction = cos(t * 34f) * 0.030f * amt,
                rotationZDeg = sin(t * 22f) * 2.2f * amt
            )
            EffectShaderCode.MICRO_SHAKE -> LiveMotionTransform(
                scaleX = 1.05f,
                scaleY = 1.05f,
                translationXFraction = sin(t * 44f) * 0.014f * amt,
                translationYFraction = cos(t * 51f) * 0.012f * amt
            )
            EffectShaderCode.HANDHELD_SHAKE -> LiveMotionTransform(
                scaleX = 1.08f,
                scaleY = 1.08f,
                translationXFraction = (sin(t * 5.2f) * 0.022f + sin(t * 13f) * 0.008f) * amt,
                translationYFraction = cos(t * 4.3f) * 0.024f * amt,
                rotationZDeg = sin(t * 3.1f) * 2.4f * amt
            )
            EffectShaderCode.ZOOM_IN,
            EffectShaderCode.DOLLY_IN -> {
                val p = (t * 0.35f) % 1f
                val s = 1f + 0.42f * p * amt
                LiveMotionTransform(scaleX = s, scaleY = s)
            }
            EffectShaderCode.ZOOM_OUT,
            EffectShaderCode.DOLLY_OUT -> {
                val p = (t * 0.35f) % 1f
                val s = 1f + 0.42f * (1f - p) * amt
                LiveMotionTransform(scaleX = s, scaleY = s)
            }
            EffectShaderCode.DYNAMIC_ZOOM -> {
                val s = 1.18f + 0.18f * sin(t * 2.4f) * amt
                LiveMotionTransform(scaleX = s, scaleY = s)
            }
            EffectShaderCode.PUNCH_ZOOM -> {
                val phase = (t * 1.6f) % 1f
                val f = (1f - phase * 2.2f).coerceAtLeast(0f)
                val beat = f * f
                val s = 1f + 0.32f * beat * amt
                LiveMotionTransform(scaleX = s, scaleY = s)
            }
            EffectShaderCode.ZOOM_SHAKE,
            EffectShaderCode.SHAKE_ZOOM -> {
                val s = 1.15f + 0.14f * sin(t * 3.5f) * amt
                LiveMotionTransform(
                    scaleX = s,
                    scaleY = s,
                    translationXFraction = sin(t * 32f) * 0.028f * amt,
                    translationYFraction = cos(t * 37f) * 0.028f * amt
                )
            }
            EffectShaderCode.PAN_LEFT -> {
                val p = (t * 0.35f) % 1f
                LiveMotionTransform(
                    scaleX = 1.24f,
                    scaleY = 1.24f,
                    translationXFraction = (0.10f - p * 0.24f) * amt
                )
            }
            EffectShaderCode.PAN_RIGHT -> {
                val p = (t * 0.35f) % 1f
                LiveMotionTransform(
                    scaleX = 1.24f,
                    scaleY = 1.24f,
                    translationXFraction = (-0.10f + p * 0.24f) * amt
                )
            }
            EffectShaderCode.PAN_UP -> {
                val p = (t * 0.35f) % 1f
                LiveMotionTransform(
                    scaleX = 1.24f,
                    scaleY = 1.24f,
                    translationYFraction = (0.10f - p * 0.24f) * amt
                )
            }
            EffectShaderCode.PAN_DOWN -> {
                val p = (t * 0.35f) % 1f
                LiveMotionTransform(
                    scaleX = 1.24f,
                    scaleY = 1.24f,
                    translationYFraction = (-0.10f + p * 0.24f) * amt
                )
            }
            EffectShaderCode.TILT_UP -> {
                val s = sin(t * 1.8f)
                LiveMotionTransform(
                    scaleX = 1.16f,
                    scaleY = 1.16f,
                    translationYFraction = -0.05f * s * amt,
                    rotationXDeg = 14f * s * amt
                )
            }
            EffectShaderCode.TILT_DOWN -> {
                val s = sin(t * 1.8f)
                LiveMotionTransform(
                    scaleX = 1.16f,
                    scaleY = 1.16f,
                    translationYFraction = 0.05f * s * amt,
                    rotationXDeg = -14f * s * amt
                )
            }
            EffectShaderCode.SPIN -> LiveMotionTransform(
                scaleX = 1.24f,
                scaleY = 1.24f,
                rotationZDeg = (t * 150f * amt) % 360f
            )
            EffectShaderCode.ROTATE -> LiveMotionTransform(
                scaleX = 1.16f,
                scaleY = 1.16f,
                rotationZDeg = sin(t * 1.8f) * 20f * amt
            )
            EffectShaderCode.ROTATE_3D -> {
                val a = t * 1.8f
                LiveMotionTransform(
                    scaleX = 1.18f,
                    scaleY = 1.18f,
                    rotationZDeg = sin(a) * 8f * amt,
                    rotationXDeg = sin(a) * 16f * amt,
                    rotationYDeg = cos(a) * 22f * amt
                )
            }
            EffectShaderCode.BOUNCE -> LiveMotionTransform(
                scaleX = 1.10f,
                scaleY = 1.10f,
                translationYFraction = -(abs(sin(t * 4.5f)) * 0.09f - 0.04f) * amt
            )
            EffectShaderCode.PULSE -> {
                val s = abs(sin(t * 3.8f))
                val sc = 1f + 0.18f * (s * s * s) * amt
                LiveMotionTransform(scaleX = sc, scaleY = sc)
            }
            EffectShaderCode.WIGGLE -> LiveMotionTransform(
                scaleX = 1.07f,
                scaleY = 1.07f,
                translationXFraction = sin(t * 9f) * 0.024f * amt,
                translationYFraction = cos(t * 7.5f) * 0.018f * amt,
                rotationZDeg = sin(t * 6.5f) * 3.2f * amt
            )
            EffectShaderCode.SWING -> LiveMotionTransform(
                scaleX = 1.12f,
                scaleY = 1.12f,
                rotationZDeg = sin(t * 2.8f) * 12f * amt
            )
            EffectShaderCode.JITTER -> {
                val step = floor(t * 24f)
                val hx = ((sin(step * 12.9898f) * 43758.545f) % 1f).let { if (it < 0f) it + 1f else it } - 0.5f
                val hy = ((cos(step * 78.233f) * 28461.123f) % 1f).let { if (it < 0f) it + 1f else it } - 0.5f
                LiveMotionTransform(
                    scaleX = 1.07f,
                    scaleY = 1.07f,
                    translationXFraction = hx * 0.06f * amt,
                    translationYFraction = hy * 0.06f * amt
                )
            }
            EffectShaderCode.VIBRATE -> LiveMotionTransform(
                scaleX = 1.05f,
                scaleY = 1.05f,
                translationXFraction = sin(t * 70f) * 0.018f * amt,
                translationYFraction = cos(t * 82f) * 0.018f * amt
            )
            EffectShaderCode.FLOATING_MOTION -> LiveMotionTransform(
                scaleX = 1.10f,
                scaleY = 1.10f,
                translationXFraction = sin(t * 1.4f) * 0.035f * amt,
                translationYFraction = cos(t * 1.1f) * 0.045f * amt,
                rotationZDeg = sin(t * 0.9f) * 3.0f * amt
            )
            EffectShaderCode.WAVE_MOTION -> LiveMotionTransform(
                scaleX = 1.08f,
                scaleY = 1.08f,
                translationXFraction = sin(t * 5.0f) * 0.025f * amt,
                rotationZDeg = cos(t * 4.0f) * 2.8f * amt
            )
            EffectShaderCode.ELASTIC_MOTION -> {
                val p = (t * 1.2f) % 1f
                val elastic = sin(p * 12f) * exp(-p * 3.5f) * 0.22f * amt
                LiveMotionTransform(
                    scaleX = (1.05f + elastic).coerceAtLeast(0.75f),
                    scaleY = (1.05f - elastic * 0.7f).coerceAtLeast(0.75f)
                )
            }
            EffectShaderCode.SPIN_ZOOM -> LiveMotionTransform(
                scaleX = 1.16f + 0.18f * abs(sin(t * 2.2f)) * amt,
                scaleY = 1.16f + 0.18f * abs(sin(t * 2.2f)) * amt,
                rotationZDeg = (t * 126f * amt) % 360f
            )
            EffectShaderCode.MOTION_TRAIL,
            EffectShaderCode.AFTERIMAGE,
            EffectShaderCode.GHOST_TRAIL,
            EffectShaderCode.ECHO,
            EffectShaderCode.DOUBLE_VISION -> LiveMotionTransform(
                scaleX = 1.03f,
                scaleY = 1.03f,
                translationXFraction = sin(t * 2.8f) * 0.014f * amt
            )
            EffectShaderCode.MIRROR -> LiveMotionTransform(scaleX = -1f, scaleY = 1f)
            EffectShaderCode.KALEIDOSCOPE -> LiveMotionTransform(
                scaleX = 1.14f,
                scaleY = 1.14f,
                rotationZDeg = sin(t * 0.9f) * 14f * amt
            )
            else -> LiveMotionTransform()
        }
    }

    fun computeFallbackBlurDp(effectCode: Int, intensity: Float): Float {
        val amt = intensity.coerceIn(0f, 1f)
        if (amt <= 0.02f) return 0f
        return when (effectCode) {
            EffectShaderCode.BOKEH -> 10f * amt
            EffectShaderCode.BACKGROUND_BLUR,
            EffectShaderCode.FOCUS_BLUR -> 12f * amt
            EffectShaderCode.MOTION_BLUR,
            EffectShaderCode.BLUR_MOTION,
            EffectShaderCode.DIR_MOTION_BLUR,
            EffectShaderCode.RADIAL_MOTION_BLUR -> 5.5f * amt
            EffectShaderCode.DREAM,
            EffectShaderCode.SOFT_GLOW -> 2.8f * amt
            else -> 0f
        }
    }

    fun computeFallbackColorMatrix(
        filterName: String,
        filterIntensity: Float = 1f,
        effectCode: Int = EffectShaderCode.NONE,
        effectIntensity: Float = 1f,
        timeSec: Float = 0f,
        extraBrightness: Float = 0f,
        extraContrast: Float = 1f,
        extraSaturation: Float = 1f,
        extraWarmth: Float = 0f,
        beauty: BeautySettings = BeautySettings(enabled = false),
        beautyShaderOverride: Boolean = false
    ): ColorMatrix? {
        val preset = VideoFilterCatalog.findByName(filterName)
        val hasFilterTransform = (preset.id != "original" && filterIntensity > 0.01f) ||
            (beautyShaderOverride && beauty.enabled && beauty.activeFactor > 0.01f) ||
            abs(extraBrightness) > 0.015f ||
            abs(extraContrast - 1f) > 0.015f ||
            abs(extraSaturation - 1f) > 0.015f ||
            abs(extraWarmth) > 0.015f

        val amt = effectIntensity.coerceIn(0f, 1f)
        val hasEffectColorTransform = amt > 0.01f && effectCode in setOf(
            EffectShaderCode.THERMAL,
            EffectShaderCode.NEGATIVE,
            EffectShaderCode.RETRO_FILM,
            EffectShaderCode.VIS_VINTAGE,
            EffectShaderCode.VIS_CINEMATIC,
            EffectShaderCode.GLOW,
            EffectShaderCode.SOFT_GLOW,
            EffectShaderCode.DREAM,
            EffectShaderCode.NEON_GLOW,
            EffectShaderCode.FLASH,
            EffectShaderCode.STROBE,
            EffectShaderCode.COLOR_FLICKER,
            EffectShaderCode.SCREEN_FLICKER,
            EffectShaderCode.LIGHT_FLICKER
        )

        if (!hasFilterTransform && !hasEffectColorTransform) {
            return null
        }

        val bf = if (beautyShaderOverride && beauty.enabled) beauty.activeFactor else 0f
        val matrix = if (hasFilterTransform) {
            VideoFilterCatalog.computeColorMatrix(
                filterName = filterName,
                filterIntensity = filterIntensity,
                extraBrightness = extraBrightness,
                extraContrast = extraContrast,
                extraSaturation = extraSaturation,
                extraWarmth = extraWarmth,
                beautyBrightnessBoost = if (bf > 0f) beauty.brightnessBoost * bf else 0f,
                beautyWarmth = if (bf > 0f) beauty.skinToneWarmth * bf else 0f
            )
        } else {
            ColorMatrix()
        }

        if (hasEffectColorTransform) {
            when (effectCode) {
                EffectShaderCode.NEGATIVE -> {
                    val s = 1f - 2f * amt
                    val off = 255f * amt
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                s, 0f, 0f, 0f, off,
                                0f, s, 0f, 0f, off,
                                0f, 0f, s, 0f, off,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                EffectShaderCode.THERMAL -> {
                    // False-color infrared/thermal response: high contrast + warm-magenta/orange remap
                    val c = 1f + 0.55f * amt
                    val tr = 128f * (1f - c)
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                c * (1f + 0.65f * amt), -0.35f * amt, 0.25f * amt, 0f, tr + 24f * amt,
                                0.30f * amt, c * (1f - 0.15f * amt), -0.45f * amt, 0f, tr,
                                -0.45f * amt, 0.20f * amt, c * (1f + 0.45f * amt), 0f, tr + 36f * amt,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                EffectShaderCode.RETRO_FILM,
                EffectShaderCode.VIS_VINTAGE -> {
                    val s = 0.52f * amt
                    val inv = 1f - s
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                inv + 0.393f * s, 0.769f * s, 0.189f * s, 0f, 10f * amt,
                                0.349f * s, inv + 0.686f * s, 0.168f * s, 0f, 4f * amt,
                                0.272f * s, 0.534f * s, inv + 0.131f * s, 0f, -6f * amt,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                EffectShaderCode.VIS_CINEMATIC -> {
                    val c = 1f + 0.24f * amt
                    val tr = 128f * (1f - c)
                    matrix.postConcat(ColorMatrix().apply { setSaturation(1f - 0.14f * amt) })
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                c * 1.06f, 0f, 0f, 0f, tr,
                                0f, c * 1.01f, 0f, 0f, tr,
                                0f, 0f, c * 0.94f, 0f, tr + 10f * amt,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                EffectShaderCode.GLOW,
                EffectShaderCode.SOFT_GLOW,
                EffectShaderCode.DREAM -> {
                    val lift = (if (effectCode == EffectShaderCode.DREAM) 20f else 15f) * amt
                    val sat = if (effectCode == EffectShaderCode.DREAM) 1f + 0.12f * amt else 1f + 0.08f * amt
                    matrix.postConcat(ColorMatrix().apply { setSaturation(sat) })
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                1.03f, 0f, 0f, 0f, lift,
                                0f, 1.01f, 0f, 0f, lift * 0.9f,
                                0f, 0f, if (effectCode == EffectShaderCode.DREAM) 1.08f else 1.0f, 0f, lift,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                EffectShaderCode.NEON_GLOW -> {
                    matrix.postConcat(ColorMatrix().apply { setSaturation(1f + 0.55f * amt) })
                    val c = 1f + 0.20f * amt
                    val tr = 128f * (1f - c)
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                c, 0f, 0f, 0f, tr,
                                0f, c * 1.04f, 0f, 0f, tr,
                                0f, 0f, c * 1.14f, 0f, tr + 12f * amt,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                EffectShaderCode.FLASH -> {
                    val p = (1f - ((timeSec * 1.25f) % 1f) * 3f).coerceAtLeast(0f)
                    val lift = p * p * 175f * amt
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                1f, 0f, 0f, 0f, lift,
                                0f, 1f, 0f, 0f, lift,
                                0f, 0f, 1f, 0f, lift,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                EffectShaderCode.STROBE -> {
                    val on = if (((timeSec * 8f) % 1f) >= 0.5f) 1f else 0f
                    val gain = 0.78f + 0.52f * on * amt
                    val lift = 36f * on * amt
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                gain, 0f, 0f, 0f, lift,
                                0f, gain, 0f, 0f, lift,
                                0f, 0f, gain, 0f, lift,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                EffectShaderCode.COLOR_FLICKER -> {
                    val phase = timeSec * 14f
                    val rGain = 1f + 0.26f * sin(phase) * amt
                    val gGain = 1f + 0.26f * sin(phase + (2.0 * PI / 3.0).toFloat()) * amt
                    val bGain = 1f + 0.26f * sin(phase + (4.0 * PI / 3.0).toFloat()) * amt
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                rGain, 0f, 0f, 0f, 0f,
                                0f, gGain, 0f, 0f, 0f,
                                0f, 0f, bGain, 0f, 0f,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                EffectShaderCode.SCREEN_FLICKER,
                EffectShaderCode.LIGHT_FLICKER -> {
                    val gain = 1f + (sin(timeSec * 38f) * 0.20f + sin(timeSec * 17f) * 0.12f) * amt
                    matrix.postConcat(
                        ColorMatrix(
                            floatArrayOf(
                                gain, 0f, 0f, 0f, 0f,
                                0f, gain, 0f, 0f, 0f,
                                0f, 0f, gain, 0f, 0f,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
            }
        }
        return matrix
    }

    fun isIdentityVisualAdjustment(
        filterName: String,
        filterIntensity: Float,
        effectCode: Int,
        effectIntensity: Float,
        beauty: BeautySettings = BeautySettings(enabled = false),
        beautyShaderOverride: Boolean = false,
        extraBrightness: Float = 0f,
        extraContrast: Float = 1f,
        extraSaturation: Float = 1f,
        extraWarmth: Float = 0f
    ): Boolean {
        val uniforms = VideoFilterCatalog.toShaderUniforms(
            filterName = filterName,
            filterIntensity = filterIntensity,
            beauty = beauty,
            beautyShaderOverride = beautyShaderOverride
        )
        val hasExtra = abs(extraBrightness) > 0.01f ||
            abs(extraContrast - 1f) > 0.01f ||
            abs(extraSaturation - 1f) > 0.01f ||
            abs(extraWarmth) > 0.01f
        val hasEffectColor = effectCode != EffectShaderCode.NONE &&
            effectIntensity > 0.01f &&
            (requiresTimeVaryingColorMatrix(effectCode) ||
                computeFallbackBlurDp(effectCode, effectIntensity) > 0.5f ||
                effectCode in setOf(
                    EffectShaderCode.THERMAL,
                    EffectShaderCode.NEGATIVE,
                    EffectShaderCode.RETRO_FILM,
                    EffectShaderCode.VIS_VINTAGE,
                    EffectShaderCode.VIS_CINEMATIC,
                    EffectShaderCode.GLOW,
                    EffectShaderCode.SOFT_GLOW,
                    EffectShaderCode.DREAM,
                    EffectShaderCode.NEON_GLOW,
                    EffectShaderCode.RAINBOW,
                    EffectShaderCode.PRISM,
                    EffectShaderCode.VIGNETTE
                ))
        return uniforms.isIdentity && !hasExtra && !hasEffectColor
    }

    private val viewsWithActiveRenderEffect = Collections.synchronizedMap(WeakHashMap<View, Boolean>())

    /**
     * Applies GPU-composited [RenderEffect] (API 31+) directly to hardware-accelerated
     * TextureViews (`PreviewView` in `COMPATIBLE` mode and `PlayerView` with `texture_view`)
     * with zero CPU pixel copy and zero layer-type glitches.
     */
    fun applyViewRenderEffect(
        view: View,
        colorMatrix: ColorMatrix?,
        blurDp: Float
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val colorFx = colorMatrix?.let {
            RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(it))
        }
        val blurPx = (blurDp * view.resources.displayMetrics.density).coerceIn(0f, 48f)
        val blurFx = if (blurPx > 0.5f) {
            RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
        } else {
            null
        }
        val combined = when {
            colorFx != null && blurFx != null -> RenderEffect.createChainEffect(colorFx, blurFx)
            colorFx != null -> colorFx
            else -> blurFx
        }
        if (combined == null) {
            if (viewsWithActiveRenderEffect.remove(view) == true) {
                view.setRenderEffect(null)
            }
            return
        }
        viewsWithActiveRenderEffect[view] = true
        view.setRenderEffect(combined)
    }
}
