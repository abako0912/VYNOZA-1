package com.vynoza.app.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material.icons.automirrored.outlined.ContactSupport
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SwitchAccount
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.BuildConfig
import com.vynoza.app.R
import com.vynoza.app.core.model.MessagePrivacy
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.update.AppUpdateUiState
import com.vynoza.app.push.VynozaNotificationDisplayHelper
import com.vynoza.app.ui.auth.InterestSelectionScreen
import com.vynoza.app.ui.components.launchProfileShareSheet
import com.vynoza.app.ui.notifications.PushNotificationPreferencesDialog
import com.vynoza.app.ui.profile.EditProfileDialog
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer

private enum class SettingsDialogType {
  NONE,
  ACCOUNT,
  EDIT_PROFILE,
  PRIVACY_SECURITY,
  PRIVACY_VISIBILITY,
  APP_PREFERENCES,
  PUSH_PREFERENCES,
  DATA_STORAGE,
  HELP_SUPPORT,
  REPORT_PROBLEM,
  CONTACT_US,
  LEGAL,
  ABOUT,
  SWITCH_ACCOUNT,
  LOGOUT,
}

private enum class SettingsSubScreen {
  NONE,
  MANAGE_POSTS,
  BLOCKED_ACCOUNTS,
  MANAGE_DEVICES,
  SECURITY_ALERTS,
  INTERESTS,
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
  openSecurityAlertsOnLaunch: Boolean = false,
  onSecurityAlertsLaunchConsumed: () -> Unit = {},
  onOpenMusicManager: () -> Unit = {},
  onOpenAdminLogin: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val view = LocalView.current
  val profileState by profileViewModel.profileState.collectAsStateWithLifecycle()
  val editStatus by profileViewModel.editStatus.collectAsStateWithLifecycle()
  val preferences by settingsViewModel.preferences.collectAsStateWithLifecycle()
  val storageSummary by settingsViewModel.storageSummary.collectAsStateWithLifecycle()
  val isSendingPasswordReset by settingsViewModel.isSendingPasswordReset.collectAsStateWithLifecycle()
  val isBusyAccountAction by settingsViewModel.isAccountActionBusy.collectAsStateWithLifecycle()
  val accountActionMessage by settingsViewModel.accountActionMessage.collectAsStateWithLifecycle()
  val accountActionIsError by settingsViewModel.accountActionIsError.collectAsStateWithLifecycle()
  val privateAccount by settingsViewModel.privateAccount.collectAsStateWithLifecycle()
  val settingsProfile by settingsViewModel.publicProfile.collectAsStateWithLifecycle()
  val liveAccountEmail by settingsViewModel.liveAccountEmail.collectAsStateWithLifecycle()
  val liveAccountPhone by settingsViewModel.liveAccountPhone.collectAsStateWithLifecycle()
  val phoneVerificationState by settingsViewModel.phoneVerificationState.collectAsStateWithLifecycle()
  val ownVideos by settingsViewModel.ownVideos.collectAsStateWithLifecycle()
  val isPostActionBusy by settingsViewModel.isPostActionBusy.collectAsStateWithLifecycle()
  val postActionMessage by settingsViewModel.postActionMessage.collectAsStateWithLifecycle()
  val postActionIsError by settingsViewModel.postActionIsError.collectAsStateWithLifecycle()
  val blockedUsers by settingsViewModel.blockedUsers.collectAsStateWithLifecycle()
  val isPrivacyBusy by settingsViewModel.isPrivacyBusy.collectAsStateWithLifecycle()
  val privacyActionMessage by settingsViewModel.privacyActionMessage.collectAsStateWithLifecycle()
  val deviceSessions by settingsViewModel.deviceSessions.collectAsStateWithLifecycle()
  val currentInstallationId by settingsViewModel.currentInstallationId.collectAsStateWithLifecycle()
  val isDeviceBusy by settingsViewModel.isDeviceBusy.collectAsStateWithLifecycle()
  val deviceActionMessage by settingsViewModel.deviceActionMessage.collectAsStateWithLifecycle()
  val securityAlerts by settingsViewModel.securityAlerts.collectAsStateWithLifecycle()
  val isClearingCache by settingsViewModel.isClearingCache.collectAsStateWithLifecycle()
  val storageActionMessage by settingsViewModel.storageActionMessage.collectAsStateWithLifecycle()
  val isLibraryAdmin by settingsViewModel.isLibraryAdmin.collectAsStateWithLifecycle()
  val isInterestsBusy by settingsViewModel.isInterestsBusy.collectAsStateWithLifecycle()
  val interestsErrorMessage by settingsViewModel.interestsErrorMessage.collectAsStateWithLifecycle()

  val currentProfile = (profileState as? UiState.Success)?.data?.profile ?: settingsProfile
  val resolvedEmail = liveAccountEmail?.takeIf { it.isNotBlank() } ?: accountEmail
  var activeDialog by remember { mutableStateOf(SettingsDialogType.NONE) }
  var activeSubScreen by remember { mutableStateOf(SettingsSubScreen.NONE) }
  var systemActionFeedback by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(openSecurityAlertsOnLaunch) {
    if (openSecurityAlertsOnLaunch) {
      activeSubScreen = SettingsSubScreen.SECURITY_ALERTS
      onSecurityAlertsLaunchConsumed()
    }
  }

  val preserveUpdatesCache =
    appUpdateState is AppUpdateUiState.Downloading ||
      appUpdateState is AppUpdateUiState.Verifying ||
      appUpdateState is AppUpdateUiState.NeedsInstallPermission ||
      appUpdateState is AppUpdateUiState.ReadyToInstall

  LaunchedEffect(preserveUpdatesCache) {
    settingsViewModel.refreshStorageSummary(context, preserveUpdatesCache = preserveUpdatesCache)
  }

  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner, settingsViewModel) {
    val observer =
      LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
          settingsViewModel.refreshLibraryAdminStatus()
        }
      }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  DisposableEffect(view, context) {
    val window = context.findHostActivity()?.window
    val controller = window?.let { WindowCompat.getInsetsController(it, view) }
    val prevLightStatus = controller?.isAppearanceLightStatusBars
    val prevLightNav = controller?.isAppearanceLightNavigationBars
    runCatching {
      controller?.isAppearanceLightStatusBars = false
      controller?.isAppearanceLightNavigationBars = false
    }
    onDispose {
      runCatching {
        if (prevLightStatus != null) controller.isAppearanceLightStatusBars = prevLightStatus
        if (prevLightNav != null) controller.isAppearanceLightNavigationBars = prevLightNav
      }
    }
  }

  when (activeSubScreen) {
    SettingsSubScreen.MANAGE_POSTS -> {
      ManagePostsScreen(
        videos = ownVideos,
        isBusy = isPostActionBusy,
        statusMessage = postActionMessage,
        isError = postActionIsError,
        onUpdatePost = { videoId, caption, visibility, onDone ->
          settingsViewModel.updatePost(videoId, caption, visibility, onDone)
        },
        onDeletePost = { videoId, onDone ->
          settingsViewModel.deletePost(videoId, onDone)
        },
        onClearMessage = settingsViewModel::clearPostMessage,
        onBack = { activeSubScreen = SettingsSubScreen.NONE },
      )
      return
    }

    SettingsSubScreen.BLOCKED_ACCOUNTS -> {
      BlockedAccountsScreen(
        blockedUsers = blockedUsers,
        isBusy = isPrivacyBusy,
        statusMessage = privacyActionMessage,
        onUnblock = settingsViewModel::unblockUser,
        onClearMessage = settingsViewModel::clearPrivacyMessage,
        onBack = { activeSubScreen = SettingsSubScreen.NONE },
      )
      return
    }

    SettingsSubScreen.MANAGE_DEVICES -> {
      ManageDevicesScreen(
        sessions = deviceSessions,
        currentInstallationId = currentInstallationId,
        isBusy = isDeviceBusy,
        statusMessage = deviceActionMessage,
        onRevokeSession = settingsViewModel::revokeDeviceSession,
        onClearMessage = settingsViewModel::clearDeviceMessage,
        onBack = { activeSubScreen = SettingsSubScreen.NONE },
      )
      return
    }

    SettingsSubScreen.SECURITY_ALERTS -> {
      SecurityAlertsScreen(
        alerts = securityAlerts,
        onOpenManageDevices = { activeSubScreen = SettingsSubScreen.MANAGE_DEVICES },
        onBack = { activeSubScreen = SettingsSubScreen.NONE },
      )
      return
    }

    SettingsSubScreen.INTERESTS -> {
      InterestSelectionScreen(
        initialSelectedInterests = preferences.selectedInterests,
        isEditMode = true,
        isSaving = isInterestsBusy,
        errorMessage = interestsErrorMessage,
        onComplete = { chosen ->
          settingsViewModel.saveInterests(chosen) {
            activeSubScreen = SettingsSubScreen.NONE
          }
        },
        onBack = {
          settingsViewModel.clearInterestsError()
          activeSubScreen = SettingsSubScreen.NONE
        },
      )
      return
    }

    SettingsSubScreen.NONE -> Unit
  }

  BackHandler(enabled = activeDialog == SettingsDialogType.NONE, onBack = onBack)

  when (activeDialog) {
    SettingsDialogType.ACCOUNT ->
      AccountSettingsDialog(
        profile = currentProfile,
        privateAccount = privateAccount,
        accountEmail = resolvedEmail,
        accountPhone = liveAccountPhone,
        isSendingPasswordReset = isSendingPasswordReset,
        isBusyAccountAction = isBusyAccountAction,
        accountActionMessage = accountActionMessage,
        accountActionIsError = accountActionIsError,
        phoneVerificationState = phoneVerificationState,
        onSendPasswordReset = settingsViewModel::sendPasswordResetEmail,
        onRequestEmailChange = settingsViewModel::requestEmailChangeVerification,
        onRefreshEmailVerification = settingsViewModel::refreshAfterEmailVerification,
        onChangePassword = settingsViewModel::changePassword,
        onUploadAvatar = settingsViewModel::uploadAndSaveAvatar,
        onRemoveAvatar = { onDone -> settingsViewModel.removeAvatar(context, onDone) },
        onUpdateDob = settingsViewModel::updateDateOfBirth,
        onStartPhoneOtp = settingsViewModel::startPhoneVerification,
        onSubmitPhoneOtp = settingsViewModel::submitPhoneOtpCode,
        onResetPhoneOtp = settingsViewModel::resetPhoneVerificationState,
        onClearMessage = settingsViewModel::clearAccountMessage,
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
          onCheckAvailability = profileViewModel::checkUsernameAvailability,
        )
      }
    }

    SettingsDialogType.PRIVACY_SECURITY ->
      PrivacySecurityDialog(onDismiss = { activeDialog = SettingsDialogType.NONE })

    SettingsDialogType.PRIVACY_VISIBILITY ->
      PrivacyVisibilityDialog(
        privateAccount = currentProfile?.privateAccount ?: false,
        showFollowersList = currentProfile?.showFollowersList ?: true,
        showFollowingList = currentProfile?.showFollowingList ?: true,
        messagePrivacy = MessagePrivacy.fromWire(currentProfile?.messagePrivacy),
        allowVideoDownloads = currentProfile?.allowVideoDownloads ?: true,
        blockedCount = blockedUsers.size,
        isBusy = isPrivacyBusy,
        statusMessage = privacyActionMessage,
        onTogglePrivateAccount = settingsViewModel::setPrivateAccount,
        onToggleShowFollowersList = settingsViewModel::setShowFollowersList,
        onToggleShowFollowingList = settingsViewModel::setShowFollowingList,
        onSelectMessagePrivacy = settingsViewModel::setMessagePrivacy,
        onToggleAllowVideoDownloads = settingsViewModel::setAllowVideoDownloads,
        onOpenBlockedAccounts = { activeSubScreen = SettingsSubScreen.BLOCKED_ACCOUNTS },
        onDismiss = {
          settingsViewModel.clearPrivacyMessage()
          activeDialog = SettingsDialogType.NONE
        },
      )

    SettingsDialogType.APP_PREFERENCES ->
      AppPreferencesDialog(
        preferences = preferences,
        onSetStartFeedMuted = settingsViewModel::setStartFeedMuted,
        onSetAutoCheckUpdates = settingsViewModel::setAutoCheckUpdatesOnLaunch,
        onSetVideoDownloadEnabled = settingsViewModel::setVideoDownloadEnabled,
        onOpenPushPreferences = { activeDialog = SettingsDialogType.PUSH_PREFERENCES },
        onDismiss = { activeDialog = SettingsDialogType.NONE },
      )

    SettingsDialogType.PUSH_PREFERENCES ->
      PushNotificationPreferencesDialog(
        preferences = preferences,
        onUpdatePreferences = settingsViewModel::updatePushNotificationPreferences,
        onUpdateExpandedPreferences = settingsViewModel::updateExpandedPushNotificationPreferences,
        onUpdateMessagesPreference = settingsViewModel::setMessagesPushNotificationPreference,
        onDismiss = { activeDialog = SettingsDialogType.NONE },
      )

    SettingsDialogType.DATA_STORAGE ->
      DataStorageDialog(
        summary = storageSummary,
        isClearingCache = isClearingCache,
        statusMessage = storageActionMessage,
        cacheLimitMb = preferences.videoCacheLimitMb,
        onSelectCacheLimitMb = { limitMb ->
          settingsViewModel.setVideoCacheLimitMb(context, limitMb)
        },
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

    SettingsDialogType.REPORT_PROBLEM ->
      ReportProblemDialog(
        versionName = currentAppVersionName,
        versionCode = currentAppVersionCode,
        onDismiss = { activeDialog = SettingsDialogType.NONE },
      )

    SettingsDialogType.CONTACT_US ->
      ContactUsDialog(onDismiss = { activeDialog = SettingsDialogType.NONE })

    SettingsDialogType.LEGAL ->
      LegalDocumentsDialog(onDismiss = { activeDialog = SettingsDialogType.NONE })

    SettingsDialogType.ABOUT ->
      AboutVynozaDialog(
        versionName = currentAppVersionName,
        versionCode = currentAppVersionCode,
        onDismiss = { activeDialog = SettingsDialogType.NONE },
      )

    SettingsDialogType.SWITCH_ACCOUNT ->
      SwitchAccountDialog(
        savedAccounts = preferences.savedAccounts,
        currentUserId = currentProfile?.userId,
        onSelectSavedAccount = { saved ->
          activeDialog = SettingsDialogType.NONE
          settingsViewModel.prepareSwitchAccount(saved.email, onSignOut)
        },
        onRemoveSavedAccount = settingsViewModel::removeSavedAccount,
        onSignInWithAnotherAccount = {
          activeDialog = SettingsDialogType.NONE
          settingsViewModel.prepareSwitchAccount(null, onSignOut)
        },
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

  val settingsLaunchErrorText = stringResource(R.string.settings_open_android_settings_error)

  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .drawBehind {
          drawRect(
            brush = Brush.radialGradient(
              colors = listOf(
                VynozaPurplePrimary.copy(alpha = 0.16f),
                VynozaObsidian.copy(alpha = 0f),
              ),
              center = Offset(size.width * 0.5f, 0f),
              radius = size.maxDimension * 0.65f,
            )
          )
        }
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("settings_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier.fillMaxSize().widthIn(max = 600.dp),
    ) {
      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag("settings_top_bar"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.size(48.dp).testTag("settings_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_back),
            tint = VynozaTextPrimary,
          )
        }
        Text(
          text = stringResource(R.string.settings_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = VynozaTextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f).padding(start = 4.dp, end = 6.dp),
        )
        AdminHeaderEntranceButton(
          onClick = {
            settingsViewModel.onAdminEntranceTap(onOpenAdminLogin = onOpenAdminLogin)
          },
        )
      }

      if (!systemActionFeedback.isNullOrBlank()) {
        Text(
          text = systemActionFeedback!!,
          style = MaterialTheme.typography.bodySmall,
          color = VynozaLavenderSoft,
          modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
      }

      LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("settings_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        // 1. Activity
        item(key = "section_activity") {
          SettingsSectionHeading(stringResource(R.string.settings_group_activity))
          SettingsMenuGroup {
            SettingsMenuRow(
              icon = Icons.Outlined.VideoLibrary,
              title = stringResource(R.string.settings_manage_posts_title),
              trailingText = ownVideos.size.takeIf { it > 0 }?.toString(),
              onClick = { activeSubScreen = SettingsSubScreen.MANAGE_POSTS },
              testTag = "settings_item_manage_posts",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.Notifications,
              title = stringResource(R.string.settings_notifications_title),
              onClick = onOpenNotifications,
              testTag = "settings_item_notifications",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.NotificationsActive,
              title = stringResource(R.string.settings_push_alerts_title),
              trailingText =
                if (preferences.pushEnabled) {
                  stringResource(R.string.settings_push_alerts_on)
                } else {
                  stringResource(R.string.settings_push_alerts_off)
                },
              onClick = { activeDialog = SettingsDialogType.PUSH_PREFERENCES },
              testTag = "settings_item_push_alerts",
            )
          }
        }

        // 2. Account
        item(key = "section_account") {
          SettingsSectionHeading(stringResource(R.string.settings_group_account))
          SettingsMenuGroup {
            SettingsMenuRow(
              icon = Icons.Outlined.Person,
              title = stringResource(R.string.settings_account_title),
              trailingText = resolvedEmail?.takeIf { it.isNotBlank() },
              onClick = { activeDialog = SettingsDialogType.ACCOUNT },
              testTag = "settings_item_account",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.Edit,
              title = stringResource(R.string.settings_edit_profile_title),
              enabled = currentProfile != null,
              onClick = { activeDialog = SettingsDialogType.EDIT_PROFILE },
              testTag = "settings_item_edit_profile",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.Share,
              title = stringResource(R.string.settings_share_profile_title),
              enabled = currentProfile != null,
              onClick = {
                currentProfile?.let { profile ->
                  launchProfileShareSheet(context, profile)
                }
              },
              testTag = "settings_item_share_profile",
            )
          }
        }

        // 3. Security & Permissions (individual LazyColumn items so tall groups remain cleanly scrollable)
        item(key = "section_security_permissions_heading") {
          SettingsSectionHeading(stringResource(R.string.settings_group_security_permissions))
        }
        item(key = "settings_item_privacy_security") {
          SettingsMenuGroupRow(isFirst = true, isLast = false, showTopDivider = false) {
            SettingsMenuRow(
              icon = Icons.Outlined.Security,
              title = stringResource(R.string.settings_privacy_title),
              onClick = { activeDialog = SettingsDialogType.PRIVACY_SECURITY },
              testTag = "settings_item_privacy_security",
            )
          }
        }
        item(key = "settings_item_privacy_visibility") {
          SettingsMenuGroupRow(isFirst = false, isLast = false, showTopDivider = true) {
            SettingsMenuRow(
              icon = Icons.Outlined.Visibility,
              title = stringResource(R.string.settings_visibility_privacy_title),
              trailingText = if (currentProfile?.privateAccount == true) "Private" else "Public",
              onClick = { activeDialog = SettingsDialogType.PRIVACY_VISIBILITY },
              testTag = "settings_item_privacy_visibility",
            )
          }
        }
        item(key = "settings_item_allow_video_downloads") {
          SettingsMenuGroupRow(isFirst = false, isLast = false, showTopDivider = true) {
            SettingsMenuRow(
              icon = Icons.Outlined.Download,
              title = stringResource(R.string.privacy_allow_downloads_title),
              subtitle = stringResource(R.string.privacy_allow_downloads_subtitle),
              enabled = !isPrivacyBusy && currentProfile != null,
              trailingText =
                if (currentProfile?.allowVideoDownloads != false) {
                  stringResource(R.string.settings_video_download_on)
                } else {
                  stringResource(R.string.settings_video_download_off)
                },
              onClick = {
                val current = currentProfile?.allowVideoDownloads ?: true
                settingsViewModel.setAllowVideoDownloads(!current)
              },
              testTag = "settings_item_allow_video_downloads",
            )
          }
        }
        item(key = "settings_item_blocked_accounts") {
          SettingsMenuGroupRow(isFirst = false, isLast = false, showTopDivider = true) {
            SettingsMenuRow(
              icon = Icons.Outlined.Block,
              title = stringResource(R.string.settings_blocked_accounts_title),
              trailingText = blockedUsers.size.takeIf { it > 0 }?.toString(),
              onClick = { activeSubScreen = SettingsSubScreen.BLOCKED_ACCOUNTS },
              testTag = "settings_item_blocked_accounts",
            )
          }
        }
        item(key = "settings_item_manage_devices") {
          SettingsMenuGroupRow(isFirst = false, isLast = false, showTopDivider = true) {
            SettingsMenuRow(
              icon = Icons.Outlined.Devices,
              title = stringResource(R.string.settings_manage_devices_title),
              trailingText = deviceSessions.count { !it.revoked }.takeIf { it > 0 }?.toString(),
              onClick = { activeSubScreen = SettingsSubScreen.MANAGE_DEVICES },
              testTag = "settings_item_manage_devices",
            )
          }
        }
        item(key = "settings_item_security_alerts") {
          SettingsMenuGroupRow(isFirst = false, isLast = false, showTopDivider = true) {
            SettingsMenuRow(
              icon = Icons.Outlined.Shield,
              title = stringResource(R.string.settings_security_alerts_title),
              trailingText = securityAlerts.size.takeIf { it > 0 }?.toString() ?: "On",
              onClick = { activeSubScreen = SettingsSubScreen.SECURITY_ALERTS },
              testTag = "settings_item_security_alerts",
            )
          }
        }
        item(key = "settings_item_app_permissions") {
          val isLastSecurityRow = Build.VERSION.SDK_INT < Build.VERSION_CODES.O
          SettingsMenuGroupRow(isFirst = false, isLast = isLastSecurityRow, showTopDivider = true) {
            SettingsMenuRow(
              icon = Icons.Outlined.Lock,
              title = stringResource(R.string.settings_app_permissions_title),
              onClick = {
                systemActionFeedback = null
                val intent =
                  Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                  }
                val opened = runCatching { context.startActivity(intent) }.isSuccess
                if (!opened) {
                  systemActionFeedback = settingsLaunchErrorText
                  activeDialog = SettingsDialogType.PRIVACY_SECURITY
                }
              },
              testTag = "settings_item_app_permissions",
            )
          }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          item(key = "settings_item_install_sources") {
            SettingsMenuGroupRow(isFirst = false, isLast = true, showTopDivider = true) {
              SettingsMenuRow(
                icon = Icons.Outlined.VerifiedUser,
                title = stringResource(R.string.settings_install_sources_title),
                onClick = {
                  systemActionFeedback = null
                  val intent =
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                      data = Uri.parse("package:${context.packageName}")
                      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                  val opened = runCatching { context.startActivity(intent) }.isSuccess
                  if (!opened) {
                    systemActionFeedback = settingsLaunchErrorText
                    activeDialog = SettingsDialogType.PRIVACY_SECURITY
                  }
                },
                testTag = "settings_item_install_sources",
              )
            }
          }
        }

        // 4. Content & Display
        item(key = "section_content_display") {
          SettingsSectionHeading(stringResource(R.string.settings_group_content_display))
          SettingsMenuGroup {
            SettingsMenuRow(
              icon = Icons.Outlined.Tune,
              title = stringResource(R.string.settings_preferences_title),
              onClick = { activeDialog = SettingsDialogType.APP_PREFERENCES },
              testTag = "settings_item_app_preferences",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.AutoAwesome,
              title = stringResource(R.string.settings_interests_title),
              subtitle = stringResource(R.string.settings_interests_subtitle),
              trailingText =
                if (preferences.selectedInterests.isNotEmpty()) {
                  stringResource(R.string.onboarding_selected_count, preferences.selectedInterests.size)
                } else {
                  stringResource(R.string.settings_interests_none)
                },
              onClick = {
                settingsViewModel.clearInterestsError()
                settingsViewModel.refreshInterestsFromAccount()
                activeSubScreen = SettingsSubScreen.INTERESTS
              },
              testTag = "settings_item_interests",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.Download,
              title = stringResource(R.string.settings_video_download_title),
              subtitle = stringResource(R.string.settings_video_download_subtitle),
              trailingText =
                if (preferences.videoDownloadEnabled) {
                  stringResource(R.string.settings_video_download_on)
                } else {
                  stringResource(R.string.settings_video_download_off)
                },
              onClick = {
                settingsViewModel.setVideoDownloadEnabled(!preferences.videoDownloadEnabled)
              },
              testTag = "settings_item_video_download",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.NotificationsNone,
              title = stringResource(R.string.settings_system_notifications_title),
              onClick = {
                systemActionFeedback = null
                val opened = VynozaNotificationDisplayHelper.openAppNotificationSettings(context)
                if (!opened) {
                  systemActionFeedback = settingsLaunchErrorText
                  activeDialog = SettingsDialogType.PUSH_PREFERENCES
                }
              },
              testTag = "settings_item_system_notifications",
            )
            if (isLibraryAdmin) {
              SettingsRowDivider()
              SettingsMenuRow(
                icon = Icons.Outlined.LibraryMusic,
                title = stringResource(R.string.admin_music_title),
                subtitle = stringResource(R.string.settings_music_manager_subtitle),
                onClick = onOpenMusicManager,
                testTag = "settings_item_music_manager",
              )
            }
          }
        }

        // 5. Cache & Cellular
        item(key = "section_cache_cellular") {
          SettingsSectionHeading(stringResource(R.string.settings_group_cache_cellular))
          SettingsMenuGroup {
            SettingsMenuRow(
              icon = Icons.Outlined.DeleteOutline,
              title = stringResource(R.string.settings_data_storage_title),
              trailingText = SettingsViewModel.formatStorageBytes(storageSummary.cacheBytes),
              onClick = {
                settingsViewModel.refreshStorageSummary(context, preserveUpdatesCache = preserveUpdatesCache)
                activeDialog = SettingsDialogType.DATA_STORAGE
              },
              testTag = "settings_item_data_storage",
            )
          }
        }

        // 6. Support & About
        item(key = "section_support_about") {
          SettingsSectionHeading(stringResource(R.string.settings_group_support_about))
          SettingsMenuGroup {
            SettingsMenuRow(
              icon = Icons.Outlined.SystemUpdate,
              title = stringResource(R.string.settings_check_updates_title),
              subtitle = updateSubtitle,
              subtitleColor =
                if (updateStatusHighlight) VynozaSuccess else VynozaTextSecondary,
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
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.AutoMirrored.Outlined.HelpOutline,
              title = stringResource(R.string.settings_help_support_title),
              onClick = { activeDialog = SettingsDialogType.HELP_SUPPORT },
              testTag = "settings_item_help_support",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.BugReport,
              title = stringResource(R.string.settings_report_problem_title),
              onClick = { activeDialog = SettingsDialogType.REPORT_PROBLEM },
              testTag = "settings_item_report_problem",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.AutoMirrored.Outlined.ContactSupport,
              title = stringResource(R.string.settings_contact_us_title),
              onClick = { activeDialog = SettingsDialogType.CONTACT_US },
              testTag = "settings_item_contact_us",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.Gavel,
              title = stringResource(R.string.settings_legal_title),
              onClick = { activeDialog = SettingsDialogType.LEGAL },
              testTag = "settings_item_legal",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.Outlined.Info,
              title = stringResource(R.string.settings_about_title),
              trailingText = "v$currentAppVersionName",
              onClick = { activeDialog = SettingsDialogType.ABOUT },
              testTag = "settings_item_about",
            )
          }
        }

        // 7. Login
        item(key = "section_login") {
          SettingsSectionHeading(stringResource(R.string.settings_group_login))
          SettingsMenuGroup {
            SettingsMenuRow(
              icon = Icons.Outlined.SwitchAccount,
              title = stringResource(R.string.settings_switch_account_title),
              trailingText =
                preferences.savedAccounts.size.takeIf { it > 1 }?.let { "$it saved" },
              onClick = { activeDialog = SettingsDialogType.SWITCH_ACCOUNT },
              testTag = "settings_item_switch_account",
            )
            SettingsRowDivider()
            SettingsMenuRow(
              icon = Icons.AutoMirrored.Outlined.Logout,
              title = stringResource(R.string.settings_logout_title),
              trailingText =
                currentProfile?.username?.takeIf { it.isNotBlank() }?.let { "@$it" }
                  ?: resolvedEmail?.takeIf { it.isNotBlank() },
              onClick = { activeDialog = SettingsDialogType.LOGOUT },
              testTag = "settings_item_logout",
            )
          }
        }

        item(key = "settings_footer") {
          Spacer(modifier = Modifier.height(16.dp))
          Text(
            text = "${stringResource(R.string.app_name)} • v$currentAppVersionName (Build $currentAppVersionCode)",
            style = MaterialTheme.typography.labelMedium,
            color = VynozaTextMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("settings_brand_footer"),
          )
        }
      }
    }
  }
}

@Composable
private fun SettingsSectionHeading(title: String) {
  Text(
    text = title,
    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    color = VynozaLavenderSoft.copy(alpha = 0.85f),
    modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 14.dp, bottom = 6.dp),
  )
}

@Composable
private fun SettingsMenuGroup(content: @Composable ColumnScope.() -> Unit) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    shadowElevation = 0.dp,
    tonalElevation = 0.dp,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      content = content,
    )
  }
}

@Composable
private fun SettingsMenuGroupRow(
  isFirst: Boolean,
  isLast: Boolean,
  showTopDivider: Boolean,
  content: @Composable ColumnScope.() -> Unit,
) {
  val shape =
    RoundedCornerShape(
      topStart = if (isFirst) 16.dp else 0.dp,
      topEnd = if (isFirst) 16.dp else 0.dp,
      bottomStart = if (isLast) 16.dp else 0.dp,
      bottomEnd = if (isLast) 16.dp else 0.dp,
    )
  Surface(
    shape = shape,
    color = VynozaSurfaceElevated,
    shadowElevation = 0.dp,
    tonalElevation = 0.dp,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      if (showTopDivider) {
        SettingsRowDivider()
      }
      content()
    }
  }
}

@Composable
private fun SettingsRowDivider() {
  HorizontalDivider(
    thickness = 0.75.dp,
    color = VynozaBorderSubtle.copy(alpha = 0.85f),
    modifier = Modifier.padding(start = 52.dp, end = 16.dp),
  )
}

@Composable
private fun SettingsMenuRow(
  icon: ImageVector,
  title: String,
  onClick: () -> Unit,
  testTag: String,
  enabled: Boolean = true,
  subtitle: String? = null,
  subtitleColor: Color = VynozaTextSecondary,
  trailingText: String? = null,
) {
  Surface(
    onClick = onClick,
    enabled = enabled,
    color = Color.Transparent,
    modifier =
      Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 52.dp)
        .testTag(testTag),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
      horizontalArrangement = Arrangement.spacedBy(14.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (enabled) VynozaLavenderSoft else VynozaTextMuted,
        modifier = Modifier.size(22.dp),
      )

      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = title,
          style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
          color = if (enabled) VynozaTextPrimary else VynozaTextMuted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (!subtitle.isNullOrBlank()) {
          Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = subtitleColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      if (!trailingText.isNullOrBlank()) {
        Text(
          text = trailingText,
          style = MaterialTheme.typography.bodySmall,
          color = VynozaTextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.widthIn(max = 140.dp),
        )
      }

      Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = VynozaTextMuted,
        modifier = Modifier.size(20.dp),
      )
    }
  }
}

@Composable
private fun AdminHeaderEntranceButton(
  onClick: () -> Unit,
) {
  val adminActionLabel = stringResource(R.string.settings_admin_button_cd)
  Box(
    modifier =
      Modifier
        .minimumInteractiveComponentSize()
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .clip(RoundedCornerShape(999.dp))
        .clickable(
          role = Role.Button,
          onClickLabel = adminActionLabel,
          onClick = onClick,
        )
        .padding(horizontal = 4.dp, vertical = 9.dp)
        .testTag("settings_admin_entrance_button"),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      shape = RoundedCornerShape(999.dp),
      color = VynozaVioletContainer.copy(alpha = 0.72f),
      border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.45f)),
      shadowElevation = 0.dp,
      tonalElevation = 0.dp,
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
          imageVector = Icons.Outlined.Shield,
          contentDescription = null,
          tint = VynozaLavenderSoft,
          modifier = Modifier.size(14.dp),
        )
        Text(
          text = stringResource(R.string.settings_admin_button),
          style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
          color = VynozaTextPrimary,
          maxLines = 1,
        )
      }
    }
  }
}

private tailrec fun Context.findHostActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
  }
