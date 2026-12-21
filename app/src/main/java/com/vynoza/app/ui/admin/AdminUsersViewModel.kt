package com.vynoza.app.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.data.admin.AdminManagedUser
import com.vynoza.app.data.admin.AdminUserDetail
import com.vynoza.app.data.admin.AdminUserFilter
import com.vynoza.app.data.admin.AdminUsersSource
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface AdminUsersUiState {
  data object Loading : AdminUsersUiState
  data class AccessDenied(val message: String) : AdminUsersUiState
  data class Error(val message: String) : AdminUsersUiState
  data class Ready(
    val totalUsers: Int,
    val activeUsers: Int,
    val restrictedUsers: Int,
    val reportedUsers: Int,
    val filteredTotal: Int,
    val hasReportsData: Boolean,
    val authLookupAvailable: Boolean,
    val users: List<AdminManagedUser>,
    val nextOffset: Int?,
    val isLoadingMore: Boolean = false,
    val isRefreshing: Boolean = false,
  ) : AdminUsersUiState
}

data class AdminUserDetailState(
  val targetUser: AdminManagedUser,
  val isLoading: Boolean = true,
  val detail: AdminUserDetail? = null,
  val errorMessage: String? = null,
  val isMutating: Boolean = false,
  val actionBanner: String? = null,
  val isActionError: Boolean = false,
)

class AdminUsersViewModel(
  private val repository: AdminUsersSource,
  val currentAdminUid: String = "",
) : ViewModel() {

  private val _uiState = MutableStateFlow<AdminUsersUiState>(AdminUsersUiState.Loading)
  val uiState: StateFlow<AdminUsersUiState> = _uiState.asStateFlow()

  private val _searchQuery = MutableStateFlow("")
  val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

  private val _activeFilter = MutableStateFlow(AdminUserFilter.ALL)
  val activeFilter: StateFlow<AdminUserFilter> = _activeFilter.asStateFlow()

  private val _detailState = MutableStateFlow<AdminUserDetailState?>(null)
  val detailState: StateFlow<AdminUserDetailState?> = _detailState.asStateFlow()

  private val _bannerMessage = MutableStateFlow<String?>(null)
  val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

  private var listJob: Job? = null
  private var detailJob: Job? = null

  init {
    loadUsers(reset = true)
  }

  fun clearBanner() {
    _bannerMessage.value = null
  }

  fun updateSearchQuery(query: String) {
    val sanitized = query.take(80)
    if (_searchQuery.value == sanitized) return
    _searchQuery.value = sanitized
    loadUsers(reset = true)
  }

  fun selectFilter(filter: AdminUserFilter) {
    if (_activeFilter.value == filter) return
    _activeFilter.value = filter
    loadUsers(reset = true)
  }

  fun refresh() {
    loadUsers(reset = true)
  }

  fun loadUsers(reset: Boolean = true) {
    listJob?.cancel()
    val currentReady = _uiState.value as? AdminUsersUiState.Ready
    val offset = if (reset) 0 else (currentReady?.nextOffset ?: return)

    if (reset) {
      _uiState.value =
        if (currentReady != null) currentReady.copy(isRefreshing = true) else AdminUsersUiState.Loading
    } else if (currentReady != null) {
      if (currentReady.isLoadingMore) return
      _uiState.value = currentReady.copy(isLoadingMore = true)
    }

    listJob = viewModelScope.launch {
      val result = repository.listUsers(
        query = _searchQuery.value,
        filter = _activeFilter.value,
        limit = AdminUsersSource.DEFAULT_PAGE_LIMIT,
        offset = offset,
      )
      result
        .onSuccess { page ->
          val mergedUsers =
            if (reset || currentReady == null) {
              page.users
            } else {
              (currentReady.users + page.users).distinctBy { it.uid }
            }
          _uiState.value = AdminUsersUiState.Ready(
            totalUsers = page.totalUsers,
            activeUsers = page.activeUsers,
            restrictedUsers = page.restrictedUsers,
            reportedUsers = page.reportedUsers,
            filteredTotal = page.filteredTotal,
            hasReportsData = page.hasReportsData,
            authLookupAvailable = page.authLookupAvailable,
            users = mergedUsers,
            nextOffset = page.nextOffset,
            isLoadingMore = false,
            isRefreshing = false,
          )
        }
        .onFailure { err ->
          val adminErr = err as? AdminVerificationException
          when {
            adminErr?.reason == AdminVerificationFailureReason.FORBIDDEN -> {
              _uiState.value = AdminUsersUiState.AccessDenied(
                adminErr.message ?: "Only the verified VYNOZA owner can access User Management."
              )
            }
            !reset && currentReady != null -> {
              _uiState.value = currentReady.copy(isLoadingMore = false, isRefreshing = false)
              _bannerMessage.value = err.localizedMessage ?: "Failed to load more users."
            }
            else -> {
              _uiState.value = AdminUsersUiState.Error(
                err.localizedMessage ?: "Unable to load users from the backend."
              )
            }
          }
        }
    }
  }

  fun openUserDetail(user: AdminManagedUser) {
    detailJob?.cancel()
    _detailState.value = AdminUserDetailState(targetUser = user, isLoading = true)
    detailJob = viewModelScope.launch {
      repository.getUserDetail(user.uid)
        .onSuccess { detail ->
          _detailState.update { current ->
            if (current?.targetUser?.uid == user.uid) {
              current.copy(
                targetUser = detail.user,
                isLoading = false,
                detail = detail,
                errorMessage = null,
              )
            } else {
              current
            }
          }
        }
        .onFailure { err ->
          _detailState.update { current ->
            if (current?.targetUser?.uid == user.uid) {
              current.copy(
                isLoading = false,
                errorMessage = err.localizedMessage ?: "Unable to load account details.",
              )
            } else {
              current
            }
          }
        }
    }
  }

  fun closeUserDetail() {
    detailJob?.cancel()
    _detailState.value = null
  }

  fun restrictUser(userId: String, reason: String) {
    val active = _detailState.value ?: return
    if (active.isMutating) return
    _detailState.update { it?.copy(isMutating = true, actionBanner = null, isActionError = false) }
    viewModelScope.launch {
      repository.restrictUser(userId, reason)
        .onSuccess { outcome ->
          applyStatusUpdateLocally(
            userId = outcome.userId,
            restricted = outcome.authDisabled || outcome.accountStatus == "restricted",
            reason = outcome.reason,
            updatedAtMs = outcome.updatedAtMs,
          )
          _detailState.update { current ->
            if (current?.targetUser?.uid != userId) return@update current
            val updatedUser = current.targetUser.copy(
              accountStatus = "restricted",
              authDisabled = true,
              restrictedReason = outcome.reason,
              restrictedAtMs = outcome.updatedAtMs,
              restrictedByUid = currentAdminUid.ifBlank { current.targetUser.restrictedByUid },
            )
            current.copy(
              targetUser = updatedUser,
              detail = current.detail?.copy(user = updatedUser),
              isMutating = false,
              actionBanner = "Account restricted and active sessions revoked.",
              isActionError = false,
            )
          }
        }
        .onFailure { err ->
          val adminErr = err as? AdminVerificationException
          if (adminErr?.reason == AdminVerificationFailureReason.FORBIDDEN && adminErr.errorCode == "music_admin_forbidden") {
            _detailState.value = null
            _uiState.value = AdminUsersUiState.AccessDenied(
              adminErr.message ?: "Only the verified VYNOZA owner can restrict accounts."
            )
            return@onFailure
          }
          _detailState.update { current ->
            current?.copy(
              isMutating = false,
              actionBanner = err.localizedMessage ?: "Unable to restrict this account.",
              isActionError = true,
            )
          }
        }
    }
  }

  fun restoreUser(userId: String) {
    val active = _detailState.value ?: return
    if (active.isMutating) return
    _detailState.update { it?.copy(isMutating = true, actionBanner = null, isActionError = false) }
    viewModelScope.launch {
      repository.restoreUser(userId)
        .onSuccess { outcome ->
          applyStatusUpdateLocally(
            userId = outcome.userId,
            restricted = false,
            reason = "",
            updatedAtMs = outcome.updatedAtMs,
          )
          _detailState.update { current ->
            if (current?.targetUser?.uid != userId) return@update current
            val updatedUser = current.targetUser.copy(
              accountStatus = "active",
              authDisabled = false,
              restrictedReason = "",
              restrictedAtMs = null,
            )
            current.copy(
              targetUser = updatedUser,
              detail = current.detail?.copy(user = updatedUser),
              isMutating = false,
              actionBanner = "Account restored and sign-in re-enabled.",
              isActionError = false,
            )
          }
        }
        .onFailure { err ->
          val adminErr = err as? AdminVerificationException
          if (adminErr?.reason == AdminVerificationFailureReason.FORBIDDEN && adminErr.errorCode == "music_admin_forbidden") {
            _detailState.value = null
            _uiState.value = AdminUsersUiState.AccessDenied(
              adminErr.message ?: "Only the verified VYNOZA owner can restore accounts."
            )
            return@onFailure
          }
          _detailState.update { current ->
            current?.copy(
              isMutating = false,
              actionBanner = err.localizedMessage ?: "Unable to restore this account.",
              isActionError = true,
            )
          }
        }
    }
  }

  private fun applyStatusUpdateLocally(
    userId: String,
    restricted: Boolean,
    reason: String,
    updatedAtMs: Long,
  ) {
    val current = _uiState.value as? AdminUsersUiState.Ready ?: return
    var deltaRestricted = 0
    val updatedList = current.users.map { user ->
      if (user.uid != userId) {
        user
      } else {
        if (!user.isRestricted && restricted) deltaRestricted = 1
        if (user.isRestricted && !restricted) deltaRestricted = -1
        user.copy(
          accountStatus = if (restricted) "restricted" else "active",
          authDisabled = restricted,
          restrictedReason = if (restricted) reason else "",
          restrictedAtMs = if (restricted) updatedAtMs else null,
        )
      }
    }
    val nextRestricted = (current.restrictedUsers + deltaRestricted).coerceAtLeast(0)
    val nextActive = (current.totalUsers - nextRestricted).coerceAtLeast(0)
    _uiState.value = current.copy(
      users = updatedList,
      restrictedUsers = nextRestricted,
      activeUsers = nextActive,
    )
  }
}
