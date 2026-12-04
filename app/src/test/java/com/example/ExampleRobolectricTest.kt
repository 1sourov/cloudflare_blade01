package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppPreferences
import com.example.data.model.VideoItem
import com.example.data.remote.SupabaseClient
import com.example.data.repository.BladeRepository
import com.example.ui.components.ExpandableVideoCaption
import com.example.ui.components.ExpandableVideoTitle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun sampleVideo(
    id: String,
    category: String = "All",
    title: String = id,
    caption: String = "",
    hashtags: List<String> = emptyList(),
    userId: String = "creator_$id",
    likes: Int = 0,
    views: Int = 0
  ) = VideoItem(
    id = id,
    userId = userId,
    videoUrl = "https://cdn.example.com/$id.mp4",
    title = title,
    caption = caption,
    category = category,
    hashtags = hashtags,
    likesCount = likes,
    viewsCount = views
  )

  @Test
  fun `read string from context and verify CameraMlAnalyzer defers heavy work safely`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Blade", appName)

    var faceUpdated = false
    val analyzer = com.example.core.camera.CameraMlAnalyzer(
      isFrontCameraProvider = { true },
      isPreviewStreamingProvider = { false },
      needsFaceTrackingProvider = { true },
      needsSegmentationProvider = { false },
      onFaceUpdated = { faceUpdated = true },
      onLumaUpdated = {},
      onMaskUpdated = {}
    )
    analyzer.close()
    assertEquals(false, faceUpdated)
  }

  @Test
  fun `watch time and interactions prioritize same and similar categories next`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    val cricketWatched = sampleVideo(
      id = "v_cricket_1",
      category = "Cricket",
      title = "Match highlights",
      userId = "u_c1"
    )
    // Simulate long watch + like + comment + share on Cricket
    repo.recordWatchSignal(cricketWatched, weight = 14) // deep watch time
    repo.recordWatchSignal(cricketWatched, weight = 6)  // like
    repo.recordWatchSignal(cricketWatched, weight = 7)  // comment
    repo.recordWatchSignal(cricketWatched, weight = 8)  // share

    val unseenFoodHighViews = sampleVideo("v_food", category = "Food", views = 9000, likes = 800)
    val unseenCricket = sampleVideo("v_cricket_2", category = "Cricket", views = 5, likes = 0)
    val unseenInferredMusic = sampleVideo("v_music", category = "All", title = "Guitar cover #music", views = 10)
    val unseenGamingRelated = sampleVideo("v_gaming", category = "Gaming", views = 10)

    val ranked = repo.rankUpcomingVideos(
      videos = listOf(unseenFoodHighViews, unseenInferredMusic, unseenGamingRelated, unseenCricket),
      forYou = true
    )

    // Matching Cricket video ranks first, and Cricket-related Gaming beats unrelated lower-affinity clips
    assertEquals("v_cricket_2", ranked.first().id)
    assertTrue(ranked.indexOfFirst { it.id == "v_gaming" } < ranked.indexOfFirst { it.id == "v_music" })
  }

  @Test
  fun `reloading For You shows new videos then cycles older videos one by one without repeating top`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    val catalog = listOf(
      sampleVideo("v1", category = "Comedy", views = 5000, likes = 300),
      sampleVideo("v2", category = "Music", views = 20, likes = 2),
      sampleVideo("v3", category = "Tech", views = 10, likes = 1)
    )

    val topIds = mutableListOf<String>()
    var previousTop: VideoItem? = null

    repeat(6) { step ->
      val reloadState = if (step == 0) {
        repo.getFeedReloadState()
      } else {
        repo.updateFeedReloadState(
          forYou = true,
          newlySurfacedIds = listOfNotNull(previousTop?.id),
          incrementCycle = true,
          nextOffset = 0
        )
      }
      val ranked = repo.rankVideosWithSignals(
        videos = catalog,
        forYou = true,
        followingIds = emptySet(),
        affinity = prefs.getWatchAffinity(),
        demoteIds = reloadState.lastBatchIds.toSet(),
        reloadCycle = reloadState.reloadCycle,
        currentSeq = reloadState.surfacedSeq
      )
      val currentTop = ranked.first()
      previousTop?.let { prev ->
        assertNotEquals("Reload step $step should not repeat top video ${prev.id}", prev.id, currentTop.id)
      }
      topIds.add(currentTop.id)
      prefs.markVideoSeen(currentTop.id)
      previousTop = currentTop
    }

    // All 3 videos must appear across the first 3 reloads (unseen first), then rotate older ones
    assertEquals(setOf("v1", "v2", "v3"), topIds.take(3).toSet())
    assertEquals(setOf("v1", "v2", "v3"), topIds.drop(3).toSet())
  }

  @Test
  fun `createViewModel manages video-only modes front camera bright beauty AR filters timeline undo redo and draft recovery`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val vm = com.example.ui.viewmodel.CreateViewModel(repo)

    // Strictly video-only modes (3m, 60s, 15s) and front camera active by default
    assertEquals(3, com.example.ui.viewmodel.CaptureMode.entries.size)
    assertTrue(vm.uiState.value.useFrontCamera)
    assertTrue(vm.uiState.value.beauty.enabled)
    assertTrue(vm.uiState.value.beautyBrightness > 0f)

    vm.setCaptureMode(com.example.ui.viewmodel.CaptureMode.M3)
    assertEquals(180, vm.uiState.value.captureMode.maxDurationSec)
    vm.setCaptureMode(com.example.ui.viewmodel.CaptureMode.S15)
    assertEquals(15, vm.uiState.value.captureMode.maxDurationSec)

    // 29-filter catalog, favorites, intensity, beauty, AR face, green screen
    assertTrue(vm.filterPresets.size >= 29)
    vm.updateFilter("Golden Hour")
    vm.updateFilterIntensity(0.75f)
    assertEquals("Golden Hour", vm.uiState.value.selectedFilter)
    assertEquals(0.75f, vm.uiState.value.filterIntensity)
    val cm = com.example.core.camera.VideoFilterCatalog.computeColorMatrix("Golden Hour", filterIntensity = 0.75f, autoLowLightLift = 0.2f)
    assertEquals(20, cm.array.size)

    assertTrue("sunset" in vm.uiState.value.favoriteFilterIds)
    vm.toggleFavoriteFilter("warm")
    assertTrue("warm" in vm.uiState.value.favoriteFilterIds)
    vm.toggleFavoriteFilter("warm")
    assertFalse("warm" in vm.uiState.value.favoriteFilterIds)

    vm.updateBeauty { it.copy(skinSmoothing = 0.9f, lipstickIntensity = 0.6f, enabled = false) }
    assertEquals(0f, vm.uiState.value.beauty.activeFactor)
    vm.updateBeauty { it.copy(enabled = true) }
    assertTrue(vm.uiState.value.beauty.activeFactor > 0f)
    assertTrue(vm.uiState.value.beautyShaderOverride)

    // Selecting Normal normalizes to Original and clears manual beauty shader override
    vm.updateFilter("Normal")
    assertEquals("Original", vm.uiState.value.selectedFilter)
    assertEquals(false, vm.uiState.value.beautyShaderOverride)

    // Camera recording bakes active filter into video (avoiding double-filtering in editor)
    vm.updateFilter("Sunset")
    vm.onVideoSelected(android.net.Uri.parse("file:///tmp/recorded.mp4"), 4000L, bakedFilterInCapture = true)
    assertEquals("Sunset", vm.uiState.value.capturedBakedFilterName)
    assertEquals("Original", vm.uiState.value.effectivePostCaptureFilterName)

    // Gallery pick does NOT pre-bake camera filter so editor applies selectedFilter cleanly
    vm.onVideoSelected(android.net.Uri.parse("file:///tmp/gallery.mp4"), 5000L, bakedFilterInCapture = false)
    assertEquals(null, vm.uiState.value.capturedBakedFilterName)
    assertEquals("Sunset", vm.uiState.value.effectivePostCaptureFilterName)

    vm.setSpeedMultiplier(0.3f)
    assertEquals(0.3f, vm.uiState.value.speedMultiplier)
    vm.setTimerSeconds(10)
    assertEquals(10, vm.uiState.value.timerSeconds)

    // Camera defaults keep ML Kit landmarks OFF until AR/makeup is enabled, preventing camera lag
    assertEquals(false, com.example.core.camera.BeautySettings().needsFaceLandmarks)
    assertEquals(true, vm.uiState.value.beauty.needsFaceLandmarks)

    // Audio format validation & trim clamping for MP3/M4A/AAC/WAV
    assertTrue(com.example.core.camera.AudioImportManager.isSupportedAudio("audio/mpeg", "song.mp3"))
    assertTrue(com.example.core.camera.AudioImportManager.isSupportedAudio(null, "beat.m4a"))
    assertTrue(com.example.core.camera.AudioImportManager.isSupportedAudio("audio/wav", "clip.wav"))
    assertEquals(false, com.example.core.camera.AudioImportManager.isSupportedAudio("image/jpeg", "photo.jpg"))

    val customSong = com.example.data.model.SoundItem(
      id = "local_song",
      title = "Summer Beat",
      artist = "Phone Storage",
      audioUrl = "file:///tmp/summer.mp3",
      durationSeconds = 90
    )
    vm.selectSound(customSong, fullDurationMs = 90_000L, isLocalDevice = true)
    assertTrue(vm.uiState.value.isDeviceAudio)
    assertEquals(90_000L, vm.uiState.value.selectedSoundDurationMs)
    vm.updateSoundTrimRange(12_000L, 42_000L)
    assertEquals(12_000L, vm.uiState.value.soundTrimStartMs)
    assertEquals(42_000L, vm.uiState.value.soundTrimEndMs)
    vm.removeSelectedSound()
    assertEquals(null, vm.uiState.value.selectedSound)
    assertEquals(false, vm.uiState.value.isDeviceAudio)

    vm.setArEffect(com.example.core.camera.ArEffectType.CAT_EARS)
    assertEquals(com.example.core.camera.ArEffectType.CAT_EARS, vm.uiState.value.arEffect)

    // Separate Effects catalog: 45 Motion + 34 Visual + 11 Face AR = 90 effects with speed & intensity sync
    assertEquals(90, vm.effectsCatalog.size)
    assertEquals(listOf("Motion", "Visual", "Face AR"), vm.effectCategories)
    vm.setEffectDomain(com.example.core.camera.EffectDomain.VISUAL)
    assertEquals(com.example.core.camera.EffectDomain.VISUAL, vm.uiState.value.selectedEffectDomain)
    vm.updateEffectIntensity(0.7f)
    assertEquals(0.7f, vm.uiState.value.effectIntensity, 0.001f)
    val slowMotion = vm.effectsCatalog.first { it.name == "Slow Motion" }
    vm.selectEffect(slowMotion)
    assertEquals("Slow Motion", vm.uiState.value.selectedEffect?.name)
    assertEquals(0.5f, vm.uiState.value.speedMultiplier)
    vm.selectEffect(null)
    assertEquals(null, vm.uiState.value.selectedEffect)
    assertEquals(1f, vm.uiState.value.speedMultiplier)

    val preset = vm.greenScreenPresets.first()
    vm.setGreenScreenPreset(preset)
    assertEquals(preset.id, vm.uiState.value.greenScreenPreset?.id)
    assertTrue(vm.uiState.value.greenScreenEnabled)
    vm.clearGreenScreen()
    assertEquals(null, vm.uiState.value.greenScreenPreset)

    // Timeline split, merge, transform, undo/redo, and draft save/recovery
    val testUri = android.net.Uri.parse("file:///tmp/test_blade.mp4")
    vm.onVideoSelected(testUri, 20_000L)
    assertEquals(com.example.ui.viewmodel.CreateStep.EDIT_MEDIA, vm.uiState.value.step)
    assertEquals(1, vm.uiState.value.segments.size)

    vm.updatePlayheadMs(10_000L)
    vm.splitSegmentAtPlayhead()
    assertEquals(2, vm.uiState.value.segments.size)
    assertTrue(vm.uiState.value.canUndo)

    vm.undo()
    assertEquals(1, vm.uiState.value.segments.size)
    assertTrue(vm.uiState.value.canRedo)

    vm.redo()
    assertEquals(2, vm.uiState.value.segments.size)

    vm.mergeVideoSegment(android.net.Uri.parse("file:///tmp/second.mp4"), 10_000L)
    assertEquals(3, vm.uiState.value.segments.size)

    vm.rotate90Degrees()
    vm.setAspectRatioMode("1:1")
    vm.toggleReversePlayback()
    assertEquals(90, vm.uiState.value.rotationDegrees)
    assertEquals("1:1", vm.uiState.value.aspectRatioMode)
    assertTrue(vm.uiState.value.reversePlayback)

    vm.addOverlay("Hello Blade", isSticker = false, animation = com.example.ui.viewmodel.OverlayAnimation.POP)
    vm.updateTitle("My Clip")
    vm.appendHashtag("dhaka")
    vm.saveProjectDraft()

    // Draft preservation across Edit -> Publish -> Edit -> Camera -> Resume Draft
    vm.proceedToPublish()
    assertEquals(com.example.ui.viewmodel.CreateStep.PUBLISH_MEDIA, vm.uiState.value.step)
    vm.backToEdit()
    assertEquals(com.example.ui.viewmodel.CreateStep.EDIT_MEDIA, vm.uiState.value.step)
    vm.backToCapture()
    assertEquals(com.example.ui.viewmodel.CreateStep.CAPTURE, vm.uiState.value.step)
    assertTrue(vm.uiState.value.hasDraftMedia)
    assertEquals("My Clip", vm.uiState.value.title)
    assertTrue(vm.uiState.value.caption.contains("#dhaka"))
    assertEquals(1, vm.uiState.value.overlays.size)
    vm.resumeDraftEdit()
    assertEquals(com.example.ui.viewmodel.CreateStep.EDIT_MEDIA, vm.uiState.value.step)

    // AI repository gracefully reports failure when unreadable video URI is supplied
    val aiRepo = com.example.data.ai.LocalSampleAiEffectsRepository()
    val aiFail = aiRepo.processVideoAiEffect(
      contentResolver = context.contentResolver,
      videoUri = android.net.Uri.parse("file:///non_existent_clip.mp4"),
      durationMs = 10_000L,
      effectType = com.example.data.ai.AiEffectType.ANIME_CARTOON,
      stylePrompt = "cyber",
      onProgress = { _, _ -> }
    )
    assertTrue(aiFail.isFailure)
  }

  @Test
  fun `inboxViewModel mergeMessages deduplicates clientIds preserves local preview and updates read ticks`() {
    val optimisticImg = com.example.data.model.MessageItem(
      id = "local_cid_img",
      conversationId = "c1",
      senderId = "u1",
      clientId = "cid_img",
      messageType = "image",
      mediaUrl = "content://picker/photo.jpg",
      status = "sending",
      createdAt = "2026-11-19T10:00:00Z",
      localPreviewUri = "content://picker/photo.jpg"
    )
    val failedText = com.example.data.model.MessageItem(
      id = "local_cid_fail",
      conversationId = "c1",
      senderId = "u1",
      clientId = "cid_fail",
      content = "Retry me",
      status = "failed",
      createdAt = "2026-11-19T10:00:05Z"
    )

    val serverInserted = com.example.data.model.MessageItem(
      id = "srv_1",
      conversationId = "c1",
      senderId = "u1",
      clientId = "cid_img",
      messageType = "image",
      mediaUrl = "https://cdn.example.com/photo.jpg",
      status = "sent",
      createdAt = "2026-11-19T10:00:01Z"
    )
    val duplicateServer = serverInserted.copy()

    val mergedAfterSend = com.example.ui.viewmodel.InboxViewModel.mergeMessages(
      current = listOf(optimisticImg, failedText),
      incoming = listOf(serverInserted, duplicateServer)
    )
    // Duplicate client_id & duplicate server row collapsed cleanly; failed message stays queued at bottom
    assertEquals(2, mergedAfterSend.size)
    assertEquals("srv_1", mergedAfterSend[0].id)
    assertEquals("sent", mergedAfterSend[0].resolvedStatus)
    assertEquals("content://picker/photo.jpg", mergedAfterSend[0].localPreviewUri)
    assertEquals("local_cid_fail", mergedAfterSend[1].id)

    // Realtime UPDATE turns Single Tick -> Double Tick -> Read Tick without duplication
    val deliveredUpdate = serverInserted.copy(
      status = "delivered",
      deliveredAt = "2026-11-19T10:00:02Z"
    )
    val readUpdate = deliveredUpdate.copy(
      status = "read",
      isRead = true,
      readAt = "2026-11-19T10:00:03Z"
    )
    val mergedAfterRead = com.example.ui.viewmodel.InboxViewModel.mergeMessages(
      current = mergedAfterSend,
      incoming = listOf(deliveredUpdate, readUpdate)
    )
    assertEquals(2, mergedAfterRead.size)
    assertEquals("read", mergedAfterRead[0].resolvedStatus)

    // Stale poll returning older "delivered" state must never downgrade a "read" tick
    val mergedAfterStalePoll = com.example.ui.viewmodel.InboxViewModel.mergeMessages(
      current = mergedAfterRead,
      incoming = listOf(deliveredUpdate)
    )
    assertEquals(2, mergedAfterStalePoll.size)
    assertEquals("read", mergedAfterStalePoll[0].resolvedStatus)
  }

  @Test
  fun `inboxViewModel mergeMessages coalesces legacy DB realtime row without clientId when send returns`() {
    val optimistic = com.example.data.model.MessageItem(
      id = "local_cid_legacy",
      conversationId = "c1",
      senderId = "u1",
      clientId = "cid_legacy",
      content = "Legacy hello",
      status = "sending",
      createdAt = "2026-11-19T10:00:00Z"
    )
    // Realtime INSERT from a legacy table has no client_id column yet
    val realtimeWithoutClientId = com.example.data.model.MessageItem(
      id = "srv_legacy_1",
      conversationId = "c1",
      senderId = "u1",
      clientId = "",
      content = "Legacy hello",
      status = "sent",
      createdAt = "2026-11-19T10:00:01Z"
    )
    val afterRealtime = com.example.ui.viewmodel.InboxViewModel.mergeMessages(
      current = listOf(optimistic),
      incoming = listOf(realtimeWithoutClientId)
    )
    // Then sendMessageLegacy returns the inserted row with local clientId attached
    val sendResponse = realtimeWithoutClientId.copy(clientId = "cid_legacy")
    val afterSendCompletes = com.example.ui.viewmodel.InboxViewModel.mergeMessages(
      current = afterRealtime,
      incoming = listOf(sendResponse)
    )
    assertEquals(1, afterSendCompletes.size)
    assertEquals("srv_legacy_1", afterSendCompletes[0].id)
    assertEquals("cid_legacy", afterSendCompletes[0].clientId)
  }

  @Test
  fun `createUiState defaults to Original filter and resets cached upload keys cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val vm = com.example.ui.viewmodel.CreateViewModel(repo)

    assertEquals("Original", vm.uiState.value.selectedFilter)
    assertEquals(true, vm.uiState.value.useFrontCamera)
    assertEquals(null, vm.uiState.value.pendingUploadKey)
    assertEquals(null, vm.uiState.value.uploadedVideoUrl)

    val uri = android.net.Uri.parse("file:///tmp/sample_hd.mp4")
    vm.onVideoSelected(uri, 12_000L)
    assertEquals(com.example.ui.viewmodel.CreateStep.EDIT_MEDIA, vm.uiState.value.step)
    vm.proceedToPublish()
    assertEquals(com.example.ui.viewmodel.CreateStep.PUBLISH_MEDIA, vm.uiState.value.step)
    vm.backToEdit()
    assertEquals(null, vm.uiState.value.pendingUploadKey)
    assertEquals(null, vm.uiState.value.uploadedVideoUrl)
  }

  @Test
  fun `feedViewModel prependPublishedVideo prepends uploaded video immediately without duplicates`() {
    val existing = listOf(
      sampleVideo(id = "vid_old_1", title = "Older Clip", category = "Comedy")
    )
    val uploaded = sampleVideo(id = "vid_new_1080p", title = "Fresh Clip", category = "Music")

    val afterPublish = com.example.ui.viewmodel.FeedViewModel.prependPublishedVideo(existing, uploaded)
    val afterDuplicateSync = com.example.ui.viewmodel.FeedViewModel.prependPublishedVideo(afterPublish, uploaded)

    assertEquals(2, afterDuplicateSync.size)
    assertEquals("vid_new_1080p", afterDuplicateSync.first().id)
    assertEquals(1, afterDuplicateSync.count { it.id == "vid_new_1080p" })
  }

  @Test
  fun `authViewModel sanitizes activity cancellation errors and exposes browser OAuth fallback`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val authVm = com.example.ui.viewmodel.AuthViewModel(repo)

    authVm.onGoogleCredentialError(
      rawMessage = "activity is cancelled by the user.",
      canUseBrowserFallback = true
    )
    assertEquals(false, authVm.uiState.value.isGoogleLoading)
    assertTrue(authVm.uiState.value.offerBrowserGoogleSignIn)
    assertEquals(
      false,
      authVm.uiState.value.errorMessage?.contains("activity is cancelled by the user", ignoreCase = true) == true
    )

    authVm.onGoogleCredentialCancelled(
      fastSystemCancel = true,
      canUseBrowserFallback = true
    )
    assertEquals(null, authVm.uiState.value.errorMessage)
    assertTrue(authVm.uiState.value.offerBrowserGoogleSignIn)
    assertTrue(authVm.uiState.value.infoMessage?.isNotBlank() == true)
  }

  @Test
  fun `seen message and notification IDs persist per user without blocking new messages`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val userId = "user_read_sync_1"

    prefs.markMessagesSeen(userId, listOf("msg_1", "msg_2", "local_temp_9"))
    prefs.markNotificationsSeen(userId, listOf("notif_1"))

    val seenMessages = prefs.getSeenMessageIds(userId)
    val seenNotifications = prefs.getSeenNotificationIds(userId)

    assertTrue("msg_1" in seenMessages)
    assertTrue("msg_2" in seenMessages)
    assertFalse("Optimistic local_* IDs should not be persisted", "local_temp_9" in seenMessages)
    assertFalse("Brand-new unread message must not be treated as seen", "msg_new_3" in seenMessages)

    assertTrue("notif_1" in seenNotifications)
    assertFalse("notif_new_2" in seenNotifications)

    // Scoped strictly per user
    assertTrue(prefs.getSeenMessageIds("other_user").isEmpty())
    assertTrue(prefs.getSeenNotificationIds("other_user").isEmpty())
  }

  @Test
  fun `expandable video title and caption show See More and Hide only when overflowing`() {
    val longTitle = "This is a very long Blade creator video title designed to wrap beyond two lines on mobile viewports so truncation occurs"
    val shortTitle = "Short clip"
    val longCaption = "Watch the full behind-the-scenes breakdown from studio to final cut with lighting tips, sound mixing, and #blade #filmmaking notes that extend past three lines cleanly."
    val shortCaption = "Quick clip #blade"

    composeTestRule.setContent {
      MaterialTheme {
        androidx.compose.foundation.layout.Column(modifier = Modifier.width(220.dp)) {
          ExpandableVideoTitle(
            title = longTitle,
            resetKey = "long_title",
            style = MaterialTheme.typography.titleMedium,
            toggleTestTag = "title_toggle_long"
          )
          ExpandableVideoTitle(
            title = shortTitle,
            resetKey = "short_title",
            style = MaterialTheme.typography.titleMedium,
            toggleTestTag = "title_toggle_short"
          )
          ExpandableVideoCaption(
            caption = longCaption,
            resetKey = "long_caption",
            style = MaterialTheme.typography.bodyMedium,
            toggleTestTag = "caption_toggle_long"
          )
          ExpandableVideoCaption(
            caption = shortCaption,
            resetKey = "short_caption",
            style = MaterialTheme.typography.bodyMedium,
            toggleTestTag = "caption_toggle_short"
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(350)
    composeTestRule.waitForIdle()

    // Short title and caption do not show toggles
    composeTestRule.onNodeWithTag("title_toggle_short").assertDoesNotExist()
    composeTestRule.onNodeWithTag("caption_toggle_short").assertDoesNotExist()

    // Long title and caption show See More initially, switch to Hide when expanded, and revert to See More when collapsed
    composeTestRule.onNodeWithTag("title_toggle_long").assertIsDisplayed()
    composeTestRule.onNodeWithTag("title_toggle_long").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(350)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("title_toggle_long").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(350)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("caption_toggle_long").assertIsDisplayed()
    composeTestRule.onNodeWithTag("caption_toggle_long").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(350)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Hide").assertIsDisplayed()
    composeTestRule.onNodeWithTag("caption_toggle_long").performClick()
    composeTestRule.waitForIdle()
  }

  @Test
  fun `fallback ColorMatrix Media3 effects and CreateViewModel preserve filters effects and AR across lens flip and fallback capture`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val vm = com.example.ui.viewmodel.CreateViewModel(repo)

    // 1. Fallback ColorMatrix is null when Original + NONE + beautyShaderOverride=false
    val noMatrix = com.example.core.camera.CameraEffectFallbackEngine.computeFallbackColorMatrix(
      filterName = "Original",
      effectCode = com.example.core.camera.EffectShaderCode.NONE,
      beautyShaderOverride = false
    )
    assertEquals(null, noMatrix)

    // 2. Named filters requested by user produce real ColorMatrix transforms
    listOf("Bright", "Warm", "Cool", "Vintage", "Black & White", "High Contrast", "Vivid", "Soft", "Cinematic").forEach { filter ->
      val m = com.example.core.camera.CameraEffectFallbackEngine.computeFallbackColorMatrix(
        filterName = filter,
        filterIntensity = 1f
      )
      assertTrue("Expected non-null ColorMatrix for filter '$filter'", m != null && m.array.size == 20)
    }

    // 3. Visual effects (Thermal, Negative, Retro Film, Glow, Color Flicker) produce ColorMatrix transforms
    listOf(
      com.example.core.camera.EffectShaderCode.THERMAL,
      com.example.core.camera.EffectShaderCode.NEGATIVE,
      com.example.core.camera.EffectShaderCode.RETRO_FILM,
      com.example.core.camera.EffectShaderCode.GLOW,
      com.example.core.camera.EffectShaderCode.COLOR_FLICKER
    ).forEach { code ->
      val m = com.example.core.camera.CameraEffectFallbackEngine.computeFallbackColorMatrix(
        filterName = "Original",
        effectCode = code,
        effectIntensity = 1f,
        timeSec = 0.4f
      )
      assertTrue("Expected non-null ColorMatrix for effect code $code", m != null && m.array.size == 20)
    }

    // 4. Media3 export effects map visual/motion codes accurately
    assertTrue(com.example.core.camera.VideoEffectsCatalog.buildMedia3Effects(com.example.core.camera.EffectShaderCode.NONE).isEmpty())
    assertTrue(com.example.core.camera.VideoEffectsCatalog.buildMedia3Effects(com.example.core.camera.EffectShaderCode.NEGATIVE).isNotEmpty())
    assertTrue(com.example.core.camera.VideoEffectsCatalog.buildMedia3Effects(com.example.core.camera.EffectShaderCode.THERMAL).isNotEmpty())
    assertTrue(com.example.core.camera.VideoEffectsCatalog.buildMedia3Effects(com.example.core.camera.EffectShaderCode.MIRROR).isNotEmpty())
    assertTrue(com.example.core.camera.VideoEffectsCatalog.buildMedia3Effects(com.example.core.camera.EffectShaderCode.ZOOM_IN).isNotEmpty())

    // 5. Filter + Effect + AR state survives front/back camera toggle
    val thermal = vm.effectsCatalog.first { it.name == "Thermal" }
    vm.updateFilter("Warm")
    vm.selectEffect(thermal)
    assertTrue(vm.uiState.value.useFrontCamera)
    vm.toggleFrontCamera()
    assertFalse(vm.uiState.value.useFrontCamera)
    assertEquals("Warm", vm.uiState.value.selectedFilter)
    assertEquals(thermal.id, vm.uiState.value.selectedEffect?.id)

    // 6. Selecting AR via setArEffect keeps selectedEffect synchronized
    vm.setArEffect(com.example.core.camera.ArEffectType.CAT_EARS)
    assertEquals(com.example.core.camera.ArEffectType.CAT_EARS, vm.uiState.value.arEffect)
    assertEquals("eff_cat", vm.uiState.value.selectedEffect?.id)

    // 7. Recording with GPU unbaked (fallback mode) retains BOTH filter and effect for Edit/Publish/Player
    vm.selectEffect(thermal)
    val clipUri = android.net.Uri.parse("file:///tmp/fallback_clip.mp4")
    vm.onVideoSelected(clipUri, 6000L, bakedFilterInCapture = false, bakedEffectInCapture = false)
    assertEquals("Warm", vm.uiState.value.effectivePostCaptureFilterName)
    assertEquals(thermal.id, vm.uiState.value.effectivePostCaptureEffect?.id)

    // 8. Recording when GPU-baked suppresses duplicate post-capture filter and effect
    vm.onVideoSelected(clipUri, 6000L, bakedFilterInCapture = true, bakedEffectInCapture = true)
    assertEquals("Original", vm.uiState.value.effectivePostCaptureFilterName)
    assertEquals(null, vm.uiState.value.effectivePostCaptureEffect)
  }

  @Test
  fun `camera tool trays switch live filter motion visual and AR effects immediately`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val vm = com.example.ui.viewmodel.CreateViewModel(repo)

    composeTestRule.setContent {
      val collected = vm.uiState.collectAsState().value
      MaterialTheme {
        com.example.ui.screens.create.ActiveCameraToolTray(
          uiState = collected,
          createViewModel = vm,
          onPickGreenScreenVideo = {},
          onOpenFilterLibrary = {},
          onOpenBeautyStudio = {}
        )
      }
    }

    // Open Filters tray and switch between filters
    vm.toggleToolPanel(com.example.ui.viewmodel.CameraToolPanel.FILTERS)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("filters_horizontal_list").assertIsDisplayed()
    composeTestRule.onNodeWithTag("filters_horizontal_list").performScrollToNode(hasTestTag("filter_option_warm"))
    composeTestRule.onNodeWithTag("filter_option_warm").performClick()
    composeTestRule.waitForIdle()
    assertEquals("Warm", vm.uiState.value.selectedFilter)

    composeTestRule.onNodeWithTag("filters_horizontal_list").performScrollToNode(hasTestTag("filter_option_cool"))
    composeTestRule.onNodeWithTag("filter_option_cool").performClick()
    composeTestRule.waitForIdle()
    assertEquals("Cool", vm.uiState.value.selectedFilter)

    // Switch to Effects tray -> Motion -> Visual -> Face AR
    vm.toggleToolPanel(com.example.ui.viewmodel.CameraToolPanel.EFFECTS)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("effects_horizontal_list").assertIsDisplayed()
    composeTestRule.onNodeWithTag("effect_option_eff_smooth_motion").performClick()
    composeTestRule.waitForIdle()
    assertEquals("eff_smooth_motion", vm.uiState.value.selectedEffect?.id)

    composeTestRule.onNodeWithTag("effect_domain_visual").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("effect_option_eff_flash").performClick()
    composeTestRule.waitForIdle()
    assertEquals("eff_flash", vm.uiState.value.selectedEffect?.id)

    composeTestRule.onNodeWithTag("effect_domain_ar_face").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("effect_option_eff_cat").performClick()
    composeTestRule.waitForIdle()
    assertEquals("eff_cat", vm.uiState.value.selectedEffect?.id)
    assertEquals(com.example.core.camera.ArEffectType.CAT_EARS, vm.uiState.value.arEffect)

    // Tapping "None" clears the active effect
    composeTestRule.onNodeWithTag("effect_option_none").performClick()
    composeTestRule.waitForIdle()
    assertEquals(null, vm.uiState.value.selectedEffect)
  }

  @Test
  fun `settingsScreen completely excludes Cloud Connect and Ads while preserving all other options`() {
    val user = com.example.data.model.UserProfile(
      id = "u_settings_1",
      username = "blade_user",
      displayName = "Blade User",
      isPrivate = false
    )

    composeTestRule.setContent {
      MaterialTheme {
        com.example.ui.screens.SettingsScreen(
          currentUser = user,
          isDarkMode = true,
          languageCode = "en",
          isSupabaseConfigured = true,
          onToggleDarkMode = {},
          onSelectLanguage = {},
          onSignOut = {},
          onBack = {}
        )
      }
    }

    composeTestRule.waitForIdle()

    // Cloud Connect / Cloud Backend and Ads are completely absent
    composeTestRule.onNodeWithTag("settings_ads").assertDoesNotExist()
    composeTestRule.onNodeWithTag("settings_cloud_status").assertDoesNotExist()
    composeTestRule.onNodeWithText("Ads", ignoreCase = true).assertDoesNotExist()
    composeTestRule.onNodeWithText("Cloud Connect", ignoreCase = true).assertDoesNotExist()
    composeTestRule.onNodeWithText("Cloud Backend", ignoreCase = true).assertDoesNotExist()
    composeTestRule.onNodeWithText("Personalized ads", ignoreCase = true).assertDoesNotExist()

    // All remaining Settings options remain present
    listOf(
      "settings_back_button",
      "settings_manage_account",
      "settings_privacy",
      "settings_content_preferences",
      "settings_notifications",
      "settings_activity_centre",
      "settings_app_language",
      "settings_screen_time",
      "settings_family_pairing",
      "settings_audience_control",
      "settings_display_accessibility",
      "settings_free_up_space",
      "settings_data_saver",
      "settings_developer",
      "settings_sign_out"
    ).forEach { tag ->
      composeTestRule.onNodeWithTag(tag).assertExists()
    }

    // Remaining options still open their detail sheets normally
    composeTestRule.onNodeWithTag("settings_app_language").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("language_search_input").assertIsDisplayed()
  }

  @Test
  fun `cameraPreviewViewport switches filters and motion effects immediately without attaching blocking GPU pipeline`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = com.example.ui.screens.create.BladeCameraController(context)
    val vm = com.example.ui.viewmodel.CreateViewModel(
      BladeRepository(AppPreferences(context), SupabaseClient(AppPreferences(context)))
    )
    var reportedGpuPipelineActive = true

    composeTestRule.setContent {
      val collected = vm.uiState.collectAsState().value
      MaterialTheme {
        com.example.ui.screens.create.CameraPreviewViewport(
          controller = controller,
          hasCameraPermission = false,
          useFrontCamera = collected.useFrontCamera,
          flashEnabled = collected.flashEnabled,
          selectedFilter = collected.selectedFilter,
          filterIntensity = collected.filterIntensity,
          selectedEffect = collected.selectedEffect,
          effectIntensity = collected.effectIntensity,
          beauty = collected.beauty,
          beautyShaderOverride = collected.beautyShaderOverride,
          arEffect = collected.arEffect,
          greenScreenEnabled = collected.greenScreenEnabled,
          greenScreenPreset = collected.greenScreenPreset,
          onLumaSampled = {},
          onGpuPipelineActiveChanged = { reportedGpuPipelineActive = it }
        )
      }
    }

    composeTestRule.waitForIdle()
    assertFalse(reportedGpuPipelineActive)
    assertFalse(controller.isGpuEffectBound)

    // Switch through multiple Filters and Motion Effects rapidly
    composeTestRule.mainClock.autoAdvance = false
    vm.updateFilter("Warm")
    composeTestRule.mainClock.advanceTimeByFrame()
    vm.updateFilter("Cool")
    composeTestRule.mainClock.advanceTimeByFrame()
    vm.selectEffect(vm.effectsCatalog.first { it.name == "Smooth Motion" })
    composeTestRule.mainClock.advanceTimeBy(64)
    vm.selectEffect(vm.effectsCatalog.first { it.name == "Camera Shake" })
    composeTestRule.mainClock.advanceTimeBy(64)
    vm.updateFilter("Original")
    vm.selectEffect(null)
    composeTestRule.mainClock.autoAdvance = true
    composeTestRule.waitForIdle()

    // Live hardware preview never binds blocking SurfaceProcessor and retryEpoch remains untouched
    assertFalse(reportedGpuPipelineActive)
    assertFalse(controller.isGpuEffectBound)
    assertEquals(0, controller.retryEpoch)
  }

  @Test
  fun `videoExportEngine requiresExportTransform detects custom trim voiceOver volume scaling and keeps pure direct upload untrimmed`() {
    val uri = android.net.Uri.parse("file:///tmp/gallery_clip.mp4")
    val pureSeg = com.example.core.camera.VideoSegmentExportSpec(
      uri = uri,
      trimStartMs = 0L,
      trimEndMs = 30_000L,
      speed = 1f,
      volume = 1f,
      muteAudio = false,
      sourceDurationMs = 30_000L
    )
    val baseReq = com.example.core.camera.VideoExportRequest(
      primaryUri = uri,
      segments = listOf(pureSeg),
      filterName = "Original",
      filterIntensity = 1f,
      brightness = 0f,
      contrast = 1f,
      saturation = 1f,
      warmth = 0f,
      rotationDegrees = 0,
      aspectRatioMode = "Original"
    )

    // Untrimmed Original direct upload requires no re-encoding
    assertFalse(
      com.example.core.camera.VideoExportEngine.requiresExportTransform(
        request = baseReq,
        effectMedia3EffectsCount = 0,
        hasResolvedMusic = false,
        hasVoiceOver = false
      )
    )

    // Custom trim triggers transform so exported clip starts/ends cleanly at trimmed timestamps
    val trimmedReq = baseReq.copy(
      segments = listOf(pureSeg.copy(trimStartMs = 2_500L, trimEndMs = 15_000L))
    )
    assertTrue(
      com.example.core.camera.VideoExportEngine.requiresExportTransform(
        request = trimmedReq,
        effectMedia3EffectsCount = 0,
        hasResolvedMusic = false,
        hasVoiceOver = false
      )
    )

    // Voice-over triggers transform
    assertTrue(
      com.example.core.camera.VideoExportEngine.requiresExportTransform(
        request = baseReq,
        effectMedia3EffectsCount = 0,
        hasResolvedMusic = false,
        hasVoiceOver = true
      )
    )

    // Adjusted original volume < 1.0 triggers audio processing
    val lowerVolReq = baseReq.copy(
      segments = listOf(pureSeg.copy(volume = 0.4f))
    )
    assertTrue(
      com.example.core.camera.VideoExportEngine.requiresExportTransform(
        request = lowerVolReq,
        effectMedia3EffectsCount = 0,
        hasResolvedMusic = false,
        hasVoiceOver = false
      )
    )

    // Added text/sticker overlay triggers Transformer burn-in export
    val overlayReq = baseReq.copy(
      overlays = listOf(com.example.ui.viewmodel.OverlayItem(text = "Hello Blade"))
    )
    assertTrue(
      com.example.core.camera.VideoExportEngine.requiresExportTransform(
        request = overlayReq,
        effectMedia3EffectsCount = 0,
        hasResolvedMusic = false,
        hasVoiceOver = false
      )
    )
  }

  @Test
  fun `createViewModel gallery video selection opens EDIT_MEDIA directly with clearCameraEdits and editor selectSound allows mixing volumes`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val vm = com.example.ui.viewmodel.CreateViewModel(repo)

    vm.updateFilter("Warm")
    val galleryUri = android.net.Uri.parse("file:///tmp/my_gallery_video.mp4")

    // Gallery selection goes directly to EDIT_MEDIA, clears leftover camera filter, and preserves Original aspect ratio & full duration
    vm.onVideoSelected(galleryUri, 42_000L, clearCameraEdits = true)
    assertEquals(com.example.ui.viewmodel.CreateStep.EDIT_MEDIA, vm.uiState.value.step)
    assertEquals("Original", vm.uiState.value.selectedFilter)
    assertEquals("Original", vm.uiState.value.aspectRatioMode)
    assertEquals(42_000L, vm.uiState.value.videoDurationMs)

    // Mixing original + music + voice-over volumes inside EDIT_MEDIA
    vm.updateAudioMix { it.copy(originalVolume = 0.5f, voiceOverVolume = 0.8f, voiceOverPath = "/tmp/vo.m4a") }
    vm.selectSound(
      com.example.data.model.SoundItem(
        id = "local_song",
        title = "City Pop",
        artist = "Phone Storage",
        audioUrl = "file:///tmp/song.mp3",
        durationSeconds = 60
      ),
      fullDurationMs = 60_000L,
      isLocalDevice = true
    )
    assertTrue(vm.uiState.value.audioMix.originalVolume > 0f)
    assertEquals(0.85f, vm.uiState.value.audioMix.musicVolume, 0.01f)
    assertEquals(0.8f, vm.uiState.value.audioMix.voiceOverVolume, 0.01f)
    vm.removeVoiceOver()
    assertEquals(null, vm.uiState.value.audioMix.voiceOverPath)
  }

  @Test
  fun `createViewModel editor overlay transforms, voiceover start offset, trim reset, and draft persistence work end to end`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val vm = com.example.ui.viewmodel.CreateViewModel(repo)

    vm.onVideoSelected(android.net.Uri.parse("file:///tmp/edit_clip.mp4"), 30_000L)

    // Overlay placement, styling, drag coordinates, scale, rotation, and visible timing
    val ovId = vm.addConfiguredOverlay(
      text = "Tokyo Night",
      isSticker = false,
      colorArgb = 0xFF00E5FFL,
      xFraction = 0.25f,
      yFraction = 0.70f,
      scale = 1.4f,
      rotationDegrees = 12f,
      fontStyleIndex = 1,
      hasBackground = true,
      startMs = 1_500L,
      endMs = 14_000L
    )!!
    vm.updateOverlayTransform(ovId, xFraction = 0.80f, yFraction = 0.35f, scale = 1.8f, rotationDegrees = -15f)
    vm.updateOverlayStyle(ovId, text = "Shibuya Lights", colorArgb = 0xFFFFD166L, fontStyleIndex = 2, hasBackground = false)
    vm.updateOverlayTiming(ovId, startMs = 2_000L, endMs = 18_000L)

    val editedOverlay = vm.uiState.value.overlays.first { it.id == ovId }
    assertEquals("Shibuya Lights", editedOverlay.text)
    assertEquals(0.80f, editedOverlay.xFraction, 0.001f)
    assertEquals(0.35f, editedOverlay.yFraction, 0.001f)
    assertEquals(1.8f, editedOverlay.scale, 0.001f)
    assertEquals(-15f, editedOverlay.rotationDegrees, 0.001f)
    assertEquals(2, editedOverlay.fontStyleIndex)
    assertFalse(editedOverlay.hasBackground)
    assertEquals(2_000L, editedOverlay.startMs)
    assertEquals(18_000L, editedOverlay.endMs)

    // Voice-over timeline offset clamps within video timeline
    vm.updateVoiceOverStartMs(6_500L)
    assertEquals(6_500L, vm.uiState.value.audioMix.voiceOverStartMs)
    vm.updateVoiceOverStartMs(999_000L)
    assertEquals(29_500L, vm.uiState.value.audioMix.voiceOverStartMs)

    // Trim & speed reset restores full segment duration and 1x speed
    vm.updateTrimRange(3_000L, 12_000L)
    vm.setSpeedMultiplier(2.0f)
    assertEquals(3_000L, vm.uiState.value.segments.first().trimStartMs)
    assertEquals(2.0f, vm.uiState.value.speedMultiplier, 0.01f)
    vm.resetActiveClipTrim()
    assertEquals(0L, vm.uiState.value.segments.first().trimStartMs)
    assertEquals(30_000L, vm.uiState.value.segments.first().trimEndMs)
    assertEquals(1.0f, vm.uiState.value.speedMultiplier, 0.01f)

    // Privacy update persists cleanly
    vm.updatePrivacy("Friends")
    assertEquals("Friends", vm.uiState.value.privacy)
  }

  @Test
  fun `videoEditorStudio removes Story button, exposes all 8 working tools, Next, and live filter switching`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val vm = com.example.ui.viewmodel.CreateViewModel(repo)

    var navigatedNext = false
    vm.onVideoSelected(android.net.Uri.parse("file:///tmp/sample_edit.mp4"), 24_000L, clearCameraEdits = true)
    vm.updateAudioMix { it.copy(voiceOverPath = "/tmp/sample_vo.m4a", voiceOverStartMs = 2_000L) }

    composeTestRule.setContent {
      val collected = vm.uiState.collectAsState().value
      MaterialTheme {
        com.example.ui.screens.create.VideoEditorStudio(
          createViewModel = vm,
          uiState = collected,
          onBackToCamera = {},
          onDiscardDraft = {},
          onPickMergeVideo = {},
          onPickPipVideo = {},
          onNextToPublish = { navigatedNext = true }
        )
      }
    }

    composeTestRule.waitForIdle()
    // 1. Story and Direct Upload options must NOT exist
    composeTestRule.onNodeWithTag("editor_your_story_button").assertDoesNotExist()
    composeTestRule.onNodeWithText("Your Story", ignoreCase = true).assertDoesNotExist()
    composeTestRule.onNodeWithText("Direct Upload", ignoreCase = true).assertDoesNotExist()
    composeTestRule.onNodeWithText("Upload Directly", ignoreCase = true).assertDoesNotExist()

    // 2. Bottom bar exposes clear Next button
    composeTestRule.onNodeWithTag("edit_next_button").assertIsDisplayed()
    composeTestRule.onNodeWithText("Next").assertIsDisplayed()

    // 3. All 8 right-rail tools exist
    listOf(
      "editor_tool_sounds",
      "editor_tool_text",
      "editor_tool_stickers",
      "editor_tool_filters",
      "editor_tool_adjust_clips",
      "editor_tool_voiceover",
      "editor_tool_effects",
      "editor_tool_privacy"
    ).forEach { tag ->
      composeTestRule.onNodeWithTag(tag).assertExists()
    }

    // 4. Open Filters tool -> switch between filters without leaving EDIT_MEDIA or losing duration
    composeTestRule.onNodeWithTag("editor_tool_filters").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    vm.updateFilter("Warm")
    composeTestRule.waitForIdle()
    assertEquals("Warm", vm.uiState.value.selectedFilter)
    assertEquals(com.example.ui.viewmodel.CreateStep.EDIT_MEDIA, vm.uiState.value.step)
    assertEquals(24_000L, vm.uiState.value.videoDurationMs)

    // 5. Open Sounds tool -> Add Music + Volume sliders
    composeTestRule.onNodeWithTag("editor_tool_sounds").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("studio_select_audio_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("original_volume_slider").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("music_volume_slider").performScrollTo().assertIsDisplayed()

    // 6. Open Text tool -> Add overlay updates ViewModel
    composeTestRule.onNodeWithTag("editor_tool_text").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("overlay_text_input").performScrollTo().performTextInput("Vibrant City")
    composeTestRule.onNodeWithTag("add_update_text_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertTrue(vm.uiState.value.overlays.any { it.text == "Vibrant City" && !it.isSticker })

    // 7. Open Voiceover tool -> record card, start position & volume sliders
    composeTestRule.onNodeWithTag("editor_tool_voiceover").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("voice_over_record_button").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("voice_over_preview_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("voice_over_start_slider").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("voice_over_volume_slider").performScrollTo().assertIsDisplayed()

    // 8. Open Privacy tool -> select Followers ("Friends")
    composeTestRule.onNodeWithTag("editor_tool_privacy").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("privacy_option_Friends").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals("Friends", vm.uiState.value.privacy)

    // 9. Tap Next action
    composeTestRule.onNodeWithTag("edit_next_button").performClick()
    assertTrue(navigatedNext)
  }

  @Test
  fun `commentsBottomSheet opens compact inline reply directly under Reply button and collapses smoothly`() {
    val comments = listOf(
      com.example.data.model.CommentItem(
        id = "c1",
        videoId = "v1",
        userId = "u1",
        content = "Amazing transition!",
        author = com.example.data.model.UserProfile(id = "u1", username = "maya", displayName = "Maya")
      ),
      com.example.data.model.CommentItem(
        id = "c2",
        videoId = "v1",
        userId = "u2",
        content = "Love the color grading",
        author = com.example.data.model.UserProfile(id = "u2", username = "arjun", displayName = "Arjun")
      )
    )
    var postedText: String? = null
    var postedParentId: String? = null

    composeTestRule.setContent {
      MaterialTheme {
        com.example.ui.components.CommentsBottomSheet(
          commentsState = com.example.data.model.UiState.Success(comments),
          onDismiss = {},
          onPostComment = { text, parentId ->
            postedText = text
            postedParentId = parentId
          },
          onCreatorClick = {}
        )
      }
    }

    composeTestRule.waitForIdle()
    // Comments header displays live comment count badge
    composeTestRule.onNodeWithTag("comments_sheet_count").assertIsDisplayed()
    composeTestRule.onNodeWithText("2").assertIsDisplayed()

    // Inline reply sections start collapsed and main comment bar stays visible
    composeTestRule.onNodeWithTag("inline_reply_section_c1").assertDoesNotExist()
    composeTestRule.onNodeWithTag("inline_reply_section_c2").assertDoesNotExist()
    composeTestRule.onNodeWithTag("comment_input").assertIsDisplayed()
    val mainInputTopBefore = composeTestRule.onNodeWithTag("comment_input").fetchSemanticsNode().boundsInRoot.top

    // Tapping Reply on c1 expands compact inline reply directly beneath Reply button without moving main input
    composeTestRule.onNodeWithTag("reply_button_c1").performClick()
    composeTestRule.mainClock.advanceTimeBy(350)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("inline_reply_section_c1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("inline_reply_input_c1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("inline_reply_send_c1").assertIsDisplayed()
    val replyBtnBounds = composeTestRule.onNodeWithTag("reply_button_c1").fetchSemanticsNode().boundsInRoot
    val inlineSectionBounds = composeTestRule.onNodeWithTag("inline_reply_section_c1").fetchSemanticsNode().boundsInRoot
    assertTrue(
      "Inline reply section must appear directly below Reply button",
      inlineSectionBounds.top >= replyBtnBounds.bottom - 1f && inlineSectionBounds.top - replyBtnBounds.bottom < 36f
    )
    val mainInputTopAfter = composeTestRule.onNodeWithTag("comment_input").fetchSemanticsNode().boundsInRoot.top
    assertEquals(mainInputTopBefore, mainInputTopAfter, 1f)

    // Tapping Reply on c1 again collapses it
    composeTestRule.onNodeWithTag("reply_button_c1").performClick()
    composeTestRule.mainClock.advanceTimeBy(350)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("inline_reply_section_c1").assertDoesNotExist()

    // Tapping Reply on c2, entering text, and tapping Send posts reply and collapses smoothly
    composeTestRule.onNodeWithTag("reply_button_c2").performClick()
    composeTestRule.mainClock.advanceTimeBy(350)
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("inline_reply_input_c2").performTextInput("Thank you!")
    composeTestRule.onNodeWithTag("inline_reply_send_c2").performClick()
    composeTestRule.mainClock.advanceTimeBy(350)
    composeTestRule.waitForIdle()

    assertEquals("Thank you!", postedText)
    assertEquals("c2", postedParentId)
    composeTestRule.onNodeWithTag("inline_reply_section_c2").assertDoesNotExist()
  }

  @Test
  fun `comment counts stay accurate across ViewModels and failed comment submission never fake increments`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val feedVm = com.example.ui.viewmodel.FeedViewModel(repo)
    val discoverVm = com.example.ui.viewmodel.DiscoverViewModel(repo)
    val profileVm = com.example.ui.viewmodel.ProfileViewModel(repo)

    val vid = sampleVideo(id = "vid_comment_sync", userId = "creator_1")
    feedVm.onNewVideoPublished(vid)
    kotlinx.coroutines.delay(50)

    // Unauthenticated comment submission must fail cleanly and NOT increment commentsCount
    var callbackInvoked = false
    feedVm.submitComment(
      videoId = vid.id,
      text = "Hello!",
      knownCurrentCount = 0,
      onCommentPosted = { callbackInvoked = true }
    )
    kotlinx.coroutines.delay(80)
    assertFalse(callbackInvoked)
    val feedAfterFail = (feedVm.uiState.value.videosState as? com.example.data.model.UiState.Success)
      ?.data?.firstOrNull { it.id == vid.id }
    assertEquals(0, feedAfterFail?.commentsCount ?: 0)

    // Publishing an authoritative comment count override syncs FeedViewModel immediately
    repo.publishCommentCountOverride(vid.id, 7)
    kotlinx.coroutines.delay(80)
    val feedAfterOverride = (feedVm.uiState.value.videosState as? com.example.data.model.UiState.Success)
      ?.data?.firstOrNull { it.id == vid.id }
    assertEquals(7, feedAfterOverride?.commentsCount)

    // Sync helpers on DiscoverViewModel and ProfileViewModel remain non-negative and exact
    discoverVm.syncVideoCommentCount(vid.id, 7)
    profileVm.syncVideoCommentCount(vid.id, 7)
    assertEquals(7, repo.commentCountOverrides.value[vid.id])
  }

  @Test
  fun `organizeCommentThread and CommentsBottomSheet keep replies grouped chronologically directly underneath parent across refresh and narrow screens`() {
    // Raw DB response arrives ordered by created_at DESC (replies appear before parents in flat query!)
    val p1 = com.example.data.model.CommentItem(
      id = "p1",
      videoId = "v1",
      userId = "u1",
      parentId = null,
      content = "Parent comment 1",
      createdAt = "2026-11-30T10:00:00Z",
      author = com.example.data.model.UserProfile(id = "u1", username = "maya", displayName = "Maya")
    )
    val p1Reply1 = com.example.data.model.CommentItem(
      id = "r1_1",
      videoId = "v1",
      userId = "u2",
      parentId = "p1",
      content = "First reply to p1",
      createdAt = "2026-11-30T10:01:00Z",
      author = com.example.data.model.UserProfile(id = "u2", username = "arjun", displayName = "Arjun")
    )
    val p1Reply2 = com.example.data.model.CommentItem(
      id = "r1_2",
      videoId = "v1",
      userId = "u3",
      parentId = "p1",
      content = "Second reply to p1",
      createdAt = "2026-11-30T10:02:00Z",
      author = com.example.data.model.UserProfile(id = "u3", username = "sara", displayName = "Sara")
    )
    val p2 = com.example.data.model.CommentItem(
      id = "p2",
      videoId = "v1",
      userId = "u4",
      parentId = null,
      content = "Parent comment 2",
      createdAt = "2026-11-30T10:05:00Z",
      author = com.example.data.model.UserProfile(id = "u4", username = "leo", displayName = "Leo")
    )
    val p2Reply1 = com.example.data.model.CommentItem(
      id = "r2_1",
      videoId = "v1",
      userId = "u5",
      parentId = "p2",
      content = "Reply to p2",
      createdAt = "2026-11-30T10:06:00Z",
      author = com.example.data.model.UserProfile(id = "u5", username = "nina", displayName = "Nina")
    )

    // Simulate DESC flat order from Supabase
    val flatDesc = listOf(p2Reply1, p2, p1Reply2, p1Reply1, p1)
    val organized = com.example.data.model.organizeCommentThread(flatDesc)
    assertEquals(listOf("p2", "r2_1", "p1", "r1_1", "r1_2"), organized.map { it.comment.id })
    assertEquals(listOf(0, 1, 0, 1, 1), organized.map { it.depth })

    // Simulate adding a new reply to p2
    val p2Reply2 = com.example.data.model.CommentItem(
      id = "r2_2",
      videoId = "v1",
      userId = "u1",
      parentId = "p2",
      content = "Second reply to p2",
      createdAt = "2026-11-30T10:07:00Z",
      author = com.example.data.model.UserProfile(id = "u1", username = "maya", displayName = "Maya")
    )
    val afterInsert = com.example.data.model.organizeCommentThread(flatDesc + p2Reply2)
    assertEquals(listOf("p2", "r2_1", "r2_2", "p1", "r1_1", "r1_2"), afterInsert.map { it.comment.id })

    // Verify UI rendering on compact 320dp screen places replies below & indented right of parent
    composeTestRule.setContent {
      MaterialTheme {
        androidx.compose.foundation.layout.Box(modifier = Modifier.width(320.dp)) {
          com.example.ui.components.CommentsBottomSheet(
            commentsState = com.example.data.model.UiState.Success(flatDesc),
            onDismiss = {},
            onPostComment = { _, _ -> },
            onCreatorClick = {}
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    val p2Bounds = composeTestRule.onNodeWithTag("comment_item_p2").fetchSemanticsNode().boundsInRoot
    val r21Bounds = composeTestRule.onNodeWithTag("comment_item_r2_1").fetchSemanticsNode().boundsInRoot
    val p1Bounds = composeTestRule.onNodeWithTag("comment_item_p1").fetchSemanticsNode().boundsInRoot
    val r11Bounds = composeTestRule.onNodeWithTag("comment_item_r1_1").fetchSemanticsNode().boundsInRoot
    val r12Bounds = composeTestRule.onNodeWithTag("comment_item_r1_2").fetchSemanticsNode().boundsInRoot

    assertTrue("Reply r2_1 must appear below parent p2", r21Bounds.top >= p2Bounds.bottom - 1f)
    assertTrue("Parent p1 must appear below p2 thread", p1Bounds.top >= r21Bounds.bottom - 1f)
    assertTrue("Reply r1_1 must appear below parent p1", r11Bounds.top >= p1Bounds.bottom - 1f)
    assertTrue("Reply r1_2 must appear below r1_1", r12Bounds.top >= r11Bounds.bottom - 1f)
    assertTrue("Replies must be indented right relative to parent", r21Bounds.left > p2Bounds.left + 8f)
    assertTrue("Replies must be indented right relative to parent", r11Bounds.left > p1Bounds.left + 8f)
  }

  @Test
  fun `splashScreen displays uploaded splash photo without progress bar and finishes only once after init`() {
    val initialized = androidx.compose.runtime.mutableStateOf(false)
    var finishedCalls = 0

    composeTestRule.setContent {
      MaterialTheme {
        com.example.ui.screens.SplashScreen(
          isInitialized = initialized.value,
          onFinished = { finishedCalls++ }
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("splash_photo_image").assertIsDisplayed()
    composeTestRule.onNodeWithTag("splash_loading_bar").assertDoesNotExist()
    composeTestRule.onNodeWithTag("splash_loading_bar_fill").assertDoesNotExist()
    composeTestRule.onNodeWithTag("splash_logo").assertDoesNotExist()
    composeTestRule.onNodeWithTag("splash_brand_title").assertDoesNotExist()

    // Even after minimum settle, splash must wait until initialization completes
    composeTestRule.mainClock.advanceTimeBy(600)
    composeTestRule.waitForIdle()
    assertEquals(0, finishedCalls)

    // Once initialized becomes true, splash finishes smoothly exactly once
    initialized.value = true
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(250)
    composeTestRule.waitForIdle()
    assertEquals(1, finishedCalls)
  }

  @Test
  fun `splashScreen extends edge to edge behind status bar without inset padding`() {
    composeTestRule.setContent {
      MaterialTheme {
        Box(
          modifier = Modifier
            .width(412.dp)
            .height(915.dp)
            .testTag("splash_host_container")
        ) {
          com.example.ui.screens.SplashScreen(
            isInitialized = false,
            onFinished = {}
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    val hostBounds = composeTestRule.onNodeWithTag("splash_host_container").fetchSemanticsNode().boundsInRoot
    val imageBounds = composeTestRule.onNodeWithTag("splash_photo_image").fetchSemanticsNode().boundsInRoot
    assertEquals(hostBounds.left, imageBounds.left, 0.5f)
    assertEquals(hostBounds.top, imageBounds.top, 0.5f)
    assertEquals(hostBounds.right, imageBounds.right, 0.5f)
    assertEquals(hostBounds.bottom, imageBounds.bottom, 0.5f)
  }

  @Test
  fun `mainViewModel initializes logged-out and logged-in session flags cleanly for splash routing`() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<BladeApp>()
    // 1. Logged-out launch
    app.preferences.clearSession()
    val loggedOutVm = com.example.ui.viewmodel.MainViewModel(app)
    val deadline = System.currentTimeMillis() + 3_000L
    while (!loggedOutVm.isSessionInitialized.value && System.currentTimeMillis() < deadline) {
      kotlinx.coroutines.delay(25)
    }
    assertTrue(loggedOutVm.isSessionInitialized.value)
    assertFalse(loggedOutVm.hasAuthenticatedSession.value)
    assertEquals(null, loggedOutVm.currentUser.value)

    // 2. Logged-in launch (saved session present)
    app.preferences.saveSession(
      accessToken = "test_access_token",
      refreshToken = "test_refresh_token",
      userId = "user_saved_1",
      email = "creator@blade.app"
    )
    val loggedInVm = com.example.ui.viewmodel.MainViewModel(app)
    val deadline2 = System.currentTimeMillis() + 6_500L
    while (!loggedInVm.isSessionInitialized.value && System.currentTimeMillis() < deadline2) {
      kotlinx.coroutines.delay(25)
    }
    assertTrue(loggedInVm.isSessionInitialized.value)
    assertTrue(loggedInVm.hasAuthenticatedSession.value)
    assertEquals("user_saved_1", loggedInVm.currentUser.value?.id)
    app.preferences.clearSession()
  }

  @Test
  fun `authScreen removes phone login system and keeps email and google login`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val authVm = com.example.ui.viewmodel.AuthViewModel(repo)

    composeTestRule.setContent {
      MaterialTheme {
        com.example.ui.screens.AuthScreen(
          authViewModel = authVm,
          onBack = {},
          onAuthenticated = {}
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_corner_icon_button").assertDoesNotExist()
    composeTestRule.onNodeWithTag("auth_channel_phone").assertDoesNotExist()
    composeTestRule.onNodeWithTag("auth_channel_email").assertDoesNotExist()
    composeTestRule.onNodeWithTag("auth_phone_input").assertDoesNotExist()
    composeTestRule.onNodeWithText("Phone Number").assertDoesNotExist()

    composeTestRule.onNodeWithTag("auth_email_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_password_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_submit_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("google_signin_button").assertIsDisplayed()

    composeTestRule.onNodeWithTag("auth_tab_signup").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("auth_channel_phone").assertDoesNotExist()
    composeTestRule.onNodeWithTag("auth_phone_input").assertDoesNotExist()
    composeTestRule.onNodeWithTag("signup_email_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("signup_submit_button").assertIsDisplayed()
  }

  @Test
  fun `createViewModel publish never runs adult content moderation or blocks any video metadata`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    listOf(
      Triple("file:///tmp/couple_hug_kiss_missing.mp4", "Couple Sunset Walk", "Holding hands #couple"),
      Triple("file:///tmp/pornhub_xxx_18+.mp4", "Watch explicit clip", "Free #porn #xxx video")
    ).forEach { (uriStr, title, caption) ->
      val vm = com.example.ui.viewmodel.CreateViewModel(repo)
      vm.onVideoSelected(android.net.Uri.parse(uriStr), 15_000L)
      vm.updateTitle(title)
      vm.updateCaption(caption)
      vm.publish(context) {}
      val deadline = System.currentTimeMillis() + 3_000L
      while ((vm.uiState.value.isCheckingSafety || vm.uiState.value.isExporting || vm.uiState.value.isUploading) &&
        System.currentTimeMillis() < deadline
      ) {
        kotlinx.coroutines.delay(25)
      }
      val err = vm.uiState.value.uploadError.orEmpty()
      assertFalse(vm.uiState.value.isCheckingSafety)
      assertTrue("Expected missing file validation error, got '$err'", err.isNotBlank())
      assertNotEquals(com.example.core.moderation.VideoContentModerator.BLOCKED_MESSAGE, err)
      assertFalse(err.contains("পর্নোগ্রাফিক"))
      assertFalse(err.contains("Requested function was not found", ignoreCase = true))
    }
  }

  @Test
  fun `discoverVideoCard and feedViewModel show profile display name without username and propagate edits immediately`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    val initialCreator = com.example.data.model.UserProfile(
      id = "creator_disp_1",
      username = "sourov_dev_99",
      displayName = "Sourov Khan",
      email = "sourov@blade.app"
    )
    val namedVideo = sampleVideo(
      id = "vid_disp_1",
      title = "Sunset Ride",
      userId = initialCreator.id
    ).copy(creator = initialCreator)

    val blankNameCreator = com.example.data.model.UserProfile(
      id = "creator_disp_2",
      username = "hidden_handle_77",
      displayName = "   ",
      email = "hidden@blade.app"
    )
    val blankNameVideo = sampleVideo(
      id = "vid_disp_2",
      title = "Morning Run",
      userId = blankNameCreator.id
    ).copy(creator = blankNameCreator)

    composeTestRule.setContent {
      MaterialTheme {
        androidx.compose.foundation.layout.Row(modifier = Modifier.width(360.dp)) {
          com.example.ui.screens.DiscoverVideoCard(
            video = namedVideo,
            onClick = {},
            modifier = Modifier.weight(1f)
          )
          com.example.ui.screens.DiscoverVideoCard(
            video = blankNameVideo,
            onClick = {},
            modifier = Modifier.weight(1f)
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Sourov Khan").assertIsDisplayed()
    composeTestRule.onNodeWithText("Creator").assertIsDisplayed()
    composeTestRule.onNodeWithText("@sourov_dev_99").assertDoesNotExist()
    composeTestRule.onNodeWithText("sourov_dev_99").assertDoesNotExist()
    composeTestRule.onNodeWithText("sourov@blade.app").assertDoesNotExist()
    composeTestRule.onNodeWithText("@hidden_handle_77").assertDoesNotExist()
    composeTestRule.onNodeWithText("hidden_handle_77").assertDoesNotExist()

    val feedVm = com.example.ui.viewmodel.FeedViewModel(repo)
    feedVm.onNewVideoPublished(namedVideo)
    val updatedCreator = initialCreator.copy(displayName = "Sourov Blade Official")
    feedVm.onCreatorProfileUpdated(updatedCreator)

    val currentVideos = (feedVm.uiState.value.videosState as? com.example.data.model.UiState.Success)?.data.orEmpty()
    val updatedVideo = currentVideos.firstOrNull { it.id == namedVideo.id }
    assertEquals("Sourov Blade Official", updatedVideo?.creator?.timelineDisplayName)
  }

  @Test
  fun `createViewModel rejects corrupt local mp4 cleanly at file validation without moderation screening`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val corruptFile = java.io.File.createTempFile("blade_corrupt_test_", ".mp4", context.cacheDir)
    try {
      corruptFile.writeBytes(byteArrayOf(0x00, 0x11, 0x22, 0x33, 0x44))
      val fileUri = android.net.Uri.fromFile(corruptFile)

      val vm = com.example.ui.viewmodel.CreateViewModel(repo)
      vm.onVideoSelected(fileUri, 5_000L)
      vm.updateTitle("Weekend Walk")
      vm.updateCaption("Friends hanging out #weekend")
      vm.publish(context) {}

      val deadline = System.currentTimeMillis() + 3_000L
      while ((vm.uiState.value.isCheckingSafety || vm.uiState.value.isExporting || vm.uiState.value.isUploading) &&
        System.currentTimeMillis() < deadline
      ) {
        kotlinx.coroutines.delay(25)
      }
      val err = vm.uiState.value.uploadError.orEmpty()
      assertFalse(vm.uiState.value.isCheckingSafety)
      assertTrue("Expected file validation failure for corrupt file, got '$err'", err.isNotBlank())
      assertNotEquals(com.example.core.moderation.VideoContentModerator.BLOCKED_MESSAGE, err)
      assertFalse(err.contains("পর্নোগ্রাফিক"))
    } finally {
      corruptFile.delete()
    }
  }

  @Test
  fun `supabase schema publishes videos directly without upload moderation triggers or staging bucket`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val schemaSql = context.resources.openRawResource(R.raw.supabase_schema)
      .bufferedReader()
      .use { it.readText() }

    assertTrue(schemaSql.contains("moderation_status text not null default 'approved' check (moderation_status in ('pending', 'processing', 'approved', 'rejected', 'review_required', 'failed'))"))
    assertTrue(schemaSql.contains("alter table public.videos alter column moderation_status set default 'approved'"))
    assertFalse(schemaSql.contains("insert into storage.buckets (id, name, public) values ('videos-staging'"))
    assertTrue(schemaSql.contains("create policy \"Public read videos storage\" on storage.objects for select using (bucket_id = 'videos');"))
    assertTrue(schemaSql.contains("drop trigger if exists trg_enforce_video_moderation on public.videos;"))
    assertTrue(schemaSql.contains("drop function if exists public.enforce_video_moderation();"))
    assertTrue(schemaSql.contains("drop function if exists public.server_apply_video_moderation(uuid, text, text, text, text, text);"))
    assertFalse(schemaSql.contains("create or replace function public.enforce_video_moderation()"))
    assertFalse(schemaSql.contains("create or replace function public.server_apply_video_moderation("))
    assertTrue(schemaSql.contains("auth.uid()::text = (storage.foldername(name))[1]"))
  }

  @Test
  fun `feed rotation never repeats watched videos until entire 100-video pool is exhausted and includes mid-rotation uploads`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    prefs.clearWatchHistory()
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    val catalog = (1..100).map { idx ->
      sampleVideo(
        id = "vid_$idx",
        category = if (idx % 2 == 0) "Comedy" else "Music",
        title = "Clip $idx",
        views = 1000 - idx
      )
    }.toMutableList()

    val firstRotationWatched = mutableListOf<String>()
    repeat(100) { step ->
      if (step == 50) {
        // New video uploaded while user is active must immediately enter current unseen rotation
        catalog.add(0, sampleVideo(id = "vid_new_101", category = "Tech", title = "Fresh Launch", views = 1))
      }
      val ranked = repo.rankVideosWithSignals(
        videos = catalog,
        forYou = true,
        followingIds = emptySet(),
        affinity = prefs.getWatchAffinity(),
        demoteIds = firstRotationWatched.takeLast(2).toSet(),
        reloadCycle = 0,
        currentSeq = step
      )
      val nextVideo = ranked.first()
      assertFalse(
        "Video ${nextVideo.id} repeated prematurely at swipe $step before pool exhaustion",
        nextVideo.id in firstRotationWatched
      )
      firstRotationWatched.add(nextVideo.id)
      prefs.markVideoSeen(nextVideo.id)
    }

    assertEquals(100, firstRotationWatched.toSet().size)
    // One more swipe consumes vid_new_101 as well (the 101st unseen video)
    val finalUnseenRanked = repo.rankVideosWithSignals(
      videos = catalog,
      forYou = true,
      followingIds = emptySet(),
      affinity = prefs.getWatchAffinity(),
      demoteIds = firstRotationWatched.takeLast(2).toSet(),
      reloadCycle = 0,
      currentSeq = 100
    )
    assertEquals("vid_new_101", finalUnseenRanked.first().id)
    prefs.markVideoSeen("vid_new_101")
    firstRotationWatched.add("vid_new_101")

    // Only after all 101 videos are exhausted does Rotation 2 start in a recalculated order
    val rot2Ranked = repo.rankVideosWithSignals(
      videos = catalog,
      forYou = true,
      followingIds = emptySet(),
      affinity = prefs.getWatchAffinity(),
      demoteIds = setOf("vid_new_101"),
      reloadCycle = 1,
      currentSeq = 101
    )
    assertEquals(101, rot2Ranked.size)
    assertNotEquals("vid_new_101", rot2Ranked.first().id)
    assertNotEquals(firstRotationWatched.take(10), rot2Ranked.take(10).map { it.id })
  }

  @Test
  fun `prioritizeRelatedVideos places related videos consecutively before introducing natural diversity`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    val videoA = sampleVideo(
      id = "vid_a",
      category = "Cooking",
      title = "Spicy Pasta Cooking",
      caption = "Easy dinner #cooking #pasta",
      hashtags = listOf("cooking", "pasta"),
      userId = "chef_1"
    )
    val videoB = sampleVideo(id = "vid_b", category = "Cooking", title = "Garlic Bread Recipe", hashtags = listOf("cooking"))
    val videoC = sampleVideo(id = "vid_c", category = "All", title = "5 Minute Cooking Hack", hashtags = listOf("pasta"))
    val videoD = sampleVideo(id = "vid_d", category = "Food", title = "Street Food Tour")
    val videoE = sampleVideo(id = "vid_e", category = "Cooking", title = "Homemade Soup")
    val videoF = sampleVideo(id = "vid_f", category = "Tech", title = "Smartphone Review", views = 99_000)
    val videoG = sampleVideo(id = "vid_g", category = "Gaming", title = "FPS Highlights", views = 88_000)

    // Even when unrelated videos F & G appear earlier or have higher views, related B/C/D/E must go first (4 streak -> 1 diverse)
    val ordered = repo.prioritizeRelatedVideos(
      candidates = listOf(videoF, videoG, videoD, videoB, videoC, videoE),
      anchor = videoA,
      recentRelatedCount = 0,
      streakLimit = 4
    )
    assertEquals(listOf("vid_b", "vid_c", "vid_e", "vid_d", "vid_f", "vid_g"), ordered.map { it.id })

    // When NO related videos exist, natural fallback preserves diverse unseen order without blocking
    val noRelated = repo.prioritizeRelatedVideos(
      candidates = listOf(videoF, videoG),
      anchor = videoA,
      recentRelatedCount = 0
    )
    assertEquals(listOf("vid_f", "vid_g"), noRelated.map { it.id })
  }

  @Test
  fun `per-user watch history isolates across accounts and schema defines per-user feed rotation RPCs`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)

    prefs.saveSession("tok_u1", "ref_u1", "user_1", "u1@blade.app")
    prefs.markVideoSeen("vid_shared_1")
    assertEquals(1, prefs.getWatchAffinity().seenVideos["vid_shared_1"])

    // Switching to User 2 clears User 1 local watch state so User 1 history never excludes videos for User 2
    prefs.saveSession("tok_u2", "ref_u2", "user_2", "u2@blade.app")
    assertNull(prefs.getWatchAffinity().seenVideos["vid_shared_1"])

    val schemaSql = context.resources.openRawResource(R.raw.supabase_schema)
      .bufferedReader()
      .use { it.readText() }
    assertTrue(schemaSql.contains("create table if not exists public.user_feed_state"))
    assertTrue(schemaSql.contains("create table if not exists public.user_watch_history"))
    assertTrue(schemaSql.contains("create index if not exists idx_user_watch_history_lookup"))
    assertTrue(schemaSql.contains("create or replace function public.record_user_video_watch("))
    assertTrue(schemaSql.contains("create or replace function public.get_personalized_feed_videos("))
    assertTrue(schemaSql.contains("create or replace function public.get_user_feed_rotation_state("))
    assertTrue(schemaSql.contains("create or replace function public.clear_user_feed_history()"))
    assertTrue(schemaSql.contains("using (auth.uid() = user_id)"))
    assertTrue(schemaSql.contains("and v_true_unseen = 0 then"))
    assertTrue(schemaSql.contains("alter publication supabase_realtime add table public.videos;"))
    assertTrue(schemaSql.contains("and (v_total_eligible <= 1 or p_anchor_video_id is null or v.id <> p_anchor_video_id)"))
    assertTrue(schemaSql.contains("order by dw.creator_wave asc, dw.created_at desc, dw.id desc"))
  }

  @Test
  fun `feed prioritizes newest published videos over old viral clips and mixes creators without back-to-back runs`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    prefs.clearWatchHistory()
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    // User A uploaded 4 newest videos; Users B, C, D uploaded slightly older videos; User E has an old viral video
    val videos = listOf(
      sampleVideo(id = "e_old_viral", userId = "user_E", category = "Comedy", views = 999_999, likes = 50_000)
        .copy(createdAt = "2026-11-01T10:00:00Z"),
      sampleVideo(id = "a4", userId = "user_A", category = "Comedy", views = 1)
        .copy(createdAt = "2026-12-02T10:07:00Z"),
      sampleVideo(id = "a3", userId = "user_A", category = "Comedy", views = 1)
        .copy(createdAt = "2026-12-02T10:08:00Z"),
      sampleVideo(id = "a2", userId = "user_A", category = "Comedy", views = 1)
        .copy(createdAt = "2026-12-02T10:09:00Z"),
      sampleVideo(id = "a1", userId = "user_A", category = "Comedy", views = 1)
        .copy(createdAt = "2026-12-02T10:10:00Z"),
      sampleVideo(id = "d1", userId = "user_D", category = "Tech", views = 2)
        .copy(createdAt = "2026-12-02T10:04:00Z"),
      sampleVideo(id = "c1", userId = "user_C", category = "Music", views = 3)
        .copy(createdAt = "2026-12-02T10:05:00Z"),
      sampleVideo(id = "b1", userId = "user_B", category = "Travel", views = 4)
        .copy(createdAt = "2026-12-02T10:06:00Z")
    )

    val forYouRanked = repo.rankVideosWithSignals(
      videos = videos,
      forYou = true,
      followingIds = emptySet(),
      affinity = prefs.getWatchAffinity()
    )

    // Wave 1 (newest from each creator in chronological order): A1 -> B1 -> C1 -> D1 -> E_old_viral, then A2, A3, A4
    assertEquals(
      listOf("a1", "b1", "c1", "d1", "e_old_viral", "a2", "a3", "a4"),
      forYouRanked.map { it.id }
    )

    val followingRanked = repo.rankVideosWithSignals(
      videos = videos,
      forYou = false,
      followingIds = setOf("user_A", "user_B", "user_C", "user_D", "user_E"),
      affinity = prefs.getWatchAffinity()
    )
    assertEquals(
      listOf("a1", "b1", "c1", "d1", "e_old_viral", "a2", "a3", "a4"),
      followingRanked.map { it.id }
    )
  }

  @Test
  fun `creator wave boundary guard prevents back-to-back same creator when wave 1 ends with same creator starting wave 2`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    // Wave 1 sorted newest-first = B(t10), C(t9), A(t8); Wave 2 sorted newest-first = A(t7), D(t6)
    // Without wave-boundary guard, result would have A(t8) followed immediately by A(t7)
    val items = listOf(
      sampleVideo(id = "b1", userId = "user_B").copy(createdAt = "2026-12-02T10:10:00Z"),
      sampleVideo(id = "c1", userId = "user_C").copy(createdAt = "2026-12-02T10:09:00Z"),
      sampleVideo(id = "a1", userId = "user_A").copy(createdAt = "2026-12-02T10:08:00Z"),
      sampleVideo(id = "a2", userId = "user_A").copy(createdAt = "2026-12-02T10:07:00Z"),
      sampleVideo(id = "d1", userId = "user_D").copy(createdAt = "2026-12-02T10:11:00Z").copy(createdAt = "2026-12-02T10:06:00Z"),
      sampleVideo(id = "d_top", userId = "user_D").copy(createdAt = "2026-12-02T10:12:00Z")
    )

    val mixed = repo.mixCreatorsNewestFirst(items)
    // Wave 1: d_top(t12), b1(t10), c1(t9), a1(t8) -> ends with user_A!
    // Wave 2 has a2(t7) & d1(t6) -> must pick d1 before a2 to avoid consecutive user_A!
    assertEquals(listOf("d_top", "b1", "c1", "a1", "d1", "a2"), mixed.map { it.id })
    for (i in 0 until mixed.lastIndex) {
      assertNotEquals(
        "Consecutive creator ${mixed[i].userId} at index $i and ${i + 1}",
        mixed[i].userId,
        mixed[i + 1].userId
      )
    }
  }

  @Test
  fun `FeedViewModel splices newly published realtime videos smoothly without interrupting active video`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val feedVm = com.example.ui.viewmodel.FeedViewModel(repo)

    val v1 = sampleVideo(id = "v1", userId = "u1").copy(createdAt = "2026-12-02T10:00:00Z", moderationStatus = "approved", privacy = "public")
    val v2 = sampleVideo(id = "v2", userId = "u2").copy(createdAt = "2026-12-02T09:59:00Z", moderationStatus = "approved", privacy = "public")
    feedVm.onNewVideoPublished(v2)
    kotlinx.coroutines.delay(50)
    feedVm.onNewVideoPublished(v1)
    kotlinx.coroutines.delay(50)

    val initialVersion = feedVm.uiState.value.feedVersion
    feedVm.onActivePageChanged(0)

    // Incoming realtime upload by u3 should splice at index 1 without resetting active video at index 0 or incrementing feedVersion
    val realtimeV3 = sampleVideo(id = "v3_rt", userId = "u3")
      .copy(createdAt = "2026-12-02T10:05:00Z", moderationStatus = "approved", privacy = "public")
    feedVm.spliceIncomingPublishedVideos(listOf(realtimeV3))

    val afterList = (feedVm.uiState.value.videosState as com.example.data.model.UiState.Success).data
    assertEquals(listOf("v1", "v3_rt", "v2"), afterList.map { it.id })
    assertEquals(initialVersion, feedVm.uiState.value.feedVersion)

    // Unapproved or non-public videos are never spliced into public feed
    val rejectedV4 = sampleVideo(id = "v4_bad", userId = "u4")
      .copy(createdAt = "2026-12-02T10:06:00Z", moderationStatus = "rejected", privacy = "private")
    feedVm.spliceIncomingPublishedVideos(listOf(rejectedV4))
    val afterRejected = (feedVm.uiState.value.videosState as com.example.data.model.UiState.Success).data
    assertFalse(afterRejected.any { it.id == "v4_bad" })
  }

  @Test
  fun `BladeVideoPlayerPool caps concurrent pool decoders and detects MediaCodec resource manager errors`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val pool = com.example.core.media.BladeVideoPlayerPool(context, null)
    try {
      assertEquals(3, pool.maxConfiguredPoolSize())
      pool.warmUp(10)
      assertEquals(3, pool.idlePlayerCount())

      pool.trimIdlePlayers(maxIdle = 1)
      assertEquals(1, pool.idlePlayerCount())

      pool.releaseAll()
      assertEquals(0, pool.idlePlayerCount())
    } finally {
      pool.releaseAll()
    }

    assertTrue(
      com.example.core.media.BladeVideoPlayerPool.isCodecResourceReclaimedThrowable(
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        null
      )
    )
    assertTrue(
      com.example.core.media.BladeVideoPlayerPool.isCodecResourceReclaimedThrowable(
        androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
        null
      )
    )
    assertTrue(
      com.example.core.media.BladeVideoPlayerPool.isCodecResourceReclaimedThrowable(
        androidx.media3.common.PlaybackException.ERROR_CODE_UNSPECIFIED,
        RuntimeException("Codec failed", IllegalStateException("MediaCodec: Released by resource manager"))
      )
    )
    assertFalse(
      com.example.core.media.BladeVideoPlayerPool.isCodecResourceReclaimedThrowable(
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        java.io.IOException("timeout")
      )
    )
  }

  @Test
  fun `avoidConsecutiveCreatorsPreservingOrder prevents same creator across page and replay boundaries`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    // Page 1 ended with creator_A; Page 2 starts with creator_A followed by creator_B & creator_C
    val page2 = listOf(
      sampleVideo(id = "a_next", userId = "creator_A").copy(createdAt = "2026-12-02T09:58:00Z"),
      sampleVideo(id = "b_next", userId = "creator_B").copy(createdAt = "2026-12-02T09:57:00Z"),
      sampleVideo(id = "c_next", userId = "creator_C").copy(createdAt = "2026-12-02T09:56:00Z")
    )

    val boundaryMixed = repo.avoidConsecutiveCreatorsPreservingOrder(
      videos = page2,
      initialLastCreatorId = "creator_A"
    )
    assertEquals(listOf("b_next", "a_next", "c_next"), boundaryMixed.map { it.id })
    assertNotEquals("creator_A", boundaryMixed.first().userId)
  }

  @Test
  fun `onNewVideoPublished preserves newly published top video without duplicate entries`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))
    val feedVm = com.example.ui.viewmodel.FeedViewModel(repo)

    val olderA = sampleVideo(id = "older_a", userId = "uA").copy(createdAt = "2026-12-02T09:50:00Z", moderationStatus = "approved", privacy = "public")
    val olderB = sampleVideo(id = "older_b", userId = "uB").copy(createdAt = "2026-12-02T09:51:00Z", moderationStatus = "approved", privacy = "public")
    val brandNewA = sampleVideo(id = "brand_new_a", userId = "uA").copy(createdAt = "2026-12-02T10:15:00Z", moderationStatus = "approved", privacy = "public")

    feedVm.onNewVideoPublished(olderA)
    feedVm.onNewVideoPublished(olderB)
    feedVm.onNewVideoPublished(brandNewA)

    val list = (feedVm.uiState.value.videosState as com.example.data.model.UiState.Success).data
    assertEquals(listOf("brand_new_a", "older_b", "older_a"), list.map { it.id })
    assertEquals(list.size, list.distinctBy { it.id }.size)
  }

  @Test
  fun `supabase schema grants explicit table schema sequence and function privileges to authenticated and anon roles`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val schemaSql = context.resources.openRawResource(R.raw.supabase_schema)
      .bufferedReader()
      .use { it.readText() }

    assertTrue(schemaSql.contains("alter table public.users enable row level security;"))
    assertTrue(schemaSql.contains("grant usage on schema public to anon, authenticated, service_role;"))
    assertTrue(schemaSql.contains("revoke all on all tables in schema public from public;"))
    assertTrue(schemaSql.contains("revoke all on all tables in schema public from anon;"))
    assertTrue(schemaSql.contains("grant select on public.users to anon;"))
    assertTrue(schemaSql.contains("grant select, insert, update on public.users to authenticated;"))
    assertTrue(schemaSql.contains("for insert\n  to authenticated\n  with check (auth.uid() = id);"))
    assertTrue(schemaSql.contains("for update\n  to authenticated\n  using (auth.uid() = id)\n  with check (auth.uid() = id);"))
    assertTrue(schemaSql.contains("grant select, insert, update, delete on public.videos to authenticated;"))
    assertTrue(schemaSql.contains("grant select, insert, update, delete on public.user_feed_state to authenticated;"))
    assertTrue(schemaSql.contains("grant select, insert, update, delete on public.user_watch_history to authenticated;"))
    assertTrue(schemaSql.contains("grant usage, select on all sequences in schema public to authenticated;"))
    assertTrue(schemaSql.contains("grant execute on function public.toggle_video_like(uuid) to authenticated;"))
    assertTrue(schemaSql.contains("revoke execute on function public.toggle_video_like(uuid) from public, anon;"))
  }

  @Test
  fun `computeNormalizedWatchWeight balances quick skips, short completions, 20s watches, and repeat loops`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    assertEquals(-6, repo.computeNormalizedWatchWeight(watchedMs = 1_800L, durationMs = 15_000L, completed = false, loopCount = 0))
    assertEquals(2, repo.computeNormalizedWatchWeight(watchedMs = 4_000L, durationMs = 25_000L, completed = false, loopCount = 0))
    assertEquals(5, repo.computeNormalizedWatchWeight(watchedMs = 9_000L, durationMs = 30_000L, completed = false, loopCount = 0))
    assertEquals(8, repo.computeNormalizedWatchWeight(watchedMs = 5_400L, durationMs = 6_000L, completed = false, loopCount = 0))
    assertEquals(8, repo.computeNormalizedWatchWeight(watchedMs = 20_500L, durationMs = 90_000L, completed = false, loopCount = 0))
    assertEquals(12, repo.computeNormalizedWatchWeight(watchedMs = 16_000L, durationMs = 8_000L, completed = true, loopCount = 2))
  }

  @Test
  fun `personalized ranking boosts affiliated football-soccer topics, penalizes quick skips and cooldown, and keeps active feed deduplicated`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = AppPreferences(context)
    prefs.clearWatchHistory()
    val repo = BladeRepository(prefs, SupabaseClient(prefs))

    val footballWatched = sampleVideo(
      id = "v_football_watched",
      category = "Football",
      title = "Top goals of the weekend",
      hashtags = listOf("football", "goals"),
      userId = "u_fb_1"
    ).copy(durationMs = 24_000L)
    repo.recordWatchSignal(
      video = footballWatched,
      weight = 8,
      feedType = "for_you",
      watchedMs = 22_000L,
      completed = true,
      loopCount = 1
    )

    val skippedCandidate = sampleVideo(
      id = "v_skipped_comedy",
      category = "Comedy",
      title = "Skipped prank clip",
      userId = "u_com_1",
      views = 5_000
    ).copy(durationMs = 15_000L, createdAt = "2026-12-03T12:00:00Z")
    repo.recordWatchSignal(
      video = skippedCandidate,
      weight = -6,
      feedType = "for_you",
      watchedMs = 1_500L,
      completed = false,
      loopCount = 0
    )

    val soccerRelated = sampleVideo(
      id = "v_soccer_related",
      category = "Soccer",
      title = "Penalty shootout skills",
      hashtags = listOf("football"),
      userId = "u_soc_1",
      likes = 20,
      views = 200
    ).copy(durationMs = 18_000L, createdAt = "2026-12-03T11:00:00Z")

    val unrelatedCooking = sampleVideo(
      id = "v_cooking_unrelated",
      category = "Cooking",
      title = "Quick breakfast omelette",
      userId = "u_cook_1",
      likes = 50,
      views = 600
    ).copy(durationMs = 18_000L, createdAt = "2026-12-03T11:00:00Z")

    val ranked = repo.rankVideosWithSignals(
      videos = listOf(skippedCandidate, unrelatedCooking, soccerRelated),
      forYou = true,
      followingIds = emptySet(),
      affinity = prefs.getWatchAffinity()
    )
    assertEquals("v_soccer_related", ranked.first().id)
    assertEquals("v_skipped_comedy", ranked.last().id)

    // Strict session deduplication + frozen active/+1 slide on quick skip tail re-rank
    val feedVm = com.example.ui.viewmodel.FeedViewModel(repo)
    val c0 = sampleVideo(id = "f0", userId = "u0", category = "Comedy").copy(createdAt = "2026-12-03T10:10:00Z", moderationStatus = "approved", privacy = "public")
    val c1 = sampleVideo(id = "f1", userId = "u1", category = "Cooking").copy(createdAt = "2026-12-03T10:09:00Z", moderationStatus = "approved", privacy = "public")
    val c2 = sampleVideo(id = "f2", userId = "u2", category = "Comedy").copy(createdAt = "2026-12-03T10:08:00Z", moderationStatus = "approved", privacy = "public")
    val c3 = sampleVideo(id = "f3", userId = "u3", category = "Soccer", hashtags = listOf("football")).copy(createdAt = "2026-12-03T10:07:00Z", moderationStatus = "approved", privacy = "public")

    feedVm.onNewVideoPublished(c0)
    kotlinx.coroutines.delay(40)
    feedVm.spliceIncomingPublishedVideos(listOf(c1, c2, c3, c0))
    kotlinx.coroutines.delay(40)
    val beforeSkip = (feedVm.uiState.value.videosState as com.example.data.model.UiState.Success).data
    assertEquals(beforeSkip.size, beforeSkip.distinctBy { it.id }.size)

    feedVm.onActivePageChanged(0)
    feedVm.onVideoLeft(video = c0, pageIndex = 0, watchedMs = 1_200L)
    kotlinx.coroutines.delay(80)

    val afterSkip = (feedVm.uiState.value.videosState as com.example.data.model.UiState.Success).data
    assertEquals(afterSkip.size, afterSkip.distinctBy { it.id }.size)
    // Index 0 (active) and index 1 (+1 pre-buffered slide) remain frozen to prevent playback flicker
    assertEquals(beforeSkip.take(2).map { it.id }, afterSkip.take(2).map { it.id })
  }
}



