package com.vynoza.app.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.UsernameAvailabilityStatus
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.VynozaAuthService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AuthMode {
  SIGN_IN,
  CREATE_ACCOUNT,
  RESET_PASSWORD,
}

sealed interface UsernameAvailabilityState {
  data object Idle : UsernameAvailabilityState
  data object Checking : UsernameAvailabilityState
  data class Available(val normalizedUsername: String, val message: String = "Available") :
    UsernameAvailabilityState
  data class Taken(val normalizedUsername: String, val message: String = "Already taken") :
    UsernameAvailabilityState
  data class Invalid(val message: String) : UsernameAvailabilityState
}

data class AuthUiState(
  val mode: AuthMode = AuthMode.SIGN_IN,
  val email: String = "",
  val password: String = "",
  val confirmPassword: String = "",
  val displayName: String = "",
  val username: String = "",
  val usernameAvailability: UsernameAvailabilityState = UsernameAvailabilityState.Idle,
  val isLoading: Boolean = false,
  val errorMessage: String? = null,
  val infoMessage: String? = null,
)

class AuthViewModel(
  private val authService: VynozaAuthService,
  private val userRepository: VynozaUserSource? = null,
) : ViewModel() {

  private val _uiState = MutableStateFlow(AuthUiState())
  val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()
  private var checkJob: Job? = null

  fun setMode(mode: AuthMode) {
    checkJob?.cancel()
    _uiState.update {
      it.copy(
        mode = mode,
        errorMessage = null,
        infoMessage = null,
        usernameAvailability = if (mode == AuthMode.CREATE_ACCOUNT) it.usernameAvailability else UsernameAvailabilityState.Idle,
      )
    }
  }

  fun onEmailChanged(email: String) {
    _uiState.update { it.copy(email = email, errorMessage = null, infoMessage = null) }
  }

  fun prefillEmail(email: String) {
    val cleanEmail = email.trim()
    if (cleanEmail.isEmpty()) return
    checkJob?.cancel()
    _uiState.update {
      it.copy(
        mode = AuthMode.SIGN_IN,
        email = cleanEmail,
        password = "",
        confirmPassword = "",
        errorMessage = null,
        infoMessage = "Enter your password to sign in as $cleanEmail.",
      )
    }
  }

  fun onPasswordChanged(password: String) {
    _uiState.update { it.copy(password = password, errorMessage = null) }
  }

  fun onConfirmPasswordChanged(confirmPassword: String) {
    _uiState.update { it.copy(confirmPassword = confirmPassword, errorMessage = null) }
  }

  fun onDisplayNameChanged(displayName: String) {
    _uiState.update { it.copy(displayName = displayName.take(50), errorMessage = null) }
  }

  fun onUsernameChanged(rawUsername: String) {
    val raw = rawUsername.take(30)
    val normalized = UserRepository.normalizeUsername(raw)

    if (raw.isBlank()) {
      checkJob?.cancel()
      _uiState.update {
        it.copy(
          username = raw,
          usernameAvailability = UsernameAvailabilityState.Idle,
          errorMessage = null,
        )
      }
      return
    }

    if (normalized.length !in 3..30 || !USERNAME_REGEX.matches(normalized)) {
      checkJob?.cancel()
      _uiState.update {
        it.copy(
          username = raw,
          usernameAvailability =
            UsernameAvailabilityState.Invalid("3-30 lowercase letters, numbers, underscores, or dots"),
          errorMessage = null,
        )
      }
      return
    }

    _uiState.update {
      it.copy(
        username = raw,
        usernameAvailability = UsernameAvailabilityState.Checking,
        errorMessage = null,
      )
    }

    checkJob?.cancel()
    checkJob =
      viewModelScope.launch {
        delay(300)
        val result = userRepository?.checkUsernameAvailability(normalized)?.getOrNull()
        val newState =
          when (result?.status) {
            UsernameAvailabilityStatus.AVAILABLE ->
              UsernameAvailabilityState.Available(normalized, result.message ?: "Available")
            UsernameAvailabilityStatus.TAKEN ->
              UsernameAvailabilityState.Taken(normalized, result.message ?: "Already taken")
            UsernameAvailabilityStatus.INVALID_FORMAT ->
              UsernameAvailabilityState.Invalid(
                result.message ?: "3-30 lowercase letters, numbers, underscores, or dots"
              )
            null -> UsernameAvailabilityState.Available(normalized, "Available")
          }
        _uiState.update { current ->
          if (UserRepository.normalizeUsername(current.username) == normalized) {
            current.copy(usernameAvailability = newState)
          } else {
            current
          }
        }
      }
  }

  fun submit(onAuthSuccess: () -> Unit = {}) {
    val state = _uiState.value
    if (state.isLoading) return

    val cleanEmail = state.email.trim()
    if (!EMAIL_REGEX.matches(cleanEmail)) {
      _uiState.update { it.copy(errorMessage = "Please enter a valid email address.") }
      return
    }

    when (state.mode) {
      AuthMode.SIGN_IN -> {
        if (state.password.length < 6) {
          _uiState.update {
            it.copy(errorMessage = "Password must be at least 6 characters.")
          }
          return
        }
        launchAuthAction {
          when (val result = authService.signInWithEmailAndPassword(cleanEmail, state.password)) {
            AuthOperationResult.Success -> {
              _uiState.update {
                it.copy(
                  isLoading = false,
                  password = "",
                  confirmPassword = "",
                  errorMessage = null,
                )
              }
              onAuthSuccess()
            }
            is AuthOperationResult.Error -> {
              _uiState.update { it.copy(isLoading = false, errorMessage = result.message) }
            }
          }
        }
      }

      AuthMode.CREATE_ACCOUNT -> {
        val cleanName = state.displayName.trim()
        if (cleanName.isEmpty()) {
          _uiState.update { it.copy(errorMessage = "Please enter a creator display name.") }
          return
        }

        if (state.password.length < 6) {
          _uiState.update {
            it.copy(errorMessage = "Password must be at least 6 characters.")
          }
          return
        }
        if (state.password != state.confirmPassword) {
          _uiState.update { it.copy(errorMessage = "Passwords do not match.") }
          return
        }

        val cleanUsername =
          UserRepository.normalizeUsername(state.username).takeIf { it.isNotEmpty() }
        if (cleanUsername != null) {
          if (cleanUsername.length !in 3..30 || !USERNAME_REGEX.matches(cleanUsername)) {
            _uiState.update {
              it.copy(
                errorMessage =
                  "Username must be 3-30 lowercase letters, numbers, underscores, or dots.",
                usernameAvailability =
                  UsernameAvailabilityState.Invalid(
                    "3-30 lowercase letters, numbers, underscores, or dots"
                  ),
              )
            }
            return
          }
          if (state.usernameAvailability is UsernameAvailabilityState.Taken) {
            _uiState.update {
              it.copy(errorMessage = "This username is already taken. Please choose another.")
            }
            return
          }
        }

        launchAuthAction {
          if (cleanUsername != null && userRepository != null) {
            val availability = userRepository.checkUsernameAvailability(cleanUsername).getOrNull()
            if (availability != null && !availability.isAvailable) {
              _uiState.update {
                it.copy(
                  isLoading = false,
                  errorMessage = "This username is already taken. Please choose another.",
                  usernameAvailability =
                    UsernameAvailabilityState.Taken(cleanUsername, "Already taken"),
                )
              }
              return@launchAuthAction
            }
          }

          when (
            val result =
              authService.createAccountWithEmailAndPassword(
                email = cleanEmail,
                password = state.password,
                displayName = cleanName,
                username = cleanUsername,
              )
          ) {
            AuthOperationResult.Success -> {
              _uiState.update {
                it.copy(
                  isLoading = false,
                  mode = AuthMode.SIGN_IN,
                  password = "",
                  confirmPassword = "",
                  displayName = "",
                  username = "",
                  usernameAvailability = UsernameAvailabilityState.Idle,
                  errorMessage = null,
                )
              }
              onAuthSuccess()
            }
            is AuthOperationResult.Error -> {
              _uiState.update { it.copy(isLoading = false, errorMessage = result.message) }
            }
          }
        }
      }

      AuthMode.RESET_PASSWORD -> {
        launchAuthAction {
          when (val result = authService.sendPasswordResetEmail(cleanEmail)) {
            AuthOperationResult.Success -> {
              _uiState.update {
                it.copy(
                  isLoading = false,
                  infoMessage = "Password reset link sent to $cleanEmail. Check your inbox.",
                )
              }
            }
            is AuthOperationResult.Error -> {
              _uiState.update { it.copy(isLoading = false, errorMessage = result.message) }
            }
          }
        }
      }
    }
  }

  private fun launchAuthAction(block: suspend () -> Unit) {
    _uiState.update { it.copy(isLoading = true, errorMessage = null, infoMessage = null) }
    viewModelScope.launch { block() }
  }

  private companion object {
    val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    val USERNAME_REGEX = Regex("^[a-z0-9_.]+$")
  }
}
