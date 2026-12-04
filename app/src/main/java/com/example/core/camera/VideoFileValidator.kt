package com.example.core.camera

import android.content.ContentResolver
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

object VideoUploadPolicy {
    const val DEFAULT_MAX_RAW_FILE_BYTES: Long = 500L * 1024L * 1024L // 500 MB pre-compression cap
    const val DEFAULT_MAX_UPLOAD_FILE_BYTES: Long = 100L * 1024L * 1024L // 100 MB post-compression upload cap

    val SUPPORTED_VIDEO_MIME_TYPES: Set<String> = setOf(
        "video/mp4",
        "video/quicktime",
        "video/x-matroska",
        "video/webm",
        "video/3gpp",
        "video/avc",
        "video/hevc"
    )

    val SUPPORTED_VIDEO_EXTENSIONS: Set<String> = setOf(
        "mp4", "m4v", "mov", "mkv", "webm", "3gp"
    )

    fun isSupportedMimeType(mimeType: String?): Boolean {
        val clean = mimeType?.trim()?.lowercase()?.substringBefore(';').orEmpty()
        if (clean.isEmpty()) return true // Unknown provider MIME falls back to container inspection
        if (clean in SUPPORTED_VIDEO_MIME_TYPES) return true
        return clean.startsWith("video/")
    }

    fun isSupportedExtension(uriString: String): Boolean {
        val clean = uriString.trim().lowercase().substringBefore('?')
        val lastSeg = clean.substringAfterLast('/', clean)
        val dotIdx = lastSeg.lastIndexOf('.')
        if (dotIdx <= 0 || dotIdx == lastSeg.lastIndex) return true // content:// URIs often have no extension
        val ext = lastSeg.substring(dotIdx + 1)
        if (ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "mp3", "wav", "m4a", "aac", "txt", "pdf")) {
            return false
        }
        return ext in SUPPORTED_VIDEO_EXTENSIONS
    }

    fun validateFileSize(sizeBytes: Long, maxBytes: Long): String? {
        if (sizeBytes <= 0L) return "Video file is missing or empty. Please record or select a valid video."
        if (maxBytes > 0L && sizeBytes > maxBytes) {
            val actualMb = sizeBytes / (1024.0 * 1024.0)
            val limitMb = maxBytes / (1024.0 * 1024.0)
            return String.format(
                java.util.Locale.US,
                "Video file is too large (%.1f MB). Maximum allowed upload size is %.0f MB.",
                actualMb,
                limitMb
            )
        }
        return null
    }
}

data class VerifiedVideoMetadata(
    val uri: Uri,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val hasVideoTrack: Boolean,
    val hasAudioTrack: Boolean,
    val videoSampleCount: Int,
    val videoSpanMs: Long,
    val audioSampleCount: Int,
    val hasValidTimestamps: Boolean,
    val isPlayable: Boolean,
    val mimeType: String = "",
    val videoCodecMime: String = "",
    val videoBitrateBps: Int = 0
) {
    val orientedWidth: Int
        get() = if (rotationDegrees % 180 != 0 && height > 0) height else width

    val orientedHeight: Int
        get() = if (rotationDegrees % 180 != 0 && width > 0) width else height

    val shortSidePx: Int
        get() = minOf(orientedWidth, orientedHeight).coerceAtLeast(0)

    val effectiveBitrateBps: Long
        get() = when {
            videoBitrateBps > 0 -> videoBitrateBps.toLong()
            durationMs > 0L && fileSizeBytes > 0L -> (fileSizeBytes * 8_000L) / durationMs
            else -> 0L
        }
}

/**
 * Verifies that a camera-recorded, exported, or gallery video file is completely finalized,
 * closed, non-empty, contains valid video/audio tracks, valid presentation timestamps,
 * accurate duration metadata, and decodable frames before entering editing or upload.
 */
object VideoFileValidator {

    private const val TAG = "VideoFileValidator"

    /**
     * Resolves the authoritative video duration from container metadata, track format,
     * scanned video sample PTS span, and (when available) CameraX recording stats.
     * Prevents collapsed 0ms / ~1s header glitches when the video stream spans longer.
     */
    fun resolveEffectiveDurationMs(
        retrieverDurationMs: Long,
        trackDurationMs: Long,
        sampleSpanMs: Long,
        recordedStatsDurationMs: Long = 0L
    ): Long {
        val headerDur = maxOf(retrieverDurationMs.coerceAtLeast(0L), trackDurationMs.coerceAtLeast(0L))
        val span = sampleSpanMs.coerceAtLeast(0L)
        val stats = recordedStatsDurationMs.coerceAtLeast(0L)

        // If scanned video sample PTS span is substantial and header metadata was truncated/missing,
        // trust the actual encoded video frames' PTS span.
        if (span > 0L && (headerDur <= 0L || (span > headerDur + 1200L && headerDur <= 2000L))) {
            return span
        }
        if (headerDur > 0L && span > 0L) {
            return maxOf(headerDur, span)
        }
        if (headerDur > 0L) return headerDur
        if (span > 0L) return span
        return stats
    }

    /**
     * Validates that an already-finalized camera recording file is completely flushed to disk,
     * readable, playable, and has consistent duration & timestamps. If the recorded container has
     * truncated duration metadata or an empty audio track while containing full video frames,
     * cleanly remuxes into a freshly finalized MP4 via [MediaMuxer].
     */
    suspend fun verifyAndFinalizeRecordedVideo(
        context: Context,
        recordedFile: File,
        recordedStatsDurationMs: Long,
        expectedAudio: Boolean
    ): Result<VerifiedVideoMetadata> = withContext(Dispatchers.IO) {
        // Ensure filesystem metadata/size has settled cleanly after VideoRecordEvent.Finalize
        var waitAttempts = 0
        while ((!recordedFile.exists() || recordedFile.length() <= 0L) && waitAttempts < 10) {
            delay(50L)
            waitAttempts++
        }

        if (!recordedFile.exists()) {
            return@withContext Result.failure(IllegalStateException("Recorded video file does not exist."))
        }
        if (recordedFile.length() <= 1024L) {
            return@withContext Result.failure(IllegalStateException("Recorded video file is empty or incomplete."))
        }

        val initialUri = Uri.fromFile(recordedFile)
        val initialMeta = inspectFile(
            file = recordedFile,
            uri = initialUri,
            recordedStatsDurationMs = recordedStatsDurationMs
        )

        if (!initialMeta.hasVideoTrack || initialMeta.videoSampleCount < 2) {
            return@withContext Result.failure(
                IllegalStateException("Recorded video contains no valid video frames.")
            )
        }

        val needsAudioStripOrHeaderRemux =
            (expectedAudio && initialMeta.hasAudioTrack && initialMeta.audioSampleCount == 0) ||
                (initialMeta.videoSpanMs > 2500L && initialMeta.durationMs <= 2000L) ||
                !initialMeta.hasValidTimestamps ||
                !initialMeta.isPlayable

        if (needsAudioStripOrHeaderRemux) {
            val remuxedFile = File(
                recordedFile.parentFile ?: context.cacheDir,
                "blade_rec_fixed_${System.currentTimeMillis()}.mp4"
            )
            val includeAudio = initialMeta.hasAudioTrack && initialMeta.audioSampleCount > 0
            val remuxOk = remuxToCleanMp4(
                sourceFile = recordedFile,
                destFile = remuxedFile,
                rotationDegrees = initialMeta.rotationDegrees,
                includeAudio = includeAudio
            )
            if (remuxOk && remuxedFile.exists() && remuxedFile.length() > 1024L) {
                val fixedMeta = inspectFile(
                    file = remuxedFile,
                    uri = Uri.fromFile(remuxedFile),
                    recordedStatsDurationMs = recordedStatsDurationMs
                )
                if (fixedMeta.hasVideoTrack && fixedMeta.isPlayable && fixedMeta.durationMs > 0L) {
                    runCatching { recordedFile.delete() }
                    return@withContext Result.success(fixedMeta)
                }
            }
            runCatching { remuxedFile.delete() }
        }

        if (initialMeta.durationMs <= 0L) {
            return@withContext Result.failure(IllegalStateException("Recorded video has invalid duration metadata."))
        }
        if (!initialMeta.isPlayable) {
            return@withContext Result.failure(IllegalStateException("Recorded video could not be decoded for playback."))
        }

        if (expectedAudio && !initialMeta.hasAudioTrack) {
            Log.w(TAG, "Audio was enabled during capture, but finalized file has video track only.")
        }

        Result.success(initialMeta)
    }

    fun computeSha256Hex(contentResolver: ContentResolver, uri: Uri): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        contentResolver.openInputStream(uri)?.use { stream ->
            var read: Int
            while (stream.read(buf).also { read = it } != -1) {
                digest.update(buf, 0, read)
            }
        } ?: return@runCatching null
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /**
     * Validates any local `file://` or `content://` video URI before upload so incomplete,
     * 0-byte, unplayable, unsupported, oversized, or zero-duration videos can never be uploaded.
     */
    suspend fun verifyVideoReadyForUpload(
        contentResolver: ContentResolver,
        videoUri: Uri,
        expectAudio: Boolean = false,
        maxFileSizeBytes: Long = VideoUploadPolicy.DEFAULT_MAX_RAW_FILE_BYTES
    ): Result<VerifiedVideoMetadata> = withContext(Dispatchers.IO) {
        val resolverMime = runCatching { contentResolver.getType(videoUri) }.getOrNull()
        if (!resolverMime.isNullOrBlank() && !VideoUploadPolicy.isSupportedMimeType(resolverMime)) {
            return@withContext Result.failure(
                IllegalStateException("Unsupported file type ($resolverMime). Please choose an MP4, MOV, or WebM video.")
            )
        }
        if (!VideoUploadPolicy.isSupportedExtension(videoUri.toString())) {
            return@withContext Result.failure(
                IllegalStateException("Unsupported file format. Please select a valid video file (MP4, MOV, MKV, WebM).")
            )
        }

        val sizeBytes = resolveFileSizeBytes(contentResolver, videoUri)
        if (sizeBytes > 0L) {
            VideoUploadPolicy.validateFileSize(sizeBytes, maxFileSizeBytes)?.let { err ->
                return@withContext Result.failure(IllegalStateException(err))
            }
        }

        var meta = if (sizeBytes > 0L) {
            inspectUri(
                contentResolver = contentResolver,
                videoUri = videoUri,
                sizeBytes = sizeBytes,
                recordedStatsDurationMs = 0L,
                containerMimeHint = resolverMime.orEmpty()
            )
        } else {
            null
        }

        if ((meta == null || !meta.hasVideoTrack || meta.width <= 0 || meta.height <= 0 || !meta.isPlayable) &&
            !videoUri.scheme.equals("file", ignoreCase = true)
        ) {
            var tempInspectFile: File? = null
            try {
                val tmp = File.createTempFile("blade_verify_", ".mp4")
                tempInspectFile = tmp
                val copiedBytes = contentResolver.openInputStream(videoUri)?.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                } ?: 0L
                if (copiedBytes > 0L && tmp.length() > 0L) {
                    VideoUploadPolicy.validateFileSize(tmp.length(), maxFileSizeBytes)?.let { err ->
                        return@withContext Result.failure(IllegalStateException(err))
                    }
                    meta = inspectFile(
                        file = tmp,
                        uri = videoUri,
                        recordedStatsDurationMs = 0L,
                        containerMimeHint = resolverMime.orEmpty()
                    )
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Stream fallback inspection failed for $videoUri", t)
            } finally {
                runCatching { tempInspectFile?.delete() }
            }
        }

        if (meta == null || meta.fileSizeBytes <= 0L) {
            return@withContext Result.failure(
                IllegalStateException("Video file is missing or empty. Please record or select a valid video.")
            )
        }
        VideoUploadPolicy.validateFileSize(meta.fileSizeBytes, maxFileSizeBytes)?.let { err ->
            return@withContext Result.failure(IllegalStateException(err))
        }
        if (!meta.hasVideoTrack || meta.width <= 0 || meta.height <= 0) {
            return@withContext Result.failure(
                IllegalStateException("Video file does not contain a valid video track.")
            )
        }
        if (meta.videoSampleCount == 1) {
            return@withContext Result.failure(
                IllegalStateException("Video contains only a single frame and is not a playable video.")
            )
        }
        if (meta.durationMs <= 0L) {
            return@withContext Result.failure(
                IllegalStateException("Video file has invalid or zero duration metadata.")
            )
        }
        if (!meta.hasValidTimestamps) {
            return@withContext Result.failure(
                IllegalStateException("Video file has invalid frame timestamps.")
            )
        }
        if (!meta.isPlayable) {
            return@withContext Result.failure(
                IllegalStateException("Video file could not be decoded for playback.")
            )
        }
        if (expectAudio && (!meta.hasAudioTrack || meta.audioSampleCount <= 0)) {
            return@withContext Result.failure(
                IllegalStateException("Recorded audio track is missing or empty.")
            )
        }

        Result.success(meta)
    }

    private fun inspectFile(
        file: File,
        uri: Uri,
        recordedStatsDurationMs: Long,
        containerMimeHint: String = ""
    ): VerifiedVideoMetadata {
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        var videoTrackIndex = -1
        var audioTrackIndex = -1
        var trackDurationMs = 0L
        var width = 0
        var height = 0
        var rotation = 0
        var retrieverDurMs = 0L
        var retrieverBitrateBps = 0
        var retrieverMime = containerMimeHint
        var videoCodecMime = ""
        var trackBitrateBps = 0
        var hasVideoMetadata = false
        var decodableFrame = false

        var videoSampleCount = 0
        var audioSampleCount = 0
        var firstVideoPtsUs = -1L
        var lastVideoPtsUs = -1L
        var nonMonotonicCount = 0

        try {
            runCatching {
                retriever.setDataSource(file.absolutePath)
                hasVideoMetadata = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                    ?.equals("yes", ignoreCase = true) == true
                retrieverDurMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
                rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                retrieverBitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toIntOrNull() ?: 0
                if (retrieverMime.isBlank()) {
                    retrieverMime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
                }
                val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
                if (frame != null) {
                    decodableFrame = true
                    frame.recycle()
                }
            }

            runCatching {
                extractor.setDataSource(file.absolutePath)
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/") && videoTrackIndex < 0) {
                        videoTrackIndex = i
                        videoCodecMime = mime
                        if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                            trackDurationMs = (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(0L)
                        }
                        if (width <= 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                            width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                        }
                        if (height <= 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                            height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                        }
                        if (rotation == 0 && fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                            rotation = fmt.getInteger(MediaFormat.KEY_ROTATION)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                            trackBitrateBps = fmt.getInteger(MediaFormat.KEY_BIT_RATE)
                        }
                    } else if (mime.startsWith("audio/") && audioTrackIndex < 0) {
                        audioTrackIndex = i
                    }
                }

                if (videoTrackIndex >= 0) {
                    extractor.selectTrack(videoTrackIndex)
                    var prevPts = Long.MIN_VALUE
                    while (true) {
                        val ptsUs = extractor.sampleTime
                        if (ptsUs < 0L) break
                        videoSampleCount++
                        if (firstVideoPtsUs < 0L || ptsUs < firstVideoPtsUs) {
                            firstVideoPtsUs = ptsUs
                        }
                        if (ptsUs > lastVideoPtsUs) {
                            lastVideoPtsUs = ptsUs
                        }
                        if (ptsUs < prevPts) {
                            nonMonotonicCount++
                        }
                        prevPts = ptsUs
                        if (!extractor.advance()) break
                    }
                    extractor.unselectTrack(videoTrackIndex)
                }

                if (audioTrackIndex >= 0) {
                    extractor.selectTrack(audioTrackIndex)
                    while (true) {
                        val ptsUs = extractor.sampleTime
                        if (ptsUs < 0L) break
                        audioSampleCount++
                        if (!extractor.advance()) break
                    }
                    extractor.unselectTrack(audioTrackIndex)
                }
            }
        } finally {
            runCatching { extractor.release() }
            runCatching { retriever.release() }
        }

        val sampleSpanMs = if (firstVideoPtsUs >= 0L && lastVideoPtsUs >= firstVideoPtsUs) {
            (lastVideoPtsUs - firstVideoPtsUs) / 1000L
        } else 0L

        val effectiveDurationMs = resolveEffectiveDurationMs(
            retrieverDurationMs = retrieverDurMs,
            trackDurationMs = trackDurationMs,
            sampleSpanMs = sampleSpanMs,
            recordedStatsDurationMs = recordedStatsDurationMs
        )
        val hasVideo = videoTrackIndex >= 0 || hasVideoMetadata
        val validTimestamps = videoSampleCount >= 2 && (sampleSpanMs > 0L || effectiveDurationMs > 0L)
        val playable = hasVideo && width > 0 && height > 0 && (decodableFrame || videoSampleCount >= 2)

        return VerifiedVideoMetadata(
            uri = uri,
            fileSizeBytes = file.length(),
            durationMs = effectiveDurationMs,
            width = width,
            height = height,
            rotationDegrees = rotation,
            hasVideoTrack = hasVideo,
            hasAudioTrack = audioTrackIndex >= 0,
            videoSampleCount = videoSampleCount,
            videoSpanMs = sampleSpanMs,
            audioSampleCount = audioSampleCount,
            hasValidTimestamps = validTimestamps,
            isPlayable = playable,
            mimeType = retrieverMime.ifBlank { "video/mp4" },
            videoCodecMime = videoCodecMime,
            videoBitrateBps = maxOf(trackBitrateBps, retrieverBitrateBps)
        )
    }

    private fun inspectUri(
        contentResolver: ContentResolver,
        videoUri: Uri,
        sizeBytes: Long,
        recordedStatsDurationMs: Long,
        containerMimeHint: String = ""
    ): VerifiedVideoMetadata {
        if (videoUri.scheme.equals("file", ignoreCase = true)) {
            val file = videoUri.path?.let { File(it) }
            if (file != null && file.exists()) {
                return inspectFile(file, videoUri, recordedStatsDurationMs, containerMimeHint)
            }
        }

        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        var pfdRetriever: ParcelFileDescriptor? = null
        var pfdExtractor: ParcelFileDescriptor? = null

        var videoTrackIndex = -1
        var audioTrackIndex = -1
        var trackDurationMs = 0L
        var width = 0
        var height = 0
        var rotation = 0
        var retrieverDurMs = 0L
        var retrieverBitrateBps = 0
        var retrieverMime = containerMimeHint
        var videoCodecMime = ""
        var trackBitrateBps = 0
        var hasVideoMetadata = false
        var decodableFrame = false
        var videoSampleCount = 0
        var audioSampleCount = 0
        var firstVideoPtsUs = -1L
        var lastVideoPtsUs = -1L

        try {
            runCatching {
                pfdRetriever = contentResolver.openFileDescriptor(videoUri, "r")
                val fd = pfdRetriever?.fileDescriptor
                if (fd != null) {
                    retriever.setDataSource(fd)
                    hasVideoMetadata = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                        ?.equals("yes", ignoreCase = true) == true
                    retrieverDurMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 0L
                    width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                        ?.toIntOrNull() ?: 0
                    height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        ?.toIntOrNull() ?: 0
                    rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                        ?.toIntOrNull() ?: 0
                    retrieverBitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                        ?.toIntOrNull() ?: 0
                    if (retrieverMime.isBlank()) {
                        retrieverMime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
                    }
                    val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.frameAtTime
                    if (frame != null) {
                        decodableFrame = true
                        frame.recycle()
                    }
                }
            }

            runCatching {
                pfdExtractor = contentResolver.openFileDescriptor(videoUri, "r")
                val fd = pfdExtractor?.fileDescriptor
                if (fd != null) {
                    extractor.setDataSource(fd)
                    for (i in 0 until extractor.trackCount) {
                        val fmt = extractor.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("video/") && videoTrackIndex < 0) {
                            videoTrackIndex = i
                            videoCodecMime = mime
                            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                                trackDurationMs = (fmt.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(0L)
                            }
                            if (width <= 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                                width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                            }
                            if (height <= 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                                height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                            }
                            if (rotation == 0 && fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                                rotation = fmt.getInteger(MediaFormat.KEY_ROTATION)
                            }
                            if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                                trackBitrateBps = fmt.getInteger(MediaFormat.KEY_BIT_RATE)
                            }
                        } else if (mime.startsWith("audio/") && audioTrackIndex < 0) {
                            audioTrackIndex = i
                        }
                    }

                    if (videoTrackIndex >= 0) {
                        extractor.selectTrack(videoTrackIndex)
                        while (true) {
                            val ptsUs = extractor.sampleTime
                            if (ptsUs < 0L) break
                            videoSampleCount++
                            if (firstVideoPtsUs < 0L || ptsUs < firstVideoPtsUs) firstVideoPtsUs = ptsUs
                            if (ptsUs > lastVideoPtsUs) lastVideoPtsUs = ptsUs
                            if (!extractor.advance()) break
                        }
                        extractor.unselectTrack(videoTrackIndex)
                    }

                    if (audioTrackIndex >= 0) {
                        extractor.selectTrack(audioTrackIndex)
                        if (extractor.sampleTime >= 0L) {
                            audioSampleCount = 1
                        }
                        extractor.unselectTrack(audioTrackIndex)
                    }
                }
            }
        } finally {
            runCatching { extractor.release() }
            runCatching { retriever.release() }
            runCatching { pfdExtractor?.close() }
            runCatching { pfdRetriever?.close() }
        }

        val sampleSpanMs = if (firstVideoPtsUs >= 0L && lastVideoPtsUs >= firstVideoPtsUs) {
            (lastVideoPtsUs - firstVideoPtsUs) / 1000L
        } else 0L

        val effectiveDurationMs = resolveEffectiveDurationMs(
            retrieverDurationMs = retrieverDurMs,
            trackDurationMs = trackDurationMs,
            sampleSpanMs = sampleSpanMs,
            recordedStatsDurationMs = recordedStatsDurationMs
        )
        val hasVideo = videoTrackIndex >= 0 || hasVideoMetadata
        val hasMultiFrameSamples = videoTrackIndex < 0 || videoSampleCount >= 2
        val validTimestamps = hasMultiFrameSamples && (effectiveDurationMs > 0L || (videoSampleCount >= 2 && sampleSpanMs > 0L))
        val playable = hasVideo && width > 0 && height > 0 && hasMultiFrameSamples && (decodableFrame || videoSampleCount >= 2)

        return VerifiedVideoMetadata(
            uri = videoUri,
            fileSizeBytes = sizeBytes,
            durationMs = effectiveDurationMs,
            width = width,
            height = height,
            rotationDegrees = rotation,
            hasVideoTrack = hasVideo,
            hasAudioTrack = audioTrackIndex >= 0,
            videoSampleCount = videoSampleCount,
            videoSpanMs = sampleSpanMs,
            audioSampleCount = audioSampleCount,
            hasValidTimestamps = validTimestamps,
            isPlayable = playable,
            mimeType = retrieverMime.ifBlank { "video/mp4" },
            videoCodecMime = videoCodecMime,
            videoBitrateBps = maxOf(trackBitrateBps, retrieverBitrateBps)
        )
    }

    private fun remuxToCleanMp4(
        sourceFile: File,
        destFile: File,
        rotationDegrees: Int,
        includeAudio: Boolean
    ): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            if (destFile.exists()) destFile.delete()
            extractor.setDataSource(sourceFile.absolutePath)
            var srcVideoIdx = -1
            var srcAudioIdx = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && srcVideoIdx < 0) srcVideoIdx = i
                else if (includeAudio && mime.startsWith("audio/") && srcAudioIdx < 0) srcAudioIdx = i
            }
            if (srcVideoIdx < 0) return false

            muxer = MediaMuxer(destFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
                if (rotationDegrees != 0) {
                    setOrientationHint(((rotationDegrees % 360) + 360) % 360)
                }
            }
            val dstVideoIdx = muxer.addTrack(extractor.getTrackFormat(srcVideoIdx))
            val dstAudioIdx = if (srcAudioIdx >= 0) muxer.addTrack(extractor.getTrackFormat(srcAudioIdx)) else -1
            muxer.start()

            // Determine common minimum PTS so output starts cleanly at 0us
            var basePtsUs = Long.MAX_VALUE
            extractor.selectTrack(srcVideoIdx)
            val firstVidPts = extractor.sampleTime
            if (firstVidPts >= 0L) basePtsUs = minOf(basePtsUs, firstVidPts)
            extractor.unselectTrack(srcVideoIdx)
            if (srcAudioIdx >= 0) {
                extractor.selectTrack(srcAudioIdx)
                val firstAudPts = extractor.sampleTime
                if (firstAudPts >= 0L) basePtsUs = minOf(basePtsUs, firstAudPts)
                extractor.unselectTrack(srcAudioIdx)
            }
            if (basePtsUs == Long.MAX_VALUE) basePtsUs = 0L

            val bufSize = 1024 * 1024
            val buffer = ByteBuffer.allocate(bufSize)
            val info = MediaCodec.BufferInfo()

            // Copy video track with strictly monotonic PTS
            extractor.selectTrack(srcVideoIdx)
            var lastVidPts = -1L
            while (true) {
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                val rawPts = (extractor.sampleTime - basePtsUs).coerceAtLeast(0L)
                val safePts = if (rawPts > lastVidPts) rawPts else lastVidPts + 16_667L
                lastVidPts = safePts
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = safePts
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(dstVideoIdx, buffer, info)
                buffer.clear()
                if (!extractor.advance()) break
            }
            extractor.unselectTrack(srcVideoIdx)

            // Copy audio track if present
            if (srcAudioIdx >= 0 && dstAudioIdx >= 0) {
                extractor.selectTrack(srcAudioIdx)
                var lastAudPts = -1L
                while (true) {
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    val rawPts = (extractor.sampleTime - basePtsUs).coerceAtLeast(0L)
                    val safePts = if (rawPts > lastAudPts) rawPts else lastAudPts + 1_000L
                    lastAudPts = safePts
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = safePts
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(dstAudioIdx, buffer, info)
                    buffer.clear()
                    if (!extractor.advance()) break
                }
                extractor.unselectTrack(srcAudioIdx)
            }

            muxer.stop()
            muxer.release()
            muxer = null
            true
        } catch (t: Throwable) {
            Log.e(TAG, "MP4 remux repair failed", t)
            runCatching { muxer?.release() }
            runCatching { destFile.delete() }
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun resolveFileSizeBytes(contentResolver: ContentResolver, uri: Uri): Long {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val file = uri.path?.let { File(it) }
            if (file != null && file.exists()) return file.length()
        }
        val afdLen = runCatching {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        if (afdLen > 0L) return afdLen
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) cursor.getLong(idx) else -1L
            } ?: -1L
        }.getOrDefault(-1L)
    }
}
