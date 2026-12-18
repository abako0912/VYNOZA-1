package com.vynoza.app.ui.music

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.push.VynozaPushSyncSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

enum class AdminLoginStep {
  SIGN_IN,
  CREATE_PERMANENT_ADMIN,
}

enum class AdminLoginErrorType {
  NONE,
  VALIDATION,
  FIREBASE_AUTH,
  ACCESS_RESTRICTED,
  SERVER_UNAVAILABLE,
  NETWORK_ERROR,
  SESSION_REQUIRED,
}

data class AdminLoginUiState(
  val step: AdminLoginStep = AdminLoginStep.SIGN_IN,
  val email: String = "",
  val password: String = "",
  val setupAvailable: Boolean? = null,
  val setupCompleted: Boolean = false,
  val setupToken: String? = null,
  val newAdminEmail: String = "",
  val newAdminPassword: String = "",
  val confirmAdminPassword: String = "",
  val isSubmitting: Boolean = false,
  val statusStage: String? = null,
  val errorMessage: String? = null,
  val errorType: AdminLoginErrorType = AdminLoginErrorType.NONE,
)

class AdminLoginViewModel(
  private val authService: VynozaAuthService,
  private val adminMusicRepository: AdminMusicSource,
  private val pushSyncSource: VynozaPushSyncSource? = null,
  private val accessRestrictedMessage: String = DEFAULT_ACCESS_RESTRICTED_MESSAGE,
  private val serverUnavailableMessage: String = DEFAULT_SERVER_UNAVAILABLE_MESSAGE,
  private val networkErrorMessage: String = DEFAULT_NETWORK_ERROR_MESSAGE,
  private val sessionRequiredMessage: String = DEFAULT_SESSION_REQUIRED_MESSAGE,
  private val invalidEmailMessage: String = DEFAULT_INVALID_EMAIL_MESSAGE,
  private val invalidPermanentEmailMessage: String = DEFAULT_INVALID_PERMANENT_EMAIL_MESSAGE,
  private val missingPasswordMessage: String = DEFAULT_MISSING_PASSWORD_MESSAGE,
  private val shortPasswordMessage: String = DEFAULT_SHORT_PASSWORD_MESSAGE,
  private val shortPermanentPasswordMessage: String = DEFAULT_SHORT_PERMANENT_PASSWORD_MESSAGE,
  private val passwordMismatchMessage: String = DEFAULT_PASSWORD_MISMATCH_MESSAGE,
  private val invalidSetupCredentialsMessage: String = DEFAULT_INVALID_SETUP_CREDENTIALS_MESSAGE,
  private val setupCompletedMessage: String = DEFAULT_SETUP_COMPLETED_MESSAGE,
  private val setupRateLimitedMessage: String = DEFAULT_SETUP_RATE_LIMITED_MESSAGE,
  private val setupExpiredMessage: String = DEFAULT_SETUP_EXPIRED_MESSAGE,
) : ViewModel() {

  private val _uiState = MutableStateFlow(AdminLoginUiState())
  val uiState: StateFlow<AdminLoginUiState> = _uiState.asStateFlow()

  private var submitJob: Job? = null

  init {
    refreshSetupStatus()
  }

  fun refreshSetupStatus() {
    viewModelScope.launch {
      adminMusicRepository.checkAdminSetupStatus().onSuccess { status ->
        _uiState.update { state ->
          state.copy(
            setupAvailable = status.setupAvailable,
            setupCompleted = status.setupCompleted,
          )
        }
      }
    }
  }

  fun onEmailChanged(value: String) {
    _uiState.update {
      it.copy(
        email = value,
        errorMessage = null,
        errorType = AdminLoginErrorType.NONE,
      )
    }
  }

  fun onPasswordChanged(value: String) {
    _uiState.update {
      it.copy(
        password = value,
        errorMessage = null,
        errorType = AdminLoginErrorType.NONE,
      )
    }
  }

  fun onNewAdminEmailChanged(value: String) {
    _uiState.update {
      it.copy(
        newAdminEmail = value,
        errorMessage = null,
        errorType = AdminLoginErrorType.NONE,
      )
    }
  }

  fun onNewAdminPasswordChanged(value: String) {
    _uiState.update {
      it.copy(
        newAdminPassword = value,
        errorMessage = null,
        errorType = AdminLoginErrorType.NONE,
      )
    }
  }

  fun onConfirmAdminPasswordChanged(value: String) {
    _uiState.update {
      it.copy(
        confirmAdminPassword = value,
        errorMessage = null,
        errorType = AdminLoginErrorType.NONE,
      )
    }
  }

  fun clearError() {
    _uiState.update {
      it.copy(
        errorMessage = null,
        errorType = AdminLoginErrorType.NONE,
      )
    }
  }

  fun resetForm() {
    submitJob?.cancel()
    submitJob = null
    _uiState.update {
      it.copy(
        step = AdminLoginStep.SIGN_IN,
        password = "",
        setupToken = null,
        newAdminEmail = "",
        newAdminPassword = "",
        confirmAdminPassword = "",
        isSubmitting = false,
        statusStage = null,
        errorMessage = null,
        errorType = AdminLoginErrorType.NONE,
      )
    }
  }

  fun submitAdminLogin(onAuthorized: (String) -> Unit) {
    val snapshot = _uiState.value
    if (snapshot.isSubmitting) return

    if (snapshot.step == AdminLoginStep.CREATE_PERMANENT_ADMIN) {
      submitPermanentAdminAccount(onAuthorized)
      return
    }

    val cleanIdentifier = snapshot.email.trim()
    val rawPassword = snapshot.password

    if (cleanIdentifier.equals(ADMIN_SETUP_USERNAME, ignoreCase = true)) {
      if (snapshot.setupCompleted) {
        _uiState.update {
          it.copy(
            password = "",
            errorMessage = setupCompletedMessage,
            errorType = AdminLoginErrorType.FIREBASE_AUTH,
          )
        }
        return
      }
      if (rawPassword.isBlank()) {
        _uiState.update {
          it.copy(
            errorMessage = missingPasswordMessage,
            errorType = AdminLoginErrorType.VALIDATION,
          )
        }
        return
      }
      submitOneTimeAdminSetupLogin(rawPassword)
      return
    }

    if (!EMAIL_REGEX.matches(cleanIdentifier)) {
      _uiState.update {
        it.copy(
          errorMessage = invalidEmailMessage,
          errorType = AdminLoginErrorType.VALIDATION,
        )
      }
      return
    }
    if (rawPassword.isBlank()) {
      _uiState.update {
        it.copy(
          errorMessage = missingPasswordMessage,
          errorType = AdminLoginErrorType.VALIDATION,
        )
      }
      return
    }
    if (rawPassword.length < MIN_PASSWORD_LENGTH) {
      _uiState.update {
        it.copy(
          errorMessage = shortPasswordMessage,
          errorType = AdminLoginErrorType.VALIDATION,
        )
      }
      return
    }

    submitJob?.cancel()
    submitJob =
      viewModelScope.launch {
        _uiState.update {
          it.copy(
            isSubmitting = true,
            statusStage = STAGE_SIGNING_IN,
            errorMessage = null,
            errorType = AdminLoginErrorType.NONE,
          )
        }
        try {
          completeFirebaseAdminSignIn(cleanIdentifier, rawPassword, onAuthorized)
        } catch (t: Throwable) {
          if (t is CancellationException) throw t
          val (errorType, message) = classifyVerificationFailure(t)
          safeDiagWarn("AdminLogin: unexpected failure (${t.javaClass.simpleName} -> $errorType)")
          _uiState.update {
            it.copy(
              password = "",
              isSubmitting = false,
              statusStage = null,
              errorMessage = message,
              errorType = errorType,
            )
          }
        }
      }
  }

  private fun submitOneTimeAdminSetupLogin(setupPassword: String) {
    submitJob?.cancel()
    submitJob =
      viewModelScope.launch {
        _uiState.update {
          it.copy(
            isSubmitting = true,
            statusStage = STAGE_VERIFYING_SETUP,
            errorMessage = null,
            errorType = AdminLoginErrorType.NONE,
          )
        }
        try {
          safeDiagDebug("AdminLogin: verifying one-time setup credentials")
          adminMusicRepository
            .loginWithAdminSetup(username = ADMIN_SETUP_USERNAME, password = setupPassword)
            .onSuccess { session ->
              safeDiagDebug("AdminLogin: temporary setup login verified -> requiring permanent account creation")
              _uiState.update {
                it.copy(
                  step = AdminLoginStep.CREATE_PERMANENT_ADMIN,
                  password = "",
                  setupToken = session.setupToken,
                  newAdminEmail = "",
                  newAdminPassword = "",
                  confirmAdminPassword = "",
                  isSubmitting = false,
                  statusStage = null,
                  errorMessage = null,
                  errorType = AdminLoginErrorType.NONE,
                )
              }
            }
            .onFailure { err ->
              val adminErr = err as? AdminVerificationException
              val code = adminErr?.errorCode
              val (errorType, message) =
                when (code) {
                  "admin_setup_completed" -> AdminLoginErrorType.FIREBASE_AUTH to setupCompletedMessage
                  "invalid_setup_credentials",
                  "missing_credentials" -> AdminLoginErrorType.FIREBASE_AUTH to invalidSetupCredentialsMessage
                  "setup_rate_limited" -> AdminLoginErrorType.FIREBASE_AUTH to setupRateLimitedMessage
                  else -> classifyVerificationFailure(err)
                }
              _uiState.update {
                it.copy(
                  password = "",
                  setupAvailable = if (code == "admin_setup_completed") false else it.setupAvailable,
                  setupCompleted = if (code == "admin_setup_completed") true else it.setupCompleted,
                  isSubmitting = false,
                  statusStage = null,
                  errorMessage = message,
                  errorType = errorType,
                )
              }
            }
        } catch (t: Throwable) {
          if (t is CancellationException) throw t
          val (errorType, message) = classifyVerificationFailure(t)
          _uiState.update {
            it.copy(
              password = "",
              isSubmitting = false,
              statusStage = null,
              errorMessage = message,
              errorType = errorType,
            )
          }
        }
      }
  }

  fun submitPermanentAdminAccount(onAuthorized: (String) -> Unit) {
    val snapshot = _uiState.value
    if (snapshot.isSubmitting) return

    val setupToken = snapshot.setupToken?.trim().orEmpty()
    if (setupToken.isBlank()) {
      _uiState.update {
        it.copy(
          step = AdminLoginStep.SIGN_IN,
          setupToken = null,
          newAdminPassword = "",
          confirmAdminPassword = "",
          errorMessage = setupExpiredMessage,
          errorType = AdminLoginErrorType.FIREBASE_AUTH,
        )
      }
      return
    }

    val cleanNewEmail = snapshot.newAdminEmail.trim()
    val newPassword = snapshot.newAdminPassword
    val confirmPassword = snapshot.confirmAdminPassword

    if (!EMAIL_REGEX.matches(cleanNewEmail)) {
      _uiState.update {
        it.copy(
          errorMessage = invalidPermanentEmailMessage,
          errorType = AdminLoginErrorType.VALIDATION,
        )
      }
      return
    }
    if (newPassword.length < MIN_PERMANENT_PASSWORD_LENGTH) {
      _uiState.update {
        it.copy(
          errorMessage = shortPermanentPasswordMessage,
          errorType = AdminLoginErrorType.VALIDATION,
        )
      }
      return
    }
    if (newPassword != confirmPassword) {
      _uiState.update {
        it.copy(
          errorMessage = passwordMismatchMessage,
          errorType = AdminLoginErrorType.VALIDATION,
        )
      }
      return
    }

    submitJob?.cancel()
    submitJob =
      viewModelScope.launch {
        _uiState.update {
          it.copy(
            isSubmitting = true,
            statusStage = STAGE_CREATING_PERMANENT_ACCOUNT,
            errorMessage = null,
            errorType = AdminLoginErrorType.NONE,
          )
        }
        try {
          val completeResult =
            adminMusicRepository.completeAdminSetup(
              setupToken = setupToken,
              email = cleanNewEmail,
              password = newPassword,
              confirmPassword = confirmPassword,
            )
          val completeErr = completeResult.exceptionOrNull()
          if (completeErr != null) {
            val adminErr = completeErr as? AdminVerificationException
            val code = adminErr?.errorCode
            when (code) {
              "email_already_exists",
              "invalid_email",
              "weak_password",
              "password_mismatch" -> {
                _uiState.update {
                  it.copy(
                    isSubmitting = false,
                    statusStage = null,
                    errorMessage = adminErr.message ?: invalidPermanentEmailMessage,
                    errorType = AdminLoginErrorType.VALIDATION,
                  )
                }
              }
              "admin_setup_completed" -> {
                _uiState.update {
                  it.copy(
                    step = AdminLoginStep.SIGN_IN,
                    setupAvailable = false,
                    setupCompleted = true,
                    setupToken = null,
                    newAdminPassword = "",
                    confirmAdminPassword = "",
                    isSubmitting = false,
                    statusStage = null,
                    errorMessage = setupCompletedMessage,
                    errorType = AdminLoginErrorType.FIREBASE_AUTH,
                  )
                }
              }
              "invalid_setup_token",
              "setup_token_expired" -> {
                _uiState.update {
                  it.copy(
                    step = AdminLoginStep.SIGN_IN,
                    setupToken = null,
                    newAdminPassword = "",
                    confirmAdminPassword = "",
                    isSubmitting = false,
                    statusStage = null,
                    errorMessage = setupExpiredMessage,
                    errorType = AdminLoginErrorType.FIREBASE_AUTH,
                  )
                }
              }
              else -> {
                val (errorType, message) = classifyVerificationFailure(completeErr)
                _uiState.update {
                  it.copy(
                    isSubmitting = false,
                    statusStage = null,
                    errorMessage = message,
                    errorType = errorType,
                  )
                }
              }
            }
            return@launch
          }

          safeDiagDebug("AdminLogin: permanent Admin account linked to owner UID; signing in")
          _uiState.update {
            it.copy(
              setupAvailable = false,
              setupCompleted = true,
              setupToken = null,
              statusStage = STAGE_SIGNING_IN,
            )
          }
          val signedIn = completeFirebaseAdminSignIn(cleanNewEmail, newPassword, onAuthorized)
          if (!signedIn) {
            _uiState.update { state ->
              state.copy(
                step = AdminLoginStep.SIGN_IN,
                email = cleanNewEmail,
                password = "",
                newAdminEmail = "",
                newAdminPassword = "",
                confirmAdminPassword = "",
              )
            }
          }
        } catch (t: Throwable) {
          if (t is CancellationException) throw t
          val (errorType, message) = classifyVerificationFailure(t)
          _uiState.update {
            it.copy(
              isSubmitting = false,
              statusStage = null,
              errorMessage = message,
              errorType = errorType,
            )
          }
        }
      }
  }

  private suspend fun completeFirebaseAdminSignIn(
    cleanEmail: String,
    rawPassword: String,
    onAuthorized: (String) -> Unit,
  ): Boolean {
    safeDiagDebug("AdminLogin: initiating Firebase Auth sign-in")
    when (val authResult = authService.signInWithEmailAndPassword(cleanEmail, rawPassword)) {
      is AuthOperationResult.Error -> {
        safeDiagWarn("AdminLogin: Firebase Auth sign-in failed")
        _uiState.update {
          it.copy(
            password = "",
            newAdminPassword = "",
            confirmAdminPassword = "",
            isSubmitting = false,
            statusStage = null,
            errorMessage = authResult.message,
            errorType = AdminLoginErrorType.FIREBASE_AUTH,
          )
        }
        return false
      }
      AuthOperationResult.Success -> Unit
    }

    val signedInUid = authService.currentUserUid?.trim()?.takeIf { it.isNotEmpty() }
    val syncSource = pushSyncSource
    if (signedInUid != null && syncSource != null) {
      _uiState.update { it.copy(statusStage = STAGE_SYNCING_SESSION) }
      val sessionValid =
        runCatching { syncSource.forceSyncSessionAndCheckValid(signedInUid) }.getOrDefault(true)
      if (!sessionValid) {
        safeDiagWarn("AdminLogin: device session rejected during post-login sync")
        _uiState.update {
          it.copy(
            password = "",
            newAdminPassword = "",
            confirmAdminPassword = "",
            isSubmitting = false,
            statusStage = null,
            errorMessage = sessionRequiredMessage,
            errorType = AdminLoginErrorType.SESSION_REQUIRED,
          )
        }
        return false
      }
    }

    // Temporary simplified access: allow any successfully signed-in Firebase user
    // to enter the Admin Dashboard without Cloudflare LIBRARY_OWNER_UID verification.
    safeDiagDebug("AdminLogin: Firebase login succeeded -> bypassing Worker owner check for dashboard entry")
    val resolvedUid = signedInUid.orEmpty()
    _uiState.update {
      it.copy(
        step = AdminLoginStep.SIGN_IN,
        password = "",
        setupToken = null,
        newAdminEmail = "",
        newAdminPassword = "",
        confirmAdminPassword = "",
        isSubmitting = false,
        statusStage = null,
        errorMessage = null,
        errorType = AdminLoginErrorType.NONE,
      )
    }
    onAuthorized(resolvedUid)
    return true
  }

  private fun classifyVerificationFailure(err: Throwable): Pair<AdminLoginErrorType, String> =
    when (err) {
      is AdminVerificationException ->
        when (err.reason) {
          AdminVerificationFailureReason.FORBIDDEN ->
            AdminLoginErrorType.ACCESS_RESTRICTED to accessRestrictedMessage
          AdminVerificationFailureReason.NETWORK_ERROR ->
            AdminLoginErrorType.NETWORK_ERROR to networkErrorMessage
          AdminVerificationFailureReason.SERVER_ERROR ->
            AdminLoginErrorType.SERVER_UNAVAILABLE to serverUnavailableMessage
          AdminVerificationFailureReason.AUTH_REQUIRED,
          AdminVerificationFailureReason.SESSION_NOT_REGISTERED ->
            AdminLoginErrorType.SESSION_REQUIRED to sessionRequiredMessage
        }
      is IOException -> AdminLoginErrorType.NETWORK_ERROR to networkErrorMessage
      else -> AdminLoginErrorType.SERVER_UNAVAILABLE to serverUnavailableMessage
    }

  companion object {
    private const val DIAG_TAG = "VynozaAdminDiag"
    private const val ADMIN_SETUP_USERNAME = "admin"
    private const val MIN_PASSWORD_LENGTH = 6
    private const val MIN_PERMANENT_PASSWORD_LENGTH = 8
    private const val STAGE_VERIFYING_SETUP = "Verifying setup credentials..."
    private const val STAGE_CREATING_PERMANENT_ACCOUNT = "Creating permanent Admin account..."
    private const val STAGE_SIGNING_IN = "Signing in with Firebase..."
    private const val STAGE_SYNCING_SESSION = "Syncing device session..."
    private const val STAGE_VERIFYING_OWNER = "Verifying owner access..."
    private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    const val DEFAULT_INVALID_EMAIL_MESSAGE =
      "Enter a valid Admin email address (or \"admin\" during initial setup)."
    const val DEFAULT_INVALID_PERMANENT_EMAIL_MESSAGE =
      "Enter a valid email address for your permanent Admin account."
    const val DEFAULT_MISSING_PASSWORD_MESSAGE = "Enter your account password."
    const val DEFAULT_SHORT_PASSWORD_MESSAGE = "Password must be at least 6 characters."
    const val DEFAULT_SHORT_PERMANENT_PASSWORD_MESSAGE =
      "Permanent Admin password must be at least 8 characters long."
    const val DEFAULT_PASSWORD_MISMATCH_MESSAGE = "Passwords do not match."
    const val DEFAULT_INVALID_SETUP_CREDENTIALS_MESSAGE =
      "Invalid setup username or password."
    const val DEFAULT_SETUP_COMPLETED_MESSAGE =
      "One-time Admin setup is permanently disabled. Please sign in with your permanent Admin email and password."
    const val DEFAULT_SETUP_RATE_LIMITED_MESSAGE =
      "Too many failed setup attempts. Please wait 15 minutes and try again."
    const val DEFAULT_SETUP_EXPIRED_MESSAGE =
      "Your setup session expired. Please enter your setup password again."
    const val DEFAULT_ACCESS_RESTRICTED_MESSAGE =
      "Access restricted. Only the official VYNOZA owner account can enter the Admin Dashboard."
    const val DEFAULT_SERVER_UNAVAILABLE_MESSAGE =
      "Admin server verification is currently unavailable. Please try again later."
    const val DEFAULT_NETWORK_ERROR_MESSAGE =
      "Unable to reach the admin verification server. Check your internet connection and try again."
    const val DEFAULT_SESSION_REQUIRED_MESSAGE =
      "Your session could not be verified. Please sign in again and retry."

    private fun safeDiagDebug(message: String) {
      runCatching { Log.d(DIAG_TAG, message) }
    }

    private fun safeDiagWarn(message: String) {
      runCatching { Log.w(DIAG_TAG, message) }
    }
  }
}
