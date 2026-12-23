package com.vynoza.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.studio.EditorTextAlignment
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.core.templates.TemplateMediaMatchResult
import com.vynoza.app.core.templates.TemplateSlotType
import com.vynoza.app.core.templates.VideoTemplateCategory
import com.vynoza.app.core.templates.VideoTemplateRecord
import com.vynoza.app.core.templates.VideoTemplateSlot
import com.vynoza.app.core.templates.VideoTemplateStatus
import com.vynoza.app.core.templates.VideoTemplateValidator
import com.vynoza.app.data.music.AudiusLicenseEvaluator
import com.vynoza.app.data.music.VynozaMusicSource
import com.vynoza.app.data.studio.StudioStoreProvider
import com.vynoza.app.data.studio.StudioVideoExporter
import com.vynoza.app.ui.studio.VideoEditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RedesignFeaturesTest {

  private val testDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun localDeviceAudio_licenseEvaluator_allowsOnlyLocalAndStreamable() {
    val validLocal =
      MusicTrack(
        id = "local_1",
        title = "My Beat",
        artistName = "Phone Audio",
        artistHandle = "device",
        artworkUrl = null,
        durationSeconds = 30,
        isStreamable = true,
        streamUrl = "content://com.android.providers.media.documents/document/audio%3A123",
        source = MusicSource.LOCAL_DEVICE,
      )
    val evalValid = AudiusLicenseEvaluator.evaluate(validLocal)
    assertTrue(evalValid.canEmbed)
    assertTrue(evalValid.badgeLabel.contains("Local Only", ignoreCase = true))

    val emptyLocal = validLocal.copy(streamUrl = "", isStreamable = false)
    assertFalse(AudiusLicenseEvaluator.evaluate(emptyLocal).canEmbed)
  }

  @Test
  fun studioVideoExporter_isLocalAudioTrack_distinguishesLocalAndRemote() {
    val base =
      MusicTrack(
        id = "t1",
        title = "Song",
        artistName = "Artist",
        artistHandle = "artist",
        artworkUrl = null,
        durationSeconds = 40,
        streamUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/vynoza/music/demo.mp3",
        source = MusicSource.VYNOZA_LIBRARY,
      )
    assertFalse(StudioVideoExporter.isLocalAudioTrack(base))
    assertTrue(StudioVideoExporter.isLocalAudioTrack(base.copy(source = MusicSource.LOCAL_DEVICE)))
    assertTrue(StudioVideoExporter.isLocalAudioTrack(base.copy(streamUrl = "content://media/external/audio/1")))
    assertTrue(StudioVideoExporter.isLocalAudioTrack(base.copy(streamUrl = "file:///data/user/0/audio.m4a")))
  }

  @Test
  fun videoTemplateValidator_matchesSlotsAndRejectsInvalidSelections() {
    val template =
      VideoTemplateRecord(
        templateId = "tpl_memories_01",
        name = "Summer Memories",
        category = VideoTemplateCategory.MEMORIES,
        status = VideoTemplateStatus.PUBLISHED,
        previewVideoUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_memories_01_preview.mp4",
        durationMs = 8_000L,
        requiredPhotoCount = 2,
        requiredVideoCount = 1,
        slots =
          listOf(
            VideoTemplateSlot(0, TemplateSlotType.PHOTO, 2_000L, "Opening Photo"),
            VideoTemplateSlot(1, TemplateSlotType.VIDEO, 4_000L, "Main Clip"),
            VideoTemplateSlot(2, TemplateSlotType.PHOTO, 2_000L, "Closing Photo"),
          ),
      )

    val photoA = EditorMediaClip(uriString = "content://p/1", kind = EditorMediaKind.PHOTO, durationMs = 5_000L)
    val photoB = EditorMediaClip(uriString = "content://p/2", kind = EditorMediaKind.PHOTO, durationMs = 5_000L)
    val videoA = EditorMediaClip(uriString = "content://v/1", kind = EditorMediaKind.VIDEO, durationMs = 12_000L)

    val tooFew = VideoTemplateValidator.matchSelectedClipsToTemplate(template, listOf(photoA, videoA))
    assertTrue(tooFew is TemplateMediaMatchResult.Invalid)
    assertTrue((tooFew as TemplateMediaMatchResult.Invalid).reason.contains("needs 3 media item"))

    val wrongTypes = VideoTemplateValidator.matchSelectedClipsToTemplate(template, listOf(photoA, photoB, photoA))
    assertTrue(wrongTypes is TemplateMediaMatchResult.Invalid)
    assertTrue((wrongTypes as TemplateMediaMatchResult.Invalid).reason.contains("video"))

    val matched = VideoTemplateValidator.matchSelectedClipsToTemplate(template, listOf(videoA, photoA, photoB))
    assertTrue(matched is TemplateMediaMatchResult.Matched)
    val ordered = (matched as TemplateMediaMatchResult.Matched).orderedClips
    assertEquals(3, ordered.size)
    assertEquals(EditorMediaKind.PHOTO, ordered[0].kind)
    assertEquals(2_000L, ordered[0].durationMs)
    assertEquals(EditorMediaKind.VIDEO, ordered[1].kind)
    assertEquals(4_000L, ordered[1].trimEndMs)
    assertEquals(EditorMediaKind.PHOTO, ordered[2].kind)
    assertEquals(2_000L, ordered[2].durationMs)
  }

  @Test
  fun videoTemplateValidator_blocksPublishingWithoutPreviewVideo() {
    val err =
      VideoTemplateValidator.validateTemplateDraftForSave(
        name = "Birthday Blast",
        requiredPhotoCount = 2,
        requiredVideoCount = 0,
        slots = emptyList(),
        previewVideoUrl = "",
        status = VideoTemplateStatus.PUBLISHED,
      )
    assertNotNull(err)
    assertTrue(err!!.contains("preview video", ignoreCase = true))

    val draftAllowed =
      VideoTemplateValidator.validateTemplateDraftForSave(
        name = "Birthday Blast",
        requiredPhotoCount = 2,
        requiredVideoCount = 0,
        slots = emptyList(),
        previewVideoUrl = "",
        status = VideoTemplateStatus.DRAFT,
      )
    assertNull(draftAllowed)

    val publishedOk =
      VideoTemplateValidator.validateTemplateDraftForSave(
        name = "Birthday Blast",
        requiredPhotoCount = 2,
        requiredVideoCount = 0,
        slots = emptyList(),
        previewVideoUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_1_preview.mp4",
        status = VideoTemplateStatus.PUBLISHED,
      )
    assertNull(publishedOk)
  }

  @Test
  fun videoEditorViewModel_supportsReorderRandomFilterTransitionTextAndSuggestions() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val store = StudioStoreProvider.get(context, userId = "test_redesign_editor")
    val clip1 = EditorMediaClip(id = "c1", uriString = "content://clip/1", kind = EditorMediaKind.VIDEO, durationMs = 4_000L)
    val clip2 = EditorMediaClip(id = "c2", uriString = "content://clip/2", kind = EditorMediaKind.PHOTO, durationMs = 3_000L)
    val libraryTrack =
      MusicTrack(
        id = "vynoza_track_1",
        title = "Night Drive",
        artistName = "VYNOZA",
        artistHandle = "vynoza",
        artworkUrl = null,
        durationSeconds = 45,
        isStreamable = true,
        streamUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/vynoza/music/night_drive.mp3",
        source = MusicSource.VYNOZA_LIBRARY,
      )
    val fakeMusic =
      object : VynozaMusicSource {
        override suspend fun getLibraryTracks(
          genre: String?,
          limit: Int,
          forceRefresh: Boolean,
        ): Result<List<MusicTrack>> = Result.success(listOf(libraryTrack))

        override suspend fun searchTracks(query: String, limit: Int): Result<List<MusicTrack>> =
          Result.success(listOf(libraryTrack))

        override suspend fun verifyTrackStreamable(trackId: String): Result<MusicTrack> =
          Result.success(libraryTrack)

        override fun isCachedVynozaTrack(trackId: String): Boolean = trackId == libraryTrack.id

        override fun invalidateCache() = Unit
      }

    val vm =
      VideoEditorViewModel(
        localStore = store,
        videoExporter = StudioVideoExporter(),
        initialDraft = CreateStudioDraft(clips = listOf(clip1, clip2)),
        vynozaMusicSource = fakeMusic,
      )
    advanceUntilIdle()

    // Automatic real music suggestions loaded from VynozaMusicSource
    assertEquals(1, vm.uiState.value.suggestedTracks.size)
    assertEquals("Night Drive", vm.uiState.value.suggestedTracks.first().title)

    // Clip reordering
    vm.moveClipRight(0)
    assertEquals("c2", vm.uiState.value.clips[0].id)
    assertEquals("c1", vm.uiState.value.clips[1].id)
    vm.moveClipLeft(1)
    assertEquals("c1", vm.uiState.value.clips[0].id)

    // Random filter always selects a non-none preset
    val pickedEffect = vm.applyRandomEffect(seed = 2)
    assertNotEquals(StudioEffectCatalog.EFFECT_NONE_ID, pickedEffect)
    assertEquals(pickedEffect, vm.uiState.value.effectPresetId)

    // Transitions & text overlay state updates
    vm.selectTransition(EditorTransitionStyle.CROSS_FADE)
    assertEquals(EditorTransitionStyle.CROSS_FADE, vm.uiState.value.transitionStyle)

    vm.updateTextOverlayText("Weekend Vlog")
    vm.updateTextOverlayPosition(EditorTextAlignment.TOP)
    vm.updateTextOverlayScale(1.25f)
    assertEquals("Weekend Vlog", vm.uiState.value.textOverlay.text)
    assertEquals(EditorTextAlignment.TOP, vm.uiState.value.textOverlay.position)
    assertEquals(1.25f, vm.uiState.value.textOverlay.fontScale, 0.01f)

    // Applying a suggested track selects it
    vm.applySuggestedTrack(libraryTrack)
    assertEquals("vynoza_track_1", vm.uiState.value.selectedMusic?.track?.id)
  }
}
