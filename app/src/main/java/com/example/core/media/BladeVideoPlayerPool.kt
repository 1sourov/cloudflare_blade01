package com.example.core.media

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import android.media.MediaCodec
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.Mp4Extractor
import java.util.Collections
import java.util.IdentityHashMap

data class BladeLoadControlConfig(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int
)

@OptIn(UnstableApi::class)
class BladeVideoPlayerPool(
    context: Context,
    private val mediaCache: SimpleCache?,
    private val maxPoolSize: Int = DEFAULT_MAX_POOL_SIZE,
    private val authHeadersProvider: ((String) -> Map<String, String>)? = null
) {
    private val appContext = context.applicationContext
    private val idlePlayers = ArrayDeque<ExoPlayer>()
    private val activePlayers: MutableSet<ExoPlayer> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))

    private val playbackTransferListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            if (isNetwork) {
                BladeMediaDiagnostics.recordVideoHttpRequest(isPreload = false)
            }
        }

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

        override fun onBytesTransferred(
            source: DataSource,
            dataSpec: DataSpec,
            isNetwork: Boolean,
            bytesTransferred: Int
        ) {
            if (isNetwork && bytesTransferred > 0) {
                BladeMediaDiagnostics.recordVideoTransfer(bytesTransferred.toLong(), isPreload = false)
            }
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    }

    private val httpFactory by lazy {
        DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setTransferListener(playbackTransferListener)
    }

    private val authAwareHttpFactory: DataSource.Factory by lazy {
        DataSource.Factory {
            val base = httpFactory.createDataSource()
            object : DataSource by base {
                override fun open(dataSpec: DataSpec): Long {
                    val url = dataSpec.uri.toString()
                    val extraHeaders = authHeadersProvider?.invoke(url).orEmpty()
                    val spec = if (extraHeaders.isNotEmpty()) {
                        val merged = HashMap(dataSpec.httpRequestHeaders).apply { putAll(extraHeaders) }
                        dataSpec.buildUpon().setHttpRequestHeaders(merged).build()
                    } else {
                        dataSpec
                    }
                    return base.open(spec)
                }
            }
        }
    }

    private val upstreamFactory by lazy {
        DefaultDataSource.Factory(appContext, authAwareHttpFactory)
    }

    private val extractorsFactory by lazy {
        DefaultExtractorsFactory()
            .setMp4ExtractorFlags(Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
    }

    private val localMediaSourceFactory by lazy {
        DefaultMediaSourceFactory(upstreamFactory, extractorsFactory)
    }

    private val httpCachedMediaSourceFactory by lazy {
        val cache = mediaCache
        if (cache != null) {
            val cacheFactory = CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            DefaultMediaSourceFactory(cacheFactory, extractorsFactory)
        } else {
            localMediaSourceFactory
        }
    }

    private val audioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
    }

    fun warmUp(count: Int = 1) {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        val target = count.coerceIn(0, maxPoolSize)
        while (idlePlayers.size < target) {
            idlePlayers.addLast(createPlayer())
        }
        reportPoolCounts()
    }

    fun acquire(): ExoPlayer {
        val player = if (idlePlayers.isNotEmpty()) {
            idlePlayers.removeLast()
        } else {
            createPlayer()
        }
        activePlayers.add(player)
        reportPoolCounts()
        return player.apply {
            repeatMode = Player.REPEAT_MODE_ONE
            videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            playWhenReady = false
            volume = 0f
            setPlaybackSpeed(1f)
        }
    }

    fun prepareMedia(
        player: ExoPlayer,
        videoUri: String,
        trimStartMs: Long = 0L,
        trimEndMs: Long = 0L,
        durationMs: Long = 0L,
        autoPrepare: Boolean = true
    ) {
        val hasCustomTrim = trimStartMs > 0L ||
            (trimEndMs > trimStartMs && durationMs > 0L && trimEndMs < durationMs - 250L)
        val itemBuilder = MediaItem.Builder().setUri(Uri.parse(videoUri))
        if (hasCustomTrim && trimEndMs > trimStartMs) {
            itemBuilder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(trimStartMs)
                    .setEndPositionMs(trimEndMs)
                    .build()
            )
        }
        val mediaItem = itemBuilder.build()
        val factory = if (shouldUseMediaCache(videoUri)) {
            httpCachedMediaSourceFactory
        } else {
            localMediaSourceFactory
        }
        player.setMediaSource(factory.createMediaSource(mediaItem))
        if (autoPrepare) {
            player.prepare()
        }
    }

    fun recycle(player: ExoPlayer) {
        activePlayers.remove(player)
        runCatching {
            player.playWhenReady = false
            player.volume = 0f
            player.setPlaybackSpeed(1f)
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .build()
            player.stop()
            player.clearMediaItems()
            player.clearVideoSurface()
        }
        if (idlePlayers.size < maxPoolSize) {
            idlePlayers.addLast(player)
        } else {
            runCatching { player.release() }
        }
        reportPoolCounts()
    }

    fun trimIdlePlayers(maxIdle: Int = 1) {
        val target = maxIdle.coerceAtLeast(0)
        while (idlePlayers.size > target) {
            runCatching { idlePlayers.removeFirst().release() }
        }
        reportPoolCounts()
    }

    fun idlePlayerCount(): Int = idlePlayers.size

    fun activePlayerCount(): Int = activePlayers.size

    fun maxConfiguredPoolSize(): Int = maxPoolSize

    fun releaseAll() {
        while (idlePlayers.isNotEmpty()) {
            runCatching { idlePlayers.removeFirst().release() }
        }
        reportPoolCounts()
    }

    private fun reportPoolCounts() {
        BladeMediaDiagnostics.updatePlayerPoolCounts(
            activeCount = activePlayers.size,
            idleCount = idlePlayers.size
        )
    }

    private fun createPlayer(): ExoPlayer {
        val cfg = fastLoadControlConfig()
        val renderersFactory = DefaultRenderersFactory(appContext)
            .setEnableDecoderFallback(true)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                cfg.minBufferMs,
                cfg.maxBufferMs,
                cfg.bufferForPlaybackMs,
                cfg.bufferForPlaybackAfterRebufferMs
            )
            .setBackBuffer(5_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        return ExoPlayer.Builder(appContext, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, false)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                playWhenReady = false
                volume = 0f
            }
    }

    companion object {
        const val DEFAULT_MAX_POOL_SIZE = 3

        private val aspectRatioCache: MutableMap<String, Float> = Collections.synchronizedMap(
            object : LinkedHashMap<String, Float>(64, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?): Boolean {
                    return size > 400
                }
            }
        )

        fun cacheAspectRatio(videoUri: String, ratio: Float) {
            if (videoUri.isBlank() || !ratio.isFinite() || ratio <= 0f) return
            aspectRatioCache[videoUri] = ratio
        }

        fun getCachedAspectRatio(videoUri: String): Float? {
            if (videoUri.isBlank()) return null
            return aspectRatioCache[videoUri]
        }

        fun fastLoadControlConfig(): BladeLoadControlConfig = BladeLoadControlConfig(
            minBufferMs = 2_500,
            maxBufferMs = 15_000,
            bufferForPlaybackMs = 200,
            bufferForPlaybackAfterRebufferMs = 450
        )

        fun shouldUseMediaCache(videoUri: String): Boolean =
            videoUri.trim().startsWith("http", ignoreCase = true)

        fun isCodecResourceReclaimedError(error: PlaybackException): Boolean =
            isCodecResourceReclaimedThrowable(error.errorCode, error)

        fun isCodecResourceReclaimedThrowable(errorCode: Int?, throwable: Throwable?): Boolean {
            if (errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
            ) {
                return true
            }
            var cur: Throwable? = throwable
            while (cur != null) {
                if (cur is MediaCodec.CodecException ||
                    cur is MediaCodecRenderer.DecoderInitializationException
                ) {
                    return true
                }
                val msg = cur.message.orEmpty()
                if (msg.contains("resource manager", ignoreCase = true) ||
                    msg.contains("reclaimed", ignoreCase = true) ||
                    msg.contains("MediaCodec", ignoreCase = true)
                ) {
                    return true
                }
                cur = cur.cause
            }
            return false
        }
    }
}
