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
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MarkChatUnread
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.core.model.ConversationThreadItem
import com.vynoza.app.core.model.NotificationType
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.push.VynozaForegroundTracker
import com.vynoza.app.push.VynozaNotificationDisplayHelper
import com.vynoza.app.ui.components.VynozaCreatorAvatar
import com.vynoza.app.ui.components.VynozaEmptyStateCard
import com.vynoza.app.ui.components.VynozaErrorCard
import com.vynoza.app.ui.components.VynozaVerifiedBadge
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaVioletContainer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class InboxTab {
  MESSAGES,
  REQUESTS,
  ACTIVITY,
}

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
  onUpdateMessagesPushPreference: ((Boolean) -> Unit)? = null,
  onOpenSecurityAlerts: () -> Unit = {},
  onNotificationPermissionPrompted: () -> Unit = {},
  showPermissionBannerIfDisabled: Boolean = false,
  messagingViewModel: InboxMessagesViewModel? = null,
  initialInboxTab: InboxTab? = null,
  onInitialTabConsumed: () -> Unit = {},
  onOpenChat: (conversationId: String, peerUserId: String) -> Unit = { _, _ -> },
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val notificationsState by viewModel.notificationsState.collectAsStateWithLifecycle()
  val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
  var selectedInboxTab by remember(messagingViewModel != null) {
    mutableStateOf(
      if (messagingViewModel == null) InboxTab.ACTIVITY
      else (initialInboxTab ?: InboxTab.MESSAGES)
    )
  }

  LaunchedEffect(initialInboxTab, messagingViewModel) {
    if (messagingViewModel != null && initialInboxTab != null) {
      selectedInboxTab = initialInboxTab
      onInitialTabConsumed()
    }
  }

  val inboxState =
    messagingViewModel?.inboxState?.collectAsStateWithLifecycle()?.value
  val isInboxActionBusy =
    messagingViewModel?.isActionInFlight?.collectAsStateWithLifecycle()?.value ?: false
  val inboxActionError =
    messagingViewModel?.actionError?.collectAsStateWithLifecycle()?.value
  val inboxActionSuccess =
    messagingViewModel?.actionSuccess?.collectAsStateWithLifecycle()?.value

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
      onUpdateMessagesPreference = onUpdateMessagesPushPreference,
      onPermissionPrompted = onNotificationPermissionPrompted,
      onDismiss = { showPushPrefsDialog = false },
    )
  }

  val inboxData = (inboxState as? UiState.Success)?.data
  val activityUnreadCount =
    (notificationsState as? UiState.Success)?.data?.count { !it.read } ?: 0
  val messagesUnreadCount = inboxData?.totalUnreadMessages ?: 0
  val requestsUnreadCount = inboxData?.totalUnreadRequests ?: 0
  val totalUnreadCount =
    if (messagingViewModel != null) {
      activityUnreadCount + messagesUnreadCount + requestsUnreadCount
    } else {
      activityUnreadCount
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
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
            text = stringResource(R.string.notifications_title),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
          )
          if (totalUnreadCount > 0) {
            Surface(
              shape = CircleShape,
              color = VynozaPurplePrimary,
              modifier = Modifier.testTag("notifications_unread_badge"),
            ) {
              Text(
                text = if (totalUnreadCount > 99) "99+" else totalUnreadCount.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
              )
            }
          }
        }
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

      if (messagingViewModel != null) {
        Spacer(modifier = Modifier.height(12.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          InboxSectionTabButton(
            label = stringResource(R.string.inbox_tab_messages),
            badgeCount = messagesUnreadCount,
            selected = selectedInboxTab == InboxTab.MESSAGES,
            onClick = { selectedInboxTab = InboxTab.MESSAGES },
            testTag = "inbox_tab_messages",
            badgeTestTag = "inbox_messages_unread_badge",
            modifier = Modifier.weight(1f),
          )
          InboxSectionTabButton(
            label = stringResource(R.string.inbox_tab_requests),
            badgeCount = inboxData?.requests?.size ?: requestsUnreadCount,
            selected = selectedInboxTab == InboxTab.REQUESTS,
            onClick = { selectedInboxTab = InboxTab.REQUESTS },
            testTag = "inbox_tab_requests",
            badgeTestTag = "inbox_requests_unread_badge",
            modifier = Modifier.weight(1f),
          )
          InboxSectionTabButton(
            label = stringResource(R.string.inbox_tab_activity),
            badgeCount = activityUnreadCount,
            selected = selectedInboxTab == InboxTab.ACTIVITY,
            onClick = { selectedInboxTab = InboxTab.ACTIVITY },
            testTag = "inbox_tab_activity",
            badgeTestTag = "inbox_activity_unread_badge",
            modifier = Modifier.weight(1f),
          )
        }
      }

      if (messagingViewModel == null || selectedInboxTab == InboxTab.ACTIVITY) {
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

      if (!inboxActionError.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(8.dp))
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.9f),
          border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.55f)),
          modifier = Modifier.fillMaxWidth().testTag("inbox_action_error_banner"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = inboxActionError,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
            )
            IconButton(
              onClick = { messagingViewModel.clearFeedback() },
              modifier = Modifier.size(48.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.dismiss),
                tint = MaterialTheme.colorScheme.onErrorContainer,
              )
            }
          }
        }
      } else if (!inboxActionSuccess.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(8.dp))
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSuccess.copy(alpha = 0.16f),
          border = BorderStroke(1.dp, VynozaSuccess.copy(alpha = 0.5f)),
          modifier = Modifier.fillMaxWidth().testTag("inbox_action_success_banner"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = inboxActionSuccess,
              style = MaterialTheme.typography.bodySmall,
              color = VynozaSuccess,
              modifier = Modifier.weight(1f),
            )
            IconButton(
              onClick = { messagingViewModel.clearFeedback() },
              modifier = Modifier.size(48.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.dismiss),
                tint = VynozaSuccess,
              )
            }
          }
        }
      }
    }

    Spacer(modifier = Modifier.height(12.dp))

    if (messagingViewModel != null && selectedInboxTab != InboxTab.ACTIVITY) {
      when (val state = inboxState ?: UiState.Loading) {
        UiState.Loading -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
              color = VynozaPurplePrimary,
              modifier = Modifier.testTag("inbox_messages_loading"),
            )
          }
        }

        is UiState.Error -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            VynozaErrorCard(
              message = state.message,
              onRetry = messagingViewModel::retry,
              modifier = Modifier.testTag("inbox_messages_error_card"),
            )
          }
        }

        is UiState.Success -> {
          if (selectedInboxTab == InboxTab.MESSAGES) {
            val conversations = state.data.messages
            if (conversations.isEmpty()) {
              Box(
                modifier = Modifier.fillMaxSize().testTag("inbox_messages_empty"),
                contentAlignment = Alignment.Center,
              ) {
                VynozaEmptyStateCard(
                  icon = Icons.AutoMirrored.Rounded.Chat,
                  title = stringResource(R.string.inbox_messages_empty_title),
                  subtitle = stringResource(R.string.inbox_messages_empty_subtitle),
                )
              }
            } else {
              LazyColumn(
                modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).testTag("inbox_messages_list"),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                items(conversations, key = { it.conversation.resolvedId() }) { thread ->
                  ConversationThreadRow(
                    thread = thread,
                    isRequest = false,
                    isActionBusy = isInboxActionBusy,
                    onClick = { onOpenChat(thread.conversation.resolvedId(), thread.otherUserId) },
                    onAccept = {},
                    onDecline = {},
                    onBlock = {},
                  )
                }
              }
            }
          } else {
            val requests = state.data.requests
            if (requests.isEmpty()) {
              Box(
                modifier = Modifier.fillMaxSize().testTag("inbox_requests_empty"),
                contentAlignment = Alignment.Center,
              ) {
                VynozaEmptyStateCard(
                  icon = Icons.Rounded.MarkChatUnread,
                  title = stringResource(R.string.inbox_requests_empty_title),
                  subtitle = stringResource(R.string.inbox_requests_empty_subtitle),
                )
              }
            } else {
              LazyColumn(
                modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).testTag("inbox_requests_list"),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                items(requests, key = { "req_${it.conversation.resolvedId()}" }) { thread ->
                  ConversationThreadRow(
                    thread = thread,
                    isRequest = true,
                    isActionBusy = isInboxActionBusy,
                    onClick = { onOpenChat(thread.conversation.resolvedId(), thread.otherUserId) },
                    onAccept = { messagingViewModel.acceptRequest(thread.conversation.resolvedId()) },
                    onDecline = { messagingViewModel.declineRequest(thread.conversation.resolvedId()) },
                    onBlock = { messagingViewModel.blockRequestSender(thread.conversation.resolvedId()) },
                  )
                }
              }
            }
          }
        }
      }
      return@Column
    }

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
                    type == NotificationType.MESSAGE && item.actorId.isNotBlank() -> {
                      val convId = item.targetVideoId?.takeIf { it.isNotBlank() } ?: ""
                      if (convId.isNotBlank()) {
                        onOpenChat(convId, item.actorId)
                      } else {
                        onOpenCreatorProfile(item.actorId)
                      }
                    }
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
private fun InboxSectionTabButton(
  label: String,
  badgeCount: Int,
  selected: Boolean,
  onClick: () -> Unit,
  testTag: String,
  badgeTestTag: String,
  modifier: Modifier = Modifier,
) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(14.dp),
    color = if (selected) VynozaVioletContainer else VynozaSurfaceDeep,
    border = BorderStroke(1.dp, if (selected) VynozaPurplePrimary else VynozaBorderSubtle),
    modifier = modifier.height(48.dp).testTag(testTag),
  ) {
    Row(
      modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
      horizontalArrangement = Arrangement.Center,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
        color = if (selected) VynozaLavenderSoft else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (badgeCount > 0) {
        Spacer(modifier = Modifier.size(6.dp))
        Surface(
          shape = CircleShape,
          color = VynozaPurplePrimary,
          modifier = Modifier.testTag(badgeTestTag),
        ) {
          Text(
            text = if (badgeCount > 99) "99+" else badgeCount.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }
      }
    }
  }
}

@Composable
private fun ConversationThreadRow(
  thread: ConversationThreadItem,
  isRequest: Boolean,
  isActionBusy: Boolean,
  onClick: () -> Unit,
  onAccept: () -> Unit,
  onDecline: () -> Unit,
  onBlock: () -> Unit,
) {
  val convId = thread.conversation.resolvedId()
  val hasUnread = thread.unreadCount > 0L
  val previewText = thread.conversation.lastMessageText.ifBlank { "Tap to open chat" }
  val formattedTime = remember(thread.conversation.lastMessageAtMs) {
    formatConversationTime(thread.conversation.lastMessageAtMs)
  }

  Surface(
    shape = RoundedCornerShape(18.dp),
    color = if (hasUnread) VynozaSurfaceElevated else VynozaSurfaceDeep,
    border = BorderStroke(
      width = 1.dp,
      color = if (hasUnread) VynozaPurplePrimary.copy(alpha = 0.65f) else VynozaBorderSubtle,
    ),
    modifier =
      Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(18.dp))
        .clickable(onClick = onClick)
        .testTag(if (isRequest) "request_row_$convId" else "conversation_row_$convId"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Box {
          VynozaCreatorAvatar(
            displayName = thread.otherDisplayName,
            avatarUrl = thread.otherAvatarUrl,
            size = 48.dp,
          )
          if (thread.isOnline) {
            Box(
              modifier =
                Modifier
                  .align(Alignment.BottomEnd)
                  .size(13.dp)
                  .testTag("conversation_online_dot_${thread.otherUserId}")
                  .clip(CircleShape)
                  .background(VynozaObsidian)
                  .padding(2.dp),
              contentAlignment = Alignment.Center,
            ) {
              Box(
                modifier =
                  Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(VynozaSuccess),
              )
            }
          }
        }

        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(
              modifier = Modifier.weight(1f),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
              Text(
                text = "@${thread.otherUsername}",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = VynozaLavenderSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
              )
              if (thread.otherVerifiedOwner) {
                VynozaVerifiedBadge(
                  size = 15.dp,
                  testTag = "conversation_verified_${thread.otherUserId}",
                )
              }
            }
            if (formattedTime.isNotBlank()) {
              Text(
                text = formattedTime,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
              )
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = previewText,
              style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (hasUnread) FontWeight.SemiBold else FontWeight.Normal,
              ),
              color = if (hasUnread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            if (hasUnread) {
              Spacer(modifier = Modifier.size(8.dp))
              Surface(
                shape = CircleShape,
                color = VynozaPurplePrimary,
                modifier = Modifier.testTag("conversation_unread_$convId"),
              ) {
                Text(
                  text = if (thread.unreadCount > 99) "99+" else thread.unreadCount.toString(),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onPrimary,
                  modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
              }
            }
          }
        }
      }

      if (isRequest) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Button(
            onClick = onAccept,
            enabled = !isActionBusy,
            colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).height(48.dp).testTag("request_accept_$convId"),
          ) {
            Text(stringResource(R.string.chat_request_accept))
          }
          OutlinedButton(
            onClick = onDecline,
            enabled = !isActionBusy,
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).height(48.dp).testTag("request_decline_$convId"),
          ) {
            Text(stringResource(R.string.chat_request_decline))
          }
          OutlinedButton(
            onClick = onBlock,
            enabled = !isActionBusy,
            border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.6f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = VynozaError),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.height(48.dp).testTag("request_block_$convId"),
          ) {
            Text(stringResource(R.string.chat_request_block))
          }
        }
      }
    }
  }
}

private fun formatConversationTime(tsMs: Long): String {
  if (tsMs <= 0L) return ""
  val nowMs = System.currentTimeMillis()
  val diff = (nowMs - tsMs).coerceAtLeast(0L)
  return when {
    diff < 60_000L -> "Just now"
    diff < 3_600_000L -> "${diff / 60_000L}m"
    diff < 86_400_000L -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(tsMs))
    else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(tsMs))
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
      NotificationType.MESSAGE -> Icons.AutoMirrored.Rounded.Chat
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

@Composable
fun GuestInboxScreen(
  onSignInClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .padding(horizontal = 24.dp, vertical = 32.dp)
      .testTag("inbox_guest_screen"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Surface(
      shape = CircleShape,
      color = VynozaPurplePrimary.copy(alpha = 0.2f),
      modifier = Modifier.size(88.dp),
      border = BorderStroke(2.dp, VynozaPurplePrimary),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.Chat,
          contentDescription = null,
          tint = VynozaLavenderSoft,
          modifier = Modifier.size(40.dp),
        )
      }
    }
    Spacer(modifier = Modifier.height(16.dp))
    Text(
      text = stringResource(R.string.notifications_title),
      style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
      color = MaterialTheme.colorScheme.onBackground,
    )
    Spacer(modifier = Modifier.height(12.dp))
    Surface(
      modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp),
      shape = RoundedCornerShape(20.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
    ) {
      Column(
        modifier = Modifier.padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        Text(
          text = stringResource(R.string.auth_prompt_message),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Button(
          onClick = onSignInClick,
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(
            containerColor = VynozaPurplePrimary,
          ),
          modifier = Modifier.fillMaxWidth().height(50.dp).testTag("inbox_guest_signin_button"),
        ) {
          Text(
            text = stringResource(R.string.auth_prompt_signin),
            style = MaterialTheme.typography.titleMedium,
          )
        }
      }
    }
  }
}

