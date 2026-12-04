package com.example.core.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.example.core.media.BladeMediaDiagnostics
import com.example.data.ai.AiCaptionCue
import com.example.ui.viewmodel.OverlayItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

data class VideoSegmentExportSpec(
    val uri: Uri,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val muteAudio: Boolean = false,
    val sourceDurationMs: Long = 0L
)

data class VideoCompressionConfig(
    val enabled: Boolean = true,
    val maxShortSidePx: Int = 720,
    val maxVideoBitrateBps: Int = 2_500_000,
    val bitratePassThroughCeilingBps: Int = 3_000_000,
    val targetVideoMimeType: String = MimeTypes.VIDEO_H264,
    val targetAudioMimeType: String = MimeTypes.AUDIO_AAC,
    val maxUploadFileBytes: Long = VideoUploadPolicy.DEFAULT_MAX_UPLOAD_FILE_BYTES
)

data class VideoExportRequest(
    val primaryUri: Uri,
    val segments: List<VideoSegmentExportSpec>,
    val filterName: String,
    val filterIntensity: Float,
    val effectShaderCode: Int = EffectShaderCode.NONE,
    val effectIntensity: Float = 1f,
    val brightness: Float,
    val contrast: Float,
    val saturation: Float,
    val warmth: Float,
    val rotationDegrees: Int,
    val aspectRatioMode: String, // "Original", "9:16", "1:1", "4:5", "16:9"
    val reversePlayback: Boolean = false,
    val pipUri: Uri? = null,
    val voiceOverPath: String? = null,
    val voiceOverVolume: Float = 1f,
    val voiceOverStartMs: Long = 0L,
    val musicUri: Uri? = null,
    val musicTrimStartMs: Long = 0L,
    val musicTrimEndMs: Long = 0L,
    val musicVolume: Float = 0.75f,
    val overlays: List<OverlayItem> = emptyList(),
    val captions: List<AiCaptionCue> = emptyList(),
    val sourceMetadata: VerifiedVideoMetadata? = null,
    val compressionConfig: VideoCompressionConfig = VideoCompressionConfig()
)

@UnstableApi
internal class VolumeAudioProcessor(gain: Float) : BaseAudioProcessor() {
    private val clampedGain = gain.coerceIn(0f, 1.5f)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val output = replaceOutputBuffer(remaining)
        while (inputBuffer.remaining() >= 2) {
            val scaled = VideoExportEngine.scalePcm16Sample(inputBuffer.short, clampedGain)
            output.putShort(scaled)
        }
        if (inputBuffer.hasRemaining()) {
            output.put(inputBuffer.get())
        }
        output.flip()
    }
}

object VideoExportEngine {

    internal fun scalePcm16Sample(sample: Short, gain: Float): Short {
        val safeGain = gain.coerceIn(0f, 1.5f)
        return (sample.toInt() * safeGain)
            .toInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }

    internal fun shouldStripOriginalAudio(
        segments: List<VideoSegmentExportSpec>,
        hasMusic: Boolean
    ): Boolean = hasMusic || segments.any { it.muteAudio }

    internal fun isSegmentCustomTrimmed(seg: VideoSegmentExportSpec): Boolean {
        return isSegmentCustomTrimmed(
            trimStartMs = seg.trimStartMs,
            trimEndMs = seg.trimEndMs,
            sourceDurationMs = seg.sourceDurationMs
        )
    }

    internal fun isSegmentCustomTrimmed(
        trimStartMs: Long,
        trimEndMs: Long,
        sourceDurationMs: Long
    ): Boolean {
        return trimStartMs > 0L ||
            (sourceDurationMs > 0L && trimEndMs > trimStartMs && trimEndMs < sourceDurationMs - 250L)
    }

    internal fun requiresExportTransform(
        request: VideoExportRequest,
        effectMedia3EffectsCount: Int,
        hasResolvedMusic: Boolean,
        hasVoiceOver: Boolean
    ): Boolean {
        return request.segments.size > 1 ||
            hasResolvedMusic ||
            hasVoiceOver ||
            request.overlays.isNotEmpty() ||
            request.captions.isNotEmpty() ||
            request.rotationDegrees % 360 != 0 ||
            (request.aspectRatioMode != "9:16" && request.aspectRatioMode != "Original") ||
            request.filterName != "Original" ||
            effectMedia3EffectsCount > 0 ||
            abs(request.brightness) > 0.02f ||
            abs(request.contrast - 1f) > 0.02f ||
            abs(request.saturation - 1f) > 0.02f ||
            abs(request.warmth) > 0.02f ||
            request.segments.any {
                isSegmentCustomTrimmed(it) ||
                    abs(it.speed - 1f) > 0.02f ||
                    it.muteAudio ||
                    it.volume < 0.98f
            }
    }

    internal fun mapOverlayNormalizedToNdc(
        xFraction: Float,
        yFraction: Float
    ): Pair<Float, Float> {
        val ndcX = (xFraction.coerceIn(0f, 1f) * 2f - 1f).coerceIn(-1f, 1f)
        val ndcY = (1f - yFraction.coerceIn(0f, 1f) * 2f).coerceIn(-1f, 1f)
        return ndcX to ndcY
    }

    internal fun isH264CompatibleSource(meta: VerifiedVideoMetadata): Boolean {
        val codec = meta.videoCodecMime.trim().lowercase()
        val mime = meta.mimeType.trim().lowercase()
        val isAvc = codec.isEmpty() || codec == MimeTypes.VIDEO_H264 || codec.contains("avc")
        val isMp4 = mime.isEmpty() || mime == "video/mp4" || mime.contains("mp4")
        return isAvc && isMp4
    }

    internal fun shouldCompressSource(
        meta: VerifiedVideoMetadata?,
        config: VideoCompressionConfig
    ): Boolean {
        if (!config.enabled || meta == null) return false
        if (!isH264CompatibleSource(meta)) return true
        if (meta.shortSidePx > config.maxShortSidePx) return true
        if (config.maxUploadFileBytes > 0L && meta.fileSizeBytes > config.maxUploadFileBytes) return true
        val effBitrate = meta.effectiveBitrateBps
        if (effBitrate > config.bitratePassThroughCeilingBps.toLong()) return true
        return false
    }

    internal fun shouldDownscaleShortSide(
        meta: VerifiedVideoMetadata?,
        config: VideoCompressionConfig
    ): Boolean {
        if (!config.enabled || config.maxShortSidePx <= 0 || meta == null) return false
        return meta.shortSidePx > config.maxShortSidePx
    }

    internal fun computeTargetDimensionsForMaxShortSide(
        orientedWidth: Int,
        orientedHeight: Int,
        maxShortSidePx: Int,
        aspectRatioMode: String = "Original"
    ): Pair<Int, Int>? {
        if (orientedWidth <= 0 || orientedHeight <= 0 || maxShortSidePx <= 0) return null
        val shortSide = minOf(orientedWidth, orientedHeight)
        if (shortSide <= maxShortSidePx) return null
        val normalizedEvenMax = ((maxShortSidePx.coerceAtLeast(2)) / 2) * 2
        return when (aspectRatioMode) {
            "1:1" -> normalizedEvenMax to normalizedEvenMax
            "4:5" -> normalizedEvenMax to (((normalizedEvenMax * 5f / 4f).roundToInt() / 2) * 2)
            "16:9" -> (((normalizedEvenMax * 16f / 9f).roundToInt() / 2) * 2) to normalizedEvenMax
            else -> {
                val scale = maxShortSidePx.toFloat() / shortSide.toFloat()
                val evenW = ((orientedWidth * scale).roundToInt().coerceAtLeast(2) / 2) * 2
                val evenH = ((orientedHeight * scale).roundToInt().coerceAtLeast(2) / 2) * 2
                evenW to evenH
            }
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun exportVideo(
        context: Context,
        request: VideoExportRequest,
        onProgress: (Float) -> Unit
    ): Result<Uri> = withContext(Dispatchers.Main) {
        val wantsMusic = request.musicUri != null && request.musicVolume > 0.02f
        val (resolvedMusicUri, downloadedTempMusic) = if (wantsMusic && request.musicUri != null) {
            resolvePlayableMusicUri(context, request.musicUri)
        } else {
            null to null
        }

        if (wantsMusic && resolvedMusicUri == null) {
            runCatching { downloadedTempMusic?.delete() }
            return@withContext Result.failure(
                IllegalStateException("Unable to load the selected sound track. Please pick the sound again.")
            )
        }

        var silentVoLeadFile: File? = null
        try {
            val hasResolvedMusic = resolvedMusicUri != null
            val voiceOverFile = request.voiceOverPath
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it) }
                ?.takeIf { it.exists() && it.length() > 0L }
            val hasVoiceOver = voiceOverFile != null && request.voiceOverVolume > 0.02f

            val effectMedia3Effects = VideoEffectsCatalog.buildMedia3Effects(
                effectCode = request.effectShaderCode,
                intensity = request.effectIntensity
            )
            val needsTransform = requiresExportTransform(
                request = request,
                effectMedia3EffectsCount = effectMedia3Effects.size,
                hasResolvedMusic = hasResolvedMusic,
                hasVoiceOver = hasVoiceOver
            )
            val sourceMeta = request.sourceMetadata
            val compressionCfg = request.compressionConfig
            val needsCompression = shouldCompressSource(sourceMeta, compressionCfg)
            val rawSizeBytes = sourceMeta?.fileSizeBytes ?: 0L

            if (!needsTransform && !needsCompression && request.segments.size <= 1) {
                BladeMediaDiagnostics.recordCompressionResult(
                    rawBytes = rawSizeBytes,
                    outputBytes = rawSizeBytes,
                    transcoded = false
                )
                onProgress(1f)
                return@withContext Result.success(request.primaryUri)
            }

            val videoEffects = mutableListOf<Effect>()
            videoEffects.addAll(
                VideoFilterCatalog.buildMedia3Effects(
                    filterName = request.filterName,
                    filterIntensity = request.filterIntensity,
                    extraBrightness = request.brightness,
                    extraContrast = request.contrast,
                    extraSaturation = request.saturation,
                    extraWarmth = request.warmth
                )
            )
            videoEffects.addAll(effectMedia3Effects)
            if (request.rotationDegrees % 360 != 0) {
                videoEffects.add(
                    ScaleAndRotateTransformation.Builder()
                        .setRotationDegrees((360 - (request.rotationDegrees % 360)).toFloat())
                        .build()
                )
            }
            when (request.aspectRatioMode) {
                "1:1" -> videoEffects.add(Crop(-1f, 1f, -0.5625f, 0.5625f))
                "4:5" -> videoEffects.add(Crop(-1f, 1f, -0.703f, 0.703f))
                "16:9" -> videoEffects.add(Crop(-1f, 1f, -0.316f, 0.316f))
            }
            if (shouldDownscaleShortSide(sourceMeta, compressionCfg) && sourceMeta != null) {
                computeTargetDimensionsForMaxShortSide(
                    orientedWidth = sourceMeta.orientedWidth,
                    orientedHeight = sourceMeta.orientedHeight,
                    maxShortSidePx = compressionCfg.maxShortSidePx,
                    aspectRatioMode = request.aspectRatioMode
                )?.let { (_, targetHeight) ->
                    videoEffects.add(Presentation.createForHeight(targetHeight))
                }
            }
            val textureOverlays = buildTextureOverlays(request.overlays, request.captions)
            if (textureOverlays.isNotEmpty()) {
                videoEffects.add(OverlayEffect(textureOverlays))
            }

            val segmentList = request.segments.ifEmpty {
                listOf(VideoSegmentExportSpec(request.primaryUri, 0L, 60_000L))
            }

            val editedItems = segmentList.map { seg ->
                val isCustomTrimmed = isSegmentCustomTrimmed(seg)
                val itemBuilder = MediaItem.Builder().setUri(seg.uri)
                if (isCustomTrimmed) {
                    val clipping = MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(seg.trimStartMs.coerceAtLeast(0L))
                        .apply {
                            if (seg.trimEndMs > seg.trimStartMs) setEndPositionMs(seg.trimEndMs)
                        }
                        .build()
                    itemBuilder.setClippingConfiguration(clipping)
                }
                val mediaItem = itemBuilder.build()

                val stripSegAudio = seg.muteAudio || seg.volume <= 0.02f
                val audioProcessors = mutableListOf<AudioProcessor>()
                if (!stripSegAudio) {
                    if (abs(seg.speed - 1f) > 0.02f) {
                        audioProcessors.add(SonicAudioProcessor().apply { setSpeed(seg.speed.coerceIn(0.3f, 3f)) })
                    }
                    if (abs(seg.volume - 1f) > 0.02f) {
                        audioProcessors.add(VolumeAudioProcessor(seg.volume))
                    }
                }

                EditedMediaItem.Builder(mediaItem)
                    .setRemoveAudio(stripSegAudio)
                    .setEffects(Effects(audioProcessors, videoEffects))
                    .build()
            }

            val mainSequence = EditedMediaItemSequence.Builder(editedItems).build()

            val voiceOverSequence = if (hasVoiceOver && voiceOverFile != null) {
                val voItem = MediaItem.Builder()
                    .setUri(Uri.fromFile(voiceOverFile))
                    .build()
                val voProcessors = if (abs(request.voiceOverVolume - 1f) > 0.02f) {
                    listOf<AudioProcessor>(VolumeAudioProcessor(request.voiceOverVolume))
                } else {
                    emptyList()
                }
                val editedVo = EditedMediaItem.Builder(voItem)
                    .setRemoveVideo(true)
                    .setEffects(Effects(voProcessors, emptyList()))
                    .build()
                val items = mutableListOf<EditedMediaItem>()
                if (request.voiceOverStartMs > 150L) {
                    silentVoLeadFile = withContext(Dispatchers.IO) {
                        createSilentWavFile(context.cacheDir, request.voiceOverStartMs)
                    }
                    silentVoLeadFile?.let { leadFile ->
                        items.add(
                            EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(leadFile)))
                                .setRemoveVideo(true)
                                .build()
                        )
                    }
                }
                items.add(editedVo)
                EditedMediaItemSequence.Builder(items)
                    .setIsLooping(false)
                    .build()
            } else null

            if (hasResolvedMusic && resolvedMusicUri != null) {
                val musicClip = MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(request.musicTrimStartMs.coerceAtLeast(0L))
                    .apply {
                        if (request.musicTrimEndMs > request.musicTrimStartMs) {
                            setEndPositionMs(request.musicTrimEndMs)
                        }
                    }
                    .build()
                val musicItem = MediaItem.Builder()
                    .setUri(resolvedMusicUri)
                    .setClippingConfiguration(musicClip)
                    .build()
                val musicProcessors = if (abs(request.musicVolume - 1f) > 0.02f) {
                    listOf<AudioProcessor>(VolumeAudioProcessor(request.musicVolume))
                } else {
                    emptyList()
                }
                val editedMusic = EditedMediaItem.Builder(musicItem)
                    .setRemoveVideo(true)
                    .setEffects(Effects(musicProcessors, emptyList()))
                    .build()

                val loopedMusicSequence = EditedMediaItemSequence.Builder(listOf(editedMusic))
                    .setIsLooping(true)
                    .build()
                val loopedSequences = listOfNotNull(mainSequence, loopedMusicSequence, voiceOverSequence)
                val loopedRes = withTimeoutOrNull(90_000L) {
                    runTransformerWithCompressionFallback(
                        context = context,
                        composition = Composition.Builder(loopedSequences).build(),
                        compressionConfig = compressionCfg,
                        rawSizeBytes = rawSizeBytes,
                        allowOriginalOnFailure = false,
                        fallbackUri = request.primaryUri,
                        onProgress = onProgress
                    )
                }
                if (loopedRes != null && loopedRes.isSuccess) return@withContext loopedRes

                val nonLoopedMusicSequence = EditedMediaItemSequence.Builder(listOf(editedMusic))
                    .setIsLooping(false)
                    .build()
                val nonLoopedSequences = listOfNotNull(mainSequence, nonLoopedMusicSequence, voiceOverSequence)
                val nonLoopedRes = withTimeoutOrNull(90_000L) {
                    runTransformerWithCompressionFallback(
                        context = context,
                        composition = Composition.Builder(nonLoopedSequences).build(),
                        compressionConfig = compressionCfg,
                        rawSizeBytes = rawSizeBytes,
                        allowOriginalOnFailure = false,
                        fallbackUri = request.primaryUri,
                        onProgress = onProgress
                    )
                }
                return@withContext nonLoopedRes
                    ?: loopedRes
                    ?: Result.failure(IllegalStateException("Audio muxing timed out. Please try a shorter clip or another audio file."))
            }

            val sequences = listOfNotNull(mainSequence, voiceOverSequence)
            val allowRawFallback = !needsTransform &&
                request.segments.size <= 1 &&
                sourceMeta != null &&
                isH264CompatibleSource(sourceMeta) &&
                (compressionCfg.maxUploadFileBytes <= 0L || rawSizeBytes in 1L..compressionCfg.maxUploadFileBytes)

            val exportOutcome = withTimeoutOrNull(90_000L) {
                runTransformerWithCompressionFallback(
                    context = context,
                    composition = Composition.Builder(sequences).build(),
                    compressionConfig = compressionCfg,
                    rawSizeBytes = rawSizeBytes,
                    allowOriginalOnFailure = allowRawFallback,
                    fallbackUri = request.primaryUri,
                    onProgress = onProgress
                )
            } ?: if (allowRawFallback) {
                BladeMediaDiagnostics.recordCompressionResult(rawSizeBytes, rawSizeBytes, transcoded = false)
                onProgress(1f)
                Result.success(request.primaryUri)
            } else {
                Result.failure(IllegalStateException("Video rendering timed out. Please try again."))
            }

            if (!needsTransform && exportOutcome.isSuccess) {
                val outUri = exportOutcome.getOrThrow()
                val outFile = outUri.path?.let { File(it) }
                val outSize = outFile?.length() ?: 0L
                if (rawSizeBytes > 0L && outSize >= rawSizeBytes && allowRawFallback) {
                    runCatching { outFile?.delete() }
                    BladeMediaDiagnostics.recordCompressionResult(rawSizeBytes, rawSizeBytes, transcoded = false)
                    return@withContext Result.success(request.primaryUri)
                }
                BladeMediaDiagnostics.recordCompressionResult(rawSizeBytes, outSize, transcoded = outUri != request.primaryUri)
            } else if (exportOutcome.isSuccess) {
                val outUri = exportOutcome.getOrThrow()
                val outSize = outUri.path?.let { File(it).length() } ?: 0L
                BladeMediaDiagnostics.recordCompressionResult(rawSizeBytes, outSize, transcoded = true)
            }
            exportOutcome
        } finally {
            runCatching { downloadedTempMusic?.delete() }
            runCatching { silentVoLeadFile?.delete() }
        }
    }

    @OptIn(UnstableApi::class)
    private fun buildTextureOverlays(
        overlays: List<OverlayItem>,
        captions: List<AiCaptionCue>
    ): List<TextureOverlay> {
        val result = mutableListOf<TextureOverlay>()
        val hiddenSettings = OverlaySettings.Builder().setAlphaScale(0f).build()

        overlays.forEach { item ->
            val bmp = renderOverlayBitmap(item) ?: return@forEach
            val (ndcX, ndcY) = mapOverlayNormalizedToNdc(item.xFraction, item.yFraction)
            val safeScale = item.scale.coerceIn(0.4f, 3f)
            val visibleSettings = OverlaySettings.Builder()
                .setAlphaScale(1f)
                .setBackgroundFrameAnchor(ndcX, ndcY)
                .setOverlayFrameAnchor(0f, 0f)
                .setScale(safeScale, safeScale)
                .setRotationDegrees(-item.rotationDegrees)
                .build()
            val startUs = item.startMs.coerceAtLeast(0L) * 1000L
            val endUs = item.endMs.coerceAtLeast(item.startMs + 200L) * 1000L
            result.add(
                object : BitmapOverlay() {
                    override fun getBitmap(presentationTimeUs: Long): Bitmap = bmp
                    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                        return if (presentationTimeUs in startUs..endUs) visibleSettings else hiddenSettings
                    }
                }
            )
        }

        captions.forEach { cue ->
            val captionItem = OverlayItem(
                text = cue.text,
                isSticker = false,
                colorArgb = 0xFFFFD166L,
                xFraction = 0.5f,
                yFraction = 0.84f,
                scale = 0.92f,
                hasBackground = true,
                backgroundArgb = 0xC8000000L,
                startMs = cue.startMs,
                endMs = cue.endMs
            )
            val bmp = renderOverlayBitmap(captionItem) ?: return@forEach
            val (ndcX, ndcY) = mapOverlayNormalizedToNdc(captionItem.xFraction, captionItem.yFraction)
            val visibleSettings = OverlaySettings.Builder()
                .setAlphaScale(1f)
                .setBackgroundFrameAnchor(ndcX, ndcY)
                .setOverlayFrameAnchor(0f, 0f)
                .setScale(0.92f, 0.92f)
                .build()
            val startUs = cue.startMs.coerceAtLeast(0L) * 1000L
            val endUs = cue.endMs.coerceAtLeast(cue.startMs + 250L) * 1000L
            result.add(
                object : BitmapOverlay() {
                    override fun getBitmap(presentationTimeUs: Long): Bitmap = bmp
                    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                        return if (presentationTimeUs in startUs..endUs) visibleSettings else hiddenSettings
                    }
                }
            )
        }
        return result
    }

    private fun renderOverlayBitmap(item: OverlayItem): Bitmap? {
        val text = item.text.trim()
        if (text.isEmpty()) return null
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = if (item.isSticker) 112f else 56f
            color = item.colorArgb.toInt()
            textAlign = Paint.Align.LEFT
            typeface = when (item.fontStyleIndex % 4) {
                1 -> Typeface.SERIF
                2 -> Typeface.MONOSPACE
                3 -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
                else -> Typeface.DEFAULT_BOLD
            }
            if (!item.isSticker && !item.hasBackground) {
                setShadowLayer(6f, 2f, 2f, Color.BLACK)
            }
        }
        val lines = text.split('\n').ifEmpty { listOf(text) }
        val maxLineW = lines.maxOfOrNull { textPaint.measureText(it) } ?: 64f
        val fm = textPaint.fontMetrics
        val lineH = (fm.descent - fm.ascent).coerceAtLeast(32f)
        val padH = if (item.isSticker) 20f else if (item.hasBackground) 34f else 18f
        val padV = if (item.isSticker) 20f else if (item.hasBackground) 20f else 14f
        val widthPx = (maxLineW + padH * 2f).roundToInt().coerceIn(32, 1024)
        val heightPx = (lines.size * lineH + padV * 2f).roundToInt().coerceIn(32, 1024)

        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (!item.isSticker && item.hasBackground) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = item.backgroundArgb.toInt()
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), 22f, 22f, bgPaint)
        }
        lines.forEachIndexed { idx, line ->
            val baseline = padV - fm.ascent + idx * lineH
            canvas.drawText(line, padH, baseline, textPaint)
        }
        return bitmap
    }

    internal fun createSilentWavFile(cacheDir: File, durationMs: Long): File? {
        val safeMs = durationMs.coerceIn(100L, 180_000L)
        val sampleRate = 16_000
        val channels = 1
        val bitsPerSample = 16
        val bytesPerSample = channels * (bitsPerSample / 8)
        val totalSamples = ((sampleRate * safeMs) / 1000L).toInt().coerceAtLeast(160)
        val dataBytes = totalSamples * bytesPerSample
        val totalChunkSize = 36 + dataBytes

        return runCatching {
            val file = File(cacheDir, "blade_silence_${System.currentTimeMillis()}.wav")
            FileOutputStream(file).use { out ->
                val header = ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                    put("RIFF".toByteArray(Charsets.US_ASCII))
                    putInt(totalChunkSize)
                    put("WAVE".toByteArray(Charsets.US_ASCII))
                    put("fmt ".toByteArray(Charsets.US_ASCII))
                    putInt(16) // PCM fmt chunk size
                    putShort(1.toShort()) // PCM format
                    putShort(channels.toShort())
                    putInt(sampleRate)
                    putInt(sampleRate * bytesPerSample)
                    putShort(bytesPerSample.toShort())
                    putShort(bitsPerSample.toShort())
                    put("data".toByteArray(Charsets.US_ASCII))
                    putInt(dataBytes)
                }.array()
                out.write(header)
                val zeroChunk = ByteArray(minOf(dataBytes, 8192))
                var remaining = dataBytes
                while (remaining > 0) {
                    val toWrite = minOf(remaining, zeroChunk.size)
                    out.write(zeroChunk, 0, toWrite)
                    remaining -= toWrite
                }
            }
            file
        }.getOrNull()
    }

    private suspend fun resolvePlayableMusicUri(
        context: Context,
        musicUri: Uri
    ): Pair<Uri?, File?> {
        val scheme = musicUri.scheme?.lowercase()
        if (scheme == "file" || scheme == "content") {
            return musicUri to null
        }
        if (scheme == "http" || scheme == "https") {
            return withContext(Dispatchers.IO) {
                var tmpFile: File? = null
                try {
                    val pathExt = musicUri.lastPathSegment
                        ?.substringAfterLast('.', "")
                        ?.lowercase()
                        ?.takeIf { it in setOf("mp3", "m4a", "aac", "wav", "ogg", "mp4", "webm") }
                        ?: "m4a"
                    val file = File(context.cacheDir, "blade_remote_audio_${System.currentTimeMillis()}.$pathExt")
                    tmpFile = file
                    val conn = URL(musicUri.toString()).openConnection().apply {
                        connectTimeout = 15_000
                        readTimeout = 20_000
                    }
                    conn.getInputStream().use { input ->
                        file.outputStream().use { out -> input.copyTo(out) }
                    }
                    if (file.exists() && file.length() > 0L) {
                        Uri.fromFile(file) to file
                    } else {
                        runCatching { file.delete() }
                        null to null
                    }
                } catch (_: Throwable) {
                    runCatching { tmpFile?.delete() }
                    null to null
                }
            }
        }
        return null to null
    }

    @OptIn(UnstableApi::class)
    private suspend fun runTransformerWithCompressionFallback(
        context: Context,
        composition: Composition,
        compressionConfig: VideoCompressionConfig,
        rawSizeBytes: Long,
        allowOriginalOnFailure: Boolean,
        fallbackUri: Uri,
        onProgress: (Float) -> Unit
    ): Result<Uri> {
        val compressedAttempt = runTransformer(
            context = context,
            composition = composition,
            compressionConfig = compressionConfig,
            useCustomEncoderSettings = compressionConfig.enabled,
            onProgress = onProgress
        )
        if (compressedAttempt.isSuccess) return compressedAttempt

        val relaxedAttempt = if (compressionConfig.enabled) {
            runTransformer(
                context = context,
                composition = composition,
                compressionConfig = compressionConfig,
                useCustomEncoderSettings = false,
                onProgress = onProgress
            )
        } else {
            compressedAttempt
        }
        if (relaxedAttempt.isSuccess) return relaxedAttempt

        if (allowOriginalOnFailure) {
            BladeMediaDiagnostics.recordCompressionResult(rawSizeBytes, rawSizeBytes, transcoded = false)
            onProgress(1f)
            return Result.success(fallbackUri)
        }
        return relaxedAttempt
    }

    @OptIn(UnstableApi::class)
    private suspend fun runTransformer(
        context: Context,
        composition: Composition,
        compressionConfig: VideoCompressionConfig = VideoCompressionConfig(),
        useCustomEncoderSettings: Boolean = true,
        onProgress: (Float) -> Unit
    ): Result<Uri> {
        val outFile = File(context.cacheDir, "blade_export_${System.currentTimeMillis()}.mp4")
        if (outFile.exists()) outFile.delete()

        return suspendCancellableCoroutine { cont ->
            val handler = Handler(Looper.getMainLooper())
            val progressHolder = ProgressHolder()
            var finished = false
            lateinit var transformer: Transformer

            val pollRunnable = object : Runnable {
                override fun run() {
                    if (finished) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((progressHolder.progress / 100f).coerceIn(0.05f, 0.98f))
                    }
                    handler.postDelayed(this, 120L)
                }
            }

            val builder = Transformer.Builder(context)
                .setVideoMimeType(compressionConfig.targetVideoMimeType)
                .setAudioMimeType(compressionConfig.targetAudioMimeType)
            if (useCustomEncoderSettings && compressionConfig.maxVideoBitrateBps > 0) {
                val encoderFactory = DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(
                        VideoEncoderSettings.Builder()
                            .setBitrate(compressionConfig.maxVideoBitrateBps)
                            .build()
                    )
                    .setEnableFallback(true)
                    .build()
                builder.setEncoderFactory(encoderFactory)
            }

            transformer = builder
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        finished = true
                        handler.removeCallbacks(pollRunnable)
                        if (!outFile.exists() || outFile.length() <= 1024L) {
                            runCatching { outFile.delete() }
                            if (cont.isActive) {
                                cont.resume(Result.failure(IllegalStateException("Exported video file is empty or incomplete.")))
                            }
                            return
                        }
                        onProgress(1f)
                        if (cont.isActive) cont.resume(Result.success(Uri.fromFile(outFile)))
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        finished = true
                        handler.removeCallbacks(pollRunnable)
                        runCatching { outFile.delete() }
                        if (cont.isActive) cont.resume(Result.failure(exportException))
                    }
                })
                .build()

            runCatching {
                transformer.start(composition, outFile.absolutePath)
                handler.post(pollRunnable)
            }.onFailure { err ->
                finished = true
                handler.removeCallbacks(pollRunnable)
                runCatching { outFile.delete() }
                if (cont.isActive) cont.resume(Result.failure(err))
            }

            cont.invokeOnCancellation {
                finished = true
                handler.removeCallbacks(pollRunnable)
                runCatching { transformer.cancel() }
                runCatching { outFile.delete() }
            }
        }
    }
}

class StudioVoiceOverRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null

    fun startRecording(): Result<File> = runCatching {
        stopRecording()
        val file = File(context.cacheDir, "blade_vo_${System.currentTimeMillis()}.m4a")
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        rec.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(44_100)
            setAudioEncodingBitRate(96_000)
            setOutputFile(file.absolutePath)
            prepare()
            start()
        }
        recorder = rec
        outputFile = file
        file
    }

    fun stopRecording(): File? {
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
        return outputFile?.takeIf { it.exists() && it.length() > 0L }
    }

    fun release() {
        runCatching { recorder?.release() }
        recorder = null
    }
}
