package com.example.ui.components

import android.net.Uri
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.BladeApp
import com.example.R
import com.example.core.camera.CameraEffectFallbackEngine
import com.example.core.camera.EffectShaderCode
import com.example.core.media.BladeVideoPlayerPool
import com.example.ui.theme.BladeCrimson
import com.example.ui.theme.BladeRed
import com.example.ui.theme.BladeRedAccent
import com.example.ui.theme.TextWhite
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private class PlayerViewHolder(var view: PlayerView? = null)

private class ActiveWatchTracker {
    var activeWatchedMs: Long = 0L
    var loopCount: Int = 0
    var maxPositionMs: Long = 0L
    var lastReportedMs: Long = 0L
    var lastReportedLoops: Int = 0
    var lastReportedCompleted: Boolean = false
    var completed: Boolean = false
}

@Composable
fun rememberTikTokVerticalPagerFlingBehavior(pagerState: PagerState): TargetedFlingBehavior =
    PagerDefaults.flingBehavior(
        state = pagerState,
        pagerSnapDistance = PagerSnapDistance.atMost(1),
        snapPositionalThreshold = 0.18f,
        snapAnimationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 1100f
        )
    )

const val VERTICAL_FULLSCREEN_MAX_ASPECT_RATIO = 0.72f

fun shouldTopAlignVideo(aspectRatio: Float?, explicitAlignTop: Boolean? = null): Boolean {
    if (explicitAlignTop != null) return explicitAlignTop
    return aspectRatio != null && aspectRatio.isFinite() && aspectRatio in 0.05f..VERTICAL_FULLSCREEN_MAX_ASPECT_RATIO
}

fun computeOriginalFitSize(
    containerWidthPx: Float,
    containerHeightPx: Float,
    mediaAspectRatio: Float?
): Pair<Float, Float> {
    if (containerWidthPx <= 0f || containerHeightPx <= 0f) return 0f to 0f
    if (mediaAspectRatio == null || mediaAspectRatio <= 0f) {
        return containerWidthPx to containerHeightPx
    }
    var fitWidth = containerWidthPx
    var fitHeight = containerWidthPx / mediaAspectRatio
    if (fitHeight > containerHeightPx) {
        fitHeight = containerHeightPx
        fitWidth = containerHeightPx * mediaAspectRatio
    }
    return fitWidth.coerceAtMost(containerWidthPx) to fitHeight.coerceAtMost(containerHeightPx)
}

fun computeTopAlignedFitSize(
    containerWidthPx: Float,
    containerHeightPx: Float,
    mediaAspectRatio: Float?
): Pair<Float, Float> = computeOriginalFitSize(containerWidthPx, containerHeightPx, mediaAspectRatio)

@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerBox(
    videoUri: String,
    isActive: Boolean,
    thumbnailUrl: String = "",
    filterName: String = "Normal",
    trimStartMs: Long = 0L,
    trimEndMs: Long = 0L,
    durationMs: Long = 0L,
    showSeekBar: Boolean = true,
    playbackSpeed: Float = 1f,
    playbackVolume: Float = 1f,
    filterIntensity: Float = 1f,
    extraBrightness: Float = 0f,
    extraWarmth: Float = 0f,
    effectCode: Int = EffectShaderCode.NONE,
    effectIntensity: Float = 1f,
    extraContrast: Float = 1f,
    extraSaturation: Float = 1f,
    isPhoto: Boolean = false,
    preserveOriginalAspect: Boolean = true,
    alignTop: Boolean? = null,
    keepPreparedWhenInactive: Boolean = false,
    onDoubleTapLike: () -> Unit = {},
    onStartedPlayback: () -> Unit = {},
    onActiveWatchProgress: (activeWatchedMs: Long, loopCount: Int, completed: Boolean) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val resolvedIsPhoto = remember(videoUri, isPhoto) {
        if (isPhoto) {
            true
        } else {
            val clean = videoUri.lowercase().substringBefore('?')
            clean.endsWith(".jpg") || clean.endsWith(".jpeg") || clean.endsWith(".png") || clean.endsWith(".webp")
        }
    }

    val currentIsActive by rememberUpdatedState(isActive)
    val currentKeepPreparedWhenInactive by rememberUpdatedState(keepPreparedWhenInactive)
    val currentOnStartedPlayback by rememberUpdatedState(onStartedPlayback)
    val currentOnActiveWatchProgress by rememberUpdatedState(onActiveWatchProgress)
    var isScreenStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    val currentIsScreenStarted by rememberUpdatedState(isScreenStarted)
    var userPaused by remember(videoUri) { mutableStateOf(false) }
    val currentUserPaused by rememberUpdatedState(userPaused)
    var isBuffering by remember(videoUri) { mutableStateOf(!resolvedIsPhoto) }
    var showBufferingSpinner by remember(videoUri) { mutableStateOf(false) }
    var hasRenderedFirstFrame by remember(videoUri) { mutableStateOf(false) }
    var hasError by remember(videoUri) { mutableStateOf(false) }
    var audioRecoveryAttempts by remember(videoUri) { mutableIntStateOf(0) }
    var codecRecoveryAttempts by remember(videoUri) { mutableIntStateOf(0) }
    var savedResumePositionMs by remember(videoUri) { mutableLongStateOf(0L) }
    var reportedPlaybackThisActivation by remember(videoUri, isActive) { mutableStateOf(false) }
    val watchTracker = remember(videoUri, isActive) { ActiveWatchTracker() }
    var tapHeartOffset by remember { mutableStateOf<Offset?>(null) }
    val heartScale = remember { Animatable(0f) }
    val heartAlpha = remember { Animatable(0f) }
    var videoAspectRatio by remember(videoUri) {
        mutableStateOf(BladeVideoPlayerPool.getCachedAspectRatio(videoUri))
    }
    val playerViewHolder = remember { PlayerViewHolder() }

    val playerPool = remember(context) {
        (context.applicationContext as? BladeApp)?.videoPlayerPool
            ?: BladeVideoPlayerPool(context.applicationContext, null)
    }

    val shouldHoldPlayer = !resolvedIsPhoto && (isActive || keepPreparedWhenInactive)

    val exoPlayer: ExoPlayer? = remember(videoUri, trimStartMs, trimEndMs, durationMs, resolvedIsPhoto, shouldHoldPlayer) {
        if (!shouldHoldPlayer) {
            null
        } else {
            playerPool.acquire().also { player ->
                playerPool.prepareMedia(
                    player = player,
                    videoUri = videoUri,
                    trimStartMs = trimStartMs,
                    trimEndMs = trimEndMs,
                    durationMs = durationMs,
                    autoPrepare = isScreenStarted
                )
            }
        }
    }

    if (exoPlayer != null) {
        DisposableEffect(exoPlayer) {
            var isDisposed = false
            fun syncVideoSize(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
                    if (ratio.isFinite() && ratio > 0f) {
                        BladeVideoPlayerPool.cacheAspectRatio(videoUri, ratio)
                        videoAspectRatio = ratio
                        playerViewHolder.view?.let { pv ->
                            val gravity = if (shouldTopAlignVideo(ratio, alignTop)) {
                                Gravity.TOP or Gravity.CENTER_HORIZONTAL
                            } else {
                                Gravity.CENTER
                            }
                            applyContentFrameGravity(pv, gravity)
                        }
                    }
                }
            }

            syncVideoSize(exoPlayer.videoSize)
            when (exoPlayer.playbackState) {
                Player.STATE_READY -> {
                    isBuffering = false
                    hasError = false
                    showBufferingSpinner = false
                    codecRecoveryAttempts = 0
                    if (currentIsActive && !reportedPlaybackThisActivation) {
                        reportedPlaybackThisActivation = true
                        currentOnStartedPlayback()
                    }
                }
                Player.STATE_BUFFERING -> {
                    isBuffering = true
                }
                else -> Unit
            }

            val listener = object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    syncVideoSize(videoSize)
                }

                override fun onRenderedFirstFrame() {
                    isBuffering = false
                    hasRenderedFirstFrame = true
                    hasError = false
                    showBufferingSpinner = false
                    codecRecoveryAttempts = 0
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION && currentIsActive && !currentUserPaused) {
                        watchTracker.loopCount += 1
                        watchTracker.completed = true
                        currentOnActiveWatchProgress(
                            watchTracker.activeWatchedMs,
                            watchTracker.loopCount,
                            watchTracker.completed
                        )
                        watchTracker.lastReportedMs = watchTracker.activeWatchedMs
                        watchTracker.lastReportedLoops = watchTracker.loopCount
                        watchTracker.lastReportedCompleted = watchTracker.completed
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    isBuffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_READY) {
                        hasError = false
                        showBufferingSpinner = false
                        codecRecoveryAttempts = 0
                        if (currentIsActive && !reportedPlaybackThisActivation) {
                            reportedPlaybackThisActivation = true
                            currentOnStartedPlayback()
                        }
                    } else if (playbackState == Player.STATE_ENDED && currentIsActive && !currentUserPaused) {
                        watchTracker.loopCount += 1
                        watchTracker.completed = true
                        currentOnActiveWatchProgress(
                            watchTracker.activeWatchedMs,
                            watchTracker.loopCount,
                            watchTracker.completed
                        )
                        watchTracker.lastReportedMs = watchTracker.activeWatchedMs
                        watchTracker.lastReportedLoops = watchTracker.loopCount
                        watchTracker.lastReportedCompleted = watchTracker.completed
                        exoPlayer.seekTo(0L)
                        exoPlayer.playWhenReady = true
                        exoPlayer.play()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (error.isAudioSinkDiscontinuityError() && audioRecoveryAttempts < 2) {
                        val attempt = audioRecoveryAttempts
                        audioRecoveryAttempts = attempt + 1
                        hasError = false
                        isBuffering = true
                        if (attempt == 1) {
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                                .build()
                        }
                        val resumePosition = exoPlayer.currentPosition.coerceAtLeast(savedResumePositionMs).coerceAtLeast(0L)
                        savedResumePositionMs = resumePosition
                        exoPlayer.seekTo(resumePosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = currentIsActive && !currentUserPaused
                    } else if (BladeVideoPlayerPool.isCodecResourceReclaimedError(error) && codecRecoveryAttempts < 2) {
                        val attempt = codecRecoveryAttempts
                        codecRecoveryAttempts = attempt + 1
                        hasError = false
                        isBuffering = true
                        val resumePosition = exoPlayer.currentPosition.coerceAtLeast(savedResumePositionMs).coerceAtLeast(0L)
                        savedResumePositionMs = resumePosition
                        playerPool.releaseAll()
                        runCatching { exoPlayer.stop() }
                        scope.launch {
                            delay(120L * (attempt + 1))
                            if (isDisposed || !currentIsScreenStarted) return@launch
                            if (attempt >= 1) {
                                playerPool.prepareMedia(
                                    player = exoPlayer,
                                    videoUri = videoUri,
                                    trimStartMs = trimStartMs,
                                    trimEndMs = trimEndMs,
                                    durationMs = durationMs,
                                    autoPrepare = false
                                )
                            }
                            if (resumePosition > 0L) {
                                exoPlayer.seekTo(resumePosition)
                            }
                            exoPlayer.prepare()
                            exoPlayer.playWhenReady = currentIsActive && !currentUserPaused
                        }
                    } else {
                        isBuffering = false
                        showBufferingSpinner = false
                        hasError = true
                    }
                }
            }
            exoPlayer.addListener(listener)
            onDispose {
                isDisposed = true
                exoPlayer.removeListener(listener)
            }
        }

        DisposableEffect(lifecycleOwner, exoPlayer) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        isScreenStarted = true
                        if ((currentIsActive || currentKeepPreparedWhenInactive) &&
                            exoPlayer.playbackState == Player.STATE_IDLE
                        ) {
                            if (savedResumePositionMs > 0L) {
                                exoPlayer.seekTo(savedResumePositionMs)
                            }
                            exoPlayer.prepare()
                        }
                    }
                    Lifecycle.Event.ON_PAUSE -> {
                        exoPlayer.playWhenReady = false
                        exoPlayer.pause()
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        isScreenStarted = true
                        if (currentIsActive && !currentUserPaused) {
                            if (exoPlayer.playbackState == Player.STATE_IDLE) {
                                if (savedResumePositionMs > 0L) {
                                    exoPlayer.seekTo(savedResumePositionMs)
                                }
                                exoPlayer.prepare()
                            }
                            exoPlayer.playWhenReady = true
                            if (exoPlayer.playbackState == Player.STATE_READY && !exoPlayer.isPlaying) {
                                exoPlayer.play()
                            }
                        }
                    }
                    Lifecycle.Event.ON_STOP -> {
                        isScreenStarted = false
                        savedResumePositionMs = exoPlayer.currentPosition
                            .coerceAtLeast(savedResumePositionMs)
                            .coerceAtLeast(0L)
                        exoPlayer.playWhenReady = false
                        exoPlayer.pause()
                        exoPlayer.stop()
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                playerViewHolder.view?.player = null
                playerViewHolder.view = null
                playerPool.recycle(exoPlayer)
            }
        }
    }

    LaunchedEffect(
        exoPlayer,
        isActive,
        keepPreparedWhenInactive,
        userPaused,
        resolvedIsPhoto,
        playbackSpeed,
        playbackVolume,
        isScreenStarted
    ) {
        if (resolvedIsPhoto || exoPlayer == null) {
            isBuffering = false
            showBufferingSpinner = false
            hasRenderedFirstFrame = false
            if (isActive && !reportedPlaybackThisActivation && resolvedIsPhoto) {
                reportedPlaybackThisActivation = true
                currentOnStartedPlayback()
            }
            return@LaunchedEffect
        }
        if (!isScreenStarted) {
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
            return@LaunchedEffect
        }
        exoPlayer.setPlaybackSpeed(playbackSpeed.coerceIn(0.25f, 4f))
        if (isActive && !userPaused) {
            exoPlayer.volume = playbackVolume.coerceIn(0f, 1f)
            if (exoPlayer.playbackState == Player.STATE_IDLE) {
                if (savedResumePositionMs > 0L) {
                    exoPlayer.seekTo(savedResumePositionMs)
                }
                exoPlayer.prepare()
            }
            exoPlayer.playWhenReady = true
            if (exoPlayer.playbackState == Player.STATE_READY) {
                isBuffering = false
                showBufferingSpinner = false
                if (!exoPlayer.isPlaying) {
                    exoPlayer.play()
                }
                if (!reportedPlaybackThisActivation) {
                    reportedPlaybackThisActivation = true
                    currentOnStartedPlayback()
                }
            }
        } else if (isActive && userPaused) {
            exoPlayer.volume = playbackVolume.coerceIn(0f, 1f)
            if (exoPlayer.playbackState == Player.STATE_IDLE) {
                if (savedResumePositionMs > 0L) {
                    exoPlayer.seekTo(savedResumePositionMs)
                }
                exoPlayer.prepare()
            }
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
        } else {
            exoPlayer.volume = 0f
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
            if (userPaused) {
                userPaused = false
            }
            if (keepPreparedWhenInactive) {
                if (exoPlayer.playbackState == Player.STATE_IDLE) {
                    exoPlayer.prepare()
                }
            } else if (exoPlayer.playbackState != Player.STATE_IDLE) {
                savedResumePositionMs = exoPlayer.currentPosition
                    .coerceAtLeast(savedResumePositionMs)
                    .coerceAtLeast(0L)
                exoPlayer.stop()
            }
        }
    }

    LaunchedEffect(isActive, isBuffering, hasError, resolvedIsPhoto) {
        if (resolvedIsPhoto || !isActive || !isBuffering || hasError) {
            showBufferingSpinner = false
        } else {
            delay(240L)
            if (isActive && isBuffering && !hasError) {
                showBufferingSpinner = true
            }
        }
    }

    LaunchedEffect(exoPlayer, isActive, isScreenStarted, userPaused, resolvedIsPhoto, videoUri) {
        if (!isActive || !isScreenStarted || userPaused) return@LaunchedEffect
        var lastTickAtMs = SystemClock.elapsedRealtime()
        while (currentIsActive && currentIsScreenStarted && !currentUserPaused) {
            delay(250L)
            val nowMs = SystemClock.elapsedRealtime()
            val dt = (nowMs - lastTickAtMs).coerceIn(0L, 1_000L)
            lastTickAtMs = nowMs

            val isActivelyPlaying = resolvedIsPhoto ||
                (exoPlayer != null && exoPlayer.isPlaying && !isBuffering && !hasError)
            if (isActivelyPlaying) {
                watchTracker.activeWatchedMs += dt
                val playerDur = exoPlayer?.duration?.takeIf { it != C.TIME_UNSET && it > 0L }
                    ?: durationMs.takeIf { it > 0L } ?: 0L
                val curPos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
                if (curPos > watchTracker.maxPositionMs) {
                    watchTracker.maxPositionMs = curPos
                }
                if (playerDur > 0L && watchTracker.maxPositionMs >= (playerDur * 0.85).toLong()) {
                    watchTracker.completed = true
                } else if (playerDur <= 0L && watchTracker.activeWatchedMs >= 18_000L) {
                    watchTracker.completed = true
                }
                val crossedMilestone =
                    (watchTracker.lastReportedMs < 3_500L && watchTracker.activeWatchedMs >= 3_500L) ||
                        (watchTracker.lastReportedMs < 8_000L && watchTracker.activeWatchedMs >= 8_000L) ||
                        (watchTracker.lastReportedMs < 15_000L && watchTracker.activeWatchedMs >= 15_000L) ||
                        (watchTracker.lastReportedMs < 20_000L && watchTracker.activeWatchedMs >= 20_000L) ||
                        (watchTracker.completed && !watchTracker.lastReportedCompleted) ||
                        (watchTracker.loopCount > watchTracker.lastReportedLoops)
                if (crossedMilestone || (watchTracker.activeWatchedMs - watchTracker.lastReportedMs) >= 1_200L) {
                    watchTracker.lastReportedMs = watchTracker.activeWatchedMs
                    watchTracker.lastReportedLoops = watchTracker.loopCount
                    watchTracker.lastReportedCompleted = watchTracker.completed
                    currentOnActiveWatchProgress(
                        watchTracker.activeWatchedMs,
                        watchTracker.loopCount,
                        watchTracker.completed
                    )
                }
            }
        }
    }

    // Vsync-driven clock read only in Draw/graphicsLayer phases so PlayerView never recomposes or freezes per frame
    val fxTimeState = remember(videoUri, effectCode) { mutableFloatStateOf(0f) }
    val shouldAnimateEffect = isActive && !userPaused && CameraEffectFallbackEngine.requiresContinuousAnimation(effectCode)
    LaunchedEffect(shouldAnimateEffect, effectCode) {
        if (!shouldAnimateEffect) {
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(videoUri) {
                detectTapGestures(
                    onTap = {
                        userPaused = !userPaused
                    },
                    onDoubleTap = { offset ->
                        tapHeartOffset = offset
                        onDoubleTapLike()
                        scope.launch {
                            heartScale.snapTo(0.4f)
                            heartAlpha.snapTo(1f)
                            heartScale.animateTo(1.45f, tween(220))
                            heartScale.animateTo(1.1f, tween(120))
                            heartAlpha.animateTo(0f, tween(350))
                            tapHeartOffset = null
                        }
                    }
                )
            }
    ) {
        val targetResizeMode = if (preserveOriginalAspect) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT
        } else {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        }
        val effectiveAlignTop = shouldTopAlignVideo(videoAspectRatio, alignTop)
        val hasOverlayWork = remember(
            filterName,
            filterIntensity,
            effectCode,
            effectIntensity,
            extraBrightness,
            extraContrast,
            extraSaturation,
            extraWarmth
        ) {
            (filterName != "Normal" && filterIntensity > 0.01f) ||
                (effectCode != EffectShaderCode.NONE && effectIntensity > 0.01f) ||
                abs(extraBrightness) > 0.02f ||
                abs(extraContrast - 1f) > 0.02f ||
                abs(extraSaturation - 1f) > 0.02f ||
                abs(extraWarmth) > 0.02f
        }

        if (preserveOriginalAspect) {
            val mediaAlignment = if (effectiveAlignTop) Alignment.TopCenter else Alignment.Center
            val contentFrameGravity = if (effectiveAlignTop) (Gravity.TOP or Gravity.CENTER_HORIZONTAL) else Gravity.CENTER
            val motionMod = Modifier
                .fillMaxSize()
                .let { base ->
                    if (effectCode != EffectShaderCode.NONE) {
                        base.graphicsLayer {
                            val mt = CameraEffectFallbackEngine.computeMotionTransform(
                                effectCode,
                                effectIntensity,
                                fxTimeState.floatValue
                            )
                            scaleX = mt.scaleX
                            scaleY = mt.scaleY
                            translationX = size.width * mt.translationXFraction
                            translationY = size.height * mt.translationYFraction
                            rotationZ = mt.rotationZDeg
                            rotationX = mt.rotationXDeg
                            rotationY = mt.rotationYDeg
                        }
                    } else {
                        base
                    }
                }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = mediaAlignment
            ) {
                if (resolvedIsPhoto) {
                    val density = LocalDensity.current
                    BoxWithConstraints(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = mediaAlignment
                    ) {
                        val photoContainerModifier = if (videoAspectRatio != null) {
                            val (fitW, fitH) = computeOriginalFitSize(
                                containerWidthPx = constraints.maxWidth.toFloat(),
                                containerHeightPx = constraints.maxHeight.toFloat(),
                                mediaAspectRatio = videoAspectRatio
                            )
                            with(density) {
                                Modifier
                                    .size(width = fitW.toDp(), height = fitH.toDp())
                                    .align(mediaAlignment)
                            }
                        } else {
                            Modifier
                                .fillMaxSize()
                                .align(mediaAlignment)
                        }
                        Box(
                            modifier = photoContainerModifier.clipToBounds(),
                            contentAlignment = mediaAlignment
                        ) {
                            AsyncImage(
                                model = videoUri,
                                contentDescription = "Photo post",
                                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                                alignment = mediaAlignment,
                                onSuccess = { successState ->
                                    val w = successState.result.drawable.intrinsicWidth
                                    val h = successState.result.drawable.intrinsicHeight
                                    if (w > 0 && h > 0) {
                                        val ratio = w.toFloat() / h.toFloat()
                                        BladeVideoPlayerPool.cacheAspectRatio(videoUri, ratio)
                                        videoAspectRatio = ratio
                                    }
                                },
                                modifier = motionMod
                            )
                            if (hasOverlayWork) {
                                LiveCameraAndPlayerEffectOverlay(
                                    filterName = filterName,
                                    filterIntensity = filterIntensity,
                                    effectCode = effectCode,
                                    effectIntensity = effectIntensity,
                                    timeSec = 0f,
                                    timeSecProvider = { fxTimeState.floatValue },
                                    extraBrightness = extraBrightness,
                                    extraContrast = extraContrast,
                                    extraSaturation = extraSaturation,
                                    extraWarmth = extraWarmth,
                                    applyLegacyColorFallback = true
                                )
                            }
                        }
                    }
                } else {
                    if (exoPlayer != null) {
                        AndroidView(
                            factory = { ctx ->
                                (LayoutInflater.from(ctx).inflate(R.layout.view_blade_player, null, false) as PlayerView).apply {
                                    playerViewHolder.view = this
                                    player = exoPlayer
                                    useController = false
                                    isClickable = false
                                    isFocusable = false
                                    resizeMode = targetResizeMode
                                    setKeepContentOnPlayerReset(true)
                                    setShutterBackgroundColor(
                                        if (thumbnailUrl.isNotBlank()) android.graphics.Color.TRANSPARENT
                                        else android.graphics.Color.BLACK
                                    )
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    applyContentFrameGravity(this, contentFrameGravity)
                                }
                            },
                            update = { view ->
                                playerViewHolder.view = view
                                if (view.player !== exoPlayer) {
                                    view.player = exoPlayer
                                }
                                if (view.resizeMode != targetResizeMode) {
                                    view.resizeMode = targetResizeMode
                                }
                                applyContentFrameGravity(view, contentFrameGravity)
                            },
                            onRelease = { view ->
                                if (playerViewHolder.view === view) {
                                    playerViewHolder.view = null
                                }
                                view.player = null
                            },
                            modifier = motionMod
                        )
                    }

                    val thumbnailAlpha by animateFloatAsState(
                        targetValue = if (hasRenderedFirstFrame && exoPlayer != null) 0f else 1f,
                        animationSpec = tween(120),
                        label = "thumbCrossfadeFit"
                    )
                    if (thumbnailUrl.isNotBlank() && (thumbnailAlpha > 0.01f || exoPlayer == null)) {
                        val thumbModel = remember(thumbnailUrl) {
                            val headers = (context.applicationContext as? BladeApp)
                                ?.getMediaAuthHeadersIfNeeded(thumbnailUrl)
                                .orEmpty()
                            ImageRequest.Builder(context)
                                .data(thumbnailUrl)
                                .apply {
                                    headers.forEach { (k, v) -> addHeader(k, v) }
                                }
                                .crossfade(false)
                                .build()
                        }
                        AsyncImage(
                            model = thumbModel,
                            contentDescription = "Video thumbnail",
                            contentScale = ContentScale.Fit,
                            alignment = mediaAlignment,
                            onSuccess = { successState ->
                                if (videoAspectRatio == null) {
                                    val w = successState.result.drawable.intrinsicWidth
                                    val h = successState.result.drawable.intrinsicHeight
                                    if (w > 0 && h > 0) {
                                        val ratio = w.toFloat() / h.toFloat()
                                        BladeVideoPlayerPool.cacheAspectRatio(videoUri, ratio)
                                        videoAspectRatio = ratio
                                    }
                                }
                            },
                            modifier = motionMod
                                .graphicsLayer { alpha = thumbnailAlpha }
                                .testTag("video_thumbnail")
                        )
                    }

                    if (hasOverlayWork) {
                        val density = LocalDensity.current
                        BoxWithConstraints(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = mediaAlignment
                        ) {
                            val overlayMod = if (videoAspectRatio != null) {
                                val (fitW, fitH) = computeOriginalFitSize(
                                    containerWidthPx = constraints.maxWidth.toFloat(),
                                    containerHeightPx = constraints.maxHeight.toFloat(),
                                    mediaAspectRatio = videoAspectRatio
                                )
                                with(density) {
                                    Modifier
                                        .size(width = fitW.toDp(), height = fitH.toDp())
                                        .align(mediaAlignment)
                                }
                            } else {
                                Modifier
                                    .fillMaxSize()
                                    .align(mediaAlignment)
                            }
                            Box(modifier = overlayMod.clipToBounds()) {
                                LiveCameraAndPlayerEffectOverlay(
                                    filterName = filterName,
                                    filterIntensity = filterIntensity,
                                    effectCode = effectCode,
                                    effectIntensity = effectIntensity,
                                    timeSec = 0f,
                                    timeSecProvider = { fxTimeState.floatValue },
                                    extraBrightness = extraBrightness,
                                    extraContrast = extraContrast,
                                    extraSaturation = extraSaturation,
                                    extraWarmth = extraWarmth,
                                    applyLegacyColorFallback = true
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                val motionMod = Modifier
                    .fillMaxSize()
                    .let { base ->
                        if (effectCode != EffectShaderCode.NONE) {
                            base.graphicsLayer {
                                val mt = CameraEffectFallbackEngine.computeMotionTransform(
                                    effectCode,
                                    effectIntensity,
                                    fxTimeState.floatValue
                                )
                                scaleX = mt.scaleX
                                scaleY = mt.scaleY
                                translationX = size.width * mt.translationXFraction
                                translationY = size.height * mt.translationYFraction
                                rotationZ = mt.rotationZDeg
                                rotationX = mt.rotationXDeg
                                rotationY = mt.rotationYDeg
                            }
                        } else {
                            base
                        }
                    }
                if (resolvedIsPhoto) {
                    AsyncImage(
                        model = videoUri,
                        contentDescription = "Photo post",
                        contentScale = ContentScale.Crop,
                        modifier = motionMod
                    )
                } else {
                    if (exoPlayer != null) {
                        AndroidView(
                            factory = { ctx ->
                                (LayoutInflater.from(ctx).inflate(R.layout.view_blade_player, null, false) as PlayerView).apply {
                                    player = exoPlayer
                                    useController = false
                                    isClickable = false
                                    isFocusable = false
                                    resizeMode = targetResizeMode
                                    setShutterBackgroundColor(
                                        if (thumbnailUrl.isNotBlank()) android.graphics.Color.TRANSPARENT
                                        else android.graphics.Color.BLACK
                                    )
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                }
                            },
                            update = { view ->
                                if (view.player !== exoPlayer) {
                                    view.player = exoPlayer
                                }
                                if (view.resizeMode != targetResizeMode) {
                                    view.resizeMode = targetResizeMode
                                }
                            },
                            onRelease = { view ->
                                view.player = null
                            },
                            modifier = motionMod
                        )
                    }
                    val thumbnailAlphaCrop by animateFloatAsState(
                        targetValue = if (hasRenderedFirstFrame && exoPlayer != null) 0f else 1f,
                        animationSpec = tween(120),
                        label = "thumbCrossfadeCrop"
                    )
                    if (thumbnailUrl.isNotBlank() && (thumbnailAlphaCrop > 0.01f || exoPlayer == null)) {
                        val thumbModel = remember(thumbnailUrl) {
                            val headers = (context.applicationContext as? BladeApp)
                                ?.getMediaAuthHeadersIfNeeded(thumbnailUrl)
                                .orEmpty()
                            ImageRequest.Builder(context)
                                .data(thumbnailUrl)
                                .apply {
                                    headers.forEach { (k, v) -> addHeader(k, v) }
                                }
                                .crossfade(false)
                                .build()
                        }
                        AsyncImage(
                            model = thumbModel,
                            contentDescription = "Video thumbnail",
                            contentScale = ContentScale.Crop,
                            modifier = motionMod
                                .graphicsLayer { alpha = thumbnailAlphaCrop }
                                .testTag("video_thumbnail")
                        )
                    }
                }
            }

            LiveCameraAndPlayerEffectOverlay(
                filterName = filterName,
                filterIntensity = filterIntensity,
                effectCode = effectCode,
                effectIntensity = effectIntensity,
                timeSec = 0f,
                timeSecProvider = { fxTimeState.floatValue },
                extraBrightness = extraBrightness,
                extraContrast = extraContrast,
                extraSaturation = extraSaturation,
                extraWarmth = extraWarmth,
                applyLegacyColorFallback = true
            )
        }

        if (!resolvedIsPhoto && showBufferingSpinner && !hasError) {
            CircularProgressIndicator(
                color = TextWhite.copy(alpha = 0.75f),
                strokeWidth = 2.5.dp,
                modifier = Modifier
                    .size(34.dp)
                    .align(Alignment.Center)
            )
        }

        if (hasError && exoPlayer != null) {
            IconButton(
                onClick = {
                    hasError = false
                    isBuffering = true
                    audioRecoveryAttempts = 0
                    codecRecoveryAttempts = 0
                    playerPool.releaseAll()
                    if (savedResumePositionMs > 0L) {
                        exoPlayer.seekTo(savedResumePositionMs)
                    }
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = currentIsActive && !currentUserPaused
                },
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .align(Alignment.Center)
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Retry video",
                    tint = TextWhite,
                    modifier = Modifier.size(32.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = userPaused,
            enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.8f),
            exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.8f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Paused",
                    tint = TextWhite.copy(alpha = 0.9f),
                    modifier = Modifier.size(44.dp)
                )
            }
        }

        tapHeartOffset?.let { pos ->
            Icon(
                imageVector = Icons.Rounded.ThumbUp,
                contentDescription = null,
                tint = BladeCrimson,
                modifier = Modifier
                    .offset {
                        IntOffset((pos.x - 90).roundToInt(), (pos.y - 90).roundToInt())
                    }
                    .size(96.dp)
                    .scale(heartScale.value)
                    .alpha(heartAlpha.value)
            )
        }

        if (showSeekBar && !resolvedIsPhoto && exoPlayer != null) {
            VideoSeekOverlay(
                exoPlayer = exoPlayer,
                videoUri = videoUri,
                trimStartMs = trimStartMs,
                trimEndMs = trimEndMs,
                durationMs = durationMs,
                isActive = isActive,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
            )
        }
    }
}

@Composable
private fun VideoSeekOverlay(
    exoPlayer: ExoPlayer,
    videoUri: String,
    trimStartMs: Long,
    trimEndMs: Long,
    durationMs: Long,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val currentIsActive by rememberUpdatedState(isActive)
    var isScrubbing by remember(videoUri) { mutableStateOf(false) }
    var scrubProgress by remember(videoUri) { mutableFloatStateOf(0f) }
    var playbackProgress by remember(videoUri) { mutableFloatStateOf(0f) }
    var resolvedDurationMs by remember(videoUri) {
        val initialDur = if (trimEndMs > trimStartMs) trimEndMs - trimStartMs else durationMs
        mutableLongStateOf(initialDur.coerceAtLeast(0L))
    }
    var seekHoldUntilElapsedMs by remember(videoUri) { mutableLongStateOf(0L) }
    var lastLiveSeekAtMs by remember(videoUri) { mutableLongStateOf(0L) }

    LaunchedEffect(exoPlayer, isActive) {
        while (isActive) {
            if (currentIsActive && !isScrubbing) {
                val playerDur = exoPlayer.duration
                if (playerDur != C.TIME_UNSET && playerDur > 0L) {
                    resolvedDurationMs = playerDur
                }
                val dur = resolvedDurationMs
                if (dur > 0L && SystemClock.elapsedRealtime() >= seekHoldUntilElapsedMs) {
                    val pos = exoPlayer.currentPosition.coerceIn(0L, dur)
                    playbackProgress = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                }
            }
            delay(80L)
        }
    }

    val displayedProgress = if (isScrubbing) scrubProgress else playbackProgress
    VideoSeekProgressBar(
        progress = displayedProgress,
        durationMs = resolvedDurationMs,
        isScrubbing = isScrubbing,
        seekKey = videoUri,
        onScrubStart = { fraction ->
            val dur = resolvedDurationMs
            isScrubbing = true
            scrubProgress = fraction
            playbackProgress = fraction
            if (dur > 0L) {
                val targetMs = (fraction * dur).toLong().coerceIn(0L, dur)
                exoPlayer.seekTo(targetMs)
                lastLiveSeekAtMs = SystemClock.elapsedRealtime()
            }
        },
        onScrubMove = { fraction ->
            val dur = resolvedDurationMs
            scrubProgress = fraction
            playbackProgress = fraction
            if (dur > 0L) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastLiveSeekAtMs >= 90L) {
                    val targetMs = (fraction * dur).toLong().coerceIn(0L, dur)
                    exoPlayer.seekTo(targetMs)
                    lastLiveSeekAtMs = now
                }
            }
        },
        onScrubEnd = { fraction ->
            val dur = resolvedDurationMs
            playbackProgress = fraction
            scrubProgress = fraction
            if (dur > 0L) {
                val finalMs = (fraction * dur).toLong().coerceIn(0L, dur)
                exoPlayer.seekTo(finalMs)
                seekHoldUntilElapsedMs = SystemClock.elapsedRealtime() + 350L
            }
            isScrubbing = false
        },
        modifier = modifier
    )
}

@Composable
private fun VideoSeekProgressBar(
    progress: Float,
    durationMs: Long,
    isScrubbing: Boolean,
    seekKey: String,
    onScrubStart: (Float) -> Unit,
    onScrubMove: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestOnStart by rememberUpdatedState(onScrubStart)
    val latestOnMove by rememberUpdatedState(onScrubMove)
    val latestOnEnd by rememberUpdatedState(onScrubEnd)

    val trackHeight by animateDpAsState(
        targetValue = if (isScrubbing) 4.dp else 2.dp,
        animationSpec = tween(120),
        label = "seekTrackHeight"
    )
    val clampedProgress = progress.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .fillMaxWidth()
    ) {
        // Floating timestamp badge while dragging backward/forward
        AnimatedVisibility(
            visible = isScrubbing && durationMs > 0L,
            enter = fadeIn(tween(100)),
            exit = fadeOut(tween(140)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp)
        ) {
            val currentMs = (clampedProgress * durationMs).toLong().coerceIn(0L, durationMs)
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.78f),
                border = androidx.compose.foundation.BorderStroke(1.dp, BladeRed.copy(alpha = 0.55f))
            ) {
                Text(
                    text = "${formatDurationMs(currentMs)} / ${formatDurationMs(durationMs)}",
                    color = TextWhite,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        fontFeatureSettings = "tnum"
                    ),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }

        // 48dp invisible touch/drag hit area flush at the very top edge of the navigation bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .align(Alignment.BottomCenter)
                .testTag("video_seek_bar")
                .pointerInput(seekKey) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val w = size.width.coerceAtLeast(1).toFloat()
                        var latestFraction = (down.position.x / w).coerceIn(0f, 1f)
                        latestOnStart(latestFraction)

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                            if (change == null || !change.pressed) {
                                change?.consume()
                                latestOnEnd(latestFraction)
                                break
                            }
                            latestFraction = (change.position.x / w).coerceIn(0f, 1f)
                            change.consume()
                            latestOnMove(latestFraction)
                        }
                    }
                },
            contentAlignment = Alignment.BottomStart
        ) {
            // Razor-thin edge-to-edge track flush with the top of the navigation bar (no gap, no circle handle)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
                    .background(TextWhite.copy(alpha = 0.24f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = clampedProgress
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        }
                        .background(
                            Brush.horizontalGradient(listOf(BladeRed, BladeRedAccent))
                        )
                )
            }
        }
    }
}

private fun applyContentFrameGravity(playerView: PlayerView, targetGravity: Int) {
    if (playerView.tag == targetGravity) return
    val contentFrame = playerView.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame)
    val lp = contentFrame?.layoutParams as? FrameLayout.LayoutParams ?: return
    if (lp.gravity != targetGravity) {
        lp.gravity = targetGravity
        contentFrame.layoutParams = lp
        contentFrame.requestLayout()
    }
    playerView.tag = targetGravity
}

private fun PlaybackException.isAudioSinkDiscontinuityError(): Boolean {
    if (errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
    ) {
        return true
    }
    var cur: Throwable? = this
    while (cur != null) {
        if (cur is AudioSink.UnexpectedDiscontinuityException) return true
        if (cur.message?.contains("discontinuity", ignoreCase = true) == true) return true
        cur = cur.cause
    }
    return false
}
