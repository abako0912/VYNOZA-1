package com.vynoza.app.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.data.preferences.VynozaPreferencesSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.data.studio.StudioFilePaths
import com.vynoza.app.push.VynozaPushSyncSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class SettingsStorageSummary(
  val cacheBytes: Long = 0L,
  val draftsBytes: Long = 0L,
  val draftsCount: Int = 0,
  val recentTracksCount: Int = 0,
  val isRefreshing: Boolean = false,
)

class SettingsViewModel(
  private val preferencesSource: VynozaPreferencesSource,
  private val studioStore: CreateStudioLocalStore,
  private val authService: VynozaAuthService,
  private val pushSyncSource: VynozaPushSyncSource? = null,
  private val currentUserId: String? = null,
) : ViewModel() {

  val preferences: StateFlow<VynozaAppPreferences> =
    preferencesSource.preferencesFlow.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = VynozaAppPreferences(),
    )

  private val diskBytesState = MutableStateFlow(DiskUsageBytes())

  val storageSummary: StateFlow<SettingsStorageSummary> =
    combine(
      diskBytesState,
      studioStore.observeDrafts(),
      studioStore.observeRecentlyPlayed(),
    ) { disk, drafts, recent ->
      SettingsStorageSummary(
        cacheBytes = disk.cacheBytes,
        draftsBytes = disk.draftsBytes,
        draftsCount = drafts.size,
        recentTracksCount = recent.size,
        isRefreshing = disk.isRefreshing,
      )
    }.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = SettingsStorageSummary(),
    )

  private val _isSendingPasswordReset = MutableStateFlow(false)
  val isSendingPasswordReset: StateFlow<Boolean> = _isSendingPasswordReset.asStateFlow()

  private val _accountActionMessage = MutableStateFlow<String?>(null)
  val accountActionMessage: StateFlow<String?> = _accountActionMessage.asStateFlow()

  private val _accountActionIsError = MutableStateFlow(false)
  val accountActionIsError: StateFlow<Boolean> = _accountActionIsError.asStateFlow()

  private val _isClearingCache = MutableStateFlow(false)
  val isClearingCache: StateFlow<Boolean> = _isClearingCache.asStateFlow()

  private val _storageActionMessage = MutableStateFlow<String?>(null)
  val storageActionMessage: StateFlow<String?> = _storageActionMessage.asStateFlow()

  fun setStartFeedMuted(muted: Boolean) {
    viewModelScope.launch {
      preferencesSource.setStartFeedMuted(muted)
    }
  }

  fun setAutoCheckUpdatesOnLaunch(enabled: Boolean) {
    viewModelScope.launch {
      preferencesSource.setAutoCheckUpdatesOnLaunch(enabled)
    }
  }

  fun updatePushNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {
    viewModelScope.launch {
      val uid = currentUserId?.takeIf { it.isNotBlank() }
      if (pushSyncSource != null && uid != null) {
        pushSyncSource.saveNotificationPreferences(
          userId = uid,
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          followsEnabled = followsEnabled,
        )
      } else {
        preferencesSource.setNotificationPreferences(
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          followsEnabled = followsEnabled,
        )
      }
    }
  }

  fun sendPasswordResetEmail(email: String?) {
    val cleanEmail = email?.trim().orEmpty()
    if (cleanEmail.isBlank() || _isSendingPasswordReset.value) {
      if (cleanEmail.isBlank()) {
        _accountActionIsError.value = true
        _accountActionMessage.value = "No email address is linked to this account."
      }
      return
    }
    _isSendingPasswordReset.value = true
    _accountActionMessage.value = null
    _accountActionIsError.value = false

    viewModelScope.launch {
      try {
        when (val result = authService.sendPasswordResetEmail(cleanEmail)) {
          AuthOperationResult.Success -> {
            _accountActionIsError.value = false
            _accountActionMessage.value = "Password reset email sent to $cleanEmail."
          }

          is AuthOperationResult.Error -> {
            _accountActionIsError.value = true
            _accountActionMessage.value = result.message
          }
        }
      } finally {
        _isSendingPasswordReset.value = false
      }
    }
  }

  fun clearAccountMessage() {
    _accountActionMessage.value = null
    _accountActionIsError.value = false
  }

  fun refreshStorageSummary(
    context: Context,
    preserveUpdatesCache: Boolean = false,
  ) {
    val appCtx = context.applicationContext
    diskBytesState.value = diskBytesState.value.copy(isRefreshing = true)
    viewModelScope.launch {
      val measured = withContext(Dispatchers.IO) { measureDiskUsage(appCtx, preserveUpdatesCache) }
      diskBytesState.value = measured.copy(isRefreshing = false)
    }
  }

  fun clearTemporaryCache(
    context: Context,
    preserveUpdatesCache: Boolean = false,
  ) {
    if (_isClearingCache.value) return
    val appCtx = context.applicationContext
    _isClearingCache.value = true
    _storageActionMessage.value = null

    viewModelScope.launch {
      try {
        val freedBytes =
          withContext(Dispatchers.IO) {
            val targets = clearableCacheDirectories(appCtx, preserveUpdatesCache)
            val beforeBytes = targets.sumOf(::directorySizeBytes)
            targets.forEach { dir ->
              if (dir.exists()) {
                dir.listFiles()?.forEach { child -> runCatching { child.deleteRecursively() } }
              }
            }
            val afterBytes = targets.sumOf(::directorySizeBytes)
            (beforeBytes - afterBytes).coerceAtLeast(0L)
          }
        diskBytesState.value =
          withContext(Dispatchers.IO) { measureDiskUsage(appCtx, preserveUpdatesCache) }
        _storageActionMessage.value =
          if (freedBytes > 0L) {
            "Cleared ${formatStorageBytes(freedBytes)} of temporary cache."
          } else {
            "Temporary cache is already clean."
          }
      } finally {
        _isClearingCache.value = false
      }
    }
  }

  fun clearRecentlyPlayedMusic() {
    viewModelScope.launch {
      studioStore
        .clearRecentlyPlayed()
        .onSuccess {
          _storageActionMessage.value = "Cleared recently played music history."
        }
        .onFailure { err ->
          _storageActionMessage.value = err.localizedMessage ?: "Unable to clear music history."
        }
    }
  }

  fun clearStorageMessage() {
    _storageActionMessage.value = null
  }

  private fun measureDiskUsage(
    context: Context,
    preserveUpdatesCache: Boolean,
  ): DiskUsageBytes {
    val cacheBytes = clearableCacheDirectories(context, preserveUpdatesCache).sumOf(::directorySizeBytes)
    val draftsBytes = directorySizeBytes(StudioFilePaths.draftsRootDir(context))
    return DiskUsageBytes(cacheBytes = cacheBytes, draftsBytes = draftsBytes)
  }

  private fun clearableCacheDirectories(
    context: Context,
    preserveUpdatesCache: Boolean,
  ): List<File> =
    buildList {
      add(StudioFilePaths.studioCacheDir(context))
      if (!preserveUpdatesCache) {
        add(File(context.cacheDir, "updates"))
      }
      add(File(context.cacheDir, "image_cache"))
      add(File(context.cacheDir, "exoplayer"))
    }

  private fun directorySizeBytes(root: File): Long {
    if (!root.exists()) return 0L
    if (root.isFile) return root.length().coerceAtLeast(0L)
    var total = 0L
    root.listFiles()?.forEach { child ->
      total += directorySizeBytes(child)
    }
    return total
  }

  private data class DiskUsageBytes(
    val cacheBytes: Long = 0L,
    val draftsBytes: Long = 0L,
    val isRefreshing: Boolean = false,
  )

  companion object {
    private const val STOP_TIMEOUT_MILLIS = 5000L

    fun formatStorageBytes(bytes: Long): String {
      val safe = bytes.coerceAtLeast(0L)
      return when {
        safe < 1024L -> "$safe B"
        safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
        safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
      }
    }
  }
}
