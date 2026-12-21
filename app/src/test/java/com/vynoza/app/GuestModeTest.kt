package com.vynoza.app

import android.app.Activity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.MessagePrivacy
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.repository.MessagingSource
import com.vynoza.app.data.repository.VynozaNotificationSource
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.service.ClipValidationResult
import com.vynoza.app.data.service.LocalVideoClip
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.ui.auth.AuthScreen
import com.vynoza.app.ui.auth.AuthViewModel
import com.vynoza.app.ui.auth.InterestSelectionScreen
import com.vynoza.app.ui.auth.VYNOZA_INTEREST_CATEGORIES
import com.vynoza.app.ui.create.CreateViewModel
import com.vynoza.app.ui.discover.DiscoverViewModel
import com.vynoza.app.ui.home.HomeViewModel
import com.vynoza.app.ui.navigation.VynozaMainShell
import com.vynoza.app.ui.profile.ProfileConnectionTab
import com.vynoza.app.ui.profile.ProfileConnectionsViewModel
import com.vynoza.app.ui.profile.PublicProfileViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GuestModeTest {

  @get:Rule val composeTestRule = createComposeRule()

  private val publicCreator =
    UserPublicProfile(
      id = "creator_1",
      userId = "creator_1",
      username = "zara_creates",
      displayName = "Zara Creates",
      bio = "Travel and music clips",
      discoverable = true,
      privateAccount = false,
      followersCount = 120L,
      followingCount = 15L,
      videosCount = 1L,
    )

  private val publicVideo =
    VideoPost(
      id = "vid_public_1",
      authorId = "creator_1",
      authorUsername = "zara_creates",
      caption = "Sunset vibes over the bay",
      visibility = "public",
      status = "ready",
      playbackUrl = "https://example.com/public.mp4",
      likesCount = 42L,
      commentsCount = 3L,
      createdAt = Timestamp.now(),
    )

  @Test
  fun `preferences persist guest mode, onboarding completed, and selected interests`() = runBlocking {
    val prefs = InMemoryVynozaPreferences()
    assertFalse(prefs.preferencesFlow.first().isGuestMode)
    assertFalse(prefs.preferencesFlow.first().onboardingCompleted)
    assertTrue(prefs.preferencesFlow.first().selectedInterests.isEmpty())

    prefs.setGuestMode(true)
    prefs.setSelectedInterests(listOf("Music", "Comedy", "Travel"))
    prefs.setOnboardingCompleted(true)

    val updated = prefs.preferencesFlow.first()
    assertTrue(updated.isGuestMode)
    assertTrue(updated.onboardingCompleted)
    assertEquals(listOf("Music", "Comedy", "Travel"), updated.selectedInterests)

    prefs.setGuestMode(false)
    assertFalse(prefs.preferencesFlow.first().isGuestMode)
  }

  @Test
  fun `auth screen shows Continue as Guest button and invokes callback`() {
    var guestClicks = 0
    val authVm = AuthViewModel(FakeAuthService())

    composeTestRule.setContent {
      VynozaTheme {
        AuthScreen(
          viewModel = authVm,
          onAuthSuccess = {},
          onContinueAsGuest = { guestClicks += 1 },
        )
      }
    }

    composeTestRule.onNodeWithTag("auth_continue_guest_button")
      .performScrollTo()
      .assertIsDisplayed()
      .performClick()

    assertEquals(1, guestClicks)
  }

  @Test
  fun `interest selection screen renders 19 categories, supports multi-select, skip and next`() {
    var received: List<String>? = null

    composeTestRule.setContent {
      VynozaTheme {
        InterestSelectionScreen(
          onComplete = { received = it },
        )
      }
    }

    assertEquals(19, VYNOZA_INTEREST_CATEGORIES.size)
    composeTestRule.onNodeWithTag("onboarding_chip_Comedy").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_chip_Music").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_chip_Gaming").performScrollTo().performClick()
    // Toggle Gaming off to verify multi-select toggle
    composeTestRule.onNodeWithTag("onboarding_chip_Gaming").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_next_button").performScrollTo().performClick()

    assertEquals(setOf("Comedy", "Music"), received?.toSet())

    // Verify Skip sends empty list
    received = null
    composeTestRule.onNodeWithTag("onboarding_skip_button").performScrollTo().performClick()
    assertEquals(emptyList<String>(), received)
  }

  @Test
  fun `guest shell allows browsing discover and public profile and prompts sign in for restricted actions`() {
    val userRepo = TrackingUserRepo(listOf(publicCreator))
    val videoRepo = TrackingVideoRepo(listOf(publicVideo))
    val notifRepo = TrackingNotificationRepo()
    val prefs = InMemoryVynozaPreferences().apply {
      runBlocking {
        setGuestMode(true)
        setOnboardingCompleted(true)
      }
    }
    var signInRequestedCount = 0
    val createVm =
      CreateViewModel(
        mediaStorageService = FakeMediaStorageService(),
        currentUserId = "guest_user",
      )

    composeTestRule.setContent {
      VynozaTheme {
        VynozaMainShell(
          currentUserId = "guest_user",
          isGuest = true,
          onSignInAsGuest = { signInRequestedCount += 1 },
          authService = FakeAuthService(),
          userSource = userRepo,
          videoSource = videoRepo,
          notificationSource = notifRepo,
          sharedCreateVm = createVm,
          checkAppUpdatesOnStart = false,
          preferencesSource = prefs,
          studioStore = FakeStudioStore(),
        )
      }
    }

    composeTestRule.waitForIdle()

    // No auth-only streams should be subscribed for guests
    assertEquals(0, userRepo.observeFollowingCalls)
    assertEquals(0, userRepo.observeFollowersCalls)
    assertEquals(0, userRepo.observeBlockedCalls)
    assertEquals(0, videoRepo.observeLikedCalls)
    assertEquals(0, videoRepo.observeSavedCalls)
    assertEquals(0, notifRepo.observeCalls)

    // Create action triggers auth prompt dialog
    composeTestRule.onNodeWithTag("nav_create").performClick()
    composeTestRule.onNodeWithTag("auth_prompt_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_prompt_cancel_button").performClick()

    // Following tab on Home triggers auth prompt for guests
    composeTestRule.onNodeWithTag("home_tab_following").performClick()
    composeTestRule.onNodeWithTag("auth_prompt_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_prompt_cancel_button").performClick()

    // Navigate to Discover and verify public creator and video are browsable
    composeTestRule.onNodeWithTag("nav_discover").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("discover_creator_card_creator_1").assertIsDisplayed()

    // Follow / Like / Comment on Discover show sign-in prompt and perform NO writes
    composeTestRule.onNodeWithTag("discover_follow_button_creator_1").performClick()
    composeTestRule.onNodeWithTag("auth_prompt_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_prompt_cancel_button").performClick()

    composeTestRule.onNodeWithTag("discover_results_list")
      .performScrollToNode(hasTestTag("discover_like_button_vid_public_1"))
    composeTestRule.onNodeWithTag("discover_like_button_vid_public_1").performClick()
    composeTestRule.onNodeWithTag("auth_prompt_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_prompt_cancel_button").performClick()

    composeTestRule.onNodeWithTag("discover_comment_button_vid_public_1").performClick()
    composeTestRule.onNodeWithTag("auth_prompt_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_prompt_cancel_button").performClick()

    // Open public profile from Discover
    composeTestRule.onNodeWithTag("discover_results_list")
      .performScrollToNode(hasTestTag("discover_creator_card_creator_1"))
    composeTestRule.onNodeWithTag("discover_creator_card_creator_1").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("public_profile_display_name").assertIsDisplayed()

    // Follow / Message / Followers on Public Profile prompt sign-in and perform NO writes
    composeTestRule.onNodeWithTag("public_profile_follow_button").performClick()
    composeTestRule.onNodeWithTag("auth_prompt_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_prompt_cancel_button").performClick()

    composeTestRule.onNodeWithTag("public_profile_message_button").performClick()
    composeTestRule.onNodeWithTag("auth_prompt_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("auth_prompt_signin_button").performClick()
    assertEquals(1, signInRequestedCount)

    // Back to shell, check Inbox shows GuestInboxScreen (no infinite spinner / no notif sub)
    composeTestRule.onNodeWithTag("public_profile_back_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("nav_notifications").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("inbox_guest_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("inbox_guest_signin_button").performClick()
    assertEquals(2, signInRequestedCount)

    // Profile tab shows GuestProfileScreen
    composeTestRule.onNodeWithTag("nav_profile").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("profile_guest_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("profile_guest_signin_button").performClick()
    assertEquals(3, signInRequestedCount)

    // Zero private reads or write mutations executed during the entire guest session
    assertEquals(0, userRepo.observeFollowingCalls)
    assertEquals(0, userRepo.observeFollowersCalls)
    assertEquals(0, userRepo.observeUserFollowingCalls)
    assertEquals(0, userRepo.observeBlockedCalls)
    assertEquals(0, userRepo.followCalls)
    assertEquals(0, userRepo.unfollowCalls)
    assertEquals(0, userRepo.blockCalls)
    assertEquals(0, userRepo.unblockCalls)
    assertEquals(0, videoRepo.observeLikedCalls)
    assertEquals(0, videoRepo.observeSavedCalls)
    assertEquals(0, videoRepo.likeCalls)
    assertEquals(0, videoRepo.saveCalls)
    assertEquals(0, videoRepo.addCommentCalls)
    assertEquals(0, videoRepo.deleteCommentCalls)
    assertEquals(0, notifRepo.observeCalls)
  }

  @Test
  fun `guest viewmodels block all auth-only streams and write mutations`() = runBlocking {
    val userRepo = TrackingUserRepo(listOf(publicCreator))
    val videoRepo = TrackingVideoRepo(listOf(publicVideo))

    val homeVm = HomeViewModel(videoRepo, userRepo, "guest_user", isGuest = true)
    val discoverVm = DiscoverViewModel(userRepo, videoRepo, "guest_user", isGuest = true)
    val publicProfileVm =
      PublicProfileViewModel(userRepo, videoRepo, "creator_1", "guest_user", isGuest = true)
    val connectionsVm =
      ProfileConnectionsViewModel(
        userRepository = userRepo,
        targetUserId = "creator_1",
        currentUserId = "guest_user",
        initialTab = ProfileConnectionTab.FOLLOWERS,
        isGuest = true,
      )

    val homeJob = launch { homeVm.feedState.collect {} }
    val discoverJob = launch { discoverVm.discoverState.collect {} }
    val pubJob = launch { publicProfileVm.publicProfileState.collect {} }
    val connJob = launch { connectionsVm.uiState.collect {} }

    val homeLoaded = homeVm.feedState.first { it is UiState.Success } as UiState.Success
    val discoverLoaded = discoverVm.discoverState.first { it is UiState.Success } as UiState.Success
    val pubLoaded = publicProfileVm.publicProfileState.first { it is UiState.Success } as UiState.Success
    val connLoaded = connectionsVm.uiState.first { it is UiState.Success } as UiState.Success

    assertEquals(1, homeLoaded.data.videos.size)
    assertEquals(1, discoverLoaded.data.creators.size)
    assertEquals("creator_1", pubLoaded.data.profile.userId)
    assertTrue(connLoaded.data.isRestrictedByPrivacy)

    // Attempt direct mutations through all ViewModels
    homeVm.toggleLike(publicVideo, false)
    homeVm.toggleFollowCreator(publicVideo, false, publicCreator)
    homeVm.toggleSave(publicVideo, false)
    homeVm.openComments(publicVideo.id)
    homeVm.submitComment()

    discoverVm.toggleFollow(publicCreator, false, "guest")
    discoverVm.toggleLike(publicVideo, false)
    discoverVm.toggleSave(publicVideo, false)
    discoverVm.openComments(publicVideo.id)
    discoverVm.submitComment()

    publicProfileVm.toggleFollow()
    publicProfileVm.toggleLike(publicVideo, false)
    publicProfileVm.toggleSave(publicVideo, false)
    publicProfileVm.blockTargetUser()
    publicProfileVm.unblockTargetUser()
    var chatOpened = false
    publicProfileVm.openDirectChat { _, _ -> chatOpened = true }
    assertFalse(chatOpened)

    connectionsVm.toggleFollow(
      com.vynoza.app.ui.profile.ProfileConnectionItem(
        userId = "creator_1",
        username = "zara_creates",
        displayName = "Zara Creates",
      )
    )

    homeJob.cancel()
    discoverJob.cancel()
    pubJob.cancel()
    connJob.cancel()

    assertEquals(0, userRepo.observeFollowingCalls)
    assertEquals(0, userRepo.observeFollowersCalls)
    assertEquals(0, userRepo.observeUserFollowingCalls)
    assertEquals(0, userRepo.observeBlockedCalls)
    assertEquals(0, userRepo.followCalls)
    assertEquals(0, userRepo.unfollowCalls)
    assertEquals(0, userRepo.blockCalls)
    assertEquals(0, userRepo.unblockCalls)
    assertEquals(0, videoRepo.observeLikedCalls)
    assertEquals(0, videoRepo.observeSavedCalls)
    assertEquals(0, videoRepo.likeCalls)
    assertEquals(0, videoRepo.saveCalls)
    assertEquals(0, videoRepo.addCommentCalls)
    assertEquals(0, videoRepo.deleteCommentCalls)
  }

  @Test
  fun `guest public profile never marks matching id as own profile`() = runBlocking {
    val userRepo = TrackingUserRepo(listOf(publicCreator))
    val videoRepo = TrackingVideoRepo(listOf(publicVideo))
    val publicProfileVm =
      PublicProfileViewModel(
        userRepository = userRepo,
        videoRepository = videoRepo,
        targetUserId = "creator_1",
        currentUserId = "creator_1",
        isGuest = true,
      )
    val job = launch { publicProfileVm.publicProfileState.collect {} }
    val loaded = publicProfileVm.publicProfileState.first { it is UiState.Success } as UiState.Success
    assertFalse(loaded.data.isOwnProfile)
    assertEquals(1, loaded.data.videos.size)
    job.cancel()
  }

  private class TrackingUserRepo(
    creators: List<UserPublicProfile>,
  ) : VynozaUserSource {
    private val profilesMap = creators.associateBy { it.userId }
    private val cacheFlow = MutableStateFlow(profilesMap)
    var observeFollowingCalls = 0
    var observeUserFollowingCalls = 0
    var observeFollowersCalls = 0
    var observeBlockedCalls = 0
    var followCalls = 0
    var unfollowCalls = 0
    var blockCalls = 0
    var unblockCalls = 0

    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> =
      cacheFlow.map { it[userId] }

    override fun observeCachedProfiles() = cacheFlow.asStateFlow()

    override fun observeDiscoverCreators() = cacheFlow.map { it.values.toList() }

    override fun observeFollowing(userId: String): Flow<List<FollowEdge>> {
      observeFollowingCalls += 1
      return MutableStateFlow(emptyList())
    }

    override fun observeUserFollowing(userId: String): Flow<List<FollowEdge>> {
      observeUserFollowingCalls += 1
      return MutableStateFlow(emptyList())
    }

    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> {
      observeFollowersCalls += 1
      return MutableStateFlow(emptyList())
    }

    override fun observeBlockedUsers(userId: String): Flow<List<BlockedAccount>> {
      observeBlockedCalls += 1
      return MutableStateFlow(emptyList())
    }

    override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String) =
      Result.success(Unit)

    override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile): Result<Unit> {
      followCalls += 1
      return Result.success(Unit)
    }

    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String): Result<Unit> {
      unfollowCalls += 1
      return Result.success(Unit)
    }

    override suspend fun blockUser(currentUserId: String, target: UserPublicProfile): Result<Unit> {
      blockCalls += 1
      return Result.success(Unit)
    }

    override suspend fun unblockUser(currentUserId: String, targetUserId: String): Result<Unit> {
      unblockCalls += 1
      return Result.success(Unit)
    }
  }

  private class TrackingVideoRepo(
    videos: List<VideoPost>,
  ) : VynozaVideoSource {
    private val videosFlow = MutableStateFlow(videos)
    var observeLikedCalls = 0
    var observeSavedCalls = 0
    var likeCalls = 0
    var saveCalls = 0
    var addCommentCalls = 0
    var deleteCommentCalls = 0

    override fun observePublicFeed() = videosFlow.asStateFlow()
    override fun observeUserVideos(userId: String) = videosFlow.map { list -> list.filter { it.authorId == userId } }
    override fun observeUserPublicVideos(userId: String, limit: Long) =
      videosFlow.map { list -> list.filter { it.authorId == userId && it.visibility == "public" } }
    override fun observeLikedVideoIds(userId: String): Flow<Set<String>> {
      observeLikedCalls += 1
      return MutableStateFlow(emptySet())
    }
    override suspend fun toggleVideoLike(userId: String, videoId: String, expectedCurrentlyLiked: Boolean?, actorUsername: String?): Result<Boolean> {
      likeCalls += 1
      return Result.success(true)
    }
    override fun observeVideoComments(videoId: String) = MutableStateFlow<List<VideoComment>>(emptyList())
    override suspend fun addComment(userId: String, videoId: String, text: String): Result<VideoComment> {
      addCommentCalls += 1
      return Result.success(VideoComment(id = "c1"))
    }
    override suspend fun deleteComment(userId: String, videoId: String, commentId: String): Result<Unit> {
      deleteCommentCalls += 1
      return Result.success(Unit)
    }
    override fun observeSavedVideoIds(userId: String): Flow<List<String>> {
      observeSavedCalls += 1
      return MutableStateFlow(emptyList())
    }
    override suspend fun toggleVideoSave(userId: String, videoId: String, expectedCurrentlySaved: Boolean?): Result<Boolean> {
      saveCalls += 1
      return Result.success(true)
    }
    override suspend fun getVideoById(videoId: String) =
      Result.success(videosFlow.value.firstOrNull { it.id == videoId })
  }

  private class TrackingNotificationRepo : VynozaNotificationSource {
    var observeCalls = 0
    override fun observeNotifications(userId: String): Flow<List<VynozaNotification>> {
      observeCalls += 1
      return MutableStateFlow(emptyList())
    }
    override suspend fun markAsRead(userId: String, notificationId: String) = Result.success(Unit)
  }

  private class FakeAuthService : VynozaAuthService {
    private val state = MutableStateFlow<FirebaseUser?>(null)
    override val currentUser: FirebaseUser? get() = state.value
    override val currentUserEmail: String? get() = null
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

  private class FakeMediaStorageService : MediaStorageService {
    override fun inspectLocalClip(context: android.content.Context, uri: android.net.Uri, source: ClipSource) =
      LocalVideoClip(uri, "clip.mp4", 100L, "video/mp4", source)
    override fun validateClipForUpload(context: android.content.Context, clip: LocalVideoClip) =
      ClipValidationResult.Invalid("Unavailable in guest mode")
    override suspend fun uploadVideo(
      context: android.content.Context,
      clip: LocalVideoClip,
      onProgress: (Float?) -> Unit,
    ): VideoUploadResult = VideoUploadResult.Error("Unavailable in guest mode")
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
