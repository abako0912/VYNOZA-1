const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated guests can read only public non-private content and cannot write any collection", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const now = new Date(Date.now() - 10000);
    await db.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@vynoza.app",
      accountTier: "standard",
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_pub",
      displayName: "Alice Public",
      bio: "",
      discoverable: true,
      privateAccount: false,
      followersCount: 0,
      followingCount: 0,
      videosCount: 1,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("videos").doc("vid_guest_pub").set({
      authorId: ALICE_UID,
      authorUsername: "alice_pub",
      caption: "Public clip",
      visibility: "public",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("videos").doc("vid_guest_priv").set({
      authorId: ALICE_UID,
      authorUsername: "alice_pub",
      caption: "Private clip",
      visibility: "private",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  // Allowed: discoverable non-private public profiles and author-pinned public videos
  await assertSucceeds(
    unauthDb
      .collection("users_public")
      .where("discoverable", "==", true)
      .where("privateAccount", "==", false)
      .get()
  );
  await assertSucceeds(
    unauthDb
      .collection("videos")
      .where("authorId", "==", ALICE_UID)
      .where("visibility", "==", "public")
      .get()
  );
  // Denied: private PII, unpinned videos list, private videos, and all writes
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("videos").where("visibility", "==", "public").get());
  await assertFails(unauthDb.collection("videos").doc("vid_guest_priv").get());
  await assertFails(
    unauthDb.collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice",
      displayName: "Alice",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Private account (/users/{uid}): owner-only read/write & PII isolation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 1000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@vynoza.app",
      accountTier: "standard",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob cannot read or modify Alice's private PII document
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      email: "hijack@vynoza.app",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Alice cannot inject ghost fields or change immutable accountTier
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      accountTier: "admin",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Public profile (/users_public/{uid}): creation, partial update, Discover query, and negative bounds", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  // Reject inflated initial follower counts
  await assertFails(
    aliceDb.collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "Creator",
      discoverable: true,
      followersCount: 9999,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Reject @DocumentId "id" key in payload
  await assertFails(
    aliceDb.collection("users_public").doc(ALICE_UID).set({
      id: ALICE_UID,
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "Creator",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Valid creation matching Kotlin UserPublicProfileRepository atomic profile + username transaction
  const createProfileBatch = aliceDb.batch();
  createProfileBatch.set(aliceDb.collection("users_public").doc(ALICE_UID), {
    userId: ALICE_UID,
    username: "alice_v",
    displayName: "Alice Vynoza",
    bio: "Short video creator",
    discoverable: true,
    privateAccount: false,
    followersCount: 0,
    followingCount: 0,
    videosCount: 0,
    createdAt: now,
    updatedAt: now,
  });
  createProfileBatch.set(aliceDb.collection("usernames").doc("alice_v"), {
    userId: ALICE_UID,
    username: "alice_v",
    updatedAt: now,
  });
  await assertSucceeds(createProfileBatch.commit());

  // Partial update by owner succeeds
  await assertSucceeds(
    aliceDb.collection("users_public").doc(ALICE_UID).update({
      displayName: "Alice V.",
      bio: "Filmmaker & creator",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Owner cannot spoof followersCount or tamper with createdAt
  await assertFails(
    aliceDb.collection("users_public").doc(ALICE_UID).update({
      followersCount: 500,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Bob cannot modify Alice's profile
  await assertFails(
    bobDb.collection("users_public").doc(ALICE_UID).update({
      bio: "Hacked",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Unpinned collection scans, unfiltered queries, and queries omitting privateAccount==false fail;
  // pinned aligned Discover query succeeds when privateAccount==false and unblocked, and blocks private/blocked profiles
  await assertFails(
    bobDb.collection("users_public").where("discoverable", "==", true).get()
  );
  await assertFails(bobDb.collection("users_public").get());
  await assertFails(
    bobDb
      .collection("users_public")
      .where("userId", "==", ALICE_UID)
      .where("discoverable", "==", true)
      .get()
  );
  await assertSucceeds(
    bobDb
      .collection("users_public")
      .where("userId", "==", ALICE_UID)
      .where("discoverable", "==", true)
      .where("privateAccount", "==", false)
      .get()
  );

  // Setting privateAccount=true hides Alice's profile from aligned Discover queries and blocks unaligned ones
  await assertSucceeds(
    aliceDb.collection("users_public").doc(ALICE_UID).update({
      privateAccount: true,
      updatedAt: new Date(Date.now() - 250),
    })
  );
  const privateDiscoverSnap = await assertSucceeds(
    bobDb
      .collection("users_public")
      .where("userId", "==", ALICE_UID)
      .where("discoverable", "==", true)
      .where("privateAccount", "==", false)
      .get()
  );
  if (!privateDiscoverSnap.empty) {
    throw new Error("Expected privateAccount=true profile to be excluded from Discover query");
  }
  await assertFails(
    bobDb
      .collection("users_public")
      .where("userId", "==", ALICE_UID)
      .where("discoverable", "==", true)
      .get()
  );

  // Restoring privateAccount=false re-enables aligned Discover query, unless blocked
  await assertSucceeds(
    aliceDb.collection("users_public").doc(ALICE_UID).update({
      privateAccount: false,
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertSucceeds(
    bobDb
      .collection("users_public")
      .where("userId", "==", ALICE_UID)
      .where("discoverable", "==", true)
      .where("privateAccount", "==", false)
      .get()
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("blocked").doc(BOB_UID).set({
      blockedUserId: BOB_UID,
      blockedUsername: "bob_v",
      blockedDisplayName: "Bob",
      createdAt: new Date(Date.now() - 50),
    })
  );
  await assertFails(
    bobDb
      .collection("users_public")
      .where("userId", "==", ALICE_UID)
      .where("discoverable", "==", true)
      .where("privateAccount", "==", false)
      .get()
  );
});

test("Videos (/videos/{videoId}): owner creation, visibility query alignment, and negative checks", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    await ctx.firestore().collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  // Create public video metadata
  await assertSucceeds(
    aliceDb.collection("videos").doc("vid_001").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "First Vynoza clip",
      visibility: "public",
      status: "pending_storage",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Create private video metadata
  await assertSucceeds(
    aliceDb.collection("videos").doc("vid_priv").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Private draft",
      visibility: "private",
      status: "pending_storage",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Reject future timestamp tampering
  await assertFails(
    aliceDb.collection("videos").doc("vid_future").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Future",
      visibility: "public",
      status: "pending_storage",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: new Date(Date.now() + 60000),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Alice publishes ready Cloudinary video post + increments videosCount atomically
  const batch = aliceDb.batch();
  batch.set(aliceDb.collection("videos").doc("vid_cloudinary_001"), {
    authorId: ALICE_UID,
    authorUsername: "alice_v",
    caption: "Live on VYNOZA",
    visibility: "public",
    status: "ready",
    storagePath: "vynoza/alice_clip_001",
    playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1732150000/vynoza/alice_clip_001.mp4",
    likesCount: 0,
    commentsCount: 0,
    sharesCount: 0,
    createdAt: now,
    updatedAt: now,
  });
  batch.update(aliceDb.collection("users_public").doc(ALICE_UID), {
    videosCount: 1,
    updatedAt: now,
  });
  await assertSucceeds(batch.commit());

  // Bob can query Alice's public videos (scoped by authorId) and sees Alice's published Cloudinary post,
  // while unscoped collection-wide list queries are rejected so privateAccount/blocking cannot be bypassed
  const bobFeedSnap = await assertSucceeds(
    bobDb
      .collection("videos")
      .where("authorId", "==", ALICE_UID)
      .where("visibility", "==", "public")
      .get()
  );
  const publicIds = bobFeedSnap.docs.map((d) => d.id);
  if (!publicIds.includes("vid_cloudinary_001")) {
    throw new Error("Expected second authenticated user to see published public video");
  }
  await assertFails(bobDb.collection("videos").where("visibility", "==", "public").get());

  // Bob cannot read Alice's private draft, cannot run unfiltered list
  await assertFails(bobDb.collection("videos").doc("vid_priv").get());
  await assertFails(bobDb.collection("videos").get());

  // Alice can query her own videos on Profile
  const aliceProfileSnap = await assertSucceeds(
    aliceDb.collection("videos").where("authorId", "==", ALICE_UID).get()
  );
  if (!aliceProfileSnap.docs.some((d) => d.id === "vid_cloudinary_001")) {
    throw new Error("Expected uploader profile query to return published video");
  }
});

test("Notifications & Following subcollections: strict owner isolation and parent existence", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    await ctx.firestore().collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(BOB_UID).set({
      userId: BOB_UID,
      username: "bob_v",
      displayName: "Bob",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 1000);

  // Standalone uncoupled follow write without reciprocal /followers and followersCount must fail
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID).set({
      followerId: BOB_UID,
      targetUserId: ALICE_UID,
      targetUsername: "alice_v",
      createdAt: now,
    })
  );

  // Bob atomically follows Alice (updates following, Alice's followers, and both counts)
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const followingRef = bobDb.collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID);
      const followerRef = bobDb.collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID);
      const bobRef = bobDb.collection("users_public").doc(BOB_UID);
      const aliceRef = bobDb.collection("users_public").doc(ALICE_UID);
      const bobSnap = await tx.get(bobRef);
      const aliceSnap = await tx.get(aliceRef);
      tx.set(followingRef, {
        followerId: BOB_UID,
        targetUserId: ALICE_UID,
        targetUsername: "alice_v",
        createdAt: now,
      });
      tx.set(followerRef, {
        followerId: BOB_UID,
        targetUserId: ALICE_UID,
        followerUsername: "bob_v",
        createdAt: now,
      });
      tx.update(bobRef, {
        followingCount: bobSnap.data().followingCount + 1,
        updatedAt: now,
      });
      tx.update(aliceRef, {
        followersCount: aliceSnap.data().followersCount + 1,
        updatedAt: now,
      });
    })
  );

  // Cannot follow self
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("following").doc(BOB_UID).set({
      followerId: BOB_UID,
      targetUserId: BOB_UID,
      targetUsername: "bob_v",
      createdAt: now,
    })
  );

  // Bob creates follow notification for Alice
  await assertSucceeds(
    bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("notif_1").set({
      recipientId: ALICE_UID,
      actorId: BOB_UID,
      actorUsername: "bob_v",
      type: "follow",
      message: "@bob_v started following you",
      read: false,
      createdAt: now,
    })
  );

  // Bob cannot read Alice's notifications
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("notifications").get());

  // Alice can read & mark her notification as read
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("notifications").get());
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("notifications").doc("notif_1").update({
      read: true,
    })
  );
});

test("Video likes (/videos/{id}/likes & /users/{uid}/liked_videos): atomic transactions, multi-account consistency, and anti-spoofing", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    await ctx.firestore().collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 2,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(BOB_UID).set({
      userId: BOB_UID,
      username: "bob_v",
      displayName: "Bob",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_public").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Public clip",
      visibility: "public",
      status: "ready",
      storagePath: "vynoza/videos/pub",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/pub.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_private").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Private clip",
      visibility: "private",
      status: "ready",
      storagePath: "vynoza/videos/priv",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/priv.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  async function toggleLikeTx(db, uid, videoId) {
    const videoRef = db.collection("videos").doc(videoId);
    const videoLikeRef = videoRef.collection("likes").doc(uid);
    const userLikedRef = db.collection("users").doc(uid).collection("liked_videos").doc(videoId);
    return db.runTransaction(async (tx) => {
      const videoSnap = await tx.get(videoRef);
      const videoLikeSnap = await tx.get(videoLikeRef);
      const userLikedSnap = await tx.get(userLikedRef);
      const currentLikes = videoSnap.data().likesCount;
      const now = new Date(Date.now() - 500);
      if (videoLikeSnap.exists) {
        tx.delete(videoLikeRef);
        if (userLikedSnap.exists) {
          tx.delete(userLikedRef);
        }
        tx.update(videoRef, { likesCount: currentLikes - 1, updatedAt: now });
        return false;
      } else {
        const payload = { videoId, userId: uid, createdAt: now };
        tx.set(videoLikeRef, payload);
        tx.set(userLikedRef, payload);
        tx.update(videoRef, { likesCount: currentLikes + 1, updatedAt: now });
        return true;
      }
    });
  }

  // Unauthenticated user cannot like or read liked_videos
  await assertFails(
    unauthDb.collection("videos").doc("vid_public").collection("likes").doc("anon").set({
      videoId: "vid_public",
      userId: "anon",
      createdAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("liked_videos").get());

  // Cannot create standalone like doc without updating likesCount + liked_videos
  await assertFails(
    bobDb.collection("videos").doc("vid_public").collection("likes").doc(BOB_UID).set({
      videoId: "vid_public",
      userId: BOB_UID,
      createdAt: new Date(Date.now() - 500),
    })
  );

  // Cannot inflate likesCount directly without atomic like record
  await assertFails(
    bobDb.collection("videos").doc("vid_public").update({
      likesCount: 5,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Account A (Alice) likes her own public video (0 -> 1)
  const aliceLiked = await assertSucceeds(toggleLikeTx(aliceDb, ALICE_UID, "vid_public"));
  if (aliceLiked !== true) throw new Error("Expected Alice like to succeed");

  // Duplicate +1 transaction when Alice already liked must fail
  await assertFails(
    aliceDb.runTransaction(async (tx) => {
      const videoRef = aliceDb.collection("videos").doc("vid_public");
      const snap = await tx.get(videoRef);
      const now = new Date(Date.now() - 200);
      const payload = { videoId: "vid_public", userId: ALICE_UID, createdAt: now };
      tx.set(videoRef.collection("likes").doc(ALICE_UID), payload);
      tx.set(aliceDb.collection("users").doc(ALICE_UID).collection("liked_videos").doc("vid_public"), payload);
      tx.update(videoRef, { likesCount: snap.data().likesCount + 1, updatedAt: now });
    })
  );

  // Account B (Bob) likes Alice's public video (1 -> 2)
  const bobLiked = await assertSucceeds(toggleLikeTx(bobDb, BOB_UID, "vid_public"));
  if (bobLiked !== true) throw new Error("Expected Bob like to succeed");

  // Both Account A and Account B observe consistent likesCount == 2 and their own liked_videos list
  const aliceVideoSnap = await assertSucceeds(aliceDb.collection("videos").doc("vid_public").get());
  const bobVideoSnap = await assertSucceeds(bobDb.collection("videos").doc("vid_public").get());
  if (aliceVideoSnap.data().likesCount !== 2 || bobVideoSnap.data().likesCount !== 2) {
    throw new Error(`Expected consistent likesCount 2, got ${aliceVideoSnap.data().likesCount} / ${bobVideoSnap.data().likesCount}`);
  }
  const aliceLikedList = await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("liked_videos").get()
  );
  const bobLikedList = await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("liked_videos").get()
  );
  if (!aliceLikedList.docs.some((d) => d.id === "vid_public") || !bobLikedList.docs.some((d) => d.id === "vid_public")) {
    throw new Error("Expected both accounts' liked_videos subcollections to contain vid_public");
  }

  // Cross-user isolation: Bob cannot read Alice's liked_videos, forge Alice's like, or delete Alice's like
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("liked_videos").get());
  await assertFails(
    bobDb.collection("videos").doc("vid_public").collection("likes").doc(ALICE_UID).delete()
  );

  // Bob cannot like Alice's private video, whereas Alice can like her own private video
  await assertFails(toggleLikeTx(bobDb, BOB_UID, "vid_private"));
  await assertSucceeds(toggleLikeTx(aliceDb, ALICE_UID, "vid_private"));

  // Unlike flow: Alice unlikes (2 -> 1), then Bob unlikes (1 -> 0)
  const aliceUnliked = await assertSucceeds(toggleLikeTx(aliceDb, ALICE_UID, "vid_public"));
  const bobUnliked = await assertSucceeds(toggleLikeTx(bobDb, BOB_UID, "vid_public"));
  if (aliceUnliked !== false || bobUnliked !== false) {
    throw new Error("Expected both unlikes to return false");
  }

  const finalVideoSnap = await assertSucceeds(bobDb.collection("videos").doc("vid_public").get());
  if (finalVideoSnap.data().likesCount !== 0) {
    throw new Error(`Expected final likesCount == 0, got ${finalVideoSnap.data().likesCount}`);
  }

  // Cannot decrement likesCount below 0
  await assertFails(
    bobDb.collection("videos").doc("vid_public").update({
      likesCount: -1,
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test("Video comments (/videos/{id}/comments): atomic transactions, author ownership, empty rejection, and private isolation", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    await ctx.firestore().collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "",
      avatarUrl: "https://example.com/alice.png",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 2,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(BOB_UID).set({
      userId: BOB_UID,
      username: "bob_v",
      displayName: "Bob",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_public").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Public clip",
      visibility: "public",
      status: "ready",
      storagePath: "vynoza/videos/pub",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/pub.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_private").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Private clip",
      visibility: "private",
      status: "ready",
      storagePath: "vynoza/videos/priv",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/priv.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  async function addCommentTx(db, uid, username, displayName, avatarUrl, videoId, commentId, text) {
    const videoRef = db.collection("videos").doc(videoId);
    const commentRef = videoRef.collection("comments").doc(commentId);
    return db.runTransaction(async (tx) => {
      const videoSnap = await tx.get(videoRef);
      const currentComments = videoSnap.data().commentsCount;
      const now = new Date(Date.now() - 400);
      const payload = {
        videoId,
        authorId: uid,
        authorUsername: username,
        authorDisplayName: displayName,
        text,
        createdAt: now,
      };
      if (avatarUrl) {
        payload.authorAvatarUrl = avatarUrl;
      }
      tx.set(commentRef, payload);
      tx.update(videoRef, {
        commentsCount: currentComments + 1,
        lastCommentId: commentId,
        updatedAt: now,
      });
    });
  }

  async function deleteCommentTx(db, videoId, commentId) {
    const videoRef = db.collection("videos").doc(videoId);
    const commentRef = videoRef.collection("comments").doc(commentId);
    return db.runTransaction(async (tx) => {
      const videoSnap = await tx.get(videoRef);
      await tx.get(commentRef);
      const currentComments = videoSnap.data().commentsCount;
      const now = new Date(Date.now() - 200);
      tx.delete(commentRef);
      tx.update(videoRef, {
        commentsCount: currentComments - 1,
        lastCommentId: commentId,
        updatedAt: now,
      });
    });
  }

  // Unauthenticated cannot read or comment
  await assertFails(unauthDb.collection("videos").doc("vid_public").collection("comments").get());
  await assertFails(
    unauthDb.collection("videos").doc("vid_public").collection("comments").doc("cmt_anon").set({
      videoId: "vid_public",
      authorId: "anon",
      authorUsername: "anon_user",
      authorDisplayName: "Anon",
      text: "Hello",
      createdAt: new Date(Date.now() - 500),
    })
  );

  // Uncoupled comment write without atomic commentsCount update must fail
  await assertFails(
    bobDb.collection("videos").doc("vid_public").collection("comments").doc("cmt_uncoupled").set({
      videoId: "vid_public",
      authorId: BOB_UID,
      authorUsername: "bob_v",
      authorDisplayName: "Bob",
      text: "Should fail",
      createdAt: new Date(Date.now() - 500),
    })
  );

  // Direct commentsCount manipulation without creating a comment must fail
  await assertFails(
    bobDb.collection("videos").doc("vid_public").update({
      commentsCount: 42,
      lastCommentId: "cmt_fake",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Blank or whitespace-only comment must fail
  await assertFails(
    addCommentTx(bobDb, BOB_UID, "bob_v", "Bob", null, "vid_public", "cmt_blank", "   \n  ")
  );

  // Account A (Alice) comments on her own video (0 -> 1)
  await assertSucceeds(
    addCommentTx(
      aliceDb,
      ALICE_UID,
      "alice_v",
      "Alice",
      "https://example.com/alice.png",
      "vid_public",
      "cmt_alice_1",
      "First clip on VYNOZA!"
    )
  );

  // Account B (Bob) comments on Alice's public video (1 -> 2)
  await assertSucceeds(
    addCommentTx(
      bobDb,
      BOB_UID,
      "bob_v",
      "Bob",
      null,
      "vid_public",
      "cmt_bob_1",
      "Love the lighting!"
    )
  );

  // Both accounts read consistent comments list and commentsCount == 2
  const bobCommentsSnap = await assertSucceeds(
    bobDb.collection("videos").doc("vid_public").collection("comments").get()
  );
  if (bobCommentsSnap.docs.length !== 2) {
    throw new Error(`Expected 2 comments, got ${bobCommentsSnap.docs.length}`);
  }
  const aliceVideoSnap = await assertSucceeds(aliceDb.collection("videos").doc("vid_public").get());
  if (aliceVideoSnap.data().commentsCount !== 2) {
    throw new Error(`Expected commentsCount == 2, got ${aliceVideoSnap.data().commentsCount}`);
  }

  // Comments are immutable (cannot update another user's or own comment directly)
  await assertFails(
    bobDb.collection("videos").doc("vid_public").collection("comments").doc("cmt_alice_1").update({
      text: "Hijacked",
    })
  );
  await assertFails(
    bobDb.collection("videos").doc("vid_public").collection("comments").doc("cmt_bob_1").update({
      text: "Edited",
    })
  );

  // Cross-user deletion must fail: Bob cannot delete Alice's comment, and video owner Alice cannot delete Bob's comment
  await assertFails(deleteCommentTx(bobDb, "vid_public", "cmt_alice_1"));
  await assertFails(deleteCommentTx(aliceDb, "vid_public", "cmt_bob_1"));

  // Private video isolation: Bob cannot read or comment on Alice's private video
  await assertFails(bobDb.collection("videos").doc("vid_private").collection("comments").get());
  await assertFails(
    addCommentTx(bobDb, BOB_UID, "bob_v", "Bob", null, "vid_private", "cmt_bob_priv", "Sneaky")
  );

  // Owner deletion succeeds atomically: Bob deletes cmt_bob_1 (2 -> 1), Alice deletes cmt_alice_1 (1 -> 0)
  await assertSucceeds(deleteCommentTx(bobDb, "vid_public", "cmt_bob_1"));
  await assertSucceeds(deleteCommentTx(aliceDb, "vid_public", "cmt_alice_1"));

  const finalVideoSnap = await assertSucceeds(bobDb.collection("videos").doc("vid_public").get());
  if (finalVideoSnap.data().commentsCount !== 0) {
    throw new Error(`Expected final commentsCount == 0, got ${finalVideoSnap.data().commentsCount}`);
  }
});

test("Saved videos (/users/{uid}/saved_videos/{videoId}): owner-only read/write, private isolation, and removal", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    await ctx.firestore().collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 2,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(BOB_UID).set({
      userId: BOB_UID,
      username: "bob_v",
      displayName: "Bob",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_public").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Public clip",
      visibility: "public",
      status: "ready",
      storagePath: "vynoza/videos/pub",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/pub.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_private").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Private clip",
      visibility: "private",
      status: "ready",
      storagePath: "vynoza/videos/priv",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/priv.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 500);

  // Unauthenticated cannot read or write saved videos
  await assertFails(unauthDb.collection("users").doc(BOB_UID).collection("saved_videos").get());
  await assertFails(
    unauthDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_public").set({
      videoId: "vid_public",
      userId: BOB_UID,
      createdAt: now,
    })
  );

  // Bob can save Alice's public video
  await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_public").set({
      videoId: "vid_public",
      userId: BOB_UID,
      createdAt: now,
    })
  );

  // Saved record is immutable (cannot update/tamper directly)
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_public").update({
      videoId: "vid_private",
    })
  );

  // Cross-user privacy: Alice cannot read, add to, or delete from Bob's saved list
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("saved_videos").get());
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_public").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_public").delete()
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_private").set({
      videoId: "vid_private",
      userId: BOB_UID,
      createdAt: now,
    })
  );

  // Bob cannot save Alice's private video or a nonexistent video
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_private").set({
      videoId: "vid_private",
      userId: BOB_UID,
      createdAt: now,
    })
  );
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_missing").set({
      videoId: "vid_missing",
      userId: BOB_UID,
      createdAt: now,
    })
  );

  // Owner can list their saved videos and remove them
  const bobSaved = await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("saved_videos").get()
  );
  if (bobSaved.docs.length !== 1 || bobSaved.docs[0].id !== "vid_public") {
    throw new Error(`Expected 1 saved video vid_public, got ${bobSaved.docs.length}`);
  }

  await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_public").delete()
  );
  const bobSavedAfterDelete = await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("saved_videos").get()
  );
  if (bobSavedAfterDelete.docs.length !== 0) {
    throw new Error(`Expected 0 saved videos after delete, got ${bobSavedAfterDelete.docs.length}`);
  }
});

test("Public user profile (/users_public/{uid} & /videos): public video query isolation, atomic follower count sync, and edit protection", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    await ctx.firestore().collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice_private@vynoza.app",
      accountTier: "standard",
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice Creator",
      bio: "Filmmaker",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 2,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(BOB_UID).set({
      userId: BOB_UID,
      username: "bob_v",
      displayName: "Bob Viewer",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_alice_pub").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Public showcase",
      visibility: "public",
      status: "ready",
      storagePath: "vynoza/videos/pub",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/pub.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      viewsCount: 120,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_alice_priv").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Secret draft",
      visibility: "private",
      status: "ready",
      storagePath: "vynoza/videos/priv",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/priv.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Bob can read Alice's public profile but cannot read Alice's private /users/{uid} PII
  const alicePubSnap = await assertSucceeds(bobDb.collection("users_public").doc(ALICE_UID).get());
  if (alicePubSnap.data().username !== "alice_v") {
    throw new Error("Expected Bob to read Alice's public profile");
  }
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());

  // Bob can query Alice's public videos and receives ONLY public videos
  const alicePublicVideos = await assertSucceeds(
    bobDb
      .collection("videos")
      .where("authorId", "==", ALICE_UID)
      .where("visibility", "==", "public")
      .get()
  );
  if (
    alicePublicVideos.docs.length !== 1 ||
    alicePublicVideos.docs[0].id !== "vid_alice_pub"
  ) {
    throw new Error(`Expected only vid_alice_pub, got ${alicePublicVideos.docs.map((d) => d.id)}`);
  }

  // Bob CANNOT query Alice's videos without visibility == 'public' filter
  await assertFails(
    bobDb.collection("videos").where("authorId", "==", ALICE_UID).get()
  );

  // Bob CANNOT edit Alice's public profile or spoof followersCount standalone
  await assertFails(
    bobDb.collection("users_public").doc(ALICE_UID).update({
      bio: "Unauthorized bio edit",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    bobDb.collection("users_public").doc(ALICE_UID).update({
      followersCount: 1,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Bob atomically follows Alice -> Bob.followingCount (0 -> 1), Alice.followersCount (0 -> 1), and both edges exist
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const followingRef = bobDb.collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID);
      const followerRef = bobDb.collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID);
      const bobRef = bobDb.collection("users_public").doc(BOB_UID);
      const aliceRef = bobDb.collection("users_public").doc(ALICE_UID);
      const followingSnap = await tx.get(followingRef);
      const followerSnap = await tx.get(followerRef);
      const bobSnap = await tx.get(bobRef);
      const aliceSnap = await tx.get(aliceRef);
      if (followingSnap.exists || followerSnap.exists) throw new Error("Unexpected existing edge");
      const now = new Date(Date.now() - 300);
      tx.set(followingRef, {
        followerId: BOB_UID,
        targetUserId: ALICE_UID,
        targetUsername: "alice_v",
        createdAt: now,
      });
      tx.set(followerRef, {
        followerId: BOB_UID,
        targetUserId: ALICE_UID,
        followerUsername: "bob_v",
        createdAt: now,
      });
      tx.update(bobRef, {
        followingCount: bobSnap.data().followingCount + 1,
        updatedAt: now,
      });
      tx.update(aliceRef, {
        followersCount: aliceSnap.data().followersCount + 1,
        updatedAt: now,
      });
    })
  );

  const aliceAfterFollow = await assertSucceeds(bobDb.collection("users_public").doc(ALICE_UID).get());
  const bobAfterFollow = await assertSucceeds(bobDb.collection("users_public").doc(BOB_UID).get());
  const aliceFollowersAfterFollow = await assertSucceeds(
    bobDb.collection("users").doc(ALICE_UID).collection("followers").get()
  );
  if (
    aliceAfterFollow.data().followersCount !== 1 ||
    bobAfterFollow.data().followingCount !== 1 ||
    aliceFollowersAfterFollow.docs.length !== 1
  ) {
    throw new Error("Expected synchronized followersCount == 1, followers edge == 1, and followingCount == 1");
  }

  // Bob atomically unfollows Alice -> both edges deleted and both counts return to 0
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const followingRef = bobDb.collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID);
      const followerRef = bobDb.collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID);
      const bobRef = bobDb.collection("users_public").doc(BOB_UID);
      const aliceRef = bobDb.collection("users_public").doc(ALICE_UID);
      await tx.get(followingRef);
      await tx.get(followerRef);
      const bobSnap = await tx.get(bobRef);
      const aliceSnap = await tx.get(aliceRef);
      const now = new Date(Date.now() - 200);
      tx.delete(followingRef);
      tx.delete(followerRef);
      tx.update(bobRef, {
        followingCount: bobSnap.data().followingCount - 1,
        updatedAt: now,
      });
      tx.update(aliceRef, {
        followersCount: aliceSnap.data().followersCount - 1,
        updatedAt: now,
      });
    })
  );

  const aliceAfterUnfollow = await assertSucceeds(bobDb.collection("users_public").doc(ALICE_UID).get());
  const bobAfterUnfollow = await assertSucceeds(bobDb.collection("users_public").doc(BOB_UID).get());
  const aliceFollowersAfterUnfollow = await assertSucceeds(
    bobDb.collection("users").doc(ALICE_UID).collection("followers").get()
  );
  if (
    aliceAfterUnfollow.data().followersCount !== 0 ||
    bobAfterUnfollow.data().followingCount !== 0 ||
    aliceFollowersAfterUnfollow.docs.length !== 0
  ) {
    throw new Error("Expected synchronized followersCount == 0, followers edge == 0, and followingCount == 0 after unfollow");
  }
});

test("Followers subcollection (/users/{uid}/followers): reads, anti-spoofing, duplicate guard, and legacy unfollow preservation", async () => {
  const CARA_UID = "cara_uid_789";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    await ctx.firestore().collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(BOB_UID).set({
      userId: BOB_UID,
      username: "bob_v",
      displayName: "Bob",
      bio: "",
      discoverable: true,
      followersCount: 0,
      followingCount: 1,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    // Legacy following edge without reciprocal /followers doc and with Alice followersCount == 0
    await ctx.firestore().collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID).set({
      followerId: BOB_UID,
      targetUserId: ALICE_UID,
      targetUsername: "alice_v",
      createdAt: now,
    });
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const caraDb = testEnv.authenticatedContext(CARA_UID).firestore();

  // Unauthenticated cannot read or write /followers
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("followers").get());

  // Legacy unfollow preserves cleanup: Bob can delete legacy /following edge when /followers didn't exist
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const followingRef = bobDb.collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID);
      const bobRef = bobDb.collection("users_public").doc(BOB_UID);
      const bobSnap = await tx.get(bobRef);
      tx.delete(followingRef);
      tx.update(bobRef, {
        followingCount: bobSnap.data().followingCount - 1,
        updatedAt: new Date(Date.now() - 500),
      });
    })
  );

  // Bob cannot write standalone /followers without following edge & followersCount + 1
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID).set({
      followerId: BOB_UID,
      targetUserId: ALICE_UID,
      followerUsername: "bob_v",
      createdAt: new Date(Date.now() - 500),
    })
  );

  // Bob cannot spoof follower doc as Cara
  await assertFails(
    bobDb.runTransaction(async (tx) => {
      const followingRef = bobDb.collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID);
      const followerRef = bobDb.collection("users").doc(ALICE_UID).collection("followers").doc(CARA_UID);
      const aliceRef = bobDb.collection("users_public").doc(ALICE_UID);
      const aliceSnap = await tx.get(aliceRef);
      const now = new Date(Date.now() - 400);
      tx.set(followingRef, {
        followerId: BOB_UID,
        targetUserId: ALICE_UID,
        targetUsername: "alice_v",
        createdAt: now,
      });
      tx.set(followerRef, {
        followerId: CARA_UID,
        targetUserId: ALICE_UID,
        followerUsername: "cara_k",
        createdAt: now,
      });
      tx.update(aliceRef, {
        followersCount: aliceSnap.data().followersCount + 1,
        updatedAt: now,
      });
    })
  );

  // Valid atomic follow by Bob creates both sides & updates counts
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const followingRef = bobDb.collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID);
      const followerRef = bobDb.collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID);
      const bobRef = bobDb.collection("users_public").doc(BOB_UID);
      const aliceRef = bobDb.collection("users_public").doc(ALICE_UID);
      const bobSnap = await tx.get(bobRef);
      const aliceSnap = await tx.get(aliceRef);
      const now = new Date(Date.now() - 300);
      tx.set(followingRef, {
        followerId: BOB_UID,
        targetUserId: ALICE_UID,
        targetUsername: "alice_v",
        createdAt: now,
      });
      tx.set(followerRef, {
        followerId: BOB_UID,
        targetUserId: ALICE_UID,
        followerUsername: "bob_v",
        createdAt: now,
      });
      tx.update(bobRef, {
        followingCount: bobSnap.data().followingCount + 1,
        updatedAt: now,
      });
      tx.update(aliceRef, {
        followersCount: aliceSnap.data().followersCount + 1,
        updatedAt: now,
      });
    })
  );

  // Both Alice (owner) and Cara (authenticated viewer) can read Alice's /followers records
  const aliceRead = await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("followers").get());
  const caraRead = await assertSucceeds(caraDb.collection("users").doc(ALICE_UID).collection("followers").get());
  if (aliceRead.docs.length !== 1 || caraRead.docs.length !== 1) {
    throw new Error("Expected both Alice and Cara to read 1 follower record");
  }

  // Duplicate follow increment when follower edge already exists must fail
  await assertFails(
    bobDb.runTransaction(async (tx) => {
      const aliceRef = bobDb.collection("users_public").doc(ALICE_UID);
      const aliceSnap = await tx.get(aliceRef);
      tx.update(aliceRef, {
        followersCount: aliceSnap.data().followersCount + 1,
        updatedAt: new Date(Date.now() - 200),
      });
    })
  );
});

test("Atomic social notifications: like/comment/follow transactions, anti-forgery, legacy comment compat, FCM tokens, and preferences", async () => {
  const CARA_UID = "cara_uid_789";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    for (const [uid, uname, name] of [
      [ALICE_UID, "alice_v", "Alice"],
      [BOB_UID, "bob_v", "Bob"],
      [CARA_UID, "cara_k", "Cara"],
    ]) {
      await ctx.firestore().collection("users_public").doc(uid).set({
        userId: uid,
        username: uname,
        displayName: name,
        bio: "",
        discoverable: true,
        followersCount: 0,
        followingCount: 0,
        videosCount: uid === ALICE_UID ? 1 : 0,
        createdAt: now,
        updatedAt: now,
      });
    }
    await ctx.firestore().collection("videos").doc("vid_atomic_1").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Atomic notification clip",
      visibility: "public",
      status: "ready",
      storagePath: "vynoza/videos/atomic",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/atomic.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const caraDb = testEnv.authenticatedContext(CARA_UID).firestore();

  // 1. Forged notifications WITHOUT canonical like/comment/follow must FAIL
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("forged_like").set({
      recipientId: ALICE_UID,
      actorId: BOB_UID,
      actorUsername: "bob_v",
      type: "like",
      targetVideoId: "vid_atomic_1",
      message: "@bob_v liked your video",
      read: false,
      createdAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("forged_follow").set({
      recipientId: ALICE_UID,
      actorId: BOB_UID,
      actorUsername: "bob_v",
      type: "follow",
      message: "@bob_v started following you",
      read: false,
      createdAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("forged_system").set({
      recipientId: ALICE_UID,
      actorId: BOB_UID,
      actorUsername: "bob_v",
      type: "system",
      message: "Fake system alert",
      read: false,
      createdAt: new Date(Date.now() - 500),
    })
  );

  // 2. Atomic LIKE transaction (4 writes: likes, liked_videos, video likesCount, notification) SUCCEEDS
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const videoRef = bobDb.collection("videos").doc("vid_atomic_1");
      const likeRef = videoRef.collection("likes").doc(BOB_UID);
      const likedRef = bobDb.collection("users").doc(BOB_UID).collection("liked_videos").doc("vid_atomic_1");
      const notifRef = bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("notif_like_1");
      const videoSnap = await tx.get(videoRef);
      const now = new Date(Date.now() - 400);
      tx.set(likeRef, { videoId: "vid_atomic_1", userId: BOB_UID, createdAt: now });
      tx.set(likedRef, { videoId: "vid_atomic_1", userId: BOB_UID, createdAt: now });
      tx.update(videoRef, { likesCount: videoSnap.data().likesCount + 1, updatedAt: now });
      tx.set(notifRef, {
        recipientId: ALICE_UID,
        actorId: BOB_UID,
        actorUsername: "bob_v",
        type: "like",
        targetVideoId: "vid_atomic_1",
        message: "@bob_v liked your video",
        read: false,
        createdAt: now,
      });
    })
  );

  // Self-notification (Alice liking her own video and writing notification to herself) must FAIL
  await assertFails(
    aliceDb.runTransaction(async (tx) => {
      const videoRef = aliceDb.collection("videos").doc("vid_atomic_1");
      const likeRef = videoRef.collection("likes").doc(ALICE_UID);
      const likedRef = aliceDb.collection("users").doc(ALICE_UID).collection("liked_videos").doc("vid_atomic_1");
      const notifRef = aliceDb.collection("users").doc(ALICE_UID).collection("notifications").doc("notif_self_like");
      const videoSnap = await tx.get(videoRef);
      const now = new Date(Date.now() - 350);
      tx.set(likeRef, { videoId: "vid_atomic_1", userId: ALICE_UID, createdAt: now });
      tx.set(likedRef, { videoId: "vid_atomic_1", userId: ALICE_UID, createdAt: now });
      tx.update(videoRef, { likesCount: videoSnap.data().likesCount + 1, updatedAt: now });
      tx.set(notifRef, {
        recipientId: ALICE_UID,
        actorId: ALICE_UID,
        actorUsername: "alice_v",
        type: "like",
        targetVideoId: "vid_atomic_1",
        message: "@alice_v liked your video",
        read: false,
        createdAt: now,
      });
    })
  );

  // 3. Atomic COMMENT transaction with targetCommentId (3 writes: comment, video, notification) SUCCEEDS
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const videoRef = bobDb.collection("videos").doc("vid_atomic_1");
      const commentRef = videoRef.collection("comments").doc("cmt_bob_1");
      const notifRef = bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("notif_cmt_1");
      const videoSnap = await tx.get(videoRef);
      const now = new Date(Date.now() - 300);
      tx.set(commentRef, {
        videoId: "vid_atomic_1",
        authorId: BOB_UID,
        authorUsername: "bob_v",
        authorDisplayName: "Bob",
        text: "Fire edit!",
        createdAt: now,
      });
      tx.update(videoRef, {
        commentsCount: videoSnap.data().commentsCount + 1,
        lastCommentId: "cmt_bob_1",
        updatedAt: now,
      });
      tx.set(notifRef, {
        recipientId: ALICE_UID,
        actorId: BOB_UID,
        actorUsername: "bob_v",
        type: "comment",
        targetVideoId: "vid_atomic_1",
        targetCommentId: "cmt_bob_1",
        message: "@bob_v commented: Fire edit!",
        read: false,
        createdAt: now,
      });
    })
  );

  // Cara CANNOT forge a comment notification referencing Bob's targetCommentId!
  await assertFails(
    caraDb.collection("users").doc(ALICE_UID).collection("notifications").doc("forged_cmt_cara").set({
      recipientId: ALICE_UID,
      actorId: CARA_UID,
      actorUsername: "cara_k",
      type: "comment",
      targetVideoId: "vid_atomic_1",
      targetCommentId: "cmt_bob_1",
      message: "@cara_k spoofed comment",
      read: false,
      createdAt: new Date(Date.now() - 250),
    })
  );

  // Comment notification WITHOUT targetCommentId must FAIL even when commentsCount > 0
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("legacy_cmt_notif").set({
      recipientId: ALICE_UID,
      actorId: BOB_UID,
      actorUsername: "bob_v",
      type: "comment",
      targetVideoId: "vid_atomic_1",
      message: "@bob_v commented: legacy client",
      read: false,
      createdAt: new Date(Date.now() - 200),
    })
  );

  // Older clients creating a comment WITHOUT writing a notification continue to succeed
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const videoRef = bobDb.collection("videos").doc("vid_atomic_1");
      const commentRef = videoRef.collection("comments").doc("cmt_bob_legacy");
      const videoSnap = await tx.get(videoRef);
      const now = new Date(Date.now() - 180);
      tx.set(commentRef, {
        videoId: "vid_atomic_1",
        authorId: BOB_UID,
        authorUsername: "bob_v",
        authorDisplayName: "Bob",
        text: "Legacy client comment still works",
        createdAt: now,
      });
      tx.update(videoRef, {
        commentsCount: videoSnap.data().commentsCount + 1,
        lastCommentId: "cmt_bob_legacy",
        updatedAt: now,
      });
    })
  );

  // Notification mark-as-read with targetCommentId present continues to succeed for Alice
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("notifications").doc("notif_cmt_1").update({
      read: true,
    })
  );

  // 4. Atomic FOLLOW transaction (5 writes: following, followers, bob public, alice public, notification) SUCCEEDS
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const followingRef = bobDb.collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID);
      const followerRef = bobDb.collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID);
      const bobRef = bobDb.collection("users_public").doc(BOB_UID);
      const aliceRef = bobDb.collection("users_public").doc(ALICE_UID);
      const notifRef = bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("notif_follow_1");
      const bobSnap = await tx.get(bobRef);
      const aliceSnap = await tx.get(aliceRef);
      const now = new Date(Date.now() - 150);
      tx.set(followingRef, {
        followerId: BOB_UID,
        targetUserId: ALICE_UID,
        targetUsername: "alice_v",
        createdAt: now,
      });
      tx.set(followerRef, {
        followerId: BOB_UID,
        targetUserId: ALICE_UID,
        followerUsername: "bob_v",
        createdAt: now,
      });
      tx.update(bobRef, { followingCount: bobSnap.data().followingCount + 1, updatedAt: now });
      tx.update(aliceRef, { followersCount: aliceSnap.data().followersCount + 1, updatedAt: now });
      tx.set(notifRef, {
        recipientId: ALICE_UID,
        actorId: BOB_UID,
        actorUsername: "bob_v",
        type: "follow",
        message: "@bob_v started following you",
        read: false,
        createdAt: now,
      });
    })
  );

  // 5. FCM tokens (/users/{uid}/fcm_tokens/{installationId}) are strictly owner-only
  const tokenCreatedAt = new Date(Date.now() - 5000);
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("fcm_tokens").doc("inst_pixel_1").set({
      token: "fcm_token_sample_abcdefghijklmnopqrstuvwxyz_123456",
      installationId: "inst_pixel_1",
      platform: "android",
      appVersion: "1.0.10",
      createdAt: tokenCreatedAt,
      updatedAt: tokenCreatedAt,
    })
  );
  // Owner can refresh token while preserving createdAt
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("fcm_tokens").doc("inst_pixel_1").update({
      token: "fcm_token_refreshed_abcdefghijklmnopqrstuvwxyz_7890",
      appVersion: "1.0.10",
      updatedAt: new Date(Date.now() - 100),
    })
  );
  // Bob cannot read, write, or delete Alice's FCM tokens
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("fcm_tokens").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("fcm_tokens").doc("inst_bob").set({
      token: "fcm_token_forged_abcdefghijklmnopqrstuvwxyz_123456",
      installationId: "inst_bob",
      platform: "android",
      appVersion: "1.0.10",
      createdAt: tokenCreatedAt,
      updatedAt: tokenCreatedAt,
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("fcm_tokens").doc("inst_pixel_1").delete());
  // Alice can delete her own token on sign-out
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("fcm_tokens").doc("inst_pixel_1").delete());

  // 6. Notification preferences (/users/{uid}/preferences/notifications) are strictly owner-only
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("notifications").set({
      pushEnabled: true,
      likesEnabled: true,
      commentsEnabled: false,
      followsEnabled: true,
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("preferences").doc("notifications").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("preferences").doc("notifications").set({
      pushEnabled: false,
      likesEnabled: false,
      commentsEnabled: false,
      followsEnabled: false,
      updatedAt: new Date(Date.now() - 50),
    })
  );
  // Disallowed preference doc ID fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("other_doc").set({
      pushEnabled: true,
      likesEnabled: true,
      commentsEnabled: true,
      followsEnabled: true,
      updatedAt: new Date(Date.now() - 50),
    })
  );

  // Expanded preferences allow valid values while rejecting securityAlertsEnabled: false
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("notifications").set({
      pushEnabled: true,
      likesEnabled: true,
      commentsEnabled: true,
      repliesEnabled: true,
      followsEnabled: true,
      mentionsEnabled: false,
      announcementsEnabled: false,
      securityAlertsEnabled: true,
      updatedAt: new Date(Date.now() - 25),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("notifications").set({
      pushEnabled: true,
      likesEnabled: true,
      commentsEnabled: true,
      repliesEnabled: true,
      followsEnabled: true,
      mentionsEnabled: true,
      announcementsEnabled: true,
      securityAlertsEnabled: false,
      updatedAt: new Date(Date.now() - 10),
    })
  );
});

test("Settings & Privacy rules: 3-tier visibility, blocking & edge cleanup, privateAccount, DOB/phone, device sessions, reply/mention notifications, and video delete cleanup", async () => {
  const CARA_UID = "cara_uid_789";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 15000);
    for (const [uid, uname, name] of [
      [ALICE_UID, "alice_v", "Alice"],
      [BOB_UID, "bob_v", "Bob"],
      [CARA_UID, "cara_k", "Cara"],
    ]) {
      await ctx.firestore().collection("users").doc(uid).set({
        userId: uid,
        email: `${uname}@vynoza.app`,
        accountTier: "standard",
        createdAt: now,
        updatedAt: now,
      });
      await ctx.firestore().collection("users_public").doc(uid).set({
        userId: uid,
        username: uname,
        displayName: name,
        bio: "",
        discoverable: true,
        privateAccount: false,
        followersCount: uid === ALICE_UID ? 1 : 0,
        followingCount: uid === BOB_UID ? 1 : 0,
        videosCount: uid === ALICE_UID ? 2 : 0,
        createdAt: now,
        updatedAt: now,
      });
    }
    // Bob follows Alice
    await ctx.firestore().collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID).set({
      followerId: BOB_UID,
      targetUserId: ALICE_UID,
      targetUsername: "alice_v",
      createdAt: now,
    });
    await ctx.firestore().collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID).set({
      followerId: BOB_UID,
      targetUserId: ALICE_UID,
      followerUsername: "bob_v",
      createdAt: now,
    });
    // Alice has 1 followers-only video and 1 public video with comments/likes
    await ctx.firestore().collection("videos").doc("vid_followers_only").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Followers exclusive",
      visibility: "followers",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_alice_delete").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "To be deleted",
      visibility: "public",
      status: "ready",
      likesCount: 1,
      commentsCount: 1,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_alice_delete").collection("likes").doc(BOB_UID).set({
      videoId: "vid_alice_delete",
      userId: BOB_UID,
      createdAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_alice_delete").collection("comments").doc("cmt_b1").set({
      videoId: "vid_alice_delete",
      authorId: BOB_UID,
      authorUsername: "bob_v",
      authorDisplayName: "Bob",
      text: "Great clip",
      createdAt: now,
    });
    // Seed a Worker-created device session for Alice
    await ctx.firestore().collection("users").doc(ALICE_UID).collection("sessions").doc("inst_pixel_9").set({
      installationId: "inst_pixel_9",
      deviceName: "Google Pixel 9",
      platform: "android",
      appVersion: "1.0.10",
      approximateLocation: "Lagos, NG",
      revoked: false,
      createdAt: now,
      lastActiveAt: now,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const caraDb = testEnv.authenticatedContext(CARA_UID).firestore();

  // 1. Private PII validation: valid DOB + E.164 phone succeed; invalid formats fail
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      dateOfBirth: "1998-05-14",
      phoneNumber: "+14155552671",
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      dateOfBirth: "05/14/1998",
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // 2. Followers-only video is readable by follower Bob, DENIED to non-follower Cara
  await assertSucceeds(bobDb.collection("videos").doc("vid_followers_only").get());
  await assertSucceeds(
    bobDb
      .collection("videos")
      .where("authorId", "==", ALICE_UID)
      .where("visibility", "==", "followers")
      .get()
  );
  await assertFails(caraDb.collection("videos").doc("vid_followers_only").get());

  // 3. Reply comment on followers-only video succeeds with reply notif, while mentioning non-follower Cara FAILS
  await assertFails(
    bobDb.runTransaction(async (tx) => {
      const videoRef = bobDb.collection("videos").doc("vid_followers_only");
      const commentRef = videoRef.collection("comments").doc("cmt_reply_nonfollower");
      const mentionNotifRef = bobDb.collection("users").doc(CARA_UID).collection("notifications").doc("mention_cmt_reply_nonfollower");
      const videoSnap = await tx.get(videoRef);
      const now = new Date(Date.now() - 95);
      tx.set(commentRef, {
        videoId: "vid_followers_only",
        authorId: BOB_UID,
        authorUsername: "bob_v",
        authorDisplayName: "Bob",
        parentCommentId: "cmt_root",
        replyToUserId: ALICE_UID,
        replyToUsername: "alice_v",
        mentionedUserIds: [CARA_UID],
        text: "Thanks @cara_k!",
        createdAt: now,
      });
      tx.update(videoRef, {
        commentsCount: videoSnap.data().commentsCount + 1,
        lastCommentId: "cmt_reply_nonfollower",
        updatedAt: now,
      });
      tx.set(mentionNotifRef, {
        recipientId: CARA_UID,
        actorId: BOB_UID,
        actorUsername: "bob_v",
        type: "mention",
        targetVideoId: "vid_followers_only",
        targetCommentId: "cmt_reply_nonfollower",
        message: "@bob_v mentioned you in a comment",
        read: false,
        createdAt: now,
      });
    })
  );

  // Reply comment + canonical reply notification on followers-only video SUCCEEDS when replyToUserId (Alice) can view video
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const videoRef = bobDb.collection("videos").doc("vid_followers_only");
      const commentRef = videoRef.collection("comments").doc("cmt_reply_1");
      const replyNotifRef = bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("notif_reply_1");
      const videoSnap = await tx.get(videoRef);
      const now = new Date(Date.now() - 90);
      tx.set(commentRef, {
        videoId: "vid_followers_only",
        authorId: BOB_UID,
        authorUsername: "bob_v",
        authorDisplayName: "Bob",
        parentCommentId: "cmt_root",
        replyToUserId: ALICE_UID,
        replyToUsername: "alice_v",
        text: "Thanks @alice_v!",
        createdAt: now,
      });
      tx.update(videoRef, {
        commentsCount: videoSnap.data().commentsCount + 1,
        lastCommentId: "cmt_reply_1",
        updatedAt: now,
      });
      tx.set(replyNotifRef, {
        recipientId: ALICE_UID,
        actorId: BOB_UID,
        actorUsername: "bob_v",
        type: "reply",
        targetVideoId: "vid_followers_only",
        targetCommentId: "cmt_reply_1",
        message: "@bob_v replied to your comment",
        read: false,
        createdAt: now,
      });
    })
  );

  // Clients CANNOT forge security_alert or announcement notifications
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("notifications").doc("forged_sec").set({
      recipientId: ALICE_UID,
      actorId: BOB_UID,
      actorUsername: "bob_v",
      type: "security_alert",
      message: "Fake alert",
      read: false,
      createdAt: new Date(Date.now() - 50),
    })
  );

  // 4. Device sessions: Alice can read & revoke her session, cannot inject raw IP, cannot delete or un-revoke; Bob cannot read/touch
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("sessions").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("sessions").get());
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("sessions").doc("inst_client_ip").set({
      installationId: "inst_client_ip",
      deviceName: "Spoof",
      platform: "android",
      appVersion: "1.0.10",
      ipAddress: "1.2.3.4",
      revoked: false,
      createdAt: new Date(Date.now() - 50),
      lastActiveAt: new Date(Date.now() - 50),
    })
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("sessions").doc("inst_pixel_9").update({
      revoked: true,
      lastActiveAt: new Date(Date.now() - 40),
    })
  );
  // Owner CANNOT un-revoke a revoked session or delete it from Firestore
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("sessions").doc("inst_pixel_9").update({
      revoked: false,
      lastActiveAt: new Date(Date.now() - 35),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("sessions").doc("inst_pixel_9").delete()
  );

  // 5. Alice deletes her own video atomically with child comment & like + videosCount - 1; Bob cannot
  await assertFails(bobDb.collection("videos").doc("vid_alice_delete").delete());
  await assertSucceeds(
    aliceDb.runTransaction(async (tx) => {
      const videoRef = aliceDb.collection("videos").doc("vid_alice_delete");
      const aliceRef = aliceDb.collection("users_public").doc(ALICE_UID);
      const aliceSnap = await tx.get(aliceRef);
      tx.delete(videoRef.collection("likes").doc(BOB_UID));
      tx.delete(videoRef.collection("comments").doc("cmt_b1"));
      tx.delete(videoRef);
      tx.update(aliceRef, {
        videosCount: aliceSnap.data().videosCount - 1,
        updatedAt: new Date(Date.now() - 30),
      });
    })
  );

  // 6. Blocking clears Bob -> Alice follower edge atomically and blocks Bob from reading/liking/following Alice
  await assertSucceeds(
    aliceDb.runTransaction(async (tx) => {
      const blockRef = aliceDb.collection("users").doc(ALICE_UID).collection("blocked").doc(BOB_UID);
      const aliceFollowerRef = aliceDb.collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID);
      const bobFollowingRef = aliceDb.collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID);
      const aliceRef = aliceDb.collection("users_public").doc(ALICE_UID);
      const bobRef = aliceDb.collection("users_public").doc(BOB_UID);
      const aliceSnap = await tx.get(aliceRef);
      const bobSnap = await tx.get(bobRef);
      const now = new Date(Date.now() - 20);
      tx.set(blockRef, {
        blockedUserId: BOB_UID,
        blockedUsername: "bob_v",
        blockedDisplayName: "Bob",
        createdAt: now,
      });
      tx.delete(aliceFollowerRef);
      tx.delete(bobFollowingRef);
      tx.update(aliceRef, { followersCount: aliceSnap.data().followersCount - 1, updatedAt: now });
      tx.update(bobRef, { followingCount: bobSnap.data().followingCount - 1, updatedAt: now });
    })
  );

  await assertFails(bobDb.collection("users_public").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("videos").doc("vid_followers_only").get());

  // Private account toggles cleanly for owner
  await assertSucceeds(
    aliceDb.collection("users_public").doc(ALICE_UID).update({
      privateAccount: true,
      updatedAt: new Date(Date.now() - 10),
    })
  );
  await assertFails(caraDb.collection("users").doc(ALICE_UID).collection("followers").get());

  // Unblock succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("blocked").doc(BOB_UID).delete()
  );

  // 7. Mutual follow block cleanup: Alice and Cara follow each other, then Alice blocks Cara
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 5000);
    await ctx.firestore().collection("users_public").doc(ALICE_UID).update({
      followersCount: 1,
      followingCount: 1,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(CARA_UID).update({
      followersCount: 1,
      followingCount: 1,
      updatedAt: now,
    });
    await ctx.firestore().collection("users").doc(ALICE_UID).collection("following").doc(CARA_UID).set({
      followerId: ALICE_UID,
      targetUserId: CARA_UID,
      targetUsername: "cara_k",
      createdAt: now,
    });
    await ctx.firestore().collection("users").doc(CARA_UID).collection("followers").doc(ALICE_UID).set({
      followerId: ALICE_UID,
      targetUserId: CARA_UID,
      followerUsername: "alice_v",
      createdAt: now,
    });
    await ctx.firestore().collection("users").doc(CARA_UID).collection("following").doc(ALICE_UID).set({
      followerId: CARA_UID,
      targetUserId: ALICE_UID,
      targetUsername: "alice_v",
      createdAt: now,
    });
    await ctx.firestore().collection("users").doc(ALICE_UID).collection("followers").doc(CARA_UID).set({
      followerId: CARA_UID,
      targetUserId: ALICE_UID,
      followerUsername: "cara_k",
      createdAt: now,
    });
  });

  await assertSucceeds(
    aliceDb.runTransaction(async (tx) => {
      const blockRef = aliceDb.collection("users").doc(ALICE_UID).collection("blocked").doc(CARA_UID);
      const aliceRef = aliceDb.collection("users_public").doc(ALICE_UID);
      const caraRef = aliceDb.collection("users_public").doc(CARA_UID);
      const aliceSnap = await tx.get(aliceRef);
      const caraSnap = await tx.get(caraRef);
      const now = new Date(Date.now() - 5);
      tx.set(blockRef, {
        blockedUserId: CARA_UID,
        blockedUsername: "cara_k",
        blockedDisplayName: "Cara",
        createdAt: now,
      });
      tx.delete(aliceDb.collection("users").doc(ALICE_UID).collection("following").doc(CARA_UID));
      tx.delete(aliceDb.collection("users").doc(CARA_UID).collection("followers").doc(ALICE_UID));
      tx.delete(aliceDb.collection("users").doc(CARA_UID).collection("following").doc(ALICE_UID));
      tx.delete(aliceDb.collection("users").doc(ALICE_UID).collection("followers").doc(CARA_UID));
      tx.update(aliceRef, {
        followersCount: aliceSnap.data().followersCount - 1,
        followingCount: aliceSnap.data().followingCount - 1,
        updatedAt: now,
      });
      tx.update(caraRef, {
        followersCount: caraSnap.data().followersCount - 1,
        followingCount: caraSnap.data().followingCount - 1,
        updatedAt: now,
      });
    })
  );
});

test("P0 Security Remediation: mention forgery prevention, dot-escaped usernames, privateAccount & blocking isolation", async () => {
  const CARA_UID = "cara_uid_p0";
  const DAVE_UID = "dave_uid_p0";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 20000);
    for (const [uid, uname, name, isPriv] of [
      [ALICE_UID, "alice.v", "Alice", true],
      [BOB_UID, "bob_v", "Bob", false],
      [CARA_UID, "cara_k", "Cara", false],
      [DAVE_UID, "dave_m", "Dave", false],
    ]) {
      await ctx.firestore().collection("users").doc(uid).set({
        userId: uid,
        email: `${uid}@vynoza.app`,
        accountTier: "standard",
        createdAt: now,
        updatedAt: now,
      });
      await ctx.firestore().collection("users_public").doc(uid).set({
        userId: uid,
        username: uname,
        displayName: name,
        bio: "",
        discoverable: true,
        privateAccount: isPriv,
        followersCount: uid === ALICE_UID ? 1 : 0,
        followingCount: uid === BOB_UID ? 1 : 0,
        videosCount: 1,
        createdAt: now,
        updatedAt: now,
      });
    }
    // Bob follows private Alice; Cara does NOT follow Alice
    await ctx.firestore().collection("users").doc(BOB_UID).collection("following").doc(ALICE_UID).set({
      followerId: BOB_UID,
      targetUserId: ALICE_UID,
      targetUsername: "alice.v",
      createdAt: now,
    });
    await ctx.firestore().collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID).set({
      followerId: BOB_UID,
      targetUserId: ALICE_UID,
      followerUsername: "bob_v",
      createdAt: now,
    });
    // Alice has a "public" visibility post (must still be hidden from non-follower Cara due to privateAccount: true)
    // and a "private" (Only me) post (hidden even from follower Bob!)
    await ctx.firestore().collection("videos").doc("vid_alice_privacct").set({
      authorId: ALICE_UID,
      authorUsername: "alice.v",
      caption: "Public-tagged on private account",
      visibility: "public",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_alice_onlyme").set({
      authorId: ALICE_UID,
      authorUsername: "alice.v",
      caption: "Only me draft",
      visibility: "private",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_cara_public").set({
      authorId: CARA_UID,
      authorUsername: "cara_k",
      caption: "Cara open post",
      visibility: "public",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    // Alice blocks Dave
    await ctx.firestore().collection("users").doc(ALICE_UID).collection("blocked").doc(DAVE_UID).set({
      blockedUserId: DAVE_UID,
      blockedUsername: "dave_m",
      blockedDisplayName: "Dave",
      createdAt: now,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const caraDb = testEnv.authenticatedContext(CARA_UID).firestore();
  const daveDb = testEnv.authenticatedContext(DAVE_UID).firestore();

  // FIX 3: Private account backend enforcement
  // Owner & Follower (Bob) can read Alice's public-visibility post & list Alice's public posts & followers
  await assertSucceeds(aliceDb.collection("videos").doc("vid_alice_privacct").get());
  await assertSucceeds(bobDb.collection("videos").doc("vid_alice_privacct").get());
  await assertSucceeds(bobDb.collection("videos").where("authorId", "==", ALICE_UID).where("visibility", "==", "public").get());
  await assertSucceeds(bobDb.collection("users").doc(ALICE_UID).collection("followers").get());

  // Non-follower Cara CANNOT read/list Alice's video (even visibility: "public") or followers
  await assertFails(caraDb.collection("videos").doc("vid_alice_privacct").get());
  await assertFails(caraDb.collection("videos").where("authorId", "==", ALICE_UID).get());
  await assertFails(caraDb.collection("users").doc(ALICE_UID).collection("followers").get());
  await assertFails(caraDb.collection("users").doc(ALICE_UID).collection("followers").doc(BOB_UID).get());

  // Non-follower Cara CANNOT like, comment, or bookmark Alice's private-account post
  await assertFails(
    caraDb.runTransaction(async (tx) => {
      const videoRef = caraDb.collection("videos").doc("vid_alice_privacct");
      const snap = await tx.get(videoRef);
      const now = new Date(Date.now() - 100);
      tx.set(videoRef.collection("likes").doc(CARA_UID), { videoId: "vid_alice_privacct", userId: CARA_UID, createdAt: now });
      tx.set(caraDb.collection("users").doc(CARA_UID).collection("liked_videos").doc("vid_alice_privacct"), { videoId: "vid_alice_privacct", userId: CARA_UID, createdAt: now });
      tx.update(videoRef, { likesCount: snap.data().likesCount + 1, updatedAt: now });
    })
  );
  await assertFails(
    caraDb.collection("users").doc(CARA_UID).collection("saved_videos").doc("vid_alice_privacct").set({
      videoId: "vid_alice_privacct",
      userId: CARA_UID,
      createdAt: new Date(Date.now() - 100),
    })
  );

  // Follower Bob CANNOT view/like/save Alice's "private" (Only me) video, whereas Alice can
  await assertSucceeds(aliceDb.collection("videos").doc("vid_alice_onlyme").get());
  await assertFails(bobDb.collection("videos").doc("vid_alice_onlyme").get());
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("saved_videos").doc("vid_alice_onlyme").set({
      videoId: "vid_alice_onlyme",
      userId: BOB_UID,
      createdAt: new Date(Date.now() - 100),
    })
  );

  // Blocked Dave CANNOT read Alice's profile, videos, followers (even own doc), or query videos
  await assertFails(daveDb.collection("users_public").doc(ALICE_UID).get());
  await assertFails(daveDb.collection("videos").doc("vid_alice_privacct").get());
  await assertFails(daveDb.collection("users").doc(ALICE_UID).collection("followers").doc(DAVE_UID).get());

  // FIX 1: Mention notification forgery & verification
  // 1a. Legitimate mention of "@alice.v" (dot in username!) and "@bob_v" on Cara's public video SUCCEEDS with 2 mentions in 1 tx
  await assertSucceeds(
    caraDb.runTransaction(async (tx) => {
      const videoRef = caraDb.collection("videos").doc("vid_cara_public");
      const commentRef = videoRef.collection("comments").doc("cmt_mention_ok");
      const snap = await tx.get(videoRef);
      const now = new Date(Date.now() - 90);
      tx.set(commentRef, {
        videoId: "vid_cara_public",
        authorId: CARA_UID,
        authorUsername: "cara_k",
        authorDisplayName: "Cara",
        mentionedUserIds: [ALICE_UID, BOB_UID],
        text: "Shoutout\n@ALICE.V and @bob_v!",
        createdAt: now,
      });
      tx.update(videoRef, {
        commentsCount: snap.data().commentsCount + 1,
        lastCommentId: "cmt_mention_ok",
        updatedAt: now,
      });
      tx.set(caraDb.collection("users").doc(ALICE_UID).collection("notifications").doc("mention_cmt_mention_ok"), {
        recipientId: ALICE_UID,
        actorId: CARA_UID,
        actorUsername: "cara_k",
        type: "mention",
        targetVideoId: "vid_cara_public",
        targetCommentId: "cmt_mention_ok",
        message: "@cara_k mentioned you in a comment",
        read: false,
        createdAt: now,
      });
      tx.set(caraDb.collection("users").doc(BOB_UID).collection("notifications").doc("mention_cmt_mention_ok"), {
        recipientId: BOB_UID,
        actorId: CARA_UID,
        actorUsername: "cara_k",
        type: "mention",
        targetVideoId: "vid_cara_public",
        targetCommentId: "cmt_mention_ok",
        message: "@cara_k mentioned you in a comment",
        read: false,
        createdAt: now,
      });
    })
  );

  // 1b. Dot-escaping check: "@aliceXv" MUST NOT satisfy mention regex for "alice.v"
  await assertFails(
    caraDb.runTransaction(async (tx) => {
      const videoRef = caraDb.collection("videos").doc("vid_cara_public");
      const commentRef = videoRef.collection("comments").doc("cmt_dot_spoof");
      const snap = await tx.get(videoRef);
      const now = new Date(Date.now() - 80);
      tx.set(commentRef, {
        videoId: "vid_cara_public",
        authorId: CARA_UID,
        authorUsername: "cara_k",
        authorDisplayName: "Cara",
        mentionedUserIds: [ALICE_UID],
        text: "Testing @aliceXv regex dot",
        createdAt: now,
      });
      tx.update(videoRef, { commentsCount: snap.data().commentsCount + 1, lastCommentId: "cmt_dot_spoof", updatedAt: now });
      tx.set(caraDb.collection("users").doc(ALICE_UID).collection("notifications").doc("mention_cmt_dot_spoof"), {
        recipientId: ALICE_UID,
        actorId: CARA_UID,
        actorUsername: "cara_k",
        type: "mention",
        targetVideoId: "vid_cara_public",
        targetCommentId: "cmt_dot_spoof",
        message: "@cara_k mentioned you in a comment",
        read: false,
        createdAt: now,
      });
    })
  );

  // 1c. Forging mention without @username in text OR without recipient in mentionedUserIds FAILS
  await assertFails(
    caraDb.runTransaction(async (tx) => {
      const videoRef = caraDb.collection("videos").doc("vid_cara_public");
      const commentRef = videoRef.collection("comments").doc("cmt_no_text_mention");
      const snap = await tx.get(videoRef);
      const now = new Date(Date.now() - 70);
      tx.set(commentRef, {
        videoId: "vid_cara_public",
        authorId: CARA_UID,
        authorUsername: "cara_k",
        authorDisplayName: "Cara",
        mentionedUserIds: [BOB_UID],
        text: "No actual mention here",
        createdAt: now,
      });
      tx.update(videoRef, { commentsCount: snap.data().commentsCount + 1, lastCommentId: "cmt_no_text_mention", updatedAt: now });
      tx.set(caraDb.collection("users").doc(BOB_UID).collection("notifications").doc("mention_cmt_no_text_mention"), {
        recipientId: BOB_UID,
        actorId: CARA_UID,
        actorUsername: "cara_k",
        type: "mention",
        targetVideoId: "vid_cara_public",
        targetCommentId: "cmt_no_text_mention",
        message: "@cara_k mentioned you in a comment",
        read: false,
        createdAt: now,
      });
    })
  );

  // 1d. Replaying a second mention notification after comment already exists (wrong doc ID or replay) FAILS
  await assertFails(
    caraDb.collection("users").doc(ALICE_UID).collection("notifications").doc("mention_cmt_mention_ok_2").set({
      recipientId: ALICE_UID,
      actorId: CARA_UID,
      actorUsername: "cara_k",
      type: "mention",
      targetVideoId: "vid_cara_public",
      targetCommentId: "cmt_mention_ok",
      message: "@cara_k mentioned you in a comment",
      read: false,
      createdAt: new Date(Date.now() - 60),
    })
  );
  await assertFails(
    caraDb.collection("users").doc(DAVE_UID).collection("notifications").doc("mention_cmt_mention_ok").set({
      recipientId: DAVE_UID,
      actorId: CARA_UID,
      actorUsername: "cara_k",
      type: "mention",
      targetVideoId: "vid_cara_public",
      targetCommentId: "cmt_mention_ok",
      message: "@cara_k mentioned you in a comment",
      read: false,
      createdAt: new Date(Date.now() - 60),
    })
  );
});

test("Authenticated Cloudinary media rules forbid storing playbackUrl when deliveryType is authenticated", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    await ctx.firestore().collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "",
      discoverable: true,
      privateAccount: false,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 1000);

  // Reject storing a public playbackUrl on an authenticated video
  await assertFails(
    aliceDb.collection("videos").doc("vid_auth_bad").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Protected clip",
      visibility: "followers",
      status: "ready",
      deliveryType: "authenticated",
      storagePath: "vynoza/videos/auth_1",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/auth_1.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Allow authenticated video metadata without playbackUrl
  await assertSucceeds(
    aliceDb.collection("videos").doc("vid_auth_ok").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Protected clip",
      visibility: "followers",
      status: "ready",
      deliveryType: "authenticated",
      storagePath: "vynoza/videos/auth_1",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Multi-mention 3-user comment transaction stays under 1000-expression limit and missing users_public author does not throw Null value error", async () => {
  const CARA_UID = "user_cara_reg";
  const DAVE_UID = "user_dave_reg";
  const FRANK_UID = "user_frank_reg";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const now = new Date(Date.now() - 10000);
    await ctx.firestore().collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice.v",
      displayName: "Alice",
      bio: "",
      discoverable: true,
      privateAccount: false,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(BOB_UID).set({
      userId: BOB_UID,
      username: "bob_v",
      displayName: "Bob",
      bio: "",
      discoverable: true,
      privateAccount: false,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(CARA_UID).set({
      userId: CARA_UID,
      username: "cara_k",
      displayName: "Cara",
      bio: "",
      discoverable: true,
      privateAccount: false,
      followersCount: 0,
      followingCount: 0,
      videosCount: 1,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(DAVE_UID).set({
      userId: DAVE_UID,
      username: "dave_m",
      displayName: "Dave",
      bio: "",
      discoverable: true,
      privateAccount: false,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users_public").doc(FRANK_UID).set({
      userId: FRANK_UID,
      username: "frank_v",
      displayName: "Frank",
      bio: "",
      discoverable: true,
      privateAccount: false,
      followersCount: 0,
      followingCount: 0,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("videos").doc("vid_cara_3m").set({
      authorId: CARA_UID,
      authorUsername: "cara_k",
      caption: "Public clip for 3 mentions",
      visibility: "public",
      status: "ready",
      storagePath: "vynoza/videos/cara_3m",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/cara3m.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    // Legacy/deleted author missing users_public doc
    await ctx.firestore().collection("videos").doc("vid_orphan_pub").set({
      authorId: "orphan_author",
      authorUsername: "orphan_u",
      caption: "Legacy public video",
      visibility: "public",
      status: "ready",
      storagePath: "vynoza/videos/orphan_pub",
      playbackUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/orphan.mp4",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("users").doc("orphan_author").collection("followers").doc(ALICE_UID).set({
      followerId: ALICE_UID,
      targetUserId: "orphan_author",
      followerUsername: "alice.v",
      createdAt: now,
    });
  });

  const caraDb = testEnv.authenticatedContext(CARA_UID).firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Maximum 3 mentions in a single comment transaction must succeed cleanly (< 1000 expressions)
  await assertSucceeds(
    caraDb.runTransaction(async (tx) => {
      const videoRef = caraDb.collection("videos").doc("vid_cara_3m");
      const commentRef = videoRef.collection("comments").doc("cmt_three_ok");
      const snap = await tx.get(videoRef);
      const now = new Date(Date.now() - 50);
      tx.set(commentRef, {
        videoId: "vid_cara_3m",
        authorId: CARA_UID,
        authorUsername: "cara_k",
        authorDisplayName: "Cara",
        mentionedUserIds: [ALICE_UID, BOB_UID, FRANK_UID],
        text: "Shoutout @alice.v, @bob_v, and @frank_v!",
        createdAt: now,
      });
      tx.update(videoRef, {
        commentsCount: snap.data().commentsCount + 1,
        lastCommentId: "cmt_three_ok",
        updatedAt: now,
      });
      for (const uid of [ALICE_UID, BOB_UID, FRANK_UID]) {
        tx.set(caraDb.collection("users").doc(uid).collection("notifications").doc("mention_cmt_three_ok"), {
          recipientId: uid,
          actorId: CARA_UID,
          actorUsername: "cara_k",
          type: "mention",
          targetVideoId: "vid_cara_3m",
          targetCommentId: "cmt_three_ok",
          message: "@cara_k mentioned you in a comment",
          read: false,
          createdAt: now,
        });
      }
    })
  );

  // Spoofing one unmentioned target inside a 3-mention comment still fails
  await assertFails(
    caraDb.runTransaction(async (tx) => {
      const videoRef = caraDb.collection("videos").doc("vid_cara_3m");
      const commentRef = videoRef.collection("comments").doc("cmt_three_spoof");
      const snap = await tx.get(videoRef);
      const now = new Date(Date.now() - 40);
      tx.set(commentRef, {
        videoId: "vid_cara_3m",
        authorId: CARA_UID,
        authorUsername: "cara_k",
        authorDisplayName: "Cara",
        mentionedUserIds: [ALICE_UID, BOB_UID, DAVE_UID],
        text: "Only @alice.v and @bob_v mentioned here",
        createdAt: now,
      });
      tx.update(videoRef, {
        commentsCount: snap.data().commentsCount + 1,
        lastCommentId: "cmt_three_spoof",
        updatedAt: now,
      });
    })
  );

  // Missing users_public/{authorId} on public video query / followers read does NOT fail rules evaluation
  await assertSucceeds(bobDb.collection("videos").where("authorId", "==", "orphan_author").where("visibility", "==", "public").get());
  await assertSucceeds(aliceDb.collection("users").doc("orphan_author").collection("followers").get());
});

test("VYNOZA Music Library (/music_tracks & /library_admins): public published reads, draft privacy, and owner-only writes", async () => {
  const OWNER_UID = "owner_library_uid";
  const CLAIM_OWNER_UID = "owner_claim_uid";
  const now = new Date(Date.now() - 2000);
  const validHash = "b".repeat(64);
  const validUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_pub_1.mp3";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("library_admins").doc(OWNER_UID).set({
      enabled: true,
      createdAt: now,
    });
    await ctx.firestore().collection("music_tracks").doc("vyz_pub_1").set({
      trackId: "vyz_pub_1",
      title: "Public Anthem",
      artistName: "VYNOZA Sound",
      genre: "Electronic",
      mood: "Energetic",
      durationSeconds: 120,
      fileSizeBytes: 3_000_000,
      mimeType: "audio/mpeg",
      sha256: validHash,
      streamUrl: validUrl,
      cloudinaryPublicId: "vynoza/music/vyz_pub_1",
      published: true,
      playCount: 15,
      uploadedByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
    await ctx.firestore().collection("music_tracks").doc("vyz_draft_1").set({
      trackId: "vyz_draft_1",
      title: "Secret Draft",
      artistName: "VYNOZA Sound",
      genre: "Hip-Hop/Rap",
      mood: "Dark",
      durationSeconds: 90,
      fileSizeBytes: 2_500_000,
      mimeType: "audio/mpeg",
      sha256: "c".repeat(64),
      streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_draft_1.mp3",
      cloudinaryPublicId: "vynoza/music/vyz_draft_1",
      published: false,
      playCount: 0,
      uploadedByUid: OWNER_UID,
      createdAt: now,
      updatedAt: now,
    });
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ownerDb = testEnv.authenticatedContext(OWNER_UID).firestore();
  const claimOwnerDb = testEnv.authenticatedContext(CLAIM_OWNER_UID, { vynozaAdmin: true }).firestore();

  // 1. Unauthenticated access denied
  await assertFails(unauthDb.collection("music_tracks").doc("vyz_pub_1").get());
  await assertFails(unauthDb.collection("music_tracks").where("published", "==", true).get());
  await assertFails(unauthDb.collection("library_admins").doc(OWNER_UID).get());

  // 2. Regular signed-in user can read/query published tracks, cannot read drafts, cannot write library_admins or music_tracks
  await assertSucceeds(aliceDb.collection("music_tracks").doc("vyz_pub_1").get());
  await assertSucceeds(aliceDb.collection("music_tracks").where("published", "==", true).get());
  await assertFails(aliceDb.collection("music_tracks").doc("vyz_draft_1").get());
  await assertFails(aliceDb.collection("music_tracks").get());
  await assertFails(aliceDb.collection("library_admins").doc(OWNER_UID).get());
  await assertFails(aliceDb.collection("library_admins").doc(ALICE_UID).set({ enabled: true }));
  await assertFails(
    aliceDb.collection("music_tracks").doc("vyz_pub_1").update({
      title: "Hijacked Title",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(aliceDb.collection("music_tracks").doc("vyz_pub_1").delete());

  // 3. Library owner (via library_admins roster or vynozaAdmin custom claim) can read drafts and create/update/delete valid tracks
  await assertSucceeds(ownerDb.collection("music_tracks").doc("vyz_draft_1").get());
  await assertSucceeds(claimOwnerDb.collection("music_tracks").doc("vyz_draft_1").get());

  const newTrackData = {
    trackId: "vyz_owner_new",
    title: "Owner Groove",
    artistName: "VYNOZA Sound",
    genre: "Pop",
    mood: "Happy",
    durationSeconds: 75,
    fileSizeBytes: 1_500_000,
    mimeType: "audio/mpeg",
    sha256: "d".repeat(64),
    streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_owner_new.mp3",
    cloudinaryPublicId: "vynoza/music/vyz_owner_new",
    published: true,
    playCount: 0,
    uploadedByUid: OWNER_UID,
    createdAt: now,
    updatedAt: now,
  };
  await assertSucceeds(ownerDb.collection("music_tracks").doc("vyz_owner_new").set(newTrackData));

  // Reject non-Cloudinary streamUrl, wrong music path, wrong publicId, and non-audio MIME even from owner
  await assertFails(
    ownerDb.collection("music_tracks").doc("vyz_bad_url").set({
      ...newTrackData,
      trackId: "vyz_bad_url",
      cloudinaryPublicId: "vynoza/music/vyz_bad_url",
      streamUrl: "https://example.com/bad.mp3",
    })
  );
  await assertFails(
    ownerDb.collection("music_tracks").doc("vyz_bad_path").set({
      ...newTrackData,
      trackId: "vyz_bad_path",
      cloudinaryPublicId: "vynoza/music/vyz_bad_path",
      streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/videos/vyz_bad_path.mp4",
    })
  );
  await assertFails(
    ownerDb.collection("music_tracks").doc("vyz_bad_pub").set({
      ...newTrackData,
      trackId: "vyz_bad_pub",
      cloudinaryPublicId: "vynoza/videos/vyz_bad_pub",
      streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_bad_pub.mp3",
    })
  );
  await assertFails(
    ownerDb.collection("music_tracks").doc("vyz_bad_mime").set({
      ...newTrackData,
      trackId: "vyz_bad_mime",
      mimeType: "video/mp4",
      cloudinaryPublicId: "vynoza/music/vyz_bad_mime",
      streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_bad_mime.mp3",
    })
  );

  // Owner can edit metadata while keeping immutable fields intact
  await assertSucceeds(
    ownerDb.collection("music_tracks").doc("vyz_owner_new").update({
      title: "Owner Groove (Remastered)",
      published: false,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Owner cannot tamper with createdAt, sha256, cloudinaryPublicId, or streamUrl on update
  await assertFails(
    ownerDb.collection("music_tracks").doc("vyz_owner_new").update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 400),
    })
  );
  await assertFails(
    ownerDb.collection("music_tracks").doc("vyz_owner_new").update({
      sha256: "e".repeat(64),
      updatedAt: new Date(Date.now() - 400),
    })
  );
  await assertFails(
    ownerDb.collection("music_tracks").doc("vyz_owner_new").update({
      cloudinaryPublicId: "vynoza/music/vyz_hijack",
      updatedAt: new Date(Date.now() - 400),
    })
  );
  await assertFails(
    ownerDb.collection("music_tracks").doc("vyz_owner_new").update({
      streamUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/vyz_hijack.mp3",
      updatedAt: new Date(Date.now() - 400),
    })
  );

  await assertSucceeds(ownerDb.collection("music_tracks").doc("vyz_owner_new").delete());
});

test("v1.0.17 regression: guest and signed-in Profile, Home/Community/Following, Public Profile, and Notifications queries", async () => {
  const CARA_UID = "user_cara_v1017";
  const DAVE_UID = "user_dave_v1017";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const now = new Date(Date.now() - 10000);
    await db.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@vynoza.app",
      accountTier: "standard",
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice_v",
      displayName: "Alice",
      bio: "Public creator",
      discoverable: true,
      privateAccount: false,
      showFollowersList: true,
      showFollowingList: true,
      followersCount: 1,
      followingCount: 0,
      videosCount: 3,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("users_public").doc(CARA_UID).set({
      userId: CARA_UID,
      username: "cara_priv",
      displayName: "Cara Private",
      bio: "",
      discoverable: false,
      privateAccount: true,
      showFollowersList: false,
      showFollowingList: false,
      followersCount: 1,
      followingCount: 0,
      videosCount: 2,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("users").doc(CARA_UID).collection("followers").doc(BOB_UID).set({
      followerId: BOB_UID,
      targetUserId: CARA_UID,
      followerUsername: "bob_v",
      createdAt: now,
    });
    await db.collection("users").doc(BOB_UID).collection("following").doc(CARA_UID).set({
      followerId: BOB_UID,
      targetUserId: CARA_UID,
      targetUsername: "cara_priv",
      createdAt: now,
    });
    await db.collection("users").doc(ALICE_UID).collection("blocked").doc(DAVE_UID).set({
      blockedUserId: DAVE_UID,
      blockedUsername: "dave_blk",
      blockedDisplayName: "Dave",
      createdAt: now,
    });
    await db.collection("videos").doc("v_alice_pub").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Community showcase",
      visibility: "public",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("videos").doc("v_alice_fol").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Followers only",
      visibility: "followers",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("videos").doc("v_alice_priv").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Private draft",
      visibility: "private",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("videos").doc("v_alice_mod").set({
      authorId: ALICE_UID,
      authorUsername: "alice_v",
      caption: "Hidden by moderation",
      visibility: "private",
      moderationHidden: true,
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("videos").doc("v_cara_pub").set({
      authorId: CARA_UID,
      authorUsername: "cara_priv",
      caption: "Cara public clip",
      visibility: "public",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("videos").doc("v_cara_fol").set({
      authorId: CARA_UID,
      authorUsername: "cara_priv",
      caption: "Cara followers clip",
      visibility: "followers",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
  });

  const guestDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const daveDb = testEnv.authenticatedContext(DAVE_UID).firestore();

  // Guest: Discover creators + per-author public videos + public profile succeed
  const guestCreators = await assertSucceeds(
    guestDb
      .collection("users_public")
      .where("discoverable", "==", true)
      .where("privateAccount", "==", false)
      .limit(20)
      .get()
  );
  if (guestCreators.docs.length !== 1 || guestCreators.docs[0].id !== ALICE_UID) {
    throw new Error(`Expected only public creator ${ALICE_UID}, got ${guestCreators.docs.map((d) => d.id)}`);
  }
  await assertSucceeds(guestDb.collection("users_public").doc(ALICE_UID).get());
  const guestAliceVids = await assertSucceeds(
    guestDb
      .collection("videos")
      .where("authorId", "==", ALICE_UID)
      .where("visibility", "==", "public")
      .get()
  );
  if (guestAliceVids.docs.length !== 1 || guestAliceVids.docs[0].id !== "v_alice_pub") {
    throw new Error(`Expected only v_alice_pub for guest, got ${guestAliceVids.docs.map((d) => d.id)}`);
  }

  // Guest privacy denials
  await assertFails(guestDb.collection("users").doc(ALICE_UID).get());
  await assertFails(guestDb.collection("users_public").doc(CARA_UID).get());
  await assertFails(guestDb.collection("videos").where("visibility", "==", "public").get());
  await assertFails(
    guestDb.collection("videos").where("authorId", "==", CARA_UID).where("visibility", "==", "public").get()
  );
  await assertFails(guestDb.collection("videos").doc("v_alice_fol").get());
  await assertFails(guestDb.collection("videos").doc("v_alice_priv").get());
  await assertFails(guestDb.collection("videos").doc("v_alice_mod").get());
  await assertFails(guestDb.collection("users").doc(ALICE_UID).collection("followers").get());

  // Signed-in owner ProfileViewModel + Notifications queries succeed (no Null value error on list)
  await assertSucceeds(aliceDb.collection("users_public").doc(ALICE_UID).get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("followers").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("following").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("blocked").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("liked_videos").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("saved_videos").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("notifications").get());
  const aliceOwnVids = await assertSucceeds(
    aliceDb.collection("videos").where("authorId", "==", ALICE_UID).limit(50).get()
  );
  if (aliceOwnVids.docs.length !== 4) {
    throw new Error(`Expected owner to list all 4 own videos, got ${aliceOwnVids.docs.length}`);
  }

  // Signed-in viewer (Bob): public creator feed + followed private creator feed + followers-only exclusive posts
  const bobAliceVids = await assertSucceeds(
    bobDb
      .collection("videos")
      .where("authorId", "==", ALICE_UID)
      .where("visibility", "==", "public")
      .get()
  );
  if (bobAliceVids.docs.length !== 1 || bobAliceVids.docs[0].id !== "v_alice_pub") {
    throw new Error(`Expected only v_alice_pub for Bob, got ${bobAliceVids.docs.map((d) => d.id)}`);
  }
  const bobCaraVids = await assertSucceeds(
    bobDb
      .collection("videos")
      .where("authorId", "==", CARA_UID)
      .where("visibility", "in", ["public", "followers"])
      .get()
  );
  if (bobCaraVids.docs.length !== 2) {
    throw new Error(`Expected 2 visible videos for follower Bob, got ${bobCaraVids.docs.length}`);
  }
  const bobCaraExclusive = await assertSucceeds(
    bobDb
      .collection("videos")
      .where("authorId", "==", CARA_UID)
      .where("visibility", "==", "followers")
      .get()
  );
  if (bobCaraExclusive.docs.length !== 1 || bobCaraExclusive.docs[0].id !== "v_cara_fol") {
    throw new Error(`Expected only v_cara_fol, got ${bobCaraExclusive.docs.map((d) => d.id)}`);
  }

  // Signed-in privacy denials (unfiltered, moderationHidden, blocked, non-follower private)
  await assertFails(bobDb.collection("videos").where("authorId", "==", ALICE_UID).get());
  await assertFails(bobDb.collection("videos").doc("v_alice_mod").get());
  await assertFails(daveDb.collection("users_public").doc(ALICE_UID).get());
  await assertFails(
    daveDb.collection("videos").where("authorId", "==", ALICE_UID).where("visibility", "==", "public").get()
  );
  await assertFails(
    daveDb.collection("videos").where("authorId", "==", CARA_UID).where("visibility", "==", "public").get()
  );
});

test("Reposts, 24-hour stories, and creator allowVideoDownloads enforce privacy, blocks, and ownership", async () => {
  const ALICE_UID = "alice_v19";
  const BOB_UID = "bob_v19";
  const CARA_UID = "cara_priv19";
  const DAVE_UID = "dave_blk19";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const now = new Date(Date.now() - 2000);
    await db.collection("users_public").doc(ALICE_UID).set({
      userId: ALICE_UID,
      username: "alice19",
      displayName: "Alice 19",
      bio: "",
      discoverable: true,
      privateAccount: false,
      allowVideoDownloads: true,
      followersCount: 0,
      followingCount: 0,
      videosCount: 1,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("users_public").doc(BOB_UID).set({
      userId: BOB_UID,
      username: "bob19",
      displayName: "Bob 19",
      bio: "",
      discoverable: true,
      privateAccount: false,
      allowVideoDownloads: false,
      followersCount: 0,
      followingCount: 1,
      videosCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("users_public").doc(CARA_UID).set({
      userId: CARA_UID,
      username: "cara19",
      displayName: "Cara 19",
      bio: "",
      discoverable: true,
      privateAccount: true,
      allowVideoDownloads: false,
      followersCount: 1,
      followingCount: 0,
      videosCount: 1,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("users").doc(CARA_UID).collection("followers").doc(BOB_UID).set({
      followerId: BOB_UID,
      targetUserId: CARA_UID,
      followerUsername: "bob19",
      createdAt: now,
    });
    await db.collection("users").doc(ALICE_UID).collection("blocked").doc(DAVE_UID).set({
      blockedUserId: DAVE_UID,
      blockedUsername: "dave19",
      blockedDisplayName: "Dave",
      createdAt: now,
    });
    await db.collection("videos").doc("v19_alice_pub").set({
      authorId: ALICE_UID,
      authorUsername: "alice19",
      caption: "Public clip",
      visibility: "public",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("videos").doc("v19_cara_priv").set({
      authorId: CARA_UID,
      authorUsername: "cara19",
      caption: "Cara private clip",
      visibility: "private",
      status: "ready",
      likesCount: 0,
      commentsCount: 0,
      sharesCount: 0,
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("users").doc(ALICE_UID).collection("stories").doc("story_expired").set({
      authorId: ALICE_UID,
      authorUsername: "alice19",
      sourceVideoId: "v19_alice_pub",
      caption: "Expired story",
      visibility: "public",
      moderationHidden: false,
      createdAt: new Date(Date.now() - 100_000_000),
      expiresAt: new Date(Date.now() - 5000),
    });
  });

  const guestDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const daveDb = testEnv.authenticatedContext(DAVE_UID).firestore();

  // Owner updates allowVideoDownloads cleanly; third-party cannot
  await assertSucceeds(aliceDb.collection("users_public").doc(ALICE_UID).update({ allowVideoDownloads: false }));
  await assertFails(bobDb.collection("users_public").doc(ALICE_UID).update({ allowVideoDownloads: true }));

  // Owner reposts visible public video; cannot repost private invisible video or write into another user's reposts
  const repostTs = new Date(Date.now() - 1000);
  await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("reposts").doc("v19_alice_pub").set({
      videoId: "v19_alice_pub",
      userId: BOB_UID,
      authorId: ALICE_UID,
      createdAt: repostTs,
    })
  );
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("reposts").doc("v19_cara_priv").set({
      videoId: "v19_cara_priv",
      userId: BOB_UID,
      authorId: CARA_UID,
      createdAt: repostTs,
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("reposts").doc("v19_alice_pub").set({
      videoId: "v19_alice_pub",
      userId: ALICE_UID,
      authorId: ALICE_UID,
      createdAt: repostTs,
    })
  );
  await assertSucceeds(guestDb.collection("users").doc(BOB_UID).collection("reposts").get());

  // 24-hour story creation, active query, expiry enforcement, and block enforcement
  const storyCreatedAt = new Date(Date.now() - 1000);
  const storyExpiresAt = new Date(Date.now() + 24 * 60 * 60 * 1000);
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("stories").doc("story_active").set({
      authorId: ALICE_UID,
      authorUsername: "alice19",
      sourceVideoId: "v19_alice_pub",
      caption: "Fresh 24h story",
      visibility: "public",
      moderationHidden: false,
      createdAt: storyCreatedAt,
      expiresAt: storyExpiresAt,
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("stories").doc("spoof_story").set({
      authorId: ALICE_UID,
      authorUsername: "alice19",
      sourceVideoId: "v19_alice_pub",
      caption: "Spoof",
      visibility: "public",
      moderationHidden: false,
      createdAt: storyCreatedAt,
      expiresAt: storyExpiresAt,
    })
  );

  // Guest/Bob can read active story with single-field expiresAt > now, cannot read expired story
  await assertSucceeds(bobDb.collection("users").doc(ALICE_UID).collection("stories").doc("story_active").get());
  await assertSucceeds(guestDb.collection("users").doc(ALICE_UID).collection("stories").doc("story_active").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("stories").doc("story_expired").get());
  await assertFails(daveDb.collection("users").doc(ALICE_UID).collection("stories").doc("story_active").get());
});

test("Case-insensitive unique username reservation enforces lowercase atomic keys, unauthenticated availability check, race protection, and rejects uppercase/duplicate reservations", async () => {
  const guestDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date();

  // 1. Unauthenticated guest can check username availability via single get() with lowercase key
  await assertSucceeds(guestDb.collection("usernames").doc("vynoza").get());
  await assertSucceeds(guestDb.collection("usernames").doc("some_available_user").get());

  // 2. Unauthenticated guest CANNOT list or scan /usernames collection
  await assertFails(guestDb.collection("usernames").get());

  // 3. Direct attempt to create uppercase reservation /usernames/VYNOZA fails validation
  const invalidUpperBatch = aliceDb.batch();
  invalidUpperBatch.set(aliceDb.collection("users_public").doc(ALICE_UID), {
    userId: ALICE_UID,
    username: "VYNOZA",
    displayName: "Alice",
    bio: "",
    discoverable: true,
    privateAccount: false,
    showFollowersList: true,
    showFollowingList: true,
    allowVideoDownloads: true,
    followersCount: 0,
    followingCount: 0,
    videosCount: 0,
    createdAt: now,
    updatedAt: now,
  });
  invalidUpperBatch.set(aliceDb.collection("usernames").doc("VYNOZA"), {
    userId: ALICE_UID,
    username: "VYNOZA",
    updatedAt: now,
  });
  await assertFails(invalidUpperBatch.commit());

  // 4. Normalized lowercase reservation /usernames/vynoza created atomically with users_public succeeds
  const aliceBatch = aliceDb.batch();
  aliceBatch.set(aliceDb.collection("users_public").doc(ALICE_UID), {
    userId: ALICE_UID,
    username: "vynoza",
    displayName: "Alice",
    bio: "",
    discoverable: true,
    privateAccount: false,
    showFollowersList: true,
    showFollowingList: true,
    allowVideoDownloads: true,
    followersCount: 0,
    followingCount: 0,
    videosCount: 0,
    createdAt: now,
    updatedAt: now,
  });
  aliceBatch.set(aliceDb.collection("usernames").doc("vynoza"), {
    userId: ALICE_UID,
    username: "vynoza",
    updatedAt: now,
  });
  await assertSucceeds(aliceBatch.commit());

  // 5. Bob attempts to claim the same normalized username /usernames/vynoza (collision) -> fails
  const bobCollisionBatch = bobDb.batch();
  bobCollisionBatch.set(bobDb.collection("users_public").doc(BOB_UID), {
    userId: BOB_UID,
    username: "vynoza",
    displayName: "Bob",
    bio: "",
    discoverable: true,
    privateAccount: false,
    showFollowersList: true,
    showFollowingList: true,
    allowVideoDownloads: true,
    followersCount: 0,
    followingCount: 0,
    videosCount: 0,
    createdAt: now,
    updatedAt: now,
  });
  bobCollisionBatch.set(bobDb.collection("usernames").doc("vynoza"), {
    userId: BOB_UID,
    username: "vynoza",
    updatedAt: now,
  });
  await assertFails(bobCollisionBatch.commit());

  // 6. Bob cannot delete or overwrite Alice's username reservation
  await assertFails(bobDb.collection("usernames").doc("vynoza").delete());

  // 7. Alice changes her username from "vynoza" to "alice_star":
  // Releases old reservation and claims new one in an atomic batch
  const aliceChangeBatch = aliceDb.batch();
  aliceChangeBatch.update(aliceDb.collection("users_public").doc(ALICE_UID), {
    username: "alice_star",
    updatedAt: now,
  });
  aliceChangeBatch.set(aliceDb.collection("usernames").doc("alice_star"), {
    userId: ALICE_UID,
    username: "alice_star",
    updatedAt: now,
  });
  aliceChangeBatch.delete(aliceDb.collection("usernames").doc("vynoza"));
  await assertSucceeds(aliceChangeBatch.commit());

  // 8. Now that "vynoza" is released, Bob can claim it
  const bobClaimBatch = bobDb.batch();
  bobClaimBatch.set(bobDb.collection("users_public").doc(BOB_UID), {
    userId: BOB_UID,
    username: "vynoza",
    displayName: "Bob",
    bio: "",
    discoverable: true,
    privateAccount: false,
    showFollowersList: true,
    showFollowingList: true,
    allowVideoDownloads: true,
    followersCount: 0,
    followingCount: 0,
    videosCount: 0,
    createdAt: now,
    updatedAt: now,
  });
  bobClaimBatch.set(bobDb.collection("usernames").doc("vynoza"), {
    userId: BOB_UID,
    username: "vynoza",
    updatedAt: now,
  });
  await assertSucceeds(bobClaimBatch.commit());
});

test("Reusable Video Templates (/video_templates): published readable publicly, drafts & mutations owner-only, strict validation", async () => {
  const OWNER_UID = "owner_tpl_uid";
  const now = new Date(Date.now() - 1000);
  const baseTemplate = (id, status, previewUrl, uploadedByUid = OWNER_UID) => ({
    templateId: id,
    name: "City Nights",
    description: "Fast urban beat cut",
    category: "trending",
    status,
    featured: true,
    previewVideoUrl: previewUrl,
    previewVideoPublicId: previewUrl ? `vynoza/templates/${id}_preview` : "",
    coverImageUrl: "",
    coverImagePublicId: "",
    durationMs: 8000,
    requiredPhotoCount: 2,
    requiredVideoCount: 1,
    slotsJson: "[]",
    effectPresetId: "none",
    transitionStyle: "cross_fade",
    textPlaceholder: "Your Title",
    musicTrackId: "",
    musicTitle: "",
    musicStreamUrl: "",
    uploadedByUid,
    createdAt: now,
    updatedAt: now,
  });

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("library_admins").doc(OWNER_UID).set({ role: "owner", active: true });
    await ctx
      .firestore()
      .collection("video_templates")
      .doc("tpl_pub_1")
      .set(
        baseTemplate(
          "tpl_pub_1",
          "published",
          "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_pub_1_preview.mp4"
        )
      );
    await ctx
      .firestore()
      .collection("video_templates")
      .doc("tpl_draft_1")
      .set(baseTemplate("tpl_draft_1", "draft", ""));
  });

  const guestDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ownerDb = testEnv.authenticatedContext(OWNER_UID, { vynozaAdmin: true }).firestore();

  // Guest & signed-in non-owner can read published templates, but NOT draft templates
  await assertSucceeds(guestDb.collection("video_templates").doc("tpl_pub_1").get());
  await assertSucceeds(aliceDb.collection("video_templates").doc("tpl_pub_1").get());
  await assertFails(guestDb.collection("video_templates").doc("tpl_draft_1").get());
  await assertFails(aliceDb.collection("video_templates").doc("tpl_draft_1").get());

  // Non-owner cannot list drafts or create/update/delete templates
  const pubQuery = await assertSucceeds(
    guestDb.collection("video_templates").where("status", "==", "published").get()
  );
  if (pubQuery.docs.length !== 1) throw new Error("Expected 1 published template");
  await assertFails(
    aliceDb.collection("video_templates").doc("tpl_evil").set(baseTemplate("tpl_evil", "draft", "", ALICE_UID))
  );
  await assertFails(aliceDb.collection("video_templates").doc("tpl_pub_1").delete());

  // Owner can read drafts, create valid drafts, publish with valid preview URL, and cannot publish without preview URL
  await assertSucceeds(ownerDb.collection("video_templates").doc("tpl_draft_1").get());
  await assertFails(
    ownerDb.collection("video_templates").doc("tpl_bad_pub").set(baseTemplate("tpl_bad_pub", "published", ""))
  );
  await assertSucceeds(
    ownerDb.collection("video_templates").doc("tpl_new_1").set(
      baseTemplate(
        "tpl_new_1",
        "published",
        "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_new_1_preview.mp4"
      )
    )
  );
  await assertSucceeds(ownerDb.collection("video_templates").doc("tpl_new_1").delete());

  // Schema v2 recipeJson & schemaVersion: valid owner write allowed, bad schemaVersion or oversized rejected, non-owner denied
  const v2Template = {
    ...baseTemplate(
      "tpl_v2_1",
      "published",
      "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_v2_1_preview.mp4"
    ),
    schemaVersion: 2,
    recipeJson: JSON.stringify({
      schemaVersion: 2,
      aspectRatio: "9:16",
      fps: 30,
      slots: [
        { id: "s0", index: 0, mediaType: "photo", durationMs: 2500 },
        { id: "s1", index: 1, mediaType: "video", durationMs: 3000 },
      ],
      textOverlays: [],
    }),
  };
  await assertSucceeds(ownerDb.collection("video_templates").doc("tpl_v2_1").set(v2Template));
  await assertSucceeds(guestDb.collection("video_templates").doc("tpl_v2_1").get());
  await assertFails(
    ownerDb.collection("video_templates").doc("tpl_v2_bad").set({
      ...v2Template,
      templateId: "tpl_v2_bad",
      previewVideoUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_v2_bad_preview.mp4",
      previewVideoPublicId: "vynoza/templates/tpl_v2_bad_preview",
      schemaVersion: 99,
    })
  );
  await assertFails(
    ownerDb.collection("video_templates").doc("tpl_v2_huge").set({
      ...v2Template,
      templateId: "tpl_v2_huge",
      previewVideoUrl: "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_v2_huge_preview.mp4",
      previewVideoPublicId: "vynoza/templates/tpl_v2_huge_preview",
      recipeJson: "x".repeat(60001),
    })
  );
  await assertFails(
    aliceDb.collection("video_templates").doc("tpl_v2_alice").set({
      ...v2Template,
      templateId: "tpl_v2_alice",
      uploadedByUid: ALICE_UID,
    })
  );
  await assertSucceeds(ownerDb.collection("video_templates").doc("tpl_v2_1").delete());
});

test("User Interests preferences (/users/{uid}/preferences/interests): owner-only, strict validation, and guest/cross-user denial", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 500);

  // 1. Owner can create and read their own interests preferences
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").set({
      interests: ["Comedy", "Music", "Gaming"],
      onboardingCompleted: true,
      updatedAt: now,
    })
  );
  const snap = await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").get()
  );
  if (snap.data().onboardingCompleted !== true || snap.data().interests.length !== 3) {
    throw new Error("Expected saved interests preferences to round-trip accurately");
  }

  // 2. Owner can update their interests
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").update({
      interests: ["Travel", "Food"],
      onboardingCompleted: true,
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // 3. Cross-user and unauthenticated reads/writes are denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").set({
      interests: ["Sports"],
      onboardingCompleted: true,
      updatedAt: now,
    })
  );
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").set({
      interests: ["Sports"],
      onboardingCompleted: true,
      updatedAt: now,
    })
  );

  // 4. Invalid payloads are rejected: >25 items, extra fields, missing fields, future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").set({
      interests: Array.from({ length: 26 }, (_, i) => `Cat${i}`),
      onboardingCompleted: true,
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").set({
      interests: ["Music"],
      onboardingCompleted: true,
      extraField: "disallowed",
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").set({
      interests: ["Music"],
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").set({
      interests: ["Music"],
      onboardingCompleted: "yes",
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").set({
      interests: ["Music"],
      onboardingCompleted: true,
      updatedAt: new Date(Date.now() + 60_000),
    })
  );

  // 5. Owner can delete their own interests preferences
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("interests").delete()
  );
});

test("Festival & Events Manager (/app_events/{eventId}): admin-only writes, enabled-only public reads, and strict validation", async () => {
  const OWNER_UID = "owner_events_uid";
  const CLAIM_OWNER_UID = "claim_owner_events_uid";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("library_admins").doc(OWNER_UID).set({
      role: "owner",
      active: true,
    });
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ownerDb = testEnv.authenticatedContext(OWNER_UID).firestore();
  const claimOwnerDb = testEnv.authenticatedContext(CLAIM_OWNER_UID, { vynozaAdmin: true }).firestore();

  const now = new Date(Date.now() - 1000);
  const startAt = new Date(Date.now() + 60_000);
  const endAt = new Date(Date.now() + 2 * 86_400_000);

  const validEvent = (overrides = {}) => ({
    eventId: "new_year_2027",
    title: "Happy New Year 2027",
    greetingMessage: "Wishing you a dazzling 2027 on VYNOZA!",
    bannerUrl: "https://res.cloudinary.com/idkq3e9l/image/upload/v1735689600/vynoza/events/ny2027_banner.jpg",
    festiveLogoUrl: "https://res.cloudinary.com/idkq3e9l/image/upload/v1735689600/vynoza/events/ny2027_logo.png",
    bannerPublicId: "vynoza/events/ny2027_banner",
    festiveLogoPublicId: "vynoza/events/ny2027_logo",
    themeKey: "purple_gold",
    launcherIconKey: "new_year_2027",
    startAt,
    endAt,
    enabled: false,
    updatedByUid: OWNER_UID,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  });

  // 1. Admin can create disabled event (New Year 2027 preset starts disabled)
  await assertSucceeds(ownerDb.collection("app_events").doc("new_year_2027").set(validEvent()));

  // 2. Ordinary users and unauthenticated users CANNOT read or list disabled events
  await assertFails(aliceDb.collection("app_events").doc("new_year_2027").get());
  await assertFails(unauthDb.collection("app_events").doc("new_year_2027").get());
  await assertFails(aliceDb.collection("app_events").get());

  // 3. Admins (roster & custom claim) CAN read disabled events and list all events
  await assertSucceeds(ownerDb.collection("app_events").doc("new_year_2027").get());
  await assertSucceeds(claimOwnerDb.collection("app_events").get());

  // 4. Ordinary users and unauthenticated users CANNOT create, update, or delete events
  await assertFails(
    aliceDb.collection("app_events").doc("alice_event").set(
      validEvent({ eventId: "alice_event", updatedByUid: ALICE_UID, enabled: true })
    )
  );
  await assertFails(
    unauthDb.collection("app_events").doc("anon_event").set(
      validEvent({ eventId: "anon_event", updatedByUid: "anon", enabled: true })
    )
  );
  await assertFails(ownerDb.collection("app_events").doc("new_year_2027").update({
    endAt: startAt,
    updatedAt: new Date(Date.now() - 200),
  }));

  // 5. Validation rejects bad URLs, bad publicId, bad dates, extra fields, missing fields, future timestamps
  await assertFails(
    ownerDb.collection("app_events").doc("bad_url").set(
      validEvent({ eventId: "bad_url", bannerUrl: "https://evil.example.com/banner.jpg" })
    )
  );
  await assertFails(
    ownerDb.collection("app_events").doc("bad_folder").set(
      validEvent({
        eventId: "bad_folder",
        bannerUrl: "https://res.cloudinary.com/idkq3e9l/image/upload/v1/vynoza/avatars/x.jpg",
      })
    )
  );
  await assertFails(
    ownerDb.collection("app_events").doc("bad_pubid").set(
      validEvent({ eventId: "bad_pubid", bannerPublicId: "vynoza/avatars/not_events" })
    )
  );
  await assertFails(
    ownerDb.collection("app_events").doc("bad_dates").set(
      validEvent({ eventId: "bad_dates", startAt: endAt, endAt: startAt })
    )
  );
  await assertFails(
    ownerDb.collection("app_events").doc("extra_field").set(
      validEvent({ eventId: "extra_field", extraField: "nope" })
    )
  );
  await assertFails(
    ownerDb.collection("app_events").doc("future_ts").set(
      validEvent({ eventId: "future_ts", updatedAt: new Date(Date.now() + 60_000) })
    )
  );
  await assertFails(
    ownerDb.collection("app_events").doc("wrong_uid").set(
      validEvent({ eventId: "wrong_uid", updatedByUid: ALICE_UID })
    )
  );

  // 6. Admin enables the event (with empty optional image URLs also allowed) -> public can read & query enabled==true
  await assertSucceeds(
    claimOwnerDb.collection("app_events").doc("new_year_2027").update({
      enabled: true,
      bannerUrl: "",
      festiveLogoUrl: "",
      bannerPublicId: "",
      festiveLogoPublicId: "",
      updatedByUid: CLAIM_OWNER_UID,
      updatedAt: new Date(Date.now() - 100),
    })
  );
  const publicSnap = await assertSucceeds(aliceDb.collection("app_events").doc("new_year_2027").get());
  if (publicSnap.data().enabled !== true) {
    throw new Error("Expected enabled event to be readable by ordinary users");
  }
  await assertSucceeds(unauthDb.collection("app_events").where("enabled", "==", true).get());
  await assertFails(aliceDb.collection("app_events").doc("new_year_2027").update({ enabled: false }));
  await assertFails(aliceDb.collection("app_events").doc("new_year_2027").delete());

  // 7. Admin disables and deletes cleanly
  await assertSucceeds(
    ownerDb.collection("app_events").doc("new_year_2027").delete()
  );
  await assertFails(aliceDb.collection("app_events").doc("new_year_2027").get());
});


