package com.vynoza.app.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

data class SavedAccountSummary(
  val uid: String,
  val email: String,
  val displayName: String,
  val username: String,
  val avatarUrl: String? = null,
)

data class VynozaAppPreferences(
  val startFeedMuted: Boolean = false,
  val autoCheckUpdatesOnLaunch: Boolean = true,
  val pushEnabled: Boolean = true,
  val likesNotificationsEnabled: Boolean = true,
  val commentsNotificationsEnabled: Boolean = true,
  val repliesNotificationsEnabled: Boolean = true,
  val followsNotificationsEnabled: Boolean = true,
  val mentionsNotificationsEnabled: Boolean = true,
  val messagesNotificationsEnabled: Boolean = true,
  val announcementsNotificationsEnabled: Boolean = true,
  val securityAlertsEnabled: Boolean = true,
  val notificationPermissionPrompted: Boolean = false,
  val savedAccounts: List<SavedAccountSummary> = emptyList(),
  val pendingPrefillEmail: String? = null,
  val videoDownloadEnabled: Boolean = false,
  val videoCacheLimitMb: Int = VynozaPreferencesSource.DEFAULT_VIDEO_CACHE_LIMIT_MB,
  val notInterestedVideoIds: Set<String> = emptySet(),
  val isGuestMode: Boolean = false,
  val onboardingCompleted: Boolean = false,
  val selectedInterests: List<String> = emptyList(),
  val interestsSynced: Boolean = false,
  val cachedEventsJson: String = "",
  val dismissedEventKey: String = "",
  val lastAppliedLauncherIconKey: String = "default",
)

data class PendingFcmTokenRemoval(
  val userId: String,
  val installationId: String,
)

interface VynozaPreferencesSource {
  val preferencesFlow: Flow<VynozaAppPreferences>
  fun preferencesFlowForUser(userId: String): Flow<VynozaAppPreferences> = preferencesFlow
  suspend fun setStartFeedMuted(muted: Boolean)
  suspend fun setAutoCheckUpdatesOnLaunch(enabled: Boolean)
  suspend fun setVideoDownloadEnabled(enabled: Boolean) {}
  suspend fun setNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {}
  suspend fun setNotificationPreferencesForUser(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {
    setNotificationPreferences(
      pushEnabled = pushEnabled,
      likesEnabled = likesEnabled,
      commentsEnabled = commentsEnabled,
      followsEnabled = followsEnabled,
    )
  }
  suspend fun setExpandedNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ) {
    setNotificationPreferences(
      pushEnabled = pushEnabled,
      likesEnabled = likesEnabled,
      commentsEnabled = commentsEnabled,
      followsEnabled = followsEnabled,
    )
  }
  suspend fun setExpandedNotificationPreferencesForUser(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ) {
    setExpandedNotificationPreferences(
      pushEnabled = pushEnabled,
      likesEnabled = likesEnabled,
      commentsEnabled = commentsEnabled,
      repliesEnabled = repliesEnabled,
      followsEnabled = followsEnabled,
      mentionsEnabled = mentionsEnabled,
      announcementsEnabled = announcementsEnabled,
    )
  }
  suspend fun setMessagesNotificationPreferenceForUser(userId: String, enabled: Boolean) {}
  suspend fun setNotificationPermissionPrompted(prompted: Boolean) {}
  suspend fun getOrCreateInstallationId(): String = DEFAULT_INSTALLATION_ID
  suspend fun rotateInstallationId(): String = getOrCreateInstallationId()
  suspend fun upsertSavedAccount(account: SavedAccountSummary) {}
  suspend fun removeSavedAccount(uid: String) {}
  suspend fun setPendingPrefillEmail(email: String?) {}
  suspend fun getLastActiveUserId(): String? = null
  suspend fun setLastActiveUserId(userId: String?) {}
  suspend fun enqueuePendingTokenRemoval(userId: String, installationId: String) {}
  suspend fun getPendingTokenRemovals(userId: String? = null): List<PendingFcmTokenRemoval> = emptyList()
  suspend fun removePendingTokenRemoval(userId: String, installationId: String) {}
  suspend fun setGuestMode(isGuest: Boolean) {}
  suspend fun setOnboardingCompleted(completed: Boolean) {}
  suspend fun setSelectedInterests(interests: List<String>) {}
  suspend fun setOnboardingCompletedForUser(userId: String, completed: Boolean) {
    setOnboardingCompleted(completed)
  }
  suspend fun setSelectedInterestsForUser(userId: String, interests: List<String>) {
    setSelectedInterests(interests)
  }
  suspend fun setInterestsStateForUser(
    userId: String,
    interests: List<String>,
    completed: Boolean,
    synced: Boolean,
  ) {
    setSelectedInterestsForUser(userId, interests)
    setOnboardingCompletedForUser(userId, completed)
  }
  suspend fun setVideoCacheLimitMb(limitMb: Int) {}
  suspend fun markVideoNotInterested(videoId: String) {}
  suspend fun unmarkVideoNotInterested(videoId: String) {}
  suspend fun setCachedEventsJson(json: String) {}
  suspend fun setDismissedEventKey(key: String) {}
  suspend fun setLastAppliedLauncherIconKey(key: String) {}

  companion object {
    const val DEFAULT_INSTALLATION_ID = "inst_default"
    const val DEFAULT_VIDEO_CACHE_LIMIT_MB = 300
    const val MIN_VIDEO_CACHE_LIMIT_MB = 100
    const val MAX_VIDEO_CACHE_LIMIT_MB = 1500
    val VIDEO_CACHE_LIMIT_PRESETS_MB = listOf(150, 300, 500, 1000)
  }
}

object VynozaPreferencesProvider {
  @Volatile private var instance: DataStoreVynozaPreferences? = null

  fun get(context: Context): VynozaPreferencesSource {
    val existing = instance
    if (existing != null) return existing
    return synchronized(this) {
      instance
        ?: run {
          val appContext = context.applicationContext
          val dataStore =
            PreferenceDataStoreFactory.create(
              scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
              produceFile = { File(appContext.filesDir, "datastore/vynoza_app_preferences.preferences_pb") },
            )
          DataStoreVynozaPreferences(dataStore).also { instance = it }
        }
    }
  }
}

class DataStoreVynozaPreferences(
  private val dataStore: DataStore<Preferences>,
) : VynozaPreferencesSource {

  private val safePreferencesData: Flow<Preferences> =
    dataStore.data
      .retryWhen { error, attempt ->
        if (error is IOException && attempt < 2L) {
          delay(25L * (attempt + 1L))
          true
        } else {
          false
        }
      }
      .catch { error ->
        if (error is IOException) {
          emit(emptyPreferences())
        } else {
          throw error
        }
      }

  override val preferencesFlow: Flow<VynozaAppPreferences> =
    safePreferencesData.map { prefs ->
      decodeAppPreferences(prefs, userId = null)
    }

  override fun preferencesFlowForUser(userId: String): Flow<VynozaAppPreferences> {
    val cleanUid = sanitizeUid(userId)
    if (cleanUid.isEmpty()) return preferencesFlow
    return safePreferencesData.map { prefs ->
      decodeAppPreferences(prefs, userId = cleanUid)
    }
  }

  private fun decodeAppPreferences(prefs: Preferences, userId: String?): VynozaAppPreferences {
    val pushKey = userId?.let { userPrefKey(it, "push_notifications_enabled") } ?: KEY_PUSH_ENABLED
    val likesKey = userId?.let { userPrefKey(it, "push_likes_enabled") } ?: KEY_LIKES_NOTIF_ENABLED
    val commentsKey = userId?.let { userPrefKey(it, "push_comments_enabled") } ?: KEY_COMMENTS_NOTIF_ENABLED
    val repliesKey = userId?.let { userPrefKey(it, "push_replies_enabled") } ?: KEY_REPLIES_NOTIF_ENABLED
    val followsKey = userId?.let { userPrefKey(it, "push_follows_enabled") } ?: KEY_FOLLOWS_NOTIF_ENABLED
    val mentionsKey = userId?.let { userPrefKey(it, "push_mentions_enabled") } ?: KEY_MENTIONS_NOTIF_ENABLED
    val messagesKey = userId?.let { userPrefKey(it, "push_messages_enabled") } ?: KEY_MESSAGES_NOTIF_ENABLED
    val announcementsKey =
      userId?.let { userPrefKey(it, "push_announcements_enabled") } ?: KEY_ANNOUNCEMENTS_NOTIF_ENABLED

    return VynozaAppPreferences(
      startFeedMuted = prefs[KEY_START_FEED_MUTED] ?: false,
      autoCheckUpdatesOnLaunch = prefs[KEY_AUTO_CHECK_UPDATES_ON_LAUNCH] ?: true,
      pushEnabled = prefs[pushKey] ?: true,
      likesNotificationsEnabled = prefs[likesKey] ?: true,
      commentsNotificationsEnabled = prefs[commentsKey] ?: true,
      repliesNotificationsEnabled = prefs[repliesKey] ?: true,
      followsNotificationsEnabled = prefs[followsKey] ?: true,
      mentionsNotificationsEnabled = prefs[mentionsKey] ?: true,
      messagesNotificationsEnabled = prefs[messagesKey] ?: true,
      announcementsNotificationsEnabled = prefs[announcementsKey] ?: true,
      // Security alerts are mandatory and protected against disabling.
      securityAlertsEnabled = true,
      notificationPermissionPrompted = prefs[KEY_NOTIF_PERMISSION_PROMPTED] ?: false,
      savedAccounts = decodeSavedAccounts(prefs[KEY_SAVED_ACCOUNTS_JSON]),
      pendingPrefillEmail = prefs[KEY_PENDING_PREFILL_EMAIL]?.takeIf { it.isNotBlank() },
      videoDownloadEnabled = prefs[KEY_VIDEO_DOWNLOAD_ENABLED] ?: false,
      videoCacheLimitMb =
        (prefs[KEY_VIDEO_CACHE_LIMIT_MB] ?: VynozaPreferencesSource.DEFAULT_VIDEO_CACHE_LIMIT_MB)
          .coerceIn(
            VynozaPreferencesSource.MIN_VIDEO_CACHE_LIMIT_MB,
            VynozaPreferencesSource.MAX_VIDEO_CACHE_LIMIT_MB,
          ),
      notInterestedVideoIds = decodeInterests(prefs[KEY_NOT_INTERESTED_VIDEOS_JSON]).toSet(),
      isGuestMode = prefs[KEY_IS_GUEST_MODE] ?: false,
      onboardingCompleted =
        if (userId != null) {
          prefs[userBoolPrefKey(userId, "onboarding_completed")] ?: false
        } else {
          prefs[KEY_ONBOARDING_COMPLETED] ?: false
        },
      selectedInterests =
        if (userId != null) {
          decodeInterests(prefs[userStringPrefKey(userId, "selected_interests_json")])
        } else {
          decodeInterests(prefs[KEY_SELECTED_INTERESTS_JSON])
        },
      interestsSynced =
        if (userId != null) {
          prefs[userBoolPrefKey(userId, "interests_synced")] ?: false
        } else {
          false
        },
      cachedEventsJson = prefs[KEY_CACHED_EVENTS_JSON].orEmpty(),
      dismissedEventKey = prefs[KEY_DISMISSED_EVENT_KEY].orEmpty(),
      lastAppliedLauncherIconKey = prefs[KEY_LAST_LAUNCHER_ICON_KEY].orEmpty().ifBlank { "default" },
    )
  }

  override suspend fun setStartFeedMuted(muted: Boolean) {
    dataStore.edit { prefs ->
      prefs[KEY_START_FEED_MUTED] = muted
    }
  }

  override suspend fun setAutoCheckUpdatesOnLaunch(enabled: Boolean) {
    dataStore.edit { prefs ->
      prefs[KEY_AUTO_CHECK_UPDATES_ON_LAUNCH] = enabled
    }
  }

  override suspend fun setVideoDownloadEnabled(enabled: Boolean) {
    dataStore.edit { prefs ->
      prefs[KEY_VIDEO_DOWNLOAD_ENABLED] = enabled
    }
  }

  override suspend fun setNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {
    dataStore.edit { prefs ->
      prefs[KEY_PUSH_ENABLED] = pushEnabled
      prefs[KEY_LIKES_NOTIF_ENABLED] = likesEnabled
      prefs[KEY_COMMENTS_NOTIF_ENABLED] = commentsEnabled
      prefs[KEY_FOLLOWS_NOTIF_ENABLED] = followsEnabled
    }
  }

  override suspend fun setNotificationPreferencesForUser(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {
    val cleanUid = sanitizeUid(userId)
    if (cleanUid.isEmpty()) {
      setNotificationPreferences(pushEnabled, likesEnabled, commentsEnabled, followsEnabled)
      return
    }
    dataStore.edit { prefs ->
      prefs[userPrefKey(cleanUid, "push_notifications_enabled")] = pushEnabled
      prefs[userPrefKey(cleanUid, "push_likes_enabled")] = likesEnabled
      prefs[userPrefKey(cleanUid, "push_comments_enabled")] = commentsEnabled
      prefs[userPrefKey(cleanUid, "push_follows_enabled")] = followsEnabled
    }
  }

  override suspend fun setExpandedNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ) {
    dataStore.edit { prefs ->
      prefs[KEY_PUSH_ENABLED] = pushEnabled
      prefs[KEY_LIKES_NOTIF_ENABLED] = likesEnabled
      prefs[KEY_COMMENTS_NOTIF_ENABLED] = commentsEnabled
      prefs[KEY_REPLIES_NOTIF_ENABLED] = repliesEnabled
      prefs[KEY_FOLLOWS_NOTIF_ENABLED] = followsEnabled
      prefs[KEY_MENTIONS_NOTIF_ENABLED] = mentionsEnabled
      prefs[KEY_ANNOUNCEMENTS_NOTIF_ENABLED] = announcementsEnabled
    }
  }

  override suspend fun setExpandedNotificationPreferencesForUser(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ) {
    val cleanUid = sanitizeUid(userId)
    if (cleanUid.isEmpty()) {
      setExpandedNotificationPreferences(
        pushEnabled,
        likesEnabled,
        commentsEnabled,
        repliesEnabled,
        followsEnabled,
        mentionsEnabled,
        announcementsEnabled,
      )
      return
    }
    dataStore.edit { prefs ->
      prefs[userPrefKey(cleanUid, "push_notifications_enabled")] = pushEnabled
      prefs[userPrefKey(cleanUid, "push_likes_enabled")] = likesEnabled
      prefs[userPrefKey(cleanUid, "push_comments_enabled")] = commentsEnabled
      prefs[userPrefKey(cleanUid, "push_replies_enabled")] = repliesEnabled
      prefs[userPrefKey(cleanUid, "push_follows_enabled")] = followsEnabled
      prefs[userPrefKey(cleanUid, "push_mentions_enabled")] = mentionsEnabled
      prefs[userPrefKey(cleanUid, "push_announcements_enabled")] = announcementsEnabled
    }
  }

  override suspend fun setMessagesNotificationPreferenceForUser(userId: String, enabled: Boolean) {
    val cleanUid = sanitizeUid(userId)
    dataStore.edit { prefs ->
      if (cleanUid.isEmpty()) {
        prefs[KEY_MESSAGES_NOTIF_ENABLED] = enabled
      } else {
        prefs[userPrefKey(cleanUid, "push_messages_enabled")] = enabled
      }
    }
  }

  override suspend fun setNotificationPermissionPrompted(prompted: Boolean) {
    dataStore.edit { prefs ->
      prefs[KEY_NOTIF_PERMISSION_PROMPTED] = prompted
    }
  }

  override suspend fun getOrCreateInstallationId(): String {
    val existing =
      dataStore.data
        .catch { error ->
          if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .first()[KEY_INSTALLATION_ID]
        ?.takeIf { it.isNotBlank() }
    if (existing != null) return existing

    val generated = "inst_${UUID.randomUUID().toString().replace("-", "").take(24)}"
    dataStore.edit { prefs ->
      if (prefs[KEY_INSTALLATION_ID].isNullOrBlank()) {
        prefs[KEY_INSTALLATION_ID] = generated
      }
    }
    return dataStore.data.first()[KEY_INSTALLATION_ID] ?: generated
  }

  override suspend fun rotateInstallationId(): String {
    val generated = "inst_${UUID.randomUUID().toString().replace("-", "").take(24)}"
    dataStore.edit { prefs ->
      prefs[KEY_INSTALLATION_ID] = generated
    }
    return generated
  }

  override suspend fun upsertSavedAccount(account: SavedAccountSummary) {
    val cleanUid = account.uid.trim()
    val cleanEmail = account.email.trim()
    if (cleanUid.isBlank() || cleanEmail.isBlank()) return
    dataStore.edit { prefs ->
      val existing = decodeSavedAccounts(prefs[KEY_SAVED_ACCOUNTS_JSON])
      val updated =
        listOf(
          SavedAccountSummary(
            uid = cleanUid,
            email = cleanEmail,
            displayName = account.displayName.trim().ifBlank { account.username.ifBlank { cleanEmail } },
            username = account.username.trim(),
            avatarUrl = account.avatarUrl?.takeIf { it.isNotBlank() },
          )
        ) + existing.filterNot { it.uid == cleanUid || it.email.equals(cleanEmail, ignoreCase = true) }
      prefs[KEY_SAVED_ACCOUNTS_JSON] = encodeSavedAccounts(updated.take(6))
    }
  }

  override suspend fun removeSavedAccount(uid: String) {
    dataStore.edit { prefs ->
      val updated = decodeSavedAccounts(prefs[KEY_SAVED_ACCOUNTS_JSON]).filterNot { it.uid == uid }
      prefs[KEY_SAVED_ACCOUNTS_JSON] = encodeSavedAccounts(updated)
    }
  }

  override suspend fun setPendingPrefillEmail(email: String?) {
    dataStore.edit { prefs ->
      if (email.isNullOrBlank()) {
        prefs.remove(KEY_PENDING_PREFILL_EMAIL)
      } else {
        prefs[KEY_PENDING_PREFILL_EMAIL] = email.trim()
      }
    }
  }

  override suspend fun getLastActiveUserId(): String? =
    dataStore.data
      .catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
      }
      .first()[KEY_LAST_ACTIVE_USER_ID]
      ?.takeIf { it.isNotBlank() }

  override suspend fun setLastActiveUserId(userId: String?) {
    dataStore.edit { prefs ->
      val clean = userId?.trim()?.takeIf { it.isNotEmpty() }
      if (clean == null) {
        prefs.remove(KEY_LAST_ACTIVE_USER_ID)
      } else {
        prefs[KEY_LAST_ACTIVE_USER_ID] = clean
      }
    }
  }

  override suspend fun enqueuePendingTokenRemoval(userId: String, installationId: String) {
    val cleanUid = userId.trim()
    val cleanInst = installationId.trim()
    if (cleanUid.isBlank() || cleanInst.isBlank()) return
    dataStore.edit { prefs ->
      val existing = decodePendingTokenRemovals(prefs[KEY_PENDING_TOKEN_REMOVALS_JSON])
      val entry = PendingFcmTokenRemoval(cleanUid, cleanInst)
      val next =
        (listOf(entry) + existing.filterNot { it.userId == cleanUid && it.installationId == cleanInst })
          .take(20)
      prefs[KEY_PENDING_TOKEN_REMOVALS_JSON] = encodePendingTokenRemovals(next)
    }
  }

  override suspend fun getPendingTokenRemovals(userId: String?): List<PendingFcmTokenRemoval> {
    val raw =
      dataStore.data
        .catch { error ->
          if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .first()[KEY_PENDING_TOKEN_REMOVALS_JSON]
    val all = decodePendingTokenRemovals(raw)
    val filterUid = userId?.trim()?.takeIf { it.isNotEmpty() }
    return if (filterUid == null) all else all.filter { it.userId == filterUid }
  }

  override suspend fun removePendingTokenRemoval(userId: String, installationId: String) {
    val cleanUid = userId.trim()
    val cleanInst = installationId.trim()
    dataStore.edit { prefs ->
      val next =
        decodePendingTokenRemovals(prefs[KEY_PENDING_TOKEN_REMOVALS_JSON])
          .filterNot { it.userId == cleanUid && it.installationId == cleanInst }
      if (next.isEmpty()) {
        prefs.remove(KEY_PENDING_TOKEN_REMOVALS_JSON)
      } else {
        prefs[KEY_PENDING_TOKEN_REMOVALS_JSON] = encodePendingTokenRemovals(next)
      }
    }
  }

  override suspend fun setGuestMode(isGuest: Boolean) {
    dataStore.edit { prefs ->
      prefs[KEY_IS_GUEST_MODE] = isGuest
    }
  }

  override suspend fun setOnboardingCompleted(completed: Boolean) {
    dataStore.edit { prefs ->
      prefs[KEY_ONBOARDING_COMPLETED] = completed
    }
  }

  override suspend fun setSelectedInterests(interests: List<String>) {
    dataStore.edit { prefs ->
      prefs[KEY_SELECTED_INTERESTS_JSON] = encodeInterests(interests)
    }
  }

  override suspend fun setOnboardingCompletedForUser(userId: String, completed: Boolean) {
    val cleanUid = sanitizeUid(userId)
    if (cleanUid.isEmpty()) {
      setOnboardingCompleted(completed)
      return
    }
    dataStore.edit { prefs ->
      prefs[userBoolPrefKey(cleanUid, "onboarding_completed")] = completed
    }
  }

  override suspend fun setSelectedInterestsForUser(userId: String, interests: List<String>) {
    val cleanUid = sanitizeUid(userId)
    if (cleanUid.isEmpty()) {
      setSelectedInterests(interests)
      return
    }
    dataStore.edit { prefs ->
      prefs[userStringPrefKey(cleanUid, "selected_interests_json")] = encodeInterests(interests)
    }
  }

  override suspend fun setInterestsStateForUser(
    userId: String,
    interests: List<String>,
    completed: Boolean,
    synced: Boolean,
  ) {
    val cleanUid = sanitizeUid(userId)
    if (cleanUid.isEmpty()) {
      dataStore.edit { prefs ->
        prefs[KEY_SELECTED_INTERESTS_JSON] = encodeInterests(interests)
        prefs[KEY_ONBOARDING_COMPLETED] = completed
      }
      return
    }
    dataStore.edit { prefs ->
      prefs[userStringPrefKey(cleanUid, "selected_interests_json")] = encodeInterests(interests)
      prefs[userBoolPrefKey(cleanUid, "onboarding_completed")] = completed
      prefs[userBoolPrefKey(cleanUid, "interests_synced")] = synced
    }
  }

  override suspend fun setVideoCacheLimitMb(limitMb: Int) {
    val clamped =
      limitMb.coerceIn(
        VynozaPreferencesSource.MIN_VIDEO_CACHE_LIMIT_MB,
        VynozaPreferencesSource.MAX_VIDEO_CACHE_LIMIT_MB,
      )
    dataStore.edit { prefs ->
      prefs[KEY_VIDEO_CACHE_LIMIT_MB] = clamped
    }
  }

  override suspend fun markVideoNotInterested(videoId: String) {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return
    dataStore.edit { prefs ->
      val current = decodeInterests(prefs[KEY_NOT_INTERESTED_VIDEOS_JSON])
      val updated = (listOf(cleanId) + current.filterNot { it == cleanId }).take(250)
      prefs[KEY_NOT_INTERESTED_VIDEOS_JSON] = encodeInterests(updated)
    }
  }

  override suspend fun unmarkVideoNotInterested(videoId: String) {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return
    dataStore.edit { prefs ->
      val updated = decodeInterests(prefs[KEY_NOT_INTERESTED_VIDEOS_JSON]).filterNot { it == cleanId }
      prefs[KEY_NOT_INTERESTED_VIDEOS_JSON] = encodeInterests(updated)
    }
  }

  override suspend fun setCachedEventsJson(json: String) {
    dataStore.edit { prefs ->
      prefs[KEY_CACHED_EVENTS_JSON] = json
    }
  }

  override suspend fun setDismissedEventKey(key: String) {
    dataStore.edit { prefs ->
      prefs[KEY_DISMISSED_EVENT_KEY] = key.trim()
    }
  }

  override suspend fun setLastAppliedLauncherIconKey(key: String) {
    dataStore.edit { prefs ->
      prefs[KEY_LAST_LAUNCHER_ICON_KEY] = key.trim().ifBlank { "default" }
    }
  }

  private fun encodeInterests(interests: List<String>): String {
    val array = JSONArray()
    interests.forEach { array.put(it) }
    return array.toString()
  }

  private fun decodeInterests(rawJson: String?): List<String> {
    if (rawJson.isNullOrBlank()) return emptyList()
    return runCatching {
      val array = JSONArray(rawJson)
      buildList {
        for (i in 0 until array.length()) {
          val item = array.optString(i).trim()
          if (item.isNotBlank()) add(item)
        }
      }
    }.getOrDefault(emptyList())
  }

  private fun encodeSavedAccounts(accounts: List<SavedAccountSummary>): String {
    val array = JSONArray()
    accounts.forEach { account ->
      array.put(
        JSONObject().apply {
          put("uid", account.uid)
          put("email", account.email)
          put("displayName", account.displayName)
          put("username", account.username)
          if (!account.avatarUrl.isNullOrBlank()) {
            put("avatarUrl", account.avatarUrl)
          }
        }
      )
    }
    return array.toString()
  }

  private fun decodeSavedAccounts(rawJson: String?): List<SavedAccountSummary> {
    if (rawJson.isNullOrBlank()) return emptyList()
    return runCatching {
      val array = JSONArray(rawJson)
      buildList {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          val uid = obj.optString("uid").trim()
          val email = obj.optString("email").trim()
          if (uid.isBlank() || email.isBlank()) continue
          add(
            SavedAccountSummary(
              uid = uid,
              email = email,
              displayName = obj.optString("displayName").ifBlank { email },
              username = obj.optString("username"),
              avatarUrl = obj.optString("avatarUrl").takeIf { it.isNotBlank() },
            )
          )
        }
      }
    }.getOrDefault(emptyList())
  }

  private fun encodePendingTokenRemovals(items: List<PendingFcmTokenRemoval>): String {
    val array = JSONArray()
    items.forEach { item ->
      array.put(
        JSONObject().apply {
          put("userId", item.userId)
          put("installationId", item.installationId)
        }
      )
    }
    return array.toString()
  }

  private fun decodePendingTokenRemovals(rawJson: String?): List<PendingFcmTokenRemoval> {
    if (rawJson.isNullOrBlank()) return emptyList()
    return runCatching {
      val array = JSONArray(rawJson)
      buildList {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          val uid = obj.optString("userId").trim()
          val inst = obj.optString("installationId").trim()
          if (uid.isNotBlank() && inst.isNotBlank()) {
            add(PendingFcmTokenRemoval(uid, inst))
          }
        }
      }
    }.getOrDefault(emptyList())
  }

  private fun sanitizeUid(userId: String): String =
    userId.trim().filter { it.isLetterOrDigit() || it == '_' || it == '-' }

  private fun userPrefKey(safeUid: String, suffix: String): Preferences.Key<Boolean> =
    booleanPreferencesKey("u_${safeUid}_$suffix")

  private fun userBoolPrefKey(userId: String, suffix: String) =
    booleanPreferencesKey("u_${sanitizeUid(userId)}_$suffix")

  private fun userStringPrefKey(userId: String, suffix: String) =
    stringPreferencesKey("u_${sanitizeUid(userId)}_$suffix")

  private companion object {
    val KEY_START_FEED_MUTED = booleanPreferencesKey("start_feed_muted")
    val KEY_AUTO_CHECK_UPDATES_ON_LAUNCH = booleanPreferencesKey("auto_check_updates_on_launch")
    val KEY_PUSH_ENABLED = booleanPreferencesKey("push_notifications_enabled")
    val KEY_LIKES_NOTIF_ENABLED = booleanPreferencesKey("push_likes_enabled")
    val KEY_COMMENTS_NOTIF_ENABLED = booleanPreferencesKey("push_comments_enabled")
    val KEY_REPLIES_NOTIF_ENABLED = booleanPreferencesKey("push_replies_enabled")
    val KEY_FOLLOWS_NOTIF_ENABLED = booleanPreferencesKey("push_follows_enabled")
    val KEY_MENTIONS_NOTIF_ENABLED = booleanPreferencesKey("push_mentions_enabled")
    val KEY_MESSAGES_NOTIF_ENABLED = booleanPreferencesKey("push_messages_enabled")
    val KEY_ANNOUNCEMENTS_NOTIF_ENABLED = booleanPreferencesKey("push_announcements_enabled")
    val KEY_NOTIF_PERMISSION_PROMPTED = booleanPreferencesKey("notification_permission_prompted")
    val KEY_INSTALLATION_ID = stringPreferencesKey("push_installation_id")
    val KEY_SAVED_ACCOUNTS_JSON = stringPreferencesKey("saved_accounts_json")
    val KEY_PENDING_PREFILL_EMAIL = stringPreferencesKey("pending_prefill_email")
    val KEY_LAST_ACTIVE_USER_ID = stringPreferencesKey("last_active_user_id")
    val KEY_PENDING_TOKEN_REMOVALS_JSON = stringPreferencesKey("pending_fcm_token_removals_json")
    val KEY_VIDEO_DOWNLOAD_ENABLED = booleanPreferencesKey("video_download_enabled")
    val KEY_VIDEO_CACHE_LIMIT_MB = intPreferencesKey("video_cache_limit_mb")
    val KEY_NOT_INTERESTED_VIDEOS_JSON = stringPreferencesKey("not_interested_videos_json")
    val KEY_IS_GUEST_MODE = booleanPreferencesKey("is_guest_mode")
    val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    val KEY_SELECTED_INTERESTS_JSON = stringPreferencesKey("selected_interests_json")
    val KEY_CACHED_EVENTS_JSON = stringPreferencesKey("cached_events_json")
    val KEY_DISMISSED_EVENT_KEY = stringPreferencesKey("dismissed_event_key")
    val KEY_LAST_LAUNCHER_ICON_KEY = stringPreferencesKey("last_applied_launcher_icon_key")
  }
}

class InMemoryVynozaPreferences(
  initial: VynozaAppPreferences = VynozaAppPreferences(),
  private var installationId: String = "inst_test_${UUID.randomUUID().toString().replace("-", "").take(12)}",
) : VynozaPreferencesSource {
  private val state = MutableStateFlow(initial.copy(securityAlertsEnabled = true))
  private val perUserNotificationOverrides = MutableStateFlow<Map<String, VynozaAppPreferences>>(emptyMap())
  private var lastActiveUserId: String? = null
  private val pendingTokenRemovals = mutableListOf<PendingFcmTokenRemoval>()

  override val preferencesFlow: Flow<VynozaAppPreferences> = state.asStateFlow()

  override fun preferencesFlowForUser(userId: String): Flow<VynozaAppPreferences> {
    val cleanUid = userId.trim()
    if (cleanUid.isBlank()) return preferencesFlow
    return perUserNotificationOverrides.map { overrides ->
      val global = state.value
      val userPrefs = overrides[cleanUid]
      if (userPrefs == null) {
        global.copy(
          pushEnabled = true,
          likesNotificationsEnabled = true,
          commentsNotificationsEnabled = true,
          repliesNotificationsEnabled = true,
          followsNotificationsEnabled = true,
          mentionsNotificationsEnabled = true,
          messagesNotificationsEnabled = true,
          announcementsNotificationsEnabled = true,
          securityAlertsEnabled = true,
          onboardingCompleted = false,
          selectedInterests = emptyList(),
          interestsSynced = false,
        )
      } else {
        global.copy(
          pushEnabled = userPrefs.pushEnabled,
          likesNotificationsEnabled = userPrefs.likesNotificationsEnabled,
          commentsNotificationsEnabled = userPrefs.commentsNotificationsEnabled,
          repliesNotificationsEnabled = userPrefs.repliesNotificationsEnabled,
          followsNotificationsEnabled = userPrefs.followsNotificationsEnabled,
          mentionsNotificationsEnabled = userPrefs.mentionsNotificationsEnabled,
          messagesNotificationsEnabled = userPrefs.messagesNotificationsEnabled,
          announcementsNotificationsEnabled = userPrefs.announcementsNotificationsEnabled,
          securityAlertsEnabled = true,
          onboardingCompleted = userPrefs.onboardingCompleted,
          selectedInterests = userPrefs.selectedInterests,
          interestsSynced = userPrefs.interestsSynced,
        )
      }
    }
  }

  override suspend fun setStartFeedMuted(muted: Boolean) {
    state.value = state.value.copy(startFeedMuted = muted)
  }

  override suspend fun setAutoCheckUpdatesOnLaunch(enabled: Boolean) {
    state.value = state.value.copy(autoCheckUpdatesOnLaunch = enabled)
  }

  override suspend fun setVideoDownloadEnabled(enabled: Boolean) {
    state.value = state.value.copy(videoDownloadEnabled = enabled)
  }

  override suspend fun setNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {
    state.value =
      state.value.copy(
        pushEnabled = pushEnabled,
        likesNotificationsEnabled = likesEnabled,
        commentsNotificationsEnabled = commentsEnabled,
        followsNotificationsEnabled = followsEnabled,
        securityAlertsEnabled = true,
      )
  }

  override suspend fun setNotificationPreferencesForUser(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {
    val cleanUid = userId.trim()
    if (cleanUid.isBlank()) {
      setNotificationPreferences(pushEnabled, likesEnabled, commentsEnabled, followsEnabled)
      return
    }
    val cur = perUserNotificationOverrides.value[cleanUid] ?: VynozaAppPreferences()
    perUserNotificationOverrides.value =
      perUserNotificationOverrides.value + (
        cleanUid to
          cur.copy(
            pushEnabled = pushEnabled,
            likesNotificationsEnabled = likesEnabled,
            commentsNotificationsEnabled = commentsEnabled,
            followsNotificationsEnabled = followsEnabled,
            securityAlertsEnabled = true,
          )
      )
  }

  override suspend fun setExpandedNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ) {
    state.value =
      state.value.copy(
        pushEnabled = pushEnabled,
        likesNotificationsEnabled = likesEnabled,
        commentsNotificationsEnabled = commentsEnabled,
        repliesNotificationsEnabled = repliesEnabled,
        followsNotificationsEnabled = followsEnabled,
        mentionsNotificationsEnabled = mentionsEnabled,
        announcementsNotificationsEnabled = announcementsEnabled,
        securityAlertsEnabled = true,
      )
  }

  override suspend fun setExpandedNotificationPreferencesForUser(
    userId: String,
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ) {
    val cleanUid = userId.trim()
    if (cleanUid.isBlank()) {
      setExpandedNotificationPreferences(
        pushEnabled,
        likesEnabled,
        commentsEnabled,
        repliesEnabled,
        followsEnabled,
        mentionsEnabled,
        announcementsEnabled,
      )
      return
    }
    val cur = perUserNotificationOverrides.value[cleanUid] ?: VynozaAppPreferences()
    perUserNotificationOverrides.value =
      perUserNotificationOverrides.value + (
        cleanUid to
          cur.copy(
            pushEnabled = pushEnabled,
            likesNotificationsEnabled = likesEnabled,
            commentsNotificationsEnabled = commentsEnabled,
            repliesNotificationsEnabled = repliesEnabled,
            followsNotificationsEnabled = followsEnabled,
            mentionsNotificationsEnabled = mentionsEnabled,
            announcementsNotificationsEnabled = announcementsEnabled,
            securityAlertsEnabled = true,
          )
      )
  }

  override suspend fun setMessagesNotificationPreferenceForUser(userId: String, enabled: Boolean) {
    val cleanUid = userId.trim()
    if (cleanUid.isBlank()) {
      state.value = state.value.copy(messagesNotificationsEnabled = enabled)
      return
    }
    val cur = perUserNotificationOverrides.value[cleanUid] ?: VynozaAppPreferences()
    perUserNotificationOverrides.value =
      perUserNotificationOverrides.value + (cleanUid to cur.copy(messagesNotificationsEnabled = enabled))
  }

  override suspend fun setNotificationPermissionPrompted(prompted: Boolean) {
    state.value = state.value.copy(notificationPermissionPrompted = prompted)
  }

  override suspend fun getOrCreateInstallationId(): String = installationId

  override suspend fun rotateInstallationId(): String {
    val generated = "inst_test_${UUID.randomUUID().toString().replace("-", "").take(12)}"
    installationId = generated
    return generated
  }

  override suspend fun upsertSavedAccount(account: SavedAccountSummary) {
    val cleanUid = account.uid.trim()
    val cleanEmail = account.email.trim()
    if (cleanUid.isBlank() || cleanEmail.isBlank()) return
    val updated =
      listOf(account) +
        state.value.savedAccounts.filterNot {
          it.uid == cleanUid || it.email.equals(cleanEmail, ignoreCase = true)
        }
    state.value = state.value.copy(savedAccounts = updated.take(6))
  }

  override suspend fun removeSavedAccount(uid: String) {
    state.value = state.value.copy(savedAccounts = state.value.savedAccounts.filterNot { it.uid == uid })
  }

  override suspend fun setPendingPrefillEmail(email: String?) {
    state.value = state.value.copy(pendingPrefillEmail = email?.trim()?.takeIf { it.isNotBlank() })
  }

  override suspend fun getLastActiveUserId(): String? = lastActiveUserId

  override suspend fun setLastActiveUserId(userId: String?) {
    lastActiveUserId = userId?.trim()?.takeIf { it.isNotEmpty() }
  }

  override suspend fun enqueuePendingTokenRemoval(userId: String, installationId: String) {
    val cleanUid = userId.trim()
    val cleanInst = installationId.trim()
    if (cleanUid.isBlank() || cleanInst.isBlank()) return
    pendingTokenRemovals.removeAll { it.userId == cleanUid && it.installationId == cleanInst }
    pendingTokenRemovals.add(0, PendingFcmTokenRemoval(cleanUid, cleanInst))
  }

  override suspend fun getPendingTokenRemovals(userId: String?): List<PendingFcmTokenRemoval> {
    val filterUid = userId?.trim()?.takeIf { it.isNotEmpty() }
    return if (filterUid == null) {
      pendingTokenRemovals.toList()
    } else {
      pendingTokenRemovals.filter { it.userId == filterUid }
    }
  }

  override suspend fun removePendingTokenRemoval(userId: String, installationId: String) {
    pendingTokenRemovals.removeAll { it.userId == userId.trim() && it.installationId == installationId.trim() }
  }

  override suspend fun setGuestMode(isGuest: Boolean) {
    state.value = state.value.copy(isGuestMode = isGuest)
  }

  override suspend fun setOnboardingCompleted(completed: Boolean) {
    state.value = state.value.copy(onboardingCompleted = completed)
  }

  override suspend fun setSelectedInterests(interests: List<String>) {
    state.value = state.value.copy(selectedInterests = interests)
  }

  override suspend fun setOnboardingCompletedForUser(userId: String, completed: Boolean) {
    val cleanUid = userId.trim()
    if (cleanUid.isBlank()) {
      setOnboardingCompleted(completed)
      return
    }
    val cur = perUserNotificationOverrides.value[cleanUid] ?: VynozaAppPreferences()
    perUserNotificationOverrides.value =
      perUserNotificationOverrides.value + (cleanUid to cur.copy(onboardingCompleted = completed))
  }

  override suspend fun setSelectedInterestsForUser(userId: String, interests: List<String>) {
    val cleanUid = userId.trim()
    if (cleanUid.isBlank()) {
      setSelectedInterests(interests)
      return
    }
    val cur = perUserNotificationOverrides.value[cleanUid] ?: VynozaAppPreferences()
    perUserNotificationOverrides.value =
      perUserNotificationOverrides.value + (cleanUid to cur.copy(selectedInterests = interests))
  }

  override suspend fun setInterestsStateForUser(
    userId: String,
    interests: List<String>,
    completed: Boolean,
    synced: Boolean,
  ) {
    val cleanUid = userId.trim()
    if (cleanUid.isBlank()) {
      state.value = state.value.copy(selectedInterests = interests, onboardingCompleted = completed, interestsSynced = synced)
      return
    }
    val cur = perUserNotificationOverrides.value[cleanUid] ?: VynozaAppPreferences()
    perUserNotificationOverrides.value =
      perUserNotificationOverrides.value + (
        cleanUid to cur.copy(
          selectedInterests = interests,
          onboardingCompleted = completed,
          interestsSynced = synced,
        )
      )
  }

  override suspend fun setVideoCacheLimitMb(limitMb: Int) {
    val clamped =
      limitMb.coerceIn(
        VynozaPreferencesSource.MIN_VIDEO_CACHE_LIMIT_MB,
        VynozaPreferencesSource.MAX_VIDEO_CACHE_LIMIT_MB,
      )
    state.value = state.value.copy(videoCacheLimitMb = clamped)
  }

  override suspend fun markVideoNotInterested(videoId: String) {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return
    state.value =
      state.value.copy(
        notInterestedVideoIds = (state.value.notInterestedVideoIds + cleanId).take(250).toSet()
      )
  }

  override suspend fun unmarkVideoNotInterested(videoId: String) {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return
    state.value =
      state.value.copy(
        notInterestedVideoIds = state.value.notInterestedVideoIds - cleanId
      )
  }

  override suspend fun setCachedEventsJson(json: String) {
    state.value = state.value.copy(cachedEventsJson = json)
  }

  override suspend fun setDismissedEventKey(key: String) {
    state.value = state.value.copy(dismissedEventKey = key.trim())
  }

  override suspend fun setLastAppliedLauncherIconKey(key: String) {
    state.value = state.value.copy(lastAppliedLauncherIconKey = key.trim().ifBlank { "default" })
  }
}
