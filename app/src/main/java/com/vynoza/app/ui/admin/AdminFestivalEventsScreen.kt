package com.vynoza.app.ui.admin

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import com.vynoza.app.core.events.AppEvent
import com.vynoza.app.core.events.AppEventStatus
import com.vynoza.app.core.events.AppLauncherIconKey
import com.vynoza.app.core.events.VynozaEventEvaluator
import com.vynoza.app.ui.components.VynozaEmptyStateCard
import com.vynoza.app.ui.events.FestiveEventGreetingDialog
import com.vynoza.app.ui.events.palette
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaWarning

@Composable
fun AdminFestivalEventsScreen(
  viewModel: AdminFestivalEventsViewModel,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val nowMs = viewModel.nowMs()
  val filteredEvents = uiState.filteredEvents(nowMs)

  val bannerPicker =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
      if (uri != null) viewModel.uploadBanner(context, uri)
    }
  val logoPicker =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
      if (uri != null) viewModel.uploadLogo(context, uri)
    }

  val handleBack: () -> Unit = {
    if (uiState.activeForm != null) {
      viewModel.closeForm()
    } else {
      onBack()
    }
  }
  BackHandler(onBack = handleBack)

  uiState.previewEvent?.let { previewEvent ->
    FestiveEventGreetingDialog(
      event = previewEvent,
      onDismiss = viewModel::closePreview,
      previewLabel = "ADMIN PREVIEW",
      useBundledNewYearPreviewFallback = uiState.previewUsesBundledNewYearFallback,
    )
  }

  uiState.deleteTargetEvent?.let { target ->
    AlertDialog(
      onDismissRequest = viewModel::cancelDelete,
      containerColor = VynozaSurfaceElevated,
      title = { Text("Delete event?", color = VynozaTextPrimary) },
      text = {
        Text(
          "This removes '${target.title}' from Firestore. Users will automatically revert to default VYNOZA branding if it was active.",
          color = VynozaTextSecondary,
        )
      },
      confirmButton = {
        Button(
          onClick = viewModel::confirmDelete,
          colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
          modifier = Modifier.testTag("admin_events_confirm_delete_button"),
        ) {
          Text("Delete")
        }
      },
      dismissButton = {
        TextButton(onClick = viewModel::cancelDelete) {
          Text("Cancel", color = VynozaLavenderSoft)
        }
      },
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("admin_events_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 680.dp)) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = handleBack,
          modifier = Modifier.testTag("admin_events_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            tint = VynozaTextPrimary,
          )
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
          Text(
            text = stringResource(R.string.admin_events_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
          )
          Text(
            text = if (uiState.activeForm != null) "Edit celebration recipe" else "Remote banners, logos & schedules",
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFFF5C85B),
          )
        }
        if (uiState.activeForm == null) {
          IconButton(
            onClick = viewModel::refresh,
            modifier = Modifier.testTag("admin_events_refresh_button"),
          ) {
            Icon(
              imageVector = Icons.Outlined.Refresh,
              contentDescription = "Refresh events",
              tint = VynozaLavenderSoft,
            )
          }
        }
      }

      uiState.errorMessage?.let { err ->
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = VynozaError.copy(alpha = 0.14f),
          border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.5f)),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
          Text(
            text = err,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaError,
            modifier = Modifier.padding(12.dp),
          )
        }
      }
      uiState.statusMessage?.let { msg ->
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = VynozaSuccess.copy(alpha = 0.14f),
          border = BorderStroke(1.dp, VynozaSuccess.copy(alpha = 0.5f)),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
          Text(
            text = msg,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaSuccess,
            modifier = Modifier.padding(12.dp),
          )
        }
      }

      val form = uiState.activeForm
      if (form != null) {
        AdminFestivalEventFormContent(
          form = form,
          isSaving = uiState.isSaving,
          isUploadingBanner = uiState.isUploadingBanner,
          isUploadingLogo = uiState.isUploadingLogo,
          onUpdateForm = viewModel::updateForm,
          onPickBanner = {
            bannerPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
          },
          onPickLogo = {
            logoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
          },
          onPreview = viewModel::openPreviewForForm,
          onSave = viewModel::saveForm,
          onCancel = viewModel::closeForm,
        )
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize().testTag("admin_events_list"),
          contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          item(key = "preset_strip") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Text(
                text = "Create from Celebration Template",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = VynozaLavenderSoft,
              )
              Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                viewModel.presets.forEach { preset ->
                  val palette = preset.theme.palette()
                  Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.startColor.copy(alpha = 0.9f),
                    border = BorderStroke(1.dp, palette.borderColor.copy(alpha = 0.65f)),
                    modifier = Modifier
                      .clip(RoundedCornerShape(14.dp))
                      .clickable { viewModel.startNewFromPreset(preset) }
                      .testTag("admin_events_preset_${preset.presetId}"),
                  ) {
                    Row(
                      modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                      Icon(
                        imageVector = if (preset.presetId == "custom") Icons.Rounded.Add else Icons.Rounded.Celebration,
                        contentDescription = null,
                        tint = palette.accentGold,
                        modifier = Modifier.size(18.dp),
                      )
                      Column {
                        Text(
                          text = preset.label,
                          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                          color = palette.accentGold,
                        )
                        if (preset.presetId == "new_year_2027") {
                          Text(
                            text = "Jan 1–2, 2027 • Disabled by default",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.onBannerText.copy(alpha = 0.8f),
                          )
                        }
                      }
                    }
                  }
                }
              }
            }
          }

          item(key = "filter_chips") {
            Row(
              modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              AdminEventFilter.entries.forEach { filter ->
                FilterChip(
                  selected = uiState.filter == filter,
                  onClick = { viewModel.selectFilter(filter) },
                  label = { Text(filter.label) },
                  colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = VynozaPurplePrimary.copy(alpha = 0.35f),
                    selectedLabelColor = VynozaLavenderSoft,
                  ),
                  modifier = Modifier.testTag("admin_events_filter_${filter.name.lowercase()}"),
                )
              }
            }
          }

          if (uiState.isLoading) {
            item(key = "loading") {
              Box(modifier = Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = VynozaPurplePrimary)
              }
            }
          } else if (filteredEvents.isEmpty()) {
            item(key = "empty") {
              VynozaEmptyStateCard(
                icon = Icons.Rounded.Schedule,
                title = "No ${uiState.filter.label.lowercase()} events",
                subtitle = "Select a celebration template above (like New Year 2027) to prepare a scheduled event. Events stay disabled until you activate them.",
              )
            }
          } else {
            items(filteredEvents, key = { it.eventId }) { event ->
              AdminEventCard(
                event = event,
                status = VynozaEventEvaluator.classifyStatus(event, nowMs),
                onToggleEnabled = { enabled -> viewModel.toggleEnabled(event, enabled) },
                onPreview = { viewModel.openPreviewForEvent(event) },
                onEdit = { viewModel.startEdit(event) },
                onDelete = { viewModel.requestDelete(event) },
              )
            }
          }

          item(key = "icon_note") {
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = VynozaSurfaceDeep,
              border = BorderStroke(1.dp, VynozaBorderSubtle),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = "Note: Arbitrary remote image URLs cannot replace Android home-screen launcher icons. Only predefined icons bundled in this APK (Default VYNOZA and New Year 2027) can be switched remotely via activity aliases. In-app banners and festive logos update immediately from Cloudinary vynoza/events.",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaTextMuted,
                modifier = Modifier.padding(14.dp),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AdminEventCard(
  event: AppEvent,
  status: AppEventStatus,
  onToggleEnabled: (Boolean) -> Unit,
  onPreview: () -> Unit,
  onEdit: () -> Unit,
  onDelete: () -> Unit,
) {
  val palette = event.theme.palette()
  val statusColor =
    when (status) {
      AppEventStatus.ACTIVE -> VynozaSuccess
      AppEventStatus.SCHEDULED -> Color(0xFFF5C85B)
      AppEventStatus.DISABLED -> VynozaTextMuted
      AppEventStatus.EXPIRED -> VynozaWarning
      AppEventStatus.INVALID -> VynozaError
    }
  val safeBannerUrl = VynozaEventEvaluator.sanitizeCloudinaryAssetUrl(event.bannerUrl)

  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, if (status == AppEventStatus.ACTIVE) palette.borderColor else VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth().testTag("admin_event_card_${event.eventId}"),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(92.dp)
          .background(Brush.horizontalGradient(listOf(palette.startColor, palette.endColor)))
      ) {
        if (safeBannerUrl != null) {
          AsyncImage(
            model = safeBannerUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        }
        Box(
          modifier = Modifier
            .matchParentSize()
            .background(
              Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)))
            )
        )
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = statusColor.copy(alpha = 0.22f),
          border = BorderStroke(1.dp, statusColor.copy(alpha = 0.75f)),
          modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
        ) {
          Text(
            text = status.label.uppercase(),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = statusColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
        if (event.launcherIconKey == AppLauncherIconKey.NEW_YEAR_2027) {
          Surface(
            shape = RoundedCornerShape(999.dp),
            color = palette.accentGold.copy(alpha = 0.22f),
            border = BorderStroke(1.dp, palette.accentGold.copy(alpha = 0.7f)),
            modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
          ) {
            Text(
              text = "NY 2027 Icon",
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
              color = palette.accentGold,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }
        Text(
          text = event.title,
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
          color = palette.onBannerText,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 12.dp, vertical = 8.dp),
        )
      }

      Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text(
          text = event.greetingMessage,
          style = MaterialTheme.typography.bodySmall,
          color = VynozaTextSecondary,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = VynozaEventEvaluator.formatEventWindow(event.startAtMs, event.endAtMs),
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextMuted,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(
              checked = event.enabled,
              onCheckedChange = onToggleEnabled,
              modifier = Modifier.testTag("admin_event_toggle_${event.eventId}"),
            )
            Text(
              text = if (event.enabled) "Enabled" else "Disabled",
              style = MaterialTheme.typography.labelMedium,
              color = if (event.enabled) VynozaSuccess else VynozaTextMuted,
            )
          }
          Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPreview, modifier = Modifier.testTag("admin_event_preview_${event.eventId}")) {
              Icon(Icons.Outlined.Visibility, contentDescription = "Preview event", tint = VynozaLavenderSoft)
            }
            IconButton(onClick = onEdit, modifier = Modifier.testTag("admin_event_edit_${event.eventId}")) {
              Icon(Icons.Outlined.Edit, contentDescription = "Edit event", tint = VynozaTextPrimary)
            }
            IconButton(onClick = onDelete, modifier = Modifier.testTag("admin_event_delete_${event.eventId}")) {
              Icon(Icons.Outlined.Delete, contentDescription = "Delete event", tint = VynozaError)
            }
          }
        }
      }
    }
  }
}
