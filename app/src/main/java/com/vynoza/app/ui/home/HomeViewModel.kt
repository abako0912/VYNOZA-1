package com.vynoza.app.ui.home

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.model.StoryPost
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.preferences.VynozaPreferencesSource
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class HomeFeedTab {
  DRAMA,
  COMMUNITY,
  FOLLOWING,
  FOR_YOU,
}

data class HomeFeedData(
  val videos: List<VideoPost> = emptyList(),
  val likedVideoIds: Set<String> = emptySet(),
  val savedVideoIds: Set<String> = emptySet(),
  val repostedVideoIds: Set<String> = emptySet(),
  val activeStories: List<StoryPost> = emptyList(),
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
  private val feedShuffler: ForYouFeedShuffler = ForYouFeedShuffler(),
  private val seedGenerator: () -> Long = { defaultSessionSeed() },
  private val isGuest: Boolean = false,
  private val preferencesSource: VynozaPreferencesSource? = null,
) : ViewModel() {

  private data class FeedControlState(
    val tab: HomeFeedTab,
    val pinnedVideo: VideoPost?,
    val shuffleEpoch: Int,
    val paginatedVideos: List<VideoPost>,
  )

  private val _selectedTab = MutableStateFlow(HomeFeedTab.FOR_YOU)
  val selectedTab: StateFlow<HomeFeedTab> = _selectedTab.asStateFlow()

  private val _refreshCounter = MutableStateFlow(0)
  private val _shuffleEpoch = MutableStateFlow(0)
  val shuffleEpoch: StateFlow<Int> = _shuffleEpoch.asStateFlow()
  private val _paginatedVideos = MutableStateFlow<List<VideoPost>>(emptyList())
  private val _isLoadingMoreForYou = MutableStateFlow(false)
  val isLoadingMoreForYou: StateFlow<Boolean> = _isLoadingMoreForYou.asStateFlow()

  private val orderLock = Any()
  private val seenLock = Any()
  private val sessionSeenVideoIds = LinkedHashSet<String>()
  @Volatile private var currentShuffleSeed: Long = seedGenerator()
  @Volatile private var currentEpoch: Int = -1
  @Volatile private var activeForYouOrderIds: List<String> = emptyList()
  @Volatile private var lastRefreshLeadingVideoId: String? = null
  @Volatile private var lastKnownForYouPoolIds: Set<String> = emptySet()
  @Volatile private var noMorePaginatedVideos: Boolean = false

  private val _likingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val likingVideoIds: StateFlow<Set<String>> = _likingVideoIds.asStateFlow()

  private val _savingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val savingVideoIds: StateFlow<Set<String>> = _savingVideoIds.asStateFlow()

  private val _repostingVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val repostingVideoIds: StateFlow<Set<String>> = _repostingVideoIds.asStateFlow()

  private val _publishingStoryVideoIds = MutableStateFlow<Set<String>>(emptySet())
  val publishingStoryVideoIds: StateFlow<Set<String>> = _publishingStoryVideoIds.asStateFlow()

  private val _followingUserIds = MutableStateFlow<Set<String>>(emptySet())
  val followingUserIds: StateFlow<Set<String>> = _followingUserIds.asStateFlow()

  private val _optimisticFollowOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
  private val _optimisticSaveOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
  private val _optimisticRepostOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
  private val _localNotInterestedVideoIds = MutableStateFlow<Set<String>>(emptySet())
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
    if (isGuest) {
      flowOf(emptyList())
    } else {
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
    }

  private val likedVideoIdsFlow: Flow<Set<String>> =
    if (isGuest) flowOf(emptySet()) else videoRepository.observeLikedVideoIds(currentUserId)

  private val savedVideoIdsFlow: Flow<List<String>> =
    if (isGuest) flowOf(emptyList()) else videoRepository.observeSavedVideoIds(currentUserId)

  private val repostedVideoIdsFlow: Flow<Set<String>> =
    if (isGuest) flowOf(emptySet()) else videoRepository.observeRepostedVideoIds(currentUserId).map { it.toSet() }

  private val followingEdgesFlow =
    if (isGuest) flowOf(emptyList()) else userRepository.observeFollowing(currentUserId)

  private val blockedUsersFlow =
    if (isGuest) flowOf(emptyList()) else userRepository.observeBlockedUsers(currentUserId)

  private val myProfileFlow: Flow<UserPublicProfile?> =
    if (isGuest) flowOf(null) else userRepository.observePublicProfile(currentUserId)

  private val notInterestedVideoIdsFlow: Flow<Set<String>> =
    if (preferencesSource != null) {
      combine(
        preferencesSource.preferencesFlow.flatMapLatest { prefs ->
          flowOf(prefs.notInterestedVideoIds)
        },
        _localNotInterestedVideoIds,
      ) { persisted, local ->
        persisted + local
      }
    } else {
      _localNotInterestedVideoIds
    }

  private val activeStoriesFlow: Flow<List<StoryPost>> =
    combine(
      followingEdgesFlow,
      userRepository.observeDiscoverCreators(),
      myProfileFlow,
    ) { followingEdges, creators, myProfile ->
      buildSet {
        if (!isGuest && currentUserId.isNotBlank()) add(currentUserId)
        followingEdges.forEach { if (it.targetUserId.isNotBlank()) add(it.targetUserId) }
        creators.forEach { if (it.userId.isNotBlank()) add(it.userId) }
        myProfile?.userId?.takeIf { it.isNotBlank() }?.let(::add)
      }
    }
      .distinctUntilChanged()
      .flatMapLatest { storyAuthorIds ->
        videoRepository.observeActiveStories(
          viewerUserId = if (isGuest) null else currentUserId,
          followedUserIds = storyAuthorIds,
        )
      }

  val feedState: StateFlow<UiState<HomeFeedData>> =
    _refreshCounter
      .flatMapLatest {
        combine(
          combine(
            combine(
              videoRepository.observePublicFeed(),
              followedExclusiveVideos,
              likedVideoIdsFlow,
              savedVideoIdsFlow,
              _optimisticSaveOverrides,
            ) { videos, exclusiveVideos, likedVideoIds, savedVideoIds, saveOverrides ->
              val effectiveSaved = savedVideoIds.toMutableSet()
              saveOverrides.forEach { (id, saved) ->
                if (saved) effectiveSaved.add(id) else effectiveSaved.remove(id)
              }
              listOf(videos, exclusiveVideos, likedVideoIds, effectiveSaved.toSet())
            },
            combine(repostedVideoIdsFlow, _optimisticRepostOverrides) { repostedIds, overrides ->
              val effective = repostedIds.toMutableSet()
              overrides.forEach { (id, reposted) ->
                if (reposted) effective.add(id) else effective.remove(id)
              }
              effective.toSet()
            },
            activeStoriesFlow,
            notInterestedVideoIdsFlow,
          ) { baseBundle, repostedIds, activeStories, notInterestedIds ->
            baseBundle + listOf(repostedIds, activeStories, notInterestedIds)
          },
          combine(
            followingEdgesFlow,
            _optimisticFollowOverrides,
            blockedUsersFlow,
          ) { followingEdges, followOverrides, blockedUsers ->
            val effectiveFollowed = followingEdges.mapTo(mutableSetOf()) { it.targetUserId }
            followOverrides.forEach { (id, followed) ->
              if (followed) effectiveFollowed.add(id) else effectiveFollowed.remove(id)
            }
            val blockedIds = blockedUsers.mapTo(mutableSetOf()) { it.blockedUserId }.toSet()
            effectiveFollowed.toSet() to blockedIds
          },
          myProfileFlow,
          combine(
            userRepository.observeDiscoverCreators(),
            userRepository.observeCachedProfiles(),
          ) { creators, cachedProfiles ->
            creators to cachedProfiles
          },
          combine(_selectedTab, _deepLinkedPinnedVideo, _shuffleEpoch, _paginatedVideos) { tab, pinned, epoch, paginated ->
            FeedControlState(tab, pinned, epoch, paginated)
          },
        ) { mediaBundle, (followedIds, blockedIds), myProfile, (creators, cachedProfiles), control ->
          val tab = control.tab
          val pinnedVideo = control.pinnedVideo
          val epoch = control.shuffleEpoch
          @Suppress("UNCHECKED_CAST")
          val observedVideos = mediaBundle[0] as List<VideoPost>
          @Suppress("UNCHECKED_CAST")
          val exclusiveVideos = mediaBundle[1] as List<VideoPost>
          @Suppress("UNCHECKED_CAST")
          val likedVideoIds = mediaBundle[2] as Set<String>
          @Suppress("UNCHECKED_CAST")
          val savedVideoIds = mediaBundle[3] as Set<String>
          @Suppress("UNCHECKED_CAST")
          val repostedVideoIds = mediaBundle[4] as Set<String>
          @Suppress("UNCHECKED_CAST")
          val rawActiveStories = mediaBundle[5] as List<StoryPost>
          @Suppress("UNCHECKED_CAST")
          val notInterestedIds = mediaBundle[6] as Set<String>

          val videos =
            if (control.paginatedVideos.isEmpty()) {
              observedVideos
            } else {
              (observedVideos + control.paginatedVideos).distinctBy { it.id }
            }

          val visiblePublic =
            (if (pinnedVideo != null && videos.none { it.id == pinnedVideo.id }) {
              listOf(pinnedVideo) + videos
            } else {
              videos
            }).filterNot { it.authorId in blockedIds || it.id in notInterestedIds }

          val visibleStories =
            rawActiveStories.filterNot {
              it.authorId in blockedIds || (it.sourceVideoId != null && it.sourceVideoId in notInterestedIds)
            }

          lastKnownForYouPoolIds = visiblePublic.mapTo(mutableSetOf()) { it.id }

          val filtered =
            when (tab) {
              HomeFeedTab.FOR_YOU ->
                synchronized(orderLock) {
                  val shuffled =
                    if (epoch != currentEpoch || activeForYouOrderIds.isEmpty()) {
                      currentEpoch = epoch
                      feedShuffler.shuffle(
                        videos = visiblePublic,
                        seed = currentShuffleSeed,
                        sessionSeenIds = snapshotSeenIds(),
                        previousLeadingVideoId = lastRefreshLeadingVideoId,
                        pinnedVideo = pinnedVideo,
                      )
                    } else {
                      feedShuffler.mergeStableOrder(
                        currentPool = visiblePublic,
                        existingOrderIds = activeForYouOrderIds,
                        seed = currentShuffleSeed,
                        sessionSeenIds = snapshotSeenIds(),
                        previousLeadingVideoId = lastRefreshLeadingVideoId,
                        pinnedVideo = pinnedVideo,
                      )
                    }
                  activeForYouOrderIds = shuffled.map { it.id }
                  shuffled
                }
              HomeFeedTab.FOLLOWING ->
                (visiblePublic + exclusiveVideos)
                  .distinctBy { it.id }
                  .filter { (it.authorId in followedIds || it.id == pinnedVideo?.id) && it.authorId !in blockedIds }
                  .sortedByDescending { it.createdAt?.seconds ?: 0L }
              HomeFeedTab.DRAMA ->
                visiblePublic
                  .filter { post ->
                    !post.moderationHidden && matchesCategoryKeywords(post.caption, DRAMA_KEYWORDS)
                  }
                  .sortedByDescending { it.createdAt?.seconds ?: 0L }
              HomeFeedTab.COMMUNITY ->
                visiblePublic
                  .filter { post ->
                    !post.moderationHidden && matchesCategoryKeywords(post.caption, COMMUNITY_KEYWORDS)
                  }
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
              repostedVideoIds = repostedVideoIds,
              activeStories = visibleStories,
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
    videoRepository.resetPublicFeedPagination()
    _paginatedVideos.value = emptyList()
    noMorePaginatedVideos = false
    rotateForYouSeed()
    if (!isGuest) {
      viewModelScope.launch {
        pushSyncSource?.syncSessionAndCheckValid(currentUserId)
      }
    }
    _shuffleEpoch.value += 1
    _refreshCounter.value += 1
  }

  fun markVideoViewed(videoId: String) {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return
    synchronized(seenLock) {
      sessionSeenVideoIds.remove(cleanId)
      sessionSeenVideoIds.add(cleanId)
      while (sessionSeenVideoIds.size > MAX_SESSION_SEEN_IDS) {
        val oldest = sessionSeenVideoIds.iterator().next()
        sessionSeenVideoIds.remove(oldest)
      }
    }
  }

  fun refreshForYouFeed() {
    rotateForYouSeed()
    noMorePaginatedVideos = false
    _shuffleEpoch.value += 1
    loadMoreForYouVideos(force = true)
  }

  fun refreshCurrentTab() {
    when (_selectedTab.value) {
      HomeFeedTab.FOR_YOU -> refreshForYouFeed()
      HomeFeedTab.DRAMA,
      HomeFeedTab.COMMUNITY -> {
        noMorePaginatedVideos = false
        loadMoreForYouVideos(force = true)
      }
      HomeFeedTab.FOLLOWING -> retry()
    }
  }

  fun loadMoreForYouIfNeeded(currentPage: Int, totalCount: Int) {
    val activeTab = _selectedTab.value
    if (activeTab == HomeFeedTab.FOLLOWING) return
    if (activeTab == HomeFeedTab.FOR_YOU) {
      if (totalCount <= 0 || currentPage < totalCount - PAGINATION_PREFETCH_THRESHOLD) return
    } else if (totalCount > 0 && currentPage < totalCount - PAGINATION_PREFETCH_THRESHOLD) {
      return
    }
    loadMoreForYouVideos(force = false)
  }

  private fun loadMoreForYouVideos(force: Boolean) {
    if (_isLoadingMoreForYou.value) return
    if (!force && noMorePaginatedVideos) return
    _isLoadingMoreForYou.value = true
    viewModelScope.launch {
      try {
        val excluded =
          synchronized(orderLock) {
            lastKnownForYouPoolIds + activeForYouOrderIds
          }
        val nextPage =
          videoRepository.fetchNextPublicFeedPage(
            excludedVideoIds = excluded,
            pageSize = VynozaVideoSource.DEFAULT_FEED_PAGE_SIZE,
            rotationSeed = currentShuffleSeed,
          )
        if (nextPage.isEmpty()) {
          noMorePaginatedVideos = true
        } else {
          val merged = (_paginatedVideos.value + nextPage).distinctBy { it.id }
          _paginatedVideos.value = merged
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Unable to paginate additional For You videos", e)
      } finally {
        _isLoadingMoreForYou.value = false
      }
    }
  }

  private fun rotateForYouSeed() {
    synchronized(orderLock) {
      lastRefreshLeadingVideoId = activeForYouOrderIds.firstOrNull()
      val previous = currentShuffleSeed
      var next = seedGenerator()
      if (next == previous) {
        next = previous xor SEED_FALLBACK_MASK
      }
      currentShuffleSeed = next
    }
  }

  private fun snapshotSeenIds(): Set<String> =
    synchronized(seenLock) { sessionSeenVideoIds.toSet() }

  fun selectTab(tab: HomeFeedTab) {
    _selectedTab.value = tab
    if ((tab == HomeFeedTab.DRAMA || tab == HomeFeedTab.COMMUNITY) && !noMorePaginatedVideos) {
      val currentSuccess = (feedState.value as? UiState.Success)?.data
      val hasMatches =
        currentSuccess?.videos?.any { post ->
          !post.moderationHidden &&
            matchesCategoryKeywords(
              post.caption,
              if (tab == HomeFeedTab.DRAMA) DRAMA_KEYWORDS else COMMUNITY_KEYWORDS,
            )
        } == true
      if (!hasMatches) {
        loadMoreForYouVideos(force = false)
      }
    }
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
    if (isGuest) return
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
    actorUsername: String? = null,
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
    _localNotInterestedVideoIds.value = _localNotInterestedVideoIds.value + cleanId
    viewModelScope.launch {
      preferencesSource?.markVideoNotInterested(cleanId)
    }
  }

  fun undoNotInterested(videoId: String) {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return
    _localNotInterestedVideoIds.value = _localNotInterestedVideoIds.value - cleanId
    viewModelScope.launch {
      preferencesSource?.unmarkVideoNotInterested(cleanId)
    }
  }

  fun ensureDeepLinkedVideoAvailable(videoId: String) {
    if (isGuest) return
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
    videoRepository.resolveVideoPlaybackMedia(video, purpose = "playback").getOrNull()

  suspend fun resolveVideoDownloadMedia(video: VideoPost): Result<ProtectedPlaybackMedia> =
    videoRepository.resolveVideoPlaybackMedia(video, purpose = "download")

  fun openComments(videoId: String, highlightCommentId: String? = null) {
    if (isGuest) return
    commentsDelegate.openComments(videoId, highlightCommentId)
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
    const val TAG = "HomeVM"
    const val STOP_TIMEOUT_MILLIS = 5000L
    const val MAX_SESSION_SEEN_IDS = 120
    const val PAGINATION_PREFETCH_THRESHOLD = 4
    const val SEED_FALLBACK_MASK = 0x5A5A5A5A5A5A5A5AL
    val DRAMA_KEYWORDS =
      listOf(
        "drama",
        "story",
        "storytime",
        "series",
        "episode",
        "ep",
        "skit",
        "part",
        "pt",
        "cliffhanger",
        "shortfilm",
        "short film",
        "plot",
      )
    val COMMUNITY_KEYWORDS =
      listOf(
        "community",
        "collab",
        "challenge",
        "creators",
        "duet",
        "together",
        "squad",
        "shoutout",
        "qna",
        "q&a",
        "meetup",
        "crew",
        "vynoza",
      )
    val KEYWORD_REGEX_CACHE: Map<String, Regex> =
      (DRAMA_KEYWORDS + COMMUNITY_KEYWORDS).associateWith { kw ->
        Regex("(?<![a-z0-9])${Regex.escape(kw)}(?![a-z0-9])")
      }

    fun defaultSessionSeed(): Long =
      kotlin.random.Random.nextLong() xor System.nanoTime()

    fun matchesCategoryKeywords(caption: String, keywords: List<String>): Boolean {
      if (caption.isBlank()) return false
      val lower = caption.lowercase()
      return keywords.any { kw ->
        KEYWORD_REGEX_CACHE[kw]?.containsMatchIn(lower) ?: lower.contains(kw)
      }
    }
  }
}
