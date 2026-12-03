package com.vynoza.app.data.studio

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

object StudioFilePaths {
  const val CAMERA_AND_AUDIO_CACHE_DIR = "studio"
  const val STUDIO_MEDIA_FILES_DIR = "studio_media"
  const val DRAFTS_FILES_DIR = "drafts"

  fun studioCacheDir(context: Context): File =
    File(context.cacheDir, CAMERA_AND_AUDIO_CACHE_DIR).apply { mkdirs() }

  fun studioMediaDir(context: Context): File =
    File(context.filesDir, STUDIO_MEDIA_FILES_DIR).apply { mkdirs() }

  fun draftsRootDir(context: Context, userId: String? = null): File {
    val base = File(context.filesDir, DRAFTS_FILES_DIR)
    val safeUid = sanitizeUserId(userId)
    return if (safeUid != null) File(base, "u_$safeUid").apply { mkdirs() } else base.apply { mkdirs() }
  }

  fun draftDir(context: Context, draftId: String, userId: String? = null): File {
    val safeId = draftId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.ifBlank { "draft" }
    return File(draftsRootDir(context, userId), safeId).apply { mkdirs() }
  }

  fun createTempCameraFile(context: Context, prefix: String, extension: String): File {
    val cleanExt = extension.trimStart('.')
    return File(studioCacheDir(context), "${prefix}_${System.currentTimeMillis()}.$cleanExt")
  }

  fun createPersistentStudioFile(context: Context, prefix: String, extension: String): File {
    val cleanExt = extension.trimStart('.')
    return File(studioMediaDir(context), "${prefix}_${System.currentTimeMillis()}.$cleanExt")
  }

  fun createDraftCoverFile(context: Context, draftId: String, userId: String? = null): File =
    File(draftDir(context, draftId, userId), "cover_${System.currentTimeMillis()}.jpg")

  fun fileProviderUriFor(context: Context, file: File): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

  fun deleteDraftDirectory(filesDir: File, draftId: String, userId: String? = null) {
    val safeId = draftId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.ifBlank { return }
    val base = File(filesDir, DRAFTS_FILES_DIR)
    val safeUid = sanitizeUserId(userId)
    val dir =
      if (safeUid != null) {
        File(File(base, "u_$safeUid"), safeId)
      } else {
        File(base, safeId)
      }
    if (dir.exists()) {
      runCatching { dir.deleteRecursively() }
    }
  }

  private fun sanitizeUserId(userId: String?): String? =
    userId?.trim()?.filter { it.isLetterOrDigit() || it == '_' || it == '-' }?.takeIf { it.isNotEmpty() }
}
