package com.vynoza.app

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.vynoza.app.data.admin.AdminVerificationAuditEntry
import com.vynoza.app.data.admin.AdminVerifiedAccount
import com.vynoza.app.data.admin.AdminVerifiedAccountsSnapshot
import com.vynoza.app.data.admin.AdminVerifiedAccountsSource
import com.vynoza.app.data.admin.AdminVerifiedMutationResult
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.music.LibraryTrackSaveInput
import com.vynoza.app.data.music.MusicAdminStatus
import com.vynoza.app.data.music.PickedAudioMetadata
import com.vynoza.app.data.music.VynozaLibraryTrack
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.ui.admin.AdminDashboardScreen
import com.vynoza.app.ui.admin.AdminDashboardViewModel
import com.vynoza.app.ui.admin.AdminVerifiedAccountsScreen
import com.vynoza.app.ui.admin.AdminVerifiedAccountsUiState
import com.vynoza.app.ui.admin.AdminVerifiedAccountsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class AdminVerifiedAccountsTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private class FakeVerifiedAccountsSource(
    initialAccounts: List<AdminVerifiedAccount>,
    var listError: Throwable? = null,
  ) : AdminVerifiedAccountsSource {
    private val accounts = initialAccounts.associateBy { it.uid }.toMutableMap()
    private val audits = mutableListOf<AdminVerificationAuditEntry>()
    var lastQuery: String = ""
    val grantedIds = mutableListOf<String>()
    val revokedIds = mutableListOf<String>()

    override suspend fun listVerifiedAccounts(
      query: String,
      limit: Int,
    ): Result<AdminVerifiedAccountsSnapshot> {
      lastQuery = query
      listError?.let { return Result.failure(it) }
      val verified = accounts.values.filter { it.isVerified }.sortedByDescending { it.isOwnerProtected }
      val q = query.trim().removePrefix("@").lowercase()
      val matches =
        if (q.isEmpty()) {
          emptyList()
        } else {
          accounts.values.filter {
            it.username.lowercase().contains(q) ||
              it.displayName.lowercase().contains(q) ||
              it.uid.lowercase().contains(q)
          }.take(limit)
        }
      return Result.success(
        AdminVerifiedAccountsSnapshot(
          totalVerified = verified.size,
          verifiedAccounts = verified,
          searchResults = matches,
          auditLogs = audits.toList().reversed(),
        )
      )
    }

    override suspend fun grantVerification(
      userId: String,
      note: String,
    ): Result<AdminVerifiedMutationResult> {
      val existing = accounts[userId] ?: return Result.failure(IllegalArgumentException("Not found"))
      grantedIds.add(userId)
      accounts[userId] =
        existing.copy(
          isVerified = true,
          verifiedSource = if (existing.isOwnerProtected) "owner" else "admin_grant",
          verifiedByUid = "owner_1",
          verifiedAtMs = 1_700_000_000_000L,
        )
      audits.add(
        AdminVerificationAuditEntry(
          auditId = "audit_${audits.size + 1}",
          actorUid = "owner_1",
          actorUsername = "founder",
          targetUserId = userId,
          targetUsername = existing.username,
          action = "verified_badge_granted",
          note = note.ifBlank { "Granted badge" },
          createdAtMs = 1_700_000_000_000L,
        )
      )
      return Result.success(
        AdminVerifiedMutationResult(
          userId = userId,
          isVerified = true,
          isOwnerProtected = existing.isOwnerProtected,
          verifiedSource = if (existing.isOwnerProtected) "owner" else "admin_grant",
          actorUid = "owner_1",
          updatedAtMs = 1_700_000_000_000L,
        )
      )
    }

    override suspend fun revokeVerification(
      userId: String,
      note: String,
    ): Result<AdminVerifiedMutationResult> {
      val existing = accounts[userId] ?: return Result.failure(IllegalArgumentException("Not found"))
      if (existing.isOwnerProtected) {
        return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.FORBIDDEN,
            httpStatus = 403,
            errorCode = "owner_protected",
            message = "The VYNOZA owner account is permanently verified.",
          )
        )
      }
      revokedIds.add(userId)
      accounts[userId] = existing.copy(isVerified = false, verifiedSource = "none")
      audits.add(
        AdminVerificationAuditEntry(
          auditId = "audit_${audits.size + 1}",
          actorUid = "owner_1",
          actorUsername = "founder",
          targetUserId = userId,
          targetUsername = existing.username,
          action = "verified_badge_revoked",
          note = note.ifBlank { "Removed badge" },
          createdAtMs = 1_700_000_005_000L,
        )
      )
      return Result.success(
        AdminVerifiedMutationResult(
          userId = userId,
          isVerified = false,
          isOwnerProtected = false,
          verifiedSource = "none",
          actorUid = "owner_1",
          updatedAtMs = 1_700_000_005_000L,
        )
      )
    }
  }

  private class FakeAdminMusicSource : AdminMusicSource {
    override suspend fun checkAdminStatus(): Result<MusicAdminStatus> =
      Result.success(
        MusicAdminStatus(
          isOwner = true,
          uid = "owner_1",
          ownerConfigured = true,
          cloudinaryConfigured = true,
        )
      )

    override suspend fun inspectPickedAudio(
      context: Context,
      uri: Uri,
    ): Result<PickedAudioMetadata> = Result.failure(UnsupportedOperationException())

    override suspend fun listAllTracks(): Result<List<VynozaLibraryTrack>> =
      Result.success(emptyList())

    override suspend fun uploadAudioFile(
      context: Context,
      uri: Uri,
      publicId: String,
      mimeType: String,
      fileName: String,
      sizeBytes: Long,
      onProgress: (Float?) -> Unit,
    ): VideoUploadResult = throw UnsupportedOperationException()

    override suspend fun saveTrackMetadata(input: LibraryTrackSaveInput): Result<VynozaLibraryTrack> =
      Result.failure(UnsupportedOperationException())

    override suspend fun deleteTrack(
      trackId: String,
      cloudinaryPublicId: String,
    ): Result<Unit> = Result.success(Unit)
  }

  private val ownerAccount =
    AdminVerifiedAccount(
      uid = "owner_1",
      username = "founder",
      displayName = "VYNOZA Owner",
      isVerified = true,
      isOwnerProtected = true,
      verifiedSource = "owner",
    )

  private val creatorAccount =
    AdminVerifiedAccount(
      uid = "creator_2",
      username = "amina_art",
      displayName = "Amina Art",
      isVerified = false,
      isOwnerProtected = false,
    )

  @Test
  fun dashboard_showsVerifiedAccountsEntry_andTriggersCallback() {
    var opened = false
    val dashboardVm = AdminDashboardViewModel(FakeAdminMusicSource())

    composeTestRule.setContent {
      VynozaTheme {
        AdminDashboardScreen(
          viewModel = dashboardVm,
          onBack = {},
          onOpenMusicManager = {},
          onOpenVerifiedAccounts = { opened = true },
        )
      }
    }

    composeTestRule.waitUntil(5_000) {
      dashboardVm.uiState.value is com.vynoza.app.ui.admin.AdminDashboardUiState.Ready
    }
    composeTestRule
      .onNodeWithTag("admin_dashboard_list")
      .performScrollToNode(hasTestTag("admin_module_verified"))
    composeTestRule.onNodeWithTag("admin_module_verified", useUnmergedTree = true).assertIsDisplayed().performClick()
    assertTrue(opened)
  }

  @Test
  fun verifiedAccountsScreen_grantsAndRevokesWithConfirmation_andProtectsOwner() {
    val fakeSource = FakeVerifiedAccountsSource(listOf(ownerAccount, creatorAccount))
    val cacheUpdates = mutableListOf<Pair<String, Boolean>>()
    val vm =
      AdminVerifiedAccountsViewModel(
        repository = fakeSource,
        onVerificationChanged = { uid, verified -> cacheUpdates.add(uid to verified) },
      )

    composeTestRule.setContent {
      VynozaTheme {
        AdminVerifiedAccountsScreen(
          viewModel = vm,
          onBack = {},
          onOpenPublicProfile = {},
        )
      }
    }

    composeTestRule.waitForIdle()
    // Initially total verified is 1 (protected owner only)
    composeTestRule.onNodeWithTag("admin_verified_total_count").assertIsDisplayed()
    composeTestRule.onNodeWithText("1").assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("verified_account_owner_1_owner_pill", useUnmergedTree = true)
      .assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("verified_account_owner_1_revoke_button", useUnmergedTree = true)
      .assertDoesNotExist()

    // Search by username and grant badge
    composeTestRule.onNodeWithTag("admin_verified_search_input").performTextInput("amina")
    composeTestRule.waitForIdle()
    assertEquals("amina", fakeSource.lastQuery)
    composeTestRule
      .onNodeWithTag("search_account_creator_2_grant_button", useUnmergedTree = true)
      .performClick()
    composeTestRule.waitForIdle()

    assertEquals(listOf("creator_2"), fakeSource.grantedIds)
    assertEquals(listOf("creator_2" to true), cacheUpdates)
    composeTestRule.onNodeWithText("2").assertIsDisplayed()

    // Revoke requires confirmation dialog — Cancel keeps badge
    composeTestRule
      .onNodeWithTag("verified_account_creator_2_revoke_button", useUnmergedTree = true)
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_verified_revoke_confirm").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_verified_revoke_cancel").performClick()
    composeTestRule.waitForIdle()
    assertTrue(fakeSource.revokedIds.isEmpty())

    // Confirming revocation removes badge and records audit entry
    composeTestRule
      .onNodeWithTag("verified_account_creator_2_revoke_button", useUnmergedTree = true)
      .performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_verified_revoke_confirm").performClick()
    composeTestRule.waitForIdle()

    assertEquals(listOf("creator_2"), fakeSource.revokedIds)
    assertEquals("creator_2" to false, cacheUpdates.last())
    composeTestRule.onNodeWithText("1").assertIsDisplayed()
    composeTestRule
      .onNodeWithTag("admin_verified_list")
      .performScrollToNode(hasTestTag("admin_verified_audit_audit_2"))
    composeTestRule.onNodeWithTag("admin_verified_audit_audit_2").assertIsDisplayed()
  }

  @Test
  fun verifiedAccountsViewModel_ownerProtectionRejectsRevoke() {
    val fakeSource = FakeVerifiedAccountsSource(listOf(ownerAccount, creatorAccount))
    val vm = AdminVerifiedAccountsViewModel(fakeSource)
    composeTestRule.waitForIdle()

    vm.requestRevoke(ownerAccount)
    val state = vm.uiState.value as AdminVerifiedAccountsUiState.Ready
    assertTrue(state.pendingRevokeAccount == null)
    assertTrue(state.isBannerError)
    assertTrue(fakeSource.revokedIds.isEmpty())
  }

  @Test
  fun verifiedAccountsScreen_showsAccessDenied_whenUnauthorized() {
    val fakeSource =
      FakeVerifiedAccountsSource(
        initialAccounts = listOf(ownerAccount),
        listError =
          AdminVerificationException(
            reason = AdminVerificationFailureReason.FORBIDDEN,
            httpStatus = 403,
            errorCode = "music_admin_forbidden",
            message = "Only the authorized VYNOZA owner can manage verified accounts.",
          ),
      )
    val vm = AdminVerifiedAccountsViewModel(fakeSource)

    composeTestRule.setContent {
      VynozaTheme {
        AdminVerifiedAccountsScreen(
          viewModel = vm,
          onBack = {},
          onOpenPublicProfile = {},
        )
      }
    }

    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_verified_access_denied").assertIsDisplayed()
    assertFalse(vm.uiState.value is AdminVerifiedAccountsUiState.Ready)
  }
}
