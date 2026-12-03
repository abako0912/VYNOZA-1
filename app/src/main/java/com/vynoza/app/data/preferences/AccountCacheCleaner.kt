package com.vynoza.app.data.preferences

import android.content.Context
import coil.Coil
import java.io.File

/**
 * Clears shared transient media and image caches across sign-out or account switches
 * while preserving persistent APK update files and UID-scoped studio drafts.
 */
object AccountCacheCleaner {
  val TRANSIENT_CACHE_DIRS = listOf("image_cache", "exoplayer", "studio", "videos", "templates")

  fun clearTransientMediaCaches(context: Context) {
    val appCtx = context.applicationContext
    runCatching {
      val loader = Coil.imageLoader(appCtx)
      loader.memoryCache?.clear()
      loader.diskCache?.clear()
    }
    TRANSIENT_CACHE_DIRS.forEach { dirName ->
      val dir = File(appCtx.cacheDir, dirName)
      if (dir.exists()) {
        dir.listFiles()?.forEach { child ->
          runCatching { child.deleteRecursively() }
        }
      }
    }
  }
}
