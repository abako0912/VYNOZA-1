package com.vynoza.app.data.preferences

import android.content.Context
import coil.Coil
import java.io.File

/**
 * Clears shared transient media and image caches across sign-out or account switches
 * while preserving persistent APK update files and UID-scoped studio drafts.
 */
object AccountCacheCleaner {
  val TRANSIENT_CACHE_DIRS = listOf("image_cache", "exoplayer", "video_cache", "studio", "videos", "templates")

  @OptIn(coil.annotation.ExperimentalCoilApi::class)
  fun clearTransientMediaCaches(context: Context) {
    val appCtx = context.applicationContext
    runCatching {
      com.vynoza.app.data.media.VynozaVideoCache.clearAll(appCtx)
    }
    runCatching {
      val loader = Coil.imageLoader(appCtx)
      loader.memoryCache?.clear()
      loader.diskCache?.clear()
    }
    TRANSIENT_CACHE_DIRS.forEach { dirName ->
      if (dirName == "video_cache") return@forEach
      val dir = File(appCtx.cacheDir, dirName)
      if (dir.exists()) {
        dir.listFiles()?.forEach { child ->
          runCatching { child.deleteRecursively() }
        }
      }
    }
  }

  fun evictImageUrl(context: Context, imageUrl: String?) {
    val cleanUrl = imageUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val appCtx = context.applicationContext
    runCatching {
      val loader = Coil.imageLoader(appCtx)
      loader.memoryCache?.remove(coil.memory.MemoryCache.Key(cleanUrl))
      @OptIn(coil.annotation.ExperimentalCoilApi::class)
      loader.diskCache?.remove(cleanUrl)
    }
  }
}
