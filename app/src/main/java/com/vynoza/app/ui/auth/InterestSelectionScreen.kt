package com.vynoza.app.ui.auth

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SentimentVerySatisfied
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.FamilyRestroom
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Handyman
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vynoza.app.R
import com.vynoza.app.ui.components.VynozaWordmark
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaRoseAccent
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer

val VYNOZA_INTEREST_CATEGORIES = listOf(
  "Comedy",
  "Entertainment",
  "Music",
  "Food",
  "Sports",
  "Beauty & Fashion",
  "Travel",
  "Motivation",
  "Life Hacks",
  "Dance",
  "Science & Education",
  "Gaming",
  "Fitness & Health",
  "DIY",
  "Family",
  "Anime & Comics",
  "Home & Garden",
  "Auto & Vehicle",
  "Animals",
)

private fun iconForInterestCategory(category: String): ImageVector =
  when (category) {
    "Comedy" -> Icons.Rounded.SentimentVerySatisfied
    "Entertainment" -> Icons.Rounded.LiveTv
    "Music" -> Icons.Rounded.MusicNote
    "Food" -> Icons.Rounded.Restaurant
    "Sports" -> Icons.Rounded.SportsSoccer
    "Beauty & Fashion" -> Icons.Rounded.Palette
    "Travel" -> Icons.Rounded.Flight
    "Motivation" -> Icons.Rounded.SelfImprovement
    "Life Hacks" -> Icons.Rounded.Lightbulb
    "Dance" -> Icons.Rounded.AutoAwesome
    "Science & Education" -> Icons.Rounded.Science
    "Gaming" -> Icons.Rounded.SportsEsports
    "Fitness & Health" -> Icons.Rounded.FitnessCenter
    "DIY" -> Icons.Rounded.Handyman
    "Family" -> Icons.Rounded.FamilyRestroom
    "Anime & Comics" -> Icons.Rounded.MenuBook
    "Home & Garden" -> Icons.Rounded.Home
    "Auto & Vehicle" -> Icons.Rounded.DirectionsCar
    "Animals" -> Icons.Rounded.Pets
    else -> Icons.Rounded.AutoAwesome
  }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InterestSelectionScreen(
  onComplete: (List<String>) -> Unit,
  modifier: Modifier = Modifier,
  initialSelectedInterests: List<String> = emptyList(),
  isGuest: Boolean = false,
  isEditMode: Boolean = false,
  isSaving: Boolean = false,
  errorMessage: String? = null,
  onSkip: (() -> Unit)? = null,
  onBack: (() -> Unit)? = null,
) {
  var selectedInterests by remember(initialSelectedInterests) {
    mutableStateOf(
      initialSelectedInterests
        .filter { it in VYNOZA_INTEREST_CATEGORIES }
        .toSet()
    )
  }

  if (isEditMode && onBack != null) {
    BackHandler(enabled = !isSaving, onBack = onBack)
  }

  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .drawBehind {
          drawRect(
            brush =
              Brush.radialGradient(
                colors =
                  listOf(
                    VynozaPurplePrimary.copy(alpha = 0.24f),
                    VynozaObsidian.copy(alpha = 0f),
                  ),
                center = Offset(size.width * 0.5f, size.height * 0.08f),
                radius = size.maxDimension * 0.72f,
              )
          )
        }
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("interest_selection_screen"),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .widthIn(max = 600.dp),
    ) {
      // Scrollable header + interest grid
      Column(
        modifier =
          Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
      ) {
        Column(
          modifier = Modifier.fillMaxWidth(),
          horizontalAlignment = Alignment.Start,
        ) {
          if (isEditMode && onBack != null) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              IconButton(
                onClick = onBack,
                enabled = !isSaving,
                modifier = Modifier.size(48.dp).testTag("onboarding_back_button"),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                  contentDescription = stringResource(R.string.video_editor_back),
                  tint = Color.White,
                )
              }
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = stringResource(R.string.onboarding_edit_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
              )
            }
          } else {
            VynozaWordmark()
          }
          Spacer(modifier = Modifier.height(16.dp))
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text =
                if (isEditMode) stringResource(R.string.onboarding_edit_title)
                else stringResource(R.string.onboarding_title),
              style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold),
              color = MaterialTheme.colorScheme.onBackground,
              modifier = Modifier.weight(1f),
            )
            if (selectedInterests.isNotEmpty()) {
              Surface(
                shape = RoundedCornerShape(999.dp),
                color = VynozaVioletContainer,
                border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.65f)),
                modifier = Modifier.testTag("onboarding_selected_count_badge"),
              ) {
                Text(
                  text = stringResource(R.string.onboarding_selected_count, selectedInterests.size),
                  style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                  color = VynozaLavenderSoft,
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
              }
            }
          }
          Spacer(modifier = Modifier.height(8.dp))
          Text(
            text =
              if (isEditMode) stringResource(R.string.onboarding_edit_subtitle)
              else stringResource(R.string.onboarding_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = VynozaTextSecondary,
          )
        }

        if (isGuest) {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = VynozaSurfaceElevated,
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            modifier = Modifier.fillMaxWidth().testTag("onboarding_guest_banner"),
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.CloudOff,
                contentDescription = null,
                tint = VynozaLavenderSoft,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = stringResource(R.string.onboarding_guest_note),
                style = MaterialTheme.typography.bodySmall,
                color = VynozaTextSecondary,
              )
            }
          }
        }

        AnimatedVisibility(visible = !errorMessage.isNullOrBlank()) {
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, VynozaRoseAccent.copy(alpha = 0.65f)),
            modifier = Modifier.fillMaxWidth().testTag("onboarding_error_banner"),
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = VynozaRoseAccent,
                modifier = Modifier.size(20.dp),
              )
              Text(
                text = errorMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
                modifier = Modifier.weight(1f),
              )
            }
          }
        }

        Surface(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(24.dp),
          color = VynozaSurfaceElevated.copy(alpha = 0.94f),
          border = BorderStroke(1.dp, VynozaBorderSubtle),
        ) {
          FlowRow(
            modifier =
              Modifier
                .fillMaxWidth()
                .padding(18.dp)
                .testTag("onboarding_interests_flow"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            VYNOZA_INTEREST_CATEGORIES.forEach { category ->
              val isSelected = category in selectedInterests
              val categoryIcon = iconForInterestCategory(category)
              FilterChip(
                selected = isSelected,
                enabled = !isSaving,
                onClick = {
                  selectedInterests =
                    if (isSelected) selectedInterests - category
                    else selectedInterests + category
                },
                label = {
                  Text(
                    text = category,
                    style =
                      MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                      ),
                  )
                },
                leadingIcon = {
                  Icon(
                    imageVector = if (isSelected) Icons.Rounded.Check else categoryIcon,
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                  )
                },
                colors =
                  FilterChipDefaults.filterChipColors(
                    containerColor = VynozaSurfaceDeep,
                    selectedContainerColor = VynozaPurplePrimary,
                    labelColor = MaterialTheme.colorScheme.onSurface,
                    selectedLabelColor = Color.White,
                    iconColor = VynozaLavenderSoft,
                    selectedLeadingIconColor = Color.White,
                  ),
                border =
                  BorderStroke(
                    width = if (isSelected) 1.5.dp else 1.dp,
                    color = if (isSelected) VynozaLavenderSoft.copy(alpha = 0.85f) else VynozaBorderSubtle,
                  ),
                shape = RoundedCornerShape(14.dp),
                modifier =
                  Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("onboarding_chip_$category"),
              )
            }
          }
        }

        if (isEditMode && selectedInterests.isNotEmpty()) {
          TextButton(
            onClick = { selectedInterests = emptySet() },
            enabled = !isSaving,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("onboarding_clear_button"),
          ) {
            Text(
              text = "Clear selection",
              color = VynozaTextMuted,
              style = MaterialTheme.typography.labelLarge,
            )
          }
        }
      }

      // Pinned bottom action bar
      Column(
        modifier = Modifier.fillMaxWidth().background(VynozaObsidian.copy(alpha = 0.96f)),
      ) {
        HorizontalDivider(color = VynozaBorderSubtle.copy(alpha = 0.7f), thickness = 1.dp)
        Row(
          modifier =
            Modifier
              .fillMaxWidth()
              .padding(horizontal = 24.dp, vertical = 14.dp),
          horizontalArrangement = Arrangement.spacedBy(14.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (isEditMode && onBack != null) {
            TextButton(
              onClick = onBack,
              enabled = !isSaving,
              modifier = Modifier.weight(1f).height(50.dp).testTag("onboarding_cancel_button"),
            ) {
              Text(
                text = stringResource(R.string.cancel),
                color = VynozaLavenderSoft,
                style = MaterialTheme.typography.titleMedium,
              )
            }
          } else {
            TextButton(
              onClick = {
                if (onSkip != null) onSkip() else onComplete(emptyList())
              },
              enabled = !isSaving,
              modifier = Modifier.weight(1f).height(50.dp).testTag("onboarding_skip_button"),
            ) {
              Text(
                text = stringResource(R.string.onboarding_skip),
                color = VynozaLavenderSoft,
                style = MaterialTheme.typography.titleMedium,
              )
            }
          }

          Button(
            onClick = { onComplete(selectedInterests.toList()) },
            enabled = !isSaving,
            shape = RoundedCornerShape(14.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = VynozaPurplePrimary,
                contentColor = Color.White,
                disabledContainerColor = VynozaPurplePrimary.copy(alpha = 0.55f),
                disabledContentColor = Color.White.copy(alpha = 0.8f),
              ),
            modifier = Modifier.weight(1.6f).height(50.dp).testTag("onboarding_next_button"),
          ) {
            if (isSaving) {
              CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(
                text = stringResource(R.string.onboarding_saving),
                style = MaterialTheme.typography.titleMedium,
              )
            } else {
              Text(
                text =
                  when {
                    !errorMessage.isNullOrBlank() -> stringResource(R.string.retry)
                    isEditMode -> stringResource(R.string.onboarding_save_changes)
                    else -> stringResource(R.string.onboarding_next)
                  },
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
              )
            }
          }
        }
      }
    }
  }
}
