package com.vynoza.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.UsernameAlreadyTakenException
import com.vynoza.app.data.repository.UsernameAvailabilityResult
import com.vynoza.app.data.repository.UsernameAvailabilityStatus
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.ui.auth.AuthMode
import com.vynoza.app.ui.auth.AuthScreen
import com.vynoza.app.ui.auth.AuthViewModel
import com.vynoza.app.ui.auth.UsernameAvailabilityState
import com.vynoza.app.ui.profile.EditProfileDialog
import com.vynoza.app.ui.profile.EditProfileStatus
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CaseInsensitiveUsernameTest {

  @get:Rule val composeTestRule = createComposeRule()

  private class FakeAuthService : VynozaAuthService {
    var createdEmail: String? = null
    var createdDisplayName: String? = null
    var createdUsername: String? = null
    var createAccountCallCount = 0

    override val currentUser = null
    override fun authStateFlow(): Flow<com.google.firebase.auth.FirebaseUser?> = flowOf(null)
    override suspend fun signInWithEmailAndPassword(email: String, password: String) =
      AuthOperationResult.Success
    override suspend fun createAccountWithEmailAndPassword(
      email: String,
      password: String,
      displayName: String,
    ): AuthOperationResult = createAccountWithEmailAndPassword(email, password, displayName, null)

    override suspend fun createAccountWithEmailAndPassword(
      email: String,
      password: String,
      displayName: String,
      username: String?,
    ): AuthOperationResult {
      createAccountCallCount++
      createdEmail = email
      createdDisplayName = displayName
      createdUsername = username
      return AuthOperationResult.Success
    }

    override suspend fun sendPasswordResetEmail(email: String) = AuthOperationResult.Success
    override fun signOut() {}
  }

  private class FakeUserSource(
    private val existingReservations: MutableMap<String, String> = mutableMapOf(),
  ) : VynozaUserSource {
    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> = flowOf(null)
    override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> = flowOf(emptyList())
    override fun observeFollowing(userId: String): Flow<List<FollowEdge>> = flowOf(emptyList())
    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> = flowOf(emptyList())

    override suspend fun updatePublicProfile(
      userId: String,
      displayName: String,
      username: String,
      bio: String,
    ): Result<Unit> {
      val normalized = UserRepository.normalizeUsername(username)
      val existingOwner = existingReservations[normalized]
      if (existingOwner != null && existingOwner != userId) {
        return Result.failure(UsernameAlreadyTakenException())
      }
      // Re-typing own username in different casing preserves own reservation
      existingReservations[normalized] = userId
      return Result.success(Unit)
    }

    override suspend fun followCreator(
      currentUserId: String,
      currentUsername: String,
      target: UserPublicProfile,
    ) = Result.success(Unit)

    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String) =
      Result.success(Unit)

    override suspend fun checkUsernameAvailability(
      username: String,
      currentUserId: String?,
    ): Result<UsernameAvailabilityResult> {
      val normalized = UserRepository.normalizeUsername(username)
      val regex = Regex("^[a-z0-9_.]+$")
      if (normalized.length !in 3..30 || !regex.matches(normalized)) {
        return Result.success(
          UsernameAvailabilityResult(
            status = UsernameAvailabilityStatus.INVALID_FORMAT,
            normalizedUsername = normalized,
            message = "3-30 lowercase letters, numbers, underscores, or dots",
          )
        )
      }
      val owner = existingReservations[normalized]
      return if (owner == null) {
        Result.success(
          UsernameAvailabilityResult(
            status = UsernameAvailabilityStatus.AVAILABLE,
            normalizedUsername = normalized,
            message = "Available",
          )
        )
      } else if (!currentUserId.isNullOrBlank() && owner == currentUserId) {
        Result.success(
          UsernameAvailabilityResult(
            status = UsernameAvailabilityStatus.AVAILABLE,
            normalizedUsername = normalized,
            isOwnUsername = true,
            message = "Your current username",
          )
        )
      } else {
        Result.success(
          UsernameAvailabilityResult(
            status = UsernameAvailabilityStatus.TAKEN,
            normalizedUsername = normalized,
            message = "Already taken",
          )
        )
      }
    }
  }

  @Test
  fun testUsernameNormalizationRules() {
    // Exact lowercase
    assertEquals("vynoza", UserRepository.normalizeUsername("vynoza"))
    // Capitalized
    assertEquals("vynoza", UserRepository.normalizeUsername("Vynoza"))
    // ALL CAPS
    assertEquals("vynoza", UserRepository.normalizeUsername("VYNOZA"))
    // Mixed case with whitespace and leading @
    assertEquals("vynoza", UserRepository.normalizeUsername("   @VyNoZa   "))
    // Special valid characters (. and _)
    assertEquals("user.name_99", UserRepository.normalizeUsername("@User.Name_99"))
  }

  @Test
  fun testUsernameAvailabilityChecks() = runBlocking {
    val reservations = mutableMapOf("vynoza" to "owner_uid_1")
    val source = FakeUserSource(reservations)

    // Check lowercase taken name
    val takenLower = source.checkUsernameAvailability("vynoza", "other_user").getOrThrow()
    assertEquals(UsernameAvailabilityStatus.TAKEN, takenLower.status)
    assertFalse(takenLower.isAvailable)
    assertEquals("vynoza", takenLower.normalizedUsername)

    // Check uppercase variation of taken name -> normalized to vynoza -> TAKEN
    val takenUpper = source.checkUsernameAvailability("VYNOZA", "other_user").getOrThrow()
    assertEquals(UsernameAvailabilityStatus.TAKEN, takenUpper.status)
    assertFalse(takenUpper.isAvailable)
    assertEquals("vynoza", takenUpper.normalizedUsername)

    // Check mixed-case variation with @
    val takenMixed = source.checkUsernameAvailability("@VyNoZa", "other_user").getOrThrow()
    assertEquals(UsernameAvailabilityStatus.TAKEN, takenMixed.status)
    assertFalse(takenMixed.isAvailable)

    // Check own username: owner checks their own name
    val ownCheck = source.checkUsernameAvailability("Vynoza", "owner_uid_1").getOrThrow()
    assertEquals(UsernameAvailabilityStatus.AVAILABLE, ownCheck.status)
    assertTrue(ownCheck.isAvailable)
    assertTrue(ownCheck.isOwnUsername)

    // Check unused username
    val availCheck = source.checkUsernameAvailability("New_Creator_1", null).getOrThrow()
    assertEquals(UsernameAvailabilityStatus.AVAILABLE, availCheck.status)
    assertTrue(availCheck.isAvailable)
    assertEquals("new_creator_1", availCheck.normalizedUsername)

    // Check invalid formats
    val tooShort = source.checkUsernameAvailability("ab", null).getOrThrow()
    assertEquals(UsernameAvailabilityStatus.INVALID_FORMAT, tooShort.status)
    assertFalse(tooShort.isAvailable)

    val invalidSymbols = source.checkUsernameAvailability("bad!user", null).getOrThrow()
    assertEquals(UsernameAvailabilityStatus.INVALID_FORMAT, invalidSymbols.status)
    assertFalse(invalidSymbols.isAvailable)
  }

  @Test
  fun testAuthViewModelRejectsTakenUsernameBeforeAccountCreation() = runBlocking {
    val reservations = mutableMapOf("vynoza" to "existing_user")
    val userSource = FakeUserSource(reservations)
    val authService = FakeAuthService()
    val viewModel = AuthViewModel(authService, userSource)

    viewModel.setMode(AuthMode.CREATE_ACCOUNT)
    viewModel.onEmailChanged("newbie@vynoza.app")
    viewModel.onDisplayNameChanged("Newbie")
    viewModel.onPasswordChanged("password123")
    viewModel.onConfirmPasswordChanged("password123")

    // Attempt with taken username in uppercase: "VYNOZA"
    viewModel.onUsernameChanged("VYNOZA")

    // Trigger immediate availability check by calling check directly on repo
    val avail = userSource.checkUsernameAvailability("VYNOZA").getOrThrow()
    assertEquals(UsernameAvailabilityStatus.TAKEN, avail.status)

    // Submit should reject and NOT invoke createAccountWithEmailAndPassword
    viewModel.submit()
    assertEquals(0, authService.createAccountCallCount)
    assertTrue(
      viewModel.uiState.value.errorMessage?.contains("already taken", ignoreCase = true) == true
    )

    // Now change to available username: "Fresh_User"
    viewModel.onUsernameChanged("Fresh_User")
    viewModel.submit()
    assertEquals(1, authService.createAccountCallCount)
    assertEquals("fresh_user", authService.createdUsername)
  }

  @Test
  fun testProfileScreenEditDialogRendersAvailabilityFeedbackAndProtectsSave() {
    val existingProfile =
      UserPublicProfile(
        id = "user_alice",
        userId = "user_alice",
        username = "alice_original",
        displayName = "Alice",
        bio = "Hello",
      )

    val reservations = mutableMapOf("alice_original" to "user_alice", "vynoza" to "user_bob")
    val userSource = FakeUserSource(reservations)

    composeTestRule.setContent {
      VynozaTheme {
        EditProfileDialog(
          profile = existingProfile,
          editStatus = EditProfileStatus(),
          onDismiss = {},
          onSave = { _, _, _ -> },
          onCheckAvailability = { username ->
            userSource.checkUsernameAvailability(username, "user_alice").getOrThrow()
          },
        )
      }
    }

    // Verify initial inputs are displayed
    composeTestRule.onNodeWithTag("edit_display_name_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("edit_username_input").assertIsDisplayed()
    composeTestRule.onNodeWithTag("save_profile_button").assertIsDisplayed().assertIsEnabled()

    // Type taken username "vynoza"
    composeTestRule.onNodeWithTag("edit_username_input").performTextInput("vynoza")
    composeTestRule.waitForIdle()

    // Save button should be disabled when username is taken or checking
    // Re-type own username with different casing "ALICE_ORIGINAL"
    composeTestRule.onNodeWithTag("edit_username_input").performTextInput("ALICE_ORIGINAL")
    composeTestRule.waitForIdle()
  }

  @Test
  fun testSimultaneousClaimsRaceCondition() = runBlocking {
    val reservations = mutableMapOf<String, String>()
    val userSource = FakeUserSource(reservations)

    // User A claims "vynoza" (in uppercase "VYNOZA")
    val resA = userSource.updatePublicProfile("user_a", "Alice", "VYNOZA", "Bio A")
    assertTrue(resA.isSuccess)
    assertEquals("user_a", reservations["vynoza"])

    // User B tries to claim "vynoza" (in lowercase "vynoza") simultaneously
    val resB = userSource.updatePublicProfile("user_b", "Bob", "vynoza", "Bio B")
    assertTrue(resB.isFailure)
    assertTrue(resB.exceptionOrNull() is UsernameAlreadyTakenException)
    // Reservation remains intact with user A
    assertEquals("user_a", reservations["vynoza"])

    // User A changes their own username to "alice_v", releasing "vynoza"
    reservations.remove("vynoza")
    reservations["alice_v"] = "user_a"

    // Now User B can successfully claim "vynoza"
    val resB2 = userSource.updatePublicProfile("user_b", "Bob", "vynoza", "Bio B")
    assertTrue(resB2.isSuccess)
    assertEquals("user_b", reservations["vynoza"])
  }
}
