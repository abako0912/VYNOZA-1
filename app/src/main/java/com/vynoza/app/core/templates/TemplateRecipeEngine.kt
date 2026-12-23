package com.vynoza.app.core.templates

import com.vynoza.app.core.studio.AudioMixSettings
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.studio.EditorTextAlignment
import com.vynoza.app.core.studio.EditorTextOverlay
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.MusicTrimSelection
import kotlin.math.abs
import kotlin.math.roundToLong

data class ActiveSlotFrameState(
  val slotIndex: Int,
  val slot: TemplateRecipeSlot,
  val localTimeMs: Long,
  val progress: Float,
  val clip: EditorMediaClip?,
)

data class CompiledClipRenderSpec(
  val clip: EditorMediaClip,
  val slot: TemplateRecipeSlot,
  val resolvedEffectPresetId: String,
  val resolvedAudioVolume: Float,
  val includeOriginalAudio: Boolean,
  val fadeInTransition: TemplateTransitionType,
  val fadeInDurationMs: Long,
  val fadeOutTransition: TemplateTransitionType,
  val fadeOutDurationMs: Long,
)

data class SlotAssignmentState(
  val recipe: TemplateRecipe,
  val assignments: Map<String, EditorMediaClip> = emptyMap(),
  val textOverrides: Map<String, String> = emptyMap(),
) {
  val filledCount: Int
    get() = recipe.slots.count { assignments.containsKey(it.id) }

  val totalSlots: Int
    get() = recipe.slots.size

  val isComplete: Boolean
    get() = recipe.slots.isNotEmpty() && filledCount == totalSlots

  val missingSlots: List<TemplateRecipeSlot>
    get() = recipe.slots.filterNot { assignments.containsKey(it.id) }
}

sealed interface SlotFillResult {
  data class Updated(val state: SlotAssignmentState) : SlotFillResult
  data class Rejected(val reason: String) : SlotFillResult
}

object TemplateRecipeEngine {

  /**
   * Resolves a full v2 [TemplateRecipe] for any template record.
   * For legacy v1 templates without `recipeJson`, synthesizes a complete recipe from flat fields
   * so old templates continue to work identically in the universal engine.
   */
  fun resolveEffectiveRecipe(record: VideoTemplateRecord): TemplateRecipe {
    val decoded = record.recipe ?: TemplateRecipeCodec.decode(record.recipeJson)
    if (decoded != null && decoded.slots.isNotEmpty()) {
      return decoded.normalized()
    }
    return synthesizeLegacyRecipe(record)
  }

  fun synthesizeLegacyRecipe(record: VideoTemplateRecord): TemplateRecipe {
    val transition = TemplateTransitionType.fromLegacy(record.transitionStyle)
    val baseSlots =
      if (record.slots.isNotEmpty()) {
        record.slots.sortedBy { it.index }.mapIndexed { idx, s ->
          TemplateRecipeSlot(
            id = "legacy_slot_$idx",
            index = idx,
            mediaType = s.mediaType,
            label = s.label.ifBlank { "Clip ${idx + 1}" },
            durationMs = s.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS),
            fitMode = TemplateFitMode.CROP_FILL,
            animation =
              if (s.mediaType == TemplateSlotType.PHOTO) {
                TemplateMotionAnimation.KEN_BURNS_IN
              } else {
                TemplateMotionAnimation.NONE
              },
            transitionOut = transition,
            transitionDurationMs = if (transition == TemplateTransitionType.NONE) 0L else 350L,
            effectPresetId = "",
            audioVolume = 1f,
            muted = false,
          )
        }
      } else {
        buildList {
          var idx = 0
          repeat(record.requiredPhotoCount.coerceIn(0, MAX_RECIPE_SLOTS)) {
            val perSlot =
              (record.durationMs / (record.requiredPhotoCount + record.requiredVideoCount).coerceAtLeast(1))
                .coerceIn(1_000L, 15_000L)
            add(
              TemplateRecipeSlot(
                id = "legacy_slot_$idx",
                index = idx,
                mediaType = TemplateSlotType.PHOTO,
                label = "Photo ${it + 1}",
                durationMs = perSlot,
                fitMode = TemplateFitMode.CROP_FILL,
                animation = TemplateMotionAnimation.KEN_BURNS_IN,
                transitionOut = transition,
                transitionDurationMs = if (transition == TemplateTransitionType.NONE) 0L else 350L,
              )
            )
            idx++
          }
          repeat(record.requiredVideoCount.coerceIn(0, (MAX_RECIPE_SLOTS - idx).coerceAtLeast(0))) {
            val perSlot =
              (record.durationMs / (record.requiredPhotoCount + record.requiredVideoCount).coerceAtLeast(1))
                .coerceIn(1_000L, 15_000L)
            add(
              TemplateRecipeSlot(
                id = "legacy_slot_$idx",
                index = idx,
                mediaType = TemplateSlotType.VIDEO,
                label = "Video ${it + 1}",
                durationMs = perSlot,
                fitMode = TemplateFitMode.CROP_FILL,
                animation = TemplateMotionAnimation.NONE,
                transitionOut = transition,
                transitionDurationMs = if (transition == TemplateTransitionType.NONE) 0L else 350L,
              )
            )
            idx++
          }
          if (isEmpty()) {
            add(
              TemplateRecipeSlot(
                id = "legacy_slot_0",
                index = 0,
                mediaType = TemplateSlotType.ANY,
                label = "Clip 1",
                durationMs = record.durationMs.coerceIn(1_000L, 15_000L),
                transitionOut = TemplateTransitionType.NONE,
                transitionDurationMs = 0L,
              )
            )
          }
        }
      }

    val packedSlots = computeTimeline(baseSlots)
    val totalDur = packedSlots.sumOf { it.durationMs }.coerceAtLeast(1_000L)
    val overlays =
      if (record.textPlaceholder.isNotBlank()) {
        listOf(
          TemplateRecipeTextOverlay(
            id = "legacy_txt_0",
            text = record.textPlaceholder.trim(),
            placeholder = record.textPlaceholder.trim(),
            editable = true,
            startTimeMs = 0L,
            endTimeMs = totalDur,
            positionX = 0.5f,
            positionY = 0.78f,
            animation = TemplateTextAnimation.FADE_IN_OUT,
          )
        )
      } else {
        emptyList()
      }

    val music =
      if (record.musicStreamUrl.startsWith("https://", ignoreCase = true) || record.musicTrackId.isNotBlank()) {
        TemplateRecipeMusic(
          trackId = record.musicTrackId.ifBlank { "tpl_music_${record.templateId}" },
          title = record.musicTitle.ifBlank { "${record.name} Sound" },
          streamUrl = record.musicStreamUrl,
          volume = 0.85f,
          fadeOutMs = 400L,
        )
      } else {
        null
      }

    return TemplateRecipe(
      schemaVersion = if (record.schemaVersion >= TEMPLATE_RECIPE_SCHEMA_VERSION) TEMPLATE_RECIPE_SCHEMA_VERSION else 1,
      aspectRatio = TemplateAspectRatio.RATIO_9_16,
      slots = packedSlots,
      textOverlays = overlays,
      music = music,
      globalEffectPresetId = record.effectPresetId.ifBlank { "none" },
      originalAudioVolume = 1f,
      musicVolume = music?.volume ?: 0.85f,
      beatSyncEnabled = false,
    )
  }

  /**
   * Computes contiguous startTimeMs positions for ordered slots.
   */
  fun computeTimeline(slots: List<TemplateRecipeSlot>): List<TemplateRecipeSlot> {
    var cursorMs = 0L
    return slots.mapIndexed { idx, slot ->
      val safeDur = slot.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS)
      val out = slot.copy(index = idx, startTimeMs = cursorMs, durationMs = safeDur)
      cursorMs += safeDur
      out
    }
  }

  /**
   * Generates evenly spaced beat markers in milliseconds from a BPM value.
   */
  fun generateBeatMarkersMs(bpm: Int, totalDurationMs: Long): List<Long> {
    if (bpm !in 40..240 || totalDurationMs <= 0L) return emptyList()
    val intervalMs = (60_000.0 / bpm.toDouble()).roundToLong().coerceAtLeast(250L)
    val markers = mutableListOf<Long>()
    var t = 0L
    while (t <= totalDurationMs && markers.size < 200) {
      markers.add(t)
      t += intervalMs
    }
    return markers
  }

  /**
   * Aligns slot durations to the nearest beat marker when beat-sync is enabled.
   * Preserves slot count, order, and minimum slot duration (500ms).
   */
  fun alignSlotsToBeats(
    slots: List<TemplateRecipeSlot>,
    beatMarkersMs: List<Long>,
    bpm: Int = 0,
  ): List<TemplateRecipeSlot> {
    if (slots.isEmpty()) return emptyList()
    val rawTotal = slots.sumOf { it.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS) }
    val beats =
      beatMarkersMs
        .filter { it > 0L }
        .distinct()
        .sorted()
        .ifEmpty { generateBeatMarkersMs(bpm, rawTotal + 4_000L).filter { it > 0L } }
    if (beats.isEmpty()) return computeTimeline(slots)

    var cursorMs = 0L
    val aligned = mutableListOf<TemplateRecipeSlot>()
    for ((idx, slot) in slots.withIndex()) {
      val desiredEnd = cursorMs + slot.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS)
      val candidateBeats = beats.filter { it >= cursorMs + MIN_SLOT_DURATION_MS }
      val snappedEnd =
        candidateBeats.minByOrNull { abs(it - desiredEnd) }
          ?.coerceIn(cursorMs + MIN_SLOT_DURATION_MS, cursorMs + MAX_SLOT_DURATION_MS)
          ?: desiredEnd
      val newDur = (snappedEnd - cursorMs).coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS)
      aligned.add(slot.copy(index = idx, startTimeMs = cursorMs, durationMs = newDur))
      cursorMs += newDur
    }
    return aligned
  }

  fun isClipCompatibleWithSlot(clip: EditorMediaClip, slot: TemplateRecipeSlot): Boolean =
    when (slot.mediaType) {
      TemplateSlotType.PHOTO -> clip.kind == EditorMediaKind.PHOTO
      TemplateSlotType.VIDEO -> clip.kind == EditorMediaKind.VIDEO
      TemplateSlotType.ANY -> true
    }

  fun adjustClipForSlot(clip: EditorMediaClip, slot: TemplateRecipeSlot): EditorMediaClip {
    val safeSlotDur = slot.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS)
    return when (clip.kind) {
      EditorMediaKind.PHOTO -> {
        val dur = safeSlotDur.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS)
        clip.copy(
          durationMs = dur,
          trimStartMs = 0L,
          trimEndMs = dur,
          templateSlotId = slot.id,
        )
      }
      EditorMediaKind.VIDEO -> {
        val maxDur = clip.durationMs.coerceAtLeast(MIN_SLOT_DURATION_MS)
        val trimStart = slot.trimStartMs.coerceIn(0L, (maxDur - MIN_SLOT_DURATION_MS).coerceAtLeast(0L))
        val targetEnd = (trimStart + safeSlotDur).coerceIn(
          (trimStart + MIN_SLOT_DURATION_MS).coerceAtMost(maxDur),
          maxDur,
        )
        clip.copy(
          trimStartMs = trimStart,
          trimEndMs = targetEnd,
          templateSlotId = slot.id,
        )
      }
    }
  }

  fun fillOrReplaceSlot(
    state: SlotAssignmentState,
    slotId: String,
    clip: EditorMediaClip,
  ): SlotFillResult {
    val slot = state.recipe.slots.firstOrNull { it.id == slotId }
      ?: return SlotFillResult.Rejected("Slot not found in this template.")
    if (!isClipCompatibleWithSlot(clip, slot)) {
      return SlotFillResult.Rejected(
        "Slot \"${slot.label}\" requires a ${slot.mediaType.label.lowercase()}."
      )
    }
    val adjusted = adjustClipForSlot(clip, slot)
    return SlotFillResult.Updated(
      state.copy(assignments = state.assignments + (slot.id to adjusted))
    )
  }

  fun clearSlot(state: SlotAssignmentState, slotId: String): SlotAssignmentState =
    state.copy(assignments = state.assignments - slotId)

  fun reorderSlot(
    slots: List<TemplateRecipeSlot>,
    fromIndex: Int,
    toIndex: Int,
  ): List<TemplateRecipeSlot> {
    if (fromIndex !in slots.indices || toIndex !in slots.indices || fromIndex == toIndex) {
      return computeTimeline(slots)
    }
    val mutable = slots.toMutableList()
    val moved = mutable.removeAt(fromIndex)
    mutable.add(toIndex, moved)
    return computeTimeline(mutable)
  }

  /**
   * Fills open slots (or replaces all slots when [replaceExisting] is true) from a batch selection,
   * respecting each slot's media type and preserving slot order.
   */
  fun fillBatch(
    state: SlotAssignmentState,
    selectedClips: List<EditorMediaClip>,
    replaceExisting: Boolean = false,
  ): SlotFillResult {
    if (selectedClips.isEmpty()) return SlotFillResult.Updated(state)
    val baseMap = if (replaceExisting) emptyMap() else state.assignments
    val mutableMap = baseMap.toMutableMap()
    val remaining = selectedClips.toMutableList()

    for (slot in state.recipe.slots) {
      if (mutableMap.containsKey(slot.id)) continue
      val matchIdx = remaining.indexOfFirst { isClipCompatibleWithSlot(it, slot) }
      if (matchIdx >= 0) {
        val picked = remaining.removeAt(matchIdx)
        mutableMap[slot.id] = adjustClipForSlot(picked, slot)
      }
    }

    val updated = state.copy(assignments = mutableMap)
    if (mutableMap.size == baseMap.size) {
      val firstMissing = state.recipe.slots.firstOrNull { !baseMap.containsKey(it.id) }
      val hint =
        firstMissing?.let { "Select a ${it.mediaType.label.lowercase()} for \"${it.label}\"." }
          ?: "All slots are already filled. Tap any slot to replace it."
      return SlotFillResult.Rejected(hint)
    }
    return SlotFillResult.Updated(updated)
  }

  fun resolveActiveFrameAt(
    recipe: TemplateRecipe,
    clips: List<EditorMediaClip>,
    globalPositionMs: Long,
  ): ActiveSlotFrameState? {
    if (recipe.slots.isEmpty()) return null
    val totalDur = recipe.totalDurationMs.coerceAtLeast(MIN_SLOT_DURATION_MS)
    val safePos = ((globalPositionMs % totalDur) + totalDur) % totalDur
    var cursor = 0L
    for ((idx, slot) in recipe.slots.withIndex()) {
      val dur = slot.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS)
      if (safePos < cursor + dur || idx == recipe.slots.lastIndex) {
        val local = (safePos - cursor).coerceIn(0L, dur)
        val matchedClip = clips.firstOrNull { it.templateSlotId == slot.id } ?: clips.getOrNull(idx)
        return ActiveSlotFrameState(
          slotIndex = idx,
          slot = slot,
          localTimeMs = local,
          progress = (local.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
          clip = matchedClip,
        )
      }
      cursor += dur
    }
    return null
  }

  fun buildDraftFromRecipe(
    template: VideoTemplateRecord,
    state: SlotAssignmentState,
  ): Result<CreateStudioDraft> =
    runCatching {
      val recipe = state.recipe.normalized()
      require(recipe.slots.isNotEmpty()) { "This template has no configured media slots." }
      val missing = state.missingSlots
      require(missing.isEmpty()) {
        "Fill all ${recipe.slots.size} slots first (${missing.size} remaining)."
      }

      val orderedClips =
        recipe.slots.map { slot ->
          val assigned = state.assignments[slot.id]
            ?: error("Missing media for slot \"${slot.label}\".")
          adjustClipForSlot(assigned, slot)
        }

      val finalOverlays =
        recipe.textOverlays.map { ov ->
          val override = state.textOverrides[ov.id]
          if (ov.editable && override != null) ov.copy(text = override.trim().take(160)) else ov
        }
      val finalRecipe = recipe.copy(textOverlays = finalOverlays)

      val musicSelection =
        finalRecipe.music?.takeIf { it.hasStreamableUrl }?.let { m ->
          val track =
            MusicTrack(
              id = m.trackId.ifBlank { "tpl_music_${template.templateId}" },
              title = m.title.ifBlank { "${template.name} Sound" },
              artistName = m.artistName.ifBlank { "VYNOZA Library" },
              artistHandle = "vynoza",
              artworkUrl = template.coverImageUrl.takeIf { it.startsWith("https://") },
              durationSeconds = ((m.startOffsetMs + finalRecipe.totalDurationMs) / 1000L).toInt().coerceAtLeast(3),
              license = "VYNOZA Library License",
              isStreamable = true,
              streamUrl = m.streamUrl,
              source = MusicSource.VYNOZA_LIBRARY,
            )
          MusicTrimSelection(
            track = track,
            startMs = m.startOffsetMs.coerceAtLeast(0L),
            durationMs = finalRecipe.totalDurationMs.coerceIn(
              MusicTrimSelection.MIN_TRIM_DURATION_MS,
              MusicTrimSelection.MAX_TRIM_DURATION_MS,
            ),
          )
        }

      val primaryOverlay = finalOverlays.firstOrNull { it.displayText.isNotBlank() }
      val legacyTextOverlay =
        if (primaryOverlay != null) {
          val align =
            when {
              primaryOverlay.positionY < 0.35f -> EditorTextAlignment.TOP
              primaryOverlay.positionY > 0.65f -> EditorTextAlignment.BOTTOM
              else -> EditorTextAlignment.CENTER
            }
          EditorTextOverlay(
            text = primaryOverlay.displayText.take(120),
            colorArgb = primaryOverlay.colorArgb,
            position = align,
            fontScale = (primaryOverlay.fontSizeSp / 22f).coerceIn(0.7f, 1.6f),
          )
        } else {
          EditorTextOverlay()
        }

      CreateStudioDraft(
        title = template.name,
        clips = orderedClips,
        selectedMusic = musicSelection,
        audioMix =
          AudioMixSettings(
            originalAudioVolume = finalRecipe.originalAudioVolume,
            musicVolume = finalRecipe.music?.volume ?: finalRecipe.musicVolume,
            syncOffsetMs = 0L,
          ).normalized(),
        effectPresetId = finalRecipe.globalEffectPresetId,
        transitionStyle = finalRecipe.dominantTransitionStyle,
        textOverlay = legacyTextOverlay,
        templateId = template.templateId,
        templateRecipe = finalRecipe,
      )
    }

  fun compileClipRenderSpecs(
    clips: List<EditorMediaClip>,
    recipe: TemplateRecipe,
    originalAudioVolumeFallback: Float,
    clipHasAudioProvider: (EditorMediaClip) -> Boolean,
  ): List<CompiledClipRenderSpec> {
    val safeRecipe = recipe.normalized()
    return clips.mapIndexed { idx, clip ->
      val matchedSlot =
        safeRecipe.slots.firstOrNull { it.id == clip.templateSlotId }
          ?: safeRecipe.slots.getOrNull(idx)
          ?: TemplateRecipeSlot(
            id = "fallback_$idx",
            index = idx,
            durationMs = clip.effectiveDurationMs,
            transitionOut = TemplateTransitionType.NONE,
            transitionDurationMs = 0L,
          )
      val prevSlot = if (idx > 0) safeRecipe.slots.getOrNull(idx - 1) else null
      val fadeInType = prevSlot?.transitionOut ?: TemplateTransitionType.NONE
      val fadeInDur = if (fadeInType != TemplateTransitionType.NONE) prevSlot?.transitionDurationMs ?: 350L else 0L
      val fadeOutType = if (idx < clips.lastIndex) matchedSlot.transitionOut else TemplateTransitionType.NONE
      val fadeOutDur = if (fadeOutType != TemplateTransitionType.NONE) matchedSlot.transitionDurationMs else 0L
      val resolvedEffect =
        matchedSlot.effectPresetId.ifBlank { safeRecipe.globalEffectPresetId }
      val effectiveVol =
        if (matchedSlot.muted) 0f
        else (matchedSlot.audioVolume * originalAudioVolumeFallback).coerceIn(0f, 1f)
      val includeAudio =
        clip.kind == EditorMediaKind.VIDEO && effectiveVol > 0.001f && clipHasAudioProvider(clip)

      CompiledClipRenderSpec(
        clip = clip,
        slot = matchedSlot,
        resolvedEffectPresetId = resolvedEffect,
        resolvedAudioVolume = if (includeAudio) effectiveVol else 0f,
        includeOriginalAudio = includeAudio,
        fadeInTransition = fadeInType,
        fadeInDurationMs = fadeInDur,
        fadeOutTransition = fadeOutType,
        fadeOutDurationMs = fadeOutDur,
      )
    }
  }

  /**
   * Computes normalized frame transform values `(scaleX, scaleY, translateXNorm, translateYNorm, rotationDeg)`
   * shared identically between the live Compose preview and the Media3 OpenGL exporter.
   */
  fun evaluateSlotMotion(
    slot: TemplateRecipeSlot,
    progress: Float,
  ): SlotMotionTransform {
    val t = progress.coerceIn(0f, 1f)
    var s = slot.scale.coerceIn(0.5f, 2.5f)
    var tx = slot.positionX.coerceIn(-1f, 1f)
    var ty = slot.positionY.coerceIn(-1f, 1f)
    val rot = slot.rotationDeg.coerceIn(-180f, 180f)

    when (slot.animation) {
      TemplateMotionAnimation.NONE -> Unit
      TemplateMotionAnimation.KEN_BURNS_IN -> s *= (1f + 0.14f * t)
      TemplateMotionAnimation.KEN_BURNS_OUT -> s *= (1.14f - 0.14f * t)
      TemplateMotionAnimation.PAN_LEFT -> {
        s *= 1.12f
        tx += 0.05f - 0.10f * t
      }
      TemplateMotionAnimation.PAN_RIGHT -> {
        s *= 1.12f
        tx += -0.05f + 0.10f * t
      }
      TemplateMotionAnimation.ZOOM_PUNCH -> {
        val punch = kotlin.math.sin(t * kotlin.math.PI).toFloat()
        s *= (1f + 0.10f * punch)
      }
      TemplateMotionAnimation.FLOAT_UP -> {
        s *= 1.08f
        ty += 0.05f - 0.10f * t
      }
    }
    return SlotMotionTransform(scale = s, translateXNorm = tx, translateYNorm = ty, rotationDeg = rot)
  }

  fun buildOverlapTimeline(
    clips: List<EditorMediaClip>,
    recipe: TemplateRecipe,
    originalAudioVolumeFallback: Float = recipe.originalAudioVolume,
    clipHasAudioProvider: (EditorMediaClip) -> Boolean = { true },
    plannedDurationsOverrideMs: List<Long>? = null,
    plannedVideoTrimStartOverrideMs: List<Long>? = null,
    plannedVideoTrimEndOverrideMs: List<Long>? = null,
  ): OverlapTimelinePlan {
    val safeRecipe = recipe.normalized()
    val specs =
      compileClipRenderSpecs(
        clips = clips,
        recipe = safeRecipe,
        originalAudioVolumeFallback = originalAudioVolumeFallback,
        clipHasAudioProvider = clipHasAudioProvider,
      )
    if (specs.isEmpty()) {
      return OverlapTimelinePlan(
        scheduledClips = emptyList(),
        overlapWindows = emptyList(),
        totalDurationMs = 0L,
      )
    }

    var cursorMs = 0L
    val scheduled = mutableListOf<OverlapScheduledClip>()
    val windows = mutableListOf<OverlapTransitionWindow>()

    specs.forEachIndexed { idx, spec ->
      val baseDurMs =
        plannedDurationsOverrideMs?.getOrNull(idx)?.coerceAtLeast(MIN_SLOT_DURATION_MS)
          ?: when (spec.clip.kind) {
            EditorMediaKind.PHOTO -> spec.slot.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS)
            EditorMediaKind.VIDEO -> {
              val ts = plannedVideoTrimStartOverrideMs?.getOrNull(idx) ?: spec.clip.trimStartMs
              val te = plannedVideoTrimEndOverrideMs?.getOrNull(idx) ?: spec.clip.trimEndMs
              (te - ts).coerceAtLeast(MIN_SLOT_DURATION_MS)
            }
          }
      val baseStartMs = cursorMs
      val baseEndMs = baseStartMs + baseDurMs
      val trackIndex = idx % 2

      val hasNext = idx < specs.lastIndex
      val nextDurMs =
        if (hasNext) {
          val nextSpec = specs[idx + 1]
          plannedDurationsOverrideMs?.getOrNull(idx + 1)?.coerceAtLeast(MIN_SLOT_DURATION_MS)
            ?: when (nextSpec.clip.kind) {
              EditorMediaKind.PHOTO -> nextSpec.slot.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS)
              EditorMediaKind.VIDEO -> {
                val ts = plannedVideoTrimStartOverrideMs?.getOrNull(idx + 1) ?: nextSpec.clip.trimStartMs
                val te = plannedVideoTrimEndOverrideMs?.getOrNull(idx + 1) ?: nextSpec.clip.trimEndMs
                (te - ts).coerceAtLeast(MIN_SLOT_DURATION_MS)
              }
            }
        } else {
          0L
        }

      val requestedOut = spec.fadeOutTransition
      val rawOverlapMs =
        if (hasNext && requestedOut.supportsTrueOverlap && spec.fadeOutDurationMs > 0L) {
          val maxOverlapByClipLen = minOf(baseDurMs / 2L, nextDurMs / 2L).coerceAtLeast(0L)
          val cappedBySource =
            if (spec.clip.kind == EditorMediaKind.VIDEO) {
              val te = plannedVideoTrimEndOverrideMs?.getOrNull(idx) ?: spec.clip.trimEndMs
              val sourceTail = (spec.clip.durationMs - te).coerceAtLeast(0L)
              minOf(spec.fadeOutDurationMs, maxOverlapByClipLen, sourceTail)
            } else {
              minOf(spec.fadeOutDurationMs, maxOverlapByClipLen)
            }
          cappedBySource.coerceAtLeast(0L)
        } else {
          0L
        }

      // Only create an overlap window when >= 80ms so tiny tails fall back gracefully to single-stream cut/fade
      val effectiveOverlapMs = if (rawOverlapMs >= 80L) rawOverlapMs else 0L
      val renderEndMs = baseEndMs + effectiveOverlapMs

      scheduled.add(
        OverlapScheduledClip(
          clipIndex = idx,
          trackIndex = trackIndex,
          clip = spec.clip,
          spec = spec,
          baseStartMs = baseStartMs,
          baseDurationMs = baseDurMs,
          renderStartMs = baseStartMs,
          renderEndMs = renderEndMs,
          outgoingOverlapMs = effectiveOverlapMs,
          usesOverlapForFadeOut = effectiveOverlapMs > 0L,
        )
      )

      if (effectiveOverlapMs > 0L) {
        windows.add(
          OverlapTransitionWindow(
            boundaryIndex = idx,
            transitionType = requestedOut,
            outgoingTrackIndex = trackIndex,
            incomingTrackIndex = (idx + 1) % 2,
            startMs = baseEndMs,
            endMs = baseEndMs + effectiveOverlapMs,
            durationMs = effectiveOverlapMs,
          )
        )
      }

      cursorMs = baseEndMs
    }

    val finalScheduled =
      scheduled.mapIndexed { idx, item ->
        val incomingUsesOverlap =
          if (idx > 0) scheduled[idx - 1].usesOverlapForFadeOut else false
        item.copy(usesOverlapForFadeIn = incomingUsesOverlap)
      }

    return OverlapTimelinePlan(
      scheduledClips = finalScheduled,
      overlapWindows = windows,
      totalDurationMs = cursorMs.coerceAtLeast(MIN_SLOT_DURATION_MS),
    )
  }

  /**
   * Evaluates compositor transform + alpha for Track 0 (bottom) or Track 1 (top) at [timeMs].
   * Shared identically between the live Compose preview and Media3's DefaultVideoCompositor.
   */
  fun evaluateCompositorLayerState(
    plan: OverlapTimelinePlan,
    trackIndex: Int,
    timeMs: Long,
  ): CompositorLayerState {
    val safeTimeMs = timeMs.coerceIn(0L, plan.totalDurationMs)
    val activeWindow = plan.overlapWindows.firstOrNull { safeTimeMs >= it.startMs && safeTimeMs < it.endMs }
    if (activeWindow != null) {
      val p =
        ((safeTimeMs - activeWindow.startMs).toFloat() / activeWindow.durationMs.coerceAtLeast(1L).toFloat())
          .coerceIn(0f, 1f)
      val outgoingIsBottom = activeWindow.outgoingTrackIndex == 0
      val isBottom = trackIndex == 0

      return when (activeWindow.transitionType) {
        TemplateTransitionType.CROSS_FADE -> {
          val alpha =
            if (isBottom) {
              1f
            } else {
              if (outgoingIsBottom) p else 1f - p
            }
          CompositorLayerState(alpha = alpha, anchorXNorm = 0f, anchorYNorm = 0f, scale = 1f, isActive = true)
        }
        TemplateTransitionType.SLIDE_LEFT -> {
          val isOutgoing = trackIndex == activeWindow.outgoingTrackIndex
          val anchorX = if (isOutgoing) -2f * p else 2f * (1f - p)
          CompositorLayerState(alpha = 1f, anchorXNorm = anchorX, anchorYNorm = 0f, scale = 1f, isActive = true)
        }
        TemplateTransitionType.ZOOM_IN -> {
          val isOutgoing = trackIndex == activeWindow.outgoingTrackIndex
          val scale = if (isOutgoing) 1f + 0.24f * p else 0.74f + 0.26f * p
          val alpha =
            if (isBottom) {
              1f
            } else {
              if (outgoingIsBottom) p else 1f - p
            }
          CompositorLayerState(alpha = alpha, anchorXNorm = 0f, anchorYNorm = 0f, scale = scale, isActive = true)
        }
        TemplateTransitionType.NONE,
        TemplateTransitionType.DIP_TO_BLACK,
        TemplateTransitionType.FLASH_WHITE -> {
          val active = findClipOnTrack(plan, trackIndex, safeTimeMs) != null
          CompositorLayerState(
            alpha = if (active) 1f else 0f,
            anchorXNorm = 0f,
            anchorYNorm = 0f,
            scale = 1f,
            isActive = active,
          )
        }
      }
    }

    val activeClip = findClipOnTrack(plan, trackIndex, safeTimeMs)
    return if (activeClip != null) {
      CompositorLayerState(alpha = 1f, anchorXNorm = 0f, anchorYNorm = 0f, scale = 1f, isActive = true)
    } else {
      CompositorLayerState(alpha = 0f, anchorXNorm = 0f, anchorYNorm = 0f, scale = 1f, isActive = false)
    }
  }

  fun findClipOnTrack(
    plan: OverlapTimelinePlan,
    trackIndex: Int,
    timeMs: Long,
  ): OverlapScheduledClip? {
    val safeTimeMs = timeMs.coerceIn(0L, plan.totalDurationMs)
    val trackClips = plan.scheduledClips.filter { it.trackIndex == trackIndex }
    if (trackClips.isEmpty()) return null
    val exact = trackClips.firstOrNull { safeTimeMs >= it.renderStartMs && safeTimeMs < it.renderEndMs }
    if (exact != null) return exact
    val last = trackClips.last()
    return if (safeTimeMs >= last.renderStartMs && safeTimeMs <= last.renderEndMs && last.renderEndMs >= plan.totalDurationMs) {
      last
    } else {
      null
    }
  }

  fun validateRecipeForSave(recipe: TemplateRecipe): String? {
    if (recipe.slots.isEmpty()) return "Add at least one media slot to the template recipe."
    if (recipe.slots.size > MAX_RECIPE_SLOTS) return "Templates support up to $MAX_RECIPE_SLOTS slots."
    if (recipe.textOverlays.size > MAX_RECIPE_TEXT_OVERLAYS) {
      return "Templates support up to $MAX_RECIPE_TEXT_OVERLAYS text overlays."
    }
    if (recipe.slots.any { it.durationMs < MIN_SLOT_DURATION_MS || it.durationMs > MAX_SLOT_DURATION_MS }) {
      return "Each slot duration must be between 0.5s and 60s."
    }
    val m = recipe.music
    if (m != null && m.streamUrl.isNotBlank() && !m.streamUrl.startsWith("https://", ignoreCase = true)) {
      return "Recipe music stream URL must use HTTPS."
    }
    val encoded = TemplateRecipeCodec.encode(recipe)
    if (encoded.length > MAX_RECIPE_JSON_CHARS) {
      return "Template recipe exceeds the maximum supported size."
    }
    return null
  }
}

data class SlotMotionTransform(
  val scale: Float,
  val translateXNorm: Float,
  val translateYNorm: Float,
  val rotationDeg: Float,
)

data class OverlapScheduledClip(
  val clipIndex: Int,
  val trackIndex: Int,
  val clip: EditorMediaClip,
  val spec: CompiledClipRenderSpec,
  val baseStartMs: Long,
  val baseDurationMs: Long,
  val renderStartMs: Long,
  val renderEndMs: Long,
  val outgoingOverlapMs: Long,
  val usesOverlapForFadeOut: Boolean = false,
  val usesOverlapForFadeIn: Boolean = false,
) {
  val renderDurationMs: Long
    get() = (renderEndMs - renderStartMs).coerceAtLeast(MIN_SLOT_DURATION_MS)
}

data class OverlapTransitionWindow(
  val boundaryIndex: Int,
  val transitionType: TemplateTransitionType,
  val outgoingTrackIndex: Int,
  val incomingTrackIndex: Int,
  val startMs: Long,
  val endMs: Long,
  val durationMs: Long,
)

data class OverlapTimelinePlan(
  val scheduledClips: List<OverlapScheduledClip>,
  val overlapWindows: List<OverlapTransitionWindow>,
  val totalDurationMs: Long,
) {
  val usesDualTrackOverlap: Boolean
    get() = overlapWindows.isNotEmpty()
}

data class CompositorLayerState(
  val alpha: Float,
  val anchorXNorm: Float,
  val anchorYNorm: Float,
  val scale: Float,
  val isActive: Boolean,
)
