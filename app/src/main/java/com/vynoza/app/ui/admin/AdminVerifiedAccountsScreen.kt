package com.vynoza.app.ui.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.vynoza.app.R
import com.vynoza.app.data.admin.AdminVerificationAuditEntry
import com.vynoza.app.data.admin.AdminVerifiedAccount
import com.vynoza.app.ui.components.VynozaErrorCard
import com.vynoza.app.ui.components.VynozaVerifiedBadge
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
import java.text.DateFormat
import java.util.Date

@Composable
fun AdminVerifiedAccountsScreen(
  viewModel: AdminVerifiedAccountsViewModel,
  onBack: () -> Unit,
  onOpenPublicProfile: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()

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
      .testTag("admin_verified_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(modifier = Modifier.fillMaxSize().widthIn(max = 640.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.size(48.dp).testTag("admin_verified_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.admin_dashboard_back),
            tint = VynozaTextPrimary,
          )
        }
        Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
          Text(
            text = stringResource(R.string.admin_dashboard_verified),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = VynozaTextPrimary,
          )
          Text(
            text = stringResource(R.string.admin_verified_subtitle),
            style = MaterialTheme.typography.labelSmall,
            color = VynozaLavenderSoft,
          )
        }
        IconButton(
          onClick = viewModel::refresh,
          modifier = Modifier.size(48.dp).testTag("admin_verified_refresh_button"),
        ) {
          Icon(
            imageVector = Icons.Outlined.Refresh,
            contentDescription = stringResource(R.string.admin_refresh),
            tint = VynozaLavenderSoft,
          )
        }
      }

      when (val state = uiState) {
        AdminVerifiedAccountsUiState.Loading -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
              color = VynozaPurplePrimary,
              modifier = Modifier.testTag("admin_verified_loading"),
            )
          }
        }

        is AdminVerifiedAccountsUiState.AccessDenied -> {
          Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Surface(
              shape = RoundedCornerShape(22.dp),
              color = VynozaSurfaceElevated,
              border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.55f)),
              modifier = Modifier.fillMaxWidth().testTag("admin_verified_access_denied"),
            ) {
              Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
              ) {
                Box(
                  modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(VynozaError.copy(alpha = 0.16f)),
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

        is AdminVerifiedAccountsUiState.Error -> {
          Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            VynozaErrorCard(
              message = state.message,
              onRetry = viewModel::refresh,
              modifier = Modifier.testTag("admin_verified_error"),
            )
          }
        }

        is AdminVerifiedAccountsUiState.Ready -> {
          LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("admin_verified_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            item(key = "verified_summary") {
              Surface(
                shape = RoundedCornerShape(20.dp),
                color = VynozaVioletContainer.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth().testTag("admin_verified_total_card"),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(18.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                  Box(
                    modifier = Modifier
                      .size(48.dp)
                      .clip(RoundedCornerShape(14.dp))
                      .background(VynozaPurplePrimary.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center,
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.Verified,
                      contentDescription = null,
                      tint = VynozaLavenderSoft,
                      modifier = Modifier.size(26.dp),
                    )
                  }
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                      text = stringResource(R.string.admin_verified_total_label),
                      style = MaterialTheme.typography.labelMedium,
                      color = VynozaLavenderSoft,
                    )
                    Text(
                      text = state.totalVerified.toString(),
                      style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                      color = VynozaTextPrimary,
                      modifier = Modifier.testTag("admin_verified_total_count"),
                    )
                    Text(
                      text = stringResource(R.string.admin_verified_owner_note),
                      style = MaterialTheme.typography.bodySmall,
                      color = VynozaTextSecondary,
                    )
                  }
                }
              }
            }

            val banner = state.bannerMessage
            if (!banner.isNullOrBlank()) {
              item(key = "verified_banner") {
                val accent = if (state.isBannerError) VynozaError else VynozaSuccess
                Surface(
                  shape = RoundedCornerShape(14.dp),
                  color = accent.copy(alpha = 0.14f),
                  border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
                  modifier = Modifier.fillMaxWidth().testTag("admin_verified_banner"),
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    Text(
                      text = banner,
                      style = MaterialTheme.typography.bodySmall,
                      color = VynozaTextPrimary,
                      modifier = Modifier.weight(1f),
                    )
                    IconButton(
                      onClick = viewModel::clearBanner,
                      modifier = Modifier.size(48.dp).testTag("admin_verified_banner_dismiss"),
                    ) {
                      Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.admin_verified_dismiss),
                        tint = VynozaTextSecondary,
                        modifier = Modifier.size(18.dp),
                      )
                    }
                  }
                }
              }
            }

            item(key = "verified_search_bar") {
              OutlinedTextField(
                value = searchQuery,
                onValueChange = viewModel::updateSearchQuery,
                placeholder = {
                  Text(
                    text = stringResource(R.string.admin_verified_search_hint),
                    color = VynozaTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                },
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = VynozaLavenderSoft,
                  )
                },
                trailingIcon = {
                  if (searchQuery.isNotEmpty()) {
                    IconButton(
                      onClick = viewModel::clearSearch,
                      modifier = Modifier.size(48.dp).testTag("admin_verified_search_clear"),
                    ) {
                      Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.admin_verified_clear_search),
                        tint = VynozaTextSecondary,
                      )
                    }
                  }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                  focusedContainerColor = VynozaSurfaceElevated,
                  unfocusedContainerColor = VynozaSurfaceElevated,
                  focusedBorderColor = VynozaPurplePrimary,
                  unfocusedBorderColor = VynozaBorderSubtle,
                  focusedTextColor = VynozaTextPrimary,
                  unfocusedTextColor = VynozaTextPrimary,
                  cursorColor = VynozaPurplePrimary,
                ),
                modifier = Modifier.fillMaxWidth().testTag("admin_verified_search_input"),
              )
            }

            if (searchQuery.isNotBlank()) {
              item(key = "search_heading") {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Text(
                    text = stringResource(R.string.admin_verified_search_results_heading),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = VynozaLavenderSoft,
                  )
                  if (state.isRefreshing) {
                    CircularProgressIndicator(
                      strokeWidth = 2.dp,
                      color = VynozaPurplePrimary,
                      modifier = Modifier.size(14.dp),
                    )
                  }
                }
              }

              if (state.searchResults.isEmpty()) {
                item(key = "search_empty") {
                  Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = VynozaSurfaceElevated,
                    border = BorderStroke(1.dp, VynozaBorderSubtle),
                    modifier = Modifier.fillMaxWidth().testTag("admin_verified_search_empty"),
                  ) {
                    Text(
                      text = stringResource(R.string.admin_verified_search_empty),
                      style = MaterialTheme.typography.bodyMedium,
                      color = VynozaTextSecondary,
                      modifier = Modifier.padding(16.dp),
                    )
                  }
                }
              } else {
                items(
                  items = state.searchResults,
                  key = { "search_${it.uid}" },
                ) { account ->
                  AdminVerifiedAccountRow(
                    account = account,
                    isMutating = state.mutatingUserId == account.uid,
                    anyMutating = state.mutatingUserId != null,
                    onOpenProfile = { onOpenPublicProfile(account.uid) },
                    onGrant = { viewModel.grantBadge(account) },
                    onRequestRevoke = { viewModel.requestRevoke(account) },
                    testTagPrefix = "search_account_${account.uid}",
                  )
                }
              }
            }

            item(key = "current_heading") {
              Text(
                text = stringResource(R.string.admin_verified_current_heading),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = VynozaLavenderSoft,
                modifier = Modifier.padding(start = 4.dp, top = 6.dp),
              )
            }

            if (state.verifiedAccounts.isEmpty()) {
              item(key = "current_empty") {
                Surface(
                  shape = RoundedCornerShape(16.dp),
                  color = VynozaSurfaceElevated,
                  border = BorderStroke(1.dp, VynozaBorderSubtle),
                  modifier = Modifier.fillMaxWidth().testTag("admin_verified_current_empty"),
                ) {
                  Text(
                    text = stringResource(R.string.admin_verified_current_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = VynozaTextSecondary,
                    modifier = Modifier.padding(16.dp),
                  )
                }
              }
            } else {
              items(
                items = state.verifiedAccounts,
                key = { "verified_${it.uid}" },
              ) { account ->
                AdminVerifiedAccountRow(
                  account = account,
                  isMutating = state.mutatingUserId == account.uid,
                  anyMutating = state.mutatingUserId != null,
                  onOpenProfile = { onOpenPublicProfile(account.uid) },
                  onGrant = { viewModel.grantBadge(account) },
                  onRequestRevoke = { viewModel.requestRevoke(account) },
                  testTagPrefix = "verified_account_${account.uid}",
                )
              }
            }

            item(key = "audit_heading") {
              Row(
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(
                  imageVector = Icons.Outlined.History,
                  contentDescription = null,
                  tint = VynozaLavenderSoft,
                  modifier = Modifier.size(18.dp),
                )
                Text(
                  text = stringResource(R.string.admin_verified_audit_heading),
                  style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                  color = VynozaLavenderSoft,
                )
              }
            }

            if (state.auditLogs.isEmpty()) {
              item(key = "audit_empty") {
                Surface(
                  shape = RoundedCornerShape(16.dp),
                  color = VynozaSurfaceElevated,
                  border = BorderStroke(1.dp, VynozaBorderSubtle),
                  modifier = Modifier.fillMaxWidth().testTag("admin_verified_audit_empty"),
                ) {
                  Text(
                    text = stringResource(R.string.admin_verified_audit_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = VynozaTextSecondary,
                    modifier = Modifier.padding(16.dp),
                  )
                }
              }
            } else {
              items(
                items = state.auditLogs,
                key = { "audit_${it.auditId}" },
              ) { entry ->
                AdminVerificationAuditRow(entry = entry)
              }
            }
          }

          val revokeTarget = state.pendingRevokeAccount
          if (revokeTarget != null) {
            val targetLabel =
              revokeTarget.username.takeIf { it.isNotBlank() }?.let { "@$it" }
                ?: revokeTarget.displayName.ifBlank { revokeTarget.uid }
            AlertDialog(
              onDismissRequest = viewModel::dismissRevokeDialog,
              containerColor = VynozaSurfaceElevated,
              titleContentColor = VynozaTextPrimary,
              textContentColor = VynozaTextSecondary,
              title = {
                Text(
                  text = stringResource(R.string.admin_verified_revoke_dialog_title),
                  style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                )
              },
              text = {
                Text(
                  text = stringResource(R.string.admin_verified_revoke_dialog_body, targetLabel),
                  style = MaterialTheme.typography.bodyMedium,
                )
              },
              confirmButton = {
                Button(
                  onClick = viewModel::confirmRevoke,
                  colors = ButtonDefaults.buttonColors(containerColor = VynozaError),
                  shape = RoundedCornerShape(12.dp),
                  modifier = Modifier.height(48.dp).testTag("admin_verified_revoke_confirm"),
                ) {
                  Text(stringResource(R.string.admin_verified_revoke_confirm))
                }
              },
              dismissButton = {
                TextButton(
                  onClick = viewModel::dismissRevokeDialog,
                  modifier = Modifier.height(48.dp).testTag("admin_verified_revoke_cancel"),
                ) {
                  Text(stringResource(R.string.cancel), color = VynozaLavenderSoft)
                }
              },
            )
          }
        }
      }
    }
  }
}

@Composable
private fun AdminVerifiedAccountRow(
  account: AdminVerifiedAccount,
  isMutating: Boolean,
  anyMutating: Boolean,
  onOpenProfile: () -> Unit,
  onGrant: () -> Unit,
  onRequestRevoke: () -> Unit,
  testTagPrefix: String,
) {
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(
      width = 1.dp,
      color = if (account.isOwnerProtected) VynozaPurplePrimary.copy(alpha = 0.6f) else VynozaBorderSubtle,
    ),
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(18.dp))
      .clickable(onClick = onOpenProfile)
      .testTag(testTagPrefix),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Box(
        modifier = Modifier
          .size(46.dp)
          .clip(CircleShape)
          .background(VynozaSurfaceDeep)
          .border(1.dp, VynozaBorderSubtle, CircleShape),
        contentAlignment = Alignment.Center,
      ) {
        if (!account.avatarUrl.isNullOrBlank()) {
          AsyncImage(
            model = account.avatarUrl,
            contentDescription = account.displayName.ifBlank { account.username },
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        } else {
          Icon(
            imageVector = Icons.Outlined.Person,
            contentDescription = null,
            tint = VynozaLavenderSoft,
            modifier = Modifier.size(22.dp),
          )
        }
      }

      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Text(
            text = account.displayName.ifBlank { account.username.ifBlank { account.uid } },
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            color = VynozaTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (account.isVerified) {
            VynozaVerifiedBadge(size = 15.dp)
          }
        }
        if (account.username.isNotBlank()) {
          Text(
            text = "@${account.username}",
            style = MaterialTheme.typography.bodySmall,
            color = VynozaLavenderSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Text(
          text = "UID: ${account.uid}",
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextMuted,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (account.isOwnerProtected) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(top = 2.dp),
          ) {
            Icon(
              imageVector = Icons.Outlined.Shield,
              contentDescription = null,
              tint = VynozaLavenderSoft,
              modifier = Modifier.size(13.dp),
            )
            Text(
              text = stringResource(R.string.admin_verified_owner_protected),
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
              color = VynozaLavenderSoft,
            )
          }
        } else if (account.isVerified) {
          Text(
            text = stringResource(R.string.admin_verified_source_admin),
            style = MaterialTheme.typography.labelSmall,
            color = VynozaSuccess,
          )
        }
      }

      if (isMutating) {
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(
            strokeWidth = 2.dp,
            color = VynozaPurplePrimary,
            modifier = Modifier.size(20.dp),
          )
        }
      } else if (account.isOwnerProtected) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = VynozaPurplePrimary.copy(alpha = 0.2f),
          border = BorderStroke(1.dp, VynozaPurplePrimary.copy(alpha = 0.5f)),
          modifier = Modifier.testTag("${testTagPrefix}_owner_pill"),
        ) {
          Text(
            text = "Owner",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = VynozaLavenderSoft,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
          )
        }
      } else if (account.isVerified) {
        OutlinedButton(
          onClick = onRequestRevoke,
          enabled = !anyMutating,
          border = BorderStroke(1.dp, VynozaError.copy(alpha = 0.65f)),
          shape = RoundedCornerShape(12.dp),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
          modifier = Modifier.height(48.dp).testTag("${testTagPrefix}_revoke_button"),
        ) {
          Text(
            text = stringResource(R.string.admin_verified_remove),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = VynozaError,
          )
        }
      } else {
        Button(
          onClick = onGrant,
          enabled = !anyMutating,
          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
          shape = RoundedCornerShape(12.dp),
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
          modifier = Modifier.height(48.dp).testTag("${testTagPrefix}_grant_button"),
        ) {
          Text(
            text = stringResource(R.string.admin_verified_grant),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
          )
        }
      }
    }
  }
}

@Composable
private fun AdminVerificationAuditRow(entry: AdminVerificationAuditEntry) {
  val isGrant = entry.action == "verified_badge_granted"
  val accent = if (isGrant) VynozaSuccess else VynozaError
  val formattedTime =
    remember(entry.createdAtMs) {
      if (entry.createdAtMs > 0L) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
          .format(Date(entry.createdAtMs))
      } else {
        "Unknown time"
      }
    }
  val actorLabel = entry.actorUsername?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: entry.actorUid
  val targetLabel = entry.targetUsername?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: entry.targetUserId

  Surface(
    shape = RoundedCornerShape(14.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier = Modifier.fillMaxWidth().testTag("admin_verified_audit_${entry.auditId}"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text =
            if (isGrant) stringResource(R.string.admin_verified_audit_granted)
            else stringResource(R.string.admin_verified_audit_revoked),
          style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
          color = accent,
        )
        Text(
          text = formattedTime,
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextMuted,
        )
      }
      Text(
        text = "Target: $targetLabel (${entry.targetUserId})",
        style = MaterialTheme.typography.bodySmall,
        color = VynozaTextPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = "Admin: $actorLabel",
        style = MaterialTheme.typography.labelSmall,
        color = VynozaTextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (entry.note.isNotBlank()) {
        Spacer(modifier = Modifier.height(1.dp))
        Text(
          text = entry.note,
          style = MaterialTheme.typography.labelSmall,
          color = VynozaTextMuted,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}
