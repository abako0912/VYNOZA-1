package com.vynoza.app.data.service

import android.app.Activity
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.FirebaseException
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.auth.auth
import com.google.firebase.auth.userProfileChangeRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

sealed interface AuthOperationResult {
  data object Success : AuthOperationResult
  data class Error(val message: String) : AuthOperationResult
}

interface VynozaAuthService {
  val currentUser: FirebaseUser?
  val currentUserUid: String?
    get() = currentUser?.uid
  val currentUserEmail: String?
    get() = currentUser?.email
  val currentUserPhoneNumber: String?
    get() = currentUser?.phoneNumber

  fun authStateFlow(): Flow<FirebaseUser?>
  suspend fun signInWithEmailAndPassword(email: String, password: String): AuthOperationResult
  suspend fun createAccountWithEmailAndPassword(
    email: String,
    password: String,
    displayName: String,
  ): AuthOperationResult
  suspend fun createAccountWithEmailAndPassword(
    email: String,
    password: String,
    displayName: String,
    username: String?,
  ): AuthOperationResult = createAccountWithEmailAndPassword(email, password, displayName)
  suspend fun sendPasswordResetEmail(email: String): AuthOperationResult
  fun signOut()
  fun consumePendingDisplayName(): String? = null
  fun consumePendingUsername(): String? = null

  suspend fun reauthenticateWithPassword(password: String): AuthOperationResult =
    AuthOperationResult.Error("Password re-authentication is not available.")

  suspend fun sendVerificationAndUpdateEmail(
    currentPassword: String,
    newEmail: String,
  ): AuthOperationResult = AuthOperationResult.Error("Email updates are not available.")

  suspend fun changePassword(
    currentPassword: String,
    newPassword: String,
  ): AuthOperationResult = AuthOperationResult.Error("Password updates are not available.")

  suspend fun reloadCurrentUser(): AuthOperationResult = AuthOperationResult.Success

  fun startPhoneNumberVerification(
    activity: Activity,
    phoneNumberE164: String,
    onCodeSent: (String) -> Unit,
    onAutoVerified: (PhoneAuthCredential) -> Unit,
    onVerificationFailed: (String) -> Unit,
  ) {
    onVerificationFailed("Phone OTP verification requires a live Firebase session.")
  }

  suspend fun updatePhoneWithCredential(credential: PhoneAuthCredential): AuthOperationResult =
    AuthOperationResult.Error("Phone updates are not available.")

  suspend fun verifyAndUpdatePhoneNumber(
    verificationId: String,
    smsCode: String,
  ): AuthOperationResult = AuthOperationResult.Error("Phone verification is not available.")
}

class FirebaseVynozaAuthService(
  private val auth: FirebaseAuth = Firebase.auth,
) : VynozaAuthService {

  @Volatile private var pendingDisplayName: String? = null
  @Volatile private var pendingUsername: String? = null

  override val currentUser: FirebaseUser?
    get() = auth.currentUser

  override val currentUserEmail: String?
    get() = auth.currentUser?.email

  override val currentUserPhoneNumber: String?
    get() = auth.currentUser?.phoneNumber

  override fun authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
      trySend(firebaseAuth.currentUser)
    }
    auth.addAuthStateListener(listener)
    awaitClose { auth.removeAuthStateListener(listener) }
  }

  override suspend fun signInWithEmailAndPassword(
    email: String,
    password: String,
  ): AuthOperationResult {
    return try {
      pendingDisplayName = null
      pendingUsername = null
      auth.signInWithEmailAndPassword(email.trim(), password).await()
      AuthOperationResult.Success
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Email sign-in failed", e)
      AuthOperationResult.Error(mapFirebaseAuthError(e, "Sign in failed"))
    }
  }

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
    val cleanName = displayName.trim()
    val cleanUsername = username?.trim()?.removePrefix("@")?.lowercase()
    return try {
      pendingDisplayName = cleanName.takeIf { it.isNotEmpty() }
      pendingUsername = cleanUsername.takeIf { !it.isNullOrBlank() }
      val result = auth.createUserWithEmailAndPassword(email.trim(), password).await()
      val user = result.user
      if (user != null && cleanName.isNotEmpty()) {
        val profileUpdates = userProfileChangeRequest { this.displayName = cleanName }
        user.updateProfile(profileUpdates).await()
      }
      AuthOperationResult.Success
    } catch (e: CancellationException) {
      pendingDisplayName = null
      pendingUsername = null
      throw e
    } catch (e: Exception) {
      pendingDisplayName = null
      pendingUsername = null
      Log.w(TAG, "Account creation failed", e)
      AuthOperationResult.Error(mapFirebaseAuthError(e, "Account creation failed"))
    }
  }

  override suspend fun sendPasswordResetEmail(email: String): AuthOperationResult {
    return try {
      auth.sendPasswordResetEmail(email.trim()).await()
      AuthOperationResult.Success
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Password reset failed", e)
      AuthOperationResult.Error(mapFirebaseAuthError(e, "Failed to send password reset email"))
    }
  }

  override suspend fun reauthenticateWithPassword(password: String): AuthOperationResult {
    val user = auth.currentUser ?: return AuthOperationResult.Error("Please sign in again.")
    val email = user.email?.trim().takeIf { !it.isNullOrBlank() }
      ?: return AuthOperationResult.Error("No verified email is attached to this account for password verification.")
    if (password.isBlank()) {
      return AuthOperationResult.Error("Please enter your current password.")
    }
    return try {
      val credential = EmailAuthProvider.getCredential(email, password)
      user.reauthenticate(credential).await()
      AuthOperationResult.Success
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Re-authentication failed", e)
      AuthOperationResult.Error(mapFirebaseAuthError(e, "Current password verification failed."))
    }
  }

  override suspend fun sendVerificationAndUpdateEmail(
    currentPassword: String,
    newEmail: String,
  ): AuthOperationResult {
    val user = auth.currentUser ?: return AuthOperationResult.Error("Please sign in again.")
    val cleanEmail = newEmail.trim()
    if (cleanEmail.length !in 3..254 || !cleanEmail.contains("@") || !cleanEmail.contains(".")) {
      return AuthOperationResult.Error("Please enter a valid new email address.")
    }
    if (cleanEmail.equals(user.email, ignoreCase = true)) {
      return AuthOperationResult.Error("Please enter a different email address.")
    }
    val reauth = reauthenticateWithPassword(currentPassword)
    if (reauth is AuthOperationResult.Error) return reauth

    return try {
      user.verifyBeforeUpdateEmail(cleanEmail).await()
      AuthOperationResult.Success
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "verifyBeforeUpdateEmail failed", e)
      AuthOperationResult.Error(mapFirebaseAuthError(e, "Failed to send verification email."))
    }
  }

  override suspend fun changePassword(
    currentPassword: String,
    newPassword: String,
  ): AuthOperationResult {
    val user = auth.currentUser ?: return AuthOperationResult.Error("Please sign in again.")
    if (newPassword.length < 8) {
      return AuthOperationResult.Error("New password must be at least 8 characters long.")
    }
    val reauth = reauthenticateWithPassword(currentPassword)
    if (reauth is AuthOperationResult.Error) return reauth

    return try {
      user.updatePassword(newPassword).await()
      AuthOperationResult.Success
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "updatePassword failed", e)
      AuthOperationResult.Error(mapFirebaseAuthError(e, "Failed to update password."))
    }
  }

  override suspend fun reloadCurrentUser(): AuthOperationResult {
    val user = auth.currentUser ?: return AuthOperationResult.Error("No signed-in user.")
    return try {
      user.reload().await()
      AuthOperationResult.Success
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "User reload failed", e)
      AuthOperationResult.Error(mapFirebaseAuthError(e, "Failed to refresh account status."))
    }
  }

  override fun startPhoneNumberVerification(
    activity: Activity,
    phoneNumberE164: String,
    onCodeSent: (String) -> Unit,
    onAutoVerified: (PhoneAuthCredential) -> Unit,
    onVerificationFailed: (String) -> Unit,
  ) {
    val cleanPhone = phoneNumberE164.trim()
    val callbacks =
      object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
        override fun onVerificationCompleted(credential: PhoneAuthCredential) {
          onAutoVerified(credential)
        }

        override fun onVerificationFailed(e: FirebaseException) {
          Log.w(TAG, "Phone verification failed", e)
          onVerificationFailed(mapFirebaseAuthError(e, "Phone verification failed."))
        }

        override fun onCodeSent(
          verificationId: String,
          token: PhoneAuthProvider.ForceResendingToken,
        ) {
          onCodeSent(verificationId)
        }
      }

    val options =
      PhoneAuthOptions.newBuilder(auth)
        .setPhoneNumber(cleanPhone)
        .setTimeout(60L, TimeUnit.SECONDS)
        .setActivity(activity)
        .setCallbacks(callbacks)
        .build()
    try {
      PhoneAuthProvider.verifyPhoneNumber(options)
    } catch (e: Exception) {
      Log.w(TAG, "Phone verification invocation failed", e)
      onVerificationFailed(mapFirebaseAuthError(e, "Phone verification failed."))
    }
  }

  override suspend fun updatePhoneWithCredential(credential: PhoneAuthCredential): AuthOperationResult {
    val user = auth.currentUser ?: return AuthOperationResult.Error("Please sign in again.")
    return try {
      user.updatePhoneNumber(credential).await()
      AuthOperationResult.Success
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Phone update failed", e)
      AuthOperationResult.Error(mapFirebaseAuthError(e, "Failed to verify and link phone number."))
    }
  }

  override suspend fun verifyAndUpdatePhoneNumber(
    verificationId: String,
    smsCode: String,
  ): AuthOperationResult {
    val cleanCode = smsCode.trim()
    if (verificationId.isBlank() || cleanCode.length < 4) {
      return AuthOperationResult.Error("Please enter the SMS verification code.")
    }
    return try {
      val credential = PhoneAuthProvider.getCredential(verificationId, cleanCode)
      updatePhoneWithCredential(credential)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "OTP verification failed", e)
      AuthOperationResult.Error(mapFirebaseAuthError(e, "Invalid verification code."))
    }
  }

  override fun signOut() {
    pendingDisplayName = null
    pendingUsername = null
    auth.signOut()
  }

  override fun consumePendingDisplayName(): String? {
    val value = pendingDisplayName
    pendingDisplayName = null
    return value
  }

  override fun consumePendingUsername(): String? {
    val value = pendingUsername
    pendingUsername = null
    return value
  }

  internal companion object {
    const val TAG = "VynozaAuth"
    const val BILLING_NOT_ENABLED_FRIENDLY_MESSAGE =
      "SMS verification is temporarily unavailable because billing is not enabled for this Firebase project. Please try again later once SMS billing is configured."

    internal fun mapFirebaseAuthError(exception: Exception, fallback: String): String {
      if (exception is FirebaseAuthRecentLoginRequiredException) {
        return "For your security, please re-enter your current password before making this change."
      }
      val authCode = (exception as? FirebaseAuthException)?.errorCode
      val billingDisabled =
        authCode.equals("ERROR_BILLING_NOT_ENABLED", ignoreCase = true) ||
          generateSequence<Throwable>(exception) { it.cause }
            .any { throwable ->
              val msg = throwable.message.orEmpty()
              msg.contains("BILLING_NOT_ENABLED", ignoreCase = true) ||
                msg.contains("ERROR_BILLING_NOT_ENABLED", ignoreCase = true)
            }
      if (billingDisabled) {
        return BILLING_NOT_ENABLED_FRIENDLY_MESSAGE
      }
      if (exception is FirebaseAuthException) {
        return when (exception.errorCode) {
          "ERROR_OPERATION_NOT_ALLOWED" ->
            "This sign-in method is not enabled yet in Firebase Console (Authentication -> Sign-in method)."
          "ERROR_INVALID_EMAIL" -> "Please enter a valid email address."
          "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL" ->
            "Incorrect email or password."
          "ERROR_USER_NOT_FOUND" -> "No account exists for that email address."
          "ERROR_EMAIL_ALREADY_IN_USE" -> "An account with this email already exists."
          "ERROR_CREDENTIAL_ALREADY_IN_USE" -> "This phone number is already linked to another account."
          "ERROR_INVALID_VERIFICATION_CODE" -> "The SMS verification code is incorrect."
          "ERROR_SESSION_EXPIRED" -> "The verification code expired. Please request a new SMS code."
          "ERROR_INVALID_PHONE_NUMBER" -> "Please enter a valid phone number including country code."
          "ERROR_WEAK_PASSWORD" -> "Password must be at least 8 characters long."
          "ERROR_USER_DISABLED" -> "This account has been disabled."
          "ERROR_TOO_MANY_REQUESTS" -> "Too many attempts. Please wait a moment and try again."
          else -> exception.localizedMessage ?: fallback
        }
      }
      return exception.localizedMessage ?: fallback
    }
  }
}
