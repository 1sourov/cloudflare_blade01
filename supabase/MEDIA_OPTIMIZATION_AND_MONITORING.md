# Blade Media, Caching, Database & Egress Optimization Guide

## 1. Architecture Summary

### Video Compression & Deduplication (Upload)
- **Codec & Container:** Media3 `Transformer` exports MP4 (`video/mp4`) with H.264 (`video/avc`) and AAC (`audio/mp4a-latm`).
- **Configurable Limits (`VideoCompressionConfig` & `VideoUploadPolicy`):**
  - Default max resolution: **720p short side** (`maxShortSidePx = 720`), scaling down larger inputs cleanly while preserving original aspect ratio.
  - Default max video bitrate: **2.5 Mbps** (`maxVideoBitrateBps = 2_500_000`), with pass-through if source is already `<= 720p`, `video/avc`, and `<= 3.0 Mbps` (`bitratePassThroughCeilingBps`) to avoid double-encoding quality loss.
  - Pre-compression cap: **500 MB** (`DEFAULT_MAX_RAW_SOURCE_BYTES`); post-compression upload cap: **100 MB** (`DEFAULT_MAX_UPLOAD_FILE_BYTES`).
  - **Duplicate avoidance:** SHA-256 hash (`VideoFileValidator.computeSha256Hex`) names deterministic object paths (`{userId}/vid_{hash}.mp4`, `{userId}/thumb_{hash}.jpg`) and checks existence with `HEAD` (`checkStorageObjectExists`) before uploading.

### Reliable Uploads (TUS 1.0.0 + Standard Fallback)
- Objects `>= 6 MB` (`StorageCachePolicy.TUS_THRESHOLD_BYTES`) use **TUS 1.0.0 resumable uploads** against `/storage/v1/upload/resumable` in **6 MB** chunks (`TUS_CHUNK_SIZE_BYTES`) with token refresh handling and fallback to `/storage/v1/object/...`.
- Client-side `Cache-Control` headers are sent during both standard (`Cache-Control` + `x-upsert`) and TUS (`Upload-Metadata: cacheControl <base64>`) uploads.
- Failed DB writes after upload avoid deleting deduplicated/already-referenced objects, and retries keep `pendingUploadKey` / `uploadedVideoUrl` to prevent duplicate rows.

### Feed Pagination, Thumbnails & Playback
- **Batch Size:** `BladeRepository` clamps feed requests to **5–10** items (default **8**).
- **No Full-Feed Pre-Downloading:** `FeedViewModel` and `BladeApp` prefetch **only the next item (`+1`)**, bounded to `1 MB` per clip, skipping private/authenticated URLs.
- **Single Active Player:** `BladeApp` configures `BladeVideoPlayerPool(maxPoolSize = 1)` and `VideoPlayerBox` holds a pooled `ExoPlayer` **only when visible/active** (`keepPreparedWhenInactive = false` in feeds), immediately pausing and releasing/recycling when scrolling away.
- **Thumbnail-First Rendering:** Each item displays `thumbnailUrl` via Coil until `Player.Listener.onRenderedFirstFrame` signals video readiness, eliminating blank frames without inflating inactive players.

### Database & Egress Efficiency
- Feed REST/RPC calls use explicit column projections (`SupabaseSelectColumns.FEED_VIDEO_SELECT` and `USER_SUMMARY_SELECT`) rather than `select=*,users(*)`.
- `videos.comments_count` is maintained by PostgreSQL trigger `trg_comments_sync_video_count` + `sync_video_comments_count(uuid)`, removing per-page full-feed comment-ref scans.
- `BladeRepository` caches per-user blocked/following/liked/saved sets (`45s` TTL), user profiles (`45s` TTL), and `app_settings` (`60s` TTL), with instant invalidation/update on mutations and `signOut()`.
- Composite/partial indexes cover approved public feed ordering, creator timelines, likes, saves, follows, and blocks.

---

## 2. Public Caching vs. Private Video Security

| Bucket | Visibility | URL Type | `Cache-Control` | Delivery |
| :--- | :--- | :--- | :--- | :--- |
| `videos` | Public | `/storage/v1/object/public/videos/...` | `public, max-age=31536000, immutable` | Stable URLs, CDN + ExoPlayer disk cache (`SimpleCache`), next-video (`+1`) prefetch |
| `private-videos` | Private (`public = false`) | `/storage/v1/object/authenticated/private-videos/...` | `private, max-age=3600` | Owner-only RLS, resolved via `createSignedStorageUrl` or Bearer-authenticated headers (`getMediaAuthHeadersIfNeeded`), never prefetched into shared public CDN |

> **Security Rule:** Private videos (`privacy = 'private'`) are NEVER routed to public buckets to chase CDN cache hits. RLS on `storage.objects` restricts `private-videos` reads, uploads, updates, and deletes strictly to `auth.uid()::text = (storage.foldername(name))[1]`.

---

## 3. Supabase CDN & Plan Behavior (Code vs. Platform)

It is important to separate what client/SQL code controls from what Supabase platform infrastructure provides:

- **What our app & SQL code controls:**
  - Setting `Cache-Control: public, max-age=31536000, immutable` on public immutable video/thumbnail objects.
  - Reusing deterministic stable Storage URLs (never appending `?t=timestamp` cache-busters to immutable media URLs).
  - Using client-side `SimpleCache` (256 MB) + single active player + next-video (`+1`) 1 MB prefetch + 8-row pagination.
- **What depends on your Supabase project plan & CDN configuration:**
  - **Free tier** routes Storage through standard CDN caching according to `Cache-Control` headers, with cache eviction and POP coverage governed by Supabase's standard tier limits.
  - **Pro+ / Smart CDN** (when enabled on paid Supabase plans) provides automatic CDN cache invalidation/revalidation on asset updates, longer edge retention, and higher Smart CDN cache hit ratios—translating standard uncached Storage egress into lower-cost Cached Egress.

---

## 4. Monitoring & Verification

### A. Client-Side Development Telemetry (`BladeMediaDiagnostics`)
The app tracks in-process diagnostics in `BladeMediaDiagnostics`:
- `videoBytesDownloaded` / `videoHttpRequests` vs. `preloadBytesDownloaded` / `preloadRequests`
- CDN header observations from OkHttp responses: `cf-cache-status` (`HIT`, `MISS`, `EXPIRED`, `DYNAMIC`, `REVALIDATED`), `Cache-Control`, `Age`, `ETag`
- `metadataRestRequests` and `repeatedRestRequests` (`topRepeatedRestEndpoints`)
- `activePlayers` vs. `idlePooledPlayers`
- `compressionRuns`, `compressionPassThroughSkips`, `compressionSavedBytes`
- `uploadAttempts`, `uploadSuccesses`, `uploadFailures`, `uploadRetries`, `uploadDedupSkips`, `tusUploadsStarted`, `tusChunksUploaded`

Call `BladeMediaDiagnostics.formatDebugReport()` in debug builds or inspect Logcat tag `BladeMediaDiag`.

> **Important Distinction:** `BladeMediaDiagnostics` reflects **only this local app instance's traffic** since launch. It does **not** represent project-wide or organization-wide Supabase billing totals.

### B. Checking Supabase Dashboard Metrics (Authoritative Totals)
1. Open **Supabase Dashboard -> Project -> Reports / Usage** (or **Organization -> Usage**):
   - Compare **Cached Egress** vs. **Standard (Uncached) Egress** to confirm public video plays are served from edge cache (`HIT`) rather than origin Storage.
   - Monitor **Storage Size** and verify compression reduces MB uploaded per minute of video.
   - Monitor **Database Egress** and **API Requests** (look for fewer repeated `/rest/v1/likes`, `/rest/v1/saved_videos`, `/rest/v1/followers`, `/rest/v1/comments`, and `/rest/v1/app_settings` queries).
2. Open **Supabase Dashboard -> Logs -> API Gateway / Storage** or run `curl -I "<public-video-url>"`:
   - Confirm `cache-control: public, max-age=31536000, immutable`.
   - Warm the edge cache with a first request (`cf-cache-status: MISS`), then repeat the request and expect `cf-cache-status: HIT` with non-zero `age` and matching `etag`.
   - For a `private-videos` URL without auth, verify HTTP `400/401/403` (never public `200`).
