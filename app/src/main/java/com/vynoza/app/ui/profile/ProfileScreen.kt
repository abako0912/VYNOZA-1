package com.vynoza.app.ui.profile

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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.BuildConfig
import com.vynoza.app.R
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.update.AppUpdateUiState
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
import com.vynoza.app.ui.components.launchVideoShareSheet
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaVioletContainer
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.UsernameAvailabilityResult
import com.vynoza.app.data.repository.UsernameAvailabilityStatus
import com.vynoza.app.ui.auth.UsernameAvailabilityState
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaWarning
import com.vynoza.app.ui.update.ProfileAppUpdateCard
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ProfileScreen(
  viewModel: ProfileViewModel,
  onSignOut: () -> Unit,
  onOpenCreatorProfile: (String) -> Unit = {},
  onOpenSettings: () -> Unit = {},
  onOpenFollowersAccounts: () -> Unit = {},
  onOpenFollowingAccounts: () -> Unit = {},
  appUpdateState: AppUpdateUiState = AppUpdateUiState.Idle,
  currentAppVersionName: String = BuildConfig.VERSION_NAME,
  currentAppVersionCode: Int = BuildConfig.VERSION_CODE,
  onCheckForUpdates: () -> Unit = {},
  onOpenUpdateDialog: () -> Unit = {},
  isGuest: Boolean = false,
  onSignInClick: () -> Unit = {},
  moderationSource: ModerationSource? = null,
  modifier: Modifier = Modifier,
) {
  if (isGuest) {
    GuestProfileScreen(onSignInClick = onSignInClick, modifier = modifier)
    return
  }

  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val gridState = rememberLazyGridState()
  val profileState by viewModel.profileState.collectAsStateWithLifecycle()
  val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
  val editStatus by viewModel.editStatus.collectAsStateWithLifecycle()
  val likingVideoIds by viewModel.likingVideoIds.collectAsStateWithLifecycle()
  val savingVideoIds by viewModel.savingVideoIds.collectAsStateWithLifecycle()
  val repostingVideoIds by viewModel.repostingVideoIds.collectAsStateWithLifecycle()
  val publishingStoryVideoIds by viewModel.publishingStoryVideoIds.collectAsStateWithLifecycle()
  val actionError by viewModel.actionError.collectAsStateWithLifecycle()
  val commentsState by viewModel.commentsState.collectAsStateWithLifecycle()
  var showEditDialog by remember { mutableStateOf(false) }
  var selectedVideoId by remember { mutableStateOf<String?>(null) }
  var selectedVideoTab by remember { mutableStateOf<ProfileContentTab?>(null) }
  var downloadingVideoIds by remember { mutableStateOf<Set<String>>(emptySet()) }
  var statusBanner by remember { mutableStateOf<String?>(null) }
  var reportTargetVideo by remember { mutableStateOf<VideoPost?>(null) }
  var isSubmittingReport by remember { mutableStateOf(false) }
  var reportError by remember { mutableStateOf<String?>(null) }

  val shareUnavailableMsg = stringResource(R.string.share_unavailable)
  val downloadStartedMsg = stringResource(R.string.home_download_started)
  val downloadCreatorDisabledMsg = stringResource(R.string.video_download_creator_disabled)
  val repostAddedMsg = stringResource(R.string.video_repost_added)
  val repostRemovedMsg = stringResource(R.string.video_repost_removed)
  val storyAddedMsg = stringResource(R.string.video_story_added)
  val reportSubmittedMsg = stringResource(R.string.report_submitted_message)
  val notInterestedMsg = stringResource(R.string.video_not_interested_feedback)

  LaunchedEffect(statusBanner) {
    if (statusBanner != null) {
      delay(3_200L)
      statusBanner = null
    }
  }

  LaunchedEffect(Unit) {
    viewModel.refreshStaleAuthorProfiles()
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
              statusBanner = reportSubmittedMsg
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

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .padding(horizontal = 14.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .widthIn(max = 640.dp)
        .padding(top = 6.dp, bottom = 4.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = stringResource(R.string.profile_title),
        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onBackground,
      )
      Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onOpenSettings,
          modifier = Modifier.size(48.dp).testTag("profile_settings_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Settings,
            contentDescription = stringResource(R.string.settings_title),
            tint = VynozaLavenderSoft,
          )
        }
        IconButton(
          onClick = onSignOut,
          modifier = Modifier.size(48.dp).testTag("sign_out_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.Logout,
            contentDescription = stringResource(R.string.profile_sign_out),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }

    when (val state = profileState) {
      UiState.Loading -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(color = VynozaPurplePrimary)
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
        val profile = state.data.profile
        val videos = state.data.videos
        val savedVideos = state.data.savedVideos
        val repostedVideos = state.data.repostedVideos
        val likedVideoIds = state.data.likedVideoIds
        val savedVideoIds = state.data.savedVideoIds
        val repostedVideoIds = state.data.repostedVideoIds
        val creatorProfiles = state.data.creatorProfiles
        val allAvailableVideos = (videos + savedVideos + repostedVideos).distinctBy { it.id }
        val activePagerList =
          when (selectedVideoTab) {
            ProfileContentTab.VIDEOS -> videos
            ProfileContentTab.SAVED -> savedVideos
            ProfileContentTab.REPOSTS -> repostedVideos
            null -> emptyList()
          }
        val activeSelectedId = selectedVideoId?.takeIf { id -> activePagerList.any { it.id == id } }

        if (statusBanner != null) {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = VynozaSurfaceElevated,
            border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp).padding(bottom = 10.dp),
          ) {
            Text(
              text = statusBanner!!,
              style = MaterialTheme.typography.bodySmall,
              color = VynozaLavenderSoft,
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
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
                .testTag("profile_like_error_banner"),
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

        if (showEditDialog && profile != null) {
          EditProfileDialog(
            profile = profile,
            editStatus = editStatus,
            onDismiss = {
              viewModel.clearEditError()
              showEditDialog = false
            },
            onSave = { displayName, username, bio ->
              viewModel.saveProfile(displayName, username, bio) {
                showEditDialog = false
              }
            },
            onCheckAvailability = viewModel::checkUsernameAvailability,
          )
        }

        if (activeSelectedId != null) {
          ProfileVideoPagerOverlay(
            videos = activePagerList,
            initialVideoId = activeSelectedId,
            actorUserId = viewModel.actorUserId,
            creatorProfiles = creatorProfiles,
            fallbackCreatorProfile = profile,
            likedVideoIds = likedVideoIds,
            likingVideoIds = likingVideoIds,
            savedVideoIds = savedVideoIds,
            savingVideoIds = savingVideoIds,
            repostedVideoIds = repostedVideoIds,
            repostingVideoIds = repostingVideoIds,
            downloadingVideoIds = downloadingVideoIds,
            publishingStoryVideoIds = publishingStoryVideoIds,
            isGuest = false,
            hasOpenChildOverlay = commentsState.activeVideoId != null || reportTargetVideo != null,
            onDismiss = {
              selectedVideoId = null
              selectedVideoTab = null
            },
            onToggleLike = { post, currentlyLiked ->
              viewModel.toggleLike(
                video = post,
                currentlyLiked = currentlyLiked,
                currentUsername = profile?.username,
              )
            },
            onOpenComments = { post -> viewModel.openComments(post.id) },
            onToggleSave = { post, currentlySaved ->
              viewModel.toggleSave(video = post, currentlySaved = currentlySaved)
            },
            onShare = { post ->
              if (!launchVideoShareSheet(context, post)) {
                statusBanner = shareUnavailableMsg
              }
            },
            onToggleRepost = { post, currentlyReposted ->
              viewModel.toggleRepost(post, currentlyReposted = currentlyReposted) { nowReposted ->
                statusBanner = if (nowReposted) repostAddedMsg else repostRemovedMsg
              }
            },
            onDownload = { post, creatorAllowsDownload ->
              val isOwnVideo = post.authorId == viewModel.actorUserId
              if (!isOwnVideo && !creatorAllowsDownload) {
                statusBanner = downloadCreatorDisabledMsg
              } else if (post.id !in downloadingVideoIds) {
                downloadingVideoIds = downloadingVideoIds + post.id
                statusBanner = downloadStartedMsg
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
                  statusBanner =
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
              viewModel.addToStory(post) {
                statusBanner = storyAddedMsg
              }
            },
            onNotInterested = { post ->
              viewModel.markNotInterested(post.id)
              statusBanner = notInterestedMsg
            },
            onReport =
              if (moderationSource != null) {
                { post ->
                  if (post.authorId != viewModel.actorUserId) {
                    reportError = null
                    reportTargetVideo = post
                  }
                }
              } else null,
            onOpenCreatorProfile = { authorId ->
              if (authorId.isNotBlank() && authorId != viewModel.actorUserId) {
                selectedVideoId = null
                selectedVideoTab = null
                onOpenCreatorProfile(authorId)
              }
            },
            onResolvePlaybackMedia = viewModel::resolveVideoPlaybackMedia,
          )
        }

        val activeCommentVideo = allAvailableVideos.firstOrNull { it.id == commentsState.activeVideoId }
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
              if (authorId.isNotBlank() && authorId != viewModel.actorUserId) {
                viewModel.closeComments()
                selectedVideoId = null
                selectedVideoTab = null
                onOpenCreatorProfile(authorId)
              }
            },
            currentUserProfile = profile,
            creatorProfiles = creatorProfiles,
          )
        }

        LazyVerticalGrid(
          state = gridState,
          columns = GridCells.Fixed(3),
          modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).testTag("profile_grid"),
          contentPadding = PaddingValues(bottom = 24.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          item(span = { GridItemSpan(maxLineSpan) }) {
            ProfileHeaderCard(
              profile = profile,
              followersCount = state.data.followersCount,
              followingCount = state.data.followingCount,
              likesCount = videos.sumOf { it.likesCount },
              onFollowersClick = onOpenFollowersAccounts,
              onFollowingClick = onOpenFollowingAccounts,
              onEditClick = { showEditDialog = true },
              onSignOutClick = onSignOut,
            )
          }

          item(span = { GridItemSpan(maxLineSpan) }) {
            ProfileContentTabRow(
              selectedTab = selectedTab,
              videosCount = videos.size,
              savedCount = savedVideos.size,
              repostsCount = repostedVideos.size,
              onSelectTab = viewModel::selectTab,
            )
          }

          when (selectedTab) {
            ProfileContentTab.VIDEOS -> {
              if (videos.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                  Box(modifier = Modifier.padding(top = 12.dp)) {
                    VynozaEmptyStateCard(
                      icon = Icons.Rounded.Videocam,
                      title = stringResource(R.string.profile_empty_videos_title),
                      subtitle = stringResource(R.string.profile_empty_videos_subtitle),
                    )
                  }
                }
              } else {
                items(videos, key = { "my_${it.id}" }) { video ->
                  VynozaVideoThumbnailTile(
                    video = video,
                    isLiked = video.id in likedVideoIds,
                    onClick = {
                      if (video.canAttemptPlayback()) {
                        selectedVideoTab = ProfileContentTab.VIDEOS
                        selectedVideoId = video.id
                      }
                    },
                    creatorAvatarUrl = profile?.avatarUrl,
                    creatorDisplayName = profile?.displayName ?: video.authorUsername,
                    creatorUsername = profile?.username ?: video.authorUsername,
                    creatorVerified = profile?.verifiedOwner == true,
                    showCreatorBadge = true,
                    avatarTag = "profile_video_avatar_${video.id}",
                    onResolvePlaybackMedia = viewModel::resolveVideoPlaybackMedia,
                  )
                }
              }
            }

            ProfileContentTab.SAVED -> {
              if (savedVideos.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                  Box(modifier = Modifier.padding(top = 12.dp)) {
                    VynozaEmptyStateCard(
                      icon = Icons.Rounded.Bookmark,
                      title = stringResource(R.string.profile_empty_saved_title),
                      subtitle = stringResource(R.string.profile_empty_saved_subtitle),
                    )
                  }
                }
              } else {
                items(savedVideos, key = { "saved_${it.id}" }) { video ->
                  val savedCreatorProfile =
                    creatorProfiles[video.authorId]
                      ?: if (video.authorId == viewModel.actorUserId) profile else null
                  ProfileSavedVideoTile(
                    video = video,
                    authorAvatarUrl = savedCreatorProfile?.avatarUrl,
                    authorDisplayName = savedCreatorProfile?.displayName ?: video.authorUsername,
                    authorUsername = savedCreatorProfile?.username?.ifBlank { video.authorUsername } ?: video.authorUsername,
                    isAuthorVerified = savedCreatorProfile?.verifiedOwner == true,
                    isRemoving = video.id in savingVideoIds,
                    onRemoveClick = {
                      viewModel.toggleSave(video = video, currentlySaved = true)
                    },
                    onClick = {
                      if (video.canAttemptPlayback()) {
                        selectedVideoTab = ProfileContentTab.SAVED
                        selectedVideoId = video.id
                      }
                    },
                  )
                }
              }
            }

            ProfileContentTab.REPOSTS -> {
              if (repostedVideos.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                  Box(modifier = Modifier.padding(top = 12.dp)) {
                    VynozaEmptyStateCard(
                      icon = Icons.Rounded.Repeat,
                      title = stringResource(R.string.profile_empty_reposts_title),
                      subtitle = stringResource(R.string.profile_empty_reposts_subtitle),
                    )
                  }
                }
              } else {
                items(repostedVideos, key = { "repost_${it.id}" }) { video ->
                  val repostCreatorProfile =
                    creatorProfiles[video.authorId]
                      ?: if (video.authorId == viewModel.actorUserId) profile else null
                  VynozaVideoThumbnailTile(
                    video = video,
                    isLiked = video.id in likedVideoIds,
                    onClick = {
                      if (video.canAttemptPlayback()) {
                        selectedVideoTab = ProfileContentTab.REPOSTS
                        selectedVideoId = video.id
                      }
                    },
                    tileTag = "profile_repost_tile_${video.id}",
                    creatorAvatarUrl = repostCreatorProfile?.avatarUrl,
                    creatorDisplayName = repostCreatorProfile?.displayName ?: video.authorUsername,
                    creatorUsername = repostCreatorProfile?.username?.ifBlank { video.authorUsername } ?: video.authorUsername,
                    creatorVerified = repostCreatorProfile?.verifiedOwner == true,
                    showCreatorBadge = true,
                    avatarTag = "profile_repost_avatar_${video.id}",
                    onResolvePlaybackMedia = viewModel::resolveVideoPlaybackMedia,
                  )
                }
              }
            }
          }

          item(span = { GridItemSpan(maxLineSpan) }) {
            ProfileAppUpdateCard(
              currentVersionName = currentAppVersionName,
              currentVersionCode = currentAppVersionCode,
              updateState = appUpdateState,
              onCheckForUpdates = onCheckForUpdates,
              onOpenUpdateDialog = onOpenUpdateDialog,
              modifier = Modifier.padding(top = 8.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ProfileHeaderCard(
  profile: UserPublicProfile?,
  followersCount: Long,
  followingCount: Long,
  likesCount: Long,
  onFollowersClick: () -> Unit,
  onFollowingClick: () -> Unit,
  onEditClick: () -> Unit,
  onSignOutClick: () -> Unit,
) {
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
            displayName = profile?.displayName ?: "Vynoza",
            avatarUrl = profile?.avatarUrl,
            size = 56.dp,
            modifier = Modifier.testTag("profile_header_avatar"),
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
              text = profile?.displayName ?: "Setting up profile...",
              style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false),
            )
          }
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = "@${profile?.username ?: "vynoza"}",
              style = MaterialTheme.typography.bodySmall,
              color = VynozaLavenderSoft,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false).testTag("profile_username"),
            )
            if (profile != null && profile.verifiedOwner) {
              VynozaVerifiedBadge(
                size = 15.dp,
                testTag = "profile_verified_badge",
              )
            }
          }
          val bioText = profile?.bio?.takeIf { it.isNotBlank() }
          if (bioText != null) {
            Text(
              text = bioText,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        CompactProfileStat(
          count = followersCount,
          label = stringResource(R.string.profile_followers),
          onClick = onFollowersClick,
          modifier = Modifier.weight(1f).testTag("profile_followers_count"),
        )
        CompactProfileStat(
          count = followingCount,
          label = stringResource(R.string.profile_following),
          onClick = onFollowingClick,
          modifier = Modifier.weight(1f).testTag("profile_following_count"),
        )
        CompactProfileStat(
          count = likesCount,
          label = stringResource(R.string.profile_likes),
          onClick = null,
          modifier = Modifier.weight(1f).testTag("profile_likes_count"),
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(
          onClick = onEditClick,
          enabled = profile != null,
          shape = RoundedCornerShape(12.dp),
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
          modifier = Modifier.weight(1f).height(48.dp).testTag("edit_profile_button"),
        ) {
          Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.size(6.dp))
          Text(
            text = stringResource(R.string.profile_edit),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
          )
        }
        OutlinedButton(
          onClick = onSignOutClick,
          shape = RoundedCornerShape(12.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
          modifier = Modifier.height(48.dp),
        ) {
          Text(
            text = stringResource(R.string.profile_sign_out),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
          )
        }
      }
    }
  }
}

@Composable
private fun CompactProfileStat(
  count: Long,
  label: String,
  onClick: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  val clickableModifier =
    if (onClick != null) {
      Modifier
        .clip(RoundedCornerShape(10.dp))
        .clickable(onClick = onClick)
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

@Composable
private fun ProfileContentTabRow(
  selectedTab: ProfileContentTab,
  videosCount: Int,
  savedCount: Int,
  repostsCount: Int,
  onSelectTab: (ProfileContentTab) -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = VynozaSurfaceDeep,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(3.dp),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      ProfileContentTabItem(
        label = "${stringResource(R.string.profile_tab_videos)} ($videosCount)",
        selected = selectedTab == ProfileContentTab.VIDEOS,
        onClick = { onSelectTab(ProfileContentTab.VIDEOS) },
        modifier = Modifier.weight(1f).testTag("profile_tab_videos"),
      )
      ProfileContentTabItem(
        label = "${stringResource(R.string.profile_tab_saved)} ($savedCount)",
        selected = selectedTab == ProfileContentTab.SAVED,
        onClick = { onSelectTab(ProfileContentTab.SAVED) },
        modifier = Modifier.weight(1f).testTag("profile_tab_saved"),
      )
      ProfileContentTabItem(
        label = "${stringResource(R.string.profile_tab_reposts)} ($repostsCount)",
        selected = selectedTab == ProfileContentTab.REPOSTS,
        onClick = { onSelectTab(ProfileContentTab.REPOSTS) },
        modifier = Modifier.weight(1f).testTag("profile_tab_reposts"),
      )
    }
  }
}

@Composable
private fun ProfileContentTabItem(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(12.dp),
    color = if (selected) VynozaPurplePrimary else VynozaSurfaceDeep,
    modifier = modifier.height(48.dp),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelLarge.copy(
          fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        ),
        color =
          if (selected) MaterialTheme.colorScheme.onPrimary
          else MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun ProfileSavedVideoTile(
  video: VideoPost,
  authorAvatarUrl: String?,
  authorDisplayName: String,
  authorUsername: String,
  isAuthorVerified: Boolean = false,
  isRemoving: Boolean,
  onRemoveClick: () -> Unit,
  onClick: () -> Unit,
) {
  val hasPlayback = video.canAttemptPlayback()
  val removeLabel = stringResource(R.string.unsave_video)
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = VynozaSurfaceDeep,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier =
      Modifier
        .fillMaxWidth()
        .aspectRatio(9f / 14f)
        .clickable(enabled = hasPlayback, onClick = onClick)
        .testTag("profile_saved_tile_${video.id}"),
  ) {
    Box(modifier = Modifier.fillMaxSize().padding(8.dp)) {
      IconButton(
        onClick = onRemoveClick,
        enabled = !isRemoving,
        modifier =
          Modifier
            .align(Alignment.TopEnd)
            .size(48.dp)
            .semantics { contentDescription = removeLabel }
            .testTag("profile_remove_saved_${video.id}"),
      ) {
        Box(
          modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(VynozaObsidian.copy(alpha = 0.72f)),
          contentAlignment = Alignment.Center,
        ) {
          if (isRemoving) {
            CircularProgressIndicator(
              modifier = Modifier.size(16.dp),
              strokeWidth = 2.dp,
              color = VynozaWarning,
            )
          } else {
            Icon(
              imageVector = Icons.Rounded.Bookmark,
              contentDescription = null,
              tint = VynozaWarning,
              modifier = Modifier.size(18.dp),
            )
          }
        }
      }

      Box(
        modifier = Modifier
          .align(Alignment.Center)
          .size(40.dp)
          .background(VynozaVioletContainer, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.VideoLibrary,
          contentDescription = video.caption,
          tint = VynozaLavenderSoft,
        )
      }

      Column(
        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          VynozaCreatorAvatar(
            displayName = authorDisplayName,
            avatarUrl = authorAvatarUrl,
            size = 18.dp,
            modifier = Modifier.testTag("profile_saved_avatar_${video.id}"),
          )
          Text(
            text = "@$authorUsername",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = VynozaLavenderSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (isAuthorVerified) {
            VynozaVerifiedBadge(
              size = 12.dp,
              testTag = "profile_saved_verified_badge_${video.id}",
            )
          }
        }
        Text(
          text = video.caption.ifBlank { "Saved clip" },
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}

@Composable
internal fun EditProfileDialog(
  profile: UserPublicProfile,
  editStatus: EditProfileStatus,
  onDismiss: () -> Unit,
  onSave: (displayName: String, username: String, bio: String) -> Unit,
  onCheckAvailability: (suspend (String) -> UsernameAvailabilityResult)? = null,
) {
  var displayName by remember(profile) { mutableStateOf(profile.displayName) }
  var username by remember(profile) { mutableStateOf(profile.username) }
  var bio by remember(profile) { mutableStateOf(profile.bio) }
  val normalizedInitial = remember(profile.username) {
    UserRepository.normalizeUsername(profile.username)
  }
  var availabilityState by remember(profile) {
    mutableStateOf<UsernameAvailabilityState>(UsernameAvailabilityState.Idle)
  }

  val coroutineScope = rememberCoroutineScope()
  var checkJob by remember { mutableStateOf<Job?>(null) }

  fun handleUsernameChange(newVal: String) {
    val clean = newVal.take(30)
    username = clean
    val normalized = UserRepository.normalizeUsername(clean)
    if (normalized == normalizedInitial) {
      checkJob?.cancel()
      availabilityState = UsernameAvailabilityState.Available(normalized, "Your current username")
      return
    }
    if (normalized.length !in 3..30 || !Regex("^[a-z0-9_.]+$").matches(normalized)) {
      checkJob?.cancel()
      availabilityState =
        UsernameAvailabilityState.Invalid("3-30 lowercase letters, numbers, underscores, or dots")
      return
    }
    availabilityState = UsernameAvailabilityState.Checking
    checkJob?.cancel()
    checkJob =
      coroutineScope.launch {
        delay(300)
        val result = onCheckAvailability?.invoke(normalized)
        val state =
          when (result?.status) {
            UsernameAvailabilityStatus.AVAILABLE ->
              UsernameAvailabilityState.Available(normalized, result.message ?: "Available")
            UsernameAvailabilityStatus.TAKEN ->
              UsernameAvailabilityState.Taken(normalized, result.message ?: "Already taken")
            UsernameAvailabilityStatus.INVALID_FORMAT ->
              UsernameAvailabilityState.Invalid(
                result.message ?: "3-30 lowercase letters, numbers, underscores, or dots"
              )
            null -> UsernameAvailabilityState.Available(normalized, "Available")
          }
        if (UserRepository.normalizeUsername(username) == normalized) {
          availabilityState = state
        }
      }
  }

  AlertDialog(
    onDismissRequest = { if (!editStatus.isSaving) onDismiss() },
    containerColor = VynozaSurfaceElevated,
    title = { Text(stringResource(R.string.profile_edit)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
          value = displayName,
          onValueChange = { displayName = it.take(50) },
          label = { Text("Display Name") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("edit_display_name_input"),
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          OutlinedTextField(
            value = username,
            onValueChange = ::handleUsernameChange,
            label = { Text("Username") },
            prefix = { Text("@", color = VynozaLavenderSoft) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("edit_username_input"),
          )
          when (val avail = availabilityState) {
            is UsernameAvailabilityState.Available -> {
              Text(
                text = avail.message,
                style = MaterialTheme.typography.bodySmall,
                color = VynozaSuccess,
                modifier = Modifier.padding(start = 8.dp).testTag("edit_username_feedback"),
              )
            }
            is UsernameAvailabilityState.Taken -> {
              Text(
                text = "Already taken",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 8.dp).testTag("edit_username_feedback"),
              )
            }
            is UsernameAvailabilityState.Invalid -> {
              Text(
                text = avail.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp).testTag("edit_username_feedback"),
              )
            }
            is UsernameAvailabilityState.Checking -> {
              Text(
                text = "Checking availability...",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaLavenderSoft,
                modifier = Modifier.padding(start = 8.dp).testTag("edit_username_feedback"),
              )
            }
            UsernameAvailabilityState.Idle -> Unit
          }
        }
        OutlinedTextField(
          value = bio,
          onValueChange = { bio = it.take(200) },
          label = { Text("Bio") },
          maxLines = 3,
          modifier = Modifier.fillMaxWidth().testTag("edit_bio_input"),
        )
        if (editStatus.errorMessage != null) {
          Text(
            text = editStatus.errorMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
          )
        }
      }
    },
    confirmButton = {
      val isUsernameValid =
        availabilityState !is UsernameAvailabilityState.Taken &&
        availabilityState !is UsernameAvailabilityState.Invalid &&
        availabilityState !is UsernameAvailabilityState.Checking
      Button(
        onClick = { onSave(displayName, UserRepository.normalizeUsername(username), bio) },
        enabled = !editStatus.isSaving && isUsernameValid,
        colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
        modifier = Modifier.testTag("save_profile_button"),
      ) {
        if (editStatus.isSaving) {
          CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
          Text(stringResource(R.string.profile_save))
        }
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !editStatus.isSaving) {
        Text(stringResource(R.string.profile_cancel))
      }
    },
  )
}

@Composable
fun GuestProfileScreen(
  onSignInClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .padding(horizontal = 24.dp, vertical = 32.dp)
      .testTag("profile_guest_screen"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Surface(
      shape = CircleShape,
      color = VynozaPurplePrimary.copy(alpha = 0.2f),
      modifier = Modifier.size(96.dp),
      border = BorderStroke(2.dp, VynozaPurplePrimary),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = Icons.Rounded.Person,
          contentDescription = null,
          tint = VynozaLavenderSoft,
          modifier = Modifier.size(48.dp),
        )
      }
    }
    Spacer(modifier = Modifier.height(16.dp))
    Text(
      text = "Guest Explorer",
      style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
      color = MaterialTheme.colorScheme.onBackground,
    )
    Text(
      text = "@guest",
      style = MaterialTheme.typography.bodyMedium,
      color = VynozaLavenderSoft,
    )
    Spacer(modifier = Modifier.height(24.dp))
    Surface(
      modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp),
      shape = RoundedCornerShape(20.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
    ) {
      Column(
        modifier = Modifier.padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        Text(
          text = "Sign in or create a free VYNOZA account to like videos, follow creators, upload content, and send private messages.",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
        Button(
          onClick = onSignInClick,
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(
            containerColor = VynozaPurplePrimary,
            contentColor = Color.White,
          ),
          modifier = Modifier.fillMaxWidth().height(50.dp).testTag("profile_guest_signin_button"),
        ) {
          Text("Sign In or Create Account", style = MaterialTheme.typography.titleMedium)
        }
      }
    }
  }
}

