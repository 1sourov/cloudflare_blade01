package com.example.data.repository

import android.content.ContentResolver
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import com.example.core.media.BladeMediaDiagnostics
import com.example.data.local.AppPreferences
import com.example.data.local.FeedReloadState
import com.example.data.local.StoredSession
import com.example.data.model.AdItem
import com.example.data.model.AppSettings
import com.example.data.model.AuthSession
import com.example.data.model.AuthUserDto
import com.example.data.model.BlockUserRequest
import com.example.data.model.CommentItem
import com.example.data.model.ConversationItem
import com.example.data.model.CreateCommentRequest
import com.example.data.model.CreateConversationRequest
import com.example.data.model.CreateMessageLegacyRequest
import com.example.data.model.CreateMessageRequest
import com.example.data.model.CreateMessageWithR2Request
import com.example.data.model.CreateNotificationRequest
import com.example.data.model.CreateReportRequest
import com.example.data.model.CreateVideoBasicR2Request
import com.example.data.model.CreateVideoLegacyRequest
import com.example.data.model.CreateVideoNoR2Request
import com.example.data.model.CreateVideoRequest
import com.example.data.model.FollowerRecord
import com.example.data.model.GiftItem
import com.example.data.model.HashtagItem
import com.example.data.model.IdTokenRequest
import com.example.data.model.LikeRecord
import com.example.data.model.LiveStreamItem
import com.example.data.model.MessageItem
import com.example.data.model.NotificationItem
import com.example.data.model.PersonalizedFeedRpcRequest
import com.example.data.model.PkceTokenRequest
import com.example.data.model.RecordVideoWatchRpcRequest
import com.example.data.model.RecoverPasswordRequest
import com.example.data.model.RefreshTokenRequest
import com.example.data.model.SavedRecord
import com.example.data.model.SignInPasswordRequest
import com.example.data.model.SignInPhonePasswordRequest
import com.example.data.model.SignUpPhoneRequest
import com.example.data.model.SignUpRequest
import com.example.data.model.SoundItem
import com.example.data.model.TransactionItem
import com.example.data.model.UserProfile
import com.example.data.model.UserProfileUpsert
import com.example.data.model.VideoItem
import com.example.data.remote.R2MediaFolder
import com.example.data.remote.R2UploadResult
import com.example.data.remote.RealtimeChatEvent
import com.example.data.remote.RealtimeVideoEvent
import com.example.data.remote.StorageCachePolicy
import com.example.data.remote.SupabaseClient
import com.example.data.remote.SupabaseConfig
import com.example.data.remote.SupabaseSelectColumns
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private data class SupabaseErrorPayload(
    @Json(name = "error_code") val errorCode: String? = null,
    val code: String? = null,
    val msg: String? = null,
    @Json(name = "error_description") val errorDescription: String? = null,
    val message: String? = null,
    val error: String? = null,
    val hint: String? = null
)

data class FeedBatchResult(
    val videos: List<VideoItem>,
    val rawFetchedCount: Int
)

object AuthInputValidator {
    private val emailRegex = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    private val e164PhoneRegex = Regex("^\\+[1-9][0-9]{7,14}$")

    fun isValidEmail(raw: String): Boolean = emailRegex.matches(raw.trim())

    fun normalizePhone(raw: String): String {
        val stripped = raw.trim().replace(Regex("[\\s\\-().]"), "")
        if (stripped.isEmpty()) return ""
        val withPlus = when {
            stripped.startsWith("00") -> "+${stripped.drop(2)}"
            stripped.startsWith("+") -> stripped
            else -> "+$stripped"
        }
        return "+" + withPlus.drop(1).filter { it.isDigit() }
    }

    fun isValidPhone(raw: String): Boolean = e164PhoneRegex.matches(normalizePhone(raw))
}

class BladeRepository(
    private val preferences: AppPreferences,
    private val client: SupabaseClient,
    private val isOnlineFlow: StateFlow<Boolean> = MutableStateFlow(true),
    private val onPrefetchVideo: (String) -> Unit = {}
) {
    companion object {
        const val MIN_FEED_PAGE_SIZE = 5
        const val DEFAULT_FEED_PAGE_SIZE = 8
        const val MAX_FEED_PAGE_SIZE = 10
        const val DEFAULT_USER_STATE_CACHE_TTL_MS = 45_000L
        const val DEFAULT_APP_SETTINGS_CACHE_TTL_MS = 60_000L

        fun clampFeedBatchSize(requested: Int = DEFAULT_FEED_PAGE_SIZE): Int =
            requested.coerceIn(MIN_FEED_PAGE_SIZE, MAX_FEED_PAGE_SIZE)

        fun resolveStorageBucketForPrivacy(privacy: String): String =
            if (privacy.trim().equals("private", ignoreCase = true)) {
                "private-videos"
            } else {
                "videos"
            }

        internal fun validSoundUuidOrNull(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            return runCatching { UUID.fromString(trimmed).toString() }.getOrNull()
        }

        private val errorPayloadAdapter by lazy {
            Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
                .adapter(SupabaseErrorPayload::class.java)
        }

        private fun String?.cleanNonNull(): String =
            this?.trim()?.takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()

        internal fun extractErrorDetails(raw: String?): Pair<String, String> {
            if (raw.isNullOrBlank()) return "" to ""
            return try {
                val payload = errorPayloadAdapter.fromJson(raw) ?: return "" to ""
                val code = payload.errorCode.cleanNonNull()
                    .ifBlank { payload.code.cleanNonNull() }
                val msg = payload.msg.cleanNonNull()
                    .ifBlank { payload.errorDescription.cleanNonNull() }
                    .ifBlank { payload.message.cleanNonNull() }
                    .ifBlank { payload.error.cleanNonNull() }
                val hint = payload.hint.cleanNonNull()
                val combined = listOf(msg, hint).filter { it.isNotBlank() }.joinToString(" — ")
                code to combined
            } catch (_: Exception) {
                "" to ""
            }
        }

        internal fun isMissingColumnSchemaError(rawError: String?, httpCode: Int?): Boolean {
            if (httpCode != null && httpCode != 400 && httpCode != 404) return false
            val lower = rawError.orEmpty().lowercase()
            return lower.contains("pgrst204") ||
                lower.contains("schema cache") ||
                (lower.contains("could not find") && lower.contains("column"))
        }

        internal fun reconcileNotificationsWithSeen(
            notifications: List<NotificationItem>,
            seenIds: Set<String>
        ): Pair<List<NotificationItem>, List<String>> {
            val staleIds = notifications.filter { !it.isRead && it.id in seenIds }.map { it.id }
            val normalized = notifications.map { if (it.id in seenIds) it.copy(isRead = true) else it }
            return normalized to staleIds
        }

        internal fun partitionUnreadMessagesWithSeen(
            unreadRows: List<MessageItem>,
            seenMsgIds: Set<String>
        ): Pair<List<MessageItem>, Map<String, List<MessageItem>>> {
            val genuinelyUnread = unreadRows.filter { it.id !in seenMsgIds }
            val staleByConv = unreadRows
                .filter { it.id in seenMsgIds }
                .groupBy { it.conversationId }
            return genuinelyUnread to staleByConv
        }
    }

    private data class TimedCacheEntry<T>(
        val value: T,
        val fetchedAtMs: Long
    ) {
        fun isFresh(nowMs: Long, ttlMs: Long): Boolean = (nowMs - fetchedAtMs) in 0L..ttlMs
    }

    val isOnline: StateFlow<Boolean> = isOnlineFlow
    val isDarkMode: Flow<Boolean> = preferences.isDarkMode
    val languageCode: Flow<String> = preferences.languageCode
    val sessionFlow: Flow<StoredSession> = preferences.sessionFlow
    val appSettingsFlow: Flow<AppSettings> = preferences.appSettingsFlow
    val userSettingsFlow: Flow<com.example.data.local.UserSettingsPrefs> = preferences.userSettingsFlow

    private val _commentCountOverrides = MutableStateFlow<Map<String, Int>>(emptyMap())
    val commentCountOverrides: StateFlow<Map<String, Int>> = _commentCountOverrides.asStateFlow()

    private val userProfileCache = ConcurrentHashMap<String, TimedCacheEntry<UserProfile>>()
    private val blockedIdsCache = ConcurrentHashMap<String, TimedCacheEntry<Set<String>>>()
    private val followingIdsCache = ConcurrentHashMap<String, TimedCacheEntry<Set<String>>>()
    private val likedIdsCache = ConcurrentHashMap<String, TimedCacheEntry<Set<String>>>()
    private val savedIdsCache = ConcurrentHashMap<String, TimedCacheEntry<Set<String>>>()

    @Volatile
    private var appSettingsCache: TimedCacheEntry<AppSettings>? = null

    fun clearSessionCaches() {
        userProfileCache.clear()
        blockedIdsCache.clear()
        followingIdsCache.clear()
        likedIdsCache.clear()
        savedIdsCache.clear()
        appSettingsCache = null
    }

    private suspend fun getCachedBlockedIds(userId: String): Set<String> {
        if (userId.isBlank()) return emptySet()
        val now = System.currentTimeMillis()
        blockedIdsCache[userId]?.takeIf { it.isFresh(now, DEFAULT_USER_STATE_CACHE_TTL_MS) }?.let {
            return it.value
        }
        val fetched = runCatching {
            client.restApi.getBlockedUsers("eq.$userId").map { it.blockedId }.toSet()
        }
        return fetched.getOrNull()?.also {
            blockedIdsCache[userId] = TimedCacheEntry(it, System.currentTimeMillis())
        } ?: blockedIdsCache[userId]?.value ?: emptySet()
    }

    private suspend fun getCachedFollowingIds(userId: String): Set<String> {
        if (userId.isBlank()) return emptySet()
        val now = System.currentTimeMillis()
        followingIdsCache[userId]?.takeIf { it.isFresh(now, DEFAULT_USER_STATE_CACHE_TTL_MS) }?.let {
            return it.value
        }
        val fetched = runCatching {
            client.restApi.getFollowingIds("eq.$userId").map { it.followingId }.toSet()
        }
        return fetched.getOrNull()?.also {
            followingIdsCache[userId] = TimedCacheEntry(it, System.currentTimeMillis())
        } ?: followingIdsCache[userId]?.value ?: emptySet()
    }

    private suspend fun getCachedLikedIds(userId: String): Set<String> {
        if (userId.isBlank()) return emptySet()
        val now = System.currentTimeMillis()
        likedIdsCache[userId]?.takeIf { it.isFresh(now, DEFAULT_USER_STATE_CACHE_TTL_MS) }?.let {
            return it.value
        }
        val fetched = runCatching {
            client.restApi.getLikesForUser("eq.$userId").map { it.videoId }.toSet()
        }
        return fetched.getOrNull()?.also {
            likedIdsCache[userId] = TimedCacheEntry(it, System.currentTimeMillis())
        } ?: likedIdsCache[userId]?.value ?: emptySet()
    }

    private suspend fun getCachedSavedIds(userId: String): Set<String> {
        if (userId.isBlank()) return emptySet()
        val now = System.currentTimeMillis()
        savedIdsCache[userId]?.takeIf { it.isFresh(now, DEFAULT_USER_STATE_CACHE_TTL_MS) }?.let {
            return it.value
        }
        val fetched = runCatching {
            client.restApi.getSavedForUser("eq.$userId").map { it.videoId }.toSet()
        }
        return fetched.getOrNull()?.also {
            savedIdsCache[userId] = TimedCacheEntry(it, System.currentTimeMillis())
        } ?: savedIdsCache[userId]?.value ?: emptySet()
    }

    private suspend fun resolveOwnerMediaUrlsIfPrivate(
        videos: List<VideoItem>,
        viewerUserId: String
    ): List<VideoItem> {
        if (videos.isEmpty() || viewerUserId.isBlank()) return videos
        return videos.map { video ->
            if (video.userId != viewerUserId) return@map video
            val needsSignedVideo = video.videoUrl.contains("/storage/v1/object/authenticated/", ignoreCase = true)
            val needsSignedThumb = video.thumbnailUrl.contains("/storage/v1/object/authenticated/", ignoreCase = true)
            if (!needsSignedVideo && !needsSignedThumb) return@map video
            val resolvedVideo = if (needsSignedVideo) client.createSignedStorageUrl(video.videoUrl) else video.videoUrl
            val resolvedThumb = when {
                video.thumbnailUrl.isBlank() -> ""
                video.thumbnailUrl == video.videoUrl -> resolvedVideo
                needsSignedThumb -> client.createSignedStorageUrl(video.thumbnailUrl)
                else -> video.thumbnailUrl
            }
            video.copy(videoUrl = resolvedVideo, thumbnailUrl = resolvedThumb)
        }
    }

    fun publishCommentCountOverride(videoId: String, count: Int) {
        if (videoId.isBlank()) return
        val safeCount = count.coerceAtLeast(0)
        _commentCountOverrides.update { current ->
            if (current[videoId] == safeCount) current else current + (videoId to safeCount)
        }
    }

    // Database trigger trg_comments_sync_video_count keeps videos.comments_count synchronized;
    // avoid scanning comments per feed page and only apply in-session authoritative overrides.
    internal fun hydrateActualCommentCounts(videos: List<VideoItem>): List<VideoItem> {
        if (videos.isEmpty()) return videos
        val overrides = _commentCountOverrides.value
        if (overrides.isEmpty()) return videos
        return videos.map { video ->
            val override = overrides[video.id]
            if (override != null && override != video.commentsCount) {
                video.copy(commentsCount = override)
            } else {
                video
            }
        }
    }

    fun prefetchVideos(urls: List<String>) {
        if (!isOnlineFlow.value) return
        urls.forEach { url ->
            if (url.isNotBlank()) onPrefetchVideo(url)
        }
    }

    suspend fun setDarkMode(enabled: Boolean) = preferences.setDarkMode(enabled)
    suspend fun setLanguageCode(code: String) = preferences.setLanguageCode(code)
    suspend fun updateUserSettings(
        transform: (com.example.data.local.UserSettingsPrefs) -> com.example.data.local.UserSettingsPrefs
    ) {
        val current = preferences.getUserSettingsSnapshot()
        preferences.saveUserSettings(transform(current))
    }

    suspend fun clearWatchHistory() = withContext(Dispatchers.IO) {
        preferences.clearWatchHistory()
        if (SupabaseConfig.isConfigured && preferences.getSessionSnapshot().isLoggedIn) {
            runCatching { client.restApi.clearUserFeedHistory() }
        }
    }

    fun isSupabaseConfigured(): Boolean = SupabaseConfig.isConfigured

    private fun readHttpErrorBody(e: HttpException): String? =
        runCatching { e.response()?.errorBody()?.string() }.getOrNull()

    private fun format404Message(code: String, detail: String, raw: String?): String {
        val lower = "$detail ${raw.orEmpty()}".lowercase()
        return when {
            code == "PGRST205" || lower.contains("could not find the table") || lower.contains("does not exist") ->
                "Database tables not found (HTTP 404). Open Supabase SQL Editor and run supabase/schema.sql."
            code == "PGRST202" || lower.contains("could not find the function") ->
                "Supabase RPC function missing (HTTP 404). Open Supabase SQL Editor and run supabase/schema.sql."
            code == "PGRST204" || (lower.contains("schema cache") && lower.contains("column")) ->
                "Database schema is out of date. Open Supabase SQL Editor and run the updated supabase/schema.sql."
            code == "PGRST200" || lower.contains("could not find a relationship") ->
                "Supabase table relationships need setup (HTTP 404). Run supabase/schema.sql in Supabase SQL Editor."
            lower.contains("bucket not found") ->
                "Supabase Storage bucket missing (HTTP 404). Run supabase/schema.sql to create 'videos' and 'avatars' buckets."
            else ->
                "Supabase endpoint returned HTTP 404. Verify SUPABASE_URL in Secrets is https://<project-ref>.supabase.co and run supabase/schema.sql."
        }
    }

    private fun parseSupabaseError(raw: String?, fallback: String, httpCode: Int? = null): String {
        val (code, detail) = extractErrorDetails(raw)
        if (httpCode == 404 || code == "PGRST205" || code == "PGRST202") {
            return format404Message(code, detail, raw)
        }
        val lower = "$code $detail".lowercase()
        if (code == "email_not_confirmed" || lower.contains("email not confirmed")) {
            return "Email confirmation is enabled in Supabase. Turn OFF 'Confirm email' in Supabase -> Authentication -> Providers -> Email."
        }
        if (code == "phone_not_confirmed" || lower.contains("phone not confirmed")) {
            return "Phone confirmation is enabled in Supabase. Run the updated supabase/schema.sql or turn off Phone confirmation in Supabase Auth."
        }
        if (code == "phone_provider_disabled" || lower.contains("phone logins are disabled")) {
            return "Phone sign-in is disabled in Supabase Auth settings. Enable the Phone provider in Supabase -> Authentication -> Providers -> Phone."
        }
        if (code == "invalid_credentials" || lower.contains("invalid login credentials")) {
            return "Invalid credentials. If you haven't registered yet, tap Create Account below."
        }
        return detail.ifBlank { fallback }
    }

    private fun friendlyException(e: Throwable, rawOverride: String? = null): Throwable {
        if (!isOnlineFlow.value || e is IOException) {
            return IllegalStateException("Internet Connection Failed", e)
        }
        if (e is HttpException) {
            val httpCode = e.code()
            val raw = rawOverride ?: readHttpErrorBody(e)
            val (pgCode, detail) = extractErrorDetails(raw)
            val message = when (httpCode) {
                404 -> format404Message(pgCode, detail, raw)
                401 -> if (
                    detail.contains("jwt", ignoreCase = true) ||
                    pgCode.equals("PGRST301", ignoreCase = true) ||
                    detail.contains("expired", ignoreCase = true)
                ) {
                    "Your session expired. Please sign in again."
                } else {
                    detail.ifBlank { "Session expired or invalid key. Please sign in again." }
                }
                403 -> detail.ifBlank { "Permission denied by Supabase security policy (HTTP 403)." }
                else -> detail.ifBlank { "Supabase request failed (HTTP $httpCode)." }
            }
            return IllegalStateException(message, e)
        }
        return e
    }

    private suspend fun saveAndHydrateProfile(
        session: AuthSession,
        displayNameHint: String? = null,
        phoneHint: String? = null
    ): Result<UserProfile> {
        val uid = session.user?.id ?: return Result.failure(IllegalStateException("Missing user ID"))
        val cleanEmail = session.user.email?.trim()?.lowercase().orEmpty()
        val cleanPhone = session.user.phone?.trim().orEmpty().ifBlank { phoneHint?.trim().orEmpty() }
        val metadataDisplayName = session.user.userMetadata
            ?.let { meta ->
                listOf("display_name", "full_name", "name")
                    .firstNotNullOfOrNull { key -> (meta[key] as? String)?.trim()?.takeIf { it.isNotBlank() } }
            }.orEmpty()
        val resolvedHintName = displayNameHint?.trim()?.takeIf { it.isNotBlank() } ?: metadataDisplayName
        preferences.saveSession(
            accessToken = session.accessToken,
            refreshToken = session.refreshToken,
            userId = uid,
            email = cleanEmail.ifBlank { cleanPhone }
        )
        val existing = runCatching { client.restApi.getUserById("eq.$uid") }.getOrDefault(emptyList())
        if (existing.isNotEmpty()) {
            var current = existing.first()
            if (current.isBlocked) {
                preferences.clearSession()
                return Result.failure(IllegalStateException("Your account has been suspended by an administrator."))
            }
            val patchUpdates = mutableMapOf<String, Any>()
            if (cleanEmail.isNotBlank() && current.email.isNullOrBlank()) {
                patchUpdates["email"] = cleanEmail
                current = current.copy(email = cleanEmail)
            }
            if (cleanPhone.isNotBlank() && current.phone.isNullOrBlank()) {
                patchUpdates["phone"] = cleanPhone
                current = current.copy(phone = cleanPhone)
            }
            if (current.displayName.isBlank() && resolvedHintName.isNotBlank()) {
                patchUpdates["display_name"] = resolvedHintName
                current = current.copy(displayName = resolvedHintName)
            }
            if (patchUpdates.isNotEmpty()) {
                runCatching { client.restApi.updateUserProfile("eq.$uid", patchUpdates) }
            }
            return Result.success(current)
        }
        val cleanName = resolvedHintName.ifBlank {
            cleanEmail.substringBefore("@").ifBlank { cleanPhone }.ifBlank { "Creator" }
        }
        val baseHandle = cleanName
            .lowercase()
            .replace(Regex("[^a-z0-9]"), "")
            .ifBlank { cleanEmail.substringBefore("@").lowercase().replace(Regex("[^a-z0-9]"), "") }
            .ifBlank { cleanPhone.filter { it.isDigit() }.takeLast(6) }
            .ifBlank { "blade" }
        val internalHandle = "${baseHandle}_${uid.take(6)}"
        val upsert = UserProfileUpsert(
            id = uid,
            username = internalHandle,
            displayName = cleanName,
            email = cleanEmail.ifBlank { null },
            phone = cleanPhone.ifBlank { null }
        )
        val created = try {
            client.restApi.upsertUserProfile(upsert)
        } catch (e: HttpException) {
            val raw = readHttpErrorBody(e)
            if (e.code() == 409) {
                val uniqueHandle = "${baseHandle}_${uid.take(8)}"
                client.restApi.upsertUserProfile(upsert.copy(username = uniqueHandle))
            } else {
                throw IllegalStateException(
                    parseSupabaseError(raw, "Unable to create user profile.", e.code()),
                    e
                )
            }
        }
        val resolvedProfile = created.firstOrNull() ?: UserProfile(
            id = uid,
            username = internalHandle,
            displayName = cleanName,
            email = cleanEmail.ifBlank { null },
            phone = cleanPhone.ifBlank { null }
        )
        return Result.success(resolvedProfile)
    }

    // =========================================================================
    // AUTHENTICATION
    // =========================================================================
    suspend fun signInWithEmail(email: String, password: String): Result<UserProfile> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        val cleanEmail = email.trim().lowercase()
        try {
            val resp = client.authApi.signInWithPassword(SignInPasswordRequest(cleanEmail, password))
            if (!resp.isSuccessful || resp.body() == null) {
                return@withContext Result.failure(
                    IllegalStateException(
                        parseSupabaseError(resp.errorBody()?.string(), "Invalid email or password.", resp.code())
                    )
                )
            }
            saveAndHydrateProfile(resp.body()!!)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun signUpWithEmail(
        name: String,
        email: String,
        password: String
    ): Result<UserProfile> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        val settings = fetchAppSettings()
        if (!settings.allowRegistrations) {
            return@withContext Result.failure(
                IllegalStateException("New account registrations are temporarily paused by an administrator.")
            )
        }
        val cleanName = name.trim()
        val cleanEmail = email.trim().lowercase()
        val alreadyRegisteredMessage =
            "An account with this email address is already registered. Please sign in instead."

        try {
            val existingUsers = runCatching {
                client.restApi.getUsersByEmail(emailFilter = "ilike.$cleanEmail", limit = 10)
            }.getOrDefault(emptyList())
            if (existingUsers.any { it.email?.trim()?.equals(cleanEmail, ignoreCase = true) == true }) {
                return@withContext Result.failure(IllegalStateException(alreadyRegisteredMessage))
            }

            val resp = client.authApi.signUp(
                SignUpRequest(
                    email = cleanEmail,
                    password = password,
                    data = mapOf(
                        "display_name" to cleanName,
                        "full_name" to cleanName
                    )
                )
            )
            if (!resp.isSuccessful || resp.body() == null) {
                val errRaw = resp.errorBody()?.string()
                val (errCode, errDetail) = extractErrorDetails(errRaw)
                val lowerDetail = errDetail.lowercase()
                val alreadyExists = errCode == "user_already_exists" ||
                    errCode == "email_exists" ||
                    lowerDetail.contains("already registered") ||
                    lowerDetail.contains("already exists")
                if (alreadyExists) {
                    return@withContext Result.failure(IllegalStateException(alreadyRegisteredMessage))
                }
                return@withContext Result.failure(
                    IllegalStateException(
                        parseSupabaseError(errRaw, "Unable to create account.", resp.code())
                    )
                )
            }

            val body = resp.body()!!
            if (body.accessToken.isBlank() && body.user?.identities != null && body.user.identities.isEmpty()) {
                return@withContext Result.failure(IllegalStateException(alreadyRegisteredMessage))
            }

            if (body.accessToken.isNotBlank()) {
                return@withContext saveAndHydrateProfile(
                    body,
                    displayNameHint = cleanName
                )
            }

            // Email verification is off: immediately sign in so newly registered user enters the app
            val loginResp = client.authApi.signInWithPassword(SignInPasswordRequest(cleanEmail, password))
            if (loginResp.isSuccessful && loginResp.body() != null && loginResp.body()!!.accessToken.isNotBlank()) {
                return@withContext saveAndHydrateProfile(
                    loginResp.body()!!,
                    displayNameHint = cleanName
                )
            }
            val errMsg = parseSupabaseError(
                loginResp.errorBody()?.string(),
                "Turn off 'Confirm email' in Supabase Auth -> Providers -> Email to allow instant sign-up.",
                loginResp.code()
            )
            Result.failure(IllegalStateException(errMsg))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun signInWithPhone(phone: String, password: String): Result<UserProfile> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        val normalizedPhone = AuthInputValidator.normalizePhone(phone)
        try {
            val resp = client.authApi.signInWithPhonePassword(SignInPhonePasswordRequest(normalizedPhone, password))
            if (!resp.isSuccessful || resp.body() == null) {
                return@withContext Result.failure(
                    IllegalStateException(
                        parseSupabaseError(resp.errorBody()?.string(), "Invalid phone number or password.", resp.code())
                    )
                )
            }
            saveAndHydrateProfile(resp.body()!!, phoneHint = normalizedPhone)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun signUpWithPhone(
        name: String,
        phone: String,
        password: String
    ): Result<UserProfile> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        val settings = fetchAppSettings()
        if (!settings.allowRegistrations) {
            return@withContext Result.failure(
                IllegalStateException("New account registrations are temporarily paused by an administrator.")
            )
        }
        val cleanName = name.trim()
        val normalizedPhone = AuthInputValidator.normalizePhone(phone)
        val alreadyRegisteredMessage =
            "An account with this phone number is already registered. Please sign in instead."

        try {
            val existingUsers = runCatching {
                client.restApi.getUsersByPhone(phoneFilter = "eq.$normalizedPhone", limit = 10)
            }.getOrDefault(emptyList())
            if (existingUsers.any { it.phone?.trim() == normalizedPhone }) {
                return@withContext Result.failure(IllegalStateException(alreadyRegisteredMessage))
            }

            val resp = client.authApi.signUpWithPhone(
                SignUpPhoneRequest(
                    phone = normalizedPhone,
                    password = password,
                    data = mapOf(
                        "display_name" to cleanName,
                        "full_name" to cleanName
                    )
                )
            )
            if (!resp.isSuccessful || resp.body() == null) {
                val errRaw = resp.errorBody()?.string()
                val (errCode, errDetail) = extractErrorDetails(errRaw)
                val lowerDetail = errDetail.lowercase()
                val alreadyExists = errCode == "user_already_exists" ||
                    errCode == "phone_exists" ||
                    lowerDetail.contains("already registered") ||
                    lowerDetail.contains("already exists")
                if (alreadyExists) {
                    return@withContext Result.failure(IllegalStateException(alreadyRegisteredMessage))
                }
                return@withContext Result.failure(
                    IllegalStateException(
                        parseSupabaseError(errRaw, "Unable to create account.", resp.code())
                    )
                )
            }

            val body = resp.body()!!
            if (body.accessToken.isBlank() && body.user?.identities != null && body.user.identities.isEmpty()) {
                return@withContext Result.failure(IllegalStateException(alreadyRegisteredMessage))
            }

            if (body.accessToken.isNotBlank()) {
                return@withContext saveAndHydrateProfile(
                    body,
                    displayNameHint = cleanName,
                    phoneHint = normalizedPhone
                )
            }

            val loginResp = client.authApi.signInWithPhonePassword(SignInPhonePasswordRequest(normalizedPhone, password))
            if (loginResp.isSuccessful && loginResp.body() != null && loginResp.body()!!.accessToken.isNotBlank()) {
                return@withContext saveAndHydrateProfile(
                    loginResp.body()!!,
                    displayNameHint = cleanName,
                    phoneHint = normalizedPhone
                )
            }
            val errMsg = parseSupabaseError(
                loginResp.errorBody()?.string(),
                "Turn off Phone confirmation in Supabase Auth -> Providers -> Phone (or run updated supabase/schema.sql) for instant phone sign-up.",
                loginResp.code()
            )
            Result.failure(IllegalStateException(errMsg))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun signInWithGoogleIdToken(idToken: String): Result<UserProfile> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        try {
            val resp = client.authApi.signInWithIdToken(IdTokenRequest(idToken = idToken))
            if (!resp.isSuccessful || resp.body() == null) {
                return@withContext Result.failure(
                    IllegalStateException(
                        parseSupabaseError(resp.errorBody()?.string(), "Google sign-in failed.", resp.code())
                    )
                )
            }
            saveAndHydrateProfile(resp.body()!!)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun prepareGoogleBrowserOAuthUrl(): Result<String> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        val verifierBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val codeVerifier = Base64.encodeToString(
            verifierBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        preferences.savePendingOAuthVerifier(codeVerifier)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        val codeChallenge = Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val redirectTo = Uri.encode("com.aistudio.blade.kxmqpz://auth-callback")
        val authorizeUrl =
            "${SupabaseConfig.url}/auth/v1/authorize?provider=google" +
                "&redirect_to=$redirectTo" +
                "&code_challenge=${Uri.encode(codeChallenge)}" +
                "&code_challenge_method=s256"
        Result.success(authorizeUrl)
    }

    suspend fun completeOAuthCallbackUri(uri: Uri): Result<UserProfile> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        try {
            val fragmentParams = parseQueryString(uri.encodedFragment)
            val errDesc = uri.getQueryParameter("error_description")
                ?: fragmentParams["error_description"]
                ?: uri.getQueryParameter("error")
                ?: fragmentParams["error"]
            if (!errDesc.isNullOrBlank()) {
                return@withContext Result.failure(IllegalStateException(errDesc.replace('+', ' ')))
            }

            val authCode = uri.getQueryParameter("code") ?: fragmentParams["code"]
            if (!authCode.isNullOrBlank()) {
                val verifier = preferences.consumePendingOAuthVerifier()
                if (verifier.isBlank()) {
                    return@withContext Result.failure(
                        IllegalStateException("Google sign-in session expired. Please try again.")
                    )
                }
                val resp = client.authApi.exchangePkceCode(
                    PkceTokenRequest(authCode = authCode, codeVerifier = verifier)
                )
                if (!resp.isSuccessful || resp.body() == null) {
                    return@withContext Result.failure(
                        IllegalStateException(
                            parseSupabaseError(resp.errorBody()?.string(), "Google sign-in failed.", resp.code())
                        )
                    )
                }
                return@withContext saveAndHydrateProfile(resp.body()!!)
            }

            val accessToken = fragmentParams["access_token"] ?: uri.getQueryParameter("access_token")
            val refreshToken = fragmentParams["refresh_token"] ?: uri.getQueryParameter("refresh_token").orEmpty()
            val expiresIn = (fragmentParams["expires_in"] ?: uri.getQueryParameter("expires_in"))
                ?.toLongOrNull() ?: 3600L

            if (!accessToken.isNullOrBlank()) {
                val userResp = client.authApi.getAuthUser("Bearer $accessToken")
                val authUser = if (userResp.isSuccessful) userResp.body() else null
                if (authUser == null) {
                    return@withContext Result.failure(IllegalStateException("Could not verify Google account session."))
                }
                return@withContext saveAndHydrateProfile(
                    AuthSession(
                        accessToken = accessToken,
                        refreshToken = refreshToken,
                        expiresIn = expiresIn,
                        user = authUser
                    )
                )
            }

            Result.failure(IllegalStateException("Google sign-in did not return an authorization token."))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    private fun parseQueryString(encoded: String?): Map<String, String> {
        if (encoded.isNullOrBlank()) return emptyMap()
        val map = mutableMapOf<String, String>()
        encoded.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault(pair.substring(0, idx))
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault(pair.substring(idx + 1))
                map[k] = v
            }
        }
        return map
    }

    suspend fun sendPasswordReset(email: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        try {
            val resp = client.authApi.recoverPassword(RecoverPasswordRequest(email.trim()))
            if (!resp.isSuccessful) {
                return@withContext Result.failure(
                    IllegalStateException(
                        parseSupabaseError(resp.errorBody()?.string(), "Could not send reset email.", resp.code())
                    )
                )
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun restoreCurrentUser(): UserProfile? = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext null
        val initialSession = preferences.getSessionSnapshot()
        if (!initialSession.isLoggedIn) return@withContext null

        // Proactively renew an expired/expiring JWT via single-flight refresh before querying user profile
        client.ensureFreshAccessToken(forceRefresh = false)
        val activeSession = preferences.getSessionSnapshot()
        if (!activeSession.isLoggedIn) return@withContext null

        try {
            val list = client.restApi.getUserById("eq.${activeSession.userId}")
            if (list.isNotEmpty()) {
                val user = list.first()
                if (user.isBlocked) {
                    preferences.clearSession()
                    return@withContext null
                }
                return@withContext user
            }
        } catch (e: Exception) {
            val refreshed = client.ensureFreshAccessToken(
                forceRefresh = true,
                failedAccessToken = activeSession.accessToken
            )
            if (!refreshed.isNullOrBlank()) {
                val retried = runCatching { client.restApi.getUserById("eq.${activeSession.userId}") }.getOrNull()
                val user = retried?.firstOrNull()
                if (user != null) {
                    if (user.isBlocked) {
                        preferences.clearSession()
                        return@withContext null
                    }
                    return@withContext user
                }
            }
        }
        null
    }

    suspend fun getStoredSessionSnapshot(): StoredSession = preferences.getSessionSnapshot()

    suspend fun refreshSessionAndProfileOnForeground(
        currentProfile: UserProfile?
    ): Pair<UserProfile?, Boolean> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext (currentProfile to (currentProfile != null))
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext (null to false)

        client.ensureFreshAccessToken(forceRefresh = false)
        val postRefreshSession = preferences.getSessionSnapshot()
        if (!postRefreshSession.isLoggedIn) {
            return@withContext (null to false)
        }

        val fetched = runCatching {
            client.restApi.getUserById("eq.${postRefreshSession.userId}").firstOrNull()
        }.getOrNull()
        if (fetched != null) {
            if (fetched.isBlocked) {
                preferences.clearSession()
                return@withContext (null to false)
            }
            return@withContext (fetched to true)
        }
        // Transient network issue while session is still stored: preserve active user instead of forcing logout
        return@withContext (currentProfile to true)
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        runCatching { client.authApi.signOut() }
        clearSessionCaches()
        preferences.clearSession()
    }

    // =========================================================================
    // FEED & RECOMMENDATION ENGINE
    // =========================================================================
    suspend fun getFeedReloadState(): FeedReloadState = preferences.getFeedReloadState()

    suspend fun updateFeedReloadState(
        forYou: Boolean,
        newlySurfacedIds: List<String>,
        incrementCycle: Boolean,
        nextOffset: Int
    ): FeedReloadState = preferences.updateFeedReloadState(
        forYou = forYou,
        newlySurfacedIds = newlySurfacedIds,
        incrementCycle = incrementCycle,
        nextOffset = nextOffset
    )

    private fun validUuidOrNull(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return runCatching { UUID.fromString(trimmed).toString() }.getOrNull()
    }

    private suspend fun fetchPersonalizedFeedFromServer(
        forYou: Boolean,
        limit: Int,
        anchorVideoId: String?,
        excludeIds: Set<String>,
        recentRelatedCount: Int
    ): List<VideoItem>? {
        val batchLimit = clampFeedBatchSize(limit)
        val req = PersonalizedFeedRpcRequest(
            feedType = if (forYou) "for_you" else "following",
            limit = batchLimit,
            anchorVideoId = validUuidOrNull(anchorVideoId),
            excludeIds = excludeIds.mapNotNull(::validUuidOrNull),
            recentRelatedCount = recentRelatedCount.coerceAtLeast(0)
        )
        return try {
            client.restApi.getPersonalizedFeedVideos(req, select = SupabaseSelectColumns.FEED_VIDEO_SELECT)
        } catch (e: HttpException) {
            when (e.code()) {
                404 -> null // RPC not yet deployed on target Supabase DB -> caller uses legacy fallback
                400 -> runCatching {
                    client.restApi.getPersonalizedFeedVideos(req, select = null)
                }.getOrNull()
                else -> throw e
            }
        }
    }

    suspend fun fetchFeed(
        forYou: Boolean,
        offset: Int = 0,
        demoteIds: Set<String> = emptySet(),
        reloadCycle: Int = 0,
        currentSeq: Int = 0,
        anchorVideoId: String? = null,
        excludeIds: Set<String> = emptySet(),
        recentRelatedCount: Int = 0
    ): Result<List<VideoItem>> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.success(emptyList())
        }
        if (!isOnlineFlow.value) {
            return@withContext Result.failure(IllegalStateException("Internet Connection Failed"))
        }
        try {
            val session = preferences.getSessionSnapshot()
            val batchSize = clampFeedBatchSize(DEFAULT_FEED_PAGE_SIZE)
            val blockedIds = if (session.isLoggedIn) getCachedBlockedIds(session.userId) else emptySet()
            val followingIds = if (session.isLoggedIn) getCachedFollowingIds(session.userId) else emptySet()
            val likedIds = if (session.isLoggedIn) getCachedLikedIds(session.userId) else emptySet()
            val savedIds = if (session.isLoggedIn) getCachedSavedIds(session.userId) else emptySet()

            if (session.isLoggedIn) {
                val rpcVideos = if (!forYou && followingIds.isEmpty()) {
                    emptyList()
                } else {
                    fetchPersonalizedFeedFromServer(
                        forYou = forYou,
                        limit = batchSize,
                        anchorVideoId = anchorVideoId,
                        excludeIds = excludeIds,
                        recentRelatedCount = recentRelatedCount
                    )
                }
                if (rpcVideos != null) {
                    val creatorHydrated = hydrateMissingCreators(rpcVideos)
                    val visible = creatorHydrated
                        .filter {
                            it.userId !in blockedIds &&
                                it.creator?.isBlocked != true &&
                                it.moderationStatus.equals("approved", ignoreCase = true)
                        }
                        .map { video ->
                            video.copy(
                                isLiked = video.id in likedIds,
                                isSaved = video.id in savedIds,
                                isFollowingCreator = video.userId in followingIds
                            )
                        }
                    val visibleWithCounts = hydrateActualCommentCounts(visible).distinctBy { it.id }
                    val mixed = avoidConsecutiveCreatorsPreservingOrder(visibleWithCounts)
                    return@withContext Result.success(mixed)
                }
            }

            val rawVideos = if (!forYou) {
                if (followingIds.isEmpty()) emptyList()
                else {
                    val primary = fetchFollowingPage(
                        followingIds = followingIds,
                        limit = batchSize,
                        offset = offset
                    )
                    if (offset > 0) {
                        val latest = fetchFollowingPage(
                            followingIds = followingIds,
                            limit = batchSize,
                            offset = 0
                        )
                        if (primary.size < batchSize) {
                            preferences.updateFeedReloadState(
                                forYou = false,
                                newlySurfacedIds = emptyList(),
                                incrementCycle = false,
                                nextOffset = 0
                            )
                        }
                        (latest + primary).distinctBy { it.id }
                    } else {
                        primary
                    }
                }
            } else {
                val primary = fetchPublicPage(limit = batchSize, offset = offset)
                if (offset > 0) {
                    val latest = fetchPublicPage(limit = batchSize, offset = 0)
                    if (primary.size < batchSize) {
                        preferences.updateFeedReloadState(
                            forYou = true,
                            newlySurfacedIds = emptyList(),
                            incrementCycle = false,
                            nextOffset = 0
                        )
                    }
                    (latest + primary).distinctBy { it.id }
                } else {
                    primary
                }
            }

            val creatorHydrated = hydrateMissingCreators(rawVideos)
            val visible = creatorHydrated
                .filter {
                    it.userId !in blockedIds &&
                        it.creator?.isBlocked != true &&
                        it.moderationStatus.equals("approved", ignoreCase = true)
                }
                .map { video ->
                    video.copy(
                        isLiked = video.id in likedIds,
                        isSaved = video.id in savedIds,
                        isFollowingCreator = video.userId in followingIds
                    )
                }

            val visibleWithCounts = hydrateActualCommentCounts(visible)

            val affinity = preferences.getWatchAffinity()
            val effectiveSeq = maxOf(
                currentSeq,
                affinity.lastShownSeq.values.maxOrNull() ?: 0
            )
            val ranked = rankVideosWithSignals(
                videos = visibleWithCounts,
                forYou = forYou,
                followingIds = followingIds,
                affinity = affinity,
                demoteIds = demoteIds,
                reloadCycle = reloadCycle,
                currentSeq = effectiveSeq
            )

            Result.success(ranked)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun fetchMoreVideos(
        forYou: Boolean,
        offset: Int,
        existingIds: Set<String>,
        reloadCycle: Int = 0,
        anchorVideoId: String? = null,
        recentRelatedCount: Int = 0,
        excludeIds: Set<String> = existingIds,
        oldestCreatedAt: String? = null,
        lastCreatorId: String? = null
    ): Result<FeedBatchResult> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.success(FeedBatchResult(emptyList(), 0))
        }
        if (!isOnlineFlow.value) {
            return@withContext Result.failure(IllegalStateException("Internet Connection Failed"))
        }
        try {
            val session = preferences.getSessionSnapshot()
            val batchSize = clampFeedBatchSize(DEFAULT_FEED_PAGE_SIZE)
            val blockedIds = if (session.isLoggedIn) getCachedBlockedIds(session.userId) else emptySet()
            val followingIds = if (session.isLoggedIn) getCachedFollowingIds(session.userId) else emptySet()
            val likedIds = if (session.isLoggedIn) getCachedLikedIds(session.userId) else emptySet()
            val savedIds = if (session.isLoggedIn) getCachedSavedIds(session.userId) else emptySet()

            if (session.isLoggedIn) {
                val combinedExcludeIds = LinkedHashSet<String>(existingIds.size + excludeIds.size).apply {
                    addAll(existingIds)
                    addAll(excludeIds)
                }
                val rpcVideos = if (!forYou && followingIds.isEmpty()) {
                    emptyList()
                } else {
                    fetchPersonalizedFeedFromServer(
                        forYou = forYou,
                        limit = batchSize,
                        anchorVideoId = anchorVideoId,
                        excludeIds = combinedExcludeIds,
                        recentRelatedCount = recentRelatedCount
                    )
                }
                if (rpcVideos != null) {
                    if (rpcVideos.isEmpty()) {
                        return@withContext Result.success(FeedBatchResult(emptyList(), 0))
                    }
                    val creatorHydrated = hydrateMissingCreators(rpcVideos)
                    val visible = creatorHydrated
                        .filter {
                            it.userId !in blockedIds &&
                                it.id !in combinedExcludeIds &&
                                it.creator?.isBlocked != true &&
                                it.moderationStatus.equals("approved", ignoreCase = true)
                        }
                        .map { video ->
                            video.copy(
                                isLiked = video.id in likedIds,
                                isSaved = video.id in savedIds,
                                isFollowingCreator = video.userId in followingIds
                            )
                        }
                    val visibleWithCounts = hydrateActualCommentCounts(visible).distinctBy { it.id }
                    val mixed = avoidConsecutiveCreatorsPreservingOrder(
                        videos = visibleWithCounts,
                        initialLastCreatorId = lastCreatorId
                    )
                    return@withContext Result.success(
                        FeedBatchResult(
                            videos = mixed,
                            rawFetchedCount = rpcVideos.size
                        )
                    )
                }
            }

            val cursorFilter = oldestCreatedAt?.trim()?.takeIf { it.isNotBlank() }?.let { "lte.$it" }
            suspend fun loadFallbackPage(pageOffset: Int, activeCursor: String?): List<VideoItem> {
                return if (!forYou) {
                    if (followingIds.isEmpty()) emptyList()
                    else fetchFollowingPage(followingIds, limit = batchSize, offset = pageOffset, createdAtFilter = activeCursor)
                } else {
                    fetchPublicPage(limit = batchSize, offset = pageOffset, createdAtFilter = activeCursor)
                }
            }

            var rawVideos = loadFallbackPage(
                pageOffset = if (cursorFilter != null) 0 else offset,
                activeCursor = cursorFilter
            )

            // Step through small paginated cursor slices if rows share the same created_at timestamp
            if (cursorFilter != null) {
                var cursorOffset = batchSize
                var cursorSteps = 0
                while (rawVideos.size == batchSize && rawVideos.all { it.id in existingIds } && cursorSteps < 6) {
                    val nextSlice = loadFallbackPage(pageOffset = cursorOffset, activeCursor = cursorFilter)
                    if (nextSlice.isEmpty()) break
                    rawVideos = nextSlice
                    cursorOffset += batchSize
                    cursorSteps++
                }
                if (rawVideos.isNotEmpty() && rawVideos.all { it.id in existingIds }) {
                    val safeOffset = offset.coerceIn(0, existingIds.size)
                    rawVideos = loadFallbackPage(pageOffset = safeOffset, activeCursor = null)
                }
            }

            if (rawVideos.isEmpty()) {
                return@withContext Result.success(FeedBatchResult(emptyList(), 0))
            }

            val creatorHydrated = hydrateMissingCreators(rawVideos)
            val visible = creatorHydrated
                .filter {
                    it.userId !in blockedIds &&
                        it.id !in existingIds &&
                        it.creator?.isBlocked != true &&
                        it.moderationStatus.equals("approved", ignoreCase = true)
                }
                .map { video ->
                    video.copy(
                        isLiked = video.id in likedIds,
                        isSaved = video.id in savedIds,
                        isFollowingCreator = video.userId in followingIds
                    )
                }

            val visibleWithCounts = hydrateActualCommentCounts(visible)

            val affinity = preferences.getWatchAffinity()
            val effectiveSeq = affinity.lastShownSeq.values.maxOrNull() ?: 0
            val ranked = rankVideosWithSignals(
                videos = visibleWithCounts,
                forYou = forYou,
                followingIds = followingIds,
                affinity = affinity,
                demoteIds = emptySet(),
                reloadCycle = reloadCycle,
                currentSeq = effectiveSeq
            )
            val mixed = avoidConsecutiveCreatorsPreservingOrder(
                videos = ranked,
                initialLastCreatorId = lastCreatorId
            )

            Result.success(FeedBatchResult(videos = mixed, rawFetchedCount = rawVideos.size))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun fetchOlderReplayBatch(
        forYou: Boolean,
        excludeTailIds: Set<String>,
        reloadCycle: Int = 0,
        anchorVideoId: String? = null,
        recentRelatedCount: Int = 0,
        lastCreatorId: String? = null
    ): Result<List<VideoItem>> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext Result.success(emptyList())
        if (!isOnlineFlow.value) return@withContext Result.failure(IllegalStateException("Internet Connection Failed"))
        try {
            val session = preferences.getSessionSnapshot()
            val batchSize = clampFeedBatchSize(DEFAULT_FEED_PAGE_SIZE)
            val blockedIds = if (session.isLoggedIn) getCachedBlockedIds(session.userId) else emptySet()
            val followingIds = if (session.isLoggedIn) getCachedFollowingIds(session.userId) else emptySet()
            val likedIds = if (session.isLoggedIn) getCachedLikedIds(session.userId) else emptySet()
            val savedIds = if (session.isLoggedIn) getCachedSavedIds(session.userId) else emptySet()

            if (session.isLoggedIn) {
                val rpcVideos = if (!forYou && followingIds.isEmpty()) {
                    emptyList()
                } else {
                    fetchPersonalizedFeedFromServer(
                        forYou = forYou,
                        limit = batchSize,
                        anchorVideoId = anchorVideoId,
                        excludeIds = excludeTailIds,
                        recentRelatedCount = recentRelatedCount
                    )
                }
                if (rpcVideos != null) {
                    val creatorHydrated = hydrateMissingCreators(rpcVideos)
                    val visible = creatorHydrated
                        .filter {
                            it.userId !in blockedIds &&
                                it.id !in excludeTailIds &&
                                it.creator?.isBlocked != true &&
                                it.moderationStatus.equals("approved", ignoreCase = true)
                        }
                        .map { video ->
                            video.copy(
                                isLiked = video.id in likedIds,
                                isSaved = video.id in savedIds,
                                isFollowingCreator = video.userId in followingIds
                            )
                        }
                    val visibleWithCounts = hydrateActualCommentCounts(visible).distinctBy { it.id }
                    val mixed = avoidConsecutiveCreatorsPreservingOrder(
                        videos = visibleWithCounts,
                        initialLastCreatorId = lastCreatorId
                    )
                    return@withContext Result.success(mixed)
                }
            }

            val rawVideos = if (!forYou) {
                if (followingIds.isEmpty()) emptyList()
                else fetchFollowingPage(followingIds, limit = batchSize, offset = 0)
            } else {
                fetchPublicPage(limit = batchSize, offset = 0)
            }

            val creatorHydrated = hydrateMissingCreators(rawVideos)
            val visible = creatorHydrated
                .filter {
                    it.userId !in blockedIds &&
                        it.creator?.isBlocked != true &&
                        it.moderationStatus.equals("approved", ignoreCase = true)
                }
                .map { video ->
                    video.copy(
                        isLiked = video.id in likedIds,
                        isSaved = video.id in savedIds,
                        isFollowingCreator = video.userId in followingIds
                    )
                }

            if (visible.size <= 1) return@withContext Result.success(emptyList())

            val visibleWithCounts = hydrateActualCommentCounts(visible)
            val affinity = preferences.getWatchAffinity()
            val effectiveSeq = affinity.lastShownSeq.values.maxOrNull() ?: 0
            val ranked = rankVideosWithSignals(
                videos = visibleWithCounts,
                forYou = forYou,
                followingIds = followingIds,
                affinity = affinity,
                demoteIds = excludeTailIds,
                reloadCycle = reloadCycle + 1,
                currentSeq = effectiveSeq
            )
            val filtered = ranked.filterNot { it.id in excludeTailIds }
            val result = avoidConsecutiveCreatorsPreservingOrder(
                videos = if (filtered.isNotEmpty()) filtered.take(batchSize) else ranked.take(batchSize),
                initialLastCreatorId = lastCreatorId
            )
            Result.success(result)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun fetchApprovedPublicVideoById(videoId: String): Result<VideoItem?> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured || videoId.isBlank()) return@withContext Result.success(null)
        if (!isOnlineFlow.value) return@withContext Result.failure(IllegalStateException("Internet Connection Failed"))
        try {
            val session = preferences.getSessionSnapshot()
            val blockedIds = if (session.isLoggedIn) getCachedBlockedIds(session.userId) else emptySet()
            val followingIds = if (session.isLoggedIn) getCachedFollowingIds(session.userId) else emptySet()
            val likedIds = if (session.isLoggedIn) getCachedLikedIds(session.userId) else emptySet()
            val savedIds = if (session.isLoggedIn) getCachedSavedIds(session.userId) else emptySet()

            val fetched = runCatching {
                client.restApi.getVideosByIds(idInFilter = "in.($videoId)", moderationStatus = "eq.approved")
            }.recoverCatching {
                client.restApi.getVideosByIds(idInFilter = "in.($videoId)", moderationStatus = null)
            }.recoverCatching {
                client.restApi.getVideosByIds(idInFilter = "in.($videoId)", select = "*", moderationStatus = null)
            }.getOrDefault(emptyList())

            val hydrated = hydrateMissingCreators(fetched)
            val valid = hydrated.firstOrNull {
                it.moderationStatus.equals("approved", ignoreCase = true) &&
                    it.privacy.equals("public", ignoreCase = true) &&
                    it.userId !in blockedIds &&
                    it.creator?.isBlocked != true
            } ?: return@withContext Result.success(null)

            val enriched = valid.copy(
                isLiked = valid.id in likedIds,
                isSaved = valid.id in savedIds,
                isFollowingCreator = valid.userId in followingIds
            )
            val withCounts = hydrateActualCommentCounts(listOf(enriched)).firstOrNull() ?: enriched
            Result.success(withCounts)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun fetchLatestApprovedVideos(
        forYou: Boolean,
        limit: Int = DEFAULT_FEED_PAGE_SIZE
    ): Result<List<VideoItem>> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext Result.success(emptyList())
        if (!isOnlineFlow.value) return@withContext Result.failure(IllegalStateException("Internet Connection Failed"))
        try {
            val session = preferences.getSessionSnapshot()
            val batchLimit = clampFeedBatchSize(limit)
            val blockedIds = if (session.isLoggedIn) getCachedBlockedIds(session.userId) else emptySet()
            val followingIds = if (session.isLoggedIn) getCachedFollowingIds(session.userId) else emptySet()
            val likedIds = if (session.isLoggedIn) getCachedLikedIds(session.userId) else emptySet()
            val savedIds = if (session.isLoggedIn) getCachedSavedIds(session.userId) else emptySet()

            val raw = if (!forYou) {
                if (followingIds.isEmpty()) emptyList()
                else fetchFollowingPage(followingIds, limit = batchLimit, offset = 0)
            } else {
                fetchPublicPage(limit = batchLimit, offset = 0)
            }
            val visible = hydrateMissingCreators(raw)
                .filter {
                    it.userId !in blockedIds &&
                        it.creator?.isBlocked != true &&
                        it.moderationStatus.equals("approved", ignoreCase = true) &&
                        it.privacy.equals("public", ignoreCase = true)
                }
                .map { v ->
                    v.copy(
                        isLiked = v.id in likedIds,
                        isSaved = v.id in savedIds,
                        isFollowingCreator = v.userId in followingIds
                    )
                }
            val withCounts = hydrateActualCommentCounts(visible)
            Result.success(mixCreatorsNewestFirst(withCounts))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    private suspend fun fetchPublicPage(
        limit: Int,
        offset: Int,
        createdAtFilter: String? = null
    ): List<VideoItem> {
        return try {
            client.restApi.getVideos(
                moderationStatus = "eq.approved",
                createdAtFilter = createdAtFilter,
                limit = limit,
                offset = offset
            )
        } catch (e: HttpException) {
            if (e.code() == 400 || e.code() == 404) {
                runCatching {
                    client.restApi.getVideos(
                        moderationStatus = null,
                        createdAtFilter = createdAtFilter,
                        limit = limit,
                        offset = offset
                    )
                }.recoverCatching {
                    client.restApi.getVideos(
                        select = "*",
                        moderationStatus = null,
                        createdAtFilter = createdAtFilter,
                        limit = limit,
                        offset = offset
                    )
                }.getOrElse { throw e }
            } else throw e
        }
    }

    private suspend fun fetchFollowingPage(
        followingIds: Set<String>,
        limit: Int,
        offset: Int,
        createdAtFilter: String? = null
    ): List<VideoItem> {
        if (followingIds.isEmpty()) return emptyList()
        if (followingIds.size > 100) {
            val merged = followingIds.chunked(80).flatMap { chunk ->
                fetchFollowingPage(
                    followingIds = chunk.toSet(),
                    limit = limit,
                    offset = offset,
                    createdAtFilter = createdAtFilter
                )
            }
            return merged
                .distinctBy { it.id }
                .sortedWith(
                    compareByDescending<VideoItem> { parseCreatedAtMillis(it.createdAt) }
                        .thenByDescending { it.id }
                )
                .take(limit)
        }
        val filter = "in.(${followingIds.joinToString(",")})"
        return try {
            client.restApi.getVideosByFollowing(
                userIdInFilter = filter,
                moderationStatus = "eq.approved",
                createdAtFilter = createdAtFilter,
                limit = limit,
                offset = offset
            )
        } catch (e: HttpException) {
            if (e.code() == 400 || e.code() == 404) {
                runCatching {
                    client.restApi.getVideosByFollowing(
                        userIdInFilter = filter,
                        moderationStatus = null,
                        createdAtFilter = createdAtFilter,
                        limit = limit,
                        offset = offset
                    )
                }.recoverCatching {
                    client.restApi.getVideosByFollowing(
                        userIdInFilter = filter,
                        select = "*",
                        moderationStatus = null,
                        createdAtFilter = createdAtFilter,
                        limit = limit,
                        offset = offset
                    )
                }.getOrElse { throw e }
            } else throw e
        }
    }

    suspend fun rankUpcomingVideos(
        videos: List<VideoItem>,
        forYou: Boolean,
        demoteIds: Set<String> = emptySet(),
        reloadCycle: Int = 0,
        anchorVideo: VideoItem? = null,
        recentRelatedCount: Int = 0
    ): List<VideoItem> = withContext(Dispatchers.IO) {
        if (videos.size <= 1) return@withContext videos
        val affinity = preferences.getWatchAffinity()
        val effectiveSeq = affinity.lastShownSeq.values.maxOrNull() ?: 0
        val followingIds = videos.filter { it.isFollowingCreator }.map { it.userId }.toSet()
        val baseRanked = rankVideosWithSignals(
            videos = videos,
            forYou = forYou,
            followingIds = followingIds,
            affinity = affinity,
            demoteIds = demoteIds,
            reloadCycle = reloadCycle,
            currentSeq = effectiveSeq
        )
        if (anchorVideo == null) {
            baseRanked
        } else {
            prioritizeRelatedVideos(
                candidates = baseRanked,
                anchor = anchorVideo,
                recentRelatedCount = recentRelatedCount
            )
        }
    }

    internal fun computeRelatedScore(candidate: VideoItem, anchor: VideoItem): Double {
        if (candidate.id.isNotBlank() && candidate.id == anchor.id) return 0.0
        var score = 0.0

        val anchorCat = anchor.category.trim().lowercase()
        val candCat = candidate.category.trim().lowercase()
        if (anchorCat.isNotBlank() && anchorCat != "all" && candCat.isNotBlank() && candCat != "all") {
            if (anchorCat == candCat) {
                score += 120.0
            } else {
                val affiliated = relatedCategoryMap[candCat]?.get(anchorCat)
                    ?: relatedCategoryMap[anchorCat]?.get(candCat)
                    ?: 0.0
                if (affiliated > 0.0) {
                    score += affiliated * 60.0
                }
            }
        }

        val anchorTags = anchor.hashtags.map { it.trim().removePrefix("#").lowercase() }.filter { it.isNotBlank() }.toSet()
        val candTags = candidate.hashtags.map { it.trim().removePrefix("#").lowercase() }.filter { it.isNotBlank() }.toSet()
        val tagOverlap = anchorTags.intersect(candTags).size
        if (tagOverlap > 0) {
            score += tagOverlap * 55.0
        }

        val anchorTokens = extractMeaningfulTokens(anchor)
        val candTokens = extractMeaningfulTokens(candidate)
        val tokenOverlap = anchorTokens.intersect(candTokens).size
        if (tokenOverlap > 0) {
            score += tokenOverlap * 35.0
        }

        if (!anchor.soundId.isNullOrBlank() && anchor.soundId == candidate.soundId) {
            score += 30.0
        }
        if (anchor.userId.isNotBlank() && anchor.userId == candidate.userId) {
            score += 18.0
        }

        return score
    }

    private fun extractMeaningfulTokens(video: VideoItem): Set<String> {
        val stopWords = setOf(
            "all", "the", "and", "for", "with", "this", "that", "from", "you", "your",
            "are", "was", "were", "have", "has", "what", "when", "who", "how", "why",
            "watch", "video", "blade", "clip", "new", "out", "now", "just", "original", "sound"
        )
        val result = LinkedHashSet<String>()
        val cat = video.category.trim().lowercase()
        if (cat.isNotBlank() && cat != "all") result.add(cat)
        video.hashtags.forEach { raw ->
            val clean = raw.trim().removePrefix("#").lowercase()
            if (clean.isNotBlank()) result.add(clean)
        }
        val soundPart = if (video.soundTitle.equals("Original Sound", ignoreCase = true)) "" else video.soundTitle
        "${video.title} ${video.caption} $soundPart"
            .lowercase()
            .split(Regex("[^a-z0-9_]+"))
            .filter { it.length >= 3 && it !in stopWords }
            .forEach { result.add(it) }
        return result
    }

    internal fun prioritizeRelatedVideos(
        candidates: List<VideoItem>,
        anchor: VideoItem,
        recentRelatedCount: Int = 0,
        streakLimit: Int = 4
    ): List<VideoItem> {
        if (candidates.size <= 1) return candidates
        val scored = candidates.mapIndexed { idx, v ->
            Triple(v, computeRelatedScore(v, anchor), idx)
        }
        val relatedPool = scored
            .filter { it.second > 0.0 }
            .sortedWith(
                compareByDescending<Triple<VideoItem, Double, Int>> { it.second }
                    .thenByDescending { parseCreatedAtMillis(it.first.createdAt) }
                    .thenBy { it.third }
            )
            .map { it.first }
            .toMutableList()
        val diversePool = scored
            .filter { it.second <= 0.0 }
            .sortedBy { it.third }
            .map { it.first }
            .toMutableList()
        if (relatedPool.isEmpty()) return avoidConsecutiveCreatorsPreservingOrder(candidates, anchor.userId.takeIf { it.isNotBlank() })

        val result = ArrayList<VideoItem>(candidates.size)
        var streak = recentRelatedCount.coerceIn(0, streakLimit)
        var lastCreatorKey: String? = anchor.userId.takeIf { it.isNotBlank() }

        fun popWithCreatorMix(pool: MutableList<VideoItem>): VideoItem {
            val pickIdx = if (lastCreatorKey != null) {
                pool.indexOfFirst { it.userId.ifBlank { it.id } != lastCreatorKey }
                    .let { idx -> if (idx >= 0) idx else 0 }
            } else 0
            val chosen = pool.removeAt(pickIdx)
            lastCreatorKey = chosen.userId.ifBlank { chosen.id }
            return chosen
        }

        while (relatedPool.isNotEmpty() || diversePool.isNotEmpty()) {
            if (relatedPool.isNotEmpty() && (streak < streakLimit || diversePool.isEmpty())) {
                result.add(popWithCreatorMix(relatedPool))
                streak++
            } else if (diversePool.isNotEmpty()) {
                result.add(popWithCreatorMix(diversePool))
                streak = 0
            }
        }
        return result
    }

    private val relatedCategoryMap: Map<String, Map<String, Double>> = mapOf(
        "comedy" to mapOf("entertainment" to 0.65, "dance" to 0.45, "gaming" to 0.35, "music" to 0.30),
        "entertainment" to mapOf("comedy" to 0.65, "music" to 0.35, "dance" to 0.35),
        "music" to mapOf("dance" to 0.70, "comedy" to 0.30, "entertainment" to 0.35),
        "dance" to mapOf("music" to 0.70, "comedy" to 0.40, "travel" to 0.25),
        "cricket" to mapOf("sports" to 0.60, "football" to 0.45, "gaming" to 0.35, "travel" to 0.20),
        "football" to mapOf("soccer" to 0.90, "sports" to 0.75, "fitness" to 0.40, "cricket" to 0.45),
        "soccer" to mapOf("football" to 0.90, "sports" to 0.75, "fitness" to 0.40),
        "sports" to mapOf("football" to 0.75, "soccer" to 0.75, "cricket" to 0.60, "fitness" to 0.55),
        "fitness" to mapOf("sports" to 0.55, "football" to 0.40),
        "tech" to mapOf("technology" to 0.95, "gaming" to 0.65, "education" to 0.55),
        "technology" to mapOf("tech" to 0.95, "gaming" to 0.65, "education" to 0.55),
        "education" to mapOf("tech" to 0.55, "technology" to 0.55),
        "gaming" to mapOf("tech" to 0.65, "technology" to 0.65, "comedy" to 0.35, "cricket" to 0.30),
        "food" to mapOf("cooking" to 0.70, "travel" to 0.60),
        "cooking" to mapOf("food" to 0.70, "travel" to 0.30),
        "travel" to mapOf("food" to 0.60, "dance" to 0.25)
    )

    private val topicKeywords: Map<String, List<String>> = mapOf(
        "comedy" to listOf("funny", "comedy", "joke", "meme", "prank", "laugh", "humor", "roast", "skit"),
        "music" to listOf("music", "song", "sing", "cover", "guitar", "piano", "beat", "remix", "track", "melody"),
        "dance" to listOf("dance", "choreo", "dancing", "step", "moves"),
        "cricket" to listOf("cricket", "ipl", "bpl", "wicket", "bat", "sixer", "bowler", "match"),
        "football" to listOf("football", "soccer", "goal", "messi", "ronaldo", "premier", "champions", "fifa", "penalty", "striker", "dribble"),
        "sports" to listOf("sports", "athlete", "workout", "gym", "training", "highlights", "tournament"),
        "tech" to listOf("tech", "technology", "phone", "android", "iphone", "code", "coding", "ai", "app", "gadget", "review", "software", "laptop"),
        "gaming" to listOf("game", "gaming", "gamer", "pubg", "freefire", "valorant", "esports", "play", "fps", "stream"),
        "cooking" to listOf("recipe", "cook", "cooking", "chef", "kitchen", "bake", "pasta", "biryani", "homemade"),
        "food" to listOf("food", "eat", "taste", "streetfood", "dinner", "restaurant", "spicy", "dessert"),
        "travel" to listOf("travel", "trip", "vlog", "tour", "beach", "mountain", "dhaka", "explore", "journey", "adventure")
    )

    internal fun extractVideoCategories(video: VideoItem): List<String> {
        val result = LinkedHashSet<String>()
        val explicit = video.category.trim().lowercase()
        if (explicit.isNotBlank() && explicit != "all") {
            result.add(explicit)
        }
        val textBlob = buildString {
            append(video.title.lowercase()).append(' ')
            append(video.caption.lowercase()).append(' ')
            append(video.soundTitle.lowercase()).append(' ')
            video.hashtags.forEach { append(it.lowercase()).append(' ') }
        }
        topicKeywords.forEach { (cat, words) ->
            if (words.any { kw -> textBlob.contains(kw) }) {
                result.add(cat)
            }
        }
        return result.toList()
    }

    private fun extractTopicHashtags(video: VideoItem): List<String> {
        val tags = LinkedHashSet<String>()
        video.hashtags.forEach { raw ->
            val clean = raw.trim().removePrefix("#").lowercase()
            if (clean.isNotBlank()) tags.add(clean)
        }
        val textTokens = "${video.title} ${video.caption}".lowercase()
            .split(Regex("[^a-z0-9_]+"))
            .filter { it.length >= 4 && it !in setOf("this", "that", "with", "from", "have", "your", "what", "when", "they", "watch", "blade", "video") }
        textTokens.take(6).forEach { tags.add(it) }
        return tags.toList()
    }

    private fun computeCategoryAffinity(
        videoCategories: List<String>,
        userCategoryWeights: Map<String, Int>,
        likedCategoryCounts: Map<String, Int>
    ): Double {
        if (videoCategories.isEmpty()) return 0.0
        var total = 0.0
        videoCategories.forEach { cat ->
            val direct = userCategoryWeights[cat] ?: 0
            val likedBoost = (likedCategoryCounts[cat] ?: 0) * 2
            total += (direct + likedBoost) * 42.0
            relatedCategoryMap[cat]?.forEach { (relatedCat, similarity) ->
                val relWeight = (userCategoryWeights[relatedCat] ?: 0) + (likedCategoryCounts[relatedCat] ?: 0)
                if (relWeight != 0) {
                    total += relWeight * similarity * 24.0
                }
            }
        }
        return total
    }

    internal fun parseCreatedAtMillis(raw: String): Long {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return 0L
        return runCatching { Instant.parse(trimmed).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
            .recoverCatching {
                val normalized = trimmed.replace(' ', 'T')
                    .let { s -> if (s.endsWith("+00")) "${s}:00" else s }
                OffsetDateTime.parse(normalized).toInstant().toEpochMilli()
            }
            .getOrDefault(0L)
    }

    internal fun avoidConsecutiveCreatorsPreservingOrder(
        videos: List<VideoItem>,
        initialLastCreatorId: String? = null
    ): List<VideoItem> {
        if (videos.size <= 1) return videos
        val remaining = videos.toMutableList()
        val result = ArrayList<VideoItem>(videos.size)
        var lastCreator = initialLastCreatorId?.takeIf { it.isNotBlank() }
        while (remaining.isNotEmpty()) {
            val pickIdx = if (lastCreator != null) {
                remaining.indexOfFirst { it.userId.ifBlank { it.id } != lastCreator }
                    .let { idx -> if (idx >= 0) idx else 0 }
            } else 0
            val chosen = remaining.removeAt(pickIdx)
            result.add(chosen)
            lastCreator = chosen.userId.ifBlank { chosen.id }
        }
        return result
    }

    internal fun mixCreatorsNewestFirst(
        videos: List<VideoItem>,
        initialLastCreatorId: String? = null
    ): List<VideoItem> {
        if (videos.size <= 1) return videos
        val newestSorted = videos.sortedWith(
            compareByDescending<VideoItem> { parseCreatedAtMillis(it.createdAt) }
                .thenByDescending { it.id }
        )
        return mixCreatorWaves(newestSorted, initialLastCreatorId)
    }

    internal fun mixCreatorWaves(
        preSortedVideos: List<VideoItem>,
        initialLastCreatorId: String? = null
    ): List<VideoItem> {
        if (preSortedVideos.size <= 1) return preSortedVideos
        val buckets = LinkedHashMap<String, MutableList<Pair<Int, VideoItem>>>()
        preSortedVideos.forEachIndexed { idx, video ->
            val key = video.userId.ifBlank { video.id }
            buckets.getOrPut(key) { mutableListOf() }.add(idx to video)
        }
        val maxWave = buckets.values.maxOfOrNull { it.size } ?: 0
        val result = ArrayList<VideoItem>(preSortedVideos.size)
        var lastCreator = initialLastCreatorId?.takeIf { it.isNotBlank() }

        for (waveIdx in 0 until maxWave) {
            val waveItems = buckets.values
                .mapNotNull { list -> list.getOrNull(waveIdx) }
                .sortedBy { it.first }
                .map { it.second }
                .toMutableList()
            while (waveItems.isNotEmpty()) {
                val pickIdx = if (lastCreator != null) {
                    waveItems.indexOfFirst { it.userId.ifBlank { it.id } != lastCreator }
                        .let { idx -> if (idx >= 0) idx else 0 }
                } else 0
                val chosen = waveItems.removeAt(pickIdx)
                result.add(chosen)
                lastCreator = chosen.userId.ifBlank { chosen.id }
            }
        }
        return result
    }

    internal fun mixVideosWithPinnedFirst(
        pinned: VideoItem,
        others: List<VideoItem>
    ): List<VideoItem> {
        val rest = others.filterNot { it.id == pinned.id }
        val mixedRest = mixCreatorsNewestFirst(
            videos = rest,
            initialLastCreatorId = pinned.userId.takeIf { it.isNotBlank() }
        )
        return listOf(pinned) + mixedRest
    }

    internal fun computeNormalizedWatchWeight(
        watchedMs: Long,
        durationMs: Long,
        completed: Boolean,
        loopCount: Int = 0
    ): Int {
        val clampedWatch = watchedMs.coerceAtLeast(0L)
        val effectiveDur = durationMs.coerceAtLeast(3_000L)
        val ratio = clampedWatch.toDouble() / effectiveDur.toDouble()
        val isComplete = completed || ratio >= 0.85 || loopCount >= 1
        return when {
            clampedWatch in 1L..2_499L && !isComplete -> -6
            loopCount >= 2 || ratio >= 1.5 -> 12
            isComplete || clampedWatch >= 20_000L -> 8
            clampedWatch >= 8_000L || ratio >= 0.5 -> 5
            clampedWatch >= 3_500L -> 2
            else -> 0
        }
    }

    internal fun rankVideosWithSignals(
        videos: List<VideoItem>,
        forYou: Boolean,
        followingIds: Set<String>,
        affinity: com.example.data.local.WatchAffinitySnapshot,
        demoteIds: Set<String> = emptySet(),
        reloadCycle: Int = 0,
        currentSeq: Int = 0,
        nowMs: Long = System.currentTimeMillis()
    ): List<VideoItem> {
        if (videos.isEmpty()) return emptyList()
        val effectiveSeq = maxOf(currentSeq, affinity.lastShownSeq.values.maxOrNull() ?: 0)
        // If every video in a small catalog was in the previous batch, only put the most recent one on cooldown
        val activeDemoteIds = if (videos.size > 1 && videos.all { it.id in demoteIds }) {
            demoteIds.lastOrNull()?.let { setOf(it) } ?: emptySet()
        } else {
            demoteIds
        }

        val likedCategories = mutableMapOf<String, Int>()
        videos.filter { it.isLiked || it.isSaved }.forEach { v ->
            extractVideoCategories(v).forEach { cat ->
                likedCategories[cat] = (likedCategories[cat] ?: 0) + 1
            }
        }
        val likedCreators = videos.filter { it.isLiked || it.isSaved }
            .map { it.userId }
            .groupingBy { it }
            .eachCount()

        val hasPersonalSignals = affinity.categories.values.any { it != 0 } ||
            affinity.creators.values.any { it != 0 } ||
            affinity.hashtags.values.any { it != 0 } ||
            affinity.completedVideos.isNotEmpty() ||
            affinity.repeatWatches.isNotEmpty() ||
            affinity.skips.isNotEmpty() ||
            likedCategories.isNotEmpty() ||
            likedCreators.isNotEmpty()

        val total = videos.size.coerceAtLeast(1)
        data class ScoredVideo(
            val video: VideoItem,
            val tier: Int,
            val createdAtMs: Long,
            val score: Double
        )

        val scoredItems = videos.mapIndexed { index, v ->
            val seenCount = affinity.seenVideos[v.id] ?: 0
            val lastSeq = affinity.lastShownSeq[v.id] ?: 0
            val isJustShown = v.id in activeDemoteIds && videos.size > 1
            val isUnseen = seenCount == 0 && lastSeq == 0 && !isJustShown

            val tier = when {
                isUnseen -> 2
                !isJustShown -> 1
                else -> 0
            }

            val videoCategories = extractVideoCategories(v)
            val catScore = computeCategoryAffinity(videoCategories, affinity.categories, likedCategories)
            val creatorScore = ((affinity.creators[v.userId] ?: 0) + (likedCreators[v.userId] ?: 0) * 3) * 32.0
            val videoTags = extractTopicHashtags(v)
            val hashtagScore = videoTags.sumOf { tag -> affinity.hashtags[tag] ?: 0 } * 22.0
            val skipPenalty = (affinity.skips[v.id] ?: 0) * 180.0
            val completedBonus = if (v.id in affinity.completedVideos) 35.0 else 0.0
            val repeatBoost = (affinity.repeatWatches[v.id] ?: 0) * 45.0
            val totalAffinity = catScore + creatorScore + hashtagScore + completedBonus + repeatBoost - skipPenalty
            val followBoost = if (forYou && v.userId in followingIds) 45.0 else 0.0

            val createdAtMs = parseCreatedAtMillis(v.createdAt)
            val freshnessBoost = if (hasPersonalSignals && createdAtMs > 0L) {
                val ageHours = ((nowMs - createdAtMs).coerceAtLeast(0L)).toDouble() / 3_600_000.0
                when {
                    ageHours <= 6.0 -> 185.0
                    ageHours <= 24.0 -> 125.0
                    ageHours <= 72.0 -> 70.0
                    else -> (35.0 - ageHours / 48.0).coerceAtLeast(0.0)
                }
            } else {
                0.0
            }

            val weightedEngagement = if (forYou) {
                (v.likesCount * 3.0) + (v.commentsCount * 4.0) +
                    (v.sharesCount * 5.0) + (v.savesCount * 3.0) + (v.viewsCount * 0.25)
            } else {
                0.0
            }
            val engagementScore = if (forYou) {
                kotlin.math.ln(1.0 + weightedEngagement.coerceAtLeast(0.0)) * 12.0
            } else {
                0.0
            }

            val cooldownAgeMs = (affinity.lastWatchedAtMs[v.id] ?: 0L).let { ts ->
                if (ts > 0L) (nowMs - ts).coerceAtLeast(0L) else Long.MAX_VALUE
            }
            val cooldownPenalty = if (tier < 2 && cooldownAgeMs < 86_400_000L) 240.0 else 0.0

            val reloadJitter = if (reloadCycle > 0) {
                val mixed = v.id.hashCode() xor (reloadCycle * 0x9E3779B1.toInt())
                (((mixed ushr 1) % 1000) / 1000.0) * 12.0
            } else 0.0

            val tierScore = when (tier) {
                2 -> {
                    val recencyInServerOrder = ((total - index).toDouble() / total.toDouble()) * 25.0
                    totalAffinity + followBoost + freshnessBoost + engagementScore + recencyInServerOrder + reloadJitter
                }
                1 -> {
                    val recencyGap = (effectiveSeq - lastSeq).coerceAtLeast(0)
                    val rotationAge = (recencyGap * 240.0) - (seenCount.coerceAtMost(8) * 18.0)
                    rotationAge + totalAffinity.coerceIn(-600.0, 900.0) +
                        followBoost + freshnessBoost * 0.5 + engagementScore - cooldownPenalty + reloadJitter
                }
                else -> {
                    val demotePos = activeDemoteIds.indexOf(v.id).coerceAtLeast(0)
                    totalAffinity.coerceIn(-600.0, 400.0) - (demotePos * 20.0) - cooldownPenalty + reloadJitter
                }
            }

            ScoredVideo(
                video = v,
                tier = tier,
                createdAtMs = createdAtMs,
                score = tierScore
            )
        }

        val tier2Sorted = scoredItems
            .filter { it.tier == 2 }
            .sortedWith(
                if (hasPersonalSignals) {
                    compareByDescending<ScoredVideo> { it.score }
                        .thenByDescending { it.createdAtMs }
                        .thenByDescending { it.video.id }
                } else {
                    compareByDescending<ScoredVideo> { it.createdAtMs }
                        .thenByDescending { it.score }
                        .thenByDescending { it.video.id }
                }
            )
            .map { it.video }
        val tier2Mixed = mixCreatorWaves(tier2Sorted)

        val tier1Sorted = scoredItems
            .filter { it.tier == 1 }
            .sortedWith(
                compareByDescending<ScoredVideo> { it.score }
                    .thenByDescending { it.createdAtMs }
                    .thenByDescending { it.video.id }
            )
            .map { it.video }
        val tier1Mixed = avoidConsecutiveCreatorsPreservingOrder(
            videos = tier1Sorted,
            initialLastCreatorId = tier2Mixed.lastOrNull()?.userId
        )

        val tier0Sorted = scoredItems
            .filter { it.tier == 0 }
            .sortedByDescending { it.score }
            .map { it.video }

        return tier2Mixed + tier1Mixed + tier0Sorted
    }

    suspend fun fetchFeedAds(): List<AdItem> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext emptyList()
        runCatching { client.restApi.getActiveAds() }.getOrDefault(emptyList())
    }

    suspend fun recordVideoView(
        video: VideoItem,
        feedType: String = "for_you"
    ) = withContext(Dispatchers.IO) {
        preferences.markVideoSeen(video.id)
        if (!SupabaseConfig.isConfigured) return@withContext
        runCatching { client.restApi.incrementVideoViews(mapOf("p_video_id" to video.id)) }
        val session = preferences.getSessionSnapshot()
        val validVideoId = validUuidOrNull(video.id)
        if (session.isLoggedIn && validVideoId != null) {
            runCatching {
                client.restApi.recordUserVideoWatch(
                    RecordVideoWatchRpcRequest(
                        videoId = validVideoId,
                        feedType = feedType,
                        watchDurationMs = 0L,
                        completed = false,
                        signalWeight = 0
                    )
                )
            }
        }
    }

    suspend fun recordWatchSignal(
        video: VideoItem,
        weight: Int,
        feedType: String = "for_you",
        watchedMs: Long = 0L,
        completed: Boolean = false,
        loopCount: Int = 0
    ) = withContext(Dispatchers.IO) {
        preferences.recordWatchAffinity(
            creatorId = video.userId,
            categories = extractVideoCategories(video),
            hashtags = extractTopicHashtags(video),
            weight = weight
        )
        preferences.recordNormalizedWatchMetrics(
            videoId = video.id,
            watchedMs = watchedMs,
            durationMs = video.durationMs,
            completed = completed,
            loopCount = loopCount,
            isQuickSkip = weight < 0 || (watchedMs in 1L..2_499L && !completed)
        )
        if (!SupabaseConfig.isConfigured) return@withContext
        val session = preferences.getSessionSnapshot()
        val validVideoId = validUuidOrNull(video.id)
        if (session.isLoggedIn && validVideoId != null) {
            runCatching {
                client.restApi.recordUserVideoWatch(
                    RecordVideoWatchRpcRequest(
                        videoId = validVideoId,
                        feedType = feedType,
                        watchDurationMs = watchedMs.coerceAtLeast(0L),
                        completed = completed,
                        signalWeight = weight
                    )
                )
            }
        }
    }

    suspend fun getVideoById(videoId: String): Result<VideoItem> = withContext(Dispatchers.IO) {
        val cleanId = videoId.trim()
        if (cleanId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Missing video reference."))
        }
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        }
        try {
            val filter = "in.($cleanId)"
            val raw = try {
                client.restApi.getVideosByIds(filter)
            } catch (e: HttpException) {
                if (e.code() == 400 || e.code() == 404) {
                    runCatching { client.restApi.getVideosByIds(filter, select = "*") }
                        .getOrElse { throw e }
                } else throw e
            }
            val item = raw.firstOrNull()
                ?: return@withContext Result.failure(
                    IllegalStateException("This video is no longer available or has been deleted.")
                )
            val session = preferences.getSessionSnapshot()
            val isOwner = session.isLoggedIn && item.userId == session.userId
            if (item.moderationStatus.equals("rejected", ignoreCase = true) ||
                (!isOwner && (!item.moderationStatus.equals("approved", ignoreCase = true) ||
                    item.privacy.equals("private", ignoreCase = true)))
            ) {
                return@withContext Result.failure(
                    IllegalStateException("This video is no longer available or has been deleted.")
                )
            }
            val withCreator = hydrateCreatorIfMissing(item, item.userId)
            val liked = if (session.isLoggedIn) cleanId in getCachedLikedIds(session.userId) else false
            val saved = if (session.isLoggedIn) cleanId in getCachedSavedIds(session.userId) else false
            val following = if (session.isLoggedIn && withCreator.userId != session.userId) {
                withCreator.userId in getCachedFollowingIds(session.userId)
            } else false
            val hydrated = hydrateActualCommentCounts(
                listOf(
                    withCreator.copy(
                        isLiked = liked,
                        isSaved = saved,
                        isFollowingCreator = following
                    )
                )
            ).let { list ->
                if (session.isLoggedIn) resolveOwnerMediaUrlsIfPrivate(list, session.userId) else list
            }.first()
            Result.success(hydrated)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun getVideoLikers(videoId: String): Result<List<UserProfile>> = withContext(Dispatchers.IO) {
        val cleanId = videoId.trim()
        if (cleanId.isBlank() || !SupabaseConfig.isConfigured) {
            return@withContext Result.success(emptyList())
        }
        try {
            val records = try {
                client.restApi.getLikesForVideo("eq.$cleanId")
            } catch (e: HttpException) {
                if (e.code() == 400 || e.code() == 404) {
                    runCatching {
                        client.restApi.getLikesForVideo("eq.$cleanId", select = "video_id,user_id")
                    }.getOrElse { throw e }
                } else throw e
            }
            if (records.isEmpty()) return@withContext Result.success(emptyList())

            val orderedUserIds = records.map { it.userId }.filter { it.isNotBlank() }.distinct()
            val embeddedById = records.mapNotNull { rec -> rec.user?.let { rec.userId to it } }.toMap()
            val missingIds = orderedUserIds.filterNot { it in embeddedById }
            val fetchedMissingById = if (missingIds.isNotEmpty()) {
                runCatching {
                    client.restApi.getUsersByIds("in.(${missingIds.joinToString(",")})")
                        .associateBy { it.id }
                }.getOrDefault(emptyMap())
            } else {
                emptyMap()
            }
            val combined = embeddedById + fetchedMissingById
            Result.success(orderedUserIds.mapNotNull { combined[it] })
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun recordVideoShare(
        videoId: String,
        currentSharesCount: Int = 0,
        creatorId: String? = null
    ) = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext
        val rpcResp = runCatching {
            client.restApi.incrementVideoShares(mapOf("p_video_id" to videoId))
        }.getOrNull()
        if (rpcResp == null || !rpcResp.isSuccessful) {
            runCatching {
                val remoteCount = client.restApi.getVideosByIds("in.($videoId)", select = "*")
                    .firstOrNull()?.sharesCount ?: currentSharesCount
                client.restApi.updateVideoCounts(
                    "eq.$videoId",
                    mapOf("shares_count" to maxOf(remoteCount, currentSharesCount) + 1)
                )
            }
        }
        val session = preferences.getSessionSnapshot()
        if (session.isLoggedIn) {
            val ownerId = creatorId?.takeIf { it.isNotBlank() } ?: runCatching {
                client.restApi.getVideosByIds("in.($videoId)", select = "*").firstOrNull()?.userId
            }.getOrNull()
            if (!ownerId.isNullOrBlank() && ownerId != session.userId) {
                runCatching {
                    client.restApi.createNotification(
                        CreateNotificationRequest(
                            userId = ownerId,
                            actorId = session.userId,
                            type = "share",
                            title = "Video Shared",
                            body = "shared your Blade video",
                            videoId = videoId
                        )
                    )
                }
            }
        }
    }

    private fun updateLikedCache(userId: String, videoId: String, liked: Boolean) {
        val existing = likedIdsCache[userId]?.value ?: return
        val next = if (liked) existing + videoId else existing - videoId
        likedIdsCache[userId] = TimedCacheEntry(next, System.currentTimeMillis())
    }

    private fun updateSavedCache(userId: String, videoId: String, saved: Boolean) {
        val existing = savedIdsCache[userId]?.value ?: return
        val next = if (saved) existing + videoId else existing - videoId
        savedIdsCache[userId] = TimedCacheEntry(next, System.currentTimeMillis())
    }

    private fun updateFollowingCache(userId: String, targetUserId: String, following: Boolean) {
        val existing = followingIdsCache[userId]?.value ?: return
        val next = if (following) existing + targetUserId else existing - targetUserId
        followingIdsCache[userId] = TimedCacheEntry(next, System.currentTimeMillis())
    }

    suspend fun toggleLike(videoId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to like videos"))
        try {
            val liked = client.restApi.toggleVideoLike(mapOf("p_video_id" to videoId))
            updateLikedCache(session.userId, videoId, liked)
            Result.success(liked)
        } catch (e: HttpException) {
            if (e.code() == 404) {
                return@withContext runCatching {
                    val alreadyLiked = videoId in getCachedLikedIds(session.userId)
                    val nowLiked = if (alreadyLiked) {
                        val resp = client.restApi.deleteLike("eq.$videoId", "eq.${session.userId}")
                        if (!resp.isSuccessful) throw HttpException(resp)
                        false
                    } else {
                        val resp = client.restApi.createLike(LikeRecord(videoId = videoId, userId = session.userId))
                        if (!resp.isSuccessful) throw HttpException(resp)
                        true
                    }
                    updateLikedCache(session.userId, videoId, nowLiked)
                    runCatching {
                        val realCount = client.restApi.getLikesForVideo(
                            "eq.$videoId",
                            select = "video_id,user_id"
                        ).size
                        client.restApi.updateVideoCounts("eq.$videoId", mapOf("likes_count" to realCount))
                    }
                    if (nowLiked) {
                        val ownerId = runCatching {
                            client.restApi.getVideosByIds("in.($videoId)", select = "id,user_id").firstOrNull()?.userId
                        }.getOrNull()
                        if (!ownerId.isNullOrBlank() && ownerId != session.userId) {
                            runCatching {
                                client.restApi.createNotification(
                                    CreateNotificationRequest(
                                        userId = ownerId,
                                        actorId = session.userId,
                                        type = "like",
                                        title = "New Like",
                                        body = "liked your Blade video",
                                        videoId = videoId
                                    )
                                )
                            }
                        }
                    }
                    nowLiked
                }.recoverCatching { throw friendlyException(it) }
            }
            Result.failure(friendlyException(e))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun toggleSave(videoId: String, currentlySaved: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to save videos"))
        try {
            if (currentlySaved) {
                val resp = client.restApi.unsaveVideo("eq.$videoId", "eq.${session.userId}")
                if (!resp.isSuccessful) throw HttpException(resp)
                updateSavedCache(session.userId, videoId, false)
                Result.success(false)
            } else {
                val resp = client.restApi.saveVideo(SavedRecord(videoId = videoId, userId = session.userId))
                if (!resp.isSuccessful) throw HttpException(resp)
                updateSavedCache(session.userId, videoId, true)
                Result.success(true)
            }
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun toggleFollow(targetUserId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to follow creators"))
        try {
            val following = client.restApi.toggleFollowUser(mapOf("p_target_id" to targetUserId))
            updateFollowingCache(session.userId, targetUserId, following)
            Result.success(following)
        } catch (e: HttpException) {
            if (e.code() == 404) {
                return@withContext runCatching {
                    val alreadyFollowing = targetUserId in getCachedFollowingIds(session.userId)
                    if (alreadyFollowing) {
                        val resp = client.restApi.deleteFollow("eq.${session.userId}", "eq.$targetUserId")
                        if (!resp.isSuccessful) throw HttpException(resp)
                        updateFollowingCache(session.userId, targetUserId, false)
                        false
                    } else {
                        val resp = client.restApi.createFollow(FollowerRecord(followerId = session.userId, followingId = targetUserId))
                        if (!resp.isSuccessful) throw HttpException(resp)
                        updateFollowingCache(session.userId, targetUserId, true)
                        true
                    }
                }.recoverCatching { throw friendlyException(it) }
            }
            Result.failure(friendlyException(e))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    // =========================================================================
    // COMMENTS
    // =========================================================================
    suspend fun getComments(videoId: String): Result<List<CommentItem>> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext Result.success(emptyList())
        try {
            val comments = try {
                client.restApi.getComments("eq.$videoId")
            } catch (e: HttpException) {
                if (e.code() == 400 || e.code() == 404) {
                    runCatching { client.restApi.getComments("eq.$videoId", select = "*") }
                        .getOrElse { throw e }
                } else throw e
            }
            val authoritativeCount = if (comments.size < 500) {
                comments.size
            } else {
                maxOf(comments.size, _commentCountOverrides.value[videoId] ?: comments.size)
            }
            publishCommentCountOverride(videoId, authoritativeCount)
            val organized = com.example.data.model.organizeCommentThread(comments).map { it.comment }
            Result.success(organized)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun postComment(
        videoId: String,
        content: String,
        parentId: String? = null,
        currentCount: Int
    ): Result<CommentItem> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to comment"))
        if (!fetchAppSettings().allowComments) {
            return@withContext Result.failure(IllegalStateException("Comments are temporarily disabled by an administrator."))
        }
        try {
            val trimmedContent = content.trim()
            val created = client.restApi.postComment(
                CreateCommentRequest(
                    videoId = videoId,
                    userId = session.userId,
                    parentId = parentId,
                    content = trimmedContent
                )
            )
            val rpcCount = runCatching {
                val resp = client.restApi.syncVideoCommentsCount(mapOf("p_video_id" to videoId))
                if (resp.isSuccessful) resp.body() else null
            }.getOrNull()
            val resolvedCount = if (rpcCount != null && rpcCount > 0) {
                rpcCount
            } else {
                val queriedCount = runCatching {
                    client.restApi.getComments("eq.$videoId", select = "id", limit = 1000).size
                }.getOrNull()
                val target = if (queriedCount != null && queriedCount > 0) {
                    queriedCount
                } else {
                    (currentCount + 1).coerceAtLeast(1)
                }
                runCatching {
                    client.restApi.updateVideoCounts(
                        "eq.$videoId",
                        mapOf("comments_count" to target)
                    )
                }
                target
            }
            publishCommentCountOverride(videoId, resolvedCount)

            val rawCreated = created.first()
            val hydratedAuthor = rawCreated.author
                ?: runCatching { client.restApi.getUserById("eq.${session.userId}").firstOrNull() }.getOrNull()
                ?: UserProfile(
                    id = session.userId,
                    username = session.email.substringBefore("@").ifBlank { "creator" },
                    displayName = session.email.substringBefore("@").ifBlank { "Creator" }
                )
            val hydratedComment = rawCreated.copy(
                author = hydratedAuthor,
                createdAt = rawCreated.createdAt.ifBlank { Instant.now().toString() }
            )

            val ownerId = runCatching {
                client.restApi.getVideosByIds("in.($videoId)", select = "*").firstOrNull()?.userId
            }.getOrNull()
            if (!ownerId.isNullOrBlank() && ownerId != session.userId) {
                val preview = trimmedContent.take(60)
                runCatching {
                    client.restApi.createNotification(
                        CreateNotificationRequest(
                            userId = ownerId,
                            actorId = session.userId,
                            type = "comment",
                            title = "New Comment",
                            body = "commented: \"$preview\"",
                            videoId = videoId
                        )
                    )
                }
            }
            Result.success(hydratedComment)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    // =========================================================================
    // UPLOAD & PUBLISH VIDEO
    // =========================================================================
    suspend fun publishVideo(
        contentResolver: ContentResolver,
        videoUri: Uri,
        title: String,
        caption: String,
        category: String,
        location: String,
        privacy: String,
        sound: SoundItem?,
        filterName: String,
        trimStartMs: Long,
        trimEndMs: Long,
        durationMs: Long,
        isPhoto: Boolean = false,
        coverFrameMs: Long = 0L,
        overlayText: String = "",
        uploadKey: String = UUID.randomUUID().toString(),
        contentHash: String? = null,
        existingVideoUrl: String? = null,
        existingThumbUrl: String? = null,
        onStageUrlsResolved: (videoUrl: String, thumbUrl: String) -> Unit = { _, _ -> },
        onStatusUpdate: (String) -> Unit = {},
        onProgress: (Float) -> Unit,
        existingR2ObjectKey: String? = null,
        onR2ObjectKeyResolved: (String) -> Unit = {},
        existingThumbR2ObjectKey: String? = null,
        onThumbR2ObjectKeyResolved: (String) -> Unit = {}
    ): Result<VideoItem> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to upload videos"))
        if (!fetchAppSettings().allowVideoUploads) {
            return@withContext Result.failure(IllegalStateException("Video uploads are temporarily paused by an administrator."))
        }

        val cleanInputUri = videoUri.toString().lowercase().substringBefore('?')
        if (!isPhoto && (cleanInputUri.endsWith(".jpg") || cleanInputUri.endsWith(".jpeg") ||
                cleanInputUri.endsWith(".png") || cleanInputUri.endsWith(".webp"))
        ) {
            return@withContext Result.failure(
                IllegalStateException("Selected media must be a playable video file, not a still image.")
            )
        }

        var verifiedDurationMs = durationMs
        var verifiedTrimEndMs = trimEndMs
        if (!isPhoto && existingVideoUrl.isNullOrBlank()) {
            val verifiedRes = com.example.core.camera.VideoFileValidator.verifyVideoReadyForUpload(
                contentResolver = contentResolver,
                videoUri = videoUri,
                expectAudio = false
            )
            if (verifiedRes.isFailure) {
                return@withContext Result.failure(
                    verifiedRes.exceptionOrNull()
                        ?: IllegalStateException("Video file failed pre-upload verification.")
                )
            }
            val verifiedMeta = verifiedRes.getOrThrow()
            if (verifiedMeta.durationMs > 0L) {
                val isUntrimmed = trimStartMs == 0L &&
                    (trimEndMs <= 0L || trimEndMs >= verifiedMeta.durationMs - 250L)
                if (verifiedDurationMs <= 0L || isUntrimmed) {
                    verifiedDurationMs = verifiedMeta.durationMs
                    if (trimStartMs == 0L) {
                        verifiedTrimEndMs = verifiedMeta.durationMs
                    }
                }
            }
        }

        val requestedPrivacy = privacy.lowercase()
            .takeIf { it in setOf("public", "friends", "private") } ?: "public"

        val safeKey = uploadKey.replace(Regex("[^A-Za-z0-9_-]"), "").ifBlank { UUID.randomUUID().toString() }
        val cleanHash = contentHash?.trim()?.lowercase()?.replace(Regex("[^a-f0-9]"), "")?.takeIf { it.length >= 16 }
        val assetKey = cleanHash ?: safeKey

        val detectedPhotoMime = if (isPhoto) {
            contentResolver.getType(videoUri)?.lowercase()?.substringBefore(';')?.trim()
                ?.takeIf { it.startsWith("image/") }
                ?: when {
                    cleanInputUri.endsWith(".png") -> "image/png"
                    cleanInputUri.endsWith(".webp") -> "image/webp"
                    else -> "image/jpeg"
                }
        } else {
            "video/mp4"
        }
        val ext = if (isPhoto) {
            when {
                detectedPhotoMime.contains("png") -> "png"
                detectedPhotoMime.contains("webp") -> "webp"
                else -> "jpg"
            }
        } else {
            "mp4"
        }
        val mime = if (isPhoto) detectedPhotoMime else "video/mp4"

        var resolvedR2ObjectKey = existingR2ObjectKey?.trim().orEmpty()
        var resolvedOriginalFilename = ""
        var resolvedMimeType = mime
        var resolvedFileSizeBytes = 0L
        var resolvedUploadedAt: String? = null

        val videoPublicUrl = if (!existingVideoUrl.isNullOrBlank()) {
            onProgress(0.82f)
            existingVideoUrl
        } else if (!isPhoto) {
            onStatusUpdate("Uploading video to Cloudflare R2...")
            val r2UploadRes = client.uploadVideoToR2EdgeFunction(
                contentResolver = contentResolver,
                fileUri = videoUri,
                fileName = "vid_${assetKey}.mp4",
                mimeType = mime,
                isRetry = false,
                onProgress = { pct ->
                    val scaled = (pct * 0.82f).coerceIn(0.01f, 0.82f)
                    onProgress(scaled)
                    onStatusUpdate("Uploading video to R2 (${(scaled * 100).toInt()}%)...")
                }
            )
            if (r2UploadRes.isFailure) {
                return@withContext Result.failure(
                    r2UploadRes.exceptionOrNull() ?: IllegalStateException("Cloudflare R2 upload failed")
                )
            }
            val r2Result = r2UploadRes.getOrThrow()
            resolvedR2ObjectKey = r2Result.objectKey
            resolvedOriginalFilename = r2Result.originalFileName
            resolvedMimeType = r2Result.mimeType.ifBlank { mime }
            resolvedFileSizeBytes = r2Result.fileSizeBytes
            resolvedUploadedAt = r2Result.uploadedAt.ifBlank { Instant.now().toString() }
            onR2ObjectKeyResolved(resolvedR2ObjectKey)
            onStageUrlsResolved(r2Result.playbackUrl, existingThumbUrl.orEmpty())
            r2Result.playbackUrl
        } else {
            onStatusUpdate("Uploading photo to Cloudflare R2...")
            val r2PhotoRes = client.uploadMediaToR2EdgeFunction(
                contentResolver = contentResolver,
                fileUri = videoUri,
                folder = R2MediaFolder.PHOTOS,
                fileName = "photo_${assetKey}.$ext",
                mimeType = mime,
                isRetry = false,
                onProgress = { pct ->
                    val scaled = (pct * 0.82f).coerceIn(0.01f, 0.82f)
                    onProgress(scaled)
                    onStatusUpdate("Uploading photo to R2 (${(scaled * 100).toInt()}%)...")
                }
            )
            if (r2PhotoRes.isFailure) {
                return@withContext Result.failure(
                    r2PhotoRes.exceptionOrNull() ?: IllegalStateException("Cloudflare R2 photo upload failed")
                )
            }
            val r2Result = r2PhotoRes.getOrThrow()
            resolvedR2ObjectKey = r2Result.objectKey
            resolvedOriginalFilename = r2Result.originalFileName
            resolvedMimeType = r2Result.mimeType.ifBlank { mime }
            resolvedFileSizeBytes = r2Result.fileSizeBytes
            resolvedUploadedAt = r2Result.uploadedAt.ifBlank { Instant.now().toString() }
            onR2ObjectKeyResolved(resolvedR2ObjectKey)
            onStageUrlsResolved(r2Result.playbackUrl, existingThumbUrl.orEmpty())
            r2Result.playbackUrl
        }
        val cleanVideoPublicUrl = videoPublicUrl.lowercase().substringBefore('?')
        if (!isPhoto && (cleanVideoPublicUrl.endsWith(".jpg") || cleanVideoPublicUrl.endsWith(".jpeg") ||
                cleanVideoPublicUrl.endsWith(".png") || cleanVideoPublicUrl.endsWith(".webp"))
        ) {
            return@withContext Result.failure(
                IllegalStateException("Invalid video URL: expected a playable video file.")
            )
        }

        var resolvedThumbR2ObjectKey = existingThumbR2ObjectKey?.trim().orEmpty()
        var resolvedThumbMimeType = ""
        var resolvedThumbFileSizeBytes = 0L

        val thumbPublicUrl = if (!existingThumbUrl.isNullOrBlank()) {
            onProgress(0.90f)
            existingThumbUrl
        } else if (isPhoto) {
            resolvedThumbR2ObjectKey = resolvedR2ObjectKey
            resolvedThumbMimeType = resolvedMimeType
            resolvedThumbFileSizeBytes = resolvedFileSizeBytes
            videoPublicUrl
        } else {
            onStatusUpdate("Generating & uploading thumbnail to R2...")
            onProgress(0.85f)
            val thumbRes = extractAndUploadThumbnail(
                contentResolver = contentResolver,
                videoUri = videoUri,
                frameTimeMs = coverFrameMs,
                uploadKey = assetKey
            )
            if (thumbRes.isFailure) {
                return@withContext Result.failure(
                    thumbRes.exceptionOrNull() ?: IllegalStateException("Failed to upload video thumbnail to R2.")
                )
            }
            val thumbMeta = thumbRes.getOrNull()
            val generatedThumbUrl = thumbMeta?.playbackUrl.orEmpty()
            if (thumbMeta != null) {
                resolvedThumbR2ObjectKey = thumbMeta.objectKey
                resolvedThumbMimeType = thumbMeta.mimeType.ifBlank { "image/jpeg" }
                resolvedThumbFileSizeBytes = thumbMeta.fileSizeBytes
                onThumbR2ObjectKeyResolved(resolvedThumbR2ObjectKey)
            }
            onStageUrlsResolved(videoPublicUrl, generatedThumbUrl)
            onProgress(0.90f)
            generatedThumbUrl
        }

        val cleanTitle = title.trim()
        val cleanCaption = caption.trim()
        val combinedTextForTags = "$cleanTitle $cleanCaption"
        val extractedHashtags = Regex("#([A-Za-z0-9_\\u0980-\\u09FF]+)")
            .findAll(combinedTextForTags)
            .map { it.groupValues[1].lowercase() }
            .distinct()
            .toList()

        try {
            onStatusUpdate("Publishing...")
            onProgress(0.94f)

            val existingRows = runCatching {
                client.restApi.getVideoByUrl(
                    videoUrlFilter = "eq.$videoPublicUrl",
                    userIdFilter = "eq.${session.userId}"
                )
            }.getOrDefault(emptyList())
            if (existingRows.isNotEmpty()) {
                val existing = existingRows.first()
                if (!existing.moderationStatus.equals("approved", ignoreCase = true) ||
                    !existing.privacy.equals(requestedPrivacy, ignoreCase = true)
                ) {
                    runCatching {
                        client.restApi.updateVideo(
                            idFilter = "eq.${existing.id}",
                            updates = mapOf(
                                "privacy" to requestedPrivacy,
                                "moderation_status" to "approved"
                            )
                        )
                    }
                }
                val hydratedExisting = hydrateCreatorIfMissing(existing, session.userId)
                val resolvedExisting = resolveOwnerMediaUrlsIfPrivate(listOf(hydratedExisting), session.userId).first()
                onProgress(1f)
                onStatusUpdate("Published!")
                return@withContext Result.success(
                    resolvedExisting.copy(
                        privacy = requestedPrivacy,
                        moderationStatus = "approved",
                        createdAt = resolvedExisting.createdAt.ifBlank { Instant.now().toString() }
                    )
                )
            }

            val sanitizedSoundId = validSoundUuidOrNull(sound?.id)
            val resolvedSoundTitle = sound?.let {
                if (it.artist.isNotBlank() && !it.artist.equals("Phone Storage", ignoreCase = true)) {
                    "${it.title} - ${it.artist}"
                } else {
                    it.title
                }
            } ?: "Original Sound"

            val resolvedStorageProvider = "r2"
            val created = try {
                client.restApi.createVideo(
                    CreateVideoRequest(
                        userId = session.userId,
                        videoUrl = videoPublicUrl,
                        thumbnailUrl = thumbPublicUrl,
                        title = cleanTitle,
                        caption = cleanCaption,
                        hashtags = extractedHashtags,
                        category = category,
                        location = location.trim(),
                        privacy = requestedPrivacy,
                        soundId = sanitizedSoundId,
                        soundTitle = resolvedSoundTitle,
                        filterName = filterName,
                        overlayText = overlayText.trim(),
                        trimStartMs = if (isPhoto) 0L else trimStartMs,
                        trimEndMs = if (isPhoto) 0L else verifiedTrimEndMs,
                        durationMs = if (isPhoto) 5000L else verifiedDurationMs,
                        moderationStatus = "approved",
                        r2ObjectKey = resolvedR2ObjectKey,
                        storageProvider = resolvedStorageProvider,
                        originalFilename = resolvedOriginalFilename,
                        mimeType = resolvedMimeType,
                        fileSizeBytes = resolvedFileSizeBytes,
                        uploadedAt = resolvedUploadedAt ?: Instant.now().toString(),
                        thumbnailR2ObjectKey = resolvedThumbR2ObjectKey,
                        thumbnailMimeType = resolvedThumbMimeType,
                        thumbnailFileSizeBytes = resolvedThumbFileSizeBytes
                    )
                )
            } catch (e: HttpException) {
                if (e.code() == 400 || e.code() == 404) {
                    try {
                        client.restApi.createVideoBasicR2(
                            CreateVideoBasicR2Request(
                                userId = session.userId,
                                videoUrl = videoPublicUrl,
                                thumbnailUrl = thumbPublicUrl,
                                title = cleanTitle,
                                caption = cleanCaption,
                                hashtags = extractedHashtags,
                                category = category,
                                location = location.trim(),
                                privacy = requestedPrivacy,
                                soundId = sanitizedSoundId,
                                soundTitle = resolvedSoundTitle,
                                filterName = filterName,
                                overlayText = overlayText.trim(),
                                trimStartMs = if (isPhoto) 0L else trimStartMs,
                                trimEndMs = if (isPhoto) 0L else verifiedTrimEndMs,
                                durationMs = if (isPhoto) 5000L else verifiedDurationMs,
                                moderationStatus = "approved",
                                r2ObjectKey = resolvedR2ObjectKey,
                                storageProvider = resolvedStorageProvider
                            )
                        )
                    } catch (eBasic: HttpException) {
                        if (eBasic.code() == 400 || eBasic.code() == 404) {
                            try {
                                client.restApi.createVideoNoR2(
                                    CreateVideoNoR2Request(
                                        userId = session.userId,
                                        videoUrl = videoPublicUrl,
                                        thumbnailUrl = thumbPublicUrl,
                                        title = cleanTitle,
                                        caption = cleanCaption,
                                        hashtags = extractedHashtags,
                                        category = category,
                                        location = location.trim(),
                                        privacy = requestedPrivacy,
                                        soundId = sanitizedSoundId,
                                        soundTitle = resolvedSoundTitle,
                                        filterName = filterName,
                                        overlayText = overlayText.trim(),
                                        trimStartMs = if (isPhoto) 0L else trimStartMs,
                                        trimEndMs = if (isPhoto) 0L else verifiedTrimEndMs,
                                        durationMs = if (isPhoto) 5000L else verifiedDurationMs,
                                        moderationStatus = "approved"
                                    )
                                )
                            } catch (e2: HttpException) {
                                if (e2.code() == 400 || e2.code() == 404) {
                                    val mergedCaption = when {
                                        cleanTitle.isNotBlank() && cleanCaption.isNotBlank() -> "$cleanTitle\n$cleanCaption"
                                        cleanTitle.isNotBlank() -> cleanTitle
                                        else -> cleanCaption
                                    }
                                    client.restApi.createVideoLegacy(
                                        CreateVideoLegacyRequest(
                                            userId = session.userId,
                                            videoUrl = videoPublicUrl,
                                            thumbnailUrl = thumbPublicUrl,
                                            caption = mergedCaption,
                                            hashtags = extractedHashtags,
                                            category = category,
                                            location = location.trim(),
                                            privacy = requestedPrivacy,
                                            soundId = sanitizedSoundId,
                                            soundTitle = resolvedSoundTitle,
                                            filterName = filterName,
                                            overlayText = overlayText.trim(),
                                            trimStartMs = if (isPhoto) 0L else trimStartMs,
                                            trimEndMs = if (isPhoto) 0L else verifiedTrimEndMs,
                                            durationMs = if (isPhoto) 5000L else verifiedDurationMs
                                        )
                                    )
                                } else {
                                    throw e2
                                }
                            }
                        } else {
                            throw eBasic
                        }
                    }
                } else {
                    throw e
                }
            }
            extractedHashtags.forEach { tag ->
                runCatching {
                    client.restApi.upsertHashtag(
                        mapOf("tag" to tag, "videos_count" to 1, "views_count" to 1, "is_trending" to true)
                    )
                }
            }
            val item = created.firstOrNull()
                ?: return@withContext Result.failure(IllegalStateException("Video saved, but server returned empty response. Refresh feed to verify."))
            val hydrated = hydrateCreatorIfMissing(item, session.userId)
            val resolved = resolveOwnerMediaUrlsIfPrivate(listOf(hydrated), session.userId).first()
            onProgress(1f)
            onStatusUpdate("Published!")
            Result.success(
                resolved.copy(
                    privacy = requestedPrivacy,
                    moderationStatus = "approved",
                    r2ObjectKey = resolved.r2ObjectKey.ifBlank { resolvedR2ObjectKey },
                    storageProvider = resolved.storageProvider.ifBlank { resolvedStorageProvider },
                    originalFilename = resolved.originalFilename.ifBlank { resolvedOriginalFilename },
                    mimeType = resolved.mimeType.ifBlank { resolvedMimeType },
                    fileSizeBytes = if (resolved.fileSizeBytes > 0L) resolved.fileSizeBytes else resolvedFileSizeBytes,
                    uploadedAt = resolved.uploadedAt ?: resolvedUploadedAt,
                    thumbnailR2ObjectKey = resolved.thumbnailR2ObjectKey.ifBlank { resolvedThumbR2ObjectKey },
                    thumbnailMimeType = resolved.thumbnailMimeType.ifBlank { resolvedThumbMimeType },
                    thumbnailFileSizeBytes = if (resolved.thumbnailFileSizeBytes > 0L) resolved.thumbnailFileSizeBytes else resolvedThumbFileSizeBytes,
                    createdAt = resolved.createdAt.ifBlank { Instant.now().toString() }
                )
            )
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    private suspend fun hydrateCreatorIfMissing(video: VideoItem, userId: String): VideoItem {
        if (video.creator != null) return video
        val now = System.currentTimeMillis()
        userProfileCache[userId]?.takeIf { it.isFresh(now, DEFAULT_USER_STATE_CACHE_TTL_MS) }?.let { cached ->
            return video.copy(creator = cached.value)
        }
        val creator = runCatching {
            client.restApi.getUserById("eq.$userId", select = SupabaseSelectColumns.USER_SUMMARY_SELECT).firstOrNull()
        }.recoverCatching {
            client.restApi.getUserById("eq.$userId").firstOrNull()
        }.getOrNull()
        if (creator != null) {
            userProfileCache[userId] = TimedCacheEntry(creator, System.currentTimeMillis())
        }
        return if (creator != null) video.copy(creator = creator) else video
    }

    private suspend fun hydrateMissingCreators(videos: List<VideoItem>): List<VideoItem> {
        if (videos.isEmpty()) return videos
        val now = System.currentTimeMillis()
        val missingUserIds = videos
            .filter { it.creator == null && it.userId.isNotBlank() }
            .map { it.userId }
            .distinct()
        if (missingUserIds.isEmpty()) return videos
        val cachedCreators = mutableMapOf<String, UserProfile>()
        val uncachedUserIds = mutableListOf<String>()
        missingUserIds.forEach { uid ->
            val cached = userProfileCache[uid]?.takeIf { it.isFresh(now, DEFAULT_USER_STATE_CACHE_TTL_MS) }?.value
            if (cached != null) cachedCreators[uid] = cached else uncachedUserIds += uid
        }
        val fetchedCreators = if (uncachedUserIds.isNotEmpty()) {
            runCatching {
                client.restApi.getUsersByIds(
                    "in.(${uncachedUserIds.joinToString(",")})",
                    select = SupabaseSelectColumns.USER_SUMMARY_SELECT
                )
            }.recoverCatching {
                client.restApi.getUsersByIds("in.(${uncachedUserIds.joinToString(",")})")
            }.getOrDefault(emptyList()).associateBy { it.id }.also { map ->
                val stampedAt = System.currentTimeMillis()
                map.forEach { (id, profile) -> userProfileCache[id] = TimedCacheEntry(profile, stampedAt) }
            }
        } else {
            emptyMap()
        }
        val combined = cachedCreators + fetchedCreators
        if (combined.isEmpty()) return videos
        return videos.map { video ->
            if (video.creator == null) {
                val resolved = combined[video.userId]
                if (resolved != null) video.copy(creator = resolved) else video
            } else {
                video
            }
        }
    }

    // =========================================================================
    // DISCOVER & SEARCH
    // =========================================================================
    suspend fun searchDiscover(
        query: String,
        category: String,
        hashtag: String?,
        soundId: String?
    ): Result<Triple<List<VideoItem>, List<UserProfile>, List<HashtagItem>>> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext Result.success(Triple(emptyList(), emptyList(), emptyList()))
        }
        if (!isOnlineFlow.value) {
            return@withContext Result.failure(IllegalStateException("Internet Connection Failed"))
        }
        try {
            val session = preferences.getSessionSnapshot()
            val q = query.trim().removePrefix("#")
            val orVideoWithTitle = if (q.isNotBlank()) "(title.ilike.*$q*,caption.ilike.*$q*,location.ilike.*$q*)" else null
            val orVideoFallback = if (q.isNotBlank()) "(caption.ilike.*$q*,location.ilike.*$q*)" else null
            val catFilter = if (category != "All" && q.isBlank() && hashtag.isNullOrBlank()) "eq.$category" else null
            val tagFilter = hashtag?.takeIf { it.isNotBlank() }?.let { "cs.{${it.lowercase().removePrefix("#")}}" }
            val soundFilter = soundId?.takeIf { it.isNotBlank() }?.let { "eq.$it" }

            val videos = try {
                client.restApi.searchVideos(
                    orFilter = orVideoWithTitle,
                    categoryFilter = catFilter,
                    hashtagFilter = tagFilter,
                    soundIdFilter = soundFilter,
                    moderationStatus = "eq.approved"
                )
            } catch (e: HttpException) {
                if (e.code() == 400 || e.code() == 404) {
                    runCatching {
                        client.restApi.searchVideos(
                            orFilter = orVideoFallback,
                            categoryFilter = catFilter,
                            hashtagFilter = tagFilter,
                            soundIdFilter = soundFilter,
                            moderationStatus = null,
                            select = "*"
                        )
                    }.getOrElse { throw e }
                } else throw e
            }
            val blockedIds = if (session.isLoggedIn) getCachedBlockedIds(session.userId) else emptySet()
            val followingIds = if (session.isLoggedIn) getCachedFollowingIds(session.userId) else emptySet()
            val likedIds = if (session.isLoggedIn) getCachedLikedIds(session.userId) else emptySet()
            val savedIds = if (session.isLoggedIn) getCachedSavedIds(session.userId) else emptySet()

            val creatorHydrated = hydrateMissingCreators(videos)
            val hydratedVideos = creatorHydrated
                .filter {
                    it.userId !in blockedIds &&
                        it.creator?.isBlocked != true &&
                        it.moderationStatus.equals("approved", ignoreCase = true)
                }
                .map { video ->
                    video.copy(
                        isLiked = video.id in likedIds,
                        isSaved = video.id in savedIds,
                        isFollowingCreator = video.userId in followingIds
                    )
                }

            val videosWithCounts = hydrateActualCommentCounts(hydratedVideos)
            val users = runCatching {
                if (q.isNotBlank()) {
                    client.restApi.searchUsers(
                        "(username.ilike.*$q*,display_name.ilike.*$q*)",
                        select = SupabaseSelectColumns.USER_SUMMARY_SELECT
                    )
                } else {
                    client.restApi.getUsers(
                        select = SupabaseSelectColumns.USER_SUMMARY_SELECT,
                        limit = 20
                    )
                }
            }.getOrDefault(emptyList())
            val hashtags = runCatching { client.restApi.getHashtags() }.getOrDefault(emptyList())
            Result.success(Triple(videosWithCounts, users, hashtags))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun getSounds(): List<SoundItem> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext emptyList()
        runCatching { client.restApi.getSounds() }.getOrDefault(emptyList())
    }

    suspend fun getSoundById(soundId: String): SoundItem? = withContext(Dispatchers.IO) {
        val cleanId = soundId.trim()
        if (cleanId.isBlank() || !SupabaseConfig.isConfigured) return@withContext null
        runCatching { client.restApi.getSounds().firstOrNull { it.id == cleanId } }.getOrNull()
    }

    // =========================================================================
    // PROFILE, WALLET & MONETIZATION
    // =========================================================================
    suspend fun getUserProfile(userId: String): Result<UserProfile> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        val now = System.currentTimeMillis()
        userProfileCache[userId]?.takeIf { it.isFresh(now, DEFAULT_USER_STATE_CACHE_TTL_MS) }?.let { cached ->
            return@withContext Result.success(cached.value)
        }
        try {
            val users = runCatching {
                client.restApi.getUserById("eq.$userId", select = SupabaseSelectColumns.USER_SUMMARY_SELECT)
            }.getOrElse {
                client.restApi.getUserById("eq.$userId")
            }
            users.firstOrNull()?.let { profile ->
                userProfileCache[userId] = TimedCacheEntry(profile, System.currentTimeMillis())
                Result.success(profile)
            } ?: Result.failure(IllegalStateException("User not found"))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    private fun extractVideoDurationMs(contentResolver: ContentResolver, videoUri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        var tempCopy: File? = null
        return try {
            val configured = runCatching {
                contentResolver.openFileDescriptor(videoUri, "r")?.use { pfd ->
                    retriever.setDataSource(pfd.fileDescriptor)
                    true
                } ?: false
            }.getOrDefault(false)
            if (!configured) {
                val copied = File.createTempFile("blade_dur_", ".mp4")
                tempCopy = copied
                contentResolver.openInputStream(videoUri)?.use { input ->
                    copied.outputStream().use { out -> input.copyTo(out) }
                }
                if (copied.length() > 0L) {
                    retriever.setDataSource(copied.absolutePath)
                }
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
            runCatching { tempCopy?.delete() }
        }
    }

    private suspend fun extractAndUploadThumbnail(
        contentResolver: ContentResolver,
        videoUri: Uri,
        frameTimeMs: Long = 500L,
        uploadKey: String = UUID.randomUUID().toString()
    ): Result<R2UploadResult?> {
        var tempThumbFile: File? = null
        var tempVideoCopy: File? = null
        val retriever = MediaMetadataRetriever()
        return try {
            var sourceReady = runCatching {
                contentResolver.openFileDescriptor(videoUri, "r")?.use { pfd ->
                    retriever.setDataSource(pfd.fileDescriptor)
                    true
                } ?: false
            }.getOrDefault(false)

            if (!sourceReady) {
                val copied = File.createTempFile("blade_src_vid_", ".mp4")
                tempVideoCopy = copied
                contentResolver.openInputStream(videoUri)?.use { input ->
                    copied.outputStream().use { out -> input.copyTo(out) }
                }
                if (copied.length() > 0L) {
                    retriever.setDataSource(copied.absolutePath)
                    sourceReady = true
                }
            }
            if (!sourceReady) return Result.success(null)

            val candidateTimesUs = listOf(
                frameTimeMs.coerceAtLeast(0L) * 1000L,
                500_000L,
                1_000_000L,
                0L
            ).distinct()
            var frame: Bitmap? = null
            for (tUs in candidateTimesUs) {
                frame = retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (frame != null) break
            }
            if (frame == null) {
                frame = retriever.frameAtTime
            }
            val bitmap = frame ?: return Result.success(null)

            val extractedFile = File.createTempFile("blade_thumb_", ".jpg").also { file ->
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 84, out)
                }
                bitmap.recycle()
            }
            tempThumbFile = extractedFile
            val thumbUri = Uri.fromFile(extractedFile)
            val safeThumbKey = uploadKey.replace(Regex("[^A-Za-z0-9_-]"), "").ifBlank { UUID.randomUUID().toString() }
            client.uploadMediaToR2EdgeFunction(
                contentResolver = contentResolver,
                fileUri = thumbUri,
                folder = R2MediaFolder.THUMBNAILS,
                fileName = "thumb_${safeThumbKey}.jpg",
                mimeType = "image/jpeg",
                onProgress = {}
            ).map { it as R2UploadResult? }
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { retriever.release() }
            runCatching { tempThumbFile?.delete() }
            runCatching { tempVideoCopy?.delete() }
        }
    }

    suspend fun getUserVideos(userId: String): List<VideoItem> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext emptyList()
        val raw = try {
            client.restApi.getVideosByUser("eq.$userId")
        } catch (e: HttpException) {
            if (e.code() == 400 || e.code() == 404) {
                runCatching { client.restApi.getVideosByUser("eq.$userId", select = "*") }
                    .getOrDefault(emptyList())
            } else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val creator = raw.firstOrNull()?.creator
            ?: runCatching {
                client.restApi.getUserById("eq.$userId", select = SupabaseSelectColumns.USER_SUMMARY_SELECT).firstOrNull()
            }.getOrNull()
        val session = preferences.getSessionSnapshot()
        val likedIds = if (session.isLoggedIn) getCachedLikedIds(session.userId) else emptySet()
        val savedIds = if (session.isLoggedIn) getCachedSavedIds(session.userId) else emptySet()
        val mapped = raw
            .filter { video ->
                val isOwner = session.isLoggedIn && video.userId == session.userId
                !video.moderationStatus.equals("rejected", ignoreCase = true) &&
                    (isOwner ||
                        (video.moderationStatus.equals("approved", ignoreCase = true) &&
                            !video.privacy.equals("private", ignoreCase = true)))
            }
            .map { video ->
                video.copy(
                    creator = video.creator ?: creator,
                    isLiked = video.id in likedIds,
                    isSaved = video.id in savedIds
                )
            }
        val withCounts = hydrateActualCommentCounts(mapped)
        if (session.isLoggedIn) resolveOwnerMediaUrlsIfPrivate(withCounts, session.userId) else withCounts
    }

    suspend fun getUserLikedVideos(userId: String): List<VideoItem> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext emptyList()
        val session = preferences.getSessionSnapshot()
        val likedIds = if (session.isLoggedIn && session.userId == userId) {
            getCachedLikedIds(userId).toList()
        } else {
            runCatching {
                client.restApi.getLikesForUser("eq.$userId").map { it.videoId }.distinct()
            }.getOrDefault(emptyList())
        }
        if (likedIds.isEmpty()) return@withContext emptyList()
        val filter = "in.(${likedIds.joinToString(",")})"
        val raw = try {
            client.restApi.getVideosByIds(filter)
        } catch (e: HttpException) {
            if (e.code() == 400 || e.code() == 404) {
                runCatching { client.restApi.getVideosByIds(filter, select = "*") }
                    .getOrDefault(emptyList())
            } else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val myLiked = if (session.isLoggedIn) {
            if (session.userId == userId) likedIds.toSet() else getCachedLikedIds(session.userId)
        } else emptySet()
        val mySaved = if (session.isLoggedIn) getCachedSavedIds(session.userId) else emptySet()
        val hydratedLiked = hydrateMissingCreators(raw)
            .filter { video ->
                val isOwner = session.isLoggedIn && video.userId == session.userId
                !video.moderationStatus.equals("rejected", ignoreCase = true) &&
                    (isOwner ||
                        (video.moderationStatus.equals("approved", ignoreCase = true) &&
                            !video.privacy.equals("private", ignoreCase = true)))
            }
        val withCounts = hydrateActualCommentCounts(
            hydratedLiked.map { v -> v.copy(isLiked = v.id in myLiked, isSaved = v.id in mySaved) }
        )
        if (session.isLoggedIn) resolveOwnerMediaUrlsIfPrivate(withCounts, session.userId) else withCounts
    }

    suspend fun getUserSavedVideos(userId: String): List<VideoItem> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext emptyList()
        val session = preferences.getSessionSnapshot()
        val savedIds = if (session.isLoggedIn && session.userId == userId) {
            getCachedSavedIds(userId).toList()
        } else {
            runCatching {
                client.restApi.getSavedForUser("eq.$userId").map { it.videoId }.distinct()
            }.getOrDefault(emptyList())
        }
        if (savedIds.isEmpty()) return@withContext emptyList()
        val filter = "in.(${savedIds.joinToString(",")})"
        val raw = try {
            client.restApi.getVideosByIds(filter)
        } catch (e: HttpException) {
            if (e.code() == 400 || e.code() == 404) {
                runCatching { client.restApi.getVideosByIds(filter, select = "*") }
                    .getOrDefault(emptyList())
            } else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val myLiked = if (session.isLoggedIn) getCachedLikedIds(session.userId) else emptySet()
        val mySaved = if (session.isLoggedIn) {
            if (session.userId == userId) savedIds.toSet() else getCachedSavedIds(session.userId)
        } else emptySet()
        val hydratedSaved = hydrateMissingCreators(raw)
            .filter { video ->
                val isOwner = session.isLoggedIn && video.userId == session.userId
                !video.moderationStatus.equals("rejected", ignoreCase = true) &&
                    (isOwner ||
                        (video.moderationStatus.equals("approved", ignoreCase = true) &&
                            !video.privacy.equals("private", ignoreCase = true)))
            }
        val withCounts = hydrateActualCommentCounts(
            hydratedSaved.map { v -> v.copy(isLiked = v.id in myLiked, isSaved = v.id in mySaved) }
        )
        if (session.isLoggedIn) resolveOwnerMediaUrlsIfPrivate(withCounts, session.userId) else withCounts
    }

    suspend fun isFollowingUser(targetUserId: String): Boolean = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn || !SupabaseConfig.isConfigured || session.userId == targetUserId) {
            return@withContext false
        }
        targetUserId in getCachedFollowingIds(session.userId)
    }

    suspend fun getFollowerProfiles(userId: String): Result<List<UserProfile>> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext Result.success(emptyList())
        try {
            val ids = client.restApi.getFollowerIds("eq.$userId").map { it.followerId }.distinct()
            if (ids.isEmpty()) return@withContext Result.success(emptyList())
            val users = client.restApi.getUsersByIds("in.(${ids.joinToString(",")})")
            Result.success(users)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun getFollowingProfiles(userId: String): Result<List<UserProfile>> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext Result.success(emptyList())
        try {
            val ids = client.restApi.getFollowingIds("eq.$userId").map { it.followingId }.distinct()
            if (ids.isEmpty()) return@withContext Result.success(emptyList())
            val users = client.restApi.getUsersByIds("in.(${ids.joinToString(",")})")
            Result.success(users)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    private suspend fun uploadAvatarToR2(
        photoUri: Uri,
        contentResolver: ContentResolver
    ): Result<R2UploadResult> {
        val rawMime = contentResolver.getType(photoUri)?.lowercase()?.substringBefore(';')?.trim()
        val mimeType = rawMime?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
        val ext = when {
            mimeType.contains("png", ignoreCase = true) -> "png"
            mimeType.contains("webp", ignoreCase = true) -> "webp"
            else -> "jpg"
        }
        val hashPrefix = runCatching {
            com.example.core.camera.VideoFileValidator.computeSha256Hex(contentResolver, photoUri)
        }.getOrNull()?.take(16)?.takeIf { it.length >= 12 }
        val suffix = hashPrefix ?: "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        return client.uploadMediaToR2EdgeFunction(
            contentResolver = contentResolver,
            fileUri = photoUri,
            folder = R2MediaFolder.AVATARS,
            fileName = "avatar_${suffix}.$ext",
            mimeType = mimeType,
            onProgress = {}
        )
    }

    suspend fun updateProfile(
        displayName: String,
        username: String,
        bio: String,
        isPrivate: Boolean,
        newAvatarUri: Uri?,
        contentResolver: ContentResolver
    ): Result<UserProfile> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Not signed in"))

        val baseUpdates = mutableMapOf<String, Any>(
            "display_name" to displayName.trim(),
            "username" to username.trim().lowercase().replace(Regex("[^a-z0-9_.]"), ""),
            "bio" to bio.trim(),
            "is_private" to isPrivate
        )
        val fullUpdates = baseUpdates.toMutableMap()
        if (newAvatarUri != null) {
            val uploadRes = uploadAvatarToR2(newAvatarUri, contentResolver)
            if (uploadRes.isFailure) {
                return@withContext Result.failure(
                    uploadRes.exceptionOrNull() ?: IllegalStateException("Profile photo upload failed")
                )
            }
            val r2 = uploadRes.getOrThrow()
            baseUpdates["avatar_url"] = r2.playbackUrl
            fullUpdates["avatar_url"] = r2.playbackUrl
            fullUpdates["avatar_r2_object_key"] = r2.objectKey
            fullUpdates["avatar_original_filename"] = r2.originalFileName
            fullUpdates["avatar_mime_type"] = r2.mimeType
            fullUpdates["avatar_file_size_bytes"] = r2.fileSizeBytes
            fullUpdates["avatar_uploaded_at"] = r2.uploadedAt.ifBlank { Instant.now().toString() }
        }
        try {
            val updated = try {
                client.restApi.updateUserProfile("eq.${session.userId}", fullUpdates)
            } catch (e: HttpException) {
                if ((e.code() == 400 || e.code() == 404) && newAvatarUri != null) {
                    client.restApi.updateUserProfile("eq.${session.userId}", baseUpdates)
                } else {
                    throw e
                }
            }
            val profile = updated.firstOrNull()
                ?: client.restApi.getUserById("eq.${session.userId}").firstOrNull()
                ?: return@withContext Result.failure(IllegalStateException("Profile not found"))
            userProfileCache[profile.id] = TimedCacheEntry(profile, System.currentTimeMillis())
            Result.success(profile)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun updateAccountPrivacy(isPrivate: Boolean): Result<UserProfile> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Not signed in"))
        try {
            val updated = client.restApi.updateUserProfile(
                "eq.${session.userId}",
                mapOf("is_private" to isPrivate)
            )
            val profile = updated.firstOrNull()
                ?: client.restApi.getUserById("eq.${session.userId}").firstOrNull()
                ?: return@withContext Result.failure(IllegalStateException("Profile not found"))
            userProfileCache[profile.id] = TimedCacheEntry(profile, System.currentTimeMillis())
            Result.success(profile)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun uploadProfilePhoto(
        photoUri: Uri,
        contentResolver: ContentResolver
    ): Result<UserProfile> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to upload a profile photo"))
        if (!SupabaseConfig.isConfigured) return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))

        val uploadRes = uploadAvatarToR2(photoUri, contentResolver)
        if (uploadRes.isFailure) {
            return@withContext Result.failure(
                uploadRes.exceptionOrNull() ?: IllegalStateException("Profile photo upload failed")
            )
        }
        val r2 = uploadRes.getOrThrow()
        val richUpdates = mapOf<String, Any>(
            "avatar_url" to r2.playbackUrl,
            "avatar_r2_object_key" to r2.objectKey,
            "avatar_original_filename" to r2.originalFileName,
            "avatar_mime_type" to r2.mimeType,
            "avatar_file_size_bytes" to r2.fileSizeBytes,
            "avatar_uploaded_at" to r2.uploadedAt.ifBlank { Instant.now().toString() }
        )
        try {
            val updated = try {
                client.restApi.updateUserProfile("eq.${session.userId}", richUpdates)
            } catch (e: HttpException) {
                if (e.code() == 400 || e.code() == 404) {
                    client.restApi.updateUserProfile(
                        "eq.${session.userId}",
                        mapOf("avatar_url" to r2.playbackUrl)
                    )
                } else {
                    throw e
                }
            }
            val profile = updated.firstOrNull()
                ?: client.restApi.getUserById("eq.${session.userId}").firstOrNull()
                ?: return@withContext Result.failure(IllegalStateException("Profile not found"))
            userProfileCache[profile.id] = TimedCacheEntry(profile, System.currentTimeMillis())
            Result.success(profile)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun requestUserVerification(): Result<UserProfile> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in first"))
        if (!SupabaseConfig.isConfigured) return@withContext Result.failure(IllegalStateException("Supabase is not configured in Secrets."))
        try {
            try {
                val resp = client.restApi.requestUserVerification()
                if (!resp.isSuccessful) throw HttpException(resp)
            } catch (e: HttpException) {
                if (e.code() != 404 && e.code() != 400) throw e
                val updated = client.restApi.updateUserProfile(
                    "eq.${session.userId}",
                    mapOf("verification_status" to "pending", "is_verified" to false)
                )
                if (updated.isEmpty()) {
                    throw IllegalStateException("Unable to submit verification request.")
                }
            }
            val profile = client.restApi.getUserById("eq.${session.userId}").firstOrNull()
                ?: return@withContext Result.failure(IllegalStateException("Profile not found"))
            Result.success(profile)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun getGifts(): List<GiftItem> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext emptyList()
        runCatching { client.restApi.getGifts() }.getOrDefault(emptyList())
    }

    suspend fun sendGift(receiverId: String, videoId: String, gift: GiftItem): Result<Int> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to send gifts"))
        try {
            val remaining = client.restApi.sendVirtualGift(
                mapOf(
                    "p_receiver_id" to receiverId,
                    "p_video_id" to videoId,
                    "p_coins" to gift.coinCost,
                    "p_gift_name" to gift.name
                )
            )
            Result.success(remaining)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun claimRewardCoins(amount: Int, source: String): Result<Int> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to claim coins"))
        try {
            val newBalance = client.restApi.claimRewardCoins(
                mapOf("p_coins" to amount, "p_source" to source)
            )
            Result.success(newBalance)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun getTransactions(): List<TransactionItem> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn || !SupabaseConfig.isConfigured) return@withContext emptyList()
        runCatching {
            client.restApi.getTransactions("(sender_id.eq.${session.userId},receiver_id.eq.${session.userId})")
        }.getOrDefault(emptyList())
    }

    // =========================================================================
    // INBOX: NOTIFICATIONS & DIRECT MESSAGING
    // =========================================================================
    suspend fun getNotifications(markAsRead: Boolean = true): Result<List<NotificationItem>> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn || !SupabaseConfig.isConfigured) return@withContext Result.success(emptyList())
        try {
            val list = try {
                client.restApi.getNotifications("eq.${session.userId}")
            } catch (e: HttpException) {
                if (e.code() == 400 || e.code() == 404) {
                    runCatching {
                        client.restApi.getNotifications("eq.${session.userId}", select = "*")
                    }.getOrElse { throw e }
                } else throw e
            }
            if (markAsRead) {
                preferences.markNotificationsSeen(session.userId, list.map { it.id })
                runCatching { client.restApi.markAllNotificationsRead("eq.${session.userId}") }
                Result.success(list.map { it.copy(isRead = true) })
            } else {
                val seenIds = preferences.getSeenNotificationIds(session.userId)
                val (normalized, staleIds) = reconcileNotificationsWithSeen(list, seenIds)
                if (staleIds.isNotEmpty()) {
                    staleIds.forEach { staleId ->
                        runCatching { client.restApi.markNotificationRead("eq.$staleId") }
                    }
                }
                Result.success(normalized)
            }
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun markNotificationRead(notificationId: String): Boolean = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext false
        preferences.markNotificationsSeen(session.userId, listOf(notificationId))
        if (!SupabaseConfig.isConfigured) return@withContext false
        val singleRes = runCatching {
            client.restApi.markNotificationRead("eq.$notificationId")
        }.getOrNull()
        if (singleRes?.isSuccessful == true) return@withContext true
        val fallbackRes = runCatching {
            client.restApi.markAllNotificationsRead("eq.${session.userId}")
        }.getOrNull()
        fallbackRes?.isSuccessful == true
    }

    suspend fun getUnreadNotificationsCount(): Int = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn || !SupabaseConfig.isConfigured) return@withContext 0
        val seenIds = preferences.getSeenNotificationIds(session.userId)
        getNotifications(markAsRead = false).getOrNull()?.count { !it.isRead && it.id !in seenIds } ?: 0
    }

    suspend fun getUnreadInboxCount(): Int = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn || !SupabaseConfig.isConfigured) return@withContext 0
        val rpcCount = runCatching { client.restApi.getUnreadInboxCount() }.getOrNull()
        if (rpcCount == 0) return@withContext 0

        val seenNotifIds = preferences.getSeenNotificationIds(session.userId)
        val seenMsgIds = preferences.getSeenMessageIds(session.userId)

        val unreadNotifs = getNotifications(markAsRead = false).getOrNull()
            ?.count { !it.isRead && it.id !in seenNotifIds }
            ?: 0

        val unreadMessages = runCatching {
            val convIds = client.restApi
                .getConversations("(participant_one.eq.${session.userId},participant_two.eq.${session.userId})")
                .map { it.id }
                .toSet()
            if (convIds.isEmpty()) {
                0
            } else {
                val rawUnread = client.restApi
                    .getUnreadMessagesForRecipient(notSenderFilter = "neq.${session.userId}")
                    .filter { it.conversationId in convIds }
                val (genuinelyUnread, staleByConv) = partitionUnreadMessagesWithSeen(rawUnread, seenMsgIds)
                staleByConv.forEach { (convId, rows) ->
                    runCatching { markConversationRead(convId, rows.map { it.id }) }
                }
                genuinelyUnread.size
            }
        }.getOrElse {
            (rpcCount ?: 0) - unreadNotifs
        }
        (unreadNotifs + unreadMessages.coerceAtLeast(0)).coerceAtLeast(0)
    }

    suspend fun getConversations(): Result<List<ConversationItem>> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn || !SupabaseConfig.isConfigured) return@withContext Result.success(emptyList())
        try {
            runCatching { markInboxDelivered() }
            val seenMsgIds = preferences.getSeenMessageIds(session.userId)
            val raw = client.restApi.getConversations("(participant_one.eq.${session.userId},participant_two.eq.${session.userId})")
            val rawUnreadRows = runCatching {
                client.restApi.getUnreadMessagesForRecipient(notSenderFilter = "neq.${session.userId}")
            }.getOrDefault(emptyList())

            val (genuinelyUnread, staleByConv) = partitionUnreadMessagesWithSeen(rawUnreadRows, seenMsgIds)
            staleByConv.forEach { (convId, rows) ->
                runCatching { markConversationRead(convId, rows.map { it.id }) }
            }

            val unreadByConv = genuinelyUnread
                .groupBy { it.conversationId }
                .mapValues { it.value.size }

            val hydrated = raw.map { conv ->
                val otherId = if (conv.participantOne == session.userId) conv.participantTwo else conv.participantOne
                val otherUser = runCatching { client.restApi.getUserById("eq.$otherId").firstOrNull() }.getOrNull()
                conv.copy(
                    otherUser = otherUser,
                    unreadCount = unreadByConv[conv.id] ?: 0
                )
            }
            Result.success(hydrated)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun getConversationById(conversationId: String): ConversationItem? = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn || !SupabaseConfig.isConfigured) return@withContext null
        runCatching {
            val conv = client.restApi.getConversations("(participant_one.eq.${session.userId},participant_two.eq.${session.userId})")
                .firstOrNull { it.id == conversationId } ?: return@runCatching null
            val otherId = if (conv.participantOne == session.userId) conv.participantTwo else conv.participantOne
            val otherUser = runCatching { client.restApi.getUserById("eq.$otherId").firstOrNull() }.getOrNull()
            conv.copy(otherUser = otherUser)
        }.getOrNull()
    }

    suspend fun startOrGetConversation(targetUserId: String): Result<ConversationItem> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to message creators"))
        try {
            val existing = client.restApi.getConversations("(participant_one.eq.${session.userId},participant_two.eq.${session.userId})")
                .firstOrNull {
                    (it.participantOne == session.userId && it.participantTwo == targetUserId) ||
                        (it.participantTwo == session.userId && it.participantOne == targetUserId)
                }
            if (existing != null) {
                val other = runCatching { client.restApi.getUserById("eq.$targetUserId").firstOrNull() }.getOrNull()
                return@withContext Result.success(existing.copy(otherUser = other))
            }
            val created = client.restApi.createConversation(
                CreateConversationRequest(
                    participantOne = session.userId,
                    participantTwo = targetUserId
                )
            ).first()
            val other = runCatching { client.restApi.getUserById("eq.$targetUserId").firstOrNull() }.getOrNull()
            Result.success(created.copy(otherUser = other))
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    @Volatile
    private var messagesSupportsRichColumns: Boolean = true

    @Volatile
    private var messagesSupportsR2Columns: Boolean = true

    suspend fun getMessages(conversationId: String): Result<List<MessageItem>> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext Result.success(emptyList())
        try {
            val list = client.restApi.getMessages("eq.$conversationId").map { it.normalized() }
            Result.success(list)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun uploadChatImageToR2(
        contentResolver: ContentResolver,
        imageUri: Uri
    ): Result<R2UploadResult> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to send photos"))
        val detectedMime = contentResolver.getType(imageUri)?.lowercase()?.substringBefore(';')?.trim()
            ?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
        val ext = when {
            detectedMime.contains("png") -> "png"
            detectedMime.contains("webp") -> "webp"
            detectedMime.contains("gif") -> "gif"
            else -> "jpg"
        }
        val fileName = "chat_img_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$ext"
        client.uploadMediaToR2EdgeFunction(
            contentResolver = contentResolver,
            fileUri = imageUri,
            folder = R2MediaFolder.CHAT_MEDIA,
            fileName = fileName,
            mimeType = detectedMime,
            onProgress = {}
        )
    }

    suspend fun uploadChatImage(
        contentResolver: ContentResolver,
        imageUri: Uri
    ): Result<String> = uploadChatImageToR2(contentResolver, imageUri).map { it.playbackUrl }

    suspend fun uploadChatVoiceToR2(
        contentResolver: ContentResolver,
        voiceFile: File
    ): Result<R2UploadResult> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to send voice messages"))
        if (!voiceFile.exists() || voiceFile.length() <= 0L) {
            return@withContext Result.failure(IllegalStateException("Recorded voice message is empty"))
        }
        val uri = Uri.fromFile(voiceFile)
        val fileName = "chat_voice_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.m4a"
        client.uploadMediaToR2EdgeFunction(
            contentResolver = contentResolver,
            fileUri = uri,
            folder = R2MediaFolder.CHAT_MEDIA,
            fileName = fileName,
            mimeType = "audio/mp4",
            onProgress = {}
        )
    }

    suspend fun uploadChatVoice(
        contentResolver: ContentResolver,
        voiceFile: File
    ): Result<String> = uploadChatVoiceToR2(contentResolver, voiceFile).map { it.playbackUrl }

    suspend fun sendMessage(
        conversationId: String,
        content: String,
        clientId: String = UUID.randomUUID().toString(),
        messageType: String = "text",
        mediaUrl: String = "",
        mediaDurationMs: Long = 0L,
        mediaR2ObjectKey: String = "",
        mediaOriginalFilename: String = "",
        mediaMimeType: String = "",
        mediaFileSizeBytes: Long = 0L,
        mediaUploadedAt: String? = null,
        storageProvider: String = if (mediaUrl.startsWith("http", ignoreCase = true) && !mediaUrl.contains("/storage/v1/")) "r2" else "supabase"
    ): Result<MessageItem> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to send messages"))
        val cleanContent = content.trim()
        val r2Request = CreateMessageWithR2Request(
            conversationId = conversationId,
            senderId = session.userId,
            clientId = clientId,
            messageType = messageType,
            content = cleanContent,
            mediaUrl = mediaUrl,
            mediaDurationMs = mediaDurationMs,
            status = "sent",
            mediaR2ObjectKey = mediaR2ObjectKey,
            mediaOriginalFilename = mediaOriginalFilename,
            mediaMimeType = mediaMimeType,
            mediaFileSizeBytes = mediaFileSizeBytes,
            mediaUploadedAt = mediaUploadedAt,
            storageProvider = storageProvider
        )
        val request = CreateMessageRequest(
            conversationId = conversationId,
            senderId = session.userId,
            clientId = clientId,
            messageType = messageType,
            content = cleanContent,
            mediaUrl = mediaUrl,
            mediaDurationMs = mediaDurationMs,
            status = "sent"
        )
        val legacyContent = MessageItem.encodeLegacyContent(
            messageType = messageType,
            content = cleanContent,
            mediaUrl = mediaUrl,
            mediaDurationMs = mediaDurationMs
        )
        val legacyRequest = CreateMessageLegacyRequest(
            conversationId = conversationId,
            senderId = session.userId,
            content = legacyContent
        )
        try {
            val insertedRaw = if (messagesSupportsRichColumns) {
                try {
                    if (mediaUrl.isNotBlank() && messagesSupportsR2Columns) {
                        try {
                            client.restApi.sendMessageWithR2(r2Request).first()
                        } catch (eR2: HttpException) {
                            if (eR2.code() == 400 || eR2.code() == 404) {
                                messagesSupportsR2Columns = false
                                client.restApi.sendMessage(request).first()
                            } else {
                                throw eR2
                            }
                        }
                    } else {
                        client.restApi.sendMessage(request).first()
                    }
                } catch (e: HttpException) {
                    when (e.code()) {
                        409 -> {
                            if (clientId.isNotBlank()) {
                                client.restApi.getMessageByClientId("eq.$conversationId", "eq.$clientId").firstOrNull()
                                    ?: throw e
                            } else throw e
                        }
                        400, 404 -> {
                            // Schema cache missing rich columns (e.g. client_id / message_type) — fall back seamlessly
                            val legacyRow = client.restApi.sendMessageLegacy(legacyRequest).first()
                            messagesSupportsRichColumns = false
                            legacyRow
                        }
                        else -> throw e
                    }
                } catch (e: Exception) {
                    // Slow-network safeguard: verify whether server already committed this client_id before failing
                    if (clientId.isNotBlank()) {
                        val alreadySaved = runCatching {
                            client.restApi.getMessageByClientId("eq.$conversationId", "eq.$clientId").firstOrNull()
                        }.getOrNull()
                        if (alreadySaved != null) alreadySaved else throw e
                    } else {
                        throw e
                    }
                }
            } else {
                client.restApi.sendMessageLegacy(legacyRequest).first()
            }

            val normalizedInserted = insertedRaw.normalized().let { msg ->
                if (msg.clientId.isBlank() && clientId.isNotBlank()) msg.copy(clientId = clientId) else msg
            }

            val lastPreview = when (messageType) {
                "image" -> if (cleanContent.isNotBlank()) "📷 $cleanContent" else "📷 Photo"
                "voice" -> "🎤 Voice message"
                else -> cleanContent
            }
            runCatching {
                client.restApi.updateConversationLastMessage(
                    "eq.$conversationId",
                    mapOf(
                        "last_message" to lastPreview,
                        "updated_at" to Instant.now().toString()
                    )
                )
            }
            Result.success(normalizedInserted)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun markConversationDelivered(conversationId: String) = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn || !SupabaseConfig.isConfigured) return@withContext
        val rpcRes = runCatching {
            client.restApi.markConversationDelivered(mapOf("p_conversation_id" to conversationId))
        }.getOrNull()
        if (rpcRes == null || !rpcRes.isSuccessful) {
            runCatching {
                client.restApi.updateMessagesStatus(
                    conversationIdFilter = "eq.$conversationId",
                    notSenderFilter = "neq.${session.userId}",
                    statusFilter = "eq.sent",
                    body = mapOf(
                        "status" to "delivered",
                        "delivered_at" to Instant.now().toString()
                    )
                )
            }
        }
    }

    suspend fun markInboxDelivered() = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn || !SupabaseConfig.isConfigured) return@withContext
        runCatching { client.restApi.markInboxDelivered() }
    }

    suspend fun markMessagesSeenLocally(messageIds: Collection<String>) = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (session.isLoggedIn && messageIds.isNotEmpty()) {
            preferences.markMessagesSeen(session.userId, messageIds)
        }
    }

    suspend fun markConversationRead(
        conversationId: String,
        knownMessageIds: Collection<String> = emptyList()
    ) = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext
        if (knownMessageIds.isNotEmpty()) {
            preferences.markMessagesSeen(session.userId, knownMessageIds)
        }
        if (!SupabaseConfig.isConfigured) return@withContext

        if (knownMessageIds.isEmpty()) {
            val incomingIds = runCatching {
                client.restApi.getMessages("eq.$conversationId")
                    .filter { it.senderId != session.userId }
                    .map { it.id }
            }.getOrDefault(emptyList())
            if (incomingIds.isNotEmpty()) {
                preferences.markMessagesSeen(session.userId, incomingIds)
            }
        }

        val rpcRes = runCatching {
            client.restApi.markConversationRead(mapOf("p_conversation_id" to conversationId))
        }.getOrNull()
        val nowIso = Instant.now().toString()
        val fullPatch = runCatching {
            client.restApi.updateMessagesStatus(
                conversationIdFilter = "eq.$conversationId",
                notSenderFilter = "neq.${session.userId}",
                statusFilter = null,
                readFilter = null,
                body = mapOf(
                    "is_read" to true,
                    "status" to "read",
                    "delivered_at" to nowIso,
                    "read_at" to nowIso
                )
            )
        }.getOrNull()
        if (fullPatch == null || !fullPatch.isSuccessful) {
            runCatching {
                client.restApi.updateMessagesStatus(
                    conversationIdFilter = "eq.$conversationId",
                    notSenderFilter = "neq.${session.userId}",
                    readFilter = null,
                    body = mapOf("is_read" to true)
                )
            }
        }
        if (rpcRes == null || !rpcRes.isSuccessful) {
            runCatching {
                client.restApi.updateMessagesStatus(
                    conversationIdFilter = "eq.$conversationId",
                    notSenderFilter = "neq.${session.userId}",
                    readFilter = "eq.false",
                    body = mapOf("is_read" to true)
                )
            }
        }
    }

    suspend fun observeConversationRealtime(conversationId: String): Flow<RealtimeChatEvent> {
        val initial = preferences.getSessionSnapshot()
        if (!initial.isLoggedIn || !SupabaseConfig.isConfigured) return emptyFlow()
        val token = client.ensureFreshAccessToken(forceRefresh = false) ?: preferences.getSessionSnapshot().accessToken
        if (token.isBlank()) return emptyFlow()
        return client.realtimeClient.observeConversation(conversationId, token)
    }

    suspend fun observeInboxRealtime(): Flow<RealtimeChatEvent> {
        val initial = preferences.getSessionSnapshot()
        if (!initial.isLoggedIn || !SupabaseConfig.isConfigured) return emptyFlow()
        val token = client.ensureFreshAccessToken(forceRefresh = false) ?: preferences.getSessionSnapshot().accessToken
        if (token.isBlank()) return emptyFlow()
        return client.realtimeClient.observeUserInbox(initial.userId, token)
    }

    suspend fun observePublicVideosRealtime(): Flow<RealtimeVideoEvent> {
        if (!SupabaseConfig.isConfigured) return emptyFlow()
        val session = preferences.getSessionSnapshot()
        val token = if (session.isLoggedIn) {
            client.ensureFreshAccessToken(forceRefresh = false) ?: session.accessToken
        } else {
            ""
        }
        return client.realtimeClient.observePublicVideos(token)
    }

    // =========================================================================
    // SAFETY: REPORT & BLOCK
    // =========================================================================
    suspend fun reportVideo(videoId: String, reportedUserId: String, reason: String): Result<Unit> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to submit a report"))
        try {
            client.restApi.createReport(
                CreateReportRequest(
                    reporterId = session.userId,
                    videoId = videoId,
                    reportedUserId = reportedUserId,
                    reason = reason
                )
            )
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun blockUser(targetUserId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) return@withContext Result.failure(IllegalStateException("Sign in to block users"))
        try {
            val resp = client.restApi.blockUser(BlockUserRequest(blockerId = session.userId, blockedId = targetUserId))
            if (!resp.isSuccessful) throw HttpException(resp)
            val existing = blockedIdsCache[session.userId]?.value
            if (existing != null) {
                blockedIdsCache[session.userId] = TimedCacheEntry(existing + targetUserId, System.currentTimeMillis())
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    // =========================================================================
    // APPLICATION SETTINGS & VIDEO DELETION
    // =========================================================================
    suspend fun fetchAppSettings(): AppSettings = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        appSettingsCache?.takeIf { it.isFresh(now, DEFAULT_APP_SETTINGS_CACHE_TTL_MS) }?.let { cached ->
            return@withContext cached.value
        }
        val local = preferences.getAppSettingsSnapshot()
        if (!SupabaseConfig.isConfigured) return@withContext local
        val rows = runCatching { client.restApi.getAppSettings() }.getOrNull() ?: return@withContext local
        if (rows.isEmpty()) {
            appSettingsCache = TimedCacheEntry(local, System.currentTimeMillis())
            return@withContext local
        }
        val map = rows.associate { it.key to it.value }
        val merged = AppSettings(
            allowRegistrations = map["allow_registrations"]?.toBooleanStrictOrNull() ?: local.allowRegistrations,
            allowVideoUploads = map["allow_video_uploads"]?.toBooleanStrictOrNull() ?: local.allowVideoUploads,
            allowComments = map["allow_comments"]?.toBooleanStrictOrNull() ?: local.allowComments,
            maintenanceMode = map["maintenance_mode"]?.toBooleanStrictOrNull() ?: local.maintenanceMode,
            announcementBanner = map["announcement_banner"] ?: local.announcementBanner
        )
        preferences.saveAppSettings(merged)
        appSettingsCache = TimedCacheEntry(merged, System.currentTimeMillis())
        merged
    }

    suspend fun deleteVideo(videoId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val session = preferences.getSessionSnapshot()
        if (!session.isLoggedIn) {
            return@withContext Result.failure(IllegalStateException("Sign in to delete videos"))
        }
        try {
            val targetVideo = runCatching {
                client.restApi.getVideosByIds("in.($videoId)", select = "*").firstOrNull()
            }.getOrNull()
            val resp = client.restApi.deleteVideo("eq.$videoId")
            if (!resp.isSuccessful) throw HttpException(resp)
            val deleted = resp.body().orEmpty()
            if (deleted.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Unable to delete video: permission denied or video already removed.")
                )
            }
            targetVideo?.let { v ->
                if (v.videoUrl.isNotBlank()) client.deleteStorageObject(v.videoUrl)
                if (v.thumbnailUrl.isNotBlank()) client.deleteStorageObject(v.thumbnailUrl)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(friendlyException(e))
        }
    }

    suspend fun getLiveStreams(): List<LiveStreamItem> = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext emptyList()
        runCatching { client.restApi.getLiveStreams() }.getOrDefault(emptyList())
    }

    suspend fun getFavoriteFilterIds(defaults: Set<String>): Set<String> =
        preferences.getFavoriteFilterIds(defaults)

    suspend fun saveFavoriteFilterIds(ids: Set<String>) =
        preferences.saveFavoriteFilterIds(ids)

    suspend fun getDownloadedFilterIds(defaults: Set<String>): Set<String> =
        preferences.getDownloadedFilterIds(defaults)

    suspend fun saveDownloadedFilterIds(ids: Set<String>) =
        preferences.saveDownloadedFilterIds(ids)

    suspend fun getSavedStudioDraftJson(): String? =
        preferences.getSavedStudioDraftJson()

    suspend fun saveStudioDraftJson(json: String) =
        preferences.saveStudioDraftJson(json)

    suspend fun clearSavedStudioDraft() =
        preferences.clearSavedStudioDraft()
}
