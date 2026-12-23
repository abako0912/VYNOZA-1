package com.vynoza.app.ui.admin

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.core.templates.MAX_RECIPE_SLOTS
import com.vynoza.app.core.templates.MAX_RECIPE_TEXT_OVERLAYS
import com.vynoza.app.core.templates.TEMPLATE_RECIPE_SCHEMA_VERSION
import com.vynoza.app.core.templates.TemplateRecipe
import com.vynoza.app.core.templates.TemplateRecipeEngine
import com.vynoza.app.core.templates.TemplateRecipeMusic
import com.vynoza.app.core.templates.TemplateRecipeSlot
import com.vynoza.app.core.templates.TemplateRecipeTextOverlay
import com.vynoza.app.core.templates.TemplateSlotType
import com.vynoza.app.core.templates.VideoTemplateCategory
import com.vynoza.app.core.templates.VideoTemplateRecord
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
  val recipe: TemplateRecipe = defaultRecipe(),
) {
  val durationMs: Long get() = recipe.totalDurationMs
  val requiredPhotoCount: Int get() = recipe.requiredPhotoCount
  val requiredVideoCount: Int get() = recipe.requiredVideoCount
  val effectPresetId: String get() = recipe.globalEffectPresetId
  val transitionStyle: EditorTransitionStyle get() = recipe.dominantTransitionStyle
  val textPlaceholder: String get() = recipe.primaryTextPlaceholder
  val musicTrackId: String get() = recipe.music?.trackId.orEmpty()
  val musicTitle: String get() = recipe.music?.title.orEmpty()
  val musicStreamUrl: String get() = recipe.music?.streamUrl.orEmpty()

  companion object {
    fun newTemplateId(): String = "tpl_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    fun defaultRecipe(): TemplateRecipe =
      TemplateRecipe(
        slots =
          TemplateRecipeEngine.computeTimeline(
            listOf(
              TemplateRecipeSlot(index = 0, mediaType = TemplateSlotType.PHOTO, label = "Slot 1", durationMs = 2_500L),
              TemplateRecipeSlot(index = 1, mediaType = TemplateSlotType.PHOTO, label = "Slot 2", durationMs = 2_500L),
            )
          ),
      ).normalized()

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
        recipe = TemplateRecipeEngine.resolveEffectiveRecipe(record),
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

  fun updateRecipe(transform: (TemplateRecipe) -> TemplateRecipe) {
    updateForm { form ->
      form.copy(recipe = transform(form.recipe).normalized())
    }
  }

  fun addSlot(mediaType: TemplateSlotType) {
    updateRecipe { recipe ->
      if (recipe.slots.size >= MAX_RECIPE_SLOTS) return@updateRecipe recipe
      val nextIdx = recipe.slots.size
      val defaultLabel =
        when (mediaType) {
          TemplateSlotType.PHOTO -> "Photo ${nextIdx + 1}"
          TemplateSlotType.VIDEO -> "Video ${nextIdx + 1}"
          TemplateSlotType.ANY -> "Clip ${nextIdx + 1}"
        }
      val newSlot =
        TemplateRecipeSlot(
          index = nextIdx,
          mediaType = mediaType,
          label = defaultLabel,
          durationMs = if (mediaType == TemplateSlotType.VIDEO) 3_000L else 2_500L,
        )
      recipe.copy(slots = TemplateRecipeEngine.computeTimeline(recipe.slots + newSlot))
    }
  }

  fun duplicateSlot(index: Int) {
    updateRecipe { recipe ->
      if (index !in recipe.slots.indices || recipe.slots.size >= MAX_RECIPE_SLOTS) return@updateRecipe recipe
      val source = recipe.slots[index]
      val copySlot =
        source.copy(
          id = TemplateRecipeSlot.newSlotId(),
          label = "${source.label} Copy".take(40),
        )
      val mutable = recipe.slots.toMutableList()
      mutable.add(index + 1, copySlot)
      recipe.copy(slots = TemplateRecipeEngine.computeTimeline(mutable))
    }
  }

  fun removeSlot(index: Int) {
    updateRecipe { recipe ->
      if (recipe.slots.size <= 1 || index !in recipe.slots.indices) return@updateRecipe recipe
      val remaining = recipe.slots.filterIndexed { i, _ -> i != index }
      recipe.copy(slots = TemplateRecipeEngine.computeTimeline(remaining))
    }
  }

  fun moveSlot(fromIndex: Int, toIndex: Int) {
    updateRecipe { recipe ->
      recipe.copy(slots = TemplateRecipeEngine.reorderSlot(recipe.slots, fromIndex, toIndex))
    }
  }

  fun updateSlot(index: Int, transform: (TemplateRecipeSlot) -> TemplateRecipeSlot) {
    updateRecipe { recipe ->
      if (index !in recipe.slots.indices) return@updateRecipe recipe
      val next = recipe.slots.mapIndexed { i, slot -> if (i == index) transform(slot) else slot }
      recipe.copy(slots = TemplateRecipeEngine.computeTimeline(next))
    }
  }

  fun addTextOverlay() {
    updateRecipe { recipe ->
      if (recipe.textOverlays.size >= MAX_RECIPE_TEXT_OVERLAYS) return@updateRecipe recipe
      val total = recipe.totalDurationMs.coerceAtLeast(1_000L)
      val overlay =
        TemplateRecipeTextOverlay(
          text = "",
          placeholder = "Headline ${recipe.textOverlays.size + 1}",
          startTimeMs = 0L,
          endTimeMs = total.coerceAtMost(4_000L),
        )
      recipe.copy(textOverlays = recipe.textOverlays + overlay)
    }
  }

  fun removeTextOverlay(overlayId: String) {
    updateRecipe { recipe ->
      recipe.copy(textOverlays = recipe.textOverlays.filterNot { it.id == overlayId })
    }
  }

  fun updateTextOverlay(
    overlayId: String,
    transform: (TemplateRecipeTextOverlay) -> TemplateRecipeTextOverlay,
  ) {
    updateRecipe { recipe ->
      recipe.copy(
        textOverlays = recipe.textOverlays.map { ov -> if (ov.id == overlayId) transform(ov) else ov }
      )
    }
  }

  fun selectLibraryMusic(track: MusicTrack?) {
    updateRecipe { recipe ->
      if (track == null) {
        recipe.copy(music = null)
      } else {
        val current = recipe.music
        recipe.copy(
          music =
            TemplateRecipeMusic(
              trackId = track.id,
              title = track.title,
              artistName = track.artistName.ifBlank { "VYNOZA Library" },
              streamUrl = track.streamUrl,
              startOffsetMs = current?.startOffsetMs ?: 0L,
              volume = current?.volume ?: recipe.musicVolume,
              fadeInMs = current?.fadeInMs ?: 0L,
              fadeOutMs = current?.fadeOutMs ?: 400L,
              bpm = current?.bpm ?: 0,
              beatMarkersMs = current?.beatMarkersMs.orEmpty(),
            )
        )
      }
    }
  }

  fun applyBeatSync() {
    updateRecipe { recipe ->
      val music = recipe.music
      val aligned =
        TemplateRecipeEngine.alignSlotsToBeats(
          slots = recipe.slots,
          beatMarkersMs = music?.beatMarkersMs.orEmpty(),
          bpm = music?.bpm ?: 0,
        )
      val totalDur = aligned.sumOf { it.durationMs }.coerceAtLeast(1_000L)
      val generatedBeats =
        if (music != null && music.bpm in 40..240) {
          TemplateRecipeEngine.generateBeatMarkersMs(music.bpm, totalDur)
        } else {
          music?.beatMarkersMs.orEmpty()
        }
      recipe.copy(
        slots = aligned,
        beatSyncEnabled = true,
        music = music?.copy(beatMarkersMs = generatedBeats),
      )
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
    val recipe = form.recipe.normalized()
    val recipeError = TemplateRecipeEngine.validateRecipeForSave(recipe)
    if (recipeError != null) {
      _uiState.update { it.copy(errorMessage = recipeError) }
      return
    }
    val legacySlots = recipe.slots.mapIndexed { idx, slot -> slot.toLegacySlot(idx) }
    val validationError =
      VideoTemplateValidator.validateTemplateDraftForSave(
        name = form.name,
        requiredPhotoCount = recipe.requiredPhotoCount,
        requiredVideoCount = recipe.requiredVideoCount,
        slots = legacySlots,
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
        durationMs = recipe.totalDurationMs.coerceIn(1_000L, 120_000L),
        requiredPhotoCount = recipe.requiredPhotoCount.coerceIn(0, MAX_RECIPE_SLOTS),
        requiredVideoCount = recipe.requiredVideoCount.coerceIn(0, MAX_RECIPE_SLOTS),
        slots = legacySlots,
        effectPresetId = recipe.globalEffectPresetId,
        transitionStyle = recipe.dominantTransitionStyle,
        textPlaceholder = recipe.primaryTextPlaceholder.take(120),
        musicTrackId = recipe.music?.trackId.orEmpty(),
        musicTitle = recipe.music?.title.orEmpty(),
        musicStreamUrl = recipe.music?.streamUrl.orEmpty(),
        schemaVersion = TEMPLATE_RECIPE_SCHEMA_VERSION,
        recipe = recipe,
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
}
