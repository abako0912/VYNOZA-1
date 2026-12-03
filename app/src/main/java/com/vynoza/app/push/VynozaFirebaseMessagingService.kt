package com.vynoza.app.push

import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class VynozaFirebaseMessagingService : FirebaseMessagingService() {
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun onCreate() {
    super.onCreate()
    VynozaNotificationChannels.ensureChannelsCreated(applicationContext)
  }

  override fun onNewToken(token: String) {
    super.onNewToken(token)
    val signedInUid = Firebase.auth.currentUser?.uid ?: return
    val syncRepo = VynozaPushSyncRepository(applicationContext)
    serviceScope.launch {
      syncRepo.syncTokenForUser(signedInUid, tokenOverride = token)
    }
  }

  override fun onMessageReceived(message: RemoteMessage) {
    super.onMessageReceived(message)
    val dataPayload = buildMap {
      putAll(message.data)
      message.notification?.title?.takeIf { it.isNotBlank() && !containsKey("title") }?.let {
        put("title", it)
      }
      message.notification?.body?.takeIf { it.isNotBlank() && !containsKey("body") }?.let {
        put("body", it)
      }
    }
    if (dataPayload.isEmpty()) return

    val signedInUid = Firebase.auth.currentUser?.uid
    val prefsSource = VynozaPreferencesProvider.get(applicationContext)
    val prefs =
      runBlocking {
        if (!signedInUid.isNullOrBlank()) {
          prefsSource.preferencesFlowForUser(signedInUid).first()
        } else {
          prefsSource.preferencesFlow.first()
        }
      }
    VynozaNotificationDisplayHelper.showPushNotification(
      context = applicationContext,
      data = dataPayload,
      signedInUid = signedInUid,
      preferences = prefs,
    )
  }

  override fun onDestroy() {
    serviceScope.cancel()
    super.onDestroy()
  }
}
