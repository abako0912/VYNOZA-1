package com.vynoza.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.PostVisibility
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.data.moderation.ModerationAction
import com.vynoza.app.data.moderation.ModerationActionResult
import com.vynoza.app.data.moderation.ModerationInboxPage
import com.vynoza.app.data.moderation.ModerationReportCounts
import com.vynoza.app.data.moderation.ModerationReportItem
import com.vynoza.app.data.moderation.ModerationSource
import com.vynoza.app.data.moderation.ModerationStatusTab
import com.vynoza.app.data.moderation.ReportReason
import com.vynoza.app.data.moderation.ReportTargetType
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.UsernameAlreadyTakenException
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.ui.admin.AdminModerationViewModel
import com.vynoza.app.ui.components.resolveShareableProfileUrl
import com.vynoza.app.ui.components.resolveShareableVideoUrl
import com.vynoza.app.ui.profile.ProfileConnectionTab
import com.vynoza.app.ui.profile.ProfileConnectionsViewModel
import com.vynoza.app.ui.settings.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VynozaUpdatesTest {

  private val testDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `VideoShareHelper builds Worker HTTPS links and blocks private or hidden videos`() {
    val workerOrigin = "https://vynoza-push.abubakarbako968.workers.dev"
    val publicVideo = VideoPost(
      id = "vid_public_123",
      authorId = "user_1",
      authorUsername = "maryam",
      caption = "Hello",
      playbackUrl = "https://res.cloudinary.com/demo/video/upload/v1/sample.mp4",
      visibility = PostVisibility.EVERYONE.wireValue,
      moderationHidden = false,
    )
    val privateVideo = publicVideo.copy(visibility = PostVisibility.ONLY_ME.wireValue)
    val hiddenVideo = publicVideo.copy(moderationHidden = true)
    val profile = UserPublicProfile(userId = "user_abc_9", username = "maryam", displayName = "Maryam")

    val shareUrl = resolveShareableVideoUrl(publicVideo, workerOrigin)
    assertEquals("$workerOrigin/v/vid_public_123", shareUrl)
    assertFalse(shareUrl!!.contains("cloudinary"))

    assertEquals("$workerOrigin/u/user_abc_9", resolveShareableProfileUrl(profile, workerOrigin))
    assertNull(resolveShareableVideoUrl(privateVideo, workerOrigin))
    assertNull(resolveShareableVideoUrl(hiddenVideo, workerOrigin))

    assertEquals("vynoza://video/vid_public_123", resolveShareableVideoUrl(publicVideo, null))
    assertEquals("vynoza://user/user_abc_9", resolveShareableProfileUrl(profile, ""))
  }

  @Test
  fun `MainActivity deep link extractors accept vynoza and trusted Worker HTTPS links only`() {
    fun viewIntent(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))

    assertEquals("vid_1", MainActivity.extractVideoIdFromIntent(viewIntent("vynoza://video/vid_1")))
    assertEquals(
      "vid_2",
      MainActivity.extractVideoIdFromIntent(viewIntent("https://vynoza-push.abubakarbako968.workers.dev/v/vid_2")),
    )
    assertEquals(
      "vid_3",
      MainActivity.extractVideoIdFromIntent(viewIntent("https://vynoza-push.abubakarbako968.workers.dev/video/vid_3")),
    )
    assertNull(MainActivity.extractVideoIdFromIntent(viewIntent("https://evil.example.com/v/vid_4")))
    assertNull(MainActivity.extractVideoIdFromIntent(viewIntent("https://vynoza-push.abubakarbako968.workers.dev/v/bad\$id")))

    assertEquals("user_1", MainActivity.extractUserIdFromIntent(viewIntent("vynoza://user/user_1")))
    assertEquals(
      "user_2",
      MainActivity.extractUserIdFromIntent(viewIntent("https://vynoza-push.abubakarbako968.workers.dev/u/user_2")),
    )
    assertEquals(
      "user_3",
      MainActivity.extractUserIdFromIntent(viewIntent("https://vynoza-push.abubakarbako968.workers.dev/user/user_3")),
    )
    assertNull(MainActivity.extractUserIdFromIntent(viewIntent("https://evil.example.com/u/user_4")))
    assertNull(MainActivity.extractUserIdFromIntent(viewIntent("https://vynoza-push.abubakarbako968.workers.dev/u/bad/path")))
  }

  @Test
  fun `Username normalization is case-insensitive and collision error message matches spec`() {
    assertEquals("maryam", UserRepository.normalizeUsername("  @Maryam  "))
    assertEquals("maryam", UserRepository.normalizeUsername("MARYAM"))
    assertEquals("maryam", UserRepository.normalizeUsername("maryam"))
    assertEquals("This username is already taken.", UsernameAlreadyTakenException().message)
  }

  @Test
  fun `SettingsViewModel privacy switches update followers and following independently`() = runTest {
    val userRepo = FakeConnectionsUserRepo(
      initialProfiles = mapOf(
        "me" to UserPublicProfile(
          userId = "me",
          username = "me_user",
          displayName = "Me",
          showFollowersList = true,
          showFollowingList = true,
        )
      )
    )
    val vm = SettingsViewModel(
      preferencesSource = InMemoryVynozaPreferences(),
      studioStore = FakeUpdatesStudioStore(),
      authService = FakeUpdatesAuthService(),
      currentUserId = "me",
      userRepository = userRepo,
    )

    val collector = backgroundScope.launch { vm.publicProfile.collect {} }
    advanceUntilIdle()

    vm.setShowFollowersList(false)
    advanceUntilIdle()
    assertEquals(false to true, userRepo.lastPrivacyUpdate)
    assertFalse(userRepo.profileFlow("me").value!!.showFollowersList)
    assertTrue(userRepo.profileFlow("me").value!!.showFollowingList)

    vm.setShowFollowingList(false)
    advanceUntilIdle()
    assertEquals(false to false, userRepo.lastPrivacyUpdate)

    vm.setShowFollowersList(true)
    advanceUntilIdle()
    assertEquals(true to false, userRepo.lastPrivacyUpdate)

    collector.cancel()
  }

  @Test
  fun `ProfileConnectionsViewModel enforces independent privacy for visitors while owner sees both lists`() = runTest {
    val targetProfile = UserPublicProfile(
      userId = "target",
      username = "target_u",
      displayName = "Target",
      showFollowersList = false,
      showFollowingList = true,
    )
    val followerProfile = UserPublicProfile(userId = "f1", username = "follower_one", displayName = "Follower One")
    val followingProfile = UserPublicProfile(userId = "g1", username = "following_one", displayName = "Following One")
    val userRepo = FakeConnectionsUserRepo(
      initialProfiles = mapOf(
        "target" to targetProfile,
        "f1" to followerProfile,
        "g1" to followingProfile,
      ),
      followersByUser = mapOf(
        "target" to listOf(FollowerEdge(followerId = "f1", followerUsername = "follower_one"))
      ),
      followingByUser = mapOf(
        "target" to listOf(FollowEdge(targetUserId = "g1", targetUsername = "following_one"))
      ),
    )

    // Non-owner sees Followers restricted, Following allowed
    val visitorVm = ProfileConnectionsViewModel(
      userRepository = userRepo,
      targetUserId = "target",
      currentUserId = "viewer",
      initialTab = ProfileConnectionTab.FOLLOWERS,
    )
    val visitorStates = mutableListOf<UiState<*>>()
    val visitorJob = backgroundScope.launch { visitorVm.uiState.collect { visitorStates.add(it) } }
    advanceUntilIdle()
    val restrictedData = (visitorVm.uiState.value as UiState.Success).data
    assertTrue(restrictedData.isRestrictedByPrivacy)
    assertTrue(restrictedData.items.isEmpty())
    assertFalse(restrictedData.followersAllowed)
    assertTrue(restrictedData.followingAllowed)

    visitorVm.selectTab(ProfileConnectionTab.FOLLOWING)
    advanceUntilIdle()
    val openData = (visitorVm.uiState.value as UiState.Success).data
    assertFalse(openData.isRestrictedByPrivacy)
    assertEquals(1, openData.items.size)
    assertEquals("g1", openData.items.first().userId)
    visitorJob.cancel()

    // Owner always sees both lists even when both toggles are false
    userRepo.updateListPrivacy("target", showFollowersList = false, showFollowingList = false)
    val ownerVm = ProfileConnectionsViewModel(
      userRepository = userRepo,
      targetUserId = "target",
      currentUserId = "target",
      initialTab = ProfileConnectionTab.FOLLOWERS,
    )
    val ownerJob = backgroundScope.launch { ownerVm.uiState.collect {} }
    advanceUntilIdle()
    val ownerData = (ownerVm.uiState.value as UiState.Success).data
    assertFalse(ownerData.isRestrictedByPrivacy)
    assertEquals(1, ownerData.items.size)
    assertEquals("f1", ownerData.items.first().userId)
    ownerJob.cancel()
  }

  @Test
  fun `AdminModerationViewModel switches tabs, performs actions, and handles 403 access denied`() = runTest {
    val sampleReport = ModerationReportItem(
      reportId = "rep_101",
      targetType = ReportTargetType.VIDEO,
      targetUserId = "u_bad",
      targetVideoId = "v_bad",
      targetUsername = "bad_creator",
      targetDisplayName = "Bad Creator",
      targetAvatarUrl = null,
      targetAccountStatus = "active",
      reporterUserId = "u_good",
      reporterUsername = "good_user",
      reporterDisplayName = "Good User",
      reason = "Spam",
      details = "Spam caption",
      status = ModerationStatusTab.NEW,
      moderatorNote = "",
      lastAction = null,
      videoCaption = "Spam video",
      videoVisibility = "public",
      videoModerationHidden = false,
      videoExists = true,
      createdAtMs = 1000L,
      updatedAtMs = 1000L,
    )
    val fakeMod = FakeModerationSource(reports = listOf(sampleReport))
    val vm = AdminModerationViewModel(fakeMod)
    advanceUntilIdle()

    assertEquals(1, vm.uiState.value.reports.size)
    assertEquals(ModerationStatusTab.NEW, vm.uiState.value.selectedTab)

    vm.performAction("rep_101", ModerationAction.HIDE_VIDEO, "Hidden for review")
    advanceUntilIdle()
    assertNotNull(vm.uiState.value.statusMessage)
    assertEquals("Video hidden from public feeds.", vm.uiState.value.statusMessage)
    assertEquals(ModerationAction.HIDE_VIDEO, fakeMod.lastAction)

    vm.selectTab(ModerationStatusTab.DISMISSED)
    advanceUntilIdle()
    assertEquals(ModerationStatusTab.DISMISSED, vm.uiState.value.selectedTab)
    assertEquals(ModerationStatusTab.DISMISSED, fakeMod.lastRequestedTab)

    fakeMod.denyAccess = true
    vm.refresh()
    advanceUntilIdle()
    assertTrue(vm.uiState.value.accessDenied)
  }

  private class FakeConnectionsUserRepo(
    initialProfiles: Map<String, UserPublicProfile>,
    private val followersByUser: Map<String, List<FollowerEdge>> = emptyMap(),
    private val followingByUser: Map<String, List<FollowEdge>> = emptyMap(),
  ) : VynozaUserSource {
    private val profiles = initialProfiles.mapValues { MutableStateFlow<UserPublicProfile?>(it.value) }.toMutableMap()
    private val cachedProfilesFlow = MutableStateFlow(initialProfiles)
    var lastPrivacyUpdate: Pair<Boolean, Boolean>? = null

    fun profileFlow(userId: String): MutableStateFlow<UserPublicProfile?> =
      profiles.getOrPut(userId) { MutableStateFlow(null) }

    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> = profileFlow(userId)
    override fun observeCachedProfiles(): StateFlow<Map<String, UserPublicProfile>> = cachedProfilesFlow.asStateFlow()
    override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> = flowOf(cachedProfilesFlow.value.values.toList())
    override fun observeFollowing(userId: String): Flow<List<FollowEdge>> = flowOf(followingByUser[userId].orEmpty())
    override fun observeUserFollowing(userId: String): Flow<List<FollowEdge>> = flowOf(followingByUser[userId].orEmpty())
    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> = flowOf(followersByUser[userId].orEmpty())

    override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String): Result<Unit> =
      Result.success(Unit)

    override suspend fun updateListPrivacy(
      userId: String,
      showFollowersList: Boolean,
      showFollowingList: Boolean,
    ): Result<Unit> {
      lastPrivacyUpdate = showFollowersList to showFollowingList
      val updated = profileFlow(userId).value?.copy(
        showFollowersList = showFollowersList,
        showFollowingList = showFollowingList,
      )
      if (updated != null) {
        profileFlow(userId).value = updated
        cachedProfilesFlow.value = cachedProfilesFlow.value + (userId to updated)
      }
      return Result.success(Unit)
    }

    override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile): Result<Unit> =
      Result.success(Unit)

    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String): Result<Unit> =
      Result.success(Unit)
  }

  private class FakeModerationSource(
    private val reports: List<ModerationReportItem>,
  ) : ModerationSource {
    var denyAccess: Boolean = false
    var lastRequestedTab: ModerationStatusTab? = null
    var lastAction: ModerationAction? = null

    override suspend fun submitReport(
      targetType: ReportTargetType,
      targetUserId: String,
      targetVideoId: String?,
      reason: ReportReason,
      details: String,
    ): Result<String> = Result.success("rep_new")

    override suspend fun listReports(status: ModerationStatusTab): Result<ModerationInboxPage> {
      lastRequestedTab = status
      if (denyAccess) {
        return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.FORBIDDEN,
            httpStatus = 403,
            errorCode = "owner_required",
            message = "Admin owner access required.",
          )
        )
      }
      return Result.success(
        ModerationInboxPage(
          filter = status,
          counts = ModerationReportCounts(newCount = reports.size, allCount = reports.size),
          reports = reports.filter { it.status == status },
        )
      )
    }

    override suspend fun performAction(
      reportId: String,
      action: ModerationAction,
      note: String,
    ): Result<ModerationActionResult> {
      lastAction = action
      return Result.success(
        ModerationActionResult(
          reportId = reportId,
          status = ModerationStatusTab.ACTIONED,
          action = action.wireValue,
          videoModerationHidden = action == ModerationAction.HIDE_VIDEO,
          targetAccountStatus = null,
          updatedAtMs = 2000L,
        )
      )
    }
  }

  private class FakeUpdatesStudioStore : CreateStudioLocalStore {
    override fun observeDrafts(): Flow<List<CreateStudioDraft>> = flowOf(emptyList())
    override suspend fun saveDraft(draft: CreateStudioDraft): Result<CreateStudioDraft> = Result.success(draft)
    override suspend fun deleteDraft(draftId: String): Result<Unit> = Result.success(Unit)
    override suspend fun getDraft(draftId: String): CreateStudioDraft? = null
    override fun observeFavorites(): Flow<List<MusicTrack>> = flowOf(emptyList())
    override fun observeFavoriteIds(): Flow<Set<String>> = flowOf(emptySet())
    override suspend fun toggleFavorite(track: MusicTrack): Result<Boolean> = Result.success(false)
    override fun observeRecentlyPlayed(): Flow<List<MusicTrack>> = flowOf(emptyList())
    override suspend fun recordRecentlyPlayed(track: MusicTrack, maxItems: Int): Result<Unit> = Result.success(Unit)
    override suspend fun clearRecentlyPlayed(): Result<Unit> = Result.success(Unit)
  }

  private class FakeUpdatesAuthService : VynozaAuthService {
    override val currentUser: FirebaseUser? = null
    override val currentUserEmail: String? = "me@vynoza.app"
    override val currentUserPhoneNumber: String? = null
    override fun authStateFlow(): Flow<FirebaseUser?> = flowOf(null)
    override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthOperationResult =
      AuthOperationResult.Success
    override suspend fun createAccountWithEmailAndPassword(
      email: String,
      password: String,
      displayName: String,
    ): AuthOperationResult = AuthOperationResult.Success
    override suspend fun sendPasswordResetEmail(email: String): AuthOperationResult = AuthOperationResult.Success
    override suspend fun sendVerificationAndUpdateEmail(currentPassword: String, newEmail: String): AuthOperationResult =
      AuthOperationResult.Success
    override suspend fun changePassword(currentPassword: String, newPassword: String): AuthOperationResult =
      AuthOperationResult.Success
    override suspend fun reloadCurrentUser(): AuthOperationResult = AuthOperationResult.Success
    override fun startPhoneNumberVerification(
      activity: Activity,
      phoneNumberE164: String,
      onCodeSent: (String) -> Unit,
      onAutoVerified: (PhoneAuthCredential) -> Unit,
      onVerificationFailed: (String) -> Unit,
    ) {}
    override suspend fun verifyAndUpdatePhoneNumber(verificationId: String, smsCode: String): AuthOperationResult =
      AuthOperationResult.Success
    override suspend fun updatePhoneWithCredential(credential: PhoneAuthCredential): AuthOperationResult =
      AuthOperationResult.Success
    override fun signOut() {}
  }
}
