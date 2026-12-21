package com.vynoza.app.ui.admin

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.data.update.UpdateDiagnosticsFilter
import com.vynoza.app.data.update.UpdateErrorReportItem
import com.vynoza.app.data.update.UpdateReportStatus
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
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer
import com.vynoza.app.ui.theme.VynozaWarning
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AdminUpdateDiagnosticsScreen(
  viewModel: AdminUpdateDiagnosticsViewModel,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  BackHandler(onBack = onBack)

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp)
        .testTag("admin_update_diagnostics_screen"),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().widthIn(max = 680.dp).padding(top = 8.dp, bottom = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onBack,
        modifier = Modifier.size(48.dp).testTag("admin_update_diagnostics_back_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.admin_dashboard_back),
          tint = VynozaTextPrimary,
        )
      }
      Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
        Text(
          text = stringResource(R.string.update_diagnostics_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = VynozaTextPrimary,
        )
        Text(
          text = stringResource(R.string.update_diagnostics_subtitle),
          style = MaterialTheme.typography.bodySmall,
          color = VynozaLavenderSoft,
        )
      }
      IconButton(
        onClick = viewModel::refresh,
        enabled = !state.isLoading,
        modifier = Modifier.size(48.dp).testTag("admin_update_diagnostics_refresh_button"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Refresh,
          contentDescription = stringResource(R.string.admin_refresh),
          tint = VynozaLavenderSoft,
        )
      }
    }

    when {
      state.accessDenied -> {
        Box(
          modifier = Modifier.fillMaxSize().padding(vertical = 24.dp),
          contentAlignment = Alignment.Center,
        ) {
          Surface(
            shape = RoundedCornerShape(20.dp),
            color = VynozaSurfaceElevated,
            border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp).testTag("update_diagnostics_access_denied"),
          ) {
            Column(
              modifier = Modifier.padding(22.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(Icons.Rounded.Lock, contentDescription = null, tint = VynozaError, modifier = Modifier.size(32.dp))
              Text(
                text = stringResource(R.string.settings_admin_access_restricted),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = VynozaTextPrimary,
              )
              Text(
                text = stringResource(R.string.update_diagnostics_access_denied_body),
                style = MaterialTheme.typography.bodyMedium,
                color = VynozaTextSecondary,
              )
            }
          }
        }
      }

      state.isLoading && state.reports.isEmpty() -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(color = VynozaPurplePrimary)
        }
      }

      state.errorMessage != null && state.reports.isEmpty() -> {
        Box(modifier = Modifier.fillMaxSize().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
          VynozaErrorCard(message = state.errorMessage.orEmpty(), onRetry = viewModel::refresh)
        }
      }

      else -> {
        LazyColumn(
          modifier = Modifier.fillMaxWidth().widthIn(max = 680.dp).weight(1f).testTag("update_diagnostics_list"),
          contentPadding = PaddingValues(bottom = 28.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          item(key = "summary") {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              DiagnosticsMetricCard(
                label = stringResource(R.string.update_diagnostics_attempts),
                value = state.summary.totalAttempts.toString(),
                accent = VynozaLavenderSoft,
                modifier = Modifier.weight(1f).testTag("update_diag_metric_attempts"),
              )
              DiagnosticsMetricCard(
                label = stringResource(R.string.update_diagnostics_downloads),
                value = state.summary.successfulDownloads.toString(),
                accent = VynozaSuccess,
                modifier = Modifier.weight(1f).testTag("update_diag_metric_downloads"),
              )
              DiagnosticsMetricCard(
                label = stringResource(R.string.update_diagnostics_reports),
                value = state.summary.counts.totalCount.toString(),
                accent = VynozaWarning,
                modifier = Modifier.weight(1f).testTag("update_diag_metric_reports"),
              )
            }
          }

          item(key = "filters") {
            Row(
              modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              UpdateDiagnosticsFilter.entries.forEach { filter ->
                val count = state.summary.counts.countFor(filter)
                FilterChip(
                  selected = state.selectedFilter == filter,
                  onClick = { viewModel.selectFilter(filter) },
                  label = { Text("${filter.label} ($count)") },
                  colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = VynozaVioletContainer,
                    selectedLabelColor = VynozaLavenderSoft,
                    containerColor = VynozaSurfaceDeep,
                  ),
                  modifier = Modifier.height(48.dp).testTag("update_diag_filter_${filter.wireValue}"),
                )
              }
            }
          }

          state.statusMessage?.let { msg ->
            item(key = "status_banner") {
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = VynozaSuccess.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, VynozaSuccess.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  modifier = Modifier.padding(12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = VynozaSuccess, modifier = Modifier.size(18.dp))
                  Text(text = msg, style = MaterialTheme.typography.bodySmall, color = VynozaSuccess)
                }
              }
            }
          }

          if (state.reports.isEmpty()) {
            item(key = "empty") {
              VynozaEmptyStateCard(
                icon = Icons.Rounded.SystemUpdate,
                title = stringResource(R.string.update_diagnostics_empty_title),
                subtitle = stringResource(R.string.update_diagnostics_empty_body),
              )
            }
          } else {
            items(state.reports, key = { it.reportId }) { report ->
              UpdateErrorReportCard(
                report = report,
                isUpdating = state.isUpdatingReportId == report.reportId,
                onSetStatus = { nextStatus -> viewModel.updateStatus(report.reportId, nextStatus) },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun DiagnosticsMetricCard(
  label: String,
  value: String,
  accent: Color,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = modifier,
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Text(text = label, style = MaterialTheme.typography.labelSmall, color = VynozaTextSecondary)
      Text(
        text = value,
        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
        color = accent,
      )
    }
  }
}

@Composable
private fun UpdateErrorReportCard(
  report: UpdateErrorReportItem,
  isUpdating: Boolean,
  onSetStatus: (UpdateReportStatus) -> Unit,
) {
  val statusColor =
    when (report.status) {
      UpdateReportStatus.NEW -> VynozaError
      UpdateReportStatus.INVESTIGATING -> VynozaWarning
      UpdateReportStatus.RESOLVED -> VynozaSuccess
    }
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth().testTag("update_diag_report_${report.reportId}"),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = report.errorCategory.displayLabel,
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
          color = VynozaTextPrimary,
        )
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = statusColor.copy(alpha = 0.16f),
          border = BorderStroke(1.dp, statusColor.copy(alpha = 0.5f)),
        ) {
          Text(
            text = report.status.label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = statusColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }

      Text(
        text = "${report.deviceLabel} · Android ${report.androidVersion} (API ${report.androidSdkInt})",
        style = MaterialTheme.typography.bodySmall,
        color = VynozaLavenderSoft,
      )

      Text(
        text =
          buildString {
            append("App v${report.appVersionName} (Build ${report.appVersionCode})")
            append(" · Stage: ${report.downloadStage.displayLabel}")
            if (report.httpStatus != null) append(" · HTTP ${report.httpStatus}")
          },
        style = MaterialTheme.typography.bodySmall,
        color = VynozaTextSecondary,
      )

      if (report.userDescription.isNotBlank()) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = VynozaSurfaceDeep,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = report.userDescription,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaTextPrimary,
            modifier = Modifier.padding(10.dp),
          )
        }
      }

      if (report.createdAtMs > 0L) {
        val formattedDate =
          SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.US).format(Date(report.createdAtMs))
        Text(
          text = formattedDate,
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextMuted,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (report.status != UpdateReportStatus.INVESTIGATING) {
          OutlinedButton(
            onClick = { onSetStatus(UpdateReportStatus.INVESTIGATING) },
            enabled = !isUpdating,
            border = BorderStroke(1.dp, VynozaWarning.copy(alpha = 0.6f)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).height(48.dp).testTag("update_diag_investigate_${report.reportId}"),
          ) {
            Text("Investigating", color = VynozaWarning)
          }
        }
        if (report.status != UpdateReportStatus.RESOLVED) {
          Button(
            onClick = { onSetStatus(UpdateReportStatus.RESOLVED) },
            enabled = !isUpdating,
            colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).height(48.dp).testTag("update_diag_resolve_${report.reportId}"),
          ) {
            if (isUpdating) {
              CircularProgressIndicator(color = Color.White, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
              Text("Mark Resolved", color = Color.White)
            }
          }
        }
      }
    }
  }
}
