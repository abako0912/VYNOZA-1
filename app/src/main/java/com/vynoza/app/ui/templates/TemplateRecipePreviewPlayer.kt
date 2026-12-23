package com.vynoza.app.ui.templates

import android.net.Uri
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.templates.CompositorLayerState
import com.vynoza.app.core.templates.OverlapScheduledClip
import com.vynoza.app.core.templates.TemplateFitMode
import com.vynoza.app.core.templates.TemplateRecipe
import com.vynoza.app.core.templates.TemplateRecipeEngine
import com.vynoza.app.core.templates.TemplateRecipeTextOverlay
import com.vynoza.app.core.templates.TemplateSlotType
import com.vynoza.app.core.templates.TemplateTextAlign
import com.vynoza.app.core.templates.TemplateTextAnimation
import com.vynoza.app.core.templates.TemplateTextFontFamily
import com.vynoza.app.core.templates.TemplateTransitionType
import com.vynoza.app.data.music.ExoStudioAudioPreviewController
import com.vynoza.app.data.studio.StudioMediaProcessor
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceHigh
import com.vynoza.app.ui.theme.VynozaVioletContainer
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Live interactive preview player that executes any [TemplateRecipe] directly against
 * user-selected media clips (or labeled slot placeholders in Admin Template Manager).
 *
 * Uses the exact same dual-track overlap timeline and compositor evaluator as Media3 export
 * so `CROSS_FADE`, `SLIDE_LEFT`, and `ZOOM_IN` render two simultaneous overlapping layers.
 */
@OptIn(UnstableApi::class)
@Composable
fun TemplateRecipePreviewPlayer(
  recipe: TemplateRecipe,
  clips: List<EditorMediaClip>,
  textOverrides: Map<String, String> = emptyMap(),
  autoPlay: Boolean = true,
  enableMusicPreview: Boolean = true,
  isPlayingOverride: Boolean? = null,
  onPlayingChange: ((Boolean) -> Unit)? = null,
  onPositionChange: ((Long) -> Unit)? = null,
  fixedViewportHeight: Dp? = null,
  showControlsBadge: Boolean = true,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val safeRecipe = remember(recipe) { recipe.normalized() }
  val totalDurationMs = safeRecipe.totalDurationMs.coerceAtLeast(1_000L)

  var localIsPlaying by remember { mutableStateOf(autoPlay) }
  val isPlaying = isPlayingOverride ?: localIsPlaying
  val togglePlay = {
    val next = !isPlaying
    if (onPlayingChange != null) onPlayingChange(next) else localIsPlaying = next
  }

  var positionMs by remember(safeRecipe.slots.size) { mutableLongStateOf(0L) }

  // Synthesize lightweight placeholder clip descriptors when previewing empty slots (Admin Template Manager)
  val previewClips =
    remember(safeRecipe, clips) {
      safeRecipe.slots.mapIndexed { idx, slot ->
        clips.firstOrNull { it.templateSlotId == slot.id }
          ?: clips.getOrNull(idx)
          ?: EditorMediaClip(
            id = "placeholder_${slot.id}",
            uriString = "",
            kind =
              if (slot.mediaType == TemplateSlotType.VIDEO) EditorMediaKind.VIDEO
              else EditorMediaKind.PHOTO,
            displayName = slot.label,
            durationMs = slot.durationMs,
            trimStartMs = 0L,
            trimEndMs = slot.durationMs,
            templateSlotId = slot.id,
          )
      }
    }

  val overlapPlan =
    remember(safeRecipe, previewClips) {
      TemplateRecipeEngine.buildOverlapTimeline(
        clips = previewClips,
        recipe = safeRecipe,
        originalAudioVolumeFallback = safeRecipe.originalAudioVolume,
      )
    }

  val audioPreviewController =
    remember(context, enableMusicPreview) {
      if (enableMusicPreview) ExoStudioAudioPreviewController(context) else null
    }

  DisposableEffect(audioPreviewController) {
    onDispose { audioPreviewController?.release() }
  }

  // Timeline clock loop
  LaunchedEffect(isPlaying, overlapPlan.totalDurationMs) {
    val dur = overlapPlan.totalDurationMs.coerceAtLeast(1_000L)
    val tickMs = 40L
    while (isPlaying) {
      delay(tickMs)
      val nextPos = (positionMs + tickMs) % dur
      positionMs = nextPos
      onPositionChange?.invoke(nextPos)
    }
  }

  val safePositionMs = positionMs.coerceIn(0L, overlapPlan.totalDurationMs.coerceAtLeast(1L))
  val track0Clip =
    remember(overlapPlan, safePositionMs) {
      TemplateRecipeEngine.findClipOnTrack(overlapPlan, 0, safePositionMs)
    }
  val track1Clip =
    remember(overlapPlan, safePositionMs) {
      TemplateRecipeEngine.findClipOnTrack(overlapPlan, 1, safePositionMs)
    }
  val track0State =
    remember(overlapPlan, safePositionMs) {
      TemplateRecipeEngine.evaluateCompositorLayerState(overlapPlan, 0, safePositionMs)
    }
  val track1State =
    remember(overlapPlan, safePositionMs) {
      TemplateRecipeEngine.evaluateCompositorLayerState(overlapPlan, 1, safePositionMs)
    }

  val activePrimaryClip =
    remember(track0Clip, track1Clip, track1State, safePositionMs) {
      when {
        track1Clip != null && track1State.isActive && track1State.alpha >= 0.5f -> track1Clip
        track0Clip != null -> track0Clip
        else -> track1Clip
      }
    }

  // Sync music preview with timeline position
  LaunchedEffect(isPlaying, safePositionMs / 250L, safeRecipe.music, safeRecipe.musicVolume, audioPreviewController) {
    val ctrl = audioPreviewController ?: return@LaunchedEffect
    val music = safeRecipe.music
    if (!isPlaying || music == null || !music.hasStreamableUrl || music.volume <= 0.01f) {
      ctrl.pause()
      return@LaunchedEffect
    }
    val effectiveTotal = overlapPlan.totalDurationMs.coerceAtLeast(1_000L)
    var env = 1f
    if (music.fadeInMs > 0L && safePositionMs < music.fadeInMs) {
      env = minOf(env, (safePositionMs.toFloat() / music.fadeInMs.toFloat()).coerceIn(0f, 1f))
    }
    if (music.fadeOutMs > 0L && effectiveTotal - safePositionMs < music.fadeOutMs) {
      env = minOf(env, ((effectiveTotal - safePositionMs).toFloat() / music.fadeOutMs.toFloat()).coerceIn(0f, 1f))
    }
    ctrl.setVolume((music.volume * env).coerceIn(0f, 1f))
    val track =
      MusicTrack(
        id = music.trackId.ifBlank { "recipe_music_preview" },
        title = music.title.ifBlank { "Template Audio" },
        artistName = music.artistName,
        artistHandle = "vynoza",
        artworkUrl = null,
        durationSeconds = ((music.startOffsetMs + effectiveTotal) / 1_000L).toInt().coerceAtLeast(3),
        isStreamable = true,
        streamUrl = music.streamUrl,
        source = MusicSource.VYNOZA_LIBRARY,
      )
    val startMs = music.startOffsetMs.coerceAtLeast(0L)
    val endMs = startMs + effectiveTotal
    val st = ctrl.state.value
    if (st.activeTrackId != track.id || !st.isPlaying) {
      ctrl.playPreview(track = track, startMs = startMs, endMs = endMs)
      ctrl.seekTo(startMs + safePositionMs)
    } else if (kotlin.math.abs((st.positionMs - startMs) - safePositionMs) > 900L) {
      ctrl.seekTo(startMs + safePositionMs)
    }
  }

  Column(
    modifier = modifier.fillMaxWidth().testTag("recipe_preview_player"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    val viewportModifier =
      if (fixedViewportHeight != null) {
        Modifier
          .fillMaxWidth()
          .height(fixedViewportHeight)
          .clip(RoundedCornerShape(20.dp))
          .background(Color.Black)
          .clickable { togglePlay() }
          .testTag("recipe_preview_viewport")
      } else {
        Modifier
          .fillMaxWidth()
          .aspectRatio(safeRecipe.aspectRatio.ratioFloat)
          .clip(RoundedCornerShape(20.dp))
          .background(Color.Black)
          .clickable { togglePlay() }
          .testTag("recipe_preview_viewport")
      }

    Box(
      modifier = viewportModifier,
      contentAlignment = Alignment.Center,
    ) {
      // Constrain media frame to recipe aspect ratio inside fixed-height editor viewport
      Box(
        modifier =
          Modifier
            .aspectRatio(
              ratio = safeRecipe.aspectRatio.ratioFloat,
              matchHeightConstraintsFirst = fixedViewportHeight != null,
            )
            .background(VynozaSurfaceDeep)
            .clip(RoundedCornerShape(if (fixedViewportHeight != null) 12.dp else 20.dp)),
      ) {
        // Track 0 (Bottom Layer)
        if (track0Clip != null && track0State.isActive && track0State.alpha > 0.001f) {
          RecipePreviewMediaLayer(
            scheduled = track0Clip,
            layerState = track0State,
            globalPositionMs = safePositionMs,
            isPlaying = isPlaying,
            originalAudioVolume = safeRecipe.originalAudioVolume,
            modifier = Modifier.fillMaxSize().zIndex(0f).testTag("recipe_preview_track_0"),
          )
        }

        // Track 1 (Top Layer — enables true overlapping CROSS_FADE, SLIDE_LEFT, and ZOOM_IN)
        if (track1Clip != null && track1State.isActive && track1State.alpha > 0.001f) {
          RecipePreviewMediaLayer(
            scheduled = track1Clip,
            layerState = track1State,
            globalPositionMs = safePositionMs,
            isPlaying = isPlaying,
            originalAudioVolume = safeRecipe.originalAudioVolume,
            modifier = Modifier.fillMaxSize().zIndex(1f).testTag("recipe_preview_track_1"),
          )
        }

        // Render active timed text overlays above both video layers
        BoxWithConstraints(modifier = Modifier.fillMaxSize().zIndex(2f)) {
          val boxW = maxWidth
          val boxH = maxHeight
          safeRecipe.textOverlays.forEach { ov ->
            val effectiveText =
              if (ov.editable && textOverrides.containsKey(ov.id)) {
                textOverrides[ov.id].orEmpty().trim().ifBlank { ov.placeholder }
              } else {
                ov.displayText
              }
            if (effectiveText.isNotBlank() && safePositionMs in ov.startTimeMs..ov.endTimeMs) {
              RecipePreviewTextOverlayItem(
                overlay = ov,
                text = effectiveText,
                positionMs = safePositionMs,
                boxWidthDp = boxW.value,
                boxHeightDp = boxH.value,
              )
            }
          }
        }
      }

      if (showControlsBadge) {
        Row(
          modifier = Modifier.align(Alignment.TopStart).padding(10.dp).zIndex(3f),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          if (activePrimaryClip != null) {
            Surface(
              color = Color.Black.copy(alpha = 0.65f),
              shape = RoundedCornerShape(99.dp),
            ) {
              Text(
                text = "Slot ${activePrimaryClip.clipIndex + 1}/${safeRecipe.slots.size} • ${activePrimaryClip.spec.slot.label}",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              )
            }
          }
          if (overlapPlan.usesDualTrackOverlap) {
            Surface(
              color = VynozaVioletContainer.copy(alpha = 0.82f),
              shape = RoundedCornerShape(99.dp),
              modifier = Modifier.testTag("recipe_overlap_badge"),
            ) {
              Text(
                text = "2-Track Transitions",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
              )
            }
          }
        }
      }

      if (safeRecipe.music != null && safeRecipe.music.title.isNotBlank()) {
        Surface(
          color = Color.Black.copy(alpha = 0.65f),
          shape = RoundedCornerShape(99.dp),
          modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).zIndex(3f),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              Icons.Rounded.MusicNote,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(13.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text = safeRecipe.music.title,
              style = MaterialTheme.typography.labelSmall,
              color = Color.White,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      Surface(
        onClick = togglePlay,
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, VynozaVioletContainer),
        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).size(48.dp).zIndex(3f).testTag("recipe_preview_play_button"),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = if (isPlaying) "Pause preview" else "Play preview",
            tint = Color.White,
          )
        }
      }
    }

    // Timeline scrubber
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text = formatRecipeTime(safePositionMs),
        style = MaterialTheme.typography.labelSmall,
        color = VynozaLavenderSoft,
      )
      Slider(
        value = safePositionMs.toFloat().coerceIn(0f, overlapPlan.totalDurationMs.coerceAtLeast(totalDurationMs).toFloat()),
        onValueChange = {
          val next = it.toLong()
          positionMs = next
          onPositionChange?.invoke(next)
        },
        valueRange = 0f..overlapPlan.totalDurationMs.coerceAtLeast(1_000L).toFloat(),
        colors = SliderDefaults.colors(
          thumbColor = VynozaLavenderSoft,
          activeTrackColor = VynozaPurplePrimary,
          inactiveTrackColor = VynozaSurfaceHigh,
        ),
        modifier = Modifier.weight(1f).testTag("recipe_preview_scrubber"),
      )
      Text(
        text = formatRecipeTime(overlapPlan.totalDurationMs),
        style = MaterialTheme.typography.labelSmall,
        color = Color.White.copy(alpha = 0.7f),
      )
    }
  }
}

@OptIn(UnstableApi::class)
@Composable
private fun RecipePreviewMediaLayer(
  scheduled: OverlapScheduledClip,
  layerState: CompositorLayerState,
  globalPositionMs: Long,
  isPlaying: Boolean,
  originalAudioVolume: Float,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val slot = scheduled.spec.slot
  val clip = scheduled.clip
  val localMs = (globalPositionMs - scheduled.renderStartMs).coerceIn(0L, scheduled.renderDurationMs)
  val progress = (localMs.toFloat() / scheduled.renderDurationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
  val motion = TemplateRecipeEngine.evaluateSlotMotion(slot, progress)
  val effectId = scheduled.spec.resolvedEffectPresetId
  val colorMatrix = remember(effectId) { StudioMediaProcessor.colorMatrixForEffect(effectId) }

  // Single-stream transition effects (DIP_TO_BLACK / FLASH_WHITE) on non-overlapping boundaries
  var singleStreamDim = 1f
  var singleStreamFlash = 0f
  val maxHalf = (scheduled.renderDurationMs / 2L).coerceAtLeast(1L)
  if (!scheduled.usesOverlapForFadeIn && scheduled.spec.fadeInTransition != TemplateTransitionType.NONE && scheduled.spec.fadeInDurationMs > 0L) {
    val d = scheduled.spec.fadeInDurationMs.coerceAtMost(maxHalf)
    if (localMs < d) {
      val t = (localMs.toFloat() / d.toFloat()).coerceIn(0f, 1f)
      when (scheduled.spec.fadeInTransition) {
        TemplateTransitionType.DIP_TO_BLACK -> singleStreamDim = minOf(singleStreamDim, t)
        TemplateTransitionType.FLASH_WHITE -> singleStreamFlash = maxOf(singleStreamFlash, 1f - t)
        else -> Unit
      }
    }
  }
  val rem = (scheduled.renderDurationMs - localMs).coerceAtLeast(0L)
  if (!scheduled.usesOverlapForFadeOut && scheduled.spec.fadeOutTransition != TemplateTransitionType.NONE && scheduled.spec.fadeOutDurationMs > 0L) {
    val d = scheduled.spec.fadeOutDurationMs.coerceAtMost(maxHalf)
    if (rem < d) {
      val t = (rem.toFloat() / d.toFloat()).coerceIn(0f, 1f)
      when (scheduled.spec.fadeOutTransition) {
        TemplateTransitionType.DIP_TO_BLACK -> singleStreamDim = minOf(singleStreamDim, t)
        TemplateTransitionType.FLASH_WHITE -> singleStreamFlash = maxOf(singleStreamFlash, 1f - t)
        else -> Unit
      }
    }
  }

  val isRealVideo = clip.kind == EditorMediaKind.VIDEO && clip.uriString.isNotBlank()
  val exoPlayer =
    remember(clip.id, clip.uriString, isRealVideo) {
      if (isRealVideo) {
        runCatching {
          ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaItem(MediaItem.fromUri(Uri.parse(clip.uriString)))
            prepare()
            seekTo(clip.trimStartMs.coerceAtLeast(0L))
          }
        }.getOrNull()
      } else {
        null
      }
    }

  DisposableEffect(exoPlayer) {
    onDispose { exoPlayer?.release() }
  }

  LaunchedEffect(exoPlayer, isPlaying, slot.muted, slot.audioVolume, originalAudioVolume, layerState.alpha) {
    val p = exoPlayer ?: return@LaunchedEffect
    val slotVol =
      if (slot.muted) 0f
      else (slot.audioVolume * originalAudioVolume * layerState.alpha).coerceIn(0f, 1f)
    p.volume = slotVol
    p.playWhenReady = isPlaying
  }

  Box(
    modifier =
      modifier.graphicsLayer {
        alpha = (layerState.alpha * singleStreamDim).coerceIn(0f, 1f)
        translationX = size.width * layerState.anchorXNorm * 0.5f
        translationY = size.height * layerState.anchorYNorm * 0.5f
        scaleX = layerState.scale
        scaleY = layerState.scale
      },
  ) {
    val mediaTransform =
      Modifier
        .fillMaxSize()
        .graphicsLayer {
          scaleX = motion.scale
          scaleY = motion.scale
          rotationZ = motion.rotationDeg
          translationX = size.width * motion.translateXNorm * 0.5f
          translationY = size.height * motion.translateYNorm * 0.5f
        }

    when {
      isRealVideo && exoPlayer != null -> {
        AndroidView(
          factory = { ctx ->
            PlayerView(ctx).apply {
              useController = false
              resizeMode =
                if (slot.fitMode == TemplateFitMode.CROP_FILL) {
                  AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                } else {
                  AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
              layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
              )
              player = exoPlayer
            }
          },
          update = { it.player = exoPlayer },
          modifier = mediaTransform,
        )
      }
      clip.uriString.isNotBlank() -> {
        AsyncImage(
          model = Uri.parse(clip.uriString),
          contentDescription = slot.label,
          contentScale =
            if (slot.fitMode == TemplateFitMode.CROP_FILL) ContentScale.Crop else ContentScale.Fit,
          colorFilter = colorMatrix?.let { ColorFilter.colorMatrix(ColorMatrix(it.array)) },
          modifier = mediaTransform,
        )
      }
      else -> {
        val hueStart =
          when (scheduled.clipIndex % 4) {
            0 -> Color(0xFF4C1D95)
            1 -> Color(0xFF0F766E)
            2 -> Color(0xFF9D174D)
            else -> Color(0xFF1D4ED8)
          }
        Box(
          modifier =
            mediaTransform.background(
              Brush.verticalGradient(listOf(hueStart, VynozaObsidian))
            ),
          contentAlignment = Alignment.Center,
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector =
                if (slot.mediaType == TemplateSlotType.VIDEO) Icons.Rounded.Videocam
                else Icons.Rounded.Image,
              contentDescription = null,
              tint = Color.White.copy(alpha = 0.85f),
              modifier = Modifier.size(36.dp),
            )
            Text(
              text = "Slot ${scheduled.clipIndex + 1}: ${slot.label}",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = Color.White,
            )
            Text(
              text = "${slot.mediaType.label} • ${formatRecipeTime(slot.durationMs)} • ${slot.animation.label}",
              style = MaterialTheme.typography.labelSmall,
              color = VynozaLavenderSoft,
            )
          }
        }
      }
    }

    if (singleStreamFlash > 0.01f) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color.White.copy(alpha = singleStreamFlash.coerceIn(0f, 1f)))
      )
    }
  }
}

@Composable
private fun RecipePreviewTextOverlayItem(
  overlay: TemplateRecipeTextOverlay,
  text: String,
  positionMs: Long,
  boxWidthDp: Float,
  boxHeightDp: Float,
) {
  val localMs = (positionMs - overlay.startTimeMs).coerceAtLeast(0L)
  val remainingMs = (overlay.endTimeMs - positionMs).coerceAtLeast(0L)
  var alpha = 1f
  var scale = 1f
  var slideY = 0f
  var visibleText = text

  when (overlay.animation) {
    TemplateTextAnimation.NONE -> Unit
    TemplateTextAnimation.FADE_IN_OUT -> {
      if (localMs < 300L) alpha = (localMs / 300f).coerceIn(0f, 1f)
      if (remainingMs < 260L) alpha = minOf(alpha, (remainingMs / 260f).coerceIn(0f, 1f))
    }
    TemplateTextAnimation.SLIDE_UP -> {
      if (localMs < 300L) {
        val p = (localMs / 300f).coerceIn(0f, 1f)
        alpha = p
        slideY = (1f - p) * 20f
      }
      if (remainingMs < 260L) alpha = minOf(alpha, (remainingMs / 260f).coerceIn(0f, 1f))
    }
    TemplateTextAnimation.POP_IN -> {
      if (localMs < 300L) {
        val p = (localMs / 300f).coerceIn(0f, 1f)
        alpha = p
        scale = 0.65f + 0.42f * sin(p * Math.PI * 0.7).toFloat()
      }
      if (remainingMs < 260L) alpha = minOf(alpha, (remainingMs / 260f).coerceIn(0f, 1f))
    }
    TemplateTextAnimation.TYPEWRITER -> {
      val revealWindow = (overlay.effectiveDurationMs * 0.65f).coerceAtLeast(300f)
      val frac = (localMs.toFloat() / revealWindow).coerceIn(0f, 1f)
      val count = (text.length * frac).roundToInt().coerceIn(1, text.length)
      visibleText = text.take(count)
      if (remainingMs < 260L) alpha = (remainingMs / 260f).coerceIn(0f, 1f)
    }
  }

  val fontFamily =
    when (overlay.fontFamily) {
      TemplateTextFontFamily.SANS_BOLD,
      TemplateTextFontFamily.SANS_CLEAN -> FontFamily.SansSerif
      TemplateTextFontFamily.SERIF_EDITORIAL -> FontFamily.Serif
      TemplateTextFontFamily.MONO_TYPE -> FontFamily.Monospace
    }
  val weight =
    if (overlay.fontFamily == TemplateTextFontFamily.SANS_CLEAN) FontWeight.Normal else FontWeight.Bold
  val textAlign =
    when (overlay.alignment) {
      TemplateTextAlign.LEFT -> TextAlign.Start
      TemplateTextAlign.CENTER -> TextAlign.Center
      TemplateTextAlign.RIGHT -> TextAlign.End
    }

  val offsetX = (overlay.positionX - 0.5f) * boxWidthDp
  val offsetY = (overlay.positionY - 0.5f) * boxHeightDp + slideY
  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .graphicsLayer {
          translationX = offsetX * density
          translationY = offsetY * density
        },
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      shape = RoundedCornerShape(10.dp),
      color = Color(overlay.backgroundColorArgb),
      modifier =
        Modifier
          .alpha(alpha)
          .graphicsLayer {
            scaleX = scale
            scaleY = scale
          },
    ) {
      Text(
        text = visibleText,
        color = Color(overlay.colorArgb),
        fontFamily = fontFamily,
        fontWeight = weight,
        fontSize = (overlay.fontSizeSp * 0.78f).coerceIn(11f, 34f).sp,
        textAlign = textAlign,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
      )
    }
  }
}

fun formatRecipeTime(ms: Long): String {
  val totalTenths = (ms.coerceAtLeast(0L) / 100L)
  val secs = totalTenths / 10L
  val tenths = totalTenths % 10L
  return "${secs}.${tenths}s"
}
