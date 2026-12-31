package com.vynoza.app.ui.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.Timestamp
import com.vynoza.app.core.challenges.VynozaChallenge
import com.vynoza.app.core.challenges.VynozaChallengeCadence
import com.vynoza.app.core.challenges.VynozaChallengeEntry
import com.vynoza.app.core.challenges.VynozaChallengeMode
import com.vynoza.app.core.challenges.VynozaChallengeStatus
import com.vynoza.app.data.challenges.VynozaChallengesSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Date

data class AdminChallengeForm(
  val id: String = "",
  val title: String = "",
  val description: String = "",
  val category: String = "General",
  val mode: String = VynozaChallengeMode.OPEN_UPLOAD.wireValue,
  val cadence: String = VynozaChallengeCadence.WEEKLY.wireValue,
  val status: String = VynozaChallengeStatus.UPCOMING.wireValue,
  val enabled: Boolean = false,
  val startsAtMs: Long = System.currentTimeMillis(),
  val endsAtMs: Long = System.currentTimeMillis() + 7L * 24 * 60 * 60 * 1000,
  val editing: Boolean = false,
) {
  fun toChallenge() = VynozaChallenge(
    id = id.trim(),
    title = title.trim(),
    description = description.trim(),
    category = category.trim(),
    mode = mode,
    cadence = cadence,
    status = status,
    enabled = enabled,
    startsAt = Timestamp(Date(startsAtMs)),
    endsAt = Timestamp(Date(endsAtMs)),
  )
}

data class AdminChallengesUiState(
  val loading: Boolean = false,
  val saving: Boolean = false,
  val challenges: List<VynozaChallenge> = emptyList(),
  val form: AdminChallengeForm? = null,
  val entries: List<VynozaChallengeEntry> = emptyList(),
  val selectedChallengeId: String? = null,
  val message: String? = null,
  val error: String? = null,
)

class AdminChallengesViewModel(
  private val source: VynozaChallengesSource,
) : ViewModel() {
  private var entriesJob: Job? = null
  private val _uiState = MutableStateFlow(AdminChallengesUiState())
  val uiState: StateFlow<AdminChallengesUiState> = _uiState.asStateFlow()

  init { refresh() }

  fun refresh() {
    viewModelScope.launch {
      _uiState.update { it.copy(loading = true, error = null) }
      source.listAllChallenges()
        .onSuccess { list -> _uiState.update { it.copy(loading = false, challenges = list) } }
        .onFailure { e -> _uiState.update { it.copy(loading = false, error = e.localizedMessage ?: "Unable to load challenges.") } }
    }
  }

  fun newChallenge() {
    val id = "challenge_" + System.currentTimeMillis().toString()
    _uiState.update { it.copy(form = AdminChallengeForm(id = id), error = null, message = null) }
  }

  fun edit(challenge: VynozaChallenge) {
    _uiState.update {
      it.copy(form = AdminChallengeForm(
        id = challenge.id, title = challenge.title, description = challenge.description,
        category = challenge.category, mode = challenge.mode, cadence = challenge.cadence,
        status = challenge.status, enabled = challenge.enabled,
        startsAtMs = challenge.startsAt?.toDate()?.time ?: System.currentTimeMillis(),
        endsAtMs = challenge.endsAt?.toDate()?.time ?: System.currentTimeMillis() + 7L * 86400000L,
        editing = true,
      ), error = null, message = null)
    }
  }

  fun updateForm(form: AdminChallengeForm) { _uiState.update { it.copy(form = form, error = null) } }
  fun closeForm() { _uiState.update { it.copy(form = null) } }

  fun save() {
    val form = _uiState.value.form ?: return
    viewModelScope.launch {
      _uiState.update { it.copy(saving = true, error = null) }
      source.saveChallenge(form.toChallenge(), isNew = !form.editing)
        .onSuccess {
          _uiState.update { it.copy(saving = false, form = null, message = "Challenge saved.") }
          refresh()
        }
        .onFailure { e -> _uiState.update { it.copy(saving = false, error = e.localizedMessage ?: "Unable to save challenge.") } }
    }
  }

  fun toggle(challenge: VynozaChallenge, enabled: Boolean) {
    viewModelScope.launch {
      source.setChallengeEnabled(challenge.copy(
        enabled = enabled,
        status = if (enabled) VynozaChallengeStatus.ACTIVE.wireValue else VynozaChallengeStatus.PAUSED.wireValue,
      ), enabled).onSuccess {
        _uiState.update { it.copy(message = if (enabled) "Challenge activated." else "Challenge paused.") }
        refresh()
      }.onFailure { e -> _uiState.update { it.copy(error = e.localizedMessage ?: "Unable to update challenge.") } }
    }
  }

  fun closeChallenge(challenge: VynozaChallenge) {
    viewModelScope.launch {
      source.saveChallenge(challenge.copy(enabled = false, status = VynozaChallengeStatus.CLOSED.wireValue), false)
        .onSuccess { _uiState.update { it.copy(message = "Challenge closed.") }; refresh() }
        .onFailure { e -> _uiState.update { it.copy(error = e.localizedMessage ?: "Unable to close challenge.") } }
    }
  }

  fun showEntries(challenge: VynozaChallenge) {
    entriesJob?.cancel()
    _uiState.update { it.copy(selectedChallengeId = challenge.id, entries = emptyList(), message = null) }
    entriesJob = viewModelScope.launch {
      source.observeEntries(challenge.id).collect { entries ->
        if (_uiState.value.selectedChallengeId == challenge.id) _uiState.update { it.copy(entries = entries) }
      }
    }
  }

  fun review(entry: VynozaChallengeEntry, approved: Boolean) {
    viewModelScope.launch {
      source.reviewEntry(entry, approved)
        .onSuccess { _uiState.update { it.copy(message = if (approved) "Entry approved." else "Entry rejected.") } }
        .onFailure { e -> _uiState.update { it.copy(error = e.localizedMessage ?: "Unable to review entry.") } }
    }
  }

  fun selectWinner(entry: VynozaChallengeEntry) {
    viewModelScope.launch {
      source.selectWinner(entry)
        .onSuccess {
          _uiState.update { it.copy(message = "Winner selected. Only one approved entry is marked as the winner.") }
        }
        .onFailure { e ->
          _uiState.update { it.copy(error = e.localizedMessage ?: "Unable to select winner.") }
        }
    }
  }

  fun hideEntries() {
    entriesJob?.cancel()
    entriesJob = null
    _uiState.update { it.copy(selectedChallengeId = null, entries = emptyList()) }
  }
}
