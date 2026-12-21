package com.vynoza.app.ui.notifications

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.firestore.FirebaseFirestoreException
import com.vynoza.app.core.model.ConversationFolder
import com.vynoza.app.core.model.ConversationThreadItem
import com.vynoza.app.core.model.DirectMessagingContracts
import com.vynoza.app.core.model.UiState
import com.vynoza.app.data.repository.MessagingSource
import com.vynoza.app.data.repository.VynozaUserSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

data class InboxThreadsUiData(
  val messages: List<ConversationThreadItem> = emptyList(),
  val requests: List<ConversationThreadItem> = emptyList(),
  val totalUnreadMessages: Int = 0,
  val totalUnreadRequests: Int = 0,
) {
  val totalUnreadCombined: Int
    get() = totalUnreadMessages + totalUnreadRequests
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class InboxMessagesViewModel(
  private val messagingRepository: MessagingSource,
  private val userRepository: VynozaUserSource,
  private val currentUserId: String,
  private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
  private val loadTimeoutMs: Long = DEFAULT_LOAD_TIMEOUT_MS,
) : ViewModel() {

  private val _refreshCounter = MutableStateFlow(0)
  private val _isActionInFlight = MutableStateFlow(false)
  val isActionInFlight: StateFlow<Boolean> = _isActionInFlight.asStateFlow()

  private val _actionError = MutableStateFlow<String?>(null)
  val actionError: StateFlow<String?> = _actionError.asStateFlow()

  private val _actionSuccess = MutableStateFlow<String?>(null)
  val actionSuccess: StateFlow<String?> = _actionSuccess.asStateFlow()

  val inboxState: StateFlow<UiState<InboxThreadsUiData>> =
    _refreshCounter.flatMapLatest {
      channelFlow {
        send(UiState.Loading)
        val hasSettled = AtomicBoolean(false)

        val conversationsStream =
          messagingRepository
            .observeConversations(currentUserId)
            .onEach { conversations ->
              val peerIds =
                conversations
                  .mapNotNull { conv -> conv.otherUserId(currentUserId).takeIf { it.isNotBlank() } }
                  .distinct()
              if (peerIds.isNotEmpty()) {
                viewModelScope.launch {
                  runCatching { userRepository.prefetchPublicProfiles(peerIds) }
                }
              }
            }

        val safeBlockedStream =
          userRepository
            .observeBlockedUsers(currentUserId)
            .catch { emit(emptyList()) }
            .onStart { emit(emptyList()) }

        var collectJob: kotlinx.coroutines.Job? = null
        val timeoutJob =
          if (loadTimeoutMs > 0L) {
            launch {
              delay(loadTimeoutMs)
              if (hasSettled.compareAndSet(false, true)) {
                collectJob?.cancel()
                send(
                  UiState.Error(
                    "Messages are taking too long to load. Check your connection and tap Retry."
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
              combine(
                conversationsStream,
                userRepository.observeCachedProfiles(),
                safeBlockedStream,
              ) { conversations, cachedProfiles, blockedAccounts ->
                val blockedIds = blockedAccounts.mapTo(mutableSetOf()) { it.blockedUserId }
                val nowMs = nowMsProvider()

                val threads =
                  conversations.mapNotNull { conv ->
                    val peerId = conv.otherUserId(currentUserId)
                    if (peerId.isBlank() || peerId in blockedIds) {
                      return@mapNotNull null
                    }
                    val folder = conv.folderFor(currentUserId)
                    if (folder == ConversationFolder.DECLINED) {
                      return@mapNotNull null
                    }
                    val peerProfile = cachedProfiles[peerId]
                    val username = peerProfile?.username?.takeIf { it.isNotBlank() } ?: "creator"
                    val displayName = peerProfile?.displayName?.takeIf { it.isNotBlank() } ?: "@$username"
                    val lastActiveMs = peerProfile?.lastActiveAt?.toDate()?.time
                    val isOnline = DirectMessagingContracts.isUserOnline(peerProfile?.lastActiveAt, nowMs)
                    ConversationThreadItem(
                      conversation = conv,
                      otherUserId = peerId,
                      otherUsername = username,
                      otherDisplayName = displayName,
                      otherAvatarUrl = peerProfile?.avatarUrl,
                      otherVerifiedOwner = peerProfile?.verifiedOwner == true,
                      isOnline = isOnline,
                      lastActiveAtMs = lastActiveMs,
                      folder = folder,
                      unreadCount = conv.unreadCountFor(currentUserId),
                      isBlocked = false,
                    )
                  }

                val messagesList =
                  threads
                    .filter { it.folder == ConversationFolder.MESSAGES }
                    .sortedByDescending { it.conversation.lastMessageAtMs }
                val requestsList =
                  threads
                    .filter { it.folder == ConversationFolder.REQUESTS }
                    .sortedByDescending { it.conversation.lastMessageAtMs }

                val unreadMsgs = messagesList.sumOf { it.unreadCount }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val unreadReqs = requestsList.sumOf { it.unreadCount }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

                UiState.Success(
                  InboxThreadsUiData(
                    messages = messagesList,
                    requests = requestsList,
                    totalUnreadMessages = unreadMsgs,
                    totalUnreadRequests = unreadReqs,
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
                Log.w(TAG, "Failed observing inbox conversations", firestoreError ?: err)
                send(UiState.Error(mapInboxErrorMessage(firestoreError, err)))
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

  val totalUnreadCount: StateFlow<Int> =
    inboxState
      .map { state -> (state as? UiState.Success)?.data?.totalUnreadCombined ?: 0 }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = 0,
      )

  fun retry() {
    _actionError.value = null
    _refreshCounter.value += 1
  }

  fun acceptRequest(conversationId: String) {
    respondToRequest(
      conversationId = conversationId,
      action = "accept",
      successMsg = "Message request accepted.",
    )
  }

  fun declineRequest(conversationId: String) {
    respondToRequest(
      conversationId = conversationId,
      action = "decline",
      successMsg = "Message request declined.",
    )
  }

  fun blockRequestSender(conversationId: String) {
    respondToRequest(
      conversationId = conversationId,
      action = "block",
      successMsg = "User blocked and conversation removed.",
    )
  }

  private fun respondToRequest(
    conversationId: String,
    action: String,
    successMsg: String,
  ) {
    if (_isActionInFlight.value || conversationId.isBlank()) return
    _isActionInFlight.value = true
    _actionError.value = null
    _actionSuccess.value = null

    viewModelScope.launch {
      try {
        messagingRepository.respondToRequest(
          currentUserId = currentUserId,
          conversationId = conversationId,
          action = action,
        ).onSuccess {
          _actionSuccess.value = successMsg
        }.onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update message request."
        }
      } finally {
        _isActionInFlight.value = false
      }
    }
  }

  fun clearFeedback() {
    _actionError.value = null
    _actionSuccess.value = null
  }

  private fun mapInboxErrorMessage(
    firestoreError: FirebaseFirestoreException?,
    rawError: Throwable,
  ): String =
    when (firestoreError?.code) {
      FirebaseFirestoreException.Code.PERMISSION_DENIED ->
        "Private messaging is currently unavailable or restricted. Please try again shortly."
      FirebaseFirestoreException.Code.FAILED_PRECONDITION ->
        "Messaging backend is still initializing. Tap Retry in a moment."
      FirebaseFirestoreException.Code.UNAVAILABLE,
      FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
        "Unable to reach the messaging service. Check your connection and tap Retry."
      else ->
        (firestoreError ?: rawError).localizedMessage?.takeIf { it.isNotBlank() }
          ?: "Failed to load inbox messages."
    }

  companion object {
    private const val TAG = "InboxMessagesVM"
    private const val STOP_TIMEOUT_MILLIS = 5000L
    const val DEFAULT_LOAD_TIMEOUT_MS = 10_000L
  }
}
