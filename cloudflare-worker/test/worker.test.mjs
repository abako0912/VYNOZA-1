import assert from "node:assert/strict";
import { test } from "node:test";
import { handleRequest, resetWorkerCachesForTest } from "../src/index.mjs";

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

  return { firebasePrivateKey: firebaseKeyPair.privateKey, firebasePublicJwk, saPem: pem };
}

async function signFirebaseJwt(privateKey, uid, nowSec, ttlSec = 3600) {
  const header = uint8ToB64Url(Buffer.from(JSON.stringify({ alg: "RS256", kid: "test_kid_1" })));
  const payload = uint8ToB64Url(
    Buffer.from(
      JSON.stringify({
        aud: PROJECT_ID,
        iss: `https://securetoken.google.com/${PROJECT_ID}`,
        sub: uid,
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
    if (target.endsWith("/documents/videos/vid_1")) {
      return new Response(JSON.stringify({ fields: { authorId: { stringValue: "alice" } } }), {
        status: 200,
      });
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

  // 2. Valid like dispatch sends 1 FCM push and deletes 1 UNREGISTERED stale token
  const likeRes = await handleRequest(
    new Request("https://worker.test/notify", {
      method: "POST",
      headers: {
        authorization: `Bearer ${bobJwt}`,
        "content-type": "application/json",
      },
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
      headers: { authorization: `Bearer ${bobJwt}`, "content-type": "application/json" },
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
      headers: { authorization: `Bearer ${bobJwt}`, "content-type": "application/json" },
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
      headers: { authorization: `Bearer ${bobJwt}`, "content-type": "application/json" },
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
      headers: { authorization: `Bearer ${bobJwt}`, "content-type": "application/json" },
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
      headers: { authorization: `Bearer ${bobJwt}`, "content-type": "application/json" },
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
      headers: { authorization: `Bearer ${expiredJwt}`, "content-type": "application/json" },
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
      headers: { authorization: `Bearer ${bobJwt}`, "content-type": "application/json" },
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
      headers: { authorization: `Bearer ${bobJwt}`, "content-type": "application/json" },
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
