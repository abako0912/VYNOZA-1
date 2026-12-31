package com.vynoza.app.core.challenges

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class VynozaChallengeMode(val wireValue: String) {
  IN_APP_ONLY("in_app_only"),
  OPEN_UPLOAD("open_upload");

  companion object {
    fun fromWire(value: String?): VynozaChallengeMode =
      entries.firstOrNull { it.wireValue == value } ?: IN_APP_ONLY
  }
}

enum class VynozaChallengeCadence(val wireValue: String) {
  DAILY("daily"),
  WEEKLY("weekly"),
  MONTHLY("monthly"),
  CUSTOM("custom");

  companion object {
    fun fromWire(value: String?): VynozaChallengeCadence =
      entries.firstOrNull { it.wireValue == value } ?: CUSTOM
  }
}

enum class VynozaChallengeStatus(val wireValue: String) {
  UPCOMING("upcoming"),
  ACTIVE("active"),
  PAUSED("paused"),
  CLOSED("closed"),
  COMPLETED("completed");

  companion object {
    fun fromWire(value: String?): VynozaChallengeStatus =
      entries.firstOrNull { it.wireValue == value } ?: UPCOMING
  }
}

enum class VynozaChallengeEntryStatus(val wireValue: String) {
  PENDING("pending"),
  APPROVED("approved"),
  REJECTED("rejected");

  companion object {
    fun fromWire(value: String?): VynozaChallengeEntryStatus =
      entries.firstOrNull { it.wireValue == value } ?: PENDING
  }
}

@Keep
@IgnoreExtraProperties
data class VynozaChallenge(
  @DocumentId val id: String = "",
  val title: String = "",
  val description: String = "",
  val category: String = "General",
  val mode: String = VynozaChallengeMode.IN_APP_ONLY.wireValue,
  val cadence: String = VynozaChallengeCadence.CUSTOM.wireValue,
  val status: String = VynozaChallengeStatus.UPCOMING.wireValue,
  val enabled: Boolean = false,
  val startsAt: Timestamp? = null,
  val endsAt: Timestamp? = null,
  val createdByUid: String = "",
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
) {
  fun isWithinSchedule(nowMs: Long): Boolean {
    val start = startsAt?.toDate()?.time ?: return false
    val end = endsAt?.toDate()?.time ?: return false
    return nowMs in start..end
  }

  fun isAcceptingEntries(nowMs: Long): Boolean =
    enabled && status == VynozaChallengeStatus.ACTIVE.wireValue && isWithinSchedule(nowMs)
}

@Keep
@IgnoreExtraProperties
data class VynozaChallengeEntry(
  @DocumentId val id: String = "",
  val challengeId: String = "",
  val userId: String = "",
  val videoId: String = "",
  val caption: String = "",
  val status: String = VynozaChallengeEntryStatus.PENDING.wireValue,
  val reviewedByUid: String = "",
  val winner: Boolean = false,
  val winnerSelectedByUid: String = "",
  val winnerSelectedAt: Timestamp? = null,
  @ServerTimestamp val submittedAt: Timestamp? = null,
  val reviewedAt: Timestamp? = null,
)
