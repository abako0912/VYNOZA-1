package com.vynoza.app.ui.studio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import com.vynoza.app.R
import com.vynoza.app.core.studio.CameraCaptureOutput
import com.vynoza.app.core.studio.CameraFlashMode
import com.vynoza.app.core.studio.CameraTimerOption
import com.vynoza.app.core.studio.CaptureMode
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.RecordingDurationOption
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.data.music.AudiusMusicRepository
import com.vynoza.app.data.music.CompositeMusicRepository
import com.vynoza.app.data.music.ExoStudioAudioPreviewController
import com.vynoza.app.data.music.MediaExtractorWaveformSampler
import com.vynoza.app.data.music.StudioAudioPreviewController
import com.vynoza.app.data.music.VynozaMusicRepository
import com.vynoza.app.data.music.VynozaMusicSource
import com.vynoza.app.data.studio.CameraXStudioController
import com.vynoza.app.data.studio.StudioCameraController
import com.vynoza.app.data.studio.StudioMediaProcessor
import com.vynoza.app.data.studio.StudioStoreProvider
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaErrorContainer
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer

@Composable
fun CameraStudioRoute(
  onClose: () -> Unit,
  onCaptureCompleted: (CameraCaptureOutput) -> Unit,
  onOpenDraft: (CreateStudioDraft) -> Unit = {},
  onOpenCreateHub: () -> Unit = {},
  userId: String? = null,
  vynozaMusicSource: VynozaMusicSource? = null,
  initialCaptureMode: CaptureMode = CaptureMode.VIDEO,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val localStore = remember(context, userId) { StudioStoreProvider.get(context, userId) }
  val savedDrafts by localStore.observeDrafts().collectAsStateWithLifecycle(initialValue = emptyList())
  val scope = rememberCoroutineScope()
  val soundPreviewController = remember(context) { ExoStudioAudioPreviewController(context) }
  val cameraController = remember { CameraXStudioController() }
  val cameraViewModel = remember(cameraController, soundPreviewController) {
    CameraStudioViewModel(
      cameraController = cameraController,
      soundPreviewController = soundPreviewController,
    )
  }
  LaunchedEffect(initialCaptureMode, cameraViewModel) {
    cameraViewModel.selectCaptureMode(initialCaptureMode)
  }
  val resolvedVynozaMusic = remember(context, vynozaMusicSource) {
    vynozaMusicSource ?: VynozaMusicRepository(context)
  }
  val musicViewModel = remember(context, soundPreviewController, resolvedVynozaMusic) {
    MusicStudioViewModel(
      musicRepository = CompositeMusicRepository(AudiusMusicRepository(), resolvedVynozaMusic),
      localStore = localStore,
      previewController = soundPreviewController,
      waveformExtractor = MediaExtractorWaveformSampler(),
    )
  }

  DisposableEffect(soundPreviewController) {
    onDispose {
      soundPreviewController.release()
    }
  }

  CameraStudioScreen(
    viewModel = cameraViewModel,
    onClose = onClose,
    onCaptureCompleted = onCaptureCompleted,
    savedDrafts = savedDrafts,
    onOpenDraft = onOpenDraft,
    onOpenCreateHub = onOpenCreateHub,
    onDeleteDraft = { draftId -> scope.launch { localStore.deleteDraft(draftId) } },
    musicStudioContent = { onBack, onSelected ->
      MusicStudioScreen(
        viewModel = musicViewModel,
        onBack = onBack,
        onSoundSelected = onSelected,
      )
    },
    modifier = modifier,
  )
}

@Composable
fun CameraStudioScreen(
  viewModel: CameraStudioViewModel,
  onClose: () -> Unit,
  onCaptureCompleted: (CameraCaptureOutput) -> Unit,
  musicStudioContent: @Composable (onBack: () -> Unit, onSelected: (com.vynoza.app.core.studio.MusicTrimSelection) -> Unit) -> Unit = { _, _ -> },
  savedDrafts: List<CreateStudioDraft> = emptyList(),
  onOpenDraft: (CreateStudioDraft) -> Unit = {},
  onOpenCreateHub: () -> Unit = {},
  onDeleteDraft: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var isDraftsSheetOpen by remember { mutableStateOf(false) }

  val permissionLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
      val cam = grants[Manifest.permission.CAMERA] == true || hasPermission(context, Manifest.permission.CAMERA)
      val mic = grants[Manifest.permission.RECORD_AUDIO] == true || hasPermission(context, Manifest.permission.RECORD_AUDIO)
      viewModel.syncPermissions(cameraGranted = cam, micGranted = mic, requested = true)
    }

  val galleryPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
    ) { uris ->
      viewModel.onGalleryMediaSelected(context, uris)
    }

  val previewView = remember(context) {
    PreviewView(context).apply {
      implementationMode = PreviewView.ImplementationMode.COMPATIBLE
      scaleType = PreviewView.ScaleType.FILL_CENTER
    }
  }

  LaunchedEffect(Unit) {
    val cam = hasPermission(context, Manifest.permission.CAMERA)
    val mic = hasPermission(context, Manifest.permission.RECORD_AUDIO)
    viewModel.syncPermissions(cameraGranted = cam, micGranted = mic, requested = false)
    if (!cam) {
      permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_PAUSE -> viewModel.onAppLifecyclePause()
        Lifecycle.Event.ON_RESUME -> {
          val cam = hasPermission(context, Manifest.permission.CAMERA)
          val mic = hasPermission(context, Manifest.permission.RECORD_AUDIO)
          viewModel.syncPermissions(cameraGranted = cam, micGranted = mic, requested = false)
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  LaunchedEffect(
    uiState.hasCameraPermission,
    uiState.captureMode,
    uiState.lensFacing,
    uiState.layoutOption,
  ) {
    if (uiState.hasCameraPermission || uiState.captureMode == CaptureMode.TEXT) {
      viewModel.bindPreview(context, lifecycleOwner, previewView)
    }
  }

  LaunchedEffect(uiState.selectedEffect.id, previewView) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val cm = StudioMediaProcessor.colorMatrixForEffect(uiState.selectedEffect.id)
      val renderEffect = cm?.let { RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(it)) }
      previewView.setRenderEffect(renderEffect)
    }
  }

  BackHandler {
    when {
      uiState.isMusicSheetOpen -> viewModel.closeMusicStudio()
      isDraftsSheetOpen -> isDraftsSheetOpen = false
      uiState.isEffectsGalleryOpen -> viewModel.closeEffectsGallery()
      uiState.reviewOutput != null -> viewModel.retakeCapture()
      uiState.countdownRemainingSec != null -> viewModel.cancelCountdown()
      uiState.isRecording -> viewModel.stopRecording()
      else -> onClose()
    }
  }

  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(Color.Black)
        .testTag("camera_studio_screen"),
  ) {
    // Full-screen Vertical Viewport Canvas
    Box(
      modifier = Modifier.fillMaxSize(),
      contentAlignment = Alignment.Center,
    ) {
      if (uiState.captureMode == CaptureMode.TEXT) {
        TextCaptureCanvas(
          textContent = uiState.textContent,
          background = uiState.textBackground,
          alignment = uiState.textAlignment,
          fontScale = uiState.textFontScale,
          onTextChange = viewModel::updateTextContent,
          onSelectBackground = viewModel::selectTextBackground,
          onCycleAlignment = viewModel::cycleTextAlignment,
          onFontScaleChange = viewModel::updateTextFontScale,
          onCreateTextCard = { viewModel.submitTextStory(context) },
          modifier = Modifier.fillMaxSize(),
        )
      } else if (uiState.hasCameraPermission) {
        val isFullBleedLayout =
          uiState.layoutOption == com.vynoza.app.core.studio.CameraLayoutOption.PORTRAIT_9_16 ||
            uiState.layoutOption == com.vynoza.app.core.studio.CameraLayoutOption.GRID_9_16 ||
            uiState.layoutOption == com.vynoza.app.core.studio.CameraLayoutOption.SPLIT_DUAL
        val viewportModifier =
          if (isFullBleedLayout) {
            Modifier.fillMaxSize()
          } else {
            Modifier
              .widthIn(max = 620.dp)
              .aspectRatio(uiState.layoutOption.aspectRatio, matchHeightConstraintsFirst = true)
              .clip(RoundedCornerShape(18.dp))
          }
        Box(
          modifier =
            viewportModifier
              .background(Color.Black)
              .testTag("camera_preview_viewport"),
        ) {
          AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize(),
          )

          // Visual atmospheric overlay for non-trivial effects across all Android API levels
          if (uiState.selectedEffect.id != StudioEffectCatalog.EFFECT_NONE_ID) {
            Box(
              modifier =
                Modifier
                  .fillMaxSize()
                  .background(Color(uiState.selectedEffect.accentColorArgb).copy(alpha = 0.08f))
                  .testTag("camera_active_effect_overlay"),
            )
          }

          CameraGridAndSplitOverlay(layoutOption = uiState.layoutOption)
        }
      } else {
        CameraPermissionRationaleCard(
          onRequestPermissions = {
            permissionLauncher.launch(
              arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
            )
          },
          onOpenSettings = { openAppSettings(context) },
          onPickFromGallery = {
            galleryPickerLauncher.launch(
              PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
            )
          },
          onSwitchToText = { viewModel.selectCaptureMode(CaptureMode.TEXT) },
          modifier = Modifier.padding(horizontal = 24.dp),
        )
      }
    }

    // Subtle edge scrims keep white TikTok-style camera controls crisp over bright scenes
    if (uiState.captureMode != CaptureMode.TEXT && uiState.hasCameraPermission) {
      Box(
        modifier =
          Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(148.dp)
            .background(
              Brush.verticalGradient(
                colors = listOf(Color.Black.copy(alpha = 0.56f), Color.Transparent),
              )
            ),
      )
      Box(
        modifier =
          Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(310.dp)
            .background(
              Brush.verticalGradient(
                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f), Color.Black.copy(alpha = 0.96f)),
              )
            ),
      )
    }

    // Safe-area foreground Column (Top Bar + Middle Rail + Bottom Dock) prevents overlaps on any screen height
    Column(
      modifier =
        Modifier
          .align(Alignment.Center)
          .fillMaxSize()
          .widthIn(max = 720.dp)
          .statusBarsPadding()
          .navigationBarsPadding(),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      // Top Control Bar: Close (left) • Add Sound (center) • Switch Camera (right)
      Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Surface(
            onClick = {
              if (uiState.isRecording) viewModel.stopRecording() else onClose()
            },
            shape = CircleShape,
            color = Color.Black.copy(alpha = 0.36f),
            modifier = Modifier.size(48.dp).testTag("camera_close_button"),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.camera_studio_close),
                tint = Color.White,
                modifier = Modifier.size(24.dp),
              )
            }
          }

          // Add Sound Pill
          Surface(
            onClick = { if (!uiState.isRecording) viewModel.openMusicStudio() },
            shape = RoundedCornerShape(99.dp),
            color = Color.Black.copy(alpha = 0.50f),
            border =
              BorderStroke(
                1.dp,
                if (uiState.selectedMusic != null) VynozaPurplePrimary else Color.White.copy(alpha = 0.18f),
              ),
            modifier = Modifier.height(48.dp).widthIn(max = 224.dp).testTag("camera_add_sound_button"),
          ) {
            Row(
              modifier = Modifier.padding(start = 14.dp, end = if (uiState.selectedMusic != null && !uiState.isRecording) 4.dp else 14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = uiState.selectedMusic?.track?.title ?: stringResource(R.string.camera_studio_add_sound),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              if (uiState.selectedMusic != null && !uiState.isRecording) {
                IconButton(
                  onClick = viewModel::clearSelectedMusic,
                  modifier = Modifier.testTag("camera_clear_sound_button"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.camera_studio_remove_sound),
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(16.dp),
                  )
                }
              }
            }
          }

          // Switch Camera (Top Right, matching reference)
          if (uiState.captureMode != CaptureMode.TEXT && uiState.hasCameraPermission) {
            Surface(
              onClick = viewModel::flipCamera,
              enabled = uiState.canSwitchCamera && !uiState.isRecording,
              shape = CircleShape,
              color = Color.Black.copy(alpha = 0.36f),
              modifier = Modifier.size(48.dp).testTag("camera_flip_button"),
            ) {
              Box(contentAlignment = Alignment.Center) {
                Icon(
                  imageVector = Icons.Rounded.Cameraswitch,
                  contentDescription = stringResource(R.string.camera_studio_flip),
                  tint = if (uiState.canSwitchCamera && !uiState.isRecording) Color.White else Color.White.copy(alpha = 0.38f),
                  modifier = Modifier.size(22.dp),
                )
              }
            }
          } else {
            Spacer(modifier = Modifier.size(48.dp))
          }
        }

        if (savedDrafts.isNotEmpty() && !uiState.isRecording && uiState.reviewOutput == null) {
          Surface(
            onClick = { isDraftsSheetOpen = true },
            shape = RoundedCornerShape(99.dp),
            color = VynozaObsidian.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.65f)),
            modifier = Modifier.align(Alignment.CenterHorizontally).defaultMinSize(minHeight = 48.dp).testTag("camera_drafts_button"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Bookmark,
                contentDescription = null,
                tint = VynozaLavenderSoft,
                modifier = Modifier.size(16.dp),
              )
              Text(
                text = "${stringResource(R.string.camera_studio_drafts)} (${savedDrafts.size})",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
              )
            }
          }
        }

        if (uiState.isRecording) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Box(
                  modifier = Modifier.size(10.dp).clip(CircleShape).background(VynozaRoseAccent),
                )
                Text(
                  text = "REC",
                  style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                  color = VynozaRoseAccent,
                )
              }
              Text(
                text = "${formatMmSs(uiState.recordingElapsedMs)} / ${formatMmSs(uiState.durationOption.durationMs)}",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                modifier = Modifier.testTag("camera_recording_timer"),
              )
            }
            LinearProgressIndicator(
              progress = { uiState.recordingProgressFraction },
              color = VynozaRoseAccent,
              trackColor = Color.White.copy(alpha = 0.24f),
              modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(99.dp)),
            )
          }
        }

        val statusBanner = uiState.errorMessage ?: uiState.recordingNotice
        if (statusBanner != null) {
          val isError = uiState.errorMessage != null
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (isError) VynozaErrorContainer else VynozaSurfaceElevated.copy(alpha = 0.94f),
            border =
              BorderStroke(
                1.dp,
                if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.6f) else VynozaBorderSubtle,
              ),
            modifier =
              Modifier
                .fillMaxWidth()
                .testTag(if (isError) "camera_error_banner" else "camera_notice_banner"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = statusBanner,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer else Color.White,
                modifier = Modifier.weight(1f),
              )
              TextButton(
                onClick = { if (isError) viewModel.dismissError() else viewModel.dismissNotice() },
              ) {
                Text(stringResource(R.string.dismiss))
              }
            }
          }
        }
      }

      // Middle flexible region: houses responsive Right Tool Rail without clipping on compact screens
      BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
        if (uiState.captureMode != CaptureMode.TEXT && uiState.hasCameraPermission) {
          val railScrollState = rememberScrollState()
          val railScope = rememberCoroutineScope()
          val useHorizontalCompactRail = maxHeight < 150.dp
          val useCompactTwoColumnRail = !useHorizontalCompactRail && maxHeight < 250.dp

          if (uiState.layoutOption != com.vynoza.app.core.studio.CameraLayoutOption.PORTRAIT_9_16) {
            Surface(
              shape = RoundedCornerShape(99.dp),
              color = Color.Black.copy(alpha = 0.48f),
              modifier =
                Modifier
                  .align(Alignment.TopStart)
                  .padding(top = 6.dp, start = 12.dp)
                  .testTag("camera_layout_badge"),
            ) {
              Text(
                text = uiState.layoutOption.label,
                style = MaterialTheme.typography.labelSmall,
                color = VynozaLavenderSoft,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              )
            }
          }

          Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.Black.copy(alpha = 0.30f),
            modifier =
              Modifier
                .align(Alignment.TopEnd)
                .padding(top = 2.dp, end = 10.dp)
                .testTag("camera_tools_rail"),
          ) {
            if (useHorizontalCompactRail) {
              Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                CameraRailIconButton(
                  icon =
                    when (uiState.flashMode) {
                      CameraFlashMode.OFF -> Icons.Rounded.FlashOff
                      CameraFlashMode.ON -> Icons.Rounded.FlashOn
                      CameraFlashMode.AUTO -> Icons.Rounded.FlashAuto
                    },
                  label = if (uiState.isFlashSupported) uiState.flashMode.label else "No Flash",
                  contentDescription = stringResource(R.string.camera_studio_flash),
                  enabled = !uiState.isRecording,
                  isActive = uiState.flashMode != CameraFlashMode.OFF,
                  onClick = viewModel::cycleFlashMode,
                  testTag = "camera_flash_button",
                )
                CameraRailIconButton(
                  icon = Icons.Rounded.Timer,
                  label = if (uiState.timerOption == CameraTimerOption.OFF) "Timer" else uiState.timerOption.label,
                  contentDescription = stringResource(R.string.camera_studio_timer),
                  enabled = !uiState.isRecording,
                  isActive = uiState.timerOption != CameraTimerOption.OFF,
                  onClick = viewModel::cycleTimerOption,
                  testTag = "camera_timer_button",
                )
                CameraRailIconButton(
                  icon = Icons.Rounded.GridOn,
                  label = "Layout",
                  contentDescription = stringResource(R.string.camera_studio_layout),
                  enabled = !uiState.isRecording,
                  isActive = uiState.layoutOption != com.vynoza.app.core.studio.CameraLayoutOption.PORTRAIT_9_16,
                  onClick = viewModel::cycleLayoutOption,
                  testTag = "camera_layout_button",
                )
                CameraRailIconButton(
                  icon = Icons.Rounded.AutoAwesome,
                  label = "Effects",
                  contentDescription = stringResource(R.string.camera_studio_effects),
                  enabled = !uiState.isRecording,
                  isActive = uiState.selectedEffect.id != StudioEffectCatalog.EFFECT_NONE_ID,
                  onClick = viewModel::openEffectsGallery,
                  testTag = "camera_effects_rail_button",
                )
              }
            } else {
            Column(
              modifier = Modifier.padding(vertical = if (useCompactTwoColumnRail) 2.dp else 4.dp, horizontal = 2.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              if (railScrollState.canScrollBackward) {
                Surface(
                  onClick = {
                    railScope.launch {
                      railScrollState.animateScrollTo((railScrollState.value - 160).coerceAtLeast(0))
                    }
                  },
                  color = Color.Transparent,
                  modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 28.dp).testTag("camera_rail_scroll_up"),
                ) {
                  Box(contentAlignment = Alignment.Center) {
                    Icon(
                      imageVector = Icons.Rounded.KeyboardArrowUp,
                      contentDescription = "Scroll camera tools up",
                      tint = VynozaLavenderSoft,
                      modifier = Modifier.size(18.dp),
                    )
                  }
                }
              }

              Box(modifier = Modifier.weight(1f, fill = false)) {
                if (useCompactTwoColumnRail) {
                  Row(
                    modifier = Modifier.verticalScroll(railScrollState),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.Top,
                  ) {
                    Column(
                      horizontalAlignment = Alignment.CenterHorizontally,
                      verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                      CameraRailIconButton(
                        icon =
                          when (uiState.flashMode) {
                            CameraFlashMode.OFF -> Icons.Rounded.FlashOff
                            CameraFlashMode.ON -> Icons.Rounded.FlashOn
                            CameraFlashMode.AUTO -> Icons.Rounded.FlashAuto
                          },
                        label = if (uiState.isFlashSupported) uiState.flashMode.label else "No Flash",
                        contentDescription = stringResource(R.string.camera_studio_flash),
                        enabled = !uiState.isRecording,
                        isActive = uiState.flashMode != CameraFlashMode.OFF,
                        onClick = viewModel::cycleFlashMode,
                        testTag = "camera_flash_button",
                      )
                      CameraRailIconButton(
                        icon = Icons.Rounded.Timer,
                        label = if (uiState.timerOption == CameraTimerOption.OFF) "Timer" else uiState.timerOption.label,
                        contentDescription = stringResource(R.string.camera_studio_timer),
                        enabled = !uiState.isRecording,
                        isActive = uiState.timerOption != CameraTimerOption.OFF,
                        onClick = viewModel::cycleTimerOption,
                        testTag = "camera_timer_button",
                      )
                    }
                    Column(
                      horizontalAlignment = Alignment.CenterHorizontally,
                      verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                      CameraRailIconButton(
                        icon = Icons.Rounded.GridOn,
                        label = "Layout",
                        contentDescription = stringResource(R.string.camera_studio_layout),
                        enabled = !uiState.isRecording,
                        isActive = uiState.layoutOption != com.vynoza.app.core.studio.CameraLayoutOption.PORTRAIT_9_16,
                        onClick = viewModel::cycleLayoutOption,
                        testTag = "camera_layout_button",
                      )
                      CameraRailIconButton(
                        icon = Icons.Rounded.AutoAwesome,
                        label = "Effects",
                        contentDescription = stringResource(R.string.camera_studio_effects),
                        enabled = !uiState.isRecording,
                        isActive = uiState.selectedEffect.id != StudioEffectCatalog.EFFECT_NONE_ID,
                        onClick = viewModel::openEffectsGallery,
                        testTag = "camera_effects_rail_button",
                      )
                    }
                  }
                } else {
                  Column(
                    modifier = Modifier.verticalScroll(railScrollState),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    CameraRailIconButton(
                      icon =
                        when (uiState.flashMode) {
                          CameraFlashMode.OFF -> Icons.Rounded.FlashOff
                          CameraFlashMode.ON -> Icons.Rounded.FlashOn
                          CameraFlashMode.AUTO -> Icons.Rounded.FlashAuto
                        },
                      label = if (uiState.isFlashSupported) uiState.flashMode.label else "No Flash",
                      contentDescription = stringResource(R.string.camera_studio_flash),
                      enabled = !uiState.isRecording,
                      isActive = uiState.flashMode != CameraFlashMode.OFF,
                      onClick = viewModel::cycleFlashMode,
                      testTag = "camera_flash_button",
                    )
                    CameraRailIconButton(
                      icon = Icons.Rounded.Timer,
                      label = if (uiState.timerOption == CameraTimerOption.OFF) "Timer" else uiState.timerOption.label,
                      contentDescription = stringResource(R.string.camera_studio_timer),
                      enabled = !uiState.isRecording,
                      isActive = uiState.timerOption != CameraTimerOption.OFF,
                      onClick = viewModel::cycleTimerOption,
                      testTag = "camera_timer_button",
                    )
                    CameraRailIconButton(
                      icon = Icons.Rounded.GridOn,
                      label = "Layout",
                      contentDescription = stringResource(R.string.camera_studio_layout),
                      enabled = !uiState.isRecording,
                      isActive = uiState.layoutOption != com.vynoza.app.core.studio.CameraLayoutOption.PORTRAIT_9_16,
                      onClick = viewModel::cycleLayoutOption,
                      testTag = "camera_layout_button",
                    )
                    CameraRailIconButton(
                      icon = Icons.Rounded.AutoAwesome,
                      label = "Effects",
                      contentDescription = stringResource(R.string.camera_studio_effects),
                      enabled = !uiState.isRecording,
                      isActive = uiState.selectedEffect.id != StudioEffectCatalog.EFFECT_NONE_ID,
                      onClick = viewModel::openEffectsGallery,
                      testTag = "camera_effects_rail_button",
                    )
                  }
                }
              }

              if (railScrollState.canScrollForward) {
                Surface(
                  onClick = {
                    railScope.launch {
                      railScrollState.animateScrollTo(
                        (railScrollState.value + 160).coerceAtMost(railScrollState.maxValue),
                      )
                    }
                  },
                  color = Color.Transparent,
                  modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 28.dp).testTag("camera_rail_scroll_down"),
                ) {
                  Box(contentAlignment = Alignment.Center) {
                    Icon(
                      imageVector = Icons.Rounded.KeyboardArrowDown,
                      contentDescription = "Scroll camera tools down",
                      tint = VynozaLavenderSoft,
                      modifier = Modifier.size(18.dp),
                    )
                  }
                }
              }
            }
            }
          }
        }
      }

      // Bottom Dock: Durations, Capture Modes, Shutter Row, Effects Carousel, CAMERA/CREATE Nav
      if (uiState.hasCameraPermission || uiState.captureMode == CaptureMode.TEXT) {
        Column(
          modifier =
            Modifier
              .fillMaxWidth()
              .padding(bottom = 2.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
          // Recording Duration Options: 15s / 60s / 10m
          if (uiState.captureMode == CaptureMode.VIDEO && !uiState.isRecording) {
            Row(
              horizontalArrangement = Arrangement.spacedBy(2.dp),
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.testTag("camera_duration_selector"),
            ) {
              RecordingDurationOption.entries.forEach { option ->
                val selected = option == uiState.durationOption
                Box(
                  contentAlignment = Alignment.Center,
                  modifier =
                    Modifier
                      .minimumInteractiveComponentSize()
                      .clip(RoundedCornerShape(99.dp))
                      .clickable { viewModel.selectDurationOption(option) }
                      .testTag("camera_duration_${option.label}"),
                ) {
                  Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                      Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(if (selected) Color.White.copy(alpha = 0.24f) else Color.Transparent)
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                  ) {
                    Text(
                      text = option.label,
                      style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                      ),
                      color = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
                    )
                  }
                }
              }
            }
          }

          // Capture Modes: Video / Photo / Text
          if (!uiState.isRecording) {
            Row(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.testTag("camera_mode_selector"),
            ) {
              CaptureMode.entries.forEach { mode ->
                val selected = mode == uiState.captureMode
                Box(
                  contentAlignment = Alignment.Center,
                  modifier =
                    Modifier
                      .minimumInteractiveComponentSize()
                      .clip(RoundedCornerShape(99.dp))
                      .clickable { viewModel.selectCaptureMode(mode) }
                      .testTag("camera_mode_${mode.name.lowercase()}"),
                ) {
                  Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 10.dp),
                  ) {
                    Text(
                      text = mode.label,
                      style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                      ),
                      color = if (selected) Color.White else Color.White.copy(alpha = 0.68f),
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Box(
                      modifier =
                        Modifier
                          .width(18.dp)
                          .height(2.dp)
                          .clip(RoundedCornerShape(99.dp))
                          .background(if (selected) Color.White else Color.Transparent),
                    )
                  }
                }
              }
            }
          }

          // Main Capture Row: Effects (left) • Large Circular Shutter (center) • Gallery/Upload (right)
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
          ) {
            // Effects Gallery Quick Button
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Surface(
                onClick = { if (!uiState.isRecording) viewModel.openEffectsGallery() },
                shape = RoundedCornerShape(14.dp),
                color = Color.Black.copy(alpha = 0.56f),
                border =
                  BorderStroke(
                    1.5.dp,
                    if (uiState.selectedEffect.id != StudioEffectCatalog.EFFECT_NONE_ID) {
                      Color(uiState.selectedEffect.accentColorArgb)
                    } else {
                      Color.White.copy(alpha = 0.35f)
                    },
                  ),
                modifier = Modifier.size(48.dp).testTag("camera_effects_dock_button"),
              ) {
                Box(contentAlignment = Alignment.Center) {
                  Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = stringResource(R.string.camera_studio_effects),
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                  )
                }
              }
              Text(
                text = uiState.selectedEffect.name,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = Color.White.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 68.dp),
              )
            }

            // Large Circular Shutter / Record Button
            val isBusy = uiState.isCapturingPhoto || uiState.isProcessingMedia
            Box(
              modifier =
                Modifier
                  .size(76.dp)
                  .clip(CircleShape)
                  .border(
                    width = 4.dp,
                    color = if (uiState.isRecording) VynozaRoseAccent else Color.White,
                    shape = CircleShape,
                  )
                  .padding(6.dp)
                  .clip(if (uiState.isRecording) RoundedCornerShape(14.dp) else CircleShape)
                  .background(
                    when {
                      uiState.isRecording -> VynozaRoseAccent
                      uiState.captureMode == CaptureMode.VIDEO -> VynozaRoseAccent
                      uiState.captureMode == CaptureMode.PHOTO -> Color.White
                      else -> VynozaPurplePrimary
                    }
                  )
                  .clickable(enabled = !isBusy) { viewModel.onShutterPressed(context) }
                  .testTag("camera_shutter_button"),
              contentAlignment = Alignment.Center,
            ) {
              if (isBusy) {
                CircularProgressIndicator(
                  color = VynozaPurplePrimary,
                  strokeWidth = 2.5.dp,
                  modifier = Modifier.size(28.dp),
                )
              }
            }

            // Gallery / Upload Picker (Zero storage permissions)
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Surface(
                onClick = {
                  if (!uiState.isRecording) {
                    galleryPickerLauncher.launch(
                      PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                    )
                  }
                },
                shape = RoundedCornerShape(14.dp),
                color = Color.Black.copy(alpha = 0.56f),
                border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.35f)),
                modifier = Modifier.size(48.dp).testTag("camera_gallery_button"),
              ) {
                Box(contentAlignment = Alignment.Center) {
                  Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = stringResource(R.string.camera_studio_gallery),
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                  )
                }
              }
              Text(
                text = stringResource(R.string.camera_studio_upload),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = Color.White.copy(alpha = 0.85f),
                maxLines = 1,
              )
            }
          }

          // Effects Carousel below the camera preview/capture controls
          AnimatedVisibility(visible = uiState.captureMode != CaptureMode.TEXT && !uiState.isRecording) {
            CameraEffectsCarousel(
              selectedEffect = uiState.selectedEffect,
              onSelectEffect = { preset -> viewModel.selectEffect(preset) },
              onOpenGallery = viewModel::openEffectsGallery,
              modifier = Modifier.padding(top = 4.dp),
            )
          }

          // Bottom Camera Navigation: CAMERA | CREATE (LIVE omitted until real streaming exists)
          if (!uiState.isRecording) {
            Row(
              horizontalArrangement = Arrangement.spacedBy(20.dp),
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.testTag("camera_bottom_nav"),
            ) {
              Box(
                contentAlignment = Alignment.Center,
                modifier =
                  Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(99.dp))
                    .clickable {
                      if (uiState.captureMode == CaptureMode.TEXT) {
                        viewModel.selectCaptureMode(CaptureMode.VIDEO)
                      }
                    }
                    .testTag("camera_nav_camera"),
              ) {
                Column(
                  horizontalAlignment = Alignment.CenterHorizontally,
                  modifier = Modifier.padding(horizontal = 12.dp),
                ) {
                  Text(
                    text = stringResource(R.string.camera_studio_tab_camera),
                    style = MaterialTheme.typography.labelMedium.copy(
                      fontWeight = FontWeight.Bold,
                      letterSpacing = 0.8.sp,
                    ),
                    color = Color.White,
                  )
                  Spacer(modifier = Modifier.height(2.dp))
                  Box(
                    modifier =
                      Modifier
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                  )
                }
              }

              Box(
                contentAlignment = Alignment.Center,
                modifier =
                  Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(99.dp))
                    .clickable(onClick = onOpenCreateHub)
                    .testTag("camera_nav_create"),
              ) {
                Column(
                  horizontalAlignment = Alignment.CenterHorizontally,
                  modifier = Modifier.padding(horizontal = 12.dp),
                ) {
                  Text(
                    text = stringResource(R.string.camera_studio_tab_create),
                    style = MaterialTheme.typography.labelMedium.copy(
                      fontWeight = FontWeight.SemiBold,
                      letterSpacing = 0.8.sp,
                    ),
                    color = Color.White.copy(alpha = 0.65f),
                  )
                  Spacer(modifier = Modifier.height(2.dp))
                  Spacer(modifier = Modifier.size(4.dp))
                }
              }
            }
          }
        }
      }
    }

    // Countdown Overlay
    val remainingSec = uiState.countdownRemainingSec
    if (remainingSec != null) {
      Box(
        modifier =
          Modifier
            .fillMaxSize()
            .background(VynozaObsidian.copy(alpha = 0.56f))
            .testTag("camera_countdown_overlay"),
        contentAlignment = Alignment.Center,
      ) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          Text(
            text = remainingSec.toString(),
            style = MaterialTheme.typography.displayLarge.copy(fontSize = 86.sp, fontWeight = FontWeight.ExtraBold),
            color = Color.White,
            modifier = Modifier.testTag("camera_countdown_number"),
          )
          OutlinedButton(
            onClick = viewModel::cancelCountdown,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.6f)),
            modifier = Modifier.height(48.dp).testTag("camera_countdown_cancel"),
          ) {
            Text("Cancel Timer", color = Color.White)
          }
        }
      }
    }

    // Effects Gallery Sheet
    if (uiState.isEffectsGalleryOpen) {
      Box(
        modifier =
          Modifier
            .fillMaxSize()
            .background(VynozaObsidian.copy(alpha = 0.55f))
            .clickable(onClick = viewModel::closeEffectsGallery),
      )
      CameraEffectsGallerySheet(
        selectedEffect = uiState.selectedEffect,
        selectedCategory = uiState.selectedEffectCategory,
        onSelectCategory = viewModel::selectEffectCategory,
        onSelectEffect = { preset -> viewModel.selectEffect(preset, closeGallery = true) },
        onDismiss = viewModel::closeEffectsGallery,
        modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 720.dp),
      )
    }

    // Clip Playback & Photo Review Overlay
    val review = uiState.reviewOutput
    if (review != null) {
      CameraCapturedReviewOverlay(
        output = review,
        onRetake = viewModel::retakeCapture,
        onUseClip = onCaptureCompleted,
      )
    }

    // Music Studio Overlay
    if (uiState.isMusicSheetOpen) {
      Box(modifier = Modifier.fillMaxSize().testTag("camera_music_overlay")) {
        musicStudioContent(
          viewModel::closeMusicStudio,
          viewModel::onMusicSelected,
        )
      }
    }

    // Saved Studio Drafts Sheet
    if (isDraftsSheetOpen && savedDrafts.isNotEmpty()) {
      Box(
        modifier =
          Modifier
            .fillMaxSize()
            .background(VynozaObsidian.copy(alpha = 0.6f))
            .clickable { isDraftsSheetOpen = false },
      )
      CameraSavedDraftsSheet(
        drafts = savedDrafts,
        onSelectDraft = { draft ->
          isDraftsSheetOpen = false
          onOpenDraft(draft)
        },
        onDeleteDraft = onDeleteDraft,
        onDismiss = { isDraftsSheetOpen = false },
        modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 720.dp),
      )
    }
  }
}

@Composable
private fun CameraSavedDraftsSheet(
  drafts: List<CreateStudioDraft>,
  onSelectDraft: (CreateStudioDraft) -> Unit,
  onDeleteDraft: (String) -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = modifier.fillMaxWidth().testTag("camera_drafts_sheet"),
  ) {
    Column(
      modifier = Modifier.navigationBarsPadding().padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "${stringResource(R.string.camera_studio_drafts_title)} (${drafts.size})",
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
          color = Color.White,
        )
        IconButton(
          onClick = onDismiss,
          modifier = Modifier.size(48.dp).testTag("camera_drafts_close_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.dismiss),
            tint = Color.White,
          )
        }
      }

      Column(
        modifier = Modifier.fillMaxWidth().height(260.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        drafts.forEach { draft ->
          Surface(
            onClick = { onSelectDraft(draft) },
            shape = RoundedCornerShape(14.dp),
            color = VynozaObsidian,
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            modifier = Modifier.fillMaxWidth().testTag("camera_draft_item_${draft.id}"),
          ) {
            Row(
              modifier = Modifier.padding(10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Box(
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(VynozaVioletContainer),
                contentAlignment = Alignment.Center,
              ) {
                if (!draft.coverFrameUriString.isNullOrBlank()) {
                  AsyncImage(
                    model = Uri.parse(draft.coverFrameUriString),
                    contentDescription = draft.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                  )
                } else {
                  Icon(Icons.Rounded.MovieCreation, contentDescription = null, tint = VynozaLavenderSoft)
                }
              }
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = draft.title.ifBlank { "Untitled Draft" },
                  style = MaterialTheme.typography.titleSmall,
                  color = Color.White,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = "${draft.clips.size} clip(s) • ${draft.privacy.label}",
                  style = MaterialTheme.typography.bodySmall,
                  color = VynozaTextSecondary,
                )
              }
              IconButton(
                onClick = { onDeleteDraft(draft.id) },
                modifier = Modifier.size(48.dp).testTag("camera_draft_delete_${draft.id}"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.DeleteOutline,
                  contentDescription = "Delete draft ${draft.title}",
                  tint = VynozaRoseAccent,
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun CameraRailIconButton(
  icon: ImageVector,
  label: String,
  contentDescription: String,
  enabled: Boolean,
  isActive: Boolean = false,
  onClick: () -> Unit,
  testTag: String,
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
    modifier =
      Modifier
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .clip(RoundedCornerShape(14.dp))
        .clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = 4.dp, vertical = 4.dp)
        .testTag(testTag),
  ) {
    Icon(
      imageVector = icon,
      contentDescription = contentDescription,
      tint =
        when {
          !enabled -> Color.White.copy(alpha = 0.35f)
          isActive -> VynozaLavenderSoft
          else -> Color.White
        },
      modifier = Modifier.size(20.dp),
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
      color = if (enabled) Color.White else Color.White.copy(alpha = 0.4f),
      maxLines = 1,
    )
  }
}

@Composable
private fun CameraPermissionRationaleCard(
  onRequestPermissions: () -> Unit,
  onOpenSettings: () -> Unit,
  onPickFromGallery: () -> Unit,
  onSwitchToText: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(24.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = modifier.fillMaxWidth().widthIn(max = 460.dp).testTag("camera_permission_card"),
  ) {
    Column(
      modifier = Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Surface(
        shape = CircleShape,
        color = VynozaVioletContainer,
        modifier = Modifier.size(56.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.Videocam,
            contentDescription = null,
            tint = VynozaLavenderSoft,
            modifier = Modifier.size(28.dp),
          )
        }
      }
      Text(
        text = stringResource(R.string.camera_studio_permission_title),
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        color = Color.White,
      )
      Text(
        text = stringResource(R.string.camera_studio_permission_body),
        style = MaterialTheme.typography.bodySmall,
        color = VynozaTextSecondary,
      )
      Button(
        onClick = onRequestPermissions,
        colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary, contentColor = Color.White),
        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("camera_grant_permission_button"),
      ) {
        Text(stringResource(R.string.camera_studio_grant_permission))
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedButton(
          onClick = onOpenSettings,
          modifier = Modifier.weight(1f).height(48.dp).testTag("camera_open_settings_button"),
        ) {
          Text(stringResource(R.string.camera_studio_open_settings), maxLines = 1)
        }
        OutlinedButton(
          onClick = onPickFromGallery,
          modifier = Modifier.weight(1f).height(48.dp).testTag("camera_permission_gallery_button"),
        ) {
          Text(stringResource(R.string.camera_studio_gallery), maxLines = 1)
        }
      }
      TextButton(
        onClick = onSwitchToText,
        modifier = Modifier.testTag("camera_permission_text_button"),
      ) {
        Text("Or create a Text post without camera", color = VynozaLavenderSoft)
      }
    }
  }
}

private fun hasPermission(context: Context, permission: String): Boolean =
  ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun openAppSettings(context: Context) {
  val intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
      data = Uri.fromParts("package", context.packageName, null)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  runCatching { context.startActivity(intent) }
}

private fun formatMmSs(ms: Long): String {
  val totalSeconds = (ms.coerceAtLeast(0L) / 1000L).toInt()
  val minutes = totalSeconds / 60
  val seconds = totalSeconds % 60
  return "%02d:%02d".format(minutes, seconds)
}
