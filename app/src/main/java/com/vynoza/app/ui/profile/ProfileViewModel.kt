package com.vynoza.app.ui.profile

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.preferences.VynozaPreferencesSource
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.ProtectedPlaybackMedia
import com.vynoza.app.ui.components.VideoCommentsDelegate
import com.vynoza.app.ui.components.VideoCommentsUiState
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

enum class ProfileContentTab {
  VIDEOS,
  SAVED,
  REPOSTS,
}

data class ProfileUiData(
  val profile: UserPublicProfile? = null,
  val followersCount: Long = 0L,
  val followingCount: Long = 0L,
  val videos: List<VideoPost> = emptyList(),
  val savedVideos: List<VideoPost> = emptyList(),
  val repostedVideos: List<VideoPost> = emptyList(),
  val likedVideoIds: Set<String> = emptySet(),
  val savedVideoIds: Set<String> = emptySet(),
  val repostedVideoIds: Set<String> = emptySet(),
  val creatorProfiles: Map<String, UserPublicProfile> = emptyMap(),
)

data class EditProfileStatus(
  val isSaving: Boolean = false,
  val errorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileViewModel(
  private val userRepository: VynozaUserSource,
  private val videoRepository: VynozaVideoSource,
  private val currentUserId: String,
  private val preferencesSource: VynozaPreferencesSource? = null,
) : ViewModel() {

  private val _editStatus = MutableStateFlow(EditProfileStatus())
  val editStatus: StateFlow<EditProfileStatus> = _editStatus.asStateFlow()

  private val _selectedTab = MutableStateFlow(ProfileContentTab.VIDEOS)
  val selectedTab: StateFlow<ProfileContentTab> = _selectedTab.asStateFlow()

  private val _likingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val likingVideoIds: StateFlow<Set<String>> = _likingVideoIds.asStateFlow()

  private val _savingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val savingVideoIds: StateFlow<Set<String>> = _savingVideoIds.asStateFlow()

  private val _repostingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val repostingVideoIds: StateFlow<Set<String>> = _repostingVideoIds.asStateFlow()

  private val _publishingStoryVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val publishingStoryVideoIds: StateFlow<Set<String>> = _publishingStoryVideoIds.asStateFlow()

  private val _optimisticRepostOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())

  private val _actionError = MutableStateFlow<String?>(null)
  val actionError: StateFlow<String?> = _actionError.asStateFlow()

  private val extraSavedVideos = MutableStateFlow<Map<String, VideoPost>>(emptyMap())
  private val attemptedExtraLookups = mutableSetOf<String>()
  private val _refreshCounter = MutableStateFlow(0)

  val actorUserId: String
    get() = currentUserId

  @Volatile private var lastRequestedSavedAuthorIds: Set<String> = emptySet()
  @Volatile private var lastSavedAuthorIds: Set<String> = emptySet()

  private val commentsDelegate =
    VideoCommentsDelegate(
      scope = viewModelScope,
      videoRepository = videoRepository,
      currentUserId = currentUserId,
      userRepository = userRepository,
    )
  val commentsState: StateFlow<VideoCommentsUiState> = commentsDelegate.uiState

  val profileState: StateFlow<UiState<ProfileUiData>> =
    _refreshCounter
      .flatMapLatest {
        combine(
          combine(
            userRepository.observePublicProfile(currentUserId),
            userRepository.observeFollowers(currentUserId),
            userRepository.observeFollowing(currentUserId),
            userRepository.observeBlockedUsers(currentUserId),
          ) { profile, followers, following, blocked ->
            listOf(profile, followers, following, blocked.mapTo(mutableSetOf()) { it.blockedUserId }.toSet())
          },
          videoRepository.observeUserVideos(currentUserId),
          videoRepository.observeLikedVideoIds(currentUserId),
          combine(
            videoRepository.observeSavedVideoIds(currentUserId),
            videoRepository.observeRepostedVideoIds(currentUserId),
            _optimisticRepostOverrides,
            extraSavedVideos,
          ) { savedIds, repostedIds, repostOverrides, extras ->
            val effectiveReposts = repostedIds.toMutableSet()
            repostOverrides.forEach { (id, reposted) ->
              if (reposted) effectiveReposts.add(id) else effectiveReposts.remove(id)
            }
            listOf(savedIds, effectiveReposts.toList(), extras)
          },
          userRepository.observeCachedProfiles(),
        ) { profileBundle, videos, likedVideoIds, collectionBundle, cachedProfiles ->
          val profile = profileBundle[0] as UserPublicProfile?
          @Suppress("UNCHECKED_CAST")
          val followers = profileBundle[1] as List<com.vynoza.app.core.model.FollowerEdge>
          @Suppress("UNCHECKED_CAST")
          val following = profileBundle[2] as List<com.vynoza.app.core.model.FollowEdge>
          @Suppress("UNCHECKED_CAST")
          val blockedIds = profileBundle[3] as Set<String>
          @Suppress("UNCHECKED_CAST")
          val savedVideoIds = collectionBundle[0] as List<String>
          @Suppress("UNCHECKED_CAST")
          val repostedVideoIdsList = collectionBundle[1] as List<String>
          @Suppress("UNCHECKED_CAST")
          val extras = collectionBundle[2] as Map<String, VideoPost>

          val knownById = LinkedHashMap<String, VideoPost>()
          videos.forEach { knownById[it.id] = it }
          extras.forEach { (id, post) ->
            if (id !in knownById && post.authorId !in blockedIds) knownById[id] = post
          }

          val missingIds =
            (savedVideoIds + repostedVideoIdsList)
              .distinct()
              .filter { it !in knownById && it !in attemptedExtraLookups }
          if (missingIds.isNotEmpty()) {
            fetchMissingSavedVideos(missingIds)
          }

          val resolvedSavedVideos = savedVideoIds.mapNotNull { knownById[it] }.filterNot { it.authorId in blockedIds }
          val resolvedRepostedVideos =
            repostedVideoIdsList.mapNotNull { knownById[it] }.filterNot { it.authorId in blockedIds }
          val creatorProfilesMap =
            cachedProfiles
              .filterKeys { it !in blockedIds }
              .toMutableMap()
          if (profile != null) {
            creatorProfilesMap[currentUserId] = profile
          }
          val externalAuthorIds =
            (resolvedSavedVideos + resolvedRepostedVideos)
              .asSequence()
              .map { it.authorId.trim() }
              .filter { it.isNotEmpty() && it != currentUserId && it !in blockedIds }
              .toSet()
          lastSavedAuthorIds = externalAuthorIds
          if (externalAuthorIds.isNotEmpty() && externalAuthorIds != lastRequestedSavedAuthorIds) {
            lastRequestedSavedAuthorIds = externalAuthorIds
            viewModelScope.launch {
              userRepository.prefetchPublicProfiles(externalAuthorIds, forceRefresh = false)
            }
          }

          val effectiveFollowersCount = maxOf(profile?.followersCount ?: 0L, followers.size.toLong())
          val effectiveFollowingCount = maxOf(profile?.followingCount ?: 0L, following.size.toLong())
          UiState.Success(
            ProfileUiData(
              profile = profile,
              followersCount = effectiveFollowersCount,
              followingCount = effectiveFollowingCount,
              videos = videos,
              savedVideos = resolvedSavedVideos,
              repostedVideos = resolvedRepostedVideos,
              likedVideoIds = likedVideoIds,
              savedVideoIds = savedVideoIds.toSet(),
              repostedVideoIds = repostedVideoIdsList.toSet(),
              creatorProfiles = creatorProfilesMap.toMap(),
            )
          ) as UiState<ProfileUiData>
        }
          .onStart { emit(UiState.Loading) }
          .catch { error ->
            val firestoreError =
              generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) {
              currentCoroutineContext().ensureActive()
            }
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing profile", rootError)
            emit(UiState.Error(rootError.message ?: "Failed to load profile"))
          }
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading,
      )

  fun refreshStaleAuthorProfiles(forceRefresh: Boolean = false) {
    val targets = lastSavedAuthorIds
    if (targets.isEmpty()) return
    viewModelScope.launch {
      userRepository.prefetchPublicProfiles(targets, forceRefresh = forceRefresh)
    }
  }

  fun retry() {
    _actionError.value = null
    attemptedExtraLookups.clear()
    lastRequestedSavedAuthorIds = emptySet()
    userRepository.invalidateProfileCache()
    _refreshCounter.value += 1
  }

  suspend fun checkUsernameAvailability(
    username: String,
  ): com.vynoza.app.data.repository.UsernameAvailabilityResult {
    return userRepository.checkUsernameAvailability(username, currentUserId).getOrElse {
      com.vynoza.app.data.repository.UsernameAvailabilityResult(
        status = com.vynoza.app.data.repository.UsernameAvailabilityStatus.INVALID_FORMAT,
        normalizedUsername = com.vynoza.app.data.repository.UserRepository.normalizeUsername(username),
        message = "Could not check username",
      )
    }
  }

  fun saveProfile(
    displayName: String,
    username: String,
    bio: String,
    onSuccess: () -> Unit,
  ) {
    viewModelScope.launch {
      _editStatus.value = EditProfileStatus(isSaving = true)
      val result = userRepository.updatePublicProfile(currentUserId, displayName, username, bio)
      result
        .onSuccess {
          _editStatus.value = EditProfileStatus(isSaving = false)
          onSuccess()
        }
        .onFailure { err ->
          _editStatus.value =
            EditProfileStatus(
              isSaving = false,
              errorMessage = err.localizedMessage ?: "Failed to update profile",
            )
        }
    }
  }

  fun toggleLike(
    video: VideoPost,
    currentlyLiked: Boolean,
    currentUsername: String? = null,
  ) {
    val videoId = video.id
    if (videoId.isBlank() || videoId in _likingVideoIds.value) return
    _likingVideoIds.value = _likingVideoIds.value + videoId
    _actionError.value = null

    viewModelScope.launch {
      try {
        videoRepository.toggleVideoLike(
          userId = currentUserId,
          videoId = videoId,
          expectedCurrentlyLiked = currentlyLiked,
          actorUsername = currentUsername,
        ).onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update like right now."
        }
      } finally {
        _likingVideoIds.value = _likingVideoIds.value - videoId
      }
    }
  }

  fun clearActionError() {
    _actionError.value = null
  }

  fun clearEditError() {
    _editStatus.value = _editStatus.value.copy(errorMessage = null)
  }

  fun selectTab(tab: ProfileContentTab) {
    _selectedTab.value = tab
  }

  fun toggleSave(
    video: VideoPost,
    currentlySaved: Boolean,
  ) {
    val videoId = video.id
    if (videoId.isBlank() || videoId in _savingVideoIds.value) return
    _savingVideoIds.value = _savingVideoIds.value + videoId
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
        _savingVideoIds.value = _savingVideoIds.value - videoId
      }
    }
  }

  fun toggleRepost(
    video: VideoPost,
    currentlyReposted: Boolean,
    onCompleted: ((Boolean) -> Unit)? = null,
  ) {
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

  private fun fetchMissingSavedVideos(videoIds: List<String>) {
    attemptedExtraLookups.addAll(videoIds)
    viewModelScope.launch {
      yield()
      val fetched = mutableMapOf<String, VideoPost>()
      for (id in videoIds) {
        videoRepository.getVideoById(id).onSuccess { post ->
          if (post != null) {
            fetched[id] = post
          }
        }
      }
      if (fetched.isNotEmpty()) {
        extraSavedVideos.value = extraSavedVideos.value + fetched
      }
    }
  }

  suspend fun resolveVideoPlaybackMedia(video: VideoPost): ProtectedPlaybackMedia? =
    videoRepository.resolveVideoPlaybackMedia(video, purpose = "playback").getOrNull()

  suspend fun resolveVideoDownloadMedia(video: VideoPost): Result<ProtectedPlaybackMedia> =
    videoRepository.resolveVideoPlaybackMedia(video, purpose = "download")

  fun openComments(videoId: String) = commentsDelegate.openComments(videoId)

  fun closeComments() = commentsDelegate.closeComments()

  fun retryLoadComments() = commentsDelegate.retryLoad()

  fun onCommentDraftChanged(text: String) = commentsDelegate.onDraftChanged(text)

  fun startReplyToComment(comment: VideoComment) = commentsDelegate.startReply(comment)

  fun cancelCommentReply() = commentsDelegate.cancelReply()

  fun submitComment() = commentsDelegate.submitComment()

  fun deleteComment(comment: VideoComment) = commentsDelegate.deleteComment(comment)

  fun clearCommentError() = commentsDelegate.clearActionError()

  private companion object {
    const val TAG = "ProfileVM"
    const val STOP_TIMEOUT_MILLIS = 5000L
  }
}
