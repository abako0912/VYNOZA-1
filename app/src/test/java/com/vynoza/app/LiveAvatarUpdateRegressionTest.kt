package com.vynoza.app

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.memory.MemoryCache
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.firestore.FirebaseFirestore
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPrivateAccount
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.data.preferences.AccountCacheCleaner
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.service.ClipValidationResult
import com.vynoza.app.data.service.ImageUploadResult
import com.vynoza.app.data.service.LocalVideoClip
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.push.PushDispatchClient
import com.vynoza.app.ui.components.CommentsBottomSheet
import com.vynoza.app.ui.components.VynozaAvatarUrlSemanticsKey
import com.vynoza.app.ui.discover.DiscoverScreen
import com.vynoza.app.ui.discover.DiscoverViewModel
import com.vynoza.app.ui.home.HomeScreen
import com.vynoza.app.ui.home.HomeViewModel
import com.vynoza.app.ui.profile.ProfileScreen
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.profile.PublicProfileScreen
import com.vynoza.app.ui.profile.PublicProfileViewModel
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveAvatarUpdateRegressionTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `old comments render live author avatars with deduplicated prefetch and clear on removal`() {
    val staleBobAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/bob_old.jpg"
    val latestBobAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v2/bob_latest.jpg"
    val v3BobAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v3/bob_v3.jpg"
    val staleCarolAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/carol_old.jpg"
    val latestCarolAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v2/carol_latest.jpg"

    val bobProfile =
      UserPublicProfile(
        id = "user_bob",
        userId = "user_bob",
        username = "bob_v",
        displayName = "Bob",
        avatarUrl = latestBobAvatar,
      )
    val carolProfile =
      UserPublicProfile(
        id = "user_carol",
        userId = "user_carol",
        username = "carol_c",
        displayName = "Carol",
        avatarUrl = latestCarolAvatar,
      )

    val userRepo =
      LiveAvatarFakeUserRepository(
        remoteProfiles = mutableMapOf("user_bob" to bobProfile, "user_carol" to carolProfile)
      )
    val oldComments =
      listOf(
        VideoComment(
          id = "c1",
          videoId = "vid_1",
          authorId = "user_bob",
          authorUsername = "bob_v",
          authorDisplayName = "Bob",
          authorAvatarUrl = staleBobAvatar,
          text = "First old comment",
          createdAt = Timestamp(100, 0),
        ),
        VideoComment(
          id = "c2",
          videoId = "vid_1",
          authorId = "user_bob",
          authorUsername = "bob_v",
          authorDisplayName = "Bob",
          authorAvatarUrl = staleBobAvatar,
          text = "Second old comment",
          createdAt = Timestamp(110, 0),
        ),
        VideoComment(
          id = "c3",
          videoId = "vid_1",
          authorId = "user_bob",
          authorUsername = "bob_v",
          authorDisplayName = "Bob",
          authorAvatarUrl = null,
          text = "Third old comment",
          createdAt = Timestamp(120, 0),
        ),
        VideoComment(
          id = "c4",
          videoId = "vid_1",
          authorId = "user_carol",
          authorUsername = "carol_c",
          authorDisplayName = "Carol",
          authorAvatarUrl = staleCarolAvatar,
          text = "Carol old comment",
          createdAt = Timestamp(130, 0),
        ),
        VideoComment(
          id = "c5",
          videoId = "vid_1",
          authorId = "user_carol",
          authorUsername = "carol_c",
          authorDisplayName = "Carol",
          authorAvatarUrl = staleCarolAvatar,
          text = "Carol reply",
          createdAt = Timestamp(140, 0),
        ),
      )
    val videoRepo = LiveAvatarFakeVideoRepository(commentsByVideo = mapOf("vid_1" to oldComments))
    val delegateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    try {
      val delegate =
        com.vynoza.app.ui.components.VideoCommentsDelegate(
          scope = delegateScope,
          videoRepository = videoRepo,
          currentUserId = "user_alice",
          userRepository = userRepo,
        )
      delegate.openComments("vid_1")

      composeTestRule.setContent {
        VynozaTheme {
          val state by delegate.uiState.collectAsStateWithLifecycle()
          CommentsBottomSheet(
            videoCommentsCount = 5L,
            currentUserId = "user_alice",
            state = state,
            onDismiss = {},
            onRetryLoad = delegate::retryLoad,
            onDraftChanged = {},
            onSubmitComment = {},
            onDeleteComment = {},
            onClearError = {},
          )
        }
      }

      composeTestRule.waitUntil(timeoutMillis = 3_000L) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val state = delegate.uiState.value
        state.authorProfiles["user_bob"]?.avatarUrl == latestBobAvatar &&
          state.authorProfiles["user_carol"]?.avatarUrl == latestCarolAvatar
      }

      // 5 comments by 2 distinct authors must issue 1 deduplicated batch prefetch call, not 5 calls.
      assertEquals(1, userRepo.prefetchCalls.size)
      assertEquals(setOf("user_bob", "user_carol"), userRepo.prefetchCalls.single().first)

      assertEquals(latestBobAvatar, avatarUrlOnTag("comment_avatar_c1"))
      assertEquals(latestBobAvatar, avatarUrlOnTag("comment_avatar_c2"))
      assertEquals(latestBobAvatar, avatarUrlOnTag("comment_avatar_c3"))
      composeTestRule.onNodeWithTag("comments_list").performScrollToNode(hasTestTag("comment_item_c4"))
      assertEquals(latestCarolAvatar, avatarUrlOnTag("comment_avatar_c4"))

      // Other user updates avatar again while comments are visible -> immediate live update.
      userRepo.pushRemoteProfileUpdate(bobProfile.copy(avatarUrl = v3BobAvatar))
      composeTestRule.onNodeWithTag("comments_list").performScrollToNode(hasTestTag("comment_item_c1"))
      composeTestRule.waitUntil(timeoutMillis = 3_000L) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        avatarUrlOnTag("comment_avatar_c1") == v3BobAvatar
      }
      assertEquals(v3BobAvatar, avatarUrlOnTag("comment_avatar_c2"))

      // Removing avatar clears old URL back to null instead of reverting to stale comment snapshot.
      userRepo.pushRemoteProfileUpdate(bobProfile.copy(avatarUrl = null))
      composeTestRule.waitUntil(timeoutMillis = 3_000L) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        avatarUrlOnTag("comment_avatar_c1") == null
      }
    } finally {
      delegateScope.cancel()
    }
  }

  @Test
  fun `uploading new avatar updates Coil cache, Home, Discover, and Profile existing videos immediately`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val aliceOldAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/alice_old.jpg"
    val aliceNewAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v2/alice_new.jpg"
    val bobOldAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/bob_old.jpg"
    val bobNewAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v2/bob_new.jpg"

    // Pre-seed Coil memory cache with the old avatar URL and an unrelated URL to prove targeted eviction.
    val imageLoader = Coil.imageLoader(context)
    val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    val oldKey = MemoryCache.Key(aliceOldAvatar)
    val keepKey = MemoryCache.Key(bobNewAvatar)
    imageLoader.memoryCache?.set(oldKey, MemoryCache.Value(bitmap))
    imageLoader.memoryCache?.set(keepKey, MemoryCache.Value(bitmap))
    assertTrue(imageLoader.memoryCache?.get(oldKey) != null)

    val aliceProfile =
      UserPublicProfile(
        id = "user_alice",
        userId = "user_alice",
        username = "alice",
        displayName = "Alice",
        avatarUrl = aliceOldAvatar,
      )
    val bobProfile =
      UserPublicProfile(
        id = "user_bob",
        userId = "user_bob",
        username = "bob_v",
        displayName = "Bob",
        avatarUrl = bobOldAvatar,
      )

    val userRepo =
      LiveAvatarFakeUserRepository(
        remoteProfiles = mutableMapOf("user_alice" to aliceProfile, "user_bob" to bobProfile),
        discoverCreators = listOf(bobProfile),
        currentUserProfile = aliceProfile,
      )
    val aliceVideo =
      VideoPost(
        id = "vid_alice",
        authorId = "user_alice",
        authorUsername = "alice",
        caption = "Alice existing clip",
        playbackUrl = "",
      )
    val bobVideo =
      VideoPost(
        id = "vid_bob",
        authorId = "user_bob",
        authorUsername = "bob_v",
        caption = "Bob existing clip",
        playbackUrl = "",
      )
    val videoRepo =
      LiveAvatarFakeVideoRepository(
        publicVideos = listOf(aliceVideo, bobVideo),
        userVideos = mapOf("user_alice" to listOf(aliceVideo), "user_bob" to listOf(bobVideo)),
        savedVideoIds = mapOf("user_alice" to listOf("vid_bob")),
      )

    val storageService = FixedSuccessImageStorageService(aliceNewAvatar)
    val settingsVm =
      SettingsViewModel(
        preferencesSource = InMemoryVynozaPreferences(),
        studioStore = FakeStudioStore(),
        authService = FakeAuthService(),
        currentUserId = "user_alice",
        userRepository = userRepo,
        mediaStorageService = storageService,
      )
    val homeVm = HomeViewModel(videoRepo, userRepo, "user_alice")
    val discoverVm = DiscoverViewModel(userRepo, videoRepo, "user_alice")
    val profileVm = ProfileViewModel(userRepo, videoRepo, "user_alice")

    var activeTab by mutableStateOf("home")
    composeTestRule.setContent {
      VynozaTheme {
        // Keep all three WhileSubscribed StateFlows active across tab switches just like VynozaNavigation.
        val unusedHome by homeVm.feedState.collectAsStateWithLifecycle()
        val unusedDiscover by discoverVm.discoverState.collectAsStateWithLifecycle()
        val unusedProfile by profileVm.profileState.collectAsStateWithLifecycle()
        check(unusedHome == homeVm.feedState.value)
        check(unusedDiscover == discoverVm.discoverState.value)
        check(unusedProfile == profileVm.profileState.value)
        Column {
          Row {
            Button(onClick = { activeTab = "home" }, modifier = Modifier.testTag("test_tab_home")) { Text("H") }
            Button(onClick = { activeTab = "discover" }, modifier = Modifier.testTag("test_tab_discover")) { Text("D") }
            Button(onClick = { activeTab = "profile" }, modifier = Modifier.testTag("test_tab_profile")) { Text("P") }
          }
          Box(modifier = Modifier.weight(1f)) {
            when (activeTab) {
              "home" ->
                HomeScreen(
                  viewModel = homeVm,
                  onNavigateToCreate = {},
                  targetVideoId = "vid_alice",
                )
              "discover" -> DiscoverScreen(viewModel = discoverVm)
              else -> ProfileScreen(viewModel = profileVm, onSignOut = {})
            }
          }
        }
      }
    }

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      homeVm.feedState.value is UiState.Success &&
        discoverVm.discoverState.value is UiState.Success &&
        profileVm.profileState.value is UiState.Success &&
        (homeVm.feedState.value as UiState.Success).data.creatorProfiles["user_alice"]?.avatarUrl == aliceOldAvatar
    }

    // Upload new avatar for Alice; verify old URL evicted from Coil and unrelated URL kept.
    var uploadDone = false
    settingsVm.uploadAndSaveAvatar(context, Uri.parse("file:///tmp/alice_new.jpg")) {
      uploadDone = true
    }
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      uploadDone &&
        (homeVm.feedState.value as? UiState.Success)?.data?.creatorProfiles?.get("user_alice")?.avatarUrl == aliceNewAvatar &&
        (discoverVm.discoverState.value as? UiState.Success)?.data?.creatorProfiles?.get("user_alice")?.avatarUrl == aliceNewAvatar &&
        (profileVm.profileState.value as? UiState.Success)?.data?.profile?.avatarUrl == aliceNewAvatar
    }

    assertNull("Old avatar URL must be evicted from Coil cache", imageLoader.memoryCache?.get(oldKey))
    assertTrue("Unrelated avatar URL must remain cached", imageLoader.memoryCache?.get(keepKey) != null)
    assertEquals(aliceNewAvatar, avatarUrlOnTag("home_creator_avatar_vid_alice"))

    composeTestRule.onNodeWithTag("test_tab_discover").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("discover_results_list")
      .performScrollToNode(hasAnyDescendant(hasTestTag("discover_video_author_vid_alice")))
    assertEquals(aliceNewAvatar, avatarUrlOnTag("discover_video_avatar_vid_alice"))

    composeTestRule.onNodeWithTag("test_tab_profile").performClick()
    composeTestRule.waitForIdle()
    assertEquals(aliceNewAvatar, avatarUrlOnTag("profile_header_avatar"))
    composeTestRule.onNodeWithTag("profile_grid")
      .performScrollToNode(hasTestTag("profile_video_tile_vid_alice"))
    assertEquals(aliceNewAvatar, avatarUrlOnTag("profile_video_avatar_vid_alice"))

    // Now Bob updates his avatar remotely -> Alice's Discover and Profile Saved tab reflect Bob's new avatar without restart.
    userRepo.pushRemoteProfileUpdate(bobProfile.copy(avatarUrl = bobNewAvatar))
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      (discoverVm.discoverState.value as? UiState.Success)?.data?.creators?.firstOrNull()?.avatarUrl == bobNewAvatar &&
        (profileVm.profileState.value as? UiState.Success)?.data?.creatorProfiles?.get("user_bob")?.avatarUrl == bobNewAvatar
    }

    composeTestRule.onNodeWithTag("profile_grid")
      .performScrollToNode(hasAnyDescendant(hasTestTag("profile_tab_saved")))
    composeTestRule.onNodeWithTag("profile_tab_saved").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profile_grid").performScrollToNode(hasTestTag("profile_saved_tile_vid_bob"))
    composeTestRule.onNodeWithTag("profile_saved_tile_vid_bob").assertIsDisplayed()
    assertEquals(bobNewAvatar, avatarUrlOnTag("profile_saved_avatar_vid_bob"))

    composeTestRule.onNodeWithTag("test_tab_discover").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("discover_results_list")
      .performScrollToNode(hasAnyDescendant(hasTestTag("discover_video_author_vid_bob")))
    assertEquals(bobNewAvatar, avatarUrlOnTag("discover_video_avatar_vid_bob"))
  }

  @Test
  fun `public profile screen reflects live creator avatar and third-party commenter avatars without restart`() {
    val bobOldAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/bob_old.jpg"
    val bobNewAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v2/bob_new.jpg"
    val carolNewAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v2/carol_new.jpg"

    val bobProfile =
      UserPublicProfile(
        id = "user_bob",
        userId = "user_bob",
        username = "bob_v",
        displayName = "Bob",
        avatarUrl = bobOldAvatar,
      )
    val carolProfile =
      UserPublicProfile(
        id = "user_carol",
        userId = "user_carol",
        username = "carol_c",
        displayName = "Carol",
        avatarUrl = carolNewAvatar,
      )
    val bobVideo =
      VideoPost(
        id = "vid_bob_pub",
        authorId = "user_bob",
        authorUsername = "bob_v",
        caption = "Bob public video",
        playbackUrl = "",
        commentsCount = 1L,
      )
    val oldCarolComment =
      VideoComment(
        id = "c_carol_old",
        videoId = "vid_bob_pub",
        authorId = "user_carol",
        authorUsername = "carol_c",
        authorDisplayName = "Carol",
        authorAvatarUrl = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/carol_old.jpg",
        text = "Nice clip Bob",
      )

    val userRepo =
      LiveAvatarFakeUserRepository(
        remoteProfiles = mutableMapOf("user_bob" to bobProfile, "user_carol" to carolProfile)
      )
    val videoRepo =
      LiveAvatarFakeVideoRepository(
        userVideos = mapOf("user_bob" to listOf(bobVideo)),
        commentsByVideo = mapOf("vid_bob_pub" to listOf(oldCarolComment)),
      )
    val vm = PublicProfileViewModel(userRepo, videoRepo, targetUserId = "user_bob", currentUserId = "user_alice")

    composeTestRule.setContent {
      VynozaTheme {
        PublicProfileScreen(viewModel = vm, onBack = {})
      }
    }

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      vm.publicProfileState.value is UiState.Success
    }
    assertEquals(bobOldAvatar, avatarUrlOnTag("public_profile_avatar"))
    composeTestRule.onNodeWithTag("public_profile_grid")
      .performScrollToNode(hasTestTag("public_profile_video_tile_vid_bob_pub"))
    assertEquals(bobOldAvatar, avatarUrlOnTag("public_profile_video_avatar_vid_bob_pub"))

    userRepo.pushRemoteProfileUpdate(bobProfile.copy(avatarUrl = bobNewAvatar))
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      (vm.publicProfileState.value as? UiState.Success)?.data?.profile?.avatarUrl == bobNewAvatar
    }
    composeTestRule.onNodeWithTag("public_profile_grid")
      .performScrollToNode(hasTestTag("public_profile_video_tile_vid_bob_pub"))
    assertEquals(bobNewAvatar, avatarUrlOnTag("public_profile_video_avatar_vid_bob_pub"))
    composeTestRule.onNodeWithTag("public_profile_grid")
      .performScrollToNode(hasTestTag("public_profile_avatar"))
    assertEquals(bobNewAvatar, avatarUrlOnTag("public_profile_avatar"))

    vm.openComments("vid_bob_pub")
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      vm.commentsState.value.authorProfiles["user_carol"]?.avatarUrl == carolNewAvatar
    }
    assertEquals(carolNewAvatar, avatarUrlOnTag("comment_avatar_c_carol_old"))
  }

  @Test
  fun `repeated feed emissions do not cause N+1 prefetches and blocked users stay excluded from creatorProfiles`() {
    val bobProfile =
      UserPublicProfile(
        id = "user_bob",
        userId = "user_bob",
        username = "bob_v",
        displayName = "Bob",
        avatarUrl = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/bob.jpg",
      )
    val blockedProfile =
      UserPublicProfile(
        id = "user_blocked",
        userId = "user_blocked",
        username = "blocked_u",
        displayName = "Blocked",
        avatarUrl = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/blocked.jpg",
      )
    val userRepo =
      LiveAvatarFakeUserRepository(
        remoteProfiles = mutableMapOf("user_bob" to bobProfile, "user_blocked" to blockedProfile),
        discoverCreators = listOf(bobProfile, blockedProfile),
        blockedUsers = listOf(BlockedAccount(blockedUserId = "user_blocked", blockedUsername = "blocked_u")),
      )
    val initialFeed =
      listOf(
        VideoPost(id = "v1", authorId = "user_bob", authorUsername = "bob_v", caption = "One"),
        VideoPost(id = "v2", authorId = "user_bob", authorUsername = "bob_v", caption = "Two"),
        VideoPost(id = "v3", authorId = "user_blocked", authorUsername = "blocked_u", caption = "Hidden"),
      )
    val videoRepo = LiveAvatarFakeVideoRepository(publicVideos = initialFeed)
    val homeVm = HomeViewModel(videoRepo, userRepo, "user_alice")

    composeTestRule.setContent {
      VynozaTheme {
        HomeScreen(viewModel = homeVm, onNavigateToCreate = {})
      }
    }

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      (homeVm.feedState.value as? UiState.Success)?.data?.creatorProfiles?.containsKey("user_bob") == true
    }

    val initialState = (homeVm.feedState.value as UiState.Success).data
    assertFalse(initialState.creatorProfiles.containsKey("user_blocked"))
    assertEquals(setOf("v1", "v2"), initialState.videos.map { it.id }.toSet())
    assertEquals(2, initialState.videos.size)
    assertEquals(1, userRepo.prefetchCalls.size)
    assertEquals(setOf("user_bob"), userRepo.prefetchCalls.single().first)

    // Subsequent feed update for the same author (likesCount change) does NOT trigger redundant prefetch.
    videoRepo.publicFeedFlow.value =
      listOf(
        initialFeed[0].copy(likesCount = 12L),
        initialFeed[1].copy(likesCount = 4L),
        initialFeed[2],
      )
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      (homeVm.feedState.value as? UiState.Success)?.data?.videos?.firstOrNull { it.id == "v1" }?.likesCount == 12L
    }
    assertEquals(1, userRepo.prefetchCalls.size)

    // Retry invalidates cache and refreshes visible author profiles.
    homeVm.retry()
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      userRepo.invalidateCalls > 0 && userRepo.prefetchCalls.size >= 2
    }
    assertTrue(userRepo.invalidateCalls >= 1)
  }

  @Test
  fun `real UserRepository caches discover creators, updates cache on invalidate, and evicts ImageUrl cleanly`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      if (FirebaseApp.getApps(context).isEmpty()) {
        FirebaseApp.initializeApp(context)
      }

      val avatarUrl = "https://res.cloudinary.com/idkq3e9l/image/upload/v5/discover_bob.jpg"
      val okHttp =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            val body =
              if (path.endsWith("/discover/creators")) {
                """{"creators":[{"userId":"bob_uid","username":"bob_v","displayName":"Bob","avatarUrl":"$avatarUrl","discoverable":true,"privateAccount":false}]}"""
              } else {
                """{}"""
              }
            Response.Builder()
              .request(chain.request())
              .protocol(Protocol.HTTP_1_1)
              .code(200)
              .message("OK")
              .body(body.toResponseBody("application/json".toMediaType()))
              .build()
          }
          .build()

      val repo =
        UserRepository(
          db = FirebaseFirestore.getInstance(),
          auth = FirebaseAuth.getInstance(),
          installationIdProvider = { "inst_cache_test" },
          pushDispatchClient = PushDispatchClient(okHttp),
          workerBaseUrl = "https://worker.vynoza.test",
          currentUserIdProvider = { "alice_uid" },
          idTokenProvider = { "token_abc" },
        )

      val creators = repo.observeDiscoverCreators().first { it.isNotEmpty() }
      assertEquals(1, creators.size)
      assertEquals(avatarUrl, repo.observeCachedProfiles().value["bob_uid"]?.avatarUrl)

      repo.invalidateProfileCache("bob_uid")
      assertEquals(avatarUrl, repo.observeCachedProfiles().value["bob_uid"]?.avatarUrl)

      // AccountCacheCleaner.evictImageUrl handles null/blank safely without throwing and removes exact URL.
      val loader = Coil.imageLoader(context)
      val bmp = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
      val key = MemoryCache.Key(avatarUrl)
      loader.memoryCache?.set(key, MemoryCache.Value(bmp))
      AccountCacheCleaner.evictImageUrl(context, null)
      AccountCacheCleaner.evictImageUrl(context, "  ")
      assertTrue(loader.memoryCache?.get(key) != null)
      AccountCacheCleaner.evictImageUrl(context, avatarUrl)
      assertNull(loader.memoryCache?.get(key))
    }

  private fun avatarUrlOnTag(tag: String): String? {
    val node = composeTestRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    return node.config.getOrNull(VynozaAvatarUrlSemanticsKey)
      ?: node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
  }

  private class FixedSuccessImageStorageService(
    private val nextUrl: String,
  ) : MediaStorageService {
    override fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource) =
      LocalVideoClip(uri, "clip.mp4", 100L, "video/mp4", source)

    override fun validateClipForUpload(context: Context, clip: LocalVideoClip) =
      ClipValidationResult.Valid("video/mp4", 100L)

    override suspend fun uploadVideo(context: Context, clip: LocalVideoClip, onProgress: (Float?) -> Unit) =
      VideoUploadResult.Success("https://example.com/v.mp4", "v")

    override suspend fun uploadProfileImage(context: Context, uri: Uri, onProgress: (Float?) -> Unit) =
      ImageUploadResult.Success(nextUrl, "vynoza/avatars/alice")
  }

  private class LiveAvatarFakeUserRepository(
    private val remoteProfiles: MutableMap<String, UserPublicProfile>,
    discoverCreators: List<UserPublicProfile> = emptyList(),
    blockedUsers: List<BlockedAccount> = emptyList(),
    currentUserProfile: UserPublicProfile? = remoteProfiles["user_alice"],
  ) : VynozaUserSource {
    private val cachedProfilesFlow = MutableStateFlow<Map<String, UserPublicProfile>>(emptyMap())
    private val profileFlows = mutableMapOf<String, MutableStateFlow<UserPublicProfile?>>()
    private val discoverFlow = MutableStateFlow(discoverCreators)
    private val blockedFlow = MutableStateFlow(blockedUsers)

    val prefetchCalls = mutableListOf<Pair<Set<String>, Boolean>>()
    var invalidateCalls = 0

    init {
      currentUserProfile?.let { profile ->
        profileFlows[profile.userId] = MutableStateFlow(profile)
        cachedProfilesFlow.value = cachedProfilesFlow.value + (profile.userId to profile)
      }
      remoteProfiles.forEach { (id, profile) ->
        if (!profileFlows.containsKey(id)) {
          profileFlows[id] = MutableStateFlow(profile)
        }
      }
    }

    fun pushRemoteProfileUpdate(profile: UserPublicProfile) {
      remoteProfiles[profile.userId] = profile
      profileFlows.getOrPut(profile.userId) { MutableStateFlow(profile) }.value = profile
      cachedProfilesFlow.value = cachedProfilesFlow.value + (profile.userId to profile)
      discoverFlow.value = discoverFlow.value.map { if (it.userId == profile.userId) profile else it }
    }

    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> =
      profileFlows.getOrPut(userId) { MutableStateFlow(remoteProfiles[userId]) }.asStateFlow()

    override fun observeCachedProfiles(): StateFlow<Map<String, UserPublicProfile>> =
      cachedProfilesFlow.asStateFlow()

    override suspend fun prefetchPublicProfiles(userIds: Collection<String>, forceRefresh: Boolean) {
      val cleanIds = userIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
      if (cleanIds.isEmpty()) return
      prefetchCalls.add(cleanIds to forceRefresh)
      val next = cachedProfilesFlow.value.toMutableMap()
      cleanIds.forEach { id ->
        remoteProfiles[id]?.let { next[id] = it }
      }
      cachedProfilesFlow.value = next
    }

    override fun invalidateProfileCache(userId: String?) {
      invalidateCalls += 1
    }

    override fun observeDiscoverCreators() = discoverFlow.asStateFlow()
    override fun observePrivateAccount(userId: String) =
      MutableStateFlow<UserPrivateAccount?>(UserPrivateAccount(id = userId, userId = userId))
    override fun observeFollowing(userId: String) = MutableStateFlow<List<FollowEdge>>(emptyList())
    override fun observeFollowers(userId: String) = MutableStateFlow<List<FollowerEdge>>(emptyList())
    override fun observeBlockedUsers(userId: String) = blockedFlow.asStateFlow()

    override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String) =
      Result.success(Unit)

    override suspend fun updateAvatarUrl(userId: String, avatarUrl: String?): Result<Unit> {
      val base =
        remoteProfiles[userId]
          ?: profileFlows[userId]?.value
          ?: UserPublicProfile(id = userId, userId = userId, username = "user", displayName = "User")
      pushRemoteProfileUpdate(base.copy(avatarUrl = avatarUrl))
      return Result.success(Unit)
    }

    override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile) =
      Result.success(Unit)

    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String) = Result.success(Unit)
  }

  private class LiveAvatarFakeVideoRepository(
    publicVideos: List<VideoPost> = emptyList(),
    private val userVideos: Map<String, List<VideoPost>> = emptyMap(),
    savedVideoIds: Map<String, List<String>> = emptyMap(),
    commentsByVideo: Map<String, List<VideoComment>> = emptyMap(),
  ) : VynozaVideoSource {
    val publicFeedFlow = MutableStateFlow(publicVideos)
    private val commentsFlows =
      commentsByVideo.mapValues { (_, list) -> MutableStateFlow(list) }.toMutableMap()
    private val savedIdsFlows =
      savedVideoIds.mapValues { (_, ids) -> MutableStateFlow(ids) }.toMutableMap()

    override fun observePublicFeed() = publicFeedFlow.asStateFlow()
    override fun observeUserVideos(userId: String) =
      MutableStateFlow(userVideos[userId].orEmpty()).asStateFlow()
    override fun observeUserPublicVideos(userId: String, limit: Long) =
      MutableStateFlow(userVideos[userId].orEmpty()).asStateFlow()
    override fun observeLikedVideoIds(userId: String) = MutableStateFlow(emptySet<String>())
    override suspend fun toggleVideoLike(
      userId: String,
      videoId: String,
      expectedCurrentlyLiked: Boolean?,
      actorUsername: String?,
    ) = Result.success(true)

    override fun observeVideoComments(videoId: String) =
      commentsFlows.getOrPut(videoId) { MutableStateFlow(emptyList()) }.asStateFlow()

    override suspend fun addComment(userId: String, videoId: String, text: String) =
      Result.success(VideoComment(id = "c_new"))

    override suspend fun deleteComment(userId: String, videoId: String, commentId: String) =
      Result.success(Unit)

    override fun observeSavedVideoIds(userId: String) =
      savedIdsFlows.getOrPut(userId) { MutableStateFlow(emptyList()) }.asStateFlow()

    override suspend fun toggleVideoSave(userId: String, videoId: String, expectedCurrentlySaved: Boolean?) =
      Result.success(true)

    override suspend fun getVideoById(videoId: String): Result<VideoPost?> {
      val match =
        publicFeedFlow.value.firstOrNull { it.id == videoId }
          ?: userVideos.values.flatten().firstOrNull { it.id == videoId }
      return Result.success(match)
    }
  }

  private class FakeAuthService : VynozaAuthService {
    private val state = MutableStateFlow<FirebaseUser?>(null)
    override val currentUser: FirebaseUser? get() = state.value
    override val currentUserEmail: String? get() = "alice@vynoza.app"
    override fun authStateFlow(): Flow<FirebaseUser?> = state.asStateFlow()
    override suspend fun signInWithEmailAndPassword(email: String, password: String) = AuthOperationResult.Success
    override suspend fun createAccountWithEmailAndPassword(email: String, password: String, displayName: String) =
      AuthOperationResult.Success
    override suspend fun sendPasswordResetEmail(email: String) = AuthOperationResult.Success
    override fun startPhoneNumberVerification(
      activity: Activity,
      phoneNumberE164: String,
      onCodeSent: (String) -> Unit,
      onAutoVerified: (PhoneAuthCredential) -> Unit,
      onVerificationFailed: (String) -> Unit,
    ) = Unit
    override suspend fun verifyAndUpdatePhoneNumber(verificationId: String, smsCode: String) =
      AuthOperationResult.Success
    override fun signOut() {
      state.value = null
    }
  }

  private class FakeStudioStore : CreateStudioLocalStore {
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
