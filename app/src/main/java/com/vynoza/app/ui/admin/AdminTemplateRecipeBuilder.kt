package com.vynoza.app.ui.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.core.templates.MAX_RECIPE_SLOTS
import com.vynoza.app.core.templates.TemplateAspectRatio
import com.vynoza.app.core.templates.TemplateFitMode
import com.vynoza.app.core.templates.TemplateMotionAnimation
import com.vynoza.app.core.templates.TemplateRecipe
import com.vynoza.app.core.templates.TemplateRecipeSlot
import com.vynoza.app.core.templates.TemplateRecipeTextOverlay
import com.vynoza.app.core.templates.TemplateSlotType
import com.vynoza.app.core.templates.TemplateTextAlign
import com.vynoza.app.core.templates.TemplateTextAnimation
import com.vynoza.app.core.templates.TemplateTextFontFamily
import com.vynoza.app.core.templates.TemplateTransitionType
import com.vynoza.app.ui.templates.TemplateRecipePreviewPlayer
import com.vynoza.app.ui.templates.formatRecipeTime
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary

private val OVERLAY_COLOR_PRESETS = listOf(
  0xFFFFFFFFL to "White",
  0xFFE0AAFFL to "Violet",
  0xFFFDE047L to "Gold",
  0xFF38BDF8L to "Cyan",
  0xFFFB7185L to "Rose",
  0xFF111827L to "Ink",
)

@Composable
fun AdminTemplateRecipeBuilderSection(
  recipe: TemplateRecipe,
  libraryTracks: List<MusicTrack>,
  onUpdateRecipe: ((TemplateRecipe) -> TemplateRecipe) -> Unit,
  onAddSlot: (TemplateSlotType) -> Unit,
  onDuplicateSlot: (Int) -> Unit,
  onRemoveSlot: (Int) -> Unit,
  onMoveSlot: (Int, Int) -> Unit,
  onUpdateSlot: (Int, (TemplateRecipeSlot) -> TemplateRecipeSlot) -> Unit,
  onAddTextOverlay: () -> Unit,
  onRemoveTextOverlay: (String) -> Unit,
  onUpdateTextOverlay: (String, (TemplateRecipeTextOverlay) -> TemplateRecipeTextOverlay) -> Unit,
  onSelectMusic: (MusicTrack?) -> Unit,
  onApplyBeatSync: () -> Unit,
) {
  var showPreview by remember { mutableStateOf(true) }

  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    // Live Recipe Preview Toggle + Player
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column {
        Text(
          "Recipe Preview (Live)",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = VynozaLavenderSoft,
        )
        Text(
          "${recipe.slots.size} slots • ${recipe.aspectRatio.wireValue} • ${formatRecipeTime(recipe.totalDurationMs)} • ${recipe.fps}fps",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextSecondary,
        )
      }
      OutlinedButton(
        onClick = { showPreview = !showPreview },
        modifier = Modifier.height(48.dp).testTag("admin_recipe_toggle_preview"),
      ) {
        Text(if (showPreview) "Hide Preview" else "Preview Recipe")
      }
    }

    if (showPreview) {
      Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        TemplateRecipePreviewPlayer(
          recipe = recipe,
          clips = emptyList(),
          autoPlay = true,
          enableMusicPreview = true,
          modifier = Modifier.widthIn(max = 220.dp),
        )
      }
    }

    // Output Aspect Ratio & FPS
    Text("Output Aspect Ratio & Frame Rate", style = MaterialTheme.typography.labelLarge, color = VynozaLavenderSoft)
    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      TemplateAspectRatio.entries.forEach { ratio ->
        FilterChip(
          selected = recipe.aspectRatio == ratio,
          onClick = {
            onUpdateRecipe {
              it.copy(
                aspectRatio = ratio,
                outputWidth = ratio.outputWidth,
                outputHeight = ratio.outputHeight,
              )
            }
          },
          label = { Text(ratio.label) },
        )
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      listOf(24, 30, 60).forEach { fps ->
        FilterChip(
          selected = recipe.fps == fps,
          onClick = { onUpdateRecipe { it.copy(fps = fps) } },
          label = { Text("${fps} fps") },
        )
      }
    }

    // Global Filter / Effect
    Text("Global Filter / Effect", style = MaterialTheme.typography.labelLarge, color = VynozaLavenderSoft)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      items(StudioEffectCatalog.presets, key = { it.id }) { preset ->
        FilterChip(
          selected = recipe.globalEffectPresetId == preset.id,
          onClick = { onUpdateRecipe { it.copy(globalEffectPresetId = preset.id) } },
          label = { Text(preset.name) },
        )
      }
    }

    // Music, Volumes & Beat Sync
    Text("Music & Audio Timing", style = MaterialTheme.typography.labelLarge, color = VynozaLavenderSoft)
    if (libraryTracks.isNotEmpty()) {
      LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
          FilterChip(
            selected = recipe.music == null,
            onClick = { onSelectMusic(null) },
            label = { Text("No Music") },
          )
        }
        items(libraryTracks, key = { it.id }) { track ->
          FilterChip(
            selected = recipe.music?.trackId == track.id,
            onClick = { onSelectMusic(track) },
            label = { Text(track.title.take(20)) },
          )
        }
      }
    }
    Surface(
      shape = RoundedCornerShape(14.dp),
      color = VynozaSurfaceDeep,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          "Original Clip Audio: ${(recipe.originalAudioVolume * 100).toInt()}%",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextPrimary,
        )
        Slider(
          value = recipe.originalAudioVolume,
          onValueChange = { v -> onUpdateRecipe { it.copy(originalAudioVolume = v) } },
        )
        val music = recipe.music
        if (music != null) {
          Text(
            "Music Volume: ${(music.volume * 100).toInt()}% • Start Offset: ${formatRecipeTime(music.startOffsetMs)}",
            style = MaterialTheme.typography.labelSmall,
            color = VynozaTextPrimary,
          )
          Slider(
            value = music.volume,
            onValueChange = { v -> onUpdateRecipe { it.copy(music = music.copy(volume = v), musicVolume = v) } },
          )
          Slider(
            value = (music.startOffsetMs / 1_000f).coerceIn(0f, 60f),
            valueRange = 0f..60f,
            onValueChange = { sec ->
              onUpdateRecipe { it.copy(music = music.copy(startOffsetMs = (sec * 1_000f).toLong())) }
            },
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            OutlinedTextField(
              value = if (music.bpm > 0) music.bpm.toString() else "",
              onValueChange = { raw ->
                val parsed = raw.filter { it.isDigit() }.toIntOrNull() ?: 0
                onUpdateRecipe { it.copy(music = music.copy(bpm = parsed.coerceIn(0, 240))) }
              },
              label = { Text("BPM") },
              singleLine = true,
              modifier = Modifier.width(96.dp),
            )
            OutlinedButton(
              onClick = onApplyBeatSync,
              enabled = music.bpm in 40..240,
              modifier = Modifier.height(48.dp).weight(1f).testTag("admin_recipe_beat_sync_button"),
            ) {
              Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Snap Slots to Beat", maxLines = 1)
            }
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              "Fade In: ${music.fadeInMs}ms",
              style = MaterialTheme.typography.labelSmall,
              color = VynozaTextSecondary,
            )
            Text(
              "Fade Out: ${music.fadeOutMs}ms",
              style = MaterialTheme.typography.labelSmall,
              color = VynozaTextSecondary,
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Slider(
              value = music.fadeInMs.toFloat(),
              valueRange = 0f..2_500f,
              onValueChange = { v -> onUpdateRecipe { it.copy(music = music.copy(fadeInMs = v.toLong())) } },
              modifier = Modifier.weight(1f),
            )
            Slider(
              value = music.fadeOutMs.toFloat(),
              valueRange = 0f..2_500f,
              onValueChange = { v -> onUpdateRecipe { it.copy(music = music.copy(fadeOutMs = v.toLong())) } },
              modifier = Modifier.weight(1f),
            )
          }
        }
      }
    }

    // Slot Builder Header
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        "Media Slots (${recipe.slots.size}/$MAX_RECIPE_SLOTS)",
        style = MaterialTheme.typography.labelLarge,
        color = VynozaLavenderSoft,
      )
      Text(
        "Total ${formatRecipeTime(recipe.totalDurationMs)}",
        style = MaterialTheme.typography.labelSmall,
        color = VynozaTextSecondary,
      )
    }
    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      OutlinedButton(
        onClick = { onAddSlot(TemplateSlotType.PHOTO) },
        modifier = Modifier.height(48.dp).testTag("admin_add_photo_slot"),
      ) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text("Photo Slot")
      }
      OutlinedButton(
        onClick = { onAddSlot(TemplateSlotType.VIDEO) },
        modifier = Modifier.height(48.dp).testTag("admin_add_video_slot"),
      ) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text("Video Slot")
      }
      OutlinedButton(
        onClick = { onAddSlot(TemplateSlotType.ANY) },
        modifier = Modifier.height(48.dp).testTag("admin_add_any_slot"),
      ) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text("Any Media")
      }
    }

    recipe.slots.forEachIndexed { idx, slot ->
      AdminRecipeSlotEditorCard(
        index = idx,
        total = recipe.slots.size,
        slot = slot,
        onMoveUp = { onMoveSlot(idx, idx - 1) },
        onMoveDown = { onMoveSlot(idx, idx + 1) },
        onDuplicate = { onDuplicateSlot(idx) },
        onDelete = { onRemoveSlot(idx) },
        onUpdate = { transform -> onUpdateSlot(idx, transform) },
      )
    }

    // Text Overlay Builder
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        "Timed Text Overlays (${recipe.textOverlays.size})",
        style = MaterialTheme.typography.labelLarge,
        color = VynozaLavenderSoft,
      )
      OutlinedButton(
        onClick = onAddTextOverlay,
        modifier = Modifier.height(48.dp).testTag("admin_add_text_overlay"),
      ) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text("Add Text")
      }
    }

    recipe.textOverlays.forEach { ov ->
      AdminRecipeTextOverlayCard(
        overlay = ov,
        totalDurationMs = recipe.totalDurationMs,
        onUpdate = { transform -> onUpdateTextOverlay(ov.id, transform) },
        onDelete = { onRemoveTextOverlay(ov.id) },
      )
    }
  }
}

@Composable
private fun AdminRecipeSlotEditorCard(
  index: Int,
  total: Int,
  slot: TemplateRecipeSlot,
  onMoveUp: () -> Unit,
  onMoveDown: () -> Unit,
  onDuplicate: () -> Unit,
  onDelete: () -> Unit,
  onUpdate: ((TemplateRecipeSlot) -> TemplateRecipeSlot) -> Unit,
) {
  var expanded by remember(slot.id) { mutableStateOf(index < 2) }

  Surface(
    shape = RoundedCornerShape(14.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth().testTag("admin_slot_card_$index"),
  ) {
    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            "${index + 1}. ${slot.label} (${slot.mediaType.label})",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = VynozaTextPrimary,
          )
          Text(
            "${formatRecipeTime(slot.startTimeMs)}–${formatRecipeTime(slot.endTimeMs)} • ${slot.animation.label} • Out: ${slot.transitionOut.label}",
            style = MaterialTheme.typography.labelSmall,
            color = VynozaLavenderSoft,
          )
        }
        IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(48.dp)) {
          Icon(
            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = "Toggle slot settings",
            tint = VynozaTextSecondary,
          )
        }
      }

      if (expanded) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = onMoveUp, enabled = index > 0, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up", tint = VynozaTextPrimary)
          }
          IconButton(onClick = onMoveDown, enabled = index < total - 1, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down", tint = VynozaTextPrimary)
          }
          IconButton(onClick = onDuplicate, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = "Duplicate slot", tint = VynozaLavenderSoft)
          }
          Spacer(modifier = Modifier.weight(1f))
          IconButton(onClick = onDelete, enabled = total > 1, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.Delete, contentDescription = "Remove slot", tint = VynozaError)
          }
        }

        OutlinedTextField(
          value = slot.label,
          onValueChange = { v -> onUpdate { it.copy(label = v.take(40)) } },
          label = { Text("Slot Label") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          TemplateSlotType.entries.forEach { t ->
            FilterChip(
              selected = slot.mediaType == t,
              onClick = { onUpdate { it.copy(mediaType = t) } },
              label = { Text(t.label) },
            )
          }
        }

        Text(
          "Duration: ${formatRecipeTime(slot.durationMs)}",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextSecondary,
        )
        Slider(
          value = (slot.durationMs / 1000f).coerceIn(0.5f, 15f),
          valueRange = 0.5f..15f,
          onValueChange = { sec -> onUpdate { it.copy(durationMs = (sec * 1_000f).toLong()) } },
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          TemplateFitMode.entries.forEach { mode ->
            FilterChip(
              selected = slot.fitMode == mode,
              onClick = { onUpdate { it.copy(fitMode = mode) } },
              label = { Text(mode.label) },
            )
          }
        }

        Text(
          "Scale: ${String.format("%.2f", slot.scale)}x • X: ${String.format("%.2f", slot.positionX)} • Y: ${String.format("%.2f", slot.positionY)}",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Slider(
            value = slot.scale,
            valueRange = 0.6f..2.0f,
            onValueChange = { v -> onUpdate { it.copy(scale = v) } },
            modifier = Modifier.weight(1f),
          )
          Slider(
            value = slot.positionX,
            valueRange = -0.6f..0.6f,
            onValueChange = { v -> onUpdate { it.copy(positionX = v) } },
            modifier = Modifier.weight(1f),
          )
          Slider(
            value = slot.positionY,
            valueRange = -0.6f..0.6f,
            onValueChange = { v -> onUpdate { it.copy(positionY = v) } },
            modifier = Modifier.weight(1f),
          )
        }

        Text("Motion Animation", style = MaterialTheme.typography.labelSmall, color = VynozaLavenderSoft)
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          TemplateMotionAnimation.entries.forEach { anim ->
            FilterChip(
              selected = slot.animation == anim,
              onClick = { onUpdate { it.copy(animation = anim) } },
              label = { Text(anim.label) },
            )
          }
        }

        Text("Transition Out (${slot.transitionDurationMs}ms)", style = MaterialTheme.typography.labelSmall, color = VynozaLavenderSoft)
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          TemplateTransitionType.entries.forEach { tr ->
            FilterChip(
              selected = slot.transitionOut == tr,
              onClick = { onUpdate { it.copy(transitionOut = tr) } },
              label = { Text(tr.label) },
            )
          }
        }

        Text("Slot Effect Override", style = MaterialTheme.typography.labelSmall, color = VynozaLavenderSoft)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          item {
            FilterChip(
              selected = slot.effectPresetId.isBlank(),
              onClick = { onUpdate { it.copy(effectPresetId = "") } },
              label = { Text("Use Global") },
            )
          }
          items(StudioEffectCatalog.presets, key = { it.id }) { preset ->
            FilterChip(
              selected = slot.effectPresetId == preset.id,
              onClick = { onUpdate { it.copy(effectPresetId = preset.id) } },
              label = { Text(preset.name) },
            )
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Mute Slot Audio", style = MaterialTheme.typography.bodySmall, color = VynozaTextPrimary)
          Switch(
            checked = slot.muted,
            onCheckedChange = { m -> onUpdate { it.copy(muted = m) } },
          )
        }
      }
    }
  }
}

@Composable
private fun AdminRecipeTextOverlayCard(
  overlay: TemplateRecipeTextOverlay,
  totalDurationMs: Long,
  onUpdate: ((TemplateRecipeTextOverlay) -> TemplateRecipeTextOverlay) -> Unit,
  onDelete: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          overlay.displayText.ifBlank { "Text Overlay" }.take(28),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          color = VynozaTextPrimary,
          modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
          Icon(Icons.Rounded.Delete, contentDescription = "Remove text overlay", tint = VynozaError)
        }
      }
      OutlinedTextField(
        value = overlay.placeholder,
        onValueChange = { v -> onUpdate { it.copy(placeholder = v.take(120)) } },
        label = { Text("Placeholder / Default Copy") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("User Editable", style = MaterialTheme.typography.bodySmall, color = VynozaTextPrimary)
        Switch(
          checked = overlay.editable,
          onCheckedChange = { e -> onUpdate { it.copy(editable = e) } },
        )
      }
      Text(
        "Timing: ${formatRecipeTime(overlay.startTimeMs)} – ${formatRecipeTime(overlay.endTimeMs)}",
        style = MaterialTheme.typography.labelSmall,
        color = VynozaLavenderSoft,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Slider(
          value = overlay.startTimeMs.toFloat().coerceIn(0f, totalDurationMs.toFloat()),
          valueRange = 0f..totalDurationMs.toFloat().coerceAtLeast(1_000f),
          onValueChange = { v -> onUpdate { it.copy(startTimeMs = v.toLong()) } },
          modifier = Modifier.weight(1f),
        )
        Slider(
          value = overlay.endTimeMs.toFloat().coerceIn(300f, totalDurationMs.toFloat().coerceAtLeast(300f)),
          valueRange = 300f..totalDurationMs.toFloat().coerceAtLeast(1_000f),
          onValueChange = { v -> onUpdate { it.copy(endTimeMs = v.toLong()) } },
          modifier = Modifier.weight(1f),
        )
      }
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        TemplateTextFontFamily.entries.forEach { font ->
          FilterChip(
            selected = overlay.fontFamily == font,
            onClick = { onUpdate { it.copy(fontFamily = font) } },
            label = { Text(font.label) },
          )
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        TemplateTextAnimation.entries.forEach { anim ->
          FilterChip(
            selected = overlay.animation == anim,
            onClick = { onUpdate { it.copy(animation = anim) } },
            label = { Text(anim.label) },
          )
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TemplateTextAlign.entries.forEach { al ->
          FilterChip(
            selected = overlay.alignment == al,
            onClick = { onUpdate { it.copy(alignment = al) } },
            label = { Text(al.label) },
          )
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        OVERLAY_COLOR_PRESETS.forEach { (argb, label) ->
          FilterChip(
            selected = overlay.colorArgb == argb,
            onClick = { onUpdate { it.copy(colorArgb = argb) } },
            label = { Text(label) },
          )
        }
      }
      Text(
        "Size: ${overlay.fontSizeSp.toInt()}sp • Pos X: ${(overlay.positionX * 100).toInt()}% • Y: ${(overlay.positionY * 100).toInt()}%",
        style = MaterialTheme.typography.labelSmall,
        color = VynozaTextSecondary,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Slider(
          value = overlay.fontSizeSp,
          valueRange = 14f..42f,
          onValueChange = { v -> onUpdate { it.copy(fontSizeSp = v) } },
          modifier = Modifier.weight(1f),
        )
        Slider(
          value = overlay.positionY,
          valueRange = 0.1f..0.9f,
          onValueChange = { v -> onUpdate { it.copy(positionY = v) } },
          modifier = Modifier.weight(1f),
        )
      }
    }
  }
}
