package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.core.camera.VideoCompressionConfig
import com.example.core.camera.VideoExportEngine
import com.example.core.camera.VideoUploadPolicy
import com.example.core.camera.VerifiedVideoMetadata
import com.example.core.media.BladeMediaDiagnostics
import com.example.core.media.BladeVideoPlayerPool
import com.example.data.local.AppPreferences
import com.example.data.model.CreateMessageWithR2Request
import com.example.data.model.CreateVideoRequest
import com.example.data.model.VideoItem
import com.example.data.remote.R2MediaFolder
import com.example.data.remote.R2UploadResponseParser
import com.example.data.remote.StorageCachePolicy
import com.example.data.remote.SupabaseClient
import com.example.data.remote.SupabaseConfig
import com.example.data.remote.SupabaseSelectColumns
import com.example.data.remote.shouldAttachDefaultJsonContentType
import com.example.data.repository.BladeRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaOptimizationAndReliabilityTest {

    private fun sampleMeta(
        width: Int = 720,
        height: Int = 1280,
        rotation: Int = 0,
        sizeBytes: Long = 4_000_000L,
        durationMs: Long = 15_000L,
        mimeType: String = "video/mp4",
        codecMime: String = "video/avc",
        bitrateBps: Int = 2_000_000
    ) = VerifiedVideoMetadata(
        uri = Uri.parse("file:///tmp/sample.mp4"),
        fileSizeBytes = sizeBytes,
        durationMs = durationMs,
        width = width,
        height = height,
        rotationDegrees = rotation,
        hasVideoTrack = true,
        hasAudioTrack = true,
        videoSampleCount = 450,
        videoSpanMs = durationMs,
        audioSampleCount = 600,
        hasValidTimestamps = true,
        isPlayable = true,
        mimeType = mimeType,
        videoCodecMime = codecMime,
        videoBitrateBps = bitrateBps
    )

    @Test
    fun `compression decision preserves small H264 720p and compresses large or 1080p inputs`() {
        val config = VideoCompressionConfig()

        // Already <= 720p H264/MP4 within bitrate ceiling -> pass-through when unedited
        val compact720p = sampleMeta(width = 720, height = 1280, bitrateBps = 2_200_000, sizeBytes = 4_200_000L)
        assertFalse(VideoExportEngine.shouldCompressSource(compact720p, config))
        assertFalse(VideoExportEngine.shouldDownscaleShortSide(compact720p, config))

        // 1080p landscape rotated 90 degrees -> oriented short side 1080 -> must compress & downscale
        val hd1080Rotated = sampleMeta(width = 1920, height = 1080, rotation = 90, bitrateBps = 2_200_000)
        assertEquals(1080, hd1080Rotated.shortSidePx)
        assertTrue(VideoExportEngine.shouldCompressSource(hd1080Rotated, config))
        assertTrue(VideoExportEngine.shouldDownscaleShortSide(hd1080Rotated, config))

        // High-bitrate 720p source -> compress bitrate without unnecessary downscale
        val highBitrate720p = sampleMeta(width = 720, height = 1280, bitrateBps = 8_500_000)
        assertTrue(VideoExportEngine.shouldCompressSource(highBitrate720p, config))
        assertFalse(VideoExportEngine.shouldDownscaleShortSide(highBitrate720p, config))

        // Non-H264 codec (e.g., HEVC) -> normalize to MP4/H264
        val hevc720p = sampleMeta(width = 720, height = 1280, codecMime = "video/hevc", bitrateBps = 1_800_000)
        assertTrue(VideoExportEngine.shouldCompressSource(hevc720p, config))

        // Aspect-preserving short-side dimension calculation across portrait, landscape, and crop modes
        assertNull(VideoExportEngine.computeTargetDimensionsForMaxShortSide(720, 1280, 720))
        assertEquals(720 to 1280, VideoExportEngine.computeTargetDimensionsForMaxShortSide(1080, 1920, 720, "Original"))
        assertEquals(1280 to 720, VideoExportEngine.computeTargetDimensionsForMaxShortSide(1920, 1080, 720, "Original"))
        assertEquals(720 to 720, VideoExportEngine.computeTargetDimensionsForMaxShortSide(1080, 1920, 720, "1:1"))
        assertEquals(720 to 900, VideoExportEngine.computeTargetDimensionsForMaxShortSide(1080, 1920, 720, "4:5"))
        assertEquals(1280 to 720, VideoExportEngine.computeTargetDimensionsForMaxShortSide(1080, 1920, 720, "16:9"))
    }

    @Test
    fun `upload policy validates MIME types, extensions, and raw vs post-compression file size caps`() {
        assertTrue(VideoUploadPolicy.isSupportedMimeType("video/mp4"))
        assertTrue(VideoUploadPolicy.isSupportedMimeType("video/quicktime; codecs=avc1"))
        assertFalse(VideoUploadPolicy.isSupportedMimeType("image/jpeg"))

        assertTrue(VideoUploadPolicy.isSupportedExtension("file:///storage/emulated/0/clip.mp4"))
        assertTrue(VideoUploadPolicy.isSupportedExtension("content://media/external/video/media/42"))
        assertFalse(VideoUploadPolicy.isSupportedExtension("file:///storage/emulated/0/photo.jpg"))
        assertFalse(VideoUploadPolicy.isSupportedExtension("file:///storage/emulated/0/audio.mp3"))

        assertNotNull(VideoUploadPolicy.validateFileSize(0L, VideoUploadPolicy.DEFAULT_MAX_UPLOAD_FILE_BYTES))
        assertNull(VideoUploadPolicy.validateFileSize(25L * 1024L * 1024L, VideoUploadPolicy.DEFAULT_MAX_UPLOAD_FILE_BYTES))
        val tooLargeErr = VideoUploadPolicy.validateFileSize(
            VideoUploadPolicy.DEFAULT_MAX_UPLOAD_FILE_BYTES + 1L,
            VideoUploadPolicy.DEFAULT_MAX_UPLOAD_FILE_BYTES
        )
        assertNotNull(tooLargeErr)
        assertTrue(tooLargeErr!!.contains("too large", ignoreCase = true))
    }

    @Test
    fun `storage cache policy enforces public immutable vs private cache headers, TUS metadata, and bucket routing`() {
        assertEquals(
            "public, max-age=31536000, immutable",
            StorageCachePolicy.defaultCacheControlForBucket("videos")
        )
        assertEquals(
            "private, max-age=3600",
            StorageCachePolicy.defaultCacheControlForBucket("private-videos")
        )
        assertTrue(StorageCachePolicy.isPrivateBucket("private-videos"))
        assertFalse(StorageCachePolicy.isPrivateBucket("videos"))
        assertEquals("31536000", StorageCachePolicy.parseMaxAgeSeconds(StorageCachePolicy.DEFAULT_PUBLIC_CACHE_CONTROL))
        assertEquals("3600", StorageCachePolicy.parseMaxAgeSeconds("private, no-maxage"))

        val tusMeta = StorageCachePolicy.buildTusUploadMetadata(
            bucket = "videos",
            objectPath = "user1/vid_abc123.mp4",
            mimeType = "video/mp4",
            cacheControlSeconds = "31536000"
        )
        val decodedPairs = tusMeta.split(',').associate { part ->
            val (k, b64) = part.split(' ', limit = 2)
            k to String(Base64.getDecoder().decode(b64), Charsets.UTF_8)
        }
        assertEquals("videos", decodedPairs["bucketName"])
        assertEquals("user1/vid_abc123.mp4", decodedPairs["objectName"])
        assertEquals("video/mp4", decodedPairs["contentType"])
        assertEquals("31536000", decodedPairs["cacheControl"])

        val publicUrl = StorageCachePolicy.buildStorageObjectUrl("https://proj.supabase.co/", "videos", "u1/v1.mp4")
        assertEquals("https://proj.supabase.co/storage/v1/object/public/videos/u1/v1.mp4", publicUrl)
        assertEquals("videos" to "u1/v1.mp4", StorageCachePolicy.parseStorageBucketAndPath(publicUrl, "https://proj.supabase.co"))

        val privateUrl = StorageCachePolicy.buildStorageObjectUrl("https://proj.supabase.co", "private-videos", "u1/priv.mp4")
        assertEquals("https://proj.supabase.co/storage/v1/object/authenticated/private-videos/u1/priv.mp4", privateUrl)
        assertEquals("private-videos" to "u1/priv.mp4", StorageCachePolicy.parseStorageBucketAndPath(privateUrl, "https://proj.supabase.co"))
    }

    @Test
    fun `tus resumable init and empty-body requests never receive spurious json content-type`() {
        val tusInitRequest = Request.Builder()
            .url("https://proj.supabase.co/storage/v1/upload/resumable")
            .header("Tus-Resumable", "1.0.0")
            .header("Upload-Length", "10485760")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        assertFalse(shouldAttachDefaultJsonContentType(tusInitRequest))

        val emptyRpcPost = Request.Builder()
            .url("https://proj.supabase.co/rest/v1/rpc/clear_user_feed_history")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        assertFalse(shouldAttachDefaultJsonContentType(emptyRpcPost))

        val getFeedReq = Request.Builder()
            .url("https://proj.supabase.co/rest/v1/videos?limit=8")
            .get()
            .build()
        assertFalse(shouldAttachDefaultJsonContentType(getFeedReq))

        val storageObjectPost = Request.Builder()
            .url("https://proj.supabase.co/storage/v1/object/videos/u1/clip.mp4")
            .post("video-bytes".toByteArray().toRequestBody(null))
            .build()
        assertFalse(shouldAttachDefaultJsonContentType(storageObjectPost))

        val untypedNonEmptyJsonRpc = Request.Builder()
            .url("https://proj.supabase.co/rest/v1/rpc/example")
            .post("{\"ok\":true}".toByteArray().toRequestBody(null))
            .build()
        assertTrue(shouldAttachDefaultJsonContentType(untypedNonEmptyJsonRpc))

        val typedJsonPost = Request.Builder()
            .url("https://proj.supabase.co/rest/v1/videos")
            .post("{\"title\":\"x\"}".toByteArray().toRequestBody("application/json".toMediaType()))
            .build()
        assertFalse(shouldAttachDefaultJsonContentType(typedJsonPost))

        val r2MultipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "vid_123.mp4", "mp4".toByteArray().toRequestBody("video/mp4".toMediaType()))
            .build()
        val r2EdgePost = Request.Builder()
            .url("https://proj.supabase.co/functions/v1/r2-upload")
            .post(r2MultipartBody)
            .build()
        assertFalse(shouldAttachDefaultJsonContentType(r2EdgePost))
        assertTrue(r2MultipartBody.part(0).headers?.get("Content-Disposition")?.contains("name=\"file\"") == true)
    }

    @Test
    fun `r2 media folder rules validate allowed mime types and file size ceilings across all 5 folders`() {
        assertEquals("videos", R2MediaFolder.VIDEOS.folderName)
        assertTrue(R2MediaFolder.VIDEOS.isMimeAllowed("video/mp4"))
        assertTrue(R2MediaFolder.VIDEOS.isMimeAllowed("video/quicktime; codecs=avc1"))
        assertFalse(R2MediaFolder.VIDEOS.isMimeAllowed("image/jpeg"))

        assertEquals("thumbnails", R2MediaFolder.THUMBNAILS.folderName)
        assertTrue(R2MediaFolder.THUMBNAILS.isMimeAllowed("image/jpeg"))
        assertTrue(R2MediaFolder.THUMBNAILS.isMimeAllowed("image/webp"))
        assertFalse(R2MediaFolder.THUMBNAILS.isMimeAllowed("video/mp4"))

        assertEquals("photos", R2MediaFolder.PHOTOS.folderName)
        assertTrue(R2MediaFolder.PHOTOS.isMimeAllowed("image/png"))
        assertTrue(R2MediaFolder.PHOTOS.isMimeAllowed("image/heic"))
        assertFalse(R2MediaFolder.PHOTOS.isMimeAllowed("audio/mp4"))

        assertEquals("avatars", R2MediaFolder.AVATARS.folderName)
        assertTrue(R2MediaFolder.AVATARS.isMimeAllowed("image/jpeg"))
        assertTrue(R2MediaFolder.AVATARS.isMimeAllowed("image/png"))
        assertFalse(R2MediaFolder.AVATARS.isMimeAllowed("image/gif"))

        assertEquals("chat-media", R2MediaFolder.CHAT_MEDIA.folderName)
        assertTrue(R2MediaFolder.CHAT_MEDIA.isMimeAllowed("image/jpeg"))
        assertTrue(R2MediaFolder.CHAT_MEDIA.isMimeAllowed("image/gif"))
        assertTrue(R2MediaFolder.CHAT_MEDIA.isMimeAllowed("audio/mp4"))
        assertTrue(R2MediaFolder.CHAT_MEDIA.isMimeAllowed("audio/mpeg"))
        assertTrue(R2MediaFolder.CHAT_MEDIA.isMimeAllowed("video/mp4"))
        assertFalse(R2MediaFolder.CHAT_MEDIA.isMimeAllowed("application/zip"))
    }

    @Test
    fun `r2 upload response parser supports url, publicUrl, signedUrl, metadata fields, and R2_PUBLIC_BASE_URL fallback`() {
        val directUrl = R2UploadResponseParser.parse(
            rawBody = """{"success":true,"key":"videos/u1/clip.mp4","url":"https://pub-123.r2.dev/videos/u1/clip.mp4","folder":"videos","originalName":"clip.mp4","mimeType":"video/mp4","sizeBytes":2048576,"uploadedAt":"2026-12-04T00:00:00Z"}"""
        ).getOrThrow()
        assertEquals("videos/u1/clip.mp4", directUrl.objectKey)
        assertEquals("https://pub-123.r2.dev/videos/u1/clip.mp4", directUrl.playbackUrl)
        assertEquals("videos", directUrl.folder)
        assertEquals("clip.mp4", directUrl.originalFileName)
        assertEquals("video/mp4", directUrl.mimeType)
        assertEquals(2048576L, directUrl.fileSizeBytes)
        assertEquals("2026-12-04T00:00:00Z", directUrl.uploadedAt)

        val nestedSigned = R2UploadResponseParser.parse(
            rawBody = """{"success":true,"data":{"objectKey":"u2/clip.mp4","signedUrl":"https://bucket.r2.cloudflarestorage.com/u2/clip.mp4?X-Amz-Signature=abc"}}"""
        ).getOrThrow()
        assertEquals("u2/clip.mp4", nestedSigned.objectKey)
        assertTrue(nestedSigned.playbackUrl.contains("X-Amz-Signature=abc"))

        val keyWithBaseFallback = R2UploadResponseParser.parse(
            rawBody = """{"key":"thumbnails/u3/thumb.jpg"}""",
            fallbackFileName = "thumb.jpg",
            publicBaseUrl = "https://cdn.example.com/",
            expectedFolder = "thumbnails",
            fallbackMimeType = "image/jpeg",
            fallbackFileSizeBytes = 12345L
        ).getOrThrow()
        assertEquals("thumbnails/u3/thumb.jpg", keyWithBaseFallback.objectKey)
        assertEquals("https://cdn.example.com/thumbnails/u3/thumb.jpg", keyWithBaseFallback.playbackUrl)
        assertEquals("thumbnails", keyWithBaseFallback.folder)
        assertEquals("thumb.jpg", keyWithBaseFallback.originalFileName)
        assertEquals("image/jpeg", keyWithBaseFallback.mimeType)
        assertEquals(12345L, keyWithBaseFallback.fileSizeBytes)

        val keyWithoutBaseFails = R2UploadResponseParser.parse(
            rawBody = """{"key":"u4/clip.mp4"}""",
            publicBaseUrl = ""
        )
        assertTrue(keyWithoutBaseFails.isFailure)
        assertTrue(keyWithoutBaseFails.exceptionOrNull()?.message?.contains("R2_PUBLIC_BASE_URL") == true)

        assertEquals("YOUR_R2_PUBLIC_BASE_URL".let { SupabaseConfig.normalizePublicBaseUrl(it) }, "")
        assertEquals("https://pub-test.r2.dev", SupabaseConfig.normalizePublicBaseUrl("https://pub-test.r2.dev/"))
    }

    @Test
    fun `create video and chat message requests serialize full r2 metadata fields cleanly`() {
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val videoJson = moshi.adapter(CreateVideoRequest::class.java).toJson(
            CreateVideoRequest(
                userId = "u1",
                videoUrl = "https://pub-test.r2.dev/videos/u1/vid_123.mp4",
                thumbnailUrl = "https://pub-test.r2.dev/thumbnails/u1/thumb_123.jpg",
                title = "R2 Clip",
                caption = "#blade",
                hashtags = listOf("blade"),
                category = "All",
                location = "",
                privacy = "public",
                r2ObjectKey = "videos/u1/vid_123.mp4",
                storageProvider = "r2",
                originalFilename = "vid_123.mp4",
                mimeType = "video/mp4",
                fileSizeBytes = 4_000_000L,
                uploadedAt = "2026-12-04T00:00:00Z",
                thumbnailR2ObjectKey = "thumbnails/u1/thumb_123.jpg",
                thumbnailMimeType = "image/jpeg",
                thumbnailFileSizeBytes = 42_000L
            )
        )
        assertTrue(videoJson.contains("\"r2_object_key\":\"videos/u1/vid_123.mp4\""))
        assertTrue(videoJson.contains("\"storage_provider\":\"r2\""))
        assertTrue(videoJson.contains("\"original_filename\":\"vid_123.mp4\""))
        assertTrue(videoJson.contains("\"mime_type\":\"video/mp4\""))
        assertTrue(videoJson.contains("\"file_size_bytes\":4000000"))
        assertTrue(videoJson.contains("\"thumbnail_r2_object_key\":\"thumbnails/u1/thumb_123.jpg\""))
        assertTrue(videoJson.contains("\"thumbnail_mime_type\":\"image/jpeg\""))
        assertTrue(videoJson.contains("\"thumbnail_file_size_bytes\":42000"))

        val msgJson = moshi.adapter(CreateMessageWithR2Request::class.java).toJson(
            CreateMessageWithR2Request(
                conversationId = "c1",
                senderId = "u1",
                clientId = "cli-1",
                messageType = "image",
                content = "",
                mediaUrl = "https://pub-test.r2.dev/chat-media/u1/chat_img.jpg",
                mediaDurationMs = 0L,
                status = "sent",
                mediaR2ObjectKey = "chat-media/u1/chat_img.jpg",
                mediaOriginalFilename = "chat_img.jpg",
                mediaMimeType = "image/jpeg",
                mediaFileSizeBytes = 95_000L,
                mediaUploadedAt = "2026-12-04T00:00:00Z",
                storageProvider = "r2"
            )
        )
        assertTrue(msgJson.contains("\"media_r2_object_key\":\"chat-media/u1/chat_img.jpg\""))
        assertTrue(msgJson.contains("\"media_original_filename\":\"chat_img.jpg\""))
        assertTrue(msgJson.contains("\"media_mime_type\":\"image/jpeg\""))
        assertTrue(msgJson.contains("\"media_file_size_bytes\":95000"))
        assertTrue(msgJson.contains("\"storage_provider\":\"r2\""))
    }

    @Test
    fun `repository clamps feed pagination to 5-10, routes private bucket, and applies comment count overrides`() {
        assertEquals(5, BladeRepository.clampFeedBatchSize(1))
        assertEquals(8, BladeRepository.clampFeedBatchSize(BladeRepository.DEFAULT_FEED_PAGE_SIZE))
        assertEquals(10, BladeRepository.clampFeedBatchSize(50))

        assertEquals("private-videos", BladeRepository.resolveStorageBucketForPrivacy("private"))
        assertEquals("private-videos", BladeRepository.resolveStorageBucketForPrivacy("PRIVATE"))
        assertEquals("videos", BladeRepository.resolveStorageBucketForPrivacy("public"))
        assertEquals("videos", BladeRepository.resolveStorageBucketForPrivacy("friends"))

        // Lightweight feed column projection omits heavy unused moderation_notes / wildcard dumps
        assertFalse(SupabaseSelectColumns.FEED_VIDEO_SELECT.contains("*"))
        assertFalse(SupabaseSelectColumns.FEED_VIDEO_SELECT.contains("moderation_notes"))
        assertTrue(SupabaseSelectColumns.FEED_VIDEO_SELECT.contains("thumbnail_url"))
        assertTrue(SupabaseSelectColumns.FEED_VIDEO_SELECT.contains("video_url"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AppPreferences(context)
        val repo = BladeRepository(prefs, SupabaseClient(prefs))
        val baseVideos = listOf(
            VideoItem(id = "v1", userId = "u1", videoUrl = "https://cdn.example.com/1.mp4", commentsCount = 4),
            VideoItem(id = "v2", userId = "u2", videoUrl = "https://cdn.example.com/2.mp4", commentsCount = 7)
        )
        repo.publishCommentCountOverride("v1", 9)
        val hydrated = repo.hydrateActualCommentCounts(baseVideos)
        assertEquals(9, hydrated[0].commentsCount)
        assertEquals(7, hydrated[1].commentsCount)
    }

    @Test
    fun `prefetch target selection limits to next video only and excludes private authenticated URLs`() {
        val urls = listOf(
            "https://cdn.example.com/storage/v1/object/public/videos/u1/v0.mp4",
            "https://cdn.example.com/storage/v1/object/public/videos/u1/v1.mp4",
            "https://cdn.example.com/storage/v1/object/authenticated/private-videos/u1/v2.mp4",
            "https://cdn.example.com/storage/v1/object/public/videos/u1/v3.mp4"
        )
        val nextPublic = BladeApp.selectNextPrefetchTargets(
            urls = urls,
            currentIndex = 0,
            config = VideoPreloadConfig(enabled = true, nextVideosCount = 1)
        )
        assertEquals(listOf(urls[1]), nextPublic)

        val skipPrivate = BladeApp.selectNextPrefetchTargets(
            urls = urls,
            currentIndex = 1,
            config = VideoPreloadConfig(enabled = true, nextVideosCount = 1)
        )
        assertTrue(skipPrivate.isEmpty())

        val disabled = BladeApp.selectNextPrefetchTargets(
            urls = urls,
            currentIndex = 0,
            config = VideoPreloadConfig(enabled = false, nextVideosCount = 1)
        )
        assertTrue(disabled.isEmpty())
    }

    @Test
    fun `player pool updates active and idle diagnostics and BladeMediaDiagnostics tracks metrics`() {
        BladeMediaDiagnostics.reset()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pool = BladeVideoPlayerPool(context = context, mediaCache = null, maxPoolSize = 1)

        pool.warmUp(1)
        assertEquals(1, pool.idlePlayerCount())
        assertEquals(0, pool.activePlayerCount())
        assertEquals(0, BladeMediaDiagnostics.snapshot().activePlayers)
        assertEquals(1, BladeMediaDiagnostics.snapshot().idlePooledPlayers)

        val player = pool.acquire()
        assertEquals(1, pool.activePlayerCount())
        assertEquals(0, pool.idlePlayerCount())
        assertEquals(1, BladeMediaDiagnostics.snapshot().activePlayers)

        pool.recycle(player)
        assertEquals(0, pool.activePlayerCount())
        assertEquals(1, pool.idlePlayerCount())
        pool.releaseAll()

        BladeMediaDiagnostics.recordVideoTransfer(bytes = 256_000L, isPreload = true)
        BladeMediaDiagnostics.recordVideoHttpRequest(isPreload = true)
        BladeMediaDiagnostics.recordHttpCacheHeaders(
            urlPath = "/storage/v1/object/public/videos/u1/v1.mp4",
            cfCacheStatus = "HIT",
            cacheControl = "public, max-age=31536000, immutable",
            age = "120",
            etag = "\"abc\"",
            contentLengthBytes = 512_000L
        )
        BladeMediaDiagnostics.recordMetadataRestRequest("GET", "/rest/v1/videos?limit=8")
        BladeMediaDiagnostics.recordMetadataRestRequest("GET", "/rest/v1/videos?limit=8")
        BladeMediaDiagnostics.recordCompressionResult(rawBytes = 20_000_000L, outputBytes = 5_000_000L, transcoded = true)
        BladeMediaDiagnostics.recordUploadAttempt(isRetry = false, isTus = true)
        BladeMediaDiagnostics.recordTusChunkUploaded()
        BladeMediaDiagnostics.recordUploadSuccess()
        BladeMediaDiagnostics.recordUploadDedupSkip()

        val snap = BladeMediaDiagnostics.snapshot()
        assertEquals(768_000L, snap.videoBytesDownloaded)
        assertEquals(256_000L, snap.preloadBytesDownloaded)
        assertEquals(1L, snap.cdnCacheHitCount)
        assertEquals("HIT", snap.lastCfCacheStatus)
        assertEquals(2L, snap.metadataRestRequests)
        assertEquals(1L, snap.repeatedRestRequests)
        assertEquals(15_000_000L, snap.compressionSavedBytes)
        assertEquals(1L, snap.tusUploadsStarted)
        assertEquals(1L, snap.tusChunksUploaded)
        assertEquals(1L, snap.uploadDedupSkips)
        assertTrue(BladeMediaDiagnostics.formatDebugReport().contains("CDN Headers: HIT=1"))
        BladeMediaDiagnostics.reset()
    }

    @Test
    fun `supabase schema and migration keep private-videos owner-only, include indexes and triggers, and match raw SQL`() {
        val projectRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "supabase/schema.sql").exists() }
        assertNotNull("Could not locate project root containing supabase/schema.sql", projectRoot)
        val root = projectRoot!!

        val schemaSql = File(root, "supabase/schema.sql").readText()
        val rawSchemaSql = File(root, "app/src/main/res/raw/supabase_schema.sql").readText()
        val migrationSql = File(root, "supabase/migrations/20261203010000_media_optimization_indexes_and_private_bucket.sql").readText()
        val docsMd = File(root, "supabase/MEDIA_OPTIMIZATION_AND_MONITORING.md").readText()

        assertEquals(schemaSql, rawSchemaSql)

        listOf(schemaSql, migrationSql).forEach { sql ->
            assertTrue(sql.contains("idx_videos_public_approved_created"))
            assertTrue(sql.contains("idx_likes_user_video"))
            assertTrue(sql.contains("idx_saved_videos_user_video"))
            assertTrue(sql.contains("trg_comments_sync_video_count"))
            assertTrue(sql.contains("sync_video_comments_count"))
            assertTrue(sql.contains("'private-videos'"))
            assertTrue(sql.contains("('private-videos', 'private-videos', false)"))
            assertTrue(sql.contains("auth.uid()::text = (storage.foldername(name))[1]"))
        }
        val r2MigrationSql = File(root, "supabase/migrations/20261203020000_add_r2_video_metadata.sql").readText()
        val allMediaR2MigrationSql = File(root, "supabase/migrations/20261204000000_r2_all_media_metadata.sql").readText()
        val edgeFunctionTs = File(root, "supabase/functions/r2-upload/index.ts").readText()
        val repositoryKt = File(root, "app/src/main/java/com/example/data/repository/BladeRepository.kt").readText()

        assertTrue(schemaSql.contains("r2_object_key text not null default ''"))
        assertTrue(schemaSql.contains("storage_provider text not null default 'supabase'"))
        assertTrue(r2MigrationSql.contains("r2_object_key text not null default ''"))
        assertTrue(r2MigrationSql.contains("storage_provider text not null default 'supabase'"))
        assertTrue(r2MigrationSql.contains("i.r2_object_key, i.storage_provider"))
        assertTrue(schemaSql.contains("i.r2_object_key, i.storage_provider"))

        listOf(schemaSql, allMediaR2MigrationSql).forEach { sql ->
            assertTrue(sql.contains("thumbnail_r2_object_key text not null default ''"))
            assertTrue(sql.contains("avatar_r2_object_key text not null default ''"))
            assertTrue(sql.contains("media_r2_object_key text not null default ''"))
            assertTrue(sql.contains("i.thumbnail_r2_object_key, i.thumbnail_mime_type, i.thumbnail_file_size_bytes"))
        }

        assertTrue(edgeFunctionTs.contains("\"videos\""))
        assertTrue(edgeFunctionTs.contains("\"thumbnails\""))
        assertTrue(edgeFunctionTs.contains("\"photos\""))
        assertTrue(edgeFunctionTs.contains("\"avatars\""))
        assertTrue(edgeFunctionTs.contains("\"chat-media\""))
        assertFalse(repositoryKt.contains("uploadToStorage("))

        assertTrue(docsMd.contains("Cached Egress"))
        assertTrue(docsMd.contains("private-videos"))
        assertTrue(docsMd.contains("cf-cache-status"))
    }

    @Test
    fun `default prefetch config selects up to 3 next public video urls and skips image assets`() {
        val defaultConfig = VideoPreloadConfig()
        assertEquals(3, defaultConfig.nextVideosCount)
        assertEquals(1_536L * 1024L, defaultConfig.maxPrefetchBytes)

        val cleanFeedUrls = (0..5).map { idx ->
            "https://pub-test.r2.dev/videos/u$idx/clip_$idx.mp4"
        }
        val nextThree = BladeApp.selectNextPrefetchTargets(
            urls = cleanFeedUrls,
            currentIndex = 0,
            config = defaultConfig
        )
        assertEquals(listOf(cleanFeedUrls[1], cleanFeedUrls[2], cleanFeedUrls[3]), nextThree)

        val mixedUrls = listOf(
            "https://pub-test.r2.dev/videos/u0/v0.mp4",
            "https://pub-test.r2.dev/videos/u1/v1.mp4",
            "https://proj.supabase.co/storage/v1/object/authenticated/private-videos/u2/v2.mp4",
            "https://pub-test.r2.dev/thumbnails/u3/v3.jpg?v=1",
            "https://pub-test.r2.dev/videos/u4/v4.mp4"
        )
        val filteredNext = BladeApp.selectNextPrefetchTargets(
            urls = mixedUrls,
            currentIndex = 0,
            config = defaultConfig
        )
        assertEquals(listOf(mixedUrls[1]), filteredNext)
    }

    @Test
    fun `supabase personalized feed migration adds watch metrics, indexes, affiliated categories, and matches schema`() {
        val projectRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "supabase/schema.sql").exists() }
        assertNotNull("Could not locate project root containing supabase/schema.sql", projectRoot)
        val root = projectRoot!!

        val schemaSql = File(root, "supabase/schema.sql").readText()
        val rawSchemaSql = File(root, "app/src/main/res/raw/supabase_schema.sql").readText()
        val migrationSql = File(root, "supabase/migrations/20261204010000_intelligent_personalized_feed.sql").readText()

        assertEquals(schemaSql, rawSchemaSql)
        listOf(schemaSql, migrationSql).forEach { sql ->
            assertTrue(sql.contains("video_duration_ms bigint not null default 0"))
            assertTrue(sql.contains("completion_rate double precision not null default 0.0"))
            assertTrue(sql.contains("skip_count integer not null default 0"))
            assertTrue(sql.contains("repeat_count integer not null default 0"))
            assertTrue(sql.contains("idx_user_watch_history_user_weight"))
            assertTrue(sql.contains("idx_likes_user_created"))
            assertTrue(sql.contains("idx_followers_follower_following"))
            assertTrue(sql.contains("blade_are_categories_affiliated"))
            assertTrue(sql.contains("('football', 'soccer')"))
            assertTrue(sql.contains("create or replace function public.record_user_video_watch("))
            assertTrue(sql.contains("create or replace function public.get_personalized_feed_videos("))
        }
    }
}

