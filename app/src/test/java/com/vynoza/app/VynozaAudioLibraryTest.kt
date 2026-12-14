package com.vynoza.app

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.auth.FirebaseUser
import com.vynoza.app.core.model.FollowEdge
import com.vynoza.app.core.model.FollowerEdge
import com.vynoza.app.core.model.UserPublicProfile
import com.vynoza.app.core.model.VideoComment
import com.vynoza.app.core.model.VideoPost
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicDiscoverySection
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.MusicTrimSelection
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.music.AudioPreviewPlaybackState
import com.vynoza.app.data.music.AudioWaveformExtractor
import com.vynoza.app.data.music.AudiusLicenseEvaluator
import com.vynoza.app.data.music.AudiusMusicRepository
import com.vynoza.app.data.music.CompositeMusicRepository
import com.vynoza.app.data.music.LibraryTrackSaveInput
import com.vynoza.app.data.music.MusicAdminStatus
import com.vynoza.app.data.music.MusicEmbedEligibility
import com.vynoza.app.data.music.MusicRepository
import com.vynoza.app.data.music.PickedAudioMetadata
import com.vynoza.app.data.music.StudioAudioPreviewController
import com.vynoza.app.data.music.VynozaLibraryTrack
import com.vynoza.app.data.music.VynozaMusicRepository
import com.vynoza.app.data.music.VynozaMusicSource
import com.vynoza.app.data.music.WaveformSampleResult
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.data.studio.DataStoreCreateStudioStore
import com.vynoza.app.data.studio.StudioVideoExporter
import com.vynoza.app.ui.music.AdminMusicManagerScreen
import com.vynoza.app.ui.music.AdminMusicManagerViewModel
import com.vynoza.app.ui.music.AdminUploadItemStatus
import com.vynoza.app.ui.profile.ProfileViewModel
import com.vynoza.app.ui.settings.SettingsScreen
import com.vynoza.app.ui.settings.SettingsViewModel
import com.vynoza.app.ui.studio.MusicStudioScreen
import com.vynoza.app.ui.studio.MusicStudioViewModel
import com.vynoza.app.push.SessionSyncStatus
import com.vynoza.app.push.VynozaPushSyncSource
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VynozaAudioLibraryTest {

  @get:Rule val composeTestRule = createComposeRule()

  private fun sampleVynozaTrack(
    id: String = "vyz_sunset_1",
    title: String = "Sunset Skyline",
    genre: String = "Electronic",
    durationSeconds: Int = 92,
    sha256: String = "a".repeat(64),
    published: Boolean = true,
  ) = VynozaLibraryTrack(
    id = id,
    title = title,
    artistName = "VYNOZA Sound",
    genre = genre,
    mood = "Uplifting",
    durationSeconds = durationSeconds,
    fileSizeBytes = 2_400_000L,
    mimeType = "audio/mpeg",
    sha256 = sha256,
    streamUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/$id.mp3",
    cloudinaryPublicId = "vynoza/music/$id",
    published = published,
    playCount = 12L,
    uploadedByUid = "owner_uid_1",
    createdAtMs = 1_700_000_000_000L,
    updatedAtMs = 1_700_000_000_000L,
  )

  private fun sampleAudiusMusicTrack(
    id: String = "aud_track_1",
    title: String = "Midnight Drive",
    genre: String = "Hip-Hop/Rap",
  ) = MusicTrack(
    id = id,
    title = title,
    artistName = "Audius Beat",
    artistHandle = "audiusbeat",
    artworkUrl = null,
    durationSeconds = 75,
    genre = genre,
    mood = "Smooth",
    license = "Creative Commons BY",
    isStreamable = true,
    streamUrl = "https://api.audius.co/v1/tracks/$id/stream?app_name=VYNOZA",
    playCount = 5_000L,
    source = MusicSource.AUDIUS,
  )

  private fun createIsolatedStore(context: Context): Pair<DataStoreCreateStudioStore, CoroutineScope> {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val uniqueFile = File(context.filesDir, "vynoza_lib_test_${UUID.randomUUID()}.preferences_pb")
    val dataStore: DataStore<Preferences> =
      PreferenceDataStoreFactory.create(
        scope = scope,
        produceFile = { uniqueFile },
      )
    return DataStoreCreateStudioStore(dataStore, context.filesDir) to scope
  }

  private fun waitUntilCondition(
    timeoutMs: Long = 5_000L,
    failureMessage: () -> String,
    predicate: () -> Boolean,
  ) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      composeTestRule.waitForIdle()
      if (predicate()) return
      Thread.sleep(15L)
    }
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    composeTestRule.waitForIdle()
    assertTrue(failureMessage(), predicate())
  }

  @Test
  fun `composite music repository routes VYNOZA tab, merges unified search with Audius, and survives partial failures`() =
    runBlocking {
      val vyzTrack = sampleVynozaTrack(id = "vyz_neon", title = "Neon Breeze", genre = "Electronic").toMusicTrack()
      val audTrack = sampleAudiusMusicTrack(id = "aud_neon", title = "Neon Streets", genre = "Electronic")
      var failAudiusSearch = false

      val fakeAudiusRepo =
        object : MusicRepository {
          override suspend fun getTrendingTracks(genre: String?, timeWindow: String, limit: Int): Result<List<MusicTrack>> =
            Result.success(listOf(audTrack))

          override suspend fun getRecommendedTracks(preferredGenres: List<String>, limit: Int): Result<List<MusicTrack>> =
            Result.success(listOf(audTrack))

          override suspend fun searchTracks(query: String, limit: Int): Result<List<MusicTrack>> =
            if (failAudiusSearch) Result.failure(IOException("Audius offline")) else Result.success(listOf(audTrack))

          override suspend fun verifyTrackStreamable(trackId: String): Result<MusicTrack> =
            Result.success(audTrack.copy(id = trackId))
        }

      val fakeVynozaRepo =
        object : VynozaMusicSource {
          override suspend fun getLibraryTracks(genre: String?, limit: Int, forceRefresh: Boolean): Result<List<MusicTrack>> =
            Result.success(
              if (genre == null || vyzTrack.genre.equals(genre, ignoreCase = true)) listOf(vyzTrack) else emptyList()
            )

          override suspend fun searchTracks(query: String, limit: Int): Result<List<MusicTrack>> =
            Result.success(listOf(vyzTrack).filter { it.title.contains(query, ignoreCase = true) })

          override suspend fun verifyTrackStreamable(trackId: String): Result<MusicTrack> =
            Result.success(vyzTrack.copy(id = trackId))

          override fun isCachedVynozaTrack(trackId: String): Boolean = trackId == vyzTrack.id

          override fun invalidateCache() = Unit
        }

      val composite = CompositeMusicRepository(fakeAudiusRepo, fakeVynozaRepo)

      val libraryTracks = composite.getVynozaLibraryTracks().getOrThrow()
      assertEquals(listOf(vyzTrack), libraryTracks)

      val combinedSearch = composite.searchTracks("Neon").getOrThrow()
      assertEquals(listOf("vyz_neon", "aud_neon"), combinedSearch.map { it.id })

      failAudiusSearch = true
      val fallbackSearch = composite.searchTracks("Neon").getOrThrow()
      assertEquals(listOf("vyz_neon"), fallbackSearch.map { it.id })

      val verifiedVyz = composite.verifyTrackStreamable("vyz_neon").getOrThrow()
      assertEquals(MusicSource.VYNOZA_LIBRARY, verifiedVyz.source)

      val verifiedAud = composite.verifyTrackStreamable("aud_neon").getOrThrow()
      assertEquals(MusicSource.AUDIUS, verifiedAud.source)

      // Ranking puts exact title match before genre/mood match
      val ranked =
        VynozaMusicRepository.filterAndRankTracks(
          listOf(
            sampleVynozaTrack(id = "vyz_2", title = "Chill Vibe", genre = "Neon"),
            sampleVynozaTrack(id = "vyz_1", title = "Neon", genre = "Pop"),
          ),
          "neon",
        )
      assertEquals(listOf("vyz_1", "vyz_2"), ranked.map { it.id })
    }

  @Test
  fun `license evaluator, local persistence roundtrip, exporter audio extensions, and Audius host guard work for VYNOZA tracks`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val (store, scope) = createIsolatedStore(context)
      try {
        val vyzTrack = sampleVynozaTrack().toMusicTrack()
        val license = AudiusLicenseEvaluator.evaluate(vyzTrack)
        assertEquals(MusicEmbedEligibility.ELIGIBLE, license.eligibility)
        assertTrue(license.canEmbed)
        assertEquals("VYNOZA • Mix OK", license.badgeLabel)

        store.toggleFavorite(vyzTrack).getOrThrow()
        store.recordRecentlyPlayed(vyzTrack).getOrThrow()
        val draft =
          CreateStudioDraft(
            id = "draft_vyz",
            title = "VYNOZA Draft",
            selectedMusic = MusicTrimSelection(track = vyzTrack, startMs = 5_000L, durationMs = 15_000L),
          )
        store.saveDraft(draft).getOrThrow()

        val savedFav = store.observeFavorites().first().single()
        val savedRecent = store.observeRecentlyPlayed().first().single()
        val savedDraft = store.getDraft("draft_vyz")
        assertEquals(MusicSource.VYNOZA_LIBRARY, savedFav.source)
        assertEquals(MusicSource.VYNOZA_LIBRARY, savedRecent.source)
        assertEquals(MusicSource.VYNOZA_LIBRARY, savedDraft?.selectedMusic?.track?.source)

        assertEquals("m4a", StudioVideoExporter.resolveTransientAudioExtension("https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/a.m4a"))
        assertEquals("ogg", StudioVideoExporter.resolveTransientAudioExtension("https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/a.ogg"))
        assertEquals("wav", StudioVideoExporter.resolveTransientAudioExtension("https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/a.wav"))
        assertEquals("mp3", StudioVideoExporter.resolveTransientAudioExtension("https://api.audius.co/v1/tracks/1/stream"))

        assertTrue(AudiusMusicRepository.isAudiusHost("https://api.audius.co/v1/tracks/123/stream"))
        assertFalse(AudiusMusicRepository.isAudiusHost("https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/a.mp3"))
      } finally {
        scope.cancel()
      }
    }

  @Test
  fun `AdminMusicManagerViewModel enforces owner check, deduplicates SHA-256 and similar title, retries failures, edits, and deletes`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val existing = sampleVynozaTrack(id = "vyz_existing", title = "Existing Echo", durationSeconds = 60, sha256 = "1".repeat(64))
    val fakeRepo = FakeAdminMusicRepository(initialStatus = MusicAdminStatus(isOwner = true, uid = "owner_uid_1", ownerConfigured = true, cloudinaryConfigured = true))
    fakeRepo.catalog.add(existing)
    fakeRepo.pickedByUri["content://audio/new_one.mp3"] =
      PickedAudioMetadata(
        uriString = "content://audio/new_one.mp3",
        displayName = "new_one.mp3",
        fileSizeBytes = 1_200_000L,
        mimeType = "audio/mpeg",
        durationSeconds = 90,
        title = "New Horizon",
        artistName = "VYNOZA Sound",
        genre = "Electronic",
        sha256 = "2".repeat(64),
      )
    fakeRepo.pickedByUri["content://audio/exact_dup.mp3"] =
      PickedAudioMetadata(
        uriString = "content://audio/exact_dup.mp3",
        displayName = "exact_dup.mp3",
        fileSizeBytes = 1_200_000L,
        mimeType = "audio/mpeg",
        durationSeconds = 60,
        title = "Copied Name",
        artistName = "VYNOZA Sound",
        genre = "Electronic",
        sha256 = "1".repeat(64),
      )
    fakeRepo.pickedByUri["content://audio/similar_dup.mp3"] =
      PickedAudioMetadata(
        uriString = "content://audio/similar_dup.mp3",
        displayName = "similar_dup.mp3",
        fileSizeBytes = 1_300_000L,
        mimeType = "audio/mpeg",
        durationSeconds = 61,
        title = "Existing Echo!",
        artistName = "VYNOZA Sound",
        genre = "Electronic",
        sha256 = "3".repeat(64),
      )

    // First upload attempt fails transiently so retry flow is exercised
    fakeRepo.failNextUploadForUri = "content://audio/new_one.mp3"

    val vm = AdminMusicManagerViewModel(fakeRepo, FakePreviewController())
    waitUntilCondition(failureMessage = { "Expected catalog loaded: ${vm.uiState.value}" }) {
      !vm.uiState.value.isVerifyingOwner && vm.uiState.value.catalogTracks.size == 1
    }

    vm.enqueuePickedUris(
      context,
      listOf(
        Uri.parse("content://audio/new_one.mp3"),
        Uri.parse("content://audio/exact_dup.mp3"),
        Uri.parse("content://audio/similar_dup.mp3"),
      ),
    )

    waitUntilCondition(failureMessage = { "Expected queue processing to settle: ${vm.uiState.value.uploadQueue}" }) {
      val q = vm.uiState.value.uploadQueue
      !vm.uiState.value.isInspectingSelection &&
        !vm.uiState.value.isProcessingQueue &&
        q.size == 3 &&
        q.any { it.status == AdminUploadItemStatus.FAILED }
    }

    val queueAfterFirst = vm.uiState.value.uploadQueue
    val failedItem = queueAfterFirst.first { it.uriString == "content://audio/new_one.mp3" }
    val exactDupItem = queueAfterFirst.first { it.uriString == "content://audio/exact_dup.mp3" }
    val similarDupItem = queueAfterFirst.first { it.uriString == "content://audio/similar_dup.mp3" }
    assertEquals(AdminUploadItemStatus.FAILED, failedItem.status)
    assertEquals(AdminUploadItemStatus.DUPLICATE_SKIPPED, exactDupItem.status)
    assertTrue(exactDupItem.isExactHashDuplicate)
    assertEquals(AdminUploadItemStatus.DUPLICATE_SKIPPED, similarDupItem.status)
    assertFalse(similarDupItem.isExactHashDuplicate)

    // Retry all failed succeeds cleanly
    vm.retryAllFailed(context)
    waitUntilCondition(failureMessage = { "Expected retried track to complete & enter catalog" }) {
      val state = vm.uiState.value
      !state.isProcessingQueue &&
        state.uploadQueue.first { it.queueId == failedItem.queueId }.status == AdminUploadItemStatus.DONE &&
        state.catalogTracks.any { it.title == "New Horizon" }
    }

    // Override fuzzy duplicate and upload
    vm.overrideDuplicateAndQueue(context, similarDupItem.queueId)
    waitUntilCondition(failureMessage = { "Expected overridden similar duplicate to upload" }) {
      val state = vm.uiState.value
      !state.isProcessingQueue &&
        state.uploadQueue.first { it.queueId == similarDupItem.queueId }.status == AdminUploadItemStatus.DONE
    }

    // Edit metadata & delete track
    val addedTrack = vm.uiState.value.catalogTracks.first { it.title == "New Horizon" }
    vm.saveCatalogTrackMetadata(
      track = addedTrack,
      title = "New Horizon (Edit)",
      artistName = "VYNOZA Pro",
      genre = "Pop",
      mood = "Bright",
      published = false,
    )
    waitUntilCondition(failureMessage = { "Expected track edit persisted" }) {
      vm.uiState.value.catalogTracks.any { it.id == addedTrack.id && it.title == "New Horizon (Edit)" && !it.published }
    }

    val editedTrack = vm.uiState.value.catalogTracks.first { it.id == addedTrack.id }
    vm.deleteCatalogTrack(editedTrack)
    waitUntilCondition(failureMessage = { "Expected track deleted" }) {
      vm.uiState.value.catalogTracks.none { it.id == addedTrack.id }
    }
  }

  @Test
  fun `SettingsScreen hides Music Library Manager for regular users and shows it for verified Worker owner`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val (store, scope) = createIsolatedStore(context)
    try {
      val profileVm = ProfileViewModel(FakeProfileBackend(), FakeProfileBackend(), "user_1")
      val authService = FakeAuth()

      val nonOwnerRepo =
        FakeAdminMusicRepository(
          initialStatus = MusicAdminStatus(isOwner = false, uid = "regular_user", ownerConfigured = true, cloudinaryConfigured = true),
        )
      val nonOwnerSettingsVm =
        SettingsViewModel(
          preferencesSource = InMemoryVynozaPreferences(),
          studioStore = store,
          authService = authService,
          currentUserId = "regular_user",
          adminMusicRepository = nonOwnerRepo,
        )

      val ownerRepo =
        FakeAdminMusicRepository(
          initialStatus = MusicAdminStatus(isOwner = true, uid = "owner_uid_1", ownerConfigured = true, cloudinaryConfigured = true),
        )
      val ownerSettingsVm =
        SettingsViewModel(
          preferencesSource = InMemoryVynozaPreferences(),
          studioStore = store,
          authService = authService,
          currentUserId = "owner_uid_1",
          adminMusicRepository = ownerRepo,
        )

      val activeVmState = androidx.compose.runtime.mutableStateOf(nonOwnerSettingsVm)
      var openedManagerCount = 0
      composeTestRule.setContent {
        VynozaTheme {
          SettingsScreen(
            profileViewModel = profileVm,
            settingsViewModel = activeVmState.value,
            accountEmail = "user@vynoza.app",
            onBack = {},
            onOpenNotifications = {},
            onSignOut = {},
            onOpenMusicManager = { openedManagerCount++ },
          )
        }
      }
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_system_notifications"))
      assertEquals(0, composeTestRule.onAllNodesWithTag("settings_item_music_manager").fetchSemanticsNodes().size)

      // Switch to verified owner ViewModel and confirm the Music Library Manager row appears
      activeVmState.value = ownerSettingsVm
      waitUntilCondition(failureMessage = { "Expected isLibraryAdmin to become true for owner" }) {
        ownerSettingsVm.isLibraryAdmin.value
      }

      composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_item_music_manager"))
      composeTestRule.onNodeWithTag("settings_item_music_manager").assertIsDisplayed().performClick()
      assertEquals(1, openedManagerCount)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `MusicStudioScreen shows VYNOZA library tab, source badge, and waveform trimmer`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val (store, scope) = createIsolatedStore(context)
    try {
      val vyzTrack = sampleVynozaTrack(id = "vyz_golden", title = "Golden Hour Beat", genre = "Electronic").toMusicTrack()
      val audTrack = sampleAudiusMusicTrack(id = "aud_city", title = "City Lights", genre = "Hip-Hop/Rap")

      val compositeRepo =
        CompositeMusicRepository(
          audiusRepository =
            object : MusicRepository {
              override suspend fun getTrendingTracks(genre: String?, timeWindow: String, limit: Int) =
                Result.success(listOf(audTrack))

              override suspend fun getRecommendedTracks(preferredGenres: List<String>, limit: Int) =
                Result.success(listOf(audTrack))

              override suspend fun searchTracks(query: String, limit: Int) =
                Result.success(listOf(audTrack))

              override suspend fun verifyTrackStreamable(trackId: String) =
                Result.success(audTrack)
            },
          vynozaRepository =
            object : VynozaMusicSource {
              override suspend fun getLibraryTracks(genre: String?, limit: Int, forceRefresh: Boolean) =
                Result.success(listOf(vyzTrack))

              override suspend fun searchTracks(query: String, limit: Int) =
                Result.success(listOf(vyzTrack))

              override suspend fun verifyTrackStreamable(trackId: String) =
                Result.success(vyzTrack)

              override fun isCachedVynozaTrack(trackId: String) = trackId == vyzTrack.id
              override fun invalidateCache() = Unit
            },
        )

      val vm =
        MusicStudioViewModel(
          musicRepository = compositeRepo,
          localStore = store,
          previewController = FakePreviewController(),
          waveformExtractor =
            object : AudioWaveformExtractor {
              override suspend fun sampleWaveform(track: MusicTrack, barCount: Int) =
                WaveformSampleResult(amplitudes = List(barCount) { 0.5f }, isDecodedFromAudio = true)
            },
        )

      var selected: MusicTrimSelection? = null
      composeTestRule.setContent {
        VynozaTheme {
          MusicStudioScreen(
            viewModel = vm,
            onBack = {},
            onSoundSelected = { selected = it },
          )
        }
      }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithText("VYNOZA + Audius").assertIsDisplayed()
      composeTestRule.onNodeWithTag("music_tab_vynoza").assertIsDisplayed().performClick()
      waitUntilCondition(failureMessage = { "Expected VYNOZA track card displayed" }) {
        composeTestRule.onAllNodesWithTag("music_track_card_vyz_golden").fetchSemanticsNodes().isNotEmpty()
      }

      composeTestRule.onNodeWithTag("music_track_card_vyz_golden").assertIsDisplayed()
      composeTestRule.onNodeWithTag("music_source_vynoza_vyz_golden", useUnmergedTree = true).assertIsDisplayed()
      composeTestRule.onNodeWithTag("music_select_button_vyz_golden").performClick()
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithTag("music_trimmer_sheet").assertIsDisplayed()
      composeTestRule.onNodeWithTag("music_confirm_trim_button").performScrollTo().performClick()
      waitUntilCondition(failureMessage = { "Expected confirmed VYNOZA MusicTrimSelection" }) {
        selected != null
      }
      assertEquals(MusicSource.VYNOZA_LIBRARY, selected?.track?.source)
      assertEquals("vyz_golden", selected?.track?.id)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `AdminMusicManagerScreen renders upload action and catalog edit delete controls`() {
    val adminRepo =
      FakeAdminMusicRepository(
        initialStatus = MusicAdminStatus(isOwner = true, uid = "owner_uid_1", ownerConfigured = true, cloudinaryConfigured = true),
      ).apply { catalog.add(sampleVynozaTrack(id = "vyz_cat_1", title = "Catalog Anthem")) }
    val adminVm = AdminMusicManagerViewModel(adminRepo, FakePreviewController())

    composeTestRule.setContent {
      VynozaTheme {
        AdminMusicManagerScreen(viewModel = adminVm, onBack = {})
      }
    }
    waitUntilCondition(failureMessage = { "Expected AdminMusicManagerScreen catalog item displayed" }) {
      composeTestRule.onAllNodesWithTag("admin_music_catalog_item_vyz_cat_1").fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithTag("admin_music_pick_files_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_music_catalog_item_vyz_cat_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_music_edit_track_vyz_cat_1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("admin_music_delete_track_vyz_cat_1").assertIsDisplayed()
  }

  @Test
  fun `signed music upload request enforces overwrite=false, allowed_formats, and preserves video and avatar presets`() {
    assertEquals("vynoza_videos", CloudinaryMediaStorageService.CLOUDINARY_UPLOAD_PRESET)
    assertEquals("vynoza/videos", CloudinaryMediaStorageService.CLOUDINARY_UPLOAD_FOLDER)
    assertEquals("vynoza_avatars", CloudinaryMediaStorageService.CLOUDINARY_AVATAR_PRESET)
    assertEquals("vynoza/avatars", CloudinaryMediaStorageService.CLOUDINARY_AVATAR_FOLDER)
    assertEquals("vynoza/music", CloudinaryMediaStorageService.CLOUDINARY_MUSIC_FOLDER)

    val service = CloudinaryMediaStorageService()
    val request =
      service.buildSignedMusicUploadRequest(
        fileName = "beat.mp3",
        fileBody = ByteArray(16).toRequestBody(null),
        apiKey = "test_key",
        timestamp = "1700060000",
        signature = "abcdef123456",
        folder = "vynoza/music",
        publicId = "vyz_0123456789abcdef01234567",
        overwrite = "false",
        allowedFormats = "aac,flac,m4a,mp3,ogg,opus,wav",
      )

    val multipart = request.body as okhttp3.MultipartBody
    val partNames = multipart.parts.mapNotNull { it.headers?.get("Content-Disposition") }
    assertTrue(partNames.any { it.contains("name=\"overwrite\"") })
    assertTrue(partNames.any { it.contains("name=\"allowed_formats\"") })
    assertTrue(partNames.any { it.contains("name=\"public_id\"") })
    assertTrue(partNames.any { it.contains("name=\"folder\"") })
    assertFalse(partNames.any { it.contains("upload_preset") })

    val wireBuffer = okio.Buffer()
    multipart.writeTo(wireBuffer)
    val wireText = wireBuffer.readUtf8()
    assertTrue(wireText.contains("false"))
    assertTrue(wireText.contains("aac,flac,m4a,mp3,ogg,opus,wav"))
    assertTrue(wireText.contains("vynoza/music"))
    assertTrue(wireText.contains("vyz_0123456789abcdef01234567"))
  }

  @Test
  fun `AdminMusicManagerViewModel awaits catalog load before dedup, uses deterministic trackId, caches upload across save retry, and cleans orphans safely`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val existingHash = "11".repeat(32)
    val newHash = "22".repeat(32)
    val orphanHash = "33".repeat(32)
    val existing = sampleVynozaTrack(id = "vyz_${existingHash.take(24)}", title = "Catalog Loaded Track", durationSeconds = 70, sha256 = existingHash)

    val fakeRepo =
      FakeAdminMusicRepository(
        initialStatus = MusicAdminStatus(isOwner = true, uid = "owner_uid_1", ownerConfigured = true, cloudinaryConfigured = true),
      ).apply {
        catalog.add(existing)
        catalogGate = CompletableDeferred()
        pickedByUri["content://audio/dup_during_load.mp3"] =
          PickedAudioMetadata(
            uriString = "content://audio/dup_during_load.mp3",
            displayName = "dup_during_load.mp3",
            fileSizeBytes = 1_100_000L,
            mimeType = "audio/mpeg",
            durationSeconds = 70,
            title = "Different Title",
            artistName = "VYNOZA Sound",
            genre = "Electronic",
            sha256 = existingHash,
          )
        pickedByUri["content://audio/save_fail_once.mp3"] =
          PickedAudioMetadata(
            uriString = "content://audio/save_fail_once.mp3",
            displayName = "save_fail_once.mp3",
            fileSizeBytes = 1_200_000L,
            mimeType = "audio/mpeg",
            durationSeconds = 85,
            title = "Retry Reuse Beat",
            artistName = "VYNOZA Sound",
            genre = "Pop",
            sha256 = newHash,
          )
        pickedByUri["content://audio/orphan_recovery.mp3"] =
          PickedAudioMetadata(
            uriString = "content://audio/orphan_recovery.mp3",
            displayName = "orphan_recovery.mp3",
            fileSizeBytes = 1_400_000L,
            mimeType = "audio/mpeg",
            durationSeconds = 95,
            title = "Orphan Beat",
            artistName = "VYNOZA Sound",
            genre = "Hip-Hop/Rap",
            sha256 = orphanHash,
          )
        pickedByUri["content://audio/worker_conflict.mp3"] =
          PickedAudioMetadata(
            uriString = "content://audio/worker_conflict.mp3",
            displayName = "worker_conflict.mp3",
            fileSizeBytes = 1_400_000L,
            mimeType = "audio/mpeg",
            durationSeconds = 99,
            title = "Worker Conflict Beat",
            artistName = "VYNOZA Sound",
            genre = "Electronic",
            sha256 = "44".repeat(32),
          )
      }

    // 1. Pick immediately BEFORE catalog finishes loading (catalogGate held open):
    // ViewModel must wait for catalog load and flag exact SHA-256 duplicate instead of letting it queue!
    val vm = AdminMusicManagerViewModel(fakeRepo, FakePreviewController())
    vm.enqueuePickedUris(context, listOf(Uri.parse("content://audio/dup_during_load.mp3")))
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    assertTrue(vm.uiState.value.uploadQueue.isEmpty())

    fakeRepo.catalogGate?.complete(Unit)
    waitUntilCondition(failureMessage = { "Expected duplicate caught after awaiting catalog load: ${vm.uiState.value.uploadQueue}" }) {
      val q = vm.uiState.value.uploadQueue
      !vm.uiState.value.isInspectingSelection && q.size == 1 && q[0].status == AdminUploadItemStatus.DUPLICATE_SKIPPED
    }
    assertTrue(vm.uiState.value.uploadQueue.single().isExactHashDuplicate)
    assertEquals("vyz_${existingHash.take(24)}", vm.uiState.value.uploadQueue.single().trackId)

    // 2. Deterministic trackId & save-failure retry reuses uploaded Cloudinary asset without re-uploading
    fakeRepo.catalogGate = null
    fakeRepo.failNextSaveForTrackId = "vyz_${newHash.take(24)}"
    vm.enqueuePickedUris(context, listOf(Uri.parse("content://audio/save_fail_once.mp3")))
    waitUntilCondition(failureMessage = { "Expected save failure state: ${vm.uiState.value.uploadQueue}" }) {
      val item = vm.uiState.value.uploadQueue.firstOrNull { it.uriString == "content://audio/save_fail_once.mp3" }
      !vm.uiState.value.isProcessingQueue && item?.status == AdminUploadItemStatus.FAILED
    }
    val saveFailedItem = vm.uiState.value.uploadQueue.first { it.uriString == "content://audio/save_fail_once.mp3" }
    assertEquals("vyz_${newHash.take(24)}", saveFailedItem.trackId)
    assertEquals(1, fakeRepo.uploadCallsByTrackId[saveFailedItem.trackId] ?: 0)
    assertNotNull(saveFailedItem.uploadedStreamUrl)
    assertNotNull(saveFailedItem.uploadedCloudinaryPublicId)

    vm.retryQueueItem(context, saveFailedItem.queueId)
    waitUntilCondition(failureMessage = { "Expected retried save to complete without re-uploading" }) {
      val item = vm.uiState.value.uploadQueue.firstOrNull { it.queueId == saveFailedItem.queueId }
      !vm.uiState.value.isProcessingQueue && item?.status == AdminUploadItemStatus.DONE
    }
    assertEquals(1, fakeRepo.uploadCallsByTrackId[saveFailedItem.trackId] ?: 0)
    assertTrue(vm.uiState.value.catalogTracks.any { it.id == "vyz_${newHash.take(24)}" })

    // 3. Orphaned Cloudinary upload ("Cloudinary upload failed... already exists" while not in Firestore) cleans up safely & retries once
    val orphanTrackId = "vyz_${orphanHash.take(24)}"
    fakeRepo.failNextUploadForUri = "content://audio/orphan_recovery.mp3"
    fakeRepo.failNextUploadMessage = "Cloudinary upload failed (400): Public ID vynoza/music/$orphanTrackId already exists"
    vm.enqueuePickedUris(context, listOf(Uri.parse("content://audio/orphan_recovery.mp3")))
    waitUntilCondition(failureMessage = { "Expected orphan cleanup + retry upload to succeed: ${vm.uiState.value.uploadQueue}" }) {
      val item = vm.uiState.value.uploadQueue.firstOrNull { it.uriString == "content://audio/orphan_recovery.mp3" }
      !vm.uiState.value.isProcessingQueue && item?.status == AdminUploadItemStatus.DONE
    }
    assertEquals(listOf(orphanTrackId), fakeRepo.deletedTrackIds)
    assertEquals(2, fakeRepo.uploadCallsByTrackId[orphanTrackId] ?: 0)
    assertTrue(vm.uiState.value.catalogTracks.any { it.id == orphanTrackId })

    // 4. Non-Cloudinary signature error containing "already exists" must NOT invoke deleteTrack
    fakeRepo.failNextUploadForUri = "content://audio/worker_conflict.mp3"
    fakeRepo.failNextUploadMessage = "Track asset already exists in the library and cannot be overwritten."
    vm.enqueuePickedUris(context, listOf(Uri.parse("content://audio/worker_conflict.mp3")))
    waitUntilCondition(failureMessage = { "Expected worker conflict to fail without deleting" }) {
      val item = vm.uiState.value.uploadQueue.firstOrNull { it.uriString == "content://audio/worker_conflict.mp3" }
      !vm.uiState.value.isProcessingQueue && item?.status == AdminUploadItemStatus.FAILED
    }
    assertEquals(listOf(orphanTrackId), fakeRepo.deletedTrackIds)
  }

  @Test
  fun `SettingsViewModel refreshes library admin status once push session sync finishes`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val (store, scope) = createIsolatedStore(context)
    try {
      val authService = FakeAuth()
      val sessionStatusFlow =
        MutableStateFlow(
          SessionSyncStatus(userId = "owner_uid_1", isSyncing = true, isSynced = false, revision = 0)
        )
      val fakePushSync =
        object : VynozaPushSyncSource {
          override val sessionSyncStatus: StateFlow<SessionSyncStatus> = sessionStatusFlow.asStateFlow()
          override suspend fun syncSession(userId: String) = Unit
          override suspend fun syncTokenForUser(userId: String, tokenOverride: String?) = Unit
          override suspend fun removeCurrentDeviceToken(userId: String) = Unit
          override suspend fun saveNotificationPreferences(
            userId: String,
            pushEnabled: Boolean,
            likesEnabled: Boolean,
            commentsEnabled: Boolean,
            followsEnabled: Boolean,
          ) = Result.success(Unit)
        }

      var statusCalls = 0
      val racingAdminRepo =
        object : AdminMusicSource {
          override suspend fun checkAdminStatus(): Result<MusicAdminStatus> {
            statusCalls++
            return if (!sessionStatusFlow.value.isSynced) {
              Result.failure(IOException("Device session is not registered"))
            } else {
              Result.success(
                MusicAdminStatus(
                  isOwner = true,
                  uid = "owner_uid_1",
                  ownerConfigured = true,
                  cloudinaryConfigured = true,
                )
              )
            }
          }

          override suspend fun inspectPickedAudio(context: Context, uri: Uri): Result<PickedAudioMetadata> =
            Result.failure(IOException("unused"))

          override suspend fun listAllTracks(): Result<List<VynozaLibraryTrack>> = Result.success(emptyList())

          override suspend fun uploadAudioFile(
            context: Context,
            uri: Uri,
            publicId: String,
            mimeType: String,
            fileName: String,
            sizeBytes: Long,
            onProgress: (Float?) -> Unit,
          ): VideoUploadResult = VideoUploadResult.Error("unused")

          override suspend fun saveTrackMetadata(input: LibraryTrackSaveInput): Result<VynozaLibraryTrack> =
            Result.failure(IOException("unused"))

          override suspend fun deleteTrack(trackId: String, cloudinaryPublicId: String): Result<Unit> =
            Result.success(Unit)
        }

      val vm =
        SettingsViewModel(
          preferencesSource = InMemoryVynozaPreferences(),
          studioStore = store,
          authService = authService,
          pushSyncSource = fakePushSync,
          currentUserId = "owner_uid_1",
          adminMusicRepository = racingAdminRepo,
        )

      waitUntilCondition(failureMessage = { "Expected initial pre-sync admin check to execute" }) {
        statusCalls >= 1
      }
      assertFalse(vm.isLibraryAdmin.value)

      // Once /session/login finishes and updates sessionSyncStatus, SettingsViewModel must recover automatically
      sessionStatusFlow.value =
        SessionSyncStatus(userId = "owner_uid_1", isSyncing = false, isSynced = true, revision = 1)

      waitUntilCondition(failureMessage = { "Expected isLibraryAdmin to become true after session sync" }) {
        vm.isLibraryAdmin.value
      }
      assertTrue(statusCalls >= 2)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `VynozaMusicRepository never caches empty catalog across publishes and honors forceRefresh`() =
    runBlocking {
      var nowMs = 1_000L
      var fetchCount = 0
      val remoteTracks = mutableListOf<VynozaLibraryTrack>()

      val repo =
        VynozaMusicRepository(
          firestoreProvider = { error("Unused when publishedCatalogFetcher is supplied") },
          clockMs = { nowMs },
          publishedCatalogFetcher = { _ ->
            fetchCount++
            remoteTracks.toList()
          },
        )

      // 1. Initial empty catalog must NOT be cached for 60s
      assertTrue(repo.getLibraryTracks().getOrThrow().isEmpty())
      assertEquals(1, fetchCount)

      // 2. Immediately after first real track is published, next fetch sees it without waiting 60s
      val publishedTrack = sampleVynozaTrack(id = "vyz_first_real", title = "First Real Track", genre = "Electronic")
      remoteTracks.add(publishedTrack)
      nowMs += 500L
      val loaded = repo.getLibraryTracks().getOrThrow()
      assertEquals(2, fetchCount)
      assertEquals(listOf("vyz_first_real"), loaded.map { it.id })

      // 3. Non-empty catalog IS cached within TTL unless forceRefresh = true
      assertEquals(1, repo.getLibraryTracks().getOrThrow().size)
      assertEquals(2, fetchCount)

      remoteTracks.add(sampleVynozaTrack(id = "vyz_second_real", title = "Second Real Track", genre = "Pop"))
      val forced = repo.getLibraryTracks(forceRefresh = true).getOrThrow()
      assertEquals(3, fetchCount)
      assertEquals(2, forced.size)
    }

  @Test
  fun `MusicStudioScreen shows genre-specific empty state and Show All Genres reveals published VYNOZA tracks`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val (store, scope) = createIsolatedStore(context)
    try {
      val vyzTrack = sampleVynozaTrack(id = "vyz_electro_1", title = "Electric Pulse", genre = "Electronic").toMusicTrack()
      val audTrack = sampleAudiusMusicTrack(id = "aud_hiphop_1", title = "City Verse", genre = "Hip-Hop/Rap")
      val observedForceRefresh = mutableListOf<Boolean>()

      val compositeRepo =
        CompositeMusicRepository(
          audiusRepository =
            object : MusicRepository {
              override suspend fun getTrendingTracks(genre: String?, timeWindow: String, limit: Int) =
                Result.success(listOf(audTrack))

              override suspend fun getRecommendedTracks(preferredGenres: List<String>, limit: Int) =
                Result.success(listOf(audTrack))

              override suspend fun searchTracks(query: String, limit: Int) =
                Result.success(listOf(audTrack))

              override suspend fun verifyTrackStreamable(trackId: String) =
                Result.success(audTrack)
            },
          vynozaRepository =
            object : VynozaMusicSource {
              override suspend fun getLibraryTracks(genre: String?, limit: Int, forceRefresh: Boolean): Result<List<MusicTrack>> {
                observedForceRefresh.add(forceRefresh)
                val all = listOf(vyzTrack)
                return Result.success(
                  if (genre == null || genre.equals(vyzTrack.genre, ignoreCase = true)) all else emptyList()
                )
              }

              override suspend fun searchTracks(query: String, limit: Int) =
                Result.success(listOf(vyzTrack))

              override suspend fun verifyTrackStreamable(trackId: String) =
                Result.success(vyzTrack)

              override fun isCachedVynozaTrack(trackId: String) = trackId == vyzTrack.id
              override fun invalidateCache() = Unit
            },
        )

      val vm =
        MusicStudioViewModel(
          musicRepository = compositeRepo,
          localStore = store,
          previewController = FakePreviewController(),
          waveformExtractor =
            object : AudioWaveformExtractor {
              override suspend fun sampleWaveform(track: MusicTrack, barCount: Int) =
                WaveformSampleResult(amplitudes = List(barCount) { 0.5f }, isDecodedFromAudio = true)
            },
        )

      composeTestRule.setContent {
        VynozaTheme {
          MusicStudioScreen(
            viewModel = vm,
            onBack = {},
            onSoundSelected = {},
          )
        }
      }
      composeTestRule.waitForIdle()

      // Select Hip-Hop/Rap while on Trending, then switch to VYNOZA tab
      composeTestRule.onNodeWithTag("music_genre_hip_hop").performScrollTo().performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("music_tab_vynoza").performScrollTo().performClick()

      waitUntilCondition(failureMessage = { "Expected genre-specific empty state for Hip-Hop/Rap" }) {
        composeTestRule.onNodeWithText("No VYNOZA tracks in Hip-Hop/Rap").isDisplayedSafe()
      }
      assertTrue("Switching to VYNOZA tab must force refresh", observedForceRefresh.firstOrNull() == true)

      composeTestRule.onNodeWithText("Show All Genres").performScrollTo().performClick()
      waitUntilCondition(
        failureMessage = {
          val st = vm.uiState.value
          "Expected Electric Pulse track after clearing genre filter; state=${st.activeSection}, cat=${st.selectedCategory}, tracks=${st.tracksState}"
        }
      ) {
        composeTestRule.onAllNodesWithTag("music_track_card_vyz_electro_1").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.onNodeWithTag("music_track_card_vyz_electro_1").assertIsDisplayed()
    } finally {
      scope.cancel()
    }
  }

  private fun androidx.compose.ui.test.SemanticsNodeInteraction.isDisplayedSafe(): Boolean =
    runCatching {
      assertIsDisplayed()
      true
    }.getOrDefault(false)

  private class FakePreviewController : StudioAudioPreviewController {
    private val _state = MutableStateFlow(AudioPreviewPlaybackState())
    override val state: StateFlow<AudioPreviewPlaybackState> = _state.asStateFlow()
    override fun playPreview(track: MusicTrack, startMs: Long, endMs: Long) {
      _state.value = AudioPreviewPlaybackState(activeTrackId = track.id, isPlaying = true, trimStartMs = startMs, trimEndMs = endMs)
    }
    override fun updateTrimWindow(startMs: Long, endMs: Long) {
      _state.update { it.copy(trimStartMs = startMs, trimEndMs = endMs) }
    }
    override fun seekTo(positionMs: Long) {
      _state.update { it.copy(positionMs = positionMs) }
    }
    override fun pause() {
      _state.update { it.copy(isPlaying = false) }
    }
    override fun resume() {
      _state.update { it.copy(isPlaying = true) }
    }
    override fun stop() {
      _state.value = AudioPreviewPlaybackState()
    }
    override fun release() = stop()
  }

  private class FakeAdminMusicRepository(
    initialStatus: MusicAdminStatus,
  ) : AdminMusicSource {
    val statusFlow = MutableStateFlow(initialStatus)
    val catalog = mutableListOf<VynozaLibraryTrack>()
    val pickedByUri = mutableMapOf<String, PickedAudioMetadata>()
    var failNextUploadForUri: String? = null
    var failNextUploadMessage: String = "Temporary upload failure"
    var failNextSaveForTrackId: String? = null
    var catalogGate: CompletableDeferred<Unit>? = null
    val uploadCallsByTrackId = mutableMapOf<String, Int>()
    val deletedTrackIds = mutableListOf<String>()

    override suspend fun checkAdminStatus(): Result<MusicAdminStatus> = Result.success(statusFlow.value)

    override suspend fun inspectPickedAudio(context: Context, uri: Uri): Result<PickedAudioMetadata> =
      pickedByUri[uri.toString()]?.let { Result.success(it) }
        ?: Result.failure(IOException("Unreadable audio"))

    override suspend fun listAllTracks(): Result<List<VynozaLibraryTrack>> {
      catalogGate?.await()
      return Result.success(catalog.toList())
    }

    override suspend fun uploadAudioFile(
      context: Context,
      uri: Uri,
      publicId: String,
      mimeType: String,
      fileName: String,
      sizeBytes: Long,
      onProgress: (Float?) -> Unit,
    ): VideoUploadResult {
      uploadCallsByTrackId[publicId] = (uploadCallsByTrackId[publicId] ?: 0) + 1
      val uriStr = uri.toString()
      if (failNextUploadForUri == uriStr) {
        failNextUploadForUri = null
        return VideoUploadResult.Error(failNextUploadMessage)
      }
      onProgress(0.5f)
      onProgress(1f)
      return VideoUploadResult.Success(
        secureUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/music/$publicId.mp3",
        publicId = "vynoza/music/$publicId",
      )
    }

    override suspend fun saveTrackMetadata(input: LibraryTrackSaveInput): Result<VynozaLibraryTrack> {
      if (failNextSaveForTrackId == input.trackId) {
        failNextSaveForTrackId = null
        return Result.failure(IOException("Transient Firestore save error"))
      }
      val saved =
        VynozaLibraryTrack(
          id = input.trackId,
          title = input.title,
          artistName = input.artistName,
          genre = input.genre,
          mood = input.mood,
          durationSeconds = input.durationSeconds,
          fileSizeBytes = input.fileSizeBytes,
          mimeType = input.mimeType,
          sha256 = input.sha256,
          streamUrl = input.streamUrl,
          cloudinaryPublicId = input.cloudinaryPublicId,
          artworkUrl = input.artworkUrl,
          published = input.published,
          playCount = catalog.firstOrNull { it.id == input.trackId }?.playCount ?: 0L,
          uploadedByUid = statusFlow.value.uid,
          createdAtMs = catalog.firstOrNull { it.id == input.trackId }?.createdAtMs ?: System.currentTimeMillis(),
          updatedAtMs = System.currentTimeMillis(),
        )
      catalog.removeAll { it.id == saved.id }
      catalog.add(0, saved)
      return Result.success(saved)
    }

    override suspend fun deleteTrack(trackId: String, cloudinaryPublicId: String): Result<Unit> {
      deletedTrackIds.add(trackId)
      catalog.removeAll { it.id == trackId }
      return Result.success(Unit)
    }
  }

  private class FakeProfileBackend : VynozaUserSource, VynozaVideoSource {
    private val profileFlow =
      MutableStateFlow<UserPublicProfile?>(
        UserPublicProfile(userId = "user_1", username = "vynoza_user", displayName = "Vynoza User", bio = "Creator")
      )
    override fun observePublicProfile(userId: String): Flow<UserPublicProfile?> = profileFlow.asStateFlow()
    override fun observeDiscoverCreators(): Flow<List<UserPublicProfile>> = MutableStateFlow(emptyList())
    override fun observeFollowing(userId: String): Flow<List<FollowEdge>> = MutableStateFlow(emptyList())
    override fun observeFollowers(userId: String): Flow<List<FollowerEdge>> = MutableStateFlow(emptyList())
    override suspend fun updatePublicProfile(userId: String, displayName: String, username: String, bio: String) = Result.success(Unit)
    override suspend fun followCreator(currentUserId: String, currentUsername: String, target: UserPublicProfile) = Result.success(Unit)
    override suspend fun unfollowCreator(currentUserId: String, targetUserId: String) = Result.success(Unit)
    override fun observePublicFeed(): Flow<List<VideoPost>> = MutableStateFlow(emptyList())
    override fun observeUserVideos(userId: String): Flow<List<VideoPost>> = MutableStateFlow(emptyList())
    override fun observeUserPublicVideos(userId: String, limit: Long): Flow<List<VideoPost>> = MutableStateFlow(emptyList())
    override suspend fun getVideoById(videoId: String): Result<VideoPost?> = Result.success(null)
    override fun observeLikedVideoIds(userId: String): Flow<Set<String>> = MutableStateFlow(emptySet())
    override fun observeSavedVideoIds(userId: String): Flow<List<String>> = MutableStateFlow(emptyList())
    override suspend fun toggleVideoLike(userId: String, videoId: String, expectedCurrentlyLiked: Boolean?, actorUsername: String?) = Result.success(true)
    override suspend fun toggleVideoSave(userId: String, videoId: String, expectedCurrentlySaved: Boolean?) = Result.success(true)
    override fun observeVideoComments(videoId: String): Flow<List<VideoComment>> = MutableStateFlow(emptyList())
    override suspend fun addComment(userId: String, videoId: String, text: String) = Result.success(VideoComment(id = "c1"))
    override suspend fun deleteComment(userId: String, videoId: String, commentId: String) = Result.success(Unit)
  }

  private class FakeAuth : VynozaAuthService {
    private val state = MutableStateFlow<FirebaseUser?>(null)
    override val currentUser: FirebaseUser? get() = state.value
    override fun authStateFlow(): Flow<FirebaseUser?> = state.asStateFlow()
    override suspend fun signInWithEmailAndPassword(email: String, password: String) = AuthOperationResult.Success
    override suspend fun createAccountWithEmailAndPassword(email: String, password: String, displayName: String) = AuthOperationResult.Success
    override suspend fun sendPasswordResetEmail(email: String) = AuthOperationResult.Success
    override fun signOut() {
      state.value = null
    }
  }
}
