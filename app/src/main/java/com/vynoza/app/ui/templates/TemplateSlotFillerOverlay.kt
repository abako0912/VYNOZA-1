package com.vynoza.app.ui.templates

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.templates.MAX_RECIPE_SLOTS
import com.vynoza.app.core.templates.SlotAssignmentState
import com.vynoza.app.core.templates.SlotFillResult
import com.vynoza.app.core.templates.TemplateRecipeEngine
import com.vynoza.app.core.templates.TemplateRecipeSlot
import com.vynoza.app.core.templates.TemplateSlotType
import com.vynoza.app.core.templates.VideoTemplateRecord
import com.vynoza.app.data.studio.StudioMediaProcessor
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer
import kotlinx.coroutines.launch

@Composable
fun TemplateSlotFillerOverlay(
  template: VideoTemplateRecord,
  onClose: () -> Unit,
  onDraftReady: (CreateStudioDraft) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val recipe = remember(template.templateId, template.recipeJson) { template.effectiveRecipe }

  var assignmentState by remember(template.templateId, recipe) {
    mutableStateOf(
      SlotAssignmentState(
        recipe = recipe,
        textOverrides = recipe.textOverlays
          .filter { it.editable }
          .associate { it.id to it.text },
      )
    )
  }
  var pendingSlotId by remember { mutableStateOf<String?>(null) }
  var errorText by remember { mutableStateOf<String?>(null) }

  val singlePickerLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
      val slotId = pendingSlotId ?: return@rememberLauncherForActivityResult
      pendingSlotId = null
      if (uri == null) return@rememberLauncherForActivityResult
      scope.launch {
        val clips = StudioMediaProcessor.inspectGalleryUris(context, listOf(uri))
        val picked = clips.firstOrNull()
        if (picked == null) {
          errorText = "Unable to open the selected file."
          return@launch
        }
        when (val result = TemplateRecipeEngine.fillOrReplaceSlot(assignmentState, slotId, picked)) {
          is SlotFillResult.Updated -> {
            assignmentState = result.state
            errorText = null
          }
          is SlotFillResult.Rejected -> {
            errorText = result.reason
          }
        }
      }
    }

  val batchPickerLauncher =
    rememberLauncherForActivityResult(
      ActivityResultContracts.PickMultipleVisualMedia(maxItems = MAX_RECIPE_SLOTS)
    ) { uris ->
      if (uris.isEmpty()) return@rememberLauncherForActivityResult
      scope.launch {
        val clips = StudioMediaProcessor.inspectGalleryUris(context, uris)
        if (clips.isEmpty()) {
          errorText = "Unable to open the selected media files."
          return@launch
        }
        val replaceAll = assignmentState.isComplete
        when (val result = TemplateRecipeEngine.fillBatch(assignmentState, clips, replaceExisting = replaceAll)) {
          is SlotFillResult.Updated -> {
            assignmentState = result.state
            errorText = null
          }
          is SlotFillResult.Rejected -> {
            errorText = result.reason
          }
        }
      }
    }

  fun launchSinglePicker(slot: TemplateRecipeSlot) {
    pendingSlotId = slot.id
    val type =
      when (slot.mediaType) {
        TemplateSlotType.PHOTO -> ActivityResultContracts.PickVisualMedia.ImageOnly
        TemplateSlotType.VIDEO -> ActivityResultContracts.PickVisualMedia.VideoOnly
        TemplateSlotType.ANY -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
      }
    singlePickerLauncher.launch(PickVisualMediaRequest(type))
  }

  fun launchBatchPicker() {
    val allPhotos = recipe.slots.all { it.mediaType == TemplateSlotType.PHOTO }
    val allVideos = recipe.slots.all { it.mediaType == TemplateSlotType.VIDEO }
    val type =
      when {
        allPhotos -> ActivityResultContracts.PickVisualMedia.ImageOnly
        allVideos -> ActivityResultContracts.PickVisualMedia.VideoOnly
        else -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
      }
    batchPickerLauncher.launch(PickVisualMediaRequest(type))
  }

  val orderedAssignedClips =
    remember(assignmentState) {
      recipe.slots.mapNotNull { slot -> assignmentState.assignments[slot.id] }
    }

  BackHandler { onClose() }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("template_slot_filler_overlay"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 720.dp)) {
      // Top Bar
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onClose,
          modifier = Modifier.size(48.dp).testTag("slot_filler_back_button"),
        ) {
          Icon(
            Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back to template preview",
            tint = VynozaTextPrimary,
          )
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
          Text(
            text = template.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = VynozaTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "${recipe.slots.size} slots • ${recipe.aspectRatio.wireValue} • ${formatRecipeTime(recipe.totalDurationMs)}",
            style = MaterialTheme.typography.labelSmall,
            color = VynozaLavenderSoft,
          )
        }
        OutlinedButton(
          onClick = { launchBatchPicker() },
          contentPadding = PaddingValues(horizontal = 10.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.height(48.dp).testTag("slot_filler_fill_all_button"),
        ) {
          Icon(Icons.Rounded.Collections, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text(if (assignmentState.isComplete) "Replace All" else "Fill All", maxLines = 1)
        }
      }

      if (!errorText.isNullOrBlank()) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = VynozaError.copy(alpha = 0.16f),
          border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.5f)),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = errorText.orEmpty(),
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { errorText = null }) {
              Text("Dismiss", color = Color.White)
            }
          }
        }
      }

      LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        // Live Recipe Preview using the user's ACTUAL filled slots
        item {
          Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
          ) {
            TemplateRecipePreviewPlayer(
              recipe = recipe,
              clips = orderedAssignedClips,
              textOverrides = assignmentState.textOverrides,
              autoPlay = true,
              enableMusicPreview = true,
              modifier = Modifier.widthIn(max = 260.dp),
            )
          }
        }

        // Editable Text Overlays
        val editableOverlays = recipe.textOverlays.filter { it.editable }
        if (editableOverlays.isNotEmpty()) {
          item {
            Text(
              text = "Editable Text",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.SemiBold,
              color = VynozaLavenderSoft,
              modifier = Modifier.padding(top = 4.dp),
            )
          }
          itemsIndexed(editableOverlays, key = { _, ov -> ov.id }) { _, ov ->
            OutlinedTextField(
              value = assignmentState.textOverrides[ov.id].orEmpty(),
              onValueChange = { next ->
                assignmentState =
                  assignmentState.copy(
                    textOverrides = assignmentState.textOverrides + (ov.id to next.take(160))
                  )
              },
              label = { Text(ov.placeholder.ifBlank { "Text Overlay" }) },
              supportingText = {
                Text("${formatRecipeTime(ov.startTimeMs)} – ${formatRecipeTime(ov.endTimeMs)} • ${ov.animation.label}")
              },
              singleLine = true,
              modifier = Modifier.fillMaxWidth().testTag("slot_filler_text_${ov.id}"),
            )
          }
        }

        // Required Media Slots Header
        item {
          Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Media Slots (${assignmentState.filledCount}/${assignmentState.totalSlots})",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.SemiBold,
              color = VynozaLavenderSoft,
            )
            if (assignmentState.isComplete) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = VynozaSuccess, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Ready", style = MaterialTheme.typography.labelSmall, color = VynozaSuccess)
              }
            }
          }
        }

        itemsIndexed(recipe.slots, key = { _, slot -> slot.id }) { index, slot ->
          val assignedClip = assignmentState.assignments[slot.id]
          TemplateSlotRowCard(
            index = index,
            slot = slot,
            assignedClip = assignedClip,
            onPickOrReplace = { launchSinglePicker(slot) },
            onClear = {
              assignmentState = TemplateRecipeEngine.clearSlot(assignmentState, slot.id)
            },
          )
        }
      }

      // Bottom Continue CTA
      Surface(
        color = VynozaSurfaceDeep,
        border = BorderStroke(1.dp, VynozaBorderSubtle),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Button(
          onClick = {
            TemplateRecipeEngine.buildDraftFromRecipe(template, assignmentState).fold(
              onSuccess = onDraftReady,
              onFailure = { err -> errorText = err.localizedMessage ?: "Fill all slots to continue." },
            )
          },
          enabled = assignmentState.isComplete,
          colors = ButtonDefaults.buttonColors(
            containerColor = VynozaPurplePrimary,
            contentColor = Color.White,
          ),
          shape = RoundedCornerShape(14.dp),
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .height(52.dp)
            .testTag("slot_filler_continue_button"),
        ) {
          Text(
            text = if (assignmentState.isComplete) {
              "Continue to Editor & Export"
            } else {
              "Fill ${assignmentState.missingSlots.size} More Slot(s)"
            },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
          )
        }
      }
    }
  }
}

@Composable
private fun TemplateSlotRowCard(
  index: Int,
  slot: TemplateRecipeSlot,
  assignedClip: EditorMediaClip?,
  onPickOrReplace: () -> Unit,
  onClear: () -> Unit,
) {
  val isFilled = assignedClip != null
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(
      1.dp,
      if (isFilled) VynozaPurplePrimary.copy(alpha = 0.65f) else VynozaBorderSubtle,
    ),
    modifier = Modifier.fillMaxWidth().testTag("template_slot_row_$index"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      // Slot Thumbnail
      Box(
        modifier = Modifier
          .size(width = 56.dp, height = 72.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(VynozaSurfaceDeep),
        contentAlignment = Alignment.Center,
      ) {
        if (assignedClip != null) {
          AsyncImage(
            model = Uri.parse(assignedClip.uriString),
            contentDescription = slot.label,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
          if (assignedClip.kind == EditorMediaKind.VIDEO) {
            Surface(
              color = Color.Black.copy(alpha = 0.65f),
              shape = RoundedCornerShape(6.dp),
              modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
            ) {
              Icon(
                Icons.Rounded.Videocam,
                contentDescription = "Video clip",
                tint = Color.White,
                modifier = Modifier.size(14.dp).padding(2.dp),
              )
            }
          }
        } else {
          Icon(
            imageVector =
              when (slot.mediaType) {
                TemplateSlotType.VIDEO -> Icons.Rounded.Videocam
                else -> Icons.Rounded.Image
              },
            contentDescription = null,
            tint = VynozaLavenderSoft.copy(alpha = 0.8f),
            modifier = Modifier.size(24.dp),
          )
        }
      }

      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Text(
          text = "${index + 1}. ${slot.label}",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          color = VynozaTextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "${slot.mediaType.label} • ${formatRecipeTime(slot.startTimeMs)}–${formatRecipeTime(slot.endTimeMs)}",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaLavenderSoft,
        )
        Text(
          text = "${slot.animation.label} • Out: ${slot.transitionOut.label}",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      if (assignedClip != null) {
        IconButton(
          onClick = onClear,
          modifier = Modifier.size(48.dp).testTag("template_slot_clear_$index"),
        ) {
          Icon(Icons.Rounded.Close, contentDescription = "Clear slot", tint = VynozaTextSecondary)
        }
      }

      OutlinedButton(
        onClick = onPickOrReplace,
        contentPadding = PaddingValues(horizontal = 10.dp),
        border = BorderStroke(1.dp, if (isFilled) VynozaVioletContainer else VynozaPurplePrimary),
        modifier = Modifier.height(48.dp).testTag("template_slot_pick_$index"),
      ) {
        Icon(
          imageVector = if (isFilled) Icons.Rounded.SwapHoriz else Icons.Rounded.AddPhotoAlternate,
          contentDescription = null,
          modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(if (isFilled) "Replace" else "Pick", maxLines = 1)
      }
    }
  }
}
