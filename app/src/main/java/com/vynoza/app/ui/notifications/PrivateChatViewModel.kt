package com.vynoza.app.ui.notifications

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.firestore.FirebaseFirestoreException
import com.vynoza.app.core.model.ConversationFolder
import com.vynoza.app.core.model.DirectConversation
import com.vynoza.app.core.model.DirectMessage
import com.vynoza.app.core.model.DirectMessagingContracts
import com.vynoza.app.core.model.MessagePrivacy
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.data.repository.MessagingRejectedException
import com.vynoza.app.data.repository.MessagingSource
import com.vynoza.app.data.repository.VynozaUserSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

data class PrivateChatUiData(
  val conversationId: String,
  val peerUserId: String,
  val peerProfile: UserPublicProfile? = null,
  val peerUsername: String = "creator",
  val peerDisplayName: String = "Creator",
  val isPeerOnline: Boolean = false,
  val conversation: DirectConversation? = null,
  val messages: List<DirectMessage> = emptyList(),
  val folder: ConversationFolder = ConversationFolder.MESSAGES,
  val isBlockedByMe: Boolean = false,
  val canSend: Boolean = true,
  val restrictionReason: String? = null,
  val hasMoreHistory: Boolean = false,
  val isLoadingOlder: Boolean = false,
  val otherDeliveredAtMs: Long = 0L,
  val otherReadAtMs: Long = 0L,
)

@OptIn(ExperimentalCoroutinesApi::class)
class PrivateChatViewModel(
  private val messagingRepository: MessagingSource,
  private val userRepository: VynozaUserSource,
  val currentUserId: String,
  val conversationId: String,
  private val initialPeerUserId: String = "",
  private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
  private val loadTimeoutMs: Long = DEFAULT_LOAD_TIMEOUT_MS,
) : ViewModel() {

  private val _refreshCounter = MutableStateFlow(0)
  private val _olderMessages = MutableStateFlow<List<DirectMessage>>(emptyList())
  private val _hasMoreOlderOverride = MutableStateFlow<Boolean?>(null)
  private val _isLoadingOlder = MutableStateFlow(false)
  private val _draftText = MutableStateFlow("")
  val draftText: StateFlow<String> = _draftText.asStateFlow()

  private val _isSending = MutableStateFlow(false)
  val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

  private val _isRequestActionInFlight = MutableStateFlow(false)
  val isRequestActionInFlight: StateFlow<Boolean> = _isRequestActionInFlight.asStateFlow()

  private val _actionError = MutableStateFlow<String?>(null)
  val actionError: StateFlow<String?> = _actionError.asStateFlow()

  private val _serverCanSend = MutableStateFlow(true)
  private val _serverRestrictionReason = MutableStateFlow<String?>(null)

  private val resolvedPeerIdFlow = MutableStateFlow(initialPeerUserId.trim())
  private var lastDeliveredAckMs: Long = 0L
  private var lastReadAckMs: Long = 0L
  private var didAttemptOpen = false

  private val peerProfileFlow =
    resolvedPeerIdFlow.flatMapLatest { peerId ->
      if (peerId.isBlank()) {
        flowOf(null)
      } else {
        userRepository.observePublicProfile(peerId).catch { emit(null) }
      }
    }

  private val peerFollowsMeFlow =
    resolvedPeerIdFlow.flatMapLatest { peerId ->
      if (peerId.isBlank()) {
        flowOf(false)
      } else {
        userRepository.observeFollowers(currentUserId).map { followers ->
          followers.any { it.followerId == peerId || it.id == peerId }
        }.catch { emit(false) }
          .onStart { emit(false) }
      }
    }

  private val safeBlockedUsersFlow =
    userRepository
      .observeBlockedUsers(currentUserId)
      .catch { emit(emptyList()) }
      .onStart { emit(emptyList()) }

  val uiState: StateFlow<UiState<PrivateChatUiData>> =
    _refreshCounter.flatMapLatest {
      channelFlow {
        send(UiState.Loading)
        val hasSettled = AtomicBoolean(false)
        var collectJob: kotlinx.coroutines.Job? = null
        val timeoutJob =
          if (loadTimeoutMs > 0L) {
            launch {
              delay(loadTimeoutMs)
              if (hasSettled.compareAndSet(false, true)) {
                collectJob?.cancel()
                send(
                  UiState.Error(
                    "Conversation is taking too long to load. Check your connection and tap Retry."
                  )
                )
              }
            }
          } else {
            null
          }

        collectJob =
          launch {
            try {
              val conversationAndMessages =
                messagingRepository
                  .observeConversations(currentUserId)
                  .map { list -> list.firstOrNull { it.resolvedId() == conversationId } }
                  .flatMapLatest { conv ->
                    if (conv == null) {
                      flowOf(null to emptyList())
                    } else {
                      messagingRepository
                        .observeMessages(
                          conversationId = conversationId,
                          limit = DirectMessagingContracts.MESSAGES_PAGE_SIZE,
                        )
                        .map { msgs -> conv to msgs }
                    }
                  }

              combine(
                combine(
                  conversationAndMessages,
                  _olderMessages,
                  _hasMoreOlderOverride,
                  _isLoadingOlder,
                ) { (conv, liveMsgs), olderMsgs, hasMoreOverride, isLoadingOlder ->
                  ChatMessagesBundle(conv, liveMsgs, olderMsgs, hasMoreOverride, isLoadingOlder)
                },
                combine(
                  peerProfileFlow.onStart { emit(null) },
                  safeBlockedUsersFlow,
                  peerFollowsMeFlow,
                  _serverCanSend,
                  _serverRestrictionReason,
                ) { peerProfile, blockedList, peerFollowsMe, serverCanSend, serverRestriction ->
                  ChatPolicyBundle(
                    peerProfile = peerProfile,
                    blockedIds = blockedList.mapTo(mutableSetOf()) { it.blockedUserId },
                    peerFollowsMe = peerFollowsMe,
                    serverCanSend = serverCanSend,
                    serverRestrictionReason = serverRestriction,
                  )
                },
              ) { msgBundle, policyBundle ->
                val conv = msgBundle.conversation
                val detectedPeerId =
                  resolvedPeerIdFlow.value.ifBlank { conv?.otherUserId(currentUserId).orEmpty() }
                if (detectedPeerId.isNotBlank() && resolvedPeerIdFlow.value != detectedPeerId) {
                  resolvedPeerIdFlow.value = detectedPeerId
                }

                if (!didAttemptOpen && detectedPeerId.isNotBlank()) {
                  didAttemptOpen = true
                  ensureConversationPolicyChecked(detectedPeerId)
                }

                val mergedById = linkedMapOf<String, DirectMessage>()
                msgBundle.olderMessages.forEach { msg ->
                  mergedById[msg.resolvedId()] = msg
                }
                msgBundle.liveMessages.forEach { msg ->
                  mergedById[msg.resolvedId()] = msg
                }
                val allMessages = mergedById.values.sortedBy { it.createdAtMs }

                val hasMore =
                  msgBundle.hasMoreOverride
                    ?: (msgBundle.liveMessages.size.toLong() >= DirectMessagingContracts.MESSAGES_PAGE_SIZE)

                val peerProfile = policyBundle.peerProfile
                val peerUsername = peerProfile?.username?.takeIf { it.isNotBlank() } ?: "creator"
                val peerDisplayName = peerProfile?.displayName?.takeIf { it.isNotBlank() } ?: "@$peerUsername"
                val isPeerOnline = DirectMessagingContracts.isUserOnline(peerProfile?.lastActiveAt, nowMsProvider())
                val isBlockedByMe = detectedPeerId.isNotBlank() && detectedPeerId in policyBundle.blockedIds
                val myFolder = conv?.folderFor(currentUserId) ?: ConversationFolder.MESSAGES
                val peerFolder =
                  if (detectedPeerId.isNotBlank()) conv?.folderFor(detectedPeerId) ?: ConversationFolder.MESSAGES
                  else ConversationFolder.MESSAGES
                val privacy = MessagePrivacy.fromWire(peerProfile?.messagePrivacy)

                val localRestriction: String? =
                  when {
                    isBlockedByMe -> "You blocked @$peerUsername. Unblock to resume messaging."
                    peerFolder == ConversationFolder.DECLINED -> "@$peerUsername declined your message request."
                    privacy == MessagePrivacy.NOBODY -> "@$peerUsername does not accept private messages."
                    privacy == MessagePrivacy.FOLLOWING && !policyBundle.peerFollowsMe ->
                      "Only people @$peerUsername follows can send them messages."
                    !policyBundle.serverCanSend ->
                      policyBundle.serverRestrictionReason ?: "Messaging is currently restricted."
                    else -> null
                  }

                acknowledgeReceiptsIfNeeded(conv = conv, messages = allMessages)

                UiState.Success(
                  PrivateChatUiData(
                    conversationId = conversationId,
                    peerUserId = detectedPeerId,
                    peerProfile = peerProfile,
                    peerUsername = peerUsername,
                    peerDisplayName = peerDisplayName,
                    isPeerOnline = isPeerOnline,
                    conversation = conv,
                    messages = allMessages,
                    folder = myFolder,
                    isBlockedByMe = isBlockedByMe,
                    canSend = localRestriction == null && myFolder != ConversationFolder.DECLINED,
                    restrictionReason = localRestriction,
                    hasMoreHistory = hasMore && allMessages.isNotEmpty(),
                    isLoadingOlder = msgBundle.isLoadingOlder,
                    otherDeliveredAtMs = conv?.otherDeliveredAtMs(currentUserId) ?: 0L,
                    otherReadAtMs = conv?.otherReadAtMs(currentUserId) ?: 0L,
                  )
                )
              }.collect { successState ->
                hasSettled.set(true)
                timeoutJob?.cancel()
                send(successState)
              }
            } catch (err: Throwable) {
              val firestoreError =
                generateSequence(err) { it.cause }
                  .filterIsInstance<FirebaseFirestoreException>()
                  .firstOrNull()
              if (firestoreError == null && err is CancellationException) {
                throw err
              }
              if (hasSettled.compareAndSet(false, true) || firestoreError != null || err !is CancellationException) {
                timeoutJob?.cancel()
                Log.w(TAG, "Error observing private chat $conversationId", firestoreError ?: err)
                val friendlyMsg =
                  when (firestoreError?.code) {
                    FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                      "Private chat is currently unavailable or restricted. Please try again shortly."
                    FirebaseFirestoreException.Code.UNAVAILABLE,
                    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                      "Unable to reach the messaging service. Check your connection and tap Retry."
                    else ->
                      (firestoreError ?: err).localizedMessage ?: "Failed to load conversation."
                  }
                send(UiState.Error(friendlyMsg))
              }
            }
          }
      }
    }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading,
      )

  init {
    val cleanPeer = initialPeerUserId.trim()
    if (cleanPeer.isNotBlank()) {
      didAttemptOpen = true
      ensureConversationPolicyChecked(cleanPeer)
    }
  }

  private fun ensureConversationPolicyChecked(peerId: String) {
    viewModelScope.launch {
      messagingRepository.openConversation(currentUserId, peerId)
        .onSuccess { outcome ->
          _serverCanSend.value = outcome.canSend
          _serverRestrictionReason.value = outcome.restrictionMessage
        }
        .onFailure { err ->
          if (err is MessagingRejectedException) {
            _serverCanSend.value = false
            _serverRestrictionReason.value = err.message
          }
        }
    }
  }

  private fun acknowledgeReceiptsIfNeeded(
    conv: DirectConversation?,
    messages: List<DirectMessage>,
  ) {
    val incomingMaxMs =
      messages
        .filter { it.senderId != currentUserId }
        .maxOfOrNull { it.createdAtMs.takeIf { ts -> ts > 0L } ?: (it.createdAt?.toDate()?.time ?: 0L) }
        ?: 0L
    val convUnread = conv?.unreadCountFor(currentUserId) ?: 0L
    val convLastMs = conv?.lastMessageAtMs ?: 0L
    val targetMs = maxOf(incomingMaxMs, if (convUnread > 0L) convLastMs else 0L)
    if (targetMs <= 0L) return

    val shouldSendRead = targetMs > lastReadAckMs || convUnread > 0L
    if (!shouldSendRead && targetMs <= lastDeliveredAckMs) return

    if (targetMs > lastDeliveredAckMs) {
      lastDeliveredAckMs = targetMs
    }
    if (shouldSendRead) {
      lastReadAckMs = maxOf(lastReadAckMs, targetMs)
      viewModelScope.launch {
        messagingRepository.markRead(
          currentUserId = currentUserId,
          conversationId = conversationId,
          upToMs = targetMs,
        )
      }
    }
  }

  fun onDraftChanged(text: String) {
    if (text.length <= DirectMessagingContracts.MAX_MESSAGE_LENGTH) {
      _draftText.value = text
    } else {
      _draftText.value = text.take(DirectMessagingContracts.MAX_MESSAGE_LENGTH)
    }
  }

  fun sendMessage() {
    val data = (uiState.value as? UiState.Success)?.data ?: return
    val text = _draftText.value.trim()
    if (text.isEmpty() || _isSending.value || !data.canSend || data.peerUserId.isBlank()) {
      return
    }
    _isSending.value = true
    _actionError.value = null

    viewModelScope.launch {
      try {
        messagingRepository.sendMessage(
          currentUserId = currentUserId,
          recipientId = data.peerUserId,
          text = text,
          conversationId = conversationId,
        ).onSuccess {
          _draftText.value = ""
        }.onFailure { err ->
          if (err is MessagingRejectedException && err.code in POLICY_LOCKOUT_CODES) {
            _serverCanSend.value = false
            _serverRestrictionReason.value = err.message
          }
          _actionError.value = err.localizedMessage ?: "Failed to send message."
        }
      } finally {
        _isSending.value = false
      }
    }
  }

  fun loadOlderMessages() {
    val data = (uiState.value as? UiState.Success)?.data ?: return
    if (_isLoadingOlder.value || !data.hasMoreHistory) return
    val oldestMs = data.messages.minOfOrNull { it.createdAtMs } ?: return
    if (oldestMs <= 0L) return

    _isLoadingOlder.value = true
    viewModelScope.launch {
      try {
        messagingRepository.loadOlderMessages(
          conversationId = conversationId,
          beforeCreatedAtMs = oldestMs,
          pageSize = DirectMessagingContracts.MESSAGES_PAGE_SIZE,
        ).onSuccess { loaded ->
          val combined =
            (_olderMessages.value + loaded)
              .associateBy { it.resolvedId() }
              .values
              .sortedBy { it.createdAtMs }
          _olderMessages.value = combined
          _hasMoreOlderOverride.value = loaded.size.toLong() >= DirectMessagingContracts.MESSAGES_PAGE_SIZE
        }.onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Could not load earlier messages."
        }
      } finally {
        _isLoadingOlder.value = false
      }
    }
  }

  fun acceptRequest() = respondToRequest("accept")

  fun declineRequest(onDeclined: () -> Unit = {}) = respondToRequest("decline", onDeclined)

  fun blockSender(onBlocked: () -> Unit = {}) {
    val data = (uiState.value as? UiState.Success)?.data ?: return
    if (data.conversation != null) {
      respondToRequest("block", onBlocked)
    } else if (data.peerProfile != null && !_isRequestActionInFlight.value) {
      _isRequestActionInFlight.value = true
      viewModelScope.launch {
        try {
          userRepository.blockUser(currentUserId, data.peerProfile)
            .onSuccess { onBlocked() }
            .onFailure { err -> _actionError.value = err.localizedMessage ?: "Failed to block user." }
        } finally {
          _isRequestActionInFlight.value = false
        }
      }
    }
  }

  fun unblockPeer() {
    val data = (uiState.value as? UiState.Success)?.data ?: return
    if (data.peerUserId.isBlank() || _isRequestActionInFlight.value) return
    _isRequestActionInFlight.value = true
    _actionError.value = null
    viewModelScope.launch {
      try {
        userRepository.unblockUser(currentUserId, data.peerUserId)
          .onSuccess {
            _serverCanSend.value = true
            _serverRestrictionReason.value = null
            ensureConversationPolicyChecked(data.peerUserId)
          }
          .onFailure { err ->
            _actionError.value = err.localizedMessage ?: "Failed to unblock user."
          }
      } finally {
        _isRequestActionInFlight.value = false
      }
    }
  }

  private fun respondToRequest(action: String, onDone: () -> Unit = {}) {
    if (_isRequestActionInFlight.value) return
    _isRequestActionInFlight.value = true
    _actionError.value = null
    viewModelScope.launch {
      try {
        messagingRepository.respondToRequest(
          currentUserId = currentUserId,
          conversationId = conversationId,
          action = action,
        ).onSuccess {
          onDone()
        }.onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update request."
        }
      } finally {
        _isRequestActionInFlight.value = false
      }
    }
  }

  fun retry() {
    _actionError.value = null
    _refreshCounter.value += 1
    resolvedPeerIdFlow.value.takeIf { it.isNotBlank() }?.let(::ensureConversationPolicyChecked)
  }

  fun clearActionError() {
    _actionError.value = null
  }

  private data class ChatMessagesBundle(
    val conversation: DirectConversation?,
    val liveMessages: List<DirectMessage>,
    val olderMessages: List<DirectMessage>,
    val hasMoreOverride: Boolean?,
    val isLoadingOlder: Boolean,
  )

  private data class ChatPolicyBundle(
    val peerProfile: UserPublicProfile?,
    val blockedIds: Set<String>,
    val peerFollowsMe: Boolean,
    val serverCanSend: Boolean,
    val serverRestrictionReason: String?,
  )

  companion object {
    private const val TAG = "PrivateChatVM"
    private const val STOP_TIMEOUT_MILLIS = 5000L
    const val DEFAULT_LOAD_TIMEOUT_MS = 10_000L
    private val POLICY_LOCKOUT_CODES =
      setOf(
        "user_blocked",
        "message_request_declined",
        "recipient_messages_nobody",
        "recipient_messages_following_only",
      )
  }
}
