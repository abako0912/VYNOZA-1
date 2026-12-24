package com.vynoza.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.DraftPrivacy
import com.vynoza.app.core.studio.EditorCaptionOverlay
import com.vynoza.app.core.studio.EditorCaptionStyle
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.studio.EditorStickerOverlay
import com.vynoza.app.core.studio.EditorTextAlignment
import com.vynoza.app.core.studio.EditorTextOverlay
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.studio.DataStoreCreateStudioStore
import com.vynoza.app.data.studio.StudioStoreJson
import com.vynoza.app.data.studio.StudioVideoExporter
import com.vynoza.app.ui.auth.InterestSelectionScreen
import com.vynoza.app.ui.create.PublishPostState
import com.vynoza.app.ui.studio.PublishingStatusOverlay
import com.vynoza.app.ui.studio.VideoEditorExportState
import com.vynoza.app.ui.studio.VideoEditorScreen
import com.vynoza.app.ui.studio.VideoEditorViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReleaseV1022Test {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun interestsPersistence_isScopedPerUidAndIsolatedFromGuests() = runTest {
    val prefs = InMemoryVynozaPreferences()

    prefs.setInterestsStateForUser(
      userId = "uid_alpha",
      interests = listOf("Music", "Comedy"),
      completed = true,
      synced = true,
    )
    prefs.setInterestsStateForUser(
      userId = "uid_beta",
      interests = listOf("Gaming"),
      completed = false,
      synced = false,
    )
    // Guest local-only save
    prefs.setSelectedInterests(listOf("Travel"))
    prefs.setOnboardingCompleted(true)

    val alpha = prefs.preferencesFlowForUser("uid_alpha").first()
    val beta = prefs.preferencesFlowForUser("uid_beta").first()
    val guest = prefs.preferencesFlow.first()

    assertTrue(alpha.onboardingCompleted)
    assertTrue(alpha.interestsSynced)
    assertEquals(listOf("Music", "Comedy"), alpha.selectedInterests)

    assertFalse(beta.onboardingCompleted)
    assertFalse(beta.interestsSynced)
    assertEquals(listOf("Gaming"), beta.selectedInterests)

    assertTrue(guest.onboardingCompleted)
    assertFalse(guest.interestsSynced)
    assertEquals(listOf("Travel"), guest.selectedInterests)
  }

  @Test
  fun interestSelectionScreen_showsGuestNoteErrorAndEditModeSave() {
    var savedInterests: List<String>? = null
    composeTestRule.setContent {
      VynozaTheme {
        InterestSelectionScreen(
          initialSelectedInterests = listOf("Music"),
          isGuest = true,
          isEditMode = true,
          isSaving = false,
          errorMessage = "Network error while saving.",
          onComplete = { savedInterests = it },
          onBack = {},
        )
      }
    }

    composeTestRule.onNodeWithText("Network error while saving.").assertIsDisplayed()
    composeTestRule.onNodeWithTag("onboarding_chip_Gaming").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("onboarding_next_button").performClick()

    assertEquals(listOf("Music", "Gaming"), savedInterests)
  }

  @Test
  fun draftBuildPublishCaption_validatesHttpsLinkLocationAndClamps300Chars() {
    val validDraft =
      CreateStudioDraft(
        id = "d_valid",
        title = "City Walk",
        createdAtMs = 1L,
        clips = emptyList(),
        caption = "Evening vibes",
        hashtags = listOf("vynoza"),
        mentions = listOf("creator"),
        locationLabel = "London, UK",
        includeLocationInCaption = true,
        attachedLinkUrl = "https://vynoza.app/show",
        includeLinkInCaption = true,
      )
    val validCaption = validDraft.buildPublishCaption()
    assertTrue(validCaption.contains("Evening vibes"))
    assertTrue(validCaption.contains("@creator"))
    assertTrue(validCaption.contains("#vynoza"))
    assertTrue(validCaption.contains("London, UK"))
    assertTrue(validCaption.contains("https://vynoza.app/show"))

    // Reject insecure http:// link
    val httpDraft = validDraft.copy(attachedLinkUrl = "http://insecure.example.com")
    assertNull(CreateStudioDraft.normalizeHttpsLink(httpDraft.attachedLinkUrl))
    assertFalse(httpDraft.buildPublishCaption().contains("http://insecure.example.com"))

    // Clamp to Firestore 300-character limit
    val longDraft = validDraft.copy(caption = "a".repeat(320))
    assertEquals(
      CreateStudioDraft.MAX_FIRESTORE_CAPTION_LENGTH,
      longDraft.buildPublishCaption().length,
    )
  }

  @Test
  fun studioStoreJson_roundTripsNewEditorAndPublishMetadata() {
    val original =
      CreateStudioDraft(
        id = "draft_v1022",
        title = "Overlay Test",
        createdAtMs = 123456L,
        clips =
          listOf(
            EditorMediaClip(
              id = "c1",
              uriString = "file:///tmp/test.jpg",
              kind = EditorMediaKind.PHOTO,
              durationMs = 3_000L,
              trimStartMs = 0L,
              trimEndMs = 3_000L,
              displayName = "test.jpg",
            ),
          ),
        transitionStyle = EditorTransitionStyle.CROSS_FADE,
        textOverlay = EditorTextOverlay(text = "Hello", position = EditorTextAlignment.TOP, colorArgb = 0xFFFFFFFFL, fontScale = 1.2f),
        stickerOverlay = EditorStickerOverlay(symbol = "🔥", position = EditorTextAlignment.CENTER, scale = 1.3f),
        captionOverlay = EditorCaptionOverlay(text = "Subtitle line", style = EditorCaptionStyle.PURPLE),
        locationLabel = "Tokyo",
        includeLocationInCaption = true,
        attachedLinkUrl = "https://vynoza.app",
        includeLinkInCaption = true,
        shareAfterPublish = true,
        privacy = DraftPrivacy.FOLLOWERS,
      )

    val encoded = StudioStoreJson.encodeDrafts(listOf(original))
    val decoded = StudioStoreJson.decodeDrafts(encoded)
    assertEquals(1, decoded.size)
    val item = decoded.first()
    assertEquals(EditorTransitionStyle.CROSS_FADE, item.transitionStyle)
    assertEquals("Hello", item.textOverlay.text)
    assertEquals("🔥", item.stickerOverlay.symbol)
    assertEquals(EditorTextAlignment.CENTER, item.stickerOverlay.position)
    assertEquals("Subtitle line", item.captionOverlay.text)
    assertEquals(EditorCaptionStyle.PURPLE, item.captionOverlay.style)
    assertEquals("Tokyo", item.locationLabel)
    assertTrue(item.includeLocationInCaption)
    assertEquals("https://vynoza.app", item.attachedLinkUrl)
    assertTrue(item.includeLinkInCaption)
    assertTrue(item.shareAfterPublish)
    assertEquals(DraftPrivacy.FOLLOWERS, item.privacy)
  }

  @Test
  fun videoEditorScreen_verticalRailToolsAndNextToPublishWork() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val storeFile = File(context.filesDir, "v1022_test_${UUID.randomUUID()}.preferences_pb")
    val dataStore =
      PreferenceDataStoreFactory.create(
        scope = scope,
        produceFile = { storeFile },
      )
    val store = DataStoreCreateStudioStore(dataStore = dataStore, filesDir = context.filesDir)
    val draft =
      CreateStudioDraft(
        id = "d_rail",
        title = "Rail Test",
        createdAtMs = 1L,
        clips =
          listOf(
            EditorMediaClip(
              id = "clip_1",
              uriString = "file:///tmp/photo.jpg",
              kind = EditorMediaKind.PHOTO,
              durationMs = 3_000L,
              trimStartMs = 0L,
              trimEndMs = 3_000L,
              displayName = "photo.jpg",
            ),
          ),
      )
    val vm =
      VideoEditorViewModel(
        localStore = store,
        videoExporter = StudioVideoExporter(),
        audioPreviewController = null,
        createViewModel = null,
        initialDraft = draft,
        vynozaMusicSource = null,
      )

    try {
      composeTestRule.setContent {
        VynozaTheme {
          VideoEditorScreen(
            viewModel = vm,
            publishState = PublishPostState.Idle,
            onBack = {},
            onNavigateToHome = {},
          )
        }
      }

      composeTestRule.onNodeWithTag("editor_vertical_tool_rail").assertIsDisplayed()
      composeTestRule.onNodeWithTag("editor_rail_stickers").performScrollTo().performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("editor_sticker_panel").performScrollTo().assertIsDisplayed()

      composeTestRule.onNodeWithTag("editor_rail_captions").performScrollTo().performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("editor_caption_overlay_panel").performScrollTo().assertIsDisplayed()
      composeTestRule.onNodeWithTag("editor_caption_overlay_input").performScrollTo().performTextInput("Burned subtitle")
      assertEquals("Burned subtitle", vm.uiState.value.captionOverlay.text)

      composeTestRule.onNodeWithTag("editor_next_to_publish_button").performClick()
      composeTestRule.onNodeWithTag("cover_and_publish_screen").assertIsDisplayed()
    } finally {
      scope.cancel()
      storeFile.delete()
    }
  }

  @Test
  fun publishingStatusOverlay_showsViewPostAndGoHomeOnSuccess_andRetryOnError() {
    var viewedVideoId: String? = null
    var wentHome = false
    var retried = false

    composeTestRule.setContent {
      VynozaTheme {
        PublishingStatusOverlay(
          exportState = VideoEditorExportState.Idle,
          publishState = PublishPostState.Success(videoId = "vid_123", playbackUrl = "https://cdn.example/v.mp4"),
          composedCaption = "Test",
          onCancelExport = {},
          onRetryPublish = { retried = true },
          onSaveDraft = {},
          onDismissError = {},
          onViewPost = { viewedVideoId = it },
          onGoToHome = { wentHome = true },
        )
      }
    }

    composeTestRule.onNodeWithTag("editor_view_post_button").assertIsDisplayed().performClick()
    composeTestRule.onNodeWithTag("editor_watch_feed_button").assertIsDisplayed().performClick()
    assertEquals("vid_123", viewedVideoId)
    assertTrue(wentHome)
    assertFalse(retried)
  }

  @Test
  fun publishingStatusOverlay_errorShowsRetryButton() {
    var retried = false
    composeTestRule.setContent {
      VynozaTheme {
        PublishingStatusOverlay(
          exportState = VideoEditorExportState.Idle,
          publishState = PublishPostState.Error("Upload dropped"),
          composedCaption = "Test",
          onCancelExport = {},
          onRetryPublish = { retried = true },
          onSaveDraft = {},
          onDismissError = {},
          onViewPost = {},
          onGoToHome = {},
        )
      }
    }

    composeTestRule.onNodeWithTag("editor_publish_error_banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag("editor_retry_publish_button").assertIsDisplayed().performClick()
    assertTrue(retried)
  }
}
