package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Stars
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.i18n.bladeStrings
import com.example.data.model.CommentItem
import com.example.data.model.GiftItem
import com.example.data.model.UiState
import com.example.data.model.UserProfile
import com.example.data.model.VideoItem
import com.example.data.model.organizeCommentThread
import com.example.ui.theme.BladeCrimson
import com.example.ui.theme.BladeGold

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsBottomSheet(
    commentsState: UiState<List<CommentItem>>,
    onDismiss: () -> Unit,
    onPostComment: (text: String, parentId: String?) -> Unit,
    onCreatorClick: (String) -> Unit
) {
    val strings = bladeStrings()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var inputText by remember { mutableStateOf("") }
    var activeReplyCommentId by remember { mutableStateOf<String?>(null) }
    var inlineReplyText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = strings.comments,
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (commentsState is UiState.Success) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.testTag("comments_sheet_count")
                        ) {
                            Text(
                                text = formatCompactCount(commentsState.data.size),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = strings.close)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 380.dp)
            ) {
                when (commentsState) {
                    is UiState.Loading -> {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }
                    is UiState.Error -> {
                        Text(
                            text = commentsState.message,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                    is UiState.Success -> {
                        if (commentsState.data.isEmpty()) {
                            Text(
                                text = strings.noCommentsYet,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        } else {
                            val threadEntries = remember(commentsState.data) {
                                organizeCommentThread(commentsState.data)
                            }
                            LaunchedEffect(activeReplyCommentId, threadEntries) {
                                val targetId = activeReplyCommentId ?: return@LaunchedEffect
                                val idx = threadEntries.indexOfFirst { it.comment.id == targetId }
                                if (idx >= 0) {
                                    val visibleInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == idx }
                                    val viewportEnd = listState.layoutInfo.viewportEndOffset
                                    if (visibleInfo == null || visibleInfo.offset + visibleInfo.size > viewportEnd - 64) {
                                        listState.animateScrollToItem(idx)
                                    }
                                }
                            }
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                val replyStepIndent = if (maxWidth < 340.dp) 20.dp else 26.dp
                                LazyColumn(
                                    state = listState,
                                    contentPadding = PaddingValues(vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    itemsIndexed(threadEntries, key = { _, entry -> entry.comment.id }) { index, entry ->
                                        val comment = entry.comment
                                        val isReply = entry.depth > 0 || !comment.parentId.isNullOrBlank()
                                        val indentDepth = if (entry.depth > 0) entry.depth.coerceAtMost(2) else if (isReply) 1 else 0
                                        val startIndent = replyStepIndent * indentDepth
                                        val topGap = if (!isReply && index > 0) 6.dp else 0.dp
                                        val authorName = comment.author?.username?.ifBlank { "creator" } ?: "creator"
                                        val isReplying = activeReplyCommentId == comment.id
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = topGap, start = startIndent)
                                                .height(IntrinsicSize.Min)
                                                .testTag("comment_item_${comment.id}"),
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            if (isReply) {
                                                Box(
                                                    modifier = Modifier
                                                        .width(2.dp)
                                                        .fillMaxHeight()
                                                        .padding(vertical = 2.dp)
                                                        .clip(RoundedCornerShape(1.dp))
                                                        .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.28f))
                                                )
                                                Spacer(Modifier.width(8.dp))
                                            }
                                            BladeAvatar(
                                                avatarUrl = comment.author?.avatarUrl ?: "",
                                                username = authorName,
                                                size = if (isReply) 30.dp else 36.dp,
                                                modifier = Modifier.clickable { onCreatorClick(comment.userId) }
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    text = "@$authorName",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                if (comment.author?.isVerified == true) {
                                                    Spacer(Modifier.width(4.dp))
                                                    VerifiedBadge(size = 13.dp)
                                                }
                                            }
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = comment.content,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Surface(
                                                onClick = {
                                                    if (isReplying) {
                                                        activeReplyCommentId = null
                                                        inlineReplyText = ""
                                                    } else {
                                                        activeReplyCommentId = comment.id
                                                        inlineReplyText = ""
                                                    }
                                                },
                                                shape = RoundedCornerShape(50),
                                                color = if (isReplying) {
                                                    BladeCrimson.copy(alpha = 0.14f)
                                                } else {
                                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                                },
                                                border = BorderStroke(
                                                    width = 1.dp,
                                                    color = if (isReplying) {
                                                        BladeCrimson.copy(alpha = 0.45f)
                                                    } else {
                                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
                                                    }
                                                ),
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 28.dp)
                                                    .testTag("reply_button_${comment.id}")
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Filled.Reply,
                                                        contentDescription = null,
                                                        tint = if (isReplying) BladeCrimson else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                    Text(
                                                        text = strings.reply,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                        color = if (isReplying) BladeCrimson else MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                    if (isReplying) {
                                                        Icon(
                                                            imageVector = Icons.Filled.Close,
                                                            contentDescription = strings.cancel,
                                                            tint = BladeCrimson,
                                                            modifier = Modifier.size(12.dp)
                                                        )
                                                    }
                                                }
                                            }

                                            AnimatedVisibility(
                                                visible = isReplying,
                                                enter = expandVertically(
                                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
                                                ) + fadeIn(animationSpec = tween(180)),
                                                exit = shrinkVertically(
                                                    animationSpec = spring(stiffness = Spring.StiffnessMedium)
                                                ) + fadeOut(animationSpec = tween(140))
                                            ) {
                                                val focusRequester = remember(comment.id) { FocusRequester() }
                                                var isInputFocused by remember(comment.id) { mutableStateOf(false) }
                                                val canSendReply = inlineReplyText.isNotBlank()
                                                fun submitInlineReply() {
                                                    if (inlineReplyText.isNotBlank()) {
                                                        onPostComment(inlineReplyText.trim(), comment.id)
                                                        inlineReplyText = ""
                                                        activeReplyCommentId = null
                                                    }
                                                }
                                                LaunchedEffect(isReplying) {
                                                    if (isReplying) {
                                                        kotlinx.coroutines.delay(70L)
                                                        runCatching { focusRequester.requestFocus() }
                                                    }
                                                }

                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(top = 6.dp, bottom = 2.dp)
                                                        .height(IntrinsicSize.Min)
                                                        .testTag("inline_reply_section_${comment.id}"),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .width(2.dp)
                                                            .fillMaxHeight()
                                                            .padding(vertical = 4.dp)
                                                            .clip(RoundedCornerShape(1.dp))
                                                            .background(BladeCrimson.copy(alpha = 0.5f))
                                                    )
                                                    Spacer(Modifier.width(8.dp))
                                                    Surface(
                                                        shape = RoundedCornerShape(20.dp),
                                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                                        border = BorderStroke(
                                                            width = 1.dp,
                                                            color = if (isInputFocused || canSendReply) {
                                                                BladeCrimson.copy(alpha = 0.55f)
                                                            } else {
                                                                MaterialTheme.colorScheme.outline.copy(alpha = 0.32f)
                                                            }
                                                        ),
                                                        modifier = Modifier.weight(1f)
                                                    ) {
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .heightIn(min = 40.dp)
                                                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Box(
                                                                modifier = Modifier.weight(1f),
                                                                contentAlignment = Alignment.CenterStart
                                                            ) {
                                                                if (inlineReplyText.isEmpty()) {
                                                                    Text(
                                                                        text = "${strings.replyingTo} @$authorName...",
                                                                        style = MaterialTheme.typography.bodySmall,
                                                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                                                        maxLines = 1,
                                                                        overflow = TextOverflow.Ellipsis
                                                                    )
                                                                }
                                                                BasicTextField(
                                                                    value = inlineReplyText,
                                                                    onValueChange = { inlineReplyText = it },
                                                                    textStyle = MaterialTheme.typography.bodySmall.copy(
                                                                        color = MaterialTheme.colorScheme.onSurface
                                                                    ),
                                                                    cursorBrush = SolidColor(BladeCrimson),
                                                                    maxLines = 2,
                                                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                                                    keyboardActions = KeyboardActions(onSend = { submitInlineReply() }),
                                                                    modifier = Modifier
                                                                        .fillMaxWidth()
                                                                        .focusRequester(focusRequester)
                                                                        .onFocusChanged { isInputFocused = it.isFocused }
                                                                        .testTag("inline_reply_input_${comment.id}")
                                                                )
                                                            }
                                                            Spacer(Modifier.width(6.dp))
                                                            Box(
                                                                modifier = Modifier
                                                                    .size(32.dp)
                                                                    .clip(CircleShape)
                                                                    .background(
                                                                        if (canSendReply) BladeCrimson
                                                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
                                                                    )
                                                                    .clickable(enabled = canSendReply) { submitInlineReply() }
                                                                    .testTag("inline_reply_send_${comment.id}"),
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                                                    contentDescription = strings.post,
                                                                    tint = if (canSendReply) {
                                                                        MaterialTheme.colorScheme.onPrimary
                                                                    } else {
                                                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                                                    },
                                                                    modifier = Modifier.size(16.dp)
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = { Text(strings.addCommentPlaceholder) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("comment_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp)
                )
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        if (inputText.isNotBlank()) {
                            onPostComment(inputText, null)
                            inputText = ""
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(BladeCrimson)
                        .testTag("send_comment_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = strings.post,
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GiftBottomSheet(
    video: VideoItem,
    gifts: List<GiftItem>,
    coinsBalance: Int,
    onSendGift: (GiftItem) -> Unit,
    onDismiss: () -> Unit
) {
    val strings = bladeStrings()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${strings.sendGiftTo} ${video.creator?.timelineDisplayName ?: "Creator"}",
                    style = MaterialTheme.typography.titleMedium
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(BladeGold.copy(alpha = 0.16f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Stars,
                        contentDescription = null,
                        tint = BladeGold,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "$coinsBalance ${strings.coinsSuffix}",
                        style = MaterialTheme.typography.labelMedium,
                        color = BladeGold
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            val displayGifts = gifts.ifEmpty {
                listOf(
                    GiftItem("spark", "Spark", "bolt", 10),
                    GiftItem("rose", "Rose", "favorite", 25),
                    GiftItem("tiger", "Bengal Tiger", "pets", 100),
                    GiftItem("crown", "Blade Crown", "workspace_premium", 250),
                    GiftItem("rocket", "Prism Rocket", "rocket_launch", 500)
                )
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.heightIn(max = 260.dp)
            ) {
                items(displayGifts) { gift ->
                    Surface(
                        onClick = { onSendGift(gift) },
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.testTag("gift_${gift.name}")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            val icon = when (gift.iconName) {
                                "favorite" -> Icons.Filled.Favorite
                                "pets" -> Icons.Filled.Pets
                                "workspace_premium" -> Icons.Filled.WorkspacePremium
                                "rocket_launch" -> Icons.Filled.RocketLaunch
                                else -> Icons.Filled.Bolt
                            }
                            Icon(
                                imageVector = icon,
                                contentDescription = gift.name,
                                tint = BladeGold,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = gift.name,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                            Text(
                                text = "${gift.coinCost} ${strings.coinsSuffix}",
                                style = MaterialTheme.typography.labelSmall,
                                color = BladeGold
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoOptionsSheet(
    video: VideoItem,
    onReport: (String) -> Unit,
    onBlock: () -> Unit,
    onDismiss: () -> Unit
) {
    val strings = bladeStrings()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = strings.safetyAndOptions, style = MaterialTheme.typography.titleMedium)
            listOf(
                "Spam or misleading",
                "Harassment or hate speech",
                "Inappropriate content"
            ).forEach { reason ->
                Surface(
                    onClick = {
                        onReport(reason)
                        onDismiss()
                    },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Flag, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(12.dp))
                        Text("${strings.reportVideo}: $reason", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Surface(
                onClick = {
                    onBlock()
                    onDismiss()
                },
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Block, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "${strings.blockUser} ${video.creator?.timelineDisplayName ?: "Creator"}",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoLikersBottomSheet(
    likersState: UiState<List<UserProfile>>,
    onDismiss: () -> Unit,
    onCreatorClick: (String) -> Unit
) {
    val strings = bladeStrings()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Favorite,
                        contentDescription = null,
                        tint = BladeCrimson,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    val titleCount = (likersState as? UiState.Success)?.data?.size
                    Text(
                        text = if (titleCount != null) "${strings.likes} ($titleCount)" else strings.likes,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = strings.close)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp, max = 400.dp)
                    .testTag("video_likers_sheet")
            ) {
                when (likersState) {
                    is UiState.Loading -> {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }
                    is UiState.Error -> {
                        Text(
                            text = likersState.message,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                    is UiState.Success -> {
                        if (likersState.data.isEmpty()) {
                            Text(
                                text = strings.noLikesYet,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(likersState.data, key = { it.id }) { liker ->
                                    val handle = liker.username.ifBlank { "creator" }
                                    val display = liker.displayName.ifBlank { handle }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                onDismiss()
                                                onCreatorClick(liker.id)
                                            }
                                            .padding(horizontal = 8.dp, vertical = 8.dp)
                                            .testTag("liker_row_${liker.id}"),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        BladeAvatar(
                                            avatarUrl = liker.avatarUrl,
                                            username = handle,
                                            size = 44.dp
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    text = display,
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                                )
                                                if (liker.isVerified) {
                                                    Spacer(Modifier.width(4.dp))
                                                    VerifiedBadge(size = 14.dp)
                                                }
                                            }
                                            Text(
                                                text = "@$handle",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

