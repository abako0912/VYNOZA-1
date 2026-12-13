package com.vynoza.app.ui.music

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.data.music.AudiusDiscoveryCategory
import com.vynoza.app.data.music.VynozaLibraryTrack
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import java.util.Locale

private sealed interface AdminEditTarget {
  data class QueueItem(val item: AdminMusicUploadItem) : AdminEditTarget
  data class CatalogTrack(val track: VynozaLibraryTrack) : AdminEditTarget
}

@Composable
fun AdminMusicManagerScreen(
  viewModel: AdminMusicManagerViewModel,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val previewState by viewModel.previewState.collectAsStateWithLifecycle()
  var editTarget by remember { mutableStateOf<AdminEditTarget?>(null) }
  var pendingDeleteTrack by remember { mutableStateOf<VynozaLibraryTrack?>(null) }

  BackHandler(onBack = onBack)

  val audioPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
      if (uris.isNotEmpty()) {
        viewModel.enqueuePickedUris(context, uris)
      }
    }

  editTarget?.let { target ->
    val initialTitle =
      when (target) {
        is AdminEditTarget.QueueItem -> target.item.title
        is AdminEditTarget.CatalogTrack -> target.track.title
      }
    val initialArtist =
      when (target) {
        is AdminEditTarget.QueueItem -> target.item.artistName
        is AdminEditTarget.CatalogTrack -> target.track.artistName
      }
    val initialGenre =
      when (target) {
        is AdminEditTarget.QueueItem -> target.item.genre
        is AdminEditTarget.CatalogTrack -> target.track.genre
      }
    val initialMood =
      when (target) {
        is AdminEditTarget.QueueItem -> target.item.mood
        is AdminEditTarget.CatalogTrack -> target.track.mood
      }
    val initialPublished =
      when (target) {
        is AdminEditTarget.QueueItem -> target.item.published
        is AdminEditTarget.CatalogTrack -> target.track.published
      }

    TrackMetadataEditorDialog(
      initialTitle = initialTitle,
      initialArtist = initialArtist,
      initialGenre = initialGenre,
      initialMood = initialMood,
      initialPublished = initialPublished,
      onDismiss = { editTarget = null },
      onSave = { title, artist, genre, mood, published ->
        when (target) {
          is AdminEditTarget.QueueItem ->
            viewModel.updateQueuedItemMetadata(
              queueId = target.item.queueId,
              title = title,
              artistName = artist,
              genre = genre,
              mood = mood,
              published = published,
            )
          is AdminEditTarget.CatalogTrack ->
            viewModel.saveCatalogTrackMetadata(
              track = target.track,
              title = title,
              artistName = artist,
              genre = genre,
              mood = mood,
              published = published,
            )
        }
        editTarget = null
      },
    )
  }

  pendingDeleteTrack?.let { track ->
    AlertDialog(
      onDismissRequest = { pendingDeleteTrack = null },
      title = { Text(stringResource(R.string.admin_music_delete_dialog_title)) },
      text = {
        Text("Remove \"${track.title}\" by ${track.artistName} permanently from Cloudinary and the VYNOZA library?")
      },
      confirmButton = {
        Button(
          onClick = {
            viewModel.deleteCatalogTrack(track)
            pendingDeleteTrack = null
          },
          colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
        ) {
          Text(stringResource(R.string.admin_music_delete_confirm))
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDeleteTrack = null }) {
          Text(stringResource(R.string.studio_music_cancel))
        }
      },
    )
  }

  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("admin_music_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 720.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.size(48.dp).testTag("admin_music_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_back),
            tint = Color.White,
          )
        }
        Icon(
          imageVector = Icons.Outlined.LibraryMusic,
          contentDescription = null,
          tint = VynozaLavenderSoft,
          modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.admin_music_title),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "${uiState.catalogTracks.size} library track${if (uiState.catalogTracks.size == 1) "" else "s"}",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.7f),
          )
        }
        IconButton(
          onClick = viewModel::refreshAccessAndCatalog,
          modifier = Modifier.size(48.dp).testTag("admin_music_refresh_button"),
        ) {
          Icon(
            imageVector = Icons.Outlined.Refresh,
            contentDescription = stringResource(R.string.admin_music_refresh),
            tint = Color.White,
          )
        }
      }

      if (uiState.isVerifyingOwner) {
        Box(
          modifier = Modifier.fillMaxSize(),
          contentAlignment = Alignment.Center,
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = VynozaPurplePrimary)
            Spacer(modifier = Modifier.height(12.dp))
            Text(
              text = stringResource(R.string.admin_music_verifying),
              style = MaterialTheme.typography.bodyMedium,
              color = Color.White.copy(alpha = 0.8f),
            )
          }
        }
        return@Column
      }

      if (!uiState.ownerErrorMessage.isNullOrBlank()) {
        Surface(
          color = VynozaError.copy(alpha = 0.16f),
          shape = RoundedCornerShape(16.dp),
          modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
          Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = VynozaError)
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = "Owner Verification Required",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
              )
            }
            Text(
              text = uiState.ownerErrorMessage.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = Color.White.copy(alpha = 0.85f),
            )
            OutlinedButton(
              onClick = viewModel::refreshAccessAndCatalog,
              modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
              Text(stringResource(R.string.admin_music_retry))
            }
          }
        }
        return@Column
      }

      LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("admin_music_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        val status = uiState.adminStatus
        if (status != null && !status.cloudinaryConfigured) {
          item(key = "cloudinary_secret_warning") {
            Surface(
              color = Color(0xFFF59E0B).copy(alpha = 0.16f),
              shape = RoundedCornerShape(16.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = stringResource(R.string.admin_music_missing_cloudinary_secrets),
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFFDE68A),
                modifier = Modifier.padding(14.dp),
              )
            }
          }
        }

        if (!uiState.bannerMessage.isNullOrBlank()) {
          item(key = "status_banner") {
            Surface(
              color =
                if (uiState.isBannerError) VynozaError.copy(alpha = 0.18f)
                else VynozaPurplePrimary.copy(alpha = 0.22f),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth().testTag("admin_music_banner"),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = uiState.bannerMessage.orEmpty(),
                  style = MaterialTheme.typography.bodySmall,
                  color = Color.White,
                  modifier = Modifier.weight(1f),
                )
                IconButton(
                  onClick = viewModel::clearBanner,
                  modifier = Modifier.size(48.dp),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss message",
                    tint = Color.White.copy(alpha = 0.75f),
                  )
                }
              }
            }
          }
        }

        // Bulk upload card
        item(key = "bulk_upload_card") {
          Surface(
            color = VynozaSurfaceDeep,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(16.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Text(
                text = stringResource(R.string.admin_music_bulk_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
              )
              Text(
                text = stringResource(R.string.admin_music_bulk_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
              )
              Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Button(
                  onClick = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                  enabled = !uiState.isInspectingSelection,
                  colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
                  modifier =
                    Modifier
                      .weight(1f)
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("admin_music_pick_files_button"),
                ) {
                  Icon(Icons.Outlined.CloudUpload, contentDescription = null)
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(
                    text =
                      if (uiState.isInspectingSelection) {
                        "Scanning audio files..."
                      } else {
                        stringResource(R.string.admin_music_select_files)
                      }
                  )
                }
                if (uiState.failedQueueCount > 0) {
                  OutlinedButton(
                    onClick = { viewModel.retryAllFailed(context) },
                    modifier =
                      Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("admin_music_retry_all_button"),
                  ) {
                    Text("Retry All (${uiState.failedQueueCount})")
                  }
                }
              }

              if (uiState.totalQueueCount > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                  ) {
                    Text(
                      text = "Batch progress: ${uiState.completedQueueCount} / ${uiState.totalQueueCount} uploaded",
                      style = MaterialTheme.typography.labelMedium,
                      color = VynozaLavenderSoft,
                    )
                    if (!uiState.isProcessingQueue && uiState.uploadQueue.isNotEmpty()) {
                      TextButton(onClick = viewModel::clearFinishedQueueItems) {
                        Text("Clear Done")
                      }
                    }
                  }
                  LinearProgressIndicator(
                    progress = { uiState.overallQueueProgress },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                    color = VynozaPurplePrimary,
                    trackColor = Color.White.copy(alpha = 0.14f),
                  )
                }
              }
            }
          }
        }

        if (uiState.uploadQueue.isNotEmpty()) {
          item(key = "queue_header") {
            Text(
              text = "Upload Queue (${uiState.uploadQueue.size})",
              style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
              color = VynozaLavenderSoft,
              modifier = Modifier.padding(top = 4.dp),
            )
          }
          items(uiState.uploadQueue, key = { it.queueId }) { item ->
            UploadQueueRow(
              item = item,
              onEdit = { editTarget = AdminEditTarget.QueueItem(item) },
              onRetry = { viewModel.retryQueueItem(context, item.queueId) },
              onOverrideDuplicate = { viewModel.overrideDuplicateAndQueue(context, item.queueId) },
              onRemove = { viewModel.removeQueueItem(item.queueId) },
            )
          }
        }

        item(key = "catalog_header") {
          Column(
            modifier = Modifier.padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "VYNOZA Music Library (${uiState.catalogTracks.size})",
              style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
              color = VynozaLavenderSoft,
            )
            OutlinedTextField(
              value = uiState.searchQuery,
              onValueChange = viewModel::updateSearchQuery,
              singleLine = true,
              leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
              placeholder = { Text("Filter uploaded tracks by title, artist, genre...") },
              modifier = Modifier.fillMaxWidth().testTag("admin_music_search_input"),
            )
          }
        }

        if (uiState.isLoadingCatalog && uiState.catalogTracks.isEmpty()) {
          item(key = "catalog_loading") {
            Box(
              modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
              contentAlignment = Alignment.Center,
            ) {
              CircularProgressIndicator(color = VynozaPurplePrimary)
            }
          }
        } else if (uiState.filteredCatalogTracks.isEmpty()) {
          item(key = "catalog_empty") {
            Surface(
              color = VynozaSurfaceDeep,
              shape = RoundedCornerShape(16.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text =
                  if (uiState.catalogTracks.isEmpty()) {
                    "No VYNOZA library tracks uploaded yet. Tap Select Audio Files above to add tracks."
                  } else {
                    "No tracks match \"${uiState.searchQuery}\"."
                  },
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
                modifier = Modifier.padding(16.dp),
              )
            }
          }
        } else {
          items(uiState.filteredCatalogTracks, key = { it.id }) { track ->
            val isThisActive = previewState.activeTrackId == track.id
            val isPlayingThis = isThisActive && previewState.isPlaying
            val isBufferingThis = isThisActive && previewState.isBuffering
            val isBusy = track.id in uiState.busyTrackIds

            CatalogTrackRow(
              track = track,
              isPlaying = isPlayingThis,
              isBuffering = isBufferingThis,
              isBusy = isBusy,
              onTogglePreview = { viewModel.togglePreview(track) },
              onTogglePublished = { viewModel.toggleTrackPublished(track) },
              onEdit = { editTarget = AdminEditTarget.CatalogTrack(track) },
              onDelete = { pendingDeleteTrack = track },
            )
          }
        }
      }
    }
  }
}

@Composable
private fun UploadQueueRow(
  item: AdminMusicUploadItem,
  onEdit: () -> Unit,
  onRetry: () -> Unit,
  onOverrideDuplicate: () -> Unit,
  onRemove: () -> Unit,
) {
  Surface(
    color = VynozaSurfaceElevated,
    shape = RoundedCornerShape(14.dp),
    modifier = Modifier.fillMaxWidth().testTag("admin_music_queue_item_${item.trackId}"),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
          imageVector =
            when (item.status) {
              AdminUploadItemStatus.DONE -> Icons.Rounded.CheckCircle
              AdminUploadItemStatus.FAILED, AdminUploadItemStatus.DUPLICATE_SKIPPED -> Icons.Rounded.ErrorOutline
              else -> Icons.Outlined.MusicNote
            },
          contentDescription = null,
          tint =
            when (item.status) {
              AdminUploadItemStatus.DONE -> Color(0xFF34D399)
              AdminUploadItemStatus.FAILED -> VynozaError
              AdminUploadItemStatus.DUPLICATE_SKIPPED -> Color(0xFFFBBF24)
              else -> VynozaLavenderSoft
            },
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = item.title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "${item.artistName} • ${item.genre} • ${formatTrackDuration(item.durationSeconds)} • ${formatBytes(item.fileSizeBytes)}",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.68f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        if (item.status == AdminUploadItemStatus.QUEUED) {
          IconButton(onClick = onEdit, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Outlined.Edit, contentDescription = "Edit queued metadata", tint = Color.White)
          }
        }
        if (item.status != AdminUploadItemStatus.UPLOADING && item.status != AdminUploadItemStatus.SAVING) {
          IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.Close, contentDescription = "Remove from queue", tint = Color.White.copy(alpha = 0.7f))
          }
        }
      }

      if (item.status == AdminUploadItemStatus.UPLOADING || item.status == AdminUploadItemStatus.SAVING) {
        LinearProgressIndicator(
          progress = { item.progress },
          modifier = Modifier.fillMaxWidth().height(5.dp),
          color = VynozaPurplePrimary,
          trackColor = Color.White.copy(alpha = 0.14f),
        )
        Text(
          text =
            if (item.status == AdminUploadItemStatus.SAVING) {
              "Saving metadata to VYNOZA library..."
            } else {
              "Uploading audio (${(item.progress * 100).toInt()}%)..."
            },
          style = MaterialTheme.typography.labelSmall,
          color = VynozaLavenderSoft,
        )
      }

      if (item.status == AdminUploadItemStatus.FAILED && !item.errorMessage.isNullOrBlank()) {
        Text(
          text = item.errorMessage,
          style = MaterialTheme.typography.bodySmall,
          color = VynozaError,
        )
        if (item.sha256.isNotBlank() && item.durationSeconds > 0) {
          OutlinedButton(
            onClick = onRetry,
            modifier =
              Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("admin_music_retry_item_${item.queueId}"),
          ) {
            Text(stringResource(R.string.admin_music_retry))
          }
        }
      }

      if (item.status == AdminUploadItemStatus.DUPLICATE_SKIPPED && !item.duplicateReason.isNullOrBlank()) {
        Text(
          text = item.duplicateReason,
          style = MaterialTheme.typography.bodySmall,
          color = Color(0xFFFDE68A),
        )
        if (!item.isExactHashDuplicate) {
          OutlinedButton(
            onClick = onOverrideDuplicate,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
          ) {
            Text("Upload Anyway")
          }
        }
      }
    }
  }
}

@Composable
private fun CatalogTrackRow(
  track: VynozaLibraryTrack,
  isPlaying: Boolean,
  isBuffering: Boolean,
  isBusy: Boolean,
  onTogglePreview: () -> Unit,
  onTogglePublished: () -> Unit,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
) {
  Surface(
    color = VynozaSurfaceDeep,
    shape = RoundedCornerShape(14.dp),
    modifier = Modifier.fillMaxWidth().testTag("admin_music_catalog_item_${track.id}"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onTogglePreview,
        modifier = Modifier.size(48.dp),
      ) {
        if (isBuffering) {
          CircularProgressIndicator(
            modifier = Modifier.size(20.dp),
            strokeWidth = 2.dp,
            color = VynozaLavenderSoft,
          )
        } else {
          Icon(
            imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
            contentDescription = if (isPlaying) "Pause preview" else "Preview track",
            tint = Color.White,
          )
        }
      }

      Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
        Text(
          text = track.title,
          style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
          color = Color.White,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "${track.artistName} • ${track.genre} • ${formatTrackDuration(track.durationSeconds)}",
          style = MaterialTheme.typography.labelSmall,
          color = Color.White.copy(alpha = 0.7f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = if (track.published) "Published • Live in Create Studio" else "Draft • Hidden from users",
          style = MaterialTheme.typography.labelSmall,
          color = if (track.published) Color(0xFF34D399) else Color(0xFFFBBF24),
        )
      }

      if (isBusy) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = VynozaPurplePrimary)
      } else {
        Switch(
          checked = track.published,
          onCheckedChange = { onTogglePublished() },
        )
        IconButton(
          onClick = onEdit,
          modifier = Modifier.size(48.dp).testTag("admin_music_edit_track_${track.id}"),
        ) {
          Icon(Icons.Outlined.Edit, contentDescription = "Edit track", tint = Color.White)
        }
        IconButton(
          onClick = onDelete,
          modifier = Modifier.size(48.dp).testTag("admin_music_delete_track_${track.id}"),
        ) {
          Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete track", tint = VynozaError)
        }
      }
    }
  }
}

@Composable
private fun TrackMetadataEditorDialog(
  initialTitle: String,
  initialArtist: String,
  initialGenre: String,
  initialMood: String,
  initialPublished: Boolean,
  onDismiss: () -> Unit,
  onSave: (title: String, artistName: String, genre: String, mood: String, published: Boolean) -> Unit,
) {
  var title by remember { mutableStateOf(initialTitle) }
  var artist by remember { mutableStateOf(initialArtist) }
  var genre by remember { mutableStateOf(initialGenre.ifBlank { "Electronic" }) }
  var mood by remember { mutableStateOf(initialMood) }
  var published by remember { mutableStateOf(initialPublished) }

  val presetGenres =
    remember {
      AudiusDiscoveryCategory.entries.mapNotNull { it.apiGenre }
    }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Edit Track Details") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = title,
          onValueChange = { title = it.take(120) },
          label = { Text("Track Title") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_music_edit_title_input"),
        )
        OutlinedTextField(
          value = artist,
          onValueChange = { artist = it.take(100) },
          label = { Text("Artist / Creator") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_music_edit_artist_input"),
        )
        OutlinedTextField(
          value = genre,
          onValueChange = { genre = it.take(50) },
          label = { Text("Genre") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_music_edit_genre_input"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          presetGenres.take(3).forEach { chipGenre ->
            FilterChip(
              selected = genre.equals(chipGenre, ignoreCase = true),
              onClick = { genre = chipGenre },
              label = { Text(chipGenre) },
            )
          }
        }
        OutlinedTextField(
          value = mood,
          onValueChange = { mood = it.take(50) },
          label = { Text("Mood (optional)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_music_edit_mood_input"),
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text("Published to Create Studio", style = MaterialTheme.typography.bodyMedium)
          Switch(checked = published, onCheckedChange = { published = it })
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onSave(title, artist, genre, mood, published) },
        enabled = title.trim().isNotEmpty() && artist.trim().isNotEmpty() && genre.trim().isNotEmpty(),
      ) {
        Text("Save")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.studio_music_cancel))
      }
    },
  )
}

private fun formatTrackDuration(totalSeconds: Int): String {
  val safe = totalSeconds.coerceAtLeast(0)
  val mins = safe / 60
  val secs = safe % 60
  return String.format(Locale.US, "%d:%02d", mins, secs)
}

private fun formatBytes(bytes: Long): String {
  val safe = bytes.coerceAtLeast(0L)
  return when {
    safe < 1024L -> "$safe B"
    safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
  }
}
