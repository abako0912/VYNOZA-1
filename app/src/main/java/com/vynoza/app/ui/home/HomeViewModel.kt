package com.vynoza.app.ui.home

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.repository.UserRepository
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class HomeFeedTab {
  FOR_YOU,
  FOLLOWING,
}

data class HomeFeedData(
  val videos: List<VideoPost> = emptyList(),
  val likedVideoIds: Set<String> = emptySet(),
  val savedVideoIds: Set<String> = emptySet(),
  val followedUserIds: Set<String> = emptySet(),
  val creatorProfiles: Map<String, UserPublicProfile> = emptyMap(),
  val currentUsername: String? = null,
  val currentUserProfile: UserPublicProfile? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
  private val videoRepository: VynozaVideoSource,
  private val userRepository: VynozaUserSource,
  private val currentUserId: String,
  private val pushSyncSource: VynozaPushSyncSource? = null,
) : ViewModel() {

  private val _selectedTab = MutableStateFlow(HomeFeedTab.FOR_YOU)
  val selectedTab: StateFlow<HomeFeedTab> = _selectedTab.asStateFlow()

  private val _refreshCounter = MutableStateFlow(0)

  private val _likingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val likingVideoIds: StateFlow<Set<String>> = _likingVideoIds.asStateFlow()

  private val _savingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val savingVideoIds: StateFlow<Set<String>> = _savingVideoIds.asStateFlow()

  private val _followingUserIds = MutableStateFlow<Set<String>>(emptySet())
  val followingUserIds: StateFlow<Set<String>> = _followingUserIds.asStateFlow()

  private val _optimisticFollowOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
  private val _optimisticSaveOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
  private val _deepLinkedPinnedVideo = MutableStateFlow<VideoPost?>(null)

  private val _actionError = MutableStateFlow<String?>(null)
  val actionError: StateFlow<String?> = _actionError.asStateFlow()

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

  private val followedExclusiveVideos: Flow<List<VideoPost>> =
    combine(_selectedTab, userRepository.observeFollowing(currentUserId)) { tab, edges ->
      tab to edges.mapTo(mutableSetOf()) { it.targetUserId }.toSet()
    }
      .distinctUntilChanged()
      .flatMapLatest { (tab, followedIds) ->
        flow {
          if (tab == HomeFeedTab.FOLLOWING && followedIds.isNotEmpty()) {
            emit(videoRepository.fetchFollowedUsersExclusivePosts(followedIds))
          } else {
            emit(emptyList())
          }
        }
      }

  val feedState: StateFlow<UiState<HomeFeedData>> =
    _refreshCounter
      .flatMapLatest {
        combine(
          combine(
            videoRepository.observePublicFeed(),
            followedExclusiveVideos,
            videoRepository.observeLikedVideoIds(currentUserId),
            videoRepository.observeSavedVideoIds(currentUserId),
            _optimisticSaveOverrides,
          ) { videos, exclusiveVideos, likedVideoIds, savedVideoIds, saveOverrides ->
            val effectiveSaved = savedVideoIds.toMutableSet()
            saveOverrides.forEach { (id, saved) ->
              if (saved) effectiveSaved.add(id) else effectiveSaved.remove(id)
            }
            listOf(videos, exclusiveVideos, likedVideoIds, effectiveSaved.toSet())
          },
          combine(
            userRepository.observeFollowing(currentUserId),
            _optimisticFollowOverrides,
            userRepository.observeBlockedUsers(currentUserId),
          ) { followingEdges, followOverrides, blockedUsers ->
            val effectiveFollowed = followingEdges.mapTo(mutableSetOf()) { it.targetUserId }
            followOverrides.forEach { (id, followed) ->
              if (followed) effectiveFollowed.add(id) else effectiveFollowed.remove(id)
            }
            val blockedIds = blockedUsers.mapTo(mutableSetOf()) { it.blockedUserId }.toSet()
            effectiveFollowed.toSet() to blockedIds
          },
          userRepository.observePublicProfile(currentUserId),
          combine(
            userRepository.observeDiscoverCreators(),
            userRepository.observeCachedProfiles(),
          ) { creators, cachedProfiles ->
            creators to cachedProfiles
          },
          combine(_selectedTab, _deepLinkedPinnedVideo) { tab, pinned -> tab to pinned },
        ) { mediaBundle, (followedIds, blockedIds), myProfile, (creators, cachedProfiles), (tab, pinnedVideo) ->
          @Suppress("UNCHECKED_CAST")
          val videos = mediaBundle[0] as List<VideoPost>
          @Suppress("UNCHECKED_CAST")
          val exclusiveVideos = mediaBundle[1] as List<VideoPost>
          @Suppress("UNCHECKED_CAST")
          val likedVideoIds = mediaBundle[2] as Set<String>
          @Suppress("UNCHECKED_CAST")
          val savedVideoIds = mediaBundle[3] as Set<String>

          val visiblePublic =
            (if (pinnedVideo != null && videos.none { it.id == pinnedVideo.id }) {
              listOf(pinnedVideo) + videos
            } else {
              videos
            }).filterNot { it.authorId in blockedIds }

          val filtered =
            when (tab) {
              HomeFeedTab.FOR_YOU -> visiblePublic
              HomeFeedTab.FOLLOWING ->
                (visiblePublic + exclusiveVideos)
                  .distinctBy { it.id }
                  .filter { (it.authorId in followedIds || it.id == pinnedVideo?.id) && it.authorId !in blockedIds }
                  .sortedByDescending { it.createdAt?.seconds ?: 0L }
            }
          val creatorProfilesMap =
            creators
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
            filtered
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
            HomeFeedData(
              videos = filtered,
              likedVideoIds = likedVideoIds,
              savedVideoIds = savedVideoIds,
              followedUserIds = followedIds,
              creatorProfiles = creatorProfilesMap.toMap(),
              currentUsername = myProfile?.username,
              currentUserProfile = myProfile,
            )
          ) as UiState<HomeFeedData>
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
            Log.w(TAG, "Error observing home feed", rootError)
            emit(UiState.Error(rootError.message ?: "Failed to load feed"))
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
    viewModelScope.launch {
      pushSyncSource?.syncSessionAndCheckValid(currentUserId)
    }
    _refreshCounter.value += 1
  }

  fun selectTab(tab: HomeFeedTab) {
    _selectedTab.value = tab
  }

  fun clearActionError() {
    _actionError.value = null
  }

  fun showActionError(message: String) {
    _actionError.value = message
  }

  fun toggleLike(
    video: VideoPost,
    currentlyLiked: Boolean,
    actorUsername: String? = null,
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
          actorUsername = actorUsername,
        ).onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update like right now."
        }
      } finally {
        _likingVideoIds.value = _likingVideoIds.value - videoId
      }
    }
  }

  fun toggleFollowCreator(
    video: VideoPost,
    currentlyFollowing: Boolean,
    creatorProfile: UserPublicProfile? = null,
    actorUsername: String? = null,
  ) {
    val targetUserId = video.authorId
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
            userRepository.unfollowCreator(currentUserId = currentUserId, targetUserId = targetUserId)
          } else {
            val resolvedActorUsername =
              actorUsername
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.length in 3..30 }
                ?: UserRepository.deriveValidUsername(null, currentUserId)
            val target =
              creatorProfile
                ?: UserPublicProfile(
                  userId = targetUserId,
                  username = video.authorUsername.ifBlank { "vynoza_user" },
                  displayName = video.authorUsername.ifBlank { "Vynoza Creator" },
                )
            userRepository.followCreator(
              currentUserId = currentUserId,
              currentUsername = resolvedActorUsername,
              target = target,
            )
          }
        result.onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Unable to update follow status right now."
        }
      } finally {
        _optimisticFollowOverrides.value = _optimisticFollowOverrides.value - targetUserId
        _followingUserIds.value = _followingUserIds.value - targetUserId
      }
    }
  }

  fun toggleSave(
    video: VideoPost,
    currentlySaved: Boolean,
  ) {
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

  fun ensureDeepLinkedVideoAvailable(videoId: String) {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return
    val currentVideos = (feedState.value as? UiState.Success)?.data?.videos.orEmpty()
    if (currentVideos.any { it.id == cleanId }) return
    viewModelScope.launch {
      videoRepository.getVideoById(cleanId).onSuccess { post ->
        if (post != null) {
          _selectedTab.value = HomeFeedTab.FOR_YOU
          _deepLinkedPinnedVideo.value = post
        }
      }
    }
  }

  suspend fun resolveVideoPlaybackMedia(video: VideoPost): ProtectedPlaybackMedia? =
    videoRepository.resolveVideoPlaybackMedia(video).getOrNull()

  fun openComments(videoId: String, highlightCommentId: String? = null) =
    commentsDelegate.openComments(videoId, highlightCommentId)

  fun closeComments() = commentsDelegate.closeComments()

  fun retryLoadComments() = commentsDelegate.retryLoad()

  fun onCommentDraftChanged(text: String) = commentsDelegate.onDraftChanged(text)

  fun startReplyToComment(comment: VideoComment) = commentsDelegate.startReply(comment)

  fun cancelCommentReply() = commentsDelegate.cancelReply()

  fun submitComment() = commentsDelegate.submitComment()

  fun deleteComment(comment: VideoComment) = commentsDelegate.deleteComment(comment)

  fun clearCommentError() = commentsDelegate.clearActionError()

  private companion object {
    const val TAG = "HomeVM"
    const val STOP_TIMEOUT_MILLIS = 5000L
  }
}
