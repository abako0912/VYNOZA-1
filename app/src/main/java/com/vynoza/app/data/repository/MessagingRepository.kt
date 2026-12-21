package com.vynoza.app.data.repository

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import com.vynoza.app.BuildConfig
import com.vynoza.app.R
import com.vynoza.app.core.error.OperationType
import com.vynoza.app.core.error.handleFirestoreError
import com.vynoza.app.core.model.ConversationFolder
import com.vynoza.app.core.model.DirectConversation
import com.vynoza.app.core.model.DirectMessage
import com.vynoza.app.core.model.DirectMessagingContracts
import com.vynoza.app.core.model.MessageDeliveryStatus
import com.vynoza.app.core.model.MessagePrivacy
import com.vynoza.app.core.model.OpenConversationOutcome
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.push.PushDispatchClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

interface MessagingSource {
  fun observeConversations(userId: String): Flow<List<DirectConversation>>
  fun observeMessages(conversationId: String, limit: Long = DirectMessagingContracts.MESSAGES_PAGE_SIZE): Flow<List<DirectMessage>>
  suspend fun loadOlderMessages(
    conversationId: String,
    beforeCreatedAtMs: Long,
    pageSize: Long = DirectMessagingContracts.MESSAGES_PAGE_SIZE,
  ): Result<List<DirectMessage>>
  suspend fun openConversation(currentUserId: String, targetUserId: String): Result<OpenConversationOutcome>
  suspend fun sendMessage(
    currentUserId: String,
    recipientId: String,
    text: String,
    conversationId: String? = null,
  ): Result<DirectMessage>
  suspend fun respondToRequest(
    currentUserId: String,
    conversationId: String,
    action: String,
  ): Result<Unit>
  suspend fun markDelivered(currentUserId: String, conversationId: String, upToMs: Long): Result<Unit>
  suspend fun markRead(currentUserId: String, conversationId: String, upToMs: Long): Result<Unit>
}

class MessagingRejectedException(
  val code: String,
  override val message: String,
) : IllegalStateException(message)

class MessagingRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
  private val workerBaseUrl: String = BuildConfig.VYNOZA_PUSH_WORKER_URL,
  private val httpClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .writeTimeout(15, TimeUnit.SECONDS)
      .build(),
  private val installationIdProvider: suspend () -> String? = { null },
  private val currentUserIdProvider: () -> String? = { auth.currentUser?.uid },
  private val idTokenProvider: suspend () -> String? = {
    auth.currentUser?.getIdToken(false)?.await()?.token?.trim()
  },
  private val forceRefreshIdTokenProvider: suspend () -> String? = {
    auth.currentUser?.getIdToken(true)?.await()?.token?.trim()
  },
  private val openConversationFallbackOverride: (suspend (uid: String, targetUserId: String) -> Result<OpenConversationOutcome>)? = null,
) : MessagingSource {

  constructor(context: Context) : this(
    db = FirebaseFirestore.getInstance(context.applicationContext.getString(R.string.firestore_database_id)),
    installationIdProvider = {
      VynozaPreferencesProvider.get(context.applicationContext).getOrCreateInstallationId()
    },
  )

  private fun requireUserId(expectedUid: String): String {
    val uid = currentUserIdProvider()
      ?: throw IllegalStateException("Please sign in to access private messages.")
    check(uid == expectedUid) { "Authenticated user mismatch." }
    return uid
  }

  override fun observeConversations(userId: String): Flow<List<DirectConversation>> = flow {
    val uid = requireUserId(userId)
    emitAll(
      db.collection(COLLECTION_CONVERSATIONS)
        .whereArrayContains("participantIds", uid)
        .limit(MAX_CONVERSATIONS_LIMIT)
        .snapshots()
        .map { snapshot ->
          snapshot.documents.mapNotNull { doc ->
            doc.toObject(
              DirectConversation::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )?.let { conv ->
              if (conv.conversationId.isBlank()) conv.copy(conversationId = doc.id) else conv
            }
          }.sortedByDescending { it.lastMessageAtMs }
        }
        .catch { err ->
          val firestoreError =
            generateSequence(err) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && err is CancellationException) throw err
          handleFirestoreError(err as? Exception ?: Exception(err), OperationType.LIST, COLLECTION_CONVERSATIONS)
          throw (firestoreError ?: err)
        }
    )
  }

  override fun observeMessages(conversationId: String, limit: Long): Flow<List<DirectMessage>> = flow {
    require(conversationId.isNotBlank()) { "Conversation ID is required." }
    emitAll(
      db.collection(COLLECTION_CONVERSATIONS)
        .document(conversationId)
        .collection(COLLECTION_MESSAGES)
        .orderBy("createdAtMs", Query.Direction.DESCENDING)
        .limit(limit.coerceIn(1L, MAX_MESSAGES_LIMIT))
        .snapshots()
        .map { snapshot ->
          snapshot.documents.mapNotNull { doc ->
            doc.toObject(
              DirectMessage::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )?.let { msg ->
              if (msg.messageId.isBlank()) msg.copy(messageId = doc.id) else msg
            }
          }.sortedBy { it.createdAtMs }
        }
        .catch { err ->
          val firestoreError =
            generateSequence(err) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && err is CancellationException) throw err
          handleFirestoreError(
            err as Exception,
            OperationType.LIST,
            "$COLLECTION_CONVERSATIONS/$conversationId/$COLLECTION_MESSAGES",
          )
          throw err
        }
    )
  }

  override suspend fun loadOlderMessages(
    conversationId: String,
    beforeCreatedAtMs: Long,
    pageSize: Long,
  ): Result<List<DirectMessage>> {
    return try {
      val snap =
        db.collection(COLLECTION_CONVERSATIONS)
          .document(conversationId)
          .collection(COLLECTION_MESSAGES)
          .orderBy("createdAtMs", Query.Direction.DESCENDING)
          .whereLessThan("createdAtMs", beforeCreatedAtMs)
          .limit(pageSize.coerceIn(1L, 60L))
          .get()
          .await()
      val messages =
        snap.documents.mapNotNull { doc ->
          doc.toObject(
            DirectMessage::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )?.let { msg ->
            if (msg.messageId.isBlank()) msg.copy(messageId = doc.id) else msg
          }
        }.sortedBy { it.createdAtMs }
      Result.success(messages)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(
        e,
        OperationType.LIST,
        "$COLLECTION_CONVERSATIONS/$conversationId/$COLLECTION_MESSAGES",
      )
      Result.failure(e)
    }
  }

  override suspend fun openConversation(
    currentUserId: String,
    targetUserId: String,
  ): Result<OpenConversationOutcome> {
    return try {
      val uid = requireUserId(currentUserId)
      require(targetUserId.isNotBlank() && targetUserId != uid) { "Invalid recipient." }

      val workerResponse =
        postWorkerEndpoint(
          path = "/messages/open",
          payload = JSONObject().put("targetUserId", targetUserId),
        )
      if (workerResponse != null) {
        if (workerResponse.isPolicyError) {
          return Result.failure(MessagingRejectedException(workerResponse.code, workerResponse.message))
        }
        val convJson = workerResponse.bodyJson?.optJSONObject("conversation")
        if (workerResponse.isSuccess && convJson != null) {
          return Result.success(
            OpenConversationOutcome(
              conversation = parseConversationJson(convJson),
              canSend = workerResponse.bodyJson.optBoolean("canSend", true),
              restrictionCode = workerResponse.bodyJson.optString("restrictionCode").takeIf { it.isNotBlank() },
              restrictionMessage = workerResponse.bodyJson.optString("restrictionMessage").takeIf { it.isNotBlank() },
            )
          )
        }
      }

      // Direct Firestore transaction fallback when Worker route is unavailable or unconfigured
      openConversationFallbackOverride?.let { override ->
        return override(uid, targetUserId)
      }
      val conversationId = DirectMessagingContracts.canonicalConversationId(uid, targetUserId)
      val convRef = db.collection(COLLECTION_CONVERSATIONS).document(conversationId)

      val blockedTarget =
        runCatching {
          db.collection("users").document(uid).collection("blocked").document(targetUserId).get().await().exists()
        }.getOrDefault(false)
      if (blockedTarget) {
        return Result.failure(
          MessagingRejectedException(
            "user_blocked",
            "Messaging is unavailable because you blocked this user.",
          )
        )
      }

      val targetProfileSnap = db.collection("users_public").document(targetUserId).get().await()
      if (!targetProfileSnap.exists()) {
        return Result.failure(MessagingRejectedException("recipient_not_found", "Creator profile could not be found."))
      }
      val targetStatus = targetProfileSnap.getString("accountStatus")?.trim()?.lowercase() ?: "active"
      if (targetStatus == "restricted") {
        return Result.failure(
          MessagingRejectedException(
            "recipient_restricted",
            "This account is currently unavailable for messaging.",
          )
        )
      }
      val privacy = MessagePrivacy.fromWire(targetProfileSnap.getString("messagePrivacy"))
      val targetUsername = targetProfileSnap.getString("username")?.takeIf { it.isNotBlank() } ?: "creator"
      val recipientFollowsSender =
        runCatching {
          db.collection("users").document(uid).collection("followers").document(targetUserId).get().await().exists()
        }.getOrDefault(false)

      val existingConv =
        try {
          val existingSnap = convRef.get().await()
          if (existingSnap.exists()) {
            existingSnap.toObject(DirectConversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
          } else {
            null
          }
        } catch (err: Exception) {
          val fsErr = generateSequence<Throwable>(err) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
          if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            // If an older security rule rejects get() when the document does not exist yet,
            // check existing conversations via list() before attempting transactional creation.
            db.collection(COLLECTION_CONVERSATIONS)
              .whereArrayContains("participantIds", uid)
              .limit(MAX_CONVERSATIONS_LIMIT)
              .get()
              .await()
              .documents
              .firstOrNull { it.id == conversationId }
              ?.toObject(DirectConversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
          } else {
            throw err
          }
        }
      val existingRecipientFolder = existingConv?.folderFor(targetUserId)

      val restriction: Pair<String, String>? =
        when {
          existingRecipientFolder == ConversationFolder.DECLINED ->
            "message_request_declined" to "@$targetUsername declined this message request."
          privacy == MessagePrivacy.NOBODY ->
            "recipient_messages_nobody" to "@$targetUsername does not accept private messages."
          privacy == MessagePrivacy.FOLLOWING && !recipientFollowsSender ->
            "recipient_messages_following_only" to "Only people @$targetUsername follows can send them messages."
          else -> null
        }

      if (existingConv != null) {
        return Result.success(
          OpenConversationOutcome(
            conversation = if (existingConv.conversationId.isBlank()) existingConv.copy(conversationId = conversationId) else existingConv,
            canSend = restriction == null,
            restrictionCode = restriction?.first,
            restrictionMessage = restriction?.second,
          )
        )
      }

      if (restriction != null) {
        return Result.failure(MessagingRejectedException(restriction.first, restriction.second))
      }

      val nowMs = System.currentTimeMillis()
      val recipientFolder = if (recipientFollowsSender) ConversationFolder.MESSAGES.wireValue else ConversationFolder.REQUESTS.wireValue
      val sortedParticipants = listOf(uid, targetUserId).sorted()
      val convPayload =
        mapOf(
          "conversationId" to conversationId,
          "participantIds" to sortedParticipants,
          "initiatorId" to uid,
          "recipientId" to targetUserId,
          "folderByUser" to mapOf(uid to ConversationFolder.MESSAGES.wireValue, targetUserId to recipientFolder),
          "unreadCountByUser" to mapOf(uid to 0L, targetUserId to 0L),
          "lastDeliveredAtMsByUser" to mapOf(uid to nowMs, targetUserId to 0L),
          "lastReadAtMsByUser" to mapOf(uid to nowMs, targetUserId to 0L),
          "lastMessageText" to "",
          "lastMessageSenderId" to "",
          "lastMessageAtMs" to 0L,
          "createdAt" to FieldValue.serverTimestamp(),
          "updatedAt" to FieldValue.serverTimestamp(),
        )
      val openedConv =
        db.runTransaction { tx ->
          val snap =
            try {
              tx.get(convRef)
            } catch (_: Exception) {
              null
            }
          if (snap != null && snap.exists()) {
            snap.toObject(DirectConversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
              ?.let { if (it.conversationId.isBlank()) it.copy(conversationId = conversationId) else it }
          } else {
            tx.set(convRef, convPayload)
            null
          }
        }.await()
          ?: DirectConversation(
            id = conversationId,
            conversationId = conversationId,
            participantIds = sortedParticipants,
            initiatorId = uid,
            recipientId = targetUserId,
            folderByUser = mapOf(uid to ConversationFolder.MESSAGES.wireValue, targetUserId to recipientFolder),
            unreadCountByUser = mapOf(uid to 0L, targetUserId to 0L),
            lastDeliveredAtMsByUser = mapOf(uid to nowMs, targetUserId to 0L),
            lastReadAtMsByUser = mapOf(uid to nowMs, targetUserId to 0L),
          )
      Result.success(OpenConversationOutcome(conversation = openedConv, canSend = true))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(mapMessagingException(e, fallbackMessage = "Unable to open private conversation."))
    }
  }

  override suspend fun sendMessage(
    currentUserId: String,
    recipientId: String,
    text: String,
    conversationId: String?,
  ): Result<DirectMessage> {
    return try {
      val uid = requireUserId(currentUserId)
      val cleanText = text.trim()
      require(cleanText.isNotEmpty() && cleanText.length <= DirectMessagingContracts.MAX_MESSAGE_LENGTH) {
        "Message must be between 1 and ${DirectMessagingContracts.MAX_MESSAGE_LENGTH} characters."
      }
      val resolvedConvId = conversationId?.takeIf { it.isNotBlank() }
        ?: DirectMessagingContracts.canonicalConversationId(uid, recipientId)
      val messageId = "msg_${System.currentTimeMillis()}_${UUID.randomUUID().toString().replace("-", "").take(10)}"

      val workerResponse =
        postWorkerEndpoint(
          path = "/messages/send",
          payload =
            JSONObject().apply {
              put("conversationId", resolvedConvId)
              put("recipientId", recipientId)
              put("messageId", messageId)
              put("text", cleanText)
            },
        )
      if (workerResponse != null) {
        if (workerResponse.isPolicyError) {
          return Result.failure(MessagingRejectedException(workerResponse.code, workerResponse.message))
        }
        val msgJson = workerResponse.bodyJson?.optJSONObject("message")
        if (workerResponse.isSuccess && msgJson != null) {
          return Result.success(parseMessageJson(msgJson))
        }
      }

      // Direct Firestore write fallback when Worker route is unavailable or unconfigured
      val blockedTarget =
        runCatching {
          db.collection("users").document(uid).collection("blocked").document(recipientId).get().await().exists()
        }.getOrDefault(false)
      if (blockedTarget) {
        return Result.failure(
          MessagingRejectedException(
            "user_blocked",
            "Messaging is unavailable because you blocked this user.",
          )
        )
      }
      val recipientProfileSnap = db.collection("users_public").document(recipientId).get().await()
      if (!recipientProfileSnap.exists()) {
        return Result.failure(MessagingRejectedException("recipient_not_found", "Creator profile could not be found."))
      }
      val recipientStatus = recipientProfileSnap.getString("accountStatus")?.trim()?.lowercase() ?: "active"
      if (recipientStatus == "restricted") {
        return Result.failure(
          MessagingRejectedException(
            "recipient_restricted",
            "This account is currently unavailable for messaging.",
          )
        )
      }
      val recipientPrivacy = MessagePrivacy.fromWire(recipientProfileSnap.getString("messagePrivacy"))
      val recipientUsername = recipientProfileSnap.getString("username")?.takeIf { it.isNotBlank() } ?: "creator"
      val nowMs = System.currentTimeMillis()
      val convRef = db.collection(COLLECTION_CONVERSATIONS).document(resolvedConvId)
      val msgRef = convRef.collection(COLLECTION_MESSAGES).document(messageId)
      val recipientFollowsSender =
        runCatching {
          db.collection("users").document(uid).collection("followers").document(recipientId).get().await().exists()
        }.getOrDefault(false)
      when {
        recipientPrivacy == MessagePrivacy.NOBODY ->
          return Result.failure(
            MessagingRejectedException(
              "recipient_messages_nobody",
              "@$recipientUsername does not accept private messages.",
            )
          )
        recipientPrivacy == MessagePrivacy.FOLLOWING && !recipientFollowsSender ->
          return Result.failure(
            MessagingRejectedException(
              "recipient_messages_following_only",
              "Only people @$recipientUsername follows can send them messages.",
            )
          )
      }

      db.runTransaction { tx ->
        val existingSnap = tx.get(convRef)
        val sortedParticipants = listOf(uid, recipientId).sorted()
        val existingConv =
          if (existingSnap.exists()) {
            existingSnap.toObject(DirectConversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
          } else {
            null
          }
        val existingRecipientFolder = existingConv?.folderFor(recipientId)
        if (existingRecipientFolder == ConversationFolder.DECLINED) {
          throw MessagingRejectedException("message_request_declined", "This user declined your message request.")
        }
        val recipientFolder =
          when {
            existingRecipientFolder == ConversationFolder.MESSAGES -> ConversationFolder.MESSAGES.wireValue
            recipientFollowsSender -> ConversationFolder.MESSAGES.wireValue
            else -> ConversationFolder.REQUESTS.wireValue
          }
        val nextUnread = (existingConv?.unreadCountFor(recipientId) ?: 0L) + 1L
        val nextFolders =
          (existingConv?.folderByUser ?: emptyMap()).toMutableMap().apply {
            put(uid, ConversationFolder.MESSAGES.wireValue)
            put(recipientId, recipientFolder)
          }
        val nextUnreadMap =
          (existingConv?.unreadCountByUser ?: emptyMap()).toMutableMap().apply {
            put(uid, 0L)
            put(recipientId, nextUnread)
          }
        val nextDelivered =
          (existingConv?.lastDeliveredAtMsByUser ?: emptyMap()).toMutableMap().apply {
            put(uid, maxOf(this[uid] ?: 0L, nowMs))
            putIfAbsent(recipientId, 0L)
          }
        val nextRead =
          (existingConv?.lastReadAtMsByUser ?: emptyMap()).toMutableMap().apply {
            put(uid, maxOf(this[uid] ?: 0L, nowMs))
            putIfAbsent(recipientId, 0L)
          }

        if (existingSnap.exists()) {
          tx.update(
            convRef,
            mapOf(
              "folderByUser" to nextFolders,
              "unreadCountByUser" to nextUnreadMap,
              "lastDeliveredAtMsByUser" to nextDelivered,
              "lastReadAtMsByUser" to nextRead,
              "lastMessageId" to messageId,
              "lastMessageText" to cleanText,
              "lastMessageSenderId" to uid,
              "lastMessageAtMs" to nowMs,
              "lastMessageAt" to FieldValue.serverTimestamp(),
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
        } else {
          tx.set(
            convRef,
            mapOf(
              "conversationId" to resolvedConvId,
              "participantIds" to sortedParticipants,
              "initiatorId" to uid,
              "recipientId" to recipientId,
              "folderByUser" to nextFolders,
              "unreadCountByUser" to nextUnreadMap,
              "lastDeliveredAtMsByUser" to nextDelivered,
              "lastReadAtMsByUser" to nextRead,
              "lastMessageId" to messageId,
              "lastMessageText" to cleanText,
              "lastMessageSenderId" to uid,
              "lastMessageAtMs" to nowMs,
              "lastMessageAt" to FieldValue.serverTimestamp(),
              "createdAt" to FieldValue.serverTimestamp(),
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
        }
        tx.set(
          msgRef,
          mapOf(
            "messageId" to messageId,
            "conversationId" to resolvedConvId,
            "senderId" to uid,
            "recipientId" to recipientId,
            "text" to cleanText,
            "status" to MessageDeliveryStatus.SENT.wireValue,
            "createdAtMs" to nowMs,
            "createdAt" to FieldValue.serverTimestamp(),
          ),
        )
      }.await()

      Result.success(
        DirectMessage(
          id = messageId,
          messageId = messageId,
          conversationId = resolvedConvId,
          senderId = uid,
          recipientId = recipientId,
          text = cleanText,
          status = MessageDeliveryStatus.SENT.wireValue,
          createdAtMs = nowMs,
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(mapMessagingException(e, fallbackMessage = "Failed to send message."))
    }
  }

  override suspend fun respondToRequest(
    currentUserId: String,
    conversationId: String,
    action: String,
  ): Result<Unit> {
    return try {
      val uid = requireUserId(currentUserId)
      val cleanAction = action.trim().lowercase()
      val workerResponse =
        postWorkerEndpoint(
          path = "/messages/request/respond",
          payload =
            JSONObject().apply {
              put("conversationId", conversationId)
              put("action", cleanAction)
            },
        )
      if (workerResponse != null) {
        if (workerResponse.isPolicyError) {
          return Result.failure(MessagingRejectedException(workerResponse.code, workerResponse.message))
        }
        if (workerResponse.isSuccess) {
          return Result.success(Unit)
        }
      }

      val convRef = db.collection(COLLECTION_CONVERSATIONS).document(conversationId)
      val otherUserId =
        db.runTransaction { tx ->
          val snap = tx.get(convRef)
          val conv = snap.toObject(DirectConversation::class.java)
            ?: throw IllegalStateException("Conversation not found.")
          val nextFolders = conv.folderByUser.toMutableMap()
          nextFolders[uid] =
            if (cleanAction == "accept") ConversationFolder.MESSAGES.wireValue
            else ConversationFolder.DECLINED.wireValue
          val nextUnread = conv.unreadCountByUser.toMutableMap()
          if (cleanAction != "accept") {
            nextUnread[uid] = 0L
          }
          tx.update(
            convRef,
            mapOf(
              "folderByUser" to nextFolders,
              "unreadCountByUser" to nextUnread,
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
          conv.otherUserId(uid)
        }.await()

      if (cleanAction == "block" && otherUserId.isNotBlank() && otherUserId != uid) {
        // Write block edge AFTER declining the conversation because conversations.update
        // rules require !isBlockedBetween(p0, p1).
        val targetSnap =
          runCatching { db.collection("users_public").document(otherUserId).get().await() }.getOrNull()
        val blockedUsername = targetSnap?.getString("username")?.trim()?.ifBlank { "vynoza_user" }?.take(30) ?: "vynoza_user"
        val blockedDisplayName =
          targetSnap?.getString("displayName")?.trim()?.ifBlank { blockedUsername }?.take(50) ?: blockedUsername
        val blockedAvatarUrl =
          targetSnap?.getString("avatarUrl")?.trim()?.takeIf { it.isNotBlank() && it.length <= 500 }

        val blockRef = db.collection("users").document(uid).collection("blocked").document(otherUserId)
        val outgoingFollowingRef = db.collection("users").document(uid).collection("following").document(otherUserId)
        val outgoingFollowerRef = db.collection("users").document(otherUserId).collection("followers").document(uid)
        val incomingFollowingRef = db.collection("users").document(otherUserId).collection("following").document(uid)
        val incomingFollowerRef = db.collection("users").document(uid).collection("followers").document(otherUserId)
        val selfProfileRef = db.collection("users_public").document(uid)
        val targetProfileRef = db.collection("users_public").document(otherUserId)

        db.runTransaction { tx ->
          val existingBlock = tx.get(blockRef)
          val outgoingFollowing = tx.get(outgoingFollowingRef)
          val outgoingFollower = tx.get(outgoingFollowerRef)
          val incomingFollowing = tx.get(incomingFollowingRef)
          val incomingFollower = tx.get(incomingFollowerRef)
          val selfSnap = tx.get(selfProfileRef)
          val targetSnap = tx.get(targetProfileRef)
          if (!existingBlock.exists()) {
            val blockPayload =
              mapOf(
                "blockedUserId" to otherUserId,
                "blockedUsername" to blockedUsername,
                "blockedDisplayName" to blockedDisplayName,
                "blockedAvatarUrl" to blockedAvatarUrl,
                "createdAt" to FieldValue.serverTimestamp(),
              ).filterValues { it != null }
            tx.set(blockRef, blockPayload)
          }
          if (outgoingFollowing.exists()) tx.delete(outgoingFollowingRef)
          if (outgoingFollower.exists()) tx.delete(outgoingFollowerRef)
          if (incomingFollowing.exists()) tx.delete(incomingFollowingRef)
          if (incomingFollower.exists()) tx.delete(incomingFollowerRef)

          if (selfSnap.exists()) {
            val curFollowing = (selfSnap.getLong("followingCount") ?: 0L).coerceAtLeast(0L)
            val curFollowers = (selfSnap.getLong("followersCount") ?: 0L).coerceAtLeast(0L)
            val nextFollowing =
              if (outgoingFollowing.exists() && curFollowing > 0L) curFollowing - 1L else curFollowing
            val nextFollowers =
              if (incomingFollower.exists() && curFollowers > 0L) curFollowers - 1L else curFollowers
            if (nextFollowing != curFollowing || nextFollowers != curFollowers) {
              val updates = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
              if (nextFollowing != curFollowing) updates["followingCount"] = nextFollowing
              if (nextFollowers != curFollowers) updates["followersCount"] = nextFollowers
              tx.update(selfProfileRef, updates)
            }
          }

          if (targetSnap.exists()) {
            val curFollowers = (targetSnap.getLong("followersCount") ?: 0L).coerceAtLeast(0L)
            val curFollowing = (targetSnap.getLong("followingCount") ?: 0L).coerceAtLeast(0L)
            val nextFollowers =
              if ((outgoingFollower.exists() || outgoingFollowing.exists()) && curFollowers > 0L) {
                curFollowers - 1L
              } else {
                curFollowers
              }
            val nextFollowing =
              if (incomingFollowing.exists() && curFollowing > 0L) curFollowing - 1L else curFollowing
            if (nextFollowers != curFollowers || nextFollowing != curFollowing) {
              val updates = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
              if (nextFollowers != curFollowers) updates["followersCount"] = nextFollowers
              if (nextFollowing != curFollowing) updates["followingCount"] = nextFollowing
              tx.update(targetProfileRef, updates)
            }
          }
        }.await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  override suspend fun markDelivered(
    currentUserId: String,
    conversationId: String,
    upToMs: Long,
  ): Result<Unit> = sendReceipt(currentUserId, conversationId, "delivered", upToMs)

  override suspend fun markRead(
    currentUserId: String,
    conversationId: String,
    upToMs: Long,
  ): Result<Unit> = sendReceipt(currentUserId, conversationId, "read", upToMs)

  private suspend fun sendReceipt(
    currentUserId: String,
    conversationId: String,
    kind: String,
    upToMs: Long,
  ): Result<Unit> {
    return try {
      val uid = requireUserId(currentUserId)
      val workerResponse =
        postWorkerEndpoint(
          path = "/messages/receipt",
          payload =
            JSONObject().apply {
              put("conversationId", conversationId)
              put("kind", kind)
              put("upToMs", upToMs)
            },
        )
      if (workerResponse?.isSuccess == true) {
        return Result.success(Unit)
      }

      val convRef = db.collection(COLLECTION_CONVERSATIONS).document(conversationId)
      db.runTransaction { tx ->
        val snap = tx.get(convRef)
        if (!snap.exists()) return@runTransaction
        val conv = snap.toObject(DirectConversation::class.java) ?: return@runTransaction
        if (uid !in conv.participantIds) return@runTransaction
        val deliveredMap = conv.lastDeliveredAtMsByUser.toMutableMap()
        val prevDelivered = deliveredMap[uid] ?: 0L
        deliveredMap[uid] = maxOf(prevDelivered, upToMs)
        val updates =
          mutableMapOf<String, Any>(
            "lastDeliveredAtMsByUser" to deliveredMap,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        if (kind == "read") {
          val readMap = conv.lastReadAtMsByUser.toMutableMap()
          val prevRead = readMap[uid] ?: 0L
          readMap[uid] = maxOf(prevRead, upToMs)
          val unreadMap = conv.unreadCountByUser.toMutableMap()
          unreadMap[uid] = 0L
          updates["lastReadAtMsByUser"] = readMap
          updates["unreadCountByUser"] = unreadMap
        }
        tx.update(convRef, updates)
      }.await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  internal data class WorkerJsonResult(
    val isSuccess: Boolean,
    val isPolicyError: Boolean,
    val code: String,
    val message: String,
    val bodyJson: JSONObject? = null,
  )

  internal suspend fun postWorkerEndpoint(
    path: String,
    payload: JSONObject,
  ): WorkerJsonResult? {
    val cleanBase = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)?.removeSuffix("/notify")
      ?: return null
    val initialToken = runCatching { idTokenProvider() }.getOrNull()?.trim().orEmpty()
    if (initialToken.isBlank()) return null
    val installationId = runCatching { installationIdProvider() }.getOrNull()?.trim().orEmpty()
    val payloadBody = payload.toString()

    suspend fun executeOnce(token: String): Pair<Int, WorkerJsonResult?> =
      withContext(Dispatchers.IO) {
        val requestBuilder =
          Request.Builder()
            .url("$cleanBase$path")
            .post(payloadBody.toRequestBody(JSON_MEDIA_TYPE))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
        if (installationId.isNotBlank()) {
          requestBuilder.header("X-Vynoza-Installation-Id", installationId)
        }
        try {
          httpClient.newCall(requestBuilder.build()).execute().use { response ->
            val bodyText = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
            val parsed = runCatching { if (bodyText.isBlank()) null else JSONObject(bodyText) }.getOrNull()
            val rawCode = parsed?.optString("code", "")?.trim().orEmpty()
            val code = rawCode.ifBlank { "http_${response.code}" }
            val errMsg = parsed?.optString("error", "")?.takeIf { it.isNotBlank() } ?: "Request failed (${response.code})"
            val result =
              when {
                response.isSuccessful -> WorkerJsonResult(true, false, code, "", parsed)
                response.code == 404 && rawCode.isBlank() -> {
                  // Undeployed Worker returns {"error":"Not found"} with no domain error code.
                  // Fall back cleanly to direct Firestore instead of showing a misleading "Not found" error.
                  Log.w(TAG, "Messaging Worker $path returned HTTP 404 without domain code; falling back to Firestore.")
                  null
                }
                response.code in setOf(400, 401, 403, 404, 429) ->
                  WorkerJsonResult(false, true, code, errMsg, parsed)
                else -> {
                  Log.w(TAG, "Messaging Worker $path returned HTTP ${response.code}: $code")
                  null
                }
              }
            response.code to result
          }
        } catch (e: IOException) {
          Log.w(TAG, "Messaging Worker $path IO error: ${e.javaClass.simpleName}")
          0 to null
        }
      }

    val (firstStatus, firstResult) = executeOnce(initialToken)
    if (firstStatus == 401 && firstResult?.code != "stale_token_auth_time") {
      val refreshedToken = runCatching { forceRefreshIdTokenProvider() }.getOrNull()?.trim().orEmpty()
      if (refreshedToken.isNotBlank() && refreshedToken != initialToken) {
        return executeOnce(refreshedToken).second
      }
    }
    return firstResult
  }

  private fun mapMessagingException(
    err: Exception,
    fallbackMessage: String,
  ): Exception {
    if (err is MessagingRejectedException) return err
    val fsErr =
      generateSequence<Throwable>(err) { it.cause }
        .filterIsInstance<FirebaseFirestoreException>()
        .firstOrNull()
    return when (fsErr?.code) {
      FirebaseFirestoreException.Code.PERMISSION_DENIED ->
        MessagingRejectedException(
          "messaging_backend_unavailable",
          "Private messaging is currently unavailable or restricted. Please try again shortly.",
        )
      FirebaseFirestoreException.Code.UNAVAILABLE,
      FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
        IllegalStateException("Could not reach the messaging service. Check your connection and try again.")
      else -> {
        val msg = err.localizedMessage?.takeIf { it.isNotBlank() } ?: fallbackMessage
        IllegalStateException(msg, err)
      }
    }
  }

  private fun parseConversationJson(json: JSONObject): DirectConversation {
    val participantsJson = json.optJSONArray("participantIds")
    val participants =
      buildList {
        if (participantsJson != null) {
          for (i in 0 until participantsJson.length()) {
            participantsJson.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
          }
        }
      }
    fun stringMap(key: String): Map<String, String> {
      val obj = json.optJSONObject(key) ?: return emptyMap()
      return buildMap {
        obj.keys().forEach { k -> put(k, obj.optString(k)) }
      }
    }
    fun longMap(key: String): Map<String, Long> {
      val obj = json.optJSONObject(key) ?: return emptyMap()
      return buildMap {
        obj.keys().forEach { k -> put(k, obj.optLong(k, 0L)) }
      }
    }
    val convId = json.optString("conversationId")
    return DirectConversation(
      id = convId,
      conversationId = convId,
      participantIds = participants,
      initiatorId = json.optString("initiatorId"),
      recipientId = json.optString("recipientId"),
      folderByUser = stringMap("folderByUser"),
      unreadCountByUser = longMap("unreadCountByUser"),
      lastDeliveredAtMsByUser = longMap("lastDeliveredAtMsByUser"),
      lastReadAtMsByUser = longMap("lastReadAtMsByUser"),
      lastMessageId = json.optString("lastMessageId").takeIf { it.isNotBlank() },
      lastMessageText = json.optString("lastMessageText"),
      lastMessageSenderId = json.optString("lastMessageSenderId"),
      lastMessageAtMs = json.optLong("lastMessageAtMs", 0L),
    )
  }

  private fun parseMessageJson(json: JSONObject): DirectMessage {
    val msgId = json.optString("messageId")
    return DirectMessage(
      id = msgId,
      messageId = msgId,
      conversationId = json.optString("conversationId"),
      senderId = json.optString("senderId"),
      recipientId = json.optString("recipientId"),
      text = json.optString("text"),
      status = json.optString("status", MessageDeliveryStatus.SENT.wireValue),
      createdAtMs = json.optLong("createdAtMs", 0L),
    )
  }

  companion object {
    private const val TAG = "VynozaMessaging"
    private const val COLLECTION_CONVERSATIONS = "conversations"
    private const val COLLECTION_MESSAGES = "messages"
    private const val MAX_CONVERSATIONS_LIMIT = 80L
    private const val MAX_MESSAGES_LIMIT = 150L
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  }
}
