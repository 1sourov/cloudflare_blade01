package com.example.data.remote

import com.example.data.model.AdItem
import com.example.data.model.AppSettingRecord
import com.example.data.model.AuthSession
import com.example.data.model.AuthUserDto
import com.example.data.model.BlockUserRequest
import com.example.data.model.BlockedUserRecord
import com.example.data.model.CommentItem
import com.example.data.model.CommentVideoRef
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
import com.example.data.model.FeedRotationStateDto
import com.example.data.model.FollowerRecord
import com.example.data.model.GiftItem
import com.example.data.model.HashtagItem
import com.example.data.model.IdTokenRequest
import com.example.data.model.LikeRecord
import com.example.data.model.LikeWithUserRecord
import com.example.data.model.LiveStreamItem
import com.example.data.model.MessageItem
import com.example.data.model.NotificationItem
import com.example.data.model.PersonalizedFeedRpcRequest
import com.example.data.model.PkceTokenRequest
import com.example.data.model.RecordVideoWatchRpcRequest
import com.example.data.model.RecoverPasswordRequest
import com.example.data.model.RefreshTokenRequest
import com.example.data.model.ReportItem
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
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Query

object SupabaseSelectColumns {
    const val VIDEO_USER_EMBED = "users(id,username,display_name,avatar_url,is_verified,is_blocked)"
    const val FEED_VIDEO_SELECT =
        "id,user_id,video_url,thumbnail_url,title,caption,hashtags,category,location,privacy," +
            "sound_id,sound_title,filter_name,overlay_text,trim_start_ms,trim_end_ms,duration_ms," +
            "views_count,likes_count,comments_count,shares_count,saves_count,is_sponsored," +
            "sponsor_label,moderation_status,created_at,r2_object_key,storage_provider,$VIDEO_USER_EMBED"
    const val VIDEO_BASE_COLUMNS_SELECT =
        "id,user_id,video_url,thumbnail_url,title,caption,hashtags,category,location,privacy," +
            "sound_id,sound_title,filter_name,overlay_text,trim_start_ms,trim_end_ms,duration_ms," +
            "views_count,likes_count,comments_count,shares_count,saves_count,is_sponsored," +
            "sponsor_label,moderation_status,created_at,r2_object_key,storage_provider"
    const val USER_SUMMARY_SELECT =
        "id,username,display_name,bio,avatar_url,cover_url,is_verified,verification_status,is_blocked,is_private,role,followers_count,following_count,total_likes,created_at"
}

interface SupabaseAuthApi {
    @POST("auth/v1/signup")
    suspend fun signUp(@Body body: SignUpRequest): Response<AuthSession>

    @POST("auth/v1/signup")
    suspend fun signUpWithPhone(@Body body: SignUpPhoneRequest): Response<AuthSession>

    @POST("auth/v1/token?grant_type=password")
    suspend fun signInWithPassword(@Body body: SignInPasswordRequest): Response<AuthSession>

    @POST("auth/v1/token?grant_type=password")
    suspend fun signInWithPhonePassword(@Body body: SignInPhonePasswordRequest): Response<AuthSession>

    @POST("auth/v1/token?grant_type=refresh_token")
    suspend fun refreshSession(@Body body: RefreshTokenRequest): Response<AuthSession>

    @POST("auth/v1/token?grant_type=id_token")
    suspend fun signInWithIdToken(@Body body: IdTokenRequest): Response<AuthSession>

    @POST("auth/v1/token?grant_type=pkce")
    suspend fun exchangePkceCode(@Body body: PkceTokenRequest): Response<AuthSession>

    @GET("auth/v1/user")
    suspend fun getAuthUser(@Header("Authorization") bearerToken: String): Response<AuthUserDto>

    @POST("auth/v1/recover")
    suspend fun recoverPassword(@Body body: RecoverPasswordRequest): Response<Unit>

    @POST("auth/v1/logout")
    suspend fun signOut(): Response<Unit>
}

interface SupabaseRestApi {

    // --- USERS ---
    @GET("rest/v1/users")
    suspend fun getUserById(
        @Query("id") idFilter: String,
        @Query("select") select: String = "*"
    ): List<UserProfile>

    @GET("rest/v1/users")
    suspend fun getUsersByEmail(
        @Query("email") emailFilter: String,
        @Query("select") select: String = "id,email",
        @Query("limit") limit: Int = 1
    ): List<UserProfile>

    @GET("rest/v1/users")
    suspend fun getUsersByPhone(
        @Query("phone") phoneFilter: String,
        @Query("select") select: String = "id,phone",
        @Query("limit") limit: Int = 1
    ): List<UserProfile>

    @GET("rest/v1/users")
    suspend fun getUsersByIds(
        @Query("id") idInFilter: String,
        @Query("select") select: String = "*"
    ): List<UserProfile>

    @GET("rest/v1/users")
    suspend fun getUsers(
        @Query("select") select: String = "*",
        @Query("order") order: String = "followers_count.desc",
        @Query("limit") limit: Int = 500,
        @Query("offset") offset: Int = 0
    ): List<UserProfile>

    @GET("rest/v1/users")
    suspend fun searchUsers(
        @Query("or") orFilter: String,
        @Query("select") select: String = "*",
        @Query("limit") limit: Int = 50
    ): List<UserProfile>

    @Headers("Prefer: resolution=merge-duplicates,return=representation")
    @POST("rest/v1/users")
    suspend fun upsertUserProfile(@Body body: UserProfileUpsert): List<UserProfile>

    @Headers("Prefer: return=representation")
    @PATCH("rest/v1/users")
    suspend fun updateUserProfile(
        @Query("id") idFilter: String,
        @Body updates: Map<String, @JvmSuppressWildcards Any>
    ): List<UserProfile>

    // --- VIDEOS ---
    @GET("rest/v1/videos")
    suspend fun getVideos(
        @Query("select") select: String = SupabaseSelectColumns.FEED_VIDEO_SELECT,
        @Query("privacy") privacy: String? = "eq.public",
        @Query("moderation_status") moderationStatus: String? = null,
        @Query("created_at") createdAtFilter: String? = null,
        @Query("order") order: String = "created_at.desc,id.desc",
        @Query("limit") limit: Int = 8,
        @Query("offset") offset: Int = 0
    ): List<VideoItem>

    @GET("rest/v1/videos")
    suspend fun getVideosByUser(
        @Query("user_id") userIdFilter: String,
        @Query("select") select: String = SupabaseSelectColumns.FEED_VIDEO_SELECT,
        @Query("order") order: String = "created_at.desc,id.desc",
        @Query("limit") limit: Int = 50
    ): List<VideoItem>

    @GET("rest/v1/videos")
    suspend fun getVideosByFollowing(
        @Query("user_id") userIdInFilter: String,
        @Query("select") select: String = SupabaseSelectColumns.FEED_VIDEO_SELECT,
        @Query("privacy") privacy: String = "eq.public",
        @Query("moderation_status") moderationStatus: String? = null,
        @Query("created_at") createdAtFilter: String? = null,
        @Query("order") order: String = "created_at.desc,id.desc",
        @Query("limit") limit: Int = 8,
        @Query("offset") offset: Int = 0
    ): List<VideoItem>

    @GET("rest/v1/videos")
    suspend fun searchVideos(
        @Query("or") orFilter: String? = null,
        @Query("category") categoryFilter: String? = null,
        @Query("hashtags") hashtagFilter: String? = null,
        @Query("sound_id") soundIdFilter: String? = null,
        @Query("select") select: String = SupabaseSelectColumns.FEED_VIDEO_SELECT,
        @Query("privacy") privacy: String = "eq.public",
        @Query("moderation_status") moderationStatus: String? = null,
        @Query("order") order: String = "views_count.desc",
        @Query("limit") limit: Int = 20
    ): List<VideoItem>

    @GET("rest/v1/videos")
    suspend fun getVideoByUrl(
        @Query("video_url") videoUrlFilter: String,
        @Query("user_id") userIdFilter: String,
        @Query("select") select: String = SupabaseSelectColumns.FEED_VIDEO_SELECT,
        @Query("limit") limit: Int = 1
    ): List<VideoItem>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/videos")
    suspend fun createVideo(@Body body: CreateVideoRequest): List<VideoItem>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/videos")
    suspend fun createVideoBasicR2(@Body body: CreateVideoBasicR2Request): List<VideoItem>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/videos")
    suspend fun createVideoNoR2(@Body body: CreateVideoNoR2Request): List<VideoItem>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/videos")
    suspend fun createVideoLegacy(@Body body: CreateVideoLegacyRequest): List<VideoItem>

    @Headers("Prefer: return=representation")
    @DELETE("rest/v1/videos")
    suspend fun deleteVideo(@Query("id") idFilter: String): Response<List<VideoItem>>

    @PATCH("rest/v1/videos")
    suspend fun updateVideo(
        @Query("id") idFilter: String,
        @Body updates: Map<String, @JvmSuppressWildcards Any>
    ): Response<Unit>

    // --- LIKES & SAVES & FOLLOWS ---
    @GET("rest/v1/likes")
    suspend fun getLikesForUser(
        @Query("user_id") userIdFilter: String,
        @Query("select") select: String = "video_id,user_id"
    ): List<LikeRecord>

    @GET("rest/v1/likes")
    suspend fun getLikesForVideo(
        @Query("video_id") videoIdFilter: String,
        @Query("select") select: String = "video_id,user_id,users(*)",
        @Query("order") order: String = "created_at.desc",
        @Query("limit") limit: Int = 250
    ): List<LikeWithUserRecord>

    @Headers("Prefer: resolution=ignore-duplicates")
    @POST("rest/v1/likes")
    suspend fun createLike(@Body body: LikeRecord): Response<Unit>

    @DELETE("rest/v1/likes")
    suspend fun deleteLike(
        @Query("video_id") videoIdFilter: String,
        @Query("user_id") userIdFilter: String
    ): Response<Unit>

    @GET("rest/v1/saved_videos")
    suspend fun getSavedForUser(
        @Query("user_id") userIdFilter: String,
        @Query("select") select: String = "video_id,user_id"
    ): List<SavedRecord>

    @Headers("Prefer: resolution=ignore-duplicates")
    @POST("rest/v1/saved_videos")
    suspend fun saveVideo(@Body body: SavedRecord): Response<Unit>

    @DELETE("rest/v1/saved_videos")
    suspend fun unsaveVideo(
        @Query("video_id") videoIdFilter: String,
        @Query("user_id") userIdFilter: String
    ): Response<Unit>

    @GET("rest/v1/videos")
    suspend fun getVideosByIds(
        @Query("id") idInFilter: String,
        @Query("select") select: String = SupabaseSelectColumns.FEED_VIDEO_SELECT,
        @Query("moderation_status") moderationStatus: String? = null
    ): List<VideoItem>

    @GET("rest/v1/followers")
    suspend fun getFollowingIds(
        @Query("follower_id") followerIdFilter: String,
        @Query("select") select: String = "follower_id,following_id"
    ): List<FollowerRecord>

    @Headers("Prefer: resolution=ignore-duplicates")
    @POST("rest/v1/followers")
    suspend fun createFollow(@Body body: FollowerRecord): Response<Unit>

    @DELETE("rest/v1/followers")
    suspend fun deleteFollow(
        @Query("follower_id") followerIdFilter: String,
        @Query("following_id") followingIdFilter: String
    ): Response<Unit>

    @GET("rest/v1/followers")
    suspend fun getFollowerIds(
        @Query("following_id") followingIdFilter: String,
        @Query("select") select: String = "follower_id,following_id"
    ): List<FollowerRecord>

    // --- COMMENTS ---
    @GET("rest/v1/comments")
    suspend fun getComments(
        @Query("video_id") videoIdFilter: String,
        @Query("select") select: String = "*,users(*)",
        @Query("order") order: String = "created_at.desc",
        @Query("limit") limit: Int = 500
    ): List<CommentItem>

    @GET("rest/v1/comments")
    suspend fun getCommentVideoRefs(
        @Query("video_id") videoIdInFilter: String,
        @Query("select") select: String = "video_id",
        @Query("limit") limit: Int = 2000
    ): List<CommentVideoRef>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/comments")
    suspend fun postComment(@Body body: CreateCommentRequest): List<CommentItem>

    @PATCH("rest/v1/videos")
    suspend fun updateVideoCounts(
        @Query("id") idFilter: String,
        @Body updates: Map<String, @JvmSuppressWildcards Any>
    ): Response<Unit>

    // --- HASHTAGS & SOUNDS ---
    @GET("rest/v1/hashtags")
    suspend fun getHashtags(
        @Query("select") select: String = "*",
        @Query("order") order: String = "views_count.desc",
        @Query("limit") limit: Int = 25
    ): List<HashtagItem>

    @Headers("Prefer: resolution=merge-duplicates")
    @POST("rest/v1/hashtags")
    suspend fun upsertHashtag(@Body body: Map<String, @JvmSuppressWildcards Any>): Response<Unit>

    @GET("rest/v1/sounds")
    suspend fun getSounds(
        @Query("select") select: String = "*",
        @Query("order") order: String = "usage_count.desc",
        @Query("limit") limit: Int = 30
    ): List<SoundItem>

    // --- NOTIFICATIONS ---
    @GET("rest/v1/notifications")
    suspend fun getNotifications(
        @Query("user_id") userIdFilter: String,
        @Query("select") select: String = "*,users!notifications_actor_id_fkey(*)",
        @Query("order") order: String = "created_at.desc",
        @Query("limit") limit: Int = 50
    ): List<NotificationItem>

    @POST("rest/v1/notifications")
    suspend fun createNotification(@Body body: CreateNotificationRequest): Response<Unit>

    @PATCH("rest/v1/notifications")
    suspend fun markAllNotificationsRead(
        @Query("user_id") userIdFilter: String,
        @Body body: Map<String, Boolean> = mapOf("is_read" to true)
    ): Response<Unit>

    @PATCH("rest/v1/notifications")
    suspend fun markNotificationRead(
        @Query("id") idFilter: String,
        @Body body: Map<String, Boolean> = mapOf("is_read" to true)
    ): Response<Unit>

    // --- CONVERSATIONS & MESSAGES ---
    @GET("rest/v1/conversations")
    suspend fun getConversations(
        @Query("or") participantOrFilter: String,
        @Query("select") select: String = "*",
        @Query("order") order: String = "updated_at.desc"
    ): List<ConversationItem>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/conversations")
    suspend fun createConversation(@Body body: CreateConversationRequest): List<ConversationItem>

    @PATCH("rest/v1/conversations")
    suspend fun updateConversationLastMessage(
        @Query("id") idFilter: String,
        @Body body: Map<String, String>
    ): Response<Unit>

    @GET("rest/v1/messages")
    suspend fun getMessages(
        @Query("conversation_id") conversationIdFilter: String,
        @Query("select") select: String = "*",
        @Query("order") order: String = "created_at.asc",
        @Query("limit") limit: Int = 200
    ): List<MessageItem>

    @GET("rest/v1/messages")
    suspend fun getMessageByClientId(
        @Query("conversation_id") conversationIdFilter: String,
        @Query("client_id") clientIdFilter: String,
        @Query("select") select: String = "*",
        @Query("limit") limit: Int = 1
    ): List<MessageItem>

    @GET("rest/v1/messages")
    suspend fun getUnreadMessagesForRecipient(
        @Query("sender_id") notSenderFilter: String,
        @Query("is_read") readFilter: String = "eq.false",
        @Query("select") select: String = "id,conversation_id,sender_id,is_read"
    ): List<MessageItem>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/messages")
    suspend fun sendMessageWithR2(@Body body: CreateMessageWithR2Request): List<MessageItem>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/messages")
    suspend fun sendMessage(@Body body: CreateMessageRequest): List<MessageItem>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/messages")
    suspend fun sendMessageLegacy(@Body body: CreateMessageLegacyRequest): List<MessageItem>

    @PATCH("rest/v1/messages")
    suspend fun updateMessagesStatus(
        @Query("conversation_id") conversationIdFilter: String,
        @Query("sender_id") notSenderFilter: String,
        @Query("status") statusFilter: String? = null,
        @Query("is_read") readFilter: String? = null,
        @Body body: Map<String, @JvmSuppressWildcards Any>
    ): Response<Unit>

    // --- MONETIZATION & GIFTS ---
    @GET("rest/v1/gifts")
    suspend fun getGifts(
        @Query("select") select: String = "*",
        @Query("order") order: String = "coin_cost.asc"
    ): List<GiftItem>

    @GET("rest/v1/transactions")
    suspend fun getTransactions(
        @Query("or") participantOrFilter: String,
        @Query("select") select: String = "*",
        @Query("order") order: String = "created_at.desc",
        @Query("limit") limit: Int = 40
    ): List<TransactionItem>

    // --- ADS, LIVE STREAMS, REPORTS, BLOCKS ---
    @GET("rest/v1/advertisements")
    suspend fun getActiveAds(
        @Query("is_active") activeFilter: String = "eq.true",
        @Query("select") select: String = "*"
    ): List<AdItem>

    @GET("rest/v1/live_streams")
    suspend fun getLiveStreams(
        @Query("is_live") liveFilter: String = "eq.true",
        @Query("select") select: String = "*,users(*)"
    ): List<LiveStreamItem>

    @Headers("Prefer: return=representation")
    @POST("rest/v1/reports")
    suspend fun createReport(@Body body: CreateReportRequest): List<ReportItem>

    @GET("rest/v1/app_settings")
    suspend fun getAppSettings(
        @Query("select") select: String = "*"
    ): List<AppSettingRecord>

    @GET("rest/v1/blocked_users")
    suspend fun getBlockedUsers(
        @Query("blocker_id") blockerIdFilter: String,
        @Query("select") select: String = "blocker_id,blocked_id"
    ): List<BlockedUserRecord>

    @Headers("Prefer: resolution=ignore-duplicates")
    @POST("rest/v1/blocked_users")
    suspend fun blockUser(@Body body: BlockUserRequest): Response<Unit>

    // --- RPC FUNCTIONS ---
    @POST("rest/v1/rpc/get_personalized_feed_videos")
    suspend fun getPersonalizedFeedVideos(
        @Body body: PersonalizedFeedRpcRequest,
        @Query("select") select: String? = SupabaseSelectColumns.FEED_VIDEO_SELECT
    ): List<VideoItem>

    @POST("rest/v1/rpc/record_user_video_watch")
    suspend fun recordUserVideoWatch(@Body body: RecordVideoWatchRpcRequest): Int

    @POST("rest/v1/rpc/get_user_feed_rotation_state")
    suspend fun getUserFeedRotationState(@Body body: Map<String, String>): List<FeedRotationStateDto>

    @POST("rest/v1/rpc/clear_user_feed_history")
    suspend fun clearUserFeedHistory(): Response<Unit>

    @POST("rest/v1/rpc/increment_video_views")
    suspend fun incrementVideoViews(@Body body: Map<String, String>): Response<Unit>

    @POST("rest/v1/rpc/increment_video_shares")
    suspend fun incrementVideoShares(@Body body: Map<String, String>): Response<Unit>

    @POST("rest/v1/rpc/sync_video_comments_count")
    suspend fun syncVideoCommentsCount(@Body body: Map<String, String>): Response<Int>

    @POST("rest/v1/rpc/toggle_video_like")
    suspend fun toggleVideoLike(@Body body: Map<String, String>): Boolean

    @POST("rest/v1/rpc/toggle_follow_user")
    suspend fun toggleFollowUser(@Body body: Map<String, String>): Boolean

    @POST("rest/v1/rpc/send_virtual_gift")
    suspend fun sendVirtualGift(@Body body: Map<String, @JvmSuppressWildcards Any>): Int

    @POST("rest/v1/rpc/claim_reward_coins")
    suspend fun claimRewardCoins(@Body body: Map<String, @JvmSuppressWildcards Any>): Int

    @POST("rest/v1/rpc/request_user_verification")
    suspend fun requestUserVerification(): Response<Unit>

    @POST("rest/v1/rpc/mark_conversation_delivered")
    suspend fun markConversationDelivered(@Body body: Map<String, String>): Response<Unit>

    @POST("rest/v1/rpc/mark_inbox_delivered")
    suspend fun markInboxDelivered(): Response<Unit>

    @POST("rest/v1/rpc/mark_conversation_read")
    suspend fun markConversationRead(@Body body: Map<String, String>): Response<Unit>

    @POST("rest/v1/rpc/get_unread_inbox_count")
    suspend fun getUnreadInboxCount(): Int
}
