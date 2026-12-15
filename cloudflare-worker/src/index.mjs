const GOOGLE_JWK_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const GOOGLE_OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;
const SESSION_TTL_MS = 30 * 24 * 60 * 60 * 1000;

let cachedJwks = {
  keysByKid: new Map(),
  expiresAtMs: 0,
};

let cachedOAuthMemory = {
  accessToken: null,
  expiresAtMs: 0,
};

let cachedPrivateKey = {
  pem: null,
  cryptoKey: null,
};

export function resetWorkerCachesForTest() {
  cachedJwks = { keysByKid: new Map(), expiresAtMs: 0 };
  cachedOAuthMemory = { accessToken: null, expiresAtMs: 0 };
  cachedPrivateKey = { pem: null, cryptoKey: null };
}

function jsonResponse(status, body) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
    },
  });
}

const BASE64_STANDARD_REGEX = /^[A-Za-z0-9+/]+$/;

export function decodeBase64ToBytes(input) {
  if (typeof input !== "string") {
    throw new Error("Base64 input must be a string");
  }
  const compact = input.replace(/\s+/g, "").replace(/=+$/, "");
  if (compact.length === 0 || compact.length % 4 === 1 || !BASE64_STANDARD_REGEX.test(compact)) {
    throw new Error("Invalid Base64 data");
  }
  const pad = compact.length % 4 === 0 ? "" : "=".repeat(4 - (compact.length % 4));
  const binary = atob(compact + pad);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

export function decodeBase64UrlToBytes(input) {
  if (typeof input !== "string") {
    throw new Error("Base64URL input must be a string");
  }
  const compact = input.replace(/\s+/g, "");
  if (compact.length === 0) {
    throw new Error("Empty Base64URL data");
  }
  const normalized = compact.replace(/-/g, "+").replace(/_/g, "/");
  return decodeBase64ToBytes(normalized);
}

function base64UrlToUint8Array(input) {
  return decodeBase64UrlToBytes(input);
}

function uint8ArrayToBase64Url(bytes) {
  let binary = "";
  for (let i = 0; i < bytes.length; i += 1) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function encodeJsonBase64Url(value) {
  return uint8ArrayToBase64Url(new TextEncoder().encode(JSON.stringify(value)));
}

function decodeJsonBase64Url(segment) {
  const bytes = decodeBase64UrlToBytes(segment);
  const text = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
  return JSON.parse(text);
}

function parseMaxAgeMs(cacheControlHeader) {
  if (!cacheControlHeader) return 300_000;
  const match = /max-age=(\d+)/i.exec(cacheControlHeader);
  if (!match) return 300_000;
  const seconds = Number(match[1]);
  if (!Number.isFinite(seconds) || seconds <= 0) return 300_000;
  return Math.min(seconds * 1000, 3_600_000);
}

async function loadFirebaseJwks(fetchImpl, nowMs, forceRefresh = false) {
  if (!forceRefresh && cachedJwks.keysByKid.size > 0 && nowMs < cachedJwks.expiresAtMs) {
    return cachedJwks.keysByKid;
  }

  const res = await fetchImpl(GOOGLE_JWK_URL);
  if (!res.ok) {
    throw new Error(`Failed to fetch Firebase JWKs (${res.status})`);
  }
  const jwkSet = await res.json();
  const keys = Array.isArray(jwkSet?.keys) ? jwkSet.keys : [];
  const nextMap = new Map();
  for (const jwk of keys) {
    if (!jwk?.kid) continue;
    const cryptoKey = await crypto.subtle.importKey(
      "jwk",
      jwk,
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["verify"]
    );
    nextMap.set(jwk.kid, cryptoKey);
  }
  cachedJwks = {
    keysByKid: nextMap,
    expiresAtMs: nowMs + parseMaxAgeMs(res.headers.get("cache-control")),
  };
  return cachedJwks.keysByKid;
}

export async function verifyFirebaseIdToken(idToken, projectId, fetchImpl = fetch, nowMs = Date.now()) {
  if (!idToken || typeof idToken !== "string") {
    throw new Error("Missing Firebase ID token");
  }
  const parts = idToken.split(".");
  if (parts.length !== 3) {
    throw new Error("Malformed JWT");
  }
  const [headerB64, payloadB64, sigB64] = parts;
  const header = decodeJsonBase64Url(headerB64);
  const payload = decodeJsonBase64Url(payloadB64);

  if (header?.alg !== "RS256" || typeof header?.kid !== "string" || !header.kid) {
    throw new Error("Unsupported JWT header");
  }
  const nowSec = Math.floor(nowMs / 1000);
  if (payload?.aud !== projectId) {
    throw new Error("Invalid audience");
  }
  if (payload?.iss !== `https://securetoken.google.com/${projectId}`) {
    throw new Error("Invalid issuer");
  }
  if (typeof payload?.sub !== "string" || !ID_REGEX.test(payload.sub)) {
    throw new Error("Invalid subject UID");
  }
  if (typeof payload?.exp !== "number" || payload.exp <= nowSec - 30) {
    throw new Error("Expired ID token");
  }
  if (typeof payload?.iat !== "number" || payload.iat > nowSec + 300) {
    throw new Error("Invalid iat claim");
  }

  let keys = await loadFirebaseJwks(fetchImpl, nowMs, false);
  let key = keys.get(header.kid);
  if (!key) {
    keys = await loadFirebaseJwks(fetchImpl, nowMs, true);
    key = keys.get(header.kid);
  }
  if (!key) {
    throw new Error("Signing key not found");
  }

  const signingInput = new TextEncoder().encode(`${headerB64}.${payloadB64}`);
  const signature = base64UrlToUint8Array(sigB64);
  const verified = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    key,
    signature,
    signingInput
  );
  if (!verified) {
    throw new Error("Invalid Firebase ID token signature");
  }

  if (
    typeof payload.auth_time !== "number" ||
    !Number.isFinite(payload.auth_time) ||
    payload.auth_time <= 0 ||
    payload.auth_time > nowSec + 300
  ) {
    throw new Error("Missing or invalid auth_time claim");
  }

  return {
    uid: payload.sub,
    email: typeof payload.email === "string" ? payload.email : null,
    authTime: Math.floor(payload.auth_time),
  };
}

class ServiceAccountConfigError extends Error {
  constructor(message, code = "service_account_config_error") {
    super(message);
    this.name = "ServiceAccountConfigError";
    this.code = code;
  }
}

function extractPrivateKeyString(rawInput) {
  if (typeof rawInput !== "string") {
    throw new ServiceAccountConfigError(
      "Service account private key is not configured",
      "service_account_not_configured"
    );
  }
  let candidate = rawInput.trim();
  if (candidate.endsWith(",") && !candidate.endsWith("}")) {
    candidate = candidate.slice(0, -1).trim();
  }
  if (
    (candidate.startsWith('"') && candidate.endsWith('"') && candidate.length >= 2) ||
    (candidate.startsWith("'") && candidate.endsWith("'") && candidate.length >= 2)
  ) {
    candidate = candidate.slice(1, -1).trim();
  }
  if (candidate.startsWith("{")) {
    let parsedJson = null;
    try {
      parsedJson = JSON.parse(candidate);
    } catch {
      throw new ServiceAccountConfigError(
        "Service account private key JSON could not be parsed",
        "service_account_key_invalid"
      );
    }
    if (typeof parsedJson?.private_key === "string") {
      candidate = parsedJson.private_key.trim();
    }
  }
  return candidate
    .replace(/\\r\\n/g, "\n")
    .replace(/\\n/g, "\n")
    .replace(/\\r/g, "\n")
    .replace(/\r/g, "\n")
    .trim();
}

export function pemToPkcs8Bytes(pem) {
  let normalizedPem = extractPrivateKeyString(pem);
  if (!normalizedPem) {
    throw new ServiceAccountConfigError(
      "Service account private key is empty",
      "service_account_not_configured"
    );
  }
  if (!normalizedPem.includes("-----BEGIN ")) {
    try {
      const decoded = new TextDecoder("utf-8", { fatal: true }).decode(decodeBase64UrlToBytes(normalizedPem));
      if (decoded.includes("-----BEGIN ")) {
        normalizedPem = extractPrivateKeyString(decoded);
      }
    } catch {
      // Fall through to PKCS#8 body decode
    }
  }
  if (normalizedPem.includes("-----BEGIN RSA PRIVATE KEY-----")) {
    throw new ServiceAccountConfigError(
      "Service account private key must be PKCS#8 PEM (BEGIN PRIVATE KEY), not PKCS#1 RSA PRIVATE KEY",
      "service_account_key_invalid"
    );
  }
  const pemMatch = /-----BEGIN PRIVATE KEY-----([\s\S]*?)-----END PRIVATE KEY-----/.exec(normalizedPem);
  const body = pemMatch ? pemMatch[1] : normalizedPem;
  try {
    return decodeBase64UrlToBytes(body);
  } catch {
    throw new ServiceAccountConfigError(
      "Service account private key contains invalid Base64/PEM data",
      "service_account_key_invalid"
    );
  }
}

async function importServiceAccountPrivateKey(pem) {
  if (cachedPrivateKey.pem === pem && cachedPrivateKey.cryptoKey) {
    return cachedPrivateKey.cryptoKey;
  }
  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemToPkcs8Bytes(pem),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"]
  );
  cachedPrivateKey = { pem, cryptoKey: key };
  return key;
}

export async function getGoogleAccessToken(env, fetchImpl = fetch, nowMs = Date.now()) {
  if (cachedOAuthMemory.accessToken && nowMs < cachedOAuthMemory.expiresAtMs - 60_000) {
    return cachedOAuthMemory.accessToken;
  }

  if (env.DB) {
    const cachedRow = await env.DB.prepare(
      "SELECT access_token, expires_at_ms FROM oauth_cache WHERE cache_key = ?"
    )
      .bind("google_oauth")
      .first();
    if (cachedRow && cachedRow.access_token && Number(cachedRow.expires_at_ms) > nowMs + 60_000) {
      cachedOAuthMemory = {
        accessToken: cachedRow.access_token,
        expiresAtMs: Number(cachedRow.expires_at_ms),
      };
      return cachedRow.access_token;
    }
  }

  const email = typeof env.FIREBASE_SERVICE_ACCOUNT_EMAIL === "string" ? env.FIREBASE_SERVICE_ACCOUNT_EMAIL.trim() : "";
  const privateKeyPem = env.FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY;
  if (!email || !privateKeyPem) {
    throw new ServiceAccountConfigError(
      "Service account credentials are not configured",
      "service_account_not_configured"
    );
  }

  const nowSec = Math.floor(nowMs / 1000);
  const headerB64 = encodeJsonBase64Url({ alg: "RS256", typ: "JWT" });
  const claimB64 = encodeJsonBase64Url({
    iss: email,
    scope: [
      "https://www.googleapis.com/auth/datastore",
      "https://www.googleapis.com/auth/firebase.messaging",
    ].join(" "),
    aud: GOOGLE_OAUTH_TOKEN_URL,
    iat: nowSec,
    exp: nowSec + 3600,
  });

  const privateKey = await importServiceAccountPrivateKey(privateKeyPem);
  const sigBuffer = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    privateKey,
    new TextEncoder().encode(`${headerB64}.${claimB64}`)
  );
  const assertion = `${headerB64}.${claimB64}.${uint8ArrayToBase64Url(new Uint8Array(sigBuffer))}`;

  const tokenRes = await fetchImpl(GOOGLE_OAUTH_TOKEN_URL, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }).toString(),
  });
  if (!tokenRes.ok) {
    const errText = await tokenRes.text();
    throw new Error(`OAuth token exchange failed (${tokenRes.status}): ${errText}`);
  }
  const tokenJson = await tokenRes.json();
  if (!tokenJson?.access_token) {
    throw new Error("OAuth response missing access_token");
  }

  const expiresInSec = Number(tokenJson.expires_in) || 3600;
  const expiresAtMs = nowMs + Math.max(expiresInSec - 300, 60) * 1000;
  cachedOAuthMemory = {
    accessToken: tokenJson.access_token,
    expiresAtMs,
  };

  if (env.DB) {
    await env.DB.prepare(
      "INSERT INTO oauth_cache (cache_key, access_token, expires_at_ms) VALUES (?, ?, ?) " +
        "ON CONFLICT(cache_key) DO UPDATE SET access_token = excluded.access_token, expires_at_ms = excluded.expires_at_ms"
    )
      .bind("google_oauth", tokenJson.access_token, expiresAtMs)
      .run();
  }

  return tokenJson.access_token;
}

function readStringField(doc, name) {
  const val = doc?.fields?.[name]?.stringValue;
  return typeof val === "string" ? val : null;
}

function readBoolField(doc, name, fallback = true) {
  const val = doc?.fields?.[name]?.booleanValue;
  return typeof val === "boolean" ? val : fallback;
}

function readIntegerField(doc, name) {
  const raw = doc?.fields?.[name]?.integerValue;
  if (raw === undefined || raw === null) return null;
  const parsed = Number(raw);
  return Number.isFinite(parsed) ? Math.trunc(parsed) : null;
}

function readTimestampMs(doc, name) {
  const raw = doc?.fields?.[name]?.timestampValue;
  if (typeof raw !== "string") return null;
  const parsed = Date.parse(raw);
  return Number.isFinite(parsed) ? parsed : null;
}

function readStringArrayField(doc, name) {
  const values = doc?.fields?.[name]?.arrayValue?.values;
  if (!Array.isArray(values)) return [];
  return values
    .map((entry) => (typeof entry?.stringValue === "string" ? entry.stringValue : null))
    .filter((item) => item !== null);
}

function escapeRegExp(value) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function commentMentionsUsername(commentText, username) {
  if (typeof commentText !== "string" || typeof username !== "string" || !username) {
    return false;
  }
  const pattern = new RegExp(
    `(^|[^a-z0-9_.])@${escapeRegExp(username.toLowerCase())}(?=$|[^a-z0-9_.]|\\.+($|[^a-z0-9_.]))`
  );
  return pattern.test(commentText.toLowerCase());
}

function firestoreDocUrl(projectId, databaseId, relativePath) {
  return `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/databases/${encodeURIComponent(databaseId)}/documents/${relativePath}`;
}

async function firestoreGetDoc(projectId, databaseId, relativePath, accessToken, fetchImpl) {
  const res = await fetchImpl(firestoreDocUrl(projectId, databaseId, relativePath), {
    method: "GET",
    headers: { authorization: `Bearer ${accessToken}` },
  });
  if (res.status === 404) return null;
  if (!res.ok) {
    throw new Error(`Firestore GET ${relativePath} failed (${res.status})`);
  }
  return res.json();
}

async function firestorePatchDoc(projectId, databaseId, relativePath, fields, updateMaskFields, accessToken, fetchImpl) {
  const query = Array.isArray(updateMaskFields) && updateMaskFields.length > 0
    ? `?${updateMaskFields.map((f) => `updateMask.fieldPaths=${encodeURIComponent(f)}`).join("&")}`
    : "";
  const res = await fetchImpl(`${firestoreDocUrl(projectId, databaseId, relativePath)}${query}`, {
    method: "PATCH",
    headers: {
      authorization: `Bearer ${accessToken}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({ fields }),
  });
  if (!res.ok) {
    const errText = await res.text();
    throw new Error(`Firestore PATCH ${relativePath} failed (${res.status}): ${errText}`);
  }
  return res.json();
}

async function firestoreListDocs(projectId, databaseId, collectionPath, accessToken, fetchImpl) {
  const docs = [];
  let pageToken = null;
  for (let page = 0; page < 25; page += 1) {
    const tokenParam = pageToken ? `&pageToken=${encodeURIComponent(pageToken)}` : "";
    const res = await fetchImpl(
      `${firestoreDocUrl(projectId, databaseId, collectionPath)}?pageSize=100${tokenParam}`,
      {
        method: "GET",
        headers: { authorization: `Bearer ${accessToken}` },
      }
    );
    if (res.status === 404) return docs;
    if (!res.ok) {
      throw new Error(`Firestore LIST ${collectionPath} failed (${res.status})`);
    }
    const data = await res.json();
    if (Array.isArray(data?.documents)) {
      docs.push(...data.documents);
    }
    if (!data?.nextPageToken) {
      break;
    }
    pageToken = data.nextPageToken;
  }
  return docs;
}

async function firestoreRunQuery(projectId, databaseId, structuredQuery, accessToken, fetchImpl) {
  const url = `https://firestore.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/databases/${encodeURIComponent(databaseId)}/documents:runQuery`;
  const res = await fetchImpl(url, {
    method: "POST",
    headers: {
      authorization: `Bearer ${accessToken}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({ structuredQuery }),
  });
  if (!res.ok) {
    const errText = await res.text();
    throw new Error(`Firestore runQuery failed (${res.status}): ${errText}`);
  }
  const rows = await res.json();
  if (!Array.isArray(rows)) return [];
  return rows.map((row) => row?.document).filter(Boolean);
}

async function firestoreDeleteDoc(projectId, databaseId, relativePath, accessToken, fetchImpl) {
  const res = await fetchImpl(firestoreDocUrl(projectId, databaseId, relativePath), {
    method: "DELETE",
    headers: { authorization: `Bearer ${accessToken}` },
  });
  return res.ok || res.status === 404;
}

async function firestoreDeleteDocByFullName(documentName, accessToken, fetchImpl) {
  const res = await fetchImpl(`https://firestore.googleapis.com/v1/${documentName}`, {
    method: "DELETE",
    headers: { authorization: `Bearer ${accessToken}` },
  });
  return res.ok || res.status === 404;
}

function validateNotifyPayload(payload) {
  if (!payload || typeof payload !== "object") return "Invalid JSON payload";
  const { notificationId, type, recipientId, targetVideoId, targetCommentId } = payload;
  if (typeof notificationId !== "string" || !ID_REGEX.test(notificationId)) {
    return "Invalid notificationId";
  }
  if (typeof recipientId !== "string" || !ID_REGEX.test(recipientId)) {
    return "Invalid recipientId";
  }
  if (
    type !== "like" &&
    type !== "comment" &&
    type !== "reply" &&
    type !== "mention" &&
    type !== "follow"
  ) {
    return "Unsupported notification type";
  }
  if (type === "follow") {
    if (targetVideoId != null || targetCommentId != null) {
      return "Follow notification must not specify video or comment target";
    }
  } else {
    if (typeof targetVideoId !== "string" || !ID_REGEX.test(targetVideoId)) {
      return "Invalid targetVideoId";
    }
    if (type === "like" && targetCommentId != null) {
      return "Like notification must not specify targetCommentId";
    }
    if (
      (type === "comment" || type === "reply" || type === "mention") &&
      (typeof targetCommentId !== "string" || !ID_REGEX.test(targetCommentId))
    ) {
      return "Invalid targetCommentId";
    }
  }
  return null;
}

function isPreferenceAllowed(prefDoc, type) {
  if (type === "security_alert") return true;
  if (!prefDoc) return true;
  if (!readBoolField(prefDoc, "pushEnabled", true)) return false;
  if (type === "like") return readBoolField(prefDoc, "likesEnabled", true);
  if (type === "comment") return readBoolField(prefDoc, "commentsEnabled", true);
  if (type === "reply") {
    return readBoolField(prefDoc, "repliesEnabled", readBoolField(prefDoc, "commentsEnabled", true));
  }
  if (type === "follow") return readBoolField(prefDoc, "followsEnabled", true);
  if (type === "mention") return readBoolField(prefDoc, "mentionsEnabled", true);
  if (type === "announcement") return readBoolField(prefDoc, "announcementsEnabled", true);
  return true;
}

function isUnregisteredFcmResponse(status, textBody) {
  if (status === 404 || status === 410) return true;
  return (
    typeof textBody === "string" &&
    (textBody.includes("UNREGISTERED") || textBody.includes("Requested entity was not found"))
  );
}

function buildCoarseLocation(request) {
  const cf = request?.cf;
  if (!cf || typeof cf !== "object") return null;
  const parts = [cf.city, cf.region, cf.country]
    .filter((item) => typeof item === "string" && item.trim().length > 0)
    .map((item) => item.trim());
  if (parts.length === 0) return null;
  return parts.join(", ").slice(0, 120);
}

async function sha1Hex(input) {
  const buffer = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(input));
  return Array.from(new Uint8Array(buffer))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

async function sha1CloudinaryUrlSignature(toSign, apiSecret) {
  const buffer = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(`${toSign}${apiSecret}`));
  return uint8ArrayToBase64Url(new Uint8Array(buffer)).slice(0, 8);
}

function normalizeCloudinaryPublicId(rawPublicId) {
  return String(rawPublicId || "")
    .trim()
    .replace(/^\/+/, "")
    .replace(/\.(mp4|mov|m4v|webm|3gp|3gpp|mkv|jpg|jpeg|png)$/i, "");
}

async function buildSignedCloudinaryUrl({
  cloudName,
  apiSecret,
  publicId,
  resourceType = "video",
  deliveryType = "authenticated",
  extension = "mp4",
  transform = null,
}) {
  const cleanId = normalizeCloudinaryPublicId(publicId);
  if (!cleanId) return null;
  const pathWithExt = `${cleanId}.${extension}`;
  const toSign = transform ? `${transform}/${pathWithExt}` : pathWithExt;
  const signature = await sha1CloudinaryUrlSignature(toSign, apiSecret);
  return `https://res.cloudinary.com/${encodeURIComponent(cloudName)}/${resourceType}/${deliveryType}/s--${signature}--/${toSign}`;
}

function deriveUploadThumbnailUrl(playbackUrl) {
  if (typeof playbackUrl !== "string") return null;
  const cleanUrl = playbackUrl.trim();
  if (!cleanUrl.startsWith("https://") && !cleanUrl.startsWith("http://")) return null;
  const marker = "/video/upload/";
  const idx = cleanUrl.indexOf(marker);
  if (idx < 0) return null;
  const basePath = cleanUrl.split(/[?#]/)[0];
  const prefix = basePath.slice(0, idx + marker.length);
  const suffix = basePath.slice(idx + marker.length);
  if (!suffix) return null;
  const transformed =
    suffix.startsWith("so_") || suffix.startsWith("w_")
      ? suffix
      : `so_0,w_480,c_fill,q_auto/${suffix}`;
  const imagePath = transformed.replace(/\.(mp4|mov|m4v|3gp|3gpp|webm|mkv)$/i, "") + ".jpg";
  return `${prefix}${imagePath}`;
}

async function dispatchFcmToUserDevices({
  projectId,
  databaseId,
  recipientId,
  dataPayload,
  accessToken,
  fetchImpl,
}) {
  const tokenDocs = await firestoreListDocs(
    projectId,
    databaseId,
    `users/${recipientId}/fcm_tokens`,
    accessToken,
    fetchImpl
  );
  if (tokenDocs.length === 0) {
    return { sentCount: 0, staleCleanedCount: 0, transientFailures: 0, noDevices: true };
  }

  const fcmUrl = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/messages:send`;
  let sentCount = 0;
  let staleCleanedCount = 0;
  let transientFailures = 0;

  for (const tokenDoc of tokenDocs) {
    const fcmToken = readStringField(tokenDoc, "token");
    if (!fcmToken) continue;

    const fcmRes = await fetchImpl(fcmUrl, {
      method: "POST",
      headers: {
        authorization: `Bearer ${accessToken}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        message: {
          token: fcmToken,
          data: dataPayload,
          android: {
            priority: "high",
          },
        },
      }),
    });

    if (fcmRes.ok) {
      sentCount += 1;
    } else {
      const errText = await fcmRes.text();
      if (isUnregisteredFcmResponse(fcmRes.status, errText)) {
        if (tokenDoc.name) {
          const deleted = await firestoreDeleteDocByFullName(tokenDoc.name, accessToken, fetchImpl);
          if (deleted) staleCleanedCount += 1;
        }
      } else if (fcmRes.status >= 500 || fcmRes.status === 429) {
        transientFailures += 1;
      }
    }
  }

  return { sentCount, staleCleanedCount, transientFailures, noDevices: false };
}

async function authenticateActor(request, projectId, fetchImpl, nowMs) {
  const authHeader = request.headers.get("authorization") || "";
  const bearerMatch = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
  if (!bearerMatch) {
    return { errorResponse: jsonResponse(401, { error: "Missing Authorization Bearer token" }) };
  }
  try {
    const actor = await verifyFirebaseIdToken(bearerMatch[1].trim(), projectId, fetchImpl, nowMs);
    return { actor };
  } catch (err) {
    return {
      errorResponse: jsonResponse(401, {
        error: err?.message || "Unauthorized",
        code: "invalid_firebase_token",
      }),
    };
  }
}

function isSessionExpired(sessionDoc, nowMs) {
  const expiresAtMs = readTimestampMs(sessionDoc, "expiresAt");
  if (expiresAtMs !== null) {
    return nowMs > expiresAtMs;
  }
  const fallbackBaseMs =
    readTimestampMs(sessionDoc, "lastActiveAt") ?? readTimestampMs(sessionDoc, "createdAt");
  if (fallbackBaseMs === null) {
    return true;
  }
  return nowMs > fallbackBaseMs + SESSION_TTL_MS;
}

async function verifyCallerSession(request, projectId, databaseId, actor, accessToken, fetchImpl, nowMs) {
  const installationId = (request.headers.get("x-vynoza-installation-id") || "").trim();
  if (!ID_REGEX.test(installationId)) {
    return {
      errorResponse: jsonResponse(401, {
        error: "Missing or invalid X-Vynoza-Installation-Id header",
        code: "missing_installation_id",
      }),
    };
  }

  const sessionPath = `users/${actor.uid}/sessions/${installationId}`;
  const sessionDoc = await firestoreGetDoc(projectId, databaseId, sessionPath, accessToken, fetchImpl);
  if (!sessionDoc) {
    return {
      errorResponse: jsonResponse(403, {
        error: "Device session is not registered",
        code: "session_not_found",
      }),
    };
  }

  const sessionUserId = readStringField(sessionDoc, "userId");
  if (sessionUserId && sessionUserId !== actor.uid) {
    return {
      errorResponse: jsonResponse(403, {
        error: "Device session belongs to another user",
        code: "session_owner_mismatch",
      }),
    };
  }

  if (readBoolField(sessionDoc, "revoked", false)) {
    return {
      errorResponse: jsonResponse(403, {
        error: "Device session has been revoked",
        code: "session_revoked",
      }),
    };
  }

  if (isSessionExpired(sessionDoc, nowMs)) {
    return {
      errorResponse: jsonResponse(403, {
        error: "Device session has expired",
        code: "session_expired",
      }),
    };
  }

  const sessionAuthTimeSec = readIntegerField(sessionDoc, "authTimeSec");
  if (sessionAuthTimeSec !== null) {
    if (actor.authTime < sessionAuthTimeSec) {
      return {
        errorResponse: jsonResponse(403, {
          error: "Token auth_time predates current device session",
          code: "stale_token_auth_time",
        }),
      };
    }
  } else {
    const createdAtMs = readTimestampMs(sessionDoc, "createdAt");
    if (createdAtMs === null) {
      return {
        errorResponse: jsonResponse(403, {
          error: "Legacy device session requires fresh login verification",
          code: "session_reauth_required",
        }),
      };
    }
    if (createdAtMs > actor.authTime * 1000 + 300_000) {
      return {
        errorResponse: jsonResponse(403, {
          error: "Token auth_time predates legacy device session creation",
          code: "stale_token_auth_time",
        }),
      };
    }
  }

  return { installationId, sessionDoc };
}

async function canUserViewVideoDoc(projectId, databaseId, videoDoc, viewerId, accessToken, fetchImpl) {
  if (!videoDoc) return false;
  const authorId = readStringField(videoDoc, "authorId");
  if (!authorId) return false;
  if (authorId === viewerId) return true;

  const visibility = readStringField(videoDoc, "visibility") || "public";
  if (visibility === "private") return false;

  const [authorBlockedViewer, viewerBlockedAuthor, authorPublicDoc, followerDoc] = await Promise.all([
    firestoreGetDoc(projectId, databaseId, `users/${authorId}/blocked/${viewerId}`, accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users/${viewerId}/blocked/${authorId}`, accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users_public/${authorId}`, accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users/${authorId}/followers/${viewerId}`, accessToken, fetchImpl),
  ]);

  if (authorBlockedViewer || viewerBlockedAuthor) return false;

  const isPrivateAcct = readBoolField(authorPublicDoc, "privateAccount", false);
  const isFollower = Boolean(followerDoc);

  if (visibility === "followers") return isFollower;
  if (visibility === "public") return !isPrivateAcct || isFollower;
  return false;
}

async function handleNotify(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }

  const validationError = validateNotifyPayload(body);
  if (validationError) {
    return jsonResponse(400, { error: validationError });
  }

  const { notificationId, type, recipientId, targetVideoId, targetCommentId } = body;
  if (actor.uid === recipientId) {
    return jsonResponse(400, { error: "Self-notifications are not permitted" });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const sessionCheck = await verifyCallerSession(
    request,
    projectId,
    databaseId,
    actor,
    accessToken,
    fetchImpl,
    nowMs
  );
  if (sessionCheck.errorResponse) {
    return sessionCheck.errorResponse;
  }

  const notifPath = `users/${recipientId}/notifications/${notificationId}`;
  const notifDoc = await firestoreGetDoc(projectId, databaseId, notifPath, accessToken, fetchImpl);
  if (!notifDoc) {
    return jsonResponse(404, { error: "Notification document not found" });
  }
  if (
    readStringField(notifDoc, "recipientId") !== recipientId ||
    readStringField(notifDoc, "actorId") !== actor.uid ||
    readStringField(notifDoc, "type") !== type
  ) {
    return jsonResponse(403, { error: "Notification metadata mismatch" });
  }
  const notifTargetVideoId = readStringField(notifDoc, "targetVideoId");
  const notifTargetCommentId = readStringField(notifDoc, "targetCommentId");
  if (type === "like") {
    if (notifTargetVideoId !== targetVideoId || notifTargetCommentId !== null) {
      return jsonResponse(403, { error: "Notification target mismatch" });
    }
  } else if (type === "comment" || type === "reply" || type === "mention") {
    if (notifTargetVideoId !== targetVideoId || notifTargetCommentId !== targetCommentId) {
      return jsonResponse(403, { error: "Notification target mismatch" });
    }
  } else if (type === "follow") {
    if (notifTargetVideoId !== null || notifTargetCommentId !== null) {
      return jsonResponse(403, { error: "Notification target mismatch" });
    }
  }

  // Enforce blocking isolation on server push dispatch too
  const [recipientBlockedActor, actorBlockedRecipient] = await Promise.all([
    firestoreGetDoc(projectId, databaseId, `users/${recipientId}/blocked/${actor.uid}`, accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users/${actor.uid}/blocked/${recipientId}`, accessToken, fetchImpl),
  ]);
  if (recipientBlockedActor || actorBlockedRecipient) {
    return jsonResponse(403, { error: "Notification blocked between users" });
  }

  if (type === "like") {
    const [likeDoc, videoDoc] = await Promise.all([
      firestoreGetDoc(projectId, databaseId, `videos/${targetVideoId}/likes/${actor.uid}`, accessToken, fetchImpl),
      firestoreGetDoc(projectId, databaseId, `videos/${targetVideoId}`, accessToken, fetchImpl),
    ]);
    if (!likeDoc || readStringField(likeDoc, "userId") !== actor.uid) {
      return jsonResponse(403, { error: "Canonical like record not found" });
    }
    if (!videoDoc || readStringField(videoDoc, "authorId") !== recipientId) {
      return jsonResponse(403, { error: "Recipient does not own target video" });
    }
  } else if (type === "comment") {
    const [commentDoc, videoDoc] = await Promise.all([
      firestoreGetDoc(projectId, databaseId, `videos/${targetVideoId}/comments/${targetCommentId}`, accessToken, fetchImpl),
      firestoreGetDoc(projectId, databaseId, `videos/${targetVideoId}`, accessToken, fetchImpl),
    ]);
    if (!commentDoc || readStringField(commentDoc, "authorId") !== actor.uid) {
      return jsonResponse(403, { error: "Canonical comment record not found" });
    }
    if (!videoDoc || readStringField(videoDoc, "authorId") !== recipientId) {
      return jsonResponse(403, { error: "Recipient does not own target video" });
    }
  } else if (type === "reply") {
    const [commentDoc, videoDoc] = await Promise.all([
      firestoreGetDoc(
        projectId,
        databaseId,
        `videos/${targetVideoId}/comments/${targetCommentId}`,
        accessToken,
        fetchImpl
      ),
      firestoreGetDoc(projectId, databaseId, `videos/${targetVideoId}`, accessToken, fetchImpl),
    ]);
    if (
      !commentDoc ||
      readStringField(commentDoc, "authorId") !== actor.uid ||
      readStringField(commentDoc, "replyToUserId") !== recipientId
    ) {
      return jsonResponse(403, { error: "Canonical reply record not found" });
    }
    const canView = await canUserViewVideoDoc(
      projectId,
      databaseId,
      videoDoc,
      recipientId,
      accessToken,
      fetchImpl
    );
    if (!canView) {
      return jsonResponse(403, { error: "Reply recipient is not permitted to view target video" });
    }
  } else if (type === "mention") {
    if (notificationId !== `mention_${targetCommentId}`) {
      return jsonResponse(403, { error: "Mention notificationId must match targetCommentId" });
    }
    const [commentDoc, videoDoc, recipientPublicDoc] = await Promise.all([
      firestoreGetDoc(
        projectId,
        databaseId,
        `videos/${targetVideoId}/comments/${targetCommentId}`,
        accessToken,
        fetchImpl
      ),
      firestoreGetDoc(projectId, databaseId, `videos/${targetVideoId}`, accessToken, fetchImpl),
      firestoreGetDoc(projectId, databaseId, `users_public/${recipientId}`, accessToken, fetchImpl),
    ]);
    if (!commentDoc || readStringField(commentDoc, "authorId") !== actor.uid) {
      return jsonResponse(403, { error: "Canonical mention comment record not found" });
    }
    const mentionedUserIds = readStringArrayField(commentDoc, "mentionedUserIds");
    if (!mentionedUserIds.includes(recipientId)) {
      return jsonResponse(403, { error: "Recipient is not listed in comment mentionedUserIds" });
    }
    const recipientUsername = readStringField(recipientPublicDoc, "username");
    const commentText = readStringField(commentDoc, "text");
    if (!recipientUsername || !commentMentionsUsername(commentText, recipientUsername)) {
      return jsonResponse(403, { error: "Comment text does not mention recipient username" });
    }
    const canView = await canUserViewVideoDoc(
      projectId,
      databaseId,
      videoDoc,
      recipientId,
      accessToken,
      fetchImpl
    );
    if (!canView) {
      return jsonResponse(403, { error: "Mention recipient is not permitted to view target video" });
    }
  } else if (type === "follow") {
    const followerDoc = await firestoreGetDoc(
      projectId,
      databaseId,
      `users/${recipientId}/followers/${actor.uid}`,
      accessToken,
      fetchImpl
    );
    if (!followerDoc || readStringField(followerDoc, "followerId") !== actor.uid) {
      return jsonResponse(403, { error: "Canonical follower record not found" });
    }
  }

  const prefDoc = await firestoreGetDoc(
    projectId,
    databaseId,
    `users/${recipientId}/preferences/notifications`,
    accessToken,
    fetchImpl
  );
  if (!isPreferenceAllowed(prefDoc, type)) {
    return jsonResponse(200, { sent: 0, skipped: "recipient_preferences_disabled" });
  }

  const eventKey = `${type}:${recipientId}:${actor.uid}:${notificationId}`;
  const targetId = type === "follow" ? "follow" : targetVideoId;
  const cooldownKey = `${type}:${recipientId}:${actor.uid}:${targetId}`;
  const cooldownSeconds = Number(env.COOLDOWN_SECONDS || "600");
  const cooldownMs = Number.isFinite(cooldownSeconds) && cooldownSeconds > 0 ? cooldownSeconds * 1000 : 0;

  let claimedEvent = false;
  if (env.DB) {
    const existingEvent = await env.DB.prepare(
      "SELECT event_key FROM dispatched_events WHERE event_key = ?"
    )
      .bind(eventKey)
      .first();
    if (existingEvent) {
      return jsonResponse(200, { sent: 0, deduplicated: true });
    }

    if ((type === "like" || type === "follow") && cooldownMs > 0) {
      const cooldownRow = await env.DB.prepare(
        "SELECT last_sent_at_ms FROM activity_cooldowns WHERE cooldown_key = ?"
      )
        .bind(cooldownKey)
        .first();
      if (cooldownRow && nowMs - Number(cooldownRow.last_sent_at_ms) < cooldownMs) {
        return jsonResponse(200, { sent: 0, skipped: "cooldown_active" });
      }
    }

    const insertResult = await env.DB.prepare(
      "INSERT OR IGNORE INTO dispatched_events (event_key, event_type, actor_id, recipient_id, target_id, created_at_ms) VALUES (?, ?, ?, ?, ?, ?)"
    )
      .bind(eventKey, type, actor.uid, recipientId, targetCommentId || targetId, nowMs)
      .run();
    if (insertResult?.meta?.changes === 0) {
      return jsonResponse(200, { sent: 0, deduplicated: true });
    }
    claimedEvent = true;
  }

  const actorUsername = readStringField(notifDoc, "actorUsername") || "vynoza_creator";
  const notifBody =
    readStringField(notifDoc, "message") ||
    (type === "like"
      ? `@${actorUsername} liked your video`
      : type === "comment"
      ? `@${actorUsername} commented on your video`
      : type === "reply"
      ? `@${actorUsername} replied to your comment`
      : type === "mention"
      ? `@${actorUsername} mentioned you in a comment`
      : `@${actorUsername} started following you`);

  const title =
    type === "like"
      ? "New Like"
      : type === "comment"
      ? "New Comment"
      : type === "reply"
      ? "New Reply"
      : type === "mention"
      ? "New Mention"
      : "New Follower";

  const dataPayload = {
    type,
    recipientId,
    actorId: actor.uid,
    actorUsername,
    notificationId,
    title,
    body: notifBody,
  };
  if (targetVideoId) dataPayload.targetVideoId = targetVideoId;
  if (targetCommentId) dataPayload.targetCommentId = targetCommentId;

  const delivery = await dispatchFcmToUserDevices({
    projectId,
    databaseId,
    recipientId,
    dataPayload,
    accessToken,
    fetchImpl,
  });

  if (delivery.noDevices) {
    return jsonResponse(200, { sent: 0, skipped: "no_registered_devices" });
  }

  if (delivery.sentCount === 0 && delivery.transientFailures > 0) {
    if (env.DB && claimedEvent) {
      await env.DB.prepare("DELETE FROM dispatched_events WHERE event_key = ?").bind(eventKey).run();
    }
    return jsonResponse(502, {
      error: "Transient FCM delivery failure",
      transientFailures: delivery.transientFailures,
    });
  }

  if (delivery.sentCount > 0 && env.DB && (type === "like" || type === "follow")) {
    await env.DB.prepare(
      "INSERT INTO activity_cooldowns (cooldown_key, last_sent_at_ms) VALUES (?, ?) " +
        "ON CONFLICT(cooldown_key) DO UPDATE SET last_sent_at_ms = excluded.last_sent_at_ms"
    )
      .bind(cooldownKey, nowMs)
      .run();
  }

  return jsonResponse(200, {
    sent: delivery.sentCount,
    staleCleaned: delivery.staleCleanedCount,
  });
}

async function handleSessionLogin(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const installationId = typeof body?.installationId === "string" ? body.installationId.trim() : "";
  const headerInstallationId = (request.headers.get("x-vynoza-installation-id") || "").trim();
  const deviceName = typeof body?.deviceName === "string" ? body.deviceName.trim().slice(0, 80) : "";
  const appVersion = typeof body?.appVersion === "string" ? body.appVersion.trim().slice(0, 40) : "";
  if (!ID_REGEX.test(installationId) || deviceName.length === 0 || appVersion.length === 0) {
    return jsonResponse(400, { error: "Invalid device session payload" });
  }
  if (headerInstallationId && headerInstallationId !== installationId) {
    return jsonResponse(400, { error: "Installation ID header mismatch" });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const sessionPath = `users/${actor.uid}/sessions/${installationId}`;
  const existingSession = await firestoreGetDoc(projectId, databaseId, sessionPath, accessToken, fetchImpl);
  if (existingSession) {
    if (readBoolField(existingSession, "revoked", false)) {
      return jsonResponse(403, {
        error: "This device session has been revoked. Please sign in again.",
        code: "session_revoked",
      });
    }
    const sessionAuthTimeSec = readIntegerField(existingSession, "authTimeSec");
    const isFreshReauth = sessionAuthTimeSec !== null && actor.authTime > sessionAuthTimeSec;
    if (isSessionExpired(existingSession, nowMs) && !isFreshReauth) {
      return jsonResponse(403, {
        error: "Device session expired. Please sign in again.",
        code: "session_expired",
      });
    }
    if (sessionAuthTimeSec !== null && actor.authTime < sessionAuthTimeSec) {
      return jsonResponse(403, {
        error: "Token auth_time predates active device session",
        code: "stale_token_auth_time",
      });
    }
    if (sessionAuthTimeSec === null) {
      const legacyCreatedAtMs = readTimestampMs(existingSession, "createdAt");
      if (legacyCreatedAtMs !== null && legacyCreatedAtMs > actor.authTime * 1000 + 300_000) {
        return jsonResponse(403, {
          error: "Token auth_time predates legacy device session",
          code: "stale_token_auth_time",
        });
      }
      const allSessions = await firestoreListDocs(
        projectId,
        databaseId,
        `users/${actor.uid}/sessions`,
        accessToken,
        fetchImpl
      );
      const matchesRevokedAuthTime = allSessions.some(
        (doc) =>
          readBoolField(doc, "revoked", false) &&
          readIntegerField(doc, "authTimeSec") === actor.authTime
      );
      if (matchesRevokedAuthTime) {
        return jsonResponse(403, {
          error: "Reauthentication required after device session revocation.",
          code: "session_revoked",
        });
      }
    }
  } else {
    // Reject creating a spoofed installationId with the exact auth_time of an already-revoked session
    const allSessions = await firestoreListDocs(
      projectId,
      databaseId,
      `users/${actor.uid}/sessions`,
      accessToken,
      fetchImpl
    );
    const matchesRevokedAuthTime = allSessions.some(
      (doc) =>
        readBoolField(doc, "revoked", false) &&
        readIntegerField(doc, "authTimeSec") === actor.authTime
    );
    if (matchesRevokedAuthTime) {
      return jsonResponse(403, {
        error: "Reauthentication required after device session revocation.",
        code: "session_revoked",
      });
    }
  }

  const shouldTriggerAlert = !existingSession;
  const nowIso = new Date(nowMs).toISOString();
  const createdAtIso = existingSession?.fields?.createdAt?.timestampValue || nowIso;
  const expiresAtIso = new Date(nowMs + SESSION_TTL_MS).toISOString();
  const existingAuthTimeSec = existingSession ? readIntegerField(existingSession, "authTimeSec") : null;
  const nextAuthTimeSec =
    existingAuthTimeSec !== null ? Math.max(existingAuthTimeSec, actor.authTime) : actor.authTime;
  const coarseLocation = buildCoarseLocation(request);

  const sessionFields = {
    installationId: { stringValue: installationId },
    userId: { stringValue: actor.uid },
    deviceName: { stringValue: deviceName },
    platform: { stringValue: "android" },
    appVersion: { stringValue: appVersion },
    revoked: { booleanValue: false },
    createdAt: { timestampValue: createdAtIso },
    lastActiveAt: { timestampValue: nowIso },
    expiresAt: { timestampValue: expiresAtIso },
    authTimeSec: { integerValue: String(nextAuthTimeSec) },
  };
  if (coarseLocation) {
    sessionFields.approximateLocation = { stringValue: coarseLocation };
  }

  await firestorePatchDoc(
    projectId,
    databaseId,
    sessionPath,
    sessionFields,
    Object.keys(sessionFields),
    accessToken,
    fetchImpl
  );

  let alertSent = 0;
  let alertNotificationId = null;
  if (shouldTriggerAlert) {
    const nowSec = Math.floor(nowMs / 1000);
    alertNotificationId = `sec_${installationId}_${nowSec}`.slice(0, 128);
    const alertMessage = coarseLocation
      ? `New sign-in on ${deviceName} near ${coarseLocation}`
      : `New sign-in detected on ${deviceName}`;

    const notifFields = {
      recipientId: { stringValue: actor.uid },
      actorId: { stringValue: actor.uid },
      actorUsername: { stringValue: "vynoza_security" },
      type: { stringValue: "security_alert" },
      deviceName: { stringValue: deviceName },
      sessionId: { stringValue: installationId },
      message: { stringValue: alertMessage.slice(0, 240) },
      read: { booleanValue: false },
      createdAt: { timestampValue: nowIso },
    };
    if (coarseLocation) {
      notifFields.approximateLocation = { stringValue: coarseLocation };
    }

    await firestorePatchDoc(
      projectId,
      databaseId,
      `users/${actor.uid}/notifications/${alertNotificationId}`,
      notifFields,
      Object.keys(notifFields),
      accessToken,
      fetchImpl
    );

    const dataPayload = {
      type: "security_alert",
      recipientId: actor.uid,
      actorId: actor.uid,
      actorUsername: "vynoza_security",
      notificationId: alertNotificationId,
      sessionId: installationId,
      deviceName,
      title: "Security Alert",
      body: alertMessage.slice(0, 240),
    };
    if (coarseLocation) {
      dataPayload.approximateLocation = coarseLocation;
    }

    const delivery = await dispatchFcmToUserDevices({
      projectId,
      databaseId,
      recipientId: actor.uid,
      dataPayload,
      accessToken,
      fetchImpl,
    });
    alertSent = delivery.sentCount;
  }

  return jsonResponse(200, {
    ok: true,
    isNewDeviceAlert: shouldTriggerAlert,
    alertNotificationId,
    sent: alertSent,
    approximateLocation: coarseLocation,
    expiresAt: expiresAtIso,
  });
}

async function handleSessionRevoke(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const targetInstallationId =
    typeof body?.targetInstallationId === "string" ? body.targetInstallationId.trim() : "";
  if (!ID_REGEX.test(targetInstallationId)) {
    return jsonResponse(400, { error: "Invalid targetInstallationId" });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const sessionCheck = await verifyCallerSession(
    request,
    projectId,
    databaseId,
    actor,
    accessToken,
    fetchImpl,
    nowMs
  );
  if (sessionCheck.errorResponse) {
    return sessionCheck.errorResponse;
  }
  if (targetInstallationId === sessionCheck.installationId) {
    return jsonResponse(400, {
      error: "Cannot revoke the currently active device session",
      code: "cannot_revoke_current_session",
    });
  }

  const sessionPath = `users/${actor.uid}/sessions/${targetInstallationId}`;
  const existingSession = await firestoreGetDoc(projectId, databaseId, sessionPath, accessToken, fetchImpl);
  if (existingSession) {
    const nowIso = new Date(nowMs).toISOString();
    await firestorePatchDoc(
      projectId,
      databaseId,
      sessionPath,
      {
        revoked: { booleanValue: true },
        revokedAt: { timestampValue: nowIso },
        lastActiveAt: { timestampValue: nowIso },
      },
      ["revoked", "revokedAt", "lastActiveAt"],
      accessToken,
      fetchImpl
    );
  }
  await firestoreDeleteDoc(
    projectId,
    databaseId,
    `users/${actor.uid}/fcm_tokens/${targetInstallationId}`,
    accessToken,
    fetchImpl
  );

  return jsonResponse(200, {
    ok: true,
    revokedInstallationId: targetInstallationId,
  });
}

async function handleSessionLogout(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body = {};
  try {
    body = await request.json();
  } catch {
    body = {};
  }
  const headerInstallationId = (request.headers.get("x-vynoza-installation-id") || "").trim();
  const bodyInstallationId = typeof body?.installationId === "string" ? body.installationId.trim() : "";
  const installationId = bodyInstallationId || headerInstallationId;
  if (!ID_REGEX.test(installationId)) {
    return jsonResponse(400, { error: "Invalid installationId" });
  }
  if (headerInstallationId && bodyInstallationId && headerInstallationId !== bodyInstallationId) {
    return jsonResponse(400, { error: "Installation ID header mismatch" });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  await firestoreDeleteDoc(
    projectId,
    databaseId,
    `users/${actor.uid}/fcm_tokens/${installationId}`,
    accessToken,
    fetchImpl
  );

  const sessionPath = `users/${actor.uid}/sessions/${installationId}`;
  const existingSession = await firestoreGetDoc(projectId, databaseId, sessionPath, accessToken, fetchImpl);
  if (existingSession) {
    const ownerId = readStringField(existingSession, "userId");
    if (!ownerId || ownerId === actor.uid) {
      const nowIso = new Date(nowMs).toISOString();
      await firestorePatchDoc(
        projectId,
        databaseId,
        sessionPath,
        {
          revoked: { booleanValue: true },
          revokedAt: { timestampValue: nowIso },
          lastActiveAt: { timestampValue: nowIso },
        },
        ["revoked", "revokedAt", "lastActiveAt"],
        accessToken,
        fetchImpl
      );
    }
  }

  return jsonResponse(200, { ok: true, installationId });
}

async function handleMediaUploadSignature(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const visibility = typeof body?.visibility === "string" ? body.visibility.trim().toLowerCase() : "public";
  if (visibility !== "public" && visibility !== "followers" && visibility !== "private") {
    return jsonResponse(400, { error: "Invalid visibility" });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const sessionCheck = await verifyCallerSession(
    request,
    projectId,
    databaseId,
    actor,
    accessToken,
    fetchImpl,
    nowMs
  );
  if (sessionCheck.errorResponse) {
    return sessionCheck.errorResponse;
  }

  const cloudName = env.CLOUDINARY_CLOUD_NAME || "idkq3e9l";
  const apiKey = env.CLOUDINARY_API_KEY;
  const apiSecret = env.CLOUDINARY_API_SECRET;
  const requiresProtectedDelivery = visibility === "followers" || visibility === "private";

  if (!requiresProtectedDelivery || !apiKey || !apiSecret) {
    return jsonResponse(200, {
      signed: false,
      cloudName,
      deliveryType: "upload",
      reason: requiresProtectedDelivery ? "cloudinary_credentials_not_configured" : "public_visibility",
    });
  }

  const folder = "vynoza/videos";
  const timestamp = String(Math.floor(nowMs / 1000));
  const uploadType = "authenticated";
  const signature = await sha1Hex(
    `folder=${folder}&timestamp=${timestamp}&type=${uploadType}${apiSecret}`
  );

  return jsonResponse(200, {
    signed: true,
    cloudName,
    apiKey,
    timestamp,
    signature,
    folder,
    deliveryType: "authenticated",
    uploadType,
  });
}

async function handleMediaPlaybackUrl(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const videoId = typeof body?.videoId === "string" ? body.videoId.trim() : "";
  if (!ID_REGEX.test(videoId)) {
    return jsonResponse(400, { error: "Invalid videoId" });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const sessionCheck = await verifyCallerSession(
    request,
    projectId,
    databaseId,
    actor,
    accessToken,
    fetchImpl,
    nowMs
  );
  if (sessionCheck.errorResponse) {
    return sessionCheck.errorResponse;
  }

  const videoDoc = await firestoreGetDoc(projectId, databaseId, `videos/${videoId}`, accessToken, fetchImpl);
  if (!videoDoc) {
    return jsonResponse(404, { error: "Video post not found" });
  }

  const permitted = await canUserViewVideoDoc(
    projectId,
    databaseId,
    videoDoc,
    actor.uid,
    accessToken,
    fetchImpl
  );
  if (!permitted) {
    return jsonResponse(403, {
      error: "You do not have permission to view this video",
      code: "playback_forbidden",
    });
  }

  const deliveryType = readStringField(videoDoc, "deliveryType") || "upload";
  const storagePath = readStringField(videoDoc, "storagePath");
  const legacyUrl = readStringField(videoDoc, "playbackUrl");

  if (deliveryType === "authenticated") {
    const cloudName = env.CLOUDINARY_CLOUD_NAME || "idkq3e9l";
    const apiSecret = env.CLOUDINARY_API_SECRET;
    if (!apiSecret) {
      return jsonResponse(503, {
        error: "Cloudinary signing secret is not configured",
        code: "cloudinary_secret_missing",
      });
    }
    if (!storagePath) {
      return jsonResponse(404, { error: "Protected media storage path is missing" });
    }
    const signedPlaybackUrl = await buildSignedCloudinaryUrl({
      cloudName,
      apiSecret,
      publicId: storagePath,
      resourceType: "video",
      deliveryType: "authenticated",
      extension: "mp4",
    });
    const signedThumbnailUrl = await buildSignedCloudinaryUrl({
      cloudName,
      apiSecret,
      publicId: storagePath,
      resourceType: "video",
      deliveryType: "authenticated",
      extension: "jpg",
      transform: "so_0,w_480,c_fill,q_auto",
    });
    return jsonResponse(200, {
      playbackUrl: signedPlaybackUrl,
      thumbnailUrl: signedThumbnailUrl,
      deliveryType: "authenticated",
      expiresAt: null,
      signingMode: "cloudinary_authenticated_capability_url",
    });
  }

  if (!legacyUrl) {
    return jsonResponse(404, { error: "Video playback URL unavailable" });
  }
  return jsonResponse(200, {
    playbackUrl: legacyUrl,
    thumbnailUrl: deriveUploadThumbnailUrl(legacyUrl),
    deliveryType: "upload",
    expiresAt: null,
    signingMode: "legacy_public_upload",
  });
}

function serializePublicProfileDoc(doc) {
  const userId = readStringField(doc, "userId") || (doc?.name ? doc.name.split("/").pop() : "");
  return {
    userId,
    username: readStringField(doc, "username") || "",
    displayName: readStringField(doc, "displayName") || "",
    bio: readStringField(doc, "bio") || "",
    avatarUrl: readStringField(doc, "avatarUrl"),
    discoverable: readBoolField(doc, "discoverable", true),
    privateAccount: readBoolField(doc, "privateAccount", false),
    followersCount: readIntegerField(doc, "followersCount") ?? 0,
    followingCount: readIntegerField(doc, "followingCount") ?? 0,
    videosCount: readIntegerField(doc, "videosCount") ?? 0,
  };
}

async function handleDiscoverCreators(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const sessionCheck = await verifyCallerSession(
    request,
    projectId,
    databaseId,
    actor,
    accessToken,
    fetchImpl,
    nowMs
  );
  if (sessionCheck.errorResponse) {
    return sessionCheck.errorResponse;
  }

  const [candidateDocs, actorBlockedDocs] = await Promise.all([
    firestoreRunQuery(
      projectId,
      databaseId,
      {
        from: [{ collectionId: "users_public" }],
        where: {
          fieldFilter: {
            field: { fieldPath: "discoverable" },
            op: "EQUAL",
            value: { booleanValue: true },
          },
        },
        limit: 60,
      },
      accessToken,
      fetchImpl
    ),
    firestoreListDocs(projectId, databaseId, `users/${actor.uid}/blocked`, accessToken, fetchImpl),
  ]);

  const blockedByActor = new Set(
    actorBlockedDocs
      .map((doc) => readStringField(doc, "blockedUserId") || (doc?.name ? doc.name.split("/").pop() : ""))
      .filter(Boolean)
  );

  const visibleCandidates = candidateDocs
    .map(serializePublicProfileDoc)
    .filter(
      (profile) =>
        profile.userId &&
        profile.userId !== actor.uid &&
        profile.discoverable &&
        !profile.privateAccount &&
        !blockedByActor.has(profile.userId)
    );

  const reverseBlockChecks = await Promise.all(
    visibleCandidates.map(async (profile) => {
      const blockedDoc = await firestoreGetDoc(
        projectId,
        databaseId,
        `users/${profile.userId}/blocked/${actor.uid}`,
        accessToken,
        fetchImpl
      );
      return blockedDoc ? null : profile;
    })
  );

  return jsonResponse(200, {
    creators: reverseBlockChecks.filter(Boolean).slice(0, 30),
  });
}

async function handleDiscoverUsername(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const cleanUsername =
    typeof body?.username === "string" ? body.username.trim().replace(/^@+/, "").toLowerCase() : "";
  if (!/^[a-z0-9_.]{3,30}$/.test(cleanUsername)) {
    return jsonResponse(400, { error: "Invalid username" });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const sessionCheck = await verifyCallerSession(
    request,
    projectId,
    databaseId,
    actor,
    accessToken,
    fetchImpl,
    nowMs
  );
  if (sessionCheck.errorResponse) {
    return sessionCheck.errorResponse;
  }

  const docs = await firestoreRunQuery(
    projectId,
    databaseId,
    {
      from: [{ collectionId: "users_public" }],
      where: {
        fieldFilter: {
          field: { fieldPath: "username" },
          op: "EQUAL",
          value: { stringValue: cleanUsername },
        },
      },
      limit: 1,
    },
    accessToken,
    fetchImpl
  );

  const match = docs.length > 0 ? serializePublicProfileDoc(docs[0]) : null;
  if (!match || !match.userId || !match.discoverable || match.privateAccount) {
    return jsonResponse(200, { creator: null });
  }
  if (match.userId === actor.uid) {
    return jsonResponse(200, { creator: match });
  }

  const [actorBlockedTarget, targetBlockedActor] = await Promise.all([
    firestoreGetDoc(projectId, databaseId, `users/${actor.uid}/blocked/${match.userId}`, accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users/${match.userId}/blocked/${actor.uid}`, accessToken, fetchImpl),
  ]);
  if (actorBlockedTarget || targetBlockedActor) {
    return jsonResponse(200, { creator: null });
  }

  return jsonResponse(200, { creator: match });
}

async function handleMediaDelete(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const videoId = typeof body?.videoId === "string" ? body.videoId.trim() : "";
  const publicId = typeof body?.publicId === "string" ? body.publicId.trim() : "";
  if (!ID_REGEX.test(videoId) || publicId.length === 0 || publicId.length > 500) {
    return jsonResponse(400, { error: "Invalid videoId or publicId" });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const sessionCheck = await verifyCallerSession(
    request,
    projectId,
    databaseId,
    actor,
    accessToken,
    fetchImpl,
    nowMs
  );
  if (sessionCheck.errorResponse) {
    return sessionCheck.errorResponse;
  }

  const videoDoc = await firestoreGetDoc(projectId, databaseId, `videos/${videoId}`, accessToken, fetchImpl);
  if (!videoDoc) {
    return jsonResponse(404, { error: "Video post not found" });
  }
  if (readStringField(videoDoc, "authorId") !== actor.uid) {
    return jsonResponse(403, { error: "Only the post author can delete associated media" });
  }
  const storedPath = readStringField(videoDoc, "storagePath");
  if (storedPath && storedPath !== publicId) {
    return jsonResponse(403, { error: "Media publicId does not match video storagePath" });
  }
  const deliveryType = readStringField(videoDoc, "deliveryType") || "upload";

  const cloudName = env.CLOUDINARY_CLOUD_NAME || "idkq3e9l";
  const apiKey = env.CLOUDINARY_API_KEY;
  const apiSecret = env.CLOUDINARY_API_SECRET;
  if (!apiKey || !apiSecret) {
    return jsonResponse(200, {
      ok: true,
      deleted: false,
      reason: "cloudinary_credentials_not_configured",
    });
  }

  const timestamp = String(Math.floor(nowMs / 1000));
  const signBase =
    deliveryType === "authenticated"
      ? `public_id=${publicId}&timestamp=${timestamp}&type=authenticated${apiSecret}`
      : `public_id=${publicId}&timestamp=${timestamp}${apiSecret}`;
  const signature = await sha1Hex(signBase);
  const form = new URLSearchParams({
    public_id: publicId,
    timestamp,
    api_key: apiKey,
    signature,
  });
  if (deliveryType === "authenticated") {
    form.set("type", "authenticated");
  }

  const cloudinaryRes = await fetchImpl(
    `https://api.cloudinary.com/v1_1/${encodeURIComponent(cloudName)}/video/destroy`,
    {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: form.toString(),
    }
  );
  if (!cloudinaryRes.ok) {
    const errText = await cloudinaryRes.text();
    return jsonResponse(502, {
      error: `Cloudinary destroy failed (${cloudinaryRes.status}): ${errText}`,
    });
  }
  const resultJson = await cloudinaryRes.json();
  return jsonResponse(200, {
    ok: true,
    deleted: resultJson?.result === "ok" || resultJson?.result === "not found",
    cloudinaryResult: resultJson?.result || "unknown",
  });
}

function parseOwnerUidSet(env) {
  const raw = typeof env?.LIBRARY_OWNER_UID === "string" ? env.LIBRARY_OWNER_UID : "";
  return new Set(
    raw
      .split(",")
      .map((item) => item.trim())
      .filter((item) => ID_REGEX.test(item))
  );
}

function isLibraryOwnerActor(actor, env) {
  if (!actor?.uid) return false;
  const owners = parseOwnerUidSet(env);
  if (owners.size === 0) return false;
  return owners.has(actor.uid);
}

function readDoubleField(doc, name, fallback = 0) {
  const dbl = doc?.fields?.[name]?.doubleValue;
  if (typeof dbl === "number" && Number.isFinite(dbl)) return dbl;
  const intVal = readIntegerField(doc, name);
  return intVal !== null ? intVal : fallback;
}

function serializeMusicTrackDoc(doc) {
  const docId = doc?.name ? doc.name.split("/").pop() : "";
  const trackId = readStringField(doc, "trackId") || docId;
  return {
    trackId,
    title: readStringField(doc, "title") || "Untitled Track",
    artistName: readStringField(doc, "artistName") || "VYNOZA Sound",
    genre: readStringField(doc, "genre") || "Other",
    mood: readStringField(doc, "mood") || "",
    durationSeconds: readIntegerField(doc, "durationSeconds") ?? 30,
    fileSizeBytes: Math.trunc(readDoubleField(doc, "fileSizeBytes", 0)),
    mimeType: readStringField(doc, "mimeType") || "audio/mpeg",
    sha256: readStringField(doc, "sha256") || "",
    streamUrl: readStringField(doc, "streamUrl") || "",
    cloudinaryPublicId: readStringField(doc, "cloudinaryPublicId") || "",
    artworkUrl: readStringField(doc, "artworkUrl"),
    published: readBoolField(doc, "published", false),
    playCount: Math.trunc(readDoubleField(doc, "playCount", 0)),
    uploadedByUid: readStringField(doc, "uploadedByUid") || "",
    createdAtMs: readTimestampMs(doc, "createdAt") ?? 0,
    updatedAtMs: readTimestampMs(doc, "updatedAt") ?? 0,
  };
}

const ALLOWED_MUSIC_FORMATS = "aac,flac,m4a,mp3,ogg,opus,wav";
const MUSIC_MIME_REGEX = /^(audio\/[a-z0-9.+-]+|application\/ogg)$/i;
const CLOUDINARY_MUSIC_STREAM_REGEX = (cloudName, trackId) =>
  new RegExp(
    `^https://res\\.cloudinary\\.com/${escapeRegExp(cloudName)}/video/upload/(?:[^?#]*/)?vynoza/music/${escapeRegExp(trackId)}(?:\\.[a-z0-9]+)?$`
  );

const inFlightMusicSavesBySha256 = new Set();

function isValidCloudinaryMusicStreamUrl(rawUrl, cloudName, trackId) {
  if (typeof rawUrl !== "string") return false;
  const clean = rawUrl.trim();
  if (clean.length === 0 || clean.length > 600) return false;
  if (!ID_REGEX.test(trackId)) return false;
  return CLOUDINARY_MUSIC_STREAM_REGEX(cloudName, trackId).test(clean);
}

async function requireVerifiedSessionAndOwner(request, env, projectId, databaseId, actor, fetchImpl, nowMs, requireOwner = true) {
  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const sessionCheck = await verifyCallerSession(
    request,
    projectId,
    databaseId,
    actor,
    accessToken,
    fetchImpl,
    nowMs
  );
  if (sessionCheck.errorResponse) {
    return { errorResponse: sessionCheck.errorResponse };
  }
  const ownerSet = parseOwnerUidSet(env);
  const ownerConfigured = ownerSet.size > 0;
  const isOwner = ownerConfigured && ownerSet.has(actor.uid);
  if (requireOwner) {
    if (!ownerConfigured) {
      return {
        errorResponse: jsonResponse(503, {
          error: "LIBRARY_OWNER_UID secret is not configured on the Worker.",
          code: "library_owner_not_configured",
        }),
      };
    }
    if (!isOwner) {
      return {
        errorResponse: jsonResponse(403, {
          error: "Only the authorized VYNOZA library owner can manage library tracks.",
          code: "music_admin_forbidden",
        }),
      };
    }
  }
  return { accessToken, ownerConfigured, isOwner };
}

async function handleMusicAdminStatus(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  const ctx = await requireVerifiedSessionAndOwner(
    request,
    env,
    projectId,
    databaseId,
    actor,
    fetchImpl,
    nowMs,
    false
  );
  if (ctx.errorResponse) return ctx.errorResponse;

  const cloudName = env.CLOUDINARY_CLOUD_NAME || "idkq3e9l";
  const cloudinaryConfigured = Boolean(env.CLOUDINARY_API_KEY && env.CLOUDINARY_API_SECRET);
  return jsonResponse(200, {
    ok: true,
    isOwner: ctx.isOwner,
    uid: actor.uid,
    ownerConfigured: ctx.ownerConfigured,
    cloudinaryConfigured,
    cloudName,
  });
}

async function handleMusicAdminUploadSignature(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const publicId = typeof body?.publicId === "string" ? body.publicId.trim() : "";
  if (!ID_REGEX.test(publicId)) {
    return jsonResponse(400, { error: "Invalid track publicId" });
  }

  const ctx = await requireVerifiedSessionAndOwner(
    request,
    env,
    projectId,
    databaseId,
    actor,
    fetchImpl,
    nowMs,
    true
  );
  if (ctx.errorResponse) return ctx.errorResponse;

  const cloudName = env.CLOUDINARY_CLOUD_NAME || "idkq3e9l";
  const apiKey = env.CLOUDINARY_API_KEY;
  const apiSecret = env.CLOUDINARY_API_SECRET;
  if (!apiKey || !apiSecret) {
    return jsonResponse(503, {
      error: "Cloudinary API credentials (CLOUDINARY_API_KEY / CLOUDINARY_API_SECRET) are not configured on the Worker.",
      code: "cloudinary_credentials_not_configured",
    });
  }

  // Prevent overwriting an already-saved library track (whether owned by another owner or already committed).
  const existingDoc = await firestoreGetDoc(
    projectId,
    databaseId,
    `music_tracks/${publicId}`,
    ctx.accessToken,
    fetchImpl
  );
  if (existingDoc) {
    const existingOwner = readStringField(existingDoc, "uploadedByUid");
    if (existingOwner && existingOwner !== actor.uid) {
      return jsonResponse(403, {
        error: "This music track belongs to another owner.",
        code: "track_owner_mismatch",
      });
    }
    return jsonResponse(409, {
      error: "Track asset already exists in the library and cannot be overwritten.",
      code: "track_already_exists",
      trackId: publicId,
    });
  }

  const folder = "vynoza/music";
  const overwrite = "false";
  const allowedFormats = ALLOWED_MUSIC_FORMATS;
  const timestamp = String(Math.floor(nowMs / 1000));
  // Cloudinary signs all upload parameters (excluding file, api_key, resource_type) sorted alphabetically.
  const signPayload =
    `allowed_formats=${allowedFormats}&folder=${folder}&overwrite=${overwrite}&public_id=${publicId}&timestamp=${timestamp}${apiSecret}`;
  const signature = await sha1Hex(signPayload);

  return jsonResponse(200, {
    signed: true,
    cloudName,
    apiKey,
    timestamp,
    signature,
    folder,
    publicId,
    overwrite,
    allowedFormats,
    resourceType: "video",
    uploadEndpoint: `https://api.cloudinary.com/v1_1/${encodeURIComponent(cloudName)}/video/upload`,
  });
}

async function handleMusicAdminList(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  const ctx = await requireVerifiedSessionAndOwner(
    request,
    env,
    projectId,
    databaseId,
    actor,
    fetchImpl,
    nowMs,
    true
  );
  if (ctx.errorResponse) return ctx.errorResponse;

  const docs = await firestoreListDocs(
    projectId,
    databaseId,
    "music_tracks",
    ctx.accessToken,
    fetchImpl
  );
  const tracks = docs
    .map(serializeMusicTrackDoc)
    .sort((a, b) => (b.createdAtMs - a.createdAtMs) || a.title.localeCompare(b.title));
  return jsonResponse(200, { ok: true, tracks });
}

async function handleMusicAdminSave(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }

  const ctx = await requireVerifiedSessionAndOwner(
    request,
    env,
    projectId,
    databaseId,
    actor,
    fetchImpl,
    nowMs,
    true
  );
  if (ctx.errorResponse) return ctx.errorResponse;

  const cloudName = env.CLOUDINARY_CLOUD_NAME || "idkq3e9l";
  const trackId = typeof body?.trackId === "string" ? body.trackId.trim() : "";
  const title = typeof body?.title === "string" ? body.title.trim() : "";
  const artistName = typeof body?.artistName === "string" ? body.artistName.trim() : "";
  const genre = typeof body?.genre === "string" ? body.genre.trim() : "";
  const mood = typeof body?.mood === "string" ? body.mood.trim().slice(0, 50) : "";
  const durationSeconds = Number(body?.durationSeconds);
  const fileSizeBytes = Number(body?.fileSizeBytes);
  const rawMimeType = typeof body?.mimeType === "string" ? body.mimeType.trim().toLowerCase().slice(0, 80) : "";
  const sha256 = typeof body?.sha256 === "string" ? body.sha256.trim().toLowerCase() : "";
  const streamUrl = typeof body?.streamUrl === "string" ? body.streamUrl.trim() : "";
  const cloudinaryPublicId =
    typeof body?.cloudinaryPublicId === "string" ? body.cloudinaryPublicId.trim() : "";
  const artworkUrl =
    typeof body?.artworkUrl === "string" && body.artworkUrl.trim().length > 0
      ? body.artworkUrl.trim()
      : null;
  const published = typeof body?.published === "boolean" ? body.published : true;

  if (!ID_REGEX.test(trackId)) {
    return jsonResponse(400, { error: "Invalid trackId" });
  }
  if (title.length < 1 || title.length > 120) {
    return jsonResponse(400, { error: "Track title must be 1 to 120 characters" });
  }
  if (artistName.length < 1 || artistName.length > 100) {
    return jsonResponse(400, { error: "Artist name must be 1 to 100 characters" });
  }
  if (genre.length < 1 || genre.length > 50) {
    return jsonResponse(400, { error: "Genre must be 1 to 50 characters" });
  }
  if (!Number.isInteger(durationSeconds) || durationSeconds < 1 || durationSeconds > 1800) {
    return jsonResponse(400, { error: "Track duration must be between 1 and 1800 seconds" });
  }
  if (!Number.isInteger(fileSizeBytes) || fileSizeBytes < 1 || fileSizeBytes > 104_857_600) {
    return jsonResponse(400, { error: "Track file size must be between 1 byte and 100 MB" });
  }
  if (!MUSIC_MIME_REGEX.test(rawMimeType)) {
    return jsonResponse(400, { error: "Invalid audio MIME type; must be audio/* or application/ogg" });
  }
  if (!/^[a-f0-9]{64}$/.test(sha256)) {
    return jsonResponse(400, { error: "Invalid SHA-256 checksum" });
  }
  const expectedPublicId = `vynoza/music/${trackId}`;
  if (cloudinaryPublicId !== expectedPublicId) {
    return jsonResponse(400, { error: "Invalid Cloudinary music public_id (must equal vynoza/music/<trackId>)" });
  }
  if (!isValidCloudinaryMusicStreamUrl(streamUrl, cloudName, trackId)) {
    return jsonResponse(400, { error: "Invalid Cloudinary music stream URL" });
  }
  if (artworkUrl !== null && (!artworkUrl.startsWith("https://") || artworkUrl.length > 600)) {
    return jsonResponse(400, { error: "Artwork URL must use HTTPS and be under 600 characters" });
  }

  const docPath = `music_tracks/${trackId}`;
  const existingDoc = await firestoreGetDoc(projectId, databaseId, docPath, ctx.accessToken, fetchImpl);
  if (existingDoc) {
    const existingOwner = readStringField(existingDoc, "uploadedByUid");
    if (existingOwner && existingOwner !== actor.uid) {
      return jsonResponse(403, {
        error: "You do not have permission to modify another owner's track.",
        code: "track_owner_mismatch",
      });
    }
    const existingSha = readStringField(existingDoc, "sha256");
    const existingPublicId = readStringField(existingDoc, "cloudinaryPublicId");
    const existingStreamUrl = readStringField(existingDoc, "streamUrl");
    if (
      (existingSha && existingSha.toLowerCase() !== sha256) ||
      (existingPublicId && existingPublicId !== cloudinaryPublicId) ||
      (existingStreamUrl && existingStreamUrl !== streamUrl)
    ) {
      return jsonResponse(409, {
        error: "Immutable audio asset fields cannot be overwritten on an existing track.",
        code: "immutable_audio_asset",
      });
    }
  } else {
    // Server-side SHA-256 duplicate prevention across concurrent or repeated requests
    if (inFlightMusicSavesBySha256.has(sha256)) {
      return jsonResponse(409, {
        error: "An upload with this exact audio checksum is already in progress.",
        code: "duplicate_sha256_in_flight",
      });
    }
    inFlightMusicSavesBySha256.add(sha256);
    try {
      const matchingHashDocs = await firestoreRunQuery(
        projectId,
        databaseId,
        {
          from: [{ collectionId: "music_tracks" }],
          where: {
            fieldFilter: {
              field: { fieldPath: "sha256" },
              op: "EQUAL",
              value: { stringValue: sha256 },
            },
          },
          limit: 5,
        },
        ctx.accessToken,
        fetchImpl
      );
      const conflictingDoc = matchingHashDocs.find((doc) => {
        const docId = doc?.name ? doc.name.split("/").pop() : "";
        const docTrackId = readStringField(doc, "trackId") || docId;
        return docTrackId && docTrackId !== trackId;
      });
      if (conflictingDoc) {
        const conflictingId =
          readStringField(conflictingDoc, "trackId") ||
          (conflictingDoc?.name ? conflictingDoc.name.split("/").pop() : "");
        return jsonResponse(409, {
          error: "Duplicate audio file already exists in the VYNOZA library.",
          code: "duplicate_sha256",
          existingTrackId: conflictingId,
        });
      }
      return await persistMusicTrackSave({
        projectId,
        databaseId,
        docPath,
        existingDoc: null,
        actor,
        trackId,
        title,
        artistName,
        genre,
        mood,
        durationSeconds,
        fileSizeBytes,
        mimeType: rawMimeType,
        sha256,
        streamUrl,
        cloudinaryPublicId,
        artworkUrl,
        published,
        nowMs,
        accessToken: ctx.accessToken,
        fetchImpl,
      });
    } finally {
      inFlightMusicSavesBySha256.delete(sha256);
    }
  }

  return persistMusicTrackSave({
    projectId,
    databaseId,
    docPath,
    existingDoc,
    actor,
    trackId,
    title,
    artistName,
    genre,
    mood,
    durationSeconds,
    fileSizeBytes,
    mimeType: rawMimeType,
    sha256,
    streamUrl,
    cloudinaryPublicId,
    artworkUrl,
    published,
    nowMs,
    accessToken: ctx.accessToken,
    fetchImpl,
  });
}

async function persistMusicTrackSave({
  projectId,
  databaseId,
  docPath,
  existingDoc,
  actor,
  trackId,
  title,
  artistName,
  genre,
  mood,
  durationSeconds,
  fileSizeBytes,
  mimeType,
  sha256,
  streamUrl,
  cloudinaryPublicId,
  artworkUrl,
  published,
  nowMs,
  accessToken,
  fetchImpl,
}) {
  const nowIso = new Date(nowMs).toISOString();
  const createdAtIso = existingDoc?.fields?.createdAt?.timestampValue || nowIso;
  const playCount = existingDoc ? (readIntegerField(existingDoc, "playCount") ?? 0) : 0;
  const uploadedByUid = existingDoc ? (readStringField(existingDoc, "uploadedByUid") || actor.uid) : actor.uid;

  const fields = {
    trackId: { stringValue: trackId },
    title: { stringValue: title },
    artistName: { stringValue: artistName },
    genre: { stringValue: genre },
    mood: { stringValue: mood },
    durationSeconds: { integerValue: String(durationSeconds) },
    fileSizeBytes: { integerValue: String(fileSizeBytes) },
    mimeType: { stringValue: mimeType },
    sha256: { stringValue: sha256 },
    streamUrl: { stringValue: streamUrl },
    cloudinaryPublicId: { stringValue: cloudinaryPublicId },
    published: { booleanValue: published },
    playCount: { integerValue: String(playCount) },
    uploadedByUid: { stringValue: uploadedByUid },
    createdAt: { timestampValue: createdAtIso },
    updatedAt: { timestampValue: nowIso },
  };
  if (artworkUrl !== null) {
    fields.artworkUrl = { stringValue: artworkUrl };
  }

  const updateMaskFields = [
    "trackId",
    "title",
    "artistName",
    "genre",
    "mood",
    "durationSeconds",
    "fileSizeBytes",
    "mimeType",
    "sha256",
    "streamUrl",
    "cloudinaryPublicId",
    "artworkUrl",
    "published",
    "playCount",
    "uploadedByUid",
    "createdAt",
    "updatedAt",
  ];

  const savedDoc = await firestorePatchDoc(
    projectId,
    databaseId,
    docPath,
    fields,
    updateMaskFields,
    accessToken,
    fetchImpl
  );
  return jsonResponse(200, {
    ok: true,
    track: serializeMusicTrackDoc(savedDoc),
  });
}

async function handleMusicAdminDelete(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const trackId = typeof body?.trackId === "string" ? body.trackId.trim() : "";
  const requestedPublicId = typeof body?.publicId === "string" ? body.publicId.trim() : "";
  if (!ID_REGEX.test(trackId)) {
    return jsonResponse(400, { error: "Invalid trackId" });
  }

  const ctx = await requireVerifiedSessionAndOwner(
    request,
    env,
    projectId,
    databaseId,
    actor,
    fetchImpl,
    nowMs,
    true
  );
  if (ctx.errorResponse) return ctx.errorResponse;

  const docPath = `music_tracks/${trackId}`;
  const expectedPublicId = `vynoza/music/${trackId}`;
  const existingDoc = await firestoreGetDoc(projectId, databaseId, docPath, ctx.accessToken, fetchImpl);
  if (!existingDoc && !requestedPublicId) {
    return jsonResponse(404, { error: "Music track not found" });
  }

  let effectivePublicId;
  if (existingDoc) {
    const existingOwner = readStringField(existingDoc, "uploadedByUid");
    if (existingOwner && existingOwner !== actor.uid) {
      return jsonResponse(403, {
        error: "You do not have permission to delete another owner's track.",
        code: "track_owner_mismatch",
      });
    }
    const storedPublicId = (readStringField(existingDoc, "cloudinaryPublicId") || "").trim();
    if (storedPublicId && !storedPublicId.startsWith("vynoza/music/")) {
      return jsonResponse(403, {
        error: "Invalid Cloudinary music public_id scope",
        code: "invalid_music_public_id",
      });
    }
    if (requestedPublicId && storedPublicId && requestedPublicId !== storedPublicId) {
      return jsonResponse(403, {
        error: "Requested publicId does not match the stored music track.",
        code: "invalid_music_public_id",
      });
    }
    effectivePublicId = storedPublicId;
  } else {
    // Orphaned-upload cleanup (only allowed strictly within vynoza/music/<vyz_trackId> when no Firestore doc exists)
    if (!trackId.startsWith("vyz_") || requestedPublicId !== expectedPublicId) {
      return jsonResponse(403, {
        error: "Invalid Cloudinary music public_id scope",
        code: "invalid_music_public_id",
      });
    }
    effectivePublicId = requestedPublicId;
  }

  let cloudinaryResult = "skipped_no_asset";
  if (effectivePublicId) {
    const cloudName = env.CLOUDINARY_CLOUD_NAME || "idkq3e9l";
    const apiKey = env.CLOUDINARY_API_KEY;
    const apiSecret = env.CLOUDINARY_API_SECRET;
    if (!apiKey || !apiSecret) {
      return jsonResponse(503, {
        error: "Cloudinary API credentials are not configured on the Worker.",
        code: "cloudinary_credentials_not_configured",
      });
    }
    const timestamp = String(Math.floor(nowMs / 1000));
    const signBase = `public_id=${effectivePublicId}&timestamp=${timestamp}${apiSecret}`;
    const signature = await sha1Hex(signBase);
    const form = new URLSearchParams({
      public_id: effectivePublicId,
      timestamp,
      api_key: apiKey,
      signature,
    });
    const cloudinaryRes = await fetchImpl(
      `https://api.cloudinary.com/v1_1/${encodeURIComponent(cloudName)}/video/destroy`,
      {
        method: "POST",
        headers: { "content-type": "application/x-www-form-urlencoded" },
        body: form.toString(),
      }
    );
    if (!cloudinaryRes.ok) {
      const errText = await cloudinaryRes.text();
      return jsonResponse(502, {
        error: `Cloudinary destroy failed (${cloudinaryRes.status}): ${errText}`,
      });
    }
    const resultJson = await cloudinaryRes.json();
    cloudinaryResult = resultJson?.result || "unknown";
    if (cloudinaryResult !== "ok" && cloudinaryResult !== "not found") {
      return jsonResponse(502, {
        error: `Cloudinary rejected asset deletion (${cloudinaryResult})`,
      });
    }
  }

  if (existingDoc) {
    await firestoreDeleteDoc(projectId, databaseId, docPath, ctx.accessToken, fetchImpl);
  }
  return jsonResponse(200, {
    ok: true,
    deleted: true,
    trackId,
    cloudinaryResult,
  });
}

export async function handleRequest(request, env, dependencies = {}) {
  try {
    return await dispatchRequest(request, env, dependencies);
  } catch (err) {
    if (err instanceof ServiceAccountConfigError) {
      return jsonResponse(503, { error: err.message, code: err.code });
    }
    return jsonResponse(500, {
      error: "Internal Worker error",
      code: "internal_error",
    });
  }
}

async function dispatchRequest(request, env, dependencies = {}) {
  const fetchImpl = dependencies.fetchImpl || fetch;
  const nowMs = dependencies.nowMs ? dependencies.nowMs() : Date.now();
  const url = new URL(request.url);

  if (request.method === "GET" && url.pathname === "/health") {
    return jsonResponse(200, { ok: true, service: "vynoza-push-worker" });
  }

  if (request.method !== "POST") {
    return jsonResponse(404, { error: "Not found" });
  }

  const allowedRoutes = new Set([
    "/notify",
    "/session/login",
    "/session/revoke",
    "/session/logout",
    "/media/delete",
    "/media/upload-signature",
    "/media/playback-url",
    "/discover/creators",
    "/discover/username",
    "/music/admin/status",
    "/music/admin/upload-signature",
    "/music/admin/tracks/list",
    "/music/admin/tracks/save",
    "/music/admin/delete",
  ]);
  if (!allowedRoutes.has(url.pathname)) {
    return jsonResponse(404, { error: "Not found" });
  }

  const projectId = env.FIREBASE_PROJECT_ID;
  const databaseId = env.FIRESTORE_DATABASE_ID;
  if (!projectId || !databaseId) {
    return jsonResponse(500, { error: "Firebase project configuration missing" });
  }

  const authResult = await authenticateActor(request, projectId, fetchImpl, nowMs);
  if (authResult.errorResponse) {
    return authResult.errorResponse;
  }

  if (url.pathname === "/notify") {
    return handleNotify(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/session/login") {
    return handleSessionLogin(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/session/revoke") {
    return handleSessionRevoke(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/session/logout") {
    return handleSessionLogout(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/media/upload-signature") {
    return handleMediaUploadSignature(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/media/playback-url") {
    return handleMediaPlaybackUrl(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/discover/creators") {
    return handleDiscoverCreators(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/discover/username") {
    return handleDiscoverUsername(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/music/admin/status") {
    return handleMusicAdminStatus(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/music/admin/upload-signature") {
    return handleMusicAdminUploadSignature(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/music/admin/tracks/list") {
    return handleMusicAdminList(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/music/admin/tracks/save") {
    return handleMusicAdminSave(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/music/admin/delete") {
    return handleMusicAdminDelete(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  return handleMediaDelete(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
}

export default {
  async fetch(request, env) {
    return handleRequest(request, env);
  },
};
