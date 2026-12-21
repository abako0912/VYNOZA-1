package com.vynoza.app.data.media

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.vynoza.app.core.model.VideoPost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed interface VideoDownloadResult {
  data class Success(val displayName: String, val locationLabel: String) : VideoDownloadResult
  data class Error(val message: String) : VideoDownloadResult
}

object VideoDownloadHelper {
  private val httpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .build()
  }

  /**
   * Saves a video to the device Movies/VYNOZA collection using scoped MediaStore on Android 10+
   * (zero storage permissions required). On Android 9 and below, saves to the app-specific Movies
   * directory so no broad legacy storage permission is requested.
   */
  suspend fun downloadVideoToDevice(
    context: Context,
    post: VideoPost,
    resolvedPlaybackUrl: String?,
  ): VideoDownloadResult = withContext(Dispatchers.IO) {
    val cleanUrl = resolvedPlaybackUrl?.trim()?.takeIf { it.isNotBlank() }
      ?: post.playbackUrl?.trim()?.takeIf { it.isNotBlank() && post.deliveryType != "authenticated" }
      ?: return@withContext VideoDownloadResult.Error("Video stream URL is not available to download.")

    if (!cleanUrl.startsWith("https://", ignoreCase = true) && !cleanUrl.startsWith("http://", ignoreCase = true)) {
      return@withContext VideoDownloadResult.Error("Unsupported video URL scheme.")
    }

    val safeAuthor = post.authorUsername.filter { it.isLetterOrDigit() || it == '_' }.ifBlank { "vynoza" }
    val safeId = post.id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(20).ifBlank { "clip" }
    val displayName = "VYNOZA_${safeAuthor}_${safeId}_${System.currentTimeMillis()}.mp4"

    val request = Request.Builder().url(cleanUrl).get().build()
    try {
      httpClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
          return@withContext VideoDownloadResult.Error("Download failed (HTTP ${response.code}).")
        }
        val body = response.body ?: return@withContext VideoDownloadResult.Error("Empty video response.")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          val resolver = context.contentResolver
          val contentValues =
            ContentValues().apply {
              put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
              put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
              put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/VYNOZA")
              put(MediaStore.Video.Media.IS_PENDING, 1)
            }
          val itemUri =
            resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, contentValues)
              ?: return@withContext VideoDownloadResult.Error("Unable to create video entry in gallery.")
          try {
            val outStream = resolver.openOutputStream(itemUri)
              ?: throw IOException("Unable to open gallery output stream.")
            outStream.use { output ->
              body.byteStream().use { input ->
                input.copyTo(output, bufferSize = 16 * 1024)
              }
            }
            contentValues.clear()
            contentValues.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(itemUri, contentValues, null, null)
            VideoDownloadResult.Success(
              displayName = displayName,
              locationLabel = "Movies/VYNOZA",
            )
          } catch (err: Exception) {
            runCatching { resolver.delete(itemUri, null, null) }
            VideoDownloadResult.Error(err.localizedMessage ?: "Failed to write video file.")
          }
        } else {
          val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
          val targetDir = File(baseDir, "VYNOZA").apply { mkdirs() }
          val targetFile = File(targetDir, displayName)
          try {
            targetFile.outputStream().use { output ->
              body.byteStream().use { input ->
                input.copyTo(output, bufferSize = 16 * 1024)
              }
            }
            VideoDownloadResult.Success(
              displayName = displayName,
              locationLabel = "App Movies/VYNOZA",
            )
          } catch (err: Exception) {
            runCatching { targetFile.delete() }
            VideoDownloadResult.Error(err.localizedMessage ?: "Failed to save video file.")
          }
        }
      }
    } catch (err: IOException) {
      VideoDownloadResult.Error(err.localizedMessage ?: "Network error while downloading video.")
    }
  }
}
