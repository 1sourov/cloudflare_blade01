package com.example.data.model

import com.squareup.moshi.Json
import java.util.IdentityHashMap

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

data class AuthSession(
    @Json(name = "access_token") val accessToken: String = "",
    @Json(name = "refresh_token") val refreshToken: String = "",
    @Json(name = "expires_in") val expiresIn: Long = 3600,
    @Json(name = "user") val user: AuthUserDto? = null
)

data class AuthIdentityDto(
    val id: String = "",
    val provider: String = ""
)

data class AuthUserDto(
    val id: String = "",
    val email: String? = null,
    val phone: String? = null,
    val identities: List<AuthIdentityDto>? = null,
    @Json(name = "user_metadata") val userMetadata: Map<String, Any?>? = null
)

data class SignInPasswordRequest(
    val email: String,
    val password: String
)

data class SignInPhonePasswordRequest(
    val phone: String,
    val password: String
)

data class SignUpRequest(
    val email: String,
    val password: String,
    val data: Map<String, String> = emptyMap()
)

data class SignUpPhoneRequest(
    val phone: String,
    val password: String,
    val data: Map<String, String> = emptyMap()
)

data class RefreshTokenRequest(
    @Json(name = "refresh_token") val refreshToken: String
)

data class IdTokenRequest(
    val provider: String = "google",
    @Json(name = "id_token") val idToken: String
)

data class PkceTokenRequest(
    @Json(name = "auth_code") val authCode: String,
    @Json(name = "code_verifier") val codeVerifier: String
)

data class RecoverPasswordRequest(
    val email: String
)

data class UserProfile(
    val id: String = "",
    val username: String = "",
    @Json(name = "display_name") val displayName: String = "",
    val email: String? = null,
    val phone: String? = null,
    val bio: String = "",
    @Json(name = "avatar_url") val avatarUrl: String = "",
    @Json(name = "cover_url") val coverUrl: String = "",
    @Json(name = "is_verified") val isVerified: Boolean = false,
    @Json(name = "verification_status") val verificationStatus: String? = null,
    @Json(name = "is_blocked") val isBlocked: Boolean = false,
    @Json(name = "is_private") val isPrivate: Boolean = false,
    val role: String = "user",
    @Json(name = "followers_count") val followersCount: Int = 0,
    @Json(name = "following_count") val followingCount: Int = 0,
    @Json(name = "total_likes") val totalLikes: Int = 0,
    @Json(name = "coins_balance") val coinsBalance: Int = 100,
    @Json(name = "earnings_usd") val earningsUsd: Double = 0.0,
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "avatar_r2_object_key") val avatarR2ObjectKey: String = "",
    @Json(name = "avatar_original_filename") val avatarOriginalFilename: String = "",
    @Json(name = "avatar_mime_type") val avatarMimeType: String = "",
    @Json(name = "avatar_file_size_bytes") val avatarFileSizeBytes: Long = 0L,
    @Json(name = "avatar_uploaded_at") val avatarUploadedAt: String? = null
) {
    val resolvedVerificationStatus: String
        get() = when {
            isVerified -> "verified"
            verificationStatus?.equals("rejected", ignoreCase = true) == true -> "rejected"
            else -> "pending"
        }

    /**
     * Public-facing name shown on video timelines and feeds.
     * Strictly uses the user's signup/profile display name without falling back to @username, email, or id.
     */
    val timelineDisplayName: String
        get() = displayName.trim().ifBlank { "Creator" }
}

data class UserProfileUpsert(
    val id: String,
    val username: String,
    @Json(name = "display_name") val displayName: String,
    val email: String? = null,
    val phone: String? = null,
    val bio: String = "",
    @Json(name = "avatar_url") val avatarUrl: String = "",
    @Json(name = "cover_url") val coverUrl: String = "",
    @Json(name = "is_private") val isPrivate: Boolean = false
)

data class VideoItem(
    val id: String = "",
    @Json(name = "user_id") val userId: String = "",
    @Json(name = "video_url") val videoUrl: String = "",
    @Json(name = "thumbnail_url") val thumbnailUrl: String = "",
    val title: String = "",
    val caption: String = "",
    val hashtags: List<String> = emptyList(),
    val category: String = "All",
    val location: String = "",
    val privacy: String = "public",
    @Json(name = "sound_id") val soundId: String? = null,
    @Json(name = "sound_title") val soundTitle: String = "Original Sound",
    @Json(name = "filter_name") val filterName: String = "Normal",
    @Json(name = "overlay_text") val overlayText: String = "",
    @Json(name = "trim_start_ms") val trimStartMs: Long = 0L,
    @Json(name = "trim_end_ms") val trimEndMs: Long = 0L,
    @Json(name = "duration_ms") val durationMs: Long = 0L,
    @Json(name = "views_count") val viewsCount: Int = 0,
    @Json(name = "likes_count") val likesCount: Int = 0,
    @Json(name = "comments_count") val commentsCount: Int = 0,
    @Json(name = "shares_count") val sharesCount: Int = 0,
    @Json(name = "saves_count") val savesCount: Int = 0,
    @Json(name = "is_sponsored") val isSponsored: Boolean = false,
    @Json(name = "sponsor_label") val sponsorLabel: String = "",
    @Json(name = "moderation_status") val moderationStatus: String = "approved",
    @Json(name = "moderation_notes") val moderationNotes: String = "",
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "r2_object_key") val r2ObjectKey: String = "",
    @Json(name = "storage_provider") val storageProvider: String = "supabase",
    @Json(name = "original_filename") val originalFilename: String = "",
    @Json(name = "mime_type") val mimeType: String = "",
    @Json(name = "file_size_bytes") val fileSizeBytes: Long = 0L,
    @Json(name = "uploaded_at") val uploadedAt: String? = null,
    @Json(name = "thumbnail_r2_object_key") val thumbnailR2ObjectKey: String = "",
    @Json(name = "thumbnail_mime_type") val thumbnailMimeType: String = "",
    @Json(name = "thumbnail_file_size_bytes") val thumbnailFileSizeBytes: Long = 0L,
    @Json(name = "users") val creator: UserProfile? = null,
    // Client-side hydrated flags
    @Transient val isLiked: Boolean = false,
    @Transient val isSaved: Boolean = false,
    @Transient val isFollowingCreator: Boolean = false
)

data class CreateVideoRequest(
    @Json(name = "user_id") val userId: String,
    @Json(name = "video_url") val videoUrl: String,
    @Json(name = "thumbnail_url") val thumbnailUrl: String = "",
    val title: String = "",
    val caption: String,
    val hashtags: List<String>,
    val category: String,
    val location: String,
    val privacy: String,
    @Json(name = "sound_id") val soundId: String? = null,
    @Json(name = "sound_title") val soundTitle: String = "Original Sound",
    @Json(name = "filter_name") val filterName: String = "Normal",
    @Json(name = "overlay_text") val overlayText: String = "",
    @Json(name = "trim_start_ms") val trimStartMs: Long = 0L,
    @Json(name = "trim_end_ms") val trimEndMs: Long = 0L,
    @Json(name = "duration_ms") val durationMs: Long = 0L,
    @Json(name = "moderation_status") val moderationStatus: String = "approved",
    @Json(name = "r2_object_key") val r2ObjectKey: String = "",
    @Json(name = "storage_provider") val storageProvider: String = "supabase",
    @Json(name = "original_filename") val originalFilename: String = "",
    @Json(name = "mime_type") val mimeType: String = "",
    @Json(name = "file_size_bytes") val fileSizeBytes: Long = 0L,
    @Json(name = "uploaded_at") val uploadedAt: String? = null,
    @Json(name = "thumbnail_r2_object_key") val thumbnailR2ObjectKey: String = "",
    @Json(name = "thumbnail_mime_type") val thumbnailMimeType: String = "",
    @Json(name = "thumbnail_file_size_bytes") val thumbnailFileSizeBytes: Long = 0L
)

data class CreateVideoBasicR2Request(
    @Json(name = "user_id") val userId: String,
    @Json(name = "video_url") val videoUrl: String,
    @Json(name = "thumbnail_url") val thumbnailUrl: String = "",
    val title: String = "",
    val caption: String,
    val hashtags: List<String>,
    val category: String,
    val location: String,
    val privacy: String,
    @Json(name = "sound_id") val soundId: String? = null,
    @Json(name = "sound_title") val soundTitle: String = "Original Sound",
    @Json(name = "filter_name") val filterName: String = "Normal",
    @Json(name = "overlay_text") val overlayText: String = "",
    @Json(name = "trim_start_ms") val trimStartMs: Long = 0L,
    @Json(name = "trim_end_ms") val trimEndMs: Long = 0L,
    @Json(name = "duration_ms") val durationMs: Long = 0L,
    @Json(name = "moderation_status") val moderationStatus: String = "approved",
    @Json(name = "r2_object_key") val r2ObjectKey: String = "",
    @Json(name = "storage_provider") val storageProvider: String = "supabase"
)

data class CreateVideoNoR2Request(
    @Json(name = "user_id") val userId: String,
    @Json(name = "video_url") val videoUrl: String,
    @Json(name = "thumbnail_url") val thumbnailUrl: String = "",
    val title: String = "",
    val caption: String,
    val hashtags: List<String>,
    val category: String,
    val location: String,
    val privacy: String,
    @Json(name = "sound_id") val soundId: String? = null,
    @Json(name = "sound_title") val soundTitle: String = "Original Sound",
    @Json(name = "filter_name") val filterName: String = "Normal",
    @Json(name = "overlay_text") val overlayText: String = "",
    @Json(name = "trim_start_ms") val trimStartMs: Long = 0L,
    @Json(name = "trim_end_ms") val trimEndMs: Long = 0L,
    @Json(name = "duration_ms") val durationMs: Long = 0L,
    @Json(name = "moderation_status") val moderationStatus: String = "approved"
)

data class ServerModerationRequest(
    @Json(name = "video_id") val videoId: String,
    @Json(name = "requested_privacy") val requestedPrivacy: String = "public",
    @Json(name = "frame_images_base64") val frameImagesBase64: List<String> = emptyList(),
    @Json(name = "staging_video_path") val stagingVideoPath: String? = null,
    @Json(name = "staging_thumbnail_path") val stagingThumbPath: String? = null,
    @Json(name = "video_duration_ms") val videoDurationMs: Long = 0L,
    val action: String = "scan",
    @Json(name = "target_status") val targetStatus: String? = null,
    val notes: String? = null
)

data class ServerModerationResponse(
    val decision: String = "REVIEW",
    val status: String = "review_required",
    val privacy: String = "private",
    @Json(name = "job_id") val jobId: String? = null,
    @Json(name = "frames_scanned") val framesScanned: Int = 0,
    @Json(name = "video_url") val videoUrl: String? = null,
    @Json(name = "thumbnail_url") val thumbnailUrl: String? = null,
    val provider: String = "",
    val reason: String? = null,
    val message: String? = null,
    val error: String? = null
)

data class CreateVideoLegacyRequest(
    @Json(name = "user_id") val userId: String,
    @Json(name = "video_url") val videoUrl: String,
    @Json(name = "thumbnail_url") val thumbnailUrl: String = "",
    val caption: String,
    val hashtags: List<String>,
    val category: String,
    val location: String,
    val privacy: String,
    @Json(name = "sound_id") val soundId: String? = null,
    @Json(name = "sound_title") val soundTitle: String = "Original Sound",
    @Json(name = "filter_name") val filterName: String = "Normal",
    @Json(name = "overlay_text") val overlayText: String = "",
    @Json(name = "trim_start_ms") val trimStartMs: Long = 0L,
    @Json(name = "trim_end_ms") val trimEndMs: Long = 0L,
    @Json(name = "duration_ms") val durationMs: Long = 0L
)

data class PersonalizedFeedRpcRequest(
    @Json(name = "p_feed_type") val feedType: String = "for_you",
    @Json(name = "p_limit") val limit: Int = 20,
    @Json(name = "p_anchor_video_id") val anchorVideoId: String? = null,
    @Json(name = "p_exclude_ids") val excludeIds: List<String> = emptyList(),
    @Json(name = "p_recent_related_count") val recentRelatedCount: Int = 0
)

data class RecordVideoWatchRpcRequest(
    @Json(name = "p_video_id") val videoId: String,
    @Json(name = "p_feed_type") val feedType: String = "for_you",
    @Json(name = "p_watch_duration_ms") val watchDurationMs: Long = 0L,
    @Json(name = "p_completed") val completed: Boolean = false,
    @Json(name = "p_signal_weight") val signalWeight: Int = 0
)

data class FeedRotationStateDto(
    @Json(name = "current_rotation") val currentRotation: Int = 1,
    @Json(name = "unseen_count") val unseenCount: Long = 0L,
    @Json(name = "total_eligible") val totalEligible: Long = 0L
)

data class CommentItem(
    val id: String = "",
    @Json(name = "video_id") val videoId: String = "",
    @Json(name = "user_id") val userId: String = "",
    @Json(name = "parent_id") val parentId: String? = null,
    val content: String = "",
    @Json(name = "likes_count") val likesCount: Int = 0,
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "users") val author: UserProfile? = null
)

data class CreateCommentRequest(
    @Json(name = "video_id") val videoId: String,
    @Json(name = "user_id") val userId: String,
    @Json(name = "parent_id") val parentId: String? = null,
    val content: String
)

data class CommentVideoRef(
    @Json(name = "video_id") val videoId: String = ""
)

data class CommentThreadEntry(
    val comment: CommentItem,
    val depth: Int
)

private fun parseCommentTimestampMsOrNull(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val normalized = if (trimmed.length >= 11 && trimmed[10] == ' ') {
        trimmed.substring(0, 10) + "T" + trimmed.substring(11)
    } else {
        trimmed
    }
    return runCatching { java.time.Instant.parse(normalized).toEpochMilli() }.getOrNull()
        ?: runCatching { java.time.OffsetDateTime.parse(normalized).toInstant().toEpochMilli() }.getOrNull()
}

fun organizeCommentThread(comments: List<CommentItem>): List<CommentThreadEntry> {
    if (comments.isEmpty()) return emptyList()

    val seenIds = HashSet<String>(comments.size)
    val unique = ArrayList<CommentItem>(comments.size)
    comments.forEach { item ->
        if (item.id.isBlank() || seenIds.add(item.id)) {
            unique.add(item)
        }
    }

    val indexByRef = IdentityHashMap<CommentItem, Int>()
    unique.forEachIndexed { idx, item -> indexByRef[item] = idx }
    val byId = unique.filter { it.id.isNotBlank() }.associateBy { it.id }

    val roots = ArrayList<CommentItem>()
    val childrenByParent = HashMap<String, MutableList<CommentItem>>()

    unique.forEach { item ->
        val pid = item.parentId?.trim().takeIf { !it.isNullOrEmpty() }
        if (pid != null && pid != item.id && byId.containsKey(pid)) {
            childrenByParent.getOrPut(pid) { ArrayList() }.add(item)
        } else {
            roots.add(item)
        }
    }

    val rootComparator = Comparator<CommentItem> { a, b ->
        val ta = parseCommentTimestampMsOrNull(a.createdAt)
        val tb = parseCommentTimestampMsOrNull(b.createdAt)
        val cmp = when {
            ta != null && tb != null -> tb.compareTo(ta) // newest root first
            a.createdAt.isNotBlank() && b.createdAt.isNotBlank() -> b.createdAt.compareTo(a.createdAt)
            else -> 0
        }
        if (cmp != 0) cmp else (indexByRef[a] ?: 0).compareTo(indexByRef[b] ?: 0)
    }

    val replyComparator = Comparator<CommentItem> { a, b ->
        val ta = parseCommentTimestampMsOrNull(a.createdAt)
        val tb = parseCommentTimestampMsOrNull(b.createdAt)
        val cmp = when {
            ta != null && tb != null -> ta.compareTo(tb) // replies read chronologically oldest -> newest
            a.createdAt.isNotBlank() && b.createdAt.isNotBlank() -> a.createdAt.compareTo(b.createdAt)
            else -> 0
        }
        if (cmp != 0) cmp else (indexByRef[a] ?: 0).compareTo(indexByRef[b] ?: 0)
    }

    roots.sortWith(rootComparator)

    val result = ArrayList<CommentThreadEntry>(unique.size)
    val visited = HashSet<String>(unique.size)

    fun appendBranch(node: CommentItem, depth: Int) {
        if (node.id.isNotBlank() && !visited.add(node.id)) return
        result.add(CommentThreadEntry(comment = node, depth = depth))
        if (node.id.isBlank()) return
        val children = childrenByParent[node.id] ?: return
        children.sortWith(replyComparator)
        children.forEach { child ->
            appendBranch(child, depth + 1)
        }
    }

    roots.forEach { root -> appendBranch(root, 0) }
    return result
}

data class LikeRecord(
    @Json(name = "video_id") val videoId: String = "",
    @Json(name = "user_id") val userId: String = ""
)

data class LikeWithUserRecord(
    @Json(name = "video_id") val videoId: String = "",
    @Json(name = "user_id") val userId: String = "",
    @Json(name = "users") val user: UserProfile? = null
)

data class SavedRecord(
    @Json(name = "video_id") val videoId: String = "",
    @Json(name = "user_id") val userId: String = ""
)

data class FollowerRecord(
    @Json(name = "follower_id") val followerId: String = "",
    @Json(name = "following_id") val followingId: String = ""
)

data class HashtagItem(
    val id: String = "",
    val tag: String = "",
    @Json(name = "videos_count") val videosCount: Int = 0,
    @Json(name = "views_count") val viewsCount: Long = 0,
    @Json(name = "is_trending") val isTrending: Boolean = true
)

data class SoundItem(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    @Json(name = "audio_url") val audioUrl: String = "",
    @Json(name = "cover_url") val coverUrl: String = "",
    @Json(name = "duration_seconds") val durationSeconds: Int = 15,
    @Json(name = "usage_count") val usageCount: Int = 0
)

data class NotificationItem(
    val id: String = "",
    @Json(name = "user_id") val userId: String = "",
    @Json(name = "actor_id") val actorId: String? = null,
    val type: String = "like",
    val title: String = "",
    val body: String = "",
    @Json(name = "video_id") val videoId: String? = null,
    @Json(name = "is_read") val isRead: Boolean = false,
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "users") val actor: UserProfile? = null
)

data class CreateNotificationRequest(
    @Json(name = "user_id") val userId: String,
    @Json(name = "actor_id") val actorId: String? = null,
    val type: String,
    val title: String,
    val body: String,
    @Json(name = "video_id") val videoId: String? = null
)

data class ConversationItem(
    val id: String = "",
    @Json(name = "participant_one") val participantOne: String = "",
    @Json(name = "participant_two") val participantTwo: String = "",
    @Json(name = "last_message") val lastMessage: String = "",
    @Json(name = "updated_at") val updatedAt: String = "",
    @Transient val otherUser: UserProfile? = null,
    @Transient val unreadCount: Int = 0
)

data class CreateConversationRequest(
    @Json(name = "participant_one") val participantOne: String,
    @Json(name = "participant_two") val participantTwo: String,
    @Json(name = "last_message") val lastMessage: String = ""
)

data class MessageItem(
    val id: String = "",
    @Json(name = "conversation_id") val conversationId: String = "",
    @Json(name = "sender_id") val senderId: String = "",
    @Json(name = "client_id") val clientId: String = "",
    @Json(name = "message_type") val messageType: String = "text",
    val content: String = "",
    @Json(name = "media_url") val mediaUrl: String = "",
    @Json(name = "media_duration_ms") val mediaDurationMs: Long = 0L,
    val status: String = "sent",
    @Json(name = "is_read") val isRead: Boolean = false,
    @Json(name = "delivered_at") val deliveredAt: String? = null,
    @Json(name = "read_at") val readAt: String? = null,
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "media_r2_object_key") val mediaR2ObjectKey: String = "",
    @Json(name = "media_original_filename") val mediaOriginalFilename: String = "",
    @Json(name = "media_mime_type") val mediaMimeType: String = "",
    @Json(name = "media_file_size_bytes") val mediaFileSizeBytes: Long = 0L,
    @Json(name = "media_uploaded_at") val mediaUploadedAt: String? = null,
    @Json(name = "storage_provider") val storageProvider: String = "supabase",
    @Transient val localPreviewUri: String? = null
) {
    val resolvedStatus: String
        get() = when {
            status.equals("sending", ignoreCase = true) -> "sending"
            status.equals("failed", ignoreCase = true) -> "failed"
            isRead || status.equals("read", ignoreCase = true) || !readAt.isNullOrBlank() -> "read"
            status.equals("delivered", ignoreCase = true) || !deliveredAt.isNullOrBlank() -> "delivered"
            else -> "sent"
        }

    val isImageMessage: Boolean
        get() = messageType.equals("image", ignoreCase = true) &&
            (mediaUrl.isNotBlank() || !localPreviewUri.isNullOrBlank())

    val isVoiceMessage: Boolean
        get() = messageType.equals("voice", ignoreCase = true) &&
            (mediaUrl.isNotBlank() || !localPreviewUri.isNullOrBlank())

    fun normalized(): MessageItem {
        if (mediaUrl.isBlank() && messageType.equals("text", ignoreCase = true)) {
            when {
                content.startsWith(LEGACY_IMAGE_PREFIX) -> {
                    val body = content.removePrefix(LEGACY_IMAGE_PREFIX)
                    val newlineIdx = body.indexOf('\n')
                    val url = if (newlineIdx >= 0) body.substring(0, newlineIdx).trim() else body.trim()
                    val caption = if (newlineIdx >= 0) body.substring(newlineIdx + 1).trim() else ""
                    if (url.isNotBlank()) {
                        return copy(
                            messageType = "image",
                            mediaUrl = url,
                            content = caption
                        )
                    }
                }
                content.startsWith(LEGACY_VOICE_PREFIX) -> {
                    val rest = content.removePrefix(LEGACY_VOICE_PREFIX)
                    val closeBracket = rest.indexOf(']')
                    if (closeBracket > 0) {
                        val dur = rest.substring(0, closeBracket).toLongOrNull() ?: 0L
                        val url = rest.substring(closeBracket + 1).trim()
                        if (url.isNotBlank()) {
                            return copy(
                                messageType = "voice",
                                mediaUrl = url,
                                mediaDurationMs = dur,
                                content = ""
                            )
                        }
                    }
                }
            }
        }
        return this
    }

    companion object {
        const val LEGACY_IMAGE_PREFIX = "[blade:img]"
        const val LEGACY_VOICE_PREFIX = "[blade:voice:"

        fun encodeLegacyContent(
            messageType: String,
            content: String,
            mediaUrl: String,
            mediaDurationMs: Long
        ): String = when {
            messageType.equals("image", ignoreCase = true) && mediaUrl.isNotBlank() -> {
                if (content.isNotBlank()) "$LEGACY_IMAGE_PREFIX$mediaUrl\n$content" else "$LEGACY_IMAGE_PREFIX$mediaUrl"
            }
            messageType.equals("voice", ignoreCase = true) && mediaUrl.isNotBlank() -> {
                "$LEGACY_VOICE_PREFIX$mediaDurationMs]$mediaUrl"
            }
            else -> content
        }
    }
}

data class CreateMessageWithR2Request(
    @Json(name = "conversation_id") val conversationId: String,
    @Json(name = "sender_id") val senderId: String,
    @Json(name = "client_id") val clientId: String = "",
    @Json(name = "message_type") val messageType: String = "text",
    val content: String = "",
    @Json(name = "media_url") val mediaUrl: String = "",
    @Json(name = "media_duration_ms") val mediaDurationMs: Long = 0L,
    val status: String = "sent",
    @Json(name = "media_r2_object_key") val mediaR2ObjectKey: String = "",
    @Json(name = "media_original_filename") val mediaOriginalFilename: String = "",
    @Json(name = "media_mime_type") val mediaMimeType: String = "",
    @Json(name = "media_file_size_bytes") val mediaFileSizeBytes: Long = 0L,
    @Json(name = "media_uploaded_at") val mediaUploadedAt: String? = null,
    @Json(name = "storage_provider") val storageProvider: String = "r2"
)

data class CreateMessageRequest(
    @Json(name = "conversation_id") val conversationId: String,
    @Json(name = "sender_id") val senderId: String,
    @Json(name = "client_id") val clientId: String = "",
    @Json(name = "message_type") val messageType: String = "text",
    val content: String = "",
    @Json(name = "media_url") val mediaUrl: String = "",
    @Json(name = "media_duration_ms") val mediaDurationMs: Long = 0L,
    val status: String = "sent"
)

data class CreateMessageLegacyRequest(
    @Json(name = "conversation_id") val conversationId: String,
    @Json(name = "sender_id") val senderId: String,
    val content: String
)

data class GiftItem(
    val id: String = "",
    val name: String = "",
    @Json(name = "icon_name") val iconName: String = "bolt",
    @Json(name = "coin_cost") val coinCost: Int = 10
)

data class TransactionItem(
    val id: String = "",
    @Json(name = "sender_id") val senderId: String = "",
    @Json(name = "receiver_id") val receiverId: String? = null,
    @Json(name = "video_id") val videoId: String? = null,
    val type: String = "",
    @Json(name = "coins_amount") val coinsAmount: Int = 0,
    @Json(name = "amount_usd") val amountUsd: Double = 0.0,
    val description: String = "",
    @Json(name = "created_at") val createdAt: String = ""
)

data class AdItem(
    val id: String = "",
    val title: String = "",
    @Json(name = "sponsor_name") val sponsorName: String = "",
    @Json(name = "media_url") val mediaUrl: String = "",
    @Json(name = "cta_url") val ctaUrl: String = "",
    val placement: String = "feed",
    @Json(name = "is_active") val isActive: Boolean = true
)

data class ReportItem(
    val id: String = "",
    @Json(name = "reporter_id") val reporterId: String = "",
    @Json(name = "video_id") val videoId: String? = null,
    @Json(name = "reported_user_id") val reportedUserId: String? = null,
    val reason: String = "",
    val status: String = "pending",
    @Json(name = "created_at") val createdAt: String = ""
)

data class CreateReportRequest(
    @Json(name = "reporter_id") val reporterId: String,
    @Json(name = "video_id") val videoId: String? = null,
    @Json(name = "reported_user_id") val reportedUserId: String? = null,
    val reason: String
)

data class BlockUserRequest(
    @Json(name = "blocker_id") val blockerId: String,
    @Json(name = "blocked_id") val blockedId: String
)

data class BlockedUserRecord(
    @Json(name = "blocker_id") val blockerId: String = "",
    @Json(name = "blocked_id") val blockedId: String = ""
)

data class LiveStreamItem(
    val id: String = "",
    @Json(name = "host_id") val hostId: String = "",
    val title: String = "",
    @Json(name = "stream_url") val streamUrl: String = "",
    @Json(name = "viewers_count") val viewersCount: Int = 0,
    @Json(name = "is_live") val isLive: Boolean = true,
    @Json(name = "users") val host: UserProfile? = null
)

data class AppSettingRecord(
    val key: String = "",
    val value: String = ""
)

data class AppSettings(
    val allowRegistrations: Boolean = true,
    val allowVideoUploads: Boolean = true,
    val allowComments: Boolean = true,
    val maintenanceMode: Boolean = false,
    val announcementBanner: String = ""
)
