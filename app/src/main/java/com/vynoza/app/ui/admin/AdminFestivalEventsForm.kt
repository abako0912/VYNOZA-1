package com.vynoza.app.ui.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.vynoza.app.core.events.AppEventTheme
import com.vynoza.app.core.events.AppLauncherIconKey
import com.vynoza.app.core.events.VynozaEventEvaluator
import com.vynoza.app.ui.events.HomeFestiveEventBanner
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary
import java.util.Calendar
import java.util.TimeZone

private enum class EventDateTarget { START, END }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminFestivalEventFormContent(
  form: AdminEventFormState,
  isSaving: Boolean,
  isUploadingBanner: Boolean,
  isUploadingLogo: Boolean,
  onUpdateForm: ((AdminEventFormState) -> AdminEventFormState) -> Unit,
  onPickBanner: () -> Unit,
  onPickLogo: () -> Unit,
  onPreview: () -> Unit,
  onSave: () -> Unit,
  onCancel: () -> Unit,
) {
  var dateTarget by remember { mutableStateOf<EventDateTarget?>(null) }
  var pendingDateMillis by remember { mutableStateOf<Long?>(null) }

  dateTarget?.let { target ->
    val initialEpoch =
      if (target == EventDateTarget.START) form.startAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
      else form.endAtMs.takeIf { it > 0L } ?: (System.currentTimeMillis() + 86_400_000L)
    if (pendingDateMillis == null) {
      val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialEpoch)
      DatePickerDialog(
        onDismissRequest = {
          dateTarget = null
          pendingDateMillis = null
        },
        confirmButton = {
          TextButton(
            onClick = {
              pendingDateMillis = datePickerState.selectedDateMillis ?: initialEpoch
            }
          ) {
            Text("Next: Time", color = VynozaLavenderSoft)
          }
        },
        dismissButton = {
          TextButton(
            onClick = {
              dateTarget = null
              pendingDateMillis = null
            }
          ) {
            Text("Cancel")
          }
        },
      ) {
        DatePicker(state = datePickerState)
      }
    } else {
      val initialCal = Calendar.getInstance().apply { timeInMillis = initialEpoch }
      val timeState = rememberTimePickerState(
        initialHour = initialCal.get(Calendar.HOUR_OF_DAY),
        initialMinute = initialCal.get(Calendar.MINUTE),
        is24Hour = true,
      )
      AlertDialog(
        onDismissRequest = {
          dateTarget = null
          pendingDateMillis = null
        },
        containerColor = VynozaSurfaceElevated,
        title = {
          Text(
            if (target == EventDateTarget.START) "Start time (local)" else "End time (local)",
            color = VynozaTextPrimary,
          )
        },
        text = { TimePicker(state = timeState) },
        confirmButton = {
          Button(
            onClick = {
              val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = pendingDateMillis ?: initialEpoch
              }
              val localCal = Calendar.getInstance().apply {
                set(
                  utcCal.get(Calendar.YEAR),
                  utcCal.get(Calendar.MONTH),
                  utcCal.get(Calendar.DAY_OF_MONTH),
                  timeState.hour,
                  timeState.minute,
                  if (target == EventDateTarget.END) 59 else 0,
                )
                set(Calendar.MILLISECOND, 0)
              }
              onUpdateForm { current ->
                if (target == EventDateTarget.START) current.copy(startAtMs = localCal.timeInMillis)
                else current.copy(endAtMs = localCal.timeInMillis)
              }
              dateTarget = null
              pendingDateMillis = null
            }
          ) {
            Text("Set Time")
          }
        },
        dismissButton = {
          TextButton(
            onClick = {
              dateTarget = null
              pendingDateMillis = null
            }
          ) {
            Text("Cancel")
          }
        },
      )
    }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 16.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(
      text = "Live Home Banner Preview",
      style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
      color = VynozaLavenderSoft,
    )
    HomeFestiveEventBanner(
      event = form.toEvent().copy(
        eventId = form.eventId.ifBlank { "preview" },
        title = form.title.ifBlank { "Event Title" },
        greetingMessage = form.greetingMessage.ifBlank { "Greeting message preview appears here." },
      ),
      onClick = onPreview,
      onDismiss = {},
      useBundledNewYearPreviewFallback = form.usesBundledNewYearPreview && form.bannerUrl.isBlank(),
    )

    OutlinedTextField(
      value = form.eventId,
      onValueChange = { if (!form.isEditingExisting) onUpdateForm { f -> f.copy(eventId = it) } },
      enabled = !form.isEditingExisting,
      label = { Text("Event ID (auto-generated if blank)") },
      singleLine = true,
      modifier = Modifier.fillMaxWidth().testTag("admin_events_id_input"),
    )

    OutlinedTextField(
      value = form.title,
      onValueChange = { value ->
        if (value.length <= VynozaEventEvaluator.MAX_TITLE_LENGTH) {
          onUpdateForm { f -> f.copy(title = value) }
        }
      },
      label = { Text("Event Title") },
      supportingText = { Text("${form.title.length}/${VynozaEventEvaluator.MAX_TITLE_LENGTH}") },
      singleLine = true,
      modifier = Modifier.fillMaxWidth().testTag("admin_events_title_input"),
    )

    OutlinedTextField(
      value = form.greetingMessage,
      onValueChange = { value ->
        if (value.length <= VynozaEventEvaluator.MAX_GREETING_LENGTH) {
          onUpdateForm { f -> f.copy(greetingMessage = value) }
        }
      },
      label = { Text("Greeting Message") },
      supportingText = { Text("${form.greetingMessage.length}/${VynozaEventEvaluator.MAX_GREETING_LENGTH}") },
      minLines = 2,
      maxLines = 4,
      modifier = Modifier.fillMaxWidth().testTag("admin_events_greeting_input"),
    )

    Text(
      text = "Celebration Theme",
      style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
      color = VynozaLavenderSoft,
    )
    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      AppEventTheme.entries.forEach { theme ->
        FilterChip(
          selected = form.theme == theme,
          onClick = { onUpdateForm { f -> f.copy(theme = theme) } },
          label = { Text(theme.displayName) },
        )
      }
    }

    Text(
      text = "Android Launcher Icon Alias",
      style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
      color = VynozaLavenderSoft,
    )
    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      AppLauncherIconKey.entries.forEach { iconKey ->
        FilterChip(
          selected = form.launcherIconKey == iconKey,
          onClick = { onUpdateForm { f -> f.copy(launcherIconKey = iconKey) } },
          label = { Text(iconKey.displayName) },
          modifier = Modifier.testTag("admin_events_icon_${iconKey.wireValue}"),
        )
      }
    }
    Text(
      text = "Only bundled APK icons can switch remotely via PackageManager. Uploaded logos below apply inside the app.",
      style = MaterialTheme.typography.bodySmall,
      color = VynozaTextMuted,
    )

    // Schedule Date/Time Pickers
    Surface(
      shape = RoundedCornerShape(16.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          text = "Schedule Window",
          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
          color = VynozaTextPrimary,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(
            onClick = { dateTarget = EventDateTarget.START },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("admin_events_start_picker"),
          ) {
            Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.size(6.dp))
            Column {
              Text("Start", style = MaterialTheme.typography.labelSmall, color = VynozaTextMuted)
              Text(
                VynozaEventEvaluator.formatDateTime(form.startAtMs),
                style = MaterialTheme.typography.labelSmall,
                color = VynozaTextPrimary,
              )
            }
          }
          OutlinedButton(
            onClick = { dateTarget = EventDateTarget.END },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("admin_events_end_picker"),
          ) {
            Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.size(6.dp))
            Column {
              Text("End", style = MaterialTheme.typography.labelSmall, color = VynozaTextMuted)
              Text(
                VynozaEventEvaluator.formatDateTime(form.endAtMs),
                style = MaterialTheme.typography.labelSmall,
                color = VynozaTextPrimary,
              )
            }
          }
        }
      }
    }

    // Cloudinary Asset Uploads (vynoza/events)
    Surface(
      shape = RoundedCornerShape(16.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          text = "Cloudinary Assets (vynoza/events)",
          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
          color = VynozaTextPrimary,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(
            onClick = onPickBanner,
            enabled = !isUploadingBanner,
            modifier = Modifier.weight(1f).height(48.dp).testTag("admin_events_upload_banner_button"),
          ) {
            if (isUploadingBanner) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
              Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.size(6.dp))
              Text("Upload Banner")
            }
          }
          OutlinedButton(
            onClick = onPickLogo,
            enabled = !isUploadingLogo,
            modifier = Modifier.weight(1f).height(48.dp).testTag("admin_events_upload_logo_button"),
          ) {
            if (isUploadingLogo) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
              Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.size(6.dp))
              Text("Upload Logo")
            }
          }
        }
        if (VynozaEventEvaluator.sanitizeCloudinaryAssetUrl(form.festiveLogoUrl) != null) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AsyncImage(
              model = form.festiveLogoUrl,
              contentDescription = "Uploaded festive logo",
              contentScale = ContentScale.Crop,
              modifier = Modifier.size(40.dp),
            )
            Text("Festive logo ready", style = MaterialTheme.typography.labelSmall, color = VynozaLavenderSoft)
          }
        }
        OutlinedTextField(
          value = form.bannerUrl,
          onValueChange = { onUpdateForm { f -> f.copy(bannerUrl = it, usesBundledNewYearPreview = false) } },
          label = { Text("Banner URL (optional, Cloudinary idkq3e9l)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_events_banner_url_input"),
        )
        OutlinedTextField(
          value = form.festiveLogoUrl,
          onValueChange = { onUpdateForm { f -> f.copy(festiveLogoUrl = it) } },
          label = { Text("Festive Logo URL (optional, Cloudinary idkq3e9l)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("admin_events_logo_url_input"),
        )
      }
    }

    // Enable Toggle
    Surface(
      shape = RoundedCornerShape(16.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "Enable Event Remotely",
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = VynozaTextPrimary,
          )
          Text(
            text = if (form.enabled) {
              "Active automatically within its scheduled dates."
            } else {
              "Kept disabled until you activate it."
            },
            style = MaterialTheme.typography.bodySmall,
            color = VynozaTextSecondary,
          )
        }
        Switch(
          checked = form.enabled,
          onCheckedChange = { checked -> onUpdateForm { f -> f.copy(enabled = checked) } },
          modifier = Modifier.testTag("admin_events_form_enabled_switch"),
        )
      }
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      OutlinedButton(
        onClick = onPreview,
        modifier = Modifier.weight(1f).height(48.dp).testTag("admin_events_form_preview_button"),
      ) {
        Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.size(6.dp))
        Text("Preview")
      }
      Button(
        onClick = onSave,
        enabled = !isSaving && !isUploadingBanner && !isUploadingLogo,
        colors = ButtonDefaults.buttonColors(
          containerColor = Color(0xFFF5C85B),
          contentColor = Color(0xFF1A0A2E),
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.weight(1f).height(48.dp).testTag("admin_events_save_button"),
      ) {
        if (isSaving) {
          CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color(0xFF1A0A2E))
        } else {
          Text("Save Event", fontWeight = FontWeight.Bold)
        }
      }
    }
    TextButton(
      onClick = onCancel,
      modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp),
    ) {
      Text("Cancel", color = VynozaTextSecondary)
    }
    Spacer(modifier = Modifier.height(16.dp))
  }
}
