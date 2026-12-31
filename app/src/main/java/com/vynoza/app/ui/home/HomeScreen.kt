package com.vynoza.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.core.events.AppEvent
import com.vynoza.app.core.events.AppLauncherIconKey
import com.vynoza.app.core.model.StoryPost
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.challenges.VynozaChallenge
import com.vynoza.app.data.challenges.VynozaChallengesSource
import com.vynoza.app.data.media.VideoDownloadHelper
import com.vynoza.app.data.media.VideoDownloadResult
import com.vynoza.app.data.media.VynozaVideoCache
import com.vynoza.app.data.service.ProtectedPlaybackMedia
import com.vynoza.app.ui.components.CommentsBottomSheet
import com.vynoza.app.ui.components.VideoActionsBottomSheet
import com.vynoza.app.ui.components.VynozaCreatorAvatar
import com.vynoza.app.ui.components.VynozaEmptyStateCard
import com.vynoza.app.ui.components.VynozaErrorCard
import com.vynoza.app.ui.components.VynozaPlayerPool
import com.vynoza.app.ui.components.VynozaVerifiedBadge
import com.vynoza.app.ui.components.VynozaVideoPlayer
import com.vynoza.app.ui.components.copyVideoLinkToClipboard
import com.vynoza.app.ui.components.launchVideoShareSheet
import com.vynoza.app.ui.components.resolveCloudinaryThumbnailUrl
import com.vynoza.app.ui.events.FestiveEventGreetingDialog
import com.vynoza.app.ui.events.HomeFestiveEventBanner
import com.vynoza.app.ui.events.HomeFestiveLogoBadge
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
  viewModel: HomeViewModel,
  onNavigateToCreate: () -> Unit,
  onOpenCreatorProfile: (String) -> Unit = {},
  onOpenSearch: () -> Unit = {},
  onOpenFollowingAccounts: () -> Unit = {},
  isScreenVisible: Boolean = true,
  startFeedMuted: Boolean = false,
  videoDownloadEnabled: Boolean = false,
  targetVideoId: String? = null,
  onTargetVideoConsumed: () -> Unit = {},
  targetCommentId: String? = null,
  onTargetCommentConsumed: () -> Unit = {},
  moderationSource: com.vynoza.app.data.moderation.ModerationSource? = null,
  isGuest: Boolean = false,
  onRequireAuth: () -> Unit = {},
  activeEvent: AppEvent? = null,
  isEventBannerDismissed: Boolean = false,
  onDismissEventBanner: () -> Unit = {},
  challengesSource: VynozaChallengesSource? = null,
  onOpenChallenges: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val feedState by viewModel.feedState.collectAsStateWithLifecycle()
  val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
  val shuffleEpoch by viewModel.shuffleEpoch.collectAsStateWithLifecycle()
  val likingVideoIds by viewModel.likingVideoIds.collectAsStateWithLifecycle()
  val savingVideoIds by viewModel.savingVideoIds.collectAsStateWithLifecycle()
  val repostingVideoIds by viewModel.repostingVideoIds.collectAsStateWithLifecycle()
  val publishingStoryVideoIds by viewModel.publishingStoryVideoIds.collectAsStateWithLifecycle()
  val followingUserIds by viewModel.followingUserIds.collectAsStateWithLifecycle()
  val actionError by viewModel.actionError.collectAsStateWithLifecycle()
  val commentsState by viewModel.commentsState.collectAsStateWithLifecycle()
  var homeChallenges by remember { mutableStateOf<List<VynozaChallenge>>(emptyList()) }
  val challengeNoticePrefs = remember(context) {
    context.getSharedPreferences("vynoza_challenge_notices", 0)
  }
  val challengeNoticeKey = remember(viewModel.actorUserId) {
    "seen_${viewModel.actorUserId.ifBlank { "device" }}"
  }
  var seenChallengeIds by remember(challengeNoticePrefs, challengeNoticeKey) {
    mutableStateOf(
      challengeNoticePrefs.getStringSet(challengeNoticeKey, emptySet()).orEmpty().toSet()
    )
  }
  val latestActiveChallenge = homeChallenges.maxByOrNull {
    it.createdAt?.toDate()?.time ?: it.startsAt?.toDate()?.time ?: 0L
  }
  val newChallengeNotice =
    latestActiveChallenge?.takeIf { it.id.isNotBlank() && it.id !in seenChallengeIds }
  val markChallengeNoticeSeen: (String) -> Unit = { challengeId ->
    val updatedSeenIds = seenChallengeIds + challengeId
    seenChallengeIds = updatedSeenIds
    challengeNoticePrefs.edit().putStringSet(challengeNoticeKey, updatedSeenIds).apply()
  }
  LaunchedEffect(challengesSource) {
    val source = challengesSource ?: return@LaunchedEffect
    source.observeEnabledChallenges()
      .catch { homeChallenges = emptyList() }
      .collect { homeChallenges = it }
  }
  val shareUnavailableMsg = stringResource(R.string.share_unavailable)
  val downloadCreatorDisabledMsg = stringResource(R.string.video_download_creator_disabled)
  val downloadStartedMsg = stringResource(R.string.home_download_started)
  val reportSubmittedMsg = stringResource(R.string.report_submitted_message)
  val linkCopiedMsg = stringResource(R.string.video_link_copied)
  val linkUnavailableMsg = stringResource(R.string.video_link_unavailable)
  val repostAddedMsg = stringResource(R.string.video_repost_added)
  val repostRemovedMsg = stringResource(R.string.video_repost_removed)
  val storyAddedMsg = stringResource(R.string.video_story_added)
  val notInterestedMsg = stringResource(R.string.video_not_interested_feedback)

  var downloadStatusBanner by remember { mutableStateOf<String?>(null) }
  var notInterestedUndoVideoId by remember { mutableStateOf<String?>(null) }
  var downloadingVideoIds by remember { mutableStateOf<Set<String>>(emptySet()) }
  var activeActionsVideo by remember { mutableStateOf<VideoPost?>(null) }
  var activeStory by remember { mutableStateOf<StoryPost?>(null) }
  var reportTargetVideo by remember { mutableStateOf<VideoPost?>(null) }
  var isSubmittingReport by remember { mutableStateOf(false) }
  var reportError by remember { mutableStateOf<String?>(null) }
  var isEventGreetingVisible by remember(activeEvent?.eventId) { mutableStateOf(false) }

  val playerPool = remember { VynozaPlayerPool(context) }
  DisposableEffect(playerPool) {
    onDispose {
      playerPool.releaseAll()
    }
  }

  val isModalPaused =
    !isScreenVisible ||
      activeActionsVideo != null ||
      activeStory != null ||
      commentsState.activeVideoId != null ||
      reportTargetVideo != null ||
      (isEventGreetingVisible && activeEvent != null)

  LaunchedEffect(isModalPaused) {
    if (isModalPaused) {
      playerPool.pauseAll()
    }
  }

  if (isEventGreetingVisible && activeEvent != null) {
    FestiveEventGreetingDialog(
      event = activeEvent,
      onDismiss = { isEventGreetingVisible = false },
      useBundledNewYearPreviewFallback =
        activeEvent.launcherIconKey == AppLauncherIconKey.NEW_YEAR_2027 && activeEvent.bannerUrl.isBlank(),
    )
  }

  reportTargetVideo?.let { targetVideo ->
    if (moderationSource != null) {
      com.vynoza.app.ui.components.ReportContentDialog(
        targetType = com.vynoza.app.data.moderation.ReportTargetType.VIDEO,
        targetLabel = "@${targetVideo.authorUsername}'s video",
        isSubmitting = isSubmittingReport,
        errorMessage = reportError,
        onSubmit = { reason, details ->
          isSubmittingReport = true
          reportError = null
          scope.launch {
            moderationSource.submitReport(
              targetType = com.vynoza.app.data.moderation.ReportTargetType.VIDEO,
              targetUserId = targetVideo.authorId,
              targetVideoId = targetVideo.id,
              reason = reason,
              details = details,
            ).onSuccess {
              isSubmittingReport = false
              reportTargetVideo = null
              downloadStatusBanner = reportSubmittedMsg
            }.onFailure { err ->
              isSubmittingReport = false
              reportError = err.localizedMessage ?: "Unable to submit report."
            }
          }
        },
        onDismiss = {
          if (!isSubmittingReport) {
            reportTargetVideo = null
            reportError = null
          }
        },
      )
    }
  }

  LaunchedEffect(downloadStatusBanner) {
    if (downloadStatusBanner != null) {
      delay(3_600L)
      downloadStatusBanner = null
      notInterestedUndoVideoId = null
    }
  }

  LaunchedEffect(targetVideoId) {
    if (!targetVideoId.isNullOrBlank()) {
      viewModel.ensureDeepLinkedVideoAvailable(targetVideoId)
    }
  }

  LaunchedEffect(isScreenVisible) {
    if (isScreenVisible) {
      viewModel.refreshStaleAuthorProfiles()
    }
  }

  val startVideoDownload: (VideoPost, String?, Boolean) -> Unit = { post, resolvedUrl, creatorAllowsDownload ->
    val isOwnVideo = post.authorId == viewModel.actorUserId
    if (!isOwnVideo && !creatorAllowsDownload) {
      downloadStatusBanner = downloadCreatorDisabledMsg
    } else if (post.id !in downloadingVideoIds) {
      downloadingVideoIds = downloadingVideoIds + post.id
      downloadStatusBanner = downloadStartedMsg
      scope.launch {
        val authorizedResult =
          if (post.deliveryType == "authenticated" || resolvedUrl.isNullOrBlank() || !isOwnVideo) {
            viewModel.resolveVideoDownloadMedia(post)
          } else {
            Result.success(
              ProtectedPlaybackMedia(
                playbackUrl = resolvedUrl,
                deliveryType = post.deliveryType,
                downloadAllowed = creatorAllowsDownload || isOwnVideo,
              )
            )
          }
        val result =
          authorizedResult.fold(
            onSuccess = { media ->
              val serverAllows = isOwnVideo || (creatorAllowsDownload && media.downloadAllowed)
              VideoDownloadHelper.downloadVideoToDevice(
                context = context,
                post = post,
                resolvedPlaybackUrl = media.playbackUrl,
                creatorAllowsDownload = serverAllows,
              )
            },
            onFailure = { err ->
              VideoDownloadResult.Error(
                err.localizedMessage ?: downloadCreatorDisabledMsg,
              )
            },
          )
        downloadingVideoIds = downloadingVideoIds - post.id
        downloadStatusBanner =
          when (result) {
            is VideoDownloadResult.Success ->
              context.getString(R.string.home_download_success, result.locationLabel)
            is VideoDownloadResult.Error ->
              context.getString(R.string.home_download_failed, result.message)
          }
      }
    }
  }

  val successFeedData = (feedState as? UiState.Success)?.data
  val activeCommentVideo =
    successFeedData?.videos?.firstOrNull {
      it.id == commentsState.activeVideoId
    }

  activeStory?.let { story ->
    val storyAuthorProfile =
      successFeedData?.creatorProfiles?.get(story.authorId)
        ?: if (story.authorId == viewModel.actorUserId) successFeedData?.currentUserProfile else null
    HomeStoryViewerDialog(
      story = story,
      authorProfile = storyAuthorProfile,
      onOpenCreatorProfile = {
        activeStory = null
        if (story.authorId.isNotBlank()) {
          onOpenCreatorProfile(story.authorId)
        }
      },
      onDismiss = { activeStory = null },
    )
  }

  activeActionsVideo?.let { menuVideo ->
    val isOwnVideo = menuVideo.authorId == viewModel.actorUserId
    val creatorProfile =
      successFeedData?.creatorProfiles?.get(menuVideo.authorId)
        ?: if (isOwnVideo) successFeedData?.currentUserProfile else null
    val creatorAllowsDownload = isOwnVideo || (creatorProfile?.allowVideoDownloads ?: true)
    val isReposted = menuVideo.id in (successFeedData?.repostedVideoIds ?: emptySet())
    val isSaved = menuVideo.id in (successFeedData?.savedVideoIds ?: emptySet())
    VideoActionsBottomSheet(
      post = menuVideo,
      creatorDisplayName = creatorProfile?.displayName ?: menuVideo.authorUsername,
      creatorUsername = creatorProfile?.username?.ifBlank { menuVideo.authorUsername } ?: menuVideo.authorUsername,
      creatorAvatarUrl = creatorProfile?.avatarUrl,
      creatorVerified = creatorProfile?.verifiedOwner == true,
      isOwnVideo = isOwnVideo,
      creatorAllowsDownload = creatorAllowsDownload,
      isCachedOffline = VynozaVideoCache.isVideoCached(context, menuVideo.id),
      isReposted = isReposted,
      isRepostInFlight = menuVideo.id in repostingVideoIds,
      isSaved = isSaved,
      isSaveInFlight = menuVideo.id in savingVideoIds,
      isDownloading = menuVideo.id in downloadingVideoIds,
      isAddingToStory = menuVideo.id in publishingStoryVideoIds,
      onToggleRepost = {
        if (isGuest) {
          onRequireAuth()
        } else {
          viewModel.toggleRepost(menuVideo, currentlyReposted = isReposted) { nowReposted ->
            downloadStatusBanner = if (nowReposted) repostAddedMsg else repostRemovedMsg
          }
        }
      },
      onShare = {
        if (!launchVideoShareSheet(context, menuVideo)) {
          viewModel.showActionError(shareUnavailableMsg)
        }
      },
      onCopyLink = {
        val copied = copyVideoLinkToClipboard(context, menuVideo, isOwnVideo = isOwnVideo)
        downloadStatusBanner = if (copied) linkCopiedMsg else linkUnavailableMsg
      },
      onDownload = {
        startVideoDownload(menuVideo, menuVideo.playbackUrl, creatorAllowsDownload)
      },
      onAddToStory = {
        if (isGuest) {
          onRequireAuth()
        } else {
          viewModel.addToStory(
            video = menuVideo,
            actorUsername = successFeedData?.currentUsername,
            onSuccess = { downloadStatusBanner = storyAddedMsg },
          )
        }
      },
      onToggleSave = {
        if (isGuest) {
          onRequireAuth()
        } else {
          viewModel.toggleSave(video = menuVideo, currentlySaved = isSaved)
        }
      },
      onNotInterested = {
        notInterestedUndoVideoId = menuVideo.id
        downloadStatusBanner = notInterestedMsg
        viewModel.markNotInterested(menuVideo.id)
      },
      onReport =
        if (moderationSource != null && !isOwnVideo) {
          {
            if (isGuest) {
              onRequireAuth()
            } else {
              reportError = null
              reportTargetVideo = menuVideo
            }
          }
        } else null,
      onDismiss = { activeActionsVideo = null },
    )
  }

  if (commentsState.activeVideoId != null) {
    CommentsBottomSheet(
      videoCommentsCount = activeCommentVideo?.commentsCount ?: commentsState.comments.size.toLong(),
      currentUserId = viewModel.actorUserId,
      state = commentsState,
      onDismiss = viewModel::closeComments,
      onRetryLoad = viewModel::retryLoadComments,
      onDraftChanged = viewModel::onCommentDraftChanged,
      onSubmitComment = viewModel::submitComment,
      onDeleteComment = viewModel::deleteComment,
      onClearError = viewModel::clearCommentError,
      onStartReply = viewModel::startReplyToComment,
      onCancelReply = viewModel::cancelCommentReply,
      onOpenCreatorProfile = { authorId ->
        if (authorId.isNotBlank()) {
          viewModel.closeComments()
          onOpenCreatorProfile(authorId)
        }
      },
      currentUserProfile = successFeedData?.currentUserProfile,
      creatorProfiles = successFeedData?.creatorProfiles.orEmpty(),
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
  ) {
    when (val state = feedState) {
      UiState.Loading -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(color = VynozaPurplePrimary)
        }
      }

      is UiState.Error -> {
        Box(
          modifier = Modifier.fillMaxSize().padding(24.dp),
          contentAlignment = Alignment.Center,
        ) {
          VynozaErrorCard(
            message = state.message,
            onRetry = viewModel::retry,
          )
        }
      }

      is UiState.Success -> {
        val data = state.data
        val videos = data.videos
        if (videos.isEmpty()) {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
          ) {
            val emptyTitle =
              when (selectedTab) {
                HomeFeedTab.DRAMA -> stringResource(R.string.home_empty_drama_title)
                HomeFeedTab.COMMUNITY -> stringResource(R.string.home_empty_community_title)
                HomeFeedTab.FOLLOWING -> stringResource(R.string.home_empty_following_title)
                HomeFeedTab.FOR_YOU -> stringResource(R.string.home_empty_title)
              }
            val emptySubtitle =
              when (selectedTab) {
                HomeFeedTab.DRAMA -> stringResource(R.string.home_empty_drama_subtitle)
                HomeFeedTab.COMMUNITY -> stringResource(R.string.home_empty_community_subtitle)
                HomeFeedTab.FOLLOWING -> stringResource(R.string.home_empty_following_subtitle)
                HomeFeedTab.FOR_YOU -> stringResource(R.string.home_empty_subtitle)
              }
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              VynozaEmptyStateCard(
                icon = if (selectedTab == HomeFeedTab.FOLLOWING) Icons.Rounded.Group else Icons.Rounded.Videocam,
                title = emptyTitle,
                subtitle = emptySubtitle,
                actionLabel = if (selectedTab == HomeFeedTab.FOLLOWING) null else stringResource(R.string.home_empty_cta),
                onActionClick = { if (isGuest) onRequireAuth() else onNavigateToCreate() },
              )
              if (selectedTab == HomeFeedTab.FOLLOWING) {
                OutlinedButton(
                  onClick = { if (isGuest) onRequireAuth() else onOpenFollowingAccounts() },
                  shape = RoundedCornerShape(14.dp),
                  border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f)),
                  modifier = Modifier.height(48.dp).testTag("home_empty_following_list_button"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Group,
                    contentDescription = null,
                    tint = VynozaLavenderSoft,
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(
                    text = stringResource(R.string.home_following_list_action),
                    color = VynozaLavenderSoft,
                  )
                }
              } else if (selectedTab == HomeFeedTab.DRAMA || selectedTab == HomeFeedTab.COMMUNITY) {
                OutlinedButton(
                  onClick = { viewModel.refreshCurrentTab() },
                  shape = RoundedCornerShape(14.dp),
                  border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f)),
                  modifier = Modifier.height(48.dp).testTag("home_empty_refresh_button"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = VynozaLavenderSoft,
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(
                    text = stringResource(R.string.retry),
                    color = VynozaLavenderSoft,
                  )
                }
              }
            }
          }
        } else {
          androidx.compose.runtime.key(selectedTab) {
            val pagerState = rememberPagerState(pageCount = { videos.size })

            LaunchedEffect(pagerState.currentPage, videos, selectedTab) {
              val activePost = videos.getOrNull(pagerState.currentPage)
              if (activePost != null && selectedTab != HomeFeedTab.FOLLOWING) {
                viewModel.markVideoViewed(activePost.id)
                viewModel.loadMoreForYouIfNeeded(
                  currentPage = pagerState.currentPage,
                  totalCount = videos.size,
                )
              }
            }

            // Bounded 1-ahead preload + player prewarm for fast TikTok-like swipe startup
            LaunchedEffect(pagerState.currentPage, videos, isModalPaused) {
              if (isModalPaused) return@LaunchedEffect
              val nextPost = videos.getOrNull(pagerState.currentPage + 1) ?: return@LaunchedEffect
              val directNext =
                nextPost.playbackUrl?.trim()?.takeIf { it.isNotBlank() && nextPost.deliveryType != "authenticated" }
              val resolvedNext =
                directNext
                  ?: VynozaVideoCache.resolveOfflineCachedUrl(context, nextPost.id)
                  ?: runCatching { viewModel.resolveVideoPlaybackMedia(nextPost)?.playbackUrl }.getOrNull()
              if (!resolvedNext.isNullOrBlank()) {
                VynozaVideoCache.prefetchNextVideo(
                  context = context,
                  videoId = nextPost.id,
                  playbackUrl = resolvedNext,
                )
                playerPool.prewarmNext(
                  slotKey = "home_${nextPost.id}",
                  videoId = nextPost.id,
                  playbackUrl = resolvedNext,
                )
              }
            }

            LaunchedEffect(targetVideoId, targetCommentId, videos) {
              if (!targetVideoId.isNullOrBlank()) {
                val index = videos.indexOfFirst { it.id == targetVideoId }
                if (index >= 0) {
                  pagerState.scrollToPage(index)
                  if (!targetCommentId.isNullOrBlank()) {
                    val highlightId =
                      targetCommentId.takeUnless {
                        it == com.vynoza.app.push.PushDeepLinkIntents.OPEN_COMMENTS_SENTINEL
                      }
                    viewModel.openComments(targetVideoId, highlightId)
                    onTargetCommentConsumed()
                  }
                  onTargetVideoConsumed()
                }
              }
            }

            LaunchedEffect(shuffleEpoch) {
              if (shuffleEpoch > 0 && targetVideoId.isNullOrBlank() && selectedTab == HomeFeedTab.FOR_YOU) {
                pagerState.scrollToPage(0)
              }
            }

            LaunchedEffect(videos.size) {
              if (targetVideoId.isNullOrBlank() && videos.isNotEmpty() && pagerState.currentPage >= videos.size) {
                pagerState.scrollToPage(0)
              }
            }

            VerticalPager(
              state = pagerState,
              beyondViewportPageCount = 1,
              key = { index -> videos[index].id },
              modifier = Modifier.fillMaxSize().testTag("home_vertical_feed"),
            ) { page ->
              val post = videos[page]
              val isOwnVideo = post.authorId == viewModel.actorUserId
              val creatorProfile =
                data.creatorProfiles[post.authorId] ?: if (isOwnVideo) data.currentUserProfile else null
              val creatorAllowsDownload = isOwnVideo || (creatorProfile?.allowVideoDownloads ?: true)
              val isFollowingCreator = post.authorId in data.followedUserIds
              val isFollowInFlight = post.authorId in followingUserIds
              val isLiked = post.id in data.likedVideoIds
              val isLikeInFlight = post.id in likingVideoIds
              val isSaved = post.id in data.savedVideoIds
              val isSaveInFlight = post.id in savingVideoIds

              VideoFeedCard(
                post = post,
                creatorProfile = creatorProfile,
                playerPool = playerPool,
                isActive = !isModalPaused && pagerState.currentPage == page,
                isOwnVideo = isOwnVideo,
                isFollowingCreator = isFollowingCreator,
                isFollowInFlight = isFollowInFlight,
                onToggleFollow = {
                  if (isGuest) {
                    onRequireAuth()
                  } else {
                    viewModel.toggleFollowCreator(
                      video = post,
                      currentlyFollowing = isFollowingCreator,
                      creatorProfile = creatorProfile,
                      actorUsername = data.currentUsername,
                    )
                  }
                },
                isLiked = isLiked,
                isLikeInFlight = isLikeInFlight,
                onToggleLike = {
                  if (isGuest) {
                    onRequireAuth()
                  } else {
                    viewModel.toggleLike(
                      video = post,
                      currentlyLiked = isLiked,
                      actorUsername = data.currentUsername,
                    )
                  }
                },
                onDoubleTapLike = {
                  if (isGuest) {
                    onRequireAuth()
                  } else if (!isLiked && !isLikeInFlight) {
                    viewModel.toggleLike(
                      video = post,
                      currentlyLiked = false,
                      actorUsername = data.currentUsername,
                    )
                  }
                },
                onOpenComments = {
                  if (isGuest) onRequireAuth() else viewModel.openComments(post.id)
                },
                isSaved = isSaved,
                isSaveInFlight = isSaveInFlight,
                onToggleSave = {
                  if (isGuest) {
                    onRequireAuth()
                  } else {
                    viewModel.toggleSave(video = post, currentlySaved = isSaved)
                  }
                },
                onShare = {
                  if (!launchVideoShareSheet(context, post)) {
                    viewModel.showActionError(shareUnavailableMsg)
                  }
                },
                onOpenCreatorProfile = {
                  if (post.authorId.isNotBlank()) {
                    onOpenCreatorProfile(post.authorId)
                  }
                },
                videoDownloadEnabled = videoDownloadEnabled && creatorAllowsDownload,
                isDownloading = post.id in downloadingVideoIds,
                onDownloadRequest = { resolvedUrl ->
                  startVideoDownload(post, resolvedUrl, creatorAllowsDownload)
                },
                onOpenActionsMenu = { activeActionsVideo = post },
                onReport =
                  if (moderationSource != null && !isOwnVideo) {
                    {
                      if (isGuest) {
                        onRequireAuth()
                      } else {
                        reportError = null
                        reportTargetVideo = post
                      }
                    }
                  } else null,
                startFeedMuted = startFeedMuted,
                onResolvePlaybackMedia = viewModel::resolveVideoPlaybackMedia,
              )
            }
          }
        }
      }
    }

    // Translucent TikTok-style top navigation: Drama | Community | Following | For You | Search
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .background(
          Brush.verticalGradient(
            colors = listOf(
              VynozaObsidian.copy(alpha = 0.85f),
              VynozaObsidian.copy(alpha = 0.35f),
              Color.Transparent,
            )
          )
        )
        .statusBarsPadding()
        .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (activeEvent != null) {
          HomeFestiveLogoBadge(
            event = activeEvent,
            onClick = { isEventGreetingVisible = true },
          )
        }
        Row(
          modifier = Modifier
            .weight(1f)
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(2.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          HomeTopNavTab(
            label = stringResource(R.string.home_tab_drama),
            selected = selectedTab == HomeFeedTab.DRAMA,
            onClick = {
              if (selectedTab == HomeFeedTab.DRAMA) {
                viewModel.refreshCurrentTab()
              } else {
                viewModel.selectTab(HomeFeedTab.DRAMA)
              }
            },
            modifier = Modifier.testTag("home_tab_drama"),
          )
          Surface(
            onClick = {
              newChallengeNotice?.id?.let(markChallengeNoticeSeen)
              onOpenChallenges()
            },
            shape = RoundedCornerShape(999.dp),
            color = VynozaPurplePrimary.copy(alpha = 0.22f),
            border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.8f)),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("home_challenges_top_button"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.VideoLibrary,
                contentDescription = null,
                tint = VynozaLavenderSoft,
                modifier = Modifier.size(16.dp),
              )
              Text(
                "Challenges",
                color = VynozaLavenderSoft,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
              )
            }
          }
          HomeTopNavTab(
            label = stringResource(R.string.home_tab_community),
            selected = selectedTab == HomeFeedTab.COMMUNITY,
            onClick = {
              if (selectedTab == HomeFeedTab.COMMUNITY) {
                viewModel.refreshCurrentTab()
              } else {
                viewModel.selectTab(HomeFeedTab.COMMUNITY)
              }
            },
            modifier = Modifier.testTag("home_tab_community"),
          )
          HomeTopNavTab(
            label = stringResource(R.string.home_tab_following),
            selected = selectedTab == HomeFeedTab.FOLLOWING,
            onClick = {
              if (isGuest) {
                onRequireAuth()
              } else if (selectedTab == HomeFeedTab.FOLLOWING) {
                onOpenFollowingAccounts()
              } else {
                viewModel.selectTab(HomeFeedTab.FOLLOWING)
              }
            },
            modifier = Modifier.testTag("home_tab_following"),
          )
          HomeTopNavTab(
            label = stringResource(R.string.home_tab_for_you),
            selected = selectedTab == HomeFeedTab.FOR_YOU,
            onClick = {
              if (selectedTab == HomeFeedTab.FOR_YOU) {
                viewModel.refreshForYouFeed()
              } else {
                viewModel.selectTab(HomeFeedTab.FOR_YOU)
              }
            },
            modifier = Modifier.testTag("home_tab_for_you"),
          )
        }

        IconButton(
          onClick = onOpenSearch,
          modifier = Modifier.size(48.dp).testTag("home_search_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = stringResource(R.string.home_search_cd),
            tint = MaterialTheme.colorScheme.onBackground,
          )
        }
      }

      if (selectedTab == HomeFeedTab.FOLLOWING) {
        val followedCount = successFeedData?.followedUserIds?.size ?: 0
        Surface(
          onClick = onOpenFollowingAccounts,
          shape = RoundedCornerShape(999.dp),
          color = VynozaSurfaceElevated.copy(alpha = 0.88f),
          border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.45f)),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("home_open_following_list_button"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.Group,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(16.dp),
            )
            Text(
              text = "${stringResource(R.string.home_following_list_action)} ($followedCount)",
              style = MaterialTheme.typography.labelMedium,
              color = VynozaLavenderSoft,
            )
          }
        }
      }

      val activeStories = successFeedData?.activeStories.orEmpty()
      if (activeStories.isNotEmpty()) {
        HomeStoriesStrip(
          stories = activeStories,
          creatorProfiles = successFeedData?.creatorProfiles.orEmpty(),
          onOpenStory = { story -> activeStory = story },
        )
      }

      newChallengeNotice?.let { challenge ->
        HomeNewChallengeBanner(
          challenge = challenge,
          onOpen = {
            markChallengeNoticeSeen(challenge.id)
            onOpenChallenges()
          },
          onDismiss = { markChallengeNoticeSeen(challenge.id) },
        )
      }

      AnimatedVisibility(
        visible = activeEvent != null && !isEventBannerDismissed,
        enter = fadeIn() + scaleIn(initialScale = 0.96f),
        exit = fadeOut() + scaleOut(targetScale = 0.96f),
      ) {
        activeEvent?.let { event ->
          HomeFestiveEventBanner(
            event = event,
            onClick = { isEventGreetingVisible = true },
            onDismiss = onDismissEventBanner,
            useBundledNewYearPreviewFallback =
              event.launcherIconKey == AppLauncherIconKey.NEW_YEAR_2027 && event.bannerUrl.isBlank(),
          )
        }
      }

      val bannerMessage = downloadStatusBanner
      if (bannerMessage != null) {
        val undoId = notInterestedUndoVideoId
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceElevated.copy(alpha = 0.94f),
          border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.55f)),
          modifier = Modifier.fillMaxWidth().padding(end = 64.dp).testTag("home_download_banner"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = bannerMessage,
              style = MaterialTheme.typography.bodySmall,
              color = VynozaLavenderSoft,
              modifier = Modifier.weight(1f).padding(vertical = 4.dp),
            )
            if (undoId != null) {
              TextButton(
                onClick = {
                  viewModel.undoNotInterested(undoId)
                  notInterestedUndoVideoId = null
                  downloadStatusBanner = null
                },
                modifier = Modifier.testTag("home_not_interested_undo_button"),
              ) {
                Text(
                  text = stringResource(R.string.video_not_interested_undo),
                  color = VynozaLavenderSoft,
                  fontWeight = FontWeight.Bold,
                )
              }
            }
          }
        }
      }

      if (actionError != null) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.92f),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
          modifier =
            Modifier
              .fillMaxWidth()
              .padding(end = 64.dp)
              .testTag("home_like_error_banner"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = actionError!!,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
            )
            IconButton(onClick = viewModel::clearActionError) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.dismiss),
                tint = MaterialTheme.colorScheme.onErrorContainer,
              )
            }
          }
        }
      }
    }

  }
}

@Composable
private fun HomeNewChallengeBanner(
  challenge: VynozaChallenge,
  onOpen: () -> Unit,
  onDismiss: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = VynozaSurfaceElevated.copy(alpha = 0.96f),
    border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f)),
    modifier = Modifier.fillMaxWidth().testTag("home_new_challenge_banner"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Column(
        modifier = Modifier.weight(1f).clickable(onClick = onOpen).padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Text(
          text = "NEW VYNOZA CHALLENGE",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaLavenderSoft,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = challenge.title,
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "${challenge.category} • Tap to explore",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      IconButton(
        onClick = onDismiss,
        modifier = Modifier.size(40.dp).testTag("home_dismiss_new_challenge_banner"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Close,
          contentDescription = "Dismiss new challenge",
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun HomeTopNavTab(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .clip(RoundedCornerShape(10.dp))
      .clickable(onClick = onClick)
      .minimumInteractiveComponentSize()
      .padding(horizontal = 10.dp, vertical = 8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.titleSmall.copy(
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
      ),
      color = if (selected) Color.White else Color.White.copy(alpha = 0.68f),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Box(
      modifier = Modifier
        .height(2.5.dp)
        .width(if (selected) 24.dp else 0.dp)
        .clip(RoundedCornerShape(99.dp))
        .background(if (selected) VynozaLavenderSoft else Color.Transparent)
    )
  }
}

@Composable
private fun HomeStoriesStrip(
  stories: List<StoryPost>,
  creatorProfiles: Map<String, UserPublicProfile>,
  onOpenStory: (StoryPost) -> Unit,
) {
  LazyRow(
    modifier = Modifier.fillMaxWidth().testTag("home_stories_strip"),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    items(stories, key = { "${it.authorId}_${it.id}" }) { story ->
      val profile = creatorProfiles[story.authorId]
      val label = profile?.username?.ifBlank { story.authorUsername } ?: story.authorUsername
      Row(
        modifier =
          Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(VynozaSurfaceElevated.copy(alpha = 0.85f))
            .border(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f), RoundedCornerShape(999.dp))
            .clickable { onOpenStory(story) }
            .minimumInteractiveComponentSize()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("home_story_chip_${story.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        VynozaCreatorAvatar(
          displayName = profile?.displayName ?: label,
          avatarUrl = profile?.avatarUrl,
          size = 22.dp,
        )
        Text(
          text = "@$label",
          style = MaterialTheme.typography.labelMedium,
          color = VynozaLavenderSoft,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
private fun HomeStoryViewerDialog(
  story: StoryPost,
  authorProfile: UserPublicProfile?,
  onOpenCreatorProfile: () -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val storyKey = story.sourceVideoId?.trim()?.takeIf { it.isNotEmpty() } ?: story.id
  val effectiveUrl =
    story.playbackUrl?.trim()?.takeIf { it.isNotBlank() }
      ?: VynozaVideoCache.resolveOfflineCachedUrl(context, storyKey)

  Dialog(
    onDismissRequest = onDismiss,
    properties =
      DialogProperties(
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false,
      ),
  ) {
    Box(
      modifier =
        Modifier
          .fillMaxSize()
          .background(VynozaObsidian)
          .testTag("home_story_viewer_dialog"),
    ) {
      if (effectiveUrl != null) {
        VynozaVideoPlayer(
          playbackUrl = effectiveUrl,
          isActive = true,
          videoId = storyKey,
          thumbnailUrl = resolveCloudinaryThumbnailUrl(effectiveUrl),
          muteButtonTopPadding = 64.dp,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        Column(
          modifier = Modifier.align(Alignment.Center).padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
            text = stringResource(R.string.video_offline_uncached_error),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
          )
        }
      }

      Row(
        modifier =
          Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          modifier =
            Modifier
              .weight(1f)
              .clip(RoundedCornerShape(999.dp))
              .background(VynozaObsidian.copy(alpha = 0.65f))
              .clickable(enabled = story.authorId.isNotBlank(), onClick = onOpenCreatorProfile)
              .minimumInteractiveComponentSize()
              .padding(horizontal = 10.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          VynozaCreatorAvatar(
            displayName = authorProfile?.displayName ?: story.authorUsername,
            avatarUrl = authorProfile?.avatarUrl,
            size = 28.dp,
          )
          Text(
            text = "@${authorProfile?.username?.ifBlank { story.authorUsername } ?: story.authorUsername} • 24h Story",
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (authorProfile?.verifiedOwner == true) {
            VynozaVerifiedBadge(size = 14.dp)
          }
        }
        IconButton(
          onClick = onDismiss,
          modifier =
            Modifier
              .size(48.dp)
              .clip(CircleShape)
              .background(VynozaObsidian.copy(alpha = 0.65f))
              .testTag("home_story_close_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.dismiss),
            tint = Color.White,
          )
        }
      }

      if (story.caption.isNotBlank()) {
        Text(
          text = story.caption,
          style = MaterialTheme.typography.bodyLarge,
          color = Color.White,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
          modifier =
            Modifier
              .align(Alignment.BottomStart)
              .navigationBarsPadding()
              .padding(horizontal = 18.dp, vertical = 20.dp),
        )
      }
    }
  }
}

@Composable
private fun VideoFeedCard(
  post: VideoPost,
  creatorProfile: UserPublicProfile?,
  playerPool: VynozaPlayerPool,
  isActive: Boolean,
  isOwnVideo: Boolean,
  isFollowingCreator: Boolean,
  isFollowInFlight: Boolean,
  onToggleFollow: () -> Unit,
  isLiked: Boolean,
  isLikeInFlight: Boolean,
  onToggleLike: () -> Unit,
  onDoubleTapLike: () -> Unit,
  onOpenComments: () -> Unit,
  isSaved: Boolean,
  isSaveInFlight: Boolean,
  onToggleSave: () -> Unit,
  onShare: () -> Unit,
  onOpenCreatorProfile: () -> Unit,
  videoDownloadEnabled: Boolean,
  isDownloading: Boolean,
  onDownloadRequest: (String?) -> Unit,
  onOpenActionsMenu: () -> Unit,
  onReport: (() -> Unit)? = null,
  startFeedMuted: Boolean = false,
  onResolvePlaybackMedia: (suspend (VideoPost) -> ProtectedPlaybackMedia?)? = null,
) {
  val context = LocalContext.current
  val directPlaybackUrl =
    post.playbackUrl?.trim()?.takeIf { it.isNotBlank() && post.deliveryType != "authenticated" }
  var resolvedPlaybackUrl by remember(post.id, directPlaybackUrl) {
    mutableStateOf(directPlaybackUrl ?: VynozaVideoCache.resolveOfflineCachedUrl(context, post.id))
  }
  var isResolvingPlayback by remember(post.id, directPlaybackUrl) {
    mutableStateOf(resolvedPlaybackUrl == null && post.canAttemptPlayback() && onResolvePlaybackMedia != null)
  }
  var offlineUncached by remember(post.id) { mutableStateOf(false) }
  var retryCounter by remember(post.id) { mutableStateOf(0) }
  var showLikeBurst by remember(post.id) { mutableStateOf(false) }
  var swipeLeftAccum by remember(post.id) { mutableFloatStateOf(0f) }

  LaunchedEffect(showLikeBurst) {
    if (showLikeBurst) {
      delay(650L)
      showLikeBurst = false
    }
  }

  LaunchedEffect(post.id, post.deliveryType, directPlaybackUrl, retryCounter) {
    if (directPlaybackUrl != null) {
      resolvedPlaybackUrl = directPlaybackUrl
      isResolvingPlayback = false
      offlineUncached = false
      return@LaunchedEffect
    }
    val cachedUrl = VynozaVideoCache.resolveOfflineCachedUrl(context, post.id)
    if (!VynozaVideoCache.isNetworkAvailable(context)) {
      resolvedPlaybackUrl = cachedUrl
      isResolvingPlayback = false
      offlineUncached = cachedUrl == null
      return@LaunchedEffect
    }
    if (!post.canAttemptPlayback() || onResolvePlaybackMedia == null) {
      resolvedPlaybackUrl = cachedUrl
      isResolvingPlayback = false
      offlineUncached = cachedUrl == null
      return@LaunchedEffect
    }
    isResolvingPlayback = cachedUrl == null
    offlineUncached = false
    val media = runCatching { onResolvePlaybackMedia(post) }.getOrNull()
    val netUrl = media?.playbackUrl?.trim()?.takeIf { it.isNotBlank() }
    resolvedPlaybackUrl = netUrl ?: cachedUrl
    isResolvingPlayback = false
    if (resolvedPlaybackUrl == null && !VynozaVideoCache.isNetworkAvailable(context)) {
      offlineUncached = true
    }
  }

  val playbackUrl = resolvedPlaybackUrl
  val offlineUncachedError = stringResource(R.string.video_offline_uncached_error)

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(
        Brush.verticalGradient(
          colors = listOf(VynozaSurfaceDeep, VynozaObsidian)
        )
      )
      .pointerInput(post.id, post.authorId) {
        detectHorizontalDragGestures(
          onDragStart = { swipeLeftAccum = 0f },
          onDragCancel = { swipeLeftAccum = 0f },
          onDragEnd = {
            if (swipeLeftAccum < -120f && post.authorId.isNotBlank()) {
              onOpenCreatorProfile()
            }
            swipeLeftAccum = 0f
          },
          onHorizontalDrag = { _, dragAmount ->
            if (dragAmount < 0f) {
              swipeLeftAccum += dragAmount
            }
          },
        )
      }
  ) {
    if (playbackUrl != null) {
      VynozaVideoPlayer(
        playbackUrl = playbackUrl,
        isActive = isActive,
        videoId = post.id,
        thumbnailUrl = resolveCloudinaryThumbnailUrl(playbackUrl),
        muteButtonTopPadding = 82.dp,
        initialMuted = startFeedMuted,
        playerPool = playerPool,
        poolSlotKey = "home_${post.id}",
        onDoubleTap = {
          showLikeBurst = true
          onDoubleTapLike()
        },
        onLongPress = onOpenActionsMenu,
        modifier = Modifier.fillMaxSize(),
      )
      Box(
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .fillMaxWidth()
          .height(240.dp)
          .background(
            Brush.verticalGradient(
              colors = listOf(
                Color.Transparent,
                VynozaObsidian.copy(alpha = 0.88f),
              )
            )
          )
      )
    } else if (isResolvingPlayback) {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = VynozaPurplePrimary)
      }
    } else {
      Column(
        modifier = Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Box(
          modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(VynozaPurplePrimary.copy(alpha = 0.2f)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.VideoLibrary,
            contentDescription = "Video post",
            tint = VynozaLavenderSoft,
            modifier = Modifier.size(34.dp),
          )
        }
        Text(
          text = if (offlineUncached) offlineUncachedError else "Video URL unavailable",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
        OutlinedButton(onClick = { retryCounter += 1 }) {
          Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text("Retry")
        }
      }
    }

    // Center double-tap heart burst feedback
    AnimatedVisibility(
      visible = showLikeBurst,
      enter = scaleIn(
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)
      ) + fadeIn(),
      exit = scaleOut() + fadeOut(),
      modifier = Modifier.align(Alignment.Center),
    ) {
      Icon(
        imageVector = Icons.Rounded.Favorite,
        contentDescription = stringResource(R.string.home_double_tap_liked),
        tint = VynozaRoseAccent.copy(alpha = 0.92f),
        modifier = Modifier.size(96.dp),
      )
    }

    // Bottom creator metadata + right-side vertical engagement rail
    Row(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.Bottom,
    ) {
      Column(
        modifier = Modifier.weight(1f).padding(end = 16.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Text(
            text = "@${post.authorUsername}",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = VynozaLavenderSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier =
              Modifier
                .weight(1f, fill = false)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = post.authorId.isNotBlank(), onClick = onOpenCreatorProfile)
                .minimumInteractiveComponentSize()
                .padding(vertical = 4.dp, horizontal = 2.dp)
                .testTag("home_creator_username_${post.id}"),
          )
          if (creatorProfile?.verifiedOwner == true) {
            VynozaVerifiedBadge(
              size = 16.dp,
              testTag = "home_creator_verified_badge_${post.id}",
            )
          }
        }
        if (post.caption.isNotBlank()) {
          Text(
            text = post.caption,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Text(
          text = stringResource(R.string.home_swipe_left_hint),
          style = MaterialTheme.typography.labelSmall,
          color = Color.White.copy(alpha = 0.55f),
        )
      }

      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        FeedCreatorFollowAvatar(
          videoId = post.id,
          creatorDisplayName = creatorProfile?.displayName ?: post.authorUsername,
          creatorUsername = post.authorUsername,
          avatarUrl = creatorProfile?.avatarUrl,
          isOwnVideo = isOwnVideo,
          isFollowing = isFollowingCreator,
          isInFlight = isFollowInFlight,
          onAvatarClick = onOpenCreatorProfile,
          onToggleFollow = onToggleFollow,
        )
        FeedLikeButton(
          videoId = post.id,
          likesCount = post.likesCount,
          isLiked = isLiked,
          isInFlight = isLikeInFlight,
          onClick = onToggleLike,
        )
        FeedCommentButton(
          videoId = post.id,
          commentsCount = post.commentsCount,
          onClick = onOpenComments,
        )
        FeedSaveButton(
          videoId = post.id,
          isSaved = isSaved,
          isInFlight = isSaveInFlight,
          onClick = onToggleSave,
        )
        FeedShareButton(
          videoId = post.id,
          sharesCount = post.sharesCount,
          onClick = onShare,
        )
      }
    }
  }
}
