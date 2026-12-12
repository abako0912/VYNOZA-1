package com.vynoza.app

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.sun.net.httpserver.HttpServer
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
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.service.ClipValidationResult
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.data.service.FirebaseVynozaAuthService
import com.vynoza.app.data.service.ImageUploadResult
import com.vynoza.app.data.service.LocalVideoClip
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.ui.components.CommentsBottomSheet
import com.vynoza.app.ui.components.VideoCommentsUiState
import com.vynoza.app.ui.discover.DiscoverViewModel
import com.vynoza.app.ui.home.HomeViewModel
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.settings.AccountSettingsDialog
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProfileUploadAndPhoneVerificationTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `profile image upload request targets image endpoint with unsigned avatar preset and preserves video preset`() {
    assertEquals("idkq3e9l", CloudinaryMediaStorageService.CLOUDINARY_CLOUD_NAME)
    assertEquals("vynoza_avatars", CloudinaryMediaStorageService.CLOUDINARY_AVATAR_PRESET)
    assertEquals("vynoza/avatars", CloudinaryMediaStorageService.CLOUDINARY_AVATAR_FOLDER)
    assertEquals(
      "https://api.cloudinary.com/v1_1/idkq3e9l/image/upload",
      CloudinaryMediaStorageService.CLOUDINARY_IMAGE_UPLOAD_ENDPOINT,
    )
    assertEquals("vynoza_videos", CloudinaryMediaStorageService.CLOUDINARY_UPLOAD_PRESET)
    assertEquals("vynoza/videos", CloudinaryMediaStorageService.CLOUDINARY_UPLOAD_FOLDER)

    val service = CloudinaryMediaStorageService()
    val dummyBody = ByteArray(16).toRequestBody(null)
    val avatarRequest = service.buildUnsignedAvatarUploadRequest("vynoza_avatar.jpg", dummyBody)
    assertEquals("https://api.cloudinary.com/v1_1/idkq3e9l/image/upload", avatarRequest.url.toString())
    assertNull(avatarRequest.header("Authorization"))

    val multipart = avatarRequest.body as okhttp3.MultipartBody
    val wireBuffer = okio.Buffer()
    multipart.writeTo(wireBuffer)
    val wireText = wireBuffer.readUtf8()
    assertTrue(wireText.contains("vynoza_avatars"))
    assertTrue(wireText.contains("vynoza/avatars"))
    assertFalse(wireText.contains("vynoza_videos"))
    assertFalse(wireText.contains("api_key"))
    assertFalse(wireText.contains("signature"))
  }

  @Test
  fun `uploadProfileImage handles success and missing preset 400 clearly while rejecting non-images`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val tempPng = File(context.cacheDir, "avatar_test.png").apply {
        writeBytes(ByteArray(1024) { 0x2A })
      }
      val tempPdf = File(context.cacheDir, "doc_test.pdf").apply {
        writeBytes(ByteArray(512) { 0x11 })
      }

      var responseCode = 200
      var responseJson =
        """{"secure_url":"https://res.cloudinary.com/idkq3e9l/image/upload/v1700/vynoza/avatars/a1.png","public_id":"vynoza/avatars/a1"}"""
      var capturedBody = ""
      var requestCount = 0

      val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
      server.createContext("/v1_1/idkq3e9l/image/upload") { exchange ->
        requestCount += 1
        capturedBody = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
        val bytes = responseJson.toByteArray()
        exchange.sendResponseHeaders(responseCode, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
      }
      server.start()

      try {
        val service =
          CloudinaryMediaStorageService(
            imageUploadEndpoint = "http://127.0.0.1:${server.address.port}/v1_1/idkq3e9l/image/upload"
          )

        val rejectedPdf = service.uploadProfileImage(context, Uri.fromFile(tempPdf))
        assertTrue(rejectedPdf is ImageUploadResult.Error)
        assertEquals(0, requestCount)

        val okResult = service.uploadProfileImage(context, Uri.fromFile(tempPng))
        assertTrue(okResult is ImageUploadResult.Success)
        okResult as ImageUploadResult.Success
        assertEquals(
          "https://res.cloudinary.com/idkq3e9l/image/upload/v1700/vynoza/avatars/a1.png",
          okResult.secureUrl,
        )
        assertTrue(capturedBody.contains("vynoza_avatars"))
        assertTrue(capturedBody.contains("vynoza/avatars"))

        responseCode = 400
        responseJson = """{"error":{"message":"Upload preset not found"}}"""
        val missingPresetResult = service.uploadProfileImage(context, Uri.fromFile(tempPng))
        assertTrue(missingPresetResult is ImageUploadResult.Error)
        val errMsg = (missingPresetResult as ImageUploadResult.Error).message
        assertTrue(errMsg.contains("vynoza_avatars"))
        assertTrue(errMsg.contains("idkq3e9l"))
        assertFalse(errMsg.contains("vynoza_videos"))
      } finally {
        server.stop(0)
        tempPng.delete()
        tempPdf.delete()
      }
    }

  @Test
  fun `settings viewmodel persists uploaded avatar url and does not save when upload fails`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val userRepo = TestAvatarUserRepo()
    val storage = ConfigurableImageStorageService()
    val vm =
      SettingsViewModel(
        preferencesSource = InMemoryVynozaPreferences(),
        studioStore = FakeStudioStore(),
        authService = FakePhoneAuthService(),
        currentUserId = "user_alice",
        userRepository = userRepo,
        mediaStorageService = storage,
      )

    storage.nextResult =
      ImageUploadResult.Error("Cloudinary upload failed (400): Upload preset not found")
    var successCallbacks = 0
    vm.uploadAndSaveAvatar(context, Uri.parse("file:///tmp/avatar.jpg")) { successCallbacks += 1 }
    waitUntil { !vm.isAccountActionBusy.value && vm.accountActionMessage.value != null }
    assertTrue(vm.accountActionIsError.value)
    assertNull(userRepo.lastUpdatedAvatarUrl)
    assertEquals(0, successCallbacks)

    val uploadedUrl = "https://res.cloudinary.com/idkq3e9l/image/upload/v2/vynoza/avatars/alice.jpg"
    storage.nextResult = ImageUploadResult.Success(uploadedUrl, "vynoza/avatars/alice")
    vm.uploadAndSaveAvatar(context, Uri.parse("file:///tmp/avatar.jpg")) { successCallbacks += 1 }
    waitUntil { !vm.isAccountActionBusy.value && userRepo.lastUpdatedAvatarUrl == uploadedUrl }
    assertFalse(vm.accountActionIsError.value)
    assertEquals(uploadedUrl, userRepo.profileFlow.value?.avatarUrl)
    assertEquals(1, successCallbacks)
  }

  @Test
  fun `profile photo update refreshes across home, discover, profile, and existing comments`() {
    val initialAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/old_alice.jpg"
    val updatedAvatar = "https://res.cloudinary.com/idkq3e9l/image/upload/v2/new_alice.jpg"
    val userRepo = TestAvatarUserRepo(initialAvatarUrl = initialAvatar)
    val videoRepo =
      TestAvatarVideoRepo(
        videos =
          listOf(
            VideoPost(
              id = "vid_own",
              authorId = "user_alice",
              authorUsername = "alice",
              caption = "My clip",
              playbackUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/v1/my_clip.mp4",
            )
          )
      )

    val homeVm = HomeViewModel(videoRepo, userRepo, "user_alice")
    val discoverVm = DiscoverViewModel(userRepo, videoRepo, "user_alice")
    val profileVm = ProfileViewModel(userRepo, videoRepo, "user_alice")

    val staleComment =
      VideoComment(
        id = "c_old",
        videoId = "vid_own",
        authorId = "user_alice",
        authorUsername = "alice",
        authorDisplayName = "Alice",
        authorAvatarUrl = initialAvatar,
        text = "Posted before avatar change",
      )

    composeTestRule.setContent {
      VynozaTheme {
        val homeState by homeVm.feedState.collectAsStateWithLifecycle()
        val discoverState by discoverVm.discoverState.collectAsStateWithLifecycle()
        val profileState by profileVm.profileState.collectAsStateWithLifecycle()
        val currentProfile = (profileState as? UiState.Success)?.data?.profile
        Column {
          CommentsBottomSheet(
            videoCommentsCount = 1L,
            currentUserId = "user_alice",
            state = VideoCommentsUiState(activeVideoId = "vid_own", comments = listOf(staleComment)),
            onDismiss = {},
            onRetryLoad = {},
            onDraftChanged = {},
            onSubmitComment = {},
            onDeleteComment = {},
            onClearError = {},
            currentUserProfile = currentProfile,
            creatorProfiles =
              (homeState as? UiState.Success)?.data?.creatorProfiles
                ?: (discoverState as? UiState.Success)?.data?.creatorProfiles.orEmpty(),
          )
        }
      }
    }

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
      homeVm.feedState.value is UiState.Success &&
        discoverVm.discoverState.value is UiState.Success &&
        profileVm.profileState.value is UiState.Success
    }

    val homeInitial = (homeVm.feedState.value as UiState.Success).data
    assertEquals(initialAvatar, homeInitial.creatorProfiles["user_alice"]?.avatarUrl)
    assertEquals(initialAvatar, homeInitial.currentUserProfile?.avatarUrl)

    val discoverInitial = (discoverVm.discoverState.value as UiState.Success).data
    assertEquals(initialAvatar, discoverInitial.creatorProfiles["user_alice"]?.avatarUrl)
    assertEquals(initialAvatar, discoverInitial.currentUserProfile?.avatarUrl)

    val profileInitial = (profileVm.profileState.value as UiState.Success).data
    assertEquals(initialAvatar, profileInitial.profile?.avatarUrl)

    userRepo.profileFlow.value = userRepo.profileFlow.value?.copy(avatarUrl = updatedAvatar)

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
      val h = (homeVm.feedState.value as? UiState.Success)?.data?.currentUserProfile?.avatarUrl
      val d = (discoverVm.discoverState.value as? UiState.Success)?.data?.currentUserProfile?.avatarUrl
      val p = (profileVm.profileState.value as? UiState.Success)?.data?.profile?.avatarUrl
      h == updatedAvatar && d == updatedAvatar && p == updatedAvatar
    }

    val homeUpdated = (homeVm.feedState.value as UiState.Success).data
    assertEquals(updatedAvatar, homeUpdated.creatorProfiles["user_alice"]?.avatarUrl)
    val discoverUpdated = (discoverVm.discoverState.value as UiState.Success).data
    assertEquals(updatedAvatar, discoverUpdated.creatorProfiles["user_alice"]?.avatarUrl)
    val profileUpdated = (profileVm.profileState.value as UiState.Success).data
    assertEquals(updatedAvatar, profileUpdated.profile?.avatarUrl)

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithContentDescription("Alice avatar").assertIsDisplayed()
    composeTestRule.onNodeWithTag("comment_avatar_c_old").assertIsDisplayed()
  }

  @Test
  fun `phone verification handles BILLING_NOT_ENABLED cleanly without marking number verified`() {
    val genericBillingError =
      FirebaseVynozaAuthService.mapFirebaseAuthError(
        FirebaseException("An internal error has occurred. [ BILLING_NOT_ENABLED ]"),
        "Phone verification failed.",
      )
    assertEquals(FirebaseVynozaAuthService.BILLING_NOT_ENABLED_FRIENDLY_MESSAGE, genericBillingError)

    val codedBillingError =
      FirebaseVynozaAuthService.mapFirebaseAuthError(
        FirebaseAuthException("ERROR_BILLING_NOT_ENABLED", "BILLING_NOT_ENABLED"),
        "Phone verification failed.",
      )
    assertEquals(FirebaseVynozaAuthService.BILLING_NOT_ENABLED_FRIENDLY_MESSAGE, codedBillingError)

    val userRepo = TestAvatarUserRepo()
    val authService = FakePhoneAuthService(failWithMessage = "An internal error has occurred. [ BILLING_NOT_ENABLED ]")
    val vm =
      SettingsViewModel(
        preferencesSource = InMemoryVynozaPreferences(),
        studioStore = FakeStudioStore(),
        authService = authService,
        currentUserId = "user_alice",
        userRepository = userRepo,
      )
    val activity = Robolectric.buildActivity(Activity::class.java).create().get()
    vm.startPhoneVerification(activity, "+1", "4155550199")

    val state = vm.phoneVerificationState.value
    assertTrue(state.isError)
    assertFalse(state.completed)
    assertFalse(state.isSendingCode)
    assertNull(state.verificationId)
    assertEquals(FirebaseVynozaAuthService.BILLING_NOT_ENABLED_FRIENDLY_MESSAGE, state.statusMessage)
    assertNull(userRepo.savedPhone)
    assertNull(vm.liveAccountPhone.value)

    composeTestRule.setContent {
      VynozaTheme {
        AccountSettingsDialog(
          profile = userRepo.profileFlow.value,
          privateAccount = UserPrivateAccount(id = "user_alice", userId = "user_alice"),
          accountEmail = "alice@vynoza.app",
          accountPhone = vm.liveAccountPhone.value,
          isSendingPasswordReset = false,
          accountActionMessage = null,
          accountActionIsError = false,
          phoneVerificationState = state,
          onSendPasswordReset = {},
          onStartPhoneOtp = { _, _, _ -> },
          onSubmitPhoneOtp = {},
          onResetPhoneOtp = {},
          onDismiss = {},
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("account_phone_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("phone_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("phone_country_code_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("phone_local_number_input").performTextReplacement("4155550199")
    composeTestRule.onNodeWithTag("send_phone_otp_button").assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("phone_verification_status")
      .performScrollTo()
      .assertTextContains("billing is not enabled", substring = true, ignoreCase = true)
  }

  private fun waitUntil(timeoutMs: Long = 2_000L, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition() && System.currentTimeMillis() < deadline) {
      Thread.sleep(20L)
    }
    assertTrue("Timed out waiting for condition", condition())
  }

  private class ConfigurableImageStorageService : MediaStorageService {
    var nextResult: ImageUploadResult = ImageUploadResult.Error("Not configured")
    override fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource) =
      LocalVideoClip(uri, "clip.mp4", 100L, "video/mp4", source)
    override fun validateClipForUpload(context: Context, clip: LocalVideoClip) =
      ClipValidationResult.Valid("video/mp4", 100L)
    override suspend fun uploadVideo(context: Context, clip: LocalVideoClip, onProgress: (Float?) -> Unit) =
      VideoUploadResult.Success("https://example.com/v.mp4", "v")
    override suspend fun uploadProfileImage(context: Context, uri: Uri, onProgress: (Float?) -> Unit) =
      nextResult
  }

  private class TestAvatarUserRepo(
    initialAvatarUrl: String? = null,
  ) : VynozaUserSource {
    var lastUpdatedAvatarUrl: String? = null
    var savedPhone: String? = null
    val profileFlow =
      MutableStateFlow<UserPublicProfile?>(
        UserPublicProfile(
          userId = "user_alice",
          username = "alice",
          displayName = "Alice",
          avatarUrl = initialAvatarUrl,
        )
      )

    override fun observePublicProfile(userId: String) = profileFlow.asStateFlow()
    override fun observePrivateAccount(userId: String) =
      MutableStateFlow<UserPrivateAccount?>(UserPrivateAccount(id = userId, userId = userId))
    override fun observeDiscoverCreators() = MutableStateFlow<List<UserPublicProfile>>(emptyList())
    override fun observeFollowing(userId: String) = MutableStateFlow<List<FollowEdge>>(emptyList())
    override fun observeFollowers(userId: String) = MutableStateFlow<List<FollowerEdge>>(emptyList())
    override fun observeBlockedUsers(userId: String) = MutableStateFlow<List<BlockedAccount>>(emptyList())
    override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String) =
      Result.success(Unit)
    override suspend fun updateAvatarUrl(userId: String, avatarUrl: String?): Result<Unit> {
      lastUpdatedAvatarUrl = avatarUrl
      profileFlow.value = profileFlow.value?.copy(avatarUrl = avatarUrl)
      return Result.success(Unit)
    }
    override suspend fun updateDateOfBirth(userId: String, dateOfBirth: String) = Result.success(Unit)
    override suspend fun updatePhoneNumberRecord(userId: String, phoneNumberE164: String): Result<Unit> {
      savedPhone = phoneNumberE164
      return Result.success(Unit)
    }
    override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile) =
      Result.success(Unit)
    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String) = Result.success(Unit)
  }

  private class TestAvatarVideoRepo(
    videos: List<VideoPost> = emptyList(),
  ) : VynozaVideoSource {
    private val videosFlow = MutableStateFlow(videos)
    override fun observePublicFeed() = videosFlow.asStateFlow()
    override fun observeUserVideos(userId: String) = videosFlow.asStateFlow()
    override fun observeUserPublicVideos(userId: String, limit: Long) = videosFlow.asStateFlow()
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
    override suspend fun getVideoById(videoId: String) =
      Result.success(videosFlow.value.firstOrNull { it.id == videoId })
  }

  private class FakePhoneAuthService(
    private val failWithMessage: String? = null,
  ) : VynozaAuthService {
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
    ) {
      if (failWithMessage != null) {
        onVerificationFailed(failWithMessage)
      } else {
        onCodeSent("verif_123")
      }
    }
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
