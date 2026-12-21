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
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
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
import com.vynoza.app.core.model.VynozaNotification
import com.vynoza.app.core.studio.CreateStudioDraft
import com.vynoza.app.core.studio.MusicDiscoverySection
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.MusicTrimSelection
import com.vynoza.app.data.music.AdminMusicSource
import com.vynoza.app.data.music.AdminSetupLoginSession
import com.vynoza.app.data.music.AdminSetupStatus
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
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
import com.vynoza.app.data.repository.VynozaNotificationSource
import com.vynoza.app.data.repository.VynozaUserSource
import com.vynoza.app.data.repository.VynozaVideoSource
import com.vynoza.app.data.service.AuthOperationResult
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.service.ClipValidationResult
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.data.service.LocalVideoClip
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.data.service.VynozaAuthService
import com.vynoza.app.data.studio.CreateStudioLocalStore
import com.vynoza.app.data.studio.DataStoreCreateStudioStore
import com.vynoza.app.data.studio.StudioVideoExporter
import com.vynoza.app.ui.create.CreateViewModel
import com.vynoza.app.ui.music.AdminLoginErrorType
import com.vynoza.app.ui.music.AdminLoginScreen
import com.vynoza.app.ui.music.AdminLoginStep
import com.vynoza.app.ui.music.AdminLoginViewModel
import com.vynoza.app.ui.music.AdminMusicManagerScreen
import com.vynoza.app.ui.music.AdminMusicManagerViewModel
import com.vynoza.app.ui.music.AdminUploadItemStatus
import com.vynoza.app.ui.navigation.VynozaMainShell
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
import okhttp3.MediaType.Companion.toMediaType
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
  fun `AdminMusicManagerViewModel allows dashboard entry and catalog loading even when owner check returns non-owner or 503`() {
    val existing = sampleVynozaTrack(id = "vyz_temp_open", title = "Open Access Beat", durationSeconds = 45)
    val nonOwnerRepo =
      FakeAdminMusicRepository(
        initialStatus = MusicAdminStatus(isOwner = false, uid = "regular_user", ownerConfigured = false, cloudinaryConfigured = true),
      ).apply { catalog.add(existing) }

    val vmNonOwner = AdminMusicManagerViewModel(nonOwnerRepo, FakePreviewController())
    waitUntilCondition(failureMessage = { "Expected catalog loaded despite isOwner=false: ${vmNonOwner.uiState.value}" }) {
      !vmNonOwner.uiState.value.isVerifyingOwner &&
        vmNonOwner.uiState.value.ownerErrorMessage == null &&
        vmNonOwner.uiState.value.catalogTracks.any { it.id == "vyz_temp_open" }
    }

    // Explicit AdminMusicSource wrapper returning 503 on checkAdminStatus still loads catalog
    val failingDelegate =
      FakeAdminMusicRepository(initialStatus = MusicAdminStatus(isOwner = false, ownerConfigured = false))
        .apply { catalog.add(existing) }
    val repo503 =
      object : AdminMusicSource by failingDelegate {
        override suspend fun checkAdminStatus(): Result<MusicAdminStatus> =
          Result.failure(
            AdminVerificationException(
              reason = AdminVerificationFailureReason.SERVER_ERROR,
              httpStatus = 503,
              errorCode = "service_account_private_key_invalid",
              message = "Worker 503",
            )
          )
      }
    val vm503 = AdminMusicManagerViewModel(repo503, FakePreviewController())
    waitUntilCondition(failureMessage = { "Expected catalog loaded despite Worker 503 status: ${vm503.uiState.value}" }) {
      !vm503.uiState.value.isVerifyingOwner &&
        vm503.uiState.value.ownerErrorMessage == null &&
        vm503.uiState.value.catalogTracks.any { it.id == "vyz_temp_open" }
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
  fun `SettingsScreen Admin header button requires five quick taps within 2 seconds to open Admin Login and never displays tap count`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val (store, scope) = createIsolatedStore(context)
    try {
      val profileVm = ProfileViewModel(FakeProfileBackend(), FakeProfileBackend(), "regular_user")
      val authService = FakeAuth().apply { currentUserUid = "regular_user" }
      var fakeClockMs = 1_000L

      var nonOwnerChecks = 0
      val nonOwnerRepo =
        object : AdminMusicSource by FakeAdminMusicRepository(
          initialStatus = MusicAdminStatus(
            isOwner = false,
            uid = "regular_user",
            ownerConfigured = true,
            cloudinaryConfigured = true,
          ),
        ) {
          override suspend fun checkAdminStatus(): Result<MusicAdminStatus> {
            nonOwnerChecks++
            return Result.success(
              MusicAdminStatus(
                isOwner = false,
                uid = "regular_user",
                ownerConfigured = true,
                cloudinaryConfigured = true,
              )
            )
          }
        }
      val nonOwnerVm =
        SettingsViewModel(
          preferencesSource = InMemoryVynozaPreferences(),
          studioStore = store,
          authService = authService,
          currentUserId = "regular_user",
          adminMusicRepository = nonOwnerRepo,
          clockMs = { fakeClockMs },
        )

      var openedAdminLoginCount = 0
      var openedDashboardCount = 0
      composeTestRule.setContent {
        VynozaTheme {
          SettingsScreen(
            profileViewModel = profileVm,
            settingsViewModel = nonOwnerVm,
            accountEmail = "user@vynoza.app",
            onBack = {},
            onOpenNotifications = {},
            onSignOut = {},
            onOpenMusicManager = { openedDashboardCount++ },
            onOpenAdminLogin = { openedAdminLoginCount++ },
          )
        }
      }
      composeTestRule.waitForIdle()

      waitUntilCondition(failureMessage = { "Expected initial background admin check for Music Library row" }) {
        nonOwnerChecks >= 1
      }
      val checksBeforeTaps = nonOwnerChecks

      // 1. Admin button is visible to every user at top-right of Settings and privacy header
      composeTestRule.onNodeWithTag("settings_admin_entrance_button").assertIsDisplayed()
      composeTestRule.onNodeWithText("Admin").assertIsDisplayed()
      val headerBounds = composeTestRule.onNodeWithTag("settings_top_bar").fetchSemanticsNode().boundsInRoot
      val titleBounds = composeTestRule.onNodeWithText("Settings and privacy").fetchSemanticsNode().boundsInRoot
      val adminBounds = composeTestRule.onNodeWithTag("settings_admin_entrance_button").fetchSemanticsNode().boundsInRoot
      assertTrue(adminBounds.left >= titleBounds.right)
      assertTrue(adminBounds.right <= headerBounds.right + 1f)

      // 2. Taps 1-4 do not open Admin Login or Admin Dashboard and never display a tap counter
      repeat(4) { tapIndex ->
        fakeClockMs += 200L
        composeTestRule.onNodeWithTag("settings_admin_entrance_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Admin").assertIsDisplayed()
        assertFalse(
          "Tap count must never be displayed to users",
          composeTestRule.onAllNodesWithTag("settings_admin_entrance_button")
            .fetchSemanticsNodes()
            .any { node ->
              node.config.toString().contains("${tapIndex + 1}/5")
            },
        )
      }
      assertEquals(0, openedAdminLoginCount)
      assertEquals(0, openedDashboardCount)
      assertEquals(checksBeforeTaps, nonOwnerChecks)

      // 3. Waiting > 2 seconds resets the tap counter: next tap is tap 1 and does not open Admin Login
      fakeClockMs += 2_200L
      composeTestRule.onNodeWithTag("settings_admin_entrance_button").performClick()
      composeTestRule.waitForIdle()
      assertEquals(0, openedAdminLoginCount)
      assertEquals(0, openedDashboardCount)

      // 4. Four more quick consecutive taps reach 5 -> opens dedicated Admin Login screen (not dashboard directly)
      repeat(4) {
        fakeClockMs += 200L
        composeTestRule.onNodeWithTag("settings_admin_entrance_button").performClick()
        composeTestRule.waitForIdle()
      }
      assertEquals(1, openedAdminLoginCount)
      assertEquals(0, openedDashboardCount)
      assertEquals(checksBeforeTaps, nonOwnerChecks)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `AdminLoginViewModel and AdminLoginScreen validate credentials, show Firebase and session errors, and admit authenticated users without Cloudflare owner check`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val authService = FakeAuth().apply { currentUserUid = "regular_user" }

    val sessionStatusFlow =
      MutableStateFlow(
        SessionSyncStatus(userId = "regular_user", isSyncing = false, isSynced = false, revision = 0)
      )
    var forceSyncCalls = 0
    var scriptedSessionValid = true
    val fakePushSync =
      object : VynozaPushSyncSource {
        override val sessionSyncStatus: StateFlow<SessionSyncStatus> = sessionStatusFlow.asStateFlow()
        override suspend fun syncSession(userId: String) {
          sessionStatusFlow.value =
            SessionSyncStatus(userId = userId, isSyncing = false, isSynced = true, revision = 1)
        }
        override suspend fun forceSyncSessionAndCheckValid(userId: String): Boolean {
          forceSyncCalls++
          sessionStatusFlow.value =
            SessionSyncStatus(userId = userId, isSyncing = false, isSynced = scriptedSessionValid, revision = forceSyncCalls)
          return scriptedSessionValid
        }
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

    var workerChecks = 0
    val dynamicRepo =
      object : AdminMusicSource by FakeAdminMusicRepository(
        initialStatus = MusicAdminStatus(isOwner = false, ownerConfigured = false),
      ) {
        override suspend fun checkAdminStatus(): Result<MusicAdminStatus> {
          workerChecks++
          return Result.failure(
            AdminVerificationException(
              reason = AdminVerificationFailureReason.SERVER_ERROR,
              httpStatus = 503,
              errorCode = "service_account_private_key_invalid",
              message = "Worker service account invalid",
            )
          )
        }
      }

    val vm =
      AdminLoginViewModel(
        authService = authService,
        adminMusicRepository = dynamicRepo,
        pushSyncSource = fakePushSync,
        accessRestrictedMessage = context.getString(R.string.admin_login_error_access_restricted),
        serverUnavailableMessage = context.getString(R.string.admin_login_error_server_unavailable),
        networkErrorMessage = context.getString(R.string.admin_login_error_network),
        sessionRequiredMessage = context.getString(R.string.admin_login_error_session_required),
        invalidEmailMessage = context.getString(R.string.admin_login_error_invalid_email),
        missingPasswordMessage = context.getString(R.string.admin_login_error_missing_password),
        shortPasswordMessage = context.getString(R.string.admin_login_error_short_password),
      )

    val authorizedUids = mutableListOf<String>()
    composeTestRule.setContent {
      VynozaTheme {
        AdminLoginScreen(
          viewModel = vm,
          onBack = {},
          onAuthorized = { authorizedUids.add(it) },
        )
      }
    }
    composeTestRule.waitForIdle()

    // 1. Validation rejects invalid email and does NOT call Firebase or Worker
    composeTestRule.onNodeWithTag("admin_login_email_input").performTextReplacement("not-an-email")
    composeTestRule.onNodeWithTag("admin_login_password_input").performTextReplacement("secret123")
    composeTestRule.onNodeWithTag("admin_login_submit_button").performClick()
    composeTestRule.waitForIdle()
    assertEquals(AdminLoginErrorType.VALIDATION, vm.uiState.value.errorType)
    assertEquals(0, authService.signInCalls.size)
    assertEquals(0, workerChecks)
    composeTestRule.onNodeWithTag("admin_login_error_banner").assertIsDisplayed()

    // 2. Firebase Auth error displays Firebase error message and blocks dashboard entry
    authService.scriptedSignInResult = AuthOperationResult.Error("Incorrect email or password.")
    composeTestRule.onNodeWithTag("admin_login_email_input").performTextReplacement("admin@vynoza.app")
    composeTestRule.onNodeWithTag("admin_login_password_input").performTextReplacement("wrongpass")
    composeTestRule.onNodeWithTag("admin_login_submit_button").performClick()
    waitUntilCondition(failureMessage = { "Expected Firebase Auth error shown" }) {
      vm.uiState.value.errorType == AdminLoginErrorType.FIREBASE_AUTH && !vm.uiState.value.isSubmitting
    }
    composeTestRule.waitForIdle()
    assertEquals(1, authService.signInCalls.size)
    assertEquals(0, workerChecks)
    assertTrue(authorizedUids.isEmpty())
    composeTestRule.onNodeWithText("Incorrect email or password.").assertIsDisplayed()

    // 3. Revoked device session still blocks entry cleanly
    authService.scriptedSignInResult = AuthOperationResult.Success
    authService.nextSignInUid = "regular_user"
    scriptedSessionValid = false
    composeTestRule.onNodeWithTag("admin_login_email_input").performTextReplacement("user@vynoza.app")
    composeTestRule.onNodeWithTag("admin_login_password_input").performTextReplacement("password123")
    composeTestRule.onNodeWithTag("admin_login_submit_button").performClick()
    waitUntilCondition(failureMessage = { "Expected SESSION_REQUIRED for revoked session" }) {
      vm.uiState.value.errorType == AdminLoginErrorType.SESSION_REQUIRED && !vm.uiState.value.isSubmitting
    }
    composeTestRule.waitForIdle()
    assertTrue(authorizedUids.isEmpty())
    assertEquals("", vm.uiState.value.password)
    composeTestRule.onNodeWithText(context.getString(R.string.admin_login_error_session_required)).assertIsDisplayed()

    // 4. Successful Firebase login enters Admin Dashboard directly without Worker LIBRARY_OWNER_UID verification
    scriptedSessionValid = true
    authService.nextSignInUid = "regular_user"
    composeTestRule.onNodeWithTag("admin_login_email_input").performTextReplacement("user@vynoza.app")
    composeTestRule.onNodeWithTag("admin_login_password_input").performTextReplacement("password123")
    composeTestRule.onNodeWithTag("admin_login_submit_button").performClick()
    waitUntilCondition(failureMessage = { "Expected authenticated user admitted without owner verification" }) {
      authorizedUids == listOf("regular_user") && !vm.uiState.value.isSubmitting
    }
    assertEquals(AdminLoginErrorType.NONE, vm.uiState.value.errorType)
    assertEquals("", vm.uiState.value.password)
    assertEquals(0, workerChecks)
    assertTrue(forceSyncCalls >= 2)

    // 5. Owner Firebase login also enters directly
    authService.nextSignInUid = "owner_uid_1"
    composeTestRule.onNodeWithTag("admin_login_email_input").performTextReplacement("owner@vynoza.app")
    composeTestRule.onNodeWithTag("admin_login_password_input").performTextReplacement("ownerpass123")
    composeTestRule.onNodeWithTag("admin_login_submit_button").performClick()
    waitUntilCondition(failureMessage = { "Expected owner admitted without Worker verification" }) {
      authorizedUids == listOf("regular_user", "owner_uid_1") && !vm.uiState.value.isSubmitting
    }
    assertEquals(0, workerChecks)
  }

  @Test
  fun `AdminLoginViewModel and AdminLoginScreen support one-time admin setup, mandatory permanent account creation, permanent credential disablement, and temporary non-blocking Firebase login`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val workerSetupSecret = "WorkerOnlySetup#8842"
    val permanentEmail = "vynoza-owner@vynoza.app"
    val permanentPassword = "OwnerStrongPassword#2026"

    val authService =
      FakeAuth().apply {
        currentUserUid = "regular_user"
        registeredAccounts["regular@vynoza.app"] = ("RegularPass#1" to "regular_user")
      }

    val fakeRepo =
      FakeAdminMusicRepository(
        initialStatus = MusicAdminStatus(isOwner = false, uid = "regular_user", ownerConfigured = true, cloudinaryConfigured = true),
        setupAvailable = true,
        workerSetupPassword = workerSetupSecret,
        officialOwnerUid = "owner_uid_1",
      ).apply {
        onPermanentAccountLinked = { email, password, ownerUid ->
          authService.registeredAccounts[email] = (password to ownerUid)
        }
      }

    val authorizedUids = mutableListOf<String>()
    val vm =
      AdminLoginViewModel(
        authService = authService,
        adminMusicRepository = fakeRepo,
        accessRestrictedMessage = context.getString(R.string.admin_login_error_access_restricted),
        serverUnavailableMessage = context.getString(R.string.admin_login_error_server_unavailable),
        networkErrorMessage = context.getString(R.string.admin_login_error_network),
        sessionRequiredMessage = context.getString(R.string.admin_login_error_session_required),
        invalidEmailMessage = context.getString(R.string.admin_login_error_invalid_email),
        invalidPermanentEmailMessage = context.getString(R.string.admin_login_error_invalid_permanent_email),
        missingPasswordMessage = context.getString(R.string.admin_login_error_missing_password),
        shortPasswordMessage = context.getString(R.string.admin_login_error_short_password),
        shortPermanentPasswordMessage = context.getString(R.string.admin_login_error_short_permanent_password),
        passwordMismatchMessage = context.getString(R.string.admin_login_error_password_mismatch),
        invalidSetupCredentialsMessage = context.getString(R.string.admin_login_error_invalid_setup_credentials),
        setupCompletedMessage = context.getString(R.string.admin_login_error_setup_completed),
        setupRateLimitedMessage = context.getString(R.string.admin_login_error_setup_rate_limited),
        setupExpiredMessage = context.getString(R.string.admin_login_error_setup_expired),
      )

    composeTestRule.setContent {
      VynozaTheme {
        AdminLoginScreen(
          viewModel = vm,
          onBack = {},
          onAuthorized = { authorizedUids.add(it) },
        )
      }
    }
    waitUntilCondition(failureMessage = { "Expected initial setup availability banner" }) {
      vm.uiState.value.setupAvailable == true
    }
    composeTestRule.onNodeWithTag("admin_login_setup_hint_banner").assertIsDisplayed()

    // 1. Wrong temporary setup password fails cleanly and stays on SIGN_IN
    composeTestRule.onNodeWithTag("admin_login_email_input").performScrollTo().performTextReplacement("admin")
    composeTestRule.onNodeWithTag("admin_login_password_input").performScrollTo().performTextReplacement("wrong-temp-password")
    composeTestRule.onNodeWithTag("admin_login_submit_button").performScrollTo().performClick()
    waitUntilCondition(failureMessage = { "Expected wrong setup password error: ${vm.uiState.value}" }) {
      vm.uiState.value.errorType == AdminLoginErrorType.FIREBASE_AUTH && !vm.uiState.value.isSubmitting
    }
    assertEquals(AdminLoginStep.SIGN_IN, vm.uiState.value.step)
    assertTrue(authorizedUids.isEmpty())

    // 2. Valid "admin" + Worker secret transitions immediately to mandatory Create Permanent Admin Account screen (does NOT admit directly)
    composeTestRule.onNodeWithTag("admin_login_email_input").performScrollTo().performTextReplacement("admin")
    composeTestRule.onNodeWithTag("admin_login_password_input").performScrollTo().performTextReplacement(workerSetupSecret)
    composeTestRule.onNodeWithTag("admin_login_submit_button").performScrollTo().performClick()
    waitUntilCondition(failureMessage = { "Expected transition to CREATE_PERMANENT_ADMIN: ${vm.uiState.value}" }) {
      vm.uiState.value.step == AdminLoginStep.CREATE_PERMANENT_ADMIN && !vm.uiState.value.isSubmitting
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("admin_setup_create_section").performScrollTo().assertIsDisplayed()
    assertEquals("", vm.uiState.value.password)
    assertTrue("First login must force permanent credential creation before dashboard access", authorizedUids.isEmpty())

    // 3. Mismatched password confirmation is rejected cleanly on mandatory setup screen
    composeTestRule.onNodeWithTag("admin_setup_new_email_input").performScrollTo().performTextReplacement(permanentEmail)
    composeTestRule.onNodeWithTag("admin_setup_new_password_input").performScrollTo().performTextReplacement(permanentPassword)
    composeTestRule.onNodeWithTag("admin_setup_confirm_password_input").performScrollTo().performTextReplacement("Mismatch#2026")
    composeTestRule.onNodeWithTag("admin_setup_complete_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(AdminLoginErrorType.VALIDATION, vm.uiState.value.errorType)
    assertEquals(AdminLoginStep.CREATE_PERMANENT_ADMIN, vm.uiState.value.step)
    assertTrue(authorizedUids.isEmpty())

    // 4. Completing permanent setup links official owner UID, signs into Firebase, verifies status, and enters dashboard
    fakeRepo.statusFlow.value =
      MusicAdminStatus(isOwner = true, uid = "owner_uid_1", ownerConfigured = true, cloudinaryConfigured = true)
    composeTestRule.onNodeWithTag("admin_setup_confirm_password_input").performScrollTo().performTextReplacement(permanentPassword)
    composeTestRule.onNodeWithTag("admin_setup_complete_button").performScrollTo().performClick()
    waitUntilCondition(failureMessage = { "Expected permanent Admin setup to authorize official owner: ${vm.uiState.value}" }) {
      authorizedUids == listOf("owner_uid_1") && !vm.uiState.value.isSubmitting
    }
    assertTrue(fakeRepo.setupCompleted)
    assertFalse(fakeRepo.setupAvailable)

    // 5. Old "admin" + setup password credentials are permanently rejected on subsequent login attempts
    vm.resetForm()
    vm.refreshSetupStatus()
    vm.onEmailChanged("admin")
    vm.onPasswordChanged(workerSetupSecret)
    vm.submitAdminLogin { authorizedUids.add(it) }
    waitUntilCondition(failureMessage = { "Expected old setup credentials permanently rejected" }) {
      vm.uiState.value.errorType == AdminLoginErrorType.FIREBASE_AUTH && !vm.uiState.value.isSubmitting
    }
    assertEquals(AdminLoginStep.SIGN_IN, vm.uiState.value.step)
    assertEquals(context.getString(R.string.admin_login_error_setup_completed), vm.uiState.value.errorMessage)

    // 6. Temporary simplified access allows any valid Firebase-authenticated login without owner-verification block
    // while invalid Firebase credentials are still rejected
    fakeRepo.statusFlow.value =
      MusicAdminStatus(isOwner = false, uid = "regular_user", ownerConfigured = false, cloudinaryConfigured = true)
    vm.onEmailChanged("regular@vynoza.app")
    vm.onPasswordChanged("WrongPass#999")
    vm.submitAdminLogin { authorizedUids.add(it) }
    waitUntilCondition(failureMessage = { "Expected invalid Firebase password rejected" }) {
      vm.uiState.value.errorType == AdminLoginErrorType.FIREBASE_AUTH && !vm.uiState.value.isSubmitting
    }
    assertEquals(listOf("owner_uid_1"), authorizedUids)

    vm.onEmailChanged("regular@vynoza.app")
    vm.onPasswordChanged("RegularPass#1")
    vm.submitAdminLogin { authorizedUids.add(it) }
    waitUntilCondition(failureMessage = { "Expected valid Firebase login to enter dashboard without LIBRARY_OWNER_UID check" }) {
      authorizedUids == listOf("owner_uid_1", "regular_user") && !vm.uiState.value.isSubmitting
    }

    // 7. Newly created permanent email and password also log in cleanly
    fakeRepo.statusFlow.value =
      MusicAdminStatus(isOwner = true, uid = "owner_uid_1", ownerConfigured = true, cloudinaryConfigured = true)
    vm.onEmailChanged(permanentEmail)
    vm.onPasswordChanged(permanentPassword)
    vm.submitAdminLogin { authorizedUids.add(it) }
    waitUntilCondition(failureMessage = { "Expected permanent email + password login to succeed" }) {
      authorizedUids == listOf("owner_uid_1", "regular_user", "owner_uid_1") && !vm.uiState.value.isSubmitting
    }
  }

  @Test
  fun `VynozaMainShell routes Profile to Settings to 5-tap Admin Login, blocks invalid Firebase login, and opens Admin Dashboard on valid login without owner check`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val (store, scope) = createIsolatedStore(context)
    try {
      val backend = FakeProfileBackend()
      val fakeAuth = FakeAuth().apply { currentUserUid = "regular_user" }
      val fakeStorage =
        object : MediaStorageService {
          override fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource) =
            LocalVideoClip(uri, "nav.mp4", 512L, "video/mp4", source)
          override fun validateClipForUpload(context: Context, clip: LocalVideoClip) =
            ClipValidationResult.Valid("video/mp4", 512L)
          override suspend fun uploadVideo(context: Context, clip: LocalVideoClip, onProgress: (Float?) -> Unit) =
            VideoUploadResult.Success("https://res.cloudinary.com/idkq3e9l/video/upload/v1/nav.mp4", "nav")
        }
      val sharedCreateVm =
        CreateViewModel(
          mediaStorageService = fakeStorage,
          currentUserId = "regular_user",
          postPublisher = { _, _, _, _ -> Result.success("vid_nav_1") },
        )

      val fakeAdminRepo =
        FakeAdminMusicRepository(
          initialStatus = MusicAdminStatus(isOwner = false, uid = "regular_user", ownerConfigured = false),
        ).apply { catalog.add(sampleVynozaTrack(id = "vyz_shell_1", title = "Shell Verified Anthem")) }

      composeTestRule.setContent {
        VynozaTheme {
          VynozaMainShell(
            currentUserId = "regular_user",
            authService = fakeAuth,
            userSource = backend,
            videoSource = backend,
            notificationSource = backend,
            sharedCreateVm = sharedCreateVm,
            preferencesSource = InMemoryVynozaPreferences(),
            studioStore = store,
            mediaStorageService = fakeStorage,
            adminMusicRepositoryOverride = fakeAdminRepo,
            checkAppUpdatesOnStart = false,
          )
        }
      }
      composeTestRule.waitForIdle()

      // Navigate Profile -> Settings
      composeTestRule.onNodeWithTag("nav_profile").assertIsDisplayed().performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("profile_settings_button").assertIsDisplayed().performClick()
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithTag("settings_screen").assertIsDisplayed()

      // 5 quick taps on Admin button open dedicated Admin Login screen
      repeat(5) {
        composeTestRule.onNodeWithTag("settings_admin_entrance_button").performClick()
      }
      waitUntilCondition(failureMessage = { "Expected 5 taps to open AdminLoginScreen" }) {
        composeTestRule.onAllNodesWithTag("admin_login_screen").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.onNodeWithTag("admin_login_screen").assertIsDisplayed()

      // Failed Firebase Auth login stays blocked on AdminLoginScreen
      fakeAuth.scriptedSignInResult = AuthOperationResult.Error("Invalid credentials.")
      composeTestRule.onNodeWithTag("admin_login_email_input").performTextReplacement("user@vynoza.app")
      composeTestRule.onNodeWithTag("admin_login_password_input").performTextReplacement("wrongpass")
      composeTestRule.onNodeWithTag("admin_login_submit_button").performClick()
      waitUntilCondition(failureMessage = { "Expected invalid login blocked on AdminLoginScreen" }) {
        composeTestRule.onAllNodesWithTag("admin_login_error_banner").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.onNodeWithText("Invalid credentials.").assertIsDisplayed()
      assertEquals(0, composeTestRule.onAllNodesWithTag("admin_music_screen").fetchSemanticsNodes().size)

      // Successful Firebase login enters AdminMusicManagerScreen directly even without LIBRARY_OWNER_UID check
      fakeAuth.scriptedSignInResult = AuthOperationResult.Success
      fakeAuth.nextSignInUid = "regular_user"
      fakeAdminRepo.statusFlow.value =
        MusicAdminStatus(isOwner = false, uid = "regular_user", ownerConfigured = false, cloudinaryConfigured = true)
      composeTestRule.onNodeWithTag("admin_login_email_input").performTextReplacement("user@vynoza.app")
      composeTestRule.onNodeWithTag("admin_login_password_input").performTextReplacement("password123")
      composeTestRule.onNodeWithTag("admin_login_submit_button").performClick()
      waitUntilCondition(failureMessage = { "Expected valid login to open AdminDashboardScreen without owner verification" }) {
        composeTestRule.onAllNodesWithTag("admin_dashboard_open_music_manager").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.onNodeWithTag("admin_dashboard_open_music_manager").performClick()
      waitUntilCondition(failureMessage = { "Expected AdminMusicManagerScreen to open from AdminDashboardScreen" }) {
        composeTestRule.onAllNodesWithTag("admin_music_screen").fetchSemanticsNodes().isNotEmpty()
      }
      waitUntilCondition(failureMessage = { "Expected AdminMusicManagerScreen catalog item displayed" }) {
        composeTestRule.onAllNodesWithTag("admin_music_catalog_item_vyz_shell_1").fetchSemanticsNodes().isNotEmpty()
      }
      composeTestRule.onNodeWithTag("admin_music_catalog_item_vyz_shell_1").assertIsDisplayed()
      composeTestRule.onNodeWithText("Owner Verification Required").assertDoesNotExist()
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
  fun `signed music upload sends exact 5 unencoded signable fields and surfaces 401 Invalid Signature cleanly`() {
    val service = CloudinaryMediaStorageService()
    val apiKey = "382910475612345"
    val timestamp = "1760000000"
    val folder = "vynoza/music"
    val publicId = "vyz_0123456789abcdef01234567"
    val overwrite = "false"
    val allowedFormats = "aac,flac,m4a,mp3,ogg,opus,wav"
    val secret = "test_secret_value"
    val stringToSign =
      "allowed_formats=$allowedFormats&folder=$folder&overwrite=$overwrite&public_id=$publicId&timestamp=$timestamp"
    val validSignature =
      java.security.MessageDigest.getInstance("SHA-1")
        .digest((stringToSign + secret).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    val request =
      service.buildSignedMusicUploadRequest(
        fileName = "track.mp3",
        fileBody = ByteArray(8).toRequestBody("audio/mpeg".toMediaType()),
        apiKey = apiKey,
        timestamp = timestamp,
        signature = validSignature,
        folder = folder,
        publicId = publicId,
        overwrite = overwrite,
        allowedFormats = allowedFormats,
      )

    val multipart = request.body as okhttp3.MultipartBody
    val extractedFields = linkedMapOf<String, String>()
    for (part in multipart.parts) {
      val disp = part.headers?.get("Content-Disposition").orEmpty()
      val nameMatch = Regex("""name="([^"]+)"""").find(disp) ?: continue
      val fieldName = nameMatch.groupValues[1]
      if (fieldName == "file") continue
      val buf = okio.Buffer()
      part.body.writeTo(buf)
      extractedFields[fieldName] = buf.readUtf8()
    }

    assertEquals(
      setOf("api_key", "timestamp", "signature", "folder", "public_id", "overwrite", "allowed_formats"),
      extractedFields.keys,
    )
    assertEquals(folder, extractedFields["folder"])
    assertEquals(allowedFormats, extractedFields["allowed_formats"])
    assertEquals("false", extractedFields["overwrite"])
    assertEquals(publicId, extractedFields["public_id"])
    assertEquals(timestamp, extractedFields["timestamp"])
    assertEquals(validSignature, extractedFields["signature"])

    // Recompute Cloudinary server-side signature from the actual OkHttp multipart wire values
    val excluded = setOf("file", "cloud_name", "resource_type", "api_key", "signature")
    val serverStringToSign =
      extractedFields
        .filterKeys { it !in excluded }
        .toSortedMap()
        .entries
        .joinToString("&") { "${it.key}=${it.value}" }
    assertEquals(stringToSign, serverStringToSign)
    val serverExpectedSig =
      java.security.MessageDigest.getInstance("SHA-1")
        .digest((serverStringToSign + secret).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    assertEquals(serverExpectedSig, extractedFields["signature"])

    // Verify 401 Invalid Signature error is preserved clearly without mislabeling as an unsigned preset issue
    val errorBody =
      """{"error":{"message":"Invalid Signature badhex. String to sign - '$stringToSign'."}}"""
    val parsed =
      CloudinaryMediaStorageService.parseCloudinaryResponse(
        statusCode = 401,
        responseBody = errorBody,
        isAuthenticatedUpload = false,
        expectedPreset = "signed:$folder",
      )
    assertTrue(parsed is VideoUploadResult.Error)
    val errorMsg = (parsed as VideoUploadResult.Error).message
    assertTrue(errorMsg.contains("Cloudinary upload failed (401): Invalid Signature badhex."))
    assertTrue(errorMsg.contains("allowed_formats=$allowedFormats"))
    assertFalse(errorMsg.contains("unsigned", ignoreCase = true))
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
    var setupAvailable: Boolean = false,
    private val workerSetupPassword: String = "test_worker_secret",
    private val officialOwnerUid: String = "owner_uid_1",
  ) : AdminMusicSource {
    val statusFlow = MutableStateFlow(initialStatus)
    var setupCompleted: Boolean = !setupAvailable
    private val validSetupTokens = mutableSetOf<String>()
    var onPermanentAccountLinked: ((email: String, password: String, ownerUid: String) -> Unit)? = null
    val catalog = mutableListOf<VynozaLibraryTrack>()
    val pickedByUri = mutableMapOf<String, PickedAudioMetadata>()
    var failNextUploadForUri: String? = null
    var failNextUploadMessage: String = "Temporary upload failure"
    var failNextSaveForTrackId: String? = null
    var catalogGate: CompletableDeferred<Unit>? = null
    val uploadCallsByTrackId = mutableMapOf<String, Int>()
    val deletedTrackIds = mutableListOf<String>()

    override suspend fun checkAdminSetupStatus(): Result<AdminSetupStatus> =
      Result.success(
        AdminSetupStatus(
          setupAvailable = setupAvailable && !setupCompleted,
          setupCompleted = setupCompleted,
          ownerConfigured = statusFlow.value.ownerConfigured,
          setupConfigured = true,
        )
      )

    override suspend fun loginWithAdminSetup(
      username: String,
      password: String,
    ): Result<AdminSetupLoginSession> {
      if (setupCompleted) {
        return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.FORBIDDEN,
            httpStatus = 403,
            errorCode = "admin_setup_completed",
            message = "Initial Admin setup is permanently disabled.",
          )
        )
      }
      if (!username.trim().equals("admin", ignoreCase = true) || password != workerSetupPassword) {
        return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.AUTH_REQUIRED,
            httpStatus = 401,
            errorCode = "invalid_setup_credentials",
            message = "Invalid administrator setup username or password.",
          )
        )
      }
      val token = "fake_setup_tok_${UUID.randomUUID()}"
      validSetupTokens.add(token)
      return Result.success(AdminSetupLoginSession(setupToken = token, expiresInSec = 600))
    }

    override suspend fun completeAdminSetup(
      setupToken: String,
      email: String,
      password: String,
      confirmPassword: String,
    ): Result<Unit> {
      if (setupCompleted) {
        return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.FORBIDDEN,
            httpStatus = 403,
            errorCode = "admin_setup_completed",
            message = "Initial Admin setup is permanently disabled.",
          )
        )
      }
      if (!validSetupTokens.contains(setupToken)) {
        return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.AUTH_REQUIRED,
            httpStatus = 401,
            errorCode = "invalid_setup_token",
            message = "Invalid setup token.",
          )
        )
      }
      if (password != confirmPassword || password.length < 8) {
        return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.SERVER_ERROR,
            httpStatus = 400,
            errorCode = "weak_password",
            message = "Invalid permanent password.",
          )
        )
      }
      validSetupTokens.clear()
      setupCompleted = true
      setupAvailable = false
      onPermanentAccountLinked?.invoke(email.trim(), password, officialOwnerUid)
      return Result.success(Unit)
    }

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

  private class FakeProfileBackend : VynozaUserSource, VynozaVideoSource, VynozaNotificationSource {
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
    override fun observeNotifications(userId: String): Flow<List<VynozaNotification>> = MutableStateFlow(emptyList())
    override suspend fun markAsRead(userId: String, notificationId: String) = Result.success(Unit)
  }

  private class FakeAuth : VynozaAuthService {
    private val state = MutableStateFlow<FirebaseUser?>(null)
    override var currentUserUid: String? = null
    override val currentUser: FirebaseUser? get() = state.value
    var scriptedSignInResult: AuthOperationResult = AuthOperationResult.Success
    var nextSignInUid: String? = null
    val registeredAccounts = mutableMapOf<String, Pair<String, String>>()
    val signInCalls = mutableListOf<Pair<String, String>>()

    override fun authStateFlow(): Flow<FirebaseUser?> = state.asStateFlow()
    override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthOperationResult {
      signInCalls.add(email to password)
      val cleanEmail = email.trim()
      val registered = registeredAccounts[cleanEmail]
      if (registered != null) {
        return if (registered.first == password) {
          currentUserUid = registered.second
          AuthOperationResult.Success
        } else {
          AuthOperationResult.Error("Incorrect email or password.")
        }
      }
      if (scriptedSignInResult == AuthOperationResult.Success) {
        nextSignInUid?.let { currentUserUid = it }
      }
      return scriptedSignInResult
    }
    override suspend fun createAccountWithEmailAndPassword(email: String, password: String, displayName: String) = AuthOperationResult.Success
    override suspend fun sendPasswordResetEmail(email: String) = AuthOperationResult.Success
    override fun signOut() {
      currentUserUid = null
      state.value = null
    }
  }
}
