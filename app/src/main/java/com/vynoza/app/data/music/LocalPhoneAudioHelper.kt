package com.vynoza.app.data.music

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import java.util.UUID

/**
 * Resolves a user-picked phone audio document (`content://`) into a local-only [MusicTrack].
 *
 * Personal device audio is strictly scoped to the creator's current draft/export and is NEVER
 * uploaded or published to the public VYNOZA Music Library.
 */
object LocalPhoneAudioHelper {

  private val supportedExtensions = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")

  fun resolveAudioTrack(context: Context, uri: Uri): Result<MusicTrack> {
    return runCatching {
      // Request persistable read permission when offered by the document provider (e.g., for drafts)
      runCatching {
        context.contentResolver.takePersistableUriPermission(
          uri,
          Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
      }

      val mimeType = context.contentResolver.getType(uri).orEmpty().lowercase()
      var displayName = ""
      context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null,
      )?.use { cursor ->
        if (cursor.moveToFirst()) {
          val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (idx >= 0) {
            displayName = cursor.getString(idx).orEmpty()
          }
        }
      }

      val ext = displayName.substringAfterLast('.', "").lowercase()
      val isAudioMime = mimeType.startsWith("audio/") || mimeType == "application/ogg"
      if (!isAudioMime && ext !in supportedExtensions) {
        error("Unsupported file type. Please choose an MP3, M4A, AAC, OGG, WAV, or FLAC audio file.")
      }

      // Confirm stream is actually readable before constructing a track
      val canOpen =
        runCatching {
          context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
      if (!canOpen) {
        error("This audio file cannot be opened. Please choose another file from your device.")
      }

      val retriever = MediaMetadataRetriever()
      var metaTitle = ""
      var metaArtist = ""
      var durationMs = 0L
      try {
        retriever.setDataSource(context, uri)
        metaTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
        metaArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim()
        durationMs =
          retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull()
            ?.coerceAtLeast(0L) ?: 0L
      } catch (_: Exception) {
        // Fallback to filename when metadata extraction fails on uncommon containers
      } finally {
        runCatching { retriever.release() }
      }

      if (durationMs < 1_000L) {
        error("This audio file is unreadable or too short (minimum 1 second).")
      }

      val cleanTitle =
        metaTitle.ifBlank {
          displayName.substringBeforeLast('.').ifBlank { "Phone Audio" }
        }.take(80)
      val cleanArtist = metaArtist.ifBlank { "From My Phone" }.take(60)
      val stableId = "local_${UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString().take(12)}"

      MusicTrack(
        id = stableId,
        title = cleanTitle,
        artistName = cleanArtist,
        artistHandle = "local",
        artworkUrl = null,
        durationSeconds = (durationMs / 1000L).toInt().coerceAtLeast(1),
        genre = "Local",
        license = "Personal Device Audio • Local Only",
        isStreamable = true,
        isDownloadable = false,
        streamUrl = uri.toString(),
        source = MusicSource.LOCAL_DEVICE,
      )
    }
  }
}
