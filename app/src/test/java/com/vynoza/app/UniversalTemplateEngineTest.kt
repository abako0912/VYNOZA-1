package com.vynoza.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.MusicTrimSelection
import com.vynoza.app.core.templates.SlotAssignmentState
import com.vynoza.app.core.templates.SlotFillResult
import com.vynoza.app.core.templates.TEMPLATE_RECIPE_SCHEMA_VERSION
import com.vynoza.app.core.templates.TemplateAspectRatio
import com.vynoza.app.core.templates.TemplateFitMode
import com.vynoza.app.core.templates.TemplateMotionAnimation
import com.vynoza.app.core.templates.TemplateRecipe
import com.vynoza.app.core.templates.TemplateRecipeCodec
import com.vynoza.app.core.templates.TemplateRecipeEngine
import com.vynoza.app.core.templates.TemplateRecipeMusic
import com.vynoza.app.core.templates.TemplateRecipeSlot
import com.vynoza.app.core.templates.TemplateRecipeTextOverlay
import com.vynoza.app.core.templates.TemplateSlotType
import com.vynoza.app.core.templates.TemplateTextAlign
import com.vynoza.app.core.templates.TemplateTextAnimation
import com.vynoza.app.core.templates.TemplateTextFontFamily
import com.vynoza.app.core.templates.TemplateTransitionType
import com.vynoza.app.core.templates.VideoTemplateCategory
import com.vynoza.app.core.templates.VideoTemplateRecord
import com.vynoza.app.core.templates.VideoTemplateSlot
import com.vynoza.app.core.templates.VideoTemplateStatus
import com.vynoza.app.data.studio.RecipeOverlapVideoCompositorSettings
import com.vynoza.app.data.studio.StudioExportRequest
import com.vynoza.app.data.studio.StudioStoreJson
import com.vynoza.app.data.studio.StudioStoreProvider
import com.vynoza.app.data.studio.StudioVideoExporter
import com.vynoza.app.data.templates.AdminTemplateSource
import com.vynoza.app.data.templates.TemplateUploadSignature
import com.vynoza.app.data.templates.TemplateUploadedAsset
import com.vynoza.app.ui.admin.AdminTemplateManagerViewModel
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UniversalTemplateEngineTest {

  private val testDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun buildPhoto(id: String, dur: Long = 4_000L) =
    EditorMediaClip(id = id, uriString = "content://media/photo/$id", kind = EditorMediaKind.PHOTO, durationMs = dur)

  private fun buildVideo(id: String, dur: Long = 10_000L) =
    EditorMediaClip(id = id, uriString = "content://media/video/$id", kind = EditorMediaKind.VIDEO, durationMs = dur)

  @Test
  fun recipeCodec_roundTripsDiverse2_4_8SlotRecipesWithoutLoss() {
    for (slotCount in listOf(2, 4, 8)) {
      val slots =
        (0 until slotCount).map { idx ->
          TemplateRecipeSlot(
            id = "s_$idx",
            index = idx,
            mediaType = if (idx % 3 == 0) TemplateSlotType.VIDEO else TemplateSlotType.PHOTO,
            label = "Moment ${idx + 1}",
            durationMs = 1_500L + (idx % 3) * 500L,
            fitMode = if (idx % 2 == 0) TemplateFitMode.CROP_FILL else TemplateFitMode.FIT_CENTER,
            positionX = if (idx % 2 == 0) 0.1f else -0.1f,
            positionY = 0.05f,
            scale = 1.1f,
            rotationDeg = if (idx == 0) 2.5f else 0f,
            animation = TemplateMotionAnimation.entries[idx % TemplateMotionAnimation.entries.size],
            transitionOut = TemplateTransitionType.entries[idx % TemplateTransitionType.entries.size],
            transitionDurationMs = 300L,
            effectPresetId = if (idx == 1) "golden_hour" else "",
            audioVolume = if (idx % 2 == 0) 0.7f else 1.0f,
            muted = idx == 0,
          )
        }
      val recipe =
        TemplateRecipe(
          schemaVersion = TEMPLATE_RECIPE_SCHEMA_VERSION,
          aspectRatio = if (slotCount == 8) TemplateAspectRatio.RATIO_4_5 else TemplateAspectRatio.RATIO_9_16,
          fps = 30,
          slots = slots,
          textOverlays =
            listOf(
              TemplateRecipeTextOverlay(
                id = "t_1",
                text = "Opening",
                placeholder = "Your Title",
                editable = true,
                startTimeMs = 0L,
                endTimeMs = 2_000L,
                positionX = 0.5f,
                positionY = 0.25f,
                fontFamily = TemplateTextFontFamily.SERIF_EDITORIAL,
                fontSizeSp = 28f,
                colorArgb = 0xFFFDE047L,
                alignment = TemplateTextAlign.CENTER,
                animation = TemplateTextAnimation.POP_IN,
              ),
              TemplateRecipeTextOverlay(
                id = "t_2",
                text = "Outro",
                placeholder = "Outro Line",
                editable = false,
                startTimeMs = 2_000L,
                endTimeMs = 3_500L,
                fontFamily = TemplateTextFontFamily.MONO_TYPE,
                animation = TemplateTextAnimation.TYPEWRITER,
              ),
            ),
          music =
            TemplateRecipeMusic(
              trackId = "vyz_01",
              title = "Night Pulse",
              streamUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/vynoza/music/night.mp3",
              startOffsetMs = 1_500L,
              volume = 0.8f,
              fadeInMs = 300L,
              fadeOutMs = 600L,
              bpm = 120,
              beatMarkersMs = listOf(500L, 1_000L, 1_500L, 2_000L),
            ),
          globalEffectPresetId = "violet_aura",
          originalAudioVolume = 0.6f,
          musicVolume = 0.8f,
          beatSyncEnabled = true,
        )

      val encoded = TemplateRecipeCodec.encode(recipe)
      val decoded = TemplateRecipeCodec.decode(encoded)
      assertNotNull(decoded)
      decoded!!
      assertEquals(TEMPLATE_RECIPE_SCHEMA_VERSION, decoded.schemaVersion)
      assertEquals(slotCount, decoded.slots.size)
      assertEquals(recipe.aspectRatio, decoded.aspectRatio)
      assertEquals(2, decoded.textOverlays.size)
      assertEquals(TemplateTextFontFamily.SERIF_EDITORIAL, decoded.textOverlays[0].fontFamily)
      assertEquals(TemplateTextAnimation.TYPEWRITER, decoded.textOverlays[1].animation)
      assertEquals(120, decoded.music?.bpm)
      assertEquals(1_500L, decoded.music?.startOffsetMs)
      assertEquals(300L, decoded.music?.fadeInMs)
      assertEquals(600L, decoded.music?.fadeOutMs)
      assertTrue(decoded.beatSyncEnabled)
      assertEquals("golden_hour", decoded.slots[1].effectPresetId)
      assertTrue(decoded.slots[0].muted)
      // Timeline start positions must be strictly contiguous
      var expectedStart = 0L
      decoded.slots.forEachIndexed { i, s ->
        assertEquals(i, s.index)
        assertEquals(expectedStart, s.startTimeMs)
        expectedStart += s.durationMs
      }
    }
  }

  @Test
  fun legacyV1Template_autoSynthesizesValidRecipeForBackwardCompatibility() {
    val legacy =
      VideoTemplateRecord(
        templateId = "tpl_legacy_1",
        name = "Old Template",
        category = VideoTemplateCategory.MEMORIES,
        status = VideoTemplateStatus.PUBLISHED,
        previewVideoUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/templates/tpl_legacy_1_preview.mp4",
        durationMs = 7_500L,
        requiredPhotoCount = 2,
        requiredVideoCount = 1,
        slots =
          listOf(
            VideoTemplateSlot(0, TemplateSlotType.PHOTO, 2_000L, "Photo A"),
            VideoTemplateSlot(1, TemplateSlotType.VIDEO, 3_500L, "Clip B"),
            VideoTemplateSlot(2, TemplateSlotType.PHOTO, 2_000L, "Photo C"),
          ),
        effectPresetId = "vhs_memories",
        transitionStyle = EditorTransitionStyle.DIP_TO_BLACK,
        textPlaceholder = "Summer Vibes",
        musicTrackId = "m_1",
        musicTitle = "Warm Tape",
        musicStreamUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/vynoza/music/warm.mp3",
        schemaVersion = 1,
        recipe = null,
      )

    val resolved = legacy.effectiveRecipe
    assertEquals(3, resolved.slots.size)
    assertEquals(0L, resolved.slots[0].startTimeMs)
    assertEquals(2_000L, resolved.slots[1].startTimeMs)
    assertEquals(5_500L, resolved.slots[2].startTimeMs)
    assertEquals(TemplateTransitionType.DIP_TO_BLACK, resolved.slots[0].transitionOut)
    assertEquals("vhs_memories", resolved.globalEffectPresetId)
    assertEquals("Summer Vibes", resolved.textOverlays.single().placeholder)
    assertEquals("Warm Tape", resolved.music?.title)
  }

  @Test
  fun slotFiller_supportsIndividualReplace_WrongTypeRejection_AndBatchFillInOrder() {
    val recipe =
      TemplateRecipe(
        slots =
          TemplateRecipeEngine.computeTimeline(
            listOf(
              TemplateRecipeSlot(id = "a", index = 0, mediaType = TemplateSlotType.PHOTO, label = "Opening Photo", durationMs = 2_000L),
              TemplateRecipeSlot(id = "b", index = 1, mediaType = TemplateSlotType.VIDEO, label = "Action Video", durationMs = 3_000L),
              TemplateRecipeSlot(id = "c", index = 2, mediaType = TemplateSlotType.ANY, label = "Finale", durationMs = 2_500L),
            )
          ),
        textOverlays =
          listOf(
            TemplateRecipeTextOverlay(id = "txt0", placeholder = "Title", editable = true, startTimeMs = 0L, endTimeMs = 3_000L)
          ),
      )

    var state = SlotAssignmentState(recipe = recipe, textOverrides = mapOf("txt0" to "Hello VYNOZA"))

    // Reject video in photo slot
    val wrong = TemplateRecipeEngine.fillOrReplaceSlot(state, "a", buildVideo("v_bad"))
    assertTrue(wrong is SlotFillResult.Rejected)

    // Fill slot a with photo, then replace it individually
    val firstFill = TemplateRecipeEngine.fillOrReplaceSlot(state, "a", buildPhoto("p1"))
    assertTrue(firstFill is SlotFillResult.Updated)
    state = (firstFill as SlotFillResult.Updated).state
    assertEquals(1, state.filledCount)

    val replaced = TemplateRecipeEngine.fillOrReplaceSlot(state, "a", buildPhoto("p2"))
    state = (replaced as SlotFillResult.Updated).state
    assertEquals("p2", state.assignments["a"]?.id)
    assertEquals("a", state.assignments["a"]?.templateSlotId)

    // Batch fill remaining slots (even passed out of order)
    val batch = TemplateRecipeEngine.fillBatch(state, listOf(buildPhoto("p3"), buildVideo("v1")))
    state = (batch as SlotFillResult.Updated).state
    assertTrue(state.isComplete)
    assertEquals("p2", state.assignments["a"]?.id)
    assertEquals("v1", state.assignments["b"]?.id)
    assertEquals("p3", state.assignments["c"]?.id)

    val templateRecord = VideoTemplateRecord(templateId = "tpl_mix", name = "Mix Test", recipe = recipe)
    val draft = TemplateRecipeEngine.buildDraftFromRecipe(templateRecord, state).getOrThrow()
    assertEquals(3, draft.clips.size)
    assertEquals("a", draft.clips[0].templateSlotId)
    assertEquals("b", draft.clips[1].templateSlotId)
    assertEquals("c", draft.clips[2].templateSlotId)
    assertEquals("Hello VYNOZA", draft.templateRecipe?.textOverlays?.single()?.text)
    assertEquals("Hello VYNOZA", draft.textOverlay.text)

    // Local draft persistence preserves templateRecipe and templateSlotId
    val json = StudioStoreJson.encodeDrafts(listOf(draft))
    val restored = StudioStoreJson.decodeDrafts(json).single()
    assertNotNull(restored.templateRecipe)
    assertEquals(3, restored.templateRecipe?.slots?.size)
    assertEquals("b", restored.clips[1].templateSlotId)
  }

  @Test
  fun beatSyncAndMotionMath_produceConsistentAlignedTimeline() {
    val rawSlots =
      listOf(
        TemplateRecipeSlot(id = "s1", index = 0, durationMs = 1_100L, animation = TemplateMotionAnimation.KEN_BURNS_IN),
        TemplateRecipeSlot(id = "s2", index = 1, durationMs = 1_900L, animation = TemplateMotionAnimation.PAN_LEFT),
        TemplateRecipeSlot(id = "s3", index = 2, durationMs = 1_400L, animation = TemplateMotionAnimation.ZOOM_PUNCH),
      )
    val beats = TemplateRecipeEngine.generateBeatMarkersMs(bpm = 120, totalDurationMs = 6_000L) // every 500ms
    assertTrue(beats.contains(500L) && beats.contains(1_000L) && beats.contains(1_500L))

    val aligned = TemplateRecipeEngine.alignSlotsToBeats(rawSlots, beats, bpm = 120)
    assertEquals(0L, aligned[0].startTimeMs)
    assertEquals(1_000L, aligned[0].durationMs)
    assertEquals(1_000L, aligned[1].startTimeMs)
    assertEquals(2_000L, aligned[1].durationMs)
    assertEquals(3_000L, aligned[2].startTimeMs)
    assertEquals(1_500L, aligned[2].durationMs)

    val zoomStart = TemplateRecipeEngine.evaluateSlotMotion(aligned[0], 0f)
    val zoomEnd = TemplateRecipeEngine.evaluateSlotMotion(aligned[0], 1f)
    assertTrue(zoomEnd.scale > zoomStart.scale)

    val panStart = TemplateRecipeEngine.evaluateSlotMotion(aligned[1], 0f)
    val panEnd = TemplateRecipeEngine.evaluateSlotMotion(aligned[1], 1f)
    assertTrue(panEnd.translateXNorm < panStart.translateXNorm)

    val punchMid = TemplateRecipeEngine.evaluateSlotMotion(aligned[2], 0.5f)
    assertTrue(punchMid.scale > 1.05f)
  }

  @androidx.annotation.OptIn(UnstableApi::class)
  @Test
  fun studioVideoExporter_buildsMedia3CompositionWithRecipeAspectAudioAndOverlays() {
    val exporter = StudioVideoExporter()
    val recipe =
      TemplateRecipe(
        aspectRatio = TemplateAspectRatio.RATIO_4_5,
        slots =
          TemplateRecipeEngine.computeTimeline(
            listOf(
              TemplateRecipeSlot(
                id = "s0",
                index = 0,
                mediaType = TemplateSlotType.VIDEO,
                durationMs = 2_000L,
                muted = true,
                transitionOut = TemplateTransitionType.FLASH_WHITE,
                animation = TemplateMotionAnimation.KEN_BURNS_IN,
              ),
              TemplateRecipeSlot(
                id = "s1",
                index = 1,
                mediaType = TemplateSlotType.PHOTO,
                durationMs = 2_500L,
                effectPresetId = "cinematic_noir",
                transitionOut = TemplateTransitionType.SLIDE_LEFT,
              ),
            )
          ),
        textOverlays =
          listOf(
            TemplateRecipeTextOverlay(id = "ov0", text = "Step 1", startTimeMs = 0L, endTimeMs = 2_000L),
            TemplateRecipeTextOverlay(id = "ov1", text = "Step 2", startTimeMs = 2_000L, endTimeMs = 4_500L),
          ),
        music =
          TemplateRecipeMusic(
            trackId = "m_1",
            title = "Beat",
            streamUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/vynoza/music/beat.mp3",
            fadeInMs = 300L,
            fadeOutMs = 500L,
            volume = 0.8f,
          ),
      )

    val clips =
      listOf(
        buildVideo("v0", 5_000L).copy(trimEndMs = 2_000L, templateSlotId = "s0"),
        buildPhoto("p1", 2_500L).copy(templateSlotId = "s1"),
      )
    val musicSel =
      MusicTrimSelection(
        track =
          MusicTrack(
            id = "m_1",
            title = "Beat",
            artistName = "VYNOZA",
            artistHandle = "vynoza",
            artworkUrl = null,
            durationSeconds = 30,
            isStreamable = true,
            streamUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/vynoza/music/beat.mp3",
            source = MusicSource.VYNOZA_LIBRARY,
          ),
        startMs = 0L,
        durationMs = 4_500L,
      )
    val req = StudioExportRequest(clips = clips, selectedMusic = musicSel, templateRecipe = recipe)
    val plan = exporter.buildExportPlan(req) { true }.getOrThrow()
    // Slot 0 is muted in recipe, so original audio must be excluded!
    assertFalse(plan.clips[0].includeOriginalAudio)
    assertEquals(0f, plan.clips[0].originalAudioVolume, 0.001f)
    assertTrue(plan.includeBackgroundMusic)
    assertEquals(4_500L, plan.totalVideoDurationMs)

    val comp = exporter.buildMedia3Composition(req, plan, Uri.parse("file:///tmp/beat.mp3"))
    assertEquals(2, comp.sequences.size)
    assertEquals(2, comp.sequences[0].editedMediaItems.size)
  }

  @Test
  fun adminTemplateManagerViewModel_authorsAndSavesMultiSlotV2Recipe() = runTest {
    var savedRecord: VideoTemplateRecord? = null
    val fakeSource =
      object : AdminTemplateSource {
        override suspend fun listTemplates(): Result<List<VideoTemplateRecord>> = Result.success(emptyList())
        override suspend fun requestUploadSignature(templateId: String, assetKind: String): Result<TemplateUploadSignature> =
          Result.failure(UnsupportedOperationException())
        override suspend fun uploadAsset(context: Context, uri: Uri, templateId: String, assetKind: String): Result<TemplateUploadedAsset> =
          Result.failure(UnsupportedOperationException())
        override suspend fun saveTemplate(record: VideoTemplateRecord): Result<VideoTemplateRecord> {
          savedRecord = record
          return Result.success(record)
        }
        override suspend fun deleteTemplate(templateId: String): Result<Unit> = Result.success(Unit)
      }

    val vm = AdminTemplateManagerViewModel(fakeSource)
    advanceUntilIdle()
    vm.startCreateForm()
    vm.updateForm { it.copy(name = "6-Slot Travel Reel") }
    vm.addSlot(TemplateSlotType.VIDEO)
    vm.addSlot(TemplateSlotType.PHOTO)
    vm.duplicateSlot(0)
    vm.addSlot(TemplateSlotType.ANY)
    assertEquals(6, vm.uiState.value.activeForm?.recipe?.slots?.size)

    vm.moveSlot(0, 2)
    vm.addTextOverlay()
    val overlayId = vm.uiState.value.activeForm!!.recipe.textOverlays.single().id
    vm.updateTextOverlay(overlayId) { it.copy(placeholder = "Next Stop", animation = TemplateTextAnimation.SLIDE_UP) }

    // Cannot publish without preview MP4
    vm.saveForm(VideoTemplateStatus.PUBLISHED)
    advanceUntilIdle()
    assertNotNull(vm.uiState.value.errorMessage)
    assertEquals(null, savedRecord)

    // Saving draft works and persists schema v2 recipe JSON
    vm.saveForm(VideoTemplateStatus.DRAFT)
    advanceUntilIdle()
    assertNotNull(savedRecord)
    assertEquals(TEMPLATE_RECIPE_SCHEMA_VERSION, savedRecord!!.schemaVersion)
    assertEquals(6, savedRecord!!.recipe!!.slots.size)
    assertTrue(savedRecord!!.recipeJson.contains("Next Stop"))
  }

  @Test
  fun fourPhotoTemplate_verifiesSlotsOrderTimingCropAnimationsTrueOverlapAndExportComposition() {
    val bpm = 120
    val beats = TemplateRecipeEngine.generateBeatMarkersMs(bpm = bpm, totalDurationMs = 12_000L)
    val baseSlots =
      listOf(
        TemplateRecipeSlot(
          id = "p_slot_0",
          index = 0,
          mediaType = TemplateSlotType.PHOTO,
          label = "Photo 1",
          durationMs = 2_000L,
          fitMode = TemplateFitMode.CROP_FILL,
          scale = 1.05f,
          positionX = 0.0f,
          positionY = -0.04f,
          rotationDeg = 0f,
          animation = TemplateMotionAnimation.KEN_BURNS_IN,
          transitionOut = TemplateTransitionType.CROSS_FADE,
          transitionDurationMs = 500L,
        ),
        TemplateRecipeSlot(
          id = "p_slot_1",
          index = 1,
          mediaType = TemplateSlotType.PHOTO,
          label = "Photo 2",
          durationMs = 2_000L,
          fitMode = TemplateFitMode.FIT_CENTER,
          scale = 1.0f,
          positionX = 0.06f,
          positionY = 0.0f,
          rotationDeg = 2f,
          animation = TemplateMotionAnimation.PAN_LEFT,
          transitionOut = TemplateTransitionType.SLIDE_LEFT,
          transitionDurationMs = 500L,
        ),
        TemplateRecipeSlot(
          id = "p_slot_2",
          index = 2,
          mediaType = TemplateSlotType.PHOTO,
          label = "Photo 3",
          durationMs = 2_500L,
          fitMode = TemplateFitMode.CROP_FILL,
          scale = 1.0f,
          positionX = 0f,
          positionY = 0.02f,
          rotationDeg = -1.5f,
          animation = TemplateMotionAnimation.ZOOM_PUNCH,
          transitionOut = TemplateTransitionType.ZOOM_IN,
          transitionDurationMs = 500L,
        ),
        TemplateRecipeSlot(
          id = "p_slot_3",
          index = 3,
          mediaType = TemplateSlotType.PHOTO,
          label = "Photo 4",
          durationMs = 2_500L,
          fitMode = TemplateFitMode.CROP_FILL,
          scale = 1.0f,
          positionX = 0f,
          positionY = 0f,
          rotationDeg = 0f,
          animation = TemplateMotionAnimation.FLOAT_UP,
          transitionOut = TemplateTransitionType.NONE,
          transitionDurationMs = 0L,
        ),
      )

    val syncedSlots = TemplateRecipeEngine.alignSlotsToBeats(baseSlots, beats, bpm)
    assertEquals(4, syncedSlots.size)
    assertEquals(0L, syncedSlots[0].startTimeMs)
    assertEquals(2_000L, syncedSlots[1].startTimeMs)
    assertEquals(4_000L, syncedSlots[2].startTimeMs)
    assertEquals(6_500L, syncedSlots[3].startTimeMs)
    val recipe =
      TemplateRecipe(
        schemaVersion = TEMPLATE_RECIPE_SCHEMA_VERSION,
        aspectRatio = TemplateAspectRatio.RATIO_9_16,
        slots = syncedSlots,
        textOverlays =
          listOf(
            TemplateRecipeTextOverlay(
              id = "title_4p",
              placeholder = "4 Memories",
              startTimeMs = 0L,
              endTimeMs = 9_000L,
              animation = TemplateTextAnimation.POP_IN,
            )
          ),
        music =
          TemplateRecipeMusic(
            trackId = "m_4p",
            title = "Summer Beat",
            streamUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/vynoza/music/beat.mp3",
            startOffsetMs = 1_500L,
            volume = 0.85f,
            fadeInMs = 300L,
            fadeOutMs = 500L,
            bpm = bpm,
            beatMarkersMs = beats,
          ),
        beatSyncEnabled = true,
      )

    val record =
      VideoTemplateRecord(
        templateId = "tpl_four_photo_test",
        name = "Four Photo Story",
        description = "Four independent photo slots",
        category = VideoTemplateCategory.MEMORIES,
        durationMs = recipe.totalDurationMs,
        requiredPhotoCount = 4,
        requiredVideoCount = 0,
        schemaVersion = TEMPLATE_RECIPE_SCHEMA_VERSION,
        recipe = recipe,
        status = VideoTemplateStatus.PUBLISHED,
        previewVideoUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/vynoza/templates/4p.mp4",
      )

    // Assign 4 independent photos in explicit slot order
    var state = SlotAssignmentState(recipe = recipe)
    (0..3).forEach { i ->
      val res = TemplateRecipeEngine.fillOrReplaceSlot(state, "p_slot_$i", buildPhoto("ph_$i", 2_000L))
      assertTrue(res is SlotFillResult.Updated)
      state = (res as SlotFillResult.Updated).state
    }
    assertTrue(state.isComplete)
    state = state.copy(textOverrides = mapOf("title_4p" to "Our Weekend"))

    val draft = TemplateRecipeEngine.buildDraftFromRecipe(record, state).getOrThrow()
    assertEquals(4, draft.clips.size)
    assertEquals(listOf("ph_0", "ph_1", "ph_2", "ph_3"), draft.clips.map { it.id })
    assertEquals(listOf("p_slot_0", "p_slot_1", "p_slot_2", "p_slot_3"), draft.clips.map { it.templateSlotId })
    assertEquals(1_500L, draft.selectedMusic?.startMs)
    assertEquals("Our Weekend", draft.templateRecipe?.textOverlays?.single()?.text)

    // Verify independent crop/transform & motion math for every slot
    val m0Start = TemplateRecipeEngine.evaluateSlotMotion(recipe.slots[0], 0f)
    val m0End = TemplateRecipeEngine.evaluateSlotMotion(recipe.slots[0], 1f)
    assertTrue(m0End.scale > m0Start.scale)
    assertEquals(-0.04f, m0Start.translateYNorm, 0.001f)
    val m1Mid = TemplateRecipeEngine.evaluateSlotMotion(recipe.slots[1], 0.5f)
    assertEquals(2f, m1Mid.rotationDeg, 0.001f)
    assertEquals(0.06f, m1Mid.translateXNorm, 0.01f)
    val m2Mid = TemplateRecipeEngine.evaluateSlotMotion(recipe.slots[2], 0.5f)
    assertTrue(m2Mid.scale > 1.05f)

    // Verify true dual-track overlap plan
    val overlapPlan = TemplateRecipeEngine.buildOverlapTimeline(draft.clips, draft.templateRecipe!!)
    assertTrue(overlapPlan.usesDualTrackOverlap)
    assertEquals(3, overlapPlan.overlapWindows.size)
    assertEquals(9_000L, overlapPlan.totalDurationMs)
    assertEquals(TemplateTransitionType.CROSS_FADE, overlapPlan.overlapWindows[0].transitionType)
    assertEquals(TemplateTransitionType.SLIDE_LEFT, overlapPlan.overlapWindows[1].transitionType)
    assertEquals(TemplateTransitionType.ZOOM_IN, overlapPlan.overlapWindows[2].transitionType)

    // CROSS_FADE midpoint (2250ms): Track 0 opaque base, Track 1 at 50% alpha
    val cfT0 = TemplateRecipeEngine.evaluateCompositorLayerState(overlapPlan, 0, 2_250L)
    val cfT1 = TemplateRecipeEngine.evaluateCompositorLayerState(overlapPlan, 1, 2_250L)
    assertEquals(1f, cfT0.alpha, 0.01f)
    assertEquals(0.5f, cfT1.alpha, 0.01f)

    // SLIDE_LEFT midpoint (4250ms): Track 1 outgoing slides left (-1f), Track 0 incoming slides from right (+1f)
    val slT1 = TemplateRecipeEngine.evaluateCompositorLayerState(overlapPlan, 1, 4_250L)
    val slT0 = TemplateRecipeEngine.evaluateCompositorLayerState(overlapPlan, 0, 4_250L)
    assertEquals(-1f, slT1.anchorXNorm, 0.01f)
    assertEquals(1f, slT0.anchorXNorm, 0.01f)

    // ZOOM_IN midpoint (6750ms): outgoing scales up, incoming scales in from 0.74 -> 1.0 with 50% alpha
    val ziT0 = TemplateRecipeEngine.evaluateCompositorLayerState(overlapPlan, 0, 6_750L)
    val ziT1 = TemplateRecipeEngine.evaluateCompositorLayerState(overlapPlan, 1, 6_750L)
    assertTrue(ziT0.scale > 1.1f)
    assertTrue(ziT1.scale in 0.8f..0.95f)
    assertEquals(0.5f, ziT1.alpha, 0.01f)

    // Verify Media3 Composition uses 2 video tracks + 1 music track + RecipeOverlapVideoCompositorSettings
    val exporter = StudioVideoExporter()
    val req = StudioExportRequest(clips = draft.clips, selectedMusic = draft.selectedMusic, templateRecipe = draft.templateRecipe)
    val exportPlan = exporter.buildExportPlan(req) { true }.getOrThrow()
    val composition = exporter.buildMedia3Composition(req, exportPlan, Uri.parse("file:///tmp/beat.mp3"))
    assertEquals(3, composition.sequences.size)
    assertTrue(composition.videoCompositorSettings is RecipeOverlapVideoCompositorSettings)
    assertEquals(1, composition.effects.videoEffects.size)
  }

  @Test
  fun universalEngine_executesDiverseSlotCountsAndMediaMixesFromRecipeJsonOnly() {
    val configs =
      listOf(
        listOf(TemplateSlotType.PHOTO, TemplateSlotType.VIDEO),
        List(4) { TemplateSlotType.PHOTO },
        List(6) { TemplateSlotType.VIDEO },
        listOf(
          TemplateSlotType.PHOTO,
          TemplateSlotType.VIDEO,
          TemplateSlotType.ANY,
          TemplateSlotType.PHOTO,
          TemplateSlotType.VIDEO,
          TemplateSlotType.ANY,
          TemplateSlotType.PHOTO,
          TemplateSlotType.VIDEO,
        ),
      )

    configs.forEachIndexed { idx, slotTypes ->
      val recipe =
        TemplateRecipe(
          schemaVersion = TEMPLATE_RECIPE_SCHEMA_VERSION,
          aspectRatio = TemplateAspectRatio.entries[idx % TemplateAspectRatio.entries.size],
          slots =
            TemplateRecipeEngine.computeTimeline(
              slotTypes.mapIndexed { sIdx, type ->
                TemplateRecipeSlot(
                  id = "dyn_${idx}_$sIdx",
                  index = sIdx,
                  mediaType = type,
                  durationMs = 1_500L,
                  transitionOut = if (sIdx < slotTypes.lastIndex) TemplateTransitionType.CROSS_FADE else TemplateTransitionType.NONE,
                  transitionDurationMs = 300L,
                )
              }
            ),
        )
      val json = TemplateRecipeCodec.encode(recipe)
      val decoded = TemplateRecipeCodec.decode(json)
      assertNotNull(decoded)

      val record =
        VideoTemplateRecord(
          templateId = "dyn_tpl_$idx",
          name = "Dynamic ${slotTypes.size}-Slot",
          category = VideoTemplateCategory.TRENDING,
          durationMs = decoded!!.totalDurationMs,
          schemaVersion = TEMPLATE_RECIPE_SCHEMA_VERSION,
          recipe = decoded,
        )

      var state = SlotAssignmentState(recipe = TemplateRecipeEngine.resolveEffectiveRecipe(record))
      val media =
        slotTypes.mapIndexed { mIdx, type ->
          if (type == TemplateSlotType.VIDEO) buildVideo("v_${idx}_$mIdx", 4_000L)
          else buildPhoto("p_${idx}_$mIdx", 1_500L)
        }
      val batchResult = TemplateRecipeEngine.fillBatch(state, media)
      assertTrue(batchResult is SlotFillResult.Updated)
      state = (batchResult as SlotFillResult.Updated).state
      assertTrue(state.isComplete)

      val draft = TemplateRecipeEngine.buildDraftFromRecipe(record, state).getOrThrow()
      assertEquals(slotTypes.size, draft.clips.size)
      val overlapPlan = TemplateRecipeEngine.buildOverlapTimeline(draft.clips, draft.templateRecipe!!)
      assertTrue(overlapPlan.usesDualTrackOverlap)
    }
  }

  @Test
  fun videoEditor_preservesAndSyncsTemplateRecipeWithFullSequencePreviewToggle() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val recipe =
      TemplateRecipe(
        schemaVersion = TEMPLATE_RECIPE_SCHEMA_VERSION,
        slots =
          TemplateRecipeEngine.computeTimeline(
            listOf(
              TemplateRecipeSlot(id = "e0", index = 0, mediaType = TemplateSlotType.PHOTO, label = "First", durationMs = 2_000L, animation = TemplateMotionAnimation.KEN_BURNS_IN, transitionOut = TemplateTransitionType.CROSS_FADE),
              TemplateRecipeSlot(id = "e1", index = 1, mediaType = TemplateSlotType.PHOTO, label = "Second", durationMs = 2_000L, animation = TemplateMotionAnimation.PAN_RIGHT, transitionOut = TemplateTransitionType.NONE),
            )
          ),
        textOverlays =
          listOf(
            TemplateRecipeTextOverlay(id = "ov_e", placeholder = "Hello", editable = true, startTimeMs = 0L, endTimeMs = 4_000L)
          ),
      )
    val record =
      VideoTemplateRecord(
        templateId = "tpl_ed_sync",
        name = "Sync Test",
        category = VideoTemplateCategory.MEMORIES,
        durationMs = 4_000L,
        schemaVersion = TEMPLATE_RECIPE_SCHEMA_VERSION,
        recipe = recipe,
      )
    val state =
      SlotAssignmentState(
        recipe = recipe,
        assignments =
          mapOf(
            "e0" to buildPhoto("ep0", 2_000L),
            "e1" to buildPhoto("ep1", 2_000L),
          ),
      )
    val draft = TemplateRecipeEngine.buildDraftFromRecipe(record, state).getOrThrow()
    val vm =
      VideoEditorViewModel(
        localStore = StudioStoreProvider.get(context, "test_universal_editor"),
        videoExporter = StudioVideoExporter(),
        initialDraft = draft,
      )

    // Defaults to full template sequence preview
    assertTrue(vm.uiState.value.isPreviewingTemplateSequence)
    assertNotNull(vm.uiState.value.templateRecipe)

    // Toggle to Clip Edit and back without losing recipe or slot settings
    vm.setPreviewingTemplateSequence(false)
    assertFalse(vm.uiState.value.isPreviewingTemplateSequence)
    assertEquals(2, vm.uiState.value.templateRecipe?.slots?.size)
    vm.setPreviewingTemplateSequence(true)
    assertTrue(vm.uiState.value.isPreviewingTemplateSequence)

    // Edit duration, order, effect, and text — recipe stays in sync!
    vm.updateClipTrim("ep0", 0L, 3_000L)
    assertEquals(3_000L, vm.uiState.value.templateRecipe?.slots?.first { it.id == "e0" }?.durationMs)

    vm.moveClipRight(0)
    assertEquals(listOf("e1", "e0"), vm.uiState.value.templateRecipe?.slots?.map { it.id })
    assertEquals(TemplateMotionAnimation.KEN_BURNS_IN, vm.uiState.value.templateRecipe?.slots?.first { it.id == "e0" }?.animation)

    vm.selectEffectPreset("golden_hour")
    assertEquals("golden_hour", vm.uiState.value.templateRecipe?.globalEffectPresetId)

    vm.updateTextOverlayText("Updated Title")
    assertEquals("Updated Title", vm.uiState.value.templateRecipe?.textOverlays?.single()?.text)
  }
}
