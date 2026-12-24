package com.vynoza.app.ui.studio

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.EditorTextAlignment
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.MusicTrimSelection
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.data.music.AudiusMusicRepository
import com.vynoza.app.data.music.CompositeMusicRepository
import com.vynoza.app.data.music.ExoStudioAudioPreviewController
import com.vynoza.app.data.music.MediaExtractorWaveformSampler
import com.vynoza.app.data.music.VynozaMusicRepository
import com.vynoza.app.data.music.VynozaMusicSource
import com.vynoza.app.data.studio.StudioStoreProvider
import com.vynoza.app.data.studio.StudioVideoExporter
import com.vynoza.app.ui.create.CreateViewModel
import com.vynoza.app.ui.create.PublishPostState
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer
import com.vynoza.app.ui.theme.VynozaWarning

@Composable
fun VideoEditorRoute(
  initialDraft: CreateStudioDraft,
  createViewModel: CreateViewModel,
  onBack: () -> Unit,
  onNavigateToHome: () -> Unit,
  onViewPublishedPost: (String) -> Unit = { _ -> onNavigateToHome() },
  userId: String? = null,
  vynozaMusicSource: VynozaMusicSource? = null,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val localStore = remember(context, userId) { StudioStoreProvider.get(context, userId) }
  val audioPreviewController = remember(context) { ExoStudioAudioPreviewController(context) }
  val videoExporter = remember { StudioVideoExporter() }

  val resolvedVynozaMusic =
    remember(context, vynozaMusicSource) {
      vynozaMusicSource ?: VynozaMusicRepository(context)
    }

  val editorViewModel =
    remember(initialDraft.id, createViewModel, resolvedVynozaMusic) {
      VideoEditorViewModel(
        localStore = localStore,
        videoExporter = videoExporter,
        audioPreviewController = audioPreviewController,
        createViewModel = createViewModel,
        initialDraft = initialDraft,
        vynozaMusicSource = resolvedVynozaMusic,
      )
    }

  val musicViewModel =
    remember(context, audioPreviewController, resolvedVynozaMusic) {
      MusicStudioViewModel(
        musicRepository = CompositeMusicRepository(AudiusMusicRepository(), resolvedVynozaMusic),
        localStore = localStore,
        previewController = audioPreviewController,
        waveformExtractor = MediaExtractorWaveformSampler(),
      )
    }

  DisposableEffect(audioPreviewController) {
    onDispose { audioPreviewController.release() }
  }

  val createState by createViewModel.uiState.collectAsStateWithLifecycle()
  val editorUiState by editorViewModel.uiState.collectAsStateWithLifecycle()
  var draftDeletedForVideoId by rememberSaveable(initialDraft.id) { mutableStateOf<String?>(null) }
  var autoSharedForVideoId by rememberSaveable(initialDraft.id) { mutableStateOf<String?>(null) }

  LaunchedEffect(initialDraft.id) {
    if (!createState.isPublishing && createState.publishState !is PublishPostState.Idle) {
      createViewModel.clearSelection()
    }
  }

  LaunchedEffect(createState.publishState, editorUiState.hasStartedPublishInSession) {
    val state = createState.publishState
    if (editorUiState.hasStartedPublishInSession && state is PublishPostState.Success) {
      if (draftDeletedForVideoId != state.videoId) {
        draftDeletedForVideoId = state.videoId
        editorViewModel.deleteSavedDraftAfterPublish()
      }
      if (editorUiState.shareAfterPublish && autoSharedForVideoId != state.videoId) {
        autoSharedForVideoId = state.videoId
        launchDraftShareChooser(context, editorUiState.composedCaption, state.videoId)
      }
    }
  }

  val sessionPublishState =
    if (editorUiState.hasStartedPublishInSession || createState.isPublishing) {
      createState.publishState
    } else {
      PublishPostState.Idle
    }

  VideoEditorScreen(
    viewModel = editorViewModel,
    publishState = sessionPublishState,
    onBack = onBack,
    onNavigateToHome = onNavigateToHome,
    onViewPublishedPost = onViewPublishedPost,
    onRetryPublish = { editorViewModel.retryPublish(context) },
    onDismissPublishError = { createViewModel.dismissPublishError() },
    musicStudioContent = { onCloseSheet, onSelected ->
      MusicStudioScreen(
        viewModel = musicViewModel,
        onBack = onCloseSheet,
        onSoundSelected = onSelected,
      )
    },
    modifier = modifier,
  )
}

@Composable
fun VideoEditorScreen(
  viewModel: VideoEditorViewModel,
  publishState: PublishPostState,
  onBack: () -> Unit,
  onNavigateToHome: () -> Unit,
  onViewPublishedPost: (String) -> Unit = { _ -> onNavigateToHome() },
  onRetryPublish: () -> Unit = {},
  onDismissPublishError: () -> Unit = {},
  musicStudioContent: @Composable (onBack: () -> Unit, onSelected: (MusicTrimSelection) -> Unit) -> Unit = { _, _ -> },
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val isPublishing = publishState is PublishPostState.Uploading || publishState is PublishPostState.SavingPost
  val isExporting = uiState.exportState is VideoEditorExportState.Exporting
  val isBusy = isPublishing || isExporting

  val galleryPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 8),
    ) { uris ->
      viewModel.addGalleryMedia(context, uris)
    }

  LaunchedEffect(Unit) {
    viewModel.validateExistingMedia(context)
  }

  DisposableEffect(lifecycleOwner) {
    val observer =
      LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE) {
          viewModel.pauseOnLifecycleExit()
        }
      }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  BackHandler {
    when {
      uiState.isMusicSheetOpen -> viewModel.closeMusicStudio()
      isExporting -> viewModel.cancelExport()
      uiState.isEditCoverSheetOpen -> viewModel.setEditCoverSheetOpen(false)
      publishState is PublishPostState.Error -> onDismissPublishError()
      uiState.activeTool != VideoEditorTool.NONE && uiState.activeTab == VideoEditorTab.EDIT_AND_AUDIO -> {
        viewModel.selectTool(VideoEditorTool.NONE)
      }
      uiState.activeTab == VideoEditorTab.COVER_AND_PUBLISH && !isPublishing -> {
        viewModel.selectTab(VideoEditorTab.EDIT_AND_AUDIO)
      }
      !isPublishing -> onBack()
    }
  }

  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(
          Brush.verticalGradient(
            colors = listOf(Color(0xFF140B24), VynozaObsidian, VynozaObsidian),
          ),
        )
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("video_editor_screen"),
  ) {
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .widthIn(max = 720.dp)
          .align(Alignment.Center),
    ) {
      if (uiState.activeTab == VideoEditorTab.COVER_AND_PUBLISH) {
        CompactEditorModeTabs(
          activeTab = uiState.activeTab,
          onSelectTab = viewModel::selectTab,
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
        )
        CoverAndPublishScreen(
          uiState = uiState,
          isBusy = isBusy,
          onBackToEditor = { viewModel.selectTab(VideoEditorTab.EDIT_AND_AUDIO) },
          onOpenEditCover = { viewModel.setEditCoverSheetOpen(true) },
          onCloseEditCover = { viewModel.setEditCoverSheetOpen(false) },
          onUpdateCoverTimestamp = viewModel::updateCoverTimestamp,
          onCaptureCover = { viewModel.captureCoverFrame(context) },
          onUpdateCaption = viewModel::updateCaption,
          onAddHashtag = viewModel::addHashtag,
          onRemoveHashtag = viewModel::removeHashtag,
          onAddMention = viewModel::addMention,
          onRemoveMention = viewModel::removeMention,
          onUpdateLocation = viewModel::updateLocation,
          onToggleIncludeLocation = viewModel::setIncludeLocationInCaption,
          onUpdateLink = viewModel::updateAttachedLink,
          onToggleIncludeLink = viewModel::setIncludeLinkInCaption,
          onToggleShareAfterPublish = viewModel::setShareAfterPublish,
          onSelectPrivacy = viewModel::selectPrivacy,
          onToggleMuteOriginal = {
            val next = if (uiState.audioMix.originalAudioVolume > 0.01f) 0f else 1f
            viewModel.updateOriginalAudioVolume(next)
          },
          onExportMp4 = { viewModel.exportEditedVideo(context, thenPublish = false) },
          onSaveDraft = { viewModel.saveDraft(context) },
          onPublishPost = { viewModel.publishToVynoza(context) },
          modifier = Modifier.weight(1f),
        )
      } else {
        // Redesigned Dark Premium Edit & Audio Workspace
        Column(
          modifier =
            Modifier
              .fillMaxSize()
              .padding(horizontal = 12.dp, vertical = 4.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          // Top Bar: Back | Add Sound pill | Save Draft
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            IconButton(
              onClick = { if (!isBusy) onBack() },
              enabled = !isBusy,
              modifier = Modifier.size(48.dp).testTag("editor_back_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.video_editor_back),
                tint = Color.White,
              )
            }

            Surface(
              onClick = { if (!isBusy) viewModel.openMusicStudio() },
              shape = RoundedCornerShape(999.dp),
              color = VynozaVioletContainer.copy(alpha = 0.85f),
              border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f)),
              modifier =
                Modifier
                  .heightIn(min = 48.dp)
                  .widthIn(max = 220.dp)
                  .padding(vertical = 4.dp)
                  .testTag("editor_top_add_sound_button"),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.MusicNote,
                  contentDescription = null,
                  tint = VynozaLavenderSoft,
                  modifier = Modifier.size(16.dp),
                )
                Text(
                  text = uiState.selectedMusic?.track?.title ?: stringResource(R.string.video_editor_add_music),
                  style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                  color = Color.White,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }

            TextButton(
              onClick = { viewModel.saveDraft(context) },
              enabled = !isBusy && !uiState.isSavingDraft && uiState.clips.isNotEmpty(),
              modifier = Modifier.heightIn(min = 48.dp).testTag("editor_save_draft_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.BookmarkBorder,
                contentDescription = null,
                tint = VynozaLavenderSoft,
                modifier = Modifier.size(16.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = stringResource(R.string.video_editor_save_draft),
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
              )
            }
          }

          CompactEditorModeTabs(
            activeTab = uiState.activeTab,
            onSelectTab = viewModel::selectTab,
          )

          // Missing Media Warning Banner
          if (uiState.missingClipIds.isNotEmpty()) {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = VynozaWarning.copy(alpha = 0.16f),
              border = BorderStroke(1.dp, VynozaWarning.copy(alpha = 0.6f)),
              modifier = Modifier.fillMaxWidth().testTag("editor_missing_media_banner"),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = VynozaWarning)
                Text(
                  text = "${uiState.missingClipIds.size} draft media file(s) missing.",
                  style = MaterialTheme.typography.bodySmall,
                  color = Color.White,
                  modifier = Modifier.weight(1f),
                )
                TextButton(
                  onClick = viewModel::removeMissingClips,
                  modifier = Modifier.heightIn(min = 48.dp).testTag("editor_remove_missing_button"),
                ) {
                  Text("Remove", color = VynozaLavenderSoft)
                }
              }
            }
          }

          // Large Vertical Preview Stage + Right-Side Vertical Tool Rail
          val effectiveTool =
            when {
              uiState.hasMusicLicenseConflict && uiState.activeTool == VideoEditorTool.NONE -> VideoEditorTool.VOICE
              else -> uiState.activeTool
            }

          Box(
            modifier =
              Modifier
                .weight(1f)
                .fillMaxWidth(),
          ) {
            VideoEditorViewport(
              uiState = uiState,
              onTogglePlayPause = viewModel::togglePreviewPlayPause,
              onToggleExportedPreview = viewModel::setPreviewingExported,
              onPreviewProgressTick = viewModel::onPreviewProgressTick,
              onToggleTemplateSequencePreview = viewModel::setPreviewingTemplateSequence,
              fillViewport = true,
              modifier = Modifier.fillMaxSize(),
            )

            VideoEditorVerticalToolRail(
              uiState = uiState,
              onSelectTool = viewModel::toggleTool,
              modifier =
                Modifier
                  .align(Alignment.CenterEnd)
                  .padding(
                    end = 6.dp,
                    top = if (effectiveTool == VideoEditorTool.NONE) 36.dp else 4.dp,
                    bottom = if (effectiveTool == VideoEditorTool.NONE) 72.dp else 8.dp,
                  )
                  .verticalScroll(rememberScrollState()),
            )
          }

          AnimatedVisibility(visible = effectiveTool != VideoEditorTool.NONE) {
            Column(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(max = 220.dp)
                  .verticalScroll(rememberScrollState())
                  .testTag("editor_tool_drawer"),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().height(48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = effectiveTool.label,
                  style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                  color = VynozaLavenderSoft,
                  modifier = Modifier.padding(start = 4.dp),
                )
                if (!uiState.hasMusicLicenseConflict) {
                  IconButton(
                    onClick = { viewModel.selectTool(VideoEditorTool.NONE) },
                    modifier = Modifier.size(48.dp).testTag("editor_close_tool_drawer_button"),
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.Close,
                      contentDescription = stringResource(R.string.dismiss),
                      tint = VynozaTextSecondary,
                    )
                  }
                }
              }

              when (effectiveTool) {
                VideoEditorTool.TIMELINE -> {
                  EditorTimelinePanel(
                    uiState = uiState,
                    onSelectClip = viewModel::selectClip,
                    onAddGalleryMedia = {
                      galleryPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                      )
                    },
                    onRemoveClip = viewModel::removeClip,
                    onMoveClipLeft = viewModel::moveClipLeft,
                    onMoveClipRight = viewModel::moveClipRight,
                    onUpdateClipTrim = viewModel::updateClipTrim,
                  )
                }

                VideoEditorTool.TEXT -> {
                  EditorTextOverlayPanel(
                    uiState = uiState,
                    onUpdateText = viewModel::updateTextOverlayText,
                    onUpdatePosition = viewModel::updateTextOverlayPosition,
                    onUpdateColor = viewModel::updateTextOverlayColor,
                    onUpdateScale = viewModel::updateTextOverlayScale,
                  )
                }

                VideoEditorTool.STICKERS -> {
                  VideoEditorStickerPanel(
                    uiState = uiState,
                    onSelectSticker = viewModel::selectSticker,
                    onClearSticker = viewModel::clearSticker,
                    onUpdatePosition = viewModel::updateStickerPosition,
                    onUpdateScale = viewModel::updateStickerScale,
                  )
                }

                VideoEditorTool.EFFECTS -> {
                  EditorEffectsPanel(
                    uiState = uiState,
                    onSelectEffect = viewModel::selectEffectPreset,
                    onRandomEffect = { viewModel.applyRandomEffect() },
                  )
                }

                VideoEditorTool.FILTERS -> {
                  EditorEffectsPanel(
                    uiState = uiState,
                    onSelectEffect = viewModel::selectEffectPreset,
                    onRandomEffect = { viewModel.applyRandomEffect() },
                  )
                  EditorTransitionsPanel(
                    uiState = uiState,
                    onSelectTransition = viewModel::selectTransition,
                  )
                }

                VideoEditorTool.VOICE -> {
                  VideoEditorAudioMixSection(
                    uiState = uiState,
                    onOpenMusicPicker = viewModel::openMusicStudio,
                    onRemoveMusic = viewModel::removeSelectedMusic,
                    onSelectSuggestedTrack = viewModel::applySuggestedTrack,
                    onOriginalVolumeChange = viewModel::updateOriginalAudioVolume,
                    onMusicVolumeChange = viewModel::updateMusicVolume,
                    onSyncOffsetChange = viewModel::updateMusicSyncOffset,
                  )
                }

                VideoEditorTool.CAPTIONS -> {
                  VideoEditorCaptionOverlayPanel(
                    uiState = uiState,
                    onUpdateText = viewModel::updateCaptionOverlayText,
                    onUpdateStyle = viewModel::updateCaptionOverlayStyle,
                  )
                }

                VideoEditorTool.NONE -> Unit
              }
            }
          }

          // Compact Export / Draft Status Strip
          when (val exportState = uiState.exportState) {
            is VideoEditorExportState.Exported -> {
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = VynozaSuccess.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, VynozaSuccess.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth().testTag("editor_export_ready_card"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = VynozaSuccess, modifier = Modifier.size(18.dp))
                  Text(
                    text = "MP4 ready (${exportState.file.length() / 1024} KB).",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White,
                  )
                }
              }
            }

            is VideoEditorExportState.Error -> {
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth().testTag("editor_export_error_card"),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                  Text(
                    text = exportState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                  )
                }
              }
            }

            else -> Unit
          }

          val notice = uiState.errorMessage ?: uiState.draftStatusMessage
          if (!notice.isNullOrBlank()) {
            val isErr = uiState.errorMessage != null
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = if (isErr) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f) else VynozaVioletContainer,
              modifier = Modifier.fillMaxWidth().testTag("editor_status_banner"),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = notice,
                  style = MaterialTheme.typography.bodySmall,
                  color = Color.White,
                  modifier = Modifier.weight(1f),
                )
                TextButton(
                  onClick = viewModel::dismissMessages,
                  modifier = Modifier.heightIn(min = 48.dp),
                ) {
                  Text(stringResource(R.string.dismiss))
                }
              }
            }
          }

          // Fixed Accessible Bottom Bar: Clips | Export MP4 | Next
          Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            OutlinedButton(
              onClick = { viewModel.toggleTool(VideoEditorTool.TIMELINE) },
              enabled = !isBusy,
              shape = RoundedCornerShape(14.dp),
              border =
                BorderStroke(
                  1.dp,
                  if (uiState.activeTool == VideoEditorTool.TIMELINE) VynozaLavenderSoft else VynozaBorderSubtle,
                ),
              contentPadding = PaddingValues(horizontal = 12.dp),
              modifier = Modifier.height(48.dp).testTag("editor_tool_clips_button"),
            ) {
              Icon(Icons.Rounded.ContentCut, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color.White)
              Spacer(modifier = Modifier.width(6.dp))
              Text("Clips", color = Color.White, maxLines = 1)
            }

            OutlinedButton(
              onClick = { viewModel.exportEditedVideo(context, thenPublish = false) },
              enabled = !isBusy && uiState.clips.isNotEmpty() && !uiState.hasMusicLicenseConflict,
              shape = RoundedCornerShape(14.dp),
              border = BorderStroke(1.dp, VynozaPurplePrimary),
              contentPadding = PaddingValues(horizontal = 10.dp),
              modifier = Modifier.weight(1f).height(48.dp).testTag("editor_export_button"),
            ) {
              Icon(Icons.Rounded.MovieCreation, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.video_editor_export_mix), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            Button(
              onClick = { viewModel.selectTab(VideoEditorTab.COVER_AND_PUBLISH) },
              enabled = !isBusy && uiState.clips.isNotEmpty(),
              shape = RoundedCornerShape(14.dp),
              colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary, contentColor = Color.White),
              contentPadding = PaddingValues(horizontal = 14.dp),
              modifier = Modifier.weight(1f).height(48.dp).testTag("editor_next_to_publish_button"),
            ) {
              Text(stringResource(R.string.editor_next_to_publish), fontWeight = FontWeight.SemiBold, maxLines = 1)
              Spacer(modifier = Modifier.width(4.dp))
              Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
            }
          }
        }
      }
    }

    // Real-time Export / Cloudinary Upload / Firestore Confirm / Success / Error Overlay
    PublishingStatusOverlay(
      exportState = uiState.exportState,
      publishState = publishState,
      composedCaption = uiState.composedCaption,
      onCancelExport = viewModel::cancelExport,
      onRetryPublish = onRetryPublish,
      onSaveDraft = { viewModel.saveDraft(context) },
      onDismissError = onDismissPublishError,
      onViewPost = onViewPublishedPost,
      onGoToHome = onNavigateToHome,
    )

    // Music Studio Picker Overlay
    if (uiState.isMusicSheetOpen) {
      Box(modifier = Modifier.fillMaxSize().testTag("editor_music_overlay")) {
        musicStudioContent(
          viewModel::closeMusicStudio,
          viewModel::onMusicSelected,
        )
      }
    }
  }
}

@Composable
private fun CompactEditorModeTabs(
  activeTab: VideoEditorTab,
  onSelectTab: (VideoEditorTab) -> Unit,
  modifier: Modifier = Modifier,
) {
  TabRow(
    selectedTabIndex = activeTab.ordinal,
    containerColor = VynozaSurfaceDeep.copy(alpha = 0.85f),
    contentColor = VynozaLavenderSoft,
    indicator = { tabPositions ->
      TabRowDefaults.SecondaryIndicator(
        modifier = Modifier.tabIndicatorOffset(tabPositions[activeTab.ordinal]),
        color = VynozaPurplePrimary,
      )
    },
    modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).testTag("editor_tab_row"),
  ) {
    VideoEditorTab.entries.forEach { tab ->
      Tab(
        selected = activeTab == tab,
        onClick = { onSelectTab(tab) },
        text = { Text(tab.label, fontWeight = FontWeight.SemiBold, maxLines = 1) },
        modifier = Modifier.heightIn(min = 48.dp).testTag("editor_tab_${tab.name.lowercase()}"),
      )
    }
  }
}

@Composable
private fun EditorTimelinePanel(
  uiState: VideoEditorUiState,
  onSelectClip: (Int) -> Unit,
  onAddGalleryMedia: () -> Unit,
  onRemoveClip: (String) -> Unit,
  onMoveClipLeft: (Int) -> Unit,
  onMoveClipRight: (Int) -> Unit,
  onUpdateClipTrim: (String, Long, Long) -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = "Timeline (${uiState.clips.size} • ${formatEditorMs(uiState.totalDurationMs)})",
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = Color.White,
        )
        OutlinedButton(
          onClick = onAddGalleryMedia,
          enabled = !uiState.isAddingMedia,
          contentPadding = PaddingValues(horizontal = 10.dp),
          modifier = Modifier.heightIn(min = 48.dp).testTag("editor_add_media_button"),
        ) {
          Text("Add Clip", style = MaterialTheme.typography.labelMedium)
        }
      }

      LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().testTag("editor_clip_strip"),
      ) {
        items(uiState.clips.size) { idx ->
          val clip = uiState.clips[idx]
          val selected = idx == uiState.selectedClipIndex
          val isMissing = clip.id in uiState.missingClipIds
          Surface(
            onClick = { onSelectClip(idx) },
            shape = RoundedCornerShape(12.dp),
            color =
              when {
                isMissing -> MaterialTheme.colorScheme.errorContainer
                selected -> VynozaVioletContainer
                else -> VynozaSurfaceDeep
              },
            border = BorderStroke(1.dp, if (selected) VynozaPurplePrimary else VynozaBorderSubtle),
            modifier = Modifier.heightIn(min = 48.dp).testTag("editor_clip_chip_$idx"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Text(
                text = "${idx + 1}. ${clip.displayName.take(10)} (${formatEditorMs(clip.effectiveDurationMs)})",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
              )
              if (uiState.clips.size > 1 || isMissing) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = "Remove ${clip.displayName}",
                  tint = VynozaTextSecondary,
                  modifier = Modifier.size(18.dp).clickable { onRemoveClip(clip.id) },
                )
              }
            }
          }
        }
      }

      val active = uiState.selectedClip
      if (active != null && active.kind == com.vynoza.app.core.studio.EditorMediaKind.PHOTO) {
        Text(
          text = "Photo duration: ${formatEditorMs(active.effectiveDurationMs)}",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaLavenderSoft,
        )
        Slider(
          value = active.effectiveDurationMs.toFloat().coerceIn(1_000f, 15_000f),
          onValueChange = { dur -> onUpdateClipTrim(active.id, 0L, dur.toLong()) },
          valueRange = 1_000f..15_000f,
          modifier = Modifier.fillMaxWidth().testTag("editor_photo_duration_slider"),
        )
      }

      if (uiState.clips.size > 1) {
        val idx = uiState.selectedClipIndex
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = { onMoveClipLeft(idx) },
            enabled = idx > 0,
            modifier = Modifier.weight(1f).height(48.dp).testTag("editor_move_clip_left"),
          ) {
            Text("Earlier")
          }
          OutlinedButton(
            onClick = { onMoveClipRight(idx) },
            enabled = idx < uiState.clips.lastIndex,
            modifier = Modifier.weight(1f).height(48.dp).testTag("editor_move_clip_right"),
          ) {
            Text("Later")
          }
        }
      }
    }
  }
}

@Composable
private fun EditorEffectsPanel(
  uiState: VideoEditorUiState,
  onSelectEffect: (String) -> Unit,
  onRandomEffect: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(18.dp))
          Text(
            text = "Effects & Color",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          if (uiState.effectPresetId != StudioEffectCatalog.EFFECT_NONE_ID) {
            TextButton(
              onClick = { onSelectEffect(StudioEffectCatalog.EFFECT_NONE_ID) },
              modifier = Modifier.heightIn(min = 48.dp).testTag("editor_reset_effect_button"),
            ) {
              Text("Reset", color = VynozaTextSecondary)
            }
          }
          OutlinedButton(
            onClick = onRandomEffect,
            contentPadding = PaddingValues(horizontal = 10.dp),
            border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f)),
            modifier = Modifier.heightIn(min = 48.dp).testTag("editor_random_filter_button"),
          ) {
            Icon(Icons.Rounded.Casino, contentDescription = null, modifier = Modifier.size(16.dp), tint = VynozaLavenderSoft)
            Spacer(modifier = Modifier.width(4.dp))
            Text("Random", color = VynozaLavenderSoft)
          }
        }
      }
      LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(StudioEffectCatalog.presets, key = { it.id }) { preset ->
          val selected = preset.id == uiState.effectPresetId
          val accent = Color(preset.accentColorArgb)
          Surface(
            onClick = { onSelectEffect(preset.id) },
            shape = RoundedCornerShape(12.dp),
            color = if (selected) VynozaVioletContainer else VynozaSurfaceDeep,
            border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) VynozaPurplePrimary else VynozaBorderSubtle),
            modifier = Modifier.width(78.dp).testTag("editor_effect_${preset.id}"),
          ) {
            Column(
              modifier = Modifier.padding(6.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Box(
                modifier =
                  Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Brush.linearGradient(colors = listOf(accent, accent.copy(alpha = 0.35f), VynozaObsidian))),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  text = preset.badge.take(4),
                  style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                  color = Color.White,
                  maxLines = 1,
                )
              }
              Text(
                text = preset.name,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) VynozaLavenderSoft else VynozaTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun EditorTransitionsPanel(
  uiState: VideoEditorUiState,
  onSelectTransition: (EditorTransitionStyle) -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(
        text = "Clip Transitions",
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = Color.White,
      )
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        EditorTransitionStyle.entries.forEach { style ->
          FilterChip(
            selected = uiState.transitionStyle == style,
            onClick = { onSelectTransition(style) },
            label = { Text(style.label) },
            colors =
              FilterChipDefaults.filterChipColors(
                selectedContainerColor = VynozaVioletContainer,
                selectedLabelColor = VynozaLavenderSoft,
                containerColor = VynozaSurfaceDeep,
                labelColor = VynozaTextSecondary,
              ),
            modifier = Modifier.testTag("editor_transition_${style.wireValue}"),
          )
        }
      }
    }
  }
}

@Composable
private fun EditorTextOverlayPanel(
  uiState: VideoEditorUiState,
  onUpdateText: (String) -> Unit,
  onUpdatePosition: (EditorTextAlignment) -> Unit,
  onUpdateColor: (Long) -> Unit,
  onUpdateScale: (Float) -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Rounded.TextFields, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(18.dp))
        Text(
          text = "Text Overlay",
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = Color.White,
        )
      }
      OutlinedTextField(
        value = uiState.textOverlay.text,
        onValueChange = onUpdateText,
        placeholder = { Text("Add on-screen text...", color = VynozaTextMuted) },
        maxLines = 2,
        shape = RoundedCornerShape(12.dp),
        colors =
          OutlinedTextFieldDefaults.colors(
            focusedContainerColor = VynozaSurfaceDeep,
            unfocusedContainerColor = VynozaSurfaceDeep,
            focusedBorderColor = VynozaPurplePrimary,
            unfocusedBorderColor = VynozaBorderSubtle,
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
          ),
        modifier = Modifier.fillMaxWidth().testTag("editor_text_overlay_input"),
      )
      if (uiState.textOverlay.isVisible) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          EditorTextAlignment.entries.forEach { pos ->
            FilterChip(
              selected = uiState.textOverlay.position == pos,
              onClick = { onUpdatePosition(pos) },
              label = { Text(pos.label) },
              modifier = Modifier.testTag("editor_text_pos_${pos.wireValue}"),
            )
          }
        }
        val palette = listOf(0xFFFFFFFFL, 0xFFE9D5FFL, 0xFFFDE047L, 0xFF38BDF8L, 0xFFFB7185L)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
          palette.forEach { argb ->
            Box(
              modifier =
                Modifier
                  .size(48.dp)
                  .clickable { onUpdateColor(argb) }
                  .testTag("editor_text_color_${argb.toString(16)}"),
              contentAlignment = Alignment.Center,
            ) {
              Box(
                modifier = Modifier.size(30.dp).clip(CircleShape).background(Color(argb)),
                contentAlignment = Alignment.Center,
              ) {
                if (uiState.textOverlay.colorArgb == argb) {
                  Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(VynozaObsidian))
                }
              }
            }
          }
        }
        Slider(
          value = uiState.textOverlay.fontScale,
          onValueChange = onUpdateScale,
          valueRange = 0.7f..1.6f,
          modifier = Modifier.fillMaxWidth().testTag("editor_text_scale_slider"),
        )
      }
    }
  }
}
