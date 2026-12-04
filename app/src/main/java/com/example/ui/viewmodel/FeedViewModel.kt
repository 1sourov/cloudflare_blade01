package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.AdItem
import com.example.data.model.CommentItem
import com.example.data.model.GiftItem
import com.example.data.model.UiState
import com.example.data.model.UserProfile
import com.example.data.model.VideoItem
import com.example.data.model.organizeCommentThread
import com.example.data.remote.RealtimeVideoEvent
import com.example.data.repository.BladeRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class FeedTab { FOR_YOU, FOLLOWING }

data class FeedUiState(
    val selectedTab: FeedTab = FeedTab.FOR_YOU,
    val videosState: UiState<List<VideoItem>> = UiState.Loading,
    val isLoadingMore: Boolean = false,
    val feedVersion: Int = 0,
    val activeAds: List<AdItem> = emptyList(),
    val commentsVideoId: String? = null,
    val commentsState: UiState<List<CommentItem>> = UiState.Loading,
    val likersVideoId: String? = null,
    val likersState: UiState<List<UserProfile>> = UiState.Loading,
    val targetVideoState: UiState<VideoItem> = UiState.Loading,
    val giftTargetVideo: VideoItem? = null,
    val gifts: List<GiftItem> = emptyList(),
    val feedbackMessage: String? = null,
    val requireAuthPrompt: Boolean = false
)

class FeedViewModel(private val repository: BladeRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(FeedUiState())
    val uiState: StateFlow<FeedUiState> = _uiState.asStateFlow()

    private var activePageIndex: Int = 0
    private val recordedMilestones = mutableSetOf<String>()
    private val watchedInRotationIds = mutableSetOf<String>()
    private val sessionShownIds = LinkedHashSet<String>()
    private val tailSyncedForPage = mutableSetOf<String>()
    private var currentAnchorVideo: VideoItem? = null
    private var consecutiveRelatedCount: Int = 0
    private var activeReloadCycle: Int = 0
    private var replayBatchCycle: Int = 0
    private var paginationOffset: Int = 0
    private var hasMoreServerVideos: Boolean = true
    private var hasMoreVideos: Boolean = true
    private var suppressedLeaveFeedVersion: Int = -1
    private var loadFeedJob: Job? = null
    private var loadMoreJob: Job? = null
    private var syncTailJob: Job? = null
    private var openCommentsJob: Job? = null
    private var realtimeVideosJob: Job? = null
    private var lastSyncedAuthKey: String? = null
    private val inFlightLikeIds = mutableSetOf<String>()

    val isOnline: StateFlow<Boolean> = repository.isOnline

    private fun currentFeedType(): String =
        if (_uiState.value.selectedTab == FeedTab.FOLLOWING) "following" else "for_you"

    init {
        loadFeed(FeedTab.FOR_YOU, isFreshReload = false)
        startPublicVideoRealtimeListener()
        viewModelScope.launch {
            repository.commentCountOverrides.collect { overrides ->
                if (overrides.isEmpty()) return@collect
                _uiState.update { state ->
                    val currentList = (state.videosState as? UiState.Success)?.data
                    val updatedList = currentList?.map { v ->
                        val count = overrides[v.id]
                        if (count != null && count != v.commentsCount) v.copy(commentsCount = count) else v
                    }
                    val currentTarget = (state.targetVideoState as? UiState.Success)?.data
                    val updatedTarget = if (currentTarget != null) {
                        val count = overrides[currentTarget.id]
                        if (count != null && count != currentTarget.commentsCount) {
                            currentTarget.copy(commentsCount = count)
                        } else {
                            currentTarget
                        }
                    } else {
                        null
                    }
                    state.copy(
                        videosState = updatedList?.let { UiState.Success(it) } ?: state.videosState,
                        targetVideoState = updatedTarget?.let { UiState.Success(it) } ?: state.targetVideoState
                    )
                }
            }
        }
        viewModelScope.launch {
            var wasOnline = repository.isOnline.value
            repository.isOnline.collect { online ->
                if (!wasOnline && online) {
                    val state = _uiState.value.videosState
                    val emptySuccess = (state as? UiState.Success)?.data?.isEmpty() == true
                    if (state is UiState.Error || emptySuccess) {
                        loadFeed(tab = _uiState.value.selectedTab, isFreshReload = false)
                    } else {
                        onAppForegrounded()
                    }
                    startPublicVideoRealtimeListener()
                }
                wasOnline = online
            }
        }
    }

    private fun startPublicVideoRealtimeListener() {
        realtimeVideosJob?.cancel()
        realtimeVideosJob = viewModelScope.launch {
            var reconnectAttempts = 0
            while (isActive) {
                var disconnected = false
                runCatching {
                    repository.observePublicVideosRealtime().collect { event ->
                        when (event) {
                            RealtimeVideoEvent.Connected -> {
                                reconnectAttempts = 0
                                val hasLoaded = (_uiState.value.videosState as? UiState.Success)?.data?.isNotEmpty() == true
                                if (hasLoaded) {
                                    onAppForegrounded()
                                }
                            }
                            is RealtimeVideoEvent.VideoChanged -> {
                                if (event.privacy.equals("public", ignoreCase = true) &&
                                    event.moderationStatus.equals("approved", ignoreCase = true)
                                ) {
                                    spliceIncomingPublishedVideoById(event.videoId)
                                }
                            }
                            is RealtimeVideoEvent.VideoRemoved -> {
                                val currentList = (_uiState.value.videosState as? UiState.Success)?.data.orEmpty()
                                val activeId = currentList.getOrNull(activePageIndex)?.id
                                if (event.videoId != activeId && currentList.any { it.id == event.videoId }) {
                                    removeVideo(event.videoId)
                                }
                            }
                            RealtimeVideoEvent.Disconnected -> {
                                disconnected = true
                            }
                        }
                    }
                }
                if (!isActive) break
                reconnectAttempts = (reconnectAttempts + 1).coerceAtMost(5)
                val waitMs = if (disconnected) (3_000L * reconnectAttempts) else 15_000L
                delay(waitMs)
            }
        }
    }

    fun onSessionAuthChanged(isSessionInitialized: Boolean, userId: String?) {
        if (!isSessionInitialized) return
        val authKey = userId?.takeIf { it.isNotBlank() } ?: "ANON"
        if (lastSyncedAuthKey == null) {
            lastSyncedAuthKey = authKey
            startPublicVideoRealtimeListener()
            val state = _uiState.value.videosState
            val isErrorOrEmpty = state is UiState.Error || (state as? UiState.Success)?.data.isNullOrEmpty()
            if (userId != null || isErrorOrEmpty) {
                loadFeed(tab = _uiState.value.selectedTab, isFreshReload = false)
            }
        } else if (lastSyncedAuthKey != authKey) {
            lastSyncedAuthKey = authKey
            watchedInRotationIds.clear()
            sessionShownIds.clear()
            currentAnchorVideo = null
            consecutiveRelatedCount = 0
            startPublicVideoRealtimeListener()
            loadFeed(tab = _uiState.value.selectedTab, isFreshReload = false)
        }
    }

    fun onAppForegrounded() {
        val state = _uiState.value.videosState
        val isEmptyOrError = state is UiState.Error || (state as? UiState.Success)?.data.isNullOrEmpty()
        if (isEmptyOrError) {
            loadFeed(tab = _uiState.value.selectedTab, isFreshReload = false)
            return
        }
        if (!repository.isOnline.value) return
        val isForYou = _uiState.value.selectedTab == FeedTab.FOR_YOU
        viewModelScope.launch {
            repository.fetchLatestApprovedVideos(forYou = isForYou, limit = 8)
                .onSuccess { latest ->
                    if (latest.isNotEmpty()) {
                        spliceIncomingPublishedVideos(latest)
                    }
                }
        }
    }

    private fun spliceIncomingPublishedVideoById(videoId: String) {
        if (videoId.isBlank()) return
        val currentList = (_uiState.value.videosState as? UiState.Success)?.data.orEmpty()
        if (currentList.any { it.id == videoId }) return
        viewModelScope.launch {
            repository.fetchApprovedPublicVideoById(videoId).onSuccess { video ->
                if (video != null) {
                    spliceIncomingPublishedVideos(listOf(video))
                }
            }
        }
    }

    internal fun spliceIncomingPublishedVideos(incoming: List<VideoItem>) {
        if (incoming.isEmpty()) return
        val state = _uiState.value
        if (state.videosState is UiState.Loading) return
        val isFollowingTab = state.selectedTab == FeedTab.FOLLOWING
        val eligibleIncoming = incoming.filter { v ->
            v.moderationStatus.equals("approved", ignoreCase = true) &&
                v.privacy.equals("public", ignoreCase = true) &&
                (!isFollowingTab || v.isFollowingCreator)
        }
        if (eligibleIncoming.isEmpty()) return

        val currentList = (state.videosState as? UiState.Success)?.data.orEmpty()
        if (currentList.isEmpty()) {
            val mixed = repository.mixCreatorsNewestFirst(eligibleIncoming).distinctBy { it.id }
            mixed.forEach {
                watchedInRotationIds.remove(it.id)
                sessionShownIds.add(it.id)
            }
            hasMoreServerVideos = true
            hasMoreVideos = true
            paginationOffset = mixed.size
            _uiState.update {
                it.copy(
                    videosState = UiState.Success(mixed),
                    isLoadingMore = false,
                    feedVersion = it.feedVersion + 1
                )
            }
            return
        }

        val existingIds = currentList.mapTo(HashSet()) { it.id }
        val newAdditions = eligibleIncoming.filterNot {
            it.id in existingIds || it.id in watchedInRotationIds || it.id in sessionShownIds
        }
        if (newAdditions.isEmpty()) return

        val pivot = (activePageIndex + 1).coerceIn(0, currentList.size)
        val prefix = currentList.take(pivot)
        val tail = currentList.drop(pivot)
        val mixedAdditions = repository.mixCreatorsNewestFirst(
            videos = newAdditions,
            initialLastCreatorId = prefix.lastOrNull()?.userId
        )
        val reorderedTail = repository.avoidConsecutiveCreatorsPreservingOrder(
            videos = tail,
            initialLastCreatorId = mixedAdditions.lastOrNull()?.userId
        )
        val merged = (prefix + mixedAdditions + reorderedTail).distinctBy { it.id }
        merged.forEach { sessionShownIds.add(it.id) }
        hasMoreServerVideos = true
        hasMoreVideos = true
        _uiState.update { latest ->
            latest.copy(videosState = UiState.Success(merged))
        }
    }

    fun prefetchAround(index: Int, dataSaverEnabled: Boolean) {
        if (dataSaverEnabled || !repository.isOnline.value) return
        val videos = (_uiState.value.videosState as? UiState.Success)?.data ?: return
        val nextUrls = (1..3).mapNotNull { offset ->
            videos.getOrNull(index + offset)
                ?.takeIf { !it.privacy.equals("private", ignoreCase = true) }
                ?.videoUrl
                ?.takeIf { it.isNotBlank() }
        }
        if (nextUrls.isNotEmpty()) {
            repository.prefetchVideos(nextUrls)
        }
    }

    fun selectTab(tab: FeedTab) {
        loadFeed(tab = tab, isFreshReload = true)
    }

    fun retryIfUnavailable() {
        val state = _uiState.value.videosState
        val isEmptyForYou = _uiState.value.selectedTab == FeedTab.FOR_YOU &&
            (state as? UiState.Success)?.data?.isEmpty() == true
        if (state is UiState.Error || isEmptyForYou) {
            loadFeed(tab = _uiState.value.selectedTab, isFreshReload = false)
        }
    }

    fun onNewVideoPublished(video: VideoItem) {
        watchedInRotationIds.remove(video.id)
        hasMoreServerVideos = true
        hasMoreVideos = true
        if (video.privacy.lowercase() != "public") {
            loadFeed(tab = FeedTab.FOR_YOU, isFreshReload = false)
            return
        }
        val existing = (_uiState.value.videosState as? UiState.Success)?.data.orEmpty()
        val updated = repository.mixVideosWithPinnedFirst(video, existing).distinctBy { it.id }
        sessionShownIds.clear()
        updated.forEach { sessionShownIds.add(it.id) }
        activePageIndex = 0
        paginationOffset = updated.size
        _uiState.update {
            it.copy(
                selectedTab = FeedTab.FOR_YOU,
                videosState = UiState.Success(updated),
                isLoadingMore = false,
                feedVersion = it.feedVersion + 1
            )
        }
        loadFeedJob?.cancel()
        loadFeedJob = viewModelScope.launch {
            val res = repository.fetchFeed(forYou = true, offset = 0)
            res.onSuccess { remoteList ->
                val currentList = (_uiState.value.videosState as? UiState.Success)?.data.orEmpty()
                if (activePageIndex <= 0 || currentList.isEmpty()) {
                    val combinedPool = (remoteList + currentList).distinctBy { it.id }
                    val synced = repository.mixVideosWithPinnedFirst(video, combinedPool).distinctBy { it.id }
                    sessionShownIds.clear()
                    synced.forEach { sessionShownIds.add(it.id) }
                    paginationOffset = synced.size
                    hasMoreServerVideos = synced.isNotEmpty()
                    hasMoreVideos = synced.isNotEmpty()
                    _uiState.update { latest ->
                        latest.copy(videosState = UiState.Success(synced))
                    }
                } else {
                    spliceIncomingPublishedVideos(remoteList)
                }
            }
        }
    }

    companion object {
        fun prependPublishedVideo(current: List<VideoItem>, video: VideoItem): List<VideoItem> =
            (listOf(video) + current).distinctBy { it.id }
    }

    fun loadFeed(
        tab: FeedTab = _uiState.value.selectedTab,
        isFreshReload: Boolean = false
    ) {
        loadFeedJob?.cancel()
        loadMoreJob?.cancel()
        syncTailJob?.cancel()
        loadFeedJob = viewModelScope.launch {
            val previousTab = _uiState.value.selectedTab
            val previousVideos = (_uiState.value.videosState as? UiState.Success)?.data.orEmpty()
            val previousPageIndex = activePageIndex
            val prevActiveVideo = previousVideos.getOrNull(previousPageIndex)
            val isForYou = tab == FeedTab.FOR_YOU
            val prevFeedType = if (previousTab == FeedTab.FOLLOWING) "following" else "for_you"

            suppressedLeaveFeedVersion = _uiState.value.feedVersion
            activePageIndex = 0
            recordedMilestones.clear()
            tailSyncedForPage.clear()
            sessionShownIds.clear()
            replayBatchCycle = 0
            hasMoreServerVideos = true
            hasMoreVideos = true
            if (previousTab != tab) {
                watchedInRotationIds.clear()
                currentAnchorVideo = null
                consecutiveRelatedCount = 0
            } else if (isFreshReload) {
                currentAnchorVideo = null
                consecutiveRelatedCount = 0
            }
            _uiState.update {
                it.copy(
                    selectedTab = tab,
                    videosState = UiState.Loading,
                    isLoadingMore = false
                )
            }

            if (isFreshReload && prevActiveVideo != null && previousTab == tab) {
                watchedInRotationIds.add(prevActiveVideo.id)
                repository.recordVideoView(prevActiveVideo, feedType = prevFeedType)
            }

            val currentPersisted = repository.getFeedReloadState()
            val reloadState = if (isFreshReload) {
                val surfacedIds = if (previousVideos.isNotEmpty() && prevActiveVideo != null) {
                    listOf(prevActiveVideo.id)
                } else {
                    emptyList()
                }
                repository.updateFeedReloadState(
                    forYou = isForYou,
                    newlySurfacedIds = surfacedIds,
                    incrementCycle = true,
                    nextOffset = 0
                )
            } else {
                currentPersisted
            }

            activeReloadCycle = reloadState.reloadCycle

            val result = repository.fetchFeed(
                forYou = isForYou,
                offset = 0,
                demoteIds = reloadState.lastBatchIds.toSet(),
                reloadCycle = activeReloadCycle,
                currentSeq = reloadState.surfacedSeq,
                anchorVideoId = currentAnchorVideo?.id,
                excludeIds = if (isFreshReload && previousTab == tab && prevActiveVideo != null) {
                    setOf(prevActiveVideo.id)
                } else {
                    emptySet()
                },
                recentRelatedCount = consecutiveRelatedCount
            )
            val ads = repository.fetchFeedAds()
            result.fold(
                onSuccess = { rawList ->
                    val list = rawList.distinctBy { it.id }
                    list.forEach { sessionShownIds.add(it.id) }
                    paginationOffset = list.size
                    hasMoreServerVideos = list.isNotEmpty()
                    hasMoreVideos = list.isNotEmpty()
                    _uiState.update {
                        it.copy(
                            videosState = UiState.Success(list),
                            isLoadingMore = false,
                            feedVersion = it.feedVersion + 1,
                            activeAds = ads
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            videosState = UiState.Error(err.message ?: "Failed to load feed"),
                            isLoadingMore = false
                        )
                    }
                }
            )
        }
    }

    private fun computeExcludeIdsForNextFetch(
        current: List<VideoItem>,
        currentIndex: Int
    ): Set<String> {
        val result = LinkedHashSet<String>(sessionShownIds.size + current.size + watchedInRotationIds.size)
        sessionShownIds.forEach { if (it.isNotBlank()) result.add(it) }
        current.forEach { if (it.id.isNotBlank()) result.add(it.id) }
        watchedInRotationIds.forEach { if (it.isNotBlank()) result.add(it) }
        current.getOrNull(currentIndex)?.id?.takeIf { it.isNotBlank() }?.let { result.add(it) }
        return result
    }

    fun loadMoreIfNeeded(currentIndex: Int) {
        val state = _uiState.value
        if (state.isLoadingMore || !hasMoreVideos) return
        val current = (state.videosState as? UiState.Success)?.data ?: return
        if (current.isEmpty()) return
        val triggerThreshold = if (current.size <= 4) 0 else (current.size - 4)
        if (currentIndex < triggerThreshold) return

        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true) }
            val isForYou = state.selectedTab == FeedTab.FOR_YOU
            val excludeForFetch = computeExcludeIdsForNextFetch(current, currentIndex)
            val anchorId = (current.getOrNull(currentIndex) ?: currentAnchorVideo)?.id
            val oldestCreatedAt = current
                .mapNotNull { v ->
                    val ts = repository.parseCreatedAtMillis(v.createdAt)
                    if (ts > 0L) ts to v.createdAt else null
                }
                .minByOrNull { it.first }
                ?.second

            if (hasMoreServerVideos) {
                val result = repository.fetchMoreVideos(
                    forYou = isForYou,
                    offset = paginationOffset,
                    existingIds = excludeForFetch,
                    reloadCycle = activeReloadCycle,
                    anchorVideoId = anchorId,
                    recentRelatedCount = consecutiveRelatedCount,
                    excludeIds = excludeForFetch,
                    oldestCreatedAt = oldestCreatedAt,
                    lastCreatorId = current.lastOrNull()?.userId
                )
                result.fold(
                    onSuccess = { batch ->
                        val freshUnseenBatch = batch.videos.filterNot { it.id in sessionShownIds }
                        if (freshUnseenBatch.isNotEmpty()) {
                            _uiState.update { latest ->
                                val latestList = (latest.videosState as? UiState.Success)?.data ?: current
                                val existingInCurrent = latestList.mapTo(HashSet()) { it.id }
                                val freshAdditions = freshUnseenBatch.filterNot {
                                    it.id in existingInCurrent || it.id in sessionShownIds
                                }
                                val orderedAdditions = repository.avoidConsecutiveCreatorsPreservingOrder(
                                    videos = freshAdditions,
                                    initialLastCreatorId = latestList.lastOrNull()?.userId
                                )
                                orderedAdditions.forEach { sessionShownIds.add(it.id) }
                                val merged = latestList + orderedAdditions
                                paginationOffset = maxOf(paginationOffset, merged.size)
                                latest.copy(
                                    videosState = UiState.Success(merged),
                                    isLoadingMore = false
                                )
                            }
                        } else if (currentIndex < current.lastIndex) {
                            // Unwatched videos are still queued ahead in this session; keep scrolling cleanly
                            _uiState.update { it.copy(isLoadingMore = false) }
                        } else {
                            hasMoreServerVideos = false
                            appendOlderReplayBatch(
                                isForYou = isForYou,
                                currentSnapshot = current,
                                anchorId = anchorId
                            )
                        }
                    },
                    onFailure = {
                        _uiState.update { it.copy(isLoadingMore = false) }
                    }
                )
            } else if (currentIndex >= current.lastIndex) {
                appendOlderReplayBatch(
                    isForYou = isForYou,
                    currentSnapshot = current,
                    anchorId = anchorId
                )
            } else {
                _uiState.update { it.copy(isLoadingMore = false) }
            }
        }
    }

    private suspend fun appendOlderReplayBatch(
        isForYou: Boolean,
        currentSnapshot: List<VideoItem>,
        anchorId: String? = null
    ) {
        if (currentSnapshot.size <= 1) {
            hasMoreVideos = false
            _uiState.update { it.copy(isLoadingMore = false) }
            return
        }
        val feedType = if (isForYou) "for_you" else "following"
        currentSnapshot.lastOrNull()?.let { lastVideo ->
            watchedInRotationIds.add(lastVideo.id)
            repository.recordVideoView(lastVideo, feedType = feedType)
        }
        val excludeIds = LinkedHashSet<String>(sessionShownIds.size + currentSnapshot.size).apply {
            addAll(sessionShownIds)
            currentSnapshot.forEach { add(it.id) }
        }
        val replayResult = repository.fetchOlderReplayBatch(
            forYou = isForYou,
            excludeTailIds = excludeIds,
            reloadCycle = ++replayBatchCycle,
            anchorVideoId = anchorId ?: currentAnchorVideo?.id,
            recentRelatedCount = consecutiveRelatedCount,
            lastCreatorId = currentSnapshot.lastOrNull()?.userId
        )
        replayResult.fold(
            onSuccess = { replayVideos ->
                val unseenInSession = replayVideos.filterNot { it.id in sessionShownIds }
                if (unseenInSession.isEmpty()) {
                    // Strict single-session duplicate prevention: never show the exact same video twice in one session
                    hasMoreVideos = false
                    _uiState.update { it.copy(isLoadingMore = false) }
                } else {
                    hasMoreServerVideos = true
                    _uiState.update { latest ->
                        val latestList = (latest.videosState as? UiState.Success)?.data ?: currentSnapshot
                        val existingIds = latestList.mapTo(HashSet()) { it.id }
                        val safeAdditions = unseenInSession.filterNot {
                            it.id in existingIds || it.id in sessionShownIds
                        }
                        val orderedReplay = repository.avoidConsecutiveCreatorsPreservingOrder(
                            videos = safeAdditions,
                            initialLastCreatorId = latestList.lastOrNull()?.userId
                        )
                        orderedReplay.forEach { sessionShownIds.add(it.id) }
                        val nextList = latestList + orderedReplay
                        latest.copy(
                            videosState = UiState.Success(nextList),
                            isLoadingMore = false
                        )
                    }
                }
            },
            onFailure = {
                _uiState.update { it.copy(isLoadingMore = false) }
            }
        )
    }

    fun onActivePageChanged(index: Int) {
        activePageIndex = index
    }

    fun onVideoViewed(video: VideoItem) {
        watchedInRotationIds.add(video.id)
        sessionShownIds.add(video.id)
        val prevAnchor = currentAnchorVideo
        if (prevAnchor != null && prevAnchor.id != video.id) {
            consecutiveRelatedCount = if (repository.computeRelatedScore(video, prevAnchor) > 0.0) {
                (consecutiveRelatedCount + 1).coerceAtMost(20)
            } else {
                0
            }
        }
        currentAnchorVideo = video
        val feedType = currentFeedType()
        val pageSnapshot = activePageIndex
        viewModelScope.launch {
            repository.recordVideoView(video, feedType = feedType)
            ensureRelatedTailPrepared(anchorVideo = video, afterIndex = pageSnapshot)
            val currentList = (_uiState.value.videosState as? UiState.Success)?.data.orEmpty()
            if (currentList.isNotEmpty() && pageSnapshot >= currentList.size - 4) {
                loadMoreIfNeeded(pageSnapshot)
            }
        }
    }

    fun onActiveWatchProgress(
        video: VideoItem,
        pageIndex: Int,
        activeWatchedMs: Long,
        loopCount: Int,
        completed: Boolean
    ) {
        val ratio = if (video.durationMs > 0L) {
            activeWatchedMs.toDouble() / video.durationMs.coerceAtLeast(3_000L).toDouble()
        } else {
            0.0
        }
        val (tier, weight) = when {
            loopCount >= 2 || ratio >= 1.5 -> 4 to 8
            activeWatchedMs >= 20_000L || completed -> 3 to 6
            activeWatchedMs >= 8_000L || ratio >= 0.5 -> 2 to 4
            activeWatchedMs >= 3_500L -> 1 to 2
            else -> return
        }
        if (!recordedMilestones.add("${video.id}_${pageIndex}_$tier")) return
        val feedType = currentFeedType()
        val isCompleted = completed || ratio >= 0.85 || loopCount >= 1
        viewModelScope.launch {
            repository.recordWatchSignal(
                video = video,
                weight = weight,
                feedType = feedType,
                watchedMs = activeWatchedMs,
                completed = isCompleted,
                loopCount = loopCount
            )
            if (tier == 1) {
                ensureRelatedTailPrepared(anchorVideo = video, afterIndex = pageIndex)
            }
            if (tier >= 3) {
                reRankUpcomingVideos(afterIndex = pageIndex, anchorVideo = video)
            }
        }
    }

    fun onWatchMilestone(video: VideoItem, pageIndex: Int, watchedMs: Long) {
        val isCompleted = watchedMs >= 20_000L ||
            (video.durationMs > 0L && watchedMs >= (video.durationMs * 0.85).toLong())
        val loops = if (video.durationMs > 0L && watchedMs >= (video.durationMs * 1.5).toLong()) 2 else 0
        onActiveWatchProgress(video, pageIndex, watchedMs, loops, isCompleted)
    }

    fun onVideoLeft(
        video: VideoItem,
        pageIndex: Int,
        watchedMs: Long,
        loopCount: Int = 0,
        completed: Boolean = false,
        feedVersion: Int = _uiState.value.feedVersion
    ) {
        if (feedVersion == suppressedLeaveFeedVersion && watchedMs < 3_500L) return
        watchedInRotationIds.add(video.id)
        val feedType = currentFeedType()
        val isQuickSkip = watchedMs in 1L..2_499L && !video.isLiked && !video.isSaved && !completed && loopCount == 0
        viewModelScope.launch {
            when {
                isQuickSkip -> {
                    repository.recordWatchSignal(
                        video = video,
                        weight = -6,
                        feedType = feedType,
                        watchedMs = watchedMs,
                        completed = false,
                        loopCount = 0
                    )
                    reRankUpcomingVideos(afterIndex = pageIndex)
                }
                watchedMs in 2_500L..3_499L && !completed -> {
                    if (recordedMilestones.add("${video.id}_${pageIndex}_0")) {
                        repository.recordWatchSignal(
                            video = video,
                            weight = 1,
                            feedType = feedType,
                            watchedMs = watchedMs,
                            completed = false,
                            loopCount = 0
                        )
                    }
                }
                watchedMs >= 3_500L || completed || loopCount >= 1 -> {
                    onActiveWatchProgress(video, pageIndex, watchedMs, loopCount, completed)
                }
            }
        }
    }

    fun onVideoShared(video: VideoItem) {
        val feedType = currentFeedType()
        viewModelScope.launch {
            repository.recordWatchSignal(video, weight = 8, feedType = feedType)
            repository.recordVideoShare(
                videoId = video.id,
                currentSharesCount = video.sharesCount,
                creatorId = video.userId
            )
            updateVideoInList(video.id) { it.copy(sharesCount = it.sharesCount + 1) }
            reRankUpcomingVideos(afterIndex = activePageIndex, anchorVideo = video)
        }
    }

    fun toggleLike(video: VideoItem, forceLike: Boolean = false) {
        if (!inFlightLikeIds.add(video.id)) return
        val currentVideo = (_uiState.value.videosState as? UiState.Success)?.data
            ?.firstOrNull { it.id == video.id }
            ?: (_uiState.value.targetVideoState as? UiState.Success)?.data?.takeIf { it.id == video.id }
            ?: video
        if (forceLike && currentVideo.isLiked) {
            inFlightLikeIds.remove(video.id)
            return
        }
        val preLiked = currentVideo.isLiked
        val preCount = currentVideo.likesCount
        val optimisticLiked = !preLiked
        val delta = if (optimisticLiked) 1 else -1

        viewModelScope.launch {
            try {
                repository.recordWatchSignal(
                    video = currentVideo,
                    weight = if (optimisticLiked) 6 else -4,
                    feedType = currentFeedType()
                )
                updateVideoInList(currentVideo.id) {
                    it.copy(isLiked = optimisticLiked, likesCount = (preCount + delta).coerceAtLeast(0))
                }
                if (optimisticLiked) {
                    reRankUpcomingVideos(afterIndex = activePageIndex, anchorVideo = currentVideo)
                }
                val res = repository.toggleLike(currentVideo.id)
                if (res.isFailure) {
                    updateVideoInList(currentVideo.id) {
                        it.copy(isLiked = preLiked, likesCount = preCount)
                    }
                    val msg = res.exceptionOrNull()?.message ?: "Sign in required"
                    _uiState.update {
                        it.copy(
                            feedbackMessage = msg,
                            requireAuthPrompt = msg.contains("Sign in", ignoreCase = true)
                        )
                    }
                } else {
                    val serverLiked = res.getOrDefault(optimisticLiked)
                    if (serverLiked != optimisticLiked) {
                        val correctedDelta = if (serverLiked && !preLiked) 1 else if (!serverLiked && preLiked) -1 else 0
                        updateVideoInList(currentVideo.id) {
                            it.copy(isLiked = serverLiked, likesCount = (preCount + correctedDelta).coerceAtLeast(0))
                        }
                    }
                    refreshOpenLikersIfNeeded(currentVideo.id)
                }
            } finally {
                inFlightLikeIds.remove(video.id)
            }
        }
    }

    fun toggleSave(video: VideoItem) {
        viewModelScope.launch {
            val optimisticSaved = !video.isSaved
            val delta = if (optimisticSaved) 1 else -1
            repository.recordWatchSignal(
                video = video,
                weight = if (optimisticSaved) 6 else -4,
                feedType = currentFeedType()
            )
            updateVideoInList(video.id) {
                it.copy(isSaved = optimisticSaved, savesCount = (it.savesCount + delta).coerceAtLeast(0))
            }
            if (optimisticSaved) {
                reRankUpcomingVideos(afterIndex = activePageIndex, anchorVideo = video)
            }
            val res = repository.toggleSave(video.id, video.isSaved)
            if (res.isFailure) {
                updateVideoInList(video.id) { it.copy(isSaved = video.isSaved, savesCount = video.savesCount) }
                val msg = res.exceptionOrNull()?.message ?: "Sign in required"
                _uiState.update {
                    it.copy(feedbackMessage = msg, requireAuthPrompt = msg.contains("Sign in", ignoreCase = true))
                }
            }
        }
    }

    fun toggleFollowCreator(creatorId: String) {
        viewModelScope.launch {
            val res = repository.toggleFollow(creatorId)
            res.fold(
                onSuccess = { nowFollowing ->
                    _uiState.update { state ->
                        val updatedFeed = (state.videosState as? UiState.Success)?.data?.map { v ->
                            if (v.userId == creatorId) v.copy(isFollowingCreator = nowFollowing) else v
                        }
                        val updatedTarget = (state.targetVideoState as? UiState.Success)?.data?.let { tv ->
                            if (tv.userId == creatorId) tv.copy(isFollowingCreator = nowFollowing) else tv
                        }
                        state.copy(
                            videosState = updatedFeed?.let { UiState.Success(it) } ?: state.videosState,
                            targetVideoState = updatedTarget?.let { UiState.Success(it) } ?: state.targetVideoState
                        )
                    }
                    reRankUpcomingVideos(afterIndex = activePageIndex)
                },
                onFailure = { err ->
                    val msg = err.message ?: "Sign in required"
                    _uiState.update {
                        it.copy(feedbackMessage = msg, requireAuthPrompt = msg.contains("Sign in", ignoreCase = true))
                    }
                }
            )
        }
    }

    fun openComments(videoId: String, silentRefresh: Boolean = false) {
        openCommentsJob?.cancel()
        val hasLoadedForVideo = _uiState.value.commentsVideoId == videoId &&
            _uiState.value.commentsState is UiState.Success
        if (!silentRefresh || !hasLoadedForVideo) {
            _uiState.update { it.copy(commentsVideoId = videoId, commentsState = UiState.Loading) }
        }
        openCommentsJob = viewModelScope.launch {
            repository.getComments(videoId).fold(
                onSuccess = { list ->
                    val currentVideoCount = ((_uiState.value.videosState as? UiState.Success)?.data
                        ?.firstOrNull { it.id == videoId }
                        ?: (_uiState.value.targetVideoState as? UiState.Success)?.data?.takeIf { it.id == videoId })
                        ?.commentsCount ?: 0
                    val authoritativeCount = if (list.size < 500) {
                        list.size
                    } else {
                        maxOf(list.size, currentVideoCount)
                    }
                    val organizedList = organizeCommentThread(list).map { it.comment }
                    _uiState.update { state ->
                        if (state.commentsVideoId == videoId) {
                            state.copy(commentsState = UiState.Success(organizedList))
                        } else {
                            state
                        }
                    }
                    updateVideoInList(videoId) { v ->
                        if (v.commentsCount == authoritativeCount) v else v.copy(commentsCount = authoritativeCount)
                    }
                },
                onFailure = { err ->
                    if (!silentRefresh || !hasLoadedForVideo) {
                        _uiState.update { state ->
                            if (state.commentsVideoId == videoId) {
                                state.copy(commentsState = UiState.Error(err.message ?: "Failed to load comments"))
                            } else {
                                state
                            }
                        }
                    }
                }
            )
        }
    }

    fun closeComments() {
        openCommentsJob?.cancel()
        _uiState.update { it.copy(commentsVideoId = null) }
    }

    fun openVideoLikers(videoId: String) {
        _uiState.update { it.copy(likersVideoId = videoId, likersState = UiState.Loading) }
        viewModelScope.launch {
            repository.getVideoLikers(videoId).fold(
                onSuccess = { users ->
                    _uiState.update { state ->
                        if (state.likersVideoId == videoId) {
                            state.copy(likersState = UiState.Success(users))
                        } else {
                            state
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update { state ->
                        if (state.likersVideoId == videoId) {
                            state.copy(likersState = UiState.Error(err.message ?: "Failed to load likes"))
                        } else {
                            state
                        }
                    }
                }
            )
        }
    }

    fun closeVideoLikers() {
        _uiState.update { it.copy(likersVideoId = null) }
    }

    fun refreshOpenLikersIfNeeded(videoId: String) {
        if (_uiState.value.likersVideoId == videoId) {
            openVideoLikers(videoId)
        }
    }

    fun loadTargetVideo(videoId: String) {
        _uiState.update { it.copy(targetVideoState = UiState.Loading) }
        viewModelScope.launch {
            repository.getVideoById(videoId).fold(
                onSuccess = { video ->
                    _uiState.update { it.copy(targetVideoState = UiState.Success(video)) }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(targetVideoState = UiState.Error(err.message ?: "Video unavailable"))
                    }
                }
            )
        }
    }

    fun submitComment(
        videoId: String,
        text: String,
        parentId: String? = null,
        knownCurrentCount: Int? = null,
        onCommentPosted: (Int) -> Unit = {}
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val currentVideo = (_uiState.value.videosState as? UiState.Success)?.data?.firstOrNull { it.id == videoId }
            ?: (_uiState.value.targetVideoState as? UiState.Success)?.data?.takeIf { it.id == videoId }
        val loadedCount = if (_uiState.value.commentsVideoId == videoId) {
            (_uiState.value.commentsState as? UiState.Success)?.data?.size
        } else {
            null
        }
        val baselineCount = maxOf(
            knownCurrentCount ?: 0,
            currentVideo?.commentsCount ?: 0,
            loadedCount ?: 0,
            repository.commentCountOverrides.value[videoId] ?: 0
        )
        viewModelScope.launch {
            repository.postComment(videoId, trimmed, parentId, baselineCount).fold(
                onSuccess = { createdComment ->
                    currentVideo?.let {
                        repository.recordWatchSignal(it, weight = 7, feedType = currentFeedType())
                    }
                    val existingComments = if (_uiState.value.commentsVideoId == videoId) {
                        (_uiState.value.commentsState as? UiState.Success)?.data.orEmpty()
                    } else {
                        emptyList()
                    }
                    val rawMerged = if (parentId == null) {
                        (listOf(createdComment) + existingComments)
                    } else {
                        (existingComments + createdComment)
                    }.distinctBy { it.id }
                    val mergedComments = organizeCommentThread(rawMerged).map { it.comment }
                    val overrideCount = repository.commentCountOverrides.value[videoId] ?: 0
                    val resolvedCount = maxOf(overrideCount, baselineCount + 1, mergedComments.size)
                    repository.publishCommentCountOverride(videoId, resolvedCount)
                    if (_uiState.value.commentsVideoId == videoId) {
                        _uiState.update { state ->
                            if (state.commentsVideoId == videoId) {
                                state.copy(commentsState = UiState.Success(mergedComments))
                            } else {
                                state
                            }
                        }
                    }
                    updateVideoInList(videoId) { v -> v.copy(commentsCount = resolvedCount) }
                    onCommentPosted(resolvedCount)
                    reRankUpcomingVideos(afterIndex = activePageIndex, anchorVideo = currentVideo)
                    openComments(videoId, silentRefresh = true)
                },
                onFailure = { err ->
                    val msg = err.message ?: "Sign in to comment"
                    _uiState.update {
                        it.copy(feedbackMessage = msg, requireAuthPrompt = msg.contains("Sign in", ignoreCase = true))
                    }
                }
            )
        }
    }

    fun openGiftSheet(video: VideoItem) {
        _uiState.update { it.copy(giftTargetVideo = video) }
        viewModelScope.launch {
            val catalog = repository.getGifts()
            _uiState.update { it.copy(gifts = catalog) }
        }
    }

    fun closeGiftSheet() {
        _uiState.update { it.copy(giftTargetVideo = null) }
    }

    fun sendGift(video: VideoItem, gift: GiftItem, onCoinsUpdated: (Int) -> Unit) {
        viewModelScope.launch {
            repository.sendGift(video.userId, video.id, gift).fold(
                onSuccess = { remaining ->
                    onCoinsUpdated(remaining)
                    _uiState.update {
                        it.copy(
                            giftTargetVideo = null,
                            feedbackMessage = "Sent ${gift.name}!"
                        )
                    }
                },
                onFailure = { err ->
                    val msg = err.message ?: "Unable to send gift"
                    _uiState.update {
                        it.copy(feedbackMessage = msg, requireAuthPrompt = msg.contains("Sign in", ignoreCase = true))
                    }
                }
            )
        }
    }

    fun reportVideo(video: VideoItem, reason: String) {
        viewModelScope.launch {
            repository.reportVideo(video.id, video.userId, reason).fold(
                onSuccess = { _uiState.update { it.copy(feedbackMessage = "Report submitted. Thank you.") } },
                onFailure = { err -> _uiState.update { it.copy(feedbackMessage = err.message ?: "Sign in to report") } }
            )
        }
    }

    fun blockCreator(userId: String) {
        viewModelScope.launch {
            repository.blockUser(userId).fold(
                onSuccess = {
                    val current = (_uiState.value.videosState as? UiState.Success)?.data ?: emptyList()
                    _uiState.update {
                        it.copy(
                            videosState = UiState.Success(current.filterNot { v -> v.userId == userId }),
                            feedbackMessage = "Creator blocked"
                        )
                    }
                },
                onFailure = { err -> _uiState.update { it.copy(feedbackMessage = err.message ?: "Sign in to block") } }
            )
        }
    }

    fun removeVideo(videoId: String) {
        val current = (_uiState.value.videosState as? UiState.Success)?.data ?: return
        _uiState.update {
            it.copy(videosState = UiState.Success(current.filterNot { v -> v.id == videoId }))
        }
    }

    fun onCreatorProfileUpdated(updated: UserProfile) {
        _uiState.update { state ->
            val currentList = (state.videosState as? UiState.Success)?.data
            val updatedList = currentList?.map { v ->
                if (v.userId == updated.id || v.creator?.id == updated.id) v.copy(creator = updated) else v
            }
            val currentTarget = (state.targetVideoState as? UiState.Success)?.data
            val updatedTarget = if (currentTarget != null &&
                (currentTarget.userId == updated.id || currentTarget.creator?.id == updated.id)
            ) {
                currentTarget.copy(creator = updated)
            } else {
                currentTarget
            }
            state.copy(
                videosState = updatedList?.let { UiState.Success(it) } ?: state.videosState,
                targetVideoState = updatedTarget?.let { UiState.Success(it) } ?: state.targetVideoState
            )
        }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(feedbackMessage = null, requireAuthPrompt = false) }
    }

    private suspend fun ensureRelatedTailPrepared(
        anchorVideo: VideoItem,
        afterIndex: Int
    ) {
        val token = "${anchorVideo.id}_$afterIndex"
        if (!tailSyncedForPage.add(token)) return
        val current = (_uiState.value.videosState as? UiState.Success)?.data ?: return
        if (afterIndex < 0 || afterIndex >= current.size) return

        val tail = current.drop(afterIndex + 1)
        val relatedCountInTail = tail.count { repository.computeRelatedScore(it, anchorVideo) > 0.0 }
        val nextIsRelated = tail.firstOrNull()?.let { repository.computeRelatedScore(it, anchorVideo) > 0.0 } == true

        // If the upcoming buffer already leads with related videos (or has plenty when streak allows diversity), avoid needless swaps
        if (nextIsRelated && relatedCountInTail >= 3) return

        // First reorder any related videos already buffered in tail
        if (tail.size >= 2 && relatedCountInTail > 0 && !nextIsRelated) {
            reRankUpcomingVideos(afterIndex = afterIndex, anchorVideo = anchorVideo)
        }

        // If tail is thin on related videos, ask Supabase for unseen related videos matching the anchor
        if (relatedCountInTail < 3 && hasMoreServerVideos) {
            syncTailJob?.cancel()
            syncTailJob = viewModelScope.launch {
                val latestSnapshot = (_uiState.value.videosState as? UiState.Success)?.data ?: return@launch
                if (afterIndex != activePageIndex) return@launch
                val prefix = latestSnapshot.take(afterIndex + 1)
                val bufferedAndWatched = LinkedHashSet<String>().apply {
                    latestSnapshot.forEach { add(it.id) }
                    addAll(watchedInRotationIds)
                }
                val isForYou = _uiState.value.selectedTab == FeedTab.FOR_YOU
                val serverRelatedBatch = repository.fetchMoreVideos(
                    forYou = isForYou,
                    offset = 0,
                    existingIds = bufferedAndWatched,
                    reloadCycle = activeReloadCycle,
                    anchorVideoId = anchorVideo.id,
                    recentRelatedCount = consecutiveRelatedCount,
                    excludeIds = bufferedAndWatched,
                    lastCreatorId = latestSnapshot.lastOrNull()?.userId
                ).getOrNull()?.videos.orEmpty()
                    .filter { repository.computeRelatedScore(it, anchorVideo) > 0.0 }

                if (serverRelatedBatch.isEmpty()) return@launch
                _uiState.update { state ->
                    val nowList = (state.videosState as? UiState.Success)?.data ?: return@update state
                    if (activePageIndex != afterIndex || afterIndex >= nowList.size) return@update state
                    val stablePrefix = nowList.take((afterIndex + 2).coerceIn(0, nowList.size))
                    val stablePrefixIds = stablePrefix.mapTo(HashSet()) { it.id }
                    val existingTail = nowList.drop(stablePrefix.size)
                    val freshAdditions = serverRelatedBatch.filterNot {
                        it.id in stablePrefixIds || it.id in sessionShownIds
                    }
                    freshAdditions.forEach { sessionShownIds.add(it.id) }
                    val combinedTail = (freshAdditions + existingTail)
                        .distinctBy { it.id }
                        .filterNot { it.id in stablePrefixIds }
                    val prioritizedTail = repository.prioritizeRelatedVideos(
                        candidates = combinedTail,
                        anchor = anchorVideo,
                        recentRelatedCount = consecutiveRelatedCount
                    )
                    state.copy(videosState = UiState.Success(stablePrefix + prioritizedTail))
                }
            }
        }
    }

    private suspend fun reRankUpcomingVideos(
        afterIndex: Int,
        anchorVideo: VideoItem? = null
    ) {
        val current = (_uiState.value.videosState as? UiState.Success)?.data ?: return
        // Freeze active item AND immediate +1 pre-buffered slide so swiping stays flicker-free
        val pivot = (afterIndex + 2).coerceIn(0, current.size)
        if (pivot >= current.size - 1) return
        val prefix = current.take(pivot)
        val tail = current.drop(pivot).distinctBy { it.id }
        val activeDemote = listOfNotNull(current.getOrNull(afterIndex)?.id).toSet()
        val reorderedTail = repository.rankUpcomingVideos(
            videos = tail,
            forYou = _uiState.value.selectedTab == FeedTab.FOR_YOU,
            demoteIds = activeDemote,
            reloadCycle = activeReloadCycle,
            anchorVideo = anchorVideo ?: current.getOrNull(afterIndex),
            recentRelatedCount = consecutiveRelatedCount
        )
        if (reorderedTail.map { it.id } != tail.map { it.id }) {
            _uiState.update { it.copy(videosState = UiState.Success(prefix + reorderedTail)) }
        }
    }

    private fun updateVideoInList(videoId: String, transform: (VideoItem) -> VideoItem) {
        _uiState.update { state ->
            val currentList = (state.videosState as? UiState.Success)?.data
            val updatedList = currentList?.map { v -> if (v.id == videoId) transform(v) else v }
            val currentTarget = (state.targetVideoState as? UiState.Success)?.data
            val updatedTarget = if (currentTarget?.id == videoId) transform(currentTarget) else currentTarget
            state.copy(
                videosState = updatedList?.let { UiState.Success(it) } ?: state.videosState,
                targetVideoState = updatedTarget?.let { UiState.Success(it) } ?: state.targetVideoState
            )
        }
    }
}
