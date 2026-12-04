package com.example.core.media

import android.util.Log
import com.example.BuildConfig
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class BladeMediaDiagnosticsSnapshot(
    val videoBytesDownloaded: Long = 0L,
    val videoHttpRequests: Long = 0L,
    val preloadBytesDownloaded: Long = 0L,
    val preloadRequests: Long = 0L,
    val cdnCacheHitCount: Long = 0L,
    val cdnCacheMissCount: Long = 0L,
    val cdnCacheDynamicCount: Long = 0L,
    val cdnCacheExpiredCount: Long = 0L,
    val cdnCacheRevalidatedCount: Long = 0L,
    val lastCacheControl: String = "",
    val lastCfCacheStatus: String = "",
    val lastAgeHeader: String = "",
    val lastEtagHeader: String = "",
    val metadataRestRequests: Long = 0L,
    val repeatedRestRequests: Long = 0L,
    val topRepeatedRestEndpoints: Map<String, Long> = emptyMap(),
    val activePlayers: Int = 0,
    val idlePooledPlayers: Int = 0,
    val compressionRuns: Long = 0L,
    val compressionPassThroughSkips: Long = 0L,
    val compressionRawBytes: Long = 0L,
    val compressionOutputBytes: Long = 0L,
    val uploadAttempts: Long = 0L,
    val uploadSuccesses: Long = 0L,
    val uploadFailures: Long = 0L,
    val uploadRetries: Long = 0L,
    val uploadDedupSkips: Long = 0L,
    val tusUploadsStarted: Long = 0L,
    val tusChunksUploaded: Long = 0L
) {
    val compressionSavedBytes: Long
        get() = (compressionRawBytes - compressionOutputBytes).coerceAtLeast(0L)
}

/**
 * Lightweight thread-safe telemetry tracker for development diagnostics.
 * Tracks client-side video transfer bytes, CDN response headers, REST request repetition,
 * ExoPlayer pool occupancy, video compression savings, and upload/TUS reliability.
 */
object BladeMediaDiagnostics {
    private const val TAG = "BladeMediaDiag"

    private val videoBytesDownloaded = AtomicLong(0L)
    private val videoHttpRequests = AtomicLong(0L)
    private val preloadBytesDownloaded = AtomicLong(0L)
    private val preloadRequests = AtomicLong(0L)

    private val cdnCacheHitCount = AtomicLong(0L)
    private val cdnCacheMissCount = AtomicLong(0L)
    private val cdnCacheDynamicCount = AtomicLong(0L)
    private val cdnCacheExpiredCount = AtomicLong(0L)
    private val cdnCacheRevalidatedCount = AtomicLong(0L)

    @Volatile private var lastCacheControl: String = ""
    @Volatile private var lastCfCacheStatus: String = ""
    @Volatile private var lastAgeHeader: String = ""
    @Volatile private var lastEtagHeader: String = ""

    private val metadataRestRequests = AtomicLong(0L)
    private val restEndpointCounts = ConcurrentHashMap<String, AtomicLong>()

    private val activePlayers = AtomicInteger(0)
    private val idlePooledPlayers = AtomicInteger(0)

    private val compressionRuns = AtomicLong(0L)
    private val compressionPassThroughSkips = AtomicLong(0L)
    private val compressionRawBytes = AtomicLong(0L)
    private val compressionOutputBytes = AtomicLong(0L)

    private val uploadAttempts = AtomicLong(0L)
    private val uploadSuccesses = AtomicLong(0L)
    private val uploadFailures = AtomicLong(0L)
    private val uploadRetries = AtomicLong(0L)
    private val uploadDedupSkips = AtomicLong(0L)
    private val tusUploadsStarted = AtomicLong(0L)
    private val tusChunksUploaded = AtomicLong(0L)

    fun recordVideoTransfer(bytes: Long, isPreload: Boolean) {
        if (bytes > 0L) {
            videoBytesDownloaded.addAndGet(bytes)
            if (isPreload) {
                preloadBytesDownloaded.addAndGet(bytes)
            }
        }
    }

    fun recordVideoHttpRequest(isPreload: Boolean) {
        videoHttpRequests.incrementAndGet()
        if (isPreload) {
            preloadRequests.incrementAndGet()
        }
    }

    fun recordHttpCacheHeaders(
        urlPath: String,
        cfCacheStatus: String?,
        cacheControl: String?,
        age: String?,
        etag: String?,
        contentLengthBytes: Long = -1L
    ) {
        val statusNorm = cfCacheStatus?.trim()?.uppercase(Locale.US).orEmpty()
        when (statusNorm) {
            "HIT" -> cdnCacheHitCount.incrementAndGet()
            "MISS" -> cdnCacheMissCount.incrementAndGet()
            "DYNAMIC" -> cdnCacheDynamicCount.incrementAndGet()
            "EXPIRED" -> cdnCacheExpiredCount.incrementAndGet()
            "REVALIDATED" -> cdnCacheRevalidatedCount.incrementAndGet()
        }
        if (statusNorm.isNotEmpty()) lastCfCacheStatus = statusNorm
        if (!cacheControl.isNullOrBlank()) lastCacheControl = cacheControl.trim()
        if (!age.isNullOrBlank()) lastAgeHeader = age.trim()
        if (!etag.isNullOrBlank()) lastEtagHeader = etag.trim()

        val isStorageGet = urlPath.contains("/storage/v1/object/", ignoreCase = true)
        if (isStorageGet) {
            if (contentLengthBytes > 0L) {
                videoBytesDownloaded.addAndGet(contentLengthBytes)
            }
            if (BuildConfig.DEBUG) {
                Log.d(
                    TAG,
                    "CDN storage response path=$urlPath cf-cache-status=${statusNorm.ifBlank { "none" }} " +
                        "cache-control=${cacheControl ?: "none"} age=${age ?: "-"} etag=${etag ?: "-"}"
                )
            }
        }
    }

    fun recordMetadataRestRequest(method: String, pathAndQuery: String) {
        if (!pathAndQuery.contains("/rest/v1/", ignoreCase = true)) return
        metadataRestRequests.incrementAndGet()
        val key = "${method.uppercase(Locale.US)} ${pathAndQuery.take(180)}"
        val count = restEndpointCounts.computeIfAbsent(key) { AtomicLong(0L) }.incrementAndGet()
        if (BuildConfig.DEBUG && count > 2L) {
            Log.d(TAG, "Repeated REST metadata query (x$count): $key")
        }
    }

    fun updatePlayerPoolCounts(activeCount: Int, idleCount: Int) {
        activePlayers.set(activeCount.coerceAtLeast(0))
        idlePooledPlayers.set(idleCount.coerceAtLeast(0))
    }

    fun recordCompressionResult(rawBytes: Long, outputBytes: Long, transcoded: Boolean) {
        if (transcoded) {
            compressionRuns.incrementAndGet()
        } else {
            compressionPassThroughSkips.incrementAndGet()
        }
        if (rawBytes > 0L) compressionRawBytes.addAndGet(rawBytes)
        if (outputBytes > 0L) compressionOutputBytes.addAndGet(outputBytes)
        if (BuildConfig.DEBUG) {
            Log.d(
                TAG,
                "Video compression transcoded=$transcoded raw=${rawBytes / 1024}KB out=${outputBytes / 1024}KB"
            )
        }
    }

    fun recordUploadAttempt(isRetry: Boolean, isTus: Boolean) {
        uploadAttempts.incrementAndGet()
        if (isRetry) uploadRetries.incrementAndGet()
        if (isTus) tusUploadsStarted.incrementAndGet()
    }

    fun recordTusChunkUploaded() {
        tusChunksUploaded.incrementAndGet()
    }

    fun recordUploadSuccess() {
        uploadSuccesses.incrementAndGet()
    }

    fun recordUploadFailure() {
        uploadFailures.incrementAndGet()
    }

    fun recordUploadDedupSkip() {
        uploadDedupSkips.incrementAndGet()
    }

    fun snapshot(): BladeMediaDiagnosticsSnapshot {
        val repeated = restEndpointCounts.values.sumOf { count ->
            (count.get() - 1L).coerceAtLeast(0L)
        }
        val topRepeated = restEndpointCounts.entries
            .mapNotNull { (k, v) ->
                val c = v.get()
                if (c > 1L) k to c else null
            }
            .sortedByDescending { it.second }
            .take(5)
            .toMap()
        return BladeMediaDiagnosticsSnapshot(
            videoBytesDownloaded = videoBytesDownloaded.get(),
            videoHttpRequests = videoHttpRequests.get(),
            preloadBytesDownloaded = preloadBytesDownloaded.get(),
            preloadRequests = preloadRequests.get(),
            cdnCacheHitCount = cdnCacheHitCount.get(),
            cdnCacheMissCount = cdnCacheMissCount.get(),
            cdnCacheDynamicCount = cdnCacheDynamicCount.get(),
            cdnCacheExpiredCount = cdnCacheExpiredCount.get(),
            cdnCacheRevalidatedCount = cdnCacheRevalidatedCount.get(),
            lastCacheControl = lastCacheControl,
            lastCfCacheStatus = lastCfCacheStatus,
            lastAgeHeader = lastAgeHeader,
            lastEtagHeader = lastEtagHeader,
            metadataRestRequests = metadataRestRequests.get(),
            repeatedRestRequests = repeated,
            topRepeatedRestEndpoints = topRepeated,
            activePlayers = activePlayers.get(),
            idlePooledPlayers = idlePooledPlayers.get(),
            compressionRuns = compressionRuns.get(),
            compressionPassThroughSkips = compressionPassThroughSkips.get(),
            compressionRawBytes = compressionRawBytes.get(),
            compressionOutputBytes = compressionOutputBytes.get(),
            uploadAttempts = uploadAttempts.get(),
            uploadSuccesses = uploadSuccesses.get(),
            uploadFailures = uploadFailures.get(),
            uploadRetries = uploadRetries.get(),
            uploadDedupSkips = uploadDedupSkips.get(),
            tusUploadsStarted = tusUploadsStarted.get(),
            tusChunksUploaded = tusChunksUploaded.get()
        )
    }

    fun formatDebugReport(): String {
        val s = snapshot()
        val dlMb = s.videoBytesDownloaded / (1024.0 * 1024.0)
        val preloadMb = s.preloadBytesDownloaded / (1024.0 * 1024.0)
        val savedMb = s.compressionSavedBytes / (1024.0 * 1024.0)
        return buildString {
            appendLine("Players: active=${s.activePlayers}, idle=${s.idlePooledPlayers}")
            appendLine(String.format(Locale.US, "Media Traffic: %.2f MB (%d reqs), Preload: %.2f MB (%d reqs)", dlMb, s.videoHttpRequests, preloadMb, s.preloadRequests))
            appendLine("CDN Headers: HIT=${s.cdnCacheHitCount}, MISS=${s.cdnCacheMissCount}, EXP=${s.cdnCacheExpiredCount}, DYN=${s.cdnCacheDynamicCount}")
            if (s.lastCacheControl.isNotBlank() || s.lastCfCacheStatus.isNotBlank()) {
                appendLine("Last CDN: status=${s.lastCfCacheStatus.ifBlank { "-" }}, cc=${s.lastCacheControl.ifBlank { "-" }}, age=${s.lastAgeHeader.ifBlank { "-" }}")
            }
            appendLine("REST Queries: total=${s.metadataRestRequests}, repeated=${s.repeatedRestRequests}")
            appendLine(String.format(Locale.US, "Compression: runs=%d, skipped=%d, saved=%.2f MB", s.compressionRuns, s.compressionPassThroughSkips, savedMb))
            appendLine("Uploads: attempts=${s.uploadAttempts}, ok=${s.uploadSuccesses}, fail=${s.uploadFailures}, retries=${s.uploadRetries}, dedup=${s.uploadDedupSkips}, tus=${s.tusUploadsStarted} (${s.tusChunksUploaded} chunks)")
            append("Note: Client metrics cover this device session only; check Supabase Dashboard -> Usage/Reports for org-wide Cached Egress & Storage totals.")
        }
    }

    fun reset() {
        videoBytesDownloaded.set(0L)
        videoHttpRequests.set(0L)
        preloadBytesDownloaded.set(0L)
        preloadRequests.set(0L)
        cdnCacheHitCount.set(0L)
        cdnCacheMissCount.set(0L)
        cdnCacheDynamicCount.set(0L)
        cdnCacheExpiredCount.set(0L)
        cdnCacheRevalidatedCount.set(0L)
        lastCacheControl = ""
        lastCfCacheStatus = ""
        lastAgeHeader = ""
        lastEtagHeader = ""
        metadataRestRequests.set(0L)
        restEndpointCounts.clear()
        activePlayers.set(0)
        idlePooledPlayers.set(0)
        compressionRuns.set(0L)
        compressionPassThroughSkips.set(0L)
        compressionRawBytes.set(0L)
        compressionOutputBytes.set(0L)
        uploadAttempts.set(0L)
        uploadSuccesses.set(0L)
        uploadFailures.set(0L)
        uploadRetries.set(0L)
        uploadDedupSkips.set(0L)
        tusUploadsStarted.set(0L)
        tusChunksUploaded.set(0L)
    }
}
