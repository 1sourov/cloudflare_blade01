package com.example.ui.viewmodel

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.camera.ArEffectType
import com.example.core.camera.AudioImportManager
import com.example.core.camera.BeautySettings
import com.example.core.camera.EffectDomain
import com.example.core.camera.FilterCategory
import com.example.core.camera.VideoCompressionConfig
import com.example.core.camera.VideoEffectsCatalog
import com.example.core.camera.VideoExportEngine
import com.example.core.camera.VideoExportRequest
import com.example.core.camera.VideoFileValidator
import com.example.core.camera.VideoFilterCatalog
import com.example.core.camera.VideoFilterPreset
import com.example.core.camera.VideoSegmentExportSpec
import com.example.core.camera.VideoUploadPolicy
import com.example.data.ai.AiCaptionCue
import com.example.data.ai.AiEffectType
import com.example.data.ai.AiEffectsRepository
import com.example.data.ai.LocalSampleAiEffectsRepository
import com.example.data.model.SoundItem
import com.example.data.model.VideoItem
import com.example.data.repository.BladeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

class CreateViewModel(
    private val repository: BladeRepository,
    private val aiRepository: AiEffectsRepository = LocalSampleAiEffectsRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(CreateUiState())
    val uiState: StateFlow<CreateUiState> = _uiState.asStateFlow()

    private val undoStack = ArrayDeque<EditorSnapshot>()
    private val redoStack = ArrayDeque<EditorSnapshot>()
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var favoritesTouched = false
    @Volatile private var downloadedTouched = false

    val filterPresets: List<VideoFilterPreset> = VideoFilterCatalog.allFilters
    val filterCategories: List<FilterCategory> = FilterCategory.entries
    val speedOptions = listOf(0.3f, 0.5f, 1f, 2f, 3f)
    val timerOptions = listOf(0, 3, 10)
    val aspectRatioOptions = listOf("Original", "9:16", "1:1", "4:5", "16:9")
    val categories = listOf("All", "Comedy", "Music", "Dance", "Cricket", "Tech", "Food", "Travel", "Gaming")
    val privacies = listOf("Public", "Friends", "Private")
    val effectCategories = listOf(EffectDomain.MOTION.label, EffectDomain.VISUAL.label, EffectDomain.AR_FACE.label)
    val soundCategories = listOf("All", "Trending", "Pop", "Hip-Hop", "Chill", "Desi Beats")
    val sfxPresets = listOf("Whoosh", "Pop", "Bass Drop", "Vinyl Scratch", "Applause", "Sparkle")
    val lipstickShades = listOf(0xFFD94A64L, 0xFFE50914L, 0xFFC026D3L, 0xFFEA580CL, 0xFF9F1239L)

    val effectsCatalog: List<CameraEffect> by lazy {
        VideoEffectsCatalog.allEffects.map { spec ->
            CameraEffect(
                id = spec.id,
                name = spec.name,
                category = spec.domain.label,
                badge = spec.arEffect.badge.takeIf { spec.arEffect != ArEffectType.NONE }.orEmpty(),
                tintArgb = spec.accentHex,
                vignetteAlpha = 0f,
                description = "",
                arEffect = spec.arEffect,
                domain = spec.domain,
                shaderCode = spec.shaderCode,
                previewKind = spec.previewKind,
                recommendedSpeed = spec.recommendedSpeed,
                needsTemporalBuffer = spec.needsTemporalBuffer
            )
        }
    }

    val greenScreenPresets = listOf(
        GreenScreenPreset("gs_neon", "Neon Stage", 0xFF0F172A, 0xFFE50914),
        GreenScreenPreset("gs_sunset", "Sunset Roof", 0xFF7C2D12, 0xFFF59E0B),
        GreenScreenPreset("gs_studio", "Bright Studio", 0xFF1E293B, 0xFF38BDF8),
        GreenScreenPreset("gs_aurora", "Aurora", 0xFF064E3B, 0xFF10B981)
    )

    val stickerPresets = listOf("🔥", "😂", "❤️", "⚡", "🎬", "✨", "🎵", "💯", "🚀", "🙌", "👑", "🥳")

    init {
        loadSounds()
        loadStudioPrefs()
    }

    private fun loadSounds() {
        viewModelScope.launch {
            val sounds = runCatching { repository.getSounds() }.getOrDefault(emptyList())
            _uiState.update { it.copy(availableSounds = sounds) }
        }
    }

    private fun loadStudioPrefs() {
        viewModelScope.launch {
            val favs = runCatching {
                repository.getFavoriteFilterIds(_uiState.value.favoriteFilterIds)
            }.getOrDefault(_uiState.value.favoriteFilterIds)
            val dls = runCatching {
                repository.getDownloadedFilterIds(_uiState.value.downloadedFilterIds)
            }.getOrDefault(_uiState.value.downloadedFilterIds)
            val draftJson = runCatching { repository.getSavedStudioDraftJson() }.getOrNull()
            _uiState.update {
                it.copy(
                    favoriteFilterIds = if (favoritesTouched) it.favoriteFilterIds else favs,
                    downloadedFilterIds = if (downloadedTouched) it.downloadedFilterIds else dls,
                    hasRecoverableDraft = !draftJson.isNullOrBlank()
                )
            }
        }
    }

    private fun pushUndoSnapshot() {
        val s = _uiState.value
        val snap = EditorSnapshot(
            segments = s.segments,
            overlays = s.overlays,
            captions = s.captions,
            selectedFilter = s.selectedFilter,
            filterIntensity = s.filterIntensity,
            selectedEffect = s.selectedEffect,
            effectIntensity = s.effectIntensity,
            colorCorrection = s.colorCorrection,
            speedMultiplier = s.speedMultiplier,
            reversePlayback = s.reversePlayback,
            rotationDegrees = s.rotationDegrees,
            aspectRatioMode = s.aspectRatioMode,
            zoomScale = s.zoomScale,
            chromaKeyEnabled = s.chromaKeyEnabled,
            chromaKeyColorHex = s.chromaKeyColorHex,
            chromaKeyTolerance = s.chromaKeyTolerance,
            pipVideoUriString = s.pipVideoUri?.toString(),
            audioMix = s.audioMix,
            selectedSound = s.selectedSound,
            selectedSoundDurationMs = s.selectedSoundDurationMs,
            soundTrimStartMs = s.soundTrimStartMs,
            soundTrimEndMs = s.soundTrimEndMs,
            isDeviceAudio = s.isDeviceAudio,
            coverFrameMs = s.coverFrameMs
        )
        if (undoStack.size >= 25) undoStack.removeFirst()
        undoStack.addLast(snap)
        redoStack.clear()
        _uiState.update { it.copy(canUndo = undoStack.isNotEmpty(), canRedo = false) }
    }

    private fun currentAsSnapshot(): EditorSnapshot {
        val s = _uiState.value
        return EditorSnapshot(
            segments = s.segments,
            overlays = s.overlays,
            captions = s.captions,
            selectedFilter = s.selectedFilter,
            filterIntensity = s.filterIntensity,
            selectedEffect = s.selectedEffect,
            effectIntensity = s.effectIntensity,
            colorCorrection = s.colorCorrection,
            speedMultiplier = s.speedMultiplier,
            reversePlayback = s.reversePlayback,
            rotationDegrees = s.rotationDegrees,
            aspectRatioMode = s.aspectRatioMode,
            zoomScale = s.zoomScale,
            chromaKeyEnabled = s.chromaKeyEnabled,
            chromaKeyColorHex = s.chromaKeyColorHex,
            chromaKeyTolerance = s.chromaKeyTolerance,
            pipVideoUriString = s.pipVideoUri?.toString(),
            audioMix = s.audioMix,
            selectedSound = s.selectedSound,
            selectedSoundDurationMs = s.selectedSoundDurationMs,
            soundTrimStartMs = s.soundTrimStartMs,
            soundTrimEndMs = s.soundTrimEndMs,
            isDeviceAudio = s.isDeviceAudio,
            coverFrameMs = s.coverFrameMs
        )
    }

    private fun restoreSnapshot(snap: EditorSnapshot) {
        val firstSeg = snap.segments.firstOrNull()
        _uiState.update {
            it.copy(
                segments = snap.segments,
                selectedSegmentIndex = it.selectedSegmentIndex.coerceIn(0, (snap.segments.size - 1).coerceAtLeast(0)),
                selectedVideoUri = firstSeg?.let { seg -> Uri.parse(seg.uriString) } ?: it.selectedVideoUri,
                trimStartMs = firstSeg?.trimStartMs ?: it.trimStartMs,
                trimEndMs = firstSeg?.trimEndMs ?: it.trimEndMs,
                overlays = snap.overlays,
                captions = snap.captions,
                selectedFilter = snap.selectedFilter,
                filterIntensity = snap.filterIntensity,
                selectedEffect = snap.selectedEffect,
                effectIntensity = snap.effectIntensity,
                colorCorrection = snap.colorCorrection,
                speedMultiplier = snap.speedMultiplier,
                reversePlayback = snap.reversePlayback,
                rotationDegrees = snap.rotationDegrees,
                aspectRatioMode = snap.aspectRatioMode,
                zoomScale = snap.zoomScale,
                chromaKeyEnabled = snap.chromaKeyEnabled,
                chromaKeyColorHex = snap.chromaKeyColorHex,
                chromaKeyTolerance = snap.chromaKeyTolerance,
                pipVideoUri = snap.pipVideoUriString?.let { p -> Uri.parse(p) },
                audioMix = snap.audioMix,
                selectedSound = snap.selectedSound,
                selectedSoundDurationMs = snap.selectedSoundDurationMs,
                soundTrimStartMs = snap.soundTrimStartMs,
                soundTrimEndMs = snap.soundTrimEndMs,
                isDeviceAudio = snap.isDeviceAudio,
                coverFrameMs = snap.coverFrameMs,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty()
            )
        }
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(currentAsSnapshot())
        restoreSnapshot(prev)
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(currentAsSnapshot())
        restoreSnapshot(next)
    }

    // --- Camera & Capture Tools ---
    fun setCaptureMode(mode: CaptureMode) = _uiState.update { it.copy(captureMode = mode) }

    fun toggleFrontCamera() = _uiState.update { state ->
        val nextFront = !state.useFrontCamera
        state.copy(
            useFrontCamera = nextFront,
            flashEnabled = if (nextFront) false else state.flashEnabled
        )
    }

    fun toggleFrontFillLight() = _uiState.update { it.copy(frontFillLightEnabled = !it.frontFillLightEnabled) }

    fun toggleFlash(hasHardwareFlash: Boolean) = _uiState.update { state ->
        if (!hasHardwareFlash || state.useFrontCamera) state.copy(flashEnabled = false)
        else state.copy(flashEnabled = !state.flashEnabled)
    }

    fun toggleToolPanel(panel: CameraToolPanel) = _uiState.update { state ->
        state.copy(activeToolPanel = if (state.activeToolPanel == panel) CameraToolPanel.NONE else panel)
    }

    fun closeToolPanel() = _uiState.update { it.copy(activeToolPanel = CameraToolPanel.NONE) }
    fun setTimerSeconds(seconds: Int) = _uiState.update { it.copy(timerSeconds = seconds) }
    fun updateSceneLuma(luma: Float) = _uiState.update { it.copy(sceneLuma = luma.coerceIn(0f, 255f)) }

    // --- Filters Library ---
    fun updateFilter(name: String) {
        if (_uiState.value.step == CreateStep.EDIT_MEDIA) pushUndoSnapshot()
        val resolvedName = if (name.equals("Normal", ignoreCase = true)) "Original" else name
        val resetBeautyShader = resolvedName.equals("Original", ignoreCase = true)
        _uiState.update {
            it.copy(
                selectedFilter = resolvedName,
                beautyShaderOverride = if (resetBeautyShader) false else it.beautyShaderOverride
            )
        }
    }

    fun updateFilterIntensity(value: Float) =
        _uiState.update { it.copy(filterIntensity = value.coerceIn(0f, 1f)) }

    fun updateFilterSearch(query: String) = _uiState.update { it.copy(filterSearchQuery = query) }
    fun updateFilterCategory(category: FilterCategory) =
        _uiState.update { it.copy(selectedFilterCategory = category.label) }

    fun toggleFavoriteFilter(filterId: String) {
        favoritesTouched = true
        val next = _uiState.value.favoriteFilterIds.toMutableSet().apply {
            if (!add(filterId)) remove(filterId)
        }
        _uiState.update { it.copy(favoriteFilterIds = next) }
        viewModelScope.launch { runCatching { repository.saveFavoriteFilterIds(next) } }
    }

    fun downloadFilter(filterId: String) {
        val state = _uiState.value
        if (filterId in state.downloadedFilterIds || filterId in state.downloadingFilterIds) return
        downloadedTouched = true
        _uiState.update { it.copy(downloadingFilterIds = it.downloadingFilterIds + filterId) }
        viewModelScope.launch {
            delay(450)
            val nextDownloaded = _uiState.value.downloadedFilterIds + filterId
            _uiState.update {
                it.copy(
                    downloadingFilterIds = it.downloadingFilterIds - filterId,
                    downloadedFilterIds = nextDownloaded
                )
            }
            runCatching { repository.saveDownloadedFilterIds(nextDownloaded) }
        }
    }

    // --- Beauty & AR Face ---
    fun updateBeauty(transform: (BeautySettings) -> BeautySettings) =
        _uiState.update { it.copy(beauty = transform(it.beauty), beautyShaderOverride = true) }

    fun resetBeauty() = _uiState.update { it.copy(beauty = BeautySettings(), beautyShaderOverride = false) }

    fun setArEffect(arEffect: ArEffectType) = _uiState.update { state ->
        val matchedArSpec = if (arEffect != ArEffectType.NONE) {
            effectsCatalog.firstOrNull { it.arEffect == arEffect }
        } else {
            null
        }
        val nextSelectedEffect = when {
            arEffect == ArEffectType.NONE && state.selectedEffect?.domain == EffectDomain.AR_FACE -> null
            matchedArSpec != null -> matchedArSpec
            else -> state.selectedEffect
        }
        state.copy(arEffect = arEffect, selectedEffect = nextSelectedEffect)
    }

    fun setEffectDomain(domain: EffectDomain) =
        _uiState.update { it.copy(selectedEffectDomain = domain) }

    fun updateEffectIntensity(value: Float) =
        _uiState.update { it.copy(effectIntensity = value.coerceIn(0f, 1f)) }

    fun selectEffect(effect: CameraEffect?) = _uiState.update { state ->
        val prevSpeedEffect = state.selectedEffect?.recommendedSpeed
        val nextSpeed = when {
            effect?.recommendedSpeed != null -> effect.recommendedSpeed
            prevSpeedEffect != null && kotlin.math.abs(state.speedMultiplier - prevSpeedEffect) < 0.01f -> 1f
            else -> state.speedMultiplier
        }
        state.copy(
            selectedEffect = effect,
            arEffect = effect?.arEffect ?: ArEffectType.NONE,
            speedMultiplier = nextSpeed
        )
    }

    fun setGreenScreenPreset(preset: GreenScreenPreset?) = _uiState.update {
        it.copy(greenScreenPreset = preset, greenScreenVideoUri = null, greenScreenEnabled = preset != null)
    }

    fun setGreenScreenVideoUri(uri: Uri?) = _uiState.update {
        it.copy(greenScreenVideoUri = uri, greenScreenPreset = null, greenScreenEnabled = uri != null)
    }

    fun clearGreenScreen() = _uiState.update {
        it.copy(greenScreenPreset = null, greenScreenVideoUri = null, greenScreenEnabled = false)
    }

    // --- Sound Picker & Phone Audio Import / Trimming ---
    fun preselectSound(sound: SoundItem) = selectSound(sound)

    fun preselectSoundFromVideo(video: VideoItem) {
        val rawSoundTitle = video.soundTitle.trim().ifBlank { "Original Sound" }
        val cleanCreator = video.creator?.displayName?.takeIf { it.isNotBlank() }
            ?: video.creator?.username?.takeIf { it.isNotBlank() }
            ?: "Creator"
        val dbSoundId = video.soundId?.trim().orEmpty()
        val cachedMatch = dbSoundId.takeIf { it.isNotBlank() }?.let { id ->
            _uiState.value.availableSounds.firstOrNull { it.id == id }
        }
        val durationSec = (video.durationMs / 1000L).toInt().coerceIn(5, 180)
        val fallbackSound = SoundItem(
            id = dbSoundId.ifBlank { "orig_${video.id}" },
            title = rawSoundTitle,
            artist = cleanCreator,
            audioUrl = video.videoUrl,
            durationSeconds = durationSec,
            coverUrl = video.thumbnailUrl
        )
        val initialSound = cachedMatch ?: fallbackSound

        undoStack.clear()
        redoStack.clear()
        _uiState.update {
            it.copy(
                step = CreateStep.CAPTURE,
                selectedVideoUri = null,
                segments = emptyList(),
                selectedSegmentIndex = 0,
                activeToolPanel = CameraToolPanel.NONE,
                uploadError = null
            )
        }
        selectSound(
            sound = initialSound,
            fullDurationMs = (initialSound.durationSeconds * 1000L).coerceAtLeast(1_000L),
            isLocalDevice = false
        )

        if (dbSoundId.isNotBlank() && cachedMatch == null) {
            viewModelScope.launch {
                val remoteSound = repository.getSoundById(dbSoundId)
                if (remoteSound != null && remoteSound.audioUrl.isNotBlank()) {
                    selectSound(
                        sound = remoteSound,
                        fullDurationMs = (remoteSound.durationSeconds * 1000L).coerceAtLeast(1_000L),
                        isLocalDevice = false
                    )
                }
            }
        }
    }

    fun updateSoundSearch(query: String) = _uiState.update { it.copy(soundSearchQuery = query) }
    fun updateSoundCategory(cat: String) = _uiState.update { it.copy(soundCategory = cat) }

    fun selectSound(
        sound: SoundItem?,
        fullDurationMs: Long? = null,
        isLocalDevice: Boolean = false
    ) {
        if (_uiState.value.step == CreateStep.EDIT_MEDIA) pushUndoSnapshot()
        if (sound == null) {
            _uiState.update {
                it.copy(
                    selectedSound = null,
                    selectedSoundDurationMs = 30_000L,
                    soundTrimStartMs = 0L,
                    soundTrimEndMs = 30_000L,
                    isDeviceAudio = false,
                    audioImportError = null,
                    audioMix = it.audioMix.copy(originalVolume = 1f)
                )
            }
            return
        }
        val rawDur = (fullDurationMs ?: (sound.durationSeconds.toLong() * 1000L)).coerceAtLeast(1_000L)
        val defaultEnd = rawDur.coerceAtMost(
            if (_uiState.value.step == CreateStep.EDIT_MEDIA) _uiState.value.totalTimelineDurationMs.coerceAtLeast(15_000L)
            else (_uiState.value.captureMode.maxDurationSec * 1000L).coerceAtLeast(15_000L)
        ).coerceAtLeast(1_000L)
        val isEditorStep = _uiState.value.step == CreateStep.EDIT_MEDIA
        _uiState.update {
            it.copy(
                selectedSound = sound,
                selectedSoundDurationMs = rawDur,
                soundTrimStartMs = 0L,
                soundTrimEndMs = defaultEnd.coerceAtMost(rawDur),
                isDeviceAudio = isLocalDevice,
                audioImportError = null,
                audioMix = it.audioMix.copy(
                    originalVolume = if (isEditorStep) it.audioMix.originalVolume.coerceAtMost(0.6f) else 0f,
                    musicVolume = 0.85f
                )
            )
        }
    }

    fun updateSoundTrimRange(startMs: Long, endMs: Long) {
        val state = _uiState.value
        val maxDur = state.selectedSoundDurationMs.coerceAtLeast(1_000L)
        val minSpan = minOf(1_000L, maxDur)
        val clampedStart = startMs.coerceIn(0L, (maxDur - minSpan).coerceAtLeast(0L))
        val clampedEnd = endMs.coerceIn((clampedStart + minSpan).coerceAtMost(maxDur), maxDur)
        _uiState.update { it.copy(soundTrimStartMs = clampedStart, soundTrimEndMs = clampedEnd) }
    }

    fun importDeviceAudio(context: Context, uri: Uri) {
        if (_uiState.value.isImportingAudio) return
        _uiState.update {
            it.copy(
                isImportingAudio = true,
                audioImportProgress = 0.05f,
                audioImportLabel = "Starting audio import...",
                audioImportError = null
            )
        }
        viewModelScope.launch {
            val res = AudioImportManager.importAudioFromUri(context.applicationContext, uri) { pct, msg ->
                _uiState.update { it.copy(audioImportProgress = pct, audioImportLabel = msg) }
            }
            res.fold(
                onSuccess = { imported ->
                    _uiState.update {
                        it.copy(
                            isImportingAudio = false,
                            audioImportProgress = 1f,
                            audioImportLabel = "",
                            audioImportError = null
                        )
                    }
                    selectSound(imported.sound, imported.durationMs, isLocalDevice = true)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isImportingAudio = false,
                            audioImportProgress = 0f,
                            audioImportLabel = "",
                            audioImportError = err.message ?: "Failed to import audio file."
                        )
                    }
                }
            )
        }
    }

    fun removeSelectedSound() = selectSound(null)
    fun clearAudioImportError() = _uiState.update { it.copy(audioImportError = null) }

    // --- Video Selection & Timeline ---
    fun onVideoSelected(
        uri: Uri,
        durationMs: Long = 30_000L,
        bakedFilterInCapture: Boolean = false,
        bakedEffectInCapture: Boolean = bakedFilterInCapture,
        clearCameraEdits: Boolean = false
    ) {
        val safeDur = durationMs.coerceAtLeast(500L)
        undoStack.clear()
        redoStack.clear()
        val initialSegment = VideoSegment(
            uriString = uri.toString(),
            sourceDurationMs = safeDur,
            trimStartMs = 0L,
            trimEndMs = safeDur,
            speed = if (clearCameraEdits) 1f else _uiState.value.speedMultiplier
        )
        _uiState.update {
            it.copy(
                selectedVideoUri = uri,
                step = CreateStep.EDIT_MEDIA,
                activeToolPanel = CameraToolPanel.NONE,
                selectedFilter = if (clearCameraEdits) "Original" else it.selectedFilter,
                selectedEffect = if (clearCameraEdits) null else it.selectedEffect,
                arEffect = if (clearCameraEdits) ArEffectType.NONE else it.arEffect,
                speedMultiplier = if (clearCameraEdits) 1f else it.speedMultiplier,
                beautyShaderOverride = if (clearCameraEdits) false else it.beautyShaderOverride,
                capturedBakedFilterName = when {
                    clearCameraEdits -> null
                    bakedFilterInCapture -> it.selectedFilter
                    else -> null
                },
                capturedBakedEffectId = when {
                    clearCameraEdits -> null
                    bakedEffectInCapture -> it.selectedEffect?.id
                    else -> null
                },
                segments = listOf(initialSegment),
                selectedSegmentIndex = 0,
                playheadMs = 0L,
                videoDurationMs = safeDur,
                trimStartMs = 0L,
                trimEndMs = safeDur,
                coverFrameMs = 0L,
                overlays = if (clearCameraEdits) emptyList() else it.overlays,
                captions = if (clearCameraEdits) emptyList() else it.captions,
                colorCorrection = if (clearCameraEdits) ColorCorrectionState() else it.colorCorrection,
                reversePlayback = false,
                rotationDegrees = 0,
                aspectRatioMode = "Original",
                zoomScale = 1f,
                chromaKeyEnabled = false,
                pipVideoUri = null,
                audioMix = if (clearCameraEdits) AudioMixState() else it.audioMix,
                selectedSound = if (clearCameraEdits) null else it.selectedSound,
                isRecordingVoiceOver = false,
                canUndo = false,
                canRedo = false,
                uploadError = null,
                uploadSuccess = false,
                uploadProgress = 0f,
                uploadStatusText = "",
                pendingUploadKey = null,
                cachedExportUri = null,
                uploadedVideoUrl = null,
                uploadedThumbUrl = null,
                uploadedR2ObjectKey = null,
                uploadedThumbR2ObjectKey = null,
                aiOutput = null,
                aiError = null
            )
        }
    }

    fun mergeVideoSegment(uri: Uri, durationMs: Long = 15_000L) {
        val safeDur = durationMs.coerceAtLeast(1000L)
        pushUndoSnapshot()
        val newSeg = VideoSegment(uriString = uri.toString(), sourceDurationMs = safeDur)
        _uiState.update { state ->
            val updated = state.segments + newSeg
            state.copy(segments = updated, selectedSegmentIndex = updated.lastIndex)
        }
    }

    fun selectSegment(index: Int) = _uiState.update { state ->
        if (state.segments.isEmpty()) state
        else state.copy(selectedSegmentIndex = index.coerceIn(0, state.segments.lastIndex))
    }

    fun updatePlayheadMs(ms: Long) = _uiState.update { state ->
        state.copy(playheadMs = ms.coerceIn(0L, state.totalTimelineDurationMs.coerceAtLeast(1000L)))
    }

    fun splitSegmentAtPlayhead() {
        val state = _uiState.value
        val segs = state.segments
        if (segs.isEmpty()) return
        var cursor = 0L
        var targetIdx = state.selectedSegmentIndex.coerceIn(0, segs.lastIndex)
        var offsetInSeg = (segs[targetIdx].trimEndMs - segs[targetIdx].trimStartMs) / 2L
        for (i in segs.indices) {
            val dur = segs[i].effectiveDurationMs
            if (state.playheadMs <= cursor + dur) {
                targetIdx = i
                offsetInSeg = ((state.playheadMs - cursor) * segs[i].speed).toLong()
                break
            }
            cursor += dur
        }
        val target = segs[targetIdx]
        val segSpan = target.trimEndMs - target.trimStartMs
        if (segSpan < 1000L) return
        val splitPoint = (target.trimStartMs + offsetInSeg).coerceIn(target.trimStartMs + 450L, target.trimEndMs - 450L)
        pushUndoSnapshot()
        val firstHalf = target.copy(id = UUID.randomUUID().toString(), trimEndMs = splitPoint)
        val secondHalf = target.copy(id = UUID.randomUUID().toString(), trimStartMs = splitPoint)
        val nextSegs = segs.toMutableList().apply {
            removeAt(targetIdx)
            add(targetIdx, secondHalf)
            add(targetIdx, firstHalf)
        }
        _uiState.update { it.copy(segments = nextSegs, selectedSegmentIndex = targetIdx) }
    }

    fun deleteSegment(index: Int) {
        val state = _uiState.value
        if (state.segments.size <= 1 || index !in state.segments.indices) return
        pushUndoSnapshot()
        val next = state.segments.toMutableList().apply { removeAt(index) }
        val first = next.first()
        _uiState.update {
            it.copy(
                segments = next,
                selectedSegmentIndex = index.coerceIn(0, next.lastIndex),
                selectedVideoUri = Uri.parse(first.uriString),
                trimStartMs = first.trimStartMs,
                trimEndMs = first.trimEndMs,
                videoDurationMs = first.sourceDurationMs
            )
        }
    }

    fun moveSegment(index: Int, delta: Int) {
        val state = _uiState.value
        val target = index + delta
        if (index !in state.segments.indices || target !in state.segments.indices) return
        pushUndoSnapshot()
        val mutable = state.segments.toMutableList()
        val moved = mutable.removeAt(index)
        mutable.add(target, moved)
        _uiState.update { it.copy(segments = mutable, selectedSegmentIndex = target) }
    }

    fun setSegmentTransition(index: Int, transition: VideoTransition) {
        val state = _uiState.value
        if (index !in state.segments.indices) return
        pushUndoSnapshot()
        val next = state.segments.mapIndexed { i, seg ->
            if (i == index) seg.copy(transitionAfter = transition) else seg
        }
        _uiState.update { it.copy(segments = next) }
    }

    fun updateTrimRange(startMs: Long, endMs: Long) {
        _uiState.update { state ->
            val segs = state.segments
            if (segs.isEmpty()) {
                val maxDur = state.videoDurationMs.coerceAtLeast(1000L)
                val safeStart = startMs.coerceIn(0L, (maxDur - 500L).coerceAtLeast(0L))
                val safeEnd = endMs.coerceIn((safeStart + 500L).coerceAtMost(maxDur), maxDur)
                return@update state.copy(trimStartMs = safeStart, trimEndMs = safeEnd)
            }
            val idx = state.selectedSegmentIndex.coerceIn(0, segs.lastIndex)
            val seg = segs[idx]
            val maxDur = seg.sourceDurationMs.coerceAtLeast(1000L)
            val safeStart = startMs.coerceIn(0L, (maxDur - 450L).coerceAtLeast(0L))
            val safeEnd = endMs.coerceIn((safeStart + 450L).coerceAtMost(maxDur), maxDur)
            val nextSegs = segs.mapIndexed { i, s -> if (i == idx) s.copy(trimStartMs = safeStart, trimEndMs = safeEnd) else s }
            state.copy(
                segments = nextSegs,
                trimStartMs = if (idx == 0) safeStart else state.trimStartMs,
                trimEndMs = if (idx == 0) safeEnd else state.trimEndMs
            )
        }
    }

    fun resetActiveClipTrim() {
        pushUndoSnapshot()
        _uiState.update { state ->
            val segs = state.segments
            if (segs.isEmpty()) {
                return@update state.copy(trimStartMs = 0L, trimEndMs = state.videoDurationMs, speedMultiplier = 1f)
            }
            val idx = state.selectedSegmentIndex.coerceIn(0, segs.lastIndex)
            val updated = segs.mapIndexed { i, seg ->
                if (i == idx) seg.copy(trimStartMs = 0L, trimEndMs = seg.sourceDurationMs, speed = 1f) else seg
            }
            val first = updated.first()
            state.copy(
                segments = updated,
                speedMultiplier = 1f,
                trimStartMs = first.trimStartMs,
                trimEndMs = first.trimEndMs
            )
        }
    }

    fun setSpeedMultiplier(speed: Float) {
        val safe = speed.coerceIn(0.3f, 3f)
        if (_uiState.value.step == CreateStep.EDIT_MEDIA) pushUndoSnapshot()
        _uiState.update { state ->
            val idx = state.selectedSegmentIndex
            val updatedSegs = state.segments.mapIndexed { i, seg ->
                if (i == idx || state.segments.size == 1) seg.copy(speed = safe) else seg
            }
            state.copy(speedMultiplier = safe, segments = updatedSegs)
        }
    }

    fun toggleReversePlayback() {
        pushUndoSnapshot()
        _uiState.update { it.copy(reversePlayback = !it.reversePlayback) }
    }

    fun rotate90Degrees() {
        pushUndoSnapshot()
        _uiState.update { it.copy(rotationDegrees = (it.rotationDegrees + 90) % 360) }
    }

    fun setAspectRatioMode(ratio: String) {
        pushUndoSnapshot()
        _uiState.update { it.copy(aspectRatioMode = ratio) }
    }

    fun setZoomScale(scale: Float) = _uiState.update { it.copy(zoomScale = scale.coerceIn(0.6f, 2f)) }

    fun updateColorCorrection(transform: (ColorCorrectionState) -> ColorCorrectionState) =
        _uiState.update { it.copy(colorCorrection = transform(it.colorCorrection)) }

    fun resetColorCorrection() {
        pushUndoSnapshot()
        _uiState.update { it.copy(colorCorrection = ColorCorrectionState()) }
    }

    fun setChromaKeyEnabled(enabled: Boolean) {
        pushUndoSnapshot()
        _uiState.update { it.copy(chromaKeyEnabled = enabled) }
    }

    fun setChromaKeyColor(colorHex: Long) = _uiState.update { it.copy(chromaKeyColorHex = colorHex) }
    fun setChromaKeyTolerance(tol: Float) = _uiState.update { it.copy(chromaKeyTolerance = tol.coerceIn(0.1f, 0.8f)) }

    fun setPipVideoUri(uri: Uri?) {
        pushUndoSnapshot()
        _uiState.update { it.copy(pipVideoUri = uri) }
    }

    fun cyclePipCorner() = _uiState.update { it.copy(pipCornerIndex = (it.pipCornerIndex + 1) % 4) }

    // --- Overlays, Captions & Audio Mix ---
    private fun yFractionForPositionIndex(positionIndex: Int): Float = when (positionIndex % 3) {
        0 -> 0.22f
        2 -> 0.78f
        else -> 0.50f
    }

    fun addOverlay(
        text: String,
        isSticker: Boolean,
        colorArgb: Long = 0xFFFFFFFFL,
        positionIndex: Int = 1,
        animation: OverlayAnimation = OverlayAnimation.STATIC
    ) {
        addConfiguredOverlay(
            text = text,
            isSticker = isSticker,
            colorArgb = colorArgb,
            xFraction = 0.5f,
            yFraction = yFractionForPositionIndex(positionIndex),
            scale = 1f,
            rotationDegrees = 0f,
            fontStyleIndex = 0,
            hasBackground = !isSticker,
            backgroundArgb = 0xAA000000L,
            positionIndex = positionIndex,
            animation = animation
        )
    }

    fun addConfiguredOverlay(
        text: String,
        isSticker: Boolean,
        colorArgb: Long = 0xFFFFFFFFL,
        xFraction: Float = 0.5f,
        yFraction: Float = 0.5f,
        scale: Float = 1f,
        rotationDegrees: Float = 0f,
        fontStyleIndex: Int = 0,
        hasBackground: Boolean = !isSticker,
        backgroundArgb: Long = 0xAA000000L,
        positionIndex: Int = 1,
        animation: OverlayAnimation = OverlayAnimation.STATIC,
        startMs: Long = 0L,
        endMs: Long? = null
    ): String? {
        val clean = text.trim()
        if (clean.isBlank()) return null
        pushUndoSnapshot()
        val id = UUID.randomUUID().toString()
        _uiState.update { state ->
            val maxDur = state.totalTimelineDurationMs.coerceAtLeast(3000L)
            val safeStart = startMs.coerceIn(0L, (maxDur - 300L).coerceAtLeast(0L))
            val safeEnd = (endMs ?: maxDur).coerceIn(safeStart + 300L, maxDur)
            state.copy(
                overlays = state.overlays + OverlayItem(
                    id = id,
                    text = clean,
                    isSticker = isSticker,
                    colorArgb = colorArgb,
                    positionIndex = positionIndex,
                    animation = animation,
                    startMs = safeStart,
                    endMs = safeEnd,
                    xFraction = xFraction.coerceIn(0.08f, 0.92f),
                    yFraction = yFraction.coerceIn(0.08f, 0.92f),
                    scale = scale.coerceIn(0.45f, 2.5f),
                    rotationDegrees = rotationDegrees,
                    fontStyleIndex = fontStyleIndex,
                    hasBackground = hasBackground,
                    backgroundArgb = backgroundArgb
                )
            )
        }
        return id
    }

    fun updateOverlayTransform(
        id: String,
        xFraction: Float,
        yFraction: Float,
        scale: Float? = null,
        rotationDegrees: Float? = null
    ) {
        _uiState.update { state ->
            state.copy(
                overlays = state.overlays.map { item ->
                    if (item.id == id) {
                        item.copy(
                            xFraction = xFraction.coerceIn(0.08f, 0.92f),
                            yFraction = yFraction.coerceIn(0.08f, 0.92f),
                            scale = (scale ?: item.scale).coerceIn(0.45f, 2.5f),
                            rotationDegrees = rotationDegrees ?: item.rotationDegrees
                        )
                    } else item
                }
            )
        }
    }

    fun updateOverlayStyle(
        id: String,
        text: String? = null,
        colorArgb: Long? = null,
        fontStyleIndex: Int? = null,
        hasBackground: Boolean? = null,
        backgroundArgb: Long? = null
    ) {
        _uiState.update { state ->
            state.copy(
                overlays = state.overlays.map { item ->
                    if (item.id == id) {
                        val nextText = text?.trim()?.takeIf { it.isNotEmpty() } ?: item.text
                        item.copy(
                            text = nextText,
                            colorArgb = colorArgb ?: item.colorArgb,
                            fontStyleIndex = fontStyleIndex ?: item.fontStyleIndex,
                            hasBackground = hasBackground ?: item.hasBackground,
                            backgroundArgb = backgroundArgb ?: item.backgroundArgb
                        )
                    } else item
                }
            )
        }
    }

    fun updateOverlayTiming(id: String, startMs: Long, endMs: Long) {
        _uiState.update { state ->
            val maxDur = state.totalTimelineDurationMs.coerceAtLeast(1000L)
            val safeStart = startMs.coerceIn(0L, (maxDur - 300L).coerceAtLeast(0L))
            val safeEnd = endMs.coerceIn((safeStart + 300L).coerceAtMost(maxDur), maxDur)
            state.copy(
                overlays = state.overlays.map { item ->
                    if (item.id == id) item.copy(startMs = safeStart, endMs = safeEnd) else item
                }
            )
        }
    }

    fun cycleOverlayPosition(id: String) {
        pushUndoSnapshot()
        _uiState.update { state ->
            state.copy(
                overlays = state.overlays.map {
                    if (it.id == id) {
                        val nextPos = (it.positionIndex + 1) % 3
                        it.copy(
                            positionIndex = nextPos,
                            yFraction = yFractionForPositionIndex(nextPos)
                        )
                    } else it
                }
            )
        }
    }

    fun cycleOverlayAnimation(id: String) {
        pushUndoSnapshot()
        val anims = OverlayAnimation.entries
        _uiState.update { state ->
            state.copy(
                overlays = state.overlays.map { item ->
                    if (item.id == id) item.copy(animation = anims[(item.animation.ordinal + 1) % anims.size]) else item
                }
            )
        }
    }

    fun removeOverlay(id: String) {
        pushUndoSnapshot()
        _uiState.update { state -> state.copy(overlays = state.overlays.filterNot { it.id == id }) }
    }

    fun updateCaptionText(id: String, newText: String) = _uiState.update { state ->
        state.copy(captions = state.captions.map { if (it.id == id) it.copy(text = newText) else it })
    }

    fun removeCaption(id: String) {
        pushUndoSnapshot()
        _uiState.update { state -> state.copy(captions = state.captions.filterNot { it.id == id }) }
    }

    fun updateAudioMix(transform: (AudioMixState) -> AudioMixState) =
        _uiState.update { it.copy(audioMix = transform(it.audioMix)) }

    fun updateVoiceOverStartMs(startMs: Long) {
        _uiState.update { state ->
            val maxStart = (state.totalTimelineDurationMs - 500L).coerceAtLeast(0L)
            state.copy(
                audioMix = state.audioMix.copy(
                    voiceOverStartMs = startMs.coerceIn(0L, maxStart)
                )
            )
        }
    }

    fun setRecordingVoiceOver(recording: Boolean) =
        _uiState.update { it.copy(isRecordingVoiceOver = recording) }

    fun removeVoiceOver() {
        val currentPath = _uiState.value.audioMix.voiceOverPath
        if (!currentPath.isNullOrBlank()) {
            runCatching { java.io.File(currentPath).delete() }
        }
        _uiState.update {
            it.copy(
                audioMix = it.audioMix.copy(
                    voiceOverPath = null,
                    voiceOverStartMs = 0L,
                    voiceOverDurationMs = 0L
                )
            )
        }
    }

    fun updateCoverFrameMs(ms: Long) = _uiState.update { state ->
        state.copy(coverFrameMs = ms.coerceIn(0L, state.videoDurationMs))
    }

    // --- Draft Save / Recovery ---
    fun saveProjectDraft() {
        val s = _uiState.value
        val uriStr = s.selectedVideoUri?.toString() ?: return
        val dto = SavedProjectDraft(
            primaryUriString = uriStr,
            segments = s.segments.map {
                SavedSegmentDto(it.id, it.uriString, it.sourceDurationMs, it.trimStartMs, it.trimEndMs, it.speed, it.transitionAfter.name)
            },
            overlays = s.overlays.map {
                SavedOverlayDto(
                    id = it.id,
                    text = it.text,
                    isSticker = it.isSticker,
                    colorArgb = it.colorArgb,
                    positionIndex = it.positionIndex,
                    animationName = it.animation.name,
                    startMs = it.startMs,
                    endMs = it.endMs,
                    xFraction = it.xFraction,
                    yFraction = it.yFraction,
                    scale = it.scale,
                    rotationDegrees = it.rotationDegrees,
                    fontStyleIndex = it.fontStyleIndex,
                    hasBackground = it.hasBackground,
                    backgroundArgb = it.backgroundArgb
                )
            },
            captions = s.captions.map { SavedCaptionDto(it.id, it.startMs, it.endMs, it.text) },
            selectedFilter = s.selectedFilter,
            filterIntensity = s.filterIntensity,
            brightness = s.colorCorrection.brightness,
            contrast = s.colorCorrection.contrast,
            saturation = s.colorCorrection.saturation,
            warmth = s.colorCorrection.warmth,
            speedMultiplier = s.speedMultiplier,
            reversePlayback = s.reversePlayback,
            rotationDegrees = s.rotationDegrees,
            aspectRatioMode = s.aspectRatioMode,
            zoomScale = s.zoomScale,
            title = s.title,
            caption = s.caption,
            savedAtEpochMs = System.currentTimeMillis()
        )
        viewModelScope.launch {
            runCatching { repository.saveStudioDraftJson(json.encodeToString(dto)) }
            _uiState.update { it.copy(hasRecoverableDraft = true, draftSavedNotice = "Draft saved locally") }
        }
    }

    fun recoverSavedDraft() {
        viewModelScope.launch {
            val raw = runCatching { repository.getSavedStudioDraftJson() }.getOrNull() ?: return@launch
            val dto = runCatching { json.decodeFromString<SavedProjectDraft>(raw) }.getOrNull() ?: return@launch
            val restoredSegments = dto.segments.map { seg ->
                VideoSegment(
                    id = seg.id,
                    uriString = seg.uriString,
                    sourceDurationMs = seg.sourceDurationMs,
                    trimStartMs = seg.trimStartMs,
                    trimEndMs = seg.trimEndMs,
                    speed = seg.speed,
                    transitionAfter = VideoTransition.entries.firstOrNull { it.name == seg.transitionName } ?: VideoTransition.CUT
                )
            }.ifEmpty { listOf(VideoSegment(uriString = dto.primaryUriString, sourceDurationMs = 30_000L)) }
            val restoredOverlays = dto.overlays.map { ov ->
                OverlayItem(
                    id = ov.id,
                    text = ov.text,
                    isSticker = ov.isSticker,
                    colorArgb = ov.colorArgb,
                    positionIndex = ov.positionIndex,
                    animation = OverlayAnimation.entries.firstOrNull { it.name == ov.animationName } ?: OverlayAnimation.STATIC,
                    startMs = ov.startMs,
                    endMs = ov.endMs,
                    xFraction = ov.xFraction,
                    yFraction = ov.yFraction,
                    scale = ov.scale,
                    rotationDegrees = ov.rotationDegrees,
                    fontStyleIndex = ov.fontStyleIndex,
                    hasBackground = ov.hasBackground,
                    backgroundArgb = ov.backgroundArgb
                )
            }
            val restoredCaptions = dto.captions.map { AiCaptionCue(it.id, it.startMs, it.endMs, it.text) }
            val first = restoredSegments.first()
            _uiState.update {
                it.copy(
                    step = CreateStep.EDIT_MEDIA,
                    selectedVideoUri = Uri.parse(dto.primaryUriString),
                    segments = restoredSegments,
                    selectedSegmentIndex = 0,
                    videoDurationMs = first.sourceDurationMs,
                    trimStartMs = first.trimStartMs,
                    trimEndMs = first.trimEndMs,
                    overlays = restoredOverlays,
                    captions = restoredCaptions,
                    selectedFilter = dto.selectedFilter,
                    filterIntensity = dto.filterIntensity,
                    colorCorrection = ColorCorrectionState(dto.brightness, dto.contrast, dto.saturation, 0.25f, dto.warmth),
                    speedMultiplier = dto.speedMultiplier,
                    reversePlayback = dto.reversePlayback,
                    rotationDegrees = dto.rotationDegrees,
                    aspectRatioMode = dto.aspectRatioMode,
                    zoomScale = dto.zoomScale,
                    title = dto.title,
                    caption = dto.caption,
                    hasRecoverableDraft = true,
                    draftSavedNotice = "Draft restored"
                )
            }
        }
    }

    fun clearDraftNotice() = _uiState.update { it.copy(draftSavedNotice = null) }

    // --- AI-Powered Effects ---
    fun runAiEffect(contentResolver: ContentResolver, effectType: AiEffectType, stylePrompt: String = "") {
        val state = _uiState.value
        val uri = state.selectedVideoUri ?: return
        if (state.isProcessingAi) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessingAi = true,
                    aiProgress = 0.08f,
                    aiProgressLabel = "Starting ${effectType.title}...",
                    aiError = null,
                    lastAiEffectType = effectType
                )
            }
            val res = aiRepository.processVideoAiEffect(
                contentResolver = contentResolver,
                videoUri = uri,
                durationMs = state.totalTimelineDurationMs,
                effectType = effectType,
                stylePrompt = stylePrompt,
                onProgress = { pct, label ->
                    _uiState.update { it.copy(aiProgress = pct, aiProgressLabel = label) }
                }
            )
            res.fold(
                onSuccess = { out ->
                    _uiState.update { it.copy(isProcessingAi = false, aiProgress = 1f, aiOutput = out, aiError = null) }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(isProcessingAi = false, aiError = err.message ?: "AI job failed. Retry.") }
                }
            )
        }
    }

    fun applyAiOutputToStudio() {
        val out = _uiState.value.aiOutput ?: return
        pushUndoSnapshot()
        _uiState.update { state ->
            var next = state
            out.recommendedFilter?.let { next = next.copy(selectedFilter = it, filterIntensity = 0.9f) }
            if (out.generatedCaptions.isNotEmpty()) {
                next = next.copy(captions = out.generatedCaptions)
            }
            out.recommendedTemplate?.let { tpl ->
                val tr = VideoTransition.entries.firstOrNull { it.label.equals(tpl.transitionName, true) } ?: VideoTransition.CROSSFADE
                next = next.copy(
                    selectedFilter = tpl.filterName,
                    speedMultiplier = tpl.speedMultiplier,
                    segments = next.segments.map { it.copy(transitionAfter = tr, speed = tpl.speedMultiplier) },
                    overlays = next.overlays + OverlayItem(text = tpl.titleOverlay, animation = OverlayAnimation.POP, positionIndex = 0)
                )
            }
            if (out.detectedSceneTimestampsMs.isNotEmpty() && next.segments.size == 1) {
                val base = next.segments.first()
                val cuts = out.detectedSceneTimestampsMs.filter { it > base.trimStartMs + 500L && it < base.trimEndMs - 500L }.sorted()
                if (cuts.isNotEmpty()) {
                    val splitSegs = mutableListOf<VideoSegment>()
                    var prev = base.trimStartMs
                    cuts.forEach { cut ->
                        splitSegs.add(base.copy(id = UUID.randomUUID().toString(), trimStartMs = prev, trimEndMs = cut))
                        prev = cut
                    }
                    splitSegs.add(base.copy(id = UUID.randomUUID().toString(), trimStartMs = prev, trimEndMs = base.trimEndMs))
                    next = next.copy(segments = splitSegs, selectedSegmentIndex = 0)
                }
            }
            next.copy(draftSavedNotice = "${out.effectType.title} applied to timeline")
        }
    }

    fun clearAiError() = _uiState.update { it.copy(aiError = null) }

    // --- Navigation & Publish ---
    fun backToCapture() = _uiState.update { it.copy(step = CreateStep.CAPTURE, uploadError = null) }
    fun resumeDraftEdit() = _uiState.update { state ->
        if (state.selectedVideoUri != null) state.copy(step = CreateStep.EDIT_MEDIA, uploadError = null) else state
    }

    fun discardDraftMedia() {
        undoStack.clear()
        redoStack.clear()
        viewModelScope.launch { runCatching { repository.clearSavedStudioDraft() } }
        _uiState.update {
            it.copy(
                step = CreateStep.CAPTURE,
                selectedVideoUri = null,
                segments = emptyList(),
                overlays = emptyList(),
                captions = emptyList(),
                coverFrameMs = 0L,
                hasRecoverableDraft = false,
                canUndo = false,
                canRedo = false,
                uploadError = null,
                uploadProgress = 0f,
                uploadStatusText = "",
                pendingUploadKey = null,
                cachedExportUri = null,
                uploadedVideoUrl = null,
                uploadedThumbUrl = null,
                uploadedR2ObjectKey = null,
                uploadedThumbR2ObjectKey = null
            )
        }
    }

    fun proceedToPublish() = _uiState.update { state ->
        if (state.selectedVideoUri != null) state.copy(step = CreateStep.PUBLISH_MEDIA, uploadError = null) else state
    }

    fun backToEdit() = _uiState.update { state ->
        if (state.selectedVideoUri != null) {
            state.copy(
                step = CreateStep.EDIT_MEDIA,
                uploadError = null,
                uploadProgress = 0f,
                uploadStatusText = "",
                pendingUploadKey = null,
                cachedExportUri = null,
                uploadedVideoUrl = null,
                uploadedThumbUrl = null,
                uploadedR2ObjectKey = null,
                uploadedThumbR2ObjectKey = null
            )
        } else {
            state.copy(step = CreateStep.CAPTURE)
        }
    }

    fun updateTitle(v: String) = _uiState.update { it.copy(title = v, uploadError = null) }
    fun updateCaption(v: String) = _uiState.update { it.copy(caption = v, uploadError = null) }
    fun appendHashtag(tag: String) {
        val normalized = if (tag.startsWith("#")) tag else "#$tag"
        _uiState.update { state ->
            if (state.caption.contains(normalized, ignoreCase = true)) state.copy(uploadError = null)
            else {
                val sp = if (state.caption.isBlank() || state.caption.endsWith(" ")) "$normalized " else " $normalized "
                state.copy(caption = state.caption + sp, uploadError = null)
            }
        }
    }

    fun updateLocation(v: String) = _uiState.update { it.copy(location = v, uploadError = null) }
    fun updateCategory(v: String) = _uiState.update { it.copy(category = v, uploadError = null) }
    fun updatePrivacy(v: String) = _uiState.update { it.copy(privacy = v, uploadError = null) }

    fun publish(context: Context, onCompleted: (VideoItem) -> Unit) {
        val state = _uiState.value
        val uri = state.selectedVideoUri ?: return
        if (state.isUploading || state.isExporting) return

        val stableUploadKey = state.pendingUploadKey ?: UUID.randomUUID().toString()
        val hasCachedExport = state.cachedExportUri != null
        _uiState.update {
            it.copy(
                pendingUploadKey = stableUploadKey,
                isCheckingSafety = false,
                isExporting = !hasCachedExport,
                isUploading = hasCachedExport,
                exportProgress = if (hasCachedExport) it.exportProgress else 0.02f,
                uploadProgress = if (hasCachedExport) 0.05f else 0f,
                uploadError = null,
                uploadStatusText = if (!hasCachedExport) "Preparing video..." else "Starting upload..."
            )
        }

        viewModelScope.launch {
            val contentResolver = context.contentResolver
            val overlaySummary = (state.overlays.map { it.text } + state.captions.map { it.text })
                .filter { it.isNotBlank() }
                .joinToString(" | ")

            val verifiedSource = if (state.cachedExportUri == null) {
                val srcCheck = VideoFileValidator.verifyVideoReadyForUpload(
                    contentResolver = contentResolver,
                    videoUri = uri,
                    expectAudio = false
                )
                if (srcCheck.isFailure) {
                    _uiState.update {
                        it.copy(
                            isCheckingSafety = false,
                            isExporting = false,
                            isUploading = false,
                            uploadStatusText = "",
                            uploadError = srcCheck.exceptionOrNull()?.message
                                ?: "Selected video file is incomplete or unreadable."
                        )
                    }
                    return@launch
                }
                srcCheck.getOrNull()
            } else null

            val resolvedSegments = if (
                verifiedSource != null &&
                state.segments.size == 1 &&
                state.segments.first().trimStartMs == 0L &&
                state.segments.first().trimEndMs >= state.segments.first().sourceDurationMs - 250L &&
                kotlin.math.abs(verifiedSource.durationMs - state.segments.first().sourceDurationMs) > 400L
            ) {
                val fixedDur = verifiedSource.durationMs
                listOf(
                    state.segments.first().copy(
                        sourceDurationMs = fixedDur,
                        trimStartMs = 0L,
                        trimEndMs = fixedDur
                    )
                )
            } else {
                state.segments
            }

            val exportedUri = state.cachedExportUri ?: run {
                _uiState.update {
                    it.copy(
                        isCheckingSafety = false,
                        isExporting = true,
                        exportProgress = 0.05f,
                        uploadStatusText = "Compressing & preparing video..."
                    )
                }
                val effectiveOriginalVolume = state.audioMix.originalVolume.coerceIn(0f, 1f)
                val exportReq = VideoExportRequest(
                    primaryUri = uri,
                    segments = resolvedSegments.map {
                        VideoSegmentExportSpec(
                            uri = Uri.parse(it.uriString),
                            trimStartMs = it.trimStartMs,
                            trimEndMs = it.trimEndMs,
                            speed = it.speed,
                            volume = effectiveOriginalVolume,
                            muteAudio = effectiveOriginalVolume <= 0.02f,
                            sourceDurationMs = it.sourceDurationMs
                        )
                    },
                    filterName = state.effectivePostCaptureFilterName,
                    filterIntensity = state.filterIntensity,
                    effectShaderCode = state.effectivePostCaptureEffect?.shaderCode
                        ?: com.example.core.camera.EffectShaderCode.NONE,
                    effectIntensity = state.effectIntensity,
                    brightness = state.colorCorrection.brightness,
                    contrast = state.colorCorrection.contrast,
                    saturation = state.colorCorrection.saturation,
                    warmth = state.colorCorrection.warmth,
                    rotationDegrees = state.rotationDegrees,
                    aspectRatioMode = state.aspectRatioMode,
                    reversePlayback = state.reversePlayback,
                    pipUri = state.pipVideoUri,
                    voiceOverPath = state.audioMix.voiceOverPath,
                    voiceOverVolume = state.audioMix.voiceOverVolume,
                    voiceOverStartMs = state.audioMix.voiceOverStartMs,
                    musicUri = state.selectedSound?.audioUrl?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
                    musicTrimStartMs = state.soundTrimStartMs,
                    musicTrimEndMs = state.soundTrimEndMs,
                    musicVolume = state.audioMix.musicVolume,
                    overlays = state.overlays,
                    captions = state.captions,
                    sourceMetadata = verifiedSource,
                    compressionConfig = VideoCompressionConfig()
                )
                val exportResult = VideoExportEngine.exportVideo(context, exportReq) { p ->
                    _uiState.update { it.copy(exportProgress = p) }
                }
                if (exportResult.isFailure) {
                    val err = exportResult.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            isUploading = false,
                            uploadStatusText = "",
                            uploadError = err?.message ?: "Unable to prepare video audio track. Please try again."
                        )
                    }
                    return@launch
                }
                exportResult.getOrThrow()
            }

            val verifiedExportRes = VideoFileValidator.verifyVideoReadyForUpload(
                contentResolver = contentResolver,
                videoUri = exportedUri,
                expectAudio = false,
                maxFileSizeBytes = VideoUploadPolicy.DEFAULT_MAX_UPLOAD_FILE_BYTES
            )
            if (verifiedExportRes.isFailure) {
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        isCheckingSafety = false,
                        isUploading = false,
                        uploadStatusText = "",
                        uploadError = verifiedExportRes.exceptionOrNull()?.message
                            ?: "Finalized video verification failed. Please try again."
                    )
                }
                return@launch
            }
            val verifiedExport = verifiedExportRes.getOrThrow()
            val exportRewrappedToNewFile = exportedUri != uri
            val publishDurationMs: Long
            val publishTrimStartMs: Long
            val publishTrimEndMs: Long
            if (exportRewrappedToNewFile) {
                // Exported file already has edits/trims baked in: expose complete exported clip
                publishTrimStartMs = 0L
                publishTrimEndMs = verifiedExport.durationMs
                publishDurationMs = verifiedExport.durationMs
            } else {
                val singleSeg = resolvedSegments.singleOrNull()
                val isUntrimmedDirect = singleSeg == null ||
                    (singleSeg.trimStartMs == 0L && singleSeg.trimEndMs >= singleSeg.sourceDurationMs - 250L)
                if (isUntrimmedDirect) {
                    publishTrimStartMs = 0L
                    publishTrimEndMs = verifiedExport.durationMs
                    publishDurationMs = verifiedExport.durationMs
                } else {
                    publishTrimStartMs = singleSeg!!.trimStartMs.coerceIn(0L, verifiedExport.durationMs)
                    publishTrimEndMs = singleSeg.trimEndMs.coerceIn(publishTrimStartMs, verifiedExport.durationMs)
                    publishDurationMs = (publishTrimEndMs - publishTrimStartMs).coerceAtLeast(1L)
                }
            }

            _uiState.update {
                it.copy(
                    cachedExportUri = exportedUri,
                    isExporting = false,
                    isCheckingSafety = false,
                    isUploading = true,
                    uploadProgress = 0.05f,
                    uploadStatusText = "Starting upload..."
                )
            }
            val latestUrls = _uiState.value
            val publishFilterName = if (exportRewrappedToNewFile) {
                "Original"
            } else {
                state.effectivePostCaptureFilterName
            }
            val contentHash = withContext(Dispatchers.IO) {
                VideoFileValidator.computeSha256Hex(contentResolver, exportedUri)
            }
            val result = repository.publishVideo(
                contentResolver = contentResolver,
                videoUri = exportedUri,
                title = state.title,
                caption = state.caption,
                category = state.category,
                location = state.location,
                privacy = state.privacy,
                sound = state.selectedSound,
                filterName = publishFilterName,
                trimStartMs = publishTrimStartMs,
                trimEndMs = publishTrimEndMs,
                durationMs = publishDurationMs,
                isPhoto = false,
                coverFrameMs = state.coverFrameMs,
                overlayText = overlaySummary,
                uploadKey = stableUploadKey,
                contentHash = contentHash,
                existingVideoUrl = latestUrls.uploadedVideoUrl,
                existingThumbUrl = latestUrls.uploadedThumbUrl,
                existingR2ObjectKey = latestUrls.uploadedR2ObjectKey,
                existingThumbR2ObjectKey = latestUrls.uploadedThumbR2ObjectKey,
                onStageUrlsResolved = { vidUrl, thumbUrl ->
                    _uiState.update {
                        it.copy(
                            uploadedVideoUrl = vidUrl.ifBlank { it.uploadedVideoUrl },
                            uploadedThumbUrl = thumbUrl.ifBlank { it.uploadedThumbUrl }
                        )
                    }
                },
                onR2ObjectKeyResolved = { r2Key ->
                    _uiState.update {
                        it.copy(uploadedR2ObjectKey = r2Key.ifBlank { it.uploadedR2ObjectKey })
                    }
                },
                onThumbR2ObjectKeyResolved = { thumbKey ->
                    _uiState.update {
                        it.copy(uploadedThumbR2ObjectKey = thumbKey.ifBlank { it.uploadedThumbR2ObjectKey })
                    }
                },
                onStatusUpdate = { status ->
                    _uiState.update { it.copy(uploadStatusText = status) }
                },
                onProgress = { pct -> _uiState.update { it.copy(uploadProgress = pct) } }
            )
            result.fold(
                onSuccess = { publishedVideo ->
                    runCatching { repository.clearSavedStudioDraft() }
                    undoStack.clear()
                    redoStack.clear()
                    _uiState.update {
                        CreateUiState(
                            availableSounds = it.availableSounds,
                            favoriteFilterIds = it.favoriteFilterIds,
                            downloadedFilterIds = it.downloadedFilterIds,
                            uploadSuccess = true
                        )
                    }
                    onCompleted(publishedVideo)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isUploading = false,
                            uploadStatusText = "",
                            uploadError = err.message ?: "Upload failed. Check your connection and tap Retry."
                        )
                    }
                }
            )
        }
    }

    fun resetSuccess() = _uiState.update { it.copy(uploadSuccess = false, uploadError = null) }
}
