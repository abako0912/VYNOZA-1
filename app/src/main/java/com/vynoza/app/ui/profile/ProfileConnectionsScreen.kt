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
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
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
import com.google.firebase.firestore.FirebaseFirestoreException
import com.vynoza.app.R
import com.vynoza.app.core.model.UiState
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.data.repository.UserRepository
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ProfileConnectionTab(val wireValue: String, val label: String) {
  FOLLOWERS("followers", "Followers"),
  FOLLOWING("following", "Following");

  companion object {
    fun fromWire(raw: String?): ProfileConnectionTab =
      if (raw.equals("following", ignoreCase = true)) FOLLOWING else FOLLOWERS
  }
}

data class ProfileConnectionItem(
  val userId: String,
  val username: String,
  val displayName: String,
  val avatarUrl: String? = null,
  val isFollowing: Boolean = false,
  val isSelf: Boolean = false,
  val isVerifiedOwner: Boolean = false,
)

data class ProfileConnectionsUiData(
  val targetProfile: UserPublicProfile?,
  val selectedTab: ProfileConnectionTab,
  val isOwnProfile: Boolean,
  val isRestrictedByPrivacy: Boolean,
  val items: List<ProfileConnectionItem>,
  val followersAllowed: Boolean,
  val followingAllowed: Boolean,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileConnectionsViewModel(
  private val userRepository: VynozaUserSource,
  val targetUserId: String,
  private val currentUserId: String,
  initialTab: ProfileConnectionTab = ProfileConnectionTab.FOLLOWERS,
  private val isGuest: Boolean = false,
) : ViewModel() {

  private val _selectedTab = MutableStateFlow(initialTab)
  val selectedTab: StateFlow<ProfileConnectionTab> = _selectedTab.asStateFlow()

  private val _refreshCounter = MutableStateFlow(0)
  private val _togglingFollowUserIds = MutableStateFlow<Set<String>>(emptySet())
  val togglingFollowUserIds: StateFlow<Set<String>> = _togglingFollowUserIds.asStateFlow()

  private val _actionError = MutableStateFlow<String?>(null)
  val actionError: StateFlow<String?> = _actionError.asStateFlow()

  @Volatile private var lastPrefetchedIds: Set<String> = emptySet()

  private val isOwnProfile: Boolean
    get() = !isGuest && targetUserId == currentUserId

  private val currentUserProfileFlow =
    if (isGuest) flowOf(null) else userRepository.observePublicProfile(currentUserId).catch { emit(null) }

  private val myFollowingIdsFlow =
    if (isGuest) {
      flowOf(emptySet())
    } else {
      userRepository.observeFollowing(currentUserId)
        .map { list -> list.map { it.targetUserId }.toSet() }
        .catch { emit(emptySet()) }
    }

  private val myBlockedIdsFlow =
    if (isGuest) {
      flowOf(emptySet())
    } else {
      userRepository.observeBlockedUsers(currentUserId)
        .map { list -> list.map { it.blockedUserId }.toSet() }
        .catch { emit(emptySet()) }
    }

  val uiState: StateFlow<UiState<ProfileConnectionsUiData>> =
    combine(_refreshCounter, _selectedTab) { rev, tab -> rev to tab }
      .flatMapLatest { (_, tab) ->
        userRepository.observePublicProfile(targetUserId)
          .flatMapLatest { targetProfile ->
            val followersAllowed =
              isOwnProfile || (targetProfile?.showFollowersList ?: true)
            val followingAllowed =
              isOwnProfile || (targetProfile?.showFollowingList ?: true)
            val currentTabAllowed =
              when (tab) {
                ProfileConnectionTab.FOLLOWERS -> followersAllowed
                ProfileConnectionTab.FOLLOWING -> followingAllowed
              }

            if (targetProfile == null && !isOwnProfile) {
              flowOf<UiState<ProfileConnectionsUiData>>(
                UiState.Error("Account not found or unavailable.")
              )
            } else if (isGuest || !currentTabAllowed) {
              flowOf<UiState<ProfileConnectionsUiData>>(
                UiState.Success(
                  ProfileConnectionsUiData(
                    targetProfile = targetProfile,
                    selectedTab = tab,
                    isOwnProfile = isOwnProfile,
                    isRestrictedByPrivacy = true,
                    items = emptyList(),
                    followersAllowed = followersAllowed,
                    followingAllowed = followingAllowed,
                  )
                )
              )
            } else {
              val edgesFlow =
                when (tab) {
                  ProfileConnectionTab.FOLLOWERS ->
                    userRepository.observeFollowers(targetUserId).map { list ->
                      list.map { it.followerId to it.followerUsername }
                    }
                  ProfileConnectionTab.FOLLOWING ->
                    (if (isOwnProfile) {
                      userRepository.observeFollowing(targetUserId)
                    } else {
                      userRepository.observeUserFollowing(targetUserId)
                    }).map { list ->
                      list.map { it.targetUserId to it.targetUsername }
                    }
                }

              combine(
                edgesFlow,
                userRepository.observeCachedProfiles(),
                myFollowingIdsFlow,
                myBlockedIdsFlow,
              ) { edges, cachedProfiles, myFollowingIds, blockedIds ->
                val validEdges =
                  edges
                    .filter { (uid, _) -> uid.isNotBlank() && uid !in blockedIds }
                    .distinctBy { it.first }
                val idsToPrefetch = validEdges.map { it.first }.toSet()
                if (idsToPrefetch.isNotEmpty() && idsToPrefetch != lastPrefetchedIds) {
                  lastPrefetchedIds = idsToPrefetch
                  viewModelScope.launch {
                    userRepository.prefetchPublicProfiles(idsToPrefetch, forceRefresh = false)
                  }
                }

                val items =
                  validEdges.map { (uid, fallbackUsername) ->
                    val prof = cachedProfiles[uid]
                    val username =
                      prof?.username?.takeIf { it.isNotBlank() }
                        ?: fallbackUsername.takeIf { it.isNotBlank() }
                        ?: uid
                    ProfileConnectionItem(
                      userId = uid,
                      username = username,
                      displayName =
                        prof?.displayName?.takeIf { it.isNotBlank() } ?: "@$username",
                      avatarUrl = prof?.avatarUrl,
                      isFollowing = uid in myFollowingIds,
                      isSelf = uid == currentUserId,
                      isVerifiedOwner = prof?.verifiedOwner == true,
                    )
                  }.sortedBy { it.username.lowercase() }

                UiState.Success(
                  ProfileConnectionsUiData(
                    targetProfile = targetProfile,
                    selectedTab = tab,
                    isOwnProfile = isOwnProfile,
                    isRestrictedByPrivacy = false,
                    items = items,
                    followersAllowed = followersAllowed,
                    followingAllowed = followingAllowed,
                  )
                ) as UiState<ProfileConnectionsUiData>
              }.catch { err ->
                val firestoreErr =
                  generateSequence(err) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                  emit(
                    UiState.Success(
                      ProfileConnectionsUiData(
                        targetProfile = targetProfile,
                        selectedTab = tab,
                        isOwnProfile = isOwnProfile,
                        isRestrictedByPrivacy = true,
                        items = emptyList(),
                        followersAllowed = followersAllowed,
                        followingAllowed = followingAllowed,
                      )
                    )
                  )
                } else {
                  emit(UiState.Error(err.localizedMessage ?: "Failed to load accounts."))
                }
              }
            }
          }
          .onStart { emit(UiState.Loading) }
          .catch { err ->
            val firestoreErr =
              generateSequence(err) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
              emit(
                UiState.Success(
                  ProfileConnectionsUiData(
                    targetProfile = null,
                    selectedTab = tab,
                    isOwnProfile = isOwnProfile,
                    isRestrictedByPrivacy = true,
                    items = emptyList(),
                    followersAllowed = false,
                    followingAllowed = false,
                  )
                )
              )
            } else {
              emit(UiState.Error(err.localizedMessage ?: "Failed to load profile connections."))
            }
          }
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = UiState.Loading,
      )

  private val currentUserProfileState: StateFlow<UserPublicProfile?> =
    currentUserProfileFlow.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000L),
      initialValue = null,
    )

  fun selectTab(tab: ProfileConnectionTab) {
    lastPrefetchedIds = emptySet()
    _selectedTab.value = tab
    _actionError.value = null
  }

  fun retry() {
    lastPrefetchedIds = emptySet()
    _actionError.value = null
    _refreshCounter.value += 1
  }

  fun clearError() {
    _actionError.value = null
  }

  fun toggleFollow(item: ProfileConnectionItem) {
    if (isGuest) return
    if (item.isSelf || item.userId in _togglingFollowUserIds.value) return
    _togglingFollowUserIds.value = _togglingFollowUserIds.value + item.userId
    _actionError.value = null
    viewModelScope.launch {
      try {
        val result =
          if (item.isFollowing) {
            userRepository.unfollowCreator(currentUserId, item.userId)
          } else {
            val myUsername =
              currentUserProfileState.value?.username?.takeIf { it.isNotBlank() }
                ?: UserRepository.deriveValidUsername(null, currentUserId)
            val target =
              UserPublicProfile(
                id = item.userId,
                userId = item.userId,
                username = item.username,
                displayName = item.displayName,
                avatarUrl = item.avatarUrl,
              )
            userRepository.followCreator(currentUserId, myUsername, target)
          }
        result.onFailure { err ->
          _actionError.value = err.localizedMessage ?: "Could not update follow status."
        }
      } finally {
        _togglingFollowUserIds.value = _togglingFollowUserIds.value - item.userId
      }
    }
  }
}

@Composable
fun ProfileConnectionsScreen(
  viewModel: ProfileConnectionsViewModel,
  onBack: () -> Unit,
  onOpenCreatorProfile: (String) -> Unit,
  isGuest: Boolean = false,
  onRequireAuth: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
  val togglingIds by viewModel.togglingFollowUserIds.collectAsStateWithLifecycle()
  val actionError by viewModel.actionError.collectAsStateWithLifecycle()

  BackHandler(onBack = onBack)

  val headerHandle =
    (uiState as? UiState.Success)?.data?.targetProfile?.username?.takeIf { it.isNotBlank() }
      ?.let { "@$it" }
      ?: stringResource(
        if (selectedTab == ProfileConnectionTab.FOLLOWERS) R.string.profile_followers
        else R.string.profile_following,
      )

  Column(
    modifier =
      modifier
        .fillMaxSize()
        .background(VynozaObsidian)
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp).padding(top = 8.dp, bottom = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onBack,
        modifier = Modifier.size(48.dp).testTag("connections_back_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.public_profile_back),
          tint = MaterialTheme.colorScheme.onBackground,
        )
      }
      Text(
        text = headerHandle,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onBackground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
      )
      Spacer(modifier = Modifier.size(48.dp))
    }

    TabRow(
      selectedTabIndex = selectedTab.ordinal,
      containerColor = VynozaObsidian,
      contentColor = VynozaLavenderSoft,
      indicator = { positions ->
        TabRowDefaults.SecondaryIndicator(
          modifier = Modifier.tabIndicatorOffset(positions[selectedTab.ordinal]),
          color = VynozaPurplePrimary,
        )
      },
      modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
    ) {
      ProfileConnectionTab.entries.forEach { tab ->
        Tab(
          selected = selectedTab == tab,
          onClick = { viewModel.selectTab(tab) },
          text = {
            Text(
              text = tab.label,
              fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Medium,
            )
          },
          modifier = Modifier.testTag("connections_tab_${tab.wireValue}"),
        )
      }
    }

    Spacer(modifier = Modifier.height(12.dp))

    if (!actionError.isNullOrBlank()) {
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.9f),
        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp).padding(bottom = 10.dp),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = actionError!!,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
          )
          Text(
            text = stringResource(R.string.dismiss),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.clickable(onClick = viewModel::clearError).padding(start = 8.dp),
          )
        }
      }
    }

    when (val state = uiState) {
      UiState.Loading -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(
            color = VynozaPurplePrimary,
            modifier = Modifier.testTag("connections_loading"),
          )
        }
      }

      is UiState.Error -> {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          VynozaErrorCard(message = state.message, onRetry = viewModel::retry)
        }
      }

      is UiState.Success -> {
        val data = state.data
        when {
          data.isRestrictedByPrivacy -> {
            Box(
              modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).testTag("connections_privacy_hidden"),
              contentAlignment = Alignment.Center,
            ) {
              VynozaEmptyStateCard(
                icon = Icons.Rounded.Lock,
                title =
                  if (data.selectedTab == ProfileConnectionTab.FOLLOWERS) {
                    stringResource(R.string.connections_followers_private_title)
                  } else {
                    stringResource(R.string.connections_following_private_title)
                  },
                subtitle = stringResource(R.string.connections_list_private_body),
              )
            }
          }

          data.items.isEmpty() -> {
            Box(
              modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).testTag("connections_empty"),
              contentAlignment = Alignment.Center,
            ) {
              VynozaEmptyStateCard(
                icon = Icons.Rounded.Group,
                title =
                  if (data.selectedTab == ProfileConnectionTab.FOLLOWERS) {
                    stringResource(R.string.connections_no_followers_title)
                  } else {
                    stringResource(R.string.connections_no_following_title)
                  },
                subtitle = stringResource(R.string.connections_empty_body),
              )
            }
          }

          else -> {
            LazyColumn(
              modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).testTag("connections_list"),
              contentPadding = PaddingValues(bottom = 24.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              items(data.items, key = { it.userId }) { item ->
                Surface(
                  shape = RoundedCornerShape(16.dp),
                  color = VynozaSurfaceElevated,
                  border = BorderStroke(1.dp, VynozaBorderSubtle),
                  modifier =
                    Modifier
                      .fillMaxWidth()
                      .clip(RoundedCornerShape(16.dp))
                      .clickable { onOpenCreatorProfile(item.userId) }
                      .testTag("connections_item_${item.userId}"),
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                  ) {
                    VynozaCreatorAvatar(
                      displayName = item.displayName,
                      avatarUrl = item.avatarUrl,
                      size = 46.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = item.displayName,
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
                          text = "@${item.username}",
                          style = MaterialTheme.typography.bodySmall,
                          color = VynozaLavenderSoft,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                          modifier = Modifier.weight(1f, fill = false),
                        )
                        if (item.isVerifiedOwner) {
                          VynozaVerifiedBadge(
                            size = 13.dp,
                            testTag = "connections_verified_badge_${item.userId}",
                          )
                        }
                      }
                    }
                    if (!item.isSelf) {
                      val isBusy = item.userId in togglingIds
                      if (item.isFollowing) {
                        OutlinedButton(
                          onClick = { if (isGuest) onRequireAuth() else viewModel.toggleFollow(item) },
                          enabled = !isBusy,
                          shape = RoundedCornerShape(12.dp),
                          border = BorderStroke(1.dp, VynozaPurplePrimary),
                          modifier = Modifier.height(48.dp).testTag("connections_follow_btn_${item.userId}"),
                        ) {
                          Text(
                            text = stringResource(R.string.following_state),
                            color = VynozaLavenderSoft,
                          )
                        }
                      } else {
                        Button(
                          onClick = { if (isGuest) onRequireAuth() else viewModel.toggleFollow(item) },
                          enabled = !isBusy,
                          shape = RoundedCornerShape(12.dp),
                          colors = ButtonDefaults.buttonColors(containerColor = VynozaPurplePrimary),
                          modifier = Modifier.height(48.dp).testTag("connections_follow_btn_${item.userId}"),
                        ) {
                          Text(text = stringResource(R.string.follow))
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
  }
}
