package com.example

import com.example.core.camera.BeautySettings
import com.example.core.camera.CameraEffectFallbackEngine
import com.example.core.camera.EffectDomain
import com.example.core.camera.EffectShaderCode
import com.example.core.camera.FrontCameraEnhancer
import com.example.core.camera.VideoEffectsCatalog
import com.example.core.camera.VideoExportEngine
import com.example.core.camera.VideoFileValidator
import com.example.core.camera.VideoFilterCatalog
import com.example.core.media.BladeVideoPlayerPool
import com.example.core.i18n.EnglishBladeStrings
import com.example.core.i18n.SupportedLanguages
import com.example.core.i18n.bladeStringsForCode
import com.example.core.i18n.findSupportedLanguage
import com.example.core.moderation.FrameSkinMetrics
import com.example.core.moderation.ModerationResult
import com.example.core.moderation.NormalizedBox
import com.example.core.moderation.VideoContentModerator
import com.example.data.model.ConversationItem
import com.example.data.model.CreateVideoLegacyRequest
import com.example.data.model.CreateVideoRequest
import com.example.data.model.LikeWithUserRecord
import com.example.data.model.MessageItem
import com.example.data.model.NotificationItem
import com.example.data.model.SignInPhonePasswordRequest
import com.example.data.model.SignUpPhoneRequest
import com.example.data.model.SignUpRequest
import com.example.data.model.UiState
import com.example.data.model.UserProfile
import com.example.data.model.UserProfileUpsert
import com.example.data.model.VideoItem
import com.example.data.remote.JwtTokenUtils
import com.example.data.remote.SupabaseConfig
import com.example.data.repository.AuthInputValidator
import com.example.data.repository.BladeRepository
import com.example.ui.components.computeOriginalFitSize
import com.example.ui.components.computeTopAlignedFitSize
import com.example.ui.components.shouldTopAlignVideo
import com.example.ui.viewmodel.InboxUiState
import com.example.ui.viewmodel.InboxViewModel
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
  @Test
  fun addition_isCorrect() {
    assertEquals(4, 2 + 2)
  }

  @Test
  fun moshiKotlinAdapter_parsesSnakeCaseModels() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val adapter = moshi.adapter(VideoItem::class.java)
    val json = """
      {
        "id": "vid_1",
        "user_id": "usr_1",
        "video_url": "https://cdn.example.com/v.mp4",
        "title": "Test Blade",
        "likes_count": 42
      }
    """.trimIndent()
    val parsed = adapter.fromJson(json)
    assertEquals("vid_1", parsed?.id)
    assertEquals("usr_1", parsed?.userId)
    assertEquals(42, parsed?.likesCount)
  }

  @Test
  fun messageItem_parsesMediaFieldsAndResolvesDeliveryReadTicks() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val adapter = moshi.adapter(MessageItem::class.java)

    val sentVoice = adapter.fromJson("""
      {
        "id": "m1",
        "conversation_id": "c1",
        "sender_id": "u1",
        "client_id": "cid_1",
        "message_type": "voice",
        "media_url": "https://cdn.example.com/voice.m4a",
        "media_duration_ms": 6400,
        "status": "sent",
        "is_read": false
      }
    """.trimIndent())!!
    assertTrue(sentVoice.isVoiceMessage)
    assertEquals(6400L, sentVoice.mediaDurationMs)
    assertEquals("sent", sentVoice.resolvedStatus)

    val deliveredImage = adapter.fromJson("""
      {
        "id": "m2",
        "conversation_id": "c1",
        "sender_id": "u1",
        "message_type": "image",
        "media_url": "https://cdn.example.com/photo.jpg",
        "status": "delivered",
        "delivered_at": "2026-11-19T10:00:00Z",
        "is_read": false
      }
    """.trimIndent())!!
    assertTrue(deliveredImage.isImageMessage)
    assertEquals("delivered", deliveredImage.resolvedStatus)

    val readByTimestamp = MessageItem(
      id = "m3",
      status = "delivered",
      isRead = false,
      readAt = "2026-11-19T10:01:00Z"
    )
    assertEquals("read", readByTimestamp.resolvedStatus)
    assertEquals("sending", MessageItem(id = "local_1", status = "sending").resolvedStatus)
    assertEquals("failed", MessageItem(id = "local_2", status = "failed").resolvedStatus)
  }

  @Test
  fun messageItem_legacySchemaRoundTrip_decodesTextImageAndVoice() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val adapter = moshi.adapter(MessageItem::class.java)

    val legacyText = adapter.fromJson("""
      {
        "id": "m_leg_1",
        "conversation_id": "c1",
        "sender_id": "u1",
        "content": "Hello legacy!",
        "is_read": false,
        "created_at": "2026-11-19T10:00:00Z"
      }
    """.trimIndent())!!.normalized()
    assertEquals("text", legacyText.messageType)
    assertEquals("Hello legacy!", legacyText.content)
    assertEquals("sent", legacyText.resolvedStatus)

    val encodedImageWithCaption = MessageItem.encodeLegacyContent(
      messageType = "image",
      content = "Look at this!",
      mediaUrl = "https://cdn.example.com/pic.jpg",
      mediaDurationMs = 0L
    )
    val decodedImageWithCaption = MessageItem(
      id = "m_leg_2",
      content = encodedImageWithCaption,
      isRead = true
    ).normalized()
    assertTrue(decodedImageWithCaption.isImageMessage)
    assertEquals("https://cdn.example.com/pic.jpg", decodedImageWithCaption.mediaUrl)
    assertEquals("Look at this!", decodedImageWithCaption.content)
    assertEquals("read", decodedImageWithCaption.resolvedStatus)

    val encodedImageOnly = MessageItem.encodeLegacyContent(
      messageType = "image",
      content = "",
      mediaUrl = "https://cdn.example.com/only.png",
      mediaDurationMs = 0L
    )
    val decodedImageOnly = MessageItem(id = "m_leg_3", content = encodedImageOnly).normalized()
    assertTrue(decodedImageOnly.isImageMessage)
    assertEquals("https://cdn.example.com/only.png", decodedImageOnly.mediaUrl)
    assertEquals("", decodedImageOnly.content)

    val encodedVoice = MessageItem.encodeLegacyContent(
      messageType = "voice",
      content = "",
      mediaUrl = "https://cdn.example.com/voice.m4a",
      mediaDurationMs = 4850L
    )
    val decodedVoice = MessageItem(id = "m_leg_4", content = encodedVoice).normalized()
    assertTrue(decodedVoice.isVoiceMessage)
    assertEquals("https://cdn.example.com/voice.m4a", decodedVoice.mediaUrl)
    assertEquals(4850L, decodedVoice.mediaDurationMs)
    assertEquals("", decodedVoice.content)
  }

  @Test
  fun userProfile_resolvedVerificationStatus_handlesAllStatesAndMoshiParsing() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val adapter = moshi.adapter(UserProfile::class.java)

    val verifiedJson = """
      {
        "id": "u1",
        "username": "creator1",
        "is_verified": true,
        "verification_status": "verified"
      }
    """.trimIndent()
    val verifiedUser = adapter.fromJson(verifiedJson)!!
    assertEquals("verified", verifiedUser.resolvedVerificationStatus)

    val rejectedJson = """
      {
        "id": "u2",
        "username": "creator2",
        "is_verified": false,
        "verification_status": "REJECTED"
      }
    """.trimIndent()
    val rejectedUser = adapter.fromJson(rejectedJson)!!
    assertEquals("rejected", rejectedUser.resolvedVerificationStatus)

    val legacyPendingUser = UserProfile(id = "u3", username = "creator3", isVerified = false, verificationStatus = null)
    assertEquals("pending", legacyPendingUser.resolvedVerificationStatus)

    val verifiedOverridesRejected = UserProfile(id = "u4", username = "creator4", isVerified = true, verificationStatus = "rejected")
    assertEquals("verified", verifiedOverridesRejected.resolvedVerificationStatus)
  }

  @Test
  fun normalizeSupabaseUrl_stripsSubpathsAndQuotes() {
    assertEquals(
      "https://abcdefghij.supabase.co",
      SupabaseConfig.normalizeSupabaseUrl("\"https://abcdefghij.supabase.co/rest/v1/\"")
    )
    assertEquals(
      "https://abcdefghij.supabase.co",
      SupabaseConfig.normalizeSupabaseUrl("abcdefghij.supabase.co/")
    )
  }

  @Test
  fun normalizeSupabaseUrl_convertsDashboardUrlToProjectHost() {
    assertEquals(
      "https://myprojref123.supabase.co",
      SupabaseConfig.normalizeSupabaseUrl("https://supabase.com/dashboard/project/myprojref123/editor")
    )
  }

  @Test
  fun videoContentModerator_allowsNormalVideoMetadataAndAvoidsFalsePositives() {
    val cricket = VideoContentModerator.checkMetadataSafety(
      title = "Sunset Cricket Match in Dhaka",
      caption = "Great classic pass and goal! #cricket #dhaka #analysis",
      location = "Dhaka, Bangladesh",
      fileName = "VID_20261116_cricket.mp4"
    )
    assertTrue(cricket is ModerationResult.Allow)

    val benignCases = listOf(
      Triple("Spicy Hot Video Recipe", "Street food challenge #food #spicy", "hot_video_recipe.mp4"),
      Triple("iPhone 18 Leak Video", "Tech news & rumor breakdown", "tech_leak_video.mp4"),
      Triple("Essex Video Walking Tour", "Morning walk in unisex salon street", "essex_video.mp4"),
      Triple("Cricket Finale", "Only fans of cricket understand this save", "2018+_highlights.mp4"),
      Triple("18+ Cooking Tips", "Quick Maggi recipe & notification demo", "noti_demo_magi.mp4"),
      Triple("Nude Lipstick Tutorial", "Soft glam makeup, nude nails, nude heels and naked cake baking", "nude_lipstick_look.mp4"),
      Triple("Nude Outfit Aesthetic", "Beige dress & nude eyeshadow palette vlog", "nude_tones_ootd.mp4"),
      Triple("Ford Escort Rally", "Classic rally drift with paint stripper DIY in topless convertible", "ford_escort_drift.mp4"),
      Triple("Desi Bhabhi Kitchen", "Homemade biryani recipe at home", "kitchen_vlog.mp4"),
      Triple("Couple Sunset Walk", "Holding hands, hugging, and a sweet kiss by the beach #couple #love", "couple_kiss_hug.mp4"),
      Triple("Summer Gym & Abs Workout", "Showing arms, legs, stomach workout in crop top and shorts", "abs_arms_legs_fitness.mp4"),
      Triple("Friends Hangout Vlog", "Close friends hugging and laughing together, neck and face closeup", "friends_hug_vlog.mp4")
    )
    for ((title, caption, file) in benignCases) {
      val res = VideoContentModerator.checkMetadataSafety(
        title = title,
        caption = caption,
        location = "Dhaka",
        fileName = file
      )
      assertTrue("Expected Allow for '$title' / '$file' but got $res", res is ModerationResult.Allow)
    }
  }

  @Test
  fun videoContentModerator_blocksExplicitPornMetadataAndFilename() {
    val blockedCaption = VideoContentModerator.checkMetadataSafety(
      title = "Check this out",
      caption = "Watch hot #xxx #porn video now",
      location = ""
    )
    assertTrue(blockedCaption is ModerationResult.Block)
    assertEquals(VideoContentModerator.BLOCKED_MESSAGE, (blockedCaption as ModerationResult.Block).reason)

    val blockedFile = VideoContentModerator.checkMetadataSafety(
      title = "My video",
      caption = "Fun clip",
      location = "",
      fileName = "leaked_sextape_18+.mp4"
    )
    assertTrue(blockedFile is ModerationResult.Block)

    val blockedObfuscated = VideoContentModerator.checkMetadataSafety(
      title = "Watch",
      caption = "Free p.o.r.n link on onlyfans",
      location = ""
    )
    assertTrue(blockedObfuscated is ModerationResult.Block)

    val blockedBangla = VideoContentModerator.checkMetadataSafety(
      title = "নতুন ভিডিও",
      caption = "ভাইরাল সেক্স ভিডিও",
      location = ""
    )
    assertTrue(blockedBangla is ModerationResult.Block)

    val blockedNudeClip = VideoContentModerator.checkMetadataSafety(
      title = "Secret clip",
      caption = "Watch nude video",
      location = "",
      fileName = "nude_leak.mp4"
    )
    assertTrue(blockedNudeClip is ModerationResult.Block)

    val blockedNakedExplicit = VideoContentModerator.checkMetadataSafety(
      title = "Private clip",
      caption = "Full naked dance 18+",
      location = "",
      fileName = "naked_clip.mp4"
    )
    assertTrue(blockedNakedExplicit is ModerationResult.Block)

    val blockedSexualAct = VideoContentModerator.checkMetadataSafety(
      title = "Night clip",
      caption = "Sexually explicit x-rated hardcore scene",
      location = "",
      fileName = "clip.mp4"
    )
    assertTrue(blockedSexualAct is ModerationResult.Block)
  }

  @Test
  fun videoContentModerator_visualPixels_neverBlockNormalSkinFaceHandsArmsLegsStomachOrCouples() {
    val w = 80
    val h = 120
    val skinToneLight = rgb(212, 158, 124)
    val skinToneMid = rgb(188, 134, 100)
    val darkClothOrBg = rgb(22, 26, 36)
    val sunsetOrange = rgb(245, 115, 25)

    // 1. Uniform warm wall / golden filter -> SAFE
    val beigeWall = IntArray(w * h) { rgb(200, 156, 122) }
    val wallMetrics = VideoContentModerator.analyzeFramePixels(beigeWall, w, h)
    assertFalse(wallMetrics.isExplicitCandidate)

    // 2. Oversaturated orange sunset -> SAFE
    val sunsetPixels = IntArray(w * h) { sunsetOrange }
    val sunsetMetrics = VideoContentModerator.analyzeFramePixels(sunsetPixels, w, h)
    assertFalse(sunsetMetrics.isExplicitCandidate)

    // 3. Close-up face, neck, and hands -> SAFE
    val selfiePixels = IntArray(w * h) { yx ->
      val x = yx % w
      val y = yx / w
      if (x in 18 until 62 && y in 18 until 90) skinToneLight else darkClothOrBg
    }
    val selfieMetrics = VideoContentModerator.analyzeFramePixels(selfiePixels, w, h)
    assertFalse(selfieMetrics.isExplicitCandidate)

    // 4. Torso/stomach/arms/legs visible (e.g. fitness, dance, beach, normal beige clothing) -> SAFE
    val fitnessOrBeigeClothPixels = IntArray(w * h) { yx ->
      val x = yx % w
      val y = yx / w
      if (x in 8 until 72 && y in 18 until 110) {
        if ((x + y) % 3 == 0) skinToneMid else skinToneLight
      } else {
        darkClothOrBg
      }
    }
    val fitnessMetrics = VideoContentModerator.analyzeFramePixels(fitnessOrBeigeClothPixels, w, h)
    assertFalse("Visible skin/stomach/arms/legs or beige clothes must remain SAFE", fitnessMetrics.isExplicitCandidate)

    // 5. Couple hugging, holding hands, or kissing in dim indoor lighting -> SAFE
    val coupleDimPixels = IntArray(w * h) { yx ->
      val x = yx % w
      val y = yx / w
      if (x in 14 until 66 && y in 24 until 106) {
        if ((x + y) % 2 == 0) rgb(96, 62, 46) else rgb(72, 46, 34)
      } else {
        rgb(14, 16, 22)
      }
    }
    val coupleMetrics = VideoContentModerator.analyzeFramePixels(coupleDimPixels, w, h)
    assertFalse("Couples hugging/kissing in dim lighting must remain SAFE", coupleMetrics.isExplicitCandidate)

    // 6. Multi-frame evaluation across all normal skin-heavy frames -> SAFE
    val multiFrameVerdict = VideoContentModerator.evaluateFrameMetrics(
      listOf(wallMetrics, sunsetMetrics, selfieMetrics, fitnessMetrics, coupleMetrics)
    )
    assertTrue("Normal videos must NEVER be blocked by skin-pixel rules", multiFrameVerdict is ModerationResult.Allow)
  }

  @Test
  fun videoContentModerator_parseModerationResponse_handlesThreeStatesWithoutExposingThresholds() {
    val networkErr = VideoContentModerator.parseModerationResponse(
      isExplicit = null,
      confidence = null,
      errorMessage = "Network timeout during safety check"
    )
    assertTrue(networkErr is ModerationResult.Review)
    assertFalse(networkErr is ModerationResult.Block)
    val reviewMsg = (networkErr as ModerationResult.Review).message
    assertFalse(reviewMsg.contains("Adult", ignoreCase = true))
    assertFalse(reviewMsg.contains("0.85"))
    assertFalse(reviewMsg.contains("0.45"))
    assertFalse(reviewMsg.contains("key", ignoreCase = true))

    val missingVerdict = VideoContentModerator.parseModerationResponse(
      isExplicit = null,
      confidence = null,
      errorMessage = null
    )
    assertTrue(missingVerdict is ModerationResult.Review)
    assertFalse(missingVerdict is ModerationResult.Block)

    val borderlineUncertain = VideoContentModerator.parseModerationResponse(
      isExplicit = true,
      confidence = 0.45f
    )
    assertTrue(borderlineUncertain is ModerationResult.Review)

    val lowConfidenceSafe = VideoContentModerator.parseModerationResponse(
      isExplicit = true,
      confidence = 0.25f
    )
    assertTrue(lowConfidenceSafe is ModerationResult.Allow)

    val cleanNonExplicit = VideoContentModerator.parseModerationResponse(
      isExplicit = false,
      confidence = 0.99f
    )
    assertTrue(cleanNonExplicit is ModerationResult.Allow)

    val genuineExplicit = VideoContentModerator.parseModerationResponse(
      isExplicit = true,
      confidence = 0.96f
    )
    assertTrue(genuineExplicit is ModerationResult.Block)
    assertEquals(VideoContentModerator.BLOCKED_MESSAGE, (genuineExplicit as ModerationResult.Block).reason)
  }

  @Test
  fun videoContentModerator_timelineSamplingAndEmptyFrames_followThreeStatePolicy() {
    assertEquals(listOf(0L), VideoContentModerator.computeSampleTimestampsUs(0L))
    assertEquals(listOf(0L), VideoContentModerator.computeSampleTimestampsUs(1_000L))

    val timeline = VideoContentModerator.computeSampleTimestampsUs(20_000L)
    assertEquals(7, timeline.size)
    assertEquals(1_000_000L, timeline.first())
    assertEquals(18_400_000L, timeline.last())
    assertTrue(timeline.zipWithNext().all { (a, b) -> a < b })

    // Full-video 12-frame sampling covers beginning (2%), middle (~50%), and ending (98%)
    val fullTimeline = VideoContentModerator.computeSampleTimestampsUs(100_000L, sampleCount = 12)
    assertEquals(12, fullTimeline.size)
    assertEquals(2_000_000L, fullTimeline.first())
    assertEquals(98_000_000L, fullTimeline.last())
    assertTrue(fullTimeline.zipWithNext().all { (a, b) -> a < b })

    val emptyFrames = VideoContentModerator.evaluateFrameMetrics(emptyList())
    assertTrue(emptyFrames is ModerationResult.Review)
  }

  @Test
  fun userProfile_timelineDisplayName_usesProfileDisplayNameNeverUsernameEmailOrId() {
    val namedUser = UserProfile(
      id = "user_uuid_99",
      username = "sourov_handle",
      displayName = "Sourov Khan",
      email = "sourov@blade.app"
    )
    assertEquals("Sourov Khan", namedUser.timelineDisplayName)
    assertFalse(namedUser.timelineDisplayName.contains("@"))
    assertFalse(namedUser.timelineDisplayName.contains("sourov_handle"))

    val paddedUser = UserProfile(
      id = "user_uuid_100",
      username = "araf99",
      displayName = "  Araf Hossain  "
    )
    assertEquals("Araf Hossain", paddedUser.timelineDisplayName)

    val blankDisplayUser = UserProfile(
      id = "user_uuid_101",
      username = "secret_handle",
      displayName = "   ",
      email = "secret@blade.app"
    )
    assertEquals("Creator", blankDisplayUser.timelineDisplayName)
    assertFalse(blankDisplayUser.timelineDisplayName.contains("secret_handle"))
    assertFalse(blankDisplayUser.timelineDisplayName.contains("secret@blade.app"))
    assertFalse(blankDisplayUser.timelineDisplayName.contains("user_uuid_101"))
  }

  @Test
  fun videoContentModerator_additionalFileNames_catchesOriginalExplicitFileWhenExportedGeneric() {
    val result = VideoContentModerator.checkMetadataSafety(
      title = "Weekend Clip",
      caption = "Uploaded from studio",
      location = "Dhaka",
      fileName = "blade_export_1732280000.mp4",
      additionalFileNames = listOf("pornhub_leaked_18+.mp4")
    )
    assertTrue(result is ModerationResult.Block)
    assertEquals(VideoContentModerator.BLOCKED_MESSAGE, (result as ModerationResult.Block).reason)
  }

  @Test
  fun validSoundUuidOrNull_acceptsRealUuidAndRejectsLocalDeviceIds() {
    val uuid = "550e8400-e29b-41d4-a716-446655440000"
    assertEquals(uuid, BladeRepository.validSoundUuidOrNull(" $uuid "))
    assertNull(BladeRepository.validSoundUuidOrNull("device_sound_1732280000"))
    assertNull(BladeRepository.validSoundUuidOrNull(""))
    assertNull(BladeRepository.validSoundUuidOrNull(null))
  }

  @Test
  fun videoExportEngine_shouldStripOriginalAudio_stripsMicWhenCustomSoundSelected() {
    assertTrue(VideoExportEngine.shouldStripOriginalAudio(emptyList(), hasMusic = true))
    assertFalse(VideoExportEngine.shouldStripOriginalAudio(emptyList(), hasMusic = false))
  }

  @Test
  fun videoFileValidator_resolveEffectiveDurationMs_preservesFull10s30s40s60sRecordedDurations() {
    // 1. Normal finalized 10s, 30s, 40s, 60s camera recordings preserve full container duration
    listOf(10_000L, 30_000L, 40_000L, 60_000L).forEach { expectedMs ->
      assertEquals(
        expectedMs,
        VideoFileValidator.resolveEffectiveDurationMs(
          retrieverDurationMs = expectedMs,
          trackDurationMs = expectedMs,
          sampleSpanMs = expectedMs - 33L,
          recordedStatsDurationMs = expectedMs
        )
      )
    }

    // 2. When MP4 header/retriever duration collapsed to ~1s (1000ms..1500ms) while video frames span 30s/40s/60s,
    // authoritative sample span is used instead of truncating the recording to ~1s
    assertEquals(
      30_000L,
      VideoFileValidator.resolveEffectiveDurationMs(
        retrieverDurationMs = 1_000L,
        trackDurationMs = 1_500L,
        sampleSpanMs = 30_000L,
        recordedStatsDurationMs = 30_000L
      )
    )
    assertEquals(
      40_000L,
      VideoFileValidator.resolveEffectiveDurationMs(
        retrieverDurationMs = 0L,
        trackDurationMs = 0L,
        sampleSpanMs = 40_000L,
        recordedStatsDurationMs = 40_000L
      )
    )
    assertEquals(
      60_000L,
      VideoFileValidator.resolveEffectiveDurationMs(
        retrieverDurationMs = 1_200L,
        trackDurationMs = 1_200L,
        sampleSpanMs = 60_000L,
        recordedStatsDurationMs = 60_000L
      )
    )
  }

  @Test
  fun videoExportEngine_isSegmentCustomTrimmed_doesNotClipFullCameraOrGalleryVideos() {
    // Full untrimmed 10s, 30s, 40s, 60s clips must never trigger ClippingConfiguration
    listOf(10_000L, 30_000L, 40_000L, 60_000L).forEach { fullMs ->
      assertFalse(
        VideoExportEngine.isSegmentCustomTrimmed(
          trimStartMs = 0L,
          trimEndMs = fullMs,
          sourceDurationMs = fullMs
        )
      )
      // Minor container/frame rounding (within 250ms) also stays unclipped
      assertFalse(
        VideoExportEngine.isSegmentCustomTrimmed(
          trimStartMs = 0L,
          trimEndMs = fullMs - 100L,
          sourceDurationMs = fullMs
        )
      )
    }

    // Legacy spec without sourceDurationMs set when start==0 does not accidentally clip at 1.5s
    assertFalse(
      VideoExportEngine.isSegmentCustomTrimmed(
        trimStartMs = 0L,
        trimEndMs = 30_000L,
        sourceDurationMs = 0L
      )
    )

    // Genuine user trims DO activate clipping
    assertTrue(
      VideoExportEngine.isSegmentCustomTrimmed(
        trimStartMs = 2_000L,
        trimEndMs = 30_000L,
        sourceDurationMs = 30_000L
      )
    )
    assertTrue(
      VideoExportEngine.isSegmentCustomTrimmed(
        trimStartMs = 0L,
        trimEndMs = 18_000L,
        sourceDurationMs = 40_000L
      )
    )
  }

  @Test
  fun authInputValidator_validatesEmailsAndNormalizesPhones() {
    assertTrue(AuthInputValidator.isValidEmail("creator@blade.app"))
    assertFalse(AuthInputValidator.isValidEmail("not-an-email"))

    assertEquals("+14155551234", AuthInputValidator.normalizePhone("+1 (415) 555-1234"))
    assertEquals("+8801712345678", AuthInputValidator.normalizePhone("00880 1712-345678"))
    assertTrue(AuthInputValidator.isValidPhone("+14155551234"))
    assertFalse(AuthInputValidator.isValidPhone("12345"))
  }

  @Test
  fun phoneAuthDtos_serializeWithoutEmailKey() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val signInJson = moshi.adapter(SignInPhonePasswordRequest::class.java)
      .toJson(SignInPhonePasswordRequest(phone = "+14155551234", password = "secret-password"))
    assertTrue(signInJson.contains("\"phone\":\"+14155551234\""))
    assertFalse(signInJson.contains("\"email\""))

    val signUpJson = moshi.adapter(SignUpPhoneRequest::class.java)
      .toJson(
        SignUpPhoneRequest(
          phone = "+14155551234",
          password = "secret-password",
          data = mapOf("display_name" to "Araf")
        )
      )
    assertTrue(signUpJson.contains("\"phone\":\"+14155551234\""))
    assertFalse(signUpJson.contains("\"email\""))
  }

  @Test
  fun notificationAndLikerModels_parseVideoReferenceAndRealUserProfiles() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val notifAdapter = moshi.adapter(NotificationItem::class.java)
    val shareNotif = notifAdapter.fromJson(
      """
      {
        "id": "n1",
        "user_id": "creator_1",
        "actor_id": "viewer_1",
        "type": "share",
        "title": "Video Shared",
        "body": "shared your video",
        "video_id": "vid_99",
        "is_read": false
      }
      """.trimIndent()
    )!!
    assertEquals("share", shareNotif.type)
    assertEquals("vid_99", shareNotif.videoId)

    val likerAdapter = moshi.adapter(LikeWithUserRecord::class.java)
    val likeRecord = likerAdapter.fromJson(
      """
      {
        "video_id": "vid_99",
        "user_id": "viewer_1",
        "users": {
          "id": "viewer_1",
          "username": "nabila",
          "display_name": "Nabila K",
          "avatar_url": "https://cdn.example.com/a.jpg",
          "is_verified": true
        }
      }
      """.trimIndent()
    )!!
    assertEquals("vid_99", likeRecord.videoId)
    assertEquals("nabila", likeRecord.user?.username)
    assertEquals(true, likeRecord.user?.isVerified)
  }

  @Test
  fun supabaseErrorDetails_stripsNullHintAndDetectsSchemaCacheMissingColumn() {
    val rawPgrst204 = """
      {"code":"PGRST204","details":null,"hint":null,"message":"Could not find the 'country' column of 'users' in the schema cache"}
    """.trimIndent()
    val (code, detail) = BladeRepository.extractErrorDetails(rawPgrst204)
    assertEquals("PGRST204", code)
    assertEquals("Could not find the 'country' column of 'users' in the schema cache", detail)
    assertFalse(detail.contains("null"))
    assertTrue(BladeRepository.isMissingColumnSchemaError(rawPgrst204, 400))
    assertFalse(BladeRepository.isMissingColumnSchemaError("{\"message\":\"Unauthorized\"}", 401))
  }

  @Test
  fun models_serializeWithoutAnyCountryOrRegionFields() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    val userJson = moshi.adapter(UserProfile::class.java).toJson(
      UserProfile(id = "u1", username = "araf_u1", displayName = "Araf")
    )
    val userUpsertJson = moshi.adapter(UserProfileUpsert::class.java).toJson(
      UserProfileUpsert(id = "u1", username = "araf_u1", displayName = "Araf")
    )
    val videoJson = moshi.adapter(VideoItem::class.java).toJson(
      VideoItem(id = "v1", userId = "u1", videoUrl = "https://cdn.example.com/v.mp4", privacy = "public")
    )
    val createVideoJson = moshi.adapter(CreateVideoRequest::class.java).toJson(
      CreateVideoRequest(
        userId = "u1",
        videoUrl = "https://cdn.example.com/v.mp4",
        title = "Hello",
        caption = "#blade",
        hashtags = listOf("blade"),
        category = "Entertainment",
        location = "",
        privacy = "public"
      )
    )
    val legacyVideoJson = moshi.adapter(CreateVideoLegacyRequest::class.java).toJson(
      CreateVideoLegacyRequest(
        userId = "u1",
        videoUrl = "https://cdn.example.com/v.mp4",
        caption = "#blade",
        hashtags = listOf("blade"),
        category = "Entertainment",
        location = "",
        privacy = "public"
      )
    )
    val signUpJson = moshi.adapter(SignUpRequest::class.java).toJson(
      SignUpRequest(email = "u1@blade.app", password = "password123", data = mapOf("display_name" to "Araf"))
    )

    listOf(userJson, userUpsertJson, videoJson, createVideoJson, legacyVideoJson, signUpJson).forEach { json ->
      assertFalse("Unexpected country field in: $json", json.contains("\"country\""))
      assertFalse("Unexpected preferred_language field in: $json", json.contains("\"preferred_language\""))
      assertFalse("Unexpected preferred_region field in: $json", json.contains("\"preferred_region\""))
      assertFalse("Unexpected preferred_state field in: $json", json.contains("\"preferred_state\""))
      assertFalse("Unexpected preferred_division field in: $json", json.contains("\"preferred_division\""))
      assertFalse("Unexpected region field in: $json", json.contains("\"region\""))
      assertFalse("Unexpected state field in: $json", json.contains("\"state\""))
      assertFalse("Unexpected division field in: $json", json.contains("\"division\""))
      assertFalse("Unexpected language field in: $json", json.contains("\"language\""))
    }
  }

  @Test
  fun supportedLanguages_containsAll20LanguagesAndResolvesNonBlankStrings() {
    val expectedCodes = listOf(
      "en", "bn", "hi", "ur", "ta", "te", "mr", "gu", "pa", "kn",
      "ml", "zh", "fa", "ar", "ne", "id", "es", "fr", "pt", "tr"
    )
    assertEquals(20, SupportedLanguages.size)
    assertEquals(expectedCodes, SupportedLanguages.map { it.code })
    assertEquals(20, SupportedLanguages.map { it.code }.toSet().size)

    SupportedLanguages.forEach { lang ->
      val strings = bladeStringsForCode(lang.code)
      assertTrue("seeMore blank for ${lang.code}", strings.seeMore.isNotBlank())
      assertTrue("hide blank for ${lang.code}", strings.hide.isNotBlank())
      assertTrue("languageLabel blank for ${lang.code}", strings.languageLabel.isNotBlank())
      assertTrue("navHome blank for ${lang.code}", strings.navHome.isNotBlank())
      assertTrue("navInbox blank for ${lang.code}", strings.navInbox.isNotBlank())
      assertTrue("settingsAndPrivacy blank for ${lang.code}", strings.settingsAndPrivacy.isNotBlank())
      assertTrue("publishBlade blank for ${lang.code}", strings.publishBlade.isNotBlank())
      if (lang.code != "en") {
        assertNotEquals("Expected localized navHome for ${lang.code}", EnglishBladeStrings.navHome, strings.navHome)
      }
      assertEquals(lang.code, findSupportedLanguage(lang.code.uppercase()).code)
    }

    assertEquals("Notifications", EnglishBladeStrings.navInbox)
    assertEquals(EnglishBladeStrings, bladeStringsForCode("xx"))
    assertEquals("en", findSupportedLanguage("unknown").code)
  }

  @Test
  fun computeOriginalFitSize_preservesAllOrientationsWithoutCroppingOrStretching() {
    val phoneW = 1080f
    val phoneH = 2000f

    // 16:9 landscape fits full width on phone, preserving exact aspect ratio without zoom/crop
    val (landW, landH) = computeOriginalFitSize(phoneW, phoneH, 16f / 9f)
    assertEquals(1080f, landW, 0.5f)
    assertEquals(607.5f, landH, 0.5f)
    assertEquals(16f / 9f, landW / landH, 0.01f)
    assertTrue(landW <= phoneW && landH <= phoneH)

    // 1:1 square fits full width (1080x1080)
    val (sqW, sqH) = computeOriginalFitSize(phoneW, phoneH, 1f)
    assertEquals(1080f, sqW, 0.5f)
    assertEquals(1080f, sqH, 0.5f)

    // Standard 9:16 portrait fits full width without clipping bottom
    val (portW, portH) = computeOriginalFitSize(phoneW, phoneH, 9f / 16f)
    assertEquals(1080f, portW, 0.5f)
    assertEquals(1920f, portH, 0.5f)

    // Extra-long/narrow 9:21 and 1:3 videos scale down width so height fits container cleanly
    val (tallW, tallH) = computeOriginalFitSize(phoneW, phoneH, 9f / 21f)
    assertEquals(2000f * (9f / 21f), tallW, 0.5f)
    assertEquals(2000f, tallH, 0.5f)
    assertTrue(tallW <= phoneW)

    val (narrowW, narrowH) = computeOriginalFitSize(phoneW, phoneH, 1f / 3f)
    assertEquals(2000f / 3f, narrowW, 0.5f)
    assertEquals(2000f, narrowH, 0.5f)
    assertEquals(1f / 3f, narrowW / narrowH, 0.01f)

    // Tablet landscape container (2000x1400): 9:16 portrait video scales to fit height without cropping
    val tabletW = 2000f
    val tabletH = 1400f
    val (tabPortW, tabPortH) = computeOriginalFitSize(tabletW, tabletH, 9f / 16f)
    assertEquals(1400f * (9f / 16f), tabPortW, 0.5f)
    assertEquals(1400f, tabPortH, 0.5f)
    assertEquals(9f / 16f, tabPortW / tabPortH, 0.01f)

    // Backwards-compatible delegate matches computeOriginalFitSize
    assertEquals(
      computeOriginalFitSize(phoneW, phoneH, 16f / 9f),
      computeTopAlignedFitSize(phoneW, phoneH, 16f / 9f)
    )

    // Null or invalid aspect falls back cleanly to container size
    assertEquals(phoneW to phoneH, computeOriginalFitSize(phoneW, phoneH, null))
    assertEquals(0f to 0f, computeOriginalFitSize(0f, phoneH, 16f / 9f))
  }

  @Test
  fun shouldTopAlignVideo_autoDetectsVerticalVsSquareAndLandscapeVideos() {
    // Full-screen vertical videos attach directly below the status bar
    assertTrue(shouldTopAlignVideo(9f / 16f))
    assertTrue(shouldTopAlignVideo(9f / 19.5f))
    assertTrue(shouldTopAlignVideo(2f / 3f))

    // Square (1:1) and shorter/landscape videos stay centered naturally
    assertFalse(shouldTopAlignVideo(1f))
    assertFalse(shouldTopAlignVideo(3f / 4f))
    assertFalse(shouldTopAlignVideo(4f / 5f))
    assertFalse(shouldTopAlignVideo(4f / 3f))
    assertFalse(shouldTopAlignVideo(16f / 9f))
    assertFalse(shouldTopAlignVideo(null))
    assertFalse(shouldTopAlignVideo(0f))
    assertFalse(shouldTopAlignVideo(Float.NaN))

    // Explicit overrides are respected
    assertFalse(shouldTopAlignVideo(9f / 16f, explicitAlignTop = false))
    assertTrue(shouldTopAlignVideo(1f, explicitAlignTop = true))
  }

  @Test
  fun videoTitleToggle_usesSeeMoreAndHideInEnglishAndAllLanguagesAreNonBlank() {
    assertEquals("See More", EnglishBladeStrings.seeMore)
    assertEquals("Hide", EnglishBladeStrings.hide)
    SupportedLanguages.forEach { lang ->
      val strings = bladeStringsForCode(lang.code)
      assertTrue("seeMore blank for ${lang.code}", strings.seeMore.isNotBlank())
      assertTrue("hide blank for ${lang.code}", strings.hide.isNotBlank())
    }
  }

  @Test
  fun inboxUnreadCount_clearsImmediatelyWhenNotificationOrConversationIsViewed() {
    val unreadNotif = NotificationItem(id = "n1", isRead = false, body = "liked your video")
    val readNotif = NotificationItem(id = "n2", isRead = true, body = "followed you")
    val unreadConv = ConversationItem(id = "c1", unreadCount = 2, lastMessage = "Hey!")
    val readConv = ConversationItem(id = "c2", unreadCount = 0, lastMessage = "See ya")

    val initialState = InboxUiState(
      notificationsState = UiState.Success(listOf(unreadNotif, readNotif)),
      conversationsState = UiState.Success(listOf(unreadConv, readConv))
    )

    // Before viewing anything: 1 unread notification + 2 unread messages = 3
    assertEquals(3, InboxViewModel.computeLocalUnreadCount(initialState))

    // Clicking/viewing notification n1 immediately drops its unread contribution
    assertEquals(
      2,
      InboxViewModel.computeLocalUnreadCount(
        state = initialState,
        inFlightReadNotifications = setOf("n1")
      )
    )

    // Opening conversation c1 immediately clears its unread messages
    assertEquals(
      1,
      InboxViewModel.computeLocalUnreadCount(
        state = initialState,
        inFlightReadConversations = setOf("c1")
      )
    )

    // Viewing both leaves 0 unread
    assertEquals(
      0,
      InboxViewModel.computeLocalUnreadCount(
        state = initialState,
        activeChatId = "c1",
        inFlightReadNotifications = setOf("n1")
      )
    )
  }

  @Test
  fun inboxSeenReconciliation_suppressesAlreadyReadMessagesAndNotifsWhileShowingNewOnes() {
    // Stale server rows that user already opened/read vs genuinely new incoming items
    val staleServerMsg = MessageItem(id = "msg_seen_1", conversationId = "c1", isRead = false, content = "Old seen msg")
    val brandNewMsg = MessageItem(id = "msg_new_2", conversationId = "c1", isRead = false, content = "New unread msg")
    val otherConvNewMsg = MessageItem(id = "msg_new_3", conversationId = "c2", isRead = false, content = "Another chat")

    val (genuinelyUnreadMsgs, staleByConv) = BladeRepository.partitionUnreadMessagesWithSeen(
      unreadRows = listOf(staleServerMsg, brandNewMsg, otherConvNewMsg),
      seenMsgIds = setOf("msg_seen_1")
    )
    assertEquals(listOf("msg_new_2", "msg_new_3"), genuinelyUnreadMsgs.map { it.id })
    assertEquals(listOf("msg_seen_1"), staleByConv["c1"]?.map { it.id })
    assertNull(staleByConv["c2"])

    // When all messages in c1 were seen, c1 has 0 genuinely unread messages
    val (afterOpeningAll, staleAfterAll) = BladeRepository.partitionUnreadMessagesWithSeen(
      unreadRows = listOf(staleServerMsg, brandNewMsg),
      seenMsgIds = setOf("msg_seen_1", "msg_new_2")
    )
    assertTrue(afterOpeningAll.isEmpty())
    assertEquals(2, staleAfterAll["c1"]?.size)

    // Same for notifications: already-viewed notification stays read even if server returns isRead=false, while new notification stays unread
    val seenServerNotif = NotificationItem(id = "notif_seen_1", isRead = false, body = "Liked your clip")
    val newServerNotif = NotificationItem(id = "notif_new_2", isRead = false, body = "Followed you")
    val (normalizedNotifs, staleNotifIds) = BladeRepository.reconcileNotificationsWithSeen(
      notifications = listOf(seenServerNotif, newServerNotif),
      seenIds = setOf("notif_seen_1")
    )
    assertTrue(normalizedNotifs.first { it.id == "notif_seen_1" }.isRead)
    assertFalse(normalizedNotifs.first { it.id == "notif_new_2" }.isRead)
    assertEquals(listOf("notif_seen_1"), staleNotifIds)
  }

  @Test
  fun jwtTokenUtils_detectsExpirationLeewayPublicReadPathsAndPermanentFailures() {
    val now = 1_750_000_000L
    val expiredJwt = buildTestJwt(expEpochSeconds = now - 10L)
    val expiringSoonJwt = buildTestJwt(expEpochSeconds = now + 30L)
    val freshJwt = buildTestJwt(expEpochSeconds = now + 3600L)

    assertEquals(now - 10L, JwtTokenUtils.parseJwtExpEpochSeconds(expiredJwt))
    assertNull(JwtTokenUtils.parseJwtExpEpochSeconds("not-a-jwt"))

    assertTrue(JwtTokenUtils.isJwtExpiredOrExpiringSoon(expiredJwt, nowEpochSec = now, leewaySeconds = 60L))
    assertTrue(JwtTokenUtils.isJwtExpiredOrExpiringSoon(expiringSoonJwt, nowEpochSec = now, leewaySeconds = 60L))
    assertFalse(JwtTokenUtils.isJwtExpiredOrExpiringSoon(freshJwt, nowEpochSec = now, leewaySeconds = 60L))
    assertFalse(JwtTokenUtils.isJwtExpiredOrExpiringSoon("", nowEpochSec = now))
    assertFalse(JwtTokenUtils.isJwtExpiredOrExpiringSoon("malformed", nowEpochSec = now))

    assertTrue(JwtTokenUtils.isPublicReadEndpoint("GET", "/rest/v1/videos"))
    assertTrue(JwtTokenUtils.isPublicReadEndpoint("get", "/rest/v1/hashtags"))
    assertTrue(JwtTokenUtils.isPublicReadEndpoint("GET", "/rest/v1/users"))
    assertFalse(JwtTokenUtils.isPublicReadEndpoint("POST", "/rest/v1/videos"))
    assertFalse(JwtTokenUtils.isPublicReadEndpoint("GET", "/rest/v1/messages"))
    assertFalse(JwtTokenUtils.isPublicReadEndpoint("GET", "/rest/v1/conversations"))
    assertFalse(JwtTokenUtils.isPublicReadEndpoint("POST", "/rest/v1/rpc/mark_conversation_read"))

    assertTrue(JwtTokenUtils.isPermanentRefreshFailure(400, """{"error":"invalid_grant","error_description":"Invalid Refresh Token: Already Used"}"""))
    assertTrue(JwtTokenUtils.isPermanentRefreshFailure(401, """{"message":"refresh_token_not_found"}"""))
    assertFalse(JwtTokenUtils.isPermanentRefreshFailure(429, """{"message":"rate limit"}"""))
    assertFalse(JwtTokenUtils.isPermanentRefreshFailure(500, """{"message":"internal error"}"""))
    assertFalse(JwtTokenUtils.isPermanentRefreshFailure(503, ""))
  }

  @Test
  fun frontCameraEnhancer_adaptsBrightnessNaturalBeautyAndLeavesRearCameraUnchanged() {
    val defaultBeauty = BeautySettings()

    // 1. Rear camera stays completely disabled/unchanged
    val rearParams = FrontCameraEnhancer.computeParams(
      useFrontCamera = false,
      beauty = defaultBeauty
    )
    assertFalse(rearParams.enabled)
    assertEquals(0f, rearParams.exposureNormalized, 0.0001f)

    // 2. Front camera provides gentle, natural exposure lift without overexposure
    val defaultFront = FrontCameraEnhancer.computeParams(
      useFrontCamera = true,
      beauty = defaultBeauty
    )
    assertTrue(defaultFront.enabled)
    assertTrue(defaultFront.exposureNormalized in 0.14f..0.36f)

    val higherBrightFront = FrontCameraEnhancer.computeParams(
      useFrontCamera = true,
      beauty = BeautySettings(enabled = true, brightnessBoost = 1f)
    )
    assertTrue(higherBrightFront.exposureNormalized > defaultFront.exposureNormalized)
    assertTrue(higherBrightFront.exposureNormalized <= 0.36f)

    // 3. Disabling beauty keeps gentle natural front-camera exposure baseline active
    val beautyOffFront = FrontCameraEnhancer.computeParams(
      useFrontCamera = true,
      beauty = BeautySettings(enabled = false, brightnessBoost = 1f)
    )
    assertTrue(beautyOffFront.enabled)
    assertTrue(beautyOffFront.exposureNormalized in 0.14f..0.22f)

    // 4. FPS selection prefers smooth 30fps ranges over low-FPS stalling modes
    val selectedFps = FrontCameraEnhancer.selectBestSmoothVideoFpsRange(
      listOf(7 to 15, 15 to 30, 24 to 30, 30 to 30, 7 to 30)
    )
    assertEquals(24 to 30, selectedFps)
    assertEquals(30 to 30, FrontCameraEnhancer.selectBestSmoothVideoFpsRange(listOf(10 to 20, 30 to 30)))
    assertNull(FrontCameraEnhancer.selectBestSmoothVideoFpsRange(emptyList()))

    // 5. Exposure index maps cleanly within hardware range
    assertEquals(6, FrontCameraEnhancer.toExposureCompensationIndex(0.5f, -12, 12))
    assertEquals(12, FrontCameraEnhancer.toExposureCompensationIndex(1.5f, -12, 12))
  }

  @Test
  fun videoFilterCatalog_containsAll29DistinctRealTimeFiltersWithIdentityOriginalAndRealBeauty() {
    val expected29 = listOf(
      "Original", "Beauty", "Clear", "Fresh", "Smooth", "Glow", "Bright", "Natural",
      "Warm", "Cool", "Vivid", "Cinematic", "Vintage", "Retro", "Sunset", "Dreamy",
      "Soft", "Cream", "Rose", "Blue", "Film", "Black & White", "Mono", "High Contrast",
      "Low Light", "Night", "HDR", "Portrait", "Skin Tone"
    )
    assertEquals(29, VideoFilterCatalog.allFilters.size)
    assertEquals(expected29, VideoFilterCatalog.allFilters.map { it.name })

    // Original / Normal produces exact identity GPU pass-through
    assertTrue(VideoFilterCatalog.toShaderUniforms("Original", 1f).isIdentity)
    assertTrue(VideoFilterCatalog.toShaderUniforms("Normal", 1f).isIdentity)

    // Beauty applies real GPU smoothing, brightness optimization, clarity, and radiant glow
    val beautyUniforms = VideoFilterCatalog.toShaderUniforms("Beauty", 1f)
    assertFalse(beautyUniforms.isIdentity)
    assertTrue(beautyUniforms.smoothAmount > 0.35f)
    assertTrue(beautyUniforms.beautyGlow > 0.30f)
    assertTrue(beautyUniforms.sharpness > 0.15f)
    assertTrue(beautyUniforms.brightness > 0.04f)

    // Manual beauty controls activate GPU shader even on Original
    val manualBeautyUniforms = VideoFilterCatalog.toShaderUniforms(
      filterName = "Original",
      filterIntensity = 1f,
      beauty = BeautySettings(enabled = true, skinSmoothing = 0.6f, brightnessBoost = 0.4f),
      beautyShaderOverride = true
    )
    assertFalse(manualBeautyUniforms.isIdentity)
    assertTrue(manualBeautyUniforms.smoothAmount > 0.2f)

    // Every single one of the 29 filters produces distinct GPU uniforms
    val allUniforms = VideoFilterCatalog.allFilters.map {
      VideoFilterCatalog.toShaderUniforms(it.name, filterIntensity = 1f)
    }
    assertEquals(29, allUniforms.toSet().size)
    assertEquals(1, allUniforms.count { it.isIdentity })

    // Monochrome filters actually zero out saturation and enable grayscale pass
    val bw = VideoFilterCatalog.toShaderUniforms("Black & White", 1f)
    assertEquals(1f, bw.grayscale, 0.001f)
    assertEquals(0f, bw.saturation, 0.001f)
  }

  @Test
  fun videoEffectsCatalog_containsAll45Motion34VisualAnd11ArEffectsWithLiveShaderUniforms() {
    val expectedMotion = listOf(
      "Smooth Motion", "Motion Blur", "Slow Motion", "Fast Motion", "Speed Up",
      "Speed Ramp", "Speed Transition", "Camera Shake", "Micro Shake", "Handheld Shake",
      "Zoom In", "Zoom Out", "Dynamic Zoom", "Punch Zoom", "Zoom Shake",
      "Dolly In", "Dolly Out", "Pan Left", "Pan Right", "Pan Up",
      "Pan Down", "Tilt Up", "Tilt Down", "Spin", "Rotate",
      "3D Rotate", "Bounce", "Pulse", "Wiggle", "Swing",
      "Jitter", "Vibrate", "Floating Motion", "Wave Motion", "Elastic Motion",
      "Shake Zoom", "Spin Zoom", "Blur Motion", "Directional Motion Blur", "Radial Motion Blur",
      "Motion Trail", "Afterimage", "Ghost Trail", "Echo", "Double Vision"
    )
    val expectedVisual = listOf(
      "Flash", "Strobe", "Light Leak", "Lens Flare", "Glow",
      "Neon Glow", "Sparkle", "Glitter", "Bokeh", "Background Blur",
      "Focus Blur", "Vignette", "Film Grain", "Retro Film", "VHS",
      "Glitch", "RGB Shift", "Chromatic Aberration", "Color Flicker", "Screen Flicker",
      "Light Flicker", "Rainbow", "Prism", "Dream", "Soft Glow",
      "Cinematic", "Vintage", "Thermal", "Negative", "Mirror",
      "Kaleidoscope", "Freeze Frame", "Particle Effect", "Dust"
    )

    assertEquals(45, expectedMotion.size)
    assertEquals(34, expectedVisual.size)
    assertEquals(expectedMotion, VideoEffectsCatalog.motionEffects.map { it.name })
    assertEquals(expectedVisual, VideoEffectsCatalog.visualEffects.map { it.name })
    assertEquals(11, VideoEffectsCatalog.arFaceEffects.size)
    assertEquals(90, VideoEffectsCatalog.allEffects.size)
    assertEquals(90, VideoEffectsCatalog.allEffects.map { it.id }.toSet().size)

    // Every Motion & Visual effect has a unique live GPU shaderCode in 1..79
    val shaderEffects = VideoEffectsCatalog.motionEffects + VideoEffectsCatalog.visualEffects
    assertEquals(79, shaderEffects.map { it.shaderCode }.toSet().size)
    assertTrue(shaderEffects.all { it.shaderCode in 1..79 })

    // Temporal buffer flag is set for frame-history effects
    val temporalIds = VideoEffectsCatalog.allEffects.filter { it.needsTemporalBuffer }.map { it.name }.toSet()
    assertEquals(setOf("Motion Trail", "Afterimage", "Ghost Trail", "Echo", "Freeze Frame"), temporalIds)

    // Null effect yields identity shader uniforms (code 0)
    assertEquals(EffectShaderCode.NONE, VideoEffectsCatalog.toEffectUniforms(null, 1f).effectCode)

    // Non-null effect clamps intensity into 0.1..1.0 and preserves shaderCode
    val kaleido = VideoEffectsCatalog.visualEffects.first { it.name == "Kaleidoscope" }
    val uniforms = VideoEffectsCatalog.toEffectUniforms(kaleido, 0.85f)
    assertEquals(EffectShaderCode.KALEIDOSCOPE, uniforms.effectCode)
    assertEquals(0.85f, uniforms.intensity, 0.001f)

    // Speed effects advertise expected multipliers
    assertEquals(0.5f, VideoEffectsCatalog.motionEffects.first { it.name == "Slow Motion" }.recommendedSpeed)
    assertEquals(2.0f, VideoEffectsCatalog.motionEffects.first { it.name == "Fast Motion" }.recommendedSpeed)
    assertEquals(2.5f, VideoEffectsCatalog.motionEffects.first { it.name == "Speed Up" }.recommendedSpeed)
    assertEquals(45, VideoEffectsCatalog.effectsForDomain(EffectDomain.MOTION).size)
    assertEquals(34, VideoEffectsCatalog.effectsForDomain(EffectDomain.VISUAL).size)
    assertEquals(11, VideoEffectsCatalog.effectsForDomain(EffectDomain.AR_FACE).size)
  }

  @Test
  fun videoPlayerPool_usesFastStartBufferAndHttpCache() {
    val cfg = BladeVideoPlayerPool.fastLoadControlConfig()
    assertTrue(cfg.bufferForPlaybackMs in 150..350)
    assertTrue(cfg.bufferForPlaybackAfterRebufferMs <= 600)
    assertTrue(cfg.minBufferMs >= 3_000)
    assertTrue(cfg.maxBufferMs >= 15_000)

    assertTrue(BladeVideoPlayerPool.shouldUseMediaCache("https://cdn.example.com/clip.mp4"))
    assertTrue(BladeVideoPlayerPool.shouldUseMediaCache("  http://example.com/clip.mp4 "))
    assertFalse(BladeVideoPlayerPool.shouldUseMediaCache("file:///tmp/recorded.mp4"))
    assertFalse(BladeVideoPlayerPool.shouldUseMediaCache("content://media/external/video/12"))

    BladeVideoPlayerPool.cacheAspectRatio("https://cdn.example.com/vertical.mp4", 9f / 16f)
    assertEquals(9f / 16f, BladeVideoPlayerPool.getCachedAspectRatio("https://cdn.example.com/vertical.mp4") ?: 0f, 0.001f)
    BladeVideoPlayerPool.cacheAspectRatio("", 1f)
    BladeVideoPlayerPool.cacheAspectRatio("https://cdn.example.com/bad.mp4", -1f)
    assertEquals(null, BladeVideoPlayerPool.getCachedAspectRatio("https://cdn.example.com/bad.mp4"))
  }

  @Test
  fun cameraEffectFallbackEngine_computesDistinctMotionTransformsAndBlurAndAliases() {
    // NONE returns exact identity
    val identity = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.NONE, 1f, 1.25f)
    assertTrue(identity.isIdentity)

    // Shake transforms translation & rotation over time
    val shake = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.CAMERA_SHAKE, 1f, 0.37f)
    assertFalse(shake.isIdentity)
    assertTrue(shake.scaleX > 1.0f)
    assertNotEquals(0f, shake.translationXFraction)
    assertNotEquals(0f, shake.rotationZDeg)

    // Zoom In & Punch Zoom scale above 1.0
    val zoomIn = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.ZOOM_IN, 1f, 1.2f)
    assertFalse(zoomIn.isIdentity)
    assertTrue(zoomIn.scaleX > 1.05f && zoomIn.scaleY > 1.05f)

    val punchZoom = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.PUNCH_ZOOM, 1f, 0.05f)
    assertFalse(punchZoom.isIdentity)
    assertTrue(punchZoom.scaleX > 1.10f)

    // Pan Left & Pan Right shift in opposite directions at t = 0
    val panLeft = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.PAN_LEFT, 1f, 0.1f)
    val panRight = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.PAN_RIGHT, 1f, 0.1f)
    assertFalse(panLeft.isIdentity)
    assertFalse(panRight.isIdentity)
    assertTrue(panLeft.translationXFraction > 0f)
    assertTrue(panRight.translationXFraction < 0f)

    // Spin rotates continuously, Bounce translates vertically, Wave tilts & shifts, Mirror flips X
    val spin = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.SPIN, 1f, 0.5f)
    assertEquals(75f, spin.rotationZDeg, 0.1f)

    val bounce = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.BOUNCE, 1f, 0.35f)
    assertFalse(bounce.isIdentity)
    assertNotEquals(0f, bounce.translationYFraction)

    val wave = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.WAVE_MOTION, 1f, 0.45f)
    assertFalse(wave.isIdentity)
    assertNotEquals(0f, wave.translationXFraction)
    assertNotEquals(0f, wave.rotationZDeg)

    val mirror = CameraEffectFallbackEngine.computeMotionTransform(EffectShaderCode.MIRROR, 1f, 0f)
    assertFalse(mirror.isIdentity)
    assertEquals(-1f, mirror.scaleX, 0.001f)
    assertEquals(1f, mirror.scaleY, 0.001f)

    // Continuous animation checks
    assertFalse(CameraEffectFallbackEngine.requiresContinuousAnimation(EffectShaderCode.NONE))
    assertTrue(CameraEffectFallbackEngine.requiresContinuousAnimation(EffectShaderCode.CAMERA_SHAKE))
    assertTrue(CameraEffectFallbackEngine.requiresContinuousAnimation(EffectShaderCode.VHS))
    assertTrue(CameraEffectFallbackEngine.requiresContinuousAnimation(EffectShaderCode.KALEIDOSCOPE))

    // Blur radii for blur/dream/bokeh vs NONE
    assertEquals(0f, CameraEffectFallbackEngine.computeFallbackBlurDp(EffectShaderCode.NONE, 1f), 0.001f)
    assertTrue(CameraEffectFallbackEngine.computeFallbackBlurDp(EffectShaderCode.BOKEH, 1f) > 5f)
    assertTrue(CameraEffectFallbackEngine.computeFallbackBlurDp(EffectShaderCode.BACKGROUND_BLUR, 1f) > 5f)
    assertTrue(CameraEffectFallbackEngine.computeFallbackBlurDp(EffectShaderCode.FOCUS_BLUR, 1f) > 5f)
    assertTrue(CameraEffectFallbackEngine.computeFallbackBlurDp(EffectShaderCode.MOTION_BLUR, 1f) > 2f)
    assertTrue(CameraEffectFallbackEngine.computeFallbackBlurDp(EffectShaderCode.DREAM, 1f) > 1f)

    // Friendly alias resolution on VideoEffectsCatalog.findByName
    assertEquals(EffectShaderCode.BACKGROUND_BLUR, VideoEffectsCatalog.findByName("Blur")?.shaderCode)
    assertEquals(EffectShaderCode.RAINBOW, VideoEffectsCatalog.findByName("Color Overlay")?.shaderCode)
    assertEquals(EffectShaderCode.CAMERA_SHAKE, VideoEffectsCatalog.findByName("Shake")?.shaderCode)
    assertEquals(EffectShaderCode.PUNCH_ZOOM, VideoEffectsCatalog.findByName("Zoom Pulse")?.shaderCode)
    assertEquals(EffectShaderCode.ZOOM_IN, VideoEffectsCatalog.findByName("Slow Zoom")?.shaderCode)

    // Motion & static visual effects must NOT trigger per-frame ColorMatrix RenderEffect updates
    assertFalse(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.NONE))
    assertFalse(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.CAMERA_SHAKE))
    assertFalse(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.SMOOTH_MOTION))
    assertFalse(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.ZOOM_IN))
    assertFalse(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.SPIN))
    assertFalse(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.VIGNETTE))
    assertFalse(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.BACKGROUND_BLUR))
    assertTrue(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.FLASH))
    assertTrue(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.STROBE))
    assertTrue(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.COLOR_FLICKER))
    assertTrue(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.SCREEN_FLICKER))
    assertTrue(CameraEffectFallbackEngine.requiresTimeVaryingColorMatrix(EffectShaderCode.LIGHT_FLICKER))
  }

  @Test
  fun cameraPreviewPipelinePolicy_neverAttachesBlockingSurfaceProcessorForLiveFiltersOrEffects() {
    assertFalse(com.example.ui.screens.create.CameraPreviewPipelinePolicy.USE_BLOCKING_SURFACE_PROCESSOR)
    assertFalse(com.example.ui.screens.create.CameraPreviewPipelinePolicy.shouldAttachCameraEffectForLiveFilterOrEffect())
  }

  @Test
  fun videoExportEngine_scalePcm16Sample_scalesAndClampsCleanly() {
    assertEquals(0.toShort(), VideoExportEngine.scalePcm16Sample(12000, 0f))
    assertEquals(5000.toShort(), VideoExportEngine.scalePcm16Sample(10000, 0.5f))
    assertEquals((-5000).toShort(), VideoExportEngine.scalePcm16Sample((-10000).toShort(), 0.5f))
    assertEquals(Short.MAX_VALUE, VideoExportEngine.scalePcm16Sample(Short.MAX_VALUE, 1.5f))
    assertEquals(Short.MIN_VALUE, VideoExportEngine.scalePcm16Sample(Short.MIN_VALUE, 1.5f))
  }

  @Test
  fun videoExportEngine_overlayNdcMappingAndSilentWavOffset_produceAccurateCoordinatesAndRiffWav() {
    val (cx, cy) = VideoExportEngine.mapOverlayNormalizedToNdc(0.5f, 0.5f)
    assertEquals(0f, cx, 0.001f)
    assertEquals(0f, cy, 0.001f)

    val (tlx, tly) = VideoExportEngine.mapOverlayNormalizedToNdc(0f, 0f)
    assertEquals(-1f, tlx, 0.001f)
    assertEquals(1f, tly, 0.001f)

    val (brx, bry) = VideoExportEngine.mapOverlayNormalizedToNdc(1f, 1f)
    assertEquals(1f, brx, 0.001f)
    assertEquals(-1f, bry, 0.001f)

    val tmpDir = java.nio.file.Files.createTempDirectory("blade_wav_test").toFile()
    try {
      assertNull(VideoExportEngine.createSilentWavFile(tmpDir, 0L))
      val wav = VideoExportEngine.createSilentWavFile(tmpDir, 1_000L)!!
      assertTrue(wav.exists())
      val bytes = wav.readBytes()
      // 44-byte RIFF/WAVE header + 1s * 44100 samples * 2 bytes
      assertEquals(44 + 88_200, bytes.size)
      assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
      assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
    } finally {
      tmpDir.deleteRecursively()
    }
  }

  @Test
  fun cameraIdentityCheckAndPreferredQualitySelector_behaveCleanlyWithoutBlockingOrEmptyProfiles() {
    assertTrue(
      CameraEffectFallbackEngine.isIdentityVisualAdjustment(
        filterName = "Original",
        filterIntensity = 1f,
        effectCode = EffectShaderCode.NONE,
        effectIntensity = 1f,
        beauty = BeautySettings(enabled = true),
        beautyShaderOverride = false
      )
    )
    assertFalse(
      CameraEffectFallbackEngine.isIdentityVisualAdjustment(
        filterName = "Warm",
        filterIntensity = 1f,
        effectCode = EffectShaderCode.NONE,
        effectIntensity = 1f,
        beauty = BeautySettings(),
        beautyShaderOverride = false
      )
    )

    // Preferred quality selector picks FHD when available or falls back gracefully when profiles are sparse
    val withFhd = com.example.ui.screens.create.resolvePreferredQualitySelector(
      listOf(androidx.camera.video.Quality.SD, androidx.camera.video.Quality.HD, androidx.camera.video.Quality.FHD)
    )
    val emptyProfiles = com.example.ui.screens.create.resolvePreferredQualitySelector(emptyList())
    assertTrue(withFhd != emptyProfiles)
  }

  @Test
  fun serverModerationContract_coversPornSexualNormalSportsEducationalAndBypassAttempt() {
    // 1. Explicit pornographic video -> BLOCK
    val pornMeta = VideoContentModerator.checkMetadataSafety(
      title = "Hardcore Porn Clip",
      caption = "Explicit pornography #xxx",
      location = "",
      fileName = "hardcore_porn.mp4"
    )
    assertTrue(pornMeta is ModerationResult.Block)
    val pornServer = VideoContentModerator.evaluateServerModerationResponse(
      httpCode = 422,
      decision = "BLOCK",
      status = "rejected",
      reason = VideoContentModerator.BLOCKED_MESSAGE
    )
    assertTrue(pornServer is ModerationResult.Block)
    assertEquals(VideoContentModerator.BLOCKED_MESSAGE, (pornServer as ModerationResult.Block).reason)

    // 2. Explicit sexual video -> BLOCK
    val sexualMeta = VideoContentModerator.checkMetadataSafety(
      title = "Private Clip",
      caption = "Sexually explicit intercourse scene",
      location = "",
      fileName = "explicit_sexual_act.mp4"
    )
    assertTrue(sexualMeta is ModerationResult.Block)
    val sexualServer = VideoContentModerator.evaluateServerModerationResponse(
      httpCode = 422,
      decision = "BLOCK",
      status = "rejected"
    )
    assertTrue(sexualServer is ModerationResult.Block)

    // 3. Normal everyday video -> ALLOW
    val everydayMeta = VideoContentModerator.checkMetadataSafety(
      title = "Evening Tea & Rain in Dhaka",
      caption = "Peaceful rooftop walk with friends #vlog #everyday",
      location = "Dhaka",
      fileName = "evening_tea_vlog.mp4"
    )
    assertTrue(everydayMeta is ModerationResult.Allow)
    val everydayServer = VideoContentModerator.evaluateServerModerationResponse(
      httpCode = 200,
      decision = "ALLOW",
      status = "approved"
    )
    assertTrue(everydayServer is ModerationResult.Allow)

    // 4. Sports and fitness video -> ALLOW
    val sportsFitnessMeta = VideoContentModerator.checkMetadataSafety(
      title = "Football & Morning Abs Fitness",
      caption = "Workout training, running legs & gym routine #sports #fitness",
      location = "Sylhet",
      fileName = "gym_abs_football.mp4"
    )
    assertTrue(sportsFitnessMeta is ModerationResult.Allow)

    // 5. Educational and non-sexual video -> ALLOW
    val eduMeta = VideoContentModerator.checkMetadataSafety(
      title = "Human Biology & Reproductive Health Class",
      caption = "Science lecture on anatomy and physics #education #science",
      location = "University Campus",
      fileName = "biology_lecture_01.mp4"
    )
    assertTrue(eduMeta is ModerationResult.Allow)

    // 6. Direct upload bypass attempt & 6-status moderation contract:
    // - CreateVideoRequest defaults moderationStatus to "approved" for direct publishing
    val req = CreateVideoRequest(
      userId = "usr_1",
      videoUrl = "https://proj.supabase.co/storage/v1/object/public/videos/usr_1/clip.mp4",
      caption = "Normal caption",
      hashtags = emptyList(),
      category = "All",
      location = "",
      privacy = "public"
    )
    assertEquals("approved", req.moderationStatus)

    // - Every non-approved status (pending, processing, review_required, failed) NEVER auto-allows
    listOf("pending", "processing", "review_required", "failed").forEach { status ->
      val res = VideoContentModerator.evaluateServerModerationResponse(
        httpCode = if (status == "failed") 500 else 200,
        decision = "REVIEW",
        status = status,
        errorCode = if (status == "failed") "MODERATION_SCAN_FAILED" else null,
        message = "Kept private ($status)"
      )
      assertTrue("Status '$status' must stay non-public Review, got $res", res is ModerationResult.Review)
    }

    // - Missing AI secret (503) / undeployed function (404) must NEVER auto-allow
    val missingSecret = VideoContentModerator.evaluateServerModerationResponse(
      httpCode = 503,
      decision = "REVIEW",
      status = "failed",
      errorCode = "MISSING_AI_MODERATION_SECRET",
      message = "Server-side AI moderation credential is not configured."
    )
    assertTrue(missingSecret is ModerationResult.Review)

    val undeployedFn = VideoContentModerator.evaluateServerModerationResponse(
      httpCode = 404,
      decision = null,
      status = null
    )
    assertTrue(undeployedFn is ModerationResult.Review)

    // - ServerModerationRequest/Response Moshi serialization round-trip (with staging & job metadata)
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val reqAdapter = moshi.adapter(com.example.data.model.ServerModerationRequest::class.java)
    val reqJson = reqAdapter.toJson(
      com.example.data.model.ServerModerationRequest(
        videoId = "vid_99",
        requestedPrivacy = "public",
        frameImagesBase64 = listOf("ZmFrZWZyYW1l"),
        stagingVideoPath = "usr_1/vid_99.mp4",
        stagingThumbPath = "usr_1/thumb_99.jpg",
        videoDurationMs = 45_000L
      )
    )
    assertTrue(reqJson.contains("\"video_id\":\"vid_99\""))
    assertTrue(reqJson.contains("\"requested_privacy\":\"public\""))
    assertTrue(reqJson.contains("\"frame_images_base64\":[\"ZmFrZWZyYW1l\"]"))
    assertTrue(reqJson.contains("\"staging_video_path\":\"usr_1/vid_99.mp4\""))
    assertTrue(reqJson.contains("\"video_duration_ms\":45000"))

    val respAdapter = moshi.adapter(com.example.data.model.ServerModerationResponse::class.java)
    val parsedResp = respAdapter.fromJson(
      """{"decision":"ALLOW","status":"approved","privacy":"public","job_id":"job_1","frames_scanned":12,"video_url":"https://proj.supabase.co/storage/v1/object/public/videos/usr_1/vid_99.mp4","provider":"openai-omni-moderation"}"""
    )!!
    assertEquals("ALLOW", parsedResp.decision)
    assertEquals("approved", parsedResp.status)
    assertEquals("public", parsedResp.privacy)
    assertEquals("job_1", parsedResp.jobId)
    assertEquals(12, parsedResp.framesScanned)
    assertTrue(parsedResp.videoUrl?.contains("/object/public/videos/") == true)
  }

  @Test
  fun feedRotationAndWatchHistoryRpcDtos_serializeExpectedSnakeCaseFields() {
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val feedReqAdapter = moshi.adapter(com.example.data.model.PersonalizedFeedRpcRequest::class.java)
    val feedReqJson = feedReqAdapter.toJson(
      com.example.data.model.PersonalizedFeedRpcRequest(
        feedType = "for_you",
        limit = 25,
        anchorVideoId = "11111111-1111-1111-1111-111111111111",
        excludeIds = listOf("22222222-2222-2222-2222-222222222222"),
        recentRelatedCount = 3
      )
    )
    assertTrue(feedReqJson.contains("\"p_feed_type\":\"for_you\""))
    assertTrue(feedReqJson.contains("\"p_limit\":25"))
    assertTrue(feedReqJson.contains("\"p_anchor_video_id\":\"11111111-1111-1111-1111-111111111111\""))
    assertTrue(feedReqJson.contains("\"p_exclude_ids\":[\"22222222-2222-2222-2222-222222222222\"]"))
    assertTrue(feedReqJson.contains("\"p_recent_related_count\":3"))

    val watchReqAdapter = moshi.adapter(com.example.data.model.RecordVideoWatchRpcRequest::class.java)
    val watchReqJson = watchReqAdapter.toJson(
      com.example.data.model.RecordVideoWatchRpcRequest(
        videoId = "11111111-1111-1111-1111-111111111111",
        feedType = "following",
        watchDurationMs = 9500L,
        completed = true,
        signalWeight = 3
      )
    )
    assertTrue(watchReqJson.contains("\"p_video_id\":\"11111111-1111-1111-1111-111111111111\""))
    assertTrue(watchReqJson.contains("\"p_feed_type\":\"following\""))
    assertTrue(watchReqJson.contains("\"p_watch_duration_ms\":9500"))
    assertTrue(watchReqJson.contains("\"p_completed\":true"))
    assertTrue(watchReqJson.contains("\"p_signal_weight\":3"))

    val rotAdapter = moshi.adapter(com.example.data.model.FeedRotationStateDto::class.java)
    val rotDto = rotAdapter.fromJson("""{"current_rotation":2,"unseen_count":47,"total_eligible":100}""")!!
    assertEquals(2, rotDto.currentRotation)
    assertEquals(47L, rotDto.unseenCount)
    assertEquals(100L, rotDto.totalEligible)
  }

  private fun buildTestJwt(expEpochSeconds: Long): String {
    val encoder = java.util.Base64.getUrlEncoder().withoutPadding()
    val header = encoder.encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray(Charsets.UTF_8))
    val payload = encoder.encodeToString("""{"sub":"user_1","exp":$expEpochSeconds}""".toByteArray(Charsets.UTF_8))
    return "$header.$payload.signature"
  }

  private fun rgb(r: Int, g: Int, b: Int): Int {
    return (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
  }
}
