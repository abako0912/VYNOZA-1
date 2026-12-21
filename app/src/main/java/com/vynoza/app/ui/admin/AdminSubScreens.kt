package com.vynoza.app.ui.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Policy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vynoza.app.R
import com.vynoza.app.data.music.VynozaLibraryTrack
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSuccess
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import com.vynoza.app.ui.theme.VynozaTextMuted
import com.vynoza.app.ui.theme.VynozaTextPrimary
import com.vynoza.app.ui.theme.VynozaTextSecondary
import com.vynoza.app.ui.theme.VynozaVioletContainer
import com.vynoza.app.ui.theme.VynozaWarning

private enum class TrackStatusFilter(val label: String) {
  ALL("All"),
  PUBLISHED("Published"),
  DRAFT("Draft / Hidden"),
}

@Composable
internal fun AdminDashboardSubScreenHost(
  section: AdminDashboardSection,
  snapshot: AdminDashboardSnapshot,
  onBack: () -> Unit,
  onOpenMusicManager: () -> Unit,
  onRefresh: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val title =
    when (section) {
      AdminDashboardSection.TRACKS -> stringResource(R.string.admin_dashboard_tracks)
      AdminDashboardSection.ANALYTICS -> stringResource(R.string.admin_dashboard_analytics)
      AdminDashboardSection.USERS -> stringResource(R.string.admin_dashboard_users)
      AdminDashboardSection.MODERATION -> stringResource(R.string.admin_dashboard_moderation)
      AdminDashboardSection.LOGS -> stringResource(R.string.admin_dashboard_logs)
      AdminDashboardSection.SECURITY -> stringResource(R.string.admin_dashboard_security)
      AdminDashboardSection.HOME -> stringResource(R.string.admin_dashboard_title)
    }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("admin_subscreen_${section.name.lowercase()}"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 640.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.admin_dashboard_back),
            tint = VynozaTextPrimary,
          )
        }
        Text(
          text = title,
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = VynozaTextPrimary,
          modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
      }

      when (section) {
        AdminDashboardSection.TRACKS -> AdminTracksContent(snapshot.tracks, onOpenMusicManager)
        AdminDashboardSection.ANALYTICS -> AdminAnalyticsContent(snapshot)
        AdminDashboardSection.SECURITY -> AdminSecurityContent(snapshot, onRefresh)
        AdminDashboardSection.USERS -> AdminUnavailableContent(
          icon = Icons.Outlined.Group,
          title = "User Management Unavailable",
          body = "Open User Management from the Admin Dashboard to load owner-verified accounts and moderation actions.",
        )
        AdminDashboardSection.MODERATION -> AdminUnavailableContent(
          icon = Icons.Outlined.Policy,
          title = "Moderation Queue Endpoint Not Configured",
          body = "No backend report or moderation queue endpoint exists yet. User blocking, privacy visibility, and owner-only audio management remain active.",
        )
        AdminDashboardSection.LOGS -> AdminUnavailableContent(
          icon = Icons.Outlined.Article,
          title = "Persistent Audit Logs Not Configured",
          body = "The current backend does not persist queryable audit logs for client display. Server-side verification and Cloudflare runtime checks remain enabled.",
        )
        AdminDashboardSection.HOME -> Unit
      }
    }
  }
}

@Composable
private fun AdminTracksContent(
  tracks: List<VynozaLibraryTrack>,
  onOpenMusicManager: () -> Unit,
) {
  var filter by remember { mutableStateOf(TrackStatusFilter.ALL) }
  val filtered =
    remember(tracks, filter) {
      when (filter) {
        TrackStatusFilter.ALL -> tracks
        TrackStatusFilter.PUBLISHED -> tracks.filter { it.published }
        TrackStatusFilter.DRAFT -> tracks.filterNot { it.published }
      }
    }

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        TrackStatusFilter.entries.forEach { entry ->
          FilterChip(
            selected = filter == entry,
            onClick = { filter = entry },
            label = { Text(entry.label) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = VynozaVioletContainer,
              selectedLabelColor = VynozaLavenderSoft,
              containerColor = VynozaSurfaceDeep,
              labelColor = VynozaTextSecondary,
            ),
            border = FilterChipDefaults.filterChipBorder(
              enabled = true,
              selected = filter == entry,
              borderColor = VynozaBorderSubtle,
              selectedBorderColor = VynozaPurplePrimary,
            ),
          )
        }
      }
    }

    item {
      Button(
        onClick = onOpenMusicManager,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("admin_tracks_open_manager"),
      ) {
        Icon(Icons.Outlined.LibraryMusic, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.size(8.dp))
        Text("Open Music Library Manager")
      }
    }

    if (filtered.isEmpty()) {
      item {
        Surface(
          shape = RoundedCornerShape(18.dp),
          color = VynozaSurfaceElevated,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = "No library tracks match this filter.",
            style = MaterialTheme.typography.bodyMedium,
            color = VynozaTextSecondary,
            modifier = Modifier.padding(18.dp),
          )
        }
      }
    } else {
      items(filtered, key = { it.id }) { track ->
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = VynozaSurfaceElevated,
          border = BorderStroke(1.dp, VynozaBorderSubtle),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = track.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = VynozaTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Text(
                text = "${track.artistName} • ${track.genre} • ${track.durationSeconds}s",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Text(
                text = "${track.playCount} plays • ${SettingsViewModel.formatStorageBytes(track.fileSizeBytes)}",
                style = MaterialTheme.typography.labelSmall,
                color = VynozaTextMuted,
              )
            }
            Surface(
              shape = RoundedCornerShape(999.dp),
              color = if (track.published) VynozaSuccess.copy(alpha = 0.16f) else VynozaWarning.copy(alpha = 0.16f),
            ) {
              Text(
                text = if (track.published) "Published" else "Draft",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (track.published) VynozaSuccess else VynozaWarning,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AdminAnalyticsContent(snapshot: AdminDashboardSnapshot) {
  val total = snapshot.totalTracks.coerceAtLeast(1)
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = VynozaSurfaceElevated,
        border = BorderStroke(1.dp, VynozaBorderSubtle),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            text = "Library Summary (Live)",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
          )
          AdminStatusLine("Total tracks", snapshot.totalTracks.toString(), VynozaLavenderSoft)
          AdminStatusLine("Published tracks", snapshot.publishedTracks.toString(), VynozaSuccess)
          AdminStatusLine("Draft / hidden tracks", snapshot.draftTracks.toString(), VynozaWarning)
          AdminStatusLine("Cumulative plays", snapshot.totalPlays.toString(), VynozaPurplePrimary)
          AdminStatusLine("Total audio size", SettingsViewModel.formatStorageBytes(snapshot.totalStorageBytes), VynozaTextPrimary)
          AdminStatusLine("Average duration", "${snapshot.averageDurationSeconds}s", VynozaTextPrimary)
        }
      }
    }

    item {
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = VynozaSurfaceElevated,
        border = BorderStroke(1.dp, VynozaBorderSubtle),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            text = "Genre Distribution",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
          )
          if (snapshot.genreBreakdown.isEmpty()) {
            Text(
              text = "No library tracks uploaded yet.",
              style = MaterialTheme.typography.bodySmall,
              color = VynozaTextSecondary,
            )
          } else {
            snapshot.genreBreakdown.forEach { (genre, count) ->
              Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                  Text(genre, style = MaterialTheme.typography.bodyMedium, color = VynozaTextPrimary)
                  Text("$count", style = MaterialTheme.typography.labelMedium, color = VynozaLavenderSoft)
                }
                LinearProgressIndicator(
                  progress = { count.toFloat() / total.toFloat() },
                  color = VynozaPurplePrimary,
                  trackColor = VynozaSurfaceDeep,
                  modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(99.dp)),
                )
              }
            }
          }
        }
      }
    }

    item {
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = VynozaSurfaceDeep,
        border = BorderStroke(1.dp, VynozaBorderSubtle),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = "Platform-wide user growth, retention, and video analytics require a dedicated backend analytics service and are intentionally omitted instead of displaying sample numbers.",
          style = MaterialTheme.typography.bodySmall,
          color = VynozaTextMuted,
          modifier = Modifier.padding(14.dp),
        )
      }
    }
  }
}

@Composable
private fun AdminSecurityContent(
  snapshot: AdminDashboardSnapshot,
  onRefresh: () -> Unit,
) {
  val status = snapshot.status
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Surface(
        shape = RoundedCornerShape(18.dp),
        color = VynozaSurfaceElevated,
        border = BorderStroke(1.dp, VynozaBorderSubtle),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          Text(
            text = "Live Server Security Status",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
          )
          AdminStatusLine(
            label = "Owner UID Configured",
            value = if (status.ownerConfigured) "Yes" else "No",
            valueColor = if (status.ownerConfigured) VynozaSuccess else VynozaWarning,
          )
          AdminStatusLine(
            label = "Server Verification",
            value = if (status.isOwner) "Verified Owner" else "Denied",
            valueColor = if (status.isOwner) VynozaSuccess else VynozaWarning,
          )
          AdminStatusLine(
            label = "Cloudinary Signing",
            value = if (status.cloudinaryConfigured) "Configured" else "Missing Secrets",
            valueColor = if (status.cloudinaryConfigured) VynozaSuccess else VynozaWarning,
          )
          AdminStatusLine(
            label = "Admin UID",
            value = status.uid.ifBlank { "Verified by server" },
            valueColor = VynozaLavenderSoft,
          )
        }
      }
    }

    item {
      Button(
        onClick = onRefresh,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
        modifier = Modifier.fillMaxWidth().height(48.dp),
      ) {
        Text("Re-verify Server Status")
      }
    }
  }
}

@Composable
private fun AdminUnavailableContent(
  icon: ImageVector,
  title: String,
  body: String,
) {
  Box(
    modifier = Modifier.fillMaxSize().padding(20.dp),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      shape = RoundedCornerShape(22.dp),
      color = VynozaSurfaceElevated,
      border = BorderStroke(1.dp, VynozaBorderSubtle),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Box(
          modifier = Modifier
            .size(54.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(VynozaVioletContainer),
          contentAlignment = Alignment.Center,
        ) {
          Icon(imageVector = icon, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(28.dp))
        }
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
          color = VynozaTextPrimary,
        )
        Text(
          text = body,
          style = MaterialTheme.typography.bodyMedium,
          color = VynozaTextSecondary,
        )
      }
    }
  }
}

@Composable
private fun AdminStatusLine(
  label: String,
  value: String,
  valueColor: Color,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text = label, style = MaterialTheme.typography.bodyMedium, color = VynozaTextSecondary)
    Text(
      text = value,
      style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
      color = valueColor,
    )
  }
}
