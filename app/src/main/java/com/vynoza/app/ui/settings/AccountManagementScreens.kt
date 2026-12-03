package com.vynoza.app.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Cake
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.vynoza.app.R
import com.vynoza.app.core.model.UserPrivateAccount
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.ui.components.VynozaCreatorAvatar
import com.vynoza.app.ui.components.launchProfileShareSheet
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaVioletContainer

private enum class AccountSubDialog {
  NONE,
  CHANGE_EMAIL,
  CHANGE_PASSWORD,
  PROFILE_PICTURE,
  DATE_OF_BIRTH,
  PHONE_NUMBER,
}

@Composable
internal fun AccountSettingsDialog(
  profile: UserPublicProfile?,
  privateAccount: UserPrivateAccount? = null,
  accountEmail: String?,
  accountPhone: String? = null,
  isSendingPasswordReset: Boolean,
  isBusyAccountAction: Boolean = false,
  accountActionMessage: String?,
  accountActionIsError: Boolean,
  phoneVerificationState: PhoneVerificationUiState = PhoneVerificationUiState(),
  onSendPasswordReset: (String?) -> Unit,
  onRequestEmailChange: (currentPassword: String, newEmail: String, onSuccess: () -> Unit) -> Unit = { _, _, _ -> },
  onRefreshEmailVerification: () -> Unit = {},
  onChangePassword: (currentPassword: String, newPassword: String, confirmPassword: String, onSuccess: () -> Unit) -> Unit = { _, _, _, _ -> },
  onUploadAvatar: (Context, Uri, () -> Unit) -> Unit = { _, _, _ -> },
  onRemoveAvatar: (() -> Unit) -> Unit = {},
  onUpdateDob: (String, () -> Unit) -> Unit = { _, _ -> },
  onStartPhoneOtp: (Activity?, String, String) -> Unit = { _, _, _ -> },
  onSubmitPhoneOtp: (String) -> Unit = {},
  onResetPhoneOtp: () -> Unit = {},
  onClearMessage: () -> Unit = {},
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  var activeSubDialog by remember { mutableStateOf(AccountSubDialog.NONE) }
  val emailDisplay =
    accountEmail?.takeIf { it.isNotBlank() }
      ?: privateAccount?.email?.takeIf { it.isNotBlank() }
      ?: "Signed-in Firebase Account"
  val handleDisplay = profile?.username?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "@vynoza"
  val phoneDisplay =
    accountPhone?.takeIf { it.isNotBlank() }
      ?: privateAccount?.phoneNumber?.takeIf { it.isNotBlank() }
      ?: "Not linked"
  val dobDisplay = privateAccount?.dateOfBirth?.takeIf { it.isNotBlank() } ?: "Not set"

  when (activeSubDialog) {
    AccountSubDialog.CHANGE_EMAIL ->
      ChangeEmailDialog(
        currentEmail = accountEmail,
        isBusy = isBusyAccountAction,
        statusMessage = accountActionMessage,
        isError = accountActionIsError,
        onSendVerification = { currentPass, newEmail ->
          onRequestEmailChange(currentPass, newEmail) {}
        },
        onRefreshStatus = onRefreshEmailVerification,
        onDismiss = {
          onClearMessage()
          activeSubDialog = AccountSubDialog.NONE
        },
      )

    AccountSubDialog.CHANGE_PASSWORD ->
      ChangePasswordDialog(
        isBusy = isBusyAccountAction,
        statusMessage = accountActionMessage,
        isError = accountActionIsError,
        onChangePassword = { currentPass, newPass, confirmPass ->
          onChangePassword(currentPass, newPass, confirmPass) {}
        },
        onDismiss = {
          onClearMessage()
          activeSubDialog = AccountSubDialog.NONE
        },
      )

    AccountSubDialog.PROFILE_PICTURE ->
      ProfilePictureDialog(
        profile = profile,
        isBusy = isBusyAccountAction,
        statusMessage = accountActionMessage,
        isError = accountActionIsError,
        onUploadAvatar = { uri -> onUploadAvatar(context, uri) {} },
        onRemoveAvatar = { onRemoveAvatar {} },
        onDismiss = {
          onClearMessage()
          activeSubDialog = AccountSubDialog.NONE
        },
      )

    AccountSubDialog.DATE_OF_BIRTH ->
      DateOfBirthDialog(
        initialDob = privateAccount?.dateOfBirth.orEmpty(),
        isBusy = isBusyAccountAction,
        statusMessage = accountActionMessage,
        isError = accountActionIsError,
        onSaveDob = { dob ->
          onUpdateDob(dob) { activeSubDialog = AccountSubDialog.NONE }
        },
        onDismiss = {
          onClearMessage()
          activeSubDialog = AccountSubDialog.NONE
        },
      )

    AccountSubDialog.PHONE_NUMBER ->
      PhoneNumberDialog(
        currentPhone = phoneDisplay,
        verificationState = phoneVerificationState,
        onStartVerification = { cc, local ->
          onStartPhoneOtp(context.findAccountHostActivity(), cc, local)
        },
        onVerifyCode = onSubmitPhoneOtp,
        onDismiss = {
          onResetPhoneOtp()
          activeSubDialog = AccountSubDialog.NONE
        },
      )

    AccountSubDialog.NONE -> Unit
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("settings_account_dialog"),
    icon = {
      Box(
        modifier = Modifier.size(48.dp).background(VynozaVioletContainer, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(imageVector = Icons.Rounded.Person, contentDescription = null, tint = VynozaLavenderSoft)
      }
    },
    title = {
      Text(
        text = stringResource(R.string.settings_account_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          VynozaCreatorAvatar(
            displayName = profile?.displayName ?: "Vynoza Creator",
            avatarUrl = profile?.avatarUrl,
            size = 48.dp,
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = profile?.displayName ?: "Vynoza Creator",
              style = MaterialTheme.typography.titleSmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = handleDisplay,
              style = MaterialTheme.typography.bodySmall,
              color = VynozaLavenderSoft,
            )
          }
        }

        AccountInfoRow(label = "Display Name", value = profile?.displayName ?: "Vynoza Creator")
        AccountInfoRow(label = "Handle", value = handleDisplay)
        AccountInfoRow(label = "Email", value = emailDisplay)
        AccountInfoRow(label = "Phone Number", value = phoneDisplay)
        AccountInfoRow(label = "Date of Birth", value = dobDisplay)
        AccountInfoRow(label = "Authentication", value = "Firebase Email, Password & SMS OTP")

        OutlinedButton(
          onClick = {
            onClearMessage()
            activeSubDialog = AccountSubDialog.PROFILE_PICTURE
          },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("account_profile_picture_button"),
        ) {
          Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Profile Picture")
        }

        OutlinedButton(
          onClick = {
            onClearMessage()
            activeSubDialog = AccountSubDialog.CHANGE_EMAIL
          },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("account_change_email_button"),
        ) {
          Icon(Icons.Rounded.AlternateEmail, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Change Email")
        }

        OutlinedButton(
          onClick = {
            onClearMessage()
            activeSubDialog = AccountSubDialog.CHANGE_PASSWORD
          },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("account_change_password_button"),
        ) {
          Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Change Password")
        }

        OutlinedButton(
          onClick = {
            onClearMessage()
            activeSubDialog = AccountSubDialog.DATE_OF_BIRTH
          },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("account_dob_button"),
        ) {
          Icon(Icons.Rounded.Cake, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Date of Birth")
        }

        OutlinedButton(
          onClick = {
            onResetPhoneOtp()
            activeSubDialog = AccountSubDialog.PHONE_NUMBER
          },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("account_phone_button"),
        ) {
          Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Phone Number (SMS OTP)")
        }

        if (profile != null) {
          OutlinedButton(
            onClick = { launchProfileShareSheet(context, profile) },
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_share_profile_button"),
          ) {
            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.size(8.dp))
            Text(stringResource(R.string.share_profile))
          }
        }

        if (!accountEmail.isNullOrBlank()) {
          Button(
            onClick = { onSendPasswordReset(accountEmail) },
            enabled = !isSendingPasswordReset,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_password_reset_button"),
          ) {
            if (isSendingPasswordReset) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
              Icon(Icons.Rounded.Email, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.size(8.dp))
              Text("Send Password Reset Email")
            }
          }
        }

        if (!accountActionMessage.isNullOrBlank()) {
          Text(
            text = accountActionMessage,
            style = MaterialTheme.typography.bodySmall,
            color = if (accountActionIsError) VynozaError else VynozaSuccess,
            modifier = Modifier.testTag("settings_account_status_message"),
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss, modifier = Modifier.testTag("settings_dialog_close_button")) {
        Text(stringResource(R.string.dismiss))
      }
    },
  )
}

@Composable
private fun ChangeEmailDialog(
  currentEmail: String?,
  isBusy: Boolean,
  statusMessage: String?,
  isError: Boolean,
  onSendVerification: (currentPassword: String, newEmail: String) -> Unit,
  onRefreshStatus: () -> Unit,
  onDismiss: () -> Unit,
) {
  var currentPassword by remember { mutableStateOf("") }
  var newEmail by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("change_email_dialog"),
    title = { Text("Change Email", color = MaterialTheme.colorScheme.onSurface) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = "Current email: ${currentEmail ?: "None"}. Firebase sends a verification link to your new email before updating your account.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          value = currentPassword,
          onValueChange = { currentPassword = it },
          label = { Text("Current Password") },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          colors = accountFieldColors(),
          modifier = Modifier.fillMaxWidth().testTag("change_email_password_input"),
        )
        OutlinedTextField(
          value = newEmail,
          onValueChange = { newEmail = it },
          label = { Text("New Email Address") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
          colors = accountFieldColors(),
          modifier = Modifier.fillMaxWidth().testTag("change_email_new_input"),
        )
        OutlinedButton(
          onClick = onRefreshStatus,
          enabled = !isBusy,
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("refresh_email_status_button"),
        ) {
          Text("Refresh Email Verification Status")
        }
        if (!statusMessage.isNullOrBlank()) {
          Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) VynozaError else VynozaSuccess,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onSendVerification(currentPassword, newEmail) },
        enabled = !isBusy,
        colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
        modifier = Modifier.testTag("send_email_verification_button"),
      ) {
        Text("Send Verification Link")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    },
  )
}

@Composable
private fun ChangePasswordDialog(
  isBusy: Boolean,
  statusMessage: String?,
  isError: Boolean,
  onChangePassword: (currentPassword: String, newPassword: String, confirmPassword: String) -> Unit,
  onDismiss: () -> Unit,
) {
  var currentPassword by remember { mutableStateOf("") }
  var newPassword by remember { mutableStateOf("") }
  var confirmPassword by remember { mutableStateOf("") }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("change_password_dialog"),
    title = { Text("Change Password", color = MaterialTheme.colorScheme.onSurface) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        OutlinedTextField(
          value = currentPassword,
          onValueChange = { currentPassword = it },
          label = { Text("Current Password") },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          colors = accountFieldColors(),
          modifier = Modifier.fillMaxWidth().testTag("change_password_current_input"),
        )
        OutlinedTextField(
          value = newPassword,
          onValueChange = { newPassword = it },
          label = { Text("New Password (min 8 chars)") },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          colors = accountFieldColors(),
          modifier = Modifier.fillMaxWidth().testTag("change_password_new_input"),
        )
        OutlinedTextField(
          value = confirmPassword,
          onValueChange = { confirmPassword = it },
          label = { Text("Confirm New Password") },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          colors = accountFieldColors(),
          modifier = Modifier.fillMaxWidth().testTag("change_password_confirm_input"),
        )
        if (!statusMessage.isNullOrBlank()) {
          Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) VynozaError else VynozaSuccess,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onChangePassword(currentPassword, newPassword, confirmPassword) },
        enabled = !isBusy,
        colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
        modifier = Modifier.testTag("save_password_change_button"),
      ) {
        Text("Update Password")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    },
  )
}

@Composable
private fun ProfilePictureDialog(
  profile: UserPublicProfile?,
  isBusy: Boolean,
  statusMessage: String?,
  isError: Boolean,
  onUploadAvatar: (Uri) -> Unit,
  onRemoveAvatar: () -> Unit,
  onDismiss: () -> Unit,
) {
  val photoPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
      if (uri != null) {
        onUploadAvatar(uri)
      }
    }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("profile_picture_dialog"),
    title = { Text("Profile Picture", color = MaterialTheme.colorScheme.onSurface) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        VynozaCreatorAvatar(
          displayName = profile?.displayName ?: "Vynoza Creator",
          avatarUrl = profile?.avatarUrl,
          size = 84.dp,
        )
        Button(
          onClick = {
            photoPickerLauncher.launch(
              PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
          },
          enabled = !isBusy,
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("pick_profile_photo_button"),
        ) {
          Text(if (profile?.avatarUrl.isNullOrBlank()) "Choose Photo" else "Change Photo")
        }
        if (!profile?.avatarUrl.isNullOrBlank()) {
          OutlinedButton(
            onClick = onRemoveAvatar,
            enabled = !isBusy,
            border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.6f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = VynozaError),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("remove_profile_photo_button"),
          ) {
            Text("Remove Profile Picture")
          }
        }
        if (isBusy) {
          CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
        }
        if (!statusMessage.isNullOrBlank()) {
          Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) VynozaError else VynozaSuccess,
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    },
  )
}

@Composable
private fun DateOfBirthDialog(
  initialDob: String,
  isBusy: Boolean,
  statusMessage: String?,
  isError: Boolean,
  onSaveDob: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  var dobInput by remember(initialDob) { mutableStateOf(initialDob) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("dob_dialog"),
    title = { Text("Date of Birth", color = MaterialTheme.colorScheme.onSurface) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = "Enter your date of birth in YYYY-MM-DD format (minimum age 13). Stored privately in your account record.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          value = dobInput,
          onValueChange = { dobInput = it.take(10) },
          label = { Text("YYYY-MM-DD") },
          placeholder = { Text("1999-05-14") },
          singleLine = true,
          colors = accountFieldColors(),
          modifier = Modifier.fillMaxWidth().testTag("dob_input"),
        )
        if (!statusMessage.isNullOrBlank()) {
          Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) VynozaError else VynozaSuccess,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onSaveDob(dobInput) },
        enabled = !isBusy,
        colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
        modifier = Modifier.testTag("save_dob_button"),
      ) {
        Text("Save")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    },
  )
}

@Composable
private fun PhoneNumberDialog(
  currentPhone: String,
  verificationState: PhoneVerificationUiState,
  onStartVerification: (countryCode: String, localNumber: String) -> Unit,
  onVerifyCode: (smsCode: String) -> Unit,
  onDismiss: () -> Unit,
) {
  var countryCode by remember { mutableStateOf("+1") }
  var localNumber by remember { mutableStateOf("") }
  var otpCode by remember { mutableStateOf("") }
  val presetCountryCodes = listOf("+1", "+44", "+234", "+91", "+61")

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("phone_dialog"),
    title = { Text("Phone Number", color = MaterialTheme.colorScheme.onSurface) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = "Current phone: $currentPhone. Verify your number using Firebase SMS OTP.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          presetCountryCodes.forEach { preset ->
            FilterChip(
              selected = countryCode == preset,
              onClick = { countryCode = preset },
              label = { Text(preset) },
            )
          }
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedTextField(
            value = countryCode,
            onValueChange = { countryCode = it.take(5) },
            label = { Text("Code") },
            singleLine = true,
            colors = accountFieldColors(),
            modifier = Modifier.width(88.dp).testTag("phone_country_code_input"),
          )
          OutlinedTextField(
            value = localNumber,
            onValueChange = { localNumber = it.take(15) },
            label = { Text("Phone Number") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            colors = accountFieldColors(),
            modifier = Modifier.weight(1f).testTag("phone_local_number_input"),
          )
        }

        Button(
          onClick = { onStartVerification(countryCode, localNumber) },
          enabled = !verificationState.isSendingCode && !verificationState.isVerifyingCode,
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("send_phone_otp_button"),
        ) {
          Text(if (verificationState.isSendingCode) "Sending SMS..." else "Send SMS Verification Code")
        }

        if (!verificationState.verificationId.isNullOrBlank()) {
          OutlinedTextField(
            value = otpCode,
            onValueChange = { otpCode = it.take(8) },
            label = { Text("6-Digit SMS Code") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            colors = accountFieldColors(),
            modifier = Modifier.fillMaxWidth().testTag("phone_otp_code_input"),
          )
          Button(
            onClick = { onVerifyCode(otpCode) },
            enabled = !verificationState.isVerifyingCode,
            colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("verify_phone_otp_button"),
          ) {
            Text(if (verificationState.isVerifyingCode) "Verifying..." else "Verify & Save Number")
          }
        }

        if (!verificationState.statusMessage.isNullOrBlank()) {
          Text(
            text = verificationState.statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = if (verificationState.isError) VynozaError else VynozaSuccess,
            modifier = Modifier.testTag("phone_verification_status"),
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    },
  )
}

@Composable
private fun AccountInfoRow(
  label: String,
  value: String,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = VynozaSurfaceDeep,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(text = label, style = MaterialTheme.typography.labelSmall, color = VynozaLavenderSoft)
      Text(text = value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
  }
}

@Composable
private fun accountFieldColors() =
  OutlinedTextFieldDefaults.colors(
    focusedContainerColor = VynozaSurfaceDeep,
    unfocusedContainerColor = VynozaSurfaceDeep,
    focusedBorderColor = VynozaPurplePrimary,
    unfocusedBorderColor = VynozaBorderSubtle,
  )

private tailrec fun Context.findAccountHostActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findAccountHostActivity()
    else -> null
  }
