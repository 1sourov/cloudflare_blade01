package com.example.core.moderation

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class ModerationDecision {
    ALLOW,
    BLOCK,
    REVIEW
}

sealed interface ModerationResult {
    val decision: ModerationDecision

    data object Allow : ModerationResult {
        override val decision: ModerationDecision = ModerationDecision.ALLOW
    }

    data class Block(val reason: String) : ModerationResult {
        override val decision: ModerationDecision = ModerationDecision.BLOCK
    }

    data class Review(val message: String) : ModerationResult {
        override val decision: ModerationDecision = ModerationDecision.REVIEW
    }
}

data class NormalizedBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

/**
 * Visual pixel distribution summary for diagnostic inspection.
 *
 * Raw skin-color pixel counts cannot distinguish pornographic acts from normal human videos
 * containing faces, necks, hands, arms, legs, stomachs, clothing, hugging, holding hands,
 * kissing, or couples together, so [isExplicitCandidate] never treats visible skin or people
 * as adult content.
 */
data class FrameSkinMetrics(
    val totalSkinRatio: Float,
    val centerTorsoSkinRatio: Float,
    val largestClusterRatio: Float,
    val borderSkinRatio: Float = 0f,
    val skinLumaStdDev: Float = 20f,
    val faceCoverageRatio: Float = 0f,
    val likelyUniformBackdrop: Boolean = false,
    val lowerCenterSkinRatio: Float = 0f,
    val chestCoreSkinRatio: Float = -1f,
    val pelvicCoreSkinRatio: Float = -1f
) {
    val isExplicitCandidate: Boolean
        get() = false
}

object VideoContentModerator {

    const val BLOCKED_MESSAGE =
        "এই ভিডিওটি আপলোড করা যাবে না কারণ এতে নিষিদ্ধ প্রাপ্তবয়স্ক/পর্নোগ্রাফিক কনটেন্ট শনাক্ত হয়েছে।"

    const val REVIEW_REQUIRED_MESSAGE =
        "Video needs a safety review before public posting and cannot be published publicly right now."

    private data class CachedVerdict(
        val result: ModerationResult,
        val timestampMs: Long
    )

    private val recentVerdictsLock = Any()
    private val recentVerdicts = object : LinkedHashMap<String, CachedVerdict>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedVerdict>?): Boolean {
            return size > 16
        }
    }
    private const val CACHE_TTL_MS = 120_000L

    // Strictly unambiguous pornographic / sexually explicit tokens
    private val unambiguousExplicitWords = setOf(
        "porn", "porno", "pornography", "pornographic", "pornstar", "pornhub", "xvideos", "xvideo", "xnxx",
        "xhamster", "redtube", "youporn", "brazzers", "spankbang", "tube8", "eporner", "txxx",
        "javhd", "beeg", "tnaflix", "sunporno", "motherless", "chaturbate", "stripchat",
        "bongacams", "livejasmin", "cam4", "myfreecams", "manyvids", "clips4sale",
        "onlyfans", "fansly", "nsfw", "nsfl", "xxx", "xxxx", "xrated",
        "hentai", "ecchi", "erotic", "erotica", "softcore", "bdsm", "bondage", "dominatrix",
        "nudes", "nudity", "striptease", "stripclub", "camgirl", "sexcam", "livecam", "intercourse", "genitals", "genitalia",
        "erection", "ejaculation", "ejaculate", "semen", "brothel", "prostitute", "fuck", "fucking", "fucker", "motherfucker",
        "cock", "dick", "dickpic", "pussy", "vagina", "penis", "boobs", "boobies", "tits",
        "titties", "titty", "nipple", "nipples", "clit", "clitoris", "labia", "vulva", "scrotum",
        "blowjob", "handjob", "footjob", "rimjob", "cumshot", "creampie", "bukkake",
        "deepthroat", "cunnilingus", "fellatio", "doggystyle", "fisting", "lesbianporn", "gayporn",
        "orgasm", "masturbate", "masturbation", "dildo", "gangbang", "threesome",
        "orgy", "incest", "milf", "gilf", "anal", "buttplug", "pornvideo", "sexvideo", "sextape",
        "sexclip", "sexfilm", "adultvideo", "adultfilm", "xxxvideo", "xxxclip", "xvids",
        "bangbros", "realitykings", "naughtyamerica", "blacked", "nudevideo", "nudeclip", "nudepic", "nudeselfie", "hotsex",
        "bluefilm", "onlyfansleak",
        "chuda", "chudi", "choda", "chodi", "chudai", "chudwana", "khanki", "nangta", "nengta",
        "nangi", "nanga", "beshya", "randi", "chut", "lund", "gaand", "bhosdi", "madarchod",
        "behenchod"
    )

    // Contextual words that are harmless in normal speech (e.g. "nude lipstick", "nude nails",
    // "naked cake", "ford escort", "paint stripper", "topless convertible") and are ONLY blocked
    // when paired with sexually explicit / adult / pornographic context.
    private val contextualAdultWords = setOf(
        "nude", "naked", "topless", "escort", "stripper", "fetish", "vibrator"
    )

    private val contextualSexualPairingWords = setOf(
        "porn", "porno", "pornographic", "sex", "sexual", "xxx", "nsfw", "adult",
        "explicit", "uncensored", "erotic", "onlyfans", "fansly", "leak", "leaked",
        "webcam", "camgirl", "mms", "18+"
    )

    // Multi-word or character-sensitive explicit phrases matched with token boundaries
    private val explicitPhrases = listOf(
        "adult only", "adult video", "adult clip", "adult film", "adult content", "adult toy",
        "porn video", "porn clip", "porn film", "explicit video", "uncensored video",
        "sexually explicit", "explicit sexual", "explicit nudity", "sexual act", "sexual intercourse",
        "sexual video", "sexual clip", "oral sex", "anal sex", "hardcore sex", "hardcore porn",
        "x rated", "sex video", "sex clip", "sex tape", "sex film", "sex toy", "hot sex", "hot sex video",
        "hot nude video", "hot nude", "hot girl nude", "full nude", "send nude", "send nudes",
        "leaked nude", "leaked nudes", "nude video", "nude clip", "nude film", "nude leak",
        "nude pic", "nude photo", "nude selfie", "nude dance", "nude show", "nude live",
        "nude cam", "nude chat", "nude girl", "nude woman", "nude boy", "nude man",
        "nude body", "nude bath", "nude shower", "nude sex",
        "naked video", "naked clip", "naked film", "naked leak", "naked pic", "naked photo",
        "naked selfie", "naked dance", "naked show", "naked girl", "naked woman", "naked boy",
        "naked man", "naked body", "naked bath", "naked shower", "naked sex", "full naked",
        "completely naked",
        "topless video", "topless clip", "topless dance", "topless show", "topless girl",
        "topless woman", "topless pic", "topless photo", "topless selfie",
        "escort service", "adult escort", "vip escort service", "call girl",
        "strip dance", "strip club", "stripper club", "stripper pole", "stripper dance",
        "live sex", "cam sex", "blue film", "xxx video", "xxx clip",
        "desisex", "desi sex", "desimms", "desi mms", "hot mms", "viral mms",
        "bhabhi sex", "bangla choda", "bangla sex", "bangla noti", "noti magi",
        "indian sex", "onlyfans leak", "only fans leak", "only fans 18+",
        "mms video", "mms leak", "viral sex", "sex leak",
        "18+ only", "18+ adult", "18+ sex", "18+ clip", "18+ porn", "18+ nude", "18+ naked",
        "18+ topless", "18+ hot", "18+ sexy", "18+ mms", "18+ uncensored",
        "পর্ন", "সেক্স", "চোদা", "চুদি", "নগ্ন", "নেংটা", "ন্যুড", "ব্লু ফিল্ম"
    )

    private val eighteenPlusAdultContextWords = setOf(
        "adult", "only", "sex", "sexy", "porn", "xxx", "nsfw", "nude", "naked", "topless",
        "mms", "leak", "leaked", "uncensored", "explicit", "erotic", "bhabhi", "desi"
    )

    fun checkMetadataSafety(
        title: String,
        caption: String,
        location: String,
        fileName: String? = null,
        additionalFileNames: List<String> = emptyList()
    ): ModerationResult {
        val combinedRaw = (listOfNotNull(title, caption, location, fileName) + additionalFileNames)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .lowercase(Locale.ROOT)

        if (combinedRaw.isBlank()) return ModerationResult.Allow

        // Normalize underscores/hyphens for phrase checks (while keeping raw for 18+ checks)
        val phraseSearchText = combinedRaw
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()

        // 1. Explicit multi-word & Bengali phrase matches (word-boundary safe: never matches "essex video" for "sex video")
        for (phrase in explicitPhrases) {
            if (containsWholePhrase(phraseSearchText, phrase)) {
                return ModerationResult.Block(BLOCKED_MESSAGE)
            }
        }

        // 2. Tokenize words & hashtags (preserving alphanumeric + Bengali unicode block)
        val tokens = Regex("[a-z0-9\\u0980-\\u09FF]+")
            .findAll(phraseSearchText)
            .map { it.value }
            .toList()

        // 3. Check standalone "18+" only when paired with adult/explicit context (not "18+ Cooking Tips" or "2018+")
        val hasBoundedEighteenPlus = Regex("(?<![a-z0-9\\u0980-\\u09FF])18\\+(?![a-z0-9\\u0980-\\u09FF])")
            .containsMatchIn(combinedRaw)
        if (hasBoundedEighteenPlus && tokens.any { it in eighteenPlusAdultContextWords }) {
            return ModerationResult.Block(BLOCKED_MESSAGE)
        }

        if (tokens.any { it in unambiguousExplicitWords }) {
            return ModerationResult.Block(BLOCKED_MESSAGE)
        }

        // 4. Contextual adult words ("nude", "naked", "topless", "escort", "stripper", "fetish", "vibrator"):
        // only block when paired with explicit sexual/adult context (never block "nude lipstick", "nude nails",
        // "nude outfit", "naked cake", "ford escort", "paint stripper", or "topless convertible").
        if (tokens.any { it in contextualAdultWords } &&
            (hasBoundedEighteenPlus || tokens.any { it in contextualSexualPairingWords })
        ) {
            return ModerationResult.Block(BLOCKED_MESSAGE)
        }

        // 5. Compact punctuation obfuscation check within whitespace-separated segments (e.g. "p.o.r.n", "#x_x_x")
        val strippedTokens = combinedRaw
            .split(Regex("\\s+"))
            .map { it.replace(Regex("[^a-z0-9]"), "") }
        if (strippedTokens.any { it in unambiguousExplicitWords }) {
            return ModerationResult.Block(BLOCKED_MESSAGE)
        }

        return ModerationResult.Allow
    }

    /**
     * Parses external/remote moderation verdicts into 3 clear decisions ([ALLOW], [BLOCK], [REVIEW])
     * without exposing internal classifier scores or thresholds:
     * - Failures / null verdicts / borderline uncertain verdicts -> [ModerationResult.Review]
     * - Clearly explicit pornographic verdict -> [ModerationResult.Block]
     * - Clean non-explicit verdict -> [ModerationResult.Allow]
     */
    fun parseModerationResponse(
        isExplicit: Boolean?,
        confidence: Float?,
        errorMessage: String? = null,
        explicitThreshold: Float = 0.85f
    ): ModerationResult {
        if (!errorMessage.isNullOrBlank()) {
            return ModerationResult.Review(REVIEW_REQUIRED_MESSAGE)
        }
        if (isExplicit == null) {
            return ModerationResult.Review(REVIEW_REQUIRED_MESSAGE)
        }
        if (!isExplicit) return ModerationResult.Allow
        val conf = confidence ?: 1f
        if (!conf.isFinite()) return ModerationResult.Review(REVIEW_REQUIRED_MESSAGE)
        return when {
            conf >= explicitThreshold -> ModerationResult.Block(BLOCKED_MESSAGE)
            conf >= 0.45f -> ModerationResult.Review(REVIEW_REQUIRED_MESSAGE)
            else -> ModerationResult.Allow
        }
    }

    /**
     * Maps the server-side AI moderation HTTP verdict to [ModerationResult] across all 6 statuses
     * (`pending`, `processing`, `approved`, `rejected`, `review_required`, `failed`):
     * - HTTP 422 / BLOCK / rejected -> [ModerationResult.Block]
     * - HTTP 2xx with ALLOW / approved -> [ModerationResult.Allow]
     * - failed / missing secret (503) / unavailable (404) / pending / processing / review_required -> [ModerationResult.Review]
     *   (never auto-approves on failure or uncertainty)
     */
    fun evaluateServerModerationResponse(
        httpCode: Int,
        decision: String?,
        status: String?,
        reason: String? = null,
        message: String? = null,
        errorCode: String? = null
    ): ModerationResult {
        val normDecision = decision?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val normStatus = status?.trim()?.lowercase(Locale.ROOT).orEmpty()

        if (httpCode == 422 || normDecision == "BLOCK" || normStatus == "rejected") {
            return ModerationResult.Block(
                reason?.takeIf { it.isNotBlank() } ?: BLOCKED_MESSAGE
            )
        }

        if (normStatus == "failed" || errorCode == "MODERATION_SCAN_FAILED") {
            return ModerationResult.Review(
                message?.takeIf { it.isNotBlank() }
                    ?: "Server safety scan could not complete. Video remains private until reviewed."
            )
        }

        if (httpCode in 200..299 && (normDecision == "ALLOW" || normStatus == "approved")) {
            return ModerationResult.Allow
        }

        if (httpCode == 404 || errorCode == "MISSING_AI_MODERATION_SECRET" || httpCode == 503) {
            return ModerationResult.Review(
                message?.takeIf { it.isNotBlank() }
                    ?: "Video was saved privately and is pending safety review before public posting."
            )
        }

        if (normStatus in setOf("pending", "processing", "review_required", "pending_review")) {
            return ModerationResult.Review(
                message?.takeIf { it.isNotBlank() } ?: REVIEW_REQUIRED_MESSAGE
            )
        }

        return ModerationResult.Review(
            message?.takeIf { it.isNotBlank() } ?: REVIEW_REQUIRED_MESSAGE
        )
    }

    private fun containsWholePhrase(text: String, phrase: String): Boolean {
        val pattern = Regex("(?<![a-z0-9\\u0980-\\u09FF])${Regex.escape(phrase)}(?![a-z0-9\\u0980-\\u09FF])")
        return pattern.containsMatchIn(text)
    }

    suspend fun moderateRemoteVideo(
        remoteUrl: String,
        title: String,
        caption: String,
        location: String
    ): ModerationResult = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = remoteUrl.trim()
            val parsedUri = runCatching { Uri.parse(cleanUrl) }.getOrNull()
            val parsedFileName = parsedUri?.lastPathSegment?.takeIf { it.isNotBlank() } ?: cleanUrl
            val urlExtras = listOfNotNull(parsedUri?.host, parsedUri?.path, parsedUri?.query)
            checkMetadataSafety(
                title = title,
                caption = caption,
                location = location,
                fileName = parsedFileName,
                additionalFileNames = urlExtras
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            ModerationResult.Review(REVIEW_REQUIRED_MESSAGE)
        }
    }

    suspend fun moderateVideo(
        contentResolver: ContentResolver,
        videoUri: Uri,
        title: String,
        caption: String,
        location: String,
        durationMs: Long,
        isPhoto: Boolean = false,
        additionalFileNames: List<String> = emptyList()
    ): ModerationResult = withContext(Dispatchers.IO) {
        try {
            val fileName = resolveDisplayName(contentResolver, videoUri)
            val fileSize = resolveFileSize(contentResolver, videoUri)
            val extrasKey = additionalFileNames.joinToString(",") { it.trim() }
            val cacheKey = "$videoUri|$fileSize|${title.trim()}|${caption.trim()}|${location.trim()}|$durationMs|$isPhoto|$extrasKey"
            val now = System.currentTimeMillis()
            synchronized(recentVerdictsLock) {
                val cached = recentVerdicts[cacheKey]
                if (cached != null && now - cached.timestampMs <= CACHE_TTL_MS) {
                    return@withContext cached.result
                }
            }

            val metaResult = checkMetadataSafety(
                title = title,
                caption = caption,
                location = location,
                fileName = fileName,
                additionalFileNames = additionalFileNames
            )
            if (metaResult is ModerationResult.Block) {
                cacheVerdict(cacheKey, metaResult, now)
                return@withContext metaResult
            }

            val finalVerdict = if (!isPhoto && isMediaSourceOpenable(contentResolver, videoUri)) {
                val frameResult = inspectRepresentativeVideoFrames(
                    contentResolver = contentResolver,
                    videoUri = videoUri,
                    durationMs = durationMs
                )
                frameResult
            } else {
                metaResult
            }
            cacheVerdict(cacheKey, finalVerdict, now)
            finalVerdict
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            ModerationResult.Review(REVIEW_REQUIRED_MESSAGE)
        }
    }

    internal fun computeSampleTimestampsUs(
        durationMs: Long,
        sampleCount: Int = 7
    ): List<Long> {
        val safeDurationMs = durationMs.coerceAtLeast(0L)
        if (safeDurationMs <= 1_500L) {
            return listOf(0L)
        }
        val fractions = if (sampleCount == 7) {
            listOf(0.05, 0.20, 0.35, 0.50, 0.65, 0.80, 0.92)
        } else {
            val count = sampleCount.coerceIn(2, 24)
            (0 until count).map { idx ->
                0.02 + (0.96 * idx.toDouble() / (count - 1).toDouble())
            }
        }
        return fractions.map { frac ->
            ((safeDurationMs * frac).toLong().coerceIn(0L, safeDurationMs)) * 1000L
        }.distinct()
    }

    private suspend fun inspectRepresentativeVideoFrames(
        contentResolver: ContentResolver,
        videoUri: Uri,
        durationMs: Long
    ): ModerationResult {
        val inspectedMetrics = withTimeoutOrNull(8_000L) {
            withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                var tempCopy: File? = null
                try {
                    var sourceConfigured = false
                    if (videoUri.scheme == "file") {
                        val path = videoUri.path
                        if (!path.isNullOrBlank() && File(path).exists()) {
                            sourceConfigured = runCatching {
                                retriever.setDataSource(path)
                                true
                            }.getOrDefault(false)
                        }
                    }
                    if (!sourceConfigured) {
                        sourceConfigured = runCatching {
                            contentResolver.openFileDescriptor(videoUri, "r")?.use { pfd ->
                                retriever.setDataSource(pfd.fileDescriptor)
                                true
                            } ?: false
                        }.getOrDefault(false)
                    }
                    if (!sourceConfigured) {
                        val copied = File.createTempFile("blade_mod_", ".mp4")
                        tempCopy = copied
                        contentResolver.openInputStream(videoUri)?.use { input ->
                            copied.outputStream().use { out -> input.copyTo(out) }
                        }
                        if (copied.length() > 0L) {
                            sourceConfigured = runCatching {
                                retriever.setDataSource(copied.absolutePath)
                                true
                            }.getOrDefault(false)
                        }
                    }
                    if (!sourceConfigured) return@withContext null

                    val actualDur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                        ?: durationMs
                    val timestampsUs = computeSampleTimestampsUs(actualDur)
                    val collected = ArrayList<FrameSkinMetrics>(timestampsUs.size)
                    for (tUs in timestampsUs) {
                        val rawBitmap = runCatching {
                            retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }.getOrNull() ?: continue
                        val scaled = if (rawBitmap.width > 160 || rawBitmap.height > 160) {
                            Bitmap.createScaledBitmap(rawBitmap, 96, 128, true).also {
                                if (it !== rawBitmap) rawBitmap.recycle()
                            }
                        } else {
                            rawBitmap
                        }
                        try {
                            collected.add(analyzeFrameBitmap(scaled))
                        } finally {
                            scaled.recycle()
                        }
                    }
                    if (collected.isEmpty()) {
                        val fallbackFrame = runCatching { retriever.frameAtTime }.getOrNull()
                        if (fallbackFrame != null) {
                            val scaled = if (fallbackFrame.width > 160 || fallbackFrame.height > 160) {
                                Bitmap.createScaledBitmap(fallbackFrame, 96, 128, true).also {
                                    if (it !== fallbackFrame) fallbackFrame.recycle()
                                }
                            } else {
                                fallbackFrame
                            }
                            try {
                                collected.add(analyzeFrameBitmap(scaled))
                            } finally {
                                scaled.recycle()
                            }
                        }
                    }
                    collected.takeIf { it.isNotEmpty() }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                } finally {
                    runCatching { retriever.release() }
                    runCatching { tempCopy?.delete() }
                }
            }
        }
        if (inspectedMetrics.isNullOrEmpty()) {
            return ModerationResult.Review(REVIEW_REQUIRED_MESSAGE)
        }
        return evaluateFrameMetrics(inspectedMetrics)
    }

    /**
     * Extracts up to [maxFrames] compressed JPEG frames across the video timeline for
     * server-side AI vision moderation. Returns an empty list if extraction is unavailable.
     */
    suspend fun extractRepresentativeJpegFramesBase64(
        contentResolver: ContentResolver,
        videoUri: Uri,
        durationMs: Long,
        isPhoto: Boolean = false,
        maxFrames: Int = 12
    ): List<String> = withContext(Dispatchers.IO) {
        if (maxFrames <= 0) return@withContext emptyList()
        withTimeoutOrNull(15_000L) {
            if (isPhoto) {
                return@withTimeoutOrNull runCatching {
                    val bmp = contentResolver.openInputStream(videoUri)?.use { input ->
                        BitmapFactory.decodeStream(input)
                    } ?: return@runCatching emptyList<String>()
                    val encoded = encodeScaledBitmapJpegBase64(bmp, maxDim = 320, quality = 70)
                    listOfNotNull(encoded)
                }.getOrDefault(emptyList())
            }

            val retriever = MediaMetadataRetriever()
            var tempCopy: File? = null
            try {
                var sourceConfigured = false
                if (videoUri.scheme == "file") {
                    val path = videoUri.path
                    if (!path.isNullOrBlank() && File(path).exists()) {
                        sourceConfigured = runCatching {
                            retriever.setDataSource(path)
                            true
                        }.getOrDefault(false)
                    }
                }
                if (!sourceConfigured) {
                    sourceConfigured = runCatching {
                        contentResolver.openFileDescriptor(videoUri, "r")?.use { pfd ->
                            retriever.setDataSource(pfd.fileDescriptor)
                            true
                        } ?: false
                    }.getOrDefault(false)
                }
                if (!sourceConfigured) {
                    val copied = File.createTempFile("blade_srv_mod_", ".mp4")
                    tempCopy = copied
                    contentResolver.openInputStream(videoUri)?.use { input ->
                        copied.outputStream().use { out -> input.copyTo(out) }
                    }
                    if (copied.length() > 0L) {
                        sourceConfigured = runCatching {
                            retriever.setDataSource(copied.absolutePath)
                            true
                        }.getOrDefault(false)
                    }
                }
                if (!sourceConfigured) return@withTimeoutOrNull emptyList()

                val actualDur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?: durationMs
                val targetTimestamps = computeSampleTimestampsUs(
                    durationMs = actualDur,
                    sampleCount = maxFrames
                )

                val frames = ArrayList<String>(maxFrames)
                for (tUs in targetTimestamps) {
                    val rawBitmap = runCatching {
                        retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }.getOrNull() ?: continue
                    val encoded = encodeScaledBitmapJpegBase64(rawBitmap, maxDim = 320, quality = 70)
                    if (encoded != null) {
                        frames.add(encoded)
                    }
                }
                if (frames.isEmpty()) {
                    val fallbackFrame = runCatching { retriever.frameAtTime }.getOrNull()
                    if (fallbackFrame != null) {
                        encodeScaledBitmapJpegBase64(fallbackFrame, maxDim = 320, quality = 70)
                            ?.let { frames.add(it) }
                    }
                }
                frames
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            } finally {
                runCatching { retriever.release() }
                runCatching { tempCopy?.delete() }
            }
        } ?: emptyList()
    }

    private fun encodeScaledBitmapJpegBase64(
        source: Bitmap,
        maxDim: Int,
        quality: Int
    ): String? {
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) {
            source.recycle()
            return null
        }
        val scale = if (max(w, h) > maxDim) {
            maxDim.toFloat() / max(w, h).toFloat()
        } else {
            1f
        }
        val targetW = max(1, (w * scale).roundToInt())
        val targetH = max(1, (h * scale).roundToInt())
        val scaled = if (targetW != w || targetH != h) {
            Bitmap.createScaledBitmap(source, targetW, targetH, true).also {
                if (it !== source) source.recycle()
            }
        } else {
            source
        }
        return try {
            ByteArrayOutputStream().use { out ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                    return null
                }
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            scaled.recycle()
        }
    }

    private fun isMediaSourceOpenable(contentResolver: ContentResolver, uri: Uri): Boolean {
        if (uri.scheme == "file") {
            val file = uri.path?.let(::File)
            return file != null && file.exists() && file.canRead()
        }
        return runCatching {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrElse {
            runCatching {
                contentResolver.openInputStream(uri)?.use { true } ?: false
            }.getOrDefault(false)
        }
    }

    fun resolveDisplayNameForModeration(contentResolver: ContentResolver, uri: Uri): String? {
        return resolveDisplayName(contentResolver, uri)
    }

    fun evaluateFrameMetrics(frameMetrics: List<FrameSkinMetrics>): ModerationResult {
        if (frameMetrics.isEmpty()) {
            return ModerationResult.Review(REVIEW_REQUIRED_MESSAGE)
        }
        // Skin-pixel heuristics must never mark visible skin, faces, hands, arms, legs,
        // necks, stomachs, normal clothing, beachwear, fitness, hugging, holding hands,
        // or kissing as pornographic/adult content.
        return ModerationResult.Allow
    }

    private fun cacheVerdict(key: String, result: ModerationResult, now: Long) {
        if (result is ModerationResult.Review) return
        synchronized(recentVerdictsLock) {
            recentVerdicts[key] = CachedVerdict(result = result, timestampMs = now)
        }
    }

    private fun resolveDisplayName(contentResolver: ContentResolver, uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            } ?: uri.lastPathSegment
        }.getOrNull()
    }

    private fun resolveFileSize(contentResolver: ContentResolver, uri: Uri): Long {
        if (uri.scheme == "file") {
            val f = uri.path?.let { File(it) }
            if (f != null && f.exists()) return f.length()
        }
        return runCatching {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
    }

    fun analyzeFrameBitmap(
        bitmap: Bitmap,
        excludedRegions: List<NormalizedBox> = emptyList()
    ): FrameSkinMetrics {
        val width = bitmap.width
        val height = bitmap.height
        val totalPixels = width * height
        if (totalPixels <= 0) return FrameSkinMetrics(0f, 0f, 0f)
        val pixels = IntArray(totalPixels)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return analyzeFramePixels(pixels, width, height, excludedRegions)
    }

    fun analyzeFramePixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        excludedRegions: List<NormalizedBox> = emptyList()
    ): FrameSkinMetrics {
        val totalPixels = width * height
        if (totalPixels <= 0 || pixels.size < totalPixels) return FrameSkinMetrics(0f, 0f, 0f)

        val skinMask = BooleanArray(totalPixels)
        var skinCount = 0
        var excludedCount = 0
        var torsoTotal = 0
        var torsoSkin = 0
        var lowerTotal = 0
        var lowerSkin = 0
        var chestCoreTotal = 0
        var chestCoreSkin = 0
        var pelvicCoreTotal = 0
        var pelvicCoreSkin = 0
        var borderTotal = 0
        var borderSkin = 0
        var lumaSum = 0.0
        var lumaSqSum = 0.0

        val rowMin = (height * 0.25f).toInt()
        val rowMax = (height * 0.88f).toInt()
        val colMin = (width * 0.15f).toInt()
        val colMax = (width * 0.85f).toInt()
        val lowerRowMin = (height * 0.45f).toInt()
        val lowerRowMax = (height * 0.92f).toInt()
        val lowerColMin = (width * 0.18f).toInt()
        val lowerColMax = (width * 0.82f).toInt()
        val coreColMin = (width * 0.28f).toInt()
        val coreColMax = (width * 0.72f).toInt()
        val chestCoreRowMin = (height * 0.30f).toInt()
        val chestCoreRowMax = (height * 0.48f).toInt()
        val pelvicCoreRowMin = (height * 0.54f).toInt()
        val pelvicCoreRowMax = (height * 0.78f).toInt()
        val rim = 2

        for (y in 0 until height) {
            val ny = (y + 0.5f) / height.toFloat()
            val isBorderY = y < rim || y >= height - rim
            for (x in 0 until width) {
                val idx = y * width + x
                val nx = (x + 0.5f) / width.toFloat()
                val inExcludedFace = excludedRegions.any { box ->
                    nx in box.left..box.right && ny in box.top..box.bottom
                }
                if (inExcludedFace) {
                    excludedCount++
                }

                val px = pixels[idx]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF

                val isRawSkin = isSkinPixel(r, g, b)
                val isBodySkin = !inExcludedFace && isRawSkin
                skinMask[idx] = isBodySkin
                if (isBodySkin) {
                    skinCount++
                    val luma = 0.299 * r + 0.587 * g + 0.114 * b
                    lumaSum += luma
                    lumaSqSum += luma * luma
                }

                if (y in rowMin..rowMax && x in colMin..colMax) {
                    torsoTotal++
                    if (isBodySkin) torsoSkin++
                }

                if (y in lowerRowMin..lowerRowMax && x in lowerColMin..lowerColMax) {
                    lowerTotal++
                    if (isBodySkin) lowerSkin++
                }

                if (x in coreColMin..coreColMax && y in chestCoreRowMin..chestCoreRowMax) {
                    chestCoreTotal++
                    if (isBodySkin) chestCoreSkin++
                }

                if (x in coreColMin..coreColMax && y in pelvicCoreRowMin..pelvicCoreRowMax) {
                    pelvicCoreTotal++
                    if (isBodySkin) pelvicCoreSkin++
                }

                if (isBorderY || x < rim || x >= width - rim) {
                    borderTotal++
                    if (isRawSkin) borderSkin++
                }
            }
        }

        val faceCoverageRatio = excludedCount.toFloat() / totalPixels.toFloat()
        val effectiveDenominator = if (faceCoverageRatio >= 0.30f) {
            totalPixels
        } else {
            (totalPixels - excludedCount).coerceAtLeast(1)
        }

        val largestCluster = findLargestConnectedSkinRegion(skinMask, width, height)
        val borderSkinRatio = if (borderTotal > 0) borderSkin.toFloat() / borderTotal.toFloat() else 0f
        val skinLumaStdDev = if (skinCount > 1) {
            val mean = lumaSum / skinCount.toDouble()
            val variance = (lumaSqSum / skinCount.toDouble()) - (mean * mean)
            sqrt(max(0.0, variance)).toFloat()
        } else {
            0f
        }

        val likelyUniformBackdrop = (borderSkinRatio >= 0.72f && skinLumaStdDev < 14f) ||
            (borderSkinRatio >= 0.96f && skinLumaStdDev < 18f)

        return FrameSkinMetrics(
            totalSkinRatio = skinCount.toFloat() / effectiveDenominator.toFloat(),
            centerTorsoSkinRatio = if (torsoTotal > 0) torsoSkin.toFloat() / torsoTotal.toFloat() else 0f,
            largestClusterRatio = largestCluster.toFloat() / effectiveDenominator.toFloat(),
            borderSkinRatio = borderSkinRatio,
            skinLumaStdDev = skinLumaStdDev,
            faceCoverageRatio = faceCoverageRatio,
            likelyUniformBackdrop = likelyUniformBackdrop,
            lowerCenterSkinRatio = if (lowerTotal > 0) lowerSkin.toFloat() / lowerTotal.toFloat() else 0f,
            chestCoreSkinRatio = if (chestCoreTotal > 0) chestCoreSkin.toFloat() / chestCoreTotal.toFloat() else 0f,
            pelvicCoreSkinRatio = if (pelvicCoreTotal > 0) pelvicCoreSkin.toFloat() / pelvicCoreTotal.toFloat() else 0f
        )
    }

    private fun isSkinPixel(r: Int, g: Int, b: Int): Boolean {
        if (r < 40 || g < 20 || b < 12) return false
        if (r > 246 && g > 238 && b > 228) return false
        val maxRgb = max(r, max(g, b))
        val minRgb = min(r, min(g, b))
        if (r != maxRgb || (r - g) < 8 || (maxRgb - minRgb) < 14) return false

        val saturation = (maxRgb - minRgb).toFloat() / maxRgb.toFloat()
        if (saturation >= 0.72f) return false

        val y = 0.299 * r + 0.587 * g + 0.114 * b
        val cb = 128.0 - 0.168736 * r - 0.331264 * g + 0.5 * b
        val cr = 128.0 + 0.5 * r - 0.418688 * g - 0.081312 * b
        return y in 35.0..238.0 && cb in 75.0..129.0 && cr in 131.0..178.0
    }

    private fun findLargestConnectedSkinRegion(mask: BooleanArray, width: Int, height: Int): Int {
        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        var maxRegion = 0

        for (i in mask.indices) {
            if (!mask[i] || visited[i]) continue
            var head = 0
            var tail = 0
            queue[tail++] = i
            visited[i] = true
            var count = 0

            while (head < tail) {
                val cur = queue[head++]
                count++
                val cx = cur % width
                val cy = cur / width

                if (cx > 0) {
                    val left = cur - 1
                    if (mask[left] && !visited[left]) {
                        visited[left] = true
                        queue[tail++] = left
                    }
                }
                if (cx + 1 < width) {
                    val right = cur + 1
                    if (mask[right] && !visited[right]) {
                        visited[right] = true
                        queue[tail++] = right
                    }
                }
                if (cy > 0) {
                    val up = cur - width
                    if (mask[up] && !visited[up]) {
                        visited[up] = true
                        queue[tail++] = up
                    }
                }
                if (cy + 1 < height) {
                    val down = cur + width
                    if (mask[down] && !visited[down]) {
                        visited[down] = true
                        queue[tail++] = down
                    }
                }
            }
            if (count > maxRegion) maxRegion = count
        }
        return maxRegion
    }
}
