package com.example.core.camera

import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.ScaleAndRotateTransformation

enum class EffectDomain(val label: String) {
    MOTION("Motion"),
    VISUAL("Visual"),
    AR_FACE("Face AR")
}

/**
 * Identifies the live GPU shader effect family executed by [BladeCameraFilterProcessor].
 * Code 0 means disabled (exact identity pass-through).
 */
object EffectShaderCode {
    const val NONE = 0

    // Motion Effects (1..45)
    const val SMOOTH_MOTION = 1
    const val MOTION_BLUR = 2
    const val SLOW_MOTION = 3
    const val FAST_MOTION = 4
    const val SPEED_UP = 5
    const val SPEED_RAMP = 6
    const val SPEED_TRANSITION = 7
    const val CAMERA_SHAKE = 8
    const val MICRO_SHAKE = 9
    const val HANDHELD_SHAKE = 10
    const val ZOOM_IN = 11
    const val ZOOM_OUT = 12
    const val DYNAMIC_ZOOM = 13
    const val PUNCH_ZOOM = 14
    const val ZOOM_SHAKE = 15
    const val DOLLY_IN = 16
    const val DOLLY_OUT = 17
    const val PAN_LEFT = 18
    const val PAN_RIGHT = 19
    const val PAN_UP = 20
    const val PAN_DOWN = 21
    const val TILT_UP = 22
    const val TILT_DOWN = 23
    const val SPIN = 24
    const val ROTATE = 25
    const val ROTATE_3D = 26
    const val BOUNCE = 27
    const val PULSE = 28
    const val WIGGLE = 29
    const val SWING = 30
    const val JITTER = 31
    const val VIBRATE = 32
    const val FLOATING_MOTION = 33
    const val WAVE_MOTION = 34
    const val ELASTIC_MOTION = 35
    const val SHAKE_ZOOM = 36
    const val SPIN_ZOOM = 37
    const val BLUR_MOTION = 38
    const val DIR_MOTION_BLUR = 39
    const val RADIAL_MOTION_BLUR = 40
    const val MOTION_TRAIL = 41
    const val AFTERIMAGE = 42
    const val GHOST_TRAIL = 43
    const val ECHO = 44
    const val DOUBLE_VISION = 45

    // Visual Effects (46..79)
    const val FLASH = 46
    const val STROBE = 47
    const val LIGHT_LEAK = 48
    const val LENS_FLARE = 49
    const val GLOW = 50
    const val NEON_GLOW = 51
    const val SPARKLE = 52
    const val GLITTER = 53
    const val BOKEH = 54
    const val BACKGROUND_BLUR = 55
    const val FOCUS_BLUR = 56
    const val VIGNETTE = 57
    const val FILM_GRAIN = 58
    const val RETRO_FILM = 59
    const val VHS = 60
    const val GLITCH = 61
    const val RGB_SHIFT = 62
    const val CHROMATIC_ABERRATION = 63
    const val COLOR_FLICKER = 64
    const val SCREEN_FLICKER = 65
    const val LIGHT_FLICKER = 66
    const val RAINBOW = 67
    const val PRISM = 68
    const val DREAM = 69
    const val SOFT_GLOW = 70
    const val VIS_CINEMATIC = 71
    const val VIS_VINTAGE = 72
    const val THERMAL = 73
    const val NEGATIVE = 74
    const val MIRROR = 75
    const val KALEIDOSCOPE = 76
    const val FREEZE_FRAME = 77
    const val PARTICLE_EFFECT = 78
    const val DUST = 79
}

enum class EffectPreviewKind {
    NONE,
    ZOOM_IN,
    ZOOM_OUT,
    SHAKE,
    PAN_H,
    PAN_V,
    ROTATE,
    TILT_3D,
    WAVE,
    BLUR_DIR,
    BLUR_RADIAL,
    TRAIL_ECHO,
    SPEED_SLOW,
    SPEED_FAST,
    FLASH_STROBE,
    LIGHT_LEAK,
    FLARE,
    GLOW,
    NEON,
    SPARKLE,
    BOKEH_BLUR,
    VIGNETTE,
    GRAIN_FILM,
    VHS,
    GLITCH_RGB,
    FLICKER,
    RAINBOW_PRISM,
    THERMAL,
    NEGATIVE,
    MIRROR,
    KALEIDOSCOPE,
    FREEZE,
    PARTICLES,
    AR_FACE
}

data class CameraEffectSpec(
    val id: String,
    val name: String,
    val domain: EffectDomain,
    val shaderCode: Int,
    val previewKind: EffectPreviewKind,
    val accentHex: Long,
    val recommendedSpeed: Float? = null,
    val needsTemporalBuffer: Boolean = false,
    val arEffect: ArEffectType = ArEffectType.NONE
) {
    val category: String get() = domain.label
}

data class CameraEffectUniforms(
    val effectCode: Int = EffectShaderCode.NONE,
    val intensity: Float = 1f,
    val needsTemporalBuffer: Boolean = false
)

object VideoEffectsCatalog {

    val motionEffects: List<CameraEffectSpec> = listOf(
        CameraEffectSpec("eff_smooth_motion", "Smooth Motion", EffectDomain.MOTION, EffectShaderCode.SMOOTH_MOTION, EffectPreviewKind.WAVE, 0xFF38BDF8),
        CameraEffectSpec("eff_motion_blur", "Motion Blur", EffectDomain.MOTION, EffectShaderCode.MOTION_BLUR, EffectPreviewKind.BLUR_DIR, 0xFF60A5FA),
        CameraEffectSpec("eff_slow_motion", "Slow Motion", EffectDomain.MOTION, EffectShaderCode.SLOW_MOTION, EffectPreviewKind.SPEED_SLOW, 0xFF22D3EE, recommendedSpeed = 0.5f),
        CameraEffectSpec("eff_fast_motion", "Fast Motion", EffectDomain.MOTION, EffectShaderCode.FAST_MOTION, EffectPreviewKind.SPEED_FAST, 0xFFF97316, recommendedSpeed = 2.0f),
        CameraEffectSpec("eff_speed_up", "Speed Up", EffectDomain.MOTION, EffectShaderCode.SPEED_UP, EffectPreviewKind.SPEED_FAST, 0xFFEF4444, recommendedSpeed = 2.5f),
        CameraEffectSpec("eff_speed_ramp", "Speed Ramp", EffectDomain.MOTION, EffectShaderCode.SPEED_RAMP, EffectPreviewKind.SPEED_FAST, 0xFFEC4899, recommendedSpeed = 1.5f),
        CameraEffectSpec("eff_speed_transition", "Speed Transition", EffectDomain.MOTION, EffectShaderCode.SPEED_TRANSITION, EffectPreviewKind.SPEED_FAST, 0xFFA855F7, recommendedSpeed = 1.35f),
        CameraEffectSpec("eff_camera_shake", "Camera Shake", EffectDomain.MOTION, EffectShaderCode.CAMERA_SHAKE, EffectPreviewKind.SHAKE, 0xFFF43F5E),
        CameraEffectSpec("eff_micro_shake", "Micro Shake", EffectDomain.MOTION, EffectShaderCode.MICRO_SHAKE, EffectPreviewKind.SHAKE, 0xFFFB7185),
        CameraEffectSpec("eff_handheld_shake", "Handheld Shake", EffectDomain.MOTION, EffectShaderCode.HANDHELD_SHAKE, EffectPreviewKind.SHAKE, 0xFFF59E0B),
        CameraEffectSpec("eff_zoom_in", "Zoom In", EffectDomain.MOTION, EffectShaderCode.ZOOM_IN, EffectPreviewKind.ZOOM_IN, 0xFF0EA5E9),
        CameraEffectSpec("eff_zoom_out", "Zoom Out", EffectDomain.MOTION, EffectShaderCode.ZOOM_OUT, EffectPreviewKind.ZOOM_OUT, 0xFF6366F1),
        CameraEffectSpec("eff_dynamic_zoom", "Dynamic Zoom", EffectDomain.MOTION, EffectShaderCode.DYNAMIC_ZOOM, EffectPreviewKind.ZOOM_IN, 0xFF14B8A6),
        CameraEffectSpec("eff_punch_zoom", "Punch Zoom", EffectDomain.MOTION, EffectShaderCode.PUNCH_ZOOM, EffectPreviewKind.ZOOM_IN, 0xFFE11D48),
        CameraEffectSpec("eff_zoom_shake", "Zoom Shake", EffectDomain.MOTION, EffectShaderCode.ZOOM_SHAKE, EffectPreviewKind.SHAKE, 0xFFF43F5E),
        CameraEffectSpec("eff_dolly_in", "Dolly In", EffectDomain.MOTION, EffectShaderCode.DOLLY_IN, EffectPreviewKind.ZOOM_IN, 0xFF06B6D4),
        CameraEffectSpec("eff_dolly_out", "Dolly Out", EffectDomain.MOTION, EffectShaderCode.DOLLY_OUT, EffectPreviewKind.ZOOM_OUT, 0xFF3B82F6),
        CameraEffectSpec("eff_pan_left", "Pan Left", EffectDomain.MOTION, EffectShaderCode.PAN_LEFT, EffectPreviewKind.PAN_H, 0xFF10B981),
        CameraEffectSpec("eff_pan_right", "Pan Right", EffectDomain.MOTION, EffectShaderCode.PAN_RIGHT, EffectPreviewKind.PAN_H, 0xFF34D399),
        CameraEffectSpec("eff_pan_up", "Pan Up", EffectDomain.MOTION, EffectShaderCode.PAN_UP, EffectPreviewKind.PAN_V, 0xFF2DD4BF),
        CameraEffectSpec("eff_pan_down", "Pan Down", EffectDomain.MOTION, EffectShaderCode.PAN_DOWN, EffectPreviewKind.PAN_V, 0xFF0EA5E9),
        CameraEffectSpec("eff_tilt_up", "Tilt Up", EffectDomain.MOTION, EffectShaderCode.TILT_UP, EffectPreviewKind.TILT_3D, 0xFF818CF8),
        CameraEffectSpec("eff_tilt_down", "Tilt Down", EffectDomain.MOTION, EffectShaderCode.TILT_DOWN, EffectPreviewKind.TILT_3D, 0xFFA78BFA),
        CameraEffectSpec("eff_spin", "Spin", EffectDomain.MOTION, EffectShaderCode.SPIN, EffectPreviewKind.ROTATE, 0xFFF472B6),
        CameraEffectSpec("eff_rotate", "Rotate", EffectDomain.MOTION, EffectShaderCode.ROTATE, EffectPreviewKind.ROTATE, 0xFFE879F9),
        CameraEffectSpec("eff_3d_rotate", "3D Rotate", EffectDomain.MOTION, EffectShaderCode.ROTATE_3D, EffectPreviewKind.TILT_3D, 0xFFC084FC),
        CameraEffectSpec("eff_bounce", "Bounce", EffectDomain.MOTION, EffectShaderCode.BOUNCE, EffectPreviewKind.PAN_V, 0xFFFBBF24),
        CameraEffectSpec("eff_pulse", "Pulse", EffectDomain.MOTION, EffectShaderCode.PULSE, EffectPreviewKind.ZOOM_IN, 0xFFFB7185),
        CameraEffectSpec("eff_wiggle", "Wiggle", EffectDomain.MOTION, EffectShaderCode.WIGGLE, EffectPreviewKind.WAVE, 0xFF34D399),
        CameraEffectSpec("eff_swing", "Swing", EffectDomain.MOTION, EffectShaderCode.SWING, EffectPreviewKind.ROTATE, 0xFFFACC15),
        CameraEffectSpec("eff_jitter", "Jitter", EffectDomain.MOTION, EffectShaderCode.JITTER, EffectPreviewKind.SHAKE, 0xFFF87171),
        CameraEffectSpec("eff_vibrate", "Vibrate", EffectDomain.MOTION, EffectShaderCode.VIBRATE, EffectPreviewKind.SHAKE, 0xFFFB923C),
        CameraEffectSpec("eff_floating_motion", "Floating Motion", EffectDomain.MOTION, EffectShaderCode.FLOATING_MOTION, EffectPreviewKind.WAVE, 0xFF7DD3FC),
        CameraEffectSpec("eff_wave_motion", "Wave Motion", EffectDomain.MOTION, EffectShaderCode.WAVE_MOTION, EffectPreviewKind.WAVE, 0xFF38BDF8),
        CameraEffectSpec("eff_elastic_motion", "Elastic Motion", EffectDomain.MOTION, EffectShaderCode.ELASTIC_MOTION, EffectPreviewKind.WAVE, 0xFFF472B6),
        CameraEffectSpec("eff_shake_zoom", "Shake Zoom", EffectDomain.MOTION, EffectShaderCode.SHAKE_ZOOM, EffectPreviewKind.SHAKE, 0xFFEF4444),
        CameraEffectSpec("eff_spin_zoom", "Spin Zoom", EffectDomain.MOTION, EffectShaderCode.SPIN_ZOOM, EffectPreviewKind.ROTATE, 0xFFD946EF),
        CameraEffectSpec("eff_blur_motion", "Blur Motion", EffectDomain.MOTION, EffectShaderCode.BLUR_MOTION, EffectPreviewKind.BLUR_DIR, 0xFF93C5FD),
        CameraEffectSpec("eff_dir_motion_blur", "Directional Motion Blur", EffectDomain.MOTION, EffectShaderCode.DIR_MOTION_BLUR, EffectPreviewKind.BLUR_DIR, 0xFF60A5FA),
        CameraEffectSpec("eff_radial_motion_blur", "Radial Motion Blur", EffectDomain.MOTION, EffectShaderCode.RADIAL_MOTION_BLUR, EffectPreviewKind.BLUR_RADIAL, 0xFF38BDF8),
        CameraEffectSpec("eff_motion_trail", "Motion Trail", EffectDomain.MOTION, EffectShaderCode.MOTION_TRAIL, EffectPreviewKind.TRAIL_ECHO, 0xFFC084FC, needsTemporalBuffer = true),
        CameraEffectSpec("eff_afterimage", "Afterimage", EffectDomain.MOTION, EffectShaderCode.AFTERIMAGE, EffectPreviewKind.TRAIL_ECHO, 0xFFF472B6, needsTemporalBuffer = true),
        CameraEffectSpec("eff_ghost_trail", "Ghost Trail", EffectDomain.MOTION, EffectShaderCode.GHOST_TRAIL, EffectPreviewKind.TRAIL_ECHO, 0xFFA5B4FC, needsTemporalBuffer = true),
        CameraEffectSpec("eff_echo", "Echo", EffectDomain.MOTION, EffectShaderCode.ECHO, EffectPreviewKind.TRAIL_ECHO, 0xFF2DD4BF, needsTemporalBuffer = true),
        CameraEffectSpec("eff_double_vision", "Double Vision", EffectDomain.MOTION, EffectShaderCode.DOUBLE_VISION, EffectPreviewKind.TRAIL_ECHO, 0xFF22D3EE)
    )

    val visualEffects: List<CameraEffectSpec> = listOf(
        CameraEffectSpec("eff_flash", "Flash", EffectDomain.VISUAL, EffectShaderCode.FLASH, EffectPreviewKind.FLASH_STROBE, 0xFFFEF08A),
        CameraEffectSpec("eff_strobe", "Strobe", EffectDomain.VISUAL, EffectShaderCode.STROBE, EffectPreviewKind.FLASH_STROBE, 0xFFFFFFFF),
        CameraEffectSpec("eff_light_leak", "Light Leak", EffectDomain.VISUAL, EffectShaderCode.LIGHT_LEAK, EffectPreviewKind.LIGHT_LEAK, 0xFFFB923C),
        CameraEffectSpec("eff_lens_flare", "Lens Flare", EffectDomain.VISUAL, EffectShaderCode.LENS_FLARE, EffectPreviewKind.FLARE, 0xFFFDE047),
        CameraEffectSpec("eff_glow", "Glow", EffectDomain.VISUAL, EffectShaderCode.GLOW, EffectPreviewKind.GLOW, 0xFFFCE7F3),
        CameraEffectSpec("eff_neon_glow", "Neon Glow", EffectDomain.VISUAL, EffectShaderCode.NEON_GLOW, EffectPreviewKind.NEON, 0xFF22D3EE),
        CameraEffectSpec("eff_sparkle", "Sparkle", EffectDomain.VISUAL, EffectShaderCode.SPARKLE, EffectPreviewKind.SPARKLE, 0xFFFACC15),
        CameraEffectSpec("eff_glitter", "Glitter", EffectDomain.VISUAL, EffectShaderCode.GLITTER, EffectPreviewKind.SPARKLE, 0xFFF9A8D4),
        CameraEffectSpec("eff_bokeh", "Bokeh", EffectDomain.VISUAL, EffectShaderCode.BOKEH, EffectPreviewKind.BOKEH_BLUR, 0xFFFDE68A),
        CameraEffectSpec("eff_bg_blur", "Background Blur", EffectDomain.VISUAL, EffectShaderCode.BACKGROUND_BLUR, EffectPreviewKind.BOKEH_BLUR, 0xFF93C5FD),
        CameraEffectSpec("eff_focus_blur", "Focus Blur", EffectDomain.VISUAL, EffectShaderCode.FOCUS_BLUR, EffectPreviewKind.BOKEH_BLUR, 0xFF60A5FA),
        CameraEffectSpec("eff_vignette", "Vignette", EffectDomain.VISUAL, EffectShaderCode.VIGNETTE, EffectPreviewKind.VIGNETTE, 0xFF475569),
        CameraEffectSpec("eff_film_grain", "Film Grain", EffectDomain.VISUAL, EffectShaderCode.FILM_GRAIN, EffectPreviewKind.GRAIN_FILM, 0xFFD97706),
        CameraEffectSpec("eff_retro_film", "Retro Film", EffectDomain.VISUAL, EffectShaderCode.RETRO_FILM, EffectPreviewKind.GRAIN_FILM, 0xFFF59E0B),
        CameraEffectSpec("eff_vhs", "VHS", EffectDomain.VISUAL, EffectShaderCode.VHS, EffectPreviewKind.VHS, 0xFFEC4899),
        CameraEffectSpec("eff_glitch", "Glitch", EffectDomain.VISUAL, EffectShaderCode.GLITCH, EffectPreviewKind.GLITCH_RGB, 0xFF06B6D4),
        CameraEffectSpec("eff_rgb_shift", "RGB Shift", EffectDomain.VISUAL, EffectShaderCode.RGB_SHIFT, EffectPreviewKind.GLITCH_RGB, 0xFFF43F5E),
        CameraEffectSpec("eff_chromatic_ab", "Chromatic Aberration", EffectDomain.VISUAL, EffectShaderCode.CHROMATIC_ABERRATION, EffectPreviewKind.GLITCH_RGB, 0xFF3B82F6),
        CameraEffectSpec("eff_color_flicker", "Color Flicker", EffectDomain.VISUAL, EffectShaderCode.COLOR_FLICKER, EffectPreviewKind.FLICKER, 0xFFA855F7),
        CameraEffectSpec("eff_screen_flicker", "Screen Flicker", EffectDomain.VISUAL, EffectShaderCode.SCREEN_FLICKER, EffectPreviewKind.FLICKER, 0xFFE2E8F0),
        CameraEffectSpec("eff_light_flicker", "Light Flicker", EffectDomain.VISUAL, EffectShaderCode.LIGHT_FLICKER, EffectPreviewKind.FLICKER, 0xFFFEF08A),
        CameraEffectSpec("eff_rainbow", "Rainbow", EffectDomain.VISUAL, EffectShaderCode.RAINBOW, EffectPreviewKind.RAINBOW_PRISM, 0xFFEC4899),
        CameraEffectSpec("eff_prism", "Prism", EffectDomain.VISUAL, EffectShaderCode.PRISM, EffectPreviewKind.RAINBOW_PRISM, 0xFF38BDF8),
        CameraEffectSpec("eff_dream", "Dream", EffectDomain.VISUAL, EffectShaderCode.DREAM, EffectPreviewKind.GLOW, 0xFFC084FC),
        CameraEffectSpec("eff_soft_glow", "Soft Glow", EffectDomain.VISUAL, EffectShaderCode.SOFT_GLOW, EffectPreviewKind.GLOW, 0xFFFECDD3),
        CameraEffectSpec("eff_vis_cinematic", "Cinematic", EffectDomain.VISUAL, EffectShaderCode.VIS_CINEMATIC, EffectPreviewKind.VIGNETTE, 0xFF0E7490),
        CameraEffectSpec("eff_vis_vintage", "Vintage", EffectDomain.VISUAL, EffectShaderCode.VIS_VINTAGE, EffectPreviewKind.GRAIN_FILM, 0xFFB45309),
        CameraEffectSpec("eff_thermal", "Thermal", EffectDomain.VISUAL, EffectShaderCode.THERMAL, EffectPreviewKind.THERMAL, 0xFFEF4444),
        CameraEffectSpec("eff_negative", "Negative", EffectDomain.VISUAL, EffectShaderCode.NEGATIVE, EffectPreviewKind.NEGATIVE, 0xFF38BDF8),
        CameraEffectSpec("eff_mirror", "Mirror", EffectDomain.VISUAL, EffectShaderCode.MIRROR, EffectPreviewKind.MIRROR, 0xFF2DD4BF),
        CameraEffectSpec("eff_kaleidoscope", "Kaleidoscope", EffectDomain.VISUAL, EffectShaderCode.KALEIDOSCOPE, EffectPreviewKind.KALEIDOSCOPE, 0xFFD946EF),
        CameraEffectSpec("eff_freeze_frame", "Freeze Frame", EffectDomain.VISUAL, EffectShaderCode.FREEZE_FRAME, EffectPreviewKind.FREEZE, 0xFF38BDF8, needsTemporalBuffer = true),
        CameraEffectSpec("eff_particle", "Particle Effect", EffectDomain.VISUAL, EffectShaderCode.PARTICLE_EFFECT, EffectPreviewKind.PARTICLES, 0xFFFDE047),
        CameraEffectSpec("eff_dust", "Dust", EffectDomain.VISUAL, EffectShaderCode.DUST, EffectPreviewKind.PARTICLES, 0xFFD6D3D1)
    )

    val arFaceEffects: List<CameraEffectSpec> = listOf(
        CameraEffectSpec("eff_neon", "Neon Halo", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFF22D3EE, arEffect = ArEffectType.SPARKLE_HALO),
        CameraEffectSpec("eff_cat", "Cat Ears", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFFF9A8D4, arEffect = ArEffectType.CAT_EARS),
        CameraEffectSpec("eff_puppy", "Puppy", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFFF59E0B, arEffect = ArEffectType.PUPPY),
        CameraEffectSpec("eff_bunny", "Bunny", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFFEC4899, arEffect = ArEffectType.BUNNY),
        CameraEffectSpec("eff_bear", "Bear", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFFB45309, arEffect = ArEffectType.BEAR),
        CameraEffectSpec("eff_eyes", "Big Eyes", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFF38BDF8, arEffect = ArEffectType.BIG_EYES),
        CameraEffectSpec("eff_morph", "Funny Morph", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFFFACC15, arEffect = ArEffectType.FUNNY_MORPH),
        CameraEffectSpec("eff_emoji", "Emoji Pop", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFFA855F7, arEffect = ArEffectType.EMOJI_BURST),
        CameraEffectSpec("eff_shades", "Neon Shades", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFFE11D48, arEffect = ArEffectType.NEON_SHADES),
        CameraEffectSpec("eff_crown", "Royal Crown", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFFFACC15, arEffect = ArEffectType.CROWN),
        CameraEffectSpec("eff_cyber", "Cyber Visor", EffectDomain.AR_FACE, EffectShaderCode.NONE, EffectPreviewKind.AR_FACE, 0xFF06B6D4, arEffect = ArEffectType.CYBER_MASK)
    )

    val allEffects: List<CameraEffectSpec> = motionEffects + visualEffects + arFaceEffects

    fun effectsForDomain(domain: EffectDomain): List<CameraEffectSpec> = when (domain) {
        EffectDomain.MOTION -> motionEffects
        EffectDomain.VISUAL -> visualEffects
        EffectDomain.AR_FACE -> arFaceEffects
    }

    private val effectAliases: Map<String, String> = mapOf(
        "blur" to "eff_bg_blur",
        "soft blur" to "eff_focus_blur",
        "background blur" to "eff_bg_blur",
        "color overlay" to "eff_rainbow",
        "overlay" to "eff_rainbow",
        "shake" to "eff_camera_shake",
        "zoom pulse" to "eff_punch_zoom",
        "slow zoom" to "eff_zoom_in",
        "zoom" to "eff_dynamic_zoom",
        "grain" to "eff_film_grain"
    )

    fun findById(id: String?): CameraEffectSpec? =
        if (id.isNullOrBlank()) null else allEffects.firstOrNull { it.id == id }

    fun findByName(name: String?): CameraEffectSpec? {
        if (name.isNullOrBlank()) return null
        val trimmed = name.trim()
        allEffects.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.let { return it }
        val aliasId = effectAliases[trimmed.lowercase()] ?: return null
        return findById(aliasId)
    }

    fun toEffectUniforms(spec: CameraEffectSpec?, intensity: Float = 1f): CameraEffectUniforms {
        if (spec == null || spec.shaderCode == EffectShaderCode.NONE) {
            return CameraEffectUniforms(effectCode = EffectShaderCode.NONE, intensity = 0f, needsTemporalBuffer = false)
        }
        return CameraEffectUniforms(
            effectCode = spec.shaderCode,
            intensity = intensity.coerceIn(0f, 1f),
            needsTemporalBuffer = spec.needsTemporalBuffer
        )
    }

    /**
     * Converts visual/color/mirror fallback camera effects into Media3 [Effect] instances
     * so clips recorded while GPU CameraEffect fallback was active still bake their look on export.
     */
    @OptIn(UnstableApi::class)
    fun buildMedia3Effects(effectCode: Int, intensity: Float = 1f): List<Effect> {
        val amt = intensity.coerceIn(0f, 1f)
        if (effectCode == EffectShaderCode.NONE || amt <= 0.01f) return emptyList()
        return when (effectCode) {
            EffectShaderCode.NEGATIVE -> listOf(RgbFilter.createInvertedFilter())
            EffectShaderCode.THERMAL -> listOf(
                Contrast((0.45f * amt).coerceIn(0f, 0.8f)),
                HslAdjustment.Builder().adjustSaturation((55f * amt).coerceIn(0f, 100f)).build(),
                RgbAdjustment.Builder()
                    .setRedScale((1f + 0.35f * amt).coerceIn(1f, 1.5f))
                    .setBlueScale((1f + 0.20f * amt).coerceIn(1f, 1.5f))
                    .build()
            )
            EffectShaderCode.RETRO_FILM,
            EffectShaderCode.VIS_VINTAGE -> listOf(
                Contrast((-0.08f * amt).coerceIn(-0.4f, 0f)),
                HslAdjustment.Builder().adjustSaturation((-28f * amt).coerceIn(-100f, 0f)).build(),
                RgbAdjustment.Builder()
                    .setRedScale((1f + 0.16f * amt).coerceIn(0.8f, 1.4f))
                    .setBlueScale((1f - 0.18f * amt).coerceIn(0.6f, 1.2f))
                    .build()
            )
            EffectShaderCode.VIS_CINEMATIC -> listOf(
                Contrast((0.22f * amt).coerceIn(0f, 0.6f)),
                HslAdjustment.Builder().adjustSaturation((-12f * amt).coerceIn(-100f, 0f)).build(),
                RgbAdjustment.Builder()
                    .setRedScale((1f + 0.08f * amt).coerceIn(0.8f, 1.3f))
                    .setBlueScale((1f + 0.06f * amt).coerceIn(0.8f, 1.3f))
                    .build()
            )
            EffectShaderCode.GLOW,
            EffectShaderCode.SOFT_GLOW,
            EffectShaderCode.DREAM -> listOf(
                Brightness((0.12f * amt).coerceIn(0f, 0.4f)),
                HslAdjustment.Builder().adjustSaturation((10f * amt).coerceIn(0f, 40f)).build()
            )
            EffectShaderCode.NEON_GLOW,
            EffectShaderCode.RAINBOW,
            EffectShaderCode.PRISM -> listOf(
                Contrast((0.16f * amt).coerceIn(0f, 0.5f)),
                HslAdjustment.Builder().adjustSaturation((42f * amt).coerceIn(0f, 100f)).build()
            )
            EffectShaderCode.VIGNETTE -> listOf(
                Contrast((0.14f * amt).coerceIn(0f, 0.5f))
            )
            EffectShaderCode.FLASH,
            EffectShaderCode.STROBE -> listOf(
                Brightness((0.18f * amt).coerceIn(0f, 0.45f)),
                Contrast((0.10f * amt).coerceIn(0f, 0.4f))
            )
            EffectShaderCode.MIRROR -> listOf(
                ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build()
            )
            EffectShaderCode.ZOOM_IN,
            EffectShaderCode.DOLLY_IN,
            EffectShaderCode.DYNAMIC_ZOOM,
            EffectShaderCode.PUNCH_ZOOM -> listOf(
                ScaleAndRotateTransformation.Builder().setScale(1f + 0.14f * amt, 1f + 0.14f * amt).build()
            )
            else -> emptyList()
        }
    }
}
