package com.vynoza.app.ui.admin

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.data.moderation.ModerationAction
import com.vynoza.app.data.moderation.ModerationReportItem
import com.vynoza.app.data.moderation.ModerationStatusTab
import com.vynoza.app.data.moderation.ReportTargetType
import com.vynoza.app.ui.components.VynozaEmptyStateCard
import com.vynoza.app.ui.components.VynozaErrorCard
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaVioletContainer
import com.vynoza.app.ui.theme.VynozaWarning
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PendingModerationConfirm(
  val report: ModerationReportItem,
  val action: ModerationAction,
  val title: String,
  val body: String,
  val destructive: Boolean,
)

@Composable
fun AdminModerationScreen(
  viewModel: AdminModerationViewModel,
  onBack: () -> Unit,
  onOpenPublicProfile: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val focusManager = LocalFocusManager.current
  var pendingConfirm by remember { mutableStateOf<PendingModerationConfirm?>(null) }
  var moderatorNote by remember { mutableStateOf("") }

  BackHandler(onBack = onBack)

  pendingConfirm?.let { pending ->
    AlertDialog(
      onDismissRequest = {
        focusManager.clearFocus()
        pendingConfirm = null
        moderatorNote = ""
      },
      containerColor = VynozaSurfaceElevated,
      modifier = Modifier.testTag("admin_moderation_confirm_dialog"),
      title = {
        Text(
          text = pending.title,
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
        )
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            text = pending.body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          OutlinedTextField(
            value = moderatorNote,
            onValueChange = { if (it.length <= 300) moderatorNote = it },
            label = { Text(stringResource(R.string.moderation_note_label)) },
            maxLines = 2,
            modifier = Modifier.fillMaxWidth().testTag("admin_moderation_note_input"),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            focusManager.clearFocus()
            viewModel.performAction(pending.report.reportId, pending.action, moderatorNote.trim())
            pendingConfirm = null
            moderatorNote = ""
          },
          colors = ButtonDefaults.buttonColors(
            containerColor = if (pending.destructive) VynozaError else VynozaPurplePrimary,
          ),
          modifier = Modifier.height(48.dp).testTag("admin_moderation_confirm_button"),
        ) {
          Text(pending.action.label)
        }
      },
      dismissButton = {
        TextButton(
          onClick = {
            focusManager.clearFocus()
            pendingConfirm = null
            moderatorNote = ""
          },
          modifier = Modifier.height(48.dp),
        ) {
          Text(stringResource(R.string.profile_cancel))
        }
      },
    )
  }

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().widthIn(max = 680.dp).padding(top = 8.dp, bottom = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onBack,
        modifier = Modifier.size(48.dp).testTag("admin_moderation_back_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.public_profile_back),
          tint = MaterialTheme.colorScheme.onBackground,
        )
      }
      Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
        Text(
          text = stringResource(R.string.moderation_console_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
          text = stringResource(R.string.moderation_console_subtitle),
          style = MaterialTheme.typography.bodySmall,
          color = VynozaLavenderSoft,
        )
      }
      IconButton(
        onClick = viewModel::refresh,
        enabled = !state.isLoading,
        modifier = Modifier.size(48.dp).testTag("admin_moderation_refresh_button"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Refresh,
          contentDescription = stringResource(R.string.admin_refresh),
          tint = VynozaLavenderSoft,
        )
      }
    }

    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .widthIn(max = 680.dp)
          .horizontalScroll(rememberScrollState())
          .padding(bottom = 12.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      ModerationStatusTab.entries.forEach { tab ->
        val count = state.counts.countFor(tab)
        FilterChip(
          selected = state.selectedTab == tab,
          onClick = { viewModel.selectTab(tab) },
          label = { Text("${tab.label} ($count)") },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = VynozaVioletContainer,
            selectedLabelColor = VynozaLavenderSoft,
            containerColor = VynozaSurfaceDeep,
          ),
          modifier = Modifier.height(48.dp).testTag("moderation_tab_${tab.wireValue}"),
        )
      }
    }

    if (!state.statusMessage.isNullOrBlank()) {
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = VynozaSuccess.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, VynozaSuccess.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().widthIn(max = 680.dp).padding(bottom = 10.dp),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = state.statusMessage!!,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaSuccess,
            modifier = Modifier.weight(1f),
          )
          Text(
            text = stringResource(R.string.dismiss),
            style = MaterialTheme.typography.labelMedium,
            color = VynozaSuccess,
            modifier = Modifier.clickable(onClick = viewModel::clearMessages).padding(start = 8.dp),
          )
        }
      }
    }

    when {
      state.accessDenied -> {
        Box(
          modifier = Modifier.fillMaxSize().widthIn(max = 680.dp).testTag("admin_moderation_access_denied"),
          contentAlignment = Alignment.Center,
        ) {
          VynozaEmptyStateCard(
            icon = Icons.Rounded.Security,
            title = stringResource(R.string.moderation_access_denied_title),
            subtitle = state.errorMessage ?: stringResource(R.string.moderation_access_denied_body),
          )
        }
      }

      state.isLoading && state.reports.isEmpty() -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(
            color = VynozaPurplePrimary,
            modifier = Modifier.testTag("admin_moderation_loading"),
          )
        }
      }

      state.errorMessage != null && state.reports.isEmpty() -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          VynozaErrorCard(message = state.errorMessage!!, onRetry = viewModel::refresh)
        }
      }

      state.reports.isEmpty() -> {
        Box(
          modifier = Modifier.fillMaxSize().widthIn(max = 680.dp).testTag("admin_moderation_empty"),
          contentAlignment = Alignment.Center,
        ) {
          VynozaEmptyStateCard(
            icon = Icons.Rounded.CheckCircle,
            title = stringResource(R.string.moderation_empty_title, state.selectedTab.label),
            subtitle = stringResource(R.string.moderation_empty_body),
          )
        }
      }

      else -> {
        LazyColumn(
          modifier = Modifier.fillMaxSize().widthIn(max = 680.dp).testTag("admin_moderation_list"),
          contentPadding = PaddingValues(bottom = 24.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          items(state.reports, key = { it.reportId }) { report ->
            ModerationReportCard(
              report = report,
              isBusy = state.isActionInFlight && state.activeActionReportId == report.reportId,
              onOpenTargetProfile = {
                if (report.targetUserId.isNotBlank()) onOpenPublicProfile(report.targetUserId)
              },
              onRequestAction = { action ->
                pendingConfirm =
                  PendingModerationConfirm(
                    report = report,
                    action = action,
                    title = "${action.label}?",
                    body = buildModerationConfirmBody(report, action),
                    destructive = action == ModerationAction.HIDE_VIDEO || action == ModerationAction.RESTRICT_USER,
                  )
              },
            )
          }
        }
      }
    }
  }
}

private fun buildModerationConfirmBody(
  report: ModerationReportItem,
  action: ModerationAction,
): String {
  val targetDesc =
    if (report.targetType == ReportTargetType.VIDEO) "video ${report.targetVideoId.orEmpty()}"
    else "@${report.targetUsername.ifBlank { report.targetUserId }}"
  return when (action) {
    ModerationAction.HIDE_VIDEO -> "This hides $targetDesc from public feeds and marks the report as actioned. You can restore it later."
    ModerationAction.RESTORE_VIDEO -> "This restores $targetDesc back to its previous visibility."
    ModerationAction.RESTRICT_USER -> "This disables $targetDesc in Firebase Authentication and revokes active sessions."
    ModerationAction.RESTORE_USER -> "This re-enables $targetDesc in Firebase Authentication."
    ModerationAction.DISMISS -> "This dismisses report ${report.reportId} without changing the content or account."
    ModerationAction.MARK_REVIEWED -> "This moves report ${report.reportId} into the Reviewed queue."
    ModerationAction.MARK_ACTIONED -> "This marks report ${report.reportId} as completed/actioned."
  }
}

@Composable
private fun ModerationReportCard(
  report: ModerationReportItem,
  isBusy: Boolean,
  onOpenTargetProfile: () -> Unit,
  onRequestAction: (ModerationAction) -> Unit,
) {
  val dateStr =
    remember(report.createdAtMs) {
      if (report.createdAtMs > 0L) {
        SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(report.createdAtMs))
      } else {
        "Unknown date"
      }
    }
  val isVideo = report.targetType == ReportTargetType.VIDEO
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth().testTag("moderation_report_card_${report.reportId}"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = if (isVideo) Icons.Rounded.Videocam else Icons.Rounded.Person,
          contentDescription = null,
          tint = VynozaLavenderSoft,
          modifier = Modifier.size(20.dp),
        )
        Text(
          text = if (isVideo) "Reported Video" else "Reported Account",
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.weight(1f),
        )
        Surface(
          shape = RoundedCornerShape(999.dp),
          color =
            when (report.status) {
              ModerationStatusTab.NEW -> VynozaWarning.copy(alpha = 0.2f)
              ModerationStatusTab.REVIEWED -> VynozaPurplePrimary.copy(alpha = 0.25f)
              ModerationStatusTab.DISMISSED -> VynozaSurfaceDeep
              ModerationStatusTab.ACTIONED -> VynozaSuccess.copy(alpha = 0.2f)
            },
        ) {
          Text(
            text = report.status.label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color =
              when (report.status) {
                ModerationStatusTab.NEW -> VynozaWarning
                ModerationStatusTab.REVIEWED -> VynozaLavenderSoft
                ModerationStatusTab.DISMISSED -> MaterialTheme.colorScheme.onSurfaceVariant
                ModerationStatusTab.ACTIONED -> VynozaSuccess
              },
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }

      Text(
        text = "Reason: ${report.reason}",
        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
        color = VynozaError,
      )
      if (report.details.isNotBlank()) {
        Text(
          text = report.details,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }

      Text(
        text = "Target: @${report.targetUsername.ifBlank { report.targetUserId }}" +
          (if (report.isTargetRestricted) " (Restricted)" else ""),
        style = MaterialTheme.typography.bodySmall,
        color = VynozaLavenderSoft,
        modifier = Modifier.clickable(onClick = onOpenTargetProfile),
      )
      if (isVideo) {
        val captionPreview = report.videoCaption?.takeIf { it.isNotBlank() } ?: "(No caption)"
        Text(
          text = "Video: \"$captionPreview\"" + (if (report.videoModerationHidden) " [Hidden]" else ""),
          style = MaterialTheme.typography.bodySmall,
          color = if (report.videoModerationHidden) VynozaWarning else MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Text(
        text = "Reporter: @${report.reporterUsername.ifBlank { report.reporterUserId }} · $dateStr",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (report.moderatorNote.isNotBlank()) {
        Text(
          text = "Note: ${report.moderatorNote}",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaLavenderSoft,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (isVideo && report.videoExists) {
          if (report.videoModerationHidden) {
            OutlinedButton(
              onClick = { onRequestAction(ModerationAction.RESTORE_VIDEO) },
              enabled = !isBusy,
              modifier = Modifier.height(48.dp).testTag("moderation_restore_video_${report.reportId}"),
            ) {
              Text("Restore Video")
            }
          } else {
            Button(
              onClick = { onRequestAction(ModerationAction.HIDE_VIDEO) },
              enabled = !isBusy,
              colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
              modifier = Modifier.height(48.dp).testTag("moderation_hide_video_${report.reportId}"),
            ) {
              Icon(Icons.Rounded.VisibilityOff, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Hide Video")
            }
          }
        }

        if (report.isTargetRestricted) {
          OutlinedButton(
            onClick = { onRequestAction(ModerationAction.RESTORE_USER) },
            enabled = !isBusy,
            modifier = Modifier.height(48.dp).testTag("moderation_restore_user_${report.reportId}"),
          ) {
            Text("Restore Account")
          }
        } else {
          OutlinedButton(
            onClick = { onRequestAction(ModerationAction.RESTRICT_USER) },
            enabled = !isBusy,
            border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.7f)),
            modifier = Modifier.height(48.dp).testTag("moderation_restrict_user_${report.reportId}"),
          ) {
            Icon(Icons.Rounded.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(16.dp), tint = VynozaError)
            Spacer(modifier = Modifier.width(6.dp))
            Text("Restrict", color = VynozaError)
          }
        }

        if (report.status == ModerationStatusTab.NEW) {
          OutlinedButton(
            onClick = { onRequestAction(ModerationAction.MARK_REVIEWED) },
            enabled = !isBusy,
            modifier = Modifier.height(48.dp).testTag("moderation_mark_reviewed_${report.reportId}"),
          ) {
            Text("Review")
          }
        }
        if (report.status != ModerationStatusTab.DISMISSED) {
          TextButton(
            onClick = { onRequestAction(ModerationAction.DISMISS) },
            enabled = !isBusy,
            modifier = Modifier.height(48.dp).testTag("moderation_dismiss_${report.reportId}"),
          ) {
            Text("Dismiss")
          }
        }
        if (report.status != ModerationStatusTab.ACTIONED) {
          TextButton(
            onClick = { onRequestAction(ModerationAction.MARK_ACTIONED) },
            enabled = !isBusy,
            modifier = Modifier.height(48.dp).testTag("moderation_mark_actioned_${report.reportId}"),
          ) {
            Text("Mark Actioned")
          }
        }
      }
    }
  }
}
