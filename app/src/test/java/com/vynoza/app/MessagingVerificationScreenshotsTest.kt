package com.vynoza.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.vynoza.app.core.model.BlockedAccount
import com.vynoza.app.core.model.ConversationFolder
import com.vynoza.app.core.model.DirectConversation
import com.vynoza.app.core.model.DirectMessage
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.MessagePrivacy
import com.vynoza.app.core.model.OpenConversationOutcome
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.data.repository.MessagingRepository
import com.vynoza.app.data.repository.MessagingSource
import com.vynoza.app.data.repository.VynozaNotificationSource
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.ui.notifications.InboxMessagesViewModel
import com.vynoza.app.ui.notifications.NotificationsScreen
import com.vynoza.app.ui.notifications.NotificationsViewModel
import com.vynoza.app.ui.notifications.PrivateChatScreen
import com.vynoza.app.ui.notifications.PrivateChatViewModel
import com.vynoza.app.ui.profile.PublicProfileScreen
import com.vynoza.app.ui.profile.PublicProfileViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessagingVerificationScreenshotsTest {

  @get:Rule
  val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private fun captureDecorViewBitmap(): Bitmap {
    composeTestRule.waitForIdle()
    val decorView = composeTestRule.activity.window.decorView
    val width = decorView.width.coerceAtLeast(1236)
    val height = decorView.height.coerceAtLeast(2745)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    decorView.draw(canvas)
    return bitmap
  }

  private fun saveArtifactIfWorkspaceAvailable(fileName: String, bitmap: Bitmap) {
    if (File("../gradlew").exists()) {
      val outDir = File("../.aistudio/artifacts/brain/f2c1a13a-1b06-4cfd-ac19-b525868dd8cb")
      outDir.mkdirs()
      FileOutputStream(File(outDir, fileName)).use { out ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
      }
    }
  }

  @Test
  fun `render inbox empty state verification screenshot`() {
    val userRepo = ScreenshotUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
      ),
    )
    val messagingRepo = ScreenshotMessagingRepo(initialConversations = emptyList())
    val notifVm = NotificationsViewModel(ScreenshotNotifRepo(), "alice")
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
    composeTestRule.onNodeWithTag("inbox_messages_empty").assertIsDisplayed()
    composeTestRule.onNodeWithText("No messages yet").assertIsDisplayed()

    val bitmap = captureDecorViewBitmap()
    assertTrue(bitmap.width > 200 && bitmap.height > 200)
    saveArtifactIfWorkspaceAvailable("inbox_empty_state.png", bitmap)
  }

  @Test
  fun `render public profile Message tap opening PrivateChat verification screenshot`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    if (FirebaseApp.getApps(context).isEmpty()) {
      FirebaseApp.initializeApp(context)
    }

    val nowMs = 1_700_400_000_000L
    val maryamProfile = UserPublicProfile(
      userId = "maryam_uid",
      username = "maryam_nxh9vh",
      displayName = "Maryam",
      bio = "Creating moments on VYNOZA",
      followersCount = 148,
      followingCount = 92,
      messagePrivacy = MessagePrivacy.EVERYONE.wireValue,
    )
    val userRepo = ScreenshotUserRepo(
      profiles = mapOf(
        "alice" to UserPublicProfile(userId = "alice", username = "alice_v", displayName = "Alice"),
        "maryam_uid" to maryamProfile,
      ),
    )

    val messagingRepo = ScreenshotMessagingRepo(
      initialConversations = emptyList(),
      initialMessagesByConv = emptyMap(),
    )

    // Exercise the real PublicProfileViewModel -> MessagingRepository.openConversation path,
    // simulating an undeployed Worker returning 404 {"error":"Not found"} and falling back cleanly!
    val realRepoWith404Worker = MessagingRepository(
      db = FirebaseFirestore.getInstance(),
      auth = FirebaseAuth.getInstance(),
      workerBaseUrl = "https://vynoza-push.abubakarbako968.workers.dev",
      httpClient = okhttp3.OkHttpClient.Builder()
        .addInterceptor { chain ->
          okhttp3.Response.Builder()
            .request(chain.request())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(404)
            .message("Not Found")
            .body("""{"error":"Not found"}""".toResponseBody("application/json".toMediaType()))
            .build()
        }
        .build(),
      currentUserIdProvider = { "alice" },
      idTokenProvider = { "fake_token" },
      openConversationFallbackOverride = { uid, target ->
        messagingRepo.openConversation(uid, target)
      },
    )

    val profileVm = PublicProfileViewModel(
      userRepository = userRepo,
      videoRepository = ScreenshotVideoRepo(),
      currentUserId = "alice",
      targetUserId = "maryam_uid",
      messagingRepository = realRepoWith404Worker,
    )

    composeTestRule.setContent {
      VynozaTheme {
        var openedChat by remember { mutableStateOf<Pair<String, String>?>(null) }
        val activeChat = openedChat
        if (activeChat == null) {
          PublicProfileScreen(
            viewModel = profileVm,
            onBack = {},
            onOpenChat = { convId, peerId -> openedChat = convId to peerId },
          )
        } else {
          val chatVm = remember(activeChat.first, activeChat.second) {
            PrivateChatViewModel(
              messagingRepository = messagingRepo,
              userRepository = userRepo,
              currentUserId = "alice",
              conversationId = activeChat.first,
              initialPeerUserId = activeChat.second,
              nowMsProvider = { nowMs },
            )
          }
          PrivateChatScreen(
            viewModel = chatVm,
            onBack = { openedChat = null },
          )
        }
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("public_profile_message_button").assertIsDisplayed().performClick()

    composeTestRule.waitUntil(timeoutMillis = 4_000L) {
      ShadowLooper.idleMainLooper()
      runCatching {
        composeTestRule.onNodeWithTag("private_chat_screen").assertIsDisplayed()
        true
      }.getOrDefault(false)
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("private_chat_screen").assertIsDisplayed()
    composeTestRule.onNodeWithText("Maryam").assertIsDisplayed()
    composeTestRule.onNodeWithText("@maryam_nxh9vh").assertIsDisplayed()
    composeTestRule.onNodeWithTag("chat_composer_bar").assertIsDisplayed()

    val bitmap = captureDecorViewBitmap()
    assertTrue(bitmap.width > 200 && bitmap.height > 200)
    saveArtifactIfWorkspaceAvailable("public_profile_opened_chat.png", bitmap)
  }

  private class ScreenshotMessagingRepo(
    initialConversations: List<DirectConversation> = emptyList(),
    initialMessagesByConv: Map<String, List<DirectMessage>> = emptyMap(),
  ) : MessagingSource {
    val conversationsFlow = MutableStateFlow(initialConversations)
    val messagesFlows = initialMessagesByConv.mapValues { MutableStateFlow(it.value) }.toMutableMap()

    override fun observeConversations(userId: String): Flow<List<DirectConversation>> =
      conversationsFlow.asStateFlow()

    override fun observeMessages(conversationId: String, limit: Long): Flow<List<DirectMessage>> =
      messagesFlows.getOrPut(conversationId) { MutableStateFlow(emptyList()) }.asStateFlow()

    override suspend fun loadOlderMessages(
      conversationId: String,
      beforeCreatedAtMs: Long,
      pageSize: Long,
    ): Result<List<DirectMessage>> = Result.success(emptyList())

    override suspend fun openConversation(
      currentUserId: String,
      targetUserId: String,
    ): Result<OpenConversationOutcome> {
      val convId = "dm_${listOf(currentUserId, targetUserId).sorted().joinToString("__")}"
      val conv = conversationsFlow.value.firstOrNull { it.resolvedId() == convId }
        ?: DirectConversation(
          id = convId,
          conversationId = convId,
          participantIds = listOf(currentUserId, targetUserId).sorted(),
          initiatorId = currentUserId,
          recipientId = targetUserId,
          folderByUser = mapOf(currentUserId to "messages", targetUserId to ConversationFolder.REQUESTS.wireValue),
        ).also { created ->
          conversationsFlow.value = listOf(created) + conversationsFlow.value
        }
      return Result.success(OpenConversationOutcome(conversation = conv, canSend = true))
    }

    override suspend fun sendMessage(
      currentUserId: String,
      recipientId: String,
      text: String,
      conversationId: String?,
    ): Result<DirectMessage> = Result.failure(UnsupportedOperationException())

    override suspend fun respondToRequest(
      currentUserId: String,
      conversationId: String,
      action: String,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun markDelivered(currentUserId: String, conversationId: String, upToMs: Long) =
      Result.success(Unit)

    override suspend fun markRead(currentUserId: String, conversationId: String, upToMs: Long) =
      Result.success(Unit)
  }

  private class ScreenshotUserRepo(
    private val profiles: Map<String, UserPublicProfile>,
  ) : VynozaUserSource {
    private val cacheFlow = MutableStateFlow(profiles)
    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> = cacheFlow.map { it[userId] }
    override fun observeCachedProfiles() = cacheFlow.asStateFlow()
    override fun observeDiscoverCreators() = cacheFlow.map { it.values.toList() }
    override fun observeFollowing(userId: String): Flow<List<FollowEdge>> = MutableStateFlow(emptyList())
    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> = MutableStateFlow(emptyList())
    override fun observeBlockedUsers(userId: String): Flow<List<BlockedAccount>> = MutableStateFlow(emptyList())
    override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String) =
      Result.success(Unit)
    override suspend fun updateMessagePrivacy(userId: String, messagePrivacy: MessagePrivacy) = Result.success(Unit)
    override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile) =
      Result.success(Unit)
    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String) = Result.success(Unit)
  }

  private class ScreenshotNotifRepo : VynozaNotificationSource {
    override fun observeNotifications(userId: String): Flow<List<VynozaNotification>> = MutableStateFlow(emptyList())
    override suspend fun markAsRead(userId: String, notificationId: String) = Result.success(Unit)
  }

  private class ScreenshotVideoRepo : VynozaVideoSource {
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
}
