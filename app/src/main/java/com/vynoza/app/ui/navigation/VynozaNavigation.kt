package com.vynoza.app.ui.navigation

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddBox
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.rounded.AddBox
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.vynoza.app.R
import com.vynoza.app.core.studio.CameraCaptureOutput
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.music.ExoStudioAudioPreviewController
import com.vynoza.app.data.music.VynozaMusicRepository
import com.vynoza.app.data.music.WorkerAdminMusicRepository
import com.vynoza.app.data.preferences.AccountCacheCleaner
import com.vynoza.app.data.preferences.SavedAccountSummary
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.data.preferences.VynozaPreferencesSource
import com.vynoza.app.data.repository.MessagingSource
import com.vynoza.app.data.repository.NotificationRepository
import com.vynoza.app.data.repository.UserRepository
import com.vynoza.app.data.repository.VideoRepository
import com.vynoza.app.data.repository.VynozaNotificationSource
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.data.studio.StudioStoreProvider
import com.vynoza.app.push.VynozaNotificationChannels
import com.vynoza.app.push.VynozaNotificationDisplayHelper
import com.vynoza.app.push.VynozaPushSyncSource
import com.vynoza.app.data.admin.WorkerAdminUsersRepository
import com.vynoza.app.data.admin.WorkerAdminVerifiedAccountsRepository
import com.vynoza.app.ui.admin.AdminChallengesScreen
import com.vynoza.app.ui.admin.AdminChallengesViewModel
import com.vynoza.app.ui.admin.AdminDashboardScreen
import com.vynoza.app.ui.admin.AdminDashboardViewModel
import com.vynoza.app.ui.admin.AdminUsersScreen
import com.vynoza.app.ui.admin.AdminUsersViewModel
import com.vynoza.app.ui.admin.AdminVerifiedAccountsScreen
import com.vynoza.app.ui.admin.AdminVerifiedAccountsViewModel
import com.vynoza.app.ui.auth.AuthScreen
import com.vynoza.app.ui.auth.AuthViewModel
import com.vynoza.app.ui.auth.InterestSelectionScreen
import com.vynoza.app.ui.auth.VynozaAuthPromptDialog
import com.vynoza.app.ui.create.CreateViewModel
import com.vynoza.app.ui.discover.DiscoverScreen
import com.vynoza.app.ui.discover.DiscoverViewModel
import com.vynoza.app.ui.challenges.ChallengeParticipantScreen
import com.vynoza.app.ui.home.HomeScreen
import com.vynoza.app.ui.home.HomeViewModel
import com.vynoza.app.ui.music.AdminLoginScreen
import com.vynoza.app.ui.music.AdminLoginViewModel
import com.vynoza.app.ui.music.AdminMusicManagerScreen
import com.vynoza.app.ui.music.AdminMusicManagerViewModel
import com.vynoza.app.ui.notifications.GuestInboxScreen
import com.vynoza.app.ui.notifications.InboxMessagesViewModel
import com.vynoza.app.ui.notifications.InboxTab
import com.vynoza.app.ui.notifications.NotificationsScreen
import com.vynoza.app.ui.notifications.NotificationsViewModel
import com.vynoza.app.ui.notifications.PrivateChatScreen
import com.vynoza.app.ui.notifications.PrivateChatViewModel
import com.vynoza.app.ui.profile.FollowingAccountsScreen
import com.vynoza.app.ui.profile.FollowingAccountsViewModel
import com.vynoza.app.ui.profile.GuestProfileScreen
import com.vynoza.app.ui.profile.ProfileScreen
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.profile.PublicProfileScreen
import com.vynoza.app.ui.profile.PublicProfileViewModel
import com.vynoza.app.ui.settings.SettingsScreen
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.core.studio.CaptureMode
import com.vynoza.app.data.challenges.VynozaChallengesRepository
import com.vynoza.app.data.events.AppEventsRepository
import com.vynoza.app.data.events.AppLauncherIconManager
import com.vynoza.app.data.templates.AdminTemplateRepository
import com.vynoza.app.data.templates.VideoTemplateRepository
import com.vynoza.app.ui.admin.AdminFestivalEventsScreen
import com.vynoza.app.ui.admin.AdminFestivalEventsViewModel
import com.vynoza.app.ui.admin.AdminTemplateManagerScreen
import com.vynoza.app.ui.admin.AdminTemplateManagerViewModel
import com.vynoza.app.ui.events.ActiveEventController
import com.vynoza.app.ui.create.CreateHubScreen
import com.vynoza.app.ui.studio.CameraStudioRoute
import com.vynoza.app.ui.studio.VideoEditorRoute
import com.vynoza.app.ui.templates.ReusableTemplatesScreen
import com.vynoza.app.ui.templates.ReusableTemplatesViewModel
import com.vynoza.app.ui.templates.TemplatesStudioScreen
import com.vynoza.app.ui.templates.TemplatesStudioViewModel
import com.vynoza.app.ui.theme.VynozaLavenderSoft
import com.vynoza.app.ui.theme.VynozaObsidian
import com.vynoza.app.ui.theme.VynozaSurfaceDeep
import com.vynoza.app.ui.theme.VynozaVioletContainer
import com.vynoza.app.ui.update.AppUpdateDialogHost
import com.vynoza.app.ui.update.AppUpdateViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val PUBLIC_PROFILE_ROUTE = "public_profile/{userId}"
private const val PROFILE_CONNECTIONS_ROUTE = "profile_connections/{userId}/{tab}"
private const val FOLLOWING_ACCOUNTS_ROUTE = "following_accounts"
private const val SETTINGS_ROUTE = "settings"
private const val ADMIN_LOGIN_ROUTE = "admin_login"
private const val ADMIN_DASHBOARD_ROUTE = "admin_dashboard"
private const val ADMIN_MUSIC_ROUTE = "admin_music"
private const val ADMIN_TEMPLATES_ROUTE = "admin_templates"
private const val ADMIN_EVENTS_ROUTE = "admin_events"
private const val ADMIN_CHALLENGES_ROUTE = "admin_challenges"
private const val CHALLENGE_PARTICIPANT_ROUTE = "challenge/{challengeId}"
private const val ADMIN_USERS_ROUTE = "admin_users"
private const val ADMIN_VERIFIED_ROUTE = "admin_verified"
private const val ADMIN_MODERATION_ROUTE = "admin_moderation"
private const val ADMIN_UPDATE_DIAGNOSTICS_ROUTE = "admin_update_diagnostics"
private const val CREATE_HUB_ROUTE = "create_hub"
private const val CAMERA_STUDIO_ROUTE = "camera_studio"
private const val CAMERA_TEXT_ROUTE = "camera_studio_text"
private const val REUSABLE_TEMPLATES_ROUTE = "reusable_templates"
private const val LOCAL_TEMPLATES_ROUTE = "local_templates"
private const val VIDEO_EDITOR_ROUTE = "video_editor"
private const val PRIVATE_CHAT_ROUTE = "chat/{conversationId}?peerId={peerId}"

enum class VynozaDestination(
  val route: String,
  @StringRes val labelRes: Int,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val testTag: String,
) {
  HOME("home", R.string.nav_home, Icons.Rounded.Home, Icons.Outlined.Home, "nav_home"),
  DISCOVER("discover", R.string.nav_discover, Icons.Rounded.Explore, Icons.Outlined.Explore, "nav_discover"),
  CREATE(CAMERA_STUDIO_ROUTE, R.string.nav_create, Icons.Rounded.AddBox, Icons.Outlined.AddBox, "nav_create"),
  NOTIFICATIONS(
    "notifications",
    R.string.nav_notifications,
    Icons.Rounded.Notifications,
    Icons.Outlined.Notifications,
    "nav_notifications",
  ),
  PROFILE("profile", R.string.nav_profile, Icons.Rounded.Person, Icons.Outlined.Person, "nav_profile"),
}

@Composable
fun VynozaAppRoot(
  authService: VynozaAuthService,
  userRepository: UserRepository,
  videoRepository: VideoRepository,
  notificationRepository: NotificationRepository,
  mediaStorageService: MediaStorageService,
  pushSyncSource: VynozaPushSyncSource? = null,
  messagingRepository: MessagingSource? = null,
  deepLinkedVideoId: String? = null,
  onDeepLinkConsumed: () -> Unit = {},
  deepLinkedCommentId: String? = null,
  onCommentDeepLinkConsumed: () -> Unit = {},
  deepLinkedUserId: String? = null,
  onUserDeepLinkConsumed: () -> Unit = {},
  deepLinkedSecurityAlerts: Boolean = false,
  onSecurityAlertsDeepLinkConsumed: () -> Unit = {},
  deepLinkedNotificationsTab: Boolean = false,
  onNotificationsDeepLinkConsumed: () -> Unit = {},
  deepLinkedConversationId: String? = null,
  deepLinkedChatPeerId: String? = null,
  onChatDeepLinkConsumed: () -> Unit = {},
) {
  val currentUser by
    authService.authStateFlow().collectAsStateWithLifecycle(initialValue = authService.currentUser)

  val appContext = LocalContext.current.applicationContext
  var isAdminLoginVisible by remember { mutableStateOf(false) }
  var pendingOpenAdminDashboardUid by remember { mutableStateOf<String?>(null) }

  val user = currentUser
  LaunchedEffect(user == null) {
    if (user == null) {
      isAdminLoginVisible = false
      pendingOpenAdminDashboardUid = null
    }
  }

  val authPrefsSource = remember(appContext) { VynozaPreferencesProvider.get(appContext) }
  val globalPrefsLoaded by authPrefsSource.preferencesFlow.collectAsStateWithLifecycle(initialValue = null)
  val signedInUid = user?.uid
  val scopedPrefsFlow =
    remember(authPrefsSource, signedInUid) {
      if (signedInUid != null) authPrefsSource.preferencesFlowForUser(signedInUid)
      else authPrefsSource.preferencesFlow
    }
  val scopedPrefsLoaded by scopedPrefsFlow.collectAsStateWithLifecycle(initialValue = null)
  val scope = rememberCoroutineScope()

  var isCheckingRemoteInterests by remember(signedInUid) { mutableStateOf(signedInUid != null) }
  var isSavingInterests by remember(signedInUid) { mutableStateOf(false) }
  var interestsError by remember(signedInUid) { mutableStateOf<String?>(null) }

  LaunchedEffect(user != null, globalPrefsLoaded?.isGuestMode) {
    if (user != null && globalPrefsLoaded?.isGuestMode == true) {
      authPrefsSource.setGuestMode(false)
    }
  }

  LaunchedEffect(signedInUid, scopedPrefsLoaded?.onboardingCompleted) {
    val uid = signedInUid ?: run {
      isCheckingRemoteInterests = false
      return@LaunchedEffect
    }
    val loaded = scopedPrefsLoaded ?: return@LaunchedEffect
    if (loaded.onboardingCompleted) {
      isCheckingRemoteInterests = false
      return@LaunchedEffect
    }
    isCheckingRemoteInterests = true
    val remote = userRepository.fetchUserInterests(uid).getOrNull()
    if (remote != null && remote.onboardingCompleted) {
      authPrefsSource.setInterestsStateForUser(
        userId = uid,
        interests = remote.interests,
        completed = true,
        synced = true,
      )
    }
    isCheckingRemoteInterests = false
  }

  val authPrefs = globalPrefsLoaded
  val activeUserPrefs = scopedPrefsLoaded

  if (authPrefs == null || (user != null && activeUserPrefs == null)) {
    Box(
      modifier = Modifier.fillMaxSize().background(VynozaObsidian),
      contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
      androidx.compose.material3.CircularProgressIndicator(
        color = com.vynoza.app.ui.theme.VynozaPurplePrimary,
      )
    }
    return
  }

  if (user == null && !authPrefs.isGuestMode) {
    val authVm: AuthViewModel =
      viewModel(
        key = "auth_vm",
        factory = viewModelFactory {
          initializer { AuthViewModel(authService, userRepository) }
        },
      )
    LaunchedEffect(authPrefs.pendingPrefillEmail) {
      val pending = authPrefs.pendingPrefillEmail?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
      authVm.prefillEmail(pending)
      authPrefsSource.setPendingPrefillEmail(null)
    }
    AuthScreen(
      viewModel = authVm,
      savedAccounts = authPrefs.savedAccounts,
      onAuthSuccess = {
        scope.launch {
          authPrefsSource.setGuestMode(false)
        }
      },
      onContinueAsGuest = {
        scope.launch {
          authPrefsSource.setGuestMode(true)
        }
      },
    )
  } else if (user != null && !(activeUserPrefs?.onboardingCompleted ?: false) && isCheckingRemoteInterests) {
    Box(
      modifier = Modifier.fillMaxSize().background(VynozaObsidian),
      contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
      androidx.compose.material3.CircularProgressIndicator(
        color = com.vynoza.app.ui.theme.VynozaPurplePrimary,
      )
    }
  } else if (
    (user != null && !(activeUserPrefs?.onboardingCompleted ?: false)) ||
    (user == null && !authPrefs.onboardingCompleted)
  ) {
    val isGuestOnboarding = user == null
    InterestSelectionScreen(
      initialSelectedInterests =
        if (isGuestOnboarding) authPrefs.selectedInterests
        else activeUserPrefs?.selectedInterests.orEmpty(),
      isGuest = isGuestOnboarding,
      isSaving = isSavingInterests,
      errorMessage = interestsError,
      onSkip = {
        if (isSavingInterests) return@InterestSelectionScreen
        scope.launch {
          interestsError = null
          if (user != null) {
            isSavingInterests = true
            userRepository.saveUserInterests(user.uid, emptyList(), onboardingCompleted = true)
              .onSuccess {
                authPrefsSource.setInterestsStateForUser(
                  userId = user.uid,
                  interests = emptyList(),
                  completed = true,
                  synced = true,
                )
              }
              .onFailure { err ->
                interestsError =
                  err.localizedMessage
                    ?: "Couldn't save to your account. Check your connection and try again."
              }
            isSavingInterests = false
          } else {
            authPrefsSource.setSelectedInterests(emptyList())
            authPrefsSource.setOnboardingCompleted(true)
          }
        }
      },
      onComplete = { interests ->
        if (isSavingInterests) return@InterestSelectionScreen
        scope.launch {
          interestsError = null
          if (user != null) {
            isSavingInterests = true
            userRepository.saveUserInterests(user.uid, interests, onboardingCompleted = true)
              .onSuccess {
                authPrefsSource.setInterestsStateForUser(
                  userId = user.uid,
                  interests = interests,
                  completed = true,
                  synced = true,
                )
              }
              .onFailure { err ->
                interestsError =
                  err.localizedMessage
                    ?: "Couldn't save your interests to your account. Check your connection and try again."
              }
            isSavingInterests = false
          } else {
            authPrefsSource.setSelectedInterests(interests)
            authPrefsSource.setOnboardingCompleted(true)
          }
        }
      },
    )
  } else {
    val currentUserId = user?.uid ?: "guest_user"
    val isGuest = user == null
    Box(modifier = Modifier.fillMaxSize()) {
      key(currentUserId) {
        if (user != null) {
          LaunchedEffect(user.uid) {
            val resolvedDisplayName =
              user.displayName?.takeIf { it.isNotBlank() } ?: authService.consumePendingDisplayName()
            val resolvedUsername = authService.consumePendingUsername()
            userRepository.ensureUserInitialized(
              userId = user.uid,
              email = user.email,
              displayName = resolvedDisplayName,
              avatarUrl = user.photoUrl?.toString(),
              preferredUsername = resolvedUsername,
            )
          }
        }

        val sharedCreateVm: CreateViewModel =
          viewModel(
            key = "create_$currentUserId",
            factory = viewModelFactory {
              initializer {
                CreateViewModel(
                  mediaStorageService = mediaStorageService,
                  videoRepository = videoRepository,
                  userRepository = userRepository,
                  currentUserId = currentUserId,
                )
              }
            },
          )

        VynozaMainShell(
          currentUserId = currentUserId,
          isGuest = isGuest,
          onSignInAsGuest = {
            scope.launch {
              authPrefsSource.setGuestMode(false)
            }
          },
          authService = authService,
          userSource = userRepository,
          videoSource = videoRepository,
          notificationSource = notificationRepository,
          sharedCreateVm = sharedCreateVm,
          mediaStorageService = mediaStorageService,
          pushSyncSource = pushSyncSource,
          messagingRepository = messagingRepository,
          deepLinkedVideoId = deepLinkedVideoId,
          onDeepLinkConsumed = onDeepLinkConsumed,
          deepLinkedCommentId = deepLinkedCommentId,
          onCommentDeepLinkConsumed = onCommentDeepLinkConsumed,
          deepLinkedUserId = deepLinkedUserId,
          onUserDeepLinkConsumed = onUserDeepLinkConsumed,
          deepLinkedSecurityAlerts = deepLinkedSecurityAlerts,
          onSecurityAlertsDeepLinkConsumed = onSecurityAlertsDeepLinkConsumed,
          deepLinkedNotificationsTab = deepLinkedNotificationsTab,
          onNotificationsDeepLinkConsumed = onNotificationsDeepLinkConsumed,
          deepLinkedConversationId = deepLinkedConversationId,
          deepLinkedChatPeerId = deepLinkedChatPeerId,
          onChatDeepLinkConsumed = onChatDeepLinkConsumed,
          onOpenAdminLoginOverride = { isAdminLoginVisible = true },
          openAdminMusicOnLaunch = (!isGuest && pendingOpenAdminDashboardUid == currentUserId),
          onAdminMusicLaunchConsumed = {
            if (pendingOpenAdminDashboardUid == currentUserId) {
              pendingOpenAdminDashboardUid = null
            }
          },
        )
      }

      if (isAdminLoginVisible) {
        val rootAdminRepository =
          remember(appContext, mediaStorageService) {
            WorkerAdminMusicRepository(
              context = appContext,
              mediaStorageService = mediaStorageService,
              vynozaMusicSource = VynozaMusicRepository(appContext),
            )
          }
        val adminLoginVm: AdminLoginViewModel =
          viewModel(
            key = "admin_login_gate",
            factory = viewModelFactory {
              initializer {
                AdminLoginViewModel(
                  authService = authService,
                  adminMusicRepository = rootAdminRepository,
                  pushSyncSource = pushSyncSource,
                  accessRestrictedMessage = appContext.getString(R.string.admin_login_error_access_restricted),
                  serverUnavailableMessage = appContext.getString(R.string.admin_login_error_server_unavailable),
                  networkErrorMessage = appContext.getString(R.string.admin_login_error_network),
                  sessionRequiredMessage = appContext.getString(R.string.admin_login_error_session_required),
                  invalidEmailMessage = appContext.getString(R.string.admin_login_error_invalid_email),
                  invalidPermanentEmailMessage = appContext.getString(R.string.admin_login_error_invalid_permanent_email),
                  missingPasswordMessage = appContext.getString(R.string.admin_login_error_missing_password),
                  shortPasswordMessage = appContext.getString(R.string.admin_login_error_short_password),
                  shortPermanentPasswordMessage = appContext.getString(R.string.admin_login_error_short_permanent_password),
                  passwordMismatchMessage = appContext.getString(R.string.admin_login_error_password_mismatch),
                  invalidSetupCredentialsMessage = appContext.getString(R.string.admin_login_error_invalid_setup_credentials),
                  setupCompletedMessage = appContext.getString(R.string.admin_login_error_setup_completed),
                  setupRateLimitedMessage = appContext.getString(R.string.admin_login_error_setup_rate_limited),
                  setupExpiredMessage = appContext.getString(R.string.admin_login_error_setup_expired),
                )
              }
            },
          )
        AdminLoginScreen(
          viewModel = adminLoginVm,
          onBack = { isAdminLoginVisible = false },
          onAuthorized = { authorizedUid ->
            isAdminLoginVisible = false
            pendingOpenAdminDashboardUid = authorizedUid
          },
        )
      }
    }
  }
}

@Composable
internal fun VynozaMainShell(
  currentUserId: String,
  isGuest: Boolean = false,
  onSignInAsGuest: () -> Unit = {},
  authService: VynozaAuthService,
  userSource: VynozaUserSource,
  videoSource: VynozaVideoSource,
  notificationSource: VynozaNotificationSource,
  sharedCreateVm: CreateViewModel,
  deepLinkedVideoId: String? = null,
  onDeepLinkConsumed: () -> Unit = {},
  deepLinkedCommentId: String? = null,
  onCommentDeepLinkConsumed: () -> Unit = {},
  deepLinkedUserId: String? = null,
  onUserDeepLinkConsumed: () -> Unit = {},
  deepLinkedSecurityAlerts: Boolean = false,
  onSecurityAlertsDeepLinkConsumed: () -> Unit = {},
  deepLinkedNotificationsTab: Boolean = false,
  onNotificationsDeepLinkConsumed: () -> Unit = {},
  deepLinkedConversationId: String? = null,
  deepLinkedChatPeerId: String? = null,
  onChatDeepLinkConsumed: () -> Unit = {},
  messagingRepository: MessagingSource? = null,
  checkAppUpdatesOnStart: Boolean = true,
  preferencesSource: VynozaPreferencesSource? = null,
  studioStore: CreateStudioLocalStore? = null,
  pushSyncSource: VynozaPushSyncSource? = null,
  mediaStorageService: MediaStorageService? = null,
  appUpdateViewModel: AppUpdateViewModel? = null,
  adminMusicRepositoryOverride: AdminMusicSource? = null,
  onOpenAdminLoginOverride: (() -> Unit)? = null,
  openAdminMusicOnLaunch: Boolean = false,
  onAdminMusicLaunchConsumed: () -> Unit = {},
  cameraStudioContent: (
    @Composable (
      onClose: () -> Unit,
      onCaptureCompleted: (CameraCaptureOutput) -> Unit,
      onOpenDraft: (CreateStudioDraft) -> Unit,
      onOpenCreateHub: () -> Unit,
    ) -> Unit
  )? = null,
) {
  val navController = rememberNavController()
  val navBackStackEntry by navController.currentBackStackEntryAsState()
  val currentRoute = navBackStackEntry?.destination?.route
  var pendingEditorDraft by remember { mutableStateOf<CreateStudioDraft?>(null) }
  var pendingChallengeId by remember { mutableStateOf<String?>(null) }
  var localTargetVideoId by remember { mutableStateOf<String?>(null) }
  var localTargetCommentId by remember { mutableStateOf<String?>(null) }
  var openSecurityAlertsInSettings by remember { mutableStateOf(false) }
  var requestedInboxTab by remember { mutableStateOf<InboxTab?>(null) }
  val shellScope = rememberCoroutineScope()

  var showGuestAuthPrompt by remember { mutableStateOf(false) }
  val requireGuestAuth: () -> Unit = { showGuestAuthPrompt = true }

  if (showGuestAuthPrompt) {
    VynozaAuthPromptDialog(
      onDismiss = { showGuestAuthPrompt = false },
      onSignInClick = {
        showGuestAuthPrompt = false
        onSignInAsGuest()
      },
    )
  }

  fun navigateTo(route: String) {
    navController.navigate(route) {
      popUpTo(navController.graph.findStartDestination().id) { saveState = true }
      launchSingleTop = true
      restoreState = true
    }
  }

  fun openCreateHub() {
    if (isGuest) {
      showGuestAuthPrompt = true
      return
    }
    if (!sharedCreateVm.uiState.value.isPublishing) {
      sharedCreateVm.clearSelection()
    }
    navController.navigate(CREATE_HUB_ROUTE) {
      launchSingleTop = true
    }
  }

  fun openCameraStudio(textMode: Boolean = false) {
    if (isGuest) {
      showGuestAuthPrompt = true
      return
    }
    if (!sharedCreateVm.uiState.value.isPublishing) {
      sharedCreateVm.clearSelection()
    }
    val targetRoute = if (textMode) CAMERA_TEXT_ROUTE else CAMERA_STUDIO_ROUTE
    val comingFromCreateHub = navController.currentDestination?.route == CREATE_HUB_ROUTE
    navController.navigate(targetRoute) {
      if (comingFromCreateHub && !textMode) {
        popUpTo(CREATE_HUB_ROUTE) { inclusive = true }
      }
      launchSingleTop = true
    }
  }

  fun openChallengeCamera(challengeId: String) {
    if (isGuest) {
      showGuestAuthPrompt = true
      return
    }
    if (!sharedCreateVm.uiState.value.isPublishing) {
      sharedCreateVm.clearSelection()
    }
    pendingChallengeId = challengeId
    navController.navigate(CAMERA_STUDIO_ROUTE) {
      launchSingleTop = true
    }
  }

  fun openVideoEditorWithDraft(draft: CreateStudioDraft) {
    if (!sharedCreateVm.uiState.value.isPublishing) {
      sharedCreateVm.clearSelection()
    }
    pendingEditorDraft = draft
    navController.navigate(VIDEO_EDITOR_ROUTE) {
      popUpTo(CAMERA_STUDIO_ROUTE) { inclusive = true }
      launchSingleTop = true
    }
  }

  fun openCreatorProfile(targetUserId: String) {
    val cleanId = targetUserId.trim()
    if (cleanId.isEmpty()) return
    if (!isGuest && cleanId == currentUserId) {
      navigateTo(VynozaDestination.PROFILE.route)
      return
    }
    navController.navigate("public_profile/$cleanId") {
      launchSingleTop = true
    }
  }

  fun openVideoFromNotification(videoId: String, commentId: String?) {
    val cleanVideoId = videoId.trim()
    if (cleanVideoId.isEmpty()) return
    localTargetVideoId = cleanVideoId
    localTargetCommentId = commentId?.takeIf { it.isNotBlank() }
    navigateTo(VynozaDestination.HOME.route)
  }

  fun openDirectChat(conversationId: String, peerUserId: String) {
    if (isGuest) {
      showGuestAuthPrompt = true
      return
    }
    val cleanConvId = conversationId.trim()
    if (cleanConvId.isEmpty()) return
    val encodedConvId = Uri.encode(cleanConvId)
    val encodedPeerId = Uri.encode(peerUserId.trim())
    navController.navigate("chat/$encodedConvId?peerId=$encodedPeerId") {
      launchSingleTop = true
    }
  }

  LaunchedEffect(deepLinkedVideoId, deepLinkedCommentId) {
    val videoId = deepLinkedVideoId?.takeIf { it.isNotBlank() }
    if (videoId != null) {
      openVideoFromNotification(videoId, deepLinkedCommentId)
      onDeepLinkConsumed()
      onCommentDeepLinkConsumed()
    }
  }

  LaunchedEffect(deepLinkedUserId) {
    val userId = deepLinkedUserId?.takeIf { it.isNotBlank() }
    if (userId != null) {
      openCreatorProfile(userId)
      onUserDeepLinkConsumed()
    }
  }

  LaunchedEffect(deepLinkedSecurityAlerts, isGuest) {
    if (deepLinkedSecurityAlerts) {
      if (isGuest) {
        requireGuestAuth()
      } else {
        openSecurityAlertsInSettings = true
        navController.navigate(SETTINGS_ROUTE) {
          launchSingleTop = true
        }
      }
      onSecurityAlertsDeepLinkConsumed()
    }
  }

  LaunchedEffect(deepLinkedNotificationsTab) {
    if (deepLinkedNotificationsTab) {
      requestedInboxTab = InboxTab.ACTIVITY
      navigateTo(VynozaDestination.NOTIFICATIONS.route)
      onNotificationsDeepLinkConsumed()
    }
  }

  LaunchedEffect(deepLinkedConversationId, deepLinkedChatPeerId) {
    val convId = deepLinkedConversationId?.takeIf { it.isNotBlank() }
    if (convId != null) {
      openDirectChat(convId, deepLinkedChatPeerId.orEmpty())
      onChatDeepLinkConsumed()
    }
  }

  LaunchedEffect(openAdminMusicOnLaunch, isGuest) {
    if (openAdminMusicOnLaunch) {
      if (!isGuest) {
        navController.navigate(ADMIN_DASHBOARD_ROUTE) {
          launchSingleTop = true
        }
      }
      onAdminMusicLaunchConsumed()
    }
  }

  val appContext = LocalContext.current
  val resolvedPreferencesSource =
    remember(appContext, preferencesSource) {
      preferencesSource ?: VynozaPreferencesProvider.get(appContext)
    }
  val resolvedStudioStore =
    remember(appContext, studioStore, currentUserId) {
      studioStore ?: StudioStoreProvider.get(appContext, currentUserId)
    }
  val resolvedMediaStorageService =
    remember(mediaStorageService) {
      mediaStorageService ?: CloudinaryMediaStorageService()
    }
  val vynozaMusicRepository =
    remember(appContext) {
      VynozaMusicRepository(appContext)
    }
  val adminMusicRepository =
    remember(appContext, resolvedMediaStorageService, vynozaMusicRepository, adminMusicRepositoryOverride) {
      adminMusicRepositoryOverride
        ?: WorkerAdminMusicRepository(
          context = appContext,
          mediaStorageService = resolvedMediaStorageService,
          vynozaMusicSource = vynozaMusicRepository,
        )
    }
  val adminUsersRepository = remember(appContext) { WorkerAdminUsersRepository(context = appContext) }
  val adminVerifiedAccountsRepository =
    remember(appContext) { WorkerAdminVerifiedAccountsRepository(context = appContext) }
  val videoTemplateRepository = remember(appContext) { VideoTemplateRepository(context = appContext) }
  val adminTemplateRepository = remember(appContext) { AdminTemplateRepository(context = appContext) }
  val challengesRepository = remember(appContext) { VynozaChallengesRepository(context = appContext) }
  val appEventsRepository =
    remember(appContext, resolvedMediaStorageService) {
      AppEventsRepository(
        context = appContext,
        mediaStorageService = resolvedMediaStorageService,
      )
    }
  val launcherIconManager = remember(appContext) { AppLauncherIconManager(context = appContext) }
  val activeEventController: ActiveEventController =
    viewModel(
      key = "active_event_controller",
      factory = viewModelFactory {
        initializer {
          ActiveEventController(
            eventsSource = appEventsRepository,
            preferencesSource = resolvedPreferencesSource,
            iconSwitcher = launcherIconManager,
          )
        }
      },
    )
  val activeEventState by activeEventController.uiState.collectAsStateWithLifecycle()
  val updateDiagnosticsRepository =
    remember(appContext) {
      com.vynoza.app.data.update.WorkerUpdateDiagnosticsRepository(context = appContext)
    }
  val moderationRepository =
    remember(appContext) {
      com.vynoza.app.data.moderation.WorkerModerationRepository(context = appContext)
    }
  val userPreferencesFlow =
    remember(resolvedPreferencesSource, currentUserId) {
      resolvedPreferencesSource.preferencesFlowForUser(currentUserId)
    }
  val loadedPreferences by
    userPreferencesFlow.collectAsStateWithLifecycle(
      initialValue = null
    )
  val appPreferences = loadedPreferences ?: VynozaAppPreferences()
  var currentInstallationId by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(resolvedPreferencesSource) {
    currentInstallationId = runCatching { resolvedPreferencesSource.getOrCreateInstallationId() }.getOrNull()
  }

  LaunchedEffect(currentUserId, isGuest, resolvedPreferencesSource) {
    if (isGuest) return@LaunchedEffect
    val previousUserId = runCatching { resolvedPreferencesSource.getLastActiveUserId() }.getOrNull()
    if (!previousUserId.isNullOrBlank() && previousUserId != currentUserId) {
      AccountCacheCleaner.clearTransientMediaCaches(appContext)
      userSource.setServerVerifiedOwnerUid(null)
      userSource.invalidateProfileCache()
    }
    runCatching { resolvedPreferencesSource.setLastActiveUserId(currentUserId) }
  }

  LaunchedEffect(appPreferences.videoCacheLimitMb) {
    com.vynoza.app.data.media.VynozaVideoCache.setCacheLimitMb(appContext, appPreferences.videoCacheLimitMb)
  }

  LaunchedEffect(appContext) {
    VynozaNotificationChannels.ensureChannelsCreated(appContext)
  }

  fun performCleanSignOut() {
    com.vynoza.app.data.media.VynozaVideoCache.cancelAllPrefetches()
    userSource.setServerVerifiedOwnerUid(null)
    userSource.invalidateProfileCache()
    if (pushSyncSource == null) {
      AccountCacheCleaner.clearTransientMediaCaches(appContext)
      authService.signOut()
      return
    }
    shellScope.launch {
      withTimeoutOrNull(1500L) {
        pushSyncSource.removeCurrentDeviceToken(currentUserId)
      }
      AccountCacheCleaner.clearTransientMediaCaches(appContext)
      runCatching { resolvedPreferencesSource.rotateInstallationId() }
      authService.signOut()
    }
  }

  var ownerBadgeCheckedForUid by remember(currentUserId) { mutableStateOf<String?>(null) }

  suspend fun refreshServerOwnerBadge() {
    adminMusicRepository.checkAdminStatus().onSuccess { status ->
      val isVerifiedOwner =
        status.ownerConfigured &&
          status.isOwner &&
          (status.uid.isBlank() || status.uid == currentUserId)
      ownerBadgeCheckedForUid = currentUserId
      userSource.setServerVerifiedOwnerUid(if (isVerifiedOwner) currentUserId else null)
    }
  }

  LaunchedEffect(currentUserId, isGuest, pushSyncSource, adminMusicRepository) {
    if (isGuest) return@LaunchedEffect
    val sessionValid = pushSyncSource?.syncSessionAndCheckValid(currentUserId) ?: true
    if (!sessionValid) {
      performCleanSignOut()
      return@LaunchedEffect
    }
    refreshServerOwnerBadge()
  }

  LaunchedEffect(currentRoute, currentUserId, isGuest) {
    if (!isGuest &&
      currentRoute == VynozaDestination.PROFILE.route &&
      ownerBadgeCheckedForUid != currentUserId
    ) {
      refreshServerOwnerBadge()
    }
  }

  val currentProfileForSessionFlow =
    remember(userSource, currentUserId, isGuest) {
      if (isGuest) kotlinx.coroutines.flow.flowOf(null) else userSource.observePublicProfile(currentUserId)
    }
  val currentProfileForSession by
    currentProfileForSessionFlow.collectAsStateWithLifecycle(initialValue = null)

  LaunchedEffect(currentUserId, isGuest, currentProfileForSession, authService.currentUserEmail) {
    if (isGuest) return@LaunchedEffect
    val email = authService.currentUserEmail?.trim()?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
    val profile = currentProfileForSession
    resolvedPreferencesSource.upsertSavedAccount(
      SavedAccountSummary(
        uid = currentUserId,
        email = email,
        displayName = profile?.displayName?.ifBlank { "Creator" } ?: "Creator",
        username = profile?.username?.ifBlank { "vynoza" } ?: "vynoza",
        avatarUrl = profile?.avatarUrl,
      )
    )
  }

  val notifPermissionLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
      shellScope.launch {
        resolvedPreferencesSource.setNotificationPermissionPrompted(true)
      }
    }

  LaunchedEffect(currentUserId, isGuest, checkAppUpdatesOnStart, loadedPreferences) {
    if (isGuest) return@LaunchedEffect
    val prefs = loadedPreferences ?: return@LaunchedEffect
    if (checkAppUpdatesOnStart &&
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      !prefs.notificationPermissionPrompted &&
      !VynozaNotificationDisplayHelper.hasPostNotificationsPermission(appContext)
    ) {
      resolvedPreferencesSource.setNotificationPermissionPrompted(true)
      notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  val activeInstallationId = currentInstallationId
  if (!isGuest && !activeInstallationId.isNullOrBlank()) {
    val currentSessionRevoked by
      userSource
        .observeCurrentSessionRevoked(currentUserId, activeInstallationId)
        .collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(currentSessionRevoked) {
      if (currentSessionRevoked) {
        performCleanSignOut()
      }
    }
  }

  fun updatePushPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    followsEnabled: Boolean,
  ) {
    shellScope.launch {
      if (pushSyncSource != null) {
        pushSyncSource.saveNotificationPreferences(
          userId = currentUserId,
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          followsEnabled = followsEnabled,
        )
      } else {
        resolvedPreferencesSource.setNotificationPreferencesForUser(
          userId = currentUserId,
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          followsEnabled = followsEnabled,
        )
      }
    }
  }

  fun updateExpandedPushPreferences(
    pushEnabled: Boolean,
    likesEnabled: Boolean,
    commentsEnabled: Boolean,
    repliesEnabled: Boolean,
    followsEnabled: Boolean,
    mentionsEnabled: Boolean,
    announcementsEnabled: Boolean,
  ) {
    shellScope.launch {
      if (pushSyncSource != null) {
        pushSyncSource.saveExpandedNotificationPreferences(
          userId = currentUserId,
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          repliesEnabled = repliesEnabled,
          followsEnabled = followsEnabled,
          mentionsEnabled = mentionsEnabled,
          announcementsEnabled = announcementsEnabled,
        )
      } else {
        resolvedPreferencesSource.setExpandedNotificationPreferencesForUser(
          userId = currentUserId,
          pushEnabled = pushEnabled,
          likesEnabled = likesEnabled,
          commentsEnabled = commentsEnabled,
          repliesEnabled = repliesEnabled,
          followsEnabled = followsEnabled,
          mentionsEnabled = mentionsEnabled,
          announcementsEnabled = announcementsEnabled,
        )
      }
    }
  }

  fun updateMessagesPushPreference(enabled: Boolean) {
    shellScope.launch {
      if (pushSyncSource != null) {
        pushSyncSource.saveMessagesNotificationPreference(
          userId = currentUserId,
          messagesEnabled = enabled,
        )
      } else {
        resolvedPreferencesSource.setMessagesNotificationPreferenceForUser(
          userId = currentUserId,
          enabled = enabled,
        )
      }
    }
  }

  val inboxMessagesVm: InboxMessagesViewModel? =
    if (isGuest) {
      null
    } else {
      messagingRepository?.let { msgRepo ->
        viewModel(
          key = "inbox_messages_$currentUserId",
          factory = viewModelFactory {
            initializer {
              InboxMessagesViewModel(
                messagingRepository = msgRepo,
                userRepository = userSource,
                currentUserId = currentUserId,
              )
            }
          },
        )
      }
    }
  val inboxDmUnreadCount by
    (inboxMessagesVm?.totalUnreadCount ?: kotlinx.coroutines.flow.flowOf(0))
      .collectAsStateWithLifecycle(initialValue = 0)

  val appUpdateVm: AppUpdateViewModel =
    appUpdateViewModel
      ?: viewModel(
        key = "app_update_$currentUserId",
        factory = viewModelFactory {
          initializer {
            AppUpdateViewModel(diagnosticsSource = updateDiagnosticsRepository)
          }
        },
      )
  val appUpdateState by appUpdateVm.uiState.collectAsStateWithLifecycle()
  val isUpdateDialogVisible by appUpdateVm.isDialogVisible.collectAsStateWithLifecycle()
  val updateReportSubmitState by appUpdateVm.reportSubmitState.collectAsStateWithLifecycle()

  var hasEvaluatedLaunchUpdateCheck by remember(currentUserId) { mutableStateOf(false) }
  LaunchedEffect(checkAppUpdatesOnStart, loadedPreferences, hasEvaluatedLaunchUpdateCheck) {
    if (hasEvaluatedLaunchUpdateCheck) return@LaunchedEffect
    val prefs = loadedPreferences ?: return@LaunchedEffect
    hasEvaluatedLaunchUpdateCheck = true
    if (checkAppUpdatesOnStart && prefs.autoCheckUpdatesOnLaunch) {
      appUpdateVm.checkForUpdates(appContext, force = false)
    }
  }

  LaunchedEffect(currentUserId, isGuest) {
    if (!isGuest) {
      userSource.touchPresence(currentUserId)
    }
  }

  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner, appContext, currentUserId, isGuest) {
    val observer =
      LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
          appUpdateVm.onAppResumed(appContext)
          activeEventController.refreshClockEvaluation()
          if (!isGuest) {
            shellScope.launch { userSource.touchPresence(currentUserId) }
          }
        }
      }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  AppUpdateDialogHost(
    uiState = appUpdateState,
    isDialogVisible = isUpdateDialogVisible,
    currentVersionName = appUpdateVm.currentVersionName,
    currentVersionCode = appUpdateVm.currentVersionCode,
    onUpdateNow = { release -> appUpdateVm.startDownloadAndInstall(appContext, release) },
    onCancelDownload = appUpdateVm::cancelDownload,
    onDismiss = { appUpdateVm.dismissUpdateDialog(appContext) },
    onAllowUnknownSources = { appUpdateVm.requestInstallPermission(appContext) },
    onOpenInstaller = { appUpdateVm.launchInstaller(appContext) },
    onRetryCheck = { appUpdateVm.checkForUpdates(appContext, force = true) },
    reportSubmitState = updateReportSubmitState,
    onSubmitReport = appUpdateVm::submitUpdateFailureReport,
    onResetReportState = appUpdateVm::resetReportState,
  )

  BoxWithConstraints(
    modifier = Modifier.fillMaxSize().background(VynozaObsidian)
  ) {
    val useNavigationRail = maxWidth >= 600.dp
    val isFullScreenRoute =
      currentRoute == CREATE_HUB_ROUTE ||
        currentRoute == CAMERA_STUDIO_ROUTE ||
        currentRoute == CAMERA_TEXT_ROUTE ||
        currentRoute == REUSABLE_TEMPLATES_ROUTE ||
        currentRoute == LOCAL_TEMPLATES_ROUTE ||
        currentRoute == VIDEO_EDITOR_ROUTE ||
        currentRoute == PUBLIC_PROFILE_ROUTE ||
        currentRoute == PROFILE_CONNECTIONS_ROUTE ||
        currentRoute == FOLLOWING_ACCOUNTS_ROUTE ||
        currentRoute == SETTINGS_ROUTE ||
        currentRoute == ADMIN_LOGIN_ROUTE ||
        currentRoute == ADMIN_DASHBOARD_ROUTE ||
        currentRoute == ADMIN_MUSIC_ROUTE ||
        currentRoute == ADMIN_TEMPLATES_ROUTE ||
        currentRoute == ADMIN_EVENTS_ROUTE ||
        currentRoute == ADMIN_CHALLENGES_ROUTE ||
        currentRoute == CHALLENGE_PARTICIPANT_ROUTE ||
        currentRoute == ADMIN_USERS_ROUTE ||
        currentRoute == ADMIN_VERIFIED_ROUTE ||
        currentRoute == ADMIN_MODERATION_ROUTE ||
        currentRoute == ADMIN_UPDATE_DIAGNOSTICS_ROUTE ||
        currentRoute == PRIVATE_CHAT_ROUTE ||
        (currentRoute?.startsWith("chat/") == true)

    Scaffold(
      containerColor = VynozaObsidian,
      contentWindowInsets = WindowInsets(0, 0, 0, 0),
      bottomBar = {
        if (!useNavigationRail && !isFullScreenRoute) {
          NavigationBar(
            containerColor = VynozaSurfaceDeep,
            windowInsets = WindowInsets.navigationBars,
            tonalElevation = 0.dp,
          ) {
            VynozaDestination.entries.forEach { dest ->
              val selected =
                if (dest == VynozaDestination.CREATE) {
                  currentRoute == CREATE_HUB_ROUTE ||
                    currentRoute == CAMERA_STUDIO_ROUTE ||
                    currentRoute == CAMERA_TEXT_ROUTE ||
                    currentRoute == REUSABLE_TEMPLATES_ROUTE ||
                    currentRoute == LOCAL_TEMPLATES_ROUTE ||
                    currentRoute == VIDEO_EDITOR_ROUTE
                } else {
                  currentRoute == dest.route
                }
              NavigationBarItem(
                selected = selected,
                onClick = {
                  if (dest == VynozaDestination.CREATE) {
                    openCameraStudio(textMode = false)
                  } else {
                    navigateTo(dest.route)
                  }
                },
                icon = {
                  val showBadge = dest == VynozaDestination.NOTIFICATIONS && inboxDmUnreadCount > 0
                  BadgedBox(
                    badge = {
                      if (showBadge) {
                        Badge(
                          containerColor = com.vynoza.app.ui.theme.VynozaPurplePrimary,
                          modifier = Modifier.testTag("nav_notifications_badge"),
                        ) {
                          Text(if (inboxDmUnreadCount > 99) "99+" else inboxDmUnreadCount.toString())
                        }
                      }
                    }
                  ) {
                    Icon(
                      imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                      contentDescription = stringResource(dest.labelRes),
                    )
                  }
                },
                label = {
                  Text(
                    text = stringResource(dest.labelRes),
                    style = MaterialTheme.typography.labelSmall,
                  )
                },
                colors = NavigationBarItemDefaults.colors(
                  selectedIconColor = VynozaLavenderSoft,
                  selectedTextColor = VynozaLavenderSoft,
                  indicatorColor = VynozaVioletContainer,
                  unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                  unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                modifier = Modifier.testTag(dest.testTag),
              )
            }
          }
        }
      },
    ) { innerPadding ->
      Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
        if (useNavigationRail && !isFullScreenRoute) {
          NavigationRail(
            containerColor = VynozaSurfaceDeep,
            modifier = Modifier.fillMaxHeight(),
          ) {
            VynozaDestination.entries.forEach { dest ->
              val selected =
                if (dest == VynozaDestination.CREATE) {
                  currentRoute == CREATE_HUB_ROUTE ||
                    currentRoute == CAMERA_STUDIO_ROUTE ||
                    currentRoute == CAMERA_TEXT_ROUTE ||
                    currentRoute == REUSABLE_TEMPLATES_ROUTE ||
                    currentRoute == LOCAL_TEMPLATES_ROUTE ||
                    currentRoute == VIDEO_EDITOR_ROUTE
                } else {
                  currentRoute == dest.route
                }
              NavigationRailItem(
                selected = selected,
                onClick = {
                  if (dest == VynozaDestination.CREATE) {
                    openCameraStudio(textMode = false)
                  } else {
                    navigateTo(dest.route)
                  }
                },
                icon = {
                  val showBadge = dest == VynozaDestination.NOTIFICATIONS && inboxDmUnreadCount > 0
                  BadgedBox(
                    badge = {
                      if (showBadge) {
                        Badge(
                          containerColor = com.vynoza.app.ui.theme.VynozaPurplePrimary,
                          modifier = Modifier.testTag("nav_notifications_badge"),
                        ) {
                          Text(if (inboxDmUnreadCount > 99) "99+" else inboxDmUnreadCount.toString())
                        }
                      }
                    }
                  ) {
                    Icon(
                      imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                      contentDescription = stringResource(dest.labelRes),
                    )
                  }
                },
                label = { Text(stringResource(dest.labelRes)) },
                colors = NavigationRailItemDefaults.colors(
                  selectedIconColor = VynozaLavenderSoft,
                  selectedTextColor = VynozaLavenderSoft,
                  indicatorColor = VynozaVioletContainer,
                  unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                  unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                modifier = Modifier.testTag(dest.testTag),
              )
            }
          }
        }

        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
          NavHost(
            navController = navController,
            startDestination = VynozaDestination.HOME.route,
          ) {
            composable(VynozaDestination.HOME.route) {
              val homeVm: HomeViewModel =
                viewModel(
                  key = "home_${currentUserId}_$isGuest",
                  factory = viewModelFactory {
                    initializer {
                      HomeViewModel(
                        videoRepository = videoSource,
                        userRepository = userSource,
                        currentUserId = currentUserId,
                        pushSyncSource = pushSyncSource,
                        isGuest = isGuest,
                        preferencesSource = resolvedPreferencesSource,
                      )
                    }
                  },
                )
              HomeScreen(
                viewModel = homeVm,
                isScreenVisible = currentRoute == VynozaDestination.HOME.route,
                startFeedMuted = appPreferences.startFeedMuted,
                videoDownloadEnabled = appPreferences.videoDownloadEnabled,
                targetVideoId = localTargetVideoId,
                onTargetVideoConsumed = { localTargetVideoId = null },
                targetCommentId = localTargetCommentId,
                onTargetCommentConsumed = { localTargetCommentId = null },
                onNavigateToCreate = ::openCameraStudio,
                onOpenCreatorProfile = ::openCreatorProfile,
                onOpenSearch = { navigateTo(VynozaDestination.DISCOVER.route) },
                onOpenFollowingAccounts = {
                  if (isGuest) {
                    requireGuestAuth()
                  } else {
                    navController.navigate(FOLLOWING_ACCOUNTS_ROUTE) {
                      launchSingleTop = true
                    }
                  }
                },
                moderationSource = moderationRepository,
                isGuest = isGuest,
                onRequireAuth = requireGuestAuth,
                activeEvent = activeEventState.activeEvent,
                isEventBannerDismissed = activeEventState.isBannerDismissed,
                onDismissEventBanner = activeEventController::dismissActiveBanner,
                challengesSource = challengesRepository,
                onOpenChallenges = { navigateTo(VynozaDestination.DISCOVER.route) },
              )
            }

            composable(VynozaDestination.DISCOVER.route) {
              val discoverVm: DiscoverViewModel =
                viewModel(
                  key = "discover_${currentUserId}_$isGuest",
                  factory = viewModelFactory {
                    initializer {
                      DiscoverViewModel(
                        userRepository = userSource,
                        videoRepository = videoSource,
                        currentUserId = currentUserId,
                        pushSyncSource = pushSyncSource,
                        isGuest = isGuest,
                      )
                    }
                  },
                )
              DiscoverScreen(
                viewModel = discoverVm,
                onOpenCreatorProfile = ::openCreatorProfile,
                isGuest = isGuest,
                onRequireAuth = requireGuestAuth,
                challengesSource = challengesRepository,
                onOpenChallenge = { challengeId ->
                  if (isGuest) requireGuestAuth()
                  else navController.navigate("challenge/${Uri.encode(challengeId)}") { launchSingleTop = true }
                },
              )
            }

            composable(
              route = CHALLENGE_PARTICIPANT_ROUTE,
              arguments = listOf(navArgument("challengeId") { type = NavType.StringType }),
            ) { entry ->
              if (isGuest) {
                LaunchedEffect(Unit) {
                  requireGuestAuth()
                  navController.popBackStack()
                }
              } else {
                ChallengeParticipantScreen(
                  challengeId = entry.arguments?.getString("challengeId").orEmpty(),
                  currentUserId = currentUserId,
                  challengesSource = challengesRepository,
                  videoSource = videoSource,
                  onBack = { navController.popBackStack() },
                  onCreateNewVideo = { openChallengeCamera(entry.arguments?.getString("challengeId").orEmpty()) },
                )
              }
            }

            composable(CREATE_HUB_ROUTE) {
              if (isGuest) {
                LaunchedEffect(Unit) {
                  requireGuestAuth()
                  navController.popBackStack()
                }
                return@composable
              }
              CreateHubScreen(
                userId = currentUserId,
                onClose = { navController.popBackStack() },
                onOpenCamera = { openCameraStudio(textMode = false) },
                onOpenTextCreator = { openCameraStudio(textMode = true) },
                onOpenTemplates = {
                  navController.navigate(REUSABLE_TEMPLATES_ROUTE) {
                    launchSingleTop = true
                  }
                },
                onOpenEditorWithClips = { clips ->
                  openVideoEditorWithDraft(CreateStudioDraft(clips = clips))
                },
                onOpenDraft = { draft -> openVideoEditorWithDraft(draft) },
              )
            }

            composable(CAMERA_STUDIO_ROUTE) {
              if (isGuest) {
                LaunchedEffect(Unit) {
                  requireGuestAuth()
                  navController.popBackStack()
                }
                return@composable
              }
              val onCloseCamera: () -> Unit = {
                if (pendingChallengeId != null) pendingChallengeId = null
                navController.popBackStack()
              }
              val onCaptureDone: (CameraCaptureOutput) -> Unit = { output ->
                openVideoEditorWithDraft(
                  CreateStudioDraft(
                    clips = output.clips,
                    selectedMusic = output.selectedMusic,
                    effectPresetId = output.effectPresetId,
                  )
                )
              }
              val onDraftSelected: (CreateStudioDraft) -> Unit = { draft ->
                openVideoEditorWithDraft(draft)
              }
              if (cameraStudioContent != null) {
                cameraStudioContent(onCloseCamera, onCaptureDone, onDraftSelected, ::openCreateHub)
              } else {
                CameraStudioRoute(
                  onClose = onCloseCamera,
                  onCaptureCompleted = onCaptureDone,
                  onOpenDraft = onDraftSelected,
                  onOpenCreateHub = ::openCreateHub,
                  userId = currentUserId,
                  vynozaMusicSource = vynozaMusicRepository,
                  initialCaptureMode = CaptureMode.VIDEO,
                )
              }
            }

            composable(CAMERA_TEXT_ROUTE) {
              if (isGuest) {
                LaunchedEffect(Unit) {
                  requireGuestAuth()
                  navController.popBackStack()
                }
                return@composable
              }
              val onCloseCamera: () -> Unit = { navController.popBackStack() }
              val onCaptureDone: (CameraCaptureOutput) -> Unit = { output ->
                openVideoEditorWithDraft(
                  CreateStudioDraft(
                    clips = output.clips,
                    selectedMusic = output.selectedMusic,
                    effectPresetId = output.effectPresetId,
                  )
                )
              }
              val onDraftSelected: (CreateStudioDraft) -> Unit = { draft ->
                openVideoEditorWithDraft(draft)
              }
              if (cameraStudioContent != null) {
                cameraStudioContent(onCloseCamera, onCaptureDone, onDraftSelected, ::openCreateHub)
              } else {
                CameraStudioRoute(
                  onClose = onCloseCamera,
                  onCaptureCompleted = onCaptureDone,
                  onOpenDraft = onDraftSelected,
                  onOpenCreateHub = ::openCreateHub,
                  userId = currentUserId,
                  vynozaMusicSource = vynozaMusicRepository,
                  initialCaptureMode = CaptureMode.TEXT,
                )
              }
            }

            composable(REUSABLE_TEMPLATES_ROUTE) {
              if (isGuest) {
                LaunchedEffect(Unit) {
                  requireGuestAuth()
                  navController.popBackStack()
                }
                return@composable
              }
              val reusableTemplatesVm: ReusableTemplatesViewModel =
                viewModel(
                  key = "reusable_templates_$currentUserId",
                  factory = viewModelFactory {
                    initializer { ReusableTemplatesViewModel(templateSource = videoTemplateRepository) }
                  },
                )
              ReusableTemplatesScreen(
                viewModel = reusableTemplatesVm,
                onBack = { navController.popBackStack() },
                onOpenLocalFxTemplates = {
                  navController.navigate(LOCAL_TEMPLATES_ROUTE) {
                    launchSingleTop = true
                  }
                },
                onUseTemplateDraft = { draft -> openVideoEditorWithDraft(draft) },
              )
            }

            composable(LOCAL_TEMPLATES_ROUTE) {
              if (isGuest) {
                LaunchedEffect(Unit) {
                  requireGuestAuth()
                  navController.popBackStack()
                }
                return@composable
              }
              val templatesScope = rememberCoroutineScope()
              val templatesVm: TemplatesStudioViewModel =
                viewModel(
                  key = "local_templates_$currentUserId",
                  factory = viewModelFactory {
                    initializer { TemplatesStudioViewModel() }
                  },
                )
              TemplatesStudioScreen(
                viewModel = templatesVm,
                onBackToCreate = { navController.popBackStack() },
                onExportedVideoReadyForPublish = { exportedUri ->
                  templatesScope.launch {
                    val clips = com.vynoza.app.data.studio.StudioMediaProcessor
                      .inspectGalleryUris(appContext, listOf(exportedUri))
                    if (clips.isNotEmpty()) {
                      openVideoEditorWithDraft(CreateStudioDraft(clips = clips))
                    }
                  }
                },
              )
            }

            composable(VIDEO_EDITOR_ROUTE) {
              if (isGuest) {
                LaunchedEffect(Unit) {
                  requireGuestAuth()
                  navController.popBackStack()
                }
                return@composable
              }
              val draft = pendingEditorDraft
              if (draft == null) {
                LaunchedEffect(Unit) {
                  navController.popBackStack()
                }
              } else {
                VideoEditorRoute(
                  initialDraft = draft,
                  createViewModel = sharedCreateVm,
                  onBack = {
                    if (!sharedCreateVm.uiState.value.isPublishing) {
                      sharedCreateVm.clearSelection()
                    }
                    pendingChallengeId = null
                    pendingEditorDraft = null
                    navController.popBackStack()
                  },
                  onNavigateToHome = {
                    val challengeId = pendingChallengeId
                    val published = sharedCreateVm.uiState.value.publishState
                      as? com.vynoza.app.ui.create.PublishPostState.Success
                    if (challengeId != null && published != null) {
                      val entryCaption = sharedCreateVm.uiState.value.caption
                      shellScope.launch {
                        val result = challengesRepository.submitEntry(challengeId, published.videoId, entryCaption)
                        pendingChallengeId = null
                        if (!sharedCreateVm.uiState.value.isPublishing) {
                          sharedCreateVm.clearSelection()
                        }
                        pendingEditorDraft = null
                        navController.popBackStack()
                        val notice = if (result.isSuccess) {
                          "Your video was published and submitted to the challenge for review."
                        } else {
                          result.exceptionOrNull()?.localizedMessage
                            ?: "Your video was published, but challenge submission failed. Select that video from your existing videos."
                        }
                        android.widget.Toast.makeText(appContext, notice, android.widget.Toast.LENGTH_LONG).show()
                      }
                    } else {
                      if (!sharedCreateVm.uiState.value.isPublishing) {
                        sharedCreateVm.clearSelection()
                      }
                      pendingChallengeId = null
                      pendingEditorDraft = null
                      navigateTo(VynozaDestination.HOME.route)
                    }
                  },
                  onViewPublishedPost = { videoId ->
                    val challengeId = pendingChallengeId
                    if (challengeId != null) {
                      val entryCaption = sharedCreateVm.uiState.value.caption
                      shellScope.launch {
                        val result = challengesRepository.submitEntry(challengeId, videoId, entryCaption)
                        pendingChallengeId = null
                        if (!sharedCreateVm.uiState.value.isPublishing) {
                          sharedCreateVm.clearSelection()
                        }
                        pendingEditorDraft = null
                        navController.popBackStack()
                        if (result.isFailure) {
                          android.widget.Toast.makeText(
                            appContext,
                            result.exceptionOrNull()?.localizedMessage
                              ?: "Your video was published, but challenge submission failed. Select that video from your existing videos.",
                            android.widget.Toast.LENGTH_LONG,
                          ).show()
                        } else {
                          android.widget.Toast.makeText(
                            appContext,
                            "Your video was published and submitted to the challenge for review.",
                            android.widget.Toast.LENGTH_LONG,
                          ).show()
                        }
                      }
                    } else {
                      if (!sharedCreateVm.uiState.value.isPublishing) {
                        sharedCreateVm.clearSelection()
                      }
                      pendingEditorDraft = null
                      localTargetVideoId = videoId.takeIf { it.isNotBlank() }
                      navigateTo(VynozaDestination.HOME.route)
                    }
                  },
                  userId = currentUserId,
                  vynozaMusicSource = vynozaMusicRepository,
                )
              }
            }

            composable(VynozaDestination.NOTIFICATIONS.route) {
              if (isGuest) {
                GuestInboxScreen(onSignInClick = onSignInAsGuest)
              } else {
                val notifVm: NotificationsViewModel =
                  viewModel(
                    key = "notifications_$currentUserId",
                    factory = viewModelFactory {
                      initializer {
                        NotificationsViewModel(
                          notificationRepository = notificationSource,
                          currentUserId = currentUserId,
                          preferencesFlow = userPreferencesFlow,
                        )
                      }
                    },
                  )
                NotificationsScreen(
                  viewModel = notifVm,
                  onOpenCreatorProfile = ::openCreatorProfile,
                  onOpenVideo = ::openVideoFromNotification,
                  appPreferences = appPreferences,
                  onUpdatePushPreferences = ::updatePushPreferences,
                  onUpdateExpandedPushPreferences = ::updateExpandedPushPreferences,
                  onUpdateMessagesPushPreference = ::updateMessagesPushPreference,
                  onOpenSecurityAlerts = {
                    openSecurityAlertsInSettings = true
                    navController.navigate(SETTINGS_ROUTE) {
                      launchSingleTop = true
                    }
                  },
                  onNotificationPermissionPrompted = {
                    shellScope.launch {
                      resolvedPreferencesSource.setNotificationPermissionPrompted(true)
                    }
                  },
                  showPermissionBannerIfDisabled = checkAppUpdatesOnStart,
                  messagingViewModel = inboxMessagesVm,
                  initialInboxTab = requestedInboxTab,
                  onInitialTabConsumed = { requestedInboxTab = null },
                  onOpenChat = ::openDirectChat,
                )
              }
            }

            composable(VynozaDestination.PROFILE.route) {
              if (isGuest) {
                GuestProfileScreen(onSignInClick = onSignInAsGuest)
              } else {
                val profileVm: ProfileViewModel =
                  viewModel(
                    key = "profile_$currentUserId",
                    factory = viewModelFactory {
                      initializer {
                        ProfileViewModel(
                          userRepository = userSource,
                          videoRepository = videoSource,
                          currentUserId = currentUserId,
                          preferencesSource = resolvedPreferencesSource,
                        )
                      }
                    },
                  )
                ProfileScreen(
                  viewModel = profileVm,
                  onSignOut = ::performCleanSignOut,
                  onOpenCreatorProfile = ::openCreatorProfile,
                  onOpenSettings = {
                    navController.navigate(SETTINGS_ROUTE) {
                      launchSingleTop = true
                    }
                  },
                  onOpenFollowersAccounts = {
                    navController.navigate("profile_connections/$currentUserId/followers") {
                      launchSingleTop = true
                    }
                  },
                  onOpenFollowingAccounts = {
                    navController.navigate("profile_connections/$currentUserId/following") {
                      launchSingleTop = true
                    }
                  },
                  appUpdateState = appUpdateState,
                  currentAppVersionName = appUpdateVm.currentVersionName,
                  currentAppVersionCode = appUpdateVm.currentVersionCode,
                  onCheckForUpdates = { appUpdateVm.checkForUpdates(appContext, force = true) },
                  onOpenUpdateDialog = appUpdateVm::openUpdateDialog,
                  moderationSource = moderationRepository,
                  isGuest = false,
                  onSignInClick = onSignInAsGuest,
                )
              }
            }

            composable(FOLLOWING_ACCOUNTS_ROUTE) {
              if (isGuest) {
                LaunchedEffect(Unit) {
                  requireGuestAuth()
                  navController.popBackStack(FOLLOWING_ACCOUNTS_ROUTE, inclusive = true)
                }
                return@composable
              }
              @Suppress("OPT_IN_USAGE")
              val followingVm: FollowingAccountsViewModel =
                viewModel(
                  key = "following_accounts_$currentUserId",
                  factory = viewModelFactory {
                    initializer { FollowingAccountsViewModel(userSource, currentUserId) }
                  },
                )
              FollowingAccountsScreen(
                viewModel = followingVm,
                onBack = { navController.popBackStack(FOLLOWING_ACCOUNTS_ROUTE, inclusive = true) },
                onOpenCreatorProfile = ::openCreatorProfile,
              )
            }

            composable(SETTINGS_ROUTE) {
              if (isGuest) {
                LaunchedEffect(Unit) {
                  requireGuestAuth()
                  navController.popBackStack(SETTINGS_ROUTE, inclusive = true)
                }
                return@composable
              }
              val profileVm: ProfileViewModel =
                viewModel(
                  key = "profile_$currentUserId",
                  factory = viewModelFactory {
                    initializer {
                      ProfileViewModel(
                        userRepository = userSource,
                        videoRepository = videoSource,
                        currentUserId = currentUserId,
                        preferencesSource = resolvedPreferencesSource,
                      )
                    }
                  },
                )
              val settingsVm: SettingsViewModel =
                viewModel(
                  key = "settings_$currentUserId",
                  factory = viewModelFactory {
                    initializer {
                      SettingsViewModel(
                        preferencesSource = resolvedPreferencesSource,
                        studioStore = resolvedStudioStore,
                        authService = authService,
                        pushSyncSource = pushSyncSource,
                        currentUserId = currentUserId,
                        userRepository = userSource,
                        videoRepository = videoSource,
                        notificationRepository = notificationSource,
                        mediaStorageService = resolvedMediaStorageService,
                        adminMusicRepository = adminMusicRepository,
                      )
                    }
                  },
                )
              SettingsScreen(
                profileViewModel = profileVm,
                settingsViewModel = settingsVm,
                accountEmail = authService.currentUser?.email,
                onBack = { navController.popBackStack(SETTINGS_ROUTE, inclusive = true) },
                onOpenNotifications = {
                  navController.popBackStack(SETTINGS_ROUTE, inclusive = true)
                  navigateTo(VynozaDestination.NOTIFICATIONS.route)
                },
                onSignOut = ::performCleanSignOut,
                appUpdateState = appUpdateState,
                currentAppVersionName = appUpdateVm.currentVersionName,
                currentAppVersionCode = appUpdateVm.currentVersionCode,
                onCheckForUpdates = { appUpdateVm.checkForUpdates(appContext, force = true) },
                onOpenUpdateDialog = appUpdateVm::openUpdateDialog,
                openSecurityAlertsOnLaunch = openSecurityAlertsInSettings,
                onSecurityAlertsLaunchConsumed = { openSecurityAlertsInSettings = false },
                onOpenMusicManager = {
                  navController.navigate(ADMIN_MUSIC_ROUTE) {
                    launchSingleTop = true
                  }
                },
                onOpenAdminLogin = {
                  val overrideAction = onOpenAdminLoginOverride
                  if (overrideAction != null) {
                    overrideAction()
                  } else {
                    navController.navigate(ADMIN_LOGIN_ROUTE) {
                      launchSingleTop = true
                    }
                  }
                },
              )
            }

            composable(ADMIN_LOGIN_ROUTE) {
              val adminLoginVm: AdminLoginViewModel =
                viewModel(
                  key = "admin_login_$currentUserId",
                  factory = viewModelFactory {
                    initializer {
                      AdminLoginViewModel(
                        authService = authService,
                        adminMusicRepository = adminMusicRepository,
                        pushSyncSource = pushSyncSource,
                        accessRestrictedMessage = appContext.getString(R.string.admin_login_error_access_restricted),
                        serverUnavailableMessage = appContext.getString(R.string.admin_login_error_server_unavailable),
                        networkErrorMessage = appContext.getString(R.string.admin_login_error_network),
                        sessionRequiredMessage = appContext.getString(R.string.admin_login_error_session_required),
                        invalidEmailMessage = appContext.getString(R.string.admin_login_error_invalid_email),
                        invalidPermanentEmailMessage = appContext.getString(R.string.admin_login_error_invalid_permanent_email),
                        missingPasswordMessage = appContext.getString(R.string.admin_login_error_missing_password),
                        shortPasswordMessage = appContext.getString(R.string.admin_login_error_short_password),
                        shortPermanentPasswordMessage = appContext.getString(R.string.admin_login_error_short_permanent_password),
                        passwordMismatchMessage = appContext.getString(R.string.admin_login_error_password_mismatch),
                        invalidSetupCredentialsMessage = appContext.getString(R.string.admin_login_error_invalid_setup_credentials),
                        setupCompletedMessage = appContext.getString(R.string.admin_login_error_setup_completed),
                        setupRateLimitedMessage = appContext.getString(R.string.admin_login_error_setup_rate_limited),
                        setupExpiredMessage = appContext.getString(R.string.admin_login_error_setup_expired),
                      )
                    }
                  },
                )
              AdminLoginScreen(
                viewModel = adminLoginVm,
                onBack = { navController.popBackStack(ADMIN_LOGIN_ROUTE, inclusive = true) },
                onAuthorized = {
                  navController.navigate(ADMIN_DASHBOARD_ROUTE) {
                    popUpTo(ADMIN_LOGIN_ROUTE) { inclusive = true }
                    launchSingleTop = true
                  }
                },
              )
            }

            composable(ADMIN_DASHBOARD_ROUTE) {
              val adminDashboardVm: AdminDashboardViewModel =
                viewModel(
                  key = "admin_dashboard_$currentUserId",
                  factory = viewModelFactory {
                    initializer { AdminDashboardViewModel(adminRepository = adminMusicRepository) }
                  },
                )
              AdminDashboardScreen(
                viewModel = adminDashboardVm,
                onBack = { navController.popBackStack(ADMIN_DASHBOARD_ROUTE, inclusive = true) },
                onOpenMusicManager = {
                  navController.navigate(ADMIN_MUSIC_ROUTE) {
                    launchSingleTop = true
                  }
                },
                onOpenUserManagement = {
                  navController.navigate(ADMIN_USERS_ROUTE) {
                    launchSingleTop = true
                  }
                },
                onOpenVerifiedAccounts = {
                  navController.navigate(ADMIN_VERIFIED_ROUTE) {
                    launchSingleTop = true
                  }
                },
                onOpenModeration = {
                  navController.navigate(ADMIN_MODERATION_ROUTE) {
                    launchSingleTop = true
                  }
                },
                onOpenUpdateDiagnostics = {
                  navController.navigate(ADMIN_UPDATE_DIAGNOSTICS_ROUTE) {
                    launchSingleTop = true
                  }
                },
                onOpenTemplateManager = {
                  navController.navigate(ADMIN_TEMPLATES_ROUTE) {
                    launchSingleTop = true
                  }
                },
                onOpenFestivalEvents = {
                  navController.navigate(ADMIN_EVENTS_ROUTE) { launchSingleTop = true }
                },
                onOpenChallenges = {
                  navController.navigate(ADMIN_CHALLENGES_ROUTE) { launchSingleTop = true }
                },
              )
            }

            composable(ADMIN_EVENTS_ROUTE) {
              val adminEventsVm: AdminFestivalEventsViewModel =
                viewModel(
                  key = "admin_events_$currentUserId",
                  factory = viewModelFactory {
                    initializer {
                      AdminFestivalEventsViewModel(eventsSource = appEventsRepository)
                    }
                  },
                )
              AdminFestivalEventsScreen(
                viewModel = adminEventsVm,
                onBack = { navController.popBackStack(ADMIN_EVENTS_ROUTE, inclusive = true) },
              )
            }

            composable(ADMIN_CHALLENGES_ROUTE) {
              val challengesVm: AdminChallengesViewModel = viewModel(
                key = "admin_challenges_$currentUserId",
                factory = viewModelFactory {
                  initializer { AdminChallengesViewModel(source = challengesRepository) }
                },
              )
              AdminChallengesScreen(
                viewModel = challengesVm,
                onBack = { navController.popBackStack(ADMIN_CHALLENGES_ROUTE, inclusive = true) },
              )
            }

            composable(ADMIN_TEMPLATES_ROUTE) {
              val adminTemplatesVm: AdminTemplateManagerViewModel =
                viewModel(
                  key = "admin_templates_$currentUserId",
                  factory = viewModelFactory {
                    initializer {
                      AdminTemplateManagerViewModel(
                        adminTemplateSource = adminTemplateRepository,
                        vynozaMusicSource = vynozaMusicRepository,
                      )
                    }
                  },
                )
              AdminTemplateManagerScreen(
                viewModel = adminTemplatesVm,
                onBack = { navController.popBackStack(ADMIN_TEMPLATES_ROUTE, inclusive = true) },
              )
            }

            composable(ADMIN_USERS_ROUTE) {
              val adminUsersVm: AdminUsersViewModel =
                viewModel(
                  key = "admin_users_$currentUserId",
                  factory = viewModelFactory {
                    initializer {
                      AdminUsersViewModel(
                        repository = adminUsersRepository,
                        currentAdminUid = currentUserId,
                      )
                    }
                  },
                )
              AdminUsersScreen(
                viewModel = adminUsersVm,
                onBack = { navController.popBackStack(ADMIN_USERS_ROUTE, inclusive = true) },
                onOpenPublicProfile = ::openCreatorProfile,
              )
            }

            composable(ADMIN_VERIFIED_ROUTE) {
              LaunchedEffect(isGuest) {
                if (isGuest) {
                  navController.popBackStack(ADMIN_VERIFIED_ROUTE, inclusive = true)
                }
              }
              if (!isGuest) {
                val adminVerifiedVm: AdminVerifiedAccountsViewModel =
                  viewModel(
                    key = "admin_verified_$currentUserId",
                    factory = viewModelFactory {
                      initializer {
                        AdminVerifiedAccountsViewModel(
                          repository = adminVerifiedAccountsRepository,
                          onVerificationChanged = { userId, isVerified ->
                            userSource.updateVerifiedBadgeInCache(userId, isVerified)
                          },
                        )
                      }
                    },
                  )
                AdminVerifiedAccountsScreen(
                  viewModel = adminVerifiedVm,
                  onBack = { navController.popBackStack(ADMIN_VERIFIED_ROUTE, inclusive = true) },
                  onOpenPublicProfile = ::openCreatorProfile,
                )
              }
            }

            composable(ADMIN_MUSIC_ROUTE) {
              val adminMusicVm: AdminMusicManagerViewModel =
                viewModel(
                  key = "admin_music_$currentUserId",
                  factory = viewModelFactory {
                    initializer {
                      AdminMusicManagerViewModel(
                        adminRepository = adminMusicRepository,
                        audioPreview = ExoStudioAudioPreviewController(appContext),
                      )
                    }
                  },
                )
              AdminMusicManagerScreen(
                viewModel = adminMusicVm,
                onBack = { navController.popBackStack(ADMIN_MUSIC_ROUTE, inclusive = true) },
              )
            }

            composable(ADMIN_MODERATION_ROUTE) {
              val adminModerationVm: com.vynoza.app.ui.admin.AdminModerationViewModel =
                viewModel(
                  key = "admin_moderation_$currentUserId",
                  factory = viewModelFactory {
                    initializer {
                      com.vynoza.app.ui.admin.AdminModerationViewModel(
                        moderationSource = moderationRepository,
                      )
                    }
                  },
                )
              com.vynoza.app.ui.admin.AdminModerationScreen(
                viewModel = adminModerationVm,
                onBack = { navController.popBackStack(ADMIN_MODERATION_ROUTE, inclusive = true) },
                onOpenPublicProfile = ::openCreatorProfile,
              )
            }

            composable(ADMIN_UPDATE_DIAGNOSTICS_ROUTE) {
              val diagnosticsVm: com.vynoza.app.ui.admin.AdminUpdateDiagnosticsViewModel =
                viewModel(
                  key = "admin_update_diagnostics_$currentUserId",
                  factory = viewModelFactory {
                    initializer {
                      com.vynoza.app.ui.admin.AdminUpdateDiagnosticsViewModel(
                        diagnosticsSource = updateDiagnosticsRepository,
                      )
                    }
                  },
                )
              com.vynoza.app.ui.admin.AdminUpdateDiagnosticsScreen(
                viewModel = diagnosticsVm,
                onBack = {
                  navController.popBackStack(ADMIN_UPDATE_DIAGNOSTICS_ROUTE, inclusive = true)
                },
              )
            }

            composable(
              route = PROFILE_CONNECTIONS_ROUTE,
              arguments =
                listOf(
                  navArgument("userId") { type = NavType.StringType },
                  navArgument("tab") { type = NavType.StringType },
                ),
            ) { entry ->
              val targetUserId = entry.arguments?.getString("userId").orEmpty()
              val initialTab =
                com.vynoza.app.ui.profile.ProfileConnectionTab.fromWire(
                  entry.arguments?.getString("tab"),
                )
              val connectionsVm: com.vynoza.app.ui.profile.ProfileConnectionsViewModel =
                viewModel(
                  key = "profile_connections_${currentUserId}_${targetUserId}_${initialTab.wireValue}",
                  factory = viewModelFactory {
                    initializer {
                      com.vynoza.app.ui.profile.ProfileConnectionsViewModel(
                        userRepository = userSource,
                        targetUserId = targetUserId,
                        currentUserId = currentUserId,
                        initialTab = initialTab,
                        isGuest = isGuest,
                      )
                    }
                  },
                )
              com.vynoza.app.ui.profile.ProfileConnectionsScreen(
                viewModel = connectionsVm,
                onBack = { navController.popBackStack() },
                onOpenCreatorProfile = ::openCreatorProfile,
                isGuest = isGuest,
                onRequireAuth = requireGuestAuth,
              )
            }

            composable(
              route = PUBLIC_PROFILE_ROUTE,
              arguments = listOf(navArgument("userId") { type = NavType.StringType }),
            ) { entry ->
              val targetUserId = entry.arguments?.getString("userId").orEmpty()
              val publicVm: PublicProfileViewModel =
                viewModel(
                  key = "public_profile_${currentUserId}_${targetUserId}_$isGuest",
                  factory = viewModelFactory {
                    initializer {
                      PublicProfileViewModel(
                        userRepository = userSource,
                        videoRepository = videoSource,
                        targetUserId = targetUserId,
                        currentUserId = currentUserId,
                        messagingRepository = if (isGuest) null else messagingRepository,
                        isGuest = isGuest,
                        preferencesSource = resolvedPreferencesSource,
                      )
                    }
                  },
                )
              PublicProfileScreen(
                viewModel = publicVm,
                onBack = { navController.popBackStack() },
                onOpenCreatorProfile = ::openCreatorProfile,
                onOpenFollowers = { uid ->
                  if (isGuest) {
                    requireGuestAuth()
                  } else {
                    navController.navigate("profile_connections/$uid/followers") {
                      launchSingleTop = true
                    }
                  }
                },
                onOpenFollowing = { uid ->
                  if (isGuest) {
                    requireGuestAuth()
                  } else {
                    navController.navigate("profile_connections/$uid/following") {
                      launchSingleTop = true
                    }
                  }
                },
                onOpenChat = ::openDirectChat,
                moderationSource = moderationRepository,
                isGuest = isGuest,
                onRequireAuth = requireGuestAuth,
              )
            }

            composable(
              route = PRIVATE_CHAT_ROUTE,
              arguments =
                listOf(
                  navArgument("conversationId") { type = NavType.StringType },
                  navArgument("peerId") {
                    type = NavType.StringType
                    defaultValue = ""
                  },
                ),
            ) { entry ->
              val convId = entry.arguments?.getString("conversationId").orEmpty()
              val peerId = entry.arguments?.getString("peerId").orEmpty()
              val msgRepo = messagingRepository
              if (isGuest || msgRepo == null || convId.isBlank()) {
                LaunchedEffect(Unit) {
                  if (isGuest) requireGuestAuth()
                  navController.popBackStack()
                }
              } else {
                val chatVm: PrivateChatViewModel =
                  viewModel(
                    key = "private_chat_${currentUserId}_${convId}_$peerId",
                    factory = viewModelFactory {
                      initializer {
                        PrivateChatViewModel(
                          messagingRepository = msgRepo,
                          userRepository = userSource,
                          currentUserId = currentUserId,
                          conversationId = convId,
                          initialPeerUserId = peerId,
                        )
                      }
                    },
                  )
                PrivateChatScreen(
                  viewModel = chatVm,
                  onBack = { navController.popBackStack() },
                  onOpenCreatorProfile = ::openCreatorProfile,
                )
              }
            }
          }
        }
      }
    }
  }
}
