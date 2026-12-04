package com.example.data.remote

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.example.core.media.BladeMediaDiagnostics
import com.example.data.local.AppPreferences
import com.example.data.model.AuthSession
import com.example.data.model.RefreshTokenRequest
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import okio.BufferedSink
import org.json.JSONObject
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.math.min

object JwtTokenUtils {
    private val expRegex = Regex("\"exp\"\\s*:\\s*(\\d+)")
    private val publicReadPaths = setOf(
        "/rest/v1/videos",
        "/rest/v1/hashtags",
        "/rest/v1/sounds",
        "/rest/v1/advertisements",
        "/rest/v1/live_streams",
        "/rest/v1/app_settings",
        "/rest/v1/comments",
        "/rest/v1/users",
        "/rest/v1/likes"
    )

    fun parseJwtExpEpochSeconds(jwt: String): Long? {
        val parts = jwt.trim().split('.')
        if (parts.size < 2) return null
        val payloadJson = runCatching {
            val padded = when (parts[1].length % 4) {
                2 -> parts[1] + "=="
                3 -> parts[1] + "="
                else -> parts[1]
            }
            String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
        }.getOrNull() ?: return null
        return expRegex.find(payloadJson)?.groupValues?.getOrNull(1)?.toLongOrNull()
    }

    fun isJwtExpiredOrExpiringSoon(
        jwt: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        leewaySeconds: Long = 60L
    ): Boolean {
        if (jwt.isBlank()) return false
        val exp = parseJwtExpEpochSeconds(jwt) ?: return false
        return (exp - leewaySeconds) <= nowEpochSec
    }

    fun isPublicReadEndpoint(method: String, encodedPath: String): Boolean {
        if (!method.equals("GET", ignoreCase = true)) return false
        return encodedPath in publicReadPaths
    }

    fun isPermanentRefreshFailure(httpCode: Int, errorBody: String): Boolean {
        if (httpCode == 429 || httpCode >= 500) return false
        if (httpCode in 400..403) {
            val lower = errorBody.lowercase()
            return lower.isBlank() ||
                lower.contains("invalid_grant") ||
                lower.contains("refresh_token") ||
                lower.contains("already used") ||
                lower.contains("invalid") ||
                lower.contains("expired") ||
                lower.contains("revoked") ||
                lower.contains("not_found")
        }
        return false
    }
}

sealed class RefreshOutcome {
    data class Refreshed(val accessToken: String) : RefreshOutcome()
    data object SessionInvalid : RefreshOutcome()
    data object TransientFailure : RefreshOutcome()
}

object StorageCachePolicy {
    const val DEFAULT_PUBLIC_CACHE_CONTROL = "public, max-age=31536000, immutable"
    const val DEFAULT_PRIVATE_CACHE_CONTROL = "private, max-age=3600"
    const val TUS_THRESHOLD_BYTES = 6L * 1024L * 1024L // 6 MB
    const val TUS_CHUNK_SIZE_BYTES = 6 * 1024 * 1024 // 6 MB (Supabase TUS recommended chunk size)

    val PRIVATE_BUCKETS = setOf("private-videos", "videos-staging")

    fun isPrivateBucket(bucket: String): Boolean = bucket.trim().lowercase() in PRIVATE_BUCKETS

    fun defaultCacheControlForBucket(bucket: String): String =
        if (isPrivateBucket(bucket)) DEFAULT_PRIVATE_CACHE_CONTROL else DEFAULT_PUBLIC_CACHE_CONTROL

    fun parseMaxAgeSeconds(cacheControl: String): String {
        val match = Regex("max-age\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE).find(cacheControl)
        return match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "3600"
    }

    fun buildTusUploadMetadata(
        bucket: String,
        objectPath: String,
        mimeType: String,
        cacheControlSeconds: String
    ): String {
        fun encodeField(key: String, value: String): String {
            val b64 = Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
            return "$key $b64"
        }
        return listOf(
            encodeField("bucketName", bucket),
            encodeField("objectName", objectPath),
            encodeField("contentType", mimeType),
            encodeField("cacheControl", cacheControlSeconds)
        ).joinToString(",")
    }

    fun buildStorageObjectUrl(
        baseUrl: String,
        bucket: String,
        objectPath: String
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = objectPath.trimStart('/')
        return if (isPrivateBucket(bucket)) {
            "$cleanBase/storage/v1/object/authenticated/$bucket/$cleanPath"
        } else {
            "$cleanBase/storage/v1/object/public/$bucket/$cleanPath"
        }
    }

    fun parseStorageBucketAndPath(objectUrl: String, baseUrl: String): Pair<String, String>? {
        val cleanUrl = objectUrl.trim().substringBefore('?')
        val cleanBase = baseUrl.trimEnd('/')
        val prefixes = listOf(
            "$cleanBase/storage/v1/object/public/",
            "$cleanBase/storage/v1/object/authenticated/",
            "$cleanBase/storage/v1/object/sign/"
        )
        val matchedPrefix = prefixes.firstOrNull { cleanUrl.startsWith(it) } ?: return null
        val remainder = cleanUrl.removePrefix(matchedPrefix)
        val slash = remainder.indexOf('/')
        if (slash <= 0 || slash >= remainder.lastIndex) return null
        return remainder.substring(0, slash) to remainder.substring(slash + 1)
    }
}

internal fun shouldAttachDefaultJsonContentType(request: Request): Boolean {
    if (request.header("Content-Type") != null) return false
    if (request.header("Tus-Resumable") != null) return false
    val path = request.url.encodedPath
    if (path.contains("/storage/v1/", ignoreCase = true)) return false
    if (path.contains("/functions/v1/", ignoreCase = true)) return false
    val body = request.body ?: return false
    if (body is MultipartBody) return false
    if (body.contentType() != null) return false
    val contentLength = runCatching { body.contentLength() }.getOrDefault(0L)
    return contentLength > 0L
}

enum class R2MediaFolder(
    val folderName: String,
    val mediaType: String,
    val maxBytes: Long
) {
    VIDEOS("videos", "video", 150L * 1024L * 1024L),
    THUMBNAILS("thumbnails", "thumbnail", 5L * 1024L * 1024L),
    PHOTOS("photos", "photo", 20L * 1024L * 1024L),
    AVATARS("avatars", "avatar", 10L * 1024L * 1024L),
    CHAT_MEDIA("chat-media", "chat_media", 30L * 1024L * 1024L);

    fun isMimeAllowed(mimeType: String): Boolean {
        val normalized = mimeType.substringBefore(';').trim().lowercase()
        if (normalized.isBlank()) return false
        return when (this) {
            VIDEOS -> normalized.startsWith("video/")
            THUMBNAILS -> normalized in setOf("image/jpeg", "image/jpg", "image/png", "image/webp")
            PHOTOS -> normalized in setOf("image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif")
            AVATARS -> normalized in setOf("image/jpeg", "image/jpg", "image/png", "image/webp")
            CHAT_MEDIA -> normalized.startsWith("image/") || normalized.startsWith("audio/") || normalized == "video/mp4"
        }
    }
}

data class R2UploadResult(
    val objectKey: String,
    val playbackUrl: String,
    val originalFileName: String = "",
    val mimeType: String = "",
    val fileSizeBytes: Long = 0L,
    val uploadedAt: String = "",
    val folder: String = ""
)

object R2UploadResponseParser {
    private val keyFieldNames = listOf(
        "r2_object_key",
        "r2ObjectKey",
        "objectKey",
        "object_key",
        "key",
        "path",
        "fileName",
        "filename"
    )
    private val urlFieldNames = listOf(
        "playbackUrl",
        "playback_url",
        "videoUrl",
        "video_url",
        "publicUrl",
        "public_url",
        "signedUrl",
        "signed_url",
        "url",
        "fileUrl",
        "file_url"
    )
    private val originalNameFieldNames = listOf(
        "originalName",
        "original_filename",
        "originalFileName",
        "fileName",
        "filename"
    )
    private val mimeTypeFieldNames = listOf(
        "mimeType",
        "mime_type",
        "contentType",
        "content_type"
    )
    private val sizeBytesFieldNames = listOf(
        "sizeBytes",
        "file_size_bytes",
        "fileSizeBytes",
        "size"
    )
    private val uploadedAtFieldNames = listOf(
        "uploadedAt",
        "uploaded_at",
        "createdAt",
        "created_at"
    )

    internal fun extractObjectKeyFromUrl(url: String): String {
        val clean = url.trim().substringBefore('?').substringBefore('#')
        if (!clean.startsWith("http://", ignoreCase = true) && !clean.startsWith("https://", ignoreCase = true)) {
            return ""
        }
        val schemeEnd = clean.indexOf("://")
        val pathStart = clean.indexOf('/', schemeEnd + 3)
        return if (pathStart >= 0 && pathStart < clean.lastIndex) {
            clean.substring(pathStart + 1).trimStart('/')
        } else {
            ""
        }
    }

    internal fun extractErrorMessage(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isBlank()) return ""
        return runCatching {
            val json = JSONObject(trimmed)
            listOf(
                json.optString("error", ""),
                json.optString("message", ""),
                json.optString("msg", ""),
                json.optString("details", "")
            ).firstOrNull { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                ?: trimmed
        }.getOrDefault(trimmed)
    }

    fun parse(
        rawBody: String,
        fallbackFileName: String = "",
        publicBaseUrl: String = "",
        expectedFolder: String = "",
        fallbackMimeType: String = "",
        fallbackFileSizeBytes: Long = 0L
    ): Result<R2UploadResult> {
        val trimmed = rawBody.trim()
        if (trimmed.isBlank()) {
            return Result.failure(
                IllegalStateException("Edge Function 'r2-upload' returned an empty response.")
            )
        }
        val root = runCatching { JSONObject(trimmed) }.getOrElse {
            return Result.failure(
                IllegalStateException("Edge Function 'r2-upload' returned a non-JSON response: ${trimmed.take(200)}")
            )
        }

        if (root.has("success") && !root.optBoolean("success", true)) {
            val errMsg = extractErrorMessage(trimmed).ifBlank { "R2 upload rejected by server." }
            return Result.failure(IllegalStateException(errMsg))
        }
        val explicitError = root.optString("error", "").takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        if (explicitError != null) {
            return Result.failure(IllegalStateException(explicitError))
        }

        val candidateObjects = listOfNotNull(
            root.optJSONObject("data"),
            root.optJSONObject("file"),
            root.optJSONObject("result"),
            root
        )

        fun firstString(fieldNames: List<String>): String {
            for (obj in candidateObjects) {
                for (name in fieldNames) {
                    val v = obj.optString(name, "").trim()
                    if (v.isNotBlank() && !v.equals("null", ignoreCase = true)) {
                        return v
                    }
                }
            }
            return ""
        }

        fun firstLong(fieldNames: List<String>): Long {
            for (obj in candidateObjects) {
                for (name in fieldNames) {
                    val v = obj.optLong(name, -1L)
                    if (v > 0L) return v
                }
            }
            return 0L
        }

        val rawKey = firstString(keyFieldNames)
        val rawUrl = firstString(urlFieldNames)
        val cleanBase = publicBaseUrl.trim().trimEnd('/')

        val resolvedUrl = when {
            rawUrl.startsWith("http://", ignoreCase = true) || rawUrl.startsWith("https://", ignoreCase = true) -> rawUrl
            rawUrl.isNotBlank() && cleanBase.isNotBlank() -> "$cleanBase/${rawUrl.trimStart('/')}"
            rawKey.isNotBlank() && cleanBase.isNotBlank() -> "$cleanBase/${rawKey.trimStart('/')}"
            else -> ""
        }

        val resolvedKey = rawKey
            .ifBlank { extractObjectKeyFromUrl(resolvedUrl) }
            .ifBlank { fallbackFileName.trimStart('/') }

        if (resolvedUrl.isBlank()) {
            val detail = if (resolvedKey.isNotBlank()) {
                "R2 upload returned object key '$resolvedKey' without a playback URL. Return 'url', 'publicUrl', or 'signedUrl' from the r2-upload Edge Function, or set R2_PUBLIC_BASE_URL in Secrets."
            } else {
                "Edge Function 'r2-upload' response did not include a media URL or R2 object key."
            }
            return Result.failure(IllegalStateException(detail))
        }

        val resolvedOriginalName = firstString(originalNameFieldNames).ifBlank { fallbackFileName }
        val resolvedMime = firstString(mimeTypeFieldNames).ifBlank { fallbackMimeType }
        val resolvedSize = firstLong(sizeBytesFieldNames).takeIf { it > 0L } ?: fallbackFileSizeBytes.coerceAtLeast(0L)
        val resolvedUploadedAt = firstString(uploadedAtFieldNames)
        val resolvedFolder = firstString(listOf("folder")).ifBlank { expectedFolder }

        return Result.success(
            R2UploadResult(
                objectKey = resolvedKey,
                playbackUrl = resolvedUrl,
                originalFileName = resolvedOriginalName,
                mimeType = resolvedMime,
                fileSizeBytes = resolvedSize,
                uploadedAt = resolvedUploadedAt,
                folder = resolvedFolder
            )
        )
    }
}

class SupabaseClient(private val preferences: AppPreferences) {

    private val moshi: Moshi by lazy {
        Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }

    private val authSessionAdapter by lazy { moshi.adapter(AuthSession::class.java) }
    private val refreshReqAdapter by lazy { moshi.adapter(RefreshTokenRequest::class.java) }
    private val refreshLock = Any()

    // Dedicated HTTP client without authInterceptor for token refresh calls (prevents recursion/deadlock)
    private val refreshHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BASIC
            })
            .retryOnConnectionFailure(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val authInterceptor = Interceptor { chain ->
        val original = chain.request()
        val path = original.url.encodedPath
        val isPublicAuthCall = path.endsWith("/auth/v1/signup") ||
            path.endsWith("/auth/v1/token") ||
            path.endsWith("/auth/v1/otp") ||
            path.endsWith("/auth/v1/verify") ||
            path.endsWith("/auth/v1/recover")
        val isSignOutCall = path.endsWith("/auth/v1/logout")
        val alreadyRetried = original.header("X-Blade-Auth-Retried") == "1"
        val isPublicRead = JwtTokenUtils.isPublicReadEndpoint(original.method, path)

        val session = runBlocking { preferences.getSessionSnapshot() }
        var usedUserToken: String? = null
        val token = when {
            isPublicAuthCall -> SupabaseConfig.anonKey
            session.accessToken.isBlank() -> SupabaseConfig.anonKey
            JwtTokenUtils.isJwtExpiredOrExpiringSoon(session.accessToken) -> {
                when (val outcome = ensureFreshTokenBlocking(forceRefresh = false)) {
                    is RefreshOutcome.Refreshed -> {
                        usedUserToken = outcome.accessToken
                        outcome.accessToken
                    }
                    is RefreshOutcome.SessionInvalid -> SupabaseConfig.anonKey
                    is RefreshOutcome.TransientFailure -> {
                        if (isPublicRead) {
                            SupabaseConfig.anonKey
                        } else {
                            usedUserToken = session.accessToken
                            session.accessToken
                        }
                    }
                }
            }
            else -> {
                usedUserToken = session.accessToken
                session.accessToken
            }
        }

        fun buildReq(bearer: String, markRetried: Boolean = false): Request {
            val builder = original.newBuilder()
                .header("apikey", SupabaseConfig.anonKey)
                .header("Authorization", "Bearer $bearer")
            if (shouldAttachDefaultJsonContentType(original)) {
                builder.header("Content-Type", "application/json")
            }
            if (markRetried) {
                builder.header("X-Blade-Auth-Retried", "1")
            }
            return builder.build()
        }

        val response = chain.proceed(buildReq(token))

        if (response.code == 401 && !isPublicAuthCall && !isSignOutCall && !alreadyRetried && usedUserToken != null) {
            when (val outcome = ensureFreshTokenBlocking(forceRefresh = true, failedAccessToken = usedUserToken)) {
                is RefreshOutcome.Refreshed -> {
                    response.close()
                    return@Interceptor chain.proceed(buildReq(outcome.accessToken, markRetried = true))
                }
                is RefreshOutcome.SessionInvalid, is RefreshOutcome.TransientFailure -> {
                    if (isPublicRead) {
                        response.close()
                        return@Interceptor chain.proceed(buildReq(SupabaseConfig.anonKey, markRetried = true))
                    }
                }
            }
        }

        response
    }

    private val diagnosticsInterceptor = Interceptor { chain ->
        val req = chain.request()
        val path = req.url.encodedPath
        val pathWithQuery = req.url.encodedQuery?.let { "$path?$it" } ?: path
        if (path.contains("/rest/v1/")) {
            BladeMediaDiagnostics.recordMetadataRestRequest(req.method, pathWithQuery)
        }
        val response = chain.proceed(req)
        if (path.contains("/storage/v1/")) {
            val contentLen = response.header("Content-Length")?.toLongOrNull() ?: -1L
            BladeMediaDiagnostics.recordHttpCacheHeaders(
                urlPath = path,
                cfCacheStatus = response.header("cf-cache-status"),
                cacheControl = response.header("cache-control"),
                age = response.header("age"),
                etag = response.header("etag"),
                contentLengthBytes = if (req.method.equals("GET", ignoreCase = true)) contentLen else -1L
            )
        }
        response
    }

    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(authInterceptor)
            .addInterceptor(diagnosticsInterceptor)
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BASIC
            })
            .retryOnConnectionFailure(true)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(300, TimeUnit.SECONDS)
            .build()
    }

    private fun baseUrlOrPlaceholder(): String {
        val configured = SupabaseConfig.url
        val candidate = if (configured.startsWith("http://") || configured.startsWith("https://")) {
            "$configured/"
        } else {
            "https://your-project.supabase.co/"
        }
        return okhttp3.HttpUrl.run { candidate.toHttpUrlOrNull() }?.toString()
            ?: "https://your-project.supabase.co/"
    }

    private val retrofit: Retrofit by lazy {
        Retrofit.Builder()
            .baseUrl(baseUrlOrPlaceholder())
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
    }

    val authApi: SupabaseAuthApi by lazy { retrofit.create(SupabaseAuthApi::class.java) }
    val restApi: SupabaseRestApi by lazy { retrofit.create(SupabaseRestApi::class.java) }
    val realtimeClient: SupabaseRealtimeClient by lazy { SupabaseRealtimeClient(okHttpClient) }

    fun ensureFreshTokenBlocking(
        forceRefresh: Boolean = false,
        failedAccessToken: String? = null
    ): RefreshOutcome {
        if (!SupabaseConfig.isConfigured) return RefreshOutcome.TransientFailure
        synchronized(refreshLock) {
            val current = runBlocking { preferences.getSessionSnapshot() }
            if (!current.isLoggedIn) {
                return RefreshOutcome.SessionInvalid
            }

            if (!forceRefresh && !JwtTokenUtils.isJwtExpiredOrExpiringSoon(current.accessToken)) {
                return RefreshOutcome.Refreshed(current.accessToken)
            }

            if (
                forceRefresh &&
                !failedAccessToken.isNullOrBlank() &&
                current.accessToken.isNotBlank() &&
                current.accessToken != failedAccessToken &&
                !JwtTokenUtils.isJwtExpiredOrExpiringSoon(current.accessToken)
            ) {
                return RefreshOutcome.Refreshed(current.accessToken)
            }

            if (current.refreshToken.isBlank()) {
                return if (JwtTokenUtils.isJwtExpiredOrExpiringSoon(current.accessToken, leewaySeconds = 0L)) {
                    runBlocking { preferences.clearSession() }
                    RefreshOutcome.SessionInvalid
                } else if (!forceRefresh) {
                    RefreshOutcome.Refreshed(current.accessToken)
                } else {
                    runBlocking { preferences.clearSession() }
                    RefreshOutcome.SessionInvalid
                }
            }

            val refreshUrl = "${baseUrlOrPlaceholder()}auth/v1/token?grant_type=refresh_token"
            val payloadJson = refreshReqAdapter.toJson(RefreshTokenRequest(current.refreshToken))
            val jsonMediaType = "application/json".toMediaType()

            for (attempt in 0..1) {
                var resp: Response? = null
                try {
                    val req = Request.Builder()
                        .url(refreshUrl)
                        .header("apikey", SupabaseConfig.anonKey)
                        .header("Authorization", "Bearer ${SupabaseConfig.anonKey}")
                        .header("Content-Type", "application/json")
                        .post(payloadJson.toRequestBody(jsonMediaType))
                        .build()
                    resp = refreshHttpClient.newCall(req).execute()
                    val code = resp.code
                    val rawBody = resp.body?.string().orEmpty()
                    resp.close()
                    resp = null

                    if (code in 200..299 && rawBody.isNotBlank()) {
                        val refreshed = runCatching { authSessionAdapter.fromJson(rawBody) }.getOrNull()
                        if (refreshed != null && refreshed.accessToken.isNotBlank()) {
                            runBlocking {
                                preferences.saveSession(
                                    accessToken = refreshed.accessToken,
                                    refreshToken = refreshed.refreshToken.ifBlank { current.refreshToken },
                                    userId = refreshed.user?.id?.takeIf { it.isNotBlank() } ?: current.userId,
                                    email = refreshed.user?.email?.takeIf { it.isNotBlank() } ?: current.email
                                )
                            }
                            return RefreshOutcome.Refreshed(refreshed.accessToken)
                        }
                    }

                    if (JwtTokenUtils.isPermanentRefreshFailure(code, rawBody)) {
                        runBlocking { preferences.clearSession() }
                        return RefreshOutcome.SessionInvalid
                    }

                    if ((code == 429 || code >= 500) && attempt == 0) {
                        Thread.sleep(250L)
                        continue
                    }
                    return RefreshOutcome.TransientFailure
                } catch (_: IOException) {
                    runCatching { resp?.close() }
                    if (attempt == 0) {
                        runCatching { Thread.sleep(250L) }
                        continue
                    }
                    return RefreshOutcome.TransientFailure
                } catch (_: Exception) {
                    runCatching { resp?.close() }
                    return RefreshOutcome.TransientFailure
                }
            }
            return RefreshOutcome.TransientFailure
        }
    }

    suspend fun ensureFreshAccessToken(
        forceRefresh: Boolean = false,
        failedAccessToken: String? = null
    ): String? = withContext(Dispatchers.IO) {
        when (val outcome = ensureFreshTokenBlocking(forceRefresh, failedAccessToken)) {
            is RefreshOutcome.Refreshed -> outcome.accessToken
            is RefreshOutcome.SessionInvalid, is RefreshOutcome.TransientFailure -> null
        }
    }

    private suspend fun tryRefreshAccessToken(failedToken: String? = null): String? =
        ensureFreshAccessToken(forceRefresh = true, failedAccessToken = failedToken)

    private fun resolveContentLength(contentResolver: ContentResolver, uri: Uri): Long {
        if (uri.scheme == "file") {
            val f = uri.path?.let { java.io.File(it) }
            if (f != null && f.exists() && f.length() > 0L) return f.length()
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

    suspend fun checkStorageObjectExists(
        bucket: String,
        objectPath: String,
        allowAnonFallback: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext false
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn && !allowAnonFallback) return@withContext false
        val token = session.accessToken.ifBlank { SupabaseConfig.anonKey }
        val cleanPath = objectPath.trimStart('/')
        val targetUrl = if (StorageCachePolicy.isPrivateBucket(bucket)) {
            "${SupabaseConfig.url}/storage/v1/object/authenticated/$bucket/$cleanPath"
        } else {
            "${SupabaseConfig.url}/storage/v1/object/public/$bucket/$cleanPath"
        }
        runCatching {
            val req = Request.Builder()
                .url(targetUrl)
                .head()
                .apply {
                    if (StorageCachePolicy.isPrivateBucket(bucket)) {
                        header("apikey", SupabaseConfig.anonKey)
                        header("Authorization", "Bearer $token")
                    }
                }
                .build()
            okHttpClient.newCall(req).execute().use { resp -> resp.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun createSignedStorageUrl(
        objectUrl: String,
        expiresInSeconds: Int = 3600
    ): String = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured || !objectUrl.contains("/storage/v1/object/authenticated/")) {
            return@withContext objectUrl
        }
        val (bucket, path) = StorageCachePolicy.parseStorageBucketAndPath(objectUrl, SupabaseConfig.url)
            ?: return@withContext objectUrl
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext objectUrl
        val token = ensureFreshAccessToken(forceRefresh = false) ?: session.accessToken
        if (token.isBlank()) return@withContext objectUrl

        runCatching {
            val payload = JSONObject().put("expiresIn", expiresInSeconds.coerceIn(60, 86_400)).toString()
            val req = Request.Builder()
                .url("${SupabaseConfig.url}/storage/v1/object/sign/$bucket/$path")
                .header("apikey", SupabaseConfig.anonKey)
                .header("Authorization", "Bearer $token")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use objectUrl
                val raw = resp.body?.string().orEmpty()
                val signedRel = JSONObject(raw).optString("signedURL", "")
                if (signedRel.isBlank()) objectUrl
                else if (signedRel.startsWith("http", ignoreCase = true)) signedRel
                else "${SupabaseConfig.url.trimEnd('/')}/storage/v1${if (signedRel.startsWith("/")) signedRel else "/$signedRel"}"
            }
        }.getOrDefault(objectUrl)
    }

    fun getAuthenticatedPlaybackHeadersIfNeeded(url: String): Map<String, String> {
        if (!url.contains("/storage/v1/object/authenticated/", ignoreCase = true)) return emptyMap()
        val session = runBlocking { preferences.getSessionSnapshot() }
        val token = if (session.isLoggedIn) session.accessToken else ""
        if (token.isBlank()) return emptyMap()
        return mapOf(
            "apikey" to SupabaseConfig.anonKey,
            "Authorization" to "Bearer $token"
        )
    }

    suspend fun uploadToStorage(
        contentResolver: ContentResolver,
        fileUri: Uri,
        bucket: String,
        objectPath: String,
        mimeType: String,
        onProgress: (Float) -> Unit,
        allowAnonFallback: Boolean = false,
        cacheControlHeader: String = StorageCachePolicy.defaultCacheControlForBucket(bucket),
        useTusResumable: Boolean = true,
        tusThresholdBytes: Long = StorageCachePolicy.TUS_THRESHOLD_BYTES,
        isRetry: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn && !allowAnonFallback) {
            return@withContext Result.failure(IllegalStateException("Please sign in to upload media."))
        }
        val freshOrCurrent = if (session.isLoggedIn) {
            ensureFreshAccessToken(forceRefresh = false) ?: session.accessToken
        } else {
            session.accessToken
        }
        var authToken = freshOrCurrent.ifBlank { SupabaseConfig.anonKey }
        var tempCopy: java.io.File? = null
        val isPrivateBucket = StorageCachePolicy.isPrivateBucket(bucket)

        try {
            val resolvedLength = resolveContentLength(contentResolver, fileUri)

            val uploadSourceUri: Uri
            val uploadLocalFile: java.io.File?
            val totalBytes: Long
            if (resolvedLength > 0L) {
                uploadSourceUri = fileUri
                totalBytes = resolvedLength
                uploadLocalFile = if (fileUri.scheme.equals("file", ignoreCase = true)) {
                    fileUri.path?.let { java.io.File(it) }?.takeIf { it.exists() && it.length() > 0L }
                } else null
            } else {
                // Unknown-length picker URI: spool to temp file so OkHttp/TUS knows exact Content-Length
                val copied = java.io.File.createTempFile("blade_upload_", ".bin")
                tempCopy = copied
                contentResolver.openInputStream(fileUri)?.use { input ->
                    copied.outputStream().use { out -> input.copyTo(out) }
                } ?: return@withContext Result.failure(IOException("Unable to read selected file"))
                if (copied.length() <= 0L) {
                    return@withContext Result.failure(IOException("Selected media file is empty."))
                }
                uploadSourceUri = Uri.fromFile(copied)
                uploadLocalFile = copied
                totalBytes = copied.length()
            }

            val shouldUseTus = useTusResumable && totalBytes >= tusThresholdBytes && tusThresholdBytes > 0L
            BladeMediaDiagnostics.recordUploadAttempt(isRetry = isRetry, isTus = shouldUseTus)

            if (shouldUseTus) {
                val tusSourceFile = uploadLocalFile ?: run {
                    val copied = java.io.File.createTempFile("blade_tus_", ".bin")
                    tempCopy = copied
                    contentResolver.openInputStream(uploadSourceUri)?.use { input ->
                        copied.outputStream().use { out -> input.copyTo(out) }
                    } ?: return@withContext Result.failure(IOException("Unable to prepare file for resumable upload."))
                    copied
                }
                val tusOutcome = executeTusResumableUpload(
                    file = tusSourceFile,
                    totalBytes = totalBytes,
                    bucket = bucket,
                    objectPath = objectPath,
                    mimeType = mimeType,
                    cacheControlHeader = cacheControlHeader,
                    initialAuthToken = authToken,
                    canRefreshToken = session.refreshToken.isNotBlank(),
                    isPrivateBucket = isPrivateBucket,
                    onTokenUpdated = { authToken = it },
                    onProgress = onProgress
                )
                if (tusOutcome != null) {
                    if (tusOutcome.isSuccess) {
                        BladeMediaDiagnostics.recordUploadSuccess()
                        onProgress(1f)
                        return@withContext Result.success(
                            StorageCachePolicy.buildStorageObjectUrl(SupabaseConfig.url, bucket, objectPath)
                        )
                    } else {
                        BladeMediaDiagnostics.recordUploadFailure()
                        return@withContext tusOutcome
                    }
                }
                // null outcome indicates TUS endpoint is unsupported (404/405/501) -> cleanly fall back to standard upload
            }

            val mediaType = mimeType.toMediaTypeOrNull()

            fun buildUploadBody() = object : RequestBody() {
                override fun contentType(): MediaType? = mediaType
                override fun contentLength(): Long = totalBytes
                override fun writeTo(sink: BufferedSink) {
                    val input = contentResolver.openInputStream(uploadSourceUri)
                        ?: throw IOException("Unable to read selected file")
                    input.use { stream ->
                        val buffer = ByteArray(64 * 1024)
                        var uploaded = 0L
                        var lastReportedPct = -1
                        var read: Int
                        while (stream.read(buffer).also { read = it } != -1) {
                            sink.write(buffer, 0, read)
                            uploaded += read
                            if (totalBytes > 0) {
                                val pct = ((uploaded * 100L) / totalBytes).toInt()
                                if (pct != lastReportedPct || uploaded >= totalBytes) {
                                    lastReportedPct = pct
                                    onProgress((uploaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.96f))
                                }
                            }
                        }
                    }
                }
            }

            val uploadUrl = "${SupabaseConfig.url}/storage/v1/object/$bucket/$objectPath"
            fun executeUpload(token: String): okhttp3.Response {
                val request = Request.Builder()
                    .url(uploadUrl)
                    .header("apikey", SupabaseConfig.anonKey)
                    .header("Authorization", "Bearer $token")
                    .header("Content-Type", mimeType)
                    .header("Cache-Control", cacheControlHeader)
                    .header("x-upsert", "true")
                    .post(buildUploadBody())
                    .build()
                return okHttpClient.newCall(request).execute()
            }

            var response: okhttp3.Response? = null
            var lastNetworkErr: IOException? = null
            for (attempt in 0..1) {
                if (!currentCoroutineContext().isActive) break
                try {
                    val candidate = executeUpload(authToken)
                    if (candidate.code in listOf(502, 503, 504) && attempt == 0) {
                        candidate.close()
                        delay(700L)
                        continue
                    }
                    response = candidate
                    lastNetworkErr = null
                    break
                } catch (io: IOException) {
                    lastNetworkErr = io
                    if (attempt == 0 && currentCoroutineContext().isActive) {
                        delay(700L)
                    }
                }
            }

            if (response == null) {
                BladeMediaDiagnostics.recordUploadFailure()
                return@withContext Result.failure(lastNetworkErr ?: IOException("Network upload interrupted. Please retry."))
            }

            if ((response.code == 401 || response.code == 403) && session.refreshToken.isNotBlank()) {
                val refreshed = tryRefreshAccessToken(authToken)
                if (!refreshed.isNullOrBlank()) {
                    response.close()
                    authToken = refreshed
                    response = executeUpload(authToken)
                }
            }
            if (response.code == 404) {
                response.close()
                // Attempt to create missing bucket (private buckets strictly public=false) then retry once
                val createBucketReq = Request.Builder()
                    .url("${SupabaseConfig.url}/storage/v1/bucket")
                    .header("apikey", SupabaseConfig.anonKey)
                    .header("Authorization", "Bearer $authToken")
                    .post(
                        """{"id":"$bucket","name":"$bucket","public":${!isPrivateBucket}}"""
                            .toRequestBody("application/json".toMediaType())
                    )
                    .build()
                okHttpClient.newCall(createBucketReq).execute().close()
                response = executeUpload(authToken)
            }

            if (!response.isSuccessful) {
                val errBody = response.body?.string() ?: "HTTP ${response.code}"
                val code = response.code
                response.close()
                BladeMediaDiagnostics.recordUploadFailure()
                val hint = if (code == 403) {
                    "Storage upload blocked (HTTP 403). Run the updated supabase/schema.sql in Supabase SQL Editor. Details: $errBody"
                } else {
                    "Storage upload failed ($code): $errBody"
                }
                return@withContext Result.failure(IllegalStateException(hint))
            }
            response.close()
            BladeMediaDiagnostics.recordUploadSuccess()
            onProgress(1f)
            Result.success(StorageCachePolicy.buildStorageObjectUrl(SupabaseConfig.url, bucket, objectPath))
        } catch (e: Exception) {
            BladeMediaDiagnostics.recordUploadFailure()
            Result.failure(e)
        } finally {
            runCatching { tempCopy?.delete() }
        }
    }

    /**
     * Executes Supabase Storage TUS 1.0.0 resumable upload in 6 MB chunks with HEAD offset recovery.
     * Returns null if TUS endpoint is unavailable on server (404/405/501) so caller falls back cleanly.
     */
    private suspend fun executeTusResumableUpload(
        file: java.io.File,
        totalBytes: Long,
        bucket: String,
        objectPath: String,
        mimeType: String,
        cacheControlHeader: String,
        initialAuthToken: String,
        canRefreshToken: Boolean,
        isPrivateBucket: Boolean,
        onTokenUpdated: (String) -> Unit,
        onProgress: (Float) -> Unit
    ): Result<String>? {
        var authToken = initialAuthToken
        val maxAgeSec = StorageCachePolicy.parseMaxAgeSeconds(cacheControlHeader)
        val metadata = StorageCachePolicy.buildTusUploadMetadata(
            bucket = bucket,
            objectPath = objectPath,
            mimeType = mimeType,
            cacheControlSeconds = maxAgeSec
        )
        val createUrl = "${SupabaseConfig.url}/storage/v1/upload/resumable"

        fun createSessionRequest(token: String): Response {
            val req = Request.Builder()
                .url(createUrl)
                .header("apikey", SupabaseConfig.anonKey)
                .header("Authorization", "Bearer $token")
                .header("Tus-Resumable", "1.0.0")
                .header("Upload-Length", totalBytes.toString())
                .header("Upload-Metadata", metadata)
                .header("x-upsert", "true")
                .post(ByteArray(0).toRequestBody(null))
                .build()
            return okHttpClient.newCall(req).execute()
        }

        var createResp = createSessionRequest(authToken)
        if ((createResp.code == 401 || createResp.code == 403) && canRefreshToken) {
            val refreshed = tryRefreshAccessToken(authToken)
            if (!refreshed.isNullOrBlank()) {
                createResp.close()
                authToken = refreshed
                onTokenUpdated(refreshed)
                createResp = createSessionRequest(authToken)
            }
        }
        if (createResp.code == 404) {
            // Check whether bucket is missing vs TUS route missing
            val errTxt = createResp.body?.string().orEmpty()
            createResp.close()
            if (errTxt.contains("bucket", ignoreCase = true)) {
                val createBucketReq = Request.Builder()
                    .url("${SupabaseConfig.url}/storage/v1/bucket")
                    .header("apikey", SupabaseConfig.anonKey)
                    .header("Authorization", "Bearer $authToken")
                    .post(
                        """{"id":"$bucket","name":"$bucket","public":${!isPrivateBucket}}"""
                            .toRequestBody("application/json".toMediaType())
                    )
                    .build()
                okHttpClient.newCall(createBucketReq).execute().close()
                createResp = createSessionRequest(authToken)
            } else {
                return null
            }
        }

        if (createResp.code in setOf(404, 405, 501)) {
            createResp.close()
            return null
        }

        if (!createResp.isSuccessful) {
            val code = createResp.code
            val body = createResp.body?.string().orEmpty()
            createResp.close()
            return Result.failure(IllegalStateException("Resumable upload initialization failed ($code): $body"))
        }

        val rawLocation = createResp.header("Location").orEmpty()
        var offset = createResp.header("Upload-Offset")?.toLongOrNull()?.coerceIn(0L, totalBytes) ?: 0L
        createResp.close()
        if (rawLocation.isBlank()) return null

        val uploadLocation = when {
            rawLocation.startsWith("http", ignoreCase = true) -> rawLocation
            rawLocation.startsWith("/") -> "${SupabaseConfig.url.trimEnd('/')}$rawLocation"
            rawLocation.startsWith("storage/v1/") -> "${SupabaseConfig.url.trimEnd('/')}/$rawLocation"
            else -> "$createUrl/$rawLocation"
        }

        val patchMediaType = "application/offset+octet-stream".toMediaType()
        var consecutiveChunkFailures = 0

        RandomAccessFile(file, "r").use { raf ->
            while (offset < totalBytes) {
                if (!currentCoroutineContext().isActive) {
                    return Result.failure(IOException("Upload cancelled."))
                }
                val chunkLen = min(StorageCachePolicy.TUS_CHUNK_SIZE_BYTES.toLong(), totalBytes - offset).toInt()
                val chunkBytes = ByteArray(chunkLen)
                raf.seek(offset)
                raf.readFully(chunkBytes)

                val patchResult = runCatching {
                    val patchReq = Request.Builder()
                        .url(uploadLocation)
                        .header("apikey", SupabaseConfig.anonKey)
                        .header("Authorization", "Bearer $authToken")
                        .header("Tus-Resumable", "1.0.0")
                        .header("Upload-Offset", offset.toString())
                        .header("Content-Type", "application/offset+octet-stream")
                        .patch(chunkBytes.toRequestBody(patchMediaType))
                        .build()
                    okHttpClient.newCall(patchReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val newOffset = resp.header("Upload-Offset")?.toLongOrNull() ?: (offset + chunkLen)
                            Result.success(newOffset)
                        } else if ((resp.code == 401 || resp.code == 403) && canRefreshToken) {
                            val refreshed = runBlocking { tryRefreshAccessToken(authToken) }
                            if (!refreshed.isNullOrBlank()) {
                                authToken = refreshed
                                onTokenUpdated(refreshed)
                            }
                            Result.failure(IOException("TUS auth/offset retry HTTP ${resp.code}"))
                        } else if (resp.code in setOf(409, 429, 500, 502, 503, 504)) {
                            Result.failure(IOException("Transient TUS HTTP ${resp.code}"))
                        } else {
                            Result.failure(IllegalStateException("TUS chunk upload failed (${resp.code}): ${resp.body?.string().orEmpty()}"))
                        }
                    }
                }.getOrElse { Result.failure(it) }

                if (patchResult.isSuccess) {
                    offset = patchResult.getOrThrow().coerceAtLeast(offset + chunkLen)
                    consecutiveChunkFailures = 0
                    BladeMediaDiagnostics.recordTusChunkUploaded()
                    onProgress((offset.toFloat() / totalBytes.toFloat()).coerceIn(0.02f, 0.98f))
                } else {
                    val err = patchResult.exceptionOrNull()
                    if (err is IllegalStateException) {
                        return Result.failure(err)
                    }
                    consecutiveChunkFailures++
                    if (consecutiveChunkFailures > 3) {
                        return Result.failure(err ?: IOException("Resumable upload interrupted after retries. Please retry."))
                    }
                    delay(500L * consecutiveChunkFailures)
                    // Query authoritative server offset before re-sending chunk
                    val headOffset = runCatching {
                        val headReq = Request.Builder()
                            .url(uploadLocation)
                            .head()
                            .header("apikey", SupabaseConfig.anonKey)
                            .header("Authorization", "Bearer $authToken")
                            .header("Tus-Resumable", "1.0.0")
                            .build()
                        okHttpClient.newCall(headReq).execute().use { hr ->
                            if (hr.isSuccessful) hr.header("Upload-Offset")?.toLongOrNull() else null
                        }
                    }.getOrNull()
                    if (headOffset != null && headOffset in 0L..totalBytes) {
                        offset = headOffset
                    }
                }
            }
        }
        return Result.success(uploadLocation)
    }

    suspend fun deleteStorageObject(objectUrl: String) = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext
        val (bucket, path) = StorageCachePolicy.parseStorageBucketAndPath(objectUrl, SupabaseConfig.url)
            ?: return@withContext
        val session = preferences.getSessionSnapshot()
        val token = session.accessToken.ifBlank { SupabaseConfig.anonKey }
        runCatching {
            val req = Request.Builder()
                .url("${SupabaseConfig.url}/storage/v1/object/$bucket/$path")
                .header("apikey", SupabaseConfig.anonKey)
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            okHttpClient.newCall(req).execute().close()
        }
    }

    private fun resolveDisplayName(contentResolver: ContentResolver, uri: Uri, fallback: String): String {
        val queried = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) cursor.getString(idx) else null
            }
        }.getOrNull()?.trim().orEmpty()
        return queried.ifBlank { fallback.substringAfterLast('/') }.ifBlank { "media" }
    }

    /**
     * Uploads a video file as multipart/form-data (field name: "file") to the
     * Supabase Edge Function `r2-upload`, storing it under `videos/` in Cloudflare R2 (`blade-media`).
     */
    suspend fun uploadVideoToR2EdgeFunction(
        contentResolver: ContentResolver,
        fileUri: Uri,
        fileName: String,
        mimeType: String = "video/mp4",
        onProgress: (Float) -> Unit,
        isRetry: Boolean = false
    ): Result<R2UploadResult> = uploadMediaToR2EdgeFunction(
        contentResolver = contentResolver,
        fileUri = fileUri,
        folder = R2MediaFolder.VIDEOS,
        fileName = fileName,
        mimeType = mimeType,
        onProgress = onProgress,
        isRetry = isRetry
    )

    /**
     * Unified Cloudflare R2 upload via the Supabase Edge Function `r2-upload`.
     * Sends `file` in multipart/form-data along with `folder`, `mediaType`, `fileName`, and `objectKey`.
     */
    suspend fun uploadMediaToR2EdgeFunction(
        contentResolver: ContentResolver,
        fileUri: Uri,
        folder: R2MediaFolder,
        fileName: String,
        mimeType: String,
        onProgress: (Float) -> Unit = {},
        isRetry: Boolean = false
    ): Result<R2UploadResult> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) {
            return@withContext Result.failure(IllegalStateException("Please sign in to upload media."))
        }
        var authToken = (ensureFreshAccessToken(forceRefresh = false) ?: session.accessToken).trim()
        if (authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Your session has expired. Please sign in again."))
        }

        val normalizedMime = mimeType.substringBefore(';').trim().lowercase()
        if (!folder.isMimeAllowed(normalizedMime)) {
            return@withContext Result.failure(
                IllegalArgumentException("Unsupported file type '$normalizedMime' for ${folder.folderName}/ upload.")
            )
        }

        var tempCopy: java.io.File? = null
        try {
            val resolvedLength = resolveContentLength(contentResolver, fileUri)
            val uploadSourceUri: Uri
            val totalBytes: Long
            if (resolvedLength > 0L) {
                uploadSourceUri = fileUri
                totalBytes = resolvedLength
            } else {
                val copied = java.io.File.createTempFile("blade_r2_${folder.mediaType}_", ".tmp")
                tempCopy = copied
                contentResolver.openInputStream(fileUri)?.use { input ->
                    copied.outputStream().use { out -> input.copyTo(out) }
                } ?: return@withContext Result.failure(IOException("Unable to read selected file."))
                if (copied.length() <= 0L) {
                    return@withContext Result.failure(IOException("Selected file is empty."))
                }
                uploadSourceUri = Uri.fromFile(copied)
                totalBytes = copied.length()
            }

            if (totalBytes > folder.maxBytes) {
                val maxMb = (folder.maxBytes / (1024L * 1024L)).coerceAtLeast(1L)
                return@withContext Result.failure(
                    IllegalArgumentException("File is too large for ${folder.folderName}/ (max $maxMb MB).")
                )
            }

            BladeMediaDiagnostics.recordUploadAttempt(isRetry = isRetry, isTus = false)

            val cleanFileName = fileName.substringAfterLast('/').ifBlank { "media" }
            val originalName = resolveDisplayName(contentResolver, fileUri, cleanFileName)
            val scopedObjectKey = if (session.userId.isNotBlank()) {
                "${folder.folderName}/${session.userId}/$cleanFileName"
            } else {
                "${folder.folderName}/$cleanFileName"
            }
            val mediaType = normalizedMime.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
            val edgeFunctionUrl = SupabaseConfig.r2UploadFunctionUrl

            fun buildMediaPartBody() = object : RequestBody() {
                override fun contentType(): MediaType = mediaType
                override fun contentLength(): Long = totalBytes
                override fun writeTo(sink: BufferedSink) {
                    val input = contentResolver.openInputStream(uploadSourceUri)
                        ?: throw IOException("Unable to read selected file.")
                    input.use { stream ->
                        val buffer = ByteArray(64 * 1024)
                        var uploaded = 0L
                        var lastReportedPct = -1
                        var read: Int
                        while (stream.read(buffer).also { read = it } != -1) {
                            sink.write(buffer, 0, read)
                            uploaded += read
                            if (totalBytes > 0L) {
                                val pct = ((uploaded * 100L) / totalBytes).toInt()
                                if (pct != lastReportedPct || uploaded >= totalBytes) {
                                    lastReportedPct = pct
                                    onProgress((uploaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.96f))
                                }
                            }
                        }
                    }
                }
            }

            fun executeEdgeUpload(token: String): Response {
                val multipartBody = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("file", cleanFileName, buildMediaPartBody())
                    .addFormDataPart("folder", folder.folderName)
                    .addFormDataPart("mediaType", folder.mediaType)
                    .addFormDataPart("mimeType", normalizedMime)
                    .addFormDataPart("fileName", cleanFileName)
                    .addFormDataPart("objectKey", scopedObjectKey)
                    .build()
                val request = Request.Builder()
                    .url(edgeFunctionUrl)
                    .header("apikey", SupabaseConfig.anonKey)
                    .header("Authorization", "Bearer $token")
                    .post(multipartBody)
                    .build()
                return okHttpClient.newCall(request).execute()
            }

            var response: Response? = null
            var lastNetworkErr: IOException? = null
            for (attempt in 0..1) {
                if (!currentCoroutineContext().isActive) break
                try {
                    val candidate = executeEdgeUpload(authToken)
                    if (candidate.code in listOf(502, 503, 504) && attempt == 0) {
                        candidate.close()
                        delay(700L)
                        continue
                    }
                    response = candidate
                    lastNetworkErr = null
                    break
                } catch (io: IOException) {
                    lastNetworkErr = io
                    if (attempt == 0 && currentCoroutineContext().isActive) {
                        delay(700L)
                    }
                }
            }

            if (response == null) {
                BladeMediaDiagnostics.recordUploadFailure()
                return@withContext Result.failure(
                    lastNetworkErr ?: IOException("Network upload interrupted while sending media to R2. Please retry.")
                )
            }

            if ((response.code == 401 || response.code == 403) && session.refreshToken.isNotBlank()) {
                val refreshed = tryRefreshAccessToken(authToken)
                if (!refreshed.isNullOrBlank()) {
                    response.close()
                    authToken = refreshed
                    response = executeEdgeUpload(authToken)
                }
            }

            val statusCode = response.code
            val rawResponseBody = response.body?.string().orEmpty()
            response.close()

            if (statusCode !in 200..299) {
                BladeMediaDiagnostics.recordUploadFailure()
                val detail = R2UploadResponseParser.extractErrorMessage(rawResponseBody)
                    .ifBlank { "HTTP $statusCode" }
                val message = when (statusCode) {
                    401, 403 -> "Authentication required for R2 upload (HTTP $statusCode). Please sign in again. Details: $detail"
                    404 -> "Supabase Edge Function 'r2-upload' was not found (HTTP 404). Verify 'r2-upload' is deployed on your Supabase project."
                    413 -> "File is too large for the upload endpoint (HTTP 413)."
                    else -> "R2 ${folder.folderName} upload failed (HTTP $statusCode): $detail"
                }
                return@withContext Result.failure(IllegalStateException(message))
            }

            val parsed = R2UploadResponseParser.parse(
                rawBody = rawResponseBody,
                fallbackFileName = scopedObjectKey,
                publicBaseUrl = SupabaseConfig.r2PublicBaseUrl,
                expectedFolder = folder.folderName,
                fallbackMimeType = normalizedMime,
                fallbackFileSizeBytes = totalBytes
            ).map { res ->
                res.copy(
                    originalFileName = originalName,
                    mimeType = res.mimeType.ifBlank { normalizedMime },
                    fileSizeBytes = if (res.fileSizeBytes > 0L) res.fileSizeBytes else totalBytes,
                    uploadedAt = res.uploadedAt.ifBlank { java.time.Instant.now().toString() },
                    folder = res.folder.ifBlank { folder.folderName }
                )
            }
            if (parsed.isSuccess) {
                BladeMediaDiagnostics.recordUploadSuccess()
                onProgress(1f)
            } else {
                BladeMediaDiagnostics.recordUploadFailure()
            }
            parsed
        } catch (e: Exception) {
            BladeMediaDiagnostics.recordUploadFailure()
            Result.failure(e)
        } finally {
            runCatching { tempCopy?.delete() }
        }
    }
}
