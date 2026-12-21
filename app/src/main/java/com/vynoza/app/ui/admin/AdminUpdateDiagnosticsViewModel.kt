package com.vynoza.app.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.update.UpdateDiagnosticsFilter
import com.vynoza.app.data.update.UpdateDiagnosticsSource
import com.vynoza.app.data.update.UpdateDiagnosticsSummary
import com.vynoza.app.data.update.UpdateErrorReportItem
import com.vynoza.app.data.update.UpdateReportStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AdminUpdateDiagnosticsUiState(
  val selectedFilter: UpdateDiagnosticsFilter = UpdateDiagnosticsFilter.ALL,
  val isLoading: Boolean = false,
  val isUpdatingReportId: String? = null,
  val summary: UpdateDiagnosticsSummary = UpdateDiagnosticsSummary(),
  val reports: List<UpdateErrorReportItem> = emptyList(),
  val accessDenied: Boolean = false,
  val errorMessage: String? = null,
  val statusMessage: String? = null,
)

class AdminUpdateDiagnosticsViewModel(
  private val diagnosticsSource: UpdateDiagnosticsSource,
) : ViewModel() {

  private val _uiState = MutableStateFlow(AdminUpdateDiagnosticsUiState())
  val uiState: StateFlow<AdminUpdateDiagnosticsUiState> = _uiState.asStateFlow()

  init {
    loadDiagnostics(UpdateDiagnosticsFilter.ALL)
  }

  fun selectFilter(filter: UpdateDiagnosticsFilter) {
    _uiState.update { it.copy(selectedFilter = filter, errorMessage = null, statusMessage = null) }
    loadDiagnostics(filter)
  }

  fun refresh() {
    loadDiagnostics(_uiState.value.selectedFilter)
  }

  fun loadDiagnostics(filter: UpdateDiagnosticsFilter = _uiState.value.selectedFilter) {
    if (_uiState.value.isLoading) return
    _uiState.update { it.copy(isLoading = true, errorMessage = null, accessDenied = false) }
    viewModelScope.launch {
      diagnosticsSource
        .listDiagnostics(filter)
        .onSuccess { page ->
          _uiState.update {
            it.copy(
              selectedFilter = filter,
              isLoading = false,
              summary = page.summary,
              reports = page.reports,
              accessDenied = false,
              errorMessage = null,
            )
          }
        }
        .onFailure { err ->
          val denied =
            err is AdminVerificationException &&
              (err.reason == AdminVerificationFailureReason.FORBIDDEN || err.httpStatus == 403)
          _uiState.update {
            it.copy(
              isLoading = false,
              accessDenied = denied,
              errorMessage = err.localizedMessage ?: "Failed to load update diagnostics.",
            )
          }
        }
    }
  }

  fun updateStatus(
    reportId: String,
    status: UpdateReportStatus,
    note: String = "",
  ) {
    if (_uiState.value.isUpdatingReportId != null) return
    _uiState.update {
      it.copy(
        isUpdatingReportId = reportId,
        errorMessage = null,
        statusMessage = null,
      )
    }
    viewModelScope.launch {
      diagnosticsSource
        .updateReportStatus(reportId, status, note)
        .onSuccess { newStatus ->
          _uiState.update {
            it.copy(
              isUpdatingReportId = null,
              statusMessage = "Report marked as ${newStatus.label}.",
            )
          }
          loadDiagnostics(_uiState.value.selectedFilter)
        }
        .onFailure { err ->
          val denied =
            err is AdminVerificationException &&
              (err.reason == AdminVerificationFailureReason.FORBIDDEN || err.httpStatus == 403)
          _uiState.update {
            it.copy(
              isUpdatingReportId = null,
              accessDenied = denied,
              errorMessage = err.localizedMessage ?: "Could not update report status.",
            )
          }
        }
    }
  }
}
