package com.vynoza.app.ui.settings

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.DeviceSession
import com.vynoza.app.core.model.MessagePrivacy
import com.vynoza.app.core.model.NotificationType
import com.vynoza.app.core.model.PostVisibility
import com.vynoza.app.core.model.UserPrivateAccount
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.data.media.VynozaVideoCache
import com.vynoza.app.data.preferences.AccountCacheCleaner
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.data.preferences.VynozaPreferencesSource
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.repository.VynozaNotificationSource
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.ImageUploadResult
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.data.studio.StudioFilePaths
import com.vynoza.app.push.VynozaPushSyncSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class SettingsStorageSummary(
  val cacheBytes: Long = 0L,
  val videoCacheBytes: Long = 0L,
  val draftsBytes: Long = 0L,
  val draftsCount: Int = 0,
  val recentTracksCount: Int = 0,
  val isRefreshing: Boolean = false,
)

data class PhoneVerificationUiState(
  val verificationId: String? = null,
  val pendingPhoneE164: String? = null,
  val isSendingCode: Boolean = false,
  val isVerifyingCode: Boolean = false,
  val statusMessage: String? = null,
  val isError: Boolean = false,
  val completed: Boolean = false,
)

class SettingsViewModel(
  private val preferencesSource: VynozaPreferencesSource,
  private val studioStore: CreateStudioLocalStore,
  private val authService: VynozaAuthService,
  private val pushSyncSource: VynozaPushSyncSource? = null,
  private val currentUserId: String? = null,
  private val userRepository: VynozaUserSource? = null,
  private val videoRepository: VynozaVideoSource? = null,
  private val notificationRepository: VynozaNotificationSource? = null,
  private val mediaStorageService: MediaStorageService? = null,
  private val adminMusicRepository: AdminMusicSource? = null,
  private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : ViewModel() {

  private val uidOrNull: String?
    get() = currentUserId?.trim()?.takeIf { it.isNotEmpty() }

  val preferences: StateFlow<VynozaAppPreferences> =
    (uidOrNull?.let { preferencesSource.preferencesFlowForUser(it) } ?: preferencesSource.preferencesFlow)
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = VynozaAppPreferences(),
      )

  val privateAccount: StateFlow<UserPrivateAccount?> =
    (if (userRepository != null && uidOrNull != null) {
      userRepository.observePrivateAccount(uidOrNull!!)
    } else {
      flowOf(null)
    }).stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = null,
    )

  val publicProfile: StateFlow<UserPublicProfile?> =
    (if (userRepository != null && uidOrNull != null) {
      userRepository.observePublicProfile(uidOrNull!!)
    } else {
      flowOf(null)
    }).stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = null,
    )

  val ownVideos: StateFlow<List<VideoPost>> =
    (if (videoRepository != null && uidOrNull != null) {
      videoRepository.observeUserVideos(uidOrNull!!)
    } else {
      flowOf(emptyList())
    }).stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = emptyList(),
    )

  val blockedUsers: StateFlow<List<BlockedAccount>> =
    (if (userRepository != null && uidOrNull != null) {
      userRepository.observeBlockedUsers(uidOrNull!!)
    } else {
      flowOf(emptyList())
    }).stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = emptyList(),
    )

  val deviceSessions: StateFlow<List<DeviceSession>> =
    (if (userRepository != null && uidOrNull != null) {
      userRepository.observeDeviceSessions(uidOrNull!!)
    } else {
      flowOf(emptyList())
    }).stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = emptyList(),
    )

  val securityAlerts: StateFlow<List<VynozaNotification>> =
    (if (notificationRepository != null && uidOrNull != null) {
      notificationRepository.observeNotifications(uidOrNull!!).map { list ->
        list.filter { NotificationType.fromWire(it.type) == NotificationType.SECURITY_ALERT }
      }
    } else {
      flowOf(emptyList())
    }).stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
      initialValue = emptyList(),
    )

  private val _currentInstallationId = MutableStateFlow<String?>(null)
  val currentInstallationId: StateFlow<String?> = _currentInstallationId.asStateFlow()

  private val _liveAccountEmail = MutableStateFlow(authService.currentUserEmail)
  val liveAccountEmail: StateFlow<String?> = _liveAccountEmail.asStateFlow()

  private val _liveAccountPhone = MutableStateFlow(authService.currentUserPhoneNumber)
  val liveAccountPhone: StateFlow<String?> = _liveAccountPhone.asStateFlow()

  private val diskBytesState = MutableStateFlow(DiskUsageBytes())

  val storageSummary: StateFlow<SettingsStorageSummary> =
    combine(
      diskBytesState,
      studioStore.observeDrafts(),
      studioStore.observeRecentlyPlayed(),
    ) { disk, drafts, recent ->
      SettingsStorageSummary(
        cacheBytes = disk.cacheBytes,
        videoCacheBytes = disk.videoCacheBytes,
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

  private val _isAccountActionBusy = MutableStateFlow(false)
  val isAccountActionBusy: StateFlow<Boolean> = _isAccountActionBusy.asStateFlow()

  private val _accountActionMessage = MutableStateFlow<String?>(null)
  val accountActionMessage: StateFlow<String?> = _accountActionMessage.asStateFlow()

  private val _accountActionIsError = MutableStateFlow(false)
  val accountActionIsError: StateFlow<Boolean> = _accountActionIsError.asStateFlow()

  private val _isPostActionBusy = MutableStateFlow(false)
  val isPostActionBusy: StateFlow<Boolean> = _isPostActionBusy.asStateFlow()

  private val _postActionMessage = MutableStateFlow<String?>(null)
  val postActionMessage: StateFlow<String?> = _postActionMessage.asStateFlow()

  private val _postActionIsError = MutableStateFlow(false)
  val postActionIsError: StateFlow<Boolean> = _postActionIsError.asStateFlow()

  private val _isPrivacyBusy = MutableStateFlow(false)
  val isPrivacyBusy: StateFlow<Boolean> = _isPrivacyBusy.asStateFlow()

  private val _privacyActionMessage = MutableStateFlow<String?>(null)
  val privacyActionMessage: StateFlow<String?> = _privacyActionMessage.asStateFlow()

  private val _isDeviceBusy = MutableStateFlow(false)
  val isDeviceBusy: StateFlow<Boolean> = _isDeviceBusy.asStateFlow()

  private val _deviceActionMessage = MutableStateFlow<String?>(null)
  val deviceActionMessage: StateFlow<String?> = _deviceActionMessage.asStateFlow()

  private val _phoneVerificationState = MutableStateFlow(PhoneVerificationUiState())
  val phoneVerificationState: StateFlow<PhoneVerificationUiState> = _phoneVerificationState.asStateFlow()

  private val _isClearingCache = MutableStateFlow(false)
  val isClearingCache: StateFlow<Boolean> = _isClearingCache.asStateFlow()

  private val _storageActionMessage = MutableStateFlow<String?>(null)
  val storageActionMessage: StateFlow<String?> = _storageActionMessage.asStateFlow()

  private val _isLibraryAdmin = MutableStateFlow(false)
  val isLibraryAdmin: StateFlow<Boolean> = _isLibraryAdmin.asStateFlow()

  private val _isInterestsBusy = MutableStateFlow(false)
  val isInterestsBusy: StateFlow<Boolean> = _isInterestsBusy.asStateFlow()

  private val _interestsErrorMessage = MutableStateFlow<String?>(null)
  val interestsErrorMessage: StateFlow<String?> = _interestsErrorMessage.asStateFlow()

  private var adminStatusJob: Job? = null
  private var adminTapCount: Int = 0
  private var lastAdminTapAtMs: Long = Long.MIN_VALUE
  private var adminTapResetJob: Job? = null

  init {
    viewModelScope.launch {
      _currentInstallationId.value = runCatching { preferencesSource.getOrCreateInstallationId() }.getOrNull()
    }
    if (adminMusicRepository != null && uidOrNull != null) {
      refreshLibraryAdminStatus()
      val syncSource = pushSyncSource
      if (syncSource != null) {
        viewModelScope.launch {
          syncSource.sessionSyncStatus
            .drop(1)
            .collect { status ->
              runCatching {
                Log.d(
                  "VynozaAdminDiag",
                  "SettingsViewModel sessionSyncStatus: isSyncing=${status.isSyncing} isSynced=${status.isSynced} revision=${status.revision} matchesUid=${status.userId == uidOrNull}",
                )
              }
              if (!status.isSyncing && status.isSynced && status.userId == uidOrNull) {
                refreshLibraryAdminStatus()
              }
            }
        }
      } else {
        runCatching { Log.w("VynozaAdminDiag", "SettingsViewModel: pushSyncSource is null") }
      }
    } else {
      runCatching {
        Log.w(
          "VynozaAdminDiag",
          "SettingsViewModel init skipped admin check: hasRepo=${adminMusicRepository != null} hasUid=${uidOrNull != null}",
        )
      }
    }
  }

  fun refreshLibraryAdminStatus() {
    val repo = adminMusicRepository ?: return
    val uid = uidOrNull ?: return
    adminStatusJob?.cancel()
    adminStatusJob =
      viewModelScope.launch {
        runCatching { Log.d("VynozaAdminDiag", "SettingsViewModel: checking /music/admin/status") }
        repo.checkAdminStatus()
          .onSuccess { status ->
            if (uidOrNull == uid) {
              val isVerifiedOwner =
                status.ownerConfigured &&
                  status.isOwner &&
                  (status.uid.isBlank() || status.uid == uid)
              _isLibraryAdmin.value = isVerifiedOwner
              runCatching {
                Log.d(
                  "VynozaAdminDiag",
                  "SettingsViewModel isLibraryAdmin=$isVerifiedOwner ownerConfigured=${status.ownerConfigured}",
                )
              }
            }
          }
          .onFailure { err ->
            runCatching {
              Log.w(
                "VynozaAdminDiag",
                "SettingsViewModel checkAdminStatus failed: ${err.javaClass.simpleName}: ${err.message}",
              )
            }
          }
      }
  }

  fun onAdminEntranceTap(onOpenAdminLogin: () -> Unit) {
    val nowMs = clockMs()
    val timedOut =
      adminTapCount <= 0 ||
        lastAdminTapAtMs == Long.MIN_VALUE ||
        (nowMs - lastAdminTapAtMs) > ADMIN_ENTRANCE_TIMEOUT_MS
    if (timedOut) {
      adminTapCount = 0
    }
    adminTapCount += 1
    lastAdminTapAtMs = nowMs

    adminTapResetJob?.cancel()
    if (adminTapCount < ADMIN_ENTRANCE_REQUIRED_TAPS) {
      adminTapResetJob =
        viewModelScope.launch {
          delay(ADMIN_ENTRANCE_TIMEOUT_MS)
          adminTapCount = 0
          lastAdminTapAtMs = Long.MIN_VALUE
        }
      return
    }

    adminTapCount = 0
    lastAdminTapAtMs = Long.MIN_VALUE
    runCatching { Log.d("VynozaAdminDiag", "Admin entrance 5-tap completed -> opening Admin Login") }
    onOpenAdminLogin()
  }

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

  fun setVideoDownloadEnabled(enabled: Boolean) {
    viewModelScope.launch {
      preferencesSource.setVideoDownloadEnabled(enabled)
    }
  }

  fun refreshInterestsFromAccount() {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    viewModelScope.launch {
      repo.fetchUserInterests(uid).onSuccess { remote ->
        if (remote != null) {
          preferencesSource.setInterestsStateForUser(
            userId = uid,
            interests = remote.interests,
            completed = remote.onboardingCompleted,
            synced = true,
          )
        }
      }
    }
  }

  fun saveInterests(
    interests: List<String>,
    onSuccess: () -> Unit = {},
  ) {
    if (_isInterestsBusy.value) return
    val sanitized = interests.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(25)
    val uid = uidOrNull
    val repo = userRepository
    _isInterestsBusy.value = true
    _interestsErrorMessage.value = null
    viewModelScope.launch {
      try {
        if (uid != null && repo != null) {
          val remoteResult = repo.saveUserInterests(uid, sanitized, onboardingCompleted = true)
          remoteResult.fold(
            onSuccess = {
              preferencesSource.setInterestsStateForUser(
                userId = uid,
                interests = sanitized,
                completed = true,
                synced = true,
              )
              onSuccess()
            },
            onFailure = { err ->
              _interestsErrorMessage.value =
                err.localizedMessage ?: "Couldn't save your interests to your account. Check your connection and try again."
            },
          )
        } else {
          preferencesSource.setSelectedInterests(sanitized)
          preferencesSource.setOnboardingCompleted(true)
          onSuccess()
        }
      } finally {
        _isInterestsBusy.value = false
      }
    }
  }

  fun clearInterestsError() {
    _interestsErrorMessage.value = null
  }

  fun setVideoCacheLimitMb(
    context: Context,
    limitMb: Int,
  ) {
    val appCtx = context.applicationContext
    val clamped =
      limitMb.coerceIn(
        VynozaPreferencesSource.MIN_VIDEO_CACHE_LIMIT_MB,
        VynozaPreferencesSource.MAX_VIDEO_CACHE_LIMIT_MB,
      )
    viewModelScope.launch {
      preferencesSource.setVideoCacheLimitMb(clamped)
      withContext(Dispatchers.IO) {
        VynozaVideoCache.setCacheLimitMb(appCtx, clamped)
      }
      _storageActionMessage.value = "Offline video cache limit set to $clamped MB."
      refreshStorageSummary(appCtx)
    }
  }

  fun updatePushNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {
    val current = preferences.value
    updateExpandedPushNotificationPreferences(
      pushEnabled = pushEnabled,
      likesEnabled = likesEnabled,
      commentsEnabled = commentsEnabled,
      repliesEnabled = current.repliesNotificationsEnabled,
      followsEnabled = followsEnabled,
      mentionsEnabled = current.mentionsNotificationsEnabled,
      announcementsEnabled = current.announcementsNotificationsEnabled,
    )
  }

  fun updateExpandedPushNotificationPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ) {
    viewModelScope.launch {
      val uid = uidOrNull
      if (pushSyncSource != null && uid != null) {
        pushSyncSource.saveExpandedNotificationPreferences(
          userId = uid,
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          repliesEnabled = repliesEnabled,
          followsEnabled = followsEnabled,
          mentionsEnabled = mentionsEnabled,
          announcementsEnabled = announcementsEnabled,
        )
      } else if (uid != null) {
        preferencesSource.setExpandedNotificationPreferencesForUser(
          userId = uid,
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          repliesEnabled = repliesEnabled,
          followsEnabled = followsEnabled,
          mentionsEnabled = mentionsEnabled,
          announcementsEnabled = announcementsEnabled,
        )
      } else {
        preferencesSource.setExpandedNotificationPreferences(
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          repliesEnabled = repliesEnabled,
          followsEnabled = followsEnabled,
          mentionsEnabled = mentionsEnabled,
          announcementsEnabled = announcementsEnabled,
        )
      }
    }
  }

  fun setMessagesPushNotificationPreference(enabled: Boolean) {
    viewModelScope.launch {
      val uid = uidOrNull
      if (pushSyncSource != null && uid != null) {
        pushSyncSource.saveMessagesNotificationPreference(uid, enabled)
      } else {
        preferencesSource.setMessagesNotificationPreferenceForUser(uid ?: "", enabled)
      }
    }
  }

  fun updatePost(
    videoId: String,
    caption: String,
    visibility: PostVisibility,
    onSuccess: () -> Unit = {},
  ) {
    val uid = uidOrNull ?: return
    val repo = videoRepository ?: return
    if (_isPostActionBusy.value) return
    _isPostActionBusy.value = true
    _postActionMessage.value = null
    _postActionIsError.value = false
    viewModelScope.launch {
      try {
        repo.updateVideoPost(uid, videoId, caption, visibility.wireValue)
          .onSuccess {
            _postActionIsError.value = false
            _postActionMessage.value = "Post updated."
            onSuccess()
          }
          .onFailure { err ->
            _postActionIsError.value = true
            _postActionMessage.value = err.localizedMessage ?: "Failed to update post."
          }
      } finally {
        _isPostActionBusy.value = false
      }
    }
  }

  fun deletePost(
    videoId: String,
    onSuccess: () -> Unit = {},
  ) {
    val uid = uidOrNull ?: return
    val repo = videoRepository ?: return
    if (_isPostActionBusy.value) return
    _isPostActionBusy.value = true
    _postActionMessage.value = null
    _postActionIsError.value = false
    viewModelScope.launch {
      try {
        repo.deleteVideoPostWithCleanup(uid, videoId)
          .onSuccess {
            _postActionIsError.value = false
            _postActionMessage.value = "Post permanently deleted."
            onSuccess()
          }
          .onFailure { err ->
            _postActionIsError.value = true
            _postActionMessage.value = err.localizedMessage ?: "Failed to delete post."
          }
      } finally {
        _isPostActionBusy.value = false
      }
    }
  }

  fun clearPostMessage() {
    _postActionMessage.value = null
    _postActionIsError.value = false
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

  fun requestEmailChangeVerification(
    currentPassword: String,
    newEmail: String,
    onSuccess: () -> Unit = {},
  ) {
    if (_isAccountActionBusy.value) return
    val cleanNewEmail = newEmail.trim()
    if (!EMAIL_REGEX.matches(cleanNewEmail)) {
      _accountActionIsError.value = true
      _accountActionMessage.value = "Please enter a valid email address."
      return
    }
    _isAccountActionBusy.value = true
    _accountActionMessage.value = null
    _accountActionIsError.value = false

    viewModelScope.launch {
      try {
        when (val res = authService.sendVerificationAndUpdateEmail(currentPassword, cleanNewEmail)) {
          AuthOperationResult.Success -> {
            _accountActionIsError.value = false
            _accountActionMessage.value =
              "Verification link sent to $cleanNewEmail. Open the link in your email, then tap Refresh Email Status."
            onSuccess()
          }
          is AuthOperationResult.Error -> {
            _accountActionIsError.value = true
            _accountActionMessage.value = res.message
          }
        }
      } finally {
        _isAccountActionBusy.value = false
      }
    }
  }

  fun refreshAfterEmailVerification() {
    if (_isAccountActionBusy.value) return
    _isAccountActionBusy.value = true
    _accountActionMessage.value = null
    _accountActionIsError.value = false

    viewModelScope.launch {
      try {
        when (val reload = authService.reloadCurrentUser()) {
          AuthOperationResult.Success -> {
            val latest = authService.currentUserEmail?.trim()?.takeIf { it.isNotBlank() }
            if (latest != null) {
              _liveAccountEmail.value = latest
              val uid = uidOrNull
              if (uid != null && userRepository != null) {
                userRepository.syncEmailAfterVerification(uid, latest)
              }
              _accountActionIsError.value = false
              _accountActionMessage.value = "Account email synced: $latest"
            } else {
              _accountActionIsError.value = false
              _accountActionMessage.value = "Account status refreshed."
            }
          }
          is AuthOperationResult.Error -> {
            _accountActionIsError.value = true
            _accountActionMessage.value = reload.message
          }
        }
      } finally {
        _isAccountActionBusy.value = false
      }
    }
  }

  fun changePassword(
    currentPassword: String,
    newPassword: String,
    confirmPassword: String,
    onSuccess: () -> Unit = {},
  ) {
    if (_isAccountActionBusy.value) return
    if (currentPassword.isBlank()) {
      _accountActionIsError.value = true
      _accountActionMessage.value = "Enter your current password to verify your identity."
      return
    }
    if (newPassword.length < 8) {
      _accountActionIsError.value = true
      _accountActionMessage.value = "New password must be at least 8 characters long."
      return
    }
    if (newPassword != confirmPassword) {
      _accountActionIsError.value = true
      _accountActionMessage.value = "New passwords do not match."
      return
    }
    _isAccountActionBusy.value = true
    _accountActionMessage.value = null
    _accountActionIsError.value = false

    viewModelScope.launch {
      try {
        when (val res = authService.changePassword(currentPassword, newPassword)) {
          AuthOperationResult.Success -> {
            _accountActionIsError.value = false
            _accountActionMessage.value = "Password updated successfully."
            onSuccess()
          }
          is AuthOperationResult.Error -> {
            _accountActionIsError.value = true
            _accountActionMessage.value = res.message
          }
        }
      } finally {
        _isAccountActionBusy.value = false
      }
    }
  }

  fun uploadAndSaveAvatar(
    context: Context,
    imageUri: Uri,
    onSuccess: () -> Unit = {},
  ) {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    val storage = mediaStorageService ?: return
    if (_isAccountActionBusy.value) return
    _isAccountActionBusy.value = true
    _accountActionMessage.value = null
    _accountActionIsError.value = false

    viewModelScope.launch {
      try {
        val previousAvatarUrl =
          publicProfile.value?.avatarUrl
            ?: repo.observeCachedProfiles().value[uid]?.avatarUrl
            ?: withTimeoutOrNull(300L) { repo.observePublicProfile(uid).firstOrNull()?.avatarUrl }
        when (val upload = storage.uploadProfileImage(context, imageUri)) {
          is ImageUploadResult.Success -> {
            repo.updateAvatarUrl(uid, upload.secureUrl)
              .onSuccess {
                AccountCacheCleaner.evictImageUrl(context, previousAvatarUrl)
                AccountCacheCleaner.evictImageUrl(context, upload.secureUrl)
                repo.invalidateProfileCache(uid)
                _accountActionIsError.value = false
                _accountActionMessage.value = "Profile picture updated."
                onSuccess()
              }
              .onFailure { err ->
                _accountActionIsError.value = true
                _accountActionMessage.value = err.localizedMessage ?: "Failed to save profile picture."
              }
          }
          is ImageUploadResult.Error -> {
            _accountActionIsError.value = true
            _accountActionMessage.value = upload.message
          }
        }
      } finally {
        _isAccountActionBusy.value = false
      }
    }
  }

  fun removeAvatar(onSuccess: () -> Unit = {}) {
    removeAvatarInternal(context = null, onSuccess = onSuccess)
  }

  fun removeAvatar(context: Context, onSuccess: () -> Unit = {}) {
    removeAvatarInternal(context = context, onSuccess = onSuccess)
  }

  private fun removeAvatarInternal(context: Context?, onSuccess: () -> Unit) {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    if (_isAccountActionBusy.value) return
    _isAccountActionBusy.value = true
    _accountActionMessage.value = null
    _accountActionIsError.value = false

    viewModelScope.launch {
      try {
        val previousAvatarUrl =
          publicProfile.value?.avatarUrl
            ?: repo.observeCachedProfiles().value[uid]?.avatarUrl
            ?: withTimeoutOrNull(300L) { repo.observePublicProfile(uid).firstOrNull()?.avatarUrl }
        repo.updateAvatarUrl(uid, null)
          .onSuccess {
            if (context != null) {
              AccountCacheCleaner.evictImageUrl(context, previousAvatarUrl)
            }
            repo.invalidateProfileCache(uid)
            _accountActionIsError.value = false
            _accountActionMessage.value = "Profile picture removed."
            onSuccess()
          }
          .onFailure { err ->
            _accountActionIsError.value = true
            _accountActionMessage.value = err.localizedMessage ?: "Failed to remove profile picture."
          }
      } finally {
        _isAccountActionBusy.value = false
      }
    }
  }

  fun updateDateOfBirth(
    rawDob: String,
    onSuccess: () -> Unit = {},
  ) {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    if (_isAccountActionBusy.value) return
    val validationError = validateDateOfBirth(rawDob)
    if (validationError != null) {
      _accountActionIsError.value = true
      _accountActionMessage.value = validationError
      return
    }
    val cleanDob = rawDob.trim()
    _isAccountActionBusy.value = true
    _accountActionMessage.value = null
    _accountActionIsError.value = false

    viewModelScope.launch {
      try {
        repo.updateDateOfBirth(uid, cleanDob)
          .onSuccess {
            _accountActionIsError.value = false
            _accountActionMessage.value = "Date of birth updated."
            onSuccess()
          }
          .onFailure { err ->
            _accountActionIsError.value = true
            _accountActionMessage.value = err.localizedMessage ?: "Failed to update date of birth."
          }
      } finally {
        _isAccountActionBusy.value = false
      }
    }
  }

  fun startPhoneVerification(
    activity: Activity?,
    countryCode: String,
    localNumber: String,
  ) {
    if (activity == null) {
      _phoneVerificationState.value =
        PhoneVerificationUiState(
          isError = true,
          statusMessage = "Unable to launch phone verification from this context.",
        )
      return
    }
    val formattedE164 = normalizeE164(countryCode, localNumber)
    if (formattedE164 == null) {
      _phoneVerificationState.value =
        PhoneVerificationUiState(
          isError = true,
          statusMessage = "Enter a valid country code and phone number.",
        )
      return
    }

    _phoneVerificationState.value =
      PhoneVerificationUiState(
        pendingPhoneE164 = formattedE164,
        isSendingCode = true,
        statusMessage = "Sending SMS verification code to $formattedE164...",
      )

    authService.startPhoneNumberVerification(
      activity = activity,
      phoneNumberE164 = formattedE164,
      onCodeSent = { verificationId ->
        _phoneVerificationState.value =
          PhoneVerificationUiState(
            verificationId = verificationId,
            pendingPhoneE164 = formattedE164,
            isSendingCode = false,
            statusMessage = "Enter the 6-digit SMS code sent to $formattedE164.",
          )
      },
      onAutoVerified = { credential ->
        viewModelScope.launch {
          _phoneVerificationState.value =
            _phoneVerificationState.value.copy(isSendingCode = false, isVerifyingCode = true)
          when (val res = authService.updatePhoneWithCredential(credential)) {
            AuthOperationResult.Success -> persistVerifiedPhone(formattedE164)
            is AuthOperationResult.Error -> {
              _phoneVerificationState.value =
                _phoneVerificationState.value.copy(
                  isVerifyingCode = false,
                  isError = true,
                  statusMessage = formatPhoneVerificationError(res.message),
                )
            }
          }
        }
      },
      onVerificationFailed = { errorMsg ->
        _phoneVerificationState.value =
          PhoneVerificationUiState(
            pendingPhoneE164 = formattedE164,
            isSendingCode = false,
            isError = true,
            statusMessage = formatPhoneVerificationError(errorMsg),
          )
      },
    )
  }

  fun submitPhoneOtpCode(smsCode: String) {
    val state = _phoneVerificationState.value
    val verificationId = state.verificationId
    val phoneE164 = state.pendingPhoneE164
    if (verificationId.isNullOrBlank() || phoneE164.isNullOrBlank()) {
      _phoneVerificationState.value =
        state.copy(isError = true, statusMessage = "Request an SMS code first.")
      return
    }
    if (state.isVerifyingCode) return

    _phoneVerificationState.value = state.copy(isVerifyingCode = true, isError = false, statusMessage = null)
    viewModelScope.launch {
      when (val res = authService.verifyAndUpdatePhoneNumber(verificationId, smsCode)) {
        AuthOperationResult.Success -> persistVerifiedPhone(phoneE164)
        is AuthOperationResult.Error -> {
          _phoneVerificationState.value =
            _phoneVerificationState.value.copy(
              isVerifyingCode = false,
              isError = true,
              statusMessage = formatPhoneVerificationError(res.message),
            )
        }
      }
    }
  }

  private suspend fun persistVerifiedPhone(fallbackPhoneE164: String) {
    val resolvedPhone = authService.currentUserPhoneNumber?.takeIf { it.isNotBlank() } ?: fallbackPhoneE164
    _liveAccountPhone.value = resolvedPhone
    val uid = uidOrNull
    if (uid != null && userRepository != null) {
      userRepository.updatePhoneNumberRecord(uid, resolvedPhone)
    }
    _accountActionIsError.value = false
    _accountActionMessage.value = "Phone number verified: $resolvedPhone"
    _phoneVerificationState.value =
      PhoneVerificationUiState(
        pendingPhoneE164 = resolvedPhone,
        isVerifyingCode = false,
        completed = true,
        statusMessage = "Phone number verified and linked: $resolvedPhone",
      )
  }

  fun resetPhoneVerificationState() {
    _phoneVerificationState.value = PhoneVerificationUiState()
  }

  fun clearAccountMessage() {
    _accountActionMessage.value = null
    _accountActionIsError.value = false
  }

  fun setPrivateAccount(privateAccount: Boolean) {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    if (_isPrivacyBusy.value) return
    _isPrivacyBusy.value = true
    _privacyActionMessage.value = null

    viewModelScope.launch {
      try {
        repo.updatePrivateAccount(uid, privateAccount)
          .onSuccess {
            _privacyActionMessage.value =
              if (privateAccount) {
                "Account set to Private. Only followers can see your profile and followers-only posts."
              } else {
                "Account set to Public."
              }
          }
          .onFailure { err ->
            _privacyActionMessage.value = err.localizedMessage ?: "Failed to update privacy setting."
          }
      } finally {
        _isPrivacyBusy.value = false
      }
    }
  }

  fun setShowFollowersList(showFollowersList: Boolean) {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    if (_isPrivacyBusy.value) return
    val currentFollowing = publicProfile.value?.showFollowingList ?: true
    _isPrivacyBusy.value = true
    _privacyActionMessage.value = null

    viewModelScope.launch {
      try {
        repo.updateListPrivacy(
          userId = uid,
          showFollowersList = showFollowersList,
          showFollowingList = currentFollowing,
        )
          .onSuccess {
            _privacyActionMessage.value =
              if (showFollowersList) {
                "Followers list is now visible to others."
              } else {
                "Followers list is now hidden from others."
              }
          }
          .onFailure { err ->
            _privacyActionMessage.value = err.localizedMessage ?: "Failed to update followers list privacy."
          }
      } finally {
        _isPrivacyBusy.value = false
      }
    }
  }

  fun setShowFollowingList(showFollowingList: Boolean) {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    if (_isPrivacyBusy.value) return
    val currentFollowers = publicProfile.value?.showFollowersList ?: true
    _isPrivacyBusy.value = true
    _privacyActionMessage.value = null

    viewModelScope.launch {
      try {
        repo.updateListPrivacy(
          userId = uid,
          showFollowersList = currentFollowers,
          showFollowingList = showFollowingList,
        )
          .onSuccess {
            _privacyActionMessage.value =
              if (showFollowingList) {
                "Following list is now visible to others."
              } else {
                "Following list is now hidden from others."
              }
          }
          .onFailure { err ->
            _privacyActionMessage.value = err.localizedMessage ?: "Failed to update following list privacy."
          }
      } finally {
        _isPrivacyBusy.value = false
      }
    }
  }

  fun setMessagePrivacy(messagePrivacy: MessagePrivacy) {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    if (_isPrivacyBusy.value) return
    _isPrivacyBusy.value = true
    _privacyActionMessage.value = null

    viewModelScope.launch {
      try {
        repo.updateMessagePrivacy(uid, messagePrivacy)
          .onSuccess {
            _privacyActionMessage.value =
              when (messagePrivacy) {
                MessagePrivacy.EVERYONE -> "Anyone can send you message requests."
                MessagePrivacy.FOLLOWING -> "Only people you follow can message you."
                MessagePrivacy.NOBODY -> "New incoming private messages are disabled."
              }
          }
          .onFailure { err ->
            _privacyActionMessage.value = err.localizedMessage ?: "Failed to update message privacy."
          }
      } finally {
        _isPrivacyBusy.value = false
      }
    }
  }

  fun setAllowVideoDownloads(allowed: Boolean) {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    if (_isPrivacyBusy.value) return
    _isPrivacyBusy.value = true
    _privacyActionMessage.value = null

    viewModelScope.launch {
      try {
        repo.updateAllowVideoDownloads(uid, allowed)
          .onSuccess {
            _privacyActionMessage.value =
              if (allowed) {
                "Viewers can now download your permitted videos."
              } else {
                "Video downloads disabled for your creator account."
              }
          }
          .onFailure { err ->
            _privacyActionMessage.value = err.localizedMessage ?: "Failed to update download setting."
          }
      } finally {
        _isPrivacyBusy.value = false
      }
    }
  }

  fun unblockUser(targetUserId: String) {
    val uid = uidOrNull ?: return
    val repo = userRepository ?: return
    if (_isPrivacyBusy.value) return
    _isPrivacyBusy.value = true
    _privacyActionMessage.value = null

    viewModelScope.launch {
      try {
        repo.unblockUser(uid, targetUserId)
          .onSuccess {
            _privacyActionMessage.value = "Account unblocked."
          }
          .onFailure { err ->
            _privacyActionMessage.value = err.localizedMessage ?: "Failed to unblock account."
          }
      } finally {
        _isPrivacyBusy.value = false
      }
    }
  }

  fun clearPrivacyMessage() {
    _privacyActionMessage.value = null
  }

  fun revokeDeviceSession(targetInstallationId: String) {
    val uid = uidOrNull ?: return
    val pushSync = pushSyncSource ?: return
    if (_isDeviceBusy.value) return
    val cleanTargetId = targetInstallationId.trim()
    if (cleanTargetId.isBlank()) return
    if (!_currentInstallationId.value.isNullOrBlank() && cleanTargetId == _currentInstallationId.value) {
      _deviceActionMessage.value = "You cannot revoke the current active device. Use Log out instead."
      return
    }
    _isDeviceBusy.value = true
    _deviceActionMessage.value = null

    viewModelScope.launch {
      try {
        val currentId =
          _currentInstallationId.value
            ?: runCatching { preferencesSource.getOrCreateInstallationId() }.getOrNull()
        _currentInstallationId.value = currentId
        if (!currentId.isNullOrBlank() && cleanTargetId == currentId) {
          _deviceActionMessage.value = "You cannot revoke the current active device. Use Log out instead."
          return@launch
        }
        pushSync.revokeDeviceSession(uid, cleanTargetId)
          .onSuccess {
            _deviceActionMessage.value = "Device session revoked."
          }
          .onFailure { err ->
            _deviceActionMessage.value = err.localizedMessage ?: "Failed to revoke device session."
          }
      } finally {
        _isDeviceBusy.value = false
      }
    }
  }

  fun clearDeviceMessage() {
    _deviceActionMessage.value = null
  }

  fun prepareSwitchAccount(
    email: String?,
    onReadyToSignOut: () -> Unit,
  ) {
    viewModelScope.launch {
      preferencesSource.setPendingPrefillEmail(email?.trim()?.takeIf { it.isNotEmpty() })
      onReadyToSignOut()
    }
  }

  fun removeSavedAccount(uid: String) {
    viewModelScope.launch {
      preferencesSource.removeSavedAccount(uid)
    }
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
            runCatching { VynozaVideoCache.clearAll(appCtx) }
            targets.forEach { dir ->
              if (dir.name == "video_cache") return@forEach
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
    val videoCacheBytes = runCatching { VynozaVideoCache.measureCacheBytes(context) }.getOrDefault(0L)
    val draftsBytes = directorySizeBytes(StudioFilePaths.draftsRootDir(context, uidOrNull))
    return DiskUsageBytes(
      cacheBytes = cacheBytes,
      videoCacheBytes = videoCacheBytes,
      draftsBytes = draftsBytes,
    )
  }

  private fun clearableCacheDirectories(
    context: Context,
    preserveUpdatesCache: Boolean,
  ): List<File> =
    buildList {
      AccountCacheCleaner.TRANSIENT_CACHE_DIRS.forEach { dirName ->
        add(File(context.cacheDir, dirName))
      }
      if (!preserveUpdatesCache) {
        add(File(context.cacheDir, "updates"))
      }
    }.distinctBy { it.absolutePath }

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
    val videoCacheBytes: Long = 0L,
    val draftsBytes: Long = 0L,
    val isRefreshing: Boolean = false,
  )

  companion object {
    private const val STOP_TIMEOUT_MILLIS = 5000L
    internal const val ADMIN_ENTRANCE_REQUIRED_TAPS = 5
    internal const val ADMIN_ENTRANCE_TIMEOUT_MS = 2_000L
    private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    private val DOB_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    fun validateDateOfBirth(rawDob: String): String? {
      val clean = rawDob.trim()
      if (!DOB_REGEX.matches(clean)) {
        return "Use YYYY-MM-DD format (for example, 1999-05-14)."
      }
      val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
      val parsed = runCatching { formatter.parse(clean) }.getOrNull()
        ?: return "Please enter a valid calendar date."
      val now = Calendar.getInstance()
      val dobCal = Calendar.getInstance().apply { time = parsed }
      if (dobCal.after(now)) {
        return "Date of birth cannot be in the future."
      }
      val minAgeLimit = Calendar.getInstance().apply {
        add(Calendar.YEAR, -13)
      }
      if (dobCal.after(minAgeLimit)) {
        return "You must be at least 13 years old to use VYNOZA."
      }
      val oldestLimit = Calendar.getInstance().apply {
        add(Calendar.YEAR, -120)
      }
      if (dobCal.before(oldestLimit)) {
        return "Please enter a realistic date of birth."
      }
      return null
    }

    fun normalizeE164(countryCode: String, localNumber: String): String? {
      val ccDigits = countryCode.filter(Char::isDigit)
      val numDigits = localNumber.filter(Char::isDigit).trimStart('0').ifEmpty {
        localNumber.filter(Char::isDigit)
      }
      if (ccDigits.isEmpty() || ccDigits.length > 4) return null
      val combined = "$ccDigits$numDigits"
      if (combined.length !in 7..15) return null
      return "+$combined"
    }

    fun formatPhoneVerificationError(rawMessage: String): String =
      if (
        rawMessage.contains("BILLING_NOT_ENABLED", ignoreCase = true) ||
        rawMessage.contains("ERROR_BILLING_NOT_ENABLED", ignoreCase = true)
      ) {
        com.vynoza.app.data.service.FirebaseVynozaAuthService.BILLING_NOT_ENABLED_FRIENDLY_MESSAGE
      } else {
        rawMessage
      }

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
