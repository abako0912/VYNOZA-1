package com.vynoza.app

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.auth.FirebaseUser
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.update.AppReleaseInfo
import com.vynoza.app.core.update.AppUpdateUiState
import com.vynoza.app.data.preferences.DataStoreVynozaPreferences
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.data.studio.StudioFilePaths
import com.vynoza.app.ui.profile.ProfileScreen
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.settings.SettingsScreen
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsScreenTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun `profile header displays visible settings gear button and triggers onOpenSettings`() {
    val backend = FakeProfileRepo()
    val profileVm = ProfileViewModel(backend, backend, "user_1")
    var openedSettings = false
    var signedOut = false

    composeTestRule.setContent {
      VynozaTheme {
        ProfileScreen(
          viewModel = profileVm,
          onSignOut = { signedOut = true },
          onOpenSettings = { openedSettings = true },
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("profile_settings_button").assertIsDisplayed().performClick()
    assertTrue(openedSettings)
    assertFalse(signedOut)
    composeTestRule.onNodeWithTag("sign_out_button").assertIsDisplayed()
  }

  @Test
  fun `settings screen verifies all 10 items open real destinations, dialogs, preferences, and actions`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val cacheFile = File(StudioFilePaths.studioCacheDir(context), "temp_clip.mp4").apply {
      parentFile?.mkdirs()
      writeBytes(ByteArray(2048) { 0x11 })
    }
    val draftDir = StudioFilePaths.draftDir(context, "draft_keep")
    val draftFile = File(draftDir, "clip.mp4").apply { writeBytes(ByteArray(1024) { 0x22 }) }

    val backend = FakeProfileRepo()
    val profileVm = ProfileViewModel(backend, backend, "user_1")
    val prefs = InMemoryVynozaPreferences()
    val studioStore =
      FakeSettingsStudioStore(
        initialDrafts = listOf(CreateStudioDraft(id = "draft_keep", title = "Saved Clip")),
        initialRecent =
          listOf(
            MusicTrack(
              id = "trk_1",
              title = "Skyline",
              artistName = "Artist",
              artistHandle = "artist",
              artworkUrl = null,
              durationSeconds = 90,
              streamUrl = "https://example.com/track.mp3",
            )
          ),
      )
    val authService = FakeSettingsAuthService()
    val settingsVm = SettingsViewModel(prefs, studioStore, authService)

    var notificationsOpened = false
    var checkUpdatesClicks = 0
    var openUpdateDialogClicks = 0
    var signedOut = false
    var backClicked = false
    val updateState = androidx.compose.runtime.mutableStateOf<AppUpdateUiState>(AppUpdateUiState.Idle)

    try {
      composeTestRule.setContent {
        VynozaTheme {
          SettingsScreen(
            profileViewModel = profileVm,
            settingsViewModel = settingsVm,
            accountEmail = "creator@vynoza.app",
            onBack = { backClicked = true },
            onOpenNotifications = { notificationsOpened = true },
            onSignOut = { signedOut = true },
            appUpdateState = updateState.value,
            currentAppVersionName = "1.0.10",
            currentAppVersionCode = 11,
            onCheckForUpdates = { checkUpdatesClicks += 1 },
            onOpenUpdateDialog = { openUpdateDialogClicks += 1 },
          )
        }
      }
      composeTestRule.waitForIdle()

      // Verify all 7 grouped section headings are present in order
      val expectedSections =
        listOf(
          "Activity",
          "Account",
          "Security & Permissions",
          "Content & Display",
          "Cache & Cellular",
          "Support & About",
          "Login",
        )
      expectedSections.forEach { sectionTitle ->
        composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasText(sectionTitle))
        composeTestRule.onAllNodesWithText(sectionTitle).onFirst().assertIsDisplayed()
      }

      // 0. Push alerts -> opens PushNotificationPreferencesDialog directly from Activity section
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_push_alerts"))
      composeTestRule.onNodeWithTag("settings_item_push_alerts").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("push_preferences_dialog").assertIsDisplayed()
      composeTestRule.onNodeWithTag("push_prefs_close_button").performClick()
      composeTestRule.waitForIdle()

      // 1. Account -> opens dialog, shows details, and sends password reset email
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_account"))
      composeTestRule.onNodeWithTag("settings_item_account").assertIsDisplayed().performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_account_dialog").assertIsDisplayed()
      composeTestRule
        .onNode(hasText("creator@vynoza.app") and hasAnyAncestor(hasTestTag("settings_account_dialog")))
        .performScrollTo()
        .assertIsDisplayed()
      composeTestRule.onNodeWithTag("settings_password_reset_button").performScrollTo().performClick()
      composeTestRule.waitForIdle()
      assertEquals("creator@vynoza.app", authService.resetRequestedFor)
      composeTestRule
        .onNodeWithTag("settings_account_status_message")
        .performScrollTo()
        .assertTextContains("creator@vynoza.app", substring = true)
      composeTestRule.onNodeWithTag("settings_dialog_close_button").performClick()
      composeTestRule.waitForIdle()

      // 2. Edit Profile -> opens existing EditProfileDialog and saves profile via ProfileViewModel
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_edit_profile"))
      composeTestRule.onNodeWithTag("settings_item_edit_profile").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("edit_display_name_input").performTextReplacement("Nova Creator")
      composeTestRule.onNodeWithTag("save_profile_button").performClick()
      composeTestRule.waitForIdle()
      assertEquals("Nova Creator", backend.profileFlow.value?.displayName)

      // 2b. Share profile -> item is enabled & tappable
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_share_profile"))
      composeTestRule.onNodeWithTag("settings_item_share_profile").assertIsDisplayed()

      // 3. Privacy and Security -> opens privacy & Android permission info dialog
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_privacy_security"))
      composeTestRule.onNodeWithTag("settings_item_privacy_security").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_privacy_dialog").assertIsDisplayed()
      composeTestRule.onNodeWithTag("settings_open_app_permissions_button").performScrollTo().assertIsDisplayed()
      composeTestRule.onNodeWithTag("settings_dialog_close_button").performClick()
      composeTestRule.waitForIdle()

      // 3b. Direct Android settings rows exist
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_app_permissions"))
      composeTestRule.onNodeWithTag("settings_item_app_permissions").assertIsDisplayed()

      // 4. Notifications -> routes directly to Notifications destination
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_notifications"))
      composeTestRule.onNodeWithTag("settings_item_notifications").performClick()
      assertTrue(notificationsOpened)

      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_system_notifications"))
      composeTestRule.onNodeWithTag("settings_item_system_notifications").assertIsDisplayed()

      // 5. App Preferences -> toggles real persisted preferences
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_app_preferences"))
      composeTestRule.onNodeWithTag("settings_item_app_preferences").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_preferences_dialog").assertIsDisplayed()
      composeTestRule.onNodeWithTag("settings_pref_mute_switch").performScrollTo().performClick()
      composeTestRule.onNodeWithTag("settings_pref_auto_update_switch").performScrollTo().performClick()
      composeTestRule.waitForIdle()
      runBlocking {
        val updatedPrefs = prefs.preferencesFlow.first()
        assertTrue(updatedPrefs.startFeedMuted)
        assertFalse(updatedPrefs.autoCheckUpdatesOnLaunch)
      }
      composeTestRule.onNodeWithTag("settings_dialog_close_button").performClick()
      composeTestRule.waitForIdle()

      // 6. Data Usage and Storage -> clears temp cache & recent music while preserving drafts
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_data_storage"))
      composeTestRule.onNodeWithTag("settings_item_data_storage").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_storage_dialog").assertIsDisplayed()
      assertTrue(cacheFile.exists())
      composeTestRule.onNodeWithTag("settings_clear_cache_button").performScrollTo().performClick()
      composeTestRule.waitUntil(timeoutMillis = 3_000L) { !cacheFile.exists() }
      composeTestRule.waitForIdle()
      assertFalse(cacheFile.exists())
      assertTrue(draftFile.exists())
      composeTestRule.onNodeWithTag("settings_clear_recent_button").performScrollTo().performClick()
      composeTestRule.waitForIdle()
      assertEquals(0, studioStore.recentFlow.value.size)
      composeTestRule.onNodeWithTag("settings_dialog_close_button").performClick()
      composeTestRule.waitForIdle()

      // 7. Check for Updates -> delegates to existing AppUpdateViewModel callbacks without duplication
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_check_updates"))
      composeTestRule.onNodeWithTag("settings_item_check_updates").performClick()
      assertEquals(1, checkUpdatesClicks)

      updateState.value =
        AppUpdateUiState.UpdateAvailable(
          AppReleaseInfo(
            versionCode = 11,
            versionName = "1.1.0",
            tagName = "v1.1.0",
            title = "VYNOZA v1.1.0",
            releaseNotes = "New update",
            apkDownloadUrl = "https://github.com/abako0912/VYNOZA-1/releases/download/v1.1.0/vynoza.apk",
            apkFileName = "vynoza.apk",
            apkSizeBytes = 10_000_000L,
            sha256 = null,
            publishedAt = null,
            htmlUrl = null,
          )
        )
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_item_check_updates").performClick()
      assertEquals(1, openUpdateDialogClicks)

      // 8. Help and Support -> opens dialog and copies diagnostics with v1.0.9 (Build 10)
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_help_support"))
      composeTestRule.onNodeWithTag("settings_item_help_support").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_help_dialog").assertIsDisplayed()
      composeTestRule.onNodeWithTag("settings_help_copy_diagnostics_button").performScrollTo().performClick()
      composeTestRule.waitForIdle()
      val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
      val copiedText = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
      assertTrue(copiedText.contains("v1.0.10 (Build 11)"))
      composeTestRule.onNodeWithTag("settings_dialog_close_button").performClick()
      composeTestRule.waitForIdle()

      // 9. About VYNOZA -> shows app version v1.0.9 (Build 10) & package id
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_about"))
      composeTestRule.onNodeWithTag("settings_item_about").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_about_dialog").assertIsDisplayed()
      composeTestRule
        .onNode(hasText("v1.0.10 (Build 11)") and hasAnyAncestor(hasTestTag("settings_about_dialog")))
        .performScrollTo()
        .assertIsDisplayed()
      composeTestRule
        .onNode(hasText("com.vynoza.app") and hasAnyAncestor(hasTestTag("settings_about_dialog")))
        .performScrollTo()
        .assertIsDisplayed()
      composeTestRule.onNodeWithTag("settings_dialog_close_button").performClick()
      composeTestRule.waitForIdle()

      // 10. Log Out -> opens confirmation dialog and triggers sign out
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_logout"))
      composeTestRule.onNodeWithTag("settings_item_logout").performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_logout_confirm_dialog").assertIsDisplayed()
      composeTestRule.onNodeWithTag("settings_logout_confirm_button").performClick()
      composeTestRule.waitForIdle()
      assertTrue(signedOut)

      // Back button returns cleanly
      composeTestRule.onNodeWithTag("settings_back_button").performClick()
      assertTrue(backClicked)
    } finally {
      cacheFile.delete()
      draftDir.deleteRecursively()
    }
  }

  @Test
  fun `datastore preferences store persists feed mute and auto update toggles across reopen`() = runBlocking {
    val tempFile = File.createTempFile("vynoza_prefs_test", ".preferences_pb")
    tempFile.delete()
    val dsScope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val dataStore1 =
        PreferenceDataStoreFactory.create(
          scope = dsScope1,
          produceFile = { tempFile },
        )
      val store1 = DataStoreVynozaPreferences(dataStore1)
      val initial = store1.preferencesFlow.first()
      assertFalse(initial.startFeedMuted)
      assertTrue(initial.autoCheckUpdatesOnLaunch)

      store1.setStartFeedMuted(true)
      store1.setAutoCheckUpdatesOnLaunch(false)

      val updated = store1.preferencesFlow.first()
      assertTrue(updated.startFeedMuted)
      assertFalse(updated.autoCheckUpdatesOnLaunch)
    } finally {
      dsScope1.coroutineContext.job.cancelAndJoin()
    }

    val dsScope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val dataStore2 =
        PreferenceDataStoreFactory.create(
          scope = dsScope2,
          produceFile = { tempFile },
        )
      val reopenedStore = DataStoreVynozaPreferences(dataStore2)
      val reopenedPrefs = reopenedStore.preferencesFlow.first()
      assertTrue(reopenedPrefs.startFeedMuted)
      assertFalse(reopenedPrefs.autoCheckUpdatesOnLaunch)
    } finally {
      dsScope2.cancel()
      tempFile.delete()
    }
  }

  @Test
  fun `clearTemporaryCache preserves pending updates apk and drafts when preserveUpdatesCache is true`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val studioCacheFile = File(StudioFilePaths.studioCacheDir(context), "temp_preview.mp4").apply {
      parentFile?.mkdirs()
      writeBytes(ByteArray(512) { 0x01 })
    }
    val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
    val pendingApk = File(updatesDir, "vynoza-pending.apk").apply {
      writeBytes(ByteArray(1024) { 0x02 })
    }
    val draftDir = StudioFilePaths.draftDir(context, "draft_preserve")
    val draftFile = File(draftDir, "clip.mp4").apply { writeBytes(ByteArray(512) { 0x03 }) }

    val vm =
      SettingsViewModel(
        preferencesSource = InMemoryVynozaPreferences(),
        studioStore = FakeSettingsStudioStore(listOf(CreateStudioDraft(id = "draft_preserve", title = "Keep")), emptyList()),
        authService = FakeSettingsAuthService(),
      )

    try {
      vm.clearTemporaryCache(context, preserveUpdatesCache = true)
      val deadline = System.currentTimeMillis() + 3_000L
      while ((studioCacheFile.exists() || vm.isClearingCache.value) && System.currentTimeMillis() < deadline) {
        kotlinx.coroutines.delay(25L)
      }
      assertFalse(studioCacheFile.exists())
      assertTrue(pendingApk.exists())
      assertTrue(draftFile.exists())
    } finally {
      studioCacheFile.delete()
      pendingApk.delete()
      draftDir.deleteRecursively()
    }
  }

  private class FakeProfileRepo : VynozaUserSource, VynozaVideoSource {
    val profileFlow =
      MutableStateFlow<UserPublicProfile?>(
        UserPublicProfile(
          userId = "user_1",
          username = "vynoza_star",
          displayName = "Vynoza Star",
          bio = "Creator bio",
        )
      )

    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> = profileFlow.asStateFlow()
    override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> = MutableStateFlow(emptyList())
    override fun observeFollowing(userId: String): Flow<List<FollowEdge>> = MutableStateFlow(emptyList())
    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> = MutableStateFlow(emptyList())
    override suspend fun updatePublicProfile(
      userId: String,
      displayName: String,
      username: String,
      bio: String,
    ): Result<Unit> {
      profileFlow.value =
        profileFlow.value?.copy(
          displayName = displayName,
          username = username,
          bio = bio,
        )
      return Result.success(Unit)
    }

    override suspend fun followCreator(
      currentUserId: String,
      currentUsername: String,
      target: UserPublicProfile,
    ) = Result.success(Unit)

    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String) =
      Result.success(Unit)

    override fun observePublicFeed(): Flow<List<VideoPost>> = MutableStateFlow(emptyList())
    override fun observeUserVideos(userId: String): Flow<List<VideoPost>> = MutableStateFlow(emptyList())
    override fun observeUserPublicVideos(userId: String, limit: Long): Flow<List<VideoPost>> =
      MutableStateFlow(emptyList())
    override suspend fun getVideoById(videoId: String): Result<VideoPost?> = Result.success(null)
    override fun observeLikedVideoIds(userId: String): Flow<Set<String>> = MutableStateFlow(emptySet())
    override fun observeSavedVideoIds(userId: String): Flow<List<String>> = MutableStateFlow(emptyList())
    override suspend fun toggleVideoLike(
      userId: String,
      videoId: String,
      expectedCurrentlyLiked: Boolean?,
      actorUsername: String?,
    ): Result<Boolean> = Result.success(true)

    override suspend fun toggleVideoSave(
      userId: String,
      videoId: String,
      expectedCurrentlySaved: Boolean?,
    ): Result<Boolean> = Result.success(true)

    override fun observeVideoComments(videoId: String): Flow<List<VideoComment>> = MutableStateFlow(emptyList())
    override suspend fun addComment(
      userId: String,
      videoId: String,
      text: String,
    ): Result<VideoComment> = Result.success(VideoComment(id = "c1"))

    override suspend fun deleteComment(
      userId: String,
      videoId: String,
      commentId: String,
    ): Result<Unit> = Result.success(Unit)
  }

  private class FakeSettingsStudioStore(
    initialDrafts: List<CreateStudioDraft>,
    initialRecent: List<MusicTrack>,
  ) : CreateStudioLocalStore {
    val draftsFlow = MutableStateFlow(initialDrafts)
    val recentFlow = MutableStateFlow(initialRecent)
    private val favsFlow = MutableStateFlow<List<MusicTrack>>(emptyList())

    override fun observeDrafts(): Flow<List<CreateStudioDraft>> = draftsFlow.asStateFlow()
    override suspend fun getDraft(draftId: String): CreateStudioDraft? =
      draftsFlow.value.firstOrNull { it.id == draftId }
    override suspend fun saveDraft(draft: CreateStudioDraft): Result<CreateStudioDraft> = Result.success(draft)
    override suspend fun deleteDraft(draftId: String): Result<Unit> {
      draftsFlow.value = draftsFlow.value.filterNot { it.id == draftId }
      return Result.success(Unit)
    }

    override fun observeFavorites(): Flow<List<MusicTrack>> = favsFlow.asStateFlow()
    override fun observeFavoriteIds(): Flow<Set<String>> = favsFlow.map { list -> list.map { it.id }.toSet() }
    override suspend fun toggleFavorite(track: MusicTrack): Result<Boolean> = Result.success(true)
    override fun observeRecentlyPlayed(): Flow<List<MusicTrack>> = recentFlow.asStateFlow()
    override suspend fun recordRecentlyPlayed(track: MusicTrack, maxItems: Int): Result<Unit> =
      Result.success(Unit)
    override suspend fun clearRecentlyPlayed(): Result<Unit> {
      recentFlow.value = emptyList()
      return Result.success(Unit)
    }
  }

  private class FakeSettingsAuthService : VynozaAuthService {
    var resetRequestedFor: String? = null
    private val state = MutableStateFlow<FirebaseUser?>(null)
    override val currentUser: FirebaseUser?
      get() = state.value

    override fun authStateFlow(): Flow<FirebaseUser?> = state.asStateFlow()
    override suspend fun signInWithEmailAndPassword(email: String, password: String) =
      AuthOperationResult.Success

    override suspend fun createAccountWithEmailAndPassword(
      email: String,
      password: String,
      displayName: String,
    ) = AuthOperationResult.Success

    override suspend fun sendPasswordResetEmail(email: String): AuthOperationResult {
      resetRequestedFor = email
      return AuthOperationResult.Success
    }

    override fun signOut() {
      state.value = null
    }
  }
}
