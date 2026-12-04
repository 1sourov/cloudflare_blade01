package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AppSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "blade_prefs")

data class StoredSession(
    val accessToken: String = "",
    val refreshToken: String = "",
    val userId: String = "",
    val email: String = ""
) {
    val isLoggedIn: Boolean get() = accessToken.isNotBlank() && userId.isNotBlank()
}

data class WatchAffinitySnapshot(
    val categories: Map<String, Int> = emptyMap(),
    val creators: Map<String, Int> = emptyMap(),
    val hashtags: Map<String, Int> = emptyMap(),
    val seenVideos: Map<String, Int> = emptyMap(),
    val lastShownSeq: Map<String, Int> = emptyMap(),
    val skips: Map<String, Int> = emptyMap(),
    val videoWatchMs: Map<String, Long> = emptyMap(),
    val completedVideos: Set<String> = emptySet(),
    val repeatWatches: Map<String, Int> = emptyMap(),
    val lastWatchedAtMs: Map<String, Long> = emptyMap()
)

data class FeedReloadState(
    val reloadCycle: Int = 0,
    val surfacedSeq: Int = 0,
    val forYouOffset: Int = 0,
    val followingOffset: Int = 0,
    val lastBatchIds: List<String> = emptyList()
)

data class UserSettingsPrefs(
    val allowComments: Boolean = true,
    val suggestAccountToOthers: Boolean = true,
    val restrictedMode: Boolean = false,
    val notifyLikes: Boolean = true,
    val notifyComments: Boolean = true,
    val notifyFollowers: Boolean = true,
    val notifyMessages: Boolean = true,
    val personalizedAds: Boolean = true,
    val dailyScreenTimeMinutes: Int = 0,
    val sleepRemindersEnabled: Boolean = false,
    val familyRestrictedMode: Boolean = false,
    val familyRestrictDms: Boolean = false,
    val defaultPostPrivacy: String = "Public",
    val allowDownloads: Boolean = true,
    val allowReactions: Boolean = true,
    val autoCaptions: Boolean = false,
    val reduceMotion: Boolean = false,
    val dataSaverEnabled: Boolean = false
)

class AppPreferences(private val context: Context) {

    private object Keys {
        val DARK_MODE = booleanPreferencesKey("dark_mode")
        val LANGUAGE = stringPreferencesKey("language_code")
        val ACCESS_TOKEN = stringPreferencesKey("access_token")
        val REFRESH_TOKEN = stringPreferencesKey("refresh_token")
        val USER_ID = stringPreferencesKey("user_id")
        val USER_EMAIL = stringPreferencesKey("user_email")
        val WATCH_AFFINITY = stringPreferencesKey("watch_affinity_json")
        val FEED_RELOAD_STATE = stringPreferencesKey("feed_reload_state_json")
        val FEED_STATE_OWNER_ID = stringPreferencesKey("feed_state_owner_id")
        val APP_SETTINGS = stringPreferencesKey("admin_app_settings_json")
        val FAVORITE_FILTERS = stringSetPreferencesKey("studio_favorite_filters")
        val DOWNLOADED_FILTERS = stringSetPreferencesKey("studio_downloaded_filters")
        val STUDIO_DRAFT_JSON = stringPreferencesKey("studio_project_draft_json")
        val OAUTH_CODE_VERIFIER = stringPreferencesKey("oauth_code_verifier")
        val USER_SETTINGS_JSON = stringPreferencesKey("user_settings_json")
        val SEEN_INBOX_IDS_JSON = stringPreferencesKey("seen_inbox_ids_json")
    }

    val isDarkMode: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.DARK_MODE] ?: true
    }

    val languageCode: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.LANGUAGE] ?: "en"
    }

    val sessionFlow: Flow<StoredSession> = context.dataStore.data.map { prefs ->
        StoredSession(
            accessToken = prefs[Keys.ACCESS_TOKEN] ?: "",
            refreshToken = prefs[Keys.REFRESH_TOKEN] ?: "",
            userId = prefs[Keys.USER_ID] ?: "",
            email = prefs[Keys.USER_EMAIL] ?: ""
        )
    }

    suspend fun getSessionSnapshot(): StoredSession = sessionFlow.first()

    val userSettingsFlow: Flow<UserSettingsPrefs> = context.dataStore.data.map { prefs ->
        parseUserSettings(prefs[Keys.USER_SETTINGS_JSON].orEmpty())
    }

    suspend fun getUserSettingsSnapshot(): UserSettingsPrefs = userSettingsFlow.first()

    suspend fun saveUserSettings(settings: UserSettingsPrefs) {
        context.dataStore.edit { prefs ->
            prefs[Keys.USER_SETTINGS_JSON] = serializeUserSettings(settings)
        }
    }

    suspend fun clearWatchHistory() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.WATCH_AFFINITY)
            prefs.remove(Keys.FEED_RELOAD_STATE)
        }
    }

    suspend fun setDarkMode(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DARK_MODE] = enabled }
    }

    suspend fun setLanguageCode(code: String) {
        context.dataStore.edit { it[Keys.LANGUAGE] = code }
    }

    suspend fun saveSession(
        accessToken: String,
        refreshToken: String,
        userId: String,
        email: String
    ) {
        context.dataStore.edit { prefs ->
            val previousOwner = prefs[Keys.FEED_STATE_OWNER_ID].orEmpty()
            if (userId.isNotBlank() && previousOwner != userId) {
                prefs.remove(Keys.WATCH_AFFINITY)
                prefs.remove(Keys.FEED_RELOAD_STATE)
                prefs[Keys.FEED_STATE_OWNER_ID] = userId
            }
            prefs[Keys.ACCESS_TOKEN] = accessToken
            prefs[Keys.REFRESH_TOKEN] = refreshToken
            prefs[Keys.USER_ID] = userId
            prefs[Keys.USER_EMAIL] = email
        }
    }

    suspend fun clearSession() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.ACCESS_TOKEN)
            prefs.remove(Keys.REFRESH_TOKEN)
            prefs.remove(Keys.USER_ID)
            prefs.remove(Keys.USER_EMAIL)
            prefs.remove(Keys.FEED_STATE_OWNER_ID)
            prefs.remove(Keys.WATCH_AFFINITY)
            prefs.remove(Keys.FEED_RELOAD_STATE)
        }
    }

    val appSettingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        parseAppSettings(prefs[Keys.APP_SETTINGS].orEmpty())
    }

    suspend fun getAppSettingsSnapshot(): AppSettings = appSettingsFlow.first()

    suspend fun saveAppSettings(settings: AppSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.APP_SETTINGS] = JSONObject().apply {
                put("allowRegistrations", settings.allowRegistrations)
                put("allowVideoUploads", settings.allowVideoUploads)
                put("allowComments", settings.allowComments)
                put("maintenanceMode", settings.maintenanceMode)
                put("announcementBanner", settings.announcementBanner)
            }.toString()
        }
    }

    private fun parseAppSettings(raw: String): AppSettings = runCatching {
        if (raw.isBlank()) return AppSettings()
        val obj = JSONObject(raw)
        AppSettings(
            allowRegistrations = obj.optBoolean("allowRegistrations", true),
            allowVideoUploads = obj.optBoolean("allowVideoUploads", true),
            allowComments = obj.optBoolean("allowComments", true),
            maintenanceMode = obj.optBoolean("maintenanceMode", false),
            announcementBanner = obj.optString("announcementBanner", "")
        )
    }.getOrDefault(AppSettings())

    suspend fun getFeedReloadState(): FeedReloadState {
        val raw = context.dataStore.data.first()[Keys.FEED_RELOAD_STATE].orEmpty()
        if (raw.isBlank()) return FeedReloadState()
        return parseFeedReloadState(raw)
    }

    suspend fun updateFeedReloadState(
        forYou: Boolean,
        newlySurfacedIds: List<String>,
        incrementCycle: Boolean,
        nextOffset: Int
    ): FeedReloadState {
        var updated = FeedReloadState()
        context.dataStore.edit { prefs ->
            val current = parseFeedReloadState(prefs[Keys.FEED_RELOAD_STATE].orEmpty())
            val affinityRoot = readAffinityRoot(prefs)
            val videosObj = affinityRoot.optJSONObject("videos") ?: JSONObject()
            val seqObj = affinityRoot.optJSONObject("lastShownSeq") ?: JSONObject()

            var seq = current.surfacedSeq
            val cleanIds = newlySurfacedIds.filter { it.isNotBlank() }.distinct()
            cleanIds.forEach { id ->
                seq += 1
                if (videosObj.optInt(id, 0) == 0) {
                    putWithMinEviction(videosObj, id, 1, maxKeys = 1000)
                }
                putWithMinEviction(seqObj, id, seq, maxKeys = 1000)
            }
            if (cleanIds.isNotEmpty()) {
                affinityRoot.put("videos", videosObj)
                affinityRoot.put("lastShownSeq", seqObj)
                prefs[Keys.WATCH_AFFINITY] = affinityRoot.toString()
            }

            updated = current.copy(
                reloadCycle = if (incrementCycle) current.reloadCycle + 1 else current.reloadCycle,
                surfacedSeq = seq,
                forYouOffset = if (forYou) nextOffset.coerceAtLeast(0) else current.forYouOffset,
                followingOffset = if (!forYou) nextOffset.coerceAtLeast(0) else current.followingOffset,
                lastBatchIds = if (incrementCycle) cleanIds.takeLast(25) else current.lastBatchIds
            )
            prefs[Keys.FEED_RELOAD_STATE] = serializeFeedReloadState(updated)
        }
        return updated
    }

    private fun parseFeedReloadState(raw: String): FeedReloadState = runCatching {
        if (raw.isBlank()) return FeedReloadState()
        val root = JSONObject(raw)
        val idsArray = root.optJSONArray("lastBatchIds") ?: root.optJSONArray("recentVideoIds")
        val ids = buildList {
            if (idsArray != null) {
                for (i in 0 until idsArray.length()) {
                    val id = idsArray.optString(i, "")
                    if (id.isNotBlank()) add(id)
                }
            }
        }
        FeedReloadState(
            reloadCycle = root.optInt("reloadCycle", 0),
            surfacedSeq = root.optInt("surfacedSeq", 0),
            forYouOffset = root.optInt("forYouOffset", 0),
            followingOffset = root.optInt("followingOffset", 0),
            lastBatchIds = ids
        )
    }.getOrDefault(FeedReloadState())

    private fun serializeFeedReloadState(state: FeedReloadState): String {
        val arr = JSONArray()
        state.lastBatchIds.forEach { arr.put(it) }
        return JSONObject().apply {
            put("reloadCycle", state.reloadCycle)
            put("surfacedSeq", state.surfacedSeq)
            put("forYouOffset", state.forYouOffset)
            put("followingOffset", state.followingOffset)
            put("lastBatchIds", arr)
        }.toString()
    }

    suspend fun getWatchAffinity(): WatchAffinitySnapshot {
        val raw = context.dataStore.data.first()[Keys.WATCH_AFFINITY].orEmpty()
        if (raw.isBlank()) return WatchAffinitySnapshot()
        return runCatching {
            val root = JSONObject(raw)
            WatchAffinitySnapshot(
                categories = jsonToIntMap(root.optJSONObject("categories")),
                creators = jsonToIntMap(root.optJSONObject("creators")),
                hashtags = jsonToIntMap(root.optJSONObject("hashtags")),
                seenVideos = jsonToIntMap(root.optJSONObject("videos")),
                lastShownSeq = jsonToIntMap(root.optJSONObject("lastShownSeq")),
                skips = jsonToIntMap(root.optJSONObject("skips")),
                videoWatchMs = jsonToLongMap(root.optJSONObject("videoWatchMs")),
                completedVideos = jsonArrayToSet(root.optJSONArray("completedVideos")),
                repeatWatches = jsonToIntMap(root.optJSONObject("repeatWatches")),
                lastWatchedAtMs = jsonToLongMap(root.optJSONObject("lastWatchedAtMs"))
            )
        }.getOrDefault(WatchAffinitySnapshot())
    }

    suspend fun markVideoSeen(videoId: String) {
        if (videoId.isBlank()) return
        val nowMs = System.currentTimeMillis()
        context.dataStore.edit { prefs ->
            val reloadState = parseFeedReloadState(prefs[Keys.FEED_RELOAD_STATE].orEmpty())
            val nextSeq = reloadState.surfacedSeq + 1

            val root = readAffinityRoot(prefs)
            val videosObj = root.optJSONObject("videos") ?: JSONObject()
            val seqObj = root.optJSONObject("lastShownSeq") ?: JSONObject()
            val watchedAtObj = root.optJSONObject("lastWatchedAtMs") ?: JSONObject()
            val currentSeen = videosObj.optInt(videoId, 0)
            putWithMinEviction(videosObj, videoId, (currentSeen + 1).coerceAtMost(10_000), maxKeys = 1000)
            putWithMinEviction(seqObj, videoId, nextSeq, maxKeys = 1000)
            putLongWithMinEviction(watchedAtObj, videoId, nowMs, maxKeys = 600)
            root.put("videos", videosObj)
            root.put("lastShownSeq", seqObj)
            root.put("lastWatchedAtMs", watchedAtObj)

            prefs[Keys.WATCH_AFFINITY] = root.toString()
            prefs[Keys.FEED_RELOAD_STATE] = serializeFeedReloadState(
                reloadState.copy(surfacedSeq = nextSeq)
            )
        }
    }

    suspend fun recordNormalizedWatchMetrics(
        videoId: String,
        watchedMs: Long,
        durationMs: Long,
        completed: Boolean,
        loopCount: Int,
        isQuickSkip: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (videoId.isBlank()) return
        val cleanWatchMs = watchedMs.coerceAtLeast(0L)
        val effectiveCompleted = completed || (durationMs > 0L && cleanWatchMs >= (durationMs * 0.85).toLong())
        context.dataStore.edit { prefs ->
            val root = readAffinityRoot(prefs)
            val watchMsObj = root.optJSONObject("videoWatchMs") ?: JSONObject()
            val prevWatchMs = watchMsObj.optLong(videoId, 0L)
            putLongWithMinEviction(watchMsObj, videoId, maxOf(prevWatchMs, cleanWatchMs), maxKeys = 400)
            root.put("videoWatchMs", watchMsObj)

            val watchedAtObj = root.optJSONObject("lastWatchedAtMs") ?: JSONObject()
            putLongWithMinEviction(watchedAtObj, videoId, nowMs, maxKeys = 600)
            root.put("lastWatchedAtMs", watchedAtObj)

            if (isQuickSkip) {
                val skipsObj = root.optJSONObject("skips") ?: JSONObject()
                adjustCapped(skipsObj, videoId, 1, minVal = 0, maxVal = 50, maxKeys = 300)
                root.put("skips", skipsObj)
            }

            if (loopCount >= 2 || (durationMs > 0L && cleanWatchMs >= (durationMs * 1.45).toLong())) {
                val repeatsObj = root.optJSONObject("repeatWatches") ?: JSONObject()
                val prevLoops = repeatsObj.optInt(videoId, 0)
                putWithMinEviction(repeatsObj, videoId, maxOf(prevLoops + 1, loopCount).coerceAtMost(50), maxKeys = 300)
                root.put("repeatWatches", repeatsObj)
            }

            if (effectiveCompleted) {
                val completedSet = jsonArrayToSet(root.optJSONArray("completedVideos")).toMutableList()
                if (videoId !in completedSet) {
                    completedSet.add(videoId)
                    val trimmed = if (completedSet.size > 400) completedSet.takeLast(400) else completedSet
                    val nextArr = JSONArray()
                    trimmed.forEach { nextArr.put(it) }
                    root.put("completedVideos", nextArr)
                }
            }

            prefs[Keys.WATCH_AFFINITY] = root.toString()
        }
    }

    suspend fun recordWatchAffinity(
        creatorId: String,
        categories: List<String>,
        hashtags: List<String>,
        weight: Int
    ) {
        if (weight == 0) return
        context.dataStore.edit { prefs ->
            val root = readAffinityRoot(prefs)

            val categoriesObj = root.optJSONObject("categories") ?: JSONObject()
            val creatorsObj = root.optJSONObject("creators") ?: JSONObject()
            val hashtagsObj = root.optJSONObject("hashtags") ?: JSONObject()

            categories.forEach { cat ->
                val cleanCategory = cat.trim().lowercase()
                if (cleanCategory.isNotBlank() && cleanCategory != "all") {
                    adjustCapped(categoriesObj, cleanCategory, weight)
                }
            }
            if (creatorId.isNotBlank()) {
                adjustCapped(creatorsObj, creatorId, weight)
            }
            hashtags.forEach { tag ->
                val cleanTag = tag.trim().removePrefix("#").lowercase()
                if (cleanTag.isNotBlank()) {
                    adjustCapped(hashtagsObj, cleanTag, weight)
                }
            }

            root.put("categories", categoriesObj)
            root.put("creators", creatorsObj)
            root.put("hashtags", hashtagsObj)
            prefs[Keys.WATCH_AFFINITY] = root.toString()
        }
    }

    private fun readAffinityRoot(prefs: Preferences): JSONObject = runCatching {
        val existing = prefs[Keys.WATCH_AFFINITY].orEmpty()
        if (existing.isBlank()) JSONObject() else JSONObject(existing)
    }.getOrDefault(JSONObject())

    private fun putWithMinEviction(
        obj: JSONObject,
        key: String,
        value: Int,
        maxKeys: Int
    ) {
        obj.put(key, value)
        if (obj.length() > maxKeys) {
            var evictKey: String? = null
            var minVal = Int.MAX_VALUE
            val iter = obj.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                val v = obj.optInt(k, 0)
                if (v < minVal && k != key) {
                    minVal = v
                    evictKey = k
                }
            }
            if (evictKey != null) obj.remove(evictKey)
        }
    }

    private fun putLongWithMinEviction(
        obj: JSONObject,
        key: String,
        value: Long,
        maxKeys: Int
    ) {
        obj.put(key, value)
        if (obj.length() > maxKeys) {
            var evictKey: String? = null
            var minVal = Long.MAX_VALUE
            val iter = obj.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                val v = obj.optLong(k, 0L)
                if (v < minVal && k != key) {
                    minVal = v
                    evictKey = k
                }
            }
            if (evictKey != null) obj.remove(evictKey)
        }
    }

    private fun adjustCapped(
        obj: JSONObject,
        key: String,
        delta: Int,
        minVal: Int = -200,
        maxVal: Int = 10_000,
        maxKeys: Int = 120
    ) {
        val current = obj.optInt(key, 0)
        obj.put(key, (current + delta).coerceIn(minVal, maxVal))
        if (obj.length() > maxKeys) {
            var evictKey: String? = null
            var minAbs = Int.MAX_VALUE
            val iter = obj.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                val v = kotlin.math.abs(obj.optInt(k, 0))
                if (v < minAbs && k != key) {
                    minAbs = v
                    evictKey = k
                }
            }
            if (evictKey != null) obj.remove(evictKey)
        }
    }

    private fun jsonToIntMap(obj: JSONObject?): Map<String, Int> {
        if (obj == null) return emptyMap()
        val result = mutableMapOf<String, Int>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            result[k] = obj.optInt(k, 0)
        }
        return result
    }

    private fun jsonToLongMap(obj: JSONObject?): Map<String, Long> {
        if (obj == null) return emptyMap()
        val result = mutableMapOf<String, Long>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            result[k] = obj.optLong(k, 0L)
        }
        return result
    }

    private fun jsonArrayToSet(arr: JSONArray?): Set<String> {
        if (arr == null || arr.length() == 0) return emptySet()
        return buildSet(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "")
                if (item.isNotBlank()) add(item)
            }
        }
    }

    suspend fun getFavoriteFilterIds(defaults: Set<String>): Set<String> {
        val prefs = context.dataStore.data.first()
        return prefs[Keys.FAVORITE_FILTERS] ?: defaults
    }

    suspend fun saveFavoriteFilterIds(ids: Set<String>) {
        context.dataStore.edit { it[Keys.FAVORITE_FILTERS] = ids }
    }

    suspend fun getDownloadedFilterIds(defaults: Set<String>): Set<String> {
        val prefs = context.dataStore.data.first()
        return prefs[Keys.DOWNLOADED_FILTERS] ?: defaults
    }

    suspend fun saveDownloadedFilterIds(ids: Set<String>) {
        context.dataStore.edit { it[Keys.DOWNLOADED_FILTERS] = ids }
    }

    suspend fun getSavedStudioDraftJson(): String? {
        return context.dataStore.data.first()[Keys.STUDIO_DRAFT_JSON]?.takeIf { it.isNotBlank() }
    }

    suspend fun saveStudioDraftJson(json: String) {
        context.dataStore.edit { it[Keys.STUDIO_DRAFT_JSON] = json }
    }

    suspend fun clearSavedStudioDraft() {
        context.dataStore.edit { it.remove(Keys.STUDIO_DRAFT_JSON) }
    }

    suspend fun savePendingOAuthVerifier(verifier: String) {
        context.dataStore.edit { it[Keys.OAUTH_CODE_VERIFIER] = verifier }
    }

    suspend fun consumePendingOAuthVerifier(): String {
        val prefs = context.dataStore.data.first()
        val verifier = prefs[Keys.OAUTH_CODE_VERIFIER].orEmpty()
        if (verifier.isNotBlank()) {
            context.dataStore.edit { it.remove(Keys.OAUTH_CODE_VERIFIER) }
        }
        return verifier
    }

    private fun serializeUserSettings(s: UserSettingsPrefs): String = JSONObject().apply {
        put("allowComments", s.allowComments)
        put("suggestAccountToOthers", s.suggestAccountToOthers)
        put("restrictedMode", s.restrictedMode)
        put("notifyLikes", s.notifyLikes)
        put("notifyComments", s.notifyComments)
        put("notifyFollowers", s.notifyFollowers)
        put("notifyMessages", s.notifyMessages)
        put("personalizedAds", s.personalizedAds)
        put("dailyScreenTimeMinutes", s.dailyScreenTimeMinutes)
        put("sleepRemindersEnabled", s.sleepRemindersEnabled)
        put("familyRestrictedMode", s.familyRestrictedMode)
        put("familyRestrictDms", s.familyRestrictDms)
        put("defaultPostPrivacy", s.defaultPostPrivacy)
        put("allowDownloads", s.allowDownloads)
        put("allowReactions", s.allowReactions)
        put("autoCaptions", s.autoCaptions)
        put("reduceMotion", s.reduceMotion)
        put("dataSaverEnabled", s.dataSaverEnabled)
    }.toString()

    private fun parseUserSettings(raw: String): UserSettingsPrefs = runCatching {
        if (raw.isBlank()) return UserSettingsPrefs()
        val obj = JSONObject(raw)
        UserSettingsPrefs(
            allowComments = obj.optBoolean("allowComments", true),
            suggestAccountToOthers = obj.optBoolean("suggestAccountToOthers", true),
            restrictedMode = obj.optBoolean("restrictedMode", false),
            notifyLikes = obj.optBoolean("notifyLikes", true),
            notifyComments = obj.optBoolean("notifyComments", true),
            notifyFollowers = obj.optBoolean("notifyFollowers", true),
            notifyMessages = obj.optBoolean("notifyMessages", true),
            personalizedAds = obj.optBoolean("personalizedAds", true),
            dailyScreenTimeMinutes = obj.optInt("dailyScreenTimeMinutes", 0),
            sleepRemindersEnabled = obj.optBoolean("sleepRemindersEnabled", false),
            familyRestrictedMode = obj.optBoolean("familyRestrictedMode", false),
            familyRestrictDms = obj.optBoolean("familyRestrictDms", false),
            defaultPostPrivacy = obj.optString("defaultPostPrivacy", "Public").ifBlank { "Public" },
            allowDownloads = obj.optBoolean("allowDownloads", true),
            allowReactions = obj.optBoolean("allowReactions", true),
            autoCaptions = obj.optBoolean("autoCaptions", false),
            reduceMotion = obj.optBoolean("reduceMotion", false),
            dataSaverEnabled = obj.optBoolean("dataSaverEnabled", false)
        )
    }.getOrDefault(UserSettingsPrefs())

    suspend fun getSeenMessageIds(userId: String): Set<String> =
        readSeenIdsForUser(userId, "msgIds")

    suspend fun markMessagesSeen(userId: String, messageIds: Collection<String>) {
        appendSeenIdsForUser(userId, "msgIds", messageIds, maxEntries = 600)
    }

    suspend fun getSeenNotificationIds(userId: String): Set<String> =
        readSeenIdsForUser(userId, "notifIds")

    suspend fun markNotificationsSeen(userId: String, notificationIds: Collection<String>) {
        appendSeenIdsForUser(userId, "notifIds", notificationIds, maxEntries = 400)
    }

    private suspend fun readSeenIdsForUser(userId: String, field: String): Set<String> {
        if (userId.isBlank()) return emptySet()
        val raw = context.dataStore.data.first()[Keys.SEEN_INBOX_IDS_JSON].orEmpty()
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val root = JSONObject(raw)
            val userObj = root.optJSONObject(userId) ?: return emptySet()
            val arr = userObj.optJSONArray(field) ?: return emptySet()
            buildSet(arr.length()) {
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i, "")
                    if (id.isNotBlank()) add(id)
                }
            }
        }.getOrDefault(emptySet())
    }

    private suspend fun appendSeenIdsForUser(
        userId: String,
        field: String,
        newIds: Collection<String>,
        maxEntries: Int
    ) {
        val cleanIds = newIds.map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("local_") }
        if (userId.isBlank() || cleanIds.isEmpty()) return
        context.dataStore.edit { prefs ->
            val raw = prefs[Keys.SEEN_INBOX_IDS_JSON].orEmpty()
            val root = runCatching {
                if (raw.isBlank()) JSONObject() else JSONObject(raw)
            }.getOrDefault(JSONObject())
            val userObj = root.optJSONObject(userId) ?: JSONObject()
            val existingArr = userObj.optJSONArray(field)
            val ordered = LinkedHashSet<String>()
            if (existingArr != null) {
                for (i in 0 until existingArr.length()) {
                    val id = existingArr.optString(i, "")
                    if (id.isNotBlank()) ordered.add(id)
                }
            }
            ordered.addAll(cleanIds)
            val trimmed = if (ordered.size > maxEntries) {
                ordered.drop(ordered.size - maxEntries)
            } else {
                ordered.toList()
            }
            val nextArr = JSONArray()
            trimmed.forEach { nextArr.put(it) }
            userObj.put(field, nextArr)
            root.put(userId, userObj)
            prefs[Keys.SEEN_INBOX_IDS_JSON] = root.toString()
        }
    }
}
