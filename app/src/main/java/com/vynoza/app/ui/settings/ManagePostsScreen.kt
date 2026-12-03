package com.vynoza.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.vynoza.app.ui.theme.VynozaSettingsCanvas
import com.vynoza.app.ui.theme.VynozaSettingsDivider
import com.vynoza.app.ui.theme.VynozaSettingsIconTint
import com.vynoza.app.ui.theme.VynozaSettingsLabel
import com.vynoza.app.ui.theme.VynozaSettingsPanel
import com.vynoza.app.ui.theme.VynozaSettingsSecondaryText
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated

@Composable
internal fun ManagePostsScreen(
  videos: List<VideoPost>,
  isBusy: Boolean,
  statusMessage: String?,
  isError: Boolean,
  onUpdatePost: (videoId: String, caption: String, visibility: PostVisibility, onDone: () -> Unit) -> Unit,
  onDeletePost: (videoId: String, onDone: () -> Unit) -> Unit,
  onClearMessage: () -> Unit,
  onBack: () -> Unit,
) {
  var editingPost by remember { mutableStateOf<VideoPost?>(null) }
  var deletingPost by remember { mutableStateOf<VideoPost?>(null) }

  BackHandler(enabled = editingPost == null && deletingPost == null, onBack = onBack)

  editingPost?.let { post ->
    EditPostDialog(
      post = post,
      isBusy = isBusy,
      onSave = { caption, visibility ->
        onUpdatePost(post.id, caption, visibility) {
          editingPost = null
        }
      },
      onDismiss = { if (!isBusy) editingPost = null },
    )
  }

  deletingPost?.let { post ->
    DeletePostConfirmDialog(
      post = post,
      isBusy = isBusy,
      onConfirm = {
        onDeletePost(post.id) {
          deletingPost = null
        }
      },
      onDismiss = { if (!isBusy) deletingPost = null },
    )
  }

  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .background(VynozaSettingsCanvas)
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("manage_posts_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 600.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = {
            onClearMessage()
            onBack()
          },
          modifier = Modifier.size(48.dp).testTag("manage_posts_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_back),
            tint = VynozaSettingsLabel,
          )
        }
        Text(
          text = stringResource(R.string.settings_manage_posts_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = VynozaSettingsLabel,
          modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
      }

      if (!statusMessage.isNullOrBlank()) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = VynozaSettingsPanel,
          border = BorderStroke(1.dp, if (isError) VynozaError else VynozaSuccess),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
          Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) VynozaError else VynozaSuccess,
            modifier = Modifier.padding(12.dp).testTag("manage_posts_status_message"),
          )
        }
      }

      if (videos.isEmpty()) {
        Box(
          modifier = Modifier.fillMaxSize().padding(24.dp),
          contentAlignment = Alignment.Center,
        ) {
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = VynozaSettingsPanel,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(24.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Outlined.VideoLibrary,
                contentDescription = null,
                tint = VynozaSettingsIconTint,
                modifier = Modifier.size(36.dp),
              )
              Text(
                text = "No posts yet",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = VynozaSettingsLabel,
              )
              Text(
                text = "Published videos appear here so you can update captions, hashtags, or visibility anytime.",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaSettingsSecondaryText,
              )
            }
          }
        }
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize().testTag("manage_posts_list"),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          items(videos, key = { it.id }) { post ->
            val visibility = PostVisibility.fromWire(post.visibility)
            Surface(
              shape = RoundedCornerShape(16.dp),
              color = VynozaSettingsPanel,
              border = BorderStroke(1.dp, VynozaSettingsDivider),
              modifier = Modifier.fillMaxWidth().testTag("manage_post_card_${post.id}"),
            ) {
              Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = VynozaSettingsCanvas,
                  ) {
                    Text(
                      text = visibility.label,
                      style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                      color = VynozaSettingsLabel,
                      modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                  }
                  Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Row(
                      horizontalArrangement = Arrangement.spacedBy(4.dp),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Icon(
                        imageVector = Icons.Outlined.FavoriteBorder,
                        contentDescription = "Likes count",
                        tint = VynozaSettingsIconTint,
                        modifier = Modifier.size(16.dp),
                      )
                      Text(
                        text = post.likesCount.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = VynozaSettingsSecondaryText,
                      )
                    }
                    Row(
                      horizontalArrangement = Arrangement.spacedBy(4.dp),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Icon(
                        imageVector = Icons.Outlined.ChatBubbleOutline,
                        contentDescription = "Comments count",
                        tint = VynozaSettingsIconTint,
                        modifier = Modifier.size(16.dp),
                      )
                      Text(
                        text = post.commentsCount.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = VynozaSettingsSecondaryText,
                      )
                    }
                  }
                }

                Text(
                  text = post.caption.ifBlank { "(No caption)" },
                  style = MaterialTheme.typography.bodyMedium,
                  color = VynozaSettingsLabel,
                  maxLines = 4,
                  overflow = TextOverflow.Ellipsis,
                )

                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  OutlinedButton(
                    onClick = { editingPost = post },
                    shape = RoundedCornerShape(12.dp),
                    modifier =
                      Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("edit_post_button_${post.id}"),
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.Edit,
                      contentDescription = null,
                      modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Edit")
                  }

                  OutlinedButton(
                    onClick = { deletingPost = post },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = VynozaError),
                    modifier =
                      Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("delete_post_button_${post.id}"),
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.DeleteOutline,
                      contentDescription = null,
                      modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Delete")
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
private fun EditPostDialog(
  post: VideoPost,
  isBusy: Boolean,
  onSave: (caption: String, visibility: PostVisibility) -> Unit,
  onDismiss: () -> Unit,
) {
  var caption by remember(post.id) { mutableStateOf(post.caption) }
  var selectedVisibility by remember(post.id) {
    mutableStateOf(PostVisibility.fromWire(post.visibility))
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("edit_post_dialog"),
    title = {
      Text(
        text = "Edit Post",
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        OutlinedTextField(
          value = caption,
          onValueChange = { caption = it.take(300) },
          label = { Text("Caption & #hashtags") },
          maxLines = 4,
          colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = VynozaSurfaceDeep,
            unfocusedContainerColor = VynozaSurfaceDeep,
            focusedBorderColor = VynozaPurplePrimary,
            unfocusedBorderColor = VynozaBorderSubtle,
          ),
          modifier = Modifier.fillMaxWidth().testTag("edit_post_caption_input"),
        )

        Text(
          text = "Who can view this post",
          style = MaterialTheme.typography.labelLarge,
          color = VynozaLavenderSoft,
        )

        PostVisibility.entries.forEach { visibility ->
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = VynozaSurfaceDeep,
            border = BorderStroke(
              1.dp,
              if (selectedVisibility == visibility) VynozaPurplePrimary else VynozaBorderSubtle,
            ),
            modifier =
              Modifier
                .fillMaxWidth()
                .clickable { selectedVisibility = visibility }
                .testTag("visibility_option_${visibility.wireValue}"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              RadioButton(
                selected = selectedVisibility == visibility,
                onClick = { selectedVisibility = visibility },
              )
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = visibility.label,
                  style = MaterialTheme.typography.titleSmall,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                  text = visibility.description,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }

        Text(
          text = "Likes (${post.likesCount}) and comments (${post.commentsCount}) will be preserved.",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onSave(caption, selectedVisibility) },
        enabled = !isBusy && caption.trim().isNotEmpty(),
        colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
        modifier = Modifier.testTag("save_post_edit_button"),
      ) {
        if (isBusy) {
          CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
          Text("Save")
        }
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !isBusy) {
        Text(stringResource(R.string.profile_cancel))
      }
    },
  )
}

@Composable
private fun DeletePostConfirmDialog(
  post: VideoPost,
  isBusy: Boolean,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = VynozaSurfaceElevated,
    modifier = Modifier.testTag("delete_post_confirm_dialog"),
    title = {
      Text(
        text = "Delete post permanently?",
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    text = {
      Text(
        text = "This permanently deletes \"${post.caption.take(60)}\", its Firestore likes/comments, and its Cloudinary video asset. This action cannot be undone.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    },
    confirmButton = {
      Button(
        onClick = onConfirm,
        enabled = !isBusy,
        colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
        modifier = Modifier.testTag("confirm_delete_post_button"),
      ) {
        if (isBusy) {
          CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
          Text("Delete Permanently", color = MaterialTheme.colorScheme.onError)
        }
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !isBusy) {
        Text(stringResource(R.string.profile_cancel))
      }
    },
  )
}
