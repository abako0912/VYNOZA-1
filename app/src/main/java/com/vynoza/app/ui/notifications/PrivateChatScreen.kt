package com.vynoza.app.ui.notifications

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.core.model.ConversationFolder
import com.vynoza.app.core.model.DirectMessage
import com.vynoza.app.core.model.MessageDeliveryStatus
import com.vynoza.app.core.model.UiState
import com.vynoza.app.push.VynozaForegroundTracker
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

@Composable
fun PrivateChatScreen(
  viewModel: PrivateChatViewModel,
  onBack: () -> Unit,
  onOpenCreatorProfile: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val draftText by viewModel.draftText.collectAsStateWithLifecycle()
  val isSending by viewModel.isSending.collectAsStateWithLifecycle()
  val isRequestInFlight by viewModel.isRequestActionInFlight.collectAsStateWithLifecycle()
  val actionError by viewModel.actionError.collectAsStateWithLifecycle()
  var showOptionsMenu by remember { mutableStateOf(false) }

  BackHandler(onBack = onBack)

  DisposableEffect(viewModel.conversationId) {
    VynozaForegroundTracker.activeConversationId = viewModel.conversationId
    onDispose {
      if (VynozaForegroundTracker.activeConversationId == viewModel.conversationId) {
        VynozaForegroundTracker.activeConversationId = null
      }
    }
  }

  val chatData = (uiState as? UiState.Success)?.data
  val listState = rememberLazyListState()

  LaunchedEffect(chatData?.messages?.lastOrNull()?.resolvedId()) {
    val count = chatData?.messages?.size ?: 0
    if (count > 0 && !viewModel.uiState.value.let { (it as? UiState.Success)?.data?.isLoadingOlder == true }) {
      listState.animateScrollToItem(count - 1)
    }
  }

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .statusBarsPadding()
        .navigationBarsPadding()
        .imePadding()
        .testTag("private_chat_screen"),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    // Top Bar
    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .widthIn(max = 640.dp)
          .padding(horizontal = 8.dp, vertical = 6.dp)
          .testTag("chat_top_bar"),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onBack,
        modifier = Modifier.size(48.dp).testTag("chat_back_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.public_profile_back),
          tint = MaterialTheme.colorScheme.onBackground,
        )
      }

      Row(
        modifier =
          Modifier
            .weight(1f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = !chatData?.peerUserId.isNullOrBlank()) {
              chatData?.peerUserId?.takeIf { it.isNotBlank() }?.let(onOpenCreatorProfile)
            }
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag("chat_peer_header"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Box {
          VynozaCreatorAvatar(
            displayName = chatData?.peerDisplayName ?: "Creator",
            avatarUrl = chatData?.peerProfile?.avatarUrl,
            size = 40.dp,
          )
          if (chatData?.isPeerOnline == true) {
            Box(
              modifier =
                Modifier
                  .align(Alignment.BottomEnd)
                  .size(11.dp)
                  .clip(CircleShape)
                  .background(VynozaObsidian)
                  .padding(1.5.dp)
                  .clip(CircleShape)
                  .background(VynozaSuccess)
                  .testTag("chat_peer_online_indicator"),
            )
          }
        }
        Column(modifier = Modifier.weight(1f)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = chatData?.peerDisplayName ?: "Chat",
              style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
              color = MaterialTheme.colorScheme.onBackground,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false),
            )
            if (chatData?.peerProfile?.verifiedOwner == true) {
              VynozaVerifiedBadge(
                size = 15.dp,
                testTag = "chat_peer_verified_badge",
              )
            }
          }
          Text(
            text =
              if (chatData?.isPeerOnline == true) {
                stringResource(R.string.inbox_online_label)
              } else {
                "@${chatData?.peerUsername ?: "creator"}"
              },
            style = MaterialTheme.typography.labelSmall,
            color = if (chatData?.isPeerOnline == true) VynozaSuccess else VynozaLavenderSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      if (!chatData?.peerUserId.isNullOrBlank()) {
        Box {
          IconButton(
            onClick = { showOptionsMenu = true },
            modifier = Modifier.size(48.dp).testTag("chat_more_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.MoreVert,
              contentDescription = stringResource(R.string.public_profile_more_options),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          DropdownMenu(
            expanded = showOptionsMenu,
            onDismissRequest = { showOptionsMenu = false },
          ) {
            DropdownMenuItem(
              text = { Text("View Profile") },
              onClick = {
                showOptionsMenu = false
                chatData?.peerUserId?.let(onOpenCreatorProfile)
              },
              modifier = Modifier.testTag("chat_view_profile_menu_item"),
            )
            DropdownMenuItem(
              text = {
                Text(
                  if (chatData?.isBlockedByMe == true) {
                    stringResource(R.string.public_profile_unblock_user)
                  } else {
                    stringResource(R.string.public_profile_block_user)
                  }
                )
              },
              onClick = {
                showOptionsMenu = false
                if (chatData?.isBlockedByMe == true) {
                  viewModel.unblockPeer()
                } else {
                  viewModel.blockSender(onBlocked = onBack)
                }
              },
              modifier = Modifier.testTag("chat_block_menu_item"),
            )
          }
        }
      }
    }

    if (!actionError.isNullOrBlank()) {
      Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.55f)),
        modifier =
          Modifier
            .fillMaxWidth()
            .widthIn(max = 640.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("chat_error_banner"),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = actionError!!,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
          )
          IconButton(
            onClick = viewModel::clearActionError,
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
    }

    when (val state = uiState) {
      UiState.Loading -> {
        Box(
          modifier = Modifier.weight(1f).fillMaxWidth(),
          contentAlignment = Alignment.Center,
        ) {
          CircularProgressIndicator(
            color = VynozaPurplePrimary,
            modifier = Modifier.testTag("chat_loading_indicator"),
          )
        }
      }

      is UiState.Error -> {
        Box(
          modifier = Modifier.weight(1f).fillMaxWidth().padding(20.dp),
          contentAlignment = Alignment.Center,
        ) {
          VynozaErrorCard(
            message = state.message,
            onRetry = viewModel::retry,
          )
        }
      }

      is UiState.Success -> {
        val data = state.data

        if (data.folder == ConversationFolder.REQUESTS) {
          Surface(
            shape = RoundedCornerShape(18.dp),
            color = VynozaSurfaceElevated,
            border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.55f)),
            modifier =
              Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag("chat_request_banner"),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Text(
                text = stringResource(R.string.chat_request_banner_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = VynozaLavenderSoft,
              )
              Text(
                text = stringResource(R.string.chat_request_banner_body, data.peerUsername),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Button(
                  onClick = viewModel::acceptRequest,
                  enabled = !isRequestInFlight,
                  colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
                  shape = RoundedCornerShape(12.dp),
                  modifier = Modifier.weight(1f).height(48.dp).testTag("chat_request_accept_button"),
                ) {
                  Text(stringResource(R.string.chat_request_accept))
                }
                OutlinedButton(
                  onClick = { viewModel.declineRequest(onDeclined = onBack) },
                  enabled = !isRequestInFlight,
                  border = BorderStroke(1.dp, VynozaBorderSubtle),
                  shape = RoundedCornerShape(12.dp),
                  modifier = Modifier.weight(1f).height(48.dp).testTag("chat_request_decline_button"),
                ) {
                  Text(stringResource(R.string.chat_request_decline))
                }
                OutlinedButton(
                  onClick = { viewModel.blockSender(onBlocked = onBack) },
                  enabled = !isRequestInFlight,
                  border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.6f)),
                  colors = ButtonDefaults.outlinedButtonColors(contentColor = VynozaError),
                  shape = RoundedCornerShape(12.dp),
                  modifier = Modifier.height(48.dp).testTag("chat_request_block_button"),
                ) {
                  Text(stringResource(R.string.chat_request_block))
                }
              }
            }
          }
        }

        Box(
          modifier = Modifier.weight(1f).fillMaxWidth().widthIn(max = 640.dp),
        ) {
          if (data.messages.isEmpty()) {
            Box(
              modifier = Modifier.fillMaxSize().padding(20.dp).testTag("chat_empty_state"),
              contentAlignment = Alignment.Center,
            ) {
              VynozaEmptyStateCard(
                icon = Icons.Rounded.ChatBubbleOutline,
                title = stringResource(R.string.chat_empty_title),
                subtitle = stringResource(R.string.chat_empty_subtitle, data.peerUsername),
              )
            }
          } else {
            LazyColumn(
              state = listState,
              modifier = Modifier.fillMaxSize().testTag("chat_messages_list"),
              contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              if (data.hasMoreHistory) {
                item(key = "load_older_header") {
                  Box(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    contentAlignment = Alignment.Center,
                  ) {
                    if (data.isLoadingOlder) {
                      CircularProgressIndicator(
                        color = VynozaPurplePrimary,
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                      )
                    } else {
                      TextButton(
                        onClick = viewModel::loadOlderMessages,
                        modifier = Modifier.height(48.dp).testTag("chat_load_older_button"),
                      ) {
                        Text(
                          text = stringResource(R.string.chat_load_older),
                          color = VynozaLavenderSoft,
                        )
                      }
                    }
                  }
                }
              }

              items(data.messages, key = { it.resolvedId() }) { message ->
                val isOwn = message.senderId == viewModel.currentUserId
                val status =
                  message.effectiveStatus(
                    currentUserId = viewModel.currentUserId,
                    otherDeliveredAtMs = data.otherDeliveredAtMs,
                    otherReadAtMs = data.otherReadAtMs,
                  )
                ChatMessageBubble(
                  message = message,
                  isOwnMessage = isOwn,
                  deliveryStatus = status,
                )
              }
            }
          }
        }

        if (!data.canSend) {
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = VynozaSurfaceElevated,
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            modifier =
              Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag("chat_restricted_banner"),
          ) {
            Row(
              modifier = Modifier.padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Block,
                contentDescription = null,
                tint = VynozaLavenderSoft,
                modifier = Modifier.size(20.dp),
              )
              Text(
                text = data.restrictionReason ?: "You cannot send messages in this conversation.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
              )
              if (data.isBlockedByMe) {
                OutlinedButton(
                  onClick = viewModel::unblockPeer,
                  enabled = !isRequestInFlight,
                  modifier = Modifier.height(48.dp).testTag("chat_unblock_button"),
                ) {
                  Text(stringResource(R.string.public_profile_unblock_user))
                }
              }
            }
          }
        } else {
          Row(
            modifier =
              Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("chat_composer_bar"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            OutlinedTextField(
              value = draftText,
              onValueChange = viewModel::onDraftChanged,
              placeholder = {
                Text(
                  text = stringResource(R.string.chat_input_placeholder),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              },
              maxLines = 4,
              shape = RoundedCornerShape(22.dp),
              colors =
                OutlinedTextFieldDefaults.colors(
                  focusedContainerColor = VynozaSurfaceDeep,
                  unfocusedContainerColor = VynozaSurfaceDeep,
                  focusedBorderColor = VynozaPurplePrimary,
                  unfocusedBorderColor = VynozaBorderSubtle,
                  focusedTextColor = MaterialTheme.colorScheme.onSurface,
                  unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                ),
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
              keyboardActions = KeyboardActions(onSend = { viewModel.sendMessage() }),
              modifier = Modifier.weight(1f).testTag("chat_message_input"),
            )

            val canTapSend = draftText.trim().isNotEmpty() && !isSending
            Surface(
              shape = CircleShape,
              color = if (canTapSend) VynozaPurplePrimary else VynozaSurfaceElevated,
              modifier = Modifier.size(48.dp),
            ) {
              IconButton(
                onClick = viewModel::sendMessage,
                enabled = canTapSend,
                modifier = Modifier.size(48.dp).testTag("chat_send_button"),
              ) {
                if (isSending) {
                  CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                  )
                } else {
                  Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = stringResource(R.string.chat_send_cd),
                    tint =
                      if (canTapSend) MaterialTheme.colorScheme.onPrimary
                      else MaterialTheme.colorScheme.onSurfaceVariant,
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

@Composable
private fun ChatMessageBubble(
  message: DirectMessage,
  isOwnMessage: Boolean,
  deliveryStatus: MessageDeliveryStatus,
) {
  val msgId = message.resolvedId()
  val formattedTime = remember(message.createdAtMs, message.createdAt) {
    val ms = message.createdAtMs.takeIf { it > 0L } ?: (message.createdAt?.toDate()?.time ?: 0L)
    if (ms > 0L) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms)) else ""
  }

  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = if (isOwnMessage) Arrangement.End else Arrangement.Start,
  ) {
    Surface(
      shape =
        RoundedCornerShape(
          topStart = 18.dp,
          topEnd = 18.dp,
          bottomStart = if (isOwnMessage) 18.dp else 4.dp,
          bottomEnd = if (isOwnMessage) 4.dp else 18.dp,
        ),
      color = if (isOwnMessage) VynozaVioletContainer else VynozaSurfaceElevated,
      border =
        BorderStroke(
          width = 1.dp,
          color = if (isOwnMessage) VynozaPurplePrimary.copy(alpha = 0.6f) else VynozaBorderSubtle,
        ),
      modifier = Modifier.widthIn(max = 310.dp).testTag("chat_message_bubble_$msgId"),
    ) {
      Column(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(
          text = message.text,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Row(
          modifier = Modifier.align(Alignment.End),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          if (formattedTime.isNotBlank()) {
            Text(
              text = formattedTime,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          if (isOwnMessage) {
            val statusIcon =
              when (deliveryStatus) {
                MessageDeliveryStatus.SENT -> Icons.Rounded.Check
                MessageDeliveryStatus.DELIVERED,
                MessageDeliveryStatus.READ -> Icons.Rounded.DoneAll
              }
            val statusTint =
              when (deliveryStatus) {
                MessageDeliveryStatus.READ -> VynozaLavenderSoft
                MessageDeliveryStatus.DELIVERED -> MaterialTheme.colorScheme.onSurfaceVariant
                MessageDeliveryStatus.SENT -> MaterialTheme.colorScheme.onSurfaceVariant
              }
            val statusLabel =
              when (deliveryStatus) {
                MessageDeliveryStatus.SENT -> stringResource(R.string.chat_status_sent)
                MessageDeliveryStatus.DELIVERED -> stringResource(R.string.chat_status_delivered)
                MessageDeliveryStatus.READ -> stringResource(R.string.chat_status_read)
              }
            Icon(
              imageVector = statusIcon,
              contentDescription = statusLabel,
              tint = statusTint,
              modifier = Modifier.size(14.dp),
            )
            Text(
              text = statusLabel,
              style = MaterialTheme.typography.labelSmall,
              color = statusTint,
              modifier = Modifier.testTag("chat_message_status_$msgId"),
            )
          }
        }
      }
    }
  }
}
