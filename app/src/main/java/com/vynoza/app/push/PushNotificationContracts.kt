package com.vynoza.app.push

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.vynoza.app.MainActivity
import com.vynoza.app.core.model.NotificationType

data class PushNotificationDispatchRequest(
  val notificationId: String,
  val type: String,
  val recipientId: String,
  val targetVideoId: String? = null,
  val targetCommentId: String? = null,
)

fun interface PushDispatchScheduler {
  fun schedule(request: PushNotificationDispatchRequest)
}

object NoOpPushDispatchScheduler : PushDispatchScheduler {
  override fun schedule(request: PushNotificationDispatchRequest) = Unit
}

data class PushDeepLinkPayload(
  val type: String,
  val targetVideoId: String? = null,
  val targetCommentId: String? = null,
  val actorId: String? = null,
  val notificationId: String? = null,
  val conversationId: String? = null,
)

object VynozaForegroundTracker {
  @Volatile var isNotificationsScreenVisible: Boolean = false
  @Volatile var activeConversationId: String? = null
}

object PushDeepLinkIntents {
  const val EXTRA_NOTIF_TYPE = "vynoza_notif_type"
  const val EXTRA_VIDEO_ID = "vynoza_video_id"
  const val EXTRA_COMMENT_ID = "vynoza_comment_id"
  const val EXTRA_ACTOR_ID = "vynoza_actor_id"
  const val EXTRA_NOTIFICATION_ID = "vynoza_notification_id"
  const val EXTRA_CONVERSATION_ID = "vynoza_conversation_id"
  const val OPEN_COMMENTS_SENTINEL = "__open_comments__"

  fun buildMainActivityIntent(
    context: Context,
    payload: PushDeepLinkPayload,
  ): Intent {
    val cleanVideoId = payload.targetVideoId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanCommentId = payload.targetCommentId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanActorId = payload.actorId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanConversationId = payload.conversationId?.trim()?.takeIf { it.isNotEmpty() }
    val resolvedType = NotificationType.fromWire(payload.type)
    val cleanType = resolvedType.wireValue

    val uri: Uri? =
      when {
        resolvedType == NotificationType.MESSAGE && cleanConversationId != null -> {
          val builder = Uri.parse("vynoza://chat/$cleanConversationId").buildUpon()
          if (cleanActorId != null) {
            builder.appendQueryParameter("peerId", cleanActorId)
          }
          builder.build()
        }
        resolvedType == NotificationType.SECURITY_ALERT -> Uri.parse("vynoza://security_alerts")
        resolvedType == NotificationType.ANNOUNCEMENT -> Uri.parse("vynoza://notifications")
        cleanType == NotificationType.FOLLOW.wireValue && cleanActorId != null ->
          Uri.parse("vynoza://user/$cleanActorId")
        cleanVideoId != null -> {
          val builder = Uri.parse("vynoza://video/$cleanVideoId").buildUpon()
          if (cleanCommentId != null) {
            builder.appendQueryParameter("commentId", cleanCommentId)
          }
          builder.build()
        }
        cleanActorId != null -> Uri.parse("vynoza://user/$cleanActorId")
        else -> null
      }

    return Intent(context, MainActivity::class.java).apply {
      action = Intent.ACTION_VIEW
      if (uri != null) {
        data = uri
      }
      flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
      putExtra(EXTRA_NOTIF_TYPE, cleanType)
      cleanVideoId?.let { putExtra(EXTRA_VIDEO_ID, it) }
      cleanCommentId?.let { putExtra(EXTRA_COMMENT_ID, it) }
      cleanActorId?.let { putExtra(EXTRA_ACTOR_ID, it) }
      cleanConversationId?.let { putExtra(EXTRA_CONVERSATION_ID, it) }
      payload.notificationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
        putExtra(EXTRA_NOTIFICATION_ID, it)
      }
    }
  }

  fun extract(intent: Intent?): PushDeepLinkPayload? {
    if (intent == null) return null
    val rawType =
      intent.getStringExtra(EXTRA_NOTIF_TYPE)
        ?: intent.getStringExtra("type")
    val uri = intent.data
    val uriHost = uri?.host
    val uriPathFirst = uri?.pathSegments?.firstOrNull()?.takeIf { it.isNotBlank() }

    val videoId =
      intent.getStringExtra(EXTRA_VIDEO_ID)
        ?: intent.getStringExtra("targetVideoId")
        ?: uriPathFirst?.takeIf { uri.scheme == "vynoza" && uriHost == "video" }

    val commentId =
      intent.getStringExtra(EXTRA_COMMENT_ID)
        ?: intent.getStringExtra("targetCommentId")
        ?: uri?.getQueryParameter("commentId")?.takeIf { it.isNotBlank() }

    val conversationId =
      intent.getStringExtra(EXTRA_CONVERSATION_ID)
        ?: intent.getStringExtra("conversationId")
        ?: uriPathFirst?.takeIf { uri.scheme == "vynoza" && uriHost == "chat" }

    val actorId =
      intent.getStringExtra(EXTRA_ACTOR_ID)
        ?: intent.getStringExtra("actorId")
        ?: uriPathFirst?.takeIf { uri.scheme == "vynoza" && uriHost == "user" }
        ?: uri?.getQueryParameter("peerId")?.takeIf { it.isNotBlank() }

    val notificationId =
      intent.getStringExtra(EXTRA_NOTIFICATION_ID)
        ?: intent.getStringExtra("notificationId")

    val resolvedType =
      rawType?.takeIf { it.isNotBlank() }
        ?: when {
          uri?.scheme == "vynoza" && uriHost == "chat" -> NotificationType.MESSAGE.wireValue
          conversationId != null -> NotificationType.MESSAGE.wireValue
          uri?.scheme == "vynoza" && uriHost == "security_alerts" -> NotificationType.SECURITY_ALERT.wireValue
          uri?.scheme == "vynoza" && uriHost == "notifications" -> NotificationType.ANNOUNCEMENT.wireValue
          uri?.scheme == "vynoza" && uriHost == "user" -> NotificationType.FOLLOW.wireValue
          commentId != null -> NotificationType.COMMENT.wireValue
          videoId != null -> NotificationType.LIKE.wireValue
          else -> null
        }
        ?: return null

    val isSystemRoute =
      resolvedType == NotificationType.SECURITY_ALERT.wireValue ||
        resolvedType == NotificationType.ANNOUNCEMENT.wireValue
    if (!isSystemRoute && videoId.isNullOrBlank() && actorId.isNullOrBlank() && conversationId.isNullOrBlank()) {
      return null
    }

    return PushDeepLinkPayload(
      type = resolvedType,
      targetVideoId = videoId?.takeIf { it.isNotBlank() },
      targetCommentId = commentId?.takeIf { it.isNotBlank() },
      actorId = actorId?.takeIf { it.isNotBlank() },
      notificationId = notificationId?.takeIf { it.isNotBlank() },
      conversationId = conversationId?.takeIf { it.isNotBlank() },
    )
  }
}
