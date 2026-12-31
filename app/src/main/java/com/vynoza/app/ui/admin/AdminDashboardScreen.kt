package com.vynoza.app.ui.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.GppGood
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Policy
import androidx.compose.material.icons.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vynoza.app.R
import com.vynoza.app.ui.components.VynozaErrorCard
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaError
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

@Composable
fun AdminDashboardScreen(
  viewModel: AdminDashboardViewModel,
  onBack: () -> Unit,
  onOpenMusicManager: () -> Unit,
  onOpenUserManagement: (() -> Unit)? = null,
  onOpenModeration: (() -> Unit)? = null,
  onOpenUpdateDiagnostics: (() -> Unit)? = null,
  onOpenVerifiedAccounts: (() -> Unit)? = null,
  onOpenTemplateManager: (() -> Unit)? = null,
  onOpenFestivalEvents: (() -> Unit)? = null,
  onOpenChallenges: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val activeSection by viewModel.activeSection.collectAsStateWithLifecycle()

  val handleBack: () -> Unit = {
    if (activeSection != AdminDashboardSection.HOME) {
      viewModel.selectSection(AdminDashboardSection.HOME)
    } else {
      onBack()
    }
  }
  BackHandler(onBack = handleBack)

  val readySnapshot = (uiState as? AdminDashboardUiState.Ready)?.snapshot
  if (readySnapshot != null && activeSection != AdminDashboardSection.HOME) {
    AdminDashboardSubScreenHost(
      section = activeSection,
      snapshot = readySnapshot,
      onBack = { viewModel.selectSection(AdminDashboardSection.HOME) },
      onOpenMusicManager = onOpenMusicManager,
      onRefresh = viewModel::refresh,
      modifier = modifier,
    )
    return
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .drawBehind {
        drawRect(
          brush = Brush.radialGradient(
            colors = listOf(
              VynozaPurplePrimary.copy(alpha = 0.22f),
              VynozaObsidian.copy(alpha = 0f),
            ),
            center = Offset(size.width * 0.5f, size.height * 0.08f),
            radius = size.maxDimension * 0.65f,
          )
        )
      }
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("admin_dashboard_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 640.dp)) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = handleBack,
          modifier = Modifier.size(48.dp).testTag("admin_dashboard_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.admin_dashboard_back),
            tint = VynozaTextPrimary,
          )
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
          Text(
            text = stringResource(R.string.admin_dashboard_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
          )
          Text(
            text = stringResource(R.string.admin_dashboard_badge),
            style = MaterialTheme.typography.labelSmall,
            color = VynozaLavenderSoft,
          )
        }
        IconButton(
          onClick = viewModel::refresh,
          modifier = Modifier.size(48.dp).testTag("admin_dashboard_refresh_button"),
        ) {
          Icon(
            imageVector = Icons.Outlined.Refresh,
            contentDescription = stringResource(R.string.admin_music_refresh),
            tint = VynozaLavenderSoft,
          )
        }
      }

      when (val state = uiState) {
        AdminDashboardUiState.Loading -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = VynozaPurplePrimary)
          }
        }

        is AdminDashboardUiState.AccessDenied -> {
          Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Surface(
              shape = RoundedCornerShape(22.dp),
              color = VynozaSurfaceElevated,
              border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.55f)),
              modifier = Modifier.fillMaxWidth().testTag("admin_dashboard_access_denied"),
            ) {
              Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
              ) {
                Box(
                  modifier = Modifier.size(52.dp).clip(CircleShape).background(VynozaError.copy(alpha = 0.16f)),
                  contentAlignment = Alignment.Center,
                ) {
                  Icon(Icons.Outlined.Lock, contentDescription = null, tint = VynozaError)
                }
                Text(
                  text = stringResource(R.string.settings_admin_access_restricted),
                  style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                  color = VynozaTextPrimary,
                )
                Text(
                  text = state.message,
                  style = MaterialTheme.typography.bodyMedium,
                  color = VynozaTextSecondary,
                )
                Button(
                  onClick = onBack,
                  colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
                  shape = RoundedCornerShape(14.dp),
                  modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                  Text(stringResource(R.string.admin_dashboard_back))
                }
              }
            }
          }
        }

        is AdminDashboardUiState.Error -> {
          Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            VynozaErrorCard(message = state.message, onRetry = viewModel::refresh)
          }
        }

        is AdminDashboardUiState.Ready -> {
          val snap = state.snapshot
          LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("admin_dashboard_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            item(key = "hero_music_manager") {
              Surface(
                shape = RoundedCornerShape(22.dp),
                color = VynozaVioletContainer.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.6f)),
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(RoundedCornerShape(22.dp))
                  .clickable(onClick = onOpenMusicManager)
                  .testTag("admin_dashboard_open_music_manager"),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(18.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                  Box(
                    modifier = Modifier
                      .size(52.dp)
                      .clip(RoundedCornerShape(16.dp))
                      .background(VynozaPurplePrimary.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center,
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.LibraryMusic,
                      contentDescription = null,
                      tint = VynozaLavenderSoft,
                      modifier = Modifier.size(28.dp),
                    )
                  }
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                      text = stringResource(R.string.admin_dashboard_music_library),
                      style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                      color = VynozaTextPrimary,
                    )
                    Text(
                      text = stringResource(R.string.admin_dashboard_music_library_desc),
                      style = MaterialTheme.typography.bodySmall,
                      color = VynozaLavenderSoft.copy(alpha = 0.9f),
                    )
                  }
                  Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = VynozaLavenderSoft,
                  )
                }
              }
            }

            item(key = "live_metrics") {
              Text(
                text = "Live Music Library Metrics",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = VynozaLavenderSoft.copy(alpha = 0.85f),
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
              )
              Spacer(modifier = Modifier.height(6.dp))
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                AdminMetricCard(
                  label = "Total Tracks",
                  value = snap.totalTracks.toString(),
                  accent = VynozaLavenderSoft,
                  modifier = Modifier.weight(1f).testTag("admin_metric_total_tracks"),
                )
                AdminMetricCard(
                  label = "Published",
                  value = snap.publishedTracks.toString(),
                  accent = VynozaSuccess,
                  modifier = Modifier.weight(1f).testTag("admin_metric_published_tracks"),
                )
              }
              Spacer(modifier = Modifier.height(10.dp))
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                AdminMetricCard(
                  label = "Draft / Hidden",
                  value = snap.draftTracks.toString(),
                  accent = VynozaWarning,
                  modifier = Modifier.weight(1f).testTag("admin_metric_draft_tracks"),
                )
                AdminMetricCard(
                  label = "Library Plays",
                  value = snap.totalPlays.toString(),
                  accent = VynozaPurplePrimary,
                  modifier = Modifier.weight(1f).testTag("admin_metric_total_plays"),
                )
              }
            }

            item(key = "admin_modules_heading") {
              Text(
                text = "Management Consoles",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = VynozaLavenderSoft.copy(alpha = 0.85f),
                modifier = Modifier.padding(start = 4.dp, top = 6.dp),
              )
            }

            item(key = "admin_modules_list") {
              Surface(
                shape = RoundedCornerShape(18.dp),
                color = VynozaSurfaceElevated,
                border = BorderStroke(1.dp, VynozaBorderSubtle),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                  AdminConsoleRow(
                    icon = Icons.Outlined.QueueMusic,
                    title = stringResource(R.string.admin_dashboard_tracks),
                    subtitle = stringResource(R.string.admin_dashboard_tracks_desc),
                    badge = "${snap.totalTracks}",
                    onClick = { viewModel.selectSection(AdminDashboardSection.TRACKS) },
                    testTag = "admin_module_tracks",
                  )
                  AdminConsoleDivider()
                  AdminConsoleRow(
                    icon = Icons.Outlined.Analytics,
                    title = stringResource(R.string.admin_dashboard_analytics),
                    subtitle = stringResource(R.string.admin_dashboard_analytics_desc),
                    badge = "${snap.genreBreakdown.size} genres",
                    onClick = { viewModel.selectSection(AdminDashboardSection.ANALYTICS) },
                    testTag = "admin_module_analytics",
                  )
                  AdminConsoleDivider()
                  AdminConsoleRow(
                    icon = Icons.Outlined.GppGood,
                    title = stringResource(R.string.admin_dashboard_security),
                    subtitle = stringResource(R.string.admin_dashboard_security_desc),
                    badge = if (snap.status.cloudinaryConfigured) "Ready" else "Check",
                    badgeColor = if (snap.status.cloudinaryConfigured) VynozaSuccess else VynozaWarning,
                    onClick = { viewModel.selectSection(AdminDashboardSection.SECURITY) },
                    testTag = "admin_module_security",
                  )
                  AdminConsoleDivider()
                  AdminConsoleRow(
                    icon = Icons.Outlined.Group,
                    title = stringResource(R.string.admin_dashboard_users),
                    subtitle = stringResource(R.string.admin_dashboard_users_desc),
                    badge = if (onOpenUserManagement != null) "Live" else "Backend N/A",
                    badgeColor = if (onOpenUserManagement != null) VynozaSuccess else VynozaTextMuted,
                    onClick = {
                      if (onOpenUserManagement != null) {
                        onOpenUserManagement()
                      } else {
                        viewModel.selectSection(AdminDashboardSection.USERS)
                      }
                    },
                    testTag = "admin_module_users",
                  )
                  if (onOpenVerifiedAccounts != null) {
                    AdminConsoleDivider()
                    AdminConsoleRow(
                      icon = Icons.Outlined.Verified,
                      title = stringResource(R.string.admin_dashboard_verified),
                      subtitle = stringResource(R.string.admin_dashboard_verified_desc),
                      badge = "Live",
                      badgeColor = VynozaSuccess,
                      onClick = onOpenVerifiedAccounts,
                      testTag = "admin_module_verified",
                    )
                  }
                  if (onOpenTemplateManager != null) {
                    AdminConsoleDivider()
                    AdminConsoleRow(
                      icon = Icons.Outlined.QueueMusic,
                      title = stringResource(R.string.admin_templates_title),
                      subtitle = stringResource(R.string.admin_templates_subtitle),
                      badge = "Live",
                      badgeColor = VynozaSuccess,
                      onClick = onOpenTemplateManager,
                      testTag = "admin_module_templates",
                    )
                  }
                  if (onOpenFestivalEvents != null) {
                    AdminConsoleDivider()
                    AdminConsoleRow(
                      icon = Icons.Outlined.Celebration,
                      title = stringResource(R.string.admin_events_title),
                      subtitle = stringResource(R.string.admin_events_subtitle),
                      badge = "Live",
                      badgeColor = VynozaSuccess,
                      onClick = onOpenFestivalEvents,
                      testTag = "admin_module_events",
                    )
                  }
                  if (onOpenChallenges != null) {
                    AdminConsoleDivider()
                    AdminConsoleRow(
                      icon = Icons.Outlined.EmojiEvents,
                      title = "VYNOZA Challenges",
                      subtitle = "Create challenges and review participant entries",
                      badge = "New",
                      badgeColor = VynozaSuccess,
                      onClick = onOpenChallenges,
                      testTag = "admin_module_challenges",
                    )
                  }
                  AdminConsoleDivider()
                  AdminConsoleRow(
                    icon = Icons.Outlined.Policy,
                    title = stringResource(R.string.admin_dashboard_moderation),
                    subtitle = stringResource(R.string.admin_dashboard_moderation_desc),
                    badge = if (onOpenModeration != null) "Live" else "Backend N/A",
                    badgeColor = if (onOpenModeration != null) VynozaSuccess else VynozaTextMuted,
                    onClick = {
                      if (onOpenModeration != null) {
                        onOpenModeration()
                      } else {
                        viewModel.selectSection(AdminDashboardSection.MODERATION)
                      }
                    },
                    testTag = "admin_module_moderation",
                  )
                  if (onOpenUpdateDiagnostics != null) {
                    AdminConsoleDivider()
                    AdminConsoleRow(
                      icon = Icons.Outlined.SystemUpdate,
                      title = stringResource(R.string.admin_dashboard_update_diagnostics),
                      subtitle = stringResource(R.string.admin_dashboard_update_diagnostics_desc),
                      badge = "Live",
                      badgeColor = VynozaSuccess,
                      onClick = onOpenUpdateDiagnostics,
                      testTag = "admin_module_update_diagnostics",
                    )
                  }
                  AdminConsoleDivider()
                  AdminConsoleRow(
                    icon = Icons.Outlined.Article,
                    title = stringResource(R.string.admin_dashboard_logs),
                    subtitle = stringResource(R.string.admin_dashboard_logs_desc),
                    badge = "Backend N/A",
                    badgeColor = VynozaTextMuted,
                    onClick = { viewModel.selectSection(AdminDashboardSection.LOGS) },
                    testTag = "admin_module_logs",
                  )
                }
              }
            }

            item(key = "admin_footer") {
              Row(
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Icon(
                  imageVector = Icons.Outlined.AdminPanelSettings,
                  contentDescription = null,
                  tint = VynozaTextMuted,
                  modifier = Modifier.size(16.dp),
                )
                Text(
                  text = "All metrics reflect live server-verified music_tracks records only.",
                  style = MaterialTheme.typography.bodySmall,
                  color = VynozaTextMuted,
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AdminMetricCard(
  label: String,
  value: String,
  accent: Color,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = modifier,
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = VynozaTextSecondary,
      )
      Text(
        text = value,
        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
        color = accent,
      )
    }
  }
}

@Composable
private fun AdminConsoleRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  badge: String,
  badgeColor: Color = VynozaLavenderSoft,
  onClick: () -> Unit,
  testTag: String,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 14.dp)
      .testTag(testTag),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Box(
      modifier = Modifier
        .size(40.dp)
        .clip(RoundedCornerShape(12.dp))
        .background(VynozaSurfaceDeep),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = VynozaLavenderSoft,
        modifier = Modifier.size(20.dp),
      )
    }
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
        color = VynozaTextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = VynozaTextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Text(
      text = badge,
      style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
      color = badgeColor,
    )
    Icon(
      imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
      contentDescription = null,
      tint = VynozaTextMuted,
      modifier = Modifier.size(20.dp),
    )
  }
}

@Composable
private fun AdminConsoleDivider() {
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .padding(start = 68.dp, end = 16.dp)
      .height(0.75.dp)
      .background(VynozaBorderSubtle.copy(alpha = 0.85f))
  )
}
