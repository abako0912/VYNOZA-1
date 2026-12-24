package com.vynoza.app.ui.studio

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.studio.AudioMixSettings
import com.vynoza.app.core.studio.CameraCaptureOutput
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.DraftPrivacy
import com.vynoza.app.core.studio.EditorCaptionOverlay
import com.vynoza.app.core.studio.EditorCaptionStyle
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.studio.EditorStickerOverlay
import com.vynoza.app.core.studio.EditorTextAlignment
import com.vynoza.app.core.studio.EditorTextOverlay
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.MusicTrimSelection
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.core.templates.TemplateRecipe
import com.vynoza.app.core.templates.TemplateRecipeEngine
import com.vynoza.app.core.templates.TemplateRecipeMusic
import com.vynoza.app.core.templates.TemplateTransitionType
import com.vynoza.app.data.music.AudiusLicenseEvaluator
import com.vynoza.app.data.music.MusicLicenseDecision
import com.vynoza.app.data.music.StudioAudioPreviewController
import com.vynoza.app.data.music.VynozaMusicSource
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.data.studio.StudioDraftMediaHelper
import com.vynoza.app.data.studio.StudioExportRequest
import com.vynoza.app.data.studio.StudioFilePaths
import com.vynoza.app.data.studio.StudioMediaProcessor
import com.vynoza.app.data.studio.StudioVideoExporter
import com.vynoza.app.ui.create.CreateViewModel
import com.vynoza.app.ui.create.PublishPostState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

sealed interface VideoEditorExportState {
  data object Idle : VideoEditorExportState
  data class Exporting(val progress: Float) : VideoEditorExportState
  data class Exported(val file: File, val uriString: String) : VideoEditorExportState
  data class Error(val message: String) : VideoEditorExportState
}

enum class VideoEditorTab(val label: String) {
  EDIT_AND_AUDIO("Edit & Audio"),
  COVER_AND_PUBLISH("Cover & Publish"),
}

enum class VideoEditorTool(val label: String) {
  NONE("None"),
  TEXT("Text"),
  STICKERS("Stickers"),
  EFFECTS("Effects"),
  FILTERS("Filters"),
  VOICE("Voice"),
  CAPTIONS("Captions"),
  TIMELINE("Clips"),
}

data class VideoEditorUiState(
  val draftId: String,
  val createdAtMs: Long,
  val title: String = "",
  val templateId: String? = null,
  val templateRecipe: TemplateRecipe? = null,
  val clips: List<EditorMediaClip> = emptyList(),
  val selectedClipIndex: Int = 0,
  val missingClipIds: Set<String> = emptySet(),
  val effectPresetId: String = StudioEffectCatalog.EFFECT_NONE_ID,
  val transitionStyle: EditorTransitionStyle = EditorTransitionStyle.NONE,
  val textOverlay: EditorTextOverlay = EditorTextOverlay(),
  val stickerOverlay: EditorStickerOverlay = EditorStickerOverlay(),
  val captionOverlay: EditorCaptionOverlay = EditorCaptionOverlay(),
  val suggestedTracks: List<MusicTrack> = emptyList(),
  val isLoadingSuggestions: Boolean = false,
  val selectedMusic: MusicTrimSelection? = null,
  val musicLicenseDecision: MusicLicenseDecision = AudiusLicenseEvaluator.evaluate(null),
  val audioMix: AudioMixSettings = AudioMixSettings(),
  val coverFrameUriString: String? = null,
  val coverTimestampMs: Long = 0L,
  val isExtractingCover: Boolean = false,
  val isEditCoverSheetOpen: Boolean = false,
  val caption: String = "",
  val hashtags: List<String> = emptyList(),
  val mentions: List<String> = emptyList(),
  val locationLabel: String = "",
  val includeLocationInCaption: Boolean = true,
  val attachedLinkUrl: String = "",
  val includeLinkInCaption: Boolean = true,
  val shareAfterPublish: Boolean = false,
  val privacy: DraftPrivacy = DraftPrivacy.PUBLIC,
  val activeTab: VideoEditorTab = VideoEditorTab.EDIT_AND_AUDIO,
  val activeTool: VideoEditorTool = VideoEditorTool.NONE,
  val isMusicSheetOpen: Boolean = false,
  val isPreviewPlaying: Boolean = true,
  val isPreviewingExported: Boolean = false,
  val isPreviewingTemplateSequence: Boolean = false,
  val previewPositionMs: Long = 0L,
  val exportState: VideoEditorExportState = VideoEditorExportState.Idle,
  val isSavingDraft: Boolean = false,
  val draftStatusMessage: String? = null,
  val errorMessage: String? = null,
  val isAddingMedia: Boolean = false,
  val hasStartedPublishInSession: Boolean = false,
) {
  val selectedClip: EditorMediaClip?
    get() = clips.getOrNull(selectedClipIndex.coerceIn(0, (clips.size - 1).coerceAtLeast(0)))

  val totalDurationMs: Long
    get() = clips.sumOf { it.effectiveDurationMs }

  val hasMusicLicenseConflict: Boolean
    get() = selectedMusic != null && audioMix.musicVolume > 0.001f && !musicLicenseDecision.canEmbed

  val composedCaption: String
    get() =
      CreateStudioDraft(
        id = draftId,
        caption = caption,
        hashtags = hashtags,
        mentions = mentions,
        locationLabel = locationLabel,
        includeLocationInCaption = includeLocationInCaption,
        attachedLinkUrl = attachedLinkUrl,
        includeLinkInCaption = includeLinkInCaption,
      ).buildPublishCaption()

  val exportedFile: File?
    get() = (exportState as? VideoEditorExportState.Exported)?.file
}

class VideoEditorViewModel(
  private val localStore: CreateStudioLocalStore,
  private val videoExporter: StudioVideoExporter,
  private val audioPreviewController: StudioAudioPreviewController? = null,
  private val createViewModel: CreateViewModel? = null,
  initialDraft: CreateStudioDraft,
  private val vynozaMusicSource: VynozaMusicSource? = null,
) : ViewModel() {

  constructor(
    localStore: CreateStudioLocalStore,
    videoExporter: StudioVideoExporter,
    audioPreviewController: StudioAudioPreviewController? = null,
    createViewModel: CreateViewModel? = null,
    captureOutput: CameraCaptureOutput,
  ) : this(
    localStore = localStore,
    videoExporter = videoExporter,
    audioPreviewController = audioPreviewController,
    createViewModel = createViewModel,
    initialDraft =
      CreateStudioDraft(
        clips = captureOutput.clips,
        selectedMusic = captureOutput.selectedMusic,
        effectPresetId = captureOutput.effectPresetId,
      ),
  )

  private val _uiState =
    MutableStateFlow(
      VideoEditorUiState(
        draftId = initialDraft.id,
        createdAtMs = initialDraft.createdAtMs,
        title = initialDraft.title,
        templateId = initialDraft.templateId,
        templateRecipe = initialDraft.templateRecipe,
        clips = initialDraft.clips,
        effectPresetId = initialDraft.effectPresetId,
        transitionStyle = initialDraft.transitionStyle,
        textOverlay = initialDraft.textOverlay,
        stickerOverlay = initialDraft.stickerOverlay,
        captionOverlay = initialDraft.captionOverlay,
        selectedMusic = initialDraft.selectedMusic,
        musicLicenseDecision = AudiusLicenseEvaluator.evaluate(initialDraft.selectedMusic?.track),
        audioMix = initialDraft.audioMix.normalized(),
        coverFrameUriString = initialDraft.coverFrameUriString,
        coverTimestampMs = initialDraft.coverTimestampMs,
        caption = initialDraft.caption,
        hashtags = initialDraft.hashtags,
        mentions = initialDraft.mentions,
        locationLabel = initialDraft.locationLabel,
        includeLocationInCaption = initialDraft.includeLocationInCaption,
        attachedLinkUrl = initialDraft.attachedLinkUrl,
        includeLinkInCaption = initialDraft.includeLinkInCaption,
        shareAfterPublish = initialDraft.shareAfterPublish,
        isPreviewingTemplateSequence = initialDraft.templateRecipe != null,
        privacy = initialDraft.privacy,
      )
    )
  val uiState: StateFlow<VideoEditorUiState> = _uiState.asStateFlow()

  private var exportJob: Job? = null
  private var publishAfterExport = false
  private var wasPlayingMusicPreview = false

  init {
    loadSuggestedMusic()
  }

  fun loadSuggestedMusic() {
    val source = vynozaMusicSource ?: return
    _uiState.update { it.copy(isLoadingSuggestions = true) }
    viewModelScope.launch {
      val result = source.getLibraryTracks(genre = null, limit = 12, forceRefresh = false)
      val tracks = result.getOrNull().orEmpty().filter { it.isStreamable && it.streamUrl.isNotBlank() }.take(8)
      _uiState.update { it.copy(suggestedTracks = tracks, isLoadingSuggestions = false) }
    }
  }

  fun applySuggestedTrack(track: MusicTrack) {
    val trimDuration =
      _uiState.value.totalDurationMs
        .coerceAtLeast(MusicTrimSelection.MIN_TRIM_DURATION_MS)
        .coerceAtMost(MusicTrimSelection.MAX_TRIM_DURATION_MS)
        .coerceAtMost(track.durationMs)
    onMusicSelected(
      MusicTrimSelection(
        track = track,
        startMs = 0L,
        durationMs = trimDuration.coerceAtLeast(1_000L),
      )
    )
  }

  fun validateExistingMedia(context: Context) {
    val snapshot = _uiState.value.toDraft()
    viewModelScope.launch {
      val inspection = StudioDraftMediaHelper.validateDraftMedia(context, snapshot)
      _uiState.update { cur ->
        cur.copy(
          missingClipIds = inspection.missingClipIds,
          coverFrameUriString = if (inspection.isCoverMissing) null else cur.coverFrameUriString,
        )
      }
    }
  }

  fun selectTab(tab: VideoEditorTab) {
    _uiState.update {
      it.copy(
        activeTab = tab,
        activeTool = if (tab == VideoEditorTab.COVER_AND_PUBLISH) VideoEditorTool.NONE else it.activeTool,
      )
    }
  }

  fun toggleTool(tool: VideoEditorTool) {
    _uiState.update { cur ->
      cur.copy(activeTool = if (cur.activeTool == tool) VideoEditorTool.NONE else tool)
    }
  }

  fun selectTool(tool: VideoEditorTool) {
    _uiState.update { it.copy(activeTool = tool) }
  }

  fun setEditCoverSheetOpen(open: Boolean) {
    _uiState.update { it.copy(isEditCoverSheetOpen = open) }
  }

  fun selectClip(index: Int) {
    _uiState.update { cur ->
      val clamped = index.coerceIn(0, (cur.clips.size - 1).coerceAtLeast(0))
      cur.copy(selectedClipIndex = clamped, previewPositionMs = 0L)
    }
  }

  fun addGalleryMedia(context: Context, uris: List<Uri>) {
    if (uris.isEmpty()) return
    _uiState.update { it.copy(isAddingMedia = true, errorMessage = null) }
    viewModelScope.launch {
      val added = StudioMediaProcessor.inspectGalleryUris(context, uris)
      if (added.isEmpty()) {
        _uiState.update {
          it.copy(
            isAddingMedia = false,
            errorMessage = "Could not open the selected media item(s).",
          )
        }
      } else {
        _uiState.update { cur ->
          cur.copy(
            isAddingMedia = false,
            clips = cur.clips + added,
            exportState = VideoEditorExportState.Idle,
            isPreviewingExported = false,
          )
        }
      }
    }
  }

  fun removeClip(clipId: String) {
    _uiState.update { cur ->
      if (cur.clips.size <= 1 && clipId !in cur.missingClipIds) {
        return@update cur.copy(errorMessage = "Keep at least one clip in the editor.")
      }
      val nextClips = cur.clips.filterNot { it.id == clipId }
      val removedClip = cur.clips.firstOrNull { it.id == clipId }
      val nextIdx = cur.selectedClipIndex.coerceIn(0, (nextClips.size - 1).coerceAtLeast(0))
      val nextRecipe =
        cur.templateRecipe?.let { recipe ->
          val nextSlots =
            if (removedClip?.templateSlotId != null) {
              recipe.slots.filterNot { it.id == removedClip.templateSlotId }
            } else {
              recipe.slots
            }
          if (nextSlots.isNotEmpty()) {
            recipe.copy(slots = TemplateRecipeEngine.computeTimeline(nextSlots))
          } else {
            recipe
          }
        }
      cur.copy(
        clips = nextClips,
        templateRecipe = nextRecipe,
        selectedClipIndex = nextIdx,
        missingClipIds = cur.missingClipIds - clipId,
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun removeMissingClips() {
    _uiState.update { cur ->
      val remaining = cur.clips.filterNot { it.id in cur.missingClipIds }
      cur.copy(
        clips = remaining,
        selectedClipIndex = 0,
        missingClipIds = emptySet(),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateClipTrim(clipId: String, trimStartMs: Long, trimEndMs: Long) {
    _uiState.update { cur ->
      val updatedClips =
        cur.clips.map { clip ->
          if (clip.id != clipId) {
            clip
          } else if (clip.kind == EditorMediaKind.PHOTO) {
            val dur = trimEndMs.coerceIn(1_000L, 15_000L)
            clip.copy(durationMs = dur, trimStartMs = 0L, trimEndMs = dur)
          } else {
            val safeStart = trimStartMs.coerceIn(0L, (clip.durationMs - 500L).coerceAtLeast(0L))
            val safeEnd = trimEndMs.coerceIn((safeStart + 500L).coerceAtMost(clip.durationMs), clip.durationMs)
            clip.copy(trimStartMs = safeStart, trimEndMs = safeEnd)
          }
        }
      val updatedClip = updatedClips.firstOrNull { it.id == clipId }
      val nextRecipe =
        cur.templateRecipe?.let { recipe ->
          if (updatedClip == null) {
            recipe
          } else {
            val nextSlots =
              recipe.slots.map { slot ->
                if (slot.id == updatedClip.templateSlotId) {
                  val newDur = updatedClip.effectiveDurationMs.coerceIn(500L, 60_000L)
                  slot.copy(
                    durationMs = newDur,
                    trimStartMs = if (updatedClip.kind == EditorMediaKind.VIDEO) updatedClip.trimStartMs else 0L,
                  )
                } else {
                  slot
                }
              }
            recipe.copy(slots = TemplateRecipeEngine.computeTimeline(nextSlots))
          }
        }
      cur.copy(
        clips = updatedClips,
        templateRecipe = nextRecipe,
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updatePhotoClipDuration(clipId: String, durationMs: Long) {
    updateClipTrim(clipId, 0L, durationMs)
  }

  fun moveClipLeft(index: Int) {
    _uiState.update { cur ->
      if (index <= 0 || index >= cur.clips.size) return@update cur
      val mutable = cur.clips.toMutableList()
      val moved = mutable.removeAt(index)
      mutable.add(index - 1, moved)
      val nextSelected =
        when (cur.selectedClipIndex) {
          index -> index - 1
          index - 1 -> index
          else -> cur.selectedClipIndex
        }
      val nextRecipe =
        cur.templateRecipe?.let { recipe ->
          if (index < recipe.slots.size && index - 1 < recipe.slots.size) {
            recipe.copy(slots = TemplateRecipeEngine.reorderSlot(recipe.slots, index, index - 1))
          } else {
            recipe
          }
        }
      cur.copy(
        clips = mutable,
        templateRecipe = nextRecipe,
        selectedClipIndex = nextSelected,
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun moveClipRight(index: Int) {
    _uiState.update { cur ->
      if (index < 0 || index >= cur.clips.size - 1) return@update cur
      val mutable = cur.clips.toMutableList()
      val moved = mutable.removeAt(index)
      mutable.add(index + 1, moved)
      val nextSelected =
        when (cur.selectedClipIndex) {
          index -> index + 1
          index + 1 -> index
          else -> cur.selectedClipIndex
        }
      val nextRecipe =
        cur.templateRecipe?.let { recipe ->
          if (index < recipe.slots.size && index + 1 < recipe.slots.size) {
            recipe.copy(slots = TemplateRecipeEngine.reorderSlot(recipe.slots, index, index + 1))
          } else {
            recipe
          }
        }
      cur.copy(
        clips = mutable,
        templateRecipe = nextRecipe,
        selectedClipIndex = nextSelected,
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun selectEffectPreset(effectPresetId: String) {
    _uiState.update { cur ->
      cur.copy(
        effectPresetId = effectPresetId,
        templateRecipe = cur.templateRecipe?.copy(globalEffectPresetId = effectPresetId),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun applyRandomEffect(seed: Int? = null): String {
    val currentId = _uiState.value.effectPresetId
    val candidates =
      StudioEffectCatalog.presets.filter {
        it.id != StudioEffectCatalog.EFFECT_NONE_ID && it.id != currentId
      }
    val pool = candidates.ifEmpty { StudioEffectCatalog.presets.filter { it.id != StudioEffectCatalog.EFFECT_NONE_ID } }
    val picked =
      if (seed != null) {
        pool[kotlin.math.abs(seed) % pool.size]
      } else {
        pool.random()
      }
    selectEffectPreset(picked.id)
    return picked.id
  }

  fun selectTransition(style: EditorTransitionStyle) {
    val mapped = TemplateTransitionType.fromLegacy(style)
    _uiState.update { cur ->
      val nextRecipe =
        cur.templateRecipe?.let { recipe ->
          val nextSlots =
            recipe.slots.mapIndexed { idx, slot ->
              if (idx < recipe.slots.lastIndex) {
                slot.copy(
                  transitionOut = mapped,
                  transitionDurationMs = if (mapped == TemplateTransitionType.NONE) 0L else slot.transitionDurationMs.coerceAtLeast(350L),
                )
              } else {
                slot
              }
            }
          recipe.copy(slots = nextSlots)
        }
      cur.copy(
        transitionStyle = style,
        templateRecipe = nextRecipe,
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateTextOverlayText(text: String) {
    val clampedText = text.take(120)
    _uiState.update { cur ->
      val nextRecipe =
        cur.templateRecipe?.let { recipe ->
          val editIdx = recipe.textOverlays.indexOfFirst { it.editable }.takeIf { it >= 0 } ?: -1
          if (editIdx >= 0) {
            recipe.copy(
              textOverlays =
                recipe.textOverlays.mapIndexed { idx, ov ->
                  if (idx == editIdx) ov.copy(text = clampedText) else ov
                }
            )
          } else {
            recipe
          }
        }
      cur.copy(
        textOverlay = cur.textOverlay.copy(text = clampedText),
        templateRecipe = nextRecipe,
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateTextOverlayPosition(position: EditorTextAlignment) {
    _uiState.update { cur ->
      cur.copy(
        textOverlay = cur.textOverlay.copy(position = position),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateTextOverlayColor(colorArgb: Long) {
    _uiState.update { cur ->
      cur.copy(
        textOverlay = cur.textOverlay.copy(colorArgb = colorArgb),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateTextOverlayScale(scale: Float) {
    _uiState.update { cur ->
      cur.copy(
        textOverlay = cur.textOverlay.copy(fontScale = scale.coerceIn(0.7f, 1.6f)),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun selectSticker(symbol: String) {
    _uiState.update { cur ->
      cur.copy(
        stickerOverlay = cur.stickerOverlay.copy(symbol = symbol),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun clearSticker() {
    _uiState.update { cur ->
      cur.copy(
        stickerOverlay = EditorStickerOverlay(),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateStickerPosition(position: EditorTextAlignment) {
    _uiState.update { cur ->
      cur.copy(
        stickerOverlay = cur.stickerOverlay.copy(position = position),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateStickerScale(scale: Float) {
    _uiState.update { cur ->
      cur.copy(
        stickerOverlay = cur.stickerOverlay.copy(scale = scale.coerceIn(0.7f, 1.8f)),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateCaptionOverlayText(text: String) {
    _uiState.update { cur ->
      cur.copy(
        captionOverlay = cur.captionOverlay.copy(text = text.take(120)),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateCaptionOverlayStyle(style: EditorCaptionStyle) {
    _uiState.update { cur ->
      cur.copy(
        captionOverlay = cur.captionOverlay.copy(style = style),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun openMusicStudio() {
    pauseSyncedMusicPreview()
    audioPreviewController?.setVolume(1f)
    _uiState.update { it.copy(isPreviewPlaying = false, isMusicSheetOpen = true) }
  }

  fun closeMusicStudio() {
    audioPreviewController?.pause()
    audioPreviewController?.setVolume(_uiState.value.audioMix.musicVolume)
    _uiState.update { it.copy(isMusicSheetOpen = false) }
  }

  fun onMusicSelected(selection: MusicTrimSelection) {
    audioPreviewController?.pause()
    audioPreviewController?.setVolume(_uiState.value.audioMix.musicVolume)
    val decision = AudiusLicenseEvaluator.evaluate(selection.track)
    _uiState.update { cur ->
      val nextRecipe =
        cur.templateRecipe?.let { recipe ->
          recipe.copy(
            music =
              TemplateRecipeMusic(
                trackId = selection.track.id,
                title = selection.track.title,
                artistName = selection.track.artistName,
                streamUrl = selection.track.streamUrl,
                startOffsetMs = selection.clampedStartMs,
                volume = cur.audioMix.musicVolume,
                fadeInMs = recipe.music?.fadeInMs ?: 0L,
                fadeOutMs = recipe.music?.fadeOutMs ?: 400L,
                bpm = recipe.music?.bpm ?: 0,
                beatMarkersMs = recipe.music?.beatMarkersMs ?: emptyList(),
              )
          )
        }
      cur.copy(
        selectedMusic = selection,
        templateRecipe = nextRecipe,
        musicLicenseDecision = decision,
        isMusicSheetOpen = false,
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
        errorMessage = null,
      )
    }
  }

  fun removeSelectedMusic() {
    pauseSyncedMusicPreview()
    _uiState.update { cur ->
      cur.copy(
        selectedMusic = null,
        templateRecipe = cur.templateRecipe?.copy(music = null),
        musicLicenseDecision = AudiusLicenseEvaluator.evaluate(null),
        audioMix = cur.audioMix.copy(syncOffsetMs = 0L),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
        errorMessage = null,
      )
    }
  }

  fun updateOriginalAudioVolume(volume: Float) {
    val clamped = volume.coerceIn(0f, 1f)
    _uiState.update { cur ->
      cur.copy(
        audioMix = cur.audioMix.copy(originalAudioVolume = clamped),
        templateRecipe = cur.templateRecipe?.copy(originalAudioVolume = clamped),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun updateMusicVolume(volume: Float) {
    val clamped = volume.coerceIn(0f, 1f)
    audioPreviewController?.setVolume(clamped)
    if (clamped <= 0.001f) {
      pauseSyncedMusicPreview()
    }
    _uiState.update { cur ->
      val nextRecipe =
        cur.templateRecipe?.let { recipe ->
          recipe.copy(
            musicVolume = clamped,
            music = recipe.music?.copy(volume = clamped),
          )
        }
      cur.copy(
        audioMix = cur.audioMix.copy(musicVolume = clamped),
        templateRecipe = nextRecipe,
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
        errorMessage = null,
      )
    }
  }

  fun updateMusicSyncOffset(offsetMs: Long) {
    _uiState.update { cur ->
      val maxOffset = cur.totalDurationMs.coerceIn(0L, 60_000L)
      cur.copy(
        audioMix = cur.audioMix.copy(syncOffsetMs = offsetMs.coerceIn(0L, maxOffset)),
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun setPreviewPlaying(playing: Boolean) {
    _uiState.update { it.copy(isPreviewPlaying = playing) }
    if (!playing) {
      pauseSyncedMusicPreview()
    }
  }

  fun togglePreviewPlayPause() {
    setPreviewPlaying(!_uiState.value.isPreviewPlaying)
  }

  fun setPreviewingExported(previewExported: Boolean) {
    if (previewExported && _uiState.value.exportState !is VideoEditorExportState.Exported) return
    if (previewExported) {
      pauseSyncedMusicPreview()
    }
    _uiState.update { it.copy(isPreviewingExported = previewExported, previewPositionMs = 0L) }
  }

  fun setPreviewingTemplateSequence(enabled: Boolean) {
    val cur = _uiState.value
    if (enabled && cur.templateRecipe == null) return
    _uiState.update {
      it.copy(
        isPreviewingTemplateSequence = enabled,
        isPreviewingExported = if (enabled) false else it.isPreviewingExported,
        previewPositionMs = 0L,
      )
    }
  }

  fun onPreviewProgressTick(globalPositionMs: Long) {
    val cur = _uiState.value
    _uiState.update { it.copy(previewPositionMs = globalPositionMs.coerceAtLeast(0L)) }

    if (cur.isPreviewingExported || !cur.isPreviewPlaying || cur.isMusicSheetOpen) {
      pauseSyncedMusicPreview()
      return
    }

    val music = cur.selectedMusic
    if (music == null || cur.audioMix.musicVolume <= 0.001f || !music.track.isStreamable) {
      pauseSyncedMusicPreview()
      return
    }

    val offsetMs = cur.audioMix.syncOffsetMs
    if (globalPositionMs < offsetMs) {
      pauseSyncedMusicPreview()
      return
    }

    val previewCtrl = audioPreviewController ?: return
    val recipeMusic = cur.templateRecipe?.music
    val effectiveTotalMs = cur.totalDurationMs.coerceAtLeast(500L)
    var fadeEnv = 1f
    if (recipeMusic != null) {
      val elapsedMusicMs = (globalPositionMs - offsetMs).coerceAtLeast(0L)
      if (recipeMusic.fadeInMs > 0L && elapsedMusicMs < recipeMusic.fadeInMs) {
        fadeEnv = minOf(fadeEnv, (elapsedMusicMs.toFloat() / recipeMusic.fadeInMs.toFloat()).coerceIn(0f, 1f))
      }
      val remainingMusicMs = (effectiveTotalMs - offsetMs - elapsedMusicMs).coerceAtLeast(0L)
      if (recipeMusic.fadeOutMs > 0L && remainingMusicMs < recipeMusic.fadeOutMs) {
        fadeEnv = minOf(fadeEnv, (remainingMusicMs.toFloat() / recipeMusic.fadeOutMs.toFloat()).coerceIn(0f, 1f))
      }
    }
    previewCtrl.setVolume((cur.audioMix.musicVolume * fadeEnv).coerceIn(0f, 1f))
    val targetAudioMs =
      music.clampedStartMs + ((globalPositionMs - offsetMs) % music.clampedDurationMs)
    val previewState = previewCtrl.state.value
    if (previewState.activeTrackId != music.track.id || !previewState.isPlaying) {
      previewCtrl.playPreview(
        track = music.track,
        startMs = music.clampedStartMs,
        endMs = music.endMs,
      )
      previewCtrl.seekTo(targetAudioMs)
      wasPlayingMusicPreview = true
    } else if (kotlin.math.abs(previewState.positionMs - targetAudioMs) > 650L) {
      previewCtrl.seekTo(targetAudioMs)
    }
  }

  private fun pauseSyncedMusicPreview() {
    if (wasPlayingMusicPreview) {
      audioPreviewController?.pause()
      wasPlayingMusicPreview = false
    } else {
      audioPreviewController?.pause()
    }
  }

  fun updateCaption(caption: String) {
    _uiState.update {
      it.copy(
        caption = caption.take(CreateStudioDraft.MAX_FIRESTORE_CAPTION_LENGTH),
        errorMessage = null,
      )
    }
  }

  fun addHashtag(raw: String) {
    val normalized = CreateStudioDraft.normalizeHashtag(raw) ?: return
    _uiState.update { cur ->
      if (cur.hashtags.any { it.equals(normalized, ignoreCase = true) }) {
        cur
      } else {
        cur.copy(hashtags = cur.hashtags + normalized)
      }
    }
  }

  fun removeHashtag(tag: String) {
    _uiState.update { cur ->
      cur.copy(hashtags = cur.hashtags.filterNot { it == tag })
    }
  }

  fun addMention(raw: String) {
    val normalized = CreateStudioDraft.normalizeMention(raw) ?: return
    _uiState.update { cur ->
      if (cur.mentions.any { it.equals(normalized, ignoreCase = true) }) {
        cur
      } else {
        cur.copy(mentions = cur.mentions + normalized)
      }
    }
  }

  fun removeMention(mention: String) {
    _uiState.update { cur ->
      cur.copy(mentions = cur.mentions.filterNot { it == mention })
    }
  }

  fun updateLocation(label: String) {
    _uiState.update { it.copy(locationLabel = label.take(48)) }
  }

  fun setIncludeLocationInCaption(include: Boolean) {
    _uiState.update { it.copy(includeLocationInCaption = include) }
  }

  fun updateAttachedLink(url: String) {
    _uiState.update { it.copy(attachedLinkUrl = url.take(120)) }
  }

  fun setIncludeLinkInCaption(include: Boolean) {
    _uiState.update { it.copy(includeLinkInCaption = include) }
  }

  fun setShareAfterPublish(enabled: Boolean) {
    _uiState.update { it.copy(shareAfterPublish = enabled) }
  }

  fun selectPrivacy(privacy: DraftPrivacy) {
    _uiState.update { it.copy(privacy = privacy) }
  }

  fun updateCoverTimestamp(timestampMs: Long) {
    _uiState.update { cur ->
      cur.copy(coverTimestampMs = timestampMs.coerceIn(0L, cur.totalDurationMs.coerceAtLeast(0L)))
    }
  }

  fun captureCoverFrame(context: Context) {
    val cur = _uiState.value
    if (cur.clips.isEmpty() || cur.isExtractingCover) return
    _uiState.update { it.copy(isExtractingCover = true, errorMessage = null) }
    viewModelScope.launch {
      val extracted =
        StudioDraftMediaHelper.extractCoverFrame(
          context = context,
          clips = cur.clips,
          coverTimestampMs = cur.coverTimestampMs,
          draftId = cur.draftId,
          userId = localStore.scopeUserId,
        )
      extracted.fold(
        onSuccess = { coverUri ->
          _uiState.update {
            it.copy(
              isExtractingCover = false,
              coverFrameUriString = coverUri.toString(),
              draftStatusMessage = "Cover frame captured.",
            )
          }
        },
        onFailure = { err ->
          _uiState.update {
            it.copy(
              isExtractingCover = false,
              errorMessage = err.localizedMessage ?: "Unable to extract cover frame.",
            )
          }
        },
      )
    }
  }

  fun exportEditedVideo(
    context: Context,
    thenPublish: Boolean = false,
  ) {
    val cur = _uiState.value
    if (cur.exportState is VideoEditorExportState.Exporting) return

    if (cur.clips.isEmpty()) {
      _uiState.update { it.copy(errorMessage = "Add at least one clip before exporting.") }
      return
    }
    if (cur.missingClipIds.isNotEmpty()) {
      _uiState.update {
        it.copy(errorMessage = "Remove or replace missing media clips before exporting.")
      }
      return
    }
    if (cur.hasMusicLicenseConflict) {
      _uiState.update {
        it.copy(
          errorMessage =
            cur.musicLicenseDecision.explanation +
              " Remove or mute the music track (0%) to export your video.",
        )
      }
      return
    }

    publishAfterExport = thenPublish
    pauseSyncedMusicPreview()
    _uiState.update {
      it.copy(
        isPreviewPlaying = false,
        exportState = VideoEditorExportState.Exporting(0f),
        errorMessage = null,
      )
    }

    exportJob?.cancel()
    exportJob =
      viewModelScope.launch {
        try {
          val request =
            StudioExportRequest(
              clips = cur.clips,
              effectPresetId = cur.effectPresetId,
              transitionStyle = cur.transitionStyle,
              textOverlay = cur.textOverlay,
              stickerOverlay = cur.stickerOverlay,
              captionOverlay = cur.captionOverlay,
              selectedMusic = cur.selectedMusic,
              audioMix = cur.audioMix,
              templateRecipe = cur.templateRecipe,
            )
          val result =
            videoExporter.exportEditedVideo(context.applicationContext, request) { progress ->
              _uiState.update { state ->
                if (state.exportState is VideoEditorExportState.Exporting) {
                  state.copy(exportState = VideoEditorExportState.Exporting(progress))
                } else {
                  state
                }
              }
            }

          result.fold(
            onSuccess = { file ->
              val uri =
                runCatching { StudioFilePaths.fileProviderUriFor(context, file) }
                  .getOrElse { Uri.fromFile(file) }
              _uiState.update {
                it.copy(
                  exportState = VideoEditorExportState.Exported(file, uri.toString()),
                  isPreviewingExported = true,
                  isPreviewPlaying = true,
                  previewPositionMs = 0L,
                )
              }
              if (publishAfterExport) {
                publishAfterExport = false
                submitExportedToPipeline(context, uri)
              }
            },
            onFailure = { err ->
              publishAfterExport = false
              _uiState.update {
                it.copy(
                  exportState =
                    VideoEditorExportState.Error(
                      err.localizedMessage ?: "Failed to export edited video."
                    ),
                )
              }
            },
          )
        } catch (e: CancellationException) {
          publishAfterExport = false
          _uiState.update { it.copy(exportState = VideoEditorExportState.Idle) }
          throw e
        }
      }
  }

  fun cancelExport() {
    publishAfterExport = false
    exportJob?.cancel()
    exportJob = null
    _uiState.update {
      it.copy(
        exportState = VideoEditorExportState.Idle,
        isPreviewingExported = false,
      )
    }
  }

  fun saveDraft(context: Context) {
    val cur = _uiState.value
    if (cur.isSavingDraft) return
    _uiState.update { it.copy(isSavingDraft = true, draftStatusMessage = null, errorMessage = null) }

    viewModelScope.launch {
      val materialized =
        StudioDraftMediaHelper.materializeDraftMedia(
          context = context,
          draft = cur.toDraft(),
          userId = localStore.scopeUserId,
        )
      val withCover =
        if (materialized.coverFrameUriString.isNullOrBlank() && materialized.clips.isNotEmpty()) {
          val extracted =
            StudioDraftMediaHelper.extractCoverFrame(
              context = context,
              clips = materialized.clips,
              coverTimestampMs = materialized.coverTimestampMs,
              draftId = materialized.id,
              userId = localStore.scopeUserId,
            ).getOrNull()
          if (extracted != null) materialized.copy(coverFrameUriString = extracted.toString()) else materialized
        } else {
          materialized
        }

      localStore.saveDraft(withCover).fold(
        onSuccess = { saved ->
          _uiState.update {
            it.copy(
              isSavingDraft = false,
              clips = saved.clips,
              coverFrameUriString = saved.coverFrameUriString,
              draftStatusMessage = "Draft saved locally to your studio.",
            )
          }
        },
        onFailure = { err ->
          _uiState.update {
            it.copy(
              isSavingDraft = false,
              errorMessage = err.localizedMessage ?: "Could not save draft.",
            )
          }
        },
      )
    }
  }

  fun publishToVynoza(context: Context) {
    val cur = _uiState.value
    if (cur.exportState is VideoEditorExportState.Exporting || createViewModel?.uiState?.value?.isPublishing == true) {
      return
    }
    if (cur.hasMusicLicenseConflict) {
      _uiState.update {
        it.copy(
          errorMessage =
            cur.musicLicenseDecision.explanation +
              " Remove or mute the track before publishing.",
        )
      }
      return
    }
    if (cur.composedCaption.length > CreateStudioDraft.MAX_FIRESTORE_CAPTION_LENGTH) {
      _uiState.update {
        it.copy(errorMessage = "Caption exceeds the 300-character Firestore limit.")
      }
      return
    }

    _uiState.update { it.copy(hasStartedPublishInSession = true) }
    val exported = cur.exportState as? VideoEditorExportState.Exported
    if (exported != null && exported.file.exists() && exported.file.length() > 0L) {
      submitExportedToPipeline(context, Uri.parse(exported.uriString))
    } else {
      exportEditedVideo(context, thenPublish = true)
    }
  }

  fun retryPublish(context: Context) {
    publishToVynoza(context)
  }

  private fun submitExportedToPipeline(context: Context, exportedUri: Uri) {
    val cur = _uiState.value
    val targetCreateVm = createViewModel ?: run {
      _uiState.update {
        it.copy(errorMessage = "Publishing service is not connected.")
      }
      return
    }
    pauseSyncedMusicPreview()
    _uiState.update { it.copy(isPreviewPlaying = false, hasStartedPublishInSession = true, errorMessage = null) }
    targetCreateVm.prepareEditedClipForPublish(
      context = context,
      uri = exportedUri,
      source = if (cur.templateId != null) ClipSource.TEMPLATE_STUDIO else ClipSource.CAMERA_CAPTURE,
      caption = cur.composedCaption,
      visibility = cur.privacy.firestoreValue,
      autoPublish = true,
    )
  }

  fun deleteSavedDraftAfterPublish() {
    val draftId = _uiState.value.draftId
    viewModelScope.launch {
      localStore.deleteDraft(draftId)
    }
  }

  fun dismissMessages() {
    _uiState.update { it.copy(errorMessage = null, draftStatusMessage = null) }
  }

  fun pauseOnLifecycleExit() {
    pauseSyncedMusicPreview()
    _uiState.update { it.copy(isPreviewPlaying = false) }
  }

  override fun onCleared() {
    exportJob?.cancel()
    pauseSyncedMusicPreview()
    super.onCleared()
  }

  private fun VideoEditorUiState.toDraft(): CreateStudioDraft {
    val resolvedTitle =
      title.ifBlank {
        caption.trim().take(36).ifBlank {
          clips.firstOrNull()?.displayName ?: "VYNOZA Draft"
        }
      }
    return CreateStudioDraft(
      id = draftId,
      title = resolvedTitle,
      createdAtMs = createdAtMs,
      clips = clips,
      selectedMusic = selectedMusic,
      audioMix = audioMix.normalized(),
      effectPresetId = effectPresetId,
      transitionStyle = transitionStyle,
      textOverlay = textOverlay,
      stickerOverlay = stickerOverlay,
      captionOverlay = captionOverlay,
      templateId = templateId,
      templateRecipe = templateRecipe,
      coverFrameUriString = coverFrameUriString,
      coverTimestampMs = coverTimestampMs,
      caption = caption,
      hashtags = hashtags,
      mentions = mentions,
      locationLabel = locationLabel,
      includeLocationInCaption = includeLocationInCaption,
      attachedLinkUrl = attachedLinkUrl,
      includeLinkInCaption = includeLinkInCaption,
      shareAfterPublish = shareAfterPublish,
      privacy = privacy,
    )
  }
}
