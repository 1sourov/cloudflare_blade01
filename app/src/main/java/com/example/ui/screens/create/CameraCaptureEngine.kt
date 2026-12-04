package com.example.ui.screens.create

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import android.view.ViewGroup
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.BladeApp
import com.example.core.camera.ArEffectType
import com.example.core.camera.BeautySettings
import com.example.core.camera.CameraEffectFallbackEngine
import com.example.core.camera.CameraMlAnalyzer
import com.example.core.camera.EffectShaderCode
import com.example.core.camera.FaceBeautyAndArRenderer
import com.example.core.camera.FrontCameraEnhancer
import com.example.core.camera.TrackedFaceState
import com.example.core.camera.VideoEffectsCatalog
import com.example.core.camera.VideoFileValidator
import com.example.ui.components.LiveCameraAndPlayerEffectOverlay
import com.example.ui.theme.BladeGold
import com.example.ui.theme.TextWhite
import com.example.ui.viewmodel.CameraEffect as BladeUiCameraEffect
import com.example.ui.viewmodel.GreenScreenPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal object CameraPreviewPipelinePolicy {
    /**
     * Keep CameraX Preview + VideoCapture bound directly to hardware PreviewView without
     * attaching a mid-stream CameraEffect SurfaceProcessor so switching Filters, Visual
     * Effects, or Motion Effects never calls unbindAll(), restarts Camera2, or stalls frames.
     */
    const val USE_BLOCKING_SURFACE_PROCESSOR = false

    fun shouldAttachCameraEffectForLiveFilterOrEffect(): Boolean = USE_BLOCKING_SURFACE_PROCESSOR
}

@Stable
class BladeCameraController(private val context: Context) {
    internal var camera: Camera? by mutableStateOf(null)
    internal var videoCapture: VideoCapture<Recorder>? by mutableStateOf(null)
    internal var activeRecording: Recording? by mutableStateOf(null)
    internal var cameraProvider: ProcessCameraProvider? = null

    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recordingStartWallMs: Long = 0L
    private var stopRequestedByUser: Boolean = false
    private var cancelRequestedByUser: Boolean = false

    var hasFlashUnit by mutableStateOf(false)
        internal set
    var isStreaming by mutableStateOf(false)
        internal set
    var isGpuEffectBound by mutableStateOf(false)
        internal set
    var isPreparingRecording by mutableStateOf(false)
        internal set
    var isRecording by mutableStateOf(false)
        internal set
    var isFinalizingRecording by mutableStateOf(false)
        internal set
    var cameraError by mutableStateOf<String?>(null)
        internal set
    var zoomRatio by mutableFloatStateOf(1f)
        internal set
    var retryEpoch by mutableIntStateOf(0)
        private set

    fun retryBinding() {
        cameraError = null
        retryEpoch++
    }

    fun startVideoRecording(
        enableMicAudio: Boolean = true,
        onStarted: () -> Unit,
        onError: (String) -> Unit,
        onFinalized: (Uri, Long) -> Unit
    ) {
        if (isRecording || isPreparingRecording || isFinalizingRecording || activeRecording != null) return
        val capture = videoCapture ?: run {
            onError("Camera is still warming up. Please wait a moment.")
            return
        }
        val hasAudioPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        stopRequestedByUser = false
        cancelRequestedByUser = false
        startRecordingInternal(
            capture = capture,
            allowAudio = enableMicAudio && hasAudioPermission,
            retriedWithoutAudio = false,
            onStarted = onStarted,
            onError = onError,
            onFinalized = onFinalized
        )
    }

    private fun startRecordingInternal(
        capture: VideoCapture<Recorder>,
        allowAudio: Boolean,
        retriedWithoutAudio: Boolean,
        onStarted: () -> Unit,
        onError: (String) -> Unit,
        onFinalized: (Uri, Long) -> Unit
    ) {
        val timestamp = System.currentTimeMillis()
        val outFile = File(context.cacheDir, "blade_rec_$timestamp.mp4")
        if (outFile.exists()) outFile.delete()

        var pending = capture.output.prepareRecording(
            context,
            FileOutputOptions.Builder(outFile).build()
        )
        if (allowAudio) {
            pending = pending.withAudioEnabled()
        }

        val executor = ContextCompat.getMainExecutor(context)
        isPreparingRecording = true
        isFinalizingRecording = false
        recordingStartWallMs = System.currentTimeMillis()

        try {
            activeRecording = pending.start(executor) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        isPreparingRecording = false
                        isFinalizingRecording = false
                        isRecording = true
                        recordingStartWallMs = System.currentTimeMillis()
                        onStarted()
                    }
                    is VideoRecordEvent.Finalize -> {
                        val elapsedSinceStart = System.currentTimeMillis() - recordingStartWallMs
                        val recordedStatsDurationMs = TimeUnit.NANOSECONDS
                            .toMillis(event.recordingStats.recordedDurationNanos)
                            .coerceAtLeast(0L)
                        val wasCancelled = cancelRequestedByUser
                        val wasUserStop = stopRequestedByUser
                        isPreparingRecording = false
                        isRecording = false
                        activeRecording = null
                        cancelRequestedByUser = false
                        stopRequestedByUser = false

                        if (wasCancelled) {
                            isFinalizingRecording = false
                            runCatching { outFile.delete() }
                            return@start
                        }

                        val hasValidOutput = (!event.hasError()) ||
                            (event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED &&
                                event.outputResults.outputUri != Uri.EMPTY &&
                                outFile.exists() &&
                                outFile.length() > 0L)

                        if (hasValidOutput && outFile.exists() && outFile.length() > 0L) {
                            isFinalizingRecording = true
                            controllerScope.launch {
                                val verifiedResult = VideoFileValidator.verifyAndFinalizeRecordedVideo(
                                    context = context,
                                    recordedFile = outFile,
                                    recordedStatsDurationMs = recordedStatsDurationMs.coerceAtLeast(elapsedSinceStart),
                                    expectedAudio = allowAudio
                                )
                                isFinalizingRecording = false
                                if (cancelRequestedByUser) {
                                    runCatching { outFile.delete() }
                                    return@launch
                                }
                                verifiedResult.fold(
                                    onSuccess = { verified ->
                                        onFinalized(verified.uri, verified.durationMs)
                                    },
                                    onFailure = { err ->
                                        runCatching { outFile.delete() }
                                        onError(err.message ?: "Recorded video file could not be verified.")
                                    }
                                )
                            }
                            return@start
                        }

                        isFinalizingRecording = false

                        // If mic/AudioSource failed or stalled with zero data (code 8 / source inactive),
                        // automatically retry once video-only instead of aborting the recording.
                        val isAudioInitOrNoDataError =
                            event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA ||
                                event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE ||
                                event.error == VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR ||
                                event.error == VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED

                        if (allowAudio && !retriedWithoutAudio && !wasUserStop && isAudioInitOrNoDataError) {
                            runCatching { outFile.delete() }
                            val currentCapture = videoCapture ?: capture
                            startRecordingInternal(
                                capture = currentCapture,
                                allowAudio = false,
                                retriedWithoutAudio = true,
                                onStarted = onStarted,
                                onError = onError,
                                onFinalized = onFinalized
                            )
                            return@start
                        }

                        runCatching { outFile.delete() }
                        val friendlyMessage = when {
                            event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA && wasUserStop && elapsedSinceStart < 1_000L ->
                                "Video too short. Record at least 1 second."
                            event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA ->
                                "Camera stream interrupted. Tap Retry or try recording again."
                            else -> "Recording interrupted (code ${event.error}). Please try again."
                        }
                        onError(friendlyMessage)
                    }
                }
            }
        } catch (t: Throwable) {
            isPreparingRecording = false
            isFinalizingRecording = false
            isRecording = false
            activeRecording = null
            runCatching { outFile.delete() }
            if (allowAudio && !retriedWithoutAudio) {
                startRecordingInternal(
                    capture = capture,
                    allowAudio = false,
                    retriedWithoutAudio = true,
                    onStarted = onStarted,
                    onError = onError,
                    onFinalized = onFinalized
                )
            } else {
                onError(t.message ?: "Unable to start video recording.")
            }
        }
    }

    fun stopVideoRecording() {
        if (activeRecording == null) return
        stopRequestedByUser = true
        isPreparingRecording = false
        isRecording = false
        isFinalizingRecording = true
        runCatching { activeRecording?.stop() }
    }

    fun cancelVideoRecording() {
        cancelRequestedByUser = true
        isPreparingRecording = false
        isFinalizingRecording = false
        isRecording = false
        runCatching { activeRecording?.stop() }
        activeRecording = null
    }

    fun release() {
        cancelRequestedByUser = true
        runCatching { activeRecording?.stop() }
        activeRecording = null
        isPreparingRecording = false
        isFinalizingRecording = false
        isRecording = false
        isStreaming = false
        isGpuEffectBound = false
        camera = null
        videoCapture = null
        hasFlashUnit = false
        zoomRatio = 1f
        runCatching { cameraProvider?.unbindAll() }
    }
}

@Composable
fun rememberBladeCameraController(): BladeCameraController {
    val context = LocalContext.current
    return remember(context) { BladeCameraController(context.applicationContext) }
}

private fun bindSmoothCameraPipeline(
    cameraProvider: ProcessCameraProvider,
    lifecycleOwner: LifecycleOwner,
    controller: BladeCameraController,
    previewView: PreviewView,
    useFrontCamera: Boolean,
    attachAnalyzer: Boolean,
    analysisExecutor: ExecutorService,
    analyzer: CameraMlAnalyzer,
    filterEffect: CameraEffect?
) {
    controller.cameraProvider = cameraProvider
    controller.cameraError = null
    // Always invalidate old VideoCapture & Camera references before unbindAll()
    controller.camera = null
    controller.videoCapture = null
    controller.hasFlashUnit = false
    controller.isGpuEffectBound = false

    val desired = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
    val fallback = if (useFrontCamera) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
    val resolvedSelector = when {
        runCatching { cameraProvider.hasCamera(desired) }.getOrDefault(false) -> desired
        runCatching { cameraProvider.hasCamera(fallback) }.getOrDefault(false) -> fallback
        else -> {
            controller.cameraError = "No camera hardware detected on this device."
            return
        }
    }

    val previewResSelector = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(
            ResolutionStrategy(Size(720, 1280), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
        )
        .build()

    val preview = Preview.Builder()
        .setDynamicRange(DynamicRange.SDR)
        .setResolutionSelector(previewResSelector)
        .build()
        .also { it.surfaceProvider = previewView.surfaceProvider }

    val selectedCamInfo = runCatching {
        resolvedSelector.filter(cameraProvider.availableCameraInfos).firstOrNull()
    }.getOrNull()
    val recorder = buildRecorderForCameraInfo(selectedCamInfo)
    val primaryVideoCapture = VideoCapture.Builder(recorder)
        .setDynamicRange(DynamicRange.SDR)
        .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
        .build()

    cameraProvider.unbindAll()

    fun buildUseCaseGroup(
        previewUc: Preview,
        videoUc: VideoCapture<Recorder>,
        analysisUc: ImageAnalysis?,
        effect: CameraEffect?
    ): UseCaseGroup = UseCaseGroup.Builder()
        .addUseCase(previewUc)
        .addUseCase(videoUc)
        .apply {
            if (analysisUc != null) addUseCase(analysisUc)
            if (effect != null) addEffect(effect)
        }
        .build()

    var boundVideoCapture: VideoCapture<Recorder> = primaryVideoCapture
    var gpuEffectActuallyBound = false
    val boundCamera = if (attachAnalyzer) {
        val analysisSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(Size(240, 320), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
            )
            .build()
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(analysisSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .apply { setAnalyzer(analysisExecutor, analyzer) }

        runCatching {
            val group = buildUseCaseGroup(preview, primaryVideoCapture, analysis, filterEffect)
            cameraProvider.bindToLifecycle(lifecycleOwner, resolvedSelector, group).also {
                gpuEffectActuallyBound = filterEffect != null
            }
        }.getOrNull()
    } else {
        null
    } ?: runCatching {
        val group = buildUseCaseGroup(preview, primaryVideoCapture, null, filterEffect)
        cameraProvider.bindToLifecycle(lifecycleOwner, resolvedSelector, group).also {
            gpuEffectActuallyBound = filterEffect != null
        }
    }.getOrElse {
        gpuEffectActuallyBound = false
        runCatching {
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(lifecycleOwner, resolvedSelector, preview, primaryVideoCapture)
        }.getOrElse {
            val safePreview = Preview.Builder().setDynamicRange(DynamicRange.SDR).build()
                .also { it.surfaceProvider = previewView.surfaceProvider }
            val safeRec = buildRecorderForCameraInfo(selectedCamInfo)
            val safeCap = VideoCapture.Builder(safeRec)
                .setDynamicRange(DynamicRange.SDR)
                .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                .build()
            boundVideoCapture = safeCap
            cameraProvider.unbindAll()
            runCatching {
                cameraProvider.bindToLifecycle(lifecycleOwner, resolvedSelector, safePreview, safeCap)
            }.getOrNull()
        }
    }

    if (boundCamera != null) {
        controller.camera = boundCamera
        // Always assign the freshly bound VideoCapture instance after every bind/flip
        controller.videoCapture = boundVideoCapture
        controller.hasFlashUnit = boundCamera.cameraInfo.hasFlashUnit()
        controller.isGpuEffectBound = gpuEffectActuallyBound
        if (useFrontCamera) {
            FrontCameraEnhancer.applyFrontCameraIspTuning(boundCamera)
        } else if (boundCamera.cameraInfo.isLowLightBoostSupported) {
            runCatching { boundCamera.cameraControl.enableLowLightBoostAsync(true) }
        }
    } else {
        controller.isGpuEffectBound = false
        controller.cameraError = "Unable to open camera preview. Tap Retry."
    }
}

internal fun resolvePreferredQualitySelector(supportedQualities: List<Quality>): QualitySelector {
    val preferred = listOf(Quality.HD, Quality.FHD, Quality.SD, Quality.LOWEST)
    val matched = preferred.filter { it in supportedQualities }
    return when {
        matched.isNotEmpty() -> QualitySelector.fromOrderedList(
            matched,
            FallbackStrategy.higherQualityOrLowerThan(matched.last())
        )
        supportedQualities.isNotEmpty() -> QualitySelector.from(
            supportedQualities.first(),
            FallbackStrategy.lowerQualityOrHigherThan(supportedQualities.first())
        )
        else -> QualitySelector.from(
            Quality.SD,
            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
        )
    }
}

private fun buildRecorderForCameraInfo(cameraInfo: CameraInfo?): Recorder {
    val supported = if (cameraInfo != null) {
        runCatching {
            Recorder.getVideoCapabilities(
                cameraInfo,
                Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES
            ).getSupportedQualities(DynamicRange.SDR)
        }.getOrDefault(emptyList())
    } else {
        emptyList()
    }
    val selector = resolvePreferredQualitySelector(supported)
    return Recorder.Builder()
        .setVideoCapabilitiesSource(Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES)
        .setQualitySelector(selector)
        .build()
}

@Composable
fun CameraPreviewViewport(
    controller: BladeCameraController,
    hasCameraPermission: Boolean,
    useFrontCamera: Boolean,
    flashEnabled: Boolean,
    selectedFilter: String,
    filterIntensity: Float,
    selectedEffect: BladeUiCameraEffect?,
    effectIntensity: Float,
    beauty: BeautySettings,
    beautyShaderOverride: Boolean,
    arEffect: ArEffectType,
    greenScreenEnabled: Boolean,
    greenScreenPreset: GreenScreenPreset?,
    onLumaSampled: (Float) -> Unit,
    onGpuPipelineActiveChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // COMPATIBLE mode (TextureView) composites cleanly inside Jetpack Compose without SurfaceView hole-punch dark shading
    val previewView = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    var trackedFace by remember { mutableStateOf(TrackedFaceState()) }
    var segMaskBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var animPhase by remember { mutableFloatStateOf(0f) }
    var showSlowLoadingSpinner by remember { mutableStateOf(false) }
    var lastAppliedExposureIdx by remember { mutableStateOf<Int?>(null) }
    var lastMeteredFrontCam by remember { mutableStateOf<Camera?>(null) }

    val latestFront by rememberUpdatedState(useFrontCamera)
    val latestBeauty by rememberUpdatedState(beauty)
    val latestAr by rememberUpdatedState(arEffect)
    val latestGreenEnabled by rememberUpdatedState(greenScreenEnabled)
    val latestOnLumaSampled by rememberUpdatedState(onLumaSampled)

    // Keep standard preview & video recording strictly 2-stream (Preview + VideoCapture); only bind ImageAnalysis when AR/Green Screen/makeup is active
    val needsMlAnalyzer = arEffect != ArEffectType.NONE || greenScreenEnabled || beauty.needsFaceLandmarks
    val effectUniforms = remember(selectedEffect?.id, selectedEffect?.shaderCode, effectIntensity) {
        VideoEffectsCatalog.toEffectUniforms(
            spec = selectedEffect?.toSpec(),
            intensity = effectIntensity
        )
    }
    val activeEffectCode = effectUniforms.effectCode
    val latestEffectCode by rememberUpdatedState(activeEffectCode)
    val latestEffectIntensity by rememberUpdatedState(effectIntensity)

    LaunchedEffect(Unit) {
        onGpuPipelineActiveChanged(CameraPreviewPipelinePolicy.shouldAttachCameraEffectForLiveFilterOrEffect())
    }

    val frontParams = remember(useFrontCamera, beauty.enabled, beauty.brightnessBoost) {
        FrontCameraEnhancer.computeParams(
            useFrontCamera = useFrontCamera,
            beauty = beauty
        )
    }

    LaunchedEffect(useFrontCamera) {
        trackedFace = TrackedFaceState()
        lastAppliedExposureIdx = null
        lastMeteredFrontCam = null
        showSlowLoadingSpinner = false
    }

    val analyzer = remember {
        CameraMlAnalyzer(
            isFrontCameraProvider = { latestFront },
            isPreviewStreamingProvider = { controller.isStreaming },
            isRecordingProvider = { controller.isRecording },
            needsFaceTrackingProvider = { latestAr != ArEffectType.NONE || latestBeauty.needsFaceLandmarks },
            needsSegmentationProvider = { latestGreenEnabled },
            onFaceUpdated = { trackedFace = it },
            onLumaUpdated = { rawLuma -> latestOnLumaSampled(rawLuma) },
            onMaskUpdated = { bmp -> segMaskBitmap = bmp }
        )
    }

    LaunchedEffect(arEffect) {
        if (arEffect == ArEffectType.SPARKLE_HALO || arEffect == ArEffectType.EMOJI_BURST) {
            while (true) {
                delay(32L)
                animPhase = (animPhase + 0.025f) % 1f
            }
        }
    }

    // Continuous vsync-driven clock read only in RenderNode/Draw phases so PreviewView never recomposes per frame
    val needsContinuousAnim = CameraEffectFallbackEngine.requiresContinuousAnimation(activeEffectCode)
    val fxTimeState = remember(activeEffectCode, useFrontCamera) { mutableFloatStateOf(0f) }
    LaunchedEffect(needsContinuousAnim, activeEffectCode, useFrontCamera) {
        if (!needsContinuousAnim) {
            fxTimeState.floatValue = 0f
            return@LaunchedEffect
        }
        val startNs = withFrameNanos { it }
        while (true) {
            withFrameNanos { frameNs ->
                fxTimeState.floatValue = ((frameNs - startNs) / 1_000_000_000.0).toFloat()
            }
        }
    }

    // Apply GPU RenderEffect ColorMatrix & Blur directly to PreviewView only when filter/effect parameters actually change
    val blurDp = remember(activeEffectCode, effectIntensity) {
        CameraEffectFallbackEngine.computeFallbackBlurDp(activeEffectCode, effectIntensity)
    }
    val hasTimeVaryingColor = CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(activeEffectCode)
    LaunchedEffect(
        previewView,
        selectedFilter,
        filterIntensity,
        activeEffectCode,
        effectIntensity,
        beauty,
        beautyShaderOverride,
        hasTimeVaryingColor
    ) {
        if (!hasTimeVaryingColor) {
            val isIdentity = CameraEffectFallbackEngine.isIdentityVisualAdjustment(
                filterName = selectedFilter,
                filterIntensity = filterIntensity,
                effectCode = activeEffectCode,
                effectIntensity = effectIntensity,
                beauty = beauty,
                beautyShaderOverride = beautyShaderOverride
            )
            if (isIdentity && blurDp <= 0.5f) {
                CameraEffectFallbackEngine.applyViewRenderEffect(previewView, null, 0f)
            } else {
                val staticMatrix = CameraEffectFallbackEngine.computeFallbackColorMatrix(
                    filterName = selectedFilter,
                    filterIntensity = filterIntensity,
                    effectCode = activeEffectCode,
                    effectIntensity = effectIntensity,
                    timeSec = 0f,
                    beauty = beauty,
                    beautyShaderOverride = beautyShaderOverride
                )
                CameraEffectFallbackEngine.applyViewRenderEffect(previewView, staticMatrix, blurDp)
            }
        } else {
            var lastAppliedNs = 0L
            val startNs = withFrameNanos { it }
            while (true) {
                withFrameNanos { frameNs ->
                    if (lastAppliedNs == 0L || frameNs - lastAppliedNs >= 32_000_000L) {
                        lastAppliedNs = frameNs
                        val tSec = ((frameNs - startNs) / 1_000_000_000.0).toFloat()
                        val dynamicMatrix = CameraEffectFallbackEngine.computeFallbackColorMatrix(
                            filterName = selectedFilter,
                            filterIntensity = filterIntensity,
                            effectCode = activeEffectCode,
                            effectIntensity = effectIntensity,
                            timeSec = tSec,
                            beauty = beauty,
                            beautyShaderOverride = beautyShaderOverride
                        )
                        CameraEffectFallbackEngine.applyViewRenderEffect(previewView, dynamicMatrix, blurDp)
                    }
                }
            }
        }
    }

    LaunchedEffect(controller.isStreaming, hasCameraPermission, useFrontCamera, controller.cameraError) {
        if (controller.isStreaming || !hasCameraPermission || controller.cameraError != null) {
            showSlowLoadingSpinner = false
        } else {
            delay(900L)
            if (!controller.isStreaming && controller.cameraError == null) {
                showSlowLoadingSpinner = true
            }
        }
    }

    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(950)
            focusPoint = null
        }
    }

    DisposableEffect(previewView) {
        val observer = Observer<PreviewView.StreamState> { state ->
            controller.isStreaming = state == PreviewView.StreamState.STREAMING
        }
        previewView.previewStreamState.observe(lifecycleOwner, observer)
        onDispose {
            previewView.previewStreamState.removeObserver(observer)
            CameraEffectFallbackEngine.applyViewRenderEffect(previewView, null, 0f)
            analyzer.close()
            analysisExecutor.shutdown()
            controller.release()
        }
    }

    LaunchedEffect(hasCameraPermission, useFrontCamera, needsMlAnalyzer, controller.retryEpoch) {
        if (!hasCameraPermission || controller.isRecording || controller.isPreparingRecording) return@LaunchedEffect
        val app = context.applicationContext as? BladeApp
        val readyProvider = app?.prewarmedCameraProvider
        if (readyProvider != null) {
            bindSmoothCameraPipeline(
                cameraProvider = readyProvider,
                lifecycleOwner = lifecycleOwner,
                controller = controller,
                previewView = previewView,
                useFrontCamera = useFrontCamera,
                attachAnalyzer = needsMlAnalyzer,
                analysisExecutor = analysisExecutor,
                analyzer = analyzer,
                filterEffect = null
            )
        } else {
            val providerFuture = app?.getOrWarmCameraProviderFuture()
                ?: ProcessCameraProvider.getInstance(context)
            val activeJob = coroutineContext[Job]
            providerFuture.addListener({
                if (activeJob?.isActive != true) return@addListener
                val cameraProvider = runCatching { providerFuture.get() }.getOrNull() ?: run {
                    controller.cameraError = "Camera service unavailable on this device."
                    return@addListener
                }
                bindSmoothCameraPipeline(
                    cameraProvider = cameraProvider,
                    lifecycleOwner = lifecycleOwner,
                    controller = controller,
                    previewView = previewView,
                    useFrontCamera = useFrontCamera,
                    attachAnalyzer = needsMlAnalyzer,
                    analysisExecutor = analysisExecutor,
                    analyzer = analyzer,
                    filterEffect = null
                )
            }, ContextCompat.getMainExecutor(context))
        }
    }

    LaunchedEffect(controller.camera, flashEnabled, useFrontCamera, frontParams, beauty.enabled, beauty.brightnessBoost) {
        val cam = controller.camera ?: return@LaunchedEffect
        val info = cam.cameraInfo
        val control = cam.cameraControl

        val torchActive = flashEnabled && !useFrontCamera && info.hasFlashUnit()
        runCatching { control.enableTorch(torchActive) }

        val expState = info.exposureState
        if (expState.isExposureCompensationSupported) {
            val range = expState.exposureCompensationRange
            if (!useFrontCamera) {
                val boost = if (beauty.enabled) beauty.brightnessBoost else 0.12f
                val index = FrontCameraEnhancer.toExposureCompensationIndex(boost.coerceIn(-1f, 1f), range.lower, range.upper)
                runCatching { control.setExposureCompensationIndex(index) }
            } else {
                val targetIdx = FrontCameraEnhancer.toExposureCompensationIndex(
                    normalized = frontParams.exposureNormalized,
                    lower = range.lower,
                    upper = range.upper
                )
                if (lastAppliedExposureIdx != targetIdx) {
                    lastAppliedExposureIdx = targetIdx
                    runCatching { control.setExposureCompensationIndex(targetIdx) }
                }
            }
        }
    }

    LaunchedEffect(controller.camera, controller.isStreaming, useFrontCamera) {
        val cam = controller.camera ?: return@LaunchedEffect
        if (!controller.isStreaming || previewView.width <= 0 || previewView.height <= 0) return@LaunchedEffect
        if (!useFrontCamera) {
            val point = previewView.meteringPointFactory.createPoint(
                previewView.width * 0.5f,
                previewView.height * 0.38f
            )
            val aeAction = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AWB
            ).setAutoCancelDuration(4, TimeUnit.SECONDS).build()
            runCatching { cam.cameraControl.startFocusAndMetering(aeAction) }
        } else if (lastMeteredFrontCam !== cam) {
            lastMeteredFrontCam = cam
            val point = previewView.meteringPointFactory.createPoint(
                previewView.width * 0.5f,
                previewView.height * 0.40f
            )
            val aeAction = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AWB
            ).setAutoCancelDuration(5, TimeUnit.SECONDS).build()
            runCatching { cam.cameraControl.startFocusAndMetering(aeAction) }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(controller.camera, useFrontCamera) {
                detectTapGestures { offset ->
                    val cam = controller.camera ?: return@detectTapGestures
                    focusPoint = offset
                    val factory = previewView.meteringPointFactory
                    val point = factory.createPoint(offset.x, offset.y)
                    val action = FocusMeteringAction.Builder(
                        point,
                        FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                    ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
                    runCatching { cam.cameraControl.startFocusAndMetering(action) }
                }
            }
            .pointerInput(controller.camera) {
                detectTransformGestures { _, _, zoomChange, _ ->
                    val cam = controller.camera ?: return@detectTransformGestures
                    val zoomState = cam.cameraInfo.zoomState.value ?: return@detectTransformGestures
                    val nextZoom = (controller.zoomRatio * zoomChange)
                        .coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
                    controller.zoomRatio = nextZoom
                    runCatching { cam.cameraControl.setZoomRatio(nextZoom) }
                }
            }
    ) {
        AndroidView(
            factory = { previewView },
            onRelease = { view ->
                CameraEffectFallbackEngine.applyViewRenderEffect(view, null, 0f)
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val code = latestEffectCode
                    if (code != EffectShaderCode.NONE) {
                        val mt = CameraEffectFallbackEngine.computeMotionTransform(
                            effectCode = code,
                            intensity = latestEffectIntensity,
                            timeSec = fxTimeState.floatValue
                        )
                        scaleX = mt.scaleX
                        scaleY = mt.scaleY
                        translationX = size.width * mt.translationXFraction
                        translationY = size.height * mt.translationYFraction
                        rotationZ = mt.rotationZDeg
                        rotationX = mt.rotationXDeg
                        rotationY = mt.rotationYDeg
                    } else {
                        scaleX = 1f
                        scaleY = 1f
                        translationX = 0f
                        translationY = 0f
                        rotationZ = 0f
                        rotationX = 0f
                        rotationY = 0f
                    }
                }
        )

        LiveCameraAndPlayerEffectOverlay(
            filterName = selectedFilter,
            filterIntensity = filterIntensity,
            effectCode = activeEffectCode,
            effectIntensity = effectIntensity,
            timeSecProvider = { fxTimeState.floatValue }
        )

        if (greenScreenEnabled && greenScreenPreset != null && segMaskBitmap != null) {
            val mask = segMaskBitmap!!
            val preset = greenScreenPreset
            Canvas(modifier = Modifier.fillMaxSize()) {
                val img = mask.asImageBitmap()
                drawImage(
                    image = img,
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    alpha = 0.72f
                )
                drawRect(
                    brush = Brush.linearGradient(
                        listOf(
                            Color(preset.startArgb).copy(alpha = 0.55f),
                            Color(preset.endArgb).copy(alpha = 0.45f)
                        )
                    )
                )
            }
        }

        // Only invoke Android Canvas face renderer when AR masks or makeup landmarks are active
        if (arEffect != ArEffectType.NONE || beauty.needsFaceLandmarks) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                FaceBeautyAndArRenderer.drawAndroidCanvas(
                    canvas = drawContext.canvas.nativeCanvas,
                    width = size.width,
                    height = size.height,
                    face = trackedFace,
                    beauty = beauty,
                    arEffect = arEffect,
                    animPhase = animPhase,
                    skipGlowOverlay = useFrontCamera
                )
            }
        }

        if (showSlowLoadingSpinner && !controller.isStreaming && controller.cameraError == null && hasCameraPermission) {
            CircularProgressIndicator(
                color = TextWhite.copy(alpha = 0.7f),
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(30.dp).align(Alignment.Center)
            )
        }

        AnimatedVisibility(visible = focusPoint != null, enter = fadeIn(), exit = fadeOut()) {
            focusPoint?.let { pt ->
                Canvas(
                    modifier = Modifier
                        .offset { IntOffset((pt.x - 36).roundToInt(), (pt.y - 36).roundToInt()) }
                        .size(72.dp)
                ) {
                    drawCircle(color = BladeGold, style = Stroke(width = 2.dp.toPx()))
                    drawCircle(color = Color.White.copy(alpha = 0.6f), radius = 4.dp.toPx())
                }
            }
        }
    }
}
