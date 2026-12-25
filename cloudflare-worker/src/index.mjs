const GOOGLE_JWK_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const GOOGLE_OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;
const SESSION_TTL_MS = 30 * 24 * 60 * 60 * 1000;

const DEFAULT_GOOGLE_OAUTH_SCOPES = [
  "https://www.googleapis.com/auth/datastore",
  "https://www.googleapis.com/auth/firebase.messaging",
];
const ADMIN_SETUP_GOOGLE_OAUTH_SCOPES = [
  "https://www.googleapis.com/auth/datastore",
  "https://www.googleapis.com/auth/identitytoolkit",
];
const ADMIN_SETUP_CONFIG_DOC_PATH = "app_config/vynoza_admin_setup";
const ADMIN_SETUP_TOKEN_TTL_SEC = 600;
const ADMIN_SETUP_MAX_FAILED_ATTEMPTS = 5;
const ADMIN_SETUP_RATE_LIMIT_WINDOW_MS = 15 * 60 * 1000;
const SETUP_EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;

let cachedJwks = {
  keysByKid: new Map(),
  expiresAtMs: 0,
};

let cachedOAuthMemoryByKey = new Map();

let cachedPrivateKey = {
  pem: null,
  cryptoKey: null,
};

let cachedAdminSetupCompleted = new Map();
let failedAdminSetupAttemptsByIp = new Map();
let messageRateLimitBySender = new Map();
let dispatchedMessagePushKeys = new Set();

export function resetWorkerCachesForTest() {
  cachedJwks = { keysByKid: new Map(), expiresAtMs: 0 };
  cachedOAuthMemoryByKey = new Map();
  cachedPrivateKey = { pem: null, cryptoKey: null };
  cachedAdminSetupCompleted = new Map();
  failedAdminSetupAttemptsByIp = new Map();
  messageRateLimitBySender = new Map();
  dispatchedMessagePushKeys = new Set();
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

function logWorkerDiagnostic(route, stage, code, status, meta = {}) {
  const payload = {
    tag: "vynoza_worker_diag",
    route: route || "unknown",
    stage: stage || "unknown",
    code: code || "unknown",
    status,
    ...meta,
  };
  const line = JSON.stringify(payload);
  if (status >= 500) {
    console.error(line);
  } else {
    console.warn(line);
  }
}

class ServiceAccountConfigError extends Error {
  constructor(message, code = "service_account_config_error", stage = "service_account_config", meta = {}) {
    super(message);
    this.name = "ServiceAccountConfigError";
    this.code = code;
    this.stage = stage;
    this.meta = meta;
  }
}

function stripInvisibleChars(raw) {
  return raw.replace(/[\u200B-\u200D\u2060\uFEFF]/g, "");
}

function stripOuterQuotesAndComma(raw) {
  let candidate = stripInvisibleChars(raw).trim();
  for (let i = 0; i < 3; i += 1) {
    const before = candidate;
    if (candidate.endsWith(",") && !candidate.endsWith("}")) {
      candidate = candidate.slice(0, -1).trim();
    }
    if (
      (candidate.startsWith('\\"') && candidate.endsWith('\\"') && candidate.length >= 4) ||
      (candidate.startsWith("\\'") && candidate.endsWith("\\'") && candidate.length >= 4)
    ) {
      candidate = candidate.slice(2, -2).trim();
    } else if (
      (candidate.startsWith('"') && candidate.endsWith('"') && candidate.length >= 2) ||
      (candidate.startsWith("'") && candidate.endsWith("'") && candidate.length >= 2) ||
      (candidate.startsWith("\u201C") && candidate.endsWith("\u201D") && candidate.length >= 2) ||
      (candidate.startsWith("\u2018") && candidate.endsWith("\u2019") && candidate.length >= 2)
    ) {
      candidate = candidate.slice(1, -1).trim();
    }
    if (candidate === before) break;
  }
  return candidate;
}

function normalizeServiceAccountEmail(rawInput) {
  if (typeof rawInput !== "string") return "";
  let candidate = stripOuterQuotesAndComma(rawInput);
  if (/^FIREBASE_SERVICE_ACCOUNT_EMAIL\s*=/.test(candidate)) {
    candidate = stripOuterQuotesAndComma(candidate.replace(/^FIREBASE_SERVICE_ACCOUNT_EMAIL\s*=/, ""));
  }
  return candidate;
}

function extractPrivateKeyFromJsonFieldMatch(rawCandidate) {
  const fieldMatch = /"private_key"\s*:\s*"((?:\\.|[^"\\])*)"/.exec(rawCandidate);
  if (!fieldMatch) return null;
  try {
    const parsedValue = JSON.parse(`"${fieldMatch[1]}"`);
    return typeof parsedValue === "string" ? parsedValue.trim() : null;
  } catch {
    return fieldMatch[1].trim();
  }
}

function extractPrivateKeyString(rawInput) {
  if (typeof rawInput !== "string") {
    throw new ServiceAccountConfigError(
      "Service account private key is not configured",
      "service_account_key_missing",
      "service_account_config"
    );
  }
  let candidate = stripOuterQuotesAndComma(rawInput);
  if (/^FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY\s*=/.test(candidate)) {
    candidate = stripOuterQuotesAndComma(candidate.replace(/^FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY\s*=/, ""));
  }
  const propMatch = /^"?private_key"?\s*:\s*([\s\S]+)$/.exec(candidate);
  if (propMatch && !candidate.startsWith("{")) {
    const jsonExtracted = extractPrivateKeyFromJsonFieldMatch(candidate);
    candidate = jsonExtracted !== null ? jsonExtracted : stripOuterQuotesAndComma(propMatch[1]);
  }
  if (candidate.startsWith("{")) {
    let parsedJson = null;
    try {
      parsedJson = JSON.parse(candidate);
    } catch {
      const extracted = extractPrivateKeyFromJsonFieldMatch(candidate);
      if (extracted !== null) {
        candidate = extracted;
      } else {
        throw new ServiceAccountConfigError(
          "Service account private key JSON could not be parsed",
          "service_account_key_json_invalid",
          "service_account_pem_parse"
        );
      }
    }
    if (parsedJson !== null) {
      if (typeof parsedJson?.private_key === "string") {
        candidate = parsedJson.private_key.trim();
      } else {
        throw new ServiceAccountConfigError(
          "Service account JSON is missing private_key field",
          "service_account_key_json_invalid",
          "service_account_pem_parse"
        );
      }
    }
  } else if (candidate.includes('"private_key"')) {
    const extracted = extractPrivateKeyFromJsonFieldMatch(candidate);
    if (extracted !== null) {
      candidate = extracted;
    }
  }

  return candidate
    .replace(/\\u000[aAdD]/g, "\n")
    .replace(/\\u002[bB]/g, "+")
    .replace(/\\u002[fF]/g, "/")
    .replace(/\\u003[dD]/g, "=")
    .replace(/\\+\//g, "/")
    .replace(/(?:\\+r\\+n|\\+n|\\+r)/g, "\n")
    .replace(/\r\n?/g, "\n")
    .trim();
}

export function pemToPkcs8Bytes(pem) {
  let normalizedPem = extractPrivateKeyString(pem);
  if (!normalizedPem) {
    throw new ServiceAccountConfigError(
      "Service account private key is empty",
      "service_account_key_missing",
      "service_account_config"
    );
  }
  if (!normalizedPem.includes("-----BEGIN ")) {
    try {
      const decoded = new TextDecoder("utf-8", { fatal: true }).decode(decodeBase64UrlToBytes(normalizedPem));
      if (decoded.includes("-----BEGIN ") || decoded.includes('"private_key"')) {
        normalizedPem = extractPrivateKeyString(decoded);
      }
    } catch {
      // Fall through to PKCS#8 body decode
    }
  }
  if (normalizedPem.includes("REPLACE_WITH_SERVICE_ACCOUNT_PRIVATE_KEY")) {
    throw new ServiceAccountConfigError(
      "Service account private key still contains template placeholder",
      "service_account_key_placeholder",
      "service_account_pem_parse"
    );
  }
  if (normalizedPem.includes("-----BEGIN RSA PRIVATE KEY-----")) {
    throw new ServiceAccountConfigError(
      "Service account private key must be PKCS#8 PEM (BEGIN PRIVATE KEY), not PKCS#1 RSA PRIVATE KEY",
      "service_account_key_pkcs1_unsupported",
      "service_account_pem_parse"
    );
  }
  if (normalizedPem.includes("-----BEGIN ENCRYPTED PRIVATE KEY-----")) {
    throw new ServiceAccountConfigError(
      "Service account private key must be unencrypted PKCS#8 PEM",
      "service_account_key_encrypted_unsupported",
      "service_account_pem_parse"
    );
  }
  const hasBegin = normalizedPem.includes("-----BEGIN PRIVATE KEY-----");
  const hasEnd = normalizedPem.includes("-----END PRIVATE KEY-----");
  if (hasBegin !== hasEnd) {
    throw new ServiceAccountConfigError(
      "Service account private key PEM is truncated (missing BEGIN or END PRIVATE KEY)",
      "service_account_key_truncated",
      "service_account_pem_parse"
    );
  }
  if (!hasBegin && !hasEnd && /-----BEGIN [A-Z0-9 ]+-----/.test(normalizedPem)) {
    throw new ServiceAccountConfigError(
      "Service account private key must be an unencrypted PKCS#8 PEM (BEGIN PRIVATE KEY)",
      "service_account_key_unsupported_pem",
      "service_account_pem_parse"
    );
  }
  if (hasBegin && hasEnd) {
    const pemMatch = /-----BEGIN PRIVATE KEY-----([\s\S]*?)-----END PRIVATE KEY-----/.exec(normalizedPem);
    if (!pemMatch) {
      throw new ServiceAccountConfigError(
        "Service account private key PEM markers are malformed or out of order",
        "service_account_key_truncated",
        "service_account_pem_parse"
      );
    }
    try {
      return decodeBase64ToBytes(pemMatch[1]);
    } catch {
      throw new ServiceAccountConfigError(
        "Service account private key contains invalid Base64/PEM data",
        "service_account_key_invalid_base64",
        "service_account_pem_decode"
      );
    }
  }
  try {
    return decodeBase64ToBytes(normalizedPem);
  } catch {
    throw new ServiceAccountConfigError(
      "Service account private key contains invalid Base64/PEM data",
      "service_account_key_invalid_base64",
      "service_account_pem_decode"
    );
  }
}

async function importServiceAccountPrivateKey(pem) {
  if (cachedPrivateKey.pem === pem && cachedPrivateKey.cryptoKey) {
    return cachedPrivateKey.cryptoKey;
  }
  const pkcs8Bytes = pemToPkcs8Bytes(pem);
  let key;
  try {
    key = await crypto.subtle.importKey(
      "pkcs8",
      pkcs8Bytes,
      { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
      false,
      ["sign"]
    );
  } catch {
    throw new ServiceAccountConfigError(
      "Service account private key is not valid PKCS#8 RSA DER data",
      "service_account_key_pkcs8_invalid",
      "service_account_key_import"
    );
  }
  cachedPrivateKey = { pem, cryptoKey: key };
  return key;
}

export async function getGoogleAccessToken(env, fetchImpl = fetch, nowMs = Date.now(), options = {}) {
  const scopes =
    Array.isArray(options?.scopes) && options.scopes.length > 0
      ? options.scopes
      : DEFAULT_GOOGLE_OAUTH_SCOPES;
  const cacheKey =
    typeof options?.cacheKey === "string" && options.cacheKey.trim().length > 0
      ? options.cacheKey.trim()
      : "google_oauth";

  const memCached = cachedOAuthMemoryByKey.get(cacheKey);
  if (memCached?.accessToken && nowMs < memCached.expiresAtMs - 60_000) {
    return memCached.accessToken;
  }

  if (env.DB) {
    const cachedRow = await env.DB.prepare(
      "SELECT access_token, expires_at_ms FROM oauth_cache WHERE cache_key = ?"
    )
      .bind(cacheKey)
      .first();
    if (cachedRow && cachedRow.access_token && Number(cachedRow.expires_at_ms) > nowMs + 60_000) {
      cachedOAuthMemoryByKey.set(cacheKey, {
        accessToken: cachedRow.access_token,
        expiresAtMs: Number(cachedRow.expires_at_ms),
      });
      return cachedRow.access_token;
    }
  }

  const email = normalizeServiceAccountEmail(env.FIREBASE_SERVICE_ACCOUNT_EMAIL);
  const privateKeyPem = typeof env.FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY === "string"
    ? env.FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY.trim()
    : "";
  if (!email && !privateKeyPem) {
    throw new ServiceAccountConfigError(
      "Service account credentials are not configured",
      "service_account_not_configured",
      "service_account_config"
    );
  }
  if (!email) {
    throw new ServiceAccountConfigError(
      "FIREBASE_SERVICE_ACCOUNT_EMAIL secret is missing or empty",
      "service_account_email_missing",
      "service_account_config"
    );
  }
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    throw new ServiceAccountConfigError(
      "FIREBASE_SERVICE_ACCOUNT_EMAIL secret format is invalid",
      "service_account_email_invalid",
      "service_account_config"
    );
  }
  if (!privateKeyPem) {
    throw new ServiceAccountConfigError(
      "FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY secret is missing or empty",
      "service_account_key_missing",
      "service_account_config"
    );
  }

  const nowSec = Math.floor(nowMs / 1000);
  const headerB64 = encodeJsonBase64Url({ alg: "RS256", typ: "JWT" });
  const claimB64 = encodeJsonBase64Url({
    iss: email,
    scope: scopes.join(" "),
    aud: GOOGLE_OAUTH_TOKEN_URL,
    iat: nowSec,
    exp: nowSec + 3600,
  });

  const privateKey = await importServiceAccountPrivateKey(privateKeyPem);
  let sigBuffer;
  try {
    sigBuffer = await crypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      privateKey,
      new TextEncoder().encode(`${headerB64}.${claimB64}`)
    );
  } catch {
    throw new ServiceAccountConfigError(
      "Failed to sign Google service-account JWT assertion",
      "service_account_sign_failed",
      "service_account_jwt_sign"
    );
  }
  const assertion = `${headerB64}.${claimB64}.${uint8ArrayToBase64Url(new Uint8Array(sigBuffer))}`;

  let tokenRes;
  try {
    tokenRes = await fetchImpl(GOOGLE_OAUTH_TOKEN_URL, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
        assertion,
      }).toString(),
    });
  } catch {
    throw new ServiceAccountConfigError(
      "Failed to reach Google OAuth token endpoint",
      "service_account_oauth_network_error",
      "service_account_oauth_exchange"
    );
  }
  if (!tokenRes.ok) {
    const errText = await tokenRes.text();
    let oauthError = "unknown";
    try {
      const parsedOAuthErr = JSON.parse(errText);
      if (typeof parsedOAuthErr?.error === "string" && /^[a-z0-9_.-]{1,64}$/i.test(parsedOAuthErr.error)) {
        oauthError = parsedOAuthErr.error;
      }
    } catch {
      // Ignore non-JSON error body to avoid logging unsafe payloads
    }
    throw new ServiceAccountConfigError(
      `Google service-account OAuth token generation failed (${oauthError})`,
      "service_account_oauth_rejected",
      "service_account_oauth_exchange",
      { oauthStatus: tokenRes.status, oauthError }
    );
  }
  const tokenJson = await tokenRes.json();
  if (!tokenJson?.access_token) {
    throw new ServiceAccountConfigError(
      "Google OAuth response missing access_token",
      "service_account_oauth_missing_token",
      "service_account_oauth_exchange"
    );
  }

  const expiresInSec = Number(tokenJson.expires_in) || 3600;
  const expiresAtMs = nowMs + Math.max(expiresInSec - 300, 60) * 1000;
  cachedOAuthMemoryByKey.set(cacheKey, {
    accessToken: tokenJson.access_token,
    expiresAtMs,
  });

  if (env.DB) {
    await env.DB.prepare(
      "INSERT INTO oauth_cache (cache_key, access_token, expires_at_ms) VALUES (?, ?, ?) " +
        "ON CONFLICT(cache_key) DO UPDATE SET access_token = excluded.access_token, expires_at_ms = excluded.expires_at_ms"
    )
      .bind(cacheKey, tokenJson.access_token, expiresAtMs)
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

async function firestoreCreateDocIfNotExists(projectId, databaseId, relativePath, fields, accessToken, fetchImpl) {
  const res = await fetchImpl(`${firestoreDocUrl(projectId, databaseId, relativePath)}?currentDocument.exists=false`, {
    method: "PATCH",
    headers: {
      authorization: `Bearer ${accessToken}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({ fields }),
  });
  if (res.status === 409) {
    return { created: false };
  }
  if (!res.ok) {
    const errText = await res.text();
    if (
      res.status === 400 &&
      (errText.includes("ALREADY_EXISTS") ||
        errText.includes("FAILED_PRECONDITION") ||
        errText.toLowerCase().includes("already exists"))
    ) {
      return { created: false };
    }
    throw new Error(`Firestore CREATE ${relativePath} failed (${res.status}): ${errText}`);
  }
  return { created: true, doc: await res.json() };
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
  if (type === "message") return readBoolField(prefDoc, "messagesEnabled", true);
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

function normalizeCloudinaryConfigValue(rawInput, envVarName) {
  if (typeof rawInput !== "string") return "";
  let candidate = stripOuterQuotesAndComma(rawInput);
  if (envVarName) {
    const prefixRegex = new RegExp(`^${envVarName}\\s*=`);
    if (prefixRegex.test(candidate)) {
      candidate = stripOuterQuotesAndComma(candidate.replace(prefixRegex, ""));
    }
  }
  return candidate.replace(/[\r\n]+/g, "").trim();
}

export function resolveCloudinaryConfig(env) {
  const cloudName = normalizeCloudinaryConfigValue(env?.CLOUDINARY_CLOUD_NAME, "CLOUDINARY_CLOUD_NAME") || "idkq3e9l";
  const apiKey = normalizeCloudinaryConfigValue(env?.CLOUDINARY_API_KEY, "CLOUDINARY_API_KEY");
  const apiSecret = normalizeCloudinaryConfigValue(env?.CLOUDINARY_API_SECRET, "CLOUDINARY_API_SECRET");
  return {
    cloudName,
    apiKey,
    apiSecret,
    configured: Boolean(apiKey && apiSecret),
  };
}

const CLOUDINARY_SIGNATURE_EXCLUDED_KEYS = new Set([
  "file",
  "cloud_name",
  "resource_type",
  "api_key",
  "signature",
]);

export async function buildCloudinaryUploadSignature(params, apiSecret) {
  const cleanSecret = normalizeCloudinaryConfigValue(apiSecret, "CLOUDINARY_API_SECRET");
  if (!cleanSecret) {
    throw new Error("Cloudinary API secret is missing or empty");
  }
  const entries = [];
  if (params && typeof params === "object") {
    for (const key of Object.keys(params)) {
      if (CLOUDINARY_SIGNATURE_EXCLUDED_KEYS.has(key)) continue;
      const rawVal = params[key];
      if (rawVal === undefined || rawVal === null) continue;
      const valStr = String(rawVal);
      if (valStr.length === 0) continue;
      entries.push([key, valStr]);
    }
  }
  entries.sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
  const paramString = entries.map(([k, v]) => `${k}=${v}`).join("&");
  return sha1Hex(`${paramString}${cleanSecret}`);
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
  const route = new URL(request.url).pathname;
  const authHeader = request.headers.get("authorization") || "";
  const bearerMatch = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
  if (!bearerMatch) {
    logWorkerDiagnostic(route, "firebase_auth", "missing_bearer_token", 401);
    return { errorResponse: jsonResponse(401, { error: "Missing Authorization Bearer token", code: "missing_bearer_token" }) };
  }
  try {
    const actor = await verifyFirebaseIdToken(bearerMatch[1].trim(), projectId, fetchImpl, nowMs);
    return { actor };
  } catch (err) {
    logWorkerDiagnostic(route, "firebase_auth", "invalid_firebase_token", 401);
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

  if (parseOwnerUidSet(env).size > 0) {
    await syncOwnerVerifiedBadgeForProfile(projectId, databaseId, actor.uid, null, env, accessToken, fetchImpl);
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

  const { cloudName, apiKey, apiSecret, configured: cloudinaryConfigured } = resolveCloudinaryConfig(env);
  const requiresProtectedDelivery = visibility === "followers" || visibility === "private";

  if (!requiresProtectedDelivery) {
    return jsonResponse(200, {
      signed: false,
      cloudName,
      deliveryType: "upload",
      reason: "public_visibility",
    });
  }

  if (!cloudinaryConfigured) {
    return jsonResponse(503, {
      error: "Protected media upload signing credentials are not configured on the Worker.",
      code: "cloudinary_credentials_not_configured",
      signed: false,
    });
  }

  const folder = "vynoza/videos";
  const timestamp = String(Math.floor(nowMs / 1000));
  const uploadType = "authenticated";
  const signature = await buildCloudinaryUploadSignature(
    {
      folder,
      timestamp,
      type: uploadType,
    },
    apiSecret
  );
  if (!apiKey || !timestamp || !signature) {
    return jsonResponse(503, {
      error: "Protected media upload signing failed to produce valid credentials.",
      code: "cloudinary_signing_failed",
      signed: false,
    });
  }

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

  const authorId = readStringField(videoDoc, "authorId");
  const authorDoc = authorId
    ? await firestoreGetDoc(projectId, databaseId, `users_public/${authorId}`, accessToken, fetchImpl)
    : null;
  const allowVideoDownloads = readBoolField(authorDoc, "allowVideoDownloads", true);
  const purpose = typeof body?.purpose === "string" ? body.purpose.trim().toLowerCase() : "playback";
  if (purpose === "download" && !allowVideoDownloads && authorId !== actor.uid) {
    return jsonResponse(403, {
      error: "Downloads are disabled by this creator.",
      code: "downloads_disabled",
    });
  }

  const deliveryType = readStringField(videoDoc, "deliveryType") || "upload";
  const storagePath = readStringField(videoDoc, "storagePath");
  const legacyUrl = readStringField(videoDoc, "playbackUrl");

  if (deliveryType === "authenticated") {
    const { cloudName, apiSecret } = resolveCloudinaryConfig(env);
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
      downloadAllowed: allowVideoDownloads || authorId === actor.uid,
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
    downloadAllowed: allowVideoDownloads || authorId === actor.uid,
    expiresAt: null,
    signingMode: "legacy_public_upload",
  });
}

function serializePublicProfileDoc(doc, env = null, grantedVerifiedSet = null) {
  const userId = readStringField(doc, "userId") || (doc?.name ? doc.name.split("/").pop() : "");
  const isOwner = env ? isVerifiedOwnerUid(userId, env) : false;
  const isGranted = grantedVerifiedSet instanceof Set ? grantedVerifiedSet.has(userId) : false;
  const verifiedOwner = env || grantedVerifiedSet instanceof Set
    ? (isOwner || isGranted)
    : readBoolField(doc, "verifiedOwner", false);
  return {
    userId,
    username: readStringField(doc, "username") || "",
    displayName: readStringField(doc, "displayName") || "",
    bio: readStringField(doc, "bio") || "",
    avatarUrl: readStringField(doc, "avatarUrl"),
    discoverable: readBoolField(doc, "discoverable", true),
    privateAccount: readBoolField(doc, "privateAccount", false),
    allowVideoDownloads: readBoolField(doc, "allowVideoDownloads", true),
    verifiedOwner,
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

  const [candidateDocs, actorBlockedDocs, grantedVerifiedMap] = await Promise.all([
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
    loadGrantedVerifiedAccountsMap(projectId, databaseId, accessToken, fetchImpl),
  ]);
  const grantedVerifiedSet = new Set(grantedVerifiedMap.keys());

  const blockedByActor = new Set(
    actorBlockedDocs
      .map((doc) => readStringField(doc, "blockedUserId") || (doc?.name ? doc.name.split("/").pop() : ""))
      .filter(Boolean)
  );

  const visibleCandidates = candidateDocs
    .map((doc) => ({ doc, profile: serializePublicProfileDoc(doc, env, grantedVerifiedSet) }))
    .filter(
      ({ profile }) =>
        profile.userId &&
        profile.userId !== actor.uid &&
        profile.discoverable &&
        !profile.privateAccount &&
        !blockedByActor.has(profile.userId)
    );

  if (parseOwnerUidSet(env).size > 0 || grantedVerifiedSet.size > 0) {
    await Promise.all(
      visibleCandidates
        .filter(({ doc, profile }) => readBoolField(doc, "verifiedOwner", false) !== profile.verifiedOwner)
        .map(({ doc, profile }) =>
          syncOwnerVerifiedBadgeForProfile(
            projectId,
            databaseId,
            profile.userId,
            doc,
            env,
            accessToken,
            fetchImpl,
            grantedVerifiedSet
          )
        )
    );
  }

  const reverseBlockChecks = await Promise.all(
    visibleCandidates.map(async ({ profile }) => {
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

async function handleUsernameCheck(request, env, projectId, databaseId, fetchImpl, nowMs) {
  let rawUsername = "";
  if (request.method === "GET") {
    const url = new URL(request.url);
    rawUsername = url.searchParams.get("username") || "";
  } else if (request.method === "POST") {
    try {
      const body = await request.json();
      rawUsername = typeof body?.username === "string" ? body.username : "";
    } catch {
      return jsonResponse(400, { error: "Malformed JSON body" });
    }
  } else {
    return jsonResponse(405, { error: "Method not allowed" });
  }

  const cleanUsername = rawUsername.trim().replace(/^@+/, "").toLowerCase();
  if (!/^[a-z0-9_.]{3,30}$/.test(cleanUsername)) {
    return jsonResponse(400, {
      available: false,
      normalizedUsername: cleanUsername,
      error: "Username must be 3-30 lowercase letters, numbers, underscores, or dots",
    });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const existingDoc = await firestoreGetDoc(
    projectId,
    databaseId,
    `usernames/${cleanUsername}`,
    accessToken,
    fetchImpl
  );

  if (!existingDoc) {
    return jsonResponse(200, {
      available: true,
      normalizedUsername: cleanUsername,
      message: "Available",
    });
  }

  return jsonResponse(200, {
    available: false,
    normalizedUsername: cleanUsername,
    error: "This username is already taken.",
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

  const matchedDoc = docs.length > 0 ? docs[0] : null;
  const matchedUid = matchedDoc ? (readStringField(matchedDoc, "userId") || extractDocIdFromName(matchedDoc?.name)) : "";
  const isMatchedGranted =
    matchedUid && ID_REGEX.test(matchedUid)
      ? await isAccountGrantedVerified(projectId, databaseId, matchedUid, accessToken, fetchImpl)
      : false;
  const grantedSet = isMatchedGranted ? new Set([matchedUid]) : new Set();
  const match = matchedDoc ? serializePublicProfileDoc(matchedDoc, env, grantedSet) : null;
  if (!match || !match.userId || !match.discoverable || match.privateAccount) {
    return jsonResponse(200, { creator: null });
  }
  if (
    (parseOwnerUidSet(env).size > 0 || isMatchedGranted) &&
    readBoolField(matchedDoc, "verifiedOwner", false) !== match.verifiedOwner
  ) {
    await syncOwnerVerifiedBadgeForProfile(
      projectId,
      databaseId,
      match.userId,
      matchedDoc,
      env,
      accessToken,
      fetchImpl,
      grantedSet
    );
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

  const { cloudName, apiKey, apiSecret, configured: cloudinaryConfigured } = resolveCloudinaryConfig(env);
  if (!cloudinaryConfigured) {
    return jsonResponse(200, {
      ok: true,
      deleted: false,
      reason: "cloudinary_credentials_not_configured",
    });
  }

  const timestamp = String(Math.floor(nowMs / 1000));
  const signParams = {
    public_id: publicId,
    timestamp,
  };
  if (deliveryType === "authenticated") {
    signParams.type = "authenticated";
  }
  const signature = await buildCloudinaryUploadSignature(signParams, apiSecret);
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

function isVerifiedOwnerUid(uid, env) {
  if (!uid || typeof uid !== "string") return false;
  const owners = parseOwnerUidSet(env);
  if (owners.size === 0) return false;
  return owners.has(uid);
}

function isLibraryOwnerActor(actor, env) {
  return isVerifiedOwnerUid(actor?.uid, env);
}

async function loadGrantedVerifiedAccountsMap(projectId, databaseId, accessToken, fetchImpl) {
  const map = new Map();
  try {
    const docs = await firestoreListDocs(
      projectId,
      databaseId,
      VERIFIED_ACCOUNTS_COLLECTION,
      accessToken,
      fetchImpl
    );
    for (const doc of docs) {
      const uid = readStringField(doc, "userId") || extractDocIdFromName(doc?.name);
      if (!uid || !ID_REGEX.test(uid)) continue;
      if (readBoolField(doc, "verified", false)) {
        map.set(uid, doc);
      }
    }
  } catch {
    return map;
  }
  return map;
}

async function isAccountGrantedVerified(projectId, databaseId, uid, accessToken, fetchImpl) {
  if (!projectId || !databaseId || !uid || !ID_REGEX.test(uid)) return false;
  try {
    const doc = await firestoreGetDoc(
      projectId,
      databaseId,
      `${VERIFIED_ACCOUNTS_COLLECTION}/${uid}`,
      accessToken,
      fetchImpl
    );
    return Boolean(doc && readBoolField(doc, "verified", false));
  } catch {
    return false;
  }
}

async function isAccountEffectivelyVerified(projectId, databaseId, uid, env, accessToken, fetchImpl) {
  if (isVerifiedOwnerUid(uid, env)) return true;
  return isAccountGrantedVerified(projectId, databaseId, uid, accessToken, fetchImpl);
}

async function syncOwnerVerifiedBadgeForProfile(
  projectId,
  databaseId,
  uid,
  existingDoc,
  env,
  accessToken,
  fetchImpl,
  grantedVerifiedSet = null
) {
  try {
    if (!projectId || !databaseId || !uid || !ID_REGEX.test(uid)) return false;
    const owners = parseOwnerUidSet(env);
    const isGranted =
      grantedVerifiedSet instanceof Set
        ? grantedVerifiedSet.has(uid)
        : await isAccountGrantedVerified(projectId, databaseId, uid, accessToken, fetchImpl);
    if (owners.size === 0 && !isGranted) return false;
    const expected = owners.has(uid) || isGranted;
    const doc = existingDoc || (await firestoreGetDoc(projectId, databaseId, `users_public/${uid}`, accessToken, fetchImpl));
    if (!doc) return false;
    const current = readBoolField(doc, "verifiedOwner", false);
    if (current === expected) return false;
    await firestorePatchDoc(
      projectId,
      databaseId,
      `users_public/${uid}`,
      { verifiedOwner: { booleanValue: expected } },
      ["verifiedOwner"],
      accessToken,
      fetchImpl
    );
    return true;
  } catch {
    return false;
  }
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
  if (ctx.errorResponse) {
    let errCode = "session_verification_failed";
    try {
      const cloned = await ctx.errorResponse.clone().json();
      if (typeof cloned?.code === "string" && cloned.code) {
        errCode = cloned.code;
      }
    } catch {
      // Ignore parse failures
    }
    logWorkerDiagnostic("/music/admin/status", "session_verification", errCode, ctx.errorResponse.status);
    return ctx.errorResponse;
  }

  if (ctx.ownerConfigured) {
    await syncOwnerVerifiedBadgeForProfile(projectId, databaseId, actor.uid, null, env, ctx.accessToken, fetchImpl);
  }

  const { cloudName, configured: cloudinaryConfigured } = resolveCloudinaryConfig(env);
  logWorkerDiagnostic("/music/admin/status", "owner_check", "ok", 200, {
    isOwner: ctx.isOwner,
    ownerConfigured: ctx.ownerConfigured,
    cloudinaryConfigured,
  });
  return jsonResponse(200, {
    ok: true,
    isOwner: ctx.isOwner,
    uid: actor.uid,
    ownerConfigured: ctx.ownerConfigured,
    cloudinaryConfigured,
    cloudName,
  });
}

async function sha256Hex(input) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(String(input ?? "")));
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

async function timingSafeEqualStrings(left, right) {
  if (typeof left !== "string" || typeof right !== "string") return false;
  const enc = new TextEncoder();
  const [leftDigest, rightDigest] = await Promise.all([
    crypto.subtle.digest("SHA-256", enc.encode(left)),
    crypto.subtle.digest("SHA-256", enc.encode(right)),
  ]);
  const a = new Uint8Array(leftDigest);
  const b = new Uint8Array(rightDigest);
  let diff = a.length ^ b.length;
  for (let i = 0; i < a.length; i += 1) {
    diff |= a[i] ^ b[i];
  }
  return diff === 0;
}

function getConfiguredSetupPassword(env) {
  if (typeof env?.ADMIN_SETUP_PASSWORD !== "string") return "";
  return env.ADMIN_SETUP_PASSWORD;
}

function getPrimaryOwnerUid(env) {
  const owners = parseOwnerUidSet(env);
  if (owners.size === 0) return null;
  return Array.from(owners)[0];
}

function getAdminSetupCacheKey(projectId, databaseId) {
  return `${projectId}/${databaseId}`;
}

async function isAdminSetupCompletedInFirestore(env, projectId, databaseId, accessToken, fetchImpl) {
  const cacheKey = getAdminSetupCacheKey(projectId, databaseId);
  if (cachedAdminSetupCompleted.get(cacheKey) === true) {
    return true;
  }
  const setupDoc = await firestoreGetDoc(
    projectId,
    databaseId,
    ADMIN_SETUP_CONFIG_DOC_PATH,
    accessToken,
    fetchImpl
  );
  const completed =
    Boolean(setupDoc) &&
    (readBoolField(setupDoc, "completed", false) || readBoolField(setupDoc, "setupDisabled", false));
  if (completed) {
    cachedAdminSetupCompleted.set(cacheKey, true);
  }
  return completed;
}

async function deriveAdminSetupHmacKey(env, projectId, primaryOwnerUid, usage) {
  const setupSecret = getConfiguredSetupPassword(env);
  const keySeed = [
    "vynoza_admin_setup_hmac_v1",
    projectId,
    primaryOwnerUid,
    setupSecret,
    typeof env?.FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY === "string"
      ? env.FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY.trim()
      : "",
  ].join("|");
  const rawKeyBytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(keySeed));
  return crypto.subtle.importKey(
    "raw",
    rawKeyBytes,
    { name: "HMAC", hash: "SHA-256" },
    false,
    [usage]
  );
}

async function createAdminSetupToken(env, projectId, primaryOwnerUid, nowMs) {
  const nowSec = Math.floor(nowMs / 1000);
  const [ownerUidHash, hmacKey] = await Promise.all([
    sha256Hex(primaryOwnerUid),
    deriveAdminSetupHmacKey(env, projectId, primaryOwnerUid, "sign"),
  ]);
  const jti =
    typeof crypto.randomUUID === "function"
      ? crypto.randomUUID()
      : await sha256Hex(`${nowMs}:${Math.random()}`);
  const payloadB64 = encodeJsonBase64Url({
    typ: "vynoza_admin_setup",
    subHash: ownerUidHash,
    jti,
    iat: nowSec,
    exp: nowSec + ADMIN_SETUP_TOKEN_TTL_SEC,
  });
  const sigBuffer = await crypto.subtle.sign(
    "HMAC",
    hmacKey,
    new TextEncoder().encode(payloadB64)
  );
  return `${payloadB64}.${uint8ArrayToBase64Url(new Uint8Array(sigBuffer))}`;
}

async function verifyAdminSetupToken(token, env, projectId, primaryOwnerUid, nowMs) {
  if (typeof token !== "string" || !token.includes(".")) {
    return { valid: false, code: "invalid_setup_token" };
  }
  const parts = token.trim().split(".");
  if (parts.length !== 2) {
    return { valid: false, code: "invalid_setup_token" };
  }
  const [payloadB64, sigB64] = parts;
  let sigBytes;
  let payload;
  try {
    sigBytes = decodeBase64UrlToBytes(sigB64);
    payload = decodeJsonBase64Url(payloadB64);
  } catch {
    return { valid: false, code: "invalid_setup_token" };
  }
  const hmacKey = await deriveAdminSetupHmacKey(env, projectId, primaryOwnerUid, "verify");
  const sigValid = await crypto.subtle.verify(
    "HMAC",
    hmacKey,
    sigBytes,
    new TextEncoder().encode(payloadB64)
  );
  if (!sigValid) {
    return { valid: false, code: "invalid_setup_token" };
  }
  const expectedOwnerHash = await sha256Hex(primaryOwnerUid);
  const nowSec = Math.floor(nowMs / 1000);
  if (payload?.typ !== "vynoza_admin_setup" || payload?.subHash !== expectedOwnerHash) {
    return { valid: false, code: "invalid_setup_token" };
  }
  if (typeof payload?.exp !== "number" || payload.exp <= nowSec) {
    return { valid: false, code: "setup_token_expired" };
  }
  if (typeof payload?.iat !== "number" || payload.iat > nowSec + 60) {
    return { valid: false, code: "invalid_setup_token" };
  }
  return { valid: true, jti: typeof payload.jti === "string" ? payload.jti : "" };
}

function getSetupClientRateKey(request) {
  const rawIp =
    request.headers.get("cf-connecting-ip") ||
    request.headers.get("x-forwarded-for")?.split(",")[0] ||
    "unknown";
  return rawIp.trim() || "unknown";
}

function isSetupAttemptRateLimited(rateKey, nowMs) {
  const record = failedAdminSetupAttemptsByIp.get(rateKey);
  if (!record) return false;
  if (nowMs - record.windowStartMs > ADMIN_SETUP_RATE_LIMIT_WINDOW_MS) {
    failedAdminSetupAttemptsByIp.delete(rateKey);
    return false;
  }
  return record.count >= ADMIN_SETUP_MAX_FAILED_ATTEMPTS;
}

function recordFailedSetupAttempt(rateKey, nowMs) {
  const existing = failedAdminSetupAttemptsByIp.get(rateKey);
  if (!existing || nowMs - existing.windowStartMs > ADMIN_SETUP_RATE_LIMIT_WINDOW_MS) {
    failedAdminSetupAttemptsByIp.set(rateKey, { count: 1, windowStartMs: nowMs });
  } else {
    failedAdminSetupAttemptsByIp.set(rateKey, {
      count: existing.count + 1,
      windowStartMs: existing.windowStartMs,
    });
  }
}

async function linkPermanentOwnerFirebaseAccount({
  projectId,
  ownerUid,
  email,
  password,
  accessToken,
  fetchImpl,
}) {
  const lookupUrl = `https://identitytoolkit.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/accounts:lookup`;
  const lookupRes = await fetchImpl(lookupUrl, {
    method: "POST",
    headers: {
      authorization: `Bearer ${accessToken}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({ localId: [ownerUid] }),
  });

  if (!lookupRes.ok) {
    const errText = await lookupRes.text();
    logWorkerDiagnostic("/music/admin/setup/complete", "identity_toolkit_lookup", "identity_toolkit_error", 503, {
      upstreamStatus: lookupRes.status,
      reasonHint: extractIdentityToolkitErrorCode(errText),
    });
    return {
      errorResponse: jsonResponse(503, {
        error: "Unable to verify Firebase owner account status.",
        code: "identity_toolkit_error",
        stage: "admin_setup_account_lookup",
      }),
    };
  }

  const lookupJson = await lookupRes.json();
  const existingOwnerAccount = Array.isArray(lookupJson?.users)
    ? lookupJson.users.find((u) => u?.localId === ownerUid)
    : null;

  const targetEndpoint = existingOwnerAccount
    ? `https://identitytoolkit.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/accounts:update`
    : `https://identitytoolkit.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/accounts`;

  const mutateRes = await fetchImpl(targetEndpoint, {
    method: "POST",
    headers: {
      authorization: `Bearer ${accessToken}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({
      localId: ownerUid,
      email,
      password,
      emailVerified: true,
    }),
  });

  if (!mutateRes.ok) {
    const errText = await mutateRes.text();
    const idpCode = extractIdentityToolkitErrorCode(errText);
    if (idpCode === "EMAIL_EXISTS") {
      logWorkerDiagnostic("/music/admin/setup/complete", "identity_toolkit_mutate", "email_already_exists", 409);
      return {
        errorResponse: jsonResponse(409, {
          error: "That email address is already in use by another account. Choose a different Admin email.",
          code: "email_already_exists",
        }),
      };
    }
    if (idpCode === "INVALID_EMAIL") {
      return {
        errorResponse: jsonResponse(400, {
          error: "Enter a valid administrator email address.",
          code: "invalid_email",
        }),
      };
    }
    if (idpCode === "WEAK_PASSWORD" || idpCode.startsWith("WEAK_PASSWORD")) {
      return {
        errorResponse: jsonResponse(400, {
          error: "Password does not meet minimum security requirements.",
          code: "weak_password",
        }),
      };
    }
    logWorkerDiagnostic("/music/admin/setup/complete", "identity_toolkit_mutate", "identity_toolkit_error", 503, {
      upstreamStatus: mutateRes.status,
      reasonHint: idpCode,
    });
    return {
      errorResponse: jsonResponse(503, {
        error: "Unable to link permanent Firebase Admin account.",
        code: "identity_toolkit_error",
        stage: "admin_setup_account_link",
      }),
    };
  }

  const mutateJson = await mutateRes.json();
  if (mutateJson?.localId && mutateJson.localId !== ownerUid) {
    logWorkerDiagnostic("/music/admin/setup/complete", "identity_toolkit_mutate", "owner_uid_mismatch", 500);
    return {
      errorResponse: jsonResponse(500, {
        error: "Linked Firebase account UID did not match official VYNOZA owner UID.",
        code: "owner_uid_mismatch",
      }),
    };
  }

  return { ok: true, mode: existingOwnerAccount ? "updated" : "created" };
}

function extractIdentityToolkitErrorCode(rawText) {
  if (typeof rawText !== "string" || !rawText.trim()) return "unknown";
  try {
    const parsed = JSON.parse(rawText);
    const msg = parsed?.error?.message;
    if (typeof msg === "string" && msg.trim()) {
      const token = msg.trim().split(/[\s:]/)[0];
      if (/^[A-Z0-9_]{2,64}$/.test(token)) {
        return token;
      }
    }
  } catch {
    // Ignore non-JSON upstream payloads
  }
  return "unknown";
}

async function handleMusicAdminSetupStatus(env, projectId, databaseId, fetchImpl, nowMs) {
  const primaryOwnerUid = getPrimaryOwnerUid(env);
  const setupPassword = getConfiguredSetupPassword(env);
  const ownerConfigured = Boolean(primaryOwnerUid);
  const setupConfigured = setupPassword.trim().length > 0;

  if (!ownerConfigured || !setupConfigured) {
    return jsonResponse(200, {
      ok: true,
      setupAvailable: false,
      setupCompleted: false,
      ownerConfigured,
      setupConfigured,
    });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const setupCompleted = await isAdminSetupCompletedInFirestore(
    env,
    projectId,
    databaseId,
    accessToken,
    fetchImpl
  );
  return jsonResponse(200, {
    ok: true,
    setupAvailable: !setupCompleted,
    setupCompleted,
    ownerConfigured: true,
    setupConfigured: true,
  });
}

async function handleMusicAdminSetupLogin(request, env, projectId, databaseId, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "malformed_json" });
  }

  const username = typeof body?.username === "string" ? body.username.trim().toLowerCase() : "";
  const password = typeof body?.password === "string" ? body.password : "";
  if (!username || !password) {
    return jsonResponse(400, {
      error: "Username and setup password are required.",
      code: "missing_credentials",
    });
  }

  const primaryOwnerUid = getPrimaryOwnerUid(env);
  if (!primaryOwnerUid) {
    logWorkerDiagnostic("/music/admin/setup/login", "setup_config", "library_owner_not_configured", 503);
    return jsonResponse(503, {
      error: "LIBRARY_OWNER_UID secret is not configured on the Worker.",
      code: "library_owner_not_configured",
    });
  }

  const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
  const setupCompleted = await isAdminSetupCompletedInFirestore(
    env,
    projectId,
    databaseId,
    accessToken,
    fetchImpl
  );
  if (setupCompleted) {
    logWorkerDiagnostic("/music/admin/setup/login", "setup_lock", "admin_setup_completed", 403);
    return jsonResponse(403, {
      error: "Initial Admin setup has already been completed. Sign in with your permanent Admin email and password.",
      code: "admin_setup_completed",
    });
  }

  const configuredPassword = getConfiguredSetupPassword(env);
  if (!configuredPassword.trim()) {
    logWorkerDiagnostic("/music/admin/setup/login", "setup_config", "admin_setup_not_configured", 503);
    return jsonResponse(503, {
      error: "ADMIN_SETUP_PASSWORD secret is not configured on the Worker.",
      code: "admin_setup_not_configured",
    });
  }

  const rateKey = getSetupClientRateKey(request);
  if (isSetupAttemptRateLimited(rateKey, nowMs)) {
    logWorkerDiagnostic("/music/admin/setup/login", "setup_rate_limit", "setup_rate_limited", 429);
    return jsonResponse(429, {
      error: "Too many failed setup attempts. Please wait 15 minutes and try again.",
      code: "setup_rate_limited",
    });
  }

  const passwordMatched =
    username === "admin" && (await timingSafeEqualStrings(password, configuredPassword));
  if (!passwordMatched) {
    recordFailedSetupAttempt(rateKey, nowMs);
    logWorkerDiagnostic("/music/admin/setup/login", "setup_auth", "invalid_setup_credentials", 401);
    return jsonResponse(401, {
      error: "Invalid administrator setup username or password.",
      code: "invalid_setup_credentials",
    });
  }

  failedAdminSetupAttemptsByIp.delete(rateKey);
  const setupToken = await createAdminSetupToken(env, projectId, primaryOwnerUid, nowMs);
  logWorkerDiagnostic("/music/admin/setup/login", "setup_auth", "setup_login_ok", 200);
  return jsonResponse(200, {
    ok: true,
    requiresPermanentAccountSetup: true,
    setupToken,
    expiresInSec: ADMIN_SETUP_TOKEN_TTL_SEC,
  });
}

async function handleMusicAdminSetupComplete(request, env, projectId, databaseId, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "malformed_json" });
  }

  const setupToken = typeof body?.setupToken === "string" ? body.setupToken.trim() : "";
  const cleanEmail = typeof body?.email === "string" ? body.email.trim().toLowerCase() : "";
  const password = typeof body?.password === "string" ? body.password : "";
  const confirmPassword = typeof body?.confirmPassword === "string" ? body.confirmPassword : "";

  if (!setupToken) {
    return jsonResponse(401, {
      error: "Temporary Admin setup authorization is required.",
      code: "invalid_setup_token",
    });
  }
  if (cleanEmail.length < 5 || cleanEmail.length > 254 || !SETUP_EMAIL_REGEX.test(cleanEmail)) {
    return jsonResponse(400, {
      error: "Enter a valid administrator email address.",
      code: "invalid_email",
    });
  }
  if (password.length < 8 || password.length > 128) {
    return jsonResponse(400, {
      error: "Permanent password must be at least 8 characters long.",
      code: "weak_password",
    });
  }
  if (password !== confirmPassword) {
    return jsonResponse(400, {
      error: "Password and confirmation password must match.",
      code: "password_mismatch",
    });
  }

  const primaryOwnerUid = getPrimaryOwnerUid(env);
  if (!primaryOwnerUid) {
    logWorkerDiagnostic("/music/admin/setup/complete", "setup_config", "library_owner_not_configured", 503);
    return jsonResponse(503, {
      error: "LIBRARY_OWNER_UID secret is not configured on the Worker.",
      code: "library_owner_not_configured",
    });
  }

  const configuredPassword = getConfiguredSetupPassword(env);
  if (!configuredPassword.trim()) {
    logWorkerDiagnostic("/music/admin/setup/complete", "setup_config", "admin_setup_not_configured", 503);
    return jsonResponse(503, {
      error: "ADMIN_SETUP_PASSWORD secret is not configured on the Worker.",
      code: "admin_setup_not_configured",
    });
  }

  const adminAccessToken = await getGoogleAccessToken(env, fetchImpl, nowMs, {
    scopes: ADMIN_SETUP_GOOGLE_OAUTH_SCOPES,
    cacheKey: "google_oauth_admin_setup",
  });

  const setupCompleted = await isAdminSetupCompletedInFirestore(
    env,
    projectId,
    databaseId,
    adminAccessToken,
    fetchImpl
  );
  if (setupCompleted) {
    logWorkerDiagnostic("/music/admin/setup/complete", "setup_lock", "admin_setup_completed", 403);
    return jsonResponse(403, {
      error: "Initial Admin setup has already been completed. Temporary setup credentials are disabled.",
      code: "admin_setup_completed",
    });
  }

  const tokenCheck = await verifyAdminSetupToken(setupToken, env, projectId, primaryOwnerUid, nowMs);
  if (!tokenCheck.valid) {
    logWorkerDiagnostic("/music/admin/setup/complete", "setup_token", tokenCheck.code, 401);
    return jsonResponse(401, {
      error:
        tokenCheck.code === "setup_token_expired"
          ? "Setup session expired. Sign in again with the setup password."
          : "Invalid Admin setup authorization token.",
      code: tokenCheck.code,
    });
  }

  const linkResult = await linkPermanentOwnerFirebaseAccount({
    projectId,
    ownerUid: primaryOwnerUid,
    email: cleanEmail,
    password,
    accessToken: adminAccessToken,
    fetchImpl,
  });
  if (linkResult.errorResponse) {
    return linkResult.errorResponse;
  }

  const nowIso = new Date(nowMs).toISOString();
  const [ownerUidHash, emailHash] = await Promise.all([
    sha256Hex(primaryOwnerUid),
    sha256Hex(cleanEmail),
  ]);
  const lockWrite = await firestoreCreateDocIfNotExists(
    projectId,
    databaseId,
    ADMIN_SETUP_CONFIG_DOC_PATH,
    {
      completed: { booleanValue: true },
      setupDisabled: { booleanValue: true },
      completedAt: { timestampValue: nowIso },
      ownerUidHash: { stringValue: ownerUidHash },
      accountEmailHash: { stringValue: emailHash },
    },
    adminAccessToken,
    fetchImpl
  );

  cachedAdminSetupCompleted.set(getAdminSetupCacheKey(projectId, databaseId), true);
  if (!lockWrite.created) {
    logWorkerDiagnostic("/music/admin/setup/complete", "setup_lock", "admin_setup_completed", 403);
    return jsonResponse(403, {
      error: "Initial Admin setup has already been completed.",
      code: "admin_setup_completed",
    });
  }

  logWorkerDiagnostic("/music/admin/setup/complete", "setup_complete", "ok", 200, {
    linkMode: linkResult.mode,
  });
  return jsonResponse(200, {
    ok: true,
    setupCompleted: true,
    accountLinked: true,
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

  const { cloudName, apiKey, apiSecret, configured: cloudinaryConfigured } = resolveCloudinaryConfig(env);
  if (!cloudinaryConfigured) {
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
  // Cloudinary signs all upload parameters (excluding file, api_key, resource_type, signature) sorted alphabetically.
  const signature = await buildCloudinaryUploadSignature(
    {
      allowed_formats: allowedFormats,
      folder,
      overwrite,
      public_id: publicId,
      timestamp,
    },
    apiSecret
  );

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

  const { cloudName } = resolveCloudinaryConfig(env);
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
    const { cloudName, apiKey, apiSecret, configured: cloudinaryConfigured } = resolveCloudinaryConfig(env);
    if (!cloudinaryConfigured) {
      return jsonResponse(503, {
        error: "Cloudinary API credentials are not configured on the Worker.",
        code: "cloudinary_credentials_not_configured",
      });
    }
    const timestamp = String(Math.floor(nowMs / 1000));
    const signature = await buildCloudinaryUploadSignature(
      {
        public_id: effectivePublicId,
        timestamp,
      },
      apiSecret
    );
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

// ---------------------------------------------------------------------------
// Owner-Only Reusable Video Templates Manager Endpoints
// ---------------------------------------------------------------------------

const ALLOWED_TEMPLATE_CATEGORIES = new Set([
  "for_you",
  "trending",
  "photo_beat",
  "memories",
  "love",
  "travel",
  "birthday",
  "friends",
  "more",
]);
const ALLOWED_TEMPLATE_STATUSES = new Set(["draft", "published", "unpublished"]);
const ALLOWED_TEMPLATE_TRANSITIONS = new Set(["none", "cross_fade", "dip_to_black"]);
const TEMPLATE_VIDEO_FORMATS = "mp4,mov,webm";
const TEMPLATE_IMAGE_FORMATS = "jpg,jpeg,png,webp";

function readBooleanField(doc, fieldName) {
  return doc?.fields?.[fieldName]?.booleanValue === true;
}

function isValidCloudinaryTemplateUrl(urlString, cloudName, resourceType, expectedPublicId) {
  if (!urlString) return true;
  if (typeof urlString !== "string" || urlString.length > 600) return false;
  if (!cloudName || !expectedPublicId) return false;
  const escapedCloud = cloudName.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const escapedId = expectedPublicId.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const pattern = new RegExp(
    `^https://res\\.cloudinary\\.com/${escapedCloud}/${resourceType}/upload/(.*/)?${escapedId}(\\.[a-z0-9]+)?$`,
    "i"
  );
  return pattern.test(urlString);
}

const ALLOWED_TEMPLATE_ASPECT_RATIOS = new Set(["9:16", "4:5", "1:1", "16:9"]);
const ALLOWED_TEMPLATE_SLOT_TYPES = new Set(["photo", "video", "any"]);
const ALLOWED_TEMPLATE_FIT_MODES = new Set(["crop_fill", "fit_center"]);
const ALLOWED_TEMPLATE_ANIMATIONS = new Set([
  "none",
  "ken_burns_in",
  "ken_burns_out",
  "pan_left",
  "pan_right",
  "zoom_punch",
  "float_up",
]);
const ALLOWED_TEMPLATE_RECIPE_TRANSITIONS = new Set([
  "none",
  "cross_fade",
  "dip_to_black",
  "slide_left",
  "zoom_in",
  "flash_white",
]);
const ALLOWED_TEMPLATE_TEXT_ANIMATIONS = new Set([
  "none",
  "fade_in_out",
  "slide_up",
  "pop_in",
  "typewriter",
]);
const ALLOWED_TEMPLATE_TEXT_FONTS = new Set([
  "sans_bold",
  "sans_clean",
  "serif_editorial",
  "mono_type",
]);
const ALLOWED_TEMPLATE_TEXT_ALIGNS = new Set(["left", "center", "right"]);
const MAX_TEMPLATE_RECIPE_CHARS = 60000;
const MAX_TEMPLATE_SLOTS = 40;
const MAX_TEMPLATE_TEXT_OVERLAYS = 16;

function validateTemplateRecipeJson(rawJson) {
  if (!rawJson) return null;
  if (typeof rawJson !== "string") return "recipeJson must be a string";
  if (rawJson.length > MAX_TEMPLATE_RECIPE_CHARS) {
    return `recipeJson exceeds ${MAX_TEMPLATE_RECIPE_CHARS} characters`;
  }
  let parsed;
  try {
    parsed = JSON.parse(rawJson);
  } catch {
    return "recipeJson must be valid JSON";
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return "recipeJson must be a JSON object";
  }
  if (parsed.aspectRatio && !ALLOWED_TEMPLATE_ASPECT_RATIOS.has(String(parsed.aspectRatio))) {
    return "Invalid recipe aspectRatio";
  }
  if (parsed.fps !== undefined && ![24, 30, 60].includes(Number(parsed.fps))) {
    return "Recipe fps must be 24, 30, or 60";
  }
  if (!Array.isArray(parsed.slots) || parsed.slots.length === 0 || parsed.slots.length > MAX_TEMPLATE_SLOTS) {
    return `Recipe slots must contain 1 to ${MAX_TEMPLATE_SLOTS} items`;
  }
  for (const slot of parsed.slots) {
    if (!slot || typeof slot !== "object") return "Each recipe slot must be an object";
    if (slot.mediaType && !ALLOWED_TEMPLATE_SLOT_TYPES.has(String(slot.mediaType))) {
      return "Invalid recipe slot mediaType";
    }
    const dur = Number(slot.durationMs ?? 0);
    if (!Number.isFinite(dur) || dur < 500 || dur > 60000) {
      return "Each recipe slot durationMs must be between 500 and 60000";
    }
    if (slot.fitMode && !ALLOWED_TEMPLATE_FIT_MODES.has(String(slot.fitMode))) {
      return "Invalid recipe slot fitMode";
    }
    if (slot.animation && !ALLOWED_TEMPLATE_ANIMATIONS.has(String(slot.animation))) {
      return "Invalid recipe slot animation";
    }
    if (slot.transitionOut && !ALLOWED_TEMPLATE_RECIPE_TRANSITIONS.has(String(slot.transitionOut))) {
      return "Invalid recipe slot transitionOut";
    }
  }
  if (parsed.textOverlays !== undefined) {
    if (!Array.isArray(parsed.textOverlays) || parsed.textOverlays.length > MAX_TEMPLATE_TEXT_OVERLAYS) {
      return `Recipe textOverlays must contain 0 to ${MAX_TEMPLATE_TEXT_OVERLAYS} items`;
    }
    for (const ov of parsed.textOverlays) {
      if (!ov || typeof ov !== "object") return "Each text overlay must be an object";
      if (ov.fontFamily && !ALLOWED_TEMPLATE_TEXT_FONTS.has(String(ov.fontFamily))) {
        return "Invalid text overlay fontFamily";
      }
      if (ov.alignment && !ALLOWED_TEMPLATE_TEXT_ALIGNS.has(String(ov.alignment))) {
        return "Invalid text overlay alignment";
      }
      if (ov.animation && !ALLOWED_TEMPLATE_TEXT_ANIMATIONS.has(String(ov.animation))) {
        return "Invalid text overlay animation";
      }
    }
  }
  if (parsed.music && typeof parsed.music === "object") {
    const streamUrl = typeof parsed.music.streamUrl === "string" ? parsed.music.streamUrl.trim() : "";
    if (streamUrl && !streamUrl.startsWith("https://")) {
      return "Recipe music streamUrl must use HTTPS";
    }
  }
  return null;
}

function serializeTemplateDoc(doc) {
  const docId = doc?.name ? doc.name.split("/").pop() : "";
  const createdMs = Date.parse(doc?.fields?.createdAt?.timestampValue || "") || 0;
  const updatedMs = Date.parse(doc?.fields?.updatedAt?.timestampValue || "") || 0;
  const schemaVersion = readIntegerField(doc, "schemaVersion") || 1;
  return {
    templateId: readStringField(doc, "templateId") || docId,
    name: readStringField(doc, "name") || "",
    description: readStringField(doc, "description") || "",
    category: readStringField(doc, "category") || "for_you",
    status: readStringField(doc, "status") || "draft",
    featured: readBooleanField(doc, "featured"),
    previewVideoUrl: readStringField(doc, "previewVideoUrl") || "",
    previewVideoPublicId: readStringField(doc, "previewVideoPublicId") || "",
    coverImageUrl: readStringField(doc, "coverImageUrl") || "",
    coverImagePublicId: readStringField(doc, "coverImagePublicId") || "",
    durationMs: readIntegerField(doc, "durationMs") || 5000,
    requiredPhotoCount: readIntegerField(doc, "requiredPhotoCount") || 0,
    requiredVideoCount: readIntegerField(doc, "requiredVideoCount") || 0,
    slotsJson: readStringField(doc, "slotsJson") || "[]",
    effectPresetId: readStringField(doc, "effectPresetId") || "none",
    transitionStyle: readStringField(doc, "transitionStyle") || "none",
    textPlaceholder: readStringField(doc, "textPlaceholder") || "",
    musicTrackId: readStringField(doc, "musicTrackId") || "",
    musicTitle: readStringField(doc, "musicTitle") || "",
    musicStreamUrl: readStringField(doc, "musicStreamUrl") || "",
    schemaVersion,
    recipeJson: readStringField(doc, "recipeJson") || "",
    uploadedByUid: readStringField(doc, "uploadedByUid") || "",
    createdAtMs: createdMs,
    updatedAtMs: updatedMs,
  };
}

async function handleTemplateAdminStatus(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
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
  const { cloudName, configured: cloudinaryConfigured } = resolveCloudinaryConfig(env);
  return jsonResponse(200, {
    ok: true,
    authorized: true,
    cloudName,
    cloudinaryConfigured,
  });
}

async function handleTemplateAdminUploadSignature(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const templateId = typeof body?.templateId === "string" ? body.templateId.trim() : "";
  const assetKind = typeof body?.assetKind === "string" ? body.assetKind.trim().toLowerCase() : "";
  if (!ID_REGEX.test(templateId)) {
    return jsonResponse(400, { error: "Invalid templateId" });
  }
  if (assetKind !== "preview" && assetKind !== "cover") {
    return jsonResponse(400, { error: "assetKind must be 'preview' or 'cover'" });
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

  const { cloudName, apiKey, apiSecret, configured: cloudinaryConfigured } = resolveCloudinaryConfig(env);
  if (!cloudinaryConfigured) {
    return jsonResponse(503, {
      error: "Cloudinary API credentials are not configured on the Worker.",
      code: "cloudinary_credentials_not_configured",
    });
  }

  const isVideo = assetKind === "preview";
  const folder = "vynoza/templates";
  const publicId = `${templateId}_${assetKind}`;
  const overwrite = "true";
  const resourceType = isVideo ? "video" : "image";
  const allowedFormats = isVideo ? TEMPLATE_VIDEO_FORMATS : TEMPLATE_IMAGE_FORMATS;
  const timestamp = String(Math.floor(nowMs / 1000));
  const signature = await buildCloudinaryUploadSignature(
    {
      allowed_formats: allowedFormats,
      folder,
      overwrite,
      public_id: publicId,
      timestamp,
    },
    apiSecret
  );

  return jsonResponse(200, {
    signed: true,
    cloudName,
    apiKey,
    timestamp,
    signature,
    folder,
    publicId,
    fullPublicId: `${folder}/${publicId}`,
    overwrite,
    allowedFormats,
    resourceType,
    uploadEndpoint: `https://api.cloudinary.com/v1_1/${encodeURIComponent(cloudName)}/${resourceType}/upload`,
  });
}

async function handleTemplateAdminList(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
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
    "video_templates",
    ctx.accessToken,
    fetchImpl
  );
  const templates = docs
    .map(serializeTemplateDoc)
    .sort((a, b) => (b.updatedAtMs - a.updatedAtMs) || a.name.localeCompare(b.name));
  return jsonResponse(200, { ok: true, templates });
}

async function handleTemplateAdminSave(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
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

  const { cloudName } = resolveCloudinaryConfig(env);
  const templateId = typeof body?.templateId === "string" ? body.templateId.trim() : "";
  const name = typeof body?.name === "string" ? body.name.trim() : "";
  const description = typeof body?.description === "string" ? body.description.trim().slice(0, 400) : "";
  const category = typeof body?.category === "string" ? body.category.trim().toLowerCase() : "for_you";
  const status = typeof body?.status === "string" ? body.status.trim().toLowerCase() : "draft";
  const featured = body?.featured === true;
  const previewVideoUrl = typeof body?.previewVideoUrl === "string" ? body.previewVideoUrl.trim() : "";
  const previewVideoPublicId = typeof body?.previewVideoPublicId === "string" ? body.previewVideoPublicId.trim() : "";
  const coverImageUrl = typeof body?.coverImageUrl === "string" ? body.coverImageUrl.trim() : "";
  const coverImagePublicId = typeof body?.coverImagePublicId === "string" ? body.coverImagePublicId.trim() : "";
  const durationMs = Number(body?.durationMs ?? 5000);
  const requiredPhotoCount = Number(body?.requiredPhotoCount ?? 0);
  const requiredVideoCount = Number(body?.requiredVideoCount ?? 0);
  const slotsJson = typeof body?.slotsJson === "string" ? body.slotsJson.trim() : "[]";
  const effectPresetId = typeof body?.effectPresetId === "string" ? body.effectPresetId.trim().slice(0, 50) : "none";
  const transitionStyle = typeof body?.transitionStyle === "string" ? body.transitionStyle.trim().toLowerCase() : "none";
  const textPlaceholder = typeof body?.textPlaceholder === "string" ? body.textPlaceholder.trim().slice(0, 120) : "";
  const musicTrackId = typeof body?.musicTrackId === "string" ? body.musicTrackId.trim().slice(0, 120) : "";
  const musicTitle = typeof body?.musicTitle === "string" ? body.musicTitle.trim().slice(0, 120) : "";
  const musicStreamUrl = typeof body?.musicStreamUrl === "string" ? body.musicStreamUrl.trim().slice(0, 600) : "";
  const schemaVersion = body?.schemaVersion !== undefined ? Number(body.schemaVersion) : 1;
  const recipeJson = typeof body?.recipeJson === "string" ? body.recipeJson.trim() : "";

  if (!ID_REGEX.test(templateId)) return jsonResponse(400, { error: "Invalid templateId" });
  if (name.length < 1 || name.length > 80) return jsonResponse(400, { error: "Template name must be 1 to 80 characters" });
  if (!ALLOWED_TEMPLATE_CATEGORIES.has(category)) return jsonResponse(400, { error: "Invalid template category" });
  if (!ALLOWED_TEMPLATE_STATUSES.has(status)) return jsonResponse(400, { error: "Invalid template status" });
  if (!ALLOWED_TEMPLATE_TRANSITIONS.has(transitionStyle)) return jsonResponse(400, { error: "Invalid transition style" });
  if (!Number.isInteger(schemaVersion) || schemaVersion < 1 || schemaVersion > 2) {
    return jsonResponse(400, { error: "schemaVersion must be 1 or 2" });
  }
  if (!Number.isInteger(durationMs) || durationMs < 1000 || durationMs > 120000) {
    return jsonResponse(400, { error: "Duration must be between 1000 and 120000 ms" });
  }
  if (!Number.isInteger(requiredPhotoCount) || requiredPhotoCount < 0 || requiredPhotoCount > MAX_TEMPLATE_SLOTS) {
    return jsonResponse(400, { error: `requiredPhotoCount must be between 0 and ${MAX_TEMPLATE_SLOTS}` });
  }
  if (!Number.isInteger(requiredVideoCount) || requiredVideoCount < 0 || requiredVideoCount > MAX_TEMPLATE_SLOTS) {
    return jsonResponse(400, { error: `requiredVideoCount must be between 0 and ${MAX_TEMPLATE_SLOTS}` });
  }
  if (slotsJson.length > 8000) {
    return jsonResponse(400, { error: "slotsJson exceeds 8000 characters" });
  }
  try {
    const parsedSlots = JSON.parse(slotsJson);
    if (!Array.isArray(parsedSlots)) return jsonResponse(400, { error: "slotsJson must be a JSON array" });
  } catch {
    return jsonResponse(400, { error: "slotsJson must be valid JSON" });
  }
  if (recipeJson) {
    const recipeError = validateTemplateRecipeJson(recipeJson);
    if (recipeError) return jsonResponse(400, { error: recipeError });
  }

  const expectedPreviewId = `vynoza/templates/${templateId}_preview`;
  const expectedCoverId = `vynoza/templates/${templateId}_cover`;
  if (previewVideoPublicId && previewVideoPublicId !== expectedPreviewId) {
    return jsonResponse(400, { error: "Invalid previewVideoPublicId" });
  }
  if (coverImagePublicId && coverImagePublicId !== expectedCoverId) {
    return jsonResponse(400, { error: "Invalid coverImagePublicId" });
  }
  if (!isValidCloudinaryTemplateUrl(previewVideoUrl, cloudName, "video", expectedPreviewId)) {
    return jsonResponse(400, { error: "Invalid Cloudinary preview video URL" });
  }
  if (!isValidCloudinaryTemplateUrl(coverImageUrl, cloudName, "image", expectedCoverId)) {
    return jsonResponse(400, { error: "Invalid Cloudinary cover image URL" });
  }
  if (status === "published" && !previewVideoUrl) {
    return jsonResponse(400, { error: "A real preview MP4 video URL is required to publish a template" });
  }
  if (musicStreamUrl && !musicStreamUrl.startsWith("https://")) {
    return jsonResponse(400, { error: "Music stream URL must use HTTPS" });
  }

  const docPath = `video_templates/${templateId}`;
  const existingDoc = await firestoreGetDoc(projectId, databaseId, docPath, ctx.accessToken, fetchImpl);
  if (existingDoc) {
    const existingOwner = readStringField(existingDoc, "uploadedByUid");
    if (existingOwner && existingOwner !== actor.uid) {
      return jsonResponse(403, { error: "You do not have permission to edit another owner's template." });
    }
  }

  const nowIso = new Date(nowMs).toISOString();
  const createdAtIso = existingDoc?.fields?.createdAt?.timestampValue || nowIso;
  const fields = {
    templateId: { stringValue: templateId },
    name: { stringValue: name },
    description: { stringValue: description },
    category: { stringValue: category },
    status: { stringValue: status },
    featured: { booleanValue: featured },
    previewVideoUrl: { stringValue: previewVideoUrl },
    previewVideoPublicId: { stringValue: previewVideoUrl ? expectedPreviewId : "" },
    coverImageUrl: { stringValue: coverImageUrl },
    coverImagePublicId: { stringValue: coverImageUrl ? expectedCoverId : "" },
    durationMs: { integerValue: String(durationMs) },
    requiredPhotoCount: { integerValue: String(requiredPhotoCount) },
    requiredVideoCount: { integerValue: String(requiredVideoCount) },
    slotsJson: { stringValue: slotsJson },
    effectPresetId: { stringValue: effectPresetId || "none" },
    transitionStyle: { stringValue: transitionStyle },
    textPlaceholder: { stringValue: textPlaceholder },
    musicTrackId: { stringValue: musicTrackId },
    musicTitle: { stringValue: musicTitle },
    musicStreamUrl: { stringValue: musicStreamUrl },
    schemaVersion: { integerValue: String(recipeJson ? 2 : schemaVersion) },
    recipeJson: { stringValue: recipeJson },
    uploadedByUid: { stringValue: actor.uid },
    createdAt: { timestampValue: createdAtIso },
    updatedAt: { timestampValue: nowIso },
  };
  const savedDoc = await firestorePatchDoc(
    projectId,
    databaseId,
    docPath,
    fields,
    Object.keys(fields),
    ctx.accessToken,
    fetchImpl
  );
  return jsonResponse(200, { ok: true, template: serializeTemplateDoc(savedDoc) });
}

async function handleTemplateAdminDelete(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body" });
  }
  const templateId = typeof body?.templateId === "string" ? body.templateId.trim() : "";
  if (!ID_REGEX.test(templateId)) return jsonResponse(400, { error: "Invalid templateId" });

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

  const docPath = `video_templates/${templateId}`;
  const existingDoc = await firestoreGetDoc(projectId, databaseId, docPath, ctx.accessToken, fetchImpl);
  if (!existingDoc) {
    return jsonResponse(404, { error: "Template not found" });
  }
  const existingOwner = readStringField(existingDoc, "uploadedByUid");
  if (existingOwner && existingOwner !== actor.uid) {
    return jsonResponse(403, { error: "You do not have permission to delete another owner's template." });
  }

  const { cloudName, apiKey, apiSecret, configured: cloudinaryConfigured } = resolveCloudinaryConfig(env);
  const assetsToDestroy = [
    { publicId: readStringField(existingDoc, "previewVideoPublicId"), resourceType: "video" },
    { publicId: readStringField(existingDoc, "coverImagePublicId"), resourceType: "image" },
  ].filter((a) => a.publicId && a.publicId.startsWith("vynoza/templates/"));

  if (assetsToDestroy.length > 0 && cloudinaryConfigured) {
    for (const asset of assetsToDestroy) {
      const timestamp = String(Math.floor(nowMs / 1000));
      const signature = await buildCloudinaryUploadSignature(
        { public_id: asset.publicId, timestamp },
        apiSecret
      );
      const form = new URLSearchParams({
        public_id: asset.publicId,
        timestamp,
        api_key: apiKey,
        signature,
      });
      await fetchImpl(
        `https://api.cloudinary.com/v1_1/${encodeURIComponent(cloudName)}/${asset.resourceType}/destroy`,
        {
          method: "POST",
          headers: { "content-type": "application/x-www-form-urlencoded" },
          body: form.toString(),
        }
      );
    }
  }

  await firestoreDeleteDoc(projectId, databaseId, docPath, ctx.accessToken, fetchImpl);
  return jsonResponse(200, { ok: true, deleted: true, templateId });
}

export async function handleRequest(request, env, dependencies = {}) {
  const route = new URL(request.url).pathname;
  try {
    return await dispatchRequest(request, env, dependencies);
  } catch (err) {
    if (err instanceof ServiceAccountConfigError) {
      logWorkerDiagnostic(route, err.stage, err.code, 503, err.meta);
      return jsonResponse(503, { error: err.message, code: err.code, stage: err.stage });
    }
    logWorkerDiagnostic(route, "dispatch", "internal_error", 500, {
      errorName: err?.name || "Error",
    });
    return jsonResponse(500, {
      error: "Internal Worker error",
      code: "internal_error",
      stage: "dispatch",
    });
  }
}

const ADMIN_USERS_MAX_REASON_LENGTH = 240;
const ADMIN_USERS_MAX_QUERY_LENGTH = 80;
const ADMIN_USERS_DEFAULT_LIMIT = 25;
const ADMIN_USERS_MAX_LIMIT = 50;
const ADMIN_USER_STATUS_COLLECTION = "admin_user_status";
const USER_REPORTS_COLLECTION = "user_reports";
const ADMIN_AUDIT_LOGS_COLLECTION = "admin_audit_logs";
const VERIFIED_ACCOUNTS_COLLECTION = "verified_accounts";
const VERIFIED_BADGE_AUDIT_ACTIONS = new Set([
  "verified_badge_granted",
  "verified_badge_revoked",
]);
const ADMIN_VERIFIED_DEFAULT_LIMIT = 50;
const ADMIN_VERIFIED_MAX_LIMIT = 100;
const ADMIN_VERIFIED_MAX_NOTE_LENGTH = 200;
const REPORT_MAX_DETAILS_LENGTH = 500;
const REPORT_RATE_LIMIT_MAX_PER_HOUR = 10;
const REPORT_RATE_LIMIT_WINDOW_MS = 60 * 60 * 1000;
const REPORT_REASONS = new Set([
  "Spam",
  "Harassment or bullying",
  "Hate or abusive content",
  "Sexual or inappropriate content",
  "Violence",
  "Impersonation",
  "Other",
]);
const MODERATION_STATUSES = new Set(["new", "open", "reviewed", "dismissed", "actioned"]);
const MODERATION_ACTIONS = new Set([
  "mark_reviewed",
  "dismiss",
  "mark_actioned",
  "hide_video",
  "restore_video",
  "restrict_user",
  "restore_user",
]);

function escapeHtml(raw) {
  return String(raw ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function buildShareLandingHtml({ title, titleSuffix = "", handle = "", subtitle, deepLinkUrl, intentUrl, badgeText = "VYNOZA", verifiedOwner = false }) {
  const safeTitle = escapeHtml(title);
  const safeTitleSuffix = titleSuffix ? `<span class="title-suffix">${escapeHtml(titleSuffix)}</span>` : "";
  const safeHandle = handle ? escapeHtml(handle) : "";
  const safeSubtitle = escapeHtml(subtitle);
  const safeDeepLink = escapeHtml(deepLinkUrl);
  const safeIntentUrl = escapeHtml(intentUrl);
  const safeBadge = escapeHtml(badgeText);
  const verifiedBadgeMarkup = verifiedOwner
    ? `<span class="verified-badge" role="img" aria-label="Verified VYNOZA owner" title="Official VYNOZA Owner"><svg viewBox="0 0 24 24" width="18" height="18" fill="none" aria-hidden="true"><circle cx="12" cy="12" r="10" fill="#1D9BF0"/><path d="M8.5 12.4L10.8 14.7L15.8 9.7" stroke="#FFFFFF" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg></span>`
    : "";
  const titleMarkup = safeHandle
    ? `<h1><span>${safeTitle}</span></h1><div class="handle"><span>${safeHandle}</span>${verifiedBadgeMarkup}</div>`
    : `<h1><span>${safeTitle}</span>${verifiedBadgeMarkup}${safeTitleSuffix}</h1>`;
  return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>${safeTitle}${titleSuffix ? " " + escapeHtml(titleSuffix.trim()) : ""}</title>
  <style>
    :root { color-scheme: dark; }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      min-height: 100vh;
      display: flex;
      align-items: center;
      justify-content: center;
      padding: 24px;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background: radial-gradient(circle at top, #2a144d 0%, #0d0718 65%);
      color: #f5f2ff;
    }
    .card {
      width: 100%;
      max-width: 420px;
      background: rgba(26, 15, 46, 0.92);
      border: 1px solid rgba(168, 85, 247, 0.35);
      border-radius: 24px;
      padding: 28px 24px;
      text-align: center;
      box-shadow: 0 20px 60px rgba(0, 0, 0, 0.45);
    }
    .badge {
      display: inline-block;
      padding: 6px 14px;
      border-radius: 999px;
      font-size: 12px;
      font-weight: 700;
      letter-spacing: 0.12em;
      color: #e9d5ff;
      background: rgba(147, 51, 234, 0.25);
      border: 1px solid rgba(192, 132, 252, 0.4);
      margin-bottom: 18px;
    }
    h1 {
      margin: 0 0 10px;
      font-size: 22px;
      line-height: 1.3;
      color: #ffffff;
      word-break: break-word;
      display: flex;
      align-items: center;
      justify-content: center;
      gap: 6px;
      flex-wrap: wrap;
    }
    .handle {
      margin: -4px 0 12px;
      font-size: 14px;
      font-weight: 600;
      color: #e9d5ff;
      display: flex;
      align-items: center;
      justify-content: center;
      gap: 5px;
      word-break: break-word;
    }
    .verified-badge {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      vertical-align: middle;
      flex-shrink: 0;
    }
    .title-suffix {
      font-weight: 600;
      color: #e9d5ff;
    }
    p {
      margin: 0 0 24px;
      font-size: 14px;
      line-height: 1.5;
      color: #cfc4ea;
      word-break: break-word;
    }
    .btn {
      display: block;
      width: 100%;
      padding: 14px 18px;
      border-radius: 14px;
      text-decoration: none;
      font-size: 15px;
      font-weight: 700;
      margin-bottom: 12px;
    }
    .btn-primary {
      background: linear-gradient(135deg, #9333ea, #6d28d9);
      color: #ffffff;
    }
    .btn-secondary {
      background: rgba(255, 255, 255, 0.08);
      color: #e9d5ff;
      border: 1px solid rgba(255, 255, 255, 0.14);
    }
    .hint {
      margin: 12px 0 0;
      font-size: 12px;
      color: #9e90bf;
    }
  </style>
</head>
<body>
  <main class="card">
    <div class="badge">${safeBadge}</div>
    ${titleMarkup}
    <p>${safeSubtitle}</p>
    <a class="btn btn-primary" href="${safeIntentUrl}">Open in VYNOZA</a>
    <a class="btn btn-secondary" href="${safeDeepLink}">Launch App Link</a>
    <p class="hint">If the app does not open automatically, make sure VYNOZA is installed on your Android device.</p>
  </main>
</body>
</html>`;
}

function htmlResponse(status, html) {
  return new Response(html, {
    status,
    headers: {
      "content-type": "text/html; charset=utf-8",
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
      "referrer-policy": "no-referrer",
      "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'",
    },
  });
}

async function handleShareLandingPage(url, env, fetchImpl, nowMs) {
  const path = url.pathname;
  const videoMatch = /^\/(?:v|video)\/([^/]+)$/.exec(path);
  const userMatch = /^\/(?:u|user)\/([^/]+)$/.exec(path);
  const isVideo = Boolean(videoMatch);
  const rawId = videoMatch ? videoMatch[1] : (userMatch ? userMatch[1] : "");
  let targetId = rawId;
  try {
    targetId = decodeURIComponent(rawId);
  } catch {
    return htmlResponse(400, buildShareLandingHtml({
      title: "Invalid VYNOZA link",
      subtitle: "This share link could not be read.",
      deepLinkUrl: "vynoza://home",
      intentUrl: "intent://home#Intent;scheme=vynoza;package=com.vynoza.app;end",
    }));
  }
  if (!ID_REGEX.test(targetId)) {
    return htmlResponse(400, buildShareLandingHtml({
      title: "Invalid VYNOZA link",
      subtitle: "The link identifier is not valid.",
      deepLinkUrl: "vynoza://home",
      intentUrl: "intent://home#Intent;scheme=vynoza;package=com.vynoza.app;end",
    }));
  }

  const deepLinkUrl = isVideo ? `vynoza://video/${encodeURIComponent(targetId)}` : `vynoza://user/${encodeURIComponent(targetId)}`;
  const intentUrl = isVideo
    ? `intent://video/${encodeURIComponent(targetId)}#Intent;scheme=vynoza;package=com.vynoza.app;end`
    : `intent://user/${encodeURIComponent(targetId)}#Intent;scheme=vynoza;package=com.vynoza.app;end`;

  const projectId = env.FIREBASE_PROJECT_ID;
  const databaseId = env.FIRESTORE_DATABASE_ID;
  if (!projectId || !databaseId) {
    return htmlResponse(200, buildShareLandingHtml({
      title: isVideo ? "Watch on VYNOZA" : "View profile on VYNOZA",
      subtitle: isVideo ? "Tap below to open this video in the VYNOZA app." : "Tap below to view this creator profile in the VYNOZA app.",
      deepLinkUrl,
      intentUrl,
    }));
  }

  try {
    const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
    if (isVideo) {
      const videoDoc = await firestoreGetDoc(projectId, databaseId, `videos/${targetId}`, accessToken, fetchImpl);
      if (!videoDoc) {
        return htmlResponse(404, buildShareLandingHtml({
          title: "Video not found",
          subtitle: "This video may have been removed or is no longer available.",
          deepLinkUrl: "vynoza://home",
          intentUrl: "intent://home#Intent;scheme=vynoza;package=com.vynoza.app;end",
        }));
      }
      const visibility = readStringField(videoDoc, "visibility") || "public";
      const moderationHidden = readBoolField(videoDoc, "moderationHidden", false);
      if (visibility !== "public" || moderationHidden) {
        // Never leak caption, author, or playback details for non-public or hidden videos.
        return htmlResponse(200, buildShareLandingHtml({
          title: "Private or unavailable video",
          subtitle: "Open VYNOZA and sign in if you have permission to view this video.",
          deepLinkUrl,
          intentUrl,
        }));
      }
      const authorId = readStringField(videoDoc, "authorId") || "";
      const authorDoc = authorId && ID_REGEX.test(authorId)
        ? await firestoreGetDoc(projectId, databaseId, `users_public/${authorId}`, accessToken, fetchImpl).catch(() => null)
        : null;
      if (readBoolField(authorDoc, "privateAccount", false)) {
        return htmlResponse(200, buildShareLandingHtml({
          title: "Private creator video",
          subtitle: "Open VYNOZA and sign in to view content from this private creator account.",
          deepLinkUrl,
          intentUrl,
        }));
      }
      const authorUsername = readStringField(videoDoc, "authorUsername") || "creator";
      const caption = (readStringField(videoDoc, "caption") || "").trim().slice(0, 140);
      const authorVerified = authorId && ID_REGEX.test(authorId)
        ? await isAccountEffectivelyVerified(projectId, databaseId, authorId, env, accessToken, fetchImpl)
        : false;
      return htmlResponse(200, buildShareLandingHtml({
        badgeText: "VYNOZA VIDEO",
        title: `@${authorUsername}`,
        titleSuffix: "on VYNOZA",
        subtitle: caption || "Tap below to watch this video in the VYNOZA app.",
        deepLinkUrl,
        intentUrl,
        verifiedOwner: authorVerified,
      }));
    }

    const publicDoc = await firestoreGetDoc(projectId, databaseId, `users_public/${targetId}`, accessToken, fetchImpl);
    if (!publicDoc) {
      return htmlResponse(404, buildShareLandingHtml({
        title: "Profile not found",
        subtitle: "This VYNOZA profile could not be found.",
        deepLinkUrl: "vynoza://home",
        intentUrl: "intent://home#Intent;scheme=vynoza;package=com.vynoza.app;end",
      }));
    }
    const isPrivate = readBoolField(publicDoc, "privateAccount", false);
    const username = readStringField(publicDoc, "username") || "creator";
    const displayName = isPrivate ? `@${username}` : (readStringField(publicDoc, "displayName") || `@${username}`);
    const bio = isPrivate ? "This account is private. Open VYNOZA to request to follow." : ((readStringField(publicDoc, "bio") || "").trim().slice(0, 160) || "Tap below to view this creator profile in VYNOZA.");
    const targetVerified = await isAccountEffectivelyVerified(
      projectId,
      databaseId,
      targetId,
      env,
      accessToken,
      fetchImpl
    );
    return htmlResponse(200, buildShareLandingHtml({
      badgeText: "VYNOZA PROFILE",
      title: displayName,
      handle: !isPrivate && displayName !== `@${username}` ? `@${username}` : "",
      subtitle: bio,
      deepLinkUrl,
      intentUrl,
      verifiedOwner: targetVerified,
    }));
  } catch {
    return htmlResponse(200, buildShareLandingHtml({
      title: isVideo ? "Watch on VYNOZA" : "View profile on VYNOZA",
      subtitle: "Tap below to open this link directly in the VYNOZA app.",
      deepLinkUrl,
      intentUrl,
    }));
  }
}

function normalizeAdminUserSearchQuery(raw) {
  if (typeof raw !== "string") return "";
  return raw.trim().toLowerCase().slice(0, ADMIN_USERS_MAX_QUERY_LENGTH);
}

function normalizeAdminUserFilter(raw) {
  if (typeof raw !== "string") return "all";
  const lower = raw.trim().toLowerCase();
  if (lower === "active" || lower === "restricted" || lower === "reported") return lower;
  return "all";
}

function normalizeRestrictionReason(raw) {
  if (typeof raw !== "string") return "";
  return raw.replace(/[\r\n\t]+/g, " ").trim().slice(0, ADMIN_USERS_MAX_REASON_LENGTH);
}

function extractDocIdFromName(name) {
  if (typeof name !== "string" || !name) return "";
  const parts = name.split("/");
  return parts[parts.length - 1] || "";
}

async function getAdminUsersAccessToken(env, fetchImpl, nowMs) {
  try {
    const token = await getGoogleAccessToken(env, fetchImpl, nowMs, {
      scopes: ADMIN_SETUP_GOOGLE_OAUTH_SCOPES,
      cacheKey: "google_oauth_admin_users",
    });
    return { accessToken: token, hasIdentityScope: true };
  } catch (err) {
    // Fallback strictly for read-only Firestore listing when IAM token lacks identitytoolkit scope.
    // Mutations (restrict/restore) explicitly require hasIdentityScope === true.
    const accessToken = await getGoogleAccessToken(env, fetchImpl, nowMs);
    return { accessToken, hasIdentityScope: false, fallbackError: err?.message || "identity_scope_unavailable" };
  }
}

async function lookupFirebaseAuthUsersBatch(projectId, uids, accessToken, fetchImpl) {
  const byUid = new Map();
  if (!Array.isArray(uids) || uids.length === 0) {
    return { byUid, available: true };
  }
  const uniqueUids = Array.from(new Set(uids.filter((id) => ID_REGEX.test(id))));
  let available = true;
  for (let i = 0; i < uniqueUids.length; i += 100) {
    const chunk = uniqueUids.slice(i, i + 100);
    try {
      const lookupUrl = `https://identitytoolkit.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/accounts:lookup`;
      const res = await fetchImpl(lookupUrl, {
        method: "POST",
        headers: {
          authorization: `Bearer ${accessToken}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({ localId: chunk }),
      });
      if (!res.ok) {
        available = false;
        break;
      }
      const json = await res.json();
      const users = Array.isArray(json?.users) ? json.users : [];
      for (const user of users) {
        if (typeof user?.localId === "string" && ID_REGEX.test(user.localId)) {
          const createdMs = Number(user.createdAt);
          const lastLoginMs = Number(user.lastLoginAt);
          byUid.set(user.localId, {
            email: typeof user.email === "string" ? user.email : null,
            emailVerified: Boolean(user.emailVerified),
            disabled: Boolean(user.disabled),
            createdAtMs: Number.isFinite(createdMs) && createdMs > 0 ? createdMs : null,
            lastLoginAtMs: Number.isFinite(lastLoginMs) && lastLoginMs > 0 ? lastLoginMs : null,
          });
        }
      }
    } catch {
      available = false;
      break;
    }
  }
  return { byUid, available };
}

function buildAdminUserRecord(uid, publicDoc, privateDoc, statusDoc, authInfo, reportsForUser) {
  const username = readStringField(publicDoc, "username") || "";
  const displayName = readStringField(publicDoc, "displayName") || username || "VYNOZA User";
  const bio = readStringField(publicDoc, "bio") || "";
  const avatarUrl = readStringField(publicDoc, "avatarUrl");
  const discoverable = readBoolField(publicDoc, "discoverable", true);
  const privateAccount = readBoolField(publicDoc, "privateAccount", false);
  const followersCount = Math.max(0, readIntegerField(publicDoc, "followersCount") ?? 0);
  const followingCount = Math.max(0, readIntegerField(publicDoc, "followingCount") ?? 0);
  const videosCount = Math.max(0, readIntegerField(publicDoc, "videosCount") ?? 0);

  // Strict PII minimization: never return password hashes, tokens, DOB, or phoneNumber.
  const email = authInfo?.email || readStringField(privateDoc, "email") || null;
  const createdAtMs =
    authInfo?.createdAtMs ??
    readTimestampMs(publicDoc, "createdAt") ??
    readTimestampMs(privateDoc, "createdAt") ??
    0;
  const updatedAtMs =
    readTimestampMs(publicDoc, "updatedAt") ??
    readTimestampMs(privateDoc, "updatedAt") ??
    createdAtMs;

  const statusFlag = readStringField(statusDoc, "status");
  const firestoreRestricted = readBoolField(statusDoc, "restricted", false) || statusFlag === "restricted";
  const authDisabled = Boolean(authInfo?.disabled);
  const isRestricted = firestoreRestricted || authDisabled;

  const restrictedReason = isRestricted
    ? readStringField(statusDoc, "reason") || (authDisabled ? "Disabled in Firebase Authentication" : "")
    : "";
  const restrictedAtMs = isRestricted ? readTimestampMs(statusDoc, "restrictedAt") : null;
  const restrictedByUid = isRestricted ? readStringField(statusDoc, "restrictedByUid") : null;
  const reportsList = Array.isArray(reportsForUser) ? reportsForUser : [];

  return {
    uid,
    username,
    displayName,
    bio,
    avatarUrl,
    email,
    discoverable,
    privateAccount,
    followersCount,
    followingCount,
    videosCount,
    createdAtMs,
    updatedAtMs,
    lastLoginAtMs: authInfo?.lastLoginAtMs ?? null,
    accountStatus: isRestricted ? "restricted" : "active",
    authDisabled,
    restrictedReason,
    restrictedAtMs,
    restrictedByUid,
    reportsCount: reportsList.length,
    accountTier: readStringField(privateDoc, "accountTier") || "standard",
  };
}

function normalizeReportStatus(raw) {
  const lower = String(raw || "new").trim().toLowerCase();
  if (lower === "open" || lower === "new") return "new";
  if (lower === "reviewed") return "reviewed";
  if (lower === "dismissed") return "dismissed";
  if (lower === "actioned") return "actioned";
  return "new";
}

function serializeReportDoc(doc) {
  const reportId = extractDocIdFromName(doc?.name);
  const rawStatus = readStringField(doc, "status") || "new";
  const targetVideoId = readStringField(doc, "targetVideoId") || "";
  const targetTypeRaw = readStringField(doc, "targetType") || "";
  const targetType = targetTypeRaw === "video" || targetVideoId ? "video" : "user";
  return {
    reportId,
    targetType,
    targetUserId: readStringField(doc, "targetUserId") || readStringField(doc, "reportedUserId") || "",
    targetVideoId: targetVideoId || null,
    reporterUserId: readStringField(doc, "reporterUserId") || readStringField(doc, "reporterId") || "",
    reason: readStringField(doc, "reason") || "Other",
    details: readStringField(doc, "details") || "",
    status: normalizeReportStatus(rawStatus),
    rawStatus,
    moderatorNote: readStringField(doc, "moderatorNote") || "",
    reviewedByUid: readStringField(doc, "reviewedByUid") || null,
    reviewedAtMs: readTimestampMs(doc, "reviewedAt"),
    lastAction: readStringField(doc, "lastAction") || null,
    createdAtMs: readTimestampMs(doc, "createdAt") ?? 0,
    updatedAtMs: readTimestampMs(doc, "updatedAt") ?? readTimestampMs(doc, "createdAt") ?? 0,
  };
}

function serializeAdminPublicPostDoc(doc) {
  const videoId = extractDocIdFromName(doc?.name);
  return {
    videoId,
    caption: readStringField(doc, "caption") || "",
    visibility: readStringField(doc, "visibility") || "public",
    status: readStringField(doc, "status") || "ready",
    moderationHidden: readBoolField(doc, "moderationHidden", false),
    likesCount: Math.max(0, readIntegerField(doc, "likesCount") ?? 0),
    commentsCount: Math.max(0, readIntegerField(doc, "commentsCount") ?? 0),
    sharesCount: Math.max(0, readIntegerField(doc, "sharesCount") ?? 0),
    playbackUrl: readStringField(doc, "playbackUrl"),
    createdAtMs: readTimestampMs(doc, "createdAt") ?? 0,
  };
}

function generateServerReportId(nowMs) {
  const randomBytes = new Uint8Array(6);
  crypto.getRandomValues(randomBytes);
  const hex = Array.from(randomBytes).map((b) => b.toString(16).padStart(2, "0")).join("");
  return `rep_${nowMs}_${hex}`;
}

function generateServerAuditLogId(nowMs) {
  const randomBytes = new Uint8Array(6);
  crypto.getRandomValues(randomBytes);
  const hex = Array.from(randomBytes).map((b) => b.toString(16).padStart(2, "0")).join("");
  return `audit_${nowMs}_${hex}`;
}

async function writeAdminAuditLog({
  projectId,
  databaseId,
  accessToken,
  fetchImpl,
  nowMs,
  actorUid,
  action,
  reportId = null,
  targetUserId = null,
  targetVideoId = null,
  note = "",
}) {
  const auditId = generateServerAuditLogId(nowMs);
  const nowIso = new Date(nowMs).toISOString();
  const fields = {
    auditId: { stringValue: auditId },
    actorUid: { stringValue: actorUid },
    action: { stringValue: action },
    note: { stringValue: String(note || "").slice(0, 300) },
    createdAt: { timestampValue: nowIso },
  };
  if (reportId) fields.reportId = { stringValue: reportId };
  if (targetUserId) fields.targetUserId = { stringValue: targetUserId };
  if (targetVideoId) fields.targetVideoId = { stringValue: targetVideoId };

  await firestorePatchDoc(
    projectId,
    databaseId,
    `${ADMIN_AUDIT_LOGS_COLLECTION}/${auditId}`,
    fields,
    Object.keys(fields),
    accessToken,
    fetchImpl
  ).catch(() => null);
}

function buildAdminVerifiedAccountRecord(uid, publicDoc, verifiedDoc, ownerSet) {
  const isOwnerProtected = ownerSet.has(uid);
  const isGranted = Boolean(verifiedDoc && readBoolField(verifiedDoc, "verified", false));
  const isVerified = isOwnerProtected || isGranted;
  const username = publicDoc ? (readStringField(publicDoc, "username") || "") : "";
  const displayName = publicDoc
    ? (readStringField(publicDoc, "displayName") || (username ? `@${username}` : "VYNOZA User"))
    : (isOwnerProtected ? "VYNOZA Owner" : "VYNOZA User");
  const avatarUrl = publicDoc ? readStringField(publicDoc, "avatarUrl") : null;
  const verifiedSource = isOwnerProtected ? "owner" : (isGranted ? "admin_grant" : "none");
  const verifiedByUid = isGranted ? (readStringField(verifiedDoc, "verifiedByUid") || null) : null;
  const verifiedAtMs = isGranted ? (readTimestampMs(verifiedDoc, "verifiedAt") ?? null) : null;
  return {
    uid,
    username,
    displayName,
    avatarUrl: avatarUrl || null,
    isVerified,
    isOwnerProtected,
    verifiedSource,
    verifiedByUid,
    verifiedAtMs,
  };
}

function normalizeAdminVerifiedNote(raw) {
  if (typeof raw !== "string") return "";
  return raw.replace(/[\r\n\t]+/g, " ").trim().slice(0, ADMIN_VERIFIED_MAX_NOTE_LENGTH);
}

async function handleAdminVerifiedList(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body = {};
  try {
    const text = await request.text();
    if (text.trim()) body = JSON.parse(text);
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

  const rawQuery = typeof body?.query === "string" ? body.query.trim().replace(/^@+/, "").toLowerCase() : "";
  const query = rawQuery.slice(0, ADMIN_USERS_MAX_QUERY_LENGTH);
  const rawLimit = Number(body?.limit);
  const limit = Number.isFinite(rawLimit)
    ? Math.max(1, Math.min(ADMIN_VERIFIED_MAX_LIMIT, Math.trunc(rawLimit)))
    : ADMIN_VERIFIED_DEFAULT_LIMIT;

  const ownerSet = parseOwnerUidSet(env);
  const [publicDocs, verifiedDocs, auditDocs] = await Promise.all([
    firestoreListDocs(projectId, databaseId, "users_public", ctx.accessToken, fetchImpl),
    firestoreListDocs(projectId, databaseId, VERIFIED_ACCOUNTS_COLLECTION, ctx.accessToken, fetchImpl).catch(() => []),
    firestoreListDocs(projectId, databaseId, ADMIN_AUDIT_LOGS_COLLECTION, ctx.accessToken, fetchImpl).catch(() => []),
  ]);

  const publicByUid = new Map();
  for (const doc of publicDocs) {
    const uid = readStringField(doc, "userId") || extractDocIdFromName(doc?.name);
    if (uid && ID_REGEX.test(uid)) publicByUid.set(uid, doc);
  }

  const verifiedByUid = new Map();
  for (const doc of verifiedDocs) {
    const uid = readStringField(doc, "userId") || extractDocIdFromName(doc?.name);
    if (uid && ID_REGEX.test(uid)) verifiedByUid.set(uid, doc);
  }

  const verifiedUidSet = new Set(ownerSet);
  for (const [uid, doc] of verifiedByUid.entries()) {
    if (readBoolField(doc, "verified", false)) {
      verifiedUidSet.add(uid);
    }
  }

  const verifiedAccounts = Array.from(verifiedUidSet)
    .map((uid) => buildAdminVerifiedAccountRecord(uid, publicByUid.get(uid) || null, verifiedByUid.get(uid) || null, ownerSet))
    .sort((a, b) => {
      if (a.isOwnerProtected !== b.isOwnerProtected) return a.isOwnerProtected ? -1 : 1;
      const aTime = a.verifiedAtMs ?? 0;
      const bTime = b.verifiedAtMs ?? 0;
      if (bTime !== aTime) return bTime - aTime;
      return (a.username || a.uid).localeCompare(b.username || b.uid);
    });

  let searchResults = [];
  if (query.length > 0) {
    const candidateUids = Array.from(new Set([...publicByUid.keys(), ...ownerSet, ...verifiedUidSet]));
    searchResults = candidateUids
      .map((uid) => buildAdminVerifiedAccountRecord(uid, publicByUid.get(uid) || null, verifiedByUid.get(uid) || null, ownerSet))
      .filter((item) => {
        const u = item.username.toLowerCase();
        const d = item.displayName.toLowerCase();
        const id = item.uid.toLowerCase();
        return u.includes(query) || d.includes(query) || id.includes(query);
      })
      .sort((a, b) => {
        if (a.uid.toLowerCase() === query) return -1;
        if (b.uid.toLowerCase() === query) return 1;
        if (a.username.toLowerCase() === query) return -1;
        if (b.username.toLowerCase() === query) return 1;
        if (a.isOwnerProtected !== b.isOwnerProtected) return a.isOwnerProtected ? -1 : 1;
        if (a.isVerified !== b.isVerified) return a.isVerified ? -1 : 1;
        return (a.username || a.uid).localeCompare(b.username || b.uid);
      })
      .slice(0, limit);
  }

  const auditLogs = auditDocs
    .map((doc) => {
      const action = readStringField(doc, "action") || "";
      if (!VERIFIED_BADGE_AUDIT_ACTIONS.has(action)) return null;
      const auditId = readStringField(doc, "auditId") || extractDocIdFromName(doc?.name);
      const actorUid = readStringField(doc, "actorUid") || "";
      const targetUserId = readStringField(doc, "targetUserId") || "";
      const actorPublic = actorUid ? publicByUid.get(actorUid) : null;
      const targetPublic = targetUserId ? publicByUid.get(targetUserId) : null;
      return {
        auditId,
        actorUid,
        actorUsername: actorPublic ? (readStringField(actorPublic, "username") || null) : null,
        targetUserId,
        targetUsername: targetPublic ? (readStringField(targetPublic, "username") || null) : null,
        action,
        note: readStringField(doc, "note") || "",
        createdAtMs: readTimestampMs(doc, "createdAt") ?? 0,
      };
    })
    .filter(Boolean)
    .sort((a, b) => b.createdAtMs - a.createdAtMs)
    .slice(0, 50);

  return jsonResponse(200, {
    totalVerified: verifiedAccounts.length,
    verifiedAccounts,
    searchResults,
    auditLogs,
  });
}

async function handleAdminVerifiedGrant(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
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

  const userId = typeof body?.userId === "string" ? body.userId.trim() : "";
  if (!ID_REGEX.test(userId)) {
    return jsonResponse(400, { error: "Invalid userId", code: "invalid_user_id" });
  }
  const note = normalizeAdminVerifiedNote(body?.note);
  const ownerSet = parseOwnerUidSet(env);
  const isOwnerProtected = ownerSet.has(userId);

  const [publicDoc, existingVerifiedDoc] = await Promise.all([
    firestoreGetDoc(projectId, databaseId, `users_public/${userId}`, ctx.accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `${VERIFIED_ACCOUNTS_COLLECTION}/${userId}`, ctx.accessToken, fetchImpl).catch(() => null),
  ]);

  if (!publicDoc && !isOwnerProtected) {
    return jsonResponse(404, { error: "Account not found", code: "user_not_found" });
  }

  const wasAlreadyVerified = isOwnerProtected || Boolean(existingVerifiedDoc && readBoolField(existingVerifiedDoc, "verified", false));
  const nowIso = new Date(nowMs).toISOString();

  if (publicDoc) {
    await firestorePatchDoc(
      projectId,
      databaseId,
      `users_public/${userId}`,
      { verifiedOwner: { booleanValue: true } },
      ["verifiedOwner"],
      ctx.accessToken,
      fetchImpl
    );
  }

  if (isOwnerProtected) {
    return jsonResponse(200, {
      ok: true,
      userId,
      isVerified: true,
      isOwnerProtected: true,
      verifiedSource: "owner",
      verifiedByUid: actor.uid,
      verifiedAtMs: nowMs,
      alreadyVerified: true,
    });
  }

  if (!wasAlreadyVerified) {
    const verifiedFields = {
      userId: { stringValue: userId },
      verified: { booleanValue: true },
      verifiedByUid: { stringValue: actor.uid },
      verifiedAt: { timestampValue: nowIso },
      updatedAt: { timestampValue: nowIso },
      note: { stringValue: note },
    };
    await firestorePatchDoc(
      projectId,
      databaseId,
      `${VERIFIED_ACCOUNTS_COLLECTION}/${userId}`,
      verifiedFields,
      Object.keys(verifiedFields),
      ctx.accessToken,
      fetchImpl
    );
    const targetUsername = publicDoc ? (readStringField(publicDoc, "username") || "") : "";
    const auditNote = note || (targetUsername ? `Granted verified badge to @${targetUsername}` : "Granted verified badge");
    await writeAdminAuditLog({
      projectId,
      databaseId,
      accessToken: ctx.accessToken,
      fetchImpl,
      nowMs,
      actorUid: actor.uid,
      action: "verified_badge_granted",
      targetUserId: userId,
      note: auditNote,
    });
  }

  return jsonResponse(200, {
    ok: true,
    userId,
    isVerified: true,
    isOwnerProtected: false,
    verifiedSource: "admin_grant",
    verifiedByUid: wasAlreadyVerified
      ? (readStringField(existingVerifiedDoc, "verifiedByUid") || actor.uid)
      : actor.uid,
    verifiedAtMs: wasAlreadyVerified
      ? (readTimestampMs(existingVerifiedDoc, "verifiedAt") ?? nowMs)
      : nowMs,
    alreadyVerified: wasAlreadyVerified,
  });
}

async function handleAdminVerifiedRevoke(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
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

  const userId = typeof body?.userId === "string" ? body.userId.trim() : "";
  if (!ID_REGEX.test(userId)) {
    return jsonResponse(400, { error: "Invalid userId", code: "invalid_user_id" });
  }
  const ownerSet = parseOwnerUidSet(env);
  if (ownerSet.has(userId)) {
    return jsonResponse(403, {
      error: "The VYNOZA owner account is permanently verified and cannot be revoked.",
      code: "owner_protected",
    });
  }

  const note = normalizeAdminVerifiedNote(body?.note);
  const [publicDoc, existingVerifiedDoc] = await Promise.all([
    firestoreGetDoc(projectId, databaseId, `users_public/${userId}`, ctx.accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `${VERIFIED_ACCOUNTS_COLLECTION}/${userId}`, ctx.accessToken, fetchImpl).catch(() => null),
  ]);

  if (!publicDoc && !existingVerifiedDoc) {
    return jsonResponse(404, { error: "Account not found", code: "user_not_found" });
  }

  const wasGranted = Boolean(existingVerifiedDoc && readBoolField(existingVerifiedDoc, "verified", false));
  const nowIso = new Date(nowMs).toISOString();

  if (existingVerifiedDoc) {
    const revokeFields = {
      userId: { stringValue: userId },
      verified: { booleanValue: false },
      revokedByUid: { stringValue: actor.uid },
      revokedAt: { timestampValue: nowIso },
      updatedAt: { timestampValue: nowIso },
      note: { stringValue: note },
    };
    await firestorePatchDoc(
      projectId,
      databaseId,
      `${VERIFIED_ACCOUNTS_COLLECTION}/${userId}`,
      revokeFields,
      Object.keys(revokeFields),
      ctx.accessToken,
      fetchImpl
    );
  }

  if (publicDoc) {
    await firestorePatchDoc(
      projectId,
      databaseId,
      `users_public/${userId}`,
      { verifiedOwner: { booleanValue: false } },
      ["verifiedOwner"],
      ctx.accessToken,
      fetchImpl
    );
  }

  if (wasGranted) {
    const targetUsername = publicDoc ? (readStringField(publicDoc, "username") || "") : "";
    const auditNote = note || (targetUsername ? `Removed verified badge from @${targetUsername}` : "Removed verified badge");
    await writeAdminAuditLog({
      projectId,
      databaseId,
      accessToken: ctx.accessToken,
      fetchImpl,
      nowMs,
      actorUid: actor.uid,
      action: "verified_badge_revoked",
      targetUserId: userId,
      note: auditNote,
    });
  }

  return jsonResponse(200, {
    ok: true,
    userId,
    isVerified: false,
    isOwnerProtected: false,
    revokedByUid: actor.uid,
    updatedAtMs: nowMs,
  });
}

async function handleAdminUsersList(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body = {};
  try {
    const text = await request.text();
    if (text.trim()) body = JSON.parse(text);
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

  const query = normalizeAdminUserSearchQuery(body?.query);
  const filter = normalizeAdminUserFilter(body?.filter);
  const rawLimit = Number(body?.limit);
  const limit = Number.isFinite(rawLimit)
    ? Math.max(1, Math.min(ADMIN_USERS_MAX_LIMIT, Math.trunc(rawLimit)))
    : ADMIN_USERS_DEFAULT_LIMIT;
  const rawOffset = Number(body?.offset);
  const offset = Number.isFinite(rawOffset) && rawOffset > 0 ? Math.trunc(rawOffset) : 0;

  const [publicDocs, privateDocs, statusDocs, reportDocs] = await Promise.all([
    firestoreListDocs(projectId, databaseId, "users_public", ctx.accessToken, fetchImpl),
    firestoreListDocs(projectId, databaseId, "users", ctx.accessToken, fetchImpl).catch(() => []),
    firestoreListDocs(projectId, databaseId, ADMIN_USER_STATUS_COLLECTION, ctx.accessToken, fetchImpl).catch(() => []),
    firestoreListDocs(projectId, databaseId, USER_REPORTS_COLLECTION, ctx.accessToken, fetchImpl).catch(() => []),
  ]);

  const publicByUid = new Map();
  for (const doc of publicDocs) {
    const uid = readStringField(doc, "userId") || extractDocIdFromName(doc?.name);
    if (uid && ID_REGEX.test(uid)) publicByUid.set(uid, doc);
  }
  const privateByUid = new Map();
  for (const doc of privateDocs) {
    const uid = readStringField(doc, "userId") || extractDocIdFromName(doc?.name);
    if (uid && ID_REGEX.test(uid)) privateByUid.set(uid, doc);
  }
  const statusByUid = new Map();
  for (const doc of statusDocs) {
    const uid = readStringField(doc, "userId") || extractDocIdFromName(doc?.name);
    if (uid && ID_REGEX.test(uid)) statusByUid.set(uid, doc);
  }
  const reportsByUid = new Map();
  for (const doc of reportDocs) {
    const rep = serializeReportDoc(doc);
    if (!rep.targetUserId) continue;
    const list = reportsByUid.get(rep.targetUserId) || [];
    list.push(rep);
    reportsByUid.set(rep.targetUserId, list);
  }

  const allUids = Array.from(new Set([
    ...publicByUid.keys(),
    ...privateByUid.keys(),
    ...statusByUid.keys(),
  ]));

  const adminTokenInfo = await getAdminUsersAccessToken(env, fetchImpl, nowMs);
  const authLookup = adminTokenInfo.hasIdentityScope
    ? await lookupFirebaseAuthUsersBatch(projectId, allUids, adminTokenInfo.accessToken, fetchImpl)
    : { byUid: new Map(), available: false };

  const allUsers = allUids
    .map((uid) =>
      buildAdminUserRecord(
        uid,
        publicByUid.get(uid) || null,
        privateByUid.get(uid) || null,
        statusByUid.get(uid) || null,
        authLookup.byUid.get(uid) || null,
        reportsByUid.get(uid) || []
      )
    )
    .sort((a, b) => (b.createdAtMs - a.createdAtMs) || a.username.localeCompare(b.username));

  const totalUsers = allUsers.length;
  const restrictedUsers = allUsers.filter((u) => u.accountStatus === "restricted").length;
  const activeUsers = totalUsers - restrictedUsers;
  const reportedUsers = allUsers.filter((u) => u.reportsCount > 0).length;

  const filteredUsers = allUsers.filter((user) => {
    if (filter === "active" && user.accountStatus !== "active") return false;
    if (filter === "restricted" && user.accountStatus !== "restricted") return false;
    if (filter === "reported" && user.reportsCount <= 0) return false;
    if (!query) return true;
    const emailMatch = user.email ? user.email.toLowerCase().includes(query) : false;
    return (
      user.username.toLowerCase().includes(query) ||
      user.displayName.toLowerCase().includes(query) ||
      user.uid.toLowerCase().includes(query) ||
      emailMatch
    );
  });

  const pagedUsers = filteredUsers.slice(offset, offset + limit);
  const nextOffset = offset + pagedUsers.length < filteredUsers.length ? offset + pagedUsers.length : null;

  return jsonResponse(200, {
    ok: true,
    totalUsers,
    activeUsers,
    restrictedUsers,
    reportedUsers,
    filteredTotal: filteredUsers.length,
    hasReportsData: reportDocs.length > 0,
    authLookupAvailable: authLookup.available,
    users: pagedUsers,
    nextOffset,
  });
}

async function handleAdminUserDetail(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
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

  const targetUid = typeof body?.userId === "string" ? body.userId.trim() : "";
  if (!ID_REGEX.test(targetUid)) {
    return jsonResponse(400, { error: "Invalid userId", code: "invalid_user_id" });
  }

  const [publicDoc, privateDoc, statusDoc, postDocs, reportDocs] = await Promise.all([
    firestoreGetDoc(projectId, databaseId, `users_public/${targetUid}`, ctx.accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users/${targetUid}`, ctx.accessToken, fetchImpl).catch(() => null),
    firestoreGetDoc(projectId, databaseId, `${ADMIN_USER_STATUS_COLLECTION}/${targetUid}`, ctx.accessToken, fetchImpl).catch(() => null),
    firestoreRunQuery(
      projectId,
      databaseId,
      {
        from: [{ collectionId: "videos" }],
        where: {
          compositeFilter: {
            op: "AND",
            filters: [
              {
                fieldFilter: {
                  field: { fieldPath: "authorId" },
                  op: "EQUAL",
                  value: { stringValue: targetUid },
                },
              },
              {
                fieldFilter: {
                  field: { fieldPath: "visibility" },
                  op: "EQUAL",
                  value: { stringValue: "public" },
                },
              },
            ],
          },
        },
        limit: 30,
      },
      ctx.accessToken,
      fetchImpl
    ).catch(() => []),
    firestoreRunQuery(
      projectId,
      databaseId,
      {
        from: [{ collectionId: USER_REPORTS_COLLECTION }],
        where: {
          fieldFilter: {
            field: { fieldPath: "targetUserId" },
            op: "EQUAL",
            value: { stringValue: targetUid },
          },
        },
        limit: 30,
      },
      ctx.accessToken,
      fetchImpl
    ).catch(() => []),
  ]);

  const adminTokenInfo = await getAdminUsersAccessToken(env, fetchImpl, nowMs);
  const authLookup = adminTokenInfo.hasIdentityScope
    ? await lookupFirebaseAuthUsersBatch(projectId, [targetUid], adminTokenInfo.accessToken, fetchImpl)
    : { byUid: new Map(), available: false };
  const authInfo = authLookup.byUid.get(targetUid) || null;

  if (!publicDoc && !privateDoc && !statusDoc && !authInfo) {
    return jsonResponse(404, { error: "User account not found.", code: "user_not_found" });
  }

  const reports = reportDocs
    .map(serializeReportDoc)
    .sort((a, b) => b.createdAtMs - a.createdAtMs);
  const posts = postDocs
    .map(serializeAdminPublicPostDoc)
    .sort((a, b) => b.createdAtMs - a.createdAtMs);

  const user = buildAdminUserRecord(targetUid, publicDoc, privateDoc, statusDoc, authInfo, reports);
  return jsonResponse(200, {
    ok: true,
    user,
    posts,
    reports,
    authLookupAvailable: authLookup.available,
  });
}

async function handleAdminUserStatusMutation(
  request,
  env,
  projectId,
  databaseId,
  actor,
  fetchImpl,
  nowMs,
  shouldRestrict
) {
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

  const targetUid = typeof body?.userId === "string" ? body.userId.trim() : "";
  if (!ID_REGEX.test(targetUid)) {
    return jsonResponse(400, { error: "Invalid userId", code: "invalid_user_id" });
  }
  if (targetUid === actor.uid) {
    return jsonResponse(400, {
      error: "You cannot restrict or modify your own administrator account here.",
      code: "cannot_modify_self",
    });
  }
  const ownerSet = parseOwnerUidSet(env);
  if (ownerSet.has(targetUid)) {
    return jsonResponse(403, {
      error: "Administrator owner accounts cannot be restricted.",
      code: "cannot_modify_owner",
    });
  }

  const reason = shouldRestrict ? normalizeRestrictionReason(body?.reason) : "";
  const route = shouldRestrict ? "/admin/users/restrict" : "/admin/users/restore";

  const [publicDoc, privateDoc] = await Promise.all([
    firestoreGetDoc(projectId, databaseId, `users_public/${targetUid}`, ctx.accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users/${targetUid}`, ctx.accessToken, fetchImpl).catch(() => null),
  ]);
  if (!publicDoc && !privateDoc) {
    return jsonResponse(404, { error: "User account not found.", code: "user_not_found" });
  }

  // Update Firebase Authentication disabled flag strictly on the backend using Identity Toolkit.
  let adminToken;
  try {
    adminToken = await getGoogleAccessToken(env, fetchImpl, nowMs, {
      scopes: ADMIN_SETUP_GOOGLE_OAUTH_SCOPES,
      cacheKey: "google_oauth_admin_users",
    });
  } catch {
    logWorkerDiagnostic(route, "oauth_identity_scope", "identity_scope_unavailable", 503);
    return jsonResponse(503, {
      error: "Service account is missing permission to update Firebase Authentication user status.",
      code: "identity_toolkit_unavailable",
    });
  }

  const updateRes = await fetchImpl(
    `https://identitytoolkit.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/accounts:update`,
    {
      method: "POST",
      headers: {
        authorization: `Bearer ${adminToken}`,
        "content-type": "application/json",
      },
      body: JSON.stringify({
        localId: targetUid,
        disableUser: Boolean(shouldRestrict),
      }),
    }
  );
  if (!updateRes.ok) {
    const errText = await updateRes.text();
    const idpCode = extractIdentityToolkitErrorCode(errText);
    if (idpCode === "USER_NOT_FOUND") {
      return jsonResponse(404, {
        error: "Firebase Authentication account not found for this user.",
        code: "auth_user_not_found",
      });
    }
    logWorkerDiagnostic(route, "identity_toolkit_update", "identity_toolkit_error", 503, {
      upstreamStatus: updateRes.status,
      reasonHint: idpCode,
    });
    return jsonResponse(503, {
      error: shouldRestrict
        ? "Unable to suspend this Firebase Authentication account right now."
        : "Unable to restore this Firebase Authentication account right now.",
      code: "identity_toolkit_error",
    });
  }

  const nowIso = new Date(nowMs).toISOString();
  const statusFields = shouldRestrict
    ? {
        userId: { stringValue: targetUid },
        status: { stringValue: "restricted" },
        restricted: { booleanValue: true },
        reason: { stringValue: reason || "Restricted by administrator" },
        restrictedAt: { timestampValue: nowIso },
        restrictedByUid: { stringValue: actor.uid },
        updatedAt: { timestampValue: nowIso },
      }
    : {
        userId: { stringValue: targetUid },
        status: { stringValue: "active" },
        restricted: { booleanValue: false },
        reason: { stringValue: "" },
        restoredAt: { timestampValue: nowIso },
        restoredByUid: { stringValue: actor.uid },
        updatedAt: { timestampValue: nowIso },
      };

  const maskFields = shouldRestrict
    ? ["userId", "status", "restricted", "reason", "restrictedAt", "restrictedByUid", "updatedAt"]
    : ["userId", "status", "restricted", "reason", "restoredAt", "restoredByUid", "updatedAt"];

  await firestorePatchDoc(
    projectId,
    databaseId,
    `${ADMIN_USER_STATUS_COLLECTION}/${targetUid}`,
    statusFields,
    maskFields,
    ctx.accessToken,
    fetchImpl
  );

  // If restricting, revoke active device sessions so server-verified actions stop immediately.
  if (shouldRestrict) {
    const sessions = await firestoreListDocs(
      projectId,
      databaseId,
      `users/${targetUid}/sessions`,
      ctx.accessToken,
      fetchImpl
    ).catch(() => []);
    for (const sessionDoc of sessions) {
      const sessionId = extractDocIdFromName(sessionDoc?.name);
      if (!sessionId || !ID_REGEX.test(sessionId)) continue;
      const isRevoked = readBoolField(sessionDoc, "revoked", false);
      if (isRevoked) continue;
      await firestorePatchDoc(
        projectId,
        databaseId,
        `users/${targetUid}/sessions/${sessionId}`,
        {
          revoked: { booleanValue: true },
          lastActiveAt: { timestampValue: nowIso },
          revokedAt: { timestampValue: nowIso },
        },
        ["revoked", "lastActiveAt", "revokedAt"],
        ctx.accessToken,
        fetchImpl
      ).catch(() => null);
    }
  }

  logWorkerDiagnostic(route, "user_status_update", shouldRestrict ? "restricted" : "restored", 200, {
    targetUid,
    actorUid: actor.uid,
  });

  return jsonResponse(200, {
    ok: true,
    userId: targetUid,
    accountStatus: shouldRestrict ? "restricted" : "active",
    authDisabled: Boolean(shouldRestrict),
    reason: shouldRestrict ? (reason || "Restricted by administrator") : "",
    updatedAtMs: nowMs,
  });
}

async function handleReportSubmit(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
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
  if (sessionCheck.errorResponse) return sessionCheck.errorResponse;

  const targetType = String(body?.targetType || "").trim().toLowerCase();
  if (targetType !== "video" && targetType !== "user") {
    return jsonResponse(400, { error: "Invalid report target type.", code: "invalid_target_type" });
  }

  const reason = typeof body?.reason === "string" ? body.reason.trim() : "";
  if (!REPORT_REASONS.has(reason)) {
    return jsonResponse(400, { error: "Please select a valid report reason.", code: "invalid_reason" });
  }

  const details = typeof body?.details === "string"
    ? body.details.replace(/[\r\n\t]+/g, " ").trim().slice(0, REPORT_MAX_DETAILS_LENGTH)
    : "";

  let targetUserId = typeof body?.targetUserId === "string" ? body.targetUserId.trim() : "";
  const targetVideoId = typeof body?.targetVideoId === "string" ? body.targetVideoId.trim() : "";

  if (targetType === "video") {
    if (!ID_REGEX.test(targetVideoId)) {
      return jsonResponse(400, { error: "Invalid video ID.", code: "invalid_target_id" });
    }
    const videoDoc = await firestoreGetDoc(projectId, databaseId, `videos/${targetVideoId}`, accessToken, fetchImpl);
    if (!videoDoc) {
      return jsonResponse(404, { error: "Reported video was not found.", code: "target_not_found" });
    }
    const authorId = readStringField(videoDoc, "authorId") || "";
    if (!ID_REGEX.test(authorId)) {
      return jsonResponse(404, { error: "Video author was not found.", code: "target_not_found" });
    }
    if (authorId === actor.uid) {
      return jsonResponse(400, { error: "You cannot report your own video.", code: "cannot_report_self" });
    }
    targetUserId = authorId;
  } else {
    if (!ID_REGEX.test(targetUserId)) {
      return jsonResponse(400, { error: "Invalid user ID.", code: "invalid_target_id" });
    }
    if (targetUserId === actor.uid) {
      return jsonResponse(400, { error: "You cannot report your own account.", code: "cannot_report_self" });
    }
    const userDoc = await firestoreGetDoc(projectId, databaseId, `users_public/${targetUserId}`, accessToken, fetchImpl);
    if (!userDoc) {
      return jsonResponse(404, { error: "Reported account was not found.", code: "target_not_found" });
    }
  }

  // Enforce per-user hourly rate limit & duplicate-report prevention against real stored reports.
  const reporterReports = await firestoreRunQuery(
    projectId,
    databaseId,
    {
      from: [{ collectionId: USER_REPORTS_COLLECTION }],
      where: {
        fieldFilter: {
          field: { fieldPath: "reporterUserId" },
          op: "EQUAL",
          value: { stringValue: actor.uid },
        },
      },
      limit: 50,
    },
    accessToken,
    fetchImpl
  ).catch(() => []);

  const windowStartMs = nowMs - REPORT_RATE_LIMIT_WINDOW_MS;
  let recentCount = 0;
  for (const doc of reporterReports) {
    const existingReport = serializeReportDoc(doc);
    if (existingReport.createdAtMs >= windowStartMs) {
      recentCount += 1;
    }
    const sameTarget = targetType === "video"
      ? existingReport.targetType === "video" && existingReport.targetVideoId === targetVideoId
      : existingReport.targetType === "user" && existingReport.targetUserId === targetUserId;
    if (sameTarget && (existingReport.status === "new" || existingReport.status === "reviewed")) {
      return jsonResponse(409, {
        error: "You have already submitted an active report for this content.",
        code: "duplicate_report",
      });
    }
  }
  if (recentCount >= REPORT_RATE_LIMIT_MAX_PER_HOUR) {
    return jsonResponse(429, {
      error: "Report limit reached. Please wait before submitting another report.",
      code: "report_rate_limited",
    });
  }

  const reportId = generateServerReportId(nowMs);
  const nowIso = new Date(nowMs).toISOString();
  const fields = {
    reportId: { stringValue: reportId },
    targetType: { stringValue: targetType },
    targetUserId: { stringValue: targetUserId },
    reporterUserId: { stringValue: actor.uid },
    reason: { stringValue: reason },
    details: { stringValue: details },
    status: { stringValue: "new" },
    createdAt: { timestampValue: nowIso },
    updatedAt: { timestampValue: nowIso },
  };
  if (targetType === "video") {
    fields.targetVideoId = { stringValue: targetVideoId };
  }

  await firestoreCreateDocIfNotExists(
    projectId,
    databaseId,
    `${USER_REPORTS_COLLECTION}/${reportId}`,
    fields,
    accessToken,
    fetchImpl
  );

  logWorkerDiagnostic("/reports/submit", "report_submit", "created", 201, {
    targetType,
    reportId,
  });

  return jsonResponse(201, {
    ok: true,
    reportId,
    status: "new",
    targetType,
    createdAtMs: nowMs,
  });
}

async function handleAdminModerationList(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body = {};
  try {
    const text = await request.text();
    if (text.trim()) body = JSON.parse(text);
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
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

  const requestedStatus = String(body?.status || "new").trim().toLowerCase();
  const normalizedFilter = requestedStatus === "all"
    ? "all"
    : (MODERATION_STATUSES.has(requestedStatus) ? normalizeReportStatus(requestedStatus) : "new");

  const [reportDocs, publicDocs, videoDocs, statusDocs] = await Promise.all([
    firestoreListDocs(projectId, databaseId, USER_REPORTS_COLLECTION, ctx.accessToken, fetchImpl).catch(() => []),
    firestoreListDocs(projectId, databaseId, "users_public", ctx.accessToken, fetchImpl).catch(() => []),
    firestoreListDocs(projectId, databaseId, "videos", ctx.accessToken, fetchImpl).catch(() => []),
    firestoreListDocs(projectId, databaseId, ADMIN_USER_STATUS_COLLECTION, ctx.accessToken, fetchImpl).catch(() => []),
  ]);

  const publicByUid = new Map();
  for (const doc of publicDocs) {
    const uid = readStringField(doc, "userId") || extractDocIdFromName(doc?.name);
    if (uid) publicByUid.set(uid, doc);
  }
  const videoById = new Map();
  for (const doc of videoDocs) {
    const vid = extractDocIdFromName(doc?.name);
    if (vid) videoById.set(vid, doc);
  }
  const restrictedByUid = new Map();
  for (const doc of statusDocs) {
    const uid = readStringField(doc, "userId") || extractDocIdFromName(doc?.name);
    if (uid) {
      const restricted = readBoolField(doc, "restricted", false) || readStringField(doc, "status") === "restricted";
      restrictedByUid.set(uid, restricted);
    }
  }

  const allReports = reportDocs
    .map((doc) => {
      const rep = serializeReportDoc(doc);
      const targetUserDoc = publicByUid.get(rep.targetUserId) || null;
      const reporterDoc = publicByUid.get(rep.reporterUserId) || null;
      const videoDoc = rep.targetVideoId ? (videoById.get(rep.targetVideoId) || null) : null;
      return {
        ...rep,
        targetUsername: readStringField(targetUserDoc, "username") || "",
        targetDisplayName: readStringField(targetUserDoc, "displayName") || "",
        targetAvatarUrl: readStringField(targetUserDoc, "avatarUrl"),
        targetAccountStatus: restrictedByUid.get(rep.targetUserId) ? "restricted" : "active",
        reporterUsername: readStringField(reporterDoc, "username") || "",
        reporterDisplayName: readStringField(reporterDoc, "displayName") || "",
        videoCaption: videoDoc ? (readStringField(videoDoc, "caption") || "") : null,
        videoVisibility: videoDoc ? (readStringField(videoDoc, "visibility") || "public") : null,
        videoModerationHidden: videoDoc ? readBoolField(videoDoc, "moderationHidden", false) : false,
        videoExists: rep.targetType === "video" ? Boolean(videoDoc) : false,
      };
    })
    .sort((a, b) => (b.createdAtMs - a.createdAtMs));

  const counts = {
    new: 0,
    reviewed: 0,
    dismissed: 0,
    actioned: 0,
    all: allReports.length,
  };
  for (const rep of allReports) {
    if (rep.status === "new") counts.new += 1;
    else if (rep.status === "reviewed") counts.reviewed += 1;
    else if (rep.status === "dismissed") counts.dismissed += 1;
    else if (rep.status === "actioned") counts.actioned += 1;
  }

  const filtered = normalizedFilter === "all"
    ? allReports
    : allReports.filter((rep) => rep.status === normalizedFilter);

  return jsonResponse(200, {
    ok: true,
    filter: normalizedFilter,
    counts,
    reports: filtered,
  });
}

async function handleAdminModerationAction(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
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

  const reportId = typeof body?.reportId === "string" ? body.reportId.trim() : "";
  const action = typeof body?.action === "string" ? body.action.trim().toLowerCase() : "";
  const note = typeof body?.note === "string"
    ? body.note.replace(/[\r\n\t]+/g, " ").trim().slice(0, 300)
    : "";

  if (!ID_REGEX.test(reportId)) {
    return jsonResponse(400, { error: "Invalid reportId", code: "invalid_report_id" });
  }
  if (!MODERATION_ACTIONS.has(action)) {
    return jsonResponse(400, { error: "Unsupported moderation action.", code: "invalid_action" });
  }

  const reportPath = `${USER_REPORTS_COLLECTION}/${reportId}`;
  const reportDoc = await firestoreGetDoc(projectId, databaseId, reportPath, ctx.accessToken, fetchImpl);
  if (!reportDoc) {
    return jsonResponse(404, { error: "Report not found.", code: "report_not_found" });
  }

  const rep = serializeReportDoc(reportDoc);
  const nowIso = new Date(nowMs).toISOString();
  let nextStatus = rep.status;
  let videoModerationHidden = null;
  let targetAccountStatus = null;

  if (action === "mark_reviewed") {
    nextStatus = "reviewed";
  } else if (action === "dismiss") {
    nextStatus = "dismissed";
  } else if (action === "mark_actioned") {
    nextStatus = "actioned";
  } else if (action === "hide_video") {
    if (!rep.targetVideoId || !ID_REGEX.test(rep.targetVideoId)) {
      return jsonResponse(400, { error: "This report does not target a video.", code: "missing_target_video" });
    }
    const videoDoc = await firestoreGetDoc(projectId, databaseId, `videos/${rep.targetVideoId}`, ctx.accessToken, fetchImpl);
    if (!videoDoc) {
      return jsonResponse(404, { error: "Target video not found.", code: "target_not_found" });
    }
    const currentVisibility = readStringField(videoDoc, "visibility") || "public";
    const previousVisibility = readStringField(videoDoc, "moderationPreviousVisibility") || currentVisibility;
    await firestorePatchDoc(
      projectId,
      databaseId,
      `videos/${rep.targetVideoId}`,
      {
        visibility: { stringValue: "private" },
        moderationHidden: { booleanValue: true },
        moderationPreviousVisibility: { stringValue: previousVisibility },
        moderationHiddenAt: { timestampValue: nowIso },
        moderationHiddenByUid: { stringValue: actor.uid },
        updatedAt: { timestampValue: nowIso },
      },
      ["visibility", "moderationHidden", "moderationPreviousVisibility", "moderationHiddenAt", "moderationHiddenByUid", "updatedAt"],
      ctx.accessToken,
      fetchImpl
    );
    videoModerationHidden = true;
    nextStatus = "actioned";
  } else if (action === "restore_video") {
    if (!rep.targetVideoId || !ID_REGEX.test(rep.targetVideoId)) {
      return jsonResponse(400, { error: "This report does not target a video.", code: "missing_target_video" });
    }
    const videoDoc = await firestoreGetDoc(projectId, databaseId, `videos/${rep.targetVideoId}`, ctx.accessToken, fetchImpl);
    if (!videoDoc) {
      return jsonResponse(404, { error: "Target video not found.", code: "target_not_found" });
    }
    const prevVisibility = readStringField(videoDoc, "moderationPreviousVisibility");
    const restoredVisibility = prevVisibility === "followers" || prevVisibility === "private" || prevVisibility === "public"
      ? prevVisibility
      : "public";
    await firestorePatchDoc(
      projectId,
      databaseId,
      `videos/${rep.targetVideoId}`,
      {
        visibility: { stringValue: restoredVisibility },
        moderationHidden: { booleanValue: false },
        moderationRestoredAt: { timestampValue: nowIso },
        moderationRestoredByUid: { stringValue: actor.uid },
        updatedAt: { timestampValue: nowIso },
      },
      ["visibility", "moderationHidden", "moderationRestoredAt", "moderationRestoredByUid", "updatedAt"],
      ctx.accessToken,
      fetchImpl
    );
    videoModerationHidden = false;
    nextStatus = "actioned";
  } else if (action === "restrict_user" || action === "restore_user") {
    if (!rep.targetUserId || !ID_REGEX.test(rep.targetUserId)) {
      return jsonResponse(400, { error: "This report does not target a valid account.", code: "invalid_user_id" });
    }
    const syntheticReq = new Request(request.url, {
      method: "POST",
      headers: request.headers,
      body: JSON.stringify({
        userId: rep.targetUserId,
        reason: note || `Moderation action from report ${reportId}: ${rep.reason}`,
      }),
    });
    const statusRes = await handleAdminUserStatusMutation(
      syntheticReq,
      env,
      projectId,
      databaseId,
      actor,
      fetchImpl,
      nowMs,
      action === "restrict_user"
    );
    if (!statusRes.ok) {
      return statusRes;
    }
    targetAccountStatus = action === "restrict_user" ? "restricted" : "active";
    nextStatus = "actioned";
  }

  await firestorePatchDoc(
    projectId,
    databaseId,
    reportPath,
    {
      status: { stringValue: nextStatus },
      moderatorNote: { stringValue: note },
      reviewedByUid: { stringValue: actor.uid },
      reviewedAt: { timestampValue: nowIso },
      lastAction: { stringValue: action },
      updatedAt: { timestampValue: nowIso },
    },
    ["status", "moderatorNote", "reviewedByUid", "reviewedAt", "lastAction", "updatedAt"],
    ctx.accessToken,
    fetchImpl
  );

  await writeAdminAuditLog({
    projectId,
    databaseId,
    accessToken: ctx.accessToken,
    fetchImpl,
    nowMs,
    actorUid: actor.uid,
    action,
    reportId,
    targetUserId: rep.targetUserId || null,
    targetVideoId: rep.targetVideoId || null,
    note,
  });

  logWorkerDiagnostic("/admin/moderation/action", "moderation_action", action, 200, {
    reportId,
    nextStatus,
  });

  return jsonResponse(200, {
    ok: true,
    reportId,
    status: nextStatus,
    action,
    videoModerationHidden,
    targetAccountStatus,
    updatedAtMs: nowMs,
  });
}

// =============================================================================
// Smart App Updater Diagnostics & Owner Error Reporting
// =============================================================================

const UPDATE_ERROR_REPORTS_COLLECTION = "update_error_reports";
const UPDATE_TELEMETRY_COLLECTION = "update_telemetry_counters";
const UPDATE_TELEMETRY_SUMMARY_DOC = "summary";
const UPDATE_REPORT_MAX_DESCRIPTION_LENGTH = 300;
const UPDATE_REPORT_MAX_NOTE_LENGTH = 300;
const UPDATE_REPORT_RATE_LIMIT_MAX_PER_HOUR = 10;
const UPDATE_REPORT_RATE_LIMIT_WINDOW_MS = 60 * 60 * 1000;
const UPDATE_EVENT_RATE_LIMIT_MAX_PER_HOUR = 30;
const UPDATE_EVENT_TYPES = new Set(["attempt", "download_success"]);
const UPDATE_ERROR_CATEGORIES = new Set([
  "network",
  "certificate_tls",
  "timeout",
  "server_http",
  "storage",
  "checksum_mismatch",
  "invalid_apk",
  "install_permission",
  "installer_launch",
  "unknown",
]);
const UPDATE_DOWNLOAD_STAGES = new Set([
  "check_release",
  "fetch_metadata",
  "download_apk",
  "verify_apk",
  "permission",
  "install",
]);
const UPDATE_REPORT_STATUSES = new Set(["new", "investigating", "resolved"]);
const UPDATE_REPORT_ALLOWED_KEYS = new Set([
  "appVersionName",
  "appVersionCode",
  "androidVersion",
  "androidSdkInt",
  "deviceManufacturer",
  "deviceModel",
  "errorCategory",
  "downloadStage",
  "targetVersionName",
  "targetVersionCode",
  "httpStatus",
  "timestampMs",
  "userDescription",
]);

const updateEventRateBuckets = new Map();

function generateServerUpdateReportId(nowMs) {
  const randomBytes = new Uint8Array(6);
  crypto.getRandomValues(randomBytes);
  const hex = Array.from(randomBytes).map((b) => b.toString(16).padStart(2, "0")).join("");
  return `uerr_${nowMs}_${hex}`;
}

function sanitizeShortText(value, maxLen) {
  if (typeof value !== "string") return "";
  return value.replace(/[\x00-\x1F\x7F]+/g, " ").replace(/\s+/g, " ").trim().slice(0, maxLen);
}

function normalizeUpdateReportStatus(raw) {
  const normalized = String(raw || "").trim().toLowerCase();
  return UPDATE_REPORT_STATUSES.has(normalized) ? normalized : "new";
}

function serializeUpdateReportDoc(doc) {
  const reportId = readStringField(doc, "reportId") || extractDocIdFromName(doc?.name) || "";
  const createdAtMs = readTimestampMs(doc, "createdAt") ?? 0;
  const updatedAtMs = readTimestampMs(doc, "updatedAt") ?? createdAtMs;
  const clientTimestampMs = readIntegerField(doc, "clientTimestampMs") ?? createdAtMs;
  return {
    reportId,
    appVersionName: readStringField(doc, "appVersionName") || "unknown",
    appVersionCode: readIntegerField(doc, "appVersionCode") ?? 0,
    androidVersion: readStringField(doc, "androidVersion") || "unknown",
    androidSdkInt: readIntegerField(doc, "androidSdkInt") ?? 0,
    deviceManufacturer: readStringField(doc, "deviceManufacturer") || "unknown",
    deviceModel: readStringField(doc, "deviceModel") || "unknown",
    errorCategory: readStringField(doc, "errorCategory") || "unknown",
    downloadStage: readStringField(doc, "downloadStage") || "check_release",
    targetVersionName: readStringField(doc, "targetVersionName") || null,
    targetVersionCode: readIntegerField(doc, "targetVersionCode"),
    httpStatus: readIntegerField(doc, "httpStatus"),
    userDescription: readStringField(doc, "userDescription") || "",
    status: normalizeUpdateReportStatus(readStringField(doc, "status")),
    ownerNote: readStringField(doc, "ownerNote") || "",
    clientTimestampMs,
    createdAtMs,
    updatedAtMs,
  };
}

function checkUpdateEventRateLimit(uid, nowMs) {
  const windowStart = nowMs - UPDATE_REPORT_RATE_LIMIT_WINDOW_MS;
  const existing = updateEventRateBuckets.get(uid) || [];
  const recent = existing.filter((ts) => ts >= windowStart);
  if (recent.length >= UPDATE_EVENT_RATE_LIMIT_MAX_PER_HOUR) {
    updateEventRateBuckets.set(uid, recent);
    return false;
  }
  recent.push(nowMs);
  updateEventRateBuckets.set(uid, recent);
  return true;
}

async function handleUpdateDiagnosticsEvent(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
  }

  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return jsonResponse(400, { error: "Invalid request payload.", code: "invalid_payload" });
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
  if (sessionCheck.errorResponse) return sessionCheck.errorResponse;

  const eventType = String(body.eventType || "").trim().toLowerCase();
  if (!UPDATE_EVENT_TYPES.has(eventType)) {
    return jsonResponse(400, { error: "Invalid update event type.", code: "invalid_event_type" });
  }

  if (!checkUpdateEventRateLimit(actor.uid, nowMs)) {
    return jsonResponse(429, { error: "Update event rate limit exceeded.", code: "event_rate_limited" });
  }

  const docPath = `${UPDATE_TELEMETRY_COLLECTION}/${UPDATE_TELEMETRY_SUMMARY_DOC}`;
  const existing = await firestoreGetDoc(projectId, databaseId, docPath, accessToken, fetchImpl).catch(() => null);
  let totalAttempts = Math.max(0, readIntegerField(existing, "totalAttempts") ?? 0);
  let successfulDownloads = Math.max(0, readIntegerField(existing, "successfulDownloads") ?? 0);

  if (eventType === "attempt") {
    totalAttempts += 1;
  } else if (eventType === "download_success") {
    successfulDownloads += 1;
  }

  const nowIso = new Date(nowMs).toISOString();
  await firestorePatchDoc(
    projectId,
    databaseId,
    docPath,
    {
      totalAttempts: { integerValue: String(totalAttempts) },
      successfulDownloads: { integerValue: String(successfulDownloads) },
      updatedAt: { timestampValue: nowIso },
    },
    ["totalAttempts", "successfulDownloads", "updatedAt"],
    accessToken,
    fetchImpl
  );

  return jsonResponse(200, {
    ok: true,
    eventType,
    totalAttempts,
    successfulDownloads,
  });
}

async function handleUpdateDiagnosticsReport(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
  }

  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return jsonResponse(400, { error: "Invalid report payload.", code: "invalid_payload" });
  }

  // Strictly reject unexpected fields so passwords, auth tokens, or private files cannot be accepted.
  for (const key of Object.keys(body)) {
    if (!UPDATE_REPORT_ALLOWED_KEYS.has(key)) {
      return jsonResponse(400, { error: "Unexpected field in update report.", code: "unexpected_field" });
    }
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
  if (sessionCheck.errorResponse) return sessionCheck.errorResponse;

  const appVersionName = sanitizeShortText(body.appVersionName, 40);
  const appVersionCode = Number(body.appVersionCode);
  const androidVersion = sanitizeShortText(body.androidVersion, 32);
  const androidSdkInt = Number(body.androidSdkInt);
  const deviceManufacturer = sanitizeShortText(body.deviceManufacturer, 60);
  const deviceModel = sanitizeShortText(body.deviceModel, 80);
  const errorCategory = String(body.errorCategory || "").trim().toLowerCase();
  const downloadStage = String(body.downloadStage || "").trim().toLowerCase();
  const targetVersionName = body.targetVersionName ? sanitizeShortText(body.targetVersionName, 40) : null;
  const targetVersionCodeRaw = body.targetVersionCode;
  const targetVersionCode =
    targetVersionCodeRaw !== undefined && targetVersionCodeRaw !== null && Number.isInteger(Number(targetVersionCodeRaw)) && Number(targetVersionCodeRaw) > 0
      ? Number(targetVersionCodeRaw)
      : null;
  const httpStatusRaw = body.httpStatus;
  const httpStatus =
    httpStatusRaw !== undefined && httpStatusRaw !== null && Number.isInteger(Number(httpStatusRaw)) && Number(httpStatusRaw) >= 100 && Number(httpStatusRaw) <= 599
      ? Number(httpStatusRaw)
      : null;
  const rawTimestampMs = Number(body.timestampMs);
  const clientTimestampMs =
    Number.isFinite(rawTimestampMs) && rawTimestampMs > 0
      ? Math.min(Math.trunc(rawTimestampMs), nowMs + 24 * 60 * 60 * 1000)
      : nowMs;
  const userDescription = sanitizeShortText(body.userDescription, UPDATE_REPORT_MAX_DESCRIPTION_LENGTH);

  if (!appVersionName || !Number.isInteger(appVersionCode) || appVersionCode <= 0) {
    return jsonResponse(400, { error: "Valid app version information is required.", code: "invalid_app_version" });
  }
  if (!androidVersion || !Number.isInteger(androidSdkInt) || androidSdkInt < 21 || androidSdkInt > 100) {
    return jsonResponse(400, { error: "Valid Android version information is required.", code: "invalid_android_version" });
  }
  if (!deviceManufacturer || !deviceModel) {
    return jsonResponse(400, { error: "Valid device model information is required.", code: "invalid_device" });
  }
  if (!UPDATE_ERROR_CATEGORIES.has(errorCategory)) {
    return jsonResponse(400, { error: "Invalid error category.", code: "invalid_error_category" });
  }
  if (!UPDATE_DOWNLOAD_STAGES.has(downloadStage)) {
    return jsonResponse(400, { error: "Invalid download stage.", code: "invalid_download_stage" });
  }

  // Per-user hourly rate limit backed by stored reports.
  const existingReports = await firestoreRunQuery(
    projectId,
    databaseId,
    {
      from: [{ collectionId: UPDATE_ERROR_REPORTS_COLLECTION }],
      where: {
        fieldFilter: {
          field: { fieldPath: "reporterUserId" },
          op: "EQUAL",
          value: { stringValue: actor.uid },
        },
      },
      limit: 50,
    },
    accessToken,
    fetchImpl
  ).catch(() => []);

  const windowStartMs = nowMs - UPDATE_REPORT_RATE_LIMIT_WINDOW_MS;
  let recentCount = 0;
  for (const doc of existingReports) {
    const createdAtMs = readTimestampMs(doc, "createdAt") ?? 0;
    if (createdAtMs >= windowStartMs) {
      recentCount += 1;
    }
  }
  if (recentCount >= UPDATE_REPORT_RATE_LIMIT_MAX_PER_HOUR) {
    return jsonResponse(429, {
      error: "Report limit reached. Please wait before submitting another update report.",
      code: "update_report_rate_limited",
    });
  }

  const reportId = generateServerUpdateReportId(nowMs);
  const nowIso = new Date(nowMs).toISOString();
  const fields = {
    reportId: { stringValue: reportId },
    reporterUserId: { stringValue: actor.uid },
    appVersionName: { stringValue: appVersionName },
    appVersionCode: { integerValue: String(appVersionCode) },
    androidVersion: { stringValue: androidVersion },
    androidSdkInt: { integerValue: String(androidSdkInt) },
    deviceManufacturer: { stringValue: deviceManufacturer },
    deviceModel: { stringValue: deviceModel },
    errorCategory: { stringValue: errorCategory },
    downloadStage: { stringValue: downloadStage },
    userDescription: { stringValue: userDescription },
    status: { stringValue: "new" },
    ownerNote: { stringValue: "" },
    clientTimestampMs: { integerValue: String(clientTimestampMs) },
    createdAt: { timestampValue: nowIso },
    updatedAt: { timestampValue: nowIso },
  };
  if (targetVersionName) fields.targetVersionName = { stringValue: targetVersionName };
  if (targetVersionCode !== null) fields.targetVersionCode = { integerValue: String(targetVersionCode) };
  if (httpStatus !== null) fields.httpStatus = { integerValue: String(httpStatus) };

  await firestoreCreateDocIfNotExists(
    projectId,
    databaseId,
    `${UPDATE_ERROR_REPORTS_COLLECTION}/${reportId}`,
    fields,
    accessToken,
    fetchImpl
  );

  logWorkerDiagnostic("/updates/diagnostics/report", "update_report_submit", errorCategory, 201, {
    reportId,
    downloadStage,
    errorCategory,
  });

  return jsonResponse(201, {
    ok: true,
    reportId,
    status: "new",
    createdAtMs: nowMs,
  });
}

async function handleAdminUpdateDiagnosticsList(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body = {};
  try {
    const text = await request.text();
    if (text.trim()) body = JSON.parse(text);
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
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

  const requestedStatus = String(body?.status || "all").trim().toLowerCase();
  const filter = requestedStatus === "all" || !UPDATE_REPORT_STATUSES.has(requestedStatus)
    ? "all"
    : requestedStatus;

  const [reportDocs, summaryDoc] = await Promise.all([
    firestoreListDocs(projectId, databaseId, UPDATE_ERROR_REPORTS_COLLECTION, ctx.accessToken, fetchImpl).catch(() => []),
    firestoreGetDoc(
      projectId,
      databaseId,
      `${UPDATE_TELEMETRY_COLLECTION}/${UPDATE_TELEMETRY_SUMMARY_DOC}`,
      ctx.accessToken,
      fetchImpl
    ).catch(() => null),
  ]);

  const allReports = reportDocs
    .map(serializeUpdateReportDoc)
    .sort((a, b) => b.createdAtMs - a.createdAtMs);

  const counts = {
    new: 0,
    investigating: 0,
    resolved: 0,
    total: allReports.length,
  };
  for (const rep of allReports) {
    if (rep.status === "new") counts.new += 1;
    else if (rep.status === "investigating") counts.investigating += 1;
    else if (rep.status === "resolved") counts.resolved += 1;
  }

  const totalAttempts = Math.max(0, readIntegerField(summaryDoc, "totalAttempts") ?? 0);
  const successfulDownloads = Math.max(0, readIntegerField(summaryDoc, "successfulDownloads") ?? 0);
  const filteredReports = filter === "all"
    ? allReports
    : allReports.filter((rep) => rep.status === filter);

  return jsonResponse(200, {
    ok: true,
    filter,
    summary: {
      totalAttempts,
      successfulDownloads,
      counts,
    },
    reports: filteredReports,
  });
}

async function handleAdminUpdateDiagnosticsAction(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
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

  const reportId = typeof body?.reportId === "string" ? body.reportId.trim() : "";
  const status = String(body?.status || "").trim().toLowerCase();
  const note = sanitizeShortText(body?.note, UPDATE_REPORT_MAX_NOTE_LENGTH);

  if (!ID_REGEX.test(reportId)) {
    return jsonResponse(400, { error: "Invalid reportId.", code: "invalid_report_id" });
  }
  if (!UPDATE_REPORT_STATUSES.has(status)) {
    return jsonResponse(400, { error: "Invalid report status.", code: "invalid_status" });
  }

  const reportPath = `${UPDATE_ERROR_REPORTS_COLLECTION}/${reportId}`;
  const existing = await firestoreGetDoc(projectId, databaseId, reportPath, ctx.accessToken, fetchImpl);
  if (!existing) {
    return jsonResponse(404, { error: "Update report not found.", code: "report_not_found" });
  }

  const nowIso = new Date(nowMs).toISOString();
  await firestorePatchDoc(
    projectId,
    databaseId,
    reportPath,
    {
      status: { stringValue: status },
      ownerNote: { stringValue: note },
      updatedAt: { timestampValue: nowIso },
      updatedByUid: { stringValue: actor.uid },
    },
    ["status", "ownerNote", "updatedAt", "updatedByUid"],
    ctx.accessToken,
    fetchImpl
  );

  await writeAdminAuditLog({
    projectId,
    databaseId,
    accessToken: ctx.accessToken,
    fetchImpl,
    nowMs,
    actorUid: actor.uid,
    action: `update_report_${status}`,
    reportId,
    note,
  });

  return jsonResponse(200, {
    ok: true,
    reportId,
    status,
    ownerNote: note,
    updatedAtMs: nowMs,
  });
}

async function dispatchRequest(request, env, dependencies = {}) {
  const fetchImpl = dependencies.fetchImpl || fetch;
  const nowMs = dependencies.nowMs ? dependencies.nowMs() : Date.now();
  const url = new URL(request.url);

  if (request.method === "GET" && url.pathname === "/health") {
    return jsonResponse(200, { ok: true, service: "vynoza-push-worker" });
  }

  if (
    request.method === "GET" &&
    (/^\/(?:v|video)\/[^/]+$/.test(url.pathname) || /^\/(?:u|user)\/[^/]+$/.test(url.pathname))
  ) {
    return handleShareLandingPage(url, env, fetchImpl, nowMs);
  }

  if (url.pathname === "/username/check") {
    const projectId = env.FIREBASE_PROJECT_ID;
    const databaseId = env.FIRESTORE_DATABASE_ID;
    if (!projectId || !databaseId) {
      return jsonResponse(500, { error: "Firebase project configuration missing" });
    }
    return handleUsernameCheck(request, env, projectId, databaseId, fetchImpl, nowMs);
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
    "/reports/submit",
    "/music/admin/setup/status",
    "/music/admin/setup/login",
    "/music/admin/setup/complete",
    "/music/admin/status",
    "/music/admin/upload-signature",
    "/music/admin/tracks/list",
    "/music/admin/tracks/save",
    "/music/admin/delete",
    "/admin/users/list",
    "/admin/users/detail",
    "/admin/users/restrict",
    "/admin/users/restore",
    "/admin/verified/list",
    "/admin/verified/grant",
    "/admin/verified/revoke",
    "/admin/moderation/list",
    "/admin/moderation/action",
    "/updates/diagnostics/event",
    "/updates/diagnostics/report",
    "/admin/updates/diagnostics/list",
    "/admin/updates/diagnostics/action",
    "/messages/open",
    "/messages/send",
    "/messages/request/respond",
    "/messages/receipt",
    "/username/check",
    "/templates/admin/status",
    "/templates/admin/upload-signature",
    "/templates/admin/list",
    "/templates/admin/save",
    "/templates/admin/delete",
  ]);
  if (!allowedRoutes.has(url.pathname)) {
    return jsonResponse(404, { error: "Not found" });
  }

  const projectId = env.FIREBASE_PROJECT_ID;
  const databaseId = env.FIRESTORE_DATABASE_ID;
  if (!projectId || !databaseId) {
    return jsonResponse(500, { error: "Firebase project configuration missing" });
  }

  if (url.pathname === "/music/admin/setup/status") {
    return handleMusicAdminSetupStatus(env, projectId, databaseId, fetchImpl, nowMs);
  }
  if (url.pathname === "/music/admin/setup/login") {
    return handleMusicAdminSetupLogin(request, env, projectId, databaseId, fetchImpl, nowMs);
  }
  if (url.pathname === "/music/admin/setup/complete") {
    return handleMusicAdminSetupComplete(request, env, projectId, databaseId, fetchImpl, nowMs);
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
  if (url.pathname === "/templates/admin/status") {
    return handleTemplateAdminStatus(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/templates/admin/upload-signature") {
    return handleTemplateAdminUploadSignature(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/templates/admin/list") {
    return handleTemplateAdminList(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/templates/admin/save") {
    return handleTemplateAdminSave(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/templates/admin/delete") {
    return handleTemplateAdminDelete(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/admin/users/list") {
    return handleAdminUsersList(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/admin/users/detail") {
    return handleAdminUserDetail(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/admin/users/restrict") {
    return handleAdminUserStatusMutation(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs, true);
  }
  if (url.pathname === "/admin/users/restore") {
    return handleAdminUserStatusMutation(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs, false);
  }
  if (url.pathname === "/admin/verified/list") {
    return handleAdminVerifiedList(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/admin/verified/grant") {
    return handleAdminVerifiedGrant(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/admin/verified/revoke") {
    return handleAdminVerifiedRevoke(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/reports/submit") {
    return handleReportSubmit(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/admin/moderation/list") {
    return handleAdminModerationList(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/admin/moderation/action") {
    return handleAdminModerationAction(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/updates/diagnostics/event") {
    return handleUpdateDiagnosticsEvent(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/updates/diagnostics/report") {
    return handleUpdateDiagnosticsReport(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/admin/updates/diagnostics/list") {
    return handleAdminUpdateDiagnosticsList(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/admin/updates/diagnostics/action") {
    return handleAdminUpdateDiagnosticsAction(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/messages/open") {
    return handleMessagesOpen(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/messages/send") {
    return handleMessagesSend(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/messages/request/respond") {
    return handleMessagesRequestRespond(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  if (url.pathname === "/messages/receipt") {
    return handleMessagesReceipt(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
  }
  return handleMediaDelete(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
}

const MESSAGE_PRIVACY_VALUES = new Set(["everyone", "following", "nobody"]);
const MESSAGE_FOLDER_VALUES = new Set(["messages", "requests", "declined"]);
const MESSAGE_REQUEST_ACTIONS = new Set(["accept", "decline", "block"]);
const MESSAGE_RECEIPT_KINDS = new Set(["delivered", "read"]);
const MESSAGE_MAX_LENGTH = 2000;
const MESSAGE_RATE_WINDOW_MS = 60_000;
const MESSAGE_DEFAULT_RATE_LIMIT = 20;

async function resolveCanonicalConversationId(uidA, uidB) {
  const sorted = [String(uidA || "").trim(), String(uidB || "").trim()].sort();
  const raw = `dm_${sorted[0]}__${sorted[1]}`;
  if (raw.length <= 120) return raw;
  const digest = await sha256Hex(raw);
  return `dm_${digest.slice(0, 40)}`;
}

function readStringMapField(doc, name) {
  const fields = doc?.fields?.[name]?.mapValue?.fields;
  if (!fields || typeof fields !== "object") return {};
  const result = {};
  for (const [k, v] of Object.entries(fields)) {
    if (typeof v?.stringValue === "string") {
      result[k] = v.stringValue;
    }
  }
  return result;
}

function readIntMapField(doc, name) {
  const fields = doc?.fields?.[name]?.mapValue?.fields;
  if (!fields || typeof fields !== "object") return {};
  const result = {};
  for (const [k, v] of Object.entries(fields)) {
    const raw = v?.integerValue;
    if (raw !== undefined && raw !== null) {
      const parsed = Number(raw);
      if (Number.isFinite(parsed)) {
        result[k] = Math.trunc(parsed);
      }
    }
  }
  return result;
}

function encodeStringMapField(obj) {
  const fields = {};
  for (const [k, v] of Object.entries(obj || {})) {
    fields[k] = { stringValue: String(v) };
  }
  return { mapValue: { fields } };
}

function encodeIntMapField(obj) {
  const fields = {};
  for (const [k, v] of Object.entries(obj || {})) {
    fields[k] = { integerValue: String(Math.max(0, Math.trunc(Number(v) || 0))) };
  }
  return { mapValue: { fields } };
}

function serializeConversationDoc(doc, fallbackConvId = "") {
  if (!doc) return null;
  const nameParts = typeof doc.name === "string" ? doc.name.split("/") : [];
  const convId = readStringField(doc, "conversationId") || nameParts[nameParts.length - 1] || fallbackConvId;
  return {
    conversationId: convId,
    participantIds: readStringArrayField(doc, "participantIds"),
    initiatorId: readStringField(doc, "initiatorId") || "",
    recipientId: readStringField(doc, "recipientId") || "",
    folderByUser: readStringMapField(doc, "folderByUser"),
    unreadCountByUser: readIntMapField(doc, "unreadCountByUser"),
    lastDeliveredAtMsByUser: readIntMapField(doc, "lastDeliveredAtMsByUser"),
    lastReadAtMsByUser: readIntMapField(doc, "lastReadAtMsByUser"),
    lastMessageId: readStringField(doc, "lastMessageId"),
    lastMessageText: readStringField(doc, "lastMessageText") || "",
    lastMessageSenderId: readStringField(doc, "lastMessageSenderId") || "",
    lastMessageAtMs: readIntegerField(doc, "lastMessageAtMs") ?? 0,
  };
}

function checkMessageRateLimit(senderId, env, nowMs) {
  const configured = Number(env?.MESSAGE_RATE_LIMIT_PER_MINUTE);
  const maxPerMin =
    Number.isFinite(configured) && configured > 0 ? Math.trunc(configured) : MESSAGE_DEFAULT_RATE_LIMIT;
  const existing = messageRateLimitBySender.get(senderId) || [];
  const recent = existing.filter((ts) => nowMs - ts < MESSAGE_RATE_WINDOW_MS);
  if (recent.length >= maxPerMin) {
    messageRateLimitBySender.set(senderId, recent);
    return false;
  }
  recent.push(nowMs);
  messageRateLimitBySender.set(senderId, recent);
  return true;
}

async function evaluateDirectMessagingPolicy({
  projectId,
  databaseId,
  senderId,
  recipientId,
  existingConvDoc,
  accessToken,
  fetchImpl,
}) {
  if (!ID_REGEX.test(senderId) || !ID_REGEX.test(recipientId) || senderId === recipientId) {
    return {
      allowed: false,
      blocked: false,
      status: 400,
      code: "invalid_messaging_target",
      error: "Invalid messaging recipient.",
    };
  }

  const [
    recipientBlockedSender,
    senderBlockedRecipient,
    recipientPublicDoc,
    senderPublicDoc,
    recipientFollowingSenderDoc,
  ] = await Promise.all([
    firestoreGetDoc(projectId, databaseId, `users/${recipientId}/blocked/${senderId}`, accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users/${senderId}/blocked/${recipientId}`, accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users_public/${recipientId}`, accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users_public/${senderId}`, accessToken, fetchImpl),
    firestoreGetDoc(projectId, databaseId, `users/${recipientId}/following/${senderId}`, accessToken, fetchImpl),
  ]);

  if (recipientBlockedSender || senderBlockedRecipient) {
    return {
      allowed: false,
      blocked: true,
      status: 403,
      code: "user_blocked",
      error: "Messaging is unavailable because a block is active between these accounts.",
    };
  }

  if (!recipientPublicDoc) {
    return {
      allowed: false,
      blocked: false,
      status: 404,
      code: "recipient_not_found",
      error: "Recipient profile could not be found.",
    };
  }

  const recipientStatus = (readStringField(recipientPublicDoc, "accountStatus") || "active").toLowerCase();
  if (recipientStatus === "restricted") {
    return {
      allowed: false,
      blocked: false,
      status: 403,
      code: "recipient_restricted",
      error: "This account is currently unavailable for messaging.",
    };
  }

  const recipientUsername = readStringField(recipientPublicDoc, "username") || "creator";
  const rawPrivacy = (readStringField(recipientPublicDoc, "messagePrivacy") || "everyone").toLowerCase();
  const messagePrivacy = MESSAGE_PRIVACY_VALUES.has(rawPrivacy) ? rawPrivacy : "everyone";
  const recipientFollowsSender = Boolean(recipientFollowingSenderDoc);
  const existingFolders = readStringMapField(existingConvDoc, "folderByUser");
  const existingRecipientFolder = MESSAGE_FOLDER_VALUES.has(existingFolders[recipientId])
    ? existingFolders[recipientId]
    : null;

  if (existingRecipientFolder === "declined") {
    return {
      allowed: false,
      blocked: false,
      status: 403,
      code: "message_request_declined",
      error: `@${recipientUsername} declined this message request.`,
      recipientPublicDoc,
      senderPublicDoc,
      recipientFolder: "declined",
    };
  }

  if (messagePrivacy === "nobody") {
    return {
      allowed: false,
      blocked: false,
      status: 403,
      code: "recipient_messages_nobody",
      error: `@${recipientUsername} does not accept private messages.`,
      recipientPublicDoc,
      senderPublicDoc,
      recipientFolder: existingRecipientFolder || "requests",
    };
  }

  if (messagePrivacy === "following" && !recipientFollowsSender) {
    return {
      allowed: false,
      blocked: false,
      status: 403,
      code: "recipient_messages_following_only",
      error: `Only people @${recipientUsername} follows can send them messages.`,
      recipientPublicDoc,
      senderPublicDoc,
      recipientFolder: existingRecipientFolder || "requests",
    };
  }

  const recipientFolder =
    existingRecipientFolder === "messages"
      ? "messages"
      : recipientFollowsSender
      ? "messages"
      : "requests";

  return {
    allowed: true,
    blocked: false,
    recipientPublicDoc,
    senderPublicDoc,
    recipientFollowsSender,
    recipientFolder,
    senderFolder: "messages",
  };
}

async function handleMessagesOpen(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
  }
  const targetUserId = typeof body?.targetUserId === "string" ? body.targetUserId.trim() : "";
  if (!ID_REGEX.test(targetUserId) || targetUserId === actor.uid) {
    return jsonResponse(400, { error: "Invalid targetUserId", code: "invalid_target_user" });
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
  if (sessionCheck.errorResponse) return sessionCheck.errorResponse;

  const conversationId = await resolveCanonicalConversationId(actor.uid, targetUserId);
  const convPath = `conversations/${conversationId}`;
  const existingConvDoc = await firestoreGetDoc(projectId, databaseId, convPath, accessToken, fetchImpl);
  const policy = await evaluateDirectMessagingPolicy({
    projectId,
    databaseId,
    senderId: actor.uid,
    recipientId: targetUserId,
    existingConvDoc,
    accessToken,
    fetchImpl,
  });

  if (policy.blocked || (!existingConvDoc && !policy.allowed)) {
    return jsonResponse(policy.status || 403, {
      error: policy.error || "Messaging is unavailable.",
      code: policy.code || "messaging_forbidden",
    });
  }

  let convDoc = existingConvDoc;
  if (!convDoc) {
    const sortedParticipants = [actor.uid, targetUserId].sort();
    const nowIso = new Date(nowMs).toISOString();
    const fields = {
      conversationId: { stringValue: conversationId },
      participantIds: {
        arrayValue: {
          values: sortedParticipants.map((uid) => ({ stringValue: uid })),
        },
      },
      initiatorId: { stringValue: actor.uid },
      recipientId: { stringValue: targetUserId },
      folderByUser: encodeStringMapField({
        [actor.uid]: "messages",
        [targetUserId]: policy.recipientFolder,
      }),
      unreadCountByUser: encodeIntMapField({
        [actor.uid]: 0,
        [targetUserId]: 0,
      }),
      lastDeliveredAtMsByUser: encodeIntMapField({
        [actor.uid]: nowMs,
        [targetUserId]: 0,
      }),
      lastReadAtMsByUser: encodeIntMapField({
        [actor.uid]: nowMs,
        [targetUserId]: 0,
      }),
      lastMessageText: { stringValue: "" },
      lastMessageSenderId: { stringValue: "" },
      lastMessageAtMs: { integerValue: "0" },
      createdAt: { timestampValue: nowIso },
      updatedAt: { timestampValue: nowIso },
    };
    const created = await firestoreCreateDocIfNotExists(
      projectId,
      databaseId,
      convPath,
      fields,
      accessToken,
      fetchImpl
    );
    convDoc = created.created
      ? created.doc || { name: convPath, fields }
      : await firestoreGetDoc(projectId, databaseId, convPath, accessToken, fetchImpl);
  }

  return jsonResponse(200, {
    ok: true,
    conversation: serializeConversationDoc(convDoc, conversationId),
    canSend: Boolean(policy.allowed),
    restrictionCode: policy.allowed ? null : policy.code,
    restrictionMessage: policy.allowed ? null : policy.error,
  });
}

async function handleMessagesSend(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
  }

  const recipientId = typeof body?.recipientId === "string" ? body.recipientId.trim() : "";
  const rawText = typeof body?.text === "string" ? body.text.trim() : "";
  const requestedConvId = typeof body?.conversationId === "string" ? body.conversationId.trim() : "";
  const requestedMessageId = typeof body?.messageId === "string" ? body.messageId.trim() : "";

  if (!ID_REGEX.test(recipientId) || recipientId === actor.uid) {
    return jsonResponse(400, { error: "Invalid recipientId", code: "invalid_recipient" });
  }
  if (!rawText || rawText.length > MESSAGE_MAX_LENGTH) {
    return jsonResponse(400, {
      error: `Message must be between 1 and ${MESSAGE_MAX_LENGTH} characters.`,
      code: "invalid_message_text",
    });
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
  if (sessionCheck.errorResponse) return sessionCheck.errorResponse;

  if (!checkMessageRateLimit(actor.uid, env, nowMs)) {
    return jsonResponse(429, {
      error: "You are sending messages too fast. Please wait a moment and try again.",
      code: "message_rate_limited",
    });
  }

  const conversationId = await resolveCanonicalConversationId(actor.uid, recipientId);
  if (requestedConvId && requestedConvId !== conversationId) {
    return jsonResponse(403, {
      error: "Conversation ID does not match participants.",
      code: "conversation_mismatch",
    });
  }

  const convPath = `conversations/${conversationId}`;
  const existingConvDoc = await firestoreGetDoc(projectId, databaseId, convPath, accessToken, fetchImpl);
  const policy = await evaluateDirectMessagingPolicy({
    projectId,
    databaseId,
    senderId: actor.uid,
    recipientId,
    existingConvDoc,
    accessToken,
    fetchImpl,
  });

  if (!policy.allowed) {
    return jsonResponse(policy.status || 403, {
      error: policy.error || "Message not permitted.",
      code: policy.code || "message_forbidden",
    });
  }

  const messageId =
    requestedMessageId && ID_REGEX.test(requestedMessageId)
      ? requestedMessageId
      : `msg_${nowMs}_${crypto.randomUUID().replace(/-/g, "").slice(0, 10)}`;
  const nowIso = new Date(nowMs).toISOString();
  const msgPath = `${convPath}/messages/${messageId}`;
  const msgFields = {
    messageId: { stringValue: messageId },
    conversationId: { stringValue: conversationId },
    senderId: { stringValue: actor.uid },
    recipientId: { stringValue: recipientId },
    text: { stringValue: rawText },
    status: { stringValue: "sent" },
    createdAtMs: { integerValue: String(nowMs) },
    createdAt: { timestampValue: nowIso },
  };
  await firestoreCreateDocIfNotExists(projectId, databaseId, msgPath, msgFields, accessToken, fetchImpl);

  const sortedParticipants = [actor.uid, recipientId].sort();
  const existingFolders = readStringMapField(existingConvDoc, "folderByUser");
  const existingUnread = readIntMapField(existingConvDoc, "unreadCountByUser");
  const existingDelivered = readIntMapField(existingConvDoc, "lastDeliveredAtMsByUser");
  const existingRead = readIntMapField(existingConvDoc, "lastReadAtMsByUser");

  const nextFolders = {
    ...existingFolders,
    [actor.uid]: "messages",
    [recipientId]: policy.recipientFolder,
  };
  const nextUnread = {
    ...existingUnread,
    [actor.uid]: 0,
    [recipientId]: Math.max(0, Number(existingUnread[recipientId] || 0)) + 1,
  };
  const nextDelivered = {
    [actor.uid]: Math.max(Number(existingDelivered[actor.uid] || 0), nowMs),
    [recipientId]: Number(existingDelivered[recipientId] || 0),
  };
  const nextRead = {
    [actor.uid]: Math.max(Number(existingRead[actor.uid] || 0), nowMs),
    [recipientId]: Number(existingRead[recipientId] || 0),
  };

  const convFields = {
    conversationId: { stringValue: conversationId },
    participantIds: {
      arrayValue: {
        values: sortedParticipants.map((uid) => ({ stringValue: uid })),
      },
    },
    initiatorId: { stringValue: readStringField(existingConvDoc, "initiatorId") || actor.uid },
    recipientId: { stringValue: readStringField(existingConvDoc, "recipientId") || recipientId },
    folderByUser: encodeStringMapField(nextFolders),
    unreadCountByUser: encodeIntMapField(nextUnread),
    lastDeliveredAtMsByUser: encodeIntMapField(nextDelivered),
    lastReadAtMsByUser: encodeIntMapField(nextRead),
    lastMessageId: { stringValue: messageId },
    lastMessageText: { stringValue: rawText },
    lastMessageSenderId: { stringValue: actor.uid },
    lastMessageAtMs: { integerValue: String(nowMs) },
    lastMessageAt: { timestampValue: nowIso },
    createdAt: { timestampValue: existingConvDoc?.fields?.createdAt?.timestampValue || nowIso },
    updatedAt: { timestampValue: nowIso },
  };
  await firestorePatchDoc(
    projectId,
    databaseId,
    convPath,
    convFields,
    Object.keys(convFields),
    accessToken,
    fetchImpl
  );

  // Dispatch push notification safely if allowed, not declined, not already read, and not deduplicated
  let pushSent = 0;
  let pushSkipped = null;
  const recipientLastReadAtMs = Number(existingRead[recipientId] || 0);
  if (policy.recipientFolder === "declined") {
    pushSkipped = "request_declined";
  } else if (recipientLastReadAtMs >= nowMs) {
    pushSkipped = "already_read";
  } else {
    const prefDoc = await firestoreGetDoc(
      projectId,
      databaseId,
      `users/${recipientId}/preferences/notifications`,
      accessToken,
      fetchImpl
    );
    if (!isPreferenceAllowed(prefDoc, "message")) {
      pushSkipped = "recipient_preferences_disabled";
    } else {
      const eventKey = `message:${recipientId}:${actor.uid}:${messageId}`;
      let deduplicated = dispatchedMessagePushKeys.has(eventKey);
      if (!deduplicated && env.DB) {
        const existingEvent = await env.DB.prepare(
          "SELECT event_key FROM dispatched_events WHERE event_key = ?"
        )
          .bind(eventKey)
          .first();
        if (existingEvent) {
          deduplicated = true;
        } else {
          const insertResult = await env.DB.prepare(
            "INSERT OR IGNORE INTO dispatched_events (event_key, event_type, actor_id, recipient_id, target_id, created_at_ms) VALUES (?, ?, ?, ?, ?, ?)"
          )
            .bind(eventKey, "message", actor.uid, recipientId, conversationId, nowMs)
            .run();
          if (insertResult?.meta?.changes === 0) {
            deduplicated = true;
          }
        }
      }
      if (deduplicated) {
        pushSkipped = "deduplicated";
      } else {
        dispatchedMessagePushKeys.add(eventKey);
        const senderUsername = readStringField(policy.senderPublicDoc, "username") || "vynoza_creator";
        const senderDisplayName = readStringField(policy.senderPublicDoc, "displayName") || `@${senderUsername}`;
        const title =
          policy.recipientFolder === "requests"
            ? `Message request from @${senderUsername}`
            : senderDisplayName;
        const delivery = await dispatchFcmToUserDevices({
          projectId,
          databaseId,
          recipientId,
          dataPayload: {
            type: "message",
            recipientId,
            actorId: actor.uid,
            actorUsername: senderUsername,
            conversationId,
            messageId,
            notificationId: `msg_${messageId}`,
            folder: policy.recipientFolder,
            title,
            body: rawText.slice(0, 180),
          },
          accessToken,
          fetchImpl,
        });
        pushSent = delivery.sentCount;
        if (delivery.noDevices) {
          pushSkipped = "no_registered_devices";
        }
      }
    }
  }

  return jsonResponse(201, {
    ok: true,
    conversationId,
    message: {
      messageId,
      conversationId,
      senderId: actor.uid,
      recipientId,
      text: rawText,
      status: "sent",
      createdAtMs: nowMs,
    },
    recipientFolder: policy.recipientFolder,
    push: {
      sent: pushSent,
      skipped: pushSkipped,
    },
  });
}

async function handleMessagesRequestRespond(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
  }

  const conversationId = typeof body?.conversationId === "string" ? body.conversationId.trim() : "";
  const action = typeof body?.action === "string" ? body.action.trim().toLowerCase() : "";
  if (!ID_REGEX.test(conversationId) || !MESSAGE_REQUEST_ACTIONS.has(action)) {
    return jsonResponse(400, { error: "Invalid conversationId or action", code: "invalid_request_action" });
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
  if (sessionCheck.errorResponse) return sessionCheck.errorResponse;

  const convPath = `conversations/${conversationId}`;
  const convDoc = await firestoreGetDoc(projectId, databaseId, convPath, accessToken, fetchImpl);
  if (!convDoc) {
    return jsonResponse(404, { error: "Conversation not found", code: "conversation_not_found" });
  }

  const participants = readStringArrayField(convDoc, "participantIds");
  if (!participants.includes(actor.uid)) {
    return jsonResponse(403, { error: "Not a participant of this conversation", code: "not_participant" });
  }
  const otherUid = participants.find((uid) => uid !== actor.uid) || "";

  const nowIso = new Date(nowMs).toISOString();
  const nextFolders = { ...readStringMapField(convDoc, "folderByUser") };
  const nextUnread = { ...readIntMapField(convDoc, "unreadCountByUser") };
  nextFolders[actor.uid] = action === "accept" ? "messages" : "declined";
  if (action !== "accept") {
    nextUnread[actor.uid] = 0;
  }

  await firestorePatchDoc(
    projectId,
    databaseId,
    convPath,
    {
      folderByUser: encodeStringMapField(nextFolders),
      unreadCountByUser: encodeIntMapField(nextUnread),
      updatedAt: { timestampValue: nowIso },
    },
    ["folderByUser", "unreadCountByUser", "updatedAt"],
    accessToken,
    fetchImpl
  );

  if (action === "block" && otherUid) {
    const otherProfile = await firestoreGetDoc(
      projectId,
      databaseId,
      `users_public/${otherUid}`,
      accessToken,
      fetchImpl
    );
    const otherUsername = readStringField(otherProfile, "username") || "vynoza_user";
    const otherDisplayName = readStringField(otherProfile, "displayName") || otherUsername;
    const blockFields = {
      blockedUserId: { stringValue: otherUid },
      blockedUsername: { stringValue: otherUsername },
      blockedDisplayName: { stringValue: otherDisplayName },
      createdAt: { timestampValue: nowIso },
    };
    const avatarUrl = readStringField(otherProfile, "avatarUrl");
    if (avatarUrl) blockFields.blockedAvatarUrl = { stringValue: avatarUrl };

    await firestorePatchDoc(
      projectId,
      databaseId,
      `users/${actor.uid}/blocked/${otherUid}`,
      blockFields,
      Object.keys(blockFields),
      accessToken,
      fetchImpl
    );

    await Promise.all([
      firestoreDeleteDoc(projectId, databaseId, `users/${actor.uid}/following/${otherUid}`, accessToken, fetchImpl),
      firestoreDeleteDoc(projectId, databaseId, `users/${otherUid}/followers/${actor.uid}`, accessToken, fetchImpl),
      firestoreDeleteDoc(projectId, databaseId, `users/${otherUid}/following/${actor.uid}`, accessToken, fetchImpl),
      firestoreDeleteDoc(projectId, databaseId, `users/${actor.uid}/followers/${otherUid}`, accessToken, fetchImpl),
    ]);
  }

  return jsonResponse(200, {
    ok: true,
    conversationId,
    action,
    folder: nextFolders[actor.uid],
  });
}

async function handleMessagesReceipt(request, env, projectId, databaseId, actor, fetchImpl, nowMs) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse(400, { error: "Malformed JSON body", code: "invalid_json" });
  }

  const conversationId = typeof body?.conversationId === "string" ? body.conversationId.trim() : "";
  const kind = typeof body?.kind === "string" ? body.kind.trim().toLowerCase() : "";
  const messageId = typeof body?.messageId === "string" ? body.messageId.trim() : "";
  if (!ID_REGEX.test(conversationId) || !MESSAGE_RECEIPT_KINDS.has(kind)) {
    return jsonResponse(400, { error: "Invalid receipt payload", code: "invalid_receipt" });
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
  if (sessionCheck.errorResponse) return sessionCheck.errorResponse;

  const convPath = `conversations/${conversationId}`;
  const convDoc = await firestoreGetDoc(projectId, databaseId, convPath, accessToken, fetchImpl);
  if (!convDoc) {
    return jsonResponse(404, { error: "Conversation not found", code: "conversation_not_found" });
  }
  const participants = readStringArrayField(convDoc, "participantIds");
  if (!participants.includes(actor.uid)) {
    return jsonResponse(403, { error: "Not a participant of this conversation", code: "not_participant" });
  }

  const nowIso = new Date(nowMs).toISOString();
  const nextDelivered = { ...readIntMapField(convDoc, "lastDeliveredAtMsByUser") };
  const nextRead = { ...readIntMapField(convDoc, "lastReadAtMsByUser") };
  const nextUnread = { ...readIntMapField(convDoc, "unreadCountByUser") };

  const requestedUpToMs =
    typeof body?.upToMs === "number" && Number.isFinite(body.upToMs) && body.upToMs > 0
      ? Math.min(Math.trunc(body.upToMs), nowMs + 60_000)
      : nowMs;

  nextDelivered[actor.uid] = Math.max(Number(nextDelivered[actor.uid] || 0), requestedUpToMs);
  const updateFields = {
    lastDeliveredAtMsByUser: encodeIntMapField(nextDelivered),
    updatedAt: { timestampValue: nowIso },
  };
  const mask = ["lastDeliveredAtMsByUser", "updatedAt"];

  if (kind === "read") {
    nextRead[actor.uid] = Math.max(Number(nextRead[actor.uid] || 0), requestedUpToMs);
    nextUnread[actor.uid] = 0;
    updateFields.lastReadAtMsByUser = encodeIntMapField(nextRead);
    updateFields.unreadCountByUser = encodeIntMapField(nextUnread);
    mask.push("lastReadAtMsByUser", "unreadCountByUser");
  }

  await firestorePatchDoc(projectId, databaseId, convPath, updateFields, mask, accessToken, fetchImpl);

  if (messageId && ID_REGEX.test(messageId)) {
    const msgPath = `${convPath}/messages/${messageId}`;
    const msgDoc = await firestoreGetDoc(projectId, databaseId, msgPath, accessToken, fetchImpl);
    if (msgDoc && readStringField(msgDoc, "recipientId") === actor.uid) {
      const msgFields =
        kind === "read"
          ? {
              status: { stringValue: "read" },
              deliveredAt: { timestampValue: msgDoc.fields?.deliveredAt?.timestampValue || nowIso },
              readAt: { timestampValue: nowIso },
            }
          : {
              status: { stringValue: readStringField(msgDoc, "status") === "read" ? "read" : "delivered" },
              deliveredAt: { timestampValue: msgDoc.fields?.deliveredAt?.timestampValue || nowIso },
            };
      await firestorePatchDoc(
        projectId,
        databaseId,
        msgPath,
        msgFields,
        Object.keys(msgFields),
        accessToken,
        fetchImpl
      );
    }
  }

  return jsonResponse(200, {
    ok: true,
    conversationId,
    kind,
    deliveredAtMs: nextDelivered[actor.uid],
    readAtMs: nextRead[actor.uid] || 0,
  });
}

export default {
  async fetch(request, env) {
    return handleRequest(request, env);
  },
};
