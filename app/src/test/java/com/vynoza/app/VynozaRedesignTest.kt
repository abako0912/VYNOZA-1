package com.vynoza.app

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.auth.FirebaseUser
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.music.LibraryTrackSaveInput
import com.vynoza.app.data.music.MusicAdminStatus
import com.vynoza.app.data.music.PickedAudioMetadata
import com.vynoza.app.data.music.VynozaLibraryTrack
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.ui.admin.AdminDashboardScreen
import com.vynoza.app.ui.admin.AdminDashboardUiState
import com.vynoza.app.ui.admin.AdminDashboardViewModel
import com.vynoza.app.ui.home.HomeFeedTab
import com.vynoza.app.ui.home.HomeScreen
import com.vynoza.app.ui.home.HomeViewModel
import com.vynoza.app.ui.profile.FollowingAccountsViewModel
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.settings.SettingsScreen
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VynozaRedesignTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun `videoDownloadEnabled defaults to false and toggles cleanly`() = runBlocking {
    val prefs = InMemoryVynozaPreferences()
    assertFalse(prefs.preferencesFlow.first().videoDownloadEnabled)
    prefs.setVideoDownloadEnabled(true)
    assertTrue(prefs.preferencesFlow.first().videoDownloadEnabled)
    prefs.setVideoDownloadEnabled(false)
    assertFalse(prefs.preferencesFlow.first().videoDownloadEnabled)
  }

  @Test
  fun `home tabs make every eligible public post discoverable in Drama and Community`() {
    val backend = RedesignFakeSocialBackend(
      videos = listOf(
        VideoPost(id = "v1", authorId = "a1", authorUsername = "alex", caption = "Late night #drama episode 1"),
        VideoPost(id = "v2", authorId = "a2", authorUsername = "maya", caption = "Big #community collab challenge!"),
        VideoPost(id = "v3", authorId = "a3", authorUsername = "leo", caption = "Sunrise timelapse"),
      )
    )
    val vm = HomeViewModel(videoRepository = backend, userRepository = backend, currentUserId = "me")
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
    val collectorJob = scope.launch { vm.feedState.collect {} }
    try {
      fun awaitIds(expected: List<String>, ordered: Boolean = true) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          val current = (vm.feedState.value as? UiState.Success)?.data?.videos?.map { it.id }
          val matched = if (ordered) current == expected else current?.toSet() == expected.toSet() && current.size == expected.size
          if (matched) return
          Thread.sleep(10L)
        }
        val actual = (vm.feedState.value as? UiState.Success)?.data?.videos?.map { it.id }
        if (ordered) assertEquals(expected, actual) else assertEquals(expected.toSet(), actual?.toSet())
      }

      awaitIds(listOf("v1", "v2", "v3"), ordered = false)

      vm.selectTab(HomeFeedTab.DRAMA)
      awaitIds(listOf("v1", "v2", "v3"), ordered = false)

      vm.selectTab(HomeFeedTab.COMMUNITY)
      awaitIds(listOf("v1", "v2", "v3"), ordered = false)
    } finally {
      collectorJob.cancel()
    }
  }

  @Test
  fun `drama and community include all visible posts, prioritize relevant posts, and exclude hidden posts`() {
    val backend = RedesignFakeSocialBackend(
      videos = listOf(
        VideoPost(
          id = "v_unrelated",
          authorId = "a1",
          caption = "My apartment tour and factory visit",
          createdAt = com.google.firebase.Timestamp(500L, 0),
        ),
        VideoPost(
          id = "v_drama_hidden",
          authorId = "a2",
          caption = "Secret #drama episode 9",
          moderationHidden = true,
          createdAt = com.google.firebase.Timestamp(900L, 0),
        ),
        VideoPost(
          id = "v_comm_old",
          authorId = "a3",
          caption = "Creators #community meetup recap",
          createdAt = com.google.firebase.Timestamp(200L, 0),
        ),
        VideoPost(
          id = "v_comm_new",
          authorId = "a4",
          caption = "Weekly collab challenge with the squad!",
          createdAt = com.google.firebase.Timestamp(800L, 0),
        ),
      ),
      paginatedVideos = listOf(
        VideoPost(
          id = "v_drama_paged",
          authorId = "a5",
          caption = "Late night storytime part 2 #drama",
          createdAt = com.google.firebase.Timestamp(700L, 0),
        ),
      ),
    )
    val vm = HomeViewModel(videoRepository = backend, userRepository = backend, currentUserId = "me")
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
    val collectorJob = scope.launch { vm.feedState.collect {} }
    try {
      fun awaitIds(expected: List<String>) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
          org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          val current = (vm.feedState.value as? UiState.Success)?.data?.videos?.map { it.id }
          if (current == expected) return
          Thread.sleep(10L)
        }
        val actual = (vm.feedState.value as? UiState.Success)?.data?.videos?.map { it.id }
        assertEquals(expected, actual)
      }

      // Wait for initial load
      val startDeadline = System.currentTimeMillis() + 5_000L
      while (System.currentTimeMillis() < startDeadline && vm.feedState.value !is UiState.Success) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        Thread.sleep(10L)
      }

      // Community includes unrelated posts too, while relevant community posts are ranked first.
      vm.selectTab(HomeFeedTab.COMMUNITY)
      awaitIds(listOf("v_comm_new", "v_comm_old", "v_unrelated"))

      // Drama also includes all eligible public posts; hidden content never appears.
      vm.selectTab(HomeFeedTab.DRAMA)
      awaitIds(listOf("v_comm_new", "v_unrelated", "v_comm_old"))
      assertTrue("No extra pagination is needed when public videos are already loaded", backend.paginationCalls == 0)
    } finally {
      collectorJob.cancel()
    }
  }

  @Test
  fun `home top bar shows Drama Community Following For You and Search icon`() {
    val backend = RedesignFakeSocialBackend()
    val vm = HomeViewModel(videoRepository = backend, userRepository = backend, currentUserId = "me")
    var searchClicked = false
    var followingListClicked = false

    composeTestRule.setContent {
      VynozaTheme {
        HomeScreen(
          viewModel = vm,
          onNavigateToCreate = {},
          onOpenSearch = { searchClicked = true },
          onOpenFollowingAccounts = { followingListClicked = true },
        )
      }
    }

    composeTestRule.onNodeWithTag("home_tab_drama").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_tab_community").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_tab_following").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_tab_for_you").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_search_button").assertIsDisplayed().performClick()
    assertTrue(searchClicked)

    composeTestRule.onNodeWithTag("home_tab_following").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("home_open_following_list_button").assertIsDisplayed().performClick()
    assertTrue(followingListClicked)
  }

  @Test
  fun `following accounts viewModel resolves real followed edges and excludes blocked users`() = runBlocking {
    val backend = RedesignFakeSocialBackend(
      following = listOf(
        FollowEdge(followerId = "me", targetUserId = "u_maya", targetUsername = "maya"),
        FollowEdge(followerId = "me", targetUserId = "u_blocked", targetUsername = "blocked_one"),
      ),
      blocked = listOf(BlockedAccount(blockedUserId = "u_blocked", blockedUsername = "blocked_one")),
      profiles = mapOf(
        "u_maya" to UserPublicProfile(userId = "u_maya", username = "maya_v", displayName = "Maya Visuals", bio = "Creator")
      ),
    )
    val vm = FollowingAccountsViewModel(userRepository = backend, currentUserId = "me")
    val state = withTimeout(5_000) { vm.state.first { it is UiState.Success } as UiState.Success }
    assertEquals(1, state.data.size)
    assertEquals("u_maya", state.data.single().userId)
    assertEquals("Maya Visuals", state.data.single().displayName)
    assertEquals("maya_v", state.data.single().username)
  }

  @Test
  fun `settings screen keeps top right admin button and toggles video download permission`() = runBlocking {
    val backend = RedesignFakeSocialBackend()
    val prefs = InMemoryVynozaPreferences()
    val profileVm = ProfileViewModel(backend, backend, "me")
    val settingsVm = SettingsViewModel(
      preferencesSource = prefs,
      studioStore = NoOpStudioStore(),
      authService = RedesignFakeAuthService(),
      currentUserId = "me",
      userRepository = backend,
      videoRepository = backend,
    )

    composeTestRule.setContent {
      VynozaTheme {
        SettingsScreen(
          profileViewModel = profileVm,
          settingsViewModel = settingsVm,
          accountEmail = "owner@vynoza.app",
          onBack = {},
          onOpenNotifications = {},
          onSignOut = {},
        )
      }
    }

    composeTestRule.onNodeWithTag("settings_admin_entrance_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_video_download"))
    composeTestRule.onNodeWithTag("settings_item_video_download").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertTrue(prefs.preferencesFlow.first().videoDownloadEnabled)
  }

  @Test
  fun `admin dashboard computes strictly real metrics and gates non-owner access`() = runBlocking {
    val sampleTracks = listOf(
      VynozaLibraryTrack(
        id = "t1", title = "Pulse", artistName = "VYNOZA", genre = "Electronic",
        durationSeconds = 120, fileSizeBytes = 2048, mimeType = "audio/mpeg", sha256 = "aaa",
        streamUrl = "https://cdn.example/1.mp3", cloudinaryPublicId = "vynoza/music/t1",
        published = true, playCount = 12,
      ),
      VynozaLibraryTrack(
        id = "t2", title = "Echo", artistName = "VYNOZA", genre = "Ambient",
        durationSeconds = 60, fileSizeBytes = 1024, mimeType = "audio/mpeg", sha256 = "bbb",
        streamUrl = "https://cdn.example/2.mp3", cloudinaryPublicId = "vynoza/music/t2",
        published = false, playCount = 3,
      ),
    )
    val ownerVm = AdminDashboardViewModel(
      adminRepository = RedesignFakeAdminRepo(
        statusResult = Result.success(
          MusicAdminStatus(isOwner = true, uid = "owner_uid", ownerConfigured = true, cloudinaryConfigured = true)
        ),
        tracksResult = Result.success(sampleTracks),
      )
    )
    val ready = withTimeout(5_000) {
      ownerVm.uiState.first { it is AdminDashboardUiState.Ready } as AdminDashboardUiState.Ready
    }
    assertEquals(2, ready.snapshot.totalTracks)
    assertEquals(1, ready.snapshot.publishedTracks)
    assertEquals(1, ready.snapshot.draftTracks)
    assertEquals(15L, ready.snapshot.totalPlays)
    assertEquals(3072L, ready.snapshot.totalStorageBytes)
    assertEquals(90, ready.snapshot.averageDurationSeconds)

    var openedMusicManager = false
    composeTestRule.setContent {
      VynozaTheme {
        AdminDashboardScreen(
          viewModel = ownerVm,
          onBack = {},
          onOpenMusicManager = { openedMusicManager = true },
        )
      }
    }
    composeTestRule.onNodeWithTag("admin_dashboard_open_music_manager").assertIsDisplayed().performClick()
    assertTrue(openedMusicManager)

    val deniedVm = AdminDashboardViewModel(
      adminRepository = RedesignFakeAdminRepo(
        statusResult = Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.FORBIDDEN,
            httpStatus = 403,
            message = "Access restricted",
          )
        ),
        tracksResult = Result.success(emptyList()),
      )
    )
    val denied = withTimeout(5_000) {
      deniedVm.uiState.first { it is AdminDashboardUiState.AccessDenied }
    }
    assertTrue(denied is AdminDashboardUiState.AccessDenied)
  }
}

private class RedesignFakeSocialBackend(
  videos: List<VideoPost> = emptyList(),
  private val paginatedVideos: List<VideoPost> = emptyList(),
  following: List<FollowEdge> = emptyList(),
  blocked: List<BlockedAccount> = emptyList(),
  profiles: Map<String, UserPublicProfile> = emptyMap(),
) : VynozaUserSource, VynozaVideoSource {
  private val videosFlow = MutableStateFlow(videos)
  private val followingFlow = MutableStateFlow(following)
  private val blockedFlow = MutableStateFlow(blocked)
  private val profilesFlow = MutableStateFlow(profiles)
  private var pageServed = false
  var paginationCalls = 0
    private set

  override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> = flowOf(profilesFlow.value[userId])
  override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> = flowOf(profilesFlow.value.values.toList())
  override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> = flowOf(emptyList())
  override fun observeFollowing(userId: String): Flow<List<FollowEdge>> = followingFlow.asStateFlow()
  override fun observeBlockedUsers(userId: String): Flow<List<BlockedAccount>> = blockedFlow.asStateFlow()
  override fun observeCachedProfiles() = profilesFlow.asStateFlow()
  override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String): Result<Unit> = Result.success(Unit)
  override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile): Result<Unit> = Result.success(Unit)
  override suspend fun unfollowCreator(currentUserId: String, targetUserId: String): Result<Unit> = Result.success(Unit)

  override fun observePublicFeed(): Flow<List<VideoPost>> = videosFlow.asStateFlow()
  override fun observeUserVideos(userId: String): Flow<List<VideoPost>> = flowOf(videosFlow.value.filter { it.authorId == userId })
  override fun observeUserPublicVideos(userId: String, limit: Long): Flow<List<VideoPost>> =
    flowOf(videosFlow.value.filter { it.authorId == userId }.take(limit.toInt()))
  override fun observeLikedVideoIds(userId: String): Flow<Set<String>> = flowOf(emptySet())
  override fun observeSavedVideoIds(userId: String): Flow<List<String>> = flowOf(emptyList())
  override fun observeVideoComments(videoId: String): Flow<List<VideoComment>> = flowOf(emptyList())
  override suspend fun toggleVideoLike(userId: String, videoId: String, expectedCurrentlyLiked: Boolean?, actorUsername: String?): Result<Boolean> =
    Result.success(!(expectedCurrentlyLiked ?: false))
  override suspend fun toggleVideoSave(userId: String, videoId: String, expectedCurrentlySaved: Boolean?): Result<Boolean> =
    Result.success(!(expectedCurrentlySaved ?: false))
  override suspend fun addComment(userId: String, videoId: String, text: String): Result<VideoComment> =
    Result.success(VideoComment(id = "c1", videoId = videoId, authorId = userId, text = text))
  override suspend fun deleteComment(userId: String, videoId: String, commentId: String): Result<Unit> = Result.success(Unit)
  override suspend fun getVideoById(videoId: String): Result<VideoPost?> =
    Result.success(videosFlow.value.firstOrNull { it.id == videoId })
  override suspend fun fetchNextPublicFeedPage(
    excludedVideoIds: Set<String>,
    pageSize: Int,
    rotationSeed: Long,
  ): List<VideoPost> {
    paginationCalls += 1
    if (pageServed) return emptyList()
    pageServed = true
    return paginatedVideos.filterNot { it.id in excludedVideoIds }
  }
}

private class RedesignFakeAdminRepo(
  private val statusResult: Result<MusicAdminStatus>,
  private val tracksResult: Result<List<VynozaLibraryTrack>>,
) : AdminMusicSource {
  override suspend fun checkAdminStatus(): Result<MusicAdminStatus> = statusResult
  override suspend fun inspectPickedAudio(context: Context, uri: Uri): Result<PickedAudioMetadata> = Result.failure(UnsupportedOperationException())
  override suspend fun listAllTracks(): Result<List<VynozaLibraryTrack>> = tracksResult
  override suspend fun uploadAudioFile(context: Context, uri: Uri, publicId: String, mimeType: String, fileName: String, sizeBytes: Long, onProgress: (Float?) -> Unit): VideoUploadResult =
    VideoUploadResult.Error("Not used")
  override suspend fun saveTrackMetadata(input: LibraryTrackSaveInput): Result<VynozaLibraryTrack> = Result.failure(UnsupportedOperationException())
  override suspend fun deleteTrack(trackId: String, cloudinaryPublicId: String): Result<Unit> = Result.success(Unit)
}

private class RedesignFakeAuthService : VynozaAuthService {
  override val currentUser: FirebaseUser? = null
  override val currentUserEmail: String? = "owner@vynoza.app"
  override fun authStateFlow(): Flow<FirebaseUser?> = flowOf(null)
  override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthOperationResult = AuthOperationResult.Success
  override suspend fun createAccountWithEmailAndPassword(email: String, password: String, displayName: String): AuthOperationResult = AuthOperationResult.Success
  override suspend fun sendPasswordResetEmail(email: String): AuthOperationResult = AuthOperationResult.Success
  override fun signOut() {}
}

private class NoOpStudioStore : CreateStudioLocalStore {
  override fun observeDrafts(): Flow<List<CreateStudioDraft>> = flowOf(emptyList())
  override suspend fun getDraft(draftId: String): CreateStudioDraft? = null
  override suspend fun saveDraft(draft: CreateStudioDraft): Result<CreateStudioDraft> = Result.success(draft)
  override suspend fun deleteDraft(draftId: String): Result<Unit> = Result.success(Unit)
  override fun observeFavorites(): Flow<List<MusicTrack>> = flowOf(emptyList())
  override fun observeFavoriteIds(): Flow<Set<String>> = flowOf(emptySet())
  override suspend fun toggleFavorite(track: MusicTrack): Result<Boolean> = Result.success(true)
  override fun observeRecentlyPlayed(): Flow<List<MusicTrack>> = flowOf(emptyList())
  override suspend fun recordRecentlyPlayed(track: MusicTrack, maxItems: Int): Result<Unit> = Result.success(Unit)
  override suspend fun clearRecentlyPlayed(): Result<Unit> = Result.success(Unit)
}
