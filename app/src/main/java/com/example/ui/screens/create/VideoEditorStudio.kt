package com.example.ui.screens.create

import android.Manifest
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.core.camera.EffectDomain
import com.example.core.camera.EffectShaderCode
import com.example.core.camera.StudioVoiceOverRecorder
import com.example.core.camera.VideoFilterCatalog
import com.example.core.i18n.bladeStrings
import com.example.data.ai.AiCaptionCue
import com.example.ui.components.VideoPlayerBox
import com.example.ui.components.formatDurationMs
import com.example.ui.theme.BladeCrimson
import com.example.ui.theme.BladeCyan
import com.example.ui.theme.BladeGold
import com.example.ui.theme.BladeObsidian
import com.example.ui.theme.BladeSurfaceDark
import com.example.ui.theme.TextMutedDark
import com.example.ui.theme.TextWhite
import com.example.ui.viewmodel.CreateUiState
import com.example.ui.viewmodel.CreateViewModel
import com.example.ui.viewmodel.OverlayAnimation
import com.example.ui.viewmodel.OverlayItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

enum class EditorTool(val label: String, val tag: String) {
    SOUNDS("Sounds", "editor_tool_sounds"),
    TEXT("Text", "editor_tool_text"),
    STICKERS("Stickers", "editor_tool_stickers"),
    FILTERS("Filters", "editor_tool_filters"),
    ADJUST_CLIPS("Adjust Clips", "editor_tool_adjust_clips"),
    VOICEOVER("Voiceover", "editor_tool_voiceover"),
    EFFECTS("Effects", "editor_tool_effects"),
    PRIVACY("Privacy", "editor_tool_privacy")
}

private val EditorTextColors = listOf(
    0xFFFFFFFFL,
    0xFF111827L,
    0xFFE50914L,
    0xFF00E5FFL,
    0xFFFFD166L,
    0xFF34D399L,
    0xFFF472B6L,
    0xFFA78BFAL
)

private val EditorStickersCatalog = listOf(
    "🔥", "😂", "❤️", "⚡", "🎬", "✨",
    "🎵", "💯", "🚀", "🙌", "👑", "🥳",
    "😎", "🌟", "🎉", "🦋", "💫", "🫶"
)

@Composable
fun VideoEditorStudio(
    createViewModel: CreateViewModel,
    uiState: CreateUiState,
    onBackToCamera: () -> Unit,
    onDiscardDraft: () -> Unit,
    onPickMergeVideo: () -> Unit,
    onPickPipVideo: () -> Unit,
    onNextToPublish: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = bladeStrings()
    val context = LocalContext.current
    val activeSeg = uiState.segments.getOrNull(uiState.selectedSegmentIndex)
    val activeUri = activeSeg?.let { Uri.parse(it.uriString) } ?: uiState.selectedVideoUri ?: return

    var activeTool by remember { mutableStateOf<EditorTool?>(null) }
    var showSoundSheet by remember { mutableStateOf(false) }
    var showFilterLibrary by remember { mutableStateOf(false) }

    // Text / Sticker editing state
    var selectedOverlayId by remember { mutableStateOf<String?>(null) }
    var textDraft by remember { mutableStateOf("") }
    var selectedTextColor by remember { mutableLongStateOf(0xFFFFFFFFL) }
    var selectedFontIndex by remember { mutableIntStateOf(0) }
    var selectedHasBg by remember { mutableStateOf(true) }
    var selectedTextAnim by remember { mutableStateOf(OverlayAnimation.POP) }

    // Effects domain filter ("All", "Motion", "Visual", "Face AR")
    var effectFilterCategory by remember { mutableStateOf("All") }

    // Audio & Voice-over players
    val voiceRecorder = remember(context) { StudioVoiceOverRecorder(context.applicationContext) }
    var voiceRecordStartWallMs by remember { mutableLongStateOf(0L) }
    val syncedMusicPlayer = remember(context) {
        ExoPlayer.Builder(context).build().apply { repeatMode = Player.REPEAT_MODE_ONE }
    }
    val syncedVoiceOverPlayer = remember(context) {
        ExoPlayer.Builder(context).build().apply { repeatMode = Player.REPEAT_MODE_ONE }
    }
    var isPreviewingTrimmedAudio by remember { mutableStateOf(false) }
    var isPreviewingVoiceOver by remember { mutableStateOf(false) }
    var voiceOverNotice by remember { mutableStateOf<String?>(null) }

    val selectedOverlay = remember(uiState.overlays, selectedOverlayId) {
        uiState.overlays.firstOrNull { it.id == selectedOverlayId }
    }

    // Keep text editor draft synced when creator selects an existing text overlay
    LaunchedEffect(selectedOverlayId) {
        val ov = uiState.overlays.firstOrNull { it.id == selectedOverlayId }
        if (ov != null && !ov.isSticker) {
            textDraft = ov.text
            selectedTextColor = ov.colorArgb
            selectedFontIndex = ov.fontStyleIndex
            selectedHasBg = ov.hasBackground
            selectedTextAnim = ov.animation
        }
    }

    val voiceAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            syncedVoiceOverPlayer.pause()
            isPreviewingVoiceOver = false
            val started = voiceRecorder.startRecording()
            if (started.isSuccess) {
                voiceRecordStartWallMs = System.currentTimeMillis()
                voiceOverNotice = null
                createViewModel.setRecordingVoiceOver(true)
            } else {
                voiceOverNotice = "Unable to start microphone on this device."
            }
        } else {
            voiceOverNotice = "Microphone permission is required to record a voiceover."
        }
    }

    val studioAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            createViewModel.importDeviceAudio(context, uri)
        }
    }

    fun launchMusicFilePicker() {
        studioAudioPicker.launch(
            arrayOf(
                "audio/*",
                "audio/mpeg",
                "audio/mp4",
                "audio/aac",
                "audio/wav",
                "audio/x-wav",
                "audio/ogg",
                "audio/flac"
            )
        )
    }

    val studioLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(studioLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                syncedMusicPlayer.pause()
                syncedMusicPlayer.stop()
                syncedVoiceOverPlayer.pause()
                syncedVoiceOverPlayer.stop()
            }
        }
        studioLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            studioLifecycleOwner.lifecycle.removeObserver(observer)
            voiceRecorder.release()
            syncedMusicPlayer.release()
            syncedVoiceOverPlayer.release()
        }
    }

    // Sync selected & trimmed music track with preview
    LaunchedEffect(
        uiState.selectedSound?.id,
        uiState.soundTrimStartMs,
        uiState.soundTrimEndMs,
        uiState.audioMix.musicVolume,
        uiState.isRecordingVoiceOver,
        showSoundSheet
    ) {
        val sound = uiState.selectedSound
        if (!showSoundSheet && !uiState.isRecordingVoiceOver && sound != null &&
            sound.audioUrl.isNotBlank() && uiState.audioMix.musicVolume > 0.02f
        ) {
            val itemBuilder = MediaItem.Builder().setUri(Uri.parse(sound.audioUrl))
            if (uiState.soundTrimEndMs > uiState.soundTrimStartMs) {
                itemBuilder.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(uiState.soundTrimStartMs.coerceAtLeast(0L))
                        .setEndPositionMs(uiState.soundTrimEndMs)
                        .build()
                )
            }
            syncedMusicPlayer.setMediaItem(itemBuilder.build())
            syncedMusicPlayer.volume = uiState.audioMix.musicVolume.coerceIn(0f, 1f)
            syncedMusicPlayer.prepare()
            syncedMusicPlayer.playWhenReady = true
            isPreviewingTrimmedAudio = true
        } else {
            syncedMusicPlayer.pause()
            isPreviewingTrimmedAudio = false
        }
    }

    // Sync recorded voiceover track & offset in preview
    LaunchedEffect(
        uiState.audioMix.voiceOverPath,
        uiState.audioMix.voiceOverVolume,
        uiState.audioMix.voiceOverStartMs,
        uiState.isRecordingVoiceOver,
        showSoundSheet
    ) {
        val voPath = uiState.audioMix.voiceOverPath
        val voFile = voPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.length() > 0L }
        if (!showSoundSheet && !uiState.isRecordingVoiceOver && voFile != null && uiState.audioMix.voiceOverVolume > 0.02f) {
            if (uiState.audioMix.voiceOverStartMs > 0L) {
                delay(uiState.audioMix.voiceOverStartMs.coerceAtMost(3_000L))
            }
            syncedVoiceOverPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(voFile)))
            syncedVoiceOverPlayer.volume = uiState.audioMix.voiceOverVolume.coerceIn(0f, 1f)
            syncedVoiceOverPlayer.prepare()
            syncedVoiceOverPlayer.playWhenReady = true
            isPreviewingVoiceOver = true
        } else {
            syncedVoiceOverPlayer.pause()
            isPreviewingVoiceOver = false
        }
    }

    // Settle trim range before re-preparing ExoPlayer while user drags handles
    val rawTrimStartMs = activeSeg?.trimStartMs ?: uiState.trimStartMs
    val rawTrimEndMs = activeSeg?.trimEndMs ?: uiState.trimEndMs
    var settledTrimStartMs by remember(activeUri, activeSeg?.id) { mutableLongStateOf(rawTrimStartMs) }
    var settledTrimEndMs by remember(activeUri, activeSeg?.id) { mutableLongStateOf(rawTrimEndMs) }
    LaunchedEffect(activeUri, activeSeg?.id, rawTrimStartMs, rawTrimEndMs) {
        if (settledTrimStartMs == rawTrimStartMs && settledTrimEndMs == rawTrimEndMs) return@LaunchedEffect
        delay(160L)
        settledTrimStartMs = rawTrimStartMs
        settledTrimEndMs = rawTrimEndMs
    }

    LaunchedEffect(uiState.draftSavedNotice) {
        if (uiState.draftSavedNotice != null) {
            delay(2500L)
            createViewModel.clearDraftNotice()
        }
    }

    val coverFrames by produceState<List<Pair<Long, Bitmap>>>(
        initialValue = emptyList(),
        key1 = activeUri,
        key2 = activeSeg?.sourceDurationMs ?: uiState.videoDurationMs
    ) {
        value = withContext(Dispatchers.IO) {
            extractStudioFrames(
                context.contentResolver,
                activeUri,
                activeSeg?.sourceDurationMs ?: uiState.videoDurationMs
            )
        }
    }

    val previewRatio = when (uiState.aspectRatioMode) {
        "1:1" -> 1f
        "4:5" -> 4f / 5f
        "16:9" -> 16f / 9f
        "9:16" -> 9f / 16f
        else -> null
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(BladeObsidian)
            .statusBarsPadding()
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 1. Top Overlay Header + Main Vertical Preview Area + Right Vertical Editing Rail
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            // Centered video preview keeping ORIGINAL aspect ratio without unwanted crop or stretch
            val frameModifier = if (previewRatio != null) {
                Modifier.aspectRatio(previewRatio)
            } else {
                Modifier.fillMaxSize()
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = frameModifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black)
                ) {
                    VideoPlayerBox(
                        videoUri = activeUri.toString(),
                        isActive = true,
                        filterName = uiState.effectivePostCaptureFilterName,
                        trimStartMs = settledTrimStartMs,
                        trimEndMs = settledTrimEndMs,
                        durationMs = activeSeg?.sourceDurationMs ?: uiState.videoDurationMs,
                        showSeekBar = false,
                        playbackSpeed = activeSeg?.speed ?: uiState.speedMultiplier,
                        playbackVolume = uiState.audioMix.originalVolume,
                        filterIntensity = uiState.filterIntensity,
                        extraBrightness = uiState.colorCorrection.brightness,
                        extraWarmth = uiState.colorCorrection.warmth,
                        effectCode = uiState.effectivePostCaptureEffect?.shaderCode
                            ?: EffectShaderCode.NONE,
                        effectIntensity = uiState.effectIntensity,
                        extraContrast = uiState.colorCorrection.contrast,
                        extraSaturation = uiState.colorCorrection.saturation,
                        isPhoto = false,
                        preserveOriginalAspect = (uiState.aspectRatioMode == "Original" || uiState.aspectRatioMode == "9:16"),
                        alignTop = false,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                rotationZ = uiState.rotationDegrees.toFloat()
                                scaleX = uiState.zoomScale
                                scaleY = uiState.zoomScale
                            }
                    )

                    InteractiveOverlayCanvas(
                        overlays = uiState.overlays,
                        captions = uiState.captions,
                        playheadMs = uiState.playheadMs,
                        selectedOverlayId = selectedOverlayId,
                        forceShowAll = activeTool == EditorTool.TEXT || activeTool == EditorTool.STICKERS,
                        onSelectOverlay = { ov ->
                            selectedOverlayId = ov.id
                            activeTool = if (ov.isSticker) EditorTool.STICKERS else EditorTool.TEXT
                        },
                        onDragOverlay = { id, newX, newY ->
                            createViewModel.updateOverlayTransform(id, newX, newY)
                        },
                        onDeleteOverlay = { id ->
                            if (selectedOverlayId == id) selectedOverlayId = null
                            createViewModel.removeOverlay(id)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Top Floating Action Bar (Back, Sound selector pill, Undo/Redo, Save Draft, Discard)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)
                        )
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = onBackToCamera,
                    modifier = Modifier.size(48.dp).testTag("edit_back_to_camera")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to camera",
                        tint = TextWhite
                    )
                }

                Surface(
                    onClick = { showSoundSheet = true },
                    shape = RoundedCornerShape(50),
                    color = Color.Black.copy(alpha = 0.56f),
                    border = BorderStroke(
                        1.dp,
                        if (uiState.selectedSound != null) BladeCyan else Color.White.copy(alpha = 0.25f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp)
                        .defaultMinSize(minHeight = 40.dp)
                        .testTag("edit_sound_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MusicNote,
                            contentDescription = null,
                            tint = if (uiState.selectedSound != null) BladeCyan else TextWhite,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = uiState.selectedSound?.title ?: "Add Sound",
                            color = TextWhite,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { createViewModel.undo() },
                        enabled = uiState.canUndo,
                        modifier = Modifier.size(42.dp).testTag("undo_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Undo,
                            contentDescription = "Undo",
                            tint = if (uiState.canUndo) TextWhite else TextMutedDark
                        )
                    }
                    IconButton(
                        onClick = { createViewModel.redo() },
                        enabled = uiState.canRedo,
                        modifier = Modifier.size(42.dp).testTag("redo_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Redo,
                            contentDescription = "Redo",
                            tint = if (uiState.canRedo) TextWhite else TextMutedDark
                        )
                    }
                    IconButton(
                        onClick = { createViewModel.saveProjectDraft() },
                        modifier = Modifier.size(42.dp).testTag("save_draft_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Bookmark,
                            contentDescription = "Save draft",
                            tint = BladeCyan
                        )
                    }
                    IconButton(
                        onClick = onDiscardDraft,
                        modifier = Modifier.size(42.dp).testTag("discard_draft_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "Discard draft",
                            tint = TextWhite.copy(alpha = 0.85f)
                        )
                    }
                }
            }

            // Draft Notice Pill
            uiState.draftSavedNotice?.let { note ->
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.Black.copy(alpha = 0.8f),
                    border = BorderStroke(1.dp, BladeCyan.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 58.dp)
                ) {
                    Text(
                        text = note,
                        color = BladeCyan,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }

            // Active Privacy + Filter/Effect status indicators (top-left under header)
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 14.dp, top = 60.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!uiState.selectedFilter.equals("Original", ignoreCase = true)) {
                    EditorStatusBadge(uiState.selectedFilter, BladeCyan)
                }
                uiState.selectedEffect?.let { eff ->
                    EditorStatusBadge(eff.name, BladeGold)
                }
                if (uiState.speedMultiplier != 1f) {
                    EditorStatusBadge("${uiState.speedMultiplier}x", TextWhite)
                }
            }

            // Right-Side Vertical Tool Rail (Exact 8 Functional Editing Tools)
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 6.dp, top = 54.dp, bottom = 10.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                EditorTool.entries.forEach { tool ->
                    val isSelected = activeTool == tool
                    val hasActiveBadge = when (tool) {
                        EditorTool.SOUNDS -> uiState.selectedSound != null || uiState.audioMix.originalVolume <= 0.02f
                        EditorTool.TEXT -> uiState.overlays.any { !it.isSticker }
                        EditorTool.STICKERS -> uiState.overlays.any { it.isSticker }
                        EditorTool.FILTERS -> !uiState.selectedFilter.equals("Original", ignoreCase = true)
                        EditorTool.ADJUST_CLIPS -> activeSeg != null && (activeSeg.trimStartMs > 0L || activeSeg.trimEndMs < activeSeg.sourceDurationMs || uiState.segments.size > 1 || uiState.speedMultiplier != 1f)
                        EditorTool.VOICEOVER -> !uiState.audioMix.voiceOverPath.isNullOrBlank() || uiState.isRecordingVoiceOver
                        EditorTool.EFFECTS -> uiState.selectedEffect != null
                        EditorTool.PRIVACY -> uiState.privacy != "Public"
                    }
                    RightRailToolButton(
                        tool = tool,
                        icon = iconForTool(tool, uiState.privacy),
                        isSelected = isSelected,
                        hasActiveState = hasActiveBadge,
                        onClick = {
                            activeTool = if (activeTool == tool) null else tool
                        }
                    )
                }
            }
        }

        // 2. Active Tool Functional Drawer
        AnimatedVisibility(
            visible = activeTool != null,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            val currentTool = activeTool ?: return@AnimatedVisibility
            Surface(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = BladeSurfaceDark,
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 275.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Drawer Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (currentTool == EditorTool.PRIVACY) "Privacy Settings" else currentTool.label,
                            color = TextWhite,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        IconButton(
                            onClick = { activeTool = null },
                            modifier = Modifier.size(36.dp).testTag("close_editor_tool_panel")
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Close ${currentTool.label}", tint = TextWhite)
                        }
                    }

                    when (currentTool) {
                        EditorTool.SOUNDS -> {
                            SoundsToolDrawer(
                                uiState = uiState,
                                phoneStorageLabel = strings.phoneStorage,
                                isPreviewingTrimmedAudio = isPreviewingTrimmedAudio,
                                onLaunchAudioPicker = { launchMusicFilePicker() },
                                onOpenCatalog = { showSoundSheet = true },
                                onTogglePlay = {
                                    if (isPreviewingTrimmedAudio) {
                                        syncedMusicPlayer.pause()
                                        isPreviewingTrimmedAudio = false
                                    } else {
                                        syncedMusicPlayer.seekTo(0L)
                                        syncedMusicPlayer.playWhenReady = true
                                        isPreviewingTrimmedAudio = true
                                    }
                                },
                                onTrimChange = { s, e -> createViewModel.updateSoundTrimRange(s, e) },
                                onRemoveSound = {
                                    syncedMusicPlayer.pause()
                                    isPreviewingTrimmedAudio = false
                                    createViewModel.removeSelectedSound()
                                },
                                onToggleMuteOriginal = { mute ->
                                    createViewModel.updateAudioMix {
                                        it.copy(originalVolume = if (mute) 0f else 1f)
                                    }
                                },
                                onOriginalVolumeChange = { vol ->
                                    createViewModel.updateAudioMix { it.copy(originalVolume = vol) }
                                },
                                onMusicVolumeChange = { vol ->
                                    createViewModel.updateAudioMix { it.copy(musicVolume = vol) }
                                }
                            )
                        }

                        EditorTool.TEXT -> {
                            TextToolDrawer(
                                uiState = uiState,
                                selectedOverlay = selectedOverlay?.takeIf { !it.isSticker },
                                textDraft = textDraft,
                                onTextDraftChange = { next ->
                                    textDraft = next
                                    selectedOverlay?.takeIf { !it.isSticker }?.let { ov ->
                                        if (next.isNotBlank()) {
                                            createViewModel.updateOverlayStyle(id = ov.id, text = next)
                                        }
                                    }
                                },
                                selectedColor = selectedTextColor,
                                onSelectColor = { color ->
                                    selectedTextColor = color
                                    selectedOverlay?.takeIf { !it.isSticker }?.let { ov ->
                                        createViewModel.updateOverlayStyle(id = ov.id, colorArgb = color)
                                    }
                                },
                                selectedFontIndex = selectedFontIndex,
                                onSelectFont = { idx ->
                                    selectedFontIndex = idx
                                    selectedOverlay?.takeIf { !it.isSticker }?.let { ov ->
                                        createViewModel.updateOverlayStyle(id = ov.id, fontStyleIndex = idx)
                                    }
                                },
                                hasBackground = selectedHasBg,
                                onToggleBackground = { hasBg ->
                                    selectedHasBg = hasBg
                                    selectedOverlay?.takeIf { !it.isSticker }?.let { ov ->
                                        createViewModel.updateOverlayStyle(id = ov.id, hasBackground = hasBg)
                                    }
                                },
                                onAddOrUpdate = {
                                    val editing = selectedOverlay?.takeIf { !it.isSticker }
                                    if (editing != null) {
                                        if (textDraft.isNotBlank()) {
                                            createViewModel.updateOverlayStyle(
                                                id = editing.id,
                                                text = textDraft,
                                                colorArgb = selectedTextColor,
                                                fontStyleIndex = selectedFontIndex,
                                                hasBackground = selectedHasBg
                                            )
                                        }
                                        selectedOverlayId = null
                                        textDraft = ""
                                    } else if (textDraft.isNotBlank()) {
                                        val createdId = createViewModel.addConfiguredOverlay(
                                            text = textDraft,
                                            isSticker = false,
                                            colorArgb = selectedTextColor,
                                            fontStyleIndex = selectedFontIndex,
                                            hasBackground = selectedHasBg,
                                            animation = selectedTextAnim
                                        )
                                        selectedOverlayId = createdId
                                        textDraft = ""
                                    }
                                },
                                onStartNewText = {
                                    selectedOverlayId = null
                                    textDraft = ""
                                },
                                onSelectExisting = { ov ->
                                    selectedOverlayId = ov.id
                                },
                                onScaleChange = { scale ->
                                    selectedOverlay?.let { ov ->
                                        createViewModel.updateOverlayTransform(ov.id, ov.xFraction, ov.yFraction, scale = scale)
                                    }
                                },
                                onRotationChange = { deg ->
                                    selectedOverlay?.let { ov ->
                                        createViewModel.updateOverlayTransform(ov.id, ov.xFraction, ov.yFraction, rotationDegrees = deg)
                                    }
                                },
                                onTimingChange = { sMs, eMs ->
                                    selectedOverlay?.let { ov ->
                                        createViewModel.updateOverlayTiming(ov.id, sMs, eMs)
                                    }
                                },
                                onRemoveOverlay = { id ->
                                    if (selectedOverlayId == id) selectedOverlayId = null
                                    createViewModel.removeOverlay(id)
                                },
                                onUpdateCaptionText = { id, txt -> createViewModel.updateCaptionText(id, txt) }
                            )
                        }

                        EditorTool.STICKERS -> {
                            StickersToolDrawer(
                                uiState = uiState,
                                selectedSticker = selectedOverlay?.takeIf { it.isSticker },
                                onAddSticker = { emoji ->
                                    val id = createViewModel.addConfiguredOverlay(
                                        text = emoji,
                                        isSticker = true,
                                        hasBackground = false,
                                        animation = OverlayAnimation.BOUNCE
                                    )
                                    selectedOverlayId = id
                                },
                                onScaleChange = { scale ->
                                    selectedOverlay?.let { ov ->
                                        createViewModel.updateOverlayTransform(ov.id, ov.xFraction, ov.yFraction, scale = scale)
                                    }
                                },
                                onRotationChange = { deg ->
                                    selectedOverlay?.let { ov ->
                                        createViewModel.updateOverlayTransform(ov.id, ov.xFraction, ov.yFraction, rotationDegrees = deg)
                                    }
                                },
                                onTimingChange = { sMs, eMs ->
                                    selectedOverlay?.let { ov ->
                                        createViewModel.updateOverlayTiming(ov.id, sMs, eMs)
                                    }
                                },
                                onDeleteSticker = { id ->
                                    if (selectedOverlayId == id) selectedOverlayId = null
                                    createViewModel.removeOverlay(id)
                                }
                            )
                        }

                        EditorTool.FILTERS -> {
                            FiltersToolDrawer(
                                uiState = uiState,
                                createViewModel = createViewModel,
                                onOpenAllFilters = { showFilterLibrary = true }
                            )
                        }

                        EditorTool.ADJUST_CLIPS -> {
                            AdjustClipsToolDrawer(
                                uiState = uiState,
                                coverFrames = coverFrames,
                                onPlayheadChange = { createViewModel.updatePlayheadMs(it) },
                                onSplitClip = { createViewModel.splitSegmentAtPlayhead() },
                                onMergeClip = onPickMergeVideo,
                                onSelectClip = { createViewModel.selectSegment(it) },
                                onDeleteClip = { createViewModel.deleteSegment(it) },
                                onTrimRangeChange = { s, e -> createViewModel.updateTrimRange(s, e) },
                                onSpeedChange = { createViewModel.setSpeedMultiplier(it) },
                                onResetTrim = { createViewModel.resetActiveClipTrim() },
                                onSelectCoverFrame = { createViewModel.updateCoverFrameMs(it) },
                                onDone = { activeTool = null }
                            )
                        }

                        EditorTool.VOICEOVER -> {
                            VoiceoverToolDrawer(
                                uiState = uiState,
                                voiceOverNotice = voiceOverNotice,
                                isPreviewingVoiceOver = isPreviewingVoiceOver,
                                onToggleRecord = {
                                    if (uiState.isRecordingVoiceOver) {
                                        val file = voiceRecorder.stopRecording()
                                        createViewModel.setRecordingVoiceOver(false)
                                        if (file != null) {
                                            val recordedDurMs = (System.currentTimeMillis() - voiceRecordStartWallMs).coerceAtLeast(500L)
                                            voiceOverNotice = null
                                            createViewModel.updateAudioMix {
                                                it.copy(
                                                    voiceOverPath = file.absolutePath,
                                                    voiceOverDurationMs = recordedDurMs
                                                )
                                            }
                                        } else {
                                            voiceOverNotice = "Voiceover recording was too short or empty."
                                        }
                                    } else {
                                        val hasMic = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (hasMic) {
                                            syncedVoiceOverPlayer.pause()
                                            isPreviewingVoiceOver = false
                                            if (voiceRecorder.startRecording().isSuccess) {
                                                voiceRecordStartWallMs = System.currentTimeMillis()
                                                voiceOverNotice = null
                                                createViewModel.setRecordingVoiceOver(true)
                                            } else {
                                                voiceOverNotice = "Unable to start microphone recording."
                                            }
                                        } else {
                                            voiceAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                },
                                onTogglePlayPreview = {
                                    if (isPreviewingVoiceOver) {
                                        syncedVoiceOverPlayer.pause()
                                        isPreviewingVoiceOver = false
                                    } else {
                                        syncedVoiceOverPlayer.seekTo(0L)
                                        syncedVoiceOverPlayer.playWhenReady = true
                                        isPreviewingVoiceOver = true
                                    }
                                },
                                onDeleteVoiceover = {
                                    syncedVoiceOverPlayer.pause()
                                    isPreviewingVoiceOver = false
                                    createViewModel.removeVoiceOver()
                                },
                                onVolumeChange = { vol ->
                                    createViewModel.updateAudioMix { it.copy(voiceOverVolume = vol) }
                                },
                                onStartOffsetChange = { ms ->
                                    createViewModel.updateVoiceOverStartMs(ms)
                                }
                            )
                        }

                        EditorTool.EFFECTS -> {
                            EffectsToolDrawer(
                                uiState = uiState,
                                createViewModel = createViewModel,
                                selectedDomainLabel = effectFilterCategory,
                                onSelectDomainLabel = { effectFilterCategory = it }
                            )
                        }

                        EditorTool.PRIVACY -> {
                            PrivacyToolDrawer(
                                selectedPrivacy = uiState.privacy,
                                onSelectPrivacy = { createViewModel.updatePrivacy(it) }
                            )
                        }
                    }
                }
            }
        }

        // 3. Bottom Primary Action: "Next"
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Button(
                onClick = onNextToPublish,
                colors = ButtonDefaults.buttonColors(containerColor = BladeCrimson, contentColor = TextWhite),
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .height(50.dp)
                    .testTag("edit_next_button")
            ) {
                Text(
                    text = "Next",
                    fontWeight = FontWeight.Bold,
                    color = TextWhite
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = TextWhite,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }

    if (showSoundSheet) {
        SoundPickerModalSheet(
            uiState = uiState,
            createViewModel = createViewModel,
            onDismiss = { showSoundSheet = false }
        )
    }
    if (showFilterLibrary) {
        FilterLibraryModalSheet(
            uiState = uiState,
            createViewModel = createViewModel,
            onDismiss = { showFilterLibrary = false }
        )
    }
}

@Composable
private fun RightRailToolButton(
    tool: EditorTool,
    icon: ImageVector,
    isSelected: Boolean,
    hasActiveState: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .defaultMinSize(minWidth = 54.dp, minHeight = 48.dp)
            .padding(horizontal = 4.dp, vertical = 3.dp)
            .testTag(tool.tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) BladeCrimson
                        else Color.Black.copy(alpha = 0.48f)
                    )
                    .border(
                        width = if (isSelected || hasActiveState) 1.5.dp else 1.dp,
                        color = when {
                            isSelected -> TextWhite
                            hasActiveState -> BladeCyan
                            else -> Color.White.copy(alpha = 0.20f)
                        },
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = tool.label,
                    tint = TextWhite,
                    modifier = Modifier.size(20.dp)
                )
            }
            if (hasActiveState && !isSelected) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(BladeCyan)
                )
            }
        }
        Text(
            text = tool.label,
            color = if (isSelected) BladeCyan else TextWhite,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall.copy(
                shadow = Shadow(color = Color.Black, blurRadius = 4f)
            )
        )
    }
}

@Composable
private fun InteractiveOverlayCanvas(
    overlays: List<OverlayItem>,
    captions: List<AiCaptionCue>,
    playheadMs: Long,
    selectedOverlayId: String?,
    forceShowAll: Boolean,
    onSelectOverlay: (OverlayItem) -> Unit,
    onDragOverlay: (id: String, xFraction: Float, yFraction: Float) -> Unit,
    onDeleteOverlay: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val boxWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
        val boxHeightPx = with(density) { maxHeight.toPx().coerceAtLeast(1f) }

        overlays.forEach { item ->
            val visibleNow = forceShowAll || item.id == selectedOverlayId || (playheadMs in item.startMs..item.endMs)
            if (visibleNow) {
                val isSelected = item.id == selectedOverlayId
                var localX by remember(item.id, item.xFraction) { mutableFloatStateOf(item.xFraction) }
                var localY by remember(item.id, item.yFraction) { mutableFloatStateOf(item.yFraction) }
                val offsetX = ((localX - 0.5f) * boxWidthPx).roundToInt()
                val offsetY = ((localY - 0.5f) * boxHeightPx).roundToInt()

                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset { IntOffset(offsetX, offsetY) }
                        .graphicsLayer {
                            scaleX = item.scale
                            scaleY = item.scale
                            rotationZ = item.rotationDegrees
                        }
                        .pointerInput(item.id, boxWidthPx, boxHeightPx) {
                            detectDragGestures(
                                onDragEnd = {
                                    onDragOverlay(item.id, localX, localY)
                                }
                            ) { change, dragAmount ->
                                change.consume()
                                localX = (localX + dragAmount.x / boxWidthPx).coerceIn(0.08f, 0.92f)
                                localY = (localY + dragAmount.y / boxHeightPx).coerceIn(0.08f, 0.92f)
                                onDragOverlay(item.id, localX, localY)
                            }
                        }
                        .clickable { onSelectOverlay(item) }
                ) {
                    if (item.isSticker) {
                        Box(
                            modifier = Modifier
                                .then(
                                    if (isSelected) Modifier.border(
                                        1.5.dp,
                                        BladeCyan,
                                        RoundedCornerShape(10.dp)
                                    ) else Modifier
                                )
                                .padding(6.dp)
                        ) {
                            Text(text = item.text, fontSize = 40.sp)
                        }
                    } else {
                        val fontFamily = when (item.fontStyleIndex) {
                            1 -> FontFamily.Serif
                            2 -> FontFamily.Monospace
                            else -> FontFamily.SansSerif
                        }
                        val fontStyle = if (item.fontStyleIndex == 3) FontStyle.Italic else FontStyle.Normal
                        val textColor = Color(item.colorArgb)
                        val containerColor = if (item.hasBackground) Color(item.backgroundArgb) else Color.Transparent
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = containerColor,
                            border = if (isSelected) BorderStroke(1.5.dp, BladeCyan) else null
                        ) {
                            Text(
                                text = item.text,
                                color = textColor,
                                fontFamily = fontFamily,
                                fontStyle = fontStyle,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    shadow = if (!item.hasBackground) {
                                        Shadow(
                                            color = if (item.fontStyleIndex == 3) BladeCyan else Color.Black,
                                            blurRadius = if (item.fontStyleIndex == 3) 10f else 6f
                                        )
                                    } else null
                                ),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }

                    if (isSelected) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 8.dp, y = (-8).dp)
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(BladeCrimson)
                                .clickable { onDeleteOverlay(item.id) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Remove overlay",
                                tint = TextWhite,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
            }
        }

        val activeCue = captions.firstOrNull { playheadMs in it.startMs..it.endMs } ?: captions.firstOrNull()
        activeCue?.let { cue ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color.Black.copy(alpha = 0.78f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp, start = 24.dp, end = 64.dp)
            ) {
                Text(
                    text = cue.text,
                    color = BladeGold,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }
}

@Composable
private fun SoundsToolDrawer(
    uiState: CreateUiState,
    phoneStorageLabel: String,
    isPreviewingTrimmedAudio: Boolean,
    onLaunchAudioPicker: () -> Unit,
    onOpenCatalog: () -> Unit,
    onTogglePlay: () -> Unit,
    onTrimChange: (Long, Long) -> Unit,
    onRemoveSound: () -> Unit,
    onToggleMuteOriginal: (Boolean) -> Unit,
    onOriginalVolumeChange: (Float) -> Unit,
    onMusicVolumeChange: (Float) -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = onLaunchAudioPicker,
            enabled = !uiState.isImportingAudio,
            colors = ButtonDefaults.buttonColors(containerColor = BladeCyan, contentColor = Color.Black),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("studio_select_audio_button")
        ) {
            Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (uiState.selectedSound == null) "Add Music" else "Change Music",
                fontWeight = FontWeight.Bold
            )
        }
        OutlinedButton(
            onClick = onOpenCatalog,
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("studio_catalog_audio_button")
        ) {
            Text("Sounds & Trim", color = TextWhite)
        }
    }

    if (uiState.isImportingAudio) {
        Text(
            text = uiState.audioImportLabel.ifBlank { "Importing audio..." },
            color = BladeCyan,
            style = MaterialTheme.typography.labelSmall
        )
        LinearProgressIndicator(
            progress = { uiState.audioImportProgress.coerceIn(0f, 1f) },
            color = BladeCyan,
            trackColor = Color.White.copy(alpha = 0.16f),
            modifier = Modifier.fillMaxWidth()
        )
    }
    uiState.audioImportError?.let { err ->
        Text(err, color = BladeCrimson, style = MaterialTheme.typography.labelSmall)
    }

    uiState.selectedSound?.let { selected ->
        AudioTrimControlCard(
            title = selected.title,
            subtitle = if (uiState.isDeviceAudio) phoneStorageLabel else selected.artist,
            totalDurationMs = uiState.selectedSoundDurationMs,
            trimStartMs = uiState.soundTrimStartMs,
            trimEndMs = uiState.soundTrimEndMs,
            isPlaying = isPreviewingTrimmedAudio,
            onTogglePlay = onTogglePlay,
            onTrimChange = onTrimChange,
            onReplace = onLaunchAudioPicker,
            onRemove = onRemoveSound
        )
    }

    val isOriginalMuted = uiState.audioMix.originalVolume <= 0.02f
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
                imageVector = if (isOriginalMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = null,
                tint = if (isOriginalMuted) BladeCrimson else TextWhite,
                modifier = Modifier.size(18.dp)
            )
            Text("Mute Original Sound", color = TextWhite, style = MaterialTheme.typography.labelMedium)
        }
        Switch(
            checked = isOriginalMuted,
            onCheckedChange = onToggleMuteOriginal,
            colors = SwitchDefaults.colors(checkedTrackColor = BladeCrimson),
            modifier = Modifier.testTag("mute_original_switch")
        )
    }

    Text(
        "Original Audio Volume: ${(uiState.audioMix.originalVolume * 100).toInt()}%",
        color = TextWhite,
        style = MaterialTheme.typography.labelSmall
    )
    Slider(
        value = uiState.audioMix.originalVolume,
        onValueChange = onOriginalVolumeChange,
        colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCyan),
        modifier = Modifier.testTag("original_volume_slider")
    )

    Text(
        "Added Music Volume: ${(uiState.audioMix.musicVolume * 100).toInt()}%",
        color = TextWhite,
        style = MaterialTheme.typography.labelSmall
    )
    Slider(
        value = uiState.audioMix.musicVolume,
        onValueChange = onMusicVolumeChange,
        colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCrimson),
        modifier = Modifier.testTag("music_volume_slider")
    )
}

@Composable
private fun TextToolDrawer(
    uiState: CreateUiState,
    selectedOverlay: OverlayItem?,
    textDraft: String,
    onTextDraftChange: (String) -> Unit,
    selectedColor: Long,
    onSelectColor: (Long) -> Unit,
    selectedFontIndex: Int,
    onSelectFont: (Int) -> Unit,
    hasBackground: Boolean,
    onToggleBackground: (Boolean) -> Unit,
    onAddOrUpdate: () -> Unit,
    onStartNewText: () -> Unit,
    onSelectExisting: (OverlayItem) -> Unit,
    onScaleChange: (Float) -> Unit,
    onRotationChange: (Float) -> Unit,
    onTimingChange: (Long, Long) -> Unit,
    onRemoveOverlay: (String) -> Unit,
    onUpdateCaptionText: (String, String) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = textDraft,
            onValueChange = onTextDraftChange,
            placeholder = { Text("Enter overlay text...", color = TextMutedDark) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = TextWhite,
                unfocusedTextColor = TextWhite,
                focusedBorderColor = BladeCyan,
                unfocusedBorderColor = Color.White.copy(alpha = 0.25f)
            ),
            modifier = Modifier.weight(1f).testTag("overlay_text_input")
        )
        Button(
            onClick = onAddOrUpdate,
            colors = ButtonDefaults.buttonColors(containerColor = BladeCrimson),
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("add_update_text_button")
        ) {
            Text(if (selectedOverlay != null) "Done" else "Add", fontWeight = FontWeight.Bold)
        }
        if (selectedOverlay != null) {
            OutlinedButton(
                onClick = onStartNewText,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("New", color = BladeCyan)
            }
        }
    }

    // Colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        EditorTextColors.forEach { hex ->
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(hex))
                    .border(
                        width = if (selectedColor == hex) 2.5.dp else 1.dp,
                        color = if (selectedColor == hex) BladeCyan else Color.White.copy(alpha = 0.3f),
                        shape = CircleShape
                    )
                    .clickable { onSelectColor(hex) }
            )
        }
    }

    // Font Styles + Background Toggle
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        itemsIndexed(listOf("Sans", "Serif", "Mono", "Neon")) { idx, fontLabel ->
            FilterChip(
                selected = selectedFontIndex == idx,
                onClick = { onSelectFont(idx) },
                label = { Text(fontLabel) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = BladeCyan, selectedLabelColor = Color.Black)
            )
        }
        item {
            FilterChip(
                selected = hasBackground,
                onClick = { onToggleBackground(!hasBackground) },
                label = { Text(if (hasBackground) "Pill BG: On" else "Pill BG: Off") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = BladeCrimson, selectedLabelColor = TextWhite),
                modifier = Modifier.testTag("text_bg_toggle")
            )
        }
    }

    if (selectedOverlay != null) {
        Text("Drag text directly on preview to position • Size ${(selectedOverlay.scale * 100).toInt()}%", color = BladeCyan, style = MaterialTheme.typography.labelSmall)
        Slider(
            value = selectedOverlay.scale,
            valueRange = 0.6f..2.2f,
            onValueChange = onScaleChange,
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCyan)
        )
        Text("Rotate: ${selectedOverlay.rotationDegrees.roundToInt()}°", color = TextWhite, style = MaterialTheme.typography.labelSmall)
        Slider(
            value = selectedOverlay.rotationDegrees,
            valueRange = -45f..45f,
            onValueChange = onRotationChange,
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeGold)
        )
        val totalDur = uiState.totalTimelineDurationMs.coerceAtLeast(1000L).toFloat()
        Text(
            "Visible Duration: ${formatDurationMs(selectedOverlay.startMs)} – ${formatDurationMs(selectedOverlay.endMs)}",
            color = TextWhite,
            style = MaterialTheme.typography.labelSmall
        )
        RangeSlider(
            value = selectedOverlay.startMs.toFloat().coerceIn(0f, totalDur)..selectedOverlay.endMs.toFloat().coerceIn(0f, totalDur),
            onValueChange = { r -> onTimingChange(r.start.toLong(), r.endInclusive.toLong()) },
            valueRange = 0f..totalDur,
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCrimson)
        )
    }

    val textOverlays = uiState.overlays.filter { !it.isSticker }
    if (textOverlays.isNotEmpty()) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(textOverlays, key = { it.id }) { item ->
                val isSel = selectedOverlay?.id == item.id
                Surface(
                    onClick = { onSelectExisting(item) },
                    shape = RoundedCornerShape(50),
                    color = if (isSel) BladeCyan.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, if (isSel) BladeCyan else Color.White.copy(alpha = 0.2f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(item.text, color = TextWhite, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Delete text overlay",
                            tint = TextWhite,
                            modifier = Modifier.size(14.dp).clickable { onRemoveOverlay(item.id) }
                        )
                    }
                }
            }
        }
    }

    if (uiState.captions.isNotEmpty()) {
        Text("Captions (${uiState.captions.size})", color = BladeCyan, style = MaterialTheme.typography.labelSmall)
        uiState.captions.forEach { cue ->
            OutlinedTextField(
                value = cue.text,
                onValueChange = { onUpdateCaptionText(cue.id, it) },
                label = { Text("${formatDurationMs(cue.startMs)} - ${formatDurationMs(cue.endMs)}") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun StickersToolDrawer(
    uiState: CreateUiState,
    selectedSticker: OverlayItem?,
    onAddSticker: (String) -> Unit,
    onScaleChange: (Float) -> Unit,
    onRotationChange: (Float) -> Unit,
    onTimingChange: (Long, Long) -> Unit,
    onDeleteSticker: (String) -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(6),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().heightIn(max = 128.dp)
    ) {
        itemsIndexed(EditorStickersCatalog) { idx, emoji ->
            Surface(
                onClick = { onAddSticker(emoji) },
                shape = RoundedCornerShape(12.dp),
                color = Color.White.copy(alpha = 0.12f),
                modifier = Modifier.size(48.dp).testTag("sticker_preset_$idx")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(text = emoji, fontSize = 22.sp)
                }
            }
        }
    }

    if (selectedSticker != null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Selected: ${selectedSticker.text} • Drag on preview",
                color = BladeCyan,
                style = MaterialTheme.typography.labelSmall
            )
            TextButton(onClick = { onDeleteSticker(selectedSticker.id) }) {
                Text("Delete", color = BladeCrimson)
            }
        }
        Text("Size: ${(selectedSticker.scale * 100).toInt()}%", color = TextWhite, style = MaterialTheme.typography.labelSmall)
        Slider(
            value = selectedSticker.scale,
            valueRange = 0.6f..2.4f,
            onValueChange = onScaleChange,
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCyan)
        )
        Text("Rotate: ${selectedSticker.rotationDegrees.roundToInt()}°", color = TextWhite, style = MaterialTheme.typography.labelSmall)
        Slider(
            value = selectedSticker.rotationDegrees,
            valueRange = -45f..45f,
            onValueChange = onRotationChange,
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeGold)
        )
        val totalDur = uiState.totalTimelineDurationMs.coerceAtLeast(1000L).toFloat()
        Text(
            "Visible Duration: ${formatDurationMs(selectedSticker.startMs)} – ${formatDurationMs(selectedSticker.endMs)}",
            color = TextWhite,
            style = MaterialTheme.typography.labelSmall
        )
        RangeSlider(
            value = selectedSticker.startMs.toFloat().coerceIn(0f, totalDur)..selectedSticker.endMs.toFloat().coerceIn(0f, totalDur),
            onValueChange = { r -> onTimingChange(r.start.toLong(), r.endInclusive.toLong()) },
            valueRange = 0f..totalDur,
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCrimson)
        )
    } else {
        Text(
            "Tap any sticker above to add, then drag on preview to position.",
            color = TextMutedDark,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun FiltersToolDrawer(
    uiState: CreateUiState,
    createViewModel: CreateViewModel,
    onOpenAllFilters: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${uiState.selectedFilter} • ${(uiState.filterIntensity * 100).toInt()}%",
            color = BladeCyan,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { createViewModel.updateFilter("Original") }) {
                Text("Reset", color = TextWhite)
            }
            OutlinedButton(
                onClick = onOpenAllFilters,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("studio_open_filters")
            ) {
                Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("All Filters", fontSize = 12.sp)
            }
        }
    }

    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().testTag("editor_filters_strip")
    ) {
        items(VideoFilterCatalog.allFilters, key = { it.id }) { preset ->
            val selected = uiState.selectedFilter.equals(preset.name, ignoreCase = true)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { createViewModel.updateFilter(preset.name) }
                    .padding(horizontal = 2.dp)
                    .testTag("editor_filter_chip_${preset.id}")
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .border(
                            width = if (selected) 2.5.dp else 1.dp,
                            color = if (selected) BladeCyan else Color.White.copy(alpha = 0.35f),
                            shape = CircleShape
                        )
                ) {
                    FilterPreviewThumbnail(preset = preset, modifier = Modifier.fillMaxSize())
                }
                Text(
                    text = preset.name,
                    color = if (selected) BladeCyan else TextWhite,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1
                )
            }
        }
    }

    if (!uiState.selectedFilter.equals("Original", ignoreCase = true)) {
        Text(
            "Filter Intensity: ${(uiState.filterIntensity * 100).toInt()}%",
            color = TextWhite,
            style = MaterialTheme.typography.labelSmall
        )
        Slider(
            value = uiState.filterIntensity,
            onValueChange = { createViewModel.updateFilterIntensity(it) },
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCrimson)
        )
    }
}

@Composable
private fun AdjustClipsToolDrawer(
    uiState: CreateUiState,
    coverFrames: List<Pair<Long, Bitmap>>,
    onPlayheadChange: (Long) -> Unit,
    onSplitClip: () -> Unit,
    onMergeClip: () -> Unit,
    onSelectClip: (Int) -> Unit,
    onDeleteClip: (Int) -> Unit,
    onTrimRangeChange: (Long, Long) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onResetTrim: () -> Unit,
    onSelectCoverFrame: (Long) -> Unit,
    onDone: () -> Unit
) {
    val activeSeg = uiState.segments.getOrNull(uiState.selectedSegmentIndex)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "${formatDurationMs(uiState.playheadMs)} / ${formatDurationMs(uiState.totalTimelineDurationMs)}",
            color = TextWhite,
            style = MaterialTheme.typography.labelMedium
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = onSplitClip,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("split_segment_button")
            ) {
                Icon(Icons.Filled.ContentCut, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Split", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = onMergeClip,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.testTag("merge_segment_button")
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Merge", fontSize = 12.sp)
            }
        }
    }

    Slider(
        value = uiState.playheadMs.toFloat(),
        onValueChange = { onPlayheadChange(it.toLong()) },
        valueRange = 0f..uiState.totalTimelineDurationMs.toFloat().coerceAtLeast(1000f),
        colors = SliderDefaults.colors(thumbColor = BladeCyan, activeTrackColor = BladeCyan),
        modifier = Modifier.testTag("timeline_playhead_slider")
    )

    // Clip Pills
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(uiState.segments, key = { _, s -> s.id }) { idx, seg ->
            val selected = idx == uiState.selectedSegmentIndex
            Surface(
                onClick = { onSelectClip(idx) },
                shape = RoundedCornerShape(10.dp),
                color = if (selected) BladeCrimson.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.1f),
                border = BorderStroke(1.dp, if (selected) BladeCrimson else Color.White.copy(alpha = 0.2f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Clip ${idx + 1} (${formatDurationMs(seg.effectiveDurationMs)})",
                        color = TextWhite,
                        style = MaterialTheme.typography.labelSmall
                    )
                    if (uiState.segments.size > 1) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Delete clip",
                            tint = TextWhite,
                            modifier = Modifier.size(14.dp).clickable { onDeleteClip(idx) }
                        )
                    }
                }
            }
        }
    }

    if (activeSeg != null) {
        val trimmedLen = (activeSeg.trimEndMs - activeSeg.trimStartMs).coerceAtLeast(0L)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = "Trim: ${formatDurationMs(activeSeg.trimStartMs)} – ${formatDurationMs(activeSeg.trimEndMs)}",
                color = BladeCyan,
                style = MaterialTheme.typography.labelSmall
            )
            Text(
                text = "Duration: ${formatDurationMs(trimmedLen)}",
                color = TextMutedDark,
                style = MaterialTheme.typography.labelSmall
            )
        }
        RangeSlider(
            value = activeSeg.trimStartMs.toFloat()..activeSeg.trimEndMs.toFloat(),
            onValueChange = { r -> onTrimRangeChange(r.start.toLong(), r.endInclusive.toLong()) },
            valueRange = 0f..activeSeg.sourceDurationMs.toFloat().coerceAtLeast(1000f),
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCrimson),
            modifier = Modifier.testTag("clip_trim_slider")
        )
    }

    // Playback Speed Selector
    Text("Clip Speed: ${uiState.speedMultiplier}x", color = TextWhite, style = MaterialTheme.typography.labelSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(0.3f, 0.5f, 1f, 2f, 3f).forEach { spd ->
            val selected = uiState.speedMultiplier == spd
            Surface(
                onClick = { onSpeedChange(spd) },
                shape = RoundedCornerShape(8.dp),
                color = if (selected) TextWhite else Color.White.copy(alpha = 0.14f),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "${spd}x",
                    color = if (selected) Color.Black else TextWhite,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 7.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }

    if (coverFrames.isNotEmpty()) {
        Text("Cover Frame", color = TextMutedDark, style = MaterialTheme.typography.labelSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(coverFrames, key = { it.first }) { (timeMs, bmp) ->
                val selected = kotlin.math.abs(uiState.coverFrameMs - timeMs) < 350L
                Box(
                    modifier = Modifier
                        .size(width = 44.dp, height = 64.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) BladeCyan else Color.White.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(8.dp)
                        )
                        .clickable { onSelectCoverFrame(timeMs) }
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Cover frame",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = onResetTrim,
            modifier = Modifier.weight(1f).testTag("reset_trim_button")
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Reset Trim", color = TextWhite)
        }
        Button(
            onClick = onDone,
            colors = ButtonDefaults.buttonColors(containerColor = BladeCyan, contentColor = Color.Black),
            modifier = Modifier.weight(1f)
        ) {
            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Done", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun VoiceoverToolDrawer(
    uiState: CreateUiState,
    voiceOverNotice: String?,
    isPreviewingVoiceOver: Boolean,
    onToggleRecord: () -> Unit,
    onTogglePlayPreview: () -> Unit,
    onDeleteVoiceover: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onStartOffsetChange: (Long) -> Unit
) {
    Button(
        onClick = onToggleRecord,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (uiState.isRecordingVoiceOver) BladeGold else BladeCrimson,
            contentColor = if (uiState.isRecordingVoiceOver) Color.Black else TextWhite
        ),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("voice_over_record_button")
    ) {
        Icon(
            imageVector = if (uiState.isRecordingVoiceOver) Icons.Filled.Stop else Icons.Filled.Mic,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = if (uiState.isRecordingVoiceOver) "Stop Voice-over" else "Voice-over",
            fontWeight = FontWeight.Bold
        )
    }

    voiceOverNotice?.let { note ->
        Text(note, color = BladeGold, style = MaterialTheme.typography.labelSmall)
    }

    if (!uiState.audioMix.voiceOverPath.isNullOrBlank()) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color.White.copy(alpha = 0.08f),
            border = BorderStroke(1.dp, BladeCyan.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth().testTag("voice_over_preview_card")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = onTogglePlayPreview,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(BladeCyan)
                        .testTag("voice_over_play_button")
                ) {
                    Icon(
                        imageVector = if (isPreviewingVoiceOver) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPreviewingVoiceOver) "Pause voice-over" else "Preview voice-over",
                        tint = Color.Black
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Voiceover Recorded",
                        color = TextWhite,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        "Starts at ${formatDurationMs(uiState.audioMix.voiceOverStartMs)} • Mixed into export",
                        color = BladeCyan,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                IconButton(
                    onClick = onDeleteVoiceover,
                    modifier = Modifier.size(40.dp).testTag("voice_over_remove_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "Delete voice-over",
                        tint = BladeCrimson
                    )
                }
            }
        }

        val maxStartMs = (uiState.totalTimelineDurationMs - 500L).coerceAtLeast(1_000L).toFloat()
        Text(
            "Start Position on Video: ${formatDurationMs(uiState.audioMix.voiceOverStartMs)}",
            color = TextWhite,
            style = MaterialTheme.typography.labelSmall
        )
        Slider(
            value = uiState.audioMix.voiceOverStartMs.toFloat().coerceIn(0f, maxStartMs),
            onValueChange = { onStartOffsetChange(it.toLong()) },
            valueRange = 0f..maxStartMs,
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeGold),
            modifier = Modifier.testTag("voice_over_start_slider")
        )
    }

    Text(
        "Voice-over Volume: ${(uiState.audioMix.voiceOverVolume * 100).toInt()}%",
        color = TextWhite,
        style = MaterialTheme.typography.labelSmall
    )
    Slider(
        value = uiState.audioMix.voiceOverVolume,
        onValueChange = onVolumeChange,
        colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCyan),
        modifier = Modifier.testTag("voice_over_volume_slider")
    )
}

@Composable
private fun EffectsToolDrawer(
    uiState: CreateUiState,
    createViewModel: CreateViewModel,
    selectedDomainLabel: String,
    onSelectDomainLabel: (String) -> Unit
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(listOf("All", EffectDomain.MOTION.label, EffectDomain.VISUAL.label, EffectDomain.AR_FACE.label)) { label ->
            FilterChip(
                selected = selectedDomainLabel == label,
                onClick = { onSelectDomainLabel(label) },
                label = { Text(label) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = BladeCrimson, selectedLabelColor = TextWhite)
            )
        }
    }

    val filteredEffects = remember(createViewModel.effectsCatalog, selectedDomainLabel) {
        if (selectedDomainLabel == "All") createViewModel.effectsCatalog
        else createViewModel.effectsCatalog.filter { it.domain.label == selectedDomainLabel }
    }

    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        item {
            val isNone = uiState.selectedEffect == null
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clickable { createViewModel.selectEffect(null) }
                    .testTag("editor_effect_none")
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f))
                        .border(if (isNone) 2.dp else 1.dp, if (isNone) BladeCyan else Color.White.copy(alpha = 0.3f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "None", tint = TextWhite)
                }
                Text("None", color = if (isNone) BladeCyan else TextWhite, fontSize = 11.sp)
            }
        }
        items(filteredEffects, key = { it.id }) { effect ->
            val selected = uiState.selectedEffect?.id == effect.id
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clickable { createViewModel.selectEffect(effect) }
                    .testTag("editor_effect_${effect.id}")
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .border(if (selected) 2.5.dp else 1.dp, if (selected) BladeCyan else Color.White.copy(alpha = 0.35f), CircleShape)
                ) {
                    EffectPreviewThumbnail(effect = effect, modifier = Modifier.fillMaxSize())
                }
                Text(
                    text = effect.name,
                    color = if (selected) BladeCyan else TextWhite,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
        }
    }

    if (uiState.selectedEffect != null) {
        Text(
            "Effect Intensity: ${(uiState.effectIntensity * 100).toInt()}%",
            color = TextWhite,
            style = MaterialTheme.typography.labelSmall
        )
        Slider(
            value = uiState.effectIntensity,
            valueRange = 0.2f..1f,
            onValueChange = { createViewModel.updateEffectIntensity(it) },
            colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCyan)
        )
    }
}

@Composable
private fun PrivacyToolDrawer(
    selectedPrivacy: String,
    onSelectPrivacy: (String) -> Unit
) {
    val options = listOf(
        Triple("Public", "Everyone", "Anyone on Blade can watch your video"),
        Triple("Friends", "Followers", "Only followers you follow back can watch"),
        Triple("Private", "Only me", "Only visible to you")
    )
    options.forEach { (value, title, subtitle) ->
        val selected = selectedPrivacy.equals(value, ignoreCase = true)
        val icon = when (value) {
            "Friends" -> Icons.Filled.Group
            "Private" -> Icons.Filled.Lock
            else -> Icons.Filled.Public
        }
        Surface(
            onClick = { onSelectPrivacy(value) },
            shape = RoundedCornerShape(12.dp),
            color = if (selected) BladeCyan.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.06f),
            border = BorderStroke(1.dp, if (selected) BladeCyan else Color.White.copy(alpha = 0.14f)),
            modifier = Modifier.fillMaxWidth().testTag("privacy_option_$value")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(icon, contentDescription = null, tint = if (selected) BladeCyan else TextWhite, modifier = Modifier.size(20.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, color = TextWhite, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                    Text(subtitle, color = TextMutedDark, style = MaterialTheme.typography.labelSmall)
                }
                if (selected) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Selected", tint = BladeCyan, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun EditorStatusBadge(text: String, accent: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = Color.Black.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.75f))
    ) {
        Text(
            text = text,
            color = accent,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

private fun iconForTool(tool: EditorTool, privacy: String): ImageVector = when (tool) {
    EditorTool.SOUNDS -> Icons.Filled.MusicNote
    EditorTool.TEXT -> Icons.Filled.TextFields
    EditorTool.STICKERS -> Icons.Filled.EmojiEmotions
    EditorTool.FILTERS -> Icons.Filled.Palette
    EditorTool.ADJUST_CLIPS -> Icons.Filled.ContentCut
    EditorTool.VOICEOVER -> Icons.Filled.Mic
    EditorTool.EFFECTS -> Icons.Filled.AutoAwesome
    EditorTool.PRIVACY -> when (privacy) {
        "Private" -> Icons.Filled.Lock
        "Friends" -> Icons.Filled.Group
        else -> Icons.Filled.Public
    }
}

private fun extractStudioFrames(
    contentResolver: ContentResolver,
    uri: Uri,
    fallbackDurationMs: Long
): List<Pair<Long, Bitmap>> {
    val mmr = MediaMetadataRetriever()
    val frames = mutableListOf<Pair<Long, Bitmap>>()
    try {
        contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            mmr.setDataSource(pfd.fileDescriptor)
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L }
                ?: fallbackDurationMs.coerceAtLeast(1000L)
            val steps = 6
            for (i in 0 until steps) {
                val timeMs = (dur * i) / steps
                val raw = mmr.getFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                val scaled = Bitmap.createScaledBitmap(raw, 112, 168, true)
                if (scaled !== raw) raw.recycle()
                frames.add(timeMs to scaled)
            }
        }
    } catch (_: Exception) {
    } finally {
        runCatching { mmr.release() }
    }
    return frames
}
