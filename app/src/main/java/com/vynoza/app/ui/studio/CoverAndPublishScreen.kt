package com.vynoza.app.ui.studio

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.vynoza.app.R
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.DraftPrivacy
import com.vynoza.app.ui.create.PublishPostState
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
import com.vynoza.app.ui.theme.VynozaWarning

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CoverAndPublishScreen(
  uiState: VideoEditorUiState,
  isBusy: Boolean,
  onBackToEditor: () -> Unit,
  onOpenEditCover: () -> Unit,
  onCloseEditCover: () -> Unit,
  onUpdateCoverTimestamp: (Long) -> Unit,
  onCaptureCover: () -> Unit,
  onUpdateCaption: (String) -> Unit,
  onAddHashtag: (String) -> Unit,
  onRemoveHashtag: (String) -> Unit,
  onAddMention: (String) -> Unit,
  onRemoveMention: (String) -> Unit,
  onUpdateLocation: (String) -> Unit,
  onToggleIncludeLocation: (Boolean) -> Unit,
  onUpdateLink: (String) -> Unit,
  onToggleIncludeLink: (Boolean) -> Unit,
  onToggleShareAfterPublish: (Boolean) -> Unit,
  onSelectPrivacy: (DraftPrivacy) -> Unit,
  onToggleMuteOriginal: () -> Unit,
  onExportMp4: () -> Unit,
  onSaveDraft: () -> Unit,
  onPublishPost: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  var tagDraft by remember { mutableStateOf("") }
  var mentionDraft by remember { mutableStateOf("") }
  var showLocationEditor by remember { mutableStateOf(false) }
  var showLinkEditor by remember { mutableStateOf(false) }
  var showMoreOptions by remember { mutableStateOf(false) }
  var linkValidationError by remember { mutableStateOf<String?>(null) }

  val composedLength = uiState.composedCaption.length
  val isCaptionNearLimit = composedLength >= CreateStudioDraft.MAX_FIRESTORE_CAPTION_LENGTH - 20

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .testTag("cover_and_publish_screen"),
  ) {
    // Top Header
    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .padding(horizontal = 8.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = { if (!isBusy) onBackToEditor() },
        enabled = !isBusy,
        modifier = Modifier.size(48.dp).testTag("publish_back_to_editor_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.video_editor_back),
          tint = Color.White,
        )
      }
      Text(
        text = stringResource(R.string.publish_screen_title),
        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
        color = Color.White,
        modifier = Modifier.weight(1f).padding(start = 4.dp),
      )
      Surface(
        shape = RoundedCornerShape(999.dp),
        color = VynozaVioletContainer,
        modifier = Modifier.padding(end = 8.dp),
      ) {
        Text(
          text = uiState.privacy.label,
          style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
          color = VynozaLavenderSoft,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
      }
    }

    HorizontalDivider(color = VynozaBorderSubtle.copy(alpha = 0.7f), thickness = 1.dp)

    // Scrollable Posting Form
    Column(
      modifier =
        Modifier
          .weight(1f)
          .verticalScroll(rememberScrollState())
          .widthIn(max = 720.dp)
          .align(Alignment.CenterHorizontally)
          .padding(horizontal = 16.dp, vertical = 14.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      // Hero Description + Cover Preview Row
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = VynozaSurfaceElevated,
        border = BorderStroke(1.dp, VynozaBorderSubtle),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(14.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalAlignment = Alignment.Top,
        ) {
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
              value = uiState.caption,
              onValueChange = onUpdateCaption,
              enabled = !isBusy,
              placeholder = {
                Text(
                  text = stringResource(R.string.publish_description_placeholder),
                  color = VynozaTextMuted,
                  style = MaterialTheme.typography.bodyMedium,
                )
              },
              minLines = 4,
              maxLines = 6,
              shape = RoundedCornerShape(14.dp),
              colors =
                OutlinedTextFieldDefaults.colors(
                  focusedContainerColor = VynozaSurfaceDeep,
                  unfocusedContainerColor = VynozaSurfaceDeep,
                  focusedBorderColor = VynozaPurplePrimary,
                  unfocusedBorderColor = VynozaBorderSubtle,
                  focusedTextColor = Color.White,
                  unfocusedTextColor = Color.White,
                ),
              modifier = Modifier.fillMaxWidth().testTag("editor_caption_input"),
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistPill(
                  icon = Icons.Rounded.Tag,
                  label = "Hashtags",
                  onClick = {
                    val trimmed = tagDraft.trim()
                    if (trimmed.isNotEmpty()) {
                      onAddHashtag(trimmed)
                      tagDraft = ""
                    } else if (!uiState.caption.endsWith("#")) {
                      onUpdateCaption(uiState.caption + if (uiState.caption.isEmpty() || uiState.caption.endsWith(" ")) "#" else " #")
                    }
                  },
                  enabled = !isBusy,
                  testTag = "publish_quick_hashtag_chip",
                )
                AssistPill(
                  icon = Icons.Rounded.AlternateEmail,
                  label = "Mentions",
                  onClick = {
                    val trimmed = mentionDraft.trim()
                    if (trimmed.isNotEmpty()) {
                      onAddMention(trimmed)
                      mentionDraft = ""
                    } else if (!uiState.caption.endsWith("@")) {
                      onUpdateCaption(uiState.caption + if (uiState.caption.isEmpty() || uiState.caption.endsWith(" ")) "@" else " @")
                    }
                  },
                  enabled = !isBusy,
                  testTag = "publish_quick_mention_chip",
                )
              }
              Text(
                text = "$composedLength/${CreateStudioDraft.MAX_FIRESTORE_CAPTION_LENGTH}",
                style = MaterialTheme.typography.labelSmall,
                color = if (isCaptionNearLimit) VynozaWarning else VynozaTextMuted,
              )
            }
          }

          // Vertical Cover Preview Thumbnail + Edit cover button
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Box(
              modifier =
                Modifier
                  .size(width = 96.dp, height = 132.dp)
                  .clip(RoundedCornerShape(14.dp))
                  .background(VynozaSurfaceDeep)
                  .clickable(enabled = !isBusy) { onOpenEditCover() }
                  .testTag("editor_cover_preview"),
              contentAlignment = Alignment.Center,
            ) {
              val coverModel =
                uiState.coverFrameUriString?.takeIf { it.isNotBlank() }
                  ?: uiState.clips.firstOrNull()?.uriString
              if (!coverModel.isNullOrBlank()) {
                AsyncImage(
                  model = Uri.parse(coverModel),
                  contentDescription = "Selected video cover",
                  contentScale = ContentScale.Crop,
                  modifier = Modifier.fillMaxSize(),
                )
              } else {
                Icon(Icons.Rounded.Image, contentDescription = null, tint = VynozaTextMuted)
              }
              Box(
                modifier =
                  Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                      Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f)),
                      )
                    )
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  text = stringResource(R.string.editor_edit_cover),
                  style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                  color = Color.White,
                )
              }
            }
            Text(
              text = formatEditorMs(uiState.totalDurationMs),
              style = MaterialTheme.typography.labelSmall,
              color = VynozaTextMuted,
            )
          }
        }
      }

      // Hashtags & Mentions Builder Card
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
              colors = darkFieldColors(),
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
              colors = darkFieldColors(),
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
        }
      }

      // Details Group: Location, Add Link, Visibility, More Options
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = VynozaSurfaceElevated,
        border = BorderStroke(1.dp, VynozaBorderSubtle),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.fillMaxWidth()) {
          // Location Row
          PublishOptionRow(
            icon = Icons.Rounded.LocationOn,
            title = stringResource(R.string.publish_location_title),
            valueText = uiState.locationLabel.ifBlank { "Add" },
            expanded = showLocationEditor,
            onClick = { showLocationEditor = !showLocationEditor },
            testTag = "publish_location_row",
          )
          AnimatedVisibility(visible = showLocationEditor) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedTextField(
                value = uiState.locationLabel,
                onValueChange = onUpdateLocation,
                enabled = !isBusy,
                label = { Text("City or venue") },
                placeholder = { Text("e.g. Lagos, NG") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = darkFieldColors(),
                trailingIcon = {
                  if (uiState.locationLabel.isNotEmpty()) {
                    IconButton(onClick = { onUpdateLocation("") }) {
                      Icon(Icons.Rounded.Close, contentDescription = "Clear location")
                    }
                  }
                },
                modifier = Modifier.fillMaxWidth().testTag("publish_location_input"),
              )
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  text = stringResource(R.string.publish_include_in_caption),
                  style = MaterialTheme.typography.bodySmall,
                  color = VynozaTextSecondary,
                )
                Switch(
                  checked = uiState.includeLocationInCaption,
                  onCheckedChange = onToggleIncludeLocation,
                  enabled = !isBusy,
                  colors = SwitchDefaults.colors(checkedTrackColor = VynozaPurplePrimary),
                  modifier = Modifier.testTag("publish_location_include_switch"),
                )
              }
            }
          }

          HorizontalDivider(color = VynozaBorderSubtle.copy(alpha = 0.65f), modifier = Modifier.padding(start = 52.dp))

          // Add Link Row
          PublishOptionRow(
            icon = Icons.Rounded.Link,
            title = stringResource(R.string.publish_add_link_title),
            valueText = uiState.attachedLinkUrl.ifBlank { "Add" },
            expanded = showLinkEditor,
            onClick = { showLinkEditor = !showLinkEditor },
            testTag = "publish_link_row",
          )
          AnimatedVisibility(visible = showLinkEditor) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedTextField(
                value = uiState.attachedLinkUrl,
                onValueChange = { raw ->
                  onUpdateLink(raw)
                  linkValidationError =
                    if (raw.isBlank() || CreateStudioDraft.normalizeHttpsLink(raw) != null) null
                    else "Enter a valid https:// link"
                },
                enabled = !isBusy,
                label = { Text("HTTPS link") },
                placeholder = { Text("https://example.com") },
                singleLine = true,
                isError = linkValidationError != null,
                supportingText = {
                  if (linkValidationError != null) {
                    Text(linkValidationError.orEmpty(), color = VynozaRoseAccent)
                  }
                },
                shape = RoundedCornerShape(12.dp),
                colors = darkFieldColors(),
                trailingIcon = {
                  if (uiState.attachedLinkUrl.isNotEmpty()) {
                    IconButton(onClick = {
                      onUpdateLink("")
                      linkValidationError = null
                    }) {
                      Icon(Icons.Rounded.Close, contentDescription = "Clear link")
                    }
                  }
                },
                modifier = Modifier.fillMaxWidth().testTag("publish_link_input"),
              )
              Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  text = stringResource(R.string.publish_include_in_caption),
                  style = MaterialTheme.typography.bodySmall,
                  color = VynozaTextSecondary,
                )
                Switch(
                  checked = uiState.includeLinkInCaption,
                  onCheckedChange = onToggleIncludeLink,
                  enabled = !isBusy,
                  colors = SwitchDefaults.colors(checkedTrackColor = VynozaPurplePrimary),
                  modifier = Modifier.testTag("publish_link_include_switch"),
                )
              }
            }
          }

          HorizontalDivider(color = VynozaBorderSubtle.copy(alpha = 0.65f), modifier = Modifier.padding(start = 52.dp))

          // Post Visibility / Privacy
          Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Public,
                contentDescription = null,
                tint = VynozaLavenderSoft,
                modifier = Modifier.size(20.dp),
              )
              Text(
                text = stringResource(R.string.publish_visibility_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = Color.White,
              )
            }
            FlowRow(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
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
                      selectedContainerColor = VynozaPurplePrimary,
                      selectedLabelColor = Color.White,
                      selectedLeadingIconColor = Color.White,
                      containerColor = VynozaSurfaceDeep,
                      labelColor = VynozaTextSecondary,
                    ),
                  border =
                    BorderStroke(
                      1.dp,
                      if (selected) VynozaLavenderSoft.copy(alpha = 0.8f) else VynozaBorderSubtle,
                    ),
                  modifier =
                    Modifier
                      .defaultMinSize(minHeight = 48.dp)
                      .testTag("editor_privacy_${option.firestoreValue}"),
                )
              }
            }
          }

          HorizontalDivider(color = VynozaBorderSubtle.copy(alpha = 0.65f), modifier = Modifier.padding(start = 52.dp))

          // More Options Expandable
          PublishOptionRow(
            icon = Icons.Rounded.Tune,
            title = stringResource(R.string.publish_more_options_title),
            valueText = if (uiState.audioMix.originalAudioVolume <= 0.001f) "Muted orig." else "Audio on",
            expanded = showMoreOptions,
            onClick = { showMoreOptions = !showMoreOptions },
            testTag = "publish_more_options_row",
          )
          AnimatedVisibility(visible = showMoreOptions) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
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
                  Icon(
                    imageVector =
                      if (uiState.audioMix.originalAudioVolume <= 0.001f) Icons.AutoMirrored.Rounded.VolumeOff
                      else Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = VynozaLavenderSoft,
                    modifier = Modifier.size(18.dp),
                  )
                  Text(
                    text = "Keep original clip audio",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                  )
                }
                Switch(
                  checked = uiState.audioMix.originalAudioVolume > 0.001f,
                  onCheckedChange = { onToggleMuteOriginal() },
                  enabled = !isBusy,
                  colors = SwitchDefaults.colors(checkedTrackColor = VynozaPurplePrimary),
                  modifier = Modifier.testTag("publish_original_audio_switch"),
                )
              }

              OutlinedButton(
                onClick = onExportMp4,
                enabled = !isBusy && uiState.clips.isNotEmpty() && !uiState.hasMusicLicenseConflict,
                border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("editor_export_button"),
              ) {
                Icon(Icons.Rounded.MovieCreation, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                  text =
                    when (val exp = uiState.exportState) {
                      is VideoEditorExportState.Exported -> "Re-export MP4 (${exp.file.length() / 1024} KB)"
                      else -> stringResource(R.string.video_editor_export_mix)
                    },
                )
              }

              Text(
                text = "Viewer downloads follow your creator setting in Settings → Privacy → Allow video downloads.",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaTextMuted,
              )
            }
          }
        }
      }

      // Share To Card (Real Android Share Sheet + Share-after-publish toggle)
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
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(Icons.Rounded.Share, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(20.dp))
              Text(
                text = stringResource(R.string.publish_share_to_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
              )
            }
            TextButton(
              onClick = { launchDraftShareChooser(context, uiState.composedCaption) },
              modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("publish_share_now_button"),
            ) {
              Text(stringResource(R.string.publish_share_now), color = VynozaLavenderSoft)
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = stringResource(R.string.publish_share_after_post),
              style = MaterialTheme.typography.bodySmall,
              color = VynozaTextSecondary,
              modifier = Modifier.weight(1f),
            )
            Switch(
              checked = uiState.shareAfterPublish,
              onCheckedChange = onToggleShareAfterPublish,
              enabled = !isBusy,
              colors = SwitchDefaults.colors(checkedTrackColor = VynozaPurplePrimary),
              modifier = Modifier.testTag("publish_share_after_switch"),
            )
          }
        }
      }

      if (uiState.hasMusicLicenseConflict) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaWarning.copy(alpha = 0.16f),
          border = BorderStroke(1.dp, VynozaWarning.copy(alpha = 0.65f)),
          modifier = Modifier.fillMaxWidth().testTag("publish_license_warning"),
        ) {
          Text(
            text = "Selected music is Preview Only. Return to Edit & Audio → Voice to mute or remove it before posting.",
            style = MaterialTheme.typography.bodySmall,
            color = VynozaWarning,
            modifier = Modifier.padding(12.dp),
          )
        }
      }

      // Final Caption Preview if extras appended
      if (uiState.locationLabel.isNotBlank() || uiState.attachedLinkUrl.isNotBlank()) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = VynozaSurfaceDeep,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              text = "Final post caption preview",
              style = MaterialTheme.typography.labelSmall,
              color = VynozaLavenderSoft,
            )
            Text(
              text = uiState.composedCaption.ifBlank { "(Empty caption)" },
              style = MaterialTheme.typography.bodySmall,
              color = Color.White,
            )
          }
        }
      }
    }

    // Pinned Bottom Actions: Drafts & Post
    Column(modifier = Modifier.fillMaxWidth().background(VynozaObsidian)) {
      HorizontalDivider(color = VynozaBorderSubtle.copy(alpha = 0.7f), thickness = 1.dp)
      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        OutlinedButton(
          onClick = onSaveDraft,
          enabled = !isBusy && !uiState.isSavingDraft && uiState.clips.isNotEmpty(),
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.weight(1f).height(50.dp).testTag("editor_save_draft_button"),
        ) {
          Icon(Icons.Rounded.BookmarkBorder, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color.White)
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = stringResource(R.string.publish_drafts_button),
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
          )
        }

        Button(
          onClick = onPublishPost,
          enabled = !isBusy && uiState.clips.isNotEmpty() && !uiState.hasMusicLicenseConflict,
          shape = RoundedCornerShape(14.dp),
          colors =
            ButtonDefaults.buttonColors(
              containerColor = VynozaPurplePrimary,
              contentColor = Color.White,
              disabledContainerColor = VynozaPurplePrimary.copy(alpha = 0.45f),
            ),
          modifier = Modifier.weight(1.4f).height(50.dp).testTag("editor_publish_button"),
        ) {
          if (isBusy) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
          } else {
            Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = stringResource(R.string.publish_post_button),
              style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )
          }
        }
      }
    }
  }

  // Edit Cover Frame Modal Dialog
  if (uiState.isEditCoverSheetOpen) {
    AlertDialog(
      onDismissRequest = { if (!uiState.isExtractingCover) onCloseEditCover() },
      containerColor = VynozaSurfaceElevated,
      title = {
        Text(
          text = stringResource(R.string.video_editor_cover_section),
          color = Color.White,
          fontWeight = FontWeight.Bold,
        )
      },
      text = {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Box(
            modifier =
              Modifier
                .size(width = 140.dp, height = 200.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(VynozaSurfaceDeep),
            contentAlignment = Alignment.Center,
          ) {
            val coverModel =
              uiState.coverFrameUriString?.takeIf { it.isNotBlank() }
                ?: uiState.clips.firstOrNull()?.uriString
            if (!coverModel.isNullOrBlank()) {
              AsyncImage(
                model = Uri.parse(coverModel),
                contentDescription = "Cover preview frame",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
              )
            } else {
              Icon(Icons.Rounded.Image, contentDescription = null, tint = VynozaTextMuted)
            }
          }
          Text(
            text = "Frame time: ${formatEditorMs(uiState.coverTimestampMs)} / ${formatEditorMs(uiState.totalDurationMs)}",
            style = MaterialTheme.typography.bodySmall,
            color = VynozaLavenderSoft,
          )
          Slider(
            value = uiState.coverTimestampMs.toFloat().coerceIn(0f, uiState.totalDurationMs.coerceAtLeast(500L).toFloat()),
            onValueChange = { onUpdateCoverTimestamp(it.toLong()) },
            valueRange = 0f..uiState.totalDurationMs.coerceAtLeast(500L).toFloat(),
            enabled = !uiState.isExtractingCover,
            colors =
              SliderDefaults.colors(
                thumbColor = VynozaLavenderSoft,
                activeTrackColor = VynozaPurplePrimary,
                inactiveTrackColor = VynozaSurfaceHigh,
              ),
            modifier = Modifier.fillMaxWidth().testTag("editor_cover_timestamp_slider"),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = onCaptureCover,
          enabled = !uiState.isExtractingCover && uiState.clips.isNotEmpty(),
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          modifier = Modifier.testTag("editor_capture_cover_button"),
        ) {
          if (uiState.isExtractingCover) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
          } else {
            Text(stringResource(R.string.video_editor_capture_cover))
          }
        }
      },
      dismissButton = {
        TextButton(
          onClick = onCloseEditCover,
          enabled = !uiState.isExtractingCover,
        ) {
          Text(stringResource(R.string.editor_cover_done), color = VynozaLavenderSoft)
        }
      },
    )
  }
}

@Composable
fun PublishingStatusOverlay(
  exportState: VideoEditorExportState,
  publishState: PublishPostState,
  composedCaption: String,
  onCancelExport: () -> Unit,
  onRetryPublish: () -> Unit,
  onSaveDraft: () -> Unit,
  onDismissError: () -> Unit,
  onViewPost: (String) -> Unit,
  onGoToHome: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val isVisible =
    exportState is VideoEditorExportState.Exporting ||
      publishState is PublishPostState.Uploading ||
      publishState is PublishPostState.SavingPost ||
      publishState is PublishPostState.Success ||
      publishState is PublishPostState.Error

  if (!isVisible) return

  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian.copy(alpha = 0.92f))
        .testTag("publish_status_overlay"),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      shape = RoundedCornerShape(24.dp),
      color = VynozaSurfaceElevated,
      border =
        BorderStroke(
          1.dp,
          when {
            publishState is PublishPostState.Success -> VynozaSuccess.copy(alpha = 0.65f)
            publishState is PublishPostState.Error -> VynozaRoseAccent.copy(alpha = 0.65f)
            else -> VynozaPurplePrimary.copy(alpha = 0.65f)
          },
        ),
      modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).widthIn(max = 420.dp),
    ) {
      Column(
        modifier = Modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        when {
          exportState is VideoEditorExportState.Exporting -> {
            CircularProgressIndicator(color = VynozaPurplePrimary, modifier = Modifier.size(44.dp))
            Text(
              text = "Rendering your video...",
              style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
            Text(
              text = "Applying effects, overlays & audio mix (${(exportState.progress * 100).toInt()}%)",
              style = MaterialTheme.typography.bodySmall,
              color = VynozaTextSecondary,
              textAlign = TextAlign.Center,
            )
            LinearProgressIndicator(
              progress = { exportState.progress.coerceIn(0f, 1f) },
              color = VynozaPurplePrimary,
              trackColor = VynozaSurfaceDeep,
              modifier = Modifier.fillMaxWidth().testTag("editor_export_progress_card"),
            )
            TextButton(
              onClick = onCancelExport,
              modifier = Modifier.testTag("editor_cancel_export_button"),
            ) {
              Text(stringResource(R.string.video_editor_cancel_export), color = VynozaLavenderSoft)
            }
          }

          publishState is PublishPostState.Uploading -> {
            CircularProgressIndicator(color = VynozaPurplePrimary, modifier = Modifier.size(44.dp))
            Text(
              text = "Uploading to VYNOZA...",
              style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
            val pct = publishState.progress?.let { "${(it * 100).toInt()}%" }
            Text(
              text = pct?.let { "Uploading video securely ($it). Keep this screen open." }
                ?: "Uploading video securely. Keep this screen open.",
              style = MaterialTheme.typography.bodySmall,
              color = VynozaTextSecondary,
              textAlign = TextAlign.Center,
            )
            if (publishState.progress != null) {
              LinearProgressIndicator(
                progress = { publishState.progress.coerceIn(0f, 1f) },
                color = VynozaPurplePrimary,
                trackColor = VynozaSurfaceDeep,
                modifier = Modifier.fillMaxWidth().testTag("editor_publish_upload_progress"),
              )
            } else {
              LinearProgressIndicator(
                color = VynozaPurplePrimary,
                trackColor = VynozaSurfaceDeep,
                modifier = Modifier.fillMaxWidth().testTag("editor_publish_upload_progress"),
              )
            }
          }

          publishState is PublishPostState.SavingPost -> {
            CircularProgressIndicator(color = VynozaLavenderSoft, modifier = Modifier.size(44.dp))
            Text(
              text = "Finishing your post...",
              style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
            Text(
              text = "Confirming your video post with Cloud Firestore.",
              style = MaterialTheme.typography.bodySmall,
              color = VynozaTextSecondary,
              textAlign = TextAlign.Center,
            )
            LinearProgressIndicator(
              color = VynozaLavenderSoft,
              trackColor = VynozaSurfaceDeep,
              modifier = Modifier.fillMaxWidth(),
            )
          }

          publishState is PublishPostState.Success -> {
            Box(
              modifier = Modifier.size(64.dp).clip(CircleShape).background(VynozaSuccess.copy(alpha = 0.16f)),
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = VynozaSuccess,
                modifier = Modifier.size(38.dp),
              )
            }
            Text(
              text = stringResource(R.string.publish_success_title),
              style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
              textAlign = TextAlign.Center,
            )
            Text(
              text = stringResource(R.string.publish_success_subtitle),
              style = MaterialTheme.typography.bodySmall,
              color = VynozaTextSecondary,
              textAlign = TextAlign.Center,
            )
            Button(
              onClick = { onViewPost(publishState.videoId) },
              colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth().height(48.dp).testTag("editor_view_post_button"),
            ) {
              Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text(stringResource(R.string.publish_view_post_button), fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
              onClick = onGoToHome,
              border = BorderStroke(1.dp, VynozaBorderSubtle),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth().height(48.dp).testTag("editor_watch_feed_button"),
            ) {
              Icon(Icons.Rounded.Home, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color.White)
              Spacer(modifier = Modifier.width(6.dp))
              Text(stringResource(R.string.publish_go_home_button), color = Color.White)
            }
            TextButton(
              onClick = { launchDraftShareChooser(context, composedCaption, publishState.videoId) },
              modifier = Modifier.testTag("publish_success_share_button"),
            ) {
              Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp), tint = VynozaLavenderSoft)
              Spacer(modifier = Modifier.width(6.dp))
              Text(stringResource(R.string.publish_share_now), color = VynozaLavenderSoft)
            }
          }

          publishState is PublishPostState.Error -> {
            Box(
              modifier = Modifier.size(64.dp).clip(CircleShape).background(VynozaRoseAccent.copy(alpha = 0.16f)),
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = VynozaRoseAccent,
                modifier = Modifier.size(38.dp),
              )
            }
            Text(
              text = stringResource(R.string.publish_error_title),
              style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
              color = Color.White,
            )
            Text(
              text = publishState.message,
              style = MaterialTheme.typography.bodySmall,
              color = VynozaTextSecondary,
              textAlign = TextAlign.Center,
              modifier = Modifier.testTag("editor_publish_error_banner"),
            )
            Button(
              onClick = onRetryPublish,
              colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth().height(48.dp).testTag("editor_retry_publish_button"),
            ) {
              Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text(stringResource(R.string.publish_retry_button), fontWeight = FontWeight.SemiBold)
            }
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              OutlinedButton(
                onClick = onSaveDraft,
                border = BorderStroke(1.dp, VynozaBorderSubtle),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(48.dp),
              ) {
                Text(stringResource(R.string.publish_drafts_button), color = Color.White)
              }
              TextButton(
                onClick = onDismissError,
                modifier = Modifier.weight(1f).height(48.dp),
              ) {
                Text(stringResource(R.string.video_editor_back), color = VynozaLavenderSoft)
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PublishOptionRow(
  icon: ImageVector,
  title: String,
  valueText: String,
  expanded: Boolean,
  onClick: () -> Unit,
  testTag: String,
) {
  Surface(
    onClick = onClick,
    color = Color.Transparent,
    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp).testTag(testTag),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = VynozaLavenderSoft,
        modifier = Modifier.size(20.dp),
      )
      Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
        color = Color.White,
        modifier = Modifier.weight(1f),
      )
      Text(
        text = valueText,
        style = MaterialTheme.typography.bodySmall,
        color = VynozaTextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 140.dp),
      )
      Icon(
        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = VynozaTextMuted,
        modifier = Modifier.size(20.dp),
      )
    }
  }
}

@Composable
private fun AssistPill(
  icon: ImageVector,
  label: String,
  onClick: () -> Unit,
  enabled: Boolean,
  testTag: String,
) {
  Surface(
    onClick = onClick,
    enabled = enabled,
    shape = RoundedCornerShape(999.dp),
    color = VynozaSurfaceHigh,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.defaultMinSize(minHeight = 40.dp).testTag(testTag),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Icon(icon, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(14.dp))
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
        color = Color.White,
      )
    }
  }
}

@Composable
private fun darkFieldColors() =
  OutlinedTextFieldDefaults.colors(
    focusedContainerColor = VynozaSurfaceDeep,
    unfocusedContainerColor = VynozaSurfaceDeep,
    focusedBorderColor = VynozaPurplePrimary,
    unfocusedBorderColor = VynozaBorderSubtle,
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
  )

internal fun launchDraftShareChooser(
  context: Context,
  caption: String,
  videoId: String? = null,
) {
  val shareText = buildString {
    if (caption.isNotBlank()) append(caption.trim())
    if (!videoId.isNullOrBlank()) {
      if (isNotEmpty()) append("\n\n")
      append("https://vynoza.app/video/$videoId")
    }
    if (isEmpty()) {
      append("Check out my new post on VYNOZA!")
    }
  }
  val intent =
    Intent(Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(Intent.EXTRA_TEXT, shareText)
    }
  runCatching {
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.publish_share_to_title)))
  }
}
