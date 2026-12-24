package com.vynoza.app.core.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

sealed interface UiState<out T> {
  data object Loading : UiState<Nothing>
  data class Success<T>(val data: T) : UiState<T>
  data class Error(val message: String) : UiState<Nothing>
}

enum class PostVisibility(
  val wireValue: String,
  val label: String,
  val description: String,
) {
  EVERYONE("public", "Everyone", "Visible to all VYNOZA users"),
  FOLLOWERS("followers", "Followers", "Visible only to people who follow you"),
  ONLY_ME("private", "Only me", "Visible only to you");

  companion object {
    fun fromWire(raw: String?): PostVisibility =
      entries.firstOrNull { it.wireValue == raw } ?: EVERYONE
  }
}

@Keep
@IgnoreExtraProperties
data class UserPrivateAccount(
  @DocumentId val id: String = "",
  val userId: String = "",
  val email: String? = null,
  val dateOfBirth: String? = null,
  val phoneNumber: String? = null,
  val accountTier: String = "standard",
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class UserInterestsPreference(
  val interests: List<String> = emptyList(),
  val onboardingCompleted: Boolean = false,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class UserPublicProfile(
  @DocumentId val id: String = "",
  val userId: String = "",
  val username: String = "",
  val displayName: String = "",
  val bio: String = "",
  val avatarUrl: String? = null,
  val discoverable: Boolean = true,
  val privateAccount: Boolean = false,
  val showFollowersList: Boolean = true,
  val showFollowingList: Boolean = true,
  val verifiedOwner: Boolean = false,
  val allowVideoDownloads: Boolean = true,
  val messagePrivacy: String = MessagePrivacy.EVERYONE.wireValue,
  val lastActiveAt: Timestamp? = null,
  val followersCount: Long = 0L,
  val followingCount: Long = 0L,
  val videosCount: Long = 0L,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class VideoPost(
  @DocumentId val id: String = "",
  val authorId: String = "",
  val authorUsername: String = "",
  val caption: String = "",
  val visibility: String = PostVisibility.EVERYONE.wireValue,
  val status: String = "ready",
  val deliveryType: String = "upload",
  val storagePath: String? = null,
  val playbackUrl: String? = null,
  val likesCount: Long = 0L,
  val commentsCount: Long = 0L,
  val sharesCount: Long = 0L,
  val viewsCount: Long? = null,
  val moderationHidden: Boolean = false,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
) {
  fun canAttemptPlayback(): Boolean =
    !playbackUrl.isNullOrBlank() || (deliveryType == "authenticated" && !storagePath.isNullOrBlank())
}

enum class NotificationType(val wireValue: String) {
  LIKE("like"),
  COMMENT("comment"),
  REPLY("reply"),
  FOLLOW("follow"),
  MENTION("mention"),
  MESSAGE("message"),
  SECURITY_ALERT("security_alert"),
  ANNOUNCEMENT("announcement"),
  SYSTEM("system");

  companion object {
    fun fromWire(raw: String?): NotificationType =
      entries.firstOrNull { it.wireValue == raw } ?: SYSTEM
  }
}

@Keep
@IgnoreExtraProperties
data class VynozaNotification(
  @DocumentId val id: String = "",
  val recipientId: String = "",
  val actorId: String = "",
  val actorUsername: String = "",
  val type: String = NotificationType.SYSTEM.wireValue,
  val targetVideoId: String? = null,
  val targetCommentId: String? = null,
  val deviceName: String? = null,
  val approximateLocation: String? = null,
  val sessionId: String? = null,
  val message: String = "",
  val read: Boolean = false,
  @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class NotificationPreferences(
  val pushEnabled: Boolean = true,
  val likesEnabled: Boolean = true,
  val commentsEnabled: Boolean = true,
  val repliesEnabled: Boolean = true,
  val followsEnabled: Boolean = true,
  val mentionsEnabled: Boolean = true,
  val messagesEnabled: Boolean = true,
  val announcementsEnabled: Boolean = true,
  val securityAlertsEnabled: Boolean = true,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class DeviceSession(
  @DocumentId val id: String = "",
  val installationId: String = "",
  val deviceName: String = "",
  val platform: String = "android",
  val appVersion: String = "",
  val approximateLocation: String? = null,
  val revoked: Boolean = false,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val lastActiveAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class BlockedAccount(
  @DocumentId val id: String = "",
  val blockedUserId: String = "",
  val blockedUsername: String = "",
  val blockedDisplayName: String = "",
  val blockedAvatarUrl: String? = null,
  @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class FollowEdge(
  @DocumentId val id: String = "",
  val followerId: String = "",
  val targetUserId: String = "",
  val targetUsername: String = "",
  @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class FollowerEdge(
  @DocumentId val id: String = "",
  val followerId: String = "",
  val targetUserId: String = "",
  val followerUsername: String = "",
  @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class VideoLike(
  @DocumentId val id: String = "",
  val videoId: String = "",
  val userId: String = "",
  @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class VideoComment(
  @DocumentId val id: String = "",
  val videoId: String = "",
  val authorId: String = "",
  val authorUsername: String = "",
  val authorDisplayName: String = "",
  val authorAvatarUrl: String? = null,
  val parentCommentId: String? = null,
  val replyToUserId: String? = null,
  val replyToUsername: String? = null,
  val mentionedUserIds: List<String> = emptyList(),
  val text: String = "",
  @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class SavedVideo(
  @DocumentId val id: String = "",
  val videoId: String = "",
  val userId: String = "",
  @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class VideoRepost(
  @DocumentId val id: String = "",
  val videoId: String = "",
  val userId: String = "",
  val authorId: String = "",
  @ServerTimestamp val createdAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class StoryPost(
  @DocumentId val id: String = "",
  val authorId: String = "",
  val authorUsername: String = "",
  val sourceVideoId: String? = null,
  val caption: String = "",
  val visibility: String = PostVisibility.EVERYONE.wireValue,
  val deliveryType: String = "upload",
  val storagePath: String? = null,
  val playbackUrl: String? = null,
  val moderationHidden: Boolean = false,
  val createdAt: Timestamp? = null,
  val expiresAt: Timestamp? = null,
)

