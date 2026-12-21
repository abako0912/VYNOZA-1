package com.vynoza.app.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.music.MusicAdminStatus
import com.vynoza.app.data.music.VynozaLibraryTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class AdminDashboardSection {
  HOME,
  TRACKS,
  ANALYTICS,
  USERS,
  MODERATION,
  LOGS,
  SECURITY,
}

data class AdminDashboardSnapshot(
  val status: MusicAdminStatus,
  val tracks: List<VynozaLibraryTrack>,
  val totalTracks: Int,
  val publishedTracks: Int,
  val draftTracks: Int,
  val totalPlays: Long,
  val totalStorageBytes: Long,
  val averageDurationSeconds: Int,
  val genreBreakdown: List<Pair<String, Int>>,
  val lastLoadedAtMs: Long,
)

sealed interface AdminDashboardUiState {
  data object Loading : AdminDashboardUiState
  data class AccessDenied(val message: String) : AdminDashboardUiState
  data class Error(val message: String) : AdminDashboardUiState
  data class Ready(val snapshot: AdminDashboardSnapshot) : AdminDashboardUiState
}

class AdminDashboardViewModel(
  private val adminRepository: AdminMusicSource,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

  private val _uiState = MutableStateFlow<AdminDashboardUiState>(AdminDashboardUiState.Loading)
  val uiState: StateFlow<AdminDashboardUiState> = _uiState.asStateFlow()

  private val _activeSection = MutableStateFlow(AdminDashboardSection.HOME)
  val activeSection: StateFlow<AdminDashboardSection> = _activeSection.asStateFlow()

  init {
    refresh()
  }

  fun selectSection(section: AdminDashboardSection) {
    _activeSection.value = section
  }

  fun refresh() {
    _uiState.value = AdminDashboardUiState.Loading
    viewModelScope.launch {
      val statusResult = adminRepository.checkAdminStatus()
      val status = statusResult.getOrElse { err ->
        val adminErr = err as? AdminVerificationException
        if (adminErr?.reason == AdminVerificationFailureReason.FORBIDDEN) {
          _uiState.value = AdminDashboardUiState.AccessDenied(
            adminErr.message ?: "Access restricted to the verified VYNOZA owner account."
          )
        } else {
          _uiState.value = AdminDashboardUiState.Error(
            err.localizedMessage ?: "Unable to verify administrator status."
          )
        }
        return@launch
      }

      // Match existing AdminMusicManagerViewModel temporary simplified access:
      // still deny on explicit server HTTP 403 FORBIDDEN above, and display real
      // ownerConfigured / isOwner status values honestly in the Security sub-screen.

      val tracks = adminRepository.listAllTracks().getOrElse { err ->
        _uiState.value = AdminDashboardUiState.Error(
          err.localizedMessage ?: "Unable to load live music library metrics."
        )
        return@launch
      }

      val publishedCount = tracks.count { it.published }
      val draftCount = tracks.size - publishedCount
      val totalPlays = tracks.sumOf { it.playCount.coerceAtLeast(0L) }
      val totalStorageBytes = tracks.sumOf { it.fileSizeBytes.coerceAtLeast(0L) }
      val avgDuration =
        if (tracks.isEmpty()) 0 else tracks.sumOf { it.durationSeconds.coerceAtLeast(0) } / tracks.size
      val genreCounts =
        tracks
          .groupingBy { it.genre.ifBlank { "Unspecified" } }
          .eachCount()
          .entries
          .sortedByDescending { it.value }
          .map { it.key to it.value }

      _uiState.value = AdminDashboardUiState.Ready(
        AdminDashboardSnapshot(
          status = status,
          tracks = tracks.sortedByDescending { it.updatedAtMs },
          totalTracks = tracks.size,
          publishedTracks = publishedCount,
          draftTracks = draftCount,
          totalPlays = totalPlays,
          totalStorageBytes = totalStorageBytes,
          averageDurationSeconds = avgDuration,
          genreBreakdown = genreCounts,
          lastLoadedAtMs = clockMs(),
        )
      )
    }
  }
}
