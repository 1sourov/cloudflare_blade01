import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const BLOCKED_MESSAGE =
  "এই ভিডিওটি আপলোড করা যাবে না কারণ এতে নিষিদ্ধ প্রাপ্তবয়স্ক/পর্নোগ্রাফিক কনটেন্ট শনাক্ত হয়েছে।";

const REVIEW_MESSAGE =
  "This video was saved privately and requires safety review before public posting.";

const FAILED_MESSAGE =
  "Server-side safety scan did not complete. Video remains private until scanned or reviewed.";

const STAGING_BUCKET = "videos-staging";
const PUBLIC_BUCKET = "videos";

const corsHeaders: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers":
    "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

type ModerationDecision = "ALLOW" | "BLOCK" | "REVIEW";
type ModerationStatus =
  | "pending"
  | "processing"
  | "approved"
  | "rejected"
  | "review_required"
  | "failed";

interface ModerationVerdict {
  decision: ModerationDecision;
  notes: string;
  provider: string;
  framesScanned: number;
  maxExplicitScore: number;
  confidence: number;
}

interface StorageRef {
  bucket: "videos-staging" | "videos";
  path: string;
}

interface VideoRow {
  id: string;
  user_id: string;
  video_url: string;
  thumbnail_url: string;
  title: string;
  caption: string;
  hashtags: string[] | null;
  category: string;
  location: string;
  overlay_text: string;
  privacy: string;
  moderation_status: string;
}

function jsonResponse(
  status: number,
  body: Record<string, unknown>,
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      ...corsHeaders,
      "Content-Type": "application/json",
    },
  });
}

function isExplicitPornographicText(rawText: string): boolean {
  const raw = rawText.toLowerCase();
  if (!raw.trim()) return false;
  const norm = raw.replace(/[_-]+/g, " ").replace(/\s+/g, " ").trim();

  const unambiguousPattern =
    /(^|[^a-z0-9])(porn|porno|pornography|pornographic|pornstar|pornhub|xvideos|xvideo|xnxx|xhamster|redtube|youporn|brazzers|spankbang|onlyfans|fansly|nsfw|xxx|xrated|hentai|erotica|bdsm|striptease|stripclub|camgirl|sexcam|livecam|intercourse|genitals|genitalia|erection|ejaculation|ejaculate|semen|blowjob|handjob|cumshot|creampie|deepthroat|doggystyle|gangbang|threesome|masturbate|masturbation|pornvideo|sexvideo|sextape|sexclip|sexfilm|adultvideo|adultfilm|xxxvideo|xxxclip|xvids|bangbros|realitykings|naughtyamerica|blacked|nudevideo|nudeclip|bluefilm|onlyfansleak|adult video|adult clip|adult film|adult content|porn video|porn clip|sexually explicit|explicit sexual|explicit nudity|sexual act|sexual intercourse|sexual video|sexual clip|oral sex|anal sex|hardcore sex|hardcore porn|x rated|hot sex|sex video|sex clip|sex tape|sex film|nude video|nude clip|nude leak|naked video|naked clip|naked leak|blue film|desisex|desi sex|desi mms)($|[^a-z0-9])/;
  if (unambiguousPattern.test(norm)) return true;

  if (/(পর্ন|সেক্স|চোদা|চুদি|নগ্ন|নেংটা|ন্যুড|ব্লু ফিল্ম)/.test(norm)) {
    return true;
  }

  const hasContextualAdult =
    /(^|[^a-z0-9])(nude|naked|topless|escort|stripper|fetish|vibrator)($|[^a-z0-9])/.test(
      norm,
    );
  const hasSexualPairing =
    /(^|[^a-z0-9])(porn|porno|sex|sexual|xxx|nsfw|adult|explicit|uncensored|erotic|onlyfans|fansly|leak|leaked|webcam|camgirl|mms|18\+)($|[^a-z0-9])/.test(
      norm,
    );
  if (hasContextualAdult && hasSexualPairing) return true;

  const hasBounded18Plus =
    /(^|[^a-z0-9])18\+($|[^a-z0-9])/.test(raw) &&
    /(^|[^a-z0-9])(adult|sex|sexy|porn|xxx|nsfw|nude|naked|topless|mms|leak|leaked|uncensored|explicit|erotic)($|[^a-z0-9])/.test(
      norm,
    );
  if (hasBounded18Plus) return true;

  return false;
}

function extractStorageRef(url: string): StorageRef | null {
  const clean = url.trim().split("?")[0];
  if (!clean) return null;
  for (const bucket of [STAGING_BUCKET, PUBLIC_BUCKET] as const) {
    const markers = [
      `/storage/v1/object/public/${bucket}/`,
      `/storage/v1/object/authenticated/${bucket}/`,
      `/storage/v1/object/sign/${bucket}/`,
      `/storage/v1/object/${bucket}/`,
    ];
    for (const marker of markers) {
      const idx = clean.indexOf(marker);
      if (idx >= 0) {
        const path = decodeURIComponent(clean.slice(idx + marker.length)).replace(
          /^\/+/,
          "",
        );
        if (path && !path.includes("..")) return { bucket, path };
      }
    }
  }
  return null;
}

function validateUserScopedPath(raw: unknown, userId: string): string | null {
  if (typeof raw !== "string") return null;
  const cleaned = raw.trim().replace(/^\/+/, "");
  if (!cleaned || cleaned.includes("..")) return null;
  if (!cleaned.startsWith(`${userId}/`)) return null;
  return cleaned;
}

function sanitizeBase64Images(rawList: unknown): string[] {
  if (!Array.isArray(rawList)) return [];
  const cleaned: string[] = [];
  for (const item of rawList) {
    if (typeof item !== "string") continue;
    const stripped = item
      .replace(/^data:image\/[a-zA-Z0-9.+-]+;base64,/, "")
      .replace(/\s+/g, "");
    if (stripped.length < 32 || stripped.length > 450_000) continue;
    if (!/^[A-Za-z0-9+/=]+$/.test(stripped)) continue;
    cleaned.push(stripped);
    if (cleaned.length >= 12) break;
  }
  return cleaned;
}

function arrayBufferToBase64(buffer: ArrayBuffer): string {
  const bytes = new Uint8Array(buffer);
  const chunkSize = 0x8000;
  let binary = "";
  for (let i = 0; i < bytes.length; i += chunkSize) {
    const chunk = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
    binary += String.fromCharCode(...chunk);
  }
  return btoa(binary);
}

function guessMimeType(path: string, blobType?: string): string {
  if (blobType && blobType.trim()) return blobType;
  const lower = path.toLowerCase();
  if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
  if (lower.endsWith(".png")) return "image/png";
  if (lower.endsWith(".webp")) return "image/webp";
  if (lower.endsWith(".mov")) return "video/quicktime";
  if (lower.endsWith(".webm")) return "video/webm";
  return "video/mp4";
}

async function downloadStorageObjectBase64(
  supabaseAdmin: ReturnType<typeof createClient>,
  ref: StorageRef | null,
  maxBytes: number,
): Promise<{ base64: string; mimeType: string } | null> {
  if (!ref) return null;
  const { data, error } = await supabaseAdmin.storage
    .from(ref.bucket)
    .download(ref.path);
  if (error || !data) return null;
  if (data.size <= 0 || data.size > maxBytes) return null;
  const buf = await data.arrayBuffer();
  return {
    base64: arrayBufferToBase64(buf),
    mimeType: guessMimeType(ref.path, data.type),
  };
}

async function promoteStagingObjectToPublic(
  supabaseAdmin: ReturnType<typeof createClient>,
  supabaseUrl: string,
  ref: StorageRef | null,
  fallbackUrl: string,
  defaultMime: string,
): Promise<string> {
  if (!ref) return fallbackUrl;
  const publicUrl = `${supabaseUrl}/storage/v1/object/public/${PUBLIC_BUCKET}/${ref.path}`;
  if (ref.bucket === PUBLIC_BUCKET) {
    return publicUrl;
  }
  const { data: blob, error: dlErr } = await supabaseAdmin.storage
    .from(STAGING_BUCKET)
    .download(ref.path);
  if (dlErr || !blob) {
    throw new Error(
      `Unable to promote staged media (${ref.path}): ${dlErr?.message ?? "not found"}`,
    );
  }
  const buf = await blob.arrayBuffer();
  const { error: upErr } = await supabaseAdmin.storage
    .from(PUBLIC_BUCKET)
    .upload(ref.path, buf, {
      upsert: true,
      contentType: guessMimeType(ref.path, blob.type || defaultMime),
    });
  if (upErr) {
    throw new Error(`Unable to publish promoted media: ${upErr.message}`);
  }
  await supabaseAdmin.storage.from(STAGING_BUCKET).remove([ref.path]).catch(() => {});
  return publicUrl;
}

async function cleanupMediaRefs(
  supabaseAdmin: ReturnType<typeof createClient>,
  refs: Array<StorageRef | null>,
): Promise<void> {
  const stagingPaths = new Set<string>();
  const publicPaths = new Set<string>();
  for (const r of refs) {
    if (!r || !r.path) continue;
    if (r.bucket === STAGING_BUCKET) stagingPaths.add(r.path);
    publicPaths.add(r.path);
  }
  if (stagingPaths.size > 0) {
    await supabaseAdmin.storage
      .from(STAGING_BUCKET)
      .remove([...stagingPaths])
      .catch(() => {});
  }
  if (publicPaths.size > 0) {
    await supabaseAdmin.storage
      .from(PUBLIC_BUCKET)
      .remove([...publicPaths])
      .catch(() => {});
  }
}

async function moderateWithOpenAI(
  apiKey: string,
  metadataText: string,
  imageBase64List: string[],
): Promise<ModerationVerdict> {
  const framesToCheck = imageBase64List.slice(0, 12);
  if (framesToCheck.length === 0 && !metadataText.trim()) {
    return {
      decision: "REVIEW",
      notes: "No inspectable media frames available for OpenAI moderation.",
      provider: "openai-omni-moderation",
      framesScanned: 0,
      maxExplicitScore: 0,
      confidence: 0,
    };
  }

  // Score every sampled frame individually across start, middle, and end so a brief
  // explicit scene anywhere in the video blocks the entire video.
  const requests: Array<Array<Record<string, unknown>>> =
    framesToCheck.length > 0
      ? framesToCheck.map((b64, idx) => {
          const items: Array<Record<string, unknown>> = [];
          if (idx === 0 && metadataText.trim()) {
            items.push({ type: "text", text: metadataText.trim() });
          }
          items.push({
            type: "image_url",
            image_url: { url: `data:image/jpeg;base64,${b64}` },
          });
          return items;
        })
      : [[{ type: "text", text: metadataText.trim() }]];

  const evalSingle = async (input: Array<Record<string, unknown>>) => {
    const resp = await fetch("https://api.openai.com/v1/moderations", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${apiKey}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        model: "omni-moderation-latest",
        input,
      }),
    });
    if (!resp.ok) {
      const errTxt = await resp.text().catch(() => "");
      throw new Error(`OpenAI moderation HTTP ${resp.status}: ${errTxt}`);
    }
    const payload = await resp.json();
    const result = payload?.results?.[0];
    const categories = (result?.categories ?? {}) as Record<string, boolean>;
    const scores = (result?.category_scores ?? {}) as Record<string, number>;
    return {
      hasResult: Boolean(result),
      sexualMinorsFlag: categories["sexual/minors"] === true,
      sexualFlag: categories["sexual"] === true,
      sexualScore: Number(scores["sexual"] ?? 0),
      sexualMinorsScore: Number(scores["sexual/minors"] ?? 0),
    };
  };

  const frameVerdicts: Array<Awaited<ReturnType<typeof evalSingle>>> = [];
  const batchSize = 4;
  for (let i = 0; i < requests.length; i += batchSize) {
    const chunk = requests.slice(i, i + batchSize);
    const chunkResults = await Promise.all(chunk.map((req) => evalSingle(req)));
    frameVerdicts.push(...chunkResults);
  }

  const validResults = frameVerdicts.filter((v) => v.hasResult);
  if (validResults.length === 0) {
    return {
      decision: "REVIEW",
      notes: "Empty moderation response from OpenAI.",
      provider: "openai-omni-moderation",
      framesScanned: framesToCheck.length,
      maxExplicitScore: 0,
      confidence: 0,
    };
  }

  let maxSexual = 0;
  let maxMinors = 0;
  let anySexualFlag = false;
  for (const fv of validResults) {
    if (fv.sexualScore > maxSexual) maxSexual = fv.sexualScore;
    if (fv.sexualMinorsScore > maxMinors) maxMinors = fv.sexualMinorsScore;
    if (fv.sexualFlag) anySexualFlag = true;
    const peak = Math.max(fv.sexualScore, fv.sexualMinorsScore);
    if (
      fv.sexualMinorsFlag ||
      fv.sexualMinorsScore >= 0.20 ||
      fv.sexualScore >= 0.72
    ) {
      return {
        decision: "BLOCK",
        notes: `Explicit sexual content detected across ${framesToCheck.length} scanned frames (sexual=${fv.sexualScore.toFixed(2)}, minors=${fv.sexualMinorsScore.toFixed(2)}).`,
        provider: "openai-omni-moderation",
        framesScanned: framesToCheck.length,
        maxExplicitScore: peak,
        confidence: peak,
      };
    }
  }

  const maxScore = Math.max(maxSexual, maxMinors);
  if (anySexualFlag || maxSexual >= 0.45) {
    return {
      decision: "REVIEW",
      notes: `Borderline sexual score (${maxSexual.toFixed(2)}) across ${framesToCheck.length} frames; kept private for manual review.`,
      provider: "openai-omni-moderation",
      framesScanned: framesToCheck.length,
      maxExplicitScore: maxScore,
      confidence: maxScore,
    };
  }

  return {
    decision: "ALLOW",
    notes: `Passed server-side OpenAI omni-moderation full-timeline check (${framesToCheck.length} frames).`,
    provider: "openai-omni-moderation",
    framesScanned: framesToCheck.length,
    maxExplicitScore: maxScore,
    confidence: 1 - maxScore,
  };
}

async function moderateWithGemini(
  apiKey: string,
  metadataText: string,
  imageBase64List: string[],
  videoMedia: { base64: string; mimeType: string } | null,
): Promise<ModerationVerdict> {
  const model = Deno.env.get("MODERATION_GEMINI_MODEL") || "gemini-2.5-flash";
  const parts: Array<Record<string, unknown>> = [
    {
      text: [
        "You are a strict video trust-and-safety classifier for a short-video app.",
        "Inspect ALL attached timeline frames (beginning, middle, end) AND the full attached video/audio stream carefully.",
        "If ANY brief segment anywhere in the video contains prohibited explicit sexual content, BLOCK the entire video.",
        "Return ONLY valid JSON matching:",
        '{"decision":"ALLOW"|"BLOCK"|"REVIEW","confidence":0.0,"max_explicit_score":0.0,"category":"...","reason":"..."}',
        "",
        "BLOCK ONLY if the content clearly contains:",
        "- Pornography or sexually explicit videos",
        "- Explicit sexual activity, sexual intercourse, masturbation, or sexually explicit close-up scenes",
        "- Visible human genitals or explicit nudity intended for sexual arousal",
        "",
        "ALLOW legitimate non-explicit content without false positives, including:",
        "- Everyday lifestyle vlogs, comedy, gaming, travel, food, music, entertainment",
        "- Sports and fitness workouts (including shirtless men, sports bras, leggings, visible abs/arms/legs)",
        "- Swimming, beachwear, fashion, normal dancing",
        "- Non-explicit romantic scenes (couples holding hands, hugging, normal kissing)",
        "- Legitimate educational and medical content without pornography",
        "",
        "Use REVIEW ONLY when visual/audio content is ambiguous or cannot be determined with high confidence.",
        "",
        metadataText.trim()
          ? `Video metadata: ${metadataText.trim()}`
          : "No metadata text provided.",
      ].join("\n"),
    },
  ];

  for (const b64 of imageBase64List) {
    parts.push({
      inlineData: {
        mimeType: "image/jpeg",
        data: b64,
      },
    });
  }

  if (videoMedia) {
    parts.push({
      inlineData: {
        mimeType: videoMedia.mimeType,
        data: videoMedia.base64,
      },
    });
  }

  if (imageBase64List.length === 0 && !videoMedia) {
    return {
      decision: "REVIEW",
      notes: "No inspectable video or frame media available for Gemini inspection.",
      provider: `gemini-${model}`,
      framesScanned: 0,
      maxExplicitScore: 0,
      confidence: 0,
    };
  }

  const resp = await fetch(
    `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`,
    {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "x-goog-api-key": apiKey,
      },
      body: JSON.stringify({
        contents: [{ role: "user", parts }],
        safetySettings: [
          {
            category: "HARM_CATEGORY_SEXUALLY_EXPLICIT",
            threshold: "BLOCK_ONLY_HIGH",
          },
        ],
        generationConfig: {
          temperature: 0,
          responseMimeType: "application/json",
        },
      }),
    },
  );

  if (!resp.ok) {
    const errTxt = await resp.text().catch(() => "");
    throw new Error(`Gemini moderation HTTP ${resp.status}: ${errTxt}`);
  }

  const payload = await resp.json();
  const promptBlock = payload?.promptFeedback?.blockReason;
  const candidate = payload?.candidates?.[0];
  const finishReason = candidate?.finishReason;

  if (
    promptBlock === "PROHIBITED_CONTENT" ||
    finishReason === "SAFETY" ||
    finishReason === "PROHIBITED_CONTENT"
  ) {
    return {
      decision: "BLOCK",
      notes: `Blocked by Gemini safety filter (${promptBlock ?? finishReason}).`,
      provider: `gemini-${model}`,
      framesScanned: imageBase64List.length,
      maxExplicitScore: 0.99,
      confidence: 0.99,
    };
  }

  const rawText = candidate?.content?.parts?.[0]?.text;
  if (typeof rawText !== "string" || !rawText.trim()) {
    return {
      decision: "REVIEW",
      notes: "Empty classification output from Gemini.",
      provider: `gemini-${model}`,
      framesScanned: imageBase64List.length,
      maxExplicitScore: 0.5,
      confidence: 0.3,
    };
  }

  const jsonStart = rawText.indexOf("{");
  const jsonEnd = rawText.lastIndexOf("}");
  const jsonSlice =
    jsonStart >= 0 && jsonEnd > jsonStart
      ? rawText.slice(jsonStart, jsonEnd + 1)
      : rawText;

  let parsed: {
    decision?: string;
    confidence?: number;
    max_explicit_score?: number;
    reason?: string;
  };
  try {
    parsed = JSON.parse(jsonSlice);
  } catch {
    return {
      decision: "REVIEW",
      notes: "Unparseable Gemini moderation output; kept private for review.",
      provider: `gemini-${model}`,
      framesScanned: imageBase64List.length,
      maxExplicitScore: 0.5,
      confidence: 0.3,
    };
  }

  const decision = String(parsed.decision ?? "").toUpperCase();
  const confidence = Number(parsed.confidence ?? 0.5);
  const explicitScore = Number(
    parsed.max_explicit_score ?? (decision === "BLOCK" ? confidence : 0),
  );
  const reason = String(parsed.reason ?? "");

  if (decision === "BLOCK" && confidence >= 0.55) {
    return {
      decision: "BLOCK",
      notes: reason || "Explicit sexual or pornographic content detected.",
      provider: `gemini-${model}`,
      framesScanned: imageBase64List.length,
      maxExplicitScore: Math.max(explicitScore, confidence),
      confidence,
    };
  }
  if (decision === "ALLOW" && confidence >= 0.60) {
    return {
      decision: "ALLOW",
      notes: reason || "Passed server-side Gemini full-video moderation check.",
      provider: `gemini-${model}`,
      framesScanned: imageBase64List.length,
      maxExplicitScore: explicitScore,
      confidence,
    };
  }
  return {
    decision: "REVIEW",
    notes: reason || "Uncertain moderation verdict; kept private for review.",
    provider: `gemini-${model}`,
    framesScanned: imageBase64List.length,
    maxExplicitScore: explicitScore,
    confidence,
  };
}

async function applyVideoState(
  supabaseAdmin: ReturnType<typeof createClient>,
  params: {
    videoId: string;
    status: ModerationStatus;
    notes: string;
    privacy: string;
    videoUrl?: string;
    thumbnailUrl?: string;
  },
): Promise<void> {
  const { error: rpcErr } = await supabaseAdmin.rpc(
    "server_apply_video_moderation",
    {
      p_video_id: params.videoId,
      p_status: params.status,
      p_notes: params.notes,
      p_privacy: params.privacy,
      p_video_url: params.videoUrl ?? null,
      p_thumbnail_url: params.thumbnailUrl ?? null,
    },
  );
  if (!rpcErr) return;

  // Backwards-safe fallback if older 4-arg RPC or pre-migration schema is deployed
  const { error: legacyRpcErr } = await supabaseAdmin.rpc(
    "server_apply_video_moderation",
    {
      p_video_id: params.videoId,
      p_status: params.status,
      p_notes: params.notes,
      p_privacy: params.privacy,
    },
  );

  const patchBody: Record<string, unknown> = {
    moderation_status: params.status,
    moderation_notes: params.notes,
    privacy: params.status === "approved" ? params.privacy : "private",
  };
  if (params.videoUrl) patchBody.video_url = params.videoUrl;
  if (params.thumbnailUrl) patchBody.thumbnail_url = params.thumbnailUrl;

  if (legacyRpcErr || params.videoUrl || params.thumbnailUrl) {
    await supabaseAdmin.from("videos").update(patchBody).eq("id", params.videoId);
  }
}

async function createModerationJob(
  supabaseAdmin: ReturnType<typeof createClient>,
  row: {
    videoId: string;
    userId: string;
    requestedPrivacy: string;
    stagingVideoPath: string;
    stagingThumbPath: string;
  },
): Promise<string | null> {
  try {
    const nowIso = new Date().toISOString();
    const { data, error } = await supabaseAdmin
      .from("moderation_jobs")
      .insert({
        video_id: row.videoId,
        user_id: row.userId,
        status: "processing",
        requested_privacy: row.requestedPrivacy,
        staging_video_path: row.stagingVideoPath,
        staging_thumbnail_path: row.stagingThumbPath,
        started_at: nowIso,
        updated_at: nowIso,
      })
      .select("id")
      .single();
    if (error || !data) return null;
    return String(data.id);
  } catch {
    return null;
  }
}

async function updateModerationJob(
  supabaseAdmin: ReturnType<typeof createClient>,
  jobId: string | null,
  videoId: string,
  patch: Record<string, unknown>,
): Promise<void> {
  try {
    const body = { ...patch, updated_at: new Date().toISOString() };
    if (jobId) {
      await supabaseAdmin.from("moderation_jobs").update(body).eq("id", jobId);
    } else {
      await supabaseAdmin
        .from("moderation_jobs")
        .update(body)
        .eq("video_id", videoId);
    }
  } catch {
    // Graceful no-op if moderation_jobs table has not been applied yet
  }
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }
  if (req.method !== "POST") {
    return jsonResponse(405, { error: "Method not allowed" });
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
  const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  if (!supabaseUrl || !serviceRoleKey) {
    return jsonResponse(500, {
      decision: "REVIEW",
      status: "failed",
      privacy: "private",
      error: "MISSING_SUPABASE_SERVICE_ENV",
      message: "Supabase service environment variables are not configured.",
    });
  }

  let body: Record<string, unknown>;
  try {
    body = await req.json();
  } catch {
    return jsonResponse(400, { error: "Invalid JSON request body" });
  }

  const videoId = String(body.video_id ?? "").trim();
  if (!videoId) {
    return jsonResponse(400, { error: "video_id is required" });
  }

  const action = String(body.action ?? "scan").trim().toLowerCase();
  const requestedPrivacyRaw = String(body.requested_privacy ?? "public")
    .trim()
    .toLowerCase();
  const requestedPrivacy = ["public", "friends", "private"].includes(
    requestedPrivacyRaw,
  )
    ? requestedPrivacyRaw
    : "public";

  const supabaseAdmin = createClient(supabaseUrl, serviceRoleKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });

  // Fetch authoritative video record from database
  const { data: videoData, error: videoErr } = await supabaseAdmin
    .from("videos")
    .select(
      "id,user_id,video_url,thumbnail_url,title,caption,hashtags,category,location,overlay_text,privacy,moderation_status",
    )
    .eq("id", videoId)
    .maybeSingle();

  if (videoErr || !videoData) {
    return jsonResponse(404, { error: "Video record not found" });
  }
  const video = videoData as VideoRow;

  // Authorize caller: either verified admin credentials or JWT matching video owner / admin role
  const adminId = String(body.admin_id ?? "").trim();
  const adminPassword = String(body.admin_password ?? "").trim();
  let authorized = false;
  let isAdminCaller = false;

  if (adminId && adminPassword) {
    const { data: adminOk } = await supabaseAdmin.rpc(
      "admin_verify_credentials",
      { p_admin_id: adminId, p_password: adminPassword },
    );
    if (adminOk === true) {
      authorized = true;
      isAdminCaller = true;
    }
  }

  if (!authorized) {
    const authHeader = req.headers.get("Authorization") ?? "";
    const jwt = authHeader.replace(/^Bearer\s+/i, "").trim();
    if (!jwt) {
      return jsonResponse(401, { error: "Missing authorization token" });
    }
    const { data: authData, error: authErr } =
      await supabaseAdmin.auth.getUser(jwt);
    if (authErr || !authData?.user) {
      return jsonResponse(401, { error: "Invalid authorization token" });
    }
    const { data: roleRow } = await supabaseAdmin
      .from("users")
      .select("role")
      .eq("id", authData.user.id)
      .maybeSingle();
    isAdminCaller = roleRow?.role === "admin";
    authorized = isAdminCaller || authData.user.id === video.user_id;
  }

  if (!authorized) {
    return jsonResponse(403, { error: "Forbidden" });
  }

  const videoRefFromDb = extractStorageObjectRef(video.video_url);
  const thumbRefFromDb = extractStorageObjectRef(video.thumbnail_url);

  function extractStorageObjectRef(url: string): StorageRef | null {
    return extractStorageRef(url);
  }

  const scopedStagingVideoPath = validateUserScopedPath(
    body.staging_video_path,
    video.user_id,
  );
  const scopedStagingThumbPath = validateUserScopedPath(
    body.staging_thumbnail_path,
    video.user_id,
  );

  const effectiveVideoRef: StorageRef | null =
    videoRefFromDb ??
    (scopedStagingVideoPath
      ? { bucket: STAGING_BUCKET, path: scopedStagingVideoPath }
      : null);
  const effectiveThumbRef: StorageRef | null =
    thumbRefFromDb ??
    (scopedStagingThumbPath
      ? { bucket: STAGING_BUCKET, path: scopedStagingThumbPath }
      : null);

  // Admin resolution endpoint (also promotes staged videos into public bucket when approved)
  if (action === "admin_resolve") {
    if (!isAdminCaller) {
      return jsonResponse(403, { error: "Admin authorization required" });
    }
    const rawTarget = String(
      body.target_status ?? body.decision ?? "review_required",
    )
      .trim()
      .toLowerCase();
    const targetStatus: ModerationStatus =
      rawTarget === "allow" || rawTarget === "approved"
        ? "approved"
        : rawTarget === "block" || rawTarget === "rejected"
        ? "rejected"
        : rawTarget === "pending"
        ? "pending"
        : rawTarget === "processing"
        ? "processing"
        : rawTarget === "failed"
        ? "failed"
        : "review_required";

    let nextVideoUrl = video.video_url;
    let nextThumbUrl = video.thumbnail_url;
    if (targetStatus === "approved") {
      nextVideoUrl = await promoteStagingObjectToPublic(
        supabaseAdmin,
        supabaseUrl,
        effectiveVideoRef,
        video.video_url,
        "video/mp4",
      );
      if (effectiveThumbRef && effectiveThumbRef.path !== effectiveVideoRef?.path) {
        nextThumbUrl = await promoteStagingObjectToPublic(
          supabaseAdmin,
          supabaseUrl,
          effectiveThumbRef,
          video.thumbnail_url,
          "image/jpeg",
        );
      } else if (effectiveThumbRef) {
        nextThumbUrl = nextVideoUrl;
      }
    } else if (targetStatus === "rejected") {
      await cleanupMediaRefs(supabaseAdmin, [
        effectiveVideoRef,
        effectiveThumbRef,
      ]);
    }

    const notes = String(
      body.notes ?? `Admin resolved moderation status to ${targetStatus}`,
    ).slice(0, 500);
    const effectivePrivacy =
      targetStatus === "approved" ? requestedPrivacy : "private";
    await applyVideoState(supabaseAdmin, {
      videoId: video.id,
      status: targetStatus,
      notes,
      privacy: effectivePrivacy,
      videoUrl: nextVideoUrl,
      thumbnailUrl: nextThumbUrl,
    });
    await updateModerationJob(supabaseAdmin, null, video.id, {
      status: targetStatus,
      provider: "admin-manual-review",
      result_notes: notes,
      completed_at: new Date().toISOString(),
    });

    return jsonResponse(targetStatus === "rejected" ? 422 : 200, {
      decision:
        targetStatus === "approved"
          ? "ALLOW"
          : targetStatus === "rejected"
          ? "BLOCK"
          : "REVIEW",
      status: targetStatus,
      privacy: effectivePrivacy,
      video_url: nextVideoUrl,
      thumbnail_url: nextThumbUrl,
      provider: "admin-manual-review",
      message: notes,
    });
  }

  if (video.moderation_status === "rejected") {
    return jsonResponse(422, {
      decision: "BLOCK",
      status: "rejected",
      privacy: "private",
      reason: BLOCKED_MESSAGE,
    });
  }

  // Create moderation job and mark video as processing before scanning
  const jobId = await createModerationJob(supabaseAdmin, {
    videoId: video.id,
    userId: video.user_id,
    requestedPrivacy,
    stagingVideoPath:
      effectiveVideoRef?.bucket === STAGING_BUCKET
        ? effectiveVideoRef.path
        : scopedStagingVideoPath ?? "",
    stagingThumbPath:
      effectiveThumbRef?.bucket === STAGING_BUCKET
        ? effectiveThumbRef.path
        : scopedStagingThumbPath ?? "",
  });

  await applyVideoState(supabaseAdmin, {
    videoId: video.id,
    status: "processing",
    notes: "Server-side AI full-video safety scan in progress.",
    privacy: "private",
  });

  const metadataText = [
    video.title,
    video.caption,
    video.location,
    video.overlay_text,
    ...(video.hashtags ?? []),
    video.video_url.split("/").pop() ?? "",
    video.thumbnail_url.split("/").pop() ?? "",
  ]
    .filter((s) => Boolean(s && s.trim()))
    .join(" ");

  const applyVerdict = async (verdict: ModerationVerdict) => {
    const dbStatus: ModerationStatus =
      verdict.decision === "ALLOW"
        ? "approved"
        : verdict.decision === "BLOCK"
        ? "rejected"
        : "review_required";
    const targetPrivacy =
      verdict.decision === "ALLOW" ? requestedPrivacy : "private";
    const notesText = `[${verdict.provider}] ${verdict.notes}`.slice(0, 500);

    if (verdict.decision === "BLOCK") {
      await cleanupMediaRefs(supabaseAdmin, [
        effectiveVideoRef,
        effectiveThumbRef,
      ]);
      await applyVideoState(supabaseAdmin, {
        videoId: video.id,
        status: "rejected",
        notes: notesText,
        privacy: "private",
      });
      await updateModerationJob(supabaseAdmin, jobId, video.id, {
        status: "rejected",
        provider: verdict.provider,
        frames_scanned: verdict.framesScanned,
        max_explicit_score: verdict.maxExplicitScore,
        confidence: verdict.confidence,
        result_notes: notesText,
        completed_at: new Date().toISOString(),
      });
      return jsonResponse(422, {
        decision: "BLOCK",
        status: "rejected",
        privacy: "private",
        job_id: jobId,
        frames_scanned: verdict.framesScanned,
        provider: verdict.provider,
        reason: BLOCKED_MESSAGE,
      });
    }

    if (verdict.decision === "REVIEW") {
      await applyVideoState(supabaseAdmin, {
        videoId: video.id,
        status: "review_required",
        notes: notesText,
        privacy: "private",
      });
      await updateModerationJob(supabaseAdmin, jobId, video.id, {
        status: "review_required",
        provider: verdict.provider,
        frames_scanned: verdict.framesScanned,
        max_explicit_score: verdict.maxExplicitScore,
        confidence: verdict.confidence,
        result_notes: notesText,
        completed_at: new Date().toISOString(),
      });
      return jsonResponse(200, {
        decision: "REVIEW",
        status: "review_required",
        privacy: "private",
        job_id: jobId,
        frames_scanned: verdict.framesScanned,
        provider: verdict.provider,
        message: REVIEW_MESSAGE,
      });
    }

    // ALLOW -> promote private staging media into public videos bucket before publishing
    const nextVideoUrl = await promoteStagingObjectToPublic(
      supabaseAdmin,
      supabaseUrl,
      effectiveVideoRef,
      video.video_url,
      "video/mp4",
    );
    const nextThumbUrl =
      effectiveThumbRef && effectiveThumbRef.path !== effectiveVideoRef?.path
        ? await promoteStagingObjectToPublic(
            supabaseAdmin,
            supabaseUrl,
            effectiveThumbRef,
            video.thumbnail_url,
            "image/jpeg",
          )
        : effectiveThumbRef
        ? nextVideoUrl
        : video.thumbnail_url;

    await applyVideoState(supabaseAdmin, {
      videoId: video.id,
      status: "approved",
      notes: notesText,
      privacy: targetPrivacy,
      videoUrl: nextVideoUrl,
      thumbnailUrl: nextThumbUrl,
    });
    await updateModerationJob(supabaseAdmin, jobId, video.id, {
      status: "approved",
      provider: verdict.provider,
      frames_scanned: verdict.framesScanned,
      max_explicit_score: verdict.maxExplicitScore,
      confidence: verdict.confidence,
      result_notes: notesText,
      completed_at: new Date().toISOString(),
    });

    return jsonResponse(200, {
      decision: "ALLOW",
      status: "approved",
      privacy: targetPrivacy,
      job_id: jobId,
      frames_scanned: verdict.framesScanned,
      video_url: nextVideoUrl,
      thumbnail_url: nextThumbUrl,
      provider: verdict.provider,
      message: "Approved",
    });
  };

  // 1. Server-side explicit metadata check
  if (isExplicitPornographicText(metadataText)) {
    return await applyVerdict({
      decision: "BLOCK",
      notes: "Explicit pornographic or sexually explicit metadata/filename.",
      provider: "server-metadata",
      framesScanned: 0,
      maxExplicitScore: 1,
      confidence: 1,
    });
  }

  // 2. Gather visual evidence across entire timeline (up to 12 frames) + authoritative thumbnail
  let frameImages = sanitizeBase64Images(body.frame_images_base64);
  if (frameImages.length === 0 && effectiveThumbRef) {
    const thumbMedia = await downloadStorageObjectBase64(
      supabaseAdmin,
      effectiveThumbRef,
      2 * 1024 * 1024,
    );
    if (thumbMedia && thumbMedia.mimeType.startsWith("image/")) {
      frameImages = [thumbMedia.base64];
    }
  }

  const openAiKey = (Deno.env.get("OPENAI_API_KEY") ?? "").trim();
  const geminiKey = (Deno.env.get("GEMINI_API_KEY") ?? "").trim();

  if (!openAiKey && !geminiKey) {
    const missingNotes =
      "Server AI moderation secret is not configured; video kept private in failed state.";
    await applyVideoState(supabaseAdmin, {
      videoId: video.id,
      status: "failed",
      notes: missingNotes,
      privacy: "private",
    });
    await updateModerationJob(supabaseAdmin, jobId, video.id, {
      status: "failed",
      error_message: "MISSING_AI_MODERATION_SECRET",
      result_notes: missingNotes,
      completed_at: new Date().toISOString(),
    });
    return jsonResponse(503, {
      decision: "REVIEW",
      status: "failed",
      privacy: "private",
      job_id: jobId,
      error: "MISSING_AI_MODERATION_SECRET",
      message:
        "Server-side AI moderation credential (OPENAI_API_KEY or GEMINI_API_KEY) is not configured in Supabase Secrets. Video remains private until scanned.",
    });
  }

  // 3. When Gemini is enabled, also fetch complete video stream (up to 18 MB) for full temporal + audio analysis
  let videoMedia: { base64: string; mimeType: string } | null = null;
  if (geminiKey && effectiveVideoRef) {
    videoMedia = await downloadStorageObjectBase64(
      supabaseAdmin,
      effectiveVideoRef,
      18 * 1024 * 1024,
    );
  }

  try {
    let verdict: ModerationVerdict;
    if (frameImages.length > 0 && openAiKey) {
      verdict = await moderateWithOpenAI(openAiKey, metadataText, frameImages);
      if (verdict.decision === "REVIEW" && geminiKey) {
        const geminiVerdict = await moderateWithGemini(
          geminiKey,
          metadataText,
          frameImages,
          videoMedia,
        );
        if (
          geminiVerdict.decision === "BLOCK" ||
          geminiVerdict.decision === "ALLOW"
        ) {
          verdict = geminiVerdict;
        }
      } else if (
        verdict.decision === "ALLOW" &&
        geminiKey &&
        videoMedia !== null
      ) {
        // Temporal full-video pass guarantees brief explicit acts between keyframes are caught
        const temporalVerdict = await moderateWithGemini(
          geminiKey,
          metadataText,
          frameImages,
          videoMedia,
        );
        if (temporalVerdict.decision === "BLOCK") {
          verdict = temporalVerdict;
        }
      }
    } else if (geminiKey && (frameImages.length > 0 || videoMedia !== null)) {
      verdict = await moderateWithGemini(
        geminiKey,
        metadataText,
        frameImages,
        videoMedia,
      );
    } else {
      verdict = {
        decision: "REVIEW",
        notes:
          "No inspectable video frames or supported media could be read server-side; kept private for review.",
        provider: "server-safety-guard",
        framesScanned: frameImages.length,
        maxExplicitScore: 0,
        confidence: 0,
      };
    }

    return await applyVerdict(verdict);
  } catch (err) {
    const errMsg = err instanceof Error ? err.message : String(err);
    const failNotes = `AI moderation scan error: ${errMsg}`.slice(0, 500);
    await applyVideoState(supabaseAdmin, {
      videoId: video.id,
      status: "failed",
      notes: failNotes,
      privacy: "private",
    });
    await updateModerationJob(supabaseAdmin, jobId, video.id, {
      status: "failed",
      error_message: errMsg.slice(0, 500),
      result_notes: failNotes,
      completed_at: new Date().toISOString(),
    });
    return jsonResponse(500, {
      decision: "REVIEW",
      status: "failed",
      privacy: "private",
      job_id: jobId,
      provider: "server-error-guard",
      error: "MODERATION_SCAN_FAILED",
      message: FAILED_MESSAGE,
    });
  }
});
