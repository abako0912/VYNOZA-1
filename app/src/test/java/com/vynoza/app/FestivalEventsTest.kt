package com.vynoza.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.vynoza.app.core.events.AppEvent
import com.vynoza.app.core.events.AppEventCacheCodec
import com.vynoza.app.core.events.AppEventStatus
import com.vynoza.app.core.events.AppEventTheme
import com.vynoza.app.core.events.AppLauncherIconKey
import com.vynoza.app.core.events.VynozaEventEvaluator
import com.vynoza.app.data.events.AppEventsSource
import com.vynoza.app.data.events.AppLauncherIconManager
import com.vynoza.app.data.events.EventUploadedAsset
import com.vynoza.app.data.events.LauncherIconSwitcher
import com.vynoza.app.data.preferences.InMemoryVynozaPreferences
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.ui.admin.AdminEventFilter
import com.vynoza.app.ui.admin.AdminFestivalEventsViewModel
import com.vynoza.app.ui.events.ActiveEventController
import com.vynoza.app.ui.events.FestiveEventGreetingDialog
import com.vynoza.app.ui.events.HomeFestiveEventBanner
import com.vynoza.app.ui.events.HomeFestiveLogoBadge
import com.vynoza.app.ui.theme.VynozaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FestivalEventsTest {

  @get:Rule val composeTestRule = createComposeRule()

  private val testDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun utcMs(year: Int, month1: Int, day: Int, hour: Int = 0, min: Int = 0, sec: Int = 0): Long {
    val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    cal.set(year, month1 - 1, day, hour, min, sec)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
  }

  private fun sampleEvent(
    eventId: String = "new_year_2027",
    title: String = "Happy New Year 2027",
    greeting: String = "Wishing you a dazzling 2027 on VYNOZA!",
    bannerUrl: String = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/vynoza/events/ny2027.jpg",
    logoUrl: String = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/vynoza/events/ny2027_logo.png",
    startAtMs: Long = utcMs(2027, 1, 1, 0, 0, 0),
    endAtMs: Long = utcMs(2027, 1, 2, 23, 59, 59),
    enabled: Boolean = true,
    iconKey: AppLauncherIconKey = AppLauncherIconKey.NEW_YEAR_2027,
    updatedAtMs: Long = 1000L,
  ) = AppEvent(
    eventId = eventId,
    title = title,
    greetingMessage = greeting,
    bannerUrl = bannerUrl,
    festiveLogoUrl = logoUrl,
    bannerPublicId = if (bannerUrl.contains("cloudinary")) "vynoza/events/ny2027" else "",
    festiveLogoPublicId = if (logoUrl.contains("cloudinary")) "vynoza/events/ny2027_logo" else "",
    theme = AppEventTheme.PURPLE_GOLD,
    launcherIconKey = iconKey,
    startAtMs = startAtMs,
    endAtMs = endAtMs,
    enabled = enabled,
    updatedByUid = "owner_1",
    createdAtMs = 900L,
    updatedAtMs = updatedAtMs,
  )

  @Test
  fun `evaluator validates dates, urls, status windows, and restores default branding at endAt`() {
    val start = utcMs(2027, 1, 1, 0, 0, 0)
    val end = utcMs(2027, 1, 2, 23, 59, 59)
    val event = sampleEvent(startAtMs = start, endAtMs = end, enabled = true)

    assertEquals(AppEventStatus.SCHEDULED, VynozaEventEvaluator.classifyStatus(event, start - 1L))
    assertEquals(AppEventStatus.ACTIVE, VynozaEventEvaluator.classifyStatus(event, start))
    assertEquals(AppEventStatus.ACTIVE, VynozaEventEvaluator.classifyStatus(event, end - 1L))
    assertEquals(AppEventStatus.EXPIRED, VynozaEventEvaluator.classifyStatus(event, end))
    assertNull(VynozaEventEvaluator.resolveActiveEvent(listOf(event), start - 1L))
    assertEquals(event, VynozaEventEvaluator.resolveActiveEvent(listOf(event), start))
    assertNull(VynozaEventEvaluator.resolveActiveEvent(listOf(event), end))

    val disabled = event.copy(enabled = false)
    assertEquals(AppEventStatus.DISABLED, VynozaEventEvaluator.classifyStatus(disabled, start + 1000L))
    assertNull(VynozaEventEvaluator.resolveActiveEvent(listOf(disabled), start + 1000L))

    val badDates = event.copy(startAtMs = end, endAtMs = start)
    assertEquals(AppEventStatus.INVALID, VynozaEventEvaluator.classifyStatus(badDates, start))
    assertTrue(VynozaEventEvaluator.validateForSave(badDates).isNotEmpty())

    val badBanner = event.copy(bannerUrl = "https://untrusted.example.com/bad.jpg")
    assertEquals(AppEventStatus.INVALID, VynozaEventEvaluator.classifyStatus(badBanner, start))
    assertNull(VynozaEventEvaluator.sanitizeCloudinaryAssetUrl("https://untrusted.example.com/bad.jpg"))
    assertNull(VynozaEventEvaluator.sanitizeCloudinaryAssetUrl("https://res.cloudinary.com/idkq3e9l/image/upload/v1/vynoza/avatars/x.jpg"))
    assertEquals(event.bannerUrl, VynozaEventEvaluator.sanitizeCloudinaryAssetUrl(event.bannerUrl))

    val delayToStart = VynozaEventEvaluator.resolveNextBoundaryDelayMs(listOf(event), start - 5_000L)
    assertEquals(5_000L, delayToStart)
    assertNull(VynozaEventEvaluator.resolveNextBoundaryDelayMs(listOf(event), end + 1_000L))
  }

  @Test
  fun `new year 2027 preset has expected dates, theme, icon, and starts disabled`() = runTest {
    val preset = VynozaEventEvaluator.builtInPresets(utcMs(2026, 12, 24)).first { it.presetId == "new_year_2027" }
    assertEquals("Happy New Year 2027", preset.title)
    assertEquals(AppEventTheme.PURPLE_GOLD, preset.theme)
    assertEquals(AppLauncherIconKey.NEW_YEAR_2027, preset.launcherIconKey)
    assertEquals(utcMs(2027, 1, 1, 0, 0, 0), preset.startAtMs)
    assertEquals(utcMs(2027, 1, 2, 23, 59, 59), preset.endAtMs)
    assertTrue(preset.usesBundledNewYearPreview)

    val fakeRepo = FakeAppEventsSource()
    val vm = AdminFestivalEventsViewModel(eventsSource = fakeRepo, clockMs = { utcMs(2026, 12, 24) })
    advanceUntilIdle()

    vm.startNewFromPreset(preset)
    val form = vm.uiState.value.activeForm
    assertNotNull(form)
    assertFalse("New Year 2027 template must be disabled by default", form!!.enabled)

    vm.openPreviewForForm()
    assertEquals("Happy New Year 2027", vm.uiState.value.previewEvent?.title)
    assertTrue(vm.uiState.value.previewUsesBundledNewYearFallback)
    vm.closePreview()

    vm.saveForm()
    advanceUntilIdle()
    assertEquals(1, fakeRepo.stored.size)
    assertFalse(fakeRepo.stored.first().enabled)

    val saved = vm.uiState.value.events.first()
    vm.selectFilter(AdminEventFilter.DISABLED)
    assertEquals(1, vm.uiState.value.filteredEvents(utcMs(2026, 12, 24)).size)

    vm.toggleEnabled(saved, true)
    advanceUntilIdle()
    assertTrue(fakeRepo.stored.first().enabled)

    vm.selectFilter(AdminEventFilter.SCHEDULED)
    assertEquals(1, vm.uiState.value.filteredEvents(utcMs(2026, 12, 24)).size)
    vm.selectFilter(AdminEventFilter.ACTIVE)
    assertEquals(1, vm.uiState.value.filteredEvents(utcMs(2027, 1, 1, 12, 0)).size)
    vm.selectFilter(AdminEventFilter.EXPIRED)
    assertEquals(1, vm.uiState.value.filteredEvents(utcMs(2027, 1, 3, 0, 0)).size)

    vm.requestDelete(saved)
    vm.confirmDelete()
    advanceUntilIdle()
    assertTrue(fakeRepo.stored.isEmpty())
  }

  @Test
  fun `cache codec round-trips valid events and drops corrupt payloads`() {
    val valid = sampleEvent()
    val encoded = AppEventCacheCodec.encode(listOf(valid))
    val decoded = AppEventCacheCodec.decode(encoded)
    assertEquals(1, decoded.size)
    assertEquals(valid.eventId, decoded.first().eventId)
    assertEquals(valid.launcherIconKey, decoded.first().launcherIconKey)
    assertEquals(valid.theme, decoded.first().theme)
    assertTrue(AppEventCacheCodec.decode("{not-json").isEmpty())
    assertTrue(AppEventCacheCodec.decode("").isEmpty())
  }

  @Test
  fun `active event controller uses offline cache, syncs icon, handles dismissal, and restores branding`() = runTest {
    val startBaseMs = utcMs(2027, 1, 1, 10, 0)
    var manualOffsetMs = 0L
    val currentClock: () -> Long = { startBaseMs + manualOffsetMs + testScheduler.currentTime }
    val event = sampleEvent(updatedAtMs = 111L)
    val prefs = InMemoryVynozaPreferences()
    prefs.setCachedEventsJson(AppEventCacheCodec.encode(listOf(event)))

    val iconSwitcher = RecordingIconSwitcher()
    val failingRemote = FakeAppEventsSource(failObserve = true)

    val offlineController = ActiveEventController(
      eventsSource = failingRemote,
      preferencesSource = prefs,
      iconSwitcher = iconSwitcher,
      clockMs = currentClock,
    )
    runCurrent()

    assertEquals(event.eventId, offlineController.uiState.value.activeEvent?.eventId)
    assertTrue(offlineController.uiState.value.isFromOfflineCache)
    assertEquals(AppLauncherIconKey.NEW_YEAR_2027, iconSwitcher.current)

    // Dismissing hides the banner for this updatedAtMs version
    offlineController.dismissActiveBanner()
    runCurrent()
    assertTrue(offlineController.uiState.value.isBannerDismissed)

    // Clock crosses endAtMs -> automatic restoration of default branding and default icon
    manualOffsetMs = utcMs(2027, 1, 3, 0, 0) - startBaseMs
    offlineController.refreshClockEvaluation()
    runCurrent()
    assertNull(offlineController.uiState.value.activeEvent)
    assertEquals(AppLauncherIconKey.DEFAULT, iconSwitcher.current)

    // Remote stream emitting an updated version resets dismissal state
    manualOffsetMs = utcMs(2027, 1, 1, 12, 0) - startBaseMs
    val liveSource = FakeAppEventsSource()
    val liveController = ActiveEventController(
      eventsSource = liveSource,
      preferencesSource = prefs,
      iconSwitcher = iconSwitcher,
      clockMs = currentClock,
    )
    runCurrent()
    val updatedEvent = event.copy(updatedAtMs = 222L)
    liveSource.emitRemote(listOf(updatedEvent))
    runCurrent()
    assertEquals(updatedEvent.eventId, liveController.uiState.value.activeEvent?.eventId)
    assertFalse(liveController.uiState.value.isBannerDismissed)
    assertFalse(liveController.uiState.value.isFromOfflineCache)

    // Advancing virtual clock across endAtMs auto-expires without manual refresh
    advanceTimeBy(36L * 60L * 60L * 1000L)
    runCurrent()
    assertNull(liveController.uiState.value.activeEvent)
    assertEquals(AppLauncherIconKey.DEFAULT, iconSwitcher.current)
  }

  @Test
  fun `launcher icon manager switches aliases safely and restores default`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val manager = AppLauncherIconManager(context)
    val pm = context.packageManager
    val defaultAlias = ComponentName(context.packageName, AppLauncherIconKey.DEFAULT.aliasClassName)
    val nyAlias = ComponentName(context.packageName, AppLauncherIconKey.NEW_YEAR_2027.aliasClassName)

    assertTrue(manager.applyIcon(AppLauncherIconKey.NEW_YEAR_2027))
    assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(nyAlias))
    assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(defaultAlias))
    assertEquals(AppLauncherIconKey.NEW_YEAR_2027, manager.currentIconKey())

    assertTrue(manager.applyIcon(AppLauncherIconKey.DEFAULT))
    assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(defaultAlias))
    assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(nyAlias))
    assertEquals(AppLauncherIconKey.DEFAULT, manager.currentIconKey())
  }

  @Test
  fun `home festive badge and banner render cleanly without image urls and handle actions`() {
    val eventWithoutImages = sampleEvent(bannerUrl = "", logoUrl = "")
    var logoClicks = 0
    var bannerClicks = 0
    var dismissals = 0

    composeTestRule.setContent {
      VynozaTheme {
        Column {
          HomeFestiveLogoBadge(event = eventWithoutImages, onClick = { logoClicks++ })
          HomeFestiveEventBanner(
            event = eventWithoutImages,
            onClick = { bannerClicks++ },
            onDismiss = { dismissals++ },
          )
        }
      }
    }

    composeTestRule.onNodeWithTag("home_festive_logo_badge").assertIsDisplayed().performClick()
    composeTestRule.onNodeWithTag("home_festive_event_banner").assertIsDisplayed().performClick()
    composeTestRule.onNodeWithText("Happy New Year 2027").assertIsDisplayed()
    composeTestRule.onNodeWithTag("home_festive_event_dismiss_button").performClick()

    assertEquals(1, logoClicks)
    assertEquals(1, bannerClicks)
    assertEquals(1, dismissals)
  }

  @Test
  fun `greeting dialog renders preview badge and event message`() {
    val event = sampleEvent(bannerUrl = "https://invalid.example.com/x.jpg", logoUrl = "")
    var dismissed = false
    composeTestRule.setContent {
      VynozaTheme {
        FestiveEventGreetingDialog(
          event = event,
          previewLabel = "ADMIN PREVIEW",
          onDismiss = { dismissed = true },
        )
      }
    }

    composeTestRule.onNodeWithTag("festive_event_greeting_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithText("ADMIN PREVIEW").assertIsDisplayed()
    composeTestRule.onNodeWithText("Happy New Year 2027").assertIsDisplayed()
    composeTestRule.onNodeWithText("Close Preview").performClick()
    assertTrue(dismissed)
  }

  @Test
  fun `cloudinary event config and duplicate id protection are enforced`() = runTest {
    assertEquals("idkq3e9l", CloudinaryMediaStorageService.CLOUDINARY_CLOUD_NAME)
    assertEquals("vynoza_events", CloudinaryMediaStorageService.CLOUDINARY_EVENT_PRESET)
    assertEquals("vynoza/events", CloudinaryMediaStorageService.CLOUDINARY_EVENT_FOLDER)

    val fakeRepo = FakeAppEventsSource()
    fakeRepo.stored += sampleEvent(eventId = "new_year_2027")
    val vm = AdminFestivalEventsViewModel(eventsSource = fakeRepo, clockMs = { utcMs(2026, 12, 24) })
    runCurrent()

    val nyPreset = VynozaEventEvaluator.builtInPresets(utcMs(2026, 12, 24)).first { it.presetId == "new_year_2027" }
    vm.startNewFromPreset(nyPreset)
    vm.saveForm()
    runCurrent()

    assertNotNull(vm.uiState.value.activeForm)
    assertTrue(vm.uiState.value.errorMessage?.contains("already exists") == true)
  }

  private class RecordingIconSwitcher : LauncherIconSwitcher {
    var current: AppLauncherIconKey = AppLauncherIconKey.DEFAULT
    val history = mutableListOf<AppLauncherIconKey>()

    override fun currentIconKey(): AppLauncherIconKey = current

    override fun applyIcon(targetKey: AppLauncherIconKey): Boolean {
      current = targetKey
      history += targetKey
      return true
    }
  }

  private class FakeAppEventsSource(
    private val failObserve: Boolean = false,
  ) : AppEventsSource {
    val stored = mutableListOf<AppEvent>()
    private val remoteFlow = MutableSharedFlow<List<AppEvent>>(replay = 1)

    suspend fun emitRemote(events: List<AppEvent>) {
      remoteFlow.emit(events)
    }

    override fun observeEnabledEvents(): Flow<List<AppEvent>> =
      if (failObserve) flow { throw IllegalStateException("offline") }
      else remoteFlow

    override suspend fun listAllEvents(): Result<List<AppEvent>> = Result.success(stored.toList())

    override suspend fun saveEvent(event: AppEvent, isNew: Boolean): Result<AppEvent> {
      stored.removeAll { it.eventId == event.eventId }
      stored.add(event)
      return Result.success(event)
    }

    override suspend fun setEventEnabled(event: AppEvent, enabled: Boolean): Result<Unit> {
      val idx = stored.indexOfFirst { it.eventId == event.eventId }
      if (idx >= 0) stored[idx] = stored[idx].copy(enabled = enabled)
      return Result.success(Unit)
    }

    override suspend fun deleteEvent(eventId: String): Result<Unit> {
      stored.removeAll { it.eventId == eventId }
      return Result.success(Unit)
    }

    override suspend fun uploadEventImage(
      context: Context,
      uri: Uri,
      eventId: String,
      assetKind: String,
      onProgress: (Float?) -> Unit,
    ): Result<EventUploadedAsset> =
      Result.success(
        EventUploadedAsset(
          secureUrl = "https://res.cloudinary.com/idkq3e9l/image/upload/v1/vynoza/events/${eventId}_$assetKind.jpg",
          publicId = "vynoza/events/${eventId}_$assetKind",
        )
      )
  }
}
