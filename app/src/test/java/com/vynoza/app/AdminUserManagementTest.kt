package com.vynoza.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.vynoza.app.data.admin.AdminManagedUser
import com.vynoza.app.data.admin.AdminUserDetail
import com.vynoza.app.data.admin.AdminUserFilter
import com.vynoza.app.data.admin.AdminUserPublicPost
import com.vynoza.app.data.admin.AdminUserReport
import com.vynoza.app.data.admin.AdminUserStatusChange
import com.vynoza.app.data.admin.AdminUsersPage
import com.vynoza.app.data.admin.AdminUsersSource
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.music.LibraryTrackSaveInput
import com.vynoza.app.data.music.MusicAdminStatus
import com.vynoza.app.data.music.PickedAudioMetadata
import com.vynoza.app.data.music.VynozaLibraryTrack
import com.vynoza.app.ui.admin.AdminDashboardScreen
import com.vynoza.app.ui.admin.AdminDashboardViewModel
import com.vynoza.app.ui.admin.AdminUsersScreen
import com.vynoza.app.ui.admin.AdminUsersUiState
import com.vynoza.app.ui.admin.AdminUsersViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdminUserManagementTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private class FakeAdminUsersSource(
    initialUsers: List<AdminManagedUser>,
    private val reportsByUid: Map<String, List<AdminUserReport>> = emptyMap(),
    private val postsByUid: Map<String, List<AdminUserPublicPost>> = emptyMap(),
    var nextListError: Throwable? = null,
    var authLookupAvailable: Boolean = true,
  ) : AdminUsersSource {
    private val users = initialUsers.toMutableList()
    var lastQuery: String = ""
    var lastFilter: AdminUserFilter = AdminUserFilter.ALL
    var restrictCalls = mutableListOf<Pair<String, String>>()
    var restoreCalls = mutableListOf<String>()

    override suspend fun listUsers(
      query: String,
      filter: AdminUserFilter,
      limit: Int,
      offset: Int,
    ): Result<AdminUsersPage> {
      lastQuery = query
      lastFilter = filter
      nextListError?.let { err ->
        return Result.failure(err)
      }
      val normalized = query.trim().lowercase()
      val total = users.size
      val restricted = users.count { it.isRestricted }
      val active = total - restricted
      val reported = users.count { it.reportsCount > 0 }
      val filtered = users.filter { user ->
        val matchesFilter = when (filter) {
          AdminUserFilter.ALL -> true
          AdminUserFilter.ACTIVE -> !user.isRestricted
          AdminUserFilter.RESTRICTED -> user.isRestricted
          AdminUserFilter.REPORTED -> user.reportsCount > 0
        }
        val matchesQuery = normalized.isEmpty() ||
          user.username.lowercase().contains(normalized) ||
          user.displayName.lowercase().contains(normalized) ||
          (user.email?.lowercase()?.contains(normalized) == true)
        matchesFilter && matchesQuery
      }
      val page = filtered.drop(offset).take(limit)
      val nextOffset = if (offset + page.size < filtered.size) offset + page.size else null
      return Result.success(
        AdminUsersPage(
          totalUsers = total,
          activeUsers = active,
          restrictedUsers = restricted,
          reportedUsers = reported,
          filteredTotal = filtered.size,
          hasReportsData = reportsByUid.values.any { it.isNotEmpty() },
          authLookupAvailable = authLookupAvailable,
          users = page,
          nextOffset = nextOffset,
        )
      )
    }

    override suspend fun getUserDetail(userId: String): Result<AdminUserDetail> {
      val user = users.find { it.uid == userId }
        ?: return Result.failure(IllegalStateException("User not found"))
      return Result.success(
        AdminUserDetail(
          user = user,
          posts = postsByUid[userId].orEmpty(),
          reports = reportsByUid[userId].orEmpty(),
          authLookupAvailable = authLookupAvailable,
        )
      )
    }

    override suspend fun restrictUser(userId: String, reason: String): Result<AdminUserStatusChange> {
      restrictCalls.add(userId to reason)
      val idx = users.indexOfFirst { it.uid == userId }
      if (idx >= 0) {
        users[idx] = users[idx].copy(
          accountStatus = "restricted",
          authDisabled = true,
          restrictedReason = reason.ifBlank { "Restricted by administrator" },
        )
      }
      return Result.success(
        AdminUserStatusChange(
          userId = userId,
          accountStatus = "restricted",
          authDisabled = true,
          reason = reason.ifBlank { "Restricted by administrator" },
          updatedAtMs = 1_760_000_999_000L,
        )
      )
    }

    override suspend fun restoreUser(userId: String): Result<AdminUserStatusChange> {
      restoreCalls.add(userId)
      val idx = users.indexOfFirst { it.uid == userId }
      if (idx >= 0) {
        users[idx] = users[idx].copy(
          accountStatus = "active",
          authDisabled = false,
          restrictedReason = "",
        )
      }
      return Result.success(
        AdminUserStatusChange(
          userId = userId,
          accountStatus = "active",
          authDisabled = false,
          reason = "",
          updatedAtMs = 1_760_001_000_000L,
        )
      )
    }
  }

  private fun sampleUsers(): List<AdminManagedUser> = listOf(
    AdminManagedUser(
      uid = "uid_alice",
      username = "alice_creator",
      displayName = "Alice Creator",
      email = "alice@vynoza.app",
      followersCount = 120,
      followingCount = 18,
      videosCount = 3,
      createdAtMs = 1_750_000_000_000L,
      accountStatus = "active",
      reportsCount = 0,
    ),
    AdminManagedUser(
      uid = "uid_bob",
      username = "bob_beats",
      displayName = "Bob Beats",
      email = "bob@vynoza.app",
      followersCount = 45,
      followingCount = 12,
      videosCount = 1,
      createdAtMs = 1_752_000_000_000L,
      accountStatus = "active",
      reportsCount = 1,
    ),
    AdminManagedUser(
      uid = "uid_carol",
      username = "carol_drama",
      displayName = "Carol Drama",
      email = "carol@vynoza.app",
      followersCount = 80,
      followingCount = 9,
      videosCount = 2,
      createdAtMs = 1_754_000_000_000L,
      accountStatus = "restricted",
      authDisabled = true,
      restrictedReason = "Spam review",
      reportsCount = 0,
    ),
  )

  @Test
  fun verifiedOwnerListsSearchesAndFiltersRealUsers() {
    val fake = FakeAdminUsersSource(
      initialUsers = sampleUsers(),
      reportsByUid = mapOf(
        "uid_bob" to listOf(
          AdminUserReport("rep_1", "uid_bob", "uid_alice", "Caption spam", "open", 1_755_000_000_000L)
        )
      ),
    )
    val vm = AdminUsersViewModel(repository = fake, currentAdminUid = "uid_owner")

    composeTestRule.setContent {
      VynozaTheme {
        AdminUsersScreen(
          viewModel = vm,
          onBack = {},
          onOpenPublicProfile = {},
        )
      }
    }

    composeTestRule.waitUntil(5_000) { vm.uiState.value is AdminUsersUiState.Ready }
    composeTestRule.onNodeWithTag("admin_users_total_count").assertIsDisplayed()
    composeTestRule.onNodeWithText("Alice Creator").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_users_list")
      .performScrollToNode(hasTestTag("admin_user_row_uid_bob"))
    composeTestRule.onNodeWithText("Bob Beats").assertIsDisplayed()

    composeTestRule.onNodeWithTag("admin_users_list")
      .performScrollToNode(hasTestTag("admin_users_filter_reported"))
    composeTestRule.onNodeWithTag("admin_users_filter_reported").performClick()
    composeTestRule.waitUntil(5_000) { fake.lastFilter == AdminUserFilter.REPORTED }
    composeTestRule.onNodeWithText("Bob Beats").assertIsDisplayed()
    composeTestRule.onNodeWithText("Alice Creator").assertDoesNotExist()

    composeTestRule.onNodeWithTag("admin_users_filter_all").performClick()
    composeTestRule.onNodeWithTag("admin_users_search_input").performTextInput("alice@vynoza")
    composeTestRule.waitUntil(5_000) { fake.lastQuery == "alice@vynoza" }
    composeTestRule.onNodeWithText("Alice Creator").assertIsDisplayed()
    composeTestRule.onNodeWithText("Bob Beats").assertDoesNotExist()
  }

  @Test
  fun detailViewShowsPostsReportsAndRequiresConfirmationToRestrictAndRestore() {
    var openedProfileUid: String? = null
    val fake = FakeAdminUsersSource(
      initialUsers = sampleUsers(),
      postsByUid = mapOf(
        "uid_bob" to listOf(
          AdminUserPublicPost("vid_1", "Late night studio mix", "public", "ready", 12, 4, 2, null, 1_753_000_000_000L)
        )
      ),
      reportsByUid = mapOf(
        "uid_bob" to listOf(
          AdminUserReport("rep_1", "uid_bob", "uid_alice", "Misleading audio tag", "open", 1_755_000_000_000L)
        )
      ),
    )
    val vm = AdminUsersViewModel(repository = fake, currentAdminUid = "uid_owner")

    composeTestRule.setContent {
      VynozaTheme {
        AdminUsersScreen(
          viewModel = vm,
          onBack = {},
          onOpenPublicProfile = { openedProfileUid = it },
        )
      }
    }

    composeTestRule.waitUntil(5_000) { vm.uiState.value is AdminUsersUiState.Ready }
    composeTestRule.onNodeWithTag("admin_users_list")
      .performScrollToNode(hasTestTag("admin_user_row_uid_bob"))
    composeTestRule.onNodeWithTag("admin_user_row_uid_bob").performClick()
    composeTestRule.waitUntil(5_000) { vm.detailState.value?.detail != null }

    composeTestRule.onNodeWithTag("admin_user_detail_screen").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_user_detail_list")
      .performScrollToNode(androidx.compose.ui.test.hasText("Late night studio mix"))
    composeTestRule.onNodeWithText("Late night studio mix").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_user_detail_list")
      .performScrollToNode(androidx.compose.ui.test.hasText("Misleading audio tag"))
    composeTestRule.onNodeWithText("Misleading audio tag").assertIsDisplayed()

    composeTestRule.onNodeWithTag("admin_user_detail_list")
      .performScrollToNode(hasTestTag("admin_user_view_profile_button"))
    composeTestRule.onNodeWithTag("admin_user_view_profile_button").performClick()
    assertEquals("uid_bob", openedProfileUid)

    composeTestRule.onNodeWithTag("admin_user_detail_list")
      .performScrollToNode(hasTestTag("admin_user_restrict_button"))
    composeTestRule.onNodeWithTag("admin_user_restrict_button").performClick()
    composeTestRule.onNodeWithTag("admin_user_restrict_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_user_restrict_reason_input").performTextInput("Policy violation")
    composeTestRule.onNodeWithTag("admin_user_confirm_restrict_button").performClick()

    composeTestRule.waitUntil(5_000) {
      fake.restrictCalls.size == 1 && vm.detailState.value?.targetUser?.isRestricted == true
    }
    assertEquals("uid_bob" to "Policy violation", fake.restrictCalls.first())
    composeTestRule.onNodeWithTag("admin_user_detail_list")
      .performScrollToNode(hasTestTag("admin_user_restore_button"))
    composeTestRule.onNodeWithTag("admin_user_restore_button").assertIsDisplayed()

    composeTestRule.onNodeWithTag("admin_user_restore_button").performClick()
    composeTestRule.onNodeWithTag("admin_user_restore_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_user_confirm_restore_button").performClick()

    composeTestRule.waitUntil(5_000) {
      fake.restoreCalls.size == 1 && vm.detailState.value?.targetUser?.isRestricted == false
    }
    assertEquals("uid_bob", fake.restoreCalls.first())
    composeTestRule.onNodeWithTag("admin_user_detail_list")
      .performScrollToNode(hasTestTag("admin_user_restrict_button"))
    composeTestRule.onNodeWithTag("admin_user_restrict_button").assertIsDisplayed()
  }

  @Test
  fun unauthorizedUserSeesAccessDeniedScreen() {
    val fake = FakeAdminUsersSource(
      initialUsers = sampleUsers(),
      nextListError = AdminVerificationException(
        reason = AdminVerificationFailureReason.FORBIDDEN,
        errorCode = "forbidden",
        message = "Only the authorized VYNOZA owner can manage users.",
      ),
    )
    val vm = AdminUsersViewModel(repository = fake, currentAdminUid = "uid_alice")

    composeTestRule.setContent {
      VynozaTheme {
        AdminUsersScreen(
          viewModel = vm,
          onBack = {},
          onOpenPublicProfile = {},
        )
      }
    }

    composeTestRule.waitUntil(5_000) { vm.uiState.value is AdminUsersUiState.AccessDenied }
    composeTestRule.onNodeWithTag("admin_users_access_denied").assertIsDisplayed()
    composeTestRule.onNodeWithText("Alice Creator").assertDoesNotExist()
  }

  @Test
  fun errorStateRecoversAfterRetry() {
    val fake = FakeAdminUsersSource(
      initialUsers = sampleUsers(),
      nextListError = IllegalStateException("Temporary network failure"),
    )
    val vm = AdminUsersViewModel(repository = fake, currentAdminUid = "uid_owner")

    composeTestRule.setContent {
      VynozaTheme {
        AdminUsersScreen(
          viewModel = vm,
          onBack = {},
          onOpenPublicProfile = {},
        )
      }
    }

    composeTestRule.waitUntil(5_000) { vm.uiState.value is AdminUsersUiState.Error }
    composeTestRule.onNodeWithTag("admin_users_error").assertIsDisplayed()

    fake.nextListError = null
    composeTestRule.onNodeWithText("Retry").performClick()
    composeTestRule.waitUntil(5_000) { vm.uiState.value is AdminUsersUiState.Ready }
    composeTestRule.onNodeWithText("Alice Creator").assertIsDisplayed()
  }

  @Test
  fun adminDashboardShowsLiveBadgeAndOpensUserManagement() {
    var openedUserManagement = false
    val fakeMusic = object : AdminMusicSource {
      override suspend fun checkAdminStatus(): Result<MusicAdminStatus> = Result.success(
        MusicAdminStatus(isOwner = true, ownerConfigured = true, cloudinaryConfigured = true)
      )
      override suspend fun inspectPickedAudio(context: android.content.Context, uri: android.net.Uri): Result<PickedAudioMetadata> =
        Result.failure(UnsupportedOperationException())
      override suspend fun uploadAudioFile(
        context: android.content.Context,
        uri: android.net.Uri,
        publicId: String,
        mimeType: String,
        fileName: String,
        sizeBytes: Long,
        onProgress: (Float?) -> Unit,
      ): com.vynoza.app.data.service.VideoUploadResult =
        com.vynoza.app.data.service.VideoUploadResult.Error("Unsupported in test")
      override suspend fun saveTrackMetadata(input: LibraryTrackSaveInput): Result<VynozaLibraryTrack> =
        Result.failure(UnsupportedOperationException())
      override suspend fun listAllTracks(): Result<List<VynozaLibraryTrack>> = Result.success(emptyList())
      override suspend fun deleteTrack(trackId: String, cloudinaryPublicId: String): Result<Unit> =
        Result.success(Unit)
    }
    val vm = AdminDashboardViewModel(adminRepository = fakeMusic)

    composeTestRule.setContent {
      VynozaTheme {
        AdminDashboardScreen(
          viewModel = vm,
          onBack = {},
          onOpenMusicManager = {},
          onOpenUserManagement = { openedUserManagement = true },
        )
      }
    }

    composeTestRule.waitUntil(5_000) { vm.uiState.value is com.vynoza.app.ui.admin.AdminDashboardUiState.Ready }
    composeTestRule.onNodeWithTag("admin_dashboard_list")
      .performScrollToNode(hasTestTag("admin_module_users"))
    composeTestRule.onNodeWithTag("admin_module_users").assertIsDisplayed()
    composeTestRule.onNodeWithText("Live").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_module_users").performClick()
    assertTrue(openedUserManagement)
  }
}
