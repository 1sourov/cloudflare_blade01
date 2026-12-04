package com.example.core.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import kotlin.math.roundToInt

/**
 * Pure, deterministic front-camera configuration parameters for real-time smoothness,
 * accurate natural exposure, and zero-lag preview/recording.
 * Returns disabled defaults for the rear camera so rear camera behavior stays untouched.
 */
data class FrontCameraEnhancementParams(
    val enabled: Boolean = false,
    val exposureNormalized: Float = 0f
)

object FrontCameraEnhancer {

    /**
     * Computes a balanced, natural front-camera exposure target without requiring any
     * heavy GPU shaders or frame-buffering effects. Returns disabled for rear camera.
     */
    fun computeParams(
        useFrontCamera: Boolean,
        beauty: BeautySettings
    ): FrontCameraEnhancementParams {
        if (!useFrontCamera) {
            return FrontCameraEnhancementParams(enabled = false)
        }
        val userBright = if (beauty.enabled) beauty.brightnessBoost.coerceIn(0f, 1f) else 0.18f
        // Gentle, natural positive EV lift (0.14..0.34) avoids dark indoor faces and prevents overexposure
        val exposureNormalized = (0.14f + userBright * 0.20f).coerceIn(0.10f, 0.36f)
        return FrontCameraEnhancementParams(
            enabled = true,
            exposureNormalized = exposureNormalized
        )
    }

    /**
     * Maps normalized exposure target (-1..1) onto the device's supported EV index range.
     */
    fun toExposureCompensationIndex(normalized: Float, lower: Int, upper: Int): Int {
        if (upper <= lower) return lower
        val n = normalized.coerceIn(-1f, 1f)
        val idx = if (n >= 0f) (n * upper).roundToInt() else (-n * lower).roundToInt()
        return idx.coerceIn(lower, upper)
    }

    /**
     * Selects the smoothest real-time video AE FPS range (preferring 24..30 / 15..30 / 30..30)
     * from hardware-supported ranges so the front camera does not stall at low FPS or trail.
     */
    fun selectBestSmoothVideoFpsRange(availableRanges: List<Pair<Int, Int>>): Pair<Int, Int>? {
        if (availableRanges.isEmpty()) return null
        val thirtyCap = availableRanges.filter { it.second == 30 }
        if (thirtyCap.isNotEmpty()) {
            // Prefer variable ranges with a solid floor (e.g. 20..30 or 24..30 or 15..30) before fixed 30..30
            // so indoor brightness stays natural while motion stays smooth
            return thirtyCap
                .sortedWith(
                    compareByDescending<Pair<Int, Int>> { it.first in 15..24 }
                        .thenByDescending { it.first < it.second }
                        .thenByDescending { it.first }
                )
                .first()
        }
        return availableRanges
            .filter { it.second >= 24 }
            .maxWithOrNull(compareBy<Pair<Int, Int>> { it.second }.thenBy { it.first })
    }

    /**
     * Tunes front camera hardware ISP for zero-lag, crystal-clear real-time video:
     * uses FAST (single-frame, non-buffering) noise reduction, edge clarity, and tonemap
     * instead of HIGH_QUALITY still-capture modes that cause trailing/stuttering, plus smooth AE FPS.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    fun applyFrontCameraIspTuning(camera: Camera) {
        runCatching {
            val cam2Info = Camera2CameraInfo.from(camera.cameraInfo)
            val cam2Control = Camera2CameraControl.from(camera.cameraControl)
            val builder = CaptureRequestOptions.Builder()

            val nrModes = cam2Info.getCameraCharacteristic(
                CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES
            )
            if (nrModes?.contains(CaptureRequest.NOISE_REDUCTION_MODE_FAST) == true) {
                builder.setCaptureRequestOption(
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    CaptureRequest.NOISE_REDUCTION_MODE_FAST
                )
            }

            val edgeModes = cam2Info.getCameraCharacteristic(
                CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES
            )
            if (edgeModes?.contains(CaptureRequest.EDGE_MODE_FAST) == true) {
                builder.setCaptureRequestOption(
                    CaptureRequest.EDGE_MODE,
                    CaptureRequest.EDGE_MODE_FAST
                )
            }

            val tonemapModes = cam2Info.getCameraCharacteristic(
                CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES
            )
            if (tonemapModes?.contains(CaptureRequest.TONEMAP_MODE_FAST) == true) {
                builder.setCaptureRequestOption(
                    CaptureRequest.TONEMAP_MODE,
                    CaptureRequest.TONEMAP_MODE_FAST
                )
            }

            val faceModes = cam2Info.getCameraCharacteristic(
                CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES
            )
            if (faceModes?.contains(CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE) == true) {
                builder.setCaptureRequestOption(
                    CaptureRequest.STATISTICS_FACE_DETECT_MODE,
                    CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE
                )
            }

            val antibandingModes = cam2Info.getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES
            )
            if (antibandingModes?.contains(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO) == true) {
                builder.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,
                    CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO
                )
            }

            val fpsRanges = cam2Info.getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
            )?.map { it.lower to it.upper }.orEmpty()
            selectBestSmoothVideoFpsRange(fpsRanges)?.let { (low, high) ->
                builder.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    Range(low, high)
                )
            }

            cam2Control.setCaptureRequestOptions(builder.build())
        }
    }
}
