package com.vynoza.app.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vynoza.app.BuildConfig
import com.vynoza.app.R
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.data.update.GitHubAppUpdateRepository
import com.vynoza.app.ui.components.launchProfileShareSheet
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaVioletContainer

@Composable
internal fun AccountSettingsDialog(
  profile: UserPublicProfile?,
  accountEmail: String?,
  isSendingPasswordReset: Boolean,
  accountActionMessage: String?,
  accountActionIsError: Boolean,
  onSendPasswordReset: (String?) -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val emailDisplay = accountEmail?.takeIf { it.isNotBlank() } ?: "Signed-in Firebase Account"
  val handleDisplay = profile?.username?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "@vynoza"

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("settings_account_dialog"),
    icon = { DialogHeaderIcon(Icons.Rounded.Person) },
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
        InfoDetailRow(label = "Display Name", value = profile?.displayName ?: "Vynoza Creator")
        InfoDetailRow(label = "Handle", value = handleDisplay)
        InfoDetailRow(label = "Email", value = emailDisplay)
        InfoDetailRow(label = "Authentication", value = "Firebase Email & Password")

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
internal fun PrivacySecurityDialog(
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val canInstallUpdates =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
    } else {
      true
    }
  var launchFeedback by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("settings_privacy_dialog"),
    icon = { DialogHeaderIcon(Icons.Rounded.Security) },
    title = {
      Text(
        text = stringResource(R.string.settings_privacy_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        InfoDetailRow(
          label = "Data Access Control",
          value = "Zero-Trust Cloud Firestore rules scope private records and drafts to your signed-in account.",
        )
        InfoDetailRow(
          label = "Post Visibility",
          value = "Choose Public or Private in Video Editor before publishing any post.",
        )
        InfoDetailRow(
          label = "Music Licensing Safety",
          value = "Only Audius tracks with verified permissive licenses are mixed into exported MP4s.",
        )
        InfoDetailRow(
          label = "APK Install Permission",
          value = if (canInstallUpdates) "Allowed for VYNOZA updates" else "Requires permission in Android Settings",
        )

        Button(
          onClick = {
            val intent =
              Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
              }
            val started = runCatching { context.startActivity(intent) }.isSuccess
            if (!started) {
              launchFeedback = "Unable to open Android App Settings on this device."
            }
          },
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_open_app_permissions_button"),
        ) {
          Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Manage Android Permissions")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          OutlinedButton(
            onClick = {
              val intent =
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                  data = Uri.parse("package:${context.packageName}")
                  addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
              val started = runCatching { context.startActivity(intent) }.isSuccess
              if (!started) {
                launchFeedback = "Unable to open Unknown App Sources settings on this device."
              }
            },
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_open_install_sources_button"),
          ) {
            Text("Manage App Update Installs")
          }
        }

        if (launchFeedback != null) {
          Text(
            text = launchFeedback!!,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
internal fun AppPreferencesDialog(
  preferences: VynozaAppPreferences,
  onSetStartFeedMuted: (Boolean) -> Unit,
  onSetAutoCheckUpdates: (Boolean) -> Unit,
  onOpenPushPreferences: () -> Unit = {},
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("settings_preferences_dialog"),
    icon = { DialogHeaderIcon(Icons.Rounded.Tune) },
    title = {
      Text(
        text = stringResource(R.string.settings_preferences_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        PreferenceToggleCard(
          title = "Start feed videos muted",
          subtitle = "Mute Home feed playback by default until you unmute a video.",
          checked = preferences.startFeedMuted,
          onCheckedChange = onSetStartFeedMuted,
          switchTestTag = "settings_pref_mute_switch",
        )
        PreferenceToggleCard(
          title = "Auto-check updates on launch",
          subtitle = "Check GitHub Releases automatically when VYNOZA opens.",
          checked = preferences.autoCheckUpdatesOnLaunch,
          onCheckedChange = onSetAutoCheckUpdates,
          switchTestTag = "settings_pref_auto_update_switch",
        )
        OutlinedButton(
          onClick = onOpenPushPreferences,
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_pref_push_button"),
        ) {
          Text(stringResource(R.string.push_prefs_title))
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
internal fun DataStorageDialog(
  summary: SettingsStorageSummary,
  isClearingCache: Boolean,
  statusMessage: String?,
  onClearCache: () -> Unit,
  onClearRecentMusic: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("settings_storage_dialog"),
    icon = { DialogHeaderIcon(Icons.Rounded.Storage) },
    title = {
      Text(
        text = stringResource(R.string.settings_data_storage_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        InfoDetailRow(
          label = "Temporary Studio & Update Cache",
          value = SettingsViewModel.formatStorageBytes(summary.cacheBytes),
        )
        InfoDetailRow(
          label = "Saved Camera & Editor Drafts",
          value = "${summary.draftsCount} drafts (${SettingsViewModel.formatStorageBytes(summary.draftsBytes)})",
        )
        InfoDetailRow(
          label = "Recently Played Music History",
          value = "${summary.recentTracksCount} tracks",
        )

        Button(
          onClick = onClearCache,
          enabled = !isClearingCache,
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_clear_cache_button"),
        ) {
          if (isClearingCache) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
          } else {
            Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.size(8.dp))
            Text("Clear Temporary Cache")
          }
        }

        OutlinedButton(
          onClick = onClearRecentMusic,
          enabled = summary.recentTracksCount > 0,
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_clear_recent_button"),
        ) {
          Text("Clear Recently Played Music")
        }

        if (!statusMessage.isNullOrBlank()) {
          Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaSuccess,
            modifier = Modifier.testTag("settings_storage_status_message"),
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
internal fun HelpSupportDialog(
  versionName: String,
  versionCode: Int,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  var actionMessage by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("settings_help_dialog"),
    icon = { DialogHeaderIcon(Icons.Rounded.AutoAwesome) },
    title = {
      Text(
        text = stringResource(R.string.settings_help_support_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        InfoDetailRow(
          label = "Create & Publish",
          value = "Tap + in the bottom bar to open Camera Studio, pick gallery clips, resume saved drafts, and export mixed MP4 videos in Video Editor.",
        )
        InfoDetailRow(
          label = "App Updates",
          value = "Updates download signed APKs from official GitHub Releases and verify package integrity and SHA-256 checksums before installation.",
        )

        Button(
          onClick = {
            val intent =
              Intent(
                Intent.ACTION_VIEW,
                Uri.parse("${GitHubAppUpdateRepository.GITHUB_REPO_WEB_URL}/issues"),
              ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            val started = runCatching { context.startActivity(intent) }.isSuccess
            if (!started) {
              actionMessage = "Open ${GitHubAppUpdateRepository.GITHUB_REPO_WEB_URL} in your browser."
            }
          },
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_help_github_button"),
        ) {
          Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("Open GitHub Support & Issues")
        }

        OutlinedButton(
          onClick = {
            val diagnostics =
              "VYNOZA v$versionName (Build $versionCode)\n" +
                "Package: ${BuildConfig.APPLICATION_ID}\n" +
                "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) - ${Build.MANUFACTURER} ${Build.MODEL}"
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("VYNOZA Diagnostics", diagnostics))
            actionMessage = "Diagnostic info copied to clipboard."
          },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_help_copy_diagnostics_button"),
        ) {
          Text("Copy Diagnostic Info")
        }

        if (actionMessage != null) {
          Text(
            text = actionMessage!!,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaLavenderSoft,
            modifier = Modifier.testTag("settings_help_status_message"),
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
internal fun AboutVynozaDialog(
  versionName: String,
  versionCode: Int,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  var openNotice by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("settings_about_dialog"),
    icon = { DialogHeaderIcon(Icons.Rounded.Info) },
    title = {
      Text(
        text = stringResource(R.string.settings_about_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        InfoDetailRow(
          label = stringResource(R.string.app_name),
          value = stringResource(R.string.brand_tagline),
        )
        InfoDetailRow(
          label = "Version",
          value = "v$versionName (Build $versionCode)",
        )
        InfoDetailRow(
          label = "Application ID",
          value = BuildConfig.APPLICATION_ID,
        )
        InfoDetailRow(
          label = "Platform Stack",
          value = "Firebase Auth & Cloud Firestore, Cloudinary Video, AndroidX Media3 Transformer, and Audius Open Music API.",
        )

        OutlinedButton(
          onClick = {
            val intent =
              Intent(
                Intent.ACTION_VIEW,
                Uri.parse("${GitHubAppUpdateRepository.GITHUB_REPO_WEB_URL}/releases"),
              ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            val started = runCatching { context.startActivity(intent) }.isSuccess
            if (!started) {
              openNotice = "Releases: ${GitHubAppUpdateRepository.GITHUB_REPO_WEB_URL}/releases"
            }
          },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("settings_about_releases_button"),
        ) {
          Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.size(8.dp))
          Text("View Official Releases")
        }

        if (openNotice != null) {
          Text(
            text = openNotice!!,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
internal fun LogoutConfirmationDialog(
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("settings_logout_confirm_dialog"),
    title = {
      Text(
        text = stringResource(R.string.settings_logout_confirm_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Text(
        text = stringResource(R.string.settings_logout_confirm_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    },
    confirmButton = {
      Button(
        onClick = onConfirm,
        colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
        modifier = Modifier.testTag("settings_logout_confirm_button"),
      ) {
        Text(
          text = stringResource(R.string.settings_logout_title),
          color = MaterialTheme.colorScheme.onError,
          fontWeight = FontWeight.SemiBold,
        )
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, modifier = Modifier.testTag("settings_logout_cancel_button")) {
        Text(stringResource(R.string.profile_cancel))
      }
    },
  )
}

@Composable
private fun DialogHeaderIcon(icon: ImageVector) {
  Box(
    modifier = Modifier.size(48.dp).background(VynozaVioletContainer, RoundedCornerShape(14.dp)),
    contentAlignment = Alignment.Center,
  ) {
    Icon(imageVector = icon, contentDescription = null, tint = VynozaLavenderSoft)
  }
}

@Composable
private fun InfoDetailRow(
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
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = VynozaLavenderSoft,
      )
      Text(
        text = value,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
  }
}

@Composable
private fun PreferenceToggleCard(
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  switchTestTag: String,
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
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
          checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
          checkedTrackColor = VynozaPurplePrimary,
          uncheckedBorderColor = VynozaBorderSubtle,
        ),
        modifier = Modifier.testTag(switchTestTag),
      )
    }
  }
}
