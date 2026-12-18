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

  // 2. Canonical parameter sorting & exclusion (file, api_key, resource_type, cloud_name, signature excluded)
  const sortedSig = await buildCloudinaryUploadSignature(
    {
      timestamp: "1760000000",
      public_id: "vyz_test_01",
      overwrite: "false",
      folder: "vynoza/music",
      allowed_formats: "mp3,m4a,aac,wav,ogg,flac",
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
    `allowed_formats=mp3,m4a,aac,wav,ogg,flac&folder=vynoza/music&overwrite=false` +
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

  // Reproduce the previous bug: an unnormalized trailing newline in CLOUDINARY_API_SECRET causes 401 Invalid Signature
  const unnormalizedSecretSig = Buffer.from(
    await crypto.subtle.digest(
      "SHA-1",
      new TextEncoder().encode(
        `allowed_formats=mp3,m4a,aac,wav,ogg,flac&folder=vynoza/music&overwrite=false` +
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
      allowed_formats: "mp3,m4a,aac,wav,ogg,flac",
    },
    cleanApiSecret
  );
  assert.equal(rejectedUpload.status, 401);
  assert.match(rejectedUpload.body.error.message, /Invalid Signature/);

  // 3. Full Worker -> Mocked Cloudinary flow with dirty secret formatting in Cloudflare env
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






