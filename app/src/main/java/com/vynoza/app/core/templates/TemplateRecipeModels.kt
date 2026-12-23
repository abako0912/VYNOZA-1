package com.vynoza.app.core.templates

import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.StudioEffectCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

const val TEMPLATE_RECIPE_SCHEMA_VERSION = 2
const val MAX_RECIPE_SLOTS = 40
const val MAX_RECIPE_TEXT_OVERLAYS = 16
const val MAX_RECIPE_JSON_CHARS = 60_000
const val MIN_SLOT_DURATION_MS = 500L
const val MAX_SLOT_DURATION_MS = 60_000L

enum class TemplateAspectRatio(
  val wireValue: String,
  val label: String,
  val outputWidth: Int,
  val outputHeight: Int,
) {
  RATIO_9_16("9:16", "9:16 Vertical", 720, 1280),
  RATIO_4_5("4:5", "4:5 Portrait", 720, 900),
  RATIO_1_1("1:1", "1:1 Square", 720, 720),
  RATIO_16_9("16:9", "16:9 Landscape", 1280, 720);

  val ratioFloat: Float
    get() = outputWidth.toFloat() / outputHeight.toFloat()

  companion object {
    fun fromWire(raw: String?): TemplateAspectRatio =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: RATIO_9_16
  }
}

enum class TemplateFitMode(val wireValue: String, val label: String) {
  CROP_FILL("crop_fill", "Crop Fill"),
  FIT_CENTER("fit_center", "Fit Center");

  companion object {
    fun fromWire(raw: String?): TemplateFitMode =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: CROP_FILL
  }
}

enum class TemplateMotionAnimation(val wireValue: String, val label: String) {
  NONE("none", "Static"),
  KEN_BURNS_IN("ken_burns_in", "Zoom In"),
  KEN_BURNS_OUT("ken_burns_out", "Zoom Out"),
  PAN_LEFT("pan_left", "Pan Left"),
  PAN_RIGHT("pan_right", "Pan Right"),
  ZOOM_PUNCH("zoom_punch", "Beat Punch"),
  FLOAT_UP("float_up", "Float Up");

  companion object {
    fun fromWire(raw: String?): TemplateMotionAnimation =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: NONE
  }
}

enum class TemplateTransitionType(val wireValue: String, val label: String) {
  NONE("none", "Cut"),
  CROSS_FADE("cross_fade", "Cross Fade"),
  DIP_TO_BLACK("dip_to_black", "Dip Black"),
  SLIDE_LEFT("slide_left", "Slide Left"),
  ZOOM_IN("zoom_in", "Zoom"),
  FLASH_WHITE("flash_white", "Flash White");

  /**
   * True when the transition blends two simultaneous media streams (outgoing + incoming)
   * using dual-track compositing in both the live preview and Media3 Transformer export.
   */
  val supportsTrueOverlap: Boolean
    get() =
      when (this) {
        CROSS_FADE, SLIDE_LEFT, ZOOM_IN -> true
        NONE, DIP_TO_BLACK, FLASH_WHITE -> false
      }

  fun toLegacyTransitionStyle(): EditorTransitionStyle =
    when (this) {
      NONE -> EditorTransitionStyle.NONE
      DIP_TO_BLACK -> EditorTransitionStyle.DIP_TO_BLACK
      CROSS_FADE, SLIDE_LEFT, ZOOM_IN, FLASH_WHITE -> EditorTransitionStyle.CROSS_FADE
    }

  companion object {
    fun fromWire(raw: String?): TemplateTransitionType =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: NONE

    fun fromLegacy(style: EditorTransitionStyle): TemplateTransitionType =
      when (style) {
        EditorTransitionStyle.NONE -> NONE
        EditorTransitionStyle.CROSS_FADE -> CROSS_FADE
        EditorTransitionStyle.DIP_TO_BLACK -> DIP_TO_BLACK
      }
  }
}

enum class TemplateTextAnimation(val wireValue: String, val label: String) {
  NONE("none", "Static"),
  FADE_IN_OUT("fade_in_out", "Fade"),
  SLIDE_UP("slide_up", "Slide Up"),
  POP_IN("pop_in", "Pop In"),
  TYPEWRITER("typewriter", "Typewriter");

  companion object {
    fun fromWire(raw: String?): TemplateTextAnimation =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: FADE_IN_OUT
  }
}

enum class TemplateTextFontFamily(val wireValue: String, val label: String) {
  SANS_BOLD("sans_bold", "Bold Sans"),
  SANS_CLEAN("sans_clean", "Clean Sans"),
  SERIF_EDITORIAL("serif_editorial", "Editorial Serif"),
  MONO_TYPE("mono_type", "Typewriter");

  companion object {
    fun fromWire(raw: String?): TemplateTextFontFamily =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: SANS_BOLD
  }
}

enum class TemplateTextAlign(val wireValue: String, val label: String) {
  LEFT("left", "Left"),
  CENTER("center", "Center"),
  RIGHT("right", "Right");

  companion object {
    fun fromWire(raw: String?): TemplateTextAlign =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: CENTER
  }
}

data class TemplateRecipeSlot(
  val id: String = newSlotId(),
  val index: Int = 0,
  val mediaType: TemplateSlotType = TemplateSlotType.ANY,
  val label: String = "Clip ${index + 1}",
  val startTimeMs: Long = 0L,
  val durationMs: Long = 2_500L,
  val trimStartMs: Long = 0L,
  val fitMode: TemplateFitMode = TemplateFitMode.CROP_FILL,
  val positionX: Float = 0f,
  val positionY: Float = 0f,
  val scale: Float = 1f,
  val rotationDeg: Float = 0f,
  val animation: TemplateMotionAnimation = TemplateMotionAnimation.NONE,
  val transitionOut: TemplateTransitionType = TemplateTransitionType.CROSS_FADE,
  val transitionDurationMs: Long = 350L,
  val effectPresetId: String = "",
  val audioVolume: Float = 1f,
  val muted: Boolean = false,
) {
  val endTimeMs: Long
    get() = startTimeMs + durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS)

  fun toLegacySlot(resolvedIndex: Int = index): VideoTemplateSlot =
    VideoTemplateSlot(
      index = resolvedIndex,
      mediaType = mediaType,
      durationMs = durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS),
      label = label.trim().take(40).ifBlank { "Clip ${resolvedIndex + 1}" },
    )

  companion object {
    fun newSlotId(): String = "slot_${UUID.randomUUID().toString().replace("-", "").take(8)}"
  }
}

data class TemplateRecipeTextOverlay(
  val id: String = newOverlayId(),
  val text: String = "",
  val placeholder: String = "Your text",
  val editable: Boolean = true,
  val startTimeMs: Long = 0L,
  val endTimeMs: Long = 3_000L,
  val positionX: Float = 0.5f,
  val positionY: Float = 0.75f,
  val fontFamily: TemplateTextFontFamily = TemplateTextFontFamily.SANS_BOLD,
  val fontSizeSp: Float = 22f,
  val colorArgb: Long = 0xFFFFFFFF,
  val backgroundColorArgb: Long = 0x800C0A14,
  val alignment: TemplateTextAlign = TemplateTextAlign.CENTER,
  val animation: TemplateTextAnimation = TemplateTextAnimation.FADE_IN_OUT,
) {
  val displayText: String
    get() = text.trim().ifBlank { placeholder.trim() }

  val effectiveDurationMs: Long
    get() = (endTimeMs - startTimeMs).coerceAtLeast(300L)

  companion object {
    fun newOverlayId(): String = "txt_${UUID.randomUUID().toString().replace("-", "").take(8)}"
  }
}

data class TemplateRecipeMusic(
  val trackId: String = "",
  val title: String = "",
  val artistName: String = "VYNOZA Library",
  val streamUrl: String = "",
  val startOffsetMs: Long = 0L,
  val volume: Float = 0.85f,
  val fadeInMs: Long = 0L,
  val fadeOutMs: Long = 400L,
  val bpm: Int = 0,
  val beatMarkersMs: List<Long> = emptyList(),
) {
  val hasStreamableUrl: Boolean
    get() = streamUrl.startsWith("https://", ignoreCase = true)
}

data class TemplateRecipe(
  val schemaVersion: Int = TEMPLATE_RECIPE_SCHEMA_VERSION,
  val aspectRatio: TemplateAspectRatio = TemplateAspectRatio.RATIO_9_16,
  val outputWidth: Int = aspectRatio.outputWidth,
  val outputHeight: Int = aspectRatio.outputHeight,
  val fps: Int = 30,
  val slots: List<TemplateRecipeSlot> = emptyList(),
  val textOverlays: List<TemplateRecipeTextOverlay> = emptyList(),
  val music: TemplateRecipeMusic? = null,
  val globalEffectPresetId: String = StudioEffectCatalog.EFFECT_NONE_ID,
  val originalAudioVolume: Float = 1f,
  val musicVolume: Float = 0.85f,
  val beatSyncEnabled: Boolean = false,
) {
  val totalDurationMs: Long
    get() =
      slots.sumOf { it.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS) }
        .coerceAtLeast(MIN_SLOT_DURATION_MS)

  val requiredPhotoCount: Int
    get() = slots.count { it.mediaType == TemplateSlotType.PHOTO }

  val requiredVideoCount: Int
    get() = slots.count { it.mediaType == TemplateSlotType.VIDEO }

  val requiredAnyCount: Int
    get() = slots.count { it.mediaType == TemplateSlotType.ANY }

  val dominantTransitionStyle: EditorTransitionStyle
    get() =
      slots.firstOrNull { it.transitionOut != TemplateTransitionType.NONE }
        ?.transitionOut
        ?.toLegacyTransitionStyle()
        ?: EditorTransitionStyle.NONE

  val primaryTextPlaceholder: String
    get() =
      textOverlays.firstOrNull { it.displayText.isNotBlank() }?.displayText.orEmpty()

  fun normalized(): TemplateRecipe {
    val safeRatio = aspectRatio
    val safeWidth = outputWidth.coerceIn(360, 1920).let { if (it % 2 == 0) it else it - 1 }
    val safeHeight = outputHeight.coerceIn(360, 1920).let { if (it % 2 == 0) it else it - 1 }
    val packedSlots =
      TemplateRecipeEngine.computeTimeline(
        slots.take(MAX_RECIPE_SLOTS).mapIndexed { idx, slot ->
          slot.copy(
            id = slot.id.trim().take(40).ifBlank { "slot_$idx" },
            index = idx,
            label = slot.label.trim().take(40).ifBlank { "Clip ${idx + 1}" },
            durationMs = slot.durationMs.coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS),
            trimStartMs = slot.trimStartMs.coerceIn(0L, 120_000L),
            positionX = slot.positionX.coerceIn(-1f, 1f),
            positionY = slot.positionY.coerceIn(-1f, 1f),
            scale = slot.scale.coerceIn(0.5f, 2.5f),
            rotationDeg = slot.rotationDeg.coerceIn(-180f, 180f),
            transitionDurationMs = slot.transitionDurationMs.coerceIn(0L, 2_000L),
            effectPresetId = slot.effectPresetId.trim().take(50),
            audioVolume = slot.audioVolume.coerceIn(0f, 1f),
          )
        }
      )
    val totalDur = packedSlots.sumOf { it.durationMs }.coerceAtLeast(1_000L)
    val safeOverlays =
      textOverlays.take(MAX_RECIPE_TEXT_OVERLAYS).mapIndexed { idx, ov ->
        val start = ov.startTimeMs.coerceIn(0L, totalDur)
        val end = ov.endTimeMs.coerceIn((start + 300L).coerceAtMost(totalDur), totalDur.coerceAtLeast(start + 300L))
        ov.copy(
          id = ov.id.trim().take(40).ifBlank { "txt_$idx" },
          text = ov.text.trim().take(160),
          placeholder = ov.placeholder.trim().take(120),
          startTimeMs = start,
          endTimeMs = end,
          positionX = ov.positionX.coerceIn(0.05f, 0.95f),
          positionY = ov.positionY.coerceIn(0.05f, 0.95f),
          fontSizeSp = ov.fontSizeSp.coerceIn(12f, 56f),
        )
      }
    val safeMusic =
      music?.takeIf { it.trackId.isNotBlank() || it.streamUrl.isNotBlank() }?.let { m ->
        m.copy(
          trackId = m.trackId.trim().take(120),
          title = m.title.trim().take(120),
          artistName = m.artistName.trim().take(120),
          streamUrl = m.streamUrl.trim().take(600),
          startOffsetMs = m.startOffsetMs.coerceIn(0L, 300_000L),
          volume = m.volume.coerceIn(0f, 1f),
          fadeInMs = m.fadeInMs.coerceIn(0L, 5_000L),
          fadeOutMs = m.fadeOutMs.coerceIn(0L, 5_000L),
          bpm = if (m.bpm in 40..240) m.bpm else 0,
          beatMarkersMs = m.beatMarkersMs.filter { it in 0L..120_000L }.distinct().sorted().take(200),
        )
      }
    return copy(
      schemaVersion = TEMPLATE_RECIPE_SCHEMA_VERSION,
      aspectRatio = safeRatio,
      outputWidth = safeWidth,
      outputHeight = safeHeight,
      fps = if (fps == 24 || fps == 60) fps else 30,
      slots = packedSlots,
      textOverlays = safeOverlays,
      music = safeMusic,
      globalEffectPresetId = globalEffectPresetId.trim().take(50).ifBlank { StudioEffectCatalog.EFFECT_NONE_ID },
      originalAudioVolume = originalAudioVolume.coerceIn(0f, 1f),
      musicVolume = musicVolume.coerceIn(0f, 1f),
    )
  }
}

object TemplateRecipeCodec {
  fun encode(recipe: TemplateRecipe): String {
    val safe = recipe.normalized()
    val root = JSONObject().apply {
      put("schemaVersion", safe.schemaVersion)
      put("aspectRatio", safe.aspectRatio.wireValue)
      put("outputWidth", safe.outputWidth)
      put("outputHeight", safe.outputHeight)
      put("fps", safe.fps)
      put("globalEffectPresetId", safe.globalEffectPresetId)
      put("originalAudioVolume", safe.originalAudioVolume.toDouble())
      put("musicVolume", safe.musicVolume.toDouble())
      put("beatSyncEnabled", safe.beatSyncEnabled)

      put(
        "slots",
        JSONArray().apply {
          safe.slots.forEach { slot ->
            put(
              JSONObject().apply {
                put("id", slot.id)
                put("index", slot.index)
                put("mediaType", slot.mediaType.wireValue)
                put("label", slot.label)
                put("startTimeMs", slot.startTimeMs)
                put("durationMs", slot.durationMs)
                put("trimStartMs", slot.trimStartMs)
                put("fitMode", slot.fitMode.wireValue)
                put("positionX", slot.positionX.toDouble())
                put("positionY", slot.positionY.toDouble())
                put("scale", slot.scale.toDouble())
                put("rotationDeg", slot.rotationDeg.toDouble())
                put("animation", slot.animation.wireValue)
                put("transitionOut", slot.transitionOut.wireValue)
                put("transitionDurationMs", slot.transitionDurationMs)
                put("effectPresetId", slot.effectPresetId)
                put("audioVolume", slot.audioVolume.toDouble())
                put("muted", slot.muted)
              }
            )
          }
        },
      )

      put(
        "textOverlays",
        JSONArray().apply {
          safe.textOverlays.forEach { ov ->
            put(
              JSONObject().apply {
                put("id", ov.id)
                put("text", ov.text)
                put("placeholder", ov.placeholder)
                put("editable", ov.editable)
                put("startTimeMs", ov.startTimeMs)
                put("endTimeMs", ov.endTimeMs)
                put("positionX", ov.positionX.toDouble())
                put("positionY", ov.positionY.toDouble())
                put("fontFamily", ov.fontFamily.wireValue)
                put("fontSizeSp", ov.fontSizeSp.toDouble())
                put("colorArgb", ov.colorArgb)
                put("backgroundColorArgb", ov.backgroundColorArgb)
                put("alignment", ov.alignment.wireValue)
                put("animation", ov.animation.wireValue)
              }
            )
          }
        },
      )

      if (safe.music != null) {
        put(
          "music",
          JSONObject().apply {
            put("trackId", safe.music.trackId)
            put("title", safe.music.title)
            put("artistName", safe.music.artistName)
            put("streamUrl", safe.music.streamUrl)
            put("startOffsetMs", safe.music.startOffsetMs)
            put("volume", safe.music.volume.toDouble())
            put("fadeInMs", safe.music.fadeInMs)
            put("fadeOutMs", safe.music.fadeOutMs)
            put("bpm", safe.music.bpm)
            put("beatMarkersMs", JSONArray().apply { safe.music.beatMarkersMs.forEach { put(it) } })
          },
        )
      } else {
        put("music", JSONObject.NULL)
      }
    }
    return root.toString()
  }

  fun decode(rawJson: String?): TemplateRecipe? {
    if (rawJson.isNullOrBlank() || rawJson.length > MAX_RECIPE_JSON_CHARS) return null
    return runCatching {
      val root = JSONObject(rawJson)
      val ratio = TemplateAspectRatio.fromWire(root.optString("aspectRatio", "9:16"))
      val slotsArr = root.optJSONArray("slots") ?: JSONArray()
      val slots =
        buildList {
          for (i in 0 until slotsArr.length().coerceAtMost(MAX_RECIPE_SLOTS)) {
            val obj = slotsArr.optJSONObject(i) ?: continue
            add(
              TemplateRecipeSlot(
                id = obj.optString("id", "slot_$i").ifBlank { "slot_$i" },
                index = obj.optInt("index", i),
                mediaType = TemplateSlotType.fromWire(obj.optString("mediaType", "any")),
                label = obj.optString("label", "Clip ${i + 1}").take(40),
                startTimeMs = obj.optLong("startTimeMs", 0L).coerceAtLeast(0L),
                durationMs = obj.optLong("durationMs", 2_500L).coerceIn(MIN_SLOT_DURATION_MS, MAX_SLOT_DURATION_MS),
                trimStartMs = obj.optLong("trimStartMs", 0L).coerceAtLeast(0L),
                fitMode = TemplateFitMode.fromWire(obj.optString("fitMode", "crop_fill")),
                positionX = obj.optDouble("positionX", 0.0).toFloat(),
                positionY = obj.optDouble("positionY", 0.0).toFloat(),
                scale = obj.optDouble("scale", 1.0).toFloat(),
                rotationDeg = obj.optDouble("rotationDeg", 0.0).toFloat(),
                animation = TemplateMotionAnimation.fromWire(obj.optString("animation", "none")),
                transitionOut = TemplateTransitionType.fromWire(obj.optString("transitionOut", "none")),
                transitionDurationMs = obj.optLong("transitionDurationMs", 350L).coerceIn(0L, 2_000L),
                effectPresetId = obj.optString("effectPresetId", ""),
                audioVolume = obj.optDouble("audioVolume", 1.0).toFloat(),
                muted = obj.optBoolean("muted", false),
              )
            )
          }
        }.sortedBy { it.index }

      val overlaysArr = root.optJSONArray("textOverlays") ?: JSONArray()
      val overlays =
        buildList {
          for (i in 0 until overlaysArr.length().coerceAtMost(MAX_RECIPE_TEXT_OVERLAYS)) {
            val obj = overlaysArr.optJSONObject(i) ?: continue
            add(
              TemplateRecipeTextOverlay(
                id = obj.optString("id", "txt_$i").ifBlank { "txt_$i" },
                text = obj.optString("text", ""),
                placeholder = obj.optString("placeholder", "Your text"),
                editable = obj.optBoolean("editable", true),
                startTimeMs = obj.optLong("startTimeMs", 0L).coerceAtLeast(0L),
                endTimeMs = obj.optLong("endTimeMs", 3_000L).coerceAtLeast(300L),
                positionX = obj.optDouble("positionX", 0.5).toFloat(),
                positionY = obj.optDouble("positionY", 0.75).toFloat(),
                fontFamily = TemplateTextFontFamily.fromWire(obj.optString("fontFamily", "sans_bold")),
                fontSizeSp = obj.optDouble("fontSizeSp", 22.0).toFloat(),
                colorArgb = obj.optLong("colorArgb", 0xFFFFFFFFL),
                backgroundColorArgb = obj.optLong("backgroundColorArgb", 0x800C0A14L),
                alignment = TemplateTextAlign.fromWire(obj.optString("alignment", "center")),
                animation = TemplateTextAnimation.fromWire(obj.optString("animation", "fade_in_out")),
              )
            )
          }
        }

      val musicObj = root.optJSONObject("music")
      val music =
        musicObj?.let { m ->
          val beatsArr = m.optJSONArray("beatMarkersMs") ?: JSONArray()
          val beats =
            buildList {
              for (i in 0 until beatsArr.length().coerceAtMost(200)) {
                val b = beatsArr.optLong(i, -1L)
                if (b >= 0L) add(b)
              }
            }
          TemplateRecipeMusic(
            trackId = m.optString("trackId", ""),
            title = m.optString("title", ""),
            artistName = m.optString("artistName", "VYNOZA Library"),
            streamUrl = m.optString("streamUrl", ""),
            startOffsetMs = m.optLong("startOffsetMs", 0L).coerceAtLeast(0L),
            volume = m.optDouble("volume", 0.85).toFloat(),
            fadeInMs = m.optLong("fadeInMs", 0L).coerceAtLeast(0L),
            fadeOutMs = m.optLong("fadeOutMs", 400L).coerceAtLeast(0L),
            bpm = m.optInt("bpm", 0),
            beatMarkersMs = beats,
          )
        }

      TemplateRecipe(
        schemaVersion = root.optInt("schemaVersion", TEMPLATE_RECIPE_SCHEMA_VERSION).coerceIn(1, 2),
        aspectRatio = ratio,
        outputWidth = root.optInt("outputWidth", ratio.outputWidth),
        outputHeight = root.optInt("outputHeight", ratio.outputHeight),
        fps = root.optInt("fps", 30),
        slots = slots,
        textOverlays = overlays,
        music = music,
        globalEffectPresetId = root.optString("globalEffectPresetId", StudioEffectCatalog.EFFECT_NONE_ID),
        originalAudioVolume = root.optDouble("originalAudioVolume", 1.0).toFloat(),
        musicVolume = root.optDouble("musicVolume", 0.85).toFloat(),
        beatSyncEnabled = root.optBoolean("beatSyncEnabled", false),
      ).normalized()
    }.getOrNull()
  }
}
