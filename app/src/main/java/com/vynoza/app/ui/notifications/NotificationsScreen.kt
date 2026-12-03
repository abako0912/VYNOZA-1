package com.vynoza.app.ui.notifications

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.core.model.NotificationType
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.push.VynozaForegroundTracker
import com.vynoza.app.push.VynozaNotificationDisplayHelper
import com.vynoza.app.ui.components.VynozaEmptyStateCard
import com.vynoza.app.ui.components.VynozaErrorCard
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaVioletContainer

@Composable
fun NotificationsScreen(
  viewModel: NotificationsViewModel,
  onOpenCreatorProfile: (String) -> Unit = {},
  onOpenVideo: (videoId: String, commentId: String?) -> Unit = { _, _ -> },
  appPreferences: VynozaAppPreferences = VynozaAppPreferences(),
  onUpdatePushPreferences: (Boolean, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _ -> },
  onUpdateExpandedPushPreferences: (
    (Boolean, Boolean, Boolean, Boolean, Boolean, Boolean, Boolean) -> Unit
  )? = null,
  onOpenSecurityAlerts: () -> Unit = {},
  onNotificationPermissionPrompted: () -> Unit = {},
  showPermissionBannerIfDisabled: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val notificationsState by viewModel.notificationsState.collectAsStateWithLifecycle()
  val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
  var showPushPrefsDialog by remember { mutableStateOf(false) }
  var osNotificationsEnabled by remember {
    mutableStateOf(VynozaNotificationDisplayHelper.areSystemNotificationsEnabled(context))
  }

  DisposableEffect(lifecycleOwner, context) {
    VynozaForegroundTracker.isNotificationsScreenVisible = true
    val observer =
      LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
          osNotificationsEnabled = VynozaNotificationDisplayHelper.areSystemNotificationsEnabled(context)
        }
      }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      VynozaForegroundTracker.isNotificationsScreenVisible = false
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  val permissionLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
      onNotificationPermissionPrompted()
      osNotificationsEnabled = granted && VynozaNotificationDisplayHelper.areSystemNotificationsEnabled(context)
      if (!granted) {
        VynozaNotificationDisplayHelper.openAppNotificationSettings(context)
      }
    }

  if (showPushPrefsDialog) {
    PushNotificationPreferencesDialog(
      preferences = appPreferences,
      onUpdatePreferences = onUpdatePushPreferences,
      onUpdateExpandedPreferences = onUpdateExpandedPushPreferences,
      onPermissionPrompted = onNotificationPermissionPrompted,
      onDismiss = { showPushPrefsDialog = false },
    )
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .padding(horizontal = 20.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Column(modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp)) {
      Spacer(modifier = Modifier.height(16.dp))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = stringResource(R.string.notifications_title),
          style = MaterialTheme.typography.headlineMedium,
          color = MaterialTheme.colorScheme.onBackground,
        )
        OutlinedButton(
          onClick = { showPushPrefsDialog = true },
          shape = RoundedCornerShape(20.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
          modifier = Modifier.height(48.dp).testTag("notifications_push_prefs_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Tune,
            contentDescription = null,
            tint = VynozaLavenderSoft,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.size(6.dp))
          Text(
            text = stringResource(R.string.push_prefs_button),
            style = MaterialTheme.typography.labelLarge,
            color = VynozaLavenderSoft,
          )
        }
      }
      Spacer(modifier = Modifier.height(12.dp))
      Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        NotificationFilter.entries.forEach { filter ->
          FilterChip(
            selected = selectedFilter == filter,
            onClick = { viewModel.selectFilter(filter) },
            label = { Text(filter.label) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = VynozaVioletContainer,
              selectedLabelColor = VynozaLavenderSoft,
              containerColor = VynozaSurfaceDeep,
              labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            border = FilterChipDefaults.filterChipBorder(
              enabled = true,
              selected = selectedFilter == filter,
              borderColor = VynozaBorderSubtle,
              selectedBorderColor = VynozaPurplePrimary,
            ),
          )
        }
      }

      if (showPermissionBannerIfDisabled && !osNotificationsEnabled) {
        Spacer(modifier = Modifier.height(10.dp))
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = VynozaSurfaceElevated,
          border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.5f)),
          modifier = Modifier.fillMaxWidth().testTag("notifications_enable_push_banner"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.NotificationsActive,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(24.dp),
            )
            Column(
              modifier = Modifier.weight(1f),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Text(
                text = stringResource(R.string.push_banner_enable_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = stringResource(R.string.push_banner_enable_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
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
              modifier = Modifier.height(48.dp).testTag("notifications_enable_push_cta"),
            ) {
              Text(stringResource(R.string.push_prefs_enable_cta))
            }
          }
        }
      }
    }

    Spacer(modifier = Modifier.height(12.dp))

    when (val state = notificationsState) {
      UiState.Loading -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(color = VynozaPurplePrimary)
        }
      }

      is UiState.Error -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          VynozaErrorCard(
            message = state.message,
            onRetry = { viewModel.selectFilter(selectedFilter) },
          )
        }
      }

      is UiState.Success -> {
        if (state.data.isEmpty()) {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            VynozaEmptyStateCard(
              icon = Icons.Rounded.Notifications,
              title = stringResource(R.string.notifications_empty_title),
              subtitle = stringResource(R.string.notifications_empty_subtitle),
            )
          }
        } else {
          LazyColumn(
            modifier = Modifier.fillMaxSize().widthIn(max = 640.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            items(state.data, key = { it.id }) { item ->
              NotificationRow(
                notification = item,
                onClick = {
                  if (!item.read) {
                    viewModel.markAsRead(item.id)
                  }
                  val type = NotificationType.fromWire(item.type)
                  val videoId = item.targetVideoId?.takeIf { it.isNotBlank() }
                  when {
                    type == NotificationType.SECURITY_ALERT -> {
                      onOpenSecurityAlerts()
                    }
                    (type == NotificationType.COMMENT ||
                      type == NotificationType.REPLY ||
                      type == NotificationType.MENTION) && videoId != null -> {
                      onOpenVideo(
                        videoId,
                        item.targetCommentId?.takeIf { it.isNotBlank() }
                          ?: com.vynoza.app.push.PushDeepLinkIntents.OPEN_COMMENTS_SENTINEL,
                      )
                    }
                    type == NotificationType.LIKE && videoId != null -> {
                      onOpenVideo(videoId, null)
                    }
                    item.actorId.isNotBlank() &&
                      item.actorId != NotificationType.SYSTEM.wireValue &&
                      type != NotificationType.ANNOUNCEMENT -> {
                      onOpenCreatorProfile(item.actorId)
                    }
                  }
                },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun NotificationRow(
  notification: VynozaNotification,
  onClick: () -> Unit,
) {
  val icon =
    when (NotificationType.fromWire(notification.type)) {
      NotificationType.LIKE -> Icons.Rounded.Favorite
      NotificationType.COMMENT -> Icons.AutoMirrored.Rounded.Comment
      NotificationType.REPLY -> Icons.AutoMirrored.Rounded.Reply
      NotificationType.MENTION -> Icons.Rounded.AlternateEmail
      NotificationType.FOLLOW -> Icons.Rounded.PersonAdd
      NotificationType.SECURITY_ALERT -> Icons.Rounded.Security
      NotificationType.ANNOUNCEMENT -> Icons.Rounded.Campaign
      NotificationType.SYSTEM -> Icons.Rounded.Notifications
    }

  Surface(
    shape = RoundedCornerShape(18.dp),
    color = if (notification.read) VynozaSurfaceDeep else VynozaSurfaceElevated,
    border = BorderStroke(
      width = 1.dp,
      color = if (notification.read) VynozaBorderSubtle else VynozaPurplePrimary.copy(alpha = 0.65f),
    ),
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(18.dp))
      .clickable(onClick = onClick)
      .testTag("notification_item_${notification.id}"),
  ) {
    Row(
      modifier = Modifier.padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Box(
        modifier = Modifier
          .size(42.dp)
          .clip(CircleShape)
          .background(VynozaVioletContainer),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = VynozaLavenderSoft,
          modifier = Modifier.size(20.dp),
        )
      }

      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = "@${notification.actorUsername}",
          style = MaterialTheme.typography.labelLarge,
          color = VynozaLavenderSoft,
          modifier = Modifier.testTag("notification_actor_${notification.id}"),
        )
        Text(
          text = notification.message,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }

      if (!notification.read) {
        Box(
          modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(VynozaPurplePrimary)
        )
      }
    }
  }
}
