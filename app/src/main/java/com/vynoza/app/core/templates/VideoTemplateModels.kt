package com.vynoza.app.core.templates

import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.StudioEffectCatalog
import org.json.JSONArray
import org.json.JSONObject

enum class VideoTemplateCategory(val wireValue: String, val label: String) {
  FOR_YOU("for_you", "For You"),
  TRENDING("trending", "Trending"),
  PHOTO_BEAT("photo_beat", "Photo Beat"),
  MEMORIES("memories", "Memories"),
  LOVE("love", "Love"),
  TRAVEL("travel", "Travel"),
  BIRTHDAY("birthday", "Birthday"),
  FRIENDS("friends", "Friends"),
  MORE("more", "More");

  companion object {
    fun fromWire(raw: String?): VideoTemplateCategory =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: FOR_YOU
  }
}

enum class VideoTemplateStatus(val wireValue: String, val label: String) {
  DRAFT("draft", "Draft"),
  PUBLISHED("published", "Published"),
  UNPUBLISHED("unpublished", "Unpublished");

  companion object {
    fun fromWire(raw: String?): VideoTemplateStatus =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: DRAFT
  }
}

enum class TemplateSlotType(val wireValue: String, val label: String) {
  PHOTO("photo", "Photo"),
  VIDEO("video", "Video"),
  ANY("any", "Photo or Video");

  companion object {
    fun fromWire(raw: String?): TemplateSlotType =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: ANY
  }
}

data class VideoTemplateSlot(
  val index: Int,
  val mediaType: TemplateSlotType = TemplateSlotType.ANY,
  val durationMs: Long = 2_500L,
  val label: String = "Clip ${index + 1}",
)

data class VideoTemplateRecord(
  val templateId: String,
  val name: String,
  val description: String = "",
  val category: VideoTemplateCategory = VideoTemplateCategory.FOR_YOU,
  val status: VideoTemplateStatus = VideoTemplateStatus.DRAFT,
  val featured: Boolean = false,
  val previewVideoUrl: String = "",
  val previewVideoPublicId: String = "",
  val coverImageUrl: String = "",
  val coverImagePublicId: String = "",
  val durationMs: Long = 5_000L,
  val requiredPhotoCount: Int = 0,
  val requiredVideoCount: Int = 0,
  val slots: List<VideoTemplateSlot> = emptyList(),
  val effectPresetId: String = StudioEffectCatalog.EFFECT_NONE_ID,
  val transitionStyle: EditorTransitionStyle = EditorTransitionStyle.NONE,
  val textPlaceholder: String = "",
  val musicTrackId: String = "",
  val musicTitle: String = "",
  val musicStreamUrl: String = "",
  val uploadedByUid: String = "",
  val createdAtMs: Long = 0L,
  val updatedAtMs: Long = 0L,
  val schemaVersion: Int = 1,
  val recipe: TemplateRecipe? = null,
) {
  val effectiveRecipe: TemplateRecipe
    get() = TemplateRecipeEngine.resolveEffectiveRecipe(this)

  val recipeJson: String
    get() = recipe?.let { TemplateRecipeCodec.encode(it) }.orEmpty()

  val totalRequiredMediaCount: Int
    get() =
      when {
        recipe != null && recipe.slots.isNotEmpty() -> recipe.slots.size
        slots.isNotEmpty() -> slots.size
        else -> (requiredPhotoCount + requiredVideoCount).coerceAtLeast(1)
      }

  val mediaRequirementSummary: String
    get() =
      when {
        requiredPhotoCount > 0 && requiredVideoCount > 0 ->
          "$requiredPhotoCount photo(s) • $requiredVideoCount video(s)"
        requiredPhotoCount > 0 -> "$requiredPhotoCount photo(s)"
        requiredVideoCount > 0 -> "$requiredVideoCount video(s)"
        slots.isNotEmpty() -> "${slots.size} clip(s)"
        recipe != null && recipe.slots.isNotEmpty() -> "${recipe.slots.size} clip(s)"
        else -> "1+ clip"
      }

  val durationSeconds: Int
    get() = (durationMs / 1000L).toInt().coerceAtLeast(1)

  val hasPlayablePreview: Boolean
    get() = previewVideoUrl.startsWith("https://", ignoreCase = true)

  val slotsJson: String
    get() = encodeTemplateSlots(slots)
}

sealed interface TemplateMediaMatchResult {
  data class Matched(val orderedClips: List<EditorMediaClip>) : TemplateMediaMatchResult
  data class Invalid(val reason: String) : TemplateMediaMatchResult
}

object VideoTemplateValidator {
  fun encodeSlots(slots: List<VideoTemplateSlot>): String = encodeTemplateSlots(slots)

  fun decodeSlots(rawJson: String?): List<VideoTemplateSlot> {
    if (rawJson.isNullOrBlank()) return emptyList()
    return runCatching {
      val array = JSONArray(rawJson)
      buildList {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          add(
            VideoTemplateSlot(
              index = obj.optInt("index", i),
              mediaType = TemplateSlotType.fromWire(obj.optString("mediaType", "any")),
              durationMs = obj.optLong("durationMs", 2_500L).coerceIn(500L, 60_000L),
              label = obj.optString("label", "Clip ${i + 1}").take(40),
            )
          )
        }
      }.sortedBy { it.index }
    }.getOrDefault(emptyList())
  }

  /**
   * Validates user-selected media against a template's exact slot count, media types, and order.
   * Never silently builds an incomplete or mismatched template video.
   */
  fun matchSelectedClipsToTemplate(
    template: VideoTemplateRecord,
    selectedClips: List<EditorMediaClip>,
  ): TemplateMediaMatchResult {
    val effectiveSlots =
      if (template.slots.isNotEmpty()) {
        template.slots.sortedBy { it.index }
      } else {
        buildList {
          var idx = 0
          repeat(template.requiredPhotoCount) {
            add(VideoTemplateSlot(idx, TemplateSlotType.PHOTO, 2_500L, "Photo ${idx + 1}"))
            idx++
          }
          repeat(template.requiredVideoCount) {
            add(VideoTemplateSlot(idx, TemplateSlotType.VIDEO, 3_000L, "Video ${idx + 1}"))
            idx++
          }
          if (isEmpty()) {
            add(VideoTemplateSlot(0, TemplateSlotType.ANY, template.durationMs.coerceIn(1_000L, 15_000L), "Clip 1"))
          }
        }
      }

    if (selectedClips.size < effectiveSlots.size) {
      return TemplateMediaMatchResult.Invalid(
        "\"${template.name}\" needs ${effectiveSlots.size} media item(s) (${template.mediaRequirementSummary}), " +
          "but you selected ${selectedClips.size}. Please select all required photos/videos."
      )
    }

    val remaining = selectedClips.toMutableList()
    val ordered = mutableListOf<EditorMediaClip>()

    for (slot in effectiveSlots) {
      val matchIdx =
        remaining.indexOfFirst { clip ->
          when (slot.mediaType) {
            TemplateSlotType.PHOTO -> clip.kind == EditorMediaKind.PHOTO
            TemplateSlotType.VIDEO -> clip.kind == EditorMediaKind.VIDEO
            TemplateSlotType.ANY -> true
          }
        }
      if (matchIdx < 0) {
        val needed = slot.mediaType.label.lowercase()
        return TemplateMediaMatchResult.Invalid(
          "\"${template.name}\" requires a $needed for slot \"${slot.label}\". " +
            "Expected ${template.mediaRequirementSummary}."
        )
      }
      val picked = remaining.removeAt(matchIdx)
      val adjusted =
        when (picked.kind) {
          EditorMediaKind.PHOTO -> {
            val dur = slot.durationMs.coerceIn(1_000L, 15_000L)
            picked.copy(durationMs = dur, trimStartMs = 0L, trimEndMs = dur)
          }
          EditorMediaKind.VIDEO -> {
            val maxDur = picked.durationMs.coerceAtLeast(500L)
            val targetEnd = slot.durationMs.coerceIn(500L, maxDur)
            picked.copy(trimStartMs = 0L, trimEndMs = targetEnd)
          }
        }
      ordered.add(adjusted)
    }

    return TemplateMediaMatchResult.Matched(ordered)
  }

  fun validateTemplateDraftForSave(
    name: String,
    requiredPhotoCount: Int,
    requiredVideoCount: Int,
    slots: List<VideoTemplateSlot>,
    previewVideoUrl: String,
    status: VideoTemplateStatus,
  ): String? {
    if (name.trim().isEmpty()) return "Template name is required."
    if (name.trim().length > 80) return "Template name must be 80 characters or fewer."
    if (requiredPhotoCount < 0 || requiredVideoCount < 0) return "Media counts cannot be negative."
    if (requiredPhotoCount + requiredVideoCount == 0 && slots.isEmpty()) {
      return "Specify at least one required photo, video, or media slot."
    }
    if (status == VideoTemplateStatus.PUBLISHED && !previewVideoUrl.startsWith("https://", ignoreCase = true)) {
      return "Upload a real MP4 preview video before publishing this template."
    }
    return null
  }
}

private fun encodeTemplateSlots(slots: List<VideoTemplateSlot>): String {
  val array = JSONArray()
  slots.sortedBy { it.index }.forEachIndexed { idx, slot ->
    array.put(
      JSONObject().apply {
        put("index", idx)
        put("mediaType", slot.mediaType.wireValue)
        put("durationMs", slot.durationMs.coerceIn(500L, 60_000L))
        put("label", slot.label.trim().take(40).ifBlank { "Clip ${idx + 1}" })
      }
    )
  }
  return array.toString()
}
