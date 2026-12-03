package com.vynoza.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.vynoza.app.core.model.NotificationType
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.data.preferences.DataStoreVynozaPreferences
import com.vynoza.app.data.preferences.VynozaAppPreferences
import com.vynoza.app.data.repository.VynozaNotificationSource
import com.vynoza.app.push.PushDeepLinkIntents
import com.vynoza.app.push.PushDeepLinkPayload
import com.vynoza.app.push.PushDispatchClient
import com.vynoza.app.push.PushDispatchOutcome
import com.vynoza.app.push.PushNotificationDispatchRequest
import com.vynoza.app.push.VynozaNotificationChannels
import com.vynoza.app.push.VynozaNotificationDisplayHelper
import com.vynoza.app.ui.notifications.NotificationsScreen
import com.vynoza.app.ui.notifications.NotificationsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PushNotificationsTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `notification channels are created cleanly for likes comments follows and general`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    VynozaNotificationChannels.ensureChannelsCreated(context)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      assertNotNull(manager.getNotificationChannel(VynozaNotificationChannels.CHANNEL_LIKES))
      assertNotNull(manager.getNotificationChannel(VynozaNotificationChannels.CHANNEL_COMMENTS))
      assertNotNull(manager.getNotificationChannel(VynozaNotificationChannels.CHANNEL_FOLLOWS))
      assertNotNull(manager.getNotificationChannel(VynozaNotificationChannels.CHANNEL_SECURITY_ALERTS))
      assertNotNull(manager.getNotificationChannel(VynozaNotificationChannels.CHANNEL_ANNOUNCEMENTS))
      assertNotNull(manager.getNotificationChannel(VynozaNotificationChannels.CHANNEL_GENERAL))
    }
    assertEquals(VynozaNotificationChannels.CHANNEL_COMMENTS, VynozaNotificationChannels.channelIdForType("comment"))
    assertEquals(VynozaNotificationChannels.CHANNEL_COMMENTS, VynozaNotificationChannels.channelIdForType("reply"))
    assertEquals(VynozaNotificationChannels.CHANNEL_COMMENTS, VynozaNotificationChannels.channelIdForType("mention"))
    assertEquals(VynozaNotificationChannels.CHANNEL_LIKES, VynozaNotificationChannels.channelIdForType("like"))
    assertEquals(VynozaNotificationChannels.CHANNEL_FOLLOWS, VynozaNotificationChannels.channelIdForType("follow"))
    assertEquals(VynozaNotificationChannels.CHANNEL_SECURITY_ALERTS, VynozaNotificationChannels.channelIdForType("security_alert"))
    assertEquals(VynozaNotificationChannels.CHANNEL_ANNOUNCEMENTS, VynozaNotificationChannels.channelIdForType("announcement"))
  }

  @Test
  fun `deep link intents round trip like comment and follow notification targets`() {
    val context = ApplicationProvider.getApplicationContext<Context>()

    val commentIntent =
      PushDeepLinkIntents.buildMainActivityIntent(
        context,
        PushDeepLinkPayload(
          type = "comment",
          targetVideoId = "vid_abc",
          targetCommentId = "cmt_xyz",
          actorId = "bob",
          notificationId = "notif_1",
        ),
      )
    val commentParsed = PushDeepLinkIntents.extract(commentIntent)
    assertNotNull(commentParsed)
    assertEquals("comment", commentParsed?.type)
    assertEquals("vid_abc", commentParsed?.targetVideoId)
    assertEquals("cmt_xyz", commentParsed?.targetCommentId)
    assertEquals("bob", commentParsed?.actorId)

    val followUriIntent = Intent(Intent.ACTION_VIEW, Uri.parse("vynoza://user/alice"))
    val followParsed = PushDeepLinkIntents.extract(followUriIntent)
    assertNotNull(followParsed)
    assertEquals("follow", followParsed?.type)
    assertEquals("alice", followParsed?.actorId)

    val securityIntent =
      PushDeepLinkIntents.buildMainActivityIntent(
        context,
        PushDeepLinkPayload(type = "security_alert", notificationId = "notif_sec"),
      )
    val securityParsed = PushDeepLinkIntents.extract(securityIntent)
    assertNotNull(securityParsed)
    assertEquals("security_alert", securityParsed?.type)

    val announcementIntent =
      PushDeepLinkIntents.buildMainActivityIntent(
        context,
        PushDeepLinkPayload(type = "announcement", notificationId = "notif_ann"),
      )
    val announcementParsed = PushDeepLinkIntents.extract(announcementIntent)
    assertNotNull(announcementParsed)
    assertEquals("announcement", announcementParsed?.type)
  }

  @Test
  fun `display helper filters by preferences recipient mismatch and foreground inbox visibility`() {
    val prefs = VynozaAppPreferences(pushEnabled = true, likesNotificationsEnabled = false)
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "like",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = prefs,
        isNotificationsScreenVisible = false,
      )
    )
    assertTrue(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "comment",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = prefs,
        isNotificationsScreenVisible = false,
      )
    )
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "comment",
        recipientId = "alice",
        signedInUid = "bob",
        preferences = prefs,
        isNotificationsScreenVisible = false,
      )
    )
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "comment",
        recipientId = "alice",
        signedInUid = null,
        preferences = prefs,
        isNotificationsScreenVisible = false,
      )
    )
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "system",
        recipientId = null,
        signedInUid = "",
        preferences = prefs,
        isNotificationsScreenVisible = false,
      )
    )
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "comment",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = prefs,
        isNotificationsScreenVisible = true,
      )
    )

    // Security alerts remain protected and enabled even if pushEnabled is turned off
    val disabledPushPrefs =
      VynozaAppPreferences(
        pushEnabled = false,
        repliesNotificationsEnabled = false,
        mentionsNotificationsEnabled = false,
        announcementsNotificationsEnabled = false,
        securityAlertsEnabled = true,
      )
    assertTrue(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "security_alert",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = disabledPushPrefs,
        isNotificationsScreenVisible = false,
      )
    )
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "reply",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = VynozaAppPreferences(repliesNotificationsEnabled = false),
        isNotificationsScreenVisible = false,
      )
    )
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "mention",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = VynozaAppPreferences(mentionsNotificationsEnabled = false),
        isNotificationsScreenVisible = false,
      )
    )
    assertFalse(
      VynozaNotificationDisplayHelper.shouldDisplayNotification(
        type = "announcement",
        recipientId = "alice",
        signedInUid = "alice",
        preferences = VynozaAppPreferences(announcementsNotificationsEnabled = false),
        isNotificationsScreenVisible = false,
      )
    )

    // Without POST_NOTIFICATIONS permission on SDK 34, showPushNotification degrades safely
    val context = ApplicationProvider.getApplicationContext<Context>()
    val shown =
      VynozaNotificationDisplayHelper.showPushNotification(
        context = context,
        data = mapOf("type" to "comment", "recipientId" to "alice", "actorUsername" to "bob"),
        signedInUid = "alice",
        preferences = VynozaAppPreferences(),
      )
    assertFalse(shown)
  }

  @Test
  fun `push dispatch client maps success retryable permanent and blank url outcomes`() {
    fun clientWithStatus(code: Int): PushDispatchClient {
      val okHttp =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            Response.Builder()
              .request(chain.request())
              .protocol(Protocol.HTTP_1_1)
              .code(code)
              .message("Test")
              .body("{}".toResponseBody("application/json".toMediaType()))
              .build()
          }
          .build()
      return PushDispatchClient(okHttp)
    }

    val payload =
      PushNotificationDispatchRequest(
        notificationId = "notif_1",
        type = "like",
        recipientId = "alice",
        targetVideoId = "vid_1",
      )

    assertEquals(null, PushDispatchClient.resolveConfiguredWorkerUrl(""))
    assertEquals(null, PushDispatchClient.resolveConfiguredWorkerUrl(PushDispatchClient.WORKER_URL_PLACEHOLDER))
    assertEquals("https://worker.example", PushDispatchClient.resolveConfiguredWorkerUrl("https://worker.example/"))
    assertEquals(
      "https://vynoza-push.abubakarbako968.workers.dev",
      PushDispatchClient.resolveConfiguredWorkerUrl(BuildConfig.VYNOZA_PUSH_WORKER_URL),
    )
    assertEquals(PushDispatchOutcome.Success, clientWithStatus(500).dispatch("", "jwt", payload))
    assertEquals(
      PushDispatchOutcome.Success,
      clientWithStatus(500).dispatch(PushDispatchClient.WORKER_URL_PLACEHOLDER, "jwt", payload),
    )
    assertEquals(PushDispatchOutcome.Success, clientWithStatus(200).dispatch("https://worker.example", "jwt", payload))
    assertEquals(PushDispatchOutcome.Unauthorized, clientWithStatus(401).dispatch("https://worker.example", "jwt", payload))
    assertTrue(clientWithStatus(503).dispatch("https://worker.example", "jwt", payload) is PushDispatchOutcome.RetryableFailure)
    assertTrue(clientWithStatus(403).dispatch("https://worker.example", "jwt", payload) is PushDispatchOutcome.PermanentFailure)
  }

  @Test
  fun `datastore persists push notification preferences and stable installationId`() {
    val file = File.createTempFile("vynoza_push_prefs", ".preferences_pb")
    file.delete()
    val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val installId1: String
    runBlocking {
      try {
        val store =
          DataStoreVynozaPreferences(
            PreferenceDataStoreFactory.create(scope = scope1, produceFile = { file })
          )
        store.setExpandedNotificationPreferences(
          pushEnabled = true,
          likesEnabled = false,
          commentsEnabled = true,
          repliesEnabled = false,
          followsEnabled = false,
          mentionsEnabled = false,
          announcementsEnabled = false,
        )
        store.setNotificationPermissionPrompted(true)
        installId1 = store.getOrCreateInstallationId()
      } finally {
        scope1.coroutineContext.job.cancelAndJoin()
      }
    }

    val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    runBlocking {
      try {
        val reopened =
          DataStoreVynozaPreferences(
            PreferenceDataStoreFactory.create(scope = scope2, produceFile = { file })
          )
        val loaded = reopened.preferencesFlow.first()
        assertTrue(loaded.pushEnabled)
        assertFalse(loaded.likesNotificationsEnabled)
        assertTrue(loaded.commentsNotificationsEnabled)
        assertFalse(loaded.repliesNotificationsEnabled)
        assertFalse(loaded.followsNotificationsEnabled)
        assertFalse(loaded.mentionsNotificationsEnabled)
        assertFalse(loaded.announcementsNotificationsEnabled)
        assertTrue(loaded.securityAlertsEnabled)
        assertTrue(loaded.notificationPermissionPrompted)
        assertEquals(installId1, reopened.getOrCreateInstallationId())
      } finally {
        scope2.coroutineContext.job.cancelAndJoin()
      }
    }
  }

  @Test
  fun `notifications screen routes comment and follow taps and updates push preferences dialog`() {
    val notifFlow =
      MutableStateFlow(
        listOf(
          VynozaNotification(
            id = "n_cmt",
            recipientId = "alice",
            actorId = "bob",
            actorUsername = "bob_v",
            type = NotificationType.COMMENT.wireValue,
            targetVideoId = "vid_42",
            targetCommentId = "cmt_99",
            message = "@bob_v commented: Great edit!",
            read = false,
          ),
          VynozaNotification(
            id = "n_follow",
            recipientId = "alice",
            actorId = "cara",
            actorUsername = "cara_c",
            type = NotificationType.FOLLOW.wireValue,
            message = "@cara_c started following you",
            read = true,
          ),
        )
      )
    val repo =
      object : VynozaNotificationSource {
        override fun observeNotifications(userId: String): Flow<List<VynozaNotification>> = notifFlow
        override suspend fun markAsRead(userId: String, notificationId: String) = Result.success(Unit)
      }
    val vm = NotificationsViewModel(repo, "alice")

    var openedVideo: Pair<String, String?>? = null
    var openedProfile: String? = null
    var updatedPrefs: List<Boolean>? = null

    composeTestRule.setContent {
      VynozaTheme {
        NotificationsScreen(
          viewModel = vm,
          onOpenCreatorProfile = { openedProfile = it },
          onOpenVideo = { videoId, commentId -> openedVideo = videoId to commentId },
          appPreferences = VynozaAppPreferences(),
          onUpdatePushPreferences = { push, likes, comments, follows ->
            updatedPrefs = listOf(push, likes, comments, follows)
          },
        )
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("notification_item_n_cmt").performClick()
    assertEquals("vid_42" to "cmt_99", openedVideo)

    composeTestRule.onNodeWithTag("notification_item_n_follow").performClick()
    assertEquals("cara", openedProfile)

    composeTestRule.onNodeWithTag("notifications_push_prefs_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("push_preferences_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("push_pref_likes_switch").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(listOf(true, false, true, true), updatedPrefs)
  }
}
