package com.vynoza.app.ui.admin

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.vynoza.app.R
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.core.templates.VideoTemplateCategory
import com.vynoza.app.core.templates.VideoTemplateRecord
import com.vynoza.app.core.templates.VideoTemplateStatus
import com.vynoza.app.ui.components.VynozaEmptyStateCard
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer
import com.vynoza.app.ui.theme.VynozaWarning

@Composable
fun AdminTemplateManagerScreen(
  viewModel: AdminTemplateManagerViewModel,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  val videoPicker =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
      if (uri != null) viewModel.uploadPreviewVideo(context, uri)
    }

  val coverPicker =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
      if (uri != null) viewModel.uploadCoverImage(context, uri)
    }

  BackHandler {
    if (uiState.activeForm != null) viewModel.closeForm() else onBack()
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("admin_template_manager_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 680.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = { if (uiState.activeForm != null) viewModel.closeForm() else onBack() },
          modifier = Modifier.size(48.dp).testTag("admin_templates_back_button"),
        ) {
          Icon(
            Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.admin_dashboard_back),
            tint = VynozaTextPrimary,
          )
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
          Text(
            text = stringResource(R.string.admin_templates_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
          )
          Text(
            text = stringResource(R.string.admin_templates_subtitle),
            style = MaterialTheme.typography.labelSmall,
            color = VynozaLavenderSoft,
          )
        }
        if (uiState.activeForm == null) {
          IconButton(
            onClick = viewModel::refresh,
            modifier = Modifier.size(48.dp).testTag("admin_templates_refresh_button"),
          ) {
            Icon(Icons.Outlined.Refresh, contentDescription = "Refresh templates", tint = VynozaLavenderSoft)
          }
          IconButton(
            onClick = viewModel::startCreateForm,
            modifier = Modifier.size(48.dp).testTag("admin_templates_add_button"),
          ) {
            Icon(Icons.Rounded.Add, contentDescription = "New template", tint = Color.White)
          }
        }
      }

      val banner = uiState.errorMessage ?: uiState.statusMessage
      if (!banner.isNullOrBlank()) {
        val isError = uiState.errorMessage != null
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = if (isError) VynozaError.copy(alpha = 0.16f) else VynozaVioletContainer,
          border = BorderStroke(1.dp, if (isError) VynozaError.copy(alpha = 0.55f) else VynozaPurplePrimary),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = banner,
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = viewModel::dismissMessages) {
              Text(stringResource(R.string.dismiss))
            }
          }
        }
      }

      val form = uiState.activeForm
      if (form != null) {
        Column(
          modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          OutlinedTextField(
            value = form.name,
            onValueChange = { v -> viewModel.updateForm { it.copy(name = v.take(80)) } },
            label = { Text("Template Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("admin_template_name_input"),
          )
          OutlinedTextField(
            value = form.description,
            onValueChange = { v -> viewModel.updateForm { it.copy(description = v.take(400)) } },
            label = { Text("Description") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth().testTag("admin_template_desc_input"),
          )
          Text("Category", style = MaterialTheme.typography.labelLarge, color = VynozaLavenderSoft)
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            VideoTemplateCategory.entries.forEach { cat ->
              FilterChip(
                selected = form.category == cat,
                onClick = { viewModel.updateForm { it.copy(category = cat) } },
                label = { Text(cat.label) },
              )
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            OutlinedButton(
              onClick = {
                videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
              },
              enabled = !uiState.isUploadingVideo,
              modifier = Modifier.weight(1f).height(48.dp).testTag("admin_template_upload_video_button"),
            ) {
              if (uiState.isUploadingVideo) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              } else {
                Icon(Icons.Rounded.MovieCreation, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (form.previewVideoUrl.isNotBlank()) "Replace MP4" else "Upload MP4", maxLines = 1)
              }
            }
            OutlinedButton(
              onClick = {
                coverPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
              },
              enabled = !uiState.isUploadingCover,
              modifier = Modifier.weight(1f).height(48.dp).testTag("admin_template_upload_cover_button"),
            ) {
              if (uiState.isUploadingCover) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              } else {
                Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (form.coverImageUrl.isNotBlank()) "Replace Cover" else "Upload Cover", maxLines = 1)
              }
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column {
              Text("Required Photos: ${form.requiredPhotoCount}", style = MaterialTheme.typography.bodyMedium, color = Color.White)
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                  onClick = { viewModel.updateForm { it.copy(requiredPhotoCount = (it.requiredPhotoCount - 1).coerceAtLeast(0)) } },
                  modifier = Modifier.height(48.dp),
                ) { Text("-") }
                OutlinedButton(
                  onClick = { viewModel.updateForm { it.copy(requiredPhotoCount = (it.requiredPhotoCount + 1).coerceAtMost(20)) } },
                  modifier = Modifier.height(48.dp),
                ) { Text("+") }
              }
            }
            Column {
              Text("Required Videos: ${form.requiredVideoCount}", style = MaterialTheme.typography.bodyMedium, color = Color.White)
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                  onClick = { viewModel.updateForm { it.copy(requiredVideoCount = (it.requiredVideoCount - 1).coerceAtLeast(0)) } },
                  modifier = Modifier.height(48.dp),
                ) { Text("-") }
                OutlinedButton(
                  onClick = { viewModel.updateForm { it.copy(requiredVideoCount = (it.requiredVideoCount + 1).coerceAtMost(20)) } },
                  modifier = Modifier.height(48.dp),
                ) { Text("+") }
              }
            }
          }

          Text("Filter / Effect", style = MaterialTheme.typography.labelLarge, color = VynozaLavenderSoft)
          LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(StudioEffectCatalog.presets, key = { it.id }) { preset ->
              FilterChip(
                selected = form.effectPresetId == preset.id,
                onClick = { viewModel.updateForm { it.copy(effectPresetId = preset.id) } },
                label = { Text(preset.name) },
              )
            }
          }

          Text("Transition", style = MaterialTheme.typography.labelLarge, color = VynozaLavenderSoft)
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EditorTransitionStyle.entries.forEach { style ->
              FilterChip(
                selected = form.transitionStyle == style,
                onClick = { viewModel.updateForm { it.copy(transitionStyle = style) } },
                label = { Text(style.label) },
              )
            }
          }

          OutlinedTextField(
            value = form.textPlaceholder,
            onValueChange = { v -> viewModel.updateForm { it.copy(textPlaceholder = v.take(120)) } },
            label = { Text("Default Text Placeholder (Optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
          )

          if (uiState.libraryTracks.isNotEmpty()) {
            Text("Music Reference (VYNOZA Library)", style = MaterialTheme.typography.labelLarge, color = VynozaLavenderSoft)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              item {
                FilterChip(
                  selected = form.musicTrackId.isBlank(),
                  onClick = { viewModel.updateForm { it.copy(musicTrackId = "", musicTitle = "", musicStreamUrl = "") } },
                  label = { Text("None") },
                )
              }
              items(uiState.libraryTracks, key = { it.id }) { track ->
                FilterChip(
                  selected = form.musicTrackId == track.id,
                  onClick = {
                    viewModel.updateForm {
                      it.copy(
                        musicTrackId = track.id,
                        musicTitle = track.title,
                        musicStreamUrl = track.streamUrl,
                      )
                    }
                  },
                  label = { Text(track.title.take(20)) },
                )
              }
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text("Featured in Templates", style = MaterialTheme.typography.bodyMedium, color = Color.White)
            Switch(
              checked = form.featured,
              onCheckedChange = { checked -> viewModel.updateForm { it.copy(featured = checked) } },
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            OutlinedButton(
              onClick = { viewModel.saveForm(VideoTemplateStatus.DRAFT) },
              enabled = !uiState.isSaving,
              modifier = Modifier.weight(1f).height(48.dp).testTag("admin_template_save_draft_button"),
            ) {
              Text("Save Draft")
            }
            Button(
              onClick = { viewModel.saveForm(VideoTemplateStatus.PUBLISHED) },
              enabled = !uiState.isSaving,
              colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
              modifier = Modifier.weight(1f).height(48.dp).testTag("admin_template_publish_button"),
            ) {
              if (uiState.isSaving) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
              } else {
                Text("Publish")
              }
            }
          }
        }
      } else if (uiState.isLoading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(color = VynozaPurplePrimary)
        }
      } else if (uiState.templates.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
          VynozaEmptyStateCard(
            icon = Icons.Outlined.AutoAwesome,
            title = "No reusable templates yet",
            subtitle = "Create a real template with an MP4 preview video, cover image, required media counts, and optional VYNOZA Library music.",
            actionLabel = "Create Template",
            onActionClick = viewModel::startCreateForm,
          )
        }
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          items(uiState.templates, key = { it.templateId }) { tpl ->
            AdminTemplateCard(
              template = tpl,
              onEdit = { viewModel.startEditForm(tpl) },
              onTogglePublish = { viewModel.togglePublishStatus(tpl) },
              onDelete = { viewModel.deleteTemplate(tpl.templateId) },
            )
          }
        }
      }
    }
  }
}

@Composable
private fun AdminTemplateCard(
  template: VideoTemplateRecord,
  onEdit: () -> Unit,
  onTogglePublish: () -> Unit,
  onDelete: () -> Unit,
) {
  val statusColor =
    when (template.status) {
      VideoTemplateStatus.PUBLISHED -> VynozaSuccess
      VideoTemplateStatus.UNPUBLISHED -> VynozaWarning
      VideoTemplateStatus.DRAFT -> VynozaTextSecondary
    }
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth().testTag("admin_template_card_${template.templateId}"),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
          modifier = Modifier
            .size(width = 56.dp, height = 74.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(VynozaSurfaceDeep),
          contentAlignment = Alignment.Center,
        ) {
          if (template.coverImageUrl.startsWith("https://")) {
            AsyncImage(
              model = template.coverImageUrl,
              contentDescription = template.name,
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          } else {
            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = VynozaLavenderSoft)
          }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
          Text(
            text = template.name,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "${template.category.label} • ${template.mediaRequirementSummary} • ${template.durationSeconds}s",
            style = MaterialTheme.typography.labelSmall,
            color = VynozaTextSecondary,
          )
          Text(
            text = template.status.label + if (template.featured) " • Featured" else "",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = statusColor,
          )
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onEdit, modifier = Modifier.height(48.dp)) {
          Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("Edit")
        }
        OutlinedButton(onClick = onTogglePublish, modifier = Modifier.height(48.dp)) {
          Text(if (template.status == VideoTemplateStatus.PUBLISHED) "Unpublish" else "Publish")
        }
        Spacer(modifier = Modifier.weight(1f))
        IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
          Icon(Icons.Outlined.Delete, contentDescription = "Delete template", tint = VynozaError)
        }
      }
    }
  }
}
