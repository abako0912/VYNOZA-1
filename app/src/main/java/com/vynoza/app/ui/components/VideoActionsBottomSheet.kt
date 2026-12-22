package com.vynoza.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vynoza.app.R
import com.vynoza.app.core.model.PostVisibility
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaWarning

fun copyVideoLinkToClipboard(
  context: Context,
  post: VideoPost,
  isOwnVideo: Boolean,
): Boolean {
  val visibility = PostVisibility.fromWire(post.visibility)
  if (!isOwnVideo && visibility == PostVisibility.ONLY_ME) {
    return false
  }
  val shareUrl = buildShareableVideoLink(post) ?: return false
  val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
  clipboard.setPrimaryClip(ClipData.newPlainText("VYNOZA Video Link", shareUrl))
  return true
}

fun buildShareableVideoLink(post: VideoPost): String? {
  val cleanId = post.id.trim()
  if (cleanId.isNotEmpty()) {
    return "https://vynoza.app/video/$cleanId"
  }
  return post.playbackUrl?.trim()?.takeIf { it.isNotBlank() && post.deliveryType != "authenticated" }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoActionsBottomSheet(
  post: VideoPost,
  creatorDisplayName: String,
  creatorUsername: String,
  creatorAvatarUrl: String?,
  creatorVerified: Boolean,
  isOwnVideo: Boolean,
  creatorAllowsDownload: Boolean,
  isCachedOffline: Boolean,
  isReposted: Boolean,
  isRepostInFlight: Boolean,
  isSaved: Boolean,
  isSaveInFlight: Boolean,
  isDownloading: Boolean,
  isAddingToStory: Boolean,
  onToggleRepost: () -> Unit,
  onShare: () -> Unit,
  onCopyLink: () -> Unit,
  onDownload: () -> Unit,
  onAddToStory: () -> Unit,
  onToggleSave: () -> Unit,
  onNotInterested: (() -> Unit)? = null,
  onReport: (() -> Unit)? = null,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val effectiveDownloadAllowed = isOwnVideo || creatorAllowsDownload
  val downloadDisabledLabel = stringResource(R.string.video_action_downloads_disabled_badge)

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = VynozaSurfaceElevated,
    contentColor = VynozaTextPrimary,
    modifier = Modifier.testTag("video_actions_bottom_sheet"),
  ) {
    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .navigationBarsPadding()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 16.dp)
          .padding(bottom = 20.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        VynozaCreatorAvatar(
          displayName = creatorDisplayName.ifBlank { creatorUsername },
          avatarUrl = creatorAvatarUrl,
          size = 38.dp,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
          ) {
            Text(
              text = "@$creatorUsername",
              style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
              color = VynozaLavenderSoft,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false),
            )
            if (creatorVerified) {
              VynozaVerifiedBadge(size = 14.dp)
            }
          }
          Text(
            text = post.caption.ifBlank { stringResource(R.string.video_actions_sheet_title) },
            style = MaterialTheme.typography.bodySmall,
            color = VynozaTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (isCachedOffline) {
          Surface(
            shape = RoundedCornerShape(999.dp),
            color = VynozaSuccess.copy(alpha = 0.16f),
            border = BorderStroke(1.dp, VynozaSuccess.copy(alpha = 0.45f)),
            modifier = Modifier.testTag("video_actions_cached_badge"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.OfflinePin,
                contentDescription = null,
                tint = VynozaSuccess,
                modifier = Modifier.size(14.dp),
              )
              Text(
                text = stringResource(R.string.video_offline_cached_badge),
                style = MaterialTheme.typography.labelSmall,
                color = VynozaSuccess,
              )
            }
          }
        }
      }

      Surface(
        shape = RoundedCornerShape(18.dp),
        color = VynozaSurfaceDeep,
        border = BorderStroke(1.dp, VynozaBorderSubtle),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.fillMaxWidth()) {
          VideoActionSheetRow(
            icon = Icons.Rounded.Repeat,
            title =
              stringResource(
                if (isReposted) R.string.video_action_reposted else R.string.video_action_repost
              ),
            subtitle = if (isReposted) "Tap to remove from your reposts" else "Share onto your profile Reposts tab",
            tint = if (isReposted) VynozaPurplePrimary else VynozaLavenderSoft,
            isLoading = isRepostInFlight,
            enabled = !isRepostInFlight,
            testTag = "video_action_repost",
            onClick = {
              onDismiss()
              onToggleRepost()
            },
          )
          SheetRowDivider()

          VideoActionSheetRow(
            icon = Icons.Rounded.Share,
            title = stringResource(R.string.video_action_share),
            subtitle = "Send via share sheet",
            tint = VynozaLavenderSoft,
            testTag = "video_action_share",
            onClick = {
              onDismiss()
              onShare()
            },
          )
          SheetRowDivider()

          VideoActionSheetRow(
            icon = Icons.Rounded.ContentCopy,
            title = stringResource(R.string.video_action_copy_link),
            subtitle = "Copy direct link to clipboard",
            tint = VynozaLavenderSoft,
            testTag = "video_action_copy_link",
            onClick = {
              onDismiss()
              onCopyLink()
            },
          )
          SheetRowDivider()

          VideoActionSheetRow(
            icon = if (effectiveDownloadAllowed) Icons.Rounded.Download else Icons.Rounded.Lock,
            title = stringResource(R.string.video_action_download),
            subtitle =
              if (effectiveDownloadAllowed) {
                "Save video to Movies/VYNOZA"
              } else {
                downloadDisabledLabel
              },
            tint = if (effectiveDownloadAllowed) VynozaLavenderSoft else VynozaTextMuted,
            isLoading = isDownloading,
            enabled = effectiveDownloadAllowed && !isDownloading,
            testTag = "video_action_download",
            onClick = {
              onDismiss()
              onDownload()
            },
          )
          SheetRowDivider()

          VideoActionSheetRow(
            icon = Icons.Rounded.AddCircleOutline,
            title = stringResource(R.string.video_action_add_to_story),
            subtitle = "Feature clip in Stories for 24 hours",
            tint = VynozaLavenderSoft,
            isLoading = isAddingToStory,
            enabled = !isAddingToStory,
            testTag = "video_action_add_to_story",
            onClick = {
              onDismiss()
              onAddToStory()
            },
          )
          SheetRowDivider()

          VideoActionSheetRow(
            icon = if (isSaved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
            title =
              stringResource(
                if (isSaved) R.string.video_action_saved else R.string.video_action_save
              ),
            subtitle = if (isSaved) "Saved in your profile collection" else "Bookmark to watch later",
            tint = if (isSaved) VynozaWarning else VynozaLavenderSoft,
            isLoading = isSaveInFlight,
            enabled = !isSaveInFlight,
            testTag = "video_action_save",
            onClick = {
              onDismiss()
              onToggleSave()
            },
          )

          if (onNotInterested != null) {
            SheetRowDivider()
            VideoActionSheetRow(
              icon = Icons.Rounded.VisibilityOff,
              title = stringResource(R.string.video_action_not_interested),
              subtitle = "Hide from your feed",
              tint = VynozaTextSecondary,
              testTag = "video_action_not_interested",
              onClick = {
                onDismiss()
                onNotInterested()
              },
            )
          }

          if (onReport != null && !isOwnVideo) {
            SheetRowDivider()
            VideoActionSheetRow(
              icon = Icons.Rounded.Flag,
              title = stringResource(R.string.video_action_report),
              subtitle = "Flag content for moderation review",
              tint = VynozaError,
              testTag = "video_action_report",
              onClick = {
                onDismiss()
                onReport()
              },
            )
          }
        }
      }
      Spacer(modifier = Modifier.height(2.dp))
    }
  }
}

@Composable
private fun SheetRowDivider() {
  HorizontalDivider(
    thickness = 0.75.dp,
    color = VynozaBorderSubtle.copy(alpha = 0.8f),
    modifier = Modifier.padding(horizontal = 16.dp),
  )
}

@Composable
private fun VideoActionSheetRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  tint: Color,
  testTag: String,
  enabled: Boolean = true,
  isLoading: Boolean = false,
  onClick: () -> Unit,
) {
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .minimumInteractiveComponentSize()
        .defaultMinSize(minHeight = 52.dp)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 12.dp)
        .testTag(testTag),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Box(
      modifier =
        Modifier
          .size(36.dp)
          .clip(CircleShape)
          .background(tint.copy(alpha = 0.14f)),
      contentAlignment = Alignment.Center,
    ) {
      if (isLoading) {
        CircularProgressIndicator(
          modifier = Modifier.size(18.dp),
          strokeWidth = 2.dp,
          color = tint,
        )
      } else {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = tint,
          modifier = Modifier.size(20.dp),
        )
      }
    }
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
        color = if (enabled) VynozaTextPrimary else VynozaTextMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = VynozaTextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}
