package com.vynoza.app.data.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.vynoza.app.data.preferences.VynozaPreferencesSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistent disk-backed Media3 SimpleCache with LRU eviction, offline playback lookup,
 * corrupt-cache recovery, and bounded 1-ahead prefetching.
 */
@OptIn(UnstableApi::class)
object VynozaVideoCache {
  private const val TAG = "VynozaVideoCache"
  private const val CACHE_DIR_NAME = "video_cache"
  private const val INDEX_FILE_NAME = "video_cache_index.json"
  private const val DEFAULT_PREFETCH_BYTES = 2L * 1024L * 1024L
  private const val MIN_PLAYABLE_CACHED_BYTES = 32L * 1024L

  private val cacheLock = Any()
  private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val activePrefetchJobs = ConcurrentHashMap<String, Job>()
  private val cachedMetaIndex = ConcurrentHashMap<String, CachedVideoMeta>()

  @Volatile private var simpleCache: SimpleCache? = null
  @Volatile private var databaseProvider: StandaloneDatabaseProvider? = null
  @Volatile private var configuredLimitMb: Int = VynozaPreferencesSource.DEFAULT_VIDEO_CACHE_LIMIT_MB
  @Volatile private var indexLoaded: Boolean = false

  data class CachedVideoMeta(
    val videoId: String,
    val lastKnownUrl: String,
    val updatedAtMs: Long,
  )

  fun buildCacheKey(videoId: String): String {
    val safeId = videoId.trim().filter { it.isLetterOrDigit() || it == '_' || it == '-' }
    return if (safeId.isNotEmpty()) "vid_$safeId" else "vid_unknown"
  }

  private fun cacheDir(context: Context): File =
    File(context.applicationContext.cacheDir, CACHE_DIR_NAME)

  private fun indexFile(context: Context): File =
    File(context.applicationContext.filesDir, INDEX_FILE_NAME)

  fun getConfiguredLimitMb(): Int = configuredLimitMb

  fun setCacheLimitMb(context: Context, limitMb: Int) {
    val clamped =
      limitMb.coerceIn(
        VynozaPreferencesSource.MIN_VIDEO_CACHE_LIMIT_MB,
        VynozaPreferencesSource.MAX_VIDEO_CACHE_LIMIT_MB,
      )
    if (clamped == configuredLimitMb && simpleCache != null) return
    cancelAllPrefetches()
    synchronized(cacheLock) {
      if (clamped == configuredLimitMb && simpleCache != null) return
      configuredLimitMb = clamped
      if (simpleCache != null) {
        releaseCacheLocked()
        getOrCreateCacheLocked(context.applicationContext)
      }
    }
  }

  fun getDataSourceFactory(context: Context): CacheDataSource.Factory {
    val appCtx = context.applicationContext
    val cache = getOrCreateCache(appCtx)
    val httpFactory =
      DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(8_000)
        .setReadTimeoutMs(12_000)
        .setAllowCrossProtocolRedirects(true)
        .setUserAgent("VYNOZA-Android-Media3")

    val writeSinkFactory =
      CacheDataSink.Factory()
        .setCache(cache)
        .setFragmentSize(2L * 1024L * 1024L)

    return CacheDataSource.Factory()
      .setCache(cache)
      .setUpstreamDataSourceFactory(httpFactory)
      .setCacheReadDataSourceFactory(FileDataSource.Factory())
      .setCacheWriteDataSinkFactory(writeSinkFactory)
      .setCacheKeyFactory(
        CacheKeyFactory { dataSpec ->
          dataSpec.key?.takeIf { it.isNotBlank() } ?: dataSpec.uri.toString()
        }
      )
      .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
  }

  fun recordPlayableMedia(context: Context, videoId: String, playbackUrl: String) {
    val cleanId = videoId.trim()
    val cleanUrl = playbackUrl.trim()
    if (cleanId.isEmpty() || cleanUrl.isEmpty()) return
    ensureIndexLoaded(context.applicationContext)
    cachedMetaIndex[cleanId] =
      CachedVideoMeta(
        videoId = cleanId,
        lastKnownUrl = cleanUrl,
        updatedAtMs = System.currentTimeMillis(),
      )
    persistIndex(context.applicationContext)
  }

  fun resolveOfflineCachedUrl(context: Context, videoId: String): String? {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return null
    if (!isVideoCached(context, cleanId)) return null
    ensureIndexLoaded(context.applicationContext)
    return cachedMetaIndex[cleanId]?.lastKnownUrl?.takeIf { it.isNotBlank() }
  }

  fun isVideoCached(context: Context, videoId: String): Boolean {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return false
    return runCatching {
      val cache = getOrCreateCache(context.applicationContext)
      val key = buildCacheKey(cleanId)
      val cachedBytes = cache.getCachedBytes(key, 0L, Long.MAX_VALUE)
      cachedBytes >= MIN_PLAYABLE_CACHED_BYTES
    }.getOrDefault(false)
  }

  fun isVideoFullyCached(context: Context, videoId: String): Boolean {
    val cleanId = videoId.trim()
    if (cleanId.isEmpty()) return false
    return runCatching {
      val cache = getOrCreateCache(context.applicationContext)
      val key = buildCacheKey(cleanId)
      val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(key))
      if (contentLength <= 0L) return@runCatching false
      val cachedBytes = cache.getCachedBytes(key, 0L, contentLength)
      cachedBytes >= contentLength
    }.getOrDefault(false)
  }

  fun prefetchNextVideo(
    context: Context,
    videoId: String,
    playbackUrl: String,
    maxPrefetchBytes: Long = DEFAULT_PREFETCH_BYTES,
  ) {
    val cleanId = videoId.trim()
    val cleanUrl = playbackUrl.trim()
    if (cleanId.isEmpty() || cleanUrl.isEmpty()) return
    val appCtx = context.applicationContext
    if (!isNetworkAvailable(appCtx)) return
    if (isVideoCached(appCtx, cleanId)) return

    // Keep only the latest single-item preload active to protect slower connections.
    activePrefetchJobs.entries.forEach { (existingId, job) ->
      if (existingId != cleanId && job.isActive) {
        job.cancel()
      }
    }
    val existing = activePrefetchJobs[cleanId]
    if (existing?.isActive == true) return

    recordPlayableMedia(appCtx, cleanId, cleanUrl)
    val cappedPrefetchBytes = maxPrefetchBytes.coerceIn(256L * 1024L, DEFAULT_PREFETCH_BYTES)
    val job =
      prefetchScope.launch {
        val currentJob = coroutineContext[Job]
        var completionHandle: kotlinx.coroutines.DisposableHandle? = null
        try {
          val factory = getDataSourceFactory(appCtx)
          val dataSource = factory.createDataSourceForDownloading()
          val cacheKey = buildCacheKey(cleanId)
          val spec =
            DataSpec.Builder()
              .setUri(Uri.parse(cleanUrl))
              .setKey(cacheKey)
              .setPosition(0L)
              .setLength(cappedPrefetchBytes)
              .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
              .build()
          val writer = CacheWriter(dataSource, spec, ByteArray(32 * 1024), null)
          completionHandle =
            currentJob?.invokeOnCompletion { cause ->
              if (cause != null) {
                runCatching { writer.cancel() }
              }
            }
          writer.cache()
        } catch (e: CancellationException) {
          throw e
        } catch (err: Throwable) {
          Log.d(TAG, "Prefetch skipped/interrupted for $cleanId: ${err.message}")
        } finally {
          completionHandle?.dispose()
          if (currentJob != null) {
            activePrefetchJobs.remove(cleanId, currentJob)
          } else {
            activePrefetchJobs.remove(cleanId)
          }
        }
      }
    activePrefetchJobs[cleanId] = job
  }

  fun cancelAllPrefetches() {
    activePrefetchJobs.values.forEach { runCatching { it.cancel() } }
    activePrefetchJobs.clear()
  }

  suspend fun copyCachedVideoIfComplete(
    context: Context,
    videoId: String,
    fallbackUrl: String,
    outputStream: OutputStream,
  ): Boolean =
    withContext(Dispatchers.IO) {
      val cleanId = videoId.trim()
      if (cleanId.isEmpty() || !isVideoFullyCached(context, cleanId)) {
        return@withContext false
      }
      runCatching {
        val cache = getOrCreateCache(context.applicationContext)
        val key = buildCacheKey(cleanId)
        val totalLen = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        if (totalLen <= 0L) return@runCatching false
        val dataSource = getDataSourceFactory(context.applicationContext).createDataSource()
        val spec =
          DataSpec.Builder()
            .setUri(Uri.parse(fallbackUrl))
            .setKey(key)
            .setPosition(0L)
            .setLength(totalLen)
            .build()
        try {
          dataSource.open(spec)
          val buffer = ByteArray(16 * 1024)
          var totalRead = 0L
          while (totalRead < totalLen) {
            val read = dataSource.read(buffer, 0, buffer.size)
            if (read <= 0) break
            outputStream.write(buffer, 0, read)
            totalRead += read
          }
          totalRead >= totalLen
        } finally {
          runCatching { dataSource.close() }
        }
      }.getOrDefault(false)
    }

  fun measureCacheBytes(context: Context): Long {
    val cache = runCatching { getOrCreateCache(context.applicationContext) }.getOrNull()
    val tracked = cache?.cacheSpace ?: 0L
    if (tracked > 0L) return tracked
    return directorySize(cacheDir(context.applicationContext))
  }

  fun clearAll(context: Context): Long {
    val appCtx = context.applicationContext
    cancelAllPrefetches()
    return synchronized(cacheLock) {
      val before = directorySize(cacheDir(appCtx))
      runCatching {
        val cache = simpleCache
        if (cache != null) {
          cache.keys.toList().forEach { key ->
            runCatching { cache.removeResource(key) }
          }
        }
      }
      releaseCacheLocked()
      runCatching { cacheDir(appCtx).deleteRecursively() }
      runCatching { indexFile(appCtx).delete() }
      cachedMetaIndex.clear()
      indexLoaded = false
      val after = directorySize(cacheDir(appCtx))
      (before - after).coerceAtLeast(0L)
    }
  }

  fun isNetworkAvailable(context: Context): Boolean {
    return runCatching {
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return@runCatching true
      val network = cm.activeNetwork ?: return@runCatching false
      val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
      caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)
  }

  private fun getOrCreateCache(appContext: Context): SimpleCache {
    simpleCache?.let { return it }
    return synchronized(cacheLock) {
      getOrCreateCacheLocked(appContext)
    }
  }

  private fun getOrCreateCacheLocked(appContext: Context): SimpleCache {
    simpleCache?.let { return it }
    val dir = cacheDir(appContext).apply { mkdirs() }
    val maxBytes = configuredLimitMb.toLong() * 1024L * 1024L
    return try {
      createCacheInstance(appContext, dir, maxBytes).also { simpleCache = it }
    } catch (err: Throwable) {
      Log.w(TAG, "Recovering corrupted video cache directory", err)
      releaseCacheLocked()
      runCatching { dir.deleteRecursively() }
      dir.mkdirs()
      createCacheInstance(appContext, dir, maxBytes).also { simpleCache = it }
    }
  }

  private fun createCacheInstance(
    appContext: Context,
    dir: File,
    maxBytes: Long,
  ): SimpleCache {
    val dbProvider =
      databaseProvider ?: StandaloneDatabaseProvider(appContext).also { databaseProvider = it }
    val evictor = LeastRecentlyUsedCacheEvictor(maxBytes)
    return SimpleCache(dir, evictor, dbProvider)
  }

  private fun releaseCacheLocked() {
    runCatching { simpleCache?.release() }
    simpleCache = null
    runCatching { databaseProvider?.close() }
    databaseProvider = null
  }

  private fun ensureIndexLoaded(appContext: Context) {
    if (indexLoaded) return
    synchronized(cachedMetaIndex) {
      if (indexLoaded) return
      runCatching {
        val file = indexFile(appContext)
        if (file.exists()) {
          val obj = JSONObject(file.readText())
          val keys = obj.keys()
          while (keys.hasNext()) {
            val videoId = keys.next()
            val entry = obj.optJSONObject(videoId) ?: continue
            val url = entry.optString("url", "").trim()
            val ts = entry.optLong("updatedAt", 0L)
            if (videoId.isNotBlank() && url.isNotBlank()) {
              cachedMetaIndex[videoId] = CachedVideoMeta(videoId, url, ts)
            }
          }
        }
      }
      indexLoaded = true
    }
  }

  private fun persistIndex(appContext: Context) {
    runCatching {
      val trimmed =
        cachedMetaIndex.values
          .sortedByDescending { it.updatedAtMs }
          .take(200)
      val json = JSONObject()
      trimmed.forEach { item ->
        json.put(
          item.videoId,
          JSONObject().apply {
            put("url", item.lastKnownUrl)
            put("updatedAt", item.updatedAtMs)
          },
        )
      }
      indexFile(appContext).writeText(json.toString())
    }
  }

  private fun directorySize(root: File): Long {
    if (!root.exists()) return 0L
    if (root.isFile) return root.length().coerceAtLeast(0L)
    var total = 0L
    root.listFiles()?.forEach { child ->
      total += directorySize(child)
    }
    return total
  }
}
