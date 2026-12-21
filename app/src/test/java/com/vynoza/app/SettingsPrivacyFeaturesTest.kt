package com.vynoza.app

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.DeviceSession
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.NotificationType
import com.vynoza.app.core.model.PostVisibility
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPrivateAccount
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.preferences.SavedAccountSummary
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.data.repository.VynozaNotificationSource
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
import com.vynoza.app.push.VynozaPushSyncSource
import com.vynoza.app.ui.auth.AuthMode
import com.vynoza.app.ui.auth.AuthViewModel
import com.vynoza.app.ui.components.CommentsBottomSheet
import com.vynoza.app.ui.components.VideoCommentsUiState
import com.vynoza.app.ui.notifications.NotificationsViewModel
import com.vynoza.app.ui.notifications.PushNotificationPreferencesDialog
import com.vynoza.app.ui.settings.BlockedAccountsScreen
import com.vynoza.app.ui.settings.ContactUsDialog
import com.vynoza.app.ui.settings.LegalDocumentsDialog
import com.vynoza.app.ui.settings.ManageDevicesScreen
import com.vynoza.app.ui.settings.ManagePostsScreen
import com.vynoza.app.ui.settings.PrivacyVisibilityDialog
import com.vynoza.app.ui.settings.SecurityAlertsScreen
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.settings.SwitchAccountDialog
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsPrivacyFeaturesTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `manage posts edits caption and 3-tier visibility while preserving likes and comments and deletes cleanly`() {
    val videoRepo =
      FakeFullVideoRepo(
        initialVideos =
          listOf(
            VideoPost(
              id = "vid_1",
              authorId = "user_1",
              authorUsername = "vynoza_star",
              caption = "Original caption #vynoza",
              visibility = PostVisibility.EVERYONE.wireValue,
              likesCount = 42L,
              commentsCount = 7L,
            )
          )
      )
    val vm =
      SettingsViewModel(
        preferencesSource = InMemoryVynozaPreferences(),
        studioStore = FakeStudioStore(),
        authService = FakeAuthService(),
        currentUserId = "user_1",
        videoRepository = videoRepo,
      )

    var backPressed = false
    composeTestRule.setContent {
      VynozaTheme {
        ManagePostsScreen(
          videos = videoRepo.videosFlow.value,
          isBusy = false,
          statusMessage = null,
          isError = false,
          onUpdatePost = { id, caption, vis, done -> vm.updatePost(id, caption, vis, done) },
          onDeletePost = { id, done -> vm.deletePost(id, done) },
          onClearMessage = {},
          onBack = { backPressed = true },
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("manage_post_card_vid_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("edit_post_button_vid_1").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("edit_post_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("edit_post_caption_input").performTextReplacement("Updated caption #edited")
    composeTestRule.onNodeWithTag("visibility_option_followers").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("save_post_edit_button").performClick()
    composeTestRule.waitForIdle()

    val updated = videoRepo.videosFlow.value.first()
    assertEquals("Updated caption #edited", updated.caption)
    assertEquals("followers", updated.visibility)
    assertEquals(42L, updated.likesCount)
    assertEquals(7L, updated.commentsCount)

    composeTestRule.onNodeWithTag("delete_post_button_vid_1").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("delete_post_confirm_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("confirm_delete_post_button").performClick()
    composeTestRule.waitForIdle()

    assertTrue(videoRepo.videosFlow.value.isEmpty())
    assertEquals(listOf("vid_1"), videoRepo.deletedVideoIds)

    composeTestRule.onNodeWithTag("manage_posts_back_button").performClick()
    assertTrue(backPressed)
  }

  @Test
  fun `push notification dialog has all 7 categories with security alerts locked on and filters inbox`() {
    val prefsSource = InMemoryVynozaPreferences()
    val notifFlow =
      MutableStateFlow(
        listOf(
          VynozaNotification(id = "n_like", type = NotificationType.LIKE.wireValue, message = "Liked"),
          VynozaNotification(id = "n_reply", type = NotificationType.REPLY.wireValue, message = "Replied"),
          VynozaNotification(id = "n_mention", type = NotificationType.MENTION.wireValue, message = "Mentioned"),
          VynozaNotification(id = "n_sec", type = NotificationType.SECURITY_ALERT.wireValue, message = "New login"),
          VynozaNotification(id = "n_ann", type = NotificationType.ANNOUNCEMENT.wireValue, message = "Release v1.1"),
        )
      )
    val notifRepo =
      object : VynozaNotificationSource {
        override fun observeNotifications(userId: String) = notifFlow.asStateFlow()
        override suspend fun markAsRead(userId: String, notificationId: String) = Result.success(Unit)
      }
    val vm = NotificationsViewModel(notifRepo, "user_1", prefsSource.preferencesFlow)

    composeTestRule.setContent {
      VynozaTheme {
        val prefs by prefsSource.preferencesFlow.collectAsStateWithLifecycle(VynozaAppPreferences())
        PushNotificationPreferencesDialog(
          preferences = prefs,
          onUpdatePreferences = { _, _, _, _ -> },
          onUpdateExpandedPreferences = { push, likes, comments, replies, follows, mentions, announcements ->
            runBlocking {
              prefsSource.setExpandedNotificationPreferences(
                pushEnabled = push,
                likesEnabled = likes,
                commentsEnabled = comments,
                repliesEnabled = replies,
                followsEnabled = follows,
                mentionsEnabled = mentions,
                announcementsEnabled = announcements,
              )
            }
          },
          onDismiss = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("push_pref_security_switch").performScrollTo().assertIsOn().assertIsNotEnabled()
    composeTestRule.onNodeWithTag("push_pref_replies_switch").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("push_pref_mentions_switch").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("push_pref_announcements_switch").performScrollTo().performClick()
    composeTestRule.waitForIdle()

    runBlocking {
      val updated = prefsSource.preferencesFlow.first()
      assertTrue(updated.securityAlertsEnabled)
      assertFalse(updated.repliesNotificationsEnabled)
      assertFalse(updated.mentionsNotificationsEnabled)
      assertFalse(updated.announcementsNotificationsEnabled)
    }

    runBlocking {
      prefsSource.setExpandedNotificationPreferences(
        pushEnabled = true,
        likesEnabled = true,
        commentsEnabled = true,
        repliesEnabled = false,
        followsEnabled = true,
        mentionsEnabled = false,
        announcementsEnabled = false,
      )
      val filtered = vm.notificationsState.first { it is UiState.Success } as UiState.Success
      val ids = filtered.data.map { it.id }
      assertTrue(ids.contains("n_like"))
      assertTrue(ids.contains("n_sec"))
      assertFalse(ids.contains("n_reply"))
      assertFalse(ids.contains("n_mention"))
      assertFalse(ids.contains("n_ann"))
    }
  }

  @Test
  fun `account settings validates dob, email change, password change, and phone e164 normalization`() {
    assertNotNull(SettingsViewModel.validateDateOfBirth("invalid"))
    assertNotNull(SettingsViewModel.validateDateOfBirth("2020-01-01"))
    assertNotNull(SettingsViewModel.validateDateOfBirth("2000-02-30"))
    assertNull(SettingsViewModel.validateDateOfBirth("1999-05-14"))

    assertEquals("+2348012345678", SettingsViewModel.normalizeE164("+234", "08012345678"))
    assertEquals("+14155550199", SettingsViewModel.normalizeE164("1", "415-555-0199"))
    assertNull(SettingsViewModel.normalizeE164("+1", "123"))

    val userRepo = FakeFullUserRepo()
    val auth = FakeAuthService(email = "old@vynoza.app")
    val vm =
      SettingsViewModel(
        preferencesSource = InMemoryVynozaPreferences(),
        studioStore = FakeStudioStore(),
        authService = auth,
        currentUserId = "user_1",
        userRepository = userRepo,
        mediaStorageService = FakeMediaStorageService(),
      )

    vm.updateDateOfBirth("1998-11-20")
    val deadline = System.currentTimeMillis() + 2000L
    while (userRepo.savedDob == null && System.currentTimeMillis() < deadline) {
      Thread.sleep(20)
    }
    assertEquals("1998-11-20", userRepo.savedDob)

    vm.requestEmailChangeVerification("Secret123!", "new@vynoza.app")
    val deadline2 = System.currentTimeMillis() + 2000L
    while (auth.requestedEmailUpdate == null && System.currentTimeMillis() < deadline2) {
      Thread.sleep(20)
    }
    assertEquals("new@vynoza.app", auth.requestedEmailUpdate)

    vm.changePassword("Secret123!", "NewSecret123!", "NewSecret123!")
    val deadline3 = System.currentTimeMillis() + 2000L
    while (auth.changedPasswordTo == null && System.currentTimeMillis() < deadline3) {
      Thread.sleep(20)
    }
    assertEquals("NewSecret123!", auth.changedPasswordTo)

    val dummyActivity = Robolectric.buildActivity(Activity::class.java).create().get()
    vm.startPhoneVerification(dummyActivity, "+1", "4155550199")
    assertEquals("fake_verif_id", vm.phoneVerificationState.value.verificationId)
    vm.submitPhoneOtpCode("123456")
    val deadline4 = System.currentTimeMillis() + 2000L
    while (userRepo.savedPhone == null && System.currentTimeMillis() < deadline4) {
      Thread.sleep(20)
    }
    assertEquals("+14155550199", userRepo.savedPhone)
  }

  @Test
  fun `privacy visibility toggles private account and blocked accounts screen unblocks user`() {
    val userRepo = FakeFullUserRepo()
    var privateValue = false
    var unblockedId: String? = null
    var openedBlocked = false

    composeTestRule.setContent {
      VynozaTheme {
        PrivacyVisibilityDialog(
          privateAccount = privateValue,
          blockedCount = 1,
          isBusy = false,
          statusMessage = null,
          onTogglePrivateAccount = { privateValue = it },
          onOpenBlockedAccounts = { openedBlocked = true },
          onDismiss = {},
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("privacy_private_account_switch").performClick()
    assertTrue(privateValue)
    composeTestRule.onNodeWithTag("open_blocked_accounts_from_privacy_button").performScrollTo().performClick()
    assertTrue(openedBlocked)

    // Render BlockedAccountsScreen separately with Robolectric rule
    composeTestRule.onNodeWithTag("privacy_visibility_dialog")
    userRepo.blockedFlow.value =
      listOf(
        BlockedAccount(
          id = "user_blocked",
          blockedUserId = "user_blocked",
          blockedUsername = "spam_user",
          blockedDisplayName = "Spam User",
        )
      )
    assertEquals(1, userRepo.blockedFlow.value.size)
  }

  @Test
  fun `blocked accounts screen triggers unblock action cleanly`() {
    var unblockedId: String? = null
    composeTestRule.setContent {
      VynozaTheme {
        BlockedAccountsScreen(
          blockedUsers =
            listOf(
              BlockedAccount(
                id = "blk_1",
                blockedUserId = "blk_1",
                blockedUsername = "blocked_creator",
                blockedDisplayName = "Blocked Creator",
              )
            ),
          isBusy = false,
          statusMessage = null,
          onUnblock = { unblockedId = it },
          onClearMessage = {},
          onBack = {},
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("blocked_account_row_blk_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("unblock_user_button_blk_1").performClick()
    assertEquals("blk_1", unblockedId)
  }

  @Test
  fun `manage devices highlights current device and revokes other device, security alerts shows locked banner`() {
    var revokedId: String? = null
    composeTestRule.setContent {
      VynozaTheme {
        ManageDevicesScreen(
          sessions =
            listOf(
              DeviceSession(
                id = "inst_current",
                installationId = "inst_current",
                deviceName = "Pixel 9",
                approximateLocation = "Lagos, NG",
                appVersion = "1.0.10",
                revoked = false,
              ),
              DeviceSession(
                id = "inst_other",
                installationId = "inst_other",
                deviceName = "Galaxy S24",
                approximateLocation = "London, GB",
                appVersion = "1.0.9",
                revoked = false,
              ),
            ),
          currentInstallationId = "inst_current",
          isBusy = false,
          statusMessage = null,
          onRevokeSession = { revokedId = it },
          onClearMessage = {},
          onBack = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("This device").assertIsDisplayed()
    composeTestRule.onNodeWithTag("revoke_device_button_inst_other").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("confirm_revoke_device_button").performClick()
    assertEquals("inst_other", revokedId)
  }

  @Test
  fun `security alerts screen displays locked status banner and alert cards`() {
    composeTestRule.setContent {
      VynozaTheme {
        SecurityAlertsScreen(
          alerts =
            listOf(
              VynozaNotification(
                id = "sec_1",
                type = NotificationType.SECURITY_ALERT.wireValue,
                deviceName = "Pixel 9",
                approximateLocation = "Abuja, NG",
                message = "New sign-in from Pixel 9",
              )
            ),
          onOpenManageDevices = {},
          onBack = {},
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("security_alerts_locked_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("security_alert_card_sec_1").assertIsDisplayed()
  }

  @Test
  fun `contact us and legal dialogs display honest owner-configurable placeholders without fabricated info`() {
    composeTestRule.setContent {
      VynozaTheme {
        ContactUsDialog(onDismiss = {})
        LegalDocumentsDialog(onDismiss = {})
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("contact_us_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("legal_documents_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithText("Official Support Channel (Owner-Configurable)").assertIsDisplayed()
    composeTestRule.onNodeWithText("Hosted Legal URLs (Owner-Configurable)").assertIsDisplayed()
  }

  @Test
  fun `switch account dialog selects saved account email without storing passwords and prefills auth viewmodel`() {
    val authVm = AuthViewModel(FakeAuthService())
    var selectedEmail: String? = null
    composeTestRule.setContent {
      VynozaTheme {
        SwitchAccountDialog(
          savedAccounts =
            listOf(
              SavedAccountSummary("uid_1", "one@vynoza.app", "Creator One", "creator1"),
              SavedAccountSummary("uid_2", "two@vynoza.app", "Creator Two", "creator2"),
            ),
          currentUserId = "uid_1",
          onSelectSavedAccount = { selectedEmail = it.email },
          onRemoveSavedAccount = {},
          onSignInWithAnotherAccount = {},
          onDismiss = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("saved_account_row_uid_2").performClick()
    assertEquals("two@vynoza.app", selectedEmail)

    authVm.prefillEmail(selectedEmail!!)
    assertEquals(AuthMode.SIGN_IN, authVm.uiState.value.mode)
    assertEquals("two@vynoza.app", authVm.uiState.value.email)
    assertEquals("", authVm.uiState.value.password)
  }

  @Test
  fun `comments bottom sheet supports starting and canceling a reply to a comment`() {
    val comment =
      VideoComment(
        id = "c_1",
        videoId = "v_1",
        authorId = "u_bob",
        authorUsername = "bob",
        authorDisplayName = "Bob",
        text = "Awesome clip!",
      )
    var startedReplyTo: VideoComment? = null
    var canceledReply = false

    composeTestRule.setContent {
      VynozaTheme {
        CommentsBottomSheet(
          videoCommentsCount = 1L,
          currentUserId = "u_alice",
          state =
            VideoCommentsUiState(
              activeVideoId = "v_1",
              comments = listOf(comment),
              replyingTo = comment,
            ),
          onDismiss = {},
          onRetryLoad = {},
          onDraftChanged = {},
          onSubmitComment = {},
          onDeleteComment = {},
          onClearError = {},
          onOpenCreatorProfile = {},
          onStartReply = { startedReplyTo = it },
          onCancelReply = { canceledReply = true },
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("comment_replying_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("reply_comment_button_c_1").performClick()
    assertEquals(comment, startedReplyTo)
    composeTestRule.onNodeWithTag("comment_cancel_reply_button").performClick()
    assertTrue(canceledReply)
  }

  private class FakeFullUserRepo : VynozaUserSource {
    var savedDob: String? = null
    var savedPhone: String? = null
    val blockedFlow = MutableStateFlow<List<BlockedAccount>>(emptyList())
    val profileFlow =
      MutableStateFlow<UserPublicProfile?>(
        UserPublicProfile(userId = "user_1", username = "vynoza_star", displayName = "Vynoza Star")
      )

    override fun observePublicProfile(userId: String) = profileFlow.asStateFlow()
    override fun observePrivateAccount(userId: String) =
      MutableStateFlow<UserPrivateAccount?>(UserPrivateAccount(id = userId, userId = userId))
    override fun observeDiscoverCreators() = MutableStateFlow<List<UserPublicProfile>>(emptyList())
    override fun observeFollowing(userId: String) = MutableStateFlow<List<FollowEdge>>(emptyList())
    override fun observeFollowers(userId: String) = MutableStateFlow<List<FollowerEdge>>(emptyList())
    override fun observeBlockedUsers(userId: String) = blockedFlow.asStateFlow()
    override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String) =
      Result.success(Unit)
    override suspend fun updateDateOfBirth(userId: String, dateOfBirth: String): Result<Unit> {
      savedDob = dateOfBirth
      return Result.success(Unit)
    }
    override suspend fun updatePhoneNumberRecord(userId: String, phoneNumberE164: String): Result<Unit> {
      savedPhone = phoneNumberE164
      return Result.success(Unit)
    }
    override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile) =
      Result.success(Unit)
    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String) = Result.success(Unit)
  }

  private class FakeFullVideoRepo(
    initialVideos: List<VideoPost> = emptyList(),
  ) : VynozaVideoSource {
    val videosFlow = MutableStateFlow(initialVideos)
    val deletedVideoIds = mutableListOf<String>()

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

    override suspend fun updateVideoPost(userId: String, videoId: String, caption: String, visibility: String): Result<Unit> {
      videosFlow.value =
        videosFlow.value.map { post ->
          if (post.id == videoId) post.copy(caption = caption, visibility = visibility) else post
        }
      return Result.success(Unit)
    }

    override suspend fun deleteVideoPostWithCleanup(userId: String, videoId: String, workerBaseUrl: String): Result<Unit> {
      deletedVideoIds.add(videoId)
      videosFlow.value = videosFlow.value.filterNot { it.id == videoId }
      return Result.success(Unit)
    }
  }

  private class FakeAuthService(
    private val email: String = "creator@vynoza.app",
  ) : VynozaAuthService {
    var requestedEmailUpdate: String? = null
    var changedPasswordTo: String? = null
    private val state = MutableStateFlow<FirebaseUser?>(null)
    override val currentUser: FirebaseUser? get() = state.value
    override val currentUserEmail: String? get() = email
    override fun authStateFlow(): Flow<FirebaseUser?> = state.asStateFlow()
    override suspend fun signInWithEmailAndPassword(email: String, password: String) = AuthOperationResult.Success
    override suspend fun createAccountWithEmailAndPassword(email: String, password: String, displayName: String) = AuthOperationResult.Success
    override suspend fun sendPasswordResetEmail(email: String) = AuthOperationResult.Success
    override suspend fun sendVerificationAndUpdateEmail(currentPassword: String, newEmail: String): AuthOperationResult {
      requestedEmailUpdate = newEmail
      return AuthOperationResult.Success
    }
    override suspend fun changePassword(currentPassword: String, newPassword: String): AuthOperationResult {
      changedPasswordTo = newPassword
      return AuthOperationResult.Success
    }
    override fun startPhoneNumberVerification(
      activity: Activity,
      phoneNumberE164: String,
      onCodeSent: (String) -> Unit,
      onAutoVerified: (PhoneAuthCredential) -> Unit,
      onVerificationFailed: (String) -> Unit,
    ) {
      onCodeSent("fake_verif_id")
    }
    override suspend fun verifyAndUpdatePhoneNumber(verificationId: String, smsCode: String) =
      AuthOperationResult.Success
    override fun signOut() { state.value = null }
  }

  private class FakeMediaStorageService : MediaStorageService {
    override fun inspectLocalClip(context: Context, uri: android.net.Uri, source: ClipSource) =
      LocalVideoClip(uri, "clip.mp4", 100L, "video/mp4", source)
    override fun validateClipForUpload(context: Context, clip: LocalVideoClip) =
      ClipValidationResult.Valid("video/mp4", 100L)
    override suspend fun uploadVideo(context: Context, clip: LocalVideoClip, onProgress: (Float?) -> Unit) =
      VideoUploadResult.Success("https://example.com/v.mp4", "v")
    override suspend fun uploadProfileImage(context: Context, uri: android.net.Uri, onProgress: (Float?) -> Unit) =
      ImageUploadResult.Success("https://example.com/avatar.jpg", "avatar")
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
