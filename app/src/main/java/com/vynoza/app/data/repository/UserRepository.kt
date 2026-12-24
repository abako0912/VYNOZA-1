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
import com.vynoza.app.core.model.MessagePrivacy
import com.vynoza.app.core.model.UserInterestsPreference
import com.vynoza.app.core.model.UserPrivateAccount
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.push.NoOpPushDispatchScheduler
import com.vynoza.app.push.PushDispatchClient
import com.vynoza.app.push.PushDispatchScheduler
import com.vynoza.app.push.PushNotificationDispatchRequest
import com.vynoza.app.push.SessionSyncStatus
import com.vynoza.app.push.WorkManagerPushDispatchScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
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
import java.util.concurrent.ConcurrentHashMap

interface VynozaUserSource {
  fun observePublicProfile(userId: String): Flow<UserPublicProfile?>
  fun observeCachedProfiles(): StateFlow<Map<String, UserPublicProfile>> = EMPTY_PROFILE_CACHE
  suspend fun prefetchPublicProfiles(userIds: Collection<String>, forceRefresh: Boolean = false) {}
  fun invalidateProfileCache(userId: String? = null) {}
  fun updateVerifiedBadgeInCache(userId: String, isVerified: Boolean) {}
  fun observeServerVerifiedOwnerUid(): StateFlow<String?> = EMPTY_VERIFIED_OWNER_UID
  fun setServerVerifiedOwnerUid(uid: String?) {}
  fun observePrivateAccount(userId: String): Flow<UserPrivateAccount?> = flowOf(null)
  fun observeDiscoverCreators(): Flow<List<UserPublicProfile>>
  fun observeFollowing(userId: String): Flow<List<FollowEdge>>
  fun observeUserFollowing(userId: String): Flow<List<FollowEdge>> = flowOf(emptyList())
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

  suspend fun updateListPrivacy(
    userId: String,
    showFollowersList: Boolean,
    showFollowingList: Boolean,
  ): Result<Unit> = Result.success(Unit)

  suspend fun updateMessagePrivacy(
    userId: String,
    messagePrivacy: MessagePrivacy,
  ): Result<Unit> = Result.success(Unit)

  suspend fun updateAllowVideoDownloads(
    userId: String,
    allowVideoDownloads: Boolean,
  ): Result<Unit> = Result.success(Unit)

  suspend fun fetchUserInterests(userId: String): Result<UserInterestsPreference?> =
    Result.success(null)

  suspend fun saveUserInterests(
    userId: String,
    interests: List<String>,
    onboardingCompleted: Boolean,
  ): Result<Unit> = Result.success(Unit)

  suspend fun touchPresence(userId: String) {}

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

  suspend fun checkUsernameAvailability(
    username: String,
    currentUserId: String? = null,
  ): Result<UsernameAvailabilityResult> =
    Result.success(
      UsernameAvailabilityResult(
        status = UsernameAvailabilityStatus.AVAILABLE,
        normalizedUsername = UserRepository.normalizeUsername(username),
        message = "Available",
      )
    )

  suspend fun unfollowCreator(currentUserId: String, targetUserId: String): Result<Unit>

  private companion object {
    val EMPTY_PROFILE_CACHE: StateFlow<Map<String, UserPublicProfile>> =
      MutableStateFlow(emptyMap())
    val EMPTY_VERIFIED_OWNER_UID: StateFlow<String?> =
      MutableStateFlow(null)
  }
}

enum class UsernameAvailabilityStatus {
  AVAILABLE,
  TAKEN,
  INVALID_FORMAT,
}

data class UsernameAvailabilityResult(
  val status: UsernameAvailabilityStatus,
  val normalizedUsername: String,
  val isOwnUsername: Boolean = false,
  val message: String? = null,
) {
  val isAvailable: Boolean get() = status == UsernameAvailabilityStatus.AVAILABLE
}

class UsernameAlreadyTakenException(
  message: String = UserRepository.USERNAME_TAKEN_MESSAGE,
) : IllegalStateException(message)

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

  private data class CachedProfileEntry(
    val profile: UserPublicProfile,
    val fetchedAtMs: Long,
  )

  private val profileCache = ConcurrentHashMap<String, CachedProfileEntry>()
  private val _cachedProfilesFlow = MutableStateFlow<Map<String, UserPublicProfile>>(emptyMap())
  private val _serverVerifiedOwnerUid = MutableStateFlow<String?>(null)
  private val _discoverRefreshTrigger = MutableStateFlow(0)
  private val profileFetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val inFlightProfileFetches = ConcurrentHashMap<String, Deferred<UserPublicProfile?>>()
  private val missingOrBlockedCooldown = ConcurrentHashMap<String, Long>()
  @Volatile private var lastPresenceHeartbeatMs: Long = 0L

  private fun requireUserId(): String =
    currentUserIdProvider()
      ?: throw IllegalStateException("User must be signed in before accessing Firestore.")

  override fun observeCachedProfiles(): StateFlow<Map<String, UserPublicProfile>> =
    _cachedProfilesFlow.asStateFlow()

  override fun invalidateProfileCache(userId: String?) {
    val target = userId?.trim()?.takeIf { it.isNotEmpty() }
    if (target != null) {
      profileCache[target]?.let { existing ->
        profileCache[target] = existing.copy(fetchedAtMs = 0L)
      }
      missingOrBlockedCooldown.remove(target)
    } else {
      profileCache.keys.toList().forEach { key ->
        profileCache[key]?.let { existing ->
          profileCache[key] = existing.copy(fetchedAtMs = 0L)
        }
      }
      missingOrBlockedCooldown.clear()
    }
    _discoverRefreshTrigger.value += 1
  }

  override fun updateVerifiedBadgeInCache(userId: String, isVerified: Boolean) {
    val target = userId.trim().takeIf { it.isNotEmpty() } ?: return
    val existing = profileCache[target]
    if (existing != null) {
      val updated = existing.profile.copy(verifiedOwner = isVerified)
      profileCache[target] = CachedProfileEntry(profile = updated, fetchedAtMs = 0L)
      _cachedProfilesFlow.value =
        profileCache.entries.associate { (k, v) -> k to v.profile }
    }
    missingOrBlockedCooldown.remove(target)
    _discoverRefreshTrigger.value += 1
  }

  override fun observeServerVerifiedOwnerUid(): StateFlow<String?> =
    _serverVerifiedOwnerUid.asStateFlow()

  override fun setServerVerifiedOwnerUid(uid: String?) {
    val normalized = uid?.trim()?.takeIf { it.isNotEmpty() }
    val previous = _serverVerifiedOwnerUid.value
    if (previous == normalized) return
    _serverVerifiedOwnerUid.value = normalized

    var cacheChanged = false
    if (previous != null) {
      profileCache[previous]?.let { entry ->
        if (entry.profile.verifiedOwner) {
          profileCache[previous] = entry.copy(profile = entry.profile.copy(verifiedOwner = false))
          cacheChanged = true
        }
      }
    }
    if (normalized != null) {
      profileCache[normalized]?.let { entry ->
        if (!entry.profile.verifiedOwner) {
          profileCache[normalized] = entry.copy(profile = entry.profile.copy(verifiedOwner = true))
          cacheChanged = true
        }
      }
    }
    if (cacheChanged) {
      _cachedProfilesFlow.value =
        profileCache.entries.associate { (k, v) -> k to v.profile }
    }
  }

  private fun applyServerOwnerVerification(profile: UserPublicProfile): UserPublicProfile {
    val verifiedUid = _serverVerifiedOwnerUid.value?.takeIf { it.isNotBlank() } ?: return profile
    val resolvedId = profile.userId.ifBlank { profile.id }.trim()
    return if (resolvedId == verifiedUid && !profile.verifiedOwner) {
      profile.copy(verifiedOwner = true)
    } else {
      profile
    }
  }

  private fun cacheProfiles(profiles: List<UserPublicProfile>, fetchedAtMs: Long = System.currentTimeMillis()) {
    if (profiles.isEmpty()) return
    var changed = false
    profiles.forEach { profile ->
      val key = profile.userId.ifBlank { profile.id }.trim()
      if (key.isBlank()) return@forEach
      missingOrBlockedCooldown.remove(key)
      val idNormalized =
        if (profile.userId == key && profile.id == key) profile
        else profile.copy(id = key, userId = key)
      val normalized = applyServerOwnerVerification(idNormalized)
      val previous = profileCache[key]
      if (previous?.profile != normalized || previous.fetchedAtMs < fetchedAtMs) {
        profileCache[key] = CachedProfileEntry(profile = normalized, fetchedAtMs = fetchedAtMs)
        changed = true
      }
    }
    if (changed) {
      _cachedProfilesFlow.value =
        profileCache.entries.associate { (k, v) -> k to v.profile }
    }
  }

  override suspend fun prefetchPublicProfiles(
    userIds: Collection<String>,
    forceRefresh: Boolean,
  ) {
    if (currentUserIdProvider().isNullOrBlank() || userIds.isEmpty()) return
    val now = System.currentTimeMillis()
    val candidates =
      userIds
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() && PROFILE_ID_REGEX.matches(it) }
        .distinct()
        .filter { id ->
          val cached = profileCache[id]
          val blockedUntil = missingOrBlockedCooldown[id] ?: 0L
          val cacheFresh = cached != null && (now - cached.fetchedAtMs) < PROFILE_CACHE_TTL_MS
          val inCooldown = (now - blockedUntil) < MISSING_PROFILE_COOLDOWN_MS
          forceRefresh || (!cacheFresh && !inCooldown)
        }
        .take(MAX_PREFETCH_BATCH_SIZE)
        .toList()
    if (candidates.isEmpty()) return

    val fetchedProfiles = mutableListOf<UserPublicProfile>()
    val tasks =
      candidates.map { targetId ->
        val deferred =
          inFlightProfileFetches.computeIfAbsent(targetId) {
            profileFetchScope.async {
              try {
                val snap = db.collection("users_public").document(targetId).get().await()
                if (snap.exists()) {
                  snap.toObject(
                    UserPublicProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                  )
                } else {
                  missingOrBlockedCooldown[targetId] = System.currentTimeMillis()
                  null
                }
              } catch (e: CancellationException) {
                throw e
              } catch (_: Exception) {
                missingOrBlockedCooldown[targetId] = System.currentTimeMillis()
                null
              } finally {
                inFlightProfileFetches.remove(targetId)
              }
            }
          }
        targetId to deferred
      }
    tasks.forEach { (_, deferred) ->
      deferred.await()?.let { fetchedProfiles.add(it) }
    }
    if (fetchedProfiles.isNotEmpty()) {
      cacheProfiles(fetchedProfiles, fetchedAtMs = System.currentTimeMillis())
    }
  }

  override suspend fun checkUsernameAvailability(
    username: String,
    currentUserId: String?,
  ): Result<UsernameAvailabilityResult> {
    return try {
      val normalized = normalizeUsername(username)
      if (normalized.length !in 3..30 || !USERNAME_REGEX.matches(normalized)) {
        return Result.success(
          UsernameAvailabilityResult(
            status = UsernameAvailabilityStatus.INVALID_FORMAT,
            normalizedUsername = normalized,
            message = "3-30 lowercase letters, numbers, underscores, or dots",
          )
        )
      }
      val doc = db.collection("usernames").document(normalized).get().await()
      if (!doc.exists()) {
        Result.success(
          UsernameAvailabilityResult(
            status = UsernameAvailabilityStatus.AVAILABLE,
            normalizedUsername = normalized,
            message = "Available",
          )
        )
      } else {
        val ownerUid = doc.getString("userId")
        val effectiveUid = currentUserId ?: currentUserIdProvider()
        val isOwn = !effectiveUid.isNullOrBlank() && ownerUid == effectiveUid
        if (isOwn) {
          Result.success(
            UsernameAvailabilityResult(
              status = UsernameAvailabilityStatus.AVAILABLE,
              normalizedUsername = normalized,
              isOwnUsername = true,
              message = "Your current username",
            )
          )
        } else {
          Result.success(
            UsernameAvailabilityResult(
              status = UsernameAvailabilityStatus.TAKEN,
              normalizedUsername = normalized,
              message = "Already taken",
            )
          )
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, "usernames/${normalizeUsername(username)}")
      Result.failure(e)
    }
  }

  suspend fun ensureUserInitialized(
    userId: String,
    email: String?,
    displayName: String?,
    avatarUrl: String?,
    preferredUsername: String? = null,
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

        val normalizedPreferred = preferredUsername?.let(::normalizeUsername)?.takeIf { it.isNotBlank() }
        if (normalizedPreferred != null) {
          require(normalizedPreferred.length in 3..30 && USERNAME_REGEX.matches(normalizedPreferred)) {
            "Username must be 3-30 lowercase letters, numbers, underscores, or dots."
          }
          val usernameRef = db.collection("usernames").document(normalizedPreferred)
          val claimed =
            runCatching {
              db.runTransaction { tx ->
                val existingPublic = tx.get(publicRef)
                if (existingPublic.exists()) return@runTransaction true
                val existingReservation = tx.get(usernameRef)
                if (existingReservation.exists() && existingReservation.getString("userId") != uid) {
                  throw UsernameAlreadyTakenException()
                }
                val publicPayload =
                  mapOf(
                    "userId" to uid,
                    "username" to normalizedPreferred,
                    "displayName" to cleanDisplayName,
                    "bio" to "",
                    "avatarUrl" to avatarUrl?.trim()?.takeIf { it.isNotEmpty() && it.length <= 500 },
                    "discoverable" to true,
                    "privateAccount" to false,
                    "showFollowersList" to true,
                    "showFollowingList" to true,
                    "allowVideoDownloads" to true,
                    "followersCount" to 0L,
                    "followingCount" to 0L,
                    "videosCount" to 0L,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                  ).filterValues { it != null }
                tx.set(publicRef, publicPayload)
                if (!existingReservation.exists()) {
                  tx.set(
                    usernameRef,
                    mapOf(
                      "userId" to uid,
                      "username" to normalizedPreferred,
                      "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                  )
                }
                true
              }.await()
            }
          if (claimed.isFailure) {
            val err = claimed.exceptionOrNull()
            throw err ?: IllegalStateException("Could not reserve username: $normalizedPreferred")
          }
        } else {
          val baseUsername = deriveValidUsername(displayName, uid)
          var initialized = false
          for (attempt in 0..3) {
            val candidateUsername =
              if (attempt == 0) baseUsername
              else {
                val suffix = "${uid.lowercase().replace(Regex("[^a-z0-9]"), "").take(4)}$attempt"
                "${baseUsername.take((30 - suffix.length - 1).coerceAtLeast(3))}_$suffix"
              }
            val usernameRef = db.collection("usernames").document(candidateUsername)
            val claimed =
              runCatching {
                db.runTransaction { tx ->
                  val existingPublic = tx.get(publicRef)
                  if (existingPublic.exists()) return@runTransaction true
                  val existingReservation = tx.get(usernameRef)
                  if (existingReservation.exists() && existingReservation.getString("userId") != uid) {
                    throw UsernameAlreadyTakenException()
                  }
                  val publicPayload =
                    mapOf(
                      "userId" to uid,
                      "username" to candidateUsername,
                      "displayName" to cleanDisplayName,
                      "bio" to "",
                      "avatarUrl" to avatarUrl?.trim()?.takeIf { it.isNotEmpty() && it.length <= 500 },
                      "discoverable" to true,
                      "privateAccount" to false,
                      "showFollowersList" to true,
                      "showFollowingList" to true,
                      "allowVideoDownloads" to true,
                      "followersCount" to 0L,
                      "followingCount" to 0L,
                      "videosCount" to 0L,
                      "createdAt" to FieldValue.serverTimestamp(),
                      "updatedAt" to FieldValue.serverTimestamp(),
                    ).filterValues { it != null }
                  tx.set(publicRef, publicPayload)
                  if (!existingReservation.exists()) {
                    tx.set(
                      usernameRef,
                      mapOf(
                        "userId" to uid,
                        "username" to candidateUsername,
                        "updatedAt" to FieldValue.serverTimestamp(),
                      ),
                    )
                  }
                  true
                }.await()
              }
            if (claimed.isSuccess) {
              initialized = true
              break
            }
            val err = claimed.exceptionOrNull()
            if (err !is UsernameAlreadyTakenException && attempt == 3) {
              throw err ?: IllegalStateException("Failed to initialize user profile.")
            }
          }
          if (!initialized) {
            throw IllegalStateException("Could not reserve a unique username for this account.")
          }
        }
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
      combine(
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
          },
        _serverVerifiedOwnerUid,
      ) { loaded, verifiedUid ->
        if (loaded == null) {
          null
        } else {
          val resolvedId = loaded.userId.ifBlank { loaded.id }.trim()
          val verifiedProfile =
            if (!verifiedUid.isNullOrBlank() && resolvedId == verifiedUid && !loaded.verifiedOwner) {
              loaded.copy(verifiedOwner = true)
            } else {
              loaded
            }
          cacheProfiles(listOf(verifiedProfile))
          verifiedProfile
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

    return combine(syncTriggerFlow, _discoverRefreshTrigger) { status, refreshRev ->
      status to refreshRev
    }
      .flatMapLatest { (status, _) ->
        val uid = currentUserIdProvider()
        if (uid == null) {
          db.collection("users_public")
            .whereEqualTo("discoverable", true)
            .whereEqualTo("privateAccount", false)
            .limit(50)
            .snapshots()
            .map { snapshot ->
              val creators =
                snapshot
                  .toObjects(
                    UserPublicProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                  )
                  .filter { it.discoverable && !it.privateAccount }
              if (creators.isNotEmpty()) {
                cacheProfiles(creators)
              }
              creators
            }
            .catch { error ->
              val firestoreError =
                generateSequence(error) { it.cause }
                  .filterIsInstance<FirebaseFirestoreException>()
                  .firstOrNull()
              if (firestoreError == null && error is CancellationException) {
                currentCoroutineContext().ensureActive()
              }
              emit(emptyList())
            }
        } else {
          flow {
            if (status != null && status.userId != uid) {
              emit(emptyList())
              return@flow
            }
            val creators =
              withTimeoutOrNull(WORKER_DISCOVERY_TIMEOUT_MILLIS) {
                fetchDiscoverCreatorsFromWorker(uid)
              }
            if (!creators.isNullOrEmpty()) {
              cacheProfiles(creators)
            }
            emit(creators ?: emptyList())
          }
        }
      }
      .combine(_cachedProfilesFlow) { creators, cachedMap ->
        if (creators.isEmpty()) {
          emptyList()
        } else {
          creators.map { creator -> cachedMap[creator.userId] ?: creator }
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
              allowVideoDownloads = obj.optBoolean("allowVideoDownloads", true),
              verifiedOwner = obj.optBoolean("verifiedOwner", false),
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

  override fun observeUserFollowing(userId: String): Flow<List<FollowEdge>> = flow {
    val uid = requireUserId()
    require(userId.isNotBlank()) { "User ID must not be blank." }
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
      val normalizedUsername = normalizeUsername(username)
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

      val publicRef = db.collection("users_public").document(uid)
      val newUsernameRef = db.collection("usernames").document(normalizedUsername)

      db.runTransaction { tx ->
        val existingPublicSnap = tx.get(publicRef)
        check(existingPublicSnap.exists()) { "Profile record not found." }
        val existingUsername = existingPublicSnap.getString("username")?.let(::normalizeUsername)
        val isChangingUsername = existingUsername != normalizedUsername

        if (isChangingUsername) {
          val newReservationSnap = tx.get(newUsernameRef)
          if (newReservationSnap.exists() && newReservationSnap.getString("userId") != uid) {
            throw UsernameAlreadyTakenException()
          }
          val oldUsernameRef =
            existingUsername
              ?.takeIf { it.length in 3..30 && USERNAME_REGEX.matches(it) }
              ?.let { db.collection("usernames").document(it) }
          val oldReservationSnap = oldUsernameRef?.let { tx.get(it) }

          tx.update(
            publicRef,
            mapOf(
              "displayName" to trimmedDisplay,
              "username" to normalizedUsername,
              "bio" to trimmedBio,
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
          if (!newReservationSnap.exists()) {
            tx.set(
              newUsernameRef,
              mapOf(
                "userId" to uid,
                "username" to normalizedUsername,
                "updatedAt" to FieldValue.serverTimestamp(),
              ),
            )
          }
          if (oldUsernameRef != null && oldReservationSnap?.exists() == true &&
            oldReservationSnap.getString("userId") == uid
          ) {
            tx.delete(oldUsernameRef)
          }
        } else {
          // Preserve existing username during unrelated profile edits.
          tx.update(
            publicRef,
            mapOf(
              "displayName" to trimmedDisplay,
              "bio" to trimmedBio,
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
        }
      }.await()

      val updatedCached =
        profileCache[uid]?.profile?.copy(
          displayName = trimmedDisplay,
          username = normalizedUsername,
          bio = trimmedBio,
        )
      if (updatedCached != null) {
        cacheProfiles(listOf(updatedCached))
      }
      _discoverRefreshTrigger.value += 1
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: UsernameAlreadyTakenException) {
      Result.failure(e)
    } catch (e: FirebaseFirestoreException) {
      if (e.code == FirebaseFirestoreException.Code.ALREADY_EXISTS ||
        e.code == FirebaseFirestoreException.Code.ABORTED
      ) {
        Result.failure(UsernameAlreadyTakenException())
      } else {
        handleFirestoreError(e, OperationType.UPDATE, path)
        Result.failure(e)
      }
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

      val existingCached = profileCache[uid]?.profile
      if (existingCached != null) {
        cacheProfiles(listOf(existingCached.copy(avatarUrl = cleanUrl)))
      } else {
        invalidateProfileCache(uid)
      }
      _discoverRefreshTrigger.value += 1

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

  override suspend fun updateListPrivacy(
    userId: String,
    showFollowersList: Boolean,
    showFollowingList: Boolean,
  ): Result<Unit> {
    val path = "users_public/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot update another user's privacy settings." }
      db.collection("users_public")
        .document(uid)
        .update(
          mapOf(
            "showFollowersList" to showFollowersList,
            "showFollowingList" to showFollowingList,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      profileCache[uid]?.profile?.let { cached ->
        cacheProfiles(
          listOf(
            cached.copy(
              showFollowersList = showFollowersList,
              showFollowingList = showFollowingList,
            )
          )
        )
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun updateMessagePrivacy(
    userId: String,
    messagePrivacy: MessagePrivacy,
  ): Result<Unit> {
    val path = "users_public/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot update another user's message privacy." }
      db.collection("users_public")
        .document(uid)
        .update(
          mapOf(
            "messagePrivacy" to messagePrivacy.wireValue,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      profileCache[uid]?.profile?.let { cached ->
        cacheProfiles(listOf(cached.copy(messagePrivacy = messagePrivacy.wireValue)))
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun updateAllowVideoDownloads(
    userId: String,
    allowVideoDownloads: Boolean,
  ): Result<Unit> {
    val path = "users_public/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId) { "Cannot update another user's download privacy setting." }
      db.collection("users_public")
        .document(uid)
        .update(
          mapOf(
            "allowVideoDownloads" to allowVideoDownloads,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      profileCache[uid]?.profile?.let { cached ->
        cacheProfiles(listOf(cached.copy(allowVideoDownloads = allowVideoDownloads)))
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  override suspend fun touchPresence(userId: String) {
    val uid = currentUserIdProvider() ?: return
    if (uid != userId) return
    val now = System.currentTimeMillis()
    if (now - lastPresenceHeartbeatMs < PRESENCE_HEARTBEAT_INTERVAL_MS) return
    lastPresenceHeartbeatMs = now
    try {
      db.collection("users_public")
        .document(uid)
        .update(
          mapOf(
            "lastActiveAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // Presence update is best-effort and non-fatal.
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
      profileCache.remove(target.userId)
      missingOrBlockedCooldown[target.userId] = System.currentTimeMillis()
      _cachedProfilesFlow.value =
        profileCache.entries.associate { (k, v) -> k to v.profile }
      _discoverRefreshTrigger.value += 1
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
      val resolvedProfile =
        applyServerOwnerVerification(
          UserPublicProfile(
            id = creatorId,
            userId = creatorId,
            username = obj.optString("username", clean),
            displayName = obj.optString("displayName", ""),
            bio = obj.optString("bio", ""),
            avatarUrl = obj.optString("avatarUrl", "").takeIf { it.isNotBlank() },
            discoverable = isDiscoverable,
            privateAccount = isPrivate,
            verifiedOwner = obj.optBoolean("verifiedOwner", false),
            followersCount = obj.optLong("followersCount", 0L),
            followingCount = obj.optLong("followingCount", 0L),
            videosCount = obj.optLong("videosCount", 0L),
          )
        )
      cacheProfiles(listOf(resolvedProfile))
      Result.success(resolvedProfile)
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

  override suspend fun fetchUserInterests(userId: String): Result<UserInterestsPreference?> {
    val cleanUserId = userId.trim()
    val path = "users/$cleanUserId/preferences/interests"
    return try {
      val uid = requireUserId()
      check(uid == cleanUserId) { "Authenticated user mismatch while reading interests." }
      val snap =
        db.collection("users")
          .document(uid)
          .collection("preferences")
          .document("interests")
          .get()
          .await()
      if (!snap.exists()) {
        Result.success(null)
      } else {
        val rawInterests =
          (snap.get("interests") as? List<*>)
            ?.mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() && s.length <= 40 } }
            ?.distinct()
            ?.take(25)
            .orEmpty()
        val completed = snap.getBoolean("onboardingCompleted") ?: false
        val updatedAt = snap.getTimestamp("updatedAt")
        Result.success(
          UserInterestsPreference(
            interests = rawInterests,
            onboardingCompleted = completed,
            updatedAt = updatedAt,
          )
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, path)
      Result.failure(e)
    }
  }

  override suspend fun saveUserInterests(
    userId: String,
    interests: List<String>,
    onboardingCompleted: Boolean,
  ): Result<Unit> {
    val cleanUserId = userId.trim()
    val path = "users/$cleanUserId/preferences/interests"
    return try {
      val uid = requireUserId()
      check(uid == cleanUserId) { "Authenticated user mismatch while saving interests." }
      val sanitized =
        interests
          .map { it.trim() }
          .filter { it.isNotEmpty() && it.length <= 40 }
          .distinct()
          .take(25)
      val payload =
        mapOf(
          "interests" to sanitized,
          "onboardingCompleted" to onboardingCompleted,
          "updatedAt" to FieldValue.serverTimestamp(),
        )
      db.collection("users")
        .document(uid)
        .collection("preferences")
        .document("interests")
        .set(payload)
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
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
    private const val PROFILE_CACHE_TTL_MS = 30_000L
    private const val MISSING_PROFILE_COOLDOWN_MS = 60_000L
    private const val PRESENCE_HEARTBEAT_INTERVAL_MS = 60_000L
    private const val MAX_PREFETCH_BATCH_SIZE = 30
    const val USERNAME_TAKEN_MESSAGE = "This username is already taken."
    private val PROFILE_ID_REGEX = Regex("^[a-zA-Z0-9_\\-]{1,128}$")
    private val USERNAME_REGEX = Regex("^[a-z0-9_.]+$")
    private val DOB_REGEX = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
    private val E164_PHONE_REGEX = Regex("^\\+[1-9][0-9]{6,14}$")

    fun normalizeUsername(raw: String): String =
      raw.trim().removePrefix("@").lowercase()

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
