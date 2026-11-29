package com.vynoza.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.BuildConfig
import com.vynoza.app.R
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.update.AppUpdateUiState
import com.vynoza.app.ui.notifications.PushNotificationPreferencesDialog
import com.vynoza.app.ui.profile.EditProfileDialog
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaErrorContainer
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaVioletContainer

private enum class SettingsDialogType {
  NONE,
  ACCOUNT,
  EDIT_PROFILE,
  PRIVACY_SECURITY,
  APP_PREFERENCES,
  PUSH_PREFERENCES,
  DATA_STORAGE,
  HELP_SUPPORT,
  ABOUT,
  LOGOUT,
}

@Composable
fun SettingsScreen(
  profileViewModel: ProfileViewModel,
  settingsViewModel: SettingsViewModel,
  accountEmail: String?,
  onBack: () -> Unit,
  onOpenNotifications: () -> Unit,
  onSignOut: () -> Unit,
  appUpdateState: AppUpdateUiState = AppUpdateUiState.Idle,
  currentAppVersionName: String = BuildConfig.VERSION_NAME,
  currentAppVersionCode: Int = BuildConfig.VERSION_CODE,
  onCheckForUpdates: () -> Unit = {},
  onOpenUpdateDialog: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val profileState by profileViewModel.profileState.collectAsStateWithLifecycle()
  val editStatus by profileViewModel.editStatus.collectAsStateWithLifecycle()
  val preferences by settingsViewModel.preferences.collectAsStateWithLifecycle()
  val storageSummary by settingsViewModel.storageSummary.collectAsStateWithLifecycle()
  val isSendingPasswordReset by settingsViewModel.isSendingPasswordReset.collectAsStateWithLifecycle()
  val accountActionMessage by settingsViewModel.accountActionMessage.collectAsStateWithLifecycle()
  val accountActionIsError by settingsViewModel.accountActionIsError.collectAsStateWithLifecycle()
  val isClearingCache by settingsViewModel.isClearingCache.collectAsStateWithLifecycle()
  val storageActionMessage by settingsViewModel.storageActionMessage.collectAsStateWithLifecycle()

  val currentProfile = (profileState as? UiState.Success)?.data?.profile
  var activeDialog by remember { mutableStateOf(SettingsDialogType.NONE) }
  val preserveUpdatesCache =
    appUpdateState is AppUpdateUiState.Downloading ||
      appUpdateState is AppUpdateUiState.Verifying ||
      appUpdateState is AppUpdateUiState.NeedsInstallPermission ||
      appUpdateState is AppUpdateUiState.ReadyToInstall

  LaunchedEffect(preserveUpdatesCache) {
    settingsViewModel.refreshStorageSummary(context, preserveUpdatesCache = preserveUpdatesCache)
  }

  BackHandler(enabled = activeDialog == SettingsDialogType.NONE, onBack = onBack)

  when (activeDialog) {
    SettingsDialogType.ACCOUNT ->
      AccountSettingsDialog(
        profile = currentProfile,
        accountEmail = accountEmail,
        isSendingPasswordReset = isSendingPasswordReset,
        accountActionMessage = accountActionMessage,
        accountActionIsError = accountActionIsError,
        onSendPasswordReset = settingsViewModel::sendPasswordResetEmail,
        onDismiss = {
          settingsViewModel.clearAccountMessage()
          activeDialog = SettingsDialogType.NONE
        },
      )

    SettingsDialogType.EDIT_PROFILE -> {
      if (currentProfile != null) {
        EditProfileDialog(
          profile = currentProfile,
          editStatus = editStatus,
          onDismiss = {
            profileViewModel.clearEditError()
            activeDialog = SettingsDialogType.NONE
          },
          onSave = { displayName, username, bio ->
            profileViewModel.saveProfile(displayName, username, bio) {
              activeDialog = SettingsDialogType.NONE
            }
          },
        )
      }
    }

    SettingsDialogType.PRIVACY_SECURITY ->
      PrivacySecurityDialog(onDismiss = { activeDialog = SettingsDialogType.NONE })

    SettingsDialogType.APP_PREFERENCES ->
      AppPreferencesDialog(
        preferences = preferences,
        onSetStartFeedMuted = settingsViewModel::setStartFeedMuted,
        onSetAutoCheckUpdates = settingsViewModel::setAutoCheckUpdatesOnLaunch,
        onOpenPushPreferences = { activeDialog = SettingsDialogType.PUSH_PREFERENCES },
        onDismiss = { activeDialog = SettingsDialogType.NONE },
      )

    SettingsDialogType.PUSH_PREFERENCES ->
      PushNotificationPreferencesDialog(
        preferences = preferences,
        onUpdatePreferences = settingsViewModel::updatePushNotificationPreferences,
        onDismiss = { activeDialog = SettingsDialogType.NONE },
      )

    SettingsDialogType.DATA_STORAGE ->
      DataStorageDialog(
        summary = storageSummary,
        isClearingCache = isClearingCache,
        statusMessage = storageActionMessage,
        onClearCache = {
          settingsViewModel.clearTemporaryCache(context, preserveUpdatesCache = preserveUpdatesCache)
        },
        onClearRecentMusic = settingsViewModel::clearRecentlyPlayedMusic,
        onDismiss = {
          settingsViewModel.clearStorageMessage()
          activeDialog = SettingsDialogType.NONE
        },
      )

    SettingsDialogType.HELP_SUPPORT ->
      HelpSupportDialog(
        versionName = currentAppVersionName,
        versionCode = currentAppVersionCode,
        onDismiss = { activeDialog = SettingsDialogType.NONE },
      )

    SettingsDialogType.ABOUT ->
      AboutVynozaDialog(
        versionName = currentAppVersionName,
        versionCode = currentAppVersionCode,
        onDismiss = { activeDialog = SettingsDialogType.NONE },
      )

    SettingsDialogType.LOGOUT ->
      LogoutConfirmationDialog(
        onConfirm = {
          activeDialog = SettingsDialogType.NONE
          onSignOut()
        },
        onDismiss = { activeDialog = SettingsDialogType.NONE },
      )

    SettingsDialogType.NONE -> Unit
  }

  val updateSubtitle =
    when (appUpdateState) {
      is AppUpdateUiState.UpdateAvailable ->
        "Update available: ${appUpdateState.release.formattedVersionLabel}"
      AppUpdateUiState.Checking -> stringResource(R.string.update_checking)
      is AppUpdateUiState.Downloading -> "Downloading update..."
      is AppUpdateUiState.Verifying -> stringResource(R.string.update_verifying)
      AppUpdateUiState.Idle -> "Installed: v$currentAppVersionName (Build $currentAppVersionCode)"
      is AppUpdateUiState.UpToDate ->
        appUpdateState.statusMessage
          ?: "Up to date • v${appUpdateState.currentVersionName} (Build ${appUpdateState.currentVersionCode})"
      is AppUpdateUiState.ReadyToInstall -> stringResource(R.string.update_ready_to_install)
      is AppUpdateUiState.NeedsInstallPermission -> stringResource(R.string.update_permission_title)
      is AppUpdateUiState.Error -> appUpdateState.message
    }

  val updateStatusHighlight =
    appUpdateState is AppUpdateUiState.UpdateAvailable ||
      appUpdateState is AppUpdateUiState.ReadyToInstall

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp)
        .testTag("settings_screen"),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .widthIn(max = 640.dp)
          .padding(top = 8.dp, bottom = 8.dp)
          .testTag("settings_top_bar"),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      IconButton(
        onClick = onBack,
        modifier = Modifier.size(48.dp).testTag("settings_back_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.settings_back),
          tint = MaterialTheme.colorScheme.onBackground,
        )
      }
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.settings_title),
          style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onBackground,
        )
        currentProfile?.username?.takeIf { it.isNotBlank() }?.let { handle ->
          Text(
            text = "@$handle",
            style = MaterialTheme.typography.labelMedium,
            color = VynozaLavenderSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }

    LazyColumn(
      modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).testTag("settings_list"),
      contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      item {
        SettingsGroupHeader(stringResource(R.string.settings_group_account_profile))
      }
      item {
        SettingsRowCard(
          icon = Icons.Rounded.Person,
          title = stringResource(R.string.settings_account_title),
          subtitle =
            accountEmail?.takeIf { it.isNotBlank() }
              ?: stringResource(R.string.settings_account_subtitle),
          onClick = { activeDialog = SettingsDialogType.ACCOUNT },
          testTag = "settings_item_account",
        )
      }
      item {
        SettingsRowCard(
          icon = Icons.Rounded.Edit,
          title = stringResource(R.string.settings_edit_profile_title),
          subtitle = stringResource(R.string.settings_edit_profile_subtitle),
          enabled = currentProfile != null,
          onClick = { activeDialog = SettingsDialogType.EDIT_PROFILE },
          testTag = "settings_item_edit_profile",
        )
      }
      item {
        SettingsRowCard(
          icon = Icons.Rounded.Security,
          title = stringResource(R.string.settings_privacy_title),
          subtitle = stringResource(R.string.settings_privacy_subtitle),
          onClick = { activeDialog = SettingsDialogType.PRIVACY_SECURITY },
          testTag = "settings_item_privacy_security",
        )
      }

      item {
        Spacer(modifier = Modifier.height(4.dp))
        SettingsGroupHeader(stringResource(R.string.settings_group_activity_app))
      }
      item {
        SettingsRowCard(
          icon = Icons.Rounded.Notifications,
          title = stringResource(R.string.settings_notifications_title),
          subtitle = stringResource(R.string.settings_notifications_subtitle),
          onClick = onOpenNotifications,
          testTag = "settings_item_notifications",
        )
      }
      item {
        SettingsRowCard(
          icon = Icons.Rounded.Tune,
          title = stringResource(R.string.settings_preferences_title),
          subtitle = stringResource(R.string.settings_preferences_subtitle),
          onClick = { activeDialog = SettingsDialogType.APP_PREFERENCES },
          testTag = "settings_item_app_preferences",
        )
      }
      item {
        SettingsRowCard(
          icon = Icons.Rounded.Storage,
          title = stringResource(R.string.settings_data_storage_title),
          subtitle =
            "${SettingsViewModel.formatStorageBytes(storageSummary.cacheBytes)} cache • ${storageSummary.draftsCount} drafts",
          onClick = {
            settingsViewModel.refreshStorageSummary(context, preserveUpdatesCache = preserveUpdatesCache)
            activeDialog = SettingsDialogType.DATA_STORAGE
          },
          testTag = "settings_item_data_storage",
        )
      }

      item {
        Spacer(modifier = Modifier.height(4.dp))
        SettingsGroupHeader(stringResource(R.string.settings_group_updates_info))
      }
      item {
        SettingsRowCard(
          icon = Icons.Rounded.SystemUpdate,
          title = stringResource(R.string.settings_check_updates_title),
          subtitle = updateSubtitle,
          accentColor = if (updateStatusHighlight) VynozaSuccess else VynozaLavenderSoft,
          onClick = {
            when (appUpdateState) {
              is AppUpdateUiState.UpdateAvailable,
              is AppUpdateUiState.Downloading,
              is AppUpdateUiState.Verifying,
              is AppUpdateUiState.NeedsInstallPermission,
              is AppUpdateUiState.ReadyToInstall -> onOpenUpdateDialog()
              else -> onCheckForUpdates()
            }
          },
          testTag = "settings_item_check_updates",
        )
      }
      item {
        SettingsRowCard(
          icon = Icons.AutoMirrored.Rounded.HelpOutline,
          title = stringResource(R.string.settings_help_support_title),
          subtitle = stringResource(R.string.settings_help_support_subtitle),
          onClick = { activeDialog = SettingsDialogType.HELP_SUPPORT },
          testTag = "settings_item_help_support",
        )
      }
      item {
        SettingsRowCard(
          icon = Icons.Rounded.Info,
          title = stringResource(R.string.settings_about_title),
          subtitle = "v$currentAppVersionName (Build $currentAppVersionCode) • ${BuildConfig.APPLICATION_ID}",
          onClick = { activeDialog = SettingsDialogType.ABOUT },
          testTag = "settings_item_about",
        )
      }

      item {
        Spacer(modifier = Modifier.height(8.dp))
        SettingsRowCard(
          icon = Icons.AutoMirrored.Rounded.Logout,
          title = stringResource(R.string.settings_logout_title),
          subtitle = stringResource(R.string.settings_logout_subtitle),
          containerColor = VynozaErrorContainer.copy(alpha = 0.55f),
          borderColor = VynozaError.copy(alpha = 0.45f),
          iconContainerColor = VynozaError.copy(alpha = 0.2f),
          accentColor = VynozaError,
          titleColor = VynozaError,
          onClick = { activeDialog = SettingsDialogType.LOGOUT },
          testTag = "settings_item_logout",
        )
      }
    }
  }
}

@Composable
private fun SettingsGroupHeader(title: String) {
  Text(
    text = title.uppercase(),
    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
    color = VynozaLavenderSoft,
    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
  )
}

@Composable
private fun SettingsRowCard(
  icon: ImageVector,
  title: String,
  subtitle: String,
  onClick: () -> Unit,
  testTag: String,
  enabled: Boolean = true,
  containerColor: Color = VynozaSurfaceElevated,
  borderColor: Color = VynozaBorderSubtle,
  iconContainerColor: Color = VynozaVioletContainer,
  accentColor: Color = VynozaLavenderSoft,
  titleColor: Color = MaterialTheme.colorScheme.onSurface,
) {
  Surface(
    onClick = onClick,
    enabled = enabled,
    shape = RoundedCornerShape(18.dp),
    color = if (enabled) containerColor else VynozaSurfaceDeep,
    border = BorderStroke(1.dp, borderColor),
    modifier = Modifier.fillMaxWidth().testTag(testTag),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
      horizontalArrangement = Arrangement.spacedBy(14.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier =
          Modifier
            .size(44.dp)
            .background(iconContainerColor, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = accentColor,
          modifier = Modifier.size(22.dp),
        )
      }

      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
          color = if (enabled) titleColor else MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }

      Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(20.dp),
      )
    }
  }
}
