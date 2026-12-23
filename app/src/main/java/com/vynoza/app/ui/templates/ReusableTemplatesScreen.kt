package com.vynoza.app.ui.templates

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.vynoza.app.R
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.EditorTextOverlay
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.MusicTrimSelection
import com.vynoza.app.core.templates.TemplateMediaMatchResult
import com.vynoza.app.core.templates.VideoTemplateCategory
import com.vynoza.app.core.templates.VideoTemplateRecord
import com.vynoza.app.core.templates.VideoTemplateValidator
import com.vynoza.app.data.studio.StudioMediaProcessor
import com.vynoza.app.data.templates.VideoTemplateSource
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReusableTemplatesUiState(
  val isLoading: Boolean = true,
  val selectedCategory: VideoTemplateCategory = VideoTemplateCategory.FOR_YOU,
  val templates: List<VideoTemplateRecord> = emptyList(),
  val previewingTemplate: VideoTemplateRecord? = null,
  val errorMessage: String? = null,
  val selectionError: String? = null,
)

class ReusableTemplatesViewModel(
  private val templateSource: VideoTemplateSource,
) : ViewModel() {

  private val _uiState = MutableStateFlow(ReusableTemplatesUiState())
  val uiState: StateFlow<ReusableTemplatesUiState> = _uiState.asStateFlow()

  init {
    loadTemplates(VideoTemplateCategory.FOR_YOU)
  }

  fun selectCategory(category: VideoTemplateCategory) {
    _uiState.update { it.copy(selectedCategory = category, selectionError = null) }
    loadTemplates(category)
  }

  fun refresh() {
    loadTemplates(_uiState.value.selectedCategory)
  }

  fun openPreview(template: VideoTemplateRecord) {
    _uiState.update { it.copy(previewingTemplate = template, selectionError = null) }
  }

  fun closePreview() {
    _uiState.update { it.copy(previewingTemplate = null, selectionError = null) }
  }

  fun reportSelectionError(message: String) {
    _uiState.update { it.copy(selectionError = message) }
  }

  fun clearSelectionError() {
    _uiState.update { it.copy(selectionError = null) }
  }

  private fun loadTemplates(category: VideoTemplateCategory) {
    viewModelScope.launch {
      _uiState.update { it.copy(isLoading = true, errorMessage = null) }
      val result = templateSource.getPublishedTemplates(category = category)
      result
        .onSuccess { list ->
          _uiState.update {
            it.copy(
              isLoading = false,
              templates = list,
              errorMessage = null,
            )
          }
        }
        .onFailure { err ->
          _uiState.update {
            it.copy(
              isLoading = false,
              errorMessage = err.message ?: "Unable to load templates right now.",
            )
          }
        }
    }
  }
}

@Composable
fun ReusableTemplatesScreen(
  viewModel: ReusableTemplatesViewModel,
  onBack: () -> Unit,
  onOpenLocalFxTemplates: () -> Unit,
  onUseTemplateDraft: (CreateStudioDraft) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  var activeTemplateForPicker by remember { mutableStateOf<VideoTemplateRecord?>(null) }

  val mediaPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 12)
    ) { uris ->
      val template = activeTemplateForPicker ?: return@rememberLauncherForActivityResult
      activeTemplateForPicker = null
      if (uris.isEmpty()) return@rememberLauncherForActivityResult

      coroutineScope.launch {
        val clips = StudioMediaProcessor.inspectGalleryUris(context, uris)
        when (val matched = VideoTemplateValidator.matchSelectedClipsToTemplate(template, clips)) {
          is TemplateMediaMatchResult.Invalid -> {
            viewModel.reportSelectionError(matched.reason)
          }
          is TemplateMediaMatchResult.Matched -> {
            val musicSelection =
              if (template.musicStreamUrl.startsWith("https://", ignoreCase = true)) {
                val track =
                  MusicTrack(
                    id = template.musicTrackId.ifBlank { "tpl_music_${template.templateId}" },
                    title = template.musicTitle.ifBlank { "${template.name} Sound" },
                    artistName = "VYNOZA Library",
                    artistHandle = "vynoza",
                    artworkUrl = template.coverImageUrl.takeIf { it.startsWith("https://") },
                    durationSeconds = (template.durationMs / 1000L).toInt().coerceAtLeast(3),
                    license = "VYNOZA Library License",
                    isStreamable = true,
                    streamUrl = template.musicStreamUrl,
                    source = MusicSource.VYNOZA_LIBRARY,
                  )
                MusicTrimSelection(
                  track = track,
                  startMs = 0L,
                  durationMs = template.durationMs.coerceIn(
                    MusicTrimSelection.MIN_TRIM_DURATION_MS,
                    MusicTrimSelection.MAX_TRIM_DURATION_MS,
                  ),
                )
              } else {
                null
              }
            val draft =
              CreateStudioDraft(
                title = template.name,
                clips = matched.orderedClips,
                selectedMusic = musicSelection,
                effectPresetId = template.effectPresetId,
                transitionStyle = template.transitionStyle,
                textOverlay = EditorTextOverlay(text = template.textPlaceholder),
                templateId = template.templateId,
              )
            viewModel.closePreview()
            onUseTemplateDraft(draft)
          }
        }
      }
    }

  fun launchPickerForTemplate(template: VideoTemplateRecord) {
    viewModel.clearSelectionError()
    activeTemplateForPicker = template
    val mediaType =
      when {
        template.requiredPhotoCount > 0 && template.requiredVideoCount == 0 ->
          ActivityResultContracts.PickVisualMedia.ImageOnly
        template.requiredVideoCount > 0 && template.requiredPhotoCount == 0 ->
          ActivityResultContracts.PickVisualMedia.VideoOnly
        else -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
      }
    mediaPickerLauncher.launch(PickVisualMediaRequest(mediaType))
  }

  BackHandler {
    if (uiState.previewingTemplate != null) viewModel.closePreview() else onBack()
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("reusable_templates_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 720.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.size(48.dp).testTag("templates_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.templates_studio_back),
            tint = VynozaTextPrimary,
          )
        }
        Text(
          text = stringResource(R.string.templates_gallery_title),
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.Bold,
          color = VynozaTextPrimary,
          modifier = Modifier.weight(1f),
        )
        OutlinedButton(
          onClick = onOpenLocalFxTemplates,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.height(40.dp).testTag("templates_open_local_fx_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            tint = VynozaLavenderSoft,
            modifier = Modifier.size(16.dp),
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = stringResource(R.string.templates_gallery_local_fx),
            style = MaterialTheme.typography.labelMedium,
            color = VynozaLavenderSoft,
            maxLines = 1,
          )
        }
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
          onClick = viewModel::refresh,
          modifier = Modifier.size(48.dp).testTag("templates_refresh_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = stringResource(R.string.retry),
            tint = VynozaTextSecondary,
          )
        }
      }

      LazyRow(
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().testTag("templates_category_row"),
      ) {
        items(VideoTemplateCategory.entries) { category ->
          val selected = uiState.selectedCategory == category
          FilterChip(
            selected = selected,
            onClick = { viewModel.selectCategory(category) },
            label = {
              Text(
                text = category.label,
                maxLines = 1,
              )
            },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = VynozaVioletContainer,
              selectedLabelColor = VynozaLavenderSoft,
              containerColor = VynozaSurfaceDeep,
              labelColor = VynozaTextSecondary,
            ),
            modifier = Modifier.testTag("template_category_${category.wireValue}"),
          )
        }
      }

      uiState.selectionError?.let { err ->
        Surface(
          color = VynozaError.copy(alpha = 0.16f),
          shape = RoundedCornerShape(12.dp),
          border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.45f)),
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag("templates_selection_error_banner"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = err,
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = viewModel::clearSelectionError) {
              Text(stringResource(R.string.dismiss))
            }
          }
        }
      }

      when {
        uiState.isLoading -> {
          Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
          ) {
            CircularProgressIndicator(color = VynozaPurplePrimary)
          }
        }
        uiState.errorMessage != null -> {
          Box(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
            contentAlignment = Alignment.Center,
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Text(
                text = uiState.errorMessage.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = VynozaTextSecondary,
              )
              Button(onClick = viewModel::refresh) {
                Text(stringResource(R.string.retry))
              }
            }
          }
        }
        uiState.templates.isEmpty() -> {
          Box(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
            contentAlignment = Alignment.Center,
          ) {
            Surface(
              color = VynozaSurfaceElevated,
              shape = RoundedCornerShape(18.dp),
              border = BorderStroke(1.dp, VynozaBorderSubtle),
              modifier = Modifier.fillMaxWidth().testTag("templates_empty_state"),
            ) {
              Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.VideoLibrary,
                  contentDescription = null,
                  tint = VynozaLavenderSoft,
                  modifier = Modifier.size(36.dp),
                )
                Text(
                  text = stringResource(R.string.templates_empty_title),
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = VynozaTextPrimary,
                )
                Text(
                  text = stringResource(R.string.templates_empty_subtitle),
                  style = MaterialTheme.typography.bodySmall,
                  color = VynozaTextSecondary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                  onClick = onOpenLocalFxTemplates,
                  border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.6f)),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(stringResource(R.string.templates_gallery_local_fx))
                }
              }
            }
          }
        }
        else -> {
          LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("templates_grid"),
          ) {
            items(uiState.templates, key = { it.templateId }) { template ->
              TemplateGalleryCard(
                template = template,
                onClick = { viewModel.openPreview(template) },
              )
            }
          }
        }
      }
    }

    uiState.previewingTemplate?.let { previewTemplate ->
      TemplateFullScreenPreviewOverlay(
        template = previewTemplate,
        selectionError = uiState.selectionError,
        onDismissError = viewModel::clearSelectionError,
        onClose = viewModel::closePreview,
        onUseTemplate = { launchPickerForTemplate(previewTemplate) },
      )
    }
  }
}

@Composable
private fun TemplateGalleryCard(
  template: VideoTemplateRecord,
  onClick: () -> Unit,
) {
  Surface(
    color = VynozaSurfaceElevated,
    shape = RoundedCornerShape(16.dp),
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(16.dp))
      .clickable(onClick = onClick)
      .testTag("template_card_${template.templateId}"),
  ) {
    Column {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .aspectRatio(9f / 14f)
          .background(VynozaSurfaceDeep),
      ) {
        if (template.coverImageUrl.startsWith("https://", ignoreCase = true)) {
          AsyncImage(
            model = template.coverImageUrl,
            contentDescription = template.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        } else {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .background(
                Brush.verticalGradient(
                  listOf(VynozaVioletContainer.copy(alpha = 0.7f), VynozaSurfaceDeep)
                )
              ),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.PlayArrow,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(40.dp),
            )
          }
        }

        Box(
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(64.dp)
            .background(
              Brush.verticalGradient(
                listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))
              )
            )
        )

        Surface(
          color = Color.Black.copy(alpha = 0.65f),
          shape = RoundedCornerShape(8.dp),
          modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
        ) {
          Text(
            text = "${template.durationSeconds}s",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }

        if (template.featured) {
          Surface(
            color = VynozaPurplePrimary.copy(alpha = 0.9f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
          ) {
            Text(
              text = "Featured",
              style = MaterialTheme.typography.labelSmall,
              color = Color.White,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        }

        Text(
          text = template.mediaRequirementSummary,
          style = MaterialTheme.typography.labelSmall,
          color = Color.White.copy(alpha = 0.92f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier
            .align(Alignment.BottomStart)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        )
      }

      Column(
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = template.name,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          color = VynozaTextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (template.musicTitle.isNotBlank()) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.MusicNote,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(12.dp),
            )
            Text(
              text = template.musicTitle,
              style = MaterialTheme.typography.labelSmall,
              color = VynozaTextMuted,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun TemplateFullScreenPreviewOverlay(
  template: VideoTemplateRecord,
  selectionError: String?,
  onDismissError: () -> Unit,
  onClose: () -> Unit,
  onUseTemplate: () -> Unit,
) {
  val context = LocalContext.current
  var isPlaying by remember(template.templateId) { mutableStateOf(true) }

  val exoPlayer = remember(template.templateId, template.previewVideoUrl) {
    ExoPlayer.Builder(context.applicationContext).build().apply {
      repeatMode = Player.REPEAT_MODE_ALL
      if (template.hasPlayablePreview) {
        setMediaItem(MediaItem.fromUri(template.previewVideoUrl))
        prepare()
        playWhenReady = true
      }
    }
  }

  DisposableEffect(exoPlayer) {
    val listener =
      object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
          isPlaying = playing
        }
      }
    exoPlayer.addListener(listener)
    onDispose {
      exoPlayer.removeListener(listener)
      exoPlayer.release()
    }
  }

  LaunchedEffect(isPlaying) {
    // Keep preview responsive to user play/pause clicks.
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black)
      .testTag("template_preview_overlay"),
  ) {
    if (template.hasPlayablePreview) {
      AndroidView(
        factory = { ctx ->
          PlayerView(ctx).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            layoutParams = FrameLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.MATCH_PARENT,
            )
            player = exoPlayer
          }
        },
        update = { it.player = exoPlayer },
        modifier = Modifier
          .fillMaxSize()
          .clickable {
            if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
          },
      )
    } else if (template.coverImageUrl.startsWith("https://", ignoreCase = true)) {
      AsyncImage(
        model = template.coverImageUrl,
        contentDescription = template.name,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
    }

    Box(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .height(260.dp)
        .background(
          Brush.verticalGradient(
            listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f))
          )
        )
    )

    Row(
      modifier = Modifier
        .align(Alignment.TopCenter)
        .fillMaxWidth()
        .statusBarsPadding()
        .padding(horizontal = 8.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onClose,
        modifier = Modifier
          .size(48.dp)
          .clip(CircleShape)
          .background(Color.Black.copy(alpha = 0.45f))
          .testTag("template_preview_back_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.templates_studio_back),
          tint = Color.White,
        )
      }

      if (template.hasPlayablePreview) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          IconButton(
            onClick = {
              if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
            },
            modifier = Modifier
              .size(48.dp)
              .clip(CircleShape)
              .background(Color.Black.copy(alpha = 0.45f)),
          ) {
            Icon(
              imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
              contentDescription = if (isPlaying) {
                stringResource(R.string.templates_pause)
              } else {
                stringResource(R.string.templates_play)
              },
              tint = Color.White,
            )
          }
          IconButton(
            onClick = {
              exoPlayer.seekTo(0L)
              exoPlayer.play()
            },
            modifier = Modifier
              .size(48.dp)
              .clip(CircleShape)
              .background(Color.Black.copy(alpha = 0.45f)),
          ) {
            Icon(
              imageVector = Icons.Rounded.Replay,
              contentDescription = stringResource(R.string.templates_replay),
              tint = Color.White,
            )
          }
        }
      }
    }

    Column(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 20.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      selectionError?.let { err ->
        Surface(
          color = VynozaError.copy(alpha = 0.85f),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = err,
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismissError) {
              Text(stringResource(R.string.dismiss), color = Color.White)
            }
          }
        }
      }

      Text(
        text = template.name,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = Color.White,
      )
      if (template.description.isNotBlank()) {
        Text(
          text = template.description,
          style = MaterialTheme.typography.bodySmall,
          color = Color.White.copy(alpha = 0.85f),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Text(
        text = "${template.category.label} • ${template.durationSeconds}s • ${template.mediaRequirementSummary}",
        style = MaterialTheme.typography.labelMedium,
        color = VynozaLavenderSoft,
      )
      if (template.musicTitle.isNotBlank()) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.size(16.dp),
          )
          Text(
            text = template.musicTitle,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.9f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      Spacer(modifier = Modifier.height(6.dp))
      Button(
        onClick = onUseTemplate,
        colors = ButtonDefaults.buttonColors(
          containerColor = VynozaPurplePrimary,
          contentColor = Color.White,
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
          .fillMaxWidth()
          .height(52.dp)
          .testTag("use_this_template_button"),
      ) {
        Text(
          text = stringResource(R.string.templates_use_this_template),
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.SemiBold,
        )
      }
    }
  }
}
