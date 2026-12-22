package com.vynoza.app.ui.components

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.vynoza.app.data.media.VynozaVideoCache
import java.util.LinkedHashMap

/**
 * Pure pool coordinator that enforces bounded player count, quick swipe-back reuse,
 * LRU eviction when exceeding [maxPoolSize], and a single active playing slot invariant.
 */
class VideoPlayerPoolCoordinator<P>(
  val maxPoolSize: Int = DEFAULT_MAX_POOL_SIZE,
  private val onPausePlayer: (P) -> Unit,
  private val onReleasePlayer: (P) -> Unit,
) {
  data class Entry<P>(
    val slotKey: String,
    val mediaKey: String,
    val player: P,
  )

  private val entries = LinkedHashMap<String, Entry<P>>(8, 0.75f, true)
  var activeSlotKey: String? = null
    private set

  fun size(): Int = entries.size

  fun activeCount(isPlayingCheck: (P) -> Boolean): Int =
    entries.values.count { isPlayingCheck(it.player) }

  fun acquireOrCreate(
    slotKey: String,
    mediaKey: String,
    factory: () -> P,
    rebind: (P, isNewOrRebound: Boolean) -> Unit,
  ): P {
    val existing = entries[slotKey]
    if (existing != null) {
      val needsRebind = existing.mediaKey != mediaKey
      if (needsRebind) {
        entries[slotKey] = existing.copy(mediaKey = mediaKey)
      }
      rebind(existing.player, needsRebind)
      return existing.player
    }

    if (entries.size >= maxPoolSize) {
      val victimKey =
        entries.keys.firstOrNull { it != activeSlotKey } ?: entries.keys.firstOrNull()
      if (victimKey != null) {
        val removed = entries.remove(victimKey)
        if (removed != null) {
          onPausePlayer(removed.player)
          entries[slotKey] = Entry(slotKey = slotKey, mediaKey = mediaKey, player = removed.player)
          rebind(removed.player, true)
          return removed.player
        }
      }
    }

    val created = factory()
    entries[slotKey] = Entry(slotKey = slotKey, mediaKey = mediaKey, player = created)
    rebind(created, true)
    return created
  }

  fun setActiveSlot(slotKey: String?) {
    activeSlotKey = slotKey
    entries.forEach { (key, entry) ->
      if (key != slotKey) {
        onPausePlayer(entry.player)
      }
    }
  }

  fun pauseAll() {
    activeSlotKey = null
    entries.values.forEach { onPausePlayer(it.player) }
  }

  fun releaseSlot(slotKey: String) {
    if (activeSlotKey == slotKey) {
      activeSlotKey = null
    }
    entries.remove(slotKey)?.let { entry ->
      onPausePlayer(entry.player)
      onReleasePlayer(entry.player)
    }
  }

  fun releaseAll() {
    activeSlotKey = null
    val all = entries.values.toList()
    entries.clear()
    all.forEach {
      runCatching { onPausePlayer(it.player) }
      runCatching { onReleasePlayer(it.player) }
    }
  }

  companion object {
    const val DEFAULT_MAX_POOL_SIZE = 3
  }
}

/**
 * Shared ExoPlayer pool using Media3 SimpleCache and tuned fast-start LoadControl so scrolling
 * between vertical videos reuses buffered decoders cleanly and never plays two audio tracks at once.
 */
@OptIn(UnstableApi::class)
class VynozaPlayerPool(
  private val context: Context,
  maxPoolSize: Int = VideoPlayerPoolCoordinator.DEFAULT_MAX_POOL_SIZE,
) {
  private val appContext = context.applicationContext
  private val coordinator =
    VideoPlayerPoolCoordinator<ExoPlayer>(
      maxPoolSize = maxPoolSize,
      onPausePlayer = { player ->
        player.playWhenReady = false
        player.pause()
      },
      onReleasePlayer = { player ->
        player.release()
      },
    )

  fun acquirePlayer(
    slotKey: String,
    videoId: String,
    playbackUrl: String,
  ): ExoPlayer {
    val cacheKey = VynozaVideoCache.buildCacheKey(videoId)
    val mediaKey = "$cacheKey|$playbackUrl"
    VynozaVideoCache.recordPlayableMedia(appContext, videoId, playbackUrl)
    return coordinator.acquireOrCreate(
      slotKey = slotKey,
      mediaKey = mediaKey,
      factory = { buildFastStartPlayer(appContext) },
      rebind = { player, needsRebind ->
        if (needsRebind) {
          val mediaItem =
            MediaItem.Builder()
              .setUri(Uri.parse(playbackUrl))
              .setCustomCacheKey(cacheKey)
              .build()
          player.stop()
          player.setMediaItem(mediaItem)
          player.prepare()
        }
      },
    )
  }

  fun prewarmNext(
    slotKey: String,
    videoId: String,
    playbackUrl: String,
  ) {
    val player = acquirePlayer(slotKey = slotKey, videoId = videoId, playbackUrl = playbackUrl)
    player.volume = 0f
    player.playWhenReady = false
    player.pause()
  }

  fun activateSlot(slotKey: String?) {
    coordinator.setActiveSlot(slotKey)
  }

  fun pauseAll() {
    coordinator.pauseAll()
  }

  fun releaseAll() {
    coordinator.releaseAll()
  }

  fun currentPoolSize(): Int = coordinator.size()

  private fun buildFastStartPlayer(appContext: Context): ExoPlayer {
    val loadControl =
      DefaultLoadControl.Builder()
        .setBufferDurationsMs(
          /* minBufferMs = */ 8_000,
          /* maxBufferMs = */ 22_000,
          /* bufferForPlaybackMs = */ 450,
          /* bufferForPlaybackAfterRebufferMs = */ 1_200,
        )
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    val mediaSourceFactory =
      DefaultMediaSourceFactory(VynozaVideoCache.getDataSourceFactory(appContext))

    return ExoPlayer.Builder(appContext)
      .setLoadControl(loadControl)
      .setMediaSourceFactory(mediaSourceFactory)
      .build()
      .apply {
        repeatMode = Player.REPEAT_MODE_ONE
      }
  }
}
