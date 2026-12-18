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

export function resetWorkerCachesForTest() {
  cachedJwks = { keysByKid: new Map(), expiresAtMs: 0 };
  cachedOAuthMemoryByKey = new Map();
  cachedPrivateKey = { pem: null, cryptoKey: null };
  cachedAdminSetupCompleted = new Map();
  failedAdminSetupAttemptsByIp = new Map();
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

  if (!requiresProtectedDelivery || !cloudinaryConfigured) {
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
  const signature = await buildCloudinaryUploadSignature(
    {
      folder,
      timestamp,
      type: uploadType,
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
    "/music/admin/setup/status",
    "/music/admin/setup/login",
    "/music/admin/setup/complete",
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
  return handleMediaDelete(request, env, projectId, databaseId, authResult.actor, fetchImpl, nowMs);
}

export default {
  async fetch(request, env) {
    return handleRequest(request, env);
  },
};
