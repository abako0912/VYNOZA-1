package com.vynoza.app.ui.profile

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.firestore.FirebaseFirestoreException
import com.vynoza.app.core.model.DirectMessagingContracts
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.preferences.VynozaPreferencesSource
import com.vynoza.app.data.repository.MessagingSource
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.ProtectedPlaybackMedia
import com.vynoza.app.ui.components.VideoCommentsDelegate
import com.vynoza.app.ui.components.VideoCommentsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PublicProfileUiData(
  val profile: UserPublicProfile,
  val followersCount: Long = 0L,
  val videos: List<VideoPost> = emptyList(),
  val publicVideosCount: Long = 0L,
  val isFollowing: Boolean = false,
  val isOwnProfile: Boolean = false,
  val isPrivateRestricted: Boolean = false,
  val isBlocked: Boolean = false,
  val likedVideoIds: Set<String> = emptySet(),
  val savedVideoIds: Set<String> = emptySet(),
  val repostedVideoIds: Set<String> = emptySet(),
  val currentUsername: String? = null,
  val canLoadMore: Boolean = false,
  val isLoadingMore: Boolean = false,
  val currentUserProfile: UserPublicProfile? = null,
  val creatorProfiles: Map<String, UserPublicProfile> = emptyMap(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class PublicProfileViewModel(
  private val userRepository: VynozaUserSource,
  private val videoRepository: VynozaVideoSource,
  val targetUserId: String,
  private val currentUserId: String,
  private val messagingRepository: MessagingSource? = null,
  private val isGuest: Boolean = false,
  private val preferencesSource: VynozaPreferencesSource? = null,
) : ViewModel() {

  private val _videoLimit = MutableStateFlow(PAGE_SIZE)
  private val _isLoadingMore = MutableStateFlow(false)
  private val _refreshCounter = MutableStateFlow(0)

  private val _isFollowInFlight = MutableStateFlow(false)
  val isFollowInFlight: StateFlow<Boolean> = _isFollowInFlight.asStateFlow()

  private val _isBlockInFlight = MutableStateFlow(false)
  val isBlockInFlight: StateFlow<Boolean> = _isBlockInFlight.asStateFlow()

  private val _isOpeningChat = MutableStateFlow(false)
  val isOpeningChat: StateFlow<Boolean> = _isOpeningChat.asStateFlow()

  private val _optimisticFollowOverride = MutableStateFlow<Boolean?>(null)

  private val _likingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val likingVideoIds: StateFlow<Set<String>> = _likingVideoIds.asStateFlow()

  private val _savingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val savingVideoIds: StateFlow<Set<String>> = _savingVideoIds.asStateFlow()

  private val _repostingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val repostingVideoIds: StateFlow<Set<String>> = _repostingVideoIds.asStateFlow()

  private val _publishingStoryVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val publishingStoryVideoIds: StateFlow<Set<String>> = _publishingStoryVideoIds.asStateFlow()

  private val _optimisticSaveOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
  private val _optimisticRepostOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())

  private val _actionError = MutableStateFlow<String?>(null)
  val actionError: StateFlow<String?> = _actionError.asStateFlow()

  val actorUserId: String
    get() = currentUserId

  private val commentsDelegate =
    VideoCommentsDelegate(
      scope = viewModelScope,
      videoRepository = videoRepository,
      currentUserId = currentUserId,
      userRepository = userRepository,
    )
  val commentsState: StateFlow<VideoCommentsUiState> = commentsDelegate.uiState

  private val observedProfile =
    _refreshCounter.flatMapLatest {
      userRepository
        .observePublicProfile(targetUserId)
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          if (firestoreError?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            emit(null)
          } else {
            throw error
          }
        }
    }

  private val myFollowingEdgesFlow =
    if (isGuest) flowOf(emptyList()) else userRepository.observeFollowing(currentUserId)

  private val myBlockedUsersFlow =
    if (isGuest) flowOf(emptyList()) else userRepository.observeBlockedUsers(currentUserId)

  private val myProfileFlow =
    if (isGuest) flowOf(null) else userRepository.observePublicProfile(currentUserId)

  private val myLikedVideoIdsFlow =
    if (isGuest) flowOf(emptySet()) else videoRepository.observeLikedVideoIds(currentUserId)

  private val mySavedVideoIdsFlow =
    if (isGuest) flowOf(emptyList<String>()) else videoRepository.observeSavedVideoIds(currentUserId)

  private val myRepostedVideoIdsFlow =
    if (isGuest) flowOf(emptySet<String>()) else videoRepository.observeRepostedVideoIds(currentUserId)

  private val observedAccessState =
    combine(
      observedProfile,
      myFollowingEdgesFlow,
      myBlockedUsersFlow,
    ) { profile, followingEdges, blockedUsers ->
      val isOwn = !isGuest && targetUserId == currentUserId
      val isBlocked = !isOwn && blockedUsers.any { it.blockedUserId == targetUserId }
      val persistedFollowing = !isBlocked && followingEdges.any { it.targetUserId == targetUserId }
      val isPrivateRestricted =
        profile != null && !isOwn && !isBlocked && profile.privateAccount && !persistedFollowing
      val canReadDetails = profile != null && !isBlocked && !isPrivateRestricted
      Triple(profile, canReadDetails, isOwn || persistedFollowing)
    }.distinctUntilChanged()

  private val paginatedVisibleVideos =
    combine(
      _videoLimit,
      _refreshCounter,
      observedAccessState,
    ) { limit, _, (_, canReadDetails, includeFollowers) ->
      Triple(limit, canReadDetails, includeFollowers)
    }
      .flatMapLatest { (limit, canReadDetails, includeFollowers) ->
        if (!canReadDetails) {
          flowOf(emptyList<VideoPost>() to limit)
        } else {
          videoRepository
            .observeUserVisibleVideos(
              userId = targetUserId,
              includeFollowers = includeFollowers,
              limit = limit,
            )
            .map { videos ->
              _isLoadingMore.value = false
              videos to limit
            }
            .catch { error ->
              val firestoreError =
                generateSequence(error) { it.cause }
                  .filterIsInstance<FirebaseFirestoreException>()
                  .firstOrNull()
              if (firestoreError == null && error is CancellationException) throw error
              if (firestoreError?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                _isLoadingMore.value = false
                emit(emptyList<VideoPost>() to limit)
              } else {
                throw error
              }
            }
        }
      }

  private val observedFollowers =
    observedAccessState.flatMapLatest { (_, canReadDetails, _) ->
      if (!canReadDetails || isGuest) {
        flowOf(emptyList())
      } else {
        userRepository
          .observeFollowers(targetUserId)
          .catch { error ->
            val firestoreError =
              generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            if (firestoreError?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
              emit(emptyList())
            } else {
              throw error
            }
          }
      }
    }

  private val observedProfileAndFollowers =
    combine(
      observedProfile,
      observedFollowers,
    ) { profile, followers ->
      profile to followers
    }

  val publicProfileState: StateFlow<UiState<PublicProfileUiData>> =
    combine(
      combine(
        observedProfileAndFollowers,
        paginatedVisibleVideos,
        _isLoadingMore,
      ) { profileAndFollowers, videosAndLimit, isLoadingMore ->
        Triple(profileAndFollowers, videosAndLimit, isLoadingMore)
      },
      combine(
        myFollowingEdgesFlow,
        _optimisticFollowOverride,
        myProfileFlow,
        myBlockedUsersFlow,
      ) { followingEdges, followOverride, myProfile, blockedUsers ->
        listOf(followingEdges, followOverride, myProfile, blockedUsers)
      },
      combine(
        myLikedVideoIdsFlow,
        mySavedVideoIdsFlow,
        _optimisticSaveOverrides,
        myRepostedVideoIdsFlow,
        _optimisticRepostOverrides,
      ) { likedIds, savedIds, saveOverrides, repostedIds, repostOverrides ->
        val effectiveSaved = savedIds.toMutableSet()
        saveOverrides.forEach { (id, saved) ->
          if (saved) effectiveSaved.add(id) else effectiveSaved.remove(id)
        }
        val effectiveReposts = repostedIds.toMutableSet()
        repostOverrides.forEach { (id, reposted) ->
          if (reposted) effectiveReposts.add(id) else effectiveReposts.remove(id)
        }
        Triple(likedIds, effectiveSaved.toSet(), effectiveReposts.toSet())
      },
      userRepository.observeCachedProfiles(),
    ) { (profileAndFollowers, videosAndLimit, isLoadingMore), socialBundle, (likedIds, savedIds, repostedIds), cachedProfiles ->
      @Suppress("UNCHECKED_CAST")
      val followingEdges = socialBundle[0] as List<com.vynoza.app.core.model.FollowEdge>
      val followOverride = socialBundle[1] as Boolean?
      val myProfile = socialBundle[2] as UserPublicProfile?
      @Suppress("UNCHECKED_CAST")
      val blockedUsers = socialBundle[3] as List<com.vynoza.app.core.model.BlockedAccount>

      val (profile, followers) = profileAndFollowers
      if (profile == null) {
        UiState.Error("This creator profile is unavailable.")
      } else {
        val (videos, activeLimit) = videosAndLimit
        val isOwnProfile = !isGuest && targetUserId == currentUserId
        val blockedIds = blockedUsers.mapTo(mutableSetOf()) { it.blockedUserId }
        val isBlocked = !isOwnProfile && targetUserId in blockedIds
        val persistedFollowing = !isBlocked && followingEdges.any { it.targetUserId == targetUserId }
        val effectiveFollowing = if (isOwnProfile || isBlocked) false else (followOverride ?: persistedFollowing)
        val isPrivateRestricted = !isOwnProfile && !isBlocked && profile.privateAccount && !persistedFollowing
        val visibleVideos = if (isBlocked || isPrivateRestricted) emptyList() else videos
        val canLoadMore = !isBlocked && !isPrivateRestricted && visibleVideos.size.toLong() >= activeLimit && activeLimit < MAX_VIDEO_LIMIT
        val publicVideosCount =
          if (!canLoadMore) {
            visibleVideos.size.toLong()
          } else {
            profile.videosCount.coerceAtLeast(visibleVideos.size.toLong())
          }
        val effectiveFollowersCount = maxOf(profile.followersCount, followers.size.toLong())
        val creatorProfilesMap =
          cachedProfiles
            .filterKeys { it !in blockedIds }
            .toMutableMap()
        if (myProfile != null) {
          creatorProfilesMap[currentUserId] = myProfile
        }
        if (!isBlocked) {
          creatorProfilesMap[profile.userId] = profile
        }

        UiState.Success(
          PublicProfileUiData(
            profile = profile,
            followersCount = effectiveFollowersCount,
            videos = visibleVideos,
            publicVideosCount = publicVideosCount,
            isFollowing = effectiveFollowing,
            isOwnProfile = isOwnProfile,
            isPrivateRestricted = isPrivateRestricted,
            isBlocked = isBlocked,
            likedVideoIds = likedIds,
            savedVideoIds = savedIds,
            repostedVideoIds = repostedIds,
            currentUsername = myProfile?.username,
            canLoadMore = canLoadMore,
            isLoadingMore = isLoadingMore,
            currentUserProfile = myProfile,
            creatorProfiles = creatorProfilesMap.toMap(),
          )
        )
      }
    }
      .catch { error ->
        val firestoreError =
          generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing public profile $targetUserId", rootError)
        emit(UiState.Error(rootError.message ?: "Failed to load creator profile."))
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading,
      )

  fun retry() {
    _actionError.value = null
    userRepository.invalidateProfileCache(targetUserId)
    _refreshCounter.value += 1
  }

  fun loadMoreVideos() {
    val currentData = (publicProfileState.value as? UiState.Success)?.data ?: return
    if (!currentData.canLoadMore || _isLoadingMore.value) return
    val nextLimit = (_videoLimit.value + PAGE_SIZE).coerceAtMost(MAX_VIDEO_LIMIT)
    if (nextLimit <= _videoLimit.value) return
    _isLoadingMore.value = true
    _videoLimit.value = nextLimit
  }

  fun toggleFollow() {
    if (isGuest) return
    val currentData = (publicProfileState.value as? UiState.Success)?.data ?: return
    if (currentData.isOwnProfile || _isFollowInFlight.value) return
    val currentlyFollowing = currentData.isFollowing
    val desiredFollowing = !currentlyFollowing

    _isFollowInFlight.value = true
    _optimisticFollowOverride.value = desiredFollowing
    _actionError.value = null

    viewModelScope.launch {
      try {
        val result =
          if (currentlyFollowing) {
            userRepository.unfollowCreator(
              currentUserId = currentUserId,
              targetUserId = currentData.profile.userId,
            )
          } else {
            val resolvedActorUsername =
              currentData.currentUsername
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.length in 3..30 }
                ?: UserRepository.deriveValidUsername(null, currentUserId)
            userRepository.followCreator(
              currentUserId = currentUserId,
              currentUsername = resolvedActorUsername,
              target = currentData.profile,
            )
          }
        result.onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update follow status right now."
        }
      } finally {
        _optimisticFollowOverride.value = null
        _isFollowInFlight.value = false
      }
    }
  }

  fun toggleLike(
    video: VideoPost,
    currentlyLiked: Boolean,
  ) {
    if (isGuest) return
    val videoId = video.id
    if (videoId.isBlank() || videoId in _likingVideoIds.value) return
    val actorUsername = (publicProfileState.value as? UiState.Success)?.data?.currentUsername
    _likingVideoIds.value = _likingVideoIds.value + videoId
    _actionError.value = null

    viewModelScope.launch {
      try {
        videoRepository.toggleVideoLike(
          userId = currentUserId,
          videoId = videoId,
          expectedCurrentlyLiked = currentlyLiked,
          actorUsername = actorUsername,
        ).onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update like right now."
        }
      } finally {
        _likingVideoIds.value = _likingVideoIds.value - videoId
      }
    }
  }

  fun toggleSave(
    video: VideoPost,
    currentlySaved: Boolean,
  ) {
    if (isGuest) return
    val videoId = video.id
    if (videoId.isBlank() || videoId in _savingVideoIds.value) return
    val desiredSaved = !currentlySaved
    _savingVideoIds.value = _savingVideoIds.value + videoId
    _optimisticSaveOverrides.value = _optimisticSaveOverrides.value + (videoId to desiredSaved)
    _actionError.value = null

    viewModelScope.launch {
      try {
        videoRepository.toggleVideoSave(
          userId = currentUserId,
          videoId = videoId,
          expectedCurrentlySaved = currentlySaved,
        ).onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update saved videos right now."
        }
      } finally {
        _optimisticSaveOverrides.value = _optimisticSaveOverrides.value - videoId
        _savingVideoIds.value = _savingVideoIds.value - videoId
      }
    }
  }

  fun blockTargetUser() {
    if (isGuest) return
    val currentData = (publicProfileState.value as? UiState.Success)?.data ?: return
    if (currentData.isOwnProfile || _isBlockInFlight.value) return
    _isBlockInFlight.value = true
    _actionError.value = null
    viewModelScope.launch {
      try {
        userRepository.blockUser(currentUserId = currentUserId, target = currentData.profile)
          .onFailure { err ->
            _actionError.value = err.localizedMessage ?: "Unable to block user right now."
          }
      } finally {
        _isBlockInFlight.value = false
      }
    }
  }

  fun unblockTargetUser() {
    if (isGuest) return
    val currentData = (publicProfileState.value as? UiState.Success)?.data ?: return
    if (currentData.isOwnProfile || _isBlockInFlight.value) return
    _isBlockInFlight.value = true
    _actionError.value = null
    viewModelScope.launch {
      try {
        userRepository.unblockUser(currentUserId = currentUserId, targetUserId = currentData.profile.userId)
          .onFailure { err ->
            _actionError.value = err.localizedMessage ?: "Unable to unblock user right now."
          }
      } finally {
        _isBlockInFlight.value = false
      }
    }
  }

  fun clearActionError() {
    _actionError.value = null
  }

  fun showActionError(message: String) {
    _actionError.value = message
  }

  fun openDirectChat(onOpened: (conversationId: String, peerUserId: String) -> Unit) {
    if (isGuest) return
    val currentData = (publicProfileState.value as? UiState.Success)?.data ?: return
    if (currentData.isOwnProfile || currentData.isBlocked || _isOpeningChat.value) return
    val resolvedTargetId = currentData.profile.userId.ifBlank { targetUserId }.trim()
    if (resolvedTargetId.isBlank() || resolvedTargetId == currentUserId) return
    val repo = messagingRepository
    if (repo == null) {
      onOpened(
        DirectMessagingContracts.canonicalConversationId(currentUserId, resolvedTargetId),
        resolvedTargetId,
      )
      return
    }
    _isOpeningChat.value = true
    _actionError.value = null
    viewModelScope.launch {
      try {
        repo.openConversation(currentUserId, resolvedTargetId)
          .onSuccess { outcome ->
            onOpened(outcome.conversation.resolvedId(), resolvedTargetId)
          }
          .onFailure { err ->
            _actionError.value = err.localizedMessage ?: "Unable to start private conversation."
          }
      } finally {
        _isOpeningChat.value = false
      }
    }
  }

  fun toggleRepost(
    video: VideoPost,
    currentlyReposted: Boolean,
    onCompleted: ((Boolean) -> Unit)? = null,
  ) {
    if (isGuest) return
    val videoId = video.id
    if (videoId.isBlank() || videoId in _repostingVideoIds.value) return
    val desiredReposted = !currentlyReposted
    _repostingVideoIds.value = _repostingVideoIds.value + videoId
    _optimisticRepostOverrides.value = _optimisticRepostOverrides.value + (videoId to desiredReposted)
    _actionError.value = null

    viewModelScope.launch {
      try {
        videoRepository.toggleVideoRepost(
          userId = currentUserId,
          video = video,
          expectedCurrentlyReposted = currentlyReposted,
        ).onSuccess {
          onCompleted?.invoke(desiredReposted)
        }.onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update repost right now."
        }
      } finally {
        _optimisticRepostOverrides.value = _optimisticRepostOverrides.value - videoId
        _repostingVideoIds.value = _repostingVideoIds.value - videoId
      }
    }
  }

  fun addToStory(
    video: VideoPost,
    onSuccess: () -> Unit = {},
  ) {
    if (isGuest) return
    val videoId = video.id
    if (videoId.isBlank() || videoId in _publishingStoryVideoIds.value) return
    _publishingStoryVideoIds.value = _publishingStoryVideoIds.value + videoId
    _actionError.value = null

    viewModelScope.launch {
      try {
        videoRepository.publishVideoStory(
          userId = currentUserId,
          video = video,
        ).onSuccess {
          onSuccess()
        }.onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to add this video to your Story."
        }
      } finally {
        _publishingStoryVideoIds.value = _publishingStoryVideoIds.value - videoId
      }
    }
  }

  fun markNotInterested(videoId: String) {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return
    viewModelScope.launch {
      preferencesSource?.markVideoNotInterested(cleanId)
    }
  }

  suspend fun resolveVideoPlaybackMedia(video: VideoPost): ProtectedPlaybackMedia? =
    videoRepository.resolveVideoPlaybackMedia(video, purpose = "playback").getOrNull()

  suspend fun resolveVideoDownloadMedia(video: VideoPost): Result<ProtectedPlaybackMedia> =
    videoRepository.resolveVideoPlaybackMedia(video, purpose = "download")

  fun openComments(videoId: String) {
    if (isGuest) return
    commentsDelegate.openComments(videoId)
  }

  fun closeComments() = commentsDelegate.closeComments()

  fun retryLoadComments() = commentsDelegate.retryLoad()

  fun onCommentDraftChanged(text: String) = commentsDelegate.onDraftChanged(text)

  fun startReplyToComment(comment: VideoComment) = commentsDelegate.startReply(comment)

  fun cancelCommentReply() = commentsDelegate.cancelReply()

  fun submitComment() {
    if (isGuest) return
    commentsDelegate.submitComment()
  }

  fun deleteComment(comment: VideoComment) {
    if (isGuest) return
    commentsDelegate.deleteComment(comment)
  }

  fun clearCommentError() = commentsDelegate.clearActionError()

  companion object {
    const val PAGE_SIZE = 24L
    const val MAX_VIDEO_LIMIT = 120L
    private const val TAG = "PublicProfileVM"
    private const val STOP_TIMEOUT_MILLIS = 5000L
  }
}
