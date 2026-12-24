package com.vynoza.app.ui.events

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vynoza.app.core.events.AppEvent
import com.vynoza.app.core.events.AppEventCacheCodec
import com.vynoza.app.core.events.AppLauncherIconKey
import com.vynoza.app.core.events.VynozaEventEvaluator
import com.vynoza.app.data.events.AppEventsSource
import com.vynoza.app.data.events.LauncherIconSwitcher
import com.vynoza.app.data.preferences.VynozaPreferencesSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class ActiveEventUiState(
  val activeEvent: AppEvent? = null,
  val isBannerDismissed: Boolean = false,
  val isFromOfflineCache: Boolean = false,
  val appliedIconKey: AppLauncherIconKey = AppLauncherIconKey.DEFAULT,
) {
  val visibleBannerEvent: AppEvent?
    get() = activeEvent?.takeUnless { isBannerDismissed }
}

/**
 * Observes remote enabled events, caches valid configs for offline fallback, automatically
 * activates/expires branding right at [AppEvent.startAtMs]/[AppEvent.endAtMs], and safely keeps
 * the predefined bundled launcher icon alias in sync.
 */
class ActiveEventController(
  private val eventsSource: AppEventsSource,
  private val preferencesSource: VynozaPreferencesSource,
  private val iconSwitcher: LauncherIconSwitcher? = null,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

  private val _uiState = MutableStateFlow(ActiveEventUiState())
  val uiState: StateFlow<ActiveEventUiState> = _uiState.asStateFlow()

  private var latestEvents: List<AppEvent> = emptyList()
  private var isUsingCacheFallback: Boolean = false
  private var dismissedKey: String = ""
  private var lastAppliedIconKey: AppLauncherIconKey = AppLauncherIconKey.DEFAULT
  private var boundaryTimerJob: Job? = null

  init {
    viewModelScope.launch {
      val initialPrefs = runCatching { preferencesSource.preferencesFlow.first() }.getOrNull()
      if (initialPrefs != null) {
        dismissedKey = initialPrefs.dismissedEventKey
        lastAppliedIconKey = AppLauncherIconKey.fromWire(initialPrefs.lastAppliedLauncherIconKey)
        val cached = AppEventCacheCodec.decode(initialPrefs.cachedEventsJson)
        if (cached.isNotEmpty()) {
          latestEvents = cached
          isUsingCacheFallback = true
          recomputeState(syncIcon = true)
        }
      }

      eventsSource.observeEnabledEvents()
        .catch { err ->
          if (err is CancellationException) throw err
          // Offline or rules not yet deployed: preserve cached evaluation safely without crashing.
          isUsingCacheFallback = true
          recomputeState(syncIcon = false)
        }
        .collect { remoteEvents ->
          latestEvents = remoteEvents
          isUsingCacheFallback = false
          runCatching {
            preferencesSource.setCachedEventsJson(AppEventCacheCodec.encode(remoteEvents))
          }
          recomputeState(syncIcon = true)
        }
    }
  }

  fun dismissActiveBanner() {
    val active = _uiState.value.activeEvent ?: return
    val key = active.dismissalKey
    dismissedKey = key
    _uiState.value = _uiState.value.copy(isBannerDismissed = true)
    viewModelScope.launch {
      runCatching { preferencesSource.setDismissedEventKey(key) }
    }
  }

  fun refreshClockEvaluation() {
    recomputeState(syncIcon = true)
  }

  private fun recomputeState(syncIcon: Boolean) {
    val nowMs = clockMs()
    val active = VynozaEventEvaluator.resolveActiveEvent(latestEvents, nowMs)
    val targetIcon = active?.launcherIconKey ?: AppLauncherIconKey.DEFAULT

    if (syncIcon && iconSwitcher != null && targetIcon != lastAppliedIconKey) {
      val applied = iconSwitcher.applyIcon(targetIcon)
      if (applied) {
        lastAppliedIconKey = targetIcon
        viewModelScope.launch {
          runCatching { preferencesSource.setLastAppliedLauncherIconKey(targetIcon.wireValue) }
        }
      }
    }

    val isDismissed = active != null && dismissedKey == active.dismissalKey
    _uiState.value =
      ActiveEventUiState(
        activeEvent = active,
        isBannerDismissed = isDismissed,
        isFromOfflineCache = isUsingCacheFallback && active != null,
        appliedIconKey = lastAppliedIconKey,
      )

    scheduleNextBoundaryTick(nowMs)
  }

  private fun scheduleNextBoundaryTick(nowMs: Long) {
    boundaryTimerJob?.cancel()
    val delayMs = VynozaEventEvaluator.resolveNextBoundaryDelayMs(latestEvents, nowMs) ?: return
    // Cap individual delay chunks so long-lived timers stay responsive across system clock changes.
    val boundedDelayMs = delayMs.coerceAtMost(MAX_TIMER_CHUNK_MS)
    boundaryTimerJob =
      viewModelScope.launch {
        delay(boundedDelayMs)
        recomputeState(syncIcon = true)
      }
  }

  companion object {
    private const val MAX_TIMER_CHUNK_MS = 60L * 60L * 1000L
  }
}
