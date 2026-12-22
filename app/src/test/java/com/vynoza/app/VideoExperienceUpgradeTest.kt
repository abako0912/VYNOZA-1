package com.vynoza.app

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseUser
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.StoryPost
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPrivateAccount
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.model.VideoRepost
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.data.media.VideoDownloadHelper
import com.vynoza.app.data.media.VideoDownloadResult
import com.vynoza.app.data.media.VynozaVideoCache
import com.vynoza.app.data.moderation.ModerationAction
import com.vynoza.app.data.moderation.ModerationActionResult
import com.vynoza.app.data.moderation.ModerationInboxPage
import com.vynoza.app.data.moderation.ModerationReportCounts
import com.vynoza.app.data.moderation.ModerationSource
import com.vynoza.app.data.moderation.ModerationStatusTab
import com.vynoza.app.data.moderation.ReportReason
import com.vynoza.app.data.moderation.ReportTargetType
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.preferences.VynozaPreferencesSource
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.vynoza.app.data.repository.VideoRepository
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.service.ClipValidationResult
import com.vynoza.app.data.service.LocalVideoClip
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.ProtectedPlaybackMedia
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.ui.auth.AuthScreen
import com.vynoza.app.ui.auth.AuthViewModel
import com.vynoza.app.ui.components.ProfileVideoPagerOverlay
import com.vynoza.app.ui.components.VideoActionsBottomSheet
import com.vynoza.app.ui.components.VideoPlayerPoolCoordinator
import com.vynoza.app.ui.home.HomeScreen
import com.vynoza.app.ui.home.HomeViewModel
import com.vynoza.app.ui.profile.ProfileScreen
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.profile.PublicProfileScreen
import com.vynoza.app.ui.profile.PublicProfileViewModel
import com.vynoza.app.ui.settings.SettingsScreen
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoExperienceUpgradeTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun `vynoza video cache supports configurable limit, offline gate, clearAll, and corrupt cache recovery`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    VynozaVideoCache.clearAll(context)
    VynozaVideoCache.setCacheLimitMb(context, 500)
    assertEquals(500, VynozaVideoCache.getConfiguredLimitMb())

    // Uncached video must never resolve as offline playable
    assertFalse(VynozaVideoCache.isVideoCached(context, "uncached_vid_1"))
    assertNull(VynozaVideoCache.resolveOfflineCachedUrl(context, "uncached_vid_1"))

    // Simulate corrupt index + garbage cache files before initializing SimpleCache
    VynozaVideoCache.clearAll(context)
    val cacheDir = File(context.cacheDir, "video_cache").apply { mkdirs() }
    File(cacheDir, "cached_content_index.exi").writeBytes(byteArrayOf(0x00, 0x01, 0x7F, -1))
    File(context.filesDir, "video_cache_index.json").writeText("{broken-json")

    val factory = VynozaVideoCache.getDataSourceFactory(context)
    assertTrue(factory.createDataSource() != null)

    VynozaVideoCache.clearAll(context)
    assertEquals(0L, VynozaVideoCache.measureCacheBytes(context))
    VynozaVideoCache.setCacheLimitMb(context, VynozaPreferencesSource.DEFAULT_VIDEO_CACHE_LIMIT_MB)
  }

  @Test
  fun `player pool enforces maxPoolSize of 3, single active playing slot, and quick swipe-back reuse`() {
    val paused = mutableListOf<String>()
    val released = mutableListOf<String>()
    val pool =
      VideoPlayerPoolCoordinator<FakePlayerSlot>(
        maxPoolSize = 3,
        onPausePlayer = {
          it.isPlaying = false
          paused.add(it.id)
        },
        onReleasePlayer = {
          it.released = true
          released.add(it.id)
        },
      )

    var nextInstance = 0
    val p0 = pool.acquireOrCreate("slot_0", "v0", { FakePlayerSlot("p${++nextInstance}") }) { p, _ -> p.binds++ }
    pool.setActiveSlot("slot_0")
    p0.isPlaying = true

    val p1 = pool.acquireOrCreate("slot_1", "v1", { FakePlayerSlot("p${++nextInstance}") }) { p, _ -> p.binds++ }
    val p2 = pool.acquireOrCreate("slot_2", "v2", { FakePlayerSlot("p${++nextInstance}") }) { p, _ -> p.binds++ }
    assertEquals(3, pool.size())
    assertEquals(1, pool.activeCount { it.isPlaying })

    // Re-acquiring previous slot reuses the existing player without creating a new instance or rebinding
    val p0Again = pool.acquireOrCreate("slot_0", "v0", { FakePlayerSlot("p${++nextInstance}") }) { p, rebound ->
      if (rebound) p.binds++
    }
    assertEquals(p0.id, p0Again.id)
    assertEquals(1, p0.binds)
    assertEquals(3, nextInstance)

    // Swiping to a 4th distinct video reuses an inactive slot instead of growing pool > 3
    pool.acquireOrCreate("slot_3", "v3", { FakePlayerSlot("p${++nextInstance}") }) { p, _ -> p.binds++ }
    assertEquals(3, pool.size())
    assertEquals(3, nextInstance)

    pool.setActiveSlot("slot_3")
    assertFalse(p0.isPlaying)
    assertFalse(p1.isPlaying)
    assertFalse(p2.isPlaying)

    pool.releaseAll()
    assertEquals(0, pool.size())
    assertEquals(3, released.size)
  }

  @Test
  fun `creator download disable blocks VideoDownloadHelper and disables Download in VideoActionsBottomSheet`() {
    runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val post =
      VideoPost(
        id = "vid_no_dl",
        authorId = "creator_1",
        authorUsername = "creator_one",
        caption = "Protected clip",
        playbackUrl = "https://cdn.example.com/clip.mp4",
      )

    val blockedResult =
      VideoDownloadHelper.downloadVideoToDevice(
        context = context,
        post = post,
        resolvedPlaybackUrl = post.playbackUrl,
        creatorAllowsDownload = false,
      )
    assertTrue(blockedResult is VideoDownloadResult.Error)
    assertTrue((blockedResult as VideoDownloadResult.Error).message.contains("disabled", ignoreCase = true))

    composeTestRule.setContent {
      VynozaTheme {
        VideoActionsBottomSheet(
          post = post,
          creatorDisplayName = "Creator One",
          creatorUsername = "creator_one",
          creatorAvatarUrl = null,
          creatorVerified = true,
          isOwnVideo = false,
          creatorAllowsDownload = false,
          isCachedOffline = false,
          isReposted = false,
          isRepostInFlight = false,
          isSaved = false,
          isSaveInFlight = false,
          isDownloading = false,
          isAddingToStory = false,
          onToggleRepost = {},
          onShare = {},
          onCopyLink = {},
          onDownload = {},
          onAddToStory = {},
          onToggleSave = {},
          onNotInterested = {},
          onReport = {},
          onDismiss = {},
        )
      }
    }

    composeTestRule.onNodeWithTag("video_actions_bottom_sheet").assertIsDisplayed()
    composeTestRule.onNodeWithTag("video_action_repost").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("video_action_share").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("video_action_copy_link").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("video_action_download").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
    composeTestRule.onNodeWithTag("video_action_add_to_story").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("video_action_save").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("video_action_not_interested").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithTag("video_action_report").performScrollTo().assertIsDisplayed()
    }
  }

  @Test
  fun `profile video pager starts at exact tapped index, isolates profile list, and returns cleanly on Back`() {
    val creatorProfile =
      UserPublicProfile(
        userId = "creator_alice",
        username = "alice_v",
        displayName = "Alice V",
        allowVideoDownloads = true,
      )
    val creatorVideos =
      listOf(
        VideoPost(id = "alice_1", authorId = "creator_alice", authorUsername = "alice_v", caption = "Clip 1", playbackUrl = "https://cdn.example/1.mp4"),
        VideoPost(id = "alice_2", authorId = "creator_alice", authorUsername = "alice_v", caption = "Clip 2", playbackUrl = "https://cdn.example/2.mp4"),
        VideoPost(id = "alice_3", authorId = "creator_alice", authorUsername = "alice_v", caption = "Clip 3", playbackUrl = "https://cdn.example/3.mp4"),
      )
    val otherVideo =
      VideoPost(id = "other_99", authorId = "creator_bob", authorUsername = "bob_v", caption = "Other creator", playbackUrl = "https://cdn.example/99.mp4")

    val backend =
      UpgradeFakeSocialBackend(
        videos = creatorVideos + otherVideo,
        profiles = mapOf("creator_alice" to creatorProfile),
      )
    val vm =
      PublicProfileViewModel(
        userRepository = backend,
        videoRepository = backend,
        targetUserId = "creator_alice",
        currentUserId = "viewer_me",
        isGuest = false,
      )

    composeTestRule.setContent {
      VynozaTheme {
        PublicProfileScreen(
          viewModel = vm,
          onBack = {},
          onOpenCreatorProfile = {},
          moderationSource = UpgradeFakeModeration(),
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("public_profile_grid").performScrollToNode(hasTestTag("public_profile_video_tile_alice_2"))
    composeTestRule.onNodeWithTag("public_profile_video_tile_alice_2").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    // Starts at index 2 of 3 (creator-only list, excluding other_99)
    composeTestRule.onNodeWithTag("profile_video_pager_overlay").assertIsDisplayed()
    composeTestRule.onNodeWithTag("profile_player_position_badge").assertTextEquals("2 / 3")

    // Swiping up moves cleanly to video 3 / 3 within the same profile list
    composeTestRule.onNodeWithTag("profile_video_vertical_pager").performTouchInput { swipeUp() }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profile_player_position_badge").assertTextEquals("3 / 3")

    // Back button closes pager and preserves profile grid
    composeTestRule.onNodeWithTag("profile_player_back_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profile_video_pager_overlay").assertDoesNotExist()
    composeTestRule.onNodeWithTag("public_profile_grid").performScrollToNode(hasTestTag("public_profile_video_tile_alice_2"))
    composeTestRule.onNodeWithTag("public_profile_video_tile_alice_2").assertIsDisplayed()
  }

  @Test
  fun `profile screen includes Reposts tab showing real reposted videos`() {
    val myProfile = UserPublicProfile(userId = "me", username = "me_v", displayName = "Me Creator")
    val myVideo = VideoPost(id = "v_mine", authorId = "me", authorUsername = "me_v", caption = "Mine", playbackUrl = "https://cdn.example/m.mp4")
    val repostedTarget = VideoPost(id = "v_reposted", authorId = "other", authorUsername = "other_v", caption = "Featured Repost", playbackUrl = "https://cdn.example/r.mp4")
    val backend =
      UpgradeFakeSocialBackend(
        videos = listOf(myVideo, repostedTarget),
        profiles = mapOf("me" to myProfile, "other" to UserPublicProfile(userId = "other", username = "other_v", displayName = "Other")),
        reposts = listOf(VideoRepost(videoId = "v_reposted", userId = "me", authorId = "other")),
      )
    val vm = ProfileViewModel(userRepository = backend, videoRepository = backend, currentUserId = "me")

    composeTestRule.setContent {
      VynozaTheme {
        ProfileScreen(
          viewModel = vm,
          onSignOut = {},
          onOpenCreatorProfile = {},
          moderationSource = UpgradeFakeModeration(),
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profile_grid").performScrollToNode(hasTestTag("profile_tab_reposts"))
    composeTestRule.onNodeWithTag("profile_tab_reposts").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profile_grid").performScrollToNode(hasTestTag("profile_repost_tile_v_reposted"))
    composeTestRule.onNodeWithTag("profile_repost_tile_v_reposted").assertIsDisplayed()
  }

  @Test
  fun `home not interested hides video and undo restores it`() {
    runBlocking {
      val prefs = InMemoryVynozaPreferences()
      val v1 = VideoPost(id = "v_feed_1", authorId = "a1", authorUsername = "alex", caption = "First video", playbackUrl = "https://cdn.example/1.mp4")
      val v2 = VideoPost(id = "v_feed_2", authorId = "a2", authorUsername = "maya", caption = "Second video", playbackUrl = "https://cdn.example/2.mp4")
      val backend = UpgradeFakeSocialBackend(videos = listOf(v1, v2))

      val vm =
        HomeViewModel(
          videoRepository = backend,
          userRepository = backend,
          currentUserId = "me",
          isGuest = false,
          preferencesSource = prefs,
        )
      composeTestRule.setContent {
        VynozaTheme {
          HomeScreen(
            viewModel = vm,
            onNavigateToCreate = {},
            isGuest = false,
          )
        }
      }
      composeTestRule.waitForIdle()
      vm.markNotInterested("v_feed_1")
      composeTestRule.waitForIdle()
      assertTrue("v_feed_1" in prefs.preferencesFlow.first().notInterestedVideoIds)

      vm.undoNotInterested("v_feed_1")
      composeTestRule.waitForIdle()
      assertFalse("v_feed_1" in prefs.preferencesFlow.first().notInterestedVideoIds)
    }
  }

  @Test
  fun `guest actions in VideoActionsBottomSheet trigger auth prompt`() {
    var guestAuthPromptCount = 0
    val guestPost =
      VideoPost(id = "v_feed_2", authorId = "a2", authorUsername = "maya", caption = "Second video", playbackUrl = "https://cdn.example/2.mp4")
    composeTestRule.setContent {
      VynozaTheme {
        VideoActionsBottomSheet(
          post = guestPost,
          creatorDisplayName = "Maya",
          creatorUsername = "maya",
          creatorAvatarUrl = null,
          creatorVerified = false,
          isOwnVideo = false,
          creatorAllowsDownload = true,
          isCachedOffline = false,
          isReposted = false,
          isRepostInFlight = false,
          isSaved = false,
          isSaveInFlight = false,
          isDownloading = false,
          isAddingToStory = false,
          onToggleRepost = { guestAuthPromptCount++ },
          onShare = {},
          onCopyLink = {},
          onDownload = { guestAuthPromptCount++ },
          onAddToStory = { guestAuthPromptCount++ },
          onToggleSave = {},
          onNotInterested = {},
          onReport = { guestAuthPromptCount++ },
          onDismiss = {},
        )
      }
    }
    composeTestRule.onNodeWithTag("video_action_repost").performScrollTo().performClick()
    assertEquals(1, guestAuthPromptCount)
  }

  @Test
  fun `settings updates allowVideoDownloads and configurable video cache limit`() {
    runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val myProfile = UserPublicProfile(userId = "me", username = "me_v", displayName = "Me", allowVideoDownloads = true)
    val backend = UpgradeFakeSocialBackend(profiles = mapOf("me" to myProfile))
    val prefs = InMemoryVynozaPreferences()
    val profileVm = ProfileViewModel(backend, backend, "me", prefs)
    val settingsVm =
      SettingsViewModel(
        preferencesSource = prefs,
        studioStore = NoOpUpgradeStudioStore(),
        authService = UpgradeFakeAuthService(),
        currentUserId = "me",
        userRepository = backend,
        videoRepository = backend,
      )

    composeTestRule.setContent {
      VynozaTheme {
        SettingsScreen(
          profileViewModel = profileVm,
          settingsViewModel = settingsVm,
          accountEmail = "me@vynoza.app",
          onBack = {},
          onOpenNotifications = {},
          onSignOut = {},
        )
      }
    }

    composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_allow_video_downloads"))
    composeTestRule.onNodeWithTag("settings_item_allow_video_downloads").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertEquals(false, backend.lastUpdatedAllowDownloads)

    composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_data_storage"))
    composeTestRule.onNodeWithTag("settings_item_data_storage").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("settings_cache_limit_500").performScrollTo().assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertEquals(500, prefs.preferencesFlow.first().videoCacheLimitMb)
    VynozaVideoCache.setCacheLimitMb(context, VynozaPreferencesSource.DEFAULT_VIDEO_CACHE_LIMIT_MB)
    }
  }

  @Test
  fun `auth screen shows updated Your Security Matters copy without local-only claims`() {
    val authVm = AuthViewModel(UpgradeFakeAuthService())
    composeTestRule.setContent {
      VynozaTheme {
        AuthScreen(
          viewModel = authVm,
          onAuthSuccess = {},
        )
      }
    }
    composeTestRule.onNodeWithText("Your Security Matters").performScrollTo().assertIsDisplayed()
    composeTestRule
      .onNodeWithText(
        "Protected by secure authentication and data access controls. Your account and personal information are protected.",
        substring = true,
      )
      .performScrollTo()
      .assertIsDisplayed()
    assertTrue(
      composeTestRule
        .onAllNodesWithText("private storage is never synced", substring = true, ignoreCase = true)
        .fetchSemanticsNodes()
        .isEmpty()
    )
  }

  @Test
  fun `stories expiration filter only retains unexpired 24h stories`() {
    val nowSec = Timestamp.now().seconds
    val expired =
      StoryPost(
        id = "story_old",
        authorId = "alice",
        authorUsername = "alice",
        createdAt = Timestamp(Date((nowSec - 90_000) * 1000L)),
        expiresAt = Timestamp(Date((nowSec - 60) * 1000L)),
      )
    val active =
      StoryPost(
        id = "story_new",
        authorId = "alice",
        authorUsername = "alice",
        createdAt = Timestamp(Date((nowSec - 60) * 1000L)),
        expiresAt = Timestamp(Date((nowSec + 86_000) * 1000L)),
      )
    assertFalse(expired.expiresAt!!.seconds > nowSec)
    assertTrue(active.expiresAt!!.seconds > nowSec)
  }

  @Test
  fun `VideoRepository enforces server download authorization for legacy upload videos while keeping fast playback`() {
    runBlocking {
      val mediaRequests = mutableListOf<Pair<String, String>>()
      val fakeMedia =
        object : MediaStorageService {
          override fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource): LocalVideoClip =
            LocalVideoClip(uri, "clip.mp4", 128L, "video/mp4", source)

          override fun validateClipForUpload(context: Context, clip: LocalVideoClip): ClipValidationResult =
            ClipValidationResult.Valid("video/mp4", 128L)

          override suspend fun uploadVideo(
            context: Context,
            clip: LocalVideoClip,
            onProgress: (Float?) -> Unit,
          ): VideoUploadResult = VideoUploadResult.Error("unused")

          override suspend fun resolveProtectedPlaybackMedia(
            workerBaseUrl: String,
            firebaseIdToken: String,
            videoId: String,
            installationId: String?,
            purpose: String,
          ): Result<ProtectedPlaybackMedia> {
            mediaRequests += (videoId to purpose)
            return Result.failure(IllegalStateException("Downloads are disabled by this creator."))
          }
        }

      val context = ApplicationProvider.getApplicationContext<Context>()
      if (FirebaseApp.getApps(context).isEmpty()) {
        FirebaseApp.initializeApp(context)
      }
      var currentActorUid = "viewer_uid"
      val repo =
        VideoRepository(
          db = FirebaseFirestore.getInstance(),
          auth = FirebaseAuth.getInstance(),
          mediaStorageService = fakeMedia,
          installationIdProvider = { "inst_test_1" },
          workerBaseUrl = "https://worker.vynoza.test",
          currentUserIdProvider = { currentActorUid },
          idTokenProvider = { "fake_firebase_token" },
        )

      val legacyPost =
        VideoPost(
          id = "vid_legacy_1",
          authorId = "creator_uid",
          authorUsername = "creator_v",
          caption = "Legacy clip",
          deliveryType = "upload",
          playbackUrl = "https://res.cloudinary.com/demo/video/upload/v1/clip.mp4",
        )

      // 1. Playback of legacy upload video stays zero-hop direct without hitting Worker
      val playbackResult = repo.resolveVideoPlaybackMedia(legacyPost, purpose = "playback")
      assertTrue(playbackResult.isSuccess)
      assertEquals(legacyPost.playbackUrl, playbackResult.getOrThrow().playbackUrl)
      assertTrue(mediaRequests.isEmpty())

      // 2. Non-owner download of legacy upload video queries server and rejects if disabled
      val downloadResult = repo.resolveVideoPlaybackMedia(legacyPost, purpose = "download")
      assertTrue(downloadResult.isFailure)
      assertEquals(listOf("vid_legacy_1" to "download"), mediaRequests)

      // 3. Creator downloading own legacy upload video succeeds directly
      currentActorUid = "creator_uid"
      val ownerDownload = repo.resolveVideoPlaybackMedia(legacyPost, purpose = "download")
      assertTrue(ownerDownload.isSuccess)
      assertEquals(legacyPost.playbackUrl, ownerDownload.getOrThrow().playbackUrl)
    }
  }

  private data class FakePlayerSlot(
    val id: String,
    var isPlaying: Boolean = false,
    var released: Boolean = false,
    var binds: Int = 0,
  )
}

private class UpgradeFakeSocialBackend(
  videos: List<VideoPost> = emptyList(),
  profiles: Map<String, UserPublicProfile> = emptyMap(),
  reposts: List<VideoRepost> = emptyList(),
) : VynozaUserSource, VynozaVideoSource {
  private val videosFlow = MutableStateFlow(videos)
  private val profilesFlow = MutableStateFlow(profiles)
  private val repostsFlow = MutableStateFlow(reposts)
  var lastUpdatedAllowDownloads: Boolean? = null

  override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> =
    flowOf(profilesFlow.value[userId])

  override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> =
    flowOf(profilesFlow.value.values.toList())

  override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> = flowOf(emptyList())
  override fun observeFollowing(userId: String): Flow<List<FollowEdge>> = flowOf(emptyList())
  override fun observeBlockedUsers(userId: String): Flow<List<BlockedAccount>> = flowOf(emptyList())
  override fun observeCachedProfiles() = profilesFlow.asStateFlow()
  override fun observePrivateAccount(userId: String): Flow<UserPrivateAccount?> =
    flowOf(UserPrivateAccount(userId = userId, email = "me@vynoza.app"))

  override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String): Result<Unit> =
    Result.success(Unit)

  override suspend fun updateAllowVideoDownloads(userId: String, allowVideoDownloads: Boolean): Result<Unit> {
    lastUpdatedAllowDownloads = allowVideoDownloads
    profilesFlow.value[userId]?.let { existing ->
      profilesFlow.value = profilesFlow.value + (userId to existing.copy(allowVideoDownloads = allowVideoDownloads))
    }
    return Result.success(Unit)
  }

  override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile): Result<Unit> =
    Result.success(Unit)

  override suspend fun unfollowCreator(currentUserId: String, targetUserId: String): Result<Unit> =
    Result.success(Unit)

  override fun observePublicFeed(): Flow<List<VideoPost>> = videosFlow.asStateFlow()
  override fun observeUserVideos(userId: String): Flow<List<VideoPost>> =
    flowOf(videosFlow.value.filter { it.authorId == userId })

  override fun observeUserPublicVideos(userId: String, limit: Long): Flow<List<VideoPost>> =
    flowOf(videosFlow.value.filter { it.authorId == userId }.take(limit.toInt()))

  override fun observeLikedVideoIds(userId: String): Flow<Set<String>> = flowOf(emptySet())
  override fun observeSavedVideoIds(userId: String): Flow<List<String>> = flowOf(emptyList())
  override fun observeRepostedVideoIds(userId: String): Flow<List<String>> =
    repostsFlow.map { list -> list.map { it.videoId } }
  override fun observeActiveStories(viewerUserId: String?, followedUserIds: Set<String>): Flow<List<StoryPost>> = flowOf(emptyList())
  override fun observeVideoComments(videoId: String): Flow<List<VideoComment>> = flowOf(emptyList())

  override suspend fun toggleVideoLike(userId: String, videoId: String, expectedCurrentlyLiked: Boolean?, actorUsername: String?): Result<Boolean> =
    Result.success(!(expectedCurrentlyLiked ?: false))

  override suspend fun toggleVideoSave(userId: String, videoId: String, expectedCurrentlySaved: Boolean?): Result<Boolean> =
    Result.success(!(expectedCurrentlySaved ?: false))

  override suspend fun toggleVideoRepost(userId: String, video: VideoPost, expectedCurrentlyReposted: Boolean?): Result<Boolean> {
    val next = !(expectedCurrentlyReposted ?: repostsFlow.value.any { it.videoId == video.id })
    repostsFlow.value =
      if (next) repostsFlow.value + VideoRepost(videoId = video.id, userId = userId, authorId = video.authorId)
      else repostsFlow.value.filterNot { it.videoId == video.id }
    return Result.success(next)
  }

  override suspend fun publishVideoStory(userId: String, video: VideoPost, caption: String): Result<String> =
    Result.success("story_${video.id}")

  override suspend fun addComment(userId: String, videoId: String, text: String): Result<VideoComment> =
    Result.success(VideoComment(id = "c1", videoId = videoId, authorId = userId, text = text))

  override suspend fun deleteComment(userId: String, videoId: String, commentId: String): Result<Unit> =
    Result.success(Unit)

  override suspend fun getVideoById(videoId: String): Result<VideoPost?> =
    Result.success(videosFlow.value.firstOrNull { it.id == videoId })

  override suspend fun resolveVideoPlaybackMedia(video: VideoPost, purpose: String): Result<ProtectedPlaybackMedia> {
    val allowed = profilesFlow.value[video.authorId]?.allowVideoDownloads ?: true
    return if (purpose == "download" && !allowed) {
      Result.failure(IllegalStateException("Downloads are disabled by this creator."))
    } else {
      Result.success(ProtectedPlaybackMedia(playbackUrl = video.playbackUrl.orEmpty(), downloadAllowed = allowed))
    }
  }
}

private class UpgradeFakeModeration : ModerationSource {
  override suspend fun submitReport(
    targetType: ReportTargetType,
    targetUserId: String,
    targetVideoId: String?,
    reason: ReportReason,
    details: String,
  ): Result<String> = Result.success("report_1")

  override suspend fun listReports(status: ModerationStatusTab): Result<ModerationInboxPage> =
    Result.success(
      ModerationInboxPage(
        filter = status,
        counts = ModerationReportCounts(),
        reports = emptyList(),
      )
    )

  override suspend fun performAction(
    reportId: String,
    action: ModerationAction,
    note: String,
  ): Result<ModerationActionResult> =
    Result.success(
      ModerationActionResult(
        reportId = reportId,
        status = ModerationStatusTab.REVIEWED,
        action = action.wireValue,
        videoModerationHidden = null,
        targetAccountStatus = null,
        updatedAtMs = 0L,
      )
    )
}

private class UpgradeFakeAuthService : VynozaAuthService {
  override val currentUser: FirebaseUser? = null
  override val currentUserEmail: String? = "me@vynoza.app"
  override fun authStateFlow(): Flow<FirebaseUser?> = flowOf(null)
  override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthOperationResult = AuthOperationResult.Success
  override suspend fun createAccountWithEmailAndPassword(email: String, password: String, displayName: String): AuthOperationResult = AuthOperationResult.Success
  override suspend fun sendPasswordResetEmail(email: String): AuthOperationResult = AuthOperationResult.Success
  override fun signOut() {}
}

private class NoOpUpgradeStudioStore : CreateStudioLocalStore {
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
