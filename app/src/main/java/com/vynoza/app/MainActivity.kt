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
import com.vynoza.app.data.repository.MessagingRepository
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
  private var deepLinkedConversationId by mutableStateOf<String?>(null)
  private var deepLinkedChatPeerId by mutableStateOf<String?>(null)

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
        val messagingRepository =
          remember(firestore, appCtx) {
            MessagingRepository(
              db = firestore,
              installationIdProvider = {
                VynozaPreferencesProvider.get(appCtx).getOrCreateInstallationId()
              },
            )
          }
        val mediaStorageService = remember { CloudinaryMediaStorageService() }

        VynozaAppRoot(
          authService = authService,
          userRepository = userRepository,
          videoRepository = videoRepository,
          notificationRepository = notificationRepository,
          mediaStorageService = mediaStorageService,
          pushSyncSource = pushSyncRepository,
          messagingRepository = messagingRepository,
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
          deepLinkedConversationId = deepLinkedConversationId,
          deepLinkedChatPeerId = deepLinkedChatPeerId,
          onChatDeepLinkConsumed = {
            deepLinkedConversationId = null
            deepLinkedChatPeerId = null
          },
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
        type == NotificationType.MESSAGE && !pushPayload.conversationId.isNullOrBlank() -> {
          deepLinkedConversationId = pushPayload.conversationId
          deepLinkedChatPeerId = pushPayload.actorId
        }
        type == NotificationType.MESSAGE -> {
          deepLinkedNotificationsTab = true
        }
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
    private val VALID_DEEP_LINK_ID = Regex("^[a-zA-Z0-9_-]{1,128}$")
    internal const val DEFAULT_SHARE_HOST = "vynoza-push.abubakarbako968.workers.dev"

    internal fun extractVideoIdFromIntent(intent: Intent?): String? {
      val data = intent?.data ?: return null
      val id =
        when {
          data.scheme == "vynoza" && data.host == "video" -> {
            data.pathSegments.firstOrNull()
          }
          data.scheme == "https" && isTrustedShareHost(data.host) -> {
            val segments = data.pathSegments
            if (segments.size == 2 && (segments[0] == "v" || segments[0] == "video")) {
              segments[1]
            } else {
              null
            }
          }
          else -> null
        }
      return id?.trim()?.takeIf { VALID_DEEP_LINK_ID.matches(it) }
    }

    internal fun extractUserIdFromIntent(intent: Intent?): String? {
      val data = intent?.data ?: return null
      val id =
        when {
          data.scheme == "vynoza" && data.host == "user" -> {
            data.pathSegments.firstOrNull()
          }
          data.scheme == "https" && isTrustedShareHost(data.host) -> {
            val segments = data.pathSegments
            if (segments.size == 2 && (segments[0] == "u" || segments[0] == "user")) {
              segments[1]
            } else {
              null
            }
          }
          else -> null
        }
      return id?.trim()?.takeIf { VALID_DEEP_LINK_ID.matches(it) }
    }

    private fun isTrustedShareHost(host: String?): Boolean {
      if (host.isNullOrBlank()) return false
      val configuredHost =
        runCatching {
          android.net.Uri.parse(BuildConfig.VYNOZA_PUSH_WORKER_URL).host
        }.getOrNull()
      return host.equals(DEFAULT_SHARE_HOST, ignoreCase = true) ||
        (!configuredHost.isNullOrBlank() && host.equals(configuredHost, ignoreCase = true))
    }
  }
}
