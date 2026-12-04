package com.example.core.camera

import android.graphics.ColorMatrix
import androidx.compose.ui.graphics.Color
import androidx.media3.common.Effect
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import kotlin.math.abs

enum class FilterCategory(val label: String) {
    ALL("All"),
    BEAUTY_PORTRAIT("Beauty & Portrait"),
    CLEAN_TONE("Clean & Tone"),
    WARM_COLOR("Warm & Color"),
    VINTAGE_FILM("Vintage & Film"),
    MONO_NIGHT("Mono & Night"),
    TRENDING("Trending")
}

data class VideoFilterPreset(
    val id: String,
    val name: String,
    val category: FilterCategory,
    val description: String,
    val swatchStart: Long,
    val swatchEnd: Long,
    val brightness: Float = 0f,       // -0.5..0.5
    val contrast: Float = 1f,         // 0.5..1.6
    val saturation: Float = 1f,       // 0..2
    val warmth: Float = 0f,           // -0.45..0.45
    val sharpness: Float = 0f,        // 0..1
    val smoothAmount: Float = 0f,     // 0..0.8 (edge-preserving skin smoothing & denoise)
    val hdrBoost: Float = 0f,         // 0..0.6 (shadow lift + highlight protection)
    val beautyGlow: Float = 0f,       // 0..0.6 (face luminance optimization)
    val fadeLift: Float = 0f,         // 0..0.12 (matte lifted blacks)
    val tintArgb: Long = 0x00000000L,
    val vignetteAlpha: Float = 0f,
    val softGlow: Float = 0f,
    val isGrayscale: Boolean = false,
    val isSepia: Boolean = false,
    val sepiaAmount: Float = 0f,
    val isTrending: Boolean = false,
    val sizeKb: Int = 180
)

/**
 * Pure GPU shader parameters consumed by [BladeCameraFilterProcessor] for both
 * real-time live camera preview and recorded VideoCapture frames.
 */
data class CameraFilterUniforms(
    val isIdentity: Boolean = true,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
    val sharpness: Float = 0f,
    val smoothAmount: Float = 0f,
    val softGlow: Float = 0f,
    val hdrBoost: Float = 0f,
    val tintR: Float = 0f,
    val tintG: Float = 0f,
    val tintB: Float = 0f,
    val tintAlpha: Float = 0f,
    val vignette: Float = 0f,
    val grayscale: Float = 0f,
    val sepia: Float = 0f,
    val fadeLift: Float = 0f,
    val beautyGlow: Float = 0f
)

object VideoFilterCatalog {

    val allFilters: List<VideoFilterPreset> = listOf(
        // 1. Original / Normal
        VideoFilterPreset(
            id = "original",
            name = "Original",
            category = FilterCategory.CLEAN_TONE,
            description = "Normal unfiltered crystal camera feed",
            swatchStart = 0xFF334155,
            swatchEnd = 0xFF64748B
        ),
        // 2. Beauty
        VideoFilterPreset(
            id = "beauty",
            name = "Beauty",
            category = FilterCategory.BEAUTY_PORTRAIT,
            description = "Natural skin smoothing, clarity, denoise & radiant face light",
            swatchStart = 0xFFFBCFE8,
            swatchEnd = 0xFFFDE68A,
            brightness = 0.08f,
            contrast = 1.02f,
            saturation = 1.05f,
            warmth = 0.07f,
            sharpness = 0.24f,
            smoothAmount = 0.54f,
            hdrBoost = 0.14f,
            beautyGlow = 0.46f,
            softGlow = 0.18f,
            isTrending = true
        ),
        // 3. Clear
        VideoFilterPreset(
            id = "clear",
            name = "Clear",
            category = FilterCategory.CLEAN_TONE,
            description = "Ultra-crisp detail, micro-clarity & clean highlights",
            swatchStart = 0xFF38BDF8,
            swatchEnd = 0xFFE0F2FE,
            brightness = 0.06f,
            contrast = 1.12f,
            saturation = 1.06f,
            warmth = -0.02f,
            sharpness = 0.70f,
            smoothAmount = 0.10f,
            hdrBoost = 0.18f,
            isTrending = true
        ),
        // 4. Fresh
        VideoFilterPreset(
            id = "fresh",
            name = "Fresh",
            category = FilterCategory.CLEAN_TONE,
            description = "Airy bright daylight crispness & lively color",
            swatchStart = 0xFF2DD4BF,
            swatchEnd = 0xFF38BDF8,
            brightness = 0.08f,
            contrast = 1.05f,
            saturation = 1.14f,
            warmth = -0.06f,
            sharpness = 0.28f,
            hdrBoost = 0.12f,
            tintArgb = 0x1438BDF8,
            isTrending = true
        ),
        // 5. Smooth
        VideoFilterPreset(
            id = "smooth",
            name = "Smooth",
            category = FilterCategory.BEAUTY_PORTRAIT,
            description = "Silky edge-preserving smoothing & noise reduction",
            swatchStart = 0xFFFDE68A,
            swatchEnd = 0xFFFECDD3,
            brightness = 0.06f,
            contrast = 0.98f,
            saturation = 1.02f,
            warmth = 0.04f,
            smoothAmount = 0.68f,
            beautyGlow = 0.24f,
            softGlow = 0.16f
        ),
        // 6. Glow
        VideoFilterPreset(
            id = "glow",
            name = "Glow",
            category = FilterCategory.BEAUTY_PORTRAIT,
            description = "Luminous highlight bloom & soft radiant sheen",
            swatchStart = 0xFFFEF08A,
            swatchEnd = 0xFFF472B6,
            brightness = 0.11f,
            contrast = 0.99f,
            saturation = 1.08f,
            warmth = 0.08f,
            smoothAmount = 0.26f,
            beautyGlow = 0.36f,
            softGlow = 0.52f,
            isTrending = true
        ),
        // 7. Bright
        VideoFilterPreset(
            id = "bright",
            name = "Bright",
            category = FilterCategory.CLEAN_TONE,
            description = "High-key indoor & studio illumination lift",
            swatchStart = 0xFFFEF9C3,
            swatchEnd = 0xFFFFFFFF,
            brightness = 0.20f,
            contrast = 1.06f,
            saturation = 1.08f,
            sharpness = 0.24f,
            hdrBoost = 0.24f,
            beautyGlow = 0.24f,
            isTrending = true
        ),
        // 8. Natural
        VideoFilterPreset(
            id = "natural",
            name = "Natural",
            category = FilterCategory.BEAUTY_PORTRAIT,
            description = "True-to-life balanced tone & gentle clarity",
            swatchStart = 0xFF34D399,
            swatchEnd = 0xFF60A5FA,
            brightness = 0.04f,
            contrast = 1.06f,
            saturation = 1.07f,
            warmth = 0.03f,
            sharpness = 0.22f,
            smoothAmount = 0.16f
        ),
        // 9. Warm
        VideoFilterPreset(
            id = "warm",
            name = "Warm",
            category = FilterCategory.WARM_COLOR,
            description = "Cozy golden amber daylight warmth",
            swatchStart = 0xFFF97316,
            swatchEnd = 0xFFFACC15,
            brightness = 0.04f,
            contrast = 1.04f,
            saturation = 1.10f,
            warmth = 0.30f,
            tintArgb = 0x18FF9800
        ),
        // 10. Cool
        VideoFilterPreset(
            id = "cool",
            name = "Cool",
            category = FilterCategory.WARM_COLOR,
            description = "Crisp icy azure color temperature",
            swatchStart = 0xFF0284C7,
            swatchEnd = 0xFF67E8F9,
            brightness = 0.03f,
            contrast = 1.06f,
            saturation = 1.04f,
            warmth = -0.28f,
            tintArgb = 0x1838BDF8
        ),
        // 11. Vivid
        VideoFilterPreset(
            id = "vivid",
            name = "Vivid",
            category = FilterCategory.WARM_COLOR,
            description = "Rich saturated pop & sharp creator clarity",
            swatchStart = 0xFFEC4899,
            swatchEnd = 0xFF3B82F6,
            brightness = 0.05f,
            contrast = 1.16f,
            saturation = 1.44f,
            sharpness = 0.34f,
            hdrBoost = 0.12f,
            isTrending = true
        ),
        // 12. Cinematic
        VideoFilterPreset(
            id = "cinematic",
            name = "Cinematic",
            category = FilterCategory.VINTAGE_FILM,
            description = "Teal shadows, crisp highlights & filmic contrast",
            swatchStart = 0xFF0E7490,
            swatchEnd = 0xFFF97316,
            brightness = -0.02f,
            contrast = 1.24f,
            saturation = 0.94f,
            warmth = -0.06f,
            sharpness = 0.22f,
            fadeLift = 0.04f,
            tintArgb = 0x1C0E7490,
            vignetteAlpha = 0.30f,
            isTrending = true
        ),
        // 13. Vintage
        VideoFilterPreset(
            id = "vintage",
            name = "Vintage",
            category = FilterCategory.VINTAGE_FILM,
            description = "Faded analog warmth, sepia tint & matte blacks",
            swatchStart = 0xFFD97706,
            swatchEnd = 0xFF78350F,
            brightness = 0.02f,
            contrast = 0.90f,
            saturation = 0.76f,
            warmth = 0.20f,
            fadeLift = 0.08f,
            tintArgb = 0x18B45309,
            vignetteAlpha = 0.24f,
            isSepia = true,
            sepiaAmount = 0.28f
        ),
        // 14. Retro
        VideoFilterPreset(
            id = "retro",
            name = "Retro",
            category = FilterCategory.VINTAGE_FILM,
            description = "80s camcorder magenta-amber contrast",
            swatchStart = 0xFFEC4899,
            swatchEnd = 0xFFF59E0B,
            brightness = 0.02f,
            contrast = 1.14f,
            saturation = 1.20f,
            warmth = 0.14f,
            fadeLift = 0.04f,
            tintArgb = 0x1EEC4899,
            vignetteAlpha = 0.22f,
            isSepia = true,
            sepiaAmount = 0.16f
        ),
        // 15. Sunset
        VideoFilterPreset(
            id = "sunset",
            name = "Sunset",
            category = FilterCategory.WARM_COLOR,
            description = "Radiant coral-gold dusk warmth",
            swatchStart = 0xFFEF4444,
            swatchEnd = 0xFFF59E0B,
            brightness = 0.05f,
            contrast = 1.10f,
            saturation = 1.24f,
            warmth = 0.34f,
            tintArgb = 0x22F97316,
            softGlow = 0.22f,
            isTrending = true
        ),
        // 16. Dreamy
        VideoFilterPreset(
            id = "dreamy",
            name = "Dreamy",
            category = FilterCategory.BEAUTY_PORTRAIT,
            description = "Soft pastel bloom & gentle highlight haze",
            swatchStart = 0xFFC084FC,
            swatchEnd = 0xFFF9A8D4,
            brightness = 0.10f,
            contrast = 0.90f,
            saturation = 0.96f,
            warmth = 0.06f,
            smoothAmount = 0.32f,
            fadeLift = 0.06f,
            tintArgb = 0x16F472B6,
            softGlow = 0.48f
        ),
        // 17. Soft
        VideoFilterPreset(
            id = "soft",
            name = "Soft",
            category = FilterCategory.BEAUTY_PORTRAIT,
            description = "Gentle low-contrast velvet finish",
            swatchStart = 0xFFFECDD3,
            swatchEnd = 0xFFE2E8F0,
            brightness = 0.07f,
            contrast = 0.90f,
            saturation = 0.94f,
            warmth = 0.05f,
            smoothAmount = 0.40f,
            fadeLift = 0.05f,
            softGlow = 0.28f
        ),
        // 18. Cream
        VideoFilterPreset(
            id = "cream",
            name = "Cream",
            category = FilterCategory.WARM_COLOR,
            description = "Milky pastel highlights & warm vanilla tone",
            swatchStart = 0xFFFDE68A,
            swatchEnd = 0xFFFFFBEB,
            brightness = 0.10f,
            contrast = 0.94f,
            saturation = 0.92f,
            warmth = 0.16f,
            smoothAmount = 0.28f,
            fadeLift = 0.06f,
            tintArgb = 0x1AFDE68A,
            softGlow = 0.20f
        ),
        // 19. Rose
        VideoFilterPreset(
            id = "rose",
            name = "Rose",
            category = FilterCategory.WARM_COLOR,
            description = "Rosy floral blush tint & flattering warmth",
            swatchStart = 0xFFFB7185,
            swatchEnd = 0xFFFBCFE8,
            brightness = 0.06f,
            contrast = 1.03f,
            saturation = 1.08f,
            warmth = 0.10f,
            tintArgb = 0x24FB7185,
            softGlow = 0.18f,
            isTrending = true
        ),
        // 20. Blue
        VideoFilterPreset(
            id = "blue",
            name = "Blue",
            category = FilterCategory.WARM_COLOR,
            description = "Deep cobalt blue aesthetic atmosphere",
            swatchStart = 0xFF1D4ED8,
            swatchEnd = 0xFF38BDF8,
            brightness = 0.02f,
            contrast = 1.08f,
            saturation = 1.06f,
            warmth = -0.34f,
            tintArgb = 0x282563EB
        ),
        // 21. Film
        VideoFilterPreset(
            id = "film",
            name = "Film",
            category = FilterCategory.VINTAGE_FILM,
            description = "35mm celluloid contrast & subtle matte shadow",
            swatchStart = 0xFF475569,
            swatchEnd = 0xFFD97706,
            brightness = 0.01f,
            contrast = 1.16f,
            saturation = 0.88f,
            warmth = 0.08f,
            sharpness = 0.26f,
            fadeLift = 0.05f,
            tintArgb = 0x14334155,
            vignetteAlpha = 0.26f,
            isSepia = true,
            sepiaAmount = 0.12f
        ),
        // 22. Black & White
        VideoFilterPreset(
            id = "bw",
            name = "Black & White",
            category = FilterCategory.MONO_NIGHT,
            description = "Crisp high-clarity true monochrome",
            swatchStart = 0xFF1E293B,
            swatchEnd = 0xFFE2E8F0,
            brightness = 0.03f,
            contrast = 1.24f,
            saturation = 0f,
            sharpness = 0.30f,
            isGrayscale = true
        ),
        // 23. Mono
        VideoFilterPreset(
            id = "mono",
            name = "Mono",
            category = FilterCategory.MONO_NIGHT,
            description = "Cool silver-matte editorial monochrome",
            swatchStart = 0xFF334155,
            swatchEnd = 0xFFCBD5E1,
            brightness = 0.02f,
            contrast = 1.10f,
            saturation = 0f,
            fadeLift = 0.05f,
            tintArgb = 0x1494A3B8,
            vignetteAlpha = 0.20f,
            isGrayscale = true
        ),
        // 24. High Contrast
        VideoFilterPreset(
            id = "high_contrast",
            name = "High Contrast",
            category = FilterCategory.CLEAN_TONE,
            description = "Deep punchy blacks & crisp bright highlights",
            swatchStart = 0xFF0F172A,
            swatchEnd = 0xFFF43F5E,
            brightness = 0.01f,
            contrast = 1.42f,
            saturation = 1.12f,
            sharpness = 0.45f
        ),
        // 25. Low Light
        VideoFilterPreset(
            id = "low_light",
            name = "Low Light",
            category = FilterCategory.MONO_NIGHT,
            description = "Clean shadow boost & low-light noise reduction",
            swatchStart = 0xFF1E293B,
            swatchEnd = 0xFFFDE047,
            brightness = 0.18f,
            contrast = 1.04f,
            saturation = 1.06f,
            warmth = 0.04f,
            smoothAmount = 0.36f,
            hdrBoost = 0.46f,
            beautyGlow = 0.28f
        ),
        // 26. Night
        VideoFilterPreset(
            id = "night",
            name = "Night",
            category = FilterCategory.MONO_NIGHT,
            description = "Brightened night scenes with cool city contrast",
            swatchStart = 0xFF312E81,
            swatchEnd = 0xFF06B6D4,
            brightness = 0.14f,
            contrast = 1.18f,
            saturation = 1.16f,
            warmth = -0.16f,
            smoothAmount = 0.30f,
            hdrBoost = 0.42f,
            tintArgb = 0x1C6366F1,
            vignetteAlpha = 0.18f,
            isTrending = true
        ),
        // 27. HDR
        VideoFilterPreset(
            id = "hdr",
            name = "HDR",
            category = FilterCategory.TRENDING,
            description = "Expanded shadow/highlight range & crisp detail",
            swatchStart = 0xFF0EA5E9,
            swatchEnd = 0xFFF59E0B,
            brightness = 0.04f,
            contrast = 1.22f,
            saturation = 1.22f,
            sharpness = 0.64f,
            hdrBoost = 0.48f,
            isTrending = true
        ),
        // 28. Portrait
        VideoFilterPreset(
            id = "portrait",
            name = "Portrait",
            category = FilterCategory.BEAUTY_PORTRAIT,
            description = "Studio face brightness, smooth skin & subtle depth",
            swatchStart = 0xFFFDA4AF,
            swatchEnd = 0xFFFBBF24,
            brightness = 0.09f,
            contrast = 1.04f,
            saturation = 1.04f,
            warmth = 0.08f,
            sharpness = 0.26f,
            smoothAmount = 0.42f,
            beautyGlow = 0.32f,
            softGlow = 0.20f,
            vignetteAlpha = 0.14f,
            isTrending = true
        ),
        // 29. Skin Tone
        VideoFilterPreset(
            id = "skin_tone",
            name = "Skin Tone",
            category = FilterCategory.BEAUTY_PORTRAIT,
            description = "Natural warm peach complexion & even tone",
            swatchStart = 0xFFFDBA74,
            swatchEnd = 0xFFFECDD3,
            brightness = 0.08f,
            contrast = 1.02f,
            saturation = 1.05f,
            warmth = 0.14f,
            sharpness = 0.18f,
            smoothAmount = 0.36f,
            beautyGlow = 0.30f,
            tintArgb = 0x16FDBA74
        )
    )

    val defaultFilterNames: List<String> = allFilters.map { it.name }

    private val legacyAliases: Map<String, String> = mapOf(
        "normal" to "original",
        "original / normal" to "original",
        "golden hour" to "sunset",
        "neon night" to "night",
        "blade prism" to "cinematic",
        "peach pop" to "rose",
        "soft skin" to "soft",
        "smooth skin" to "smooth",
        "sepia" to "vintage",
        "moody" to "cinematic",
        "contrast" to "high_contrast",
        "saturation" to "vivid",
        "sharpness" to "clear"
    )

    fun findByName(name: String): VideoFilterPreset {
        val trimmed = name.trim()
        allFilters.firstOrNull { it.name.equals(trimmed, ignoreCase = true) || it.id.equals(trimmed, ignoreCase = true) }
            ?.let { return it }
        val aliasId = legacyAliases[trimmed.lowercase()]
        if (aliasId != null) {
            allFilters.firstOrNull { it.id == aliasId }?.let { return it }
        }
        return allFilters.first()
    }

    /**
     * Converts selected filter + active beauty parameters into GPU shader uniforms.
     * When [filterName] is Original/Normal and [beautyShaderOverride] is false, returns an exact
     * identity pass-through so Original completely removes all visual effects.
     */
    fun toShaderUniforms(
        filterName: String,
        filterIntensity: Float = 1f,
        beauty: BeautySettings = BeautySettings(enabled = false),
        beautyShaderOverride: Boolean = false
    ): CameraFilterUniforms {
        val preset = findByName(filterName)
        val t = filterIntensity.coerceIn(0f, 1f)
        val isOriginal = preset.id == "original"

        val applyManualBeauty = beautyShaderOverride && beauty.enabled && beauty.activeFactor > 0.01f
        if (isOriginal && !applyManualBeauty) {
            return CameraFilterUniforms(isIdentity = true)
        }
        if (!isOriginal && t <= 0.01f && !applyManualBeauty) {
            return CameraFilterUniforms(isIdentity = true)
        }

        val bf = if (applyManualBeauty) beauty.activeFactor else 0f
        val manualSmooth = if (applyManualBeauty) {
            (beauty.skinSmoothing * 0.48f + beauty.blemishReduction * 0.22f) * bf
        } else 0f
        val manualBright = if (applyManualBeauty) (beauty.brightnessBoost * 0.16f) * bf else 0f
        val manualGlow = if (applyManualBeauty) (beauty.faceLighting * 0.35f) * bf else 0f
        val manualWarmth = if (applyManualBeauty) (beauty.skinToneWarmth * 0.18f) * bf else 0f
        val manualSharp = if (applyManualBeauty) (beauty.eyeEnhancement * 0.28f) * bf else 0f

        val brightness = (preset.brightness * t + manualBright).coerceIn(-0.45f, 0.45f)
        val contrast = (1f + (preset.contrast - 1f) * t).coerceIn(0.6f, 1.7f)
        val saturation = if (preset.isGrayscale) {
            (1f - t).coerceIn(0f, 1f)
        } else {
            (1f + (preset.saturation - 1f) * t).coerceIn(0f, 1.9f)
        }
        val warmth = (preset.warmth * t + manualWarmth).coerceIn(-0.45f, 0.45f)
        val sharpness = maxOf(preset.sharpness * t, manualSharp).coerceIn(0f, 0.9f)
        val smoothAmount = maxOf(preset.smoothAmount * t, manualSmooth).coerceIn(0f, 0.78f)
        val softGlow = (preset.softGlow * t + manualGlow * 0.35f).coerceIn(0f, 0.6f)
        val hdrBoost = (preset.hdrBoost * t + if (applyManualBeauty) 0.08f * bf else 0f).coerceIn(0f, 0.6f)
        val beautyGlow = maxOf(preset.beautyGlow * t, manualGlow).coerceIn(0f, 0.6f)
        val fadeLift = (preset.fadeLift * t).coerceIn(0f, 0.12f)
        val vignette = (preset.vignetteAlpha * t).coerceIn(0f, 0.45f)
        val grayscale = if (preset.isGrayscale) t else 0f
        val sepia = if (preset.isSepia) (preset.sepiaAmount.coerceAtLeast(0.25f) * t).coerceIn(0f, 1f) else 0f

        val rawAlpha = ((preset.tintArgb ushr 24) and 0xFF) / 255f
        val tintAlpha = (rawAlpha * t).coerceIn(0f, 0.45f)
        val tintR = ((preset.tintArgb ushr 16) and 0xFF) / 255f
        val tintG = ((preset.tintArgb ushr 8) and 0xFF) / 255f
        val tintB = (preset.tintArgb and 0xFF) / 255f

        val isEffectivelyZero = abs(brightness) < 0.005f &&
            abs(contrast - 1f) < 0.005f &&
            abs(saturation - 1f) < 0.005f &&
            abs(warmth) < 0.005f &&
            sharpness < 0.005f &&
            smoothAmount < 0.005f &&
            softGlow < 0.005f &&
            hdrBoost < 0.005f &&
            beautyGlow < 0.005f &&
            fadeLift < 0.002f &&
            vignette < 0.005f &&
            grayscale < 0.005f &&
            sepia < 0.005f &&
            tintAlpha < 0.005f

        return CameraFilterUniforms(
            isIdentity = isEffectivelyZero,
            brightness = brightness,
            contrast = contrast,
            saturation = saturation,
            warmth = warmth,
            sharpness = sharpness,
            smoothAmount = smoothAmount,
            softGlow = softGlow,
            hdrBoost = hdrBoost,
            tintR = tintR,
            tintG = tintG,
            tintB = tintB,
            tintAlpha = tintAlpha,
            vignette = vignette,
            grayscale = grayscale,
            sepia = sepia,
            fadeLift = fadeLift,
            beautyGlow = beautyGlow
        )
    }

    fun computeColorMatrix(
        filterName: String,
        filterIntensity: Float = 1f,
        extraBrightness: Float = 0f,
        extraContrast: Float = 1f,
        extraSaturation: Float = 1f,
        extraWarmth: Float = 0f,
        autoLowLightLift: Float = 0f,
        beautyBrightnessBoost: Float = 0f,
        beautyWarmth: Float = 0f
    ): ColorMatrix {
        val preset = findByName(filterName)
        val t = filterIntensity.coerceIn(0f, 1f)

        val totalBrightness = (preset.brightness * t + extraBrightness + autoLowLightLift + beautyBrightnessBoost * 0.30f)
            .coerceIn(-0.6f, 0.7f)
        val totalContrast = ((1f + (preset.contrast - 1f) * t) * extraContrast).coerceIn(0.45f, 1.9f)
        val totalSaturation = if (preset.isGrayscale) {
            ((1f - t) * extraSaturation).coerceIn(0f, 2.2f)
        } else {
            ((1f + (preset.saturation - 1f) * t) * extraSaturation).coerceIn(0f, 2.2f)
        }
        val totalWarmth = (preset.warmth * t + extraWarmth + beautyWarmth * 0.18f).coerceIn(-0.6f, 0.6f)

        val result = ColorMatrix()

        // 1. Saturation / Grayscale
        val satMatrix = ColorMatrix().apply { setSaturation(totalSaturation) }
        result.postConcat(satMatrix)

        // 2. Sepia blend if requested
        if (preset.isSepia && t > 0.01f) {
            val s = (preset.sepiaAmount.coerceAtLeast(0.25f) * t).coerceIn(0f, 1f)
            val inv = 1f - s
            val sepia = ColorMatrix(
                floatArrayOf(
                    inv + 0.393f * s, 0.769f * s, 0.189f * s, 0f, 0f,
                    0.349f * s, inv + 0.686f * s, 0.168f * s, 0f, 0f,
                    0.272f * s, 0.534f * s, inv + 0.131f * s, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            result.postConcat(sepia)
        }

        // 3. Contrast + Brightness + Warmth (R/B temperature shift)
        val translate = (totalBrightness * 255f) + 128f * (1f - totalContrast)
        val rScale = (totalContrast * (1f + totalWarmth * 0.22f)).coerceAtLeast(0.1f)
        val gScale = totalContrast
        val bScale = (totalContrast * (1f - totalWarmth * 0.22f)).coerceAtLeast(0.1f)

        val toneMatrix = ColorMatrix(
            floatArrayOf(
                rScale, 0f, 0f, 0f, translate,
                0f, gScale, 0f, 0f, translate,
                0f, 0f, bScale, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        result.postConcat(toneMatrix)
        return result
    }

    fun buildMedia3Effects(
        filterName: String,
        filterIntensity: Float = 1f,
        extraBrightness: Float = 0f,
        extraContrast: Float = 1f,
        extraSaturation: Float = 1f,
        extraWarmth: Float = 0f,
        beautyBrightnessBoost: Float = 0f
    ): List<Effect> {
        val preset = findByName(filterName)
        val t = filterIntensity.coerceIn(0f, 1f)
        val effects = mutableListOf<Effect>()

        val brightness = (preset.brightness * t + extraBrightness + beautyBrightnessBoost * 0.25f)
            .coerceIn(-0.9f, 0.9f)
        if (abs(brightness) > 0.015f) {
            effects.add(Brightness(brightness))
        }

        val contrastDelta = (((1f + (preset.contrast - 1f) * t) * extraContrast) - 1f)
            .coerceIn(-0.9f, 0.9f)
        if (abs(contrastDelta) > 0.015f) {
            effects.add(Contrast(contrastDelta))
        }

        val satMul = ((1f + (preset.saturation - 1f) * t) * extraSaturation).coerceIn(0f, 2.2f)
        if (preset.isGrayscale && t > 0.7f) {
            effects.add(RgbFilter.createGrayscaleFilter())
        } else if (abs(satMul - 1f) > 0.02f) {
            val satDelta = ((satMul - 1f) * 100f).coerceIn(-100f, 100f)
            effects.add(HslAdjustment.Builder().adjustSaturation(satDelta).build())
        }

        val warmth = (preset.warmth * t + extraWarmth).coerceIn(-0.5f, 0.5f)
        if (abs(warmth) > 0.02f) {
            effects.add(
                RgbAdjustment.Builder()
                    .setRedScale((1f + warmth * 0.28f).coerceIn(0.6f, 1.5f))
                    .setBlueScale((1f - warmth * 0.28f).coerceIn(0.6f, 1.5f))
                    .build()
            )
        }
        return effects
    }

    fun swatchOverlayColor(filterName: String): Color {
        val preset = findByName(filterName)
        return if (preset.tintArgb != 0x00000000L) {
            Color(preset.tintArgb)
        } else if (preset.isGrayscale) {
            Color(0x38111827)
        } else if (preset.isSepia) {
            Color(0x2892400E)
        } else {
            Color.Transparent
        }
    }
}
