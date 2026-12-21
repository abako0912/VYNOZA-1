package com.vynoza.app.ui.discover

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.ProtectedPlaybackMedia
import com.vynoza.app.push.VynozaPushSyncSource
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class DiscoverFilter {
  ALL,
  CREATORS,
  VIDEOS,
}

data class DiscoverData(
  val creators: List<UserPublicProfile> = emptyList(),
  val videos: List<VideoPost> = emptyList(),
  val followedUserIds: Set<String> = emptySet(),
  val likedVideoIds: Set<String> = emptySet(),
  val savedVideoIds: Set<String> = emptySet(),
  val currentUsername: String = "vynoza_user",
  val currentUserProfile: UserPublicProfile? = null,
  val creatorProfiles: Map<String, UserPublicProfile> = emptyMap(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverViewModel(
  private val userRepository: VynozaUserSource,
  private val videoRepository: VynozaVideoSource,
  private val currentUserId: String,
  private val pushSyncSource: VynozaPushSyncSource? = null,
  private val isGuest: Boolean = false,
) : ViewModel() {

  private val _refreshCounter = MutableStateFlow(0)

  private val _searchQuery = MutableStateFlow("")
  val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

  private val _filter = MutableStateFlow(DiscoverFilter.ALL)
  val filter: StateFlow<DiscoverFilter> = _filter.asStateFlow()

  private val _actionError = MutableStateFlow<String?>(null)
  val actionError: StateFlow<String?> = _actionError.asStateFlow()

  private val _likingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val likingVideoIds: StateFlow<Set<String>> = _likingVideoIds.asStateFlow()

  private val _savingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val savingVideoIds: StateFlow<Set<String>> = _savingVideoIds.asStateFlow()

  private val _followingUserIds = MutableStateFlow<Set<String>>(emptySet())
  val followingUserIds: StateFlow<Set<String>> = _followingUserIds.asStateFlow()

  private val _optimisticFollowOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())

  val actorUserId: String
    get() = currentUserId

  @Volatile private var lastRequestedAuthorIds: Set<String> = emptySet()
  @Volatile private var lastVisibleAuthorIds: Set<String> = emptySet()

  private val commentsDelegate =
    VideoCommentsDelegate(
      scope = viewModelScope,
      videoRepository = videoRepository,
      currentUserId = currentUserId,
      userRepository = userRepository,
    )
  val commentsState: StateFlow<VideoCommentsUiState> = commentsDelegate.uiState

  private val followingEdgesFlow =
    if (isGuest) flowOf(emptyList()) else userRepository.observeFollowing(currentUserId)

  private val blockedUsersFlow =
    if (isGuest) flowOf(emptyList()) else userRepository.observeBlockedUsers(currentUserId)

  private val myProfileFlow =
    if (isGuest) flowOf(null) else userRepository.observePublicProfile(currentUserId)

  private val likedVideoIdsFlow =
    if (isGuest) flowOf(emptySet()) else videoRepository.observeLikedVideoIds(currentUserId)

  private val savedVideoIdsFlow =
    if (isGuest) flowOf(emptyList<String>()) else videoRepository.observeSavedVideoIds(currentUserId)

  val discoverState: StateFlow<UiState<DiscoverData>> =
    _refreshCounter
      .flatMapLatest {
        combine(
          combine(
            userRepository.observeDiscoverCreators(),
            userRepository.observeCachedProfiles(),
          ) { creators, cachedProfiles ->
            creators to cachedProfiles
          },
          videoRepository.observePublicFeed(),
          combine(
            followingEdgesFlow,
            _optimisticFollowOverrides,
            blockedUsersFlow,
          ) { followingEdges, followOverrides, blockedUsers ->
            val effectiveFollowed = followingEdges.mapTo(mutableSetOf()) { it.targetUserId }
            followOverrides.forEach { (id, followed) ->
              if (followed) effectiveFollowed.add(id) else effectiveFollowed.remove(id)
            }
            effectiveFollowed.toSet() to blockedUsers.mapTo(mutableSetOf()) { it.blockedUserId }.toSet()
          },
          myProfileFlow,
          combine(
            likedVideoIdsFlow,
            savedVideoIdsFlow,
            _searchQuery,
            _filter,
          ) { likedIds, savedIds, q, f ->
            listOf(likedIds, savedIds.toSet(), q, f)
          },
        ) { (creators, cachedProfiles), videos, (effectiveFollowedIds, blockedIds), myProfile, combinedExtras ->
          @Suppress("UNCHECKED_CAST")
          val likedVideoIds = combinedExtras[0] as Set<String>
          @Suppress("UNCHECKED_CAST")
          val savedVideoIds = combinedExtras[1] as Set<String>
          val query = combinedExtras[2] as String
          val activeFilter = combinedExtras[3] as DiscoverFilter
          val normalizedQuery = query.trim().lowercase()
          val overlaidCreators = creators.map { creator -> cachedProfiles[creator.userId] ?: creator }
          val filteredCreators =
            if (activeFilter == DiscoverFilter.VIDEOS) {
              emptyList()
            } else {
              overlaidCreators
                .filter { it.userId != currentUserId && it.userId !in blockedIds }
                .filter { creator ->
                  normalizedQuery.isEmpty() ||
                    creator.username.lowercase().contains(normalizedQuery) ||
                    creator.displayName.lowercase().contains(normalizedQuery) ||
                    creator.bio.lowercase().contains(normalizedQuery)
                }
            }

          val filteredVideos =
            if (activeFilter == DiscoverFilter.CREATORS) {
              emptyList()
            } else {
              videos
                .filterNot { it.authorId in blockedIds }
                .filter { video ->
                  normalizedQuery.isEmpty() ||
                    video.caption.lowercase().contains(normalizedQuery) ||
                    video.authorUsername.lowercase().contains(normalizedQuery)
                }
            }

          val creatorProfilesMap =
            overlaidCreators
              .filterNot { it.userId in blockedIds }
              .associateBy { it.userId }
              .toMutableMap()
          cachedProfiles.forEach { (uid, profile) ->
            if (uid !in blockedIds) {
              creatorProfilesMap[uid] = profile
            }
          }
          if (myProfile != null) {
            creatorProfilesMap[currentUserId] = myProfile
          }

          val visibleAuthorIds =
            filteredVideos
              .asSequence()
              .map { it.authorId.trim() }
              .filter { it.isNotEmpty() && it != currentUserId && it !in blockedIds }
              .toSet()
          lastVisibleAuthorIds = visibleAuthorIds
          if (visibleAuthorIds.isNotEmpty() && visibleAuthorIds != lastRequestedAuthorIds) {
            lastRequestedAuthorIds = visibleAuthorIds
            viewModelScope.launch {
              userRepository.prefetchPublicProfiles(visibleAuthorIds, forceRefresh = false)
            }
          }

          UiState.Success(
            DiscoverData(
              creators = filteredCreators,
              videos = filteredVideos,
              followedUserIds = effectiveFollowedIds,
              likedVideoIds = likedVideoIds,
              savedVideoIds = savedVideoIds,
              currentUsername = myProfile?.username ?: "vynoza_user",
              currentUserProfile = myProfile,
              creatorProfiles = creatorProfilesMap.toMap(),
            )
          ) as UiState<DiscoverData>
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
            Log.w(TAG, "Error observing discover data", rootError)
            emit(UiState.Error(rootError.message ?: "Failed to load Discover"))
          }
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading,
      )

  fun refreshStaleAuthorProfiles(forceRefresh: Boolean = false) {
    val targets = lastVisibleAuthorIds
    if (targets.isEmpty()) return
    viewModelScope.launch {
      userRepository.prefetchPublicProfiles(targets, forceRefresh = forceRefresh)
    }
  }

  fun retry() {
    _actionError.value = null
    lastRequestedAuthorIds = emptySet()
    userRepository.invalidateProfileCache()
    if (!isGuest) {
      viewModelScope.launch {
        pushSyncSource?.syncSessionAndCheckValid(currentUserId)
      }
    }
    _refreshCounter.value += 1
  }

  fun updateQuery(query: String) {
    _searchQuery.value = query
  }

  fun selectFilter(filter: DiscoverFilter) {
    _filter.value = filter
  }

  fun clearActionError() {
    _actionError.value = null
  }

  fun toggleFollow(target: UserPublicProfile, currentlyFollowing: Boolean, currentUsername: String) {
    if (isGuest) return
    val targetUserId = target.userId
    if (targetUserId.isBlank() || targetUserId == currentUserId || targetUserId in _followingUserIds.value) {
      return
    }
    val desiredFollowing = !currentlyFollowing
    _followingUserIds.value = _followingUserIds.value + targetUserId
    _optimisticFollowOverrides.value = _optimisticFollowOverrides.value + (targetUserId to desiredFollowing)
    _actionError.value = null

    viewModelScope.launch {
      try {
        val result =
          if (currentlyFollowing) {
            userRepository.unfollowCreator(currentUserId, targetUserId)
          } else {
            userRepository.followCreator(currentUserId, currentUsername, target)
          }
        result.onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update follow status"
        }
      } finally {
        _optimisticFollowOverrides.value = _optimisticFollowOverrides.value - targetUserId
        _followingUserIds.value = _followingUserIds.value - targetUserId
      }
    }
  }

  fun toggleLike(
    video: VideoPost,
    currentlyLiked: Boolean,
    currentUsername: String? = null,
  ) {
    if (isGuest) return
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

  fun toggleSave(
    video: VideoPost,
    currentlySaved: Boolean,
  ) {
    if (isGuest) return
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
          _actionError.value = err.localizedMessage ?: "Unable to update saved video."
        }
      } finally {
        _savingVideoIds.value = _savingVideoIds.value - videoId
      }
    }
  }

  suspend fun resolveVideoPlaybackMedia(video: VideoPost): ProtectedPlaybackMedia? =
    videoRepository.resolveVideoPlaybackMedia(video).getOrNull()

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

  private companion object {
    const val TAG = "DiscoverVM"
    const val STOP_TIMEOUT_MILLIS = 5000L
  }
}
