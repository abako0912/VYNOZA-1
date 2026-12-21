package com.vynoza.app.ui.auth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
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
import com.vynoza.app.ui.theme.VynozaSurfaceElevated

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InterestSelectionScreen(
  onComplete: (List<String>) -> Unit,
  modifier: Modifier = Modifier,
) {
  var selectedInterests by remember { mutableStateOf(setOf<String>()) }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .navigationBarsPadding(),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .widthIn(max = 600.dp)
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp, vertical = 32.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
      Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
      ) {
        VynozaWordmark()
        Spacer(modifier = Modifier.height(16.dp))
        Text(
          text = stringResource(R.string.onboarding_title),
          style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
          text = stringResource(R.string.onboarding_subtitle),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = VynozaSurfaceElevated.copy(alpha = 0.95f),
        border = BorderStroke(1.dp, VynozaBorderSubtle),
      ) {
        Column(
          modifier = Modifier.padding(20.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          FlowRow(
            modifier = Modifier.fillMaxWidth().testTag("onboarding_interests_flow"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            VYNOZA_INTEREST_CATEGORIES.forEach { category ->
              val isSelected = category in selectedInterests
              FilterChip(
                selected = isSelected,
                onClick = {
                  selectedInterests = if (isSelected) {
                    selectedInterests - category
                  } else {
                    selectedInterests + category
                  }
                },
                label = { Text(category) },
                leadingIcon = if (isSelected) {
                  {
                    Icon(
                      imageVector = Icons.Rounded.Check,
                      contentDescription = null,
                      modifier = Modifier.size(FilterChipDefaults.IconSize),
                    )
                  }
                } else null,
                colors = FilterChipDefaults.filterChipColors(
                  containerColor = VynozaObsidian,
                  selectedContainerColor = VynozaPurplePrimary,
                  labelColor = MaterialTheme.colorScheme.onSurface,
                  selectedLabelColor = Color.White,
                  selectedLeadingIconColor = Color.White,
                ),
                border = BorderStroke(
                  1.dp,
                  if (isSelected) VynozaPurplePrimary else VynozaBorderSubtle,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.testTag("onboarding_chip_$category"),
              )
            }
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        TextButton(
          onClick = { onComplete(emptyList()) },
          modifier = Modifier.weight(1f).height(50.dp).testTag("onboarding_skip_button"),
        ) {
          Text(stringResource(R.string.onboarding_skip), color = VynozaLavenderSoft, style = MaterialTheme.typography.titleMedium)
        }

        Button(
          onClick = { onComplete(selectedInterests.toList()) },
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(
            containerColor = VynozaPurplePrimary,
            contentColor = Color.White,
          ),
          modifier = Modifier.weight(1.5f).height(50.dp).testTag("onboarding_next_button"),
        ) {
          Text(stringResource(R.string.onboarding_next), style = MaterialTheme.typography.titleMedium)
        }
      }
    }
  }
}
