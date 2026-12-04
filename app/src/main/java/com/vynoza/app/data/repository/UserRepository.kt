package com.vynoza.app.data.repository

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.auth.userProfileChangeRequest
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import com.vynoza.app.R
import com.vynoza.app.core.error.OperationType
import com.vynoza.app.core.error.handleFirestoreError
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.DeviceSession
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.UserPrivateAccount
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.push.NoOpPushDispatchScheduler
import com.vynoza.app.push.PushDispatchClient
import com.vynoza.app.push.PushDispatchScheduler
import com.vynoza.app.push.PushNotificationDispatchRequest
import com.vynoza.app.push.SessionSyncStatus
import com.vynoza.app.push.WorkManagerPushDispatchScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

interface VynozaUserSource {
  fun observePublicProfile(userId: String): Flow<UserPublicProfile?>
  fun observePrivateAccount(userId: String): Flow<UserPrivateAccount?> = flowOf(null)
  fun observeDiscoverCreators(): Flow<List<UserPublicProfile>>
  fun observeFollowing(userId: String): Flow<List<FollowEdge>>
  fun observeFollowers(userId: String): Flow<List<FollowerEdge>>
  fun observeBlockedUsers(userId: String): Flow<List<BlockedAccount>> = flowOf(emptyList())
  fun observeDeviceSessions(userId: String): Flow<List<DeviceSession>> = flowOf(emptyList())
  fun observeCurrentSessionRevoked(userId: String, installationId: String): Flow<Boolean> =
    flowOf(false)

  suspend fun updatePublicProfile(
    userId: String,
    displayName: String,
    username: String,
    bio: String,
  ): Result<Unit>

  suspend fun updateAvatarUrl(userId: String, avatarUrl: String?): Result<Unit> =
    Result.success(Unit)

  suspend fun updateDateOfBirth(userId: String, dateOfBirth: String): Result<Unit> =
    Result.success(Unit)

  suspend fun syncEmailAfterVerification(userId: String, verifiedEmail: String): Result<Unit> =
    Result.success(Unit)

  suspend fun updatePhoneNumberRecord(userId: String, phoneNumberE164: String): Result<Unit> =
    Result.success(Unit)

  suspend fun updatePrivateAccount(userId: String, privateAccount: Boolean): Result<Unit> =
    Result.success(Unit)

  suspend fun blockUser(currentUserId: String, target: UserPublicProfile): Result<Unit> =
    Result.success(Unit)

  suspend fun unblockUser(currentUserId: String, targetUserId: String): Result<Unit> =
    Result.success(Unit)

  suspend fun findDiscoverableUserByUsername(username: String): Result<UserPublicProfile?> =
    Result.success(null)

  suspend fun canInteractWithUser(targetUserId: String): Boolean = true

  suspend fun followCreator(
    currentUserId: String,
    currentUsername: String,
    target: UserPublicProfile,
  ): Result<Unit>

  suspend fun unfollowCreator(currentUserId: String, targetUserId: String): Result<Unit>
}

@OptIn(ExperimentalCoroutinesApi::class)
class UserRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
  private val pushDispatchScheduler: PushDispatchScheduler = NoOpPushDispatchScheduler,
  private val installationIdProvider: suspend () -> String? = { null },
  private val sessionSyncStatusFlow: Flow<SessionSyncStatus>? = null,
  private val pushDispatchClient: PushDispatchClient = PushDispatchClient(),
  private val workerBaseUrl: String = com.vynoza.app.BuildConfig.VYNOZA_PUSH_WORKER_URL,
  private val currentUserIdProvider: () -> String? = { auth.currentUser?.uid },
  private val idTokenProvider: suspend () -> String? = {
    auth.currentUser?.getIdToken(false)?.await()?.token?.trim()
  },
) : VynozaUserSource {
  constructor(context: Context) : this(
    db =
      FirebaseFirestore.getInstance(
        context.applicationContext.getString(R.string.firestore_database_id)
      ),
    pushDispatchScheduler = WorkManagerPushDispatchScheduler(context.applicationContext),
    installationIdProvider = {
      com.vynoza.app.data.preferences.VynozaPreferencesProvider.get(context.applicationContext).getOrCreateInstallationId()
    },
  )

  private fun requireUserId(): String =
    currentUserIdProvider()
      ?: throw IllegalStateException("User must be signed in before accessing Firestore.")

  suspend fun ensureUserInitialized(
    userId: String,
    email: String?,
    displayName: String?,
    avatarUrl: String?,
  ): Result<Unit> {
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Authenticated user mismatch during initialization." }

      val privateRef = db.collection("users").document(uid)
      val privateSnap = privateRef.get().await()
      if (!privateSnap.exists()) {
        val privatePayload =
          mapOf(
            "userId" to uid,
            "email" to email?.trim()?.takeIf { it.length in 3..254 },
            "accountTier" to "standard",
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          ).filterValues { it != null }
        privateRef.set(privatePayload).await()
      } else {
        val currentEmail = email?.trim()?.takeIf { it.length in 3..254 }
        val storedEmail = privateSnap.getString("email")
        if (currentEmail != null && !currentEmail.equals(storedEmail, ignoreCase = false)) {
          runCatching {
            privateRef.update(
              mapOf(
                "email" to currentEmail,
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            ).await()
          }
        }
      }

      val publicRef = db.collection("users_public").document(uid)
      val publicSnap = publicRef.get().await()
      if (!publicSnap.exists()) {
        val cleanDisplayName =
          displayName?.trim()?.takeIf { it.isNotEmpty() }?.take(50) ?: "Vynoza Creator"
        val cleanUsername = deriveValidUsername(displayName, uid)
        val publicPayload =
          mapOf(
            "userId" to uid,
            "username" to cleanUsername,
            "displayName" to cleanDisplayName,
            "bio" to "",
            "avatarUrl" to avatarUrl?.trim()?.takeIf { it.isNotEmpty() && it.length <= 500 },
            "discoverable" to true,
            "privateAccount" to false,
            "followersCount" to 0L,
            "followingCount" to 0L,
            "videosCount" to 0L,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          ).filterValues { it != null }
        publicRef.set(publicPayload).await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, "users_public/$userId")
      Result.failure(e)
    }
  }

  override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> = flow {
    require(userId.isNotBlank()) { "User ID must not be blank." }
    val path = "users_public/$userId"
    emitAll(
      db.collection("users_public")
        .document(userId)
        .snapshots()
        .map { snapshot ->
          if (snapshot.exists()) {
            snapshot.toObject(
              UserPublicProfile::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
          } else {
            null
          }
        }
        .catch { error ->
          logAndRethrowIfNeeded(error, OperationType.GET, path, userId)
          throw error
        }
    )
  }

  override fun observePrivateAccount(userId: String): Flow<UserPrivateAccount?> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Cannot observe another user's private account record." }
    val path = "users/$userId"
    emitAll(
      db.collection("users")
        .document(userId)
        .snapshots()
        .map { snapshot ->
          if (snapshot.exists()) {
            snapshot.toObject(
              UserPrivateAccount::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
          } else {
            null
          }
        }
        .catch { error ->
          logAndRethrowIfNeeded(error, OperationType.GET, path, uid)
          throw error
        }
    )
  }

  override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> {
    val syncTriggerFlow: Flow<SessionSyncStatus?> =
      sessionSyncStatusFlow
        ?.filter { status -> !status.isSyncing && status.isSynced }
        ?.distinctUntilChangedBy { status -> "${status.userId}:${status.revision}" }
        ?: flowOf(null)

    return syncTriggerFlow
      .flatMapLatest { status ->
        flow {
          val uid = requireUserId()
          if (status != null && status.userId != uid) {
            emit(emptyList())
            return@flow
          }
          val creators =
            withTimeoutOrNull(WORKER_DISCOVERY_TIMEOUT_MILLIS) {
              fetchDiscoverCreatorsFromWorker(uid)
            }
          emit(creators ?: emptyList())
        }
      }
      .onStart { emit(emptyList()) }
      .catch { error ->
        val firestoreError =
          generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) {
          currentCoroutineContext().ensureActive()
        }
        val uid = currentUserIdProvider()
        if (uid != null) {
          logAndRethrowIfNeeded(error, OperationType.LIST, "users_public", uid)
        }
        emit(emptyList())
      }
  }

  private suspend fun fetchDiscoverCreatorsFromWorker(
    uid: String,
    workerBaseUrl: String = this.workerBaseUrl,
  ): List<UserPublicProfile>? {
    if (currentUserIdProvider() != uid) return null
    val workerUrl =
      PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl) ?: return null
    return try {
      val idToken = idTokenProvider()?.trim().orEmpty()
      if (idToken.isBlank()) return null
      val installationId =
        try {
          installationIdProvider()?.trim()?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        } ?: return null
      val rawBody =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          pushDispatchClient.fetchDiscoverCreators(
            workerBaseUrl = workerUrl,
            firebaseIdToken = idToken,
            installationId = installationId,
          )
        } ?: return null
      val json = org.json.JSONObject(rawBody)
      val arr = json.optJSONArray("creators") ?: return emptyList()
      buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          val creatorId = obj.optString("userId", "").trim()
          val isPrivate = obj.optBoolean("privateAccount", false)
          val isDiscoverable = obj.optBoolean("discoverable", true)
          if (creatorId.isBlank() || creatorId == uid || isPrivate || !isDiscoverable) continue
          add(
            UserPublicProfile(
              id = creatorId,
              userId = creatorId,
              username = obj.optString("username", ""),
              displayName = obj.optString("displayName", ""),
              bio = obj.optString("bio", ""),
              avatarUrl = obj.optString("avatarUrl", "").takeIf { it.isNotBlank() },
              discoverable = isDiscoverable,
              privateAccount = isPrivate,
              followersCount = obj.optLong("followersCount", 0L),
              followingCount = obj.optLong("followingCount", 0L),
              videosCount = obj.optLong("videosCount", 0L),
            )
          )
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }
  }

  override fun observeFollowing(userId: String): Flow<List<FollowEdge>> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Cannot observe another user's private following list." }
    val path = "users/$userId/following"
    emitAll(
      db.collection("users")
        .document(userId)
        .collection("following")
        .snapshots()
        .map { snapshot ->
          snapshot.toObjects(
            FollowEdge::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
        }
        .catch { error ->
          logAndRethrowIfNeeded(error, OperationType.LIST, path, uid)
          throw error
        }
    )
  }

  override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> = flow {
    val uid = requireUserId()
    require(userId.isNotBlank()) { "User ID must not be blank." }
    val path = "users/$userId/followers"
    emitAll(
      db.collection("users")
        .document(userId)
        .collection("followers")
        .snapshots()
        .map { snapshot ->
          snapshot.toObjects(
            FollowerEdge::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
        }
        .catch { error ->
          logAndRethrowIfNeeded(error, OperationType.LIST, path, uid)
          throw error
        }
    )
  }

  override fun observeBlockedUsers(userId: String): Flow<List<BlockedAccount>> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Cannot observe another user's blocked accounts list." }
    val path = "users/$userId/blocked"
    emitAll(
      db.collection("users")
        .document(userId)
        .collection("blocked")
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(
              BlockedAccount::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            .sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
        }
        .catch { error ->
          logAndRethrowIfNeeded(error, OperationType.LIST, path, uid)
          throw error
        }
    )
  }

  override fun observeDeviceSessions(userId: String): Flow<List<DeviceSession>> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Cannot observe another user's device sessions." }
    val path = "users/$userId/sessions"
    emitAll(
      db.collection("users")
        .document(userId)
        .collection("sessions")
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(
              DeviceSession::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            .sortedByDescending { it.lastActiveAt ?: it.createdAt ?: Timestamp(0, 0) }
        }
        .catch { error ->
          logAndRethrowIfNeeded(error, OperationType.LIST, path, uid)
          throw error
        }
    )
  }

  override fun observeCurrentSessionRevoked(
    userId: String,
    installationId: String,
  ): Flow<Boolean> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Cannot observe another user's session revocation state." }
    if (installationId.isBlank()) {
      emit(false)
      return@flow
    }
    val path = "users/$userId/sessions/$installationId"
    emitAll(
      db.collection("users")
        .document(userId)
        .collection("sessions")
        .document(installationId)
        .snapshots()
        .map { snap -> snap.exists() && (snap.getBoolean("revoked") == true) }
        .catch { error ->
          logAndRethrowIfNeeded(error, OperationType.GET, path, uid)
          emit(false)
        }
    )
  }

  override suspend fun updatePublicProfile(
    userId: String,
    displayName: String,
    username: String,
    bio: String,
  ): Result<Unit> {
    val path = "users_public/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot update another user's profile." }

      val trimmedDisplay = displayName.trim()
      val normalizedUsername = username.trim().lowercase()
      val trimmedBio = bio.trim()

      require(trimmedDisplay.length in 1..50) {
        "Display name must be between 1 and 50 characters."
      }
      require(normalizedUsername.length in 3..30 && USERNAME_REGEX.matches(normalizedUsername)) {
        "Username must be 3-30 lowercase letters, numbers, underscores, or dots."
      }
      require(trimmedBio.length <= 200) {
        "Bio must be 200 characters or fewer."
      }

      db.collection("users_public")
        .document(uid)
        .update(
          mapOf(
            "displayName" to trimmedDisplay,
            "username" to normalizedUsername,
            "bio" to trimmedBio,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun updateAvatarUrl(userId: String, avatarUrl: String?): Result<Unit> {
    val path = "users_public/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot update another user's profile photo." }
      val cleanUrl = avatarUrl?.trim()?.takeIf { it.isNotEmpty() }
      if (cleanUrl != null) {
        require(cleanUrl.startsWith("https://") && cleanUrl.length <= 500) {
          "Profile image URL must be HTTPS and 500 characters or fewer."
        }
      }

      val payload =
        mapOf(
          "avatarUrl" to (cleanUrl ?: FieldValue.delete()),
          "updatedAt" to FieldValue.serverTimestamp(),
        )
      db.collection("users_public").document(uid).update(payload).await()

      runCatching {
        val parsed = cleanUrl?.let { android.net.Uri.parse(it) }
        auth.currentUser?.updateProfile(userProfileChangeRequest { photoUri = parsed })?.await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun updateDateOfBirth(userId: String, dateOfBirth: String): Result<Unit> {
    val path = "users/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot update another user's date of birth." }
      val cleanDob = dateOfBirth.trim()
      require(DOB_REGEX.matches(cleanDob)) {
        "Enter date of birth in YYYY-MM-DD format."
      }
      db.collection("users")
        .document(uid)
        .update(
          mapOf(
            "dateOfBirth" to cleanDob,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun syncEmailAfterVerification(userId: String, verifiedEmail: String): Result<Unit> {
    val path = "users/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot update another user's email." }
      val cleanEmail = verifiedEmail.trim()
      require(cleanEmail.length in 3..254 && cleanEmail.contains("@")) {
        "Invalid verified email address."
      }
      db.collection("users")
        .document(uid)
        .update(
          mapOf(
            "email" to cleanEmail,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun updatePhoneNumberRecord(userId: String, phoneNumberE164: String): Result<Unit> {
    val path = "users/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot update another user's phone number." }
      val cleanPhone = phoneNumberE164.trim()
      require(E164_PHONE_REGEX.matches(cleanPhone)) {
        "Phone number must be in international E.164 format (e.g. +14155552671)."
      }
      db.collection("users")
        .document(uid)
        .update(
          mapOf(
            "phoneNumber" to cleanPhone,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun updatePrivateAccount(userId: String, privateAccount: Boolean): Result<Unit> {
    val path = "users_public/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot update another user's privacy settings." }
      db.collection("users_public")
        .document(uid)
        .update(
          mapOf(
            "privateAccount" to privateAccount,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun blockUser(currentUserId: String, target: UserPublicProfile): Result<Unit> {
    val path = "users/$currentUserId/blocked/${target.userId}"
    return try {
      val uid = requireUserId()
      check(uid == currentUserId) { "Authenticated user mismatch." }
      require(target.userId.isNotBlank() && target.userId != uid) {
        "Invalid user to block."
      }

      val blockRef = db.collection("users").document(uid).collection("blocked").document(target.userId)
      val outgoingFollowingRef =
        db.collection("users").document(uid).collection("following").document(target.userId)
      val outgoingFollowerRef =
        db.collection("users").document(target.userId).collection("followers").document(uid)
      val incomingFollowingRef =
        db.collection("users").document(target.userId).collection("following").document(uid)
      val incomingFollowerRef =
        db.collection("users").document(uid).collection("followers").document(target.userId)
      val selfProfileRef = db.collection("users_public").document(uid)
      val targetProfileRef = db.collection("users_public").document(target.userId)

      db.runTransaction { tx ->
        val existingBlockSnap = tx.get(blockRef)
        val outgoingFollowingSnap = tx.get(outgoingFollowingRef)
        val outgoingFollowerSnap = tx.get(outgoingFollowerRef)
        val incomingFollowingSnap = tx.get(incomingFollowingRef)
        val incomingFollowerSnap = tx.get(incomingFollowerRef)
        val selfSnap = tx.get(selfProfileRef)
        val targetSnap = tx.get(targetProfileRef)

        if (!existingBlockSnap.exists()) {
          val blockPayload =
            mapOf(
              "blockedUserId" to target.userId,
              "blockedUsername" to target.username.trim().ifBlank { "vynoza_user" }.take(30),
              "blockedDisplayName" to
                target.displayName.trim().ifBlank { target.username.ifBlank { "VYNOZA User" } }.take(50),
              "blockedAvatarUrl" to target.avatarUrl?.trim()?.takeIf { it.isNotBlank() && it.length <= 500 },
              "createdAt" to FieldValue.serverTimestamp(),
            ).filterValues { it != null }
          tx.set(blockRef, blockPayload)
        }

        if (outgoingFollowingSnap.exists()) tx.delete(outgoingFollowingRef)
        if (outgoingFollowerSnap.exists()) tx.delete(outgoingFollowerRef)
        if (incomingFollowingSnap.exists()) tx.delete(incomingFollowingRef)
        if (incomingFollowerSnap.exists()) tx.delete(incomingFollowerRef)

        if (selfSnap.exists()) {
          val curFollowing = (selfSnap.getLong("followingCount") ?: 0L).coerceAtLeast(0L)
          val curFollowers = (selfSnap.getLong("followersCount") ?: 0L).coerceAtLeast(0L)
          val nextFollowing =
            if (outgoingFollowingSnap.exists() && curFollowing > 0L) curFollowing - 1L else curFollowing
          val nextFollowers =
            if (incomingFollowerSnap.exists() && curFollowers > 0L) curFollowers - 1L else curFollowers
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
            if ((outgoingFollowerSnap.exists() || outgoingFollowingSnap.exists()) && curFollowers > 0L) {
              curFollowers - 1L
            } else {
              curFollowers
            }
          val nextFollowing =
            if (incomingFollowingSnap.exists() && curFollowing > 0L) curFollowing - 1L else curFollowing
          if (nextFollowers != curFollowers || nextFollowing != curFollowing) {
            val updates = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
            if (nextFollowers != curFollowers) updates["followersCount"] = nextFollowers
            if (nextFollowing != curFollowing) updates["followingCount"] = nextFollowing
            tx.update(targetProfileRef, updates)
          }
        }
      }.await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  override suspend fun unblockUser(currentUserId: String, targetUserId: String): Result<Unit> {
    val path = "users/$currentUserId/blocked/$targetUserId"
    return try {
      val uid = requireUserId()
      check(uid == currentUserId) { "Authenticated user mismatch." }
      require(targetUserId.isNotBlank()) { "Invalid target user ID." }
      db.collection("users").document(uid).collection("blocked").document(targetUserId).delete().await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  override suspend fun findDiscoverableUserByUsername(username: String): Result<UserPublicProfile?> {
    val clean = username.trim().removePrefix("@").lowercase()
    if (clean.length !in 3..30 || !USERNAME_REGEX.matches(clean)) {
      return Result.success(null)
    }
    return try {
      val uid = requireUserId()
      val workerUrl =
        PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl) ?: return Result.success(null)
      val idToken =
        try {
          idTokenProvider()?.trim().orEmpty()
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          ""
        }
      val installationId =
        try {
          installationIdProvider()?.trim()?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        }
      if (idToken.isBlank() || installationId == null) {
        return Result.success(null)
      }
      val rawBody =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
          pushDispatchClient.lookupDiscoverableUsername(
            workerBaseUrl = workerUrl,
            firebaseIdToken = idToken,
            username = clean,
            installationId = installationId,
          )
        } ?: return Result.success(null)
      val obj = org.json.JSONObject(rawBody).optJSONObject("creator") ?: return Result.success(null)
      val creatorId = obj.optString("userId", "").trim()
      val isPrivate = obj.optBoolean("privateAccount", false)
      val isDiscoverable = obj.optBoolean("discoverable", true)
      if (creatorId.isBlank() || isPrivate || !isDiscoverable) {
        return Result.success(null)
      }
      if (creatorId != uid && !canInteractWithUser(creatorId)) {
        return Result.success(null)
      }
      Result.success(
        UserPublicProfile(
          id = creatorId,
          userId = creatorId,
          username = obj.optString("username", clean),
          displayName = obj.optString("displayName", ""),
          bio = obj.optString("bio", ""),
          avatarUrl = obj.optString("avatarUrl", "").takeIf { it.isNotBlank() },
          discoverable = isDiscoverable,
          privateAccount = isPrivate,
          followersCount = obj.optLong("followersCount", 0L),
          followingCount = obj.optLong("followingCount", 0L),
          videosCount = obj.optLong("videosCount", 0L),
        )
      )
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      Result.success(null)
    }
  }

  override suspend fun canInteractWithUser(targetUserId: String): Boolean {
    if (targetUserId.isBlank()) return false
    val uid = auth.currentUser?.uid ?: return false
    if (uid == targetUserId) return true
    return try {
      val snap = db.collection("users_public").document(targetUserId).get().await()
      snap.exists()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }
  }

  override suspend fun followCreator(
    currentUserId: String,
    currentUsername: String,
    target: UserPublicProfile,
  ): Result<Unit> {
    val path = "users/$currentUserId/following/${target.userId}"
    return try {
      val uid = requireUserId()
      check(uid == currentUserId) { "Authenticated user mismatch." }
      require(target.userId.isNotBlank() && target.userId != uid) {
        "Invalid follow target."
      }

      val followingEdgeRef =
        db.collection("users").document(uid).collection("following").document(target.userId)
      val followerEdgeRef =
        db.collection("users").document(target.userId).collection("followers").document(uid)
      val selfProfileRef = db.collection("users_public").document(uid)
      val targetProfileRef = db.collection("users_public").document(target.userId)

      val resolvedActorUsername =
        currentUsername
          .trim()
          .lowercase()
          .takeIf { it.length in 3..30 && USERNAME_REGEX.matches(it) }
          ?: deriveValidUsername(auth.currentUser?.displayName, uid)

      val createdNotifId =
        db.runTransaction { tx ->
          // Firestore transactions require all reads before any writes.
          val followingEdgeSnap = tx.get(followingEdgeRef)
          val followerEdgeSnap = tx.get(followerEdgeRef)
          val selfSnap = tx.get(selfProfileRef)
          val targetSnap = tx.get(targetProfileRef)

          check(targetSnap.exists()) { "Creator profile was not found." }
          val alreadyFollowing = followingEdgeSnap.exists()
          val alreadyHasFollowerRecord = followerEdgeSnap.exists()
          if (alreadyFollowing && alreadyHasFollowerRecord) {
            return@runTransaction null
          }

          val finalActorUsername =
            selfSnap
              .takeIf { it.exists() }
              ?.getString("username")
              ?.takeIf { it.length in 3..30 && USERNAME_REGEX.matches(it) }
              ?: resolvedActorUsername

          if (!alreadyFollowing) {
            val resolvedTargetUsername =
              targetSnap.getString("username")?.takeIf { it.length in 3..30 }
                ?: target.username.trim().lowercase().takeIf { it.length in 3..30 }
                ?: deriveValidUsername(target.displayName, target.userId)

            tx.set(
              followingEdgeRef,
              mapOf(
                "followerId" to uid,
                "targetUserId" to target.userId,
                "targetUsername" to resolvedTargetUsername,
                "createdAt" to FieldValue.serverTimestamp(),
              ),
            )
            if (selfSnap.exists()) {
              val currentFollowing = (selfSnap.getLong("followingCount") ?: 0L).coerceAtLeast(0L)
              tx.update(
                selfProfileRef,
                mapOf(
                  "followingCount" to (currentFollowing + 1L),
                  "updatedAt" to FieldValue.serverTimestamp(),
                ),
              )
            }
          }

          if (!alreadyHasFollowerRecord) {
            tx.set(
              followerEdgeRef,
              mapOf(
                "followerId" to uid,
                "targetUserId" to target.userId,
                "followerUsername" to finalActorUsername,
                "createdAt" to FieldValue.serverTimestamp(),
              ),
            )
            val currentFollowers = (targetSnap.getLong("followersCount") ?: 0L).coerceAtLeast(0L)
            tx.update(
              targetProfileRef,
              mapOf(
                "followersCount" to (currentFollowers + 1L),
                "updatedAt" to FieldValue.serverTimestamp(),
              ),
            )
          }

          if (!alreadyFollowing) {
            val notifRef =
              db.collection("users")
                .document(target.userId)
                .collection("notifications")
                .document()
            tx.set(
              notifRef,
              mapOf(
                "recipientId" to target.userId,
                "actorId" to uid,
                "actorUsername" to finalActorUsername,
                "type" to "follow",
                "message" to "@$finalActorUsername started following you",
                "read" to false,
                "createdAt" to FieldValue.serverTimestamp(),
              ),
            )
            notifRef.id
          } else {
            null
          }
        }.await()

      if (createdNotifId != null) {
        pushDispatchScheduler.schedule(
          PushNotificationDispatchRequest(
            notificationId = createdNotifId,
            type = "follow",
            recipientId = target.userId,
          )
        )
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  override suspend fun unfollowCreator(currentUserId: String, targetUserId: String): Result<Unit> {
    val path = "users/$currentUserId/following/$targetUserId"
    return try {
      val uid = requireUserId()
      check(uid == currentUserId) { "Authenticated user mismatch." }
      require(targetUserId.isNotBlank() && targetUserId != uid) {
        "Invalid unfollow target."
      }
      val followingEdgeRef =
        db.collection("users").document(uid).collection("following").document(targetUserId)
      val followerEdgeRef =
        db.collection("users").document(targetUserId).collection("followers").document(uid)
      val selfProfileRef = db.collection("users_public").document(uid)
      val targetProfileRef = db.collection("users_public").document(targetUserId)

      db.runTransaction { tx ->
        // Firestore transactions require all reads before any writes.
        val followingEdgeSnap = tx.get(followingEdgeRef)
        val followerEdgeSnap = tx.get(followerEdgeRef)
        val selfSnap = tx.get(selfProfileRef)
        val targetSnap = tx.get(targetProfileRef)

        val hasFollowing = followingEdgeSnap.exists()
        val hasFollower = followerEdgeSnap.exists()
        if (!hasFollowing && !hasFollower) {
          return@runTransaction
        }

        if (hasFollowing) {
          tx.delete(followingEdgeRef)
          if (selfSnap.exists()) {
            val currentFollowing = (selfSnap.getLong("followingCount") ?: 0L).coerceAtLeast(0L)
            if (currentFollowing > 0L) {
              tx.update(
                selfProfileRef,
                mapOf(
                  "followingCount" to (currentFollowing - 1L),
                  "updatedAt" to FieldValue.serverTimestamp(),
                ),
              )
            }
          }
        }
        if (hasFollower) {
          tx.delete(followerEdgeRef)
        }
        if ((hasFollower || hasFollowing) && targetSnap.exists()) {
          val currentFollowers = (targetSnap.getLong("followersCount") ?: 0L).coerceAtLeast(0L)
          if (currentFollowers > 0L) {
            tx.update(
              targetProfileRef,
              mapOf(
                "followersCount" to (currentFollowers - 1L),
                "updatedAt" to FieldValue.serverTimestamp(),
              ),
            )
          }
        }
      }.await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  private fun logAndRethrowIfNeeded(
    error: Throwable,
    operationType: OperationType,
    path: String,
    expectedUid: String,
  ) {
    val firestoreError =
      generateSequence(error) { it.cause }
        .filterIsInstance<FirebaseFirestoreException>()
        .firstOrNull()
    if (firestoreError == null && error is CancellationException) throw error
    val exceptionToLog = firestoreError ?: (error as? Exception)
    if (exceptionToLog != null && currentUserIdProvider() == expectedUid) {
      handleFirestoreError(exceptionToLog, operationType, path)
    }
  }

  companion object {
    private const val WORKER_DISCOVERY_TIMEOUT_MILLIS = 8000L
    private val USERNAME_REGEX = Regex("^[a-z0-9_.]+$")
    private val DOB_REGEX = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
    private val E164_PHONE_REGEX = Regex("^\\+[1-9][0-9]{6,14}$")

    internal fun deriveValidUsername(displayName: String?, uid: String): String {
      val base =
        displayName
          ?.lowercase()
          ?.replace(Regex("[^a-z0-9_.]"), "")
          ?.take(20)
          .orEmpty()
      val suffix = uid.lowercase().replace(Regex("[^a-z0-9]"), "").take(6)
      val candidate =
        if (base.length >= 3) {
          "${base}_$suffix".take(30)
        } else {
          "vynoza_${suffix.padEnd(4, '0')}".take(30)
        }
      return candidate
    }
  }
}
