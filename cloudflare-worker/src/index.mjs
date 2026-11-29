const GOOGLE_JWK_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const GOOGLE_OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;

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

function base64UrlToUint8Array(input) {
  const normalized = input.replace(/-/g, "+").replace(/_/g, "/");
  const pad = normalized.length % 4 === 0 ? "" : "=".repeat(4 - (normalized.length % 4));
  const binary = atob(normalized + pad);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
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
  const bytes = base64UrlToUint8Array(segment);
  return JSON.parse(new TextDecoder().decode(bytes));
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

  return {
    uid: payload.sub,
    email: typeof payload.email === "string" ? payload.email : null,
  };
}

function pemToPkcs8Bytes(pem) {
  const normalizedPem = pem.replace(/\\n/g, "\n");
  const stripped = normalizedPem
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  const binary = atob(stripped);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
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

  const email = env.FIREBASE_SERVICE_ACCOUNT_EMAIL;
  const privateKeyPem = env.FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY;
  if (!email || !privateKeyPem) {
    throw new Error("Service account credentials are not configured");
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

async function firestoreListDocs(projectId, databaseId, collectionPath, accessToken, fetchImpl) {
  const res = await fetchImpl(`${firestoreDocUrl(projectId, databaseId, collectionPath)}?pageSize=25`, {
    method: "GET",
    headers: { authorization: `Bearer ${accessToken}` },
  });
  if (res.status === 404) return [];
  if (!res.ok) {
    throw new Error(`Firestore LIST ${collectionPath} failed (${res.status})`);
  }
  const data = await res.json();
  return Array.isArray(data?.documents) ? data.documents : [];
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
  if (type !== "like" && type !== "comment" && type !== "follow") {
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
    if (type === "comment" && (typeof targetCommentId !== "string" || !ID_REGEX.test(targetCommentId))) {
      return "Invalid targetCommentId";
    }
  }
  return null;
}

function isPreferenceAllowed(prefDoc, type) {
  if (!prefDoc) return true;
  if (!readBoolField(prefDoc, "pushEnabled", true)) return false;
  if (type === "like") return readBoolField(prefDoc, "likesEnabled", true);
  if (type === "comment") return readBoolField(prefDoc, "commentsEnabled", true);
  if (type === "follow") return readBoolField(prefDoc, "followsEnabled", true);
  return true;
}

function isUnregisteredFcmResponse(status, textBody) {
  if (status === 404 || status === 410) return true;
  return (
    typeof textBody === "string" &&
    (textBody.includes("UNREGISTERED") || textBody.includes("Requested entity was not found"))
  );
}

export async function handleRequest(request, env, dependencies = {}) {
  const fetchImpl = dependencies.fetchImpl || fetch;
  const nowMs = dependencies.nowMs ? dependencies.nowMs() : Date.now();
  const url = new URL(request.url);

  if (request.method === "GET" && url.pathname === "/health") {
    return jsonResponse(200, { ok: true, service: "vynoza-push-worker" });
  }

  if (request.method !== "POST" || url.pathname !== "/notify") {
    return jsonResponse(404, { error: "Not found" });
  }

  const projectId = env.FIREBASE_PROJECT_ID;
  const databaseId = env.FIRESTORE_DATABASE_ID;
  if (!projectId || !databaseId) {
    return jsonResponse(500, { error: "Firebase project configuration missing" });
  }

  const authHeader = request.headers.get("authorization") || "";
  const bearerMatch = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
  if (!bearerMatch) {
    return jsonResponse(401, { error: "Missing Authorization Bearer token" });
  }

  let actor;
  try {
    actor = await verifyFirebaseIdToken(bearerMatch[1].trim(), projectId, fetchImpl, nowMs);
  } catch (err) {
    return jsonResponse(401, { error: err?.message || "Unauthorized" });
  }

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

  // Verify the notification record + canonical social record directly in Firestore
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
  } else if (type === "comment") {
    if (notifTargetVideoId !== targetVideoId || notifTargetCommentId !== targetCommentId) {
      return jsonResponse(403, { error: "Notification target mismatch" });
    }
  } else if (type === "follow") {
    if (notifTargetVideoId !== null || notifTargetCommentId !== null) {
      return jsonResponse(403, { error: "Notification target mismatch" });
    }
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

  // Check recipient notification preferences before sending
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

  // Duplicate & cooldown protection in Cloudflare D1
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

  const tokenDocs = await firestoreListDocs(
    projectId,
    databaseId,
    `users/${recipientId}/fcm_tokens`,
    accessToken,
    fetchImpl
  );
  if (tokenDocs.length === 0) {
    return jsonResponse(200, { sent: 0, skipped: "no_registered_devices" });
  }

  const actorUsername = readStringField(notifDoc, "actorUsername") || "vynoza_creator";
  const notifBody =
    readStringField(notifDoc, "message") ||
    (type === "like"
      ? `@${actorUsername} liked your video`
      : type === "comment"
      ? `@${actorUsername} commented on your video`
      : `@${actorUsername} started following you`);

  const title =
    type === "like"
      ? "New Like"
      : type === "comment"
      ? "New Comment"
      : "New Follower";

  const fcmUrl = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/messages:send`;
  let sentCount = 0;
  let staleCleanedCount = 0;
  let transientFailures = 0;

  for (const tokenDoc of tokenDocs) {
    const fcmToken = readStringField(tokenDoc, "token");
    if (!fcmToken) continue;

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

  // If every active device failed transiently, release D1 dedupe claim so WorkManager retries can deliver
  if (sentCount === 0 && transientFailures > 0) {
    if (env.DB && claimedEvent) {
      await env.DB.prepare("DELETE FROM dispatched_events WHERE event_key = ?").bind(eventKey).run();
    }
    return jsonResponse(502, {
      error: "Transient FCM delivery failure",
      transientFailures,
    });
  }

  if (sentCount > 0 && env.DB && (type === "like" || type === "follow")) {
    await env.DB.prepare(
      "INSERT INTO activity_cooldowns (cooldown_key, last_sent_at_ms) VALUES (?, ?) " +
        "ON CONFLICT(cooldown_key) DO UPDATE SET last_sent_at_ms = excluded.last_sent_at_ms"
    )
      .bind(cooldownKey, nowMs)
      .run();
  }

  return jsonResponse(200, {
    sent: sentCount,
    staleCleaned: staleCleanedCount,
  });
}

export default {
  async fetch(request, env) {
    return handleRequest(request, env);
  },
};
