package com.vynoza.app.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.IOException
import java.util.UUID

data class VynozaAppPreferences(
  val startFeedMuted: Boolean = false,
  val autoCheckUpdatesOnLaunch: Boolean = true,
  val pushEnabled: Boolean = true,
  val likesNotificationsEnabled: Boolean = true,
  val commentsNotificationsEnabled: Boolean = true,
  val followsNotificationsEnabled: Boolean = true,
  val notificationPermissionPrompted: Boolean = false,
)

interface VynozaPreferencesSource {
  val preferencesFlow: Flow<VynozaAppPreferences>
  suspend fun setStartFeedMuted(muted: Boolean)
  suspend fun setAutoCheckUpdatesOnLaunch(enabled: Boolean)
  suspend fun setNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {}
  suspend fun setNotificationPermissionPrompted(prompted: Boolean) {}
  suspend fun getOrCreateInstallationId(): String = DEFAULT_INSTALLATION_ID

  companion object {
    const val DEFAULT_INSTALLATION_ID = "inst_default"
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

  override val preferencesFlow: Flow<VynozaAppPreferences> =
    dataStore.data
      .catch { error ->
        if (error is IOException) {
          emit(emptyPreferences())
        } else {
          throw error
        }
      }
      .map { prefs ->
        VynozaAppPreferences(
          startFeedMuted = prefs[KEY_START_FEED_MUTED] ?: false,
          autoCheckUpdatesOnLaunch = prefs[KEY_AUTO_CHECK_UPDATES_ON_LAUNCH] ?: true,
          pushEnabled = prefs[KEY_PUSH_ENABLED] ?: true,
          likesNotificationsEnabled = prefs[KEY_LIKES_NOTIF_ENABLED] ?: true,
          commentsNotificationsEnabled = prefs[KEY_COMMENTS_NOTIF_ENABLED] ?: true,
          followsNotificationsEnabled = prefs[KEY_FOLLOWS_NOTIF_ENABLED] ?: true,
          notificationPermissionPrompted = prefs[KEY_NOTIF_PERMISSION_PROMPTED] ?: false,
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

  private companion object {
    val KEY_START_FEED_MUTED = booleanPreferencesKey("start_feed_muted")
    val KEY_AUTO_CHECK_UPDATES_ON_LAUNCH = booleanPreferencesKey("auto_check_updates_on_launch")
    val KEY_PUSH_ENABLED = booleanPreferencesKey("push_notifications_enabled")
    val KEY_LIKES_NOTIF_ENABLED = booleanPreferencesKey("push_likes_enabled")
    val KEY_COMMENTS_NOTIF_ENABLED = booleanPreferencesKey("push_comments_enabled")
    val KEY_FOLLOWS_NOTIF_ENABLED = booleanPreferencesKey("push_follows_enabled")
    val KEY_NOTIF_PERMISSION_PROMPTED = booleanPreferencesKey("notification_permission_prompted")
    val KEY_INSTALLATION_ID = stringPreferencesKey("push_installation_id")
  }
}

class InMemoryVynozaPreferences(
  initial: VynozaAppPreferences = VynozaAppPreferences(),
  private var installationId: String = "inst_test_${UUID.randomUUID().toString().replace("-", "").take(12)}",
) : VynozaPreferencesSource {
  private val state = MutableStateFlow(initial)
  override val preferencesFlow: Flow<VynozaAppPreferences> = state.asStateFlow()

  override suspend fun setStartFeedMuted(muted: Boolean) {
    state.value = state.value.copy(startFeedMuted = muted)
  }

  override suspend fun setAutoCheckUpdatesOnLaunch(enabled: Boolean) {
    state.value = state.value.copy(autoCheckUpdatesOnLaunch = enabled)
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
      )
  }

  override suspend fun setNotificationPermissionPrompted(prompted: Boolean) {
    state.value = state.value.copy(notificationPermissionPrompted = prompted)
  }

  override suspend fun getOrCreateInstallationId(): String = installationId
}
