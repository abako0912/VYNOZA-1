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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.google.firebase.Timestamp
import com.vynoza.app.R
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.DeviceSession
import com.vynoza.app.core.model.MessagePrivacy
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.ui.components.VynozaCreatorAvatar
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSettingsCanvas
import com.vynoza.app.ui.theme.VynozaSettingsDivider
import com.vynoza.app.ui.theme.VynozaSettingsIconTint
import com.vynoza.app.ui.theme.VynozaSettingsLabel
import com.vynoza.app.ui.theme.VynozaSettingsPanel
import com.vynoza.app.ui.theme.VynozaSettingsSecondaryText
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaVioletContainer
import java.text.SimpleDateFormat
import java.util.Locale

@Composable
internal fun PrivacyVisibilityDialog(
  privateAccount: Boolean,
  showFollowersList: Boolean = true,
  showFollowingList: Boolean = true,
  messagePrivacy: MessagePrivacy = MessagePrivacy.EVERYONE,
  allowVideoDownloads: Boolean = true,
  blockedCount: Int,
  isBusy: Boolean,
  statusMessage: String?,
  onTogglePrivateAccount: (Boolean) -> Unit,
  onToggleShowFollowersList: (Boolean) -> Unit = {},
  onToggleShowFollowingList: (Boolean) -> Unit = {},
  onSelectMessagePrivacy: (MessagePrivacy) -> Unit = {},
  onToggleAllowVideoDownloads: (Boolean) -> Unit = {},
  onOpenBlockedAccounts: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    properties = DialogProperties(usePlatformDefaultWidth = false),
    modifier = Modifier.widthIn(min = 280.dp, max = 420.dp).testTag("privacy_visibility_dialog"),
    icon = {
      Box(
        modifier = Modifier.size(48.dp).background(VynozaVioletContainer, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(imageVector = Icons.Rounded.Visibility, contentDescription = null, tint = VynozaLavenderSoft)
      }
    },
    title = {
      Text(
        text = stringResource(R.string.settings_visibility_privacy_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = "Private account",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = "When enabled, only approved followers see your followers-only posts and private profile details.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Switch(
              checked = privateAccount,
              enabled = !isBusy,
              onCheckedChange = onTogglePrivateAccount,
              colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = VynozaPurplePrimary,
                uncheckedBorderColor = VynozaBorderSubtle,
              ),
              modifier = Modifier.testTag("privacy_private_account_switch"),
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = stringResource(R.string.privacy_show_followers_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = stringResource(R.string.privacy_show_followers_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Switch(
              checked = showFollowersList,
              enabled = !isBusy,
              onCheckedChange = onToggleShowFollowersList,
              colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = VynozaPurplePrimary,
                uncheckedBorderColor = VynozaBorderSubtle,
              ),
              modifier = Modifier.testTag("privacy_show_followers_switch"),
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = stringResource(R.string.privacy_show_following_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = stringResource(R.string.privacy_show_following_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Switch(
              checked = showFollowingList,
              enabled = !isBusy,
              onCheckedChange = onToggleShowFollowingList,
              colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = VynozaPurplePrimary,
                uncheckedBorderColor = VynozaBorderSubtle,
              ),
              modifier = Modifier.testTag("privacy_show_following_switch"),
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text(
              text = stringResource(R.string.privacy_messages_title),
              style = MaterialTheme.typography.titleSmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = stringResource(R.string.privacy_messages_subtitle),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MessagePrivacy.entries.forEach { option ->
              val selected = messagePrivacy == option
              Surface(
                onClick = { if (!isBusy && !selected) onSelectMessagePrivacy(option) },
                enabled = !isBusy,
                shape = RoundedCornerShape(12.dp),
                color = if (selected) VynozaVioletContainer else VynozaSurfaceElevated,
                border = BorderStroke(1.dp, if (selected) VynozaPurplePrimary else VynozaBorderSubtle),
                modifier = Modifier.fillMaxWidth().testTag("privacy_message_option_${option.wireValue}"),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  RadioButton(
                    selected = selected,
                    onClick = { if (!isBusy && !selected) onSelectMessagePrivacy(option) },
                    enabled = !isBusy,
                    colors = RadioButtonDefaults.colors(selectedColor = VynozaLavenderSoft),
                  )
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = option.label,
                      style = MaterialTheme.typography.labelLarge,
                      color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                      text = option.description,
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }
          }
        }

        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = stringResource(R.string.privacy_allow_downloads_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = stringResource(R.string.privacy_allow_downloads_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Switch(
              checked = allowVideoDownloads,
              enabled = !isBusy,
              onCheckedChange = onToggleAllowVideoDownloads,
              colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = VynozaPurplePrimary,
                uncheckedBorderColor = VynozaBorderSubtle,
              ),
              modifier = Modifier.testTag("privacy_allow_video_downloads_switch"),
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = "3-Tier Post Visibility",
              style = MaterialTheme.typography.labelLarge,
              color = VynozaLavenderSoft,
            )
            Text(
              text = "Every video post supports Everyone, Followers, or Only me visibility in Video Editor and Manage Posts.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        OutlinedButton(
          onClick = {
            onDismiss()
            onOpenBlockedAccounts()
          },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("open_blocked_accounts_from_privacy_button"),
        ) {
          Text("Blocked Accounts ($blockedCount)")
        }

        if (!statusMessage.isNullOrBlank()) {
          Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaSuccess,
            modifier = Modifier.testTag("privacy_visibility_status"),
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.dismiss))
      }
    },
  )
}

@Composable
internal fun BlockedAccountsScreen(
  blockedUsers: List<BlockedAccount>,
  isBusy: Boolean,
  statusMessage: String?,
  onUnblock: (String) -> Unit,
  onClearMessage: () -> Unit,
  onBack: () -> Unit,
) {
  BackHandler(onBack = onBack)

  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .background(VynozaSettingsCanvas)
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("blocked_accounts_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 600.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = {
            onClearMessage()
            onBack()
          },
          modifier = Modifier.size(48.dp).testTag("blocked_accounts_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_back),
            tint = VynozaSettingsLabel,
          )
        }
        Text(
          text = stringResource(R.string.settings_blocked_accounts_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = VynozaSettingsLabel,
          modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
      }

      if (!statusMessage.isNullOrBlank()) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = VynozaSettingsPanel,
          border = BorderStroke(1.dp, VynozaSuccess),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
          Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaSuccess,
            modifier = Modifier.padding(12.dp),
          )
        }
      }

      if (blockedUsers.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
          Surface(shape = RoundedCornerShape(16.dp), color = VynozaSettingsPanel, modifier = Modifier.fillMaxWidth()) {
            Column(
              modifier = Modifier.padding(24.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Outlined.Block,
                contentDescription = null,
                tint = VynozaSettingsIconTint,
                modifier = Modifier.size(36.dp),
              )
              Text(
                text = "No blocked accounts",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = VynozaSettingsLabel,
              )
              Text(
                text = "Creators you block from their profile appear here.",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaSettingsSecondaryText,
              )
            }
          }
        }
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize().testTag("blocked_accounts_list"),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          items(blockedUsers, key = { it.blockedUserId.ifBlank { it.id } }) { blocked ->
            val targetId = blocked.blockedUserId.ifBlank { blocked.id }
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = VynozaSettingsPanel,
              border = BorderStroke(1.dp, VynozaSettingsDivider),
              modifier = Modifier.fillMaxWidth().testTag("blocked_account_row_$targetId"),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                VynozaCreatorAvatar(
                  displayName = blocked.blockedDisplayName.ifBlank { blocked.blockedUsername },
                  avatarUrl = blocked.blockedAvatarUrl,
                  size = 44.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = blocked.blockedDisplayName.ifBlank { "Creator" },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = VynozaSettingsLabel,
                  )
                  Text(
                    text = "@${blocked.blockedUsername.ifBlank { targetId }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = VynozaSettingsSecondaryText,
                  )
                }
                OutlinedButton(
                  onClick = { onUnblock(targetId) },
                  enabled = !isBusy,
                  shape = RoundedCornerShape(10.dp),
                  modifier = Modifier.height(48.dp).testTag("unblock_user_button_$targetId"),
                ) {
                  Text("Unblock")
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun ManageDevicesScreen(
  sessions: List<DeviceSession>,
  currentInstallationId: String?,
  isBusy: Boolean,
  statusMessage: String?,
  onRevokeSession: (String) -> Unit,
  onClearMessage: () -> Unit,
  onBack: () -> Unit,
) {
  var pendingRevokeSession by remember { mutableStateOf<DeviceSession?>(null) }

  BackHandler(enabled = pendingRevokeSession == null, onBack = onBack)

  pendingRevokeSession?.let { target ->
    AlertDialog(
      onDismissRequest = { pendingRevokeSession = null },
      containerColor = VynozaSurfaceElevated,
      title = { Text("Revoke device session?", color = MaterialTheme.colorScheme.onSurface) },
      text = {
        Text(
          text = "Sign out \"${target.deviceName.ifBlank { "Android Device" }}\" and remove its push notification token.",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      },
      confirmButton = {
        Button(
          onClick = {
            val id = target.installationId.ifBlank { target.id }
            pendingRevokeSession = null
            onRevokeSession(id)
          },
          colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
          modifier = Modifier.testTag("confirm_revoke_device_button"),
        ) {
          Text("Revoke", color = MaterialTheme.colorScheme.onError)
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingRevokeSession = null }) {
          Text(stringResource(R.string.profile_cancel))
        }
      },
    )
  }

  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .background(VynozaSettingsCanvas)
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("manage_devices_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 600.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = {
            onClearMessage()
            onBack()
          },
          modifier = Modifier.size(48.dp).testTag("manage_devices_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_back),
            tint = VynozaSettingsLabel,
          )
        }
        Text(
          text = stringResource(R.string.settings_manage_devices_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = VynozaSettingsLabel,
          modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
      }

      if (!statusMessage.isNullOrBlank()) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = VynozaSettingsPanel,
          border = BorderStroke(1.dp, VynozaSuccess),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
          Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaSuccess,
            modifier = Modifier.padding(12.dp),
          )
        }
      }

      if (sessions.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
          Surface(shape = RoundedCornerShape(16.dp), color = VynozaSettingsPanel, modifier = Modifier.fillMaxWidth()) {
            Column(
              modifier = Modifier.padding(24.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Outlined.Devices,
                contentDescription = null,
                tint = VynozaSettingsIconTint,
                modifier = Modifier.size(36.dp),
              )
              Text(
                text = "No recorded device sessions yet",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = VynozaSettingsLabel,
              )
              Text(
                text = "Signed-in devices and coarse region info appear here automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaSettingsSecondaryText,
              )
            }
          }
        }
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize().testTag("manage_devices_list"),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          items(sessions, key = { it.installationId.ifBlank { it.id } }) { session ->
            val sessionId = session.installationId.ifBlank { session.id }
            val isCurrent = !currentInstallationId.isNullOrBlank() && sessionId == currentInstallationId
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = VynozaSettingsPanel,
              border = BorderStroke(1.dp, VynozaSettingsDivider),
              modifier = Modifier.fillMaxWidth().testTag("device_session_card_$sessionId"),
            ) {
              Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    text = session.deviceName.ifBlank { "Android Device" },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = VynozaSettingsLabel,
                    modifier = Modifier.weight(1f),
                  )
                  if (isCurrent) {
                    Surface(shape = RoundedCornerShape(999.dp), color = VynozaSuccess.copy(alpha = 0.16f)) {
                      Text(
                        text = "This device",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = VynozaSuccess,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                      )
                    }
                  } else if (session.revoked) {
                    Surface(shape = RoundedCornerShape(999.dp), color = VynozaError.copy(alpha = 0.16f)) {
                      Text(
                        text = "Revoked",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = VynozaError,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                      )
                    }
                  }
                }

                Text(
                  text =
                    listOfNotNull(
                      session.approximateLocation?.takeIf { it.isNotBlank() },
                      session.appVersion.takeIf { it.isNotBlank() }?.let { "v$it" },
                    ).joinToString(" • ").ifBlank { session.platform.uppercase(Locale.US) },
                  style = MaterialTheme.typography.bodySmall,
                  color = VynozaSettingsSecondaryText,
                )

                Text(
                  text = "Last active: ${formatSessionTimestamp(session.lastActiveAt ?: session.createdAt)}",
                  style = MaterialTheme.typography.labelSmall,
                  color = VynozaSettingsSecondaryText,
                )

                if (isCurrent) {
                  Text(
                    text = "Current active device session. Use Log out to sign out of this device.",
                    style = MaterialTheme.typography.labelSmall,
                    color = VynozaSettingsSecondaryText,
                    modifier = Modifier.testTag("current_device_session_note_$sessionId"),
                  )
                } else if (!session.revoked) {
                  OutlinedButton(
                    onClick = { pendingRevokeSession = session },
                    enabled = !isBusy,
                    border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = VynozaError),
                    modifier =
                      Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("revoke_device_button_$sessionId"),
                  ) {
                    Text("Revoke Access")
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun SecurityAlertsScreen(
  alerts: List<VynozaNotification>,
  onOpenManageDevices: () -> Unit,
  onBack: () -> Unit,
) {
  BackHandler(onBack = onBack)

  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .background(VynozaSettingsCanvas)
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("security_alerts_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 600.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.size(48.dp).testTag("security_alerts_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_back),
            tint = VynozaSettingsLabel,
          )
        }
        Text(
          text = stringResource(R.string.settings_security_alerts_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = VynozaSettingsLabel,
          modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
      }

      LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("security_alerts_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        item(key = "security_status_banner") {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = VynozaSettingsPanel,
            border = BorderStroke(1.dp, VynozaSuccess.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth().testTag("security_alerts_locked_banner"),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                  imageVector = Icons.Rounded.Lock,
                  contentDescription = "Protected security notifications",
                  tint = VynozaSuccess,
                  modifier = Modifier.size(18.dp),
                )
                Text(
                  text = "Security Alerts Always Active",
                  style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                  color = VynozaSettingsLabel,
                )
              }
              Text(
                text = "Alerts for new device logins and critical account activity stay enabled and cannot be turned off.",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaSettingsSecondaryText,
              )
              OutlinedButton(
                onClick = onOpenManageDevices,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("security_alerts_manage_devices_button"),
              ) {
                Text("Review Signed-In Devices")
              }
            }
          }
        }

        if (alerts.isEmpty()) {
          item(key = "security_alerts_empty") {
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = VynozaSettingsPanel,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Icon(
                  imageVector = Icons.Outlined.Shield,
                  contentDescription = null,
                  tint = VynozaSettingsIconTint,
                  modifier = Modifier.size(34.dp),
                )
                Text(
                  text = "No security alerts yet",
                  style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                  color = VynozaSettingsLabel,
                )
                Text(
                  text = "New device sign-ins and security notices will be recorded here.",
                  style = MaterialTheme.typography.bodySmall,
                  color = VynozaSettingsSecondaryText,
                )
              }
            }
          }
        } else {
          items(alerts, key = { it.id }) { alert ->
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = VynozaSettingsPanel,
              border = BorderStroke(1.dp, VynozaSettingsDivider),
              modifier = Modifier.fillMaxWidth().testTag("security_alert_card_${alert.id}"),
            ) {
              Row(
                modifier = Modifier.padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
              ) {
                Icon(
                  imageVector = Icons.Rounded.Security,
                  contentDescription = null,
                  tint = VynozaPurplePrimary,
                  modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                  Text(
                    text = alert.message.ifBlank { "New device sign-in detected." },
                    style = MaterialTheme.typography.bodyMedium,
                    color = VynozaSettingsLabel,
                  )
                  val details =
                    listOfNotNull(
                      alert.deviceName?.takeIf { it.isNotBlank() },
                      alert.approximateLocation?.takeIf { it.isNotBlank() },
                      formatSessionTimestamp(alert.createdAt),
                    ).joinToString(" • ")
                  if (details.isNotBlank()) {
                    Text(
                      text = details,
                      style = MaterialTheme.typography.labelSmall,
                      color = VynozaSettingsSecondaryText,
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

private fun formatSessionTimestamp(timestamp: Timestamp?): String {
  if (timestamp == null) return "Recently"
  val formatter = SimpleDateFormat("MMM d, yyyy • HH:mm", Locale.US)
  return formatter.format(timestamp.toDate())
}
