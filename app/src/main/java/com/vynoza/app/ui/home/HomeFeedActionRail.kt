package com.vynoza.app.ui.home

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vynoza.app.R
import com.vynoza.app.ui.components.VynozaCreatorAvatar
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaWarning

@Composable
internal fun FeedCreatorFollowAvatar(
  videoId: String,
  creatorDisplayName: String,
  creatorUsername: String,
  avatarUrl: String?,
  isOwnVideo: Boolean,
  isFollowing: Boolean,
  isInFlight: Boolean,
  onAvatarClick: () -> Unit,
  onToggleFollow: () -> Unit,
) {
  val followContentDesc =
    if (isFollowing) {
      stringResource(R.string.quick_following_creator, creatorUsername)
    } else {
      stringResource(R.string.quick_follow_creator, creatorUsername)
    }

  Box(
    modifier =
      Modifier
        .padding(bottom = if (isOwnVideo) 2.dp else 4.dp)
        .size(width = 52.dp, height = if (isOwnVideo) 48.dp else 78.dp),
    contentAlignment = Alignment.TopCenter,
  ) {
    VynozaCreatorAvatar(
      displayName = creatorDisplayName,
      avatarUrl = avatarUrl,
      size = 48.dp,
      modifier =
        Modifier
          .align(Alignment.TopCenter)
          .clip(CircleShape)
          .clickable(onClick = onAvatarClick)
          .border(1.5.dp, VynozaLavenderSoft.copy(alpha = 0.9f), CircleShape)
          .testTag("home_creator_avatar_$videoId"),
    )

    if (!isOwnVideo) {
      Box(
        modifier =
          Modifier
            .align(Alignment.BottomCenter)
            .size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = !isInFlight, role = Role.Button, onClick = onToggleFollow)
            .semantics { contentDescription = followContentDesc }
            .testTag("home_follow_button_$videoId"),
        contentAlignment = Alignment.Center,
      ) {
        Box(
          modifier =
            Modifier
              .size(22.dp)
              .clip(CircleShape)
              .background(if (isFollowing) VynozaSurfaceElevated else VynozaPurplePrimary)
              .border(
                width = 1.5.dp,
                color = if (isFollowing) VynozaLavenderSoft else Color.White,
                shape = CircleShape,
              ),
          contentAlignment = Alignment.Center,
        ) {
          if (isInFlight) {
            CircularProgressIndicator(
              modifier = Modifier.size(12.dp),
              strokeWidth = 1.5.dp,
              color = Color.White,
            )
          } else {
            Icon(
              imageVector = if (isFollowing) Icons.Rounded.Check else Icons.Rounded.Add,
              contentDescription = null,
              tint = if (isFollowing) VynozaLavenderSoft else Color.White,
              modifier = Modifier.size(15.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
internal fun FeedLikeButton(
  videoId: String,
  likesCount: Long,
  isLiked: Boolean,
  isInFlight: Boolean,
  onClick: () -> Unit,
) {
  val iconScale by
    animateFloatAsState(
      targetValue = if (isLiked) 1.14f else 1.0f,
      animationSpec =
        spring(
          dampingRatio = Spring.DampingRatioMediumBouncy,
          stiffness = Spring.StiffnessMedium,
        ),
      label = "like_heart_scale",
    )

  val likeActionLabel =
    when {
      isInFlight -> stringResource(R.string.updating_like)
      isLiked -> stringResource(R.string.unlike_video)
      else -> stringResource(R.string.like_video)
    }

  Box(
    modifier = Modifier.size(width = 56.dp, height = 60.dp),
    contentAlignment = Alignment.TopCenter,
  ) {
    Box(
      modifier =
        Modifier
          .align(Alignment.TopCenter)
          .size(48.dp)
          .clip(CircleShape)
          .background(
            if (isLiked) VynozaRoseAccent.copy(alpha = 0.24f)
            else VynozaObsidian.copy(alpha = 0.52f)
          )
          .border(
            1.dp,
            if (isLiked) VynozaRoseAccent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.14f),
            CircleShape,
          )
          .clickable(enabled = !isInFlight, role = Role.Button, onClick = onClick)
          .semantics { contentDescription = likeActionLabel }
          .testTag("home_like_button_$videoId"),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
        contentDescription = null,
        tint = if (isLiked) VynozaRoseAccent else MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.size(26.dp).scale(iconScale),
      )
      if (isInFlight) {
        CircularProgressIndicator(
          modifier = Modifier.size(38.dp),
          strokeWidth = 2.dp,
          color = VynozaLavenderSoft,
        )
      }
    }
    Text(
      text = likesCount.toString(),
      style = MaterialTheme.typography.labelMedium,
      color = if (isLiked) VynozaRoseAccent else MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.align(Alignment.BottomCenter).testTag("home_like_count_$videoId"),
    )
  }
}

@Composable
internal fun FeedCommentButton(
  videoId: String,
  commentsCount: Long,
  onClick: () -> Unit,
) {
  val openCommentsLabel = stringResource(R.string.open_comments)
  Box(
    modifier = Modifier.size(width = 56.dp, height = 60.dp),
    contentAlignment = Alignment.TopCenter,
  ) {
    Box(
      modifier =
        Modifier
          .align(Alignment.TopCenter)
          .size(48.dp)
          .clip(CircleShape)
          .background(VynozaObsidian.copy(alpha = 0.52f))
          .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
          .clickable(role = Role.Button, onClick = onClick)
          .semantics { contentDescription = openCommentsLabel }
          .testTag("home_comment_button_$videoId"),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.Comment,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.size(24.dp),
      )
    }
    Text(
      text = commentsCount.toString(),
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.align(Alignment.BottomCenter).testTag("home_comment_count_$videoId"),
    )
  }
}

@Composable
internal fun FeedSaveButton(
  videoId: String,
  isSaved: Boolean,
  isInFlight: Boolean,
  onClick: () -> Unit,
) {
  val saveActionLabel =
    when {
      isInFlight -> stringResource(R.string.updating_save)
      isSaved -> stringResource(R.string.unsave_video)
      else -> stringResource(R.string.save_video)
    }

  Box(
    modifier = Modifier.size(width = 56.dp, height = 60.dp),
    contentAlignment = Alignment.TopCenter,
  ) {
    Box(
      modifier =
        Modifier
          .align(Alignment.TopCenter)
          .size(48.dp)
          .clip(CircleShape)
          .background(
            if (isSaved) VynozaWarning.copy(alpha = 0.22f)
            else VynozaObsidian.copy(alpha = 0.52f)
          )
          .border(
            1.dp,
            if (isSaved) VynozaWarning.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.14f),
            CircleShape,
          )
          .clickable(enabled = !isInFlight, role = Role.Button, onClick = onClick)
          .semantics { contentDescription = saveActionLabel }
          .testTag("home_save_button_$videoId"),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = if (isSaved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
        contentDescription = null,
        tint = if (isSaved) VynozaWarning else MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.size(25.dp),
      )
      if (isInFlight) {
        CircularProgressIndicator(
          modifier = Modifier.size(38.dp),
          strokeWidth = 2.dp,
          color = VynozaWarning,
        )
      }
    }
    Text(
      text = stringResource(if (isSaved) R.string.saved_label else R.string.save_label),
      style = MaterialTheme.typography.labelMedium,
      color = if (isSaved) VynozaWarning else MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.align(Alignment.BottomCenter).testTag("home_save_label_$videoId"),
    )
  }
}

@Composable
internal fun FeedShareButton(
  videoId: String,
  sharesCount: Long,
  onClick: () -> Unit,
) {
  val shareLabel = stringResource(R.string.share_video)
  Box(
    modifier = Modifier.size(width = 56.dp, height = 60.dp),
    contentAlignment = Alignment.TopCenter,
  ) {
    Box(
      modifier =
        Modifier
          .align(Alignment.TopCenter)
          .size(48.dp)
          .clip(CircleShape)
          .background(VynozaObsidian.copy(alpha = 0.52f))
          .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
          .clickable(role = Role.Button, onClick = onClick)
          .semantics { contentDescription = shareLabel }
          .testTag("home_share_button_$videoId"),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.Rounded.Share,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.size(24.dp),
      )
    }
    Text(
      text =
        if (sharesCount > 0L) sharesCount.toString()
        else stringResource(R.string.share_label),
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.align(Alignment.BottomCenter).testTag("home_share_label_$videoId"),
    )
  }
}

@Composable
internal fun FeedDownloadIndicatorBadge(
  videoId: String,
  isDownloading: Boolean,
  onClick: () -> Unit,
) {
  Box(
    modifier =
      Modifier
        .size(48.dp)
        .clip(CircleShape)
        .background(VynozaObsidian.copy(alpha = 0.52f))
        .border(1.dp, VynozaLavenderSoft.copy(alpha = 0.35f), CircleShape)
        .clickable(enabled = !isDownloading, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "Save video" }
        .testTag("home_download_button_$videoId"),
    contentAlignment = Alignment.Center,
  ) {
    if (isDownloading) {
      CircularProgressIndicator(
        modifier = Modifier.size(20.dp),
        strokeWidth = 2.dp,
        color = VynozaLavenderSoft,
      )
    } else {
      Icon(
        imageVector = Icons.Rounded.Download,
        contentDescription = null,
        tint = VynozaLavenderSoft,
        modifier = Modifier.size(22.dp),
      )
    }
  }
}

@Composable
internal fun FeedReportButton(
  videoId: String,
  onClick: () -> Unit,
) {
  val reportLabel = stringResource(R.string.report_video_action)
  Box(
    modifier =
      Modifier
        .size(48.dp)
        .clip(CircleShape)
        .background(VynozaObsidian.copy(alpha = 0.52f))
        .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = reportLabel }
        .testTag("home_report_button_$videoId"),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = Icons.Rounded.Flag,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.size(20.dp),
    )
  }
}

@Composable
internal fun FeedMoreOptionsButton(
  videoId: String,
  onClick: () -> Unit,
) {
  val moreLabel = stringResource(R.string.video_actions_sheet_title)
  Box(
    modifier =
      Modifier
        .size(48.dp)
        .clip(CircleShape)
        .background(VynozaObsidian.copy(alpha = 0.52f))
        .border(1.dp, VynozaLavenderSoft.copy(alpha = 0.28f), CircleShape)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = moreLabel }
        .testTag("home_more_button_$videoId"),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = Icons.Rounded.MoreVert,
      contentDescription = null,
      tint = VynozaLavenderSoft,
      modifier = Modifier.size(22.dp),
    )
  }
}
