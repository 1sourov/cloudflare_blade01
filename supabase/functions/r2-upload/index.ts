import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const corsHeaders: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers":
    "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

type R2Folder = "videos" | "thumbnails" | "photos" | "avatars" | "chat-media";

interface FolderPolicy {
  maxBytes: number;
  allowedMimePrefixes: string[];
  allowedExactMimes: string[];
  defaultExt: string;
}

const FOLDER_POLICIES: Record<R2Folder, FolderPolicy> = {
  videos: {
    maxBytes: 150 * 1024 * 1024, // 150 MB
    allowedMimePrefixes: ["video/"],
    allowedExactMimes: [
      "video/mp4",
      "video/quicktime",
      "video/webm",
      "video/x-matroska",
      "video/3gpp",
    ],
    defaultExt: "mp4",
  },
  thumbnails: {
    maxBytes: 5 * 1024 * 1024, // 5 MB
    allowedMimePrefixes: [],
    allowedExactMimes: ["image/jpeg", "image/jpg", "image/png", "image/webp"],
    defaultExt: "jpg",
  },
  photos: {
    maxBytes: 20 * 1024 * 1024, // 20 MB
    allowedMimePrefixes: [],
    allowedExactMimes: [
      "image/jpeg",
      "image/jpg",
      "image/png",
      "image/webp",
      "image/heic",
      "image/heif",
    ],
    defaultExt: "jpg",
  },
  avatars: {
    maxBytes: 10 * 1024 * 1024, // 10 MB
    allowedMimePrefixes: [],
    allowedExactMimes: ["image/jpeg", "image/jpg", "image/png", "image/webp"],
    defaultExt: "jpg",
  },
  "chat-media": {
    maxBytes: 30 * 1024 * 1024, // 30 MB
    allowedMimePrefixes: ["image/", "audio/"],
    allowedExactMimes: [
      "image/jpeg",
      "image/jpg",
      "image/png",
      "image/webp",
      "image/gif",
      "audio/mp4",
      "audio/x-m4a",
      "audio/m4a",
      "audio/mpeg",
      "audio/aac",
      "audio/ogg",
      "audio/wav",
      "audio/webm",
      "video/mp4",
    ],
    defaultExt: "bin",
  },
};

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

function sanitizeFileName(rawName: string, defaultExt: string): string {
  const base = rawName.split("/").pop()?.split("\\").pop()?.trim() || "";
  const cleaned = base.replace(/[^a-zA-Z0-9._-]/g, "_").replace(/^\.+/, "");
  if (!cleaned) {
    return `media_${Date.now()}.${defaultExt}`;
  }
  if (!cleaned.includes(".")) {
    return `${cleaned}.${defaultExt}`;
  }
  return cleaned;
}

function resolveMimeType(file: File, requestedMime: string): string {
  const raw = (file.type || requestedMime || "").split(";")[0].trim().toLowerCase();
  if (raw && raw !== "application/octet-stream") return raw;
  const lowerName = (file.name || "").toLowerCase();
  if (lowerName.endsWith(".mp4") || lowerName.endsWith(".mov")) return "video/mp4";
  if (lowerName.endsWith(".webm")) return "video/webm";
  if (lowerName.endsWith(".png")) return "image/png";
  if (lowerName.endsWith(".webp")) return "image/webp";
  if (lowerName.endsWith(".gif")) return "image/gif";
  if (lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg")) return "image/jpeg";
  if (lowerName.endsWith(".m4a")) return "audio/mp4";
  if (lowerName.endsWith(".mp3")) return "audio/mpeg";
  if (lowerName.endsWith(".aac")) return "audio/aac";
  if (lowerName.endsWith(".ogg")) return "audio/ogg";
  if (lowerName.endsWith(".wav")) return "audio/wav";
  return raw;
}

function isMimeAllowed(mime: string, policy: FolderPolicy): boolean {
  if (!mime) return false;
  if (policy.allowedExactMimes.includes(mime)) return true;
  return policy.allowedMimePrefixes.some((p) => mime.startsWith(p));
}

function buildConfinedObjectKey(
  folder: R2Folder,
  userId: string,
  requestedKey: string,
  safeFileName: string,
): string {
  const expectedPrefix = `${folder}/${userId}/`;
  const normalized = requestedKey
    .trim()
    .replace(/^\/+/, "")
    .replace(/\.\.+/g, "");
  if (
    normalized.startsWith(expectedPrefix) &&
    normalized.length > expectedPrefix.length &&
    !/[^a-zA-Z0-9/._-]/.test(normalized)
  ) {
    return normalized;
  }
  const uniquePrefix = `${Date.now()}_${crypto.randomUUID().slice(0, 8)}`;
  return `${expectedPrefix}${uniquePrefix}_${safeFileName}`;
}

function toHex(buffer: ArrayBuffer): string {
  return Array.from(new Uint8Array(buffer))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

async function sha256Hex(data: ArrayBuffer | Uint8Array): Promise<string> {
  const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return toHex(digest);
}

async function hmacSha256(
  key: ArrayBuffer | Uint8Array | string,
  data: string,
): Promise<ArrayBuffer> {
  const rawKey =
    typeof key === "string"
      ? new TextEncoder().encode(key)
      : key instanceof Uint8Array
      ? key
      : new Uint8Array(key);
  const cryptoKey = await crypto.subtle.importKey(
    "raw",
    rawKey,
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  return await crypto.subtle.sign(
    "HMAC",
    cryptoKey,
    new TextEncoder().encode(data),
  );
}

async function putObjectToR2(params: {
  accountId: string;
  endpointUrl: string;
  accessKeyId: string;
  secretAccessKey: string;
  bucket: string;
  objectKey: string;
  bytes: Uint8Array;
  contentType: string;
  cacheControl: string;
}): Promise<void> {
  const {
    endpointUrl,
    accessKeyId,
    secretAccessKey,
    bucket,
    objectKey,
    bytes,
    contentType,
    cacheControl,
  } = params;

  const cleanEndpoint = endpointUrl.replace(/\/+$/, "");
  const encodedKey = objectKey
    .split("/")
    .map((seg) => encodeURIComponent(seg))
    .join("/");
  const targetUrl = `${cleanEndpoint}/${encodeURIComponent(bucket)}/${encodedKey}`;
  const urlObj = new URL(targetUrl);

  const now = new Date();
  const amzDate = now.toISOString().replace(/[:-]|\.\d{3}/g, "");
  const dateStamp = amzDate.slice(0, 8);
  const region = "auto";
  const service = "s3";

  const payloadHash = await sha256Hex(bytes);
  const canonicalHeaders =
    `cache-control:${cacheControl}\n` +
    `content-type:${contentType}\n` +
    `host:${urlObj.host}\n` +
    `x-amz-content-sha256:${payloadHash}\n` +
    `x-amz-date:${amzDate}\n`;
  const signedHeaders =
    "cache-control;content-type;host;x-amz-content-sha256;x-amz-date";

  const canonicalRequest = [
    "PUT",
    urlObj.pathname,
    "",
    canonicalHeaders,
    signedHeaders,
    payloadHash,
  ].join("\n");

  const credentialScope = `${dateStamp}/${region}/${service}/aws4_request`;
  const stringToSign = [
    "AWS4-HMAC-SHA256",
    amzDate,
    credentialScope,
    await sha256Hex(new TextEncoder().encode(canonicalRequest)),
  ].join("\n");

  const kDate = await hmacSha256(`AWS4${secretAccessKey}`, dateStamp);
  const kRegion = await hmacSha256(kDate, region);
  const kService = await hmacSha256(kRegion, service);
  const kSigning = await hmacSha256(kService, "aws4_request");
  const signature = toHex(await hmacSha256(kSigning, stringToSign));

  const authorization =
    `AWS4-HMAC-SHA256 Credential=${accessKeyId}/${credentialScope}, ` +
    `SignedHeaders=${signedHeaders}, Signature=${signature}`;

  const r2Resp = await fetch(targetUrl, {
    method: "PUT",
    headers: {
      "Content-Type": contentType,
      "Cache-Control": cacheControl,
      "x-amz-content-sha256": payloadHash,
      "x-amz-date": amzDate,
      Authorization: authorization,
    },
    body: bytes,
  });

  if (!r2Resp.ok) {
    const errText = await r2Resp.text().catch(() => "");
    throw new Error(`R2 PUT failed (${r2Resp.status}): ${errText.slice(0, 300)}`);
  }
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }
  if (req.method !== "POST") {
    return jsonResponse(405, { success: false, error: "Method not allowed" });
  }

  try {
    const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
    const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY") ?? "";
    if (!supabaseUrl || !supabaseAnonKey) {
      return jsonResponse(500, {
        success: false,
        error: "Supabase environment is not configured on the Edge Function.",
      });
    }

    const authHeader = req.headers.get("Authorization") ?? "";
    const token = authHeader.replace(/^Bearer\s+/i, "").trim();
    if (!token) {
      return jsonResponse(401, {
        success: false,
        error: "Authentication required. Missing bearer token.",
      });
    }

    const supabase = createClient(supabaseUrl, supabaseAnonKey, {
      global: { headers: { Authorization: `Bearer ${token}` } },
    });
    const {
      data: { user },
      error: authError,
    } = await supabase.auth.getUser(token);

    if (authError || !user) {
      return jsonResponse(401, {
        success: false,
        error: "Invalid or expired user session.",
      });
    }

    const accountId =
      Deno.env.get("R2_ACCOUNT_ID") ??
      Deno.env.get("CLOUDFLARE_ACCOUNT_ID") ??
      "";
    const accessKeyId = Deno.env.get("R2_ACCESS_KEY_ID") ?? "";
    const secretAccessKey = Deno.env.get("R2_SECRET_ACCESS_KEY") ?? "";
    const bucketName = Deno.env.get("R2_BUCKET_NAME") || "blade-media";
    const endpointUrl =
      Deno.env.get("R2_ENDPOINT") ||
      (accountId ? `https://${accountId}.r2.cloudflarestorage.com` : "");
    const publicBaseUrl = (
      Deno.env.get("R2_PUBLIC_URL") ??
      Deno.env.get("R2_PUBLIC_BASE_URL") ??
      Deno.env.get("R2_CUSTOM_DOMAIN") ??
      ""
    ).replace(/\/+$/, "");

    if (!endpointUrl || !accessKeyId || !secretAccessKey || !bucketName) {
      return jsonResponse(500, {
        success: false,
        error: "Cloudflare R2 server secrets are missing in Supabase Secrets.",
      });
    }

    const contentTypeHeader = req.headers.get("content-type") ?? "";
    if (!contentTypeHeader.toLowerCase().includes("multipart/form-data")) {
      return jsonResponse(400, {
        success: false,
        error: "Request must use multipart/form-data with field 'file'.",
      });
    }

    const formData = await req.formData();
    const fileEntry = formData.get("file");
    if (!(fileEntry instanceof File)) {
      return jsonResponse(400, {
        success: false,
        error: "Missing 'file' field in multipart/form-data.",
      });
    }

    const rawFolder = String(formData.get("folder") ?? "videos")
      .trim()
      .toLowerCase()
      .replace(/^\/+|\/+$/g, "");
    if (!(rawFolder in FOLDER_POLICIES)) {
      return jsonResponse(400, {
        success: false,
        error:
          "Unsupported folder. Allowed folders: videos, thumbnails, photos, avatars, chat-media.",
      });
    }
    const folder = rawFolder as R2Folder;
    const policy = FOLDER_POLICIES[folder];

    const sizeBytes = fileEntry.size;
    if (sizeBytes <= 0) {
      return jsonResponse(400, {
        success: false,
        error: "Uploaded file cannot be empty.",
      });
    }
    if (sizeBytes > policy.maxBytes) {
      const limitMb = Math.round(policy.maxBytes / (1024 * 1024));
      return jsonResponse(413, {
        success: false,
        error: `File exceeds the ${limitMb} MB limit for ${folder}/.`,
      });
    }

    const requestedMime = String(formData.get("mimeType") ?? "").trim();
    const resolvedMime = resolveMimeType(fileEntry, requestedMime);
    if (!isMimeAllowed(resolvedMime, policy)) {
      return jsonResponse(400, {
        success: false,
        error: `Unsupported file type '${resolvedMime || "unknown"}' for ${folder}/.`,
      });
    }

    const requestedFileName = String(
      formData.get("fileName") ?? fileEntry.name ?? "",
    ).trim();
    const safeFileName = sanitizeFileName(
      requestedFileName || fileEntry.name || "media",
      policy.defaultExt,
    );
    const requestedObjectKey = String(
      formData.get("objectKey") ?? formData.get("path") ?? "",
    );
    const objectKey = buildConfinedObjectKey(
      folder,
      user.id,
      requestedObjectKey,
      safeFileName,
    );

    const buffer = await fileEntry.arrayBuffer();
    const bytes = new Uint8Array(buffer);
    const cacheControl = "public, max-age=31536000, immutable";

    await putObjectToR2({
      accountId,
      endpointUrl,
      accessKeyId,
      secretAccessKey,
      bucket: bucketName,
      objectKey,
      bytes,
      contentType: resolvedMime,
      cacheControl,
    });

    const publicUrl = publicBaseUrl ? `${publicBaseUrl}/${objectKey}` : "";
    const uploadedAt = new Date().toISOString();

    return jsonResponse(200, {
      success: true,
      url: publicUrl,
      publicUrl,
      key: objectKey,
      objectKey,
      r2_object_key: objectKey,
      folder,
      fileName: objectKey.split("/").pop() ?? safeFileName,
      originalName: requestedFileName || fileEntry.name || safeFileName,
      mimeType: resolvedMime,
      sizeBytes,
      uploadedAt,
    });
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    return jsonResponse(500, {
      success: false,
      error: `R2 upload failed: ${message}`,
    });
  }
});
