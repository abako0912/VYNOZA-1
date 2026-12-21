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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Group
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.media.VideoDownloadHelper
import com.vynoza.app.data.media.VideoDownloadResult
import com.vynoza.app.data.service.ProtectedPlaybackMedia
import com.vynoza.app.ui.components.CommentsBottomSheet
import com.vynoza.app.ui.components.VynozaEmptyStateCard
import com.vynoza.app.ui.components.VynozaErrorCard
import com.vynoza.app.ui.components.VynozaVerifiedBadge
import com.vynoza.app.ui.components.VynozaVideoPlayer
import com.vynoza.app.ui.components.launchVideoShareSheet
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import kotlinx.coroutines.delay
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
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val feedState by viewModel.feedState.collectAsStateWithLifecycle()
  val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
  val shuffleEpoch by viewModel.shuffleEpoch.collectAsStateWithLifecycle()
  val likingVideoIds by viewModel.likingVideoIds.collectAsStateWithLifecycle()
  val savingVideoIds by viewModel.savingVideoIds.collectAsStateWithLifecycle()
  val followingUserIds by viewModel.followingUserIds.collectAsStateWithLifecycle()
  val actionError by viewModel.actionError.collectAsStateWithLifecycle()
  val commentsState by viewModel.commentsState.collectAsStateWithLifecycle()
  val shareUnavailableMsg = stringResource(R.string.share_unavailable)
  val downloadDisabledMsg = stringResource(R.string.home_download_disabled)
  val downloadStartedMsg = stringResource(R.string.home_download_started)
  val reportSubmittedMsg = stringResource(R.string.report_submitted_message)

  var downloadStatusBanner by remember { mutableStateOf<String?>(null) }
  var downloadingVideoIds by remember { mutableStateOf<Set<String>>(emptySet()) }
  var reportTargetVideo by remember { mutableStateOf<VideoPost?>(null) }
  var isSubmittingReport by remember { mutableStateOf(false) }
  var reportError by remember { mutableStateOf<String?>(null) }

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
      delay(3_200L)
      downloadStatusBanner = null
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

  val startVideoDownload: (VideoPost, String?) -> Unit = { post, resolvedUrl ->
    if (!videoDownloadEnabled) {
      downloadStatusBanner = downloadDisabledMsg
    } else if (post.id !in downloadingVideoIds) {
      downloadingVideoIds = downloadingVideoIds + post.id
      downloadStatusBanner = downloadStartedMsg
      scope.launch {
        val result = VideoDownloadHelper.downloadVideoToDevice(context, post, resolvedUrl)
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
              }
            }
          }
        } else {
          val pagerState = rememberPagerState(pageCount = { videos.size })

          LaunchedEffect(pagerState.currentPage, videos, selectedTab) {
            val activePost = videos.getOrNull(pagerState.currentPage)
            if (selectedTab == HomeFeedTab.FOR_YOU && activePost != null) {
              viewModel.markVideoViewed(activePost.id)
              viewModel.loadMoreForYouIfNeeded(
                currentPage = pagerState.currentPage,
                totalCount = videos.size,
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

          LaunchedEffect(selectedTab, videos.firstOrNull()?.id) {
            if (targetVideoId.isNullOrBlank() && selectedTab == HomeFeedTab.FOR_YOU && pagerState.currentPage >= videos.size) {
              pagerState.scrollToPage(0)
            }
          }

          VerticalPager(
            state = pagerState,
            key = { index -> videos[index].id },
            modifier = Modifier.fillMaxSize().testTag("home_vertical_feed"),
          ) { page ->
            val post = videos[page]
            val isOwnVideo = post.authorId == viewModel.actorUserId
            val creatorProfile =
              data.creatorProfiles[post.authorId] ?: if (isOwnVideo) data.currentUserProfile else null
            val isFollowingCreator = post.authorId in data.followedUserIds
            val isFollowInFlight = post.authorId in followingUserIds
            val isLiked = post.id in data.likedVideoIds
            val isLikeInFlight = post.id in likingVideoIds
            val isSaved = post.id in data.savedVideoIds
            val isSaveInFlight = post.id in savingVideoIds

            VideoFeedCard(
              post = post,
              creatorProfile = creatorProfile,
              isActive =
                isScreenVisible &&
                  pagerState.currentPage == page &&
                  commentsState.activeVideoId == null,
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
              videoDownloadEnabled = videoDownloadEnabled,
              isDownloading = post.id in downloadingVideoIds,
              onDownloadRequest = { resolvedUrl -> startVideoDownload(post, resolvedUrl) },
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
            onClick = { viewModel.selectTab(HomeFeedTab.DRAMA) },
            modifier = Modifier.testTag("home_tab_drama"),
          )
          HomeTopNavTab(
            label = stringResource(R.string.home_tab_community),
            selected = selectedTab == HomeFeedTab.COMMUNITY,
            onClick = { viewModel.selectTab(HomeFeedTab.COMMUNITY) },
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

      val bannerMessage = downloadStatusBanner
      if (bannerMessage != null) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceElevated.copy(alpha = 0.94f),
          border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.55f)),
          modifier = Modifier.fillMaxWidth().padding(end = 64.dp).testTag("home_download_banner"),
        ) {
          Text(
            text = bannerMessage,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaLavenderSoft,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          )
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
private fun VideoFeedCard(
  post: VideoPost,
  creatorProfile: UserPublicProfile?,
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
  onReport: (() -> Unit)? = null,
  startFeedMuted: Boolean = false,
  onResolvePlaybackMedia: (suspend (VideoPost) -> ProtectedPlaybackMedia?)? = null,
) {
  val directPlaybackUrl =
    post.playbackUrl?.trim()?.takeIf { it.isNotBlank() && post.deliveryType != "authenticated" }
  var resolvedPlaybackUrl by remember(post.id, directPlaybackUrl) { mutableStateOf(directPlaybackUrl) }
  var isResolvingPlayback by remember(post.id, directPlaybackUrl) {
    mutableStateOf(directPlaybackUrl == null && post.canAttemptPlayback() && onResolvePlaybackMedia != null)
  }
  var showLikeBurst by remember(post.id) { mutableStateOf(false) }
  var swipeLeftAccum by remember(post.id) { mutableFloatStateOf(0f) }

  LaunchedEffect(showLikeBurst) {
    if (showLikeBurst) {
      delay(650L)
      showLikeBurst = false
    }
  }

  LaunchedEffect(post.id, post.deliveryType, directPlaybackUrl) {
    if (directPlaybackUrl != null) {
      resolvedPlaybackUrl = directPlaybackUrl
      isResolvingPlayback = false
      return@LaunchedEffect
    }
    if (!post.canAttemptPlayback() || onResolvePlaybackMedia == null) {
      resolvedPlaybackUrl = null
      isResolvingPlayback = false
      return@LaunchedEffect
    }
    isResolvingPlayback = true
    val media = runCatching { onResolvePlaybackMedia(post) }.getOrNull()
    resolvedPlaybackUrl = media?.playbackUrl?.trim()?.takeIf { it.isNotBlank() }
    isResolvingPlayback = false
  }

  val playbackUrl = resolvedPlaybackUrl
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
        muteButtonTopPadding = 82.dp,
        initialMuted = startFeedMuted,
        onDoubleTap = {
          showLikeBurst = true
          onDoubleTapLike()
        },
        onLongPress = { onDownloadRequest(playbackUrl) },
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
        modifier = Modifier.align(Alignment.Center),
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
          text = "Video URL unavailable",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
        if (videoDownloadEnabled) {
          FeedDownloadIndicatorBadge(
            videoId = post.id,
            isDownloading = isDownloading,
            onClick = { onDownloadRequest(playbackUrl) },
          )
        }
        if (onReport != null) {
          FeedReportButton(
            videoId = post.id,
            onClick = onReport,
          )
        }
      }
    }
  }
}
