package com.vynoza.app.push

import android.content.Context
import android.util.Log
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
import kotlinx.coroutines.tasks.await

interface VynozaPushSyncSource {
  suspend fun syncSession(userId: String)
  suspend fun syncTokenForUser(userId: String, tokenOverride: String? = null)
  suspend fun removeCurrentDeviceToken(userId: String)
  suspend fun saveNotificationPreferences(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ): Result<Unit>
}

class VynozaPushSyncRepository(
  private val db: FirebaseFirestore,
  private val preferencesSource: VynozaPreferencesSource,
  private val auth: FirebaseAuth = Firebase.auth,
  private val tokenFetcher: suspend () -> String? = {
    FirebaseMessaging.getInstance().token.await()
  },
) : VynozaPushSyncSource {

  constructor(context: Context) : this(
    db =
      FirebaseFirestore.getInstance(
        context.applicationContext.getString(R.string.firestore_database_id)
      ),
    preferencesSource = VynozaPreferencesProvider.get(context.applicationContext),
  )

  override suspend fun syncSession(userId: String) {
    if (auth.currentUser?.uid != userId) return
    syncPreferencesFromCloud(userId)
    syncTokenForUser(userId)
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
    try {
      val installationId = preferencesSource.getOrCreateInstallationId()
      db.collection("users")
        .document(userId)
        .collection("fcm_tokens")
        .document(installationId)
        .delete()
        .await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Non-fatal failure removing FCM token on sign-out", e)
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
        preferencesSource.setNotificationPreferences(
          pushEnabled = prefSnap.getBoolean("pushEnabled") ?: true,
          likesEnabled = prefSnap.getBoolean("likesEnabled") ?: true,
          commentsEnabled = prefSnap.getBoolean("commentsEnabled") ?: true,
          followsEnabled = prefSnap.getBoolean("followsEnabled") ?: true,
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
  ): Result<Unit> {
    return try {
      preferencesSource.setNotificationPreferences(
        pushEnabled = pushEnabled,
        likesEnabled = likesEnabled,
        commentsEnabled = commentsEnabled,
        followsEnabled = followsEnabled,
      )
      if (auth.currentUser?.uid == userId) {
        db.collection("users")
          .document(userId)
          .collection("preferences")
          .document("notifications")
          .set(
            mapOf(
              "pushEnabled" to pushEnabled,
              "likesEnabled" to likesEnabled,
              "commentsEnabled" to commentsEnabled,
              "followsEnabled" to followsEnabled,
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

  private companion object {
    const val TAG = "VynozaPushSync"
  }
}
