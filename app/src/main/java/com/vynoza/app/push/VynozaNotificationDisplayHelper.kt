package com.vynoza.app.push

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.vynoza.app.R
import com.vynoza.app.core.model.NotificationType
import com.vynoza.app.data.preferences.VynozaAppPreferences

object VynozaNotificationDisplayHelper {

  fun hasPostNotificationsPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
      ) == PackageManager.PERMISSION_GRANTED
    } else {
      true
    }
  }

  fun areSystemNotificationsEnabled(context: Context): Boolean {
    if (!hasPostNotificationsPermission(context)) return false
    return NotificationManagerCompat.from(context).areNotificationsEnabled()
  }

  fun openAppNotificationSettings(context: Context): Boolean {
    val intent =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
          putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
          data = Uri.fromParts("package", context.packageName, null)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      }
    return runCatching { context.startActivity(intent) }.isSuccess
  }

  internal fun shouldDisplayNotification(
    type: String?,
    recipientId: String?,
    signedInUid: String?,
    preferences: VynozaAppPreferences,
    isNotificationsScreenVisible: Boolean = VynozaForegroundTracker.isNotificationsScreenVisible,
  ): Boolean {
    if (signedInUid.isNullOrBlank()) {
      return false
    }
    if (!recipientId.isNullOrBlank() && recipientId != signedInUid) {
      return false
    }
    val resolvedType = NotificationType.fromWire(type)
    // Security alerts are critical and protected against accidental opt-out.
    if (resolvedType == NotificationType.SECURITY_ALERT) {
      return true
    }
    if (isNotificationsScreenVisible) {
      return false
    }
    if (!preferences.pushEnabled) {
      return false
    }
    return when (resolvedType) {
      NotificationType.LIKE -> preferences.likesNotificationsEnabled
      NotificationType.COMMENT -> preferences.commentsNotificationsEnabled
      NotificationType.REPLY -> preferences.repliesNotificationsEnabled
      NotificationType.FOLLOW -> preferences.followsNotificationsEnabled
      NotificationType.MENTION -> preferences.mentionsNotificationsEnabled
      NotificationType.ANNOUNCEMENT -> preferences.announcementsNotificationsEnabled
      NotificationType.SECURITY_ALERT -> true
      NotificationType.SYSTEM -> true
    }
  }

  @SuppressLint("MissingPermission")
  fun showPushNotification(
    context: Context,
    data: Map<String, String>,
    signedInUid: String?,
    preferences: VynozaAppPreferences,
  ): Boolean {
    val type = data["type"] ?: NotificationType.SYSTEM.wireValue
    val recipientId = data["recipientId"]
    if (!shouldDisplayNotification(type, recipientId, signedInUid, preferences)) {
      return false
    }
    if (!hasPostNotificationsPermission(context)) {
      return false
    }

    VynozaNotificationChannels.ensureChannelsCreated(context)

    val resolvedType = NotificationType.fromWire(type)
    val actorUsername = data["actorUsername"]?.trim()?.takeIf { it.isNotEmpty() } ?: "vynoza_creator"
    val defaultTitle =
      when (resolvedType) {
        NotificationType.LIKE -> "New Like"
        NotificationType.COMMENT -> "New Comment"
        NotificationType.REPLY -> "New Reply"
        NotificationType.MENTION -> "New Mention"
        NotificationType.FOLLOW -> "New Follower"
        NotificationType.SECURITY_ALERT -> "Security Alert"
        NotificationType.ANNOUNCEMENT -> "VYNOZA Update"
        NotificationType.SYSTEM -> context.getString(R.string.app_name)
      }
    val defaultBody =
      when (resolvedType) {
        NotificationType.LIKE -> "@$actorUsername liked your video"
        NotificationType.COMMENT -> "@$actorUsername commented on your video"
        NotificationType.REPLY -> "@$actorUsername replied to your comment"
        NotificationType.MENTION -> "@$actorUsername mentioned you in a comment"
        NotificationType.FOLLOW -> "@$actorUsername started following you"
        NotificationType.SECURITY_ALERT -> "New sign-in detected on your VYNOZA account."
        NotificationType.ANNOUNCEMENT -> "New VYNOZA announcement available."
        NotificationType.SYSTEM -> "You have a new update on VYNOZA."
      }

    val title = data["title"]?.trim()?.takeIf { it.isNotEmpty() } ?: defaultTitle
    val body = data["body"]?.trim()?.takeIf { it.isNotEmpty() } ?: defaultBody
    val notificationKey =
      data["notificationId"]?.takeIf { it.isNotBlank() }
        ?: "${type}:${data["actorId"].orEmpty()}:${data["targetVideoId"].orEmpty()}"
    val systemNotificationId = notificationKey.hashCode()

    val launchIntent =
      PushDeepLinkIntents.buildMainActivityIntent(
        context = context,
        payload =
          PushDeepLinkPayload(
            type = type,
            targetVideoId = data["targetVideoId"],
            targetCommentId = data["targetCommentId"],
            actorId = data["actorId"],
            notificationId = data["notificationId"],
          ),
      )

    val pendingIntent =
      PendingIntent.getActivity(
        context,
        systemNotificationId,
        launchIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val channelId = VynozaNotificationChannels.channelIdForType(type)
    val priority =
      if (
        resolvedType == NotificationType.COMMENT ||
        resolvedType == NotificationType.REPLY ||
        resolvedType == NotificationType.MENTION ||
        resolvedType == NotificationType.SECURITY_ALERT
      ) {
        NotificationCompat.PRIORITY_HIGH
      } else {
        NotificationCompat.PRIORITY_DEFAULT
      }
    val category =
      if (resolvedType == NotificationType.SECURITY_ALERT) {
        NotificationCompat.CATEGORY_ALARM
      } else {
        NotificationCompat.CATEGORY_SOCIAL
      }

    val notification =
      NotificationCompat.Builder(context, channelId)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
        .setAutoCancel(true)
        .setPriority(priority)
        .setCategory(category)
        .setContentIntent(pendingIntent)
        .build()

    NotificationManagerCompat.from(context).notify(systemNotificationId, notification)
    return true
  }
}
