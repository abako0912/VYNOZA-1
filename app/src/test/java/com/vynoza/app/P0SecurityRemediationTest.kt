package com.vynoza.app

import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.firestore.FirebaseFirestore
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.DeviceSession
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.data.preferences.AccountCacheCleaner
import com.vynoza.app.data.preferences.DataStoreVynozaPreferences
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.repository.VideoRepository
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.service.ClipValidationResult
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.data.service.LocalVideoClip
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.data.studio.DataStoreCreateStudioStore
import com.vynoza.app.data.studio.StudioFilePaths
import com.vynoza.app.push.PushDispatchClient
import com.vynoza.app.push.PushDispatchOutcome
import com.vynoza.app.push.PushNotificationDispatchRequest
import com.vynoza.app.push.VynozaPushSyncSource
import com.vynoza.app.ui.create.CreateViewModel
import com.vynoza.app.ui.profile.PublicProfileUiData
import com.vynoza.app.ui.profile.PublicProfileViewModel
import com.vynoza.app.ui.settings.ManageDevicesScreen
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class P0SecurityRemediationTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `create viewmodel preserves followers and private visibility tiers without coercing followers to public`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val vm = CreateViewModel(mediaStorageService = FakeMediaService(), currentUserId = "creator_1")

    vm.onVisibilitySelected("followers")
    assertEquals("followers", vm.uiState.value.visibility)

    vm.onVisibilitySelected("private")
    assertEquals("private", vm.uiState.value.visibility)

    vm.prepareEditedClipForPublish(
      context = context,
      uri = Uri.parse("content://media/video/1"),
      source = ClipSource.TEMPLATE_STUDIO,
      caption = "Followers clip",
      visibility = "followers",
      autoPublish = false,
    )
    assertEquals("followers", vm.uiState.value.visibility)
  }

  @Test
  fun `public profile viewmodel gates follower and video queries when account is private or blocked`() {
    val privateProfile =
      UserPublicProfile(
        id = "alice",
        userId = "alice",
        username = "alice_v",
        displayName = "Alice",
        privateAccount = true,
      )
    val userRepo = GatingFakeUserSource(privateProfile)
    val videoRepo = GatingFakeVideoSource()
    val nonFollowerVm =
      PublicProfileViewModel(
        userRepository = userRepo,
        videoRepository = videoRepo,
        targetUserId = "alice",
        currentUserId = "bob",
      )

    val blockedUserRepo = GatingFakeUserSource(privateProfile.copy(privateAccount = false)).apply {
      blockedFlow.value = listOf(BlockedAccount(id = "alice", blockedUserId = "alice", blockedUsername = "alice_v"))
    }
    val blockedVideoRepo = GatingFakeVideoSource()
    val blockedVm =
      PublicProfileViewModel(
        userRepository = blockedUserRepo,
        videoRepository = blockedVideoRepo,
        targetUserId = "alice",
        currentUserId = "bob",
      )

    var latestNonFollowerState: UiState<PublicProfileUiData> = UiState.Loading
    var latestBlockedState: UiState<PublicProfileUiData> = UiState.Loading
    composeTestRule.setContent {
      latestNonFollowerState = nonFollowerVm.publicProfileState.collectAsState().value
      latestBlockedState = blockedVm.publicProfileState.collectAsState().value
    }

    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      latestNonFollowerState is UiState.Success && latestBlockedState is UiState.Success
    }
    val restrictedState = latestNonFollowerState as UiState.Success
    assertTrue(restrictedState.data.isPrivateRestricted)
    assertTrue(restrictedState.data.videos.isEmpty())
    assertEquals(0, userRepo.followersObserveCount)
    assertEquals(0, videoRepo.visibleVideosObserveCount)

    val blockedState = latestBlockedState as UiState.Success
    assertTrue(blockedState.data.isBlocked)
    assertTrue(blockedState.data.videos.isEmpty())
    assertEquals(0, blockedUserRepo.followersObserveCount)
    assertEquals(0, blockedVideoRepo.visibleVideosObserveCount)

    // Once following, follower list and followers-visible videos are observed cleanly
    userRepo.followingFlow.value = listOf(FollowEdge(id = "alice", followerId = "bob", targetUserId = "alice"))
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    composeTestRule.waitForIdle()
    composeTestRule.waitUntil(timeoutMillis = 3000L) {
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      val s = nonFollowerVm.publicProfileState.value as? UiState.Success
      s != null && !s.data.isPrivateRestricted && s.data.videos.isNotEmpty()
    }
    composeTestRule.waitForIdle()
    val followerState = nonFollowerVm.publicProfileState.value as UiState.Success
    assertFalse(followerState.data.isPrivateRestricted)
    assertTrue(userRepo.followersObserveCount >= 1)
    assertTrue(videoRepo.visibleVideosObserveCount >= 1)
    assertEquals(listOf(true), videoRepo.observedIncludeFollowersArgs)
  }

  @Test
  fun `push dispatch client and media cleanup send installationId header and parse structured error codes`() {
    var capturedHeader: String? = null
    val okHttp =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val req = chain.request()
          capturedHeader = req.header("X-Vynoza-Installation-Id")
          val path = req.url.encodedPath
          when {
            path.endsWith("/media/delete") ->
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("{\"deleted\":true}".toResponseBody("application/json".toMediaType()))
                .build()
            path.endsWith("/session/revoke") ->
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(400)
                .message("Bad Request")
                .body("{\"code\":\"cannot_revoke_current_session\"}".toResponseBody("application/json".toMediaType()))
                .build()
            else ->
              Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(403)
                .message("Forbidden")
                .body("{\"code\":\"session_revoked\"}".toResponseBody("application/json".toMediaType()))
                .build()
          }
        }
        .build()

    val client = PushDispatchClient(okHttp)
    val payload =
      PushNotificationDispatchRequest(
        notificationId = "mention_cmt_1",
        type = "mention",
        recipientId = "alice",
        targetVideoId = "vid_1",
        targetCommentId = "cmt_1",
      )
    val notifyOutcome = client.dispatch("https://worker.example", "jwt", payload, installationId = "inst_abc")
    assertEquals("inst_abc", capturedHeader)
    assertEquals(PushDispatchOutcome.PermanentFailure("HTTP 403", "session_revoked"), notifyOutcome)

    val revokeOutcome =
      client.postSessionRevoke("https://worker.example", "jwt", "inst_abc", installationId = "inst_abc")
    assertEquals("inst_abc", capturedHeader)
    assertEquals(
      PushDispatchOutcome.PermanentFailure("HTTP 400", "cannot_revoke_current_session"),
      revokeOutcome,
    )

    runBlocking {
      val storage = CloudinaryMediaStorageService(client = okHttp)
      val deleteRes =
        storage.deleteRemoteVideoMedia(
          workerBaseUrl = "https://worker.example",
          firebaseIdToken = "jwt",
          videoId = "vid_1",
          publicId = "vynoza/videos/vid_1",
          installationId = "inst_del_1",
        )
      assertEquals("inst_del_1", capturedHeader)
      assertEquals(Result.success(true), deleteRes)
    }
  }

  @Test
  fun `settings viewmodel and manage devices screen block revoking the current active session`() {
    val prefs = InMemoryVynozaPreferences(installationId = "inst_current")
    var revokeCalls = 0
    val fakePushSync =
      object : VynozaPushSyncSource {
        override suspend fun syncSession(userId: String) {}
        override suspend fun syncTokenForUser(userId: String, tokenOverride: String?) {}
        override suspend fun removeCurrentDeviceToken(userId: String) {}
        override suspend fun saveNotificationPreferences(
          userId: String,
          pushEnabled: Boolean,
          likesEnabled: Boolean,
          commentsEnabled: Boolean,
          followsEnabled: Boolean,
        ) = Result.success(Unit)

        override suspend fun revokeDeviceSession(userId: String, targetInstallationId: String): Result<Unit> {
          revokeCalls += 1
          return Result.success(Unit)
        }
      }

    val vm =
      SettingsViewModel(
        preferencesSource = prefs,
        studioStore = FakeStudio(),
        authService = FakeAuth(),
        pushSyncSource = fakePushSync,
        currentUserId = "alice",
      )
    vm.revokeDeviceSession("inst_current")
    val deadline = System.currentTimeMillis() + 1000L
    while (vm.deviceActionMessage.value == null && System.currentTimeMillis() < deadline) {
      Thread.sleep(20)
    }
    assertEquals(0, revokeCalls)
    assertTrue(vm.deviceActionMessage.value?.contains("current active device", ignoreCase = true) == true)

    composeTestRule.setContent {
      VynozaTheme {
        ManageDevicesScreen(
          sessions =
            listOf(
              DeviceSession(id = "inst_current", installationId = "inst_current", deviceName = "Pixel 9"),
              DeviceSession(id = "inst_other", installationId = "inst_other", deviceName = "Pixel 8"),
            ),
          currentInstallationId = "inst_current",
          isBusy = false,
          statusMessage = null,
          onRevokeSession = {},
          onClearMessage = {},
          onBack = {},
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("current_device_session_note_inst_current").assertIsDisplayed()
    composeTestRule.onNodeWithTag("revoke_device_button_inst_current").assertDoesNotExist()
    composeTestRule.onNodeWithTag("revoke_device_button_inst_other").assertIsDisplayed()
  }

  @Test
  fun `rotateInstallationId replaces installationId cleanly in datastore and in-memory preferences`() {
    val file = File.createTempFile("vynoza_rotate_inst", ".preferences_pb")
    file.delete()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    runBlocking {
      try {
        val dsPrefs =
          DataStoreVynozaPreferences(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
          )
        val first = dsPrefs.getOrCreateInstallationId()
        val rotated = dsPrefs.rotateInstallationId()
        assertNotEquals(first, rotated)
        assertEquals(rotated, dsPrefs.getOrCreateInstallationId())

        val memPrefs = InMemoryVynozaPreferences(installationId = "inst_old")
        val memRotated = memPrefs.rotateInstallationId()
        assertNotEquals("inst_old", memRotated)
        assertEquals(memRotated, memPrefs.getOrCreateInstallationId())
      } finally {
        scope.coroutineContext.job.cancelAndJoin()
      }
    }

    val comment = VideoComment(id = "cmt_1", mentionedUserIds = listOf("alice_id"))
    assertEquals(listOf("alice_id"), comment.mentionedUserIds)
    assertEquals(emptyList<String>(), VideoComment().mentionedUserIds)
  }

  @Test
  fun `video repository mention lookup routes through worker discover username endpoint`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    if (FirebaseApp.getApps(context).isEmpty()) {
      FirebaseApp.initializeApp(context)
    }
    val capturedPaths = mutableListOf<String>()
    val capturedUsernames = mutableListOf<String>()
    val okHttp =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val req = chain.request()
          capturedPaths.add(req.url.encodedPath)
          val buffer = okio.Buffer()
          req.body?.writeTo(buffer)
          val bodyJson = org.json.JSONObject(buffer.readUtf8())
          val requestedUsername = bodyJson.optString("username", "")
          capturedUsernames.add(requestedUsername)
          val responseBody =
            if (requestedUsername == "alice.v") {
              """{"creator":{"userId":"alice_uid_1","username":"alice.v"}}"""
            } else {
              """{"creator":null}"""
            }
          Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(responseBody.toResponseBody("application/json".toMediaType()))
            .build()
        }
        .build()

    val repo =
      VideoRepository(
        db = FirebaseFirestore.getInstance(),
        installationIdProvider = { "inst_mention_1" },
        pushDispatchClient = PushDispatchClient(okHttp),
      )

    runBlocking {
      val foundId =
        repo.resolveDiscoverableMentionUserId(
          handle = "@Alice.V",
          workerBaseUrl = "https://worker.example",
          idTokenOverride = "jwt_token_123",
        )
      val hiddenId =
        repo.resolveDiscoverableMentionUserId(
          handle = "blocked_or_private",
          workerBaseUrl = "https://worker.example",
          idTokenOverride = "jwt_token_123",
        )
      assertEquals("alice_uid_1", foundId)
      assertEquals(null, hiddenId)
      assertEquals(listOf("/discover/username", "/discover/username"), capturedPaths)
      assertEquals(listOf("alice.v", "blocked_or_private"), capturedUsernames)
    }
  }

  @Test
  fun `account scoped preferences, drafts, music history, and transient cache cleanup isolate accounts`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefsFile = File.createTempFile("vynoza_acct_iso_prefs", ".preferences_pb")
    val studioFile = File.createTempFile("vynoza_acct_iso_studio", ".preferences_pb")
    prefsFile.delete()
    studioFile.delete()

    val imageCacheDir = File(context.cacheDir, "image_cache").apply { mkdirs() }
    val staleThumb = File(imageCacheDir, "stale.jpg").apply { writeText("cached_image") }
    val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
    val apkUpdateFile = File(updatesDir, "vynoza.apk").apply { writeText("apk_bytes") }
    val aliceDraftsDir = StudioFilePaths.draftsRootDir(context, "alice_uid").apply { mkdirs() }
    val aliceDraftMedia = File(aliceDraftsDir, "clip.mp4").apply { writeText("draft_video") }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    runBlocking {
      try {
        val prefsDataStore =
          PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        val studioDataStore =
          PreferenceDataStoreFactory.create(scope = scope, produceFile = { studioFile })

        val prefs = DataStoreVynozaPreferences(prefsDataStore)
        prefs.setExpandedNotificationPreferencesForUser(
          userId = "alice_uid",
          pushEnabled = false,
          likesEnabled = false,
          commentsEnabled = true,
          repliesEnabled = true,
          followsEnabled = true,
          mentionsEnabled = true,
          announcementsEnabled = true,
        )
        prefs.setExpandedNotificationPreferencesForUser(
          userId = "bob_uid",
          pushEnabled = true,
          likesEnabled = true,
          commentsEnabled = true,
          repliesEnabled = true,
          followsEnabled = true,
          mentionsEnabled = true,
          announcementsEnabled = true,
        )
        assertFalse(prefs.preferencesFlowForUser("alice_uid").first().pushEnabled)
        assertTrue(prefs.preferencesFlowForUser("bob_uid").first().pushEnabled)

        val aliceStudio = DataStoreCreateStudioStore(studioDataStore, context.filesDir, "alice_uid")
        val bobStudio = DataStoreCreateStudioStore(studioDataStore, context.filesDir, "bob_uid")
        aliceStudio.saveDraft(CreateStudioDraft(id = "d_alice", caption = "Alice Draft"))
        aliceStudio.recordRecentlyPlayed(
          MusicTrack(
            id = "trk_1",
            title = "Song A",
            artistName = "Artist",
            artistHandle = "artist",
            artworkUrl = null,
            durationSeconds = 30,
            streamUrl = "https://example.com/a.mp3",
          )
        )

        assertEquals(listOf("d_alice"), aliceStudio.observeDrafts().first().map { it.id })
        assertTrue(bobStudio.observeDrafts().first().isEmpty())
        assertEquals(listOf("trk_1"), aliceStudio.observeRecentlyPlayed().first().map { it.id })
        assertTrue(bobStudio.observeRecentlyPlayed().first().isEmpty())

        AccountCacheCleaner.clearTransientMediaCaches(context)
        assertFalse(staleThumb.exists())
        assertTrue(apkUpdateFile.exists())
        assertTrue(aliceDraftMedia.exists())
      } finally {
        scope.coroutineContext.job.cancelAndJoin()
        aliceDraftMedia.delete()
        apkUpdateFile.delete()
      }
    }
  }

  private class GatingFakeUserSource(
    profile: UserPublicProfile,
  ) : VynozaUserSource {
    var followersObserveCount = 0
    val profileFlow = MutableStateFlow<UserPublicProfile?>(profile)
    val followingFlow = MutableStateFlow<List<FollowEdge>>(emptyList())
    val blockedFlow = MutableStateFlow<List<BlockedAccount>>(emptyList())

    override fun observePublicProfile(userId: String) = profileFlow.asStateFlow()
    override fun observeDiscoverCreators() = MutableStateFlow<List<UserPublicProfile>>(emptyList())
    override fun observeFollowing(userId: String) = followingFlow.asStateFlow()
    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> {
      followersObserveCount += 1
      return MutableStateFlow(emptyList())
    }
    override fun observeBlockedUsers(userId: String) = blockedFlow.asStateFlow()
    override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String) =
      Result.success(Unit)
    override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile) =
      Result.success(Unit)
    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String) = Result.success(Unit)
  }

  private class GatingFakeVideoSource : VynozaVideoSource {
    var visibleVideosObserveCount = 0
    val observedIncludeFollowersArgs = mutableListOf<Boolean>()
    private val videosFlow = MutableStateFlow(listOf(VideoPost(id = "vid_private", authorId = "alice", visibility = "followers")))

    override fun observePublicFeed() = MutableStateFlow<List<VideoPost>>(emptyList())
    override fun observeUserVideos(userId: String) = videosFlow.asStateFlow()
    override fun observeUserPublicVideos(userId: String, limit: Long) = videosFlow.asStateFlow()
    override fun observeUserVisibleVideos(userId: String, includeFollowers: Boolean, limit: Long): Flow<List<VideoPost>> {
      visibleVideosObserveCount += 1
      observedIncludeFollowersArgs.add(includeFollowers)
      return videosFlow.asStateFlow()
    }
    override fun observeLikedVideoIds(userId: String) = MutableStateFlow(emptySet<String>())
    override suspend fun toggleVideoLike(userId: String, videoId: String, expectedCurrentlyLiked: Boolean?, actorUsername: String?) =
      Result.success(true)
    override fun observeVideoComments(videoId: String) = MutableStateFlow<List<VideoComment>>(emptyList())
    override suspend fun addComment(userId: String, videoId: String, text: String) =
      Result.success(VideoComment(id = "c1"))
    override suspend fun deleteComment(userId: String, videoId: String, commentId: String) = Result.success(Unit)
    override fun observeSavedVideoIds(userId: String) = MutableStateFlow<List<String>>(emptyList())
    override suspend fun toggleVideoSave(userId: String, videoId: String, expectedCurrentlySaved: Boolean?) =
      Result.success(true)
    override suspend fun getVideoById(videoId: String) = Result.success(null)
  }

  private class FakeMediaService : MediaStorageService {
    override fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource) =
      LocalVideoClip(uri, "clip.mp4", 128L, "video/mp4", source)
    override fun validateClipForUpload(context: Context, clip: LocalVideoClip) =
      ClipValidationResult.Valid("video/mp4", 128L)
    override suspend fun uploadVideo(context: Context, clip: LocalVideoClip, onProgress: (Float?) -> Unit) =
      VideoUploadResult.Success("https://example.com/clip.mp4", "clip")
  }

  private class FakeAuth : VynozaAuthService {
    private val state = MutableStateFlow<FirebaseUser?>(null)
    override val currentUser: FirebaseUser? get() = state.value
    override fun authStateFlow(): Flow<FirebaseUser?> = state.asStateFlow()
    override suspend fun signInWithEmailAndPassword(email: String, password: String) = AuthOperationResult.Success
    override suspend fun createAccountWithEmailAndPassword(email: String, password: String, displayName: String) = AuthOperationResult.Success
    override suspend fun sendPasswordResetEmail(email: String) = AuthOperationResult.Success
    override fun startPhoneNumberVerification(
      activity: Activity,
      phoneNumberE164: String,
      onCodeSent: (String) -> Unit,
      onAutoVerified: (PhoneAuthCredential) -> Unit,
      onVerificationFailed: (String) -> Unit,
    ) {}
    override suspend fun verifyAndUpdatePhoneNumber(verificationId: String, smsCode: String) = AuthOperationResult.Success
    override fun signOut() { state.value = null }
  }

  private class FakeStudio : CreateStudioLocalStore {
    private val drafts = MutableStateFlow<List<CreateStudioDraft>>(emptyList())
    private val recent = MutableStateFlow<List<MusicTrack>>(emptyList())
    private val favs = MutableStateFlow<List<MusicTrack>>(emptyList())
    override fun observeDrafts() = drafts.asStateFlow()
    override suspend fun getDraft(draftId: String): CreateStudioDraft? = null
    override suspend fun saveDraft(draft: CreateStudioDraft) = Result.success(draft)
    override suspend fun deleteDraft(draftId: String) = Result.success(Unit)
    override fun observeFavorites() = favs.asStateFlow()
    override fun observeFavoriteIds() = favs.map { it.map(MusicTrack::id).toSet() }
    override suspend fun toggleFavorite(track: MusicTrack) = Result.success(true)
    override fun observeRecentlyPlayed() = recent.asStateFlow()
    override suspend fun recordRecentlyPlayed(track: MusicTrack, maxItems: Int) = Result.success(Unit)
    override suspend fun clearRecentlyPlayed() = Result.success(Unit)
  }
}
