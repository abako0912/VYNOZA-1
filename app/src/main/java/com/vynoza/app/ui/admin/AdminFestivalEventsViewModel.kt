package com.vynoza.app.ui.admin

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.events.AppEvent
import com.vynoza.app.core.events.AppEventStatus
import com.vynoza.app.core.events.AppEventTheme
import com.vynoza.app.core.events.AppLauncherIconKey
import com.vynoza.app.core.events.EventTemplatePreset
import com.vynoza.app.core.events.VynozaEventEvaluator
import com.vynoza.app.data.events.AppEventsSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AdminEventFilter(val label: String) {
  ALL("All"),
  ACTIVE("Active"),
  SCHEDULED("Scheduled"),
  DISABLED("Disabled"),
  EXPIRED("Expired"),
}

data class AdminEventFormState(
  val isEditingExisting: Boolean = false,
  val eventId: String = "",
  val title: String = "",
  val greetingMessage: String = "",
  val bannerUrl: String = "",
  val festiveLogoUrl: String = "",
  val bannerPublicId: String = "",
  val festiveLogoPublicId: String = "",
  val theme: AppEventTheme = AppEventTheme.PURPLE_GOLD,
  val launcherIconKey: AppLauncherIconKey = AppLauncherIconKey.DEFAULT,
  val startAtMs: Long = 0L,
  val endAtMs: Long = 0L,
  val enabled: Boolean = false,
  val createdAtMs: Long = 0L,
  val usesBundledNewYearPreview: Boolean = false,
) {
  fun toEvent(updatedByUid: String = ""): AppEvent =
    AppEvent(
      eventId = eventId.trim(),
      title = title.trim(),
      greetingMessage = greetingMessage.trim(),
      bannerUrl = bannerUrl.trim(),
      festiveLogoUrl = festiveLogoUrl.trim(),
      bannerPublicId = bannerPublicId.trim(),
      festiveLogoPublicId = festiveLogoPublicId.trim(),
      theme = theme,
      launcherIconKey = launcherIconKey,
      startAtMs = startAtMs,
      endAtMs = endAtMs,
      enabled = enabled,
      updatedByUid = updatedByUid,
      createdAtMs = createdAtMs,
    )

  companion object {
    fun fromEvent(event: AppEvent): AdminEventFormState =
      AdminEventFormState(
        isEditingExisting = true,
        eventId = event.eventId,
        title = event.title,
        greetingMessage = event.greetingMessage,
        bannerUrl = event.bannerUrl,
        festiveLogoUrl = event.festiveLogoUrl,
        bannerPublicId = event.bannerPublicId,
        festiveLogoPublicId = event.festiveLogoPublicId,
        theme = event.theme,
        launcherIconKey = event.launcherIconKey,
        startAtMs = event.startAtMs,
        endAtMs = event.endAtMs,
        enabled = event.enabled,
        createdAtMs = event.createdAtMs,
        usesBundledNewYearPreview = event.launcherIconKey == AppLauncherIconKey.NEW_YEAR_2027 && event.bannerUrl.isBlank(),
      )

    fun fromPreset(preset: EventTemplatePreset): AdminEventFormState =
      AdminEventFormState(
        isEditingExisting = false,
        eventId = preset.suggestedEventId,
        title = preset.title,
        greetingMessage = preset.greetingMessage,
        theme = preset.theme,
        launcherIconKey = preset.launcherIconKey,
        startAtMs = preset.startAtMs,
        endAtMs = preset.endAtMs,
        enabled = false, // Always disabled until owner explicitly activates
        usesBundledNewYearPreview = preset.usesBundledNewYearPreview,
      )
  }
}

data class AdminFestivalEventsUiState(
  val isLoading: Boolean = false,
  val isSaving: Boolean = false,
  val isUploadingBanner: Boolean = false,
  val isUploadingLogo: Boolean = false,
  val events: List<AppEvent> = emptyList(),
  val filter: AdminEventFilter = AdminEventFilter.ALL,
  val activeForm: AdminEventFormState? = null,
  val previewEvent: AppEvent? = null,
  val previewUsesBundledNewYearFallback: Boolean = false,
  val deleteTargetEvent: AppEvent? = null,
  val statusMessage: String? = null,
  val errorMessage: String? = null,
) {
  fun filteredEvents(nowMs: Long): List<AppEvent> =
    events.filter { event ->
      when (filter) {
        AdminEventFilter.ALL -> true
        AdminEventFilter.ACTIVE -> VynozaEventEvaluator.classifyStatus(event, nowMs) == AppEventStatus.ACTIVE
        AdminEventFilter.SCHEDULED -> VynozaEventEvaluator.classifyStatus(event, nowMs) == AppEventStatus.SCHEDULED
        AdminEventFilter.DISABLED -> VynozaEventEvaluator.classifyStatus(event, nowMs) == AppEventStatus.DISABLED
        AdminEventFilter.EXPIRED -> VynozaEventEvaluator.classifyStatus(event, nowMs) == AppEventStatus.EXPIRED
      }
    }
}

class AdminFestivalEventsViewModel(
  private val eventsSource: AppEventsSource,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

  private val _uiState = MutableStateFlow(AdminFestivalEventsUiState())
  val uiState: StateFlow<AdminFestivalEventsUiState> = _uiState.asStateFlow()

  val presets: List<EventTemplatePreset>
    get() = VynozaEventEvaluator.builtInPresets(clockMs())

  init {
    refresh()
  }

  fun nowMs(): Long = clockMs()

  fun refresh() {
    viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true, errorMessage = null) }
      eventsSource.listAllEvents()
        .onSuccess { list ->
          _uiState.update { it.copy(isLoading = false, events = list) }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(
              isLoading = false,
              errorMessage = err.localizedMessage ?: "Unable to load events from Firestore.",
            )
          }
        }
    }
  }

  fun selectFilter(filter: AdminEventFilter) {
    _uiState.update { it.copy(filter = filter) }
  }

  fun startNewFromPreset(preset: EventTemplatePreset) {
    _uiState.update {
      it.copy(
        activeForm = AdminEventFormState.fromPreset(preset),
        errorMessage = null,
        statusMessage = null,
      )
    }
  }

  fun startEdit(event: AppEvent) {
    _uiState.update {
      it.copy(
        activeForm = AdminEventFormState.fromEvent(event),
        errorMessage = null,
        statusMessage = null,
      )
    }
  }

  fun closeForm() {
    _uiState.update { it.copy(activeForm = null, errorMessage = null) }
  }

  fun updateForm(transform: (AdminEventFormState) -> AdminEventFormState) {
    _uiState.update { state ->
      val current = state.activeForm ?: return@update state
      state.copy(activeForm = transform(current), errorMessage = null)
    }
  }

  fun openPreviewForForm() {
    val form = _uiState.value.activeForm ?: return
    val preview = form.toEvent().copy(
      eventId = form.eventId.ifBlank { "preview_event" },
      title = form.title.ifBlank { "Event Preview" },
      greetingMessage = form.greetingMessage.ifBlank { "Your celebration greeting will appear here." },
    )
    _uiState.update {
      it.copy(
        previewEvent = preview,
        previewUsesBundledNewYearFallback = form.usesBundledNewYearPreview && form.bannerUrl.isBlank(),
      )
    }
  }

  fun openPreviewForEvent(event: AppEvent) {
    _uiState.update {
      it.copy(
        previewEvent = event,
        previewUsesBundledNewYearFallback =
          event.launcherIconKey == AppLauncherIconKey.NEW_YEAR_2027 && event.bannerUrl.isBlank(),
      )
    }
  }

  fun closePreview() {
    _uiState.update { it.copy(previewEvent = null) }
  }

  fun uploadBanner(context: Context, uri: Uri) {
    val form = _uiState.value.activeForm ?: return
    if (_uiState.value.isUploadingBanner) return
    val uploadId = form.eventId.ifBlank { VynozaEventEvaluator.slugifyEventId(form.title) }
    viewModelScope.launch {
      _uiState.update { it.copy(isUploadingBanner = true, errorMessage = null, statusMessage = null) }
      eventsSource.uploadEventImage(context, uri, uploadId, "banner")
        .onSuccess { asset ->
          _uiState.update { state ->
            state.copy(
              isUploadingBanner = false,
              statusMessage = "Banner uploaded to Cloudinary vynoza/events.",
              activeForm = state.activeForm?.copy(
                eventId = state.activeForm.eventId.ifBlank { uploadId },
                bannerUrl = asset.secureUrl,
                bannerPublicId = asset.publicId,
                usesBundledNewYearPreview = false,
              ),
            )
          }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(
              isUploadingBanner = false,
              errorMessage = err.localizedMessage ?: "Banner upload failed.",
            )
          }
        }
    }
  }

  fun uploadLogo(context: Context, uri: Uri) {
    val form = _uiState.value.activeForm ?: return
    if (_uiState.value.isUploadingLogo) return
    val uploadId = form.eventId.ifBlank { VynozaEventEvaluator.slugifyEventId(form.title) }
    viewModelScope.launch {
      _uiState.update { it.copy(isUploadingLogo = true, errorMessage = null, statusMessage = null) }
      eventsSource.uploadEventImage(context, uri, uploadId, "logo")
        .onSuccess { asset ->
          _uiState.update { state ->
            state.copy(
              isUploadingLogo = false,
              statusMessage = "Festive logo uploaded to Cloudinary vynoza/events.",
              activeForm = state.activeForm?.copy(
                eventId = state.activeForm.eventId.ifBlank { uploadId },
                festiveLogoUrl = asset.secureUrl,
                festiveLogoPublicId = asset.publicId,
              ),
            )
          }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(
              isUploadingLogo = false,
              errorMessage = err.localizedMessage ?: "Festive logo upload failed.",
            )
          }
        }
    }
  }

  fun saveForm() {
    val form = _uiState.value.activeForm ?: return
    if (_uiState.value.isSaving) return
    val candidateId =
      if (form.isEditingExisting) form.eventId.trim()
      else form.eventId.trim().ifBlank { VynozaEventEvaluator.slugifyEventId(form.title) }
    if (!form.isEditingExisting && _uiState.value.events.any { it.eventId == candidateId }) {
      _uiState.update {
        it.copy(
          errorMessage = "An event with ID '$candidateId' already exists. Edit the existing event or use a different Event ID."
        )
      }
      return
    }
    val eventToSave = form.copy(eventId = candidateId).toEvent()
    val errors = VynozaEventEvaluator.validateForSave(eventToSave)
    if (errors.isNotEmpty()) {
      _uiState.update { it.copy(errorMessage = errors.first()) }
      return
    }
    viewModelScope.launch {
      _uiState.update { it.copy(isSaving = true, errorMessage = null, statusMessage = null) }
      eventsSource.saveEvent(eventToSave, isNew = !form.isEditingExisting)
        .onSuccess { saved ->
          _uiState.update { state ->
            val updatedList =
              (listOf(saved) + state.events.filterNot { it.eventId == saved.eventId })
                .sortedWith(
                  compareByDescending<AppEvent> { it.enabled }
                    .thenByDescending { it.startAtMs }
                )
            state.copy(
              isSaving = false,
              events = updatedList,
              activeForm = null,
              statusMessage = if (saved.enabled) {
                "Event saved and enabled for its scheduled window."
              } else {
                "Event saved (disabled until you activate it)."
              },
            )
          }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(
              isSaving = false,
              errorMessage = err.localizedMessage ?: "Unable to save event.",
            )
          }
        }
    }
  }

  fun toggleEnabled(event: AppEvent, enabled: Boolean) {
    viewModelScope.launch {
      _uiState.update { it.copy(errorMessage = null, statusMessage = null) }
      eventsSource.setEventEnabled(event, enabled)
        .onSuccess {
          _uiState.update { state ->
            state.copy(
              events = state.events.map {
                if (it.eventId == event.eventId) it.copy(enabled = enabled, updatedAtMs = clockMs()) else it
              },
              statusMessage = if (enabled) "Enabled '${event.title}'." else "Disabled '${event.title}'.",
            )
          }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(errorMessage = err.localizedMessage ?: "Could not update event status.")
          }
        }
    }
  }

  fun requestDelete(event: AppEvent) {
    _uiState.update { it.copy(deleteTargetEvent = event) }
  }

  fun cancelDelete() {
    _uiState.update { it.copy(deleteTargetEvent = null) }
  }

  fun confirmDelete() {
    val target = _uiState.value.deleteTargetEvent ?: return
    viewModelScope.launch {
      _uiState.update { it.copy(deleteTargetEvent = null, errorMessage = null, statusMessage = null) }
      eventsSource.deleteEvent(target.eventId)
        .onSuccess {
          _uiState.update { state ->
            state.copy(
              events = state.events.filterNot { it.eventId == target.eventId },
              statusMessage = "Deleted '${target.title}'.",
            )
          }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(errorMessage = err.localizedMessage ?: "Could not delete event.")
          }
        }
    }
  }
}
