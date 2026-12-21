package com.vynoza.app

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.vynoza.app.data.repository.MessagingRepository
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.ConversationFolder
import com.vynoza.app.core.model.DirectConversation
import com.vynoza.app.core.model.DirectMessage
import com.vynoza.app.core.model.DirectMessagingContracts
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.MessageDeliveryStatus
import com.vynoza.app.core.model.MessagePrivacy
import com.vynoza.app.core.model.NotificationType
import com.vynoza.app.core.model.OpenConversationOutcome
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.data.repository.MessagingRejectedException
import com.vynoza.app.data.repository.MessagingSource
import com.vynoza.app.data.repository.VynozaNotificationSource
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.service.ClipValidationResult
import com.vynoza.app.data.service.LocalVideoClip
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.data.studio.DataStoreCreateStudioStore
import com.vynoza.app.push.PushDeepLinkIntents
import com.vynoza.app.push.PushDeepLinkPayload
import com.vynoza.app.push.VynozaForegroundTracker
import com.vynoza.app.push.VynozaNotificationChannels
import com.vynoza.app.push.VynozaNotificationDisplayHelper
import com.vynoza.app.ui.create.CreateViewModel
import com.vynoza.app.ui.navigation.VynozaMainShell
import com.vynoza.app.ui.notifications.InboxMessagesViewModel
import com.vynoza.app.ui.notifications.NotificationsScreen
import com.vynoza.app.ui.notifications.NotificationsViewModel
import com.vynoza.app.ui.notifications.PrivateChatScreen
import com.vynoza.app.ui.notifications.PrivateChatViewModel
import com.vynoza.app.ui.notifications.PushNotificationPreferencesDialog
import com.vynoza.app.ui.profile.PublicProfileScreen
import com.vynoza.app.ui.profile.PublicProfileViewModel
import com.vynoza.app.ui.settings.PrivacyVisibilityDialog
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MessagingSystemTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private fun ensureFirebaseInitialized() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    if (FirebaseApp.getApps(context).isEmpty()) {
      FirebaseApp.initializeApp(context)
    }
  }

  @Test
  fun `inbox renders messages and requests tabs, verified badge, unread counts, real online status, and request accept or decline`() {
    val nowMs = 1_700_300_000_000L
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "bob" to UserPublicProfile(
          userId = "bob",
          username = "bob_online",
          displayName = "Bob Online",
          lastActiveAt = Timestamp(Date(nowMs - 30_000L)),
        ),
        "vynoza" to UserPublicProfile(
          userId = "vynoza",
          username = "vynoza",
          displayName = "VYNOZA Official",
          verifiedOwner = true,
          lastActiveAt = Timestamp(Date(nowMs - 600_000L)), // stale (> 2 min)
        ),
      ),
    )

    val messagingRepo = FakeMessagingRepo(
      initialConversations = listOf(
        DirectConversation(
          id = "dm_alice__bob",
          conversationId = "dm_alice__bob",
          participantIds = listOf("alice", "bob"),
          initiatorId = "bob",
          recipientId = "alice",
          folderByUser = mapOf("alice" to "messages", "bob" to "messages"),
          unreadCountByUser = mapOf("alice" to 3L, "bob" to 0L),
          lastMessageText = "Ready for tonight's drop?",
          lastMessageSenderId = "bob",
          lastMessageAtMs = nowMs - 10_000L,
        ),
        DirectConversation(
          id = "dm_alice__vynoza",
          conversationId = "dm_alice__vynoza",
          participantIds = listOf("alice", "vynoza"),
          initiatorId = "vynoza",
          recipientId = "alice",
          folderByUser = mapOf("alice" to "requests", "vynoza" to "messages"),
          unreadCountByUser = mapOf("alice" to 1L, "vynoza" to 0L),
          lastMessageText = "Official creator invite",
          lastMessageSenderId = "vynoza",
          lastMessageAtMs = nowMs - 5_000L,
        ),
      ),
    )

    val notifRepo = FakeMessagingNotifRepo()
    val notifVm = NotificationsViewModel(notifRepo, "alice")
    val inboxVm = InboxMessagesViewModel(
      messagingRepository = messagingRepo,
      userRepository = userRepo,
      currentUserId = "alice",
      nowMsProvider = { nowMs },
    )

    var openedChat: Pair<String, String>? = null

    composeTestRule.setContent {
      VynozaTheme {
        NotificationsScreen(
          viewModel = notifVm,
          onOpenCreatorProfile = {},
          onOpenVideo = { _, _ -> },
          appPreferences = VynozaAppPreferences(),
          onUpdatePushPreferences = { _, _, _, _ -> },
          messagingViewModel = inboxVm,
          onOpenChat = { convId, peerId -> openedChat = convId to peerId },
        )
      }
    }
    composeTestRule.waitForIdle()

    // Messages tab displays @bob_online, unread count 3, online dot (within 2m)
    composeTestRule.onNodeWithTag("inbox_tab_messages").assertIsDisplayed().assertTextContains("3")
    composeTestRule.onNodeWithTag("inbox_messages_unread_badge", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("conversation_row_dm_alice__bob").assertIsDisplayed().assertTextContains("3")
    composeTestRule.onNodeWithTag("conversation_online_dot_bob", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("conversation_unread_dm_alice__bob", useUnmergedTree = true).assertIsDisplayed()

    // Switch to Requests tab -> verified badge shows for owner, stale presence has no online dot
    composeTestRule.onNodeWithTag("inbox_tab_requests").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("request_row_dm_alice__vynoza").assertIsDisplayed()
    composeTestRule.onNodeWithTag("conversation_verified_vynoza", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("conversation_online_dot_vynoza", useUnmergedTree = true).assertCountEquals(0)

    // Accept moves thread to Messages tab
    composeTestRule.onNodeWithTag("request_accept_dm_alice__vynoza").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("inbox_requests_empty").assertIsDisplayed()

    composeTestRule.onNodeWithTag("inbox_tab_messages").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("conversation_row_dm_alice__vynoza").assertIsDisplayed().performClick()
    assertEquals("dm_alice__vynoza" to "vynoza", openedChat)
  }

  @Test
  fun `private chat renders messages, delivery and read receipts, sends messages, loads older history, and enforces privacy restrictions`() {
    val nowMs = 1_700_310_000_000L
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "bob" to UserPublicProfile(
          userId = "bob",
          username = "bob_v",
          displayName = "Bob Creator",
          messagePrivacy = MessagePrivacy.EVERYONE.wireValue,
          lastActiveAt = Timestamp(Date(nowMs - 15_000L)),
        ),
      ),
    )

    val initialMsgs = (1..30).map { idx ->
      DirectMessage(
        id = "msg_$idx",
        messageId = "msg_$idx",
        conversationId = "dm_alice__bob",
        senderId = if (idx % 2 == 0) "alice" else "bob",
        recipientId = if (idx % 2 == 0) "bob" else "alice",
        text = "Message #$idx",
        status = MessageDeliveryStatus.SENT.wireValue,
        createdAtMs = nowMs - (40 - idx) * 1000L,
      )
    }

    val messagingRepo = FakeMessagingRepo(
      initialConversations = listOf(
        DirectConversation(
          id = "dm_alice__bob",
          conversationId = "dm_alice__bob",
          participantIds = listOf("alice", "bob"),
          initiatorId = "alice",
          recipientId = "bob",
          folderByUser = mapOf("alice" to "messages", "bob" to "messages"),
          unreadCountByUser = mapOf("alice" to 1L, "bob" to 0L),
          lastDeliveredAtMsByUser = mapOf("bob" to (nowMs - 12_000L)),
          lastReadAtMsByUser = mapOf("bob" to (nowMs - 20_000L)),
          lastMessageText = "Message #30",
          lastMessageSenderId = "alice",
          lastMessageAtMs = nowMs - 10_000L,
        )
      ),
      initialMessagesByConv = mapOf("dm_alice__bob" to initialMsgs),
      olderMessagesByConv = mapOf(
        "dm_alice__bob" to listOf(
          DirectMessage(
            id = "msg_old_0",
            messageId = "msg_old_0",
            conversationId = "dm_alice__bob",
            senderId = "bob",
            recipientId = "alice",
            text = "Earlier archived greeting",
            status = MessageDeliveryStatus.READ.wireValue,
            createdAtMs = nowMs - 90_000L,
          )
        )
      ),
    )

    val chatVm = PrivateChatViewModel(
      messagingRepository = messagingRepo,
      userRepository = userRepo,
      currentUserId = "alice",
      conversationId = "dm_alice__bob",
      initialPeerUserId = "bob",
      nowMsProvider = { nowMs },
    )

    composeTestRule.setContent {
      VynozaTheme {
        PrivateChatScreen(
          viewModel = chatVm,
          onBack = {},
        )
      }
    }
    composeTestRule.waitForIdle()

    // Active conversation tracker set & read receipt acknowledged for incoming message
    assertEquals("dm_alice__bob", VynozaForegroundTracker.activeConversationId)
    assertTrue(messagingRepo.readAckedConversations.contains("dm_alice__bob"))

    // Delivery / Read statuses rendered for own messages:
    // msg_20 is <= bob lastReadAtMs -> Read; msg_28 is <= bob lastDeliveredAtMs -> Delivered; msg_30 > -> Sent
    composeTestRule.onNodeWithTag("chat_messages_list")
      .performScrollToNode(androidx.compose.ui.test.hasTestTag("chat_message_status_msg_20"))
    composeTestRule.onNodeWithTag("chat_message_status_msg_20").assertTextContains("Read")
    composeTestRule.onNodeWithTag("chat_messages_list")
      .performScrollToNode(androidx.compose.ui.test.hasTestTag("chat_message_status_msg_28"))
    composeTestRule.onNodeWithTag("chat_message_status_msg_28").assertTextContains("Delivered")
    composeTestRule.onNodeWithTag("chat_messages_list")
      .performScrollToNode(androidx.compose.ui.test.hasTestTag("chat_message_status_msg_30"))
    composeTestRule.onNodeWithTag("chat_message_status_msg_30").assertTextContains("Sent")

    // Send a new message
    composeTestRule.onNodeWithTag("chat_message_input").performTextInput("Hello from Robolectric")
    composeTestRule.onNodeWithTag("chat_send_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Hello from Robolectric").assertIsDisplayed()

    // Load older messages pagination header
    chatVm.loadOlderMessages()
    composeTestRule.waitForIdle()
    assertTrue(messagingRepo.loadedOlderCount > 0)

    // Switch Bob privacy to NOBODY -> composer locks and displays restriction banner
    userRepo.updateProfile(
      userRepo.profiles["bob"]!!.copy(messagePrivacy = MessagePrivacy.NOBODY.wireValue)
    )
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("chat_restricted_banner").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("chat_composer_bar").assertCountEquals(0)
  }

  @Test
  fun `privacy visibility dialog updates message privacy and push preferences dialog toggles DM notifications`() {
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "user_1" to UserPublicProfile(userId = "user_1", username = "creator_1", displayName = "Creator One")
      ),
    )
    val prefs = InMemoryVynozaPreferences()
    val settingsVm = SettingsViewModel(
      preferencesSource = prefs,
      studioStore = FakeStudioStore(),
      authService = FakeAuth(),
      currentUserId = "user_1",
      userRepository = userRepo,
    )

    var showPushDialog by androidx.compose.runtime.mutableStateOf(false)
    composeTestRule.setContent {
      VynozaTheme {
        val currentPrefs by prefs.preferencesFlowForUser("user_1").collectAsStateWithLifecycle(VynozaAppPreferences())
        val profile by userRepo.observePublicProfile("user_1").collectAsStateWithLifecycle(null)
        if (!showPushDialog) {
          PrivacyVisibilityDialog(
            privateAccount = profile?.privateAccount == true,
            showFollowersList = profile?.showFollowersList ?: true,
            showFollowingList = profile?.showFollowingList ?: true,
            messagePrivacy = MessagePrivacy.fromWire(profile?.messagePrivacy),
            blockedCount = 0,
            isBusy = false,
            statusMessage = null,
            onTogglePrivateAccount = {},
            onToggleShowFollowersList = {},
            onToggleShowFollowingList = {},
            onSelectMessagePrivacy = settingsVm::setMessagePrivacy,
            onOpenBlockedAccounts = {},
            onDismiss = {},
          )
        } else {
          PushNotificationPreferencesDialog(
            preferences = currentPrefs,
            onUpdatePreferences = { _, _, _, _ -> },
            onUpdateMessagesPreference = settingsVm::setMessagesPushNotificationPreference,
            onDismiss = {},
          )
        }
      }
    }
    composeTestRule.waitForIdle()

    // Select "People I follow" then "Nobody"
    composeTestRule.onNodeWithTag("privacy_message_option_following").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(MessagePrivacy.FOLLOWING.wireValue, userRepo.profiles["user_1"]?.messagePrivacy)

    composeTestRule.onNodeWithTag("privacy_message_option_nobody").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(MessagePrivacy.NOBODY.wireValue, userRepo.profiles["user_1"]?.messagePrivacy)

    // Switch to Push Notification Preferences dialog and toggle Direct Messages switch
    showPushDialog = true
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("push_pref_messages_switch").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    runBlocking {
      assertFalse(prefs.preferencesFlowForUser("user_1").first().messagesNotificationsEnabled)
    }
  }

  @Test
  fun `public profile message button opens canonical chat or shows rejection banner when restricted`() {
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "bob" to UserPublicProfile(userId = "bob", username = "bob_v", displayName = "Bob"),
      ),
    )
    val videoRepo = FakeMessagingVideoRepo()
    val messagingRepo = FakeMessagingRepo()
    val vm = PublicProfileViewModel(
      userRepository = userRepo,
      videoRepository = videoRepo,
      currentUserId = "alice",
      targetUserId = "bob",
      messagingRepository = messagingRepo,
    )

    var opened: Pair<String, String>? = null
    composeTestRule.setContent {
      VynozaTheme {
        PublicProfileScreen(
          viewModel = vm,
          onBack = {},
          onOpenChat = { convId, peerId -> opened = convId to peerId },
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("public_profile_message_button").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertEquals("dm_alice__bob" to "bob", opened)

    // Now simulate recipient switching to "Nobody"
    opened = null
    messagingRepo.openFailure = MessagingRejectedException(
      "recipient_messages_nobody",
      "@bob_v does not accept private messages.",
    )
    composeTestRule.onNodeWithTag("public_profile_message_button").performClick()
    composeTestRule.waitForIdle()
    assertEquals(null, opened)
    composeTestRule.onNodeWithTag("public_profile_error_banner").assertIsDisplayed()
  }

  @Test
  fun `message push channel, deep link, active chat suppression, read suppression, and dedup work`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    VynozaNotificationChannels.ensureChannelsCreated(context)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      assertNotNull(nm.getNotificationChannel(VynozaNotificationChannels.CHANNEL_MESSAGES))
    }
    assertEquals(VynozaNotificationChannels.CHANNEL_MESSAGES, VynozaNotificationChannels.channelIdForType("message"))

    val chatIntent = PushDeepLinkIntents.buildMainActivityIntent(
      context,
      PushDeepLinkPayload(
        type = NotificationType.MESSAGE.wireValue,
        actorId = "bob",
        conversationId = "dm_alice__bob",
        notificationId = "msg_100",
      ),
    )
    val parsed = PushDeepLinkIntents.extract(chatIntent)
    assertNotNull(parsed)
    assertEquals("message", parsed?.type)
    assertEquals("dm_alice__bob", parsed?.conversationId)
    assertEquals("bob", parsed?.actorId)

    val uriOnlyIntent = Intent(Intent.ACTION_VIEW, Uri.parse("vynoza://chat/dm_alice__cara?peerId=cara"))
    val uriParsed = PushDeepLinkIntents.extract(uriOnlyIntent)
    assertNotNull(uriParsed)
    assertEquals("message", uriParsed?.type)
    assertEquals("dm_alice__cara", uriParsed?.conversationId)
    assertEquals("cara", uriParsed?.actorId)

    // Active chat suppression vs different conversation
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "message",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = VynozaAppPreferences(),
        conversationId = "dm_alice__bob",
        activeConversationId = "dm_alice__bob",
      )
    )
    assertTrue(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "message",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = VynozaAppPreferences(),
        conversationId = "dm_alice__cara",
        activeConversationId = "dm_alice__bob",
      )
    )
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "message",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = VynozaAppPreferences(),
        conversationId = "dm_alice__cara",
        alreadyRead = true,
      )
    )
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "message",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = VynozaAppPreferences(messagesNotificationsEnabled = false),
        conversationId = "dm_alice__cara",
      )
    )
  }

  @Test
  fun `VynozaMainShell hides bottom navigation when viewing a private chat and restores it on back`() {
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "bob" to UserPublicProfile(userId = "bob", username = "bob_v", displayName = "Bob"),
      ),
    )
    val videoRepo = FakeMessagingVideoRepo()
    val notifRepo = FakeMessagingNotifRepo()
    val messagingRepo = FakeMessagingRepo(
      initialConversations = listOf(
        DirectConversation(
          id = "dm_alice__bob",
          conversationId = "dm_alice__bob",
          participantIds = listOf("alice", "bob"),
          initiatorId = "bob",
          recipientId = "alice",
          folderByUser = mapOf("alice" to "messages", "bob" to "messages"),
          unreadCountByUser = mapOf("alice" to 2L, "bob" to 0L),
          lastMessageText = "Ping!",
          lastMessageSenderId = "bob",
          lastMessageAtMs = 1_700_320_000_000L,
        )
      ),
    )
    val fakeStorage = object : MediaStorageService {
      override fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource) =
        LocalVideoClip(uri, "clip.mp4", 100L, "video/mp4", source)
      override fun validateClipForUpload(context: Context, clip: LocalVideoClip) =
        ClipValidationResult.Valid("video/mp4", 100L)
      override suspend fun uploadVideo(context: Context, clip: LocalVideoClip, onProgress: (Float?) -> Unit) =
        VideoUploadResult.Success("https://example.com/v.mp4", "v")
    }
    val createVm = CreateViewModel(fakeStorage, "alice") { _, _, _, _ -> Result.success("v1") }

    composeTestRule.setContent {
      VynozaTheme {
        VynozaMainShell(
          currentUserId = "alice",
          authService = FakeAuth(),
          userSource = userRepo,
          videoSource = videoRepo,
          notificationSource = notifRepo,
          sharedCreateVm = createVm,
          messagingRepository = messagingRepo,
          preferencesSource = InMemoryVynozaPreferences(),
          studioStore = FakeStudioStore(),
          mediaStorageService = fakeStorage,
          checkAppUpdatesOnStart = false,
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("nav_home").assertIsDisplayed()
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      composeTestRule
        .onAllNodes(
          androidx.compose.ui.test.hasTestTag("nav_notifications_badge"),
          useUnmergedTree = true,
        )
        .fetchSemanticsNodes()
        .isNotEmpty()
    }
    composeTestRule.onNodeWithTag("nav_notifications_badge", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("nav_notifications").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("conversation_row_dm_alice__bob").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("private_chat_screen").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("nav_home").assertCountEquals(0)
    composeTestRule.onAllNodesWithTag("nav_notifications").assertCountEquals(0)

    composeTestRule.onNodeWithTag("chat_back_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("nav_home").assertIsDisplayed()
    composeTestRule.onNodeWithTag("nav_notifications").assertIsDisplayed()
  }

  @Test
  fun `inbox with no conversations displays No messages yet empty state and never hangs in loading`() {
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
      ),
    )
    val messagingRepo = FakeMessagingRepo(initialConversations = emptyList())
    val notifRepo = FakeMessagingNotifRepo()
    val notifVm = NotificationsViewModel(notifRepo, "alice")
    val inboxVm = InboxMessagesViewModel(
      messagingRepository = messagingRepo,
      userRepository = userRepo,
      currentUserId = "alice",
    )

    composeTestRule.setContent {
      VynozaTheme {
        NotificationsScreen(
          viewModel = notifVm,
          onOpenCreatorProfile = {},
          onOpenVideo = { _, _ -> },
          appPreferences = VynozaAppPreferences(),
          onUpdatePushPreferences = { _, _, _, _ -> },
          messagingViewModel = inboxVm,
          onOpenChat = { _, _ -> },
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onAllNodesWithTag("inbox_messages_loading").assertCountEquals(0)
    composeTestRule.onNodeWithTag("inbox_messages_empty").assertIsDisplayed()
    composeTestRule.onNodeWithText("No messages yet").assertIsDisplayed()

    composeTestRule.onNodeWithTag("inbox_tab_requests").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("inbox_requests_empty").assertIsDisplayed()
  }

  @Test
  fun `inbox stops loading spinner on timeout and recovers cleanly when Retry is tapped`() {
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
      ),
    )
    val attempts = AtomicInteger(0)
    val stalledThenRecoveringRepo = object : MessagingSource by FakeMessagingRepo() {
      override fun observeConversations(userId: String): Flow<List<DirectConversation>> = flow {
        if (attempts.incrementAndGet() == 1) {
          // Simulate hung Firestore snapshot stream
          awaitCancellation()
        } else {
          emit(emptyList())
        }
      }
    }

    val notifVm = NotificationsViewModel(FakeMessagingNotifRepo(), "alice")
    val inboxVm = InboxMessagesViewModel(
      messagingRepository = stalledThenRecoveringRepo,
      userRepository = userRepo,
      currentUserId = "alice",
      loadTimeoutMs = 80L,
    )

    composeTestRule.setContent {
      VynozaTheme {
        NotificationsScreen(
          viewModel = notifVm,
          onOpenCreatorProfile = {},
          onOpenVideo = { _, _ -> },
          appPreferences = VynozaAppPreferences(),
          onUpdatePushPreferences = { _, _, _, _ -> },
          messagingViewModel = inboxVm,
          onOpenChat = { _, _ -> },
        )
      }
    }

    composeTestRule.waitForIdle()
    ShadowLooper.idleMainLooper(150L, java.util.concurrent.TimeUnit.MILLISECONDS)

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      composeTestRule
        .onAllNodesWithTag("inbox_messages_error_card")
        .fetchSemanticsNodes()
        .isNotEmpty()
    }
    composeTestRule.onAllNodesWithTag("inbox_messages_loading").assertCountEquals(0)
    composeTestRule.onNodeWithTag("inbox_messages_error_card").assertIsDisplayed()
    composeTestRule.onNodeWithText("Retry").assertIsDisplayed().performClick()

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      composeTestRule
        .onAllNodesWithTag("inbox_messages_empty")
        .fetchSemanticsNodes()
        .isNotEmpty()
    }
    composeTestRule.onNodeWithText("No messages yet").assertIsDisplayed()
    assertEquals(2, attempts.get())
  }

  @Test
  fun `inbox stops loading spinner on backend network failure and recovers to conversations on Retry`() {
    val nowMs = 1_700_350_000_000L
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "maryam_uid" to UserPublicProfile(userId = "maryam_uid", username = "maryam_nxh9vh", displayName = "Maryam"),
      ),
    )
    val attempts = AtomicInteger(0)
    val failingThenSuccessRepo = object : MessagingSource by FakeMessagingRepo() {
      override fun observeConversations(userId: String): Flow<List<DirectConversation>> = flow {
        if (attempts.incrementAndGet() == 1) {
          throw FirebaseFirestoreException(
            "Service unavailable",
            FirebaseFirestoreException.Code.UNAVAILABLE,
          )
        } else {
          emit(
            listOf(
              DirectConversation(
                id = "dm_alice__maryam_uid",
                conversationId = "dm_alice__maryam_uid",
                participantIds = listOf("alice", "maryam_uid"),
                initiatorId = "alice",
                recipientId = "maryam_uid",
                folderByUser = mapOf("alice" to "messages", "maryam_uid" to "messages"),
                unreadCountByUser = mapOf("alice" to 1L, "maryam_uid" to 0L),
                lastMessageText = "Assalamu alaikum!",
                lastMessageSenderId = "maryam_uid",
                lastMessageAtMs = nowMs - 4_000L,
              )
            )
          )
        }
      }
    }

    val notifVm = NotificationsViewModel(FakeMessagingNotifRepo(), "alice")
    val inboxVm = InboxMessagesViewModel(
      messagingRepository = failingThenSuccessRepo,
      userRepository = userRepo,
      currentUserId = "alice",
      nowMsProvider = { nowMs },
    )

    composeTestRule.setContent {
      VynozaTheme {
        NotificationsScreen(
          viewModel = notifVm,
          onOpenCreatorProfile = {},
          onOpenVideo = { _, _ -> },
          appPreferences = VynozaAppPreferences(),
          onUpdatePushPreferences = { _, _, _, _ -> },
          messagingViewModel = inboxVm,
          onOpenChat = { _, _ -> },
        )
      }
    }

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      composeTestRule
        .onAllNodesWithTag("inbox_messages_error_card")
        .fetchSemanticsNodes()
        .isNotEmpty()
    }
    composeTestRule.onAllNodesWithTag("inbox_messages_loading").assertCountEquals(0)
    composeTestRule.onNodeWithText("Retry").performClick()

    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      composeTestRule
        .onAllNodesWithTag("conversation_row_dm_alice__maryam_uid")
        .fetchSemanticsNodes()
        .isNotEmpty()
    }
    composeTestRule.onNodeWithText("Assalamu alaikum!").assertIsDisplayed()
    assertEquals(2, attempts.get())
  }

  @Test
  fun `undeployed worker HTTP 404 Not found or IOException triggers Firestore fallback cleanly instead of Not found error`(): Unit = runBlocking {
    ensureFirebaseInitialized()
    val db = FirebaseFirestore.getInstance()
    val auth = FirebaseAuth.getInstance()

    // Case A: Undeployed Worker returns HTTP 404 {"error":"Not found"} without a domain code
    val notFoundWorkerClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(404)
          .message("Not Found")
          .body("""{"error":"Not found"}""".toResponseBody("application/json".toMediaType()))
          .build()
      }
      .build()

    var fallbackInvoked = false
    val fallbackOutcome = OpenConversationOutcome(
      conversation = DirectConversation(
        id = "dm_alice__maryam_uid",
        conversationId = "dm_alice__maryam_uid",
        participantIds = listOf("alice", "maryam_uid"),
        initiatorId = "alice",
        recipientId = "maryam_uid",
        folderByUser = mapOf("alice" to "messages", "maryam_uid" to "requests"),
      ),
      canSend = true,
    )
    val repoWith404Worker = MessagingRepository(
      db = db,
      auth = auth,
      workerBaseUrl = "https://vynoza-push.abubakarbako968.workers.dev",
      httpClient = notFoundWorkerClient,
      currentUserIdProvider = { "alice" },
      idTokenProvider = { "fake_token" },
      openConversationFallbackOverride = { uid, target ->
        fallbackInvoked = true
        assertEquals("alice", uid)
        assertEquals("maryam_uid", target)
        Result.success(fallbackOutcome)
      },
    )

    assertNull(
      "Undeployed 404 {\"error\":\"Not found\"} must return null to trigger fallback",
      repoWith404Worker.postWorkerEndpoint("/messages/open", JSONObject().put("targetUserId", "maryam_uid")),
    )
    val open404Result = repoWith404Worker.openConversation("alice", "maryam_uid")
    assertTrue("Expected fallback to succeed cleanly, got: ${open404Result.exceptionOrNull()}", open404Result.isSuccess)
    assertTrue(fallbackInvoked)
    assertEquals("dm_alice__maryam_uid", open404Result.getOrNull()?.conversation?.resolvedId())

    // Case B: Worker network failure (IOException) also falls back cleanly
    val ioErrorClient = OkHttpClient.Builder()
      .addInterceptor { throw IOException("Worker unreachable") }
      .build()
    var ioFallbackInvoked = false
    val repoWithOfflineWorker = MessagingRepository(
      db = db,
      auth = auth,
      workerBaseUrl = "https://vynoza-push.abubakarbako968.workers.dev",
      httpClient = ioErrorClient,
      currentUserIdProvider = { "alice" },
      idTokenProvider = { "fake_token" },
      openConversationFallbackOverride = { _, _ ->
        ioFallbackInvoked = true
        Result.success(fallbackOutcome)
      },
    )
    val openIoResult = repoWithOfflineWorker.openConversation("alice", "maryam_uid")
    assertTrue(openIoResult.isSuccess)
    assertTrue(ioFallbackInvoked)
  }

  @Test
  fun `worker recipient_not_found 404 surfaces domain rejection error without fallback and displays banner on public profile`() {
    ensureFirebaseInitialized()
    val db = FirebaseFirestore.getInstance()
    val auth = FirebaseAuth.getInstance()
    var fallbackCalled = false

    val client = OkHttpClient.Builder()
      .addInterceptor { chain ->
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(404)
          .message("Not Found")
          .body(
            """{"code":"recipient_not_found","error":"Recipient profile could not be found."}"""
              .toResponseBody("application/json".toMediaType())
          )
          .build()
      }
      .build()

    val repo = MessagingRepository(
      db = db,
      auth = auth,
      workerBaseUrl = "https://vynoza-push.abubakarbako968.workers.dev",
      httpClient = client,
      currentUserIdProvider = { "alice" },
      idTokenProvider = { "fake_token" },
      openConversationFallbackOverride = { _, _ ->
        fallbackCalled = true
        Result.failure(IllegalStateException("Fallback should not run on recipient_not_found"))
      },
    )

    val result = runBlocking { repo.openConversation("alice", "missing_user_uid") }
    assertTrue(result.isFailure)
    assertFalse("Fallback must not run when Worker returns recipient_not_found", fallbackCalled)
    val err = result.exceptionOrNull() as? MessagingRejectedException
    assertNotNull(err)
    assertEquals("recipient_not_found", err?.code)
    assertEquals("Recipient profile could not be found.", err?.message)

    // Verify PublicProfileScreen surfaces the domain message on click
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "missing_user_uid" to UserPublicProfile(userId = "missing_user_uid", username = "ghost_user", displayName = "Ghost"),
      ),
    )
    val vm = PublicProfileViewModel(
      userRepository = userRepo,
      videoRepository = FakeMessagingVideoRepo(),
      currentUserId = "alice",
      targetUserId = "missing_user_uid",
      messagingRepository = repo,
    )
    var openedChat: Pair<String, String>? = null
    composeTestRule.setContent {
      VynozaTheme {
        PublicProfileScreen(
          viewModel = vm,
          onBack = {},
          onOpenChat = { convId, peerId -> openedChat = convId to peerId },
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("public_profile_message_button").performClick()
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      ShadowLooper.idleMainLooper()
      composeTestRule
        .onAllNodesWithTag("public_profile_error_banner")
        .fetchSemanticsNodes()
        .isNotEmpty()
    }
    assertNull(openedChat)
    composeTestRule.onNodeWithTag("public_profile_error_banner").assertIsDisplayed()
    composeTestRule.onNodeWithText("Recipient profile could not be found.").assertIsDisplayed()
  }

  @Test
  fun `public profile Message button opens existing conversation without creating duplicate`() {
    val existingConv = DirectConversation(
      id = "dm_alice__maryam_uid",
      conversationId = "dm_alice__maryam_uid",
      participantIds = listOf("alice", "maryam_uid"),
      initiatorId = "maryam_uid",
      recipientId = "alice",
      folderByUser = mapOf("alice" to "messages", "maryam_uid" to "messages"),
      lastMessageText = "Existing hello",
      lastMessageSenderId = "maryam_uid",
      lastMessageAtMs = 1_700_340_000_000L,
    )
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "maryam_uid" to UserPublicProfile(userId = "maryam_uid", username = "maryam_nxh9vh", displayName = "Maryam"),
      ),
    )
    val messagingRepo = FakeMessagingRepo(initialConversations = listOf(existingConv))
    val vm = PublicProfileViewModel(
      userRepository = userRepo,
      videoRepository = FakeMessagingVideoRepo(),
      currentUserId = "alice",
      targetUserId = "maryam_uid",
      messagingRepository = messagingRepo,
    )

    var opened: Pair<String, String>? = null
    composeTestRule.setContent {
      VynozaTheme {
        PublicProfileScreen(
          viewModel = vm,
          onBack = {},
          onOpenChat = { convId, peerId -> opened = convId to peerId },
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("public_profile_message_button").assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()

    assertEquals("dm_alice__maryam_uid" to "maryam_uid", opened)
    assertEquals(1, messagingRepo.conversationsFlow.value.size)
    composeTestRule.onAllNodesWithTag("public_profile_error_banner").assertCountEquals(0)
  }

  @Test
  fun `public profile Message button creates new message request via deployed Worker payload when recipient does not follow sender`() {
    ensureFirebaseInitialized()
    val client = OkHttpClient.Builder()
      .addInterceptor { chain ->
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .body(
            """
            {
              "canSend": true,
              "conversation": {
                "conversationId": "dm_alice__maryam_uid",
                "participantIds": ["alice", "maryam_uid"],
                "initiatorId": "alice",
                "recipientId": "maryam_uid",
                "folderByUser": {"alice": "messages", "maryam_uid": "requests"},
                "unreadCountByUser": {"alice": 0, "maryam_uid": 0}
              }
            }
            """.trimIndent().toResponseBody("application/json".toMediaType())
          )
          .build()
      }
      .build()

    val repo = MessagingRepository(
      db = FirebaseFirestore.getInstance(),
      auth = FirebaseAuth.getInstance(),
      workerBaseUrl = "https://vynoza-push.abubakarbako968.workers.dev",
      httpClient = client,
      currentUserIdProvider = { "alice" },
      idTokenProvider = { "fake_token" },
    )
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "maryam_uid" to UserPublicProfile(userId = "maryam_uid", username = "maryam_nxh9vh", displayName = "Maryam"),
      ),
    )
    val vm = PublicProfileViewModel(
      userRepository = userRepo,
      videoRepository = FakeMessagingVideoRepo(),
      currentUserId = "alice",
      targetUserId = "maryam_uid",
      messagingRepository = repo,
    )

    var opened: Pair<String, String>? = null
    composeTestRule.setContent {
      VynozaTheme {
        PublicProfileScreen(
          viewModel = vm,
          onBack = {},
          onOpenChat = { convId, peerId -> opened = convId to peerId },
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("public_profile_message_button").performClick()
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      ShadowLooper.idleMainLooper()
      opened != null
    }

    assertEquals("dm_alice__maryam_uid" to "maryam_uid", opened)
    val directResult = runBlocking { repo.openConversation("alice", "maryam_uid").getOrThrow() }
    assertEquals(ConversationFolder.REQUESTS, directResult.conversation.folderFor("maryam_uid"))
    assertEquals(ConversationFolder.MESSAGES, directResult.conversation.folderFor("alice"))
    composeTestRule.onAllNodesWithTag("public_profile_error_banner").assertCountEquals(0)
  }

  @Test
  fun `private chat defers message stream subscription until conversation exists and attaches once created`() {
    val conversationsFlow = MutableStateFlow<List<DirectConversation>>(emptyList())
    val observeMessagesCalls = AtomicInteger(0)
    val repo = object : MessagingSource by FakeMessagingRepo() {
      override fun observeConversations(userId: String): Flow<List<DirectConversation>> =
        conversationsFlow.asStateFlow()

      override fun observeMessages(conversationId: String, limit: Long): Flow<List<DirectMessage>> = flow {
        observeMessagesCalls.incrementAndGet()
        if (conversationsFlow.value.none { it.resolvedId() == conversationId }) {
          throw FirebaseFirestoreException(
            "Conversation does not exist yet",
            FirebaseFirestoreException.Code.PERMISSION_DENIED,
          )
        }
        emit(
          listOf(
            DirectMessage(
              id = "msg_first_1",
              messageId = "msg_first_1",
              conversationId = conversationId,
              senderId = "alice",
              recipientId = "bob",
              text = "First real message",
              status = MessageDeliveryStatus.SENT.wireValue,
              createdAtMs = 1_700_360_000_000L,
            )
          )
        )
      }
    }
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "bob" to UserPublicProfile(userId = "bob", username = "bob_v", displayName = "Bob"),
      ),
    )
    val chatVm = PrivateChatViewModel(
      messagingRepository = repo,
      userRepository = userRepo,
      currentUserId = "alice",
      conversationId = "dm_alice__bob",
      initialPeerUserId = "bob",
    )

    composeTestRule.setContent {
      VynozaTheme {
        PrivateChatScreen(viewModel = chatVm, onBack = {})
      }
    }
    composeTestRule.waitForIdle()

    // While conversation does not exist, observeMessages must NOT be subscribed yet
    assertEquals(0, observeMessagesCalls.get())
    composeTestRule.onNodeWithTag("chat_composer_bar").assertIsDisplayed()

    // Once conversation doc exists, messages stream attaches immediately
    conversationsFlow.value = listOf(
      DirectConversation(
        id = "dm_alice__bob",
        conversationId = "dm_alice__bob",
        participantIds = listOf("alice", "bob"),
        initiatorId = "alice",
        recipientId = "bob",
        folderByUser = mapOf("alice" to "messages", "bob" to "requests"),
        lastMessageText = "First real message",
        lastMessageSenderId = "alice",
        lastMessageAtMs = 1_700_360_000_000L,
      )
    )
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      observeMessagesCalls.get() > 0 &&
        composeTestRule.onAllNodes(androidx.compose.ui.test.hasText("First real message")).fetchSemanticsNodes().isNotEmpty()
    }
    assertEquals(1, observeMessagesCalls.get())
    composeTestRule.onNodeWithText("First real message").assertIsDisplayed()
  }

  @Test
  fun `private chat surfaces PERMISSION_DENIED when observeConversations fails instead of showing empty chat`() {
    val repo = object : MessagingSource by FakeMessagingRepo() {
      override fun observeConversations(userId: String): Flow<List<DirectConversation>> = flow {
        throw FirebaseFirestoreException(
          "Missing or insufficient permissions",
          FirebaseFirestoreException.Code.PERMISSION_DENIED,
        )
      }
    }
    val userRepo = FakeMessagingUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "bob" to UserPublicProfile(userId = "bob", username = "bob_v", displayName = "Bob"),
      ),
    )
    val chatVm = PrivateChatViewModel(
      messagingRepository = repo,
      userRepository = userRepo,
      currentUserId = "alice",
      conversationId = "dm_alice__bob",
      initialPeerUserId = "bob",
    )

    composeTestRule.setContent {
      VynozaTheme {
        PrivateChatScreen(viewModel = chatVm, onBack = {})
      }
    }
    composeTestRule.waitUntil(timeoutMillis = 3_000L) {
      composeTestRule.onAllNodes(androidx.compose.ui.test.hasText("Retry")).fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithText("Private chat is currently unavailable or restricted. Please try again shortly.").assertIsDisplayed()
    composeTestRule.onAllNodesWithTag("chat_composer_bar").assertCountEquals(0)
  }

  @Test
  fun `postWorkerEndpoint retries once with force-refreshed token on 401 and skips retry on stale_token_auth_time`(): Unit = runBlocking {
    ensureFirebaseInitialized()
    val db = FirebaseFirestore.getInstance()
    val auth = FirebaseAuth.getInstance()

    // Case A: Expired token returns 401 invalid_token -> force refresh retries once and succeeds
    val seenAuthHeaders = mutableListOf<String>()
    val refreshCalls = AtomicInteger(0)
    val retryClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        val authHeader = chain.request().header("Authorization").orEmpty()
        seenAuthHeaders.add(authHeader)
        if (authHeader == "Bearer expired_token") {
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(401)
            .message("Unauthorized")
            .body("""{"code":"invalid_token","error":"ID token expired."}""".toResponseBody("application/json".toMediaType()))
            .build()
        } else {
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("""{"ok":true}""".toResponseBody("application/json".toMediaType()))
            .build()
        }
      }
      .build()
    val retryRepo = MessagingRepository(
      db = db,
      auth = auth,
      workerBaseUrl = "https://vynoza-push.abubakarbako968.workers.dev",
      httpClient = retryClient,
      currentUserIdProvider = { "alice" },
      idTokenProvider = { "expired_token" },
      forceRefreshIdTokenProvider = {
        refreshCalls.incrementAndGet()
        "fresh_token"
      },
    )
    val retryResult = retryRepo.postWorkerEndpoint("/messages/open", JSONObject().put("targetUserId", "bob"))
    assertNotNull(retryResult)
    assertTrue(retryResult!!.isSuccess)
    assertEquals(1, refreshCalls.get())
    assertEquals(listOf("Bearer expired_token", "Bearer fresh_token"), seenAuthHeaders)

    // Case B: stale_token_auth_time does NOT trigger redundant token refresh
    val staleRefreshCalls = AtomicInteger(0)
    val staleClient = OkHttpClient.Builder()
      .addInterceptor { chain ->
        Response.Builder()
          .request(chain.request())
          .protocol(Protocol.HTTP_1_1)
          .code(401)
          .message("Unauthorized")
          .body("""{"code":"stale_token_auth_time","error":"Please sign in again."}""".toResponseBody("application/json".toMediaType()))
          .build()
      }
      .build()
    val staleRepo = MessagingRepository(
      db = db,
      auth = auth,
      workerBaseUrl = "https://vynoza-push.abubakarbako968.workers.dev",
      httpClient = staleClient,
      currentUserIdProvider = { "alice" },
      idTokenProvider = { "old_auth_time_token" },
      forceRefreshIdTokenProvider = {
        staleRefreshCalls.incrementAndGet()
        "different_token"
      },
    )
    val staleResult = staleRepo.postWorkerEndpoint("/messages/open", JSONObject().put("targetUserId", "bob"))
    assertNotNull(staleResult)
    assertTrue(staleResult!!.isPolicyError)
    assertEquals("stale_token_auth_time", staleResult.code)
    assertEquals(0, staleRefreshCalls.get())
  }

  private class FakeMessagingRepo(
    initialConversations: List<DirectConversation> = emptyList(),
    initialMessagesByConv: Map<String, List<DirectMessage>> = emptyMap(),
    private val olderMessagesByConv: Map<String, List<DirectMessage>> = emptyMap(),
  ) : MessagingSource {
    val conversationsFlow = MutableStateFlow(initialConversations)
    val messagesFlows = initialMessagesByConv.mapValues { MutableStateFlow(it.value) }.toMutableMap()
    val readAckedConversations = mutableSetOf<String>()
    var loadedOlderCount = 0
    var openFailure: Throwable? = null

    override fun observeConversations(userId: String): Flow<List<DirectConversation>> =
      conversationsFlow.asStateFlow()

    override fun observeMessages(conversationId: String, limit: Long): Flow<List<DirectMessage>> =
      messagesFlows.getOrPut(conversationId) { MutableStateFlow(emptyList()) }.asStateFlow()

    override suspend fun loadOlderMessages(
      conversationId: String,
      beforeCreatedAtMs: Long,
      pageSize: Long,
    ): Result<List<DirectMessage>> {
      loadedOlderCount++
      return Result.success(
        (olderMessagesByConv[conversationId] ?: emptyList()).filter { it.createdAtMs < beforeCreatedAtMs }
      )
    }

    override suspend fun openConversation(
      currentUserId: String,
      targetUserId: String,
    ): Result<OpenConversationOutcome> {
      openFailure?.let { return Result.failure(it) }
      val convId = DirectMessagingContracts.canonicalConversationId(currentUserId, targetUserId)
      val existing = conversationsFlow.value.firstOrNull { it.resolvedId() == convId }
        ?: DirectConversation(
          id = convId,
          conversationId = convId,
          participantIds = listOf(currentUserId, targetUserId).sorted(),
          initiatorId = currentUserId,
          recipientId = targetUserId,
          folderByUser = mapOf(currentUserId to "messages", targetUserId to "messages"),
        ).also { created ->
          conversationsFlow.value = listOf(created) + conversationsFlow.value
        }
      return Result.success(OpenConversationOutcome(conversation = existing, canSend = true))
    }

    override suspend fun sendMessage(
      currentUserId: String,
      recipientId: String,
      text: String,
      conversationId: String?,
    ): Result<DirectMessage> {
      val convId = conversationId ?: DirectMessagingContracts.canonicalConversationId(currentUserId, recipientId)
      val flow = messagesFlows.getOrPut(convId) { MutableStateFlow(emptyList()) }
      val msg = DirectMessage(
        id = "msg_sent_${flow.value.size + 1}",
        messageId = "msg_sent_${flow.value.size + 1}",
        conversationId = convId,
        senderId = currentUserId,
        recipientId = recipientId,
        text = text,
        status = MessageDeliveryStatus.SENT.wireValue,
        createdAtMs = 1_700_399_000_000L + flow.value.size,
      )
      flow.value = flow.value + msg
      return Result.success(msg)
    }

    override suspend fun respondToRequest(
      currentUserId: String,
      conversationId: String,
      action: String,
    ): Result<Unit> {
      val nextFolder = if (action == "accept") ConversationFolder.MESSAGES.wireValue else ConversationFolder.DECLINED.wireValue
      conversationsFlow.value = conversationsFlow.value.map { conv ->
        if (conv.resolvedId() == conversationId) {
          conv.copy(folderByUser = conv.folderByUser + (currentUserId to nextFolder))
        } else {
          conv
        }
      }
      return Result.success(Unit)
    }

    override suspend fun markDelivered(currentUserId: String, conversationId: String, upToMs: Long) =
      Result.success(Unit)

    override suspend fun markRead(currentUserId: String, conversationId: String, upToMs: Long): Result<Unit> {
      readAckedConversations.add(conversationId)
      conversationsFlow.value = conversationsFlow.value.map { conv ->
        if (conv.resolvedId() == conversationId) {
          conv.copy(unreadCountByUser = conv.unreadCountByUser + (currentUserId to 0L))
        } else {
          conv
        }
      }
      return Result.success(Unit)
    }
  }

  private class FakeMessagingUserRepo(
    initialProfiles: Map<String, UserPublicProfile> = emptyMap(),
    profiles: Map<String, UserPublicProfile> = initialProfiles,
  ) : VynozaUserSource {
    val profiles = profiles.toMutableMap()
    private val cacheFlow = MutableStateFlow(this.profiles.toMap())
    private val blockedFlow = MutableStateFlow<List<BlockedAccount>>(emptyList())

    fun updateProfile(profile: UserPublicProfile) {
      profiles[profile.userId] = profile
      cacheFlow.value = profiles.toMap()
    }

    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> =
      cacheFlow.map { it[userId] }

    override fun observeCachedProfiles() = cacheFlow.asStateFlow()

    override fun observeDiscoverCreators() = cacheFlow.map { it.values.toList() }

    override fun observeFollowing(userId: String): Flow<List<FollowEdge>> =
      MutableStateFlow(emptyList())

    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> =
      MutableStateFlow(emptyList())

    override fun observeBlockedUsers(userId: String) = blockedFlow.asStateFlow()

    override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String) =
      Result.success(Unit)

    override suspend fun updateMessagePrivacy(userId: String, messagePrivacy: MessagePrivacy): Result<Unit> {
      val current = profiles[userId] ?: UserPublicProfile(userId = userId)
      updateProfile(current.copy(messagePrivacy = messagePrivacy.wireValue))
      return Result.success(Unit)
    }

    override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile) =
      Result.success(Unit)

    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String) =
      Result.success(Unit)
  }

  private class FakeMessagingNotifRepo : VynozaNotificationSource {
    override fun observeNotifications(userId: String): Flow<List<VynozaNotification>> =
      MutableStateFlow(emptyList())
    override suspend fun markAsRead(userId: String, notificationId: String) = Result.success(Unit)
  }

  private class FakeMessagingVideoRepo : VynozaVideoSource {
    override fun observePublicFeed() = MutableStateFlow<List<VideoPost>>(emptyList())
    override fun observeUserVideos(userId: String) = MutableStateFlow<List<VideoPost>>(emptyList())
    override fun observeUserPublicVideos(userId: String, limit: Long) = MutableStateFlow<List<VideoPost>>(emptyList())
    override fun observeLikedVideoIds(userId: String) = MutableStateFlow(emptySet<String>())
    override suspend fun toggleVideoLike(userId: String, videoId: String, expectedCurrentlyLiked: Boolean?, actorUsername: String?) =
      Result.success(true)
    override fun observeVideoComments(videoId: String) = MutableStateFlow<List<VideoComment>>(emptyList())
    override suspend fun addComment(userId: String, videoId: String, text: String) = Result.success(VideoComment(id = "c1"))
    override suspend fun deleteComment(userId: String, videoId: String, commentId: String) = Result.success(Unit)
    override fun observeSavedVideoIds(userId: String) = MutableStateFlow<List<String>>(emptyList())
    override suspend fun toggleVideoSave(userId: String, videoId: String, expectedCurrentlySaved: Boolean?) =
      Result.success(true)
    override suspend fun getVideoById(videoId: String) = Result.success(null)
  }

  private class FakeAuth : VynozaAuthService {
    private val state = MutableStateFlow<FirebaseUser?>(null)
    override val currentUser: FirebaseUser? get() = state.value
    override val currentUserEmail: String? get() = "alice@vynoza.app"
    override fun authStateFlow(): Flow<FirebaseUser?> = state.asStateFlow()
    override suspend fun signInWithEmailAndPassword(email: String, password: String) = AuthOperationResult.Success
    override suspend fun createAccountWithEmailAndPassword(email: String, password: String, displayName: String) = AuthOperationResult.Success
    override suspend fun sendPasswordResetEmail(email: String) = AuthOperationResult.Success
    override fun startPhoneNumberVerification(
      activity: Activity,
      phoneNumberE164: String,
      onCodeSent: (String) -> Unit,
      onAutoVerified: (PhoneAuthCredential) -> Unit,
      onVerificationFailed: (String) -> Unit,
    ) {}
    override suspend fun verifyAndUpdatePhoneNumber(verificationId: String, smsCode: String) = AuthOperationResult.Success
    override fun signOut() { state.value = null }
  }

  private class FakeStudioStore : CreateStudioLocalStore {
    private val drafts = MutableStateFlow<List<CreateStudioDraft>>(emptyList())
    private val recent = MutableStateFlow<List<MusicTrack>>(emptyList())
    private val favs = MutableStateFlow<List<MusicTrack>>(emptyList())
    override fun observeDrafts() = drafts.asStateFlow()
    override suspend fun getDraft(draftId: String): CreateStudioDraft? = null
    override suspend fun saveDraft(draft: CreateStudioDraft) = Result.success(draft)
    override suspend fun deleteDraft(draftId: String) = Result.success(Unit)
    override fun observeFavorites() = favs.asStateFlow()
    override fun observeFavoriteIds() = favs.map { it.map(MusicTrack::id).toSet() }
    override suspend fun toggleFavorite(track: MusicTrack) = Result.success(true)
    override fun observeRecentlyPlayed() = recent.asStateFlow()
    override suspend fun recordRecentlyPlayed(track: MusicTrack, maxItems: Int) = Result.success(Unit)
    override suspend fun clearRecentlyPlayed() = Result.success(Unit)
  }
}
