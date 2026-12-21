package com.vynoza.app.push

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import com.vynoza.app.BuildConfig
import com.vynoza.app.R
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.data.preferences.VynozaPreferencesSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

data class SessionSyncStatus(
  val userId: String? = null,
  val isSyncing: Boolean = false,
  val isSynced: Boolean = false,
  val revision: Int = 0,
)

interface VynozaPushSyncSource {
  val sessionSyncStatus: StateFlow<SessionSyncStatus>
    get() = DEFAULT_SESSION_SYNC_STATUS

  suspend fun syncSession(userId: String)
  suspend fun syncSessionAndCheckValid(userId: String): Boolean {
    syncSession(userId)
    return true
  }
  suspend fun forceSyncSessionAndCheckValid(userId: String): Boolean = syncSessionAndCheckValid(userId)
  suspend fun syncTokenForUser(userId: String, tokenOverride: String? = null)
  suspend fun removeCurrentDeviceToken(userId: String)
  suspend fun saveNotificationPreferences(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ): Result<Unit>

  suspend fun saveExpandedNotificationPreferences(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ): Result<Unit> =
    saveNotificationPreferences(
      userId = userId,
      pushEnabled = pushEnabled,
      likesEnabled = likesEnabled,
      commentsEnabled = commentsEnabled,
      followsEnabled = followsEnabled,
    )

  suspend fun saveMessagesNotificationPreference(
    userId: String,
    messagesEnabled: Boolean,
  ): Result<Unit> = Result.success(Unit)

  suspend fun revokeDeviceSession(userId: String, targetInstallationId: String): Result<Unit> =
    Result.success(Unit)

  companion object {
    internal val DEFAULT_SESSION_SYNC_STATUS: StateFlow<SessionSyncStatus> =
      MutableStateFlow(SessionSyncStatus(isSyncing = false, isSynced = true, revision = 1))
  }
}

class VynozaPushSyncRepository(
  private val db: FirebaseFirestore,
  private val preferencesSource: VynozaPreferencesSource,
  private val auth: FirebaseAuth = Firebase.auth,
  private val dispatchClient: PushDispatchClient = PushDispatchClient(),
  private val tokenFetcher: suspend () -> String? = {
    FirebaseMessaging.getInstance().token.await()
  },
  private val appContext: Context? = null,
  private val workerBaseUrl: String = BuildConfig.VYNOZA_PUSH_WORKER_URL,
  private val currentUserIdProvider: () -> String? = { auth.currentUser?.uid },
  private val idTokenProvider: suspend () -> String? = {
    auth.currentUser?.getIdToken(false)?.await()?.token?.trim()
  },
  private val syncCloudPreferencesOnSession: Boolean = true,
) : VynozaPushSyncSource {

  constructor(context: Context) : this(
    db =
      FirebaseFirestore.getInstance(
        context.applicationContext.getString(R.string.firestore_database_id)
      ),
    preferencesSource = VynozaPreferencesProvider.get(context.applicationContext),
    appContext = context.applicationContext,
  )

  private val sessionSyncMutex = Mutex()
  private var lastSyncedSessionKey: String? = null
  private val _sessionSyncStatus =
    MutableStateFlow(
      SessionSyncStatus(
        userId = auth.currentUser?.uid,
        isSyncing = false,
        isSynced = false,
        revision = 0,
      )
    )
  override val sessionSyncStatus: StateFlow<SessionSyncStatus> = _sessionSyncStatus.asStateFlow()

  override suspend fun syncSession(userId: String) {
    syncSessionAndCheckValid(userId)
  }

  override suspend fun forceSyncSessionAndCheckValid(userId: String): Boolean {
    lastSyncedSessionKey = null
    return syncSessionAndCheckValid(userId)
  }

  override suspend fun syncSessionAndCheckValid(userId: String): Boolean {
    if (currentUserIdProvider() != userId) return true
    return sessionSyncMutex.withLock {
      if (currentUserIdProvider() != userId) return@withLock true
      val installationId = runCatching { preferencesSource.getOrCreateInstallationId() }.getOrNull().orEmpty()
      val sessionKey = "$userId:$installationId"
      val currentStatus = _sessionSyncStatus.value
      if (installationId.isNotBlank() && lastSyncedSessionKey == sessionKey && currentStatus.isSynced) {
        flushPendingTokenRemovals(targetUserId = userId)
        syncTokenForUser(userId)
        return@withLock true
      }

      _sessionSyncStatus.value =
        SessionSyncStatus(
          userId = userId,
          isSyncing = true,
          isSynced = false,
          revision = currentStatus.revision,
        )

      flushPendingTokenRemovals(targetUserId = userId)
      val workerUrl = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)
      val loginOutcome = if (workerUrl != null) reportDeviceLogin(userId) else PushDispatchOutcome.Success
      if (loginOutcome is PushDispatchOutcome.PermanentFailure &&
        loginOutcome.code in SESSION_INVALIDATION_CODES
      ) {
        lastSyncedSessionKey = null
        _sessionSyncStatus.value =
          SessionSyncStatus(
            userId = null,
            isSyncing = false,
            isSynced = false,
            revision = currentStatus.revision + 1,
          )
        return@withLock false
      }

      val succeeded = loginOutcome is PushDispatchOutcome.Success
      val outcomeSummary =
        when (loginOutcome) {
          PushDispatchOutcome.Success -> "Success"
          PushDispatchOutcome.Unauthorized -> "Unauthorized"
          is PushDispatchOutcome.RetryableFailure -> "RetryableFailure(${loginOutcome.reason})"
          is PushDispatchOutcome.PermanentFailure -> "PermanentFailure(${loginOutcome.reason}, code=${loginOutcome.code ?: "none"})"
          null -> "Skipped"
        }
      runCatching {
        Log.d(
          "VynozaAdminDiag",
          "syncSessionAndCheckValid: workerConfigured=${workerUrl != null} outcome=$outcomeSummary isSynced=$succeeded revision=${currentStatus.revision + 1}",
        )
      }
      if (succeeded && installationId.isNotBlank()) {
        lastSyncedSessionKey = sessionKey
      }
      _sessionSyncStatus.value =
        SessionSyncStatus(
          userId = userId,
          isSyncing = false,
          isSynced = succeeded,
          revision = currentStatus.revision + 1,
        )
      if (syncCloudPreferencesOnSession) {
        syncPreferencesFromCloud(userId)
      }
      syncTokenForUser(userId)
      true
    }
  }

  private suspend fun reportDeviceLogin(userId: String): PushDispatchOutcome? {
    if (currentUserIdProvider() != userId) return null
    val workerUrl = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)
      ?: return null
    return try {
      val idToken = idTokenProvider()?.trim().orEmpty()
      if (idToken.isBlank()) {
        runCatching { Log.w("VynozaAdminDiag", "reportDeviceLogin skipped: blank Firebase ID token") }
        return null
      }
      val installationId = preferencesSource.getOrCreateInstallationId()
      val deviceName = buildDeviceLabel()
      withContext(Dispatchers.IO) {
        dispatchClient.postSessionLogin(
          workerBaseUrl = workerUrl,
          firebaseIdToken = idToken,
          installationId = installationId,
          deviceName = deviceName,
          appVersion = BuildConfig.VERSION_NAME,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Non-fatal failure recording device login session", e)
      null
    }
  }

  override suspend fun syncTokenForUser(userId: String, tokenOverride: String?) {
    if (auth.currentUser?.uid != userId) return
    try {
      val token = (tokenOverride ?: tokenFetcher())?.trim().orEmpty()
      if (token.length !in 20..4096) {
        return
      }
      val installationId = preferencesSource.getOrCreateInstallationId()
      val tokenRef =
        db.collection("users")
          .document(userId)
          .collection("fcm_tokens")
          .document(installationId)

      val existing = tokenRef.get().await()
      if (existing.exists()) {
        val currentStored = existing.getString("token").orEmpty()
        val currentVersion = existing.getString("appVersion").orEmpty()
        if (currentStored == token && currentVersion == BuildConfig.VERSION_NAME) {
          return
        }
        tokenRef.update(
          mapOf(
            "token" to token,
            "appVersion" to BuildConfig.VERSION_NAME,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        ).await()
      } else {
        tokenRef.set(
          mapOf(
            "token" to token,
            "installationId" to installationId,
            "platform" to "android",
            "appVersion" to BuildConfig.VERSION_NAME,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        ).await()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Failed to sync FCM token for $userId", e)
    }
  }

  override suspend fun removeCurrentDeviceToken(userId: String) {
    if (userId.isBlank() || auth.currentUser?.uid != userId) return
    lastSyncedSessionKey = null
    _sessionSyncStatus.value =
      SessionSyncStatus(
        userId = null,
        isSyncing = false,
        isSynced = false,
        revision = _sessionSyncStatus.value.revision + 1,
      )
    val installationId =
      runCatching { preferencesSource.getOrCreateInstallationId() }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: return
    runCatching { preferencesSource.enqueuePendingTokenRemoval(userId, installationId) }

    val removedCleanly = performRemoteLogoutAndTokenDelete(userId, installationId)
    if (removedCleanly) {
      runCatching { preferencesSource.removePendingTokenRemoval(userId, installationId) }
    } else {
      scheduleDeferredTokenCleanup()
    }
  }

  suspend fun flushPendingTokenRemovals(targetUserId: String? = null): Boolean {
    val pending = runCatching { preferencesSource.getPendingTokenRemovals(targetUserId) }.getOrDefault(emptyList())
    if (pending.isEmpty()) return true
    var allDone = true
    val signedInUid = auth.currentUser?.uid
    for (entry in pending) {
      if (signedInUid != entry.userId) {
        allDone = false
        continue
      }
      val ok = performRemoteLogoutAndTokenDelete(entry.userId, entry.installationId)
      if (ok) {
        runCatching { preferencesSource.removePendingTokenRemoval(entry.userId, entry.installationId) }
      } else {
        allDone = false
      }
    }
    return allDone
  }

  private suspend fun performRemoteLogoutAndTokenDelete(
    userId: String,
    installationId: String,
  ): Boolean {
    var workerHandled = false
    val workerUrl = PushDispatchClient.resolveConfiguredWorkerUrl(BuildConfig.VYNOZA_PUSH_WORKER_URL)
    if (workerUrl != null) {
      val idToken =
        runCatching { auth.currentUser?.getIdToken(false)?.await()?.token?.trim().orEmpty() }
          .getOrDefault("")
      if (idToken.isNotBlank()) {
        val outcome =
          runCatching {
            withContext(Dispatchers.IO) {
              dispatchClient.postSessionLogout(
                workerBaseUrl = workerUrl,
                firebaseIdToken = idToken,
                installationId = installationId,
              )
            }
          }.getOrNull()
        workerHandled = outcome is PushDispatchOutcome.Success
      }
    }

    val firestoreHandled =
      try {
        db.collection("users")
          .document(userId)
          .collection("fcm_tokens")
          .document(installationId)
          .delete()
          .await()
        true
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Non-fatal failure removing FCM token $installationId", e)
        false
      }

    return firestoreHandled || workerHandled
  }

  private fun scheduleDeferredTokenCleanup() {
    val ctx = appContext ?: return
    val constraints =
      Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()
    val request =
      OneTimeWorkRequestBuilder<FcmTokenCleanupWorker>()
        .setConstraints(constraints)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
    runCatching {
      WorkManager.getInstance(ctx).enqueueUniqueWork(
        TOKEN_CLEANUP_WORK_NAME,
        ExistingWorkPolicy.REPLACE,
        request,
      )
    }
  }

  override suspend fun revokeDeviceSession(userId: String, targetInstallationId: String): Result<Unit> {
    if (userId.isBlank() || auth.currentUser?.uid != userId) {
      return Result.failure(IllegalStateException("User mismatch during session revocation."))
    }
    val cleanTargetId = targetInstallationId.trim()
    if (cleanTargetId.isBlank()) {
      return Result.failure(IllegalArgumentException("Invalid device session ID."))
    }
    return try {
      val callerInstallationId = preferencesSource.getOrCreateInstallationId()
      if (cleanTargetId == callerInstallationId) {
        return Result.failure(
          IllegalStateException("You cannot revoke the current active device. Use Log out instead.")
        )
      }
      val workerUrl = PushDispatchClient.resolveConfiguredWorkerUrl(BuildConfig.VYNOZA_PUSH_WORKER_URL)
      val idToken = auth.currentUser?.getIdToken(false)?.await()?.token?.trim().orEmpty()
      if (workerUrl != null && idToken.isNotBlank()) {
        val outcome =
          withContext(Dispatchers.IO) {
            dispatchClient.postSessionRevoke(
              workerBaseUrl = workerUrl,
              firebaseIdToken = idToken,
              targetInstallationId = cleanTargetId,
              installationId = callerInstallationId,
            )
          }
        when (outcome) {
          PushDispatchOutcome.Success -> return Result.success(Unit)
          is PushDispatchOutcome.PermanentFailure -> {
            val message =
              when (outcome.code) {
                "cannot_revoke_current_session" ->
                  "You cannot revoke the current active device. Use Log out instead."
                "session_revoked", "session_expired" ->
                  "Your current session is no longer valid. Please sign in again."
                else ->
                  "Session revocation rejected (${outcome.code ?: outcome.reason})."
              }
            return Result.failure(IllegalStateException(message))
          }
          PushDispatchOutcome.Unauthorized -> {
            return Result.failure(IllegalStateException("Authentication expired. Please sign in again."))
          }
          is PushDispatchOutcome.RetryableFailure -> Unit
        }
      }
      // Fallback on transient error / unconfigured worker: mark revoked in Firestore and remove the target FCM token
      val sessionRef =
        db.collection("users")
          .document(userId)
          .collection("sessions")
          .document(cleanTargetId)
      if (sessionRef.get().await().exists()) {
        sessionRef.update(
          mapOf(
            "revoked" to true,
            "revokedAt" to FieldValue.serverTimestamp(),
            "lastActiveAt" to FieldValue.serverTimestamp(),
          )
        ).await()
      }
      db.collection("users")
        .document(userId)
        .collection("fcm_tokens")
        .document(cleanTargetId)
        .delete()
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Failed to revoke device session $cleanTargetId", e)
      Result.failure(e)
    }
  }

  private suspend fun syncPreferencesFromCloud(userId: String) {
    try {
      val prefSnap =
        db.collection("users")
          .document(userId)
          .collection("preferences")
          .document("notifications")
          .get()
          .await()
      if (prefSnap.exists()) {
        val pushEnabled = prefSnap.getBoolean("pushEnabled") ?: true
        val likesEnabled = prefSnap.getBoolean("likesEnabled") ?: true
        val commentsEnabled = prefSnap.getBoolean("commentsEnabled") ?: true
        val repliesEnabled = prefSnap.getBoolean("repliesEnabled") ?: commentsEnabled
        val followsEnabled = prefSnap.getBoolean("followsEnabled") ?: true
        val mentionsEnabled = prefSnap.getBoolean("mentionsEnabled") ?: true
        val messagesEnabled = prefSnap.getBoolean("messagesEnabled") ?: true
        val announcementsEnabled = prefSnap.getBoolean("announcementsEnabled") ?: true
        preferencesSource.setExpandedNotificationPreferencesForUser(
          userId = userId,
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          repliesEnabled = repliesEnabled,
          followsEnabled = followsEnabled,
          mentionsEnabled = mentionsEnabled,
          announcementsEnabled = announcementsEnabled,
        )
        preferencesSource.setMessagesNotificationPreferenceForUser(
          userId = userId,
          enabled = messagesEnabled,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Failed to fetch notification preferences from Firestore", e)
    }
  }

  override suspend fun saveNotificationPreferences(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ): Result<Unit> =
    saveExpandedNotificationPreferences(
      userId = userId,
      pushEnabled = pushEnabled,
      likesEnabled = likesEnabled,
      commentsEnabled = commentsEnabled,
      repliesEnabled = commentsEnabled,
      followsEnabled = followsEnabled,
      mentionsEnabled = true,
      announcementsEnabled = true,
    )

  override suspend fun saveExpandedNotificationPreferences(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ): Result<Unit> {
    return try {
      preferencesSource.setExpandedNotificationPreferencesForUser(
        userId = userId,
        pushEnabled = pushEnabled,
        likesEnabled = likesEnabled,
        commentsEnabled = commentsEnabled,
        repliesEnabled = repliesEnabled,
        followsEnabled = followsEnabled,
        mentionsEnabled = mentionsEnabled,
        announcementsEnabled = announcementsEnabled,
      )
      if (auth.currentUser?.uid == userId) {
        val currentMessagesEnabled = preferencesSource.preferencesFlowForUser(userId)
          .let { flow ->
            var value = true
            runCatching {
              kotlinx.coroutines.withTimeoutOrNull(150L) {
                flow.collect { prefs ->
                  value = prefs.messagesNotificationsEnabled
                  throw kotlinx.coroutines.CancellationException("read_once")
                }
              }
            }
            value
          }
        db.collection("users")
          .document(userId)
          .collection("preferences")
          .document("notifications")
          .set(
            mapOf(
              "pushEnabled" to pushEnabled,
              "likesEnabled" to likesEnabled,
              "commentsEnabled" to commentsEnabled,
              "repliesEnabled" to repliesEnabled,
              "followsEnabled" to followsEnabled,
              "mentionsEnabled" to mentionsEnabled,
              "messagesEnabled" to currentMessagesEnabled,
              "announcementsEnabled" to announcementsEnabled,
              "securityAlertsEnabled" to true,
              "updatedAt" to FieldValue.serverTimestamp(),
            )
          )
          .await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Failed to persist notification preferences to Firestore", e)
      Result.failure(e)
    }
  }

  override suspend fun saveMessagesNotificationPreference(
    userId: String,
    messagesEnabled: Boolean,
  ): Result<Unit> {
    return try {
      preferencesSource.setMessagesNotificationPreferenceForUser(userId = userId, enabled = messagesEnabled)
      if (auth.currentUser?.uid == userId) {
        val prefRef =
          db.collection("users")
            .document(userId)
            .collection("preferences")
            .document("notifications")
        val existing = prefRef.get().await()
        val payload =
          mapOf(
            "pushEnabled" to (existing.getBoolean("pushEnabled") ?: true),
            "likesEnabled" to (existing.getBoolean("likesEnabled") ?: true),
            "commentsEnabled" to (existing.getBoolean("commentsEnabled") ?: true),
            "repliesEnabled" to (existing.getBoolean("repliesEnabled") ?: true),
            "followsEnabled" to (existing.getBoolean("followsEnabled") ?: true),
            "mentionsEnabled" to (existing.getBoolean("mentionsEnabled") ?: true),
            "messagesEnabled" to messagesEnabled,
            "announcementsEnabled" to (existing.getBoolean("announcementsEnabled") ?: true),
            "securityAlertsEnabled" to true,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        prefRef.set(payload).await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Failed to persist messages notification preference to Firestore", e)
      Result.failure(e)
    }
  }

  private companion object {
    const val TAG = "VynozaPushSync"
    const val TOKEN_CLEANUP_WORK_NAME = "vynoza_fcm_token_cleanup"
    val SESSION_INVALIDATION_CODES =
      setOf(
        "session_revoked",
        "session_expired",
        "session_reauth_required",
        "stale_token_auth_time",
      )

    fun buildDeviceLabel(): String {
      val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
      val model = Build.MODEL?.trim().orEmpty()
      val combined =
        when {
          model.startsWith(manufacturer, ignoreCase = true) -> model
          manufacturer.isNotBlank() && model.isNotBlank() -> "$manufacturer $model"
          model.isNotBlank() -> model
          else -> "Android Device"
        }
      return combined.take(80).ifBlank { "Android Device" }
    }
  }
}

class FcmTokenCleanupWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
  override suspend fun doWork(): Result {
    val repo = VynozaPushSyncRepository(applicationContext)
    val done = repo.flushPendingTokenRemovals()
    return if (done) Result.success() else Result.retry()
  }
}
