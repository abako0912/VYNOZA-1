package com.vynoza.app.ui.music

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaErrorContainer
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaWarning

@Composable
fun AdminLoginScreen(
  viewModel: AdminLoginViewModel,
  onBack: () -> Unit,
  onAuthorized: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var passwordVisible by remember { mutableStateOf(false) }
  var newPasswordVisible by remember { mutableStateOf(false) }
  var confirmPasswordVisible by remember { mutableStateOf(false) }

  val handleBack: () -> Unit = {
    viewModel.resetForm()
    onBack()
  }

  BackHandler(onBack = handleBack)

  val isCreatePermanentStep = uiState.step == AdminLoginStep.CREATE_PERMANENT_ADMIN
  val fieldColors =
    OutlinedTextFieldDefaults.colors(
      focusedContainerColor = VynozaSurfaceDeep,
      unfocusedContainerColor = VynozaSurfaceDeep,
      disabledContainerColor = VynozaSurfaceDeep.copy(alpha = 0.7f),
      focusedBorderColor = VynozaPurplePrimary,
      unfocusedBorderColor = VynozaBorderSubtle,
    )

  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .drawBehind {
          drawRect(
            brush =
              Brush.radialGradient(
                colors =
                  listOf(
                    VynozaPurplePrimary.copy(alpha = 0.22f),
                    VynozaObsidian.copy(alpha = 0f),
                  ),
                center = Offset(size.width * 0.5f, size.height * 0.14f),
                radius = size.maxDimension * 0.65f,
              )
          )
        }
        .statusBarsPadding()
        .navigationBarsPadding()
        .imePadding()
        .testTag("admin_login_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .widthIn(max = 540.dp)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 20.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        IconButton(
          onClick = handleBack,
          modifier = Modifier.testTag("admin_login_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.admin_login_back),
            tint = MaterialTheme.colorScheme.onBackground,
          )
        }
        Text(
          text =
            if (isCreatePermanentStep) {
              stringResource(R.string.admin_setup_title)
            } else {
              stringResource(R.string.admin_login_title)
            },
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onBackground,
        )
      }

      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = VynozaPurplePrimary.copy(alpha = 0.16f),
          border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.45f)),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Outlined.Shield,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(16.dp),
            )
            Text(
              text =
                if (isCreatePermanentStep) {
                  stringResource(R.string.admin_setup_badge)
                } else {
                  stringResource(R.string.admin_login_badge)
                },
              style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
              color = VynozaLavenderSoft,
            )
          }
        }

        Text(
          text =
            if (isCreatePermanentStep) {
              stringResource(R.string.admin_setup_headline)
            } else {
              stringResource(R.string.admin_login_headline)
            },
          style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
          text =
            when {
              isCreatePermanentStep -> stringResource(R.string.admin_setup_subtitle)
              uiState.setupCompleted -> stringResource(R.string.admin_login_subtitle_permanent_only)
              else -> stringResource(R.string.admin_login_subtitle)
            },
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      if (!isCreatePermanentStep && uiState.setupAvailable == true) {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = VynozaPurplePrimary.copy(alpha = 0.12f),
          border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.45f)),
          modifier = Modifier.fillMaxWidth().testTag("admin_login_setup_hint_banner"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Rounded.AdminPanelSettings,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(20.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = stringResource(R.string.admin_login_setup_banner_title),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
              )
              Text(
                text = stringResource(R.string.admin_login_setup_banner_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      }

      if (isCreatePermanentStep) {
        Surface(
          modifier = Modifier.fillMaxWidth().testTag("admin_setup_create_section"),
          shape = RoundedCornerShape(24.dp),
          color = VynozaSurfaceElevated.copy(alpha = 0.96f),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
        ) {
          Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
          ) {
            OutlinedTextField(
              value = uiState.newAdminEmail,
              onValueChange = viewModel::onNewAdminEmailChanged,
              label = { Text(stringResource(R.string.admin_setup_email_label)) },
              singleLine = true,
              enabled = !uiState.isSubmitting,
              leadingIcon = {
                Icon(Icons.Rounded.Email, contentDescription = null, tint = VynozaLavenderSoft)
              },
              keyboardOptions =
                KeyboardOptions(
                  keyboardType = KeyboardType.Email,
                  imeAction = ImeAction.Next,
                ),
              shape = RoundedCornerShape(14.dp),
              colors = fieldColors,
              modifier = Modifier.fillMaxWidth().testTag("admin_setup_new_email_input"),
            )

            OutlinedTextField(
              value = uiState.newAdminPassword,
              onValueChange = viewModel::onNewAdminPasswordChanged,
              label = { Text(stringResource(R.string.admin_setup_password_label)) },
              singleLine = true,
              enabled = !uiState.isSubmitting,
              leadingIcon = {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = VynozaLavenderSoft)
              },
              trailingIcon = {
                IconButton(
                  onClick = { newPasswordVisible = !newPasswordVisible },
                  modifier = Modifier.testTag("admin_setup_new_password_toggle"),
                ) {
                  Icon(
                    imageVector =
                      if (newPasswordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (newPasswordVisible) "Hide password" else "Show password",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              },
              visualTransformation =
                if (newPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
              keyboardOptions =
                KeyboardOptions(
                  keyboardType = KeyboardType.Password,
                  imeAction = ImeAction.Next,
                ),
              shape = RoundedCornerShape(14.dp),
              colors = fieldColors,
              modifier = Modifier.fillMaxWidth().testTag("admin_setup_new_password_input"),
            )

            OutlinedTextField(
              value = uiState.confirmAdminPassword,
              onValueChange = viewModel::onConfirmAdminPasswordChanged,
              label = { Text(stringResource(R.string.admin_setup_confirm_password_label)) },
              singleLine = true,
              enabled = !uiState.isSubmitting,
              leadingIcon = {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = VynozaLavenderSoft)
              },
              trailingIcon = {
                IconButton(
                  onClick = { confirmPasswordVisible = !confirmPasswordVisible },
                  modifier = Modifier.testTag("admin_setup_confirm_password_toggle"),
                ) {
                  Icon(
                    imageVector =
                      if (confirmPasswordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (confirmPasswordVisible) "Hide password" else "Show password",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              },
              visualTransformation =
                if (confirmPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
              keyboardOptions =
                KeyboardOptions(
                  keyboardType = KeyboardType.Password,
                  imeAction = ImeAction.Done,
                ),
              keyboardActions =
                KeyboardActions(
                  onDone = { viewModel.submitPermanentAdminAccount(onAuthorized) },
                ),
              shape = RoundedCornerShape(14.dp),
              colors = fieldColors,
              modifier = Modifier.fillMaxWidth().testTag("admin_setup_confirm_password_input"),
            )

            AdminLoginErrorBanner(uiState = uiState)

            Button(
              onClick = { viewModel.submitPermanentAdminAccount(onAuthorized) },
              enabled = !uiState.isSubmitting,
              shape = RoundedCornerShape(14.dp),
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = VynozaPurplePrimary,
                  contentColor = Color.White,
                ),
              modifier =
                Modifier
                  .fillMaxWidth()
                  .height(52.dp)
                  .testTag("admin_setup_complete_button"),
            ) {
              if (uiState.isSubmitting) {
                Row(
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                  )
                  Text(
                    text = uiState.statusStage ?: stringResource(R.string.admin_setup_submitting_cta),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                  )
                }
              } else {
                Text(
                  text = stringResource(R.string.admin_setup_submit_cta),
                  style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
              }
            }
          }
        }
      } else {
        Surface(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(24.dp),
          color = VynozaSurfaceElevated.copy(alpha = 0.96f),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
        ) {
          Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
          ) {
            OutlinedTextField(
              value = uiState.email,
              onValueChange = viewModel::onEmailChanged,
              label = {
                Text(
                  if (uiState.setupCompleted) {
                    stringResource(R.string.admin_login_email_permanent_label)
                  } else {
                    stringResource(R.string.admin_login_email_label)
                  }
                )
              },
              singleLine = true,
              enabled = !uiState.isSubmitting,
              leadingIcon = {
                Icon(Icons.Rounded.Email, contentDescription = null, tint = VynozaLavenderSoft)
              },
              keyboardOptions =
                KeyboardOptions(
                  keyboardType = KeyboardType.Text,
                  imeAction = ImeAction.Next,
                ),
              shape = RoundedCornerShape(14.dp),
              colors = fieldColors,
              modifier = Modifier.fillMaxWidth().testTag("admin_login_email_input"),
            )

            OutlinedTextField(
              value = uiState.password,
              onValueChange = viewModel::onPasswordChanged,
              label = { Text(stringResource(R.string.admin_login_password_label)) },
              singleLine = true,
              enabled = !uiState.isSubmitting,
              leadingIcon = {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = VynozaLavenderSoft)
              },
              trailingIcon = {
                IconButton(
                  onClick = { passwordVisible = !passwordVisible },
                  modifier = Modifier.testTag("admin_login_password_toggle"),
                ) {
                  Icon(
                    imageVector =
                      if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (passwordVisible) "Hide password" else "Show password",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              },
              visualTransformation =
                if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
              keyboardOptions =
                KeyboardOptions(
                  keyboardType = KeyboardType.Password,
                  imeAction = ImeAction.Done,
                ),
              keyboardActions =
                KeyboardActions(
                  onDone = { viewModel.submitAdminLogin(onAuthorized) },
                ),
              shape = RoundedCornerShape(14.dp),
              colors = fieldColors,
              modifier = Modifier.fillMaxWidth().testTag("admin_login_password_input"),
            )

            AdminLoginErrorBanner(uiState = uiState)

            Button(
              onClick = { viewModel.submitAdminLogin(onAuthorized) },
              enabled = !uiState.isSubmitting,
              shape = RoundedCornerShape(14.dp),
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = VynozaPurplePrimary,
                  contentColor = Color.White,
                ),
              modifier =
                Modifier
                  .fillMaxWidth()
                  .height(52.dp)
                  .testTag("admin_login_submit_button"),
            ) {
              if (uiState.isSubmitting) {
                Row(
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                  )
                  Text(
                    text = uiState.statusStage ?: stringResource(R.string.admin_login_verifying_cta),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                  )
                }
              } else {
                Text(
                  text = stringResource(R.string.admin_login_submit_cta),
                  style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
              }
            }
          }
        }
      }

      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = VynozaSurfaceElevated.copy(alpha = 0.78f),
        border = BorderStroke(1.dp, VynozaBorderSubtle),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(14.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier =
              Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(VynozaPurplePrimary.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Outlined.Shield,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(18.dp),
            )
          }
          Text(
            text =
              if (isCreatePermanentStep) {
                stringResource(R.string.admin_setup_security_note)
              } else {
                stringResource(R.string.admin_login_security_note)
              },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      Spacer(modifier = Modifier.height(12.dp))
    }
  }
}

@Composable
private fun AdminLoginErrorBanner(uiState: AdminLoginUiState) {
  val errorMessage = uiState.errorMessage
  if (errorMessage.isNullOrBlank()) return

  val isInfrastructureError =
    uiState.errorType == AdminLoginErrorType.SERVER_UNAVAILABLE ||
      uiState.errorType == AdminLoginErrorType.NETWORK_ERROR ||
      uiState.errorType == AdminLoginErrorType.SESSION_REQUIRED
  val containerColor =
    if (isInfrastructureError) {
      VynozaWarning.copy(alpha = 0.14f)
    } else {
      VynozaErrorContainer.copy(alpha = 0.85f)
    }
  val borderColor =
    if (isInfrastructureError) {
      VynozaWarning.copy(alpha = 0.55f)
    } else {
      VynozaError.copy(alpha = 0.6f)
    }
  val iconAndTextColor =
    if (isInfrastructureError) {
      VynozaWarning
    } else {
      VynozaError
    }
  val bannerIcon =
    when (uiState.errorType) {
      AdminLoginErrorType.SERVER_UNAVAILABLE,
      AdminLoginErrorType.NETWORK_ERROR -> Icons.Outlined.Info
      AdminLoginErrorType.SESSION_REQUIRED -> Icons.Outlined.Security
      else -> Icons.Outlined.Lock
    }

  Surface(
    shape = RoundedCornerShape(12.dp),
    color = containerColor,
    border = BorderStroke(1.dp, borderColor),
    modifier = Modifier.fillMaxWidth().testTag("admin_login_error_banner"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(12.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = bannerIcon,
        contentDescription = null,
        tint = iconAndTextColor,
        modifier = Modifier.size(18.dp),
      )
      Text(
        text = errorMessage,
        style = MaterialTheme.typography.bodyMedium,
        color = iconAndTextColor,
        modifier = Modifier.weight(1f),
      )
    }
  }
}
