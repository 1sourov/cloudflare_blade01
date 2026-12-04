package com.example

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.example.core.media.BladeMediaDiagnostics
import com.example.core.media.BladeVideoPlayerPool
import com.example.core.network.NetworkConnectivityObserver
import com.example.data.local.AppPreferences
import com.example.data.model.VideoItem
import com.example.data.remote.SupabaseClient
import com.example.data.repository.BladeRepository
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class VideoPreloadConfig(
    val enabled: Boolean = true,
    val nextVideosCount: Int = 3,
    val maxPrefetchBytes: Long = 1_536L * 1024L
)

class BladeApp : Application() {

    lateinit var preferences: AppPreferences
        private set

    lateinit var connectivityObserver: NetworkConnectivityObserver
        private set

    lateinit var repository: BladeRepository
        private set

    @Volatile
    private var supabaseClient: SupabaseClient? = null

    @Volatile
    var videoPreloadConfig: VideoPreloadConfig = VideoPreloadConfig()

    private val prefetchExecutor = Executors.newFixedThreadPool(2)
    private val prefetchedBytesByUrl = ConcurrentHashMap<String, Long>()
    private val prefetchedThumbnailUrls = ConcurrentHashMap.newKeySet<String>()

    @OptIn(UnstableApi::class)
    val mediaCache: SimpleCache? by lazy {
        runCatching {
            val cacheDir = File(cacheDir, "blade_media_cache")
            val evictor = LeastRecentlyUsedCacheEvictor(250L * 1024L * 1024L)
            SimpleCache(cacheDir, evictor, StandaloneDatabaseProvider(this))
        }.getOrNull()
    }

    @OptIn(UnstableApi::class)
    val videoPlayerPool: BladeVideoPlayerPool by lazy {
        BladeVideoPlayerPool(
            context = applicationContext,
            mediaCache = mediaCache,
            maxPoolSize = 2,
            authHeadersProvider = ::getMediaAuthHeadersIfNeeded
        )
    }

    fun getMediaAuthHeadersIfNeeded(url: String): Map<String, String> =
        supabaseClient?.getAuthenticatedPlaybackHeadersIfNeeded(url).orEmpty()

    @Volatile
    var prewarmedCameraProvider: ProcessCameraProvider? = null
        private set

    @Volatile
    private var cameraProviderFuture: ListenableFuture<ProcessCameraProvider>? = null

    fun getOrWarmCameraProviderFuture(): ListenableFuture<ProcessCameraProvider> {
        cameraProviderFuture?.let { return it }
        val future = ProcessCameraProvider.getInstance(applicationContext)
        cameraProviderFuture = future
        future.addListener(
            { runCatching { prewarmedCameraProvider = future.get() } },
            ContextCompat.getMainExecutor(applicationContext)
        )
        return future
    }

    fun prefetchVideoAndThumbnailWindow(
        videos: List<VideoItem>,
        currentIndex: Int,
        config: VideoPreloadConfig = videoPreloadConfig
    ) {
        if (!config.enabled || videos.isEmpty() || !connectivityObserver.isOnline.value) return
        prefetchVideoFeedWindow(
            urls = videos.map { it.videoUrl },
            currentIndex = currentIndex,
            config = config
        )
        val maxAhead = config.nextVideosCount.coerceIn(0, 3)
        val imageLoader = applicationContext.imageLoader
        (1..maxAhead).forEach { offset ->
            val video = videos.getOrNull(currentIndex + offset) ?: return@forEach
            val thumb = video.thumbnailUrl.trim()
            if (!thumb.startsWith("http", ignoreCase = true)) return@forEach
            if (thumb.contains("/storage/v1/object/authenticated/", ignoreCase = true)) return@forEach
            if (!prefetchedThumbnailUrls.add(thumb)) return@forEach
            if (prefetchedThumbnailUrls.size > 400) prefetchedThumbnailUrls.clear()
            val req = ImageRequest.Builder(applicationContext)
                .data(thumb)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
            imageLoader.enqueue(req)
        }
    }

    fun prefetchVideoFeedWindow(
        urls: List<String>,
        currentIndex: Int,
        config: VideoPreloadConfig = videoPreloadConfig
    ) {
        if (!config.enabled || urls.isEmpty() || !connectivityObserver.isOnline.value) return
        val targets = selectNextPrefetchTargets(urls, currentIndex, config)
        targets.forEachIndexed { idx, targetUrl ->
            val tieredBytes = when (idx) {
                0 -> config.maxPrefetchBytes
                1 -> (config.maxPrefetchBytes * 2L / 3L).coerceAtLeast(512L * 1024L)
                else -> (config.maxPrefetchBytes / 3L).coerceAtLeast(384L * 1024L)
            }
            prefetchVideoHead(targetUrl, tieredBytes)
        }
    }

    fun prefetchVideoHead(url: String) {
        prefetchVideoHead(url = url, bytesToPrefetch = videoPreloadConfig.maxPrefetchBytes)
    }

    @OptIn(UnstableApi::class)
    fun prefetchVideoHead(url: String, bytesToPrefetch: Long) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http", ignoreCase = true)) return
        if (cleanUrl.contains("/storage/v1/object/authenticated/", ignoreCase = true)) return
        if (isImageMediaUrl(cleanUrl)) return
        if (!connectivityObserver.isOnline.value) return
        val cache = mediaCache ?: return
        val targetBytes = bytesToPrefetch.coerceIn(256L * 1024L, 2_048L * 1024L)
        val previous = prefetchedBytesByUrl[cleanUrl] ?: 0L
        if (previous >= targetBytes) return
        prefetchedBytesByUrl[cleanUrl] = targetBytes
        prefetchExecutor.execute {
            runCatching {
                val transferListener = object : TransferListener {
                    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                        if (isNetwork) {
                            BladeMediaDiagnostics.recordVideoHttpRequest(isPreload = true)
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
                            BladeMediaDiagnostics.recordVideoTransfer(bytesTransferred.toLong(), isPreload = true)
                        }
                    }

                    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                }
                val upstreamFactory = DefaultHttpDataSource.Factory()
                    .setConnectTimeoutMs(8_000)
                    .setReadTimeoutMs(8_000)
                    .setAllowCrossProtocolRedirects(true)
                    .setTransferListener(transferListener)
                val cacheDataSource = CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(upstreamFactory)
                    .createDataSource()
                val dataSpec = DataSpec.Builder()
                    .setUri(Uri.parse(cleanUrl))
                    .setPosition(0L)
                    .setLength(targetBytes)
                    .build()
                CacheWriter(cacheDataSource, dataSpec, null, null).cache()
            }.onFailure {
                prefetchedBytesByUrl.remove(cleanUrl, targetBytes)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferences = AppPreferences(applicationContext)
        connectivityObserver = NetworkConnectivityObserver(applicationContext)
        val client = SupabaseClient(preferences)
        supabaseClient = client
        repository = BladeRepository(
            preferences = preferences,
            client = client,
            isOnlineFlow = connectivityObserver.isOnline,
            onPrefetchVideo = ::prefetchVideoHead
        )
        prefetchExecutor.execute { mediaCache }
    }

    @OptIn(UnstableApi::class)
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            videoPlayerPool.releaseAll()
        }
    }

    companion object {
        private fun isImageMediaUrl(url: String): Boolean {
            val clean = url.trim().lowercase().substringBefore('?')
            return clean.endsWith(".jpg") || clean.endsWith(".jpeg") || clean.endsWith(".png") || clean.endsWith(".webp")
        }

        fun selectNextPrefetchTargets(
            urls: List<String>,
            currentIndex: Int,
            config: VideoPreloadConfig = VideoPreloadConfig()
        ): List<String> {
            if (!config.enabled || config.nextVideosCount <= 0 || urls.isEmpty()) return emptyList()
            val maxAhead = config.nextVideosCount.coerceIn(0, 3)
            return (1..maxAhead).mapNotNull { offset ->
                urls.getOrNull(currentIndex + offset)
                    ?.trim()
                    ?.takeIf {
                        it.startsWith("http", ignoreCase = true) &&
                            !it.contains("/storage/v1/object/authenticated/", ignoreCase = true) &&
                            !isImageMediaUrl(it)
                    }
            }
        }
    }
}
