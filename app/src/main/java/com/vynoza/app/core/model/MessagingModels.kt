package com.vynoza.app.core.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import java.security.MessageDigest

enum class MessagePrivacy(
  val wireValue: String,
  val label: String,
  val description: String,
) {
  EVERYONE("everyone", "Everyone", "Messages from people you don't follow appear in Message Requests"),
  FOLLOWING("following", "People I follow", "Only accounts you follow can message you directly"),
  NOBODY("nobody", "Nobody", "Disable new incoming private messages from everyone");

  companion object {
    fun fromWire(raw: String?): MessagePrivacy =
      entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() } ?: EVERYONE
  }
}

enum class ConversationFolder(val wireValue: String) {
  MESSAGES("messages"),
  REQUESTS("requests"),
  DECLINED("declined");

  companion object {
    fun fromWire(raw: String?): ConversationFolder =
      entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() } ?: MESSAGES
  }
}

enum class MessageDeliveryStatus(
  val wireValue: String,
  val label: String,
) {
  SENT("sent", "Sent"),
  DELIVERED("delivered", "Delivered"),
  READ("read", "Read");

  companion object {
    fun fromWire(raw: String?): MessageDeliveryStatus =
      entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() } ?: SENT
  }
}

@Keep
@IgnoreExtraProperties
data class DirectConversation(
  @DocumentId val id: String = "",
  val conversationId: String = "",
  val participantIds: List<String> = emptyList(),
  val initiatorId: String = "",
  val recipientId: String = "",
  val folderByUser: Map<String, String> = emptyMap(),
  val unreadCountByUser: Map<String, Long> = emptyMap(),
  val lastDeliveredAtMsByUser: Map<String, Long> = emptyMap(),
  val lastReadAtMsByUser: Map<String, Long> = emptyMap(),
  val lastMessageId: String? = null,
  val lastMessageText: String = "",
  val lastMessageSenderId: String = "",
  val lastMessageAtMs: Long = 0L,
  @ServerTimestamp val lastMessageAt: Timestamp? = null,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
) {
  fun resolvedId(): String = conversationId.ifBlank { id }

  fun otherUserId(currentUserId: String): String =
    participantIds.firstOrNull { it != currentUserId }.orEmpty()

  fun folderFor(userId: String): ConversationFolder =
    ConversationFolder.fromWire(folderByUser[userId])

  fun unreadCountFor(userId: String): Long =
    (unreadCountByUser[userId] ?: 0L).coerceAtLeast(0L)

  fun otherDeliveredAtMs(currentUserId: String): Long {
    val peerId = otherUserId(currentUserId)
    return if (peerId.isBlank()) 0L else (lastDeliveredAtMsByUser[peerId] ?: 0L)
  }

  fun otherReadAtMs(currentUserId: String): Long {
    val peerId = otherUserId(currentUserId)
    return if (peerId.isBlank()) 0L else (lastReadAtMsByUser[peerId] ?: 0L)
  }
}

@Keep
@IgnoreExtraProperties
data class DirectMessage(
  @DocumentId val id: String = "",
  val messageId: String = "",
  val conversationId: String = "",
  val senderId: String = "",
  val recipientId: String = "",
  val text: String = "",
  val status: String = MessageDeliveryStatus.SENT.wireValue,
  val createdAtMs: Long = 0L,
  @ServerTimestamp val createdAt: Timestamp? = null,
  val deliveredAt: Timestamp? = null,
  val readAt: Timestamp? = null,
) {
  fun resolvedId(): String = messageId.ifBlank { id }

  fun effectiveStatus(
    currentUserId: String,
    otherDeliveredAtMs: Long,
    otherReadAtMs: Long,
  ): MessageDeliveryStatus {
    val persisted = MessageDeliveryStatus.fromWire(status)
    if (senderId != currentUserId) {
      return persisted
    }
    val msgTimeMs = createdAtMs.takeIf { it > 0L } ?: (createdAt?.toDate()?.time ?: 0L)
    if (persisted == MessageDeliveryStatus.READ || (msgTimeMs > 0L && otherReadAtMs >= msgTimeMs)) {
      return MessageDeliveryStatus.READ
    }
    if (persisted == MessageDeliveryStatus.DELIVERED || (msgTimeMs > 0L && otherDeliveredAtMs >= msgTimeMs)) {
      return MessageDeliveryStatus.DELIVERED
    }
    return MessageDeliveryStatus.SENT
  }
}

data class ConversationThreadItem(
  val conversation: DirectConversation,
  val otherUserId: String,
  val otherUsername: String,
  val otherDisplayName: String,
  val otherAvatarUrl: String? = null,
  val otherVerifiedOwner: Boolean = false,
  val isOnline: Boolean = false,
  val lastActiveAtMs: Long? = null,
  val folder: ConversationFolder = ConversationFolder.MESSAGES,
  val unreadCount: Long = 0L,
  val isBlocked: Boolean = false,
)

data class OpenConversationOutcome(
  val conversation: DirectConversation,
  val canSend: Boolean = true,
  val restrictionCode: String? = null,
  val restrictionMessage: String? = null,
  val otherProfile: UserPublicProfile? = null,
)

object DirectMessagingContracts {
  const val MAX_MESSAGE_LENGTH = 2000
  const val MESSAGES_PAGE_SIZE = 30L
  const val ONLINE_WINDOW_MS = 2 * 60 * 1000L

  fun canonicalConversationId(uidA: String, uidB: String): String {
    val sorted = listOf(uidA.trim(), uidB.trim()).sorted()
    val raw = "dm_${sorted[0]}__${sorted[1]}"
    if (raw.length <= 120) return raw
    val digest =
      MessageDigest.getInstance("SHA-256")
        .digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return "dm_${digest.take(40)}"
  }

  fun isUserOnline(lastActiveAt: Timestamp?, nowMs: Long = System.currentTimeMillis()): Boolean {
    val tsMs = lastActiveAt?.toDate()?.time ?: return false
    return tsMs > 0L && (nowMs - tsMs) in 0L..ONLINE_WINDOW_MS
  }
}
