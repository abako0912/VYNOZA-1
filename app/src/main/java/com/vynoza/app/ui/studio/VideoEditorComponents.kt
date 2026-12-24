package com.vynoza.app.ui.studio

import android.net.Uri
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.FilterVintage
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.vynoza.app.R
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.DraftPrivacy
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.studio.EditorTextAlignment
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.data.studio.StudioMediaProcessor
import com.vynoza.app.ui.templates.TemplateRecipePreviewPlayer
import com.vynoza.app.ui.theme.VynozaWarning
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaSurfaceHigh
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun VideoEditorViewport(
  uiState: VideoEditorUiState,
  onTogglePlayPause: () -> Unit,
  onToggleExportedPreview: (Boolean) -> Unit,
  onPreviewProgressTick: (Long) -> Unit,
  onToggleTemplateSequencePreview: (Boolean) -> Unit = {},
  fillViewport: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val activeClip = uiState.selectedClip
  val exported = uiState.exportState as? VideoEditorExportState.Exported
  val showExported = uiState.isPreviewingExported && exported != null
  val activeRecipe = uiState.templateRecipe
  val showFullTemplatePreview = !showExported && activeRecipe != null && uiState.isPreviewingTemplateSequence
  val activeUriString = if (showExported) exported.uriString else activeClip?.uriString
  val isVideoSource = !showFullTemplatePreview && (showExported || activeClip?.kind == EditorMediaKind.VIDEO)
  var playerError by remember(activeUriString) { mutableStateOf<String?>(null) }
  var totalClipPlayerMs by remember(activeUriString) { mutableLongStateOf(activeClip?.effectiveDurationMs ?: 1_000L) }

  val clipStartOffsetMs =
    remember(uiState.clips, uiState.selectedClipIndex, showExported) {
      if (showExported) {
        0L
      } else {
        uiState.clips.take(uiState.selectedClipIndex).sumOf { it.effectiveDurationMs }
      }
    }

  val exoPlayer =
    remember(activeUriString, isVideoSource) {
      if (isVideoSource && !activeUriString.isNullOrBlank()) {
        runCatching {
          ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaItem(MediaItem.fromUri(Uri.parse(activeUriString)))
            prepare()
          }
        }.getOrNull()
      } else {
        null
      }
    }

  LaunchedEffect(exoPlayer, uiState.isPreviewPlaying, showExported, uiState.audioMix.originalAudioVolume) {
    val player = exoPlayer ?: return@LaunchedEffect
    player.volume = if (showExported) 1f else uiState.audioMix.originalAudioVolume.coerceIn(0f, 1f)
    player.playWhenReady = uiState.isPreviewPlaying
  }

  LaunchedEffect(exoPlayer, activeClip?.trimStartMs, activeClip?.trimEndMs, showExported, uiState.isPreviewPlaying) {
    val player = exoPlayer ?: return@LaunchedEffect
    if (!showExported && activeClip != null && activeClip.kind == EditorMediaKind.VIDEO) {
      val pos = player.currentPosition
      if (pos < activeClip.trimStartMs || pos >= activeClip.trimEndMs) {
        player.seekTo(activeClip.trimStartMs)
      }
    }
    while (true) {
      if (uiState.isPreviewPlaying) {
        if (!showExported && activeClip != null && activeClip.kind == EditorMediaKind.VIDEO) {
          val rawPos = player.currentPosition
          if (rawPos >= activeClip.trimEndMs || rawPos < activeClip.trimStartMs) {
            player.seekTo(activeClip.trimStartMs)
            onPreviewProgressTick(clipStartOffsetMs)
          } else {
            onPreviewProgressTick(clipStartOffsetMs + (rawPos - activeClip.trimStartMs))
          }
          totalClipPlayerMs = activeClip.effectiveDurationMs
        } else {
          val dur = player.duration.takeIf { it > 0L } ?: uiState.totalDurationMs.coerceAtLeast(500L)
          totalClipPlayerMs = dur
          onPreviewProgressTick(player.currentPosition.coerceAtLeast(0L))
        }
      }
      delay(160L)
    }
  }

  LaunchedEffect(isVideoSource, activeClip?.id, uiState.isPreviewPlaying, showExported, showFullTemplatePreview) {
    if (!isVideoSource && activeClip != null && !showExported && !showFullTemplatePreview) {
      val clipDur = activeClip.effectiveDurationMs
      totalClipPlayerMs = clipDur
      var localMs = 0L
      while (true) {
        if (uiState.isPreviewPlaying) {
          onPreviewProgressTick(clipStartOffsetMs + localMs)
          delay(200L)
          localMs = (localMs + 200L) % clipDur.coerceAtLeast(1_000L)
        } else {
          delay(200L)
        }
      }
    }
  }

  DisposableEffect(exoPlayer) {
    val listener =
      object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
          playerError = error.localizedMessage ?: "Unable to preview video clip."
        }
      }
    exoPlayer?.addListener(listener)
    onDispose {
      exoPlayer?.removeListener(listener)
      exoPlayer?.release()
    }
  }

  val effectMatrix =
    remember(uiState.effectPresetId, showExported) {
      if (showExported) null else StudioMediaProcessor.colorMatrixForEffect(uiState.effectPresetId)
    }

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    if (!showExported && uiState.isPreviewingTemplateSequence && activeRecipe != null) {
      Column(
        modifier =
          Modifier
            .fillMaxWidth()
            .then(if (fillViewport) Modifier.weight(1f) else Modifier)
            .testTag("editor_full_template_preview"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Surface(
            shape = RoundedCornerShape(99.dp),
            color = VynozaVioletContainer.copy(alpha = 0.88f),
            modifier = Modifier.testTag("editor_recipe_badge"),
          ) {
            Text(
              text = "Template • ${activeRecipe.slots.size} slots • ${activeRecipe.aspectRatio.wireValue}",
              style = MaterialTheme.typography.labelSmall,
              color = Color.White,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
          }
          Surface(
            onClick = { onToggleTemplateSequencePreview(false) },
            shape = RoundedCornerShape(99.dp),
            color = VynozaSurfaceHigh,
            modifier = Modifier.testTag("editor_preview_scope_toggle"),
          ) {
            Text(
              text = "Clip Edit",
              style = MaterialTheme.typography.labelSmall,
              color = VynozaLavenderSoft,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
          }
          if (exported != null) {
            Surface(
              onClick = { onToggleExportedPreview(true) },
              shape = RoundedCornerShape(99.dp),
              color = VynozaVioletContainer,
              modifier = Modifier.testTag("editor_preview_mode_toggle"),
            ) {
              Text(
                text = "Preview MP4",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              )
            }
          }
        }
        TemplateRecipePreviewPlayer(
          recipe = activeRecipe,
          clips = uiState.clips,
          enableMusicPreview = false,
          isPlayingOverride = uiState.isPreviewPlaying,
          onPlayingChange = { playing ->
            if (playing != uiState.isPreviewPlaying) onTogglePlayPause()
          },
          onPositionChange = onPreviewProgressTick,
          fixedViewportHeight = if (fillViewport) 380.dp else 204.dp,
          modifier = Modifier.fillMaxWidth(),
        )
      }
      return@Column
    }

    Box(
      modifier =
        Modifier
          .fillMaxWidth()
          .then(if (fillViewport) Modifier.weight(1f) else Modifier.height(204.dp))
          .clip(RoundedCornerShape(20.dp))
          .background(VynozaSurfaceDeep)
          .clickable { onTogglePlayPause() }
          .testTag("editor_preview_viewport"),
      contentAlignment = Alignment.Center,
    ) {
      if (isVideoSource && exoPlayer != null && playerError == null) {
        AndroidView(
          factory = { ctx ->
            PlayerView(ctx).apply {
              useController = false
              resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
              layoutParams =
                ViewGroup.LayoutParams(
                  ViewGroup.LayoutParams.MATCH_PARENT,
                  ViewGroup.LayoutParams.MATCH_PARENT,
                )
              player = exoPlayer
            }
          },
          update = { view ->
            if (view.player !== exoPlayer) view.player = exoPlayer
          },
          modifier = Modifier.fillMaxSize().testTag("editor_video_player"),
        )
      } else if (activeClip != null) {
        AsyncImage(
          model = Uri.parse(activeClip.uriString),
          contentDescription = activeClip.displayName,
          contentScale = ContentScale.Fit,
          colorFilter = effectMatrix?.let { ColorFilter.colorMatrix(ColorMatrix(it.array)) },
          modifier = Modifier.fillMaxSize().testTag("editor_image_preview"),
        )
      }

      if (!showExported && uiState.textOverlay.isVisible) {
        val overlayAlignment =
          when (uiState.textOverlay.position) {
            EditorTextAlignment.TOP -> Alignment.TopCenter
            EditorTextAlignment.CENTER -> Alignment.Center
            EditorTextAlignment.BOTTOM -> Alignment.BottomCenter
          }
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = Color(0x800C0A14),
          modifier =
            Modifier
              .align(overlayAlignment)
              .padding(horizontal = 18.dp, vertical = 18.dp)
              .testTag("editor_preview_text_overlay"),
        ) {
          Text(
            text = uiState.textOverlay.text,
            color = Color(uiState.textOverlay.colorArgb),
            style =
              MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = MaterialTheme.typography.titleMedium.fontSize * uiState.textOverlay.fontScale.coerceIn(0.7f, 1.6f),
              ),
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          )
        }
      }

      if (!showExported && uiState.stickerOverlay.isVisible) {
        val stickerAlignment =
          when (uiState.stickerOverlay.position) {
            EditorTextAlignment.TOP -> Alignment.TopEnd
            EditorTextAlignment.CENTER -> Alignment.CenterEnd
            EditorTextAlignment.BOTTOM -> Alignment.BottomEnd
          }
        Text(
          text = uiState.stickerOverlay.symbol,
          fontSize = MaterialTheme.typography.displaySmall.fontSize * uiState.stickerOverlay.scale.coerceIn(0.7f, 1.8f),
          modifier =
            Modifier
              .align(stickerAlignment)
              .padding(end = 68.dp, top = 56.dp, bottom = 72.dp)
              .testTag("editor_preview_sticker_overlay"),
        )
      }

      if (!showExported && uiState.captionOverlay.isVisible) {
        val bgColor =
          when (uiState.captionOverlay.style) {
            com.vynoza.app.core.studio.EditorCaptionStyle.DARK -> Color(0xCC0C0A14)
            com.vynoza.app.core.studio.EditorCaptionStyle.PURPLE -> VynozaPurplePrimary.copy(alpha = 0.88f)
            com.vynoza.app.core.studio.EditorCaptionStyle.LIGHT -> Color(0xEBFAF7FF)
          }
        val fgColor =
          when (uiState.captionOverlay.style) {
            com.vynoza.app.core.studio.EditorCaptionStyle.LIGHT -> Color(0xFF14101E)
            else -> Color.White
          }
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = bgColor,
          modifier =
            Modifier
              .align(Alignment.BottomCenter)
              .padding(start = 18.dp, end = 64.dp, bottom = 52.dp)
              .testTag("editor_preview_caption_overlay"),
        ) {
          Text(
            text = uiState.captionOverlay.text,
            color = fgColor,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          )
        }
      }

      if (playerError != null) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = VynozaObsidian.copy(alpha = 0.85f),
          modifier = Modifier.align(Alignment.Center).padding(16.dp),
        ) {
          Text(
            text = playerError.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = VynozaRoseAccent,
            modifier = Modifier.padding(10.dp),
          )
        }
      }

      // Top Left: Preview Source Badge / Toggle
      Row(
        modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(99.dp),
          color = VynozaObsidian.copy(alpha = 0.72f),
        ) {
          Text(
            text = if (showExported) "Exported MP4" else StudioEffectCatalog.findById(uiState.effectPresetId).name,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (showExported) VynozaSuccess else VynozaLavenderSoft,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
        if (!showExported && activeRecipe != null) {
          Surface(
            onClick = { onToggleTemplateSequencePreview(true) },
            shape = RoundedCornerShape(99.dp),
            color = VynozaVioletContainer.copy(alpha = 0.88f),
            modifier = Modifier.testTag("editor_recipe_badge"),
          ) {
            Text(
              text = "Full Preview (${activeRecipe.slots.size})",
              style = MaterialTheme.typography.labelSmall,
              color = Color.White,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
          }
        }
        if (exported != null) {
          Surface(
            onClick = { onToggleExportedPreview(!showExported) },
            shape = RoundedCornerShape(99.dp),
            color = VynozaVioletContainer,
            modifier = Modifier.testTag("editor_preview_mode_toggle"),
          ) {
            Text(
              text = if (showExported) "Edit Timeline" else "Preview MP4",
              style = MaterialTheme.typography.labelSmall,
              color = Color.White,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
          }
        }
      }

      // Bottom Left: Time badge
      Surface(
        shape = RoundedCornerShape(99.dp),
        color = VynozaObsidian.copy(alpha = 0.72f),
        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
      ) {
        Text(
          text = "${formatEditorMs(uiState.previewPositionMs)} / ${formatEditorMs(uiState.totalDurationMs)}",
          style = MaterialTheme.typography.labelSmall,
          color = Color.White,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
      }

      // Bottom Right: Play/Pause button (48dp touch target)
      Surface(
        onClick = onTogglePlayPause,
        shape = CircleShape,
        color = VynozaObsidian.copy(alpha = 0.74f),
        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).size(48.dp).testTag("editor_play_toggle"),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = if (uiState.isPreviewPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = if (uiState.isPreviewPlaying) "Pause preview" else "Play preview",
            tint = Color.White,
          )
        }
      }
    }

    // Interactive Seek Bar for Active Video Clip or Exported MP4
    if (isVideoSource && exoPlayer != null) {
      val minSeek = if (showExported || activeClip == null) 0f else activeClip.trimStartMs.toFloat()
      val maxSeek =
        if (showExported || activeClip == null) {
          totalClipPlayerMs.coerceAtLeast(500L).toFloat()
        } else {
          activeClip.trimEndMs.coerceAtLeast(activeClip.trimStartMs + 500L).toFloat()
        }
      val currentSeek =
        (if (showExported) uiState.previewPositionMs else (activeClip?.trimStartMs ?: 0L) + (uiState.previewPositionMs - clipStartOffsetMs).coerceAtLeast(0L))
          .toFloat()
          .coerceIn(minSeek, maxSeek)

      Slider(
        value = currentSeek,
        onValueChange = { pos ->
          exoPlayer.seekTo(pos.toLong())
          onPreviewProgressTick(
            if (showExported) pos.toLong()
            else clipStartOffsetMs + (pos.toLong() - (activeClip?.trimStartMs ?: 0L)).coerceAtLeast(0L)
          )
        },
        valueRange = minSeek..maxSeek,
        colors =
          SliderDefaults.colors(
            thumbColor = VynozaLavenderSoft,
            activeTrackColor = VynozaPurplePrimary,
            inactiveTrackColor = VynozaSurfaceHigh,
          ),
        modifier = Modifier.fillMaxWidth().testTag("editor_seek_slider"),
      )
    }
  }
}

@Composable
fun VideoEditorClipAndTrimSection(
  uiState: VideoEditorUiState,
  onSelectClip: (Int) -> Unit,
  onAddGalleryMedia: () -> Unit,
  onRemoveClip: (String) -> Unit,
  onMoveClipLeft: (Int) -> Unit,
  onMoveClipRight: (Int) -> Unit,
  onUpdateClipTrim: (String, Long, Long) -> Unit,
  onSelectEffect: (String) -> Unit,
  onRandomEffect: () -> Unit,
  onSelectTransition: (EditorTransitionStyle) -> Unit,
  onUpdateTextOverlayText: (String) -> Unit,
  onUpdateTextOverlayPosition: (EditorTextAlignment) -> Unit,
  onUpdateTextOverlayColor: (Long) -> Unit,
  onUpdateTextOverlayScale: (Float) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // Timeline Strip
    Surface(
      shape = RoundedCornerShape(18.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "Timeline (${uiState.clips.size} clips • ${formatEditorMs(uiState.totalDurationMs)})",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
          )
          OutlinedButton(
            onClick = onAddGalleryMedia,
            enabled = !uiState.isAddingMedia,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.height(36.dp).testTag("editor_add_media_button"),
          ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Add Clip", style = MaterialTheme.typography.labelMedium)
          }
        }

        LazyRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.fillMaxWidth().testTag("editor_clip_strip"),
        ) {
          itemsIndexed(uiState.clips, key = { _, clip -> clip.id }) { idx, clip ->
            val selected = idx == uiState.selectedClipIndex
            val isMissing = clip.id in uiState.missingClipIds
            Surface(
              onClick = { onSelectClip(idx) },
              shape = RoundedCornerShape(12.dp),
              color =
                when {
                  isMissing -> VynozaRoseAccent.copy(alpha = 0.20f)
                  selected -> VynozaVioletContainer
                  else -> VynozaSurfaceDeep
                },
              border =
                BorderStroke(
                  1.dp,
                  when {
                    isMissing -> VynozaRoseAccent
                    selected -> VynozaPurplePrimary
                    else -> VynozaBorderSubtle
                  },
                ),
              modifier = Modifier.testTag("editor_clip_chip_$idx"),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text(
                  text = "${idx + 1}. ${clip.displayName.take(12)} (${formatEditorMs(clip.effectiveDurationMs)})",
                  style = MaterialTheme.typography.labelMedium,
                  color = Color.White,
                )
                if (uiState.clips.size > 1 || isMissing) {
                  Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Remove ${clip.displayName}",
                    tint = VynozaTextSecondary,
                    modifier =
                      Modifier
                        .size(16.dp)
                        .clickable { onRemoveClip(clip.id) },
                  )
                }
              }
            }
          }
        }

        // Trim Active Clip
        val active = uiState.selectedClip
        if (active != null) {
          if (active.kind == EditorMediaKind.VIDEO) {
            val totalClipMs = active.durationMs.coerceAtLeast(1_000L).toFloat()
            val startF = active.trimStartMs.toFloat().coerceIn(0f, totalClipMs - 500f)
            val endF = active.trimEndMs.toFloat().coerceIn(startF + 500f, totalClipMs)
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = "Trim Start: ${formatEditorMs(active.trimStartMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = VynozaLavenderSoft,
              )
              Text(
                text = "Duration: ${formatEditorMs(active.effectiveDurationMs)}",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
              )
              Text(
                text = "Trim End: ${formatEditorMs(active.trimEndMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = VynozaLavenderSoft,
              )
            }
            RangeSlider(
              value = startF..endF,
              onValueChange = { range ->
                val s = range.start.toLong()
                val e = maxOf(s + 500L, range.endInclusive.toLong())
                onUpdateClipTrim(active.id, s, e)
              },
              valueRange = 0f..totalClipMs,
              colors =
                SliderDefaults.colors(
                  thumbColor = Color.White,
                  activeTrackColor = VynozaPurplePrimary,
                  inactiveTrackColor = VynozaSurfaceDeep,
                ),
              modifier = Modifier.fillMaxWidth().testTag("editor_trim_range_slider"),
            )
          } else {
            Text(
              text = "Photo Clip Duration: ${formatEditorMs(active.effectiveDurationMs)}",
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
        }
        // Clip Reorder Controls when multiple clips exist
        if (uiState.clips.size > 1) {
          val idx = uiState.selectedClipIndex
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Order Clip #${idx + 1}:",
              style = MaterialTheme.typography.labelSmall,
              color = VynozaTextSecondary,
              modifier = Modifier.weight(1f),
            )
            OutlinedButton(
              onClick = { onMoveClipLeft(idx) },
              enabled = idx > 0,
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
              modifier = Modifier.height(40.dp).testTag("editor_move_clip_left"),
            ) {
              Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Move clip earlier", modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text("Earlier", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
              onClick = { onMoveClipRight(idx) },
              enabled = idx < uiState.clips.lastIndex,
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
              modifier = Modifier.height(40.dp).testTag("editor_move_clip_right"),
            ) {
              Text("Later", style = MaterialTheme.typography.labelSmall)
              Spacer(modifier = Modifier.width(4.dp))
              Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Move clip later", modifier = Modifier.size(16.dp))
            }
          }
        }
      }
    }

    // Visual Filter / Effect Strip with swatches, Random Filter & Reset
    Surface(
      shape = RoundedCornerShape(18.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(18.dp))
            Text(
              text = "Filters & Effects",
              style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
              color = Color.White,
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (uiState.effectPresetId != StudioEffectCatalog.EFFECT_NONE_ID) {
              TextButton(
                onClick = { onSelectEffect(StudioEffectCatalog.EFFECT_NONE_ID) },
                modifier = Modifier.testTag("editor_reset_effect_button"),
              ) {
                Text("Reset", color = VynozaTextSecondary)
              }
            }
            OutlinedButton(
              onClick = onRandomEffect,
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
              border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f)),
              modifier = Modifier.height(38.dp).testTag("editor_random_filter_button"),
            ) {
              Icon(Icons.Rounded.Casino, contentDescription = null, modifier = Modifier.size(16.dp), tint = VynozaLavenderSoft)
              Spacer(modifier = Modifier.width(4.dp))
              Text("Random", style = MaterialTheme.typography.labelMedium, color = VynozaLavenderSoft)
            }
          }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          items(StudioEffectCatalog.presets, key = { it.id }) { preset ->
            val selected = preset.id == uiState.effectPresetId
            val accent = Color(preset.accentColorArgb)
            Surface(
              onClick = { onSelectEffect(preset.id) },
              shape = RoundedCornerShape(14.dp),
              color = if (selected) VynozaVioletContainer else VynozaSurfaceDeep,
              border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) VynozaPurplePrimary else VynozaBorderSubtle),
              modifier = Modifier.width(82.dp).testTag("editor_effect_${preset.id}"),
            ) {
              Column(
                modifier = Modifier.padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Box(
                  modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                      androidx.compose.ui.graphics.Brush.linearGradient(
                        colors = listOf(accent, accent.copy(alpha = 0.35f), VynozaObsidian)
                      )
                    ),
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

    // Clip Transitions Card
    Surface(
      shape = RoundedCornerShape(18.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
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
            val selected = uiState.transitionStyle == style
            FilterChip(
              selected = selected,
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
        Text(
          text =
            if (uiState.clips.size > 1) {
              uiState.transitionStyle.description + " (rendered on MP4 export)."
            } else {
              "Add a second clip to apply transitions between cuts on export."
            },
          style = MaterialTheme.typography.bodySmall,
          color = VynozaTextMuted,
        )
      }
    }

    // Text Overlay Card
    Surface(
      shape = RoundedCornerShape(18.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Icon(Icons.Rounded.TextFields, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(18.dp))
          Text(
            text = "Text Overlay",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
          )
        }
        OutlinedTextField(
          value = uiState.textOverlay.text,
          onValueChange = onUpdateTextOverlayText,
          placeholder = { Text("Add on-screen text (optional)...", color = VynozaTextMuted) },
          singleLine = false,
          maxLines = 3,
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
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            EditorTextAlignment.entries.forEach { pos ->
              FilterChip(
                selected = uiState.textOverlay.position == pos,
                onClick = { onUpdateTextOverlayPosition(pos) },
                label = { Text(pos.label) },
                modifier = Modifier.testTag("editor_text_pos_${pos.wireValue}"),
              )
            }
          }
          val palette = listOf(0xFFFFFFFFL, 0xFFE9D5FFL, 0xFFFDE047L, 0xFF38BDF8L, 0xFFFB7185L)
          Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            palette.forEach { argb ->
              val isSelected = uiState.textOverlay.colorArgb == argb
              Box(
                modifier = Modifier
                  .size(34.dp)
                  .clip(CircleShape)
                  .background(Color(argb))
                  .clickable { onUpdateTextOverlayColor(argb) }
                  .testTag("editor_text_color_${argb.toString(16)}"),
                contentAlignment = Alignment.Center,
              ) {
                if (isSelected) {
                  Box(
                    modifier = Modifier.size(12.dp).clip(CircleShape).background(VynozaObsidian)
                  )
                }
              }
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
              text = "Size ${(uiState.textOverlay.fontScale * 100).toInt()}%",
              style = MaterialTheme.typography.labelSmall,
              color = VynozaTextSecondary,
            )
          }
          Slider(
            value = uiState.textOverlay.fontScale,
            onValueChange = onUpdateTextOverlayScale,
            valueRange = 0.7f..1.6f,
            modifier = Modifier.fillMaxWidth().testTag("editor_text_scale_slider"),
          )
        }
      }
    }
  }
}

@Composable
fun VideoEditorAudioMixSection(
  uiState: VideoEditorUiState,
  onOpenMusicPicker: () -> Unit,
  onRemoveMusic: () -> Unit,
  onSelectSuggestedTrack: (MusicTrack) -> Unit = {},
  onOriginalVolumeChange: (Float) -> Unit,
  onMusicVolumeChange: (Float) -> Unit,
  onSyncOffsetChange: (Long) -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(20.dp))
          Text(
            text = "Audio & Music Mix",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (uiState.selectedMusic != null) {
            TextButton(
              onClick = onRemoveMusic,
              modifier = Modifier.testTag("editor_remove_music_button"),
            ) {
              Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.video_editor_remove_music))
            }
          }
          OutlinedButton(
            onClick = onOpenMusicPicker,
            border = BorderStroke(1.dp, VynozaPurplePrimary),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.height(40.dp).testTag("editor_music_picker_button"),
          ) {
            Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text =
                if (uiState.selectedMusic == null) stringResource(R.string.video_editor_add_music)
                else stringResource(R.string.video_editor_change_music),
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }
      }

      if (uiState.suggestedTracks.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "Suggested from VYNOZA Library",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = VynozaLavenderSoft,
          )
          LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().testTag("editor_suggested_music_row"),
          ) {
            items(uiState.suggestedTracks, key = { it.id }) { track ->
              val isSelected = uiState.selectedMusic?.track?.id == track.id
              FilterChip(
                selected = isSelected,
                onClick = { onSelectSuggestedTrack(track) },
                leadingIcon = {
                  Icon(
                    Icons.Rounded.MusicNote,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                },
                label = {
                  Text(
                    text = track.title.take(22),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                },
                modifier = Modifier.testTag("editor_suggested_track_${track.id}"),
              )
            }
          }
        }
      }

      // Selected Music Card + Waveform + License Guardrail
      val music = uiState.selectedMusic
      if (music != null) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border =
            BorderStroke(
              1.dp,
              if (uiState.musicLicenseDecision.canEmbed) VynozaPurplePrimary.copy(alpha = 0.5f)
              else VynozaWarning.copy(alpha = 0.7f),
            ),
          modifier = Modifier.fillMaxWidth().testTag("editor_selected_music_card"),
        ) {
          Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Box(
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(VynozaSurfaceHigh),
                contentAlignment = Alignment.Center,
              ) {
                if (!music.track.artworkUrl.isNullOrBlank()) {
                  AsyncImage(
                    model = music.track.artworkUrl,
                    contentDescription = music.track.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                  )
                } else {
                  Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = VynozaLavenderSoft)
                }
              }
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = music.track.title,
                  style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                  color = Color.White,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = "${music.track.artistName} (@${music.track.artistHandle}) • ${formatEditorMs(music.clampedStartMs)}–${formatEditorMs(music.endMs)}",
                  style = MaterialTheme.typography.bodySmall,
                  color = VynozaTextSecondary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }

            // Mini Waveform Bar Strip
            if (music.waveformAmplitudes.isNotEmpty()) {
              Canvas(
                modifier = Modifier.fillMaxWidth().height(26.dp).testTag("editor_music_mini_waveform"),
              ) {
                val bars = music.waveformAmplitudes.take(48)
                val step = size.width / bars.size.coerceAtLeast(1)
                val barW = (step * 0.6f).coerceAtLeast(2f)
                bars.forEachIndexed { idx, amp ->
                  val h = (amp.coerceIn(0.15f, 1f) * size.height)
                  val top = (size.height - h) / 2f
                  drawRoundRect(
                    color = VynozaLavenderSoft.copy(alpha = 0.85f),
                    topLeft = Offset(idx * step, top),
                    size = Size(barW, h),
                    cornerRadius = CornerRadius(4f, 4f),
                  )
                }
              }
            }

            // License & Attribution Banner
            val decision = uiState.musicLicenseDecision
            Surface(
              shape = RoundedCornerShape(10.dp),
              color =
                if (decision.canEmbed) VynozaSuccess.copy(alpha = 0.14f)
                else VynozaWarning.copy(alpha = 0.16f),
              border =
                BorderStroke(
                  1.dp,
                  if (decision.canEmbed) VynozaSuccess.copy(alpha = 0.45f)
                  else VynozaWarning.copy(alpha = 0.55f),
                ),
              modifier = Modifier.fillMaxWidth().testTag("editor_license_banner"),
            ) {
              Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Icon(
                    imageVector = if (decision.canEmbed) Icons.Rounded.VerifiedUser else Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = if (decision.canEmbed) VynozaSuccess else VynozaWarning,
                    modifier = Modifier.size(16.dp),
                  )
                  Text(
                    text = decision.badgeLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (decision.canEmbed) VynozaSuccess else VynozaWarning,
                  )
                }
                Text(
                  text = decision.explanation,
                  style = MaterialTheme.typography.bodySmall,
                  color = Color.White.copy(alpha = 0.90f),
                )
                if (decision.canEmbed && decision.attributionText.isNotBlank()) {
                  Text(
                    text = decision.attributionText,
                    style = MaterialTheme.typography.labelSmall,
                    color = VynozaLavenderSoft,
                  )
                } else if (!decision.canEmbed) {
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                      onClick = { onMusicVolumeChange(0f) },
                      modifier = Modifier.testTag("editor_mute_blocked_music_button"),
                    ) {
                      Text("Mute Music (0%)", color = VynozaLavenderSoft)
                    }
                    TextButton(
                      onClick = onRemoveMusic,
                      modifier = Modifier.testTag("editor_remove_blocked_music_button"),
                    ) {
                      Text("Remove Sound", color = VynozaRoseAccent)
                    }
                  }
                }
              }
            }
          }
        }
      }

      // Original Audio Volume Slider
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, tint = VynozaTextSecondary, modifier = Modifier.size(16.dp))
            Text(
              text = stringResource(R.string.video_editor_original_volume),
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
            )
          }
          Text(
            text = "${(uiState.audioMix.originalAudioVolume * 100).toInt()}%",
            style = MaterialTheme.typography.labelMedium,
            color = VynozaLavenderSoft,
          )
        }
        Slider(
          value = uiState.audioMix.originalAudioVolume,
          onValueChange = onOriginalVolumeChange,
          valueRange = 0f..1f,
          modifier = Modifier.fillMaxWidth().testTag("editor_original_volume_slider"),
        )
      }

      // Background Music Volume & Sync Delay Sliders
      if (music != null) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = stringResource(R.string.video_editor_music_volume),
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
            )
            Text(
              text = "${(uiState.audioMix.musicVolume * 100).toInt()}%",
              style = MaterialTheme.typography.labelMedium,
              color = VynozaLavenderSoft,
            )
          }
          Slider(
            value = uiState.audioMix.musicVolume,
            onValueChange = onMusicVolumeChange,
            valueRange = 0f..1f,
            modifier = Modifier.fillMaxWidth().testTag("editor_music_volume_slider"),
          )
        }

        val maxSyncMs = uiState.totalDurationMs.coerceIn(1_000L, 60_000L)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = stringResource(R.string.video_editor_sync_offset),
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
            )
            Text(
              text = "+${formatEditorMs(uiState.audioMix.syncOffsetMs)}",
              style = MaterialTheme.typography.labelMedium,
              color = VynozaLavenderSoft,
            )
          }
          Slider(
            value = uiState.audioMix.syncOffsetMs.toFloat().coerceIn(0f, maxSyncMs.toFloat()),
            onValueChange = { onSyncOffsetChange(it.toLong()) },
            valueRange = 0f..maxSyncMs.toFloat(),
            modifier = Modifier.fillMaxWidth().testTag("editor_sync_offset_slider"),
          )
        }
      }
    }
  }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoEditorCoverAndPublishSection(
  uiState: VideoEditorUiState,
  isBusy: Boolean,
  onUpdateCoverTimestamp: (Long) -> Unit,
  onCaptureCover: () -> Unit,
  onUpdateCaption: (String) -> Unit,
  onAddHashtag: (String) -> Unit,
  onRemoveHashtag: (String) -> Unit,
  onAddMention: (String) -> Unit,
  onRemoveMention: (String) -> Unit,
  onSelectPrivacy: (DraftPrivacy) -> Unit,
  modifier: Modifier = Modifier,
) {
  var tagDraft by remember { mutableStateOf("") }
  var mentionDraft by remember { mutableStateOf("") }

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // Cover Frame Picker
    Surface(
      shape = RoundedCornerShape(18.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = stringResource(R.string.video_editor_cover_section),
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = Color.White,
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Box(
            modifier =
              Modifier
                .size(width = 64.dp, height = 88.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(VynozaSurfaceDeep)
                .testTag("editor_cover_preview"),
            contentAlignment = Alignment.Center,
          ) {
            if (!uiState.coverFrameUriString.isNullOrBlank()) {
              AsyncImage(
                model = Uri.parse(uiState.coverFrameUriString),
                contentDescription = "Selected video cover",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
              )
            } else {
              Icon(Icons.Rounded.Image, contentDescription = null, tint = VynozaTextMuted)
            }
          }
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = "Frame time: ${formatEditorMs(uiState.coverTimestampMs)} / ${formatEditorMs(uiState.totalDurationMs)}",
              style = MaterialTheme.typography.bodySmall,
              color = VynozaTextSecondary,
            )
            Slider(
              value = uiState.coverTimestampMs.toFloat().coerceIn(0f, uiState.totalDurationMs.coerceAtLeast(500L).toFloat()),
              onValueChange = { onUpdateCoverTimestamp(it.toLong()) },
              valueRange = 0f..uiState.totalDurationMs.coerceAtLeast(500L).toFloat(),
              enabled = !isBusy,
              modifier = Modifier.fillMaxWidth().testTag("editor_cover_timestamp_slider"),
            )
            OutlinedButton(
              onClick = onCaptureCover,
              enabled = !isBusy && !uiState.isExtractingCover && uiState.clips.isNotEmpty(),
              border = BorderStroke(1.dp, VynozaPurplePrimary),
              modifier = Modifier.height(42.dp).testTag("editor_capture_cover_button"),
            ) {
              if (uiState.isExtractingCover) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              } else {
                Text(stringResource(R.string.video_editor_capture_cover))
              }
            }
          }
        }
      }
    }

    // Caption, Hashtags, Mentions & Privacy
    Surface(
      shape = RoundedCornerShape(18.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        OutlinedTextField(
          value = uiState.caption,
          onValueChange = onUpdateCaption,
          enabled = !isBusy,
          label = { Text("Caption") },
          placeholder = { Text(stringResource(R.string.create_caption_hint)) },
          supportingText = {
            Text(
              text = "Final post caption: ${uiState.composedCaption.length}/${CreateStudioDraft.MAX_FIRESTORE_CAPTION_LENGTH}",
              color =
                if (uiState.composedCaption.length >= CreateStudioDraft.MAX_FIRESTORE_CAPTION_LENGTH) {
                  VynozaWarning
                } else {
                  VynozaTextSecondary
                },
            )
          },
          maxLines = 4,
          shape = RoundedCornerShape(14.dp),
          colors =
            OutlinedTextFieldDefaults.colors(
              focusedContainerColor = VynozaSurfaceDeep,
              unfocusedContainerColor = VynozaSurfaceDeep,
              focusedBorderColor = VynozaPurplePrimary,
              unfocusedBorderColor = VynozaBorderSubtle,
            ),
          modifier = Modifier.fillMaxWidth().testTag("editor_caption_input"),
        )

        // Hashtags
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          OutlinedTextField(
            value = tagDraft,
            onValueChange = { tagDraft = it },
            enabled = !isBusy,
            label = { Text("Add #hashtag") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).testTag("editor_hashtag_input"),
          )
          Button(
            onClick = {
              onAddHashtag(tagDraft)
              tagDraft = ""
            },
            enabled = !isBusy && tagDraft.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = VynozaVioletContainer),
            modifier = Modifier.height(48.dp).testTag("editor_add_hashtag_button"),
          ) {
            Text("Add #")
          }
        }
        if (uiState.hashtags.isNotEmpty()) {
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            uiState.hashtags.forEach { tag ->
              InputChip(
                selected = true,
                onClick = { if (!isBusy) onRemoveHashtag(tag) },
                label = { Text(tag) },
                trailingIcon = {
                  Icon(Icons.Rounded.Close, contentDescription = "Remove $tag", modifier = Modifier.size(16.dp))
                },
              )
            }
          }
        }

        // Mentions
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          OutlinedTextField(
            value = mentionDraft,
            onValueChange = { mentionDraft = it },
            enabled = !isBusy,
            label = { Text("Add @mention") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).testTag("editor_mention_input"),
          )
          Button(
            onClick = {
              onAddMention(mentionDraft)
              mentionDraft = ""
            },
            enabled = !isBusy && mentionDraft.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = VynozaVioletContainer),
            modifier = Modifier.height(48.dp).testTag("editor_add_mention_button"),
          ) {
            Text("Add @")
          }
        }
        if (uiState.mentions.isNotEmpty()) {
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            uiState.mentions.forEach { mention ->
              InputChip(
                selected = true,
                onClick = { if (!isBusy) onRemoveMention(mention) },
                label = { Text(mention) },
                trailingIcon = {
                  Icon(Icons.Rounded.Close, contentDescription = "Remove $mention", modifier = Modifier.size(16.dp))
                },
              )
            }
          }
        }

        // Privacy Selector
        Text(
          text = "Visibility",
          style = MaterialTheme.typography.labelLarge,
          color = Color.White,
        )
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          DraftPrivacy.entries.forEach { option ->
            val selected = option == uiState.privacy
            FilterChip(
              selected = selected,
              enabled = !isBusy,
              onClick = { onSelectPrivacy(option) },
              leadingIcon = {
                Icon(
                  imageVector =
                    when (option) {
                      DraftPrivacy.PUBLIC -> Icons.Rounded.Public
                      DraftPrivacy.FOLLOWERS -> Icons.Rounded.Group
                      DraftPrivacy.PRIVATE -> Icons.Rounded.Lock
                    },
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
              },
              label = { Text(option.label) },
              colors =
                FilterChipDefaults.filterChipColors(
                  selectedContainerColor = VynozaVioletContainer,
                  selectedLabelColor = VynozaLavenderSoft,
                  containerColor = VynozaSurfaceDeep,
                  labelColor = VynozaTextSecondary,
                ),
              modifier = Modifier.testTag("editor_privacy_${option.firestoreValue}"),
            )
          }
        }
      }
    }
  }
}

internal fun formatEditorMs(ms: Long): String {
  val totalSeconds = (ms.coerceAtLeast(0L) / 1000L).toInt()
  val minutes = totalSeconds / 60
  val seconds = totalSeconds % 60
  return "%02d:%02d".format(minutes, seconds)
}

@Composable
fun VideoEditorVerticalToolRail(
  uiState: VideoEditorUiState,
  onSelectTool: (VideoEditorTool) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.testTag("editor_vertical_tool_rail"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    EditorRailToolItem(
      icon = Icons.Rounded.TextFields,
      label = stringResource(R.string.editor_tool_text),
      active = uiState.activeTool == VideoEditorTool.TEXT,
      hasIndicator = uiState.textOverlay.isVisible,
      onClick = { onSelectTool(VideoEditorTool.TEXT) },
      testTag = "editor_rail_text",
    )
    EditorRailToolItem(
      icon = Icons.Rounded.EmojiEmotions,
      label = stringResource(R.string.editor_tool_stickers),
      active = uiState.activeTool == VideoEditorTool.STICKERS,
      hasIndicator = uiState.stickerOverlay.isVisible,
      onClick = { onSelectTool(VideoEditorTool.STICKERS) },
      testTag = "editor_rail_stickers",
    )
    EditorRailToolItem(
      icon = Icons.Rounded.AutoAwesome,
      label = stringResource(R.string.editor_tool_effects),
      active = uiState.activeTool == VideoEditorTool.EFFECTS,
      hasIndicator = uiState.effectPresetId != StudioEffectCatalog.EFFECT_NONE_ID,
      onClick = { onSelectTool(VideoEditorTool.EFFECTS) },
      testTag = "editor_rail_effects",
    )
    EditorRailToolItem(
      icon = Icons.Rounded.FilterVintage,
      label = stringResource(R.string.editor_tool_filters),
      active = uiState.activeTool == VideoEditorTool.FILTERS,
      hasIndicator = uiState.transitionStyle != EditorTransitionStyle.NONE,
      onClick = { onSelectTool(VideoEditorTool.FILTERS) },
      testTag = "editor_rail_filters",
    )
    EditorRailToolItem(
      icon = Icons.Rounded.Mic,
      label = stringResource(R.string.editor_tool_voice),
      active = uiState.activeTool == VideoEditorTool.VOICE,
      hasIndicator = uiState.selectedMusic != null || uiState.audioMix.originalAudioVolume < 0.99f,
      onClick = { onSelectTool(VideoEditorTool.VOICE) },
      testTag = "editor_rail_voice",
    )
    EditorRailToolItem(
      icon = Icons.Rounded.ClosedCaption,
      label = stringResource(R.string.editor_tool_captions),
      active = uiState.activeTool == VideoEditorTool.CAPTIONS,
      hasIndicator = uiState.captionOverlay.isVisible,
      onClick = { onSelectTool(VideoEditorTool.CAPTIONS) },
      testTag = "editor_rail_captions",
    )
  }
}

@Composable
private fun EditorRailToolItem(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  active: Boolean,
  hasIndicator: Boolean,
  onClick: () -> Unit,
  testTag: String,
) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(14.dp),
    color = if (active) VynozaPurplePrimary.copy(alpha = 0.88f) else VynozaObsidian.copy(alpha = 0.56f),
    border =
      if (active) BorderStroke(1.dp, VynozaLavenderSoft.copy(alpha = 0.8f))
      else BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
    modifier = Modifier.size(width = 58.dp, height = 54.dp).testTag(testTag),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Icon(
          imageVector = icon,
          contentDescription = label,
          tint = Color.White,
          modifier = Modifier.size(20.dp),
        )
        Text(
          text = label,
          style = MaterialTheme.typography.labelSmall,
          color = Color.White,
          maxLines = 1,
        )
      }
      if (hasIndicator && !active) {
        Box(
          modifier =
            Modifier
              .align(Alignment.TopEnd)
              .padding(6.dp)
              .size(7.dp)
              .clip(CircleShape)
              .background(VynozaLavenderSoft),
        )
      }
    }
  }
}

@Composable
fun VideoEditorStickerPanel(
  uiState: VideoEditorUiState,
  onSelectSticker: (String) -> Unit,
  onClearSticker: () -> Unit,
  onUpdatePosition: (EditorTextAlignment) -> Unit,
  onUpdateScale: (Float) -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = modifier.fillMaxWidth().testTag("editor_sticker_panel"),
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Stickers",
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = Color.White,
        )
        if (uiState.stickerOverlay.isVisible) {
          TextButton(
            onClick = onClearSticker,
            modifier = Modifier.testTag("editor_clear_sticker_button"),
          ) {
            Text("Remove", color = VynozaRoseAccent)
          }
        }
      }
      LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(com.vynoza.app.core.studio.StudioStickerCatalog.stickers) { symbol ->
          val selected = uiState.stickerOverlay.symbol == symbol
          Surface(
            onClick = { onSelectSticker(symbol) },
            shape = RoundedCornerShape(12.dp),
            color = if (selected) VynozaVioletContainer else VynozaSurfaceDeep,
            border = BorderStroke(1.dp, if (selected) VynozaPurplePrimary else VynozaBorderSubtle),
            modifier = Modifier.size(48.dp).testTag("editor_sticker_item_$symbol"),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Text(text = symbol, style = MaterialTheme.typography.titleLarge)
            }
          }
        }
      }
      if (uiState.stickerOverlay.isVisible) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          EditorTextAlignment.entries.forEach { pos ->
            FilterChip(
              selected = uiState.stickerOverlay.position == pos,
              onClick = { onUpdatePosition(pos) },
              label = { Text(pos.label) },
              modifier = Modifier.testTag("editor_sticker_pos_${pos.wireValue}"),
            )
          }
        }
        Text(
          text = "Size ${(uiState.stickerOverlay.scale * 100).toInt()}%",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextSecondary,
        )
        Slider(
          value = uiState.stickerOverlay.scale,
          onValueChange = onUpdateScale,
          valueRange = 0.7f..1.8f,
          modifier = Modifier.fillMaxWidth().testTag("editor_sticker_scale_slider"),
        )
      }
    }
  }
}

@Composable
fun VideoEditorCaptionOverlayPanel(
  uiState: VideoEditorUiState,
  onUpdateText: (String) -> Unit,
  onUpdateStyle: (com.vynoza.app.core.studio.EditorCaptionStyle) -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = modifier.fillMaxWidth().testTag("editor_caption_overlay_panel"),
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Text(
        text = "On-Screen Subtitles",
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = Color.White,
      )
      OutlinedTextField(
        value = uiState.captionOverlay.text,
        onValueChange = onUpdateText,
        placeholder = { Text("Type subtitle text burned into video...", color = VynozaTextMuted) },
        maxLines = 3,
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
        modifier = Modifier.fillMaxWidth().testTag("editor_caption_overlay_input"),
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        com.vynoza.app.core.studio.EditorCaptionStyle.entries.forEach { style ->
          FilterChip(
            selected = uiState.captionOverlay.style == style,
            onClick = { onUpdateStyle(style) },
            label = { Text(style.label) },
            modifier = Modifier.testTag("editor_caption_style_${style.wireValue}"),
          )
        }
      }
    }
  }
}
