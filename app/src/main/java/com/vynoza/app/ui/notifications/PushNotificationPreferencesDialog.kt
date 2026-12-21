package com.vynoza.app.ui.notifications

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vynoza.app.R
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.push.VynozaNotificationDisplayHelper
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaVioletContainer
import com.vynoza.app.ui.theme.VynozaWarning

@Composable
fun PushNotificationPreferencesDialog(
  preferences: VynozaAppPreferences,
  onUpdatePreferences: (pushEnabled: Boolean, likesEnabled: Boolean, commentsEnabled: Boolean, followsEnabled: Boolean) -> Unit,
  onPermissionPrompted: () -> Unit = {},
  onDismiss: () -> Unit,
  onUpdateExpandedPreferences: (
    (
      pushEnabled: Boolean,
      likesEnabled: Boolean,
      commentsEnabled: Boolean,
      repliesEnabled: Boolean,
      followsEnabled: Boolean,
      mentionsEnabled: Boolean,
      announcementsEnabled: Boolean,
    ) -> Unit
  )? = null,
  onUpdateMessagesPreference: ((Boolean) -> Unit)? = null,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  var osEnabled by remember {
    mutableStateOf(VynozaNotificationDisplayHelper.areSystemNotificationsEnabled(context))
  }

  fun dispatchPreferencesUpdate(
    pushEnabled: Boolean = preferences.pushEnabled,
    likesEnabled: Boolean = preferences.likesNotificationsEnabled,
    commentsEnabled: Boolean = preferences.commentsNotificationsEnabled,
    repliesEnabled: Boolean = preferences.repliesNotificationsEnabled,
    followsEnabled: Boolean = preferences.followsNotificationsEnabled,
    mentionsEnabled: Boolean = preferences.mentionsNotificationsEnabled,
    announcementsEnabled: Boolean = preferences.announcementsNotificationsEnabled,
  ) {
    if (onUpdateExpandedPreferences != null) {
      onUpdateExpandedPreferences(
        pushEnabled,
        likesEnabled,
        commentsEnabled,
        repliesEnabled,
        followsEnabled,
        mentionsEnabled,
        announcementsEnabled,
      )
    } else {
      onUpdatePreferences(pushEnabled, likesEnabled, commentsEnabled, followsEnabled)
    }
  }

  DisposableEffect(lifecycleOwner, context) {
    val observer =
      LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
          osEnabled = VynozaNotificationDisplayHelper.areSystemNotificationsEnabled(context)
        }
      }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  val permissionLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
      onPermissionPrompted()
      osEnabled = granted && VynozaNotificationDisplayHelper.areSystemNotificationsEnabled(context)
      if (!granted) {
        VynozaNotificationDisplayHelper.openAppNotificationSettings(context)
      }
    }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    properties = DialogProperties(usePlatformDefaultWidth = false),
    modifier = Modifier.widthIn(min = 280.dp, max = 420.dp).testTag("push_preferences_dialog"),
    icon = {
      Surface(
        shape = RoundedCornerShape(14.dp),
        color = VynozaVioletContainer,
        modifier = Modifier.size(48.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = if (osEnabled) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsOff,
            contentDescription = null,
            tint = VynozaLavenderSoft,
          )
        }
      }
    },
    title = {
      Text(
        text = stringResource(R.string.push_prefs_title),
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
          border = BorderStroke(
            width = 1.dp,
            color = if (osEnabled) VynozaSuccess.copy(alpha = 0.55f) else VynozaWarning.copy(alpha = 0.65f),
          ),
          modifier = Modifier.fillMaxWidth().testTag("push_os_status_card"),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text =
                stringResource(
                  if (osEnabled) R.string.push_prefs_os_enabled else R.string.push_prefs_os_disabled
                ),
              style = MaterialTheme.typography.bodySmall,
              color = if (osEnabled) VynozaSuccess else VynozaWarning,
            )
            if (!osEnabled) {
              Button(
                onClick = {
                  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !VynozaNotificationDisplayHelper.hasPostNotificationsPermission(context)
                  ) {
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                  } else {
                    VynozaNotificationDisplayHelper.openAppNotificationSettings(context)
                  }
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("push_enable_os_button"),
              ) {
                Text(stringResource(R.string.push_prefs_enable_cta))
              }
            } else {
              OutlinedButton(
                onClick = { VynozaNotificationDisplayHelper.openAppNotificationSettings(context) },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, VynozaBorderSubtle),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("push_open_os_settings_button"),
              ) {
                Text(stringResource(R.string.push_prefs_open_settings_cta))
              }
            }
          }
        }

        PushPreferenceSwitchRow(
          title = stringResource(R.string.push_prefs_master_title),
          subtitle = stringResource(R.string.push_prefs_master_subtitle),
          checked = preferences.pushEnabled,
          enabled = true,
          onCheckedChange = { enabled -> dispatchPreferencesUpdate(pushEnabled = enabled) },
          switchTestTag = "push_pref_master_switch",
        )

        PushPreferenceSwitchRow(
          title = stringResource(R.string.push_prefs_likes_title),
          subtitle = stringResource(R.string.push_prefs_likes_subtitle),
          checked = preferences.likesNotificationsEnabled,
          enabled = true,
          onCheckedChange = { enabled -> dispatchPreferencesUpdate(likesEnabled = enabled) },
          switchTestTag = "push_pref_likes_switch",
        )

        PushPreferenceSwitchRow(
          title = stringResource(R.string.push_prefs_comments_title),
          subtitle = stringResource(R.string.push_prefs_comments_subtitle),
          checked = preferences.commentsNotificationsEnabled,
          enabled = true,
          onCheckedChange = { enabled -> dispatchPreferencesUpdate(commentsEnabled = enabled) },
          switchTestTag = "push_pref_comments_switch",
        )

        PushPreferenceSwitchRow(
          title = stringResource(R.string.push_prefs_replies_title),
          subtitle = stringResource(R.string.push_prefs_replies_subtitle),
          checked = preferences.repliesNotificationsEnabled,
          enabled = true,
          onCheckedChange = { enabled -> dispatchPreferencesUpdate(repliesEnabled = enabled) },
          switchTestTag = "push_pref_replies_switch",
        )

        PushPreferenceSwitchRow(
          title = stringResource(R.string.push_prefs_follows_title),
          subtitle = stringResource(R.string.push_prefs_follows_subtitle),
          checked = preferences.followsNotificationsEnabled,
          enabled = true,
          onCheckedChange = { enabled -> dispatchPreferencesUpdate(followsEnabled = enabled) },
          switchTestTag = "push_pref_follows_switch",
        )

        PushPreferenceSwitchRow(
          title = stringResource(R.string.push_prefs_mentions_title),
          subtitle = stringResource(R.string.push_prefs_mentions_subtitle),
          checked = preferences.mentionsNotificationsEnabled,
          enabled = true,
          onCheckedChange = { enabled -> dispatchPreferencesUpdate(mentionsEnabled = enabled) },
          switchTestTag = "push_pref_mentions_switch",
        )

        PushPreferenceSwitchRow(
          title = stringResource(R.string.push_prefs_messages_title),
          subtitle = stringResource(R.string.push_prefs_messages_subtitle),
          checked = preferences.messagesNotificationsEnabled,
          enabled = true,
          onCheckedChange = { enabled -> onUpdateMessagesPreference?.invoke(enabled) },
          switchTestTag = "push_pref_messages_switch",
        )

        PushPreferenceSwitchRow(
          title = stringResource(R.string.push_prefs_security_title),
          subtitle = stringResource(R.string.push_prefs_security_subtitle),
          checked = true,
          enabled = false,
          locked = true,
          onCheckedChange = {},
          switchTestTag = "push_pref_security_switch",
        )

        PushPreferenceSwitchRow(
          title = stringResource(R.string.push_prefs_announcements_title),
          subtitle = stringResource(R.string.push_prefs_announcements_subtitle),
          checked = preferences.announcementsNotificationsEnabled,
          enabled = true,
          onCheckedChange = { enabled -> dispatchPreferencesUpdate(announcementsEnabled = enabled) },
          switchTestTag = "push_pref_announcements_switch",
        )

        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = stringResource(R.string.push_prefs_delivery_note),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss, modifier = Modifier.testTag("push_prefs_close_button")) {
        Text(stringResource(R.string.dismiss))
      }
    },
  )
}

@Composable
private fun PushPreferenceSwitchRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  enabled: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  switchTestTag: String,
  locked: Boolean = false,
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
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color =
              if (enabled || locked) MaterialTheme.colorScheme.onSurface
              else MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (locked) {
            Icon(
              imageVector = Icons.Rounded.Lock,
              contentDescription = "Protected security setting",
              tint = VynozaSuccess,
              modifier = Modifier.size(14.dp),
            )
          }
        }
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Switch(
        checked = checked,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
          checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
          checkedTrackColor = VynozaPurplePrimary,
          disabledCheckedThumbColor = MaterialTheme.colorScheme.onPrimary,
          disabledCheckedTrackColor = VynozaSuccess.copy(alpha = 0.7f),
          uncheckedBorderColor = VynozaBorderSubtle,
        ),
        modifier = Modifier.testTag(switchTestTag),
      )
    }
  }
}
