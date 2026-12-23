package com.vynoza.app.ui.admin

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.core.templates.TemplateSlotType
import com.vynoza.app.core.templates.VideoTemplateCategory
import com.vynoza.app.core.templates.VideoTemplateRecord
import com.vynoza.app.core.templates.VideoTemplateSlot
import com.vynoza.app.core.templates.VideoTemplateStatus
import com.vynoza.app.core.templates.VideoTemplateValidator
import com.vynoza.app.data.music.VynozaMusicSource
import com.vynoza.app.data.templates.AdminTemplateSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class AdminTemplateFormState(
  val isEditingExisting: Boolean = false,
  val templateId: String = newTemplateId(),
  val name: String = "",
  val description: String = "",
  val category: VideoTemplateCategory = VideoTemplateCategory.FOR_YOU,
  val status: VideoTemplateStatus = VideoTemplateStatus.DRAFT,
  val featured: Boolean = false,
  val previewVideoUrl: String = "",
  val previewVideoPublicId: String = "",
  val coverImageUrl: String = "",
  val coverImagePublicId: String = "",
  val durationMs: Long = 6_000L,
  val requiredPhotoCount: Int = 2,
  val requiredVideoCount: Int = 0,
  val effectPresetId: String = StudioEffectCatalog.EFFECT_NONE_ID,
  val transitionStyle: EditorTransitionStyle = EditorTransitionStyle.CROSS_FADE,
  val textPlaceholder: String = "",
  val musicTrackId: String = "",
  val musicTitle: String = "",
  val musicStreamUrl: String = "",
) {
  companion object {
    fun newTemplateId(): String = "tpl_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    fun fromRecord(record: VideoTemplateRecord): AdminTemplateFormState =
      AdminTemplateFormState(
        isEditingExisting = true,
        templateId = record.templateId,
        name = record.name,
        description = record.description,
        category = record.category,
        status = record.status,
        featured = record.featured,
        previewVideoUrl = record.previewVideoUrl,
        previewVideoPublicId = record.previewVideoPublicId,
        coverImageUrl = record.coverImageUrl,
        coverImagePublicId = record.coverImagePublicId,
        durationMs = record.durationMs,
        requiredPhotoCount = record.requiredPhotoCount,
        requiredVideoCount = record.requiredVideoCount,
        effectPresetId = record.effectPresetId,
        transitionStyle = record.transitionStyle,
        textPlaceholder = record.textPlaceholder,
        musicTrackId = record.musicTrackId,
        musicTitle = record.musicTitle,
        musicStreamUrl = record.musicStreamUrl,
      )
  }
}

data class AdminTemplateManagerUiState(
  val isLoading: Boolean = true,
  val isSaving: Boolean = false,
  val isUploadingVideo: Boolean = false,
  val isUploadingCover: Boolean = false,
  val templates: List<VideoTemplateRecord> = emptyList(),
  val libraryTracks: List<MusicTrack> = emptyList(),
  val activeForm: AdminTemplateFormState? = null,
  val statusMessage: String? = null,
  val errorMessage: String? = null,
)

class AdminTemplateManagerViewModel(
  private val adminTemplateSource: AdminTemplateSource,
  private val vynozaMusicSource: VynozaMusicSource? = null,
) : ViewModel() {

  private val _uiState = MutableStateFlow(AdminTemplateManagerUiState())
  val uiState: StateFlow<AdminTemplateManagerUiState> = _uiState.asStateFlow()

  init {
    refresh()
  }

  fun refresh() {
    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
    viewModelScope.launch {
      val templatesResult = adminTemplateSource.listTemplates()
      val musicTracks =
        vynozaMusicSource?.getLibraryTracks(genre = null, limit = 100, forceRefresh = false)
          ?.getOrNull()
          .orEmpty()
      templatesResult.fold(
        onSuccess = { list ->
          _uiState.update {
            it.copy(
              isLoading = false,
              templates = list,
              libraryTracks = musicTracks,
              errorMessage = null,
            )
          }
        },
        onFailure = { err ->
          _uiState.update {
            it.copy(
              isLoading = false,
              libraryTracks = musicTracks,
              errorMessage = err.localizedMessage ?: "Unable to load templates.",
            )
          }
        },
      )
    }
  }

  fun startCreateForm() {
    _uiState.update {
      it.copy(activeForm = AdminTemplateFormState(), errorMessage = null, statusMessage = null)
    }
  }

  fun startEditForm(record: VideoTemplateRecord) {
    _uiState.update {
      it.copy(
        activeForm = AdminTemplateFormState.fromRecord(record),
        errorMessage = null,
        statusMessage = null,
      )
    }
  }

  fun closeForm() {
    _uiState.update { it.copy(activeForm = null, errorMessage = null) }
  }

  fun updateForm(transform: (AdminTemplateFormState) -> AdminTemplateFormState) {
    _uiState.update { cur ->
      val form = cur.activeForm ?: return@update cur
      cur.copy(activeForm = transform(form), errorMessage = null)
    }
  }

  fun uploadPreviewVideo(context: Context, uri: Uri) {
    val form = _uiState.value.activeForm ?: return
    _uiState.update { it.copy(isUploadingVideo = true, errorMessage = null, statusMessage = null) }
    viewModelScope.launch {
      adminTemplateSource.uploadAsset(context, uri, form.templateId, "preview").fold(
        onSuccess = { asset ->
          _uiState.update { cur ->
            val f = cur.activeForm ?: return@update cur.copy(isUploadingVideo = false)
            cur.copy(
              isUploadingVideo = false,
              activeForm = f.copy(
                previewVideoUrl = asset.secureUrl,
                previewVideoPublicId = asset.fullPublicId,
                durationMs = if (asset.durationMs >= 1_000L) asset.durationMs.coerceAtMost(120_000L) else f.durationMs,
              ),
              statusMessage = "Preview MP4 uploaded to Cloudinary.",
            )
          }
        },
        onFailure = { err ->
          _uiState.update {
            it.copy(
              isUploadingVideo = false,
              errorMessage = err.localizedMessage ?: "Failed to upload preview video.",
            )
          }
        },
      )
    }
  }

  fun uploadCoverImage(context: Context, uri: Uri) {
    val form = _uiState.value.activeForm ?: return
    _uiState.update { it.copy(isUploadingCover = true, errorMessage = null, statusMessage = null) }
    viewModelScope.launch {
      adminTemplateSource.uploadAsset(context, uri, form.templateId, "cover").fold(
        onSuccess = { asset ->
          _uiState.update { cur ->
            val f = cur.activeForm ?: return@update cur.copy(isUploadingCover = false)
            cur.copy(
              isUploadingCover = false,
              activeForm = f.copy(
                coverImageUrl = asset.secureUrl,
                coverImagePublicId = asset.fullPublicId,
              ),
              statusMessage = "Cover image uploaded to Cloudinary.",
            )
          }
        },
        onFailure = { err ->
          _uiState.update {
            it.copy(
              isUploadingCover = false,
              errorMessage = err.localizedMessage ?: "Failed to upload cover image.",
            )
          }
        },
      )
    }
  }

  fun saveForm(targetStatus: VideoTemplateStatus? = null) {
    val form = _uiState.value.activeForm ?: return
    val status = targetStatus ?: form.status
    val slots = buildSlotsFromCounts(form.requiredPhotoCount, form.requiredVideoCount, form.durationMs)
    val validationError =
      VideoTemplateValidator.validateTemplateDraftForSave(
        name = form.name,
        requiredPhotoCount = form.requiredPhotoCount,
        requiredVideoCount = form.requiredVideoCount,
        slots = slots,
        previewVideoUrl = form.previewVideoUrl,
        status = status,
      )
    if (validationError != null) {
      _uiState.update { it.copy(errorMessage = validationError) }
      return
    }

    val record =
      VideoTemplateRecord(
        templateId = form.templateId,
        name = form.name.trim(),
        description = form.description.trim(),
        category = form.category,
        status = status,
        featured = form.featured,
        previewVideoUrl = form.previewVideoUrl,
        previewVideoPublicId = form.previewVideoPublicId,
        coverImageUrl = form.coverImageUrl,
        coverImagePublicId = form.coverImagePublicId,
        durationMs = form.durationMs.coerceIn(1_000L, 120_000L),
        requiredPhotoCount = form.requiredPhotoCount.coerceIn(0, 20),
        requiredVideoCount = form.requiredVideoCount.coerceIn(0, 20),
        slots = slots,
        effectPresetId = form.effectPresetId,
        transitionStyle = form.transitionStyle,
        textPlaceholder = form.textPlaceholder.trim(),
        musicTrackId = form.musicTrackId,
        musicTitle = form.musicTitle,
        musicStreamUrl = form.musicStreamUrl,
      )

    _uiState.update { it.copy(isSaving = true, errorMessage = null, statusMessage = null) }
    viewModelScope.launch {
      adminTemplateSource.saveTemplate(record).fold(
        onSuccess = { saved ->
          _uiState.update { cur ->
            val updated = (listOf(saved) + cur.templates.filterNot { it.templateId == saved.templateId })
              .sortedByDescending { it.updatedAtMs }
            cur.copy(
              isSaving = false,
              templates = updated,
              activeForm = null,
              statusMessage =
                if (saved.status == VideoTemplateStatus.PUBLISHED) {
                  "Template \"${saved.name}\" published."
                } else {
                  "Template \"${saved.name}\" saved as ${saved.status.label}."
                },
            )
          }
        },
        onFailure = { err ->
          _uiState.update {
            it.copy(
              isSaving = false,
              errorMessage = err.localizedMessage ?: "Failed to save template.",
            )
          }
        },
      )
    }
  }

  fun togglePublishStatus(record: VideoTemplateRecord) {
    val nextStatus =
      if (record.status == VideoTemplateStatus.PUBLISHED) {
        VideoTemplateStatus.UNPUBLISHED
      } else {
        VideoTemplateStatus.PUBLISHED
      }
    _uiState.update { it.copy(isSaving = true, errorMessage = null) }
    viewModelScope.launch {
      adminTemplateSource.saveTemplate(record.copy(status = nextStatus)).fold(
        onSuccess = { saved ->
          _uiState.update { cur ->
            cur.copy(
              isSaving = false,
              templates = cur.templates.map { if (it.templateId == saved.templateId) saved else it },
              statusMessage = "\"${saved.name}\" is now ${saved.status.label}.",
            )
          }
        },
        onFailure = { err ->
          _uiState.update {
            it.copy(
              isSaving = false,
              errorMessage = err.localizedMessage ?: "Could not update status.",
            )
          }
        },
      )
    }
  }

  fun deleteTemplate(templateId: String) {
    _uiState.update { it.copy(isSaving = true, errorMessage = null) }
    viewModelScope.launch {
      adminTemplateSource.deleteTemplate(templateId).fold(
        onSuccess = {
          _uiState.update { cur ->
            cur.copy(
              isSaving = false,
              templates = cur.templates.filterNot { it.templateId == templateId },
              statusMessage = "Template deleted.",
            )
          }
        },
        onFailure = { err ->
          _uiState.update {
            it.copy(
              isSaving = false,
              errorMessage = err.localizedMessage ?: "Could not delete template.",
            )
          }
        },
      )
    }
  }

  fun dismissMessages() {
    _uiState.update { it.copy(errorMessage = null, statusMessage = null) }
  }

  private fun buildSlotsFromCounts(
    photoCount: Int,
    videoCount: Int,
    totalDurationMs: Long,
  ): List<VideoTemplateSlot> {
    val totalSlots = (photoCount + videoCount).coerceAtLeast(1)
    val perSlotMs = (totalDurationMs / totalSlots).coerceIn(1_000L, 15_000L)
    return buildList {
      var idx = 0
      repeat(photoCount) {
        add(VideoTemplateSlot(idx, TemplateSlotType.PHOTO, perSlotMs, "Photo ${it + 1}"))
        idx++
      }
      repeat(videoCount) {
        add(VideoTemplateSlot(idx, TemplateSlotType.VIDEO, perSlotMs, "Video ${it + 1}"))
        idx++
      }
      if (isEmpty()) {
        add(VideoTemplateSlot(0, TemplateSlotType.ANY, totalDurationMs.coerceIn(1_000L, 15_000L), "Clip 1"))
      }
    }
  }
}
