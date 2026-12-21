package com.vynoza.app.ui.profile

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Group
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.vynoza.app.R
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.ui.components.VynozaCreatorAvatar
import com.vynoza.app.ui.components.VynozaVerifiedBadge
import com.vynoza.app.ui.components.VynozaEmptyStateCard
import com.vynoza.app.ui.components.VynozaErrorCard
import com.vynoza.app.ui.theme.VynozaBorderSubtle
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaPurplePrimary
import com.vynoza.app.ui.theme.VynozaSurfaceElevated
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class FollowedAccountItem(
  val userId: String,
  val username: String,
  val displayName: String,
  val bio: String = "",
  val avatarUrl: String? = null,
  val isVerifiedOwner: Boolean = false,
)

@kotlinx.coroutines.ExperimentalCoroutinesApi
class FollowingAccountsViewModel(
  private val userRepository: VynozaUserSource,
  private val currentUserId: String,
) : ViewModel() {
  private val _refreshCounter = MutableStateFlow(0)
  @Volatile private var lastPrefetchedIds: Set<String> = emptySet()

  val state: StateFlow<UiState<List<FollowedAccountItem>>> =
    _refreshCounter
      .flatMapLatest {
        combine(
          userRepository.observeFollowing(currentUserId),
          userRepository.observeCachedProfiles(),
          userRepository.observeBlockedUsers(currentUserId),
        ) { edges, cachedProfiles, blocked ->
          val blockedIds = blocked.mapTo(mutableSetOf()) { it.blockedUserId }
          val targetIds =
            edges
              .map { it.targetUserId.trim() }
              .filter { it.isNotEmpty() && it !in blockedIds }
              .toSet()

          if (targetIds.isNotEmpty() && targetIds != lastPrefetchedIds) {
            lastPrefetchedIds = targetIds
            viewModelScope.launch {
              userRepository.prefetchPublicProfiles(targetIds, forceRefresh = false)
            }
          }

          val items =
            edges
              .filter { it.targetUserId.isNotBlank() && it.targetUserId !in blockedIds }
              .distinctBy { it.targetUserId }
              .map { edge ->
                val profile: UserPublicProfile? = cachedProfiles[edge.targetUserId]
                val resolvedUsername =
                  profile?.username?.takeIf { it.isNotBlank() }
                    ?: edge.targetUsername.takeIf { it.isNotBlank() }
                    ?: edge.targetUserId
                FollowedAccountItem(
                  userId = edge.targetUserId,
                  username = resolvedUsername,
                  displayName =
                    profile?.displayName?.takeIf { it.isNotBlank() }
                      ?: "@$resolvedUsername",
                  bio = profile?.bio.orEmpty(),
                  avatarUrl = profile?.avatarUrl,
                  isVerifiedOwner = profile?.verifiedOwner == true,
                )
              }
              .sortedBy { it.username.lowercase() }

          UiState.Success(items) as UiState<List<FollowedAccountItem>>
        }
          .onStart { emit(UiState.Loading) }
          .catch { err ->
            emit(UiState.Error(err.localizedMessage ?: "Failed to load followed accounts."))
          }
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = UiState.Loading,
      )

  fun retry() {
    lastPrefetchedIds = emptySet()
    _refreshCounter.value += 1
  }
}

@Composable
fun FollowingAccountsScreen(
  viewModel: FollowingAccountsViewModel,
  onBack: () -> Unit,
  onOpenCreatorProfile: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.state.collectAsStateWithLifecycle()
  BackHandler(onBack = onBack)

  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("following_accounts_screen"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).padding(horizontal = 16.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        IconButton(
          onClick = onBack,
          modifier = Modifier.size(48.dp).testTag("following_accounts_back_button"),
        ) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.public_profile_back),
            tint = MaterialTheme.colorScheme.onBackground,
          )
        }
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.following_accounts_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onBackground,
          )
          val count = (uiState as? UiState.Success)?.data?.size
          if (count != null) {
            Text(
              text = if (count == 1) "1 account" else "$count accounts",
              style = MaterialTheme.typography.labelMedium,
              color = VynozaLavenderSoft,
            )
          }
        }
      }

      Spacer(modifier = Modifier.height(6.dp))

      when (val state = uiState) {
        UiState.Loading -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = VynozaPurplePrimary)
          }
        }

        is UiState.Error -> {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            VynozaErrorCard(message = state.message, onRetry = viewModel::retry)
          }
        }

        is UiState.Success -> {
          if (state.data.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              VynozaEmptyStateCard(
                icon = Icons.Rounded.Group,
                title = stringResource(R.string.following_accounts_empty_title),
                subtitle = stringResource(R.string.following_accounts_empty_subtitle),
              )
            }
          } else {
            LazyColumn(
              modifier = Modifier.fillMaxSize().testTag("following_accounts_list"),
              contentPadding = PaddingValues(bottom = 24.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              items(state.data, key = { it.userId }) { account ->
                FollowedAccountRow(
                  account = account,
                  onClick = { onOpenCreatorProfile(account.userId) },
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
private fun FollowedAccountRow(
  account: FollowedAccountItem,
  onClick: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(18.dp),
    color = VynozaSurfaceElevated,
    border = BorderStroke(1.dp, VynozaBorderSubtle),
    modifier =
      Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(18.dp))
        .clickable(onClick = onClick)
        .testTag("following_account_row_${account.userId}"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      VynozaCreatorAvatar(
        displayName = account.displayName,
        avatarUrl = account.avatarUrl,
        size = 48.dp,
      )
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = account.displayName,
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Text(
            text = "@${account.username}",
            style = MaterialTheme.typography.bodySmall,
            color = VynozaLavenderSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (account.isVerifiedOwner) {
            VynozaVerifiedBadge(
              size = 13.dp,
              testTag = "following_verified_badge_${account.userId}",
            )
          }
        }
        if (account.bio.isNotBlank()) {
          Text(
            text = account.bio,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(22.dp),
      )
    }
  }
}
