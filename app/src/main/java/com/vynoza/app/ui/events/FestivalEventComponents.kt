package com.vynoza.app.ui.events

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.vynoza.app.R
import com.vynoza.app.core.events.AppEvent
import com.vynoza.app.core.events.AppEventTheme
import com.vynoza.app.core.events.VynozaEventEvaluator
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary

data class EventThemePalette(
  val startColor: Color,
  val endColor: Color,
  val accentGold: Color,
  val borderColor: Color,
  val onBannerText: Color = Color(0xFFFFF8E7),
)

fun AppEventTheme.palette(): EventThemePalette =
  when (this) {
    AppEventTheme.PURPLE_GOLD ->
      EventThemePalette(
        startColor = Color(0xFF1A0A2E),
        endColor = Color(0xFF3E1868),
        accentGold = Color(0xFFF5C85B),
        borderColor = Color(0xFFE7B84A),
      )
    AppEventTheme.EMERALD_GOLD ->
      EventThemePalette(
        startColor = Color(0xFF06251D),
        endColor = Color(0xFF0F4C3A),
        accentGold = Color(0xFFF2C96B),
        borderColor = Color(0xFFD8AF52),
      )
    AppEventTheme.CRIMSON_GOLD ->
      EventThemePalette(
        startColor = Color(0xFF2B0810),
        endColor = Color(0xFF5D1322),
        accentGold = Color(0xFFF7D06B),
        borderColor = Color(0xFFDFB452),
      )
    AppEventTheme.ROYAL_BLUE ->
      EventThemePalette(
        startColor = Color(0xFF081A36),
        endColor = Color(0xFF163D78),
        accentGold = Color(0xFF93C5FD),
        borderColor = Color(0xFF60A5FA),
      )
    AppEventTheme.VYNOZA_PURPLE ->
      EventThemePalette(
        startColor = Color(0xFF170B2A),
        endColor = Color(0xFF3C1C6B),
        accentGold = VynozaLavenderSoft,
        borderColor = VynozaPurplePrimary,
      )
  }

/**
 * Compact festive in-app logo badge shown inside the Home top bar when an event is active.
 * Automatically falls back to a styled festive monogram when [AppEvent.festiveLogoUrl] is absent
 * or invalid.
 */
@Composable
fun HomeFestiveLogoBadge(
  event: AppEvent,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = event.theme.palette()
  val safeLogoUrl = VynozaEventEvaluator.sanitizeCloudinaryAssetUrl(event.festiveLogoUrl)
  Box(
    modifier = modifier
      .size(48.dp)
      .clip(CircleShape)
      .clickable(onClick = onClick)
      .testTag("home_festive_logo_badge"),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .size(34.dp)
        .clip(CircleShape)
        .background(
          Brush.linearGradient(colors = listOf(palette.startColor, palette.endColor))
        )
        .border(1.2.dp, palette.accentGold.copy(alpha = 0.85f), CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      if (safeLogoUrl != null) {
        AsyncImage(
          model = safeLogoUrl,
          contentDescription = "${event.title} festive logo",
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize().clip(CircleShape),
        )
      } else {
        Icon(
          imageVector = Icons.Rounded.AutoAwesome,
          contentDescription = "${event.title} festive emblem",
          tint = palette.accentGold,
          modifier = Modifier.size(18.dp),
        )
      }
    }
  }
}

/**
 * Compact, dismissible promotional banner placed directly below the Home navigation tabs so it
 * never covers video playback controls or blocks vertical scrolling.
 */
@Composable
fun HomeFestiveEventBanner(
  event: AppEvent,
  onClick: () -> Unit,
  onDismiss: () -> Unit,
  useBundledNewYearPreviewFallback: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val palette = event.theme.palette()
  val safeBannerUrl = VynozaEventEvaluator.sanitizeCloudinaryAssetUrl(event.bannerUrl)
  val safeLogoUrl = VynozaEventEvaluator.sanitizeCloudinaryAssetUrl(event.festiveLogoUrl)
  val localPreviewPainter =
    if (LocalInspectionMode.current && useBundledNewYearPreviewFallback) {
      painterResource(R.drawable.img_event_newyear_2027_banner_1798141992828)
    } else {
      null
    }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = palette.startColor.copy(alpha = 0.94f),
    border = BorderStroke(1.dp, palette.borderColor.copy(alpha = 0.65f)),
    modifier = modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(16.dp))
      .clickable(onClick = onClick)
      .testTag("home_festive_event_banner"),
  ) {
    Box(modifier = Modifier.fillMaxWidth()) {
      Box(
        modifier = Modifier
          .matchParentSize()
          .background(
            Brush.horizontalGradient(
              colors = listOf(palette.startColor, palette.endColor)
            )
          )
      )
      if (safeBannerUrl != null) {
        AsyncImage(
          model = safeBannerUrl,
          contentDescription = null,
          contentScale = ContentScale.Crop,
          modifier = Modifier.matchParentSize(),
        )
        Box(
          modifier = Modifier
            .matchParentSize()
            .background(
              Brush.horizontalGradient(
                colors = listOf(
                  palette.startColor.copy(alpha = 0.92f),
                  palette.startColor.copy(alpha = 0.58f),
                  palette.endColor.copy(alpha = 0.35f),
                )
              )
            )
        )
      } else if (useBundledNewYearPreviewFallback) {
        AsyncImage(
          model = R.drawable.img_event_newyear_2027_banner_1798141992828,
          contentDescription = null,
          placeholder = localPreviewPainter,
          error = localPreviewPainter,
          contentScale = ContentScale.Crop,
          modifier = Modifier.matchParentSize(),
        )
        Box(
          modifier = Modifier
            .matchParentSize()
            .background(
              Brush.horizontalGradient(
                colors = listOf(
                  palette.startColor.copy(alpha = 0.88f),
                  palette.startColor.copy(alpha = 0.48f),
                  Color.Transparent,
                )
              )
            )
        )
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = 12.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Box(
          modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(palette.accentGold.copy(alpha = 0.16f))
            .border(1.dp, palette.accentGold.copy(alpha = 0.65f), RoundedCornerShape(10.dp)),
          contentAlignment = Alignment.Center,
        ) {
          if (safeLogoUrl != null) {
            AsyncImage(
              model = safeLogoUrl,
              contentDescription = "${event.title} logo",
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)),
            )
          } else {
            Icon(
              imageVector = Icons.Rounded.Celebration,
              contentDescription = null,
              tint = palette.accentGold,
              modifier = Modifier.size(20.dp),
            )
          }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = event.title,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = palette.accentGold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = event.greetingMessage,
            style = MaterialTheme.typography.bodySmall,
            color = palette.onBannerText.copy(alpha = 0.92f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }

        IconButton(
          onClick = onDismiss,
          modifier = Modifier.testTag("home_festive_event_dismiss_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "Dismiss event banner",
            tint = palette.onBannerText.copy(alpha = 0.85f),
            modifier = Modifier.size(18.dp),
          )
        }
      }
    }
  }
}

/**
 * Full greeting modal shown when a user taps the active Home event banner/logo, or inside Admin
 * Preview before activating an event.
 */
@Composable
fun FestiveEventGreetingDialog(
  event: AppEvent,
  onDismiss: () -> Unit,
  previewLabel: String? = null,
  useBundledNewYearPreviewFallback: Boolean = false,
) {
  val palette = event.theme.palette()
  val safeBannerUrl = VynozaEventEvaluator.sanitizeCloudinaryAssetUrl(event.bannerUrl)
  val safeLogoUrl = VynozaEventEvaluator.sanitizeCloudinaryAssetUrl(event.festiveLogoUrl)
  val localPreviewPainter =
    if (LocalInspectionMode.current && useBundledNewYearPreviewFallback) {
      painterResource(R.drawable.img_event_newyear_2027_banner_1798141992828)
    } else {
      null
    }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = RoundedCornerShape(24.dp),
      color = VynozaObsidian,
      border = BorderStroke(1.2.dp, palette.borderColor.copy(alpha = 0.72f)),
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 24.dp)
        .testTag("festive_event_greeting_dialog"),
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .background(
              Brush.linearGradient(colors = listOf(palette.startColor, palette.endColor))
            )
        ) {
          if (safeBannerUrl != null) {
            AsyncImage(
              model = safeBannerUrl,
              contentDescription = "${event.title} banner",
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          } else if (useBundledNewYearPreviewFallback) {
            AsyncImage(
              model = R.drawable.img_event_newyear_2027_banner_1798141992828,
              contentDescription = "${event.title} preview banner",
              placeholder = localPreviewPainter,
              error = localPreviewPainter,
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          }
          Box(
            modifier = Modifier
              .matchParentSize()
              .background(
                Brush.verticalGradient(
                  colors = listOf(Color.Transparent, VynozaObsidian.copy(alpha = 0.9f))
                )
              )
          )
          if (previewLabel != null) {
            Surface(
              shape = RoundedCornerShape(999.dp),
              color = palette.accentGold,
              modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            ) {
              Text(
                text = previewLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = Color(0xFF1A0A2E),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              )
            }
          }
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = "Close greeting",
              tint = Color.White,
            )
          }
          Box(
            modifier = Modifier
              .align(Alignment.BottomCenter)
              .padding(bottom = 8.dp)
              .size(56.dp)
              .clip(CircleShape)
              .background(palette.startColor)
              .border(2.dp, palette.accentGold, CircleShape),
            contentAlignment = Alignment.Center,
          ) {
            if (safeLogoUrl != null) {
              AsyncImage(
                model = safeLogoUrl,
                contentDescription = "${event.title} festive logo",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape),
              )
            } else {
              Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = palette.accentGold,
                modifier = Modifier.size(28.dp),
              )
            }
          }
        }

        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 18.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
            text = event.title,
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = palette.accentGold,
            textAlign = TextAlign.Center,
          )
          Text(
            text = event.greetingMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = VynozaTextPrimary,
            textAlign = TextAlign.Center,
          )
          Text(
            text = VynozaEventEvaluator.formatEventWindow(event.startAtMs, event.endAtMs),
            style = MaterialTheme.typography.labelSmall,
            color = VynozaTextSecondary,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(4.dp))
          Button(
            onClick = onDismiss,
            colors = ButtonDefaults.buttonColors(
              containerColor = palette.accentGold,
              contentColor = Color(0xFF1A0A2E),
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().height(48.dp),
          ) {
            Text(
              text = if (previewLabel != null) "Close Preview" else "Celebrate",
              fontWeight = FontWeight.Bold,
            )
          }
        }
      }
    }
  }
}
