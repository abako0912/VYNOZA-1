package com.vynoza.app.ui.components

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.ui.AspectRatioFrameLayout
import com.vynoza.app.R
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.data.media.VynozaVideoCache
import com.vynoza.app.data.service.ProtectedPlaybackMedia
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaWarning
import kotlinx.coroutines.delay

@Composable
fun ProfileVideoPagerOverlay(
  videos: List<VideoPost>,
  initialVideoId: String,
  actorUserId: String,
  creatorProfiles: Map<String, UserPublicProfile>,
  fallbackCreatorProfile: UserPublicProfile? = null,
  likedVideoIds: Set<String>,
  likingVideoIds: Set<String>,
  savedVideoIds: Set<String>,
  savingVideoIds: Set<String>,
  repostedVideoIds: Set<String>,
  repostingVideoIds: Set<String>,
  downloadingVideoIds: Set<String>,
  publishingStoryVideoIds: Set<String>,
  isGuest: Boolean = false,
  hasOpenChildOverlay: Boolean = false,
  onRequireAuth: () -> Unit = {},
  onDismiss: () -> Unit,
  onToggleLike: (VideoPost, Boolean) -> Unit,
  onOpenComments: (VideoPost) -> Unit,
  onToggleSave: (VideoPost, Boolean) -> Unit,
  onShare: (VideoPost) -> Unit,
  onToggleRepost: (VideoPost, Boolean) -> Unit,
  onDownload: (VideoPost, Boolean) -> Unit,
  onAddToStory: (VideoPost) -> Unit,
  onNotInterested: ((VideoPost) -> Unit)? = null,
  onReport: ((VideoPost) -> Unit)? = null,
  onOpenCreatorProfile: ((String) -> Unit)? = null,
  onResolvePlaybackMedia: (suspend (VideoPost) -> ProtectedPlaybackMedia?)? = null,
) {
  if (videos.isEmpty()) return

  val context = LocalContext.current
  val initialIndex =
    remember(initialVideoId, videos) {
      videos.indexOfFirst { it.id == initialVideoId }.coerceAtLeast(0)
    }
  val pagerState =
    rememberPagerState(
      initialPage = initialIndex,
      pageCount = { videos.size },
    )
  val playerPool = remember { VynozaPlayerPool(context) }

  var activeActionsPost by remember { mutableStateOf<VideoPost?>(null) }
  var feedbackBanner by remember { mutableStateOf<String?>(null) }

  DisposableEffect(playerPool) {
    onDispose {
      playerPool.releaseAll()
    }
  }

  LaunchedEffect(feedbackBanner) {
    if (feedbackBanner != null) {
      delay(2_800L)
      feedbackBanner = null
    }
  }

  val isPausedForOverlay = activeActionsPost != null || hasOpenChildOverlay
  LaunchedEffect(isPausedForOverlay) {
    if (isPausedForOverlay) {
      playerPool.pauseAll()
    }
  }

  // Strictly preload ONLY currentPage + 1 in this profile's isolated list
  LaunchedEffect(pagerState.currentPage, videos, isPausedForOverlay) {
    if (isPausedForOverlay) return@LaunchedEffect
    val nextPost = videos.getOrNull(pagerState.currentPage + 1) ?: return@LaunchedEffect
    val directUrl =
      nextPost.playbackUrl?.trim()?.takeIf { it.isNotBlank() && nextPost.deliveryType != "authenticated" }
    val resolvedNextUrl =
      directUrl
        ?: VynozaVideoCache.resolveOfflineCachedUrl(context, nextPost.id)
        ?: runCatching { onResolvePlaybackMedia?.invoke(nextPost)?.playbackUrl }.getOrNull()
    if (!resolvedNextUrl.isNullOrBlank()) {
      VynozaVideoCache.prefetchNextVideo(
        context = context,
        videoId = nextPost.id,
        playbackUrl = resolvedNextUrl,
      )
      playerPool.prewarmNext(
        slotKey = "profile_pager_${nextPost.id}",
        videoId = nextPost.id,
        playbackUrl = resolvedNextUrl,
      )
    }
  }

  val linkCopiedText = stringResource(R.string.video_link_copied)
  val linkUnavailableText = stringResource(R.string.video_link_unavailable)
  val downloadDisabledText = stringResource(R.string.video_download_creator_disabled)

  Dialog(
    onDismissRequest = onDismiss,
    properties =
      DialogProperties(
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false,
      ),
  ) {
    BackHandler(enabled = activeActionsPost == null && !hasOpenChildOverlay) {
      onDismiss()
    }

    activeActionsPost?.let { menuPost ->
      val isOwnVideo = menuPost.authorId == actorUserId
      val creatorProfile =
        creatorProfiles[menuPost.authorId]
          ?: fallbackCreatorProfile?.takeIf { it.userId == menuPost.authorId || menuPost.authorId.isBlank() }
      val creatorAllowsDownload = isOwnVideo || (creatorProfile?.allowVideoDownloads ?: true)
      VideoActionsBottomSheet(
        post = menuPost,
        creatorDisplayName = creatorProfile?.displayName ?: menuPost.authorUsername,
        creatorUsername = creatorProfile?.username?.ifBlank { menuPost.authorUsername } ?: menuPost.authorUsername,
        creatorAvatarUrl = creatorProfile?.avatarUrl,
        creatorVerified = creatorProfile?.verifiedOwner == true,
        isOwnVideo = isOwnVideo,
        creatorAllowsDownload = creatorAllowsDownload,
        isCachedOffline = VynozaVideoCache.isVideoCached(context, menuPost.id),
        isReposted = menuPost.id in repostedVideoIds,
        isRepostInFlight = menuPost.id in repostingVideoIds,
        isSaved = menuPost.id in savedVideoIds,
        isSaveInFlight = menuPost.id in savingVideoIds,
        isDownloading = menuPost.id in downloadingVideoIds,
        isAddingToStory = menuPost.id in publishingStoryVideoIds,
        onToggleRepost = {
          if (isGuest) onRequireAuth() else onToggleRepost(menuPost, menuPost.id in repostedVideoIds)
        },
        onShare = { onShare(menuPost) },
        onCopyLink = {
          val copied = copyVideoLinkToClipboard(context, menuPost, isOwnVideo = isOwnVideo)
          feedbackBanner = if (copied) linkCopiedText else linkUnavailableText
        },
        onDownload = {
          if (!creatorAllowsDownload) {
            feedbackBanner = downloadDisabledText
          } else {
            onDownload(menuPost, creatorAllowsDownload)
          }
        },
        onAddToStory = {
          if (isGuest) onRequireAuth() else onAddToStory(menuPost)
        },
        onToggleSave = {
          if (isGuest) onRequireAuth() else onToggleSave(menuPost, menuPost.id in savedVideoIds)
        },
        onNotInterested =
          onNotInterested?.let { handler ->
            {
              handler(menuPost)
              if (videos.size <= 1) {
                onDismiss()
              }
            }
          },
        onReport =
          if (!isOwnVideo && onReport != null) {
            {
              if (isGuest) onRequireAuth() else onReport(menuPost)
            }
          } else null,
        onDismiss = { activeActionsPost = null },
      )
    }

    Box(
      modifier =
        Modifier
          .fillMaxSize()
          .background(VynozaObsidian)
          .testTag("profile_video_pager_overlay"),
    ) {
      VerticalPager(
        state = pagerState,
        beyondViewportPageCount = 1,
        key = { index -> videos[index].id },
        modifier = Modifier.fillMaxSize().testTag("profile_video_vertical_pager"),
      ) { page ->
        val post = videos[page]
        val isOwnVideo = post.authorId == actorUserId
        val creatorProfile =
          creatorProfiles[post.authorId]
            ?: fallbackCreatorProfile?.takeIf { it.userId == post.authorId || post.authorId.isBlank() }
        val isLiked = post.id in likedVideoIds
        val isLikeInFlight = post.id in likingVideoIds
        val isSaved = post.id in savedVideoIds
        val isSaveInFlight = post.id in savingVideoIds

        ProfileVideoPagerPage(
          post = post,
          creatorProfile = creatorProfile,
          playerPool = playerPool,
          isActive = pagerState.currentPage == page && !isPausedForOverlay,
          isOwnVideo = isOwnVideo,
          isLiked = isLiked,
          isLikeInFlight = isLikeInFlight,
          isSaved = isSaved,
          isSaveInFlight = isSaveInFlight,
          onDoubleTapLike = {
            if (isGuest) {
              onRequireAuth()
            } else if (!isLiked && !isLikeInFlight) {
              onToggleLike(post, false)
            }
          },
          onToggleLike = {
            if (isGuest) onRequireAuth() else onToggleLike(post, isLiked)
          },
          onOpenComments = {
            if (isGuest) onRequireAuth() else onOpenComments(post)
          },
          onToggleSave = {
            if (isGuest) onRequireAuth() else onToggleSave(post, isSaved)
          },
          onShare = { onShare(post) },
          onOpenActionsMenu = { activeActionsPost = post },
          onOpenCreatorProfile = {
            if (onOpenCreatorProfile != null && post.authorId.isNotBlank() && post.authorId != actorUserId) {
              onDismiss()
              onOpenCreatorProfile(post.authorId)
            }
          },
          onResolvePlaybackMedia = onResolvePlaybackMedia,
        )
      }

      // Top bar with Back + position indicator
      Column(
        modifier =
          Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .background(
              Brush.verticalGradient(
                colors = listOf(
                  VynozaObsidian.copy(alpha = 0.8f),
                  Color.Transparent,
                )
              )
            )
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = onDismiss,
            modifier =
              Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(VynozaObsidian.copy(alpha = 0.55f))
                .testTag("profile_player_back_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = stringResource(R.string.profile_player_back_cd),
              tint = Color.White,
            )
          }

          Surface(
            shape = RoundedCornerShape(999.dp),
            color = VynozaObsidian.copy(alpha = 0.6f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
          ) {
            Text(
              text = "${pagerState.currentPage + 1} / ${videos.size}",
              style = MaterialTheme.typography.labelMedium,
              color = VynozaLavenderSoft,
              modifier =
                Modifier
                  .padding(horizontal = 12.dp, vertical = 6.dp)
                  .testTag("profile_player_position_badge"),
            )
          }

          Spacer(modifier = Modifier.size(48.dp))
        }

        if (feedbackBanner != null) {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = VynozaSurfaceElevated.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth().testTag("profile_player_feedback_banner"),
          ) {
            Text(
              text = feedbackBanner!!,
              style = MaterialTheme.typography.bodySmall,
              color = VynozaLavenderSoft,
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ProfileVideoPagerPage(
  post: VideoPost,
  creatorProfile: UserPublicProfile?,
  playerPool: VynozaPlayerPool,
  isActive: Boolean,
  isOwnVideo: Boolean,
  isLiked: Boolean,
  isLikeInFlight: Boolean,
  isSaved: Boolean,
  isSaveInFlight: Boolean,
  onDoubleTapLike: () -> Unit,
  onToggleLike: () -> Unit,
  onOpenComments: () -> Unit,
  onToggleSave: () -> Unit,
  onShare: () -> Unit,
  onOpenActionsMenu: () -> Unit,
  onOpenCreatorProfile: () -> Unit,
  onResolvePlaybackMedia: (suspend (VideoPost) -> ProtectedPlaybackMedia?)?,
) {
  val context = LocalContext.current
  val directUrl =
    post.playbackUrl?.trim()?.takeIf { it.isNotBlank() && post.deliveryType != "authenticated" }
  var resolvedUrl by remember(post.id, directUrl) {
    mutableStateOf(directUrl ?: VynozaVideoCache.resolveOfflineCachedUrl(context, post.id))
  }
  var isResolving by remember(post.id, directUrl) {
    mutableStateOf(resolvedUrl == null && post.canAttemptPlayback() && onResolvePlaybackMedia != null)
  }
  var offlineUncachedError by remember(post.id) { mutableStateOf(false) }
  var retryTrigger by remember(post.id) { mutableStateOf(0) }
  var showLikeBurst by remember(post.id) { mutableStateOf(false) }

  LaunchedEffect(showLikeBurst) {
    if (showLikeBurst) {
      delay(650L)
      showLikeBurst = false
    }
  }

  LaunchedEffect(post.id, post.deliveryType, directUrl, retryTrigger) {
    if (directUrl != null) {
      resolvedUrl = directUrl
      isResolving = false
      offlineUncachedError = false
      return@LaunchedEffect
    }
    val cachedOffline = VynozaVideoCache.resolveOfflineCachedUrl(context, post.id)
    if (!VynozaVideoCache.isNetworkAvailable(context)) {
      resolvedUrl = cachedOffline
      isResolving = false
      offlineUncachedError = cachedOffline == null
      return@LaunchedEffect
    }
    if (!post.canAttemptPlayback() || onResolvePlaybackMedia == null) {
      resolvedUrl = cachedOffline
      isResolving = false
      offlineUncachedError = cachedOffline == null
      return@LaunchedEffect
    }
    isResolving = cachedOffline == null
    offlineUncachedError = false
    val media = runCatching { onResolvePlaybackMedia(post) }.getOrNull()
    val netUrl = media?.playbackUrl?.trim()?.takeIf { it.isNotBlank() }
    resolvedUrl = netUrl ?: cachedOffline
    isResolving = false
    if (resolvedUrl == null && !VynozaVideoCache.isNetworkAvailable(context)) {
      offlineUncachedError = true
    }
  }

  val activeUrl = resolvedUrl
  val offlineUncachedText = stringResource(R.string.video_offline_uncached_error)

  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .background(
          Brush.verticalGradient(colors = listOf(VynozaSurfaceDeep, VynozaObsidian))
        )
        .testTag("profile_player_page_${post.id}"),
  ) {
    when {
      activeUrl != null -> {
        VynozaVideoPlayer(
          playbackUrl = activeUrl,
          isActive = isActive,
          videoId = post.id,
          thumbnailUrl = resolveCloudinaryThumbnailUrl(activeUrl),
          muteButtonTopPadding = 64.dp,
          resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
          playerPool = playerPool,
          poolSlotKey = "profile_pager_${post.id}",
          onDoubleTap = {
            showLikeBurst = true
            onDoubleTapLike()
          },
          onLongPress = onOpenActionsMenu,
          modifier = Modifier.fillMaxSize(),
        )
        Box(
          modifier =
            Modifier
              .align(Alignment.BottomCenter)
              .fillMaxWidth()
              .height(220.dp)
              .background(
                Brush.verticalGradient(
                  colors = listOf(Color.Transparent, VynozaObsidian.copy(alpha = 0.88f))
                )
              )
        )
      }

      isResolving -> {
        CircularProgressIndicator(
          color = VynozaPurplePrimary,
          modifier = Modifier.align(Alignment.Center),
        )
      }

      else -> {
        Column(
          modifier = Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Box(
            modifier =
              Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(VynozaPurplePrimary.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.VideoLibrary,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(32.dp),
            )
          }
          Text(
            text = if (offlineUncachedError) offlineUncachedText else "Video URL unavailable",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
          )
          OutlinedButton(
            onClick = { retryTrigger += 1 },
            modifier = Modifier.testTag("profile_player_retry_${post.id}"),
          ) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.size(6.dp))
            Text("Retry")
          }
        }
      }
    }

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

    Row(
      modifier =
        Modifier
          .align(Alignment.BottomCenter)
          .fillMaxWidth()
          .navigationBarsPadding()
          .padding(horizontal = 16.dp, vertical = 16.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.Bottom,
    ) {
      Column(
        modifier = Modifier.weight(1f).padding(end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          VynozaCreatorAvatar(
            displayName = creatorProfile?.displayName ?: post.authorUsername,
            avatarUrl = creatorProfile?.avatarUrl,
            size = 32.dp,
            modifier =
              Modifier
                .clip(CircleShape)
                .clickable(enabled = !isOwnVideo && post.authorId.isNotBlank(), onClick = onOpenCreatorProfile),
          )
          Text(
            text = "@${creatorProfile?.username?.ifBlank { post.authorUsername } ?: post.authorUsername}",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = VynozaLavenderSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier =
              Modifier
                .weight(1f, fill = false)
                .minimumInteractiveComponentSize()
                .clickable(enabled = !isOwnVideo && post.authorId.isNotBlank(), onClick = onOpenCreatorProfile)
                .testTag("player_dialog_author_${post.id}"),
          )
          if (creatorProfile?.verifiedOwner == true) {
            VynozaVerifiedBadge(
              size = 16.dp,
              testTag = "profile_player_verified_${post.id}",
            )
          }
        }
        if (post.caption.isNotBlank()) {
          Text(
            text = post.caption,
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("profile_player_caption_${post.id}"),
          )
        }
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = VynozaObsidian.copy(alpha = 0.55f),
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.PlayArrow,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(14.dp),
            )
            Text(
              text = "${post.viewsCount} views",
              style = MaterialTheme.typography.labelSmall,
              color = VynozaLavenderSoft,
              modifier = Modifier.testTag("profile_player_views_${post.id}"),
            )
          }
        }
      }

      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        PagerRailButton(
          icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
          label = post.likesCount.toString(),
          contentDescription = stringResource(if (isLiked) R.string.unlike_video else R.string.like_video),
          tint = if (isLiked) VynozaRoseAccent else Color.White,
          isLoading = isLikeInFlight,
          enabled = !isLikeInFlight,
          testTag = "profile_player_like_button_${post.id}",
          onClick = onToggleLike,
        )
        PagerRailButton(
          icon = Icons.AutoMirrored.Rounded.Comment,
          label = post.commentsCount.toString(),
          contentDescription = stringResource(R.string.open_comments),
          tint = Color.White,
          testTag = "player_dialog_comment_button_${post.id}",
          onClick = onOpenComments,
        )
        PagerRailButton(
          icon = if (isSaved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
          label = stringResource(if (isSaved) R.string.saved_label else R.string.save_label),
          contentDescription = stringResource(if (isSaved) R.string.unsave_video else R.string.save_video),
          tint = if (isSaved) VynozaWarning else Color.White,
          isLoading = isSaveInFlight,
          enabled = !isSaveInFlight,
          testTag = "profile_player_save_button_${post.id}",
          onClick = onToggleSave,
        )
        PagerRailButton(
          icon = Icons.Rounded.Share,
          label = stringResource(R.string.share_label),
          contentDescription = stringResource(R.string.share_video),
          tint = Color.White,
          testTag = "profile_player_share_button_${post.id}",
          onClick = onShare,
        )
        PagerRailButton(
          icon = Icons.Rounded.MoreVert,
          label = "More",
          contentDescription = stringResource(R.string.video_actions_sheet_title),
          tint = VynozaLavenderSoft,
          testTag = "profile_player_more_button_${post.id}",
          onClick = onOpenActionsMenu,
        )
      }
    }
  }
}

@Composable
private fun PagerRailButton(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  contentDescription: String,
  tint: Color,
  testTag: String,
  enabled: Boolean = true,
  isLoading: Boolean = false,
  onClick: () -> Unit,
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Box(
      modifier =
        Modifier
          .size(48.dp)
          .clip(CircleShape)
          .background(VynozaObsidian.copy(alpha = 0.56f))
          .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
          .semantics { this.contentDescription = contentDescription }
          .testTag(testTag),
      contentAlignment = Alignment.Center,
    ) {
      if (isLoading) {
        CircularProgressIndicator(
          modifier = Modifier.size(20.dp),
          strokeWidth = 2.dp,
          color = tint,
        )
      } else {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = tint,
          modifier = Modifier.size(24.dp),
        )
      }
    }
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = Color.White.copy(alpha = 0.9f),
    )
  }
}
