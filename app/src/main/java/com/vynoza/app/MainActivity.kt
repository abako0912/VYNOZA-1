package com.vynoza.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import com.vynoza.app.core.model.NotificationType
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.data.repository.NotificationRepository
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.VideoRepository
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.data.service.FirebaseVynozaAuthService
import com.vynoza.app.push.PushDeepLinkIntents
import com.vynoza.app.push.VynozaNotificationChannels
import com.vynoza.app.push.VynozaPushSyncRepository
import com.vynoza.app.push.WorkManagerPushDispatchScheduler
import com.vynoza.app.ui.navigation.VynozaAppRoot
import com.vynoza.app.ui.theme.VynozaTheme

class MainActivity : ComponentActivity() {
  private var deepLinkedVideoId by mutableStateOf<String?>(null)
  private var deepLinkedCommentId by mutableStateOf<String?>(null)
  private var deepLinkedUserId by mutableStateOf<String?>(null)
  private var deepLinkedSecurityAlerts by mutableStateOf(false)
  private var deepLinkedNotificationsTab by mutableStateOf(false)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    applyDeepLinkIntent(intent)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )

    VynozaNotificationChannels.ensureChannelsCreated(applicationContext)

    if (FirebaseApp.getApps(this).isEmpty()) {
      FirebaseApp.initializeApp(this)
    }
    val databaseId = getString(R.string.firestore_database_id)
    val firestore = FirebaseFirestore.getInstance(databaseId)
    val appCtx = applicationContext

    setContent {
      VynozaTheme {
        val authService = remember { FirebaseVynozaAuthService() }
        val pushScheduler = remember(appCtx) { WorkManagerPushDispatchScheduler(appCtx) }
        val pushSyncRepository =
          remember(firestore, appCtx) {
            VynozaPushSyncRepository(
              db = firestore,
              preferencesSource = VynozaPreferencesProvider.get(appCtx),
              appContext = appCtx,
            )
          }
        val userRepository =
          remember(firestore, pushScheduler, appCtx, pushSyncRepository) {
            UserRepository(
              db = firestore,
              pushDispatchScheduler = pushScheduler,
              installationIdProvider = {
                VynozaPreferencesProvider.get(appCtx).getOrCreateInstallationId()
              },
              sessionSyncStatusFlow = pushSyncRepository.sessionSyncStatus,
            )
          }
        val videoRepository =
          remember(firestore, pushScheduler, appCtx, pushSyncRepository) {
            VideoRepository(
              db = firestore,
              pushDispatchScheduler = pushScheduler,
              installationIdProvider = {
                VynozaPreferencesProvider.get(appCtx).getOrCreateInstallationId()
              },
              sessionSyncStatusFlow = pushSyncRepository.sessionSyncStatus,
            )
          }
        val notificationRepository = remember(firestore) { NotificationRepository(firestore) }
        val mediaStorageService = remember { CloudinaryMediaStorageService() }

        VynozaAppRoot(
          authService = authService,
          userRepository = userRepository,
          videoRepository = videoRepository,
          notificationRepository = notificationRepository,
          mediaStorageService = mediaStorageService,
          pushSyncSource = pushSyncRepository,
          deepLinkedVideoId = deepLinkedVideoId,
          onDeepLinkConsumed = { deepLinkedVideoId = null },
          deepLinkedCommentId = deepLinkedCommentId,
          onCommentDeepLinkConsumed = { deepLinkedCommentId = null },
          deepLinkedUserId = deepLinkedUserId,
          onUserDeepLinkConsumed = { deepLinkedUserId = null },
          deepLinkedSecurityAlerts = deepLinkedSecurityAlerts,
          onSecurityAlertsDeepLinkConsumed = { deepLinkedSecurityAlerts = false },
          deepLinkedNotificationsTab = deepLinkedNotificationsTab,
          onNotificationsDeepLinkConsumed = { deepLinkedNotificationsTab = false },
        )
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    applyDeepLinkIntent(intent)
  }

  private fun applyDeepLinkIntent(intent: Intent?) {
    val pushPayload = PushDeepLinkIntents.extract(intent)
    if (pushPayload != null) {
      val type = NotificationType.fromWire(pushPayload.type)
      when {
        type == NotificationType.SECURITY_ALERT -> {
          deepLinkedSecurityAlerts = true
        }
        type == NotificationType.ANNOUNCEMENT -> {
          deepLinkedNotificationsTab = true
        }
        type == NotificationType.FOLLOW && !pushPayload.actorId.isNullOrBlank() -> {
          deepLinkedUserId = pushPayload.actorId
        }
        !pushPayload.targetVideoId.isNullOrBlank() -> {
          deepLinkedVideoId = pushPayload.targetVideoId
          deepLinkedCommentId =
            pushPayload.targetCommentId
              ?: if (
                type == NotificationType.COMMENT ||
                type == NotificationType.REPLY ||
                type == NotificationType.MENTION
              ) {
                PushDeepLinkIntents.OPEN_COMMENTS_SENTINEL
              } else {
                null
              }
        }
        !pushPayload.actorId.isNullOrBlank() -> {
          deepLinkedUserId = pushPayload.actorId
        }
      }
      return
    }
    extractVideoIdFromIntent(intent)?.let { videoId ->
      deepLinkedVideoId = videoId
    }
    extractUserIdFromIntent(intent)?.let { userId ->
      deepLinkedUserId = userId
    }
  }

  companion object {
    internal fun extractVideoIdFromIntent(intent: Intent?): String? {
      val data = intent?.data ?: return null
      if (data.scheme != "vynoza" || data.host != "video") return null
      return data.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
    }

    internal fun extractUserIdFromIntent(intent: Intent?): String? {
      val data = intent?.data ?: return null
      if (data.scheme != "vynoza" || data.host != "user") return null
      return data.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
    }
  }
}
