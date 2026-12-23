package com.vynoza.app.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.media.VideoDownloadHelper
import com.vynoza.app.data.media.VideoDownloadResult
import com.vynoza.app.data.moderation.ModerationSource
import com.vynoza.app.data.moderation.ReportTargetType
import com.vynoza.app.data.service.ProtectedPlaybackMedia
import com.vynoza.app.ui.components.CommentsBottomSheet
import com.vynoza.app.ui.components.ProfileVideoPagerOverlay
import com.vynoza.app.ui.components.ReportContentDialog
import com.vynoza.app.ui.components.VynozaCreatorAvatar
import com.vynoza.app.ui.components.VynozaVerifiedBadge
import com.vynoza.app.ui.components.VynozaEmptyStateCard
import com.vynoza.app.ui.components.VynozaErrorCard
import com.vynoza.app.ui.components.VynozaStatPill
import com.vynoza.app.ui.components.VynozaVideoThumbnailTile
import com.vynoza.app.ui.components.launchProfileShareSheet
import com.vynoza.app.ui.components.launchVideoShareSheet
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaSuccess
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
fun PublicProfileScreen(
  viewModel: PublicProfileViewModel,
  onBack: () -> Unit,
  onOpenCreatorProfile: (String) -> Unit = {},
  onOpenFollowers: (String) -> Unit = {},
  onOpenFollowing: (String) -> Unit = {},
  onOpenChat: (conversationId: String, peerUserId: String) -> Unit = { _, _ -> },
  moderationSource: ModerationSource? = null,
  isGuest: Boolean = false,
  onRequireAuth: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val profileState by viewModel.publicProfileState.collectAsStateWithLifecycle()
  val isFollowInFlight by viewModel.isFollowInFlight.collectAsStateWithLifecycle()
  val isBlockInFlight by viewModel.isBlockInFlight.collectAsStateWithLifecycle()
  val isOpeningChat by viewModel.isOpeningChat.collectAsStateWithLifecycle()
  val likingVideoIds by viewModel.likingVideoIds.collectAsStateWithLifecycle()
  val savingVideoIds by viewModel.savingVideoIds.collectAsStateWithLifecycle()
  val repostingVideoIds by viewModel.repostingVideoIds.collectAsStateWithLifecycle()
  val publishingStoryVideoIds by viewModel.publishingStoryVideoIds.collectAsStateWithLifecycle()
  val actionError by viewModel.actionError.collectAsStateWithLifecycle()
  val commentsState by viewModel.commentsState.collectAsStateWithLifecycle()
  var selectedVideoId by remember { mutableStateOf<String?>(null) }
  var downloadingVideoIds by remember { mutableStateOf<Set<String>>(emptySet()) }
  var showOptionsMenu by remember { mutableStateOf(false) }
  var showBlockConfirmDialog by remember { mutableStateOf(false) }
  var showReportDialog by remember { mutableStateOf(false) }
  var reportTargetVideo by remember { mutableStateOf<VideoPost?>(null) }
  var isSubmittingReport by remember { mutableStateOf(false) }
  var reportError by remember { mutableStateOf<String?>(null) }
  var reportSuccessMessage by remember { mutableStateOf<String?>(null) }

  val shareProfileUnavailableMsg = stringResource(R.string.share_profile_unavailable)
  val shareVideoUnavailableMsg = stringResource(R.string.share_unavailable)
  val reportSubmittedMsg = stringResource(R.string.report_submitted_message)
  val downloadStartedMsg = stringResource(R.string.home_download_started)
  val downloadCreatorDisabledMsg = stringResource(R.string.video_download_creator_disabled)
  val repostAddedMsg = stringResource(R.string.video_repost_added)
  val repostRemovedMsg = stringResource(R.string.video_repost_removed)
  val storyAddedMsg = stringResource(R.string.video_story_added)
  val notInterestedMsg = stringResource(R.string.video_not_interested_feedback)
  val successData = (profileState as? UiState.Success)?.data
  val selectedVideo = successData?.videos?.firstOrNull { it.id == selectedVideoId }

  LaunchedEffect(reportSuccessMessage) {
    if (reportSuccessMessage != null) {
      delay(3_200L)
      reportSuccessMessage = null
    }
  }

  BackHandler(
    enabled = commentsState.activeVideoId == null && selectedVideo == null && !showReportDialog && reportTargetVideo == null,
    onBack = onBack,
  )

  if (showReportDialog && successData != null && moderationSource != null) {
    ReportContentDialog(
      targetType = ReportTargetType.USER,
      targetLabel = "@${successData.profile.username}",
      isSubmitting = isSubmittingReport,
      errorMessage = reportError,
      onSubmit = { reason, details ->
        isSubmittingReport = true
        reportError = null
        scope.launch {
          moderationSource.submitReport(
            targetType = ReportTargetType.USER,
            targetUserId = successData.profile.userId,
            reason = reason,
            details = details,
          ).onSuccess {
            isSubmittingReport = false
            showReportDialog = false
            reportSuccessMessage = reportSubmittedMsg
          }.onFailure { err ->
            isSubmittingReport = false
            reportError = err.localizedMessage ?: "Unable to submit report."
          }
        }
      },
      onDismiss = {
        if (!isSubmittingReport) {
          showReportDialog = false
          reportError = null
        }
      },
    )
  }

  reportTargetVideo?.let { targetVideo ->
    if (moderationSource != null) {
      ReportContentDialog(
        targetType = ReportTargetType.VIDEO,
        targetLabel = "@${targetVideo.authorUsername}'s video",
        isSubmitting = isSubmittingReport,
        errorMessage = reportError,
        onSubmit = { reason, details ->
          isSubmittingReport = true
          reportError = null
          scope.launch {
            moderationSource.submitReport(
              targetType = ReportTargetType.VIDEO,
              targetUserId = targetVideo.authorId,
              targetVideoId = targetVideo.id,
              reason = reason,
              details = details,
            ).onSuccess {
              isSubmittingReport = false
              reportTargetVideo = null
              reportSuccessMessage = reportSubmittedMsg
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

  if (showBlockConfirmDialog && successData != null) {
    AlertDialog(
      onDismissRequest = { if (!isBlockInFlight) showBlockConfirmDialog = false },
      containerColor = VynozaSurfaceElevated,
      modifier = Modifier.testTag("public_profile_block_confirm_dialog"),
      title = {
        Text(
          text = stringResource(R.string.public_profile_block_confirm_title, successData.profile.username),
          style = MaterialTheme.typography.titleLarge,
        )
      },
      text = {
        Text(
          text = stringResource(R.string.public_profile_block_confirm_body),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      },
      confirmButton = {
        Button(
          onClick = {
            showBlockConfirmDialog = false
            viewModel.blockTargetUser()
          },
          enabled = !isBlockInFlight,
          colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
          modifier = Modifier.testTag("public_profile_block_confirm_button"),
        ) {
          Text(stringResource(R.string.public_profile_block_user))
        }
      },
      dismissButton = {
        TextButton(onClick = { showBlockConfirmDialog = false }, enabled = !isBlockInFlight) {
          Text(stringResource(R.string.profile_cancel))
        }
      },
    )
  }

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .widthIn(max = 640.dp)
          .padding(top = 8.dp, bottom = 8.dp)
          .testTag("public_profile_top_bar"),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onBack,
        modifier = Modifier.size(48.dp).testTag("public_profile_back_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.public_profile_back),
          tint = MaterialTheme.colorScheme.onBackground,
        )
      }

      Row(
        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = successData?.profile?.let { "@${it.username}" }.orEmpty(),
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onBackground,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false).testTag("public_profile_top_handle"),
          textAlign = TextAlign.Center,
        )
        if (successData?.profile?.verifiedOwner == true) {
          Spacer(modifier = Modifier.width(5.dp))
          VynozaVerifiedBadge(
            size = 16.dp,
            testTag = "public_profile_top_verified_badge",
          )
        }
      }

      val currentProfile = successData?.profile
      if (currentProfile != null && successData != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          if (!successData.isBlocked) {
            IconButton(
              onClick = {
                if (!launchProfileShareSheet(context, currentProfile)) {
                  viewModel.showActionError(shareProfileUnavailableMsg)
                }
              },
              modifier = Modifier.size(48.dp).testTag("public_profile_share_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Share,
                contentDescription = stringResource(R.string.share_profile),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
          if (!successData.isOwnProfile) {
            Box {
              IconButton(
                onClick = { showOptionsMenu = true },
                modifier = Modifier.size(48.dp).testTag("public_profile_more_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.MoreVert,
                  contentDescription = stringResource(R.string.public_profile_more_options),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              DropdownMenu(
                expanded = showOptionsMenu,
                onDismissRequest = { showOptionsMenu = false },
              ) {
                DropdownMenuItem(
                  text = {
                    Text(
                      if (successData.isBlocked) {
                        stringResource(R.string.public_profile_unblock_user)
                      } else {
                        stringResource(R.string.public_profile_block_user)
                      }
                    )
                  },
                  onClick = {
                    showOptionsMenu = false
                    if (isGuest) {
                      onRequireAuth()
                    } else if (successData.isBlocked) {
                      viewModel.unblockTargetUser()
                    } else {
                      showBlockConfirmDialog = true
                    }
                  },
                  modifier = Modifier.testTag("public_profile_block_menu_item"),
                )
                if (moderationSource != null) {
                  DropdownMenuItem(
                    text = { Text(stringResource(R.string.report_account_action)) },
                    onClick = {
                      showOptionsMenu = false
                      if (isGuest) {
                        onRequireAuth()
                      } else {
                        reportError = null
                        showReportDialog = true
                      }
                    },
                    modifier = Modifier.testTag("public_profile_report_menu_item"),
                  )
                }
              }
            }
          }
        }
      } else {
        Spacer(modifier = Modifier.size(48.dp))
      }
    }

    when (val state = profileState) {
      UiState.Loading -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(
            color = VynozaPurplePrimary,
            modifier = Modifier.testTag("public_profile_loading"),
          )
        }
      }

      is UiState.Error -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          VynozaErrorCard(
            message = state.message,
            onRetry = viewModel::retry,
          )
        }
      }

      is UiState.Success -> {
        val data = state.data
        val profile = data.profile
        val videos = data.videos
        val gridState = rememberLazyGridState()

        LaunchedEffect(gridState, data.canLoadMore, data.isLoadingMore, videos.size) {
          snapshotFlow {
            val layoutInfo = gridState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible to layoutInfo.totalItemsCount
          }
            .map { (lastVisible, totalItems) ->
              totalItems > 0 && lastVisible >= totalItems - 3
            }
            .distinctUntilChanged()
            .collect { nearEnd ->
              if (nearEnd && data.canLoadMore && !data.isLoadingMore) {
                viewModel.loadMoreVideos()
              }
            }
        }

        if (!reportSuccessMessage.isNullOrBlank()) {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = VynozaSuccess.copy(alpha = 0.16f),
            border = BorderStroke(1.dp, VynozaSuccess.copy(alpha = 0.5f)),
            modifier =
              Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .padding(bottom = 10.dp)
                .testTag("public_profile_report_success_banner"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = reportSuccessMessage!!,
                style = MaterialTheme.typography.bodySmall,
                color = VynozaSuccess,
                modifier = Modifier.weight(1f),
              )
              IconButton(onClick = { reportSuccessMessage = null }) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = stringResource(R.string.dismiss),
                  tint = VynozaSuccess,
                )
              }
            }
          }
        }

        if (actionError != null) {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.9f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
            modifier =
              Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .padding(bottom = 10.dp)
                .testTag("public_profile_error_banner"),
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

        if (selectedVideo != null) {
          ProfileVideoPagerOverlay(
            videos = videos,
            initialVideoId = selectedVideo.id,
            actorUserId = viewModel.actorUserId,
            creatorProfiles = data.creatorProfiles,
            fallbackCreatorProfile = profile,
            likedVideoIds = data.likedVideoIds,
            likingVideoIds = likingVideoIds,
            savedVideoIds = data.savedVideoIds,
            savingVideoIds = savingVideoIds,
            repostedVideoIds = data.repostedVideoIds,
            repostingVideoIds = repostingVideoIds,
            downloadingVideoIds = downloadingVideoIds,
            publishingStoryVideoIds = publishingStoryVideoIds,
            isGuest = isGuest,
            hasOpenChildOverlay = commentsState.activeVideoId != null || reportTargetVideo != null,
            onRequireAuth = onRequireAuth,
            onDismiss = { selectedVideoId = null },
            onToggleLike = { post, currentlyLiked ->
              if (isGuest) {
                onRequireAuth()
              } else {
                viewModel.toggleLike(video = post, currentlyLiked = currentlyLiked)
              }
            },
            onOpenComments = { post ->
              if (isGuest) onRequireAuth() else viewModel.openComments(post.id)
            },
            onToggleSave = { post, currentlySaved ->
              if (isGuest) {
                onRequireAuth()
              } else {
                viewModel.toggleSave(video = post, currentlySaved = currentlySaved)
              }
            },
            onShare = { post ->
              if (!launchVideoShareSheet(context, post)) {
                viewModel.showActionError(shareVideoUnavailableMsg)
              }
            },
            onToggleRepost = { post, currentlyReposted ->
              if (isGuest) {
                onRequireAuth()
              } else {
                viewModel.toggleRepost(post, currentlyReposted = currentlyReposted) { nowReposted ->
                  reportSuccessMessage = if (nowReposted) repostAddedMsg else repostRemovedMsg
                }
              }
            },
            onDownload = { post, creatorAllowsDownload ->
              val isOwnVideo = post.authorId == viewModel.actorUserId
              if (!isOwnVideo && !creatorAllowsDownload) {
                reportSuccessMessage = downloadCreatorDisabledMsg
              } else if (post.id !in downloadingVideoIds) {
                downloadingVideoIds = downloadingVideoIds + post.id
                reportSuccessMessage = downloadStartedMsg
                scope.launch {
                  val authorizedResult =
                    if (post.deliveryType == "authenticated" || post.playbackUrl.isNullOrBlank() || !isOwnVideo) {
                      viewModel.resolveVideoDownloadMedia(post)
                    } else {
                      Result.success(
                        ProtectedPlaybackMedia(
                          playbackUrl = post.playbackUrl.orEmpty(),
                          deliveryType = post.deliveryType,
                          downloadAllowed = creatorAllowsDownload || isOwnVideo,
                        )
                      )
                    }
                  val dlResult =
                    authorizedResult.fold(
                      onSuccess = { media ->
                        VideoDownloadHelper.downloadVideoToDevice(
                          context = context,
                          post = post,
                          resolvedPlaybackUrl = media.playbackUrl,
                          creatorAllowsDownload = isOwnVideo || (creatorAllowsDownload && media.downloadAllowed),
                        )
                      },
                      onFailure = { err ->
                        VideoDownloadResult.Error(err.localizedMessage ?: downloadCreatorDisabledMsg)
                      },
                    )
                  downloadingVideoIds = downloadingVideoIds - post.id
                  reportSuccessMessage =
                    when (dlResult) {
                      is VideoDownloadResult.Success ->
                        context.getString(R.string.home_download_success, dlResult.locationLabel)
                      is VideoDownloadResult.Error ->
                        context.getString(R.string.home_download_failed, dlResult.message)
                    }
                }
              }
            },
            onAddToStory = { post ->
              if (isGuest) {
                onRequireAuth()
              } else {
                viewModel.addToStory(post) {
                  reportSuccessMessage = storyAddedMsg
                }
              }
            },
            onNotInterested = { post ->
              viewModel.markNotInterested(post.id)
              reportSuccessMessage = notInterestedMsg
            },
            onReport =
              if (moderationSource != null) {
                { post ->
                  if (isGuest) {
                    onRequireAuth()
                  } else if (post.authorId != viewModel.actorUserId) {
                    reportError = null
                    reportTargetVideo = post
                  }
                }
              } else null,
            onResolvePlaybackMedia = viewModel::resolveVideoPlaybackMedia,
          )
        }

        val activeCommentVideo = videos.firstOrNull { it.id == commentsState.activeVideoId }
        if (commentsState.activeVideoId != null) {
          CommentsBottomSheet(
            videoCommentsCount =
              activeCommentVideo?.commentsCount ?: commentsState.comments.size.toLong(),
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
              if (authorId.isNotBlank() && authorId != viewModel.targetUserId) {
                viewModel.closeComments()
                selectedVideoId = null
                onOpenCreatorProfile(authorId)
              }
            },
            currentUserProfile = data.currentUserProfile,
            creatorProfiles = data.creatorProfiles,
          )
        }

        if (data.isBlocked) {
          Box(
            modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).testTag("public_profile_blocked_card"),
            contentAlignment = Alignment.Center,
          ) {
            VynozaEmptyStateCard(
              icon = Icons.Rounded.Block,
              title = stringResource(R.string.public_profile_blocked_title, profile.username),
              subtitle = stringResource(R.string.public_profile_blocked_body),
              actionLabel = stringResource(R.string.public_profile_unblock_user),
              onActionClick = viewModel::unblockTargetUser,
            )
          }
        } else {
          LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(3),
            modifier =
              Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .testTag("public_profile_grid"),
            contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
              PublicProfileHeaderCard(
                data = data,
                isFollowInFlight = isFollowInFlight,
                isOpeningChat = isOpeningChat,
                onToggleFollow = {
                  if (isGuest) onRequireAuth() else viewModel.toggleFollow()
                },
                onMessageClick = {
                  if (isGuest) onRequireAuth() else viewModel.openDirectChat(onOpenChat)
                },
                onOpenFollowers = {
                  if (isGuest) onRequireAuth() else onOpenFollowers(profile.userId)
                },
                onOpenFollowing = {
                  if (isGuest) onRequireAuth() else onOpenFollowing(profile.userId)
                },
                onShareProfile = {
                  if (!launchProfileShareSheet(context, profile)) {
                    viewModel.showActionError(shareProfileUnavailableMsg)
                  }
                },
              )
            }

            if (data.isPrivateRestricted) {
              item(span = { GridItemSpan(maxLineSpan) }) {
                Box(modifier = Modifier.padding(top = 8.dp).testTag("public_profile_private_card")) {
                  VynozaEmptyStateCard(
                    icon = Icons.Rounded.Lock,
                    title = stringResource(R.string.public_profile_private_title),
                    subtitle = stringResource(R.string.public_profile_private_body, profile.username),
                  )
                }
              }
            } else {
              item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                  text = stringResource(R.string.public_profile_videos_section),
                  style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                  color = VynozaLavenderSoft,
                  modifier = Modifier.padding(vertical = 6.dp),
                )
              }

              if (videos.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                  Box(modifier = Modifier.padding(top = 8.dp).testTag("public_profile_empty_videos")) {
                    VynozaEmptyStateCard(
                      icon = Icons.Rounded.Videocam,
                      title = stringResource(R.string.public_profile_empty_videos_title),
                      subtitle =
                        stringResource(
                          R.string.public_profile_empty_videos_subtitle,
                          profile.username,
                        ),
                    )
                  }
                }
              } else {
                items(videos, key = { "pub_${it.id}" }) { video ->
                  VynozaVideoThumbnailTile(
                    video = video,
                    isLiked = video.id in data.likedVideoIds,
                    onClick = {
                      if (video.canAttemptPlayback()) {
                        selectedVideoId = video.id
                      }
                    },
                    tileTag = "public_profile_video_tile_${video.id}",
                    commentCountTag = "public_profile_tile_comment_count_${video.id}",
                    likeCountTag = "public_profile_tile_like_count_${video.id}",
                    viewsCountTag = "public_profile_tile_views_count_${video.id}",
                    creatorAvatarUrl = profile.avatarUrl,
                    creatorDisplayName = profile.displayName,
                    creatorUsername = profile.username,
                    creatorVerified = profile.verifiedOwner,
                    showCreatorBadge = true,
                    avatarTag = "public_profile_video_avatar_${video.id}",
                    onResolvePlaybackMedia = viewModel::resolveVideoPlaybackMedia,
                  )
                }
              }

              if (data.canLoadMore) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                  Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    contentAlignment = Alignment.Center,
                  ) {
                    OutlinedButton(
                      onClick = viewModel::loadMoreVideos,
                      enabled = !data.isLoadingMore,
                      shape = RoundedCornerShape(14.dp),
                      border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f)),
                      modifier = Modifier.height(48.dp).testTag("public_profile_load_more_button"),
                    ) {
                      if (data.isLoadingMore) {
                        CircularProgressIndicator(
                          modifier = Modifier.size(18.dp),
                          strokeWidth = 2.dp,
                          color = VynozaLavenderSoft,
                        )
                      } else {
                        Text(
                          text = stringResource(R.string.public_profile_load_more),
                          color = VynozaLavenderSoft,
                        )
                      }
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PublicProfileHeaderCard(
  data: PublicProfileUiData,
  isFollowInFlight: Boolean,
  isOpeningChat: Boolean,
  onToggleFollow: () -> Unit,
  onMessageClick: () -> Unit,
  onOpenFollowers: () -> Unit,
  onOpenFollowing: () -> Unit,
  onShareProfile: () -> Unit,
) {
  val profile = data.profile
  val likesCount = data.videos.sumOf { it.likesCount }
  Surface(
    shape = RoundedCornerShape(20.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .drawBehind {
          drawRect(
            brush = Brush.radialGradient(
              colors = listOf(
                VynozaPurplePrimary.copy(alpha = 0.2f),
                VynozaSurfaceElevated.copy(alpha = 0f),
              ),
              center = Offset(size.width * 0.2f, 0f),
              radius = size.maxDimension * 0.65f,
            )
          )
        }
        .padding(horizontal = 14.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Box(
          modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .border(
              width = 2.dp,
              brush = Brush.linearGradient(
                colors = listOf(VynozaPurplePrimary, VynozaRoseAccent, VynozaLavenderSoft),
              ),
              shape = CircleShape,
            )
            .padding(3.dp),
          contentAlignment = Alignment.Center,
        ) {
          VynozaCreatorAvatar(
            displayName = profile.displayName,
            avatarUrl = profile.avatarUrl,
            size = 56.dp,
            modifier = Modifier.testTag("public_profile_avatar"),
          )
        }

        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
          ) {
            Text(
              text = profile.displayName,
              style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false).testTag("public_profile_display_name"),
            )
            if (profile.verifiedOwner) {
              VynozaVerifiedBadge(
                size = 15.dp,
                testTag = "public_profile_verified_badge",
              )
            }
          }
          Text(
            text = "@${profile.username}",
            style = MaterialTheme.typography.bodySmall,
            color = VynozaLavenderSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("public_profile_username"),
          )
          val bioText = profile.bio.takeIf { it.isNotBlank() }
          if (bioText != null) {
            Text(
              text = bioText,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("public_profile_bio"),
            )
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val followersClickable = data.isOwnProfile || profile.showFollowersList
        val followingClickable = data.isOwnProfile || profile.showFollowingList
        CompactPublicProfileStat(
          count = data.followersCount,
          label = stringResource(R.string.profile_followers),
          onClick = if (followersClickable) onOpenFollowers else null,
          modifier = Modifier.weight(1f).testTag("public_profile_followers_count"),
        )
        CompactPublicProfileStat(
          count = profile.followingCount,
          label = stringResource(R.string.profile_following),
          onClick = if (followingClickable) onOpenFollowing else null,
          modifier = Modifier.weight(1f).testTag("public_profile_following_count"),
        )
        CompactPublicProfileStat(
          count = likesCount,
          label = stringResource(R.string.profile_likes),
          onClick = null,
          modifier = Modifier.weight(1f).testTag("public_profile_likes_count"),
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (!data.isOwnProfile) {
          if (data.isFollowing) {
            OutlinedButton(
              onClick = onToggleFollow,
              enabled = !isFollowInFlight,
              shape = RoundedCornerShape(12.dp),
              border = BorderStroke(1.dp, VynozaPurplePrimary),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
              modifier = Modifier.weight(1f).height(48.dp).testTag("public_profile_follow_button"),
            ) {
              Text(
                text = stringResource(R.string.following_state),
                color = VynozaLavenderSoft,
                maxLines = 1,
              )
            }
          } else {
            Button(
              onClick = onToggleFollow,
              enabled = !isFollowInFlight,
              shape = RoundedCornerShape(12.dp),
              colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
              modifier = Modifier.weight(1f).height(48.dp).testTag("public_profile_follow_button"),
            ) {
              Text(text = stringResource(R.string.follow), maxLines = 1)
            }
          }

          OutlinedButton(
            onClick = onMessageClick,
            enabled = !isOpeningChat,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f)),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            modifier = Modifier.weight(1f).height(48.dp).testTag("public_profile_message_button"),
          ) {
            if (isOpeningChat) {
              CircularProgressIndicator(
                color = VynozaLavenderSoft,
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
              )
            } else {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.Chat,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = VynozaLavenderSoft,
              )
              Spacer(modifier = Modifier.size(6.dp))
              Text(
                text = stringResource(R.string.public_profile_message_action),
                color = VynozaLavenderSoft,
                maxLines = 1,
              )
            }
          }

          OutlinedButton(
            onClick = onShareProfile,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.size(48.dp).testTag("public_profile_share_action"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Share,
              contentDescription = stringResource(R.string.share_label),
              modifier = Modifier.size(18.dp),
              tint = VynozaLavenderSoft,
            )
          }
        } else {
          OutlinedButton(
            onClick = onShareProfile,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("public_profile_share_action"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Share,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
              tint = VynozaLavenderSoft,
            )
            Spacer(modifier = Modifier.size(6.dp))
            Text(
              text = stringResource(R.string.share_label),
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun CompactPublicProfileStat(
  count: Long,
  label: String,
  onClick: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  val clickableModifier =
    if (onClick != null) {
      Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick)
    } else {
      Modifier
    }
  Column(
    modifier = modifier.then(clickableModifier).padding(vertical = 6.dp, horizontal = 4.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(1.dp),
  ) {
    Text(
      text = count.toString(),
      style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
      color = MaterialTheme.colorScheme.onSurface,
      maxLines = 1,
    )
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = 1,
    )
  }
}
