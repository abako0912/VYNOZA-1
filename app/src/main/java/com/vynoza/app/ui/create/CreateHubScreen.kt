package com.vynoza.app.ui.create

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.data.studio.StudioMediaProcessor
import com.vynoza.app.data.studio.StudioStoreProvider
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary

@Composable
fun CreateHubScreen(
  userId: String?,
  onClose: () -> Unit,
  onOpenCamera: () -> Unit,
  onOpenTextCreator: () -> Unit,
  onOpenTemplates: () -> Unit,
  onOpenEditorWithClips: (List<EditorMediaClip>) -> Unit,
  onOpenDraft: (CreateStudioDraft) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()
  val localStore = remember(context, userId) { StudioStoreProvider.get(context, userId) }
  val savedDrafts by localStore.observeDrafts().collectAsStateWithLifecycle(initialValue = emptyList())

  val galleryPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10)
    ) { uris ->
      if (uris.isNotEmpty()) {
        coroutineScope.launch {
          val clips = StudioMediaProcessor.inspectGalleryUris(context, uris)
          if (clips.isNotEmpty()) onOpenEditorWithClips(clips)
        }
      }
    }

  val photoPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10)
    ) { uris ->
      if (uris.isNotEmpty()) {
        coroutineScope.launch {
          val clips = StudioMediaProcessor.inspectGalleryUris(context, uris)
            .map { it.copy(kind = EditorMediaKind.PHOTO) }
          if (clips.isNotEmpty()) onOpenEditorWithClips(clips)
        }
      }
    }

  val videoPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6)
    ) { uris ->
      if (uris.isNotEmpty()) {
        coroutineScope.launch {
          val clips = StudioMediaProcessor.inspectGalleryUris(context, uris)
          if (clips.isNotEmpty()) onOpenEditorWithClips(clips)
        }
      }
    }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .drawBehind {
        drawRect(
          brush = Brush.radialGradient(
            colors = listOf(
              VynozaPurplePrimary.copy(alpha = 0.24f),
              VynozaObsidian.copy(alpha = 0f),
            ),
            center = Offset(size.width * 0.5f, size.height * 0.08f),
            radius = size.maxDimension * 0.72f,
          )
        )
      }
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("create_hub_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 640.dp)) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onClose,
          modifier = Modifier.size(48.dp).testTag("create_hub_close_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.create_hub_close),
            tint = VynozaTextPrimary,
          )
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
          Text(
            text = stringResource(R.string.create_hub_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
          )
          Text(
            text = stringResource(R.string.create_hub_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = VynozaTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        item(key = "hero_camera") {
          Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.Transparent,
            border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.65f)),
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(24.dp))
              .background(
                Brush.linearGradient(
                  colors = listOf(
                    VynozaPurplePrimary.copy(alpha = 0.85f),
                    VynozaRoseAccent.copy(alpha = 0.72f),
                  )
                )
              )
              .clickable(onClick = onOpenCamera)
              .testTag("create_hub_camera_button"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(18.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
              Box(
                modifier = Modifier
                  .size(56.dp)
                  .clip(CircleShape)
                  .background(Color.Black.copy(alpha = 0.25f)),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = Icons.Rounded.Videocam,
                  contentDescription = null,
                  tint = Color.White,
                  modifier = Modifier.size(30.dp),
                )
              }
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                  text = stringResource(R.string.create_hub_camera_title),
                  style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                  color = Color.White,
                )
                Text(
                  text = stringResource(R.string.create_hub_camera_subtitle),
                  style = MaterialTheme.typography.bodySmall,
                  color = Color.White.copy(alpha = 0.88f),
                )
              }
            }
          }
        }

        item(key = "grid_row_1") {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            CreateOptionCard(
              icon = Icons.Rounded.FolderOpen,
              title = stringResource(R.string.create_hub_gallery_title),
              subtitle = stringResource(R.string.create_hub_gallery_subtitle),
              accent = VynozaLavenderSoft,
              onClick = {
                galleryPickerLauncher.launch(
                  PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
              },
              modifier = Modifier.weight(1f).testTag("create_hub_gallery_button"),
            )
            CreateOptionCard(
              icon = Icons.Rounded.PhotoLibrary,
              title = stringResource(R.string.create_hub_photo_title),
              subtitle = stringResource(R.string.create_hub_photo_subtitle),
              accent = Color(0xFF38BDF8),
              onClick = {
                photoPickerLauncher.launch(
                  PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
              },
              modifier = Modifier.weight(1f).testTag("create_hub_photo_button"),
            )
          }
        }

        item(key = "grid_row_2") {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            CreateOptionCard(
              icon = Icons.Rounded.TextFields,
              title = stringResource(R.string.create_hub_text_title),
              subtitle = stringResource(R.string.create_hub_text_subtitle),
              accent = Color(0xFFF59E0B),
              onClick = onOpenTextCreator,
              modifier = Modifier.weight(1f).testTag("create_hub_text_button"),
            )
            CreateOptionCard(
              icon = Icons.Rounded.VideoLibrary,
              title = stringResource(R.string.create_hub_video_title),
              subtitle = stringResource(R.string.create_hub_video_subtitle),
              accent = VynozaRoseAccent,
              onClick = {
                videoPickerLauncher.launch(
                  PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                )
              },
              modifier = Modifier.weight(1f).testTag("create_hub_video_button"),
            )
          }
        }

        item(key = "templates_hero") {
          Surface(
            shape = RoundedCornerShape(20.dp),
            color = VynozaSurfaceElevated,
            border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.45f)),
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(20.dp))
              .clickable(onClick = onOpenTemplates)
              .testTag("create_hub_templates_button"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(16.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
              Box(
                modifier = Modifier
                  .size(48.dp)
                  .clip(RoundedCornerShape(14.dp))
                  .background(VynozaPurplePrimary.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = Icons.Rounded.AutoAwesome,
                  contentDescription = null,
                  tint = VynozaLavenderSoft,
                  modifier = Modifier.size(26.dp),
                )
              }
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                  text = stringResource(R.string.create_hub_templates_title),
                  style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                  color = VynozaTextPrimary,
                )
                Text(
                  text = stringResource(R.string.create_hub_templates_subtitle),
                  style = MaterialTheme.typography.bodySmall,
                  color = VynozaTextSecondary,
                )
              }
            }
          }
        }

        item(key = "music_hint") {
          Surface(
            shape = RoundedCornerShape(16.dp),
            color = VynozaSurfaceDeep,
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = VynozaLavenderSoft,
                modifier = Modifier.size(20.dp),
              )
              Text(
                text = stringResource(R.string.create_hub_music_hint),
                style = MaterialTheme.typography.bodySmall,
                color = VynozaTextSecondary,
              )
            }
          }
        }

        if (savedDrafts.isNotEmpty()) {
          item(key = "drafts_header") {
            Text(
              text = stringResource(R.string.create_hub_drafts_title),
              style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
              color = VynozaTextPrimary,
              modifier = Modifier.padding(top = 6.dp),
            )
          }
          item(key = "drafts_row") {
            LazyRow(
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              items(savedDrafts, key = { it.id }) { draft ->
                Surface(
                  shape = RoundedCornerShape(16.dp),
                  color = VynozaSurfaceElevated,
                  border = BorderStroke(1.dp, VynozaBorderSubtle),
                  modifier = Modifier
                    .width(168.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onOpenDraft(draft) }
                    .testTag("create_hub_draft_${draft.id}"),
                ) {
                  Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                  ) {
                    Text(
                      text = draft.title.ifBlank { draft.caption.ifBlank { "Untitled Draft" } },
                      style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                      color = VynozaTextPrimary,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                      text = "${draft.clips.size} clip(s) • ${(draft.totalDurationMs / 1000L).coerceAtLeast(1L)}s",
                      style = MaterialTheme.typography.labelSmall,
                      color = VynozaTextMuted,
                    )
                  }
                }
              }
            }
          }
        }

        item(key = "bottom_spacer") {
          Spacer(modifier = Modifier.height(16.dp))
        }
      }
    }
  }
}

@Composable
private fun CreateOptionCard(
  icon: ImageVector,
  title: String,
  subtitle: String,
  accent: Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(20.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = modifier
      .clip(RoundedCornerShape(20.dp))
      .clickable(onClick = onClick),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Box(
        modifier = Modifier
          .size(44.dp)
          .clip(RoundedCornerShape(13.dp))
          .background(accent.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = accent,
          modifier = Modifier.size(24.dp),
        )
      }
      Text(
        text = title,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
        color = VynozaTextPrimary,
        maxLines = 1,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = VynozaTextSecondary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}
