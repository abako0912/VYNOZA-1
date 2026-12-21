package com.vynoza.app.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.data.admin.AdminVerificationAuditEntry
import com.vynoza.app.data.admin.AdminVerifiedAccount
import com.vynoza.app.data.admin.AdminVerifiedAccountsSource
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface AdminVerifiedAccountsUiState {
  data object Loading : AdminVerifiedAccountsUiState

  data class AccessDenied(val message: String) : AdminVerifiedAccountsUiState

  data class Error(val message: String) : AdminVerifiedAccountsUiState

  data class Ready(
    val totalVerified: Int,
    val verifiedAccounts: List<AdminVerifiedAccount>,
    val searchResults: List<AdminVerifiedAccount>,
    val auditLogs: List<AdminVerificationAuditEntry>,
    val isRefreshing: Boolean = false,
    val mutatingUserId: String? = null,
    val pendingRevokeAccount: AdminVerifiedAccount? = null,
    val bannerMessage: String? = null,
    val isBannerError: Boolean = false,
  ) : AdminVerifiedAccountsUiState
}

class AdminVerifiedAccountsViewModel(
  private val repository: AdminVerifiedAccountsSource,
  private val onVerificationChanged: (userId: String, isVerified: Boolean) -> Unit = { _, _ -> },
) : ViewModel() {

  private val _uiState =
    MutableStateFlow<AdminVerifiedAccountsUiState>(AdminVerifiedAccountsUiState.Loading)
  val uiState: StateFlow<AdminVerifiedAccountsUiState> = _uiState.asStateFlow()

  private val _searchQuery = MutableStateFlow("")
  val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

  private var loadJob: Job? = null

  init {
    load(showFullLoading = true)
  }

  fun updateSearchQuery(query: String) {
    val sanitized = query.take(80)
    if (_searchQuery.value == sanitized) return
    _searchQuery.value = sanitized
    load(showFullLoading = false)
  }

  fun clearSearch() {
    if (_searchQuery.value.isEmpty()) return
    _searchQuery.value = ""
    load(showFullLoading = false)
  }

  fun refresh() {
    load(showFullLoading = _uiState.value !is AdminVerifiedAccountsUiState.Ready)
  }

  fun clearBanner() {
    _uiState.update { state ->
      if (state is AdminVerifiedAccountsUiState.Ready) {
        state.copy(bannerMessage = null, isBannerError = false)
      } else {
        state
      }
    }
  }

  fun requestRevoke(account: AdminVerifiedAccount) {
    if (account.isOwnerProtected) {
      _uiState.update { state ->
        if (state is AdminVerifiedAccountsUiState.Ready) {
          state.copy(
            bannerMessage = "The VYNOZA owner account is permanently verified.",
            isBannerError = true,
          )
        } else {
          state
        }
      }
      return
    }
    _uiState.update { state ->
      if (state is AdminVerifiedAccountsUiState.Ready && state.mutatingUserId == null) {
        state.copy(pendingRevokeAccount = account)
      } else {
        state
      }
    }
  }

  fun dismissRevokeDialog() {
    _uiState.update { state ->
      if (state is AdminVerifiedAccountsUiState.Ready) {
        state.copy(pendingRevokeAccount = null)
      } else {
        state
      }
    }
  }

  fun grantBadge(account: AdminVerifiedAccount) {
    val current = _uiState.value as? AdminVerifiedAccountsUiState.Ready ?: return
    if (current.mutatingUserId != null) return
    _uiState.value = current.copy(mutatingUserId = account.uid, bannerMessage = null, isBannerError = false)

    viewModelScope.launch {
      repository
        .grantVerification(userId = account.uid)
        .onSuccess { result ->
          onVerificationChanged(result.userId, result.isVerified)
          val handle = account.username.takeIf { it.isNotBlank() }?.let { "@$it" } ?: account.uid
          val successMsg =
            if (result.alreadyVerified) {
              "$handle is already verified."
            } else {
              "Verified badge granted to $handle."
            }
          reloadAfterMutation(bannerMessage = successMsg, isBannerError = false)
        }
        .onFailure { err ->
          handleMutationFailure(err, "Unable to grant verified badge.")
        }
    }
  }

  fun confirmRevoke() {
    val current = _uiState.value as? AdminVerifiedAccountsUiState.Ready ?: return
    val target = current.pendingRevokeAccount ?: return
    if (current.mutatingUserId != null) return
    if (target.isOwnerProtected) {
      _uiState.value =
        current.copy(
          pendingRevokeAccount = null,
          bannerMessage = "The VYNOZA owner account is permanently verified.",
          isBannerError = true,
        )
      return
    }

    _uiState.value =
      current.copy(
        pendingRevokeAccount = null,
        mutatingUserId = target.uid,
        bannerMessage = null,
        isBannerError = false,
      )

    viewModelScope.launch {
      repository
        .revokeVerification(userId = target.uid)
        .onSuccess { result ->
          onVerificationChanged(result.userId, result.isVerified)
          val handle = target.username.takeIf { it.isNotBlank() }?.let { "@$it" } ?: target.uid
          reloadAfterMutation(
            bannerMessage = "Verified badge removed from $handle.",
            isBannerError = false,
          )
        }
        .onFailure { err ->
          handleMutationFailure(err, "Unable to remove verified badge.")
        }
    }
  }

  private suspend fun reloadAfterMutation(bannerMessage: String, isBannerError: Boolean) {
    repository
      .listVerifiedAccounts(query = _searchQuery.value)
      .onSuccess { snapshot ->
        _uiState.value =
          AdminVerifiedAccountsUiState.Ready(
            totalVerified = snapshot.totalVerified,
            verifiedAccounts = snapshot.verifiedAccounts,
            searchResults = snapshot.searchResults,
            auditLogs = snapshot.auditLogs,
            isRefreshing = false,
            mutatingUserId = null,
            pendingRevokeAccount = null,
            bannerMessage = bannerMessage,
            isBannerError = isBannerError,
          )
      }
      .onFailure {
        _uiState.update { state ->
          if (state is AdminVerifiedAccountsUiState.Ready) {
            state.copy(
              mutatingUserId = null,
              isRefreshing = false,
              bannerMessage = bannerMessage,
              isBannerError = isBannerError,
            )
          } else {
            state
          }
        }
      }
  }

  private fun handleMutationFailure(err: Throwable, fallbackMessage: String) {
    val adminErr = err as? AdminVerificationException
    if (adminErr?.reason == AdminVerificationFailureReason.FORBIDDEN &&
      adminErr.errorCode != "owner_protected"
    ) {
      _uiState.value =
        AdminVerifiedAccountsUiState.AccessDenied(
          adminErr.message ?: "Only the verified VYNOZA owner can manage verified accounts."
        )
      return
    }
    _uiState.update { state ->
      if (state is AdminVerifiedAccountsUiState.Ready) {
        state.copy(
          mutatingUserId = null,
          pendingRevokeAccount = null,
          bannerMessage = adminErr?.message ?: err.localizedMessage ?: fallbackMessage,
          isBannerError = true,
        )
      } else {
        state
      }
    }
  }

  private fun load(showFullLoading: Boolean) {
    loadJob?.cancel()
    val previousReady = _uiState.value as? AdminVerifiedAccountsUiState.Ready
    _uiState.value =
      if (!showFullLoading && previousReady != null) {
        previousReady.copy(isRefreshing = true)
      } else {
        AdminVerifiedAccountsUiState.Loading
      }

    loadJob =
      viewModelScope.launch {
        repository
          .listVerifiedAccounts(query = _searchQuery.value)
          .onSuccess { snapshot ->
            _uiState.value =
              AdminVerifiedAccountsUiState.Ready(
                totalVerified = snapshot.totalVerified,
                verifiedAccounts = snapshot.verifiedAccounts,
                searchResults = snapshot.searchResults,
                auditLogs = snapshot.auditLogs,
                isRefreshing = false,
                mutatingUserId = null,
                pendingRevokeAccount = null,
                bannerMessage = previousReady?.bannerMessage,
                isBannerError = previousReady?.isBannerError ?: false,
              )
          }
          .onFailure { err ->
            val adminErr = err as? AdminVerificationException
            when {
              adminErr?.reason == AdminVerificationFailureReason.FORBIDDEN -> {
                _uiState.value =
                  AdminVerifiedAccountsUiState.AccessDenied(
                    adminErr.message ?: "Only the verified VYNOZA owner can manage verified accounts."
                  )
              }
              adminErr?.reason == AdminVerificationFailureReason.AUTH_REQUIRED ||
                adminErr?.reason == AdminVerificationFailureReason.SESSION_NOT_REGISTERED -> {
                _uiState.value =
                  AdminVerifiedAccountsUiState.AccessDenied(
                    adminErr.message ?: "Sign in as the verified VYNOZA owner to continue."
                  )
              }
              else -> {
                _uiState.value =
                  AdminVerifiedAccountsUiState.Error(
                    adminErr?.message ?: err.localizedMessage ?: "Unable to load verified accounts."
                  )
              }
            }
          }
      }
  }
}
