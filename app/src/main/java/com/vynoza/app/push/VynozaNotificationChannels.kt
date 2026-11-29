package com.vynoza.app.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.vynoza.app.R
import com.vynoza.app.core.model.NotificationType

object VynozaNotificationChannels {
  const val CHANNEL_LIKES = "vynoza_likes"
  const val CHANNEL_COMMENTS = "vynoza_comments"
  const val CHANNEL_FOLLOWS = "vynoza_follows"
  const val CHANNEL_GENERAL = "vynoza_general"

  fun channelIdForType(type: String?): String =
    when (NotificationType.fromWire(type)) {
      NotificationType.LIKE -> CHANNEL_LIKES
      NotificationType.COMMENT -> CHANNEL_COMMENTS
      NotificationType.FOLLOW -> CHANNEL_FOLLOWS
      NotificationType.SYSTEM -> CHANNEL_GENERAL
    }

  fun ensureChannelsCreated(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

    val channels =
      listOf(
        NotificationChannel(
          CHANNEL_LIKES,
          context.getString(R.string.notif_channel_likes_name),
          NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
          description = context.getString(R.string.notif_channel_likes_desc)
        },
        NotificationChannel(
          CHANNEL_COMMENTS,
          context.getString(R.string.notif_channel_comments_name),
          NotificationManager.IMPORTANCE_HIGH,
        ).apply {
          description = context.getString(R.string.notif_channel_comments_desc)
        },
        NotificationChannel(
          CHANNEL_FOLLOWS,
          context.getString(R.string.notif_channel_follows_name),
          NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
          description = context.getString(R.string.notif_channel_follows_desc)
        },
        NotificationChannel(
          CHANNEL_GENERAL,
          context.getString(R.string.notif_channel_general_name),
          NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
          description = context.getString(R.string.notif_channel_general_desc)
        },
      )

    manager.createNotificationChannels(channels)
  }
}
