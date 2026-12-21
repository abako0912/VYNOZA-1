package com.vynoza.app.ui.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.vynoza.app.R
import com.vynoza.app.data.admin.AdminManagedUser
import com.vynoza.app.data.admin.AdminUserFilter
import com.vynoza.app.data.admin.AdminUserPublicPost
import com.vynoza.app.data.admin.AdminUserReport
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
import java.text.DateFormat
import java.util.Date

@Composable
fun AdminUsersScreen(
  viewModel: AdminUsersViewModel,
  onBack: () -> Unit,
  onOpenPublicProfile: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
  val activeFilter by viewModel.activeFilter.collectAsStateWithLifecycle()
  val detailState by viewModel.detailState.collectAsStateWithLifecycle()
  val bannerMessage by viewModel.bannerMessage.collectAsStateWithLifecycle()

  val activeDetail = detailState
  if (activeDetail != null) {
    BackHandler(onBack = viewModel::closeUserDetail)
    AdminUserDetailScreen(
      state = activeDetail,
      isSelf = activeDetail.targetUser.uid.isNotBlank() && activeDetail.targetUser.uid == viewModel.currentAdminUid,
      onBack = viewModel::closeUserDetail,
      onOpenPublicProfile = { onOpenPublicProfile(activeDetail.targetUser.uid) },
      onRestrict = { reason -> viewModel.restrictUser(activeDetail.targetUser.uid, reason) },
      onRestore = { viewModel.restoreUser(activeDetail.targetUser.uid) },
      modifier = modifier,
    )
    return
  }

  BackHandler(onBack = onBack)

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .drawBehind {
        drawRect(
          brush = Brush.radialGradient(
            colors = listOf(
              VynozaPurplePrimary.copy(alpha = 0.2f),
              VynozaObsidian.copy(alpha = 0f),
            ),
            center = Offset(size.width * 0.5f, size.height * 0.08f),
            radius = size.maxDimension * 0.65f,
          )
        )
      }
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("admin_users_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 640.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.size(48.dp).testTag("admin_users_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.admin_dashboard_back),
            tint = VynozaTextPrimary,
          )
        }
        Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
          Text(
            text = stringResource(R.string.admin_dashboard_users),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
          )
          Text(
            text = stringResource(R.string.admin_users_subtitle),
            style = MaterialTheme.typography.labelSmall,
            color = VynozaLavenderSoft,
          )
        }
        IconButton(
          onClick = viewModel::refresh,
          modifier = Modifier.size(48.dp).testTag("admin_users_refresh_button"),
        ) {
          Icon(
            imageVector = Icons.Outlined.Refresh,
            contentDescription = stringResource(R.string.admin_music_refresh),
            tint = VynozaLavenderSoft,
          )
        }
      }

      when (val state = uiState) {
        AdminUsersUiState.Loading -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
              color = VynozaPurplePrimary,
              modifier = Modifier.testTag("admin_users_loading"),
            )
          }
        }

        is AdminUsersUiState.AccessDenied -> {
          Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Surface(
              shape = RoundedCornerShape(22.dp),
              color = VynozaSurfaceElevated,
              border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.55f)),
              modifier = Modifier.fillMaxWidth().testTag("admin_users_access_denied"),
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

        is AdminUsersUiState.Error -> {
          Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            VynozaErrorCard(
              message = state.message,
              onRetry = viewModel::refresh,
              modifier = Modifier.testTag("admin_users_error"),
            )
          }
        }

        is AdminUsersUiState.Ready -> {
          LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("admin_users_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            if (!bannerMessage.isNullOrBlank()) {
              item(key = "banner") {
                Surface(
                  shape = RoundedCornerShape(14.dp),
                  color = VynozaError.copy(alpha = 0.15f),
                  border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.45f)),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                      text = bannerMessage.orEmpty(),
                      style = MaterialTheme.typography.bodySmall,
                      color = VynozaTextPrimary,
                      modifier = Modifier.weight(1f),
                    )
                    IconButton(
                      onClick = viewModel::clearBanner,
                      modifier = Modifier.size(48.dp),
                    ) {
                      Icon(Icons.Outlined.Close, contentDescription = "Dismiss", tint = VynozaTextSecondary)
                    }
                  }
                }
              }
            }

            item(key = "metrics_grid") {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  UserMetricCard(
                    label = stringResource(R.string.admin_users_total),
                    value = state.totalUsers.toString(),
                    accent = VynozaLavenderSoft,
                    modifier = Modifier.weight(1f).testTag("admin_users_total_count"),
                  )
                  UserMetricCard(
                    label = stringResource(R.string.admin_users_active),
                    value = state.activeUsers.toString(),
                    accent = VynozaSuccess,
                    modifier = Modifier.weight(1f),
                  )
                }
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  UserMetricCard(
                    label = stringResource(R.string.admin_users_restricted),
                    value = state.restrictedUsers.toString(),
                    accent = VynozaError,
                    modifier = Modifier.weight(1f),
                  )
                  UserMetricCard(
                    label = stringResource(R.string.admin_users_reported),
                    value = state.reportedUsers.toString(),
                    accent = VynozaWarning,
                    modifier = Modifier.weight(1f),
                  )
                }
              }
            }

            if (!state.authLookupAvailable) {
              item(key = "auth_notice") {
                Surface(
                  shape = RoundedCornerShape(12.dp),
                  color = VynozaWarning.copy(alpha = 0.12f),
                  border = BorderStroke(1.dp, VynozaWarning.copy(alpha = 0.35f)),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Text(
                    text = stringResource(R.string.admin_users_auth_lookup_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = VynozaTextSecondary,
                    modifier = Modifier.padding(12.dp),
                  )
                }
              }
            }

            item(key = "search_bar") {
              OutlinedTextField(
                value = searchQuery,
                onValueChange = viewModel::updateSearchQuery,
                placeholder = { Text(stringResource(R.string.admin_users_search_hint), color = VynozaTextMuted) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, tint = VynozaLavenderSoft) },
                trailingIcon = {
                  if (searchQuery.isNotEmpty()) {
                    IconButton(
                      onClick = { viewModel.updateSearchQuery("") },
                      modifier = Modifier.size(48.dp).testTag("admin_users_search_clear"),
                    ) {
                      Icon(Icons.Outlined.Close, contentDescription = "Clear search", tint = VynozaTextSecondary)
                    }
                  }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                  focusedContainerColor = VynozaSurfaceElevated,
                  unfocusedContainerColor = VynozaSurfaceDeep,
                  focusedBorderColor = VynozaPurplePrimary,
                  unfocusedBorderColor = VynozaBorderSubtle,
                  focusedTextColor = VynozaTextPrimary,
                  unfocusedTextColor = VynozaTextPrimary,
                ),
                modifier = Modifier.fillMaxWidth().testTag("admin_users_search_input"),
              )
            }

            item(key = "filter_chips") {
              Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                AdminUserFilter.entries.forEach { filter ->
                  FilterChip(
                    selected = activeFilter == filter,
                    onClick = { viewModel.selectFilter(filter) },
                    label = { Text(filter.label) },
                    colors = FilterChipDefaults.filterChipColors(
                      selectedContainerColor = VynozaVioletContainer,
                      selectedLabelColor = VynozaLavenderSoft,
                      containerColor = VynozaSurfaceDeep,
                      labelColor = VynozaTextSecondary,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                      enabled = true,
                      selected = activeFilter == filter,
                      borderColor = VynozaBorderSubtle,
                      selectedBorderColor = VynozaPurplePrimary,
                    ),
                    modifier = Modifier.testTag("admin_users_filter_${filter.wireValue}"),
                  )
                }
              }
            }

            if (state.users.isEmpty()) {
              item(key = "empty") {
                Surface(
                  shape = RoundedCornerShape(18.dp),
                  color = VynozaSurfaceElevated,
                  border = BorderStroke(1.dp, VynozaBorderSubtle),
                  modifier = Modifier.fillMaxWidth().testTag("admin_users_empty"),
                ) {
                  Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    Icon(Icons.Outlined.Group, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(32.dp))
                    Text(
                      text = if (activeFilter == AdminUserFilter.REPORTED && !state.hasReportsData) {
                        stringResource(R.string.admin_users_empty_reports)
                      } else {
                        stringResource(R.string.admin_users_empty)
                      },
                      style = MaterialTheme.typography.bodyMedium,
                      color = VynozaTextSecondary,
                    )
                  }
                }
              }
            } else {
              items(items = state.users, key = { it.uid }) { user ->
                AdminUserRowCard(
                  user = user,
                  onClick = { viewModel.openUserDetail(user) },
                )
              }

              if (state.nextOffset != null) {
                item(key = "load_more") {
                  OutlinedButton(
                    onClick = { viewModel.loadUsers(reset = false) },
                    enabled = !state.isLoadingMore,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("admin_users_load_more"),
                  ) {
                    if (state.isLoadingMore) {
                      CircularProgressIndicator(modifier = Modifier.size(18.dp), color = VynozaLavenderSoft, strokeWidth = 2.dp)
                    } else {
                      Text("Load more (${state.filteredTotal - state.users.size} remaining)", color = VynozaLavenderSoft)
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun UserMetricCard(
  label: String,
  value: String,
  accent: Color,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = modifier,
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        text = value,
        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
        color = accent,
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = VynozaTextSecondary,
      )
    }
  }
}

@Composable
private fun AdminUserRowCard(
  user: AdminManagedUser,
  onClick: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(
      1.dp,
      if (user.isRestricted) VynozaError.copy(alpha = 0.45f) else VynozaBorderSubtle,
    ),
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(18.dp))
      .clickable(onClick = onClick)
      .testTag("admin_user_row_${user.uid}"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      AdminUserAvatar(avatarUrl = user.avatarUrl, displayName = user.displayName, sizeDp = 48)
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = user.displayName.ifBlank { user.username.ifBlank { "VYNOZA User" } },
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = VynozaTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          StatusBadge(
            text = if (user.isRestricted) "Restricted" else "Active",
            color = if (user.isRestricted) VynozaError else VynozaSuccess,
          )
        }
        val handle = if (user.username.isNotBlank()) "@${user.username}" else user.uid
        Text(
          text = handle,
          style = MaterialTheme.typography.bodySmall,
          color = VynozaLavenderSoft,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (!user.email.isNullOrBlank()) {
          Text(
            text = user.email,
            style = MaterialTheme.typography.bodySmall,
            color = VynozaTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
          Text(
            text = "${user.followersCount} followers • ${user.followingCount} following",
            style = MaterialTheme.typography.labelSmall,
            color = VynozaTextMuted,
          )
          if (user.reportsCount > 0) {
            Text(
              text = "${user.reportsCount} report${if (user.reportsCount == 1) "" else "s"}",
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
              color = VynozaWarning,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun AdminUserDetailScreen(
  state: AdminUserDetailState,
  isSelf: Boolean,
  onBack: () -> Unit,
  onOpenPublicProfile: () -> Unit,
  onRestrict: (String) -> Unit,
  onRestore: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val user = state.targetUser
  val focusManager = LocalFocusManager.current
  var showRestrictDialog by remember { mutableStateOf(false) }
  var showRestoreDialog by remember { mutableStateOf(false) }
  var restrictionReason by remember { mutableStateOf("") }

  if (showRestrictDialog) {
    AlertDialog(
      onDismissRequest = { showRestrictDialog = false },
      containerColor = VynozaSurfaceElevated,
      modifier = Modifier.testTag("admin_user_restrict_dialog"),
      title = {
        Text(
          text = stringResource(R.string.admin_users_restrict_confirm_title),
          color = VynozaTextPrimary,
        )
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            text = stringResource(
              R.string.admin_users_restrict_confirm_body,
              if (user.username.isNotBlank()) "@${user.username}" else user.uid,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = VynozaTextSecondary,
          )
          OutlinedTextField(
            value = restrictionReason,
            onValueChange = { restrictionReason = it.take(240) },
            label = { Text("Reason (optional)") },
            singleLine = false,
            maxLines = 3,
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = VynozaPurplePrimary,
              unfocusedBorderColor = VynozaBorderSubtle,
              focusedTextColor = VynozaTextPrimary,
              unfocusedTextColor = VynozaTextPrimary,
            ),
            modifier = Modifier.fillMaxWidth().testTag("admin_user_restrict_reason_input"),
          )
        }
      },
      dismissButton = {
        TextButton(onClick = {
          focusManager.clearFocus()
          showRestrictDialog = false
        }) {
          Text(stringResource(R.string.cancel), color = VynozaTextSecondary)
        }
      },
      confirmButton = {
        Button(
          onClick = {
            focusManager.clearFocus()
            showRestrictDialog = false
            onRestrict(restrictionReason)
            restrictionReason = ""
          },
          colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
          modifier = Modifier.testTag("admin_user_confirm_restrict_button"),
        ) {
          Text(stringResource(R.string.admin_users_restrict_action))
        }
      },
    )
  }

  if (showRestoreDialog) {
    AlertDialog(
      onDismissRequest = { showRestoreDialog = false },
      containerColor = VynozaSurfaceElevated,
      modifier = Modifier.testTag("admin_user_restore_dialog"),
      title = {
        Text(
          text = stringResource(R.string.admin_users_restore_confirm_title),
          color = VynozaTextPrimary,
        )
      },
      text = {
        Text(
          text = stringResource(
            R.string.admin_users_restore_confirm_body,
            if (user.username.isNotBlank()) "@${user.username}" else user.uid,
          ),
          style = MaterialTheme.typography.bodyMedium,
          color = VynozaTextSecondary,
        )
      },
      dismissButton = {
        TextButton(onClick = { showRestoreDialog = false }) {
          Text(stringResource(R.string.cancel), color = VynozaTextSecondary)
        }
      },
      confirmButton = {
        Button(
          onClick = {
            showRestoreDialog = false
            onRestore()
          },
          colors = ButtonDefaults.buttonColors(containerColor = VynozaSuccess),
          modifier = Modifier.testTag("admin_user_confirm_restore_button"),
        ) {
          Text(stringResource(R.string.admin_users_restore_action), color = VynozaObsidian)
        }
      },
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(VynozaObsidian)
      .statusBarsPadding()
      .navigationBarsPadding()
      .testTag("admin_user_detail_screen"),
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
          text = stringResource(R.string.admin_users_detail_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = VynozaTextPrimary,
          modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
      }

      LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("admin_user_detail_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        if (!state.actionBanner.isNullOrBlank()) {
          item(key = "action_banner") {
            val tone = if (state.isActionError) VynozaError else VynozaSuccess
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = tone.copy(alpha = 0.14f),
              border = BorderStroke(1.dp, tone.copy(alpha = 0.45f)),
              modifier = Modifier.fillMaxWidth().testTag("admin_user_action_banner"),
            ) {
              Text(
                text = state.actionBanner,
                style = MaterialTheme.typography.bodySmall,
                color = VynozaTextPrimary,
                modifier = Modifier.padding(12.dp),
              )
            }
          }
        }

        item(key = "header") {
          Surface(
            shape = RoundedCornerShape(22.dp),
            color = VynozaSurfaceElevated,
            border = BorderStroke(1.dp, VynozaBorderSubtle),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(18.dp),
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
              ) {
                AdminUserAvatar(avatarUrl = user.avatarUrl, displayName = user.displayName, sizeDp = 64)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                  Text(
                    text = user.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = VynozaTextPrimary,
                  )
                  Text(
                    text = if (user.username.isNotBlank()) "@${user.username}" else user.uid,
                    style = MaterialTheme.typography.bodyMedium,
                    color = VynozaLavenderSoft,
                  )
                  StatusBadge(
                    text = if (user.isRestricted) "Restricted" else "Active",
                    color = if (user.isRestricted) VynozaError else VynozaSuccess,
                  )
                }
              }

              if (user.bio.isNotBlank()) {
                Text(text = user.bio, style = MaterialTheme.typography.bodySmall, color = VynozaTextSecondary)
              }

              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                MiniStat("Followers", user.followersCount.toString())
                MiniStat("Following", user.followingCount.toString())
                MiniStat("Videos", user.videosCount.toString())
              }

              DetailLine("UID", user.uid)
              if (!user.email.isNullOrBlank()) DetailLine("Email", user.email)
              DetailLine("Visibility", if (user.privateAccount) "Private" else if (user.discoverable) "Public" else "Hidden")
              DetailLine("Account Tier", user.accountTier)
              DetailLine("Created", formatDateMs(user.createdAtMs))
              user.lastLoginAtMs?.let { DetailLine("Last Sign-in", formatDateMs(it)) }

              if (user.isRestricted && user.restrictedReason.isNotBlank()) {
                Surface(
                  shape = RoundedCornerShape(12.dp),
                  color = VynozaError.copy(alpha = 0.12f),
                  border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.4f)),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Restriction reason", style = MaterialTheme.typography.labelSmall, color = VynozaError)
                    Text(user.restrictedReason, style = MaterialTheme.typography.bodySmall, color = VynozaTextPrimary)
                    user.restrictedAtMs?.let {
                      Text(
                        text = "Updated ${formatDateMs(it)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = VynozaTextMuted,
                      )
                    }
                  }
                }
              }
            }
          }
        }

        item(key = "actions") {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
              onClick = onOpenPublicProfile,
              shape = RoundedCornerShape(14.dp),
              border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.65f)),
              modifier = Modifier.fillMaxWidth().height(48.dp).testTag("admin_user_view_profile_button"),
            ) {
              Icon(Icons.Outlined.Person, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.size(8.dp))
              Text(stringResource(R.string.admin_users_view_profile), color = VynozaLavenderSoft)
            }

            if (!isSelf) {
              if (user.isRestricted) {
                Button(
                  onClick = { showRestoreDialog = true },
                  enabled = !state.isMutating,
                  colors = ButtonDefaults.buttonColors(containerColor = VynozaSuccess),
                  shape = RoundedCornerShape(14.dp),
                  modifier = Modifier.fillMaxWidth().height(48.dp).testTag("admin_user_restore_button"),
                ) {
                  Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = VynozaObsidian, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.size(8.dp))
                  Text(
                    if (state.isMutating) "Restoring..." else stringResource(R.string.admin_users_restore_action),
                    color = VynozaObsidian,
                  )
                }
              } else {
                Button(
                  onClick = { showRestrictDialog = true },
                  enabled = !state.isMutating,
                  colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
                  shape = RoundedCornerShape(14.dp),
                  modifier = Modifier.fillMaxWidth().height(48.dp).testTag("admin_user_restrict_button"),
                ) {
                  Icon(Icons.Outlined.Block, contentDescription = null, tint = VynozaTextPrimary, modifier = Modifier.size(18.dp))
                  Spacer(modifier = Modifier.size(8.dp))
                  Text(
                    if (state.isMutating) "Restricting..." else stringResource(R.string.admin_users_restrict_action),
                    color = VynozaTextPrimary,
                  )
                }
              }
            }
          }
        }

        if (state.isLoading) {
          item(key = "detail_loading") {
            Box(modifier = Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
              CircularProgressIndicator(color = VynozaPurplePrimary)
            }
          }
        } else if (state.errorMessage != null) {
          item(key = "detail_error") {
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = VynozaError.copy(alpha = 0.12f),
              border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.35f)),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(state.errorMessage, style = MaterialTheme.typography.bodySmall, color = VynozaTextPrimary, modifier = Modifier.padding(14.dp))
            }
          }
        } else {
          val posts = state.detail?.posts.orEmpty()
          item(key = "posts_header") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Icon(Icons.Outlined.VideoLibrary, contentDescription = null, tint = VynozaLavenderSoft, modifier = Modifier.size(18.dp))
              Text(
                text = "Public Posts (${posts.size})",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = VynozaTextPrimary,
              )
            }
          }
          if (posts.isEmpty()) {
            item(key = "posts_empty") {
              Text(
                text = "No public posts found for this account.",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaTextMuted,
              )
            }
          } else {
            items(items = posts, key = { it.videoId }) { post ->
              AdminPostSummaryCard(post)
            }
          }

          val reports = state.detail?.reports.orEmpty()
          item(key = "reports_header") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Icon(Icons.Outlined.ReportProblem, contentDescription = null, tint = VynozaWarning, modifier = Modifier.size(18.dp))
              Text(
                text = "Reports (${reports.size})",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = VynozaTextPrimary,
              )
            }
          }
          if (reports.isEmpty()) {
            item(key = "reports_empty") {
              Text(
                text = "No reports recorded against this account.",
                style = MaterialTheme.typography.bodySmall,
                color = VynozaTextMuted,
              )
            }
          } else {
            items(items = reports, key = { it.reportId }) { report ->
              AdminReportCard(report)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AdminPostSummaryCard(post: AdminUserPublicPost) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(
        text = post.caption.ifBlank { "(No caption)" },
        style = MaterialTheme.typography.bodyMedium,
        color = VynozaTextPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = "${post.likesCount} likes • ${post.commentsCount} comments • ${post.sharesCount} shares • ${formatDateMs(post.createdAtMs)}",
        style = MaterialTheme.typography.labelSmall,
        color = VynozaTextMuted,
      )
    }
  }
}

@Composable
private fun AdminReportCard(report: AdminUserReport) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaWarning.copy(alpha = 0.4f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(text = report.reason, style = MaterialTheme.typography.bodyMedium, color = VynozaTextPrimary)
      Text(
        text = "Status: ${report.status} • Reported ${formatDateMs(report.createdAtMs)}",
        style = MaterialTheme.typography.labelSmall,
        color = VynozaTextMuted,
      )
    }
  }
}

@Composable
private fun AdminUserAvatar(
  avatarUrl: String?,
  displayName: String,
  sizeDp: Int,
) {
  val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "V"
  Box(
    modifier = Modifier
      .size(sizeDp.dp)
      .clip(CircleShape)
      .background(VynozaVioletContainer)
      .border(1.5.dp, VynozaPurplePrimary.copy(alpha = 0.65f), CircleShape),
    contentAlignment = Alignment.Center,
  ) {
    if (!avatarUrl.isNullOrBlank()) {
      AsyncImage(
        model = avatarUrl,
        contentDescription = "$displayName avatar",
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize().clip(CircleShape),
      )
    } else {
      Text(
        text = initial,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        color = VynozaLavenderSoft,
      )
    }
  }
}

@Composable
private fun StatusBadge(text: String, color: Color) {
  Surface(
    shape = RoundedCornerShape(999.dp),
    color = color.copy(alpha = 0.16f),
    border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
      color = color,
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
    )
  }
}

@Composable
private fun MiniStat(label: String, value: String) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(text = value, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = VynozaTextPrimary)
    Text(text = label, style = MaterialTheme.typography.labelSmall, color = VynozaTextMuted)
  }
}

@Composable
private fun DetailLine(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.Top,
  ) {
    Text(text = label, style = MaterialTheme.typography.bodySmall, color = VynozaTextMuted)
    Spacer(modifier = Modifier.size(12.dp))
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
      color = VynozaTextPrimary,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private fun formatDateMs(ms: Long): String {
  if (ms <= 0L) return "Not available"
  return runCatching {
    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
  }.getOrDefault("Not available")
}
