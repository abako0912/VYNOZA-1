import assert from "node:assert/strict";
import { test } from "node:test";
import {
  buildCloudinaryUploadSignature,
  decodeBase64UrlToBytes,
  handleRequest,
  pemToPkcs8Bytes,
  resetWorkerCachesForTest,
  resolveCloudinaryConfig,
  verifyFirebaseIdToken,
} from "../src/index.mjs";

const PROJECT_ID = "gen-lang-client-0304923032";
const DATABASE_ID = "ai-studio-android-vynoza-949a66ed-fd5d-471c-842b-9e4334b3819d";

function uint8ToB64Url(bytes) {
  return Buffer.from(bytes)
    .toString("base64")
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "");
}

function createInMemoryD1() {
  const oauth = new Map();
  const dispatched = new Map();
  const cooldowns = new Map();

  return {
    prepare(sql) {
      return {
        bind(...args) {
          return {
            async first() {
              if (sql.includes("FROM oauth_cache")) {
                return oauth.get(args[0]) || null;
              }
              if (sql.includes("FROM dispatched_events")) {
                return dispatched.get(args[0]) || null;
              }
              if (sql.includes("FROM activity_cooldowns")) {
                return cooldowns.get(args[0]) || null;
              }
              return null;
            },
            async run() {
              if (sql.includes("INTO oauth_cache")) {
                oauth.set(args[0], { cache_key: args[0], access_token: args[1], expires_at_ms: args[2] });
                return { meta: { changes: 1 } };
              }
              if (sql.includes("INSERT OR IGNORE INTO dispatched_events")) {
                if (dispatched.has(args[0])) return { meta: { changes: 0 } };
                dispatched.set(args[0], {
                  event_key: args[0],
                  event_type: args[1],
                  actor_id: args[2],
                  recipient_id: args[3],
                  target_id: args[4],
                  created_at_ms: args[5],
                });
                return { meta: { changes: 1 } };
              }
              if (sql.includes("DELETE FROM dispatched_events")) {
                const deleted = dispatched.delete(args[0]);
                return { meta: { changes: deleted ? 1 : 0 } };
              }
              if (sql.includes("INTO activity_cooldowns")) {
                cooldowns.set(args[0], { cooldown_key: args[0], last_sent_at_ms: args[1] });
                return { meta: { changes: 1 } };
              }
              return { meta: { changes: 0 } };
            },
          };
        },
      };
    },
  };
}

async function generateRsaTestFixtures() {
  const firebaseKeyPair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  );
  const firebasePublicJwk = await crypto.subtle.exportKey("jwk", firebaseKeyPair.publicKey);
  firebasePublicJwk.kid = "test_kid_1";

  const saKeyPair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  );
  const pkcs8 = Buffer.from(await crypto.subtle.exportKey("pkcs8", saKeyPair.privateKey)).toString("base64");
  const pem = `-----BEGIN PRIVATE KEY-----\n${pkcs8.match(/.{1,64}/g).join("\n")}\n-----END PRIVATE KEY-----`;

  return {
    firebasePrivateKey: firebaseKeyPair.privateKey,
    firebasePublicJwk,
    saPem: pem,
    saPublicKey: saKeyPair.publicKey,
  };
}

async function signFirebaseJwt(privateKey, uid, nowSec, ttlSec = 3600, authTimeSec = nowSec - 10) {
  const header = uint8ToB64Url(Buffer.from(JSON.stringify({ alg: "RS256", kid: "test_kid_1" })));
  const payload = uint8ToB64Url(
    Buffer.from(
      JSON.stringify({
        aud: PROJECT_ID,
        iss: `https://securetoken.google.com/${PROJECT_ID}`,
        sub: uid,
        auth_time: authTimeSec,
        iat: nowSec - 10,
        exp: nowSec + ttlSec,
      })
    )
  );
  const sig = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    privateKey,
    new TextEncoder().encode(`${header}.${payload}`)
  );
  return `${header}.${payload}.${uint8ToB64Url(new Uint8Array(sig))}`;
}

test("Worker verifies Firebase ID token, checks canonical Firestore docs, deduplicates retries, enforces cooldown, and cleans UNREGISTERED tokens", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const db = createInMemoryD1();
  let nowMs = 1_700_000_000_000;
  const fcmSentPayloads = [];
  const deletedTokenDocs = [];
  let prefOverrides = null;
  let fcmTokens = [
    {
      name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/alice/fcm_tokens/inst_1`,
      fields: { token: { stringValue: "valid_fcm_token_1234567890" } },
    },
    {
      name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/alice/fcm_tokens/inst_stale`,
      fields: { token: { stringValue: "stale_fcm_token_1234567890" } },
    },
  ];

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), {
        status: 200,
        headers: { "cache-control": "public, max-age=3600" },
      });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_access_token_1", expires_in: 3600 }), {
        status: 200,
      });
    }
    if (target.includes("/documents/users/alice/notifications/notif_like_1")) {
      return new Response(
        JSON.stringify({
          fields: {
            recipientId: { stringValue: "alice" },
            actorId: { stringValue: "bob" },
            actorUsername: { stringValue: "bob_v" },
            type: { stringValue: "like" },
            targetVideoId: { stringValue: "vid_1" },
            message: { stringValue: "@bob_v liked your video" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/users/alice/notifications/notif_like_2")) {
      return new Response(
        JSON.stringify({
          fields: {
            recipientId: { stringValue: "alice" },
            actorId: { stringValue: "bob" },
            actorUsername: { stringValue: "bob_v" },
            type: { stringValue: "like" },
            targetVideoId: { stringValue: "vid_1" },
            message: { stringValue: "@bob_v liked your video" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/users/alice/notifications/notif_cmt_1")) {
      return new Response(
        JSON.stringify({
          fields: {
            recipientId: { stringValue: "alice" },
            actorId: { stringValue: "bob" },
            actorUsername: { stringValue: "bob_v" },
            type: { stringValue: "comment" },
            targetVideoId: { stringValue: "vid_1" },
            targetCommentId: { stringValue: "cmt_1" },
            message: { stringValue: "@bob_v commented: Nice clip!" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/users/alice/notifications/notif_follow_1")) {
      return new Response(
        JSON.stringify({
          fields: {
            recipientId: { stringValue: "alice" },
            actorId: { stringValue: "bob" },
            actorUsername: { stringValue: "bob_v" },
            type: { stringValue: "follow" },
            message: { stringValue: "@bob_v started following you" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/alice/followers/bob")) {
      return new Response(
        JSON.stringify({
          fields: { followerId: { stringValue: "bob" }, targetUserId: { stringValue: "alice" } },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/videos/vid_1/likes/bob")) {
      return new Response(
        JSON.stringify({
          fields: { userId: { stringValue: "bob" }, videoId: { stringValue: "vid_1" } },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/videos/vid_1/comments/cmt_1")) {
      return new Response(
        JSON.stringify({
          fields: { authorId: { stringValue: "bob" }, videoId: { stringValue: "vid_1" } },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/bob/sessions/inst_bob_1")) {
      const authSec = Math.floor(1_700_000_000_000 / 1000) - 10;
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_bob_1" },
            userId: { stringValue: "bob" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(1_700_000_000_000).toISOString() },
            lastActiveAt: { timestampValue: new Date(1_700_000_000_000).toISOString() },
            expiresAt: { timestampValue: new Date(1_700_000_000_000 + 30 * 86400 * 1000).toISOString() },
            authTimeSec: { integerValue: String(authSec) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/videos/vid_1")) {
      return new Response(
        JSON.stringify({
          fields: {
            authorId: { stringValue: "alice" },
            visibility: { stringValue: "public" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/alice/preferences/notifications")) {
      if (!prefOverrides) return new Response("Not found", { status: 404 });
      return new Response(JSON.stringify({ fields: prefOverrides }), { status: 200 });
    }
    if (target.includes("/documents/users/alice/fcm_tokens?") && init.method === "GET") {
      return new Response(JSON.stringify({ documents: fcmTokens }), { status: 200 });
    }
    if (target.includes("/documents/users/alice/fcm_tokens/") && init.method === "DELETE") {
      deletedTokenDocs.push(target);
      fcmTokens = fcmTokens.filter((doc) => !target.endsWith(doc.name));
      return new Response("", { status: 200 });
    }
    if (target.includes("/messages:send")) {
      const payload = JSON.parse(init.body);
      if (payload.message.token.startsWith("stale_")) {
        return new Response(
          JSON.stringify({ error: { status: "NOT_FOUND", message: "UNREGISTERED" } }),
          { status: 404 }
        );
      }
      fcmSentPayloads.push(payload.message);
      return new Response(JSON.stringify({ name: "projects/test/messages/1" }), { status: 200 });
    }
    return new Response("Not found", { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    COOLDOWN_SECONDS: "600",
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
    DB: db,
  };

  const bobJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "bob", Math.floor(nowMs / 1000));

  // 1. Missing auth is rejected
  const unauthRes = await handleRequest(
    new Request("https://worker.test/notify", { method: "POST", body: "{}" }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(unauthRes.status, 401);

  const bobHeaders = {
    authorization: `Bearer ${bobJwt}`,
    "x-vynoza-installation-id": "inst_bob_1",
    "content-type": "application/json",
  };

  // 2. Valid like dispatch sends 1 FCM push and deletes 1 UNREGISTERED stale token
  const likeRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: bobHeaders,
      body: JSON.stringify({
        notificationId: "notif_like_1",
        type: "like",
        recipientId: "alice",
        targetVideoId: "vid_1",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(likeRes.status, 200);
  const likeBody = await likeRes.json();
  assert.equal(likeBody.sent, 1);
  assert.equal(likeBody.staleCleaned, 1);
  assert.equal(fcmSentPayloads.length, 1);
  assert.equal(fcmSentPayloads[0].data.targetVideoId, "vid_1");
  assert.equal(deletedTokenDocs.length, 1);

  // 3. WorkManager retry of exact same notificationId is idempotently deduplicated
  const retryRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: bobHeaders,
      body: JSON.stringify({
        notificationId: "notif_like_1",
        type: "like",
        recipientId: "alice",
        targetVideoId: "vid_1",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  const retryBody = await retryRes.json();
  assert.equal(retryBody.deduplicated, true);
  assert.equal(fcmSentPayloads.length, 1);

  // 4. Rapid unlike -> re-like within 10-minute cooldown is suppressed, then allowed after cooldown expires
  nowMs += 60_000;
  const cooldownRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: bobHeaders,
      body: JSON.stringify({
        notificationId: "notif_like_2",
        type: "like",
        recipientId: "alice",
        targetVideoId: "vid_1",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal((await cooldownRes.json()).skipped, "cooldown_active");
  assert.equal(fcmSentPayloads.length, 1);

  // Distinct comment on the same video is NOT blocked by like cooldown and sends with targetCommentId
  const cmtRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: bobHeaders,
      body: JSON.stringify({
        notificationId: "notif_cmt_1",
        type: "comment",
        recipientId: "alice",
        targetVideoId: "vid_1",
        targetCommentId: "cmt_1",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal((await cmtRes.json()).sent, 1);
  assert.equal(fcmSentPayloads.length, 2);
  assert.equal(fcmSentPayloads[1].data.targetCommentId, "cmt_1");

  // 5. Recipient preference opt-out suppresses push
  prefOverrides = {
    pushEnabled: { booleanValue: true },
    likesEnabled: { booleanValue: false },
    commentsEnabled: { booleanValue: true },
    followsEnabled: { booleanValue: true },
  };
  nowMs += 700_000;
  const prefSkipRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: bobHeaders,
      body: JSON.stringify({
        notificationId: "notif_like_2",
        type: "like",
        recipientId: "alice",
        targetVideoId: "vid_1",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(prefSkipRes.status, 200);
  assert.equal((await prefSkipRes.json()).skipped, "recipient_preferences_disabled");

  // 6. Follow notification works when enabled in preferences
  prefOverrides = null;
  const followRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: bobHeaders,
      body: JSON.stringify({
        notificationId: "notif_follow_1",
        type: "follow",
        recipientId: "alice",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(followRes.status, 200);
  assert.equal((await followRes.json()).sent, 1);
  assert.equal(fcmSentPayloads.length, 3);
  assert.equal(fcmSentPayloads[2].data.type, "follow");

  // 7. Expired Firebase ID token is rejected with 401
  const expiredJwt = await signFirebaseJwt(
    fixtures.firebasePrivateKey,
    "bob",
    Math.floor(nowMs / 1000) - 500,
    60
  );
  const expiredRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: {
        authorization: `Bearer ${expiredJwt}`,
        "x-vynoza-installation-id": "inst_bob_1",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        notificationId: "notif_follow_1",
        type: "follow",
        recipientId: "alice",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(expiredRes.status, 401);

  // 8. Mismatched targetVideoId or targetCommentId vs notification doc is rejected with 403 before FCM
  const videoMismatchRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: bobHeaders,
      body: JSON.stringify({
        notificationId: "notif_like_1",
        type: "like",
        recipientId: "alice",
        targetVideoId: "vid_other",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(videoMismatchRes.status, 403);
  assert.equal(fcmSentPayloads.length, 3);

  const commentMismatchRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: bobHeaders,
      body: JSON.stringify({
        notificationId: "notif_cmt_1",
        type: "comment",
        recipientId: "alice",
        targetVideoId: "vid_1",
        targetCommentId: "cmt_other",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(commentMismatchRes.status, 403);
  assert.equal(fcmSentPayloads.length, 3);
});

test("Worker handles reply/mention pushes, blocked check, device login security alert, session revocation, and Cloudinary destroy verification", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const db = createInMemoryD1();
  const nowMs = 1_700_005_000_000;
  const fcmSentPayloads = [];
  const patchedDocs = [];
  const deletedPaths = [];
  const cloudinaryCalls = [];
  let sessionExists = false;

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), {
        status: 200,
        headers: { "cache-control": "public, max-age=3600" },
      });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_access_token_2", expires_in: 3600 }), { status: 200 });
    }
    if (target.includes("/documents/users/alice/blocked/")) {
      return new Response("Not found", { status: 404 });
    }
    if (target.includes("/documents/users/bob/blocked/") || target.includes("/documents/users/cara/blocked/")) {
      return new Response("Not found", { status: 404 });
    }
    if (target.includes("/documents/users/alice/notifications/notif_reply_1")) {
      return new Response(
        JSON.stringify({
          fields: {
            recipientId: { stringValue: "alice" },
            actorId: { stringValue: "bob" },
            actorUsername: { stringValue: "bob_v" },
            type: { stringValue: "reply" },
            targetVideoId: { stringValue: "vid_1" },
            targetCommentId: { stringValue: "cmt_reply_1" },
            message: { stringValue: "@bob_v replied to your comment" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/videos/vid_1/comments/cmt_reply_1")) {
      return new Response(
        JSON.stringify({
          fields: {
            authorId: { stringValue: "bob" },
            replyToUserId: { stringValue: "alice" },
            videoId: { stringValue: "vid_1" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/users/alice/preferences/notifications")) {
      // Even when pushEnabled is false, security_alert must still deliver!
      return new Response(
        JSON.stringify({
          fields: {
            pushEnabled: { booleanValue: false },
            likesEnabled: { booleanValue: false },
            commentsEnabled: { booleanValue: false },
            repliesEnabled: { booleanValue: false },
            followsEnabled: { booleanValue: false },
            mentionsEnabled: { booleanValue: false },
            announcementsEnabled: { booleanValue: false },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/users/alice/sessions?")) {
      return new Response(JSON.stringify({ documents: [] }), { status: 200 });
    }
    if (target.endsWith("/documents/users/alice/sessions/inst_alice_active")) {
      const authSec = Math.floor(nowMs / 1000) - 10;
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_alice_active" },
            userId: { stringValue: "alice" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs).toISOString() },
            lastActiveAt: { timestampValue: new Date(nowMs).toISOString() },
            expiresAt: { timestampValue: new Date(nowMs + 30 * 86400 * 1000).toISOString() },
            authTimeSec: { integerValue: String(authSec) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/bob/sessions/inst_bob_1")) {
      const authSec = Math.floor(nowMs / 1000) - 10;
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_bob_1" },
            userId: { stringValue: "bob" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs).toISOString() },
            lastActiveAt: { timestampValue: new Date(nowMs).toISOString() },
            expiresAt: { timestampValue: new Date(nowMs + 30 * 86400 * 1000).toISOString() },
            authTimeSec: { integerValue: String(authSec) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/videos/vid_1")) {
      return new Response(
        JSON.stringify({
          fields: {
            authorId: { stringValue: "alice" },
            visibility: { stringValue: "public" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/users/alice/sessions/inst_pixel_9")) {
      if (init.method === "PATCH") {
        sessionExists = true;
        patchedDocs.push({ url: target, body: JSON.parse(init.body) });
        return new Response(JSON.stringify({ name: target }), { status: 200 });
      }
      if (!sessionExists) return new Response("Not found", { status: 404 });
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_pixel_9" },
            userId: { stringValue: "alice" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs).toISOString() },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/users/alice/notifications/sec_") && init.method === "PATCH") {
      patchedDocs.push({ url: target, body: JSON.parse(init.body) });
      return new Response(JSON.stringify({ name: target }), { status: 200 });
    }
    if (target.includes("/documents/users/alice/fcm_tokens?") && init.method === "GET") {
      return new Response(
        JSON.stringify({
          documents: [
            {
              name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/alice/fcm_tokens/inst_1`,
              fields: { token: { stringValue: "alice_active_fcm_token_123456" } },
            },
          ],
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/users/alice/fcm_tokens/inst_pixel_9") && init.method === "DELETE") {
      deletedPaths.push(target);
      return new Response("", { status: 200 });
    }
    if (target.includes("/documents/videos/vid_owner_1")) {
      return new Response(
        JSON.stringify({
          fields: {
            authorId: { stringValue: "alice" },
            storagePath: { stringValue: "vynoza/videos/alice_clip_1" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/messages:send")) {
      const payload = JSON.parse(init.body);
      fcmSentPayloads.push(payload.message);
      return new Response(JSON.stringify({ name: "projects/test/messages/sec" }), { status: 200 });
    }
    if (target.startsWith("https://api.cloudinary.com/v1_1/idkq3e9l/video/destroy")) {
      cloudinaryCalls.push(String(init.body));
      return new Response(JSON.stringify({ result: "ok" }), { status: 200 });
    }
    return new Response("Not found", { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
    CLOUDINARY_CLOUD_NAME: "idkq3e9l",
    CLOUDINARY_API_KEY: "test_cloud_key",
    CLOUDINARY_API_SECRET: "test_cloud_secret",
    DB: db,
  };

  const aliceJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "alice", Math.floor(nowMs / 1000));
  const bobJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "bob", Math.floor(nowMs / 1000));

  // 1. New device session login triggers mandatory security alert push EVEN when pushEnabled=false, without storing raw IP
  const loginReq = new Request("https://worker.test/session/login", {
    method: "POST",
    headers: {
      authorization: `Bearer ${aliceJwt}`,
      "x-vynoza-installation-id": "inst_pixel_9",
      "content-type": "application/json",
      "cf-connecting-ip": "203.0.113.99",
    },
    body: JSON.stringify({
      installationId: "inst_pixel_9",
      deviceName: "Google Pixel 9",
      appVersion: "1.0.10",
    }),
  });
  loginReq.cf = { city: "Lagos", region: "Lagos", country: "NG" };
  const loginRes = await handleRequest(loginReq, env, { fetchImpl: mockFetch, nowMs: () => nowMs });
  assert.equal(loginRes.status, 200);
  const loginBody = await loginRes.json();
  assert.equal(loginBody.isNewDeviceAlert, true);
  assert.equal(loginBody.approximateLocation, "Lagos, Lagos, NG");
  assert.equal(loginBody.sent, 1);
  assert.equal(fcmSentPayloads[0].data.type, "security_alert");
  assert.equal(JSON.stringify(patchedDocs).includes("203.0.113.99"), false);

  // 2. Subsequent resume on the same active session updates heartbeat without firing another security alert
  const resumeReq = new Request("https://worker.test/session/login", {
    method: "POST",
    headers: {
      authorization: `Bearer ${aliceJwt}`,
      "x-vynoza-installation-id": "inst_pixel_9",
      "content-type": "application/json",
    },
    body: JSON.stringify({
      installationId: "inst_pixel_9",
      deviceName: "Google Pixel 9",
      appVersion: "1.0.10",
    }),
  });
  const resumeRes = await handleRequest(resumeReq, env, { fetchImpl: mockFetch, nowMs: () => nowMs });
  assert.equal((await resumeRes.json()).isNewDeviceAlert, false);

  // 3. Session revoke from active session marks target session revoked=true and deletes its FCM token
  const revokeRes = await handleRequest(
    new Request("https://worker.test/session/revoke", {
      method: "POST",
      headers: {
        authorization: `Bearer ${aliceJwt}`,
        "x-vynoza-installation-id": "inst_alice_active",
        "content-type": "application/json",
      },
      body: JSON.stringify({ targetInstallationId: "inst_pixel_9" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(revokeRes.status, 200);
  assert.equal(deletedPaths.length, 1);

  // 4. Reply notification respects recipient preferences (skipped because repliesEnabled=false)
  const replyRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob_1",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        notificationId: "notif_reply_1",
        type: "reply",
        recipientId: "alice",
        targetVideoId: "vid_1",
        targetCommentId: "cmt_reply_1",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal((await replyRes.json()).skipped, "recipient_preferences_disabled");

  // 5. Bob CANNOT delete Alice's Cloudinary video media; Alice CAN from her active session
  const bobDeleteRes = await handleRequest(
    new Request("https://worker.test/media/delete", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob_1",
        "content-type": "application/json",
      },
      body: JSON.stringify({ videoId: "vid_owner_1", publicId: "vynoza/videos/alice_clip_1" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(bobDeleteRes.status, 403);
  assert.equal(cloudinaryCalls.length, 0);

  const aliceDeleteRes = await handleRequest(
    new Request("https://worker.test/media/delete", {
      method: "POST",
      headers: {
        authorization: `Bearer ${aliceJwt}`,
        "x-vynoza-installation-id": "inst_alice_active",
        "content-type": "application/json",
      },
      body: JSON.stringify({ videoId: "vid_owner_1", publicId: "vynoza/videos/alice_clip_1" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(aliceDeleteRes.status, 200);
  assert.equal((await aliceDeleteRes.json()).deleted, true);
  assert.equal(cloudinaryCalls.length, 1);
});

test("Worker P0 Security Remediation: mention verification, private visibility, and device session revocation/expiration", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const db = createInMemoryD1();
  let nowMs = 1_700_010_000_000;
  const baseNowSec = Math.floor(nowMs / 1000);
  const fcmSentPayloads = [];

  const sessions = new Map([
    [
      "alice:inst_active",
      {
        fields: {
          installationId: { stringValue: "inst_active" },
          userId: { stringValue: "alice" },
          revoked: { booleanValue: false },
          expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
          authTimeSec: { integerValue: String(baseNowSec - 10) },
        },
      },
    ],
    [
      "alice:inst_revoked",
      {
        fields: {
          installationId: { stringValue: "inst_revoked" },
          userId: { stringValue: "alice" },
          revoked: { booleanValue: true },
          expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
          authTimeSec: { integerValue: String(baseNowSec - 50) },
        },
      },
    ],
    [
      "alice:inst_expired",
      {
        fields: {
          installationId: { stringValue: "inst_expired" },
          userId: { stringValue: "alice" },
          revoked: { booleanValue: false },
          expiresAt: { timestampValue: new Date(nowMs - 1000).toISOString() },
          authTimeSec: { integerValue: String(baseNowSec - 100) },
        },
      },
    ],
    [
      "bob:inst_bob",
      {
        fields: {
          installationId: { stringValue: "inst_bob" },
          userId: { stringValue: "bob" },
          revoked: { booleanValue: false },
          expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
          authTimeSec: { integerValue: String(baseNowSec - 10) },
        },
      },
    ],
  ]);

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), { status: 200 });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_token_p0", expires_in: 3600 }), { status: 200 });
    }
    if (target.includes("/documents/users/alice/sessions?")) {
      const docs = [];
      for (const [key, doc] of sessions.entries()) {
        if (key.startsWith("alice:")) docs.push(doc);
      }
      return new Response(JSON.stringify({ documents: docs }), { status: 200 });
    }
    const sessionMatch = /\/documents\/users\/([^/]+)\/sessions\/([^/?]+)(?:\?|$)/.exec(target);
    if (sessionMatch) {
      const key = `${sessionMatch[1]}:${sessionMatch[2]}`;
      if (init.method === "PATCH") {
        const parsed = JSON.parse(init.body);
        sessions.set(key, { fields: { ...(sessions.get(key)?.fields || {}), ...(parsed.fields || {}) } });
        return new Response(JSON.stringify({ name: target }), { status: 200 });
      }
      const found = sessions.get(key);
      return found ? new Response(JSON.stringify(found), { status: 200 }) : new Response("Not found", { status: 404 });
    }
    if (target.includes("/blocked/")) {
      return new Response("Not found", { status: 404 });
    }
    if (target.endsWith("/documents/users_public/cara")) {
      return new Response(JSON.stringify({ fields: { username: { stringValue: "cara.k" }, privateAccount: { booleanValue: true } } }), { status: 200 });
    }
    if (target.endsWith("/documents/users_public/alice")) {
      return new Response(JSON.stringify({ fields: { username: { stringValue: "alice_v" }, privateAccount: { booleanValue: false } } }), { status: 200 });
    }
    if (target.endsWith("/documents/users_public/dave")) {
      return new Response(JSON.stringify({ fields: { username: { stringValue: "dave_m" }, privateAccount: { booleanValue: true } } }), { status: 200 });
    }
    if (target.endsWith("/documents/users/dave/followers/cara")) {
      return new Response("Not found", { status: 404 });
    }
    if (target.endsWith("/documents/users/dave/followers/alice")) {
      return new Response(JSON.stringify({ fields: { followerId: { stringValue: "alice" } } }), { status: 200 });
    }
    if (target.endsWith("/documents/videos/vid_privacct")) {
      return new Response(JSON.stringify({ fields: { authorId: { stringValue: "dave" }, visibility: { stringValue: "public" }, storagePath: { stringValue: "p/1" } } }), { status: 200 });
    }
    if (target.endsWith("/documents/videos/vid_public")) {
      return new Response(JSON.stringify({ fields: { authorId: { stringValue: "alice" }, visibility: { stringValue: "public" }, storagePath: { stringValue: "p/2" } } }), { status: 200 });
    }
    if (target.endsWith("/documents/videos/vid_public/comments/cmt_good")) {
      return new Response(
        JSON.stringify({
          fields: {
            authorId: { stringValue: "bob" },
            videoId: { stringValue: "vid_public" },
            text: { stringValue: "Hey @CARA.K check this out" },
            mentionedUserIds: { arrayValue: { values: [{ stringValue: "cara" }] } },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/videos/vid_public/comments/cmt_no_id")) {
      return new Response(
        JSON.stringify({
          fields: {
            authorId: { stringValue: "bob" },
            videoId: { stringValue: "vid_public" },
            text: { stringValue: "Hey @cara.k check this out" },
            mentionedUserIds: { arrayValue: { values: [] } },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/videos/vid_public/comments/cmt_no_token")) {
      return new Response(
        JSON.stringify({
          fields: {
            authorId: { stringValue: "bob" },
            videoId: { stringValue: "vid_public" },
            text: { stringValue: "Hey @caraXk spoof dot" },
            mentionedUserIds: { arrayValue: { values: [{ stringValue: "cara" }] } },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/videos/vid_privacct/comments/cmt_unauth_view")) {
      return new Response(
        JSON.stringify({
          fields: {
            authorId: { stringValue: "bob" },
            videoId: { stringValue: "vid_privacct" },
            text: { stringValue: "Hi @cara.k" },
            mentionedUserIds: { arrayValue: { values: [{ stringValue: "cara" }] } },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/notifications/mention_cmt_good") || target.includes("/notifications/forged_id")) {
      return new Response(
        JSON.stringify({
          fields: {
            recipientId: { stringValue: "cara" },
            actorId: { stringValue: "bob" },
            actorUsername: { stringValue: "bob_v" },
            type: { stringValue: "mention" },
            targetVideoId: { stringValue: "vid_public" },
            targetCommentId: { stringValue: "cmt_good" },
            message: { stringValue: "@bob_v mentioned you" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/notifications/mention_cmt_no_id")) {
      return new Response(
        JSON.stringify({
          fields: {
            recipientId: { stringValue: "cara" },
            actorId: { stringValue: "bob" },
            actorUsername: { stringValue: "bob_v" },
            type: { stringValue: "mention" },
            targetVideoId: { stringValue: "vid_public" },
            targetCommentId: { stringValue: "cmt_no_id" },
            message: { stringValue: "@bob_v mentioned you" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/notifications/mention_cmt_no_token")) {
      return new Response(
        JSON.stringify({
          fields: {
            recipientId: { stringValue: "cara" },
            actorId: { stringValue: "bob" },
            actorUsername: { stringValue: "bob_v" },
            type: { stringValue: "mention" },
            targetVideoId: { stringValue: "vid_public" },
            targetCommentId: { stringValue: "cmt_no_token" },
            message: { stringValue: "@bob_v mentioned you" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/notifications/mention_cmt_unauth_view")) {
      return new Response(
        JSON.stringify({
          fields: {
            recipientId: { stringValue: "cara" },
            actorId: { stringValue: "bob" },
            actorUsername: { stringValue: "bob_v" },
            type: { stringValue: "mention" },
            targetVideoId: { stringValue: "vid_privacct" },
            targetCommentId: { stringValue: "cmt_unauth_view" },
            message: { stringValue: "@bob_v mentioned you" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/notifications/") && init.method === "PATCH") {
      return new Response(JSON.stringify({ name: target }), { status: 200 });
    }
    if (target.endsWith("/preferences/notifications")) {
      return new Response("Not found", { status: 404 });
    }
    if (target.includes("/fcm_tokens?") && init.method === "GET") {
      return new Response(
        JSON.stringify({ documents: [{ name: "n/1", fields: { token: { stringValue: "cara_fcm_tok_1234567890" } } }] }),
        { status: 200 }
      );
    }
    if (target.includes("/messages:send")) {
      fcmSentPayloads.push(JSON.parse(init.body).message);
      return new Response(JSON.stringify({ name: "msg/1" }), { status: 200 });
    }
    return new Response("Not found", { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
    DB: db,
  };

  const aliceActiveJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "alice", baseNowSec, 3600, baseNowSec - 10);
  const aliceRevokedJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "alice", baseNowSec, 3600, baseNowSec - 50);
  const aliceFreshReauthJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "alice", baseNowSec, 3600, baseNowSec);
  const bobJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "bob", baseNowSec, 3600, baseNowSec - 10);

  // FIX 2a: Revoked device CANNOT un-revoke via /session/login
  const revokedLoginRes = await handleRequest(
    new Request("https://worker.test/session/login", {
      method: "POST",
      headers: {
        authorization: `Bearer ${aliceRevokedJwt}`,
        "x-vynoza-installation-id": "inst_revoked",
        "content-type": "application/json",
      },
      body: JSON.stringify({ installationId: "inst_revoked", deviceName: "Old Phone", appVersion: "1.0.10" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(revokedLoginRes.status, 403);
  assert.equal((await revokedLoginRes.json()).code, "session_revoked");
  assert.equal(sessions.get("alice:inst_revoked").fields.revoked.booleanValue, true);

  // FIX 2b: Revoked device CANNOT spoof a new installationId using the revoked auth_time
  const spoofNewInstRes = await handleRequest(
    new Request("https://worker.test/session/login", {
      method: "POST",
      headers: { authorization: `Bearer ${aliceRevokedJwt}`, "content-type": "application/json" },
      body: JSON.stringify({ installationId: "inst_spoof_new", deviceName: "Spoof", appVersion: "1.0.10" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(spoofNewInstRes.status, 403);
  assert.equal((await spoofNewInstRes.json()).code, "session_revoked");

  // FIX 2c: Fresh reauth login with a new rotated installationId SUCCEEDS without unlocking inst_revoked
  const freshLoginRes = await handleRequest(
    new Request("https://worker.test/session/login", {
      method: "POST",
      headers: { authorization: `Bearer ${aliceFreshReauthJwt}`, "content-type": "application/json" },
      body: JSON.stringify({ installationId: "inst_fresh_rotated", deviceName: "Pixel New", appVersion: "1.0.10" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(freshLoginRes.status, 200);
  assert.equal(sessions.get("alice:inst_revoked").fields.revoked.booleanValue, true);

  // FIX 2d: Revoked & expired sessions CANNOT call /notify, /media/delete, or /session/revoke
  for (const [instId, expectedCode] of [
    ["inst_revoked", "session_revoked"],
    ["inst_expired", "session_expired"],
  ]) {
    const res = await handleRequest(
      new Request("https://worker.test/media/delete", {
        method: "POST",
        headers: {
          authorization: `Bearer ${aliceRevokedJwt}`,
          "x-vynoza-installation-id": instId,
          "content-type": "application/json",
        },
        body: JSON.stringify({ videoId: "vid_public", publicId: "p/2" }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(res.status, 403);
    assert.equal((await res.json()).code, expectedCode);
  }

  // FIX 2e: Active session CANNOT revoke itself
  const selfRevokeRes = await handleRequest(
    new Request("https://worker.test/session/revoke", {
      method: "POST",
      headers: {
        authorization: `Bearer ${aliceActiveJwt}`,
        "x-vynoza-installation-id": "inst_active",
        "content-type": "application/json",
      },
      body: JSON.stringify({ targetInstallationId: "inst_active" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(selfRevokeRes.status, 400);
  assert.equal((await selfRevokeRes.json()).code, "cannot_revoke_current_session");

  // FIX 1: Forged / unauthorized mention pushes are rejected; genuine mention succeeds once
  const badMentionPayloads = [
    { notificationId: "forged_id", targetVideoId: "vid_public", targetCommentId: "cmt_good" },
    { notificationId: "mention_cmt_no_id", targetVideoId: "vid_public", targetCommentId: "cmt_no_id" },
    { notificationId: "mention_cmt_no_token", targetVideoId: "vid_public", targetCommentId: "cmt_no_token" },
    { notificationId: "mention_cmt_unauth_view", targetVideoId: "vid_privacct", targetCommentId: "cmt_unauth_view" },
  ];
  for (const p of badMentionPayloads) {
    const res = await handleRequest(
      new Request("https://worker.test/notify", {
        method: "POST",
        headers: {
          authorization: `Bearer ${bobJwt}`,
          "x-vynoza-installation-id": "inst_bob",
          "content-type": "application/json",
        },
        body: JSON.stringify({ ...p, type: "mention", recipientId: "cara" }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(res.status, 403);
  }
  assert.equal(fcmSentPayloads.filter((m) => m.data.type === "mention").length, 0);

  const goodMentionRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        notificationId: "mention_cmt_good",
        type: "mention",
        recipientId: "cara",
        targetVideoId: "vid_public",
        targetCommentId: "cmt_good",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(goodMentionRes.status, 200);
  assert.equal((await goodMentionRes.json()).sent, 1);
  assert.equal(fcmSentPayloads.filter((m) => m.data.type === "mention").length, 1);

  // Replay of exact mention notification is deduplicated
  const replayMentionRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        notificationId: "mention_cmt_good",
        type: "mention",
        recipientId: "cara",
        targetVideoId: "vid_public",
        targetCommentId: "cmt_good",
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal((await replayMentionRes.json()).deduplicated, true);
  assert.equal(fcmSentPayloads.filter((m) => m.data.type === "mention").length, 1);
});

test("Worker enforces strict auth_time, paginated revocation lookup, authenticated media signing, and filtered discover endpoints", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const db = createInMemoryD1();
  const nowMs = 1_700_020_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const revokedAuthTimeSec = nowSec - 120;
  const activeAuthTimeSec = nowSec - 10;

  async function signRawJwt(claims) {
    const enc = new TextEncoder();
    const header = btoa(JSON.stringify({ alg: "RS256", kid: "test-key-1", typ: "JWT" }))
      .replace(/\+/g, "-")
      .replace(/\//g, "_")
      .replace(/=+$/g, "");
    const payload = btoa(JSON.stringify(claims))
      .replace(/\+/g, "-")
      .replace(/\//g, "_")
      .replace(/=+$/g, "");
    const sig = await crypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      fixtures.firebasePrivateKey,
      enc.encode(`${header}.${payload}`)
    );
    const sigB64 = btoa(String.fromCharCode(...new Uint8Array(sig)))
      .replace(/\+/g, "-")
      .replace(/\//g, "_")
      .replace(/=+$/g, "");
    return `${header}.${payload}.${sigB64}`;
  }

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), {
        status: 200,
        headers: { "cache-control": "public, max-age=3600" },
      });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_tok_3", expires_in: 3600 }), { status: 200 });
    }
    if (target.includes("/documents/users/alice/sessions?")) {
      if (target.includes("pageToken=page_2")) {
        return new Response(
          JSON.stringify({
            documents: [
              {
                name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/alice/sessions/inst_old_revoked`,
                fields: {
                  installationId: { stringValue: "inst_old_revoked" },
                  userId: { stringValue: "alice" },
                  revoked: { booleanValue: true },
                  authTimeSec: { integerValue: String(revokedAuthTimeSec) },
                },
              },
            ],
          }),
          { status: 200 }
        );
      }
      return new Response(
        JSON.stringify({
          documents: [
            {
              name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/alice/sessions/inst_page_1`,
              fields: {
                installationId: { stringValue: "inst_page_1" },
                userId: { stringValue: "alice" },
                revoked: { booleanValue: false },
                authTimeSec: { integerValue: String(activeAuthTimeSec) },
              },
            },
          ],
          nextPageToken: "page_2",
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/bob/sessions/inst_bob_ok")) {
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_bob_ok" },
            userId: { stringValue: "bob" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            lastActiveAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            expiresAt: { timestampValue: new Date(nowMs + 30 * 86400 * 1000).toISOString() },
            authTimeSec: { integerValue: String(activeAuthTimeSec) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/cara/sessions/inst_cara_ok")) {
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_cara_ok" },
            userId: { stringValue: "cara" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            lastActiveAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            expiresAt: { timestampValue: new Date(nowMs + 30 * 86400 * 1000).toISOString() },
            authTimeSec: { integerValue: String(activeAuthTimeSec) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/videos/vid_followers_auth")) {
      return new Response(
        JSON.stringify({
          fields: {
            authorId: { stringValue: "alice" },
            visibility: { stringValue: "followers" },
            deliveryType: { stringValue: "authenticated" },
            storagePath: { stringValue: "vynoza/videos/alice_followers_1" },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/alice/followers/bob")) {
      return new Response(
        JSON.stringify({ fields: { followerId: { stringValue: "bob" }, targetUserId: { stringValue: "alice" } } }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users_public/alice")) {
      return new Response(JSON.stringify({ fields: { privateAccount: { booleanValue: false } } }), { status: 200 });
    }
    if (target.includes("/documents/users/bob/blocked?")) {
      return new Response(
        JSON.stringify({
          documents: [
            {
              name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/bob/blocked/dave`,
              fields: { blockedUserId: { stringValue: "dave" } },
            },
          ],
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/erin/blocked/bob")) {
      return new Response(JSON.stringify({ fields: { blockedUserId: { stringValue: "bob" } } }), { status: 200 });
    }
    if (target.includes(":runQuery") && init.method === "POST") {
      const parsed = JSON.parse(init.body);
      assert.equal(parsed?.structuredQuery?.where?.compositeFilter, undefined);
      const fieldFilter = parsed?.structuredQuery?.where?.fieldFilter;
      const fieldPath = fieldFilter?.field?.fieldPath;
      if (fieldPath === "username") {
        const uname = fieldFilter?.value?.stringValue;
        const usernameDocs = {
          erin_v: {
            name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users_public/erin`,
            fields: {
              userId: { stringValue: "erin" },
              username: { stringValue: "erin_v" },
              displayName: { stringValue: "Erin" },
              discoverable: { booleanValue: true },
              privateAccount: { booleanValue: false },
            },
          },
          alice_v: {
            name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users_public/alice`,
            fields: {
              userId: { stringValue: "alice" },
              username: { stringValue: "alice_v" },
              displayName: { stringValue: "Alice" },
              discoverable: { booleanValue: true },
              privateAccount: { booleanValue: false },
            },
          },
          priv_user: {
            name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users_public/priv_user`,
            fields: {
              userId: { stringValue: "priv_user" },
              username: { stringValue: "priv_user" },
              displayName: { stringValue: "Private" },
              discoverable: { booleanValue: true },
              privateAccount: { booleanValue: true },
            },
          },
          legacy_ok: {
            name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users_public/legacy_ok`,
            fields: {
              userId: { stringValue: "legacy_ok" },
              username: { stringValue: "legacy_ok" },
              displayName: { stringValue: "Legacy" },
              discoverable: { booleanValue: true },
            },
          },
        };
        const found = usernameDocs[uname];
        return new Response(JSON.stringify(found ? [{ document: found }] : []), { status: 200 });
      }
      assert.equal(fieldPath, "discoverable");
      assert.equal(fieldFilter?.value?.booleanValue, true);
      return new Response(
        JSON.stringify([
          {
            document: {
              fields: {
                userId: { stringValue: "alice" },
                username: { stringValue: "alice_v" },
                displayName: { stringValue: "Alice" },
                discoverable: { booleanValue: true },
                privateAccount: { booleanValue: false },
              },
            },
          },
          {
            document: {
              fields: {
                userId: { stringValue: "priv_user" },
                username: { stringValue: "priv_user" },
                displayName: { stringValue: "Private" },
                discoverable: { booleanValue: true },
                privateAccount: { booleanValue: true },
              },
            },
          },
          {
            document: {
              fields: {
                userId: { stringValue: "legacy_ok" },
                username: { stringValue: "legacy_ok" },
                displayName: { stringValue: "Legacy" },
                discoverable: { booleanValue: true },
              },
            },
          },
          {
            document: {
              fields: {
                userId: { stringValue: "dave" },
                username: { stringValue: "dave_v" },
                displayName: { stringValue: "Dave" },
                discoverable: { booleanValue: true },
                privateAccount: { booleanValue: false },
              },
            },
          },
          {
            document: {
              fields: {
                userId: { stringValue: "erin" },
                username: { stringValue: "erin_v" },
                displayName: { stringValue: "Erin" },
                discoverable: { booleanValue: true },
                privateAccount: { booleanValue: false },
              },
            },
          },
        ]),
        { status: 200 }
      );
    }
    return new Response("Not found", { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
    CLOUDINARY_CLOUD_NAME: "idkq3e9l",
    CLOUDINARY_API_KEY: "test_cloud_key",
    CLOUDINARY_API_SECRET: "test_cloud_secret",
    DB: db,
  };

  // 1. Token missing auth_time is rejected (no insecure iat fallback)
  const missingAuthTimeJwt = await signRawJwt({
    iss: `https://securetoken.google.com/${PROJECT_ID}`,
    aud: PROJECT_ID,
    sub: "bob",
    iat: nowSec - 10,
    exp: nowSec + 3600,
  });
  const missingAuthRes = await handleRequest(
    new Request("https://worker.test/discover/creators", {
      method: "POST",
      headers: {
        authorization: `Bearer ${missingAuthTimeJwt}`,
        "x-vynoza-installation-id": "inst_bob_ok",
        "content-type": "application/json",
      },
      body: "{}",
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(missingAuthRes.status, 401);

  // 2. Paginated session check catches a revoked session on page 2 during /session/login
  const aliceRevokedJwt = await signFirebaseJwt(
    fixtures.firebasePrivateKey,
    "alice",
    nowSec,
    3600,
    revokedAuthTimeSec
  );
  const paginatedRevokedRes = await handleRequest(
    new Request("https://worker.test/session/login", {
      method: "POST",
      headers: { authorization: `Bearer ${aliceRevokedJwt}`, "content-type": "application/json" },
      body: JSON.stringify({ installationId: "inst_new_device", deviceName: "Spoof", appVersion: "1.0.10" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(paginatedRevokedRes.status, 403);
  assert.equal((await paginatedRevokedRes.json()).code, "session_revoked");

  // 3. Authenticated Cloudinary upload signature & playback URL gating
  const bobJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "bob", nowSec, 3600, activeAuthTimeSec);
  const caraJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "cara", nowSec, 3600, activeAuthTimeSec);

  const sigRes = await handleRequest(
    new Request("https://worker.test/media/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob_ok",
        "content-type": "application/json",
      },
      body: JSON.stringify({ visibility: "followers" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(sigRes.status, 200);
  const sigBody = await sigRes.json();
  assert.equal(sigBody.signed, true);
  assert.equal(sigBody.deliveryType, "authenticated");

  const allowedPlaybackRes = await handleRequest(
    new Request("https://worker.test/media/playback-url", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob_ok",
        "content-type": "application/json",
      },
      body: JSON.stringify({ videoId: "vid_followers_auth" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(allowedPlaybackRes.status, 200);
  const allowedPlaybackBody = await allowedPlaybackRes.json();
  assert.equal(allowedPlaybackBody.deliveryType, "authenticated");
  assert.match(allowedPlaybackBody.playbackUrl, /\/video\/authenticated\/s--[A-Za-z0-9_-]{8}--\/vynoza\/videos\/alice_followers_1\.mp4$/);

  const forbiddenPlaybackRes = await handleRequest(
    new Request("https://worker.test/media/playback-url", {
      method: "POST",
      headers: {
        authorization: `Bearer ${caraJwt}`,
        "x-vynoza-installation-id": "inst_cara_ok",
        "content-type": "application/json",
      },
      body: JSON.stringify({ videoId: "vid_followers_auth" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(forbiddenPlaybackRes.status, 403);

  // 4. /discover/creators and /discover/username exclude privateAccount, blocked users, and handle legacy docs cleanly
  const missingInstallRes = await handleRequest(
    new Request("https://worker.test/discover/creators", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "content-type": "application/json",
      },
      body: "{}",
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(missingInstallRes.status, 401);
  assert.equal((await missingInstallRes.json()).code, "missing_installation_id");

  const discoverRes = await handleRequest(
    new Request("https://worker.test/discover/creators", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob_ok",
        "content-type": "application/json",
      },
      body: "{}",
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(discoverRes.status, 200);
  const discoverIds = (await discoverRes.json()).creators.map((c) => c.userId);
  assert.deepEqual(discoverIds, ["alice", "legacy_ok"]);

  const privateUsernameRes = await handleRequest(
    new Request("https://worker.test/discover/username", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob_ok",
        "content-type": "application/json",
      },
      body: JSON.stringify({ username: "priv_user" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(privateUsernameRes.status, 200);
  assert.equal((await privateUsernameRes.json()).creator, null);

  const blockedUsernameRes = await handleRequest(
    new Request("https://worker.test/discover/username", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob_ok",
        "content-type": "application/json",
      },
      body: JSON.stringify({ username: "erin_v" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(blockedUsernameRes.status, 200);
  assert.equal((await blockedUsernameRes.json()).creator, null);

  const allowedUsernameRes = await handleRequest(
    new Request("https://worker.test/discover/username", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob_ok",
        "content-type": "application/json",
      },
      body: JSON.stringify({ username: "@Alice_V" }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(allowedUsernameRes.status, 200);
  assert.equal((await allowedUsernameRes.json()).creator.userId, "alice");
});

test("Worker enforces owner-only UID gating, fail-closed Cloudinary credentials, SHA-1 music upload signing, metadata save/list, and delete", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const db = createInMemoryD1();
  const nowMs = 1_700_050_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const activeAuthTimeSec = nowSec - 10;

  async function expectedSha1Hex(input) {
    const digest = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(input));
    return Array.from(new Uint8Array(digest))
      .map((b) => b.toString(16).padStart(2, "0"))
      .join("");
  }

  const musicStore = new Map();
  musicStore.set("vyz_existing_1", {
    name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/music_tracks/vyz_existing_1`,
    fields: {
      trackId: { stringValue: "vyz_existing_1" },
      title: { stringValue: "Existing Sunset" },
      artistName: { stringValue: "VYNOZA Sound" },
      genre: { stringValue: "Electronic" },
      mood: { stringValue: "Warm" },
      durationSeconds: { integerValue: "95" },
      fileSizeBytes: { integerValue: "2048000" },
      mimeType: { stringValue: "audio/mpeg" },
      sha256: { stringValue: "a".repeat(64) },
      streamUrl: { stringValue: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_existing_1.mp3" },
      cloudinaryPublicId: { stringValue: "vynoza/music/vyz_existing_1" },
      published: { booleanValue: true },
      playCount: { integerValue: "42" },
      uploadedByUid: { stringValue: "owner_uid_1" },
      createdAt: { timestampValue: "2026-01-01T00:00:00.000Z" },
      updatedAt: { timestampValue: "2026-01-01T00:00:00.000Z" },
    },
  });

  const cloudinaryDestroyCalls = [];
  const deletedFirestorePaths = [];

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), {
        status: 200,
        headers: { "cache-control": "public, max-age=3600" },
      });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_tok_music", expires_in: 3600 }), { status: 200 });
    }
    if (target.endsWith("/documents/users/owner_uid_1/sessions/inst_owner")) {
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_owner" },
            userId: { stringValue: "owner_uid_1" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            lastActiveAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            expiresAt: { timestampValue: new Date(nowMs + 30 * 86400 * 1000).toISOString() },
            authTimeSec: { integerValue: String(activeAuthTimeSec) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/regular_bob/sessions/inst_bob")) {
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_bob" },
            userId: { stringValue: "regular_bob" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            lastActiveAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            expiresAt: { timestampValue: new Date(nowMs + 30 * 86400 * 1000).toISOString() },
            authTimeSec: { integerValue: String(activeAuthTimeSec) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/music_tracks?")) {
      return new Response(JSON.stringify({ documents: Array.from(musicStore.values()) }), { status: 200 });
    }
    if (target.includes(":runQuery") && (init.method || "").toUpperCase() === "POST") {
      const parsed = JSON.parse(init.body || "{}");
      const fieldFilter = parsed?.structuredQuery?.where?.fieldFilter;
      if (fieldFilter?.field?.fieldPath === "sha256") {
        const needle = fieldFilter?.value?.stringValue || "";
        const matches = Array.from(musicStore.values())
          .filter((doc) => doc?.fields?.sha256?.stringValue === needle)
          .map((doc) => ({ document: doc }));
        return new Response(JSON.stringify(matches), { status: 200 });
      }
      return new Response(JSON.stringify([]), { status: 200 });
    }
    const trackMatch = target.match(/\/documents\/music_tracks\/([^/?]+)/);
    if (trackMatch) {
      const trackId = decodeURIComponent(trackMatch[1]);
      if ((init.method || "GET").toUpperCase() === "GET") {
        const doc = musicStore.get(trackId);
        return doc
          ? new Response(JSON.stringify(doc), { status: 200 })
          : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
      }
      if ((init.method || "").toUpperCase() === "PATCH") {
        const body = JSON.parse(init.body);
        const saved = {
          name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/music_tracks/${trackId}`,
          fields: body.fields,
        };
        musicStore.set(trackId, saved);
        return new Response(JSON.stringify(saved), { status: 200 });
      }
      if ((init.method || "").toUpperCase() === "DELETE") {
        deletedFirestorePaths.push(trackId);
        musicStore.delete(trackId);
        return new Response("{}", { status: 200 });
      }
    }
    if (target === "https://api.cloudinary.com/v1_1/idkq3e9l/video/destroy") {
      cloudinaryDestroyCalls.push(String(init.body || ""));
      return new Response(JSON.stringify({ result: "ok" }), { status: 200 });
    }
    return new Response("Not found", { status: 404 });
  };

  const baseEnv = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
    CLOUDINARY_CLOUD_NAME: "idkq3e9l",
    CLOUDINARY_API_KEY: "test_cloud_key",
    CLOUDINARY_API_SECRET: "test_cloud_secret",
    LIBRARY_OWNER_UID: "owner_uid_1",
    DB: db,
  };

  const ownerJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "owner_uid_1", nowSec, 3600, activeAuthTimeSec);
  const bobJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "regular_bob", nowSec, 3600, activeAuthTimeSec);

  // 1. Status reflects unconfigured owner when LIBRARY_OWNER_UID is missing
  const unconfiguredStatusRes = await handleRequest(
    new Request("https://worker.test/music/admin/status", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: "{}",
    }),
    { ...baseEnv, LIBRARY_OWNER_UID: "" },
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(unconfiguredStatusRes.status, 200);
  const unconfiguredStatus = await unconfiguredStatusRes.json();
  assert.equal(unconfiguredStatus.isOwner, false);
  assert.equal(unconfiguredStatus.ownerConfigured, false);

  // 2. Non-owner is denied admin status & blocked (403) from signature/save/list/delete
  const bobStatusRes = await handleRequest(
    new Request("https://worker.test/music/admin/status", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob",
        "content-type": "application/json",
      },
      body: "{}",
    }),
    baseEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(bobStatusRes.status, 200);
  const bobStatus = await bobStatusRes.json();
  assert.equal(bobStatus.isOwner, false);
  assert.equal(bobStatus.ownerConfigured, true);

  const bobSignRes = await handleRequest(
    new Request("https://worker.test/music/admin/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "x-vynoza-installation-id": "inst_bob",
        "content-type": "application/json",
      },
      body: JSON.stringify({ publicId: "vyz_new_track" }),
    }),
    baseEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(bobSignRes.status, 403);
  assert.equal((await bobSignRes.json()).code, "music_admin_forbidden");

  // 3. Owner upload signature fails closed (503) if LIBRARY_OWNER_UID or Cloudinary secrets are absent (never unsigned!)
  const missingOwnerSignRes = await handleRequest(
    new Request("https://worker.test/music/admin/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({ publicId: "vyz_new_track" }),
    }),
    { ...baseEnv, LIBRARY_OWNER_UID: "" },
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(missingOwnerSignRes.status, 503);
  assert.equal((await missingOwnerSignRes.json()).code, "library_owner_not_configured");

  const missingCloudRes = await handleRequest(
    new Request("https://worker.test/music/admin/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({ publicId: "vyz_new_track" }),
    }),
    { ...baseEnv, CLOUDINARY_API_KEY: "", CLOUDINARY_API_SECRET: "" },
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(missingCloudRes.status, 503);
  assert.equal((await missingCloudRes.json()).code, "cloudinary_credentials_not_configured");

  // 4. Owner upload signature succeeds with exact SHA-1 signature and folder vynoza/music
  const ownerStatusRes = await handleRequest(
    new Request("https://worker.test/music/admin/status", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: "{}",
    }),
    baseEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(ownerStatusRes.status, 200);
  const ownerStatus = await ownerStatusRes.json();
  assert.equal(ownerStatus.isOwner, true);
  assert.equal(ownerStatus.cloudinaryConfigured, true);

  const ownerSignRes = await handleRequest(
    new Request("https://worker.test/music/admin/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({ publicId: "vyz_new_track" }),
    }),
    baseEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(ownerSignRes.status, 200);
  const signJson = await ownerSignRes.json();
  assert.equal(signJson.signed, true);
  assert.equal(signJson.folder, "vynoza/music");
  assert.equal(signJson.overwrite, "false");
  assert.equal(signJson.allowedFormats, "aac,flac,m4a,mp3,ogg,opus,wav");
  assert.equal(signJson.resourceType, "video");
  assert.equal(signJson.uploadEndpoint, "https://api.cloudinary.com/v1_1/idkq3e9l/video/upload");
  const expectedSig = await expectedSha1Hex(
    `allowed_formats=aac,flac,m4a,mp3,ogg,opus,wav&folder=vynoza/music&overwrite=false&public_id=vyz_new_track&timestamp=${nowSec}test_cloud_secret`
  );
  assert.equal(signJson.signature, expectedSig);

  // 5. Save track rejects non-Cloudinary stream URLs and preserves createdAt + playCount on metadata edits
  const badUrlSaveRes = await handleRequest(
    new Request("https://worker.test/music/admin/tracks/save", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        trackId: "vyz_existing_1",
        title: "Bad URL Track",
        artistName: "VYNOZA",
        genre: "Electronic",
        durationSeconds: 95,
        fileSizeBytes: 2048000,
        mimeType: "audio/mpeg",
        sha256: "a".repeat(64),
        streamUrl: "https://evil.example.com/music.mp3",
        cloudinaryPublicId: "vynoza/music/vyz_existing_1",
        published: true,
      }),
    }),
    baseEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(badUrlSaveRes.status, 400);

  const editSaveRes = await handleRequest(
    new Request("https://worker.test/music/admin/tracks/save", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        trackId: "vyz_existing_1",
        title: "Updated Sunset",
        artistName: "VYNOZA Sound",
        genre: "Chillwave",
        mood: "Dreamy",
        durationSeconds: 95,
        fileSizeBytes: 2048000,
        mimeType: "audio/mpeg",
        sha256: "a".repeat(64),
        streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_existing_1.mp3",
        cloudinaryPublicId: "vynoza/music/vyz_existing_1",
        published: false,
      }),
    }),
    baseEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(editSaveRes.status, 200);
  const edited = (await editSaveRes.json()).track;
  assert.equal(edited.title, "Updated Sunset");
  assert.equal(edited.published, false);
  assert.equal(edited.playCount, 42);
  assert.equal(edited.createdAtMs, Date.parse("2026-01-01T00:00:00.000Z"));

  const listRes = await handleRequest(
    new Request("https://worker.test/music/admin/tracks/list", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: "{}",
    }),
    baseEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(listRes.status, 200);
  const listed = (await listRes.json()).tracks;
  assert.equal(listed.length, 1);
  assert.equal(listed[0].trackId, "vyz_existing_1");

  // 6. Delete calls signed Cloudinary /video/destroy and removes Firestore doc
  const delRes = await handleRequest(
    new Request("https://worker.test/music/admin/delete", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({ trackId: "vyz_existing_1" }),
    }),
    baseEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(delRes.status, 200);
  const delBody = await delRes.json();
  assert.equal(delBody.deleted, true);
  assert.equal(cloudinaryDestroyCalls.length, 1);
  const destroyParams = new URLSearchParams(cloudinaryDestroyCalls[0]);
  assert.equal(destroyParams.get("public_id"), "vynoza/music/vyz_existing_1");
  const expectedDestroySig = await expectedSha1Hex(
    `public_id=vynoza/music/vyz_existing_1&timestamp=${nowSec}test_cloud_secret`
  );
  assert.equal(destroyParams.get("signature"), expectedDestroySig);
  assert.deepEqual(deletedFirestorePaths, ["vyz_existing_1"]);
});

test("Worker hardens music upload signing, asset immutability, SHA-256 deduplication, and music-folder delete scope", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const db = createInMemoryD1();
  const nowMs = 1_700_060_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const activeAuthTimeSec = nowSec - 10;

  const musicStore = new Map();
  musicStore.set("vyz_existing_1", {
    name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/music_tracks/vyz_existing_1`,
    fields: {
      trackId: { stringValue: "vyz_existing_1" },
      title: { stringValue: "Owner One Beat" },
      artistName: { stringValue: "VYNOZA Sound" },
      genre: { stringValue: "Electronic" },
      mood: { stringValue: "Warm" },
      durationSeconds: { integerValue: "95" },
      fileSizeBytes: { integerValue: "2048000" },
      mimeType: { stringValue: "audio/mpeg" },
      sha256: { stringValue: "a".repeat(64) },
      streamUrl: { stringValue: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_existing_1.mp3" },
      cloudinaryPublicId: { stringValue: "vynoza/music/vyz_existing_1" },
      published: { booleanValue: true },
      playCount: { integerValue: "5" },
      uploadedByUid: { stringValue: "owner_uid_1" },
      createdAt: { timestampValue: "2026-01-01T00:00:00.000Z" },
      updatedAt: { timestampValue: "2026-01-01T00:00:00.000Z" },
    },
  });
  musicStore.set("vyz_polluted_scope", {
    name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/music_tracks/vyz_polluted_scope`,
    fields: {
      trackId: { stringValue: "vyz_polluted_scope" },
      title: { stringValue: "Legacy Polluted Doc" },
      artistName: { stringValue: "VYNOZA Sound" },
      genre: { stringValue: "Electronic" },
      mood: { stringValue: "" },
      durationSeconds: { integerValue: "60" },
      fileSizeBytes: { integerValue: "1000000" },
      mimeType: { stringValue: "audio/mpeg" },
      sha256: { stringValue: "b".repeat(64) },
      streamUrl: { stringValue: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/videos/vid_1.mp4" },
      cloudinaryPublicId: { stringValue: "vynoza/videos/vid_1" },
      published: { booleanValue: false },
      playCount: { integerValue: "0" },
      uploadedByUid: { stringValue: "owner_uid_1" },
      createdAt: { timestampValue: "2026-01-01T00:00:00.000Z" },
      updatedAt: { timestampValue: "2026-01-01T00:00:00.000Z" },
    },
  });

  const cloudinaryDestroyCalls = [];
  const deletedFirestorePaths = [];
  let releaseConcurrentRunQuery = null;

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), {
        status: 200,
        headers: { "cache-control": "public, max-age=3600" },
      });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_tok_hardening", expires_in: 3600 }), { status: 200 });
    }
    if (target.endsWith("/documents/users/owner_uid_1/sessions/inst_owner1")) {
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_owner1" },
            userId: { stringValue: "owner_uid_1" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            lastActiveAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            expiresAt: { timestampValue: new Date(nowMs + 30 * 86400 * 1000).toISOString() },
            authTimeSec: { integerValue: String(activeAuthTimeSec) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.endsWith("/documents/users/owner_uid_2/sessions/inst_owner2")) {
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_owner2" },
            userId: { stringValue: "owner_uid_2" },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            lastActiveAt: { timestampValue: new Date(nowMs - 5000).toISOString() },
            expiresAt: { timestampValue: new Date(nowMs + 30 * 86400 * 1000).toISOString() },
            authTimeSec: { integerValue: String(activeAuthTimeSec) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes(":runQuery") && (init.method || "").toUpperCase() === "POST") {
      const parsed = JSON.parse(init.body || "{}");
      const fieldFilter = parsed?.structuredQuery?.where?.fieldFilter;
      if (fieldFilter?.field?.fieldPath === "sha256") {
        const needle = fieldFilter?.value?.stringValue || "";
        if (needle === "e".repeat(64) && releaseConcurrentRunQuery) {
          await new Promise((resolve) => {
            const fn = releaseConcurrentRunQuery;
            releaseConcurrentRunQuery = () => resolve();
            fn();
          });
        }
        const matches = Array.from(musicStore.values())
          .filter((doc) => doc?.fields?.sha256?.stringValue === needle)
          .map((doc) => ({ document: doc }));
        return new Response(JSON.stringify(matches), { status: 200 });
      }
      return new Response(JSON.stringify([]), { status: 200 });
    }
    const trackMatch = target.match(/\/documents\/music_tracks\/([^/?]+)/);
    if (trackMatch) {
      const trackId = decodeURIComponent(trackMatch[1]);
      if ((init.method || "GET").toUpperCase() === "GET") {
        const doc = musicStore.get(trackId);
        return doc
          ? new Response(JSON.stringify(doc), { status: 200 })
          : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
      }
      if ((init.method || "").toUpperCase() === "PATCH") {
        const body = JSON.parse(init.body);
        const saved = {
          name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/music_tracks/${trackId}`,
          fields: body.fields,
        };
        musicStore.set(trackId, saved);
        return new Response(JSON.stringify(saved), { status: 200 });
      }
      if ((init.method || "").toUpperCase() === "DELETE") {
        deletedFirestorePaths.push(trackId);
        musicStore.delete(trackId);
        return new Response("{}", { status: 200 });
      }
    }
    if (target === "https://api.cloudinary.com/v1_1/idkq3e9l/video/destroy") {
      cloudinaryDestroyCalls.push(String(init.body || ""));
      return new Response(JSON.stringify({ result: "ok" }), { status: 200 });
    }
    return new Response("Not found", { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
    CLOUDINARY_CLOUD_NAME: "idkq3e9l",
    CLOUDINARY_API_KEY: "test_cloud_key",
    CLOUDINARY_API_SECRET: "test_cloud_secret",
    LIBRARY_OWNER_UID: "owner_uid_1,owner_uid_2",
    DB: db,
  };

  const owner1Jwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "owner_uid_1", nowSec, 3600, activeAuthTimeSec);
  const owner2Jwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "owner_uid_2", nowSec, 3600, activeAuthTimeSec);

  const postOwner1 = (path, payload) =>
    handleRequest(
      new Request(`https://worker.test${path}`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${owner1Jwt}`,
          "x-vynoza-installation-id": "inst_owner1",
          "content-type": "application/json",
        },
        body: JSON.stringify(payload),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  const postOwner2 = (path, payload) =>
    handleRequest(
      new Request(`https://worker.test${path}`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${owner2Jwt}`,
          "x-vynoza-installation-id": "inst_owner2",
          "content-type": "application/json",
        },
        body: JSON.stringify(payload),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  // 1. Upload signature blocks overwriting existing saved tracks and cross-owner tracks
  const overwriteSameOwner = await postOwner1("/music/admin/upload-signature", { publicId: "vyz_existing_1" });
  assert.equal(overwriteSameOwner.status, 409);
  assert.equal((await overwriteSameOwner.json()).code, "track_already_exists");

  const overwriteOtherOwner = await postOwner2("/music/admin/upload-signature", { publicId: "vyz_existing_1" });
  assert.equal(overwriteOtherOwner.status, 403);
  assert.equal((await overwriteOtherOwner.json()).code, "track_owner_mismatch");

  // 2. Save rejects non-audio MIME, invalid publicId, mismatched streamUrl path, immutable field tampering, and cross-owner edits
  const baseNewPayload = {
    trackId: "vyz_new_clean",
    title: "Clean Beat",
    artistName: "VYNOZA Sound",
    genre: "Electronic",
    durationSeconds: 80,
    fileSizeBytes: 1_500_000,
    mimeType: "audio/mpeg",
    sha256: "c".repeat(64),
    streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_new_clean.mp3",
    cloudinaryPublicId: "vynoza/music/vyz_new_clean",
    published: true,
  };

  assert.equal((await postOwner1("/music/admin/tracks/save", { ...baseNewPayload, mimeType: "video/mp4" })).status, 400);
  assert.equal(
    (await postOwner1("/music/admin/tracks/save", { ...baseNewPayload, cloudinaryPublicId: "vynoza/videos/vyz_new_clean" })).status,
    400
  );
  assert.equal(
    (
      await postOwner1("/music/admin/tracks/save", {
        ...baseNewPayload,
        streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/videos/vyz_new_clean.mp4",
      })
    ).status,
    400
  );
  assert.equal(
    (
      await postOwner1("/music/admin/tracks/save", {
        ...baseNewPayload,
        streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_other.mp3",
      })
    ).status,
    400
  );

  const crossOwnerEdit = await postOwner2("/music/admin/tracks/save", {
    trackId: "vyz_existing_1",
    title: "Stolen Edit",
    artistName: "VYNOZA Sound",
    genre: "Electronic",
    durationSeconds: 95,
    fileSizeBytes: 2048000,
    mimeType: "audio/mpeg",
    sha256: "a".repeat(64),
    streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_existing_1.mp3",
    cloudinaryPublicId: "vynoza/music/vyz_existing_1",
    published: true,
  });
  assert.equal(crossOwnerEdit.status, 403);
  assert.equal((await crossOwnerEdit.json()).code, "track_owner_mismatch");

  const immutableTamper = await postOwner1("/music/admin/tracks/save", {
    trackId: "vyz_existing_1",
    title: "Owner One Beat",
    artistName: "VYNOZA Sound",
    genre: "Electronic",
    durationSeconds: 95,
    fileSizeBytes: 2048000,
    mimeType: "audio/mpeg",
    sha256: "f".repeat(64),
    streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_existing_1.mp3",
    cloudinaryPublicId: "vynoza/music/vyz_existing_1",
    published: true,
  });
  assert.equal(immutableTamper.status, 409);
  assert.equal((await immutableTamper.json()).code, "immutable_audio_asset");

  // 3. Server-side SHA-256 duplicate protection (persisted & concurrent in-flight)
  const dupHashRes = await postOwner1("/music/admin/tracks/save", {
    ...baseNewPayload,
    trackId: "vyz_dup_copy",
    sha256: "a".repeat(64),
    streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_dup_copy.mp3",
    cloudinaryPublicId: "vynoza/music/vyz_dup_copy",
  });
  assert.equal(dupHashRes.status, 409);
  const dupHashJson = await dupHashRes.json();
  assert.equal(dupHashJson.code, "duplicate_sha256");
  assert.equal(dupHashJson.existingTrackId, "vyz_existing_1");

  let resolveGate = null;
  const enteredRunQuery = new Promise((resolve) => {
    releaseConcurrentRunQuery = () => resolve();
  });
  const concurrentPromise1 = postOwner1("/music/admin/tracks/save", {
    ...baseNewPayload,
    trackId: "vyz_conc_1",
    sha256: "e".repeat(64),
    streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_conc_1.mp3",
    cloudinaryPublicId: "vynoza/music/vyz_conc_1",
  });
  await enteredRunQuery;
  const finishGate = releaseConcurrentRunQuery;

  const concurrentRes2 = await postOwner1("/music/admin/tracks/save", {
    ...baseNewPayload,
    trackId: "vyz_conc_2",
    sha256: "e".repeat(64),
    streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_conc_2.mp3",
    cloudinaryPublicId: "vynoza/music/vyz_conc_2",
  });
  assert.equal(concurrentRes2.status, 409);
  assert.equal((await concurrentRes2.json()).code, "duplicate_sha256_in_flight");

  finishGate();
  const concurrentRes1 = await concurrentPromise1;
  assert.equal(concurrentRes1.status, 200);

  // 4. Delete enforces ownership, strict vynoza/music/ scope, and safe orphan cleanup
  const crossOwnerDel = await postOwner2("/music/admin/delete", { trackId: "vyz_existing_1" });
  assert.equal(crossOwnerDel.status, 403);
  assert.equal((await crossOwnerDel.json()).code, "track_owner_mismatch");

  const pollutedScopeDel = await postOwner1("/music/admin/delete", { trackId: "vyz_polluted_scope" });
  assert.equal(pollutedScopeDel.status, 403);
  assert.equal((await pollutedScopeDel.json()).code, "invalid_music_public_id");

  const mismatchedPublicIdDel = await postOwner1("/music/admin/delete", {
    trackId: "vyz_existing_1",
    publicId: "vynoza/videos/vyz_existing_1",
  });
  assert.equal(mismatchedPublicIdDel.status, 403);

  const badOrphanDel = await postOwner1("/music/admin/delete", {
    trackId: "not_music_prefix",
    publicId: "vynoza/videos/not_music_prefix",
  });
  assert.equal(badOrphanDel.status, 403);
  assert.equal(cloudinaryDestroyCalls.length, 0);

  const validOrphanDel = await postOwner1("/music/admin/delete", {
    trackId: "vyz_orphan_1",
    publicId: "vynoza/music/vyz_orphan_1",
  });
  assert.equal(validOrphanDel.status, 200);
  assert.equal(cloudinaryDestroyCalls.length, 1);
  assert.equal(new URLSearchParams(cloudinaryDestroyCalls[0]).get("public_id"), "vynoza/music/vyz_orphan_1");
  assert.deepEqual(deletedFirestorePaths, []);
});

test("Worker safely decodes padded/unpadded Base64URL JWTs, handles quoted/JSON PEM keys, and never crashes on invalid Base64", async () => {
  resetWorkerCachesForTest();
  const { firebasePrivateKey, firebasePublicJwk, saPem } = await generateRsaTestFixtures();
  const nowMs = 1_750_000_000_000;
  const nowSec = Math.floor(nowMs / 1000);

  // 1. Direct Base64URL helper regression checks (unpadded + padded + '-'/'_' + invalid input rejection)
  const rawBytes = new Uint8Array([0xfb, 0xff, 0xbf, 0x3e, 0x3f, 0x01]);
  const unpaddedUrl = uint8ToB64Url(rawBytes); // contains '-' and '_' without '='
  assert.ok(unpaddedUrl.includes("-") || unpaddedUrl.includes("_"), `Expected -/_ in ${unpaddedUrl}`);
  assert.ok(!unpaddedUrl.includes("="));
  assert.deepEqual(decodeBase64UrlToBytes(unpaddedUrl), rawBytes);

  const paddedBytes = new Uint8Array([0xfb, 0xef]); // base64url len 3 -> needs 1 '=' pad
  const unpaddedLen3 = uint8ToB64Url(paddedBytes);
  const paddedLen3 = `${unpaddedLen3}=`;
  assert.deepEqual(decodeBase64UrlToBytes(unpaddedLen3), paddedBytes);
  assert.deepEqual(decodeBase64UrlToBytes(paddedLen3), paddedBytes);
  assert.deepEqual(decodeBase64UrlToBytes(`  ${unpaddedLen3} \n`), paddedBytes);

  assert.throws(() => decodeBase64UrlToBytes("abcde"), /Invalid Base64 data/); // len % 4 === 1
  assert.throws(() => decodeBase64UrlToBytes('bad"char'), /Invalid Base64 data/);
  assert.throws(() => decodeBase64UrlToBytes(""), /Empty Base64URL data/);

  // 2. Firebase JWT with Base64URL '-' and '_' chars in payload (unpadded and padded segments)
  const specialUid = "vynoza_owner_?>>_uid_01";
  const headerB64 = uint8ToB64Url(Buffer.from(JSON.stringify({ alg: "RS256", kid: "test_kid_1" })));
  const payloadObj = {
    aud: PROJECT_ID,
    iss: `https://securetoken.google.com/${PROJECT_ID}`,
    sub: specialUid.replace(/[^a-zA-Z0-9_-]/g, "_"),
    email: "owner+??>>@vynoza.app",
    auth_time: nowSec - 10,
    iat: nowSec - 10,
    exp: nowSec + 3600,
  };
  const payloadB64 = uint8ToB64Url(Buffer.from(JSON.stringify(payloadObj)));
  assert.ok(
    payloadB64.includes("-") || payloadB64.includes("_"),
    `Expected Base64URL payload with '-' or '_': ${payloadB64}`
  );
  const sigBytes = new Uint8Array(
    await crypto.subtle.sign("RSASSA-PKCS1-v1_5", firebasePrivateKey, new TextEncoder().encode(`${headerB64}.${payloadB64}`))
  );
  const unpaddedJwt = `${headerB64}.${payloadB64}.${uint8ToB64Url(sigBytes)}`;
  const padSeg = (s) => (s.length % 4 === 0 ? s : s + "=".repeat(4 - (s.length % 4)));
  const paddedSigJwt = `${headerB64}.${payloadB64}.${padSeg(uint8ToB64Url(sigBytes))}`;
  const paddedHeader = padSeg(headerB64);
  const paddedPayload = padSeg(payloadB64);
  const paddedSegSigBytes = new Uint8Array(
    await crypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      firebasePrivateKey,
      new TextEncoder().encode(`${paddedHeader}.${paddedPayload}`)
    )
  );
  const paddedJwt = `${paddedHeader}.${paddedPayload}.${padSeg(uint8ToB64Url(paddedSegSigBytes))}`;

  const jwkFetch = async (url) => {
    if (String(url).includes("service_accounts/v1/jwk")) {
      return new Response(JSON.stringify({ keys: [firebasePublicJwk] }), { status: 200 });
    }
    throw new Error(`Unexpected fetch: ${url}`);
  };
  const verifiedUnpadded = await verifyFirebaseIdToken(unpaddedJwt, PROJECT_ID, jwkFetch, nowMs);
  assert.equal(verifiedUnpadded.uid, payloadObj.sub);
  const verifiedPaddedSig = await verifyFirebaseIdToken(paddedSigJwt, PROJECT_ID, jwkFetch, nowMs);
  assert.equal(verifiedPaddedSig.uid, payloadObj.sub);
  const verifiedPadded = await verifyFirebaseIdToken(paddedJwt, PROJECT_ID, jwkFetch, nowMs);
  assert.equal(verifiedPadded.uid, payloadObj.sub);

  // 3. Malformed JWT segments must return 401 (never crash Worker with InvalidCharacterError)
  const baseEnv = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
    LIBRARY_OWNER_UID: payloadObj.sub,
  };

  for (const badToken of ["not-a-jwt", "bad!hdr.payload.sig", `${headerB64}.abcde.${uint8ToB64Url(sigBytes)}`, `${headerB64}.aW52YWxpZC1qc29u.${uint8ToB64Url(sigBytes)}`]) {
    const res = await handleRequest(
      new Request("https://worker.test/session/login", {
        method: "POST",
        headers: {
          authorization: `Bearer ${badToken}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({ installationId: "inst_0123456789abcdef01234567", deviceName: "Pixel 9", appVersion: "1.0.15" }),
      }),
      baseEnv,
      { fetchImpl: jwkFetch, nowMs: () => nowMs }
    );
    assert.equal(res.status, 401);
    const errJson = await res.json();
    assert.equal(errJson.code, "invalid_firebase_token");
  }

  // 4. Service-account PEM formatting variants (quoted escaped '\n', JSON service account, base64-wrapped PEM)
  const expectedPkcs8 = pemToPkcs8Bytes(saPem);
  const quotedEscapedPem = `"${saPem.replace(/\n/g, "\\n")}\\n",`;
  const serviceAccountJson = JSON.stringify({ type: "service_account", private_key: saPem });
  const base64WrappedPem = Buffer.from(saPem, "utf8").toString("base64").replace(/=+$/, "");
  assert.deepEqual(pemToPkcs8Bytes(quotedEscapedPem), expectedPkcs8);
  assert.deepEqual(pemToPkcs8Bytes(serviceAccountJson), expectedPkcs8);
  assert.deepEqual(pemToPkcs8Bytes(base64WrappedPem), expectedPkcs8);

  // Full /session/login + /music/admin/status succeed using quoted escaped PEM secret
  const sessions = new Map();
  const mockFetch = async (url, init = {}) => {
    const urlStr = String(url);
    if (urlStr.includes("service_accounts/v1/jwk")) {
      return new Response(JSON.stringify({ keys: [firebasePublicJwk] }), { status: 200 });
    }
    if (urlStr === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_access_token", expires_in: 3600 }), { status: 200 });
    }
    if (urlStr.includes("/documents/users/")) {
      const method = (init.method || "GET").toUpperCase();
      if (urlStr.endsWith("/sessions") && method === "GET") {
        return new Response(JSON.stringify({ documents: [] }), { status: 200 });
      }
      const match = /\/documents\/(.+?)(?:\?|$)/.exec(urlStr);
      const docPath = match ? match[1] : "";
      if (method === "GET") {
        const doc = sessions.get(docPath);
        return doc ? new Response(JSON.stringify(doc), { status: 200 }) : new Response("{}", { status: 404 });
      }
      if (method === "PATCH") {
        const body = JSON.parse(init.body);
        sessions.set(docPath, { name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/${docPath}`, fields: body.fields });
        return new Response(JSON.stringify(sessions.get(docPath)), { status: 200 });
      }
    }
    if (urlStr.includes("fcm.googleapis.com")) {
      return new Response(JSON.stringify({ name: "msg_1" }), { status: 200 });
    }
    return new Response("{}", { status: 200 });
  };

  const quotedEnv = {
    ...baseEnv,
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: quotedEscapedPem,
  };
  resetWorkerCachesForTest();
  const loginOk = await handleRequest(
    new Request("https://worker.test/session/login", {
      method: "POST",
      headers: {
        authorization: `Bearer ${unpaddedJwt}`,
        "x-vynoza-installation-id": "inst_0123456789abcdef01234567",
        "content-type": "application/json",
      },
      body: JSON.stringify({ installationId: "inst_0123456789abcdef01234567", deviceName: "Pixel 9", appVersion: "1.0.15" }),
    }),
    quotedEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(loginOk.status, 200);

  const statusOk = await handleRequest(
    new Request("https://worker.test/music/admin/status", {
      method: "POST",
      headers: {
        authorization: `Bearer ${unpaddedJwt}`,
        "x-vynoza-installation-id": "inst_0123456789abcdef01234567",
        "content-type": "application/json",
      },
      body: "{}",
    }),
    quotedEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(statusOk.status, 200);
  const statusJson = await statusOk.json();
  assert.equal(statusJson.isOwner, true);
  assert.equal(statusJson.ownerConfigured, true);

  // 5. Corrupt private key returns controlled 503 JSON instead of crashing Worker with uncaught InvalidCharacterError
  resetWorkerCachesForTest();
  const corruptEnv = {
    ...baseEnv,
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: "-----BEGIN PRIVATE KEY-----\nnot*valid!base64\n-----END PRIVATE KEY-----",
  };
  const corruptRes = await handleRequest(
    new Request("https://worker.test/session/login", {
      method: "POST",
      headers: {
        authorization: `Bearer ${unpaddedJwt}`,
        "x-vynoza-installation-id": "inst_0123456789abcdef01234567",
        "content-type": "application/json",
      },
      body: JSON.stringify({ installationId: "inst_0123456789abcdef01234567", deviceName: "Pixel 9", appVersion: "1.0.15" }),
    }),
    corruptEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(corruptRes.status, 503);
  const corruptJson = await corruptRes.json();
  assert.equal(corruptJson.code, "service_account_key_invalid_base64");
  assert.equal(corruptJson.stage, "service_account_pem_decode");
});

test("POST /music/admin/status returns specific 503 diagnostic codes/stages and logs safely without secrets", async () => {
  resetWorkerCachesForTest();
  const { firebasePrivateKey, firebasePublicJwk, saPem } = await generateRsaTestFixtures();
  const nowMs = 1_750_000_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const ownerUid = "vynoza_owner_uid_diag_01";
  const installationId = "inst_diag_0123456789abcdef";
  const saEmail = "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com";

  const headerB64 = uint8ToB64Url(Buffer.from(JSON.stringify({ alg: "RS256", kid: "test_kid_1" })));
  const payloadB64 = uint8ToB64Url(
    Buffer.from(
      JSON.stringify({
        aud: PROJECT_ID,
        iss: `https://securetoken.google.com/${PROJECT_ID}`,
        sub: ownerUid,
        auth_time: nowSec - 10,
        iat: nowSec - 10,
        exp: nowSec + 3600,
      })
    )
  );
  const sigBytes = new Uint8Array(
    await crypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      firebasePrivateKey,
      new TextEncoder().encode(`${headerB64}.${payloadB64}`)
    )
  );
  const idToken = `${headerB64}.${payloadB64}.${uint8ToB64Url(sigBytes)}`;

  const makeStatusRequest = () =>
    new Request("https://worker.test/music/admin/status", {
      method: "POST",
      headers: {
        authorization: `Bearer ${idToken}`,
        "x-vynoza-installation-id": installationId,
        "content-type": "application/json",
      },
      body: "{}",
    });

  const baseEnv = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: saEmail,
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
    LIBRARY_OWNER_UID: ownerUid,
  };

  let oauthStatus = 200;
  let oauthBody = { access_token: "sa_access_token_secret_value", expires_in: 3600 };

  const mockFetch = async (url, init = {}) => {
    const urlStr = String(url);
    if (urlStr.includes("service_accounts/v1/jwk")) {
      return new Response(JSON.stringify({ keys: [firebasePublicJwk] }), { status: 200 });
    }
    if (urlStr === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify(oauthBody), { status: oauthStatus });
    }
    if (urlStr.includes(`/documents/users/${ownerUid}/sessions/${installationId}`)) {
      return new Response(
        JSON.stringify({
          name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/${ownerUid}/sessions/${installationId}`,
          fields: {
            installationId: { stringValue: installationId },
            userId: { stringValue: ownerUid },
            revoked: { booleanValue: false },
            createdAt: { timestampValue: new Date(nowMs - 10_000).toISOString() },
            authTimeSec: { integerValue: String(nowSec - 10) },
            expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
          },
        }),
        { status: 200 }
      );
    }
    return new Response("{}", { status: 200 });
  };

  const capturedLogs = [];
  const origError = console.error;
  const origWarn = console.warn;
  console.error = (...args) => capturedLogs.push(args.map(String).join(" "));
  console.warn = (...args) => capturedLogs.push(args.map(String).join(" "));

  try {
    // 1. All 503 failure modes produce distinct safe codes & stages
    const failureCases = [
      {
        label: "missing both service account secrets",
        env: { ...baseEnv, FIREBASE_SERVICE_ACCOUNT_EMAIL: "", FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: "" },
        expectedCode: "service_account_not_configured",
        expectedStage: "service_account_config",
      },
      {
        label: "missing email",
        env: { ...baseEnv, FIREBASE_SERVICE_ACCOUNT_EMAIL: "   " },
        expectedCode: "service_account_email_missing",
        expectedStage: "service_account_config",
      },
      {
        label: "invalid email format",
        env: { ...baseEnv, FIREBASE_SERVICE_ACCOUNT_EMAIL: "not-an-email" },
        expectedCode: "service_account_email_invalid",
        expectedStage: "service_account_config",
      },
      {
        label: "missing private key",
        env: { ...baseEnv, FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: "" },
        expectedCode: "service_account_key_missing",
        expectedStage: "service_account_config",
      },
      {
        label: "placeholder private key",
        env: { ...baseEnv, FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: "REPLACE_WITH_SERVICE_ACCOUNT_PRIVATE_KEY" },
        expectedCode: "service_account_key_placeholder",
        expectedStage: "service_account_pem_parse",
      },
      {
        label: "truncated private key",
        env: { ...baseEnv, FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBg==" },
        expectedCode: "service_account_key_truncated",
        expectedStage: "service_account_pem_parse",
      },
      {
        label: "PKCS#1 RSA key instead of PKCS#8",
        env: { ...baseEnv, FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: "-----BEGIN RSA PRIVATE KEY-----\nAAAA\n-----END RSA PRIVATE KEY-----" },
        expectedCode: "service_account_key_pkcs1_unsupported",
        expectedStage: "service_account_pem_parse",
      },
      {
        label: "encrypted PKCS#8 key",
        env: { ...baseEnv, FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: "-----BEGIN ENCRYPTED PRIVATE KEY-----\nAAAA\n-----END ENCRYPTED PRIVATE KEY-----" },
        expectedCode: "service_account_key_encrypted_unsupported",
        expectedStage: "service_account_pem_parse",
      },
      {
        label: "valid base64 but invalid PKCS#8 DER bytes",
        env: { ...baseEnv, FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: "-----BEGIN PRIVATE KEY-----\nYWJjZGVmZ2g=\n-----END PRIVATE KEY-----" },
        expectedCode: "service_account_key_pkcs8_invalid",
        expectedStage: "service_account_key_import",
      },
    ];

    for (const tc of failureCases) {
      resetWorkerCachesForTest();
      const res = await handleRequest(makeStatusRequest(), tc.env, {
        fetchImpl: mockFetch,
        nowMs: () => nowMs,
      });
      assert.equal(res.status, 503, `Expected 503 for ${tc.label}`);
      const body = await res.json();
      assert.equal(body.code, tc.expectedCode, `Code mismatch for ${tc.label}`);
      assert.equal(body.stage, tc.expectedStage, `Stage mismatch for ${tc.label}`);
    }

    // 2. Google OAuth rejection produces 503 service_account_oauth_rejected
    resetWorkerCachesForTest();
    oauthStatus = 400;
    oauthBody = { error: "invalid_grant", error_description: "Invalid JWT Signature." };
    const oauthErrRes = await handleRequest(makeStatusRequest(), baseEnv, {
      fetchImpl: mockFetch,
      nowMs: () => nowMs,
    });
    assert.equal(oauthErrRes.status, 503);
    const oauthErrBody = await oauthErrRes.json();
    assert.equal(oauthErrBody.code, "service_account_oauth_rejected");
    assert.equal(oauthErrBody.stage, "service_account_oauth_exchange");

    // 3. Common copy-paste formatting variants succeed (200 ok)
    oauthStatus = 200;
    oauthBody = { access_token: "sa_access_token_secret_value", expires_in: 3600 };
    const formattedVariants = [
      {
        label: "JSON private_key property snippet",
        email: `"${saEmail}"`,
        key: `"private_key": "${saPem.replace(/\n/g, "\\n")}\\n",`,
      },
      {
        label: "env assignment prefix with double-escaped newlines",
        email: `FIREBASE_SERVICE_ACCOUNT_EMAIL=${saEmail}`,
        key: `FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY="${saPem.replace(/\n/g, "\\\\n")}"`,
      },
    ];
    for (const variant of formattedVariants) {
      resetWorkerCachesForTest();
      const res = await handleRequest(
        makeStatusRequest(),
        {
          ...baseEnv,
          FIREBASE_SERVICE_ACCOUNT_EMAIL: variant.email,
          FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: variant.key,
        },
        { fetchImpl: mockFetch, nowMs: () => nowMs }
      );
      assert.equal(res.status, 200, `Expected 200 for ${variant.label}`);
      const json = await res.json();
      assert.equal(json.isOwner, true);
      assert.equal(json.ownerConfigured, true);
    }

    // 4. Diagnostic logs record stage/code/status and NEVER leak secrets, tokens, emails, UIDs, or installation IDs
    const diagEntries = capturedLogs
      .map((line) => {
        try {
          return JSON.parse(line);
        } catch {
          return null;
        }
      })
      .filter((entry) => entry?.tag === "vynoza_worker_diag");
    assert.ok(diagEntries.length >= failureCases.length + 1);
    const serializedLogs = capturedLogs.join("\n");
    assert.ok(!serializedLogs.includes("BEGIN PRIVATE KEY"), "Logs must never include private key");
    assert.ok(!serializedLogs.includes(idToken), "Logs must never include Firebase ID token");
    assert.ok(!serializedLogs.includes("sa_access_token_secret_value"), "Logs must never include OAuth token");
    assert.ok(!serializedLogs.includes(saEmail), "Logs must never include service account email");
    assert.ok(!serializedLogs.includes(ownerUid), "Logs must never include UID");
    assert.ok(!serializedLogs.includes(installationId), "Logs must never include installation ID");
  } finally {
    console.error = origError;
    console.warn = origWarn;
  }
});

test("Worker enforces one-time Admin setup with ADMIN_SETUP_PASSWORD, links permanent owner account to LIBRARY_OWNER_UID, permanently disables setup login, and keeps ordinary users denied", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const ownerUid = "vynoza_official_owner_uid_9";
  const ordinaryUid = "ordinary_user_uid_42";
  const setupPassword = "TempSetupPassword!2026";
  const permanentEmail = "owner-admin@vynoza.app";
  const permanentPassword = "PermanentOwnerPassword!99";
  const saEmail = "firebase-adminsdk-setup@vynoza.iam.gserviceaccount.com";
  const capturedLogs = [];
  const origError = console.error;
  const origWarn = console.warn;
  console.error = (...args) => capturedLogs.push(args.map(String).join(" "));
  console.warn = (...args) => capturedLogs.push(args.map(String).join(" "));

  try {
    let nowMs = 1_700_060_000_000;
    const nowSec = Math.floor(nowMs / 1000);
    const ownerJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, ownerUid, nowSec);
    const ordinaryJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, ordinaryUid, nowSec);

    let setupDoc = null;
    let ownerAccountExists = true;
    let failWithEmailExistsOnce = true;
    const requestedScopes = [];
    const identityMutations = [];

    const mockFetch = async (url, init = {}) => {
      const target = String(url);
      if (target.includes("securetoken@system.gserviceaccount.com")) {
        return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), { status: 200 });
      }
      if (target === "https://oauth2.googleapis.com/token") {
        const params = new URLSearchParams(String(init.body || ""));
        const assertion = params.get("assertion") || "";
        const payload = JSON.parse(Buffer.from(decodeBase64UrlToBytes(assertion.split(".")[1])).toString("utf8"));
        requestedScopes.push(payload.scope);
        const token = payload.scope.includes("identitytoolkit") ? "sa_admin_setup_token" : "sa_default_token";
        return new Response(JSON.stringify({ access_token: token, expires_in: 3600 }), { status: 200 });
      }
      if (target.includes("/documents/app_config/vynoza_admin_setup")) {
        if ((init.method || "GET") === "GET") {
          return setupDoc
            ? new Response(JSON.stringify(setupDoc), { status: 200 })
            : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
        }
        if ((init.method || "GET") === "PATCH" && target.includes("currentDocument.exists=false")) {
          const authHeader = String(init.headers?.authorization || "");
          if (!authHeader.includes("sa_admin_setup_token")) {
            return new Response(JSON.stringify({ error: { status: "PERMISSION_DENIED" } }), { status: 403 });
          }
          if (setupDoc) {
            return new Response(JSON.stringify({ error: { status: "ALREADY_EXISTS" } }), { status: 409 });
          }
          const parsed = JSON.parse(String(init.body || "{}"));
          setupDoc = {
            name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/app_config/vynoza_admin_setup`,
            fields: parsed.fields,
          };
          return new Response(JSON.stringify(setupDoc), { status: 200 });
        }
        return new Response(JSON.stringify({ error: { status: "PERMISSION_DENIED" } }), { status: 403 });
      }
      if (target.endsWith("/accounts:lookup")) {
        const reqBody = JSON.parse(String(init.body || "{}"));
        assert.deepEqual(reqBody.localId, [ownerUid]);
        return new Response(
          JSON.stringify({
            users: ownerAccountExists ? [{ localId: ownerUid, email: "legacy-unusable@vynoza.app" }] : [],
          }),
          { status: 200 }
        );
      }
      if (target.endsWith("/accounts:update") || target.endsWith("/accounts")) {
        const reqBody = JSON.parse(String(init.body || "{}"));
        identityMutations.push({ endpoint: target, body: reqBody });
        if (failWithEmailExistsOnce) {
          failWithEmailExistsOnce = false;
          return new Response(JSON.stringify({ error: { code: 400, message: "EMAIL_EXISTS" } }), { status: 400 });
        }
        return new Response(
          JSON.stringify({ localId: ownerUid, email: reqBody.email, emailVerified: true }),
          { status: 200 }
        );
      }
      if (target.includes(`/documents/users/${ownerUid}/sessions/inst_owner`)) {
        return new Response(
          JSON.stringify({
            fields: {
              userId: { stringValue: ownerUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          }),
          { status: 200 }
        );
      }
      if (target.includes(`/documents/users/${ordinaryUid}/sessions/inst_user`)) {
        return new Response(
          JSON.stringify({
            fields: {
              userId: { stringValue: ordinaryUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          }),
          { status: 200 }
        );
      }
      return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    };

    const env = {
      FIREBASE_PROJECT_ID: PROJECT_ID,
      FIRESTORE_DATABASE_ID: DATABASE_ID,
      FIREBASE_SERVICE_ACCOUNT_EMAIL: saEmail,
      FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
      LIBRARY_OWNER_UID: ownerUid,
      ADMIN_SETUP_PASSWORD: setupPassword,
      DB: createInMemoryD1(),
    };

    // 1. Setup status reports available before first-time completion
    const statusBeforeRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/status", { method: "POST" }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(statusBeforeRes.status, 200);
    const statusBefore = await statusBeforeRes.json();
    assert.equal(statusBefore.setupAvailable, true);
    assert.equal(statusBefore.setupCompleted, false);
    assert.equal(statusBefore.ownerConfigured, true);
    assert.equal(statusBefore.setupConfigured, true);

    // 2. Wrong username or wrong temp password is rejected; 5 failures trigger rate limiting
    const badUsernameRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/login", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.10" },
        body: JSON.stringify({ username: "notadmin", password: setupPassword }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(badUsernameRes.status, 401);
    assert.equal((await badUsernameRes.json()).code, "invalid_setup_credentials");

    for (let i = 0; i < 4; i += 1) {
      const wrongPassRes = await handleRequest(
        new Request("https://vynoza-push.workers.dev/music/admin/setup/login", {
          method: "POST",
          headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.10" },
          body: JSON.stringify({ username: "admin", password: `wrong-${i}` }),
        }),
        env,
        { fetchImpl: mockFetch, nowMs: () => nowMs }
      );
      assert.equal(wrongPassRes.status, 401);
    }

    const rateLimitedRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/login", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.10" },
        body: JSON.stringify({ username: "admin", password: setupPassword }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(rateLimitedRes.status, 429);
    assert.equal((await rateLimitedRes.json()).code, "setup_rate_limited");

    // 3. Valid "admin" + ADMIN_SETUP_PASSWORD succeeds (from unblocked client / after window) and returns setupToken
    const setupLoginRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/login", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.11" },
        body: JSON.stringify({ username: "admin", password: setupPassword }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(setupLoginRes.status, 200);
    const setupLoginBody = await setupLoginRes.json();
    assert.equal(setupLoginBody.ok, true);
    assert.equal(setupLoginBody.requiresPermanentAccountSetup, true);
    assert.ok(typeof setupLoginBody.setupToken === "string" && setupLoginBody.setupToken.includes("."));

    // 4. Forged token or ordinary user token cannot complete setup or alter LIBRARY_OWNER_UID
    const forgedCompleteRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/complete", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          setupToken: "forged.token",
          email: "attacker@vynoza.app",
          password: permanentPassword,
          confirmPassword: permanentPassword,
        }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(forgedCompleteRes.status, 401);
    assert.equal((await forgedCompleteRes.json()).code, "invalid_setup_token");

    // 5. Validation & EMAIL_EXISTS conflict return controlled responses without consuming setup lock
    const mismatchRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/complete", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          setupToken: setupLoginBody.setupToken,
          email: permanentEmail,
          password: permanentPassword,
          confirmPassword: "DifferentPassword!1",
        }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(mismatchRes.status, 400);
    assert.equal((await mismatchRes.json()).code, "password_mismatch");

    const emailConflictRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/complete", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          setupToken: setupLoginBody.setupToken,
          email: permanentEmail,
          password: permanentPassword,
          confirmPassword: permanentPassword,
        }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(emailConflictRes.status, 409);
    assert.equal((await emailConflictRes.json()).code, "email_already_exists");
    assert.equal(setupDoc, null);

    // 6. Valid completion updates the existing official owner UID via Identity Toolkit and locks setup permanently
    const completeRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/complete", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          setupToken: setupLoginBody.setupToken,
          email: permanentEmail,
          password: permanentPassword,
          confirmPassword: permanentPassword,
        }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(completeRes.status, 200);
    const completeBody = await completeRes.json();
    assert.equal(completeBody.setupCompleted, true);
    assert.equal(completeBody.accountLinked, true);
    assert.ok(requestedScopes.some((scope) => scope.includes("identitytoolkit")));
    const lastMutation = identityMutations[identityMutations.length - 1];
    assert.ok(lastMutation.endpoint.endsWith("/accounts:update"));
    assert.equal(lastMutation.body.localId, ownerUid);
    assert.equal(lastMutation.body.email, permanentEmail);
    assert.equal(setupDoc?.fields?.completed?.booleanValue, true);
    assert.equal(setupDoc?.fields?.setupDisabled?.booleanValue, true);

    // 7. Reset Worker memory caches (simulating cold isolate) and confirm permanent disablement & replay rejection
    resetWorkerCachesForTest();
    const statusAfterRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/status", { method: "POST" }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(statusAfterRes.status, 200);
    const statusAfter = await statusAfterRes.json();
    assert.equal(statusAfter.setupAvailable, false);
    assert.equal(statusAfter.setupCompleted, true);

    const oldCredsRejectedRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/login", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.12" },
        body: JSON.stringify({ username: "admin", password: setupPassword }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(oldCredsRejectedRes.status, 403);
    assert.equal((await oldCredsRejectedRes.json()).code, "admin_setup_completed");

    const replayRejectedRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/complete", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          setupToken: setupLoginBody.setupToken,
          email: "hijack@vynoza.app",
          password: permanentPassword,
          confirmPassword: permanentPassword,
        }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(replayRejectedRes.status, 403);
    assert.equal((await replayRejectedRes.json()).code, "admin_setup_completed");

    // 8. Also verify missing owner auth user path creates account strictly with localId = LIBRARY_OWNER_UID
    resetWorkerCachesForTest();
    setupDoc = null;
    ownerAccountExists = false;
    const secondLoginRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/login", {
        method: "POST",
        headers: { "content-type": "application/json", "cf-connecting-ip": "203.0.113.13" },
        body: JSON.stringify({ username: "admin", password: setupPassword }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    const secondLoginBody = await secondLoginRes.json();
    const createAccountRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/setup/complete", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({
          setupToken: secondLoginBody.setupToken,
          email: permanentEmail,
          password: permanentPassword,
          confirmPassword: permanentPassword,
        }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(createAccountRes.status, 200);
    const createMutation = identityMutations[identityMutations.length - 1];
    assert.ok(createMutation.endpoint.endsWith("/accounts"));
    assert.equal(createMutation.body.localId, ownerUid);

    // 9. Owner passes /music/admin/status while ordinary users remain strictly denied
    const ownerStatusRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/status", {
        method: "POST",
        headers: {
          authorization: `Bearer ${ownerJwt}`,
          "x-vynoza-installation-id": "inst_owner",
        },
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(ownerStatusRes.status, 200);
    assert.equal((await ownerStatusRes.json()).isOwner, true);

    const ordinaryStatusRes = await handleRequest(
      new Request("https://vynoza-push.workers.dev/music/admin/status", {
        method: "POST",
        headers: {
          authorization: `Bearer ${ordinaryJwt}`,
          "x-vynoza-installation-id": "inst_user",
        },
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );
    assert.equal(ordinaryStatusRes.status, 200);
    assert.equal((await ordinaryStatusRes.json()).isOwner, false);

    // 10. Diagnostic logs never leak passwords, setup tokens, emails, UIDs, or keys
    const serializedLogs = capturedLogs.join("\n");
    assert.ok(!serializedLogs.includes(setupPassword));
    assert.ok(!serializedLogs.includes(permanentPassword));
    assert.ok(!serializedLogs.includes(permanentEmail));
    assert.ok(!serializedLogs.includes(setupLoginBody.setupToken));
    assert.ok(!serializedLogs.includes(ownerUid));
    assert.ok(!serializedLogs.includes("BEGIN PRIVATE KEY"));
  } finally {
    console.error = origError;
    console.warn = origWarn;
  }
});

test("Worker private key parsing handles PKCS#8 PEM, escaped newlines, JSON snippets, rejects malformed/invalid Base64 cleanly, and verifies upload-signature + full upload flow", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const expectedPkcs8 = pemToPkcs8Bytes(fixtures.saPem);

  // 1. Valid unencrypted PKCS#8 PEM & escaped-newline / JSON-serialization variants
  const escapedSingle = fixtures.saPem.replace(/\n/g, "\\n");
  const escapedDouble = fixtures.saPem.replace(/\n/g, "\\\\n");
  const escapedTriple = fixtures.saPem.replace(/\n/g, "\\\\\\n");
  const crlfPem = fixtures.saPem.replace(/\n/g, "\r\n");
  const escapedCrlf = fixtures.saPem.replace(/\n/g, "\\r\\n");
  const jsonEscapedSlashAndPad = fixtures.saPem
    .replace(/\n/g, "\\n")
    .replace(/\//g, "\\/")
    .replace(/=/g, "\\u003d");
  const nestedSmartQuoted = `\uFEFF“"${escapedSingle}\\n"”,\u200B`;
  const partialJsonSnippet = `"private_key_id": "abc123", "private_key": "${jsonEscapedSlashAndPad}",`;
  const trailingCommaJson = `{ "type": "service_account", "private_key": "${escapedSingle}", }`;
  const singleLinePem = fixtures.saPem.replace(/\n/g, "");
  const base64WrappedJson = Buffer.from(
    JSON.stringify({ type: "service_account", private_key: fixtures.saPem }),
    "utf8"
  )
    .toString("base64")
    .replace(/=+$/, "");

  for (const [label, variant] of [
    ["standard LF PKCS#8 PEM", fixtures.saPem],
    ["CRLF PKCS#8 PEM", crlfPem],
    ["single-line PKCS#8 PEM", singleLinePem],
    ["escaped \\n", escapedSingle],
    ["double-escaped \\\\n", escapedDouble],
    ["triple-escaped \\\\\\n", escapedTriple],
    ["escaped \\r\\n", escapedCrlf],
    ["JSON-escaped \\/ and \\u003d", `"${jsonEscapedSlashAndPad}"`],
    ["BOM + smart/nested quotes + zero-width space", nestedSmartQuoted],
    ["partial JSON snippet", partialJsonSnippet],
    ["JSON object with trailing comma", trailingCommaJson],
    ["Base64-wrapped service-account JSON", base64WrappedJson],
  ]) {
    assert.deepEqual(pemToPkcs8Bytes(variant), expectedPkcs8, `Failed to normalize PEM variant: ${label}`);
  }

  // 2. Malformed keys & invalid Base64 cases produce typed ServiceAccountConfigError codes
  const malformedCases = [
    ["empty string", "   ", "service_account_key_missing"],
    ["empty PEM body", "-----BEGIN PRIVATE KEY-----\n   \n-----END PRIVATE KEY-----", "service_account_key_invalid_base64"],
    ["missing END marker", "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBg==", "service_account_key_truncated"],
    ["missing BEGIN marker", "MIIEvQIBADANBg==\n-----END PRIVATE KEY-----", "service_account_key_truncated"],
    [
      "swapped END and BEGIN markers",
      "-----END PRIVATE KEY-----\nMIIEvQIBADANBg==\n-----BEGIN PRIVATE KEY-----",
      "service_account_key_truncated",
    ],
    [
      "unsupported PUBLIC KEY PEM",
      "-----BEGIN PUBLIC KEY-----\nMIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8A\n-----END PUBLIC KEY-----",
      "service_account_key_unsupported_pem",
    ],
    [
      "unsupported EC PRIVATE KEY PEM",
      "-----BEGIN EC PRIVATE KEY-----\nMHQCAQEE\n-----END EC PRIVATE KEY-----",
      "service_account_key_unsupported_pem",
    ],
    [
      "invalid Base64 characters inside PEM (*)",
      "-----BEGIN PRIVATE KEY-----\nMIIEvQIB*DANBg==\n-----END PRIVATE KEY-----",
      "service_account_key_invalid_base64",
    ],
    [
      "Base64URL dashes/underscores inside PEM body",
      "-----BEGIN PRIVATE KEY-----\nMIIEvQ-B_DANBg==\n-----END PRIVATE KEY-----",
      "service_account_key_invalid_base64",
    ],
    [
      "mid-body Base64 padding =",
      "-----BEGIN PRIVATE KEY-----\nMIIE=vQIBADANBg==\n-----END PRIVATE KEY-----",
      "service_account_key_invalid_base64",
    ],
    [
      "impossible Base64 length mod 4 === 1",
      "-----BEGIN PRIVATE KEY-----\nABCDE\n-----END PRIVATE KEY-----",
      "service_account_key_invalid_base64",
    ],
    ["invalid JSON wrapper", "{not-valid-json", "service_account_key_json_invalid"],
  ];

  for (const [label, badPem, expectedCode] of malformedCases) {
    assert.throws(
      () => pemToPkcs8Bytes(badPem),
      (err) => err?.code === expectedCode,
      `Expected ${expectedCode} for malformed PEM case: ${label}`
    );
  }

  // 3. End-to-end /music/admin/upload-signature -> Cloudinary upload check -> /tracks/save -> /tracks/list
  //    using escaped '\n' secret and real RS256 cryptographic verification of the OAuth JWT assertion
  const ownerUid = "owner_uid_upload_test";
  const ordinaryUid = "ordinary_user_upload_test";
  const nowMs = 1_760_000_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const ownerJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, ownerUid, nowSec);
  const ordinaryJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, ordinaryUid, nowSec);
  const savedTracks = new Map();
  let verifiedOAuthAssertions = 0;

  const sha256Fake = "a1b2c3d4e5f6".repeat(5) + "abcd";
  const expectedTrackId = `vyz_${sha256Fake.slice(0, 24)}`;

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.includes("service_accounts/v1/jwk")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), { status: 200 });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      const params = new URLSearchParams(String(init.body || ""));
      assert.equal(params.get("grant_type"), "urn:ietf:params:oauth:grant-type:jwt-bearer");
      const assertion = params.get("assertion") || "";
      const parts = assertion.split(".");
      assert.equal(parts.length, 3);
      const header = JSON.parse(Buffer.from(decodeBase64UrlToBytes(parts[0])).toString("utf8"));
      const claims = JSON.parse(Buffer.from(decodeBase64UrlToBytes(parts[1])).toString("utf8"));
      assert.equal(header.alg, "RS256");
      assert.equal(claims.iss, "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com");
      assert.equal(claims.aud, "https://oauth2.googleapis.com/token");
      const sigOk = await crypto.subtle.verify(
        "RSASSA-PKCS1-v1_5",
        fixtures.saPublicKey,
        decodeBase64UrlToBytes(parts[2]),
        new TextEncoder().encode(`${parts[0]}.${parts[1]}`)
      );
      assert.equal(sigOk, true, "Service-account OAuth JWT assertion signature must verify cryptographically");
      verifiedOAuthAssertions += 1;
      return new Response(JSON.stringify({ access_token: "verified_sa_oauth_tok", expires_in: 3600 }), {
        status: 200,
      });
    }
    if (target.includes(`/documents/users/${ownerUid}/sessions/inst_owner_up`)) {
      return new Response(
        JSON.stringify({
          fields: {
            userId: { stringValue: ownerUid },
            revoked: { booleanValue: false },
            expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
            authTimeSec: { integerValue: String(nowSec - 10) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes(`/documents/users/${ordinaryUid}/sessions/inst_user_up`)) {
      return new Response(
        JSON.stringify({
          fields: {
            userId: { stringValue: ordinaryUid },
            revoked: { booleanValue: false },
            expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
            authTimeSec: { integerValue: String(nowSec - 10) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes(":runQuery")) {
      return new Response(JSON.stringify([]), { status: 200 });
    }
    if (target.includes("/documents/music_tracks?")) {
      return new Response(JSON.stringify({ documents: Array.from(savedTracks.values()) }), { status: 200 });
    }
    const trackMatch = target.match(/\/documents\/music_tracks\/([^/?]+)/);
    if (trackMatch) {
      const tid = decodeURIComponent(trackMatch[1]);
      if ((init.method || "GET") === "GET") {
        const doc = savedTracks.get(tid);
        return doc
          ? new Response(JSON.stringify(doc), { status: 200 })
          : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
      }
      if (init.method === "PATCH") {
        const parsed = JSON.parse(String(init.body || "{}"));
        const doc = {
          name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/music_tracks/${tid}`,
          fields: parsed.fields,
        };
        savedTracks.set(tid, doc);
        return new Response(JSON.stringify(doc), { status: 200 });
      }
    }
    return new Response("Not found", { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: `"${escapedSingle}\\n"`,
    CLOUDINARY_CLOUD_NAME: "idkq3e9l",
    CLOUDINARY_API_KEY: "cloud_api_key_test",
    CLOUDINARY_API_SECRET: "cloud_api_secret_test",
    LIBRARY_OWNER_UID: ownerUid,
  };

  // Unauthenticated caller -> 401
  const unauthSigRes = await handleRequest(
    new Request("https://vynoza-push.workers.dev/music/admin/upload-signature", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ publicId: expectedTrackId }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(unauthSigRes.status, 401);

  // Ordinary authenticated user -> 403 (server-side owner check preserved)
  const ordinarySigRes = await handleRequest(
    new Request("https://vynoza-push.workers.dev/music/admin/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ordinaryJwt}`,
        "x-vynoza-installation-id": "inst_user_up",
        "content-type": "application/json",
      },
      body: JSON.stringify({ publicId: expectedTrackId }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(ordinarySigRes.status, 403);
  assert.equal((await ordinarySigRes.json()).code, "music_admin_forbidden");
  assert.equal(verifiedOAuthAssertions, 1);

  // Authorized owner gets valid upload-signature
  const sigRes = await handleRequest(
    new Request("https://vynoza-push.workers.dev/music/admin/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner_up",
        "content-type": "application/json",
      },
      body: JSON.stringify({ publicId: expectedTrackId }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(sigRes.status, 200);
  const sigBody = await sigRes.json();
  assert.equal(sigBody.signed, true);
  assert.equal(sigBody.cloudName, "idkq3e9l");
  assert.equal(sigBody.folder, "vynoza/music");
  assert.equal(sigBody.publicId, expectedTrackId);
  assert.equal(sigBody.overwrite, "false");
  assert.equal(sigBody.resourceType, "video");
  assert.equal(sigBody.uploadEndpoint, "https://api.cloudinary.com/v1_1/idkq3e9l/video/upload");

  // Verify Cloudinary SHA-1 signature matches expected canonical sorted parameters
  const expectedToSign =
    `allowed_formats=${sigBody.allowedFormats}&folder=${sigBody.folder}&overwrite=${sigBody.overwrite}` +
    `&public_id=${sigBody.publicId}&timestamp=${sigBody.timestamp}cloud_api_secret_test`;
  const expectedDigest = Buffer.from(
    await crypto.subtle.digest("SHA-1", new TextEncoder().encode(expectedToSign))
  ).toString("hex");
  assert.equal(sigBody.signature, expectedDigest);

  // Complete upload flow: save track metadata -> list tracks
  const streamUrl = `https://res.cloudinary.com/idkq3e9l/video/upload/v1760000000/vynoza/music/${expectedTrackId}.mp3`;
  const saveRes = await handleRequest(
    new Request("https://vynoza-push.workers.dev/music/admin/tracks/save", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner_up",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        trackId: expectedTrackId,
        title: "Midnight Pulse",
        artistName: "VYNOZA Sound",
        genre: "Electronic",
        durationSeconds: 120,
        fileSizeBytes: 2_400_000,
        mimeType: "audio/mpeg",
        sha256: sha256Fake,
        streamUrl,
        cloudinaryPublicId: `vynoza/music/${expectedTrackId}`,
        published: true,
      }),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(saveRes.status, 200);
  const saveBody = await saveRes.json();
  assert.equal(saveBody.ok, true);
  assert.equal(saveBody.track.trackId, expectedTrackId);

  const listRes = await handleRequest(
    new Request("https://vynoza-push.workers.dev/music/admin/tracks/list", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner_up",
      },
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(listRes.status, 200);
  const listBody = await listRes.json();
  assert.equal(listBody.tracks.length, 1);
  assert.equal(listBody.tracks[0].trackId, expectedTrackId);
  assert.equal(listBody.tracks[0].streamUrl, streamUrl);
});

test("Cloudinary upload signing sorts params, normalizes secrets, passes mocked upload, and surfaces mocked 401 cleanly", async () => {
  resetWorkerCachesForTest();

  const cleanCloudName = "idkq3e9l";
  const cleanApiKey = "382910475612345";
  const cleanApiSecret = "AbCdEfGhIjKlMnOpQrStUvWxYz_1234";

  // 1. Secret normalization strips quotes, CR/LF, whitespace, BOM, and VAR= prefix
  const normalized = resolveCloudinaryConfig({
    CLOUDINARY_CLOUD_NAME: ` "CLOUDINARY_CLOUD_NAME=${cleanCloudName}"\r\n `,
    CLOUDINARY_API_KEY: `\uFEFF'${cleanApiKey}'\n`,
    CLOUDINARY_API_SECRET: `CLOUDINARY_API_SECRET="${cleanApiSecret}\r\n" `,
  });
  assert.equal(normalized.cloudName, cleanCloudName);
  assert.equal(normalized.apiKey, cleanApiKey);
  assert.equal(normalized.apiSecret, cleanApiSecret);
  assert.equal(normalized.configured, true);

  // Whitespace-only secrets must fail closed rather than passing truthy checks
  const blankConfig = resolveCloudinaryConfig({
    CLOUDINARY_CLOUD_NAME: "idkq3e9l",
    CLOUDINARY_API_KEY: "   \n ",
    CLOUDINARY_API_SECRET: '""',
  });
  assert.equal(blankConfig.configured, false);

  // 2. Official Cloudinary documentation SHA-1 test vector
  const officialVectorSig = await buildCloudinaryUploadSignature(
    {
      timestamp: 1315060510,
      public_id: "sample_image",
      eager: "w_400,h_300,c_pad|w_260,h_200,c_crop",
    },
    "abcd"
  );
  assert.equal(officialVectorSig, "bfd09f95f331f558cbd1320e67aa8d488770583e");

  // 3. Canonical parameter sorting & exclusion with exact VYNOZA ALLOWED_MUSIC_FORMATS
  const productionAllowedFormats = "aac,flac,m4a,mp3,ogg,opus,wav";
  const sortedSig = await buildCloudinaryUploadSignature(
    {
      timestamp: "1760000000",
      public_id: "vyz_test_01",
      overwrite: "false",
      folder: "vynoza/music",
      allowed_formats: productionAllowedFormats,
      api_key: cleanApiKey,
      file: "ignored_binary_data",
      resource_type: "video",
      cloud_name: cleanCloudName,
      signature: "ignored_old_sig",
      empty_ignored: "",
      null_ignored: null,
    },
    ` "${cleanApiSecret}\n" `
  );
  const expectedCanonical =
    `allowed_formats=${productionAllowedFormats}&folder=vynoza/music&overwrite=false` +
    `&public_id=vyz_test_01&timestamp=1760000000${cleanApiSecret}`;
  const expectedCanonicalSha1 = Buffer.from(
    await crypto.subtle.digest("SHA-1", new TextEncoder().encode(expectedCanonical))
  ).toString("hex");
  assert.equal(sortedSig, expectedCanonicalSha1);

  // Helper simulating Cloudinary's server-side SHA-1 verification for /upload and /destroy
  async function verifyMockCloudinaryRequest(paramsObj, activeServerSecret) {
    if (paramsObj.api_key !== cleanApiKey) {
      return { ok: false, status: 401, body: { error: { message: "Unknown API key" } } };
    }
    const excluded = new Set(["file", "api_key", "resource_type", "cloud_name", "signature"]);
    const pairs = Object.keys(paramsObj)
      .filter((k) => !excluded.has(k) && paramsObj[k] !== undefined && paramsObj[k] !== null && String(paramsObj[k]) !== "")
      .sort()
      .map((k) => `${k}=${paramsObj[k]}`);
    const expected = Buffer.from(
      await crypto.subtle.digest("SHA-1", new TextEncoder().encode(`${pairs.join("&")}${activeServerSecret}`))
    ).toString("hex");
    if (paramsObj.signature !== expected) {
      return {
        ok: false,
        status: 401,
        body: {
          error: {
            message: `Invalid Signature ${paramsObj.signature}. String to sign - '${pairs.join("&")}'.`,
          },
        },
      };
    }
    return {
      ok: true,
      status: 200,
      body: {
        secure_url: `https://res.cloudinary.com/${cleanCloudName}/video/upload/v1760000000/${paramsObj.folder ? `${paramsObj.folder}/` : ""}${paramsObj.public_id}.mp3`,
        public_id: paramsObj.folder ? `${paramsObj.folder}/${paramsObj.public_id}` : paramsObj.public_id,
        result: "ok",
      },
    };
  }

  // Reproduce the exact production 401 Invalid Signature error (exact 5 signing params)
  // Cause A: unnormalized trailing newline in CLOUDINARY_API_SECRET
  const unnormalizedSecretSig = Buffer.from(
    await crypto.subtle.digest(
      "SHA-1",
      new TextEncoder().encode(
        `allowed_formats=${productionAllowedFormats}&folder=vynoza/music&overwrite=false` +
          `&public_id=vyz_test_01&timestamp=1760000000${cleanApiSecret}\n`
      )
    )
  ).toString("hex");
  const rejectedUpload = await verifyMockCloudinaryRequest(
    {
      api_key: cleanApiKey,
      timestamp: "1760000000",
      signature: unnormalizedSecretSig,
      folder: "vynoza/music",
      public_id: "vyz_test_01",
      overwrite: "false",
      allowed_formats: productionAllowedFormats,
    },
    cleanApiSecret
  );
  assert.equal(rejectedUpload.status, 401);
  assert.equal(
    rejectedUpload.body.error.message,
    `Invalid Signature ${unnormalizedSecretSig}. String to sign - 'allowed_formats=${productionAllowedFormats}&folder=vynoza/music&overwrite=false&public_id=vyz_test_01&timestamp=1760000000'.`
  );

  // Cause B: valid api_key for cloud idkq3e9l paired with a mismatched/stale api_secret
  const mismatchedSecretUpload = await verifyMockCloudinaryRequest(
    {
      api_key: cleanApiKey,
      timestamp: "1760000000",
      signature: sortedSig,
      folder: "vynoza/music",
      public_id: "vyz_test_01",
      overwrite: "false",
      allowed_formats: productionAllowedFormats,
    },
    "stale_or_different_secret_for_same_cloud"
  );
  assert.equal(mismatchedSecretUpload.status, 401);
  assert.match(
    mismatchedSecretUpload.body.error.message,
    /Invalid Signature .*allowed_formats=aac,flac,m4a,mp3,ogg,opus,wav&folder=vynoza\/music&overwrite=false&public_id=vyz_test_01&timestamp=1760000000/
  );

  // 4. Full Worker -> Mocked Cloudinary flow with dirty secret formatting in Cloudflare env
  const nowMs = 1_760_000_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const ownerUid = "owner_cloud_sign_uid";
  const trackId = "vyz_sign_regression_01";
  const kid = "test-kid-cloud-sign";

  const rsaKeyPair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  );
  const publicJwk = await crypto.subtle.exportKey("jwk", rsaKeyPair.publicKey);
  const pkcs8 = await crypto.subtle.exportKey("pkcs8", rsaKeyPair.privateKey);
  const b64 = Buffer.from(pkcs8).toString("base64");
  const lines = b64.match(/.{1,64}/g) || [];
  const validPem = `-----BEGIN PRIVATE KEY-----\n${lines.join("\n")}\n-----END PRIVATE KEY-----`;

  const saKeyPair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  );
  const saPkcs8 = await crypto.subtle.exportKey("pkcs8", saKeyPair.privateKey);
  const saB64 = Buffer.from(saPkcs8).toString("base64");
  const saLines = saB64.match(/.{1,64}/g) || [];
  const saPem = `-----BEGIN PRIVATE KEY-----\n${saLines.join("\n")}\n-----END PRIVATE KEY-----`;

  async function makeJwt(uid, email) {
    const header = uint8ToB64Url(new TextEncoder().encode(JSON.stringify({ alg: "RS256", typ: "JWT", kid })));
    const payload = uint8ToB64Url(
      new TextEncoder().encode(
        JSON.stringify({
          iss: `https://securetoken.google.com/${PROJECT_ID}`,
          aud: PROJECT_ID,
          sub: uid,
          user_id: uid,
          email,
          iat: nowSec - 5,
          auth_time: nowSec - 5,
          exp: nowSec + 3600,
        })
      )
    );
    const sig = await crypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      rsaKeyPair.privateKey,
      new TextEncoder().encode(`${header}.${payload}`)
    );
    return `${header}.${payload}.${uint8ToB64Url(new Uint8Array(sig))}`;
  }

  const ownerJwt = await makeJwt(ownerUid, "owner@vynoza.app");
  let activeCloudinaryServerSecret = cleanApiSecret;

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.startsWith("https://www.googleapis.com/service_accounts/v1/jwk/")) {
      return new Response(JSON.stringify({ keys: [{ ...publicJwk, kid, use: "sig", alg: "RS256" }] }), {
        status: 200,
        headers: { "cache-control": "public, max-age=3600" },
      });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "oauth_cloud_sign", expires_in: 3600 }), { status: 200 });
    }
    if (target.includes(`/documents/users/${ownerUid}/sessions/inst_cloud_sign`)) {
      return new Response(
        JSON.stringify({
          fields: {
            userId: { stringValue: ownerUid },
            revoked: { booleanValue: false },
            expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
            authTimeSec: { integerValue: String(nowSec - 10) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes(`/documents/music_tracks/${trackId}`)) {
      return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    if (target === `https://api.cloudinary.com/v1_1/${cleanCloudName}/video/destroy`) {
      const form = Object.fromEntries(new URLSearchParams(String(init.body || "")));
      const check = await verifyMockCloudinaryRequest(form, activeCloudinaryServerSecret);
      return new Response(JSON.stringify(check.body), { status: check.status });
    }
    return new Response("Not found", { status: 404 });
  };

  const dirtyEnv = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
    CLOUDINARY_CLOUD_NAME: ` "${cleanCloudName}"\r\n`,
    CLOUDINARY_API_KEY: `  ${cleanApiKey}\n`,
    CLOUDINARY_API_SECRET: `CLOUDINARY_API_SECRET="${cleanApiSecret}"\r\n`,
    LIBRARY_OWNER_UID: ownerUid,
  };

  // Music upload signature works and passes mocked Cloudinary upload check
  const sigRes = await handleRequest(
    new Request("https://vynoza-push.workers.dev/music/admin/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_cloud_sign",
        "content-type": "application/json",
      },
      body: JSON.stringify({ publicId: trackId }),
    }),
    dirtyEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(sigRes.status, 200);
  const sigBody = await sigRes.json();
  assert.equal(sigBody.apiKey, cleanApiKey);
  assert.equal(sigBody.cloudName, cleanCloudName);
  assert.equal(sigBody.folder, "vynoza/music");

  // Simulate Android MediaStorageService sending exact multipart parameters to mocked Cloudinary
  const acceptedUpload = await verifyMockCloudinaryRequest(
    {
      api_key: sigBody.apiKey,
      timestamp: sigBody.timestamp,
      signature: sigBody.signature,
      folder: sigBody.folder,
      public_id: sigBody.publicId,
      overwrite: sigBody.overwrite,
      allowed_formats: sigBody.allowedFormats,
      file: "<audio-bytes>",
    },
    cleanApiSecret
  );
  assert.equal(acceptedUpload.status, 200);
  assert.equal(acceptedUpload.body.public_id, `vynoza/music/${trackId}`);

  // Existing video upload signature path (/media/upload-signature) continues to preserve vynoza/videos
  const videoSigRes = await handleRequest(
    new Request("https://vynoza-push.workers.dev/media/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_cloud_sign",
        "content-type": "application/json",
      },
      body: JSON.stringify({ visibility: "followers" }),
    }),
    dirtyEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(videoSigRes.status, 200);
  const videoSigBody = await videoSigRes.json();
  assert.equal(videoSigBody.signed, true);
  assert.equal(videoSigBody.folder, "vynoza/videos");
  assert.equal(videoSigBody.apiKey, cleanApiKey);
  const videoUploadCheck = await verifyMockCloudinaryRequest(
    {
      api_key: videoSigBody.apiKey,
      timestamp: videoSigBody.timestamp,
      signature: videoSigBody.signature,
      folder: videoSigBody.folder,
      type: videoSigBody.uploadType,
    },
    cleanApiSecret
  );
  assert.equal(videoUploadCheck.status, 200);

  // Whitespace-only CLOUDINARY_API_SECRET fails closed with 503 and does not leak secret values
  const missingCredRes = await handleRequest(
    new Request("https://vynoza-push.workers.dev/music/admin/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_cloud_sign",
        "content-type": "application/json",
      },
      body: JSON.stringify({ publicId: trackId }),
    }),
    { ...dirtyEnv, CLOUDINARY_API_SECRET: "   \n  " },
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(missingCredRes.status, 503);
  const missingCredBody = await missingCredRes.json();
  assert.equal(missingCredBody.code, "cloudinary_credentials_not_configured");
  assert.equal(JSON.stringify(missingCredBody).includes(cleanApiSecret), false);

  // Mocked Cloudinary 401 Invalid Signature (when server secret genuinely disagrees) propagates safely as 502
  activeCloudinaryServerSecret = "different_rotated_cloudinary_secret";
  const mismatchedDeleteRes = await handleRequest(
    new Request("https://vynoza-push.workers.dev/music/admin/delete", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_cloud_sign",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        trackId,
        publicId: `vynoza/music/${trackId}`,
      }),
    }),
    dirtyEnv,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(mismatchedDeleteRes.status, 502);
  const mismatchedDeleteBody = await mismatchedDeleteRes.json();
  assert.match(mismatchedDeleteBody.error, /401.*Invalid Signature/);
  assert.equal(JSON.stringify(mismatchedDeleteBody).includes(cleanApiSecret), false);
});

test("Admin User Management enforces owner verification, minimizes PII, supports search/filter/detail, and safely restricts/restores accounts", async () => {
  const nowMs = 1_760_000_500_000;
  const nowSec = Math.floor(nowMs / 1000);
  const ownerUid = "owner_users_mgmt_uid";
  const aliceUid = "user_alice_01";
  const bobUid = "user_bob_02";
  const carolUid = "user_carol_03";
  const kid = "test-kid-admin-users";

  const rsaKeyPair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  );
  const publicJwk = await crypto.subtle.exportKey("jwk", rsaKeyPair.publicKey);
  const saKeyPair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256",
    },
    true,
    ["sign", "verify"]
  );
  const saPkcs8 = await crypto.subtle.exportKey("pkcs8", saKeyPair.privateKey);
  const saB64 = Buffer.from(saPkcs8).toString("base64");
  const saPem = `-----BEGIN PRIVATE KEY-----\n${(saB64.match(/.{1,64}/g) || []).join("\n")}\n-----END PRIVATE KEY-----`;

  async function makeJwt(uid, email) {
    const header = uint8ToB64Url(new TextEncoder().encode(JSON.stringify({ alg: "RS256", typ: "JWT", kid })));
    const payload = uint8ToB64Url(
      new TextEncoder().encode(
        JSON.stringify({
          iss: `https://securetoken.google.com/${PROJECT_ID}`,
          aud: PROJECT_ID,
          sub: uid,
          user_id: uid,
          email,
          iat: nowSec - 5,
          auth_time: nowSec - 5,
          exp: nowSec + 3600,
        })
      )
    );
    const sig = await crypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      rsaKeyPair.privateKey,
      new TextEncoder().encode(`${header}.${payload}`)
    );
    return `${header}.${payload}.${uint8ToB64Url(new Uint8Array(sig))}`;
  }

  const ownerJwt = await makeJwt(ownerUid, "owner@vynoza.app");
  const nonOwnerJwt = await makeJwt(aliceUid, "alice@vynoza.app");

  const docBase = `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents`;
  const publicDocs = new Map([
    [
      ownerUid,
      {
        name: `${docBase}/users_public/${ownerUid}`,
        fields: {
          userId: { stringValue: ownerUid },
          username: { stringValue: "vynoza_owner" },
          displayName: { stringValue: "VYNOZA Owner" },
          followersCount: { integerValue: "50" },
          followingCount: { integerValue: "2" },
          videosCount: { integerValue: "4" },
          discoverable: { booleanValue: true },
          privateAccount: { booleanValue: false },
          createdAt: { timestampValue: "2025-01-01T00:00:00.000Z" },
        },
      },
    ],
    [
      aliceUid,
      {
        name: `${docBase}/users_public/${aliceUid}`,
        fields: {
          userId: { stringValue: aliceUid },
          username: { stringValue: "alice_creator" },
          displayName: { stringValue: "Alice Creator" },
          bio: { stringValue: "Making short films" },
          followersCount: { integerValue: "120" },
          followingCount: { integerValue: "15" },
          videosCount: { integerValue: "3" },
          discoverable: { booleanValue: true },
          privateAccount: { booleanValue: false },
          createdAt: { timestampValue: "2025-05-10T00:00:00.000Z" },
        },
      },
    ],
    [
      bobUid,
      {
        name: `${docBase}/users_public/${bobUid}`,
        fields: {
          userId: { stringValue: bobUid },
          username: { stringValue: "bob_beats" },
          displayName: { stringValue: "Bob Beats" },
          followersCount: { integerValue: "40" },
          followingCount: { integerValue: "20" },
          videosCount: { integerValue: "1" },
          discoverable: { booleanValue: true },
          privateAccount: { booleanValue: false },
          createdAt: { timestampValue: "2025-06-15T00:00:00.000Z" },
        },
      },
    ],
    [
      carolUid,
      {
        name: `${docBase}/users_public/${carolUid}`,
        fields: {
          userId: { stringValue: carolUid },
          username: { stringValue: "carol_drama" },
          displayName: { stringValue: "Carol Drama" },
          followersCount: { integerValue: "88" },
          followingCount: { integerValue: "9" },
          videosCount: { integerValue: "2" },
          discoverable: { booleanValue: false },
          privateAccount: { booleanValue: true },
          createdAt: { timestampValue: "2025-07-01T00:00:00.000Z" },
        },
      },
    ],
  ]);

  const privateDocs = new Map([
    [
      aliceUid,
      {
        name: `${docBase}/users/${aliceUid}`,
        fields: {
          userId: { stringValue: aliceUid },
          email: { stringValue: "alice@vynoza.app" },
          dateOfBirth: { stringValue: "1998-04-12" },
          phoneNumber: { stringValue: "+15551234567" },
          passwordHash: { stringValue: "secret_hash_should_never_leak" },
          accountTier: { stringValue: "creator" },
        },
      },
    ],
    [
      bobUid,
      {
        name: `${docBase}/users/${bobUid}`,
        fields: {
          userId: { stringValue: bobUid },
          email: { stringValue: "bob@vynoza.app" },
          dateOfBirth: { stringValue: "1995-08-22" },
          accountTier: { stringValue: "standard" },
        },
      },
    ],
    [
      carolUid,
      {
        name: `${docBase}/users/${carolUid}`,
        fields: {
          userId: { stringValue: carolUid },
          email: { stringValue: "carol@vynoza.app" },
          accountTier: { stringValue: "standard" },
        },
      },
    ],
  ]);

  const statusDocs = new Map([
    [
      carolUid,
      {
        name: `${docBase}/admin_user_status/${carolUid}`,
        fields: {
          userId: { stringValue: carolUid },
          status: { stringValue: "restricted" },
          restricted: { booleanValue: true },
          reason: { stringValue: "Spam activity" },
          restrictedAt: { timestampValue: "2025-08-01T00:00:00.000Z" },
          restrictedByUid: { stringValue: ownerUid },
        },
      },
    ],
  ]);

  const reportDocs = [
    {
      name: `${docBase}/user_reports/rep_bob_01`,
      fields: {
        targetUserId: { stringValue: bobUid },
        reporterUserId: { stringValue: aliceUid },
        reason: { stringValue: "Inappropriate caption" },
        status: { stringValue: "open" },
        createdAt: { timestampValue: "2025-08-02T00:00:00.000Z" },
      },
    },
  ];

  const videoDocs = [
    {
      name: `${docBase}/videos/vid_bob_pub_1`,
      fields: {
        authorId: { stringValue: bobUid },
        caption: { stringValue: "Studio beat drop" },
        visibility: { stringValue: "public" },
        status: { stringValue: "ready" },
        likesCount: { integerValue: "14" },
        commentsCount: { integerValue: "3" },
        sharesCount: { integerValue: "1" },
        playbackUrl: { stringValue: "https://cdn.example/vid_bob_pub_1.mp4" },
        createdAt: { timestampValue: "2025-07-20T00:00:00.000Z" },
      },
    },
  ];

  const sessionsByUid = new Map([
    [
      ownerUid,
      new Map([
        [
          "inst_owner_users",
          {
            name: `${docBase}/users/${ownerUid}/sessions/inst_owner_users`,
            fields: {
              userId: { stringValue: ownerUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          },
        ],
      ]),
    ],
    [
      aliceUid,
      new Map([
        [
          "inst_alice_users",
          {
            name: `${docBase}/users/${aliceUid}/sessions/inst_alice_users`,
            fields: {
              userId: { stringValue: aliceUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          },
        ],
      ]),
    ],
    [
      bobUid,
      new Map([
        [
          "inst_bob_phone",
          {
            name: `${docBase}/users/${bobUid}/sessions/inst_bob_phone`,
            fields: {
              userId: { stringValue: bobUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          },
        ],
      ]),
    ],
  ]);

  const authDisabledByUid = new Map([[carolUid, true]]);
  const identityUpdateCalls = [];
  let failAuthLookup = false;

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    const method = (init.method || "GET").toUpperCase();

    if (target.startsWith("https://www.googleapis.com/service_accounts/v1/jwk/")) {
      return new Response(JSON.stringify({ keys: [{ ...publicJwk, kid, use: "sig", alg: "RS256" }] }), {
        status: 200,
        headers: { "cache-control": "public, max-age=3600" },
      });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "oauth_admin_users_test", expires_in: 3600 }), { status: 200 });
    }
    if (target.includes("/accounts:lookup")) {
      if (failAuthLookup) {
        return new Response(JSON.stringify({ error: { message: "PERMISSION_DENIED" } }), { status: 403 });
      }
      const reqBody = JSON.parse(String(init.body || "{}"));
      const localIds = Array.isArray(reqBody.localId) ? reqBody.localId : [];
      const users = localIds
        .filter((uid) => publicDocs.has(uid))
        .map((uid) => ({
          localId: uid,
          email: privateDocs.get(uid)?.fields?.email?.stringValue || `${uid}@vynoza.app`,
          emailVerified: true,
          disabled: Boolean(authDisabledByUid.get(uid)),
          createdAt: String(Date.parse(publicDocs.get(uid)?.fields?.createdAt?.timestampValue || "2025-01-01T00:00:00.000Z")),
          lastLoginAt: String(nowMs - 60_000),
        }));
      return new Response(JSON.stringify({ users }), { status: 200 });
    }
    if (target.includes("/accounts:update")) {
      const reqBody = JSON.parse(String(init.body || "{}"));
      identityUpdateCalls.push(reqBody);
      authDisabledByUid.set(reqBody.localId, Boolean(reqBody.disableUser));
      return new Response(JSON.stringify({ localId: reqBody.localId, disabled: Boolean(reqBody.disableUser) }), {
        status: 200,
      });
    }
    if (target.includes("/documents:runQuery")) {
      const reqBody = JSON.parse(String(init.body || "{}"));
      const colId = reqBody?.structuredQuery?.from?.[0]?.collectionId;
      if (colId === "videos") {
        return new Response(JSON.stringify(videoDocs.map((document) => ({ document }))), { status: 200 });
      }
      if (colId === "user_reports") {
        const targetUid = reqBody?.structuredQuery?.where?.fieldFilter?.value?.stringValue;
        const matched = reportDocs.filter((d) => d.fields.targetUserId.stringValue === targetUid);
        return new Response(JSON.stringify(matched.map((document) => ({ document }))), { status: 200 });
      }
      return new Response(JSON.stringify([]), { status: 200 });
    }

    const sessionDocMatch = target.match(/\/documents\/users\/([^/]+)\/sessions\/([^/?]+)/);
    if (sessionDocMatch) {
      const [, uid, sid] = sessionDocMatch;
      const map = sessionsByUid.get(uid) || new Map();
      if (method === "PATCH") {
        const patchBody = JSON.parse(String(init.body || "{}"));
        const existing = map.get(sid) || { name: `${docBase}/users/${uid}/sessions/${sid}`, fields: {} };
        const updated = { ...existing, fields: { ...existing.fields, ...patchBody.fields } };
        map.set(sid, updated);
        sessionsByUid.set(uid, map);
        return new Response(JSON.stringify(updated), { status: 200 });
      }
      const doc = map.get(sid);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }

    const sessionListMatch = target.match(/\/documents\/users\/([^/]+)\/sessions(\?|$)/);
    if (sessionListMatch) {
      const uid = sessionListMatch[1];
      const map = sessionsByUid.get(uid) || new Map();
      return new Response(JSON.stringify({ documents: Array.from(map.values()) }), { status: 200 });
    }

    const statusDocMatch = target.match(/\/documents\/admin_user_status\/([^/?]+)/);
    if (statusDocMatch) {
      const uid = statusDocMatch[1];
      if (method === "PATCH") {
        const patchBody = JSON.parse(String(init.body || "{}"));
        const existing = statusDocs.get(uid) || { name: `${docBase}/admin_user_status/${uid}`, fields: {} };
        const updated = { ...existing, fields: { ...existing.fields, ...patchBody.fields } };
        statusDocs.set(uid, updated);
        return new Response(JSON.stringify(updated), { status: 200 });
      }
      const doc = statusDocs.get(uid);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }

    if (target.includes("/documents/users_public?")) {
      return new Response(JSON.stringify({ documents: Array.from(publicDocs.values()) }), { status: 200 });
    }
    const pubDocMatch = target.match(/\/documents\/users_public\/([^/?]+)/);
    if (pubDocMatch) {
      const doc = publicDocs.get(pubDocMatch[1]);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    if (target.includes("/documents/users?")) {
      return new Response(JSON.stringify({ documents: Array.from(privateDocs.values()) }), { status: 200 });
    }
    const privDocMatch = target.match(/\/documents\/users\/([^/?]+)/);
    if (privDocMatch) {
      const doc = privateDocs.get(privDocMatch[1]);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    if (target.includes("/documents/admin_user_status?")) {
      return new Response(JSON.stringify({ documents: Array.from(statusDocs.values()) }), { status: 200 });
    }
    if (target.includes("/documents/user_reports?")) {
      return new Response(JSON.stringify({ documents: reportDocs }), { status: 200 });
    }

    return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
    LIBRARY_OWNER_UID: ownerUid,
  };

  const callRoute = (path, jwt, instId, body, customEnv = env) =>
    handleRequest(
      new Request(`https://vynoza-push.workers.dev${path}`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${jwt}`,
          "x-vynoza-installation-id": instId,
          "content-type": "application/json",
        },
        body: JSON.stringify(body),
      }),
      customEnv,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  // 1. Non-owner is blocked with HTTP 403 on all 4 endpoints
  for (const [path, payload] of [
    ["/admin/users/list", {}],
    ["/admin/users/detail", { userId: bobUid }],
    ["/admin/users/restrict", { userId: bobUid, reason: "test" }],
    ["/admin/users/restore", { userId: carolUid }],
  ]) {
    const res = await callRoute(path, nonOwnerJwt, "inst_alice_users", payload);
    assert.equal(res.status, 403, `Expected 403 for non-owner on ${path}`);
  }

  // 2. Unconfigured LIBRARY_OWNER_UID fails closed with HTTP 503
  const unconfiguredRes = await callRoute("/admin/users/list", ownerJwt, "inst_owner_users", {}, {
    ...env,
    LIBRARY_OWNER_UID: "",
  });
  assert.equal(unconfiguredRes.status, 503);

  // 3. Owner lists users with accurate metrics and zero leaked sensitive PII
  const listRes = await callRoute("/admin/users/list", ownerJwt, "inst_owner_users", { limit: 10, offset: 0 });
  assert.equal(listRes.status, 200);
  const listBody = await listRes.json();
  assert.equal(listBody.totalUsers, 4);
  assert.equal(listBody.activeUsers, 3);
  assert.equal(listBody.restrictedUsers, 1);
  assert.equal(listBody.reportedUsers, 1);
  assert.equal(listBody.hasReportsData, true);
  assert.equal(listBody.authLookupAvailable, true);
  const rawListJson = JSON.stringify(listBody);
  assert.equal(rawListJson.includes("1998-04-12"), false);
  assert.equal(rawListJson.includes("+15551234567"), false);
  assert.equal(rawListJson.includes("secret_hash_should_never_leak"), false);

  // 4. Search by email & filter by reported/restricted
  const searchRes = await callRoute("/admin/users/list", ownerJwt, "inst_owner_users", { query: "alice@vynoza" });
  const searchBody = await searchRes.json();
  assert.equal(searchBody.filteredTotal, 1);
  assert.equal(searchBody.users[0].uid, aliceUid);

  const reportedRes = await callRoute("/admin/users/list", ownerJwt, "inst_owner_users", { filter: "reported" });
  const reportedBody = await reportedRes.json();
  assert.equal(reportedBody.filteredTotal, 1);
  assert.equal(reportedBody.users[0].uid, bobUid);
  assert.equal(reportedBody.users[0].reportsCount, 1);

  // 5. Detail endpoint returns public posts & reports, 400 on invalid ID, 404 on unknown user
  const detailRes = await callRoute("/admin/users/detail", ownerJwt, "inst_owner_users", { userId: bobUid });
  assert.equal(detailRes.status, 200);
  const detailBody = await detailRes.json();
  assert.equal(detailBody.user.uid, bobUid);
  assert.equal(detailBody.posts.length, 1);
  assert.equal(detailBody.posts[0].videoId, "vid_bob_pub_1");
  assert.equal(detailBody.reports.length, 1);

  assert.equal((await callRoute("/admin/users/detail", ownerJwt, "inst_owner_users", { userId: "bad/id" })).status, 400);
  assert.equal((await callRoute("/admin/users/detail", ownerJwt, "inst_owner_users", { userId: "missing_uid_99" })).status, 404);

  // 6. Restricting self returns 400; restricting Bob disables Auth, updates status, and revokes Bob's session
  const selfRestrictRes = await callRoute("/admin/users/restrict", ownerJwt, "inst_owner_users", { userId: ownerUid });
  assert.equal(selfRestrictRes.status, 400);
  assert.equal((await selfRestrictRes.json()).code, "cannot_modify_self");

  const restrictRes = await callRoute("/admin/users/restrict", ownerJwt, "inst_owner_users", {
    userId: bobUid,
    reason: "Harassment review",
  });
  assert.equal(restrictRes.status, 200);
  const restrictBody = await restrictRes.json();
  assert.equal(restrictBody.accountStatus, "restricted");
  assert.equal(restrictBody.authDisabled, true);
  assert.equal(authDisabledByUid.get(bobUid), true);
  assert.equal(statusDocs.get(bobUid)?.fields?.status?.stringValue, "restricted");
  assert.equal(sessionsByUid.get(bobUid)?.get("inst_bob_phone")?.fields?.revoked?.booleanValue, true);

  // 7. Restoring Bob re-enables Firebase Auth and marks status active
  const restoreRes = await callRoute("/admin/users/restore", ownerJwt, "inst_owner_users", { userId: bobUid });
  assert.equal(restoreRes.status, 200);
  const restoreBody = await restoreRes.json();
  assert.equal(restoreBody.accountStatus, "active");
  assert.equal(restoreBody.authDisabled, false);
  assert.equal(authDisabledByUid.get(bobUid), false);
  assert.equal(statusDocs.get(bobUid)?.fields?.status?.stringValue, "active");
  assert.equal(identityUpdateCalls.length, 2);

  // 8. Graceful fallback when Identity Toolkit lookup returns 403
  failAuthLookup = true;
  const fallbackRes = await callRoute("/admin/users/list", ownerJwt, "inst_owner_users", {});
  assert.equal(fallbackRes.status, 200);
  const fallbackBody = await fallbackRes.json();
  assert.equal(fallbackBody.authLookupAvailable, false);
  assert.equal(fallbackBody.totalUsers, 4);
});

test("Share landing pages escape HTML, block private/hidden video leakage, and validate IDs", async () => {
  resetWorkerCachesForTest();
  const { saPem } = await generateRsaTestFixtures();
  const nowMs = 1_760_100_000_000;
  const docBase = `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents`;

  const videoDocs = new Map([
    [
      "vid_public_xss",
      {
        name: `${docBase}/videos/vid_public_xss`,
        fields: {
          authorId: { stringValue: "creator_1" },
          authorUsername: { stringValue: "maryam<script>alert(1)</script>" },
          caption: { stringValue: "Watch this <b>clip</b> & <script>evil()</script>" },
          visibility: { stringValue: "public" },
          moderationHidden: { booleanValue: false },
        },
      },
    ],
    [
      "vid_hidden_secret",
      {
        name: `${docBase}/videos/vid_hidden_secret`,
        fields: {
          authorId: { stringValue: "creator_1" },
          authorUsername: { stringValue: "secret_author_name" },
          caption: { stringValue: "SECRET_HIDDEN_CAPTION_123" },
          visibility: { stringValue: "public" },
          moderationHidden: { booleanValue: true },
        },
      },
    ],
    [
      "vid_private_secret",
      {
        name: `${docBase}/videos/vid_private_secret`,
        fields: {
          authorId: { stringValue: "creator_1" },
          authorUsername: { stringValue: "private_author_name" },
          caption: { stringValue: "SECRET_PRIVATE_CAPTION_456" },
          visibility: { stringValue: "private" },
          moderationHidden: { booleanValue: false },
        },
      },
    ],
  ]);

  const publicDocs = new Map([
    [
      "creator_1",
      {
        name: `${docBase}/users_public/creator_1`,
        fields: {
          userId: { stringValue: "creator_1" },
          username: { stringValue: "maryam" },
          displayName: { stringValue: "Maryam <img src=x onerror=alert(1)>" },
          bio: { stringValue: "Creator bio & <script>steal()</script>" },
          privateAccount: { booleanValue: false },
        },
      },
    ],
    [
      "creator_private",
      {
        name: `${docBase}/users_public/creator_private`,
        fields: {
          userId: { stringValue: "creator_private" },
          username: { stringValue: "hidden_user" },
          displayName: { stringValue: "PRIVATE_REAL_NAME_789" },
          bio: { stringValue: "PRIVATE_BIO_SECRET_789" },
          privateAccount: { booleanValue: true },
        },
      },
    ],
  ]);

  const mockFetch = async (url) => {
    const target = String(url);
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "oauth_share_test", expires_in: 3600 }), { status: 200 });
    }
    const vidMatch = target.match(/\/documents\/videos\/([^/?]+)/);
    if (vidMatch) {
      const doc = videoDocs.get(decodeURIComponent(vidMatch[1]));
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    const pubMatch = target.match(/\/documents\/users_public\/([^/?]+)/);
    if (pubMatch) {
      const doc = publicDocs.get(decodeURIComponent(pubMatch[1]));
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
  };

  const getPage = (path) =>
    handleRequest(new Request(`https://vynoza-push.workers.dev${path}`, { method: "GET" }), env, {
      fetchImpl: mockFetch,
      nowMs: () => nowMs,
    });

  // Public video escapes XSS and includes Open in VYNOZA intent link
  const pubVidRes = await getPage("/v/vid_public_xss");
  assert.equal(pubVidRes.status, 200);
  const pubVidHtml = await pubVidRes.text();
  assert.equal(pubVidHtml.includes("Open in VYNOZA"), true);
  assert.equal(pubVidHtml.includes("intent://video/vid_public_xss"), true);
  assert.equal(pubVidHtml.includes("<script>"), false);
  assert.equal(pubVidHtml.includes("&lt;script&gt;evil()&lt;/script&gt;"), true);
  assert.equal(pubVidRes.headers.get("x-content-type-options"), "nosniff");
  assert.equal(pubVidRes.headers.get("referrer-policy"), "no-referrer");

  // Public profile escapes XSS
  const pubProfRes = await getPage("/u/creator_1");
  assert.equal(pubProfRes.status, 200);
  const pubProfHtml = await pubProfRes.text();
  assert.equal(pubProfHtml.includes("intent://user/creator_1"), true);
  assert.equal(pubProfHtml.includes("<script>"), false);
  assert.equal(pubProfHtml.includes("<img src=x"), false);
  assert.equal(pubProfHtml.includes("&lt;img src=x"), true);

  // Private & moderation-hidden videos do not leak caption or author
  const hiddenRes = await getPage("/v/vid_hidden_secret");
  assert.equal(hiddenRes.status, 200);
  const hiddenHtml = await hiddenRes.text();
  assert.equal(hiddenHtml.includes("SECRET_HIDDEN_CAPTION_123"), false);
  assert.equal(hiddenHtml.includes("secret_author_name"), false);

  const privateRes = await getPage("/v/vid_private_secret");
  assert.equal(privateRes.status, 200);
  const privateHtml = await privateRes.text();
  assert.equal(privateHtml.includes("SECRET_PRIVATE_CAPTION_456"), false);
  assert.equal(privateHtml.includes("private_author_name"), false);

  // Private profile does not leak displayName or bio
  const privProfRes = await getPage("/u/creator_private");
  assert.equal(privProfRes.status, 200);
  const privProfHtml = await privProfRes.text();
  assert.equal(privProfHtml.includes("PRIVATE_REAL_NAME_789"), false);
  assert.equal(privProfHtml.includes("PRIVATE_BIO_SECRET_789"), false);

  // Invalid ID returns 400; missing doc returns 404
  assert.equal((await getPage("/v/bad$id!")).status, 400);
  assert.equal((await getPage("/v/missing_vid_404")).status, 404);
  assert.equal((await getPage("/u/missing_user_404")).status, 404);
});

test("Report submission and Admin Moderation Console enforce auth, rate limits, reversible video hide/restore, user actions, and audit logging", async () => {
  resetWorkerCachesForTest();
  const { firebasePrivateKey, firebasePublicJwk, saPem } = await generateRsaTestFixtures();
  const nowMs = 1_760_200_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const docBase = `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents`;

  const ownerUid = "owner_mod_1";
  const reporterUid = "reporter_mod_1";
  const targetUid = "creator_mod_1";

  const ownerJwt = await signFirebaseJwt(firebasePrivateKey, ownerUid, nowSec);
  const reporterJwt = await signFirebaseJwt(firebasePrivateKey, reporterUid, nowSec);

  const sessionsByUid = new Map([
    [
      ownerUid,
      new Map([
        [
          "inst_owner_mod",
          {
            name: `${docBase}/users/${ownerUid}/sessions/inst_owner_mod`,
            fields: {
              userId: { stringValue: ownerUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          },
        ],
      ]),
    ],
    [
      reporterUid,
      new Map([
        [
          "inst_rep_mod",
          {
            name: `${docBase}/users/${reporterUid}/sessions/inst_rep_mod`,
            fields: {
              userId: { stringValue: reporterUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          },
        ],
      ]),
    ],
    [
      targetUid,
      new Map([
        [
          "inst_target_mod",
          {
            name: `${docBase}/users/${targetUid}/sessions/inst_target_mod`,
            fields: {
              userId: { stringValue: targetUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          },
        ],
      ]),
    ],
  ]);

  const publicDocs = new Map([
    [
      targetUid,
      {
        name: `${docBase}/users_public/${targetUid}`,
        fields: {
          userId: { stringValue: targetUid },
          username: { stringValue: "target_creator" },
          displayName: { stringValue: "Target Creator" },
        },
      },
    ],
    [
      reporterUid,
      {
        name: `${docBase}/users_public/${reporterUid}`,
        fields: {
          userId: { stringValue: reporterUid },
          username: { stringValue: "reporter_user" },
          displayName: { stringValue: "Reporter User" },
        },
      },
    ],
  ]);

  const videoDocs = new Map([
    [
      "vid_target_1",
      {
        name: `${docBase}/videos/vid_target_1`,
        fields: {
          authorId: { stringValue: targetUid },
          authorUsername: { stringValue: "target_creator" },
          caption: { stringValue: "Reported public video" },
          visibility: { stringValue: "followers" },
          moderationHidden: { booleanValue: false },
        },
      },
    ],
  ]);

  const reportDocs = new Map();
  const auditLogs = new Map();
  const statusDocs = new Map();
  const authDisabledByUid = new Map();

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    const method = (init.method || "GET").toUpperCase();

    if (target.startsWith("https://www.googleapis.com/service_accounts/v1/jwk/")) {
      return new Response(JSON.stringify({ keys: [{ ...firebasePublicJwk, kid: "test_kid_1", use: "sig", alg: "RS256" }] }), {
        status: 200,
        headers: { "cache-control": "public, max-age=3600" },
      });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "oauth_mod_test", expires_in: 3600 }), { status: 200 });
    }
    if (target.includes("/accounts:lookup")) {
      const reqBody = JSON.parse(String(init.body || "{}"));
      const localIds = Array.isArray(reqBody.localId) ? reqBody.localId : [];
      const users = localIds.map((uid) => ({
        localId: uid,
        email: `${uid}@vynoza.app`,
        disabled: Boolean(authDisabledByUid.get(uid)),
      }));
      return new Response(JSON.stringify({ users }), { status: 200 });
    }
    if (target.includes("/accounts:update")) {
      const reqBody = JSON.parse(String(init.body || "{}"));
      authDisabledByUid.set(reqBody.localId, Boolean(reqBody.disableUser));
      return new Response(JSON.stringify({ localId: reqBody.localId, disabled: Boolean(reqBody.disableUser) }), { status: 200 });
    }
    if (target.includes("/documents:runQuery")) {
      const reqBody = JSON.parse(String(init.body || "{}"));
      const colId = reqBody?.structuredQuery?.from?.[0]?.collectionId;
      if (colId === "user_reports") {
        const filterField = reqBody?.structuredQuery?.where?.fieldFilter?.field?.fieldPath;
        const filterValue = reqBody?.structuredQuery?.where?.fieldFilter?.value?.stringValue;
        const matched = Array.from(reportDocs.values()).filter((d) =>
          !filterField ? true : d.fields?.[filterField]?.stringValue === filterValue
        );
        return new Response(JSON.stringify(matched.map((document) => ({ document }))), { status: 200 });
      }
      return new Response(JSON.stringify([]), { status: 200 });
    }

    const sessionDocMatch = target.match(/\/documents\/users\/([^/]+)\/sessions\/([^/?]+)/);
    if (sessionDocMatch) {
      const [, uid, sid] = sessionDocMatch;
      const map = sessionsByUid.get(uid) || new Map();
      if (method === "PATCH") {
        const patchBody = JSON.parse(String(init.body || "{}"));
        const existing = map.get(sid) || { name: `${docBase}/users/${uid}/sessions/${sid}`, fields: {} };
        const updated = { ...existing, fields: { ...existing.fields, ...patchBody.fields } };
        map.set(sid, updated);
        sessionsByUid.set(uid, map);
        return new Response(JSON.stringify(updated), { status: 200 });
      }
      const doc = map.get(sid);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    const sessionListMatch = target.match(/\/documents\/users\/([^/]+)\/sessions(\?|$)/);
    if (sessionListMatch) {
      const map = sessionsByUid.get(sessionListMatch[1]) || new Map();
      return new Response(JSON.stringify({ documents: Array.from(map.values()) }), { status: 200 });
    }

    const repMatch = target.match(/\/documents\/user_reports\/([^/?]+)/);
    if (repMatch) {
      const rid = decodeURIComponent(repMatch[1]);
      if (method === "PATCH") {
        const patchBody = JSON.parse(String(init.body || "{}"));
        if (target.includes("currentDocument.exists=false") && reportDocs.has(rid)) {
          return new Response(JSON.stringify({ error: { status: "ALREADY_EXISTS" } }), { status: 409 });
        }
        const existing = reportDocs.get(rid) || { name: `${docBase}/user_reports/${rid}`, fields: {} };
        const updated = { ...existing, fields: { ...existing.fields, ...patchBody.fields } };
        reportDocs.set(rid, updated);
        return new Response(JSON.stringify(updated), { status: 200 });
      }
      const doc = reportDocs.get(rid);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    if (target.includes("/documents/user_reports?")) {
      return new Response(JSON.stringify({ documents: Array.from(reportDocs.values()) }), { status: 200 });
    }

    const auditMatch = target.match(/\/documents\/admin_audit_logs\/([^/?]+)/);
    if (auditMatch) {
      const aid = decodeURIComponent(auditMatch[1]);
      if (method === "PATCH") {
        const patchBody = JSON.parse(String(init.body || "{}"));
        const updated = { name: `${docBase}/admin_audit_logs/${aid}`, fields: patchBody.fields };
        auditLogs.set(aid, updated);
        return new Response(JSON.stringify(updated), { status: 200 });
      }
    }

    const statusMatch = target.match(/\/documents\/admin_user_status\/([^/?]+)/);
    if (statusMatch) {
      const uid = decodeURIComponent(statusMatch[1]);
      if (method === "PATCH") {
        const patchBody = JSON.parse(String(init.body || "{}"));
        const existing = statusDocs.get(uid) || { name: `${docBase}/admin_user_status/${uid}`, fields: {} };
        const updated = { ...existing, fields: { ...existing.fields, ...patchBody.fields } };
        statusDocs.set(uid, updated);
        return new Response(JSON.stringify(updated), { status: 200 });
      }
    }
    if (target.includes("/documents/admin_user_status?")) {
      return new Response(JSON.stringify({ documents: Array.from(statusDocs.values()) }), { status: 200 });
    }

    const vidMatch = target.match(/\/documents\/videos\/([^/?]+)/);
    if (vidMatch) {
      const vid = decodeURIComponent(vidMatch[1]);
      if (method === "PATCH") {
        const patchBody = JSON.parse(String(init.body || "{}"));
        const existing = videoDocs.get(vid);
        if (!existing) return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
        const updated = { ...existing, fields: { ...existing.fields, ...patchBody.fields } };
        videoDocs.set(vid, updated);
        return new Response(JSON.stringify(updated), { status: 200 });
      }
      const doc = videoDocs.get(vid);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    if (target.includes("/documents/videos?")) {
      return new Response(JSON.stringify({ documents: Array.from(videoDocs.values()) }), { status: 200 });
    }

    const pubMatch = target.match(/\/documents\/users_public\/([^/?]+)/);
    if (pubMatch) {
      const doc = publicDocs.get(decodeURIComponent(pubMatch[1]));
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    if (target.includes("/documents/users_public?")) {
      return new Response(JSON.stringify({ documents: Array.from(publicDocs.values()) }), { status: 200 });
    }

    return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
    LIBRARY_OWNER_UID: ownerUid,
  };

  const callRoute = (path, jwt, instId, body, customEnv = env) =>
    handleRequest(
      new Request(`https://vynoza-push.workers.dev${path}`, {
        method: "POST",
        headers: {
          ...(jwt ? { authorization: `Bearer ${jwt}` } : {}),
          ...(instId ? { "x-vynoza-installation-id": instId } : {}),
          "content-type": "application/json",
        },
        body: JSON.stringify(body),
      }),
      customEnv,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  // 1. Missing auth -> 401
  assert.equal((await callRoute("/reports/submit", null, null, { targetType: "user", targetUserId: targetUid, reason: "Spam" })).status, 401);

  // 2. Self-report -> 400
  assert.equal((await callRoute("/reports/submit", reporterJwt, "inst_rep_mod", { targetType: "user", targetUserId: reporterUid, reason: "Spam" })).status, 400);

  // 3. Invalid reason -> 400
  assert.equal((await callRoute("/reports/submit", reporterJwt, "inst_rep_mod", { targetType: "user", targetUserId: targetUid, reason: "Not a valid reason" })).status, 400);

  // 4. Target missing -> 404
  assert.equal((await callRoute("/reports/submit", reporterJwt, "inst_rep_mod", { targetType: "video", targetVideoId: "missing_vid_99", reason: "Spam" })).status, 404);

  // 5. Valid video report -> 201 with server-generated rep_ ID
  const submitRes = await callRoute("/reports/submit", reporterJwt, "inst_rep_mod", {
    targetType: "video",
    targetVideoId: "vid_target_1",
    reason: "Spam",
    details: "Repeated spam links",
  });
  assert.equal(submitRes.status, 201);
  const submitBody = await submitRes.json();
  assert.equal(submitBody.reportId.startsWith("rep_"), true);
  const videoReportId = submitBody.reportId;

  // 6. Duplicate active report -> 409
  const dupRes = await callRoute("/reports/submit", reporterJwt, "inst_rep_mod", {
    targetType: "video",
    targetVideoId: "vid_target_1",
    reason: "Spam",
  });
  assert.equal(dupRes.status, 409);

  // 7. Rate limit (>10 within 1 hour) -> 429
  for (let i = 0; i < 9; i += 1) {
    reportDocs.set(`rep_seed_${i}`, {
      name: `${docBase}/user_reports/rep_seed_${i}`,
      fields: {
        reportId: { stringValue: `rep_seed_${i}` },
        targetType: { stringValue: "user" },
        targetUserId: { stringValue: `other_user_${i}` },
        reporterUserId: { stringValue: reporterUid },
        reason: { stringValue: "Spam" },
        status: { stringValue: "dismissed" },
        createdAt: { timestampValue: new Date(nowMs - 60_000).toISOString() },
      },
    });
  }
  const rlRes = await callRoute("/reports/submit", reporterJwt, "inst_rep_mod", {
    targetType: "user",
    targetUserId: targetUid,
    reason: "Harassment or bullying",
  });
  assert.equal(rlRes.status, 429);

  // 8. Admin Moderation non-owner -> 403; missing LIBRARY_OWNER_UID -> 503
  assert.equal((await callRoute("/admin/moderation/list", reporterJwt, "inst_rep_mod", {})).status, 403);
  assert.equal((await callRoute("/admin/moderation/action", reporterJwt, "inst_rep_mod", { reportId: videoReportId, action: "dismiss" })).status, 403);
  assert.equal((await callRoute("/admin/moderation/list", ownerJwt, "inst_owner_mod", {}, { ...env, LIBRARY_OWNER_UID: "" })).status, 503);

  // 9. Owner lists moderation reports with accurate counts
  const listNewRes = await callRoute("/admin/moderation/list", ownerJwt, "inst_owner_mod", { status: "new" });
  assert.equal(listNewRes.status, 200);
  const listNewBody = await listNewRes.json();
  assert.equal(listNewBody.counts.new, 1);
  assert.equal(listNewBody.counts.dismissed, 9);
  assert.equal(listNewBody.reports.length, 1);
  assert.equal(listNewBody.reports[0].reportId, videoReportId);

  // 10. Hide video preserves previous visibility ("followers") and writes audit log
  const hideRes = await callRoute("/admin/moderation/action", ownerJwt, "inst_owner_mod", {
    reportId: videoReportId,
    action: "hide_video",
    note: "Hidden pending review",
  });
  assert.equal(hideRes.status, 200);
  const hideBody = await hideRes.json();
  assert.equal(hideBody.videoModerationHidden, true);
  assert.equal(hideBody.status, "actioned");
  assert.equal(videoDocs.get("vid_target_1").fields.visibility.stringValue, "private");
  assert.equal(videoDocs.get("vid_target_1").fields.moderationHidden.booleanValue, true);
  assert.equal(videoDocs.get("vid_target_1").fields.moderationPreviousVisibility.stringValue, "followers");

  // 11. Restore video restores original "followers" visibility
  const restoreVidRes = await callRoute("/admin/moderation/action", ownerJwt, "inst_owner_mod", {
    reportId: videoReportId,
    action: "restore_video",
    note: "False positive cleared",
  });
  assert.equal(restoreVidRes.status, 200);
  assert.equal((await restoreVidRes.json()).videoModerationHidden, false);
  assert.equal(videoDocs.get("vid_target_1").fields.visibility.stringValue, "followers");
  assert.equal(videoDocs.get("vid_target_1").fields.moderationHidden.booleanValue, false);

  // 12. Restrict & restore user via moderation console + mark_reviewed + dismiss + audit logs
  const restrictRes = await callRoute("/admin/moderation/action", ownerJwt, "inst_owner_mod", {
    reportId: videoReportId,
    action: "restrict_user",
    note: "Repeat violation",
  });
  assert.equal(restrictRes.status, 200);
  assert.equal(authDisabledByUid.get(targetUid), true);
  assert.equal(statusDocs.get(targetUid).fields.status.stringValue, "restricted");

  const restoreUserRes = await callRoute("/admin/moderation/action", ownerJwt, "inst_owner_mod", {
    reportId: videoReportId,
    action: "restore_user",
  });
  assert.equal(restoreUserRes.status, 200);
  assert.equal(authDisabledByUid.get(targetUid), false);

  const reviewRes = await callRoute("/admin/moderation/action", ownerJwt, "inst_owner_mod", {
    reportId: videoReportId,
    action: "mark_reviewed",
  });
  assert.equal(reviewRes.status, 200);
  assert.equal((await reviewRes.json()).status, "reviewed");

  const dismissRes = await callRoute("/admin/moderation/action", ownerJwt, "inst_owner_mod", {
    reportId: videoReportId,
    action: "dismiss",
  });
  assert.equal(dismissRes.status, 200);
  assert.equal((await dismissRes.json()).status, "dismissed");

  assert.equal(auditLogs.size, 6);
});

test("Official owner verified badge uses LIBRARY_OWNER_UID exclusively, ignores @vynoza impersonators, syncs users_public, and fails closed", async () => {
  resetWorkerCachesForTest();
  const { firebasePrivateKey, firebasePublicJwk, saPem } = await generateRsaTestFixtures();
  const nowMs = 1_760_300_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const docBase = `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents`;

  const realOwnerUid = "real_owner_uid_99";
  const imposterUid = "imposter_vynoza_uid";
  const viewerUid = "viewer_badge_1";

  const ownerJwt = await signFirebaseJwt(firebasePrivateKey, realOwnerUid, nowSec);
  const imposterJwt = await signFirebaseJwt(firebasePrivateKey, imposterUid, nowSec);
  const viewerJwt = await signFirebaseJwt(firebasePrivateKey, viewerUid, nowSec);

  const sessionsByUid = new Map([
    [
      realOwnerUid,
      new Map([
        [
          "inst_owner_b",
          {
            name: `${docBase}/users/${realOwnerUid}/sessions/inst_owner_b`,
            fields: {
              userId: { stringValue: realOwnerUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          },
        ],
      ]),
    ],
    [
      imposterUid,
      new Map([
        [
          "inst_imp_b",
          {
            name: `${docBase}/users/${imposterUid}/sessions/inst_imp_b`,
            fields: {
              userId: { stringValue: imposterUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          },
        ],
      ]),
    ],
    [
      viewerUid,
      new Map([
        [
          "inst_view_b",
          {
            name: `${docBase}/users/${viewerUid}/sessions/inst_view_b`,
            fields: {
              userId: { stringValue: viewerUid },
              revoked: { booleanValue: false },
              expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
              authTimeSec: { integerValue: String(nowSec - 10) },
            },
          },
        ],
      ]),
    ],
  ]);

  const publicDocs = new Map([
    [
      realOwnerUid,
      {
        name: `${docBase}/users_public/${realOwnerUid}`,
        fields: {
          userId: { stringValue: realOwnerUid },
          username: { stringValue: "founder" },
          displayName: { stringValue: "Platform Founder" },
          discoverable: { booleanValue: true },
          privateAccount: { booleanValue: false },
          verifiedOwner: { booleanValue: false },
        },
      },
    ],
    [
      imposterUid,
      {
        name: `${docBase}/users_public/${imposterUid}`,
        fields: {
          userId: { stringValue: imposterUid },
          username: { stringValue: "vynoza" },
          displayName: { stringValue: "VYNOZA Official Fake" },
          discoverable: { booleanValue: true },
          privateAccount: { booleanValue: false },
          verifiedOwner: { booleanValue: true },
        },
      },
    ],
  ]);

  const videoDocs = new Map([
    [
      "vid_owner_1",
      {
        name: `${docBase}/videos/vid_owner_1`,
        fields: {
          authorId: { stringValue: realOwnerUid },
          authorUsername: { stringValue: "founder" },
          caption: { stringValue: "Official launch update" },
          visibility: { stringValue: "public" },
          moderationHidden: { booleanValue: false },
        },
      },
    ],
    [
      "vid_imposter_1",
      {
        name: `${docBase}/videos/vid_imposter_1`,
        fields: {
          authorId: { stringValue: imposterUid },
          authorUsername: { stringValue: "vynoza" },
          caption: { stringValue: "Imposter clip" },
          visibility: { stringValue: "public" },
          moderationHidden: { booleanValue: false },
        },
      },
    ],
  ]);

  const patchedBadgeEvents = [];

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    const method = (init.method || "GET").toUpperCase();

    if (target.startsWith("https://www.googleapis.com/service_accounts/v1/jwk/")) {
      return new Response(
        JSON.stringify({ keys: [{ ...firebasePublicJwk, kid: "test_kid_1", use: "sig", alg: "RS256" }] }),
        { status: 200, headers: { "cache-control": "public, max-age=3600" } }
      );
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "oauth_badge_test", expires_in: 3600 }), { status: 200 });
    }
    if (target.includes("/blocked")) {
      return target.includes("?")
        ? new Response(JSON.stringify({ documents: [] }), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }

    const sessionDocMatch = target.match(/\/documents\/users\/([^/]+)\/sessions\/([^/?]+)/);
    if (sessionDocMatch) {
      const [, uid, sid] = sessionDocMatch;
      const doc = sessionsByUid.get(uid)?.get(sid);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    const sessionListMatch = target.match(/\/documents\/users\/([^/]+)\/sessions(\?|$)/);
    if (sessionListMatch) {
      const map = sessionsByUid.get(sessionListMatch[1]) || new Map();
      return new Response(JSON.stringify({ documents: Array.from(map.values()) }), { status: 200 });
    }

    if (target.includes(":runQuery") && method === "POST") {
      const parsed = JSON.parse(String(init.body || "{}"));
      const fieldFilter = parsed?.structuredQuery?.where?.fieldFilter;
      const fieldPath = fieldFilter?.field?.fieldPath;
      if (fieldPath === "username") {
        const uname = fieldFilter?.value?.stringValue;
        const found = Array.from(publicDocs.values()).find((d) => d.fields?.username?.stringValue === uname);
        return new Response(JSON.stringify(found ? [{ document: found }] : []), { status: 200 });
      }
      if (fieldPath === "discoverable") {
        return new Response(
          JSON.stringify(Array.from(publicDocs.values()).map((document) => ({ document }))),
          { status: 200 }
        );
      }
      return new Response(JSON.stringify([]), { status: 200 });
    }

    const pubMatch = target.match(/\/documents\/users_public\/([^/?]+)/);
    if (pubMatch) {
      const uid = decodeURIComponent(pubMatch[1]);
      if (method === "PATCH") {
        const patchBody = JSON.parse(String(init.body || "{}"));
        const existing = publicDocs.get(uid);
        if (!existing) return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
        const nextVerified = patchBody.fields?.verifiedOwner?.booleanValue;
        patchedBadgeEvents.push({ uid, verifiedOwner: nextVerified, url: target });
        const updated = {
          ...existing,
          fields: { ...existing.fields, ...patchBody.fields },
        };
        publicDocs.set(uid, updated);
        return new Response(JSON.stringify(updated), { status: 200 });
      }
      const doc = publicDocs.get(uid);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }

    const vidMatch = target.match(/\/documents\/videos\/([^/?]+)/);
    if (vidMatch) {
      const doc = videoDocs.get(decodeURIComponent(vidMatch[1]));
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }

    return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
    LIBRARY_OWNER_UID: realOwnerUid,
  };

  const getPage = (path, customEnv = env) =>
    handleRequest(new Request(`https://vynoza-push.workers.dev${path}`, { method: "GET" }), customEnv, {
      fetchImpl: mockFetch,
      nowMs: () => nowMs,
    });

  const postJson = (path, jwt, instId, body, customEnv = env) =>
    handleRequest(
      new Request(`https://vynoza-push.workers.dev${path}`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${jwt}`,
          "x-vynoza-installation-id": instId,
          "content-type": "application/json",
        },
        body: JSON.stringify(body),
      }),
      customEnv,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  // 1. Share landing pages: real owner gets badge right beside @founder even when doc had verifiedOwner=false
  const ownerProfileHtml = await (await getPage(`/u/${realOwnerUid}`)).text();
  assert.equal(ownerProfileHtml.includes('aria-label="Verified VYNOZA owner"'), true);
  assert.equal(ownerProfileHtml.includes("#1D9BF0"), true);
  assert.equal(ownerProfileHtml.includes("@founder"), true);

  const ownerVideoHtml = await (await getPage("/v/vid_owner_1")).text();
  assert.equal(ownerVideoHtml.includes('aria-label="Verified VYNOZA owner"'), true);
  assert.equal(ownerVideoHtml.includes("#1D9BF0"), true);
  const handleIdx = ownerVideoHtml.indexOf("<span>@founder</span>");
  const badgeIdx = ownerVideoHtml.indexOf('aria-label="Verified VYNOZA owner"', handleIdx);
  const suffixIdx = ownerVideoHtml.indexOf("on VYNOZA", badgeIdx);
  assert.equal(handleIdx > -1 && badgeIdx > handleIdx && suffixIdx > badgeIdx, true);

  // 2. @vynoza imposter does NOT receive badge even with spoofed verifiedOwner=true in Firestore
  const impProfileHtml = await (await getPage(`/u/${imposterUid}`)).text();
  assert.equal(impProfileHtml.includes('class="verified-badge"'), false);
  assert.equal(impProfileHtml.includes("#1D9BF0"), false);

  const impVideoHtml = await (await getPage("/v/vid_imposter_1")).text();
  assert.equal(impVideoHtml.includes('class="verified-badge"'), false);
  assert.equal(impVideoHtml.includes("#1D9BF0"), false);

  // 3. Discover creators returns server-computed verifiedOwner and syncs mismatched Firestore docs
  const discoverRes = await postJson("/discover/creators", viewerJwt, "inst_view_b", {});
  assert.equal(discoverRes.status, 200);
  const discoverCreators = (await discoverRes.json()).creators;
  const founderItem = discoverCreators.find((c) => c.userId === realOwnerUid);
  const imposterItem = discoverCreators.find((c) => c.userId === imposterUid);
  assert.equal(founderItem.verifiedOwner, true);
  assert.equal(imposterItem.verifiedOwner, false);
  assert.equal(publicDocs.get(realOwnerUid).fields.verifiedOwner.booleanValue, true);
  assert.equal(publicDocs.get(imposterUid).fields.verifiedOwner.booleanValue, false);
  assert.equal(
    patchedBadgeEvents.some((e) => e.uid === realOwnerUid && e.verifiedOwner === true),
    true
  );
  assert.equal(
    patchedBadgeEvents.some((e) => e.uid === imposterUid && e.verifiedOwner === false),
    true
  );

  // 4. Discover username lookup mirrors exact trusted check
  const founderLookup = await (await postJson("/discover/username", viewerJwt, "inst_view_b", { username: "@founder" })).json();
  assert.equal(founderLookup.creator.verifiedOwner, true);
  const imposterLookup = await (await postJson("/discover/username", viewerJwt, "inst_view_b", { username: "@vynoza" })).json();
  assert.equal(imposterLookup.creator.verifiedOwner, false);

  // 5. /music/admin/status stamps verifiedOwner=true for owner and denies non-owner
  publicDocs.get(realOwnerUid).fields.verifiedOwner = { booleanValue: false };
  const adminStatusOwner = await postJson("/music/admin/status", ownerJwt, "inst_owner_b", {});
  assert.equal(adminStatusOwner.status, 200);
  assert.equal(publicDocs.get(realOwnerUid).fields.verifiedOwner.booleanValue, true);

  publicDocs.get(imposterUid).fields.verifiedOwner = { booleanValue: false };
  const adminStatusImp = await postJson("/music/admin/status", imposterJwt, "inst_imp_b", {});
  assert.equal(adminStatusImp.status, 200);
  assert.equal((await adminStatusImp.json()).isOwner, false);
  assert.equal(publicDocs.get(imposterUid).fields.verifiedOwner.booleanValue, false);

  // 6. Fail-closed when LIBRARY_OWNER_UID is empty
  const noOwnerEnv = { ...env, LIBRARY_OWNER_UID: "" };
  const noOwnerProfileHtml = await (await getPage(`/u/${realOwnerUid}`, noOwnerEnv)).text();
  assert.equal(noOwnerProfileHtml.includes('class="verified-badge"'), false);
  assert.equal(noOwnerProfileHtml.includes("#1D9BF0"), false);

  const noOwnerDiscover = await (await postJson("/discover/creators", viewerJwt, "inst_view_b", {}, noOwnerEnv)).json();
  assert.equal(noOwnerDiscover.creators.every((c) => c.verifiedOwner === false), true);
});

test("Smart App Updater diagnostics: auth, allowlisted report validation, rate limiting, and owner-only access", async () => {
  const nowMs = Date.parse("2026-12-20T12:00:00Z");
  const nowSec = Math.floor(nowMs / 1000);
  const ownerUid = "owner_upd_diag_1";
  const userUid = "user_upd_diag_2";

  const { privateKey: fbPriv, publicKey: fbPub } = await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"]
  );
  const fbJwk = await crypto.subtle.exportKey("jwk", fbPub);
  const { privateKey: saPriv } = await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"]
  );
  const saPkcs8 = await crypto.subtle.exportKey("pkcs8", saPriv);
  const saPem = [
    "-----BEGIN PRIVATE KEY-----",
    ...Buffer.from(saPkcs8).toString("base64").match(/.{1,64}/g),
    "-----END PRIVATE KEY-----",
  ].join("\n");

  const signJwt = async (uid) => {
    const toBase64Url = (buf) => Buffer.from(buf).toString("base64url");
    const header = toBase64Url(JSON.stringify({ alg: "RS256", typ: "JWT", kid: "upd_kid" }));
    const payload = toBase64Url(JSON.stringify({
      iss: `https://securetoken.google.com/${PROJECT_ID}`,
      aud: PROJECT_ID,
      sub: uid,
      user_id: uid,
      iat: nowSec - 60,
      exp: nowSec + 3600,
      auth_time: nowSec - 60,
    }));
    const input = new TextEncoder().encode(`${header}.${payload}`);
    const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", fbPriv, input);
    return `${header}.${payload}.${toBase64Url(new Uint8Array(sig))}`;
  };

  const ownerJwt = await signJwt(ownerUid);
  const userJwt = await signJwt(userUid);

  const sessions = new Map([
    [ownerUid, new Map([["inst_owner_u", { name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/${ownerUid}/sessions/inst_owner_u`, fields: { userId: { stringValue: ownerUid }, installationId: { stringValue: "inst_owner_u" }, revoked: { booleanValue: false }, authTimeSec: { integerValue: String(nowSec - 60) }, expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() } } }]])],
    [userUid, new Map([["inst_user_u", { name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/${userUid}/sessions/inst_user_u`, fields: { userId: { stringValue: userUid }, installationId: { stringValue: "inst_user_u" }, revoked: { booleanValue: false }, authTimeSec: { integerValue: String(nowSec - 60) }, expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() } } }]])],
  ]);

  const updateReports = new Map();
  let telemetrySummary = null;
  const auditLogs = [];

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    const method = (init.method || "GET").toUpperCase();

    if (target.startsWith("https://www.googleapis.com/service_accounts/v1/jwk/")) {
      return new Response(JSON.stringify({ keys: [{ ...fbJwk, kid: "upd_kid", use: "sig", alg: "RS256" }] }), { status: 200 });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "oauth_upd_test", expires_in: 3600 }), { status: 200 });
    }

    const sessionDocMatch = target.match(/\/documents\/users\/([^/]+)\/sessions\/([^/?]+)/);
    if (sessionDocMatch) {
      const [, uid, sid] = sessionDocMatch;
      const doc = sessions.get(uid)?.get(decodeURIComponent(sid));
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    const sessionListMatch = target.match(/\/documents\/users\/([^/]+)\/sessions(\?|$)/);
    if (sessionListMatch) {
      const map = sessions.get(sessionListMatch[1]) || new Map();
      return new Response(JSON.stringify({ documents: Array.from(map.values()) }), { status: 200 });
    }

    if (target.includes(":runQuery") && method === "POST") {
      const parsed = JSON.parse(String(init.body || "{}"));
      const col = parsed?.structuredQuery?.from?.[0]?.collectionId;
      if (col === "update_error_reports") {
        const uid = parsed?.structuredQuery?.where?.fieldFilter?.value?.stringValue;
        const rows = Array.from(updateReports.values())
          .filter((d) => d.fields?.reporterUserId?.stringValue === uid)
          .map((document) => ({ document }));
        return new Response(JSON.stringify(rows), { status: 200 });
      }
      return new Response(JSON.stringify([]), { status: 200 });
    }

    if (target.includes("/documents/update_telemetry_counters/summary")) {
      if (method === "PATCH") {
        const body = JSON.parse(String(init.body || "{}"));
        telemetrySummary = {
          name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/update_telemetry_counters/summary`,
          fields: { ...(telemetrySummary?.fields || {}), ...body.fields },
        };
        return new Response(JSON.stringify(telemetrySummary), { status: 200 });
      }
      return telemetrySummary
        ? new Response(JSON.stringify(telemetrySummary), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }

    const repListMatch = target.match(/\/documents\/update_error_reports(\?|$)/);
    if (repListMatch && method === "GET") {
      return new Response(JSON.stringify({ documents: Array.from(updateReports.values()) }), { status: 200 });
    }

    const repCreateMatch = target.match(/\/documents\/update_error_reports\?documentId=([^&]+)/);
    if (repCreateMatch && method === "POST") {
      const id = decodeURIComponent(repCreateMatch[1]);
      const body = JSON.parse(String(init.body || "{}"));
      const doc = { name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/update_error_reports/${id}`, fields: body.fields };
      updateReports.set(id, doc);
      return new Response(JSON.stringify(doc), { status: 200 });
    }

    const repDocMatch = target.match(/\/documents\/update_error_reports\/([^/?]+)/);
    if (repDocMatch) {
      const id = decodeURIComponent(repDocMatch[1]);
      if (method === "PATCH") {
        const body = JSON.parse(String(init.body || "{}"));
        const existing = updateReports.get(id);
        if (!existing) {
          if (target.includes("currentDocument.exists=false")) {
            const doc = { name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/update_error_reports/${id}`, fields: body.fields };
            updateReports.set(id, doc);
            return new Response(JSON.stringify(doc), { status: 200 });
          }
          return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
        }
        const updated = { ...existing, fields: { ...existing.fields, ...body.fields } };
        updateReports.set(id, updated);
        return new Response(JSON.stringify(updated), { status: 200 });
      }
      const existing = updateReports.get(id);
      return existing
        ? new Response(JSON.stringify(existing), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }

    if (target.includes("/documents/admin_audit_logs/") && method === "PATCH") {
      const body = JSON.parse(String(init.body || "{}"));
      auditLogs.push(body.fields);
      return new Response(JSON.stringify({ fields: body.fields }), { status: 200 });
    }

    return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "vynoza-push-worker@gen-lang-client-0304923032.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
    LIBRARY_OWNER_UID: ownerUid,
  };

  const postJson = (path, jwt, instId, body, customEnv = env) =>
    handleRequest(
      new Request(`https://vynoza-push.workers.dev${path}`, {
        method: "POST",
        headers: {
          ...(jwt ? { authorization: `Bearer ${jwt}` } : {}),
          ...(instId ? { "x-vynoza-installation-id": instId } : {}),
          "content-type": "application/json",
        },
        body: JSON.stringify(body),
      }),
      customEnv,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  const validReportPayload = {
    appVersionName: "1.0.16",
    appVersionCode: 17,
    androidVersion: "11",
    androidSdkInt: 30,
    deviceManufacturer: "Samsung",
    deviceModel: "SM-A525F",
    errorCategory: "certificate_tls",
    downloadStage: "download_apk",
    targetVersionName: "1.0.17",
    targetVersionCode: 18,
    timestampMs: nowMs,
    userDescription: "Stopped with certificate error on Wi-Fi.",
  };

  assert.equal((await postJson("/updates/diagnostics/event", null, null, { eventType: "attempt" })).status, 401);
  assert.equal((await postJson("/updates/diagnostics/report", null, null, validReportPayload)).status, 401);

  const evt1 = await postJson("/updates/diagnostics/event", userJwt, "inst_user_u", { eventType: "attempt" });
  assert.equal(evt1.status, 200);
  const evt2 = await postJson("/updates/diagnostics/event", userJwt, "inst_user_u", { eventType: "download_success" });
  assert.equal(evt2.status, 200);
  assert.equal((await evt2.json()).successfulDownloads, 1);

  assert.equal(
    (await postJson("/updates/diagnostics/report", userJwt, "inst_user_u", { ...validReportPayload, password: "secret" })).status,
    400
  );
  assert.equal(
    (await postJson("/updates/diagnostics/report", userJwt, "inst_user_u", { ...validReportPayload, errorCategory: "hack" })).status,
    400
  );

  const createRes = await postJson("/updates/diagnostics/report", userJwt, "inst_user_u", validReportPayload);
  assert.equal(createRes.status, 201);
  const created = await createRes.json();
  assert.equal(created.status, "new");

  assert.equal((await postJson("/admin/updates/diagnostics/list", userJwt, "inst_user_u", { status: "all" })).status, 403);
  assert.equal(
    (await postJson("/admin/updates/diagnostics/action", userJwt, "inst_user_u", { reportId: created.reportId, status: "resolved" })).status,
    403
  );
  assert.equal(
    (await postJson("/admin/updates/diagnostics/list", ownerJwt, "inst_owner_u", { status: "all" }, { ...env, LIBRARY_OWNER_UID: "" })).status,
    503
  );

  const listRes = await postJson("/admin/updates/diagnostics/list", ownerJwt, "inst_owner_u", { status: "all" });
  assert.equal(listRes.status, 200);
  const listBody = await listRes.json();
  assert.equal(listBody.summary.totalAttempts, 1);
  assert.equal(listBody.summary.successfulDownloads, 1);
  assert.equal(listBody.summary.counts.new, 1);
  assert.equal(listBody.reports.length, 1);
  assert.equal(listBody.reports[0].errorCategory, "certificate_tls");
  assert.equal("reporterUserId" in listBody.reports[0], false);

  const invRes = await postJson("/admin/updates/diagnostics/action", ownerJwt, "inst_owner_u", {
    reportId: created.reportId,
    status: "investigating",
    note: "Checking Sectigo root compatibility",
  });
  assert.equal(invRes.status, 200);
  const resRes = await postJson("/admin/updates/diagnostics/action", ownerJwt, "inst_owner_u", {
    reportId: created.reportId,
    status: "resolved",
    note: "Fixed in next build",
  });
  assert.equal(resRes.status, 200);
  assert.equal(auditLogs.length >= 2, true);

  for (let i = 0; i < 9; i++) {
    const r = await postJson("/updates/diagnostics/report", userJwt, "inst_user_u", validReportPayload);
    assert.equal(r.status, 201);
  }
  const rateLimitedRes = await postJson("/updates/diagnostics/report", userJwt, "inst_user_u", validReportPayload);
  assert.equal(rateLimitedRes.status, 429);
});

test("Worker enforces direct messaging privacy, message requests, blocks, receipts, rate limits, and DM push suppression/dedup", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const db = createInMemoryD1();
  let nowMs = 1_700_200_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const authTimeSec = nowSec - 20;

  const docs = new Map();
  const fcmSentPayloads = [];
  const docKey = (path) => path.replace(/^\/+/, "");

  const setDoc = (path, fields) => {
    docs.set(docKey(path), {
      name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/${docKey(path)}`,
      fields,
    });
  };

  for (const [uid, inst] of [
    ["alice", "inst_alice"],
    ["bob", "inst_bob"],
    ["cara", "inst_cara"],
    ["dave", "inst_dave"],
  ]) {
    setDoc(`users/${uid}/sessions/${inst}`, {
      installationId: { stringValue: inst },
      userId: { stringValue: uid },
      revoked: { booleanValue: false },
      createdAt: { timestampValue: new Date(nowMs - 10_000).toISOString() },
      lastActiveAt: { timestampValue: new Date(nowMs - 5_000).toISOString() },
      expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
      authTimeSec: { integerValue: String(authTimeSec) },
    });
  }

  setDoc("users_public/alice", {
    userId: { stringValue: "alice" },
    username: { stringValue: "alice_v" },
    displayName: { stringValue: "Alice V" },
    messagePrivacy: { stringValue: "everyone" },
    accountStatus: { stringValue: "active" },
  });
  setDoc("users_public/bob", {
    userId: { stringValue: "bob" },
    username: { stringValue: "bob_v" },
    displayName: { stringValue: "Bob V" },
    messagePrivacy: { stringValue: "everyone" },
    accountStatus: { stringValue: "active" },
  });
  setDoc("users_public/cara", {
    userId: { stringValue: "cara" },
    username: { stringValue: "cara_v" },
    displayName: { stringValue: "Cara V" },
    messagePrivacy: { stringValue: "following" },
    accountStatus: { stringValue: "active" },
  });
  setDoc("users_public/dave", {
    userId: { stringValue: "dave" },
    username: { stringValue: "dave_v" },
    displayName: { stringValue: "Dave V" },
    messagePrivacy: { stringValue: "nobody" },
    accountStatus: { stringValue: "active" },
  });

  // Bob follows Alice -> Alice messages Bob directly into "messages"
  setDoc("users/bob/following/alice", {
    targetUserId: { stringValue: "alice" },
    followerId: { stringValue: "bob" },
  });

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    const method = (init.method || "GET").toUpperCase();

    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), {
        status: 200,
        headers: { "cache-control": "public, max-age=3600" },
      });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_tok_dm", expires_in: 3600 }), { status: 200 });
    }
    if (target.includes("/messages:send")) {
      const payload = JSON.parse(String(init.body || "{}"));
      fcmSentPayloads.push(payload.message);
      return new Response(JSON.stringify({ name: "projects/test/messages/dm_push" }), { status: 200 });
    }

    const prefix = `/databases/${DATABASE_ID}/documents/`;
    const idx = target.indexOf(prefix);
    if (idx !== -1) {
      const pathAndQuery = target.slice(idx + prefix.length);
      const [rawPath, queryStr = ""] = pathAndQuery.split("?");

      if (method === "GET" && rawPath.endsWith("/fcm_tokens")) {
        const uid = rawPath.split("/")[1];
        return new Response(
          JSON.stringify({
            documents: [
              {
                name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/users/${uid}/fcm_tokens/inst_main`,
                fields: { token: { stringValue: `${uid}_fcm_token_abcdef123456` } },
              },
            ],
          }),
          { status: 200 }
        );
      }

      if (method === "GET") {
        const found = docs.get(rawPath);
        return found ? new Response(JSON.stringify(found), { status: 200 }) : new Response("Not found", { status: 404 });
      }

      if (method === "POST" && queryStr.includes("documentId=")) {
        const docId = decodeURIComponent(new URLSearchParams(queryStr).get("documentId") || "");
        const fullPath = `${rawPath}/${docId}`;
        if (docs.has(fullPath)) {
          return new Response(JSON.stringify({ error: { status: "ALREADY_EXISTS" } }), { status: 409 });
        }
        const body = JSON.parse(String(init.body || "{}"));
        const created = {
          name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/${fullPath}`,
          fields: body.fields || {},
        };
        docs.set(fullPath, created);
        return new Response(JSON.stringify(created), { status: 200 });
      }

      if (method === "PATCH") {
        const body = JSON.parse(String(init.body || "{}"));
        const existing = docs.get(rawPath);
        if (!existing && queryStr.includes("currentDocument.exists=false")) {
          const created = {
            name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/${rawPath}`,
            fields: body.fields || {},
          };
          docs.set(rawPath, created);
          return new Response(JSON.stringify(created), { status: 200 });
        }
        if (!existing && queryStr.includes("currentDocument.exists=false") === false) {
          const created = {
            name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/${rawPath}`,
            fields: body.fields || {},
          };
          docs.set(rawPath, created);
          return new Response(JSON.stringify(created), { status: 200 });
        }
        if (existing && queryStr.includes("currentDocument.exists=false")) {
          return new Response(JSON.stringify({ error: { status: "ALREADY_EXISTS" } }), { status: 409 });
        }
        const merged = {
          name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/${rawPath}`,
          fields: { ...(existing?.fields || {}), ...(body.fields || {}) },
        };
        docs.set(rawPath, merged);
        return new Response(JSON.stringify(merged), { status: 200 });
      }

      if (method === "DELETE") {
        docs.delete(rawPath);
        return new Response("", { status: 200 });
      }
    }
    return new Response("Not found", { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
    MESSAGE_RATE_LIMIT_PER_MINUTE: "4",
    DB: db,
  };

  const aliceJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "alice", nowSec, 3600, authTimeSec);
  const bobJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "bob", nowSec, 3600, authTimeSec);
  const caraJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "cara", nowSec, 3600, authTimeSec);

  const postDm = (path, jwt, instId, body) =>
    handleRequest(
      new Request(`https://worker.test${path}`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${jwt}`,
          "x-vynoza-installation-id": instId,
          "content-type": "application/json",
        },
        body: JSON.stringify(body),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  // 1. Bob does NOT follow Cara? Wait: Alice DOES NOT appear in Alice's following, and Bob does not follow Alice?
  // Wait: Bob follows Alice, so Alice -> Bob enters "messages"; Bob -> Alice enters "requests" because Alice doesn't follow Bob.
  const openAliceToBob = await postDm("/messages/open", aliceJwt, "inst_alice", { targetUserId: "bob" });
  assert.equal(openAliceToBob.status, 200);
  const openBody1 = await openAliceToBob.json();
  assert.equal(openBody1.conversation.conversationId, "dm_alice__bob");
  assert.equal(openBody1.conversation.folderByUser.bob, "messages");

  // Bob opens conversation with Alice -> Alice doesn't follow Bob, so recipient folder starts in "requests" if fresh;
  // Let's test Bob -> Cara (privacy: following) fails when Cara doesn't follow Bob
  const bobToCaraFail = await postDm("/messages/open", bobJwt, "inst_bob", { targetUserId: "cara" });
  assert.equal(bobToCaraFail.status, 403);
  assert.equal((await bobToCaraFail.json()).code, "recipient_messages_following_only");

  // Alice -> Dave (privacy: nobody) fails
  const aliceToDaveFail = await postDm("/messages/send", aliceJwt, "inst_alice", {
    recipientId: "dave",
    text: "Hello Dave",
  });
  assert.equal(aliceToDaveFail.status, 403);
  assert.equal((await aliceToDaveFail.json()).code, "recipient_messages_nobody");

  // Cara follows Bob -> Bob -> Cara opens and sends into "messages", triggers push
  setDoc("users/cara/following/bob", { targetUserId: { stringValue: "bob" }, followerId: { stringValue: "cara" } });
  const bobSendCara = await postDm("/messages/send", bobJwt, "inst_bob", {
    recipientId: "cara",
    text: "Hey Cara!",
    messageId: "msg_bob_cara_1",
  });
  assert.equal(bobSendCara.status, 201);
  const bobSendCaraBody = await bobSendCara.json();
  assert.equal(bobSendCaraBody.recipientFolder, "messages");
  assert.equal(bobSendCaraBody.push.sent, 1);
  assert.equal(fcmSentPayloads[0].data.type, "message");
  assert.equal(fcmSentPayloads[0].data.conversationId, "dm_bob__cara");

  // Duplicate messageId is deduplicated in D1
  const bobReplayCara = await postDm("/messages/send", bobJwt, "inst_bob", {
    recipientId: "cara",
    text: "Hey Cara!",
    messageId: "msg_bob_cara_1",
  });
  assert.equal(bobReplayCara.status, 201);
  assert.equal((await bobReplayCara.json()).push.skipped, "deduplicated");
  assert.equal(fcmSentPayloads.length, 1);

  // If Cara later unfollows Bob and keeps privacy "following", Bob CANNOT send even though conv exists
  docs.delete("users/cara/following/bob");
  const bobSendAfterUnfollow = await postDm("/messages/send", bobJwt, "inst_bob", {
    recipientId: "cara",
    text: "Still here?",
  });
  assert.equal(bobSendAfterUnfollow.status, 403);
  assert.equal((await bobSendAfterUnfollow.json()).code, "recipient_messages_following_only");

  // Bob sends message to Dave? No, Bob sends message to Alice (fresh dm_alice__bob already has bob in "messages", wait test Alice -> new user "erin" for requests)
  setDoc("users_public/erin", {
    userId: { stringValue: "erin" },
    username: { stringValue: "erin_v" },
    displayName: { stringValue: "Erin V" },
    messagePrivacy: { stringValue: "everyone" },
    accountStatus: { stringValue: "active" },
  });
  setDoc("users/erin/sessions/inst_erin", {
    installationId: { stringValue: "inst_erin" },
    userId: { stringValue: "erin" },
    revoked: { booleanValue: false },
    expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
    authTimeSec: { integerValue: String(authTimeSec) },
  });
  const erinJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "erin", nowSec, 3600, authTimeSec);

  // Alice does NOT follow? Wait Erin does NOT follow Alice -> Alice -> Erin lands in Erin's "requests"
  const aliceSendErin = await postDm("/messages/send", aliceJwt, "inst_alice", {
    recipientId: "erin",
    text: "Hi Erin, collab?",
    messageId: "msg_alice_erin_1",
  });
  assert.equal(aliceSendErin.status, 201);
  const aliceErinBody = await aliceSendErin.json();
  assert.equal(aliceErinBody.recipientFolder, "requests");
  assert.equal(aliceErinBody.push.sent, 1);

  // Non-participant Cara cannot accept/decline Alice<->Erin conversation
  const nonParticipantRes = await postDm("/messages/request/respond", caraJwt, "inst_cara", {
    conversationId: "dm_alice__erin",
    action: "accept",
  });
  assert.equal(nonParticipantRes.status, 403);
  assert.equal((await nonParticipantRes.json()).code, "not_participant");

  // Erin accepts request -> moves to "messages"
  const acceptRes = await postDm("/messages/request/respond", erinJwt, "inst_erin", {
    conversationId: "dm_alice__erin",
    action: "accept",
  });
  assert.equal(acceptRes.status, 200);
  assert.equal((await acceptRes.json()).folder, "messages");

  // Erin sends delivery & read receipts -> clears unread and patches message status
  nowMs += 2000;
  const deliveredRes = await postDm("/messages/receipt", erinJwt, "inst_erin", {
    conversationId: "dm_alice__erin",
    kind: "delivered",
    messageId: "msg_alice_erin_1",
    upToMs: nowMs,
  });
  assert.equal(deliveredRes.status, 200);
  assert.equal(docs.get("conversations/dm_alice__erin/messages/msg_alice_erin_1").fields.status.stringValue, "delivered");

  nowMs += 2000;
  const readRes = await postDm("/messages/receipt", erinJwt, "inst_erin", {
    conversationId: "dm_alice__erin",
    kind: "read",
    messageId: "msg_alice_erin_1",
    upToMs: nowMs,
  });
  assert.equal(readRes.status, 200);
  assert.equal(docs.get("conversations/dm_alice__erin/messages/msg_alice_erin_1").fields.status.stringValue, "read");
  assert.equal(docs.get("conversations/dm_alice__erin").fields.unreadCountByUser.mapValue.fields.erin.integerValue, "0");

  // Erin disables messagesEnabled -> subsequent push is skipped
  setDoc("users/erin/preferences/notifications", {
    pushEnabled: { booleanValue: true },
    messagesEnabled: { booleanValue: false },
  });
  nowMs += 1000;
  const aliceSendMuted = await postDm("/messages/send", aliceJwt, "inst_alice", {
    recipientId: "erin",
    text: "Check prefs",
    messageId: "msg_alice_erin_2",
  });
  assert.equal(aliceSendMuted.status, 201);
  assert.equal((await aliceSendMuted.json()).push.skipped, "recipient_preferences_disabled");

  // Erin declines -> future sends get 403 message_request_declined
  const declineRes = await postDm("/messages/request/respond", erinJwt, "inst_erin", {
    conversationId: "dm_alice__erin",
    action: "decline",
  });
  assert.equal(declineRes.status, 200);
  const sendAfterDecline = await postDm("/messages/send", aliceJwt, "inst_alice", {
    recipientId: "erin",
    text: "Still blocked?",
  });
  assert.equal(sendAfterDecline.status, 403);
  assert.equal((await sendAfterDecline.json()).code, "message_request_declined");

  // Rate limit check on Alice (limit=4 per minute; Alice has sent msg 1, msg 2, and rate counter counts validated sends before policy):
  // Let's advance window, then send 4 allowed messages and verify 5th returns 429
  nowMs += 65_000;
  for (let i = 0; i < 4; i++) {
    const ok = await postDm("/messages/send", aliceJwt, "inst_alice", {
      recipientId: "bob",
      text: `Ping ${i}`,
      messageId: `msg_rate_${i}`,
    });
    assert.equal(ok.status, 201);
  }
  const limited = await postDm("/messages/send", aliceJwt, "inst_alice", {
    recipientId: "bob",
    text: "Ping 5",
    messageId: "msg_rate_5",
  });
  assert.equal(limited.status, 429);
  assert.equal((await limited.json()).code, "message_rate_limited");

  // Erin blocks Bob on a message request -> writes users/erin/blocked/bob and rejects Bob's future sends
  const bobToErin = await postDm("/messages/send", bobJwt, "inst_bob", {
    recipientId: "erin",
    text: "Hello Erin",
    messageId: "msg_bob_erin_1",
  });
  assert.equal(bobToErin.status, 201);
  const blockRes = await postDm("/messages/request/respond", erinJwt, "inst_erin", {
    conversationId: "dm_bob__erin",
    action: "block",
  });
  assert.equal(blockRes.status, 200);
  assert.equal(Boolean(docs.get("users/erin/blocked/bob")), true);

  const bobAfterBlock = await postDm("/messages/send", bobJwt, "inst_bob", {
    recipientId: "erin",
    text: "After block",
  });
  assert.equal(bobAfterBlock.status, 403);
  assert.equal((await bobAfterBlock.json()).code, "user_blocked");
});

test("Admin Verified Accounts Manager: owner-only grant/revoke, owner protection, audit logs, and discover/share sync preservation", async () => {
  resetWorkerCachesForTest();
  const nowMs = Date.parse("2026-12-21T12:00:00Z");
  const nowSec = Math.floor(nowMs / 1000);
  const projectId = "vynoza-verified-mgr-test";
  const databaseId = "(default)";
  const ownerUid = "owner_mgr_001";
  const creatorUid = "creator_mgr_002";
  const imposterUid = "imposter_mgr_003";
  const docBase = `projects/${projectId}/databases/${databaseId}/documents`;

  const { privateKey: fbPriv, publicKey: fbPub } = await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"]
  );
  const fbJwk = await crypto.subtle.exportKey("jwk", fbPub);
  const { privateKey: saPriv } = await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"]
  );
  const saPkcs8 = await crypto.subtle.exportKey("pkcs8", saPriv);
  const saPem = `-----BEGIN PRIVATE KEY-----\n${Buffer.from(saPkcs8).toString("base64")}\n-----END PRIVATE KEY-----`;

  const signJwt = async (uid) => {
    const header = { alg: "RS256", kid: "kid-verified-mgr", typ: "JWT" };
    const payload = {
      iss: `https://securetoken.google.com/${projectId}`,
      aud: projectId,
      sub: uid,
      user_id: uid,
      iat: nowSec - 30,
      exp: nowSec + 3600,
      auth_time: nowSec - 10,
      firebase: { sign_in_provider: "google.com" },
    };
    const enc = (obj) => Buffer.from(JSON.stringify(obj)).toString("base64url");
    const signingInput = `${enc(header)}.${enc(payload)}`;
    const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", fbPriv, new TextEncoder().encode(signingInput));
    return `${signingInput}.${Buffer.from(sig).toString("base64url")}`;
  };

  const ownerJwt = await signJwt(ownerUid);
  const creatorJwt = await signJwt(creatorUid);

  const env = {
    FIREBASE_PROJECT_ID: projectId,
    FIRESTORE_DATABASE_ID: databaseId,
    LIBRARY_OWNER_UID: ownerUid,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "svc@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
  };

  const docs = new Map([
    [
      `users/${ownerUid}/sessions/inst_owner`,
      {
        name: `${docBase}/users/${ownerUid}/sessions/inst_owner`,
        fields: {
          userId: { stringValue: ownerUid },
          revoked: { booleanValue: false },
          expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
          authTimeSec: { integerValue: String(nowSec - 10) },
        },
      },
    ],
    [
      `users/${creatorUid}/sessions/inst_creator`,
      {
        name: `${docBase}/users/${creatorUid}/sessions/inst_creator`,
        fields: {
          userId: { stringValue: creatorUid },
          revoked: { booleanValue: false },
          expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
          authTimeSec: { integerValue: String(nowSec - 10) },
        },
      },
    ],
    [
      `users_public/${ownerUid}`,
      {
        name: `${docBase}/users_public/${ownerUid}`,
        fields: {
          userId: { stringValue: ownerUid },
          username: { stringValue: "vynoza_founder" },
          displayName: { stringValue: "VYNOZA Founder" },
          avatarUrl: { stringValue: "https://example.com/owner.png" },
          discoverable: { booleanValue: true },
          privateAccount: { booleanValue: false },
          verifiedOwner: { booleanValue: true },
        },
      },
    ],
    [
      `users_public/${creatorUid}`,
      {
        name: `${docBase}/users_public/${creatorUid}`,
        fields: {
          userId: { stringValue: creatorUid },
          username: { stringValue: "partner_creator" },
          displayName: { stringValue: "Partner Creator" },
          avatarUrl: { stringValue: "https://example.com/partner.png" },
          discoverable: { booleanValue: true },
          privateAccount: { booleanValue: false },
          verifiedOwner: { booleanValue: false },
        },
      },
    ],
    [
      `users_public/${imposterUid}`,
      {
        name: `${docBase}/users_public/${imposterUid}`,
        fields: {
          userId: { stringValue: imposterUid },
          username: { stringValue: "fake_badge" },
          displayName: { stringValue: "Fake Badge" },
          discoverable: { booleanValue: true },
          privateAccount: { booleanValue: false },
          verifiedOwner: { booleanValue: true },
        },
      },
    ],
    [
      `videos/vid_partner_1`,
      {
        name: `${docBase}/videos/vid_partner_1`,
        fields: {
          authorId: { stringValue: creatorUid },
          authorUsername: { stringValue: "partner_creator" },
          caption: { stringValue: "Partner showcase" },
          visibility: { stringValue: "public" },
          moderationHidden: { booleanValue: false },
        },
      },
    ],
  ]);

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    const method = (init.method || "GET").toUpperCase();
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [{ ...fbJwk, kid: "kid-verified-mgr", alg: "RS256", use: "sig" }] }), {
        status: 200,
        headers: { "content-type": "application/json", "cache-control": "max-age=3600" },
      });
    }
    if (target.includes("oauth2.googleapis.com/token")) {
      return new Response(JSON.stringify({ access_token: "sa_token_mgr", expires_in: 3600 }), {
        status: 200,
        headers: { "content-type": "application/json" },
      });
    }
    if (target.endsWith("/documents:runQuery") && method === "POST") {
      const body = JSON.parse(init.body || "{}");
      const colId = body?.structuredQuery?.from?.[0]?.collectionId;
      const filterField = body?.structuredQuery?.where?.fieldFilter?.field?.fieldPath;
      const filterVal = body?.structuredQuery?.where?.fieldFilter?.value;
      const matched = [];
      for (const [path, doc] of docs.entries()) {
        if (!path.startsWith(`${colId}/`) || path.slice(colId.length + 1).includes("/")) continue;
        if (filterField === "discoverable" && doc.fields.discoverable?.booleanValue !== filterVal?.booleanValue) continue;
        if (filterField === "username" && doc.fields.username?.stringValue !== filterVal?.stringValue) continue;
        matched.push({ document: doc });
      }
      return new Response(JSON.stringify(matched), { status: 200, headers: { "content-type": "application/json" } });
    }
    const prefix = `https://firestore.googleapis.com/v1/${docBase}/`;
    if (target.startsWith(prefix)) {
      const [relPath, queryStr = ""] = target.slice(prefix.length).split("?");
      const decodedPath = decodeURIComponent(relPath);
      if (method === "GET") {
        if (queryStr.includes("pageSize=")) {
          const collectionDocs = [];
          for (const [path, doc] of docs.entries()) {
            if (path.startsWith(`${decodedPath}/`) && !path.slice(decodedPath.length + 1).includes("/")) {
              collectionDocs.push(doc);
            }
          }
          return new Response(JSON.stringify({ documents: collectionDocs }), {
            status: 200,
            headers: { "content-type": "application/json" },
          });
        }
        const doc = docs.get(decodedPath);
        if (!doc) return new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
        return new Response(JSON.stringify(doc), { status: 200, headers: { "content-type": "application/json" } });
      }
      if (method === "PATCH") {
        const body = JSON.parse(init.body || "{}");
        const existing = docs.get(decodedPath) || { name: `${docBase}/${decodedPath}`, fields: {} };
        const merged = { ...existing.fields, ...(body.fields || {}) };
        const updated = { name: existing.name, fields: merged };
        docs.set(decodedPath, updated);
        return new Response(JSON.stringify(updated), { status: 200, headers: { "content-type": "application/json" } });
      }
    }
    return new Response(JSON.stringify({ error: `Unexpected ${method} ${target}` }), { status: 500 });
  };

  const callRoute = (path, jwt, instId, body) =>
    handleRequest(
      new Request(`https://worker.test${path}`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${jwt}`,
          "x-vynoza-installation-id": instId,
          "content-type": "application/json",
        },
        body: JSON.stringify(body),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  const getShare = (path) =>
    handleRequest(new Request(`https://worker.test${path}`, { method: "GET" }), env, {
      fetchImpl: mockFetch,
      nowMs: () => nowMs,
    });

  // 1. Ordinary users cannot list, grant, or revoke verification
  assert.equal((await callRoute("/admin/verified/list", creatorJwt, "inst_creator", {})).status, 403);
  assert.equal((await callRoute("/admin/verified/grant", creatorJwt, "inst_creator", { userId: creatorUid })).status, 403);
  assert.equal((await callRoute("/admin/verified/revoke", creatorJwt, "inst_creator", { userId: ownerUid })).status, 403);

  // 2. Owner sees protected owner account as verified initially
  const initListRes = await callRoute("/admin/verified/list", ownerJwt, "inst_owner", { query: "@partner" });
  assert.equal(initListRes.status, 200);
  const initList = await initListRes.json();
  assert.equal(initList.totalVerified, 1);
  assert.equal(initList.verifiedAccounts[0].uid, ownerUid);
  assert.equal(initList.verifiedAccounts[0].isOwnerProtected, true);
  assert.equal(initList.searchResults.length, 1);
  assert.equal(initList.searchResults[0].uid, creatorUid);
  assert.equal(initList.searchResults[0].isVerified, false);

  // 3. Invalid and nonexistent UIDs rejected
  assert.equal((await callRoute("/admin/verified/grant", ownerJwt, "inst_owner", { userId: "bad/uid" })).status, 400);
  assert.equal((await callRoute("/admin/verified/grant", ownerJwt, "inst_owner", { userId: "missing_user_999" })).status, 404);

  // 4. Owner grants badge to creator by UID
  const grantRes = await callRoute("/admin/verified/grant", ownerJwt, "inst_owner", {
    userId: creatorUid,
    note: "Official partner",
  });
  assert.equal(grantRes.status, 200);
  const grantBody = await grantRes.json();
  assert.equal(grantBody.isVerified, true);
  assert.equal(grantBody.isOwnerProtected, false);
  assert.equal(docs.get(`verified_accounts/${creatorUid}`).fields.verified.booleanValue, true);
  assert.equal(docs.get(`users_public/${creatorUid}`).fields.verifiedOwner.booleanValue, true);

  // 5. Discover creators, username lookup, and share pages preserve granted badge and strip imposter spoof
  const discoverJson = await (await callRoute("/discover/creators", ownerJwt, "inst_owner", {})).json();
  const discoveredCreator = discoverJson.creators.find((c) => c.userId === creatorUid);
  const discoveredImposter = discoverJson.creators.find((c) => c.userId === imposterUid);
  assert.equal(discoveredCreator.verifiedOwner, true);
  assert.equal(discoveredImposter.verifiedOwner, false);
  assert.equal(docs.get(`users_public/${creatorUid}`).fields.verifiedOwner.booleanValue, true);
  assert.equal(docs.get(`users_public/${imposterUid}`).fields.verifiedOwner.booleanValue, false);

  const usernameLookup = await (
    await callRoute("/discover/username", ownerJwt, "inst_owner", { username: "partner_creator" })
  ).json();
  assert.equal(usernameLookup.creator.verifiedOwner, true);

  const partnerProfileHtml = await (await getShare(`/u/${creatorUid}`)).text();
  assert.equal(partnerProfileHtml.includes('aria-label="Verified VYNOZA owner"'), true);
  const partnerVideoHtml = await (await getShare("/v/vid_partner_1")).text();
  assert.equal(partnerVideoHtml.includes('aria-label="Verified VYNOZA owner"'), true);

  // 6. Owner cannot be revoked
  const revokeOwnerRes = await callRoute("/admin/verified/revoke", ownerJwt, "inst_owner", { userId: ownerUid });
  assert.equal(revokeOwnerRes.status, 403);
  assert.equal((await revokeOwnerRes.json()).code, "owner_protected");
  assert.equal(docs.get(`users_public/${ownerUid}`).fields.verifiedOwner.booleanValue, true);

  // 7. Search by UID and verify audit log records grant
  const afterGrantList = await (await callRoute("/admin/verified/list", ownerJwt, "inst_owner", { query: creatorUid })).json();
  assert.equal(afterGrantList.totalVerified, 2);
  assert.equal(afterGrantList.searchResults[0].uid, creatorUid);
  assert.equal(afterGrantList.searchResults[0].isVerified, true);
  assert.equal(afterGrantList.auditLogs.length, 1);
  assert.equal(afterGrantList.auditLogs[0].action, "verified_badge_granted");
  assert.equal(afterGrantList.auditLogs[0].actorUid, ownerUid);
  assert.equal(afterGrantList.auditLogs[0].targetUserId, creatorUid);

  // 8. Owner revokes granted badge -> removes badge everywhere & logs revocation
  const revokeRes = await callRoute("/admin/verified/revoke", ownerJwt, "inst_owner", { userId: creatorUid });
  assert.equal(revokeRes.status, 200);
  assert.equal(docs.get(`verified_accounts/${creatorUid}`).fields.verified.booleanValue, false);
  assert.equal(docs.get(`users_public/${creatorUid}`).fields.verifiedOwner.booleanValue, false);

  const afterRevokeList = await (await callRoute("/admin/verified/list", ownerJwt, "inst_owner", {})).json();
  assert.equal(afterRevokeList.totalVerified, 1);
  assert.equal(afterRevokeList.auditLogs.length, 2);
  assert.equal(afterRevokeList.auditLogs.some((e) => e.action === "verified_badge_revoked" && e.targetUserId === creatorUid), true);

  const afterRevokeDiscover = await (await callRoute("/discover/creators", ownerJwt, "inst_owner", {})).json();
  assert.equal(afterRevokeDiscover.creators.find((c) => c.userId === creatorUid).verifiedOwner, false);
  const afterRevokeHtml = await (await getShare(`/u/${creatorUid}`)).text();
  assert.equal(afterRevokeHtml.includes('class="verified-badge"'), false);
});

test("Worker enforces creator allowVideoDownloads in /media/playback-url and exposes field in public profile serialization", async () => {
  resetWorkerCachesForTest();
  const nowMs = Date.now();
  const nowSec = Math.floor(nowMs / 1000);
  const projectId = "vynoza-dl-test";
  const databaseId = "(default)";
  const creatorUid = "creator_dl_owner";
  const viewerUid = "viewer_dl_user";
  const docBase = `projects/${projectId}/databases/${databaseId}/documents`;

  const { privateKey: fbPriv, publicKey: fbPub } = await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"]
  );
  const fbJwk = await crypto.subtle.exportKey("jwk", fbPub);
  const { privateKey: saPriv } = await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"]
  );
  const saPkcs8 = await crypto.subtle.exportKey("pkcs8", saPriv);
  const saPem = `-----BEGIN PRIVATE KEY-----\n${Buffer.from(saPkcs8).toString("base64")}\n-----END PRIVATE KEY-----`;

  const signJwt = async (uid) => {
    const header = { alg: "RS256", kid: "kid-dl-1", typ: "JWT" };
    const payload = {
      iss: `https://securetoken.google.com/${projectId}`,
      aud: projectId,
      sub: uid,
      user_id: uid,
      iat: nowSec - 30,
      exp: nowSec + 3600,
      auth_time: nowSec - 10,
      firebase: { sign_in_provider: "google.com" },
    };
    const enc = (obj) => Buffer.from(JSON.stringify(obj)).toString("base64url");
    const signingInput = `${enc(header)}.${enc(payload)}`;
    const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", fbPriv, new TextEncoder().encode(signingInput));
    return `${signingInput}.${Buffer.from(sig).toString("base64url")}`;
  };

  const creatorJwt = await signJwt(creatorUid);
  const viewerJwt = await signJwt(viewerUid);

  const env = {
    FIREBASE_PROJECT_ID: projectId,
    FIRESTORE_DATABASE_ID: databaseId,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker-sa@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
    CLOUDINARY_CLOUD_NAME: "vynoza-cloud",
    CLOUDINARY_API_KEY: "test_key",
    CLOUDINARY_API_SECRET: "test_secret_123",
  };

  const authTimeSec = nowSec - 10;
  const docs = new Map([
    [
      `users/${creatorUid}/sessions/inst_creator_dl`,
      {
        name: `${docBase}/users/${creatorUid}/sessions/inst_creator_dl`,
        fields: {
          userId: { stringValue: creatorUid },
          installationId: { stringValue: "inst_creator_dl" },
          revoked: { booleanValue: false },
          expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
          authTimeSec: { integerValue: String(authTimeSec) },
        },
      },
    ],
    [
      `users/${viewerUid}/sessions/inst_viewer_dl`,
      {
        name: `${docBase}/users/${viewerUid}/sessions/inst_viewer_dl`,
        fields: {
          userId: { stringValue: viewerUid },
          installationId: { stringValue: "inst_viewer_dl" },
          revoked: { booleanValue: false },
          expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
          authTimeSec: { integerValue: String(authTimeSec) },
        },
      },
    ],
    [
      `users_public/${creatorUid}`,
      {
        name: `${docBase}/users_public/${creatorUid}`,
        fields: {
          userId: { stringValue: creatorUid },
          username: { stringValue: "dl_creator" },
          displayName: { stringValue: "DL Creator" },
          discoverable: { booleanValue: true },
          privateAccount: { booleanValue: false },
          allowVideoDownloads: { booleanValue: false },
        },
      },
    ],
    [
      `videos/vid_dl_blocked`,
      {
        name: `${docBase}/videos/vid_dl_blocked`,
        fields: {
          authorId: { stringValue: creatorUid },
          visibility: { stringValue: "public" },
          deliveryType: { stringValue: "authenticated" },
          storagePath: { stringValue: "vynoza/videos/dl_clip" },
        },
      },
    ],
    [
      `videos/vid_legacy_dl_blocked`,
      {
        name: `${docBase}/videos/vid_legacy_dl_blocked`,
        fields: {
          authorId: { stringValue: creatorUid },
          visibility: { stringValue: "public" },
          deliveryType: { stringValue: "upload" },
          playbackUrl: { stringValue: "https://res.cloudinary.com/vynoza-cloud/video/upload/v1/vynoza/videos/legacy.mp4" },
        },
      },
    ],
  ]);

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    const method = (init.method || "GET").toUpperCase();
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [{ ...fbJwk, kid: "kid-dl-1", alg: "RS256", use: "sig" }] }), { status: 200 });
    }
    if (target.includes("oauth2.googleapis.com/token")) {
      return new Response(JSON.stringify({ access_token: "sa_dl", expires_in: 3600 }), { status: 200 });
    }
    if (target.endsWith("/documents:runQuery") && method === "POST") {
      return new Response(JSON.stringify([{ document: docs.get(`users_public/${creatorUid}`) }]), { status: 200 });
    }
    const prefix = `https://firestore.googleapis.com/v1/${docBase}/`;
    if (target.startsWith(prefix)) {
      const [relPath, queryStr = ""] = target.slice(prefix.length).split("?");
      const decodedPath = decodeURIComponent(relPath);
      if (queryStr.includes("pageSize=")) {
        const items = [];
        for (const [p, d] of docs.entries()) {
          if (p.startsWith(`${decodedPath}/`)) items.push(d);
        }
        return new Response(JSON.stringify({ documents: items }), { status: 200 });
      }
      const doc = docs.get(decodedPath);
      return doc
        ? new Response(JSON.stringify(doc), { status: 200 })
        : new Response(JSON.stringify({ error: { status: "NOT_FOUND" } }), { status: 404 });
    }
    return new Response(JSON.stringify({ error: `Unexpected ${target}` }), { status: 500 });
  };

  const callMedia = (jwt, instId, body) =>
    handleRequest(
      new Request("https://worker.test/media/playback-url", {
        method: "POST",
        headers: {
          authorization: `Bearer ${jwt}`,
          "x-vynoza-installation-id": instId,
          "content-type": "application/json",
        },
        body: JSON.stringify(body),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  // Playback succeeds with downloadAllowed: false
  const playRes = await callMedia(viewerJwt, "inst_viewer_dl", { videoId: "vid_dl_blocked", purpose: "playback" });
  assert.equal(playRes.status, 200);
  const playJson = await playRes.json();
  assert.equal(playJson.downloadAllowed, false);

  // Download purpose for viewer is rejected with 403 downloads_disabled
  const dlViewerRes = await callMedia(viewerJwt, "inst_viewer_dl", { videoId: "vid_dl_blocked", purpose: "download" });
  assert.equal(dlViewerRes.status, 403);
  assert.equal((await dlViewerRes.json()).code, "downloads_disabled");

  // Author can still download their own video
  const dlOwnerRes = await callMedia(creatorJwt, "inst_creator_dl", { videoId: "vid_dl_blocked", purpose: "download" });
  assert.equal(dlOwnerRes.status, 200);
  assert.equal((await dlOwnerRes.json()).downloadAllowed, true);

  // Legacy upload video: playback succeeds without breaking public link, viewer download is rejected with 403, author download succeeds
  const legacyPlayRes = await callMedia(viewerJwt, "inst_viewer_dl", { videoId: "vid_legacy_dl_blocked", purpose: "playback" });
  assert.equal(legacyPlayRes.status, 200);
  const legacyPlayJson = await legacyPlayRes.json();
  assert.equal(legacyPlayJson.deliveryType, "upload");
  assert.equal(legacyPlayJson.downloadAllowed, false);

  const legacyDlViewerRes = await callMedia(viewerJwt, "inst_viewer_dl", { videoId: "vid_legacy_dl_blocked", purpose: "download" });
  assert.equal(legacyDlViewerRes.status, 403);
  assert.equal((await legacyDlViewerRes.json()).code, "downloads_disabled");

  const legacyDlOwnerRes = await callMedia(creatorJwt, "inst_creator_dl", { videoId: "vid_legacy_dl_blocked", purpose: "download" });
  assert.equal(legacyDlOwnerRes.status, 200);
  assert.equal((await legacyDlOwnerRes.json()).downloadAllowed, true);

  // Discover creators returns allowVideoDownloads: false accurately
  const discoverRes = await handleRequest(
    new Request("https://worker.test/discover/creators", {
      method: "POST",
      headers: {
        authorization: `Bearer ${viewerJwt}`,
        "x-vynoza-installation-id": "inst_viewer_dl",
        "content-type": "application/json",
      },
      body: JSON.stringify({}),
    }),
    env,
    { fetchImpl: mockFetch, nowMs: () => nowMs }
  );
  assert.equal(discoverRes.status, 200);
  const discoverJson = await discoverRes.json();
  assert.equal(discoverJson.creators[0].allowVideoDownloads, false);
});

test("Case-insensitive username check endpoint enforces normalization, reports availability accurately, and validates formats", async () => {
  resetWorkerCachesForTest();
  const { saPem } = await generateRsaTestFixtures();
  const d1 = createInMemoryD1();
  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "firebase-adminsdk@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: saPem,
    DB: d1,
  };

  const docBase = `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents`;
  const docs = new Map([
    [
      `usernames/vynoza`,
      {
        name: `${docBase}/usernames/vynoza`,
        fields: {
          userId: { stringValue: "user_owner_1" },
          username: { stringValue: "vynoza" },
        },
      },
    ],
  ]);

  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.includes("oauth2.googleapis.com/token")) {
      return new Response(JSON.stringify({ access_token: "sa_token", expires_in: 3600 }), { status: 200 });
    }
    const prefix = `https://firestore.googleapis.com/v1/${docBase}/`;
    if (target.startsWith(prefix)) {
      const [relPath] = target.slice(prefix.length).split("?");
      if (docs.has(relPath)) {
        return new Response(JSON.stringify(docs.get(relPath)), { status: 200 });
      }
      return new Response(JSON.stringify({ error: { code: 404, message: "Not found" } }), { status: 404 });
    }
    return new Response(JSON.stringify({ error: "not mocked" }), { status: 404 });
  };

  // 1. GET with lowercase taken username: "vynoza"
  const getTaken = await handleRequest(
    new Request("https://worker.test/username/check?username=vynoza", { method: "GET" }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(getTaken.status, 200);
  const getTakenJson = await getTaken.json();
  assert.equal(getTakenJson.available, false);
  assert.equal(getTakenJson.normalizedUsername, "vynoza");

  // 2. GET with uppercase variation: "VYNOZA" -> normalizes to "vynoza", hits usernames/vynoza, taken!
  const getUpper = await handleRequest(
    new Request("https://worker.test/username/check?username=VYNOZA", { method: "GET" }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(getUpper.status, 200);
  const getUpperJson = await getUpper.json();
  assert.equal(getUpperJson.available, false);
  assert.equal(getUpperJson.normalizedUsername, "vynoza");

  // 3. POST with mixed case & @ prefix: "@VyNoZa" -> normalizes to "vynoza", taken!
  const postMixed = await handleRequest(
    new Request("https://worker.test/username/check", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ username: "  @VyNoZa  " }),
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(postMixed.status, 200);
  const postMixedJson = await postMixed.json();
  assert.equal(postMixedJson.available, false);
  assert.equal(postMixedJson.normalizedUsername, "vynoza");

  // 4. Available username with mixed-case: "New_Creator_99" -> normalizes to "new_creator_99", available!
  const getAvail = await handleRequest(
    new Request("https://worker.test/username/check?username=New_Creator_99", { method: "GET" }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(getAvail.status, 200);
  const getAvailJson = await getAvail.json();
  assert.equal(getAvailJson.available, true);
  assert.equal(getAvailJson.normalizedUsername, "new_creator_99");

  // 5. Invalid usernames (too short, too long, invalid characters)
  const tooShort = await handleRequest(
    new Request("https://worker.test/username/check?username=ab", { method: "GET" }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(tooShort.status, 400);
  const tooShortJson = await tooShort.json();
  assert.equal(tooShortJson.available, false);

  const invalidChars = await handleRequest(
    new Request("https://worker.test/username/check", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ username: "hello!world" }),
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(invalidChars.status, 400);
});

test("Admin Template Manager endpoints enforce owner-only access, Cloudinary signing, and publish validation", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const nowSec = Math.floor(Date.now() / 1000);
  const ownerUid = "owner_tpl_admin";
  const userUid = "regular_user_tpl";

  const savedTemplates = new Map();
  const mockFetch = async (url, init = {}) => {
    const target = String(url);
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), { status: 200 });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_tpl_tok", expires_in: 3600 }), { status: 200 });
    }
    if (target.includes(`/documents/users/${ownerUid}/sessions/`)) {
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_owner" },
            userId: { stringValue: ownerUid },
            revoked: { booleanValue: false },
            expiresAt: { timestampValue: new Date((nowSec + 3600) * 1000).toISOString() },
            authTimeSec: { integerValue: String(nowSec - 5) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes(`/documents/users/${userUid}/sessions/`)) {
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_user" },
            userId: { stringValue: userUid },
            revoked: { booleanValue: false },
            expiresAt: { timestampValue: new Date((nowSec + 3600) * 1000).toISOString() },
            authTimeSec: { integerValue: String(nowSec - 5) },
          },
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/video_templates/")) {
      const id = target.split("/documents/video_templates/")[1].split("?")[0];
      if (init.method === "PATCH") {
        savedTemplates.set(id, JSON.parse(init.body));
        return new Response(JSON.stringify({ name: target, ...JSON.parse(init.body) }), { status: 200 });
      }
      if (init.method === "DELETE") {
        savedTemplates.delete(id);
        return new Response("", { status: 200 });
      }
      const existing = savedTemplates.get(id);
      return existing
        ? new Response(JSON.stringify({ name: target, ...existing }), { status: 200 })
        : new Response("Not found", { status: 404 });
    }
    if (target.includes("/documents/video_templates?") || target.endsWith("/documents/video_templates")) {
      return new Response(
        JSON.stringify({
          documents: Array.from(savedTemplates.entries()).map(([id, doc]) => ({
            name: `projects/${PROJECT_ID}/databases/${DATABASE_ID}/documents/video_templates/${id}`,
            ...doc,
          })),
        }),
        { status: 200 }
      );
    }
    if (target.includes("/documents/admin_audit_logs/")) {
      return new Response(JSON.stringify({ name: target }), { status: 200 });
    }
    if (target.includes("api.cloudinary.com")) {
      return new Response(JSON.stringify({ result: "ok" }), { status: 200 });
    }
    return new Response("Not found", { status: 404 });
  };

  const env = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
    LIBRARY_OWNER_UID: ownerUid,
    CLOUDINARY_CLOUD_NAME: "idkq3e9l",
    CLOUDINARY_API_KEY: "test_key",
    CLOUDINARY_API_SECRET: "test_secret",
  };

  const ownerJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, ownerUid, nowSec, 3600, nowSec - 5);
  const userJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, userUid, nowSec, 3600, nowSec - 5);

  // 1. Unauthenticated denied
  const unauthRes = await handleRequest(
    new Request("https://worker.test/templates/admin/list", { method: "POST", body: "{}" }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(unauthRes.status, 401);

  // 2. Non-owner denied
  const nonOwnerRes = await handleRequest(
    new Request("https://worker.test/templates/admin/list", {
      method: "POST",
      headers: {
        authorization: `Bearer ${userJwt}`,
        "x-vynoza-installation-id": "inst_user",
        "content-type": "application/json",
      },
      body: "{}",
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(nonOwnerRes.status, 403);

  // 3. Owner gets signed Cloudinary upload params for video preview
  const sigRes = await handleRequest(
    new Request("https://worker.test/templates/admin/upload-signature", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({ templateId: "tpl_demo_01", assetKind: "preview" }),
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(sigRes.status, 200);
  const sigJson = await sigRes.json();
  assert.equal(sigJson.folder, "vynoza/templates");
  assert.equal(sigJson.resourceType, "video");
  assert.ok(sigJson.signature);

  // 4. Publishing without previewVideoUrl rejected
  const badPubRes = await handleRequest(
    new Request("https://worker.test/templates/admin/save", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        templateId: "tpl_demo_01",
        name: "Demo Reel",
        status: "published",
        requiredPhotoCount: 2,
        requiredVideoCount: 0,
      }),
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(badPubRes.status, 400);

  // 5. Valid save succeeds, list returns it, delete removes it
  const saveRes = await handleRequest(
    new Request("https://worker.test/templates/admin/save", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        templateId: "tpl_demo_01",
        name: "Demo Reel",
        category: "trending",
        status: "published",
        featured: true,
        requiredPhotoCount: 2,
        requiredVideoCount: 1,
        durationMs: 7000,
        previewVideoUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_demo_01_preview.mp4",
        previewVideoPublicId: "vynoza/templates/tpl_demo_01_preview",
      }),
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(saveRes.status, 200);

  const listRes = await handleRequest(
    new Request("https://worker.test/templates/admin/list", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: "{}",
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(listRes.status, 200);
  const listJson = await listRes.json();
  assert.equal(listJson.templates.length, 1);

  // 6. V2 recipeJson validation & round-trip
  const badRecipeRes = await handleRequest(
    new Request("https://worker.test/templates/admin/save", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        templateId: "tpl_demo_v2",
        name: "Bad Recipe",
        status: "draft",
        recipeJson: JSON.stringify({ aspectRatio: "21:9", slots: [] }),
      }),
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(badRecipeRes.status, 400);

  const validRecipeJson = JSON.stringify({
    schemaVersion: 2,
    aspectRatio: "4:5",
    fps: 30,
    slots: [
      { id: "s0", index: 0, mediaType: "photo", durationMs: 2000, fitMode: "crop_fill", animation: "ken_burns_in", transitionOut: "cross_fade" },
      { id: "s1", index: 1, mediaType: "video", durationMs: 3000, fitMode: "fit_center", animation: "pan_left", transitionOut: "flash_white" },
    ],
    textOverlays: [
      { id: "t0", placeholder: "Hello", fontFamily: "serif_editorial", alignment: "center", animation: "pop_in" },
    ],
    music: {
      trackId: "m_1",
      title: "Pulse",
      streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/vynoza/music/pulse.mp3",
      bpm: 120,
    },
  });
  const saveV2Res = await handleRequest(
    new Request("https://worker.test/templates/admin/save", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({
        templateId: "tpl_demo_v2",
        name: "V2 Universal",
        category: "photo_beat",
        status: "published",
        featured: true,
        requiredPhotoCount: 1,
        requiredVideoCount: 1,
        durationMs: 5000,
        previewVideoUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_demo_v2_preview.mp4",
        previewVideoPublicId: "vynoza/templates/tpl_demo_v2_preview",
        schemaVersion: 2,
        recipeJson: validRecipeJson,
      }),
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(saveV2Res.status, 200);
  const saveV2Json = await saveV2Res.json();
  assert.equal(saveV2Json.template.schemaVersion, 2);
  assert.equal(saveV2Json.template.recipeJson, validRecipeJson);

  const delRes = await handleRequest(
    new Request("https://worker.test/templates/admin/delete", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({ templateId: "tpl_demo_01" }),
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(delRes.status, 200);

  const delV2Res = await handleRequest(
    new Request("https://worker.test/templates/admin/delete", {
      method: "POST",
      headers: {
        authorization: `Bearer ${ownerJwt}`,
        "x-vynoza-installation-id": "inst_owner",
        "content-type": "application/json",
      },
      body: JSON.stringify({ templateId: "tpl_demo_v2" }),
    }),
    env,
    { fetchImpl: mockFetch }
  );
  assert.equal(delV2Res.status, 200);
  assert.equal(savedTemplates.size, 0);
});

test("Worker /media/upload-signature fails closed with HTTP 503 for protected videos when Cloudinary credentials are missing", async () => {
  resetWorkerCachesForTest();
  const fixtures = await generateRsaTestFixtures();
  const db = createInMemoryD1();
  const nowMs = 1_700_500_000_000;
  const nowSec = Math.floor(nowMs / 1000);
  const activeAuthSec = nowSec - 10;

  const mockFetch = async (url) => {
    const target = String(url);
    if (target.includes("securetoken@system.gserviceaccount.com")) {
      return new Response(JSON.stringify({ keys: [fixtures.firebasePublicJwk] }), { status: 200 });
    }
    if (target === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "sa_token_upload_sec", expires_in: 3600 }), { status: 200 });
    }
    if (target.endsWith("/documents/users/alice/sessions/inst_alice_sec")) {
      return new Response(
        JSON.stringify({
          fields: {
            installationId: { stringValue: "inst_alice_sec" },
            userId: { stringValue: "alice" },
            revoked: { booleanValue: false },
            expiresAt: { timestampValue: new Date(nowMs + 86_400_000).toISOString() },
            authTimeSec: { integerValue: String(activeAuthSec) },
          },
        }),
        { status: 200 }
      );
    }
    return new Response("Not found", { status: 404 });
  };

  const aliceJwt = await signFirebaseJwt(fixtures.firebasePrivateKey, "alice", nowSec, 3600, activeAuthSec);
  const baseEnv = {
    FIREBASE_PROJECT_ID: PROJECT_ID,
    FIRESTORE_DATABASE_ID: DATABASE_ID,
    FIREBASE_SERVICE_ACCOUNT_EMAIL: "worker@test.iam.gserviceaccount.com",
    FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY: fixtures.saPem,
    CLOUDINARY_CLOUD_NAME: "idkq3e9l",
    DB: db,
  };

  const postSig = (env, visibility) =>
    handleRequest(
      new Request("https://worker.test/media/upload-signature", {
        method: "POST",
        headers: {
          authorization: `Bearer ${aliceJwt}`,
          "x-vynoza-installation-id": "inst_alice_sec",
          "content-type": "application/json",
        },
        body: JSON.stringify({ visibility }),
      }),
      env,
      { fetchImpl: mockFetch, nowMs: () => nowMs }
    );

  // 1. Missing and whitespace-only credentials return HTTP 503 for private and followers
  for (const creds of [
    {},
    { CLOUDINARY_API_KEY: "   ", CLOUDINARY_API_SECRET: "secret_only" },
    { CLOUDINARY_API_KEY: "key_only", CLOUDINARY_API_SECRET: "\n  " },
  ]) {
    for (const visibility of ["private", "followers"]) {
      const res = await postSig({ ...baseEnv, ...creds }, visibility);
      assert.equal(res.status, 503);
      const body = await res.json();
      assert.equal(body.signed, false);
      assert.equal(body.code, "cloudinary_credentials_not_configured");
      assert.equal(body.deliveryType, undefined);
      assert.equal(JSON.stringify(body).includes("secret_only"), false);
    }
  }

  // 2. Public visibility still returns HTTP 200 unsigned response even without Cloudinary signing secrets
  const publicRes = await postSig(baseEnv, "public");
  assert.equal(publicRes.status, 200);
  const publicBody = await publicRes.json();
  assert.equal(publicBody.signed, false);
  assert.equal(publicBody.deliveryType, "upload");
  assert.equal(publicBody.reason, "public_visibility");

  // 3. Configured credentials return signed authenticated upload parameters for private and followers
  const configuredEnv = {
    ...baseEnv,
    CLOUDINARY_API_KEY: "test_cloud_key_123",
    CLOUDINARY_API_SECRET: "test_cloud_secret_never_leak",
  };
  for (const visibility of ["private", "followers"]) {
    const res = await postSig(configuredEnv, visibility);
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.signed, true);
    assert.equal(body.deliveryType, "authenticated");
    assert.equal(body.uploadType, "authenticated");
    assert.equal(body.folder, "vynoza/videos");
    assert.equal(body.apiKey, "test_cloud_key_123");
    assert.equal(typeof body.timestamp, "string");
    assert.equal(typeof body.signature, "string");
    assert.ok(body.signature.length > 0);
    assert.equal(JSON.stringify(body).includes("test_cloud_secret_never_leak"), false);
  }
});












