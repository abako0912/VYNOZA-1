package com.vynoza.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.VideoRepository
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.push.PushDispatchClient
import com.vynoza.app.push.VynozaPushSyncRepository
import com.vynoza.app.push.VynozaPushSyncSource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.ui.discover.DiscoverFilter
import com.vynoza.app.ui.discover.DiscoverScreen
import com.vynoza.app.ui.discover.DiscoverViewModel
import com.vynoza.app.ui.home.HomeFeedTab
import com.vynoza.app.ui.home.HomeScreen
import com.vynoza.app.ui.home.HomeViewModel
import com.vynoza.app.ui.profile.ProfileScreen
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealDeviceBugRegressionTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun ensureFirebaseApp(): Context {
    val context = ApplicationProvider.getApplicationContext<Context>()
    if (FirebaseApp.getApps(context).isEmpty()) {
      FirebaseApp.initializeApp(context)
    }
    return context
  }

  private fun simulatedSnapshotsPermissionDenied(): Flow<List<String>> = callbackFlow {
    val ex =
      FirebaseFirestoreException(
        "Missing or insufficient permissions.",
        FirebaseFirestoreException.Code.PERMISSION_DENIED,
      )
    cancel("Error getting Query snapshot", ex)
    awaitClose {}
  }

  @Test
  fun `probe callbackFlow cancel with FirebaseFirestoreException inside emitAll and combine`() = runBlocking {
    val guardedFlow: Flow<List<String>> = flow {
      emitAll(
        simulatedSnapshotsPermissionDenied()
          .map { it }
          .catch { error ->
            val firestoreError =
              generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
              emit(emptyList())
            } else {
              throw error
            }
          }
      )
    }

    val combinedResult =
      combine(guardedFlow, flowOf("ok")) { items, tag -> items to tag }
        .catch { emit(listOf("ESCAPED:${it.message}") to "err") }
        .first()

    assertEquals(emptyList<String>() to "ok", combinedResult)
  }

  @Test
  fun `missing installationId skips worker discovery without PERMISSION_DENIED and valid id sends header`() = runBlocking {
    ensureFirebaseApp()
    val capturedHeaders = CopyOnWriteArrayList<Pair<String, String?>>()
    val okHttp =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val req = chain.request()
          capturedHeaders.add(req.url.encodedPath to req.header("X-Vynoza-Installation-Id"))
          val body =
            when (req.url.encodedPath) {
              "/discover/creators" ->
                """{"creators":[{"userId":"bob_uid","username":"bob_v","displayName":"Bob","discoverable":true,"privateAccount":false}]}"""
              "/discover/username" ->
                """{"creator":{"userId":"alice_uid","username":"alice_v","displayName":"Alice","discoverable":true,"privateAccount":false}}"""
              else -> "{}"
            }
          Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
        }
        .build()

    val client = PushDispatchClient(okHttp)
    val db = FirebaseFirestore.getInstance()
    val auth = FirebaseAuth.getInstance()

    val missingInstallUserRepo =
      UserRepository(
        db = db,
        auth = auth,
        installationIdProvider = { null },
        pushDispatchClient = client,
        workerBaseUrl = "https://worker.vynoza.test",
        currentUserIdProvider = { "alice_uid" },
        idTokenProvider = { "token_123" },
      )
    val missingInstallVideoRepo =
      VideoRepository(
        db = db,
        auth = auth,
        installationIdProvider = { "  " },
        pushDispatchClient = client,
        workerBaseUrl = "https://worker.vynoza.test",
        currentUserIdProvider = { "alice_uid" },
        idTokenProvider = { "token_123" },
      )

    assertEquals(emptyList<UserPublicProfile>(), missingInstallUserRepo.observeDiscoverCreators().first())
    assertNull(missingInstallUserRepo.findDiscoverableUserByUsername("bob_v").getOrNull())
    assertNull(missingInstallVideoRepo.fetchWorkerDiscoverCreatorIds("alice_uid"))
    assertNull(missingInstallVideoRepo.resolveDiscoverableMentionUserId("bob_v"))
    assertTrue("Missing installationId must not send HTTP requests", capturedHeaders.isEmpty())

    val validUserRepo =
      UserRepository(
        db = db,
        auth = auth,
        installationIdProvider = { "inst_persistent_1" },
        pushDispatchClient = client,
        workerBaseUrl = "https://worker.vynoza.test",
        currentUserIdProvider = { "alice_uid" },
        idTokenProvider = { "token_123" },
      )
    val validVideoRepo =
      VideoRepository(
        db = db,
        auth = auth,
        installationIdProvider = { "inst_persistent_1" },
        pushDispatchClient = client,
        workerBaseUrl = "https://worker.vynoza.test",
        currentUserIdProvider = { "alice_uid" },
        idTokenProvider = { "token_123" },
      )

    val discovered = validUserRepo.observeDiscoverCreators().first { it.isNotEmpty() }
    val selfProfile = validUserRepo.findDiscoverableUserByUsername("alice_v").getOrNull()
    val feedCreatorIds = validVideoRepo.fetchWorkerDiscoverCreatorIds("alice_uid")
    assertEquals(listOf("bob_uid"), discovered.map { it.userId })
    assertEquals("alice_uid", selfProfile?.userId)
    assertEquals(listOf("bob_uid"), feedCreatorIds)
    assertEquals(
      listOf(
        "/discover/creators" to "inst_persistent_1",
        "/discover/username" to "inst_persistent_1",
        "/discover/creators" to "inst_persistent_1",
      ),
      capturedHeaders.toList(),
    )
  }

  @Test
  fun `discovery waits for session login, avoids duplicate sessions, and recovers on retry`() = runBlocking {
    ensureFirebaseApp()
    val requestLog = CopyOnWriteArrayList<Pair<String, String?>>()
    val failSessionLoginOnce = AtomicInteger(1)

    val okHttp =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val req = chain.request()
          val path = req.url.encodedPath
          requestLog.add(path to req.header("X-Vynoza-Installation-Id"))
          when (path) {
            "/session/login" -> {
              if (failSessionLoginOnce.getAndDecrement() > 0) {
                Response.Builder()
                  .request(req)
                  .protocol(Protocol.HTTP_1_1)
                  .code(503)
                  .message("Unavailable")
                  .body("""{"error":"retry later"}""".toResponseBody("application/json".toMediaType()))
                  .build()
              } else {
                Response.Builder()
                  .request(req)
                  .protocol(Protocol.HTTP_1_1)
                  .code(200)
                  .message("OK")
                  .body("""{"ok":true}""".toResponseBody("application/json".toMediaType()))
                  .build()
              }
            }
            "/discover/creators" -> {
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                  """{"creators":[{"userId":"creator_2","username":"creator_two","displayName":"Creator Two","discoverable":true,"privateAccount":false}]}"""
                    .toResponseBody("application/json".toMediaType())
                )
                .build()
            }
            else ->
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(404)
                .message("Not Found")
                .build()
          }
        }
        .build()

    val db = FirebaseFirestore.getInstance()
    val auth = FirebaseAuth.getInstance()
    val prefs = InMemoryVynozaPreferences(installationId = "inst_sync_race_1")
    val client = PushDispatchClient(okHttp)

    val pushSyncRepo =
      VynozaPushSyncRepository(
        db = db,
        preferencesSource = prefs,
        auth = auth,
        dispatchClient = client,
        tokenFetcher = { null },
        workerBaseUrl = "https://worker.vynoza.test",
        currentUserIdProvider = { "alice_uid" },
        idTokenProvider = { "jwt_sync_1" },
        syncCloudPreferencesOnSession = false,
      )
    val userRepo =
      UserRepository(
        db = db,
        auth = auth,
        installationIdProvider = { prefs.getOrCreateInstallationId() },
        sessionSyncStatusFlow = pushSyncRepo.sessionSyncStatus,
        pushDispatchClient = client,
        workerBaseUrl = "https://worker.vynoza.test",
        currentUserIdProvider = { "alice_uid" },
        idTokenProvider = { "jwt_sync_1" },
      )

    val collected = CopyOnWriteArrayList<List<UserPublicProfile>>()
    val collectJob =
      async {
        userRepo.observeDiscoverCreators().take(2).toList(collected)
      }

    // Wait briefly for initial .onStart empty emission; /discover/creators must NOT run yet.
    withTimeout(3000L) {
      while (collected.isEmpty()) {
        kotlinx.coroutines.delay(10L)
      }
    }
    assertEquals(emptyList<UserPublicProfile>(), collected.first())
    assertTrue("No HTTP discovery call before session sync", requestLog.isEmpty())

    // Initial session attempt fails transiently (503) -> discovery still must NOT hit /discover/creators
    pushSyncRepo.syncSessionAndCheckValid("alice_uid")
    assertEquals(listOf("/session/login" to "inst_sync_race_1"), requestLog.toList())
    assertEquals(false, pushSyncRepo.sessionSyncStatus.value.isSynced)

    // Concurrent retry calls should register /session/login only ONCE for the same userId:installationId
    listOf(
      async { pushSyncRepo.syncSessionAndCheckValid("alice_uid") },
      async { pushSyncRepo.syncSessionAndCheckValid("alice_uid") },
      async { pushSyncRepo.syncSessionAndCheckValid("alice_uid") },
    ).awaitAll()
    // Subsequent call after already synced must NOT re-post /session/login
    pushSyncRepo.syncSessionAndCheckValid("alice_uid")

    withTimeout(3000L) { collectJob.await() }

    assertEquals(true, pushSyncRepo.sessionSyncStatus.value.isSynced)
    assertEquals(2, requestLog.count { it.first == "/session/login" })
    assertEquals(1, requestLog.count { it.first == "/discover/creators" })
    assertEquals(listOf("creator_2"), collected.last().map { it.userId })
    assertTrue(requestLog.all { it.second == "inst_sync_race_1" })
  }

  @Test
  fun `home and discover viewmodels load feeds and creators without blocked or self leaks`() {
    val userSource = FakeRegressionUserSource()
    val videoSource = FakeRegressionVideoSource()
    val homeVm = HomeViewModel(videoSource, userSource, "viewer_1")
    val discoverVm = DiscoverViewModel(userSource, videoSource, "viewer_1")

    composeTestRule.setContent {
      homeVm.feedState.collectAsStateWithLifecycle()
      discoverVm.discoverState.collectAsStateWithLifecycle()
    }

    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      homeVm.feedState.value is UiState.Success && discoverVm.discoverState.value is UiState.Success
    }
    val homeSuccess = homeVm.feedState.value as UiState.Success
    assertEquals(listOf("vid_public_bob"), homeSuccess.data.videos.map { it.id })
    assertTrue(homeSuccess.data.creatorProfiles.containsKey("bob_1"))
    assertTrue(!homeSuccess.data.creatorProfiles.containsKey("blocked_1"))

    homeVm.selectTab(HomeFeedTab.FOLLOWING)
    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      val s = homeVm.feedState.value as? UiState.Success
      s?.data?.videos?.any { it.id == "vid_followers_bob" } == true
    }
    val followingSuccess = homeVm.feedState.value as UiState.Success
    assertEquals(
      setOf("vid_public_bob", "vid_followers_bob"),
      followingSuccess.data.videos.map { it.id }.toSet(),
    )

    val discoverSuccess = discoverVm.discoverState.value as UiState.Success
    assertEquals(listOf("bob_1"), discoverSuccess.data.creators.map { it.userId })
    assertEquals(listOf("vid_public_bob"), discoverSuccess.data.videos.map { it.id })

    discoverVm.selectFilter(DiscoverFilter.CREATORS)
    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      val s = discoverVm.discoverState.value as? UiState.Success
      s != null && s.data.videos.isEmpty()
    }
    val creatorsOnly = discoverVm.discoverState.value as UiState.Success
    assertEquals(listOf("bob_1"), creatorsOnly.data.creators.map { it.userId })
  }

  @Test
  fun `profile viewmodel loads promptly even when public feed hangs and recovers on retry`() {
    val userSource = FakeRegressionUserSource()
    val stallingVideoSource =
      object : FakeRegressionVideoSource() {
        private var savedAttempts = 0
        var getVideoCalls = 0

        override fun observePublicFeed(): Flow<List<VideoPost>> = flow {
          awaitCancellation()
        }

        override fun observeSavedVideoIds(userId: String): Flow<List<String>> = flow {
          savedAttempts += 1
          if (savedAttempts == 1) {
            throw FirebaseFirestoreException(
              "Transient error",
              FirebaseFirestoreException.Code.UNAVAILABLE,
            )
          }
          emit(listOf("vid_saved_ext"))
        }

        override suspend fun getVideoById(videoId: String): Result<VideoPost?> {
          getVideoCalls += 1
          return super.getVideoById(videoId)
        }
      }

    val profileVm = ProfileViewModel(userSource, stallingVideoSource, "viewer_1")
    composeTestRule.setContent {
      VynozaTheme {
        ProfileScreen(viewModel = profileVm, onSignOut = {})
      }
    }

    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      profileVm.profileState.value is UiState.Error
    }
    val errorState = profileVm.profileState.value as UiState.Error
    assertTrue(errorState.message.contains("Transient error"))

    composeTestRule.onNodeWithText("Retry").assertIsDisplayed().performClick()

    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      val s = profileVm.profileState.value as? UiState.Success
      s?.data?.savedVideos?.any { it.id == "vid_saved_ext" } == true
    }
    composeTestRule.onNodeWithTag("profile_followers_count").assertIsDisplayed()
    composeTestRule.onNodeWithText("Viewer").assertIsDisplayed()
    val successState = profileVm.profileState.value as UiState.Success
    assertEquals("viewer_1", successState.data.profile?.userId)
    assertEquals(listOf("vid_own_1"), successState.data.videos.map { it.id })
    assertEquals(listOf("vid_saved_ext"), successState.data.savedVideos.map { it.id })
  }

  @Test
  fun `home and discover retry buttons resync session and reload data after error`() {
    val userSource = FakeRegressionUserSource()
    val videoSource =
      object : FakeRegressionVideoSource() {
        var publicFeedCalls = 0

        override fun observePublicFeed(): Flow<List<VideoPost>> = flow {
          publicFeedCalls += 1
          if (publicFeedCalls == 1) {
            throw FirebaseFirestoreException(
              "PERMISSION_DENIED: transient rules mismatch",
              FirebaseFirestoreException.Code.PERMISSION_DENIED,
            )
          }
          emit(listOf(publicVideo()))
        }
      }
    val syncSource = RecordingPushSyncSource()
    val homeVm = HomeViewModel(videoSource, userSource, "viewer_1", syncSource)

    composeTestRule.setContent {
      VynozaTheme {
        HomeScreen(
          viewModel = homeVm,
          onNavigateToCreate = {},
        )
      }
    }

    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      homeVm.feedState.value is UiState.Error
    }
    composeTestRule.onNodeWithText("Retry").assertIsDisplayed().performClick()

    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      homeVm.feedState.value is UiState.Success && syncSource.syncedUserIds.isNotEmpty()
    }
    composeTestRule.onNodeWithTag("home_vertical_feed").assertIsDisplayed()
    assertEquals(listOf("viewer_1"), syncSource.syncedUserIds)
    assertTrue(videoSource.publicFeedCalls >= 2)
  }

  @Test
  fun `discover screen retry button resyncs session and reloads creators after error`() {
    val userSource =
      object : FakeRegressionUserSource() {
        var discoverCalls = 0

        override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> = flow {
          discoverCalls += 1
          if (discoverCalls == 1) {
            throw FirebaseFirestoreException(
              "PERMISSION_DENIED: session not synced",
              FirebaseFirestoreException.Code.PERMISSION_DENIED,
            )
          }
          emit(listOf(creatorBob()))
        }
      }
    val videoSource = FakeRegressionVideoSource()
    val syncSource = RecordingPushSyncSource()
    val discoverVm = DiscoverViewModel(userSource, videoSource, "viewer_1", syncSource)

    composeTestRule.setContent {
      VynozaTheme {
        DiscoverScreen(viewModel = discoverVm)
      }
    }

    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      discoverVm.discoverState.value is UiState.Error
    }
    composeTestRule.onNodeWithText("Retry").assertIsDisplayed().performClick()

    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      discoverVm.discoverState.value is UiState.Success && syncSource.syncedUserIds.isNotEmpty()
    }
    composeTestRule.onNodeWithTag("discover_creator_card_bob_1").assertIsDisplayed()
    assertEquals(listOf("viewer_1"), syncSource.syncedUserIds)
    assertTrue(userSource.discoverCalls >= 2)
  }

  private class RecordingPushSyncSource : VynozaPushSyncSource {
    val syncedUserIds = CopyOnWriteArrayList<String>()

    override suspend fun syncSession(userId: String) {
      syncedUserIds.add(userId)
    }

    override suspend fun syncTokenForUser(userId: String, tokenOverride: String?) = Unit

    override suspend fun removeCurrentDeviceToken(userId: String) = Unit

    override suspend fun saveNotificationPreferences(
      userId: String,
      pushEnabled: Boolean,
      likesEnabled: Boolean,
      commentsEnabled: Boolean,
      followsEnabled: Boolean,
    ): Result<Unit> = Result.success(Unit)
  }

  private open class FakeRegressionUserSource : VynozaUserSource {
    protected fun creatorBob() =
      UserPublicProfile(
        id = "bob_1",
        userId = "bob_1",
        username = "bob_creator",
        displayName = "Bob Creator",
        discoverable = true,
        privateAccount = false,
      )

    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> =
      flowOf(
        UserPublicProfile(
          id = userId,
          userId = userId,
          username = "viewer_handle",
          displayName = "Viewer",
          followersCount = 2L,
          followingCount = 1L,
          videosCount = 1L,
        )
      )

    override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> =
      flowOf(
        listOf(
          creatorBob(),
          UserPublicProfile(
            id = "blocked_1",
            userId = "blocked_1",
            username = "blocked_u",
            displayName = "Blocked",
          ),
        )
      )

    override fun observeFollowing(userId: String): Flow<List<FollowEdge>> =
      flowOf(listOf(FollowEdge(followerId = userId, targetUserId = "bob_1", targetUsername = "bob_creator")))

    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> =
      flowOf(listOf(FollowerEdge(followerId = "bob_1", targetUserId = userId, followerUsername = "bob_creator")))

    override fun observeBlockedUsers(userId: String): Flow<List<BlockedAccount>> =
      flowOf(listOf(BlockedAccount(blockedUserId = "blocked_1", blockedUsername = "blocked_u")))

    override suspend fun updatePublicProfile(
      userId: String,
      displayName: String,
      username: String,
      bio: String,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun followCreator(
      currentUserId: String,
      currentUsername: String,
      target: UserPublicProfile,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String): Result<Unit> =
      Result.success(Unit)
  }

  private open class FakeRegressionVideoSource : VynozaVideoSource {
    protected fun publicVideo() =
      VideoPost(
        id = "vid_public_bob",
        authorId = "bob_1",
        authorUsername = "bob_creator",
        caption = "Bob public clip",
        visibility = "public",
        status = "ready",
        createdAt = Timestamp(100, 0),
      )

    override fun observePublicFeed(): Flow<List<VideoPost>> =
      flowOf(
        listOf(
          publicVideo(),
          VideoPost(
            id = "vid_blocked",
            authorId = "blocked_1",
            authorUsername = "blocked_u",
            caption = "Should be filtered",
            visibility = "public",
            status = "ready",
            createdAt = Timestamp(90, 0),
          ),
        )
      )

    override fun observeUserVideos(userId: String): Flow<List<VideoPost>> =
      flowOf(
        listOf(
          VideoPost(
            id = "vid_own_1",
            authorId = userId,
            authorUsername = "viewer_handle",
            caption = "Own video",
            visibility = "public",
            status = "ready",
          )
        )
      )

    override fun observeUserPublicVideos(userId: String, limit: Long): Flow<List<VideoPost>> =
      flowOf(emptyList())

    override fun observeLikedVideoIds(userId: String): Flow<Set<String>> =
      flowOf(emptySet())

    override suspend fun toggleVideoLike(
      userId: String,
      videoId: String,
      expectedCurrentlyLiked: Boolean?,
      actorUsername: String?,
    ): Result<Boolean> = Result.success(true)

    override fun observeVideoComments(videoId: String): Flow<List<VideoComment>> =
      MutableStateFlow(emptyList())

    override suspend fun addComment(
      userId: String,
      videoId: String,
      text: String,
    ): Result<VideoComment> = Result.success(VideoComment())

    override suspend fun deleteComment(
      userId: String,
      videoId: String,
      commentId: String,
    ): Result<Unit> = Result.success(Unit)

    override fun observeSavedVideoIds(userId: String): Flow<List<String>> =
      flowOf(emptyList())

    override suspend fun toggleVideoSave(
      userId: String,
      videoId: String,
      expectedCurrentlySaved: Boolean?,
    ): Result<Boolean> = Result.success(true)

    override suspend fun getVideoById(videoId: String): Result<VideoPost?> =
      Result.success(
        if (videoId == "vid_saved_ext") {
          VideoPost(
            id = "vid_saved_ext",
            authorId = "bob_1",
            authorUsername = "bob_creator",
            caption = "Saved external clip",
            visibility = "public",
            status = "ready",
          )
        } else {
          null
        }
      )

    override suspend fun fetchFollowedUsersExclusivePosts(followedUserIds: Set<String>): List<VideoPost> =
      if ("bob_1" in followedUserIds) {
        listOf(
          VideoPost(
            id = "vid_followers_bob",
            authorId = "bob_1",
            authorUsername = "bob_creator",
            caption = "Followers clip",
            visibility = "followers",
            status = "ready",
            createdAt = Timestamp(200, 0),
          )
        )
      } else {
        emptyList()
      }
  }
}
