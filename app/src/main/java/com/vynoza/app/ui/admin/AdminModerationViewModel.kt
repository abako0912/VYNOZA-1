package com.vynoza.app.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.data.moderation.ModerationAction
import com.vynoza.app.data.moderation.ModerationReportCounts
import com.vynoza.app.data.moderation.ModerationReportItem
import com.vynoza.app.data.moderation.ModerationSource
import com.vynoza.app.data.moderation.ModerationStatusTab
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AdminModerationUiState(
  val selectedTab: ModerationStatusTab = ModerationStatusTab.NEW,
  val isLoading: Boolean = false,
  val isActionInFlight: Boolean = false,
  val activeActionReportId: String? = null,
  val counts: ModerationReportCounts = ModerationReportCounts(),
  val reports: List<ModerationReportItem> = emptyList(),
  val errorMessage: String? = null,
  val accessDenied: Boolean = false,
  val statusMessage: String? = null,
)

class AdminModerationViewModel(
  private val moderationSource: ModerationSource,
) : ViewModel() {

  private val _uiState = MutableStateFlow(AdminModerationUiState())
  val uiState: StateFlow<AdminModerationUiState> = _uiState.asStateFlow()

  init {
    loadReports(ModerationStatusTab.NEW)
  }

  fun selectTab(tab: ModerationStatusTab) {
    _uiState.update { it.copy(selectedTab = tab, errorMessage = null, statusMessage = null) }
    loadReports(tab)
  }

  fun refresh() {
    loadReports(_uiState.value.selectedTab)
  }

  fun clearMessages() {
    _uiState.update { it.copy(errorMessage = null, statusMessage = null) }
  }

  fun loadReports(tab: ModerationStatusTab = _uiState.value.selectedTab) {
    if (_uiState.value.isLoading) return
    _uiState.update { it.copy(isLoading = true, errorMessage = null, accessDenied = false) }
    viewModelScope.launch {
      val result = moderationSource.listReports(tab)
      result
        .onSuccess { page ->
          _uiState.update {
            it.copy(
              selectedTab = tab,
              isLoading = false,
              counts = page.counts,
              reports = page.reports,
              errorMessage = null,
              accessDenied = false,
            )
          }
        }
        .onFailure { err ->
          val isDenied =
            err is AdminVerificationException &&
              (err.reason == AdminVerificationFailureReason.FORBIDDEN || err.httpStatus == 403)
          _uiState.update {
            it.copy(
              isLoading = false,
              accessDenied = isDenied,
              errorMessage = err.localizedMessage ?: "Failed to load moderation queue.",
            )
          }
        }
    }
  }

  fun performAction(
    reportId: String,
    action: ModerationAction,
    note: String = "",
  ) {
    if (_uiState.value.isActionInFlight) return
    _uiState.update {
      it.copy(
        isActionInFlight = true,
        activeActionReportId = reportId,
        errorMessage = null,
        statusMessage = null,
      )
    }
    viewModelScope.launch {
      val result = moderationSource.performAction(reportId, action, note)
      result
        .onSuccess {
          val msg =
            when (action) {
              ModerationAction.MARK_REVIEWED -> "Report marked as reviewed."
              ModerationAction.DISMISS -> "Report dismissed."
              ModerationAction.MARK_ACTIONED -> "Report marked as actioned."
              ModerationAction.HIDE_VIDEO -> "Video hidden from public feeds."
              ModerationAction.RESTORE_VIDEO -> "Video restored."
              ModerationAction.RESTRICT_USER -> "Account restricted and active sessions revoked."
              ModerationAction.RESTORE_USER -> "Account restored."
            }
          _uiState.update {
            it.copy(
              isActionInFlight = false,
              activeActionReportId = null,
              statusMessage = msg,
            )
          }
          loadReports(_uiState.value.selectedTab)
        }
        .onFailure { err ->
          val isDenied =
            err is AdminVerificationException &&
              (err.reason == AdminVerificationFailureReason.FORBIDDEN || err.httpStatus == 403)
          _uiState.update {
            it.copy(
              isActionInFlight = false,
              activeActionReportId = null,
              accessDenied = isDenied,
              errorMessage = err.localizedMessage ?: "Unable to complete moderation action.",
            )
          }
        }
    }
  }
}
