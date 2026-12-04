package com.example.ui.screens

import android.content.Intent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.ModeComment
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.i18n.bladeStrings
import com.example.data.model.UiState
import com.example.data.model.UserProfile
import com.example.data.model.VideoItem
import com.example.ui.components.BladeAvatar
import com.example.ui.components.CommentsBottomSheet
import com.example.ui.components.ExpandableVideoCaption
import com.example.ui.components.ExpandableVideoTitle
import com.example.ui.components.VerifiedBadge
import com.example.ui.components.VideoLikersBottomSheet
import com.example.ui.components.VideoPlayerBox
import com.example.ui.components.VideoRailActionButton
import com.example.ui.components.formatCompactCount
import com.example.ui.components.rememberTikTokVerticalPagerFlingBehavior
import com.example.ui.theme.BladeCountCrisp
import com.example.ui.theme.BladeCountLiked
import com.example.ui.theme.BladeCountSaved
import com.example.ui.theme.BladeCrimson
import com.example.ui.theme.BladeGold
import com.example.ui.theme.TextWhite
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.FeedViewModel
import kotlinx.coroutines.delay

@Composable
fun DiscoverVideoFeedScreen(
    startIndex: Int,
    currentUser: UserProfile?,
    discoverViewModel: DiscoverViewModel,
    feedViewModel: FeedViewModel,
    onBack: () -> Unit,
    onNavigateToCreator: (String) -> Unit,
    onHashtagClick: (String) -> Unit,
    onSoundClick: (VideoItem) -> Unit,
    onRequireAuth: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = bladeStrings()
    val context = LocalContext.current
    val discoverState by discoverViewModel.uiState.collectAsStateWithLifecycle()
    val feedState by feedViewModel.uiState.collectAsStateWithLifecycle()

    val videos = (discoverState.videosState as? UiState.Success)?.data.orEmpty()

    LaunchedEffect(discoverState.feedbackMessage) {
        discoverState.feedbackMessage?.let { msg ->
            onShowMessage(msg)
            if (discoverState.requireAuthPrompt) {
                onRequireAuth()
            }
            discoverViewModel.clearFeedback()
        }
    }

    LaunchedEffect(feedState.feedbackMessage) {
        feedState.feedbackMessage?.let { msg ->
            onShowMessage(msg)
            if (feedState.requireAuthPrompt) {
                onRequireAuth()
            }
            feedViewModel.clearFeedback()
        }
    }

    if (videos.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = BladeCrimson)
        }
        LaunchedEffect(discoverState.videosState) {
            if (discoverState.videosState is UiState.Success || discoverState.videosState is UiState.Error) {
                onBack()
            }
        }
        return
    }

    val safeStartIndex = startIndex.coerceIn(0, (videos.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(
        initialPage = safeStartIndex,
        pageCount = { videos.size }
    )
    val currentPageIndex = pagerState.currentPage.coerceIn(0, (videos.size - 1).coerceAtLeast(0))
    val activeVideo = videos.getOrNull(currentPageIndex)

    LaunchedEffect(Unit) {
        (context.applicationContext as? com.example.BladeApp)?.videoPlayerPool?.warmUp(1)
    }

    LaunchedEffect(currentPageIndex, videos.size) {
        (context.applicationContext as? com.example.BladeApp)?.prefetchVideoFeedWindow(
            urls = videos.map { it.videoUrl },
            currentIndex = currentPageIndex
        )
    }

    LaunchedEffect(activeVideo?.id, currentPageIndex) {
        val current = activeVideo ?: return@LaunchedEffect
        delay(3_500L)
        discoverViewModel.onWatchSignal(current, weight = 2)
        delay(5_000L)
        discoverViewModel.onWatchSignal(current, weight = 3)
        delay(7_000L)
        discoverViewModel.onWatchSignal(current, weight = 4)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .background(Color.Black)
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black)
        ) {
            VerticalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                flingBehavior = rememberTikTokVerticalPagerFlingBehavior(pagerState),
                key = { page -> "${videos[page].id}_$page" },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("discover_video_vertical_pager")
            ) { page ->
            val video = videos[page]
            val isActive = pagerState.currentPage == page
            DiscoverVideoPagerPage(
                video = video,
                isActive = isActive,
                keepPreparedWhenInactive = false,
                currentUserId = currentUser?.id,
                onStartedPlayback = { discoverViewModel.onVideoViewed(video) },
                onDoubleTapLike = { discoverViewModel.toggleVideoLike(video, forceLike = true) },
                onLikeClick = { discoverViewModel.toggleVideoLike(video) },
                onLikeCountClick = { feedViewModel.openVideoLikers(video.id) },
                onCommentClick = { feedViewModel.openComments(video.id) },
                onSaveClick = { discoverViewModel.toggleVideoSave(video) },
                onShareClick = {
                    discoverViewModel.shareVideo(video)
                    val shareLabel = video.title.ifBlank { video.caption }
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(
                            Intent.EXTRA_TEXT,
                            "${strings.watchOnBlade} (${video.creator?.timelineDisplayName ?: "Creator"}): $shareLabel\n${video.videoUrl}"
                        )
                    }
                    context.startActivity(Intent.createChooser(shareIntent, strings.share))
                },
                onFollowClick = { discoverViewModel.toggleFollowCreator(video.userId) },
                onCreatorClick = { onNavigateToCreator(video.userId) },
                onHashtagClick = onHashtagClick,
                onSoundClick = { onSoundClick(video) }
            )
        }

        // Top Floating Header: Back button + Search Context / Counter
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .testTag("discover_player_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = strings.back,
                    tint = TextWhite
                )
            }

            val contextLabel = discoverState.query.trim().takeIf { it.isNotBlank() }
                ?: discoverState.selectedCategory.takeIf { it != "All" }
                ?: strings.navDiscover
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.45f)
            ) {
                Text(
                    text = "$contextLabel • ${currentPageIndex + 1} / ${videos.size}",
                    color = TextWhite,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }

            Spacer(Modifier.size(48.dp))
        }
        }
    }

    feedState.commentsVideoId?.let { videoId ->
        CommentsBottomSheet(
            commentsState = feedState.commentsState,
            onDismiss = { feedViewModel.closeComments() },
            onPostComment = { text, parentId ->
                val targetVideo = videos.firstOrNull { it.id == videoId }
                feedViewModel.submitComment(
                    videoId = videoId,
                    text = text,
                    parentId = parentId,
                    knownCurrentCount = targetVideo?.commentsCount,
                    onCommentPosted = { newCount ->
                        discoverViewModel.syncVideoCommentCount(videoId, newCount)
                    }
                )
            },
            onCreatorClick = { uid ->
                feedViewModel.closeComments()
                onNavigateToCreator(uid)
            }
        )
    }

    feedState.likersVideoId?.let {
        VideoLikersBottomSheet(
            likersState = feedState.likersState,
            onDismiss = { feedViewModel.closeVideoLikers() },
            onCreatorClick = { uid ->
                feedViewModel.closeVideoLikers()
                onNavigateToCreator(uid)
            }
        )
    }
}

@Composable
private fun DiscoverVideoPagerPage(
    video: VideoItem,
    isActive: Boolean,
    keepPreparedWhenInactive: Boolean = true,
    currentUserId: String?,
    onStartedPlayback: () -> Unit,
    onDoubleTapLike: () -> Unit,
    onLikeClick: () -> Unit,
    onLikeCountClick: () -> Unit,
    onCommentClick: () -> Unit,
    onSaveClick: () -> Unit,
    onShareClick: () -> Unit,
    onFollowClick: () -> Unit,
    onCreatorClick: () -> Unit,
    onHashtagClick: (String) -> Unit,
    onSoundClick: () -> Unit
) {
    val strings = bladeStrings()
    val creatorName = video.creator?.timelineDisplayName ?: "Creator"
    val textShadow = remember {
        Shadow(
            color = Color.Black.copy(alpha = 0.7f),
            offset = Offset(0f, 1.5f),
            blurRadius = 4f
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        VideoPlayerBox(
            videoUri = video.videoUrl,
            isActive = isActive,
            thumbnailUrl = video.thumbnailUrl,
            filterName = video.filterName,
            trimStartMs = video.trimStartMs,
            trimEndMs = video.trimEndMs,
            durationMs = video.durationMs,
            keepPreparedWhenInactive = keepPreparedWhenInactive,
            onDoubleTapLike = onDoubleTapLike,
            onStartedPlayback = onStartedPlayback
        )

        // Right Vertical Action Rail
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 10.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onCreatorClick)
                    .testTag("discover_player_avatar_${video.id}"),
                contentAlignment = Alignment.Center
            ) {
                BladeAvatar(
                    avatarUrl = video.creator?.avatarUrl ?: "",
                    username = creatorName,
                    size = 44.dp
                )
            }

            val likeScale by animateFloatAsState(
                targetValue = if (video.isLiked) 1.15f else 1f,
                animationSpec = spring(stiffness = Spring.StiffnessMedium),
                label = "discoverLikeScale"
            )

            VideoRailActionButton(
                icon = if (video.isLiked) Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUp,
                tint = if (video.isLiked) BladeCrimson else TextWhite,
                label = formatCompactCount(video.likesCount),
                labelColor = if (video.isLiked) BladeCountLiked else BladeCountCrisp,
                onClick = onLikeClick,
                onLabelClick = onLikeCountClick,
                labelTestTag = "discover_player_like_count_${video.id}",
                iconModifier = Modifier.scale(likeScale),
                modifier = Modifier.testTag("discover_player_like_${video.id}")
            )

            VideoRailActionButton(
                icon = Icons.Rounded.ModeComment,
                tint = TextWhite,
                label = formatCompactCount(video.commentsCount),
                labelColor = BladeCountCrisp,
                onClick = onCommentClick,
                modifier = Modifier.testTag("discover_player_comment_${video.id}")
            )

            VideoRailActionButton(
                icon = if (video.isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                tint = if (video.isSaved) BladeGold else TextWhite,
                label = formatCompactCount(video.savesCount),
                labelColor = if (video.isSaved) BladeCountSaved else BladeCountCrisp,
                onClick = onSaveClick,
                modifier = Modifier.testTag("discover_player_save_${video.id}")
            )

            VideoRailActionButton(
                icon = DiscoverShareIcon,
                tint = TextWhite,
                label = formatCompactCount(video.sharesCount),
                labelColor = BladeCountCrisp,
                onClick = onShareClick,
                modifier = Modifier.testTag("discover_player_share_${video.id}")
            )
        }

        // Bottom Left Metadata + Follow + Clickable Hashtags
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .fillMaxWidth(0.76f)
                .padding(start = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clickable(onClick = onCreatorClick)
                ) {
                    Text(
                        text = creatorName,
                        color = TextWhite,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            shadow = textShadow
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (video.creator?.isVerified == true) {
                        Spacer(Modifier.width(5.dp))
                        VerifiedBadge(size = 15.dp)
                    }
                }
                if (currentUserId != video.userId) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (video.isFollowingCreator) Color.White.copy(alpha = 0.18f) else BladeCrimson,
                        border = if (video.isFollowingCreator) {
                            BorderStroke(1.dp, TextWhite.copy(alpha = 0.55f))
                        } else null,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(onClick = onFollowClick)
                            .testTag("discover_player_follow_${video.id}")
                    ) {
                        Text(
                            text = if (video.isFollowingCreator) strings.following else strings.follow,
                            color = TextWhite,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            if (video.location.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.LocationOn,
                        contentDescription = null,
                        tint = TextWhite.copy(alpha = 0.85f),
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = video.location,
                        color = TextWhite.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.labelSmall.copy(shadow = textShadow),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (video.title.isNotBlank()) {
                ExpandableVideoTitle(
                    title = video.title,
                    resetKey = video.id,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        shadow = textShadow
                    ),
                    toggleTestTag = "discover_title_toggle_${video.id}"
                )
            }

            if (video.caption.isNotBlank()) {
                ExpandableVideoCaption(
                    caption = video.caption,
                    resetKey = video.id,
                    style = MaterialTheme.typography.bodyMedium,
                    textShadow = textShadow,
                    onHashtagClick = onHashtagClick,
                    toggleTestTag = "discover_caption_toggle_${video.id}"
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.35f))
                    .clickable(onClick = onSoundClick)
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.MusicNote,
                    contentDescription = null,
                    tint = TextWhite,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = video.soundTitle.ifBlank { "${strings.originalSound} - $creatorName" },
                    color = TextWhite,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private val DiscoverShareIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "DiscoverTikTokShare",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(
            fill = SolidColor(Color.White),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.0f,
            strokeLineJoin = StrokeJoin.Round,
            strokeLineCap = StrokeCap.Round
        ) {
            moveTo(13.6f, 3.4f)
            curveTo(13.6f, 2.7f, 14.4f, 2.3f, 15.0f, 2.8f)
            lineTo(22.1f, 9.6f)
            curveTo(22.5f, 10.0f, 22.5f, 10.7f, 22.1f, 11.1f)
            lineTo(15.0f, 17.9f)
            curveTo(14.4f, 18.4f, 13.6f, 18.0f, 13.6f, 17.3f)
            lineTo(13.6f, 14.1f)
            curveTo(8.5f, 14.1f, 5.2f, 15.7f, 2.8f, 19.7f)
            curveTo(2.3f, 20.4f, 1.5f, 19.9f, 1.6f, 19.1f)
            curveTo(2.5f, 11.9f, 6.4f, 7.1f, 13.6f, 6.7f)
            close()
        }
    }.build()
}
